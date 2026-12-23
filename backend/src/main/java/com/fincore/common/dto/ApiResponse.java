package com.fincore.common.dto;

import java.time.Instant;

public record ApiResponse<T>(boolean success, String code, String message, T data, Instant timestamp) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, "OK", "Thành công", data, Instant.now());
    }

    public static ApiResponse<Void> ok() {
        return ok(null);
    }
}
