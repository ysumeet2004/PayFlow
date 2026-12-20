create or replace function payflow.touch_updated_at() returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    if coalesce(current_setting('app.maintenance', true), '') = 'REKEY' then
        new.updated_at := old.updated_at;
    else
        new.updated_at := now();
    end if;
    return new;
end
$$;
