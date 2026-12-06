package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import vn.edu.actvn.kstudy.api.IntegrationTest
import java.net.URI

// R2 (bổ sung cho RateLimitPathEvasionTest): bộ lọc đường dẫn '%' và cách phân loại giới hạn phải đúng với MỌI phương thức HTTP
// (HEAD/OPTIONS cũng là request), mọi kiểu viết mã hóa (hoa/thường, mã hóa hai lần, %2F, %2e%2e), và cả endpoint actuator.
// Ngưỡng 3 lần/phút cho mọi loại bộ đếm; mỗi tình huống dùng IP riêng để bộ đếm không dây sang nhau.
@TestPropertySource(properties = [
    "app.rate-limit.auth-per-minute=3", "app.rate-limit.check-in-per-minute=3",
    "app.rate-limit.download-per-minute=3", "app.rate-limit.general-per-minute=3",
])
class RateLimitPathCoverageTest : IntegrationTest() {
    private val body = """{"username":"khong-co-ai","password":"SaiMatKhau1"}"""

    private fun builder(method: String, rawPath: String): MockHttpServletRequestBuilder {
        val uri = URI.create(rawPath)
        return when (method) {
            "GET" -> MockMvcRequestBuilders.get(uri)
            "HEAD" -> MockMvcRequestBuilders.head(uri)
            "OPTIONS" -> MockMvcRequestBuilders.options(uri)
            "PUT" -> MockMvcRequestBuilders.put(uri)
            "DELETE" -> MockMvcRequestBuilders.delete(uri)
            else -> MockMvcRequestBuilders.post(uri)
        }
    }

    private fun send(method: String, rawPath: String, ip: String): Pair<Int, String> {
        val req = builder(method, rawPath).contentType(MediaType.APPLICATION_JSON).content(body).from(ip)
        val r = mockMvc.perform(req).andReturn().response
        return r.status to r.getContentAsString(Charsets.UTF_8)
    }

    private fun status(method: String, rawPath: String, ip: String) = send(method, rawPath, ip).first

    @Test
    fun `moi kieu ma hoa phan tram o moi phuong thuc deu bi 400 INVALID_PATH, khong chiem bo dem cua IP`() {
        val paths = listOf(
            "/api/auth%2Flogin",              // dấu gạch chéo mã hóa: Tomcat/Spring có thể coi là một đoạn đường dẫn
            "/api/auth%2flogin",              // chữ thường
            "/api%2Fauth/login",
            "/api/auth/login%2F",
            "/api/%2e%2e/api/auth/login",     // ".." mã hóa
            "/api/%2E%2E/auth/login",         // chữ hoa
            "/api/auth/%2e%2e/auth/login",
            "/api/%252e%252e/auth/login",     // mã hóa hai lần
            "/api/auth%5Clogin",              // gạch chéo ngược
            "/api/%41uth/login",              // chữ cái mã hóa
            "/api/auth/login%00",
            "/api/classes/1%2Fmembers",
            "/actuator/%68ealth",
            "/api/leave-requests/1/attachments/1%2F..%2F..%2Fx",
        )
        var n = 0
        for (method in listOf("GET", "HEAD", "OPTIONS", "POST", "PUT", "DELETE")) {
            for (path in paths) {
                // IP riêng cho từng cặp để không phụ thuộc bộ đếm; 400 phải đến từ bộ lọc, không phải từ chỗ khác
                val ip = "198.51.100.${(n++ % 200) + 1}"
                val (code, text) = send(method, path, ip)
                assertThat(code).describedAs("$method $path").isEqualTo(400)
                if (method != "HEAD") assertThat(text).describedAs("$method $path").contains("\"code\":\"INVALID_PATH\"")
            }
        }
        // Rất nhiều request bị 400 từ cùng một IP: không tính vào bộ đếm (nếu tính, IP này sẽ bị 429 sau 3 lần)
        repeat(12) { assertThat(status("POST", "/api/auth/%6Cogin", "198.51.100.250")).isEqualTo(400) }
        assertThat(status("POST", "/api/auth/login", "198.51.100.250")).describedAs("đường dẫn sạch vẫn dùng được").isEqualTo(401)
    }

    @Test
    fun `dau phan tram chi nam trong query string thi KHONG bi chan, va van duoc dem dung loai`() {
        val queries = listOf("?x=%2F%2e%2e", "?x=%25", "?next=%2Fapi%2Fauth%2Flogin&y=%41", "?x=%00", "?x=%252e%252e")
        queries.forEachIndexed { i, q ->
            // Đăng nhập: 3 lần đầu qua bộ lọc (401), từ lần 4 là 429 → '%' trong query không né được cũng không bị chặn nhầm
            val login = (1..5).map { status("POST", "/api/auth/login$q", "203.0.113.${10 + i}") }
            assertThat(login).describedAs("login$q").isEqualTo(listOf(401, 401, 401, 429, 429))
            // Điểm danh
            val checkIn = (1..5).map { status("POST", "/api/attendance/check-in$q", "203.0.113.${30 + i}") }
            assertThat(checkIn.take(3)).describedAs("check-in$q").doesNotContain(400, 429)
            assertThat(checkIn.drop(3)).describedAs("check-in$q").containsOnly(429)
            // Tải tệp: bộ đếm tải riêng
            val download = (1..5).map { status("GET", "/api/leave-requests/1/attachments/1$q", "203.0.113.${50 + i}") }
            assertThat(download.take(3)).describedAs("download$q").doesNotContain(400, 429)
            assertThat(download.drop(3)).describedAs("download$q").containsOnly(429)
        }
    }

    @Test
    fun `HEAD va OPTIONS dung chung bo dem voi phuong thuc chinh cua cung duong dan, khong ne duoc gioi han bang doi phuong thuc`() {
        // Đăng nhập: 3 request bằng HEAD/OPTIONS/GET dùng hết hạn mức, POST thật sau đó bị 429
        val authMix = listOf("HEAD", "OPTIONS", "GET").map { status(it, "/api/auth/login", "192.0.2.1") }
        assertThat(authMix).describedAs("3 request đầu chưa bị chặn").doesNotContain(429, 400)
        assertThat(status("POST", "/api/auth/login", "192.0.2.1")).isEqualTo(429)
        assertThat(status("HEAD", "/api/auth/login", "192.0.2.1")).isEqualTo(429)
        assertThat(status("OPTIONS", "/api/auth/login", "192.0.2.1")).isEqualTo(429)

        // Điểm danh
        val checkInMix = listOf("OPTIONS", "HEAD", "GET").map { status(it, "/api/attendance/check-in", "192.0.2.2") }
        assertThat(checkInMix).doesNotContain(429, 400)
        assertThat(status("POST", "/api/attendance/check-in", "192.0.2.2")).isEqualTo(429)

        // Tải tệp: HEAD cũng tính vào bộ đếm tải
        val downloadMix = listOf("HEAD", "HEAD", "OPTIONS").map { status(it, "/api/leave-requests/1/attachments/1", "192.0.2.3") }
        assertThat(downloadMix).doesNotContain(429, 400)
        assertThat(status("GET", "/api/leave-requests/1/attachments/1", "192.0.2.3")).isEqualTo(429)

        // Giới hạn chung
        val generalMix = listOf("HEAD", "OPTIONS", "GET").map { status(it, "/api/classes", "192.0.2.4") }
        assertThat(generalMix).doesNotContain(429, 400)
        assertThat(status("GET", "/api/classes", "192.0.2.4")).isEqualTo(429)
    }

    @Test
    fun `phan hoi 429 co Retry-After trong 1 den 60 giay va the JSON dung dinh dang`() {
        repeat(3) { status("POST", "/api/auth/login", "192.0.2.10") }
        val r = mockMvc.perform(builder("POST", "/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body).from("192.0.2.10")).andReturn().response
        assertThat(r.status).isEqualTo(429)
        assertThat(r.getHeader("Retry-After")!!.toLong()).isBetween(1, 60)
        assertThat(r.contentType).startsWith("application/json")
        assertThat(r.getContentAsString(Charsets.UTF_8)).contains("\"code\":\"RATE_LIMITED\"")
    }

    @Test
    fun `actuator health duoc dem vao gioi han chung, bien the ma hoa bi 400, endpoint nhay cam khong lo ra`() {
        // /actuator/health công khai nhưng KHÔNG miễn giới hạn: ba lượt đầu qua, chung bộ đếm với /api/* của cùng IP
        assertThat(status("GET", "/actuator/health", "192.0.2.20")).isEqualTo(200)
        assertThat(status("GET", "/actuator/health", "192.0.2.20")).isEqualTo(200)
        assertThat(status("GET", "/api/classes", "192.0.2.20")).isNotEqualTo(429)
        assertThat(status("GET", "/actuator/health", "192.0.2.20")).isEqualTo(429)

        // Viết lại đường dẫn không né được: ";x=1", "//", "/./" đều quy về cùng một bộ đếm hoặc bị tường lửa từ chối (400)
        listOf("/actuator/health;x=1", "/actuator//health", "/actuator/./health", "/actuator/x/../health").forEachIndexed { i, path ->
            val result = (1..8).map { status("GET", path, "192.0.2.${30 + i}") }
            assertThat(result.drop(3)).describedAs("$path -> $result").allMatch { it == 429 || it == 400 }
        }

        // Mã hóa phần trăm: 400 ngay ở bộ lọc
        assertThat(status("GET", "/actuator/%68ealth", "192.0.2.40")).isEqualTo(400)
        assertThat(status("HEAD", "/actuator/%68ealth", "192.0.2.40")).isEqualTo(400)

        // Endpoint actuator khác không được mở (chỉ health nằm trong management.endpoints.web.exposure.include)
        listOf("env", "beans", "metrics", "heapdump", "threaddump", "loggers", "mappings", "configprops", "info").forEachIndexed { i, name ->
            val (code, text) = send("GET", "/actuator/$name", "192.0.2.${50 + i}")
            assertThat(code).describedAs("/actuator/$name").isIn(401, 404)
            assertThat(text).doesNotContain("propertySources", "APP_JWT_SECRET", "dispatcherServlets", "jvm.memory")
        }
    }
}
