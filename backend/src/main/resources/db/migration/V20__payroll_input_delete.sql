create function payflow.guard_variable_input_delete() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if old.status = 'APPROVED' then
        raise exception 'IMMUTABLE_RECORD: approved payroll inputs cannot be deleted' using errcode = 'P0001';
    end if;
    if exists (select 1 from payflow.payroll_periods p where p.id = old.period_id and p.status <> 'OPEN') then
        raise exception 'PERIOD_LOCKED: payroll inputs of a locked period cannot be deleted' using errcode = 'P0001';
    end if;
    return old;
end
$$;

create trigger variable_inputs_delete_guard before delete on payflow.payroll_variable_inputs
    for each row execute function payflow.guard_variable_input_delete();

grant delete on payflow.payroll_variable_inputs to payflow_app;
