package vn.edu.actvn.kstudy.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HolderCounterTest {

    private val window = Any()

    @Test
    fun onlyTheFirstHolderTurnsTheFlagOn() {
        val counter = HolderCounter<Any>()

        assertTrue(counter.acquire(window))
        assertFalse(counter.acquire(window))
        assertEquals(2, counter.count(window))
    }

    // Danh sách sinh viên (secure) -> Thiết bị (secure): fragment mới tạo view trước khi fragment cũ bị hủy
    @Test
    fun theOldFragmentLeavingAfterTheNewOneStarted_doesNotClearTheFlag() {
        val counter = HolderCounter<Any>()
        counter.acquire(window)      // fragment cũ
        counter.acquire(window)      // fragment mới

        assertFalse("fragment cũ rời đi: cờ phải còn", counter.release(window))
        assertTrue("fragment mới rời đi: hết người giữ, được tắt", counter.release(window))
        assertEquals(0, counter.count(window))
    }

    @Test
    fun windowsAreCountedSeparately_andAStrayReleaseDoesNothing() {
        val counter = HolderCounter<Any>()
        val other = Any()
        counter.acquire(window)

        assertTrue(counter.acquire(other))
        assertFalse(counter.release(Any()))
        assertTrue(counter.release(other))
        assertEquals(1, counter.count(window))
    }

    @Test
    fun afterEveryoneLeft_theNextHolderTurnsTheFlagOnAgain() {
        val counter = HolderCounter<Any>()
        counter.acquire(window)
        counter.release(window)

        assertTrue(counter.acquire(window))
    }
}
