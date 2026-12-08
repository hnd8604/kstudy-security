package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Thuần đơn vị cho GuardedServletInputStream (T1, T2). Lớp này là chỗ DUY NHẤT đếm byte của thân chunked ở mức bộ lọc: ở mức HTTP, lớp phòng thủ thứ hai
// của Jackson (maxDocumentLength = max-body-bytes) cũng cắt thân chunked, nên test HTTP không phân biệt được "bộ lọc đếm" với "Jackson đếm" (mutation: bỏ nhánh
// đếm chunked trong bộ lọc, mọi test HTTP vẫn xanh). Ở đây kiểm thẳng từng quy tắc, không phụ thuộc Jackson, không phụ thuộc đồng hồ thật (đồng hồ giả).
class GuardedServletInputStreamTest {
    // Luồng giả: trả lần lượt `data`, hoặc ném `failWith` khi hết dữ liệu (mô phỏng hết thời gian chờ của Tomcat / client ngắt)
    private class FakeServletInput(data: ByteArray, private val failWith: IOException? = null) : ServletInputStream() {
        private val source = ByteArrayInputStream(data)
        val reads = AtomicInteger()
        override fun read(): Int {
            reads.incrementAndGet()
            val b = source.read()
            if (b < 0 && failWith != null) throw failWith
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            reads.incrementAndGet()
            val n = source.read(b, off, len)
            if (n < 0 && failWith != null) throw failWith
            return n
        }
        override fun isFinished() = source.available() == 0
        override fun isReady() = true
        override fun setReadListener(readListener: ReadListener?) {}
    }

    private var fakeNow = 0L
    private val clock: () -> Long = { fakeNow }
    private val tenSeconds = TimeUnit.SECONDS.toNanos(10)

    private fun guard(data: ByteArray, maxBytes: Long, timeoutNanos: Long = Long.MAX_VALUE / 2, failWith: IOException? = null) =
        GuardedServletInputStream(FakeServletInput(data, failWith), maxBytes, timeoutNanos, clock)

    @Test
    fun `doc dung bang tran thi qua, vuot mot byte thi nem BodyTooLargeException (read mang)`() {
        val exact = guard(ByteArray(100), maxBytes = 100)
        assertThat(exact.readAllBytes()).hasSize(100)
        assertThat(exact.bytesRead).isEqualTo(100)

        val over = guard(ByteArray(101), maxBytes = 100)
        assertThatThrownBy { over.readAllBytes() }.isInstanceOf(BodyTooLargeException::class.java)
    }

    @Test
    fun `doc tung byte mot cung bi chan khi vuot tran (khong co duong doc nao lot qua bo dem)`() {
        val s = guard(ByteArray(11), maxBytes = 10)
        repeat(10) { assertThat(s.read()).isGreaterThanOrEqualTo(0) }
        assertThatThrownBy { s.read() }.isInstanceOf(BodyTooLargeException::class.java)
    }

    @Test
    fun `tran am nghia la khong gioi han kich thuoc (multipart co tran rieng), van chi bi han thoi gian`() {
        val s = guard(ByteArray(1_000_000), maxBytes = -1)
        assertThat(s.readAllBytes()).hasSize(1_000_000)
    }

    @Test
    fun `loi da xay ra duoc ghi nho va nem lai cho moi lan doc sau, khong doc tiep tu ket noi`() {
        val delegate = FakeServletInput(ByteArray(50))
        val s = GuardedServletInputStream(delegate, 10, Long.MAX_VALUE / 2, clock)
        assertThatThrownBy { s.readAllBytes() }.isInstanceOf(BodyTooLargeException::class.java)
        val readsAfterFailure = delegate.reads.get()
        // Bộ phân tích multipart gọi read() thêm vài lần sau lỗi: không được đụng tới kết nối nữa
        repeat(5) { assertThatThrownBy { s.read() }.isInstanceOf(BodyTooLargeException::class.java) }
        assertThatThrownBy { s.read(ByteArray(8), 0, 8) }.isInstanceOf(BodyTooLargeException::class.java)
        assertThat(delegate.reads.get()).describedAs("không đọc thêm từ kết nối sau khi đã lỗi").isEqualTo(readsAfterFailure)
    }

    @Test
    fun `loi tu ket noi (het thoi gian cho cua Tomcat) cung duoc ghi nho, lan doc sau khong cho them`() {
        val timeout = IOException("hết thời gian chờ")
        val delegate = FakeServletInput(ByteArray(3), failWith = timeout)
        val s = GuardedServletInputStream(delegate, 100, Long.MAX_VALUE / 2, clock)
        assertThatThrownBy { s.readAllBytes() }.isSameAs(timeout)
        val reads = delegate.reads.get()
        assertThatThrownBy { s.read() }.isSameAs(timeout)
        assertThat(delegate.reads.get()).isEqualTo(reads)
    }

    @Test
    fun `han tong thoi gian doc than tinh tu lan doc dau tien, qua han thi nem BodyReadTimeoutException`() {
        val s = guard(ByteArray(100), maxBytes = 1000, timeoutNanos = tenSeconds)
        fakeNow = 5_000_000_000_000L // thời điểm bắt đầu tùy ý, không phải 0: hạn tính từ lần đọc đầu, không từ lúc tạo luồng
        assertThat(s.read()).isGreaterThanOrEqualTo(0)
        fakeNow += TimeUnit.SECONDS.toNanos(9)
        assertThat(s.read()).describedAs("9 giây chưa quá hạn 10 giây").isGreaterThanOrEqualTo(0)
        fakeNow += TimeUnit.SECONDS.toNanos(2)
        assertThatThrownBy { s.read() }.isInstanceOf(BodyReadTimeoutException::class.java)
        // và ghi nhớ: đọc tiếp vẫn là lỗi quá hạn, dù đồng hồ có "lùi"
        fakeNow = 0
        assertThatThrownBy { s.read() }.isInstanceOf(BodyReadTimeoutException::class.java)
    }

    @Test
    fun `dong ho chi bat dau chay khi ung dung bat dau doc (request khong doc than thi khong bi han)`() {
        val s = guard(ByteArray(10), maxBytes = 100, timeoutNanos = tenSeconds)
        assertThat(s.touched).isFalse()
        fakeNow = TimeUnit.SECONDS.toNanos(3600) // một giờ trôi qua trước khi ứng dụng đọc
        assertThat(s.read()).isGreaterThanOrEqualTo(0)
        assertThat(s.touched).isTrue()
    }

    @Test
    fun `kiem tra han thoi gian sau MOI lan doc tra ve du lieu, ke ca doc mang`() {
        val s = guard(ByteArray(100), maxBytes = 1000, timeoutNanos = tenSeconds)
        assertThat(s.read(ByteArray(10), 0, 10)).isEqualTo(10)
        fakeNow += TimeUnit.SECONDS.toNanos(11)
        assertThatThrownBy { s.read(ByteArray(10), 0, 10) }.isInstanceOf(BodyReadTimeoutException::class.java)
    }

    // U1: hạn tổng phải được kiểm cả TRƯỚC khi đọc. Lần đọc nào không trả dữ liệu (chỉ chờ, ví dụ thân chunked nhỏ giọt chunk-extension) thì kiểm "sau khi đọc"
    // (chỉ chạy khi có dữ liệu) không bao giờ thấy quá hạn; ở đây đồng hồ đã quá hạn thì lần đọc kế tiếp phải ném ngay mà KHÔNG đụng tới kết nối.
    @Test
    fun `qua han tong thi lan doc ke tiep nem ngay truoc khi doc tu ket noi`() {
        val delegate = FakeServletInput(ByteArray(100))
        val s = GuardedServletInputStream(delegate, 1000, tenSeconds, clock)
        assertThat(s.read(ByteArray(10), 0, 10)).isEqualTo(10)
        val readsBefore = delegate.reads.get()
        fakeNow += TimeUnit.SECONDS.toNanos(11)
        assertThatThrownBy { s.read(ByteArray(10), 0, 10) }.isInstanceOf(BodyReadTimeoutException::class.java)
        assertThatThrownBy { s.read() }.isInstanceOf(BodyReadTimeoutException::class.java)
        assertThat(delegate.reads.get()).describedAs("không đọc thêm từ kết nối khi đã quá hạn").isEqualTo(readsBefore)
    }

    @Test
    fun `findBodyLimitException tim ngoai le gioi han trong chuoi nguyen nhan, bo qua ngoai le khac va khong lap vo han`() {
        val tooLarge = BodyTooLargeException("lớn")
        assertThat(findBodyLimitException(RuntimeException("a", IllegalStateException("b", tooLarge)))).isSameAs(tooLarge)
        val timeout = BodyReadTimeoutException("chậm")
        assertThat(findBodyLimitException(IOException(timeout))).isSameAs(timeout)
        assertThat(findBodyLimitException(RuntimeException("không liên quan", IOException("cũng không")))).isNull()
        // Vòng nguyên nhân (a.cause = b, b.cause = a) không làm treo
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertThat(findBodyLimitException(a)).isNull()
    }
}
