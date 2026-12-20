package com.payflow.platform;

import com.payflow.audit.AuditService;
import com.payflow.shared.crypto.DataCipher;
import com.payflow.shared.db.DbContext;
import com.payflow.shared.db.DbContextHolder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DataKeyRotationService {

    public record KeyUsage(String keyId, boolean current, boolean configured, long bankAccounts, long taxIds) {
    }

    public record Status(String currentKeyId, List<String> configuredKeyIds, List<KeyUsage> usage, long pending, long unreadable) {
    }

    public record CompanyResult(UUID companyId, String displayName, int bankAccounts, int taxIds, String error) {
    }

    public record Result(String currentKeyId, int companies, int bankAccounts, int taxIds, List<CompanyResult> failures, Status after) {
    }

    private static final Logger log = LoggerFactory.getLogger(DataKeyRotationService.class);
    private static final int BATCH = 200;
    private static final int SCAN_THREADS = 4;

    private final JdbcClient jdbc;
    private final DataCipher cipher;
    private final PlatformService platform;
    private final AuditService audit;
    private final TransactionTemplate tx;

    public DataKeyRotationService(JdbcClient jdbc, DataCipher cipher, PlatformService platform, AuditService audit,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.platform = platform;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public String currentKeyId() {
        return cipher.keyId();
    }

    private record Usage(String keyId, boolean bank, long total) {
    }

    private record Scan(Status status, List<PlatformService.CompanySummary> outdated, int companies) {
    }

    public Status status(UUID actor) {
        return scan(actor).status();
    }

    private Scan scan(UUID actor) {
        List<PlatformService.CompanySummary> companies = platform.companies();
        Map<String, long[]> counts = new TreeMap<>();
        List<PlatformService.CompanySummary> outdated = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(SCAN_THREADS);
        try {
            List<Future<List<Usage>>> results = new ArrayList<>();
            for (PlatformService.CompanySummary company : companies) {
                results.add(pool.submit(() -> inTenant(company.id(), actor, () -> usageOf(company.id()))));
            }
            for (int i = 0; i < companies.size(); i++) {
                List<Usage> found = results.get(i).get();
                found.forEach(u -> counts.computeIfAbsent(u.keyId(), k -> new long[2])[u.bank() ? 0 : 1] += u.total());
                if (found.stream().anyMatch(u -> !cipher.isCurrent(u.keyId()))) {
                    outdated.add(companies.get(i));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Key usage scan was interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Key usage scan failed", e.getCause());
        } finally {
            pool.shutdownNow();
        }
        return new Scan(summarize(counts), outdated, companies.size());
    }

    private List<Usage> usageOf(UUID companyId) {
        return jdbc.sql("""
                select coalesce(key_id, '?'), true, count(*) from payflow.employee_bank_accounts where company_id = :c group by 1
                union all
                select coalesce(tax_id_key_id, '?'), false, count(*) from payflow.employees
                where company_id = :c and tax_id_encrypted is not null group by 1
                """).param("c", companyId).query((rs, n) -> new Usage(rs.getString(1), rs.getBoolean(2), rs.getLong(3))).list();
    }

    private Status summarize(Map<String, long[]> counts) {
        List<KeyUsage> usage = new ArrayList<>();
        long pending = 0;
        long unreadable = 0;
        for (var e : counts.entrySet()) {
            boolean current = cipher.isCurrent(e.getKey());
            boolean configured = cipher.keyIds().contains(e.getKey());
            long total = e.getValue()[0] + e.getValue()[1];
            if (!current) {
                pending += total;
            }
            if (!configured) {
                unreadable += total;
            }
            usage.add(new KeyUsage(e.getKey(), current, configured, e.getValue()[0], e.getValue()[1]));
        }
        return new Status(cipher.keyId(), List.copyOf(cipher.keyIds()), usage, pending, unreadable);
    }

    public Result rotate(UUID actor) {
        Scan before = scan(actor);
        int bank = 0;
        int tax = 0;
        List<CompanyResult> failures = new ArrayList<>();
        for (PlatformService.CompanySummary company : before.outdated()) {
            int[] done = new int[2];
            try {
                int moved;
                do {
                    moved = inTenant(company.id(), actor, () -> rekeyBankBatch(company.id()));
                    done[0] += moved;
                } while (moved == BATCH);
                do {
                    moved = inTenant(company.id(), actor, () -> rekeyTaxBatch(company.id()));
                    done[1] += moved;
                } while (moved == BATCH);
                if (done[0] + done[1] > 0) {
                    inTenant(company.id(), actor, () -> {
                        audit.record("DATA_KEY_ROTATED", "COMPANY", company.id(), null,
                                Map.of("scope", "PLATFORM", "keyId", cipher.keyId(), "bankAccounts", done[0], "taxIds", done[1]));
                        return null;
                    });
                }
            } catch (RuntimeException e) {
                log.warn("Data key rotation failed for company {}", company.id(), e);
                failures.add(new CompanyResult(company.id(), company.displayName(), done[0], done[1], e.getClass().getSimpleName()));
            }
            bank += done[0];
            tax += done[1];
        }
        Status after = before.outdated().isEmpty() ? before.status() : status(actor);
        return new Result(cipher.keyId(), before.companies(), bank, tax, failures, after);
    }

    private int rekeyBankBatch(UUID companyId) {
        record Row(UUID id, UUID employeeId, byte[] enc, String keyId) {
        }
        List<Row> rows = jdbc.sql("""
                select id, employee_id, account_number_encrypted, key_id from payflow.employee_bank_accounts
                where company_id = :c and key_id <> :k order by id limit :n for update
                """).param("c", companyId).param("k", cipher.keyId()).param("n", BATCH)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBytes(3), rs.getString(4))).list();
        for (Row r : rows) {
            String context = "bank:" + companyId + ":" + r.employeeId();
            DataCipher.Sealed sealed = cipher.encrypt(cipher.decrypt(r.enc(), r.keyId(), context), context);
            jdbc.sql("update payflow.employee_bank_accounts set account_number_encrypted = :e, key_id = :k where company_id = :c and id = :id")
                    .param("e", sealed.ciphertext()).param("k", sealed.keyId()).param("c", companyId).param("id", r.id()).update();
        }
        return rows.size();
    }

    private int rekeyTaxBatch(UUID companyId) {
        record Row(UUID id, byte[] enc, String keyId) {
        }
        List<Row> rows = jdbc.sql("""
                select id, tax_id_encrypted, tax_id_key_id from payflow.employees
                where company_id = :c and tax_id_encrypted is not null and tax_id_key_id <> :k order by id limit :n for update
                """).param("c", companyId).param("k", cipher.keyId()).param("n", BATCH)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getBytes(2), rs.getString(3))).list();
        String context = "employee-tax:" + companyId;
        for (Row r : rows) {
            DataCipher.Sealed sealed = cipher.encrypt(cipher.decrypt(r.enc(), r.keyId(), context), context);
            jdbc.sql("update payflow.employees set tax_id_encrypted = :e, tax_id_key_id = :k where company_id = :c and id = :id")
                    .param("e", sealed.ciphertext()).param("k", sealed.keyId()).param("c", companyId).param("id", r.id()).update();
        }
        return rows.size();
    }

    private <T> T inTenant(UUID companyId, UUID actor, java.util.function.Supplier<T> work) {
        return DbContextHolder.callWith(DbContext.tenant(companyId, actor), () -> tx.execute(status -> {
            jdbc.sql("select set_config('app.maintenance', 'REKEY', true)").query((rs, n) -> 1).single();
            return work.get();
        }));
    }
}
