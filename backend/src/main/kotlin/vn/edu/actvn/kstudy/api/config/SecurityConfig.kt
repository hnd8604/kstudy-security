package vn.edu.actvn.kstudy.api.config

import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter
import org.springframework.security.web.SecurityFilterChain
import vn.edu.actvn.kstudy.api.crypto.Keys
import vn.edu.actvn.kstudy.api.security.PasswordChangeRequiredFilter
import vn.edu.actvn.kstudy.api.security.TokenRevocationFilter
import vn.edu.actvn.kstudy.api.security.TokenRevocationService
import java.time.Clock
import java.time.Duration
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

@Configuration
@EnableMethodSecurity // bật @PreAuthorize trên controller
class SecurityConfig(private val props: AppProperties, private val clock: Clock) {

    // bcrypt cost 12: mỗi lần băm khoảng 0,2–0,3 giây. Chậm với người dò mật khẩu, không đáng kể với người dùng.
    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder(12)

    private val jwtKey: SecretKey by lazy {
        SecretKeySpec(Keys.decode32(props.jwt.secret, "app.jwt.secret"), "HmacSHA256")
    }

    @Bean
    fun jwtEncoder(): JwtEncoder = NimbusJwtEncoder.withSecretKey(jwtKey).algorithm(MacAlgorithm.HS256).build()

    // Chỉ chấp nhận HS256 đúng khóa, đúng issuer, còn hạn (chặn tấn công "alg: none" và đổi thuật toán).
    // Hạn token được kiểm tra theo cùng Clock với phần còn lại của ứng dụng.
    @Bean
    fun jwtDecoder(): JwtDecoder =
        NimbusJwtDecoder.withSecretKey(jwtKey).macAlgorithm(MacAlgorithm.HS256).build().apply {
            setJwtValidator(
                DelegatingOAuth2TokenValidator(
                    JwtTimestampValidator(Duration.ofSeconds(30)).apply { setClock(clock) },
                    JwtIssuerValidator(props.jwt.issuer),
                )
            )
        }

    // Claim "role" trong JWT → quyền ROLE_ADMIN / ROLE_TEACHER / ROLE_STUDENT cho hasRole(...)
    private fun jwtAuthenticationConverter() = JwtAuthenticationConverter().apply {
        setJwtGrantedAuthoritiesConverter(JwtGrantedAuthoritiesConverter().apply {
            setAuthoritiesClaimName("role")
            setAuthorityPrefix("ROLE_")
        })
    }

    @Bean
    fun securityFilterChain(http: HttpSecurity, revocation: TokenRevocationService): SecurityFilterChain {
        http {
            // API không dùng cookie mà dùng header Authorization: Bearer, nên không bị CSRF
            csrf { disable() }
            httpBasic { disable() }
            formLogin { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            headers {
                contentSecurityPolicy { policyDirectives = "default-src 'none'; frame-ancestors 'none'" }
                // HSTS: Spring Security chỉ gửi header này trên kết nối HTTPS (không gửi trên HTTP thường, theo RFC 6797). Spring Boot tự chạy
                // HTTPS (profile tls) nên header có mặt trên mọi response. 1 năm, gồm cả tên miền con.
                httpStrictTransportSecurity {
                    maxAgeInSeconds = 31_536_000
                    includeSubDomains = true
                }
            }
            authorizeHttpRequests {
                authorize(HttpMethod.POST, "/api/auth/login", permitAll)
                authorize(HttpMethod.POST, "/api/auth/refresh", permitAll)
                authorize(HttpMethod.POST, "/api/auth/logout", permitAll)
                authorize(HttpMethod.POST, "/api/auth/register", permitAll)
                // V3: health công khai CHỈ trên cổng quản trị. EndpointRequest tự biết cổng: khi management.server.port khác cổng chính (profile tls) thì trên cổng HTTPS chính nó KHÔNG khớp
                // (không còn permitAll: cần đăng nhập như mọi đường dẫn lạ); khi cùng cổng (./gradlew bootRun, test MockMvc) thì khớp và công khai như trước, bị đếm vào bucket GENERAL.
                authorize(EndpointRequest.to("health"), permitAll)
                // Lớp chặn thứ nhất theo đường dẫn; từng controller còn có @PreAuthorize
                authorize("/api/admin/**", hasRole("ADMIN"))
                // Mặc định: mọi thứ khác phải đăng nhập (an toàn khi quên cấu hình endpoint mới)
                authorize(anyRequest, authenticated)
            }
            oauth2ResourceServer {
                jwt { jwtAuthenticationConverter = jwtAuthenticationConverter() }
            }
            // Thứ tự: thu hồi token (401) trước, rồi mới tới buộc đổi mật khẩu (403). Hai filter cùng neo sau BearerTokenAuthenticationFilter, filter thêm trước chạy trước.
            addFilterAfter<BearerTokenAuthenticationFilter>(TokenRevocationFilter(revocation))
            addFilterAfter<BearerTokenAuthenticationFilter>(PasswordChangeRequiredFilter())
        }
        return http.build()
    }
}
