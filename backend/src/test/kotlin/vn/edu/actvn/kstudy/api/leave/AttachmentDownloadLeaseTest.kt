package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.leave.dto.AttachmentDownload
import java.util.concurrent.atomic.AtomicInteger

// U8: quá hạn/lỗi của vòng đời async KHÔNG được nhả chỗ khi luồng ghi còn đang giữ mảng bytes; luồng ghi tự nhả khi dừng. Chưa có luồng ghi thì nhả ngay.
class AttachmentDownloadLeaseTest {
    private fun lease(released: AtomicInteger) = AttachmentDownload("a.png", "image/png", ByteArray(4), Runnable { released.incrementAndGet() })

    @Test
    fun `abandon khi luong ghi dang chay khong nha cho, luong ghi dong thi nha dung mot lan`() {
        val released = AtomicInteger()
        val l = lease(released)
        assertThat(l.beginWrite()).isTrue()
        l.abandon()
        assertThat(l.abandoned).isTrue()
        assertThat(released.get()).describedAs("luồng ghi còn chạy: chưa được nhả").isEqualTo(0)
        l.close()
        l.close()
        assertThat(released.get()).isEqualTo(1)
    }

    @Test
    fun `abandon khi chua co luong ghi nha ngay va luong ghi den sau khong ghi nua`() {
        val released = AtomicInteger()
        val l = lease(released)
        l.abandon()
        assertThat(released.get()).isEqualTo(1)
        assertThat(l.beginWrite()).isFalse()
        l.abandon()
        assertThat(released.get()).isEqualTo(1)
    }

    @Test
    fun `ghi xong roi afterCompletion abandon khong nha lan hai`() {
        val released = AtomicInteger()
        val l = lease(released)
        assertThat(l.beginWrite()).isTrue()
        l.close()
        l.abandon()
        assertThat(released.get()).isEqualTo(1)
    }
}
