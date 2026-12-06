package vn.edu.actvn.kstudy.api.tls

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse

// V3: /actuator/health chỉ công khai trên cổng QUẢN TRỊ khi có profile tls (cổng riêng, loopback). Trên cổng HTTPS chính nó KHÔNG còn permitAll: không token thì 401 (như mọi đường dẫn
// khác cần đăng nhập, nhưng KHÔNG vào bộ đếm 401 theo IP: RateLimitFilter loại mọi đường /actuator/health), thay vì lọt qua Spring Security rồi trả 404 miễn phí cho bất kỳ ai. Cổng quản trị vẫn 200 cho healthcheck của Docker.
// (Khi chạy ./gradlew bootRun không có profile tls, cổng chính cũng là cổng quản trị nên health công khai và được đếm vào bucket GENERAL: xem RateLimitPathCoverageTest.)
class TlsHealthOnMainPortTest : TlsTestBase() {
    private fun main(path: String): HttpResponse<String> =
        tlsClient.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:$port$path")).GET().build(), HttpResponse.BodyHandlers.ofString())

    @Test
    fun `cong HTTPS chinh khong cong khai health nua (401), cong quan tri van 200`() {
        listOf("/actuator/health", "/actuator/health/liveness", "/actuator").forEach {
            assertThat(main(it).statusCode()).describedAs("cổng chính $it không token").isEqualTo(401)
        }
        val health = management("/actuator/health")
        assertThat(health.statusCode()).isEqualTo(200)
        assertThat(health.body()).contains("\"status\":\"UP\"")
    }
}
