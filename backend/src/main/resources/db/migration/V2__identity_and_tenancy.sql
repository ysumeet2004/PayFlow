create table payflow.users (
    id                  uuid primary key default gen_random_uuid(),
    email               text        not null,
    full_name           text        not null,
    password_hash       text        not null,
    status              text        not null default 'ACTIVE',
    platform_role       text,
    failed_login_count  integer     not null default 0,
    locked_until        timestamptz,
    last_login_at       timestamptz,
    password_changed_at timestamptz not null default now(),
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now(),
    version             bigint      not null default 0,
    constraint users_email_lowercase check (email = lower(btrim(email))),
    constraint users_email_format check (email ~ '^[^@\s]+@[^@\s]+\.[^@\s]+$'),
    constraint users_full_name_length check (char_length(btrim(full_name)) between 2 and 120),
    constraint users_status_valid check (status in ('ACTIVE', 'LOCKED', 'DISABLED')),
    constraint users_platform_role_valid check (platform_role is null or platform_role = 'SUPER_ADMIN'),
    constraint users_failed_login_count_non_negative check (failed_login_count >= 0),
    constraint users_email_unique unique (email)
);

create table payflow.companies (
    id                          uuid primary key default gen_random_uuid(),
    legal_name                  text,
    display_name                text        not null,
    industry                    text,
    size_band                   text,
    country_code                char(2),
    currency                    char(3)     not null default 'INR',
    timezone                    text        not null default 'Asia/Kolkata',
    financial_year_start_month  smallint    not null default 4,
    address_line1               text,
    address_line2               text,
    city                        text,
    state                       text,
    postal_code                 text,
    registration_number         text,
    status                      text        not null default 'ACTIVE',
    onboarding_status           text        not null default 'IN_PROGRESS',
    onboarding_step             text        not null default 'COMPANY_DETAILS',
    onboarding_completed_steps  text[]      not null default '{}',
    onboarding_completed_at     timestamptz,
    created_by                  uuid references payflow.users (id),
    created_at                  timestamptz not null default now(),
    updated_at                  timestamptz not null default now(),
    version                     bigint      not null default 0,
    constraint companies_display_name_length check (char_length(btrim(display_name)) between 2 and 120),
    constraint companies_currency_format check (currency ~ '^[A-Z]{3}$'),
    constraint companies_country_format check (country_code is null or country_code ~ '^[A-Z]{2}$'),
    constraint companies_fy_month_range check (financial_year_start_month between 1 and 12),
    constraint companies_size_band_valid check (size_band is null or size_band in ('1-10', '11-50', '51-200', '201-500', '501-1000', '1000+')),
    constraint companies_status_valid check (status in ('ACTIVE', 'SUSPENDED', 'CLOSED')),
    constraint companies_onboarding_status_valid check (onboarding_status in ('NOT_STARTED', 'IN_PROGRESS', 'COMPLETED')),
    constraint companies_onboarding_step_valid check (onboarding_step in ('COMPANY_DETAILS', 'PAYROLL_SETTINGS', 'DEPARTMENTS', 'EMPLOYEES', 'ROLES', 'REVIEW')),
    constraint companies_onboarding_completed_consistent check ((onboarding_status = 'COMPLETED') = (onboarding_completed_at is not null))
);

create table payflow.roles (
    id          uuid primary key default gen_random_uuid(),
    code        text    not null,
    name        text    not null,
    description text    not null,
    system_role boolean not null default true,
    sort_order  integer not null,
    constraint roles_code_unique unique (code),
    constraint roles_code_format check (code ~ '^[A-Z_]+$')
);

create table payflow.permissions (
    id          uuid primary key default gen_random_uuid(),
    code        text not null,
    module      text not null,
    description text not null,
    constraint permissions_code_unique unique (code),
    constraint permissions_code_format check (code ~ '^[a-z_]+(:[a-z_]+)+$')
);

create table payflow.role_permissions (
    role_id       uuid not null references payflow.roles (id),
    permission_id uuid not null references payflow.permissions (id),
    primary key (role_id, permission_id)
);

create table payflow.memberships (
    id            uuid primary key default gen_random_uuid(),
    company_id    uuid        not null references payflow.companies (id),
    user_id       uuid        not null references payflow.users (id),
    employee_id   uuid,
    status        text        not null default 'ACTIVE',
    authz_version integer     not null default 1,
    invited_by    uuid references payflow.users (id),
    joined_at     timestamptz not null default now(),
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now(),
    version       bigint      not null default 0,
    constraint memberships_status_valid check (status in ('ACTIVE', 'SUSPENDED', 'REMOVED')),
    constraint memberships_authz_version_positive check (authz_version > 0),
    constraint memberships_company_user_unique unique (company_id, user_id),
    constraint memberships_company_id_unique unique (company_id, id)
);

create unique index memberships_company_employee_unique
    on payflow.memberships (company_id, employee_id) where employee_id is not null;
create index memberships_user_idx on payflow.memberships (user_id);

create table payflow.membership_roles (
    membership_id uuid        not null,
    role_id       uuid        not null references payflow.roles (id),
    company_id    uuid        not null,
    granted_by    uuid references payflow.users (id),
    granted_at    timestamptz not null default now(),
    primary key (membership_id, role_id),
    constraint membership_roles_membership_fk foreign key (company_id, membership_id)
        references payflow.memberships (company_id, id) on delete cascade
);

create index membership_roles_company_idx on payflow.membership_roles (company_id);

create table payflow.refresh_tokens (
    id            uuid primary key default gen_random_uuid(),
    user_id       uuid        not null references payflow.users (id),
    family_id     uuid        not null,
    token_hash    text        not null,
    company_id    uuid references payflow.companies (id),
    issued_at     timestamptz not null default now(),
    expires_at    timestamptz not null,
    rotated_at    timestamptz,
    revoked_at    timestamptz,
    revoke_reason text,
    replaced_by   uuid references payflow.refresh_tokens (id),
    user_agent    text,
    ip_address    inet,
    constraint refresh_tokens_hash_unique unique (token_hash),
    constraint refresh_tokens_expiry_after_issue check (expires_at > issued_at),
    constraint refresh_tokens_revoke_reason_valid check (revoke_reason is null or revoke_reason in ('ROTATED', 'LOGOUT', 'REUSE_DETECTED', 'PASSWORD_CHANGED', 'ACCOUNT_DISABLED', 'MEMBERSHIP_CHANGED'))
);

create index refresh_tokens_user_idx on payflow.refresh_tokens (user_id);
create index refresh_tokens_family_idx on payflow.refresh_tokens (family_id);

create table payflow.invitations (
    id          uuid primary key default gen_random_uuid(),
    company_id  uuid        not null references payflow.companies (id),
    email       text        not null,
    full_name   text,
    role_codes  text[]      not null,
    purpose     text        not null default 'MEMBER',
    employee_id uuid,
    token_hash  text        not null,
    status      text        not null default 'PENDING',
    expires_at  timestamptz not null,
    invited_by  uuid references payflow.users (id),
    accepted_by uuid references payflow.users (id),
    accepted_at timestamptz,
    revoked_at  timestamptz,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    version     bigint      not null default 0,
    constraint invitations_email_lowercase check (email = lower(btrim(email))),
    constraint invitations_roles_not_empty check (cardinality(role_codes) > 0),
    constraint invitations_purpose_valid check (purpose in ('MEMBER', 'SELF_ONBOARDING', 'COMPANY_ADMIN')),
    constraint invitations_status_valid check (status in ('PENDING', 'ACCEPTED', 'REVOKED', 'EXPIRED')),
    constraint invitations_accept_consistent check ((status = 'ACCEPTED') = (accepted_at is not null)),
    constraint invitations_token_hash_unique unique (token_hash),
    constraint invitations_company_id_unique unique (company_id, id)
);

create unique index invitations_pending_email_unique
    on payflow.invitations (company_id, email) where status = 'PENDING';

create table payflow.company_sequences (
    company_id uuid   not null references payflow.companies (id),
    seq_name   text   not null,
    next_value bigint not null default 1,
    primary key (company_id, seq_name),
    constraint company_sequences_positive check (next_value > 0)
);

create trigger users_touch before update on payflow.users
    for each row execute function payflow.touch_updated_at();
create trigger companies_touch before update on payflow.companies
    for each row execute function payflow.touch_updated_at();
create trigger memberships_touch before update on payflow.memberships
    for each row execute function payflow.touch_updated_at();
create trigger invitations_touch before update on payflow.invitations
    for each row execute function payflow.touch_updated_at();
