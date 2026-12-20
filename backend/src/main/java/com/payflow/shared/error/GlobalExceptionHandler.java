package com.payflow.shared.error;

import com.payflow.shared.api.ApiError;
import com.payflow.shared.api.FieldViolation;
import com.payflow.shared.web.CorrelationIdFilter;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final DatabaseErrorTranslator translator;

    public GlobalExceptionHandler(DatabaseErrorTranslator translator) {
        this.translator = translator;
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> handleApi(ApiException ex) {
        return respond(ex);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleBodyValidation(MethodArgumentNotValidException ex) {
        List<FieldViolation> violations = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> new FieldViolation(error.getField(), error.getDefaultMessage()))
                .toList();
        List<FieldViolation> global = ex.getBindingResult().getGlobalErrors().stream()
                .map(error -> new FieldViolation(error.getObjectName(), error.getDefaultMessage()))
                .toList();
        return respond(ApiException.validation(java.util.stream.Stream.concat(violations.stream(), global.stream()).toList()));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiError> handleMethodValidation(HandlerMethodValidationException ex) {
        List<FieldViolation> violations = ex.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> new FieldViolation(result.getMethodParameter().getParameterName(), error.getDefaultMessage())))
                .toList();
        return respond(ApiException.validation(violations));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiError> handleConstraint(ConstraintViolationException ex) {
        List<FieldViolation> violations = ex.getConstraintViolations().stream()
                .map(v -> new FieldViolation(lastNode(v.getPropertyPath().toString()), v.getMessage()))
                .toList();
        return respond(ApiException.validation(violations));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class, MissingRequestHeaderException.class})
    public ResponseEntity<ApiError> handleMalformed(Exception ex) {
        String field = ex instanceof MethodArgumentTypeMismatchException mismatch ? mismatch.getName()
                : ex instanceof MissingServletRequestParameterException missing ? missing.getParameterName()
                : ex instanceof MissingRequestHeaderException header ? header.getHeaderName()
                : "body";
        return respond(ApiException.validation(field, "is missing or malformed"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> handleTooLarge(MaxUploadSizeExceededException ex) {
        return respond(new ApiException(ErrorCode.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "The uploaded file is too large", null));
    }

    @ExceptionHandler({AccessDeniedException.class, AuthorizationDeniedException.class})
    public ResponseEntity<ApiError> handleDenied(Exception ex) {
        return respond(ApiException.forbidden("PERMISSION_DENIED", "You do not have permission to perform this action"));
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> handleStale(ObjectOptimisticLockingFailureException ex) {
        return respond(ApiException.conflict("STALE_UPDATE", "The record was changed by someone else; reload and try again"));
    }

    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<ApiError> handleNoRoute(Exception ex) {
        return respond(ApiException.notFound("Resource"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> handleMediaType(HttpMediaTypeNotSupportedException ex) {
        return respond(ApiException.validation("Content-Type", "is not supported"));
    }

    @ExceptionHandler({DataAccessException.class, jakarta.persistence.PersistenceException.class})
    public ResponseEntity<ApiError> handleData(RuntimeException ex) {
        return translator.translate(ex).map(this::respond).orElseGet(() -> unexpected(ex));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception ex) {
        return translator.translate(ex).map(this::respond).orElseGet(() -> unexpected(ex));
    }

    private ResponseEntity<ApiError> unexpected(Exception ex) {
        log.error("Unhandled error", ex);
        return respond(new ApiException(ErrorCode.INTERNAL_ERROR, null, "An unexpected error occurred", null));
    }

    private ResponseEntity<ApiError> respond(ApiException ex) {
        ApiError body = new ApiError(false, ex.getMessage(), ex.code().name(), ex.reason(),
                ex.violations().isEmpty() ? null : ex.violations(), CorrelationIdFilter.current());
        return ResponseEntity.status(ex.code().status()).body(body);
    }

    private static String lastNode(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? path : path.substring(dot + 1);
    }
}
