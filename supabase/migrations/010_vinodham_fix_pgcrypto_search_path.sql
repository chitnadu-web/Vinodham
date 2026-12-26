-- 010: Include Supabase's `extensions` schema in search_path for pgcrypto functions
-- (crypt, gen_salt, gen_random_bytes, digest).

alter function public.vin_admin_create_pin(text, text, integer, timestamptz, boolean, text) set search_path = public, extensions;
alter function public.vin_admin_reset_pin(uuid, text, boolean) set search_path = public, extensions;
alter function public.vin_verify_pin(text, text, text) set search_path = public, extensions;
alter function public.vin_report_providers(text, text, jsonb) set search_path = public, extensions;
alter function public.vin_get_catalog(text, text) set search_path = public, extensions;

notify pgrst, 'reload schema';
