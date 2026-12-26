# Aether Files — Architecture & Engineering Decisions

**Tagline:** Files, handled with precision.  
**Application ID:** `app.aetherfiles`  
**Minimum SDK:** API 26 (Android 8.0)  
**Compile & Target SDK:** API 37 (Android 17)

---

## 1. Architectural Principles

1. **Strict Separation of Concerns**: UI composables and ViewModels never perform direct filesystem I/O. Every read/write goes through `:core:storage` (`StorageProvider`) and every mutating transfer/batch action goes through `:core:operations` (`FileOperationEngine`).
2. **Capability-Driven Universal Storage**: Providers never pretend every item has a physical filesystem path. References are typed (`StorageReference` with provider ID + opaque provider key/URI). Every provider reports `FileCapabilities` so UI and engine adapt cleanly to read-only roots, non-seekable SAF streams, or provider-native moves.
3. **Data Safety Above Speed**:
   - Bounded-memory streaming (`BufferedStreamCopier` with one reusable buffer per job: 1 MB in the engine, 256 KB copier default; never `readBytes()` on arbitrary files).
   - Temporary destination file + size verification + atomic publish when destination supports it.
   - Cross-volume/cross-provider moves delete the source **only** after verified destination publication.
   - Destructive actions always require explicit user confirmation and report partial failures accurately.
4. **Local-First & Privacy-First**: Zero mandatory accounts, zero background telemetry, zero automatic cloud uploads. External inputs (filenames, archives, URIs) are treated as untrusted.
5. **Adaptive by Default (API 37 Compliance)**: Full support for compact phones, landscape, split-screen, tablets, and foldables (`NavigationSuiteScaffold` bottom bar -> rail, plus dual-pane file browser on expanded widths).

---

## 2. Module Topology

```text
:app                 Application shell, MainActivity, adaptive navigation, FileProvider, Hilt root, signing
:core:model          Pure Kotlin JVM domain models & provider/engine interfaces (zero Android UI deps)
:core:designsystem   Aether Warm Graphite theme, typography, spacing, geometric brand icon, shared components
:core:database       Room database (operation journals, favorites, recents, SAF grants) & DataStore prefs
:core:storage        StorageRegistry, LocalStorageProvider, SafStorageProvider, MediaStoreStorageProvider,
                     PermissionCoordinator
:core:operations     BufferedStreamCopier, FileOperationEngine, conflict resolver, LocalSearchEngine,
                     RecycleBinManager, ToolJobRunner, TransferForegroundService (dataSync)
:core:indexing       Room file index, IndexedSearch, DuplicateFinder
:core:archive        Archive engine (Zip4j, Commons Compress, XZ, Zstd-JNI)
:core:pdf            PdfBox-Android tools
:core:nearby         Phone-to-phone transfer (Wi-Fi Direct / LAN, TLS, NFC tap to pair)
:feature:home        Dashboard (storage overview, quick actions, categories, recents, favorites, active transfers)
:feature:browser     Single & adaptive dual-pane file manager, breadcrumbs, sort/filter, multi-select, dialogs
:feature:transfers   Active transfer progress monitor & Room-backed operation history
:feature:search      Cancellable multi-provider search with extension/category/size/date filters & history
:feature:settings    Tools hub, storage permissions & SAF grant manager, app preferences
:feature:storage     Storage analyzer & duplicate finder screens
:feature:viewer      PDF, archive, text and image viewers
```

### Planned Module Extensions (Phases 2–6)
- Phase 2: `:core:operations` persistent queue worker, pause/resume checkpoints, SHA-256 verification, recycle bin provider.
- Phase 3: `:core:indexing` Room metadata index, duplicate pipeline (size -> partial hash -> SHA-256), storage analyzer (`:feature:storage`).
- Phase 4: `:core:archive` (Zip4j / Commons Compress with Zip Slip & bomb guards), `:core:pdf` (PdfRenderer / PDFBox-Android page-based pipeline).
- Phase 5: `:storage:smb`, `:storage:sftp`, `:storage:webdav`, `:core:transfer` (local Wi-Fi authenticated server & Nearby Connections).
- Phase 6: `:storage:vault` (Android Keystore + AES-256-GCM + BiometricPrompt), `:core:sync` (folder compare, incremental backup manifests).

---

## 3. Android API 26–37 Compatibility Matrix

| Android Version | API | Storage & Permissions | Background & Execution | UI & Platform Behavior | Aether Files Strategy |
|---|---|---|---|---|---|
| Android 8.0–9 | 26–28 | Legacy `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` | Standard background limits | Edge-to-edge optional | Runtime storage permission flow; direct `LocalStorageProvider` + `MediaStore` + SAF. |
| Android 10 | 29 | Scoped Storage introduced (`requestLegacyExternalStorage` compat) | Background activity restrictions | Gesture navigation | `LocalStorageProvider` when permitted; SAF tree grants for user-chosen folders & SD cards. |
| Android 11–12L | 30–32 | Scoped Storage enforced; `MANAGE_EXTERNAL_STORAGE` special app access; `MediaStore.createTrashRequest` | Foreground service types introduced | Large-screen taskbars | Optional `MANAGE_EXTERNAL_STORAGE` with clear rationale. **Core app remains fully usable without it** via SAF + `MediaStoreStorageProvider`. |
| Android 13 | 33 | Granular media permissions (`READ_MEDIA_IMAGES`, `VIDEO`, `AUDIO`); `POST_NOTIFICATIONS` | Foreground service notification visibility | Predictive back opt-in | Request granular media permissions for MediaStore browsing; optional notification permission for transfer alerts. |
| Android 14 | 34 | Selected Photos Access (`READ_MEDIA_VISUAL_USER_SELECTED`) | User-initiated data transfer jobs (`JOB_TYPE_USER_INITIATED`) | Strict foreground service types | Handle partial media grants gracefully; transfers, Recycle Bin jobs and PDF/archive tools keep the process alive with a `dataSync` foreground service (`TransferForegroundService`) started while work runs. |
| Android 15 | 35 | 16 KB ELF page-size alignment for native libs | 6-hour `dataSync` FGS cap | Mandatory edge-to-edge | `enableEdgeToEdge()`, WindowInsets padding everywhere, zero unaligned native binaries; on the `dataSync` timeout (`Service.onTimeout`) transfers pause, resumable from where they stopped. |
| Android 16–17 | 36–37 | Local-network runtime permission (`ACCESS_LOCAL_NETWORK` / LAN access gating for SMB/SFTP/Wi-Fi server) | Strict background job quotas | Mandatory adaptive resizability & orientation flexibility on large screens (`sw >= 600dp`) | No fixed portrait lock; `NavigationSuiteScaffold` + adaptive dual-pane browser; LAN permission gating built into Phase 5 network layer. |
| Android 18 Beta | 38 (preview) | Forward-compatibility testing only | Forward-compatibility testing only | Forward-compatibility testing only | Never shipped as production `compileSdk`/`targetSdk` until stable. |

---

## 4. Key Technical Decisions

### 4.1 Toolchain & Build
- **Gradle 9.6.0 + AGP 9.5.3 + Kotlin 2.4.21 + KSP 2.3.16 + Hilt 2.61 + Room 2.8.5**: Verified stable combination targeting JVM 21 bytecode (`minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`).
- **Release Signing & CI**: Mirrors Nearvolt — local `key.properties` or CI `AETHER_KEYSTORE*` environment variables with automatic debug-signing fallback locally. `.github/workflows/ci.yml` verifies unit tests, lint, and debug build; `.github/workflows/release.yml` versions builds from commit count, verifies release certificate SHA-256 via `apksigner`, generates `update.json`, and creates GitHub Releases.

### 4.2 Aether Warm Graphite Design System
- Grounded mid-tone neutral palette (`#D9DCD6` canvas, `#E7E9E3` primary surface, `#CED3CC` secondary surface, `#ECEDE8` elevated surface, `#252D29` primary ink, `#68716B` muted ink, `#396D63` forest-slate accent, `#B58A54` warm ochre accent, `#B85D57` terracotta destructive, `#BFC6BE` crisp hairline borders).
- 8 dp spacing foundation, 12–16 dp control corners, 16–22 dp card corners, subtle tonal hierarchy instead of pure white/black or heavy shadows.

### 4.3 File Operation Engine Safety Sequence
1. Inspect source & destination providers and query `FileCapabilities`.
2. Reject invalid operations (e.g., copying/moving a directory into itself or any descendant).
3. Detect filename collisions and apply conflict policy (`REPLACE`, `SKIP`, `KEEP_BOTH`, `RENAME`).
4. Persist an `OperationRecordEntity` in Room (`QUEUED` -> `RUNNING`).
5. Execute optimal strategy:
   - Same-provider move -> provider-native move that never overwrites an existing target.
   - Copy or cross-volume move -> `BufferedStreamCopier` streaming into a temporary `.aetherpart` file or document, verifying the written byte count, then publishing under the target name without overwriting anything (only an explicit Replace swaps the old file, and only after the new copy is verified).
6. For cross-volume/cross-provider moves, delete each source file **only** after its copy is verified, and a source folder only once it is empty (files added during the move are kept).
7. Update Room journal (`COMPLETED`, `PARTIAL_FAILURE`, `FAILED`, or `CANCELLED`) with per-item outcomes and clean up any leftover temporary file on failure/cancellation.

---

## 5. Phased Implementation Checklist

### Phase 1 — Working Foundation (Completed)
- [x] Multi-module Gradle 9.6.0 / AGP 9.5.3 setup targeting API 26–37 (compileSdk 37.2, targetSdk 37)
- [x] Aether Warm Graphite design system & geometric brand identity
- [x] Universal Storage Engine (`LocalStorageProvider`, `SafStorageProvider`, `MediaStoreStorageProvider`, `PermissionCoordinator`)
- [x] Room database foundation (`OperationRecord`, `OperationItem`, `Favorite`, `RecentAccess`, `SafGrant`) & DataStore preferences
- [x] File Operation Engine (`BufferedStreamCopier`, create, rename, copy, cut/paste, move, safe delete, conflict resolution, search)
- [x] Premium Home screen, single + adaptive dual-pane Browse screen, Transfers screen, Search screen, Tools & Settings screen
- [x] GitHub Actions CI & Release workflows (`.github/workflows/ci.yml`, `.github/workflows/release.yml`)
- [x] Unit tests for storage, operation engine, search, and ViewModels + verified Gradle test, lint, debug, and release builds

### Phase 2 — Reliable Operation Engine (Completed)
- [x] Room schema v2 with `Migration(1, 2)`, persistent operation & item journals, priority queue, and fixed full-speed defaults (1 MB buffer, 4 parallel jobs, no user tuning)
- [x] Cooperative pause/resume with seekable local byte-offset resumption (source fingerprint validated) and safe file-level restart on non-seekable providers
- [x] Startup crash/process-death recovery (`FileOperationEngine.recoverInterruptedOperations()`) & retry for failed/cancelled jobs
- [x] Incremental streaming SHA-256 / SHA-512 checksum verification (`ChecksumCalculator`) during transfers and on-demand in File Properties
- [x] App-managed Recycle Bin (`RecycleBinManager`, Room `TrashDao`, restore to original or alternative folder, permanent delete, retention policy + WorkManager `TrashCleanupWorker`)
- [x] Throttled Android transfer progress & completion notifications (`AndroidTransferNotificationSink`)

### Phase 3 — Intelligent Storage (Completed)
- [x] `:core:indexing` metadata index (Room `file_index`, DB v3): background full scan when missing or older than 6 h, shallow re-sync of every local folder the user opens, recursive folder totals stored per row. Name search uses substring `LIKE` (same semantics as live search) instead of FTS tokens; global and in-folder search use the index and fall back to a live scan until it is ready.
- [x] Storage Analyzer (Tools): per-volume usage, folder-size drill-down, largest files, usage by type; delete goes to the Recycle Bin.
- [x] Duplicate finder (Tools): size match from the index → head/tail 64 KB hash → full SHA-256; files ≥ 100 KB; oldest copy kept, extras pre-selected and moved to the Recycle Bin.
- [x] Storage Analyzer "By type" opens each category's files (largest first) straight from the index.

### Phase 4 — Productivity Tools (Completed)
- [x] `:core:archive` — Multi-format archive engine (ZIP/ZIP64/AES-256 via Zip4j; 7Z/TAR/TAR.GZ/TAR.BZ2/TAR.XZ/TAR.ZST/GZIP/BZIP2/XZ/ZSTD via Commons Compress, XZ & Zstd-JNI) with canonical Zip Slip containment and archive bomb guards (entry count, expansion ratio, and a free-space reserve that stops extraction before the storage fills).
- [x] `:core:pdf` — Streamed, temp-file-backed PdfBox-Android toolkit: AES-256 Lock & Unlock (atomic in-place replace or collision-safe copy), Merge PDFs, Split/Extract pages, Rotate, Reorder, and Images-to-PDF.
- [x] `:feature:viewer` — Clean built-in viewers for PDFs (`PdfRenderer` + zoom + Lock/Unlock + page tools), Archives (entry inspection + Extract here / to folder + password prompt), Text/Code/Markdown/JSON (pretty JSON, inline find, bounded read, edit & atomic save), and Images (zoom + EXIF metadata). Contextually integrated across Browser menus and file open routing.

**PDF Lock / Unlock (replaces the Nearvolt app's PDF tool).** Nearvolt uses Rust `lopdf` with AES-256 (V5), the same user/owner password, all permissions and encrypted metadata, always writing a new `name-locked.pdf` / `name-unlocked.pdf` via `.part` + rename. Keep that crypto profile, but improve on it:
- Kotlin implementation with PdfBox-Android (`StandardProtectionPolicy`, AES-256) in `:core:pdf`, streamed from disk (no 200 MB in-memory limit), run through the app-wide `ToolJobRunner` so it finishes even if the screen closes.
- Contextual, not a separate tool screen: a PDF's item menu / selection bar shows **Lock** (password + confirm) or **Unlock** (password), based on detected encryption state.
- Unlock asks once: **Unlock this file** (atomic in-place replace via temp file + rename) or **Save unlocked copy** (next to the original, collision-safe `name (unlocked).pdf`). Lock offers the same choice.
- Wrong password and owner-password-only PDFs get clear, specific errors.

### Phase 5 — Connectivity (In progress)
- [ ] SMB 2/3, SFTP, WebDAV providers with encrypted credential storage
- [x] Nearby phone-to-phone transfer (Nearvolt replacement, shipped as `:core:nearby`, see below)
- [ ] Android 17 local-network permission integration & USB OTG storage support

**Nearby transfer (replaces the Nearvolt app; USB cable transfer intentionally excluded).** Port Nearvolt's proven design from its Rust engine to Kotlin in `:core:transfer`:
- Links: Wi-Fi Direct first (receiver creates a `DIRECT-AF-xxxx` group with a random passphrase, prefers 5 GHz; sender joins silently with `WifiP2pConfig.Builder`, no system popup), LAN TCP fallback when both are on the same Wi-Fi.
- Pairing: receiver shows a QR ticket (version, cert fingerprint, one-time secret, addresses, device name, group SSID/passphrase/frequency); sender scans with the Google Play code scanner (no camera permission). NFC tap ticket optional.
- Security: TLS 1.3 with a per-device self-signed certificate pinned by the fingerprint in the ticket, plus the one-time secret in the hello handshake.
- Protocol: length-prefixed JSON control stream (hello / offer / accept / progress / cancel / complete) plus parallel data streams; chunks up to 8 MiB, each with a hash, re-requested on mismatch (max 3 retries).
- Resume: receiver writes `.part` files with a checkpointed range journal; reconnect with backoff and resend only missing ranges.
- Runtime: foreground service type `connectedDevice`, partial wake lock and low-latency Wi-Fi lock; progress lives in the existing Transfers screen.
- Integration: **Send to nearby device** in file/folder selection and item menus; **Receive** in the drawer; received files land in `Download/Aether Files` with an "Open folder" action.
- Permissions (`NEARBY_WIFI_DEVICES` with `neverForLocation`, `ACCESS_FINE_LOCATION` maxSdk 32, `POST_NOTIFICATIONS`) are requested only when the user first sends or receives, and never re-prompted automatically.

### Phase 6 — Security & Automation (Planned)
- [ ] AES-256-GCM + Android Keystore + BiometricPrompt Secure Vault
- [ ] Folder comparison, incremental backups, sync manifests & scheduled rules
