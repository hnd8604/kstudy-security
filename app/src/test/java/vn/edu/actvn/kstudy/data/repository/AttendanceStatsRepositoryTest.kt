package vn.edu.actvn.kstudy.data.repository

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.edu.actvn.kstudy.util.AttendanceAnalyzer

class AttendanceStatsRepositoryTest : RepositoryTestBase() {

    private val repository = AttendanceStatsRepository()

    private val attendance = """{
        "class":{"id":4,"name":"Toán cao cấp A1","academicYear":"2025-2026","room":"101","studentCount":2,"teacherId":9,
                 "teacherName":"Nguyễn Văn An","schedule":"Thứ 2 (07:30-09:00)","startDate":"2026-09-01","endDate":"2026-12-20","absencePenalty":2.0},
        "students":[{"id":21,"username":"sv1","fullName":"Học sinh 1","studentCode":"SV001"},
                    {"id":22,"username":"sv2","fullName":"Học sinh 2","studentCode":"SV002"}],
        "sessions":[{"id":100,"classId":4,"expiresAt":"2026-09-08T01:00:00Z","lateAfterMinutes":10,"requireLocation":false,
                     "radiusMeters":0,"active":false,"openedAt":"2026-09-08T00:30:00Z"},
                    {"id":101,"classId":4,"expiresAt":"2026-09-15T01:00:00Z","lateAfterMinutes":10,"requireLocation":false,
                     "radiusMeters":0,"active":false,"openedAt":"2026-09-15T00:30:00Z"}],
        "records":[{"sessionId":100,"studentId":21,"status":"PRESENT","checkedInAt":"2026-09-08T00:35:00Z"},
                   {"sessionId":100,"studentId":22,"status":"ABSENT","checkedInAt":null},
                   {"sessionId":101,"studentId":21,"status":"LATE","checkedInAt":"2026-09-15T00:50:00Z"},
                   {"sessionId":101,"studentId":22,"status":"EXCUSED","checkedInAt":null}]}"""

    @Test
    fun `getClassAttendance doi sang ClassAttendanceData ma analyzer dung duoc`() = runBlocking {
        server.enqueue(json(attendance))

        val data = repository.getClassAttendance("4")!!

        assertEquals("Toán cao cấp A1", data.courseClass.name)
        assertEquals("4", data.courseClass.id)
        assertEquals("01/09/2026", data.courseClass.startDate)
        assertEquals(2.0, data.courseClass.absencePenalty, 0.0)
        assertEquals(listOf("SV001", "SV002"), data.students.map { it.studentCode })
        assertEquals(2, data.sessions.size)
        assertEquals(4, data.records.size)
        val record = data.records.first { it.sessionId == "100" && it.studentId == "22" }
        assertEquals("Học sinh 2", record.studentName)
        assertEquals("ABSENT", record.status)
        assertEquals("-", record.timeMarked)

        // Dữ liệu này đi thẳng vào AttendanceAnalyzer như trước khi chuyển sang API
        val report = AttendanceAnalyzer.analyzeClass(data)
        assertEquals(2, report.sessions.size)

        skipRefresh()
        assertEquals("/api/classes/4/attendance", server.takeRequest().path)
    }

    @Test
    fun `lop khong thuoc nguoi nay thi 404 va tra ve null`() = runBlocking {
        server.enqueue(json("""{"code":"NOT_FOUND","message":"Không tìm thấy"}""", 404))

        assertNull(repository.getClassAttendance("999"))
    }

    @Test
    fun `setAbsencePenalty goi PUT absence-penalty`() = runBlocking {
        server.enqueue(json("{}"))

        repository.setAbsencePenalty("4", 1.5)

        skipRefresh()
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/classes/4/absence-penalty", request.path)
        assertEquals(1.5, JSONObject(request.body.readUtf8()).getDouble("absencePenalty"), 0.0)
    }
}
