package com.payflow.shared.db;

import java.util.UUID;

public record DbContext(UUID companyId, UUID userId, UUID employeeId, boolean selfScope) {

    public static final DbContext EMPTY = new DbContext(null, null, null, false);

    public static DbContext user(UUID userId) {
        return new DbContext(null, userId, null, false);
    }

    public static DbContext tenant(UUID companyId, UUID userId) {
        return new DbContext(companyId, userId, null, false);
    }

    public DbContext withCompany(UUID company) {
        return new DbContext(company, userId, employeeId, selfScope);
    }

    public DbContext withUser(UUID user) {
        return new DbContext(companyId, user, employeeId, selfScope);
    }

    public DbContext asSelf(UUID employee) {
        return new DbContext(companyId, userId, employee, true);
    }

    public DbContext withoutSelfScope() {
        return new DbContext(companyId, userId, employeeId, false);
    }
}
