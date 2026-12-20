package com.payflow.employee;

import com.payflow.audit.AuditService;
import com.payflow.employee.EmployeeRepository.Filter;
import com.payflow.employee.EmployeeViews.Full;
import com.payflow.shared.api.PageQuery;
import com.payflow.shared.api.PageResult;
import com.payflow.shared.api.Versions;
import com.payflow.shared.crypto.DataCipher;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthorizationLoader;
import com.payflow.shared.time.CompanyClock;
import com.payflow.shared.security.AuthPrincipal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeService {

    private static final String ENTITY = "EMPLOYEE";
    private static final Set<String> MANAGER_ELIGIBLE = Set.of("ACTIVE", "ON_LEAVE", "NOTICE_PERIOD");
    private static final Map<String, Set<String>> TRANSITIONS = Map.of(
            "ACTIVE", Set.of("ON_LEAVE", "NOTICE_PERIOD", "TERMINATED"),
            "ON_LEAVE", Set.of("ACTIVE"),
            "NOTICE_PERIOD", Set.of("ACTIVE", "TERMINATED"),
            "PENDING_REVIEW", Set.of(),
            "TERMINATED", Set.of());

    private final EmployeeRepository repository;
    private final DataCipher cipher;
    private final AuditService audit;
    private final AuthorizationLoader authorization;
    private final CompanyClock clock;

    public EmployeeService(EmployeeRepository repository, DataCipher cipher, AuditService audit, AuthorizationLoader authorization,
            CompanyClock clock) {
        this.clock = clock;
        this.repository = repository;
        this.cipher = cipher;
        this.audit = audit;
        this.authorization = authorization;
    }

    @Transactional(readOnly = true)
    public PageResult<Object> listTeam(AuthPrincipal principal, Filter filter, PageQuery page) {
        if (!principal.has("team:read") || principal.employeeId() == null) {
            throw ApiException.forbidden("PERMISSION_DENIED", "You do not have permission to view a team");
        }
        Filter team = new Filter(filter.q(), filter.status(), filter.departmentId(), filter.designationId(), filter.locationId(),
                filter.managerId(), filter.employmentType(), principal.employeeId());
        EmployeeRepository.Page result = repository.list(principal.companyId(), team, page);
        List<Object> items = result.items().stream().map(e -> project(EmployeeAccess.TEAM, e)).toList();
        return PageResult.of(items, page, result.total());
    }

    @Transactional(readOnly = true)
    public PageResult<Object> list(AuthPrincipal principal, Filter filter, PageQuery page) {
        EmployeeAccess access = EmployeeAccess.of(principal);
        Filter effective = switch (access) {
            case FULL -> filter;
            case BASIC -> new Filter(filter.q(), filter.status(), filter.departmentId(), filter.designationId(), null, null, null, null);
            case TEAM -> new Filter(filter.q(), filter.status(), filter.departmentId(), filter.designationId(), filter.locationId(),
                    filter.managerId(), filter.employmentType(), principal.employeeId());
            case NONE -> throw ApiException.forbidden("PERMISSION_DENIED", "You do not have permission to view employees");
        };
        EmployeeRepository.Page result = repository.list(principal.companyId(), effective, page);
        List<Object> items = result.items().stream().map(e -> project(access, e)).toList();
        return PageResult.of(items, page, result.total());
    }

    @Transactional(readOnly = true)
    public Object get(AuthPrincipal principal, UUID id) {
        EmployeeAccess access = EmployeeAccess.of(principal);
        if (access == EmployeeAccess.NONE) {
            throw ApiException.notFound("Employee");
        }
        if (access == EmployeeAccess.TEAM && !repository.isInTeam(principal.companyId(), principal.employeeId(), id)) {
            throw ApiException.notFound("Employee");
        }
        return project(access, load(principal.companyId(), id));
    }

    @Transactional(readOnly = true)
    public Full getFull(UUID companyId, UUID id) {
        return load(companyId, id);
    }

    @Transactional(readOnly = true)
    public List<EmployeeViews.StatusEvent> history(UUID companyId, UUID id) {
        load(companyId, id);
        return repository.statusHistory(companyId, id);
    }

    @Transactional
    public Full create(UUID companyId, UUID actor, EmployeeRequest request) {
        return createInternal(companyId, actor, request, "ACTIVE", "MANUAL");
    }

    @Transactional
    public Full createInternal(UUID companyId, UUID actor, EmployeeRequest request, String status, String source) {
        validateRefs(companyId, null, request);
        String code = request.employeeCode() == null || request.employeeCode().isBlank()
                ? nextFreeCode(companyId)
                : request.employeeCode().trim().toUpperCase(Locale.ROOT);
        Sealed tax = sealTax(companyId, request.taxId());
        UUID inserted = repository.insert(companyId, code, request, status, source, tax.sealed(), tax.last4(), actor);
        repository.recordStatus(companyId, inserted, null, status, request.hireDate() == null ? clock.today(companyId) : request.hireDate(),
                "Created (" + source.toLowerCase(Locale.ROOT) + ")", actor);
        Full created = load(companyId, inserted);
        audit.record("EMPLOYEE_CREATED", ENTITY, inserted, AuditService.change(null, snapshot(created)), Map.of("source", source));
        return created;
    }

    @Transactional
    public Full update(UUID companyId, UUID id, EmployeeRequest request) {
        Full before = load(companyId, id);
        if ("TERMINATED".equals(before.employmentStatus())) {
            throw ApiException.conflict("EMPLOYEE_TERMINATED", "Terminated employee records are read-only");
        }
        long version = com.payflow.shared.api.Versions.require(request.version());
        if (request.employeeCode() != null && !request.employeeCode().isBlank()
                && !request.employeeCode().trim().equalsIgnoreCase(before.employeeCode())) {
            throw ApiException.validation("employeeCode", "cannot be changed");
        }
        validateRefs(companyId, id, request);
        boolean replaceTax = request.taxId() != null;
        Sealed tax = sealTax(companyId, request.taxId());
        if (!repository.update(companyId, id, version, request, tax.sealed(), tax.last4(), replaceTax)) {
            throw ApiException.conflict("STALE_UPDATE", "The employee was changed by someone else; reload and try again");
        }
        Full after = load(companyId, id);
        Map<String, Object> changes = AuditService.change(snapshot(before), snapshot(after));
        audit.record("EMPLOYEE_UPDATED", ENTITY, id, changes, replaceTax ? Map.of("taxIdChanged", true) : null);
        return after;
    }

    public record ApproveOnboardingRequest(
            @jakarta.validation.constraints.NotNull LocalDate hireDate,
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Pattern(regexp = "FULL_TIME|PART_TIME|CONTRACT|INTERN") String employmentType,
            UUID departmentId,
            UUID designationId,
            UUID locationId,
            UUID reportingManagerId,
            @jakarta.validation.constraints.NotNull Long version) {
    }

    public record ReturnOnboardingRequest(
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(min = 3, max = 500) String reason,
            @jakarta.validation.constraints.NotNull Long version) {
    }

    @Transactional
    public Full approveOnboarding(AuthPrincipal principal, UUID id, ApproveOnboardingRequest r) {
        UUID companyId = principal.companyId();
        Full before = pendingReview(principal, id);
        EmployeeRequest request = new EmployeeRequest(before.employeeCode(), before.firstName(), before.lastName(), before.email(),
                before.phone(), before.dateOfBirth(), r.departmentId(), r.designationId(), r.locationId(), r.reportingManagerId(),
                r.employmentType(), r.hireDate(), before.payrollEligible(), before.addressLine1(), before.addressLine2(), before.city(),
                before.state(), before.postalCode(), before.countryCode(), before.emergencyContactName(),
                before.emergencyContactRelationship(), before.emergencyContactPhone(), null, r.version());
        validateRefs(companyId, id, request);
        if (repository.periodClosedOn(companyId, r.hireDate())) {
            throw ApiException.rule("PERIOD_FINALIZED", "Payroll is already finalized for " + r.hireDate() + "; choose a later hire date");
        }
        if (!repository.update(companyId, id, Versions.require(r.version()), request, null, null, false)
                || !repository.changeStatus(companyId, id, r.version() + 1, "ACTIVE", null, null)) {
            throw ApiException.conflict("STALE_UPDATE", "The employee was changed by someone else; reload and try again");
        }
        repository.setReviewNote(companyId, id, null, null);
        repository.recordStatus(companyId, id, "PENDING_REVIEW", "ACTIVE", r.hireDate(), "Onboarding approved", principal.userId());
        Full after = load(companyId, id);
        audit.record("EMPLOYEE_ONBOARDING_APPROVED", ENTITY, id, AuditService.change(snapshot(before), snapshot(after)), null);
        return after;
    }

    @Transactional
    public Full returnOnboarding(AuthPrincipal principal, UUID id, ReturnOnboardingRequest r) {
        UUID companyId = principal.companyId();
        Full before = pendingReview(principal, id);
        if (!repository.setReviewNote(companyId, id, r.reason().trim(), Versions.require(r.version()))) {
            throw ApiException.conflict("STALE_UPDATE", "The employee was changed by someone else; reload and try again");
        }
        audit.record("EMPLOYEE_ONBOARDING_RETURNED", ENTITY, id, null, Map.of("reason", r.reason().trim()));
        return load(companyId, id);
    }

    @Transactional(readOnly = true)
    public java.util.Optional<String> reviewNote(UUID companyId, UUID id) {
        return repository.reviewNote(companyId, id);
    }

    @Transactional
    public void clearReviewNote(UUID companyId, UUID id) {
        repository.setReviewNote(companyId, id, null, null);
    }

    private Full pendingReview(AuthPrincipal principal, UUID id) {
        if (id.equals(principal.employeeId())) {
            throw ApiException.forbidden("SELF_APPROVAL", "Someone else must review your own onboarding");
        }
        Full current = load(principal.companyId(), id);
        if (!"PENDING_REVIEW".equals(current.employmentStatus())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only employees pending review can be approved or returned");
        }
        return current;
    }

    @Transactional
    public Full updateContact(UUID companyId, UUID id, ContactUpdateRequest r, String action) {
        Full before = load(companyId, id);
        if ("TERMINATED".equals(before.employmentStatus())) {
            throw ApiException.conflict("EMPLOYEE_TERMINATED", "Terminated employee records are read-only");
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("phone", EmployeeRepository.blank(r.phone()));
        p.put("a1", EmployeeRepository.blank(r.addressLine1()));
        p.put("a2", EmployeeRepository.blank(r.addressLine2()));
        p.put("city", EmployeeRepository.blank(r.city()));
        p.put("state", EmployeeRepository.blank(r.state()));
        p.put("postal", EmployeeRepository.blank(r.postalCode()));
        p.put("country", EmployeeRepository.blank(r.countryCode()));
        p.put("ecName", EmployeeRepository.blank(r.emergencyContactName()));
        p.put("ecRel", EmployeeRepository.blank(r.emergencyContactRelationship()));
        p.put("ecPhone", EmployeeRepository.blank(r.emergencyContactPhone()));
        if (!repository.updateContact(companyId, id, r.version(), p)) {
            throw ApiException.conflict("STALE_UPDATE", "Your profile was changed elsewhere; reload and try again");
        }
        Full after = load(companyId, id);
        audit.record(action, ENTITY, id, AuditService.change(contact(before), contact(after)), null);
        return after;
    }

    @Transactional
    public Full changeStatus(UUID companyId, UUID id, UUID actor, StatusChangeRequest r) {
        Full current = load(companyId, id);
        String from = current.employmentStatus();
        String to = r.toStatus();
        if (!TRANSITIONS.getOrDefault(from, Set.of()).contains(to)) {
            throw ApiException.conflict("INVALID_TRANSITION", "An employee cannot move from " + from + " to " + to);
        }
        LocalDate terminationDate = null;
        String terminationReason = null;
        if ("TERMINATED".equals(to)) {
            if (r.reason() == null || r.reason().isBlank()) {
                throw ApiException.validation("reason", "is required for termination");
            }
            if (current.hireDate() != null && r.effectiveDate().isBefore(current.hireDate())) {
                throw ApiException.validation("effectiveDate", "cannot be before the hire date");
            }
            if (repository.periodClosedOn(companyId, r.effectiveDate())) {
                throw ApiException.rule("PERIOD_FINALIZED", "The termination date falls in a finalized payroll period");
            }
            if (repository.activeDirectReports(companyId, id) > 0) {
                throw ApiException.conflict("HAS_DIRECT_REPORTS", "Reassign this employee's direct reports before terminating");
            }
            terminationDate = r.effectiveDate();
            terminationReason = r.reason().trim();
        }
        if (!repository.changeStatus(companyId, id, r.version(), to, terminationDate, terminationReason)) {
            throw ApiException.conflict("STALE_UPDATE", "The employee was changed by someone else; reload and try again");
        }
        repository.recordStatus(companyId, id, from, to, r.effectiveDate(), r.reason() == null ? null : r.reason().trim(), actor);
        if ("TERMINATED".equals(to)) {
            repository.clearDepartmentHead(companyId, id);
            repository.suspendLinkedMemberships(companyId, id).forEach(authorization::evict);
        }
        audit.record("EMPLOYEE_STATUS_CHANGED", ENTITY, id, Map.of("before", Map.of("status", from), "after", Map.of("status", to)),
                Map.of("effectiveDate", r.effectiveDate().toString()));
        return load(companyId, id);
    }

    private void validateRefs(UUID companyId, UUID selfId, EmployeeRequest r) {
        if (r.departmentId() != null && !repository.refActive(companyId, "departments", r.departmentId())) {
            throw ApiException.validation("departmentId", "does not exist or is archived");
        }
        if (r.designationId() != null && !repository.refActive(companyId, "designations", r.designationId())) {
            throw ApiException.validation("designationId", "does not exist or is archived");
        }
        if (r.locationId() != null && !repository.refActive(companyId, "locations", r.locationId())) {
            throw ApiException.validation("locationId", "does not exist or is archived");
        }
        if (r.reportingManagerId() != null) {
            if (r.reportingManagerId().equals(selfId)) {
                throw ApiException.validation("reportingManagerId", "cannot be the employee themself");
            }
            String status = repository.statusOf(companyId, r.reportingManagerId())
                    .orElseThrow(() -> ApiException.validation("reportingManagerId", "does not exist"));
            if (!MANAGER_ELIGIBLE.contains(status)) {
                throw ApiException.validation("reportingManagerId", "must be an active employee");
            }
        }
        if (r.hireDate() != null && r.hireDate().isAfter(clock.today(companyId).plusYears(1))) {
            throw ApiException.validation("hireDate", "cannot be more than a year in the future");
        }
        if (r.countryCode() != null && !r.countryCode().isBlank()
                && !Set.of(Locale.getISOCountries()).contains(r.countryCode())) {
            throw ApiException.validation("countryCode", "is not an ISO 3166 country code");
        }
    }

    private String nextFreeCode(UUID companyId) {
        for (int attempt = 0; attempt < 50; attempt++) {
            String code = repository.nextCode(companyId);
            if (!repository.codeExists(companyId, code)) {
                return code;
            }
        }
        throw ApiException.conflict("CODE_EXHAUSTED", "Could not allocate an employee code; supply one explicitly");
    }

    private record Sealed(DataCipher.Sealed sealed, String last4) {
    }

    private Sealed sealTax(UUID companyId, String taxId) {
        if (taxId == null || taxId.isBlank()) {
            return new Sealed(null, null);
        }
        String normalized = taxId.trim().toUpperCase(Locale.ROOT);
        return new Sealed(cipher.encrypt(normalized, "employee-tax:" + companyId), DataCipher.last4(normalized));
    }

    private Full load(UUID companyId, UUID id) {
        return repository.find(companyId, id).orElseThrow(() -> ApiException.notFound("Employee"));
    }

    private static Object project(EmployeeAccess access, Full e) {
        return switch (access) {
            case FULL -> e;
            case BASIC -> e.basic();
            case TEAM -> e.team();
            case NONE -> throw new IllegalStateException();
        };
    }

    private static Map<String, Object> snapshot(Full e) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("employeeCode", e.employeeCode());
        map.put("firstName", e.firstName());
        map.put("lastName", e.lastName());
        map.put("email", e.email());
        map.put("departmentId", e.department() == null ? null : e.department().id().toString());
        map.put("designationId", e.designation() == null ? null : e.designation().id().toString());
        map.put("locationId", e.location() == null ? null : e.location().id().toString());
        map.put("reportingManagerId", e.reportingManager() == null ? null : e.reportingManager().id().toString());
        map.put("employmentType", e.employmentType());
        map.put("hireDate", e.hireDate() == null ? null : e.hireDate().toString());
        map.put("payrollEligible", e.payrollEligible());
        return map;
    }

    private static Map<String, Object> contact(Full e) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("phone", e.phone());
        map.put("city", e.city());
        map.put("state", e.state());
        map.put("countryCode", e.countryCode());
        map.put("emergencyContactName", e.emergencyContactName());
        return map;
    }
}
