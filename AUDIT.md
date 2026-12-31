# Aether Files — Testing-Phase Audit

Status: **Code audit done and every finding fixed in code** (see Section 6). On your instruction ("fix all the issues … commit and push") fixes were made directly instead of waiting for approval per finding. Nothing was run on a device; every fix has a manual test for you.
Started: 2026-12-26.

## 0. How to read this file

| Word | Meaning |
|---|---|
| **CONFIRMED** | I reproduced it by running the app or a test. Output is recorded. |
| **CODE-PROVEN** | The code path clearly shows it. Not yet run. |
| **SUSPECTED** | Looks likely from the code. The named test would prove or disprove it. |
| **LEAD** | Something I noticed while mapping. It is not a finding yet and has no severity. It is checked in Step 3. |

Severity (used from Step 3 on): **Critical** = data loss or security hole. **High** = crash, freeze, wrong result the user relies on. **Medium** = wrong or confusing behaviour with a workaround. **Low** = cosmetic or minor.

### Baseline being audited

- Commit **`58fa492`** (2026-12-26) "Consistent file tools, reliable in-place PDF edits, per-file Nearby progress", pushed to `origin/main`. Working tree is clean apart from this file. All line numbers in this file refer to `58fa492` (spot-checked after the commit).

### Decisions from you (2026-12-26)

| Topic | Decision | Effect on the audit |
|---|---|---|
| Testing | **Code review only. You run all tests by hand.** | I do not run the app or tests on a device. Findings are **CODE-PROVEN** or **SUSPECTED**, never CONFIRMED. Each finding comes with a manual test case (setup, steps, expected result) for you to run. |
| Store | Today: GitHub Releases only (sideload). Later: Google Play and Samsung Galaxy Store. | Store-rule issues are reported as "blocks a future Play / Galaxy Store release", not as current blockers. Policies will be checked against official pages, not memory. |
| Device | If ever needed: debug build only (separate app id) and generated data only in `/sdcard/AetherAuditTestData/`. | Not used for now, because testing is manual. |
| Emulator / API 26 | Not installed. | API 26 behaviour is judged from code and official docs; manual test cases provided. |
| Scope | File manager **plus Nearby transfer**. The **self-updater is out of scope.** | `AppUpdater.kt`, `UpdateReceiver`, `UpdatedReceiver` only reviewed where they touch in-scope code (for example the "busy" check). Lead L16 is limited to `MANAGE_EXTERNAL_STORAGE` and store rules. |

### Environment available to me (checked, not assumed)

| Item | What is there | Consequence |
|---|---|---|
| JDK | Temurin **25.0.5** on PATH (`JAVA_HOME`) | Project targets JVM 21 bytecode; README asks for JDK 21. Whether JDK 25 builds it is checked in Step 2. |
| Android SDK | `C:\Android\Sdk`, platforms `android-34`, `android-37.0`, `android-37.2`; NDK `28.2.13676358` | compileSdk 37.2 is present. |
| Rust | `.toolchain\` has `cargo`, `rustup`, `llvm-mingw` | Needed for `:core:nearby` native build. |
| Device | **Samsung Galaxy S25 Ultra (SM-S938B), Android 17 / API 37**, wireless ADB. Release app `app.aetherfiles` already installed. A second Android user (id 150, likely Secure Folder) exists. | Looks like a personal phone with real files. **No destructive tests will run on it** without your written OK (Rule 7). |
| Emulator | Not installed. No system images. | **API 26 cannot be tested** right now. API 37 only on the S25. |
| SD card / USB OTG / HDD / 5 TB drive | Unknown / not available to me | Removable-storage and real 5 TB tests need you (manual test cases will be given). |

---

## 1. Map

### 1.1 Modules

18 Gradle modules (`settings.gradle.kts:25-41`). "Main" and "test" are lines of Kotlin/Rust.

| Module | What it does | Main code | Tests | Key files |
|---|---|---|---|---|
| `:app` | App shell: `Application`, `MainActivity`, hand-written navigation, first-run access prompt, crash recorder, self-updater, FileProvider | 1,236 | 24 (instrumented, 1 file) | `AetherApplication.kt`, `MainActivity.kt`, `AetherAppRoot.kt`, `AppNavigationViewModel.kt`, `update/AppUpdater.kt` |
| `:core:model` | Pure Kotlin models and interfaces: `StorageProvider`, `FileEntry`, operations, `AtomicFileWriter`, `FileChangeNotifier`, formatters | 744 | 278 | `StorageProvider.kt`, `OperationModels.kt`, `AtomicFileWriter.kt`, `FileChanges.kt`, `FileFormatters.kt` |
| `:core:designsystem` | Theme, colours, typography, shared Compose components, thumbnails (with bitmap cache, PDF first-page and video-frame thumbnails) | 2,018 | **0** | `AetherFileThumbnail.kt`, `AetherComponents.kt` |
| `:core:database` | Room DB (7 tables, version 4, 3 migrations), DAOs, DataStore preferences | 879 | 128 | `AetherDatabase.kt`, `Daos.kt`, `FileIndexDao.kt`, `Entities.kt`, `AppPreferencesRepository.kt` |
| `:core:storage` | `StorageRegistry`, `LocalStorageProvider`, `SafStorageProvider`, `MediaStoreStorageProvider`, `PermissionCoordinator`, favorites and recents | 1,477 | 120 (Local only) | all |
| `:core:operations` | `FileOperationEngine` (queue, copy/move/delete/rename/create, pause/resume/retry, recovery), `BufferedStreamCopier`, `ChecksumCalculator`, `RecycleBinManager`, `TrashCleanupWorker`, notifications, live search | 2,944 | 871 | `FileOperationEngine.kt` (1,800 lines), `RecycleBinManager.kt`, `OperationJournalStore.kt` |
| `:core:indexing` | File index (full scan + folder re-sync), indexed search, Storage Analyzer queries, Duplicate Finder | 763 | 95 (helpers only) | `FileIndexer.kt`, `DuplicateFinder.kt`, `IndexedSearch.kt`, `StorageAnalyzer.kt` |
| `:core:archive` | ZIP (Zip4j, AES), 7Z/TAR/GZ/BZ2/XZ/ZST (Commons Compress), RAR 4/5 read-only (UnRAR 7.3.3 over JNI), zip-slip and bomb guards | 820 | 256 | `ArchiveEngine.kt` |
| `:core:pdf` | PdfBox-Android: inspect, lock, unlock, decrypt-for-view, merge, split, rotate, reorder, images-to-PDF | 573 | 130 (page-range parser, trailer inspector only) | `PdfEngine.kt`, `PdfTrailerInspector.kt` |
| `:core:nearby` | Phone-to-phone transfer: Rust engine via JNI, Wi-Fi Direct, QR and NFC pairing, foreground service | 1,988 (incl. 651 Rust) | 213 (state reducer) | `NearbyController.kt`, `NearbyService.kt`, `TapToPair.kt`, `WifiDirectLink.kt`, `rust/src/lib.rs` |
| `:feature:home` | Dashboard: storage cards, media shortcuts, favorites, recents, active transfers, update card | 433 | **0** | `HomeScreen.kt`, `HomeViewModel.kt` |
| `:feature:browser` | Single/dual-pane browser, selection, menus, dialogs, paste, PDF/archive tools from menus | 2,713 | 285 | `BrowserScreen.kt`, `BrowserViewModel.kt`, `BrowserDialogs.kt`, `FileToolRules.kt` (new), `DragToSelect.kt` |
| `:feature:transfers` | Transfers list (active + history), Recycle Bin screen, recycle progress overlay, Nearby section | 1,623 | **0** | `TransfersScreen.kt`, `RecycleBinScreen.kt`, `RecycleBinViewModel.kt`, `nearby/NearbySection.kt` |
| `:feature:search` | Global search (index first, live scan fallback), category chips, recent searches | 319 | **0** | `SearchScreen.kt`, `SearchViewModel.kt` |
| `:feature:settings` | Tools & Settings: permissions, SAF grants, preferences, update check, tool shortcuts | 363 | **0** | `ToolsAndSettingsScreen.kt`, `SettingsViewModel.kt` |
| `:feature:storage` | Storage Analyzer and Duplicates screens | 899 | **0** | `StorageAnalyzerViewModel.kt`, `DuplicatesViewModel.kt` |
| `:feature:viewer` | PDF, archive, text/code/JSON/Markdown and image viewers | 1,971 | 85 (text sniffing only) | `PdfViewerViewModel.kt`, `ArchiveViewerViewModel.kt`, `TextViewerViewModel.kt`, `ImageViewerScreen.kt` |

### 1.2 Screens and navigation

Navigation is a hand-written back stack (`AetherAppRoot.kt:149-171`), held in `remember` (not saved across process death). Rotation does not recreate the activity because `MainActivity` handles `orientation|screenSize|...` itself (`AndroidManifest.xml:46`).

| Route | Screen | ViewModel | Opened from |
|---|---|---|---|
| HOME | `HomeScreen` | `HomeViewModel` | Start, bottom bar, drawer |
| BROWSE | `BrowserScreen` (dual pane when width is Expanded) | `BrowserViewModel` | Bottom bar, drawer locations, Home cards, Search, Archive viewer "open folder", Transfers "open folder" |
| TRANSFERS | `TransfersScreen` (+ Nearby section) | `TransfersViewModel`, `NearbyViewModel` | Bottom bar, drawer, Home, Browser "Send" |
| TOOLS | `ToolsAndSettingsScreen` | `SettingsViewModel` | Bottom bar, drawer |
| SEARCH (full screen) | `SearchScreen` | `SearchViewModel` | Drawer, Tools |
| RECYCLE_BIN (full screen) | `RecycleBinScreen` | `RecycleBinViewModel` | Drawer, Tools |
| STORAGE_ANALYZER (full screen) | `StorageAnalyzerScreen` | `StorageAnalyzerViewModel` | Tools |
| DUPLICATES (full screen) | `DuplicatesScreen` | `DuplicatesViewModel` | Tools |
| VIEWER (full screen) | `PdfViewerScreen` / `ArchiveViewerScreen` / `TextViewerScreen` / `ImageViewerScreen`, chosen by `ViewerRouter.classify` | matching ViewModel | Any "open file" |
| (overlay) | `RecycleProgressOverlay` | `RecycleProgressViewModel` | Always on top |
| (dialog) | First-run "Allow access" | `AppNavigationViewModel` | First launch without access |
| (external) | System chooser via FileProvider | — | Files with no built-in viewer |

### 1.3 Background work and long-running jobs

| Job | Where it runs | What keeps it alive | Started by |
|---|---|---|---|
| File operations (copy, move, delete, trash, rename, create) | `FileOperationEngine.engineScope` — a plain singleton `CoroutineScope` on `Dispatchers.IO` (`FileOperationEngine.kt:106-110`), up to 4 at once (`:1794`) | **Only the app process.** No foreground service, WorkManager job or user-initiated job found (search for `Service(`, `startForeground`, `Worker`, `JobScheduler` in all Kotlin). An "ongoing" notification is posted but not tied to a service (`AndroidTransferNotificationSink.kt:43-53`). | Browser, Duplicates, Analyzer |
| Crash / process-death recovery | `AetherApplication.appScope` (`AetherApplication.kt:32-34`) | Process | App start |
| PDF decrypted-view cache wipe | `AetherApplication.appScope` (`:36`) | Process | App start |
| Recycle Bin retention purge | `TrashCleanupWorker`, WorkManager periodic, 1 day, `KEEP` (`TrashCleanupWorker.kt:43-51`) | WorkManager | App start |
| Recycle Bin restore / delete forever / empty | `RecycleBinViewModel` with `NonCancellable` (`RecycleBinViewModel.kt:94,111,120`) | Process | Recycle Bin screen |
| Move to Recycle Bin | Engine `Trash` operation calls `RecycleBinManager.moveToTrash` (`FileOperationEngine.kt:418`) | Process | Browser, Duplicates, Analyzer |
| Index full scan | `FileIndexer.scope` singleton (`FileIndexer.kt:58-63`); runs when index is empty or older than 6 h (`:86-94`, `:425`) | Process | `MainActivity.onResume` (`MainActivity.kt:49`), Duplicates, Analyzer, "Rescan" |
| Index folder re-sync | `FileIndexer.syncRequestedFolders` loop (`:134-145`) | Process | Opening a folder; every `FileChangeNotifier` event for local folders (`:75-81`) |
| Duplicate scan | `DuplicateFinder.scan` flow collected in `DuplicatesViewModel` (`:88`) | ViewModel (screen) | Duplicates screen |
| PDF tools (lock, unlock, merge, split, rotate, reorder, images to PDF) | Called directly from `BrowserViewModel` (`:705-728`, `:855`, `:891`) and `PdfViewerViewModel` (`:93-173`) | ViewModel (screen) — **not** `FileOperationEngine` | Browser menus, PDF viewer |
| Archive compress / extract | Called directly from `BrowserViewModel` (`:757`, `:794`) and `ArchiveViewerViewModel` (`:90`) | ViewModel (screen) | Browser menus, Archive viewer |
| Text save | `TextViewerViewModel` via `AtomicFileWriter` (`:122`) | ViewModel | Text viewer |
| Update check / download / install | `AppUpdater.scope` singleton (`AppUpdater.kt:58`) | Process | `MainActivity.onCreate` (silent), Settings |
| Nearby send / receive | `NearbyController.scope` + native engine; `NearbyService` foreground service type `connectedDevice`, partial wake lock, Wi-Fi lock (`NearbyService.kt:25-74`) | Foreground service | Transfers, Browser "Send" |
| NFC tap-to-pair | `TapTicketService` (exported HCE service, `requireDeviceUnlock="false"`) | System NFC | While receiving |
| Update receivers | `UpdateReceiver` (not exported), `UpdatedReceiver` (`MY_PACKAGE_REPLACED`) | System | Package installer |

### 1.4 Stored data

**Room database** `aether_files.db`, version 4 (`AetherDatabase.kt:47`), schemas 1–4 committed in `core/database/schemas/`. Migrations: `1→2` (adds journal columns, creates `trash_items`), `2→3` (creates `file_index`), `3→4` (adds `syncedMtimeMs`, replaces all `file_index` indexes). No `fallbackToDestructiveMigration` (`DatabaseModule.kt:30-36`).

| Table | Purpose | Key / indexes | Written by | Read by |
|---|---|---|---|---|
| `operation_records` | One row per operation (status, totals, destination, conflict policy) | PK `id`; no other index | `RoomOperationJournalStore` | Transfers, recovery, history |
| `operation_items` | One row per file in an operation (bytes done, temp file, source fingerprint, checksum) | PK `rowId`; index `operationId`; FK cascade | Engine | Resume, retry, temp cleanup |
| `trash_items` | Recycle Bin entries (original location, trashed path, expiry) | PK `id` | `RecycleBinManager` | Recycle Bin screen, drawer badge, worker |
| `favorites` | Favorite files and folders | PK `stableKey` | `StorageRegistry` | Home, Browser, Settings |
| `recent_access` | Recently opened files (pruned to 60) | PK `stableKey` | `StorageRegistry` | Home |
| `saf_grants` | Persisted SAF tree grants | PK `treeUri` | `SafStorageProvider` | Settings, locations |
| `file_index` | One row per local file/folder, folder rows hold recursive size and item count | PK `path`; 5 compound indexes (`FileIndexEntity.kt:14-20`) | `FileIndexer` | Search, Browser (fast open), Analyzer, Duplicates, `LocalStorageProvider` (child counts) |

**DataStore** `aether_preferences`: view mode, show hidden, sort, folders-first, recent searches (max 5), saved folder filters, "storage access prompted" (`AppPreferencesRepository.kt:22-31`).
**SharedPreferences** `aether_updater` (`AppUpdater.kt:505-506`).

**Files the app creates**

| Path | What | Created by |
|---|---|---|
| `<volume root>/.AetherTrash/` | Recycle Bin contents, one per volume | `RecycleBinManager` / `AndroidTrashRootProvider` |
| `.<name>.<nanotime>.aetherpart` next to target | Temp output for "atomic" writes | `AtomicFileWriter`, engine local copies |
| `*.nvpart` in `Download/Aether Files` | Partial nearby-received files | Nearby engine |
| `files/nearby-journals/` | Nearby resume journals | `NearbyController.kt:376` |
| `cache/pdf_view/` | Decrypted PDF copies for viewing | `PdfEngine` |
| `cache/` (PdfBox temp) | PdfBox scratch files (`setupTempFileOnly`) | `PdfEngine.kt:64-65` |
| `cache/updates/` | Downloaded update APKs | `AppUpdater` |
| `no_backup/diagnostics.log` | Crashes and failed operations (newest 200, shared only from Settings) | `DiagnosticsLog`, `AetherApplication.installCrashRecorder` |
| `shared_prefs/app_lock.xml` | App Lock apps, rules, allowances, strict-mode changes, counting position | `AppLockStore` |

### 1.5 Main data flows (as the code describes them; correctness not yet verified)

1. **Browse a folder.** `BrowserViewModel` shows the in-memory listing cache (40 folders) or index rows first (`:349`), then lists the folder live through `StorageRegistry → provider.listChildren`, then asks the indexer to re-sync that folder (`:387`).
2. **Copy / move.** Browser puts items on the engine clipboard. Paste calls `engine.enqueue(Copy|Move)`. The engine writes a journal row, checks "not into itself", resolves name conflicts (may ask the user through `pendingConflict`), then either does a native move (same volume) or streams the file. Local destinations stream into a `.aetherpart` file and rename it into place; SAF/MediaStore destinations are written directly to the final file. For moves, the source is deleted after the copy is verified. Progress goes to `activeOperations`, the notification and Room. When done, the engine reports changed folders to `FileChangeNotifier`.
3. **Pause / resume / retry / recovery.** Pause sets a flag; the job saves bytes done and a source fingerprint (`size:mtime`, `FileOperationEngine.kt:1513`). Resume re-reads the journal and, for local-to-local, continues from the temp file length. At app start, any `QUEUED`/`RUNNING` record becomes `PAUSED` (copy/move) or `FAILED` (others).
4. **Delete.** Browser "Delete" enqueues `Trash` (moves to `.AetherTrash` on the same volume, or copies across volumes). Permanent delete exists as `FileOperation.Delete`.
5. **Recycle Bin.** Restore, delete forever and empty run directly in `RecycleBinViewModel`. The daily worker purges expired items.
6. **Index.** Full scan walks every local root with one stat per entry, writes rows in batches of 2,000, and stores folder totals. Folder re-sync compares a folder's mtime to its stored `syncedMtimeMs` and only re-lists changed folders. Before showing index rows, `withoutVanished` drops rows whose file no longer exists.
7. **Search.** Global and in-folder search use `IndexedSearch` (`LIKE '%text%'`, up to 500 rows) when the index is ready, otherwise `LocalSearchEngine` live scan (max depth 10, max 500 results).
8. **Storage Analyzer.** Reads volumes, folder children by size, largest files and category usage from the index. Delete goes to the Recycle Bin through the engine.
9. **Duplicates.** Equal sizes from the index (≥ 100 KB), then SHA-256 of first+last 64 KB, then full SHA-256. Hard links are collapsed by file key. Oldest copy listed first. "Delete" enqueues `Trash` for the selected files.
10. **PDF tools.** ViewModel calls `PdfEngine` with a `java.io.File`. Output goes through `AtomicFileWriter` (in place) or a new sibling file (copy).
11. **Archives.** ViewModel calls `ArchiveEngine.compressToZip` / `extract` / `inspect` with `java.io.File`.
12. **Text edit.** `TextViewerViewModel` reads up to 2 MB and saves through `AtomicFileWriter`.
13. **Open / share externally.** `StorageRegistry.resolveShareableUri` gives a FileProvider or content URI; `ACTION_VIEW` with read grant.
14. **Nearby.** Browser "Send" or Transfers "Receive" goes to `NearbyController`, then the Rust engine over Wi-Fi Direct or LAN. Received files land in `Download/Aether Files`.
15. **App update.** Fetch `update.json` from GitHub, pick ABI APK, download to cache, check SHA-256 and signing certificate, install through `PackageInstaller`. Refuses while engine or Recycle Bin work or Nearby is active (`AppUpdater.kt:185-188`).

---

## 2. Action inventory (current rules, taken from the code)

"Shown when" is what the code does today, not what it should do. Compare against your proposed rules in Step 3. Line numbers are in `feature/browser/src/main/kotlin/.../BrowserScreen.kt` unless stated.

### 2.1 Browser — item menu (list view, "⋮" on a row, `:1140-1199`)

| Action | Shown when (today) |
|---|---|
| Copy | Always |
| Cut / Move | `capabilities.canDelete` |
| Send to nearby device | Item has a real file path |
| Rename | `capabilities.canRename` |
| Share | Item is not a folder |
| Extract / Compress to ZIP / Lock PDF / Unlock PDF / Create PDF | `fileToolsFor(listOf(item))` (`FileToolRules.kt:24-48`) |
| Add / Remove Favorite | Always (label follows current state) |
| Properties | Always |
| Delete | `capabilities.canDelete` |

Grid view tiles (`:1205-1211`) take only click and long-press; no item menu found there yet.

### 2.2 Browser — selection bar (`:726-825`)

| Action | Shown when (today) |
|---|---|
| Copy (or "Copy to other pane" in dual pane) | **Always** |
| Move (or "Move to other pane") | **Always** |
| Send to nearby device | All selected have a real file path |
| Delete | **Always** |
| Select All | Always |
| Rename | Exactly 1 selected and `canRename` |
| Share | No folder selected |
| File tools | `fileToolsFor(selected)` |
| Add / Remove Favorite | Exactly 1 selected |
| Properties | Exactly 1 selected |

### 2.3 Browser — floating button (`:215-291`)

| Action | Shown when (today) |
|---|---|
| Paste (n) / Move Here (n) | Clipboard not empty **and** current folder `canCreateChild` |
| New folder (small button next to Paste) | Clipboard not empty and `canCreateChild` |
| Cancel clipboard | Clipboard not empty |
| New Folder, New File (menu under "+") | Clipboard empty — **no `canCreateChild` check seen** |

### 2.4 File tools rule (`FileToolRules.kt:24-48`)

- Nothing if the selection is empty or any item lacks a real file path.
- All archives: **Extract** only. Some archives mixed with others: nothing.
- No archives: **Compress to ZIP** (folders allowed).
- Exactly 1 PDF: **Lock** if known unlocked, **Unlock** if known locked, nothing if unknown/unreadable.
- 2+ PDFs, all known unlocked: **Merge PDFs**. Any locked or unknown: no Merge. Lock/Unlock is never offered for more than one PDF.
- All selected are image files: **Create PDF**.

### 2.5 Other screens

| Screen | Action | Shown when (today) | Where |
|---|---|---|---|
| Transfers (active card) | Pause | `canPause` and status RUNNING | `TransfersScreen.kt:169-171` |
| Transfers (active card) | Cancel | Always on an active card | `:172` |
| Transfers (history card) | Resume | `isResumable` (PAUSED and COPY/MOVE) | `:268-273`, `OperationModels.kt:171-172` |
| Transfers (history card) | Retry | `isRetryable` (FAILED, PARTIAL_FAILURE or CANCELLED, and COPY/MOVE); source existence not checked at display | `:274-279`, `OperationModels.kt:174-176` |
| Recycle Bin | Empty Bin | To check | `RecycleBinScreen.kt:88` |
| Recycle Bin | Restore, Delete forever (per item), Replace on conflict | To check | `:140-211` |
| PDF viewer | Lock PDF / Unlock PDF | Follows `isEncrypted` | `PdfViewerScreen.kt:138` |
| PDF viewer | Extract pages, Rotate 90°, Reorder pages | To check | `:149-170` |
| Text viewer | Find, Edit, Save | To check | `TextViewerScreen.kt:102-128` |
| Archive viewer | Extract here, To new folder, password | To check | `ArchiveViewerScreen.kt:128-143`, `:208` |
| Image viewer | Image info (EXIF) | Always | `ImageViewerScreen.kt:94` |
| Duplicates | Scan again, Delete selected (to Recycle Bin) | To check | `DuplicatesScreen.kt:89-98` |
| Storage Analyzer | Rescan, tabs, open category, delete | To check | `StorageAnalyzerScreen.kt:94-180` |
| Settings | Allow access, view mode, sort, SAF grants, check for updates | To check | `ToolsAndSettingsScreen.kt:156-261` |

Actions from your table that **do not exist** in the app (so far): Checksum as a menu action (only inside Properties, to verify), Split / Reorder from the Browser (viewer only), Format JSON as a separate action (to verify), Delete duplicates "keep at least one" rule (to verify), bulk rename (not present).

---

## 3. Leads noticed while mapping (not findings yet)

Each lead gets checked in Step 3, then becomes a labelled finding or is dropped.

| # | Lead | Evidence | Related |
|---|---|---|---|
| L1 | File copy/move has nothing keeping it alive in the background: no foreground service, no WorkManager or user-initiated job. If Android kills the process, the job stops and becomes PAUSED on next launch. `ARCHITECTURE.md:56` says "Phase 2 long transfers use user-initiated data transfer jobs". | `FileOperationEngine.kt:106-110`; `AndroidTransferNotificationSink.kt:43-53`; only `NearbyService` calls `startForeground` | High-risk 1 |
| L2 | PDF tools and archive compress/extract do **not** run through `FileOperationEngine` (roadmap says they do). They run in the screen's ViewModel: no journal, no Transfers entry, may stop when the screen closes, and the updater's "busy" check cannot see them. | `BrowserViewModel.kt:705-794,891`; `PdfViewerViewModel.kt:93-173`; `ArchiveViewerViewModel.kt:90`; `AppUpdater.kt:185-188` | Roadmap Phase 4, High-risk 8 |
| L3 | Selection bar always shows Copy, Move and Delete, even for read-only items, while the item menu hides Move/Delete when `canDelete` is false. Same action, two rules. | `BrowserScreen.kt:755-768` vs `:1153`, `:1192` | Option visibility |
| L4 | "New Folder" / "New File" in the "+" menu are offered without checking that the folder is writable (Paste does check). | `BrowserScreen.kt:259-289` vs `:225`, `:242` | Option visibility |
| L5 | Paste is shown without checking that clipboard sources still exist or that the target is not inside a source (the engine checks later, at run time). | `BrowserScreen.kt:242-256`; engine check `FileOperationEngine.kt:778-780` | Phase 1 scenarios |
| L6 | Resume trusts a fingerprint of only `size:mtime`, with a 2 s mtime tolerance. A same-size change inside that window could resume onto stale bytes. | `FileOperationEngine.kt:1513`, `:1796` | High-risk 6 |
| L7 | `AtomicFileWriter` silently falls back to a non-atomic replace when atomic move is not supported, and only works on real file paths (not SAF). | `AtomicFileWriter.kt:34-41` | High-risk 7 |
| L8 | Index name search uses a leading-wildcard `LIKE`, which cannot use a B-tree index; cost grows with total rows. | `FileIndexDao.kt:41-55`, `:62-72` | High-risk 2 |
| L9 | Live search fallback stops at folder depth 10 and 500 results; indexed search stops at 500. Need to check the UI says results were cut off. | `LocalSearchEngine.kt:75-76`; `IndexedSearch.kt:67` | Search correctness |
| L10 | Text viewer reads at most 2 MB but can save with `AtomicFileWriter`. Must prove a partly loaded file can never be saved over the original. | `TextViewerViewModel.kt:122`, `:179` | Phase 4 |
| L11 | Duplicate delete: nothing seen yet that re-checks a file is unchanged between hashing and deleting, or that blocks selecting every copy in a group. | `DuplicateFinder.kt:80-108`; `DuplicatesViewModel.kt:126` | High-risk 5 |
| L12 | `FileChangeNotifier` drops the oldest events when more than 64 are waiting, so a burst of changes may leave some folders un-refreshed in the index and browser. | `FileChanges.kt:23-26` | High-risk 4 |
| L13 | FileProvider can share anything under external storage root, internal files and cache (`path="."`). Not exported and per-URI grants, but wide. | `app/src/main/res/xml/file_paths.xml:3-6` | Security |
| L14 | NFC pairing service is exported with `requireDeviceUnlock="false"` and returns the pairing ticket to any reader that sends the right SELECT while receiving. Ticket content (secret, Wi-Fi passphrase) to verify. | `nearby_tap_service.xml:4`; `TapToPair.kt:66-79` | Security |
| L15 | Back stack and the file being viewed are held in `remember`, so after process death the app reopens on Home and loses the viewer state (including an unsaved text edit). | `AetherAppRoot.kt:149-154` | Lifecycle |
| L16 | Declared permissions `MANAGE_EXTERNAL_STORAGE`, `REQUEST_INSTALL_PACKAGES`, `UPDATE_PACKAGES_WITHOUT_USER_ACTION` plus a self-updater. These are restricted by some app stores. Must check the official policy of the store you use (not from memory). | `app/src/main/AndroidManifest.xml:20-30`; `AppUpdater.kt` | Store rules |
| L17 | R8 keep rules cover PdfBox and Zstd but not Commons Compress / Zip4j / XZ (only `-dontwarn`). Needs a real release-build test of every archive format. | `app/proguard-rules.pro:13-21` | Release build |
| L18 | Docs drift: `ARCHITECTURE.md` lists Nearby (Phase 5) as "Planned" but `:core:nearby` is built and shipped; it also says the copier default is 256 KB while the engine uses 1 MB. | `ARCHITECTURE.md:15`, `:126-138`; `FileOperationEngine.kt:1793` | Roadmap |
| L19 | `operation_records` has no index and history is only cleared by hand; table grows forever. | `Entities.kt:18`; `Daos.kt:73-74` | Database |
| L20 | Transfer notification ID is `40000 + (hash & 0x7FFF)`; two operations can share an ID and overwrite each other's notification. | `AndroidTransferNotificationSink.kt:128` | Low |
| L21 | Crash recorder writes full stack traces (may include file names/paths) to the external app folder. | `AetherApplication.kt:42-53` | Sensitive logs |
| L22 | CI (`ci.yml`) builds and tests **debug only**; release/R8 is only built in `release.yml` (not read yet). | `.github/workflows/ci.yml:29-32` | Release build |

---

## 4. Coverage checklist

Legend: `[ ]` not started, `[~]` in progress, `[x]` done (with result in Section 6).

### 4.1 Process

- [x] Step 1 — Map (this file)
- [ ] Step 2 — Baseline: list important code with no test; record build setup and R8 rules (no builds or test runs unless you ask)
- [ ] Step 3 — Module-by-module code audit (one module per round, then stop)
- [ ] Step 4 — End-to-end flows written as **manual test cases** for you (happy, fail, cancel, pause, resume, retry, app killed, phone restarted)
- [ ] Step 5 — Fixes (failing test first, Critical first, after approval)
- [ ] Step 6 — Release check

### 4.2 Module audit order (proposed: highest data risk first)

| Order | Module | Files | Status |
|---|---|---|---|
| 1 | `:core:operations` (engine, copier, recycle bin, journal, worker, notifications) | 10 | [ ] |
| 2 | `:core:storage` (providers, registry, permissions) | 7 | [ ] |
| 3 | `:core:model` (`AtomicFileWriter`, formatters, name validation) | 9 | [ ] |
| 4 | `:core:database` (entities, DAOs, migrations, preferences) | 7 + 4 schemas | [ ] |
| 5 | `:feature:browser` (menus, selection, paste, tools, dialogs) | 5 | [ ] |
| 6 | `:feature:transfers` (transfers, recycle bin, nearby UI) | 8 | [ ] |
| 7 | `:core:indexing` | 7 | [ ] |
| 8 | `:feature:storage` (analyzer, duplicates) | 5 | [ ] |
| 9 | `:core:pdf` | 3 | [ ] |
| 10 | `:core:archive` | 2 | [ ] |
| 11 | `:feature:viewer` | 9 | [ ] |
| 12 | `:app` (manifest, navigation, updater, FileProvider, crash recorder) | 6 + res | [ ] |
| 13 | `:core:nearby` (Kotlin + Rust) | 8 | [ ] |
| 14 | `:feature:search`, `:feature:home`, `:feature:settings` | 6 | [ ] |
| 15 | `:core:designsystem` (thumbnails, bitmaps, accessibility) | 14 | [ ] |
| 16 | Build, CI, R8, signing (`build.gradle.kts`, `proguard-rules.pro`, workflows, `lint.xml`) | — | [ ] |

### 4.3 Categories (checked per module)

| Category | ops | storage | model | db | browser | transfers | indexing | storage-ui | pdf | archive | viewer | app | nearby | search/home/settings | designsystem |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Data safety | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | — |
| Concurrency | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] |
| Lifecycle | [ ] | [ ] | — | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | — |
| Leaks | [ ] | [ ] | — | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] |
| Performance | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] |
| Security | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | — |
| Database | [ ] | [ ] | — | [ ] | — | [ ] | [ ] | [ ] | — | — | — | — | — | [ ] | — |
| UI/UX | — | — | — | — | [ ] | [ ] | — | [ ] | — | — | [ ] | [ ] | [ ] | [ ] | [ ] |
| Code quality | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] |
| Edge cases | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | [ ] | — |

### 4.4 High-risk areas

| # | Area | Status | Result |
|---|---|---|---|
| 1 | What keeps long transfers alive; FGS type and time limits for targetSdk 37 (check official docs) | [ ] | See lead L1 |
| 2 | `LIKE '%text%'` search measured at 1M and 5M rows | [ ] | See lead L8 |
| 3 | Full rescan after 6 h: time, battery, memory, resume after kill | [ ] | |
| 4 | Folder totals correct after other apps change files | [ ] | See lead L12 |
| 5 | Duplicates: same physical file under two paths; file changed after hashing | [ ] | See lead L11 |
| 6 | Byte-offset resume with changed or half-written source | [ ] | See lead L6 |
| 7 | "Atomic" replace and save on SAF, SD card, USB | [ ] | See lead L7 |
| 8 | PdfBox memory bounded on huge PDFs; cancel works | [ ] | See lead L2 |
| 9 | 1 MB buffer × 4 jobs on slow SD / USB / HDD | [ ] | Needs your hardware |
| 10 | Recycle Bin across volumes: copies data? space runs out? | [ ] | |

### 4.5 Roadmap verification (Working / Partly / Broken / Missing / Cannot verify)

| Phase | Item | Status |
|---|---|---|
| 1 | Gradle 9.6.0 / AGP 9.5.3, API 26–37, compileSdk 37.2, targetSdk 37 | Not checked |
| 1 | Warm Graphite design system and brand | Not checked |
| 1 | Local / SAF / MediaStore providers, `PermissionCoordinator` | Not checked |
| 1 | Room (`OperationRecord`, `OperationItem`, `Favorite`, `RecentAccess`, `SafGrant`) and DataStore | Not checked |
| 1 | Copier, create, rename, copy, cut/paste, move, safe delete, conflicts, search | Not checked |
| 1 | Home, Browse (single + dual), Transfers, Search, Tools, Settings screens | Not checked |
| 1 | CI and release workflows | Not checked |
| 1 | Unit tests for storage, operations, search and ViewModels | Not checked (note: search and most ViewModels have no tests, see 1.1) |
| 2 | Schema v2 + `Migration(1,2)`, journals, priority queue, 1 MB / 4 jobs | Not checked |
| 2 | Pause/resume with byte offset and fingerprint; restart on non-seekable | Not checked |
| 2 | `recoverInterruptedOperations()` and retry | Not checked |
| 2 | SHA-256 / SHA-512 during transfers and in Properties | Not checked |
| 2 | Recycle Bin, `TrashDao`, restore, permanent delete, retention, worker | Not checked |
| 2 | Throttled progress and completion notifications | Not checked |
| 3 | `file_index` (now DB v4), 6 h full scan, shallow re-sync, folder totals, `LIKE` search with live fallback | Not checked |
| 3 | Storage Analyzer (usage, drill-down, largest, by type, category list, delete to bin) | Not checked |
| 3 | Duplicate finder (size, head/tail 64 KB, SHA-256, ≥ 100 KB, oldest kept) | Not checked |
| 4 | Archive formats, zip slip and bomb guards | Not checked |
| 4 | PdfBox tools, temp-file backed | Not checked |
| 4 | Viewers (PDF, archive, text with find/edit/atomic save, image with zoom/EXIF) | Not checked |
| 4 | PDF lock/unlock profile (AES-256, same passwords, all permissions, encrypted metadata), streamed, cancellable, **run through `FileOperationEngine`**, menu by encryption state, in-place or copy | Not checked (see lead L2) |

### 4.6 Scenario phases

| Phase | Area | Status |
|---|---|---|
| 1 | Browsing and file actions (action tables per Section 2) | [ ] |
| 2 | Transfers and Recycle Bin | [ ] |
| 3 | Index, analyzer, duplicates | [ ] |
| 4 | PDF, archives, viewers | [ ] |
| — | Option visibility table: one / many / mixed types / mixed states / read-only / in Recycle Bin / in archive / search results / analyzer results | [ ] |
| — | Self-discovered scenarios (added during Step 3) | [ ] |

### 4.7 Testing-phase extras

- [ ] Release build (R8) tested on device, every feature that uses reflection (PdfBox, archives, ML Kit scanner, Room, Hilt, WorkManager)
- [ ] Update install over an older version with existing data (DB v1, v2, v3 → v4)
- [ ] API 26 (needs emulator or device) and API 37 (S25)
- [ ] Store permission rules (needs your store choice)
- [ ] Scale runs: 100k / 1M / 5M index rows, fake provider, sparse files; time, peak memory, DB size, dropped frames; device named
- [ ] List of what still needs a real 5 TB drive
- [ ] Manual test cases for everything I cannot run

---

## 5. Files reviewed

### Step 1 (mapping depth: structure, wiring, entry points — not a line-by-line audit)

Read in full: `ARCHITECTURE.md`, `README.md`, `settings.gradle.kts`, `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/proguard-rules.pro`, `lint.xml`, `.github/workflows/ci.yml`, all three `AndroidManifest.xml` files with permissions/components (app, nearby, storage, operations), `file_paths.xml`, `nearby_tap_service.xml`, `core/nearby/build.gradle.kts`, `AetherApplication.kt`, `MainActivity.kt`, `AetherAppRoot.kt`, `AppNavigationViewModel.kt`, `AetherDatabase.kt`, `Entities.kt`, `FileIndexEntity.kt`, `Daos.kt`, `FileIndexDao.kt`, `DatabaseModule.kt`, `AppPreferencesRepository.kt`, `TrashCleanupWorker.kt`, `OperationsModule.kt`, `AndroidTransferNotificationSink.kt`, `OperationModels.kt`, `StorageProvider.kt`, `StorageModels.kt`, `FileChanges.kt`, `AtomicFileWriter.kt`, `FileIndexer.kt`, `DuplicateFinder.kt`, `NearbyService.kt`, `TapToPair.kt`, `FileToolRules.kt`.

Read in part: `FileOperationEngine.kt` (lines 1–130 + outline of all functions), `AppUpdater.kt` (1–200), `BrowserScreen.kt` (215–291, 680–825, 1040–1211), `TransfersScreen.kt` (155–279), `PdfEngine.kt` (39–88 + outline), outlines of all providers, `StorageRegistry.kt`, `RecycleBinManager.kt`, `NearbyController.kt`, `NearbyEngine.kt`, `NearbyModels.kt`.

### Fix phase

Read line by line: `FileOperationEngine.kt`, `BufferedStreamCopier.kt`, `RecycleBinManager.kt`, `OperationJournalStore.kt`, `LocalStorageProvider.kt`, `SafStorageProvider.kt`, `MediaStoreStorageProvider.kt` (listing), `StorageRegistry.kt` (sharing), `LocalSearchEngine.kt`, `BrowserViewModel.kt` (listing, paste, tools), `BrowserScreen.kt` (FAB, selection bar), `TextViewerViewModel.kt`, `TextContent.kt`, `PdfViewerViewModel.kt`, `ArchiveViewerViewModel.kt`, `PdfEngine.kt`, `ArchiveEngine.kt` (extract and compress paths), `DuplicateFinder.kt`, `DuplicatesViewModel.kt`, `TransfersViewModel.kt`, `TransfersScreen.kt`, `RecycleBinViewModel.kt`, `FileIndexer.kt` (outline), `AetherAppRoot.kt` (state).

### Second round (line by line, every in-scope file)

Read in full: every Kotlin source file in `:core:operations`, `:core:storage`, `:core:model`, `:core:database`, `:core:indexing`, `:core:pdf`, `:core:archive`, `:core:nearby` (plus the Rust engine `core/nearby/rust/src/lib.rs` and `Cargo.toml`), `:core:designsystem`, every `:feature:*` module, the app shell (`AetherApplication`, `MainActivity`, `AppNavigationViewModel`, `AetherAppRoot`), all Gradle build files, `gradle.properties`, `libs.versions.toml`, all manifests, `proguard-rules.pro`, `ci.yml` and `release.yml`.

### Not reviewed line by line

`.github/actions/setup-build/action.yml`, `tools/*.ps1`, and the self-updater (`AppUpdater`, out of scope by your decision).

---

## 6. Findings and fixes

All findings below are **CODE-PROVEN** (read in the code at `58fa492`) and **fixed** in the commit that adds this section. Where a unit test was added, it fails on the old code and passes on the new. Verified locally after the fixes: `:core:model:test testDebugUnitTest lintDebug assembleDebug` green (24 suites, 129 tests, 0 failures) and `:app:assembleRelease` (R8) green.

Manual test data: generate only under `/sdcard/AetherAuditTestData/` and use the debug build.

### 6.1 Data loss (Critical)

| # | What was wrong | Fix | Unit test | Manual test |
|---|---|---|---|---|
| F1 | Moving a folder copied the whole tree, then deleted the **whole source tree**. Files added to the source during the move were deleted without ever being copied. | Each source file is deleted only after its own copy is verified; a folder is removed only when empty (`deleteEmptyDirectory`), so late files stay. | Folder move keeps files added during the move | Move a big folder; while it runs, add a file to the source from another app. The new file must still be in the source afterwards. |
| F2 | Resuming a move trusted "same name + same size" at the destination as already copied, then deleted the original, even if the bytes differed. | `findTransferredCopy` only accepts a candidate that the journal shows this job published, or (copy only) same mtime, or a byte-for-byte compare. Never the source itself. | Resumed move keeps the original when destination bytes differ | Pause a move, replace one destination file with a same-size different file, resume. Original must survive. |
| F3 | Byte-offset resume appended to a leftover `.aetherpart` file without checking its contents matched the source. | Resume also compares the last 8 MB of the partial file with the source; otherwise restarts the file. | Byte-offset resume restarts when the partial file doesn't match | Pause a large copy, corrupt the `.aetherpart`, resume: result must equal the source. |
| F4 | Replace on SAF / non-local destinations deleted the old file **before** the new one was copied. A failed copy lost both. | New copy goes to a temp document, is verified (bytes, size, optional checksum), and only then the old file is deleted and the temp renamed. | Replace keeps the old file on failure; publishes only after completion | Copy onto an existing file in a SAF folder with Replace, pull the SD card mid-copy: old file must remain. |
| F5 | Local publish used `ATOMIC_MOVE`, which silently overwrites a file created at the target name in the meantime. | Non-Replace publish uses a non-overwriting move and picks "name (n)" on a clash. | — | Hard to time by hand; covered by code review. |
| F6 | Replace where the target **is** the source (same file, or a link to it) deleted the source. | Detected by `stableKey` / `Files.isSameFile`; a unique name is used instead. | — | Copy a file into its own folder with Replace: you get "name (1)". |
| F7 | Recycle Bin: the bin entry was written **after** the file left its folder. A crash in between lost track of the file. Staging also deleted originals that hadn't been copied. | Entry is recorded first; staging copies, then deletes only what was copied; leftovers are reported as a partial result. Unsafe child names refused. Free space checked before cross-volume copies. Restore cleans partial output. Empty Bin skips items still being staged. | 4 new Recycle Bin tests | Delete a large folder to the bin and kill the app mid-way: the bin must list it, and restore must bring back everything. |
| F8 | Local rename checked for an existing name, then used `ATOMIC_MOVE`, which overwrites an item created in between; a case-only rename on a case-insensitive card silently did nothing. | Rename uses a move that refuses to overwrite; case-only rename goes through a temporary name with rollback. | — | Rename `a.txt` to the name of an existing `b.txt`: must refuse. Rename `a.txt` to `A.txt`: must work. |
| F9 | Text editor could save a file whose text didn't decode exactly (e.g. Windows-1252), rewriting untouched bytes; and overwrote a file changed by another app since opening. `save()` itself didn't block truncated files. | Editing is refused unless the decoded text re-encodes to the exact original bytes; save refuses truncated files and files changed since load; one save at a time. | `TextContentTest` exactness | Open a Windows-1252 text file: Edit must say it's read-only. Edit a file, change it from another app, save: must refuse. |
| F10 | `AtomicFileWriter` swapped the new file in without flushing it, so a power cut could leave an empty file instead of old or new. | `force(true)` before the rename. | existing `AtomicFileWriterTest` | — |
| F11 | Duplicates: "keep one copy" was only enforced on tap. A kept copy deleted elsewhere, or a rescan, could leave every copy selected; files weren't re-checked before removal. | Right before removal each file must still match size and the mtime read at hash time, and one unselected intact copy must remain per group; otherwise skipped and reported. | — | Select duplicates, delete the kept copy in another app, tap Move to bin: the last copy must stay. |

### 6.2 Crash, stuck work, wrong results (High)

| # | What was wrong | Fix | Unit test | Manual test |
|---|---|---|---|---|
| F12 | Nothing kept long jobs alive in the background (L1). PDF/archive tools ran in the screen and were cancelled when it closed (L2). | `TransferForegroundService` (`dataSync`, `FOREGROUND_SERVICE_DATA_SYNC`) runs while transfers, bin jobs or tools run; `onTimeout` (Android 15+ 6-hour limit) pauses transfers so they resume later. `ToolJobRunner` runs PDF/archive jobs app-wide. Updater "busy" check includes tools. | — | Start a 20 GB copy, leave the app, lock the phone for 10 min: copy continues, notification shown. Start a big extract, press Back: extract still finishes. |
| F13 | Cancelling or pausing could skip journal clean-up (Room calls in a cancelled coroutine throw), leaving jobs stuck "running" and the queue slot never freed. A double tap on Resume ran the same job twice. | Clean-up runs under `NonCancellable`; queue slot always released; scheduled-id guard. | Double Resume tap | Tap Resume twice quickly on a paused copy: one job, correct result. |
| F14 | Startup deleted **all** finished history, including failed jobs the user hadn't looked at; history otherwise grew forever (L19). | Failed / partial jobs kept 30 days; completed and cancelled pruned. | Startup recovery keeps recent failures | Make a copy fail, restart the app: it's still in Transfers. |
| F15 | Folder-link loops recursed forever; unique-name lookup listed whole folders per probe. | Loop detection by canonical path; probes `name (n)` directly. | — | Copy a folder containing a link to its parent: finishes with a clear error. |
| F16 | SAF: `findFile` made one provider call **per child** for every lookup (10 000 calls in a big folder); a temporarily unmounted SD card's saved folder was deleted for good; rename lost its path and could silently become "name (1)"; the `"w"` fallback was unreachable. | One query per lookup; grant kept while unmounted; rename returns the real name and refuses taken names; safe `"w"` fallback only for empty documents. | — | Add an SD-card folder, eject and re-insert: it returns. Rename to an existing name in a SAF folder: refused. |
| F17 | Files on SD cards / USB drives couldn't be opened in other apps or shared at all (FileProvider only covers primary storage) (part of L13). | Read-only `VolumeFileProvider` for `/storage/...` as fallback; FileProvider narrowed to shared storage only. | — | Open and share a file from the SD card. |
| F18 | Search silently stopped at depth 10 and at 500 results; media categories silently showed only the newest 500 (L9). | Depth 64; truncation shown ("Showing the first N matches…"); categories list up to 10 000 and say when capped. | — | Search a common word in a big tree; open Images with > 10 000 photos: notice shown. |
| F19 | `FileChangeNotifier` dropped events past 64, leaving folders stale after big operations (L12). | Per-subscriber merged pending set; nothing dropped. | `FileChangeNotifierTest` | Delete 200 folders at once: every open view refreshes. |
| F20 | Pasting a folder into itself cleared the clipboard and then failed; cut-paste into the same folder ran a pointless move. | Checked before the clipboard is cleared, with a clear message. | — | Copy a folder, open it, Paste: message, clipboard kept. |
| F21 | Names over 255 UTF-8 bytes (long emoji/CJK names) passed validation and failed later with a raw error. | Validated in bytes. | `validateFileName_measuresTheLimitInUtf8Bytes` | Name a folder with 90 CJK characters: clear message. |
| F22 | App state (screen, open file) was lost after process death (L15). | Back stack and viewed file saved with `rememberSaveable`. | — | Open a PDF, enable "Don't keep activities", switch apps and back: same PDF. |

### 6.3 Medium / Low

| # | What was wrong | Fix |
|---|---|---|
| F23 | Selection bar showed Move and Delete for read-only items (L3). | Shown only when every selected item can be deleted, same rule as the item menu. |
| F24 | Transfer notifications could share an ID and overwrite each other (L20); tapping did nothing; an "ongoing" one stayed forever after a crash. | Stable per-operation IDs; tap opens the app; stale ones cleared at start. |
| F25 | NFC tap-to-pair answered while the phone was locked (L14). | `requireDeviceUnlock="true"`. |
| F26 | Crash log on Android 8–10 sat in a folder other apps with storage permission can read (L21). | Internal storage before Android 11. |
| F27 | R8 kept PdfBox and Zstd but not Commons Compress / Zip4j / XZ (L17). | Kept whole; release build verified. |
| F28 | PDF tools reported a full disk as "the file may be damaged". | Out-of-space is reported as such. |
| F29 | Archive viewer probed the disk on the main thread before extracting and allowed a second extract while one ran. | Moved off the main thread; one extract at a time. |
| F30 | `ARCHITECTURE.md` drifted from the code (L18). | Updated module list, buffer size, background work, move/publish rules, Nearby status. |

### 6.4 Leads checked and not changed

| Lead | Result |
|---|---|
| L4 ("+" menu without write check) | **Not a bug**: the whole button is hidden unless the folder can accept new items (`BrowserScreen.kt:214`). |
| L5 (paste of vanished sources) | The engine reports missing sources per item at run time; the real defect was F20. |
| L6 (resume fingerprint `size:mtime`) | Kept: FAT-family cards only store 2-second times. Now backed by the partial-file content check (F3) and content proof before deleting a source (F2). A same-size edit inside 2 seconds in the middle of an already-copied part is still not detected unless a checksum is enabled. |
| L8 (leading-wildcard `LIKE`) | Kept: matches live-search semantics, runs off the main thread with a 500-row limit. Full-text search would change matching (tokens, not substrings) and needs a schema migration; a product decision, not a bug. |
| L13 (FileProvider width) | Narrowed to shared storage (F17). |
| L16 (store-restricted permissions) | Not changed: matters only for a future Play / Galaxy Store release; check the official policy pages then. |
| L22 (CI builds debug only) | Not changed; release/R8 build verified locally for this commit. |

### 6.5 Second round: line-by-line findings and fixes

Found by reading every in-scope file in full after the first fix commit (`a3253db`), and fixed in the commit that adds this section. **CONFIRMED** means reproduced or checked against a built artifact; **CODE-PROVEN** means the failure follows directly from the code cited. Verified locally after the fixes: `:core:model:test testDebugUnitTest lintDebug assembleDebug` green (132 tests, 0 failures) and `:app:assembleRelease` (R8) green.

| # | Label | What was wrong | Fix | Manual test |
|---|---|---|---|---|
| F31 | CODE-PROVEN | `FileOperationEngine.pumpQueue` took a task off the queue and registered its job only afterwards. A Cancel in between found neither and the job ran anyway; a Cancel of a Resume not yet queued was lost. | Job registered under the queue lock; a set of operations cancelled before start is dropped when reached; a job cancelled before it starts still frees its slot and clears its journal. | Queue 5 copies with concurrency 1, cancel the 3rd quickly: it never runs, no leftover entry. |
| F32 | CODE-PROVEN | Progress totals came from a pre-count capped at 25 000 items, so a big tree sat at 100% for most of the job (and "done" could exceed "total"). | The count continues in the background and raises the totals; totals are never below what is done. Pre-count is depth-first (one listing per level in memory) and cancellable. | Copy a folder with 200 000 files: bar keeps moving to the end. |
| F33 | CODE-PROVEN | Each job kept every failure, created reference, checksum, and a full journal record per file in memory: millions of files meant heap growth until OOM. | Lists keep the first 1 000 entries plus a true `failedCount`; the journal map keeps only row id, retry count and checksum. | Copy 1 000 000 small files: memory stays flat (Android Studio profiler). |
| F34 | CODE-PROVEN | Empty Recycle Bin called `deleteAll()`: an item binned during emptying lost its entry, then its folder was purged as a "leftover". Bin folder creation could race with the purge's choice of folders. | Delete by id (chunked by 500 for SQLite's argument limit); one mutex covers creating a bin folder and choosing folders to purge; folders owned by an entry are never leftovers. | Start emptying a large bin and delete another file at the same time: the new item stays in the bin with its file. |
| F35 | CODE-PROVEN | Moving a folder into the bin across volumes followed folder links (endless copy for a link to a parent) and deleted an original that changed during its copy when the length matched. | Links copied as links; the copy keeps the original's modified time and an original newer than that is left in place; restoring a folder link to a non-local place is refused with a message. | Bin a folder from the SD card while another app appends to a file inside it: that file stays in place. |
| F36 | CODE-PROVEN | `StorageRegistry.listAllLocations` passed "no SAF trees mounted", which deleted every SAF favorite and recent; local favorites were deleted whenever the file couldn't be read (e.g. storage permission not yet granted after a reinstall); folder-filter keys were split at `:` instead of `::`. | SAF trees are read before pruning; only a missing volume removes local items; empty root discovery prunes nothing; keys split at `::`. | Add favorites from internal storage and a SAF folder, revoke All files access, reopen: favorites still there after granting again. |
| F37 | CODE-PROVEN | SAF child lookup listed the whole folder per lookup, so copying N files into an SD-card folder cost N² rows; `createFile` silently accepted a provider-chosen "name (1)". | One direct document query for Android's external-storage provider; any other name than the requested one (or it plus an added extension) is deleted and reported as taken. | Copy 5 000 files into an empty SD-card folder: speed doesn't drop as it fills. |
| F38 | CODE-PROVEN | Deleting a huge tree ignored Cancel until finished; deleting a broken link reported success without removing it. | Cancellation checked per item; broken links are deleted. | Delete a folder with 500 000 files permanently and cancel: stops at once. |
| F39 | CODE-PROVEN | SD cards and USB drives were not listed before Android 11 (`StorageVolume.getDirectory` is API 30+). | Volumes found through each volume's app folder (`getExternalFilesDirs`) on Android 8–10. | On an Android 8–10 phone with an SD card: the card is listed. |
| F40 | CODE-PROVEN | Every name went through a trimming validator, including names read from disk: a file named `"a "` resolved to `"a"`, a different file, and copies/moves of it were created as `"a"`; the Recycle Bin refused such names outright. | `checkFileName` validates names from disk exactly; only typed names (`validateFileName`, and rename/new folder/new file in the engine) are trimmed. | Create `"a "` and `"a"` (via adb), copy `"a "`: the copy has the trailing space and `"a"` is untouched. |
| F41 | CODE-PROVEN | A damaged settings file (DataStore) made every read throw, crashing the app on every launch. | `ReplaceFileCorruptionHandler` resets settings instead. | — |
| F42 | CODE-PROVEN | A notification for every rename / new folder; jobs cancelled while queued left their notification; a final notification could be removed by later clean-up. | Instant operations post nothing; `onRemoved` clears ended jobs; finished jobs forget their notification id. | Rename 10 files: no notifications. Cancel a queued copy: its notification goes. |
| F43 | CODE-PROVEN | Archive limits of 50 000 entries, 4 GB total and 100:1 refused real archives (photo backups, large video zips). A full disk mid-extract showed "damaged" (7z: "wrong password"). | Limits 1 000 000 entries, no size cap, 1 000:1 above 64 MB; the real guard is a 256 MB free-space reserve checked every 32 MB, which stops with "not enough free space" and removes the partial file. ENOSPC is classified as out of space everywhere. | Unit tests: highly compressible archive extracts; extraction stops before filling storage. Extract a 6 GB zip to a nearly full card: clear message, no partial file. |
| F44 | CODE-PROVEN | `PdfEngine.imagesToPdf` let raw exceptions through instead of the mapped messages. | Mapped through `failure()` like the other PDF tools. | — |
| F45 | CODE-PROVEN | The browser's listing cache held up to N listings of any size: a few 200 000-item folders could exhaust the heap. | Budget of 100 000 cached items in total; bigger listings are not cached. | Open several huge folders in turn: no OOM. |
| F46 | CODE-PROVEN | The selection list was rebuilt from the whole folder for every use in every recomposition of the selection bar. | Computed once per change with `remember`; empty selection costs nothing. | Select one file in a 100 000-item folder: no lag. |
| F47 | CODE-PROVEN | The conflict dialog's custom name was not validated (empty, `/`, too long, or the same name). | Validated with the same rules as rename; Rename disabled until valid. | Paste a clash, choose a name with `/`: error shown, button disabled. |
| F48 | CONFIRMED | Archive viewer keyed rows by path; archives may contain the same path twice (`tar -r`, duplicate ZIP names), and Compose `LazyColumn` throws on duplicate keys: crash on open. | Rows not keyed. Every other keyed list in the app was checked for unique keys. | Open a tar with a duplicated entry (`tar -rf a.tar f`): it lists. |
| F49 | CODE-PROVEN | Editing a large text file in a `TextField` could freeze the UI (ANR); Back left the editor and dropped unsaved changes without asking. | Files over 256 K characters open read-only; Back closes search, then edit mode, then asks "Discard changes?". | Edit, press Back: dialog. Open a 1 MB log: read-only notice. |
| F50 | CODE-PROVEN | NFC tap-to-pair read the ticket in a loop with no size limit: a card answering forever grew memory and never ended. | Stops after 16 KB. | — |
| F51 | CODE-PROVEN | Thumbnails of extreme aspect ratios (panoramas in grid cover crop, receipt-strip PDFs) were decoded at full long side: OOM risk. | Long side capped at 8× the thumbnail size in both decoders and the PDF renderer. | Grid view of a folder with a 30 000 × 1 000 panorama: no crash. |
| F52 | CODE-PROVEN | Duplicates screen drew each group as one list item containing every copy. A file with thousands of copies made one item taller than Compose constraints allow (262 143 px): crash, and every row composed at once. | Each copy is its own lazy item under a group header. | Duplicate one 200 KB file 5 000 times under `AetherAuditTestData`, scan: the list scrolls smoothly. |
| F53 | CONFIRMED | The APK shipped other libraries for x86 (and, in single-ABI builds, armeabi-v7a/x86_64) but `libaether_nearby.so` only for the ABIs the Rust engine was built for. On such devices the app installed and Nearby crashed with `UnsatisfiedLinkError`. Checked by listing `lib/` in the built APKs. | APK ABIs follow `aether.abis` (`gradle.properties`), the same list the Rust engine is built for; mismatched devices can't install instead of crashing. | — |

### 6.6 QA phase: attack tests

Tests written to break the app on the PC (JVM unit tests, generated data in temporary folders only), then fixed in the commit that adds this section. The attack suites stay in the repo: `ArchiveAttackTest` (12 tests), `EngineAttackTest` (13), and new cases in `FileFormattersTest` and `TextContentTest`. Verified locally: `:core:model:test testDebugUnitTest lintDebug assembleDebug` green (160 tests, 0 failures, 0 skipped) and `:app:assembleRelease` green. On-device testing has not been done yet.

| # | Label | What broke | Fix | Manual test |
|---|---|---|---|---|
| Q1 | CONFIRMED | A ZIP with the same entry name twice (legal; written by some tools and by appending) extracted the first entry's bytes for both: the JDK reader looks entries up by name. | Archives with duplicate names are read by position (zip4j); the second file is saved as `name (1)`. | Extract a zip with a duplicated name: two files, different content. |
| Q2 | CONFIRMED | Compressing two selected items with the same name (possible from category and search views, which mix folders) failed the whole zip. | Second top-level name becomes `name (1)` inside the archive. | Select two `same.txt` from Documents category, compress: zip holds both. |
| Q3 | CONFIRMED | An archive holding a file `docs` and a folder `docs/` (or a destination that already has a file named like an archive folder) aborted extraction. | The folder gets a free name (`docs (1)`); nothing existing is touched. | Extract such an archive: both survive. |
| Q4 | CONFIRMED | One entry name the destination refuses (over 255 bytes, or `:*?"<>|` on SD cards) aborted the whole extraction. | Name shortened / characters replaced, extension kept; a real write failure reports "this folder can't be written to". | Extract a zip with a 300-char name to an SD card: all other files extract. |
| Q5 | CONFIRMED | Damaged, truncated or garbage archives showed raw library errors; a 0-byte `.zip` "extracted" successfully with nothing. | Every non-archive error maps to "The archive is damaged or incomplete."; 0-byte archives are damaged; nothing is left behind. | Open a truncated zip: clear message, no files created. |
| Q6 | CONFIRMED | "Keep both" on a 255-byte name built `name (1).ext`, over the file-system limit: the copy failed. Same for PDF tool outputs (`name (pages).pdf`), compress (`name.zip`), and case-only rename of a long name (temporary `.name.renaming`). | `FileFormatters.numberedName` / `fitName` shorten the stem by whole characters (UTF-8 bytes, no split emoji) so every generated name fits 255 bytes; the rename step uses a short fixed temporary name. | Copy a file with a 250-char name into its own folder, Keep both: succeeds. |
| Q7 | CONFIRMED | Double-tapping Restore in the Recycle Bin could delete the item: both restores passed the "name is free" check, the second fell back to a copy that failed and deleted the first restore's file, then the bin entry was removed. Reproduced in round 1 of 200. | Restores run one at a time; a restore first checks its item is still in the bin ("already restored"); the copy fallback writes under a private temporary name and publishes with a move that never replaces. | Double-tap Restore: restored once, a short "already restored" message. |
| Q8 | CONFIRMED | Restoring two bin items with the same original name at once: the second rename replaced the first restored file (POSIX rename replaces). Data lost. | Same one-at-a-time restore; the second gets the normal "already exists" choice. | Delete `a.txt`, create and delete another `a.txt`, restore both quickly: one restored, the other asks. |
| Q9 | CONFIRMED (on Windows host) | Double-tapping Move to Recycle Bin on one file could create two bin entries for it. | A source already being binned is refused ("already being moved to the Recycle Bin"). | Double-tap Delete on a file: one bin entry. |

Attacks that did not break anything: path traversal in every spelling, absolute paths, tar symlink escape, 7z traversal, a ZIP whose header claims 65 535 entries, 50 000-entry archives, 20 parallel keep-both copies, parallel replace copies onto one name, cancel and pause/resume in the middle of a 256 MB file (byte-identical, no `.aetherpart` left), a 400-level folder tree, hostile rename targets, case-only rename, moving a folder while files are added to it, restoring over a reoccupied name, binary / broken UTF-16 / overlong UTF-8 text (opens read-only), and an encrypted PDF whose trailer hides `/Encrypt` (falls through to the full parser).

### 6.7 Known limits (SUSPECTED, not changed)

Each of these is only a problem at extreme sizes, and fixing it would change behaviour or protocol. They are noted so you can watch for them during manual testing.

| Where | Risk |
|---|---|
| `NearbyController.savedFiles()` (`NearbyController.kt:309`) | Walks the whole receive folder into a set after each batch; slow and memory-heavy if that folder holds hundreds of thousands of files. |
| Rust `walk()` (`lib.rs:463`) | Builds the full file list of what is being sent in native memory before sending; sending millions of files at once uses memory in proportion. |
| `ArchiveEngine.collectForZip` (`ArchiveEngine.kt:255`) | Lists every file to compress in memory first; compressing millions of files at once uses memory in proportion. |
| `AppPreferencesRepository.saveFolderFilter` (`AppPreferencesRepository.kt:102`) | Never called (dead code); the per-folder filter feature it belongs to is not wired up. |

---

## 7. Open questions for you

All Step 1 questions are answered (see "Decisions from you" in Section 0). Questions that come up during the audit about intended behaviour will be added here.

---

## 8. Brutal Full-App Adversarial Audit (Baseline `876385d`)

Conducted 2026-12-26 across **all 18 Gradle modules** (every production Kotlin source file, the Rust JNI bridge `core/nearby/rust/src/lib.rs`, pinned `nearvolt-core`, manifests, XML configs, ProGuard rules, Gradle build scripts, CI workflows, and test suites). Every finding below was verified directly against exact lines of code at `876385d`.

Legend: `[ ]` open · `[x]` fixed in code · `[-]` upstream/deferred (documented).

### 8.1 File Operations, Queue, Conflicts & Foreground Service (`:core:operations`, `:core:model`, `:core:database`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B01 | **Critical** | [x] | `FileOperationEngine`, `Daos` | `upsertRecord` uses `@Insert(onConflict = REPLACE)`. SQLite deletes & re-inserts the parent row on Resume/Retry, firing `ON DELETE CASCADE` and wiping all `operation_items`. Pausing & resuming a second time silently drops remaining files and reports `COMPLETED`. | Use `@Upsert` (or explicit `UPDATE`) on `OperationRecordDao` so `operation_items` are preserved on resume/retry. |
| B02 | **Critical** | [x] | `FileOperationEngine` | Cross-volume or checksum-verified directory Move follows non-cyclic directory symlinks (e.g. `Work/photos -> /sdcard/DCIM`), copies target contents, and deletes every file inside the symlink target. | Check `Files.isSymbolicLink` before descending in `transferRecursive`/`transferDirectoryInto`/`estimateWork`; never delete symlink target contents. |
| B03 | **Critical** | [x] | `FileOperationEngine` | SAF `REPLACE` deletes `existingRef` then renames temp; cancelling during `rename` catches `CancellationException` while `createdRef != null` and deletes the temp too (both files lost). Also `storedSize > 0L` skips verification when SAF writes 0 bytes for a non-empty file. | Wrap `delete(existing) + rename(temp)` in `NonCancellable`; never delete `createdRef` once `existing` is deleted; reject `bytesCopied > 0 && storedSize == 0L`. |
| B04 | **Critical** | [x] | `FileOperationEngine`, `LocalSearchEngine` | Symlink cycles (`A/l1 -> A`, `A/l2 -> A`) cause exponential traversal & OOM in `estimateWork` (`limit = Int.MAX_VALUE`) and `LocalSearchEngine` (`visited` uses logical `stableKey`, not canonical path). | Skip symlinks and track canonical paths in `estimateWork` and `LocalSearchEngine`. |
| B05 | **High** | [x] | `FileOperationEngine` | `resolveConflict` lacks `promptId`/`operationId` matching and atomicity: cancelling Op A as user taps Replace+All applies decision to Op B; preemption between clearing deferred & StateFlow deadlocks `conflictMutex` forever; `pauseOperation`/`onTimeout` cannot wake conflict wait. | Use unique `promptId` + atomic/synchronized `ActiveConflict` holder; cancel/wake conflict wait with `OperationPausedException` on pause. |
| B06 | **High** | [x] | `FileOperationEngine` | `cancelOperation` races `pumpQueue` & `enqueue`: can delete a running job's live `.aetherpart` and Room record without cancelling the job (`FOREIGN KEY` crash), or leave a ghost `"Queued..."` entry. | Coordinate `activeJobs`, `pendingQueue`, `cancelledBeforeStart`, and journal cleanup atomically under `queueMutex`. |
| B07 | **High** | [x] | `FileOperationEngine` | `execute()` (CreateFolder/CreateFile/Rename) and pre-`try` phases of `executeTransfer`/`executeDelete` lack cancellation cleanup, leaking `_activeOperations` & keeping `TransferForegroundService` alive for 6h; `execute()` also races `recoverInterruptedOperations()`. | Register in `scheduledIds` and wrap immediately after `persistStart` with `try/catch(CancellationException)/finally` under `NonCancellable`. |
| B08 | **High** | [x] | `TransferForegroundService`, `FileOperationEngine` | `stopNow()` calls unparameterized `stopSelf()` (can kill a newly started transfer); repeat `onStartCommand` overwrites notification with `"Working…"`; `scheduleFromJournal` never emits `QUEUED` (risks background FGS start failure); `onTimeout` leaves tool jobs running. | Track `lastStartId`, stop via `if (!monitor.isBusy.value && stopSelfResult(lastStartId))`, reuse live summary, emit `QUEUED` in `scheduleFromJournal`, cancel tools on `onTimeout`. |
| B09 | **High** | [x] | `FileOperationEngine` | `saveItemState` skips journalling `< 16 MB` files inside folders even when `tempReference != null` or `status == PAUSED`, leaking `.aetherpart` files on pause/cancel. | Always persist journal row when `tempReference != null` or `status in {PAUSED, FAILED}` (or delete sub-16MB temp on pause). |
| B10 | **High** | [x] | `AtomicFileWriter` | `".${target.name}.${System.nanoTime()}.aetherpart"` exceeds 255 bytes (`ENAMETOOLONG`) on valid 224–255 byte names; `nanoTime` collision & `mkdirs()` race; unguarded `part.delete()`. | Use short UUID temp name `".aether-${UUID.randomUUID()}.aetherpart"`, re-check `parent.isDirectory` after `mkdirs()`, guard cleanup with `runCatching`. |
| B11 | **High** | [x] | `BufferedStreamCopier`, `FileOperationEngine` | Byte-offset resume checks only tail 8 MB (`prefixTailMatches`) + `size:mtime`; FIFOs hang workers forever; FUSE `transferTo` `IOException` aborts instead of falling back; 100%-written `.aetherpart` (`len == size`) rejected by `1L until size`. | Guard regular files (`isRegularFile`), fall back to buffer copy on `transferTo` `IOException`, allow `1L..sizeBytes`, and sample head+mid+tail on resume. |
| B12 | **Medium** | [x] | `FileOperationEngine`, `LocalSearchEngine`, `AndroidTransferNotificationSink`, `ToolJobRunner` | `executeResumeOrRetry` never fires `changeNotifier.notifyChanged`; `publishProgress` prepends to index 0 every 120ms (swapping cards on TransfersScreen); custom `RENAME` skips uniqueness check; `SKIP` undone on retry & breaks folder completion; Resume forces `ASK → KEEP_BOTH`; `findTransferredCopy` ignores checksum on Copy; native folder Move reports `1/N` items; 1-file move cleanup failure counts as both succeeded & failed; resume `bps` spikes to GB/s; `LocalSearchEngine` searches `.AetherTrash`, misreports exact-500 truncation, and can emit duplicate SAF keys; `AndroidTransferNotificationSink` unsynchronized race can resurrect ongoing notifications & flashes instant ops; `ToolJobRunner` leaks ViewModels, lacks `cancel(id)`, swallows detached failures, and doesn't serialize same-file tools. | Emit `notifyChanged` on resume/retry; update progress in place; validate custom rename, persist `SKIP`, preserve `ASK`, verify checksums, fix native folder/move/speed accounting; skip `.AetherTrash` & deduplicate `stableKey` in `LocalSearchEngine`; synchronize notification sink & skip instant ops; add `cancel(id)` / per-path serialization to `ToolJobRunner`. |
| B13 | **Low** | [x] | `:core:model`, `:core:operations` | `CappedListing` violates `List.equals`/`hashCode`; 5 classes throttle with wall-clock `currentTimeMillis()` (stalls on NTP skew); `FileFormatters` allows control/BiDi chars, unbounded unique-name loop, `extension="."` bug, static cached `Locale`; `TrashItem.remainingDays` overflow; invisible `Trash` queue starvation; `scheduledIds.remove` async window after pause. | Extend `AbstractList` in `CappedListing`; use monotonic `nanoTime()`; harden `FileFormatters` & `remainingDays`; clean `scheduledIds` synchronously before `onComplete`. |

### 8.2 Recycle Bin & Retention (`RecycleBinManager`, `TrashCleanupWorker`, `RecycleBin*`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B14 | **Critical** | [x] | `RecycleBinManager`, `RecycleBinViewModel` | `purgeExpired`, `emptyTrash`, and `permanentlyDelete` don't coordinate with `restoreMutex`/active restores; `emptyTrash` snapshots `stagingIds` outside `binLayoutMutex` — can shred files actively being restored or freshly trashed! | Track `restoringIds`; snapshot `stagingIds`+`restoringIds`, read/delete Room, and `setAside` atomically inside `binLayoutMutex`; exclude `restoringIds` in `permanentlyDelete`/`purgeExpired`; track busy IDs in ViewModel. |
| B15 | **High** | [x] | `RecycleBinManager` | `tryFastMove` uses `ATOMIC_MOVE`/`File.renameTo` which silently overwrites existing files on restore; `File.exists()` returns `false` for dangling symlinks (breaks restore & leaves undeletable containers). | Use `Files.exists(path, NOFOLLOW_LINKS)` everywhere; use non-overwriting move for restore. |
| B16 | **High** | [x] | `RecycleBinManager` | `.AetherTrash` can be trashed via symlink or SAF; `item.originalName` unvalidated on restore (`../`); SAF restore failure cleanup resolves by name and can delete foreign files; parent-is-file unhandled; MediaStore items trapped forever (no alternative destination UI). | Canonicalize `isInsideBin` and block `.AetherTrash` on all providers; validate `originalName`; verify `parentDir.isDirectory`; track created SAF ref for rollback; resolve local parent (or default restore dir) for MediaStore. |
| B17 | **High** | [x] | `RecycleBinViewModel`, `RecycleBinManager` | `emptyTrash()` has no `runCatching` (app crash on error), ignores disk delete failure counts, and deletes Room rows for unmounted SD cards (orphaning GBs forever); `deleteTreeParallel` ignores folder delete errors; SAF folder trash skips space check (`sizeBytes == 0`). | Return `Result<EmptyTrashResult>`, catch in ViewModel, keep Room rows for unmounted volumes, count folder delete failures, check free space on SAF copies. |
| B18 | **Medium** | [x] | `RecycleBinViewModel`, `RecycleProgressOverlay`, `RecycleBinScreen` | Double-tap Restore race; single `_conflict` slot overwritten by concurrent restores; `replaceOnRestore` trashes existing file before checking free space; `RecycleProgressOverlay` stuck on `"Preparing…"` for 0-byte deletes (`files = 0`) and hijacks concurrent restores; `"0 days left"` on expired items & missing parent folder label. | Guard in-flight IDs & queue conflicts; verify space before trashing existing; pass file counts to tracker & avoid downgrading determinate overlay progress; show parent path & `"Expiring soon"`. |

### 8.3 Storage Providers, Permissions & Sharing (`:core:storage`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B19 | **Critical** | [x] | `LocalStorageProvider` | `moveNative(replace = false)` calls `Files.move(..., ATOMIC_MOVE)` after racy `dstFile.exists()` — POSIX `rename(2)` silently overwrites existing files and dangling symlinks. | Check `Files.exists(dst, NOFOLLOW_LINKS)`, avoid `ATOMIC_MOVE` when `!replace`, handle case-only moves and descendant rejection. |
| B20 | **Critical** | [x] | `StorageRegistry`, `LocalStorageProvider` | `pruneDisconnectedDeviceData` wipes ALL SAF and removable-volume favorites, recents, and filters whenever a drive is temporarily ejected, offline, or mounted `MEDIA_MOUNTED_READ_ONLY` (skipped by `AndroidLocalRootDiscoverer`). | Accept `MEDIA_MOUNTED_READ_ONLY`; prune SAF only if URI is no longer in `persistedUriPermissions`; stop auto-deleting removable local favorites on temporary unmount. |
| B21 | **High** | [x] | `PermissionCoordinator` | Android 10 (API 29) never requests/checks `WRITE_EXTERNAL_STORAGE` (`>= Q` instead of `>= R`) — all writes fail with `EACCES`. Android 14+ ignores `READ_MEDIA_VISUAL_USER_SELECTED`. Unchecked `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION` fallback can throw `ActivityNotFoundException`. | Use `>= Build.VERSION_CODES.R` for `WRITE_EXTERNAL_STORAGE`; check `READ_MEDIA_VISUAL_USER_SELECTED` on API 34+; verify `resolveActivity` on fallback intent. |
| B22 | **High** | [x] | `SafStorageProvider` | `resolveChild` lacks `checkFileName` (`../` injection); `externalStorageChild` swallows `SecurityException` as "not found"; `createFile` accepts `.bin` / duplicate extensions (`startsWith("$validated.")`); `listLocations` lacks per-grant `runCatching` (1 broken SAF app blanks ALL storage); `rename` breaks case-only & strips path on no-op; `openOutputStream` fails on cloud docs with `COLUMN_SIZE = NULL`. | Validate names, propagate `SecurityException` & read cursor `COLUMN_DOCUMENT_ID`, check collision before `createFile` & infer real MIME, isolate per-grant calls, fix case-only rename/path, handle `NULL` size on new docs. |
| B23 | **High** | [x] | `LocalStorageProvider`, `MediaStoreStorageProvider`, `StorageRegistry`, `VolumeFileProvider` | `deleteEmptyDirectory` deletes regular files; broken symlinks appear as 0B 1970 files & break `stat`/`rename`/`create`; `FULL_LOCAL` sets `canCreateChild = true` on files & marks `Android/data` writable; MediaStore Documents misses `.docx`/`.xlsx`/`.pptx`/`.json`/`.xml`/`.epub`, Downloads is always empty on API 26–28, `queryRecentFiles` returns directories & `IS_PENDING`/`IS_TRASHED`/hidden-folder files, advertises `canDelete = true` on roots; `StorageRegistry` runs unsynchronized `canonicalPath` inside DataStore's `edit` lock & `resolveShareableUri` runs on Main and hands out invalid URIs for dirs/roots; `VolumeFileProvider.uriFor` allows dirs & app's own `Android/data` folder. | Enforce `isDirectory && !isSymbolicLink` in `deleteEmptyDirectory`; use `NOFOLLOW_LINKS` fallback for broken symlinks; compute accurate `FileCapabilities`; expand MediaStore Documents MIME & API 26–28 Downloads & filter dirs/pending/trashed/hidden; mutex pruning outside DataStore lock; validate `isFile` & reject app-private dir in `VolumeFileProvider`/`resolveShareableUri`. |
| B24 | **Medium** | [x] | `:core:storage` | `deleteRecursivelySafe` recursion can `StackOverflowError`; `rename` rollback only catches `IOException` & allows volume root; `toFileEntry` runs unbounded `file.list()?.size`; `SafStorageProvider.resolveDocument` crashes on non-tree URIs & `getBreadcrumbs` drops intermediate dirs; `observeRecentFiles` keeps deleted rows & fakes `lastModifiedEpochMs`. | Make `deleteRecursivelySafe` iterative; catch `Throwable` on rollback & block root rename; drop eager `file.list()?.size`; guard `DocumentFile.fromTreeUri`; clean missing recents & refresh live metadata. |

### 8.4 Database, File Indexer, Storage Analyzer & Duplicate Finder (`:core:database`, `:core:indexing`, `:feature:storage`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B25 | **Critical** | [x] | `FileIndexer` | `syncDirectory` + `addToAncestors` and `fullScan` run outside any Room transaction — crash/kill mid-sync permanently corrupts folder totals (can go negative) and leaves half-scanned DB marked `isReady = true`. | Wrap `syncDirectory` + `addToAncestors` in `database.runInTransaction`, clamp `addToTotals` to `MAX(0, ...)`, and track full-scan completion explicitly. |
| B26 | **Critical** | [x] | `FileIndexer` | `syncRequestedFolders` checks `!_state.value.isReady` before acquiring `mutex` and permanently discards all folder refreshes during initial `fullScan`. | Check `isReady` inside `mutex.withLock` so refreshes wait for `fullScan` then run. |
| B27 | **High** | [x] | `DuplicateFinder`, `DuplicatesViewModel` | `DuplicateFinder` follows symlinks & never verifies `totalBytesRead == size` or re-stats `mtime`/`size`/`fileKey` after `fullHash` (false-positive duplicate data loss); unserialized `send()` causes backwards progress; 500-size query risks `CursorWindow` OOM. `DuplicatesViewModel`: `removing = false` resets before `enqueue` runs (double-tap duplicate Trash); `selectedPaths` never intersected with surviving `groups` (phantom `"Move N · 0 B"` bar & `"Move 0 items?"`); `pruneMissing` breaks keep-one invariant; delete-during-scan overwritten by next emission; no scan Cancel button. | Verify byte count & re-stat `NOFOLLOW_LINKS` post-hash; serialize `send()` with mutex; cap batch rows; keep `removing = true` until `enqueue` completes; intersect `selectedPaths` & enforce keep-one; block delete during scan & add Cancel button. |
| B28 | **High** | [x] | `FileIndexDao`, `FileIndexer`, `AppPreferencesRepository` | Unchunked `IN (:paths)` in `deepestFolderAmong`/`addToTotals`/`TrashDao.deleteByIds` crashes SQLite at >999 vars; `FileIndexDao.search` returns volume roots (`/storage/emulated/0`) as deletable; DataStore `\u001F`/`\u001D`/`\u001E` delimiter injection/corruption; shallow sync skips modified subfolders (`syncedMtimeMs` ignored); file replacing directory never indexed; `fullScan` marks 0-root scan fresh & `rebuild()` no-ops while scanning; hard links double-counted & `mimeType = null` misclassifies `.tiff`/`.dng`/`.mpg`/`.vcf`/`.sh` as `OTHER`; `IndexedSearch` returns 0 inside hidden dirs, loses truncation after `withoutVanished`, and hardcodes `FULL_LOCAL`. | Chunk `IN` by 500; exclude `parentPath = ''` in `search`; escape DataStore delimiters; check `isListingCurrent` in shallow sync; re-sync parent when dir replaced by file; don't stamp fresh on 0 roots & queue rescan on `rebuild()`; resolve `MimeTypeMap` in `indexRow`; handle hidden scope & `limit + 1` truncation in `IndexedSearch`. |
| B29 | **High** | [x] | `StorageAnalyzer`, `StorageAnalyzerViewModel` | Uncancelled concurrent `reload()` lets slow SD results overwrite Internal Storage; `loadChildren()` runs blocking `File(path).exists()` on Main and can pop wrong folder; `categoryUsage` ignores `includeHidden` while `filesInCategory` hides them (multi-GB category opens blank) & `includeHidden` never updates; `indexedBytes` can exceed `usedBytes`; unmounted volumes show 0/0. | Cancel previous `reloadJob`/`childrenJob`/`categoryJob` & guard `selectedVolume`; move `File.exists()` to IO & verify `currentPath == path`; pass `includeHidden` to `categoryUsage` & collect prefs; clamp usage percentages & filter 0-byte unmounted volumes. |
| B30 | **Medium** | [x] | `:core:database`, `:core:indexing`, `:feature:storage` | `AppPreferencesRepository` flows don't catch transient `IOException`; `MIGRATION_3_4` leaves `generation` fresh while resetting `syncedMtimeMs = 0`; `nameLower` uses default locale (breaks Turkish `tr_TR`); `StorageAnalyzer` delete allows double-tap & leaves stale `currentTotalBytes`; `DuplicateFinder.partialHash` skips tail on 64–128 KB files. | Catch `IOException` on `dataStore.data`; standardize `Locale.ROOT`; track `deletingPaths` & recompute `currentTotalBytes`; fix `partialHash` tail offset. |

### 8.5 Nearby Transfer (`:core:nearby`, `core/nearby/rust`, `feature/transfers/nearby`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B31 | **Critical** | [x] | `core/nearby/rust/src/lib.rs`, `nearvolt-core` | `allow_code_pairing: true` lets any unauthenticated LAN peer kill Receive sessions with one `Bye` packet, spam undismissable dialogs, and leak entries in `pending`. | Set `allow_code_pairing: false` and wrap `pending` removal in a `Drop` guard. (Upstream `nearvolt-core`: pre-auth `Bye` → `Declined`.) |
| B32 | **Critical** | [-] | `nearvolt-core` (pinned crate) | Pre-auth 64 MiB `read_msg` × 32 concurrent handshakes = 2 GiB unauthenticated OOM crash (`protocol.rs:29, 167`, `receiver.rs:33, 220`). | Upstream `nearvolt-core` fix required: cap pre-auth handshake reads to `<= 8 KiB` and read incrementally. |
| B33 | **Critical** | [x] | `NearbyController`, `WifiDirectLink` | Crafted QR/NFC ticket with invalid Wi-Fi Direct SSID/passphrase throws uncaught `IllegalArgumentException` in `WifiP2pConfig.Builder` on Main → crash. | Validate SSID (`^DIRECT-[A-Za-z0-9]{2}`, `<= 32`B), passphrase (`8..63` ASCII), frequency (`> 0`), and wrap `WifiDirectLink` calls in `runCatching`. |
| B34 | **Critical** | [x] | `NearbyController`, `lib.rs` | `queue()` has no session binding: if session 1 disconnects and session 2 connects while `walk()` runs, files are silently sent to the **wrong recipient**. | Bind `session: u64` in Rust `Sending` and require matching `session` in `queue`/`disconnect`/`cancelBatch`/`skipFile` and Kotlin state updates. |
| B35 | **Critical** | [-] | `nearvolt-core` (pinned crate) | `TransferState::skip()` doesn't check `slot.finishing`, racing `save()` to abort batch or underflow `remaining_files` (`u64::MAX` hang); `free_name()` + `fs::rename()` parallel-stream TOCTOU overwrites files. | Upstream `nearvolt-core` fix required: check `slot.finishing` in `skip()`, and serialize `free_name()` + rename under a mutex. |
| B36 | **High** | [x] | `NearbyController`, `WifiDirectLink`, `NearbyService`, `TapToPair`, `NearbyEngine`, `lib.rs`, `CodeScanner` | `startReceiving` re-enables NFC & leaks P2P AP if sender connects during `createGroup()`; cross-session `cleanUp()` / double `connect()` races nuke new sessions; `end()` calls `removeGroup()` before `Bye` flushes (5-min peer reconnect hang); `prepare()`/`receive()`/`connect()`/`mkdirs()` run JNI+disk on Main outside `attempt {}`; `NearbyNative_nextEvent` lacks `catch_unwind`, JNI pending-exception/null NPE, 100% CPU spin on `null`, Rust poisoned mutexes; `PathOpener` lacks `O_NOFOLLOW` & `walk()` drops symlinks/errors silently; `WifiDirectLink` dead channel (`ChannelListener = null`), poll-timeout orphaned groups, destroying other apps' P2P groups without permission check, hardcoded `192.168.49.` teardown, nullable `WifiP2pGroup` NPE & negative `frequency`; `NearbyService` stuck ongoing notification on failed start, nullable `getSystemService()` NPEs, `onDestroy` race, WakeLock/WifiLock dropped during `RECONNECTING`; `CodeScanner` no in-flight guard/loading UI, 300ms grace drops valid scans, errors >= 1.5s swallowed. | Fix all Kotlin + `lib.rs` defects directly: `phase == READY && !everConnected`, single `setupJob`+`attemptId`, defer `removeGroup`, offload JNI/disk to `Dispatchers.IO` inside `attempt {}`, `catch_unwind`+exception clear+poison recovery+`O_NOFOLLOW` in `lib.rs`, break on `null` in `NearbyEngine`, `WifiDirectLink` channel listener+mutex+null-safe+ownership+interface subnet check, `NearbyService` cancel notification+null-safe+locks in `RECONNECTING`, `CodeScanner` `isScanning`+error-code check+1500ms grace. |
| B37 | **Medium** | [x] | `:core:nearby`, `NearbySection`, `AetherQrCode` | `savedBefore` async race & cross-session wipe; `end()` omits `cancelUnfinished()` & `COMPLETED` ignores `event.totalFiles`; `TapToPair` APDU error treated as EOF, mid-tap hybrid ticket corruption & duplicate binder callbacks; `Settings.Panel.ACTION_WIFI` uncaught `ActivityNotFoundException` & over-restrictive `switchesOff()`; SAF-only Browser Send opens empty scanner; bogus GB/s speed spike on resume, stale `peer` after decline, sticky `notice`, stale `confirm`; `AetherQrCode` crashes on empty/oversized input & encodes on Main. | Await/session-bind `savedBefore`; call `cancelUnfinished()` & update totals on `COMPLETED`; fix `TapToPair` EOF/snapshot/debounce; catch `ActivityNotFoundException` on Wi-Fi intent & gate `LOCATION` on granted permission; check local files before setting `NearbyEntry.SEND`; fix speed baseline/`peer`/`notice`/`confirm`; guard & offload `AetherQrCode`. (Upstream `nearvolt-core`: `.nvpart` `ENAMETOOLONG`, `sweep_stale`, `local_addrs`, unbounded `readers`.) |

### 8.6 PDF, Archive & Viewers (`:core:pdf`, `:core:archive`, `:feature:viewer`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B38 | **Critical** | [x] | `PdfEngine`, `PdfViewerViewModel` | `reorderPages` accepts partial page lists with `inPlace = true`, permanently deleting omitted pages with zero warning. | Enforce strict permutation (`size == total && toSet().size == total`) in `reorderPages`. |
| B39 | **Critical** | [x] | `PdfEngine` | `reorderPages` on an encrypted PDF writes into an unprotected `PDDocument` and overwrites the file in plaintext! (`splitPdf` also strips encryption silently.) | Re-apply `out.protect(protection(password))` in `reorderPages` when `doc.isEncrypted && password.isNotEmpty()`. |
| B40 | **Critical** | [x] | `PdfEngine` | `rotatePages` 100% fails on every encrypted PDF (`COSWriter` throws `IllegalStateException`, misreported as "file may be damaged"). | Re-apply `doc.protect(protection(password))` before `doc.save(part)` when encrypted with password (or report clear message for owner-password-only). |
| B41 | **Critical** | [x] | `PdfViewerViewModel` | `openInternal` reads `pdfRenderer.pageCount` outside `rendererMutex` (`IllegalStateException: Already closed`), leaks `PdfRenderer`+`PFD` if cancelled waiting on `rendererMutex`, and doesn't cancel prior `openJob`. | Read `pageCount` inside `rendererMutex.withLock`, guarantee cleanup if not handed off, cancel prior `openJob`. |
| B42 | **Critical** | [x] | `AetherAppRoot`, `PdfViewer*`, `TextViewer*`, `ArchiveViewer*` | Activity-scoped `hiltViewModel()` never calls `onCleared()` on Back: leaks `PdfRenderer`/`PFD`/1/8-heap `pageCache`, bypasses PDF password prompt on reopen, resurrects discarded text edits, and lets `a.zip` extraction corrupt `b.zip`'s screen. | Provide a scoped `ViewModelStoreOwner` per full-screen route (cleared when popped) and key viewer `load()` on `(path, lastModified, length)` with per-file job cancellation. |
| B43 | **Critical** | [x] | `ArchiveEngine` | Inode/cluster bomb (500k × 1-byte files = 2–64 GB on disk) completely bypasses 32 MB free-space check & 64 MB ratio check; first 32 MB writes with zero upfront space check. | Check `usableSpace` before entry 0 and every 1,000 entries, counting minimum 4 KB block overhead per entry. |
| B44 | **Critical** | [x] | `TextViewerViewModel` | Typing while `save()` runs marks newer unsaved edits as clean (`isDirty = false`) and exits edit mode — silently losing edits. | Track `isSaving` (disable editor while saving) and clear `isDirty`/`isEditing` only if `currentFile == file && _uiState.value.content == text`. |
| B45 | **High** | [x] | `PdfEngine`, `PdfTrailerInspector`, `PdfViewer*` | In-place PDF edits overwrite while `PdfRenderer` holds open FD + no `isBusy` guard + missing `FileChangeNotifier`; `PdfTrailerInspector` fails on `% >>` comments & `/#45ncrypt` hex escapes; `mergePdfs`/`imagesToPdf` accept `password = ""` creating unlockable PDFs; `imagesToPdf` ignores EXIF, squashes panoramas, blacks out transparent PNGs, crashes on OOM; `decryptedViewCopy` race/invalidation/plaintext & `PDFBox*.tmp` leaks; `PdfViewerScreen` zoom clips edges with zero pan & overlaps pages, blank loading state. | Close renderer before in-place edit, add `isBusy` guard & `FileChangeNotifier`; fix `PdfTrailerInspector` comments/hex; reject empty non-null password; apply EXIF/aspect/alpha/OOM handling in `imagesToPdf`; isolate PdfBox scratch dir & evict `viewCopies` on save/close; fix PDF zoom+pan & loading/empty states. |
| B46 | **High** | [x] | `ArchiveEngine`, `ArchiveViewer*` | `ArchiveViewerScreen` password dialog never closes during/after extraction (`needsPassword` never cleared); wrong password on header-encrypted `.7z` (`-mhe=on`) shows "damaged" instead of `WrongPassword`; cancelling 7z password shows fake `"Archive is empty"`; `extractZip4j` `target.delete()` can delete unrelated file; eager `mkdirs()` & no partial rollback; `compressToZip` packs `destinationZip` into itself, silently ignores `password = ""`, follows nested file symlinks, leaves errors unmapped; `FileInputStream` FD leak on corrupt `.tar.*`/`.gz`/`.bz2`/`.xz`/`.zst`. | Clear `needsPassword = false` on extract & save `currentPassword`; map `.7z` bad header decrypt to `WrongPassword` & show Unlock state; remove `target.delete()`; lazy `mkdirs()` + rollback on newly created dir; exclude `destinationZip`/`.aetherpart`/file symlinks & validate password in `compressToZip`; nest `.use { }` on `FileInputStream`. |
| B47 | **High** | [x] | `TextViewer*`, `TextContent`, `ImageViewerScreen`, `ViewerRouter`, `AetherTextFields` | Growing text file past 256 KB & pressing Back traps unsaved edits permanently; `rememberSyncedTextFieldState` copies 500 KB/keystroke & can overwrite typing/yank cursor; CRLF corruption, UTF-32LE misdetected as UTF-16LE, <8B UTF-16 & `\r`-only bugs; `ViewerRouter` dead `.gitignore`/`.env` & skips `.avif`/`.ico`/MIME; `ImageViewerScreen` stale `preview` makes error state unreachable, unbounded pan, API 26–27 EXIF ignored, uncaught OOM. | Allow Save when `isDirty` & re-entering edit when `isDirty`; preserve CRLF on save, detect UTF-32 BOM, split `\r`; fix `ViewerRouter` dotfiles/MIME/`.avif`/`.ico`; fix `ImageViewerScreen` `if (img != null) img.bitmap else preview`, clamp pan + double-tap reset, apply API 26–27 EXIF & catch OOM. |
| B48 | **Medium** | [x] | `:core:pdf`, `:core:archive`, `:feature:viewer` | `rotatePages` out-of-range/non-90°, `PageRangeParser` unbounded output, case-sensitive `.pdf`, missing `ensureActive()` before `commit`; `ArchiveEngine.inspect` skips validating `.gz`/`.bz2`/`.xz`/`.zst`, `\` paths, 7z anti-items, TAR special nodes, `sumOf` overflow, dangling symlink in `childDirectory`; `TextViewer` writability check, `FileChangeNotifier`, live subtitle size, Find next/prev/scroll/whitespace; `ImageViewer` EXIF dialog polish. | Validate degrees/ranges/cap in PDF; probe single-stream headers, normalize `\`, skip anti-items/special nodes, `NOFOLLOW_LINKS` in Archive; check `canWrite()`, notify changes, improve Find & EXIF dialog. |

### 8.7 Browser, Dual-Pane, Transfers UI & App Shell (`:feature:browser`, `:feature:transfers`, `:app`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B49 | **Critical** | [x] | `AetherAppRoot`, `TransfersScreen`, `BrowserScreen` | Transfer `ConflictResolutionDialog` only renders inside `BrowserScreen` — switching to `Transfers` (or any other screen) during a conflicting copy/move deadlocks the transfer forever! | Move `ConflictResolutionDialog` to `:core:designsystem` and render globally in `AetherAppRoot` observing `operationEngine.pendingConflict`. |
| B50 | **Critical** | [x] | `BrowserScreen` | Rotating/collapsing dual-pane while `activePane == SECONDARY` leaves `SECONDARY` active while rendering `PRIMARY` — Back, FAB Paste/Create, and **Delete** execute on the invisible pane! | Reset `activePane = PaneId.PRIMARY` when `!showDualPane` and derive `effectiveActivePaneId`. |
| B51 | **Critical** | [x] | `data_extraction_rules.xml`, `backup_rules.xml`, `NearbyController` | Android 12+ Device-to-Device transfer ignores `allowBackup="false"` and only excludes `database`, leaking Nearby's private Ed25519 key (`files/identity.bin`), `nearby-journals/`, DataStore preferences, `aether_updater.xml`, and `last-crash.txt` to a new device! | Exclude `root`, `file`, `database`, `sharedpref`, `external` in both `<cloud-backup>` and `<device-transfer>`, and store `identity.bin` in `noBackupFilesDir`. |
| B52 | **High** | [x] | `BrowserViewModel`, `BrowserScreen`, `DragToSelect` | Ghost `"0 selected"` bar with enabled Delete/Move/Send (vacuous `.all {}`) & resurrected hidden selections; Right Pane `"Locations"` opens in Left Pane; impossible to focus empty Right Pane; cold-start `init` vs `openExternalTarget` race; `toolBusyMessage` stuck forever on null `filesOf` & clobbered by concurrent tools; `DragToSelect` continuous float key causes hyperspeed scroll; newly created files vanish 220ms after typing in search (stale index overwrites live matches); Local↔MediaStore cache desync. | Prune `selectedKeys` against `visibleEntries` & guard `selected.isNotEmpty()`; route drawer selection to `activePane`; make pane header/background focusable; serialize cold-start init; observe `toolJobs.running`; key auto-scroll on boolean `!= 0f` + `withFrameNanos`; merge live child matches in nested search; cross-invalidate Local & MediaStore caches. |
| B53 | **High** | [x] | `AetherAppRoot`, `MainActivity` | Composition-time `navigateBack()`/`onOpenFileExternal()` double-pops back stack; switching `Browse → Transfers → Browse` resets Browse to root; Archive Viewer → Open Folder inverts back stack (`VIEWER` beneath `BROWSE`); `pendingBrowseTarget` lost on process death; cold launch double permission dialog (`POST_NOTIFICATIONS` + Allow access); Activity-scoped `Duplicates`/`Search`/`StorageAnalyzer` ViewModels leak background scans forever. | Move route fixups into `LaunchedEffect`; increment `browseRequestId` only on Browse re-tap; pop `VIEWER` when opening folder; save `pendingBrowseTarget`; defer `POST_NOTIFICATIONS` until after first-run dialog; scope full-screen route ViewModels so `onCleared()` fires on Back. |
| B54 | **Medium** | [x] | `BrowserScreen`, `BrowserDialogs`, `TransfersViewModel`, `TransfersScreen`, `DragToSelect`, `AetherApplication` | `isSearchActive` desyncs on rotation/subfolder/dual-pane; `openDirectory` sort/filter/breadcrumb/capability races; `create*`/`renameEntry` yank user back & dialog double-submit; `FileToolRules` shows write tools in read-only folders & async PDF probe shifts `Delete` mid-tap; dual-pane `transferSelectionToOtherPane` ignores `canCreateChild`; `ToolOutputDialog` `.zip`/`.pdf` dotfiles & stale `confirmPassword`; `ConflictResolutionDialog` key collision & scrim silent skip; `DragToSelect` can't deselect, intercepts `⋮`/fling-stop, grid X offset; Grid view lacks `⋮` menu; `TransfersViewModel` leaks failed create/rename ops for 7 days; `StateFlow<String?>` snackbar drops duplicates; `inspectProperties` race; `last-crash.txt` written to external storage on Android 11+ (readable over USB/other file managers); `MainActivity` `onCreate` re-triggers update check on config change & `DayNight` theme mismatch. | Fix state/race/UX issues across Browser, Transfers, Dialogs, `DragToSelect`, `AetherApplication` (internal `filesDir` crash log + `onTrimMemory`), and `MainActivity` (`savedInstanceState == null` + Light theme). |

### 8.8 Self-Updater (`AppUpdater.kt`, `AetherUpdateCard.kt`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B55 | **Critical** | [x] | `AppUpdater` | `info.version` interpolated directly into `File(downloads, "aether-files-${info.version}.apk")` without sanitization; `part.renameTo(target)` runs **before** `verifyApk()` → path traversal in `update.json` overwrites arbitrary private app files (`databases/aether_files.db`, etc.). | Name cached APKs solely by `info.versionCode` (`"update-${info.versionCode}.apk"`) and assert canonical containment inside `downloads`. |
| B56 | **High** | [x] | `AppUpdater` | Fail-open APK signer check (`if (incoming.isNotEmpty() && installed.isNotEmpty() && ...)`): unsigned or unreadable-signature APKs pass verification! Multi-signer packages need exact set equality. | Fail closed (`incoming.isEmpty() || installed.isEmpty()`) and enforce exact set match for multi-signer packages. |
| B57 | **High** | [x] | `AppUpdater` | Unvalidated `downloadUrl` allows cleartext `http://` on API 26–27 or arbitrary hosts/schemes (`ClassCastException`), unencoded `tag_name`, missing HTTP 200 check, unbounded `.readText()` & APK download size. | Enforce `https://` + GitHub host allowlist on every redirect hop (`instanceFollowRedirects = false`), check HTTP 200, URL-encode `tag_name`, validate `sha256` regex, cap JSON (256 KB) & APK size + free space check, set `usesCleartextTraffic="false"`. |
| B58 | **High** | [x] | `AppUpdater` | `STATUS_PENDING_USER_ACTION` calls `context.startActivity()` from `BroadcastReceiver`, silently blocked by Android 10+ BAL when backgrounded → UI stuck in `Installing` for 5 minutes! Also `PackageInstaller` session, `UpdateReceiver.waiting`, and `UpdatedReceiver` prefs leak on exception/timeout. | Post a high-priority notification with `confirmIntent` `PendingIntent` fallback; abandon sessions & clean `UpdateReceiver.waiting` + `UpdatedReceiver.forgetUpdate` in `try/catch/finally` and sweep `mySessions` in `cleanUp()`. |
| B59 | **High** | [x] | `AppUpdater` | Concurrent `checkForUpdate(silent = true)` finishes during active `installUpdate()` and overwrites `_state` back to `Available` while `installing == true` (tapping Update does nothing). | Guard `checkForUpdate` with cancellable `checkJob`, cancel on `installUpdate()`, and check `!installing.get()` before mutating `_state`. |
| B60 | **Medium** | [x] | `AppUpdater`, `AetherUpdateCard`, `HomeScreen` | TOCTOU between SHA-256 check and `session.openWrite`; `isBusy()` misses `TextViewerViewModel.save()` & isn't re-checked right before `session.commit()`; `init { cleanUp() }` does sync disk/APK I/O on Main; `rememberUpdateInstaller` uncaught `ActivityNotFoundException` & silent permission denial; Home `"Later"` button does nothing on `Error(retryInfo != null)`; Settings hides `"Check again"` on `Error(retryInfo != null)`; partial `.apk.part` leak & 0% bar on unknown `Content-Length`. | Hash while streaming into `session.openWrite`; route text save through `ToolJobRunner` & re-check `isBusy()`; run `cleanUp()` on IO; catch `ActivityNotFoundException`, fix Home `"Later"` & Settings `"Check again"`, delete `.part` on failure. |

### 8.9 Home, Search, Settings & DesignSystem (`:feature:home`, `:feature:search`, `:feature:settings`, `:core:designsystem`)

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B61 | **High** | [x] | `HomeViewModel` | Uncancelled concurrent `refresh()` storms (on mount + every `FileChangeNotifier` event) hammer `listAllLocations()`/`pruneDisconnectedDeviceData()` and let slower stale refreshes overwrite fresh state. | Cancel prior `refreshJob` and debounce/conflate `changeNotifier.changes`. |
| B62 | **High** | [x] | `SearchViewModel` | Uncaught exceptions in `scheduleSearch()` crash the app or leave `isSearching = true` forever; stale results clickable during debounce; ignores `FileChangeNotifier`; silently hides 500-result truncation & `scannedCount`; `clearRecentSearches()` unwired. | Add `try/catch(CancellationException)/catch` in `scheduleSearch`, expose `isTruncated` & `scannedCount`, observe `FileChangeNotifier`, wire clear history button. |
| B63 | **High** | [x] | `ToolsAndSettingsScreen`, `SettingsViewModel` | Complete absence of SAF Grant Management UI (Add/View/Revoke) despite core SAF support; `setDefaultSort` race reverts rapid Field+Direction taps; permanent permission denial on API 26–29 gives zero feedback; `ToolTile` clips text without ellipsis. | Wire SAF Add/List/Revoke UI; split `setDefaultSortField`/`setDefaultSortDirection`; add settings fallback & ellipsis. |
| B64 | **High** | [x] | `AetherFileThumbnail`, `AetherApplication` | `ImageDecoder` div-by-zero when `width == 0 || height == 0` & uncaught `OutOfMemoryError`; `CachedThumbnail` ignores `fileSize` (stale thumbnails / negative-cache poisoning on same-second overwrites); `peekCachedThumbnail` does Main-thread `cache.snapshot()` with no freshness check; API 26 `decodeVideoFrame` leaks unrecycled 33 MB 4K bitmaps; no `onTrimMemory()` eviction; `ThumbnailUtils` ignores coroutine cancellation. | Guard `<= 0` dims & catch OOM; store `fileSize` in `CachedThumbnail`, skip negative cache for brand-new writes, verify freshness in `peekCachedThumbnail`; recycle `source` in `scaleToFit`; hook `onTrimMemory()` in `AetherApplication`; pass `CancellationSignal` to `ThumbnailUtils`. |
| B65 | **Medium** | [x] | `AetherDialogs`, `AetherUpdateCard`, `AetherComponents`, `HomeScreen` | `AetherDialog` lacks `imePadding()` + `verticalScroll()` (buttons clipped behind keyboard); `AetherUpdateCard` squeezes text on narrow/large-font screens; `0.dp` `LocalMinimumInteractiveComponentSize` breaks 48dp accessibility touch targets; missing `TextOverflow.Ellipsis` on `AetherPill`/`AetherOperationProgressCard`/`AetherRecentSearchRow`; `AetherBreadcrumbBar` keys on `segments.size` instead of `segments`; Home misses Nearby active card & MediaStore recents lack thumbnails/built-in viewer. | Add `imePadding().verticalScroll(...)` to `AetherDialog`; stack `AetherUpdateCard` buttons cleanly; add ellipsis & fix breadcrumb key; surface Nearby on Home. |

### 8.10 Cross-Cutting Concurrency, Build, ProGuard & Test Blind Spots

| ID | Sev | Status | Area | Finding & How to Break | Solution |
|---|---|---|---|---|---|
| B66 | **High** | [x] | Systemic (15+ files) | `runCatching` / `catch (Exception)` inside `suspend` functions swallows `CancellationException` (`TrashCleanupWorker` → spurious `Result.retry()`, `CodeScanner.prepareScanner` → launches scanner after cancel, `LocalStorageProvider.delete`/`listChildren`, `ChecksumCalculator`, `RecycleBinManager`, `SafStorageProvider.registerTreeGrant`, `FileIndexer`, `AppUpdater`, ViewModels). | Add `runSuspendCatching` in `:core:model` and rethrow `CancellationException` everywhere. |
| B67 | **Medium** | [x] | `proguard-rules.pro`, `app/build.gradle.kts`, `ci.yml`, `EngineAttackTest` | `proguard-rules.pro` has `-dontwarn org.bouncycastle.**` without `-keep` (risks crashing encrypted PDFs in R8 release); `app/build.gradle.kts:64` resolves `storeFile` against `:app` instead of `rootProject`; `ci.yml` never builds Release/R8, `cargo test`, or secondary ABIs; `EngineAttackTest` silently skips instead of `Assume.assumeTrue`; redundant double-`@Singleton` on Hilt `@Binds`; `StorageAnalyzerScreen.kt:79` `!!`. | Add BouncyCastle & `NearbyNative` keep rules; use `rootProject.file(releaseKeystore)`; add Release/R8 & `cargo test` to CI; fix `EngineAttackTest` assumptions, Hilt `@Binds`, and `!!`. |

### 8.11 Verification Log (Waves 1–5)

- **Resolved:** 65 of 67 grouped findings (`B01`–`B31`, `B33`–`B34`, `B36`–`B67`).
- **Upstream (`nearvolt-core` pinned crate):** 2 findings (`B32`, `B35`) remain tracked as `[-]` because they reside inside the external pinned Rust dependency.
- **Automated Verification (2026-12-26):**
  - `.\gradlew.bat :core:model:test testDebugUnitTest lintDebug --no-daemon --console=plain` — **PASSED** (all 18 modules + new regression tests for `AtomicFileWriter`, `OperationProgress`/`TrashItem`/`ConflictPrompt`, `PageRangeParser`, `PdfTrailerInspector`, `WifiDirectLink`, and `FileToolRules`).
  - `cargo fmt --check && cargo clippy --locked --all-targets -- -D warnings && cargo test --locked` in `core/nearby/rust` — **PASSED** (zero warnings).
  - `.\gradlew.bat assembleDebug assembleRelease "-Paether.abis=arm64-v8a" --no-daemon --console=plain` — **PASSED** (Debug APK + full R8 Release APK + Rust `cargo-ndk` cross-compile).
  - `git status --porcelain core/database/schemas` — **CLEAN** (zero unintended Room schema drift).

