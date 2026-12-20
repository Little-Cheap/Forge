package com.forge.runtime.workflow;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 条件表达式求值器：仅支持比较、布尔组合与字符串/集合判断，不执行任意代码。
 * 例：{{steps.echo.data.echo}} == "high" && {{input.count}} >= 2
 */
@Component
public class WorkflowConditionEvaluator {

    private static final List<String> OPERATORS = List.of(
            "==", "!=", ">=", "<=", ">", "<", " contains ", " startsWith ", " endsWith ", " matches ");

    private final WorkflowExpression expression;

    public WorkflowConditionEvaluator(WorkflowExpression expression) {
        this.expression = expression;
    }

    public boolean evaluate(String raw, Map<String, Object> context) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String expr = stripOuterParens(raw.trim());
        String orSplit = splitTopLevel(expr, "||");
        if (orSplit != null) {
            for (String part : splitAllTopLevel(expr, "||")) {
                if (evaluate(part, context)) {
                    return true;
                }
            }
            return false;
        }
        String andSplit = splitTopLevel(expr, "&&");
        if (andSplit != null) {
            for (String part : splitAllTopLevel(expr, "&&")) {
                if (!evaluate(part, context)) {
                    return false;
                }
            }
            return true;
        }
        if (expr.startsWith("!")) {
            return !evaluate(expr.substring(1), context);
        }
        for (String operator : OPERATORS) {
            int index = indexOfTopLevel(expr, operator);
            if (index >= 0) {
                String leftText = expr.substring(0, index).trim();
                String rightText = expr.substring(index + operator.length()).trim();
                Object left = operand(leftText, context);
                Object right = operand(rightText, context);
                return compare(left, operator.trim(), right, rightText);
            }
        }
        return truthy(operand(expr, context));
    }

    private boolean compare(Object left, String operator, Object right, String rightText) {
        return switch (operator) {
            case "==" -> equalValues(left, right);
            case "!=" -> !equalValues(left, right);
            case ">" -> compareNumbers(left, right) > 0;
            case ">=" -> compareNumbers(left, right) >= 0;
            case "<" -> compareNumbers(left, right) < 0;
            case "<=" -> compareNumbers(left, right) <= 0;
            case "contains" -> contains(left, right);
            case "startsWith" -> left != null && right != null
                    && expression.stringify(left).startsWith(expression.stringify(right));
            case "endsWith" -> left != null && right != null
                    && expression.stringify(left).endsWith(expression.stringify(right));
            case "matches" -> {
                try {
                    yield left != null && Pattern.matches(expression.stringify(right),
                            expression.stringify(left));
                } catch (RuntimeException ex) {
                    throw ForgeException.badRequest("WORKFLOW_CONDITION_INVALID",
                            "条件表达式正则不合法：" + rightText);
                }
            }
            default -> false;
        };
    }

    private boolean equalValues(Object left, Object right) {
        if (left == null || right == null) {
            return left == right;
        }
        if (left instanceof Number && right instanceof Number) {
            return compareNumbers(left, right) == 0;
        }
        if (left instanceof Boolean || right instanceof Boolean) {
            return String.valueOf(left).equalsIgnoreCase(String.valueOf(right));
        }
        return expression.stringify(left).equals(expression.stringify(right));
    }

    private int compareNumbers(Object left, Object right) {
        BigDecimal l = number(left);
        BigDecimal r = number(right);
        if (l == null || r == null) {
            return expression.stringify(left).compareTo(expression.stringify(right));
        }
        return l.compareTo(r);
    }

    private boolean contains(Object left, Object right) {
        if (left == null) {
            return false;
        }
        if (left instanceof List<?> list) {
            return list.stream().anyMatch(item -> equalValues(item, right));
        }
        if (left instanceof Map<?, ?> map) {
            return map.containsKey(expression.stringify(right));
        }
        return expression.stringify(left).contains(expression.stringify(right));
    }

    private BigDecimal number(Object value) {
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        if (value instanceof String text) {
            try {
                return new BigDecimal(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private boolean truthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString()).compareTo(BigDecimal.ZERO) != 0;
        }
        if (value instanceof String text) {
            return !text.isBlank() && !"false".equalsIgnoreCase(text);
        }
        if (value instanceof List<?> list) {
            return !list.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        return true;
    }

    private Object operand(String text, Map<String, Object> context) {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) {
            return null;
        }
        if ((value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2)
                || (value.startsWith("'") && value.endsWith("'") && value.length() >= 2)) {
            return unescape(value.substring(1, value.length() - 1));
        }
        if (value.startsWith("{{") && value.endsWith("}}")) {
            return expression.resolvePath(value.substring(2, value.length() - 2), context);
        }
        if ("true".equalsIgnoreCase(value)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(value)) {
            return Boolean.FALSE;
        }
        if ("null".equalsIgnoreCase(value)) {
            return null;
        }
        if (value.matches("-?\\d+(\\.\\d+)?")) {
            return new BigDecimal(value);
        }
        // 未加引号且不含空格时，按上下文路径解析；解析不到再退回字面量。
        if (!value.contains(" ")) {
            Object resolved = expression.resolvePath(value, context);
            if (resolved != null) {
                return resolved;
            }
        }
        return value;
    }

    private String unescape(String value) {
        return value.replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\");
    }

    private String stripOuterParens(String value) {
        String current = value;
        while (current.startsWith("(") && current.endsWith(")") && balanced(current)) {
            current = current.substring(1, current.length() - 1).trim();
        }
        return current;
    }

    private boolean balanced(String value) {
        int depth = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        for (int index = 0; index < value.length(); index += 1) {
            char ch = value.charAt(index);
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (ch == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (!inSingle && !inDouble) {
                if (ch == '(') {
                    depth += 1;
                } else if (ch == ')') {
                    depth -= 1;
                    if (depth == 0 && index < value.length() - 1) {
                        return false;
                    }
                }
            }
        }
        return depth == 0;
    }

    private String splitTopLevel(String expr, String separator) {
        List<String> parts = splitAllTopLevel(expr, separator);
        return parts.size() > 1 ? separator : null;
    }

    private List<String> splitAllTopLevel(String expr, String separator) {
        java.util.ArrayList<String> parts = new java.util.ArrayList<>();
        int start = 0;
        int index = 0;
        while (index <= expr.length() - separator.length()) {
            if (isTopLevel(expr, index) && expr.startsWith(separator, index)) {
                parts.add(expr.substring(start, index).trim());
                index += separator.length();
                start = index;
            } else {
                index += 1;
            }
        }
        parts.add(expr.substring(start).trim());
        return parts;
    }

    private int indexOfTopLevel(String expr, String needle) {
        for (int index = 0; index <= expr.length() - needle.length(); index += 1) {
            if (isTopLevel(expr, index) && expr.startsWith(needle, index)) {
                // 避免把 >= 识别成 >、!= 识别成 =
                if ("<".equals(needle) || ">".equals(needle)) {
                    char next = index + 1 < expr.length() ? expr.charAt(index + 1) : ' ';
                    if (next == '=') {
                        continue;
                    }
                }
                if ("==".equals(needle) || "!=".equals(needle)) {
                    // 精确匹配即可
                }
                return index;
            }
        }
        return -1;
    }

    private boolean isTopLevel(String expr, int position) {
        boolean inSingle = false;
        boolean inDouble = false;
        int braces = 0;
        int parens = 0;
        for (int index = 0; index < position; index += 1) {
            char ch = expr.charAt(index);
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (ch == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (!inSingle && !inDouble) {
                if (ch == '{') {
                    braces += 1;
                } else if (ch == '}') {
                    braces = Math.max(0, braces - 1);
                } else if (ch == '(') {
                    parens += 1;
                } else if (ch == ')') {
                    parens = Math.max(0, parens - 1);
                }
            }
        }
        return !inSingle && !inDouble && braces == 0 && parens == 0;
    }
}
