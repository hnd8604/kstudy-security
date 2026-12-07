package vn.edu.actvn.kstudy.api.ai

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.BeforeEach
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import vn.edu.actvn.kstudy.api.IntegrationTest
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

// Gemini GIẢ: máy chủ HTTP cục bộ (com.sun.net.httpserver) ghi lại mọi request ứng dụng gửi tới và trả lời theo `handler`. Không gọi Internet.
class FakeGemini {
    class Recorded(val method: String, val path: String, val query: String?, val headers: Map<String, String>, val body: String)

    val requests = CopyOnWriteArrayList<Recorded>()

    // Trả (mã HTTP, thân JSON)
    @Volatile var handler: (Recorded) -> Pair<Int, String> = { 200 to answer("Xin chào, đây là câu trả lời giả") }

    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = Executors.newCachedThreadPool { r -> Thread(r, "fake-gemini").apply { isDaemon = true } }
        createContext("/") { ex ->
            val body = ex.requestBody.readAllBytes().toString(Charsets.UTF_8)
            val headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") }
            val rec = Recorded(ex.requestMethod, ex.requestURI.rawPath, ex.requestURI.rawQuery, headers, body)
            requests += rec
            val (code, payload) = handler(rec)
            val bytes = payload.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.close()
        }
        start()
    }

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    fun reset() {
        requests.clear()
        handler = { 200 to answer("Xin chào, đây là câu trả lời giả") }
    }

    companion object {
        fun answer(text: String) =
            """{"candidates":[{"content":{"role":"model","parts":[{"text":${quote(text)}}]},"finishReason":"STOP"}]}"""

        fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    }
}

// Nền chung cho các test AI có khóa: trỏ app.ai.base-url vào Gemini giả. Mỗi lớp con có thể đặt thêm @TestPropertySource.
abstract class AiTestBase : IntegrationTest() {
    @BeforeEach
    fun resetFake() = gemini.reset()

    companion object {
        const val API_KEY = "TEST-GEMINI-KEY-do-not-leak-0123456789"
        val gemini = FakeGemini()

        @JvmStatic
        @DynamicPropertySource
        fun aiProperties(registry: DynamicPropertyRegistry) {
            registry.add("app.ai.api-key") { API_KEY }
            registry.add("app.ai.base-url") { gemini.baseUrl }
        }
    }
}
