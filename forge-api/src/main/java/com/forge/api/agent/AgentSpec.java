package com.forge.api.agent;

import java.util.List;
import java.util.Map;

/** Agent spec 的读取工具：spec 为 03 文档声明的 JSON 结构，运行时只读不解释业务含义。 */
public final class AgentSpec {

    private AgentSpec() {
    }

    public static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) map;
            return result;
        }
        return Map.of();
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> asListOfMaps(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).toList();
        }
        return List.of();
    }

    public static List<String> asStringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(item -> item != null && !String.valueOf(item).isBlank())
                    .map(item -> String.valueOf(item).trim()).toList();
        }
        return List.of();
    }

    public static String modelAlias(Map<String, Object> spec) {
        Object alias = asMap(spec.get("model")).get("alias");
        return alias == null || String.valueOf(alias).isBlank() ? "forge-standard" : String.valueOf(alias);
    }

    public static Integer intOf(Map<String, Object> map, String key, Integer fallback) {
        Object value = map.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }
}
