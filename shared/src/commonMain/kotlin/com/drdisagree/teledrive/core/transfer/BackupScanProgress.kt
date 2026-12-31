package com.drdisagree.teledrive.core.transfer

/**
 * Live progress of a backup folder scan so the UI can show that the scan is moving. While the
 * folders are still being walked [totalFiles] is 0 and [scannedFiles] counts the files found so far;
 * once the walk finishes [totalFiles] is known and [scannedFiles] counts the processed files.
 */
data class BackupScanProgress(
    val running: Boolean = false,
    val scannedFiles: Int = 0,
    val totalFiles: Int = 0
) {
    val fraction: Float
        get() = if (totalFiles > 0) {
            (scannedFiles.toFloat() / totalFiles).coerceIn(0f, 1f)
        } else {
            0f
        }
}
