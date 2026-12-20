package com.payflow.shared.api;

import com.payflow.shared.error.ApiException;
import java.util.Locale;
import java.util.Map;

public record PageQuery(int page, int size, String sortColumn, boolean ascending) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    public static PageQuery of(Integer page, Integer size, String sort, Map<String, String> sortable, String defaultSort) {
        int p = page == null ? 0 : page;
        int s = size == null ? DEFAULT_SIZE : size;
        if (p < 0) {
            throw ApiException.validation("page", "must be zero or greater");
        }
        if (s < 1 || s > MAX_SIZE) {
            throw ApiException.validation("size", "must be between 1 and " + MAX_SIZE);
        }
        String requested = sort == null || sort.isBlank() ? defaultSort : sort;
        String[] parts = requested.split(",");
        String column = sortable.get(parts[0].trim());
        if (column == null) {
            throw ApiException.validation("sort", "unsupported sort field " + parts[0].trim());
        }
        boolean asc = parts.length < 2 || !"desc".equals(parts[1].trim().toLowerCase(Locale.ROOT));
        return new PageQuery(p, s, column, asc);
    }

    public int offset() {
        return page * size;
    }

    public String orderBy() {
        return sortColumn + (ascending ? " asc" : " desc");
    }
}
