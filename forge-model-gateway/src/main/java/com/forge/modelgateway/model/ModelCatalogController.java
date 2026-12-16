package com.forge.modelgateway.model;

import com.forge.modelgateway.routing.ModelRouter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 当前租户可用别名（不暴露供应商密钥与内部路由细节）。 */
@RestController
@RequestMapping("/v1")
public class ModelCatalogController {

    private final ModelRouter router;

    public ModelCatalogController(ModelRouter router) {
        this.router = router;
    }

    @GetMapping("/models")
    public Map<String, Object> models() {
        List<Map<String, Object>> data = new ArrayList<>();
        for (String alias : router.chatAliases()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", alias);
            item.put("object", "model");
            item.put("owned_by", "forge");
            item.put("capabilities", List.of("chat"));
            item.put("provider", router.activeProvider().id());
            item.put("mock", router.mockMode());
            data.add(item);
        }
        Map<String, Object> embedding = new LinkedHashMap<>();
        embedding.put("id", router.embeddingAlias());
        embedding.put("object", "model");
        embedding.put("owned_by", "forge");
        embedding.put("capabilities", List.of("embedding"));
        embedding.put("provider", router.activeProvider().id());
        embedding.put("mock", router.mockMode());
        data.add(embedding);
        return Map.of("object", "list", "data", data);
    }
}
