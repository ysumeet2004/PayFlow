package com.payflow.compensation;

import com.payflow.audit.AuditService;
import com.payflow.compensation.SalaryCalculator.Breakdown;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
public class AssignmentService {

    public record AssignmentRequest(
            UUID structureVersionId,
            @NotNull @DecimalMin("1") @DecimalMax("999999999999") BigDecimal annualCtc,
            @NotNull LocalDate effectiveFrom,
            @NotNull @Pattern(regexp = "JOINING|REVISION|PROMOTION|CORRECTION|IMPORT") String reason,
            Map<String, BigDecimal> overrides,
            @Size(max = 500) String notes) {
    }

    public record AssignmentView(UUID id, UUID employeeId, UUID structureVersionId, String structureName, int structureVersionNo,
            BigDecimal annualCtc, String currency, LocalDate effectiveFrom, LocalDate effectiveTo, String reason,
            Map<String, BigDecimal> overrides, String notes, OffsetDateTime createdAt, long version, Breakdown breakdown) {
    }

    private static final TypeReference<Map<String, BigDecimal>> OVERRIDES = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final StructureService structures;
    private final JsonMapper json;

    public AssignmentService(JdbcClient jdbc, AuditService audit, StructureService structures, JsonMapper json) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.structures = structures;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<AssignmentView> history(UUID companyId, UUID employeeId) {
        employeeExists(companyId, employeeId);
        return select(companyId, "a.employee_id = :e order by a.effective_from desc", Map.of("e", employeeId));
    }

    @Transactional(readOnly = true)
    public Optional<AssignmentView> current(UUID companyId, UUID employeeId, LocalDate on) {
        return select(companyId, "a.employee_id = :e and a.effective_from <= :d and (a.effective_to is null or a.effective_to >= :d)",
                Map.of("e", employeeId, "d", on)).stream().findFirst();
    }

    @Transactional
    public AssignmentView assign(UUID companyId, UUID actor, UUID actorEmployeeId, UUID employeeId, AssignmentRequest r) {
        assertNotSelf(actorEmployeeId, employeeId);
        record Emp(String status, LocalDate hired) {
        }
        Emp emp = jdbc.sql("select employment_status, hire_date from payflow.employees where company_id = :c and id = :e for update")
                .param("c", companyId).param("e", employeeId)
                .query((rs, n) -> new Emp(rs.getString(1), rs.getObject(2, LocalDate.class))).optional()
                .orElseThrow(() -> ApiException.notFound("Employee"));
        if ("TERMINATED".equals(emp.status())) {
            throw ApiException.rule("EMPLOYEE_TERMINATED", "Salary cannot be assigned to a terminated employee");
        }
        if (emp.hired() == null) {
            throw ApiException.rule("EMPLOYEE_NOT_ACTIVE", "Approve the employee profile before assigning salary");
        }
        if (r.effectiveFrom().isBefore(emp.hired())) {
            throw ApiException.validation("effectiveFrom", "cannot be before the joining date " + emp.hired());
        }
        if (periodFinalizedFrom(companyId, r.effectiveFrom())) {
            throw ApiException.rule("PERIOD_FINALIZED", "Payroll is already finalized for " + r.effectiveFrom()
                    + "; use an adjustment in a later run instead");
        }
        UUID versionId = r.structureVersionId() != null ? r.structureVersionId()
                : structures.defaultVersionOn(companyId, r.effectiveFrom()).orElseThrow(() -> ApiException.rule("NO_DEFAULT_STRUCTURE",
                        "Choose a salary structure; the default structure has no active version on " + r.effectiveFrom()));
        UUID inEffect = structures.versionInEffect(companyId, versionId, r.effectiveFrom())
                .orElseThrow(() -> ApiException.validation("structureVersionId", "does not exist"));
        if (!inEffect.equals(versionId)) {
            throw ApiException.validation("structureVersionId", "is not the version of this structure in effect on " + r.effectiveFrom());
        }
        Map<String, BigDecimal> overrides = StructureService.normalize(r.overrides());
        SalaryCalculator.compute(r.annualCtc(), structures.calculatorItems(companyId, versionId), overrides);
        Optional<AssignmentView> open = select(companyId, "a.employee_id = :e and (a.effective_to is null or a.effective_to >= :d) order by a.effective_from desc",
                Map.of("e", employeeId, "d", r.effectiveFrom())).stream().findFirst();
        boolean first = jdbc.sql("select not exists (select 1 from payflow.salary_assignments where company_id = :c and employee_id = :e)")
                .param("c", companyId).param("e", employeeId).query(Boolean.class).single();
        if (first && !"JOINING".equals(r.reason()) && !"IMPORT".equals(r.reason())) {
            throw ApiException.validation("reason", "the first assignment must be JOINING or IMPORT");
        }
        if (!first && "JOINING".equals(r.reason())) {
            throw ApiException.validation("reason", "JOINING is only for the first assignment");
        }
        if (open.isPresent()) {
            AssignmentView previous = open.get();
            if (previous.effectiveTo() != null) {
                throw ApiException.rule("ASSIGNMENT_OVERLAP", "A later assignment already exists from " + previous.effectiveFrom());
            }
            if (!r.effectiveFrom().isAfter(previous.effectiveFrom())) {
                throw ApiException.rule("ASSIGNMENT_OVERLAP", "A revision must start after " + previous.effectiveFrom());
            }
            jdbc.sql("""
                    update payflow.salary_assignments set effective_to = :to, version = version + 1
                    where company_id = :c and id = :id and effective_to is null
                    """).param("to", r.effectiveFrom().minusDays(1)).param("c", companyId).param("id", previous.id()).update();
        }
        String currency = jdbc.sql("select currency from payflow.companies where id = :c").param("c", companyId).query(String.class).single();
        UUID id = jdbc.sql("""
                insert into payflow.salary_assignments (company_id, employee_id, structure_version_id, annual_ctc, currency,
                    effective_from, reason, overrides, notes, created_by)
                values (:c, :e, :v, :ctc, :cur, :from, :reason, cast(:o as jsonb), :notes, :u) returning id
                """).param("c", companyId).param("e", employeeId).param("v", versionId)
                .param("ctc", r.annualCtc().setScale(2, java.math.RoundingMode.HALF_UP)).param("cur", currency)
                .param("from", r.effectiveFrom()).param("reason", r.reason()).param("o", json.writeValueAsString(overrides))
                .param("notes", r.notes() == null || r.notes().isBlank() ? null : r.notes().trim()).param("u", actor)
                .query(UUID.class).single();
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("employeeId", employeeId.toString());
        meta.put("reason", r.reason());
        meta.put("effectiveFrom", r.effectiveFrom().toString());
        meta.put("previousAssignmentId", open.map(a -> a.id().toString()).orElse(null));
        audit.record("SALARY_ASSIGNED", "SALARY_ASSIGNMENT", id, null, meta);
        return select(companyId, "a.id = :id", Map.of("id", id)).get(0);
    }

    @Transactional
    public void removeLatest(UUID companyId, UUID actorEmployeeId, UUID employeeId, UUID assignmentId, long expectedVersion) {
        assertNotSelf(actorEmployeeId, employeeId);
        jdbc.sql("select 1 from payflow.employees where company_id = :c and id = :e for update").param("c", companyId).param("e", employeeId)
                .query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("Employee"));
        AssignmentView target = select(companyId, "a.id = :id and a.employee_id = :e", Map.of("id", assignmentId, "e", employeeId))
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("Salary assignment"));
        if (target.version() != expectedVersion) {
            throw ApiException.conflict("STALE_UPDATE", "The assignment changed since you loaded it; reload and try again");
        }
        if (target.effectiveTo() != null) {
            throw ApiException.rule("ASSIGNMENT_NOT_LATEST", "Only the latest assignment can be removed");
        }
        if (periodFinalizedFrom(companyId, target.effectiveFrom()) || usedInPayroll(companyId, assignmentId)) {
            throw ApiException.conflict("IMMUTABLE_RECORD", "This assignment was already used by payroll and cannot be removed");
        }
        jdbc.sql("delete from payflow.salary_assignments where company_id = :c and id = :id").param("c", companyId).param("id", assignmentId).update();
        jdbc.sql("""
                update payflow.salary_assignments set effective_to = null, version = version + 1
                where company_id = :c and employee_id = :e and effective_to = :to
                """).param("c", companyId).param("e", employeeId).param("to", target.effectiveFrom().minusDays(1)).update();
        audit.record("SALARY_ASSIGNMENT_REMOVED", "SALARY_ASSIGNMENT", assignmentId, null, Map.of("employeeId", employeeId.toString()));
    }

    private static void assertNotSelf(UUID actorEmployeeId, UUID employeeId) {
        if (employeeId.equals(actorEmployeeId)) {
            throw ApiException.forbidden("SELF_ACTION_FORBIDDEN", "Your own salary must be managed by someone else");
        }
    }

    private boolean periodFinalizedFrom(UUID companyId, LocalDate from) {
        return jdbc.sql("select exists (select 1 from payflow.payroll_periods where company_id = :c and status = 'FINALIZED' and period_end >= :d)")
                .param("c", companyId).param("d", from).query(Boolean.class).single();
    }

    private boolean usedInPayroll(UUID companyId, UUID assignmentId) {
        return jdbc.sql("select exists (select 1 from payflow.payroll_results where company_id = :c and snapshot ->> 'salaryAssignmentId' = cast(:a as text))")
                .param("c", companyId).param("a", assignmentId).query(Boolean.class).single();
    }

    private void employeeExists(UUID companyId, UUID employeeId) {
        jdbc.sql("select 1 from payflow.employees where company_id = :c and id = :e").param("c", companyId).param("e", employeeId)
                .query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("Employee"));
    }

    private List<AssignmentView> select(UUID companyId, String where, Map<String, ?> params) {
        var spec = jdbc.sql("""
                select a.*, s.name as structure_name, v.version_no
                from payflow.salary_assignments a
                join payflow.salary_structure_versions v on v.company_id = a.company_id and v.id = a.structure_version_id
                join payflow.salary_structures s on s.company_id = v.company_id and s.id = v.structure_id
                where a.company_id = :c and\s""" + where).param("c", companyId);
        for (Map.Entry<String, ?> p : params.entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        return spec.query((rs, n) -> {
            UUID versionId = rs.getObject("structure_version_id", UUID.class);
            BigDecimal ctc = rs.getBigDecimal("annual_ctc");
            Map<String, BigDecimal> overrides = json.readValue(rs.getString("overrides"), OVERRIDES);
            return new AssignmentView(rs.getObject("id", UUID.class), rs.getObject("employee_id", UUID.class), versionId,
                    rs.getString("structure_name"), rs.getInt("version_no"), ctc, rs.getString("currency"),
                    rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class), rs.getString("reason"),
                    overrides, rs.getString("notes"), rs.getObject("created_at", OffsetDateTime.class), rs.getLong("version"),
                    SalaryCalculator.compute(ctc, structures.calculatorItems(companyId, versionId), overrides));
        }).list();
    }
}
