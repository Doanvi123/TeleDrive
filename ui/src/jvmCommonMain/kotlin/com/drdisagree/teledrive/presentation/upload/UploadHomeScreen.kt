package com.drdisagree.teledrive.presentation.upload

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drdisagree.teledrive.core.telegram.TelegramConnectionState
import com.drdisagree.teledrive.domain.model.DriveUploadGuard
import com.drdisagree.teledrive.presentation.common.CollectSnackbarMessages
import com.drdisagree.teledrive.presentation.common.Formatters
import com.drdisagree.teledrive.presentation.components.BottomBarSnackbarHost
import com.drdisagree.teledrive.presentation.components.ConfirmDialog
import com.drdisagree.teledrive.presentation.components.DriveAvatarSwitcher
import com.drdisagree.teledrive.presentation.components.FocusRingHost
import com.drdisagree.teledrive.presentation.components.IconTooltip
import com.drdisagree.teledrive.presentation.components.VerticalScrollbar
import com.drdisagree.teledrive.presentation.components.glass.GlassAlertDialog
import com.drdisagree.teledrive.presentation.components.glass.GlassScaffold
import com.drdisagree.teledrive.presentation.components.glassAwareTopAppBarColors
import com.drdisagree.teledrive.presentation.files.FileConflictDialogs
import com.drdisagree.teledrive.presentation.home.components.BackupCard
import com.drdisagree.teledrive.presentation.navigation.LocalBottomBarInset
import com.drdisagree.teledrive.presentation.platform.LocalMultiFilePicker
import com.drdisagree.teledrive.presentation.settings.KeyRestoreDialog
import com.drdisagree.teledrive.presentation.transfers.components.TransferRow
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.common_cancel
import com.drdisagree.teledrive.resources.home_cancel_backup_action
import com.drdisagree.teledrive.resources.home_cancel_backup_title
import com.drdisagree.teledrive.resources.home_open_drives
import com.drdisagree.teledrive.resources.home_queued_uploads_discarded_files
import com.drdisagree.teledrive.resources.home_see_all
import com.drdisagree.teledrive.resources.home_status_connected
import com.drdisagree.teledrive.resources.home_status_connecting
import com.drdisagree.teledrive.resources.home_status_offline
import com.drdisagree.teledrive.resources.home_status_syncing
import com.drdisagree.teledrive.resources.upload_encryption_off
import com.drdisagree.teledrive.resources.upload_encryption_on
import com.drdisagree.teledrive.resources.upload_guard_body
import com.drdisagree.teledrive.resources.upload_guard_bypass
import com.drdisagree.teledrive.resources.upload_guard_bypass_active
import com.drdisagree.teledrive.resources.upload_guard_bypass_confirm
import com.drdisagree.teledrive.resources.upload_guard_bypass_message
import com.drdisagree.teledrive.resources.upload_guard_bypass_title
import com.drdisagree.teledrive.resources.upload_guard_restore_key
import com.drdisagree.teledrive.resources.upload_guard_title
import com.drdisagree.teledrive.resources.upload_home_ready
import com.drdisagree.teledrive.resources.upload_no_uploads
import com.drdisagree.teledrive.resources.upload_pick_files
import com.drdisagree.teledrive.resources.upload_pick_hint
import com.drdisagree.teledrive.resources.upload_recent_title
import com.drdisagree.teledrive.resources.upload_summary_files
import com.drdisagree.teledrive.resources.upload_tab_settings
import com.drdisagree.teledrive.resources.upload_tab_transfers
import com.drdisagree.teledrive.resources.upload_title
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UploadHomeScreen(
    onOpenTransfers: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenChannels: () -> Unit,
    viewModel: UploadViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val showGuardDialog by viewModel.showGuardDialog.collectAsStateWithLifecycle()
    val keyHint by viewModel.keyHint.collectAsStateWithLifecycle()
    val keyBackupWorking by viewModel.keyBackupWorking.collectAsStateWithLifecycle()
    val folderConflict by viewModel.folderConflict.collectAsStateWithLifecycle()
    val fileConflict by viewModel.fileConflict.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    CollectSnackbarMessages(viewModel.messages, snackbarHostState)

    val picker = LocalMultiFilePicker.current
    var showRestoreDialog by remember { mutableStateOf(false) }
    var showBypassConfirm by remember { mutableStateOf(false) }
    var confirmCancelBackup by remember { mutableStateOf<String?>(null) }

    val openRestore: () -> Unit = {
        viewModel.loadKeyHint()
        showRestoreDialog = true
    }

    val startPick: () -> Unit = {
        if (state.guard.ready) {
            if (state.guard.decision == DriveUploadGuard.BlockedNeedsRestore) {
                viewModel.requestGuardHelp()
            } else {
                picker.pick { uris -> if (uris.isNotEmpty()) viewModel.importUris(uris) }
            }
        }
    }

    LaunchedEffect(showGuardDialog) {
        if (showGuardDialog) viewModel.loadKeyHint()
    }

    if (showGuardDialog) {
        GlassAlertDialog(
            onDismissRequest = viewModel::dismissGuardDialog,
            title = { Text(stringResource(Res.string.upload_guard_title)) },
            text = {
                FocusRingHost { Text(stringResource(Res.string.upload_guard_body)) }
            },
            confirmButton = {
                FocusRingHost {
                    Button(
                        onClick = {
                            viewModel.dismissGuardDialog()
                            openRestore()
                        },
                        shapes = ButtonDefaults.shapes()
                    ) { Text(stringResource(Res.string.upload_guard_restore_key)) }
                }
            },
            dismissButton = {
                FocusRingHost {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = viewModel::dismissGuardDialog,
                            shapes = ButtonDefaults.shapes()
                        ) { Text(stringResource(Res.string.common_cancel)) }

                        OutlinedButton(
                            onClick = {
                                viewModel.dismissGuardDialog()
                                showBypassConfirm = true
                            },
                            shapes = ButtonDefaults.shapes()
                        ) { Text(stringResource(Res.string.upload_guard_bypass)) }
                    }
                }
            }
        )
    }

    if (showRestoreDialog) {
        KeyRestoreDialog(
            working = keyBackupWorking,
            hint = keyHint,
            onConfirm = { passphrase ->
                showRestoreDialog = false
                viewModel.restoreKey(passphrase)
            },
            onDismiss = { showRestoreDialog = false }
        )
    }

    if (showBypassConfirm) {
        ConfirmDialog(
            title = stringResource(Res.string.upload_guard_bypass_title),
            message = stringResource(Res.string.upload_guard_bypass_message),
            confirmLabel = stringResource(Res.string.upload_guard_bypass_confirm),
            destructive = true,
            onConfirm = {
                showBypassConfirm = false
                viewModel.bypassUnencrypted()
            },
            onDismiss = { showBypassConfirm = false }
        )
    }

    confirmCancelBackup?.let { sessionId ->
        ConfirmDialog(
            title = stringResource(Res.string.home_cancel_backup_title),
            message = stringResource(Res.string.home_queued_uploads_discarded_files),
            confirmLabel = stringResource(Res.string.home_cancel_backup_action),
            destructive = true,
            onConfirm = {
                confirmCancelBackup = null
                viewModel.cancelBackup(sessionId)
            },
            onDismiss = { confirmCancelBackup = null }
        )
    }

    FileConflictDialogs(
        folderConflict = folderConflict,
        fileConflict = fileConflict,
        onResolveFolders = viewModel::resolveFolderConflicts,
        onMergeFolders = viewModel::mergeIntoExistingFolders,
        onKeepBothFolders = viewModel::keepBothFolders,
        onCancelFolder = viewModel::cancelFolderImport,
        onResolveFiles = viewModel::resolveFileConflicts,
        onReplaceFiles = viewModel::replaceExistingFiles,
        onKeepBothFiles = viewModel::keepBothFiles,
        onCancelFile = viewModel::cancelFileImport
    )

    val listState = rememberLazyListState()

    GlassScaffold(
        snackbarHost = { BottomBarSnackbarHost(snackbarHostState) },
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(Res.string.upload_title)) },
                subtitle = {
                    Text(
                        when {
                            state.home.offline -> stringResource(Res.string.home_status_offline)
                            state.home.connection == TelegramConnectionState.READY ->
                                stringResource(Res.string.home_status_connected)

                            state.home.connection == TelegramConnectionState.UPDATING ->
                                stringResource(Res.string.home_status_syncing)

                            else -> stringResource(Res.string.home_status_connecting)
                        }
                    )
                },
                actions = {
                    IconTooltip(label = stringResource(Res.string.upload_tab_transfers)) {
                        IconButton(onClick = onOpenTransfers) {
                            Icon(
                                imageVector = Icons.Filled.SwapVert,
                                contentDescription = stringResource(Res.string.upload_tab_transfers)
                            )
                        }
                    }

                    IconTooltip(label = stringResource(Res.string.upload_tab_settings)) {
                        IconButton(onClick = onOpenSettings) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = stringResource(Res.string.upload_tab_settings)
                            )
                        }
                    }

                    state.drive?.let { channel ->
                        IconTooltip(label = stringResource(Res.string.home_open_drives)) {
                            IconButton(
                                onClick = onOpenChannels,
                                modifier = Modifier.padding(end = 8.dp)
                            ) {
                                DriveAvatarSwitcher(
                                    channel = channel,
                                    canCycle = state.driveCount > 1,
                                    onCycle = viewModel::cycleDrive,
                                    size = 32.dp,
                                    contentDescription = stringResource(Res.string.home_open_drives)
                                )
                            }
                        }
                    }
                },
                colors = glassAwareTopAppBarColors()
            )
        }
    ) { padding ->
        Box {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = 24.dp + LocalBottomBarInset.current
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (state.guard.ready && state.guard.decision == DriveUploadGuard.BlockedNeedsRestore) {
                    item(key = "guard") {
                        UploadGuardCard(
                            bypassed = false,
                            onRestore = { viewModel.requestGuardHelp() },
                            onBypass = { showBypassConfirm = true }
                        )
                    }
                } else if (state.guard.bypassed && state.drive?.keyReady != true) {
                    item(key = "guard-bypass") {
                        UploadGuardCard(
                            bypassed = true,
                            onRestore = openRestore,
                            onBypass = null
                        )
                    }
                }

                item(key = "upload") {
                    UploadActionCard(
                        enabled = state.guard.ready,
                        onPick = startPick
                    )
                }

                state.drive?.let { drive ->
                    item(key = "drive") {
                        DriveSummaryCard(
                            title = drive.displayName,
                            storedBytes = drive.storedBytes,
                            fileCount = maxOf(drive.fileCount, drive.remoteFileCount),
                            encrypted = drive.encryptUploads && drive.keyReady
                        )
                    }
                }

                item(key = "backup") {
                    BackupCard(
                        state = state.home,
                        scanning = state.scanning,
                        scanProgress = state.scanProgress,
                        onChooseFolders = onOpenSettings,
                        onScanNow = viewModel::backupNow,
                        onBackUpPending = viewModel::backUpPending,
                        onPause = viewModel::pauseBackup,
                        onResume = viewModel::resumeBackup,
                        onCancel = { confirmCancelBackup = it },
                        onOpenTransfers = onOpenTransfers,
                        onRetryFailedTransfers = viewModel::retryFailedTransfers
                    )
                }

                if (state.activeTransfers.isNotEmpty()) {
                    item(key = "active-header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(Res.string.upload_tab_transfers),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onOpenTransfers) {
                                Text(stringResource(Res.string.home_see_all))
                            }
                        }
                    }
                    items(state.activeTransfers, key = { "active-${it.id}" }) { transfer ->
                        TransferRow(transfer = transfer)
                    }
                }

                item(key = "recent-header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(Res.string.upload_recent_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        if (state.recentUploads.isNotEmpty()) {
                            TextButton(onClick = onOpenTransfers) {
                                Text(stringResource(Res.string.home_see_all))
                            }
                        }
                    }
                }

                if (state.recentUploads.isEmpty()) {
                    item(key = "recent-empty") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer
                            ),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Text(
                                text = stringResource(Res.string.upload_no_uploads),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                } else {
                    items(state.recentUploads.take(5), key = { "recent-${it.id}" }) { transfer ->
                        TransferRow(transfer = transfer)
                    }
                }
            }

            VerticalScrollbar(
                listState,
                PaddingValues(
                    top = padding.calculateTopPadding(),
                    bottom = padding.calculateBottomPadding()
                )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UploadGuardCard(
    bypassed: Boolean,
    onRestore: () -> Unit,
    onBypass: (() -> Unit)?
) {
    val container = if (bypassed) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val content = if (bypassed) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onErrorContainer
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container),
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = content
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(Res.string.upload_guard_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = content
                )
            }

            Text(
                text = stringResource(
                    if (bypassed) Res.string.upload_guard_bypass_active else Res.string.upload_guard_body
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = content
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onRestore,
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(Res.string.upload_guard_restore_key)) }

                onBypass?.let { bypass ->
                    OutlinedButton(
                        onClick = bypass,
                        shapes = ButtonDefaults.shapes()
                    ) { Text(stringResource(Res.string.upload_guard_bypass)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UploadActionCard(
    enabled: Boolean,
    onPick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        ),
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .background(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            MaterialTheme.shapes.medium
                        )
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudUpload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(Modifier.width(16.dp))
                Text(
                    text = stringResource(Res.string.upload_home_ready),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }

            Text(
                text = stringResource(Res.string.upload_pick_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )

            Button(
                onClick = onPick,
                enabled = enabled,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Upload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.upload_pick_files))
            }
        }
    }
}

@Composable
private fun DriveSummaryCard(
    title: String,
    storedBytes: Long,
    fileCount: Int,
    encrypted: Boolean
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Storage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(16.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = stringResource(
                        Res.string.upload_summary_files,
                        Formatters.bytes(storedBytes),
                        fileCount
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(
                        if (encrypted) Res.string.upload_encryption_on
                        else Res.string.upload_encryption_off
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
