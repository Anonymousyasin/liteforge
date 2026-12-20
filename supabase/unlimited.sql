-- LiteForge unlimited keys · Supabase migration 3
-- duration_days = 0 and device_limit = 0 mean unlimited.
-- Run after users.sql. Idempotent.

alter table public.lf_keys drop constraint if exists lf_keys_duration_days_check;
alter table public.lf_keys drop constraint if exists lf_keys_device_limit_check;
alter table public.lf_keys add constraint lf_keys_duration_days_check
    check (duration_days between 0 and 36500);
alter table public.lf_keys add constraint lf_keys_device_limit_check
    check (device_limit between 0 and 1000000);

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
        if k.device_limit > 0 and device_count >= k.device_limit then
            return jsonb_build_object('ok', false, 'reason', 'device_limit');
        end if;
        insert into public.lf_devices (key_id, hwid, model)
        values (k.id, btrim(p_hwid), coalesce(p_model, ''));
        if k.expires_at is null then
            update public.lf_keys
            set expires_at = case
                    when k.duration_days = 0 then 'infinity'::timestamptz
                    else now() + make_interval(days => k.duration_days) end
            where id = k.id
            returning * into k;
        end if;
    else
        update public.lf_devices
        set last_seen = now(), model = coalesce(p_model, model)
        where id = device_id;
    end if;

    update public.lf_keys set last_seen = now() where id = k.id;
    return jsonb_build_object('ok', true, 'key', k.key,
        'expires_at', case when k.expires_at = 'infinity'::timestamptz
            then 'unlimited' else k.expires_at::text end);
end;
$$;

drop function if exists public.admin_create_key(text, int, int, text, text, boolean, text);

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
    days := greatest(0, least(36500, coalesce(p_duration, 7)));
    limit_count := greatest(0, least(1000000, coalesce(p_device_limit, 1)));
    hwid_value := btrim(coalesce(p_hwid, ''));

    for i in 1..qty loop
        loop
            new_key := public.lf_gen_key();
            exit when not exists (select 1 from public.lf_keys where key = new_key);
        end loop;
        insert into public.lf_keys (key, duration_days, device_limit, expires_at, owner_name)
        values (new_key, days, limit_count,
            case when hwid_value <> '' then
                case when days = 0 then 'infinity'::timestamptz
                     else now() + make_interval(days => days) end
            else null end,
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

revoke all on function public.admin_create_key(text, int, int, text, text, boolean, text) from public;
grant execute on function public.admin_create_key(text, int, int, text, text, boolean, text) to anon;

update public.lf_keys
set duration_days = 0, device_limit = 0, expires_at = 'infinity'::timestamptz
where key = 'LF-3VD9-K3J3-3JE6';
