-- 011_vinodham_m3u_storage.sql
-- Creates a Supabase Storage bucket for uploaded M3U / M3U8 Live TV playlists.
-- Public read allows the Vinodham Android app and admin-test-url Edge Function to fetch uploaded playlists.
-- Only verified Vinodham administrators (public.vin_is_admin()) can upload, update, or delete files.

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'vin-m3u-playlists',
  'vin-m3u-playlists',
  true,
  10485760, -- 10 MB max per M3U file
  array[
    'audio/x-mpegurl',
    'application/vnd.apple.mpegurl',
    'application/x-mpegurl',
    'text/plain',
    'application/octet-stream'
  ]
)
on conflict (id) do update set
  public = excluded.public,
  file_size_limit = excluded.file_size_limit,
  allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists vin_m3u_storage_public_read on storage.objects;
create policy vin_m3u_storage_public_read
  on storage.objects for select
  to anon, authenticated
  using (bucket_id = 'vin-m3u-playlists');

drop policy if exists vin_m3u_storage_admin_insert on storage.objects;
create policy vin_m3u_storage_admin_insert
  on storage.objects for insert
  to authenticated
  with check (bucket_id = 'vin-m3u-playlists' and public.vin_is_admin());

drop policy if exists vin_m3u_storage_admin_update on storage.objects;
create policy vin_m3u_storage_admin_update
  on storage.objects for update
  to authenticated
  using (bucket_id = 'vin-m3u-playlists' and public.vin_is_admin())
  with check (bucket_id = 'vin-m3u-playlists' and public.vin_is_admin());

drop policy if exists vin_m3u_storage_admin_delete on storage.objects;
create policy vin_m3u_storage_admin_delete
  on storage.objects for delete
  to authenticated
  using (bucket_id = 'vin-m3u-playlists' and public.vin_is_admin());
