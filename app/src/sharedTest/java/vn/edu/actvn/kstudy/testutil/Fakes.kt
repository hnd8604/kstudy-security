package vn.edu.actvn.kstudy.testutil

import vn.edu.actvn.kstudy.data.ai.AiService
import vn.edu.actvn.kstudy.data.ai.AiTurn
import vn.edu.actvn.kstudy.data.model.ClassAttendanceData
import vn.edu.actvn.kstudy.data.model.CourseClass
import vn.edu.actvn.kstudy.data.repository.AttendanceDataSource
import vn.edu.actvn.kstudy.data.repository.StudentImportStore
import vn.edu.actvn.kstudy.util.ExistingAccounts
import vn.edu.actvn.kstudy.util.ImportedStudent

// Bản giả trong bộ nhớ thay cho backend
class FakeAttendanceDataSource(
    var classes: List<ClassAttendanceData> = emptyList()
) : AttendanceDataSource {

    var failure: Exception? = null
    val calls = mutableListOf<String>()

    override suspend fun getClassAttendance(classId: String): ClassAttendanceData? {
        calls.add("class:$classId")
        failure?.let { throw it }
        return classes.firstOrNull { it.courseClass.id == classId }
    }

    override suspend fun getAttendanceForTeacher(teacherId: String): List<ClassAttendanceData> {
        calls.add("teacher:$teacherId")
        failure?.let { throw it }
        return classes.filter { it.courseClass.teacherId == teacherId }
    }

    override suspend fun getAttendanceForStudent(studentId: String): List<ClassAttendanceData> {
        calls.add("student:$studentId")
        failure?.let { throw it }
        return classes.filter { data -> data.students.any { it.id == studentId } }
    }

    override suspend fun getAllAttendance(): List<ClassAttendanceData> {
        calls.add("all")
        failure?.let { throw it }
        return classes
    }

    override suspend fun getClassesForTeacher(teacherId: String): List<CourseClass> =
        getAttendanceForTeacher(teacherId).map { it.courseClass }

    override suspend fun getClassesForStudent(studentId: String): List<CourseClass> =
        getAttendanceForStudent(studentId).map { it.courseClass }

    override suspend fun setAbsencePenalty(classId: String, penalty: Double) {
        calls.add("penalty:$classId=$penalty")
        failure?.let { throw it }
        classes = classes.map { data ->
            if (data.courseClass.id == classId) {
                data.copy(courseClass = data.courseClass.copy(absencePenalty = penalty))
            } else {
                data
            }
        }
    }
}

// In-memory stand-in for the accounts and classes a student import reads and writes
class FakeStudentImportStore(
    var existing: ExistingAccounts = ExistingAccounts(),
    var classes: List<CourseClass> = emptyList()
) : StudentImportStore {

    data class Import(val students: List<ImportedStudent>, val classId: String?, val alsoEnrollIds: List<String>)

    var failure: Exception? = null
    val imports = mutableListOf<Import>()

    // Mật khẩu tạm "do server sinh": đoán trước được để test
    var passwordsMade = 0

    override suspend fun getExistingAccounts(): ExistingAccounts {
        failure?.let { throw it }
        return existing
    }

    override suspend fun getClasses(): List<CourseClass> {
        failure?.let { throw it }
        return classes
    }

    override suspend fun importStudents(
        students: List<ImportedStudent>,
        classId: String?,
        alsoEnrollIds: List<String>
    ): List<ImportedStudent> {
        failure?.let { throw it }
        imports.add(Import(students, classId, alsoEnrollIds))
        return students.map { it.copy(password = "matkhau${++passwordsMade}") }
    }
}

// Ghi lại những gì app sẽ gửi tới endpoint AI và trả lời theo kịch bản
class FakeAiService : AiService {

    data class Request(val context: String, val history: List<AiTurn>, val message: String)

    val requests = mutableListOf<Request>()
    var failure: Exception? = null
    var reply: (Request) -> String = { "Trả lời cho: ${it.message}" }

    override suspend fun generate(context: String, history: List<AiTurn>, message: String): String {
        val request = Request(context, history.toList(), message)
        requests.add(request)
        failure?.let { throw it }
        return reply(request)
    }
}
