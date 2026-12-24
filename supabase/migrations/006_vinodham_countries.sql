-- Country-wise Live TV categorization (with language sub-filtering for India only, configurable per country).
-- Run once in the Supabase SQL editor, after 005.

create table if not exists public.vin_countries (
  id uuid primary key default gen_random_uuid(),
  name text not null unique,
  keywords text not null default '',
  has_languages boolean not null default false,
  sort_order integer not null default 0,
  enabled boolean not null default true,
  created_at timestamptz not null default now()
);

alter table public.vin_countries enable row level security;

drop policy if exists "Admins manage vin_countries" on public.vin_countries;
create policy "Admins manage vin_countries" on public.vin_countries for all to authenticated
  using ((auth.jwt() -> 'app_metadata' ->> 'role') = 'admin')
  with check ((auth.jwt() -> 'app_metadata' ->> 'role') = 'admin');
grant select, insert, update, delete on public.vin_countries to authenticated;
revoke all on public.vin_countries from anon;

insert into public.vin_countries (name, keywords, has_languages, sort_order, enabled) values
  ('India', 'IN, IND, India, Indian, Telugu, Hindi, Tamil, Malayalam, Kannada, Marathi, Bengali, Punjabi, Gujarati, Desi', true, 0, true),
  ('Australia', 'AU, AUS, Australia, Australian, Aussie', false, 1, true),
  ('USA', 'US, USA, United States, America, American', false, 2, true),
  ('UK', 'UK, GB, GBR, United Kingdom, Britain, British', false, 3, true),
  ('Canada', 'CA, CAN, Canada, Canadian', false, 4, true),
  ('UAE', 'AE, UAE, Dubai, Emirates, Gulf', false, 5, true)
on conflict (name) do nothing;

alter table public.vin_playlists
  add column if not exists country text not null default '';

alter table public.vin_repos
  add column if not exists country text not null default '';

alter table public.vin_pin_grants
  drop constraint if exists vin_pin_grants_kind_check;

alter table public.vin_pin_grants
  add constraint vin_pin_grants_kind_check check (kind in ('language', 'category', 'provider', 'country'));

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
  pin_countries text[];
  ctry json;
  pl json;
  rp json;
begin
  select * into c from public.vin_pins where pin = trim(coalesce(p_pin, ''));
  if not found or not c.enabled or (c.expires_at is not null and c.expires_at < now())
     or not exists (select 1 from public.vin_devices where pin = c.pin and device_id = trim(coalesce(p_device, '')) and active) then
    return json_build_object('status', 'denied');
  end if;

  select coalesce(array_agg(lower(value) order by sort_order, value), '{}')
    into langs from public.vin_pin_grants where pin = c.pin and kind = 'language';
  select coalesce(array_agg(value order by sort_order, value), '{}')
    into cats from public.vin_pin_grants where pin = c.pin and kind = 'category';
  select coalesce(array_agg(value order by sort_order, value), '{}')
    into provs from public.vin_pin_grants where pin = c.pin and kind = 'provider';
  select coalesce(array_agg(value order by sort_order, value), '{}')
    into pin_countries from public.vin_pin_grants where pin = c.pin and kind = 'country';

  select coalesce(json_agg(
    json_build_object(
      'id', co.id,
      'name', co.name,
      'keywords', co.keywords,
      'has_languages', co.has_languages
    ) order by coalesce(g.sort_order, co.sort_order), co.name
  ), '[]'::json)
    into ctry
    from public.vin_countries co
    left join public.vin_pin_grants g
      on g.pin = c.pin and g.kind = 'country' and lower(g.value) = lower(co.name)
    where co.enabled
      and (cardinality(pin_countries) = 0 or g.value is not null);

  select coalesce(json_agg(json_build_object(
    'id', p.id, 'name', p.name, 'url', p.url, 'category', p.category, 'language', p.language, 'country', p.country
  )), '[]'::json)
    into pl from public.vin_playlists p
    where p.enabled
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
      );

  select coalesce(json_agg(json_build_object(
    'id', r.id, 'name', r.name, 'url', r.url, 'language', r.language, 'country', r.country, 'plugins', r.plugins
  )), '[]'::json)
    into rp from public.vin_repos r
    where r.enabled;

  return json_build_object(
    'status', 'ok',
    'languages', to_json(langs),
    'categories', to_json(cats),
    'providers', to_json(provs),
    'countries', ctry,
    'playlists', pl,
    'repos', rp
  );
end;
$$;

revoke all on function public.vin_get_catalog(text, text) from public;
grant execute on function public.vin_get_catalog(text, text) to anon, authenticated;

notify pgrst, 'reload schema';
