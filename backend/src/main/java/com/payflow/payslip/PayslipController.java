package com.payflow.payslip;

import com.payflow.payslip.PayslipService.PayslipFile;
import com.payflow.payslip.PayslipService.PayslipView;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class PayslipController {

    public record VersionRequest(@NotNull Long version) {
    }

    private final PayslipService payslips;

    public PayslipController(PayslipService payslips) {
        this.payslips = payslips;
    }

    @GetMapping("/payroll-runs/{runId}/payslips")
    @PreAuthorize("hasAuthority('payslip:read')")
    public ApiResponse<List<PayslipView>> forRun(@PathVariable UUID runId) {
        return ApiResponse.ok(payslips.forRun(CurrentUser.companyId(), runId));
    }

    @PostMapping("/payroll-runs/{runId}/payslips/publish")
    @PreAuthorize("hasAuthority('payslip:publish')")
    public ApiResponse<Map<String, Integer>> publish(@PathVariable UUID runId) {
        int count = payslips.publishRun(CurrentUser.companyId(), CurrentUser.userId(), runId);
        return ApiResponse.ok(count + " payslip(s) published", Map.of("published", count));
    }

    @GetMapping("/employees/{employeeId}/payslips")
    @PreAuthorize("hasAuthority('payslip:read')")
    public ApiResponse<List<PayslipView>> forEmployee(@PathVariable UUID employeeId) {
        return ApiResponse.ok(payslips.forEmployee(CurrentUser.companyId(), employeeId, false));
    }

    @PostMapping("/payslips/{id}/regenerate")
    @PreAuthorize("hasAuthority('payslip:generate')")
    public ApiResponse<PayslipView> regenerate(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Payslip regenerated", payslips.regenerate(CurrentUser.companyId(), CurrentUser.userId(), id, request.version()));
    }

    @GetMapping("/payslips/{id}/download")
    @PreAuthorize("hasAuthority('payslip:read')")
    public ResponseEntity<byte[]> download(@PathVariable UUID id) {
        return file(payslips.download(CurrentUser.companyId(), id, null));
    }

    @GetMapping("/me/payslips")
    @PreAuthorize("hasAuthority('self:payslip')")
    public ApiResponse<List<PayslipView>> mine() {
        return ApiResponse.ok(payslips.forEmployee(CurrentUser.companyId(), CurrentUser.employeeId(), true));
    }

    @GetMapping("/me/payslips/{id}/download")
    @PreAuthorize("hasAuthority('self:payslip')")
    public ResponseEntity<byte[]> downloadMine(@PathVariable UUID id) {
        return file(payslips.download(CurrentUser.companyId(), id, CurrentUser.employeeId()));
    }

    private static ResponseEntity<byte[]> file(PayslipFile file) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .body(file.content());
    }
}
