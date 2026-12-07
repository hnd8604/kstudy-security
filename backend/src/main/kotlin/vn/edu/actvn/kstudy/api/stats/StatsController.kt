package vn.edu.actvn.kstudy.api.stats

import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.stats.dto.AdminStatsResponse

@RestController
@RequestMapping("/api/admin/stats")
@PreAuthorize("hasRole('ADMIN')")
class AdminStatsController(private val statsService: StatsService) {
    @GetMapping
    fun stats(): AdminStatsResponse = statsService.adminStats()
}
