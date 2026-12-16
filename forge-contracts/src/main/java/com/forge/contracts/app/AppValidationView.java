package com.forge.contracts.app;

import java.util.List;

/** 应用版本校验结果。error 阻断发布，warning 允许发布但需在控制台明示。 */
public record AppValidationView(boolean valid, List<Issue> issues) {

    public record Issue(String level, String code, String field, String message) {

        public static Issue error(String code, String field, String message) {
            return new Issue("error", code, field, message);
        }

        public static Issue warning(String code, String field, String message) {
            return new Issue("warning", code, field, message);
        }
    }
}
