package org.unreal.modelrouter.savings.governance;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;

/**
 * G7 客户端断连审计钩子（T1.3）。
 *
 * <p>WebFlux 在客户端断连时取消响应订阅，取消信号沿响应链向<b>上游</b>传播——
 * 上游 HTTP 调用（Reactor Netty）随之 abort，生成即终止（既有取消传播机制承载，
 * 本卡补挂传播回归测试验收②）。本钩子只负责把断连事件记入审计：
 * 挂载在 {@code ServiceRequestHandler} 链末端的 {@code doOnCancel}，与配额失败
 * 结算并列。</p>
 *
 * <p><b>审计偏离</b>：{@code CLIENT_DISCONNECT} 不在 AuditEventType 31 项可落库枚举，
 * 复用可落库的 {@code SYSTEM_MAINTENANCE} 类型 + action/details 标注（同 C0/T1.1
 * 审计偏离策略）。取消回调运行在 Netty 事件循环上，审计经由响应式链异步完成，
 * 回调内不抛出任何异常（fail-open，不影响取消传播本身）。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class ClientDisconnectAuditor {

    /** 断连审计动作标注（复用可落库 SYSTEM_MAINTENANCE 类型）。 */
    public static final String ACTION_CLIENT_DISCONNECT = "CLIENT_DISCONNECT";

    private final ObjectProvider<SecurityAuditService> auditProvider;

    public ClientDisconnectAuditor(final ObjectProvider<SecurityAuditService> auditProvider) {
        this.auditProvider = auditProvider;
    }

    /**
     * 记录一次客户端断连（fire-and-forget；任何异常吞掉，不影响取消传播）。
     *
     * @param httpRequest 断连的请求（可为 null）
     */
    public void record(final ServerHttpRequest httpRequest) {
        try {
            final SecurityAuditService audit = auditProvider != null
                    ? auditProvider.getIfAvailable() : null;
            if (audit == null) {
                return;
            }
            final String taskId = header(httpRequest, TaskAttributionFilter.H_TASK_ID);
            final String taskType = header(httpRequest,
                    OutputBudgetPolicy.TASK_TYPE_HEADER);
            final String businessLine = header(httpRequest, TaskAttributionFilter.H_BUSINESS_LINE);
            final String path = httpRequest != null && httpRequest.getPath() != null
                    ? String.valueOf(httpRequest.getPath()) : "unknown";
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventType("SYSTEM_MAINTENANCE")
                    .action(ACTION_CLIENT_DISCONNECT)
                    .resource("client-disconnect")
                    .details("CLIENT_DISCONNECT path=" + path + ", taskId=" + taskId
                            + ", taskType=" + taskType + ", businessLine=" + businessLine)
                    .success(true)
                    .build();
            audit.recordEvent(event).subscribe(
                    v -> { },
                    e -> log.debug("CLIENT_DISCONNECT 审计失败: {}", e.toString()));
        } catch (final RuntimeException e) {
            log.debug("发送 CLIENT_DISCONNECT 审计异常: {}", e.toString());
        }
    }

    private static String header(final ServerHttpRequest request, final String name) {
        if (request == null || request.getHeaders() == null) {
            return null;
        }
        return request.getHeaders().getFirst(name);
    }
}
