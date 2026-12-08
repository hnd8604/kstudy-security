package vn.edu.actvn.kstudy.api.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySource
import org.springframework.core.io.ClassPathResource

/**
 * V1: nạp ĐÚNG tệp application.yml của ứng dụng (không profile test) rồi kiểm các trần rate limit thật sự có hiệu lực.
 * Các test khác dựng AppProperties.RateLimit() trực tiếp nên không thấy được việc yml đè mặc định bằng giá trị thấp.
 */
class RateLimitYamlTest {

    private fun bindRateLimit(env: Map<String, Any> = emptyMap()): AppProperties.RateLimit {
        val yaml: List<PropertySource<*>> = YamlPropertySourceLoader().load("application.yml", ClassPathResource("application.yml"))
        val sources = MutablePropertySources()
        // Biến môi trường giả lập đứng trước yml, như thứ tự của Spring Boot
        sources.addFirst(MapPropertySource("env-gia-lap", env))
        yaml.forEach(sources::addLast)
        val binder = Binder(ConfigurationPropertySources.from(sources), PropertySourcesPlaceholdersResolver(sources))
        return binder.bind("app.rate-limit", Bindable.of(AppProperties.RateLimit::class.java))
            .orElseThrow { AssertionError("application.yml không có khối app.rate-limit") }
    }

    @Test
    fun `application yml khong de tran IP cua endpoint da xac thuc xuong thap`() {
        val rl = bindRateLimit()
        val macDinh = AppProperties.RateLimit()

        // Lưới đỡ theo IP phải giữ mặc định cao (một lớp sau NAT dùng chung IP)
        assertThat(rl.checkInPerMinute).isEqualTo(macDinh.checkInPerMinute).isGreaterThanOrEqualTo(300)
        assertThat(rl.generalPerMinute).isEqualTo(macDinh.generalPerMinute).isGreaterThanOrEqualTo(1200)
        assertThat(rl.downloadPerMinute).isEqualTo(macDinh.downloadPerMinute).isGreaterThanOrEqualTo(300)

        // Trần chặt vẫn chặt
        assertThat(rl.authPerMinute).isEqualTo(10)
        assertThat(rl.loginPerUsernamePerMinute).isEqualTo(10)
        assertThat(rl.userCheckInPerMinute).isEqualTo(macDinh.userCheckInPerMinute)
        assertThat(rl.userGeneralPerMinute).isEqualTo(macDinh.userGeneralPerMinute)
        assertThat(rl.userDownloadPerMinute).isEqualTo(macDinh.userDownloadPerMinute)
        // V3: bộ đếm 401 theo IP giữ mặc định 60 (không bị yml đè thành giá trị quá cao hay quá thấp)
        assertThat(rl.unauthorizedPerMinute).isEqualTo(macDinh.unauthorizedPerMinute).isEqualTo(60)
    }

    @Test
    fun `khong khai bien moi truong thi khong co dai NAT tin cay nao`() {
        assertThat(bindRateLimit().trustedNatCidrs.filter { it.isNotBlank() }).isEmpty()
    }

    @Test
    fun `bien APP_RATE_LIMIT_TRUSTED_NAT_CIDRS tu compose duoc nap vao trustedNatCidrs`() {
        val rl = bindRateLimit(mapOf("APP_RATE_LIMIT_TRUSTED_NAT_CIDRS" to "192.168.10.0/24,10.0.0.0/16"))
        assertThat(rl.trustedNatCidrs).containsExactly("192.168.10.0/24", "10.0.0.0/16")
    }
}
