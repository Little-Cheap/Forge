package com.forge.contracts.common;

import java.util.List;

/** 游标分页响应，见 docs/architecture/08-data-model-api.md 第 10.3 节。 */
public record PageResponse<T>(List<T> items, String nextPageToken, Long total) {

    public PageResponse {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public static <T> PageResponse<T> of(List<T> items, String nextPageToken) {
        return new PageResponse<>(items, nextPageToken, null);
    }
}
