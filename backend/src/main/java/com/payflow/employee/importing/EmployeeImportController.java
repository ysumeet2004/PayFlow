package com.payflow.employee.importing;

import com.payflow.employee.importing.EmployeeImportService.BatchView;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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
@RequestMapping("/api/v1/employees/import")
@PreAuthorize("hasAuthority('employee:import')")
public class EmployeeImportController {

    public record RowUpdateRequest(@NotNull Map<String, String> data, @NotNull Long version) {
    }

    public record ConfirmRequest(boolean skipInvalid) {
    }

    public record VersionRequest(@NotNull Long version) {
    }

    private final EmployeeImportService service;

    public EmployeeImportController(EmployeeImportService service) {
        this.service = service;
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template(@RequestParam(defaultValue = "csv") String format) {
        ImportFileParser.Format f = switch (format.toLowerCase(Locale.ROOT)) {
            case "csv" -> ImportFileParser.Format.CSV;
            case "xlsx" -> ImportFileParser.Format.XLSX;
            default -> throw ApiException.validation("format", "must be csv or xlsx");
        };
        MediaType type = f == ImportFileParser.Format.CSV ? new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8)
                : MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("payflow-employee-import." + f.name().toLowerCase(Locale.ROOT)).build().toString())
                .contentType(type)
                .body(service.template(f));
    }

    @PostMapping(path = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<BatchView> preview(@RequestPart("file") MultipartFile file) throws IOException {
        if (file.getSize() > ImportFileParser.MAX_BYTES) {
            throw ApiException.validation("file", "must be 2 MB or smaller");
        }
        return ApiResponse.ok("File checked",
                service.preview(CurrentUser.get(), file.getOriginalFilename(), file.getBytes()));
    }

    @GetMapping
    public ApiResponse<List<BatchView>> list() {
        return ApiResponse.ok(service.list(CurrentUser.companyId()));
    }

    @GetMapping("/{batchId}")
    public ApiResponse<BatchView> get(@PathVariable UUID batchId) {
        return ApiResponse.ok(service.get(CurrentUser.companyId(), batchId, false));
    }

    @PatchMapping("/{batchId}/rows/{rowNumber}")
    public ApiResponse<BatchView> updateRow(@PathVariable UUID batchId, @PathVariable int rowNumber,
            @Valid @RequestBody RowUpdateRequest request) {
        return ApiResponse.ok("Row updated", service.updateRow(CurrentUser.get(), batchId, rowNumber, request.data(), request.version()));
    }

    @PostMapping("/{batchId}/confirm")
    public ApiResponse<BatchView> confirm(@PathVariable UUID batchId, @RequestBody ConfirmRequest request) {
        return ApiResponse.ok("Import complete", service.confirm(CurrentUser.get(), batchId, request.skipInvalid()));
    }

    @PostMapping("/{batchId}/cancel")
    public ApiResponse<BatchView> cancel(@PathVariable UUID batchId, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Import cancelled", service.cancel(CurrentUser.companyId(), batchId, request.version()));
    }
}
