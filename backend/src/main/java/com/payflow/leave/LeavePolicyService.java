package com.payflow.leave;

import com.payflow.audit.AuditService;
import com.payflow.shared.api.Versions;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LeavePolicyService {

    public record TypeRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_]{2,10}") String code,
            @NotBlank @Size(min = 2, max = 60) String name,
            @NotNull Boolean paid,
            Boolean requiresApproval,
            Boolean allowHalfDay,
            @Pattern(regexp = "^$|#[0-9a-fA-F]{6}") String color,
            Long version) {
    }

    public record PolicyRequest(
            @NotNull LocalDate effectiveFrom,
            @DecimalMin("0") @DecimalMax("366") BigDecimal entitlementDays,
            @NotNull @Pattern(regexp = "ANNUAL_UPFRONT|MONTHLY|NONE") String accrual,
            @DecimalMin("0") @DecimalMax("366") BigDecimal carryForwardMax,
            Boolean allowNegative,
            @Min(0) @Max(3650) Integer minServiceDays,
            @Min(1) @Max(366) Integer maxConsecutiveDays,
            Long version) {
    }

    public record Policy(UUID id, UUID leaveTypeId, int versionNo, LocalDate effectiveFrom, LocalDate effectiveTo,
            BigDecimal entitlementDays, String accrual, BigDecimal carryForwardMax, boolean allowNegative, int minServiceDays,
            Integer maxConsecutiveDays, String status, OffsetDateTime activatedAt, long version) {
    }

    public record LeaveType(UUID id, String code, String name, boolean paid, boolean requiresApproval, boolean allowHalfDay, String color,
            String status, Policy currentPolicy, long version) {
    }

    private final JdbcClient jdbc;
    private final AuditService audit;

    public LeavePolicyService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<LeaveType> types(UUID companyId, LocalDate today, boolean includeArchived) {
        return jdbc.sql("""
                select * from payflow.leave_types where company_id = :c and (:all or status = 'ACTIVE') order by code
                """).param("c", companyId).param("all", includeArchived)
                .query((rs, n) -> new LeaveType(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                        rs.getBoolean("paid"), rs.getBoolean("requires_approval"), rs.getBoolean("allow_half_day"), rs.getString("color"),
                        rs.getString("status"), null, rs.getLong("version")))
                .list().stream()
                .map(t -> new LeaveType(t.id(), t.code(), t.name(), t.paid(), t.requiresApproval(), t.allowHalfDay(), t.color(), t.status(),
                        policyOn(companyId, t.id(), today).orElse(null), t.version()))
                .toList();
    }

    @Transactional(readOnly = true)
    public LeaveType type(UUID companyId, UUID id, LocalDate today) {
        return types(companyId, today, true).stream().filter(t -> t.id().equals(id)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Leave type"));
    }

    @Transactional
    public LeaveType createType(UUID companyId, TypeRequest r, LocalDate today) {
        UUID id = jdbc.sql("""
                insert into payflow.leave_types (company_id, code, name, paid, requires_approval, allow_half_day, color)
                values (:c, :code, :name, :paid, :req, :half, :color) returning id
                """).param("c", companyId).param("code", r.code().toUpperCase(Locale.ROOT)).param("name", r.name().trim())
                .param("paid", r.paid()).param("req", r.requiresApproval() == null || r.requiresApproval())
                .param("half", r.allowHalfDay() == null || r.allowHalfDay())
                .param("color", r.color() == null || r.color().isBlank() ? "#64748b" : r.color()).query(UUID.class).single();
        audit.record("LEAVE_TYPE_CREATED", "LEAVE_TYPE", id, null, Map.of("code", r.code().toUpperCase(Locale.ROOT)));
        return type(companyId, id, today);
    }

    @Transactional
    public LeaveType updateType(UUID companyId, UUID id, TypeRequest r, LocalDate today) {
        LeaveType before = type(companyId, id, today);
        if (!before.code().equals(r.code().toUpperCase(Locale.ROOT))) {
            throw ApiException.validation("code", "cannot be changed");
        }
        if (before.paid() != r.paid() && used(companyId, id)) {
            throw ApiException.conflict("LEAVE_TYPE_IN_USE", "Paid or unpaid cannot change once leave of this type was requested");
        }
        int rows = jdbc.sql("""
                update payflow.leave_types set name = :name, paid = :paid, requires_approval = :req, allow_half_day = :half, color = :color,
                    version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("name", r.name().trim()).param("paid", r.paid()).param("req", r.requiresApproval() == null || r.requiresApproval())
                .param("half", r.allowHalfDay() == null || r.allowHalfDay())
                .param("color", r.color() == null || r.color().isBlank() ? before.color() : r.color())
                .param("c", companyId).param("id", id).param("v", Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The leave type changed; reload and try again");
        }
        LeaveType after = type(companyId, id, today);
        audit.record("LEAVE_TYPE_UPDATED", "LEAVE_TYPE", id,
                AuditService.change(Map.of("name", before.name(), "paid", before.paid(), "requiresApproval", before.requiresApproval()),
                        Map.of("name", after.name(), "paid", after.paid(), "requiresApproval", after.requiresApproval())), null);
        return after;
    }

    @Transactional
    public LeaveType setArchived(UUID companyId, UUID id, boolean archived, long version, LocalDate today) {
        if (archived) {
            boolean pending = jdbc.sql("select exists (select 1 from payflow.leave_requests where company_id = :c and leave_type_id = :t and status = 'PENDING')")
                    .param("c", companyId).param("t", id).query(Boolean.class).single();
            if (pending) {
                throw ApiException.conflict("LEAVE_TYPE_IN_USE", "Decide the pending requests of this type first");
            }
        }
        int rows = jdbc.sql("update payflow.leave_types set status = :s, version = version + 1 where company_id = :c and id = :id and version = :v")
                .param("s", archived ? "ARCHIVED" : "ACTIVE").param("c", companyId).param("id", id).param("v", version).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The leave type changed; reload and try again");
        }
        audit.record(archived ? "LEAVE_TYPE_ARCHIVED" : "LEAVE_TYPE_RESTORED", "LEAVE_TYPE", id);
        return type(companyId, id, today);
    }

    @Transactional(readOnly = true)
    public List<Policy> policies(UUID companyId, UUID typeId) {
        return jdbc.sql("select * from payflow.leave_policy_versions where company_id = :c and leave_type_id = :t order by version_no desc")
                .param("c", companyId).param("t", typeId).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public Optional<Policy> policyOn(UUID companyId, UUID typeId, LocalDate date) {
        return jdbc.sql("""
                select * from payflow.leave_policy_versions where company_id = :c and leave_type_id = :t and status = 'ACTIVE'
                  and effective_from <= :d and (effective_to is null or effective_to >= :d)
                """).param("c", companyId).param("t", typeId).param("d", date).query(this::map).optional();
    }

    @Transactional
    public Policy createDraft(UUID companyId, UUID actor, UUID typeId, PolicyRequest r, LocalDate today) {
        type(companyId, typeId, today);
        validate(r);
        int next = jdbc.sql("select coalesce(max(version_no), 0) + 1 from payflow.leave_policy_versions where company_id = :c and leave_type_id = :t")
                .param("c", companyId).param("t", typeId).query(Integer.class).single();
        UUID id = jdbc.sql("""
                insert into payflow.leave_policy_versions (company_id, leave_type_id, version_no, effective_from, entitlement_days, accrual,
                    carry_forward_max, allow_negative, min_service_days, max_consecutive_days, created_by)
                values (:c, :t, :n, :from, :ent, :accrual, :carry, :neg, :svc, :maxc, :u) returning id
                """).params(params(r)).param("c", companyId).param("t", typeId).param("n", next).param("u", actor).query(UUID.class).single();
        audit.record("LEAVE_POLICY_DRAFTED", "LEAVE_POLICY", id, null, Map.of("leaveTypeId", typeId.toString(), "versionNo", next));
        return policy(companyId, id);
    }

    @Transactional
    public Policy updateDraft(UUID companyId, UUID id, PolicyRequest r) {
        validate(r);
        int rows = jdbc.sql("""
                update payflow.leave_policy_versions set effective_from = :from, entitlement_days = :ent, accrual = :accrual,
                    carry_forward_max = :carry, allow_negative = :neg, min_service_days = :svc, max_consecutive_days = :maxc, version = version + 1
                where company_id = :c and id = :id and status = 'DRAFT' and version = :v
                """).params(params(r)).param("c", companyId).param("id", id).param("v", Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "Only the current draft can change; reload and try again");
        }
        audit.record("LEAVE_POLICY_UPDATED", "LEAVE_POLICY", id);
        return policy(companyId, id);
    }

    @Transactional
    public Policy activate(UUID companyId, UUID actor, UUID id, long version, LocalDate today) {
        Policy draft = jdbc.sql("select * from payflow.leave_policy_versions where company_id = :c and id = :id for update")
                .param("c", companyId).param("id", id).query(this::map).optional().orElseThrow(() -> ApiException.notFound("Leave policy"));
        if (!"DRAFT".equals(draft.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only drafts can be activated");
        }
        if (draft.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The draft changed; reload and try again");
        }
        Optional<Policy> latest = jdbc.sql("""
                select * from payflow.leave_policy_versions where company_id = :c and leave_type_id = :t and status = 'ACTIVE'
                order by effective_from desc limit 1
                """).param("c", companyId).param("t", draft.leaveTypeId()).query(this::map).optional();
        if (latest.isPresent()) {
            if (draft.effectiveFrom().isBefore(today.withDayOfMonth(1))) {
                throw ApiException.rule("POLICY_EFFECTIVE_DATE", "A policy cannot start before " + today.withDayOfMonth(1)
                        + "; earned balances are not recalculated, so use an adjustment for past months");
            }
            if (!draft.effectiveFrom().isAfter(latest.get().effectiveFrom())) {
                throw ApiException.rule("POLICY_EFFECTIVE_DATE", "The new policy must start after " + latest.get().effectiveFrom());
            }
            jdbc.sql("update payflow.leave_policy_versions set effective_to = :to, version = version + 1 where company_id = :c and id = :id")
                    .param("to", draft.effectiveFrom().minusDays(1)).param("c", companyId).param("id", latest.get().id()).update();
        }
        jdbc.sql("""
                update payflow.leave_policy_versions set status = 'ACTIVE', activated_by = :u, activated_at = now(), version = version + 1
                where company_id = :c and id = :id
                """).param("u", actor).param("c", companyId).param("id", id).update();
        audit.record("LEAVE_POLICY_ACTIVATED", "LEAVE_POLICY", id, null,
                Map.of("leaveTypeId", draft.leaveTypeId().toString(), "effectiveFrom", draft.effectiveFrom().toString()));
        return policy(companyId, id);
    }

    @Transactional
    public void discard(UUID companyId, UUID id, long version) {
        int rows = jdbc.sql("delete from payflow.leave_policy_versions where company_id = :c and id = :id and status = 'DRAFT' and version = :v")
                .param("c", companyId).param("id", id).param("v", version).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "Only the current draft can be discarded; reload and try again");
        }
        audit.record("LEAVE_POLICY_DISCARDED", "LEAVE_POLICY", id);
    }

    private Policy policy(UUID companyId, UUID id) {
        return jdbc.sql("select * from payflow.leave_policy_versions where company_id = :c and id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Leave policy"));
    }

    private boolean used(UUID companyId, UUID typeId) {
        return jdbc.sql("select exists (select 1 from payflow.leave_requests where company_id = :c and leave_type_id = :t)")
                .param("c", companyId).param("t", typeId).query(Boolean.class).single();
    }

    private static void validate(PolicyRequest r) {
        if ("NONE".equals(r.accrual()) != (r.entitlementDays() == null)) {
            throw ApiException.validation("entitlementDays", "is required unless accrual is NONE, and must be empty for NONE");
        }
    }

    private static Map<String, Object> params(PolicyRequest r) {
        java.util.HashMap<String, Object> map = new java.util.HashMap<>();
        map.put("from", r.effectiveFrom());
        map.put("ent", r.entitlementDays());
        map.put("accrual", r.accrual());
        map.put("carry", r.carryForwardMax() == null ? BigDecimal.ZERO : r.carryForwardMax());
        map.put("neg", r.allowNegative() != null && r.allowNegative());
        map.put("svc", r.minServiceDays() == null ? 0 : r.minServiceDays());
        map.put("maxc", r.maxConsecutiveDays());
        return map;
    }

    private Policy map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Policy(rs.getObject("id", UUID.class), rs.getObject("leave_type_id", UUID.class), rs.getInt("version_no"),
                rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class), rs.getBigDecimal("entitlement_days"),
                rs.getString("accrual"), rs.getBigDecimal("carry_forward_max"), rs.getBoolean("allow_negative"), rs.getInt("min_service_days"),
                (Integer) rs.getObject("max_consecutive_days"), rs.getString("status"), rs.getObject("activated_at", OffsetDateTime.class),
                rs.getLong("version"));
    }
}
