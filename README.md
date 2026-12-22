# TeleVault

A native Android cloud gallery and file drive app built with **Kotlin**, **Jetpack Compose (Material 3)**, and **TDLib** (`io.github.tdlib-android:core` & `ktx`).

## Features

- **Bring Your Own Telegram API Keys:** First-launch onboarding with a step-by-step helper card and Chrome Custom Tab link to `https://my.telegram.org`, followed by phone number, verification code, and optional 2FA password sign-in.
- **Keystore-Backed Credential Storage:** `api_id`, `api_hash`, and session state are encrypted locally with AES-256-GCM using `AndroidKeyStore` (`android:allowBackup="false"`) and persist across restarts until you explicitly sign out.
- **Photos Tab:** Google Photos-style date-grouped photo & video timeline grid backed by a private Telegram channel (`[TeleVault:Photos]`), with pinch-to-zoom full-screen preview, Media3 ExoPlayer video playback, pull-to-refresh sync, and Save/Share/Delete actions.
- **Drive Tab:** Google Drive-style folder browser where each folder maps to its own private Telegram channel (`[TeleVault:Folder]`), supporting folder creation, file browsing, downloads, sharing via `FileProvider`, and deletion.
- **Original-Quality Uploads:** Floating `+` button supports picking multiple photos, videos, or documents and uploads via `TdApi.InputMessageDocument` (preserving original resolution & EXIF data) with a collapsible live progress queue bar.
- **Account & Full Sign-Out Wipe:** Profile card, indexed storage summary, toggle for **Upload as Original Document**, local thumbnail cache cleanup, and a **Sign Out** flow that calls `TdApi.LogOut()`, wipes encrypted API credentials, deletes TDLib session/cache files, clears Room tables, and returns to onboarding.

## Tech Stack

- **UI:** Jetpack Compose, Material 3 (Dynamic Color), Edge-to-Edge
- **Telegram Client:** `io.github.tdlib-android:core:0.1.6` & `io.github.tdlib-android:ktx:0.1.6` (TDLib 1.8.72)
- **Local Cache:** Room (`2.7.0`) + KSP
- **Images & Video:** Coil 3 (`3.1.0`), Media3 ExoPlayer (`1.6.1`)
- **Security:** `AndroidKeyStore` AES-256-GCM
- **Utilities:** AndroidX Browser (Custom Tabs), ExifInterface, DocumentFile

## Build Requirements

- JDK 17 (e.g., Eclipse Temurin 17)
- Android SDK 35 (`compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`)
- Android Studio Ladybug / Meerkat or newer

```bash
./gradlew :app:assembleDebug
```

## Releases

Prebuilt APK binaries are published under the repository's **GitHub Releases** tab.
