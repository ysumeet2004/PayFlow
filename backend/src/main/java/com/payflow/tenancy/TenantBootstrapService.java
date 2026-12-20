package com.payflow.tenancy;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TenantBootstrapService {

    private static final int MONDAY_TO_FRIDAY = 31;

    private final JdbcClient jdbc;

    public TenantBootstrapService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isBootstrapped(UUID companyId) {
        return jdbc.sql("select exists (select 1 from payflow.company_sequences where company_id = :c and seq_name = 'EMPLOYEE')")
                .param("c", companyId).query(Boolean.class).single();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void seedDefaults(UUID companyId, UUID actorUserId, String timezone, int financialYearStartMonth) {
        if (isBootstrapped(companyId)) {
            return;
        }
        LocalDate today = LocalDate.now(ZoneId.of(timezone));
        LocalDate fyStart = LocalDate.of(today.getMonthValue() >= financialYearStartMonth ? today.getYear() : today.getYear() - 1, financialYearStartMonth, 1);
        jdbc.sql("insert into payflow.company_sequences (company_id, seq_name, next_value) values (:c, 'EMPLOYEE', 1)")
                .param("c", companyId).update();
        jdbc.sql("""
                insert into payflow.work_schedules (company_id, name, timezone, working_days, expected_minutes, is_default)
                values (:c, 'Standard (Mon-Fri)', :tz, :days, 480, true)
                """).param("c", companyId).param("tz", timezone).param("days", MONDAY_TO_FRIDAY).update();
        jdbc.sql("""
                insert into payflow.payroll_settings_versions (company_id, version_no, status, effective_from, created_by)
                values (:c, 1, 'DRAFT', :from, :u)
                """).param("c", companyId).param("from", today.withDayOfMonth(1)).param("u", actorUserId).update();
        seedLeave(companyId, actorUserId, LocalDate.of(today.getYear(), 1, 1));
        seedCompensation(companyId, actorUserId, fyStart);
    }

    private void seedLeave(UUID companyId, UUID actor, LocalDate effectiveFrom) {
        record LeaveSeed(String code, String name, boolean paid, String color, String accrual, String entitlement,
                String carry, boolean allowNegative) {
        }
        LeaveSeed[] seeds = {
            new LeaveSeed("CL", "Casual Leave", true, "#0ea5e9", "MONTHLY", "12", "0", false),
            new LeaveSeed("SL", "Sick Leave", true, "#f97316", "ANNUAL_UPFRONT", "12", "0", false),
            new LeaveSeed("EL", "Earned Leave", true, "#22c55e", "MONTHLY", "15", "30", false),
            new LeaveSeed("LOP", "Loss of Pay", false, "#ef4444", "NONE", null, "0", true)
        };
        for (LeaveSeed seed : seeds) {
            UUID typeId = jdbc.sql("""
                    insert into payflow.leave_types (company_id, code, name, paid, color)
                    values (:c, :code, :name, :paid, :color) returning id
                    """).param("c", companyId).param("code", seed.code()).param("name", seed.name())
                    .param("paid", seed.paid()).param("color", seed.color()).query(UUID.class).single();
            jdbc.sql("""
                    insert into payflow.leave_policy_versions (company_id, leave_type_id, version_no, effective_from,
                        entitlement_days, accrual, carry_forward_max, allow_negative, status, activated_by, activated_at, created_by)
                    values (:c, :t, 1, :from, cast(:ent as numeric), :accrual, cast(:carry as numeric), :neg, 'ACTIVE', :u, now(), :u)
                    """).param("c", companyId).param("t", typeId).param("from", effectiveFrom)
                    .param("ent", seed.entitlement()).param("accrual", seed.accrual()).param("carry", seed.carry())
                    .param("neg", seed.allowNegative()).param("u", actor).update();
        }
    }

    private void seedCompensation(UUID companyId, UUID actor, LocalDate effectiveFrom) {
        UUID basic = component(companyId, "BASIC", "Basic Salary", "EARNING", "PERCENT_OF_CTC", true, 10);
        UUID hra = component(companyId, "HRA", "House Rent Allowance", "EARNING", "PERCENT_OF_COMPONENT", true, 20);
        UUID conveyance = component(companyId, "CONVEYANCE", "Conveyance Allowance", "EARNING", "FIXED", true, 30);
        UUID special = component(companyId, "SPECIAL", "Special Allowance", "EARNING", "BALANCING", true, 40);
        UUID welfare = component(companyId, "WELFARE_FUND", "Employee Welfare Fund", "DEDUCTION", "FIXED", false, 60);
        UUID insurance = component(companyId, "GROUP_INSURANCE", "Group Health Insurance", "EMPLOYER_CONTRIBUTION", "FIXED", false, 80);
        UUID structure = jdbc.sql("""
                insert into payflow.salary_structures (company_id, code, name, description, is_default)
                values (:c, 'STANDARD', 'Standard Structure', 'Default structure created at signup; adjust to company policy', true)
                returning id
                """).param("c", companyId).query(UUID.class).single();
        UUID version = jdbc.sql("""
                insert into payflow.salary_structure_versions (company_id, structure_id, version_no, effective_from, status, created_by)
                values (:c, :s, 1, :from, 'DRAFT', :u) returning id
                """).param("c", companyId).param("s", structure).param("from", effectiveFrom).param("u", actor)
                .query(UUID.class).single();
        item(companyId, version, basic, "PERCENT_OF_CTC", "40", null, 10);
        item(companyId, version, hra, "PERCENT_OF_COMPONENT", "50", basic, 20);
        item(companyId, version, conveyance, "FIXED", "1600", null, 30);
        item(companyId, version, special, "BALANCING", null, null, 40);
        item(companyId, version, welfare, "FIXED", "200", null, 60);
        item(companyId, version, insurance, "FIXED", "500", null, 80);
        jdbc.sql("""
                update payflow.salary_structure_versions set status = 'ACTIVE', activated_by = :u, activated_at = now()
                where id = :v
                """).param("u", actor).param("v", version).update();
    }

    private UUID component(UUID companyId, String code, String name, String kind, String calc, boolean prorated, int order) {
        return jdbc.sql("""
                insert into payflow.salary_components (company_id, code, name, kind, calculation_type, prorated, display_order)
                values (:c, :code, :name, :kind, :calc, :prorated, :order) returning id
                """).param("c", companyId).param("code", code).param("name", name).param("kind", kind)
                .param("calc", calc).param("prorated", prorated).param("order", order).query(UUID.class).single();
    }

    private void item(UUID companyId, UUID version, UUID component, String calc, String value, UUID base, int order) {
        jdbc.sql("""
                insert into payflow.salary_structure_items (company_id, structure_version_id, component_id, calculation_type,
                    value, base_component_id, sort_order)
                values (:c, :v, :comp, :calc, cast(:value as numeric), :base, :order)
                """).param("c", companyId).param("v", version).param("comp", component).param("calc", calc)
                .param("value", value).param("base", base).param("order", order).update();
    }
}
