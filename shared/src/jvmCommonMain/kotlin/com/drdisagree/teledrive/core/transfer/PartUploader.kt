package com.drdisagree.teledrive.core.transfer

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.crypto.DriveKeys
import com.drdisagree.teledrive.core.crypto.StreamCrypto
import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.files.HashAccumulator
import com.drdisagree.teledrive.core.media.ThumbnailStore
import com.drdisagree.teledrive.core.publish.PublishScheduler
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramUploadEvent
import com.drdisagree.teledrive.data.local.dao.FilePartDao
import com.drdisagree.teledrive.data.local.dao.PendingDeleteDao
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.local.entity.FilePartEntity
import com.drdisagree.teledrive.data.local.entity.PendingDeleteEntity
import com.drdisagree.teledrive.data.remote.telegram.ManifestCodec
import com.drdisagree.teledrive.data.remote.telegram.RemoteFileManifest
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/**
 * Overlaps preparing the next part while the current part uploads when scratch space allows,
 * falling back to one part on disk at a time when storage is tight; recorded parts are skipped so
 * an interrupted upload resumes.
 */
class PartUploader(
    private val storagePaths: AppStoragePaths,
    private val telegramClient: TelegramClient,
    private val filePartDao: FilePartDao,
    private val manifestCodec: ManifestCodec,
    private val streamCrypto: StreamCrypto,
    private val driveKeys: DriveKeys,
    private val thumbnailStore: ThumbnailStore,
    private val dispatchers: DispatcherProvider,
    private val pendingDeleteDao: PendingDeleteDao,
    private val publishScheduler: PublishScheduler
) {

    fun upload(
        entity: FileEntity,
        source: File,
        chatId: Long,
        manifest: RemoteFileManifest,
        encrypt: Boolean,
        thumbnailPath: String? = null,
        partSize: Long = FileParts.LEGACY_PART_SIZE
    ): Flow<PartUploadEvent> = flow {
        val totalSize = source.length()
        val partCount = FileParts.countFor(totalSize, partSize)
        val recorded = filePartDao.partsOf(entity.id).filter { it.messageId != null }
        val sourceChanged = entity.messageId == null && recorded.any { part ->
            part.plainOffset != FileParts.offsetOf(part.partIndex, partSize) ||
                    part.plainSize != FileParts.sizeOf(part.partIndex, totalSize, partSize) ||
                    part.uploadedAt < source.lastModified()
        }
        if (sourceChanged) discardParts(entity.id)
        val done = recorded.takeUnless { sourceChanged }.orEmpty()
            .associateBy { it.partIndex }
            .toMutableMap()

        var uploadedBefore = done.values.sumOf { it.plainSize }
        emit(PartUploadEvent.Progress(uploadedBefore))

        val hasher = if (done.isEmpty()) HashAccumulator() else null
        val pendingIndices = (0 until partCount).filterNot { done.containsKey(it) }
        val encryptionKey =
            if (encrypt && pendingIndices.isNotEmpty()) driveKeys.forEncryption(chatId) else null

        var prefetched: PrefetchedPart? = null

        coroutineScope {
            try {
                for (pos in pendingIndices.indices) {
                    val index = pendingIndices[pos]
                    val plainOffset = FileParts.offsetOf(index, partSize)
                    val plainSize = FileParts.sizeOf(index, totalSize, partSize)

                    val currentPrefetch = prefetched?.takeIf { it.index == index }
                    prefetched = null
                    val scratch = currentPrefetch?.scratch
                        ?: File(scratchDir(), "${entity.id}.${index}.part")

                    try {
                        if (currentPrefetch != null) {
                            if (encrypt && !currentPrefetch.job.isCompleted) {
                                emit(PartUploadEvent.Sealing(index))
                            }
                            currentPrefetch.job.await()
                            if (encrypt) emit(PartUploadEvent.PartDone(index, partCount))
                        } else {
                            if (encrypt) emit(PartUploadEvent.Sealing(index))
                            withContext(dispatchers.io) {
                                writePart(source, plainOffset, plainSize, scratch, encryptionKey, hasher)
                            }
                            if (encrypt) emit(PartUploadEvent.PartDone(index, partCount))
                        }

                        // Hasher runs strictly sequentially: current part finished reading above
                        // before the next part starts preparing in the background.
                        val nextIndex = pendingIndices.getOrNull(pos + 1)
                        if (nextIndex != null) {
                            val nextOffset = FileParts.offsetOf(nextIndex, partSize)
                            val nextSize = FileParts.sizeOf(nextIndex, totalSize, partSize)
                            if (canPrefetch(nextSize, encrypt)) {
                                val nextScratch = File(scratchDir(), "${entity.id}.${nextIndex}.part")
                                val nextJob = async(dispatchers.io) {
                                    writePart(
                                        source,
                                        nextOffset,
                                        nextSize,
                                        nextScratch,
                                        encryptionKey,
                                        hasher
                                    )
                                }
                                prefetched = PrefetchedPart(nextIndex, nextScratch, nextJob)
                            }
                        }

                        val partManifest = manifest.copy(
                            version = RemoteFileManifest.PART_VERSION,
                            partCount = partCount,
                            partIndex = index,
                            partOffset = plainOffset,
                            partSize = plainSize
                        )
                        val partName = if (encrypt) {
                            FileParts.nameFor(entity.id, index)
                        } else {
                            FileParts.nameFor(entity.name, index)
                        }

                        var stored: FilePartEntity? = null
                        val alreadySent = uploadedBefore
                        telegramClient.uploadDocument(
                            chatId = chatId,
                            localPath = scratch.absolutePath,
                            fileName = partName,
                            mimeType = if (encrypt) OCTET_STREAM else entity.mimeType,
                            caption = manifestCodec.encode(partManifest, encrypt, chatId),
                            thumbnailPath = if (index == 0) thumbnailPath else null
                        ).collect { event ->
                            when (event) {
                                is TelegramUploadEvent.Started -> Unit
                                is TelegramUploadEvent.Progress -> {
                                    val within = event.transferredBytes
                                        .coerceAtMost(plainSize)
                                    emit(PartUploadEvent.Progress(alreadySent + within))
                                }

                                is TelegramUploadEvent.Completed -> {
                                    val document = event.document
                                    stored = FilePartEntity(
                                        fileId = entity.id,
                                        partIndex = index,
                                        chatId = document.chatId,
                                        messageId = document.messageId,
                                        remoteFileId = document.remoteFileId,
                                        remoteUniqueId = document.uniqueFileId,
                                        plainOffset = plainOffset,
                                        plainSize = plainSize,
                                        storedSize = scratch.length(),
                                        uploadedAt = System.currentTimeMillis()
                                    )
                                }
                            }
                        }

                        val part = stored ?: error("Part ${index + 1} did not finish")
                        filePartDao.upsert(part)
                        done[index] = part
                        uploadedBefore += plainSize
                        emit(PartUploadEvent.Progress(uploadedBefore))
                        emit(PartUploadEvent.PartDone(index, partCount))
                    } finally {
                        if (currentPrefetch != null && !currentPrefetch.job.isCompleted) {
                            currentPrefetch.job.cancel()
                        }
                        withContext(NonCancellable + dispatchers.io) {
                            if (currentPrefetch != null) {
                                runCatching { currentPrefetch.job.join() }
                            }
                            scratch.delete()
                        }
                    }
                }
            } finally {
                val leftover = prefetched
                if (leftover != null) {
                    leftover.job.cancel()
                    withContext(NonCancellable + dispatchers.io) {
                        runCatching { leftover.job.join() }
                        leftover.scratch.delete()
                    }
                }
            }
        }

        emit(PartUploadEvent.Completed(done.values.sortedBy { it.partIndex }, hasher?.result()))
    }

    suspend fun discardParts(fileId: String) {
        val sent = filePartDao.partsOf(fileId).mapNotNull { part ->
            val chatId = part.chatId ?: return@mapNotNull null
            val messageId = part.messageId ?: return@mapNotNull null
            PendingDeleteEntity(chatId, messageId, PendingDeleteEntity.NO_FILE)
        }

        if (sent.isNotEmpty()) pendingDeleteDao.upsertAll(sent)
        filePartDao.deleteFor(listOf(fileId))

        for ((chatId, group) in sent.groupBy { it.chatId }) {
            val messageIds = group.map { it.messageId }
            try {
                telegramClient.deleteMessages(chatId, messageIds)
                pendingDeleteDao.clear(chatId, messageIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SafeLog.w(TAG, "Deleting ${messageIds.size} orphan parts later", e)
                publishScheduler.kick()
            }
        }
    }

    private fun canPrefetch(nextPlainSize: Long, encrypt: Boolean): Boolean {
        val needed = if (encrypt) streamCrypto.storedSize(nextPlainSize) else nextPlainSize
        val usable = scratchDir().usableSpace
        return usable == 0L || usable >= needed + PREFETCH_SPACE_MARGIN_BYTES
    }

    private fun writePart(
        source: File,
        plainOffset: Long,
        plainSize: Long,
        target: File,
        encryptionKey: ByteArray?,
        hasher: HashAccumulator?
    ) {
        target.parentFile?.mkdirs()
        source.readRange(plainOffset, plainSize) { ranged ->
            val hashed = hasher?.wrap(ranged) ?: ranged
            target.outputStream().buffered(StreamCrypto.IO_BUFFER_SIZE).use { output ->
                if (encryptionKey != null) {
                    streamCrypto.encryptStream(encryptionKey, hashed, output)
                } else {
                    hashed.copyTo(output, StreamCrypto.IO_BUFFER_SIZE)
                }
            }
        }
    }

    private fun scratchDir(): File = File(storagePaths.cacheDir, SCRATCH_DIR).apply { mkdirs() }

    private class PrefetchedPart(
        val index: Int,
        val scratch: File,
        val job: Deferred<Unit>
    )

    private companion object {
        const val TAG = "PartUploader"
        const val SCRATCH_DIR = "parts"
        const val OCTET_STREAM = "application/octet-stream"
        const val PREFETCH_SPACE_MARGIN_BYTES = 256L * 1024 * 1024
    }
}
