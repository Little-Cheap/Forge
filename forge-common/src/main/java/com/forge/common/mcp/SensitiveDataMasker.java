package com.forge.common.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 工具参数/结果脱敏：用于审计预览、审批卡片与模型回注。
 *
 * <p>规则覆盖手机号、邮箱、身份证、银行卡与常见密钥前缀；命中敏感字段名时直接整值掩码。
 * 脱敏是尽力而为的最后一道展示防线，凭据本身绝不进入这里。
 */
public final class SensitiveDataMasker {

    private static final Pattern EMAIL = Pattern.compile(
            "([A-Za-z0-9._%+-]{1,64})@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)(\\d{6})(\\d{8})(\\d{3}[0-9Xx])(?!\\d)");
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)(\\d{4})\\d{8,11}(\\d{4})(?!\\d)");
    private static final Pattern SECRET = Pattern.compile(
            "(sk-[A-Za-z0-9_-]{6,}|AKIA[0-9A-Z]{12,}|ghp_[A-Za-z0-9]{10,}|xox[bap]-[A-Za-z0-9-]{10,})");
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            "(?i).*(password|passwd|secret|token|authorization|api[-_]?key|credential|private[-_]?key).*");

    private SensitiveDataMasker() {
    }

    public static String maskText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String value = EMAIL.matcher(text).replaceAll(match ->
                "***@" + match.group(2));
        value = PHONE.matcher(value).replaceAll(match ->
                match.group(1).substring(0, 3) + "****" + match.group(1).substring(7));
        value = ID_CARD.matcher(value).replaceAll(match ->
                match.group(1) + "********" + match.group(3));
        value = BANK_CARD.matcher(value).replaceAll(match ->
                match.group(1) + " **** " + match.group(2));
        value = SECRET.matcher(value).replaceAll("***");
        return value;
    }

    public static Map<String, Object> maskMap(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        return maskMap(input, 0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> maskMap(Map<String, Object> input, int depth) {
        if (depth > 6) {
            return Map.of("_truncated", "嵌套层级过深");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        input.forEach((key, value) -> result.put(key, maskValue(key, value, depth + 1)));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Object maskValue(String key, Object value, int depth) {
        if (value == null) {
            return null;
        }
        if (SENSITIVE_KEY.matcher(key).matches()) {
            return "***";
        }
        if (value instanceof Map<?, ?> map) {
            return maskMap((Map<String, Object>) map, depth);
        }
        if (value instanceof List<?> list) {
            List<Object> masked = new ArrayList<>();
            for (Object item : list) {
                masked.add(maskValue(key, item, depth + 1));
            }
            return masked;
        }
        if (value instanceof String text) {
            return maskText(text);
        }
        return value;
    }
}
