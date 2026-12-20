package com.payflow.organization.catalog;

import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LocationService {

    public record LocationRequest(
            @NotBlank @Size(min = 2, max = 80) String name,
            @Size(max = 200) String addressLine1,
            @Size(max = 200) String addressLine2,
            @Size(max = 100) String city,
            @Size(max = 100) String state,
            @Size(max = 20) String postalCode,
            @Pattern(regexp = "^$|[A-Z]{2}") String countryCode,
            @NotBlank @Size(max = 64) String timezone,
            Long version) {
    }

    public record LocationView(UUID id, String name, String addressLine1, String addressLine2, String city, String state,
            String postalCode, String countryCode, String timezone, String status, long employeeCount, long version) {
    }

    private static final String SELECT = """
            select l.*, (select count(*) from payflow.employees e where e.company_id = l.company_id and e.location_id = l.id
                        and e.employment_status <> 'TERMINATED') as employee_count
            from payflow.locations l
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;

    public LocationService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<LocationView> list(UUID companyId, boolean includeArchived) {
        return jdbc.sql(SELECT + " where l.company_id = :c and (:all or l.status = 'ACTIVE') order by lower(l.name)")
                .param("c", companyId).param("all", includeArchived).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public LocationView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where l.company_id = :c and l.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Location"));
    }

    @Transactional
    public LocationView create(UUID companyId, LocationRequest r) {
        validate(r);
        UUID id = jdbc.sql("""
                insert into payflow.locations (company_id, name, address_line1, address_line2, city, state, postal_code,
                    country_code, timezone)
                values (:c, :name, :a1, :a2, :city, :state, :postal, :country, :tz) returning id
                """).params(params(r)).param("c", companyId).query(UUID.class).single();
        audit.record("LOCATION_CREATED", "LOCATION", id, AuditService.change(null, snapshot(get(companyId, id))), null);
        return get(companyId, id);
    }

    @Transactional
    public LocationView update(UUID companyId, UUID id, LocationRequest r) {
        validate(r);
        LocationView before = get(companyId, id);
        int rows = jdbc.sql("""
                update payflow.locations set name = :name, address_line1 = :a1, address_line2 = :a2, city = :city, state = :state,
                    postal_code = :postal, country_code = :country, timezone = :tz, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).params(params(r)).param("c", companyId).param("id", id)
                .param("v", com.payflow.shared.api.Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The location was changed by someone else; reload and try again");
        }
        LocationView after = get(companyId, id);
        audit.record("LOCATION_UPDATED", "LOCATION", id, AuditService.change(snapshot(before), snapshot(after)), null);
        return after;
    }

    @Transactional
    public LocationView setArchived(UUID companyId, UUID id, boolean archived) {
        LocationView current = get(companyId, id);
        if (archived && current.employeeCount() > 0) {
            throw ApiException.conflict("LOCATION_IN_USE", "Active employees are still assigned to this location");
        }
        jdbc.sql("update payflow.locations set status = :s, version = version + 1 where company_id = :c and id = :id")
                .param("s", archived ? "ARCHIVED" : "ACTIVE").param("c", companyId).param("id", id).update();
        audit.record(archived ? "LOCATION_ARCHIVED" : "LOCATION_RESTORED", "LOCATION", id);
        return get(companyId, id);
    }

    private static void validate(LocationRequest r) {
        try {
            ZoneId.of(r.timezone());
        } catch (DateTimeException ex) {
            throw ApiException.validation("timezone", "is not a valid IANA time zone");
        }
        if (r.countryCode() != null && !r.countryCode().isBlank()
                && !java.util.Set.of(java.util.Locale.getISOCountries()).contains(r.countryCode())) {
            throw ApiException.validation("countryCode", "is not an ISO 3166 country code");
        }
    }

    private static Map<String, Object> params(LocationRequest r) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", r.name().trim());
        p.put("a1", blank(r.addressLine1()));
        p.put("a2", blank(r.addressLine2()));
        p.put("city", blank(r.city()));
        p.put("state", blank(r.state()));
        p.put("postal", blank(r.postalCode()));
        p.put("country", blank(r.countryCode()));
        p.put("tz", r.timezone());
        return p;
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Map<String, Object> snapshot(LocationView l) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", l.name());
        map.put("city", l.city());
        map.put("state", l.state());
        map.put("countryCode", l.countryCode());
        map.put("timezone", l.timezone());
        return map;
    }

    private LocationView map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new LocationView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("address_line1"),
                rs.getString("address_line2"), rs.getString("city"), rs.getString("state"), rs.getString("postal_code"),
                rs.getString("country_code"), rs.getString("timezone"), rs.getString("status"), rs.getLong("employee_count"),
                rs.getLong("version"));
    }
}
