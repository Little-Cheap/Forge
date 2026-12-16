package com.forge.runtime.report;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.channel.ChannelReportNotification;
import com.forge.runtime.config.ReportProperties;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 定时报表推送：复用 forge-channel-gateway 的既有出站能力（ch.outbound_message + 重试）。
 * 渠道未配置或接收人未绑定时视为发送失败，由报表运行记录重试，不伪造「已送达」。
 */
@Component
public class ReportChannelNotifier {

    private static final Logger log = LoggerFactory.getLogger(ReportChannelNotifier.class);

    private final WebClient webClient;
    private final ReportProperties properties;
    private final ForgeProperties forgeProperties;

    public ReportChannelNotifier(ReportProperties properties, ForgeProperties forgeProperties) {
        this.properties = properties;
        this.forgeProperties = forgeProperties;
        this.webClient = WebClient.builder().baseUrl(properties.channelGatewayBaseUrl()).build();
    }

    public SendResult send(TenantContext tenant, String eventKey, String title, String summary,
                           List<ReportRecipient> recipients) {
        if (recipients == null || recipients.isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "定时报表至少需要一个接收人");
        }
        List<ChannelReportNotification.ReportRecipient> targets = recipients.stream()
                .map(recipient -> new ChannelReportNotification.ReportRecipient(
                        recipient.type(), recipient.id()))
                .toList();
        ChannelReportNotification notification = new ChannelReportNotification(eventKey, title, summary,
                targets, OffsetDateTime.now(ZoneOffset.UTC));
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> response = webClient.post()
                    .uri("/internal/v1/channel-notifications/report")
                    .header("X-Forge-Internal-Token", forgeProperties.internal().token())
                    .header("X-Forge-Tenant", tenant.tenantId().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(notification)
                    .retrieve()
                    .bodyToMono(Map.class)
                    .block(Duration.ofMillis(properties.channelTimeoutMs()));
            int accepted = response == null ? 0
                    : ((Number) response.getOrDefault("accepted", 0)).intValue();
            String reason = response == null ? null : String.valueOf(response.get("reason"));
            if (accepted <= 0) {
                return new SendResult(false, 0,
                        reason == null || "null".equals(reason) ? "渠道未配置或接收人未绑定飞书身份" : reason);
            }
            return new SendResult(true, accepted, null);
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("定时报表推送失败 tenant={} event={}：{}", tenant.tenantId(), eventKey,
                    ex.getMessage());
            return new SendResult(false, 0, "渠道网关不可用：" + ex.getMessage());
        }
    }

    public record SendResult(boolean sent, int accepted, String reason) {
    }
}
