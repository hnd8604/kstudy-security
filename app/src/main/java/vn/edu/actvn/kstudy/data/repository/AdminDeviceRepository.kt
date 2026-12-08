package vn.edu.actvn.kstudy.data.repository

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.AdminDevice
import vn.edu.actvn.kstudy.data.model.DeviceStatus
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiAdminDevice
import vn.edu.actvn.kstudy.data.remote.mapObjects
import vn.edu.actvn.kstudy.util.ApiDates

// Duyệt / thu hồi thiết bị của sinh viên (màn admin). Mọi hàm ném ApiError với thông báo tiếng Việt.
class AdminDeviceRepository {

    // Các máy đang chờ duyệt của mọi tài khoản
    suspend fun pending(): List<AdminDevice> =
        JSONArray(Api.client().get("admin/devices/pending")).mapObjects(ApiAdminDevice::from).map { it.toModel() }

    // Mọi máy của một tài khoản, mới nhất trước, gồm cả máy đã thu hồi
    suspend fun forUser(userId: String): List<AdminDevice> =
        JSONArray(Api.client().get("admin/users/${apiId(userId)}/devices")).mapObjects(ApiAdminDevice::from).map { it.toModel() }

    // Tài khoản còn máy đang dùng (ACTIVE) thì duyệt máy mới sẽ THU HỒI máy cũ: app phải hỏi xác nhận trước
    suspend fun hasActiveDevice(userId: String): Boolean = forUser(userId).any { it.status == DeviceStatus.ACTIVE }

    suspend fun approve(deviceId: String) {
        Api.client().post("admin/devices/${apiId(deviceId)}/approve")
    }

    // Từ chối một yêu cầu chờ duyệt cũng là thu hồi
    suspend fun revoke(deviceId: String) {
        Api.client().post("admin/devices/${apiId(deviceId)}/revoke", JSONObject())
    }

    private fun ApiAdminDevice.toModel() = AdminDevice(
        id = id.toString(),
        userId = userId.toString(),
        username = username,
        fullName = fullName,
        studentCode = studentCode,
        name = name,
        status = status,
        createdAt = ApiDates.instantToMillis(createdAt),
        approvedAt = ApiDates.instantToMillis(approvedAt),
    )
}
