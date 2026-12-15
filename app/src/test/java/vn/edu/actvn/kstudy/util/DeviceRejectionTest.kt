package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceRejectionTest {

    @Test
    fun `may moi dang cho duyet thi bao cho duyet`() {
        // Cài lại app / máy mới: đăng ký ra PENDING, server trả BAD_SIGNATURE vì còn máy cũ ACTIVE
        assertEquals(DeviceRejection.PENDING_MESSAGE, DeviceRejection.forBadSignature("PENDING"))
    }

    @Test
    fun `may khong con trong danh sach thi bao bi thu hoi hoac tu choi`() {
        // Admin từ chối yêu cầu hoặc đã duyệt máy khác: máy này REVOKED, không có trong GET /api/devices/me
        assertEquals(DeviceRejection.NOT_APPROVED_MESSAGE, DeviceRejection.forBadSignature(null))
    }

    @Test
    fun `may van dang duoc duyet thi giu thong bao cua server`() {
        assertNull(DeviceRejection.forBadSignature("ACTIVE"))
    }
}
