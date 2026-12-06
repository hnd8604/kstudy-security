package vn.edu.actvn.kstudy.api.classroom.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.common.TextPatterns
import vn.edu.actvn.kstudy.api.user.User

data class CreateClassRequest(
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val name: String,
    @field:NotBlank @field:Size(max = 20)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val academicYear: String,
    @field:Size(max = 50)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val room: String? = null,
    @field:NotNull
    val teacherId: Long,
)

data class AddMembersRequest(
    @field:NotEmpty @field:Size(max = 200)
    val studentIds: List<Long>,
)

data class ClassResponse(
    val id: Long,
    val name: String,
    val academicYear: String,
    val room: String?,
    val teacherId: Long,
    val teacherName: String?,
    val studentCount: Long,
)

data class StudentSummary(
    val id: Long,
    val username: String,
    val fullName: String,
    val studentCode: String?,
) {
    companion object {
        fun from(user: User) = StudentSummary(user.id!!, user.username, user.fullName, user.studentCode)
    }
}
