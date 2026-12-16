package com.forge.channel.identity;

import com.forge.channel.config.ChannelProperties;
import com.forge.common.config.ForgeProperties;
import com.forge.contracts.identity.ChannelMemberView;
import com.forge.contracts.identity.ResolveMemberRequest;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * 调用 forge-api 内部成员接口完成飞书身份匹配。cp schema 归控制面所有，
 * 渠道网关不直连 cp."user"，避免跨服务越权与 RLS 绕过。
 */
@Component
public class ChannelMemberClient {

    private static final Logger log = LoggerFactory.getLogger(ChannelMemberClient.class);

    private final WebClient webClient;
    private final ForgeProperties forgeProperties;
    private final ChannelProperties properties;

    public ChannelMemberClient(ForgeProperties forgeProperties, ChannelProperties properties) {
        this.forgeProperties = forgeProperties;
        this.properties = properties;
        this.webClient = WebClient.builder().baseUrl(properties.apiBaseUrl()).build();
    }

    public ChannelMemberView resolve(UUID tenantId, ResolveMemberRequest request) {
        return webClient.post()
                .uri("/internal/v1/members/resolve")
                .header("X-Forge-Internal-Token", forgeProperties.internal().token())
                .header("X-Forge-Tenant", tenantId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .retrieve()
                .onStatus(status -> status.value() == 404,
                        response -> Mono.error(new MemberNotFoundException("未匹配到平台用户")))
                .bodyToMono(ChannelMemberView.class)
                .block(Duration.ofMillis(properties.apiTimeoutMs()));
    }

    public Optional<ChannelMemberView> find(UUID tenantId, UUID userId) {
        try {
            ChannelMemberView member = webClient.get()
                    .uri("/internal/v1/members/{id}", userId)
                    .header("X-Forge-Internal-Token", forgeProperties.internal().token())
                    .header("X-Forge-Tenant", tenantId.toString())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .onStatus(status -> status.value() == 404, response -> Mono.empty())
                    .bodyToMono(ChannelMemberView.class)
                    .block(Duration.ofMillis(properties.apiTimeoutMs()));
            return Optional.ofNullable(member);
        } catch (RuntimeException ex) {
            log.warn("读取渠道成员失败 tenant={} user={}：{}", tenantId, userId, ex.getMessage());
            return Optional.empty();
        }
    }

    public static class MemberNotFoundException extends RuntimeException {
        public MemberNotFoundException(String message) {
            super(message);
        }
    }
}
