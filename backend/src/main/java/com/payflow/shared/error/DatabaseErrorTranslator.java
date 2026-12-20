package com.payflow.shared.error;

import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class DatabaseErrorTranslator {

    private static final Logger log = LoggerFactory.getLogger(DatabaseErrorTranslator.class);

    private static final Pattern RAISED = Pattern.compile("^(?:ERROR: )?([A-Z_]+): (.+?)(?:\\n.*)?$", Pattern.DOTALL);
    private static final Pattern CONSTRAINT = Pattern.compile("constraint \"([a-z0-9_]+)\"");

    private static final Map<String, String> UNIQUE_MESSAGES = Map.ofEntries(
            Map.entry("users_email_unique", "An account with this email already exists"),
            Map.entry("employees_company_email_unique", "An employee with this email already exists"),
            Map.entry("employees_company_code_unique", "An employee with this code already exists"),
            Map.entry("departments_company_name_unique", "A department with this name already exists"),
            Map.entry("departments_company_code_unique", "A department with this code already exists"),
            Map.entry("designations_company_title_unique", "A designation with this title already exists"),
            Map.entry("designations_company_code_unique", "A designation with this code already exists"),
            Map.entry("locations_company_name_unique", "A location with this name already exists"),
            Map.entry("job_levels_company_code_unique", "A job level with this code already exists"),
            Map.entry("holidays_unique", "A holiday already exists on this date"),
            Map.entry("work_schedules_company_name_unique", "A schedule with this name already exists"),
            Map.entry("memberships_company_user_unique", "This user is already a member of the company"),
            Map.entry("memberships_company_employee_unique", "This employee is already linked to another login"),
            Map.entry("bank_accounts_one_pending", "A bank account change is already awaiting verification"),
            Map.entry("invitations_pending_email_unique", "A pending invitation already exists for this email"),
            Map.entry("attendance_employee_date_unique", "Attendance already exists for this employee and date"),
            Map.entry("corrections_one_pending_per_day", "A correction request is already pending for this date"),
            Map.entry("leave_types_company_code_unique", "A leave type with this code already exists"),
            Map.entry("salary_components_company_code_unique", "A salary component with this code already exists"),
            Map.entry("salary_structures_company_code_unique", "A salary structure with this code already exists"),
            Map.entry("payroll_periods_company_code_unique", "A payroll period already exists for this month"),
            Map.entry("payroll_runs_one_regular", "A regular payroll run already exists for this period"),
            Map.entry("payment_batches_key_unique", "This payment batch was already submitted"));

    private static final Map<String, String> EXCLUSION_MESSAGES = Map.of(
            "salary_assignments_no_overlap", "Salary assignment overlaps an existing assignment",
            "employee_schedule_no_overlap", "Schedule assignment overlaps an existing assignment",
            "leave_requests_no_overlap", "Leave request overlaps an existing request",
            "leave_policy_no_active_overlap", "An active policy version already covers these dates",
            "payroll_periods_no_overlap", "Payroll period overlaps an existing period");

    public Optional<ApiException> translate(Throwable error) {
        SQLException sql = findSqlException(error);
        if (sql == null || sql.getSQLState() == null) {
            return Optional.empty();
        }
        String message = sql.getMessage() == null ? "" : sql.getMessage();
        String constraint = extractConstraint(message);
        log.info("Database rule violation sqlState={} constraint={}", sql.getSQLState(), constraint);
        return Optional.ofNullable(switch (sql.getSQLState()) {
            case "23505" -> ApiException.conflict("DUPLICATE", UNIQUE_MESSAGES.getOrDefault(constraint, "Record already exists"));
            case "23P01" -> ApiException.conflict("OVERLAP", EXCLUSION_MESSAGES.getOrDefault(constraint, "Record overlaps an existing record"));
            case "23503" -> ApiException.rule("INVALID_REFERENCE", "A referenced record does not exist in this company");
            case "23514" -> ApiException.rule("CONSTRAINT_VIOLATION", "The record violates rule " + (constraint == null ? "check" : constraint));
            case "42501" -> ApiException.notFound("Record");
            case "P0001" -> fromRaised(message);
            case "22023" -> ApiException.rule("INVALID_ARGUMENT", stripPrefix(message));
            case "P0002" -> ApiException.notFound("Record");
            default -> null;
        });
    }

    private ApiException fromRaised(String message) {
        Matcher matcher = RAISED.matcher(message.trim());
        if (!matcher.matches()) {
            return ApiException.rule("RULE_VIOLATION", "The operation is not allowed");
        }
        String reason = matcher.group(1);
        String detail = matcher.group(2).trim();
        if (reason.equals("FORBIDDEN")) {
            return ApiException.forbidden(reason, detail);
        }
        if (reason.equals("IMMUTABLE_RECORD") || reason.equals("INVALID_TRANSITION") || reason.equals("PERIOD_LOCKED")) {
            return ApiException.conflict(reason, capitalize(detail));
        }
        return ApiException.rule(reason, capitalize(detail));
    }

    private static String stripPrefix(String message) {
        Matcher matcher = RAISED.matcher(message.trim());
        return matcher.matches() ? capitalize(matcher.group(2).trim()) : "Invalid argument";
    }

    private static String capitalize(String text) {
        if (text.isEmpty()) {
            return text;
        }
        return text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
    }

    private static String extractConstraint(String message) {
        Matcher matcher = CONSTRAINT.matcher(message);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static SQLException findSqlException(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 12) {
            if (current instanceof SQLException sql) {
                SQLException next = sql.getNextException();
                return next != null && next.getSQLState() != null ? next : sql;
            }
            current = current.getCause();
            depth++;
        }
        return null;
    }
}
