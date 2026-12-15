package com.forge.modelgateway.model;

import com.forge.modelgateway.config.MockModelProperties;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 当前租户可用别名。M2 从 cp.model_route 拉取并缓存 30s，M0 使用配置。 */
@RestController
@RequestMapping("/v1")
public class ModelCatalogController {

    private final MockModelProperties properties;

    public ModelCatalogController(MockModelProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/models")
    public Map<String, Object> models() {
        List<Map<String, Object>> data = properties.getAliases().stream()
                .map(alias -> Map.<String, Object>of(
                        "id", alias,
                        "object", "model",
                        "owned_by", "forge",
                        "capabilities", List.of("chat")))
                .toList();
        return Map.of("object", "list", "data", data);
    }
}
