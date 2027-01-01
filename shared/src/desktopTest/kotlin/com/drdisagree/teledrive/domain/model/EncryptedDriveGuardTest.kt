package com.drdisagree.teledrive.domain.model

import com.drdisagree.teledrive.data.repository.FakeSettings
import com.drdisagree.teledrive.domain.repository.ChannelRepository
import com.drdisagree.teledrive.testing.unused
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedDriveGuardTest {

    @Test
    fun `encrypted content without a usable key is blocked`() {
        val drive = drive(lockedFiles = 2, keyReady = false)

        assertEquals(DriveUploadGuard.BlockedNeedsRestore, EncryptedDriveGuard.decide(drive, emptySet()))
    }

    @Test
    fun `encrypted content with a usable key is allowed`() {
        val drive = drive(lockedFiles = 2, keyReady = true)

        assertEquals(DriveUploadGuard.Allowed, EncryptedDriveGuard.decide(drive, emptySet()))
    }

    @Test
    fun `own key drive without the key is blocked`() {
        val drive = drive(ownKey = true, keyReady = false)

        assertEquals(DriveUploadGuard.BlockedNeedsRestore, EncryptedDriveGuard.decide(drive, emptySet()))
    }

    @Test
    fun `shared key drive without the key is blocked`() {
        val drive = drive(sharedKey = true, keyReady = false)

        assertEquals(DriveUploadGuard.BlockedNeedsRestore, EncryptedDriveGuard.decide(drive, emptySet()))
    }

    @Test
    fun `drive without encrypted content is allowed without bypass`() {
        val drive = drive(keyReady = false)

        assertEquals(DriveUploadGuard.Allowed, EncryptedDriveGuard.decide(drive, emptySet()))
    }

    @Test
    fun `no active drive is allowed`() {
        assertEquals(DriveUploadGuard.Allowed, EncryptedDriveGuard.decide(null, emptySet()))
    }

    @Test
    fun `bypass only applies to its own drive`() {
        val first = drive(chatId = 1, lockedFiles = 1, keyReady = false)
        val second = drive(chatId = 2, lockedFiles = 1, keyReady = false)

        assertEquals(
            DriveUploadGuard.AllowedUnencryptedBypass,
            EncryptedDriveGuard.decide(first, setOf(1))
        )
        assertEquals(
            DriveUploadGuard.BlockedNeedsRestore,
            EncryptedDriveGuard.decide(second, setOf(1))
        )
    }

    @Test
    fun `a usable key wins over a remembered bypass`() {
        val drive = drive(chatId = 1, lockedFiles = 1, keyReady = true)

        assertEquals(DriveUploadGuard.Allowed, EncryptedDriveGuard.decide(drive, setOf(1)))
    }

    @Test
    fun `bypass is remembered on the device and disables encryption for that drive`() = runBlocking {
        val settings = FakeSettings(UserPreferences())
        val channels = RecordingChannels()
        val actions = EncryptedDriveGuardActions(settings, channels)

        actions.bypassForUnencryptedUpload(7)

        assertEquals(listOf(7L to false), channels.encryptCalls)
        assertEquals(setOf(7L), actions.bypassedDrives())
    }

    @Test
    fun `a successful restore enables encryption and clears the bypass`() = runBlocking {
        val settings = FakeSettings(UserPreferences(unencryptedUploadDrives = setOf(7L, 9L)))
        val channels = RecordingChannels()
        val actions = EncryptedDriveGuardActions(settings, channels)

        actions.onKeyRestored(7)

        assertEquals(listOf(7L to true), channels.encryptCalls)
        assertEquals(setOf(9L), actions.bypassedDrives())
    }

    @Test
    fun `clearing a bypass leaves other drives untouched`() = runBlocking {
        val settings = FakeSettings(UserPreferences(unencryptedUploadDrives = setOf(7L, 9L)))
        val actions = EncryptedDriveGuardActions(settings, RecordingChannels())

        actions.clearBypass(7)

        assertEquals(setOf(9L), actions.bypassedDrives())
        assertFalse(7L in actions.bypassedDrives())
        assertTrue(9L in actions.bypassedDrives())
    }

    private fun drive(
        chatId: Long = 1,
        lockedFiles: Int = 0,
        ownKey: Boolean = false,
        sharedKey: Boolean = false,
        keyReady: Boolean = false
    ) = DriveChannel(
        chatId = chatId,
        title = "TeleDrive",
        fileCount = 0,
        remoteFileCount = 0,
        storedBytes = 0,
        backupFolders = emptySet(),
        ownKey = ownKey,
        keyReady = keyReady,
        photoPath = null,
        isActive = true,
        isIndexed = true,
        lastOpenedAt = 0,
        lockedFiles = lockedFiles,
        sharedKey = sharedKey
    )

    private class RecordingChannels : ChannelRepository by unused() {
        val encryptCalls = mutableListOf<Pair<Long, Boolean>>()

        override suspend fun setEncryptUploads(chatId: Long, encrypt: Boolean) {
            encryptCalls += chatId to encrypt
        }
    }
}
