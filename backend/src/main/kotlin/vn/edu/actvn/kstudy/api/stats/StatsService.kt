package vn.edu.actvn.kstudy.api.stats

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import vn.edu.actvn.kstudy.api.attendance.AttendanceSessionRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.stats.dto.ActiveSessionItem
import vn.edu.actvn.kstudy.api.stats.dto.AdminStatsResponse
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.time.Clock

@Service
class StatsService(
    private val users: UserRepository,
    private val classes: CourseClassRepository,
    private val sessions: AttendanceSessionRepository,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun adminStats(): AdminStatsResponse {
        val active = sessions.findActiveOfActiveClasses(clock.instant())
        val names = classes.findAllById(active.map { it.classId }.distinct()).associate { it.id to it.name }
        return AdminStatsResponse(
            students = users.countByRoleAndEnabledTrue(Role.STUDENT),
            teachers = users.countByRoleAndEnabledTrue(Role.TEACHER),
            classes = classes.countByArchivedAtIsNull(),
            activeSessions = active.map { ActiveSessionItem(it.id!!, it.classId, names[it.classId], it.openedAt) },
        )
    }
}
