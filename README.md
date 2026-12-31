# Aether Files

**Files, handled with precision.**

Aether Files is a fast, local-first native Android file manager built with Kotlin, Jetpack Compose, Room, and Hilt. No accounts, no telemetry, and no background cloud uploads.

## Highlights

- **Clean File Browsing** — Single-pane on phones, adaptive dual-pane on tablets/foldables, list & grid layouts, breadcrumbs, multi-select, smart Paste FAB, thumbnails for images, videos, and PDFs, and load-on-scroll pagination across large folders.
- **Reliable Operations Engine** — Streaming copy/move with bounded memory (`.aetherpart` atomic publish), conflict resolution, pause/resume with byte-offset checkpoints, crash recovery, and an app-managed Recycle Bin with 30-day cleanup. Transfers always run at full speed (1 MB buffers, up to 4 parallel jobs) with no tuning knobs.
- **Intelligent Storage** — Background metadata index with instant global & in-folder search, Storage Analyzer (per-volume breakdown, folder drill-down, largest files, category shares), and a three-stage Duplicate Finder (size → partial hash → full SHA-256). Folders open instantly from memory or the index while the live listing refreshes, and long-press + drag selects many items in one swipe.
- **Productivity Tools** — Built-in PDF viewer & toolkit (AES-256 Lock/Unlock in-place or as a copy, Merge, Split, Rotate, Reorder, Images-to-PDF), multi-format Archive engine (ZIP/AES-256, 7Z, TAR/GZ/BZ2/XZ/ZST, and RAR 4/5 including encrypted and multi-part archives to open and extract, with Zip Slip & bomb protection), built-in Text/Code/Markdown/JSON editor, Image + EXIF viewer, a video & audio player (Media3: resumes long files, background audio with a media notification), and an APK viewer (version, compatibility, signer, permissions, install).
- **Opens Files From Other Apps** — Shows up in Android's "Open with" for every format above; shared videos and audio play straight from the sending app without being copied first.
- **Built-In Auto-Update** — Checks GitHub Releases (`update.json`), verifies APK SHA-256 before installing, and updates in one tap via Android's `PackageInstaller` (promptless on Android 12+ once unknown-app installs are permitted).

See [ARCHITECTURE.md](ARCHITECTURE.md) for the full module topology, API 26–37 compatibility matrix, and phased roadmap.

## Requirements & Setup

- **Android:** API 26 (Android 8.0) – API 37 (Android 17)
- **Toolchain:** JDK 21, Gradle 9.6.0 (wrapper included), Android SDK `platforms;android-37.2` & `build-tools;37.0.0`, NDK `28.2.13676358`, CMake `4.1.2`

On Windows (when using the local project toolchain):

```powershell
. .\tools\env.ps1
```

## Build & Test

```powershell
# Run JVM & Android unit tests + lint
.\gradlew.bat :core:model:test testDebugUnitTest lintDebug

# Build Debug APK (applicationId: app.aetherfiles.debug)
.\gradlew.bat assembleDebug

# Build Release APK (applicationId: app.aetherfiles)
.\gradlew.bat :app:assembleRelease
```

Install the release APK on a connected device via ADB:

```powershell
adb install -r --user 0 app\build\outputs\apk\release\app-release.apk
```

## Signing & Releases

Every push to `main` that changes app code runs `.github/workflows/ci.yml` followed by `.github/workflows/release.yml`:

1. Computes `versionName` (`<AETHER_VERSION_BASE>.<commitCount>`) and monotonically increasing `versionCode` (`100 + commitCount`).
2. Signs the release APK with the repository's release keystore and verifies the certificate with `apksigner`.
3. Publishes a GitHub Release (`v<version>`) containing the signed universal APK and `update.json` (with SHA-256 checksum and commit-based release notes).

### Repository Secrets (for CI Releases)

Add these four secrets under **Settings → Secrets and variables → Actions** in GitHub:

| Secret | Description |
|---|---|
| `AETHER_KEYSTORE_BASE64` | Base64-encoded `.jks` release keystore |
| `AETHER_KEYSTORE_PASSWORD` | Keystore password |
| `AETHER_KEY_ALIAS` | Signing key alias |
| `AETHER_KEY_PASSWORD` | Signing key password |

Optional repository variable: `AETHER_RELEASE_CERT_SHA256` (expected signing certificate SHA-256 fingerprint for extra verification).

For local signed builds, place a gitignored `key.properties` file in the project root:

```properties
storeFile=/path/to/aether-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Without `key.properties`, local release builds fall back to the Android debug key.

### In-App Updates

- On startup, Aether Files quietly checks GitHub Releases once. If a newer version exists, a compact **Update** card appears on Home.
- You can also check manually anytime under **Tools & Settings → Check for updates**.
- On Samsung phones, turn off **Settings → Security and privacy → Auto Blocker** while installing a self-update.

## Third-Party Code

RAR support uses the unmodified UnRAR 7.3.3 source by Alexander Roshal in `core/archive/src/main/cpp/unrar`, under its own license (`license.txt` there): it may be used freely to open and extract RAR archives, but not to create RAR archives or re-create the RAR compression algorithm. Aether Files only reads RAR.
