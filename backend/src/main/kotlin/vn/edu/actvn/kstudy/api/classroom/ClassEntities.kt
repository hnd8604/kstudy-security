package vn.edu.actvn.kstudy.api.classroom

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import vn.edu.actvn.kstudy.api.user.User
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

@Entity
@Table(name = "classes")
class CourseClass(
    @Column(nullable = false) var name: String,
    @Column(name = "academic_year", nullable = false) var academicYear: String,
    var room: String?,
    @Column(name = "teacher_id", nullable = false) var teacherId: Long,
    @Column(name = "created_at", nullable = false) val createdAt: Instant,
    var schedule: String? = null,
    @Column(name = "start_date") var startDate: LocalDate? = null,
    @Column(name = "end_date") var endDate: LocalDate? = null,
    @Column(name = "absence_penalty", nullable = false, precision = 4, scale = 2) var absencePenalty: BigDecimal = BigDecimal.ONE,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    // Xóa mềm: khác null thì lớp biến mất khỏi mọi danh sách và mọi truy cập theo id (404). Mọi truy vấn lớp PHẢI lọc theo cột này.
    @Column(name = "archived_at")
    var archivedAt: Instant? = null
}

@Entity
@Table(name = "class_members")
class ClassMember(
    @Column(name = "class_id", nullable = false) val classId: Long,
    @Column(name = "student_id", nullable = false) val studentId: Long,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
}

interface CourseClassRepository : JpaRepository<CourseClass, Long> {
    // Mọi truy vấn dưới đây CHỈ trả lớp chưa xóa mềm (archived_at IS NULL). KHÔNG dùng findById/findAllById của JpaRepository cho đường truy cập
    // theo id từ client: chúng trả cả lớp đã xóa mềm (chỉ dùng để lấy tên hiển thị của dữ liệu lịch sử).
    fun findAllByArchivedAtIsNullOrderByName(): List<CourseClass>
    fun findAllByTeacherIdAndArchivedAtIsNullOrderByName(teacherId: Long): List<CourseClass>
    fun findByIdAndArchivedAtIsNull(id: Long): CourseClass?
    fun countByArchivedAtIsNull(): Long

    // Phân trang cho GET /api/attendance/overview (Pageable mang theo thứ tự name, id)
    fun findAllByArchivedAtIsNull(pageable: Pageable): Page<CourseClass>
    fun findAllByTeacherIdAndArchivedAtIsNull(teacherId: Long, pageable: Pageable): Page<CourseClass>

    @Query(
        value = "select c from CourseClass c where c.archivedAt is null and c.id in (select m.classId from ClassMember m where m.studentId = :studentId)",
        countQuery = "select count(c) from CourseClass c where c.archivedAt is null and c.id in (select m.classId from ClassMember m where m.studentId = :studentId)",
    )
    fun findPageForStudent(@Param("studentId") studentId: Long, pageable: Pageable): Page<CourseClass>

    @Query(
        """
        select c from CourseClass c
        where c.archivedAt is null and c.id in (select m.classId from ClassMember m where m.studentId = :studentId)
        order by c.name
        """
    )
    fun findAllForStudent(@Param("studentId") studentId: Long): List<CourseClass>

    // Khóa dòng lớp để sửa/xóa mềm/đổi hệ số: hai thao tác đồng thời chạy lần lượt, giá trị cũ trong audit luôn đúng
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CourseClass c where c.id = :id and c.archivedAt is null")
    fun findActiveForUpdate(@Param("id") id: Long): CourseClass?

    // Khóa CHIA SẺ khi mở phiên: xóa mềm (FOR UPDATE) phải chờ lượt mở phiên đang dở xong rồi mới thấy phiên mới, nên không có lớp đã xóa mềm mà vẫn còn phiên mở
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select c from CourseClass c where c.id = :id and c.archivedAt is null")
    fun findActiveForShare(@Param("id") id: Long): CourseClass?

    @Query("select c.name from CourseClass c where c.id = :id")
    fun findNameById(@Param("id") id: Long): String?
}

interface ClassMemberRepository : JpaRepository<ClassMember, Long> {
    // Sĩ số của nhiều lớp trong MỘT truy vấn (không N+1)
    interface MemberCount {
        val classId: Long
        val total: Long
    }

    fun existsByClassIdAndStudentId(classId: Long, studentId: Long): Boolean
    fun findByClassIdAndStudentId(classId: Long, studentId: Long): ClassMember?
    fun countByClassId(classId: Long): Long
    fun findAllByClassIdIn(classIds: Collection<Long>): List<ClassMember>
    fun findAllByClassIdInAndStudentId(classIds: Collection<Long>, studentId: Long): List<ClassMember>

    @Query("select m.classId as classId, count(m) as total from ClassMember m where m.classId in :classIds group by m.classId")
    fun countByClassIds(@Param("classIds") classIds: Collection<Long>): List<MemberCount>

    @Query("select m.classId from ClassMember m where m.studentId = :studentId")
    fun findClassIdsByStudentId(@Param("studentId") studentId: Long): List<Long>

    @Query(
        """
        select u from User u
        where u.id in (select m.studentId from ClassMember m where m.classId = :classId)
        order by u.username
        """
    )
    fun findStudents(@Param("classId") classId: Long): List<User>
}
