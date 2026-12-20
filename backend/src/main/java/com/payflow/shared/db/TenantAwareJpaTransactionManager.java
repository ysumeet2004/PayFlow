package com.payflow.shared.db;

import jakarta.persistence.EntityManagerFactory;
import java.sql.SQLException;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class TenantAwareJpaTransactionManager extends JpaTransactionManager {

    private static final long serialVersionUID = 1L;

    public TenantAwareJpaTransactionManager(EntityManagerFactory emf) {
        super(emf);
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        super.doBegin(transaction, definition);
        if (!(TransactionSynchronizationManager.getResource(java.util.Objects.requireNonNull(getDataSource(), "dataSource")) instanceof ConnectionHolder holder)) {
            throw new TransactionSystemException("JDBC connection is not exposed by the JPA transaction");
        }
        try {
            DbSessionSettings.apply(holder.getConnection(), DbContextHolder.get());
        } catch (SQLException ex) {
            throw new TransactionSystemException("Could not apply database session context", ex);
        }
    }
}
