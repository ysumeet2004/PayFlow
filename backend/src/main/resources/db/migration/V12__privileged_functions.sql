create function payflow.auth_find_user_by_email(p_email text)
    returns table (
        id                 uuid,
        email              text,
        full_name          text,
        password_hash      text,
        status             text,
        platform_role      text,
        failed_login_count integer,
        locked_until       timestamptz
    )
    language sql stable security definer
    set search_path = ''
as $$
    select u.id, u.email, u.full_name, u.password_hash, u.status, u.platform_role, u.failed_login_count, u.locked_until
    from payflow.users u
    where u.email = lower(btrim(p_email))
$$;

create function payflow.auth_create_user(p_email text, p_full_name text, p_password_hash text)
    returns uuid
    language plpgsql volatile security definer
    set search_path = ''
as $$
declare
    new_id uuid;
begin
    if p_password_hash is null or char_length(p_password_hash) < 40 then
        raise exception 'INVALID_ARGUMENT: password hash is required' using errcode = '22023';
    end if;
    insert into payflow.users (email, full_name, password_hash)
    values (lower(btrim(p_email)), btrim(p_full_name), p_password_hash)
    returning users.id into new_id;
    return new_id;
end
$$;

create function payflow.auth_record_login(p_user_id uuid, p_success boolean, p_max_attempts integer, p_lock_minutes integer)
    returns void
    language plpgsql volatile security definer
    set search_path = ''
as $$
begin
    if p_max_attempts not between 3 and 20 or p_lock_minutes not between 1 and 1440 then
        raise exception 'INVALID_ARGUMENT: lockout configuration out of range' using errcode = '22023';
    end if;
    if p_success then
        update payflow.users u
        set failed_login_count = 0, locked_until = null, last_login_at = now()
        where u.id = p_user_id;
    else
        update payflow.users u
        set failed_login_count = u.failed_login_count + 1,
            locked_until = case
                when u.failed_login_count + 1 >= p_max_attempts then now() + make_interval(mins => p_lock_minutes)
                else u.locked_until
            end
        where u.id = p_user_id;
    end if;
end
$$;

create function payflow.auth_audit(
    p_action text,
    p_user_id uuid,
    p_ip_address inet,
    p_user_agent text,
    p_correlation_id text,
    p_metadata jsonb
)
    returns void
    language plpgsql volatile security definer
    set search_path = ''
as $$
begin
    if p_action not in ('LOGIN_SUCCEEDED', 'LOGIN_FAILED', 'LOGIN_LOCKED', 'LOGOUT', 'USER_REGISTERED',
                        'PASSWORD_CHANGED', 'REFRESH_TOKEN_REUSE_DETECTED', 'INVITATION_ACCEPTED') then
        raise exception 'INVALID_ARGUMENT: % is not an authentication audit action', p_action using errcode = '22023';
    end if;
    insert into payflow.audit_logs (company_id, actor_user_id, action, entity_type, entity_id, correlation_id, ip_address, user_agent, metadata)
    values (null, p_user_id, p_action, 'USER', p_user_id, left(p_correlation_id, 100), p_ip_address, left(p_user_agent, 300),
            coalesce(p_metadata, '{}'::jsonb) || jsonb_build_object('scope', 'AUTH'));
end
$$;

create function payflow.auth_find_refresh_token(p_token_hash text)
    returns table (
        id         uuid,
        user_id    uuid,
        family_id  uuid,
        company_id uuid,
        expires_at timestamptz,
        rotated_at timestamptz,
        revoked_at timestamptz
    )
    language sql stable security definer
    set search_path = ''
as $$
    select t.id, t.user_id, t.family_id, t.company_id, t.expires_at, t.rotated_at, t.revoked_at
    from payflow.refresh_tokens t
    where t.token_hash = p_token_hash
$$;

create function payflow.auth_find_invitation(p_token_hash text)
    returns table (
        id           uuid,
        company_id   uuid,
        company_name text,
        email        text,
        full_name    text,
        role_codes   text[],
        purpose      text,
        employee_id  uuid,
        status       text,
        expires_at   timestamptz
    )
    language sql stable security definer
    set search_path = ''
as $$
    select i.id, i.company_id, c.display_name, i.email, i.full_name, i.role_codes, i.purpose, i.employee_id, i.status, i.expires_at
    from payflow.invitations i
    join payflow.companies c on c.id = i.company_id
    where i.token_hash = p_token_hash
$$;

create function payflow.platform_is_super_admin(p_user_id uuid)
    returns boolean
    language sql stable security definer
    set search_path = ''
as $$
    select exists (
        select 1 from payflow.users u
        where u.id = p_user_id and u.platform_role = 'SUPER_ADMIN' and u.status = 'ACTIVE'
    )
$$;

create function payflow.platform_assert_super_admin()
    returns uuid
    language plpgsql stable security definer
    set search_path = ''
as $$
declare
    actor uuid := payflow.current_user_id();
begin
    if actor is null or not payflow.platform_is_super_admin(actor) then
        raise exception 'FORBIDDEN: platform administrator required' using errcode = '42501';
    end if;
    return actor;
end
$$;

create function payflow.platform_list_companies()
    returns table (
        id                uuid,
        display_name      text,
        legal_name        text,
        country_code      char(2),
        currency          char(3),
        status            text,
        onboarding_status text,
        created_at        timestamptz,
        member_count      bigint
    )
    language plpgsql stable security definer
    set search_path = ''
as $$
begin
    perform payflow.platform_assert_super_admin();
    return query
        select c.id, c.display_name, c.legal_name, c.country_code, c.currency, c.status, c.onboarding_status, c.created_at,
               (select count(*) from payflow.memberships m where m.company_id = c.id and m.status = 'ACTIVE')
        from payflow.companies c
        order by c.created_at desc;
end
$$;

create function payflow.platform_create_company(
    p_display_name text,
    p_country_code text,
    p_currency text,
    p_timezone text,
    p_admin_email text,
    p_admin_name text,
    p_token_hash text,
    p_expires_at timestamptz
)
    returns table (company_id uuid, invitation_id uuid)
    language plpgsql volatile security definer
    set search_path = ''
as $$
declare
    actor uuid := payflow.platform_assert_super_admin();
    new_company uuid;
    new_invitation uuid;
begin
    if p_expires_at <= now() or p_expires_at > now() + interval '30 days' then
        raise exception 'INVALID_ARGUMENT: invitation expiry out of range' using errcode = '22023';
    end if;
    insert into payflow.companies (display_name, country_code, currency, timezone, created_by)
    values (btrim(p_display_name), upper(p_country_code), upper(p_currency), p_timezone, actor)
    returning companies.id into new_company;
    insert into payflow.invitations (company_id, email, full_name, role_codes, purpose, token_hash, expires_at, invited_by)
    values (new_company, lower(btrim(p_admin_email)), btrim(p_admin_name), array['COMPANY_ADMIN'], 'COMPANY_ADMIN', p_token_hash, p_expires_at, actor)
    returning invitations.id into new_invitation;
    insert into payflow.audit_logs (company_id, actor_user_id, action, entity_type, entity_id, metadata)
    values (new_company, actor, 'COMPANY_CREATED', 'COMPANY', new_company,
            jsonb_build_object('scope', 'PLATFORM', 'adminInvitationId', new_invitation));
    return query select new_company, new_invitation;
end
$$;

create function payflow.platform_set_company_status(p_company_id uuid, p_status text, p_reason text)
    returns void
    language plpgsql volatile security definer
    set search_path = ''
as $$
declare
    actor uuid := payflow.platform_assert_super_admin();
    previous text;
begin
    if p_status not in ('ACTIVE', 'SUSPENDED', 'CLOSED') then
        raise exception 'INVALID_ARGUMENT: unknown company status %', p_status using errcode = '22023';
    end if;
    if char_length(btrim(coalesce(p_reason, ''))) < 3 then
        raise exception 'INVALID_ARGUMENT: a reason is required' using errcode = '22023';
    end if;
    select c.status into previous from payflow.companies c where c.id = p_company_id for update;
    if previous is null then
        raise exception 'NOT_FOUND: company not found' using errcode = 'P0002';
    end if;
    update payflow.companies c set status = p_status where c.id = p_company_id;
    insert into payflow.audit_logs (company_id, actor_user_id, action, entity_type, entity_id, changes, metadata)
    values (p_company_id, actor, 'COMPANY_STATUS_CHANGED', 'COMPANY', p_company_id,
            jsonb_build_object('before', jsonb_build_object('status', previous), 'after', jsonb_build_object('status', p_status)),
            jsonb_build_object('scope', 'PLATFORM', 'reason', btrim(p_reason)));
end
$$;

create function payflow.platform_audit_events(p_limit integer, p_before timestamptz)
    returns table (
        id            uuid,
        company_id    uuid,
        actor_user_id uuid,
        action        text,
        entity_type   text,
        entity_id     uuid,
        occurred_at   timestamptz,
        ip_address    inet,
        metadata      jsonb
    )
    language plpgsql stable security definer
    set search_path = ''
as $$
begin
    perform payflow.platform_assert_super_admin();
    return query
        select a.id, a.company_id, a.actor_user_id, a.action, a.entity_type, a.entity_id, a.occurred_at, a.ip_address, a.metadata
        from payflow.audit_logs a
        where (a.company_id is null or a.metadata ->> 'scope' = 'PLATFORM')
          and a.occurred_at < coalesce(p_before, 'infinity'::timestamptz)
        order by a.occurred_at desc
        limit greatest(1, least(coalesce(p_limit, 50), 200));
end
$$;

create function payflow.outbox_claim(p_limit integer)
    returns table (
        id             uuid,
        company_id     uuid,
        event_type     text,
        aggregate_type text,
        aggregate_id   uuid,
        payload        jsonb,
        attempts       integer
    )
    language sql volatile security definer
    set search_path = ''
as $$
    update payflow.outbox_events o
    set attempts = o.attempts + 1,
        available_at = now() + interval '2 minutes'
    where o.id in (
        select e.id from payflow.outbox_events e
        where e.status = 'PENDING' and e.available_at <= now()
        order by e.available_at
        limit greatest(1, least(coalesce(p_limit, 20), 100))
        for update skip locked
    )
    returning o.id, o.company_id, o.event_type, o.aggregate_type, o.aggregate_id, o.payload, o.attempts
$$;

create function payflow.outbox_complete(p_id uuid, p_error text)
    returns void
    language plpgsql volatile security definer
    set search_path = ''
as $$
begin
    if p_error is null then
        update payflow.outbox_events o
        set status = 'PROCESSED', processed_at = now(), last_error = null
        where o.id = p_id and o.status = 'PENDING';
    else
        update payflow.outbox_events o
        set status = case when o.attempts >= 10 then 'FAILED' else 'PENDING' end,
            available_at = now() + make_interval(mins => least(o.attempts * o.attempts, 60)),
            last_error = left(p_error, 1000)
        where o.id = p_id and o.status = 'PENDING';
    end if;
end
$$;

grant create on schema payflow to payflow_definer;

do $$
declare
    fn regprocedure;
begin
    for fn in
        select p.oid::regprocedure
        from pg_proc p
        join pg_namespace n on n.oid = p.pronamespace
        where n.nspname = 'payflow' and p.prosecdef
    loop
        execute format('alter function %s owner to payflow_definer', fn);
        execute format('revoke all on function %s from public', fn);
        execute format('grant execute on function %s to payflow_app', fn);
    end loop;
end
$$;

revoke execute on function payflow.platform_assert_super_admin() from payflow_app;
grant execute on function payflow.current_user_id() to payflow_definer;
grant execute on function payflow.platform_is_super_admin(uuid) to payflow_definer;
revoke create on schema payflow from payflow_definer;
