package com.payflow.payslip;

import com.payflow.audit.AuditService;
import com.payflow.payroll.run.PayrollRunFinalized;
import com.payflow.payslip.PayslipRenderer.Company;
import com.payflow.shared.event.Notify;
import com.payflow.shared.error.ApiException;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PayslipService {

    public record PayslipView(UUID id, UUID runId, UUID periodId, String periodCode, String periodName, UUID employeeId, String employeeCode,
            String employeeName, int versionNo, String status, String currency, BigDecimal grossPay, BigDecimal totalDeductions,
            BigDecimal netPay, OffsetDateTime generatedAt, OffsetDateTime publishedAt, long version) {
    }

    public record PayslipFile(String fileName, byte[] content) {
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final String SELECT = """
            select s.*, p.code as period_code, p.name as period_name, e.employee_code, e.first_name || ' ' || e.last_name as employee_name,
                   r.currency, r.gross_pay, r.total_deductions, r.net_pay
            from payflow.payslips s
            join payflow.payroll_periods p on p.company_id = s.company_id and p.id = s.period_id
            join payflow.employees e on e.company_id = s.company_id and e.id = s.employee_id
            join payflow.payroll_results r on r.company_id = s.company_id and r.id = s.result_id
            """;

    private final JdbcClient jdbc;
    private final PayslipRenderer renderer;
    private final AuditService audit;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final JsonMapper json;

    public PayslipService(JdbcClient jdbc, PayslipRenderer renderer, AuditService audit, JsonMapper json, org.springframework.context.ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.renderer = renderer;
        this.audit = audit;
        this.events = events;
        this.json = json;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onRunFinalized(PayrollRunFinalized event) {
        boolean publish = "FINALIZATION".equals(event.publishPayslipsOn());
        Company company = company(event.companyId());
        record Result(UUID id, UUID employeeId, String snapshot) {
        }
        List<Result> results = jdbc.sql("""
                select r.id, r.employee_id, r.snapshot from payflow.payroll_results r
                where r.company_id = :c and r.run_id = :run and r.is_current
                  and not exists (select 1 from payflow.payslips s where s.company_id = r.company_id and s.run_id = r.run_id
                                  and s.employee_id = r.employee_id and s.status <> 'SUPERSEDED')
                order by r.employee_id
                """).param("c", event.companyId()).param("run", event.runId())
                .query((rs, n) -> new Result(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3))).list();
        for (Result r : results) {
            Map<String, Object> snapshot = json.readValue(r.snapshot(), MAP);
            UUID fileId = store(event.companyId(), r.employeeId(), snapshot, company, 1, event.actorUserId());
            jdbc.sql("""
                    insert into payflow.payslips (company_id, run_id, result_id, employee_id, period_id, version_no, status, file_id,
                        published_at, published_by)
                    values (:c, :run, :res, :e, :p, 1, :s, :f, case when :pub then now() end, case when :pub then cast(:u as uuid) end)
                    """).param("c", event.companyId()).param("run", event.runId()).param("res", r.id()).param("e", r.employeeId())
                    .param("p", event.periodId()).param("s", publish ? "PUBLISHED" : "GENERATED").param("f", fileId).param("pub", publish)
                    .param("u", event.actorUserId()).update();
        }
        audit.record("PAYSLIPS_GENERATED", "PAYROLL_RUN", event.runId(), null, Map.of("count", results.size(), "published", publish));
        if (publish) {
            results.forEach(r -> notifyPublished(event.companyId(), event.runId(), r.employeeId()));
        }
    }

    @Transactional(readOnly = true)
    public List<PayslipView> forRun(UUID companyId, UUID runId) {
        return jdbc.sql(SELECT + " where s.company_id = :c and s.run_id = :r and s.status <> 'SUPERSEDED' order by e.employee_code")
                .param("c", companyId).param("r", runId).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public List<PayslipView> forEmployee(UUID companyId, UUID employeeId, boolean publishedOnly) {
        return jdbc.sql(SELECT + """
                 where s.company_id = :c and s.employee_id = :e and s.status <> 'SUPERSEDED' and (not :pub or s.status = 'PUBLISHED')
                 order by p.period_start desc
                """).param("c", companyId).param("e", employeeId).param("pub", publishedOnly).query(this::map).list();
    }

    @Transactional
    public int publishRun(UUID companyId, UUID actor, UUID runId) {
        List<UUID> employees = jdbc.sql("""
                update payflow.payslips set status = 'PUBLISHED', published_at = now(), published_by = :u, version = version + 1
                where company_id = :c and run_id = :r and status = 'GENERATED' returning employee_id
                """).param("u", actor).param("c", companyId).param("r", runId).query(UUID.class).list();
        int count = employees.size();
        employees.forEach(e -> notifyPublished(companyId, runId, e));
        audit.record("PAYSLIPS_PUBLISHED", "PAYROLL_RUN", runId, null, Map.of("count", count));
        return count;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void publishFor(UUID companyId, UUID actor, UUID runId, UUID employeeId) {
        int count = jdbc.sql("""
                update payflow.payslips set status = 'PUBLISHED', published_at = now(), published_by = :u, version = version + 1
                where company_id = :c and run_id = :r and employee_id = :e and status = 'GENERATED'
                """).param("u", actor).param("c", companyId).param("r", runId).param("e", employeeId).update();
        if (count > 0) {
            audit.record("PAYSLIP_PUBLISHED", "EMPLOYEE", employeeId, null, Map.of("runId", runId.toString()));
            notifyPublished(companyId, runId, employeeId);
        }
    }

    private void notifyPublished(UUID companyId, UUID runId, UUID employeeId) {
        String period = jdbc.sql("""
                select p.name from payflow.payroll_runs r join payflow.payroll_periods p on p.company_id = r.company_id and p.id = r.period_id
                where r.company_id = :c and r.id = :r
                """).param("c", companyId).param("r", runId).query(String.class).single();
        events.publishEvent(Notify.employee(companyId, employeeId, "PAYSLIP_PUBLISHED", "Your payslip is ready",
                "Your payslip for " + period + " is ready to download.", "PAYROLL_RUN", runId));
    }

    @Transactional
    public PayslipView regenerate(UUID companyId, UUID actor, UUID id, long version) {
        PayslipView current = jdbc.sql(SELECT + " where s.company_id = :c and s.id = :id for update of s").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Payslip"));
        if ("SUPERSEDED".equals(current.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only the latest payslip can be regenerated");
        }
        if (current.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The payslip changed; reload and try again");
        }
        record Source(UUID resultId, String snapshot) {
        }
        Source source = jdbc.sql("""
                select r.id, r.snapshot from payflow.payslips s join payflow.payroll_results r on r.company_id = s.company_id and r.id = s.result_id
                where s.company_id = :c and s.id = :id
                """).param("c", companyId).param("id", id).query((rs, n) -> new Source(rs.getObject(1, UUID.class), rs.getString(2))).single();
        int next = current.versionNo() + 1;
        UUID fileId = store(companyId, current.employeeId(), json.readValue(source.snapshot(), MAP), company(companyId), next, actor);
        jdbc.sql("update payflow.payslips set status = 'SUPERSEDED', version = version + 1 where company_id = :c and id = :id")
                .param("c", companyId).param("id", id).update();
        boolean published = "PUBLISHED".equals(current.status());
        UUID newId = jdbc.sql("""
                insert into payflow.payslips (company_id, run_id, result_id, employee_id, period_id, version_no, status, file_id, supersedes_id,
                    published_at, published_by)
                values (:c, :run, :res, :e, :p, :n, :s, :f, :old, case when :pub then now() end, case when :pub then cast(:u as uuid) end)
                returning id
                """).param("c", companyId).param("run", current.runId()).param("res", source.resultId()).param("e", current.employeeId())
                .param("p", current.periodId()).param("n", next).param("s", published ? "PUBLISHED" : "GENERATED").param("f", fileId)
                .param("old", id).param("pub", published).param("u", actor).query(UUID.class).single();
        audit.record("PAYSLIP_REGENERATED", "EMPLOYEE", current.employeeId(), null, Map.of("payslipId", newId.toString(), "versionNo", next));
        return jdbc.sql(SELECT + " where s.company_id = :c and s.id = :id").param("c", companyId).param("id", newId).query(this::map).single();
    }

    @Transactional
    public PayslipFile download(UUID companyId, UUID id, UUID ownerEmployeeId) {
        record Row(UUID employeeId, String status, String fileName, byte[] content) {
        }
        Row row = jdbc.sql("""
                select s.employee_id, s.status, f.file_name, f.content from payflow.payslips s
                join payflow.stored_files f on f.company_id = s.company_id and f.id = s.file_id
                where s.company_id = :c and s.id = :id
                """).param("c", companyId).param("id", id)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBytes(4))).optional()
                .orElseThrow(() -> ApiException.notFound("Payslip"));
        if (ownerEmployeeId != null && (!row.employeeId().equals(ownerEmployeeId) || !"PUBLISHED".equals(row.status()))) {
            throw ApiException.notFound("Payslip");
        }
        audit.record("PAYSLIP_DOWNLOADED", "EMPLOYEE", row.employeeId(), null,
                Map.of("payslipId", id.toString(), "self", ownerEmployeeId != null));
        return new PayslipFile(row.fileName(), row.content());
    }

    private UUID store(UUID companyId, UUID employeeId, Map<String, Object> snapshot, Company company, int versionNo, UUID actor) {
        byte[] pdf = renderer.render(company, snapshot, versionNo);
        @SuppressWarnings("unchecked")
        Map<String, Object> employee = (Map<String, Object>) snapshot.get("employee");
        @SuppressWarnings("unchecked")
        Map<String, Object> period = (Map<String, Object>) snapshot.get("period");
        String name = "payslip-" + period.get("code") + "-" + employee.get("code") + (versionNo > 1 ? "-v" + versionNo : "") + ".pdf";
        return jdbc.sql("""
                insert into payflow.stored_files (company_id, employee_id, purpose, file_name, content_type, size_bytes, sha256, content, created_by)
                values (:c, :e, 'PAYSLIP', :n, 'application/pdf', :size, :sha, :content, :u) returning id
                """).param("c", companyId).param("e", employeeId).param("n", name).param("size", pdf.length).param("sha", sha256(pdf))
                .param("content", pdf).param("u", actor).query(UUID.class).single();
    }

    private Company company(UUID companyId) {
        return jdbc.sql("""
                select coalesce(legal_name, display_name), address_line1, address_line2, city, state, postal_code from payflow.companies where id = :c
                """).param("c", companyId)
                .query((rs, n) -> new Company(rs.getString(1), Stream.of(rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6)).filter(x -> x != null && !x.isBlank()).collect(Collectors.joining(", "))))
                .single();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private PayslipView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new PayslipView(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class), rs.getObject("period_id", UUID.class),
                rs.getString("period_code"), rs.getString("period_name"), rs.getObject("employee_id", UUID.class), rs.getString("employee_code"),
                rs.getString("employee_name"), rs.getInt("version_no"), rs.getString("status"), rs.getString("currency"),
                rs.getBigDecimal("gross_pay"), rs.getBigDecimal("total_deductions"), rs.getBigDecimal("net_pay"),
                rs.getObject("generated_at", OffsetDateTime.class), rs.getObject("published_at", OffsetDateTime.class), rs.getLong("version"));
    }
}
