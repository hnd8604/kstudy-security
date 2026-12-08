package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class StudentCodesTest {

    @Test
    fun normalize_trimsAndUppercases() {
        assertEquals("AT180101", StudentCodes.normalize("  at180101 "))
        assertEquals("SV001", StudentCodes.normalize("Sv001"))
    }

    @Test
    fun normalize_doesNotDependOnTheDeviceLanguage() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("IT01", StudentCodes.normalize("it01"))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun sameCode_ignoresCase() {
        assertTrue(StudentCodes.sameCode("sv001", "SV001"))
        assertFalse(StudentCodes.sameCode("SV001", "SV002"))
    }
}
