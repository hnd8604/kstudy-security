package vn.edu.actvn.kstudy.data.repository

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.CheckInResult
import vn.edu.actvn.kstudy.data.remote.DeviceInfo
import vn.edu.actvn.kstudy.security.DeviceKeyManager
import vn.edu.actvn.kstudy.security.IntegrityReport
import vn.edu.actvn.kstudy.util.CheckInPayload
import vn.edu.actvn.kstudy.util.CheckInRules
import vn.edu.actvn.kstudy.util.DeviceRejection

// Điểm danh qua backend: đăng ký khóa thiết bị (Device Binding), ký yêu cầu, gửi vị trí và cờ an toàn của máy
class CheckInRepository(context: Context) {
    private val keys = DeviceKeyManager(context.applicationContext)
    private val prefs = context.applicationContext.getSharedPreferences("kstudy_device", Context.MODE_PRIVATE)

    // Đăng ký khóa công khai của máy với tài khoản; trả ACTIVE hoặc PENDING (chờ admin duyệt).
    // Nhớ khóa nào đã đăng ký để không gửi lại mỗi lần (gửi lại khi PENDING sẽ tạo yêu cầu mới).
    suspend fun ensureDeviceRegistered(userId: Long, force: Boolean = false): String {
        val (fingerprint, publicKey) = withContext(Dispatchers.Default) { keys.fingerprint() to keys.publicKeyBase64() }
        val cached = cached(userId)
        if (!force && cached != null && cached.fingerprint == fingerprint) return cached.status
        val body = JSONObject().put("publicKey", publicKey).put("name", deviceName())
        val device = DeviceInfo.from(JSONObject(Api.client().post("devices", body)))
        remember(userId, fingerprint, device.status, device.id)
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
                val fingerprint = withContext(Dispatchers.Default) { keys.fingerprint() }
                remember(userId, fingerprint, "ACTIVE", cached(userId)?.takeIf { c -> c.fingerprint == fingerprint }?.deviceId)
            }
        } catch (e: ApiError) {
            when (e.code) {
                "DEVICE_NOT_REGISTERED" -> {
                    if (registered == "ACTIVE") {
                        // Máy từng được duyệt nhưng đã bị thu hồi: gửi yêu cầu đăng ký lại (server để PENDING)
                        ensureDeviceRegistered(userId, force = true)
                        throw ApiError(403, e.code, DeviceRejection.REVOKED_MESSAGE)
                    }
                    throw ApiError(403, e.code, DeviceRejection.PENDING_MESSAGE)
                }
                // Tài khoản còn một máy khác đang ACTIVE: server kiểm chữ ký bằng khóa của máy kia nên báo BAD_SIGNATURE dù
                // nguyên nhân thật là máy này chưa được duyệt (máy mới, cài lại app) hoặc đã bị thu hồi / bị từ chối.
                // Chỉ ĐỌC danh sách thiết bị của mình để báo đúng lý do; không gửi lại đăng ký (gửi lại khóa đã bị thu hồi sẽ
                // tạo yêu cầu mới và xóa yêu cầu đang chờ của máy khác). Không xác định được thì giữ nguyên lỗi gốc.
                "BAD_SIGNATURE" -> {
                    val fingerprint = withContext(Dispatchers.Default) { keys.fingerprint() }
                    val deviceId = cached(userId)?.takeIf { it.fingerprint == fingerprint }?.deviceId ?: throw e
                    val mine = try {
                        myDevices()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        throw e
                    }
                    val message = DeviceRejection.forBadSignature(mine.firstOrNull { it.id == deviceId }?.status) ?: throw e
                    throw ApiError(403, e.code, message)
                }
                else -> throw e
            }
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

    // Thiết bị chưa bị thu hồi của chính tài khoản (GET /api/devices/me), chỉ đọc
    private suspend fun myDevices(): List<DeviceInfo> {
        val array = JSONArray(Api.client().get("devices/me"))
        return (0 until array.length()).map { DeviceInfo.from(array.getJSONObject(it)) }
    }

    // Bản ghi nhớ "<vân tay khóa>:<trạng thái>[:<id thiết bị>]" (bản ghi cũ không có id)
    private class CachedDevice(val fingerprint: String, val status: String, val deviceId: Long?)

    private fun cached(userId: Long): CachedDevice? {
        val parts = prefs.getString(cacheKey(userId), null)?.split(':') ?: return null
        if (parts.size < 2) return null
        return CachedDevice(parts[0], parts[1], parts.getOrNull(2)?.toLongOrNull())
    }

    private fun remember(userId: Long, fingerprint: String, status: String, deviceId: Long?) {
        val value = if (deviceId != null) "$fingerprint:$status:$deviceId" else "$fingerprint:$status"
        prefs.edit().putString(cacheKey(userId), value).apply()
    }

    private fun cacheKey(userId: Long) = "device_$userId"

    // Tên máy hiện cho admin khi duyệt; chỉ giữ ký tự thường gặp (server chặn ký tự điều khiển)
    private fun deviceName(): String =
        "${Build.MANUFACTURER} ${Build.MODEL}".filter { it.isLetterOrDigit() || it in " ._-()" }.trim().take(100).ifBlank { "Android" }
}
