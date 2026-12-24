-- Security hardening: IP + device rate limiting on PIN verification and input caps on provider reporting.
-- Run once in the Supabase SQL editor, after 004.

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

  -- Extract client IP from PostgREST request headers when available.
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

  -- Check device lockout (5 failures -> 15 min).
  select * into a from public.vin_attempts where device_id = dev;
  if found and a.locked_until is not null and a.locked_until > now() then
    return json_build_object('status', 'locked',
      'retry_minutes', greatest(1, ceil(extract(epoch from (a.locked_until - now())) / 60)::int));
  end if;

  -- Check IP lockout (12 failures across any device_id -> 15 min) to stop device_id rotation brute force.
  if ip_key is not null then
    select * into ip_a from public.vin_attempts where device_id = ip_key;
    if found and ip_a.locked_until is not null and ip_a.locked_until > now() then
      return json_build_object('status', 'locked',
        'retry_minutes', greatest(1, ceil(extract(epoch from (ip_a.locked_until - now())) / 60)::int));
    end if;
  end if;

  pin_clean := trim(coalesce(p_pin, ''));
  if pin_clean ~ '^[0-9]{6}$' then
    select * into c from public.vin_pins where pin = pin_clean;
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

    return json_build_object('status', 'invalid');
  end if;

  if not c.enabled then return json_build_object('status', 'disabled'); end if;
  if c.expires_at is not null and c.expires_at < now() then return json_build_object('status', 'expired'); end if;

  dev_name := left(trim(coalesce(p_device_name, '')), 120);

  select active into dev_active from public.vin_devices where pin = c.pin and device_id = dev;
  if found then
    if not dev_active then return json_build_object('status', 'device_disabled'); end if;
    update public.vin_devices set last_login = now(), device_name = coalesce(nullif(dev_name, ''), device_name)
      where pin = c.pin and device_id = dev;
  else
    select count(*) into used from public.vin_devices where pin = c.pin and active;
    if used >= c.max_devices then return json_build_object('status', 'device_limit'); end if;
    insert into public.vin_devices (pin, device_id, device_name) values (c.pin, dev, dev_name);
  end if;

  delete from public.vin_attempts where device_id = dev;
  if ip_key is not null then
    delete from public.vin_attempts where device_id = ip_key;
  end if;
  return json_build_object('status', 'ok');
end;
$$;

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
begin
  dev := trim(coalesce(p_device, ''));
  if length(dev) = 0 or length(dev) > 128 then
    return json_build_object('status', 'denied');
  end if;

  select * into c from public.vin_pins where pin = trim(coalesce(p_pin, ''));
  if not found or not c.enabled or (c.expires_at is not null and c.expires_at < now())
     or not exists (select 1 from public.vin_devices where pin = c.pin and device_id = dev and active) then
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

revoke all on function public.vin_verify_pin(text, text, text) from public;
revoke all on function public.vin_report_providers(text, text, jsonb) from public;
grant execute on function public.vin_verify_pin(text, text, text) to anon, authenticated;
grant execute on function public.vin_report_providers(text, text, jsonb) to anon, authenticated;

notify pgrst, 'reload schema';
