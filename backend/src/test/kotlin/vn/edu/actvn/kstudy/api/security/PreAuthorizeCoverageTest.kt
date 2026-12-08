package vn.edu.actvn.kstudy.api.security

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.aop.support.AopUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.IntegrationTest

// R11 / luật CLAUDE.md: MỌI endpoint có @PreAuthorize theo vai trò. Test cấu trúc: quét mọi @RestController, mỗi hàm xử lý request phải có
// @PreAuthorize (trên hàm hoặc trên lớp). Ngoại lệ DUY NHẤT là các endpoint công khai của AuthController (phải gọi được khi chưa đăng nhập,
// SecurityConfig đã permitAll đúng bốn đường dẫn này). Thêm endpoint mới mà quên @PreAuthorize thì test này đỏ.
class PreAuthorizeCoverageTest : IntegrationTest() {
    @Autowired lateinit var context: ApplicationContext

    private val publicEndpoints = setOf("AuthController.login", "AuthController.refresh", "AuthController.logout", "AuthController.register")

    @Test
    fun `moi endpoint co PreAuthorize, ngoai bon endpoint dang nhap cong khai`() {
        val missing = mutableListOf<String>()
        var checked = 0
        context.getBeansWithAnnotation(RestController::class.java).values.forEach { bean ->
            val type = AopUtils.getTargetClass(bean)
            val classLevel = AnnotatedElementUtils.hasAnnotation(type, PreAuthorize::class.java)
            type.declaredMethods.filter { AnnotatedElementUtils.hasAnnotation(it, RequestMapping::class.java) }.forEach { m ->
                checked++
                val name = "${type.simpleName}.${m.name}"
                val covered = classLevel || AnnotatedElementUtils.hasAnnotation(m, PreAuthorize::class.java)
                if (name in publicEndpoints) {
                    assertThat(covered).describedAs("$name là endpoint công khai, không được có @PreAuthorize").isFalse()
                } else if (!covered) {
                    missing += name
                }
            }
        }
        assertThat(checked).describedAs("phải quét được các endpoint").isGreaterThan(25)
        assertThat(missing).describedAs("endpoint thiếu @PreAuthorize").isEmpty()
    }

    @Test
    fun `chua dang nhap thi cac endpoint can dang nhap tra 401, khong lo du lieu`() {
        listOf("/api/classes", "/api/classes/1", "/api/me").forEach {
            mockMvc.perform(MockMvcRequestBuilders.get(it)).andExpect(status().isUnauthorized)
        }
        mockMvc.perform(MockMvcRequestBuilders.post("/api/auth/change-password")).andExpect(status().isUnauthorized)
    }
}
