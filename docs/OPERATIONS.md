# PayFlow — Operations Guide

How to configure, run, migrate, test and operate the PayFlow backend. Business rules live in `BUSINESS_LOGIC.md`.

## 1. Components

| Part | Technology | Notes |
|---|---|---|
| API | Spring Boot 4.2, Java 17, single jar | Stateless; JWT access token + rotating refresh cookie |
| Database | Supabase Postgres, schema `payflow` | Row-level security on every tenant table |
| Migrations | Flyway (`backend/src/main/resources/db/migration`) | Run as `payflow_migrator` at startup |
| Frontend | Static landing page + React app, built by Vite (`frontend/`) | Talks to `/api/v1` through the Vite proxy in development |

### Database roles

| Role | Login | Purpose |
|---|---|---|
| `payflow_migrator` | yes | Owns the schema, runs Flyway. Never used by request traffic. |
| `payflow_app` | yes | Runtime role. Subject to RLS; cannot bypass it; `DELETE` only where granted explicitly. |
| `payflow_definer` | no | Owns the `SECURITY DEFINER` functions (auth lookups, platform operations, outbox). |

Every transaction sets `app.company_id`, `app.user_id`, `app.employee_id`, `app.scope` (`SELF` on `/api/v1/me/**`) with `set_config(..., true)`, so the context dies with the transaction.

## 2. Configuration

All settings come from environment variables. Copy `.env.example` to `.env` (gitignored) and fill it in. Never commit `.env` or print its values.

| Variable | Required | Default | Meaning |
|---|---|---|---|
| `DB_HOST`, `DB_PORT`, `DB_NAME` | yes | – | Postgres (Supabase pooler, session mode, `sslmode=require`) |
| `DB_MIGRATOR_USER`, `DB_MIGRATOR_PASSWORD` | yes | – | Flyway credentials |
| `DB_APP_USER`, `DB_APP_PASSWORD` | yes | – | Runtime credentials |
| `DB_POOL_SIZE` | no | 8 | Hikari pool size |
| `FLYWAY_ENABLED` | no | true | Set `false` when migrations are run by a separate job |
| `JWT_SECRET` | yes | – | HMAC key for access tokens, at least 32 random bytes (base64) |
| `PAYFLOW_DATA_KEY`, `PAYFLOW_DATA_KEY_ID` | yes | key id `k1` | AES-256-GCM key for bank account numbers and tax ids |
| `REFRESH_COOKIE_SECURE` | no | true | Set `false` only for plain-HTTP local development |
| `REGISTRATIONS_PER_HOUR` | no | 5 | Self-service sign-ups per IP per hour |
| `CORS_ALLOWED_ORIGINS` | no | `http://localhost:5173` | Comma-separated |
| `PUBLIC_APP_URL` | no | `http://localhost:5173` | Base of invitation links |
| `API_DOCS_ENABLED` | no | false | Exposes `/v3/api-docs` and Swagger UI |
| `FORWARD_HEADERS_STRATEGY` | no | none | `framework` behind a trusted proxy |
| `PORT` | no | 8080 | HTTP port |
| `PLATFORM_E2E_EMAIL`, `PLATFORM_E2E_PASSWORD` | E2E only | – | Test Super Admin used by `scripts/e2e/platform.mjs` |

### Generating secrets

```bash
openssl rand -base64 48   # JWT_SECRET
openssl rand -base64 32   # PAYFLOW_DATA_KEY (exactly 32 bytes once decoded)
```

### Data key and rotation
Each encrypted value (bank account numbers, tax ids) records the id of the key that sealed it. The cipher holds one **active** key, used for all new encryption, and any number of **previous** keys, used only to decrypt.

| Variable | Meaning |
|---|---|
| `PAYFLOW_DATA_KEY`, `PAYFLOW_DATA_KEY_ID` | Active key (base64, 32 bytes) and its id |
| `PAYFLOW_DATA_KEYS_PREVIOUS` | Comma-separated `id:base64` pairs of retired keys still needed for decryption |

Startup fails if a key is not 256 bits, if an id appears twice, or if the previous-keys list is malformed.

Rotation procedure:
1. Generate a new key (`openssl rand -base64 32`) and pick a new id. Never reuse an id.
2. Deploy with the new key as active and the old pair added to `PAYFLOW_DATA_KEYS_PREVIOUS`.
3. As a Super Admin, call `GET /api/v1/platform/data-key`. It shows rows per key id; `unreadable` must be 0.
4. Call `POST /api/v1/platform/data-key/rotate` with `{"confirmKeyId": "<active id>"}`. It goes company by company, re-encrypting in batches of 200 inside each company's tenant context, and writes a `DATA_KEY_ROTATED` audit event for each company. It is idempotent and safe to repeat: every batch commits, so an HTTP or proxy timeout is not a failure. Call it again until `pending` is 0. Per-company failures are listed and do not stop the others.
5. When `pending` is 0, remove the old pair from `PAYFLOW_DATA_KEYS_PREVIOUS` and redeploy. Keep a secure offline copy of retired keys for as long as backups taken before the rotation are kept.

The rotation updates rows with the transaction setting `app.maintenance = REKEY`. That setting makes the `touch_updated_at` trigger keep `updated_at` (V23), so a calculated payroll run does not become `RUN_STALE` just because data was re-encrypted.

## 3. Running locally

```bash
scripts/backend-local.sh start    # build (skip tests), start the jar, wait for "Started"
scripts/backend-local.sh stop
```

Frontend:

```bash
cd frontend
npm install
npm run dev       # http://localhost:5173, proxies /api to port 8080
npm run build     # writes dist/
```

**Hosting the frontend.** `dist/` holds two pages. The host must:
1. serve `index.html` at `/`, and existing files as they are;
2. answer `/app`, `/login`, `/register`, `/invite` and every path below them with `app.html` (status 200, not a redirect). Without this, invitation links and page reloads fail. The dev and preview servers do it in `vite.config.ts`;
3. pass `/api` to the backend on the same origin, because the refresh cookie is `SameSite=Strict`.

nginx example:

```nginx
location /api/ { proxy_pass http://127.0.0.1:8080; }
location ~ ^/(app|login|register|invite)(/|$) { rewrite ^ /app.html break; }
location / { try_files $uri $uri/ =404; }
```

- The log goes to `logs/run.log` and the PID to `logs/backend.pid`.
- For HTTP development, start with `REFRESH_COOKIE_SECURE=false`. For E2E runs, also set `REGISTRATIONS_PER_HOUR=200`.
- Health: `GET /actuator/health` (liveness and readiness). The other actuator endpoints need `SUPER_ADMIN`.

## 4. Migrations

- Files are `V<n>__<name>.sql`, applied in order at startup. Flyway validates checksums.
- **Never edit an applied migration.** Add a new version. Editing one fails startup with a checksum error.
- Every new tenant table needs:
  - `company_id`;
  - RLS enabled, with the tenant policy plus the self-scope policy if it is employee-owned;
  - `payflow_app` grants: `DELETE` only when the module deletes rows;
  - a composite `(company_id, id)` key for tenant-safe foreign keys.
- After a schema change, run the Supabase security and performance advisors.

## 5. Tests

| Suite | Command | What it covers |
|---|---|---|
| Unit and architecture | `cd backend && mvn test` | Payroll engine, salary calculator, number words, crypto, error translation, ArchUnit module rules |
| End-to-end | `scripts/e2e/run-all.sh` (backend running) | Each suite registers fresh companies and checks a feature through the HTTP API: auth, onboarding, people, compensation, import, self-onboarding, attendance, leave, payroll, payments, notifications, reports and dashboards, platform |
| Single suite | `node scripts/e2e/<suite>.mjs` | |

The E2E suites create real rows in the configured database. Run them only against a test instance.

## 6. Quality gate (Sonar)

`sonar-project.properties` sits at the repository root, and the Maven Sonar plugin is configured as well.

```bash
cd backend
mvn -B verify                                # tests + JaCoCo report (target/site/jacoco/jacoco.xml)
mvn -B sonar:sonar -Dsonar.host.url=$SONAR_HOST_URL -Dsonar.token=$SONAR_TOKEN
```

The quality gate is awaited (`sonar.qualitygate.wait=true`). Controllers, DTOs and configuration records are excluded from coverage, because E2E suites cover them.

## 7. Security operations

- **Super Admin.** Grant or revoke this platform role only through a reviewed SQL change on `payflow.users.platform_role`. No API changes it. Super Admins manage tenants through `/api/v1/platform/*` and cannot read tenant workforce or payroll data.
  - After revoking the role, the user keeps `/platform/**` and `/actuator/**` access for up to the 30-second authorization cache TTL.
  - The platform definer functions re-check the role on every call. For an immediate cut-off, restart the instances.
- **Invitation links.** `POST /platform/companies` returns the first admin's invitation link, which contains the raw token. Do not enable request or response body logging, or actuator `httpexchanges`, for `/api/v1/platform/companies` and `/api/v1/invitations`. The frontend shows the link once and never stores it.
- **Suspending a company:** `POST /api/v1/platform/companies/{id}/status`.
  - The instance that made the change refuses that company's tokens immediately.
  - Other instances refuse them within the 30-second authorization cache TTL.
- **Refresh-token reuse.** Reusing a refresh token revokes the whole token family and writes `REFRESH_TOKEN_REUSE_DETECTED` to the audit log. A spike in these events means stolen cookies.
- **Audit log.** `audit_logs` is append-only: a trigger rejects UPDATE and DELETE for every role. Sensitive reads are audited: bank reveals, bank-file and payslip downloads, and report downloads.
- **Files.**
  - Payslip PDFs are stored with a SHA-256 hash.
  - Bank files and reports are never stored; they are regenerated on download.
  - CSV and XLSX exports neutralize spreadsheet formulas.
- **Rate limits.** Login, registration, invitation acceptance and refresh are rate-limited per IP or per account. Failed logins lock the account temporarily.

## 8. Troubleshooting

| Symptom | Likely cause |
|---|---|
| Startup fails with "Validate failed: Migration checksum mismatch" | An applied migration file was edited. Restore it and put the change in a new version. |
| API returns 404 for a row that exists | RLS hid it: wrong company, a self-scope endpoint reading someone else's data, or a missing grant (SQLSTATE 42501 maps to 404). |
| API returns 409 `PERIOD_LOCKED` or `IMMUTABLE_RECORD` | A database guard trigger refused the change. Unlock the period, or create a new version. |
| 401 `TOKEN_STALE` right after a role change | Working as intended: role changes bump `authz_version`. The client should refresh. |
| 403 `COMPANY_SUSPENDED` | The company was suspended by a platform operator. |
| Notification missing | Notifications are written after commit on a best-effort basis. Look for `Notification ... was not delivered` in the log. The business record itself is always correct. |
