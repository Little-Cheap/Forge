package com.forge.channel.outbound;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.WeComAppConfig;
import com.forge.channel.app.WeComAppLookup;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.config.WeComProperties;
import com.forge.channel.wecom.WeComApiClient;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 企业微信出站消息：先落 ch.outbound_message（PENDING）再异步发送，
 * 失败按 1s/5s/30s 退避重试，达到上限置 dead 并审计，绝不假报成功。
 *
 * <p>当前为进程内重试，进程重启后未发送的消息保留 pending，
 * 与飞书渠道一致，后续由统一 Outbox Worker 托管。
 */
@Service
public class WeComOutboundService {

    private static final Logger log = LoggerFactory.getLogger(WeComOutboundService.class);

    private final WeComOutboundRepository repository;
    private final WeComAppLookup appService;
    private final WeComApiClient apiClient;
    private final WeComProperties weComProperties;
    private final ChannelAuditClient auditClient;
    private final ObjectMapper objectMapper;

    public WeComOutboundService(WeComOutboundRepository repository, WeComAppLookup appService,
                                WeComApiClient apiClient, WeComProperties weComProperties,
                                ChannelAuditClient auditClient, ObjectMapper objectMapper) {
        this.repository = repository;
        this.appService = appService;
        this.apiClient = apiClient;
        this.weComProperties = weComProperties;
        this.auditClient = auditClient;
        this.objectMapper = objectMapper;
    }

    public boolean enqueueText(TenantContext tenant, WeComAppConfig app, String receiveIdType,
                               String receiveId, String replyTo, String text, String notifyKey) {
        return enqueue(tenant, app, receiveIdType, receiveId, replyTo, "text", text, null,
                text, notifyKey);
    }

    public boolean enqueueMarkdown(TenantContext tenant, WeComAppConfig app, String receiveIdType,
                                   String receiveId, String replyTo, String markdown,
                                   String notifyKey) {
        return enqueue(tenant, app, receiveIdType, receiveId, replyTo, "markdown", markdown, null,
                markdown, notifyKey);
    }

    /** 模板卡片：群聊（chatid）不支持模板卡片，自动降级为 markdown 文本。 */
    public boolean enqueueCard(TenantContext tenant, WeComAppConfig app, String receiveIdType,
                               String receiveId, String replyTo, Map<String, Object> card,
                               String fallbackText, String notifyKey) {
        boolean chat = WeComApiClient.CHAT_ID.equals(receiveIdType);
        return enqueue(tenant, app, receiveIdType, receiveId, replyTo,
                chat ? "markdown" : "template_card", chat ? fallbackText : null, card,
                fallbackText, notifyKey);
    }

    /**
     * 分段答案按顺序发送：先整批落库，再在同一个异步任务里逐条发送，
     * 避免多条消息并发导致用户看到乱序片段。
     */
    public void enqueueMarkdownBatch(TenantContext tenant, WeComAppConfig app,
                                     String receiveIdType, String receiveId, String replyTo,
                                     List<String> segments, String notifyKeyPrefix) {
        List<UUID> ids = new ArrayList<>();
        for (int index = 0; index < segments.size(); index += 1) {
            WeComOutboundRepository.WeComOutboundMessage message =
                    new WeComOutboundRepository.WeComOutboundMessage(
                            Uuid7.generate(), tenant.tenantId(), app.id(), receiveIdType,
                            receiveId, replyTo, "markdown", segments.get(index), null,
                            notifyKeyPrefix + ":" + (index + 1), "pending", 0);
            if (repository.insert(message)) {
                ids.add(message.id());
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        Mono.fromRunnable(() -> ids.forEach(id -> sendWithRetry(tenant.tenantId(), id)))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe();
    }

    private boolean enqueue(TenantContext tenant, WeComAppConfig app, String receiveIdType,
                            String receiveId, String replyTo, String msgType, String content,
                            Map<String, Object> card, String fallbackText, String notifyKey) {
        WeComOutboundRepository.WeComOutboundMessage message =
                new WeComOutboundRepository.WeComOutboundMessage(
                        Uuid7.generate(), tenant.tenantId(), app.id(), receiveIdType, receiveId,
                        replyTo, msgType, content, card == null ? null : writeJson(card),
                        notifyKey, "pending", 0);
        boolean inserted = repository.insert(message);
        if (!inserted) {
            return false;
        }
        Mono.fromRunnable(() -> sendWithRetry(tenant.tenantId(), message.id()))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe();
        return true;
    }

    /** 发送并重试；供异步任务与集成测试直接调用。 */
    public void sendWithRetry(UUID tenantId, UUID outboundId) {
        int maxAttempts = Math.max(weComProperties.outboundMaxAttempts(), 1);
        for (int attempt = 1; attempt <= maxAttempts; attempt += 1) {
            WeComOutboundRepository.WeComOutboundMessage row =
                    repository.load(tenantId, outboundId).orElse(null);
            if (row == null || row.terminal()) {
                return;
            }
            WeComAppConfig app = appService.findById(systemTenant(tenantId), row.appId())
                    .orElse(null);
            if (app == null || !app.hasCredentials()) {
                repository.markFailed(tenantId, outboundId, row.retryCount(),
                        "渠道应用未配置 CorpID / AgentId / Secret", 0, true);
                auditFailure(tenantId, row, "渠道应用未配置 CorpID / AgentId / Secret");
                return;
            }
            repository.markSending(tenantId, outboundId);
            try {
                String providerMessageId = dispatch(app, row);
                repository.markSent(tenantId, outboundId, providerMessageId);
                return;
            } catch (RuntimeException ex) {
                int retryCount = row.retryCount() + 1;
                boolean last = attempt >= maxAttempts;
                long backoff = weComProperties.backoffMillis(attempt);
                repository.markFailed(tenantId, outboundId, retryCount, ex.getMessage(),
                        backoff / 1000.0, last);
                if (last) {
                    auditFailure(tenantId, row, ex.getMessage());
                    log.warn("企业微信出站消息最终失败 outbound={} receive={}：{}", row.id(),
                            row.receiveId(), ex.getMessage());
                    return;
                }
                sleep(backoff);
            }
        }
    }

    private String dispatch(WeComAppConfig app, WeComOutboundRepository.WeComOutboundMessage row) {
        return switch (row.msgType() == null ? "text" : row.msgType()) {
            case "markdown" -> apiClient.sendMarkdown(app, row.receiveIdType(), row.receiveId(),
                    row.content());
            case "template_card" -> WeComApiClient.CHAT_ID.equals(row.receiveIdType())
                    ? apiClient.sendMarkdown(app, row.receiveIdType(), row.receiveId(),
                    row.content())
                    : apiClient.sendTemplateCard(app, row.receiveIdType(), row.receiveId(),
                    readCard(row.cardJson()));
            default -> apiClient.sendText(app, row.receiveIdType(), row.receiveId(), row.content());
        };
    }

    private void auditFailure(UUID tenantId, WeComOutboundRepository.WeComOutboundMessage row,
                              String error) {
        auditClient.record(systemTenant(tenantId), "system", "channel.message.send_failed",
                "outbound_message", row.id().toString(), "error", truncate(error),
                Map.of("channelType", "wecom", "msgType", String.valueOf(row.msgType()),
                        "retryCount", row.retryCount()));
    }

    private Map<String, Object> readCard(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            throw new IllegalStateException("出站卡片解析失败", ex);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("出站卡片序列化失败", ex);
        }
    }

    private TenantContext systemTenant(UUID tenantId) {
        return new TenantContext(tenantId, null, null, java.util.Set.of(), java.util.Set.of(),
                com.forge.common.tenant.IsolationLevel.L0, null);
    }

    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }
}
