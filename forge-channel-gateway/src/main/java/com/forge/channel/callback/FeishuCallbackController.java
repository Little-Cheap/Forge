package com.forge.channel.callback;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 飞书事件与卡片回调入口：/channels/feishu/{tenantId}/{accountKey}/events。
 *
 * <p>URL 显式携带租户，服务端仍从应用配置校验租户与 accountKey，不凭 URL 信任；
 * 验签、解密、落库后立即 ACK，消息处理异步执行。
 */
@RestController
@RequestMapping("/channels/feishu")
public class FeishuCallbackController {

    private final ChannelCallbackService callbackService;
    private final com.forge.channel.config.ChannelProperties properties;

    public FeishuCallbackController(ChannelCallbackService callbackService,
                                    com.forge.channel.config.ChannelProperties properties) {
        this.callbackService = callbackService;
        this.properties = properties;
    }

    @PostMapping("/{tenantId}/{accountKey}/events")
    public Mono<ResponseEntity<Object>> receive(@PathVariable UUID tenantId,
                                                @PathVariable String accountKey,
                                                @RequestHeader HttpHeaders headers,
                                                @RequestBody(required = false) byte[] body) {
        if (body == null || body.length == 0) {
            throw ForgeException.badRequest(ErrorCodes.CHANNEL_EVENT_INVALID, "飞书回调报文为空");
        }
        if (body.length > properties.callbackMaxBodyBytes()) {
            throw ForgeException.badRequest(ErrorCodes.CHANNEL_EVENT_INVALID,
                    "飞书回调报文超过 " + properties.callbackMaxBodyBytes() + " 字节");
        }
        String rawBody = new String(body, java.nio.charset.StandardCharsets.UTF_8);
        return blocking(() -> callbackService.receive(tenantId, accountKey, headers, rawBody))
                .map(result -> ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(result));
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }

    /** 旧的无租户路径明确拒绝，避免把 accountKey 当成全局唯一造成跨租户串扰。 */
    @PostMapping("/{accountKey}/events")
    public Mono<ResponseEntity<Object>> legacy(@PathVariable String accountKey) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(java.util.Map.of("code", "CHANNEL_CALLBACK_URL_REQUIRED",
                        "message", "请使用租户级回调地址 /channels/feishu/{tenantId}/{accountKey}/events")));
    }
}
