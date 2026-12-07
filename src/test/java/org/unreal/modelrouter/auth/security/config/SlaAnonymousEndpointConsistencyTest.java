/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.auth.security.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 匿名 /api 端点一致性守卫（P17）。
 *
 * <p>SLA 接入曾在上游真机暴露过：单测直接调 controller/service 全绿，但 SecurityConfiguration
 * permitAll 了、认证排除清单没同步排除，真实请求先吃 401。本守卫读源码把两条配置对齐检查。</p>
 */
@DisplayName("P17 SLA 匿名端点一致性守卫")
class SlaAnonymousEndpointConsistencyTest {

    private static final Path SECURITY_CONFIGURATION =
            Path.of("src/main/java/org/unreal/modelrouter/auth/security/config/SecurityConfiguration.java");

    private static final Pattern PERMIT_ALL_CALL = Pattern.compile(
            "pathMatchers\\(([^)]*)\\)\\.permitAll\\(\\)", Pattern.DOTALL);
    private static final Pattern API_PATH = Pattern.compile("\"(/api/[^\"]+)\"");

    @Test
    @DisplayName("SLA bootstrap/refresh 均匿名可达")
    void slaEndpointsAreAnonymouslyReachable() {
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/api/auth/sla/bootstrap"),
                "POST /api/auth/sla/bootstrap 必须免认证：调用方只有一次性令牌");
        assertTrue(ExcludedPathsConfig.isAuthExcluded("/api/auth/sla/refresh"),
                "POST /api/auth/sla/refresh 必须免认证：调用方只有刷新凭据");
        assertFalse(ExcludedPathsConfig.isAuthExcluded("/api/auth/sla/accounts"),
                "SLA 管理端不能被前缀误放行");
    }

    @Test
    @DisplayName("SecurityConfiguration 中所有 permitAll 的 /api 路径都在认证排除清单")
    void everyPermittedApiPathIsExcluded() throws Exception {
        assertTrue(Files.exists(SECURITY_CONFIGURATION),
                "需在仓库根目录执行测试，找不到 " + SECURITY_CONFIGURATION.toAbsolutePath());
        final String source = Files.readString(SECURITY_CONFIGURATION, StandardCharsets.UTF_8);
        final Set<String> permitted = new LinkedHashSet<>();
        final Matcher calls = PERMIT_ALL_CALL.matcher(source);
        while (calls.find()) {
            final Matcher paths = API_PATH.matcher(calls.group(1));
            while (paths.find()) {
                permitted.add(paths.group(1));
            }
        }
        assertTrue(permitted.size() >= 4,
                "解析失效或 permitAll 端点缺失，实际解析到 " + permitted);

        for (final String path : permitted) {
            assertTrue(ExcludedPathsConfig.isAuthExcluded(path),
                    "端点在 SecurityConfiguration 里 permitAll，却未进 ExcludedPathsConfig: " + path);
        }
    }
}
