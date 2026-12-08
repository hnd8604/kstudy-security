package vn.edu.actvn.kstudy.api.config

import org.apache.catalina.Valve
import org.apache.catalina.connector.Request
import org.apache.catalina.connector.Response
import org.apache.catalina.valves.ValveBase
import org.apache.coyote.ActionCode
import org.apache.coyote.ProtocolHandler
import org.apache.coyote.http11.AbstractHttp11Protocol
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory
import org.springframework.boot.tomcat.TomcatProtocolHandlerCustomizer
import org.springframework.boot.web.server.WebServerFactoryCustomizer
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicBoolean

// Valve ĐỨNG ĐẦU pipeline của Tomcat (engine valve, ngoài cùng, bọc cả mọi bộ lọc servlet): sau khi ứng dụng đã trả lời mà thân request CHƯA đọc hết thì
// TẮT việc "đọc bỏ" (swallow) và đóng kết nối sau response (U1, bước 10).
//
// Vì sao cần: Http11Processor.endRequest() đọc bỏ phần thân còn lại SAU khi chain.doFilter đã trả về, tức khi mọi bộ lọc đã nhả permit theo IP, nên request bị
// từ chối (401/411/413/415/429) mà thân chưa gửi hết vẫn giữ luồng xử lý. Đã đo trên Tomcat 11.0.27 thật:
//  - Transfer-Encoding: chunked + chunk-extension nhỏ giọt: byte của extension KHÔNG tính vào max-swallow-size (chỉ byte dữ liệu mới tính) và mỗi byte làm
//    connection-timeout được tính lại, nên 6 kết nối (threads.max = 6) giữ hết luồng, GET thăm dò không được trả lời (chờ 4000 ms: không có phản hồi);
//  - Content-Length khai lớn rồi im lặng: với max-swallow-size = 0 Tomcat đã tự bỏ đọc (checkMaxSwallowSize: Content-Length > max-swallow-size thì không swallow),
//    GET thăm dò được trả lời sau 8 ms; chỉ khi max-swallow-size lớn (mặc định 2 MB) mới giữ luồng tới connection-timeout (đo: không trả lời trong 3000 ms).
//    Valve này làm cả hai trường hợp không còn phụ thuộc vào cách Tomcat tính max-swallow-size.
//
// Cách làm: coyoteRequest.action(REQUEST_BODY_FULLY_READ) hỏi "thân đã đọc hết chưa"; chưa hết thì action(DISABLE_SWALLOW_INPUT) (Tomcat đánh dấu lỗi CLOSE_CLEAN:
// vẫn ghi trọn response rồi đóng kết nối, không đọc thêm byte nào). Nếu response chưa gửi (chưa commit) thì thêm header Connection: close để client biết.
// Không cần tới connector riêng hay cấu hình cứng: API ActionCode là cách Tomcat tự dùng khi upload bị hủy giữa chừng. Request bất đồng bộ (tải tệp) bỏ qua:
// chúng là GET không thân.
class DisableSwallowOnUnreadBodyValve : ValveBase(true) {
    override fun invoke(request: Request, response: Response) {
        try {
            next.invoke(request, response)
        } finally {
            if (!request.isAsyncStarted) closeIfBodyUnread(request, response)
        }
    }

    private fun closeIfBodyUnread(request: Request, response: Response) {
        val coyote = request.coyoteRequest
        val fullyRead = AtomicBoolean(false)
        coyote.action(ActionCode.REQUEST_BODY_FULLY_READ, fullyRead)
        if (fullyRead.get()) return
        coyote.action(ActionCode.DISABLE_SWALLOW_INPUT, null)
        if (!response.isCommitted) response.setHeader("Connection", "close")
    }
}

// Đăng ký Valve và đặt trần nhỏ cho phần "chunk-extension" và "trailer" của connector (lớp phòng thủ thứ hai: mặc định của Tomcat là 8192 byte mỗi loại).
// Bình thường ứng dụng từ chối mọi Transfer-Encoding bằng 411 (RequestBodyGuardFilter) nên không có thân chunked nào được đọc; trần này chỉ còn tác dụng nếu
// một đường nào đó vẫn đọc thân chunked.
@Component
class TomcatBodyHardeningCustomizer : WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> {
    override fun customize(factory: ConfigurableTomcatWebServerFactory) {
        factory.addEngineValves(DisableSwallowOnUnreadBodyValve() as Valve)
        factory.addProtocolHandlerCustomizers(
            TomcatProtocolHandlerCustomizer<ProtocolHandler> { handler ->
                if (handler is AbstractHttp11Protocol<*>) {
                    handler.maxExtensionSize = MAX_CHUNK_EXTENSION_BYTES
                    handler.maxTrailerSize = MAX_TRAILER_BYTES
                }
            }
        )
    }

    companion object {
        const val MAX_CHUNK_EXTENSION_BYTES = 256
        const val MAX_TRAILER_BYTES = 256
    }
}
