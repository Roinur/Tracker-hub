<p align="center">
  <img src="docs/assets/app-icon.png" width="96" alt="Tracker Hub icon">
</p>

<h1 align="center">Tracker Hub</h1>

<p align="center">
  A local-first Android hub for your tracker apps with a unified Overview, Health Connect metrics, cross-tracker relations, native named counters, customizable home screen widgets, and verified local &amp; Google Drive backups.
</p>

<p align="center">
  Overview &amp; Relations&nbsp;&nbsp;•&nbsp;&nbsp;Health Connect&nbsp;&nbsp;•&nbsp;&nbsp;App Hub&nbsp;&nbsp;•&nbsp;&nbsp;Home Widgets&nbsp;&nbsp;•&nbsp;&nbsp;Swedish &amp; English&nbsp;&nbsp;•&nbsp;&nbsp;5-Version &amp; Drive Backups
</p>

<p align="center">
  <img alt="Release 1.1" src="https://img.shields.io/badge/release-1.1-176b5b">
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3ddc84">
  <img alt="Kotlin and Compose" src="https://img.shields.io/badge/Kotlin-Compose-7f52ff">
  <img alt="Local first" src="https://img.shields.io/badge/data-local--first-4c9aff">
</p>

Tracker Hub brings together **Stock Tracker**, **Book Tracker**, **Map Tracker**, and **Caffeine Tracker** alongside **Google Health Connect** and fast, native daily and cumulative counters. Everything runs local-first on your device with zero ads, zero analytics, and optional end-to-end verified Google Drive cloud backups.

## Screenshots

Tracker Hub 1.1 on a real device.

<table>
<tr><th>Overview</th><th>App hub</th></tr>
<tr><td><img src="docs/screenshots/overview.png" width="320" alt="Unified Overview tab with combined activity chart, KPI tiles, and 52-week heatmap"></td><td><img src="docs/screenshots/apps.png" width="320" alt="Apps tab listing Stock Tracker, Book Tracker, Map Tracker, and Caffeine Tracker"></td></tr>
<tr><th>Counters</th><th>Widgets (isolated)</th></tr>
<tr><td><img src="docs/screenshots/counters.png" width="320" alt="Counters overview list with quick increment buttons"></td><td><img src="docs/screenshots/widgets.png" width="320" alt="Isolated 2x2, 2x1, and 4x2 Tracker Hub counter widgets"></td></tr>
</table>

## Features

- **Unified Overview:** Combines live stats from installed companion tracker apps, **Google Health Connect** (sleep, HRV, resting &amp; average heart rate, steps, active calories), and your native counters into KPI tiles with period-to-date deltas, a combined Day/Week activity chart (including pinned individual counters), a 52-week heatmap with day inspection, and shareable PNG recap cards.
- **Automatic patterns &amp; saved relations:** Automatically discovers weekday patterns and cross-tracker correlations (e.g. caffeine vs. sleep, steps vs. reading) and lets you save and track custom relations directly beneath the heatmap across 30/90/365-day windows.
- **Unified tracker hub:** Detects installed companion apps (Stock Tracker, Book Tracker, Map Tracker, Caffeine Tracker), checks GitHub releases for newer versions, and shows an inline **Update** button side-by-side with **Open** when an update is available.
- **Native counters &amp; adaptive widgets:** Unlimited named counters in **Daily reset** or **Cumulative** mode, adaptive 1 × 1, 2 × 1, 1 × 2, and 2 × 2+ home screen widgets with optional custom image backgrounds, scrollable Day/Week/Month/Year/All-time statistics, exact event timestamps, and per-day *Exclude from statistics*.
- **Automatic 5-version local &amp; Google Drive backups:** Automatically maintains 5 validate-before-rotate local snapshots (`trackerhub_backup.json` + `_previous_1..4.json` + `before_restore.json` safety copy) with optional mirroring to an external SAF folder, plus optional **Google Drive** verified cloud backups (`Tracker Hub Backups`) with SHA-256 envelope checks, read-back verification, lineage conflict protection, and WorkManager sync. Backups preserve all counters, history, timestamps, excluded dates, **saved relations**, and **Overview preferences**.
- **Languages &amp; theming:** Instant **Swedish and English** language switching (System / Svenska / English) across the app and home widgets, System/Light/Dark themes, selectable accent colors, and Extra dark mode.

## Install

Download `Tracker-Hub-1.1-release.apk` and its matching `.sha256` checksum from this repository's **[Releases](https://github.com/Roinur/Tracker-hub/releases)** page. Open the APK on Android 8.0+ and allow installation if prompted, or install via ADB:

```sh
adb install -r Tracker-Hub-1.1-release.apk
```

## Build from source

Requires **JDK 21** and **Android SDK Platform 34**.

```sh
git clone https://github.com/Roinur/Tracker-hub.git
cd Tracker-hub
./gradlew :app:testReleaseUnitTest :app:assembleRelease
```

On Windows, use `.\gradlew.bat`.

### Development commands

```sh
# Run unit tests
./gradlew :app:testReleaseUnitTest

# Build debug APK
./gradlew :app:assembleDebug

# Build release APK (uses debug keystore locally unless signing env vars are set)
./gradlew :app:assembleRelease
```

For custom release signing in CI or locally, set `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` in your environment. Keep keystores and credentials outside the repository.

## Backups and privacy

- **Local-first privacy:** Counters, history, Overview metrics, settings, and local backups stay on your device with zero analytics or ads. Network access is only used to check GitHub's latest release tags for companion apps and, if you explicitly connect it, to sync verified backups to your own Google Drive (`drive.file` app-created folder scope only).
- **Read-only Health Connect:** Health metrics are requested only when you tap Connect, read locally on-device, and are never uploaded to third-party servers.
- **Verified backups &amp; atomic storage:** Counter state is written via `.tmp` → `.bak` → atomic rename. Local rolling backups validate every snapshot before rotating 5 versions, and Google Drive backups verify SHA-256 envelopes via read-back before promoting while keeping at least the previous verified version.

## Credits and source terms

Built by Roinur as the companion hub for the Roinur Tracker suite. Source code and project artwork remain under copyright; see [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
