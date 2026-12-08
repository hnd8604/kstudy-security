package vn.edu.actvn.kstudy.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import java.io.File

// Kết quả kiểm tra máy, gửi kèm yêu cầu điểm danh (rooted / emulator / developerOptions)
data class IntegrityReport(
    val rooted: Boolean,
    val emulator: Boolean,
    val developerOptions: Boolean,
) {
    // Cảnh báo hiện cho sinh viên trước khi gửi (server mới là nơi quyết định)
    fun warnings(): List<String> = buildList {
        if (rooted) add("Máy đã root")
        if (emulator) add("Đang chạy trên máy ảo")
        if (developerOptions) add("Đang bật Tùy chọn nhà phát triển / gỡ lỗi USB")
    }
}

object DeviceIntegrity {

    fun check(context: Context): IntegrityReport = IntegrityReport(
        rooted = isRooted(context),
        emulator = IntegrityRules.looksLikeEmulator(
            IntegrityRules.BuildInfo(
                fingerprint = Build.FINGERPRINT.orEmpty(),
                model = Build.MODEL.orEmpty(),
                manufacturer = Build.MANUFACTURER.orEmpty(),
                brand = Build.BRAND.orEmpty(),
                device = Build.DEVICE.orEmpty(),
                product = Build.PRODUCT.orEmpty(),
                hardware = Build.HARDWARE.orEmpty(),
            )
        ),
        developerOptions = developerOptionsEnabled(context),
    )

    private fun isRooted(context: Context): Boolean {
        val suPaths = IntegrityRules.SU_PATHS.filter { path ->
            try {
                File(path).exists()
            } catch (e: SecurityException) {
                false
            }
        }
        val packages = IntegrityRules.ROOT_PACKAGES.filter { isInstalled(context, it) }
        return IntegrityRules.looksRooted(Build.TAGS, suPaths, packages)
    }

    private fun isInstalled(context: Context, packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    // Tùy chọn nhà phát triển hoặc gỡ lỗi USB (ADB) đang bật
    private fun developerOptionsEnabled(context: Context): Boolean {
        val resolver = context.contentResolver
        return Settings.Global.getInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0 ||
            Settings.Global.getInt(resolver, Settings.Global.ADB_ENABLED, 0) != 0
    }
}
