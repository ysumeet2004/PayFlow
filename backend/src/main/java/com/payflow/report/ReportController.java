package com.payflow.report;

import com.payflow.report.ReportService.Definition;
import com.payflow.report.ReportService.Download;
import com.payflow.report.ReportService.JobView;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reports")
@PreAuthorize("hasAnyAuthority('report:admin', 'report:hr', 'report:payroll', 'report:finance', 'report:team')")
public class ReportController {

    public record GenerateRequest(@NotBlank String format, String audience, Map<String, String> parameters) {
    }

    private final ReportService reports;

    public ReportController(ReportService reports) {
        this.reports = reports;
    }

    @GetMapping("/catalogue")
    public ApiResponse<List<Definition>> catalogue() {
        return ApiResponse.ok(reports.available(CurrentUser.get()));
    }

    @GetMapping
    public ApiResponse<List<JobView>> mine() {
        return ApiResponse.ok(reports.mine(CurrentUser.get()));
    }

    @PostMapping("/{type}")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<JobView> generate(@PathVariable String type, @Valid @RequestBody GenerateRequest request) {
        return ApiResponse.ok("Report ready", reports.generate(CurrentUser.get(), type, request.format(), request.audience(), request.parameters()));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> download(@PathVariable UUID id) {
        Download file = reports.download(CurrentUser.get(), id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType())).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .body(file.content());
    }
}
