create table payflow.salary_components (
    id               uuid primary key default gen_random_uuid(),
    company_id       uuid        not null references payflow.companies (id),
    code             text        not null,
    name             text        not null,
    kind             text        not null,
    calculation_type text        not null,
    prorated         boolean     not null default true,
    recurring        boolean     not null default true,
    taxable          boolean     not null default true,
    display_order    integer     not null default 100,
    description      text,
    status           text        not null default 'ACTIVE',
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    version          bigint      not null default 0,
    constraint salary_components_code_format check (code ~ '^[A-Z][A-Z0-9_]{1,19}$'),
    constraint salary_components_name_length check (char_length(btrim(name)) between 2 and 80),
    constraint salary_components_kind_valid check (kind in ('EARNING', 'DEDUCTION', 'EMPLOYER_CONTRIBUTION')),
    constraint salary_components_calc_valid check (calculation_type in ('FIXED', 'PERCENT_OF_CTC', 'PERCENT_OF_COMPONENT', 'BALANCING')),
    constraint salary_components_balancing_earning check (calculation_type <> 'BALANCING' or kind = 'EARNING'),
    constraint salary_components_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint salary_components_company_code_unique unique (company_id, code),
    constraint salary_components_company_id_unique unique (company_id, id)
);

create table payflow.salary_structures (
    id          uuid primary key default gen_random_uuid(),
    company_id  uuid        not null references payflow.companies (id),
    code        text        not null,
    name        text        not null,
    description text,
    is_default  boolean     not null default false,
    status      text        not null default 'ACTIVE',
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    version     bigint      not null default 0,
    constraint salary_structures_code_format check (code ~ '^[A-Z][A-Z0-9_-]{1,29}$'),
    constraint salary_structures_name_length check (char_length(btrim(name)) between 2 and 80),
    constraint salary_structures_status_valid check (status in ('ACTIVE', 'ARCHIVED')),
    constraint salary_structures_company_code_unique unique (company_id, code),
    constraint salary_structures_company_id_unique unique (company_id, id)
);

create unique index salary_structures_one_default on payflow.salary_structures (company_id) where is_default;

create table payflow.salary_structure_versions (
    id             uuid primary key default gen_random_uuid(),
    company_id     uuid        not null,
    structure_id   uuid        not null,
    version_no     integer     not null,
    effective_from date        not null,
    status         text        not null default 'DRAFT',
    notes          text,
    activated_by   uuid references payflow.users (id),
    activated_at   timestamptz,
    created_by     uuid references payflow.users (id),
    created_at     timestamptz not null default now(),
    updated_at     timestamptz not null default now(),
    version        bigint      not null default 0,
    constraint structure_versions_no_positive check (version_no > 0),
    constraint structure_versions_status_valid check (status in ('DRAFT', 'ACTIVE', 'RETIRED')),
    constraint structure_versions_activation_consistent check (status = 'DRAFT' or activated_at is not null),
    constraint structure_versions_unique unique (structure_id, version_no),
    constraint structure_versions_company_id_unique unique (company_id, id),
    constraint structure_versions_structure_fk foreign key (company_id, structure_id)
        references payflow.salary_structures (company_id, id)
);

create unique index structure_versions_one_draft on payflow.salary_structure_versions (structure_id) where status = 'DRAFT';

create table payflow.salary_structure_items (
    id                   uuid primary key default gen_random_uuid(),
    company_id           uuid           not null,
    structure_version_id uuid           not null,
    component_id         uuid           not null,
    calculation_type     text           not null,
    value                numeric(14, 4),
    base_component_id    uuid,
    sort_order           integer        not null default 100,
    constraint structure_items_calc_valid check (calculation_type in ('FIXED', 'PERCENT_OF_CTC', 'PERCENT_OF_COMPONENT', 'BALANCING')),
    constraint structure_items_value_required check ((calculation_type = 'BALANCING') = (value is null)),
    constraint structure_items_value_non_negative check (value is null or value >= 0),
    constraint structure_items_percent_range check (calculation_type not in ('PERCENT_OF_CTC', 'PERCENT_OF_COMPONENT') or value <= 100),
    constraint structure_items_base_required check ((calculation_type = 'PERCENT_OF_COMPONENT') = (base_component_id is not null)),
    constraint structure_items_not_self_based check (base_component_id is null or base_component_id <> component_id),
    constraint structure_items_component_unique unique (structure_version_id, component_id),
    constraint structure_items_version_fk foreign key (company_id, structure_version_id)
        references payflow.salary_structure_versions (company_id, id) on delete cascade,
    constraint structure_items_component_fk foreign key (company_id, component_id)
        references payflow.salary_components (company_id, id),
    constraint structure_items_base_fk foreign key (company_id, base_component_id)
        references payflow.salary_components (company_id, id)
);

create unique index structure_items_one_balancing on payflow.salary_structure_items (structure_version_id) where calculation_type = 'BALANCING';

create function payflow.guard_structure_version() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if tg_op = 'DELETE' then
        if old.status <> 'DRAFT' then
            raise exception 'IMMUTABLE_RECORD: only draft salary structure versions can be deleted' using errcode = 'P0001';
        end if;
        return old;
    end if;
    if old.status = 'RETIRED' then
        raise exception 'IMMUTABLE_RECORD: retired salary structure versions cannot change' using errcode = 'P0001';
    end if;
    if old.status = 'ACTIVE' and (
        new.status not in ('ACTIVE', 'RETIRED')
        or new.structure_id <> old.structure_id
        or new.version_no <> old.version_no
        or new.effective_from <> old.effective_from
    ) then
        raise exception 'IMMUTABLE_RECORD: active salary structure versions can only be retired' using errcode = 'P0001';
    end if;
    return new;
end
$$;

create trigger structure_versions_guard before update or delete on payflow.salary_structure_versions
    for each row execute function payflow.guard_structure_version();

create function payflow.guard_structure_item() returns trigger
    language plpgsql
    set search_path = ''
as $$
declare
    target_version uuid;
    version_status text;
begin
    if tg_op = 'DELETE' then
        target_version := old.structure_version_id;
    else
        target_version := new.structure_version_id;
    end if;
    select v.status into version_status
    from payflow.salary_structure_versions v
    where v.id = target_version;
    if version_status is distinct from 'DRAFT' and version_status is not null then
        raise exception 'IMMUTABLE_RECORD: items of a non-draft salary structure version cannot change' using errcode = 'P0001';
    end if;
    if tg_op = 'DELETE' then
        return old;
    end if;
    return new;
end
$$;

create trigger structure_items_guard before insert or update or delete on payflow.salary_structure_items
    for each row execute function payflow.guard_structure_item();

create table payflow.salary_assignments (
    id                   uuid primary key default gen_random_uuid(),
    company_id           uuid           not null,
    employee_id          uuid           not null,
    structure_version_id uuid           not null,
    annual_ctc           numeric(14, 2) not null,
    currency             char(3)        not null,
    effective_from       date           not null,
    effective_to         date,
    reason               text           not null default 'JOINING',
    overrides            jsonb          not null default '{}',
    notes                text,
    created_by           uuid references payflow.users (id),
    created_at           timestamptz    not null default now(),
    updated_at           timestamptz    not null default now(),
    version              bigint         not null default 0,
    constraint salary_assignments_ctc_positive check (annual_ctc > 0 and annual_ctc < 1000000000000),
    constraint salary_assignments_currency_format check (currency ~ '^[A-Z]{3}$'),
    constraint salary_assignments_range_valid check (effective_to is null or effective_to >= effective_from),
    constraint salary_assignments_reason_valid check (reason in ('JOINING', 'REVISION', 'PROMOTION', 'CORRECTION', 'IMPORT')),
    constraint salary_assignments_overrides_object check (jsonb_typeof(overrides) = 'object'),
    constraint salary_assignments_company_id_unique unique (company_id, id),
    constraint salary_assignments_employee_fk foreign key (company_id, employee_id)
        references payflow.employees (company_id, id),
    constraint salary_assignments_version_fk foreign key (company_id, structure_version_id)
        references payflow.salary_structure_versions (company_id, id),
    constraint salary_assignments_no_overlap exclude using gist (
        company_id with =,
        employee_id with =,
        daterange(effective_from, effective_to, '[]') with &&
    )
);

create index salary_assignments_employee_idx on payflow.salary_assignments (company_id, employee_id, effective_from desc);

create trigger salary_components_touch before update on payflow.salary_components
    for each row execute function payflow.touch_updated_at();
create trigger salary_structures_touch before update on payflow.salary_structures
    for each row execute function payflow.touch_updated_at();
create trigger structure_versions_touch before update on payflow.salary_structure_versions
    for each row execute function payflow.touch_updated_at();
create trigger salary_assignments_touch before update on payflow.salary_assignments
    for each row execute function payflow.touch_updated_at();
