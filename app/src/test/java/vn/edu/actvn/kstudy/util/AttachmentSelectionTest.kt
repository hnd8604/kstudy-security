package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.edu.actvn.kstudy.data.remote.FilePart

class AttachmentSelectionTest {

    private fun part(name: String) = FilePart(name, "application/pdf", "%PDF-".toByteArray())

    @Test
    fun whileReading_theSubmitButtonMustBeLocked() {
        val selection = AttachmentSelection()
        assertTrue(selection.canSubmit)

        selection.startReading()

        assertFalse("bấm Gửi sớm sẽ gửi danh sách rỗng", selection.canSubmit)
        assertTrue(selection.files.isEmpty())
    }

    @Test
    fun finishingTheCurrentRead_appliesTheFilesAndUnlocks() {
        val selection = AttachmentSelection()
        val token = selection.startReading()

        assertTrue(selection.finish(token, listOf(part("minh-chung-1.pdf"))))

        assertTrue(selection.canSubmit)
        assertEquals(listOf("minh-chung-1.pdf"), selection.files.map { it.fileName })
    }

    @Test
    fun aLateResultOfAClosedDialog_isDropped() {
        val selection = AttachmentSelection()
        val token = selection.startReading()

        selection.reset() // đóng hộp thoại (hoặc mở hộp thoại mới)
        val applied = selection.finish(token, listOf(part("cu.pdf")))

        assertFalse(applied)
        assertTrue("hộp thoại mới không bị dính tệp của hộp thoại cũ", selection.files.isEmpty())
        assertTrue(selection.canSubmit)
    }

    @Test
    fun aNewPickMakesTheOlderReadStale() {
        val selection = AttachmentSelection()
        val first = selection.startReading()
        val second = selection.startReading()

        assertFalse(selection.finish(first, listOf(part("a.pdf"))))
        assertFalse("lượt thứ hai vẫn đang đọc", selection.canSubmit)
        assertTrue(selection.finish(second, listOf(part("b.pdf"))))
        assertEquals(listOf("b.pdf"), selection.files.map { it.fileName })
    }

    @Test
    fun aRejectedPick_leavesNoFiles() {
        val selection = AttachmentSelection()
        val token = selection.startReading()

        assertTrue(selection.finish(token, emptyList()))

        assertTrue(selection.files.isEmpty())
        assertTrue(selection.canSubmit)
    }
}
