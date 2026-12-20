package com.payflow.organization.department;

import com.payflow.shared.api.PageQuery;
import com.payflow.shared.api.PageResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DepartmentQueries {

    public static final Map<String, String> SORTABLE = Map.of(
            "name", "lower(d.name)",
            "code", "d.code",
            "employeeCount", "employee_count",
            "createdAt", "d.created_at");

    private static final String SELECT = """
            select d.id, d.code, d.name, d.description, d.parent_id, p.name as parent_name, d.head_employee_id,
                   nullif(btrim(coalesce(h.first_name, '') || ' ' || coalesce(h.last_name, '')), '') as head_name,
                   d.status, d.created_at, d.updated_at, d.version,
                   (select count(*) from payflow.employees e where e.company_id = d.company_id and e.department_id = d.id
                        and e.employment_status <> 'TERMINATED') as employee_count
            from payflow.departments d
            left join payflow.departments p on p.company_id = d.company_id and p.id = d.parent_id
            left join payflow.employees h on h.company_id = d.company_id and h.id = d.head_employee_id
            """;

    private static final String FILTER = """
            where d.company_id = :companyId
              and (cast(:status as text) is null or d.status = :status)
              and (cast(:q as text) is null or d.name ilike :q or d.code ilike :q)
            """;

    private final JdbcClient jdbc;

    public DepartmentQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PageResult<DepartmentView> list(UUID companyId, String status, String search, PageQuery page) {
        String q = search == null || search.isBlank() ? null : "%" + escapeLike(search.trim()) + "%";
        long total = jdbc.sql("select count(*) from payflow.departments d " + FILTER)
                .param("companyId", companyId).param("status", status).param("q", q)
                .query(Long.class).single();
        var items = jdbc.sql(SELECT + FILTER + " order by " + page.orderBy() + ", d.id limit :limit offset :offset")
                .param("companyId", companyId).param("status", status).param("q", q)
                .param("limit", page.size()).param("offset", page.offset())
                .query(this::map).list();
        return PageResult.of(items, page, total);
    }

    public Optional<DepartmentView> find(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where d.company_id = :companyId and d.id = :id")
                .param("companyId", companyId).param("id", id)
                .query(this::map).optional();
    }

    static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private DepartmentView map(ResultSet rs, int row) throws SQLException {
        return new DepartmentView(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getObject("parent_id", UUID.class),
                rs.getString("parent_name"),
                rs.getObject("head_employee_id", UUID.class),
                rs.getString("head_name"),
                rs.getString("status"),
                rs.getLong("employee_count"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getLong("version"));
    }
}
