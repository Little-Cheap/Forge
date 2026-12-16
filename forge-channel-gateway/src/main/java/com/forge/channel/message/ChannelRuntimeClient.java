package com.forge.channel.message;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.config.ChannelProperties;
import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.TenantContext;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/**
 * 调用 forge-runtime 的问答与工单接口。身份以映射后的平台用户与角色转发，
 * 运行时仍会做会话归属与工单权限校验，渠道不自行放行。
 */
@Component
public class ChannelRuntimeClient {

    private final WebClient webClient;
    private final WebClient internalClient;
    private final ForgeProperties forgeProperties;
    private final ChannelProperties properties;
    private final ObjectMapper objectMapper;

    public ChannelRuntimeClient(WebClient.Builder builder, ForgeProperties forgeProperties,
                                ChannelProperties properties, ObjectMapper objectMapper) {
        this.forgeProperties = forgeProperties;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.webClient = builder.baseUrl(properties.runtimeBaseUrl()).build();
        this.internalClient = builder.baseUrl(properties.runtimeBaseUrl()).build();
    }

    public SessionView createSession(TenantContext tenant, UUID userId, Set<String> roles, String title) {
        return createSession(tenant, userId, roles, title, "feishu");
    }

    public SessionView createSession(TenantContext tenant, UUID userId, Set<String> roles,
                                     String title, String channel) {
        return webClient.post()
                .uri("/api/v1/sessions")
                .headers(headers -> identityHeaders(headers, tenant, userId, roles))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("title", title == null ? "渠道会话" : title,
                        "channel", channel == null ? "feishu" : channel))
                .retrieve()
                .bodyToMono(SessionView.class)
                .block(Duration.ofMillis(properties.runtimeTimeoutMs()));
    }

    public AskAnswer ask(TenantContext tenant, UUID userId, Set<String> roles, String sessionId,
                         String question) {
        return webClient.post()
                .uri("/api/v1/sessions/{id}/messages", sessionId)
                .headers(headers -> identityHeaders(headers, tenant, userId, roles))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("content", question))
                .retrieve()
                .bodyToMono(AskAnswer.class)
                .block(Duration.ofMillis(properties.runtimeTimeoutMs()));
    }

    public void feedback(TenantContext tenant, UUID userId, Set<String> roles, String messageId,
                         String rating, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rating", rating);
        if (reason != null) {
            body.put("reason", reason);
        }
        webClient.post()
                .uri("/api/v1/messages/{id}/feedback", messageId)
                .headers(headers -> identityHeaders(headers, tenant, userId, roles))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .toBodilessEntity()
                .block(Duration.ofMillis(properties.runtimeTimeoutMs()));
    }

    public TicketSnapshot createTicket(TenantContext tenant, UUID userId, Set<String> roles,
                                       CreateTicketCommand command) {
        RuntimeTicket ticket = internalClient.post()
                .uri("/internal/v1/channel-tickets")
                .header("X-Forge-Internal-Token", forgeProperties.internal().token())
                .header("X-Forge-Tenant", tenant.tenantId().toString())
                .header("X-Forge-User", userId.toString())
                .header("X-Forge-Roles", String.join(",", roles))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(command)
                .retrieve()
                .bodyToMono(RuntimeTicket.class)
                .block(Duration.ofMillis(properties.runtimeTimeoutMs()));
        return ticket == null ? null : ticket.toSnapshot();
    }

    public TicketSnapshot ticket(TenantContext tenant, UUID userId, Set<String> roles, String ticketId) {
        TicketDetail detail = webClient.get()
                .uri("/api/v1/tickets/{id}", ticketId)
                .headers(headers -> identityHeaders(headers, tenant, userId, roles))
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .bodyToMono(TicketDetail.class)
                .block(Duration.ofMillis(properties.runtimeTimeoutMs()));
        return detail == null || detail.ticket() == null ? null : detail.ticket().toSnapshot();
    }

    public TicketSnapshot assign(TenantContext tenant, UUID userId, Set<String> roles,
                                 String ticketId, UUID assigneeId) {
        RuntimeTicket ticket = webClient.post()
                .uri("/api/v1/tickets/{id}:assign", ticketId)
                .headers(headers -> identityHeaders(headers, tenant, userId, roles))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("assigneeId", assigneeId))
                .retrieve()
                .bodyToMono(RuntimeTicket.class)
                .block(Duration.ofMillis(properties.runtimeTimeoutMs()));
        return ticket == null ? null : ticket.toSnapshot();
    }

    public TicketSnapshot transition(TenantContext tenant, UUID userId, Set<String> roles,
                                     String ticketId, String status, String note) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        if (note != null) {
            body.put("note", note);
        }
        RuntimeTicket ticket = webClient.post()
                .uri("/api/v1/tickets/{id}:transition", ticketId)
                .headers(headers -> identityHeaders(headers, tenant, userId, roles))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(RuntimeTicket.class)
                .block(Duration.ofMillis(properties.runtimeTimeoutMs()));
        return ticket == null ? null : ticket.toSnapshot();
    }

    public void comment(TenantContext tenant, UUID userId, Set<String> roles, String ticketId,
                        String body, String visibility) {
        webClient.post()
                .uri("/api/v1/tickets/{id}/comments", ticketId)
                .headers(headers -> identityHeaders(headers, tenant, userId, roles))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("body", body, "visibility", visibility))
                .retrieve()
                .toBodilessEntity()
                .block(Duration.ofMillis(properties.runtimeTimeoutMs()));
    }

    private void identityHeaders(HttpHeaders headers, TenantContext tenant, UUID userId,
                                 Set<String> roles) {
        headers.set("X-Forge-Tenant", tenant.tenantId().toString());
        headers.set("X-Forge-User", userId.toString());
        headers.set("X-Forge-Roles", String.join(",", roles));
        headers.set("X-Request-Id", "channel-" + UUID.randomUUID());
    }

    public RuntimeApiException toApiException(RuntimeException ex) {
        if (ex instanceof WebClientResponseException response) {
            int status = response.getStatusCode().value();
            try {
                JsonNode problem = objectMapper.readTree(response.getResponseBodyAsString());
                return new RuntimeApiException(status, problem.path("code").asText("HTTP_" + status),
                        problem.path("detail").asText(defaultDetail(status)));
            } catch (Exception ignored) {
                return new RuntimeApiException(status, "HTTP_" + status, defaultDetail(status));
            }
        }
        return new RuntimeApiException(500, "RUNTIME_UNAVAILABLE", "运行时暂不可用，请稍后重试");
    }

    private String defaultDetail(int status) {
        if (status == 403) {
            return "当前账号无权执行该操作";
        }
        if (status == 404) {
            return "资源不存在或无权查看";
        }
        if (status == 409) {
            return "资源状态已变化，请刷新后重试";
        }
        return "运行时处理失败";
    }

    public record SessionView(String id, String channel) {
    }

    public record AskAnswer(String messageId, String sessionId, String answer, List<Citation> citations,
                            String confidence, boolean fallback, boolean mock, String model,
                            int latencyMs) {
    }

    public record Citation(int index, String documentTitle, String snippet, double score) {
    }

    public record CreateTicketCommand(UUID userId, String source, String title, String description,
                                      String type, String priority, String sessionId,
                                      String chatId, String chatName, String messageId,
                                      String messageLink) {
    }

    public record TicketSnapshot(String id, String ticketNo, String title, String status,
                                 String priority, String source, String requesterId,
                                 String requesterName, String assigneeId, String assigneeName,
                                 String groupName, String sessionId, OffsetDateTime updatedAt) {
    }

    public record RuntimeTicket(String id, String ticketNo, String title, String status, String priority,
                                String source, String requesterId, String requesterName,
                                String assigneeId, String assigneeName, String groupName,
                                String sessionId, OffsetDateTime updatedAt) {
        public TicketSnapshot toSnapshot() {
            return new TicketSnapshot(id, ticketNo, title, status, priority, source, requesterId,
                    requesterName, assigneeId, assigneeName, groupName, sessionId, updatedAt);
        }
    }

    public record TicketDetail(RuntimeTicket ticket) {
    }

    public static class RuntimeApiException extends RuntimeException {
        private final int status;
        private final String code;

        public RuntimeApiException(int status, String code, String detail) {
            super(detail);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }

        public HttpStatus httpStatus() {
            return HttpStatus.resolve(status) == null ? HttpStatus.BAD_GATEWAY
                    : HttpStatus.valueOf(status);
        }
    }
}
