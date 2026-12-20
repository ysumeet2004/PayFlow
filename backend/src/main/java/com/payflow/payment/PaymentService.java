package com.payflow.payment;

import com.payflow.audit.AuditService;
import com.payflow.employee.BankAccountService;
import com.payflow.employee.importing.ImportFileParser;
import com.payflow.payslip.PayslipService;
import com.payflow.shared.event.Notify;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.api.FieldViolation;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.time.CompanyClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentService {

    public record BatchView(UUID id, UUID runId, String periodCode, String status, String currency, BigDecimal totalAmount, int transactionCount,
            BigDecimal paidAmount, int paidCount, int failedCount, int pendingCount, String idempotencyKey, boolean hasBankFile, UUID createdBy,
            UUID authorizedBy, OffsetDateTime authorizedAt, String authorizationComment, OffsetDateTime completedAt, OffsetDateTime createdAt,
            long version) {
    }

    public record TransactionView(UUID id, UUID batchId, UUID employeeId, String employeeCode, String employeeName, int attemptNo,
            UUID previousAttemptId, String method, BigDecimal amount, String currency, String status, String bankLast4, String reference,
            OffsetDateTime paidAt, String failureReason, boolean latest, long version) {
    }

    public record Outcome(String status, String reference, LocalDate paidOn, String failureReason, Long version) {
    }

    public record ReconciliationResult(int applied) {
    }

    public record BankFile(String fileName, byte[] content) {
    }

    private static final List<String> RECON_COLUMNS = List.of("transaction_id", "status", "reference", "paid_date", "failure_reason");
    private static final Set<String> METHODS = Set.of("BANK_TRANSFER", "CASH", "CHEQUE", "OTHER");
    private static final String BATCH_SELECT = """
            select b.*, p.code as period_code,
                   coalesce(sum(t.amount) filter (where t.status = 'PAID'), 0) as paid_amount,
                   count(*) filter (where t.status = 'PAID') as paid_count,
                   count(*) filter (where t.status = 'FAILED' and t.latest) as failed_count,
                   count(*) filter (where t.status in ('PENDING', 'PROCESSING')) as pending_count,
                   coalesce(bool_or(t.method = 'BANK_TRANSFER' and t.status in ('PENDING', 'PROCESSING')), false)
                       and b.status in ('AUTHORIZED', 'PROCESSING', 'PARTIALLY_FAILED') as has_bank_file
            from payflow.payment_batches b
            join payflow.payroll_runs r on r.company_id = b.company_id and r.id = b.run_id
            join payflow.payroll_periods p on p.company_id = r.company_id and p.id = r.period_id
            left join (select x.*, not exists (select 1 from payflow.payment_transactions y where y.company_id = x.company_id
                         and y.previous_attempt_id = x.id) as latest
                       from payflow.payment_transactions x) t on t.company_id = b.company_id and t.batch_id = b.id
            """;
    private static final String TX_SELECT = """
            select t.*, e.employee_code, e.first_name || ' ' || e.last_name as employee_name,
                   not exists (select 1 from payflow.payment_transactions y where y.company_id = t.company_id and y.previous_attempt_id = t.id) as latest
            from payflow.payment_transactions t join payflow.employees e on e.company_id = t.company_id and e.id = t.employee_id
            """;

    private final JdbcClient jdbc;
    private final BankAccountService banks;
    private final PayslipService payslips;
    private final ImportFileParser parser;
    private final AuditService audit;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final CompanyClock clock;

    public PaymentService(JdbcClient jdbc, BankAccountService banks, PayslipService payslips, ImportFileParser parser, AuditService audit,
            CompanyClock clock, org.springframework.context.ApplicationEventPublisher events) {
        this.clock = clock;
        this.jdbc = jdbc;
        this.banks = banks;
        this.payslips = payslips;
        this.parser = parser;
        this.audit = audit;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public List<BatchView> list(UUID companyId, UUID runId) {
        return jdbc.sql(BATCH_SELECT + " where b.company_id = :c and (cast(:r as uuid) is null or b.run_id = :r) group by b.id, p.code order by b.created_at desc")
                .param("c", companyId).param("r", runId).query(this::batch).list();
    }

    @Transactional(readOnly = true)
    public BatchView get(UUID companyId, UUID id) {
        return jdbc.sql(BATCH_SELECT + " where b.company_id = :c and b.id = :id group by b.id, p.code").param("c", companyId).param("id", id)
                .query(this::batch).optional().orElseThrow(() -> ApiException.notFound("Payment batch"));
    }

    @Transactional(readOnly = true)
    public List<TransactionView> transactions(UUID companyId, UUID batchId) {
        get(companyId, batchId);
        return jdbc.sql(TX_SELECT + " where t.company_id = :c and t.batch_id = :b order by e.employee_code, t.attempt_no")
                .param("c", companyId).param("b", batchId).query(this::tx).list();
    }

    @Transactional
    public BatchView create(AuthPrincipal principal, UUID runId, String idempotencyKey, String defaultMethod, Map<UUID, String> methods) {
        UUID companyId = principal.companyId();
        if (idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 100) {
            throw ApiException.validation("idempotencyKey", "must be 8 to 100 characters");
        }
        var existing = jdbc.sql("select id, run_id from payflow.payment_batches where company_id = :c and idempotency_key = :k")
                .param("c", companyId).param("k", idempotencyKey)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional();
        if (existing.isPresent()) {
            if (!existing.get()[1].equals(runId)) {
                throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "This idempotency key was used for another payroll run");
            }
            return get(companyId, existing.get()[0]);
        }
        String method = defaultMethod == null ? "BANK_TRANSFER" : defaultMethod;
        if (!METHODS.contains(method) || (methods != null && !METHODS.containsAll(methods.values()))) {
            throw ApiException.validation("method", "must be one of " + METHODS);
        }
        jdbc.sql("select 1 from payflow.payroll_runs where company_id = :c and id = :r for update").param("c", companyId).param("r", runId)
                .query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("Payroll run"));
        record Run(String status, String currency) {
        }
        Run run = jdbc.sql("select status, currency from payflow.payroll_runs where company_id = :c and id = :r").param("c", companyId)
                .param("r", runId).query((rs, n) -> new Run(rs.getString(1), rs.getString(2))).single();
        if (!"FINALIZED".equals(run.status())) {
            throw ApiException.rule("RUN_NOT_FINALIZED", "Payments are made only for finalized payroll");
        }
        boolean active = jdbc.sql("select exists (select 1 from payflow.payment_batches where company_id = :c and run_id = :r and status <> 'CANCELLED')")
                .param("c", companyId).param("r", runId).query(Boolean.class).single();
        if (active) {
            throw ApiException.conflict("BATCH_EXISTS", "This payroll run already has a payment batch");
        }
        record Result(UUID id, UUID employeeId, BigDecimal net) {
        }
        List<Result> results = jdbc.sql("""
                select id, employee_id, net_pay from payflow.payroll_results where company_id = :c and run_id = :r and is_current and net_pay > 0
                order by employee_id
                """).param("c", companyId).param("r", runId)
                .query((rs, n) -> new Result(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBigDecimal(3))).list();
        BigDecimal total = results.stream().map(Result::net).reduce(BigDecimal.ZERO, BigDecimal::add);
        UUID batchId = jdbc.sql("""
                insert into payflow.payment_batches (company_id, run_id, currency, total_amount, transaction_count, idempotency_key, created_by)
                values (:c, :r, :cur, :t, :n, :k, :u) returning id
                """).param("c", companyId).param("r", runId).param("cur", run.currency()).param("t", total).param("n", results.size())
                .param("k", idempotencyKey).param("u", principal.userId()).query(UUID.class).single();
        for (Result r : results) {
            String m = methods != null && methods.containsKey(r.employeeId()) ? methods.get(r.employeeId()) : method;
            insertAttempt(companyId, batchId, r.id(), r.employeeId(), 1, null, m, r.net(), run.currency(), principal.userId());
        }
        audit.record("PAYMENT_BATCH_CREATED", "PAYMENT_BATCH", batchId, null,
                Map.of("runId", runId.toString(), "total", total.toPlainString(), "count", results.size()));
        return get(companyId, batchId);
    }

    @Transactional
    public BatchView authorize(AuthPrincipal principal, UUID id, String comment, long version) {
        UUID companyId = principal.companyId();
        BatchView batch = locked(companyId, id, version);
        if (!"DRAFT".equals(batch.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only draft batches can be authorized");
        }
        boolean separation = jdbc.sql("""
                select coalesce(s.separation_of_duties, true) from payflow.payroll_runs r
                left join payflow.payroll_settings_versions s on s.company_id = r.company_id and s.id = r.settings_version_id
                where r.company_id = :c and r.id = :r
                """).param("c", companyId).param("r", batch.runId()).query(Boolean.class).single();
        if (separation && principal.userId().equals(batch.createdBy())) {
            throw ApiException.forbidden("SEPARATION_OF_DUTIES", "The person who created the batch cannot authorize it");
        }
        jdbc.sql("""
                update payflow.payment_batches set status = 'AUTHORIZED', authorized_by = :u, authorized_at = now(), authorization_comment = :m,
                    version = version + 1
                where company_id = :c and id = :id
                """).param("u", principal.userId()).param("m", comment == null || comment.isBlank() ? null : comment.trim())
                .param("c", companyId).param("id", id).update();
        failChangedAccounts(companyId, id, principal.userId());
        audit.record("PAYMENT_BATCH_AUTHORIZED", "PAYMENT_BATCH", id);
        if (batch.pendingCount() == 0) {
            settle(companyId, id);
        }
        return get(companyId, id);
    }

    @Transactional
    public BatchView cancel(AuthPrincipal principal, UUID id, String reason, long version) {
        UUID companyId = principal.companyId();
        BatchView batch = locked(companyId, id, version);
        if (!"DRAFT".equals(batch.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only draft batches can be cancelled");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.validation("reason", "is required");
        }
        jdbc.sql("""
                update payflow.payment_transactions set status = 'FAILED', failure_reason = 'BATCH_CANCELLED', recorded_by = :u, version = version + 1
                where company_id = :c and batch_id = :b and status = 'PENDING'
                """).param("u", principal.userId()).param("c", companyId).param("b", id).update();
        jdbc.sql("update payflow.payment_batches set status = 'CANCELLED', version = version + 1 where company_id = :c and id = :id")
                .param("c", companyId).param("id", id).update();
        audit.record("PAYMENT_BATCH_CANCELLED", "PAYMENT_BATCH", id, null, Map.of("reason", reason.trim()));
        return get(companyId, id);
    }

    @Transactional
    public TransactionView record(AuthPrincipal principal, UUID txId, Outcome outcome) {
        UUID companyId = principal.companyId();
        TransactionView tx = lockedTx(companyId, txId);
        if (outcome.version() == null || tx.version() != outcome.version()) {
            throw ApiException.conflict("STALE_UPDATE", "The payment changed; reload and try again");
        }
        BatchView batch = lockedBatchFor(companyId, tx.batchId());
        assertNotSelf(principal, tx);
        List<FieldViolation> errors = validate(companyId, tx, batch, outcome);
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors.get(0).field(), errors.get(0).message());
        }
        apply(principal, tx, outcome);
        settle(companyId, tx.batchId());
        return lockedTx(companyId, txId);
    }

    @Transactional
    public ReconciliationResult reconcile(AuthPrincipal principal, UUID batchId, String fileName, byte[] bytes) {
        UUID companyId = principal.companyId();
        BatchView batch = lockedBatchFor(companyId, batchId);
        ImportFileParser.Parsed parsed = parser.parse(fileName, bytes, RECON_COLUMNS, List.of("transaction_id", "status"));
        List<FieldViolation> errors = new ArrayList<>();
        List<Map.Entry<TransactionView, Outcome>> valid = new ArrayList<>();
        Set<UUID> seen = new java.util.HashSet<>();
        int row = 1;
        for (Map<String, String> r : parsed.rows()) {
            row++;
            String prefix = "row " + row + ".";
            UUID txId;
            try {
                txId = UUID.fromString(r.getOrDefault("transaction_id", "").trim());
            } catch (IllegalArgumentException e) {
                errors.add(new FieldViolation(prefix + "transaction_id", "is not a valid id"));
                continue;
            }
            if (!seen.add(txId)) {
                errors.add(new FieldViolation(prefix + "transaction_id", "appears more than once"));
                continue;
            }
            var tx = jdbc.sql(TX_SELECT + " where t.company_id = :c and t.id = :id and t.batch_id = :b for update of t").param("c", companyId)
                    .param("id", txId).param("b", batchId).query(this::tx).optional();
            if (tx.isEmpty()) {
                errors.add(new FieldViolation(prefix + "transaction_id", "is not in this batch"));
                continue;
            }
            LocalDate paidOn = null;
            String date = r.getOrDefault("paid_date", "").trim();
            if (!date.isEmpty()) {
                try {
                    paidOn = LocalDate.parse(date);
                } catch (java.time.format.DateTimeParseException e) {
                    errors.add(new FieldViolation(prefix + "paid_date", "must be YYYY-MM-DD"));
                    continue;
                }
            }
            Outcome outcome = new Outcome(r.getOrDefault("status", "").trim().toUpperCase(Locale.ROOT), r.get("reference"), paidOn,
                    r.get("failure_reason"), tx.get().version());
            List<FieldViolation> rowErrors = validate(companyId, tx.get(), batch, outcome);
            if (tx.get().employeeId().equals(principal.employeeId())) {
                rowErrors = List.of(new FieldViolation("transaction_id", "is your own payment; someone else records it"));
            }
            rowErrors.forEach(e -> errors.add(new FieldViolation(prefix + e.field(), e.message())));
            if (rowErrors.isEmpty()) {
                valid.add(Map.entry(tx.get(), outcome));
            }
        }
        if (parsed.rows().isEmpty()) {
            errors.add(new FieldViolation("file", "has no rows"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        valid.forEach(e -> apply(principal, e.getKey(), e.getValue()));
        settle(companyId, batchId);
        audit.record("PAYMENT_BATCH_RECONCILED", "PAYMENT_BATCH", batchId, null, Map.of("rows", valid.size()));
        return new ReconciliationResult(valid.size());
    }

    @Transactional
    public TransactionView retry(AuthPrincipal principal, UUID txId, String method, long version) {
        UUID companyId = principal.companyId();
        TransactionView tx = lockedTx(companyId, txId);
        if (tx.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The payment changed; reload and try again");
        }
        assertNotSelf(principal, tx);
        BatchView batch = lockedBatchFor(companyId, tx.batchId());
        if (!Set.of("AUTHORIZED", "PROCESSING", "PARTIALLY_FAILED").contains(batch.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Payments of a " + batch.status().toLowerCase() + " batch cannot be retried");
        }
        if (!"FAILED".equals(tx.status()) || !tx.latest()) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only the latest failed attempt can be retried");
        }
        String m = method == null ? tx.method() : method;
        if (!METHODS.contains(m)) {
            throw ApiException.validation("method", "must be one of " + METHODS);
        }
        UUID resultId = jdbc.sql("select result_id from payflow.payment_transactions where company_id = :c and id = :id")
                .param("c", companyId).param("id", txId).query(UUID.class).single();
        UUID newId = insertAttempt(companyId, tx.batchId(), resultId, tx.employeeId(), tx.attemptNo() + 1, txId, m, tx.amount(), tx.currency(),
                principal.userId());
        TransactionView created = lockedTx(companyId, newId);
        if ("FAILED".equals(created.status())) {
            throw ApiException.rule("NO_VERIFIED_BANK_ACCOUNT", "The employee still has no verified bank account; choose another method");
        }
        jdbc.sql("update payflow.payment_batches set status = 'PROCESSING', completed_at = null, version = version + 1 where company_id = :c and id = :id")
                .param("c", companyId).param("id", tx.batchId()).update();
        audit.record("PAYMENT_RETRIED", "PAYMENT_BATCH", tx.batchId(), null, Map.of("previousAttemptId", txId.toString(), "method", m));
        return created;
    }

    @Transactional
    public BankFile bankFile(UUID companyId, UUID batchId) {
        BatchView batch = get(companyId, batchId);
        if (!Set.of("AUTHORIZED", "PROCESSING", "PARTIALLY_FAILED").contains(batch.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "A bank file is available only for authorized batches with pending transfers");
        }
        record Row(UUID txId, UUID employeeId, String code, String holder, String bankCode, BigDecimal amount, String currency) {
        }
        List<Row> rows = jdbc.sql("""
                select t.id, t.employee_id, e.employee_code, a.account_holder_name, a.bank_code, t.amount, t.currency
                from payflow.payment_transactions t
                join payflow.employees e on e.company_id = t.company_id and e.id = t.employee_id
                join payflow.employee_bank_accounts a on a.company_id = t.company_id and a.id = t.bank_account_id and a.status = 'VERIFIED'
                where t.company_id = :c and t.batch_id = :b and t.method = 'BANK_TRANSFER' and t.status in ('PENDING', 'PROCESSING')
                order by e.employee_code
                """).param("c", companyId).param("b", batchId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBigDecimal(6), rs.getString(7)))
                .list();
        if (rows.isEmpty()) {
            throw ApiException.conflict("NO_PENDING_TRANSFERS", "There are no pending bank transfers in this batch");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (CSVPrinter printer = new CSVPrinter(new OutputStreamWriter(out, StandardCharsets.UTF_8),
                CSVFormat.DEFAULT.builder().setHeader("transaction_id", "employee_code", "account_holder", "account_number", "bank_code", "amount",
                        "currency", "narration").get())) {
            for (Row r : rows) {
                String account = banks.revealForPayment(companyId, r.employeeId(), "BANK_FILE", batchId);
                printer.printRecord(r.txId(), safe(r.code()), safe(r.holder()), safe(account), safe(r.bankCode()), r.amount().toPlainString(),
                        r.currency(), "SALARY " + safe(r.code()));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        audit.record("BANK_FILE_DOWNLOADED", "PAYMENT_BATCH", batchId, null, Map.of("rows", rows.size()));
        return new BankFile("bank-file-" + batch.periodCode() + "-" + batchId.toString().substring(0, 8) + "-" + clock.today(companyId) + ".csv",
                out.toByteArray());
    }

    private static void assertNotSelf(AuthPrincipal principal, TransactionView tx) {
        if (tx.employeeId().equals(principal.employeeId())) {
            throw ApiException.forbidden("SELF_ACTION_FORBIDDEN", "Your own salary payment is handled by someone else");
        }
    }

    private List<FieldViolation> validate(UUID companyId, TransactionView tx, BatchView batch, Outcome o) {
        List<FieldViolation> errors = new ArrayList<>();
        if (!Set.of("AUTHORIZED", "PROCESSING", "PARTIALLY_FAILED", "COMPLETED").contains(batch.status())) {
            errors.add(new FieldViolation("batch", "must be authorized before recording outcomes"));
            return errors;
        }
        if (!Set.of("PENDING", "PROCESSING").contains(tx.status())) {
            errors.add(new FieldViolation("status", "this payment was already " + tx.status().toLowerCase()));
            return errors;
        }
        if (!Set.of("PAID", "FAILED", "PROCESSING").contains(o.status())) {
            errors.add(new FieldViolation("status", "must be PAID, FAILED or PROCESSING"));
        }
        if ("PAID".equals(o.status()) && Set.of("BANK_TRANSFER", "CHEQUE").contains(tx.method()) && blank(o.reference())) {
            errors.add(new FieldViolation("reference", "is required for " + tx.method().toLowerCase().replace('_', ' ')));
        }
        if ("FAILED".equals(o.status()) && blank(o.failureReason())) {
            errors.add(new FieldViolation("failureReason", "is required"));
        }
        if (o.paidOn() != null && o.paidOn().isAfter(clock.today(companyId))) {
            errors.add(new FieldViolation("paidOn", "cannot be in the future"));
        }
        if (o.reference() != null && o.reference().length() > 100) {
            errors.add(new FieldViolation("reference", "must be at most 100 characters"));
        }
        return errors;
    }

    private void apply(AuthPrincipal principal, TransactionView tx, Outcome o) {
        UUID companyId = principal.companyId();
        jdbc.sql("""
                update payflow.payment_transactions set status = :s, reference = coalesce(:ref, reference),
                    paid_at = case when :s = 'PAID' then coalesce(cast(:paid as timestamptz), now()) end,
                    failure_reason = case when :s = 'FAILED' then :reason end, recorded_by = :u, version = version + 1
                where company_id = :c and id = :id
                """).param("s", o.status()).param("ref", blank(o.reference()) ? null : o.reference().trim())
                .param("paid", o.paidOn() == null ? null : o.paidOn().atStartOfDay(clock.zone(companyId)).toOffsetDateTime())
                .param("reason", blank(o.failureReason()) ? null : o.failureReason().trim()).param("u", principal.userId())
                .param("c", companyId).param("id", tx.id()).update();
        audit.record("PAYMENT_" + o.status(), "PAYMENT_BATCH", tx.batchId(), null,
                Map.of("transactionId", tx.id().toString(), "employeeId", tx.employeeId().toString()));
        if ("FAILED".equals(o.status())) {
            events.publishEvent(Notify.employee(companyId, tx.employeeId(), "PAYMENT_FAILED", "Salary payment did not go through",
                    "Your salary payment could not be completed. The payroll team will retry it; check that your bank details are current.",
                    "PAYMENT_BATCH", tx.batchId()));
        }
        if ("PAID".equals(o.status())) {
            record Run(UUID runId, String publishOn) {
            }
            Run run = jdbc.sql("""
                    select b.run_id, coalesce(s.publish_payslips_on, 'FINALIZATION') from payflow.payment_batches b
                    join payflow.payroll_runs r on r.company_id = b.company_id and r.id = b.run_id
                    left join payflow.payroll_settings_versions s on s.company_id = r.company_id and s.id = r.settings_version_id
                    where b.company_id = :c and b.id = :b
                    """).param("c", companyId).param("b", tx.batchId()).query((rs, n) -> new Run(rs.getObject(1, UUID.class), rs.getString(2))).single();
            if ("PAYMENT_COMPLETION".equals(run.publishOn())) {
                payslips.publishFor(companyId, principal.userId(), run.runId(), tx.employeeId());
            }
        }
    }

    private void settle(UUID companyId, UUID batchId) {
        record Counts(int open, int failed, int done) {
        }
        Counts counts = jdbc.sql("""
                select count(*) filter (where t.status in ('PENDING', 'PROCESSING')),
                       count(*) filter (where t.status = 'FAILED' and not exists (select 1 from payflow.payment_transactions y
                                        where y.company_id = t.company_id and y.previous_attempt_id = t.id)),
                       count(*) filter (where t.status in ('PAID', 'FAILED'))
                from payflow.payment_transactions t where t.company_id = :c and t.batch_id = :b
                """).param("c", companyId).param("b", batchId).query((rs, n) -> new Counts(rs.getInt(1), rs.getInt(2), rs.getInt(3))).single();
        String status;
        if (counts.open() > 0) {
            status = counts.done() > 0 ? "PROCESSING" : null;
        } else {
            status = counts.failed() > 0 ? "PARTIALLY_FAILED" : "COMPLETED";
        }
        if (status == null) {
            return;
        }
        jdbc.sql("""
                update payflow.payment_batches set status = :s,
                    completed_at = case when :s in ('COMPLETED', 'PARTIALLY_FAILED') then coalesce(completed_at, now()) end, version = version + 1
                where company_id = :c and id = :b and status in ('AUTHORIZED', 'PROCESSING', 'PARTIALLY_FAILED', 'COMPLETED') and status <> :s
                """).param("s", status).param("c", companyId).param("b", batchId).update();
    }

    private UUID insertAttempt(UUID companyId, UUID batchId, UUID resultId, UUID employeeId, int attempt, UUID previous, String method,
            BigDecimal amount, String currency, UUID actor) {
        record Bank(UUID id, String last4) {
        }
        Bank bank = "BANK_TRANSFER".equals(method) ? jdbc.sql("""
                select id, account_number_last4 from payflow.employee_bank_accounts where company_id = :c and employee_id = :e and status = 'VERIFIED'
                """).param("c", companyId).param("e", employeeId).query((rs, n) -> new Bank(rs.getObject(1, UUID.class), rs.getString(2)))
                .optional().orElse(null) : null;
        boolean missing = "BANK_TRANSFER".equals(method) && bank == null;
        return jdbc.sql("""
                insert into payflow.payment_transactions (company_id, batch_id, result_id, employee_id, attempt_no, previous_attempt_id, method,
                    amount, currency, status, bank_account_id, bank_last4, failure_reason, recorded_by)
                values (:c, :b, :r, :e, :n, :prev, :m, :a, :cur, :s, :bank, :last4, :reason, :u) returning id
                """).param("c", companyId).param("b", batchId).param("r", resultId).param("e", employeeId).param("n", attempt)
                .param("prev", previous).param("m", method).param("a", amount).param("cur", currency).param("s", missing ? "FAILED" : "PENDING")
                .param("bank", bank == null ? null : bank.id()).param("last4", bank == null ? null : bank.last4())
                .param("reason", missing ? "MISSING_BANK_DETAILS" : null).param("u", actor).query(UUID.class).single();
    }

    private void failChangedAccounts(UUID companyId, UUID batchId, UUID actor) {
        int changed = jdbc.sql("""
                update payflow.payment_transactions t set status = 'FAILED', failure_reason = 'ACCOUNT_CHANGED', recorded_by = :u, version = t.version + 1
                where t.company_id = :c and t.batch_id = :b and t.method = 'BANK_TRANSFER' and t.status = 'PENDING'
                  and not exists (select 1 from payflow.employee_bank_accounts a where a.company_id = t.company_id and a.id = t.bank_account_id
                                  and a.status = 'VERIFIED')
                """).param("u", actor).param("c", companyId).param("b", batchId).update();
        if (changed > 0) {
            audit.record("PAYMENT_ACCOUNT_CHANGED", "PAYMENT_BATCH", batchId, null, Map.of("transactions", changed));
        }
    }

    private BatchView locked(UUID companyId, UUID id, long version) {
        BatchView batch = lockedBatchFor(companyId, id);
        if (batch.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The payment batch changed; reload and try again");
        }
        return batch;
    }

    private BatchView lockedBatchFor(UUID companyId, UUID id) {
        jdbc.sql("select 1 from payflow.payment_batches where company_id = :c and id = :id for update").param("c", companyId).param("id", id)
                .query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("Payment batch"));
        return get(companyId, id);
    }

    private TransactionView lockedTx(UUID companyId, UUID id) {
        return jdbc.sql(TX_SELECT + " where t.company_id = :c and t.id = :id for update of t").param("c", companyId).param("id", id)
                .query(this::tx).optional().orElseThrow(() -> ApiException.notFound("Payment"));
    }

    private static String safe(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private BatchView batch(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new BatchView(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class), rs.getString("period_code"), rs.getString("status"),
                rs.getString("currency"), rs.getBigDecimal("total_amount"), rs.getInt("transaction_count"), rs.getBigDecimal("paid_amount"),
                rs.getInt("paid_count"), rs.getInt("failed_count"), rs.getInt("pending_count"), rs.getString("idempotency_key"),
                rs.getBoolean("has_bank_file"), rs.getObject("created_by", UUID.class), rs.getObject("authorized_by", UUID.class),
                rs.getObject("authorized_at", OffsetDateTime.class), rs.getString("authorization_comment"),
                rs.getObject("completed_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class), rs.getLong("version"));
    }

    private TransactionView tx(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new TransactionView(rs.getObject("id", UUID.class), rs.getObject("batch_id", UUID.class), rs.getObject("employee_id", UUID.class),
                rs.getString("employee_code"), rs.getString("employee_name"), rs.getInt("attempt_no"), rs.getObject("previous_attempt_id", UUID.class),
                rs.getString("method"), rs.getBigDecimal("amount"), rs.getString("currency"), rs.getString("status"), rs.getString("bank_last4"),
                rs.getString("reference"), rs.getObject("paid_at", OffsetDateTime.class), rs.getString("failure_reason"), rs.getBoolean("latest"),
                rs.getLong("version"));
    }
}
