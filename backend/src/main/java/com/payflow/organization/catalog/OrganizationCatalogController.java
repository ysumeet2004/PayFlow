package com.payflow.organization.catalog;

import com.payflow.organization.catalog.DesignationService.DesignationRequest;
import com.payflow.organization.catalog.DesignationService.DesignationView;
import com.payflow.organization.catalog.HolidayService.HolidayRequest;
import com.payflow.organization.catalog.HolidayService.HolidayView;
import com.payflow.organization.catalog.JobLevelService.JobLevelRequest;
import com.payflow.organization.catalog.JobLevelService.JobLevelView;
import com.payflow.organization.catalog.LocationService.LocationRequest;
import com.payflow.organization.catalog.LocationService.LocationView;
import com.payflow.organization.catalog.WorkScheduleService.WorkScheduleRequest;
import com.payflow.organization.catalog.WorkScheduleService.WorkScheduleView;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class OrganizationCatalogController {

    private static final String READ = "hasAnyAuthority('org:read', 'org:manage')";
    private static final String MANAGE = "hasAuthority('org:manage')";

    private final JobLevelService jobLevels;
    private final DesignationService designations;
    private final LocationService locations;
    private final HolidayService holidays;
    private final WorkScheduleService schedules;

    public OrganizationCatalogController(JobLevelService jobLevels, DesignationService designations, LocationService locations,
            HolidayService holidays, WorkScheduleService schedules) {
        this.jobLevels = jobLevels;
        this.designations = designations;
        this.locations = locations;
        this.holidays = holidays;
        this.schedules = schedules;
    }

    @GetMapping("/job-levels")
    @PreAuthorize(READ)
    public ApiResponse<List<JobLevelView>> jobLevels(@RequestParam(defaultValue = "false") boolean includeArchived) {
        return ApiResponse.ok(jobLevels.list(CurrentUser.companyId(), includeArchived));
    }

    @PostMapping("/job-levels")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(MANAGE)
    public ApiResponse<JobLevelView> createJobLevel(@Valid @RequestBody JobLevelRequest request) {
        return ApiResponse.ok("Job level created", jobLevels.create(CurrentUser.companyId(), request));
    }

    @PutMapping("/job-levels/{id}")
    @PreAuthorize(MANAGE)
    public ApiResponse<JobLevelView> updateJobLevel(@PathVariable UUID id, @Valid @RequestBody JobLevelRequest request) {
        return ApiResponse.ok("Job level updated", jobLevels.update(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/job-levels/{id}/{action:archive|restore}")
    @PreAuthorize(MANAGE)
    public ApiResponse<JobLevelView> archiveJobLevel(@PathVariable UUID id, @PathVariable String action) {
        return ApiResponse.ok("Job level " + action + "d", jobLevels.setArchived(CurrentUser.companyId(), id, "archive".equals(action)));
    }

    @GetMapping("/designations")
    @PreAuthorize(READ)
    public ApiResponse<List<DesignationView>> designations(@RequestParam(defaultValue = "false") boolean includeArchived,
            @RequestParam(required = false) String q) {
        return ApiResponse.ok(designations.list(CurrentUser.companyId(), includeArchived, q));
    }

    @PostMapping("/designations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(MANAGE)
    public ApiResponse<DesignationView> createDesignation(@Valid @RequestBody DesignationRequest request) {
        return ApiResponse.ok("Designation created", designations.create(CurrentUser.companyId(), request));
    }

    @PutMapping("/designations/{id}")
    @PreAuthorize(MANAGE)
    public ApiResponse<DesignationView> updateDesignation(@PathVariable UUID id, @Valid @RequestBody DesignationRequest request) {
        return ApiResponse.ok("Designation updated", designations.update(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/designations/{id}/{action:archive|restore}")
    @PreAuthorize(MANAGE)
    public ApiResponse<DesignationView> archiveDesignation(@PathVariable UUID id, @PathVariable String action) {
        return ApiResponse.ok("Designation " + action + "d", designations.setArchived(CurrentUser.companyId(), id, "archive".equals(action)));
    }

    @GetMapping("/locations")
    @PreAuthorize(READ)
    public ApiResponse<List<LocationView>> locations(@RequestParam(defaultValue = "false") boolean includeArchived) {
        return ApiResponse.ok(locations.list(CurrentUser.companyId(), includeArchived));
    }

    @PostMapping("/locations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(MANAGE)
    public ApiResponse<LocationView> createLocation(@Valid @RequestBody LocationRequest request) {
        return ApiResponse.ok("Location created", locations.create(CurrentUser.companyId(), request));
    }

    @PutMapping("/locations/{id}")
    @PreAuthorize(MANAGE)
    public ApiResponse<LocationView> updateLocation(@PathVariable UUID id, @Valid @RequestBody LocationRequest request) {
        return ApiResponse.ok("Location updated", locations.update(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/locations/{id}/{action:archive|restore}")
    @PreAuthorize(MANAGE)
    public ApiResponse<LocationView> archiveLocation(@PathVariable UUID id, @PathVariable String action) {
        return ApiResponse.ok("Location " + action + "d", locations.setArchived(CurrentUser.companyId(), id, "archive".equals(action)));
    }

    @GetMapping("/holidays")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<HolidayView>> holidays(@RequestParam(required = false) Integer year,
            @RequestParam(required = false) UUID locationId) {
        int y = year == null ? LocalDate.now().getYear() : year;
        if (y < 2000 || y > 2100) {
            throw com.payflow.shared.error.ApiException.validation("year", "must be between 2000 and 2100");
        }
        return ApiResponse.ok(holidays.list(CurrentUser.companyId(), y, locationId));
    }

    @PostMapping("/holidays")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(MANAGE)
    public ApiResponse<HolidayView> createHoliday(@Valid @RequestBody HolidayRequest request) {
        return ApiResponse.ok("Holiday added", holidays.create(CurrentUser.companyId(), request));
    }

    @DeleteMapping("/holidays/{id}")
    @PreAuthorize(MANAGE)
    public ApiResponse<Void> deleteHoliday(@PathVariable UUID id) {
        holidays.delete(CurrentUser.companyId(), id);
        return ApiResponse.ok("Holiday removed", null);
    }

    @GetMapping("/work-schedules")
    @PreAuthorize(READ)
    public ApiResponse<List<WorkScheduleView>> schedules(@RequestParam(defaultValue = "false") boolean includeArchived) {
        return ApiResponse.ok(schedules.list(CurrentUser.companyId(), includeArchived));
    }

    @PostMapping("/work-schedules")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(MANAGE)
    public ApiResponse<WorkScheduleView> createSchedule(@Valid @RequestBody WorkScheduleRequest request) {
        return ApiResponse.ok("Schedule created", schedules.create(CurrentUser.companyId(), request));
    }

    @PutMapping("/work-schedules/{id}")
    @PreAuthorize(MANAGE)
    public ApiResponse<WorkScheduleView> updateSchedule(@PathVariable UUID id, @Valid @RequestBody WorkScheduleRequest request) {
        return ApiResponse.ok("Schedule updated", schedules.update(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/work-schedules/{id}/{action:archive|restore}")
    @PreAuthorize(MANAGE)
    public ApiResponse<WorkScheduleView> archiveSchedule(@PathVariable UUID id, @PathVariable String action) {
        return ApiResponse.ok("Schedule " + action + "d", schedules.setArchived(CurrentUser.companyId(), id, "archive".equals(action)));
    }

    @PostMapping("/work-schedules/{id}/make-default")
    @PreAuthorize(MANAGE)
    public ApiResponse<WorkScheduleView> makeDefault(@PathVariable UUID id) {
        return ApiResponse.ok("Default schedule changed", schedules.makeDefault(CurrentUser.companyId(), id));
    }
}
