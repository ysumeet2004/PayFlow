package com.payflow.employee;

import com.payflow.shared.security.AuthPrincipal;

public enum EmployeeAccess {
    FULL, BASIC, TEAM, NONE;

    public static EmployeeAccess of(AuthPrincipal principal) {
        if (principal.has("employee:read") || principal.has("employee:manage")) {
            return FULL;
        }
        if (principal.has("employee:read_basic")) {
            return BASIC;
        }
        if (principal.has("team:read") && principal.employeeId() != null) {
            return TEAM;
        }
        return NONE;
    }
}
