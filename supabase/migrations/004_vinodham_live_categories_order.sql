-- Ordered Live TV categories per PIN + backend provider reporting & per-PIN provider toggles.
-- Run once in the Supabase SQL editor, after 003.

alter table public.vin_pin_grants
  add column if not exists sort_order integer not null default 0;

alter table public.vin_pin_grants
  drop constraint if exists vin_pin_grants_kind_check;

alter table public.vin_pin_grants
  add constraint vin_pin_grants_kind_check check (kind in ('language', 'category', 'provider'));

create table if not exists public.vin_reported_providers (
  internal_name text primary key,
  display_name text not null default '',
  reported_at timestamptz not null default now()
);

alter table public.vin_reported_providers enable row level security;

drop policy if exists "Admins manage vin_reported_providers" on public.vin_reported_providers;
create policy "Admins manage vin_reported_providers" on public.vin_reported_providers for all to authenticated
  using ((auth.jwt() -> 'app_metadata' ->> 'role') = 'admin')
  with check ((auth.jwt() -> 'app_metadata' ->> 'role') = 'admin');
grant select, insert, update, delete on public.vin_reported_providers to authenticated;
revoke all on public.vin_reported_providers from anon;

create or replace function public.vin_report_providers(p_pin text, p_device text, p_providers jsonb)
returns json
language plpgsql
security definer
set search_path = public
as $$
declare
  c public.vin_pins%rowtype;
  item jsonb;
  iname text;
  dname text;
begin
  select * into c from public.vin_pins where pin = trim(p_pin);
  if not found or not c.enabled or (c.expires_at is not null and c.expires_at < now())
     or not exists (select 1 from public.vin_devices where pin = c.pin and device_id = p_device and active) then
    return json_build_object('status', 'denied');
  end if;

  if jsonb_typeof(p_providers) = 'array' then
    for item in select * from jsonb_array_elements(p_providers)
    loop
      iname := trim(coalesce(item ->> 'internal_name', ''));
      dname := trim(coalesce(item ->> 'display_name', iname));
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
  provs text[];
  pl json;
  rp json;
begin
  select * into c from public.vin_pins where pin = trim(p_pin);
  if not found or not c.enabled or (c.expires_at is not null and c.expires_at < now())
     or not exists (select 1 from public.vin_devices where pin = c.pin and device_id = p_device and active) then
    return json_build_object('status', 'denied');
  end if;

  select coalesce(array_agg(lower(value) order by sort_order, value), '{}')
    into langs from public.vin_pin_grants where pin = c.pin and kind = 'language';
  select coalesce(array_agg(value order by sort_order, value), '{}')
    into cats from public.vin_pin_grants where pin = c.pin and kind = 'category';
  select coalesce(array_agg(value order by sort_order, value), '{}')
    into provs from public.vin_pin_grants where pin = c.pin and kind = 'provider';

  select coalesce(json_agg(json_build_object('id', p.id, 'name', p.name, 'url', p.url, 'category', p.category, 'language', p.language)), '[]'::json)
    into pl from public.vin_playlists p
    where p.enabled
      and (cardinality(langs) = 0 or lower(p.language) = any(langs))
      and (cardinality(cats) = 0
           or lower(p.category) = any(select lower(u) from unnest(cats) u)
           or lower(p.language) = any(select lower(u) from unnest(cats) u));

  select coalesce(json_agg(json_build_object('id', r.id, 'name', r.name, 'url', r.url, 'language', r.language, 'plugins', r.plugins)), '[]'::json)
    into rp from public.vin_repos r
    where r.enabled;

  return json_build_object(
    'status', 'ok',
    'languages', to_json(langs),
    'categories', to_json(cats),
    'providers', to_json(provs),
    'playlists', pl,
    'repos', rp
  );
end;
$$;

revoke all on function public.vin_report_providers(text, text, jsonb) from public;
revoke all on function public.vin_get_catalog(text, text) from public;
grant execute on function public.vin_report_providers(text, text, jsonb) to anon, authenticated;
grant execute on function public.vin_get_catalog(text, text) to anon, authenticated;

notify pgrst, 'reload schema';
