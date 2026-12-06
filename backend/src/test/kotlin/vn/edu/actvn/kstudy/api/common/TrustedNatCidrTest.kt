package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.env.MockEnvironment
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.config.AppProperties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private fun natProps(cidrs: List<String>, multiplier: Int = 10, concurrent: Int = 8) = AppProperties(
    jwt = AppProperties.Jwt("x"), crypto = AppProperties.Crypto("x", "x"), qr = AppProperties.Qr("x"),
    rateLimit = AppProperties.RateLimit(trustedNatCidrs = cidrs, trustedNatMultiplier = multiplier),
    limits = AppProperties.Limits(maxConcurrentRequestsPerIp = concurrent),
)

// Thuần đơn vị: so khớp CIDR, hệ số, cấu hình sai khiến ứng dụng không khởi động
class NatPolicyTest {
    @Test
    fun `mac dinh khong co dai nao thi he so luon la 1`() {
        val nat = NatPolicy(natProps(emptyList()))
        assertThat(nat.multiplierFor("10.0.0.1")).isEqualTo(1)
        assertThat(nat.multiplierFor("2001:db8::1")).isEqualTo(1)
        assertThat(nat.multiplierFor(null)).isEqualTo(1)
    }

    @Test
    fun `IPv4 trong dai 24 bit duoc he so, ngoai dai thi khong, bien dai dung`() {
        val nat = NatPolicy(natProps(listOf("192.168.10.0/24"), 7))
        assertThat(nat.multiplierFor("192.168.10.0")).isEqualTo(7)
        assertThat(nat.multiplierFor("192.168.10.255")).isEqualTo(7)
        assertThat(nat.multiplierFor("192.168.9.255")).isEqualTo(1)
        assertThat(nat.multiplierFor("192.168.11.0")).isEqualTo(1)
        assertThat(nat.multiplierFor("10.0.0.1")).isEqualTo(1)
    }

    @Test
    fun `tien to khong tron byte (20 va 25 bit) va dia chi don le khop dung`() {
        val nat = NatPolicy(natProps(listOf("172.16.16.0/20", "203.0.113.128/25", "198.51.100.7")))
        assertThat(nat.multiplierFor("172.16.31.254")).isEqualTo(10)
        assertThat(nat.multiplierFor("172.16.32.1")).isEqualTo(1)
        assertThat(nat.multiplierFor("203.0.113.200")).isEqualTo(10)
        assertThat(nat.multiplierFor("203.0.113.127")).isEqualTo(1)
        assertThat(nat.multiplierFor("198.51.100.7")).isEqualTo(10)
        assertThat(nat.multiplierFor("198.51.100.8")).describedAs("địa chỉ đơn lẻ là /32").isEqualTo(1)
    }

    @Test
    fun `IPv4-mapped IPv6 khop dai IPv4, IPv6 thuan khop dai IPv6`() {
        val nat = NatPolicy(natProps(listOf("10.20.0.0/16", "2001:db8:abcd::/48")))
        assertThat(nat.multiplierFor("::ffff:10.20.1.5")).isEqualTo(10)
        assertThat(nat.multiplierFor("::ffff:10.21.1.5")).isEqualTo(1)
        assertThat(nat.multiplierFor("2001:db8:abcd:1::7")).isEqualTo(10)
        assertThat(nat.multiplierFor("2001:db8:abce::1")).isEqualTo(1)
    }

    @Test
    fun `chuoi khong phai IP (ten may, co zone) khong khop dai nao va khong tra DNS`() {
        val nat = NatPolicy(natProps(listOf("10.0.0.0/8")))
        assertThat(nat.multiplierFor("localhost")).isEqualTo(1)
        assertThat(nat.multiplierFor("10.0.0.1.evil.example")).isEqualTo(1)
        assertThat(nat.multiplierFor("fe80::1%eth0")).isEqualTo(1)
        assertThat(nat.multiplierFor("")).isEqualTo(1)
    }

    @Test
    fun `cau hinh sai (khong phai IP, tien to loi, tien to 0) lam ung dung khong khoi dong voi thong bao tieng Viet`() {
        listOf(
            "khong-phai-ip", "10.0.0.0/33", "10.0.0.0/abc", "10.0.0.0/0", "2001:db8::/129", "::/0", "300.1.1.1/24", "example.com/24",
            // V5: dải quá rộng ghép lại thành cả Internet / cả IPv4
            "0.0.0.0/1", "128.0.0.0/1", "10.0.0.0/7", "::/1", "2001:db8::/31", "::ffff:0:0/96", "::ffff:10.0.0.0/103",
            // L1: dải IPv6 ngắn bao trọn vùng IPv4-mapped (khớp mọi client IPv4)
            "::/32", "::/64", "::/80", "::fff0:0:0/92",
        ).forEach { bad ->
            assertThatThrownBy { NatPolicy(natProps(listOf(bad))) }
                .describedAs(bad).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("trusted-nat-cidrs")
        }
    }

    @Test
    fun `he so duoc chan tren, khong tran so nguyen`() {
        val nat = NatPolicy(natProps(listOf("10.0.0.0/8"), multiplier = 1_000_000))
        assertThat(nat.multiplierFor("10.1.1.1")).isEqualTo(NatPolicy.MAX_MULTIPLIER)
        assertThat(NatPolicy.scale(Int.MAX_VALUE, 1000)).isEqualTo(Int.MAX_VALUE)
        assertThat(NatPolicy(natProps(listOf("10.0.0.0/8"), multiplier = 0)).multiplierFor("10.1.1.1")).describedAs("hệ số < 1 coi là 1").isEqualTo(1)
    }
}

// Giới hạn theo IP của IP trong dải NAT tin cậy được nhân hệ số; IP ngoài dải, IP giả bằng header thì không
@TestPropertySource(
    properties = [
        "app.rate-limit.auth-per-minute=10",
        "app.rate-limit.login-per-username-per-minute=10",
        "app.rate-limit.trusted-nat-cidrs=10.20.0.0/16",
        "app.rate-limit.trusted-nat-multiplier=10",
        "app.rate-limit.refresh-per-minute=60",
        "app.rate-limit.general-per-minute=5",
    ],
)
class TrustedNatRateLimitTest : IntegrationTest() {
    private fun loginStatuses(ip: String, n: Int, forwardedFor: String? = null) = (1..n).map {
        postFrom("/api/auth/login", mapOf("username" to "khong-co-$it", "password" to "SaiMatKhau-123"), ip, forwardedFor).andReturn().response.status
    }

    // V2 (bước 12, sửa lần 6): hệ số NAT KHÔNG áp cho nhóm AUTH (đăng nhập/đăng ký) và TOKEN (refresh/logout): hai nhóm này chưa xác thực, nhân 10 lần thì một máy trong
    // dải tin cậy nhỏ giọt 50 lượt refresh/phút là chiếm hết 50 luồng Tomcat. Trần theo người dùng và bcrypt đã đủ cho lớp học sau NAT.
    @Test
    fun `V2 IP trong dai NAT van chi duoc 10 luot dang nhap mot phut, AUTH khong nhan he so`() {
        val statuses = loginStatuses("10.20.1.5", 15)
        assertThat(statuses.take(10)).describedAs("10 lượt đầu tới được AuthService").containsOnly(401)
        assertThat(statuses.drop(10)).describedAs("từ lượt 11 bị 429 dù IP thuộc dải NAT").containsOnly(429)
    }

    @Test
    fun `V2 IP trong dai NAT van chi duoc 60 luot refresh va logout mot phut, TOKEN khong nhan he so`() {
        val refresh = (1..65).map { postFrom("/api/auth/refresh", mapOf("refreshToken" to "khong-co-$it"), "10.20.1.6").andReturn().response.status }
        assertThat(refresh.take(60)).containsOnly(401)
        assertThat(refresh.drop(60)).describedAs("từ lượt 61: 429 dù IP thuộc dải NAT").containsOnly(429)
        // logout dùng chung bộ đếm TOKEN: IP khác trong dải, cùng quy tắc
        val logout = (1..65).map { postFrom("/api/auth/logout", mapOf("refreshToken" to "khong-co-$it"), "10.20.1.7").andReturn().response.status }
        assertThat(logout.drop(60)).containsOnly(429)
    }

    @Test
    fun `IP trong dai NAT van duoc nhan he so o nhom chung (5 thanh 50), IP ngoai dai thi khong`() {
        val inside = (1..12).map { getFrom("/api/me", "10.20.1.8").andReturn().response.status }
        assertThat(inside).describedAs("12 request từ IP trong dải (trần 5 x 10 = 50) không bị 429").doesNotContain(429)
        val outside = (1..8).map { getFrom("/api/me", "203.0.113.51").andReturn().response.status }
        assertThat(outside.take(5)).doesNotContain(429)
        assertThat(outside.drop(5)).describedAs("IP ngoài dải: trần 5").containsOnly(429)
    }

    @Test
    fun `IP ngoai dai NAT van chi duoc 10 luot, ke ca khi gui X-Forwarded-For gia la IP trong dai`() {
        val plain = loginStatuses("203.0.113.9", 12)
        assertThat(plain.take(10)).containsOnly(401)
        assertThat(plain.drop(10)).containsOnly(429)
        val spoofed = loginStatuses("203.0.113.10", 12, forwardedFor = "10.20.1.5")
        assertThat(spoofed.drop(10)).describedAs("header X-Forwarded-For không được dùng để chọn dải NAT").containsOnly(429)
    }

    @Test
    fun `bo dem theo ten dang nhap van chan brute-force mot tai khoan du IP thuoc dai NAT`() {
        // Cùng một tên đăng nhập, 12 lần từ IP trong dải: trần 10/phút theo tên đăng nhập không bị nhân
        val statuses = (1..12).map {
            postFrom("/api/auth/login", mapOf("username" to "sv-bi-do", "password" to "SaiMatKhau-123"), "10.20.7.7").andReturn().response.status
        }
        assertThat(statuses.take(10)).containsOnly(401)
        assertThat(statuses.drop(10)).describedAs("trần theo tên đăng nhập là của tài khoản, không nhân theo NAT").containsOnly(429)
    }
}

// Trần số request ĐỒNG THỜI theo IP cũng được nhân hệ số cho IP trong dải NAT (gọi bộ lọc trực tiếp, chain bị giữ cứng để request "đang xử lý")
class TrustedNatConcurrencyTest {
    // threadsMax = null: không khai server.tomcat.threads.max (mặc định của Spring Boot là 200)
    private fun holdAndCount(cidrs: List<String>, ip: String, attempts: Int, threadsMax: Int? = 50): List<Int> {
        val env = MockEnvironment().apply { if (threadsMax != null) setProperty("server.tomcat.threads.max", threadsMax.toString()) }
        val filter = ConcurrentRequestLimitFilter(natProps(cidrs, multiplier = 10, concurrent = 8), env, NatPolicy(natProps(cidrs, 10, 8)))
        val release = CountDownLatch(1)
        val entered = CountDownLatch(attempts)
        val pool = Executors.newFixedThreadPool(attempts)
        try {
            val chain = FilterChain { _, _ -> entered.countDown(); release.await(30, TimeUnit.SECONDS) }
            val futures = (1..attempts).map {
                pool.submit<Int> {
                    val response = MockHttpServletResponse()
                    filter.doFilter(MockHttpServletRequest("GET", "/api/me").apply { remoteAddr = ip }, response, chain)
                    response.status
                }
            }
            // Mọi request không bị từ chối đều vào chain và bị giữ; request bị từ chối trả 429 ngay
            Thread.sleep(500)
            release.countDown()
            return futures.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `IP thuong chi duoc 8 request dong thoi, request thu 9 bi 429`() {
        val statuses = holdAndCount(emptyList(), "198.51.100.20", 12)
        assertThat(statuses.count { it == 429 }).isEqualTo(4)
        assertThat(statuses.count { it == 200 }).isEqualTo(8)
    }

    // V2: trần đồng thời của IP trong dải NAT bị kẹp ở threads.max / 2 (50 luồng thì tối đa 25), không phải 8 x 10 = 80 > 50 luồng
    @Test
    fun `V2 IP trong dai NAT duoc nhan he so nhung tran dong thoi bi kep o mot nua threads max (25 voi 50 luong)`() {
        val statuses = holdAndCount(listOf("198.51.100.0/24"), "198.51.100.20", 30)
        assertThat(statuses.count { it == 200 }).describedAs("không vượt threads.max / 2 = 25 request đồng thời").isEqualTo(25)
        assertThat(statuses.count { it == 429 }).isEqualTo(5)
    }

    @Test
    fun `IP trong dai NAT van duoc he so khi threads max du lon (threads max mac dinh 200 thi tran 80)`() {
        val statuses = holdAndCount(listOf("198.51.100.0/24"), "198.51.100.20", 12, threadsMax = null)
        assertThat(statuses).describedAs("không khai threads.max: mặc định 200, trần min(80, 100) = 80").containsOnly(200)
    }

    @Test
    fun `V2 tran dong thoi cua IP NAT khong bao gio thap hon tran goc du threads max nho`() {
        val statuses = holdAndCount(listOf("198.51.100.0/24"), "198.51.100.20", 12, threadsMax = 10)
        assertThat(statuses.count { it == 200 }).describedAs("threads.max / 2 = 5 < 8: giữ tối thiểu trần gốc 8").isEqualTo(8)
    }

    @Test
    fun `IP ngoai dai NAT khong bi kep boi threads max, van la tran goc`() {
        val statuses = holdAndCount(listOf("198.51.100.0/24"), "203.0.113.99", 12, threadsMax = 10)
        assertThat(statuses.count { it == 200 }).isEqualTo(8)
    }
}
