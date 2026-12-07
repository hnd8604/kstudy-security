package vn.edu.actvn.kstudy.data.remote

import vn.edu.actvn.kstudy.BuildConfig

// Địa chỉ máy chủ và danh sách pin lấy từ BuildConfig (cấu hình trong local.properties, xem app/build.gradle.kts)
object ApiConfig {
    val baseUrl: String get() = BuildConfig.API_BASE_URL
    val pins: List<String> get() = parsePins(BuildConfig.API_PINS)

    // Pin SPKI SHA-256 dạng "sha256/<44 ký tự base64>"
    private val PIN = Regex("^sha256/[A-Za-z0-9+/]{43}=$")

    fun parsePins(raw: String): List<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.also { pins ->
            pins.forEach { require(PIN.matches(it)) { "Pin không hợp lệ: $it" } }
        }

    // Không bao giờ cho gọi http:// (kể cả khi ai đó sửa cấu hình build)
    fun requireHttps(url: String) {
        require(url.startsWith("https://")) { "Chỉ được gọi máy chủ qua https://" }
    }
}
