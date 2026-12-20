# Payroll Management System — Phase 2 JSON Contracts

Version 1.0

This package contains 43 separate page-level JSON API contracts, grouped hierarchically by role, plus shared conventions, database entity catalogue and cross-module workflows.

## Folder structure

- `00_shared/` — shared API conventions, data entities, workflows and manifest
- `01_employee/` — E01–E07
- `02_manager/` — M01–M06
- `03_hr_admin/` — H01–H09
- `04_payroll_admin/` — P01–P10
- `05_finance_approver/` — F01–F05
- `06_super_admin/` — A01–A06

## Important implementation notes

1. These files are page-level API contracts and starting specifications. Adapt field-level schemas to the final database and chosen framework.
2. All IDs are illustrative UUID placeholders; do not use the example values as real database IDs.
3. Payroll, tax and statutory calculations must be implemented and tested on the backend using effective-dated, versioned rules. The sample project is not a legal/tax compliance engine.
4. Do not let a client-side role check substitute for backend authorization.
5. Preserve historical payroll, payment, attendance, leave and audit records. Use controlled corrections and reversals rather than destructive edits.
6. Employee and User are separate entities. A person may be an employee and may have multiple roles.
7. `GET` responses and POST/PUT/PATCH bodies in the contracts are representative. Add exact DTO schemas, enums, nullability, limits and examples as implementation decisions are finalized.
8. The contracts are designed for a modular monolith and can be implemented in a single backend application with clear modules.

## Recommended build order

1. Authentication, users, roles, permissions and organization master data.
2. Employee and HR master data.
3. Leave and attendance workflows.
4. Salary structures and assignments.
5. Payroll periods, readiness, calculation and review.
6. Finance approval, payment and reconciliation.
7. Payslip generation, reports, notifications and audit.
