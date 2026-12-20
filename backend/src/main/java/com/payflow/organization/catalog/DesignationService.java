package com.payflow.organization.catalog;

import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DesignationService {

    public record DesignationRequest(
            @NotBlank @Size(min = 2, max = 80) String title,
            @Pattern(regexp = "^$|[A-Za-z0-9_-]{2,20}") String code,
            @Size(max = 500) String description,
            java.util.UUID jobLevelId,
            Long version) {
    }

    public record DesignationView(UUID id, String code, String title, String description, UUID jobLevelId, String jobLevelName,
            String status, long employeeCount, long version) {
    }

    private static final String SELECT = """
            select d.id, d.code, d.title, d.description, d.job_level_id, j.name as job_level_name, d.status, d.version,
                   (select count(*) from payflow.employees e where e.company_id = d.company_id and e.designation_id = d.id
                        and e.employment_status <> 'TERMINATED') as employee_count
            from payflow.designations d
            left join payflow.job_levels j on j.company_id = d.company_id and j.id = d.job_level_id
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;

    public DesignationService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<DesignationView> list(UUID companyId, boolean includeArchived, String q) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.sql(SELECT + """
                 where d.company_id = :c and (:all or d.status = 'ACTIVE')
                   and (cast(:q as text) is null or d.title ilike :q or d.code ilike :q)
                 order by lower(d.title)
                """).param("c", companyId).param("all", includeArchived).param("q", like).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public DesignationView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where d.company_id = :c and d.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Designation"));
    }

    @Transactional
    public DesignationView create(UUID companyId, DesignationRequest r) {
        checkJobLevel(companyId, r.jobLevelId());
        UUID id = jdbc.sql("""
                insert into payflow.designations (company_id, code, title, description, job_level_id)
                values (:c, :code, :title, :description, :level) returning id
                """).param("c", companyId).param("code", code(r.code())).param("title", r.title().trim())
                .param("description", blank(r.description())).param("level", r.jobLevelId()).query(UUID.class).single();
        audit.record("DESIGNATION_CREATED", "DESIGNATION", id, AuditService.change(null, snapshot(get(companyId, id))), null);
        return get(companyId, id);
    }

    @Transactional
    public DesignationView update(UUID companyId, UUID id, DesignationRequest r) {
        DesignationView before = get(companyId, id);
        checkJobLevel(companyId, r.jobLevelId());
        int rows = jdbc.sql("""
                update payflow.designations set code = :code, title = :title, description = :description, job_level_id = :level,
                    version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("code", code(r.code())).param("title", r.title().trim()).param("description", blank(r.description()))
                .param("level", r.jobLevelId()).param("c", companyId).param("id", id)
                .param("v", com.payflow.shared.api.Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The designation was changed by someone else; reload and try again");
        }
        DesignationView after = get(companyId, id);
        audit.record("DESIGNATION_UPDATED", "DESIGNATION", id, AuditService.change(snapshot(before), snapshot(after)), null);
        return after;
    }

    @Transactional
    public DesignationView setArchived(UUID companyId, UUID id, boolean archived) {
        DesignationView current = get(companyId, id);
        if (archived && current.employeeCount() > 0) {
            throw ApiException.conflict("DESIGNATION_IN_USE", "Active employees still hold this designation");
        }
        jdbc.sql("""
                update payflow.designations set status = :s, archived_at = case when :archived then now() else null end,
                    version = version + 1
                where company_id = :c and id = :id
                """).param("s", archived ? "ARCHIVED" : "ACTIVE").param("archived", archived).param("c", companyId).param("id", id).update();
        audit.record(archived ? "DESIGNATION_ARCHIVED" : "DESIGNATION_RESTORED", "DESIGNATION", id);
        return get(companyId, id);
    }

    private void checkJobLevel(UUID companyId, UUID jobLevelId) {
        if (jobLevelId == null) {
            return;
        }
        boolean ok = jdbc.sql("select exists (select 1 from payflow.job_levels where company_id = :c and id = :id and status = 'ACTIVE')")
                .param("c", companyId).param("id", jobLevelId).query(Boolean.class).single();
        if (!ok) {
            throw ApiException.validation("jobLevelId", "does not exist or is archived");
        }
    }

    private static String code(String code) {
        return code == null || code.isBlank() ? null : code.trim().toUpperCase(Locale.ROOT);
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Map<String, Object> snapshot(DesignationView d) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("title", d.title());
        map.put("code", d.code());
        map.put("jobLevelId", d.jobLevelId() == null ? null : d.jobLevelId().toString());
        map.put("description", d.description());
        return map;
    }

    private DesignationView map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new DesignationView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("title"),
                rs.getString("description"), rs.getObject("job_level_id", UUID.class), rs.getString("job_level_name"),
                rs.getString("status"), rs.getLong("employee_count"), rs.getLong("version"));
    }
}
