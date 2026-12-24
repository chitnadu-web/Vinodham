<!-- Vinodham project README -->

<p align="center">
  <img src="docs/assets/vinodham-logo.jpg" width="180" alt="Vinodham logo">
</p>

<h1 align="center">Vinodham</h1>

<p align="center">
  <strong>Your entertainment, all in one place.</strong><br>
  A native media experience for Android phones, tablets and Android TV.
</p>

<p align="center">
  <a href="https://github.com/chitnadu-web/Vinodham/releases">Download APK</a> ·
  <a href="https://github.com/chitnadu-web/Vinodham/releases">Releases</a> ·
  <a href="#features">Features</a> ·
  <a href="#installation">Installation</a> ·
  <a href="#build-from-source">Build from source</a> ·
  <a href="#contributing">Contributing</a>
</p>

---

## About Vinodham

**Vinodham** is an Android media centre built to bring content discovery, provider integrations and video playback into one application. It supports both touch-based navigation on mobile devices and remote-friendly navigation on Android TV.

Vinodham is designed around configurable content sources. What appears in the catalogue depends on the providers, extensions and add-ons you choose to configure.

## Features

| Area | What you can do |
| --- | --- |
| **Discover** | Browse provider-powered catalogues, explore content rows and open supported collections in a full grid. |
| **Search** | Find titles, use suggestions, revisit recent searches and narrow results by provider or media type. |
| **Your library** | Keep a watchlist, continue watching and track progress for individual episodes. |
| **Video player** | Play supported sources, switch sources, and select available audio tracks and subtitles. |
| **Downloads** | Queue supported downloads on Android mobile and play saved files offline. |
| **Extensions and add-ons** | Manage supported CloudStream-compatible extensions, Nuvio plugins and Stremio add-ons. |
| **Android TV** | Use remote-friendly navigation and clear focus states, designed for the television experience. |
| **Languages** | Choose from 43 interface language options, including Telugu and other Indian and international languages. |

## Screenshots

Screenshots will be added here as the interface captures are prepared.

## Installation

1. Open the [Vinodham Releases page](https://github.com/chitnadu-web/Vinodham/releases).
2. Choose a published build and download the APK asset.
3. Install the APK on a compatible Android device. If Android asks, allow installation from the app you used to open the APK.
4. Launch Vinodham and follow the first-run setup.

**Compatibility:** Android 8.0 (API 26) or later, including compatible Android TV devices.

> Release builds may be marked as pre-release. Review the release notes before installing and use builds from this repository only.

## Getting started

On first launch, choose your preferred interface language and browsing layout. Open **Settings** to configure available integrations and playback preferences.

Your catalogue depends on the content sources you configure. Provider availability, source quality and playback compatibility can vary.

## Build from source

### Requirements

- JDK 17 or newer
- Android SDK Platform 37
- Android NDK
- CMake
- The Android SDK build tools required by the Gradle build

The repository includes the Gradle Wrapper.

**Windows (PowerShell)**

```powershell
.\gradlew.bat :app:assembleDebug
```

**macOS and Linux**

```sh
./gradlew :app:assembleDebug
```

Debug APKs are generated under:

```
app/build/outputs/apk/debug/
```

Keep local configuration and credentials in the ignored `local.properties` file. Do not commit API keys, signing credentials or other secrets.

## Supported languages

Vinodham provides **43 interface language options**. Translation completeness can differ by language and may change as contributions are made.

## Contributing

Contributions, bug reports and thoughtful suggestions are welcome.

- Open an issue to discuss bugs, feature ideas or substantial behaviour changes.
- Work on a separate branch and submit a focused pull request against `main`.
- Explain the motivation, describe the changes and include the steps used to test them.
- For UI changes, include before-and-after screenshots where possible.
- Check touch navigation on mobile and D-pad focus/navigation on Android TV when a change affects both layouts.
- For translations, update the appropriate locale resources and preserve formatting placeholders and plural quantities.

## Reporting an issue

When reporting a bug, include:

- Vinodham version or build number
- Device model and Android version
- Whether you are using the mobile or TV layout
- Steps to reproduce the issue
- Relevant logs or screenshots, after removing personal information and secrets

[Open a GitHub issue](https://github.com/chitnadu-web/Vinodham/issues/new).

## Acknowledgements

Vinodham builds on the work of open-source projects and their communities. Special thanks to the maintainers and contributors behind:

- [CloudStream](https://github.com/recloudstream/cloudstream) — provider and extension ecosystem.
- [Nuvio](https://github.com/NuvioMedia/NuvioTV) — plugin ecosystem and Android integrations.
- [Stremio](https://github.com/Stremio/stremio-addon-sdk) — add-on protocol and developer resources.

Please review each project's own licence and terms when using its software or integrations.

## Licence

Vinodham is licensed under the **GNU General Public License v3.0**. See the [LICENSE](LICENSE) file for details.
