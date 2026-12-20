package com.payflow.shared.api;

public record ApiResponse<T>(boolean success, String message, T data, PageMeta meta) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, "Request completed successfully", data, null);
    }

    public static <T> ApiResponse<T> ok(String message, T data) {
        return new ApiResponse<>(true, message, data, null);
    }

    public static <T> ApiResponse<java.util.List<T>> page(PageResult<T> page) {
        return new ApiResponse<>(true, "Records retrieved successfully", page.items(), page.meta());
    }
}
