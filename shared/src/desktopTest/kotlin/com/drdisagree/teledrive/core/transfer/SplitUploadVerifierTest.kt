package com.drdisagree.teledrive.core.transfer

import com.drdisagree.teledrive.core.crypto.StreamCrypto
import com.drdisagree.teledrive.core.telegram.RemoteDocument
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramFileInfo
import com.drdisagree.teledrive.testing.testDriveKeys
import com.drdisagree.teledrive.testing.unused
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class SplitUploadVerifierTest {

    private val workDir: File = Files.createTempDirectory("verify-split").toFile()
    private val original = Random(9).nextBytes(2 * 1024 * 1024 + 37)
    private val source = File(workDir, "big.bin").apply { writeBytes(original) }
    private val documents = mutableMapOf<Long, RemoteDocument>()
    private val content = mutableMapOf<Long, ByteArray>()
    private val requestedIds = mutableSetOf<Long>()
    private val getDocumentCalls = mutableListOf<Long>()
    private val sampledIds = mutableListOf<Long>()

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `split upload verifies every part size but samples only part 0 content`() = runBlocking {
        val firstSize = 1024L * 1024
        val secondSize = 1024L * 1024
        store(10, original.copyOfRange(0, firstSize.toInt()))
        // Same size, different bytes: only a content sample would notice.
        store(11, ByteArray(secondSize.toInt()) { 0x5A })

        val result = verifier().verify(
            source,
            listOf(
                UploadedPiece(CHAT, 10, 0, firstSize, firstSize),
                UploadedPiece(CHAT, 11, firstSize, secondSize, secondSize)
            ),
            encrypted = false
        )

        assertEquals(UploadCheck.VERIFIED, result)
        assertEquals(listOf(10L, 11L), getDocumentCalls)
        assertEquals(listOf(10L), sampledIds)
    }

    @Test
    fun `a later part with the wrong stored size is damaged`() = runBlocking {
        val firstSize = 1024L * 1024
        val secondSize = 1024L * 1024
        store(10, original.copyOfRange(0, firstSize.toInt()))
        store(11, original.copyOfRange(firstSize.toInt(), firstSize.toInt() + secondSize.toInt()))
        documents[11] = documents.getValue(11).copy(sizeBytes = secondSize - 1)

        val result = verifier().verify(
            source,
            listOf(
                UploadedPiece(CHAT, 10, 0, firstSize, firstSize),
                UploadedPiece(CHAT, 11, firstSize, secondSize, secondSize)
            ),
            encrypted = false
        )

        assertEquals(UploadCheck.DAMAGED, result)
    }

    @Test
    fun `a single document still samples its content`() = runBlocking {
        val size = 1024L * 1024
        store(20, ByteArray(size.toInt()) { 0x33 })

        val result = verifier().verify(
            source,
            listOf(UploadedPiece(CHAT, 20, 0, size, size)),
            encrypted = false
        )

        assertEquals(UploadCheck.DAMAGED, result)
        assertEquals(listOf(20L), sampledIds)
    }

    private fun store(messageId: Long, bytes: ByteArray) {
        content[messageId] = bytes
        documents[messageId] = RemoteDocument(
            chatId = CHAT,
            messageId = messageId,
            remoteFileId = "r$messageId",
            uniqueFileId = "u$messageId",
            fileName = "part",
            mimeType = "application/octet-stream",
            sizeBytes = bytes.size.toLong(),
            caption = "",
            dateSeconds = 1
        )
    }

    private fun verifier() = UploadVerifier(
        telegramClient = telegram,
        streamCrypto = StreamCrypto(),
        driveKeys = testDriveKeys()
    )

    private val telegram = object : TelegramClient by unused() {
        override suspend fun getDocument(chatId: Long, messageId: Long): RemoteDocument? {
            getDocumentCalls += messageId
            return documents[messageId]
        }

        override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo {
            val id = remoteFileId.removePrefix("r").toLong()
            return info(id)
        }

        override suspend fun getFileInfo(fileId: Int): TelegramFileInfo = info(fileId.toLong())

        override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) {
            requestedIds += fileId.toLong()
        }

        override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray {
            val id = fileId.toLong()
            sampledIds += id
            val bytes = content.getValue(id)
            return bytes.copyOfRange(
                offset.toInt(),
                minOf(bytes.size.toLong(), offset + count).toInt()
            )
        }

        override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = emptyFlow()

        override suspend fun cancelFileDownload(fileId: Int) = Unit

        override suspend fun deleteLocalCopy(remoteFileId: String) = Unit
    }

    private fun info(id: Long): TelegramFileInfo {
        val bytes = content[id]?.size?.toLong() ?: 0L
        val active = id in requestedIds
        return TelegramFileInfo(
            fileId = id.toInt(),
            sizeBytes = bytes,
            localPath = null,
            isDownloadingCompleted = false,
            isDownloadingActive = active,
            downloadOffset = 0,
            downloadedPrefixSize = if (active) bytes else 0L
        )
    }

    private companion object {
        const val CHAT = -100L
    }
}
