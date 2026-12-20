package com.payflow.shared;

import static org.assertj.core.api.Assertions.assertThat;

import com.payflow.shared.error.ApiException;
import com.payflow.shared.error.DatabaseErrorTranslator;
import com.payflow.shared.error.ErrorCode;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class DatabaseErrorTranslatorTest {

    private final DatabaseErrorTranslator translator = new DatabaseErrorTranslator();

    @Test
    void mapsUniqueViolationToConflictWithoutLeakingDetail() {
        SQLException sql = new SQLException("ERROR: duplicate key value violates unique constraint \"employees_company_email_unique\"\n"
                + "  Detail: Key (company_id, email)=(x, someone@example.com) already exists.", "23505");
        ApiException ex = translator.translate(new RuntimeException(sql)).orElseThrow();
        assertThat(ex.code()).isEqualTo(ErrorCode.CONFLICT);
        assertThat(ex.getMessage()).isEqualTo("An employee with this email already exists").doesNotContain("@");
    }

    @Test
    void mapsRaisedBusinessErrors() {
        ApiException cycle = translator.translate(new SQLException("ERROR: MANAGER_CYCLE: reporting line would create a cycle", "P0001")).orElseThrow();
        assertThat(cycle.code()).isEqualTo(ErrorCode.BUSINESS_RULE_VIOLATION);
        assertThat(cycle.reason()).isEqualTo("MANAGER_CYCLE");
        ApiException immutable = translator.translate(new SQLException("ERROR: IMMUTABLE_RECORD: finalized payroll periods cannot change", "P0001")).orElseThrow();
        assertThat(immutable.code()).isEqualTo(ErrorCode.CONFLICT);
        ApiException forbidden = translator.translate(new SQLException("ERROR: FORBIDDEN: platform admin required", "P0001")).orElseThrow();
        assertThat(forbidden.code()).isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    void hidesRowLevelSecurityViolationsAsNotFound() {
        ApiException ex = translator.translate(new SQLException("new row violates row-level security policy", "42501")).orElseThrow();
        assertThat(ex.code()).isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void ignoresNonDatabaseErrors() {
        assertThat(translator.translate(new IllegalStateException("x"))).isEmpty();
    }
}
