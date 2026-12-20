create function payflow.guard_salary_assignment_delete() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if old.effective_to is not null then
        raise exception 'IMMUTABLE_RECORD: only the latest salary assignment can be removed' using errcode = 'P0001';
    end if;
    if exists (
        select 1 from payflow.payroll_periods p
        where p.company_id = old.company_id and p.status = 'FINALIZED' and p.period_end >= old.effective_from
    ) or exists (
        select 1 from payflow.payroll_results r
        where r.company_id = old.company_id and r.snapshot ->> 'salaryAssignmentId' = old.id::text
    ) then
        raise exception 'IMMUTABLE_RECORD: salary assignments used by payroll cannot be removed' using errcode = 'P0001';
    end if;
    return old;
end
$$;

create trigger salary_assignments_delete_guard before delete on payflow.salary_assignments
    for each row execute function payflow.guard_salary_assignment_delete();

grant delete on payflow.salary_assignments to payflow_app;
