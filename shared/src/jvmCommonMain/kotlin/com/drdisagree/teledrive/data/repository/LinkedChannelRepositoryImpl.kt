package com.drdisagree.teledrive.data.repository

import com.drdisagree.teledrive.core.common.AppError
import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.files.FileNameUtils
import com.drdisagree.teledrive.core.publish.PublishScheduler
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramException
import com.drdisagree.teledrive.data.local.dao.FolderDao
import com.drdisagree.teledrive.data.local.dao.StorageChannelDao
import com.drdisagree.teledrive.data.local.entity.FolderEntity
import com.drdisagree.teledrive.data.mapper.toDomain
import com.drdisagree.teledrive.data.remote.telegram.LinkedChannelMeta
import com.drdisagree.teledrive.domain.model.DriveFolder
import com.drdisagree.teledrive.domain.model.TelegramChannel
import com.drdisagree.teledrive.domain.repository.LinkedChannelRepository
import java.util.UUID

class LinkedChannelRepositoryImpl(
    private val telegramClient: TelegramClient,
    private val storageChannelDao: StorageChannelDao,
    private val folderDao: FolderDao,
    private val activeChannel: ActiveChannel,
    private val publishScheduler: PublishScheduler
) : LinkedChannelRepository {

    override suspend fun listChannels(): AppResult<List<TelegramChannel>> = runTelegram {
        val storageIds = buildSet {
            addAll(storageChannelDao.all().map { it.chatId })
            activeChannel.id()?.let(::add)
        }

        val channels = telegramClient.listChannels()
            .filterNot { it.chatId in storageIds }
        AppResult.Success(channels)
    }

    override suspend fun resolveChannel(query: String): AppResult<TelegramChannel> = runTelegram {
        AppResult.Success(telegramClient.resolveChannel(query))
    }

    override suspend fun linkChannel(
        parentId: String?,
        channel: TelegramChannel
    ): AppResult<DriveFolder> {
        val activeChatId = activeChannel.id() ?: return AppResult.Failure(AppError.NotFound)
        if (channel.chatId == activeChatId) {
            return AppResult.Failure(AppError.UnsupportedOperation())
        }

        val existing = folderDao.allFolders(activeChatId).firstOrNull { folder ->
            folder.trashedAt == null && LinkedChannelMeta.sourceChatIdOf(folder.extra) == channel.chatId
        }
        if (existing != null) {
            return AppResult.Success(existing.toDomain())
        }

        val baseName = FileNameUtils.sanitize(channel.title.ifBlank { "Channel ${channel.chatId}" })
        val siblings = folderDao.namesIn(parentId, activeChatId)
        val uniqueName = uniqueFolderName(baseName, siblings)

        val now = System.currentTimeMillis()
        val folder = FolderEntity(
            id = UUID.randomUUID().toString(),
            chatId = activeChatId,
            parentId = parentId,
            name = uniqueName,
            createdAt = now,
            modifiedAt = now,
            changedAt = now,
            extra = LinkedChannelMeta.withSourceChatId(null, channel.chatId)
        )

        folderDao.upsert(folder)
        folderDao.markPendingPublish()
        publishScheduler.kick()

        return AppResult.Success(folder.toDomain())
    }

    override suspend fun isLinkedChannelFolder(folderId: String): Boolean {
        val folder = folderDao.byId(folderId) ?: return false
        return LinkedChannelMeta.isLinked(folder.extra)
    }

    private fun uniqueFolderName(desired: String, siblings: List<String>): String {
        if (siblings.none { it.equals(desired, ignoreCase = true) }) return desired

        return generateSequence(2) { it + 1 }
            .map { "$desired ($it)" }
            .first { candidate -> siblings.none { it.equals(candidate, ignoreCase = true) } }
    }

    private inline fun <T> runTelegram(block: () -> AppResult<T>): AppResult<T> = try {
        block()
    } catch (e: TelegramException) {
        AppResult.Failure(
            if (e.isRateLimit) AppError.RateLimited(e.retryAfterSeconds ?: 0)
            else AppError.TelegramError(e.code, e.message)
        )
    }
}
