package vn.edu.actvn.kstudy.api

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling
import vn.edu.actvn.kstudy.api.config.TlsFailFastListener

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
class KstudyApiApplication

fun main(args: Array<String>) {
	// TlsFailFastListener: APP_TLS_REQUIRED=true mà thiếu chứng chỉ/khóa thì không khởi động (chỉ áp dụng khi chạy bằng main này, không áp dụng cho test)
	runApplication<KstudyApiApplication>(*args) { addListeners(TlsFailFastListener()) }
}
