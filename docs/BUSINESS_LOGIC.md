# PayFlow — Business Logic Specification (v1.0)

Owner: PayFlow engineering. Source material: `resorces/` (BRD v1, Onboarding guide, 43 page contracts, ER diagram, access matrix, workflow diagram, UI blueprint, `Pay Flow.docx` notes). This document is the single source of truth for behaviour; where it deliberately differs from the source material, the deviation is listed in §17.

Requirement IDs (`BR-xx.yy`) from the BRD are referenced inline so code, tickets and tests can trace back.

---

## 1. Product shape

- **Multi-tenant payroll SaaS** (BR-01.01). One deployment serves many companies; every business row belongs to exactly one company (`company_id`).
- **Modular monolith**: one Spring Boot application, one Postgres database (Supabase), internal modules with explicit public APIs and no cross-module table access.
- **Monthly payroll only in V1** (BR-01.03), fixed monthly salary + configurable earnings/deductions + attendance/leave adjustments.
- **No statutory engine** (BR-15.01). Deductions are company-configured components, never hard-coded tax rules.

### 1.1 Modules

| Module | Owns |
|---|---|
| `identity` | users, credentials, refresh tokens, invitations, password policy, JWT |
| `tenancy` | companies, memberships, membership roles, onboarding state, tenant context |
| `access` | roles, permissions, authorization checks, scope resolution |
| `organization` | departments, designations, job levels, locations, holidays, work schedules |
| `employee` | employees, lifecycle/status history, bank details, self-onboarding, bulk import |
| `attendance` | attendance records, correction requests, imports |
| `leave` | leave types, policy versions, balances ledger, leave requests |
| `compensation` | salary components, salary structures + versions, salary assignments |
| `payroll` | payroll settings versions, periods, variable inputs, runs, results, exceptions |
| `approval` | finance approval decisions on payroll runs |
| `payment` | payment batches, payment transactions/attempts |
| `payslip` | payslip generation, documents, publication |
| `document` | employee documents (binary storage, access-checked streaming) |
| `reporting` | report jobs and exports (CSV / XLSX / PDF) |
| `notification` | in-app notifications, announcements, outbox dispatch |
| `audit` | append-only audit log |
| `platform` | Super Admin: tenant lifecycle, platform health |

Modules communicate through public service interfaces and domain events (Spring application events persisted via a transactional outbox, §15). A module never queries another module's tables.

---

## 2. Identity, tenancy and access

### 2.1 Users vs employees (BR-03.04)
- `User` = login identity (email, password hash, status). Global, not tenant-owned.
- `Employee` = employment record inside one company. May exist without a user.
- `Membership` = (user, company, status) with one or more company roles. A user may belong to many companies with different roles in each (BR-03.03).
- A membership may link to exactly one employee record in that company (`membership.employee_id`, unique per company). That link is what "me" means for self-service endpoints.

### 2.2 Roles (BR-03.02)

Platform level (BR-03.01):
- **SUPER_ADMIN** — flag on the user (`users.platform_role`). Manages tenants and platform health. **Does not read tenant payroll, salary, bank or employee data.** Can create a company and invite its first Company Admin (BR-02.03).

Company level (system roles, fixed in V1):

| Code | Purpose |
|---|---|
| `COMPANY_ADMIN` | company settings, payroll settings, memberships/roles, onboarding, audit log; read-only on workforce & payroll summaries |
| `HR` | employees, org structure, attendance admin, leave policies/admin, documents, HR reports |
| `PAYROLL_ADMIN` | salary components/structures/assignments, periods, inputs, runs, payslips, payroll reports |
| `FINANCE` | review/approve/reject runs, payment batches and outcomes, finance reports |
| `MANAGER` | scoped to reporting tree: team view, leave & attendance-correction approvals, team reports |
| `EMPLOYEE` | self-service only |

Every membership implicitly has `EMPLOYEE` self-service rights **if** it is linked to an employee record. `MANAGER` scope is derived from data (the linked employee has reports), but the role must also be granted explicitly.

### 2.3 Permissions
Authorization is permission-based; roles map to permissions in a seeded `role_permissions` table. Controllers declare required permissions (`@PreAuthorize("hasAuthority('payroll_run:calculate')")`); services additionally enforce **resource scope**:

- `SELF` — record must belong to the caller's linked employee.
- `TEAM` — record's employee must be in the caller's reporting tree (direct and indirect reports, computed with a recursive CTE, excluding self).
- `COMPANY` — any record in the active company.

Permission catalogue (abbreviated; full seed in migration `V2__seed_access.sql`):

```
company:read company:update payroll_settings:manage membership:manage audit:read
org:read org:manage
employee:read employee:manage employee:import employee:bank:read employee:bank:manage
document:read document:manage
attendance:read attendance:manage attendance_correction:decide
leave_policy:manage leave:read leave:decide leave:admin
salary:read salary:manage
payroll_period:manage payroll_input:manage payroll_run:create payroll_run:calculate payroll_run:submit payroll_run:read
payroll_run:approve payslip:generate payslip:publish payslip:read
payment:manage payment:read
report:hr report:payroll report:finance report:team
self:* (profile, attendance, leave, payslips, notifications)
```

Role → permission matrix (C = company scope, T = team scope, S = self, R = read-only):

| Capability | ADMIN | HR | PAYROLL | FINANCE | MANAGER | EMPLOYEE |
|---|---|---|---|---|---|---|
| Company & payroll settings | C | – | R | R | – | – |
| Memberships, roles, invitations | C | invite EMPLOYEE only | – | – | – | – |
| Departments / designations / locations | C | C | R | – | R | – |
| Employees (view) | R | C | C | R (name/code only) | T | S |
| Employees (create / edit / status / import) | – | C | – | – | – | S (limited fields) |
| Bank details | – | masked | masked + manage | masked | – | S masked + submit |
| Attendance | R | C | R | – | T (R) | S |
| Attendance correction decisions | – | C (fallback) | – | – | T | submit |
| Leave policies | – | C | R | – | – | – |
| Leave decisions | – | C (admin action) | – | – | T | submit/cancel |
| Salary components / structures / assignments | – | R | C | R | – | – |
| Payroll periods, inputs, runs, submit | – | – | C | R | – | – |
| Payroll approve / reject | – | – | – | C | – | – |
| Payments | – | – | R | C | – | – |
| Payslips | – | – | C | R | – | S (published only) |
| Reports | HR + payroll summary | HR | Payroll | Finance | Team | – |
| Audit log | C | – | – | – | – | – |

### 2.4 Authentication
- Email + password. Password policy: ≥ 12 chars, at least 3 of 4 classes, not equal to email, checked against a small banned list. Hash: **Argon2id** (BR-14.01); never logged.
- **Access token**: JWT (HS512 or RS256), 15 min, claims `sub` (userId), `cid` (active company id), `mid` (membership id), `ver` (membership `authz_version`). No role list is trusted from the token.
- **Refresh token**: opaque 256-bit random, stored hashed (SHA-256), 14-day sliding expiry, rotated on every use, reuse detection revokes the whole family. Sent as `HttpOnly; Secure; SameSite=Strict` cookie scoped to `/api/v1/auth`.
- **Company switch**: `POST /auth/switch-company {companyId}` verifies an active membership and issues a new access token.
- **Per-request authorization**: the filter loads the membership (`id`, `status`, `authz_version`, roles → permissions) with a 30 s Caffeine cache keyed by `mid:ver`. Suspension or role change bumps `authz_version`, so the next request with an old token fails with 401 `TOKEN_STALE` and the client refreshes (BR-03.07).
- Login throttling: 5 failures / 15 min per email+IP → 429 (only failures count). Separately, 20 consecutive failures from any IP lock the account for 15 min as a credential-stuffing backstop. A locked account, an unknown email and a wrong password all return the same 401 `INVALID_CREDENTIALS` body, with equal hashing cost.
- CSRF: cookie-bearing auth endpoints (`/auth/refresh`, `/auth/logout`, `/auth/switch-company`) require an `X-XSRF-TOKEN` header equal to the non-HttpOnly `XSRF-TOKEN` cookie (double submit) in addition to `SameSite=Strict`.
- Client IP: forwarded headers are ignored unless `FORWARD_HEADERS_STRATEGY=native` is set behind a trusted proxy, so throttles and audit IPs cannot be spoofed.

### 2.5 Tenant isolation (BR-01.01, BR-03.06, BR-14.02)
Three layers, each sufficient on its own for the common case:

1. **Application**: `company_id` is always taken from the verified membership in the security context, never from the request. Every repository method for tenant data takes `companyId`. Referenced ids in requests (departmentId, employeeId, …) are resolved with `findByIdAndCompanyId`; not found ⇒ 404 (never 403, to avoid existence leaks).
2. **Database RLS**: the runtime role `payflow_app` has no `BYPASSRLS` and does not own tables. Each transaction begins with `select set_config('app.company_id', ?, true), set_config('app.user_id', ?, true)`. Every tenant table has `ENABLE` + `FORCE ROW LEVEL SECURITY` and a policy `company_id = current_setting('app.company_id', true)::uuid`. Without the setting, tenant tables return zero rows.
3. **Schema exposure**: all tables live in a dedicated `payflow` schema that is **not** exposed through Supabase's Data API (PostgREST); `anon`/`authenticated` roles get no grants.

**No bypass switches.** The app role cannot widen its own visibility. Operations that legitimately run before a tenant context exists (login lookup, refresh-token lookup, invitation lookup, user creation, auth audit events), platform operations (list/create/suspend companies, platform audit) and outbox dispatch go through a fixed set of `SECURITY DEFINER` functions (migration `V12`) owned by `payflow_definer`, a `NOLOGIN` role whose RLS policies cover only `users`, `refresh_tokens`, `companies`, `memberships`, `invitations`, `audit_logs` and `outbox_events`. Platform functions verify the caller is an active `SUPER_ADMIN` and return tenant *metadata* only (name, status, member count), never workforce or payroll data. Tenant sessions can only write audit rows for their own company; company-less audit rows come exclusively from the definer functions. **Single exception — platform maintenance:** data-key rotation (`POST /platform/data-key/rotate`, SUPER_ADMIN, body `{confirmKeyId}` naming the active key) switches into each company's tenant context in turn to decrypt and re-seal bank account numbers and tax ids. It returns counts only, never values, writes a `DATA_KEY_ROTATED` audit row per company, and its tenant-switch helper is private to `DataKeyRotationService`; no other platform feature crosses into tenant data. Only that class may set the `app.maintenance` flag (enforced by a test).

Database roles: `payflow_migrator` (owns schema, runs Flyway), `payflow_app` (runtime DML, no DDL, no BYPASSRLS, no DELETE except on an explicit allow-list, no access to `flyway_schema_history`), `payflow_definer` (NOLOGIN owner of the definer functions).

Self-scope defence in depth: `payslips`, `payroll_results`, `salary_assignments`, `employee_bank_accounts` carry an extra restrictive policy: when `app.scope = 'SELF'`, rows must match `app.employee_id`. The self-service controllers set `app.scope = 'SELF'`.

### 2.6 Invitations (BR-03.08)
- Token: 256-bit random, URL-safe; only SHA-256 hash stored; expiry 7 days; single use; revocable; resend creates a new token and revokes old.
- Accepting: if the email already has a user → must log in as that user, membership is added. Otherwise → user sets name + password.
- V1 has no email provider: the invitation link is returned to the inviter in the API response and shown in the UI ("copy link"), and a `MailSender` port has a logging adapter. Swapping in SMTP is a config change.

---

## 3. Company registration & onboarding (BR-02)

### 3.1 Self-service registration
`POST /api/v1/auth/register {fullName, email, password, companyName}`
1. Validate fields + password policy. Email normalized (trim, lower-case).
2. Duplicate email ⇒ **409 CONFLICT** `EMAIL_TAKEN`.
3. **One transaction** (BR-02.02, BR-14.06): insert user → insert company (`status=ACTIVE`, `onboarding_status=IN_PROGRESS`, `onboarding_step=COMPANY_DETAILS`) → insert membership with `COMPANY_ADMIN` → seed company defaults (payroll settings draft, default leave types, standard schedule Mon–Fri 9h) → audit `COMPANY_REGISTERED`. Any failure rolls everything back.
4. Respond with access token + refresh cookie + `/auth/me` payload.

### 3.2 Platform-assisted creation (BR-02.03)
Super Admin creates company (name, country, currency, timezone) and an invitation for the first Company Admin.

### 3.3 Onboarding wizard (BR-02.04–02.07)
Steps, persisted server-side on the company (`onboarding_step`, `onboarding_status`, `onboarding_completed_at`) plus per-step completion flags:

| Step | Mandatory for payroll | Data |
|---|---|---|
| `COMPANY_DETAILS` | yes | legal name, display name, industry, size band, country, address, currency (ISO 4217), timezone (IANA), financial-year start month |
| `PAYROLL_SETTINGS` | yes | frequency (MONTHLY only), pay-day rule, working days, standard hours, proration settings (§8.2), overtime toggle, rounding, approval policy |
| `DEPARTMENTS` | no | create departments (skip allowed) |
| `EMPLOYEES` | no | manual / import / invite |
| `ROLES` | no | invite HR / Payroll / Finance / Managers |
| `REVIEW` | – | summary, finish → `COMPLETED` |

- Company `status` (`ACTIVE`, `SUSPENDED`, `CLOSED`) is independent of `onboarding_status` (`NOT_STARTED`, `IN_PROGRESS`, `COMPLETED`).
- **Payroll gate** (BR-02.07): creating a payroll period requires `COMPANY_DETAILS` and `PAYROLL_SETTINGS` completed and an ACTIVE payroll settings version; otherwise 422 `BUSINESS_RULE_VIOLATION` `ONBOARDING_INCOMPLETE`.
- After login, a Company Admin whose company is not `COMPLETED` lands on the wizard; other roles land on their dashboards.
- Suspended company ⇒ all tenant requests 403 `COMPANY_SUSPENDED` (Super Admin unaffected).
  - Status changes evict that company's cached authorizations at once on the instance that made the change; other instances stop accepting its tokens within the 30-second cache TTL. A refresh during suspension yields a session without that company.
- Platform API (`/platform/*`, SUPER_ADMIN only, via the V12 definer functions): `GET /overview` (counts by status and onboarding, members, new in 30 days), `GET /companies` (metadata only), `POST /companies` (company + first-admin invitation link), `POST /companies/{id}/status` `{status, reason}`, `GET /audit` (platform-scoped events). Company defaults (leave types, payroll settings draft, schedule, compensation) are seeded when the first admin accepts.

---

## 4. Organization (BR-04)

- **Department**: `name`, optional `code`, optional `head_employee_id`, optional `parent_id`, `status ACTIVE|ARCHIVED`. Name and code unique per company, case-insensitive (BR-04.02). Archive is blocked while active employees are assigned (409 `DEPARTMENT_IN_USE`); archived departments stay referenced by history (BR-04.05).
- **Designation**: `title`, optional `code`, optional `job_level_id`, status. Unique title/code per company.
- **Job level**: `code`, `name`, `rank` (int).
- **Location**: name, address, timezone; unique name per company (BR-04.03).
- **Holiday calendar**: (company, date, name, optional location). Holidays are non-working days for leave counting and proration on the working-day basis.
- **Work schedule** (BR-07.01): name, timezone, working weekdays (bitmask), expected minutes/day. Employees get effective-dated schedule assignments; the company default schedule applies when none.

---

## 5. Employees (BR-05)

### 5.1 Record
`employee_code` (server-generated `EMP-00001` per company sequence unless supplied by import; unique per company), first/last name (2–50), work email (unique per company, BR-05.03), phone, date of birth (optional), department, designation, location, reporting manager, employment type (`FULL_TIME | PART_TIME | CONTRACT | INTERN`), hire date, status, termination date, payroll eligibility flag (default true), personal address, emergency contact, `version` (optimistic lock).

### 5.2 Status machine (BR-05.08)
```
PENDING_REVIEW ──approve──▶ ACTIVE ◀──▶ ON_LEAVE
                              │  ▲
                              ▼  │
                        NOTICE_PERIOD ──▶ TERMINATED (terminal)
ACTIVE ─────────────────────────────────▶ TERMINATED
```
- `PENDING_REVIEW` only from self-onboarding.
- Termination requires `effectiveDate` ≥ hire date and a reason; history preserved (BR-05.09). A termination dated in a period already FINALIZED is rejected.
- Every status change writes `employee_status_history` and audit.
- Manager assignment must not create a cycle (validated with recursive CTE), cannot be self, and must be an ACTIVE/ON_LEAVE/NOTICE employee of the same company.

### 5.3 Self-service profile (E02)
Employee may edit only: phone, personal address, emergency contact, bank details **submission** (goes to PAYROLL_ADMIN for verification; old details stay effective until verified). Everything else is HR-controlled.

### 5.4 Bank details (BR-06.06, BR-14.03)
- Fields: account holder, account number, IFSC/routing/SWIFT, bank name.
- Account number encrypted with AES-256-GCM (key from env `PAYFLOW_DATA_KEY`, key id stored per row for rotation); `last4` stored separately.
- APIs only return masked values (`XXXXXX1234`). Full number decrypted only for the payment bank-file export (FINANCE, audited).
- Status: `PENDING_VERIFICATION → VERIFIED | REJECTED`; one VERIFIED active record per employee.

### 5.5 Bulk import (BR-05.04–05.06)
Endpoints live under `/api/v1/employees/import` and require `employee:import`.
1. `GET /api/v1/employees/import/template?format=csv|xlsx`. Columns: `employee_code, first_name, last_name, email, phone, date_of_birth, employment_type, hire_date, department, designation, location, manager_code, monthly_ctc`. Department and designation match by name or code, location by name, `manager_code` by an active employee's code or another row in the same file (cycles rejected). Tax IDs are never imported, so no sensitive values sit in staging.
2. `POST /api/v1/employees/import/preview` (multipart, ≤ 2 MB, ≤ 2,000 rows, `.csv`/`.xlsx`, content-sniffed). Rows parsed into an `employee_import_batches` + `employee_import_rows` staging area with per-row field errors:
   required fields, email format, duplicate code/email **inside the file** and **against existing employees**, dates parseable (ISO `YYYY-MM-DD` or `DD/MM/YYYY`), hire date not > 1 year in future, numeric salary > 0, unknown department/designation/location/manager code.
3. Preview response: counts `received / valid / invalid` + rows with errors. Batch status `PREVIEWED`, expires after 24 h.
4. Client may `PATCH` individual rows (re-validated) or re-upload.
5. `POST /api/v1/employees/import/{batchId}/confirm {skipInvalid: boolean}` — idempotent per batch (a confirmed batch returns its stored result). If `skipInvalid=false` and invalid rows exist ⇒ 422. One transaction inserts valid rows; response `created / skipped` counts (BR-05.06). If `monthly_ctc` is present, a salary assignment (`annual_ctc = monthly_ctc × 12`, reason `IMPORT`) is created with the default structure version in effect, starting on the latest of: hire date, the day after the last FINALIZED period, and the default structure's first effective date. A `monthly_ctc` value requires `salary:manage`; otherwise that row is invalid. Rows are re-validated at confirm against the current data. `PATCH …/rows/{n} {data, version}` edits a row; `POST …/{batchId}/cancel {version}` cancels a previewed batch.
6. Audit `EMPLOYEE_IMPORT_CONFIRMED` with counts.

### 5.6 Self-onboarding (BR-05.07)
HR invites an email → invitee creates account → fills personal/contact/bank details → employee created in `PENDING_REVIEW` → HR reviews (approve sets ACTIVE with department/designation/hire date; reject records reason).
- Invitation: `POST /api/v1/invitations {purpose: SELF_ONBOARDING, roleCodes: [EMPLOYEE]}` with no `employeeId`. Accepting it creates the membership with the EMPLOYEE role and no employee link.
- `GET /api/v1/me/onboarding` returns `state`: `NOT_STARTED` (no record yet; only for users who accepted a self-onboarding invitation, otherwise 404), `SUBMITTED`, `CHANGES_REQUESTED` (with HR's note) or `COMPLETED`.
- `PUT /api/v1/me/onboarding` (personal, contact, emergency contact, optional tax id, optional bank details). The first submission creates the employee (`PENDING_REVIEW`, source `SELF_ONBOARDING`, work email = login email, no hire date) and links the membership in the same transaction; bank details are stored `PENDING_VERIFICATION` and still need a payroll admin's verification. Resubmitting requires `version` and clears the HR note. After approval this endpoint returns 409 `ONBOARDING_COMPLETED`.
- HR (`employee:manage`): `POST /api/v1/employees/{id}/onboarding/approve {hireDate, employmentType, departmentId?, designationId?, locationId?, reportingManagerId?, version}` → `ACTIVE` with a status-history row; `POST …/onboarding/return {reason, version}` sends it back for changes ("reject records reason"). To refuse someone outright, HR suspends the membership. Nobody reviews their own onboarding (403 `SELF_APPROVAL`).

---

## 6. Compensation (BR-06)

### 6.1 Salary components
`code` (unique per company), `name`, `kind`: `EARNING | DEDUCTION | EMPLOYER_CONTRIBUTION`, `calculation_type`:

| Type | Meaning |
|---|---|
| `FIXED` | fixed monthly amount set per structure item / assignment override |
| `PERCENT_OF_CTC` | % of monthly CTC |
| `PERCENT_OF_COMPONENT` | % of another component's monthly amount (e.g. HRA = 50% of BASIC); no cycles |
| `BALANCING` | monthly CTC minus all other earnings and employer contributions (max one per structure, never negative) |

Flags: `recurring`, `prorated` (scaled by attendance factor), `taxable` (informational in V1), `status ACTIVE|ARCHIVED`. Components are referenced by code in versions; editing a component used by an ACTIVE structure version is limited to name/flags (not type), changes take effect only for new calculations.

### 6.2 Salary structures (BR-06.02–06.03)
`salary_structures` (name, code) with immutable `salary_structure_versions` (version no., effective_from, items = list of {component, calculation_type, value, order}, status `DRAFT|ACTIVE|RETIRED`). Activating a version freezes it; changes require a new version.
- Effective dates are the first of a month. A new version must take effect after the current ACTIVE one; activating it retires the previous version.
- A RETIRED version stays valid for the dates it covered. The version **in effect** on a date is the non-draft version of that structure with the latest `effective_from` on or before the date.
- An assignment must reference the version in effect on its `effective_from`; when the client omits it, the default structure's version in effect on that date is used. Exactly one structure is the company default; changing it requires the structure's `version`.

### 6.3 Salary assignments (P03)
Per employee: `structure_version_id`, `annual_ctc` (decimal), `currency` (= company currency in V1, BR-09.13), `effective_from`, `effective_to` (nullable), optional per-component fixed overrides, `reason` (`JOINING|REVISION|PROMOTION|CORRECTION`).
- No overlapping assignments per employee (Postgres exclusion constraint on `daterange`).
- A revision creates a new assignment and closes the previous one at `new.effective_from - 1` (BR-06.03). Previous rows are never updated otherwise.
- An assignment whose range intersects a FINALIZED period cannot be modified; corrections go through adjustments in a later run (BR-05.10).
- The first assignment of an employee uses reason `JOINING` (or `IMPORT`); `JOINING` is never used again. An assignment cannot start before the hire date.
- Removal (`DELETE …/salary/{id}?version=`): only the latest assignment, only when no FINALIZED period ends on or after its start and no payroll result references it (enforced by a DB trigger as well). Removing it reopens the predecessor (`effective_to = null`). This is the only other case where a previous row is updated.
- Segregation of duties: nobody may create or remove salary assignments for their own employee record (403 `SELF_ACTION_FORBIDDEN`).
- Monthly CTC = `annual_ctc / 12`, scale 2, HALF_UP.

### 6.4 Money (BR-06.05)
`numeric(14,2)` in DB, `BigDecimal` in Java, all arithmetic with explicit `MathContext`/scale; intermediate rates scale 10; line amounts rounded HALF_UP to 2 decimals; net-pay rounding per settings (`NONE` or `NEAREST_1`). JSON money is serialized as a string.

---

## 7. Attendance (BR-07)

- One **primary** record per (employee, work_date) — unique constraint (BR-07.04).
- Fields: status (`PRESENT | ABSENT | HALF_DAY | HOLIDAY | WEEKEND | ON_LEAVE`), clock_in/out (timestamptz), worked_minutes, overtime_minutes, source (`WEB | MANUAL | IMPORT | CORRECTION | LEAVE`), recorded_by, `version`.
- Constraints: clock_out ≥ clock_in; minutes ≥ 0 (BR-07.05). Worked minutes derived from clock times when both present; overtime = max(0, worked − scheduled expected minutes).
- **Self check-in/out**: employee may check in/out once for today in the work schedule's timezone (the employee's assigned schedule, else the company default schedule); source `WEB`. Times come from the database clock.
- HR may create/edit records manually (`PUT /api/v1/attendance`, `version` required to update) or import CSV/XLSX (`/api/v1/attendance/import/preview` then `/confirm?skipInvalid=` with the same file; columns `employee_code, work_date, status, clock_in, clock_out, note`, times in the schedule timezone). Imports never overwrite LEAVE or CORRECTION days. Nobody edits, deletes or imports their own attendance (403 `SELF_ACTION_FORBIDDEN`); they use a correction request.
- **Attendance by exception**: a scheduled working day with no record counts as PRESENT for payroll unless an absence/leave exists. (Configurable: `missing_attendance_policy = PRESENT | ABSENT`; default PRESENT, raises a WARNING readiness exception when > 0 missing days if set to ABSENT.)
- Approved leave writes/updates attendance rows with `ON_LEAVE` (or `HALF_DAY` for half-day leave), source `LEAVE`.
- **Corrections** (E03/M05): employee submits {date, requested status/clock times, reason}. One open request per employee/date. Decided by the employee's manager; if none, by HR. Approval applies the change in the same transaction, stores the record's values at decision time in the request row, audits before/after. Self-approval impossible.
- **Lock**: records whose date falls inside a LOCKED or FINALIZED payroll period cannot be created/changed/corrected (409 `PERIOD_LOCKED`) (BR-07.07).
- Attendance records, month views and corrections carry `timezone` (the zone of the employee's schedule); clients show clock times in that zone, not the browser's.
- `GET /api/v1/employees?team=true` returns only the caller's reports, also for a manager who can read the whole company as HR.
- Overtime affects pay only when settings enable it (§8.2) (BR-07.08).

---

## 8. Leave (BR-08)

### 8.1 Types & policies
- `leave_types`: code, name, `paid` flag, `requires_approval`, `allow_half_day`, status. Seeded defaults: Casual (CL, paid, 12/yr), Sick (SL, paid, 12/yr), Earned (EL, paid, 15/yr, carry-forward 30), Loss of Pay (LOP, unpaid, unlimited).
- `leave_policy_versions` (H06): per leave type, effective_from/to, `entitlement_days` per year, `accrual = ANNUAL_UPFRONT | MONTHLY`, `carry_forward_max`, `allow_negative` (default false), `min_service_days` eligibility, `max_consecutive_days` (optional), status `DRAFT|ACTIVE|RETIRED`. Active versions are immutable. A type's first version may start on any date (nothing has accrued yet). A later version must start on or after the first day of the current month (company timezone) and after the current active version; past months are never recalculated, so corrections for them are balance adjustments. `accrual = NONE` means no entitlement (e.g. LOP, usually with `allow_negative`).
- `paid` cannot change once any request of that type exists (409 `LEAVE_TYPE_IN_USE`), so payroll recalculation is stable. A type with pending requests cannot be archived.
- API: `/api/v1/leave-types` (+`/{id}/archive|restore`, `/{id}/policies`), `/api/v1/leave-policies/{id}` (PUT draft, `/activate`, DELETE `?version=`).

### 8.2 Balance ledger (BR-08.09)
`leave_ledger_entries` (employee, leave type, leave year, `entry_type = OPENING | ACCRUAL | RESERVE | RELEASE | CONSUME | REVERSAL | ADJUSTMENT | CARRY_FORWARD | EXPIRE`, days (numeric(6,2), signed), reference, actor, reason). Balance = sum of ledger; `available = opening + accrued + carry + adjustments − consumed − reserved`. Leave year = calendar year in V1.
- Accrual is materialized lazily: on any balance read/mutation, missing accrual entries up to the current month are inserted (idempotent by unique (employee, type, year, month)). MONTHLY = entitlement/12 per month from the joining month (December takes the rounding remainder only when one policy covered the whole year). ANNUAL_UPFRONT = entitlement prorated by remaining months in the joining year, rounded to the nearest half day, credited in the first month.
- Carry-forward is computed once, on the first balance read in the new year: min(settled closing balance of the previous year, `carry_forward_max` of the policy in force on 1 Jan). Pending reservations are excluded. Later changes to the previous year are corrected with adjustments.
- Adjustments (`POST /employees/{id}/leave-adjustments`, `leave:admin`): signed, non-zero, reason required, this or last year only, never on one's own balance.

### 8.3 Requests (BR-08.03–08.06)
- Fields: type, start_date, end_date, `duration = FULL_DAY | HALF_DAY_FIRST | HALF_DAY_SECOND` (half-day only when start = end), reason, status `PENDING | APPROVED | REJECTED | CANCELLED`.
- `days` = scheduled working days in range minus holidays (half day = 0.5). Must be > 0.
- Validation: start ≤ end within one calendar year; not starting > 1 year ahead; eligible (status, min service, max consecutive days); no overlap with PENDING/APPROVED requests (two half days on the same date are allowed only for opposite halves); balance sufficient unless `allow_negative`; dates not in a locked/finalized period; no attendance already recorded on those dates (other than absent) — that case is an attendance correction. Submissions and adjustments lock the employee row, so concurrent requests cannot overdraw.
- `POST /me/leave/requests/quote` returns the day count, dates, balance after and every problem without saving.
- Submit ⇒ `RESERVE` entry (−days). Approve ⇒ `RELEASE` (+) and `CONSUME` (−) in one transaction, attendance rows updated (BR-14.06). Reject/cancel pending ⇒ `RELEASE` (+). Cancel approved (employee: only before the start date; HR admin-cancel: any time while the period is open) ⇒ `REVERSAL` (+days) and the LEAVE-sourced attendance rows are removed.
- `requires_approval=false` types auto-approve on submit.
- **Approver**: reporting manager; if none, any HR. Re-validated at decision time. Requester never decides own request (manager's own leave goes to their manager / HR). Rejection requires comment. Decisions immutable (BR-08.04); HR "administrative action" (H07) = cancel an approved request with reason, audited.
- Notifications: decision → employee.

### 8.4 Payroll effect (BR-08.07–08.08)
Only APPROVED leave dated ≤ period cut-off is a payroll input. Unpaid leave days reduce payable days (§9.3). Paid leave doesn't reduce pay.

---

## 9. Payroll (BR-09)

### 9.1 Payroll settings (versioned; A05)
`payroll_settings_versions` (status `DRAFT|ACTIVE|RETIRED`, effective_from):
- `pay_day` (1–28 or `LAST_WORKING_DAY`), `cutoff_day_offset` (days before period end, default 0)
- `proration_basis`: `CALENDAR_DAYS | WORKING_DAYS | FIXED_30` (default CALENDAR_DAYS) — used for both joiner/leaver proration and unpaid-leave/absence deduction (BR-09.04, BR-09.05)
- `overtime_enabled`, `overtime_multiplier` (e.g. 1.5), `overtime_base_component` (default BASIC)
- `net_rounding`: `NONE | NEAREST_1`
- `separation_of_duties` (default true) (BR-10.05)
- `publish_payslips_on`: `FINALIZATION | PAYMENT_COMPLETION`
- `missing_attendance_policy`: `PRESENT | ABSENT`
Each run stores the settings version id it used (Appendix B).

### 9.2 Periods (P04)
- Monthly: `period_start` = 1st, `period_end` = last day, `cutoff_date` (default = period_end − offset), `payment_date` (from pay-day rule, adjustable), `code` `YYYY-MM` unique per company. No overlapping active periods (exclusion constraint) (BR-09.01).
- API: `/api/v1/payroll-periods` (POST `{code: "YYYY-MM", paymentDate?}`; settings must cover the month), PUT (cutoff/payment date while OPEN), `/{id}/readiness`, `/{id}/lock`, `/{id}/unlock`, DELETE `?version=` (only OPEN with no runs and no approved inputs, else 409 `PERIOD_IN_USE`). A period can only be locked when every earlier period is finalized.
- Status: `OPEN → LOCKED → FINALIZED`. `LOCKED` freezes attendance/leave/inputs for the range (unlock allowed only while no run is SUBMITTED/APPROVED). `FINALIZED` is set when its REGULAR run finalizes.

### 9.3 Calculation (BR-09.02–09.09)
Eligible employees: same company, `payroll_eligible`, hire_date ≤ period_end, (termination_date null or ≥ period_start), status ≠ PENDING_REVIEW, has a salary assignment overlapping the period.

Per employee:
1. `D` (denominator) per basis: calendar days in month / scheduled working days in month (schedule minus holidays) / 30.
2. `employed_days` = days of the period within [hire, termination] counted on the same basis (for FIXED_30: calendar days employed, capped at 30, and full month ⇒ 30).
3. `lop_days` = working days lost, from attendance up to the cut-off within the employed range: ABSENT = 1, ON_LEAVE from an unpaid leave type = 1, HALF_DAY = 0.5 unless it is a paid half-day leave. Under `missing_attendance_policy = ABSENT`, scheduled days up to min(cut-off, today) without a record also count (WARNING `MISSING_ATTENDANCE`). LOP is always counted in working days lost, on every basis; weekends and holidays inside unpaid leave are not deducted (no "sandwich" rule). On CALENDAR/FIXED_30 bases each lost day is worth monthly/D.
4. `payable_days = max(0, employed_days − lop_days)`; `factor = payable_days / D` (scale 10).
5. **Mid-period salary revision**: if two assignments overlap the period, compute each assignment's monthly amounts and weight by the days each covers (same basis) — "segment proration".
6. Component amounts (monthly, full): resolve structure items in dependency order (topological; `BALANCING` last). Earnings/deductions with `prorated=true` × factor (or segment weight × factor). Round each line HALF_UP 2dp.
7. **Variable inputs** for the period (P05): `BONUS`, `ARREARS`, `ONE_TIME_EARNING`, `ONE_TIME_DEDUCTION`, `REIMBURSEMENT` as separate lines (BR-09.06), plus `OVERTIME_HOURS` (hours, not money, at most 200, added to attendance overtime and paid only when overtime is enabled). Only `APPROVED` inputs count. Inputs are entered and decided only while the period is OPEN (`/api/v1/payroll-periods/{id}/inputs`, `/api/v1/payroll-inputs/{id}` PUT, `/approve|reject|cancel`). Nobody enters inputs for themselves; the approver is neither the creator, the last editor nor the employee (`SELF_APPROVAL`); rejection needs a note.
8. **Overtime** (only if enabled): `hourly = monthly(base component) / (D × standard_hours)`; `ot_pay = hourly × overtime_hours × multiplier`.
9. `gross = Σ earnings`; `total_deductions = Σ employee deductions`; `net = gross − total_deductions` (BR-09.09); employer contributions reported separately, never subtracted. Apply net rounding; the rounding difference is stored as `rounding_adjustment` on the result and shown on the payslip as a separate row (not a component line).
10. Exceptions (BR-10.02):
    - BLOCKING: no salary assignment, net < 0, assignment's structure version is DRAFT or is not the version of its structure in effect on the assignment's start (RETIRED versions remain valid for their dates), currency ≠ company currency (BR-09.13), employee changed company data after snapshot (stale), unresolved calculation error.
    - WARNING: missing VERIFIED bank details, pending leave/correction requests in period, missing attendance days (policy ABSENT), net differs > 25 % from previous finalized month, joiner/leaver.
11. Snapshot (BR-09.08) stored on `payroll_results`: employee code/name/department/designation/location/bank last4, assignment(s), structure version items, settings version, D/employed/lop/payable days, leave & attendance counts, variable inputs, OT minutes, every line with formula text. This is the calculation trace (BR-09.07).

Runs never read live employee data after calculation; review/approval/payslips use the snapshot.

### 9.4 Run lifecycle (BR-09.10–09.12, BR-10)
```
DRAFT ─calculate─▶ CALCULATED ─submit─▶ SUBMITTED ─approve─▶ APPROVED ─finalize─▶ FINALIZED
  │                 │   ▲  ▲                │
  │                 │   │  └──recalculate───┘(only via reject/withdraw)
  │                 │   └── recalculate (new calculation_version)
  │                 ▼
  └──void──▶ VOID ◀─void── CALCULATED / REJECTED
SUBMITTED ─reject─▶ REJECTED ─recalculate─▶ CALCULATED
SUBMITTED ─withdraw─▶ CALCULATED
```
- One non-VOID REGULAR run per period. OFF_CYCLE runs are not supported in this version (422 `RUN_TYPE_UNSUPPORTED`); corrections go into the next month's inputs (ARREARS / ONE_TIME_DEDUCTION).
- Any unexpected error for one employee becomes a BLOCKING `CALCULATION_ERROR` for that employee; the rest of the run still calculates.
- `calculate` / `recalculate`: PAYROLL_ADMIN; period must be LOCKED (calculate auto-locks it). Recalculation increments `calculation_version`, results of earlier versions are kept (marked superseded), approval history is retained (BR-09.11).
- Acknowledging warnings needs `payroll_run:calculate` and a note; the preparer may acknowledge their own run's warnings, because approval by someone else is the second check.
- `submit`: no BLOCKING exceptions open; all WARNINGs acknowledged (resolve with note); not stale — the period must still be locked since the calculation (an unlock + relock forces recalculation) and no included employee, salary assignment or bank account may have changed after `calculated_at`, and the set of eligible employees must equal the set in the results (409 `RUN_STALE`). Salary assignments referenced by any result cannot be removed. Submission freezes the version. Recalculation supersedes the previous version's results and exceptions, so acknowledgements are given again.
- `approve` / `reject`: FINANCE. Separation of duties is read from the settings version stored on the run (not the live settings). With separation of duties, the approver must not be the user who created, calculated or submitted this run (BR-10.05). Reject requires comment; returns to rework (BR-10.06). Decision rows immutable (BR-10.04).
- `finalize`: PAYROLL_ADMIN or FINANCE after APPROVED. Uses the approved snapshot as is (no recalculation or re-check). One transaction: lock run, mark period FINALIZED, publish the in-process `PayrollRunFinalized` event whose synchronous listeners (payslip generation) run inside the same transaction, so any failure rolls finalization back (BR-14.06). FINALIZED is immutable (BR-09.12); DB trigger rejects UPDATE/DELETE of finalized results.
- Optimistic locking (`version`) on runs; concurrent transition ⇒ 409 `STALE_UPDATE`.
- API: `POST /payroll-periods/{id}/runs`, `/payroll-runs/{id}` + `/calculate|submit|withdraw|approve|reject|finalize|void`, `/results`, `/results/{employeeId}` (lines, snapshot, exceptions), `/exceptions`, `/history`, `/departments`; `POST /payroll-exceptions/{id}/acknowledge`.
- Totals per run: headcount, gross, deductions, employer contributions, net, by department (single currency).

---

## 10. Payslips (BR-11)
- Generated at finalization for each current result (BR-11.01), idempotently per (run, employee), by a synchronous listener inside the finalize transaction: PDF (OpenPDF) rendered from the snapshot — company, period, employee details, earnings, deductions, gross, net (+ in words), currency, payable/LOP days, masked bank (BR-11.02).
- Stored in `payslip_documents` (bytea, sha256, size, version, generated_at); `payslips` row: run, employee, version, status `GENERATED | PUBLISHED | SUPERSEDED`, published_at, `delivery_status` (BR-11.04).
- Publication per settings: immediately at finalization or when the employee's payment is PAID. PAYROLL_ADMIN may publish manually.
- Revision (after an adjustment off-cycle or a re-generation) creates version n+1 and marks the old one SUPERSEDED (BR-11.05).
- API: `GET /payroll-runs/{id}/payslips`, `POST /payroll-runs/{id}/payslips/publish`, `GET /employees/{id}/payslips`, `POST /payslips/{id}/regenerate` (re-renders the same snapshot as version n+1; publication status carries over), `GET /payslips/{id}/download`; self: `GET /me/payslips`, `GET /me/payslips/{id}/download`. Amounts in words use lakh/crore for INR and thousand/million otherwise.
- Employees see only their own PUBLISHED payslips (BR-11.03); downloads are streamed after an authorization check (no public URL), `Content-Disposition: attachment`, audited `PAYSLIP_DOWNLOADED`.

---

## 11. Payments (BR-12)
- From a FINALIZED run, FINANCE creates a **payment batch** (`idempotency_key` unique per company; repeat returns the existing batch) with one transaction per result where net > 0 (BR-12.01).
- Method per transaction: `BANK_TRANSFER | CASH | CHEQUE | OTHER` (BR-12.02); bank transfer requires VERIFIED bank details at batch creation, else the transaction is created as FAILED with reason `MISSING_BANK_DETAILS`.
- Batch status: `DRAFT → AUTHORIZED → PROCESSING → COMPLETED | PARTIALLY_FAILED`. Transaction status `PENDING → PROCESSING → PAID | FAILED` (BR-12.04).
- Authorize: FINANCE, separation of duties against the batch creator when enabled. Exports a bank file (CSV) — full account numbers decrypted only here, audited.
- Record outcomes: per transaction {status, reference, paid_at, failure_reason} or CSV reconciliation upload (F04). Amount is fixed from the snapshot; cannot be edited.
- Retry a FAILED transaction ⇒ new attempt row (`attempt_no + 1`), previous kept (BR-12.06).
- Payment state never alters payroll state (BR-12.05).
- Implementation notes:
  - One non-cancelled batch per run (409 `BATCH_EXISTS`); reusing an idempotency key for another run is 409 `IDEMPOTENCY_KEY_REUSED`. Only DRAFT batches can be cancelled (pending transactions become FAILED `BATCH_CANCELLED`).
  - Separation of duties for authorization follows the run's stored settings version. The bank file is never stored: it is regenerated on each download from PENDING/PROCESSING bank-transfer rows whose account is still VERIFIED (409 `NO_PENDING_TRANSFERS` otherwise), each reveal and download is audited. At authorization, pending transfers whose account is no longer VERIFIED fail with `ACCOUNT_CHANGED`. Text cells starting with = + - @ tab CR are prefixed with a quote; account numbers are exported verbatim. Paid dates use the company time zone.
  - Nobody records outcomes for, reconciles or retries their own salary payment (403 `SELF_ACTION_FORBIDDEN`).
  - Outcomes: PAID needs a reference for BANK_TRANSFER and CHEQUE; FAILED needs a reason; settled attempts are immutable (DB trigger). The batch moves AUTHORIZED → PROCESSING on the first outcome, and to COMPLETED / PARTIALLY_FAILED when nothing is pending; a retry reopens it to PROCESSING.
  - Retry: only the latest FAILED attempt; a bank-transfer retry still needs a VERIFIED account (422 `NO_VERIFIED_BANK_ACCOUNT`), otherwise choose CASH/CHEQUE/OTHER.
  - Reconciliation upload (CSV/XLSX: `transaction_id, status, reference, paid_date, failure_reason`) is all-or-nothing: any invalid row ⇒ 400 with row errors and nothing applied.
  - With `publish_payslips_on = PAYMENT_COMPLETION`, marking a payment PAID publishes that employee's payslip in the same transaction.
  - API: `POST /payroll-runs/{id}/payment-batches`, `/payment-batches` (+`/{id}`, `/transactions`, `/authorize`, `/cancel`, `/bank-file`, `/reconcile`), `/payments/{id}/outcome`, `/payments/{id}/retry`.

---

## 12. Dashboards, reports, notifications (BR-13)
- Dashboards are per role (E01, M01, H01, P01, F01, A01 → company admin; platform dashboard for Super Admin) and include only data allowed by permissions (BR-13.01–13.03).
  - Implementation: `GET /me/dashboard` (self scope: today's attendance, paid leave balances, latest published payslip, pending own requests, unread notifications and announcements) and `GET /dashboard`, whose sections appear only with their permission: `team` (team:read; whole reporting tree), `people` (employee:read), `leave` (leave:admin), `payroll` (payroll_run:read; oldest non-finalized period, else latest), `finance` (payment:read), `admin` (membership:manage).
- Reports are generated synchronously (V1 data sizes are small), persisted as `report_jobs` with the file, downloadable as **CSV, XLSX or PDF from every report screen** (docx note). Catalogue:
  - HR: headcount by department/location, joiners & leavers, employee master, leave balances, leave taken, attendance summary.
  - Manager: team attendance, team leave, team headcount.
  - Payroll: payroll register, component summary, department cost, variance vs previous period, exceptions.
  - Finance: payroll liability, payment status, bank reconciliation, employer cost.
  - Every report job is tenant-scoped and permission-checked at download (BR-13.04). Salary columns appear only for PAYROLL/FINANCE.
  - Implementation: `GET /reports/catalogue` (reports the caller may run), `POST /reports/{type}` `{format, audience?, parameters}`, `GET /reports` (own history, filtered by current permissions), `GET /reports/{id}/download`.
  - No report file is stored. A job records type, audience, format, parameters and row count; the file is regenerated at download from current data under the caller's current permissions (so no salary data accumulates at rest). Two downloads of one job can therefore differ (e.g. after more approvals or a recalculation); `rowCount` is the count at generation, and each file's subtitle carries its generation time. Generation and every download are audited.
  - TEAM audience covers the whole reporting tree below the manager (same as the team screens). FINANCE payroll reports need a FINALIZED run (422 `RUN_NOT_FINALIZED`); PAYROLL may preview any run and the subtitle says "not final".
  - Catalogue codes: HEADCOUNT, EMPLOYEE_MASTER, JOINERS_LEAVERS, LEAVE_BALANCES, LEAVE_TAKEN, ATTENDANCE_SUMMARY, TEAM_HEADCOUNT, PAYROLL_REGISTER, COMPONENT_SUMMARY, DEPARTMENT_COST, PAYROLL_VARIANCE, PAYROLL_EXCEPTIONS, PAYROLL_LIABILITY, PAYMENT_STATUS, BANK_RECONCILIATION. Text cells starting with = + - @ tab CR are quote-prefixed.
- Notifications: in-app (`notifications` per user) for leave requested (to the approver, or `leave:admin` holders when there is no manager) and decided, correction decided, run submitted (to `payroll_run:approve` holders except the submitter), run approved/rejected (to its preparers), payslip published, payment failed (to the employee). Invitations are delivered by their invite link, not in-app.
  - Delivery is best-effort: services publish a `Notify` event; a listener writes the rows after the business transaction commits, in its own transaction, in the same request thread (so the tenant context still applies). A failure is logged and never rolls back or fails the business action (BR-13.05); a crash between commit and delivery can lose a notification, which is acceptable for in-app hints because every item is also visible in its own screen. The outbox table stays reserved for external delivery (email) later.
  - Titles and messages are plain text (they can contain user-written comments) and must be rendered as text by clients.
  - Announcement read receipts are private to each reader (RLS); admins see no read counts.
  - API: `/me/notifications` (`?unreadOnly`), `/me/notifications/{id}/read`, `/me/notifications/read-all`, `/me/announcements` (+`/{id}/read`), `/announcements` (CRUD on drafts, `/{id}/publish|archive`). Announcements: HR/Admin publish to company/department audience; employees read.

---

## 13. Audit (BR-14.04–14.05)
- `audit_logs`: id, company_id (nullable for platform), actor_user_id, actor_membership_id, action, entity_type, entity_id, occurred_at (UTC), correlation_id, ip, user_agent, `changes` jsonb (before/after, sensitive fields masked), metadata.
- Written in the **same transaction** as the change (outbox not needed: same DB).
- Append-only: `payflow_app` has only INSERT/SELECT; a trigger rejects UPDATE/DELETE for all roles.
- Audited: auth events (login success/failure, password change), membership/role/invitation changes, company & payroll settings, org changes, employee create/update/status/bank, imports, attendance changes & corrections, leave policy/decisions/adjustments, salary component/structure/assignment changes, payroll transitions, approvals, payment changes, payslip generation/publication/download, report generation/download, sensitive views (salary, bank).

---

## 14. API conventions (from `shared_contract_conventions.json`)
- Base path `/api/v1`, JSON, UUID ids, dates `YYYY-MM-DD`, timestamps ISO-8601 UTC.
- Success envelope `{success, message, data, meta}`; pagination `page` (0-based), `size` (default 20, max 100), `sort=field,dir` with a whitelist per endpoint.
- Error envelope `{success:false, message, code, errors:[{field,message}], correlationId}`. Codes → HTTP: `VALIDATION_ERROR` 400, `UNAUTHENTICATED` 401, `FORBIDDEN` 403, `NOT_FOUND` 404, `CONFLICT` 409, `BUSINESS_RULE_VIOLATION` 422, `RATE_LIMITED` 429, `INTERNAL_ERROR` 500 (no internals leaked).
- Updates carry `version`; mismatch ⇒ 409 `STALE_UPDATE`.
- Idempotency-Key header honoured on payment batch creation, import confirm, run calculate.
- Endpoint paths follow the page contracts (`/me/*`, `/manager/*`, `/hr/*`, `/payroll/*`, `/finance/*`, `/admin/*`), with `/admin/*` served to COMPANY_ADMIN and `/platform/*` to SUPER_ADMIN (§17).
- OpenAPI 3 generated by springdoc; available at `/swagger-ui` in non-prod profiles.

---

## 15. Non-functional design
- **Stack**: Java 17, Spring Boot 4.2 (Spring Framework 7, Spring Security 7, Hibernate 7, Jackson 3), Spring Security, Spring Data JPA (Hibernate) + jOOQ-free native queries where needed, Flyway, PostgreSQL (Supabase), Caffeine, MapStruct, Bean Validation, springdoc-openapi, OpenPDF, Apache POI (XLSX), Commons CSV, Testcontainers + JUnit 5 + AssertJ + ArchUnit, JaCoCo, Spotless (google-java-format), SonarLint/Sonar config (`sonar-project.properties`).
- **Module boundaries** enforced by ArchUnit tests (package rules) — modules expose `api` packages only.
- **Transactions**: service layer; registration, import confirm, leave decision, correction approval, payroll calculate/finalize, payment batch creation are single transactions (BR-14.06).
- **Outbox**: `outbox_events` written in-transaction; a scheduled dispatcher (ShedLock-free single instance in V1, `FOR UPDATE SKIP LOCKED`) publishes to in-process listeners (notifications). Consumers idempotent.
- **Observability** (answer to docx q2): structured JSON logs (Logback + logstash-encoder), correlation id per request (`X-Correlation-Id`, MDC), no PII/secret logging (masking converter), Spring Boot Actuator (`health`, `info`, `metrics`, `prometheus`), Micrometer metrics for payroll calculation time and auth failures, Micrometer Tracing (OpenTelemetry bridge) ready.
- **Security headers**: strict CSP for the SPA, HSTS, `X-Content-Type-Options`, `Referrer-Policy`, CORS allow-list from config, CSRF protection for cookie-bearing refresh endpoint (SameSite=Strict + double-submit token header).
- **Rate limiting**: Bucket4j on auth endpoints.
- **File uploads**: size and type limits, magic-byte sniffing, filename sanitization; documents stored in DB `bytea` (V1) behind authorization; no public URLs (H08). Malware scanning is a documented extension point (no scanner in V1).
- **Backups** (BR-14.07): rely on Supabase daily backups/PITR; restore procedure documented in `docs/OPERATIONS.md`.
- **Configuration**: 12-factor; secrets only from env (`.env` git-ignored, `.env.example` committed).
- **DB roles**: `payflow_migrator` (owns schema `payflow`, runs Flyway), `payflow_app` (DML only on `payflow` tables, no DDL, no BYPASSRLS, no grants on `public`/`auth`/`storage` objects) and `payflow_definer` (NOLOGIN, owns the definer functions; see §2.5). Role/schema bootstrap SQL lives in `backend/db/bootstrap/`.

---

## 16. Frontend behaviour (summary)
- React + Vite + TypeScript + Tailwind; TanStack Query for server state; React Router; forms use native input constraints, with the server as the authority on validation (its field errors are shown next to the inputs); access token kept in memory, refresh via cookie.
- Two entries: the public landing page is a static page at `/` (`frontend/index.html`); the React app (`frontend/app.html`) serves `/app`, `/login`, `/register` and `/invite`. Hosting rule: `OPERATIONS.md` §3.
- A form sends the `version` of the record as it was when the form opened, so an edit based on old data gets 409 `STALE_UPDATE`.
- A failed sign-out keeps the user signed in and says so; it never shows the login page while the refresh cookie is still valid.
- Navigation is derived from the `/auth/me` permissions list, but every screen tolerates 403 (hidden UI is not security, BR-03.05).
- Every screen handles LOADING / EMPTY / ERROR / FORBIDDEN / NOT_FOUND states (page contracts `uiStates`).
- Money formatted from decimal strings with `Intl.NumberFormat` (no float arithmetic in the client).
- Company switcher for multi-company users.
- Every report screen has a download button (CSV / XLSX / PDF).

---

## 17. Deviations from the source material (and why)

| Source says | This spec | Reason |
|---|---|---|
| Contracts' `super_admin` owns company settings, payroll settings, roles, audit (A02–A06) | Those are **COMPANY_ADMIN** (`/admin/*`); Super Admin only manages tenants/platform (`/platform/*`) | Multi-tenancy (BR-01.01, BR-03.01): a platform operator should not administer or read tenant data. |
| Access matrix: HR changes salary structure; Payroll Manager cannot | **PAYROLL_ADMIN** owns components/structures/assignments; HR read-only | Contracts P02/P03 + workflow diagram ("Payroll Admin Maintains Salary"); keeps comp changes with the payroll owner. |
| Access matrix: nobody manages application users | COMPANY_ADMIN manages memberships/roles/invitations | Needed for onboarding step 5 and BR-03.07. |
| Access matrix: Admin can view employees but nothing else editable | Kept: Admin is read-only on workforce & payroll | Matches docx ("Admin [view]"). |
| Docx: "Employee tab my salary → remove" (E06) | **No "My Salary" page for employees**; salary visible to employees only through published payslips | User's own latest note. `/me/salary*` endpoints are not implemented. |
| Contracts: payroll run states include PAYMENT_PENDING, PAID, PUBLISHED, CLOSED | Run states DRAFT/CALCULATED/SUBMITTED/APPROVED/FINALIZED/REJECTED/VOID; payment & publication tracked separately | BR-12.05: payment status must be independent of payroll state. |
| Contracts: employee email "unique" globally | Unique **per company** | BR-05.03; same person can work for two tenants. |
| Contracts: departmentId/designationId required on employee create | Optional | BR-05.02 says optional; import/self-onboarding may not know them yet. |
| Contracts: custom roles (A03 create/update roles) | V1 ships fixed system roles with a read-only permission matrix | Keeps authorization auditable and the matrix testable; custom roles are a planned extension. |
| Contracts: E07 announcements | Included (HR/Admin publish, employees read) | – |
| Contracts: tax identifiers, statutory settings (A05) | Not modelled beyond optional encrypted PAN/tax-id field on employee | BR-15.01. |
| Contracts: malware scan for documents | Extension point only | No scanner available in V1. |
| §15: `payflow_app` has no access to `public` | `payflow_app` keeps the default `USAGE` on `public` that Supabase grants to `PUBLIC`; it holds no privileges on any object there and its `search_path` is `payflow` only | Revoking `PUBLIC` usage on Supabase's managed `public` schema risks breaking platform roles; the remaining privilege exposes nothing. |
| §2.4 lockout per account | Per email+IP throttle at 5 failures; account-wide lock only at 20 | An account-wide lock at 5 lets anyone lock a victim out; the higher backstop still stops slow credential stuffing. |
| §15 originally targeted Spring Boot 3.x | Spring Boot 4.2 on Java 17; OpenPDF pinned to 2.0.x (newer lines need Java 21) | Current supported Boot line; Java 17 is the installed JDK. |
| Onboarding guide example passwords/emails | Seed data uses demo companies "Northwind Labs" and "Acme Retail" | Avoid realistic-looking personal data; two tenants make isolation demonstrable (Appendix A #2). |

---

## 18. Acceptance checklist (BRD Appendix A, made testable)
1. Register → user, company, COMPANY_ADMIN membership created atomically; failure in any insert leaves no rows; wizard resumes at saved step after re-login.
2. Two seeded companies: every API of company A called with company B's ids returns 404; RLS test with `app.company_id` of A returns zero B rows on every tenant table.
3. HR creates employees manually and via import with preview errors per row; confirm reports received/valid/invalid/created/skipped.
4. Salary revision creates a new assignment; old assignment closed, still readable; a payroll for a period spanning the revision uses segment proration.
5. Attendance and approved leave appear in payroll readiness before calculation; pending items are warnings.
6. Run calculation produces lines + snapshot; gross = Σ earnings, net = gross − deductions; recomputing from snapshot is deterministic.
7. Submit → Finance approve (different user) → finalize; finalized results reject UPDATE at DB level.
8. Payslips generated at finalization; employee sees only own published payslips; another employee's payslip id ⇒ 404.
9. Payment batch independent of run status; failed payment retry keeps prior attempt.
10. Every action in §13 produces an audit row with actor, company, action, entity, timestamp; audit rows cannot be updated.
