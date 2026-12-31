# Yue Browser

> A premium, high-performance Android web browser built with Jetpack Compose and the Android System WebView engine. Privacy-first, feature-rich, and visually elegant.

---

## Screenshots

| Homepage (Dark) | Homepage (Light) |
| :---: | :---: |
| ![Home Page](public/preview/home-page.png) | ![Home Page Light](public/preview/home-page-light.png) |

| Site Settings | Lock Private Tab |
| :---: | :---: |
| ![Site Settings](public/preview/modalSet-site.png) | ![Lock Private Tab](public/preview/lock-private-tab.png) |

| Settings Page | Download Manager |
| :---: | :---: |
| ![Settings Page](public/preview/setting-page.png) | ![Download Manager](public/preview/download-manager.png) |

---

## Features

- **Remote Adblock Engine** — Modular adblock with remote policy sync via Yue-AdBlock Strategy Center, dynamic filter updates, host-level + cosmetic + cookie-banner blocking, redirect bypass, and gambling-content scan for unknown domains.
- **Privacy & Security** — Block trackers and third-party cookies, mask browser fingerprints, enforce HTTPS-Only mode, enable Safe Browsing, view detailed SSL certificates, and control camera/mic/location permissions with themed prompts.
- **Background Media Playback** — Play video and audio in the background, even with the device locked, in both normal and private tabs.
- **Hold to Speedup & Media Menu** — Press and hold a playing video to speed it up to 2x, and long-press images/links for open/copy/download/share actions.
- **Website & Incognito Lock** — Guard private tabs with Biometrics or Device PIN, and lock specific domains behind a custom PIN.
- **Smart Downloads** — Multi-threaded downloader (parallel byte-range chunks), blob/data URL support, and robust filename/MIME detection.
- **External App Protection** — Prompt before opening other apps and block ambiguous external-app redirects by default.
- **Encrypted Backups** — Back up settings, bookmarks, and passwords with AES-256-GCM using PBKDF2-derived keys.
- **In-App Update Check** — Check the latest GitHub release from Settings → About.

---

## Documentation

Detailed feature guides:

- [Privacy & Security](docs/privacy_security.md)
- [Adblock & Element Picker](docs/adblock.md)
- [Download Manager](docs/download_manager.md)
- [Media & Playback Controls](docs/playback.md)
- [Backup & Restore](docs/backup_restore.md)

---

## Tech Stack

- **Framework**: Kotlin + Jetpack Compose
- **Design**: Material Design 3 (M3)
- **Engine**: Android System WebView
