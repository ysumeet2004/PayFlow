create function payflow.guard_attendance_period() returns trigger
    language plpgsql
    set search_path = ''
as $$
declare
    target_company uuid;
    target_date date;
begin
    if tg_op in ('UPDATE', 'DELETE') then
        if exists (
            select 1 from payflow.payroll_periods p
            where p.company_id = old.company_id and p.status in ('LOCKED', 'FINALIZED')
              and old.work_date between p.period_start and p.period_end
        ) then
            raise exception 'PERIOD_LOCKED: attendance for % is locked by payroll', old.work_date using errcode = 'P0001';
        end if;
    end if;
    if tg_op in ('INSERT', 'UPDATE') then
        target_company := new.company_id;
        target_date := new.work_date;
        if exists (
            select 1 from payflow.payroll_periods p
            where p.company_id = target_company and p.status in ('LOCKED', 'FINALIZED')
              and target_date between p.period_start and p.period_end
        ) then
            raise exception 'PERIOD_LOCKED: attendance for % is locked by payroll', target_date using errcode = 'P0001';
        end if;
        return new;
    end if;
    return old;
end
$$;

create trigger attendance_period_lock before insert or update or delete on payflow.attendance_records
    for each row execute function payflow.guard_attendance_period();

create trigger corrections_period_lock before insert on payflow.attendance_corrections
    for each row execute function payflow.guard_attendance_period();
