package com.forge.runtime.session;

import com.forge.common.error.ForgeException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * 会话接口骨架（M3 实现）。当前统一返回 501，保证契约与网关路由先冻结。
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

    private static final String MESSAGE = "会话能力将在 M3 里程碑实现";

    @PostMapping
    public Mono<Void> create() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @GetMapping
    public Mono<Void> list() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @GetMapping("/{id}")
    public Mono<Void> get(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PatchMapping("/{id}")
    public Mono<Void> update(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @DeleteMapping("/{id}")
    public Mono<Void> delete(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/{id}/messages")
    public Mono<Void> sendMessage(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @GetMapping("/{id}/messages")
    public Mono<Void> messages(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }
}
