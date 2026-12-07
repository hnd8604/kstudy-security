package vn.edu.actvn.kstudy.data.repository

import vn.edu.actvn.kstudy.data.model.AppNotification
import vn.edu.actvn.kstudy.data.model.AttendanceSession
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.model.LeaveAttachment
import vn.edu.actvn.kstudy.data.model.LeaveRequest
import vn.edu.actvn.kstudy.data.model.PersonalInfo
import vn.edu.actvn.kstudy.data.model.Student
import vn.edu.actvn.kstudy.data.model.Teacher
import vn.edu.actvn.kstudy.data.model.User
import vn.edu.actvn.kstudy.data.remote.ApiClass
import vn.edu.actvn.kstudy.data.remote.ApiLeaveRequest
import vn.edu.actvn.kstudy.data.remote.ApiNotification
import vn.edu.actvn.kstudy.data.remote.ApiSession
import vn.edu.actvn.kstudy.data.remote.ApiStudentSummary
import vn.edu.actvn.kstudy.data.remote.ApiUser
import vn.edu.actvn.kstudy.util.ApiDates

// Chuyển dữ liệu của backend (id số Long, ngày ISO) sang model của app (id chuỗi, ngày dd/MM/yyyy).
// Id của app luôn là chuỗi số của server; đổi ngược bằng apiId().

// Id chuỗi của app -> id số của server. Ném IllegalArgumentException khi không phải số
// (ví dụ id cũ "api-7" cũ còn sót): không bao giờ ghép chuỗi lạ vào đường dẫn.
internal fun apiId(id: String): Long =
    id.trim().toLongOrNull() ?: throw IllegalArgumentException("Mã không hợp lệ")

internal fun ApiUser.toPersonalInfo() = PersonalInfo(
    email = email,
    dateOfBirth = ApiDates.isoToAppDate(dateOfBirth),
    gender = ApiDates.genderFromApi(gender),
    address = address,
)

internal fun ApiUser.toUser() = User(
    id = id.toString(),
    username = username,
    passwordHash = "",
    fullName = fullName,
    role = role,
    phone = phone,
    mustChangePassword = mustChangePassword,
    personal = toPersonalInfo(),
    studentCode = studentCode,
    className = className,
    major = major,
    subject = subject,
    department = department,
    degree = degree,
)

internal fun ApiUser.toStudent() = Student(
    id = id.toString(),
    userId = id.toString(),
    name = fullName,
    studentCode = studentCode,
    className = className,
    phone = phone,
    major = major,
    personal = toPersonalInfo(),
    enabled = enabled,
    tempPasswordExpiresAt = ApiDates.instantToMillis(temporaryPasswordExpiresAt),
)

internal fun ApiUser.toTeacher() = Teacher(
    id = id.toString(),
    userId = id.toString(),
    name = fullName,
    subject = subject,
    phone = phone,
    department = department,
    degree = degree,
    personal = toPersonalInfo(),
    enabled = enabled,
    tempPasswordExpiresAt = ApiDates.instantToMillis(temporaryPasswordExpiresAt),
)

internal fun ApiStudentSummary.toStudent() = Student(
    id = id.toString(),
    userId = id.toString(),
    name = fullName,
    studentCode = studentCode,
)

internal fun ApiClass.toCourseClass() = CourseClass(
    id = id.toString(),
    name = name,
    academicYear = academicYear,
    teacherId = teacherId.toString(),
    room = room,
    schedule = schedule,
    startDate = ApiDates.isoToAppDate(startDate),
    endDate = ApiDates.isoToAppDate(endDate),
    totalStudents = studentCount.toInt(),
    teacherName = teacherName,
    absencePenalty = absencePenalty,
)

// Phiên của server không có mã tĩnh/khóa/tọa độ: app không bao giờ giữ chúng (server ký và kiểm tra)
internal fun ApiSession.toAttendanceSession() = AttendanceSession(
    id = id.toString(),
    classId = classId.toString(),
    date = ApiDates.sessionDate(openedAt),
    isActive = active,
    openedAt = ApiDates.instantToMillis(openedAt),
    lateAfterMinutes = lateAfterMinutes,
)

internal fun ApiLeaveRequest.toLeaveRequest() = LeaveRequest(
    id = id.toString(),
    classId = classId.toString(),
    studentId = studentId.toString(),
    studentName = studentName,
    studentCode = studentCode,
    // Đơn gắn buổi (sessionId) không có ngày: dùng ngày tạo đơn để hiển thị
    date = ApiDates.isoToAppDate(leaveDate).ifEmpty { ApiDates.sessionDate(createdAt).substringBefore(' ') },
    reason = reason,
    status = status,
    createdAt = ApiDates.instantToMillis(createdAt),
    reviewNote = reviewNote.orEmpty(),
    attachments = attachments.map { LeaveAttachment(it.id.toString(), it.fileName, it.contentType, it.sizeBytes) },
)

internal fun ApiNotification.toAppNotification() = AppNotification(
    id = id.toString(),
    type = type,
    title = title,
    body = body,
    createdAt = ApiDates.instantToMillis(createdAt),
    read = read,
)
