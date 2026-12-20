create table payflow.departments (
    id               uuid primary key default gen_random_uuid(),
    company_id       uuid        not null references payflow.companies (id),
    code             text,
    name             text        not null,
    description      text,
    parent_id        uuid,
    head_employee_id uuid,
    status           text        not null default 'ACTIVE',
    archived_at      timestamptz,
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    version          bigint      not null default 0,
    constraint departments_name_length check (char_length(btrim(name)) between 2 and 80),
    constraint departments_code_format check (code is null or code ~ '^[A-Z0-9_-]{2,20}$'),
    constraint departments_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint departments_archive_consistent check ((status = 'ARCHIVED') = (archived_at is not null)),
    constraint departments_not_own_parent check (parent_id is null or parent_id <> id),
    constraint departments_company_id_unique unique (company_id, id),
    constraint departments_parent_fk foreign key (company_id, parent_id)
        references payflow.departments (company_id, id)
);

create unique index departments_company_name_unique on payflow.departments (company_id, lower(name));
create unique index departments_company_code_unique on payflow.departments (company_id, code) where code is not null;

create table payflow.job_levels (
    id         uuid primary key default gen_random_uuid(),
    company_id uuid        not null references payflow.companies (id),
    code       text        not null,
    name       text        not null,
    rank       integer     not null,
    status     text        not null default 'ACTIVE',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    version    bigint      not null default 0,
    constraint job_levels_code_format check (code ~ '^[A-Z0-9_-]{1,20}$'),
    constraint job_levels_name_length check (char_length(btrim(name)) between 1 and 80),
    constraint job_levels_rank_range check (rank between 1 and 100),
    constraint job_levels_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint job_levels_company_code_unique unique (company_id, code),
    constraint job_levels_company_id_unique unique (company_id, id)
);

create table payflow.designations (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid        not null references payflow.companies (id),
    code         text,
    title        text        not null,
    description  text,
    job_level_id uuid,
    status       text        not null default 'ACTIVE',
    archived_at  timestamptz,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    version      bigint      not null default 0,
    constraint designations_title_length check (char_length(btrim(title)) between 2 and 80),
    constraint designations_code_format check (code is null or code ~ '^[A-Z0-9_-]{2,20}$'),
    constraint designations_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint designations_archive_consistent check ((status = 'ARCHIVED') = (archived_at is not null)),
    constraint designations_company_id_unique unique (company_id, id),
    constraint designations_job_level_fk foreign key (company_id, job_level_id)
        references payflow.job_levels (company_id, id)
);

create unique index designations_company_title_unique on payflow.designations (company_id, lower(title));
create unique index designations_company_code_unique on payflow.designations (company_id, code) where code is not null;

create table payflow.locations (
    id            uuid primary key default gen_random_uuid(),
    company_id    uuid        not null references payflow.companies (id),
    name          text        not null,
    address_line1 text,
    address_line2 text,
    city          text,
    state         text,
    postal_code   text,
    country_code  char(2),
    timezone      text        not null,
    status        text        not null default 'ACTIVE',
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now(),
    version       bigint      not null default 0,
    constraint locations_name_length check (char_length(btrim(name)) between 2 and 80),
    constraint locations_country_format check (country_code is null or country_code ~ '^[A-Z]{2}$'),
    constraint locations_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint locations_company_id_unique unique (company_id, id)
);

create unique index locations_company_name_unique on payflow.locations (company_id, lower(name));

create table payflow.holidays (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid        not null references payflow.companies (id),
    holiday_date date        not null,
    name         text        not null,
    location_id  uuid,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    version      bigint      not null default 0,
    constraint holidays_name_length check (char_length(btrim(name)) between 2 and 80),
    constraint holidays_location_fk foreign key (company_id, location_id)
        references payflow.locations (company_id, id),
    constraint holidays_unique unique nulls not distinct (company_id, holiday_date, location_id)
);

create table payflow.work_schedules (
    id               uuid primary key default gen_random_uuid(),
    company_id       uuid        not null references payflow.companies (id),
    name             text        not null,
    timezone         text        not null,
    working_days     smallint    not null default 31,
    expected_minutes integer     not null default 480,
    is_default       boolean     not null default false,
    status           text        not null default 'ACTIVE',
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    version          bigint      not null default 0,
    constraint work_schedules_name_length check (char_length(btrim(name)) between 2 and 80),
    constraint work_schedules_days_range check (working_days between 1 and 127),
    constraint work_schedules_minutes_range check (expected_minutes between 1 and 1440),
    constraint work_schedules_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint work_schedules_default_active check (not is_default or status = 'ACTIVE'),
    constraint work_schedules_company_id_unique unique (company_id, id)
);

create unique index work_schedules_company_name_unique on payflow.work_schedules (company_id, lower(name));
create unique index work_schedules_one_default on payflow.work_schedules (company_id) where is_default;

create table payflow.stored_files (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid        not null references payflow.companies (id),
    employee_id  uuid,
    purpose      text        not null,
    file_name    text        not null,
    content_type text        not null,
    size_bytes   bigint      not null,
    sha256       text        not null,
    content      bytea       not null,
    created_by   uuid references payflow.users (id),
    created_at   timestamptz not null default now(),
    constraint stored_files_purpose_valid check (purpose in ('EMPLOYEE_DOCUMENT', 'PAYSLIP', 'REPORT', 'IMPORT', 'BANK_FILE')),
    constraint stored_files_size_range check (size_bytes between 1 and 10485760),
    constraint stored_files_size_matches check (octet_length(content) = size_bytes),
    constraint stored_files_sha_format check (sha256 ~ '^[0-9a-f]{64}$'),
    constraint stored_files_company_id_unique unique (company_id, id)
);

create index stored_files_company_employee_idx on payflow.stored_files (company_id, employee_id);

create trigger departments_touch before update on payflow.departments
    for each row execute function payflow.touch_updated_at();
create trigger job_levels_touch before update on payflow.job_levels
    for each row execute function payflow.touch_updated_at();
create trigger designations_touch before update on payflow.designations
    for each row execute function payflow.touch_updated_at();
create trigger locations_touch before update on payflow.locations
    for each row execute function payflow.touch_updated_at();
create trigger holidays_touch before update on payflow.holidays
    for each row execute function payflow.touch_updated_at();
create trigger work_schedules_touch before update on payflow.work_schedules
    for each row execute function payflow.touch_updated_at();
create trigger stored_files_immutable before update on payflow.stored_files
    for each row execute function payflow.reject_mutation();
