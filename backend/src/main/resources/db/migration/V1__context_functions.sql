create function payflow.current_company_id() returns uuid
    language sql stable
    set search_path = ''
as $$ select nullif(current_setting('app.company_id', true), '')::uuid $$;

create function payflow.current_user_id() returns uuid
    language sql stable
    set search_path = ''
as $$ select nullif(current_setting('app.user_id', true), '')::uuid $$;

create function payflow.current_employee_id() returns uuid
    language sql stable
    set search_path = ''
as $$ select nullif(current_setting('app.employee_id', true), '')::uuid $$;

create function payflow.is_self_scope() returns boolean
    language sql stable
    set search_path = ''
as $$ select coalesce(current_setting('app.scope', true), '') = 'SELF' $$;

create function payflow.touch_updated_at() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    new.updated_at := now();
    return new;
end
$$;

create function payflow.reject_mutation() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    raise exception 'IMMUTABLE_RECORD: % on payflow.% is not allowed', tg_op, tg_table_name
        using errcode = 'P0001';
end
$$;
