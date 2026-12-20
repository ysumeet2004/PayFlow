create table payflow.report_jobs (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid        not null references payflow.companies (id),
    report_type  text        not null,
    audience     text        not null,
    format       text        not null,
    parameters   jsonb       not null default '{}',
    status       text        not null,
    file_id      uuid,
    row_count    integer,
    error        text,
    requested_by uuid        not null references payflow.users (id),
    created_at   timestamptz not null default now(),
    completed_at timestamptz,
    constraint report_jobs_type_format check (report_type ~ '^[A-Z_]{3,60}$'),
    constraint report_jobs_audience_valid check (audience in ('ADMIN', 'HR', 'PAYROLL', 'FINANCE', 'TEAM')),
    constraint report_jobs_format_valid check (format in ('CSV', 'XLSX', 'PDF')),
    constraint report_jobs_parameters_object check (jsonb_typeof(parameters) = 'object'),
    constraint report_jobs_status_valid check (status in ('COMPLETED', 'FAILED')),
    constraint report_jobs_completed_consistent check ((status = 'COMPLETED') = (file_id is not null and row_count is not null)),
    constraint report_jobs_failed_consistent check ((status = 'FAILED') = (error is not null)),
    constraint report_jobs_file_fk foreign key (company_id, file_id)
        references payflow.stored_files (company_id, id)
);

create index report_jobs_requester_idx on payflow.report_jobs (company_id, requested_by, created_at desc);

create table payflow.notifications (
    id             uuid primary key default gen_random_uuid(),
    company_id     uuid        not null references payflow.companies (id),
    user_id        uuid        not null references payflow.users (id),
    type           text        not null,
    title          text        not null,
    message        text        not null,
    reference_type text,
    reference_id   uuid,
    read_at        timestamptz,
    created_at     timestamptz not null default now(),
    constraint notifications_type_format check (type ~ '^[A-Z_]{3,60}$'),
    constraint notifications_title_length check (char_length(title) between 1 and 160),
    constraint notifications_message_length check (char_length(message) between 1 and 1000)
);

create index notifications_user_idx on payflow.notifications (company_id, user_id, created_at desc);
create index notifications_unread_idx on payflow.notifications (company_id, user_id) where read_at is null;

create table payflow.announcements (
    id            uuid primary key default gen_random_uuid(),
    company_id    uuid        not null references payflow.companies (id),
    title         text        not null,
    body          text        not null,
    audience_type text        not null default 'COMPANY',
    department_id uuid,
    status        text        not null default 'DRAFT',
    published_at  timestamptz,
    expires_at    timestamptz,
    created_by    uuid references payflow.users (id),
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now(),
    version       bigint      not null default 0,
    constraint announcements_title_length check (char_length(btrim(title)) between 3 and 160),
    constraint announcements_body_length check (char_length(btrim(body)) between 1 and 5000),
    constraint announcements_audience_valid check (audience_type in ('COMPANY', 'DEPARTMENT')),
    constraint announcements_department_consistent check ((audience_type = 'DEPARTMENT') = (department_id is not null)),
    constraint announcements_status_valid check (status in ('DRAFT', 'PUBLISHED', 'ARCHIVED')),
    constraint announcements_publish_consistent check (status = 'DRAFT' or published_at is not null),
    constraint announcements_expiry_after_publish check (expires_at is null or published_at is null or expires_at > published_at),
    constraint announcements_department_fk foreign key (company_id, department_id)
        references payflow.departments (company_id, id)
);

create index announcements_company_idx on payflow.announcements (company_id, status, published_at desc);

create table payflow.announcement_reads (
    announcement_id uuid        not null references payflow.announcements (id),
    user_id         uuid        not null references payflow.users (id),
    company_id      uuid        not null references payflow.companies (id),
    read_at         timestamptz not null default now(),
    primary key (announcement_id, user_id)
);

create table payflow.audit_logs (
    id                  uuid primary key default gen_random_uuid(),
    company_id          uuid references payflow.companies (id),
    actor_user_id       uuid references payflow.users (id),
    actor_membership_id uuid,
    action              text        not null,
    entity_type         text        not null,
    entity_id           uuid,
    occurred_at         timestamptz not null default now(),
    correlation_id      text,
    ip_address          inet,
    user_agent          text,
    changes             jsonb,
    metadata            jsonb,
    constraint audit_logs_action_format check (action ~ '^[A-Z_]{3,80}$'),
    constraint audit_logs_entity_format check (entity_type ~ '^[A-Z_]{3,60}$'),
    constraint audit_logs_changes_object check (changes is null or jsonb_typeof(changes) = 'object'),
    constraint audit_logs_metadata_object check (metadata is null or jsonb_typeof(metadata) = 'object')
);

create index audit_logs_company_time_idx on payflow.audit_logs (company_id, occurred_at desc);
create index audit_logs_entity_idx on payflow.audit_logs (company_id, entity_type, entity_id);
create index audit_logs_actor_idx on payflow.audit_logs (company_id, actor_user_id, occurred_at desc);

create table payflow.outbox_events (
    id             uuid primary key default gen_random_uuid(),
    company_id     uuid references payflow.companies (id),
    event_type     text        not null,
    aggregate_type text        not null,
    aggregate_id   uuid,
    payload        jsonb       not null,
    status         text        not null default 'PENDING',
    attempts       integer     not null default 0,
    available_at   timestamptz not null default now(),
    processed_at   timestamptz,
    last_error     text,
    created_at     timestamptz not null default now(),
    constraint outbox_event_type_format check (event_type ~ '^[A-Za-z]{3,80}$'),
    constraint outbox_status_valid check (status in ('PENDING', 'PROCESSED', 'FAILED')),
    constraint outbox_attempts_non_negative check (attempts >= 0),
    constraint outbox_processed_consistent check ((status = 'PROCESSED') = (processed_at is not null)),
    constraint outbox_payload_object check (jsonb_typeof(payload) = 'object')
);

create index outbox_pending_idx on payflow.outbox_events (available_at) where status = 'PENDING';

create trigger announcements_touch before update on payflow.announcements
    for each row execute function payflow.touch_updated_at();
create trigger audit_logs_immutable before update or delete on payflow.audit_logs
    for each row execute function payflow.reject_mutation();
create trigger report_jobs_immutable before update on payflow.report_jobs
    for each row execute function payflow.reject_mutation();
