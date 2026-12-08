package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// M2: tải tệp phải TRẢ connection DB trước khi đọc tệp trên đĩa. Chứng minh bằng pool chỉ 3 connection: thay tệp trên đĩa
// bằng một named pipe (FIFO) để việc đọc tệp treo vô hạn, rồi cho 5 lượt tải cùng treo ở bước đọc tệp. Nếu các lượt tải còn giữ
// connection (ví dụ để service.download chạy trong một @Transactional) thì pool cạn và request khác không có connection để chạy.
// max-concurrent-downloads nâng lên 10 để Semaphore (R3, mặc định 4) không chặn bớt lượt tải trước khi tới bước đọc tệp: test này chỉ kiểm tra connection DB.
@TestPropertySource(properties = [
    "spring.datasource.hikari.maximum-pool-size=3", "spring.datasource.hikari.connection-timeout=3000", "app.storage.max-concurrent-downloads=10",
])
class LeaveDownloadPoolTest : LeaveAttackTestBase() {

    @Test
    fun `5 luot tai cung treo o buoc doc tep tren pool 3 connection, request khac van chay binh thuong`() {
        val id = createRequest(student, session(openSession()), file("a.png", png))
        val att = jdbc.queryForObject("SELECT id FROM leave_request_attachments", Long::class.java)!!
        val stored = jdbc.queryForObject("SELECT stored_name FROM leave_request_attachments", String::class.java)!!
        val path: Path = Path.of(storageDir).resolve(stored)

        // Thay tệp bằng FIFO: Files.readAllBytes sẽ treo cho tới khi có bên ghi mở FIFO
        Files.delete(path)
        val mkfifo = ProcessBuilder("mkfifo", path.toString()).redirectErrorStream(true).start()
        val made = mkfifo.waitFor(10, TimeUnit.SECONDS) && mkfifo.exitValue() == 0
        assumeTrue(made, "Môi trường không có mkfifo, bỏ qua")

        val pool = Executors.newFixedThreadPool(5)
        try {
            val downloads = List(5) { pool.submit(Callable { get("/api/leave-requests/$id/attachments/$att", student).reply() }) }

            // Audit "đã tải" được ghi (và COMMIT) trong transaction ngắn TRƯỚC khi đọc tệp: thấy đủ 5 dòng nghĩa là cả 5 lượt đã
            // nhả connection và đang treo ở bước đọc tệp. Nếu connection bị giữ suốt lúc đọc, chỉ 3 lượt có connection và
            // chưa lượt nào commit, nên điều kiện này không bao giờ đạt.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            var seen = 0L
            while (System.nanoTime() < deadline) {
                seen = runCatching { count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_ATTACHMENT_DOWNLOADED'") }.getOrDefault(0)
                if (seen == 5L) break
                Thread.sleep(100)
            }
            assertThat(seen).describedAs("cả 5 lượt tải phải vào được bước đọc tệp (đã nhả connection DB)").isEqualTo(5)
            assertThat(downloads.none { it.isDone }).describedAs("cả 5 lượt đang treo ở việc đọc tệp").isTrue()

            // Trong lúc 5 lượt đang treo, request khác (cần connection DB) vẫn chạy được ngay
            val started = System.nanoTime()
            get("/api/leave-requests/me", student).andExpect(status().isOk)
            get("/api/leave-requests/$id", teacher).andExpect(status().isOk)
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).describedAs("không phải chờ connection").isLessThan(2500)
        } finally {
            // Thả mọi lượt đang chờ mở tệp: mở FIFO ở chế độ đọc-ghi (không bao giờ treo) rồi đóng, các lượt đọc ra rỗng và kết thúc.
            // Lặp lại vì lượt nào tới bước mở tệp muộn hơn (ví dụ khi đang xếp hàng chờ khóa audit) cũng phải được thả.
            // Không assert trong finally để không che lỗi thật của phần thân test.
            pool.shutdown()
            val giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(40)
            while (!pool.awaitTermination(200, TimeUnit.MILLISECONDS) && System.nanoTime() < giveUp) {
                RandomAccessFile(path.toFile(), "rw").use { Thread.sleep(200) }
            }
            pool.shutdownNow()
        }
    }
}
