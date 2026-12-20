do $$
declare
    t text;
    tenant_tables text[] := array[
        'company_sequences', 'departments', 'job_levels', 'designations', 'locations', 'holidays',
        'work_schedules', 'stored_files', 'employees', 'employee_status_history',
        'employee_schedule_assignments', 'employee_bank_accounts', 'employee_import_batches',
        'employee_import_rows', 'employee_documents', 'attendance_records', 'attendance_corrections',
        'leave_types', 'leave_policy_versions', 'leave_requests', 'leave_ledger_entries',
        'salary_components', 'salary_structures', 'salary_structure_versions', 'salary_structure_items',
        'salary_assignments', 'payroll_settings_versions', 'payroll_periods', 'payroll_variable_inputs',
        'payroll_runs', 'payroll_results', 'payroll_result_lines', 'payroll_exceptions',
        'payroll_run_events', 'payslips', 'payment_batches', 'payment_transactions', 'report_jobs',
        'announcements', 'announcement_reads', 'notifications'
    ];
    self_scoped_tables text[] := array[
        'stored_files', 'employee_bank_accounts', 'employee_documents', 'attendance_records',
        'attendance_corrections', 'leave_requests', 'leave_ledger_entries', 'salary_assignments',
        'payroll_results', 'payroll_result_lines', 'payslips', 'payment_transactions'
    ];
begin
    foreach t in array tenant_tables loop
        execute format('alter table payflow.%I enable row level security', t);
        execute format('alter table payflow.%I force row level security', t);
        execute format(
            'create policy tenant_isolation on payflow.%I as permissive for all to payflow_app '
            'using (company_id = (select payflow.current_company_id())) '
            'with check (company_id = (select payflow.current_company_id()))', t);
    end loop;

    foreach t in array self_scoped_tables loop
        execute format(
            'create policy self_scope on payflow.%I as restrictive for all to payflow_app '
            'using (not (select payflow.is_self_scope()) or employee_id = (select payflow.current_employee_id())) '
            'with check (not (select payflow.is_self_scope()) or employee_id = (select payflow.current_employee_id()))', t);
    end loop;
end
$$;

create policy own_notifications_read on payflow.notifications as restrictive for select to payflow_app
    using (user_id = (select payflow.current_user_id()));
create policy own_notifications_update on payflow.notifications as restrictive for update to payflow_app
    using (user_id = (select payflow.current_user_id()))
    with check (user_id = (select payflow.current_user_id()));
create policy own_announcement_reads on payflow.announcement_reads as restrictive for all to payflow_app
    using (user_id = (select payflow.current_user_id()))
    with check (user_id = (select payflow.current_user_id()));

alter table payflow.users enable row level security;
alter table payflow.users force row level security;
create policy users_select on payflow.users for select to payflow_app
    using (
        id = (select payflow.current_user_id())
        or exists (
            select 1 from payflow.memberships m
            where m.user_id = users.id and m.company_id = (select payflow.current_company_id())
        )
    );
create policy users_update on payflow.users for update to payflow_app
    using (id = (select payflow.current_user_id()))
    with check (id = (select payflow.current_user_id()));
create policy users_definer on payflow.users for all to payflow_definer
    using (true) with check (true);

alter table payflow.refresh_tokens enable row level security;
alter table payflow.refresh_tokens force row level security;
create policy refresh_tokens_owner on payflow.refresh_tokens for all to payflow_app
    using (user_id = (select payflow.current_user_id()))
    with check (user_id = (select payflow.current_user_id()));
create policy refresh_tokens_definer on payflow.refresh_tokens for select to payflow_definer
    using (true);

alter table payflow.companies enable row level security;
alter table payflow.companies force row level security;
create policy companies_select on payflow.companies for select to payflow_app
    using (
        id = (select payflow.current_company_id())
        or exists (
            select 1 from payflow.memberships m
            where m.company_id = companies.id
              and m.user_id = (select payflow.current_user_id())
              and m.status = 'ACTIVE'
        )
    );
create policy companies_insert on payflow.companies for insert to payflow_app
    with check (id = (select payflow.current_company_id()));
create policy companies_update on payflow.companies for update to payflow_app
    using (id = (select payflow.current_company_id()))
    with check (id = (select payflow.current_company_id()));
create policy companies_definer on payflow.companies for all to payflow_definer
    using (true) with check (true);

alter table payflow.memberships enable row level security;
alter table payflow.memberships force row level security;
create policy memberships_select on payflow.memberships for select to payflow_app
    using (
        company_id = (select payflow.current_company_id())
        or user_id = (select payflow.current_user_id())
    );
create policy memberships_insert on payflow.memberships for insert to payflow_app
    with check (company_id = (select payflow.current_company_id()));
create policy memberships_update on payflow.memberships for update to payflow_app
    using (company_id = (select payflow.current_company_id()))
    with check (company_id = (select payflow.current_company_id()));
create policy memberships_definer on payflow.memberships for select to payflow_definer
    using (true);

alter table payflow.membership_roles enable row level security;
alter table payflow.membership_roles force row level security;
create policy membership_roles_select on payflow.membership_roles for select to payflow_app
    using (
        company_id = (select payflow.current_company_id())
        or exists (
            select 1 from payflow.memberships m
            where m.id = membership_roles.membership_id
              and m.user_id = (select payflow.current_user_id())
        )
    );
create policy membership_roles_insert on payflow.membership_roles for insert to payflow_app
    with check (company_id = (select payflow.current_company_id()));
create policy membership_roles_delete on payflow.membership_roles for delete to payflow_app
    using (company_id = (select payflow.current_company_id()));

alter table payflow.invitations enable row level security;
alter table payflow.invitations force row level security;
create policy invitations_tenant on payflow.invitations for all to payflow_app
    using (company_id = (select payflow.current_company_id()))
    with check (company_id = (select payflow.current_company_id()));
create policy invitations_definer on payflow.invitations for all to payflow_definer
    using (true) with check (true);

alter table payflow.audit_logs enable row level security;
alter table payflow.audit_logs force row level security;
create policy audit_logs_select on payflow.audit_logs for select to payflow_app
    using (company_id = (select payflow.current_company_id()));
create policy audit_logs_insert on payflow.audit_logs for insert to payflow_app
    with check (company_id = (select payflow.current_company_id()));
create policy audit_logs_definer_select on payflow.audit_logs for select to payflow_definer
    using (true);
create policy audit_logs_definer_insert on payflow.audit_logs for insert to payflow_definer
    with check (true);

alter table payflow.outbox_events enable row level security;
alter table payflow.outbox_events force row level security;
create policy outbox_tenant on payflow.outbox_events for all to payflow_app
    using (company_id = (select payflow.current_company_id()))
    with check (company_id = (select payflow.current_company_id()));
create policy outbox_definer on payflow.outbox_events for all to payflow_definer
    using (true) with check (true);

alter table payflow.roles enable row level security;
alter table payflow.roles force row level security;
create policy roles_read on payflow.roles for select to payflow_app, payflow_definer using (true);
alter table payflow.permissions enable row level security;
alter table payflow.permissions force row level security;
create policy permissions_read on payflow.permissions for select to payflow_app, payflow_definer using (true);
alter table payflow.role_permissions enable row level security;
alter table payflow.role_permissions force row level security;
create policy role_permissions_read on payflow.role_permissions for select to payflow_app, payflow_definer using (true);

revoke insert on payflow.users from payflow_app;

grant select, insert, update on payflow.users to payflow_definer;
grant select on payflow.refresh_tokens to payflow_definer;
grant select, insert, update on payflow.companies to payflow_definer;
grant select on payflow.memberships to payflow_definer;
grant select, insert, update on payflow.invitations to payflow_definer;
grant select, insert on payflow.audit_logs to payflow_definer;
grant select, update on payflow.outbox_events to payflow_definer;
grant select on payflow.roles, payflow.permissions, payflow.role_permissions to payflow_definer;

revoke delete on all tables in schema payflow from payflow_app;
revoke truncate, references, trigger on all tables in schema payflow from payflow_app;
revoke insert, update on payflow.roles, payflow.permissions, payflow.role_permissions from payflow_app;
revoke update on payflow.audit_logs, payflow.employee_status_history, payflow.leave_ledger_entries,
    payflow.payroll_result_lines, payflow.payroll_run_events, payflow.report_jobs, payflow.stored_files
    from payflow_app;

grant delete on payflow.membership_roles, payflow.holidays, payflow.salary_structure_items,
    payflow.salary_structure_versions, payflow.leave_policy_versions, payflow.payroll_settings_versions,
    payflow.payroll_periods, payflow.refresh_tokens, payflow.employee_import_rows,
    payflow.employee_import_batches, payflow.attendance_records, payflow.announcement_reads,
    payflow.outbox_events, payflow.employee_schedule_assignments
    to payflow_app;

alter default privileges for role payflow_migrator in schema payflow revoke delete on tables from payflow_app;
