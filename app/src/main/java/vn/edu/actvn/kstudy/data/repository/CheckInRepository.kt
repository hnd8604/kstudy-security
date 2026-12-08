package vn.edu.actvn.kstudy.data.repository

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.CheckInResult
import vn.edu.actvn.kstudy.data.remote.DeviceInfo
import vn.edu.actvn.kstudy.security.DeviceKeyManager
import vn.edu.actvn.kstudy.security.IntegrityReport
import vn.edu.actvn.kstudy.util.CheckInPayload
import vn.edu.actvn.kstudy.util.CheckInRules

// Điểm danh qua backend: đăng ký khóa thiết bị (Device Binding), ký yêu cầu, gửi vị trí và cờ an toàn của máy
class CheckInRepository(context: Context) {
    private val keys = DeviceKeyManager(context.applicationContext)
    private val prefs = context.applicationContext.getSharedPreferences("kstudy_device", Context.MODE_PRIVATE)

    // Đăng ký khóa công khai của máy với tài khoản; trả ACTIVE hoặc PENDING (chờ admin duyệt).
    // Nhớ khóa nào đã đăng ký để không gửi lại mỗi lần (gửi lại khi PENDING sẽ tạo yêu cầu mới).
    suspend fun ensureDeviceRegistered(userId: Long, force: Boolean = false): String {
        val (fingerprint, publicKey) = withContext(Dispatchers.Default) { keys.fingerprint() to keys.publicKeyBase64() }
        val cached = prefs.getString(cacheKey(userId), null)
        if (!force && cached != null && cached.substringBefore(':') == fingerprint) return cached.substringAfter(':')
        val body = JSONObject().put("publicKey", publicKey).put("name", deviceName())
        val device = DeviceInfo.from(JSONObject(Api.client().post("devices", body)))
        remember(userId, fingerprint, device.status)
        return device.status
    }

    suspend fun checkIn(
        userId: Long,
        code: CheckInPayload.Code,
        position: CheckInRules.Position?,
        integrity: IntegrityReport,
    ): CheckInResult {
        val registered = ensureDeviceRegistered(userId)
        return try {
            send(code, position, integrity).also {
                remember(userId, withContext(Dispatchers.Default) { keys.fingerprint() }, "ACTIVE")
            }
        } catch (e: ApiError) {
            if (e.code != "DEVICE_NOT_REGISTERED") throw e
            if (registered == "ACTIVE") {
                // Máy từng được duyệt nhưng đã bị thu hồi: gửi yêu cầu đăng ký lại (server để PENDING)
                ensureDeviceRegistered(userId, force = true)
                throw ApiError(403, e.code, "Thiết bị này đã bị thu hồi. Đã gửi yêu cầu đăng ký lại, vui lòng chờ quản trị viên duyệt.")
            }
            throw ApiError(403, e.code, "Thiết bị đang chờ quản trị viên duyệt nên chưa điểm danh được.")
        }
    }

    private suspend fun send(code: CheckInPayload.Code, position: CheckInRules.Position?, integrity: IntegrityReport): CheckInResult {
        val qr = (code as? CheckInPayload.Code.Qr)?.token
        val pin = (code as? CheckInPayload.Code.Pin)?.pin
        val lat = position?.location?.latitude
        val lng = position?.location?.longitude
        val timestamp = System.currentTimeMillis()
        val signature = withContext(Dispatchers.Default) {
            keys.sign(CheckInPayload.signedMessage(qr, pin, lat, lng, timestamp))
        }
        val body = JSONObject()
            .put("timestamp", timestamp)
            .put("signature", signature)
            .put("mockLocation", position?.isMock ?: false)
            .put("rooted", integrity.rooted)
            .put("emulator", integrity.emulator)
            .put("developerOptions", integrity.developerOptions)
        qr?.let { body.put("qrToken", it) }
        pin?.let { body.put("pin", it) }
        if (position != null) {
            body.put("latitude", lat).put("longitude", lng).put("accuracyMeters", position.accuracyMeters.toDouble())
        }
        return CheckInResult.from(JSONObject(Api.client().post("attendance/check-in", body)))
    }

    private fun remember(userId: Long, fingerprint: String, status: String) {
        prefs.edit().putString(cacheKey(userId), "$fingerprint:$status").apply()
    }

    private fun cacheKey(userId: Long) = "device_$userId"

    // Tên máy hiện cho admin khi duyệt; chỉ giữ ký tự thường gặp (server chặn ký tự điều khiển)
    private fun deviceName(): String =
        "${Build.MANUFACTURER} ${Build.MODEL}".filter { it.isLetterOrDigit() || it in " ._-()" }.trim().take(100).ifBlank { "Android" }
}
