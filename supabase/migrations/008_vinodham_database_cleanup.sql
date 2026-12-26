-- ============================================================================
-- 008_vinodham_database_cleanup.sql
--
-- REVIEW BEFORE EXECUTING!
-- Do NOT run until you have:
--   1. Confirmed no other app (e.g. ManaStream) still uses these 7 legacy tables.
--   2. Created a full Supabase database backup (Dashboard -> Database -> Backups
--      or `pg_dump`).
--
-- Dependency Audit (verified against Vinodham repo: app/, admin/, supabase/migrations/001..007):
--   - Zero references in Android app (`app/`).
--   - Zero references in Admin Portal (`admin/`).
--   - Zero references in Vinodham migrations (`001`..`007`).
--   - All 9 active Vinodham tables (`vin_*`) are preserved untouched.
--   - All 10 Supabase-managed `storage.*` tables are preserved untouched.
-- ============================================================================

-- Step 1 (optional read-only check): inspect row counts before dropping.
-- Uncomment and run this block alone first if you want to verify record counts:
-- select 'access_codes' as tbl, count(*) from public.access_codes
-- union all select 'app_updates', count(*) from public.app_updates
-- union all select 'cloudstream_plugin_catalog', count(*) from public.cloudstream_plugin_catalog
-- union all select 'cloudstream_repository_catalog', count(*) from public.cloudstream_repository_catalog
-- union all select 'cs_plugins', count(*) from public.cs_plugins
-- union all select 'device_activations', count(*) from public.device_activations
-- union all select 'source_catalog', count(*) from public.source_catalog;

begin;

-- 1. Legacy ManaStream device activations (replaced by public.vin_devices)
drop table if exists public.device_activations;

-- 2. Legacy ManaStream access codes (replaced by public.vin_pins)
drop table if exists public.access_codes;

-- 3. Legacy app updates table (replaced by public.vin_app_version)
drop table if exists public.app_updates;

-- 4. Legacy CloudStream plugin catalog tables (replaced by public.vin_repos & public.vin_plugins)
drop table if exists public.cloudstream_plugin_catalog;
drop table if exists public.cs_plugins;

-- 5. Legacy CloudStream repository catalog table (replaced by public.vin_repos)
drop table if exists public.cloudstream_repository_catalog;

-- 6. Legacy generic source catalog table (replaced by public.vin_playlists & public.vin_repos)
drop table if exists public.source_catalog;

commit;

notify pgrst, 'reload schema';
