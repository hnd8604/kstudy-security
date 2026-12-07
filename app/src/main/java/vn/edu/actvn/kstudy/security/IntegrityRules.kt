package vn.edu.actvn.kstudy.security

// Quy tắc nhận diện máy root / máy ảo, tách khỏi Android để kiểm bằng unit test.
// Đây chỉ là TÍN HIỆU gửi lên server (server quyết định chặn hay không, xem IntegrityPolicy ở backend);
// người dùng có Magisk/Frida có thể giấu hoặc sửa app để luôn báo "sạch".
object IntegrityRules {

    val SU_PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/su", "/su/bin/su",
        "/system/bin/.ext/.su", "/system/usr/we-need-root/su-backup", "/system/app/Superuser.apk",
        "/data/local/su", "/data/local/bin/su", "/data/local/xbin/su", "/cache/su", "/dev/su",
        "/system/sbin/su", "/vendor/bin/su", "/data/adb/magisk", "/sbin/.magisk",
    )

    // Phải khai báo trong <queries> của AndroidManifest (Android 11+ ẩn gói khác với app)
    val ROOT_PACKAGES = listOf(
        "com.topjohnwu.magisk", "io.github.huskydg.magisk", "io.github.vvb2060.magisk",
        "eu.chainfire.supersu", "com.noshufou.android.su", "com.koushikdutta.superuser",
        "com.thirdparty.superuser", "com.kingroot.kinguser", "me.weishu.kernelsu",
    )

    fun looksRooted(buildTags: String?, existingSuPaths: Collection<String>, installedRootPackages: Collection<String>): Boolean =
        buildTags?.contains("test-keys") == true || existingSuPaths.isNotEmpty() || installedRootPackages.isNotEmpty()

    data class BuildInfo(
        val fingerprint: String,
        val model: String,
        val manufacturer: String,
        val brand: String,
        val device: String,
        val product: String,
        val hardware: String,
    )

    fun looksLikeEmulator(b: BuildInfo): Boolean {
        val fingerprint = b.fingerprint.lowercase()
        val model = b.model.lowercase()
        val product = b.product.lowercase()
        val hardware = b.hardware.lowercase()
        return fingerprint.startsWith("generic") || fingerprint.startsWith("unknown") ||
            "emulator" in fingerprint || "sdk_gphone" in fingerprint || "vbox" in fingerprint ||
            "google_sdk" in model || "emulator" in model || "android sdk built for" in model ||
            "genymotion" in b.manufacturer.lowercase() ||
            (b.brand.lowercase().startsWith("generic") && b.device.lowercase().startsWith("generic")) ||
            product == "sdk" || product.startsWith("sdk_") || "_sdk" in product ||
            "vbox86p" in product || "emulator" in product || "simulator" in product ||
            hardware == "goldfish" || hardware == "ranchu" || "vbox86" in hardware
    }
}
