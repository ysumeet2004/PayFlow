create table payflow.employees (
    id                             uuid primary key default gen_random_uuid(),
    company_id                     uuid        not null references payflow.companies (id),
    employee_code                  text        not null,
    first_name                     text        not null,
    last_name                      text        not null,
    email                          text        not null,
    phone                          text,
    date_of_birth                  date,
    department_id                  uuid,
    designation_id                 uuid,
    location_id                    uuid,
    reporting_manager_id           uuid,
    employment_type                text        not null default 'FULL_TIME',
    employment_status              text        not null default 'ACTIVE',
    hire_date                      date,
    termination_date               date,
    termination_reason             text,
    payroll_eligible               boolean     not null default true,
    address_line1                  text,
    address_line2                  text,
    city                           text,
    state                          text,
    postal_code                    text,
    country_code                   char(2),
    emergency_contact_name         text,
    emergency_contact_relationship text,
    emergency_contact_phone        text,
    tax_id_encrypted               bytea,
    tax_id_last4                   text,
    tax_id_key_id                  text,
    onboarding_source              text        not null default 'MANUAL',
    review_note                    text,
    created_by                     uuid references payflow.users (id),
    created_at                     timestamptz not null default now(),
    updated_at                     timestamptz not null default now(),
    version                        bigint      not null default 0,
    constraint employees_code_format check (employee_code ~ '^[A-Za-z0-9_-]{1,20}$'),
    constraint employees_first_name_length check (char_length(btrim(first_name)) between 1 and 50),
    constraint employees_last_name_length check (char_length(btrim(last_name)) between 1 and 50),
    constraint employees_email_lowercase check (email = lower(btrim(email))),
    constraint employees_email_format check (email ~ '^[^@\s]+@[^@\s]+\.[^@\s]+$'),
    constraint employees_phone_format check (phone is null or phone ~ '^\+?[0-9 ()-]{6,20}$'),
    constraint employees_type_valid check (employment_type in ('FULL_TIME', 'PART_TIME', 'CONTRACT', 'INTERN')),
    constraint employees_status_valid check (employment_status in ('PENDING_REVIEW', 'ACTIVE', 'ON_LEAVE', 'NOTICE_PERIOD', 'TERMINATED')),
    constraint employees_hire_date_required check (employment_status = 'PENDING_REVIEW' or hire_date is not null),
    constraint employees_termination_consistent check ((employment_status = 'TERMINATED') = (termination_date is not null)),
    constraint employees_termination_after_hire check (termination_date is null or termination_date >= hire_date),
    constraint employees_not_own_manager check (reporting_manager_id is null or reporting_manager_id <> id),
    constraint employees_dob_reasonable check (date_of_birth is null or date_of_birth between date '1900-01-01' and current_date),
    constraint employees_country_format check (country_code is null or country_code ~ '^[A-Z]{2}$'),
    constraint employees_tax_id_consistent check ((tax_id_encrypted is null) = (tax_id_last4 is null)),
    constraint employees_onboarding_source_valid check (onboarding_source in ('MANUAL', 'IMPORT', 'SELF_ONBOARDING')),
    constraint employees_company_code_unique unique (company_id, employee_code),
    constraint employees_company_id_unique unique (company_id, id),
    constraint employees_department_fk foreign key (company_id, department_id)
        references payflow.departments (company_id, id),
    constraint employees_designation_fk foreign key (company_id, designation_id)
        references payflow.designations (company_id, id),
    constraint employees_location_fk foreign key (company_id, location_id)
        references payflow.locations (company_id, id),
    constraint employees_manager_fk foreign key (company_id, reporting_manager_id)
        references payflow.employees (company_id, id)
);

create unique index employees_company_email_unique on payflow.employees (company_id, email);
create index employees_company_department_idx on payflow.employees (company_id, department_id);
create index employees_company_manager_idx on payflow.employees (company_id, reporting_manager_id);
create index employees_company_status_idx on payflow.employees (company_id, employment_status);
create index employees_name_search_idx on payflow.employees (company_id, lower(first_name || ' ' || last_name));

create function payflow.prevent_manager_cycle() returns trigger
    language plpgsql
    set search_path = ''
as $$
declare
    cycle_found boolean;
begin
    if new.reporting_manager_id is null then
        return new;
    end if;
    with recursive chain (id, depth) as (
        select e.reporting_manager_id, 1
        from payflow.employees e
        where e.company_id = new.company_id and e.id = new.reporting_manager_id
        union all
        select e.reporting_manager_id, c.depth + 1
        from payflow.employees e
        join chain c on e.id = c.id and e.company_id = new.company_id
        where c.id is not null and c.depth < 64
    )
    select exists (select 1 from chain where id = new.id) into cycle_found;
    if cycle_found then
        raise exception 'MANAGER_CYCLE: reporting line would create a cycle' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create trigger employees_prevent_manager_cycle
    before insert or update of reporting_manager_id on payflow.employees
    for each row execute function payflow.prevent_manager_cycle();

alter table payflow.memberships
    add constraint memberships_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id);

alter table payflow.departments
    add constraint departments_head_employee_fk foreign key (company_id, head_employee_id)
        references payflow.employees (company_id, id);

alter table payflow.invitations
    add constraint invitations_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id);

alter table payflow.stored_files
    add constraint stored_files_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id);

create table payflow.employee_status_history (
    id             uuid primary key default gen_random_uuid(),
    company_id     uuid        not null,
    employee_id    uuid        not null,
    from_status    text,
    to_status      text        not null,
    effective_date date        not null,
    reason         text,
    changed_by     uuid references payflow.users (id),
    changed_at     timestamptz not null default now(),
    constraint employee_status_history_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id)
);

create index employee_status_history_employee_idx on payflow.employee_status_history (company_id, employee_id, changed_at desc);

create table payflow.employee_schedule_assignments (
    id             uuid primary key default gen_random_uuid(),
    company_id     uuid        not null,
    employee_id    uuid        not null,
    schedule_id    uuid        not null,
    effective_from date        not null,
    effective_to   date,
    created_by     uuid references payflow.users (id),
    created_at     timestamptz not null default now(),
    updated_at     timestamptz not null default now(),
    version        bigint      not null default 0,
    constraint employee_schedule_range_valid check (effective_to is null or effective_to >= effective_from),
    constraint employee_schedule_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id),
    constraint employee_schedule_schedule_fk foreign key (company_id, schedule_id)
        references payflow.work_schedules (company_id, id),
    constraint employee_schedule_no_overlap exclude using gist (
        company_id with =,
        employee_id with =,
        daterange(effective_from, effective_to, '[]') with &&
    )
);

create table payflow.employee_bank_accounts (
    id                         uuid primary key default gen_random_uuid(),
    company_id                 uuid        not null,
    employee_id                uuid        not null,
    account_holder_name        text        not null,
    account_number_encrypted   bytea       not null,
    account_number_last4       text        not null,
    key_id                     text        not null,
    bank_code                  text        not null,
    bank_name                  text        not null,
    status                     text        not null default 'PENDING_VERIFICATION',
    submitted_by               uuid references payflow.users (id),
    verified_by                uuid references payflow.users (id),
    verified_at                timestamptz,
    rejection_reason           text,
    created_at                 timestamptz not null default now(),
    updated_at                 timestamptz not null default now(),
    version                    bigint      not null default 0,
    constraint bank_accounts_holder_length check (char_length(btrim(account_holder_name)) between 2 and 120),
    constraint bank_accounts_last4_format check (account_number_last4 ~ '^[0-9A-Za-z]{2,4}$'),
    constraint bank_accounts_code_format check (bank_code ~ '^[A-Z0-9]{4,15}$'),
    constraint bank_accounts_status_valid check (status in ('PENDING_VERIFICATION', 'VERIFIED', 'REJECTED', 'SUPERSEDED')),
    constraint bank_accounts_verified_consistent check (status not in ('VERIFIED', 'SUPERSEDED') or verified_at is not null),
    constraint bank_accounts_rejection_reason check (status <> 'REJECTED' or rejection_reason is not null),
    constraint bank_accounts_company_id_unique unique (company_id, id),
    constraint bank_accounts_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id)
);

create unique index bank_accounts_one_verified on payflow.employee_bank_accounts (company_id, employee_id) where status = 'VERIFIED';
create unique index bank_accounts_one_pending on payflow.employee_bank_accounts (company_id, employee_id) where status = 'PENDING_VERIFICATION';

create table payflow.employee_import_batches (
    id             uuid primary key default gen_random_uuid(),
    company_id     uuid        not null references payflow.companies (id),
    file_name      text        not null,
    file_format    text        not null,
    status         text        not null default 'PREVIEWED',
    received_count integer     not null default 0,
    valid_count    integer     not null default 0,
    invalid_count  integer     not null default 0,
    created_count  integer,
    skipped_count  integer,
    uploaded_by    uuid references payflow.users (id),
    confirmed_by   uuid references payflow.users (id),
    confirmed_at   timestamptz,
    expires_at     timestamptz not null,
    created_at     timestamptz not null default now(),
    updated_at     timestamptz not null default now(),
    version        bigint      not null default 0,
    constraint import_batches_format_valid check (file_format in ('CSV', 'XLSX')),
    constraint import_batches_status_valid check (status in ('PREVIEWED', 'CONFIRMED', 'EXPIRED', 'CANCELLED')),
    constraint import_batches_counts_non_negative check (received_count >= 0 and valid_count >= 0 and invalid_count >= 0),
    constraint import_batches_counts_sum check (valid_count + invalid_count = received_count),
    constraint import_batches_confirm_consistent check ((status = 'CONFIRMED') = (confirmed_at is not null and created_count is not null and skipped_count is not null)),
    constraint import_batches_company_id_unique unique (company_id, id)
);

create table payflow.employee_import_rows (
    id          uuid primary key default gen_random_uuid(),
    company_id  uuid    not null,
    batch_id    uuid    not null,
    row_number  integer not null,
    data        jsonb   not null,
    errors      jsonb   not null default '[]',
    valid       boolean not null,
    employee_id uuid,
    version     bigint  not null default 0,
    constraint import_rows_row_number_positive check (row_number > 0),
    constraint import_rows_errors_array check (jsonb_typeof(errors) = 'array'),
    constraint import_rows_valid_consistent check (valid = (jsonb_array_length(errors) = 0)),
    constraint import_rows_batch_row_unique unique (batch_id, row_number),
    constraint import_rows_batch_fk foreign key (company_id, batch_id)
        references payflow.employee_import_batches (company_id, id) on delete cascade,
    constraint import_rows_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id)
);

create table payflow.employee_documents (
    id          uuid primary key default gen_random_uuid(),
    company_id  uuid        not null,
    employee_id uuid        not null,
    file_id     uuid        not null,
    category    text        not null,
    title       text        not null,
    status      text        not null default 'ACTIVE',
    archived_at timestamptz,
    uploaded_by uuid references payflow.users (id),
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    version     bigint      not null default 0,
    constraint employee_documents_category_valid check (category in ('IDENTITY', 'ADDRESS_PROOF', 'EDUCATION', 'EMPLOYMENT', 'CONTRACT', 'TAX', 'BANK', 'OTHER')),
    constraint employee_documents_title_length check (char_length(btrim(title)) between 2 and 120),
    constraint employee_documents_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint employee_documents_archive_consistent check ((status = 'ARCHIVED') = (archived_at is not null)),
    constraint employee_documents_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id),
    constraint employee_documents_file_fk foreign key (company_id, file_id)
        references payflow.stored_files (company_id, id)
);

create index employee_documents_employee_idx on payflow.employee_documents (company_id, employee_id);

create trigger employees_touch before update on payflow.employees
    for each row execute function payflow.touch_updated_at();
create trigger employee_status_history_immutable before update or delete on payflow.employee_status_history
    for each row execute function payflow.reject_mutation();
create trigger employee_schedule_touch before update on payflow.employee_schedule_assignments
    for each row execute function payflow.touch_updated_at();
create trigger bank_accounts_touch before update on payflow.employee_bank_accounts
    for each row execute function payflow.touch_updated_at();
create trigger import_batches_touch before update on payflow.employee_import_batches
    for each row execute function payflow.touch_updated_at();
create trigger employee_documents_touch before update on payflow.employee_documents
    for each row execute function payflow.touch_updated_at();
