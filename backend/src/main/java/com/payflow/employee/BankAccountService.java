package com.payflow.employee;

import com.payflow.audit.AuditService;
import com.payflow.shared.crypto.DataCipher;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BankAccountService {

    public record BankAccountRequest(
            @NotBlank @Size(min = 2, max = 120) String accountHolderName,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9 ]{6,34}") String accountNumber,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9]{4,15}") String bankCode,
            @NotBlank @Size(min = 2, max = 120) String bankName) {
    }

    public record RejectRequest(@NotBlank @Size(min = 3, max = 300) String reason) {
    }

    public record BankAccountView(UUID id, String accountHolderName, String accountNumberMasked, String bankCode, String bankName,
            String status, String rejectionReason, OffsetDateTime verifiedAt, OffsetDateTime createdAt) {
    }

    private static final String SELECT = """
            select id, account_holder_name, account_number_last4, bank_code, bank_name, status, rejection_reason, verified_at, created_at
            from payflow.employee_bank_accounts
            """;

    private final JdbcClient jdbc;
    private final DataCipher cipher;
    private final AuditService audit;

    public BankAccountService(JdbcClient jdbc, DataCipher cipher, AuditService audit) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<BankAccountView> list(UUID companyId, UUID employeeId) {
        assertEmployee(companyId, employeeId);
        return jdbc.sql(SELECT + " where company_id = :c and employee_id = :e order by created_at desc")
                .param("c", companyId).param("e", employeeId).query(this::map).list();
    }

    @Transactional
    public BankAccountView submit(AuthPrincipal principal, UUID employeeId, BankAccountRequest r, boolean verifyImmediately) {
        UUID companyId = principal.companyId();
        UUID actor = principal.userId();
        if (verifyImmediately) {
            assertNotSelf(principal, employeeId);
        }
        String status = assertEmployee(companyId, employeeId);
        if ("TERMINATED".equals(status)) {
            throw ApiException.conflict("EMPLOYEE_TERMINATED", "Bank details cannot change for terminated employees");
        }
        String number = r.accountNumber().replace(" ", "").toUpperCase(Locale.ROOT);
        DataCipher.Sealed sealed = cipher.encrypt(number, context(companyId, employeeId));
        if (verifyImmediately) {
            jdbc.sql("""
                    update payflow.employee_bank_accounts set status = 'REJECTED', rejection_reason = 'Replaced by details entered by payroll',
                        verified_by = :actor, version = version + 1
                    where company_id = :c and employee_id = :e and status = 'PENDING_VERIFICATION'
                    """).param("actor", actor).param("c", companyId).param("e", employeeId).update();
        }
        UUID id = jdbc.sql("""
                insert into payflow.employee_bank_accounts (company_id, employee_id, account_holder_name, account_number_encrypted,
                    account_number_last4, key_id, bank_code, bank_name, status, submitted_by)
                values (:c, :e, :holder, :enc, :last4, :key, :code, :bank, 'PENDING_VERIFICATION', :actor) returning id
                """).param("c", companyId).param("e", employeeId).param("holder", r.accountHolderName().trim())
                .param("enc", sealed.ciphertext()).param("last4", DataCipher.last4(number)).param("key", sealed.keyId())
                .param("code", r.bankCode().toUpperCase(Locale.ROOT)).param("bank", r.bankName().trim()).param("actor", actor)
                .query(UUID.class).single();
        audit.record("BANK_ACCOUNT_SUBMITTED", "EMPLOYEE", employeeId, null,
                Map.of("bankAccountId", id.toString(), "last4", DataCipher.last4(number)));
        if (verifyImmediately) {
            return markVerified(companyId, employeeId, id, actor);
        }
        return get(companyId, employeeId, id);
    }

    @Transactional
    public BankAccountView verify(AuthPrincipal principal, UUID employeeId, UUID accountId) {
        UUID companyId = principal.companyId();
        assertNotSelf(principal, employeeId);
        BankAccountView account = get(companyId, employeeId, accountId);
        if (!"PENDING_VERIFICATION".equals(account.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only pending bank details can be verified");
        }
        UUID submittedBy = jdbc.sql("select submitted_by from payflow.employee_bank_accounts where company_id = :c and id = :id")
                .param("c", companyId).param("id", accountId).query(UUID.class).optional().orElse(null);
        if (principal.userId().equals(submittedBy)) {
            throw ApiException.forbidden("SELF_APPROVAL", "Someone else must verify bank details you submitted");
        }
        return markVerified(companyId, employeeId, accountId, principal.userId());
    }

    private BankAccountView markVerified(UUID companyId, UUID employeeId, UUID accountId, UUID actor) {
        jdbc.sql("""
                update payflow.employee_bank_accounts set status = 'SUPERSEDED', version = version + 1
                where company_id = :c and employee_id = :e and status = 'VERIFIED'
                """).param("c", companyId).param("e", employeeId).update();
        jdbc.sql("""
                update payflow.employee_bank_accounts set status = 'VERIFIED', verified_by = :u, verified_at = now(), version = version + 1
                where company_id = :c and employee_id = :e and id = :id and status = 'PENDING_VERIFICATION'
                """).param("u", actor).param("c", companyId).param("e", employeeId).param("id", accountId).update();
        audit.record("BANK_ACCOUNT_VERIFIED", "EMPLOYEE", employeeId, null, Map.of("bankAccountId", accountId.toString()));
        return get(companyId, employeeId, accountId);
    }

    @Transactional
    public BankAccountView reject(AuthPrincipal principal, UUID employeeId, UUID accountId, String reason) {
        UUID companyId = principal.companyId();
        UUID actor = principal.userId();
        assertNotSelf(principal, employeeId);
        BankAccountView account = get(companyId, employeeId, accountId);
        if (!"PENDING_VERIFICATION".equals(account.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only pending bank details can be rejected");
        }
        jdbc.sql("""
                update payflow.employee_bank_accounts set status = 'REJECTED', rejection_reason = :r, verified_by = :u,
                    version = version + 1
                where company_id = :c and employee_id = :e and id = :id and status = 'PENDING_VERIFICATION'
                """).param("r", reason.trim()).param("u", actor).param("c", companyId).param("e", employeeId).param("id", accountId).update();
        audit.record("BANK_ACCOUNT_REJECTED", "EMPLOYEE", employeeId, null, Map.of("bankAccountId", accountId.toString()));
        return get(companyId, employeeId, accountId);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public String revealForPayment(UUID companyId, UUID employeeId, String purpose, UUID referenceId) {
        record Row(byte[] enc, String key) {
        }
        Row row = jdbc.sql("""
                select account_number_encrypted, key_id from payflow.employee_bank_accounts
                where company_id = :c and employee_id = :e and status = 'VERIFIED'
                """).param("c", companyId).param("e", employeeId)
                .query((rs, n) -> new Row(rs.getBytes(1), rs.getString(2))).optional()
                .orElseThrow(() -> ApiException.rule("NO_VERIFIED_BANK_ACCOUNT", "The employee has no verified bank account"));
        audit.record("BANK_ACCOUNT_REVEALED", "EMPLOYEE", employeeId, null,
                Map.of("purpose", purpose, "referenceId", String.valueOf(referenceId)));
        return cipher.decrypt(row.enc(), row.key(), context(companyId, employeeId));
    }

    private static void assertNotSelf(AuthPrincipal principal, UUID employeeId) {
        if (employeeId.equals(principal.employeeId())) {
            throw ApiException.forbidden("SELF_APPROVAL", "Your own bank details must be verified by someone else");
        }
    }

    private BankAccountView get(UUID companyId, UUID employeeId, UUID id) {
        return jdbc.sql(SELECT + " where company_id = :c and employee_id = :e and id = :id")
                .param("c", companyId).param("e", employeeId).param("id", id).query(this::map).optional()
                .orElseThrow(() -> ApiException.notFound("Bank account"));
    }

    private String assertEmployee(UUID companyId, UUID employeeId) {
        return jdbc.sql("select employment_status from payflow.employees where company_id = :c and id = :e")
                .param("c", companyId).param("e", employeeId).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Employee"));
    }

    private static String context(UUID companyId, UUID employeeId) {
        return "bank:" + companyId + ":" + employeeId;
    }

    private BankAccountView map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new BankAccountView(rs.getObject("id", UUID.class), rs.getString("account_holder_name"),
                DataCipher.mask(rs.getString("account_number_last4")), rs.getString("bank_code"), rs.getString("bank_name"),
                rs.getString("status"), rs.getString("rejection_reason"), rs.getObject("verified_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class));
    }
}
