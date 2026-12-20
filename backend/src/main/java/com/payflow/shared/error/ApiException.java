package com.payflow.shared.error;

import com.payflow.shared.api.FieldViolation;
import java.util.List;

public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final String reason;
    private final transient List<FieldViolation> violations;

    public ApiException(ErrorCode code, String reason, String message, List<FieldViolation> violations) {
        super(message);
        this.code = code;
        this.reason = reason;
        this.violations = violations == null ? List.of() : List.copyOf(violations);
    }

    public static ApiException notFound(String entity) {
        return new ApiException(ErrorCode.NOT_FOUND, entity.toUpperCase(java.util.Locale.ROOT).replace(' ', '_') + "_NOT_FOUND", entity + " not found", null);
    }

    public static ApiException conflict(String reason, String message) {
        return new ApiException(ErrorCode.CONFLICT, reason, message, null);
    }

    public static ApiException rule(String reason, String message) {
        return new ApiException(ErrorCode.BUSINESS_RULE_VIOLATION, reason, message, null);
    }

    public static ApiException forbidden(String reason, String message) {
        return new ApiException(ErrorCode.FORBIDDEN, reason, message, null);
    }

    public static ApiException unauthenticated(String reason, String message) {
        return new ApiException(ErrorCode.UNAUTHENTICATED, reason, message, null);
    }

    public static ApiException validation(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, null, "Validation failed", List.of(new FieldViolation(field, message)));
    }

    public static ApiException validation(List<FieldViolation> violations) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, null, "Validation failed", violations);
    }

    public static ApiException rateLimited() {
        return new ApiException(ErrorCode.RATE_LIMITED, null, "Too many requests, try again later", null);
    }

    public ErrorCode code() {
        return code;
    }

    public String reason() {
        return reason;
    }

    public List<FieldViolation> violations() {
        return violations;
    }
}
