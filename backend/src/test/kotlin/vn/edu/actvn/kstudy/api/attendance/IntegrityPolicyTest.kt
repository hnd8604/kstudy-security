package vn.edu.actvn.kstudy.api.attendance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.attendance.dto.CheckInRequest
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.config.AppProperties

// Chính sách thiết bị đáng ngờ, kiểm riêng từng cờ (không cần database)
class IntegrityPolicyTest {

    private fun policy(rejectDevOptions: Boolean = false, rejectCompromised: Boolean = true) = IntegrityPolicy(
        AppProperties(
            jwt = AppProperties.Jwt(secret = "x"),
            crypto = AppProperties.Crypto(aesKey = "x", hmacKey = "x"),
            qr = AppProperties.Qr(secret = "x"),
            security = AppProperties.Security(rejectDeveloperOptions = rejectDevOptions, rejectCompromisedDevice = rejectCompromised),
        ),
    )

    private fun request(developerOptions: Boolean = false, rooted: Boolean = false, emulator: Boolean = false) = CheckInRequest(
        qrToken = "KS1.1.1.x", timestamp = 0L, signature = "s",
        developerOptions = developerOptions, rooted = rooted, emulator = emulator,
    )

    private fun codeOf(block: () -> Unit): String? = try {
        block(); null
    } catch (e: ApiException) {
        e.code
    }

    @Test
    fun `mac dinh khong chan may bat Developer Options`() {
        assertThatCode { policy().check(request(developerOptions = true)) }.doesNotThrowAnyException()
    }

    @Test
    fun `bat cau hinh thi chan Developer Options voi ma rieng`() {
        assertThatThrownBy { policy(rejectDevOptions = true).check(request(developerOptions = true)) }
            .isInstanceOf(ApiException::class.java)
        assertThat(codeOf { policy(rejectDevOptions = true).check(request(developerOptions = true)) }).isEqualTo("DEVELOPER_OPTIONS")
        assertThatCode { policy(rejectDevOptions = true).check(request()) }.doesNotThrowAnyException()
    }

    @Test
    fun `chan Developer Options khong phu thuoc cau hinh root emulator`() {
        assertThat(codeOf { policy(rejectDevOptions = true, rejectCompromised = false).check(request(developerOptions = true)) }).isEqualTo("DEVELOPER_OPTIONS")
    }

    @Test
    fun `root va emulator van bi chan nhu cu`() {
        assertThat(codeOf { policy().check(request(rooted = true)) }).isEqualTo("COMPROMISED_DEVICE")
        assertThat(codeOf { policy().check(request(emulator = true)) }).isEqualTo("COMPROMISED_DEVICE")
        assertThatCode { policy(rejectCompromised = false).check(request(rooted = true)) }.doesNotThrowAnyException()
    }
}
