package com.forge.modelgateway.embedding;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.modelgateway.routing.ModelRouter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** OpenAI 兼容批量向量化：摄取与检索统一走模型网关。 */
@RestController
@RequestMapping("/v1")
public class EmbeddingController {

    private static final int MAX_BATCH = 64;

    private final ModelRouter router;

    public EmbeddingController(ModelRouter router) {
        this.router = router;
    }

    @PostMapping("/embeddings")
    public Mono<Map<String, Object>> embeddings(@RequestBody EmbeddingRequest request) {
        List<String> inputs = toInputs(request.input());
        if (inputs.isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "input 不能为空");
        }
        if (inputs.size() > MAX_BATCH) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "单次向量化不能超过 " + MAX_BATCH + " 条");
        }
        return Mono.fromCallable(() -> router.embed(inputs))
                .subscribeOn(Schedulers.boundedElastic())
                .map(vectors -> response(inputs, vectors));
    }

    private Map<String, Object> response(List<String> inputs, List<float[]> vectors) {
        List<Map<String, Object>> data = new ArrayList<>(vectors.size());
        for (int i = 0; i < vectors.size(); i++) {
            data.add(Map.of(
                    "object", "embedding",
                    "index", i,
                    "embedding", vectors.get(i)));
        }
        long tokens = Math.max(1, inputs.stream().mapToLong(String::length).sum() / 4);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("object", "list");
        body.put("data", data);
        body.put("model", router.embeddingAlias());
        body.put("usage", Map.of("prompt_tokens", tokens, "total_tokens", tokens));
        body.put("x_forge", Map.of(
                "provider", router.activeProvider().id(),
                "mock", router.mockMode(),
                "upstreamModel", router.embeddingModel()));
        return body;
    }

    private List<String> toInputs(JsonNode input) {
        if (input == null || input.isNull()) {
            return List.of();
        }
        if (input.isTextual()) {
            return List.of(input.asText());
        }
        if (!input.isArray()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "input 必须是字符串或字符串数组");
        }
        List<String> inputs = new ArrayList<>(input.size());
        for (JsonNode item : input) {
            if (!item.isTextual()) {
                throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "input 数组元素必须是字符串");
            }
            inputs.add(item.asText());
        }
        return inputs;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EmbeddingRequest(String model, JsonNode input, Integer dimensions) {
    }
}
