package com.forge.channel.callback;

import com.forge.channel.config.ChannelProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 企业微信回调入口：/channels/wecom/{tenantId}/{accountKey}/events。
 *
 * <p>GET 用于配置「接收消息服务器」时的 URL 校验，返回解密后的 echostr 明文；
 * POST 校验 msg_signature、解密、落库后立即 200 空响应，满足 5 秒 ACK 要求。
 * URL 显式携带租户，服务端仍从应用配置校验租户与 accountKey，不凭 URL 信任。
 */
@RestController
@RequestMapping("/channels/wecom")
public class WeComCallbackController {

    private final WeComCallbackService callbackService;
    private final ChannelProperties properties;

    public WeComCallbackController(WeComCallbackService callbackService,
                                   ChannelProperties properties) {
        this.callbackService = callbackService;
        this.properties = properties;
    }

    @GetMapping("/{tenantId}/{accountKey}/events")
    public Mono<ResponseEntity<String>> verify(@PathVariable UUID tenantId,
                                               @PathVariable String accountKey,
                                               @RequestParam(name = "msg_signature", required = false)
                                               String signature,
                                               @RequestParam(name = "timestamp", required = false)
                                               String timestamp,
                                               @RequestParam(name = "nonce", required = false) String nonce,
                                               @RequestParam(name = "echostr", required = false) String echostr) {
        if (echostr == null || echostr.isBlank()) {
            throw ForgeException.badRequest(ErrorCodes.CHANNEL_EVENT_INVALID,
                    "企业微信 URL 校验缺少 echostr");
        }
        return blocking(() -> callbackService.verifyUrl(tenantId, accountKey, signature,
                        timestamp, nonce, echostr))
                .map(plain -> ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(plain));
    }

    @PostMapping("/{tenantId}/{accountKey}/events")
    public Mono<ResponseEntity<Void>> receive(@PathVariable UUID tenantId,
                                              @PathVariable String accountKey,
                                              @RequestParam(name = "msg_signature", required = false)
                                              String signature,
                                              @RequestParam(name = "timestamp", required = false)
                                              String timestamp,
                                              @RequestParam(name = "nonce", required = false) String nonce,
                                              @RequestBody(required = false) byte[] body) {
        if (body == null || body.length == 0) {
            throw ForgeException.badRequest(ErrorCodes.CHANNEL_EVENT_INVALID,
                    "企业微信回调报文为空");
        }
        if (body.length > properties.callbackMaxBodyBytes()) {
            throw ForgeException.badRequest(ErrorCodes.CHANNEL_EVENT_INVALID,
                    "企业微信回调报文超过 " + properties.callbackMaxBodyBytes() + " 字节");
        }
        String rawBody = new String(body, StandardCharsets.UTF_8);
        return blocking(() -> {
            callbackService.receive(tenantId, accountKey, signature, timestamp, nonce, rawBody);
            return ResponseEntity.ok().build();
        });
    }

    /** 旧的无租户路径明确拒绝，避免把 accountKey 当成全局唯一造成跨租户串扰。 */
    @PostMapping("/{accountKey}/events")
    public Mono<ResponseEntity<Object>> legacy(@PathVariable String accountKey) {
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("code", "CHANNEL_CALLBACK_URL_REQUIRED",
                        "message", "请使用租户级回调地址 /channels/wecom/{tenantId}/{accountKey}/events")));
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
