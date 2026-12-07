package vn.edu.actvn.kstudy.api.attendance

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import vn.edu.actvn.kstudy.api.attendance.dto.HistoryItem
import java.time.Instant

interface AttendanceSessionRepository : JpaRepository<AttendanceSession, Long> {
    fun findFirstByClassIdAndClosedAtIsNull(classId: Long): AttendanceSession?
    fun findAllByClassIdOrderByOpenedAtDesc(classId: Long): List<AttendanceSession>
    fun findAllByClassIdInOrderByOpenedAtDesc(classIds: Collection<Long>): List<AttendanceSession>
    fun findAllByClosedAtIsNullAndExpiresAtBefore(now: Instant): List<AttendanceSession>

    // Khóa dòng phiên khi đóng: đóng tay và tự đóng cùng lúc thì chỉ một bên tạo bản ghi ABSENT
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from AttendanceSession s where s.id = :id")
    fun findForUpdateById(@Param("id") id: Long): AttendanceSession?

    // Phiên đang mở của các lớp chưa xóa mềm (cho thống kê admin)
    @Query(
        "select s from AttendanceSession s where s.closedAt is null and s.expiresAt > :now " +
            "and s.classId in (select c.id from vn.edu.actvn.kstudy.api.classroom.CourseClass c where c.archivedAt is null) order by s.openedAt desc"
    )
    fun findActiveOfActiveClasses(@Param("now") now: Instant): List<AttendanceSession>

    @Query("select s from AttendanceSession s where s.closedAt is null and s.expiresAt > :now and s.classId in :classIds")
    fun findActiveForClasses(@Param("classIds") classIds: Collection<Long>, @Param("now") now: Instant): List<AttendanceSession>
}

interface AttendanceRecordRepository : JpaRepository<AttendanceRecord, Long> {
    fun findBySessionIdAndStudentId(sessionId: Long, studentId: Long): AttendanceRecord?

    // Khóa dòng khi đọc để SỬA: duyệt đơn nghỉ và sửa điểm danh thủ công cùng lúc thì lần lượt từng bên,
    // nên giá trị cũ ("from") trong audit luôn đúng và không bên nào ghi đè mất bên kia
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from AttendanceRecord r where r.sessionId = :sessionId and r.studentId = :studentId")
    fun findForUpdate(@Param("sessionId") sessionId: Long, @Param("studentId") studentId: Long): AttendanceRecord?
    fun existsBySessionIdAndStudentId(sessionId: Long, studentId: Long): Boolean
    fun findAllBySessionId(sessionId: Long): List<AttendanceRecord>

    // Dữ liệu cho GET /api/classes/{classId}/attendance và /api/attendance/overview: MỘT truy vấn cho cả danh sách lớp (các lớp đã được kiểm quyền và còn hoạt động trước khi gọi).
    // Truy vấn con theo lớp, tham số hóa. Bản `ForStudent` lọc theo id sinh viên NGAY Ở TRUY VẤN (id lấy từ token), không lọc sau.
    @Query("select r from AttendanceRecord r where r.sessionId in (select s.id from AttendanceSession s where s.classId in :classIds) order by r.sessionId, r.studentId")
    fun findAllByClassIds(@Param("classIds") classIds: Collection<Long>): List<AttendanceRecord>

    @Query(
        "select r from AttendanceRecord r where r.studentId = :studentId " +
            "and r.sessionId in (select s.id from AttendanceSession s where s.classId in :classIds) order by r.sessionId"
    )
    fun findAllByClassIdsForStudent(@Param("classIds") classIds: Collection<Long>, @Param("studentId") studentId: Long): List<AttendanceRecord>

    @Query(
        """
        select new vn.edu.actvn.kstudy.api.attendance.dto.HistoryItem(
            s.id, c.id, c.name, s.openedAt, r.status, r.method, r.checkedInAt)
        from AttendanceRecord r, AttendanceSession s, vn.edu.actvn.kstudy.api.classroom.CourseClass c
        where r.sessionId = s.id and s.classId = c.id and c.archivedAt is null and r.studentId = :studentId
        order by s.openedAt desc
        """
    )
    fun findHistory(@Param("studentId") studentId: Long): List<HistoryItem>
}
