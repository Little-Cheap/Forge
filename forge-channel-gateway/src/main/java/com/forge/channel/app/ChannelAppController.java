package com.forge.channel.app;

import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextWebSupport;
import jakarta.validation.Valid;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 控制台渠道配置接口。所有写操作要求渠道管理员/租户管理员，并经审计接口留痕；
 * 读取只返回配置状态与密钥掩码。
 */
@RestController
@RequestMapping("/api/v1/channel-apps")
public class ChannelAppController {

    private final ChannelAppService appService;

    public ChannelAppController(ChannelAppService appService) {
        this.appService = appService;
    }

    @GetMapping
    public Mono<List<ChannelAppView>> list(ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> List.of(appService.get(tenant)));
    }

    @GetMapping("/feishu")
    public Mono<ChannelAppView> get(ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.get(tenant));
    }

    @PutMapping("/feishu")
    public Mono<ChannelAppView> save(@Valid @RequestBody SaveChannelAppRequest request,
                                     ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.save(tenant, request));
    }

    @GetMapping("/feishu/status")
    public Mono<ChannelStatusView> status(ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.status(tenant));
    }

    @PostMapping("/feishu/selfcheck")
    public Mono<ChannelStatusView> selfcheck(ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.selfcheck(tenant));
    }

    @PostMapping("/feishu/test")
    public Mono<TestSendResult> testSend(@Valid @RequestBody TestSendRequest request,
                                         ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.testSend(tenant, request));
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
