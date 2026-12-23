package com.drdisagree.teledrive.domain.repository

import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.domain.model.DriveFolder
import com.drdisagree.teledrive.domain.model.TelegramChannel

interface LinkedChannelRepository {

    suspend fun listChannels(): AppResult<List<TelegramChannel>>

    suspend fun resolveChannel(query: String): AppResult<TelegramChannel>

    suspend fun linkChannel(parentId: String?, channel: TelegramChannel): AppResult<DriveFolder>

    suspend fun isLinkedChannelFolder(folderId: String): Boolean
}
