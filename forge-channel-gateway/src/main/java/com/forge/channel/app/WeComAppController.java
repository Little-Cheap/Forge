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
 * 控制台企业微信配置接口。写操作要求渠道管理员/租户管理员并经审计留痕；
 * 读取只返回配置状态与密钥掩码，永远不返回明文。
 */
@RestController
@RequestMapping("/api/v1/channel-apps/wecom")
public class WeComAppController {

    private final WeComAppService appService;

    public WeComAppController(WeComAppService appService) {
        this.appService = appService;
    }

    @GetMapping
    public Mono<WeComAppView> get(ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.get(tenant));
    }

    @PutMapping
    public Mono<WeComAppView> save(@Valid @RequestBody SaveWeComAppRequest request,
                                   ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.save(tenant, request));
    }

    @GetMapping("/status")
    public Mono<ChannelStatusView> status(ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.status(tenant));
    }

    @PostMapping("/selfcheck")
    public Mono<ChannelStatusView> selfcheck(ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.selfcheck(tenant));
    }

    @PostMapping("/test")
    public Mono<TestSendResult> testSend(@Valid @RequestBody WeComTestSendRequest request,
                                         ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> appService.testSend(tenant, request));
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
