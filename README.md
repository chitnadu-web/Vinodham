<p align="center">
  <img src="app/src/main/res/drawable-xxxhdpi/nuvora_brand_mark.png" width="88" alt="Nuvora app icon">
</p>

<h1 align="center">Vinodham</h1>

<p align="center">A native media center for Android and Android TV.</p>

<p align="center">
  <a href="https://devxrohan.github.io/Nuvora/">Download</a> ·
  <a href="https://github.com/devxrohan/Nuvora/releases">Releases</a> ·
  <a href="#features">Features</a> ·
  <a href="#getting-started">Getting started</a> ·
  <a href="#build-from-source">Build from source</a> ·
  <a href="#supported-languages">Languages</a> ·
  <a href="#contributing">Contributing</a> ·
  <a href="#special-thanks">Special thanks</a>
</p>

## About

Nuvora brings browsing, extension management, and playback together in one Android app. The mobile layout is designed for touch, and the TV layout puts remote navigation and clear focus states first.

Catalogs and playback sources come from the integrations you configure.

## Features

| Area | What you can do |
| --- | --- |
| **Home and Explore** | Choose a provider for Home, browse catalog rows in Explore, and open a full grid from any supported row. |
| **Search** | Get title suggestions, revisit recent searches, and narrow results by provider and media type. |
| **Library** | Save titles to your watchlist, resume from Continue Watching, and see progress on individual episodes. |
| **Player** | Switch sources, audio tracks, and subtitles. Use touch controls on mobile and remote-friendly controls on TV. |
| **Downloads** | Queue downloads on Android mobile and play saved files offline. |
| **Extensions** | Manage CloudStream-compatible extensions, Nuvio plugins, and Stremio add-ons. Check for provider extension updates manually or let Nuvora check at startup. |

## Getting started

The current builds require **Android 8.0 or later (API 26)** on phones, tablets, and compatible TVs. On first launch, choose your language and browse layout. Open **Settings** to manage integrations and playback preferences.

On Fire TV, check the Fire OS version for your model. Fire OS 6 uses Android 7.1 (API 25), and Fire OS 7 uses Android 9 (API 28). [Amazon Fire OS version guide](https://developer.amazon.com/docs/fire-tv/fire-os-overview)

Published signed APKs are listed in [GitHub Releases](https://github.com/devxrohan/Nuvora/releases).

Open **Settings → About → Check for updates** to see what's available.

## Build from source

Use JDK 17 or newer and install Android SDK Platform 37, the Android NDK, and CMake. The project includes the Gradle Wrapper.

**Windows**

```powershell
.\gradlew.bat :app:assembleDebug
```

**macOS and Linux**

```sh
./gradlew :app:assembleDebug
```

Gradle writes the architecture-specific debug APKs to `app/build/outputs/apk/debug/`. Keep any local API configuration in the ignored `local.properties` file.

## Supported languages

Nuvora offers **43 interface language options**. The table measures coverage against the **382 translatable English string and plural resources** in this checkout. A resource counts toward a locale when its locale file supplies a nonempty value that differs from English. Shared wording, inherited translations, and text defined directly in code are outside this measure.

<details>
<summary>View translation coverage by language</summary>

| Language | Locale | Localized resources | Coverage |
| --- | --- | ---: | ---: |
| English | en | 382/382 | 100.0% |
| Arabic | ar | 172/382 | 45.0% |
| Arabic (Levantine) | ar-apc | 172/382 | 45.0% |
| Assamese | as | 168/382 | 44.0% |
| Azerbaijani | az | 150/382 | 39.3% |
| Belarusian | be | 168/382 | 44.0% |
| Bengali | bn | 157/382 | 41.1% |
| Bulgarian | bg | 169/382 | 44.2% |
| Chinese (Simplified) | zh | 169/382 | 44.2% |
| Chinese (Traditional) | zh-Hant | 170/382 | 44.5% |
| Croatian | hr | 163/382 | 42.7% |
| Czech | cs | 163/382 | 42.7% |
| Dutch | nl | 144/382 | 37.7% |
| French | fr | 208/382 | 54.5% |
| German | de | 156/382 | 40.8% |
| Greek | el | 163/382 | 42.7% |
| Gujarati | gu | 140/382 | 36.6% |
| Hebrew | he | 158/382 | 41.4% |
| Hindi | hi | 323/382 | 84.6% |
| Hungarian | hu | 163/382 | 42.7% |
| Indonesian | id | 157/382 | 41.1% |
| Italian | it | 156/382 | 40.8% |
| Japanese | ja | 168/382 | 44.0% |
| Kannada | kn | 158/382 | 41.4% |
| Korean | ko | 170/382 | 44.5% |
| Latvian | lv | 160/382 | 41.9% |
| Macedonian | mk | 170/382 | 44.5% |
| Malayalam | ml | 157/382 | 41.1% |
| Marathi | mr | 139/382 | 36.4% |
| Polish | pl | 163/382 | 42.7% |
| Portuguese | pt | 157/382 | 41.1% |
| Portuguese (Brazil) | pt-BR | 157/382 | 41.1% |
| Punjabi | pa | 139/382 | 36.4% |
| Romanian | ro | 156/382 | 40.8% |
| Russian | ru | 171/382 | 44.8% |
| Spanish | es | 215/382 | 56.3% |
| Swedish | sv | 160/382 | 41.9% |
| Tamil | ta | 169/382 | 44.2% |
| Telugu | te | 139/382 | 36.4% |
| Turkish | tr | 167/382 | 43.7% |
| Ukrainian | uk | 170/382 | 44.5% |
| Urdu | ur | 165/382 | 43.2% |
| Vietnamese | vi | 163/382 | 42.7% |

</details>

## Contributing

- Open an issue to discuss a new feature or a substantial behavior change.
- Work on a branch and open a focused pull request against `main`. Describe the change, its motivation, and how you tested it.
- Build the app with the Gradle Wrapper before submitting changes that affect the app. Keep local configuration and credentials outside commits.
- For interface changes, include before-and-after screenshots. Check touch navigation on mobile and D-pad focus on TV when the change affects both layouts.
- For translations, edit the relevant locale under `app/src/main/res` and preserve formatting placeholders and plural quantities.

## Feedback

When reporting a bug, include the Nuvora version, device model, Android version, active layout, and steps to reproduce it. [Open an issue](https://github.com/devxrohan/Nuvora/issues/new)

## Special thanks

**Nuvora would not exist without CloudStream, Nuvio, and Stremio.** Their maintainers and contributors made extensible media apps easier to build. Thank you for the work that made this project possible.

- **CloudStream** for the extension APIs and the foundation for provider compatibility. [CloudStream project](https://github.com/recloudstream/cloudstream)
- **Nuvio** for the plugin ecosystem and the work behind its Android integrations. [Nuvio project](https://github.com/NuvioMedia/NuvioTV)
- **Stremio** for the add-on protocol and the public documentation that makes integrations possible. [Stremio Addon SDK](https://github.com/Stremio/stremio-addon-sdk)

## License

Nuvora is licensed under the GNU General Public License v3. See [LICENSE](LICENSE).
