package vn.edu.actvn.kstudy.api.tls

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse

// S6 (liên quan cổng quản trị): healthcheck của Docker gọi /actuator/health từ 127.0.0.1 mỗi 15 giây. Nếu RateLimitFilter áp lên cổng quản trị
// thì healthcheck (một IP cố định) sẽ ăn vào hạn mức/bộ đếm của chính nó, và kẻ tấn công làm đầy bộ đếm có thể làm healthcheck lỗi. Test này đo THẬT:
// với hạn mức chung chỉ 5 lượt/phút, 30 lượt vào cổng quản trị vẫn đều 200 (đồng hồ test đứng yên nên cửa sổ không tự reset),
// còn cùng IP vào cổng HTTPS chính thì bị 429 sau 5 lượt (đối chứng: bộ lọc có hoạt động ở cổng chính).
@TestPropertySource(properties = ["app.rate-limit.general-per-minute=5"])
class TlsManagementRateLimitTest : TlsTestBase() {

    @Test
    fun `RateLimitFilter khong ap len cong quan tri, con cong chinh thi co`() {
        repeat(30) { assertThat(management("/actuator/health").statusCode()).describedAs("lần $it").isEqualTo(200) }

        val statuses = (1..8).map {
            tlsClient.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:$port/api/classes")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode()
        }
        assertThat(statuses.take(5)).containsOnly(401)
        assertThat(statuses.drop(5)).containsOnly(429)
        // Cổng quản trị vẫn 200 sau khi cổng chính đã bị giới hạn
        assertThat(management("/actuator/health").statusCode()).isEqualTo(200)
    }
}
