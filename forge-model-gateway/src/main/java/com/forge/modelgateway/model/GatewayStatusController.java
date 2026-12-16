package com.forge.modelgateway.model;

import com.forge.modelgateway.config.ModelGatewayProperties;
import com.forge.modelgateway.routing.ModelRouter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 网关状态：控制台据此标注当前是 Mock 还是真实供应商，以及别名能力。 */
@RestController
@RequestMapping("/v1")
public class GatewayStatusController {

    private final ModelRouter router;
    private final ModelGatewayProperties properties;

    public GatewayStatusController(ModelRouter router, ModelGatewayProperties properties) {
        this.router = router;
        this.properties = properties;
    }

    @GetMapping("/gateway/status")
    public Map<String, Object> status() {
        List<Map<String, Object>> aliases = new java.util.ArrayList<>();
        for (String alias : router.chatAliases()) {
            aliases.add(Map.of("alias", alias, "kind", "chat"));
        }
        aliases.add(Map.of("alias", router.embeddingAlias(), "kind", "embedding"));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("provider", router.activeProvider().id());
        body.put("mock", router.mockMode());
        body.put("note", router.note());
        body.put("chatModel", router.mockMode()
                ? properties.chatAliases().get(0) : properties.provider().openai().chatModel());
        body.put("embeddingModel", router.embeddingModel());
        body.put("embeddingDimension", properties.embeddingDimension());
        body.put("fallbackToMock", properties.fallbackToMock());
        body.put("aliases", aliases);
        return body;
    }
}
