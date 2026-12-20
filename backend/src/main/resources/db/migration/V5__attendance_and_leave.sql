create table payflow.attendance_records (
    id               uuid primary key default gen_random_uuid(),
    company_id       uuid        not null,
    employee_id      uuid        not null,
    work_date        date        not null,
    status           text        not null,
    clock_in_at      timestamptz,
    clock_out_at     timestamptz,
    worked_minutes   integer     not null default 0,
    overtime_minutes integer     not null default 0,
    source           text        not null,
    leave_request_id uuid,
    note             text,
    recorded_by      uuid references payflow.users (id),
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    version          bigint      not null default 0,
    constraint attendance_status_valid check (status in ('PRESENT', 'ABSENT', 'HALF_DAY', 'HOLIDAY', 'WEEKEND', 'ON_LEAVE')),
    constraint attendance_source_valid check (source in ('WEB', 'MANUAL', 'IMPORT', 'CORRECTION', 'LEAVE')),
    constraint attendance_clock_order check (clock_out_at is null or clock_in_at is null or clock_out_at >= clock_in_at),
    constraint attendance_clock_out_needs_in check (clock_out_at is null or clock_in_at is not null),
    constraint attendance_worked_range check (worked_minutes between 0 and 1440),
    constraint attendance_overtime_range check (overtime_minutes between 0 and 1440),
    constraint attendance_leave_source check ((source = 'LEAVE') = (leave_request_id is not null)),
    constraint attendance_employee_date_unique unique (company_id, employee_id, work_date),
    constraint attendance_company_id_unique unique (company_id, id),
    constraint attendance_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id)
);

create index attendance_company_date_idx on payflow.attendance_records (company_id, work_date);

create table payflow.attendance_corrections (
    id                     uuid primary key default gen_random_uuid(),
    company_id             uuid        not null,
    employee_id            uuid        not null,
    work_date              date        not null,
    attendance_id          uuid,
    original_values        jsonb,
    requested_status       text        not null,
    requested_clock_in_at  timestamptz,
    requested_clock_out_at timestamptz,
    reason                 text        not null,
    status                 text        not null default 'PENDING',
    approver_employee_id   uuid,
    decided_by             uuid references payflow.users (id),
    decided_at             timestamptz,
    decision_comment       text,
    created_by             uuid references payflow.users (id),
    created_at             timestamptz not null default now(),
    updated_at             timestamptz not null default now(),
    version                bigint      not null default 0,
    constraint corrections_requested_status_valid check (requested_status in ('PRESENT', 'ABSENT', 'HALF_DAY')),
    constraint corrections_clock_order check (requested_clock_out_at is null or requested_clock_in_at is null or requested_clock_out_at >= requested_clock_in_at),
    constraint corrections_reason_length check (char_length(btrim(reason)) between 5 and 500),
    constraint corrections_status_valid check (status in ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    constraint corrections_decision_consistent check ((status in ('APPROVED', 'REJECTED')) = (decided_at is not null and decided_by is not null)),
    constraint corrections_rejection_comment check (status <> 'REJECTED' or char_length(btrim(coalesce(decision_comment, ''))) > 0),
    constraint corrections_company_id_unique unique (company_id, id),
    constraint corrections_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id),
    constraint corrections_attendance_fk foreign key (company_id, attendance_id)
        references payflow.attendance_records (company_id, id),
    constraint corrections_approver_fk foreign key (company_id, approver_employee_id)
        references payflow.employees (company_id, id)
);

create unique index corrections_one_pending_per_day on payflow.attendance_corrections (company_id, employee_id, work_date) where status = 'PENDING';
create index corrections_approver_idx on payflow.attendance_corrections (company_id, approver_employee_id, status);

create table payflow.leave_types (
    id                uuid primary key default gen_random_uuid(),
    company_id        uuid        not null references payflow.companies (id),
    code              text        not null,
    name              text        not null,
    paid              boolean     not null,
    requires_approval boolean     not null default true,
    allow_half_day    boolean     not null default true,
    color             text        not null default '#64748b',
    status            text        not null default 'ACTIVE',
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    version           bigint      not null default 0,
    constraint leave_types_code_format check (code ~ '^[A-Z0-9_]{2,10}$'),
    constraint leave_types_name_length check (char_length(btrim(name)) between 2 and 60),
    constraint leave_types_color_format check (color ~ '^#[0-9a-fA-F]{6}$'),
    constraint leave_types_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint leave_types_company_code_unique unique (company_id, code),
    constraint leave_types_company_id_unique unique (company_id, id)
);

create table payflow.leave_policy_versions (
    id                   uuid primary key default gen_random_uuid(),
    company_id           uuid         not null,
    leave_type_id        uuid         not null,
    version_no           integer      not null,
    effective_from       date         not null,
    effective_to         date,
    entitlement_days     numeric(6, 2),
    accrual              text         not null default 'ANNUAL_UPFRONT',
    carry_forward_max    numeric(6, 2) not null default 0,
    allow_negative       boolean      not null default false,
    min_service_days     integer      not null default 0,
    max_consecutive_days integer,
    status               text         not null default 'DRAFT',
    activated_by         uuid references payflow.users (id),
    activated_at         timestamptz,
    created_by           uuid references payflow.users (id),
    created_at           timestamptz  not null default now(),
    updated_at           timestamptz  not null default now(),
    version              bigint       not null default 0,
    constraint leave_policy_version_positive check (version_no > 0),
    constraint leave_policy_range_valid check (effective_to is null or effective_to >= effective_from),
    constraint leave_policy_entitlement_range check (entitlement_days is null or entitlement_days between 0 and 366),
    constraint leave_policy_accrual_valid check (accrual in ('ANNUAL_UPFRONT', 'MONTHLY', 'NONE')),
    constraint leave_policy_accrual_entitlement check ((accrual = 'NONE') = (entitlement_days is null)),
    constraint leave_policy_carry_range check (carry_forward_max between 0 and 366),
    constraint leave_policy_service_range check (min_service_days between 0 and 3650),
    constraint leave_policy_consecutive_range check (max_consecutive_days is null or max_consecutive_days between 1 and 366),
    constraint leave_policy_status_valid check (status in ('DRAFT', 'ACTIVE', 'RETIRED')),
    constraint leave_policy_activation_consistent check (status = 'DRAFT' or activated_at is not null),
    constraint leave_policy_type_version_unique unique (leave_type_id, version_no),
    constraint leave_policy_company_id_unique unique (company_id, id),
    constraint leave_policy_type_fk foreign key (company_id, leave_type_id)
        references payflow.leave_types (company_id, id),
    constraint leave_policy_no_active_overlap exclude using gist (
        company_id with =,
        leave_type_id with =,
        daterange(effective_from, effective_to, '[]') with &&
    ) where (status = 'ACTIVE')
);

create function payflow.guard_leave_policy_version() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if tg_op = 'DELETE' then
        if old.status <> 'DRAFT' then
            raise exception 'IMMUTABLE_RECORD: only draft leave policy versions can be deleted' using errcode = 'P0001';
        end if;
        return old;
    end if;
    if old.status = 'RETIRED' then
        raise exception 'IMMUTABLE_RECORD: retired leave policy versions cannot change' using errcode = 'P0001';
    end if;
    if old.status = 'ACTIVE' and (
        new.status not in ('ACTIVE', 'RETIRED')
        or new.leave_type_id <> old.leave_type_id
        or new.version_no <> old.version_no
        or new.effective_from <> old.effective_from
        or new.entitlement_days is distinct from old.entitlement_days
        or new.accrual <> old.accrual
        or new.carry_forward_max <> old.carry_forward_max
        or new.allow_negative <> old.allow_negative
        or new.min_service_days <> old.min_service_days
        or new.max_consecutive_days is distinct from old.max_consecutive_days
    ) then
        raise exception 'IMMUTABLE_RECORD: active leave policy versions can only be end-dated or retired' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create trigger leave_policy_versions_guard before update or delete on payflow.leave_policy_versions
    for each row execute function payflow.guard_leave_policy_version();

create table payflow.leave_requests (
    id                   uuid primary key default gen_random_uuid(),
    company_id           uuid         not null,
    employee_id          uuid         not null,
    leave_type_id        uuid         not null,
    policy_version_id    uuid,
    start_date           date         not null,
    end_date             date         not null,
    duration             text         not null default 'FULL_DAY',
    days                 numeric(6, 2) not null,
    reason               text         not null,
    status               text         not null default 'PENDING',
    approver_employee_id uuid,
    decided_by           uuid references payflow.users (id),
    decided_at           timestamptz,
    decision_comment     text,
    cancelled_by         uuid references payflow.users (id),
    cancelled_at         timestamptz,
    cancel_reason        text,
    created_by           uuid references payflow.users (id),
    created_at           timestamptz  not null default now(),
    updated_at           timestamptz  not null default now(),
    version              bigint       not null default 0,
    constraint leave_requests_date_order check (end_date >= start_date),
    constraint leave_requests_duration_valid check (duration in ('FULL_DAY', 'HALF_DAY_FIRST', 'HALF_DAY_SECOND')),
    constraint leave_requests_half_day_single check (duration = 'FULL_DAY' or start_date = end_date),
    constraint leave_requests_days_positive check (days > 0 and days <= 366),
    constraint leave_requests_reason_length check (char_length(btrim(reason)) between 3 and 500),
    constraint leave_requests_status_valid check (status in ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    constraint leave_requests_decision_consistent check (status = 'CANCELLED' or ((status in ('APPROVED', 'REJECTED')) = (decided_at is not null))),
    constraint leave_requests_rejection_comment check (status <> 'REJECTED' or char_length(btrim(coalesce(decision_comment, ''))) > 0),
    constraint leave_requests_cancel_consistent check ((status = 'CANCELLED') = (cancelled_at is not null)),
    constraint leave_requests_company_id_unique unique (company_id, id),
    constraint leave_requests_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id),
    constraint leave_requests_type_fk foreign key (company_id, leave_type_id)
        references payflow.leave_types (company_id, id),
    constraint leave_requests_policy_fk foreign key (company_id, policy_version_id)
        references payflow.leave_policy_versions (company_id, id),
    constraint leave_requests_approver_fk foreign key (company_id, approver_employee_id)
        references payflow.employees (company_id, id),
    constraint leave_requests_no_overlap exclude using gist (
        company_id with =,
        employee_id with =,
        daterange(start_date, end_date, '[]') with &&
    ) where (status in ('PENDING', 'APPROVED') and duration = 'FULL_DAY')
);

create index leave_requests_employee_idx on payflow.leave_requests (company_id, employee_id, start_date desc);
create index leave_requests_approver_idx on payflow.leave_requests (company_id, approver_employee_id, status);
create index leave_requests_status_dates_idx on payflow.leave_requests (company_id, status, start_date, end_date);

alter table payflow.attendance_records
    add constraint attendance_leave_request_fk foreign key (company_id, leave_request_id)
        references payflow.leave_requests (company_id, id);

create table payflow.leave_ledger_entries (
    id               uuid primary key default gen_random_uuid(),
    company_id       uuid         not null,
    employee_id      uuid         not null,
    leave_type_id    uuid         not null,
    leave_year       smallint     not null,
    entry_type       text         not null,
    days             numeric(6, 2) not null,
    accrual_month    smallint,
    leave_request_id uuid,
    reason           text,
    created_by       uuid references payflow.users (id),
    created_at       timestamptz  not null default now(),
    constraint ledger_year_range check (leave_year between 2000 and 2100),
    constraint ledger_entry_type_valid check (entry_type in ('OPENING', 'ACCRUAL', 'RESERVE', 'RELEASE', 'CONSUME', 'REVERSAL', 'ADJUSTMENT', 'CARRY_FORWARD', 'EXPIRE')),
    constraint ledger_days_nonzero check (days <> 0),
    constraint ledger_sign_rules check (
        (entry_type in ('OPENING', 'ACCRUAL', 'RELEASE', 'REVERSAL', 'CARRY_FORWARD') and days > 0)
        or (entry_type in ('RESERVE', 'CONSUME', 'EXPIRE') and days < 0)
        or entry_type = 'ADJUSTMENT'
    ),
    constraint ledger_accrual_month check ((entry_type = 'ACCRUAL') = (accrual_month is not null)),
    constraint ledger_accrual_month_range check (accrual_month is null or accrual_month between 0 and 12),
    constraint ledger_request_link check (entry_type not in ('RESERVE', 'RELEASE', 'CONSUME', 'REVERSAL') or leave_request_id is not null),
    constraint ledger_adjustment_reason check (entry_type <> 'ADJUSTMENT' or char_length(btrim(coalesce(reason, ''))) > 0),
    constraint ledger_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id),
    constraint ledger_type_fk foreign key (company_id, leave_type_id)
        references payflow.leave_types (company_id, id),
    constraint ledger_request_fk foreign key (company_id, leave_request_id)
        references payflow.leave_requests (company_id, id)
);

create unique index ledger_accrual_unique on payflow.leave_ledger_entries (company_id, employee_id, leave_type_id, leave_year, accrual_month) where entry_type = 'ACCRUAL';
create unique index ledger_opening_unique on payflow.leave_ledger_entries (company_id, employee_id, leave_type_id, leave_year) where entry_type = 'OPENING';
create unique index ledger_carry_unique on payflow.leave_ledger_entries (company_id, employee_id, leave_type_id, leave_year) where entry_type = 'CARRY_FORWARD';
create index ledger_balance_idx on payflow.leave_ledger_entries (company_id, employee_id, leave_type_id, leave_year);

create trigger attendance_touch before update on payflow.attendance_records
    for each row execute function payflow.touch_updated_at();
create trigger corrections_touch before update on payflow.attendance_corrections
    for each row execute function payflow.touch_updated_at();
create trigger leave_types_touch before update on payflow.leave_types
    for each row execute function payflow.touch_updated_at();
create trigger leave_policy_versions_touch before update on payflow.leave_policy_versions
    for each row execute function payflow.touch_updated_at();
create trigger leave_requests_touch before update on payflow.leave_requests
    for each row execute function payflow.touch_updated_at();
create trigger leave_ledger_immutable before update or delete on payflow.leave_ledger_entries
    for each row execute function payflow.reject_mutation();
