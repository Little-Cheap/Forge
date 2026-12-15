package com.forge.runtime.approval;

import com.forge.common.error.ForgeException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** 审批接口骨架（M5 实现）。审批并发只允许一次决策的约束在 M5 落地。 */
@RestController
@RequestMapping("/api/v1/approvals")
public class ApprovalController {

    private static final String MESSAGE = "审批能力将在 M5 里程碑实现";

    @GetMapping
    public Mono<Void> list() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/{id}/decision")
    public Mono<Void> decide(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }
}
