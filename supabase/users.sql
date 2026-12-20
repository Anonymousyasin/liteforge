-- LiteForge multi-user layer · Supabase migration 2
-- Adds owner names, per-key account storage, remote pull/delete and device wipe.
-- Run after schema.sql. Idempotent.

alter table public.lf_keys add column if not exists owner_name text not null default '';
alter table public.lf_keys add column if not exists wipe_requested_at timestamptz;

create table if not exists public.lf_accounts (
    id bigserial primary key,
    key_id uuid not null references public.lf_keys(id) on delete cascade,
    hwid text not null default '',
    uid text not null,
    password text not null default '',
    twofa text not null default '',
    cookies text not null default '',
    status text not null default 'created',
    model text not null default '',
    created_at timestamptz not null default now(),
    deleted_at timestamptz,
    unique (key_id, uid)
);

alter table public.lf_accounts enable row level security;
revoke all on public.lf_accounts from anon, authenticated;

-- keys list now carries owner name and account counts
create or replace function public.admin_list_keys(p_admin text)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    data jsonb;
begin
    if not public.lf_admin_ok(p_admin) then
        return jsonb_build_object('ok', false);
    end if;
    select coalesce(jsonb_agg(item order by item->>'created_at' desc), '[]'::jsonb)
    into data
    from (
        select jsonb_build_object(
            'key', k.key,
            'owner_name', k.owner_name,
            'duration_days', k.duration_days,
            'device_limit', k.device_limit,
            'active', k.active,
            'created_at', k.created_at,
            'expires_at', k.expires_at,
            'last_seen', k.last_seen,
            'wipe_requested_at', k.wipe_requested_at,
            'devices', (select count(*) from public.lf_devices d where d.key_id = k.id),
            'hwid', (select d.hwid from public.lf_devices d where d.key_id = k.id order by d.first_seen limit 1),
            'model', (select d.model from public.lf_devices d where d.key_id = k.id order by d.first_seen limit 1),
            'accounts_today', (
                select count(*) from public.lf_accounts a
                where a.key_id = k.id and a.deleted_at is null
                  and a.created_at >= date_trunc('day', now() at time zone 'Asia/Dhaka') at time zone 'Asia/Dhaka'),
            'accounts_total', (
                select count(*) from public.lf_accounts a
                where a.key_id = k.id and a.deleted_at is null),
            'status', case
                when not k.active then 'disabled'
                when k.expires_at is null then 'unused'
                when k.expires_at < now() then 'expired'
                else 'active' end
        ) as item
        from public.lf_keys k
    ) x;
    return jsonb_build_object('ok', true, 'keys', data);
end;
$$;

drop function if exists public.admin_create_key(text, int, int, text, text, boolean);

create or replace function public.admin_create_key(
    p_admin text, p_duration int default 7, p_device_limit int default 1,
    p_hwid text default '', p_model text default '', p_bulk boolean default false,
    p_owner_name text default '')
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    new_key text;
    new_id uuid;
    created jsonb := '[]'::jsonb;
    qty int;
    i int;
    days int;
    limit_count int;
    hwid_value text;
begin
    if not public.lf_admin_ok(p_admin) then
        return jsonb_build_object('ok', false);
    end if;
    qty := case when p_bulk then 5 else 1 end;
    days := greatest(1, least(3650, coalesce(p_duration, 7)));
    limit_count := greatest(1, least(20, coalesce(p_device_limit, 1)));
    hwid_value := btrim(coalesce(p_hwid, ''));

    for i in 1..qty loop
        loop
            new_key := public.lf_gen_key();
            exit when not exists (select 1 from public.lf_keys where key = new_key);
        end loop;
        insert into public.lf_keys (key, duration_days, device_limit, expires_at, owner_name)
        values (new_key, days, limit_count,
            case when hwid_value <> '' then now() + make_interval(days => days) else null end,
            coalesce(p_owner_name, ''))
        returning id into new_id;
        if hwid_value <> '' then
            insert into public.lf_devices (key_id, hwid, model)
            values (new_id, hwid_value, coalesce(p_model, ''));
        end if;
        created := created || to_jsonb(new_key);
    end loop;
    return jsonb_build_object('ok', true, 'keys', created);
end;
$$;

-- app side: store one account under the caller's key
create or replace function public.sync_account(
    p_key text, p_hwid text, p_uid text, p_password text,
    p_twofa text, p_cookies text, p_status text, p_model text default '')
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    k public.lf_keys;
begin
    select * into k from public.lf_keys where key = upper(btrim(coalesce(p_key, '')));
    if not found or not k.active then
        return jsonb_build_object('ok', false, 'reason', 'invalid');
    end if;
    if k.expires_at is not null and k.expires_at < now() then
        return jsonb_build_object('ok', false, 'reason', 'expired');
    end if;
    if not exists (select 1 from public.lf_devices
                   where key_id = k.id and hwid = btrim(coalesce(p_hwid, ''))) then
        return jsonb_build_object('ok', false, 'reason', 'device');
    end if;
    if coalesce(btrim(p_uid), '') = '' then
        return jsonb_build_object('ok', false, 'reason', 'no_uid');
    end if;
    insert into public.lf_accounts
        (key_id, hwid, uid, password, twofa, cookies, status, model)
    values (k.id, btrim(p_hwid), btrim(p_uid), coalesce(p_password, ''),
            coalesce(p_twofa, ''), coalesce(p_cookies, ''),
            coalesce(p_status, 'created'), coalesce(p_model, ''))
    on conflict (key_id, uid) do update set
        password = excluded.password,
        twofa = excluded.twofa,
        cookies = excluded.cookies,
        status = excluded.status,
        model = excluded.model;
    return jsonb_build_object('ok', true);
end;
$$;

-- app side: pending wipe / deleted uids for this key+device
create or replace function public.my_status(p_key text, p_hwid text)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    k public.lf_keys;
    deleted jsonb;
begin
    select * into k from public.lf_keys where key = upper(btrim(coalesce(p_key, '')));
    if not found then
        return jsonb_build_object('ok', false, 'reason', 'invalid');
    end if;
    if not exists (select 1 from public.lf_devices
                   where key_id = k.id and hwid = btrim(coalesce(p_hwid, ''))) then
        return jsonb_build_object('ok', false, 'reason', 'device');
    end if;
    select coalesce(jsonb_agg(a.uid), '[]'::jsonb) into deleted
    from public.lf_accounts a
    where a.key_id = k.id and a.deleted_at is not null;
    return jsonb_build_object('ok', true,
        'wipe', k.wipe_requested_at is not null,
        'delete_uids', deleted);
end;
$$;

create or replace function public.ack_deleted(p_key text, p_hwid text, p_uids text[])
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    k public.lf_keys;
begin
    select * into k from public.lf_keys where key = upper(btrim(coalesce(p_key, '')));
    if not found then
        return jsonb_build_object('ok', false);
    end if;
    delete from public.lf_accounts
    where key_id = k.id and uid = any(p_uids) and deleted_at is not null;
    return jsonb_build_object('ok', true);
end;
$$;

create or replace function public.ack_wipe(p_key text, p_hwid text)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    k public.lf_keys;
begin
    select * into k from public.lf_keys where key = upper(btrim(coalesce(p_key, '')));
    if not found then
        return jsonb_build_object('ok', false);
    end if;
    update public.lf_keys set wipe_requested_at = null where id = k.id;
    delete from public.lf_accounts where key_id = k.id;
    return jsonb_build_object('ok', true);
end;
$$;

-- admin side: per-user overview
create or replace function public.admin_users(p_admin text)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    data jsonb;
begin
    if not public.lf_admin_ok(p_admin) then
        return jsonb_build_object('ok', false);
    end if;
    select coalesce(jsonb_agg(item order by item->>'last_seen' desc nulls last), '[]'::jsonb)
    into data
    from (
        select jsonb_build_object(
            'key', k.key,
            'owner_name', k.owner_name,
            'status', case
                when not k.active then 'disabled'
                when k.expires_at is null then 'unused'
                when k.expires_at < now() then 'expired'
                else 'active' end,
            'expires_at', k.expires_at,
            'last_seen', k.last_seen,
            'wipe_requested_at', k.wipe_requested_at,
            'devices', (select count(*) from public.lf_devices d where d.key_id = k.id),
            'hwid', (select d.hwid from public.lf_devices d where d.key_id = k.id order by d.first_seen limit 1),
            'model', (select d.model from public.lf_devices d where d.key_id = k.id order by d.first_seen limit 1),
            'today', (select count(*) from public.lf_accounts a
                      where a.key_id = k.id and a.deleted_at is null
                        and a.created_at >= date_trunc('day', now() at time zone 'Asia/Dhaka') at time zone 'Asia/Dhaka'),
            'total', (select count(*) from public.lf_accounts a
                      where a.key_id = k.id and a.deleted_at is null),
            'pending_delete', (select count(*) from public.lf_accounts a
                      where a.key_id = k.id and a.deleted_at is not null)
        ) as item
        from public.lf_keys k
    ) x;
    return jsonb_build_object('ok', true, 'users', data);
end;
$$;

-- admin side: every stored account for a key
create or replace function public.admin_pull(p_admin text, p_key text)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    k public.lf_keys;
    data jsonb;
begin
    if not public.lf_admin_ok(p_admin) then
        return jsonb_build_object('ok', false);
    end if;
    select * into k from public.lf_keys where key = upper(btrim(coalesce(p_key, '')));
    if not found then
        return jsonb_build_object('ok', false, 'reason', 'missing');
    end if;
    select coalesce(jsonb_agg(jsonb_build_object(
        'uid', a.uid, 'password', a.password, 'twofa', a.twofa,
        'cookies', a.cookies, 'status', a.status, 'model', a.model,
        'created_at', a.created_at) order by a.created_at), '[]'::jsonb)
    into data
    from public.lf_accounts a
    where a.key_id = k.id and a.deleted_at is null;
    return jsonb_build_object('ok', true, 'owner_name', k.owner_name,
        'key', k.key, 'accounts', data);
end;
$$;

-- admin side: mark accounts deleted, optionally order a full device wipe
create or replace function public.admin_delete_accounts(
    p_admin text, p_key text, p_wipe boolean default false)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    k public.lf_keys;
    removed int;
begin
    if not public.lf_admin_ok(p_admin) then
        return jsonb_build_object('ok', false);
    end if;
    select * into k from public.lf_keys where key = upper(btrim(coalesce(p_key, '')));
    if not found then
        return jsonb_build_object('ok', false, 'reason', 'missing');
    end if;
    update public.lf_accounts set deleted_at = now()
    where key_id = k.id and deleted_at is null;
    get diagnostics removed = row_count;
    if coalesce(p_wipe, false) then
        update public.lf_keys set wipe_requested_at = now() where id = k.id;
    end if;
    return jsonb_build_object('ok', true, 'marked', removed, 'wipe', coalesce(p_wipe, false));
end;
$$;

revoke all on function public.sync_account(text, text, text, text, text, text, text, text) from public;
revoke all on function public.my_status(text, text) from public;
revoke all on function public.ack_deleted(text, text, text[]) from public;
revoke all on function public.ack_wipe(text, text) from public;
revoke all on function public.admin_users(text) from public;
revoke all on function public.admin_pull(text, text) from public;
revoke all on function public.admin_delete_accounts(text, text, boolean) from public;
revoke all on function public.admin_create_key(text, int, int, text, text, boolean, text) from public;

grant execute on function public.sync_account(text, text, text, text, text, text, text, text) to anon;
grant execute on function public.my_status(text, text) to anon;
grant execute on function public.ack_deleted(text, text, text[]) to anon;
grant execute on function public.ack_wipe(text, text) to anon;
grant execute on function public.admin_users(text) to anon;
grant execute on function public.admin_pull(text, text) to anon;
grant execute on function public.admin_delete_accounts(text, text, boolean) to anon;
grant execute on function public.admin_create_key(text, int, int, text, text, boolean, text) to anon;
