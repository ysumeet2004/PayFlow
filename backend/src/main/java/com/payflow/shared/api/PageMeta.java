package com.payflow.shared.api;

public record PageMeta(int page, int size, long totalElements, int totalPages) {

    public static PageMeta of(PageQuery query, long totalElements) {
        int totalPages = (int) Math.ceil(totalElements / (double) query.size());
        return new PageMeta(query.page(), query.size(), totalElements, totalPages);
    }
}
