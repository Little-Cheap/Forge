package com.forge.modelgateway.internal;

import com.forge.common.error.ForgeException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** 内部用量与凭据校验接口骨架（M2 实现）。 */
@RestController
@RequestMapping("/internal/v1")
public class InternalUsageController {

    private static final String MESSAGE = "用量查询与凭据校验将在 M2 里程碑实现";

    @GetMapping("/usage")
    public Mono<Void> usage() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/provider-credentials/{id}:validate")
    public Mono<Void> validateCredential() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }
}
