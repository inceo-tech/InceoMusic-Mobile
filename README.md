<div align="center">

<img src="app/src/main/res/drawable-xxxhdpi/ghost.png" alt="Inceo Music Logo" width="128" height="128" />

# Inceo Music Mobile (Android)

**A clean, fast, native YouTube Music client for Android**

Developed by **Manish Khator**

[![Android](https://img.shields.io/badge/Platform-Android%208.0%2B%20(arm64--v8a)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/inceo-tech/InceoMusic-Mobile/releases/latest)
[![Release](https://img.shields.io/badge/Release-v0.0.4-FF2E63?style=for-the-badge)](https://github.com/inceo-tech/InceoMusic-Mobile/releases/latest)
[![Telegram](https://img.shields.io/badge/Telegram-@inceo__tech-26A5E4?style=for-the-badge&logo=telegram&logoColor=white)](https://t.me/inceo_tech)
[![License](https://img.shields.io/badge/License-GPL--3.0-green?style=for-the-badge)](LICENSE)

[Official Website](https://inceomusic.github.io/) · [Download Latest APK](https://github.com/inceo-tech/InceoMusic-Mobile/releases/latest) · [Windows Desktop App](https://github.com/inceo-tech/InceoMusic) · [Join Telegram Channel](https://t.me/inceo_tech)

<br />
<img src="https://inceomusic.github.io/assets/showcase-android.jpg" alt="Inceo Music Mobile Android Showcase" width="100%" />

</div>

---

## Download

Get the latest Android APK from [**Releases**](https://github.com/inceo-tech/InceoMusic-Mobile/releases/latest):

| File | Architecture | Compatibility |
| :--- | :--- | :--- |
| **`InceoMusic-arm64.apk`** | `arm64-v8a` | Most modern Android phones (Android 8.0+) |

> Looking for the PC version with an offline folder player? Download [**Inceo Music for Windows**](https://github.com/inceo-tech/InceoMusic/releases/latest).

---

## Features

- **Modern Native UI** — Built with Kotlin & Jetpack Compose with smooth animations, dynamic cover-art backgrounds, and a **1-tap Brutalist Preset** (Melo-inspired sharp edges, pure black & crisp accent).
- **Full YouTube Music Access** — Search songs, albums, artists, playlists, Home feed, Speed dial, charts, and moods.
- **Synced Lyrics & Sharing** — Word/line-synced lyrics, customizable alignment, timing offset, and shareable lyrics cards.
- **Playback Controls & Effects** — Background playback, queue reordering, sleep timer, shuffle, repeat, speed & audio effects.
- **Downloads & Library** — Save music for offline listening, manage playlists, likes, history, and stats.
- **Extras** — Song recognition, home screen widgets, Cast support, themed monochrome launcher icon, in-app Website/Telegram/GitHub links, and 100% **Inceo Music** branding.

---

## How to Install

1. Download **`InceoMusic-arm64.apk`** from the [latest release](https://github.com/inceo-tech/InceoMusic-Mobile/releases/latest).
2. Tap the downloaded APK on your phone.
3. If prompted, enable **Install unknown apps** for your browser/file manager.
4. If Google Play Protect shows a notice (because it's sideloaded), tap **More details → Install anyway**.
5. Open **Inceo Music** and enjoy!

---

## Updates & Community

Join our official Telegram channel for latest APK/EXE updates, feature announcements, and feedback:

**Telegram:** [https://t.me/inceo_tech](https://t.me/inceo_tech)

---

## Build from Source

Requires JDK 21 and Android SDK (NDK `27.3.13750724`):

```bash
./gradlew assembleRelease -PaeriAbi=arm64-v8a --no-daemon
```

Automated APK builds are configured via GitHub Actions in `.github/workflows/build-apk.yml`.

---

## Credits & License

- **Developer:** Manish Khator (Independent Musical Artist, Singer, Composer & Founder of *Dark Note Media*)
- **Website:** [manishkhator.netlify.app](https://manishkhator.netlify.app)
- **Telegram:** [https://t.me/inceo_tech](https://t.me/inceo_tech)
- **Connect:** [YouTube](https://www.youtube.com/@manishkhatorofficial) · [Instagram](https://www.instagram.com/manishkhator_) · [Spotify](https://open.spotify.com/artist/7qUpebgoki6srJ09zYWH0X) · [Apple Music](https://music.apple.com/in/artist/manish-khator/1802113254) · [JioSaavn](https://www.jiosaavn.com/artist/manish-khator-songs/,hWGMHS9IbQ_) · [X](https://x.com/imanishkhator) · [Facebook](https://www.facebook.com/profile.php?id=61574032775735)
- **License:** Distributed under the **GPL-3.0-only** license. See [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for details.
- Based on open-source software originally released under GPL-3.0. This app is not affiliated with or endorsed by Google or YouTube.
