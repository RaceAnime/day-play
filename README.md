# Day Play

An independent, open-source Android music hub (`com.raceanime.dayplay`) licensed under **GPL-3.0**.

Day Play unifies built-in audio sources, local music, self-hosted media servers, radio/podcasts, and multiple open music extension runtimes under a single `MusicProvider` architecture with a Material 3 Expressive glassmorphic UI.

## Toolchain
- **Gradle `9.9.4`** / **AGP `9.5.3`** / **Kotlin `2.5.0`** / **`compileSdk 37.2`** (`minSdk 26`, `targetSdk 36`)
- **Jetpack Compose + Material 3 Expressive (`1.5.0`)** with dynamic color, OLED black mode, ambient album-art blur, floating translucent navigation, and collapsible mini-player
- **Media3 `1.11.2`** (ExoPlayer, HLS/DASH, MediaSession, background playback, notification controls, EQ/audio effects)
- **QuickJS (`quickjs-kt-android 1.1.5`)** for `.arch` and generic JS music modules
- **Ktor `3.6.3`** / **OkHttp `5.5.1`** / **kotlinx.serialization `1.13.0`** / **Coroutines `1.11.0`**

## Modules
- `:core-music` — Pure Kotlin (KMP-ready) models, `MusicProvider` & capability interfaces, universal repository parser with diagnostics, multi-source lyrics aggregator, Spotify→YouTube matcher, SponsorBlock/DeArrow client, Last.fm client, and `.dpbackup` codec.
- `:app` — Android app hosting the UI, Media3 playback engine, offline downloader, servers/feeds, and extension runtimes.

## Supported Sources & Extension Runtimes
| Source / Format | Status |
| --- | --- |
| Local Audio (`MediaStore` + folder scan + `.lrc` sidecar) | Implemented |
| YouTube Music (InnerTube) | Implemented |
| JioSaavn (public API + DES stream decode) | Implemented |
| Qobuz (user token/auth required) | Implemented (requires user credentials) |
| Echo 2027 `.ewasm` (`host:1.1.1` NanoWasm/WASI + permission prompts + full client adapter) | Implemented |
| Echo Legacy `.eapk` (`common-android:1.0.0` isolated `DexClassLoader` + `.so` extraction) | Implemented (coexists cleanly with `.ewasm` — zero package overlap) |
| ArchiveTune `.arch` (QuickJS ZIP + Web API polyfills + remote index) | Implemented (`appAttestation@1` modules flagged & skipped honestly) |
| Generic JS plugins (`plugins.json` via QuickJS) | Implemented |
| Stremio audio/music addons (`manifest.json` / `stremio://`) | Implemented |
| Self-hosted servers (Subsonic/OpenSubsonic/Navidrome/Ampache, Jellyfin/Emby, Plex) | Implemented |
| M3U/M3U8 Radio & Radio-Browser + RSS/Atom Podcasts | Implemented |
| Custom JSON/Regex Scraper + isolated WebView cookie login | Implemented |
| Local `.apk` / `.jar` inspector (trust warning + API compatibility check) | Implemented |

## Honest Limitations
- `.arch` modules requiring `appAttestation@1` hardware attestation cannot pass another app's attestation signature; they are detected, flagged, and skipped clearly.
- Third-party extensions that rely on custom native downloaders/FFmpeg binaries fall back to Day Play's built-in Media3/OkHttp downloader when a direct stream URL is available.
- Song recognition (`Shazam`) provides the hook and fingerprint/API integration point; full acoustic matching requires user-configured API endpoint credentials.

## Static Signing & In-Place Updates
Day Play reads a persistent signing keystore from environment variables (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), `keystore.properties` (see `keystore.properties.example`), or `local.properties` (`signing.storeFile`, etc.).

Never commit `*.jks`, `*.keystore`, `*.p12`, or `keystore.properties` to git. For GitHub Actions releases, encode your keystore and add these four repository secrets under **Settings → Secrets and variables → Actions**:
```bash
base64 -w0 dayplay-release.jks
```
- `KEYSTORE_BASE64` — base64-encoded `.jks` keystore
- `KEYSTORE_PASSWORD` — keystore password
- `KEY_ALIAS` — key alias (e.g. `dayplay`)
- `KEY_PASSWORD` — key password

Every CI build verifies and prints the signing certificate SHA-256 fingerprint via `apksigner verify --print-certs`. Keep `applicationId` locked to `com.raceanime.dayplay` and bump `versionCode` for each release so APKs always update in place without uninstalling.

## License
GPL-3.0 — see [LICENSE](LICENSE) and [CREDITS.md](CREDITS.md).
