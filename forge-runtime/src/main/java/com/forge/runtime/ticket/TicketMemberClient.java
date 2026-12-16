package com.forge.runtime.ticket;

import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.identity.MemberView;
import com.forge.runtime.config.MemberDirectoryProperties;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 读取 forge-api 的租户成员目录。cp schema 归 forge-api 所有，运行时只通过内部接口访问，
 * 不直连 cp."user"，避免跨域越权。目录不可用时降级为空（只影响显示名与选人列表），
 * 但指派到非当前用户会因无法确认成员而拒绝。
 */
@Component
public class TicketMemberClient {

    private static final Logger log = LoggerFactory.getLogger(TicketMemberClient.class);

    private final WebClient webClient;
    private final ForgeProperties forgeProperties;
    private final MemberDirectoryProperties properties;

    public TicketMemberClient(ForgeProperties forgeProperties, MemberDirectoryProperties properties) {
        this.forgeProperties = forgeProperties;
        this.properties = properties;
        this.webClient = WebClient.builder().baseUrl(properties.baseUrl()).build();
    }

    public List<MemberView> list(TenantContext tenant) {
        try {
            return webClient.get()
                    .uri("/internal/v1/members")
                    .header("X-Forge-Internal-Token", forgeProperties.internal().token())
                    .header("X-Forge-Tenant", tenant.tenantId().toString())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToFlux(MemberView.class)
                    .collectList()
                    .block(Duration.ofMillis(properties.timeoutMs()));
        } catch (RuntimeException ex) {
            log.warn("成员目录读取失败 tenant={}：{}", tenant.tenantId(), ex.getMessage());
            return List.of();
        }
    }

    public Optional<MemberView> find(TenantContext tenant, UUID userId) {
        if (userId == null) {
            return Optional.empty();
        }
        return list(tenant).stream().filter(member -> userId.equals(member.id())).findFirst();
    }

    public String displayName(TenantContext tenant, UUID userId) {
        if (userId == null) {
            return "未指派";
        }
        return find(tenant, userId).map(MemberView::displayName)
                .filter(name -> name != null && !name.isBlank())
                .orElseGet(() -> "用户 " + userId.toString().substring(0, 8));
    }
}
