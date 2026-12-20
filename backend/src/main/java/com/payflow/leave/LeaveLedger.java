package com.payflow.leave;

import com.payflow.audit.AuditService;
import com.payflow.leave.LeavePolicyService.Policy;
import com.payflow.shared.error.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class LeaveLedger {

    public record Balance(UUID leaveTypeId, String code, String name, boolean paid, String color, int year, BigDecimal opening,
            BigDecimal accrued, BigDecimal carriedForward, BigDecimal adjusted, BigDecimal consumed, BigDecimal reserved,
            BigDecimal available, BigDecimal entitlement, String accrual, boolean unlimited) {
    }

    public record Entry(UUID id, UUID leaveTypeId, int year, String entryType, BigDecimal days, Integer accrualMonth, UUID leaveRequestId,
            String reason, java.time.OffsetDateTime createdAt) {
    }

    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);
    private static final BigDecimal TWO = BigDecimal.valueOf(2);

    private final JdbcClient jdbc;
    private final LeavePolicyService policies;
    private final AuditService audit;

    public LeaveLedger(JdbcClient jdbc, LeavePolicyService policies, AuditService audit) {
        this.jdbc = jdbc;
        this.policies = policies;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Balance> balances(UUID companyId, UUID employeeId, LocalDate hireDate, int year, LocalDate today) {
        List<Balance> result = new ArrayList<>();
        for (LeavePolicyService.LeaveType type : policies.types(companyId, today, false)) {
            result.add(balance(companyId, employeeId, hireDate, type.id(), year, today));
        }
        return result;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Balance balance(UUID companyId, UUID employeeId, LocalDate hireDate, UUID typeId, int year, LocalDate today) {
        ensure(companyId, employeeId, hireDate, typeId, year, today, 0);
        record Head(String code, String name, boolean paid, String color) {
        }
        Head head = jdbc.sql("select code, name, paid, color from payflow.leave_types where company_id = :c and id = :t")
                .param("c", companyId).param("t", typeId)
                .query((rs, n) -> new Head(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getString(4))).optional()
                .orElseThrow(() -> ApiException.notFound("Leave type"));
        Map<String, BigDecimal> sums = new java.util.HashMap<>();
        jdbc.sql("""
                select entry_type, sum(days) from payflow.leave_ledger_entries
                where company_id = :c and employee_id = :e and leave_type_id = :t and leave_year = :y group by entry_type
                """).param("c", companyId).param("e", employeeId).param("t", typeId).param("y", year)
                .query((rs, n) -> sums.put(rs.getString(1), rs.getBigDecimal(2))).list();
        BigDecimal reserved = get(sums, "RESERVE").add(get(sums, "RELEASE"));
        BigDecimal consumed = get(sums, "CONSUME").add(get(sums, "REVERSAL")).add(get(sums, "EXPIRE"));
        BigDecimal available = sums.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        Optional<Policy> policy = policies.policyOn(companyId, typeId, policyDate(year, hireDate, today));
        return new Balance(typeId, head.code(), head.name(), head.paid(), head.color(), year, get(sums, "OPENING"), get(sums, "ACCRUAL"),
                get(sums, "CARRY_FORWARD"), get(sums, "ADJUSTMENT"), consumed.negate(), reserved.negate(), available,
                policy.map(Policy::entitlementDays).orElse(null), policy.map(Policy::accrual).orElse("NONE"),
                policy.map(p -> "NONE".equals(p.accrual()) && p.allowNegative()).orElse(false));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void post(UUID companyId, UUID employeeId, UUID typeId, int year, String entryType, BigDecimal days, UUID requestId,
            String reason, UUID actor) {
        jdbc.sql("""
                insert into payflow.leave_ledger_entries (company_id, employee_id, leave_type_id, leave_year, entry_type, days,
                    leave_request_id, reason, created_by)
                values (:c, :e, :t, :y, :type, :days, :r, :reason, :u)
                """).param("c", companyId).param("e", employeeId).param("t", typeId).param("y", year).param("type", entryType)
                .param("days", days).param("r", requestId).param("reason", reason).param("u", actor).update();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Balance adjust(UUID companyId, UUID actor, UUID employeeId, LocalDate hireDate, UUID typeId, int year, BigDecimal days,
            String reason, LocalDate today) {
        if (days.signum() == 0) {
            throw ApiException.validation("days", "must not be zero");
        }
        ensure(companyId, employeeId, hireDate, typeId, year, today, 0);
        post(companyId, employeeId, typeId, year, "ADJUSTMENT", days.setScale(2, RoundingMode.HALF_UP), null, reason.trim(), actor);
        audit.record("LEAVE_BALANCE_ADJUSTED", "EMPLOYEE", employeeId, null,
                Map.of("leaveTypeId", typeId.toString(), "year", year, "days", days.toPlainString(), "reason", reason.trim()));
        return balance(companyId, employeeId, hireDate, typeId, year, today);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Entry> entries(UUID companyId, UUID employeeId, int year) {
        return jdbc.sql("""
                select id, leave_type_id, leave_year, entry_type, days, accrual_month, leave_request_id, reason, created_at
                from payflow.leave_ledger_entries where company_id = :c and employee_id = :e and leave_year = :y order by created_at, id
                """).param("c", companyId).param("e", employeeId).param("y", year)
                .query((rs, n) -> new Entry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3), rs.getString(4),
                        rs.getBigDecimal(5), (Integer) rs.getObject(6), rs.getObject(7, UUID.class), rs.getString(8),
                        rs.getObject(9, java.time.OffsetDateTime.class)))
                .list();
    }

    private void ensure(UUID companyId, UUID employeeId, LocalDate hireDate, UUID typeId, int year, LocalDate today, int depth) {
        if (hireDate == null || hireDate.getYear() > year || year > today.getYear()) {
            return;
        }
        LocalDate yearStart = LocalDate.of(year, 1, 1);
        if (depth < 3 && hireDate.getYear() < year) {
            ensure(companyId, employeeId, hireDate, typeId, year - 1, today, depth + 1);
            Optional<Policy> startPolicy = policies.policyOn(companyId, typeId, yearStart);
            BigDecimal carryMax = startPolicy.map(Policy::carryForwardMax).orElse(BigDecimal.ZERO);
            if (carryMax.signum() > 0) {
                BigDecimal previous = jdbc.sql("""
                        select coalesce(sum(days), 0) from payflow.leave_ledger_entries
                        where company_id = :c and employee_id = :e and leave_type_id = :t and leave_year = :y
                          and entry_type not in ('RESERVE', 'RELEASE')
                        """).param("c", companyId).param("e", employeeId).param("t", typeId).param("y", year - 1).query(BigDecimal.class).single();
                BigDecimal carry = previous.min(carryMax);
                if (carry.signum() > 0) {
                    jdbc.sql("""
                            insert into payflow.leave_ledger_entries (company_id, employee_id, leave_type_id, leave_year, entry_type, days, reason)
                            values (:c, :e, :t, :y, 'CARRY_FORWARD', :d, 'Carried forward from ' || :prev)
                            on conflict (company_id, employee_id, leave_type_id, leave_year) where entry_type = 'CARRY_FORWARD' do nothing
                            """).param("c", companyId).param("e", employeeId).param("t", typeId).param("y", year).param("d", carry)
                            .param("prev", String.valueOf(year - 1)).update();
                }
            }
        }
        int firstMonth = hireDate.getYear() == year ? hireDate.getMonthValue() : 1;
        int lastMonth = year < today.getYear() ? 12 : today.getMonthValue();
        for (int month = firstMonth; month <= lastMonth; month++) {
            LocalDate monthStart = YearMonth.of(year, month).atDay(1);
            LocalDate effective = hireDate.isAfter(monthStart) ? hireDate : monthStart;
            Optional<Policy> policy = policies.policyOn(companyId, typeId, effective);
            if (policy.isEmpty() || policy.get().entitlementDays() == null) {
                continue;
            }
            BigDecimal entitlement = policy.get().entitlementDays();
            BigDecimal amount;
            int slot;
            if ("MONTHLY".equals(policy.get().accrual())) {
                BigDecimal monthly = entitlement.divide(TWELVE, 2, RoundingMode.HALF_UP);
                boolean wholeYear = firstMonth == 1 && policy.get().effectiveFrom().isBefore(LocalDate.of(year, 1, 2));
                amount = month == 12 && wholeYear ? entitlement.subtract(monthly.multiply(BigDecimal.valueOf(11))) : monthly;
                slot = month;
            } else if ("ANNUAL_UPFRONT".equals(policy.get().accrual()) && month == firstMonth) {
                BigDecimal months = BigDecimal.valueOf(13L - firstMonth);
                amount = entitlement.multiply(months).divide(TWELVE, 4, RoundingMode.HALF_UP).multiply(TWO)
                        .setScale(0, RoundingMode.HALF_UP).divide(TWO, 2, RoundingMode.HALF_UP);
                slot = 0;
            } else {
                continue;
            }
            if (amount.signum() > 0) {
                jdbc.sql("""
                        insert into payflow.leave_ledger_entries (company_id, employee_id, leave_type_id, leave_year, entry_type, days,
                            accrual_month, reason)
                        values (:c, :e, :t, :y, 'ACCRUAL', :d, :m, :reason)
                        on conflict (company_id, employee_id, leave_type_id, leave_year, accrual_month) where entry_type = 'ACCRUAL' do nothing
                        """).param("c", companyId).param("e", employeeId).param("t", typeId).param("y", year).param("d", amount)
                        .param("m", slot).param("reason", slot == 0 ? "Annual entitlement" : "Monthly accrual").update();
            }
        }
    }

    private static LocalDate policyDate(int year, LocalDate hireDate, LocalDate today) {
        LocalDate candidate = year == today.getYear() ? today : year < today.getYear() ? LocalDate.of(year, 12, 31) : LocalDate.of(year, 1, 1);
        return hireDate != null && hireDate.isAfter(candidate) ? hireDate : candidate;
    }

    private static BigDecimal get(Map<String, BigDecimal> sums, String key) {
        return sums.getOrDefault(key, BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }
}
