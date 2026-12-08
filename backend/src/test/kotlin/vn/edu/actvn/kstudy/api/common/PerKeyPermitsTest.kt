package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.common.PerKeyPermits.Result
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Bộ đếm chỗ theo khóa dùng cho: request đồng thời theo IP, upload và tải đồng thời theo người dùng.
class PerKeyPermitsTest {
    @Test
    fun `den han muc thi tu choi, khoa khac khong bi anh huong, nha thi lay lai duoc`() {
        val p = PerKeyPermits<String>(2)
        assertThat(p.tryAcquire("a")).isEqualTo(Result.ACQUIRED)
        assertThat(p.tryAcquire("a")).isEqualTo(Result.ACQUIRED)
        assertThat(p.tryAcquire("a")).isEqualTo(Result.REJECTED)
        assertThat(p.tryAcquire("b")).isEqualTo(Result.ACQUIRED)
        assertThat(p.heldBy("a")).isEqualTo(2)
        p.release("a")
        assertThat(p.tryAcquire("a")).isEqualTo(Result.ACQUIRED)
    }

    @Test
    fun `khoa ve 0 thi bi xoa khoi bang, release thua khong lam am`() {
        val p = PerKeyPermits<Long>(1)
        p.tryAcquire(7L)
        p.release(7L)
        p.release(7L)
        assertThat(p.trackedKeys).isZero()
        assertThat(p.tryAcquire(7L)).isEqualTo(Result.ACQUIRED)
        assertThat(p.tryAcquire(7L)).isEqualTo(Result.REJECTED)
    }

    @Test
    fun `bang day thi khoa moi duoc cho qua khong dem (fail-open), khoa cu van bi gioi han`() {
        val p = PerKeyPermits<String>(1, maxKeys = 2)
        assertThat(p.tryAcquire("a")).isEqualTo(Result.ACQUIRED)
        assertThat(p.tryAcquire("b")).isEqualTo(Result.ACQUIRED)
        assertThat(p.tryAcquire("c")).isEqualTo(Result.UNTRACKED)
        assertThat(p.overflowCount).isEqualTo(1)
        assertThat(p.trackedKeys).isEqualTo(2)
        assertThat(p.tryAcquire("a")).isEqualTo(Result.REJECTED)
    }

    @Test
    fun `nhieu luong tranh nhau cung mot khoa thi khong bao gio vuot han muc`() {
        val p = PerKeyPermits<String>(3)
        val pool = Executors.newFixedThreadPool(16)
        try {
            val go = CountDownLatch(1)
            val results = List(16) { pool.submit<Result> { go.await(); p.tryAcquire("k") } }
            go.countDown()
            val all = results.map { it.get(10, TimeUnit.SECONDS) }
            assertThat(all.count { it == Result.ACQUIRED }).isEqualTo(3)
            assertThat(all.count { it == Result.REJECTED }).isEqualTo(13)
        } finally {
            pool.shutdownNow()
        }
    }
}
