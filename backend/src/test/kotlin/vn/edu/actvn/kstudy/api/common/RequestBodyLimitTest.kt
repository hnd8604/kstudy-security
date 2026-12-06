package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDate
import java.util.concurrent.TimeUnit

// T1 (High): thân JSON KHÔNG được lớn tùy ý. Trước đây không có giới hạn nào (Nginx từng có client_max_body_size): một request ~80 MB chưa đăng nhập tới
// /api/auth/login làm hết heap, ExitOnOutOfMemoryError thoát JVM và container khởi động lại lặp. Lớp 1: bộ lọc từ chối theo Content-Length mà KHÔNG đọc thân,
// và đếm byte khi không có Content-Length (chunked). Lớp 2: Jackson StreamReadConstraints.
// Giới hạn mặc định 64 KB (app.limits.max-body-bytes). Multipart không bị giới hạn này (Tomcat có trần riêng: max-file-size / max-request-size).
@TestPropertySource(properties = ["app.storage.max-file-bytes=5242880"])
class RequestBodyLimitMockMvcTest : LeaveAttackTestBase() {
    private fun loginJson(padBytes: Int): ByteArray {
        // Phần đệm là mảng chuỗi ngắn (mỗi chuỗi 1000 ký tự) để không đụng giới hạn độ dài một chuỗi của Jackson: chỉ đo giới hạn kích thước thân
        val pad = List((padBytes / 1004).coerceAtLeast(0)) { "\"" + "a".repeat(1000) + "\"" }.joinToString(",")
        return """{"username":"sv01","password":"$PASSWORD","pad":[$pad]}""".toByteArray()
    }

    private fun postBytes(url: String, body: ByteArray, token: String? = null) =
        mockMvc.perform(
            MockMvcRequestBuilders.post(url).contentType(MediaType.APPLICATION_JSON).content(body)
                .apply { if (token != null) header("Authorization", "Bearer $token") }
        )

    @Test
    fun `dang nhap voi than 1 MB bi 413 BODY_TOO_LARGE kem Connection close`() {
        // Phần dựng dữ liệu (setUpLeaveFixture) đã đăng nhập 7 tài khoản nên bảng audit đã có dòng LOGIN_SUCCESS: so sánh số dòng trước/sau, không so với 0
        val before = count("SELECT count(*) FROM audit_logs WHERE action LIKE 'LOGIN%'")
        postBytes("/api/auth/login", loginJson(1_000_000))
            .andExpect(status().isContentTooLarge)
            .andExpect(jsonPath("$.code").value("BODY_TOO_LARGE"))
            .andExpect(header().string("Connection", "close"))
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action LIKE 'LOGIN%'")).describedAs("thân quá lớn bị chặn trước khi tới code đăng nhập").isEqualTo(before)
    }

    @Test
    fun `than 1 MB bi chan truoc ca Spring Security, ke ca chua dang nhap va o endpoint can dang nhap`() {
        postBytes("/api/leave-requests/1/approve", loginJson(1_000_000)).andExpect(status().isContentTooLarge)
        postBytes("/api/leave-requests/1/approve", loginJson(1_000_000), teacher).andExpect(status().isContentTooLarge)
    }

    @Test
    fun `than binh thuong van qua, bien tren dung bang gioi han 65536 byte`() {
        postBytes("/api/auth/login", loginJson(0)).andExpect(status().isOk)
        postBytes("/api/auth/login", loginJson(30_000)).andExpect(status().isOk)

        // Đúng biên: Content-Length = 65536 qua, 65537 bị chặn
        fun exact(length: Int): ByteArray {
            val base = loginJson(0)
            val head = String(base).removeSuffix("]}") // ..."pad":[
            val filler = " ".repeat(length - head.length - 2)
            return (head + filler + "]}").toByteArray().also { assertThat(it.size).isEqualTo(length) }
        }
        postBytes("/api/auth/login", exact(65_536)).andExpect(status().isOk)
        postBytes("/api/auth/login", exact(65_537)).andExpect(status().isContentTooLarge)
    }

    @Test
    fun `tai len multipart hop le 5 MB khong bi anh huong boi gioi han than JSON`() {
        val big = png + ByteArray(5 * 1024 * 1024 - png.size - 16) { 7 }
        assertThat(big.size).isLessThan(5 * 1024 * 1024)
        val data = mapOf("reason" to reason, "leaveDate" to LocalDate.now(clock).plusDays(1).toString())
        submit(classId, data, student, file("anh.png", big, "image/png")).andExpect(status().isCreated)
    }

    @Test
    fun `lop phong thu thu hai - Jackson tu choi chuoi qua dai va tai lieu qua lon`() {
        assertThatThrownBy { mapper.readValue("{\"a\":\"" + "x".repeat(20_000) + "\"}", Map::class.java) }
            .describedAs("StreamReadConstraints.maxStringLength ~16000").isInstanceOf(Exception::class.java)
        assertThatThrownBy { mapper.readValue("[" + "1,".repeat(40_000) + "1]", List::class.java) }
            .describedAs("StreamReadConstraints.maxDocumentLength ~64000").isInstanceOf(Exception::class.java)
        // Chuỗi dưới hạn vẫn đọc được
        assertThat(mapper.readValue("{\"a\":\"" + "x".repeat(1000) + "\"}", Map::class.java)).hasSize(1)
    }
}

// Cùng các ca nhưng trên Tomcat THẬT (socket thô): Content-Length lớn, chunked không có Content-Length, và thân bình thường/multipart vẫn qua.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = ["app.storage.max-file-bytes=5242880"])
class RequestBodyLimitTomcatTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0

    private fun open(): Socket = Socket().also { it.tcpNoDelay = true; it.soTimeout = 15_000; it.connect(InetSocketAddress("127.0.0.1", port), 5000) }

    // Đọc dòng trạng thái của response ("HTTP/1.1 413 ..."), hoặc mô tả lỗi nếu kết nối bị cắt mà không có response
    private fun statusLine(socket: Socket): String = runCatching {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = socket.getInputStream().read()
            if (b < 0 || b == '\n'.code) break
            out.write(b)
        }
        out.toString(Charsets.ISO_8859_1).trim().ifEmpty { "(đóng kết nối, không có response)" }
    }.getOrElse { "(lỗi: ${it.javaClass.simpleName})" }

    @Test
    fun `Content-Length 1 MB bi 413 ngay va khong doc than`() {
        open().use { socket ->
            val started = System.nanoTime()
            socket.getOutputStream().write(
                ("POST /api/auth/login HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nContent-Length: 1048576\r\n\r\n{\"username\":\"").toByteArray()
            )
            socket.getOutputStream().flush()
            // KHÔNG gửi thêm byte nào: server phải trả lời mà không chờ thân
            assertThat(statusLine(socket)).startsWith("HTTP/1.1 413")
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).describedAs("trả lời ngay, không chờ đọc thân").isLessThan(3000)
        }
    }

    @Test
    fun `than chunked khong co Content-Length bi 411 (U1), khong con duong chunked nao toi bo dem byte`() {
        open().use { socket ->
            socket.soTimeout = 15_000
            val out = socket.getOutputStream()
            out.write("POST /api/auth/login HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray())
            out.flush()
            // 1 MB gửi thành các chunk 8 KB. Server cắt sớm nên các lần ghi sau cùng có thể lỗi (kết nối đã đóng): bỏ qua, chỉ cần đọc được 413
            val chunk = ByteArray(8192) { 'a'.code.toByte() }
            val header = "2000\r\n".toByteArray()
            val sender = Thread {
                runCatching {
                    out.write("d\r\n{\"username\":\"\r\n".toByteArray())
                    repeat(128) { out.write(header); out.write(chunk); out.write("\r\n".toByteArray()); out.flush() }
                    out.write("0\r\n\r\n".toByteArray())
                }
            }.also { it.isDaemon = true; it.start() }
            assertThat(statusLine(socket)).describedAs("Transfer-Encoding bị từ chối trước khi đọc thân").startsWith("HTTP/1.1 411")
            sender.join(5000)
        }
    }

    @Test
    fun `than binh thuong qua Tomcat that van dang nhap duoc va upload 5 MB hop le van 201`() {
        val client = HttpClient.newHttpClient()
        val login = client.send(
            HttpRequest.newBuilder(URI("http://127.0.0.1:$port/api/auth/login")).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"username":"sv01","password":"Matkhau123"}""")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertThat(login.statusCode()).describedAs(login.body()).isEqualTo(200)

        val big = png + ByteArray(5 * 1024 * 1024 - png.size - 16) { 7 }
        val boundary = "KstudyB0undary"
        val body = ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Disposition: form-data; name=\"data\"; filename=\"d.json\"\r\nContent-Type: application/json\r\n\r\n".toByteArray())
            write("""{"reason":"Em bị ốm","leaveDate":"${LocalDate.now(clock).plusDays(1)}"}""".toByteArray())
            write("\r\n--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\"a.png\"\r\nContent-Type: image/png\r\n\r\n".toByteArray())
            write(big)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()
        val upload = client.send(
            HttpRequest.newBuilder(URI("http://127.0.0.1:$port/api/classes/$classId/leave-requests"))
                .header("Authorization", "Bearer $student").header("Content-Type", "multipart/form-data; boundary=$boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertThat(upload.statusCode()).describedAs(upload.body()).isEqualTo(201)
    }
}
