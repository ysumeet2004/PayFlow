create table payflow.payroll_settings_versions (
    id                           uuid primary key default gen_random_uuid(),
    company_id                   uuid          not null references payflow.companies (id),
    version_no                   integer       not null,
    status                       text          not null default 'DRAFT',
    effective_from               date          not null,
    pay_frequency                text          not null default 'MONTHLY',
    pay_day_rule                 text          not null default 'LAST_WORKING_DAY',
    pay_day                      smallint,
    cutoff_day_offset            smallint      not null default 0,
    proration_basis              text          not null default 'CALENDAR_DAYS',
    standard_minutes_per_day     integer       not null default 480,
    overtime_enabled             boolean       not null default false,
    overtime_multiplier          numeric(5, 2) not null default 1.50,
    overtime_base_component_code text          not null default 'BASIC',
    net_rounding                 text          not null default 'NONE',
    separation_of_duties         boolean       not null default true,
    publish_payslips_on          text          not null default 'FINALIZATION',
    missing_attendance_policy    text          not null default 'PRESENT',
    activated_by                 uuid references payflow.users (id),
    activated_at                 timestamptz,
    created_by                   uuid references payflow.users (id),
    created_at                   timestamptz   not null default now(),
    updated_at                   timestamptz   not null default now(),
    version                      bigint        not null default 0,
    constraint payroll_settings_version_positive check (version_no > 0),
    constraint payroll_settings_status_valid check (status in ('DRAFT', 'ACTIVE', 'RETIRED')),
    constraint payroll_settings_frequency_valid check (pay_frequency = 'MONTHLY'),
    constraint payroll_settings_pay_day_rule_valid check (pay_day_rule in ('FIXED_DAY', 'LAST_WORKING_DAY', 'LAST_DAY')),
    constraint payroll_settings_pay_day_consistent check ((pay_day_rule = 'FIXED_DAY') = (pay_day is not null)),
    constraint payroll_settings_pay_day_range check (pay_day is null or pay_day between 1 and 28),
    constraint payroll_settings_cutoff_range check (cutoff_day_offset between 0 and 15),
    constraint payroll_settings_basis_valid check (proration_basis in ('CALENDAR_DAYS', 'WORKING_DAYS', 'FIXED_30')),
    constraint payroll_settings_minutes_range check (standard_minutes_per_day between 60 and 1440),
    constraint payroll_settings_ot_multiplier_range check (overtime_multiplier between 1.00 and 5.00),
    constraint payroll_settings_ot_component_format check (overtime_base_component_code ~ '^[A-Z][A-Z0-9_]{1,19}$'),
    constraint payroll_settings_rounding_valid check (net_rounding in ('NONE', 'NEAREST_1')),
    constraint payroll_settings_publish_valid check (publish_payslips_on in ('FINALIZATION', 'PAYMENT_COMPLETION')),
    constraint payroll_settings_missing_attendance_valid check (missing_attendance_policy in ('PRESENT', 'ABSENT')),
    constraint payroll_settings_activation_consistent check (status = 'DRAFT' or activated_at is not null),
    constraint payroll_settings_company_version_unique unique (company_id, version_no),
    constraint payroll_settings_company_id_unique unique (company_id, id)
);

create unique index payroll_settings_one_active on payflow.payroll_settings_versions (company_id) where status = 'ACTIVE';
create unique index payroll_settings_one_draft on payflow.payroll_settings_versions (company_id) where status = 'DRAFT';

create function payflow.guard_payroll_settings_version() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if tg_op = 'DELETE' then
        if old.status <> 'DRAFT' then
            raise exception 'IMMUTABLE_RECORD: only draft payroll settings can be deleted' using errcode = 'P0001';
        end if;
        return old;
    end if;
    if old.status = 'RETIRED' then
        raise exception 'IMMUTABLE_RECORD: retired payroll settings cannot change' using errcode = 'P0001';
    end if;
    if old.status = 'ACTIVE' and (
        new.status not in ('ACTIVE', 'RETIRED')
        or (to_jsonb(new) - array['status', 'updated_at', 'version']) <> (to_jsonb(old) - array['status', 'updated_at', 'version'])
    ) then
        raise exception 'IMMUTABLE_RECORD: active payroll settings can only be retired' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create trigger payroll_settings_guard before update or delete on payflow.payroll_settings_versions
    for each row execute function payflow.guard_payroll_settings_version();

create table payflow.payroll_periods (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid        not null references payflow.companies (id),
    code         text        not null,
    name         text        not null,
    period_start date        not null,
    period_end   date        not null,
    cutoff_date  date        not null,
    payment_date date        not null,
    status       text        not null default 'OPEN',
    locked_by    uuid references payflow.users (id),
    locked_at    timestamptz,
    finalized_at timestamptz,
    created_by   uuid references payflow.users (id),
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    version      bigint      not null default 0,
    constraint payroll_periods_code_format check (code ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    constraint payroll_periods_name_length check (char_length(btrim(name)) between 2 and 60),
    constraint payroll_periods_range_valid check (period_end >= period_start),
    constraint payroll_periods_monthly check (
        period_start = date_trunc('month', period_start)::date
        and period_end = (date_trunc('month', period_start) + interval '1 month - 1 day')::date
    ),
    constraint payroll_periods_cutoff_range check (cutoff_date between period_start and period_end),
    constraint payroll_periods_payment_after_start check (payment_date >= period_start),
    constraint payroll_periods_status_valid check (status in ('OPEN', 'LOCKED', 'FINALIZED')),
    constraint payroll_periods_lock_consistent check (status = 'OPEN' or locked_at is not null),
    constraint payroll_periods_final_consistent check ((status = 'FINALIZED') = (finalized_at is not null)),
    constraint payroll_periods_company_code_unique unique (company_id, code),
    constraint payroll_periods_company_id_unique unique (company_id, id),
    constraint payroll_periods_no_overlap exclude using gist (
        company_id with =,
        daterange(period_start, period_end, '[]') with &&
    )
);

create function payflow.guard_payroll_period() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if tg_op = 'DELETE' then
        if old.status <> 'OPEN' or exists (select 1 from payflow.payroll_runs r where r.period_id = old.id) then
            raise exception 'IMMUTABLE_RECORD: payroll periods with runs or locks cannot be deleted' using errcode = 'P0001';
        end if;
        return old;
    end if;
    if old.status = 'FINALIZED' then
        raise exception 'IMMUTABLE_RECORD: finalized payroll periods cannot change' using errcode = 'P0001';
    end if;
    if old.status = 'LOCKED' and (new.period_start <> old.period_start or new.period_end <> old.period_end or new.code <> old.code) then
        raise exception 'IMMUTABLE_RECORD: locked payroll period dates cannot change' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create table payflow.payroll_variable_inputs (
    id          uuid primary key default gen_random_uuid(),
    company_id  uuid           not null,
    period_id   uuid           not null,
    employee_id uuid           not null,
    input_type  text           not null,
    label       text           not null,
    amount      numeric(14, 2) not null,
    status      text           not null default 'PENDING',
    notes       text,
    created_by  uuid references payflow.users (id),
    approved_by uuid references payflow.users (id),
    approved_at timestamptz,
    created_at  timestamptz    not null default now(),
    updated_at  timestamptz    not null default now(),
    version     bigint         not null default 0,
    constraint variable_inputs_type_valid check (input_type in ('BONUS', 'ARREARS', 'ONE_TIME_EARNING', 'REIMBURSEMENT', 'ONE_TIME_DEDUCTION', 'OVERTIME_HOURS')),
    constraint variable_inputs_label_length check (char_length(btrim(label)) between 2 and 80),
    constraint variable_inputs_amount_positive check (amount > 0 and amount < 1000000000000),
    constraint variable_inputs_status_valid check (status in ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    constraint variable_inputs_approval_consistent check ((status = 'APPROVED') = (approved_at is not null)),
    constraint variable_inputs_company_id_unique unique (company_id, id),
    constraint variable_inputs_period_fk foreign key (company_id, period_id)
        references payflow.payroll_periods (company_id, id),
    constraint variable_inputs_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id)
);

create index variable_inputs_period_idx on payflow.payroll_variable_inputs (company_id, period_id, status);

create table payflow.payroll_runs (
    id                           uuid primary key default gen_random_uuid(),
    company_id                   uuid           not null,
    period_id                    uuid           not null,
    run_number                   integer        not null,
    run_type                     text           not null default 'REGULAR',
    status                       text           not null default 'DRAFT',
    settings_version_id          uuid           not null,
    calculation_version          integer        not null default 0,
    currency                     char(3)        not null,
    employee_count               integer        not null default 0,
    total_gross                  numeric(16, 2) not null default 0,
    total_deductions             numeric(16, 2) not null default 0,
    total_employer_contributions numeric(16, 2) not null default 0,
    total_rounding               numeric(16, 2) not null default 0,
    total_net                    numeric(16, 2) not null default 0,
    blocking_exception_count     integer        not null default 0,
    warning_exception_count      integer        not null default 0,
    notes                        text,
    created_by                   uuid           not null references payflow.users (id),
    calculated_by                uuid references payflow.users (id),
    calculated_at                timestamptz,
    submitted_by                 uuid references payflow.users (id),
    submitted_at                 timestamptz,
    approved_by                  uuid references payflow.users (id),
    approved_at                  timestamptz,
    finalized_by                 uuid references payflow.users (id),
    finalized_at                 timestamptz,
    voided_by                    uuid references payflow.users (id),
    voided_at                    timestamptz,
    void_reason                  text,
    created_at                   timestamptz    not null default now(),
    updated_at                   timestamptz    not null default now(),
    version                      bigint         not null default 0,
    constraint payroll_runs_number_positive check (run_number > 0),
    constraint payroll_runs_type_valid check (run_type in ('REGULAR', 'OFF_CYCLE')),
    constraint payroll_runs_status_valid check (status in ('DRAFT', 'CALCULATED', 'SUBMITTED', 'APPROVED', 'FINALIZED', 'REJECTED', 'VOID')),
    constraint payroll_runs_calc_version_non_negative check (calculation_version >= 0),
    constraint payroll_runs_calculated_consistent check (status in ('DRAFT', 'VOID') or (calculation_version > 0 and calculated_at is not null)),
    constraint payroll_runs_submitted_consistent check (status not in ('SUBMITTED', 'APPROVED', 'FINALIZED') or submitted_at is not null),
    constraint payroll_runs_approved_consistent check (status not in ('APPROVED', 'FINALIZED') or approved_at is not null),
    constraint payroll_runs_finalized_consistent check ((status = 'FINALIZED') = (finalized_at is not null)),
    constraint payroll_runs_void_consistent check ((status = 'VOID') = (voided_at is not null and void_reason is not null)),
    constraint payroll_runs_currency_format check (currency ~ '^[A-Z]{3}$'),
    constraint payroll_runs_counts_non_negative check (employee_count >= 0 and blocking_exception_count >= 0 and warning_exception_count >= 0),
    constraint payroll_runs_totals_consistent check (total_net = total_gross - total_deductions + total_rounding),
    constraint payroll_runs_period_number_unique unique (company_id, period_id, run_number),
    constraint payroll_runs_company_id_unique unique (company_id, id),
    constraint payroll_runs_period_fk foreign key (company_id, period_id)
        references payflow.payroll_periods (company_id, id),
    constraint payroll_runs_settings_fk foreign key (company_id, settings_version_id)
        references payflow.payroll_settings_versions (company_id, id)
);

create unique index payroll_runs_one_regular on payflow.payroll_runs (company_id, period_id) where run_type = 'REGULAR' and status <> 'VOID';
create index payroll_runs_status_idx on payflow.payroll_runs (company_id, status);

create function payflow.guard_payroll_run() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'IMMUTABLE_RECORD: payroll runs cannot be deleted' using errcode = 'P0001';
    end if;
    if old.status in ('FINALIZED', 'VOID') then
        raise exception 'IMMUTABLE_RECORD: % payroll runs cannot change', old.status using errcode = 'P0001';
    end if;
    if new.status <> old.status and not (
        (old.status = 'DRAFT' and new.status in ('CALCULATED', 'VOID'))
        or (old.status = 'CALCULATED' and new.status in ('CALCULATED', 'SUBMITTED', 'VOID'))
        or (old.status = 'SUBMITTED' and new.status in ('APPROVED', 'REJECTED', 'CALCULATED'))
        or (old.status = 'APPROVED' and new.status = 'FINALIZED')
        or (old.status = 'REJECTED' and new.status in ('CALCULATED', 'VOID'))
    ) then
        raise exception 'INVALID_TRANSITION: payroll run cannot move from % to %', old.status, new.status using errcode = 'P0001';
    end if;
    if new.status in ('SUBMITTED', 'APPROVED') and old.status in ('SUBMITTED', 'APPROVED') and new.calculation_version <> old.calculation_version then
        raise exception 'IMMUTABLE_RECORD: submitted payroll runs cannot be recalculated' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create trigger payroll_runs_guard before update or delete on payflow.payroll_runs
    for each row execute function payflow.guard_payroll_run();

create table payflow.payroll_results (
    id                     uuid primary key default gen_random_uuid(),
    company_id             uuid           not null,
    run_id                 uuid           not null,
    employee_id            uuid           not null,
    calculation_version    integer        not null,
    is_current             boolean        not null default true,
    currency               char(3)        not null,
    gross_pay              numeric(14, 2) not null,
    total_deductions       numeric(14, 2) not null,
    employer_contributions numeric(14, 2) not null default 0,
    net_pay                numeric(14, 2) not null,
    rounding_adjustment    numeric(14, 2) not null default 0,
    denominator_days       numeric(6, 2)  not null,
    employed_days          numeric(6, 2)  not null,
    lop_days               numeric(6, 2)  not null default 0,
    payable_days           numeric(6, 2)  not null,
    snapshot               jsonb          not null,
    created_at             timestamptz    not null default now(),
    constraint payroll_results_version_positive check (calculation_version > 0),
    constraint payroll_results_amounts_non_negative check (gross_pay >= 0 and total_deductions >= 0 and employer_contributions >= 0),
    constraint payroll_results_net_formula check (net_pay = gross_pay - total_deductions + rounding_adjustment),
    constraint payroll_results_days_valid check (denominator_days > 0 and employed_days >= 0 and lop_days >= 0 and payable_days >= 0 and payable_days <= employed_days),
    constraint payroll_results_snapshot_object check (jsonb_typeof(snapshot) = 'object'),
    constraint payroll_results_currency_format check (currency ~ '^[A-Z]{3}$'),
    constraint payroll_results_unique unique (run_id, employee_id, calculation_version),
    constraint payroll_results_company_id_unique unique (company_id, id),
    constraint payroll_results_run_fk foreign key (company_id, run_id)
        references payflow.payroll_runs (company_id, id),
    constraint payroll_results_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id)
);

create unique index payroll_results_one_current on payflow.payroll_results (run_id, employee_id) where is_current;
create index payroll_results_employee_idx on payflow.payroll_results (company_id, employee_id);

create function payflow.guard_payroll_result() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'IMMUTABLE_RECORD: payroll results cannot be deleted' using errcode = 'P0001';
    end if;
    if not (old.is_current and not new.is_current)
        or (to_jsonb(new) - 'is_current') <> (to_jsonb(old) - 'is_current') then
        raise exception 'IMMUTABLE_RECORD: payroll results can only be superseded' using errcode = 'P0001';
    end if;
    if exists (
        select 1 from payflow.payroll_runs r
        where r.id = old.run_id and r.status not in ('DRAFT', 'CALCULATED', 'REJECTED')
    ) then
        raise exception 'IMMUTABLE_RECORD: results of an approved or finalized run cannot be superseded' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create trigger payroll_results_guard before update or delete on payflow.payroll_results
    for each row execute function payflow.guard_payroll_result();

create table payflow.payroll_result_lines (
    id             uuid primary key default gen_random_uuid(),
    company_id     uuid           not null,
    result_id      uuid           not null,
    employee_id    uuid           not null,
    line_type      text           not null,
    component_code text           not null,
    component_name text           not null,
    amount         numeric(14, 2) not null,
    full_amount    numeric(14, 2),
    formula        text           not null,
    sort_order     integer        not null default 100,
    constraint result_lines_type_valid check (line_type in ('EARNING', 'DEDUCTION', 'EMPLOYER_CONTRIBUTION')),
    constraint result_lines_amount_non_negative check (amount >= 0),
    constraint result_lines_result_fk foreign key (company_id, result_id)
        references payflow.payroll_results (company_id, id),
    constraint result_lines_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id)
);

create index result_lines_result_idx on payflow.payroll_result_lines (company_id, result_id);

create table payflow.payroll_exceptions (
    id                  uuid primary key default gen_random_uuid(),
    company_id          uuid        not null,
    run_id              uuid        not null,
    calculation_version integer     not null,
    employee_id         uuid,
    severity            text        not null,
    code                text        not null,
    message             text        not null,
    status              text        not null default 'OPEN',
    resolved_by         uuid references payflow.users (id),
    resolved_at         timestamptz,
    resolution_note     text,
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now(),
    version             bigint      not null default 0,
    constraint payroll_exceptions_severity_valid check (severity in ('BLOCKING', 'WARNING')),
    constraint payroll_exceptions_code_format check (code ~ '^[A-Z_]{3,60}$'),
    constraint payroll_exceptions_status_valid check (status in ('OPEN', 'ACKNOWLEDGED', 'SUPERSEDED')),
    constraint payroll_exceptions_blocking_not_acknowledged check (not (severity = 'BLOCKING' and status = 'ACKNOWLEDGED')),
    constraint payroll_exceptions_resolution_consistent check ((status = 'ACKNOWLEDGED') = (resolved_at is not null and char_length(btrim(coalesce(resolution_note, ''))) > 0)),
    constraint payroll_exceptions_run_fk foreign key (company_id, run_id)
        references payflow.payroll_runs (company_id, id),
    constraint payroll_exceptions_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id)
);

create index payroll_exceptions_run_idx on payflow.payroll_exceptions (company_id, run_id, calculation_version, status);

create table payflow.payroll_run_events (
    id                  uuid primary key default gen_random_uuid(),
    company_id          uuid        not null,
    run_id              uuid        not null,
    calculation_version integer     not null,
    action              text        not null,
    from_status         text,
    to_status           text        not null,
    actor_user_id       uuid        not null references payflow.users (id),
    comment             text,
    created_at          timestamptz not null default now(),
    constraint run_events_action_valid check (action in ('CREATED', 'CALCULATED', 'RECALCULATED', 'SUBMITTED', 'WITHDRAWN', 'APPROVED', 'REJECTED', 'FINALIZED', 'VOIDED')),
    constraint run_events_reject_comment check (action not in ('REJECTED', 'VOIDED') or char_length(btrim(coalesce(comment, ''))) > 0),
    constraint run_events_run_fk foreign key (company_id, run_id)
        references payflow.payroll_runs (company_id, id)
);

create index run_events_run_idx on payflow.payroll_run_events (company_id, run_id, created_at);

create trigger payroll_settings_touch before update on payflow.payroll_settings_versions
    for each row execute function payflow.touch_updated_at();
create trigger payroll_periods_touch before update on payflow.payroll_periods
    for each row execute function payflow.touch_updated_at();
create trigger variable_inputs_touch before update on payflow.payroll_variable_inputs
    for each row execute function payflow.touch_updated_at();
create trigger payroll_runs_touch before update on payflow.payroll_runs
    for each row execute function payflow.touch_updated_at();
create trigger payroll_exceptions_touch before update on payflow.payroll_exceptions
    for each row execute function payflow.touch_updated_at();
create trigger result_lines_immutable before update or delete on payflow.payroll_result_lines
    for each row execute function payflow.reject_mutation();
create trigger run_events_immutable before update or delete on payflow.payroll_run_events
    for each row execute function payflow.reject_mutation();
create trigger payroll_periods_guard before update or delete on payflow.payroll_periods
    for each row execute function payflow.guard_payroll_period();
