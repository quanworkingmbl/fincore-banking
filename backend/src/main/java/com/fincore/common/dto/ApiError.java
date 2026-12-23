package com.fincore.common.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(
        Instant timestamp,
        int status,
        String code,
        String message,
        String path,
        String traceId,
        List<FieldError> errors) {

    public record FieldError(String field, String message) {
    }

    public static ApiError of(int status, String code, String message, String path, List<FieldError> errors) {
        return new ApiError(Instant.now(), status, code, message, path, UUID.randomUUID().toString(), errors);
    }
}
