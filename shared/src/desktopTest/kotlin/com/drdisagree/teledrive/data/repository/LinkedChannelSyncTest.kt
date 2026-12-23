package com.drdisagree.teledrive.data.repository

import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.crypto.SecureFileDeleter
import com.drdisagree.teledrive.core.media.TelegramMediaByteSource
import com.drdisagree.teledrive.core.telegram.ChannelQuery
import com.drdisagree.teledrive.core.telegram.ChannelQueryParser
import com.drdisagree.teledrive.core.telegram.RemoteDocument
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramFileInfo
import com.drdisagree.teledrive.data.remote.telegram.LinkedChannelMeta
import com.drdisagree.teledrive.domain.model.TelegramChannel
import com.drdisagree.teledrive.domain.repository.TransferRepository
import com.drdisagree.teledrive.testing.unused
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkedChannelSyncTest {

    private val harness = SyncHarness()
    private val database = harness.database
    private val telegram = harness.telegram

    @After
    fun tearDown() = harness.close()

    @Test
    fun `channel query parser handles usernames links invite links and ids`() {
        assertEquals(ChannelQuery.Username("my_channel"), ChannelQueryParser.parse("@my_channel"))
        assertEquals(ChannelQuery.Username("my_channel"), ChannelQueryParser.parse("https://t.me/my_channel/42"))
        assertEquals(ChannelQuery.SupergroupId(1234567890L), ChannelQueryParser.parse("https://t.me/c/1234567890/5"))
        assertEquals(ChannelQuery.InviteLink("https://t.me/+AbCdEf"), ChannelQueryParser.parse("t.me/+AbCdEf"))
        assertEquals(ChannelQuery.ChatId(-1001234567890L), ChannelQueryParser.parse("-1001234567890"))
        assertEquals(ChannelQuery.SupergroupId(1234567890L), ChannelQueryParser.parse("1234567890"))
        assertNull(ChannelQueryParser.parse("   "))
    }

    @Test
    fun `linking a channel creates folder named after channel and syncs its media safely`() = runBlocking {
        val sourceChatId = -100999888777L
        val repo = LinkedChannelRepositoryImpl(
            telegramClient = telegram,
            storageChannelDao = database.storageChannelDao(),
            folderDao = database.folderDao(),
            activeChannel = harness.activeChannel,
            publishScheduler = harness.scheduler
        )

        val linked = repo.linkChannel(
            parentId = null,
            channel = TelegramChannel(chatId = sourceChatId, title = "Movies Archive", username = "movies_archive")
        )
        assertTrue(linked is AppResult.Success)
        val folder = (linked as AppResult.Success).value
        assertEquals("Movies Archive", folder.name)

        val storedFolder = database.folderDao().byId(folder.id)!!
        assertEquals(sourceChatId, LinkedChannelMeta.sourceChatIdOf(storedFolder.extra))

        telegram.extraChatDocuments[sourceChatId] = listOf(
            RemoteDocument(
                chatId = sourceChatId,
                messageId = 101L,
                remoteFileId = "vid-101",
                uniqueFileId = "uniq-101",
                fileName = "clip.mp4",
                mimeType = "video/mp4",
                sizeBytes = 10_000,
                caption = "Great clip",
                dateSeconds = 500
            ),
            RemoteDocument(
                chatId = sourceChatId,
                messageId = 102L,
                remoteFileId = "img-102",
                uniqueFileId = "uniq-102",
                fileName = "photo_102.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 2_000,
                caption = "",
                dateSeconds = 501
            )
        )

        val sync = harness.newSync()
        val firstSync = sync.syncLinkedChannel(folder.id)
        assertTrue(firstSync is AppResult.Success)
        assertEquals(2, (firstSync as AppResult.Success).value.inserted)

        val filesInFolder = database.fileDao().filesInFolder(folder.id, TEST_CHAT)
        assertEquals(2, filesInFolder.size)
        assertTrue(filesInFolder.all { LinkedChannelMeta.sourceChatIdOf(it.manifestExtra) == sourceChatId })

        // Main drive fullResync must NOT prune linked channel files
        telegram.documents = listOf(document(1L, harness.caption(manifest("own-1", "own.txt"))))
        sync.fullResync()
        assertEquals(2, database.fileDao().filesInFolder(folder.id, TEST_CHAT).size)

        // FileManifestPublisher must NEVER edit captions on external channel messages
        val publisher = FileManifestPublisher(
            telegram,
            harness.codec,
            harness.folderPaths,
            database.filePartDao(),
            database.captionOverrideDao()
        )
        val linkedFile = database.fileDao().filesInFolder(folder.id, TEST_CHAT).first()
        assertTrue(publisher.publish(linkedFile) is AppResult.Success)
        assertTrue(telegram.editedCaptions.isEmpty())

        // Deleting permanently from TeleDrive must NEVER delete messages from the external Telegram channel
        val trashRepo = TrashRepositoryImpl(
            storagePaths = harness.storagePaths,
            fileDao = database.fileDao(),
            folderDao = database.folderDao(),
            backupDao = database.backupDao(),
            thumbnailDao = database.thumbnailDao(),
            telegramClient = telegram,
            secureFileDeleter = SecureFileDeleter(),
            publishScheduler = harness.scheduler,
            pendingDeleteDao = database.pendingDeleteDao(),
            filePartDao = database.filePartDao(),
            activeChannel = harness.activeChannel,
            transferRepository = object : TransferRepository by unused() {
                override suspend fun cancelForFiles(fileIds: List<String>) = Unit
            },
            tombstoneDao = database.folderTombstoneDao()
        )
        assertTrue(trashRepo.moveFolderToTrash(folder.id) is AppResult.Success)
        assertTrue(trashRepo.deleteFolderPermanently(folder.id) is AppResult.Success)
        assertTrue(telegram.deletedMessages.isEmpty())
        assertNull(database.folderDao().byId(folder.id))
        assertTrue(database.fileDao().filesInFolder(folder.id, TEST_CHAT).isEmpty())
    }

    @Test
    fun `stream source resolves size after range request when initial size is zero`() = runBlocking {
        val payload = ByteArray(1024) { (it % 127).toByte() }
        var started = false
        val client = object : TelegramClient by unused() {
            override suspend fun resolveFile(remoteFileId: String) = TelegramFileInfo(
                fileId = 42,
                sizeBytes = 0L,
                localPath = null,
                isDownloadingCompleted = false,
                isDownloadingActive = false,
                downloadOffset = 0L,
                downloadedPrefixSize = 0L
            )

            override suspend fun getFileInfo(fileId: Int) = TelegramFileInfo(
                fileId = fileId,
                sizeBytes = if (started) payload.size.toLong() else 0L,
                localPath = null,
                isDownloadingCompleted = false,
                isDownloadingActive = started,
                downloadOffset = 0L,
                downloadedPrefixSize = if (started) payload.size.toLong() else 0L
            )

            override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) {
                started = true
            }

            override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray =
                payload.copyOfRange(offset.toInt(), (offset + count).toInt())

            override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = emptyFlow()

            override fun claimFile(fileId: Int) = Unit

            override fun releaseFile(fileId: Int) = Unit

            override suspend fun cancelFileDownload(fileId: Int) = Unit
        }

        val source = TelegramMediaByteSource(client, "video-remote-id")
        assertEquals(payload.size.toLong(), source.size())
        assertArrayEquals(payload.copyOfRange(0, 256), source.read(0, 256))
        source.close()
    }
}
