package vn.edu.actvn.kstudy.data.repository

import kotlinx.coroutines.runBlocking
import okio.Buffer
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import vn.edu.actvn.kstudy.data.model.DeviceStatus
import vn.edu.actvn.kstudy.data.model.LeaveAttachment
import vn.edu.actvn.kstudy.data.model.LeaveRequest
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.FilePart
import vn.edu.actvn.kstudy.data.remote.tokenJson

// Bước 16 phía repository: tổng hợp điểm danh nhiều trang, duyệt thiết bị, tải minh chứng, đổi mật khẩu tạm hết hạn
class Buoc16RepositoryTest : RepositoryTestBase() {

    private fun classEntry(id: Int) = """{
        "class":{"id":$id,"name":"Lớp $id","academicYear":"2025-2026","room":"101","studentCount":1,"teacherId":9,
                 "teacherName":"Nguyễn Văn An","schedule":"Thứ 2 (07:30-09:00)","startDate":"2026-09-01","endDate":"2026-12-20","absencePenalty":1.0},
        "students":[{"id":21,"username":"sv1","fullName":"Học sinh 1","studentCode":"SV001"}],
        "sessions":[],"records":[]}"""

    private fun page(ids: IntRange, page: Int, total: Int) =
        """{"items":[${ids.joinToString(",") { classEntry(it) }}],"page":$page,"size":50,"totalItems":$total}"""

    // --- GET /api/attendance/overview ---

    @Test
    fun `tong hop diem danh doc het cac trang voi size 50`() = runBlocking {
        server.enqueue(json(page(1..50, 0, 120)))
        server.enqueue(json(page(51..100, 1, 120)))
        server.enqueue(json(page(101..120, 2, 120)))

        val all = AttendanceStatsRepository().getAllAttendance()

        assertEquals(120, all.size)
        assertEquals("Lớp 1", all.first().courseClass.name)
        assertEquals("Lớp 120", all.last().courseClass.name)
        skipRefresh()
        assertEquals("/api/attendance/overview?page=0&size=50", server.takeRequest().path)
        assertEquals("/api/attendance/overview?page=1&size=50", server.takeRequest().path)
        assertEquals("/api/attendance/overview?page=2&size=50", server.takeRequest().path)
        assertEquals("chỉ 3 yêu cầu, không phải 1 + 120", 4, server.requestCount)
    }

    @Test
    fun `tong hop diem danh dung o trang dau khi du lop, sinh vien va giang vien cung dung mot duong`() = runBlocking {
        server.enqueue(json(page(1..2, 0, 2)))
        server.enqueue(json(page(1..2, 0, 2)))

        assertEquals(2, AttendanceStatsRepository().getAttendanceForStudent("21").size)
        assertEquals(2, AttendanceStatsRepository().getAttendanceForTeacher("9").size)

        skipRefresh()
        assertEquals("/api/attendance/overview?page=0&size=50", server.takeRequest().path)
        assertEquals("/api/attendance/overview?page=0&size=50", server.takeRequest().path)
    }

    // Giảng viên/admin: server kẹp size về 10 dù app xin 50; vòng lặp dựa vào totalItems nên vẫn đủ lớp
    @Test
    fun `tong hop diem danh dung khi server kep size nho hon size da xin`() = runBlocking {
        fun clamped(ids: IntRange, page: Int) =
            """{"items":[${ids.joinToString(",") { classEntry(it) }}],"page":$page,"size":10,"totalItems":25}"""
        server.enqueue(json(clamped(1..10, 0)))
        server.enqueue(json(clamped(11..20, 1)))
        server.enqueue(json(clamped(21..25, 2)))

        val all = AttendanceStatsRepository().getAllAttendance()

        assertEquals(25, all.size)
        assertEquals("Lớp 25", all.last().courseClass.name)
        skipRefresh()
        assertEquals("/api/attendance/overview?page=0&size=50", server.takeRequest().path)
        assertEquals("/api/attendance/overview?page=1&size=50", server.takeRequest().path)
        assertEquals("/api/attendance/overview?page=2&size=50", server.takeRequest().path)
        assertEquals(4, server.requestCount)
    }

    // Hạn mức 30 lần/phút: 429 dừng ngay với thông báo tiếng Việt, không thử lại vô hạn
    @Test
    fun `tong hop diem danh gap 429 thi bao loi tieng Viet va dung ngay`() = runBlocking {
        server.enqueue(json("""{"items":[${classEntry(1)}],"page":0,"size":10,"totalItems":25}"""))
        server.enqueue(json("""{"code":"RATE_LIMITED","message":"Too many requests"}""", 429).setHeader("Retry-After", "20"))

        try {
            AttendanceStatsRepository().getAllAttendance()
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals(429, e.httpStatus)
            assertEquals("Bạn thao tác quá nhanh. Vui lòng thử lại sau 20 giây.", e.message)
            assertEquals(20L, e.retryAfterSeconds)
        }
        assertEquals("refresh + trang 0 + trang 429, không gọi thêm", 3, server.requestCount)
    }

    @Test
    fun `tong hop diem danh khong lap vo han khi may chu bao totalItems qua lon`() = runBlocking {
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                if (request.path!!.contains("auth/refresh")) {
                    json(tokenJson("A1", "R1"))
                } else {
                    json("""{"items":[${classEntry(1)}],"page":0,"size":10,"totalItems":1000000}""")
                }
        }

        try {
            AttendanceStatsRepository().getAllAttendance()
            fail("phải báo lỗi thay vì trả danh sách thiếu")
        } catch (e: ApiError) {
            assertEquals("TOO_MANY_PAGES", e.code)
        }
        assertTrue("dừng sau tối đa 50 trang (+1 lần refresh)", server.requestCount <= 51)
    }

    @Test
    fun `tong hop diem danh dung khi may chu tra trang rong`() = runBlocking {
        server.enqueue(json("""{"items":[],"page":0,"size":50,"totalItems":0}"""))

        assertTrue(AttendanceStatsRepository().getAllAttendance().isEmpty())
    }

    // --- Duyệt thiết bị ---

    private fun device(id: Int, status: String, user: Int = 21) =
        """{"id":$id,"userId":$user,"name":"Pixel $id","status":"$status","createdAt":"2026-10-01T01:00:00Z",
            "username":"sv$user","fullName":"Học sinh $user","studentCode":"SV0$user","approvedAt":null}"""

    @Test
    fun `pending doc danh sach may cho duyet kem chu may`() = runBlocking {
        server.enqueue(json("[${device(5, "PENDING")}]"))

        val devices = AdminDeviceRepository().pending()

        assertEquals(1, devices.size)
        assertEquals("5", devices[0].id)
        assertEquals("21", devices[0].userId)
        assertEquals("Học sinh 21", devices[0].fullName)
        assertEquals("SV021", devices[0].studentCode)
        assertEquals(DeviceStatus.PENDING, devices[0].status)
        assertEquals(0L, devices[0].approvedAt)
        skipRefresh()
        assertEquals("/api/admin/devices/pending", server.takeRequest().path)
    }

    @Test
    fun `forUser goi dung duong dan va hasActiveDevice chi dung khi co may ACTIVE`() = runBlocking {
        server.enqueue(json("[${device(5, "PENDING")},${device(4, "REVOKED")}]"))
        server.enqueue(json("[${device(5, "PENDING")},${device(3, "ACTIVE")}]"))
        val repository = AdminDeviceRepository()

        assertFalse(repository.hasActiveDevice("21"))
        assertTrue(repository.hasActiveDevice("21"))

        skipRefresh()
        assertEquals("/api/admin/users/21/devices", server.takeRequest().path)
    }

    @Test
    fun `approve va revoke la POST, revoke co than rong de co Content-Length`() = runBlocking {
        server.enqueue(json(device(5, "ACTIVE")))
        server.enqueue(json(device(5, "REVOKED")))
        val repository = AdminDeviceRepository()

        repository.approve("5")
        repository.revoke("5")

        skipRefresh()
        val approve = server.takeRequest()
        assertEquals("POST", approve.method)
        assertEquals("/api/admin/devices/5/approve", approve.path)
        val revoke = server.takeRequest()
        assertEquals("POST", revoke.method)
        assertEquals("/api/admin/devices/5/revoke", revoke.path)
        assertEquals("{}", revoke.body.readUtf8())
    }

    @Test
    fun `thiet bi khong hop le thi ne ma nguoi dung 404 duoc bao bang thong bao cua server`() = runBlocking {
        server.enqueue(json("""{"code":"NOT_FOUND","message":"Không tìm thấy"}""", 404))

        try {
            AdminDeviceRepository().forUser("999")
            fail("phải ném ApiError")
        } catch (e: ApiError) {
            assertEquals(404, e.httpStatus)
        }
    }

    // --- Minh chứng đơn nghỉ ---

    private val request = LeaveRequest(id = "5", classId = "4")
    private val attachment = LeaveAttachment("9", "giay-kham.pdf", "application/pdf", 12)

    @Test
    fun `tai minh chung dung duong dan va nhan dien loai theo noi dung`() = runBlocking {
        val pdf = "%PDF-1.4 noi dung".toByteArray()
        server.enqueue(MockResponse().setBody(Buffer().write(pdf)).setHeader("Content-Type", "image/png"))

        val file = LeaveRequestRepository().downloadAttachment(request, attachment)

        assertEquals("application/pdf", file.contentType)
        assertEquals(pdf.size, file.bytes.size)
        skipRefresh()
        assertEquals("/api/leave-requests/5/attachments/9", server.takeRequest().path)
    }

    @Test
    fun `tai minh chung khong phai JPEG PNG PDF thi tu choi`() = runBlocking {
        server.enqueue(MockResponse().setBody("<html>not a file</html>"))

        try {
            LeaveRequestRepository().downloadAttachment(request, attachment)
            fail("phải từ chối")
        } catch (e: ApiError) {
            assertEquals("FILE_INVALID", e.code)
        }
    }

    @Test
    fun `tai minh chung vuot 6 MB thi bi chan, khong nap vao bo nho`() = runBlocking {
        // Content-Length lớn hơn 6 MB: dừng ngay ở phần đầu phản hồi
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(6 * 1024 * 1024 + 1))))

        try {
            LeaveRequestRepository().downloadAttachment(request, attachment)
            fail("phải chặn")
        } catch (e: ApiError) {
            assertEquals("FILE_TOO_LARGE", e.code)
        }
    }

    @Test
    fun `don nghi doc danh sach tep minh chung va gui tep bang multipart`() = runBlocking {
        server.enqueue(
            json(
                """{"id":5,"classId":4,"studentId":21,"studentName":"A","studentCode":"SV001","sessionId":null,
                "leaveDate":"2026-10-12","reason":"Ốm","status":"PENDING","reviewNote":null,"createdAt":"2026-10-11T01:00:00Z",
                "attachments":[{"id":9,"fileName":"minh-chung-1.pdf","contentType":"application/pdf","sizeBytes":12}]}"""
            )
        )

        val saved = LeaveRequestRepository().submit(
            LeaveRequest(classId = "4", date = "12/10/2026", reason = "Ốm"),
            listOf(FilePart("minh-chung-1.pdf", "application/pdf", "%PDF-1.4".toByteArray()))
        )

        assertEquals(listOf("minh-chung-1.pdf"), saved.attachmentNames)
        assertEquals("9", saved.attachments[0].id)
        assertEquals("application/pdf", saved.attachments[0].contentType)
        skipRefresh()
        val sent = server.takeRequest()
        assertTrue(sent.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        val body = sent.body.readUtf8()
        assertTrue(body.contains("filename=\"minh-chung-1.pdf\""))
        assertTrue(body.contains("2026-10-12"))
    }

    // --- Đổi mật khẩu khi mật khẩu tạm hết hạn ---

    @Test
    fun `doi mat khau bang mat khau tam het han tra TEMP_EXPIRED kem thong diep tieng Viet`() = runBlocking {
        server.enqueue(json("""{"code":"TEMP_PASSWORD_EXPIRED","message":"x"}""", 401))

        val outcome = ApiAuthRepository().changePassword("tam", "Moi-12345-abc")

        assertEquals(PasswordChange.TEMP_EXPIRED, outcome.result)
        assertEquals("Mật khẩu tạm đã hết hạn, hãy liên hệ quản trị viên để được cấp lại", outcome.message)
    }

    @Test
    fun `doi mat khau sai mat khau hien tai van la WRONG_CURRENT`() = runBlocking {
        server.enqueue(json("""{"code":"WRONG_PASSWORD","message":"Mật khẩu hiện tại không đúng"}""", 400))

        assertEquals(PasswordChange.WRONG_CURRENT, ApiAuthRepository().changePassword("sai", "Moi-12345-abc").result)
    }

    // --- Mật khẩu tạm có hạn ở danh sách admin ---

    @Test
    fun `danh sach tai khoan doc han mat khau tam`() = runBlocking {
        val users = JSONObject(
            """{"id":2,"username":"sv001","role":"STUDENT","fullName":"B","enabled":true,"mustChangePassword":true,
            "temporaryPasswordExpiresAt":"2026-10-14T01:00:00Z"}"""
        )

        val api = vn.edu.actvn.kstudy.data.remote.ApiUser.from(users)

        assertEquals("2026-10-14T01:00:00Z", api.temporaryPasswordExpiresAt)
        assertTrue(api.toStudent().tempPasswordExpiresAt > 0L)
    }
}
