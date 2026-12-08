package vn.edu.actvn.kstudy.data.repository

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.AppNotification
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiNotificationPage

// Những thông báo mới lấy về và số chưa đọc của người dùng
class NotificationBatch(val items: List<AppNotification>, val unread: Int)

// Thông báo do SERVER tạo cho từng người nhận; app chỉ đọc (GET), đánh dấu đã đọc (POST read) và xóa (DELETE)
// thông báo của chính mình. App không còn tạo thông báo cho người khác.
class NotificationRepository {

    // Không có afterId: tối đa `limit` thông báo mới nhất, mới trước.
    // Có afterId: chỉ những thông báo có id > afterId, cũ trước (để chạy nền hỏi định kỳ).
    suspend fun fetch(afterId: Long? = null, limit: Int = DEFAULT_LIMIT): NotificationBatch {
        val query = buildString {
            append("notifications?limit=").append(limit.coerceIn(1, MAX_LIMIT))
            if (afterId != null) append("&afterId=").append(afterId)
        }
        val page = ApiNotificationPage.from(JSONObject(Api.client().get(query)))
        return NotificationBatch(page.items.map { it.toAppNotification() }, page.unread)
    }

    // Id không phải của mình server bỏ qua lặng lẽ; tối đa 200 id mỗi lần nên tách lô
    suspend fun markRead(ids: List<String>) {
        for (chunk in ids.map { apiId(it) }.chunked(READ_BATCH)) {
            Api.client().post("notifications/read", JSONObject().put("ids", JSONArray(chunk)))
        }
    }

    suspend fun markAllRead() {
        Api.client().post("notifications/read", JSONObject().put("all", true))
    }

    suspend fun delete(id: String) {
        Api.client().delete("notifications/${apiId(id)}")
    }

    suspend fun deleteAll() {
        Api.client().delete("notifications")
    }

    companion object {
        const val DEFAULT_LIMIT = 50
        const val MAX_LIMIT = 100
        private const val READ_BATCH = 200
    }
}
