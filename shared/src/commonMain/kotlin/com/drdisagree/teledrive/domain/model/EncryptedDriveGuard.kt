package com.drdisagree.teledrive.domain.model

import com.drdisagree.teledrive.domain.repository.ChannelRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first

sealed interface DriveUploadGuard {
    data object Allowed : DriveUploadGuard
    data object AllowedUnencryptedBypass : DriveUploadGuard
    data object BlockedNeedsRestore : DriveUploadGuard
}

/**
 * Upload-only guard: a drive that holds encrypted content must have a usable key on this device
 * before new uploads are accepted, unless the user explicitly chose to upload it unencrypted.
 */
object EncryptedDriveGuard {

    fun decide(
        drive: DriveChannel?,
        bypassedChatIds: Set<Long>
    ): DriveUploadGuard {
        if (drive == null) return DriveUploadGuard.Allowed

        val hasEncryptedContent = drive.lockedFiles > 0 || drive.ownKey || drive.sharedKey
        if (!hasEncryptedContent) return DriveUploadGuard.Allowed
        if (drive.keyReady) return DriveUploadGuard.Allowed
        if (drive.chatId in bypassedChatIds) return DriveUploadGuard.AllowedUnencryptedBypass
        return DriveUploadGuard.BlockedNeedsRestore
    }
}

/** Device-local side effects of the guard: bypass memory and post-restore encryption toggle. */
class EncryptedDriveGuardActions(
    private val settingsRepository: SettingsRepository,
    private val channelRepository: ChannelRepository
) {

    suspend fun bypassedDrives(): Set<Long> =
        settingsRepository.preferences.first().unencryptedUploadDrives

    suspend fun bypassForUnencryptedUpload(chatId: Long) {
        channelRepository.setEncryptUploads(chatId, false)
        settingsRepository.update {
            it.copy(unencryptedUploadDrives = it.unencryptedUploadDrives + chatId)
        }
    }

    suspend fun clearBypass(chatId: Long) {
        settingsRepository.update {
            it.copy(unencryptedUploadDrives = it.unencryptedUploadDrives - chatId)
        }
    }

    /** A successful key restore turns encryption back on and forgets any bypass for the drive. */
    suspend fun onKeyRestored(chatId: Long) {
        channelRepository.setEncryptUploads(chatId, true)
        clearBypass(chatId)
    }
}
