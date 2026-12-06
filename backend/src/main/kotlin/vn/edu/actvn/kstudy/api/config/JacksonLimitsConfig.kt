package vn.edu.actvn.kstudy.api.config

import org.springframework.boot.jackson.autoconfigure.JsonFactoryBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.core.StreamReadConstraints

// Lớp phòng thủ THỨ HAI cho thân JSON (T1; lớp thứ nhất là RequestBodyGuardFilter giới hạn kích thước thân). Mặc định của jackson-core 3.1.8 là
// maxStringLength = 100.000.000 ký tự và maxDocumentLength = không giới hạn (-1): nếu có đường nào đọc JSON mà không qua bộ lọc kích thước,
// một chuỗi 80 MB vẫn làm hết heap. Đặt trần ở chính bộ đọc: chuỗi dài nhất 16.000 ký tự (lý do nghỉ tối đa 1000), tài liệu dài nhất bằng trần thân request.
// Mọi JsonMapper do Spring Boot tạo (và ObjectMapper inject vào ứng dụng) đều dùng bộ constraints này.
@Configuration
class JacksonLimitsConfig(private val props: AppProperties) {
    @Bean
    fun jacksonStreamReadLimits() = JsonFactoryBuilderCustomizer { builder ->
        builder.streamReadConstraints(
            StreamReadConstraints.builder()
                .maxDocumentLength(props.limits.maxBodyBytes)
                .maxStringLength(props.limits.maxJsonStringLength)
                .build()
        )
    }
}
