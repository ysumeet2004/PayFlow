package com.payflow.platform;

import com.payflow.platform.PlatformService.CompanySummary;
import com.payflow.platform.PlatformService.CreatedCompany;
import com.payflow.platform.PlatformService.Overview;
import com.payflow.platform.PlatformService.PlatformEvent;
import com.payflow.shared.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/platform")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class PlatformController {

    public record CreateCompanyRequest(
            @NotBlank @Size(min = 2, max = 120) String displayName,
            @NotBlank @Pattern(regexp = "[A-Za-z]{2}") String countryCode,
            @NotBlank @Pattern(regexp = "[A-Za-z]{3}") String currency,
            @NotBlank @Size(max = 60) String timezone,
            @NotBlank @Email @Size(max = 254) String adminEmail,
            @NotBlank @Size(min = 2, max = 120) String adminName) {
    }

    public record StatusRequest(@NotBlank @Pattern(regexp = "ACTIVE|SUSPENDED|CLOSED") String status, @NotBlank @Size(min = 3, max = 500) String reason) {
    }

    private final PlatformService platform;
    private final DataKeyRotationService rotation;

    public PlatformController(PlatformService platform, DataKeyRotationService rotation) {
        this.platform = platform;
        this.rotation = rotation;
    }

    @GetMapping("/data-key")
    public ApiResponse<DataKeyRotationService.Status> dataKey() {
        return ApiResponse.ok(rotation.status(com.payflow.shared.security.CurrentUser.userId()));
    }

    public record RotateRequest(@NotBlank String confirmKeyId) {
    }

    @PostMapping("/data-key/rotate")
    public ApiResponse<DataKeyRotationService.Result> rotate(@Valid @RequestBody RotateRequest request) {
        if (!request.confirmKeyId().equals(rotation.currentKeyId())) {
            throw com.payflow.shared.error.ApiException.validation("confirmKeyId", "must name the active key id");
        }
        DataKeyRotationService.Result result = rotation.rotate(com.payflow.shared.security.CurrentUser.userId());
        return ApiResponse.ok(result.failures().isEmpty() ? "Encrypted data now uses key " + result.currentKeyId()
                : result.failures().size() + " company(ies) could not be re-encrypted; see failures", result);
    }

    @GetMapping("/overview")
    public ApiResponse<Overview> overview() {
        return ApiResponse.ok(platform.overview());
    }

    @GetMapping("/companies")
    public ApiResponse<List<CompanySummary>> companies() {
        return ApiResponse.ok(platform.companies());
    }

    @PostMapping("/companies")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<CreatedCompany> create(@Valid @RequestBody CreateCompanyRequest r) {
        return ApiResponse.ok("Company created; send the invitation link to its admin",
                platform.create(r.displayName().trim(), r.countryCode(), r.currency(), r.timezone().trim(), r.adminEmail(), r.adminName()));
    }

    @PostMapping("/companies/{id}/status")
    public ApiResponse<CompanySummary> status(@PathVariable UUID id, @Valid @RequestBody StatusRequest r) {
        return ApiResponse.ok("Company status updated", platform.setStatus(id, r.status(), r.reason()));
    }

    @GetMapping("/audit")
    public ApiResponse<List<PlatformEvent>> audit(@RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) OffsetDateTime before) {
        return ApiResponse.ok(platform.audit(limit, before));
    }
}
