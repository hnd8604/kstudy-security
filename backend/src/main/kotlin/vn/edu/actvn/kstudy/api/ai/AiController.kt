package vn.edu.actvn.kstudy.api.ai

import jakarta.validation.Valid
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.ai.dto.AiChatRequest
import vn.edu.actvn.kstudy.api.ai.dto.AiChatResponse
import vn.edu.actvn.kstudy.api.security.AuthUser

// Trợ lý AI cho mọi vai trò đã đăng nhập. Vai trò lấy từ token (AuthUser), không nhận từ body.
@RestController
@RequestMapping("/api/ai")
@PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
class AiController(private val aiService: AiService) {
    @PostMapping("/chat")
    fun chat(user: AuthUser, @Valid @RequestBody req: AiChatRequest): AiChatResponse = aiService.chat(user, req)
}
