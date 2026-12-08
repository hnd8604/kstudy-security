package vn.edu.actvn.kstudy.api.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// R4 (bổ sung cho LoginLockConcurrencyTest): vòng đời của bộ đếm đăng nhập sai sau khi bộ đếm được cộng bằng UPDATE nguyên tử.
//  - Hết hạn khóa thì bộ đếm bắt đầu lại ĐÚNG từ 1 (không giữ số cũ, không khóa lại ngay), và khóa lại đúng ở lần sai thứ 5.
//  - Trong lúc đang khóa, các lượt sai thêm không gia hạn khóa và không làm bộ đếm tăng.
//  - Đăng nhập đúng xóa bộ đếm.
//  - Đăng nhập đúng chạy đồng thời với các lượt sai (tổng chưa tới 5 lượt sai) thì KHÔNG bao giờ khóa nhầm.
class LoginLockLifecycleTest : IntegrationTest() {
    // Test race/khóa theo số lần sai dựa vào việc bcrypt chậm (cửa sổ race rộng): giữ cost 12 như production
    override val passwordHash: String get() = PASSWORD_HASH_COST_12


    private fun wrong(username: String, ip: String = "198.51.100.1") =
        postFrom("/api/auth/login", mapOf("username" to username, "password" to "SaiMatKhau1"), ip).andReturn().response.status

    private fun right(username: String, ip: String = "198.51.100.1") =
        postFrom("/api/auth/login", mapOf("username" to username, "password" to PASSWORD), ip).andReturn().response.status

    private fun count(sql: String) = jdbc.queryForObject(sql, Long::class.java)!!

    private fun lockCount() = count("SELECT count(*) FROM audit_logs WHERE action = 'ACCOUNT_LOCKED'")

    @Test
    fun `het han khoa thi bo dem bat dau lai tu 1 va khoa lai dung o lan sai thu 5, luot sai trong luc khoa khong gia han`() {
        createUser("vong01", Role.STUDENT, "VG1")
        repeat(5) { assertThat(wrong("vong01")).isEqualTo(401) }
        val firstLock = users.findByUsername("vong01")!!.lockedUntil!!
        assertThat(firstLock).isAfter(clock.instant())
        assertThat(lockCount()).isEqualTo(1)

        // Đang khóa: sai thêm 3 lần (hoặc đúng mật khẩu) không gia hạn khóa, không cộng bộ đếm, không ghi thêm ACCOUNT_LOCKED
        clock.advance(Duration.ofMinutes(5))
        repeat(3) { assertThat(wrong("vong01")).isEqualTo(401) }
        assertThat(right("vong01")).describedAs("đang khóa: đúng mật khẩu cũng bị từ chối").isEqualTo(401)
        val during = users.findByUsername("vong01")!!
        assertThat(during.lockedUntil).describedAs("không gia hạn khóa").isEqualTo(firstLock)
        assertThat(during.failedAttempts).isZero()
        assertThat(lockCount()).isEqualTo(1)

        // Hết khóa (khóa 15 phút tính từ lúc khóa; đã qua 5 phút, qua thêm 10 phút 1 giây)
        clock.advance(Duration.ofMinutes(10).plusSeconds(1))
        // Bộ đếm bắt đầu lại: các lượt sai 1..4 đều chỉ là BAD_PASSWORD với attempts = 1,2,3,4 (không phải 6,7,... và không khóa lại ngay)
        repeat(4) { assertThat(wrong("vong01")).isEqualTo(401) }
        val attempts = jdbc.queryForList(
            "SELECT (details::jsonb ->> 'attempts')::int FROM audit_logs WHERE action = 'LOGIN_FAILED' AND details::jsonb ->> 'reason' = 'BAD_PASSWORD' ORDER BY id",
            Int::class.java,
        )
        assertThat(attempts).describedAs("bộ đếm của hai đợt").containsExactly(1, 2, 3, 4, 1, 2, 3, 4)
        assertThat(users.findByUsername("vong01")!!.failedAttempts).isEqualTo(4)
        assertThat(lockCount()).describedAs("4 lượt sai sau hết khóa chưa đủ để khóa").isEqualTo(1)
        assertThat(users.findByUsername("vong01")!!.lockedUntil).describedAs("khóa cũ đã hết hạn, chưa có khóa mới").isBefore(clock.instant())

        // Lượt sai thứ 5 của đợt mới khóa lại, với thời hạn mới đủ 15 phút
        assertThat(wrong("vong01")).isEqualTo(401)
        assertThat(lockCount()).isEqualTo(2)
        val secondLock = users.findByUsername("vong01")!!.lockedUntil!!
        assertThat(secondLock).isEqualTo(clock.instant().plus(Duration.ofMinutes(15)))
        assertThat(right("vong01")).isEqualTo(401)

        // Hết khóa lần hai thì vào được, bộ đếm sạch
        clock.advance(Duration.ofMinutes(15).plusSeconds(1))
        assertThat(right("vong01")).isEqualTo(200)
        val after = users.findByUsername("vong01")!!
        assertThat(after.failedAttempts).isZero()
        assertThat(after.lockedUntil).isNull()
    }

    @Test
    fun `dang nhap dung xoa bo dem, 4 sai - 1 dung - 4 sai van chua khoa, sai them 1 lan moi khoa`() {
        createUser("xoa01", Role.STUDENT, "XD1")
        repeat(4) { assertThat(wrong("xoa01")).isEqualTo(401) }
        assertThat(users.findByUsername("xoa01")!!.failedAttempts).isEqualTo(4)

        assertThat(right("xoa01")).isEqualTo(200)
        assertThat(users.findByUsername("xoa01")!!.failedAttempts).describedAs("đăng nhập đúng xóa bộ đếm").isZero()

        repeat(4) { assertThat(wrong("xoa01")).isEqualTo(401) }
        assertThat(lockCount()).describedAs("4 + 4 lượt sai bị ngắt quãng bởi một lượt đúng: chưa khóa").isZero()
        assertThat(users.findByUsername("xoa01")!!.lockedUntil).isNull()

        assertThat(wrong("xoa01")).isEqualTo(401)
        assertThat(lockCount()).isEqualTo(1)
        assertThat(right("xoa01")).isEqualTo(401)
    }

    @Test
    fun `dang nhap dung dong thoi voi cac luot sai (tong chua toi 5) khong bao gio khoa nham, khong 500`() {
        createUser("dua01", Role.STUDENT, "DU1")
        // Lặp nhiều vòng để tăng khả năng xen kẽ: mỗi vòng 4 lượt sai + 6 lượt đúng cùng lúc. Một lượt đúng có thể chạy giữa các lượt sai
        // (xóa bộ đếm) nhưng tổng lượt sai mỗi vòng là 4 < 5 nên KHÔNG thứ tự xen kẽ nào được phép dẫn tới khóa.
        repeat(3) { round ->
            val tasks = List(10) { i -> if (i < 4) ({ wrong("dua01", "198.51.100.${i + 1}") }) else ({ right("dua01", "198.51.100.${i + 1}") }) }
            val pool = Executors.newFixedThreadPool(tasks.size)
            val statuses = try {
                val barrier = CyclicBarrier(tasks.size)
                tasks.map { task -> pool.submit(Callable { barrier.await(30, TimeUnit.SECONDS); task() }) }.map { it.get(90, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }
            assertThat(statuses.take(4)).describedAs("vòng $round: lượt sai").containsOnly(401)
            assertThat(statuses.drop(4)).describedAs("vòng $round: lượt đúng không được bị khóa nhầm, không 500").containsOnly(200)
            val user = users.findByUsername("dua01")!!
            assertThat(user.lockedUntil).describedAs("vòng $round: không khóa").isNull()
            assertThat(user.failedAttempts).describedAs("vòng $round").isBetween(0, 4)
            // Dọn bộ đếm cho vòng sau (đăng nhập đúng một lần nữa)
            assertThat(right("dua01", "198.51.100.200")).isEqualTo(200)
        }
        assertThat(lockCount()).isZero()
    }
}
