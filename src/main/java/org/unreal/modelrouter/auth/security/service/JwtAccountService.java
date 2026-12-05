package org.unreal.modelrouter.auth.security.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.unreal.modelrouter.common.dto.CreateJwtAccountRequest;
import org.unreal.modelrouter.common.dto.JwtAccountDTO;
import org.unreal.modelrouter.persistence.jpa.entity.JwtAccountEntity;
import org.unreal.modelrouter.persistence.jpa.repository.JwtAccountRepository;
import org.unreal.modelrouter.enterprise.spi.DepartmentOptionsProvider;

import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * JWT 账户服务
 * v1.5.2: 使用 JPA 实现，使用 DTO 替代 Map
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JwtAccountService {

    private final JwtAccountRepository jwtAccountRepository;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    /**
     * 【issue #704】账户状态守卫（可选依赖）：删除/禁用账户后立即失效 JWT 验证期的
     * 30 秒状态缓存，让旧令牌当场失效，而不是等缓存自然过期。同包，无需 import。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AccountStatusGuard accountStatusGuard;

    /**
     * 部门/组织候选扩展点（可选依赖）：企业版同步组织机构后并入账号编辑的下拉候选。
     * 社区版无 Bean 时仅保留账号表历史部门（手动填写），行为与既有版本一致。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DepartmentOptionsProvider departmentOptionsProvider;

    /**
     * 级联清理（可选依赖）：删账号后清该账号名下密钥。
     *
     * <p><b>必须用 ObjectProvider 延迟解析</b>：ApiKeyService 已字段注入本类（holder 校验），
     * 若此处直接字段注入 ApiKeyService 会形成双向循环依赖，Spring Boot 3 默认
     * {@code spring.main.allow-circular-references=false}，导致应用启动失败。
     * ObjectProvider 在调用 getIfAvailable() 时才解析，打破启动期环；缺失时（极简单测上下文）返回 null。</p>
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<ApiKeyService> apiKeyServiceProvider;

    /** 级联清理（可选依赖）：删账号后删除 users 维组织额度配置。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.unreal.modelrouter.auth.security.quota.ScopeQuotaStore scopeQuotaStore;

    /**
     * 获取所有账户
     */
    public List<JwtAccountDTO> getAllAccounts() {
        return jwtAccountRepository.findAll()
                .stream()
                .map(this::convertToDTO)
                .collect(Collectors.toList());
    }

    /**
     * 获取单个账户
     */
    public JwtAccountDTO getAccount(final String username) {
        return jwtAccountRepository.findByUsername(username)
                .map(this::convertToDTO)
                .orElseThrow(() -> new RuntimeException("Account not found: " + username));
    }

    /**
     * 判断账户是否存在（用于「分配给谁」这类引用完整性校验）。
     *
     * <p>YAML 中配置的初始账户会被 {@code JpaDatabaseInitializer} 播种进库，
     * 因此查库即可覆盖「配置账户 + 控制台新建账户」全部来源。</p>
     *
     * @param username 用户名
     * @return 存在返回 true
     */
    public boolean accountExists(final String username) {
        return username != null && !username.isBlank()
                && jwtAccountRepository.existsByUsername(username.trim());
    }

    /**
     * 创建账户
     */
    @Transactional
    public JwtAccountDTO createAccount(final CreateJwtAccountRequest request) {
        if (jwtAccountRepository.existsByUsername(request.getUsername())) {
            throw new RuntimeException("Username already exists: " + request.getUsername());
        }

        try {
            JwtAccountEntity entity = JwtAccountEntity.builder()
                    .username(request.getUsername())
                    .password(passwordEncoder.encode(request.getPassword()))
                    .roles(objectMapper.writeValueAsString(request.getRoles()))
                    .department(normalizeDepartment(request.getDepartment()))
                    .name(normalizeName(request.getName()))
                    .enabled(request.getEnabled() != null ? request.getEnabled() : true)
                    .build();

            JwtAccountEntity saved = jwtAccountRepository.save(entity);
            log.info("Created JWT account: {} with enabled={}", request.getUsername(), entity.getEnabled());
            return convertToDTO(saved);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize roles", e);
        }
    }

    /**
     * 更新账户
     */
    @Transactional
    public JwtAccountDTO updateAccount(final String username, final CreateJwtAccountRequest request) {
        JwtAccountEntity entity = jwtAccountRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Account not found: " + username));

        if (request.getPassword() != null && !request.getPassword().isEmpty()) {
            entity.setPassword(passwordEncoder.encode(request.getPassword()));
        }
        if (request.getRoles() != null) {
            try {
                entity.setRoles(objectMapper.writeValueAsString(request.getRoles()));
            } catch (JsonProcessingException e) {
                throw new RuntimeException("Failed to serialize roles", e);
            }
        }
        // 部门：null = 不修改（保持原值）；空串 = 清空
        if (request.getDepartment() != null) {
            entity.setDepartment(normalizeDepartment(request.getDepartment()));
        }
        // 姓名：null = 不修改；空串 = 清空
        if (request.getName() != null) {
            entity.setName(normalizeName(request.getName()));
        }

        JwtAccountEntity saved = jwtAccountRepository.save(entity);
        log.info("Updated JWT account: {}", username);
        return convertToDTO(saved);
    }

    /**
     * 删除账户，并级联清理该账号名下关联数据（密钥 + users 维组织额度）。
     *
     * <p>关联存储异构（密钥=内存缓存+文件落盘、额度=配置存储、账号=JPA），
     * 无法纳入同一事务；因此顺序固定为<b>先删账号（本事务提交）后清关联</b>：
     * 账号删除失败时不动任何关联（零损失），成功后关联清理尽力而为。</p>
     */
    @Transactional
    public void deleteAccount(final String username) {
        final boolean deleted = jwtAccountRepository.findByUsername(username)
                .map(entity -> {
                    jwtAccountRepository.delete(entity);
                    return true;
                })
                .orElse(false);
        if (deleted) {
            log.info("Deleted JWT account: {}", username);
            cascadeCleanup(username);
        }
        invalidateCachedStatus(username);
    }

    /**
     * 级联清理账号名下密钥与用户额度（账号已删除后调用，尽力而为）。
     *
     * <p>失败仅留孤儿密钥/额度：孤儿额度指向不存在用户、不参与额度判定，
     * 孤儿密钥可由管理员手工清理——均优于旧前端编排顺序（先删关联后删账号）
     * 中途失败留下的「关联已删、账号还在」不可逆中间态。</p>
     */
    private void cascadeCleanup(final String username) {
        final ApiKeyService apiKeyService = apiKeyServiceProvider != null
                ? apiKeyServiceProvider.getIfAvailable() : null;
        if (apiKeyService != null) {
            try {
                final List<String> keyIds = apiKeyService.getApiKeyCache().values().stream()
                        .filter(ak -> username.equals(effectiveHolderOf(ak)))
                        .map(org.unreal.modelrouter.auth.security.config.properties.ApiKey::getKeyId)
                        .toList();
                for (final String kid : keyIds) {
                    try {
                        apiKeyService.deleteApiKey(kid, "account-delete:" + username)
                                .block(java.time.Duration.ofSeconds(5));
                    } catch (Exception e) {
                        log.warn("级联删除密钥失败（孤儿密钥可手工清理）: key={}, cause={}",
                                kid, e.toString());
                    }
                }
            } catch (Exception e) {
                log.warn("级联清理密钥失败: username={}, cause={}", username, e.toString());
            }
        }
        if (scopeQuotaStore != null) {
            try {
                scopeQuotaStore.delete(
                        org.unreal.modelrouter.auth.security.quota.ScopeQuotaStore.configKeyFor("users"),
                        username);
            } catch (Exception e) {
                log.warn("级联删除用户额度失败: username={}, cause={}", username, e.toString());
            }
        }
    }

    /** 密钥有效持有人：{@code holder} 优先，为空回落 {@code createdBy}（与 ApiKeyService 口径一致）。 */
    private static String effectiveHolderOf(final org.unreal.modelrouter.auth.security.config.properties.ApiKey ak) {
        final String holder = ak.getHolder();
        return holder != null && !holder.isBlank() ? holder : ak.getCreatedBy();
    }

    /** 账户状态变更后清缓存；未装配守卫（如极简单测上下文）时静默跳过。 */
    private void invalidateCachedStatus(final String username) {
        if (accountStatusGuard != null) {
            accountStatusGuard.invalidate(username);
        }
    }

    /**
     * 验证密码
     */
    public boolean verifyPassword(final String username, final String password) {
        return jwtAccountRepository.findByUsername(username)
                .map(entity -> passwordEncoder.matches(password, entity.getPassword()))
                .orElse(false);
    }

    /**
     * 切换账户状态
     */
    @Transactional
    public JwtAccountDTO toggleAccountStatus(final String username, final boolean enabled) {
        JwtAccountEntity entity = jwtAccountRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Account not found: " + username));
        entity.setEnabled(enabled);
        JwtAccountEntity saved = jwtAccountRepository.save(entity);
        invalidateCachedStatus(username);
        log.info("Toggled JWT account status: {} -> {}", username, enabled);
        return convertToDTO(saved);
    }

    /**
     * 获取全部部门/组织候选项（去重、按名称排序）。
     *
     * <p>供账号页部门下拉与「团队用量」部门维度筛选使用，避免前端硬编码部门清单。
     * 候选 = 账号表历史部门（手动填写）+ 企业版 SPI 注入的已同步组织名。
     * 社区版无 SPI Bean 时退化为历史部门，与既有行为一致。</p>
     */
    public List<String> getDepartments() {
        // TreeSet 同时去重 + 排序，替代原 distinct().sorted()
        final TreeSet<String> result = jwtAccountRepository.findAll().stream()
                .map(JwtAccountEntity::getDepartment)
                .filter(d -> d != null && !d.isBlank())
                .map(String::trim)
                .filter(d -> !d.isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));

        if (departmentOptionsProvider != null) {
            try {
                final List<String> extra = departmentOptionsProvider.extraDepartments();
                if (extra != null) {
                    extra.stream()
                            .filter(Objects::nonNull)
                            .map(String::trim)
                            .filter(d -> !d.isEmpty())
                            .forEach(result::add);
                }
            } catch (RuntimeException e) {
                // fail-soft：企业 SPI 故障不得拖垮账号页部门端点
                log.warn("部门候选扩展点调用失败，仅返回账号历史部门: {}", e.toString());
            }
        }
        return List.copyOf(result);
    }

    /**
     * 归一化部门：去空白，空串归 null（表示「未分配部门」）。
     */
    private static String normalizeDepartment(final String department) {
        if (department == null) {
            return null;
        }
        final String trimmed = department.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 归一化姓名：去空白，空串归 null（表示「未填写」）。
     */
    private static String normalizeName(final String name) {
        if (name == null) {
            return null;
        }
        final String trimmed = name.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private JwtAccountDTO convertToDTO(final JwtAccountEntity entity) {
        List<Object> roles = List.of();
        try {
            if (entity.getRoles() != null) {
                roles = objectMapper.readValue(entity.getRoles(), List.class);
            }
        } catch (JsonProcessingException e) {
            log.warn("Failed to parse roles for user: {}", entity.getUsername());
        }

        return JwtAccountDTO.builder()
                .id(entity.getId())
                .username(entity.getUsername())
                .roles(roles)
                .department(entity.getDepartment())
                .name(entity.getName())
                .enabled(entity.getEnabled() != null ? entity.getEnabled() : true)
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
