package com.payflow.shared.api;

import java.util.List;

public record ApiError(boolean success, String message, String code, String reason, List<FieldViolation> errors, String correlationId) {
}
