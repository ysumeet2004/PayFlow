package com.payflow.attendance;

import com.payflow.attendance.WorkCalendar.Day;
import com.payflow.employee.importing.ImportFileParser;
import com.payflow.shared.api.FieldViolation;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.time.PeriodGuard;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AttendanceImportService {

    public static final List<String> COLUMNS = List.of("employee_code", "work_date", "status", "clock_in", "clock_out", "note");
    private static final List<String> SAMPLE = List.of("EMP-00001", "2026-05-04", "PRESENT", "09:30", "18:15", "");
    private static final Set<String> STATUSES = Set.of("PRESENT", "ABSENT", "HALF_DAY", "HOLIDAY", "WEEKEND");
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/uuuu");

    public record Row(int rowNumber, Map<String, String> data, List<FieldViolation> errors, boolean valid) {
    }

    public record Result(int receivedCount, int validCount, int invalidCount, Integer appliedCount, List<Row> rows) {
    }

    private record Prepared(Row row, UUID employeeId, LocalDate date, String status, OffsetDateTime in, OffsetDateTime out) {
    }

    private final JdbcClient jdbc;
    private final ImportFileParser parser;
    private final WorkCalendar calendar;
    private final AttendanceService attendance;
    private final PeriodGuard periods;

    public AttendanceImportService(JdbcClient jdbc, ImportFileParser parser, WorkCalendar calendar, AttendanceService attendance,
            PeriodGuard periods) {
        this.jdbc = jdbc;
        this.parser = parser;
        this.calendar = calendar;
        this.attendance = attendance;
        this.periods = periods;
    }

    public byte[] template(ImportFileParser.Format format) {
        return parser.template(format, COLUMNS, SAMPLE);
    }

    @Transactional(readOnly = true)
    public Result preview(AuthPrincipal principal, String fileName, byte[] bytes) {
        List<Prepared> prepared = prepare(principal, fileName, bytes);
        return result(prepared, null);
    }

    @Transactional
    public Result confirm(AuthPrincipal principal, String fileName, byte[] bytes, boolean skipInvalid) {
        List<Prepared> prepared = prepare(principal, fileName, bytes);
        long invalid = prepared.stream().filter(p -> !p.row().valid()).count();
        if (invalid > 0 && !skipInvalid) {
            throw ApiException.rule("IMPORT_HAS_ERRORS", invalid + " rows have errors; fix them or confirm with skipInvalid");
        }
        int applied = 0;
        for (Prepared p : prepared) {
            if (p.row().valid()) {
                attendance.write(principal.companyId(), principal.userId(), p.employeeId(), p.date(), p.status(), p.in(), p.out(),
                        p.row().data().get("note"), "IMPORT", null);
                applied++;
            }
        }
        return result(prepared, applied);
    }

    private List<Prepared> prepare(AuthPrincipal principal, String fileName, byte[] bytes) {
        UUID companyId = principal.companyId();
        List<Map<String, String>> rows = parser.parse(fileName, bytes, COLUMNS, List.of("employee_code", "work_date", "status")).rows();
        if (rows.isEmpty()) {
            throw ApiException.validation("file", "has no data rows");
        }
        Map<String, UUID> employees = new HashMap<>();
        jdbc.sql("select upper(employee_code), id from payflow.employees where company_id = :c and employment_status <> 'PENDING_REVIEW'")
                .param("c", companyId).query((rs, n) -> employees.put(rs.getString(1), rs.getObject(2, UUID.class))).list();
        Map<String, Integer> seen = new HashMap<>();
        List<Prepared> out = new ArrayList<>();
        int number = 1;
        for (Map<String, String> data : rows) {
            List<FieldViolation> errors = new ArrayList<>();
            String code = data.get("employee_code") == null ? null : data.get("employee_code").trim().toUpperCase(Locale.ROOT);
            UUID employeeId = code == null ? null : employees.get(code);
            if (employeeId == null) {
                errors.add(new FieldViolation("employee_code", code == null ? "is required" : "does not match an approved employee"));
            } else if (employeeId.equals(principal.employeeId())) {
                errors.add(new FieldViolation("employee_code", "your own attendance is changed through a correction request"));
            }
            LocalDate date = date(data.get("work_date"));
            if (date == null) {
                errors.add(new FieldViolation("work_date", "must be YYYY-MM-DD or DD/MM/YYYY"));
            }
            String status = data.get("status") == null ? null : data.get("status").trim().toUpperCase(Locale.ROOT).replace(' ', '_');
            if (status == null || !STATUSES.contains(status)) {
                errors.add(new FieldViolation("status", "must be PRESENT, ABSENT, HALF_DAY, HOLIDAY or WEEKEND"));
            }
            LocalTime inTime = time(data.get("clock_in"), "clock_in", errors);
            LocalTime outTime = time(data.get("clock_out"), "clock_out", errors);
            OffsetDateTime in = null;
            OffsetDateTime outAt = null;
            if (employeeId != null && date != null) {
                Integer first = seen.putIfAbsent(employeeId + ":" + date, number);
                if (first != null) {
                    errors.add(new FieldViolation("work_date", "duplicates row " + first));
                }
                Day day = calendar.day(companyId, employeeId, date);
                if (!day.employed()) {
                    errors.add(new FieldViolation("work_date", "is outside the employee's employment dates"));
                }
                if (date.isAfter(calendar.today(companyId, employeeId))) {
                    errors.add(new FieldViolation("work_date", "cannot be in the future"));
                }
                periods.lockedPeriod(companyId, date, date)
                        .ifPresent(p -> errors.add(new FieldViolation("work_date", "payroll period " + p + " is locked")));
                attendance.find(companyId, employeeId, date).ifPresent(r -> {
                    if ("LEAVE".equals(r.source())) {
                        errors.add(new FieldViolation("work_date", "is approved leave"));
                    } else if ("CORRECTION".equals(r.source())) {
                        errors.add(new FieldViolation("work_date", "was set by an approved correction; edit it individually"));
                    }
                });
                in = inTime == null ? null : date.atTime(inTime).atZone(day.schedule().zone()).toOffsetDateTime();
                outAt = outTime == null ? null : date.atTime(outTime).atZone(day.schedule().zone()).toOffsetDateTime();
                if (outAt != null && in != null && outAt.isBefore(in)) {
                    outAt = outAt.plusDays(1);
                }
                if (status != null && STATUSES.contains(status)) {
                    try {
                        AttendanceService.validateClocks(status, in, outAt, date, day);
                    } catch (ApiException e) {
                        e.violations().forEach(v -> errors.add(new FieldViolation(v.field().equals("clockOutAt") ? "clock_out" : "clock_in", v.message())));
                    }
                }
            }
            out.add(new Prepared(new Row(number++, data, errors, errors.isEmpty()), employeeId, date, status, in, outAt));
        }
        return out;
    }

    private static Result result(List<Prepared> prepared, Integer applied) {
        List<Row> rows = prepared.stream().map(Prepared::row).toList();
        int valid = (int) rows.stream().filter(Row::valid).count();
        return new Result(rows.size(), valid, rows.size() - valid, applied, rows);
    }

    private static LocalTime time(String value, String field, List<FieldViolation> errors) {
        if (value == null) {
            return null;
        }
        try {
            return LocalTime.parse(value.length() == 4 ? "0" + value : value);
        } catch (DateTimeParseException e) {
            errors.add(new FieldViolation(field, "must be HH:mm"));
            return null;
        }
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
