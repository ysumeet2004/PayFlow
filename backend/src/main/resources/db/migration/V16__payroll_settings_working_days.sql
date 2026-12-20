alter table payflow.payroll_settings_versions
    add column working_days smallint not null default 31,
    add constraint payroll_settings_working_days_range check (working_days between 1 and 127);
