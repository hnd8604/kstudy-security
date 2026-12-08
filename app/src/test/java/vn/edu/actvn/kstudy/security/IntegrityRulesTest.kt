package vn.edu.actvn.kstudy.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntegrityRulesTest {

    private val pixel = IntegrityRules.BuildInfo(
        fingerprint = "google/husky/husky:15/AP4A.250205.002/12821496:user/release-keys",
        model = "Pixel 8 Pro", manufacturer = "Google", brand = "google", device = "husky", product = "husky", hardware = "husky",
    )

    @Test
    fun `may that khong bi coi la may ao`() {
        assertFalse(IntegrityRules.looksLikeEmulator(pixel))
    }

    @Test
    fun `nhan ra emulator cua Android Studio va Genymotion`() {
        val studio = IntegrityRules.BuildInfo(
            fingerprint = "google/sdk_gphone64_x86_64/emu64xa:15/AE3A.240806.005/12228598:userdebug/dev-keys",
            model = "sdk_gphone64_x86_64", manufacturer = "Google", brand = "google", device = "emu64xa",
            product = "sdk_gphone64_x86_64", hardware = "ranchu",
        )
        assertTrue(IntegrityRules.looksLikeEmulator(studio))
        assertTrue(IntegrityRules.looksLikeEmulator(pixel.copy(manufacturer = "Genymotion")))
        assertTrue(IntegrityRules.looksLikeEmulator(pixel.copy(hardware = "goldfish")))
        assertTrue(IntegrityRules.looksLikeEmulator(pixel.copy(fingerprint = "generic/sdk/generic:8.0/x:eng/test-keys")))
        assertTrue(IntegrityRules.looksLikeEmulator(pixel.copy(product = "vbox86p")))
    }

    @Test
    fun `nhan ra may root`() {
        assertFalse(IntegrityRules.looksRooted("release-keys", emptyList(), emptyList()))
        assertTrue(IntegrityRules.looksRooted("test-keys", emptyList(), emptyList()))
        assertTrue(IntegrityRules.looksRooted("release-keys", listOf("/system/xbin/su"), emptyList()))
        assertTrue(IntegrityRules.looksRooted(null, emptyList(), listOf("com.topjohnwu.magisk")))
    }

    @Test
    fun `canh bao liet ke dung tung dau hieu`() {
        val report = IntegrityReport(rooted = true, emulator = false, developerOptions = true)
        assertTrue(report.warnings().size == 2)
        assertTrue(IntegrityReport(false, false, false).warnings().isEmpty())
    }
}
