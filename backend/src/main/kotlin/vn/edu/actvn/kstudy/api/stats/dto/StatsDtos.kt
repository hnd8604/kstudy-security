package vn.edu.actvn.kstudy.api.stats.dto

import java.time.Instant

data class ActiveSessionItem(val sessionId: Long, val classId: Long, val className: String?, val openedAt: Instant)

// Chỉ đếm tài khoản đang bật và lớp chưa xóa mềm
data class AdminStatsResponse(val students: Long, val teachers: Long, val classes: Long, val activeSessions: List<ActiveSessionItem>)
