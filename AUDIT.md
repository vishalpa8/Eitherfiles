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
| `:core:archive` | ZIP (Zip4j, AES), 7Z/TAR/GZ/BZ2/XZ/ZST (Commons Compress), zip-slip and bomb guards | 820 | 256 | `ArchiveEngine.kt` |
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
| `<external files dir>/last-crash.txt` | Last crash stack trace | `AetherApplication.kt:42-53` |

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
