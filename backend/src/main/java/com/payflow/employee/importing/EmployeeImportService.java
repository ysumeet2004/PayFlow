package com.payflow.employee.importing;

import com.payflow.audit.AuditService;
import com.payflow.compensation.AssignmentService;
import com.payflow.compensation.SalaryCalculator;
import com.payflow.compensation.StructureService;
import com.payflow.employee.EmployeeRequest;
import com.payflow.employee.EmployeeService;
import com.payflow.employee.importing.ImportFileParser.Parsed;
import com.payflow.shared.api.FieldViolation;
import com.payflow.shared.api.Versions;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.time.CompanyClock;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
public class EmployeeImportService {

    public record RowView(int rowNumber, Map<String, String> data, List<FieldViolation> errors, boolean valid, UUID employeeId) {
    }

    public record BatchView(UUID id, String fileName, String format, String status, int receivedCount, int validCount,
            int invalidCount, Integer createdCount, Integer skippedCount, OffsetDateTime expiresAt, OffsetDateTime createdAt,
            OffsetDateTime confirmedAt, long version, List<RowView> rows) {
    }

    private record Row(UUID id, int number, Map<String, String> data) {
    }

    private record Lookups(Set<String> emails, Set<String> codes, Map<String, UUID> managers, Map<String, UUID> departments,
            Map<String, UUID> designations, Map<String, UUID> locations, LocalDate firstOpenDay, LocalDate today, LocalDate structureStart) {
    }

    private static final TypeReference<Map<String, String>> DATA = new TypeReference<>() {
    };
    private static final TypeReference<List<FieldViolation>> ERRORS = new TypeReference<>() {
    };
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]+\\.[^@\\s]{2,}$");
    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9_-]{1,20}$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()-]{6,20}$");
    private static final Pattern MONEY = Pattern.compile("^\\d{1,10}(\\.\\d{1,2})?$");
    private static final Set<String> TYPES = Set.of("FULL_TIME", "PART_TIME", "CONTRACT", "INTERN");
    private static final String SALARY_MANAGE = "salary:manage";
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/uuuu");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ImportFileParser parser;
    private final EmployeeService employees;
    private final AssignmentService assignments;
    private final StructureService structures;
    private final AuditService audit;
    private final CompanyClock clock;

    public EmployeeImportService(JdbcClient jdbc, JsonMapper json, ImportFileParser parser, EmployeeService employees,
            AssignmentService assignments, StructureService structures, AuditService audit, CompanyClock clock) {
        this.clock = clock;
        this.jdbc = jdbc;
        this.json = json;
        this.parser = parser;
        this.employees = employees;
        this.assignments = assignments;
        this.structures = structures;
        this.audit = audit;
    }

    public byte[] template(ImportFileParser.Format format) {
        return parser.template(format);
    }

    @Transactional
    public BatchView preview(AuthPrincipal principal, String fileName, byte[] bytes) {
        UUID companyId = principal.companyId();
        UUID actor = principal.userId();
        Parsed parsed = parser.parse(fileName, bytes);
        if (parsed.rows().isEmpty()) {
            throw ApiException.validation("file", "has no data rows");
        }
        String safeName = fileName == null ? "upload" : fileName.replaceAll("[^A-Za-z0-9._ -]", "_");
        if (safeName.length() > 120) {
            safeName = safeName.substring(safeName.length() - 120);
        }
        UUID batchId = jdbc.sql("""
                insert into payflow.employee_import_batches (company_id, file_name, file_format, uploaded_by, expires_at)
                values (:c, :name, :format, :u, now() + interval '24 hours') returning id
                """).param("c", companyId).param("name", safeName).param("format", parsed.format().name()).param("u", actor)
                .query(UUID.class).single();
        int number = 1;
        for (Map<String, String> data : parsed.rows()) {
            jdbc.sql("""
                    insert into payflow.employee_import_rows (company_id, batch_id, row_number, data, errors, valid)
                    values (:c, :b, :n, cast(:d as jsonb), '[]', true)
                    """).param("c", companyId).param("b", batchId).param("n", number++).param("d", json.writeValueAsString(data)).update();
        }
        revalidate(companyId, batchId, principal.has(SALARY_MANAGE));
        BatchView batch = get(companyId, batchId, false);
        audit.record("EMPLOYEE_IMPORT_PREVIEWED", "EMPLOYEE_IMPORT", batchId, null,
                Map.of("received", batch.receivedCount(), "valid", batch.validCount(), "invalid", batch.invalidCount()));
        return batch;
    }

    @Transactional(readOnly = true)
    public List<BatchView> list(UUID companyId) {
        List<UUID> ids = jdbc.sql("select id from payflow.employee_import_batches where company_id = :c order by created_at desc limit 20")
                .param("c", companyId).query(UUID.class).list();
        return ids.stream().map(id -> get(companyId, id, true)).toList();
    }

    @Transactional(readOnly = true)
    public BatchView get(UUID companyId, UUID batchId, boolean summaryOnly) {
        BatchView head = jdbc.sql("""
                select *, case when status = 'PREVIEWED' and expires_at < now() then 'EXPIRED' else status end as effective_status
                from payflow.employee_import_batches where company_id = :c and id = :b
                """).param("c", companyId).param("b", batchId)
                .query((rs, n) -> new BatchView(rs.getObject("id", UUID.class), rs.getString("file_name"), rs.getString("file_format"),
                        rs.getString("effective_status"), rs.getInt("received_count"), rs.getInt("valid_count"), rs.getInt("invalid_count"),
                        (Integer) rs.getObject("created_count"), (Integer) rs.getObject("skipped_count"),
                        rs.getObject("expires_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("confirmed_at", OffsetDateTime.class), rs.getLong("version"), List.of()))
                .optional().orElseThrow(() -> ApiException.notFound("Import batch"));
        if (summaryOnly) {
            return head;
        }
        List<RowView> rows = jdbc.sql("""
                select row_number, data, errors, valid, employee_id from payflow.employee_import_rows
                where company_id = :c and batch_id = :b order by row_number
                """).param("c", companyId).param("b", batchId)
                .query((rs, n) -> new RowView(rs.getInt(1), json.readValue(rs.getString(2), DATA), json.readValue(rs.getString(3), ERRORS),
                        rs.getBoolean(4), rs.getObject(5, UUID.class)))
                .list();
        return new BatchView(head.id(), head.fileName(), head.format(), head.status(), head.receivedCount(), head.validCount(),
                head.invalidCount(), head.createdCount(), head.skippedCount(), head.expiresAt(), head.createdAt(), head.confirmedAt(),
                head.version(), rows);
    }

    @Transactional
    public BatchView updateRow(AuthPrincipal principal, UUID batchId, int rowNumber, Map<String, String> changes, Long version) {
        UUID companyId = principal.companyId();
        lockOpen(companyId, batchId, Versions.require(version));
        Row row = rows(companyId, batchId).stream().filter(r -> r.number() == rowNumber).findFirst()
                .orElseThrow(() -> ApiException.notFound("Import row"));
        Map<String, String> data = new LinkedHashMap<>(row.data());
        changes.forEach((key, value) -> {
            String column = key.trim().toLowerCase(Locale.ROOT);
            if (!ImportFileParser.COLUMNS.contains(column)) {
                throw ApiException.validation(key, "is not an import column");
            }
            if (value == null || value.isBlank()) {
                data.remove(column);
            } else if (value.length() > 254) {
                throw ApiException.validation(key, "is too long");
            } else {
                data.put(column, value.trim());
            }
        });
        jdbc.sql("update payflow.employee_import_rows set data = cast(:d as jsonb) where company_id = :c and id = :id")
                .param("d", json.writeValueAsString(data)).param("c", companyId).param("id", row.id()).update();
        revalidate(companyId, batchId, principal.has(SALARY_MANAGE));
        return get(companyId, batchId, false);
    }

    @Transactional
    public BatchView cancel(UUID companyId, UUID batchId, Long version) {
        lockOpen(companyId, batchId, Versions.require(version));
        jdbc.sql("update payflow.employee_import_batches set status = 'CANCELLED', version = version + 1 where company_id = :c and id = :b")
                .param("c", companyId).param("b", batchId).update();
        audit.record("EMPLOYEE_IMPORT_CANCELLED", "EMPLOYEE_IMPORT", batchId);
        return get(companyId, batchId, true);
    }

    @Transactional
    public BatchView confirm(AuthPrincipal principal, UUID batchId, boolean skipInvalid) {
        UUID companyId = principal.companyId();
        UUID actor = principal.userId();
        String status = jdbc.sql("""
                select case when status = 'PREVIEWED' and expires_at < now() then 'EXPIRED' else status end
                from payflow.employee_import_batches where company_id = :c and id = :b for update
                """).param("c", companyId).param("b", batchId).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Import batch"));
        if ("CONFIRMED".equals(status)) {
            return get(companyId, batchId, false);
        }
        if (!"PREVIEWED".equals(status)) {
            throw ApiException.conflict("IMPORT_NOT_OPEN", "This import is " + status.toLowerCase(Locale.ROOT) + "; upload the file again");
        }
        Lookups lookups = revalidate(companyId, batchId, principal.has(SALARY_MANAGE));
        BatchView batch = get(companyId, batchId, false);
        if (batch.invalidCount() > 0 && !skipInvalid) {
            throw ApiException.rule("IMPORT_HAS_ERRORS", batch.invalidCount() + " rows have errors; fix them or confirm with skipInvalid");
        }
        if (batch.validCount() == 0) {
            throw ApiException.rule("IMPORT_HAS_ERRORS", "There are no valid rows to import");
        }
        Map<String, UUID> created = new HashMap<>();
        List<RowView> pending = new ArrayList<>(batch.rows().stream().filter(RowView::valid).toList());
        while (!pending.isEmpty()) {
            List<RowView> ready = pending.stream().filter(r -> {
                String manager = upper(r.data().get("manager_code"));
                return manager == null || lookups.managers().containsKey(manager) || created.containsKey(manager);
            }).toList();
            if (ready.isEmpty()) {
                throw new IllegalStateException("Import ordering failed for batch " + batchId);
            }
            for (RowView row : ready) {
                UUID employeeId = createEmployee(companyId, actor, principal.employeeId(), row.data(), lookups, created);
                String code = upper(row.data().get("employee_code"));
                String finalCode = code != null ? code : jdbc.sql("select employee_code from payflow.employees where company_id = :c and id = :e")
                        .param("c", companyId).param("e", employeeId).query(String.class).single();
                created.put(finalCode, employeeId);
                jdbc.sql("update payflow.employee_import_rows set employee_id = :e where company_id = :c and batch_id = :b and row_number = :n")
                        .param("e", employeeId).param("c", companyId).param("b", batchId).param("n", row.rowNumber()).update();
            }
            pending.removeAll(ready);
        }
        int createdCount = created.size();
        int skipped = batch.receivedCount() - createdCount;
        jdbc.sql("""
                update payflow.employee_import_batches set status = 'CONFIRMED', confirmed_by = :u, confirmed_at = now(),
                    created_count = :created, skipped_count = :skipped, version = version + 1
                where company_id = :c and id = :b
                """).param("u", actor).param("created", createdCount).param("skipped", skipped).param("c", companyId).param("b", batchId).update();
        audit.record("EMPLOYEE_IMPORT_CONFIRMED", "EMPLOYEE_IMPORT", batchId, null,
                Map.of("received", batch.receivedCount(), "created", createdCount, "skipped", skipped));
        return get(companyId, batchId, false);
    }

    private static LocalDate salaryStart(LocalDate hire, Lookups lookups) {
        LocalDate from = hire;
        if (from.isBefore(lookups.firstOpenDay())) {
            from = lookups.firstOpenDay();
        }
        if (lookups.structureStart() != null && from.isBefore(lookups.structureStart())) {
            from = lookups.structureStart();
        }
        return from;
    }

    private UUID createEmployee(UUID companyId, UUID actor, UUID actorEmployeeId, Map<String, String> d, Lookups lookups,
            Map<String, UUID> created) {
        String managerCode = upper(d.get("manager_code"));
        UUID managerId = managerCode == null ? null : lookups.managers().getOrDefault(managerCode, created.get(managerCode));
        LocalDate hire = date(d.get("hire_date"));
        EmployeeRequest request = new EmployeeRequest(d.get("employee_code"), d.get("first_name"), d.get("last_name"),
                d.get("email").toLowerCase(Locale.ROOT), d.get("phone"), date(d.get("date_of_birth")),
                ref(lookups.departments(), d.get("department")), ref(lookups.designations(), d.get("designation")),
                ref(lookups.locations(), d.get("location")), managerId,
                d.getOrDefault("employment_type", "FULL_TIME"), hire, true,
                null, null, null, null, null, null, null, null, null, null, null);
        UUID employeeId = employees.createInternal(companyId, actor, request, "ACTIVE", "IMPORT").id();
        if (d.get("monthly_ctc") != null) {
            LocalDate from = salaryStart(hire, lookups);
            assignments.assign(companyId, actor, actorEmployeeId, employeeId, new AssignmentService.AssignmentRequest(null,
                    new BigDecimal(d.get("monthly_ctc")).multiply(BigDecimal.valueOf(12)), from, "IMPORT", null, "Imported"));
        }
        return employeeId;
    }

    private Lookups revalidate(UUID companyId, UUID batchId, boolean canSetSalary) {
        List<Row> rows = rows(companyId, batchId);
        Lookups lookups = lookups(companyId, rows);
        Map<Integer, List<FieldViolation>> errors = new HashMap<>();
        Map<String, Integer> emailSeen = new HashMap<>();
        Map<String, Integer> codeSeen = new HashMap<>();
        Map<String, Row> byCode = new HashMap<>();
        Map<UUID, List<SalaryCalculator.Item>> itemsByVersion = new HashMap<>();
        for (Row row : rows) {
            List<FieldViolation> list = new ArrayList<>();
            errors.put(row.number(), list);
            Map<String, String> d = row.data();
            LocalDate hire = date(d.get("hire_date"));
            name(list, d, "first_name");
            name(list, d, "last_name");
            String email = d.get("email");
            if (email == null) {
                list.add(new FieldViolation("email", "is required"));
            } else if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
                list.add(new FieldViolation("email", "is not a valid email address"));
            } else {
                String key = email.toLowerCase(Locale.ROOT);
                if (lookups.emails().contains(key)) {
                    list.add(new FieldViolation("email", "already belongs to an employee"));
                }
                Integer first = emailSeen.putIfAbsent(key, row.number());
                if (first != null) {
                    list.add(new FieldViolation("email", "duplicates row " + first));
                }
            }
            String code = upper(d.get("employee_code"));
            if (code != null) {
                if (!CODE.matcher(code).matches()) {
                    list.add(new FieldViolation("employee_code", "may only use letters, digits, - and _ (max 20)"));
                } else {
                    if (lookups.codes().contains(code)) {
                        list.add(new FieldViolation("employee_code", "is already used"));
                    }
                    Integer first = codeSeen.putIfAbsent(code, row.number());
                    if (first != null) {
                        list.add(new FieldViolation("employee_code", "duplicates row " + first));
                    } else {
                        byCode.put(code, row);
                    }
                }
            }
            if (d.get("phone") != null && !PHONE.matcher(d.get("phone")).matches()) {
                list.add(new FieldViolation("phone", "is not a valid phone number"));
            }
            String type = d.get("employment_type");
            if (type != null) {
                String normalized = type.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
                if (TYPES.contains(normalized)) {
                    d.put("employment_type", normalized);
                } else {
                    list.add(new FieldViolation("employment_type", "must be FULL_TIME, PART_TIME, CONTRACT or INTERN"));
                }
            }
            if (d.get("hire_date") == null) {
                list.add(new FieldViolation("hire_date", "is required"));
            } else if (hire == null) {
                list.add(new FieldViolation("hire_date", "must be YYYY-MM-DD or DD/MM/YYYY"));
            } else if (hire.isAfter(lookups.today().plusYears(1))) {
                list.add(new FieldViolation("hire_date", "cannot be more than a year ahead"));
            }
            if (d.get("date_of_birth") != null) {
                LocalDate dob = date(d.get("date_of_birth"));
                if (dob == null) {
                    list.add(new FieldViolation("date_of_birth", "must be YYYY-MM-DD or DD/MM/YYYY"));
                } else if (!dob.isBefore(lookups.today().minusYears(14))) {
                    list.add(new FieldViolation("date_of_birth", "must be at least 14 years ago"));
                }
            }
            reference(list, d, "department", lookups.departments());
            reference(list, d, "designation", lookups.designations());
            reference(list, d, "location", lookups.locations());
            String ctc = d.get("monthly_ctc");
            if (ctc != null && !canSetSalary) {
                list.add(new FieldViolation("monthly_ctc", "setting salary needs the salary:manage permission; clear this column"));
            } else if (ctc != null) {
                String normalized = ctc.replace(",", "");
                if (!MONEY.matcher(normalized).matches() || new BigDecimal(normalized).signum() <= 0) {
                    list.add(new FieldViolation("monthly_ctc", "must be a positive amount"));
                } else if (hire != null) {
                    d.put("monthly_ctc", normalized);
                    LocalDate from = salaryStart(hire, lookups);
                    Optional<UUID> version = structures.defaultVersionOn(companyId, from);
                    if (version.isEmpty()) {
                        list.add(new FieldViolation("monthly_ctc", "the default salary structure has no active version on " + from));
                    } else {
                        try {
                            SalaryCalculator.compute(new BigDecimal(normalized).multiply(BigDecimal.valueOf(12)),
                                    itemsByVersion.computeIfAbsent(version.get(), v -> structures.calculatorItems(companyId, v)), Map.of());
                        } catch (ApiException e) {
                            list.add(new FieldViolation("monthly_ctc", e.getMessage()));
                        }
                    }
                }
            }
        }
        for (Row row : rows) {
            String manager = upper(row.data().get("manager_code"));
            if (manager == null) {
                continue;
            }
            if (manager.equals(upper(row.data().get("employee_code")))) {
                errors.get(row.number()).add(new FieldViolation("manager_code", "cannot be the employee themself"));
            } else if (!lookups.managers().containsKey(manager) && !byCode.containsKey(manager)) {
                errors.get(row.number()).add(new FieldViolation("manager_code", "does not match an active employee or a row in this file"));
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Row row : rows) {
                List<FieldViolation> list = errors.get(row.number());
                String manager = upper(row.data().get("manager_code"));
                if (!list.isEmpty() || manager == null || lookups.managers().containsKey(manager) || !byCode.containsKey(manager)) {
                    continue;
                }
                Row managerRow = byCode.get(manager);
                if (!errors.get(managerRow.number()).isEmpty() || cyclic(row, byCode, lookups)) {
                    list.add(new FieldViolation("manager_code", cyclic(row, byCode, lookups)
                            ? "forms a reporting cycle inside the file" : "points to row " + managerRow.number() + ", which has errors"));
                    changed = true;
                }
            }
        }
        int valid = 0;
        for (Row row : rows) {
            List<FieldViolation> list = errors.get(row.number());
            valid += list.isEmpty() ? 1 : 0;
            jdbc.sql("update payflow.employee_import_rows set data = cast(:d as jsonb), errors = cast(:e as jsonb), valid = :v where company_id = :c and id = :id")
                    .param("d", json.writeValueAsString(row.data())).param("e", json.writeValueAsString(list)).param("v", list.isEmpty())
                    .param("c", companyId).param("id", row.id()).update();
        }
        jdbc.sql("""
                update payflow.employee_import_batches set received_count = :r, valid_count = :v, invalid_count = :i, version = version + 1
                where company_id = :c and id = :b
                """).param("r", rows.size()).param("v", valid).param("i", rows.size() - valid).param("c", companyId).param("b", batchId).update();
        return lookups;
    }

    private static boolean cyclic(Row start, Map<String, Row> byCode, Lookups lookups) {
        Set<Integer> seen = new HashSet<>();
        Row cursor = start;
        while (cursor != null) {
            if (!seen.add(cursor.number())) {
                return true;
            }
            String manager = upper(cursor.data().get("manager_code"));
            cursor = manager == null || lookups.managers().containsKey(manager) ? null : byCode.get(manager);
        }
        return false;
    }

    private Lookups lookups(UUID companyId, List<Row> rows) {
        String[] emails = rows.stream().map(r -> r.data().get("email")).filter(e -> e != null).map(e -> e.toLowerCase(Locale.ROOT)).toArray(String[]::new);
        String[] codes = rows.stream().flatMap(r -> java.util.stream.Stream.of(r.data().get("employee_code"), r.data().get("manager_code")))
                .filter(c -> c != null).map(c -> c.toUpperCase(Locale.ROOT)).toArray(String[]::new);
        Set<String> existingEmails = new HashSet<>(jdbc.sql("select lower(email) from payflow.employees where company_id = :c and lower(email) = any(:e)")
                .param("c", companyId).param("e", emails).query(String.class).list());
        Set<String> existingCodes = new HashSet<>();
        Map<String, UUID> managers = new HashMap<>();
        jdbc.sql("select upper(employee_code), id, employment_status from payflow.employees where company_id = :c and upper(employee_code) = any(:codes)")
                .param("c", companyId).param("codes", codes)
                .query((rs, n) -> {
                    existingCodes.add(rs.getString(1));
                    if (Set.of("ACTIVE", "ON_LEAVE", "NOTICE_PERIOD").contains(rs.getString(3))) {
                        managers.put(rs.getString(1), rs.getObject(2, UUID.class));
                    }
                    return null;
                }).list();
        LocalDate lastFinal = jdbc.sql("select max(period_end) from payflow.payroll_periods where company_id = :c and status = 'FINALIZED'")
                .param("c", companyId).query(LocalDate.class).optional().orElse(null);
        return new Lookups(existingEmails, existingCodes, managers, names(companyId, "departments", "name", true), names(companyId, "designations", "title", true),
                names(companyId, "locations", "name", false), lastFinal == null ? LocalDate.MIN : lastFinal.plusDays(1), clock.today(companyId),
                jdbc.sql("""
                        select min(v.effective_from) from payflow.salary_structure_versions v
                        join payflow.salary_structures s on s.company_id = v.company_id and s.id = v.structure_id
                        where v.company_id = :c and s.is_default and v.status in ('ACTIVE', 'RETIRED')
                        """).param("c", companyId).query(LocalDate.class).optional().orElse(null));
    }

    private Map<String, UUID> names(UUID companyId, String table, String label, boolean hasCode) {
        Map<String, UUID> map = new HashMap<>();
        String sql = "select id, " + label + (hasCode ? ", code" : ", null") + " from payflow." + table + " where company_id = :c and status = 'ACTIVE'";
        jdbc.sql(sql).param("c", companyId).query((rs, n) -> {
            UUID id = rs.getObject(1, UUID.class);
            map.put(rs.getString(2).trim().toLowerCase(Locale.ROOT), id);
            if (rs.getString(3) != null) {
                map.put(rs.getString(3).trim().toLowerCase(Locale.ROOT), id);
            }
            return null;
        }).list();
        return map;
    }

    private List<Row> rows(UUID companyId, UUID batchId) {
        return jdbc.sql("select id, row_number, data from payflow.employee_import_rows where company_id = :c and batch_id = :b order by row_number")
                .param("c", companyId).param("b", batchId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getInt(2), new LinkedHashMap<>(json.readValue(rs.getString(3), DATA))))
                .list();
    }

    private void lockOpen(UUID companyId, UUID batchId, long version) {
        record Head(String status, long version) {
        }
        Head head = jdbc.sql("""
                select case when status = 'PREVIEWED' and expires_at < now() then 'EXPIRED' else status end, version
                from payflow.employee_import_batches where company_id = :c and id = :b for update
                """).param("c", companyId).param("b", batchId).query((rs, n) -> new Head(rs.getString(1), rs.getLong(2))).optional()
                .orElseThrow(() -> ApiException.notFound("Import batch"));
        if (!"PREVIEWED".equals(head.status())) {
            throw ApiException.conflict("IMPORT_NOT_OPEN", "This import is " + head.status().toLowerCase(Locale.ROOT));
        }
        if (head.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The import changed since you loaded it; reload and try again");
        }
    }

    private static void name(List<FieldViolation> list, Map<String, String> d, String field) {
        String value = d.get(field);
        if (value == null) {
            list.add(new FieldViolation(field, "is required"));
        } else if (value.length() < 2 || value.length() > 50) {
            list.add(new FieldViolation(field, "must be 2 to 50 characters"));
        }
    }

    private static void reference(List<FieldViolation> list, Map<String, String> d, String field, Map<String, UUID> known) {
        String value = d.get(field);
        if (value != null && !known.containsKey(value.toLowerCase(Locale.ROOT))) {
            list.add(new FieldViolation(field, "does not match an active " + field));
        }
    }

    private static UUID ref(Map<String, UUID> known, String value) {
        return value == null ? null : known.get(value.toLowerCase(Locale.ROOT));
    }

    private static String upper(String value) {
        return value == null ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private static LocalDate date(String value) {
        if (value == null) {
            return null;
        }
        try {
            return value.contains("/") ? LocalDate.parse(value, DMY) : LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
