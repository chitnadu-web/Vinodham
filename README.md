<p align="center">
  <img src="app/src/main/res/drawable-xxxhdpi/nuvora_brand_mark.png" width="96" alt="Vinodham app icon">
</p>

<h1 align="center">Vinodham</h1>

<p align="center">A native Live TV &amp; Movies streaming app for Android, Android TV, and Amazon Fire TV Stick, backed by a secure Supabase Admin Portal.</p>

<p align="center">
  <a href="https://github.com/chitnadu-web/Vinodham/releases">Releases</a> ·
  <a href="#features">Features</a> ·
  <a href="#supported-devices--apks">Supported Devices</a> ·
  <a href="#admin-portal--supabase-backend">Admin Portal</a> ·
  <a href="#build-from-source">Build from Source</a> ·
  <a href="#license">License</a>
</p>

---

## About

**Vinodham** brings Live TV (M3U playlists + CloudStream live plugins) and Movies (CloudStream movie plugins) together in one fast, remote-friendly Android application. It automatically detects phone vs. TV layouts with full D-pad navigation, focus restoration, and edge-to-edge fullscreen playback.

All users, countries, languages, playlists, CloudStream repositories, and app updates are managed centrally from the **Vinodham Admin Portal** and enforced server-side in **Supabase**.

---

## Features

| Area | Highlights |
| --- | --- |
| **Live TV** | Browse by **Favorites**, **Recent**, **Sports**, and admin-configured countries (e.g. **India**, **Australia**) with live channel counts directly on active pills, inline channel search, automatic duplicate-channel merging into switchable stream sources, and a remote-friendly in-player channel drawer. |
| **Movies** | Browse CloudStream movie catalogs with automatic infinite-scroll pagination across categories and search results, language pills integrated with movie-only search, Continue Watching, and full-screen category grids (**View all**). |
| **Dual-Engine Player** | Powered by **LibVLC** and **AndroidX Media3 (ExoPlayer)** with Adaptive Bitrate (ABR) streaming up to 4K, edge-to-edge display cutout fullscreen, persistent **Fit / Zoom / Stretch** resize modes, source switching, and audio/subtitle track selection. |
| **PIN Access & Security** | 6-digit PIN login with one-way bcrypt hashing, per-user device limits (concurrency-safe activation), expiry dates, and strict server-side catalog enforcement (`vin_get_catalog`). |
| **Admin Portal** | Desktop-first web dashboard (`admin/`) with strict CSP (no inline scripts or styles), 5 management sections, server-side SSRF-protected URL & `.cs3` plugin testing (`admin-test-url` Edge Function), direct `.m3u`/`.m3u8` file upload to Supabase Storage, and Audit & Health Logs. |
| **App Updates** | Independent **64-bit (`arm64-v8a`)** and **32-bit (`armeabi-v7a`)** update channels managed from the Admin Portal with automatic device ABI detection. |

---

## Supported Devices & APKs

Vinodham requires **Android 8.0 or later (API 26)** and ships two architecture-specific APKs on every release in [GitHub Releases](https://github.com/chitnadu-web/Vinodham/releases):

- **`Vinodham-64bit.apk`** (`arm64-v8a`) — Android phones, tablets, Google TV, and 64-bit Android TV devices.
- **`Vinodham-32bit.apk`** (`armeabi-v7a`) — Amazon Fire TV Stick (including Fire TV Stick 4K 2nd Gen / Fire OS 8) and 32-bit Android TV devices.

Open **Settings → Check for updates** inside the app to install the latest published build for your device's architecture.

---

## Admin Portal & Supabase Backend

The repository includes the full backend and administration portal:

- **Database migrations:** [`supabase/migrations/`](supabase/migrations/) (`001` through `011`), including bcrypt PIN storage, row-level security (RLS), PIN-scoped catalog RPCs, global country/language config, audit/error logging, and the `vin-m3u-playlists` Supabase Storage bucket.
- **Edge Function:** [`supabase/functions/admin-test-url/`](supabase/functions/admin-test-url/) — admin-authenticated, SSRF-protected server-side testing for M3U playlists, CloudStream repositories, and `.cs3` plugin binaries.
- **Web Admin Portal:** [`admin/`](admin/) (`index.html`, `styles.css`, `app.js`) — static frontend deployable to any static host (GitHub Pages, Cloudflare Pages, Netlify, Vercel, etc.) with five tabs:
  1. **PINs & Users**
  2. **Live TV – CloudStream**
  3. **Live TV – M3U Playlists** (URL or direct `.m3u`/`.m3u8` file upload to Supabase Storage)
  4. **Movies – CloudStream**
  5. **App Updates** (separate 64-bit & 32-bit configurations)

---

## Build from Source

Requires **JDK 17+**, **Android SDK**, **Android NDK**, and **CMake**. The repository includes the Gradle Wrapper.

**macOS / Linux**

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

**Windows**

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

Architecture-specific APKs are written to `app/build/outputs/apk/debug/`. Keep any local signing or API settings in the git-ignored `local.properties` file.

---

## Credits & License

Built on the open-source foundations of [Nuvora](https://github.com/devxrohan/Nuvora) and [CloudStream](https://github.com/recloudstream/cloudstream).

Vinodham is licensed under the **GNU General Public License v3.0**. See [LICENSE](LICENSE) for details.
