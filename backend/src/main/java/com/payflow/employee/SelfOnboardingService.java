package com.payflow.employee;

import com.payflow.audit.AuditService;
import com.payflow.employee.BankAccountService.BankAccountRequest;
import com.payflow.employee.BankAccountService.BankAccountView;
import com.payflow.employee.EmployeeViews.Full;
import com.payflow.shared.db.DbContextHolder;
import com.payflow.shared.db.DbContextSwitcher;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.security.AuthorizationLoader;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SelfOnboardingService {

    public enum State { NOT_STARTED, SUBMITTED, CHANGES_REQUESTED, COMPLETED }

    public record SelfOnboardingRequest(
            @NotBlank @Size(min = 2, max = 50) String firstName,
            @NotBlank @Size(min = 2, max = 50) String lastName,
            @Pattern(regexp = "^$|\\+?[0-9 ()-]{6,20}") String phone,
            @Past LocalDate dateOfBirth,
            @Size(max = 200) String addressLine1,
            @Size(max = 200) String addressLine2,
            @Size(max = 100) String city,
            @Size(max = 100) String state,
            @Size(max = 20) String postalCode,
            @Pattern(regexp = "^$|[A-Z]{2}") String countryCode,
            @Size(max = 120) String emergencyContactName,
            @Size(max = 60) String emergencyContactRelationship,
            @Pattern(regexp = "^$|\\+?[0-9 ()-]{6,20}") String emergencyContactPhone,
            @Pattern(regexp = "^$|[A-Za-z0-9]{5,20}") String taxId,
            @Valid BankAccountRequest bankAccount,
            Long version) {
    }

    public record OnboardingView(State state, String reviewNote, Full profile, List<BankAccountView> bankAccounts) {
    }

    private final JdbcClient jdbc;
    private final EmployeeService employees;
    private final BankAccountService banks;
    private final DbContextSwitcher switcher;
    private final AuthorizationLoader authorization;
    private final AuditService audit;

    public SelfOnboardingService(JdbcClient jdbc, EmployeeService employees, BankAccountService banks, DbContextSwitcher switcher,
            AuthorizationLoader authorization, AuditService audit) {
        this.jdbc = jdbc;
        this.employees = employees;
        this.banks = banks;
        this.switcher = switcher;
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public OnboardingView view(AuthPrincipal principal) {
        if (principal.employeeId() == null) {
            requireInvitation(principal);
            return new OnboardingView(State.NOT_STARTED, null, null, List.of());
        }
        Full profile = employees.getFull(principal.companyId(), principal.employeeId());
        String note = employees.reviewNote(principal.companyId(), profile.id()).orElse(null);
        State state = !"PENDING_REVIEW".equals(profile.employmentStatus()) ? State.COMPLETED
                : note == null ? State.SUBMITTED : State.CHANGES_REQUESTED;
        return new OnboardingView(state, note, profile, banks.list(principal.companyId(), profile.id()));
    }

    @Transactional
    public OnboardingView submit(AuthPrincipal principal, SelfOnboardingRequest r) {
        UUID companyId = principal.companyId();
        UUID employeeId = principal.employeeId();
        if (employeeId == null) {
            requireInvitation(principal);
            Full created = employees.createInternal(companyId, principal.userId(), request(r, principal.email(), null, null), "PENDING_REVIEW",
                    "SELF_ONBOARDING");
            employeeId = created.id();
            int linked = jdbc.sql("""
                    update payflow.memberships set employee_id = :e, version = version + 1
                    where company_id = :c and id = :m and employee_id is null and status = 'ACTIVE'
                    """).param("e", employeeId).param("c", companyId).param("m", principal.membershipId()).update();
            if (linked != 1) {
                throw ApiException.conflict("STALE_UPDATE", "Your access changed while submitting; reload and try again");
            }
            authorization.evict(principal.membershipId());
            switcher.switchTo(DbContextHolder.get().asSelf(employeeId));
        } else {
            Full current = employees.getFull(companyId, employeeId);
            if (!"PENDING_REVIEW".equals(current.employmentStatus())) {
                throw ApiException.conflict("ONBOARDING_COMPLETED", "Your profile is already approved; use your profile page instead");
            }
            if (r.version() == null) {
                throw ApiException.validation("version", "is required when updating your submission");
            }
            employees.update(companyId, employeeId, request(r, current.email(), current, r.version()));
            employees.clearReviewNote(companyId, employeeId);
        }
        if (r.bankAccount() != null) {
            jdbc.sql("""
                    update payflow.employee_bank_accounts set status = 'REJECTED', rejection_reason = 'Replaced by a newer submission', version = version + 1
                    where company_id = :c and employee_id = :e and status = 'PENDING_VERIFICATION' and submitted_by = :u
                    """).param("c", companyId).param("e", employeeId).param("u", principal.userId()).update();
            banks.submit(principal, employeeId, r.bankAccount(), false);
        }
        audit.record("EMPLOYEE_ONBOARDING_SUBMITTED", "EMPLOYEE", employeeId, null, Map.of("bankDetails", r.bankAccount() != null));
        Full profile = employees.getFull(companyId, employeeId);
        return new OnboardingView(State.SUBMITTED, null, profile, banks.list(companyId, employeeId));
    }

    private void requireInvitation(AuthPrincipal principal) {
        boolean invited = jdbc.sql("""
                select exists (select 1 from payflow.invitations where company_id = :c and accepted_by = :u
                               and purpose = 'SELF_ONBOARDING' and status = 'ACCEPTED')
                """).param("c", principal.companyId()).param("u", principal.userId()).query(Boolean.class).single();
        if (!invited) {
            throw ApiException.notFound("Onboarding");
        }
    }

    private static EmployeeRequest request(SelfOnboardingRequest r, String email, Full current, Long version) {
        return new EmployeeRequest(current == null ? null : current.employeeCode(), r.firstName().trim(), r.lastName().trim(), email,
                r.phone(), r.dateOfBirth(),
                current == null || current.department() == null ? null : current.department().id(),
                current == null || current.designation() == null ? null : current.designation().id(),
                current == null || current.location() == null ? null : current.location().id(),
                current == null || current.reportingManager() == null ? null : current.reportingManager().id(),
                current == null ? "FULL_TIME" : current.employmentType(), null, true, r.addressLine1(), r.addressLine2(), r.city(),
                r.state(), r.postalCode(), r.countryCode(), r.emergencyContactName(), r.emergencyContactRelationship(),
                r.emergencyContactPhone(), r.taxId() == null || r.taxId().isBlank() ? null : r.taxId(), version);
    }
}
