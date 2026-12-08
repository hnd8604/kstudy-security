package vn.edu.actvn.kstudy.util

import vn.edu.actvn.kstudy.data.model.AttendanceStatus
import vn.edu.actvn.kstudy.data.model.ClassAttendanceData
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.model.Role
import vn.edu.actvn.kstudy.data.model.Student

// Dựng phần `context` (DỮ LIỆU điểm danh dạng văn bản) gửi tới POST /api/ai/chat. System instruction
// (vai trò trợ lý, tiếng Việt, chỉ dựa vào dữ liệu, không bịa số liệu) do SERVER cố định; app chỉ cung cấp dữ liệu
// và các quy định chuyên cần như dữ kiện. Mọi con số trích dẫn phải đến từ AttendanceAnalyzer.
// Độ dài được AiLimits.fitContext cắt về tối đa 16000 ký tự (và cả thân yêu cầu ≤60 KB) khi gửi.
object AiPromptBuilder {

    private const val EXCUSED_RULE =
        "\"Có phép\" là buổi vắng có đơn xin nghỉ đã được giáo viên duyệt: không tính là đi học, " +
            "nhưng cũng không tính vào số buổi \"vắng\" dùng để xét cảnh báo và cấm thi."

    // Quy định chuyên cần dưới dạng dữ kiện để mô hình quote đúng
    private fun rules(): String = """
QUY ĐỊNH CHUYÊN CẦN:
- Vắng quá ${AttendanceAnalyzer.BAN_THRESHOLD_PERCENT}% số buổi đã học của một lớp thì có nguy cơ bị cấm thi; vắng quá ${AttendanceAnalyzer.WARNING_THRESHOLD_PERCENT}% là mức cảnh báo. Đi muộn vẫn được tính là có đi học.
- $EXCUSED_RULE
- Số liệu chỉ tính các buổi đã chốt (phiên điểm danh đã đóng).
""".trim()

    fun chatContext(role: Role, userName: String, today: String, data: String): String {
        val roleLabel = when (role) {
            Role.ADMIN -> "quản trị viên"
            Role.TEACHER -> "giáo viên"
            Role.STUDENT -> "học sinh"
        }
        return """
Người đang trò chuyện: $roleLabel ${userName.ifBlank { "(chưa rõ tên)" }}. Hôm nay là $today.

${rules()}

DỮ LIỆU ĐIỂM DANH:
$data
""".trim()
    }

    // Chỉ gồm bản ghi của chính học sinh này, không bao giờ có của bạn cùng lớp
    fun studentData(studentId: String, classes: List<ClassAttendanceData>, aliases: AiAliases? = null): String {
        if (classes.isEmpty()) return "Học sinh chưa được xếp vào lớp học nào."
        // Chính học sinh này lấy bí danh đầu tiên (SV01), rồi tới mọi sinh viên khác có trong dữ liệu
        aliases?.registerAll(classes.flatMap { it.students }.filter { it.id == studentId })
        aliases?.registerAll(classes.flatMap { it.students })
        val stats = AttendanceAnalyzer.analyzeStudent(studentId, classes)
        val sb = StringBuilder()
        sb.appendLine("Số lớp đang học: ${stats.size}")
        for (stat in stats) {
            sb.appendLine(classHeading(stat.courseClass))
            sb.appendLine("- ${classInfo(stat.courseClass, includeTeacher = true)}")
            if (stat.history.isEmpty()) {
                sb.appendLine("- Chưa có buổi điểm danh nào đã chốt.")
                continue
            }
            sb.appendLine(
                "- Số buổi đã chốt: ${stat.count.total}. ${countText(stat.count)}. " +
                    "Đánh giá: ${AttendanceAnalyzer.riskLabel(stat.risk)}."
            )
            sb.appendLine(
                "- Điểm chuyên cần: ${AttendanceScore.outOfTen(stat.score)} " +
                    "(${AttendanceScore.rule(stat.courseClass.absencePenalty).replaceFirstChar { it.lowercase() }})."
            )
            val details = stat.history.joinToString("; ") { (session, status) ->
                "${session.date}: ${AttendanceStatus.label(status)}"
            }
            sb.appendLine("- Chi tiết từng buổi: $details")
        }
        return sb.toString().trim()
    }

    // aliases != null: họ tên và mã sinh viên được thay bằng bí danh SV01... (xem AiAliases); null: giữ nguyên (chỉ để test)
    fun teacherData(classes: List<ClassAttendanceData>, aliases: AiAliases? = null): String {
        if (classes.isEmpty()) return "Giáo viên chưa được phân công lớp học nào."
        aliases?.registerAll(classes.flatMap { it.students })
        val sb = StringBuilder()
        sb.appendLine("Số lớp đang dạy: ${classes.size}")
        for (data in classes.sortedBy { it.courseClass.name }) {
            sb.appendLine(classDetail(AttendanceAnalyzer.analyzeClass(data), includeTeacher = false, aliases))
        }
        return sb.toString().trim()
    }

    fun adminData(classes: List<ClassAttendanceData>, aliases: AiAliases? = null): String {
        if (classes.isEmpty()) return "Hệ thống chưa có lớp học nào."
        aliases?.registerAll(classes.flatMap { it.students })
        val reports = classes.sortedBy { it.courseClass.name }.map { AttendanceAnalyzer.analyzeClass(it) }
        val overall = reports.fold(StatusCount()) { acc, report -> acc + report.overall }
        val sb = StringBuilder()
        sb.appendLine("Toàn hệ thống: ${reports.size} lớp học. ${countText(overall)}.")
        for (report in reports) {
            sb.appendLine(classHeading(report.courseClass))
            sb.appendLine(
                "- ${classInfo(report.courseClass, includeTeacher = true)}; " +
                    "Sĩ số: ${report.students.size}; Số buổi đã chốt: ${report.sessions.size}"
            )
            sb.appendLine("- Tổng hợp: ${countText(report.overall)}.")
            sb.appendLine("- Học sinh cần lưu ý: ${atRiskText(report, aliases)}")
        }
        return sb.toString().trim()
    }

    // Phân tích một lớp: dữ liệu đi vào context, yêu cầu (ngắn, dưới 1000 ký tự) là message
    fun classAnalysisContext(report: ClassReport, aliases: AiAliases? = null): String {
        aliases?.registerAll(report.students.map { it.student })
        return classAnalysisText(report, aliases)
    }

    private fun classAnalysisText(report: ClassReport, aliases: AiAliases?): String = """
${rules()}

DỮ LIỆU ĐIỂM DANH:
${classDetail(report, includeTeacher = false, aliases)}
""".trim()

    fun classAnalysisMessage(): String = """
Hãy nhận xét tình hình chuyên cần của lớp trong dữ liệu, tối đa khoảng 150 từ, văn bản thuần không dùng Markdown, gồm đúng 3 phần:
1. Tổng quan: tỷ lệ đi học chung và xu hướng qua các buổi.
2. Học sinh cần lưu ý: nêu mã định danh (dạng SV01, SV02) và số buổi vắng (nếu không có thì nói là không có).
3. Đề xuất: 2 đến 3 việc giáo viên nên làm.
""".trim()

    // Bong bóng chat là TextView thường nên phải gỡ Markdown mà mô hình vẫn có thể sinh ra
    fun cleanReply(text: String): String {
        return text
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace(Regex("(?m)^[ \\t]{0,3}#{1,6}[ \\t]*"), "")
            .replace(Regex("(?m)^([ \\t]*)[*•][ \\t]+"), "$1- ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun classDetail(report: ClassReport, includeTeacher: Boolean, aliases: AiAliases?): String {
        val sb = StringBuilder()
        sb.appendLine(classHeading(report.courseClass))
        sb.appendLine(
            "- ${classInfo(report.courseClass, includeTeacher)}; " +
                "Sĩ số: ${report.students.size}; Số buổi đã chốt: ${report.sessions.size}"
        )
        if (report.sessions.isEmpty()) {
            sb.appendLine("- Chưa có buổi điểm danh nào đã chốt.")
            return sb.toString().trim()
        }
        sb.appendLine("- Tổng hợp cả lớp: ${countText(report.overall)}.")
        sb.appendLine("- Từng buổi:")
        for (stat in report.sessions) {
            val absent = namesWithStatus(report, stat.session.id, AttendanceStatus.ABSENT, aliases)
            val late = namesWithStatus(report, stat.session.id, AttendanceStatus.LATE, aliases)
            sb.appendLine("  + ${stat.session.date}: ${countText(stat.count)}. Vắng: $absent. Muộn: $late.")
        }
        sb.appendLine(
            "- Từng học sinh (điểm chuyên cần thang 10, " +
                "${AttendanceScore.rule(report.courseClass.absencePenalty).replaceFirstChar { it.lowercase() }}):"
        )
        for (stat in report.students) {
            sb.appendLine(
                "  + ${studentLabel(stat.student, aliases, codeFirst = true)}: ${countText(stat.count)}; " +
                    "${AttendanceAnalyzer.riskLabel(stat.risk)}; " +
                    "điểm chuyên cần ${AttendanceScore.format(report.scoreOf(stat))}"
            )
        }
        return sb.toString().trim()
    }

    private fun classHeading(courseClass: CourseClass): String {
        val year = if (courseClass.academicYear.isBlank()) "" else " (năm học ${courseClass.academicYear})"
        return "Lớp \"${courseClass.name}\"$year"
    }

    private fun classInfo(courseClass: CourseClass, includeTeacher: Boolean): String {
        val parts = ArrayList<String>()
        if (includeTeacher) parts.add("Giáo viên: ${courseClass.teacherName.ifBlank { "chưa rõ" }}")
        parts.add("Phòng: ${courseClass.room.ifBlank { "chưa rõ" }}")
        parts.add("Lịch học: ${courseClass.schedule.ifBlank { "chưa có" }}")
        return parts.joinToString("; ")
    }

    private fun countText(count: StatusCount): String {
        val rate = count.attendanceRate?.let { "$it%" } ?: "chưa có dữ liệu"
        val excused = if (count.excused > 0) ", có phép ${count.excused}" else ""
        return "có mặt ${count.present}, muộn ${count.late}, vắng ${count.absent}$excused, tỷ lệ đi học $rate"
    }

    private fun namesWithStatus(report: ClassReport, sessionId: String, status: String, aliases: AiAliases?): String {
        val names = report.students
            .filter { report.statusOf(it.student.id, sessionId) == status }
            .map { aliases?.aliasOf(it.student) ?: it.student.name }
        return if (names.isEmpty()) "không có" else names.joinToString(", ")
    }

    private fun atRiskText(report: ClassReport, aliases: AiAliases?): String {
        val atRisk = report.atRisk
        if (atRisk.isEmpty()) return "không có."
        return atRisk.joinToString("; ") { stat ->
            "${studentLabel(stat.student, aliases)} " +
                "${AttendanceAnalyzer.absenceSummary(stat.count)} - ${AttendanceAnalyzer.riskLabel(stat.risk)}"
        }
    }

    // Cách gọi một học sinh trong văn bản gửi AI: bí danh nếu có, không thì "tên (mã)" như trước
    // (codeFirst: "mã tên", dùng ở danh sách từng học sinh)
    private fun studentLabel(student: Student, aliases: AiAliases?, codeFirst: Boolean = false): String = when {
        aliases != null -> aliases.aliasOf(student)
        codeFirst -> "${student.studentCode} ${student.name}"
        else -> "${student.name} (${student.studentCode})"
    }
}
