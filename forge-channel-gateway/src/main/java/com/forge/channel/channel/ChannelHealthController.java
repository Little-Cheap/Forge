package com.forge.channel.channel;

import com.forge.common.config.ForgeProperties;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.actuate.health.CompositeHealth;
import org.springframework.boot.actuate.health.HealthComponent;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 渠道健康检查（契约见 08 文档第 11.3 节）。
 * Actuator 的 HealthEndpoint 是阻塞 API，放到 boundedElastic 执行，避免阻塞事件循环。
 */
@RestController
public class ChannelHealthController {

    private final HealthEndpoint healthEndpoint;
    private final ChannelAdapterRegistry adapterRegistry;
    private final ForgeProperties properties;

    public ChannelHealthController(HealthEndpoint healthEndpoint, ChannelAdapterRegistry adapterRegistry,
                                   ForgeProperties properties) {
        this.healthEndpoint = healthEndpoint;
        this.adapterRegistry = adapterRegistry;
        this.properties = properties;
    }

    @GetMapping("/channels/health")
    public Mono<Map<String, Object>> health() {
        return Mono.fromCallable(healthEndpoint::health)
                .subscribeOn(Schedulers.boundedElastic())
                .map(this::toBody);
    }

    private Map<String, Object> toBody(HealthComponent component) {
        Map<String, Object> checks = new LinkedHashMap<>();
        if (component instanceof CompositeHealth composite && composite.getComponents() != null) {
            composite.getComponents().forEach((name, child) ->
                    checks.put(name, child.getStatus().getCode()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", component.getStatus().getCode());
        body.put("service", properties.service());
        body.put("env", properties.env());
        body.put("adapters", adapterRegistry.supportedTypes());
        body.put("checks", checks);
        return body;
    }
}
