package com.forge.common.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 轻量 JSON Schema（Draft 2020-12 常用子集）校验器。
 *
 * <p>只覆盖 MCP 工具实际使用的关键字：type/required/properties/additionalProperties/
 * enum/minLength/maxLength/pattern/minimum/maximum/minItems/maxItems/items/
 * anyOf/oneOf/allOf。复杂远程 $ref 不在此解析，注册时会标记为 warning，避免误判成功。
 */
public final class JsonSchemaValidator {

    private static final int MAX_ERRORS = 12;
    private static final Set<String> TYPES = Set.of(
            "object", "array", "string", "number", "integer", "boolean", "null");

    private JsonSchemaValidator() {
    }

    public record Result(boolean valid, List<String> errors, List<String> warnings) {
        public static Result ok(List<String> warnings) {
            return new Result(true, List.of(), warnings == null ? List.of() : List.copyOf(warnings));
        }

        public static Result failed(List<String> errors, List<String> warnings) {
            return new Result(false, List.copyOf(errors), warnings == null ? List.of() : List.copyOf(warnings));
        }
    }

    /** 注册时校验 schema 结构本身，返回阻断错误与提示性告警。 */
    public static Result validateSchema(JsonNode schema) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (schema == null || !schema.isObject()) {
            return Result.failed(List.of("inputSchema 必须是 JSON 对象"), warnings);
        }
        String type = schema.path("type").asText("");
        if (!type.isBlank() && !TYPES.contains(type)) {
            errors.add("inputSchema.type 不合法：" + type);
        }
        if (!type.isBlank() && !"object".equals(type)) {
            warnings.add("MCP 工具入参通常应为 object，当前 type=" + type);
        }
        JsonNode properties = schema.get("properties");
        if (properties != null && !properties.isObject()) {
            errors.add("inputSchema.properties 必须是对象");
        } else if (properties != null) {
            Iterator<Map.Entry<String, JsonNode>> fields = properties.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (!entry.getValue().isObject()) {
                    errors.add("属性 " + entry.getKey() + " 的 schema 必须是对象");
                    continue;
                }
                String propertyType = entry.getValue().path("type").asText("");
                if (!propertyType.isBlank() && !TYPES.contains(propertyType)) {
                    errors.add("属性 " + entry.getKey() + " 的 type 不合法：" + propertyType);
                }
            }
        }
        JsonNode required = schema.get("required");
        if (required != null) {
            if (!required.isArray()) {
                errors.add("inputSchema.required 必须是数组");
            } else {
                required.forEach(item -> {
                    if (!item.isTextual()) {
                        errors.add("inputSchema.required 只能包含字符串");
                    }
                });
            }
        }
        if (schema.path("additionalProperties").isBoolean()
                && schema.path("additionalProperties").asBoolean()) {
            warnings.add("inputSchema.additionalProperties=true 过于宽泛，P0 允许但建议收敛");
        }
        if (schema.has("$ref") || containsRef(schema)) {
            warnings.add("schema 含 $ref，P0 不做远程引用解析，运行时按宽松规则校验");
        }
        return errors.isEmpty() ? Result.ok(warnings) : Result.failed(errors, warnings);
    }

    private static boolean containsRef(JsonNode node) {
        if (node == null) {
            return false;
        }
        if (node.isObject()) {
            if (node.has("$ref")) {
                return true;
            }
            Iterator<JsonNode> values = node.elements();
            while (values.hasNext()) {
                if (containsRef(values.next())) {
                    return true;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                if (containsRef(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 校验工具入参；schema 为空对象时按宽松模式放行。 */
    public static Result validate(JsonNode schema, JsonNode value) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (schema == null || !schema.isObject() || schema.isEmpty()) {
            return Result.ok(warnings);
        }
        check(schema, value == null ? com.fasterxml.jackson.databind.node.NullNode.getInstance() : value,
                "$", errors, warnings);
        return errors.isEmpty() ? Result.ok(warnings) : Result.failed(errors, warnings);
    }

    private static void check(JsonNode schema, JsonNode value, String path, List<String> errors,
                              List<String> warnings) {
        if (errors.size() >= MAX_ERRORS) {
            return;
        }
        if (value == null) {
            warnings.add(path + " 值为 null");
            return;
        }
        JsonNode enumNode = schema.get("enum");
        if (enumNode != null && enumNode.isArray()) {
            boolean matched = false;
            for (JsonNode candidate : enumNode) {
                if (candidate.equals(value)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                errors.add(path + " 不在枚举值范围内");
                return;
            }
        }

        JsonNode allOf = schema.get("allOf");
        if (allOf != null && allOf.isArray()) {
            allOf.forEach(sub -> check(sub, value, path, errors, warnings));
        }
        JsonNode anyOf = schema.get("anyOf");
        if (anyOf != null && anyOf.isArray()) {
            boolean any = false;
            for (JsonNode sub : anyOf) {
                List<String> subErrors = new ArrayList<>();
                check(sub, value, path, subErrors, new ArrayList<>());
                if (subErrors.isEmpty()) {
                    any = true;
                    break;
                }
            }
            if (!any) {
                errors.add(path + " 不满足 anyOf");
            }
        }
        JsonNode oneOf = schema.get("oneOf");
        if (oneOf != null && oneOf.isArray()) {
            int matched = 0;
            for (JsonNode sub : oneOf) {
                List<String> subErrors = new ArrayList<>();
                check(sub, value, path, subErrors, new ArrayList<>());
                if (subErrors.isEmpty()) {
                    matched += 1;
                }
            }
            if (matched != 1) {
                errors.add(path + " 必须且只能满足 oneOf 中的一个分支");
            }
        }

        String type = schema.path("type").asText("");
        if (!type.isBlank() && !matchesType(type, value)) {
            errors.add(path + " 类型应为 " + type);
            return;
        }

        if (value.isObject()) {
            JsonNode required = schema.get("required");
            if (required != null && required.isArray()) {
                for (JsonNode requiredField : required) {
                    String field = requiredField.asText("");
                    if (!field.isBlank() && !value.has(field)) {
                        errors.add(path + "." + field + " 为必填字段");
                    }
                }
            }
            JsonNode properties = schema.get("properties");
            JsonNode additional = schema.get("additionalProperties");
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                JsonNode propertySchema = properties == null ? null : properties.get(entry.getKey());
                if (propertySchema != null) {
                    check(propertySchema, entry.getValue(), path + "." + entry.getKey(), errors, warnings);
                } else if (additional != null && additional.isBoolean() && !additional.asBoolean()) {
                    errors.add(path + " 不允许出现未声明字段：" + entry.getKey());
                } else if (additional != null && additional.isObject()) {
                    check(additional, entry.getValue(), path + "." + entry.getKey(), errors, warnings);
                }
            }
        } else if (value.isArray()) {
            JsonNode items = schema.get("items");
            int index = 0;
            for (JsonNode item : value) {
                if (items != null && items.isObject()) {
                    check(items, item, path + "[" + index + "]", errors, warnings);
                }
                index += 1;
            }
            if (schema.has("minItems") && value.size() < schema.path("minItems").asInt()) {
                errors.add(path + " 元素数量少于 minItems");
            }
            if (schema.has("maxItems") && value.size() > schema.path("maxItems").asInt()) {
                errors.add(path + " 元素数量超过 maxItems");
            }
        } else if (value.isTextual()) {
            String text = value.asText();
            if (schema.has("minLength") && text.length() < schema.path("minLength").asInt()) {
                errors.add(path + " 长度小于 minLength");
            }
            if (schema.has("maxLength") && text.length() > schema.path("maxLength").asInt()) {
                errors.add(path + " 长度超过 maxLength");
            }
            if (schema.has("pattern")) {
                try {
                    if (!Pattern.compile(schema.path("pattern").asText()).matcher(text).find()) {
                        errors.add(path + " 不匹配 pattern");
                    }
                } catch (PatternSyntaxException ex) {
                    warnings.add(path + " 的 pattern 不合法，已跳过");
                }
            }
        } else if (value.isNumber()) {
            double number = value.asDouble();
            if (schema.has("minimum") && number < schema.path("minimum").asDouble()) {
                errors.add(path + " 小于 minimum");
            }
            if (schema.has("maximum") && number > schema.path("maximum").asDouble()) {
                errors.add(path + " 大于 maximum");
            }
            if (schema.has("exclusiveMinimum") && number <= schema.path("exclusiveMinimum").asDouble()) {
                errors.add(path + " 必须大于 exclusiveMinimum");
            }
            if (schema.has("exclusiveMaximum") && number >= schema.path("exclusiveMaximum").asDouble()) {
                errors.add(path + " 必须小于 exclusiveMaximum");
            }
        }
    }

    private static boolean matchesType(String type, JsonNode value) {
        return switch (type) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "number" -> value.isNumber();
            case "integer" -> value.isIntegralNumber();
            case "boolean" -> value.isBoolean();
            case "null" -> value.isNull();
            default -> true;
        };
    }
}
