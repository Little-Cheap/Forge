package com.forge.channel.channel;

import com.forge.common.error.ForgeException;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * 渠道回调入口骨架。M6 实现验签、3 秒 ACK、幂等去重与异步处理。
 */
@RestController
@RequestMapping("/channels")
public class ChannelWebhookController {

    private static final String MESSAGE = "渠道回调处理将在 M6 里程碑实现";

    @PostMapping("/{channelType}/{accountKey}/events")
    public Mono<Void> receive(@PathVariable String channelType,
                              @PathVariable String accountKey,
                              @RequestHeader Map<String, String> headers,
                              @RequestBody(required = false) String body) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }
}
