package com.payflow.shared.db;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class DbContextSwitcher {

    private final JdbcTemplate jdbc;

    @PersistenceContext
    private EntityManager entityManager;

    public DbContextSwitcher(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void switchTo(DbContext context) {
        entityManager.flush();
        DbContext previous = DbContextHolder.get();
        DbContextHolder.set(context);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                DbContextHolder.set(previous);
            }
        });
        jdbc.execute((java.sql.Connection connection) -> {
            DbSessionSettings.apply(connection, context);
            return null;
        });
    }
}
