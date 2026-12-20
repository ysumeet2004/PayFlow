package com.payflow.access;

import java.util.List;
import java.util.Set;

public final class RoleCodes {

    public static final String COMPANY_ADMIN = "COMPANY_ADMIN";
    public static final String HR = "HR";
    public static final String PAYROLL_ADMIN = "PAYROLL_ADMIN";
    public static final String FINANCE = "FINANCE";
    public static final String MANAGER = "MANAGER";
    public static final String EMPLOYEE = "EMPLOYEE";
    public static final List<String> ALL = List.of(COMPANY_ADMIN, HR, PAYROLL_ADMIN, FINANCE, MANAGER, EMPLOYEE);
    public static final Set<String> REQUIRE_EMPLOYEE_LINK = Set.of(EMPLOYEE, MANAGER);

    private RoleCodes() {
    }
}
