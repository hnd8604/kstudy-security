package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.edu.actvn.kstudy.data.model.GeoLocation

// Việc chấp nhận/từ chối một lần quét do SERVER quyết định (xem test tích hợp của backend); ở app chỉ còn
// phép đo khoảng cách và các hằng số khi mở phiên.
class CheckInRulesTest {

    // Roughly the Academy of Cryptography Techniques, Hanoi
    private val classroom = GeoLocation(20.9805, 105.7960)
    private val atHome = GeoLocation(20.9825, 105.7960)

    @Test
    fun distanceMeters_matchesKnownDistances() {
        assertEquals(0.0, CheckInRules.distanceMeters(classroom, classroom), 0.001)
        // One thousandth of a degree of latitude is 111.2 m anywhere on Earth
        assertEquals(111.2, CheckInRules.distanceMeters(classroom, GeoLocation(20.9815, 105.7960)), 0.5)
        // Hanoi to Ho Chi Minh City, about 1 140 km in a straight line
        val hanoi = GeoLocation(21.0285, 105.8542)
        val hoChiMinhCity = GeoLocation(10.8231, 106.6297)
        assertEquals(1_138_000.0, CheckInRules.distanceMeters(hanoi, hoChiMinhCity), 5_000.0)
    }

    @Test
    fun distanceMeters_isSymmetric() {
        assertEquals(
            CheckInRules.distanceMeters(classroom, atHome),
            CheckInRules.distanceMeters(atHome, classroom),
            0.001
        )
    }

    @Test
    fun lateOptions_includeTheDefault() {
        assertTrue(CheckInRules.DEFAULT_LATE_AFTER_MINUTES in CheckInRules.LATE_OPTIONS_MINUTES)
    }
}
