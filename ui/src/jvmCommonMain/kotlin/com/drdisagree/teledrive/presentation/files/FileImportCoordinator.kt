package com.drdisagree.teledrive.presentation.files

import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.files.FileImporter
import com.drdisagree.teledrive.core.files.ImportSource
import com.drdisagree.teledrive.core.files.ImportedFile
import com.drdisagree.teledrive.core.files.PendingShare
import com.drdisagree.teledrive.domain.repository.FileRepository
import com.drdisagree.teledrive.domain.repository.TransferRepository
import com.drdisagree.teledrive.domain.repository.TrashRepository
import com.drdisagree.teledrive.presentation.common.UiText
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.files_import_copied
import com.drdisagree.teledrive.resources.files_import_duplicates
import com.drdisagree.teledrive.resources.files_import_failed
import com.drdisagree.teledrive.resources.files_import_preparing
import com.drdisagree.teledrive.resources.files_import_restored
import com.drdisagree.teledrive.resources.files_import_uploading
import com.drdisagree.teledrive.resources.files_import_uploading_copied
import com.drdisagree.teledrive.resources.files_import_uploading_duplicates
import com.drdisagree.teledrive.resources.files_import_uploading_failed
import com.drdisagree.teledrive.resources.files_import_uploading_restored
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch

/**
 * Expands picked or shared URIs, resolves folder/file name clashes and queues the resulting
 * imports as uploads. Imports run on their own scope so navigating away does not cancel them.
 */
class FileImportCoordinator(
    private val fileImporter: FileImporter,
    private val fileRepository: FileRepository,
    private val trashRepository: TrashRepository,
    private val transferRepository: TransferRepository,
    private val pendingShare: PendingShare,
    private val onMessage: (UiText) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    private val _folderConflict = MutableStateFlow<FolderConflict?>(null)
    val folderConflict: StateFlow<FolderConflict?> = _folderConflict.asStateFlow()

    private val _fileConflict = MutableStateFlow<FileConflict?>(null)
    val fileConflict: StateFlow<FileConflict?> = _fileConflict.asStateFlow()

    fun acceptShare(uris: List<String>, target: String?) {
        pendingShare.clear()
        importAndUpload(uris, target)
    }

    fun importAndUpload(uris: List<String>, target: String?) {
        if (uris.isEmpty()) return

        scope.launch {
            val sources = uris.flatMap { uri -> fileImporter.expand(uri) }
            val existing = fileRepository.folderNamesIn(target)
            val clashes = sources
                .mapNotNull { it.relativeFolder.substringBefore('/').takeIf(String::isNotEmpty) }
                .distinct()
                .filter { name -> existing.any { it.equals(name, ignoreCase = true) } }
            if (clashes.isEmpty()) {
                runImport(sources, target)
                return@launch
            }

            val taken = existing.mapTo(mutableSetOf()) { it.lowercase() }
            val renamed = clashes.associateWith { name ->
                generateSequence(2) { it + 1 }
                    .map { "$name ($it)" }
                    .first { it.lowercase() !in taken }
                    .also { taken += it.lowercase() }
            }

            _folderConflict.value = FolderConflict(clashes, renamed, sources, target)
        }
    }

    fun mergeIntoExistingFolders() = resolveFolderConflict(FolderConflictChoice.MERGE)

    fun keepBothFolders() = resolveFolderConflict(FolderConflictChoice.KEEP_BOTH)

    private fun resolveFolderConflict(choice: FolderConflictChoice) {
        val size = _folderConflict.value?.names?.size ?: return
        resolveFolderConflicts(List(size) { choice })
    }

    fun resolveFolderConflicts(choices: List<FolderConflictChoice>) {
        val conflict = _folderConflict.getAndUpdate { null } ?: return
        val choiceOf = conflict.names.zip(choices).toMap()
        val sources = conflict.sources.mapNotNull { source ->
            val top = source.relativeFolder.substringBefore('/')
            when (choiceOf[top]) {
                FolderConflictChoice.SKIP -> null
                FolderConflictChoice.KEEP_BOTH -> conflict.renamed[top]
                    ?.let { source.copy(relativeFolder = it + source.relativeFolder.removePrefix(top)) }
                    ?: source

                FolderConflictChoice.MERGE, null -> source
            }
        }

        if (sources.isEmpty()) return
        scope.launch { runImport(sources, conflict.target) }
    }

    fun cancelFolderImport() {
        _folderConflict.value = null
    }

    private suspend fun runImport(sources: List<ImportSource>, target: String?) {
        onMessage(UiText.Resource(Res.string.files_import_preparing))

        var imported = 0
        var restored = 0
        var duplicates = 0
        var copied = 0
        var failed = 0
        val clashes = mutableListOf<PendingImport>()

        for (source in sources) {
            val destination = fileRepository.resolveImportFolder(
                source.relativeFolder,
                target
            )
            val file = fileImporter.import(source.reference)
            if (file == null) {
                failed++
                continue
            }

            val existing = fileRepository.findDuplicate(file.path)
            if (existing != null) {
                if (existing.folderId == destination) {
                    duplicates++
                } else if (fileRepository.copyFiles(listOf(existing.id), destination)
                            is AppResult.Success
                ) {
                    copied++
                } else {
                    failed++
                }
                fileImporter.discard(file)
                continue
            }

            val clashing = fileRepository.fileIdsNamed(destination, file.name)
            if (clashing.isNotEmpty()) {
                clashes += PendingImport(file, destination, clashing)
                continue
            }

            when (uploadImported(file, destination)) {
                ImportOutcome.IMPORTED -> imported++
                ImportOutcome.RESTORED -> restored++
                ImportOutcome.FAILED -> failed++
            }
        }

        if (imported + restored + duplicates + copied + failed > 0) {
            onMessage(importSummary(imported, restored, duplicates, copied, failed))
        }

        if (clashes.isNotEmpty()) _fileConflict.value = FileConflict(clashes)
    }

    private suspend fun uploadImported(file: ImportedFile, destination: String?): ImportOutcome =
        when (val result = fileRepository.importLocalFile(file.path, destination, file.name)) {
            is AppResult.Success -> if (result.value.hasRemoteCopy) {
                ImportOutcome.RESTORED
            } else {
                transferRepository.enqueueUpload(result.value.id)
                ImportOutcome.IMPORTED
            }

            is AppResult.Failure -> {
                fileImporter.discard(file)
                ImportOutcome.FAILED
            }
        }

    fun replaceExistingFiles() = resolveFileConflict(replace = true)

    fun keepBothFiles() = resolveFileConflict(replace = false)

    private fun resolveFileConflict(replace: Boolean) {
        val size = _fileConflict.value?.pending?.size ?: return
        val choice = if (replace) FileConflictChoice.REPLACE else FileConflictChoice.KEEP_BOTH
        resolveFileConflicts(List(size) { choice })
    }

    fun resolveFileConflicts(choices: List<FileConflictChoice>) {
        val conflict = _fileConflict.getAndUpdate { null } ?: return

        scope.launch {
            val decided = conflict.pending.zip(choices)
            decided.filter { it.second == FileConflictChoice.SKIP }
                .forEach { (pending, _) -> fileImporter.discard(pending.file) }

            val replaced = decided.filter { it.second == FileConflictChoice.REPLACE }
                .flatMap { (pending, _) -> pending.clashingIds }
                .distinct()
            if (replaced.isNotEmpty()) trashRepository.moveFilesToTrash(replaced)

            val outcomes = decided.filter { it.second != FileConflictChoice.SKIP }
                .map { (pending, _) -> uploadImported(pending.file, pending.destination) }
            if (outcomes.isEmpty()) return@launch

            onMessage(
                importSummary(
                    imported = outcomes.count { it == ImportOutcome.IMPORTED },
                    restored = outcomes.count { it == ImportOutcome.RESTORED },
                    duplicates = 0,
                    copied = 0,
                    failed = outcomes.count { it == ImportOutcome.FAILED }
                )
            )
        }
    }

    fun cancelFileImport() {
        val conflict = _fileConflict.getAndUpdate { null } ?: return
        conflict.pending.forEach { fileImporter.discard(it.file) }
    }

    companion object {
        internal fun importSummary(
            imported: Int,
            restored: Int,
            duplicates: Int,
            copied: Int,
            failed: Int
        ): UiText = when {
            imported == 0 && restored == 0 && duplicates == 0 && copied > 0 ->
                UiText.Resource(Res.string.files_import_copied, copied)

            imported > 0 && copied > 0 ->
                UiText.Resource(Res.string.files_import_uploading_copied, imported, copied)

            imported == 0 && restored == 0 && duplicates > 0 ->
                UiText.Resource(Res.string.files_import_duplicates, duplicates)

            imported > 0 && duplicates > 0 ->
                UiText.Resource(Res.string.files_import_uploading_duplicates, imported, duplicates)

            imported == 0 && restored > 0 && failed == 0 ->
                UiText.Resource(Res.string.files_import_restored, restored)

            imported == 0 && restored == 0 ->
                UiText.Resource(Res.string.files_import_failed)

            restored > 0 && failed == 0 ->
                UiText.Resource(Res.string.files_import_uploading_restored, imported, restored)

            failed == 0 -> UiText.Resource(Res.string.files_import_uploading, imported)
            else -> UiText.Resource(Res.string.files_import_uploading_failed, imported, failed)
        }
    }
}
