package com.payflow.notification;

import com.payflow.audit.AuditService;
import com.payflow.shared.api.Versions;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AnnouncementService {

    public record AnnouncementRequest(
            @NotBlank @Size(min = 3, max = 160) String title,
            @NotBlank @Size(max = 5000) String body,
            @Pattern(regexp = "COMPANY|DEPARTMENT") String audienceType,
            UUID departmentId,
            OffsetDateTime expiresAt,
            Long version) {
    }

    public record AnnouncementView(UUID id, String title, String body, String audienceType, UUID departmentId, String departmentName,
            String status, OffsetDateTime publishedAt, OffsetDateTime expiresAt, String authorName, Boolean read,
            OffsetDateTime createdAt, long version) {
    }

    private static final String SELECT = """
            select a.*, d.name as department_name, u.full_name as author_name
            from payflow.announcements a
            left join payflow.departments d on d.company_id = a.company_id and d.id = a.department_id
            left join payflow.users u on u.id = a.created_by
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;

    public AnnouncementService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<AnnouncementView> list(UUID companyId) {
        return jdbc.sql(SELECT + " where a.company_id = :c order by coalesce(a.published_at, a.created_at) desc limit 200")
                .param("c", companyId).query((rs, n) -> map(rs, null)).list();
    }

    @Transactional
    public AnnouncementView create(UUID companyId, UUID actor, AnnouncementRequest r) {
        validate(companyId, r);
        UUID id = jdbc.sql("""
                insert into payflow.announcements (company_id, title, body, audience_type, department_id, expires_at, created_by)
                values (:c, :t, :b, :a, :d, :x, :u) returning id
                """).param("c", companyId).param("t", r.title().trim()).param("b", r.body().trim()).param("a", audience(r))
                .param("d", r.departmentId()).param("x", r.expiresAt()).param("u", actor).query(UUID.class).single();
        audit.record("ANNOUNCEMENT_CREATED", "ANNOUNCEMENT", id);
        return get(companyId, id);
    }

    @Transactional
    public AnnouncementView update(UUID companyId, UUID id, AnnouncementRequest r) {
        validate(companyId, r);
        int rows = jdbc.sql("""
                update payflow.announcements set title = :t, body = :b, audience_type = :a, department_id = :d, expires_at = :x, version = version + 1
                where company_id = :c and id = :id and status = 'DRAFT' and version = :v
                """).param("t", r.title().trim()).param("b", r.body().trim()).param("a", audience(r)).param("d", r.departmentId())
                .param("x", r.expiresAt()).param("c", companyId).param("id", id).param("v", Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "Only the current draft can change; reload and try again");
        }
        audit.record("ANNOUNCEMENT_UPDATED", "ANNOUNCEMENT", id);
        return get(companyId, id);
    }

    @Transactional
    public AnnouncementView transition(UUID companyId, UUID id, String action, long version) {
        AnnouncementView current = get(companyId, id);
        String target = "publish".equals(action) ? "PUBLISHED" : "ARCHIVED";
        boolean allowed = "PUBLISHED".equals(target) ? "DRAFT".equals(current.status()) : !"ARCHIVED".equals(current.status());
        if (!allowed) {
            throw ApiException.conflict("INVALID_TRANSITION", "A " + current.status().toLowerCase() + " announcement cannot be " + action + "d");
        }
        if ("PUBLISHED".equals(target) && current.expiresAt() != null && !current.expiresAt().isAfter(OffsetDateTime.now())) {
            throw ApiException.validation("expiresAt", "must be in the future to publish");
        }
        int rows = jdbc.sql("""
                update payflow.announcements set status = :s, published_at = coalesce(published_at, case when :s = 'PUBLISHED' then now() end),
                    version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("s", target).param("c", companyId).param("id", id).param("v", version).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The announcement changed; reload and try again");
        }
        audit.record("ANNOUNCEMENT_" + target, "ANNOUNCEMENT", id, null, Map.of("title", current.title()));
        return get(companyId, id);
    }

    @Transactional
    public void delete(UUID companyId, UUID id, long version) {
        int rows = jdbc.sql("delete from payflow.announcements where company_id = :c and id = :id and status = 'DRAFT' and version = :v")
                .param("c", companyId).param("id", id).param("v", version).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "Only the current draft can be deleted; reload and try again");
        }
        audit.record("ANNOUNCEMENT_DELETED", "ANNOUNCEMENT", id);
    }

    @Transactional(readOnly = true)
    public List<AnnouncementView> feed(UUID companyId, UUID userId, UUID employeeId) {
        return jdbc.sql(SELECT.replace("from payflow.announcements a", """
                , exists (select 1 from payflow.announcement_reads r where r.announcement_id = a.id and r.user_id = :u) as is_read
                from payflow.announcements a""") + """
                 where a.company_id = :c and a.status = 'PUBLISHED' and (a.expires_at is null or a.expires_at > now())
                   and (a.audience_type = 'COMPANY' or a.department_id = (select department_id from payflow.employees
                        where company_id = :c and id = cast(:e as uuid)))
                 order by a.published_at desc limit 50
                """).param("c", companyId).param("u", userId).param("e", employeeId).query((rs, n) -> map(rs, rs.getBoolean("is_read"))).list();
    }

    @Transactional
    public void markRead(UUID companyId, UUID userId, UUID employeeId, UUID id) {
        boolean visible = feed(companyId, userId, employeeId).stream().anyMatch(a -> a.id().equals(id));
        if (!visible) {
            throw ApiException.notFound("Announcement");
        }
        jdbc.sql("""
                insert into payflow.announcement_reads (announcement_id, user_id, company_id) values (:a, :u, :c) on conflict do nothing
                """).param("a", id).param("u", userId).param("c", companyId).update();
    }

    private AnnouncementView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where a.company_id = :c and a.id = :id").param("c", companyId).param("id", id).query((rs, n) -> map(rs, null))
                .optional().orElseThrow(() -> ApiException.notFound("Announcement"));
    }

    private void validate(UUID companyId, AnnouncementRequest r) {
        boolean department = "DEPARTMENT".equals(audience(r));
        if (department != (r.departmentId() != null)) {
            throw ApiException.validation("departmentId", department ? "is required for a department audience" : "is only for a department audience");
        }
        if (department) {
            jdbc.sql("select 1 from payflow.departments where company_id = :c and id = :d").param("c", companyId).param("d", r.departmentId())
                    .query(Integer.class).optional().orElseThrow(() -> ApiException.validation("departmentId", "does not exist"));
        }
    }

    private static String audience(AnnouncementRequest r) {
        return r.audienceType() == null ? "COMPANY" : r.audienceType();
    }

    private AnnouncementView map(java.sql.ResultSet rs, Boolean read) throws java.sql.SQLException {
        return new AnnouncementView(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("body"), rs.getString("audience_type"),
                rs.getObject("department_id", UUID.class), rs.getString("department_name"), rs.getString("status"),
                rs.getObject("published_at", OffsetDateTime.class), rs.getObject("expires_at", OffsetDateTime.class), rs.getString("author_name"),
                read, rs.getObject("created_at", OffsetDateTime.class), rs.getLong("version"));
    }
}
