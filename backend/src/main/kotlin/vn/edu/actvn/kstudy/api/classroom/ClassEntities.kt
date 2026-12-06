package vn.edu.actvn.kstudy.api.classroom

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import vn.edu.actvn.kstudy.api.user.User
import java.time.Instant

@Entity
@Table(name = "classes")
class CourseClass(
    @Column(nullable = false) var name: String,
    @Column(name = "academic_year", nullable = false) var academicYear: String,
    var room: String?,
    @Column(name = "teacher_id", nullable = false) var teacherId: Long,
    @Column(name = "created_at", nullable = false) val createdAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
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
    fun findAllByOrderByName(): List<CourseClass>
    fun findAllByTeacherIdOrderByName(teacherId: Long): List<CourseClass>

    @Query(
        """
        select c from CourseClass c
        where c.id in (select m.classId from ClassMember m where m.studentId = :studentId)
        order by c.name
        """
    )
    fun findAllForStudent(@Param("studentId") studentId: Long): List<CourseClass>
}

interface ClassMemberRepository : JpaRepository<ClassMember, Long> {
    fun existsByClassIdAndStudentId(classId: Long, studentId: Long): Boolean
    fun findByClassIdAndStudentId(classId: Long, studentId: Long): ClassMember?
    fun countByClassId(classId: Long): Long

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
