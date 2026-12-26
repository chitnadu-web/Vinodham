-- Vinodham access system. Run in the Supabase SQL editor (test in a staging project first).
-- Independent of ManaStream's access_codes tables, so both apps can share one project.
-- No table is readable by the app directly: it only calls the SECURITY DEFINER functions below.

create extension if not exists pgcrypto;

create table if not exists public.vin_pins (
  pin text primary key check (pin ~ '^[0-9]{6}$'),
  note text not null default '',
  enabled boolean not null default true,
  expires_at timestamptz,
  max_devices integer not null default 1 check (max_devices > 0),
  created_at timestamptz not null default now()
);

create table if not exists public.vin_devices (
  pin text not null references public.vin_pins(pin) on delete cascade on update cascade,
  device_id text not null,
  device_name text not null default '',
  active boolean not null default true,
  activated_at timestamptz not null default now(),
  last_login timestamptz not null default now(),
  primary key (pin, device_id)
);

-- Failed-attempt tracking per device (wrong PINs match no row, so this cannot be keyed by PIN).
create table if not exists public.vin_attempts (
  device_id text primary key,
  failures integer not null default 0,
  locked_until timestamptz,
  updated_at timestamptz not null default now()
);

-- A PIN with no 'language' grants sees every language; with none for 'category', every category.
create table if not exists public.vin_pin_grants (
  pin text not null references public.vin_pins(pin) on delete cascade on update cascade,
  kind text not null check (kind in ('language', 'category')),
  value text not null,
  primary key (pin, kind, value)
);

create table if not exists public.vin_playlists (
  id uuid primary key default gen_random_uuid(),
  name text not null,
  url text not null,
  category text not null,
  language text not null default 'English',
  enabled boolean not null default true,
  created_at timestamptz not null default now(),
  unique (name)
);

-- CloudStream repositories the app installs for a PIN. language is the admin's tag for the whole repository.
create table if not exists public.vin_repos (
  id uuid primary key default gen_random_uuid(),
  name text not null,
  url text not null,
  language text not null default 'English',
  enabled boolean not null default true,
  created_at timestamptz not null default now(),
  unique (name)
);

create table if not exists public.vin_app_version (
  id integer primary key default 1 check (id = 1),
  version_code integer not null default 1,
  version_name text not null default '1.0.0',
  download_url text not null default '',
  notes text not null default '',
  updated_at timestamptz not null default now()
);
insert into public.vin_app_version (id) values (1) on conflict do nothing;

alter table public.vin_pins enable row level security;
alter table public.vin_devices enable row level security;
alter table public.vin_attempts enable row level security;
alter table public.vin_pin_grants enable row level security;
alter table public.vin_playlists enable row level security;
alter table public.vin_repos enable row level security;
alter table public.vin_app_version enable row level security;

do $$
declare t text;
begin
  foreach t in array array['vin_pins','vin_devices','vin_attempts','vin_pin_grants','vin_playlists','vin_repos','vin_app_version']
  loop
    execute format('drop policy if exists "Admins manage %1$s" on public.%1$s', t);
    execute format($p$create policy "Admins manage %1$s" on public.%1$s for all to authenticated
      using ((auth.jwt() -> 'app_metadata' ->> 'role') = 'admin')
      with check ((auth.jwt() -> 'app_metadata' ->> 'role') = 'admin')$p$, t);
    execute format('grant select, insert, update, delete on public.%1$s to authenticated', t);
    execute format('revoke all on public.%1$s from anon', t);
  end loop;
end $$;

-- Verifies a PIN for a device. Locks the device for 15 minutes after 5 wrong PINs.
create or replace function public.vin_verify_pin(p_pin text, p_device text, p_device_name text default '')
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  a public.vin_attempts%rowtype;
  c public.vin_pins%rowtype;
  used integer;
  dev_active boolean;
  new_failures integer;
begin
  if p_device is null or length(trim(p_device)) = 0 then
    return json_build_object('status', 'invalid');
  end if;

  select * into a from public.vin_attempts where device_id = p_device;
  if found and a.locked_until is not null and a.locked_until > now() then
    return json_build_object('status', 'locked',
      'retry_minutes', greatest(1, ceil(extract(epoch from (a.locked_until - now())) / 60)::int));
  end if;

  select * into c from public.vin_pins where pin = trim(p_pin);
  if not found then
    new_failures := case when a.locked_until is not null and a.locked_until <= now() then 1
                         else coalesce(a.failures, 0) + 1 end;
    insert into public.vin_attempts (device_id, failures, locked_until, updated_at)
    values (p_device, new_failures, case when new_failures >= 5 then now() + interval '15 minutes' end, now())
    on conflict (device_id) do update set
      failures = excluded.failures, locked_until = excluded.locked_until, updated_at = now();
    return json_build_object('status', 'invalid');
  end if;

  if not c.enabled then return json_build_object('status', 'disabled'); end if;
  if c.expires_at is not null and c.expires_at < now() then return json_build_object('status', 'expired'); end if;

  select active into dev_active from public.vin_devices where pin = c.pin and device_id = p_device;
  if found then
    if not dev_active then return json_build_object('status', 'device_disabled'); end if;
    update public.vin_devices set last_login = now(), device_name = coalesce(nullif(p_device_name, ''), device_name)
      where pin = c.pin and device_id = p_device;
  else
    select count(*) into used from public.vin_devices where pin = c.pin and active;
    if used >= c.max_devices then return json_build_object('status', 'device_limit'); end if;
    insert into public.vin_devices (pin, device_id, device_name) values (c.pin, p_device, coalesce(p_device_name, ''));
  end if;

  delete from public.vin_attempts where device_id = p_device;
  return json_build_object('status', 'ok');
end;
$$;

-- Returns only the playlists and repositories this PIN may use, plus the languages and categories available to it.
-- Re-checks the PIN and device on every call so revoking a PIN or device takes effect immediately.
create or replace function public.vin_get_catalog(p_pin text, p_device text)
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  c public.vin_pins%rowtype;
  langs text[];
  cats text[];
  pl json;
  rp json;
begin
  select * into c from public.vin_pins where pin = trim(p_pin);
  if not found or not c.enabled or (c.expires_at is not null and c.expires_at < now())
     or not exists (select 1 from public.vin_devices where pin = c.pin and device_id = p_device and active) then
    return json_build_object('status', 'denied');
  end if;

  select coalesce(array_agg(lower(value)), '{}') into langs from public.vin_pin_grants where pin = c.pin and kind = 'language';
  select coalesce(array_agg(lower(value)), '{}') into cats from public.vin_pin_grants where pin = c.pin and kind = 'category';

  select coalesce(json_agg(json_build_object('id', p.id, 'name', p.name, 'url', p.url, 'category', p.category, 'language', p.language)), '[]'::json)
    into pl from public.vin_playlists p
    where p.enabled
      and (cardinality(langs) = 0 or lower(p.language) = any(langs))
      and (cardinality(cats) = 0 or lower(p.category) = any(cats));

  select coalesce(json_agg(json_build_object('id', r.id, 'name', r.name, 'url', r.url, 'language', r.language)), '[]'::json)
    into rp from public.vin_repos r
    where r.enabled and (cardinality(langs) = 0 or lower(r.language) = any(langs));

  return json_build_object('status', 'ok', 'languages', to_json(langs), 'categories', to_json(cats),
                           'playlists', pl, 'repos', rp);
end;
$$;

create or replace function public.vin_get_app_version()
returns json
language sql
security definer
set search_path = public
as $$
  select row_to_json(v) from (select version_code, version_name, download_url, notes from public.vin_app_version where id = 1) v;
$$;

revoke all on function public.vin_verify_pin(text, text, text) from public;
revoke all on function public.vin_get_catalog(text, text) from public;
revoke all on function public.vin_get_app_version() from public;
grant execute on function public.vin_verify_pin(text, text, text) to anon, authenticated;
grant execute on function public.vin_get_catalog(text, text) to anon, authenticated;
grant execute on function public.vin_get_app_version() to anon, authenticated;

notify pgrst, 'reload schema';
