package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TempFilesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun file(dir: File, name: String, modified: Long) =
        File(dir, name).apply { writeText("x"); setLastModified(modified) }

    @Test
    fun deleteOlderThan_removesOnlyOldFiles() {
        val dir = folder.newFolder("attachments")
        val now = 10_000_000L
        val old = file(dir, "cu.pdf", now - TempFiles.ATTACHMENT_MAX_AGE_MS - 1)
        val exactly = file(dir, "dung-nguong.pdf", now - TempFiles.ATTACHMENT_MAX_AGE_MS)
        val fresh = file(dir, "moi.pdf", now - 1_000)

        val deleted = TempFiles.deleteOlderThan(dir, now, TempFiles.ATTACHMENT_MAX_AGE_MS)

        assertEquals(2, deleted)
        assertFalse(old.exists())
        assertFalse(exactly.exists())
        assertTrue("tệp vừa mở cho app ngoài vẫn còn", fresh.exists())
    }

    @Test
    fun deleteOlderThan_missingDirectoryIsFine() {
        assertEquals(0, TempFiles.deleteOlderThan(File(folder.root, "khong-co"), 1L, 1L))
    }
}
