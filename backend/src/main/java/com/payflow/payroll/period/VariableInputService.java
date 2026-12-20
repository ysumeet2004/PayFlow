package com.payflow.payroll.period;

import com.payflow.audit.AuditService;
import com.payflow.payroll.period.PayrollPeriodService.PeriodView;
import com.payflow.shared.api.Versions;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VariableInputService {

    public record InputRequest(
            @NotNull UUID employeeId,
            @NotNull @Pattern(regexp = "BONUS|ARREARS|ONE_TIME_EARNING|REIMBURSEMENT|ONE_TIME_DEDUCTION|OVERTIME_HOURS") String inputType,
            @NotBlank @Size(min = 2, max = 80) String label,
            @NotNull @DecimalMin("0.01") @DecimalMax("999999999999.99") BigDecimal amount,
            @Size(max = 500) String notes,
            Long version) {
    }

    public record DecisionRequest(@Size(max = 500) String notes, @NotNull Long version) {
    }

    public record InputView(UUID id, UUID periodId, UUID employeeId, String employeeCode, String employeeName, String inputType, String label,
            BigDecimal amount, String status, String notes, UUID createdBy, UUID updatedBy, OffsetDateTime approvedAt, OffsetDateTime createdAt, long version) {
    }

    private static final String SELECT = """
            select i.*, e.employee_code, e.first_name || ' ' || e.last_name as employee_name
            from payflow.payroll_variable_inputs i join payflow.employees e on e.company_id = i.company_id and e.id = i.employee_id
            """;

    private final JdbcClient jdbc;
    private final PayrollPeriodService periods;
    private final AuditService audit;

    public VariableInputService(JdbcClient jdbc, PayrollPeriodService periods, AuditService audit) {
        this.jdbc = jdbc;
        this.periods = periods;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<InputView> list(UUID companyId, UUID periodId) {
        periods.get(companyId, periodId);
        return jdbc.sql(SELECT + " where i.company_id = :c and i.period_id = :p order by e.employee_code, i.created_at")
                .param("c", companyId).param("p", periodId).query(this::map).list();
    }

    @Transactional
    public InputView create(AuthPrincipal principal, UUID periodId, InputRequest r) {
        UUID companyId = principal.companyId();
        PeriodView p = open(companyId, periodId);
        validate(principal, p, r);
        UUID id = jdbc.sql("""
                insert into payflow.payroll_variable_inputs (company_id, period_id, employee_id, input_type, label, amount, notes, created_by)
                values (:c, :p, :e, :t, :l, :a, :n, :u) returning id
                """).param("c", companyId).param("p", periodId).param("e", r.employeeId()).param("t", r.inputType()).param("l", r.label().trim())
                .param("a", r.amount().setScale(2, RoundingMode.HALF_UP)).param("n", blank(r.notes())).param("u", principal.userId())
                .query(UUID.class).single();
        audit.record("PAYROLL_INPUT_CREATED", "PAYROLL_INPUT", id, null,
                Map.of("employeeId", r.employeeId().toString(), "type", r.inputType(), "amount", r.amount().toPlainString()));
        return get(companyId, id);
    }

    @Transactional
    public InputView update(AuthPrincipal principal, UUID id, InputRequest r) {
        UUID companyId = principal.companyId();
        InputView current = locked(companyId, id);
        PeriodView p = open(companyId, current.periodId());
        if (!"PENDING".equals(current.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only pending inputs can change");
        }
        validate(principal, p, r);
        int rows = jdbc.sql("""
                update payflow.payroll_variable_inputs set employee_id = :e, input_type = :t, label = :l, amount = :a, notes = :n,
                    updated_by = :u, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("e", r.employeeId()).param("t", r.inputType()).param("l", r.label().trim())
                .param("a", r.amount().setScale(2, RoundingMode.HALF_UP)).param("n", blank(r.notes())).param("u", principal.userId())
                .param("c", companyId).param("id", id).param("v", Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The input changed; reload and try again");
        }
        audit.record("PAYROLL_INPUT_UPDATED", "PAYROLL_INPUT", id, null, Map.of("amount", r.amount().toPlainString()));
        return get(companyId, id);
    }

    @Transactional
    public InputView decide(AuthPrincipal principal, UUID id, String decision, DecisionRequest r) {
        UUID companyId = principal.companyId();
        InputView current = locked(companyId, id);
        open(companyId, current.periodId());
        if (current.version() != r.version()) {
            throw ApiException.conflict("STALE_UPDATE", "The input changed; reload and try again");
        }
        String target = switch (decision) {
            case "approve" -> "APPROVED";
            case "reject" -> "REJECTED";
            default -> "CANCELLED";
        };
        boolean fromPending = "PENDING".equals(current.status());
        boolean cancelApproved = "CANCELLED".equals(target) && "APPROVED".equals(current.status());
        if (!fromPending && !cancelApproved) {
            throw ApiException.conflict("INVALID_TRANSITION", "This input is already " + current.status().toLowerCase());
        }
        if (!"CANCELLED".equals(target)) {
            if (principal.userId().equals(current.createdBy()) || principal.userId().equals(current.updatedBy())) {
                throw ApiException.forbidden("SELF_APPROVAL", "Inputs are approved by someone other than the person who entered them");
            }
            if (current.employeeId().equals(principal.employeeId())) {
                throw ApiException.forbidden("SELF_APPROVAL", "Your own payroll inputs are approved by someone else");
            }
        }
        if ("REJECTED".equals(target) && (r.notes() == null || r.notes().isBlank())) {
            throw ApiException.validation("notes", "is required when rejecting");
        }
        jdbc.sql("""
                update payflow.payroll_variable_inputs set status = :s, approved_at = case when :s = 'APPROVED' then now() end,
                    approved_by = case when :s = 'APPROVED' then cast(:u as uuid) end, notes = coalesce(:n, notes), version = version + 1
                where company_id = :c and id = :id
                """).param("s", target).param("u", principal.userId()).param("n", blank(r.notes())).param("c", companyId).param("id", id).update();
        audit.record("PAYROLL_INPUT_" + target, "PAYROLL_INPUT", id);
        return get(companyId, id);
    }

    @Transactional(readOnly = true)
    public InputView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where i.company_id = :c and i.id = :id").param("c", companyId).param("id", id).query(this::map)
                .optional().orElseThrow(() -> ApiException.notFound("Payroll input"));
    }

    private InputView locked(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where i.company_id = :c and i.id = :id for update of i").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Payroll input"));
    }

    private PeriodView open(UUID companyId, UUID periodId) {
        PeriodView p = periods.lockedForUpdate(companyId, periodId);
        if (!"OPEN".equals(p.status())) {
            throw ApiException.conflict("PERIOD_LOCKED", "Payroll period " + p.code() + " is " + p.status().toLowerCase());
        }
        return p;
    }

    private void validate(AuthPrincipal principal, PeriodView p, InputRequest r) {
        if (r.employeeId().equals(principal.employeeId())) {
            throw ApiException.forbidden("SELF_ACTION_FORBIDDEN", "Your own payroll inputs are entered by someone else");
        }
        if ("OVERTIME_HOURS".equals(r.inputType()) && r.amount().compareTo(BigDecimal.valueOf(200)) > 0) {
            throw ApiException.validation("amount", "overtime hours must be at most 200");
        }
        boolean eligible = jdbc.sql("""
                select exists (select 1 from payflow.employees where company_id = :c and id = :e and payroll_eligible and hire_date <= :end
                  and (termination_date is null or termination_date >= :start) and employment_status <> 'PENDING_REVIEW')
                """).param("c", principal.companyId()).param("e", r.employeeId()).param("end", p.periodEnd()).param("start", p.periodStart())
                .query(Boolean.class).single();
        if (!eligible) {
            throw ApiException.validation("employeeId", "is not on payroll in " + p.code());
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private InputView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new InputView(rs.getObject("id", UUID.class), rs.getObject("period_id", UUID.class), rs.getObject("employee_id", UUID.class),
                rs.getString("employee_code"), rs.getString("employee_name"), rs.getString("input_type"), rs.getString("label"),
                rs.getBigDecimal("amount"), rs.getString("status"), rs.getString("notes"), rs.getObject("created_by", UUID.class), rs.getObject("updated_by", UUID.class),
                rs.getObject("approved_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class), rs.getLong("version"));
    }
}
