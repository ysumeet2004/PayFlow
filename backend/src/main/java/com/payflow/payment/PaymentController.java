package com.payflow.payment;

import com.payflow.payment.PaymentService.BankFile;
import com.payflow.payment.PaymentService.BatchView;
import com.payflow.payment.PaymentService.Outcome;
import com.payflow.payment.PaymentService.ReconciliationResult;
import com.payflow.payment.PaymentService.TransactionView;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class PaymentController {

    public record CreateRequest(@NotBlank @Size(min = 8, max = 100) String idempotencyKey, String method, Map<UUID, String> methods) {
    }

    public record AuthorizeRequest(@Size(max = 500) String comment, @NotNull Long version) {
    }

    public record CancelRequest(@Size(max = 500) String reason, @NotNull Long version) {
    }

    public record RetryRequest(String method, @NotNull Long version) {
    }

    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @GetMapping("/payment-batches")
    @PreAuthorize("hasAuthority('payment:read')")
    public ApiResponse<List<BatchView>> list(@RequestParam(required = false) UUID runId) {
        return ApiResponse.ok(payments.list(CurrentUser.companyId(), runId));
    }

    @PostMapping("/payroll-runs/{runId}/payment-batches")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payment:manage')")
    public ApiResponse<BatchView> create(@PathVariable UUID runId, @Valid @RequestBody CreateRequest request) {
        return ApiResponse.ok("Payment batch ready",
                payments.create(CurrentUser.get(), runId, request.idempotencyKey(), request.method(), request.methods()));
    }

    @GetMapping("/payment-batches/{id}")
    @PreAuthorize("hasAuthority('payment:read')")
    public ApiResponse<BatchView> get(@PathVariable UUID id) {
        return ApiResponse.ok(payments.get(CurrentUser.companyId(), id));
    }

    @GetMapping("/payment-batches/{id}/transactions")
    @PreAuthorize("hasAuthority('payment:read')")
    public ApiResponse<List<TransactionView>> transactions(@PathVariable UUID id) {
        return ApiResponse.ok(payments.transactions(CurrentUser.companyId(), id));
    }

    @PostMapping("/payment-batches/{id}/authorize")
    @PreAuthorize("hasAuthority('payment:manage')")
    public ApiResponse<BatchView> authorize(@PathVariable UUID id, @Valid @RequestBody AuthorizeRequest request) {
        return ApiResponse.ok("Payment batch authorized", payments.authorize(CurrentUser.get(), id, request.comment(), request.version()));
    }

    @PostMapping("/payment-batches/{id}/cancel")
    @PreAuthorize("hasAuthority('payment:manage')")
    public ApiResponse<BatchView> cancel(@PathVariable UUID id, @Valid @RequestBody CancelRequest request) {
        return ApiResponse.ok("Payment batch cancelled", payments.cancel(CurrentUser.get(), id, request.reason(), request.version()));
    }

    @GetMapping("/payment-batches/{id}/bank-file")
    @PreAuthorize("hasAuthority('payment:manage')")
    public ResponseEntity<byte[]> bankFile(@PathVariable UUID id) {
        BankFile file = payments.bankFile(CurrentUser.companyId(), id);
        return ResponseEntity.ok().contentType(new MediaType("text", "csv")).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .body(file.content());
    }

    @PostMapping(path = "/payment-batches/{id}/reconcile", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('payment:manage')")
    public ApiResponse<ReconciliationResult> reconcile(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        try {
            ReconciliationResult result = payments.reconcile(CurrentUser.get(), id, file.getOriginalFilename(), file.getBytes());
            return ApiResponse.ok(result.applied() + " payment(s) updated", result);
        } catch (IOException e) {
            throw ApiException.validation("file", "could not be read");
        }
    }

    @PostMapping("/payments/{id}/outcome")
    @PreAuthorize("hasAuthority('payment:manage')")
    public ApiResponse<TransactionView> outcome(@PathVariable UUID id, @RequestBody Outcome request) {
        return ApiResponse.ok("Payment updated", payments.record(CurrentUser.get(), id, request));
    }

    @PostMapping("/payments/{id}/retry")
    @PreAuthorize("hasAuthority('payment:manage')")
    public ApiResponse<TransactionView> retry(@PathVariable UUID id, @Valid @RequestBody RetryRequest request) {
        return ApiResponse.ok("Payment retried", payments.retry(CurrentUser.get(), id, request.method(), request.version()));
    }
}
