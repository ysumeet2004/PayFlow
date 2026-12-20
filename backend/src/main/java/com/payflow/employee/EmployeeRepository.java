package com.payflow.employee;

import com.payflow.employee.EmployeeViews.Full;
import com.payflow.employee.EmployeeViews.Ref;
import com.payflow.shared.api.PageQuery;
import com.payflow.shared.crypto.DataCipher;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class EmployeeRepository {

    public static final Map<String, String> SORTABLE = Map.of(
            "name", "lower(e.first_name || ' ' || e.last_name)",
            "code", "e.employee_code",
            "hireDate", "e.hire_date",
            "department", "lower(d.name)",
            "status", "e.employment_status",
            "createdAt", "e.created_at");

    private static final String SELECT = """
            select e.*, d.name as department_name, g.title as designation_name, l.name as location_name,
                   nullif(btrim(coalesce(m.first_name, '') || ' ' || coalesce(m.last_name, '')), '') as manager_name,
                   exists (select 1 from payflow.memberships ms where ms.company_id = e.company_id and ms.employee_id = e.id
                           and ms.status = 'ACTIVE') as has_login,
                   (select count(*) from payflow.employees r where r.company_id = e.company_id and r.reporting_manager_id = e.id
                           and r.employment_status <> 'TERMINATED') as direct_reports
            from payflow.employees e
            left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id
            left join payflow.designations g on g.company_id = e.company_id and g.id = e.designation_id
            left join payflow.locations l on l.company_id = e.company_id and l.id = e.location_id
            left join payflow.employees m on m.company_id = e.company_id and m.id = e.reporting_manager_id
            """;

    private static final String TEAM_CTE = """
            with recursive team as (
                select t.id from payflow.employees t where t.company_id = :c and t.reporting_manager_id = :managerId
                union
                select t.id from payflow.employees t join team on t.reporting_manager_id = team.id where t.company_id = :c
            )
            """;

    private final JdbcClient jdbc;

    public EmployeeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Filter(String q, String status, UUID departmentId, UUID designationId, UUID locationId, UUID managerId,
            String employmentType, UUID teamOf) {
    }

    public record Page(List<Full> items, long total) {
    }

    public Page list(UUID companyId, Filter f, PageQuery page) {
        Map<String, Object> params = new HashMap<>();
        params.put("c", companyId);
        List<String> where = new ArrayList<>();
        where.add("e.company_id = :c");
        if (f.q() != null && !f.q().isBlank()) {
            params.put("q", "%" + f.q().trim().toLowerCase(java.util.Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
            where.add("(lower(e.first_name || ' ' || e.last_name) like :q or lower(e.email) like :q or lower(e.employee_code) like :q)");
        }
        addEq(where, params, "e.employment_status", "status", f.status());
        addEq(where, params, "e.department_id", "dept", f.departmentId());
        addEq(where, params, "e.designation_id", "desig", f.designationId());
        addEq(where, params, "e.location_id", "loc", f.locationId());
        addEq(where, params, "e.reporting_manager_id", "mgr", f.managerId());
        addEq(where, params, "e.employment_type", "etype", f.employmentType());
        String prefix = "";
        if (f.teamOf() != null) {
            prefix = TEAM_CTE;
            params.put("managerId", f.teamOf());
            where.add("e.id in (select id from team)");
        }
        String clause = " where " + String.join(" and ", where);
        long total = jdbc.sql(prefix + "select count(*) from payflow.employees e left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id" + clause)
                .params(params).query(Long.class).single();
        params.put("limit", page.size());
        params.put("offset", page.offset());
        List<Full> items = jdbc.sql(prefix + SELECT + clause + " order by " + page.orderBy() + ", e.id limit :limit offset :offset")
                .params(params).query(this::map).list();
        return new Page(items, total);
    }

    public Optional<Full> find(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where e.company_id = :c and e.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional();
    }

    public boolean isInTeam(UUID companyId, UUID managerId, UUID employeeId) {
        return jdbc.sql(TEAM_CTE + "select exists (select 1 from team where id = :e)")
                .param("c", companyId).param("managerId", managerId).param("e", employeeId).query(Boolean.class).single();
    }

    public String nextCode(UUID companyId) {
        long next = jdbc.sql("""
                insert into payflow.company_sequences (company_id, seq_name, next_value) values (:c, 'EMPLOYEE', 2)
                on conflict (company_id, seq_name) do update set next_value = payflow.company_sequences.next_value + 1
                returning next_value - 1
                """).param("c", companyId).query(Long.class).single();
        return String.format("EMP-%05d", next);
    }

    public boolean codeExists(UUID companyId, String code) {
        return jdbc.sql("select exists (select 1 from payflow.employees where company_id = :c and employee_code = :code)")
                .param("c", companyId).param("code", code).query(Boolean.class).single();
    }

    public boolean refActive(UUID companyId, String table, UUID id) {
        if (!List.of("departments", "designations", "locations").contains(table)) {
            throw new IllegalArgumentException(table);
        }
        return jdbc.sql("select exists (select 1 from payflow." + table + " where company_id = :c and id = :id and status = 'ACTIVE')")
                .param("c", companyId).param("id", id).query(Boolean.class).single();
    }

    public Optional<String> statusOf(UUID companyId, UUID id) {
        return jdbc.sql("select employment_status from payflow.employees where company_id = :c and id = :id")
                .param("c", companyId).param("id", id).query(String.class).optional();
    }

    public UUID insert(UUID companyId, String code, EmployeeRequest r, String status, String source, DataCipher.Sealed taxId,
            String taxLast4, UUID actor) {
        Map<String, Object> p = fieldParams(r);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into payflow.employees (id, company_id, employee_code, first_name, last_name, email, phone, date_of_birth,
                    department_id, designation_id, location_id, reporting_manager_id, employment_type, employment_status, hire_date,
                    payroll_eligible, address_line1, address_line2, city, state, postal_code, country_code, emergency_contact_name,
                    emergency_contact_relationship, emergency_contact_phone, tax_id_encrypted, tax_id_last4, tax_id_key_id,
                    onboarding_source, created_by)
                values (:id, :c, :code, :first, :last, :email, :phone, :dob, :dept, :desig, :loc, :mgr, :etype, :status, :hire,
                    :eligible, :a1, :a2, :city, :state, :postal, :country, :ecName, :ecRel, :ecPhone, :taxEnc, :taxLast4, :taxKey,
                    :source, :actor)
                """).params(p).param("id", id).param("c", companyId).param("code", code).param("status", status)
                .param("source", source).param("actor", actor)
                .param("taxEnc", taxId == null ? null : taxId.ciphertext()).param("taxLast4", taxLast4)
                .param("taxKey", taxId == null ? null : taxId.keyId())
                .update();
        return id;
    }

    public boolean update(UUID companyId, UUID id, long version, EmployeeRequest r, DataCipher.Sealed taxId, String taxLast4,
            boolean replaceTaxId) {
        return jdbc.sql("""
                update payflow.employees set first_name = :first, last_name = :last, email = :email, phone = :phone,
                    date_of_birth = :dob, department_id = :dept, designation_id = :desig, location_id = :loc,
                    reporting_manager_id = :mgr, employment_type = :etype, hire_date = :hire, payroll_eligible = :eligible,
                    address_line1 = :a1, address_line2 = :a2, city = :city, state = :state, postal_code = :postal,
                    country_code = :country, emergency_contact_name = :ecName, emergency_contact_relationship = :ecRel,
                    emergency_contact_phone = :ecPhone,
                    tax_id_encrypted = case when :replaceTax then :taxEnc else tax_id_encrypted end,
                    tax_id_last4 = case when :replaceTax then :taxLast4 else tax_id_last4 end,
                    tax_id_key_id = case when :replaceTax then :taxKey else tax_id_key_id end,
                    version = version + 1
                where company_id = :c and id = :id and version = :v
                """).params(fieldParams(r)).param("c", companyId).param("id", id).param("v", version)
                .param("replaceTax", replaceTaxId)
                .param("taxEnc", taxId == null ? null : taxId.ciphertext()).param("taxLast4", taxLast4)
                .param("taxKey", taxId == null ? null : taxId.keyId())
                .update() == 1;
    }

    public boolean updateContact(UUID companyId, UUID id, long version, Map<String, Object> contact) {
        return jdbc.sql("""
                update payflow.employees set phone = :phone, address_line1 = :a1, address_line2 = :a2, city = :city, state = :state,
                    postal_code = :postal, country_code = :country, emergency_contact_name = :ecName,
                    emergency_contact_relationship = :ecRel, emergency_contact_phone = :ecPhone, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).params(contact).param("c", companyId).param("id", id).param("v", version).update() == 1;
    }

    public boolean changeStatus(UUID companyId, UUID id, long version, String toStatus, LocalDate terminationDate,
            String terminationReason) {
        return jdbc.sql("""
                update payflow.employees set employment_status = :s, termination_date = :td, termination_reason = :tr,
                    version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("s", toStatus).param("td", terminationDate).param("tr", terminationReason)
                .param("c", companyId).param("id", id).param("v", version).update() == 1;
    }

    public void recordStatus(UUID companyId, UUID employeeId, String from, String to, LocalDate effective, String reason, UUID actor) {
        jdbc.sql("""
                insert into payflow.employee_status_history (company_id, employee_id, from_status, to_status, effective_date, reason, changed_by)
                values (:c, :e, :from, :to, :eff, :reason, :actor)
                """).param("c", companyId).param("e", employeeId).param("from", from).param("to", to).param("eff", effective)
                .param("reason", reason).param("actor", actor).update();
    }

    public List<EmployeeViews.StatusEvent> statusHistory(UUID companyId, UUID employeeId) {
        return jdbc.sql("""
                select h.from_status, h.to_status, h.effective_date, h.reason, u.full_name, h.changed_at
                from payflow.employee_status_history h left join payflow.users u on u.id = h.changed_by
                where h.company_id = :c and h.employee_id = :e order by h.changed_at desc
                """).param("c", companyId).param("e", employeeId)
                .query((rs, row) -> new EmployeeViews.StatusEvent(rs.getString(1), rs.getString(2), rs.getObject(3, LocalDate.class),
                        rs.getString(4), rs.getString(5), rs.getObject(6, OffsetDateTime.class)))
                .list();
    }

    public boolean setReviewNote(UUID companyId, UUID id, String note, Long expectedVersion) {
        return jdbc.sql("""
                update payflow.employees set review_note = :n, version = version + 1
                where company_id = :c and id = :id and (cast(:v as bigint) is null or version = :v)
                """).param("n", note).param("c", companyId).param("id", id).param("v", expectedVersion).update() == 1;
    }

    public Optional<String> reviewNote(UUID companyId, UUID id) {
        return jdbc.sql("select review_note from payflow.employees where company_id = :c and id = :id")
                .param("c", companyId).param("id", id).query(String.class).optional();
    }

    public boolean periodClosedOn(UUID companyId, LocalDate date) {
        return jdbc.sql("""
                select exists (select 1 from payflow.payroll_periods where company_id = :c and :d between period_start and period_end
                    and status = 'FINALIZED')
                """).param("c", companyId).param("d", date).query(Boolean.class).single();
    }

    public long activeDirectReports(UUID companyId, UUID managerId) {
        return jdbc.sql("""
                select count(*) from payflow.employees where company_id = :c and reporting_manager_id = :m and employment_status <> 'TERMINATED'
                """).param("c", companyId).param("m", managerId).query(Long.class).single();
    }

    public void clearDepartmentHead(UUID companyId, UUID employeeId) {
        jdbc.sql("update payflow.departments set head_employee_id = null, version = version + 1 where company_id = :c and head_employee_id = :e")
                .param("c", companyId).param("e", employeeId).update();
    }

    public List<UUID> suspendLinkedMemberships(UUID companyId, UUID employeeId) {
        return jdbc.sql("""
                update payflow.memberships set status = 'SUSPENDED', authz_version = authz_version + 1, version = version + 1
                where company_id = :c and employee_id = :e and status = 'ACTIVE' returning id
                """).param("c", companyId).param("e", employeeId).query(UUID.class).list();
    }

    private static void addEq(List<String> where, Map<String, Object> params, String column, String name, Object value) {
        if (value != null && !(value instanceof String s && s.isBlank())) {
            where.add(column + " = :" + name);
            params.put(name, value);
        }
    }

    private static Map<String, Object> fieldParams(EmployeeRequest r) {
        Map<String, Object> p = new HashMap<>();
        p.put("first", r.firstName().trim());
        p.put("last", r.lastName().trim());
        p.put("email", r.email().trim().toLowerCase(java.util.Locale.ROOT));
        p.put("phone", blank(r.phone()));
        p.put("dob", r.dateOfBirth());
        p.put("dept", r.departmentId());
        p.put("desig", r.designationId());
        p.put("loc", r.locationId());
        p.put("mgr", r.reportingManagerId());
        p.put("etype", r.employmentType());
        p.put("hire", r.hireDate());
        p.put("eligible", r.payrollEligible() == null || r.payrollEligible());
        p.put("a1", blank(r.addressLine1()));
        p.put("a2", blank(r.addressLine2()));
        p.put("city", blank(r.city()));
        p.put("state", blank(r.state()));
        p.put("postal", blank(r.postalCode()));
        p.put("country", blank(r.countryCode()));
        p.put("ecName", blank(r.emergencyContactName()));
        p.put("ecRel", blank(r.emergencyContactRelationship()));
        p.put("ecPhone", blank(r.emergencyContactPhone()));
        return p;
    }

    static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private Full map(ResultSet rs, int row) throws SQLException {
        String first = rs.getString("first_name");
        String last = rs.getString("last_name");
        return new Full(
                rs.getObject("id", UUID.class),
                rs.getString("employee_code"),
                first,
                last,
                first + " " + last,
                rs.getString("email"),
                rs.getString("phone"),
                rs.getObject("date_of_birth", LocalDate.class),
                ref(rs, "department_id", "department_name"),
                ref(rs, "designation_id", "designation_name"),
                ref(rs, "location_id", "location_name"),
                ref(rs, "reporting_manager_id", "manager_name"),
                rs.getString("employment_type"),
                rs.getString("employment_status"),
                rs.getObject("hire_date", LocalDate.class),
                rs.getObject("termination_date", LocalDate.class),
                rs.getString("termination_reason"),
                rs.getBoolean("payroll_eligible"),
                rs.getString("address_line1"),
                rs.getString("address_line2"),
                rs.getString("city"),
                rs.getString("state"),
                rs.getString("postal_code"),
                rs.getString("country_code"),
                rs.getString("emergency_contact_name"),
                rs.getString("emergency_contact_relationship"),
                rs.getString("emergency_contact_phone"),
                DataCipher.mask(rs.getString("tax_id_last4")),
                rs.getString("onboarding_source"),
                rs.getBoolean("has_login"),
                rs.getLong("direct_reports"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getLong("version"));
    }

    private static Ref ref(ResultSet rs, String idColumn, String nameColumn) throws SQLException {
        UUID id = rs.getObject(idColumn, UUID.class);
        return id == null ? null : new Ref(id, rs.getString(nameColumn));
    }
}
