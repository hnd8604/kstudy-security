package vn.edu.actvn.kstudy.data.repository

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.edu.actvn.kstudy.data.model.PersonalInfo
import vn.edu.actvn.kstudy.data.model.Student

class AdminRepositoryTest : RepositoryTestBase() {

    private val repository = AdminRepository()

    @Test
    fun `getStats doc so lieu tong va phien dang mo trong mot lan goi`() = runBlocking {
        server.enqueue(
            json(
                """{"students":120,"teachers":9,"classes":14,"activeSessions":[
                   {"sessionId":31,"classId":4,"className":"Toán cao cấp A1","openedAt":"2026-12-07T01:30:00Z"},
                   {"sessionId":32,"classId":5,"className":"","openedAt":"2026-12-07T02:00:00Z"}]}"""
            )
        )

        val stats = repository.getStats()

        assertEquals(120, stats.students)
        assertEquals(9, stats.teachers)
        assertEquals(14, stats.classes)
        assertEquals(2, stats.activeSessions.size)
        assertEquals("Toán cao cấp A1", stats.activeSessions[0].first)
        assertTrue("ngày giờ hiển thị theo dd/MM/yyyy HH:mm", stats.activeSessions[0].second.matches(Regex("""\d{2}/\d{2}/\d{4} \d{2}:\d{2}""")))
        assertEquals("tên lớp trống thì có tên thay thế", "Lớp học", stats.activeSessions[1].first)

        skipRefresh()
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/admin/stats", request.path)
        assertEquals("chỉ một lần gọi", 2, server.requestCount)
    }

    @Test
    fun `addStudent tra ve mat khau tam do server sinh va khong gui mat khau`() = runBlocking {
        server.enqueue(
            json(
                """{"user":{"id":55,"username":"at180109","role":"STUDENT","fullName":"Phạm Thị Dung","studentCode":"AT180109",
                   "email":"dung@actvn.edu.vn","phone":null,"mustChangePassword":true,"enabled":true},
                   "temporaryPassword":"Tmp-Abc-12345"}""",
                201
            )
        )

        val credentials = repository.addStudent(
            "at180109",
            Student(
                name = "Phạm Thị Dung", studentCode = "AT180109", className = "AT18A", phone = "",
                personal = PersonalInfo(email = "dung@actvn.edu.vn")
            )
        )

        assertEquals("at180109", credentials.username)
        assertEquals("Phạm Thị Dung", credentials.fullName)
        assertEquals("Tmp-Abc-12345", credentials.temporaryPassword)

        skipRefresh()
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/admin/users", request.path)
        val sent = JSONObject(request.body.readUtf8())
        assertEquals("STUDENT", sent.getString("role"))
        assertEquals("at180109", sent.getString("username"))
        assertFalse("app không gửi mật khẩu", sent.has("password"))
        assertTrue("trường trống gửi null, không gửi chuỗi rỗng", sent.isNull("phone"))
    }

    @Test
    fun `resetPassword lay mat khau tam moi tu server`() = runBlocking {
        server.enqueue(json("""{"temporaryPassword":"Moi-98765"}"""))

        val credentials = repository.resetPassword("42", "Lê Văn An")

        assertEquals("Moi-98765", credentials.temporaryPassword)
        assertEquals("Lê Văn An", credentials.fullName)
        skipRefresh()
        assertEquals("/api/admin/users/42/reset-password", server.takeRequest().path)
    }

    @Test
    fun `xoa giao vien la khoa tai khoan enabled=false`() = runBlocking {
        server.enqueue(json("{}"))

        repository.deleteTeacher("17")

        skipRefresh()
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/admin/users/17/enabled", request.path)
        assertFalse(JSONObject(request.body.readUtf8()).getBoolean("enabled"))
    }

    @Test
    fun `getTeachers cho thay ca tai khoan da khoa`() = runBlocking {
        server.enqueue(
            json(
                """[{"id":1,"username":"gv1","role":"TEACHER","fullName":"A","enabled":true,"mustChangePassword":false},
                    {"id":2,"username":"gv2","role":"TEACHER","fullName":"B","enabled":false,"mustChangePassword":false}]"""
            )
        )

        val teachers = repository.getTeachers()

        assertEquals(listOf(true, false), teachers.map { it.enabled })
        assertNull(teachers.firstOrNull { it.userId == "3" })
    }
}
