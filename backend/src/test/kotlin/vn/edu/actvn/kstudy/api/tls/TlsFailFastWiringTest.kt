package vn.edu.actvn.kstudy.api.tls

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationTargetException

// TlsFailFastListenerTest kiểm lớp TlsFailFastListener đứng riêng, nhưng KHÔNG chứng minh nó được NỐI vào quá trình khởi động thật: nếu ai đó bỏ dòng
// addListeners(TlsFailFastListener()) trong main() (hoặc đổi tên biến app.tls.required) thì mọi test đơn vị vẫn xanh còn container thiếu chứng chỉ
// lại lặng lẽ chạy sai cấu hình. Ở đây gọi ĐÚNG hàm main() của ứng dụng (qua reflection vì thư mục test cũng có hàm main cùng package) với
// APP_TLS_REQUIRED=true và thiếu chứng chỉ: tiến trình phải dừng NGAY bằng IllegalStateException "[KSTUDY-TLS] ..." từ listener, trước khi tạo
// bất kỳ bean, kết nối DB hay cổng nào (sự kiện EnvironmentPrepared chạy trước tất cả).
class TlsFailFastWiringTest {

    private fun runMain(vararg args: String): Throwable? {
        val main = Class.forName("vn.edu.actvn.kstudy.api.KstudyApiApplicationKt").getMethod("main", Array<String>::class.java)
        return try {
            // DB_URL trỏ tới cổng không có ai nghe: dù máy chạy test có đủ biến bí mật thật thì ứng dụng cũng không chạm được DB nào
            main.invoke(null, arrayOf(*args, "--spring.main.web-application-type=none", "--DB_URL=jdbc:postgresql://127.0.0.1:1/khong-co"))
            null
        } catch (e: InvocationTargetException) {
            e.targetException
        }
    }

    @Test
    fun `main voi APP_TLS_REQUIRED nhung thieu duong dan chung chi thi dung ngay voi thong bao tieng Viet, khong khoi dong ung dung`() {
        val error = runMain("--app.tls.required=true", "--spring.profiles.active=tls")
        assertThat(error).describedAs("listener fail-fast phải được nối vào main(); thấy: $error").isInstanceOf(IllegalStateException::class.java)
        assertThat(error!!.message).startsWith("[KSTUDY-TLS]").contains("KSTUDY_TLS_CERT").contains("gen-certs.sh")
    }

    @Test
    fun `main voi APP_TLS_REQUIRED nhung profile tls chua bat thi tu choi chay HTTP thuong`() {
        val error = runMain("--app.tls.required=true")
        assertThat(error).describedAs("thấy: $error").isInstanceOf(IllegalStateException::class.java)
        assertThat(error!!.message).startsWith("[KSTUDY-TLS]").contains("TLS chưa được bật").contains("SPRING_PROFILES_ACTIVE=tls")
    }

    @Test
    fun `khong dat APP_TLS_REQUIRED thi listener khong can thiep (thong bao loi neu co khong phai cua listener)`() {
        // Không có DB/khóa bí mật nên tiến trình vẫn dừng, nhưng vì lý do KHÁC: đối chứng để hai test trên đúng là do listener
        val error = runMain("--spring.profiles.active=tls")
        assertThat(error).isNotNull()
        assertThat(generateSequence(error) { it.cause }.mapNotNull { it.message }.toList()).noneMatch { it.startsWith("[KSTUDY-TLS]") }
    }

    @Test
    fun `thong bao loi khong lo duong dan khoa hay noi dung chung chi, chi noi bien moi truong va cach sua`() {
        val error = runMain("--app.tls.required=true", "--spring.profiles.active=tls", "--app.tls.cert=/khong/co/server.crt", "--app.tls.key=/khong/co/server.key")
        assertThatThrownBy { throw error!! }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("Không tìm thấy").hasMessageContaining("gen-certs.sh")
        assertThat(error!!.message).doesNotContain("BEGIN", "PRIVATE KEY")
    }
}
