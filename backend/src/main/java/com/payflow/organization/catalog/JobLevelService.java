package com.payflow.organization.catalog;

import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class JobLevelService {

    public record JobLevelRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,20}") String code,
            @NotBlank @Size(max = 80) String name,
            @NotNull @Min(1) @Max(100) Integer rank,
            Long version) {
    }

    public record JobLevelView(UUID id, String code, String name, int rank, String status, long designationCount, long version) {
    }

    private static final String SELECT = """
            select j.id, j.code, j.name, j.rank, j.status, j.version,
                   (select count(*) from payflow.designations d where d.company_id = j.company_id and d.job_level_id = j.id
                        and d.status = 'ACTIVE') as designation_count
            from payflow.job_levels j
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;

    public JobLevelService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<JobLevelView> list(UUID companyId, boolean includeArchived) {
        return jdbc.sql(SELECT + " where j.company_id = :c and (:all or j.status = 'ACTIVE') order by j.rank, j.code")
                .param("c", companyId).param("all", includeArchived).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public JobLevelView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where j.company_id = :c and j.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Job level"));
    }

    @Transactional
    public JobLevelView create(UUID companyId, JobLevelRequest r) {
        UUID id = jdbc.sql("insert into payflow.job_levels (company_id, code, name, rank) values (:c, :code, :name, :rank) returning id")
                .param("c", companyId).param("code", r.code().toUpperCase(Locale.ROOT)).param("name", r.name().trim())
                .param("rank", r.rank()).query(UUID.class).single();
        audit.record("JOB_LEVEL_CREATED", "JOB_LEVEL", id, null, Map.of("code", r.code().toUpperCase(Locale.ROOT)));
        return get(companyId, id);
    }

    @Transactional
    public JobLevelView update(UUID companyId, UUID id, JobLevelRequest r) {
        JobLevelView before = get(companyId, id);
        int rows = jdbc.sql("""
                update payflow.job_levels set code = :code, name = :name, rank = :rank, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("code", r.code().toUpperCase(Locale.ROOT)).param("name", r.name().trim()).param("rank", r.rank())
                .param("c", companyId).param("id", id).param("v", com.payflow.shared.api.Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The job level was changed by someone else; reload and try again");
        }
        JobLevelView after = get(companyId, id);
        audit.record("JOB_LEVEL_UPDATED", "JOB_LEVEL", id, AuditService.change(
                Map.of("code", before.code(), "name", before.name(), "rank", before.rank()),
                Map.of("code", after.code(), "name", after.name(), "rank", after.rank())), null);
        return after;
    }

    @Transactional
    public JobLevelView setArchived(UUID companyId, UUID id, boolean archived) {
        JobLevelView current = get(companyId, id);
        if (archived && current.designationCount() > 0) {
            throw ApiException.conflict("JOB_LEVEL_IN_USE", "Active designations still use this job level");
        }
        jdbc.sql("update payflow.job_levels set status = :s, version = version + 1 where company_id = :c and id = :id")
                .param("s", archived ? "ARCHIVED" : "ACTIVE").param("c", companyId).param("id", id).update();
        audit.record(archived ? "JOB_LEVEL_ARCHIVED" : "JOB_LEVEL_RESTORED", "JOB_LEVEL", id);
        return get(companyId, id);
    }

    private JobLevelView map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new JobLevelView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"), rs.getInt("rank"),
                rs.getString("status"), rs.getLong("designation_count"), rs.getLong("version"));
    }
}
