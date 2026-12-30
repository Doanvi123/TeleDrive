package com.drdisagree.teledrive.presentation.files

import com.drdisagree.teledrive.presentation.common.UiText
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.files_import_copied
import com.drdisagree.teledrive.resources.files_import_duplicates
import com.drdisagree.teledrive.resources.files_import_failed
import com.drdisagree.teledrive.resources.files_import_restored
import com.drdisagree.teledrive.resources.files_import_uploading
import com.drdisagree.teledrive.resources.files_import_uploading_copied
import com.drdisagree.teledrive.resources.files_import_uploading_failed
import org.junit.Assert.assertEquals
import org.junit.Test

class FileImportCoordinatorSummaryTest {

    @Test
    fun `imported files report uploading`() {
        val text = summary(imported = 3, failed = 0)

        assertEquals(Res.string.files_import_uploading, (text as UiText.Resource).resource)
        assertEquals(listOf<Any>(3), text.args.toList())
    }

    @Test
    fun `mixed imported and copied files report both`() {
        val text = summary(imported = 2, copied = 1)

        assertEquals(Res.string.files_import_uploading_copied, (text as UiText.Resource).resource)
    }

    @Test
    fun `duplicates only report duplicates`() {
        val text = summary(duplicates = 4)

        assertEquals(Res.string.files_import_duplicates, (text as UiText.Resource).resource)
    }

    @Test
    fun `only copied files report copied`() {
        val text = summary(copied = 2)

        assertEquals(Res.string.files_import_copied, (text as UiText.Resource).resource)
    }

    @Test
    fun `restored files report restored`() {
        val text = summary(restored = 2)

        assertEquals(Res.string.files_import_restored, (text as UiText.Resource).resource)
    }

    @Test
    fun `failures without imports report failure`() {
        val text = summary(failed = 1)

        assertEquals(Res.string.files_import_failed, (text as UiText.Resource).resource)
    }

    @Test
    fun `partial failures with imports report both counts`() {
        val text = summary(imported = 2, failed = 1)

        assertEquals(Res.string.files_import_uploading_failed, (text as UiText.Resource).resource)
        assertEquals(listOf<Any>(2, 1), text.args.toList())
    }

    private fun summary(
        imported: Int = 0,
        restored: Int = 0,
        duplicates: Int = 0,
        copied: Int = 0,
        failed: Int = 0
    ): UiText = FileImportCoordinator.importSummary(imported, restored, duplicates, copied, failed)
}
