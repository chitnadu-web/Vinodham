-- 007: Add user_name on vin_pins and return it from vin_get_catalog so the app displays the registered user's name.

alter table public.vin_pins
  add column if not exists user_name text not null default '';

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
    'user_name', coalesce(trim(c.user_name), ''),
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
