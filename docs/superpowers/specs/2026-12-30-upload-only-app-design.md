# TeleDrive Upload — upload-only Android app (design)

Date: 2026-12-30
Status: approved approach (product flavor); design awaiting approval

## Intent and why

TeleDrive is a full Telegram-backed cloud drive: browse, stream, preview, notes,
gallery, trash, plus upload/backup. Some users only want a lean Android app that
uploads and backs up files to their private Telegram channel as fast as possible,
installed alongside the full app. This design adds a second Android app,
**TeleDrive Upload**, built from the same repository and sharing the storage,
crypto and transfer engine, with an upload-only UI and faster encrypted uploads.

The user chose a separate app (`applicationId` distinct, installs side by side)
and **Android APK only** (no desktop packaging changes).

## Goals

- A separate installable app: `TeleDrive Upload`, `applicationId
  com.drdisagree.teledrive.upload`, own launcher label and icon, own data.
- Upload-centric UI only: sign in, pick files/folders to upload, share-sheet
  upload, auto-backup, upload queue, and the settings that affect uploads.
- Faster encrypted upload in the shared engine: 8 crypto workers and 256 MB
  upload parts that overlap sealing with upload, backward compatible with
  existing channels/files.
- CI builds and publishes the upload-only APK next to the existing full APK.

## Non-goals

- No file browser, gallery, search, notes, preview/player, trash, collections or
  download/restore UI in the upload app.
- No changes to the encryption format (`TDE1` v1, AES-256-GCM, 1 MiB chunks,
  8-byte salt, same AAD) or caption manifest schema.
- No new dependencies; no desktop app packaging changes.
- No trimming of libraries or manifest permissions in this pass (both flavors
  keep the existing dependency set and permissions so the Android shell stays
  identical).

## Anti-goals

- Breaking the existing full TeleDrive app, its APK identity, or its behavior.
- Invalidating or re-uploading legacy 512 MB split files or existing encrypted
  channels.
- Duplicating the Android shell (workers, TDLib client, keystore, notifications)
  into a second module.

## Constraints

- Base commit `2819a2e` on `master`; work happens on branch
  `feat/upload-only-app`.
- Kotlin Multiplatform + Compose Multiplatform; Android minSdk 26, targetSdk 37.
- Local Gradle cannot run in this environment (Gradle 9.9.4 fails on this
  Android kernel); verification goes through GitHub Actions with
  `./tools/ci-check.sh`. A CI cycle is ~4–7 minutes.
- `:android` namespace stays `com.drdisagree.teledrive`; manifest components
  resolve against the namespace, so both flavors share the same classes; only
  `applicationId` differs at runtime.
- `docs/README.vi.md` etc. are not updated in this pass.

## Approaches considered

1. **Product flavor in `:android` (chosen).** Add `full` and `upload` flavors;
   reuse the whole Android shell, Koin graph, engine, workers and existing
   onboarding/transfers screens; add an upload-only Compose entry point and new
   upload home/settings screens in `:ui`. Lowest risk, builds two APKs from one
   repo, installs side by side.
2. New `:upload` app module depending only on `:shared` (rejected). Cleanest
   code separation, but requires moving ~100 Android-shell files (workers,
   TDLib client, keystore, notifications, SAF importer, schedulers) into a
   shared library module or reimplementing them; large refactor, high risk.
3. Copy the repository into a new project and rewrite (rejected). Duplicates
   crypto/backup logic and risks incompatibility with existing channels.

## Design

### 1. Build variant and app identity

- In `android/build.gradle.kts`: add `flavorDimensions += "edition"` and
  `productFlavors`:
  - `full`: `dimension = "edition"`, `applicationId = "com.drdisagree.teledrive"`
  - `upload`: `dimension = "edition"`, `applicationId = "com.drdisagree.teledrive.upload"`
- Move `applicationId` out of `defaultConfig` into the flavors. `namespace`,
  versionCode, versionName, SDK levels, signing, splits and build types stay as
  they are in `defaultConfig`.
- Output APK names (in `androidComponents.onVariants`): full keeps
  `TeleDrive-<version>-<abi>-<type>.apk`; upload uses
  `TeleDriveUpload-<version>-<abi>-<type>.apk` (detect flavor via
  `variant.flavorName == "upload"`).
- `android/src/upload/res/values/strings.xml` overrides `app_name` to
  `TeleDrive Upload`. Upload flavor gets its own launcher icon resources
  (`mipmap-*` overrides for `ic_launcher`/`ic_launcher_round`; a simple
  "upload arrow" variant of the existing icon) so the two apps are visually
  distinct. All other resources come from `main`.
- The upload flavor disables the launcher-icon switcher (`observeLauncherIcon`
  in `MainActivity`) and its settings entry; the default launcher alias from
  `main`'s manifest stays the only enabled one.
- Manifest authorities already use `${applicationId}`, so FileProvider and
  WorkManager initialization are isolated automatically. The separate
  `applicationId` gives separate sandbox data, TDLib database and preferences.

### 2. Entry point and dependency graph

- `TeleDriveApplication` is unchanged and shared by both flavors (Koin modules,
  notifications, MediaStore watcher, proxy failover, reconnect, maintenance
  scheduling, orphan recovery all keep working). One flavor-aware exception:
  the upload flavor disables app update checking (see section 5), because the
  existing updater points at the full TeleDrive GitHub releases.
- `MainActivity` chooses the root composable by flavor:
  `if (BuildConfig.FLAVOR == "upload") UploadOnlyApp(...) else TeleDriveApp(...)`.
  Share intents (`ACTION_SEND`/`ACTION_SEND_MULTIPLE`), `PendingShare`, and
  notification destination handling stay shared. For the upload flavor:
  - share destinations always resolve to `UploadHome`;
  - **text-only shares are ignored** (no note editor in the upload app):
    `handleIntent` offers only URI streams to `PendingShare` and drops
    `EXTRA_TEXT`; the full app keeps its note behavior.
- New `UploadViewModel` (in `ui` jvmCommonMain) is registered in
  `sharedUiModule`. The Android shell and `shared` engine are not changed for
  flavor detection; the upload app uses the same repositories and use cases as
  the full app.

### 3. Upload-only UI

New files live under `ui/src/jvmCommonMain/kotlin/com/drdisagree/teledrive/presentation/upload/`
(plus Compose resources strings in `values/strings.xml` and `values-vi/strings.xml`).

`UploadOnlyApp` mirrors `TeleDriveApp`'s non-navigation shell:
- Same theme, language/layout direction, `AppViewModel` state (loading,
  onboardingComplete, locked, sessionBroken/sessionRevoked, damaged uploads).
  `LockScreen`, `SessionBrokenDialog`, `DamagedUploadsDialog` are reused.
- Simple internal screen state (no bottom navigation, no routes to
  Files/Gallery/Search/Notes/Trash/Preview):
  - `Onboarding` → existing `OnboardingScreen` (onOpenProxy routes to the
    existing `ProxyScreen`, onFinished returns to home).
  - `Home` → new `UploadHomeScreen`.
  - `Transfers` → existing `TransfersScreen`.
  - `Settings` → new `UploadSettingsScreen` with focused sub-screens/sheets.
  - `Channels` → existing `ChannelsScreen` (manage/switch drives) or an
    equivalent minimal picker; `Exclusions` and `Proxy` reuse existing screens.

`UploadHomeScreen` (text sketch):

```
[TeleDrive Upload]        [ổ khóa] [cài đặt]
Drive: Personal ▾ · Mã hóa: Bật

┌──────────────────────────────────────┐
│  Chọn tệp để tải lên                 │
│  Chọn nhiều tệp hoặc thư mục         │
└──────────────────────────────────────┘

Tự động backup                      [Bật]
4 thư mục · mỗi 24 giờ · chỉ Wi-Fi
> Quản lý backup

Đang tải lên: 2 tệp · 45% · 12 MB/s
[ Xem hàng đợi ]
```

- Top bar: title, lock icon (if app lock enabled), settings icon.
- Drive row: active drive name with a picker/dropdown (or cycle like
  `HomeViewModel.cycleDrive` when multiple drives exist) and an encryption
  on/off chip.
- Primary action picks multiple files via `LocalMultiFilePicker` (Android SAF
  provider already works in `MainActivity` via `ProvidePlatformActions`) and
  runs the shared import+upload flow. Pending share URIs trigger the same flow
  automatically on Home.
- "Chọn thư mục backup" entry: reuse `BackupFolderDialog`/the backup settings
  flow to add/remove backup folders.
- Auto-backup card: toggle `autoBackupEnabled`, summary from `UserPreferences`
  (folders count, interval, Wi-Fi only, charging only), opens the backup
  section of `UploadSettingsScreen`.
- Queue card: observes `TransferRepository` active/paused/failed/completed
  counts and active progress/speed for the active channel; tap opens
  `TransfersScreen`.

`UploadSettingsScreen` (only upload-relevant settings; built directly on
`SettingsRepository`, `ChannelRepository`, existing dialogs where reusable):
- **Encryption**: per-drive encryption toggle, set up/change passphrase and
  hint, key backup/restore dialogs (`KeyBackupDialog`/`KeyRestoreDialog`
  behavior reused). Shows current drive's `encryptUploads`.
- **Backup**: auto-backup toggle, interval, instant backup, Wi-Fi only,
  charging only, backup folders, max file size, exclusions (reuse
  `ExclusionsScreen` logic).
- **After upload**: delete local copy after upload (`deleteAfterUpload`), keep
  local copy/offline option if the engine exposes it without a browser.
- **Connection**: proxy screen (reuse `ProxyScreen`) and drive management
  (`ChannelsScreen` or a minimal drive list).
- **Security**: app lock, screenshot blocking (reuse existing
  `AppLockManager`/settings).
- **Appearance**: theme, language, pure black (optional subset; reuses
  `AppViewModel`/settings).
- No sections for playback, files view, gallery, downloads, notes.

Import/share flow (reused by both upload and full app):
- Extract the logic currently inside `FilesViewModel.importAndUpload`,
  `runImport`, conflict resolution and duplicate detection into a reusable
  `FileImportCoordinator` in `ui` jvmCommonMain. `FilesViewModel` delegates to
  it so behavior and existing tests stay identical. `UploadViewModel` owns an
  instance, exposes the same folder/file conflict state, and reuses
  `ConflictChoiceDialog` for clash choices.
- Upload-only import always targets the drive root (or the current upload
  destination folder if one is selected in the home screen; no nested folder
  browser).

Encrypted-drive onboarding guard (upload flavor only):
- After sign-in/channel sync, for the active drive, when the drive has
  encrypted content (any synced file/part marked encrypted, or the channel has
  an own/shared key scope) and this device has no usable key for it
  (`DriveKeys.exists(chatId)` / `keyReady` is false), uploads to that drive are
  blocked and `UploadOnlyApp` shows a mandatory key-restore step before
  `UploadHomeScreen` actions are usable.
- The restore step reuses the existing passphrase restore flow
  (`KeyRestoreDialog` / settings section behavior). After a successful restore
  the app automatically enables encryption uploads for that drive
  (`encryptUploads = true`), so the home chip shows "Mã hóa: Bật".
- The only way past the guard without restoring is an explicit confirmation
  "Tải lên không mã hóa cho drive này" (clearly warning that new files will be
  readable in the channel); that choice is remembered per drive on the device
  and can be changed later in Upload Settings. The full TeleDrive flavor does
  not get this guard.

### 4. Faster encrypted upload (shared engine, both flavors)

Applies to the shared transfer engine, so both full and upload apps benefit.

- **Crypto workers**: `StreamCrypto.MAX_PARALLEL_WORKERS` and the executor pool
  size change from 4 to 8 (pool keeps core timeout and daemon threads). The
  per-call worker count stays `availableProcessors().coerceIn(1, 8)`. No format
  change.
- **Up-front hashing**: unchanged (`hashDuringSeal` for single-document
  encrypted uploads; `HashAccumulator` for split uploads).
- **Part size becomes per-file data**:
  - New constants in `FileParts`: `DEFAULT_PART_SIZE = 256 MB` and
    `LEGACY_PART_SIZE = 512 MB`. Existing `PART_SIZE` callers move to
    parameterized functions `countFor(sizeBytes, partSize)`,
    `offsetOf(index, partSize)`, `sizeOf(index, partSize, totalSize)`,
    `indexOf(offset, partSize)`, `splits(sizeBytes, limitBytes)` and a pure
    upload-plan helper. `asFirstPart` takes the part size.
  - Room `TeleDriveDatabase` version 30 → 31: add nullable column
    `partSizeBytes` (`Long?`) to the `files` table; export schema `31.json`;
    update `LegacyDatabase` and `ReleaseUpgradeMigrationTest` wiring. No other
    column changes.
  - Effective part size of a file: stored `partSizeBytes`, else
    `LEGACY_PART_SIZE` for files that already have parts or an existing
    `messageId`, else `DEFAULT_PART_SIZE` for new uploads.
  - **Split decision and persistence** (strict `>` for the new threshold):
    - existing split file (`filePartDao.countOf(id) > 0`): always split, use
      stored part size;
    - new upload (no parts, no messageId): split when sealed/upload size
      strictly exceeds `DEFAULT_PART_SIZE` (256 MB) or the Telegram limit,
      whichever is smaller, so a split upload always has at least two parts;
    - existing single-document file (`messageId != null`, no parts): keep old
      rule (split only when upload size exceeds the Telegram limit) so legacy
      files are not re-split into many messages.
  - When a split upload starts, persist the chosen `partSizeBytes` on the file.
    **Caption manifest schema and field meanings do not change**:
    `RemoteFileManifest.partSize` (`ps`) stays the plaintext size of *that*
    part (the last part is smaller), `partOffset` stays the part's plaintext
    offset from the file start, and `partCount` stays the number of parts.
    `PartUploader` continues to write `partSize = plainSize` per part.
  - Sync/rebuild derives the file's chunk size (to fill `partSizeBytes`) from
    the caption of part index 0 (`ps`), which is always a full part because
    every split file has at least two parts; legacy split files without a
    stored value fall back to `LEGACY_PART_SIZE` (512 MB). Rename/move,
    caption overrides, download/stream and resume of split files use the
    file's own chunk size (stored `partSizeBytes`, else derived from part 0's
    `ps`, else 512 MB), never a global constant.
  - Resume must not discard or re-upload already recorded parts; a file split
    at 512 MB stays 512 MB after rename/move/re-upload.
- **Verification cost**: for split uploads, check every part's remote size via
  `getDocument`, but content-sample only the first part (1 MiB) instead of every
  part. Single-document verification stays as today.
- **Pacer trade-off**: `TelegramPacer` allows burst 5 then 20 message-creating
  calls/min. With 256 MB parts the message-rate ceiling is ~85 MB/s, which is
  above realistic mobile upload speed; smaller parts (e.g., 128 MB) would cap
  around 42 MB/s, which is why 256 MB is chosen.

### 5. CI and deliverables

- `.github/workflows/build.yml`:
  - tests job unchanged (`:shared:desktopTest :ui:desktopTest :desktop:test
    testDebugUnitTest`).
  - Android job keeps `./gradlew :android:assembleDebug -PwithFfmpegDecoder
    -PsplitAbis=false` (builds both `fullDebug` and `uploadDebug`), then uploads
    two artifacts:
    - `TeleDrive-android` ← `android/build/outputs/apk/full/debug/*-universal-debug.apk`
    - `TeleDriveUpload-android` ← `android/build/outputs/apk/upload/debug/*-universal-debug.apk`
- `.github/workflows/release.yml`: Android release job builds only the full
  flavor (`:android:assembleFullRelease`) and reads
  `android/build/outputs/apk/full/release/*.apk`, so existing full-app releases
  and asset names stay unchanged.
- **Update checking in the upload flavor**: the existing updater checks the
  full TeleDrive GitHub "latest release", which does not publish the upload
  APK. The upload flavor therefore disables update checks, update
  notifications, `UpdateCheckWorker` scheduling and `UpdateDialog`; the full
  flavor keeps them. Implemented as a flavor-aware capability
  (`PlatformCapabilities` / `BuildConfig.FLAVOR` in the Android shell), not by
  changing the updater's release source.
- No change to `tools/ci-check.sh`; it remains the single verification path.
- Final deliverable: download the `TeleDriveUpload-android` artifact APK and
  hand its path to the user; existing full APK remains buildable.

## Testing and verification

- `:shared` desktop tests:
  - part arithmetic and plan with custom part size (256 MB new, 512 MB
    legacy), split decision matrix (new vs existing single vs existing split);
  - Room 30 → 31 migration test including legacy rows;
  - `PartUploader`/`PartResumeTest` with explicit part size: resume skips
    recorded parts, legacy 512 MB parts unchanged, caption keeps per-file
    `partSize`;
  - split re-upload/rename/move and sync/rebuild tests use the file's own
    chunk size / part 0's manifest `ps`, not the constant; legacy 512 MB
    files still rebuild correctly;
  - verifier checks all part sizes and content-samples only the first part;
  - `StreamCrypto` roundtrip/parallel tests still pass with 8 workers.
- `:ui` desktop tests: new `UploadViewModel` tests (pending share triggers
  import/upload, text-only share ignored, duplicate handling, onboarding vs
  home state, drive switch, queue summary, encrypted-drive guard blocks
  uploads until key restore or explicit plaintext confirmation, restore
  enables encryption for the drive); existing `FilesViewModel` tests pass
  after the import coordinator extraction.
- Android unit tests compile/run for both flavors (DI graph).
- Flavor identity checks: upload APK has applicationId
  `com.drdisagree.teledrive.upload`, label `TeleDrive Upload`, full APK keeps
  `com.drdisagree.teledrive`; both `fullRelease` and `uploadRelease` assemble.
- CI green on `feat/upload-only-app` (tests + full/upload debug APKs built).
- Manual smoke on device (human step): install upload APK alongside full app
  (different signature/package check), onboarding sign-in, pick a file and
  upload, encrypted upload starts within seconds for large files, share-sheet
  upload, auto-backup folder, queue pause/resume, existing channel contents
  still readable by the full app.

## What is left to the builder

- Exact Compose layout/styling of `UploadHomeScreen` and
  `UploadSettingsScreen` following existing Material 3 Expressive components
  and strings conventions (Vietnamese + English).
- How `UploadOnlyApp` structures its small screen stack and back handling.
- Extracting `FileImportCoordinator` without changing `FilesViewModel`
  behavior.
- Concrete Room migration SQL and schema export wiring.
- Choosing the upload flavor icon asset and updating `build.yml` output paths.
