package com.drdisagree.teledrive.presentation.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.drdisagree.teledrive.presentation.components.FocusRingHost
import com.drdisagree.teledrive.presentation.components.glass.GlassAlertDialog
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.common_cancel
import com.drdisagree.teledrive.resources.files_file_exists_message
import com.drdisagree.teledrive.resources.files_file_keep_both
import com.drdisagree.teledrive.resources.files_file_replace
import com.drdisagree.teledrive.resources.files_file_skip
import com.drdisagree.teledrive.resources.files_files_exist_message
import com.drdisagree.teledrive.resources.files_files_exist_title
import com.drdisagree.teledrive.resources.files_folder_exists_message
import com.drdisagree.teledrive.resources.files_folder_exists_title
import com.drdisagree.teledrive.resources.files_folder_keep_both
import com.drdisagree.teledrive.resources.files_folder_merge
import com.drdisagree.teledrive.resources.files_folders_exist_message
import com.drdisagree.teledrive.resources.files_folders_exist_title
import org.jetbrains.compose.resources.stringResource

/** Shared conflict prompts for the full file browser and the upload-only importer. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FileConflictDialogs(
    folderConflict: FolderConflict?,
    fileConflict: FileConflict?,
    onResolveFolders: (List<FolderConflictChoice>) -> Unit,
    onMergeFolders: () -> Unit,
    onKeepBothFolders: () -> Unit,
    onCancelFolder: () -> Unit,
    onResolveFiles: (List<FileConflictChoice>) -> Unit,
    onReplaceFiles: () -> Unit,
    onKeepBothFiles: () -> Unit,
    onCancelFile: () -> Unit
) {
    folderConflict?.takeIf { it.names.size > 1 }?.let { conflict ->
        ConflictChoiceDialog(
            title = stringResource(Res.string.files_folders_exist_title),
            message = stringResource(Res.string.files_folders_exist_message),
            names = conflict.names,
            options = listOf(
                FolderConflictChoice.MERGE to stringResource(Res.string.files_folder_merge),
                FolderConflictChoice.KEEP_BOTH to stringResource(Res.string.files_folder_keep_both),
                FolderConflictChoice.SKIP to stringResource(Res.string.files_file_skip)
            ),
            initial = FolderConflictChoice.MERGE,
            onConfirm = onResolveFolders,
            onDismiss = onCancelFolder
        )
    }

    folderConflict?.takeIf { it.names.size == 1 }?.let { conflict ->
        val single = conflict.names.singleOrNull()

        GlassAlertDialog(
            onDismissRequest = onCancelFolder,
            title = {
                Text(
                    if (single != null) {
                        stringResource(Res.string.files_folder_exists_title, single)
                    } else {
                        stringResource(Res.string.files_folders_exist_title)
                    }
                )
            },
            text = {
                FocusRingHost {
                    Text(
                        if (single != null) {
                            stringResource(
                                Res.string.files_folder_exists_message,
                                conflict.renamed.getValue(single)
                            )
                        } else {
                            stringResource(Res.string.files_folders_exist_message)
                        }
                    )
                }
            },
            confirmButton = {
                FocusRingHost {
                    Button(
                        onClick = onMergeFolders,
                        shapes = ButtonDefaults.shapes()
                    ) { Text(stringResource(Res.string.files_folder_merge)) }
                }
            },
            dismissButton = {
                FocusRingHost {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = onCancelFolder,
                            shapes = ButtonDefaults.shapes()
                        ) { Text(stringResource(Res.string.common_cancel)) }
                        OutlinedButton(
                            onClick = onKeepBothFolders,
                            shapes = ButtonDefaults.shapes()
                        ) { Text(stringResource(Res.string.files_folder_keep_both)) }
                    }
                }
            }
        )
    }

    fileConflict?.takeIf { it.pending.size > 1 }?.let { conflict ->
        ConflictChoiceDialog(
            title = stringResource(Res.string.files_files_exist_title),
            message = stringResource(Res.string.files_files_exist_message),
            names = conflict.pending.map { it.file.name },
            options = listOf(
                FileConflictChoice.REPLACE to stringResource(Res.string.files_file_replace),
                FileConflictChoice.KEEP_BOTH to stringResource(Res.string.files_file_keep_both),
                FileConflictChoice.SKIP to stringResource(Res.string.files_file_skip)
            ),
            initial = FileConflictChoice.KEEP_BOTH,
            onConfirm = onResolveFiles,
            onDismiss = onCancelFile
        )
    }

    fileConflict?.takeIf { it.pending.size == 1 }?.let { conflict ->
        val single = conflict.pending.singleOrNull()

        GlassAlertDialog(
            onDismissRequest = onCancelFile,
            title = {
                Text(
                    if (single != null) {
                        stringResource(Res.string.files_folder_exists_title, single.file.name)
                    } else {
                        stringResource(Res.string.files_files_exist_title)
                    }
                )
            },
            text = {
                FocusRingHost {
                    Text(
                        stringResource(
                            if (single != null) {
                                Res.string.files_file_exists_message
                            } else {
                                Res.string.files_files_exist_message
                            }
                        )
                    )
                }
            },
            confirmButton = {
                FocusRingHost {
                    Button(
                        onClick = onReplaceFiles,
                        shapes = ButtonDefaults.shapes()
                    ) { Text(stringResource(Res.string.files_file_replace)) }
                }
            },
            dismissButton = {
                FocusRingHost {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = onCancelFile,
                            shapes = ButtonDefaults.shapes()
                        ) { Text(stringResource(Res.string.common_cancel)) }
                        OutlinedButton(
                            onClick = onKeepBothFiles,
                            shapes = ButtonDefaults.shapes()
                        ) { Text(stringResource(Res.string.files_file_keep_both)) }
                    }
                }
            }
        )
    }
}
