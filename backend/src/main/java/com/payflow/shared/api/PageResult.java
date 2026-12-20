package com.payflow.shared.api;

import java.util.List;
import java.util.function.Function;

public record PageResult<T>(List<T> items, PageMeta meta) {

    public static <T> PageResult<T> of(List<T> items, PageQuery query, long total) {
        return new PageResult<>(List.copyOf(items), PageMeta.of(query, total));
    }

    public <R> PageResult<R> map(Function<T, R> mapper) {
        return new PageResult<>(items.stream().map(mapper).toList(), meta);
    }
}
