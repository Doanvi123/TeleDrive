package com.drdisagree.teledrive.core.transfer

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupScanProgressTest {

    @Test
    fun `fraction is zero while the total is unknown`() {
        val progress = BackupScanProgress(running = true, scannedFiles = 20)

        assertEquals(0f, progress.fraction, 0f)
    }

    @Test
    fun `fraction reflects the scanned share`() {
        val progress = BackupScanProgress(running = true, scannedFiles = 25, totalFiles = 100)

        assertEquals(0.25f, progress.fraction, 0f)
    }

    @Test
    fun `fraction is clamped to one`() {
        val progress = BackupScanProgress(running = true, scannedFiles = 120, totalFiles = 100)

        assertEquals(1f, progress.fraction, 0f)
    }
}
