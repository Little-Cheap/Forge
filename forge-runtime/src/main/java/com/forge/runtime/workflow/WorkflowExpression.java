package com.forge.runtime.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 工作流模板与路径解析：支持 {{input.x}}、{{trigger.payload.x}}、{{steps.<id>.text}} 等。
 * 整串为单个占位符时保留原始类型，嵌入字符串时转为文本；不执行任何脚本。
 */
@Component
public class WorkflowExpression {

    private static final Pattern EXACT = Pattern.compile("^\\s*\\{\\{\\s*([^{}]+?)\\s*\\}\\}\\s*$");
    private static final Pattern INLINE = Pattern.compile("\\{\\{\\s*([^{}]+?)\\s*\\}\\}");

    private final ObjectMapper json;

    public WorkflowExpression(ObjectMapper json) {
        this.json = json;
    }

    public Object render(Object value, Map<String, Object> context) {
        if (value instanceof String text) {
            Matcher exact = EXACT.matcher(text);
            if (exact.matches()) {
                return resolvePath(exact.group(1), context);
            }
            Matcher inline = INLINE.matcher(text);
            StringBuilder builder = new StringBuilder();
            while (inline.find()) {
                Object resolved = resolvePath(inline.group(1), context);
                inline.appendReplacement(builder, Matcher.quoteReplacement(stringify(resolved)));
            }
            inline.appendTail(builder);
            return builder.toString();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> rendered = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                rendered.put(String.valueOf(entry.getKey()), render(entry.getValue(), context));
            }
            return rendered;
        }
        if (value instanceof List<?> list) {
            List<Object> rendered = new ArrayList<>();
            for (Object item : list) {
                rendered.add(render(item, context));
            }
            return rendered;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public Object resolvePath(String path, Map<String, Object> context) {
        if (path == null || path.isBlank() || context == null) {
            return null;
        }
        String[] parts = path.trim().split("\\.");
        Object current = context;
        for (String rawPart : parts) {
            String part = rawPart.trim();
            if (part.isEmpty()) {
                continue;
            }
            if (current instanceof Map<?, ?> map) {
                if (!map.containsKey(part)) {
                    return null;
                }
                current = map.get(part);
            } else if (current instanceof List<?> list) {
                try {
                    int index = Integer.parseInt(part);
                    if (index < 0 || index >= list.size()) {
                        return null;
                    }
                    current = list.get(index);
                } catch (NumberFormatException ex) {
                    return null;
                }
            } else {
                return null;
            }
        }
        return current;
    }

    public String stringify(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            return String.valueOf(value);
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }
}
