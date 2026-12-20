package com.payflow.tenancy;

import com.payflow.tenancy.dto.CompanyDetailsRequest;
import com.payflow.tenancy.dto.CompanyResponse;
import java.sql.Array;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class CompanyRepository {

    private final JdbcClient jdbc;

    public CompanyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<CompanyResponse> find(UUID companyId) {
        return jdbc.sql("select * from payflow.companies where id = :id")
                .param("id", companyId)
                .query((rs, row) -> new CompanyResponse(
                        rs.getObject("id", UUID.class),
                        rs.getString("display_name"),
                        rs.getString("legal_name"),
                        rs.getString("industry"),
                        rs.getString("size_band"),
                        rs.getString("country_code"),
                        rs.getString("currency"),
                        rs.getString("timezone"),
                        rs.getInt("financial_year_start_month"),
                        rs.getString("address_line1"),
                        rs.getString("address_line2"),
                        rs.getString("city"),
                        rs.getString("state"),
                        rs.getString("postal_code"),
                        rs.getString("registration_number"),
                        rs.getString("status"),
                        rs.getString("onboarding_status"),
                        rs.getString("onboarding_step"),
                        toList(rs.getArray("onboarding_completed_steps")),
                        rs.getObject("onboarding_completed_at", OffsetDateTime.class),
                        rs.getLong("version")))
                .optional();
    }

    public boolean updateDetails(UUID companyId, CompanyDetailsRequest r, long expectedVersion) {
        return jdbc.sql("""
                update payflow.companies set display_name = :displayName, legal_name = :legalName, industry = :industry,
                    size_band = :sizeBand, country_code = :country, currency = :currency, timezone = :timezone,
                    financial_year_start_month = :fy, address_line1 = :a1, address_line2 = :a2, city = :city, state = :state,
                    postal_code = :postal, registration_number = :reg, version = version + 1
                where id = :id and version = :version
                """)
                .param("displayName", r.displayName().trim())
                .param("legalName", r.legalName().trim())
                .param("industry", blankToNull(r.industry()))
                .param("sizeBand", blankToNull(r.sizeBand()))
                .param("country", r.countryCode())
                .param("currency", r.currency())
                .param("timezone", r.timezone())
                .param("fy", r.financialYearStartMonth())
                .param("a1", blankToNull(r.addressLine1()))
                .param("a2", blankToNull(r.addressLine2()))
                .param("city", blankToNull(r.city()))
                .param("state", blankToNull(r.state()))
                .param("postal", blankToNull(r.postalCode()))
                .param("reg", blankToNull(r.registrationNumber()))
                .param("id", companyId)
                .param("version", expectedVersion)
                .update() == 1;
    }

    public void updateOnboarding(UUID companyId, String status, String step, List<String> completed, boolean markCompleted) {
        jdbc.sql("""
                update payflow.companies set onboarding_status = :status, onboarding_step = :step,
                    onboarding_completed_steps = cast(:completed as text[]),
                    onboarding_completed_at = case when :done then coalesce(onboarding_completed_at, now()) else null end,
                    version = version + 1
                where id = :id
                """)
                .param("status", status)
                .param("step", step)
                .param("completed", "{" + String.join(",", completed) + "}")
                .param("done", markCompleted)
                .param("id", companyId)
                .update();
    }

    public boolean hasPayrollRuns(UUID companyId) {
        return jdbc.sql("select exists (select 1 from payflow.payroll_runs where company_id = :id)")
                .param("id", companyId).query(Boolean.class).single();
    }

    public OnboardingCounts counts(UUID companyId) {
        return jdbc.sql("""
                select (select count(*) from payflow.departments where company_id = :id and status = 'ACTIVE') as departments,
                       (select count(*) from payflow.employees where company_id = :id and employment_status <> 'TERMINATED') as employees,
                       (select count(*) from payflow.invitations where company_id = :id and status = 'PENDING') as invitations,
                       (select count(*) from payflow.memberships where company_id = :id and status = 'ACTIVE') as members
                """)
                .param("id", companyId)
                .query((rs, row) -> new OnboardingCounts(rs.getLong("departments"), rs.getLong("employees"),
                        rs.getLong("invitations"), rs.getLong("members")))
                .single();
    }

    public boolean hasActivePayrollSettings(UUID companyId) {
        return jdbc.sql("select exists (select 1 from payflow.payroll_settings_versions where company_id = :id and status = 'ACTIVE')")
                .param("id", companyId).query(Boolean.class).single();
    }

    public record OnboardingCounts(long departments, long employees, long invitations, long members) {
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static List<String> toList(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
