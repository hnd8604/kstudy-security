package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CheckInPayloadTest {

    @Test
    fun `chuoi ky giong het server`() {
        // Ví dụ trong CheckInRequest.signedMessage() của backend
        val message = CheckInPayload.signedMessage("KS1.5.115555.abc", null, 21.028511, 105.804817, 1733300000000)
        assertEquals("KSTUDY-CHECKIN-V1\nKS1.5.115555.abc\n\n21.0285110\n105.8048170\n1733300000000", message)
    }

    @Test
    fun `PIN viet hoa va thieu vi tri thi de trong`() {
        val message = CheckInPayload.signedMessage(null, "ab12cd", null, null, 42)
        assertEquals("KSTUDY-CHECKIN-V1\n\nAB12CD\n\n\n42", message)
    }

    @Test
    fun `toa do lam tron 7 chu so va dung dau cham du locale may la tieng Viet`() {
        val saved = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("vi-VN"))
        try {
            val message = CheckInPayload.signedMessage(null, "AAAAAA", -0.123456789, 179.99999999, 1)
            assertEquals("KSTUDY-CHECKIN-V1\n\nAAAAAA\n-0.1234568\n180.0000000\n1", message)
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun `phan loai ma QR va PIN`() {
        assertEquals(CheckInPayload.Code.Qr("KS1.12.3456.aB-_9"), CheckInPayload.classify("  KS1.12.3456.aB-_9 "))
        assertEquals(CheckInPayload.Code.Pin("A1B2C3"), CheckInPayload.classify("a1b2c3"))
    }

    @Test
    fun `tu choi ma la`() {
        assertNull(CheckInPayload.classify(""))
        assertNull(CheckInPayload.classify("12345"))
        assertNull(CheckInPayload.classify("1234567"))
        assertNull(CheckInPayload.classify("KS1.1.2.abc\nX"))
        assertNull(CheckInPayload.classify("KS1.1.2.abc' OR 1=1"))
        assertNull(CheckInPayload.classify("https://evil.example/KS1"))
        // Mã QR kiểu cũ (Firestore, sinh trên máy) không còn được chấp nhận
        assertNull(CheckInPayload.classify("ABCD-1234"))
    }
}
