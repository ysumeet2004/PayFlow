create table payflow.payslips (
    id              uuid primary key default gen_random_uuid(),
    company_id      uuid        not null,
    run_id          uuid        not null,
    result_id       uuid        not null,
    employee_id     uuid        not null,
    period_id       uuid        not null,
    version_no      integer     not null default 1,
    status          text        not null default 'GENERATED',
    file_id         uuid        not null,
    supersedes_id   uuid,
    generated_at    timestamptz not null default now(),
    published_at    timestamptz,
    published_by    uuid references payflow.users (id),
    delivery_status text        not null default 'PENDING',
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now(),
    version         bigint      not null default 0,
    constraint payslips_version_positive check (version_no > 0),
    constraint payslips_status_valid check (status in ('GENERATED', 'PUBLISHED', 'SUPERSEDED')),
    constraint payslips_publish_consistent check (status = 'GENERATED' or status = 'SUPERSEDED' or published_at is not null),
    constraint payslips_delivery_valid check (delivery_status in ('PENDING', 'DELIVERED', 'FAILED')),
    constraint payslips_version_unique unique (run_id, employee_id, version_no),
    constraint payslips_company_id_unique unique (company_id, id),
    constraint payslips_run_fk foreign key (company_id, run_id)
        references payflow.payroll_runs (company_id, id),
    constraint payslips_result_fk foreign key (company_id, result_id)
        references payflow.payroll_results (company_id, id),
    constraint payslips_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id),
    constraint payslips_period_fk foreign key (company_id, period_id)
        references payflow.payroll_periods (company_id, id),
    constraint payslips_file_fk foreign key (company_id, file_id)
        references payflow.stored_files (company_id, id),
    constraint payslips_supersedes_fk foreign key (company_id, supersedes_id)
        references payflow.payslips (company_id, id)
);

create unique index payslips_one_live on payflow.payslips (run_id, employee_id) where status <> 'SUPERSEDED';
create index payslips_employee_idx on payflow.payslips (company_id, employee_id, status);

create function payflow.guard_payslip() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'IMMUTABLE_RECORD: payslips cannot be deleted' using errcode = 'P0001';
    end if;
    if new.file_id <> old.file_id or new.result_id <> old.result_id or new.employee_id <> old.employee_id
        or new.run_id <> old.run_id or new.version_no <> old.version_no then
        raise exception 'IMMUTABLE_RECORD: payslip content cannot change; issue a new version' using errcode = 'P0001';
    end if;
    if old.status = 'SUPERSEDED' and new.status <> 'SUPERSEDED' then
        raise exception 'IMMUTABLE_RECORD: superseded payslips cannot be revived' using errcode = 'P0001';
    end if;
    if old.status = 'PUBLISHED' and new.status = 'GENERATED' then
        raise exception 'IMMUTABLE_RECORD: published payslips cannot be unpublished' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create trigger payslips_guard before update or delete on payflow.payslips
    for each row execute function payflow.guard_payslip();

create table payflow.payment_batches (
    id                    uuid primary key default gen_random_uuid(),
    company_id            uuid           not null,
    run_id                uuid           not null,
    status                text           not null default 'DRAFT',
    currency              char(3)        not null,
    total_amount          numeric(16, 2) not null,
    transaction_count     integer        not null,
    idempotency_key       text           not null,
    bank_file_id          uuid,
    created_by            uuid           not null references payflow.users (id),
    authorized_by         uuid references payflow.users (id),
    authorized_at         timestamptz,
    authorization_comment text,
    completed_at          timestamptz,
    created_at            timestamptz    not null default now(),
    updated_at            timestamptz    not null default now(),
    version               bigint         not null default 0,
    constraint payment_batches_status_valid check (status in ('DRAFT', 'AUTHORIZED', 'PROCESSING', 'COMPLETED', 'PARTIALLY_FAILED', 'CANCELLED')),
    constraint payment_batches_currency_format check (currency ~ '^[A-Z]{3}$'),
    constraint payment_batches_totals_non_negative check (total_amount >= 0 and transaction_count >= 0),
    constraint payment_batches_key_length check (char_length(idempotency_key) between 8 and 100),
    constraint payment_batches_authorized_consistent check (status in ('DRAFT', 'CANCELLED') or authorized_at is not null),
    constraint payment_batches_completed_consistent check ((status in ('COMPLETED', 'PARTIALLY_FAILED')) = (completed_at is not null)),
    constraint payment_batches_key_unique unique (company_id, idempotency_key),
    constraint payment_batches_company_id_unique unique (company_id, id),
    constraint payment_batches_run_fk foreign key (company_id, run_id)
        references payflow.payroll_runs (company_id, id),
    constraint payment_batches_bank_file_fk foreign key (company_id, bank_file_id)
        references payflow.stored_files (company_id, id)
);

create index payment_batches_run_idx on payflow.payment_batches (company_id, run_id);

create table payflow.payment_transactions (
    id                  uuid primary key default gen_random_uuid(),
    company_id          uuid           not null,
    batch_id            uuid           not null,
    result_id           uuid           not null,
    employee_id         uuid           not null,
    attempt_no          integer        not null default 1,
    previous_attempt_id uuid,
    method              text           not null,
    amount              numeric(14, 2) not null,
    currency            char(3)        not null,
    status              text           not null default 'PENDING',
    bank_account_id     uuid,
    bank_last4          text,
    reference           text,
    paid_at             timestamptz,
    failure_reason      text,
    recorded_by         uuid references payflow.users (id),
    created_at          timestamptz    not null default now(),
    updated_at          timestamptz    not null default now(),
    version             bigint         not null default 0,
    constraint payment_tx_attempt_positive check (attempt_no > 0),
    constraint payment_tx_retry_link check ((attempt_no = 1) = (previous_attempt_id is null)),
    constraint payment_tx_method_valid check (method in ('BANK_TRANSFER', 'CASH', 'CHEQUE', 'OTHER')),
    constraint payment_tx_amount_positive check (amount > 0),
    constraint payment_tx_currency_format check (currency ~ '^[A-Z]{3}$'),
    constraint payment_tx_status_valid check (status in ('PENDING', 'PROCESSING', 'PAID', 'FAILED')),
    constraint payment_tx_paid_consistent check ((status = 'PAID') = (paid_at is not null)),
    constraint payment_tx_failure_reason check ((status = 'FAILED') = (failure_reason is not null)),
    constraint payment_tx_company_id_unique unique (company_id, id),
    constraint payment_tx_batch_fk foreign key (company_id, batch_id)
        references payflow.payment_batches (company_id, id),
    constraint payment_tx_result_fk foreign key (company_id, result_id)
        references payflow.payroll_results (company_id, id),
    constraint payment_tx_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id),
    constraint payment_tx_previous_fk foreign key (company_id, previous_attempt_id)
        references payflow.payment_transactions (company_id, id),
    constraint payment_tx_bank_account_fk foreign key (company_id, bank_account_id)
        references payflow.employee_bank_accounts (company_id, id),
    constraint payment_tx_attempt_unique unique (batch_id, result_id, attempt_no)
);

create unique index payment_tx_one_open_attempt on payflow.payment_transactions (batch_id, result_id) where status in ('PENDING', 'PROCESSING', 'PAID');
create index payment_tx_employee_idx on payflow.payment_transactions (company_id, employee_id);

create function payflow.guard_payment_transaction() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'IMMUTABLE_RECORD: payment transactions cannot be deleted' using errcode = 'P0001';
    end if;
    if new.amount <> old.amount or new.currency <> old.currency or new.employee_id <> old.employee_id
        or new.result_id <> old.result_id or new.batch_id <> old.batch_id or new.attempt_no <> old.attempt_no then
        raise exception 'IMMUTABLE_RECORD: payment amount and target cannot change' using errcode = 'P0001';
    end if;
    if old.status in ('PAID', 'FAILED') then
        raise exception 'IMMUTABLE_RECORD: settled payment attempts cannot change; create a retry attempt' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create trigger payment_tx_guard before update or delete on payflow.payment_transactions
    for each row execute function payflow.guard_payment_transaction();

create trigger payslips_touch before update on payflow.payslips
    for each row execute function payflow.touch_updated_at();
create trigger payment_batches_touch before update on payflow.payment_batches
    for each row execute function payflow.touch_updated_at();
create trigger payment_tx_touch before update on payflow.payment_transactions
    for each row execute function payflow.touch_updated_at();
