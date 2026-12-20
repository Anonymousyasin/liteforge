-- LiteForge access keys · Supabase schema
-- Run once in the Supabase SQL editor (project owner). Safe to re-run.
-- Admin key hash is baked in below; the plaintext admin key is delivered to dj separately.

create extension if not exists pgcrypto with schema extensions;

create table if not exists public.lf_config (
    id int primary key default 1 check (id = 1),
    admin_hash text not null
);

create table if not exists public.lf_keys (
    id uuid primary key default gen_random_uuid(),
    key text not null unique,
    duration_days int not null default 7 check (duration_days between 1 and 3650),
    device_limit int not null default 1 check (device_limit between 1 and 20),
    note text not null default '',
    active boolean not null default true,
    created_at timestamptz not null default now(),
    expires_at timestamptz,
    last_seen timestamptz
);

create table if not exists public.lf_devices (
    id bigserial primary key,
    key_id uuid not null references public.lf_keys(id) on delete cascade,
    hwid text not null,
    model text not null default '',
    first_seen timestamptz not null default now(),
    last_seen timestamptz not null default now(),
    unique (key_id, hwid)
);

insert into public.lf_config (id, admin_hash)
values (1, '0e1f8ec400992f3f3f5ff812bef8c054d718472c005f0f1d920d3b81e6dd2fae')
on conflict (id) do nothing;

alter table public.lf_keys enable row level security;
alter table public.lf_devices enable row level security;
alter table public.lf_config enable row level security;

revoke all on public.lf_keys, public.lf_devices, public.lf_config from anon, authenticated;

-- ---------------------------------------------------------------- helpers

create or replace function public.lf_admin_ok(p_admin text)
returns boolean
language sql
stable
security definer
set search_path = public, extensions
as $$
    select exists (
        select 1 from public.lf_config
        where id = 1
          and admin_hash = encode(digest(coalesce(p_admin, ''), 'sha256'), 'hex')
    );
$$;

create or replace function public.lf_gen_key()
returns text
language plpgsql
volatile
as $$
declare
    alphabet text := 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
    parts text[] := '{}';
    part text;
    i int;
    j int;
begin
    for i in 1..3 loop
        part := '';
        for j in 1..4 loop
            part := part || substr(alphabet,
                1 + floor(random() * length(alphabet))::int, 1);
        end loop;
        parts := array_append(parts, part);
    end loop;
    return 'LF-' || array_to_string(parts, '-');
end;
$$;

-- ---------------------------------------------------------------- client

create or replace function public.validate_access_key(
    p_key text, p_hwid text, p_model text)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    k public.lf_keys;
    device_count int;
    device_id bigint;
begin
    select * into k from public.lf_keys
    where key = upper(btrim(coalesce(p_key, '')))
    for update;
    if not found then
        return jsonb_build_object('ok', false, 'reason', 'invalid');
    end if;
    if not k.active then
        return jsonb_build_object('ok', false, 'reason', 'disabled');
    end if;
    if k.expires_at is not null and k.expires_at < now() then
        return jsonb_build_object('ok', false, 'reason', 'expired',
            'expires_at', k.expires_at);
    end if;
    if coalesce(btrim(p_hwid), '') = '' then
        return jsonb_build_object('ok', false, 'reason', 'no_hwid');
    end if;

    select count(*) into device_count from public.lf_devices where key_id = k.id;
    select id into device_id from public.lf_devices
    where key_id = k.id and hwid = btrim(p_hwid);

    if device_id is null then
        if device_count >= k.device_limit then
            return jsonb_build_object('ok', false, 'reason', 'device_limit');
        end if;
        insert into public.lf_devices (key_id, hwid, model)
        values (k.id, btrim(p_hwid), coalesce(p_model, ''));
        if k.expires_at is null then
            update public.lf_keys
            set expires_at = now() + make_interval(days => k.duration_days)
            where id = k.id
            returning * into k;
        end if;
    else
        update public.lf_devices
        set last_seen = now(), model = coalesce(p_model, model)
        where id = device_id;
    end if;

    update public.lf_keys set last_seen = now() where id = k.id;
    return jsonb_build_object('ok', true, 'key', k.key, 'expires_at', k.expires_at);
end;
$$;

-- ---------------------------------------------------------------- admin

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
            'duration_days', k.duration_days,
            'device_limit', k.device_limit,
            'active', k.active,
            'created_at', k.created_at,
            'expires_at', k.expires_at,
            'last_seen', k.last_seen,
            'devices', (select count(*) from public.lf_devices d where d.key_id = k.id),
            'hwid', (select d.hwid from public.lf_devices d where d.key_id = k.id order by d.first_seen limit 1),
            'model', (select d.model from public.lf_devices d where d.key_id = k.id order by d.first_seen limit 1),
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

create or replace function public.admin_stats(p_admin text)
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
    select jsonb_build_object(
        'total', count(*),
        'active', count(*) filter (where active and expires_at is not null and expires_at >= now()),
        'unused', count(*) filter (where expires_at is null),
        'expired', count(*) filter (where expires_at is not null and expires_at < now()),
        'devices', (select count(*) from public.lf_devices)
    ) into data
    from public.lf_keys;
    return jsonb_build_object('ok', true, 'stats', data);
end;
$$;

create or replace function public.admin_create_key(
    p_admin text, p_duration int default 7, p_device_limit int default 1,
    p_hwid text default '', p_model text default '', p_bulk boolean default false)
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
        insert into public.lf_keys (key, duration_days, device_limit, expires_at)
        values (new_key, days, limit_count,
            case when hwid_value <> '' then now() + make_interval(days => days) else null end)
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

create or replace function public.admin_delete_key(p_admin text, p_key text)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    removed int;
begin
    if not public.lf_admin_ok(p_admin) then
        return jsonb_build_object('ok', false);
    end if;
    delete from public.lf_keys where key = upper(btrim(coalesce(p_key, '')));
    get diagnostics removed = row_count;
    return jsonb_build_object('ok', true, 'deleted', removed);
end;
$$;

create or replace function public.admin_reset_key(p_admin text, p_key text)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    target uuid;
begin
    if not public.lf_admin_ok(p_admin) then
        return jsonb_build_object('ok', false);
    end if;
    select id into target from public.lf_keys
    where key = upper(btrim(coalesce(p_key, '')));
    if target is null then
        return jsonb_build_object('ok', false, 'reason', 'missing');
    end if;
    delete from public.lf_devices where key_id = target;
    update public.lf_keys set expires_at = null, last_seen = null where id = target;
    return jsonb_build_object('ok', true);
end;
$$;

create or replace function public.admin_toggle_key(p_admin text, p_key text, p_active boolean)
returns jsonb
language plpgsql
security definer
set search_path = public, extensions
as $$
begin
    if not public.lf_admin_ok(p_admin) then
        return jsonb_build_object('ok', false);
    end if;
    update public.lf_keys set active = coalesce(p_active, true)
    where key = upper(btrim(coalesce(p_key, '')));
    return jsonb_build_object('ok', true);
end;
$$;

-- ---------------------------------------------------------------- grants

revoke all on function public.lf_admin_ok(text) from public;
revoke all on function public.lf_gen_key() from public;
revoke all on function public.validate_access_key(text, text, text) from public;
revoke all on function public.admin_list_keys(text) from public;
revoke all on function public.admin_stats(text) from public;
revoke all on function public.admin_create_key(text, int, int, text, text, boolean) from public;
revoke all on function public.admin_delete_key(text, text) from public;
revoke all on function public.admin_reset_key(text, text) from public;
revoke all on function public.admin_toggle_key(text, text, boolean) from public;

grant execute on function public.validate_access_key(text, text, text) to anon;
grant execute on function public.admin_list_keys(text) to anon;
grant execute on function public.admin_stats(text) to anon;
grant execute on function public.admin_create_key(text, int, int, text, text, boolean) to anon;
grant execute on function public.admin_delete_key(text, text) to anon;
grant execute on function public.admin_reset_key(text, text) to anon;
grant execute on function public.admin_toggle_key(text, text, boolean) to anon;
