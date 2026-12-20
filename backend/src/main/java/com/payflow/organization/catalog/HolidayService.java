package com.payflow.organization.catalog;

import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HolidayService {

    public record HolidayRequest(@NotNull LocalDate date, @NotBlank @Size(min = 2, max = 80) String name, UUID locationId) {
    }

    public record HolidayView(UUID id, LocalDate date, String name, UUID locationId, String locationName) {
    }

    private static final String SELECT = """
            select h.id, h.holiday_date, h.name, h.location_id, l.name as location_name
            from payflow.holidays h
            left join payflow.locations l on l.company_id = h.company_id and l.id = h.location_id
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;

    public HolidayService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<HolidayView> list(UUID companyId, int year, UUID locationId) {
        return jdbc.sql(SELECT + """
                 where h.company_id = :c and h.holiday_date between :from and :to
                   and (cast(:loc as uuid) is null or h.location_id is null or h.location_id = :loc)
                 order by h.holiday_date, h.name
                """).param("c", companyId).param("from", LocalDate.of(year, 1, 1)).param("to", LocalDate.of(year, 12, 31))
                .param("loc", locationId).query(this::map).list();
    }

    @Transactional
    public HolidayView create(UUID companyId, HolidayRequest r) {
        assertPeriodOpen(companyId, r.date());
        if (r.locationId() != null) {
            boolean ok = jdbc.sql("select exists (select 1 from payflow.locations where company_id = :c and id = :id and status = 'ACTIVE')")
                    .param("c", companyId).param("id", r.locationId()).query(Boolean.class).single();
            if (!ok) {
                throw ApiException.validation("locationId", "does not exist or is archived");
            }
        }
        UUID id = jdbc.sql("insert into payflow.holidays (company_id, holiday_date, name, location_id) values (:c, :d, :n, :l) returning id")
                .param("c", companyId).param("d", r.date()).param("n", r.name().trim()).param("l", r.locationId())
                .query(UUID.class).single();
        audit.record("HOLIDAY_CREATED", "HOLIDAY", id, null, Map.of("date", r.date().toString(), "name", r.name().trim()));
        return jdbc.sql(SELECT + " where h.company_id = :c and h.id = :id").param("c", companyId).param("id", id).query(this::map).single();
    }

    @Transactional
    public void delete(UUID companyId, UUID id) {
        HolidayView holiday = jdbc.sql(SELECT + " where h.company_id = :c and h.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Holiday"));
        assertPeriodOpen(companyId, holiday.date());
        jdbc.sql("delete from payflow.holidays where company_id = :c and id = :id").param("c", companyId).param("id", id).update();
        audit.record("HOLIDAY_DELETED", "HOLIDAY", id, null, Map.of("date", holiday.date().toString(), "name", holiday.name()));
    }

    private void assertPeriodOpen(UUID companyId, LocalDate date) {
        boolean closed = jdbc.sql("""
                select exists (select 1 from payflow.payroll_periods
                where company_id = :c and :d between period_start and period_end and status <> 'OPEN')
                """).param("c", companyId).param("d", date).query(Boolean.class).single();
        if (closed) {
            throw ApiException.conflict("PERIOD_LOCKED", "Holidays cannot change inside a locked or finalized payroll period");
        }
    }

    private HolidayView map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new HolidayView(rs.getObject("id", UUID.class), rs.getObject("holiday_date", LocalDate.class), rs.getString("name"),
                rs.getObject("location_id", UUID.class), rs.getString("location_name"));
    }
}
