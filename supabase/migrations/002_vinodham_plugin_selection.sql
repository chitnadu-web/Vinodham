-- Lets the admin choose which plugins of a CloudStream repository the app installs.
-- Run once in the Supabase SQL editor, after 001.

alter table public.vin_repos add column if not exists plugins text[] not null default '{}';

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

  select coalesce(json_agg(json_build_object('id', r.id, 'name', r.name, 'url', r.url, 'language', r.language, 'plugins', r.plugins)), '[]'::json)
    into rp from public.vin_repos r
    where r.enabled and (cardinality(langs) = 0 or lower(r.language) = any(langs));

  return json_build_object('status', 'ok', 'languages', to_json(langs), 'categories', to_json(cats),
                           'playlists', pl, 'repos', rp);
end;
$$;

revoke all on function public.vin_get_catalog(text, text) from public;
grant execute on function public.vin_get_catalog(text, text) to anon, authenticated;

notify pgrst, 'reload schema';
