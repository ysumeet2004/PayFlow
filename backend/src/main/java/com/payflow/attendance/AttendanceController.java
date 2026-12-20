package com.payflow.attendance;

import com.payflow.attendance.AttendanceImportService.Result;
import com.payflow.attendance.AttendanceService.ManualRequest;
import com.payflow.attendance.AttendanceService.MonthView;
import com.payflow.attendance.AttendanceService.RecordView;
import com.payflow.attendance.CorrectionService.CorrectionRequest;
import com.payflow.attendance.CorrectionService.CorrectionView;
import com.payflow.attendance.CorrectionService.DecisionRequest;
import com.payflow.employee.EmployeeRepository;
import com.payflow.employee.importing.ImportFileParser;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.security.CurrentUser;
import com.payflow.shared.time.CompanyClock;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class AttendanceController {

    public record VersionRequest(@NotNull Long version) {
    }

    private final AttendanceService attendance;
    private final CorrectionService corrections;
    private final AttendanceImportService imports;
    private final EmployeeRepository employees;
    private final CompanyClock clock;

    public AttendanceController(AttendanceService attendance, CorrectionService corrections, AttendanceImportService imports,
            EmployeeRepository employees, CompanyClock clock) {
        this.clock = clock;
        this.attendance = attendance;
        this.corrections = corrections;
        this.imports = imports;
        this.employees = employees;
    }

    @GetMapping("/me/attendance")
    @PreAuthorize("hasAuthority('self:attendance')")
    public ApiResponse<MonthView> myMonth(@RequestParam(required = false) String month) {
        return ApiResponse.ok(attendance.month(CurrentUser.companyId(), CurrentUser.employeeId(), month(month, CurrentUser.companyId())));
    }

    @PostMapping("/me/attendance/check-in")
    @PreAuthorize("hasAuthority('self:attendance')")
    public ApiResponse<RecordView> checkIn() {
        return ApiResponse.ok("Checked in", attendance.checkIn(CurrentUser.companyId(), CurrentUser.userId(), CurrentUser.employeeId()));
    }

    @PostMapping("/me/attendance/check-out")
    @PreAuthorize("hasAuthority('self:attendance')")
    public ApiResponse<RecordView> checkOut() {
        return ApiResponse.ok("Checked out", attendance.checkOut(CurrentUser.companyId(), CurrentUser.userId(), CurrentUser.employeeId()));
    }

    @GetMapping("/me/attendance/corrections")
    @PreAuthorize("hasAuthority('self:attendance')")
    public ApiResponse<List<CorrectionView>> myCorrections() {
        return ApiResponse.ok(corrections.mine(CurrentUser.companyId(), CurrentUser.employeeId()));
    }

    @PostMapping("/me/attendance/corrections")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('self:attendance')")
    public ApiResponse<CorrectionView> requestCorrection(@Valid @RequestBody CorrectionRequest request) {
        AuthPrincipal principal = CurrentUser.get();
        return ApiResponse.ok("Correction requested", corrections.submit(principal, CurrentUser.employeeId(), request));
    }

    @PostMapping("/me/attendance/corrections/{id}/cancel")
    @PreAuthorize("hasAuthority('self:attendance')")
    public ApiResponse<CorrectionView> cancelCorrection(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Request cancelled", corrections.cancel(CurrentUser.companyId(), CurrentUser.employeeId(), id, request.version()));
    }

    @GetMapping("/attendance")
    @PreAuthorize("hasAuthority('attendance:read')")
    public ApiResponse<List<RecordView>> list(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) UUID employeeId,
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(attendance.list(CurrentUser.companyId(), employeeId, null, from, to, status));
    }

    @GetMapping("/attendance/employees/{employeeId}/month")
    @PreAuthorize("hasAuthority('attendance:read')")
    public ApiResponse<MonthView> employeeMonth(@PathVariable UUID employeeId, @RequestParam(required = false) String month) {
        return ApiResponse.ok(attendance.month(CurrentUser.companyId(), employeeId, month(month, CurrentUser.companyId())));
    }

    @PutMapping("/attendance")
    @PreAuthorize("hasAuthority('attendance:manage')")
    public ApiResponse<RecordView> upsert(@Valid @RequestBody ManualRequest request) {
        return ApiResponse.ok("Attendance saved", attendance.upsertManual(CurrentUser.companyId(), CurrentUser.userId(), CurrentUser.get().employeeId(), request));
    }

    @DeleteMapping("/attendance/{id}")
    @PreAuthorize("hasAuthority('attendance:manage')")
    public ApiResponse<Void> delete(@PathVariable UUID id, @RequestParam long version) {
        attendance.delete(CurrentUser.companyId(), CurrentUser.get().employeeId(), id, version);
        return ApiResponse.ok("Attendance removed", null);
    }

    @GetMapping("/attendance/import/template")
    @PreAuthorize("hasAuthority('attendance:manage')")
    public ResponseEntity<byte[]> template(@RequestParam(defaultValue = "csv") String format) {
        ImportFileParser.Format f = "xlsx".equalsIgnoreCase(format) ? ImportFileParser.Format.XLSX : ImportFileParser.Format.CSV;
        MediaType type = f == ImportFileParser.Format.CSV ? new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8)
                : MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("payflow-attendance-import." + f.name().toLowerCase(Locale.ROOT)).build().toString())
                .contentType(type).body(imports.template(f));
    }

    @PostMapping(path = "/attendance/import/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('attendance:manage')")
    public ApiResponse<Result> preview(@RequestPart("file") MultipartFile file) throws IOException {
        return ApiResponse.ok("File checked", imports.preview(CurrentUser.get(), file.getOriginalFilename(), bytes(file)));
    }

    @PostMapping(path = "/attendance/import/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('attendance:manage')")
    public ApiResponse<Result> confirm(@RequestPart("file") MultipartFile file, @RequestParam(defaultValue = "false") boolean skipInvalid)
            throws IOException {
        return ApiResponse.ok("Attendance imported", imports.confirm(CurrentUser.get(), file.getOriginalFilename(), bytes(file), skipInvalid));
    }

    @GetMapping("/team/attendance")
    @PreAuthorize("hasAuthority('team:read')")
    public ApiResponse<List<RecordView>> team(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) UUID employeeId) {
        UUID manager = CurrentUser.employeeId();
        if (employeeId != null && !employees.isInTeam(CurrentUser.companyId(), manager, employeeId)) {
            throw ApiException.notFound("Employee");
        }
        return ApiResponse.ok(attendance.list(CurrentUser.companyId(), employeeId, manager, from, to, null));
    }

    @GetMapping("/team/attendance/{employeeId}/month")
    @PreAuthorize("hasAuthority('team:read')")
    public ApiResponse<MonthView> teamMonth(@PathVariable UUID employeeId, @RequestParam(required = false) String month) {
        if (!employees.isInTeam(CurrentUser.companyId(), CurrentUser.employeeId(), employeeId)) {
            throw ApiException.notFound("Employee");
        }
        return ApiResponse.ok(attendance.month(CurrentUser.companyId(), employeeId, month(month, CurrentUser.companyId())));
    }

    @GetMapping("/attendance-corrections")
    @PreAuthorize("hasAuthority('attendance_correction:decide')")
    public ApiResponse<List<CorrectionView>> inbox(@RequestParam(required = false) String status) {
        return ApiResponse.ok(corrections.inbox(CurrentUser.get(), status));
    }

    @PostMapping("/attendance-corrections/{id}/{decision:approve|reject}")
    @PreAuthorize("hasAuthority('attendance_correction:decide')")
    public ApiResponse<CorrectionView> decide(@PathVariable UUID id, @PathVariable String decision,
            @Valid @RequestBody DecisionRequest request) {
        boolean approve = "approve".equals(decision);
        return ApiResponse.ok(approve ? "Correction approved" : "Correction rejected", corrections.decide(CurrentUser.get(), id, approve, request));
    }

    private static byte[] bytes(MultipartFile file) throws IOException {
        if (file.getSize() > ImportFileParser.MAX_BYTES) {
            throw ApiException.validation("file", "must be 2 MB or smaller");
        }
        return file.getBytes();
    }

    private YearMonth month(String value, UUID companyId) {
        if (value == null || value.isBlank()) {
            return YearMonth.from(clock.today(companyId));
        }
        try {
            return YearMonth.parse(value);
        } catch (DateTimeParseException e) {
            throw ApiException.validation("month", "must be YYYY-MM");
        }
    }
}
