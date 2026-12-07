package vn.edu.actvn.kstudy.api.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// DoS CPU (L1): chỉ MỘT lượt import chạy trên toàn máy chủ; lượt tới lúc đó nhận 503 IMPORT_BUSY + Retry-After và không tạo gì. bcrypt chạy trên executor riêng có trần luồng.
// Lượt đầu được giữ cứng ở bước băm (spy PasswordEncoder.encode) để dựng "hai import đồng thời" một cách tất định.
class UserImportBusyTest : IntegrationTest() {
    @MockitoSpyBean lateinit var encoder: PasswordEncoder
    @Autowired lateinit var importService: UserImportService

    private fun row(i: Int) = mapOf("username" to "bz$i", "fullName" to "Sinh viên $i", "studentCode" to "BZ$i")

    @Test
    fun `hai import dong thoi - luot sau 503 IMPORT_BUSY kem Retry-After, luot dau van thanh cong, xong thi import lai duoc`() {
        createUser("admin", Role.ADMIN)
        createUser("admin2", Role.ADMIN)
        val admin = login("admin")
        val admin2 = login("admin2")
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        doAnswer { inv ->
            started.countDown()
            proceed.await(60, TimeUnit.SECONDS)
            inv.callRealMethod()
        }.`when`(encoder).encode(ArgumentMatchers.any(CharSequence::class.java))

        val pool = Executors.newSingleThreadExecutor()
        try {
            val first = pool.submit<Int> { post("/api/admin/users/import", mapOf("students" to listOf(row(1), row(2))), admin).andReturn().response.status }
            assertThat(started.await(30, TimeUnit.SECONDS)).describedAs("lượt đầu phải tới bước băm mật khẩu").isTrue()

            // Admin khác (bộ đếm tần suất riêng) vẫn bị chặn vì trần TOÀN SERVER
            val busy = post("/api/admin/users/import", mapOf("students" to listOf(row(3))), admin2)
                .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("IMPORT_BUSY")).andReturn().response
            assertThat(busy.getHeader("Retry-After")!!.toLong()).isGreaterThan(0)
            assertThat(count("SELECT count(*) FROM users WHERE username = 'bz3'")).describedAs("lượt bị từ chối không tạo gì").isZero()

            proceed.countDown()
            assertThat(first.get(60, TimeUnit.SECONDS)).isEqualTo(201)
        } finally {
            proceed.countDown()
            pool.shutdownNow()
        }
        assertThat(count("SELECT count(*) FROM users WHERE username IN ('bz1', 'bz2')")).isEqualTo(2)
        // Chỗ đã được nhả: lượt kế tiếp chạy bình thường
        post("/api/admin/users/import", mapOf("students" to listOf(row(4))), admin2).andExpect(status().isCreated)
    }

    @Test
    fun `import loi giua chung (lop khong ton tai) van nha cho, khong ket 503 ve sau`() {
        createUser("admin", Role.ADMIN)
        val admin = login("admin")
        repeat(3) {
            post("/api/admin/users/import", mapOf("students" to listOf(row(10)), "classId" to 99999), admin).andExpect(status().isNotFound)
        }
        post("/api/admin/users/import", mapOf("students" to listOf(row(10))), admin).andExpect(status().isCreated)
    }

    @Test
    fun `bcrypt chay tren executor rieng co tran luong toi da 4`() {
        assertThat(importService.parallelism).isBetween(1, 4)
    }

    private fun count(sql: String): Long = jdbc.queryForObject(sql, Long::class.java)!!
}
