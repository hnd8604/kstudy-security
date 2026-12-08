package vn.edu.actvn.kstudy.api.tls

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.MutableClock
import vn.edu.actvn.kstudy.api.user.Role
import vn.edu.actvn.kstudy.api.user.User
import vn.edu.actvn.kstudy.api.user.UserRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

// Cổng quản trị (127.0.0.1, HTTP thường, không publish ra ngoài) chỉ được lộ ĐÚNG endpoint health và health không lộ chi tiết hệ thống.
// Khác TlsServerTest (gọi KHÔNG token nên mọi endpoint đều ra 401 dù có được mở hay không: SecurityConfig chặn "anyRequest authenticated"), ở đây gọi bằng
// token hợp lệ (cả ADMIN và SINH VIÊN): endpoint không được mở thì 404, còn endpoint nào bị lỡ mở (threaddump, prometheus, env...) sẽ trả 200 với dữ liệu thật
// và test đỏ. Trang chỉ mục /actuator cũng chỉ được liệt kê self và health (danh sách TRẮNG, không phụ thuộc tên endpoint nào bị quên trong danh sách đen).
class TlsManagementExposureTest : TlsTestBase() {
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var clock: MutableClock

    private val names = listOf(
        "env", "beans", "metrics", "heapdump", "threaddump", "loggers", "configprops", "mappings", "info", "prometheus", "httpexchanges", "auditevents",
        "caches", "conditions", "scheduledtasks", "sessions", "startup", "flyway", "shutdown",
    )
    private lateinit var adminToken: String
    private lateinit var studentToken: String

    @BeforeEach
    fun createUsersAndLogin() {
        fun ensure(username: String, role: Role) {
            if (users.findByUsername(username) == null) {
                users.save(User(username, IntegrationTest.PASSWORD_HASH, role, "Người dùng $username", null).apply { createdAt = clock.instant() })
            }
        }
        ensure("mgmt-admin", Role.ADMIN)
        ensure("mgmt-sv", Role.STUDENT)
        fun login(username: String): String {
            val request = HttpRequest.newBuilder(URI.create("https://127.0.0.1:$port/api/auth/login")).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"username":"$username","password":"${IntegrationTest.PASSWORD}"}""")).build()
            val response = tlsClient.send(request, HttpResponse.BodyHandlers.ofString())
            assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
            return JsonPath.read(response.body(), "$.accessToken")
        }
        adminToken = login("mgmt-admin")
        studentToken = login("mgmt-sv")
    }

    private fun call(base: String, path: String, token: String?, method: String = "GET"): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create(base + path)).method(
            method, if (method == "POST") HttpRequest.BodyPublishers.ofString("{}") else HttpRequest.BodyPublishers.noBody(),
        ).header("Content-Type", "application/json")
        if (token != null) builder.header("Authorization", "Bearer $token")
        val client = if (base.startsWith("https")) tlsClient else HttpClient.newHttpClient()
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `da dang nhap (admin hoac sinh vien) van khong doc duoc endpoint actuator nao ngoai health, tren ca cong quan tri va cong HTTPS chinh`() {
        for (token in listOf(adminToken, studentToken)) {
            for (name in names) {
                val onManagement = call("http://127.0.0.1:$managementPort", "/actuator/$name", token)
                assertThat(onManagement.statusCode()).describedAs("cổng quản trị GET /actuator/$name có token").isEqualTo(404)
                val onMain = call("https://127.0.0.1:$port", "/actuator/$name", token)
                assertThat(onMain.statusCode()).describedAs("cổng HTTPS chính GET /actuator/$name có token").isEqualTo(404)
            }
        }
        // shutdown (POST) cũng không có
        assertThat(call("http://127.0.0.1:$managementPort", "/actuator/shutdown", adminToken, "POST").statusCode()).isIn(404, 405)
    }

    @Test
    fun `trang chi muc actuator (khi da dang nhap) chi liet ke self va health`() {
        val index = call("http://127.0.0.1:$managementPort", "/actuator", adminToken)
        assertThat(index.statusCode()).isEqualTo(200)
        val links = JsonPath.read<Map<String, Any?>>(index.body(), "$._links").keys
        assertThat(links).describedAs("endpoint actuator đang mở: $links").isSubsetOf("self", "health", "health-path")
        assertThat(links).contains("health")
        // Không token: cổng quản trị không cho đọc trang chỉ mục (chỉ /actuator/health là công khai)
        assertThat(call("http://127.0.0.1:$managementPort", "/actuator", null).statusCode()).isEqualTo(401)
    }

    @Test
    fun `health cong khai nhung khong lo chi tiet (co so du lieu, o dia, thanh phan), chi co trang thai`() {
        listOf(null, adminToken).forEach { token ->
            val health = call("http://127.0.0.1:$managementPort", "/actuator/health", token)
            assertThat(health.statusCode()).isEqualTo(200)
            assertThat(JsonPath.read<String>(health.body(), "$.status")).isEqualTo("UP")
            assertThat(health.body()).describedAs("health không được lộ thành phần").doesNotContain("components", "details", "diskSpace", "postgres", "jdbc:", "database")
            listOf("/actuator/health/db", "/actuator/health/diskSpace").forEach {
                assertThat(call("http://127.0.0.1:$managementPort", it, token).statusCode()).describedAs(it).isIn(401, 404)
            }
        }
    }
}
