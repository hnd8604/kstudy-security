package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.TestPropertySource
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

// Thân request CHẬM (slow body / slowloris phía thân). Trước đây Nginx đệm cả thân request rồi mới chuyển cho ứng dụng, nên client gửi chậm
// không giữ được luồng ứng dụng. Nay Tomcat đọc thân trực tiếp trên luồng xử lý, và connection-timeout (application.yml: 15s) là thời gian tối đa
// KHÔNG có byte nào đến: nó được tính lại sau MỖI byte. Test này chạy Tomcat THẬT (RANDOM_PORT, socket thô) với connection-timeout rút ngắn còn 2s
// và đo hành vi thật; số đo ghi trong báo cáo bước 7.
//
// Upload multipart là đường dẫn nguy hiểm nhất: UploadConcurrencyFilter giữ MỘT trong số ít chỗ upload toàn máy chủ từ lúc request vào bộ lọc
// (trước DispatcherServlet) cho tới khi xử lý xong, mà việc đọc thân multipart nằm TRONG khoảng đó.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "server.tomcat.connection-timeout=2s",
        "app.storage.max-concurrent-uploads=2",
        // T2: hạn TỔNG thời gian đọc thân multipart (mặc định 90s) rút ngắn để test chạy nhanh; các assert phía dưới giữ nguyên
        "app.limits.multipart-read-timeout=3s",
    ],
)
class SlowRequestBodyTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0
    @Autowired lateinit var uploadFilter: UploadConcurrencyFilter

    private val boundary = "KstudyBoundary7MA4YWxk"

    // Mở kết nối thô tới Tomcat thật, gửi header của một upload multipart HỢP LỆ (đã đăng nhập) khai báo thân lớn, rồi vài byte đầu của thân.
    // Thân thật sự chỉ gửi từng giọt, nên Tomcat/Spring phải chờ đọc nốt.
    private fun startSlowUpload(token: String = student, declaredLength: Int = 1_000_000): Socket {
        val socket = Socket().apply { tcpNoDelay = true; soTimeout = 100 }
        socket.connect(InetSocketAddress("127.0.0.1", port), 5000)
        val head = "POST /api/classes/$classId/leave-requests HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer $token\r\n" +
            "Content-Type: multipart/form-data; boundary=$boundary\r\nContent-Length: $declaredLength\r\n\r\n"
        val start = "--$boundary\r\nContent-Disposition: form-data; name=\"data\"; filename=\"d.json\"\r\nContent-Type: application/json\r\n\r\n{\"reason\":\""
        socket.getOutputStream().write((head + start).toByteArray())
        socket.getOutputStream().flush()
        return socket
    }

    // Gửi 1 byte mỗi periodMillis trong tối đa maxMillis. Trả về số mili giây tính từ lúc bắt đầu cho tới khi SERVER đóng kết nối (đọc ra -1,
    // ghi lỗi, hoặc server đã trả response rồi đóng), hoặc null nếu tới hết maxMillis kết nối vẫn mở.
    private fun trickleUntilClosed(socket: Socket, periodMillis: Long, maxMillis: Long): Long? {
        val start = System.nanoTime()
        fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        val out = socket.getOutputStream()
        val input = socket.getInputStream()
        while (elapsed() < maxMillis) {
            try {
                out.write('a'.code)
                out.flush()
            } catch (e: IOException) {
                return elapsed()
            }
            val next = elapsed() + periodMillis
            while (elapsed() < next) {
                try {
                    if (input.read() < 0) return elapsed()
                } catch (e: SocketTimeoutException) {
                    // soTimeout 100ms: chưa có gì từ server, tiếp tục
                } catch (e: IOException) {
                    return elapsed()
                }
            }
        }
        return null
    }

    // Im lặng hoàn toàn (không gửi thêm byte nào) rồi chờ server tự đóng. Trả về mili giây cho tới khi server đóng, hoặc null nếu quá maxMillis.
    private fun silentUntilClosed(socket: Socket, maxMillis: Long): Long? {
        val start = System.nanoTime()
        val input = socket.getInputStream()
        while (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < maxMillis) {
            try {
                if (input.read() < 0) return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            } catch (e: SocketTimeoutException) {
                // vẫn mở
            } catch (e: IOException) {
                return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            }
        }
        return null
    }

    private fun awaitPermits(expected: Int, seconds: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < deadline) {
            if (uploadFilter.availablePermits == expected) return true
            Thread.sleep(50)
        }
        return uploadFilter.availablePermits == expected
    }

    @Test
    fun `upload dang giu cho nhung client im lang thi bi cat sau connection-timeout va cho upload duoc nha`() {
        startSlowUpload().use { socket ->
            assertThat(awaitPermits(1, 10)).describedAs("upload hợp lệ vào tới bộ lọc phải giữ 1/2 chỗ").isTrue()
            val closedAfter = silentUntilClosed(socket, 15_000)
            assertThat(closedAfter).describedAs("client im lặng: server phải tự đóng kết nối (connection-timeout=2s)").isNotNull()
            assertThat(closedAfter!!).isLessThan(10_000)
        }
        assertThat(awaitPermits(2, 10)).describedAs("kết nối bị cắt thì chỗ upload phải được nhả").isTrue()
    }

    @Test
    fun `gui moi byte cach nhau lau hon connection-timeout thi bi cat ngay, cho upload duoc nha`() {
        startSlowUpload().use { socket ->
            assertThat(awaitPermits(1, 10)).isTrue()
            // 1 byte mỗi 3 giây > connection-timeout 2 giây: byte nào cũng tới quá muộn
            val closedAfter = trickleUntilClosed(socket, periodMillis = 3_000, maxMillis = 20_000)
            assertThat(closedAfter).describedAs("gửi chậm hơn connection-timeout phải bị cắt").isNotNull()
            assertThat(closedAfter!!).isLessThan(12_000)
        }
        assertThat(awaitPermits(2, 10)).isTrue()
    }

    // PHÁT HIỆN (Medium, DoS): connection-timeout được tính lại sau MỖI byte đến, nên client gửi đúng 1 byte mỗi (timeout - 1) giây giữ kết nối
    // VÔ THỜI HẠN (chỉ bị giới hạn bởi Content-Length đã khai báo, tối đa 17 MB: hàng năm trời ở tốc độ đó). Với upload multipart, mỗi kết nối như vậy
    // giữ một luồng Tomcat VÀ một chỗ trong semaphore upload toàn máy chủ (mặc định 2): MỘT sinh viên đã đăng nhập, từ MỘT IP, mở 2 kết nối
    // là chiếm hết chỗ upload, mọi sinh viên khác nhận 429 cho tới khi kẻ đó ngừng. RateLimitFilter chỉ đếm request ở lúc bắt đầu (2 request, vừa ngưỡng).
    // Nginx trước đây đệm cả thân rồi mới chuyển tiếp nên chặn được; sau khi bỏ Nginx thì không còn lớp nào chặn.
    // Cách sửa gợi ý: hạn TỔNG thời gian đọc thân của upload (bộ lọc đặt deadline và đóng kết nối), hoặc tốc độ tối thiểu, hoặc Tomcat
    // connectionUploadTimeout + disableUploadTimeout=false (đặt timeout riêng cho phần thân), kèm hạn thời gian giữ chỗ trong UploadConcurrencyFilter.
    // Test này khẳng định hành vi AN TOÀN mong muốn (cắt trong 3 lần connection-timeout dù client vẫn gửi đều); hiện thất bại: kết nối sống tới hết 12 giây.
    @Test
    fun `upload gui 1 byte moi giay (duoi connection-timeout) van phai bi cat trong 3 lan connection-timeout`() {
        startSlowUpload().use { socket ->
            assertThat(awaitPermits(1, 10)).isTrue()
            val closedAfter = trickleUntilClosed(socket, periodMillis = 1_000, maxMillis = 12_000)
            assertThat(closedAfter).describedAs("server vẫn giữ kết nối + chỗ upload suốt 12 giây (gấp 6 lần connection-timeout)").isNotNull()
            assertThat(closedAfter!!).isLessThanOrEqualTo(6_000)
        }
        assertThat(awaitPermits(2, 10)).isTrue()
    }
}

// PHÁT HIỆN (Medium-High, DoS): cùng nguyên nhân (connection-timeout tính lại sau mỗi byte), nhưng ở mức TOÀN MÁY CHỦ và KHÔNG cần đăng nhập. Đo thật trên Tomcat
// với threads.max=6: 6 kết nối chưa đăng nhập, mỗi kết nối gửi header POST khai Content-Length 100000 (dưới max-swallow-size 1MB) rồi 1 byte mỗi giây
// (dưới connection-timeout) giữ đủ 6/6 luồng xử lý; request bình thường thứ 7 không nhận được phản hồi nào trong 6 giây. Với cấu hình thật (threads.max=50,
// connection-timeout=15s) cần 50 kết nối, mỗi kết nối 1 byte/14 giây: vài chục socket từ MỘT máy là đủ làm máy chủ ngừng phục vụ. RateLimitFilter đếm theo
// REQUEST khi bắt đầu (/api/auth/*: 10 lượt/phút/IP, đường dẫn khác: 120 lượt/phút/IP) nên không ngăn được 50 kết nối đầu tiên trong vòng một phút.
// Đo thêm: ngay cả khi server đã trả 401 sau 6 ms (không có token), luồng VẪN bị giữ để đọc bỏ phần thân còn lại (swallow, tối đa 1MB) cho tới khi client ngừng gửi.
// Nginx trước đây đệm cả thân request nên không bị. Cách sửa gợi ý: đặt trần TỔNG thời gian đọc thân (Tomcat connectionUploadTimeout + disableUploadTimeout=false
// là timeout RIÊNG cho lúc đọc thân; hoặc bộ lọc/valve cắt kết nối sau N giây), giới hạn số kết nối mỗi IP, hạ max-swallow-size, và/hoặc đặt lại một lớp đệm phía trước.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "server.tomcat.connection-timeout=2s",
        "server.tomcat.threads.max=6",
        "server.tomcat.threads.min-spare=1",
        "app.rate-limit.general-per-minute=100000",
        "app.rate-limit.auth-per-minute=100000",
        // T2: hạn TỔNG thời gian đọc thân JSON (mặc định 10s) rút ngắn cho test
        "app.limits.json-read-timeout=3s",
    ],
)
class SlowBodyThreadStarvationTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0

    private fun open(): Socket {
        val socket = Socket().apply { tcpNoDelay = true; soTimeout = 100 }
        socket.connect(InetSocketAddress("127.0.0.1", port), 5000)
        return socket
    }

    // 6 kết nối chưa đăng nhập gửi header POST khai Content-Length = declaredLength rồi 1 byte mỗi giây; request thường thứ 7 phải được phục vụ trong vài giây.
    private fun assertProbeServedDespiteSlowBodies(declaredLength: Int) {
        val sockets = List(6) {
            open().also {
                it.getOutputStream().write("POST /api/auth/login HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nContent-Length: $declaredLength\r\n\r\n{\"username\":\"".toByteArray())
                it.getOutputStream().flush()
            }
        }
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val feeder = Thread {
            while (!stop.get()) {
                sockets.forEach { runCatching { it.getOutputStream().write('a'.code); it.getOutputStream().flush() } }
                Thread.sleep(1000)
            }
        }.also { it.isDaemon = true; it.start() }
        try {
            Thread.sleep(2500) // đủ lâu để mọi luồng đều đã vào đọc thân
            val probe = open().apply { soTimeout = 6000 }
            probe.use {
                it.getOutputStream().write("GET /api/classes HTTP/1.1\r\nHost: l\r\nConnection: close\r\n\r\n".toByteArray())
                it.getOutputStream().flush()
                val answer = runCatching { it.getInputStream().readNBytes(12).toString(Charsets.ISO_8859_1) }.getOrDefault("(không phản hồi sau 6 giây)")
                assertThat(answer).describedAs("request bình thường phải được phục vụ (401 vì không có token) dù 6 kết nối đang gửi thân chậm").startsWith("HTTP/1.1 401")
            }
        } finally {
            stop.set(true)
            sockets.forEach { runCatching { it.close() } }
        }
    }

    // Bản gốc của test-engineer (bước 7): Content-Length 100000. Từ T1, 100000 > 64 KB nên bị 413 ngay mà không đọc thân: luồng được nhả ngay.
    @Test
    fun `sau khi mot so ket noi gui than request cham 1 byte moi giay, request binh thuong van duoc phuc vu trong vai giay`() {
        assertProbeServedDespiteSlowBodies(100000)
    }

    // Bản CHẶT hơn (bước 8): Content-Length 60000 DƯỚI trần 64 KB, bộ lọc T1 không từ chối ngay, nên đây là đường tấn công thật còn lại: chỉ hạn TỔNG thời gian đọc
    // thân JSON (app.limits.json-read-timeout, ở đây 3s) mới nhả được luồng. Cùng assert, không nới.
    @Test
    fun `than 60000 byte (duoi tran 64 KB) gui cham 1 byte moi giay van bi cat boi han tong thoi gian doc than`() {
        assertProbeServedDespiteSlowBodies(60000)
    }
}

// T2 (phần max-swallow-size): request bị TỪ CHỐI trước khi đọc thân (401 vì không có token) mà khai Content-Length lớn: Tomcat từng đọc bỏ phần thân còn lại
// (tối đa max-swallow-size = 1 MB) TRÊN LUỒNG XỬ LÝ, nên client nhỏ giọt giữ luồng vô hạn dù đã nhận 401 sau vài ms. Nay max-swallow-size nhỏ: server gửi 401 rồi ĐÓNG kết nối.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = ["server.tomcat.connection-timeout=2s"])
class RejectedRequestSwallowTest : LeaveAttackTestBase() {
    @Value("\${local.server.port}") var port = 0

    @Test
    fun `401 roi client nho giot than thi server dong ket noi nhanh thay vi doc bo tren luong xu ly`() {
        val socket = Socket().also { it.tcpNoDelay = true; it.soTimeout = 100; it.connect(InetSocketAddress("127.0.0.1", port), 5000) }
        socket.use {
            it.getOutputStream().write("POST /api/classes HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\nContent-Length: 50000\r\n\r\n{\"a\":\"".toByteArray())
            it.getOutputStream().flush()
            val start = System.nanoTime()
            fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            val received = StringBuilder()
            var closedAfter: Long? = null
            while (elapsed() < 12_000 && closedAfter == null) {
                try { it.getOutputStream().write('a'.code); it.getOutputStream().flush() } catch (e: IOException) { closedAfter = elapsed(); break }
                val next = elapsed() + 1000
                while (elapsed() < next && closedAfter == null) {
                    try {
                        val b = it.getInputStream().read()
                        if (b < 0) closedAfter = elapsed() else received.append(b.toChar())
                    } catch (e: SocketTimeoutException) {
                        // chưa có gì
                    } catch (e: IOException) {
                        closedAfter = elapsed()
                    }
                }
            }
            assertThat(received.toString()).describedAs("vẫn phải nhận được 401 trước khi bị đóng").startsWith("HTTP/1.1 401")
            assertThat(closedAfter).describedAs("server phải đóng kết nối, không đọc bỏ thân tới hết 12 giây").isNotNull()
            assertThat(closedAfter!!).isLessThanOrEqualTo(6_000)
        }
    }
}
