<p align="center">
  <img src="branding/banner.png" alt="StremTV" width="480">
</p>

<p align="center">
  A native Android TV client for your Stremio account.<br>
  Built with Kotlin, Jetpack Compose for TV, and Media3 ExoPlayer.
</p>

---

> **Unofficial project.** StremTV is not affiliated with, endorsed by, or sponsored by Stremio. It talks to the
> same account API and addon protocol that Stremio's own apps use, which is not officially documented and may change.

## Screenshots

<p align="center">
  <img src="screenshots/home.jpg" alt="Home screen with catalog rows" width="32%">
  <img src="screenshots/detail.jpg" alt="Title detail screen" width="32%">
  <img src="screenshots/player.jpg" alt="Player with subtitle and playback panel" width="32%">
</p>

<p align="center"><sub>Home, title details, and the player panel. Shown with public-domain films.</sub></p>

## Features

- **Stremio account sign-in.** Uses your existing account, so your installed addons and library come with you.
- **Addon-powered catalogs.** Home, Search, and detail screens are populated from the addons in your collection.
- **Library and watch-state sync.** Per-series watched markers use Stremio's own compact format, so progress stays consistent with other Stremio clients.
- **Built-in torrent streaming.** libtorrent downloads the selected file sequentially into the cache and feeds ExoPlayer through a loopback HTTP server with Range support. Playback starts before the download finishes.
- **Capable player.** ExoPlayer with the FFmpeg audio decoder extension for formats the platform decoders skip.
- **Subtitles.** Subtitle addons are queried with an OpenSubtitles-style file hash, so they can match the exact release you are playing.
- **Remote-first UI.** Designed for D-pad navigation: arrow keys seek and navigate, OK / Play-Pause toggles playback, Menu or Up/Down opens the player panel, Back steps out.

## Requirements

| | |
|---|---|
| Device | Android TV or Google TV (leanback launcher, touchscreen not required) |
| Android | 7.0+ (API 24) |
| ABIs | `armeabi-v7a`, `arm64-v8a` |
| Account | A Stremio account |

## Build from source

You need a JDK 17+ (the repo's `mise.toml` pins Temurin 21 and Gradle 8.11.1) and the Android SDK with platform 35.

```bash
git clone https://github.com/therosaer/StremTV.git
cd StremTV
```

Create `local.properties` pointing at your SDK (Android Studio does this for you):

```properties
sdk.dir=/path/to/Android/Sdk
```

Build a debug APK:

```bash
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Install on a TV

Enable developer options and network debugging on the device, then:

```bash
adb connect <tv-ip>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Release builds

`./gradlew assembleRelease` enables R8 minification and resource shrinking. The release build type is currently
signed with the **debug key**; replace `signingConfig` in [app/build.gradle.kts](app/build.gradle.kts) with a real
keystore before distributing.

## Project layout

```
app/src/main/java/dev/stremtv/
├── MainActivity.kt, StremApp.kt   entry point and application setup
├── data/                          Stremio API client, repository, torrent engine,
│                                  subtitle hashing, watched-state codec, player prefs
└── ui/                            Compose screens: login, home, detail, player, theme
branding/                          logo mark and banner (SVG + PNG)
```

## Tech stack

Kotlin 2.0 · Jetpack Compose + TV Material · Media3 ExoPlayer · jellyfin media3 FFmpeg decoder · libtorrent4j ·
OkHttp · kotlinx.serialization · Coil · DataStore · ML Kit text recognition (on-device)

## Legal and responsible use

StremTV is a player. It does not host, index, or provide any content. What you can watch depends entirely on the
addons you install in your Stremio account. Torrent streaming shares data with other peers, so make sure you only
stream content you have the legal right to access in your jurisdiction. You are responsible for how you use this software.

## Contributing

Issues and pull requests are welcome. For larger changes, please open an issue first to discuss the approach.

## License

Released under the [MIT License](LICENSE).
