package com.forge.runtime.run;

import com.forge.common.error.ForgeException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import org.springframework.http.codec.ServerSentEvent;

/** Run 接口骨架（M3 实现）：状态机、租约、检查点、SSE 续传均在 M3 落地。 */
@RestController
@RequestMapping("/api/v1/runs")
public class RunController {

    private static final String MESSAGE = "Run 执行将在 M3 里程碑实现";

    @GetMapping("/{id}")
    public Mono<Void> get(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> events(@PathVariable String id) {
        return Flux.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/{id}:cancel")
    public Mono<Void> cancel(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @PostMapping("/{id}/inputs")
    public Mono<Void> addInput(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }

    @GetMapping("/{id}/artifacts")
    public Mono<Void> artifacts(@PathVariable String id) {
        return Mono.error(ForgeException.notImplemented(MESSAGE));
    }
}
