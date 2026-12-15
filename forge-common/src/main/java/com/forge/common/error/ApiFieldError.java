package com.forge.common.error;

/** RFC 9457 扩展成员中的字段级错误。 */
public record ApiFieldError(String field, String message) {
}
