package com.forge.channel.identity;

import com.forge.common.error.ForgeException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** 渠道身份绑定接口骨架（M6 实现）。 */
@RestController
@RequestMapping("/api/v1/channel-identities")
public class ChannelIdentityController {

    private static final String MESSAGE = "渠道身份映射将在 M6 里程碑实现";

    @GetMapping
    public Mono<Void> list() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/{id}:bind")
    public Mono<Void> bind(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }
}
