alter table payflow.payroll_variable_inputs add column updated_by uuid references payflow.users (id);
create index variable_inputs_updated_by_idx on payflow.payroll_variable_inputs (updated_by);
