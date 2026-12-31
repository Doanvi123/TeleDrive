package com.drdisagree.teledrive.presentation.upload

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.drdisagree.teledrive.core.common.AppError
import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.files.FileImporter
import com.drdisagree.teledrive.core.files.PendingShare
import com.drdisagree.teledrive.core.network.NetworkMonitor
import com.drdisagree.teledrive.core.network.NetworkStatus
import com.drdisagree.teledrive.core.power.PowerMonitor
import com.drdisagree.teledrive.core.telegram.TelegramConnectionState
import com.drdisagree.teledrive.core.transfer.BackupGate
import com.drdisagree.teledrive.core.transfer.BackupScanProgress
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.entity.HomeAggregates
import com.drdisagree.teledrive.data.repository.ActiveChannel
import com.drdisagree.teledrive.domain.model.BackupSession
import com.drdisagree.teledrive.domain.model.BackupTrigger
import com.drdisagree.teledrive.domain.model.DriveChannel
import com.drdisagree.teledrive.domain.model.DriveUploadGuard
import com.drdisagree.teledrive.domain.model.EncryptedDriveGuard
import com.drdisagree.teledrive.domain.model.EncryptedDriveGuardActions
import com.drdisagree.teledrive.domain.model.PendingUploads
import com.drdisagree.teledrive.domain.model.TransferProgress
import com.drdisagree.teledrive.domain.model.TransferSection
import com.drdisagree.teledrive.domain.model.TransferTask
import com.drdisagree.teledrive.domain.model.UserPreferences
import com.drdisagree.teledrive.domain.repository.BackupRepository
import com.drdisagree.teledrive.domain.repository.ChannelRepository
import com.drdisagree.teledrive.domain.repository.FileRepository
import com.drdisagree.teledrive.domain.repository.KeyBackupRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import com.drdisagree.teledrive.domain.repository.SyncRepository
import com.drdisagree.teledrive.domain.repository.TelegramAuthRepository
import com.drdisagree.teledrive.domain.repository.TransferRepository
import com.drdisagree.teledrive.domain.repository.TrashRepository
import com.drdisagree.teledrive.presentation.common.UiText
import com.drdisagree.teledrive.presentation.common.toUiText
import com.drdisagree.teledrive.presentation.files.FileConflict
import com.drdisagree.teledrive.presentation.files.FileConflictChoice
import com.drdisagree.teledrive.presentation.files.FileImportCoordinator
import com.drdisagree.teledrive.presentation.files.FolderConflict
import com.drdisagree.teledrive.presentation.files.FolderConflictChoice
import com.drdisagree.teledrive.presentation.home.HomeUiState
import com.drdisagree.teledrive.presentation.settings.KeyHint
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.home_backing_up_new_files
import com.drdisagree.teledrive.resources.home_nothing_new_to_back_up
import com.drdisagree.teledrive.resources.home_queued_files
import com.drdisagree.teledrive.resources.home_removed_files
import com.drdisagree.teledrive.resources.home_switched_drive
import com.drdisagree.teledrive.resources.home_unavailable_files
import com.drdisagree.teledrive.resources.message_key_restored
import com.drdisagree.teledrive.resources.message_wrong_passphrase
import com.drdisagree.teledrive.resources.upload_guard_bypassed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class UploadGuardState(
    val ready: Boolean = false,
    val decision: DriveUploadGuard = DriveUploadGuard.Allowed,
    val bypassed: Boolean = false
)

data class UploadUiState(
    val loading: Boolean = true,
    val guard: UploadGuardState = UploadGuardState(),
    val drive: DriveChannel? = null,
    val driveCount: Int = 1,
    val preferences: UserPreferences = UserPreferences(),
    val home: HomeUiState = HomeUiState(),
    val activeTransfers: List<TransferTask> = emptyList(),
    val recentUploads: List<TransferTask> = emptyList(),
    val activeTransferCount: Int = 0,
    val failedTransferCount: Int = 0,
    val transferProgress: TransferProgress = TransferProgress(),
    val scanning: Boolean = false,
    val scanProgress: BackupScanProgress = BackupScanProgress()
)

/**
 * Upload-only home state: direct uploads and folder backups share the engine, but there is no
 * file browser, gallery, downloads or restore flow.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UploadViewModel(
    private val fileRepository: FileRepository,
    private val trashRepository: TrashRepository,
    private val transferRepository: TransferRepository,
    private val fileImporter: FileImporter,
    private val pendingShare: PendingShare,
    private val settingsRepository: SettingsRepository,
    private val channelRepository: ChannelRepository,
    private val backupRepository: BackupRepository,
    private val syncRepository: SyncRepository,
    private val keyBackupRepository: KeyBackupRepository,
    private val telegramAuthRepository: TelegramAuthRepository,
    private val networkMonitor: NetworkMonitor,
    private val powerMonitor: PowerMonitor,
    private val fileDao: FileDao,
    private val activeChannel: ActiveChannel
) : ViewModel() {

    private val _messages = MutableSharedFlow<UiText>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    private val _pickedUris = MutableStateFlow<List<String>>(emptyList())
    private val _showGuardDialog = MutableStateFlow(false)
    val showGuardDialog: StateFlow<Boolean> = _showGuardDialog.asStateFlow()

    private val _keyBackupWorking = MutableStateFlow(false)
    val keyBackupWorking: StateFlow<Boolean> = _keyBackupWorking.asStateFlow()

    private val _scanning = MutableStateFlow(false)

    private val guardActions = EncryptedDriveGuardActions(settingsRepository, channelRepository)

    private val imports = FileImportCoordinator(
        fileImporter = fileImporter,
        fileRepository = fileRepository,
        trashRepository = trashRepository,
        transferRepository = transferRepository,
        pendingShare = pendingShare,
        onMessage = { _messages.tryEmit(it) }
    )

    val folderConflict: StateFlow<FolderConflict?> = imports.folderConflict
    val fileConflict: StateFlow<FileConflict?> = imports.fileConflict

    private val activeDrive: Flow<DriveChannel?> = activeChannel.observe()
        .flatMapLatest { chatId ->
            channelRepository.observeChannels().map { channels ->
                channels.firstOrNull { it.chatId == chatId }
            }
        }

    private val driveCount: Flow<Int> = channelRepository.observeChannels()
        .map { it.size }
        .distinctUntilChanged()

    private val aggregates: Flow<HomeAggregates> = activeChannel.observe()
        .flatMapLatest { chatId -> fileDao.observeHomeAggregates(chatId) }

    private val guardState: StateFlow<UploadGuardState> = combine(
        activeChannel.observe(),
        channelRepository.observeChannels(),
        settingsRepository.preferences
    ) { chatId, channels, prefs ->
        val drive = channels.firstOrNull { it.chatId == chatId }
        UploadGuardState(
            ready = prefs.onboardingComplete && chatId != null && drive != null,
            decision = EncryptedDriveGuard.decide(drive, prefs.unencryptedUploadDrives),
            bypassed = chatId != null && chatId in prefs.unencryptedUploadDrives
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, UploadGuardState())

    private data class DriveSlice(
        val drive: DriveChannel?,
        val count: Int,
        val aggregates: HomeAggregates
    )

    private data class TransferSlice(
        val active: List<TransferTask>,
        val recent: List<TransferTask>,
        val activeCount: Int,
        val failedCount: Int,
        val progress: TransferProgress
    )

    private data class BackupSlice(
        val active: BackupSession?,
        val lastBackupAt: Long?,
        val syncing: Boolean,
        val scanning: Boolean,
        val scanProgress: BackupScanProgress
    )

    private data class EnvironmentSlice(
        val preferences: UserPreferences,
        val connection: TelegramConnectionState,
        val network: NetworkStatus,
        val charging: Boolean
    )

    private data class PendingUpload(
        val guard: UploadGuardState,
        val shared: List<String>,
        val picked: List<String>
    )

    private val driveSlice: Flow<DriveSlice> = combine(
        activeDrive,
        driveCount,
        aggregates
    ) { drive, count, totals -> DriveSlice(drive, count, totals) }

    private val transferSlice: Flow<TransferSlice> = activeChannel.observe()
        .flatMapLatest { chatId ->
            combine(
                transferRepository.observeSection(TransferSection.ACTIVE, COUNT_LIMIT, chatId),
                transferRepository.observeSection(TransferSection.COMPLETED, RECENT_LIMIT, chatId),
                transferRepository.observeActiveProgress(chatId),
                transferRepository.observeSectionCount(TransferSection.FAILED, chatId)
            ) { active, completed, progress, failed ->
                TransferSlice(
                    active = active.filterNot { it.type.isIncoming },
                    recent = completed.filterNot { it.type.isIncoming },
                    activeCount = progress.count,
                    failedCount = failed,
                    progress = progress
                )
            }
        }

    private val backupSlice: Flow<BackupSlice> = combine(
        backupRepository.observeActiveSession(),
        activeChannel.observe().flatMapLatest { chatId ->
            backupRepository.observeLastBackupAt(chatId)
        },
        syncRepository.syncing,
        _scanning,
        backupRepository.scanProgress
    ) { session, lastBackupAt, syncing, scanning, scanProgress ->
        BackupSlice(session, lastBackupAt, syncing, scanning, scanProgress)
    }

    private val environment: Flow<EnvironmentSlice> = combine(
        settingsRepository.preferences,
        telegramAuthRepository.connectionState,
        networkMonitor.status,
        powerMonitor.charging
    ) { prefs, connection, network, charging ->
        EnvironmentSlice(prefs, connection, network, charging)
    }

    val uiState: StateFlow<UploadUiState> = combine(
        guardState,
        driveSlice,
        transferSlice,
        backupSlice,
        environment
    ) { guard, drive, transfers, backup, env ->
        UploadUiState(
            loading = false,
            guard = guard,
            drive = drive.drive,
            driveCount = drive.count,
            preferences = env.preferences,
            home = HomeUiState(
                loading = false,
                connection = env.connection,
                offline = env.network == NetworkStatus.UNAVAILABLE,
                totalFiles = drive.aggregates.total,
                remoteBytes = drive.aggregates.remoteBytes,
                backedUpCount = drive.aggregates.backedUp,
                pendingCount = drive.aggregates.queued,
                localOnlyCount = drive.aggregates.localOnly,
                failedCount = drive.aggregates.failed,
                activeBackup = backup.active,
                backupFoldersSelected = drive.drive?.activeBackupFolders?.isNotEmpty() == true,
                rebuilding = backup.syncing,
                transferProgress = transfers.progress,
                failedTransferCount = transfers.failedCount,
                backupHold = BackupGate.hold(env.preferences, env.network, env.charging),
                activeChannel = drive.drive,
                autoBackupEnabled = env.preferences.autoBackupEnabled,
                lastBackupAt = backup.lastBackupAt,
                activeTransferCount = transfers.activeCount
            ),
            activeTransfers = transfers.active,
            recentUploads = transfers.recent,
            activeTransferCount = transfers.activeCount,
            failedTransferCount = transfers.failedCount,
            transferProgress = transfers.progress,
            scanning = backup.scanning || backup.scanProgress.running,
            scanProgress = backup.scanProgress
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UploadUiState())

    private val _keyHint = MutableStateFlow<KeyHint>(KeyHint.Unknown)
    val keyHint: StateFlow<KeyHint> = _keyHint.asStateFlow()
    private var keyHintJob: Job? = null
    private var keyHintChatId: Long? = null

    init {
        viewModelScope.launch {
            combine(
                guardState,
                pendingShare.uris,
                _pickedUris
            ) { guard, shared, picked -> PendingUpload(guard, shared, picked) }
                .collect { pending ->
                    if (!pending.guard.ready) return@collect

                    if (pending.guard.decision == DriveUploadGuard.BlockedNeedsRestore) {
                        if (pending.shared.isNotEmpty() || pending.picked.isNotEmpty()) {
                            _showGuardDialog.value = true
                        }
                        return@collect
                    }

                    if (pending.shared.isNotEmpty()) {
                        imports.acceptShare(pending.shared, null)
                    }

                    if (pending.picked.isNotEmpty()) {
                        _pickedUris.value = emptyList()
                        imports.importAndUpload(pending.picked, null)
                    }
                }
        }
    }

    fun importUris(uris: List<String>) {
        if (uris.isEmpty()) return
        _pickedUris.value = uris
        if (guardState.value.decision == DriveUploadGuard.BlockedNeedsRestore) {
            _showGuardDialog.value = true
        }
    }

    private fun guardBlocked(): Boolean =
        guardState.value.ready && guardState.value.decision == DriveUploadGuard.BlockedNeedsRestore

    fun requestGuardHelp() {
        _showGuardDialog.value = true
    }

    fun dismissGuardDialog() {
        _showGuardDialog.value = false
    }

    fun loadKeyHint() {
        if (keyHintJob?.isActive == true) return

        keyHintJob = viewModelScope.launch {
            val chatId = activeChannel.id()
            if (chatId == null) {
                _keyHint.value = KeyHint.Failed
                return@launch
            }
            if (keyHintChatId == chatId && _keyHint.value is KeyHint.Loaded) return@launch

            _keyHint.value = KeyHint.Loading
            keyHintChatId = chatId
            _keyHint.value = when (val result = keyBackupRepository.backupHint(chatId)) {
                is AppResult.Success -> KeyHint.Loaded(result.value)
                is AppResult.Failure -> {
                    if (result.error == AppError.NotFound) KeyHint.Missing else KeyHint.Failed
                }
            }
        }
    }

    fun restoreKey(passphrase: String) {
        val knownChatId = uiState.value.drive?.chatId
        _keyBackupWorking.value = true

        viewModelScope.launch {
            val chatId = knownChatId ?: activeChannel.id()
            if (chatId == null) {
                _keyBackupWorking.value = false
                return@launch
            }

            val result = try {
                keyBackupRepository.restore(chatId, passphrase.toCharArray())
            } finally {
                _keyBackupWorking.value = false
            }

            when (result) {
                is AppResult.Success -> {
                    if (result.value) {
                        guardActions.onKeyRestored(chatId)
                        viewModelScope.launch(Dispatchers.IO) {
                            syncRepository.fullResync()
                        }
                        _messages.tryEmit(UiText.Resource(Res.string.message_key_restored))
                        _showGuardDialog.value = false
                    } else {
                        _messages.tryEmit(UiText.Resource(Res.string.message_wrong_passphrase))
                    }
                }

                is AppResult.Failure -> _messages.tryEmit(result.error.toUiText())
            }
        }
    }

    fun bypassUnencrypted() {
        val chatId = uiState.value.drive?.chatId ?: return

        viewModelScope.launch {
            guardActions.bypassForUnencryptedUpload(chatId)
            _showGuardDialog.value = false
            _messages.tryEmit(UiText.Resource(Res.string.upload_guard_bypassed))
        }
    }

    fun backupNow() {
        if (_scanning.value || backupRepository.scanProgress.value.running) return
        if (guardBlocked()) {
            _showGuardDialog.value = true
            return
        }
        viewModelScope.launch {
            _scanning.value = true
            val message = when (val result = backupRepository.startBackup(BackupTrigger.MANUAL)) {
                is AppResult.Success ->
                    if (result.value == null) {
                        UiText.Resource(Res.string.home_nothing_new_to_back_up)
                    } else {
                        UiText.Resource(Res.string.home_backing_up_new_files)
                    }

                is AppResult.Failure -> result.error.toUiText()
            }
            _scanning.value = false
            _messages.tryEmit(message)
        }
    }

    fun backUpPending() {
        if (_scanning.value) return
        if (guardBlocked()) {
            _showGuardDialog.value = true
            return
        }
        viewModelScope.launch {
            _scanning.value = true
            val messages = when (val result = transferRepository.enqueuePendingUploads()) {
                is AppResult.Success -> pendingUploadMessages(result.value)
                is AppResult.Failure -> listOf(result.error.toUiText())
            }
            _scanning.value = false
            messages.forEach { _messages.tryEmit(it) }
        }
    }

    private fun pendingUploadMessages(result: PendingUploads): List<UiText> = buildList {
        if (result.removed > 0) {
            add(UiText.PluralResource(Res.plurals.home_removed_files, result.removed, result.removed))
        }
        if (result.unavailable > 0) {
            add(
                UiText.PluralResource(
                    Res.plurals.home_unavailable_files,
                    result.unavailable,
                    result.unavailable
                )
            )
        }
        result.rejection?.let { add(it.toUiText()) }
        if (result.queued > 0) {
            add(UiText.PluralResource(Res.plurals.home_queued_files, result.queued, result.queued))
        } else if (isEmpty()) {
            add(UiText.Resource(Res.string.home_nothing_new_to_back_up))
        }
    }

    fun pauseBackup(sessionId: String) {
        viewModelScope.launch { backupRepository.pauseBackup(sessionId) }
    }

    fun resumeBackup(sessionId: String) {
        viewModelScope.launch { backupRepository.resumeBackup(sessionId) }
    }

    fun cancelBackup(sessionId: String) {
        viewModelScope.launch { backupRepository.cancelBackup(sessionId) }
    }

    fun retryFailedTransfers() {
        viewModelScope.launch {
            transferRepository.retryFailed(activeChannel.observe().first())
        }
    }

    fun cycleDrive(direction: Int) {
        viewModelScope.launch {
            val channels = channelRepository.observeChannels().first()
            if (channels.size < 2) return@launch

            val index = channels.indexOfFirst { it.isActive }
            if (index < 0) return@launch

            val target = channels[(index + direction).mod(channels.size)]
            if (channelRepository.switchTo(target.chatId) is AppResult.Success) {
                _messages.tryEmit(
                    UiText.Resource(Res.string.home_switched_drive, target.displayName)
                )
            }
        }
    }

    fun resolveFolderConflicts(choices: List<FolderConflictChoice>) =
        imports.resolveFolderConflicts(choices)

    fun mergeIntoExistingFolders() = imports.mergeIntoExistingFolders()

    fun keepBothFolders() = imports.keepBothFolders()

    fun cancelFolderImport() = imports.cancelFolderImport()

    fun resolveFileConflicts(choices: List<FileConflictChoice>) =
        imports.resolveFileConflicts(choices)

    fun replaceExistingFiles() = imports.replaceExistingFiles()

    fun keepBothFiles() = imports.keepBothFiles()

    fun cancelFileImport() = imports.cancelFileImport()

    private companion object {
        const val COUNT_LIMIT = 50
        const val RECENT_LIMIT = 10
    }
}
