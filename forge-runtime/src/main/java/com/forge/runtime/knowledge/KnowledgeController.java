package com.forge.runtime.knowledge;

import com.forge.common.error.ForgeException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** 知识库与记忆接口骨架（M4 实现）。检索必须在权限过滤后返回候选。 */
@RestController
@RequestMapping("/api/v1")
public class KnowledgeController {

    private static final String MESSAGE = "知识库与记忆能力将在 M4 里程碑实现";

    @GetMapping("/knowledge-bases")
    public Mono<Void> listKnowledgeBases() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/knowledge-bases")
    public Mono<Void> createKnowledgeBase() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/knowledge-bases/{id}:query")
    public Mono<Void> query(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/documents")
    public Mono<Void> uploadDocument() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/documents/{id}:reindex")
    public Mono<Void> reindex(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @GetMapping("/memories")
    public Mono<Void> listMemories() {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @DeleteMapping("/memories/{id}")
    public Mono<Void> deleteMemory(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }
}
