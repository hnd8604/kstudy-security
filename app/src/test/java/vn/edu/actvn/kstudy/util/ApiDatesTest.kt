package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiDatesTest {

    @Test
    fun isoToAppDate_andBack() {
        assertEquals("04/12/2026", ApiDates.isoToAppDate("2026-12-04"))
        assertEquals("2026-12-04", ApiDates.appDateToIso("04/12/2026"))
        assertEquals("", ApiDates.isoToAppDate(null))
        assertEquals("", ApiDates.isoToAppDate("hôm qua"))
    }

    @Test
    fun appDateToIso_blankOrImpossibleDate_isNull() {
        assertNull(ApiDates.appDateToIso(""))
        assertNull(ApiDates.appDateToIso(null))
        assertNull(ApiDates.appDateToIso("31/02/2026"))
        assertNull(ApiDates.appDateToIso("2026-12-04"))
    }

    @Test
    fun instantToMillis_parsesUtcAndTreatsGarbageAsZero() {
        assertEquals(1_796_607_000_000L, ApiDates.instantToMillis("2026-12-07T01:30:00Z"))
        assertEquals(0L, ApiDates.instantToMillis(""))
        assertEquals(0L, ApiDates.instantToMillis("không phải ngày"))
    }

    @Test
    fun timeOfDay_withoutACheckIn_isADash() {
        assertEquals("-", ApiDates.timeOfDay(null))
        assertEquals("-", ApiDates.sessionDate(null).ifEmpty { "-" })
    }

    @Test
    fun gender_mapsBothWays() {
        assertEquals("MALE", ApiDates.genderToApi("Nam"))
        assertEquals("FEMALE", ApiDates.genderToApi("Nữ"))
        assertEquals("OTHER", ApiDates.genderToApi("Khác"))
        assertNull(ApiDates.genderToApi(""))
        assertEquals("Nữ", ApiDates.genderFromApi("FEMALE"))
        assertEquals("", ApiDates.genderFromApi(null))
    }
}
