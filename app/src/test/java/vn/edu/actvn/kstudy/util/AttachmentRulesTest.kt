package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class AttachmentRulesTest {

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)
    private val pdf = "%PDF-1.7 noi dung".toByteArray()

    @Test
    fun sniffType_recognisesJpegPngAndPdfByContent() {
        assertEquals(AttachmentRules.JPEG, AttachmentRules.sniffType(jpeg))
        assertEquals(AttachmentRules.PNG, AttachmentRules.sniffType(png))
        assertEquals(AttachmentRules.PDF, AttachmentRules.sniffType(pdf))
        assertNull(AttachmentRules.sniffType("GIF89a".toByteArray()))
        assertNull(AttachmentRules.sniffType("<html>".toByteArray()))
        assertNull(AttachmentRules.sniffType(ByteArray(0)))
    }

    @Test
    fun check_acceptsAllowedTypesAndNamesTheFileItself() {
        val result = AttachmentRules.check("image/jpeg", jpeg, 0)

        assertNull(result.problem)
        assertEquals("minh-chung-1.jpg", result.part!!.fileName)
        assertEquals("image/jpeg", result.part!!.contentType)
        assertEquals("minh-chung-3.pdf", AttachmentRules.check("application/pdf", pdf, 2).part!!.fileName)
        assertEquals("minh-chung-2.png", AttachmentRules.check(null, png, 1).part!!.fileName)
    }

    @Test
    fun check_rejectsATypeThatIsNotAllowed() {
        // Khai báo GIF dù nội dung là JPEG, hoặc nội dung không phải JPEG/PNG/PDF
        assertEquals(AttachmentRules.BAD_TYPE_MESSAGE, AttachmentRules.check("image/gif", jpeg, 0).problem)
        assertEquals(AttachmentRules.BAD_TYPE_MESSAGE, AttachmentRules.check("application/pdf", "MZ.exe".toByteArray(), 0).problem)
        assertEquals(AttachmentRules.BAD_TYPE_MESSAGE, AttachmentRules.check("image/jpeg", "<script>".toByteArray(), 0).problem)
    }

    @Test
    fun check_acceptsAGenericDeclaredTypeWhenTheContentIsRight() {
        assertNull(AttachmentRules.check("application/octet-stream", pdf, 0).problem)
    }

    @Test
    fun check_rejectsAFileOverFiveMegabytes() {
        val exactly = jpeg + ByteArray((AttachmentRules.MAX_BYTES - jpeg.size).toInt())
        val over = exactly + byteArrayOf(0)

        assertNull(AttachmentRules.check("image/jpeg", exactly, 0).problem)
        assertEquals(AttachmentRules.TOO_LARGE_MESSAGE, AttachmentRules.check("image/jpeg", over, 0).problem)
        assertEquals("null = đọc vượt trần", AttachmentRules.TOO_LARGE_MESSAGE, AttachmentRules.check("image/jpeg", null, 0).problem)
    }

    @Test
    fun check_rejectsAnEmptyFile() {
        assertEquals(AttachmentRules.EMPTY_MESSAGE, AttachmentRules.check("image/png", ByteArray(0), 0).problem)
    }

    @Test
    fun problemWithCount_allowsUpToThreeFiles() {
        assertNull(AttachmentRules.problemWithCount(0))
        assertNull(AttachmentRules.problemWithCount(3))
        assertEquals(AttachmentRules.TOO_MANY_MESSAGE, AttachmentRules.problemWithCount(4))
    }

    @Test
    fun readCapped_stopsReadingOnceTheLimitIsPassed() {
        val limit = 1000L
        assertEquals(1000, AttachmentRules.readCapped(ByteArrayInputStream(ByteArray(1000)), limit)!!.size)
        assertNull(AttachmentRules.readCapped(ByteArrayInputStream(ByteArray(1001)), limit))

        // Luồng vô hạn không làm treo hay tốn bộ nhớ: dừng ngay khi vượt trần
        val endless = object : java.io.InputStream() {
            var served = 0L
            override fun read(): Int { served++; return 1 }
            override fun read(b: ByteArray, off: Int, len: Int): Int { served += len; return len }
        }
        assertNull(AttachmentRules.readCapped(endless, limit))
        assertTrue(endless.served < limit + 64 * 1024)
    }

    @Test
    fun picker_onlyOffersTheThreeAllowedTypes() {
        assertEquals(listOf("image/jpeg", "image/png", "application/pdf"), AttachmentRules.ALLOWED_TYPES.toList())
    }

    @Test
    fun extensionOf_followsTheCheckedType() {
        assertEquals("jpg", AttachmentRules.extensionOf(AttachmentRules.JPEG))
        assertEquals("png", AttachmentRules.extensionOf(AttachmentRules.PNG))
        assertEquals("pdf", AttachmentRules.extensionOf(AttachmentRules.PDF))
        assertEquals("bin", AttachmentRules.extensionOf("text/html"))
    }
}
