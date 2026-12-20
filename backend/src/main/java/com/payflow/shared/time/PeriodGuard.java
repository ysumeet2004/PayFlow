package com.payflow.shared.time;

import com.payflow.shared.error.ApiException;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class PeriodGuard {

    private final JdbcClient jdbc;

    public PeriodGuard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> lockedPeriod(UUID companyId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                select code from payflow.payroll_periods
                where company_id = :c and status in ('LOCKED', 'FINALIZED') and period_start <= :to and period_end >= :from
                order by period_start limit 1
                """).param("c", companyId).param("from", from).param("to", to).query(String.class).optional();
    }

    public void assertOpen(UUID companyId, LocalDate from, LocalDate to) {
        lockedPeriod(companyId, from, to).ifPresent(code -> {
            throw ApiException.conflict("PERIOD_LOCKED", "Payroll period " + code + " is locked; these dates can no longer change");
        });
    }

    public void assertOpen(UUID companyId, LocalDate date) {
        assertOpen(companyId, date, date);
    }
}
