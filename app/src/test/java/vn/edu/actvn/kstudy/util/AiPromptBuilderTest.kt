package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.edu.actvn.kstudy.data.model.Role
import vn.edu.actvn.kstudy.testutil.TestData

class AiPromptBuilderTest {

    private val classes = listOf(TestData.sampleClass(), TestData.emptyClass())

    // --- Student ---

    @Test
    fun studentData_containsOwnStatisticsPerClass() {
        val data = AiPromptBuilder.studentData("s3", classes)

        assertTrue(data.contains("Số lớp đang học: 2"))
        assertTrue(data.contains("Lớp \"Toán cao cấp A1\" (năm học 2025-2026)"))
        assertTrue(data.contains("Giáo viên: Nguyễn Văn An"))
        assertTrue(data.contains("Phòng: Phòng 101"))
        assertTrue(data.contains("Lịch học: Thứ 2 (07:30-09:00)"))
        assertTrue(data.contains("Số buổi đã chốt: 5"))
        assertTrue(data.contains("có mặt 2, muộn 1, vắng 2, tỷ lệ đi học 60%"))
        assertTrue(data.contains("Đánh giá: Nguy cơ cấm thi"))
    }

    @Test
    fun studentData_listsEverySessionInOrder() {
        val data = AiPromptBuilder.studentData("s3", classes)

        assertTrue(
            data.contains(
                "01/09/2026: Vắng; 08/09/2026 07:31: Vắng; 15/09/2026 07:32: Có mặt; " +
                    "22/09/2026 07:33: Muộn; 29/09/2026 07:30: Có mặt"
            )
        )
    }

    @Test
    fun studentData_neverLeaksClassmates() {
        val data = AiPromptBuilder.studentData("s3", classes)

        assertFalse(data.contains("Học sinh 1"))
        assertFalse(data.contains("Học sinh 2"))
        assertFalse(data.contains("SV001"))
        assertFalse(data.contains("SV002"))
    }

    @Test
    fun studentData_withAliases_hasNoRealNamesOrCodes() {
        val aliases = AiAliases()
        val data = AiPromptBuilder.studentData("s3", classes, aliases)

        for (n in 1..3) {
            assertFalse(data.contains("Học sinh $n"))
            assertFalse(data.contains("SV00$n"))
        }
        // Chính học sinh này là SV01, rồi mọi sinh viên có trong dữ liệu đều có bí danh
        assertEquals("Học sinh 3 (SV003)", aliases.restore("SV01"))
        assertEquals(3, (1..3).count { aliases.restore("SV0$it") != "SV0$it" })
    }

    @Test
    fun teacherData_withAliases_hasNoRealNamesOrCodes_andAliasesEveryStudent() {
        val aliases = AiAliases()
        val data = AiPromptBuilder.teacherData(classes, aliases)

        for (n in 1..3) {
            assertFalse(data.contains("Học sinh $n"))
            assertFalse(data.contains("SV00$n"))
        }
        assertTrue(Regex("SV\\d\\d: có mặt 2, muộn 1, vắng 2").containsMatchIn(data))
        assertEquals(3, (1..3).count { aliases.restore("SV0$it") != "SV0$it" })
    }

    @Test
    fun adminData_withAliases_aliasesEveryStudentEvenThoseNotAtRisk() {
        val aliases = AiAliases()
        val data = AiPromptBuilder.adminData(classes, aliases)

        for (n in 1..3) assertFalse(data.contains("Học sinh $n"))
        // s1 (không có nguy cơ) không xuất hiện trong văn bản nhưng vẫn có bí danh để che tên khi người dùng gõ
        val hidden = aliases.hide("Học sinh 1 vắng mấy buổi?")
        assertTrue(Regex("^SV\\d\\d vắng mấy buổi\\?$").matches(hidden))
        assertEquals("Học sinh 1 (SV001) vắng mấy buổi?", aliases.restore(hidden))
    }

    @Test
    fun studentData_ignoresTheOpenSession() {
        val data = AiPromptBuilder.studentData("s1", classes)

        assertFalse(data.contains(TestData.OPEN_SESSION_DATE))
        assertTrue(data.contains("có mặt 5, muộn 0, vắng 0, tỷ lệ đi học 100%"))
    }

    @Test
    fun studentData_reportsExcusedAbsencesSeparately() {
        val base = TestData.sampleClass()
        val withApprovedLeave = base.copy(
            records = base.records.map {
                if (it.sessionId == "d1" && it.studentId == "s3") it.copy(status = "EXCUSED") else it
            }
        )

        val data = AiPromptBuilder.studentData("s3", listOf(withApprovedLeave))

        assertTrue(data.contains("có mặt 2, muộn 1, vắng 1, có phép 1, tỷ lệ đi học 60%"))
        assertTrue(data.contains("01/09/2026: Có phép; 08/09/2026 07:31: Vắng"))
        assertTrue(data.contains("Đánh giá: Cảnh báo chuyên cần"))
    }

    @Test
    fun studentData_classWithoutSessions_saysSo() {
        val data = AiPromptBuilder.studentData("s3", listOf(TestData.emptyClass()))

        assertTrue(data.contains("Lớp \"Anh văn B1\""))
        assertTrue(data.contains("Chưa có buổi điểm danh nào đã chốt."))
    }

    @Test
    fun studentData_withoutClasses_saysSo() {
        assertEquals("Học sinh chưa được xếp vào lớp học nào.", AiPromptBuilder.studentData("s3", emptyList()))
    }

    // --- Teacher ---

    @Test
    fun teacherData_containsEveryStudentWithCounts() {
        val data = AiPromptBuilder.teacherData(classes)

        assertTrue(data.contains("Số lớp đang dạy: 2"))
        assertTrue(data.contains("Sĩ số: 3; Số buổi đã chốt: 5"))
        assertTrue(data.contains("Tổng hợp cả lớp: có mặt 10, muộn 2, vắng 3, tỷ lệ đi học 80%."))
        assertTrue(data.contains("SV001 Học sinh 1: có mặt 5, muộn 0, vắng 0, tỷ lệ đi học 100%; Đạt yêu cầu"))
        assertTrue(data.contains("SV002 Học sinh 2: có mặt 3, muộn 1, vắng 1, tỷ lệ đi học 80%; Cảnh báo chuyên cần"))
        assertTrue(data.contains("SV003 Học sinh 3: có mặt 2, muộn 1, vắng 2, tỷ lệ đi học 60%; Nguy cơ cấm thi"))
    }

    @Test
    fun teacherData_namesAbsentAndLateStudentsPerSession() {
        val data = AiPromptBuilder.teacherData(classes)

        assertTrue(
            data.contains("01/09/2026: có mặt 2, muộn 0, vắng 1, tỷ lệ đi học 67%. Vắng: Học sinh 3. Muộn: không có.")
        )
        assertTrue(
            data.contains("08/09/2026 07:31: có mặt 1, muộn 1, vắng 1, tỷ lệ đi học 67%. Vắng: Học sinh 3. Muộn: Học sinh 2.")
        )
        assertTrue(
            data.contains("29/09/2026 07:30: có mặt 3, muộn 0, vắng 0, tỷ lệ đi học 100%. Vắng: không có. Muộn: không có.")
        )
    }

    @Test
    fun teacherData_ignoresTheOpenSession() {
        assertFalse(AiPromptBuilder.teacherData(classes).contains(TestData.OPEN_SESSION_DATE))
    }

    @Test
    fun teacherData_classWithoutSessions_saysSo() {
        val data = AiPromptBuilder.teacherData(listOf(TestData.emptyClass()))

        assertTrue(data.contains("Lớp \"Anh văn B1\""))
        assertTrue(data.contains("Chưa có buổi điểm danh nào đã chốt."))
    }

    @Test
    fun teacherData_withoutClasses_saysSo() {
        assertEquals("Giáo viên chưa được phân công lớp học nào.", AiPromptBuilder.teacherData(emptyList()))
    }

    // --- Admin ---

    @Test
    fun adminData_summarisesTheSystemAndEachClass() {
        val data = AiPromptBuilder.adminData(classes)

        assertTrue(data.contains("Toàn hệ thống: 2 lớp học. có mặt 10, muộn 2, vắng 3, tỷ lệ đi học 80%."))
        assertTrue(data.contains("Lớp \"Toán cao cấp A1\""))
        assertTrue(data.contains("Giáo viên: Nguyễn Văn An"))
        assertTrue(data.contains("Lớp \"Anh văn B1\""))
        assertTrue(data.contains("Giáo viên: Trần Thị Bình"))
    }

    @Test
    fun adminData_listsStudentsAtRiskMostSeriousFirst() {
        val data = AiPromptBuilder.adminData(classes)

        assertTrue(
            data.contains(
                "Học sinh cần lưu ý: Học sinh 3 (SV003) vắng 2/5 buổi (40%) - Nguy cơ cấm thi; " +
                    "Học sinh 2 (SV002) vắng 1/5 buổi (20%) - Cảnh báo chuyên cần"
            )
        )
        assertTrue(data.contains("Học sinh cần lưu ý: không có."))
    }

    @Test
    fun adminData_withoutClasses_saysSo() {
        assertEquals("Hệ thống chưa có lớp học nào.", AiPromptBuilder.adminData(emptyList()))
    }

    // --- Context and message (system instruction do server cố định) ---

    @Test
    fun chatContext_describesUserRulesAndData() {
        val context = AiPromptBuilder.chatContext(
            role = Role.STUDENT,
            userName = "Lê Minh Châu",
            today = "Chủ Nhật, 11/10/2026",
            data = "DỮ-LIỆU-MẪU"
        )

        assertTrue(context.contains("học sinh Lê Minh Châu"))
        assertTrue(context.contains("Hôm nay là Chủ Nhật, 11/10/2026"))
        assertTrue(context.contains("Vắng quá 20% số buổi"))
        assertTrue(context.contains("vắng quá 10% là mức cảnh báo"))
        assertTrue(context.contains("\"Có phép\" là buổi vắng có đơn xin nghỉ đã được giáo viên duyệt"))
        assertTrue(context.endsWith("DỮ LIỆU ĐIỂM DANH:\nDỮ-LIỆU-MẪU"))
    }

    @Test
    fun chatContext_namesTheRole() {
        fun context(role: Role) = AiPromptBuilder.chatContext(role, "An", "hôm nay", "x")

        assertTrue(context(Role.TEACHER).contains("giáo viên An"))
        assertTrue(context(Role.ADMIN).contains("quản trị viên An"))
        assertTrue(context(Role.STUDENT).contains("học sinh An"))
    }

    @Test
    fun chatContext_blankName_doesNotLeaveAGap() {
        val context = AiPromptBuilder.chatContext(Role.TEACHER, " ", "hôm nay", "x")

        assertTrue(context.contains("giáo viên (chưa rõ tên)"))
    }

    @Test
    fun classAnalysisContext_includesTheClassDataAndTheRule() {
        val context = AiPromptBuilder.classAnalysisContext(AttendanceAnalyzer.analyzeClass(TestData.sampleClass()))

        assertTrue(context.contains("Vắng quá 20% số buổi"))
        assertTrue(context.contains("Lớp \"Toán cao cấp A1\""))
        assertTrue(context.contains("SV003 Học sinh 3: có mặt 2, muộn 1, vắng 2"))
        assertTrue(context.contains("Tổng hợp cả lớp: có mặt 10, muộn 2, vắng 3, tỷ lệ đi học 80%."))
    }

    @Test
    fun classAnalysisMessage_asksForThreePartsAndFitsTheMessageLimit() {
        val message = AiPromptBuilder.classAnalysisMessage()

        assertTrue(message.contains("1. Tổng quan"))
        assertTrue(message.contains("2. Học sinh cần lưu ý"))
        assertTrue(message.contains("3. Đề xuất"))
        assertTrue(message.contains("không dùng Markdown"))
        assertTrue("server từ chối câu hỏi dài hơn 1000 ký tự", message.length <= vn.edu.actvn.kstudy.data.ai.AiLimits.MAX_MESSAGE)
    }

    // --- cleanReply ---

    @Test
    fun cleanReply_removesBoldCodeAndHeadings() {
        val raw = "## Tổng quan\n**Lớp** đi học `80%`.\n__Tốt__"

        assertEquals("Tổng quan\nLớp đi học 80%.\nTốt", AiPromptBuilder.cleanReply(raw))
    }

    @Test
    fun cleanReply_turnsStarBulletsIntoDashes() {
        val raw = "Danh sách:\n* Học sinh 3\n  * vắng 2 buổi\n• Học sinh 2\n- giữ nguyên"

        assertEquals(
            "Danh sách:\n- Học sinh 3\n  - vắng 2 buổi\n- Học sinh 2\n- giữ nguyên",
            AiPromptBuilder.cleanReply(raw)
        )
    }

    @Test
    fun cleanReply_collapsesBlankLinesAndTrims() {
        assertEquals("a\n\nb", AiPromptBuilder.cleanReply("\n\n a\n\n\n\nb \n"))
    }

    @Test
    fun cleanReply_keepsPlainTextUntouched() {
        val plain = "Bạn đã vắng 2/5 buổi (40%), 3 * 4 = 12."

        assertEquals(plain, AiPromptBuilder.cleanReply(plain))
    }

    @Test
    fun cleanReply_onlyMarkdown_becomesEmpty() {
        assertEquals("", AiPromptBuilder.cleanReply(" ** \n"))
    }
}
