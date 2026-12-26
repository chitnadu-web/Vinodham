-- ============================================================================
-- 009_vinodham_schema_and_security.sql
--
-- Comprehensive Vinodham backend upgrade (incremental on top of 001..007):
--   1. One-way bcrypt PIN hashing (pgcrypto) with surrogate UUID `vin_pins.id`
--      and zero plaintext PIN storage.
--   2. Transaction-safe device activation (`FOR UPDATE` row lock) eliminating
--      concurrent `max_devices` race conditions.
--   3. Strict server-side per-PIN catalog enforcement in `vin_get_catalog`
--      (independent Live TV CloudStream, Live TV M3U, and Movies CloudStream).
--   4. Dedicated `vin_plugins` table + repo/playlist health monitoring columns.
--   5. Separate Android 32-bit (`armeabi-v7a`) and 64-bit (`arm64-v8a`) app
--      update configs (backward-compatible with existing APKs).
--   6. Central global configuration (`vin_global_config` + per-country languages).
--   7. Admin audit logging (`vin_audit_logs`) & structured error logs (`vin_error_logs`).
--   8. Admin-only SECURITY DEFINER RPCs for PIN create/reset/permissions.
--   9. Performance indexes and strict RLS across every table.
-- ============================================================================

create extension if not exists pgcrypto;

-- ----------------------------------------------------------------------------
-- Helper: server-side admin claim check (never trust frontend-only checks)
-- ----------------------------------------------------------------------------
create or replace function public.vin_is_admin()
returns boolean
language sql
stable
as $$
  select coalesce((auth.jwt() -> 'app_metadata' ->> 'role') = 'admin', false);
$$;

-- ----------------------------------------------------------------------------
-- 1. Migrate `vin_pins`, `vin_devices`, `vin_pin_grants` to surrogate UUID +
--    one-way bcrypt PIN hashing (idempotent, preserves all existing data).
-- ----------------------------------------------------------------------------
alter table public.vin_pins
  add column if not exists id uuid default gen_random_uuid(),
  add column if not exists pin_hash text,
  add column if not exists strict_permissions boolean not null default false,
  add column if not exists updated_at timestamptz not null default now();

update public.vin_pins set id = gen_random_uuid() where id is null;
alter table public.vin_pins alter column id set not null;

do $$
begin
  if not exists (
    select 1 from pg_constraint where conname = 'vin_pins_id_unique'
  ) then
    alter table public.vin_pins add constraint vin_pins_id_unique unique (id);
  end if;
end $$;

-- Backfill bcrypt hashes from legacy plaintext `pin` column if it still exists
do $$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public' and table_name = 'vin_pins' and column_name = 'pin'
  ) then
    execute $sql$
      update public.vin_pins
      set pin_hash = crypt(pin, gen_salt('bf', 10))
      where pin_hash is null and pin is not null
    $sql$;
  end if;
end $$;

alter table public.vin_pins alter column pin_hash set not null;

-- Add `pin_id` to `vin_devices` and backfill from legacy `pin`
alter table public.vin_devices
  add column if not exists pin_id uuid;

do $$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public' and table_name = 'vin_devices' and column_name = 'pin'
  ) then
    execute $sql$
      update public.vin_devices d
      set pin_id = p.id
      from public.vin_pins p
      where d.pin_id is null and d.pin = p.pin
    $sql$;
    delete from public.vin_devices where pin_id is null;
  end if;
end $$;

-- Add `pin_id` to `vin_pin_grants` and backfill from legacy `pin`
alter table public.vin_pin_grants
  add column if not exists pin_id uuid;

do $$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public' and table_name = 'vin_pin_grants' and column_name = 'pin'
  ) then
    execute $sql$
      update public.vin_pin_grants g
      set pin_id = p.id
      from public.vin_pins p
      where g.pin_id is null and g.pin = p.pin
    $sql$;
    delete from public.vin_pin_grants where pin_id is null;
  end if;
end $$;

-- Switch PKs/FKs to `pin_id` and drop plaintext `pin` columns
do $$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public' and table_name = 'vin_pins' and column_name = 'pin'
  ) then
    -- Drop old FKs
    alter table public.vin_devices drop constraint if exists vin_devices_pin_fkey;
    alter table public.vin_pin_grants drop constraint if exists vin_pin_grants_pin_fkey;

    -- Switch vin_devices PK to (pin_id, device_id)
    alter table public.vin_devices drop constraint if exists vin_devices_pkey;
    alter table public.vin_devices alter column pin_id set not null;
    alter table public.vin_devices add primary key (pin_id, device_id);
    alter table public.vin_devices drop column pin;

    -- Switch vin_pin_grants PK to (pin_id, kind, value)
    alter table public.vin_pin_grants drop constraint if exists vin_pin_grants_pkey;
    alter table public.vin_pin_grants alter column pin_id set not null;
    alter table public.vin_pin_grants add primary key (pin_id, kind, value);
    alter table public.vin_pin_grants drop column pin;

    -- Switch vin_pins PK to id and drop plaintext pin
    alter table public.vin_pins drop constraint if exists vin_pins_pkey;
    alter table public.vin_pins add primary key (id);
    alter table public.vin_pins drop column pin;

    -- Re-attach FKs on pin_id
    alter table public.vin_devices
      add constraint vin_devices_pin_id_fkey foreign key (pin_id) references public.vin_pins(id) on delete cascade;
    alter table public.vin_pin_grants
      add constraint vin_pin_grants_pin_id_fkey foreign key (pin_id) references public.vin_pins(id) on delete cascade;
  end if;
end $$;

-- Expand `vin_pin_grants.kind` for strict, independent Live TV vs Movies permissions
alter table public.vin_pin_grants
  drop constraint if exists vin_pin_grants_kind_check;

alter table public.vin_pin_grants
  add constraint vin_pin_grants_kind_check check (kind in (
    'country', 'language', 'category', 'provider',
    'playlist', 'live_repo', 'live_plugin',
    'movie_repo', 'movie_plugin', 'movie_language', 'movie_category'
  ));

-- ----------------------------------------------------------------------------
-- 2. Global Configuration & Per-Country Languages
-- ----------------------------------------------------------------------------
alter table public.vin_countries
  add column if not exists languages text[] not null default '{}',
  add column if not exists updated_at timestamptz not null default now();

update public.vin_countries
set languages = array['Telugu', 'Hindi', 'Tamil', 'Kannada', 'Malayalam', 'English']
where lower(name) = 'india' and cardinality(languages) = 0;

update public.vin_countries
set languages = array['English']
where lower(name) in ('australia', 'usa', 'uk', 'canada') and cardinality(languages) = 0;

update public.vin_countries
set languages = array['English', 'Arabic', 'Hindi']
where lower(name) = 'uae' and cardinality(languages) = 0;

create table if not exists public.vin_global_config (
  id integer primary key default 1 check (id = 1),
  live_categories text[] not null default array['Telugu','Hindi','English','Sports','Tamil','Malayalam','Kannada'],
  movie_categories text[] not null default array['Telugu Movies','Hindi Movies','Tamil Movies','Kannada Movies','Malayalam Movies','English Movies'],
  default_languages text[] not null default array['Telugu','Hindi','Tamil','Kannada','Malayalam','English'],
  features jsonb not null default '{"live_tv": true, "movies": true, "sports": true}'::jsonb,
  catalog_version bigint not null default 1,
  updated_at timestamptz not null default now()
);

insert into public.vin_global_config (id) values (1) on conflict do nothing;

-- ----------------------------------------------------------------------------
-- 3. Separate Live TV & Movies CloudStream Repositories + Plugins + Health
-- ----------------------------------------------------------------------------
alter table public.vin_repos
  add column if not exists repo_type text not null default 'live' check (repo_type in ('live', 'movies')),
  add column if not exists description text not null default '',
  add column if not exists last_tested_at timestamptz,
  add column if not exists last_ok_at timestamptz,
  add column if not exists last_status text not null default 'unknown',
  add column if not exists last_error text not null default '',
  add column if not exists consecutive_failures integer not null default 0,
  add column if not exists updated_at timestamptz not null default now();

-- Auto-classify existing movie-only repos based on saved plugin section tags
update public.vin_repos
set repo_type = 'movies'
where repo_type = 'live'
  and cardinality(plugins) > 0
  and not exists (
    select 1 from unnest(plugins) p
    where p like '%|%' and (split_part(p, '|', 2) like '%live%' or split_part(p, '|', 2) like '%sports%')
  )
  and exists (
    select 1 from unnest(plugins) p
    where p like '%|%' and split_part(p, '|', 2) like '%movies%'
  );

create table if not exists public.vin_plugins (
  id uuid primary key default gen_random_uuid(),
  repo_id uuid not null references public.vin_repos(id) on delete cascade,
  plugin_type text not null default 'live' check (plugin_type in ('live', 'movies')),
  internal_name text not null,
  display_name text not null default '',
  country text not null default '',
  language text not null default 'English',
  category text not null default '',
  enabled boolean not null default true,
  assignable boolean not null default true,
  last_refresh_status text not null default 'ok',
  last_refreshed_at timestamptz not null default now(),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (repo_id, internal_name)
);

-- ----------------------------------------------------------------------------
-- 4. Live TV M3U Playlists Health & Metadata
-- ----------------------------------------------------------------------------
alter table public.vin_playlists
  add column if not exists description text not null default '',
  add column if not exists last_tested_at timestamptz,
  add column if not exists last_ok_at timestamptz,
  add column if not exists last_refreshed_at timestamptz,
  add column if not exists last_status text not null default 'unknown',
  add column if not exists last_error text not null default '',
  add column if not exists channel_count integer not null default 0,
  add column if not exists consecutive_failures integer not null default 0,
  add column if not exists updated_at timestamptz not null default now();

-- ----------------------------------------------------------------------------
-- 5. Separate Android 32-bit & 64-bit App Updates (backward-compatible)
-- ----------------------------------------------------------------------------
create table if not exists public.vin_app_updates (
  abi text primary key check (abi in ('arm64-v8a', 'armeabi-v7a')),
  version_code integer not null default 1 check (version_code > 0),
  version_name text not null default '1.0.0',
  download_url text not null default '',
  notes text not null default '',
  min_supported_version integer not null default 1 check (min_supported_version > 0),
  mandatory boolean not null default false,
  enabled boolean not null default true,
  updated_at timestamptz not null default now()
);

-- Seed both architectures from existing vin_app_version row
insert into public.vin_app_updates (abi, version_code, version_name, download_url, notes, updated_at)
select
  'arm64-v8a',
  v.version_code,
  v.version_name,
  replace(v.download_url, 'Vinodham-32bit.apk', 'Vinodham-64bit.apk'),
  v.notes,
  v.updated_at
from public.vin_app_version v
where v.id = 1
on conflict (abi) do nothing;

insert into public.vin_app_updates (abi, version_code, version_name, download_url, notes, updated_at)
select
  'armeabi-v7a',
  v.version_code,
  v.version_name,
  replace(v.download_url, 'Vinodham-64bit.apk', 'Vinodham-32bit.apk'),
  v.notes,
  v.updated_at
from public.vin_app_version v
where v.id = 1
on conflict (abi) do nothing;

-- ----------------------------------------------------------------------------
-- 6. Admin Audit Logs & Structured Error Logs (never store raw PINs/secrets)
-- ----------------------------------------------------------------------------
create table if not exists public.vin_audit_logs (
  id uuid primary key default gen_random_uuid(),
  admin_id uuid,
  admin_email text not null default '',
  action text not null,
  resource_type text not null,
  resource_id text not null default '',
  before_meta jsonb,
  after_meta jsonb,
  created_at timestamptz not null default now()
);

create table if not exists public.vin_error_logs (
  id uuid primary key default gen_random_uuid(),
  category text not null check (category in (
    'pin_auth', 'device_activation', 'repo', 'playlist', 'catalog', 'app_update', 'database'
  )),
  severity text not null default 'warn' check (severity in ('info', 'warn', 'error')),
  message text not null,
  context jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now()
);

-- ----------------------------------------------------------------------------
-- 7. Performance Indexes
-- ----------------------------------------------------------------------------
create index if not exists idx_vin_devices_pin_active on public.vin_devices (pin_id, active);
create index if not exists idx_vin_pin_grants_pin_kind on public.vin_pin_grants (pin_id, kind);
create index if not exists idx_vin_playlists_enabled_country on public.vin_playlists (enabled, country);
create index if not exists idx_vin_repos_enabled_type on public.vin_repos (enabled, repo_type);
create index if not exists idx_vin_plugins_repo_type on public.vin_plugins (repo_id, plugin_type, enabled);
create index if not exists idx_vin_audit_logs_created on public.vin_audit_logs (created_at desc);
create index if not exists idx_vin_error_logs_created on public.vin_error_logs (created_at desc);

-- ----------------------------------------------------------------------------
-- 8. Row Level Security on all new tables
-- ----------------------------------------------------------------------------
do $$
declare t text;
begin
  foreach t in array array['vin_global_config','vin_plugins','vin_app_updates','vin_audit_logs','vin_error_logs']
  loop
    execute format('alter table public.%1$s enable row level security', t);
    execute format('drop policy if exists "Admins manage %1$s" on public.%1$s', t);
    execute format($p$create policy "Admins manage %1$s" on public.%1$s for all to authenticated
      using (public.vin_is_admin())
      with check (public.vin_is_admin())$p$, t);
    execute format('grant select, insert, update, delete on public.%1$s to authenticated', t);
    execute format('revoke all on public.%1$s from anon', t);
  end loop;
end $$;

-- ----------------------------------------------------------------------------
-- 9. Bump catalog_version helper whenever admin mutates content/permissions
-- ----------------------------------------------------------------------------
create or replace function public.vin_bump_catalog_version()
returns void
language plpgsql
security definer
set search_path = public
as $$
begin
  if not public.vin_is_admin() then
    raise exception 'Admin access required';
  end if;
  update public.vin_global_config
  set catalog_version = catalog_version + 1, updated_at = now()
  where id = 1;
end;
$$;

-- ----------------------------------------------------------------------------
-- 10. Admin RPCs: Create PIN, Reset PIN, Log Audit (never log raw PINs)
-- ----------------------------------------------------------------------------
create or replace function public.vin_admin_log_audit(
  p_action text,
  p_resource_type text,
  p_resource_id text default '',
  p_before jsonb default null,
  p_after jsonb default null
)
returns void
language plpgsql
security definer
set search_path = public
as $$
begin
  if not public.vin_is_admin() then
    raise exception 'Admin access required';
  end if;
  insert into public.vin_audit_logs (admin_id, admin_email, action, resource_type, resource_id, before_meta, after_meta)
  values (
    auth.uid(),
    coalesce(auth.jwt() ->> 'email', ''),
    left(trim(coalesce(p_action, '')), 80),
    left(trim(coalesce(p_resource_type, '')), 60),
    left(trim(coalesce(p_resource_id, '')), 120),
    p_before,
    p_after
  );
end;
$$;

create or replace function public.vin_admin_create_pin(
  p_user_name text default '',
  p_note text default '',
  p_max_devices integer default 1,
  p_expires_at timestamptz default null,
  p_enabled boolean default true,
  p_custom_pin text default null
)
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  raw_pin text;
  candidate text;
  new_id uuid;
  tries integer := 0;
  bytes bytea;
  num bigint;
begin
  if not public.vin_is_admin() then
    raise exception 'Admin access required';
  end if;
  if p_max_devices is null or p_max_devices < 1 or p_max_devices > 50 then
    raise exception 'max_devices must be between 1 and 50';
  end if;

  if p_custom_pin is not null and length(trim(p_custom_pin)) > 0 then
    raw_pin := trim(p_custom_pin);
    if raw_pin !~ '^[0-9]{6}$' then
      raise exception 'PIN must be exactly 6 digits';
    end if;
    if exists (select 1 from public.vin_pins where pin_hash = crypt(raw_pin, pin_hash)) then
      raise exception 'That PIN is already in use';
    end if;
  else
    loop
      tries := tries + 1;
      if tries > 20 then raise exception 'Could not generate unique PIN'; end if;
      bytes := gen_random_bytes(4);
      num := ((get_byte(bytes, 0)::bigint << 24) | (get_byte(bytes, 1)::bigint << 16)
            | (get_byte(bytes, 2)::bigint << 8) | get_byte(bytes, 3)::bigint);
      candidate := lpad((abs(num) % 1000000)::text, 6, '0');
      if not exists (select 1 from public.vin_pins where pin_hash = crypt(candidate, pin_hash)) then
        raw_pin := candidate;
        exit;
      end if;
    end loop;
  end if;

  insert into public.vin_pins (user_name, note, enabled, expires_at, max_devices, pin_hash, strict_permissions)
  values (
    left(trim(coalesce(p_user_name, '')), 120),
    left(trim(coalesce(p_note, '')), 300),
    coalesce(p_enabled, true),
    p_expires_at,
    p_max_devices,
    crypt(raw_pin, gen_salt('bf', 10)),
    true
  )
  returning id into new_id;

  perform public.vin_admin_log_audit(
    'pin_create', 'vin_pins', new_id::text, null,
    jsonb_build_object('user_name', left(trim(coalesce(p_user_name, '')), 120), 'max_devices', p_max_devices, 'enabled', p_enabled)
  );
  perform public.vin_bump_catalog_version();

  -- Raw PIN is returned ONCE to the admin UI and never stored in plaintext.
  return json_build_object('id', new_id, 'pin', raw_pin);
end;
$$;

create or replace function public.vin_admin_reset_pin(
  p_pin_id uuid,
  p_custom_pin text default null,
  p_revoke_devices boolean default false
)
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  raw_pin text;
  candidate text;
  tries integer := 0;
  bytes bytea;
  num bigint;
begin
  if not public.vin_is_admin() then
    raise exception 'Admin access required';
  end if;
  if not exists (select 1 from public.vin_pins where id = p_pin_id) then
    raise exception 'PIN record not found';
  end if;

  if p_custom_pin is not null and length(trim(p_custom_pin)) > 0 then
    raw_pin := trim(p_custom_pin);
    if raw_pin !~ '^[0-9]{6}$' then
      raise exception 'PIN must be exactly 6 digits';
    end if;
    if exists (select 1 from public.vin_pins where id <> p_pin_id and pin_hash = crypt(raw_pin, pin_hash)) then
      raise exception 'That PIN is already in use';
    end if;
  else
    loop
      tries := tries + 1;
      if tries > 20 then raise exception 'Could not generate unique PIN'; end if;
      bytes := gen_random_bytes(4);
      num := ((get_byte(bytes, 0)::bigint << 24) | (get_byte(bytes, 1)::bigint << 16)
            | (get_byte(bytes, 2)::bigint << 8) | get_byte(bytes, 3)::bigint);
      candidate := lpad((abs(num) % 1000000)::text, 6, '0');
      if not exists (select 1 from public.vin_pins where pin_hash = crypt(candidate, pin_hash)) then
        raw_pin := candidate;
        exit;
      end if;
    end loop;
  end if;

  update public.vin_pins
  set pin_hash = crypt(raw_pin, gen_salt('bf', 10)), updated_at = now()
  where id = p_pin_id;

  if p_revoke_devices then
    update public.vin_devices set active = false where pin_id = p_pin_id;
  end if;

  perform public.vin_admin_log_audit(
    'pin_reset', 'vin_pins', p_pin_id::text, null,
    jsonb_build_object('revoked_devices', p_revoke_devices)
  );
  perform public.vin_bump_catalog_version();

  return json_build_object('id', p_pin_id, 'pin', raw_pin);
end;
$$;

-- ----------------------------------------------------------------------------
-- 11. Hardened `vin_verify_pin` (bcrypt + FOR UPDATE lock + error logging)
-- ----------------------------------------------------------------------------
create or replace function public.vin_verify_pin(p_pin text, p_device text, p_device_name text default '')
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  a public.vin_attempts%rowtype;
  ip_a public.vin_attempts%rowtype;
  c public.vin_pins%rowtype;
  used integer;
  dev_active boolean;
  new_failures integer;
  ip_failures integer;
  dev text;
  pin_clean text;
  dev_name text;
  hdrs json;
  raw_ip text;
  ip_key text;
begin
  dev := trim(coalesce(p_device, ''));
  if length(dev) = 0 or length(dev) > 128 then
    return json_build_object('status', 'invalid');
  end if;

  begin
    hdrs := nullif(current_setting('request.headers', true), '')::json;
    raw_ip := coalesce(
      nullif(trim(hdrs ->> 'cf-connecting-ip'), ''),
      nullif(trim(hdrs ->> 'x-real-ip'), ''),
      nullif(trim(split_part(coalesce(hdrs ->> 'x-forwarded-for', ''), ',', 1)), '')
    );
  exception when others then
    raw_ip := null;
  end;
  if raw_ip is not null and length(raw_ip) > 0 then
    ip_key := 'ip:' || left(raw_ip, 64);
  end if;

  select * into a from public.vin_attempts where device_id = dev;
  if found and a.locked_until is not null and a.locked_until > now() then
    return json_build_object('status', 'locked',
      'retry_minutes', greatest(1, ceil(extract(epoch from (a.locked_until - now())) / 60)::int));
  end if;

  if ip_key is not null then
    select * into ip_a from public.vin_attempts where device_id = ip_key;
    if found and ip_a.locked_until is not null and ip_a.locked_until > now() then
      return json_build_object('status', 'locked',
        'retry_minutes', greatest(1, ceil(extract(epoch from (ip_a.locked_until - now())) / 60)::int));
    end if;
  end if;

  pin_clean := trim(coalesce(p_pin, ''));
  if pin_clean ~ '^[0-9]{6}$' then
    -- Row-level lock (`FOR UPDATE`) prevents concurrent device-limit race conditions.
    select * into c
    from public.vin_pins
    where pin_hash = crypt(pin_clean, pin_hash)
    limit 1
    for update;
  end if;

  if not found or pin_clean !~ '^[0-9]{6}$' then
    new_failures := case when a.locked_until is not null and a.locked_until <= now() then 1
                         else coalesce(a.failures, 0) + 1 end;
    insert into public.vin_attempts (device_id, failures, locked_until, updated_at)
    values (dev, new_failures, case when new_failures >= 5 then now() + interval '15 minutes' end, now())
    on conflict (device_id) do update set
      failures = excluded.failures, locked_until = excluded.locked_until, updated_at = now();

    if ip_key is not null then
      ip_failures := case when ip_a.locked_until is not null and ip_a.locked_until <= now() then 1
                          else coalesce(ip_a.failures, 0) + 1 end;
      insert into public.vin_attempts (device_id, failures, locked_until, updated_at)
      values (ip_key, ip_failures, case when ip_failures >= 12 then now() + interval '15 minutes' end, now())
      on conflict (device_id) do update set
        failures = excluded.failures, locked_until = excluded.locked_until, updated_at = now();
    end if;

    insert into public.vin_error_logs (category, severity, message, context)
    values ('pin_auth', 'warn', 'Invalid PIN attempt', jsonb_build_object('device_hash', left(encode(digest(dev, 'sha256'), 'hex'), 12), 'failures', new_failures));

    return json_build_object('status', 'invalid');
  end if;

  if not c.enabled then
    insert into public.vin_error_logs (category, severity, message, context)
    values ('pin_auth', 'info', 'Disabled PIN login rejected', jsonb_build_object('pin_id', c.id));
    return json_build_object('status', 'disabled');
  end if;

  if c.expires_at is not null and c.expires_at < now() then
    insert into public.vin_error_logs (category, severity, message, context)
    values ('pin_auth', 'info', 'Expired PIN login rejected', jsonb_build_object('pin_id', c.id));
    return json_build_object('status', 'expired');
  end if;

  dev_name := left(trim(coalesce(p_device_name, '')), 120);

  select active into dev_active from public.vin_devices where pin_id = c.id and device_id = dev;
  if found then
    if not dev_active then
      insert into public.vin_error_logs (category, severity, message, context)
      values ('device_activation', 'warn', 'Deactivated device blocked', jsonb_build_object('pin_id', c.id));
      return json_build_object('status', 'device_disabled');
    end if;
    update public.vin_devices set last_login = now(), device_name = coalesce(nullif(dev_name, ''), device_name)
      where pin_id = c.id and device_id = dev;
  else
    select count(*) into used from public.vin_devices where pin_id = c.id and active;
    if used >= c.max_devices then
      insert into public.vin_error_logs (category, severity, message, context)
      values ('device_activation', 'warn', 'Device limit reached', jsonb_build_object('pin_id', c.id, 'used', used, 'max', c.max_devices));
      return json_build_object('status', 'device_limit');
    end if;
    insert into public.vin_devices (pin_id, device_id, device_name) values (c.id, dev, dev_name);
  end if;

  delete from public.vin_attempts where device_id = dev;
  if ip_key is not null then
    delete from public.vin_attempts where device_id = ip_key;
  end if;
  return json_build_object('status', 'ok');
end;
$$;

-- ----------------------------------------------------------------------------
-- 12. Hardened `vin_report_providers` (bcrypt lookup)
-- ----------------------------------------------------------------------------
create or replace function public.vin_report_providers(p_pin text, p_device text, p_providers jsonb)
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  c public.vin_pins%rowtype;
  rec record;
  iname text;
  dname text;
  dev text;
  pin_clean text;
begin
  dev := trim(coalesce(p_device, ''));
  pin_clean := trim(coalesce(p_pin, ''));
  if length(dev) = 0 or length(dev) > 128 or pin_clean !~ '^[0-9]{6}$' then
    return json_build_object('status', 'denied');
  end if;

  select * into c from public.vin_pins where pin_hash = crypt(pin_clean, pin_hash) limit 1;
  if not found or not c.enabled or (c.expires_at is not null and c.expires_at < now())
     or not exists (select 1 from public.vin_devices where pin_id = c.id and device_id = dev and active) then
    return json_build_object('status', 'denied');
  end if;

  if jsonb_typeof(p_providers) = 'array' then
    for rec in
      select value as item from jsonb_array_elements(p_providers) with ordinality as t(value, ord)
      where ord <= 100
    loop
      iname := left(trim(coalesce(rec.item ->> 'internal_name', '')), 120);
      dname := left(trim(coalesce(rec.item ->> 'display_name', iname)), 120);
      if length(iname) > 0 then
        insert into public.vin_reported_providers (internal_name, display_name, reported_at)
        values (iname, dname, now())
        on conflict (internal_name) do update set
          display_name = case when length(excluded.display_name) > 0 then excluded.display_name else vin_reported_providers.display_name end,
          reported_at = now();
      end if;
    end loop;
  end if;

  return json_build_object('status', 'ok');
end;
$$;

-- ----------------------------------------------------------------------------
-- 13. Strictly Enforced `vin_get_catalog` (server-side per-PIN filtering)
-- ----------------------------------------------------------------------------
create or replace function public.vin_get_catalog(p_pin text, p_device text)
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  c public.vin_pins%rowtype;
  cfg public.vin_global_config%rowtype;
  pin_clean text;
  dev text;
  langs text[];
  cats text[];
  provs text[];
  pin_countries text[];
  pin_playlists text[];
  live_repos text[];
  live_plugins text[];
  movie_repos text[];
  movie_plugins text[];
  movie_langs text[];
  movie_cats text[];
  ctry json;
  pl json;
  rp json;
  effective_provs text[];
begin
  dev := trim(coalesce(p_device, ''));
  pin_clean := trim(coalesce(p_pin, ''));
  if length(dev) = 0 or length(dev) > 128 or pin_clean !~ '^[0-9]{6}$' then
    return json_build_object('status', 'denied');
  end if;

  select * into c from public.vin_pins where pin_hash = crypt(pin_clean, pin_hash) limit 1;
  if not found or not c.enabled or (c.expires_at is not null and c.expires_at < now())
     or not exists (select 1 from public.vin_devices where pin_id = c.id and device_id = dev and active) then
    return json_build_object('status', 'denied');
  end if;

  select * into cfg from public.vin_global_config where id = 1;

  select coalesce(array_agg(lower(value) order by sort_order, value), '{}') into langs from public.vin_pin_grants where pin_id = c.id and kind = 'language';
  select coalesce(array_agg(value order by sort_order, value), '{}') into cats from public.vin_pin_grants where pin_id = c.id and kind = 'category';
  select coalesce(array_agg(value order by sort_order, value), '{}') into provs from public.vin_pin_grants where pin_id = c.id and kind = 'provider';
  select coalesce(array_agg(value order by sort_order, value), '{}') into pin_countries from public.vin_pin_grants where pin_id = c.id and kind = 'country';
  select coalesce(array_agg(value order by sort_order, value), '{}') into pin_playlists from public.vin_pin_grants where pin_id = c.id and kind = 'playlist';
  select coalesce(array_agg(value order by sort_order, value), '{}') into live_repos from public.vin_pin_grants where pin_id = c.id and kind = 'live_repo';
  select coalesce(array_agg(value order by sort_order, value), '{}') into live_plugins from public.vin_pin_grants where pin_id = c.id and kind = 'live_plugin';
  select coalesce(array_agg(value order by sort_order, value), '{}') into movie_repos from public.vin_pin_grants where pin_id = c.id and kind = 'movie_repo';
  select coalesce(array_agg(value order by sort_order, value), '{}') into movie_plugins from public.vin_pin_grants where pin_id = c.id and kind = 'movie_plugin';
  select coalesce(array_agg(lower(value) order by sort_order, value), '{}') into movie_langs from public.vin_pin_grants where pin_id = c.id and kind = 'movie_language';
  select coalesce(array_agg(value order by sort_order, value), '{}') into movie_cats from public.vin_pin_grants where pin_id = c.id and kind = 'movie_category';

  -- Countries: strict mode requires explicit country grants; legacy mode allows all enabled when empty.
  select coalesce(json_agg(
    json_build_object(
      'id', co.id,
      'name', co.name,
      'keywords', co.keywords,
      'has_languages', co.has_languages,
      'languages', co.languages
    ) order by coalesce(g.sort_order, co.sort_order), co.name
  ), '[]'::json)
    into ctry
    from public.vin_countries co
    left join public.vin_pin_grants g
      on g.pin_id = c.id and g.kind = 'country' and lower(g.value) = lower(co.name)
    where co.enabled
      and (
        (c.strict_permissions and g.value is not null)
        or (not c.strict_permissions and (cardinality(pin_countries) = 0 or g.value is not null))
      );

  -- Playlists: strict mode returns ONLY explicitly granted enabled playlists.
  select coalesce(json_agg(json_build_object(
    'id', p.id, 'name', p.name, 'url', p.url, 'category', p.category, 'language', p.language, 'country', p.country
  ) order by p.name), '[]'::json)
    into pl
    from public.vin_playlists p
    where p.enabled
      and (
        (c.strict_permissions and p.id::text = any(pin_playlists))
        or (
          not c.strict_permissions
          and (cardinality(pin_playlists) = 0 or p.id::text = any(pin_playlists))
          and (cardinality(pin_countries) = 0
               or length(trim(p.country)) = 0
               or lower(trim(p.country)) = any(select lower(u) from unnest(pin_countries) u))
          and (
            (length(trim(p.country)) > 0 and lower(trim(p.country)) <> 'india')
            or (
              (cardinality(langs) = 0 or lower(p.language) = any(langs))
              and (cardinality(cats) = 0
                   or lower(p.category) = any(select lower(u) from unnest(cats) u)
                   or lower(p.language) = any(select lower(u) from unnest(cats) u))
            )
          )
        )
      );

  -- Repos: strict mode enforces independent Live TV vs Movies repo & plugin grants server-side!
  select coalesce(json_agg(json_build_object(
    'id', r.id,
    'name', r.name,
    'url', r.url,
    'language', r.language,
    'country', r.country,
    'repo_type', r.repo_type,
    'plugins', (
      case
        when not c.strict_permissions then r.plugins
        when r.repo_type = 'live' then (
          select coalesce(array_agg(
            case
              when split_part(p_entry, '|', 2) = '' then split_part(p_entry, '|', 1) || '|live'
              else split_part(p_entry, '|', 1) || '|' ||
                   coalesce(nullif(array_to_string(
                     array(select s from unnest(string_to_array(split_part(p_entry, '|', 2), ',')) s where s in ('live', 'sports')),
                     ','
                   ), ''), 'live')
            end
          ), '{}')
          from unnest(r.plugins) p_entry
          where cardinality(live_plugins) = 0
             or lower(split_part(p_entry, '|', 1)) = any(select lower(u) from unnest(live_plugins) u)
        )
        else (
          select coalesce(array_agg(split_part(p_entry, '|', 1) || '|movies'), '{}')
          from unnest(r.plugins) p_entry
          where cardinality(movie_plugins) = 0
             or lower(split_part(p_entry, '|', 1)) = any(select lower(u) from unnest(movie_plugins) u)
        )
      end
    )
  ) order by r.name), '[]'::json)
    into rp
    from public.vin_repos r
    where r.enabled
      and (
        not c.strict_permissions
        or (r.repo_type = 'live' and r.id::text = any(live_repos))
        or (r.repo_type = 'movies' and r.id::text = any(movie_repos))
      );

  effective_provs := case
    when c.strict_permissions then array(select distinct u from unnest(live_plugins || movie_plugins) u)
    else provs
  end;

  return json_build_object(
    'status', 'ok',
    'catalog_version', coalesce(cfg.catalog_version, 1),
    'user_name', coalesce(trim(c.user_name), ''),
    'languages', to_json(langs),
    'categories', to_json(cats),
    'movie_languages', to_json(movie_langs),
    'movie_categories', to_json(movie_cats),
    'providers', to_json(effective_provs),
    'countries', ctry,
    'playlists', pl,
    'repos', rp,
    'features', coalesce(cfg.features, '{"live_tv": true, "movies": true, "sports": true}'::jsonb)
  );
end;
$$;

-- ----------------------------------------------------------------------------
-- 14. Architecture-aware `vin_get_app_version` (backward-compatible)
-- ----------------------------------------------------------------------------
drop function if exists public.vin_get_app_version();

create or replace function public.vin_get_app_version(p_abi text default null)
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  chosen public.vin_app_updates%rowtype;
  u64 public.vin_app_updates%rowtype;
  u32 public.vin_app_updates%rowtype;
  req_abi text;
begin
  select * into u64 from public.vin_app_updates where abi = 'arm64-v8a';
  select * into u32 from public.vin_app_updates where abi = 'armeabi-v7a';

  req_abi := case
    when lower(coalesce(p_abi, '')) in ('armeabi-v7a', '32', '32bit') then 'armeabi-v7a'
    else 'arm64-v8a'
  end;

  if req_abi = 'armeabi-v7a' and u32.abi is not null then
    chosen := u32;
  else
    chosen := u64;
  end if;

  return json_build_object(
    'abi', chosen.abi,
    'version_code', coalesce(chosen.version_code, 1),
    'version_name', coalesce(chosen.version_name, '1.0.0'),
    'download_url', coalesce(chosen.download_url, ''),
    'notes', coalesce(chosen.notes, ''),
    'min_supported_version', coalesce(chosen.min_supported_version, 1),
    'mandatory', coalesce(chosen.mandatory, false),
    'enabled', coalesce(chosen.enabled, true),
    'updated_at', chosen.updated_at,
    'architectures', json_build_object(
      'arm64-v8a', row_to_json(u64),
      'armeabi-v7a', row_to_json(u32)
    )
  );
end;
$$;

-- ----------------------------------------------------------------------------
-- 15. Function Privileges
-- ----------------------------------------------------------------------------
revoke all on function public.vin_is_admin() from public;
revoke all on function public.vin_bump_catalog_version() from public;
revoke all on function public.vin_admin_log_audit(text, text, text, jsonb, jsonb) from public;
revoke all on function public.vin_admin_create_pin(text, text, integer, timestamptz, boolean, text) from public;
revoke all on function public.vin_admin_reset_pin(uuid, text, boolean) from public;
revoke all on function public.vin_verify_pin(text, text, text) from public;
revoke all on function public.vin_get_catalog(text, text) from public;
revoke all on function public.vin_report_providers(text, text, jsonb) from public;
revoke all on function public.vin_get_app_version(text) from public;

grant execute on function public.vin_is_admin() to authenticated;
grant execute on function public.vin_bump_catalog_version() to authenticated;
grant execute on function public.vin_admin_log_audit(text, text, text, jsonb, jsonb) to authenticated;
grant execute on function public.vin_admin_create_pin(text, text, integer, timestamptz, boolean, text) to authenticated;
grant execute on function public.vin_admin_reset_pin(uuid, text, boolean) to authenticated;

grant execute on function public.vin_verify_pin(text, text, text) to anon, authenticated;
grant execute on function public.vin_get_catalog(text, text) to anon, authenticated;
grant execute on function public.vin_report_providers(text, text, jsonb) to anon, authenticated;
grant execute on function public.vin_get_app_version(text) to anon, authenticated;

notify pgrst, 'reload schema';
