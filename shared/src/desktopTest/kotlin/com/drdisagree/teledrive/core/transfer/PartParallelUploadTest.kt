package com.drdisagree.teledrive.core.transfer

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.drdisagree.teledrive.core.crypto.StreamCrypto
import com.drdisagree.teledrive.core.crypto.WrappedKeyRepository
import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.files.Hashing
import com.drdisagree.teledrive.core.telegram.RemoteDocument
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramUploadEvent
import com.drdisagree.teledrive.data.local.database.TeleDriveDatabase
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.local.entity.FilePartEntity
import com.drdisagree.teledrive.data.remote.telegram.ManifestCodec
import com.drdisagree.teledrive.data.remote.telegram.RemoteFileManifest
import com.drdisagree.teledrive.data.repository.CountingScheduler
import com.drdisagree.teledrive.data.repository.FakeSettings
import com.drdisagree.teledrive.domain.model.BackupState
import com.drdisagree.teledrive.domain.model.FileCategory
import com.drdisagree.teledrive.domain.model.UserPreferences
import com.drdisagree.teledrive.testing.sharedKeyChannels
import com.drdisagree.teledrive.testing.testDriveKeys
import com.drdisagree.teledrive.testing.unused
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartParallelUploadTest {

    private val dbFile = File.createTempFile("teledrive-parallel", ".db")
    private val database: TeleDriveDatabase =
        Room.databaseBuilder<TeleDriveDatabase>(name = dbFile.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    private val workDir: File = Files.createTempDirectory("parallel").toFile()
    private val sourceBytes = ByteArray(120) { (it * 7 % 101).toByte() }
    private val source = File(workDir, "big.bin").apply { writeBytes(sourceBytes) }
    private val encryptionKey = ByteArray(32) { it.toByte() }
    private val driveKeys = testDriveKeys(
        keys = object : WrappedKeyRepository {
            override fun getOrCreate(name: String, sizeBytes: Int) = encryptionKey
            override fun wasRecreated(name: String) = false
            override fun get(name: String) = encryptionKey
            override fun exists(name: String) = true
            override fun store(name: String, key: ByteArray) = Unit
        },
        settings = FakeSettings(UserPreferences(encryptFiles = true)),
        channelDao = sharedKeyChannels(setOf(CHAT))
    )
    private val codec = ManifestCodec(StreamCrypto(), driveKeys)

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        workDir.deleteRecursively()
    }

    @Test
    fun `parts upload concurrently up to the requested part concurrency`() = runBlocking {
        val telegram = gatedTelegram(gateAt = 2)

        val events = withTimeout(10_000) {
            uploader(telegram).upload(
                entity(),
                source,
                CHAT,
                manifest(),
                encrypt = false,
                partSize = 40,
                partConcurrency = 2
            ).toList()
        }

        val completed = events.filterIsInstance<PartUploadEvent.Completed>().single()
        assertEquals(listOf(0, 1, 2), completed.parts.map { it.partIndex })
        assertEquals(Hashing.sha256(source), completed.contentHash)
        assertEquals(2, telegram.peakActive.get())
        assertEquals(3, database.filePartDao().countOf(FILE))

        val manifests = (0..2).map { index ->
            codec.decode(telegram.captions.getValue(index), CHAT)!!
        }
        manifests.forEachIndexed { index, part ->
            assertEquals(RemoteFileManifest.PART_VERSION, part.version)
            assertEquals(3, part.partCount)
            assertEquals(index, part.partIndex)
            assertEquals(index * 40L, part.partOffset)
            assertEquals(40L, part.partSize)
            assertEquals(120L, part.sizeBytes)
        }

        val progress = events.filterIsInstance<PartUploadEvent.Progress>()
            .map { it.transferredBytes }
        assertEquals(progress.sorted(), progress)
        assertEquals(0L, progress.first())
        assertEquals(120L, progress.last())
    }

    @Test
    fun `encrypted parallel parts decrypt back to the source in order`() = runBlocking {
        val telegram = gatedTelegram(gateAt = 2)

        val completed = withTimeout(10_000) {
            uploader(telegram).upload(
                entity(),
                source,
                CHAT,
                manifest().copy(encrypted = true),
                encrypt = true,
                partSize = 40,
                partConcurrency = 2
            ).toList().filterIsInstance<PartUploadEvent.Completed>().single()
        }

        assertEquals(Hashing.sha256(source), completed.contentHash)
        assertEquals(2, telegram.peakActive.get())

        val rebuilt = ByteArrayOutputStream()
        for (index in 0..2) {
            val manifest = codec.decode(telegram.captions.getValue(index), CHAT)!!
            assertTrue(manifest.encrypted)
            StreamCrypto().decryptStream(
                encryptionKey,
                ByteArrayInputStream(telegram.partBytes.getValue(index)),
                rebuilt
            )
        }
        assertTrue(sourceBytes.contentEquals(rebuilt.toByteArray()))
    }

    @Test
    fun `already recorded parts are skipped while the rest upload in parallel`() = runBlocking {
        database.filePartDao().upsert(
            FilePartEntity(
                fileId = FILE,
                partIndex = 0,
                chatId = CHAT,
                messageId = 5,
                remoteFileId = "r5",
                remoteUniqueId = "u5",
                plainOffset = 0,
                plainSize = 40,
                storedSize = 40,
                uploadedAt = source.lastModified()
            )
        )
        val telegram = gatedTelegram(gateAt = 2)

        val completed = withTimeout(10_000) {
            uploader(telegram).upload(
                entity(),
                source,
                CHAT,
                manifest(),
                encrypt = false,
                partSize = 40,
                partConcurrency = 2
            ).toList().filterIsInstance<PartUploadEvent.Completed>().single()
        }

        assertEquals(listOf(0, 1, 2), completed.parts.map { it.partIndex })
        assertNull(completed.contentHash)
        assertEquals(2, telegram.peakActive.get())
        assertEquals(setOf(1, 2), telegram.captions.keys)
    }

    private fun gatedTelegram(gateAt: Int): GatedTelegram {
        val client = GatedTelegram()
        client.delegate = object : TelegramClient by unused() {
            override fun uploadDocument(
                chatId: Long,
                localPath: String,
                fileName: String,
                mimeType: String,
                caption: String,
                thumbnailPath: String?
            ): Flow<TelegramUploadEvent> = flow {
                val order = client.started.incrementAndGet()
                val active = client.active.incrementAndGet()
                client.peakActive.updateAndGet { maxOf(it, active) }
                try {
                    if (order == gateAt) client.gate.complete(Unit)
                    if (order <= gateAt) client.gate.await()

                    val manifest = codec.decode(caption, CHAT)!!
                    val bytes = File(localPath).readBytes()
                    synchronized(client) {
                        client.captions[manifest.partIndex] = caption
                        client.partBytes[manifest.partIndex] = bytes
                    }
                    val messageId = 100L + order
                    emit(TelegramUploadEvent.Progress(bytes.size.toLong(), bytes.size.toLong()))
                    emit(
                        TelegramUploadEvent.Completed(
                            RemoteDocument(
                                chatId = chatId,
                                messageId = messageId,
                                remoteFileId = "r$messageId",
                                uniqueFileId = "u$messageId",
                                fileName = fileName,
                                mimeType = mimeType,
                                sizeBytes = bytes.size.toLong(),
                                caption = caption,
                                dateSeconds = 1
                            )
                        )
                    )
                } finally {
                    client.active.decrementAndGet()
                }
            }
        }
        return client
    }

    private class GatedTelegram : TelegramClient by unused() {
        var delegate: TelegramClient? = null
        val started = AtomicInteger(0)
        val active = AtomicInteger(0)
        val peakActive = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val captions = mutableMapOf<Int, String>()
        val partBytes = mutableMapOf<Int, ByteArray>()

        override fun uploadDocument(
            chatId: Long,
            localPath: String,
            fileName: String,
            mimeType: String,
            caption: String,
            thumbnailPath: String?
        ): Flow<TelegramUploadEvent> =
            delegate!!.uploadDocument(chatId, localPath, fileName, mimeType, caption, thumbnailPath)
    }

    private fun uploader(telegram: GatedTelegram): PartUploader {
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
            driveKeys = driveKeys,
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
    }
}
