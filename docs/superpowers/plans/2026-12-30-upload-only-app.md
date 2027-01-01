# TeleDrive Upload (upload-only APK) + faster encrypted uploads — Implementation Plan

> **Spec:** `docs/superpowers/specs/2026-12-30-upload-only-app-design.md`
> **Branch:** `feat/upload-only-app` (base `2819a2e`, `master` stays clean)
>
> **Verification constraint:** no local Gradle / Android SDK. Every task adds or updates JVM
> unit tests under `shared/src/desktopTest` or `ui/src/desktopTest`; compilation and tests are
> verified on GitHub Actions (`gh workflow run build.yml` / `./gradlew` jobs in CI, ~4–7 min).
> Before pushing, run a lightweight static sanity pass (`git diff --check`, grep for stale
> `FileParts.PART_SIZE` / `countFor(` call sites, fast-forward compile of edited Kotlin via
> careful review). Never claim a task passes before the CI run for that push is green.

## Goal

1. Ship a second installable Android app, **TeleDrive Upload** (`applicationId
   com.drdisagree.teledrive.upload`), that reuses the shared engine for upload/backup only:
   onboarding, pick/share files → upload, backup folders + auto-backup, queue, upload settings,
   encrypted-drive guard. No browser/gallery/search/notes/trash/preview/download/sync/updates.
2. Make encrypted uploads faster **for both apps**: 8 crypto workers (`StreamCrypto`), default
   split part size 256 MiB for new files while legacy 512 MiB split files remain compatible and
   resumable, per-file `partSizeBytes` stored in DB v31, manifest `ps` still = that part's
   plaintext size, verifier content-samples only part 0 of split uploads.

## Architecture invariants (do not break)

- `TDE1` v1 and `TDE2` part encryption formats and caption manifest schema unchanged.
- `ps` in manifest = plaintext size of *that* part (last part smaller); `partOffset` = plaintext
  offset; `partCount` = total parts. `PartUploader` keeps writing `partSize = plainSize`.
- Existing 512 MiB split files (in DB, in manifests with `ps = 512 MiB`, or damaged legacy
  splits) keep using `LEGACY_PART_SIZE` for offsets/index/resume. New split uploads use
  `DEFAULT_PART_SIZE` (256 MiB) and persist `files.partSizeBytes`.
- Full flavor behavior and identity unchanged (`com.drdisagree.teledrive`, label TeleDrive, icon).

---

## Phase 1 — Shared engine (both flavors)

### Task 1: Parameterize `FileParts` + upload plan

**Files**
- Modify `shared/src/commonMain/kotlin/com/drdisagree/teledrive/core/transfer/FileParts.kt`
- New `shared/src/desktopTest/kotlin/com/drdisagree/teledrive/core/transfer/FilePartsTest.kt`

**Steps**
1. Add constants: `DEFAULT_PART_SIZE = 256L * 1024 * 1024`, `LEGACY_PART_SIZE = 512L * 1024 * 1024`,
   keep `@Deprecated("Pass an explicit part size") const val PART_SIZE = LEGACY_PART_SIZE`.
2. Parameterize with default `partSize: Long = LEGACY_PART_SIZE` so legacy callers compile:
   - `countFor(sizeBytes, partSize)` — `ceil(size/partSize).coerceAtLeast(1)`
   - `offsetOf(partIndex, partSize)`
   - `sizeOf(partIndex, totalSize, partSize)` (keep existing 3-arg order `(index, totalSize, partSize)`)
   - `indexOf(plainOffset, partSize)`
   - `splits(sizeBytes, limitBytes)` unchanged (`size > limit`)
   - `asFirstPart(manifest, partCount = countFor(manifest.sizeBytes, partSize), partSize)` —
     explicit `partSize` required in production; callers pass per-file size.
3. Add pure plan:
   ```kotlin
   data class UploadPlan(val split: Boolean, val partSize: Long, val partCount: Int)
   fun planUpload(
       existingPartCount: Int?,
       hasRemoteCopy: Boolean,
       storedPartSize: Long?,
       uploadSize: Long,
       limitBytes: Long
   ): UploadPlan
   ```
   Rules (spec):
   - Existing split (`existingPartCount > 1` or `storedPartSize != null`): always split,
     `partSize = storedPartSize ?: LEGACY_PART_SIZE`, `partCount = countFor(uploadSize, partSize)`.
   - Existing single document (`hasRemoteCopy`, not split): split only when
     `uploadSize > limitBytes`, using `LEGACY_PART_SIZE`; else single (`split=false, partCount=1`).
   - New upload: split when `uploadSize > minOf(DEFAULT_PART_SIZE, limitBytes)`; then
     `partSize = minOf(DEFAULT_PART_SIZE, limitBytes)`, `partCount = countFor(uploadSize, partSize)`;
     else single document.
   - `partSize` for single-document plans = `DEFAULT_PART_SIZE` (unused by offsets).
4. Tests: arithmetic at 256/512 MiB boundaries, last-part size, `indexOf`, `asFirstPart`
   (`ps` for part 0 at 256 MiB), every `planUpload` branch (new small, new 300 MiB on 2 GiB limit,
   limit < 256 MiB, existing split persisted 256, damaged split fallback 512, existing single doc
   ≤ limit, existing single doc > limit).

### Task 2: `StreamCrypto` 8 workers

**Files**
- Modify `shared/src/jvmCommonMain/kotlin/com/drdisagree/teledrive/core/crypto/StreamCrypto.kt`
- Add assertion in an existing/new JVM test (`StreamCryptoTest` or `EncryptedUploadRoundTripTest`)
  that `MAX_PARALLEL_WORKERS == 8` and executor thread name prefix config unchanged.

**Steps**
1. `MAX_PARALLEL_WORKERS = 8`; pool size uses the constant; per-call workers stay
   `availableProcessors().coerceIn(1, MAX_PARALLEL_WORKERS)`.
2. Verify parallel seal path still produces byte-identical output and single-worker path works.

### Task 3: DB v31 — `files.partSizeBytes`

**Files**
- `shared/src/commonMain/kotlin/com/drdisagree/teledrive/data/local/entity/FileEntity.kt`:
  add `val partSizeBytes: Long? = null`.
- `shared/src/commonMain/kotlin/com/drdisagree/teledrive/data/local/database/TeleDriveDatabase.kt`:
  version 30 → 31.
- `.../database/Migrations.kt`: `MIGRATION_30_31 = object : Migration(30, 31) { ALTER TABLE files
  ADD COLUMN partSizeBytes INTEGER }`.
- `shared/schemas/com.drdisagree.teledrive.data.local.database.TeleDriveDatabase/31.json`:
  derive from `30.json` with the new column (identity hash placeholder is regenerated/checked by
  Room; run locally impossible — update checksum deterministically as Room does, i.e. leave
  `31.json` accurate and verify via CI `room.schemaLocation` check if present; if Room fails with
  hash mismatch in CI, fix from the CI error message).
- Register migration in:
  - `android/src/main/java/com/drdisagree/teledrive/data/local/database/DatabaseModule.kt`
  - `desktop/src/main/kotlin/com/drdisagree/teledrive/desktop/di/DesktopModules.kt`
  - `shared/src/desktopTest/.../LegacyDatabase.kt`
  - `shared/src/desktopTest/.../ReleaseUpgradeMigrationTest.kt`
- DAO: ensure `FileDao` upsert/insert/update flows copy `partSizeBytes` (entity copy is automatic
  in Room `@Upsert`/`@Insert(onConflict=REPLACE)`; check any partial `UPDATE` statements).

**Tests**
- Extend `ReleaseUpgradeMigrationTest` (or add `Migration30To31Test`) to migrate a v30 DB with a
  file row and assert `partSizeBytes` is null and row intact.
- Add `PartSizeRoundTripTest` in `shared/src/desktopTest` inserting/reading `partSizeBytes`.

### Task 4: Per-file part size through upload/download/sync/verify

**Files**
- `.../core/transfer/PartUploader.kt`: add explicit `partSize: Long` parameter; use it for
  `countFor`, `offsetOf`, `sizeOf`, and compute `partSize = plainSize` in manifest; resume check
  compares recorded part offsets/sizes/mtime as today (parts already sized for legacy stay valid).
- `.../core/transfer/TransferExecutor.kt`:
  - Compute plan via `FileParts.planUpload(entity.partCount, hasRemoteCopy = entity.messageId != null,
    entity.partSizeBytes, sourceFile.length(), uploadLimit)` where `uploadLimit` is the effective
    upload cap (use existing limit source; for single-document limit respect `TelegramLimits`).
  - `willSplit = plan.split`; `hashDuringSeal = encrypt && !willSplit`; pass `plan.partSize` to
    `uploadInParts` / `PartUploader`; persist `partSizeBytes = plan.partSize` on the entity when
    split (before/with remote mapping save), keep `null` for single docs.
  - Download cache check `minOf(size, partSize)` derived per-file (use `entity.partSizeBytes ?:
    LEGACY_PART_SIZE` when split).
- `.../data/repository/TransferRepositoryImpl.kt`: replace `minOf(entity.sizeBytes,
  FileParts.PART_SIZE)` scratch calculations with per-file part size
  (`entity.partSizeBytes ?: FileParts.LEGACY_PART_SIZE`, single docs use full size).
- `.../data/repository/FileManifestPublisher.kt`: `manifestOf` passes per-file part size
  (`entity.partSizeBytes ?: LEGACY_PART_SIZE`) to `FileParts.asFirstPart`.
- `.../data/repository/SyncRepositoryImpl.kt`:
  - Derive part size for a split file from part 0 manifest `ps` when `manifest.isPart &&
    partIndex == 0 && partCount > 1` (validate `ps in 1..LEGACY_PART_SIZE` and partCount matches);
    persist into `reconcile(...)` full entity copy and `applySnapshot`.
  - Damaged split (no readable first-part manifest) falls back to `LEGACY_PART_SIZE`.
  - `applySnapshot` `asFirstPart` call uses derived per-file part size.
  - Rename/move/caption/stream/download/resume paths keep using stored `partSizeBytes` (grep for
    `FileParts.` in shared/src/jvmCommonMain and replace global assumptions).
- `.../core/transfer/UploadVerifier.kt`: for `isPart && partCount > 1`, `getDocument` every part
  (size check) but content-sample (1 MiB) only part 0; single-document unchanged.

**Tests** (add to `shared/src/desktopTest/.../core/transfer` & `.../data/repository`)
- `PartUploader` new 600 MiB file → 3 parts at 256/256/88 MiB, captions `ps` respectively.
- Legacy 512 MiB file with stored `partSizeBytes = 512 MiB` resumes with 512 MiB offsets.
- `SyncRepositoryImpl` partial sync of first part with `ps = 256 MiB` persists
  `partSizeBytes = 268435456`; damaged split falls back to 512 MiB.
- `FileManifestPublisher` builds part-0 manifest with `ps` of part 0 (256 MiB) and correct
  `pc/po`.
- `UploadVerifier` split test: part 1 size mismatch fails; part 1 content not sampled (fake
  telegram counts `downloadFile` calls only for part 0 / 1 MiB).
- `TransferRepositoryImpl` scratch validation for 300 MiB new encrypted upload asks 256 MiB
  scratch, legacy 600 MiB split asks 512 MiB.

---

## Phase 2 — Android upload flavor, CI, shared import coordinator

### Task 5: Product flavors, identity, icon, manifest

**Files**
- `android/build.gradle.kts`:
  - `flavorDimensions += "edition"`; `productFlavors { create("full") { dimension = "edition";
    applicationIdSuffix not set; versionNameSuffix "" }; create("upload") { dimension =
    "edition"; applicationId = "com.drdisagree.teledrive.upload" } }`.
  - Keep `defaultConfig.applicationId` for full; verify merged manifest authorities use
    `${applicationId}` (already do).
  - Output naming in `androidComponents.onVariants`: `api` name prefix
    `if (variant.flavorName == "upload") "TeleDriveUpload" else "TeleDrive"`.
  - Ensure BuildConfig has `FLAVOR` (AGP generates `BuildConfig.FLAVOR` by default for flavors).
- New `android/src/upload/res/values/strings.xml`: `app_name` = `TeleDrive Upload`.
- New `android/src/upload/res/mipmap-anydpi-v26/ic_launcher.xml` & `ic_launcher_round.xml` +
  foreground/background drawables (minSdk 26 adaptive icon) — upload-arrow glyph distinct color.
- Check `android/src/main/AndroidManifest.xml` launcher aliases: in upload flavor only default
  icon matters; skip icon picker in UI (Task 6). `android/src/debug/res` etc. unaffected.
- Ensure `shared`/`ui` code referencing `BuildConfig.FLAVOR` lives in `android` module only.

### Task 6: App shell gating (update checker, launcher icon, share intent)

**Files**
- `android/src/main/java/com/drdisagree/teledrive/TeleDriveApplication.kt`: skip scheduling
  update checks when `BuildConfig.FLAVOR == "upload"`.
- `android/src/main/java/com/drdisagree/teledrive/core/update/UpdateCheckWorker.kt`: early
  `Result.success()` when `BuildConfig.FLAVOR == "upload"`.
- `android/src/main/java/com/drdisagree/teledrive/presentation/MainActivity.kt`:
  - `setContent`: choose `UploadOnlyApp()` when upload flavor, `TeleDriveApp()` otherwise.
  - `observeLauncherIcon()` only for full flavor.
  - `handleIntent`: for upload flavor ignore `EXTRA_TEXT` and only enqueue shared URI streams
    (destination upload); full flavor unchanged.
- `ui` `AppViewModel`: do not call `checkForUpdate()` in upload shell (UploadOnlyApp doesn't
  invoke it); ensure no `UpdateDialog` composable used in upload UI.

**Static check:** grep `BuildConfig` imports are only in `android` module.

### Task 7: CI workflows

**Files**
- `.github/workflows/build.yml`: Android job builds `./gradlew :android:assembleDebug
  -PwithFfmpegDecoder -PsplitAbis=false`; upload two artifacts:
  `TeleDrive-android` from `android/build/outputs/apk/full/debug/*-universal-debug.apk` and
  `TeleDriveUpload-android` from `android/build/outputs/apk/upload/debug/*-universal-debug.apk`.
  (If path filter differs, glob `apk/full/debug/*.apk`.)
- `.github/workflows/release.yml`: Android job `:android:assembleFullRelease`; collect
  `android/build/outputs/apk/full/release/*.apk`; asset names `TeleDrive-...` unchanged.
- Keep unit test jobs (`shared:desktopTest`, `ui:desktopTest`) enabled so TDD tests run in CI.

**Verify:** push branch, `gh workflow run build.yml` (or open PR) and watch both APK artifacts
plus test jobs.

### Task 8: Extract `FileImportCoordinator`

**Files**
- New `ui/src/jvmCommonMain/kotlin/com/drdisagree/teledrive/presentation/files/FileImportCoordinator.kt`
  containing the import/conflict/duplicate logic currently in `FilesViewModel` (~lines 801–1026):
  `importAndUpload(uris, target)`, `runImport`, folder/file conflict state + resolvers +
  cancels, `importSummary` → delivered via message callback `(UiText) -> Unit` (or
  `Flow`/listener injected by caller).
- Modify `FilesViewModel` to delegate and expose same state/flows so full app behavior is
  unchanged.
- Constructor: `FileImporter`, `FileRepository`, `TrashRepository`, `TransferRepository`,
  `PendingShare`, `CoroutineScope` factory, `onMessage`.
- No new tests strictly required for parity, but add a small desktop test for summary formatting
  if trivially extractable; otherwise rely on compile + existing tests.

---

## Phase 3 — Upload-only UI and encrypted-drive guard

### Task 9: Encrypted-drive guard (domain + tests)

**Logic (pure helper + repository wiring)**
- `EncryptedDriveGuard` (in `shared` or `ui` common/jvmCommon; prefer `shared` domain so testable
  without Compose):
  - Inputs: active drive (`chatId`, `ownKey`, `sharedKey`, `encryptUploads`, `keyReady`),
    whether drive has encrypted content (`lockedFileCount > 0` or drive `usesOwnKey` /
    `usesSharedKey` per `DriveKeys` and synced encrypted file/part rows), device key state
    (`DriveKeys.exists(chatId)` / `keyReady(chatId)`), per-drive bypass set, current
    `encryptUploads` pref.
  - Decision: `Allowed`, `BlockedNeedsRestore`, `AllowedUnencryptedBypass`.
  - "Has encrypted content" definition: drive's synced files include encrypted content
    (`ManifestCodec` locked / `keyReady` semantics: `lockedFileCounts`/`channelDao` encrypted
    count, or channel belongs to own/shared key scope) AND key not usable
    (`!keyReady(chatId)` / `!driveKeys.exists(chatId)` for own key; shared key requires
    `keyBackupCreated`).
  - Explicit bypass `uploadUnencrypted(chatId)`: remembered per drive on device (DataStore
    `stringSetPreferencesKey("unencrypted_upload_drives")` storing chatIds as strings), only set
    after explicit user confirmation in the dialog.
  - On successful restore in upload app: auto `channelRepository.setEncryptUploads(chatId, true)`.
  - Full flavor never consults the guard.
- Persist bypass in `PreferenceKeys` + `SettingsRepository`/`UserPreferences` (new field or
  dedicated small repository) — prefer adding to `UserPreferences`? Per-drive set is dynamic;
  add `unencryptedUploadDrives: Set<Long>` (datastore string set) or repository methods
  `bypassSet`/`addBypass`/`clearBypass`. Keep it device-local and excluded from full UI.

**Tests** (`shared/src/desktopTest` / `ui/src/desktopTest`):
- Encrypted content + no key → Blocked; with key → Allowed.
- Bypass remembered per drive only affects that drive.
- Drive with no encrypted content → Allowed without bypass.
- Restore success enables `encryptUploads` (test in coordinator/ViewModel test with fake repos).

### Task 10: `UploadViewModel`, import delegation, guard UI

**Files**
- New `ui/src/jvmCommonMain/kotlin/com/drdisagree/teledrive/presentation/upload/UploadViewModel.kt`
  - Depends on `FileImportCoordinator`, `FileRepository`, `TransferRepository`,
    `ChannelRepository`, `SettingsRepository`, `KeyBackupRepository`, guard deps, pickers.
  - State: active drive, guard state, uploads (active + recent transfers), backup status,
    messages, conflicts.
  - Actions: `pickFiles()`, `importUris(uris)`, `resolveFolderConflicts`, `resolveFileConflicts`,
    `cancelConflicts`, `backupNow()`, `pause/resumeBackup`, `cycleDrive`.
  - Files picked via existing `MultiFilePicker` platform interface (document picker).
  - Guard blocks `pickFiles`/`importUris` when `BlockedNeedsRestore`; opening restore dialog on
    demand; bypass action records per-drive bypass and continues.
- Reuse `SettingsViewModel` for upload settings sections; add upload-specific key restore/bind
  behavior (restore success → `setEncryptUploads(chatId, true)`).

### Task 11: Screens + shell + strings + Koin

**Files**
- New `ui/src/jvmCommonMain/kotlin/com/drdisagree/teledrive/presentation/upload/UploadOnlyApp.kt`
  (mirror `TeleDriveApp` shell: theme/locale/direction/liquid glass, LockScreen,
  SessionBrokenDialog, DamagedUploadsDialog; no UpdateDialog).
  Simple screen stack: Onboarding → Home; routes Home, Transfers (reuse `TransfersScreen`),
  Settings (`UploadSettingsScreen`), Channels, Proxy, Exclusions; back handling.
- New `UploadHomeScreen.kt`: drive header, upload CTA (pick files), summary (files uploaded /
  backup status), restore-key guard banner/card when blocked, recent uploads / active transfers
  preview, bottom nav (Upload / Transfers / Settings).
- New `UploadSettingsScreen.kt`: sections for upload-relevant settings only:
  per-drive encryption status + backup/restore key + enable/disable (reusing
  `KeyBackupDialog`, `KeyRestoreDialog`, `SettingsViewModel` where practical),
  backup toggles/interval/folders/max size/exclusions link (reuse `BackupSection` if it can be
  embedded without pointers to removed screens, else extract reusable rows),
  delete-after-upload, proxy/drive management (Channels/Proxy links), app lock/screenshot block,
  optional appearance. No update check, no downloads/sync/notes settings, no icon picker.
- Strings: add upload-specific strings in `ui/src/commonMain/composeResources/values/strings.xml`
  **and** `values-vi/strings.xml` (guard title/body/restore/bypass confirm, upload home/settings
  labels). Reuse existing strings where possible.
- Koin: register `UploadViewModel` and `FileImportCoordinator` in UI module; ensure upload shell
  resolves required VMs.
- Android launcher label/icon via `src/upload/res`.

### Task 12: Verification, CI, artifact

1. Push `feat/upload-only-app`; run `gh workflow run build.yml` (or PR) and iterate until:
   - `shared` unit tests green (including new FileParts/DB/part-size/verifier/guard tests),
   - `ui` unit tests green,
   - both flavor debug APKs built and uploaded as `TeleDrive-android` and
     `TeleDriveUpload-android`.
2. `gh run download` → hand user the `TeleDriveUpload-android` APK path + sha256 and CI run URL.
3. Re-verify `release.yml` uses `assembleFullRelease` and `apk/full/release`; leave release
   untouched otherwise (no release run needed).
4. Update design/plan checkboxes and report manual smoke checklist (install alongside, onboarding,
   share file, pick upload, backup folder, encrypted drive guard/restore/bypass, no update
   prompt, separate data).

---

## Notes / risks

- Room `31.json` identity hash cannot be generated locally; if CI Room schema verification fails,
  use the reported expected hash to correct `31.json` (single quick CI iteration).
- `StreamCrypto` worker count change affects only parallelism, not format; confirm tests that
  assert thread naming/daemon still pass.
- Keep `FileConflict`/`FolderConflict` classes in `presentation.files` so imports remain valid;
  coordinator can live there too.
- Any UI component in `SettingsScreen` sections reused by `UploadSettingsScreen` must be made
  `internal` rather than duplicating; avoid touching full app visual behavior.
