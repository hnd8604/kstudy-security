package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TempPasswordLabelTest {

    @Test
    fun noExpiry_showsNothing() {
        assertNull(TempPasswordLabel.of(0L, 1_000L))
    }

    @Test
    fun expired_tellsTheAdminToResetThePassword() {
        assertEquals("Mật khẩu tạm đã hết hạn, hãy đặt lại mật khẩu", TempPasswordLabel.of(500L, 1_000L))
        // Hạn "hết" tính khi now >= hạn, giống server
        assertEquals("Mật khẩu tạm đã hết hạn, hãy đặt lại mật khẩu", TempPasswordLabel.of(1_000L, 1_000L))
    }

    @Test
    fun stillValid_showsTheDeadline() {
        val label = TempPasswordLabel.of(System.currentTimeMillis() + 3_600_000L, System.currentTimeMillis())!!

        assertTrue(label.startsWith("Mật khẩu tạm hết hạn ngày "))
        assertTrue(Regex("\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2}$").containsMatchIn(label))
    }
}
