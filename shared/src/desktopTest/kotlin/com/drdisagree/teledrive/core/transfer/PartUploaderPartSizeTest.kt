package com.drdisagree.teledrive.core.transfer

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.drdisagree.teledrive.core.crypto.StreamCrypto
import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.telegram.RemoteDocument
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramUploadEvent
import com.drdisagree.teledrive.data.local.database.TeleDriveDatabase
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.local.entity.FilePartEntity
import com.drdisagree.teledrive.data.remote.telegram.ManifestCodec
import com.drdisagree.teledrive.data.remote.telegram.RemoteFileManifest
import com.drdisagree.teledrive.data.repository.CountingScheduler
import com.drdisagree.teledrive.domain.model.BackupState
import com.drdisagree.teledrive.domain.model.FileCategory
import com.drdisagree.teledrive.testing.testDriveKeys
import com.drdisagree.teledrive.testing.unused
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PartUploaderPartSizeTest {

    private val dbFile = File.createTempFile("teledrive-partsize", ".db")
    private val database: TeleDriveDatabase =
        Room.databaseBuilder<TeleDriveDatabase>(name = dbFile.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    private val workDir: File = Files.createTempDirectory("partsize").toFile()
    private val source = File(workDir, "big.bin").apply { writeBytes(ByteArray(100) { it.toByte() }) }
    private val codec = ManifestCodec(StreamCrypto(), testDriveKeys())
    private val captions = mutableListOf<String>()
    private val uploads = mutableListOf<String>()

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        workDir.deleteRecursively()
    }

    @Test
    fun `parts follow the chosen part size and captions keep per-part plain sizes`() = runBlocking {
        val parts = upload(partSize = 40)

        assertEquals(listOf(0, 1, 2), parts.map { it.partIndex })
        assertEquals(listOf(0L, 40L, 80L), parts.map { it.plainOffset })
        assertEquals(listOf(40L, 40L, 20L), parts.map { it.plainSize })
        assertEquals(3, uploads.size)

        val manifests = captions.map { codec.decode(it, CHAT)!! }
        manifests.forEachIndexed { index, manifest ->
            assertEquals(RemoteFileManifest.PART_VERSION, manifest.version)
            assertEquals(3, manifest.partCount)
            assertEquals(index, manifest.partIndex)
            assertEquals(parts[index].plainOffset, manifest.partOffset)
            assertEquals(parts[index].plainSize, manifest.partSize)
            assertEquals(100L, manifest.sizeBytes)
        }
    }

    @Test
    fun `recorded parts matching the chosen part size are skipped on resume`() = runBlocking {
        database.filePartDao().upsert(
            FilePartEntity(
                fileId = FILE,
                partIndex = 0,
                chatId = CHAT,
                messageId = 77,
                remoteFileId = "r77",
                remoteUniqueId = "u77",
                plainOffset = 0,
                plainSize = 40,
                storedSize = 40,
                uploadedAt = source.lastModified()
            )
        )

        val parts = upload(partSize = 40)

        assertEquals(listOf(0, 1, 2), parts.map { it.partIndex })
        assertEquals(77L, parts.first().messageId)
        assertEquals(2, uploads.size)
        assertFalse(uploads.any { it.endsWith(".001") })
        assertEquals(3, database.filePartDao().countOf(FILE))
    }

    private suspend fun upload(partSize: Long): List<FilePartEntity> =
        uploader().upload(
            entity(),
            source,
            CHAT,
            manifest(),
            encrypt = false,
            partSize = partSize
        ).toList()
            .filterIsInstance<PartUploadEvent.Completed>()
            .single()
            .parts
            .sortedBy { it.partIndex }
            .also { saved -> assertEquals(saved.size, database.filePartDao().countOf(FILE)) }

    private fun uploader(): PartUploader {
        val telegram = object : TelegramClient by unused() {
            override fun uploadDocument(
                chatId: Long,
                localPath: String,
                fileName: String,
                mimeType: String,
                caption: String,
                thumbnailPath: String?
            ): Flow<TelegramUploadEvent> {
                uploads += fileName
                captions += caption
                val messageId = NEW_MESSAGE + uploads.size

                return flowOf(
                    TelegramUploadEvent.Completed(
                        RemoteDocument(
                            chatId = chatId,
                            messageId = messageId,
                            remoteFileId = "r$messageId",
                            uniqueFileId = "u$messageId",
                            fileName = fileName,
                            mimeType = mimeType,
                            sizeBytes = File(localPath).length(),
                            caption = caption,
                            dateSeconds = 1
                        )
                    )
                )
            }
        }

        val paths = object : AppStoragePaths by unused() {
            override val cacheDir: File = workDir
        }

        val dispatchers = object : DispatcherProvider {
            override val main = Dispatchers.Unconfined
            override val io = Dispatchers.IO
            override val default = Dispatchers.Default
        }

        return PartUploader(
            storagePaths = paths,
            telegramClient = telegram,
            filePartDao = database.filePartDao(),
            manifestCodec = codec,
            streamCrypto = StreamCrypto(),
            driveKeys = testDriveKeys(),
            thumbnailStore = unused(),
            dispatchers = dispatchers,
            pendingDeleteDao = database.pendingDeleteDao(),
            publishScheduler = CountingScheduler()
        )
    }

    private fun manifest() = RemoteFileManifest(
        fileId = FILE,
        name = "big.bin",
        folderPath = "",
        mimeType = "application/octet-stream",
        sizeBytes = source.length(),
        createdAt = 1,
        modifiedAt = 1
    )

    private fun entity() = FileEntity(
        id = FILE,
        folderId = null,
        name = "big.bin",
        sizeBytes = source.length(),
        mimeType = "application/octet-stream",
        category = FileCategory.OTHER,
        localPath = source.absolutePath,
        contentHash = null,
        chatId = CHAT,
        messageId = null,
        remoteFileId = null,
        remoteUniqueId = null,
        backupState = BackupState.UPLOADING,
        createdAt = 1,
        modifiedAt = 1,
        addedAt = 1
    )

    private companion object {
        const val FILE = "f1"
        const val CHAT = -100L
        const val NEW_MESSAGE = 20L
    }
}
