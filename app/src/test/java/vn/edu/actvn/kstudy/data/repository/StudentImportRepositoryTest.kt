package vn.edu.actvn.kstudy.data.repository

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import vn.edu.actvn.kstudy.util.StudentImport
import vn.edu.actvn.kstudy.data.model.PersonalInfo
import vn.edu.actvn.kstudy.data.model.Student
import vn.edu.actvn.kstudy.util.ImportedStudent

class StudentImportRepositoryTest : RepositoryTestBase() {

    private val repository = StudentImportRepository()

    private fun students(count: Int) = (1..count).map {
        ImportedStudent(
            username = "sv%04d".format(it),
            password = "",
            line = it + 1,
            student = Student(name = "Học sinh $it", studentCode = "SV%04d".format(it), className = "K18", personal = PersonalInfo())
        )
    }

    // Server giả: mỗi lô trả mật khẩu tạm "tmp-<username>"; lô nào có tên đăng nhập trong `conflictOn` thì 409
    private fun serve(conflictOn: Set<String> = emptySet(), failBatchNumber: Int? = null, busyFirst: Boolean = false) {
        var batches = 0
        var busySent = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/auth/refresh") {
                    return json("""{"accessToken":"A1","refreshToken":"R1","tokenType":"Bearer","expiresIn":900,
                        "user":{"id":1,"username":"admin","role":"ADMIN","fullName":"Admin","mustChangePassword":false,"enabled":true}}""")
                }
                if (request.path == "/api/admin/users/import") {
                    if (busyFirst && !busySent) {
                        busySent = true
                        return json("""{"code":"IMPORT_BUSY","message":"Đang có lượt nhập khác"}""", 503).setHeader("Retry-After", "1")
                    }
                    batches++
                    val rows = JSONObject(request.body.clone().readUtf8()).getJSONArray("students")
                    val names = (0 until rows.length()).map { rows.getJSONObject(it).getString("username") }
                    val bad = names.indexOfFirst { it in conflictOn }
                    if (failBatchNumber == batches || bad >= 0) {
                        val index = if (bad >= 0) bad else 0
                        return json(
                            """{"code":"IMPORT_CONFLICT","message":"Trùng dữ liệu","fields":{"students[$index].username":"Tên đăng nhập đã tồn tại"}}""",
                            409
                        )
                    }
                    val created = names.joinToString(",") {
                        """{"user":{"id":1,"username":"$it","role":"STUDENT","fullName":"x","mustChangePassword":true,"enabled":true},"temporaryPassword":"tmp-$it"}"""
                    }
                    return json("""{"created":[$created]}""", 201)
                }
                return json("{}")
            }
        }
    }

    private fun importRequests(): List<RecordedRequest> =
        generateSequence { server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS) }
            .filter { it.path == "/api/admin/users/import" }.toList()

    @Test
    fun `450 hoc sinh duoc gui thanh 3 lo 200, 200, 50 va mat khau tam khop theo ten dang nhap`() = runBlocking {
        serve()

        val created = repository.importStudents(students(450), classId = "7", alsoEnrollIds = emptyList())

        assertEquals(450, created.size)
        assertTrue(created.all { it.password == "tmp-${it.username}" })
        val bodies = importRequests().map { JSONObject(it.body.readUtf8()) }
        assertEquals(listOf(200, 200, 50), bodies.map { it.getJSONArray("students").length() })
        assertTrue("mọi lô đều xếp vào lớp", bodies.all { it.getLong("classId") == 7L })
    }

    @Test
    fun `dia chi tieng Viet dai thi lo nho hon de than JSON duoi 64 KB`() {
        val heavy = students(200).map {
            it.copy(student = it.student.copy(personal = it.student.personal.copy(address = "Số 1 đường Nguyễn Thượng Hiền, phường Ưng Hòa ".repeat(4).take(200))))
        }
        val batches = repository.batches(heavy)
        assertTrue("phải chia nhiều lô", batches.size > 1)
        assertEquals(200, batches.sumOf { it.size })
        assertTrue(batches.all { it.size <= StudentImport.BATCH_SIZE })
    }

    @Test
    fun `503 IMPORT_BUSY thi cho Retry-After roi gui lai lo do`() = runBlocking {
        serve(busyFirst = true)
        val created = repository.importStudents(students(3), classId = null, alsoEnrollIds = emptyList())
        assertEquals(listOf("tmp-sv0001", "tmp-sv0002", "tmp-sv0003"), created.map { it.password })
        assertEquals(2, importRequests().size)
    }

    @Test
    fun `app khong gui mat khau va truong trong gui null`() = runBlocking {
        serve()

        repository.importStudents(students(1), classId = null, alsoEnrollIds = emptyList())

        val body = JSONObject(importRequests().single().body.readUtf8())
        assertFalse(body.has("classId"))
        val row = body.getJSONArray("students").getJSONObject(0)
        assertFalse(row.has("password"))
        assertTrue(row.isNull("email"))
        assertTrue(row.isNull("dateOfBirth"))
        assertEquals("sv0001", row.getString("username"))
    }

    @Test
    fun `409 IMPORT_CONFLICT bao dung dong trong file va khong co tai khoan nao duoc tao`() = runBlocking {
        serve(conflictOn = setOf("sv0003"))

        try {
            repository.importStudents(students(5), classId = null, alsoEnrollIds = emptyList())
            fail("phải ném StudentImportException")
        } catch (e: StudentImportException) {
            // students[2] là học sinh thứ 3 = dòng 4 trong file (dòng 1 là tiêu đề)
            assertTrue(e.message!!, e.message!!.contains("Dòng 4 (tên đăng nhập): Tên đăng nhập đã tồn tại"))
            assertTrue(e.created.isEmpty())
        }
    }

    @Test
    fun `lo sau loi thi mat khau tam cua cac lo truoc van duoc giu trong ngoai le`() = runBlocking {
        serve(failBatchNumber = 2)

        try {
            repository.importStudents(students(250), classId = null, alsoEnrollIds = emptyList())
            fail("phải ném StudentImportException")
        } catch (e: StudentImportException) {
            assertEquals(200, e.created.size)
            assertTrue(e.created.all { it.password.startsWith("tmp-") })
            assertTrue(e.message!!.contains("Các lô trước đó đã được tạo"))
        }
    }

    @Test
    fun `sinh vien da co tai khoan duoc xep vao lop truoc khi import`() = runBlocking {
        serve()

        repository.importStudents(students(1), classId = "7", alsoEnrollIds = listOf("31", "32"))

        val seen = generateSequence { server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS) }.map { it.path }.toList()
        val enroll = seen.indexOf("/api/admin/classes/7/members")
        val import = seen.indexOf("/api/admin/users/import")
        assertTrue(enroll >= 0 && import > enroll)
    }

    @Test
    fun `getExistingAccounts doc ca tai khoan da khoa va email`() = runBlocking {
        server.enqueue(
            json(
                """[{"id":1,"username":"Admin","role":"ADMIN","fullName":"A","mustChangePassword":false,"enabled":true},
                    {"id":2,"username":"sv001","role":"STUDENT","fullName":"B","studentCode":"SV001","email":"B@x.vn","enabled":false,"mustChangePassword":false}]"""
            )
        )

        val existing = repository.getExistingAccounts()

        assertEquals(setOf("admin", "sv001"), existing.usernames)
        assertEquals(setOf("b@x.vn"), existing.emails)
        assertEquals(mapOf("SV001" to "2"), existing.studentIdsByCode)
        assertEquals(0, JSONArray("[]").length())
    }
}
