package vn.edu.actvn.kstudy.api.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

// Mọi chỗ cần "bây giờ" đều lấy từ Clock này, để test có thể tua thời gian (ví dụ: QR hết hạn)
@Configuration
class ClockConfig {
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}
