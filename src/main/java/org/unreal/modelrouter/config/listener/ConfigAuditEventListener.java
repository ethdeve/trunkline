package org.unreal.modelrouter.config.listener;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.config.event.AuditLogEvent;
import org.unreal.modelrouter.persistence.jpa.entity.ConfigAuditLogEntity;
import org.unreal.modelrouter.persistence.jpa.repository.ConfigAuditLogRepository;

import java.time.Instant;
import java.util.Map;

/**
 * 配置审计事件落库（P9-3）。
 *
 * <p>写入 {@code config_audit_log}。V13 迁移只给这张表加了 trace_id；
 * {@code config_change_audit_log} 是另一条链路，由 ConfigChangeAuditServiceImpl 写入。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class ConfigAuditEventListener {

    private static final String TRACE_ID_KEY = "traceId";

    private final ConfigAuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    @Autowired
    public ConfigAuditEventListener(final ConfigAuditLogRepository auditLogRepository,
                                    final ObjectMapper objectMapper) {
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
    }

    @Async
    @EventListener
    public void onAuditLog(final AuditLogEvent event) {
        log.info("AuditLog: operation={}, entityType={}, entityId={}, userId={}",
            event.operation(), event.entityType(), event.entityId(), event.userId());
        persist(event);
    }

    private void persist(final AuditLogEvent event) {
        try {
            final ConfigAuditLogEntity entity = new ConfigAuditLogEntity();
            entity.setChangeType(event.operation());
            entity.setEntityType(event.entityType());
            entity.setEntityId(event.entityId());
            entity.setUserId(event.userId());
            entity.setTimestamp(event.timestamp() != null ? event.timestamp() : Instant.now());

            final Map<String, Object> data = event.data();
            if (data != null && !data.isEmpty()) {
                entity.setDescription(objectMapper.writeValueAsString(data));
                final Object traceId = data.get(TRACE_ID_KEY);
                if (traceId != null && !String.valueOf(traceId).isBlank()) {
                    entity.setTraceId(String.valueOf(traceId));
                }
            }

            auditLogRepository.save(entity);
            log.debug("审计日志已落库: id={}, traceId={}", entity.getId(), entity.getTraceId());
        } catch (JsonProcessingException e) {
            // 审计失败不能影响业务响应
            log.error("序列化审计明细失败: operation={}", event.operation(), e);
        } catch (RuntimeException e) {
            log.error("审计日志落库失败: operation={}", event.operation(), e);
        }
    }
}
