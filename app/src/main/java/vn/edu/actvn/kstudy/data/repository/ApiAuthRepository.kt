package vn.edu.actvn.kstudy.data.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.ApiUser

// Kết quả đổi mật khẩu kèm thông báo của server khi thất bại (mật khẩu yếu, tài khoản đang khóa...)
data class PasswordChangeOutcome(val result: PasswordChange, val message: String? = null)

// Đăng nhập / đổi mật khẩu / đăng xuất qua backend. Mật khẩu chỉ đi qua HTTPS (đã ghim khóa),
// server băm bcrypt; app không băm, không lưu mật khẩu.
class ApiAuthRepository {

    suspend fun login(username: String, password: String): ApiUser {
        val json = Api.client().login(username, password)
        return ApiUser.from(json.getJSONObject("user")).also { remember(it) }
    }

    // Hồ sơ đã lưu (mã hóa) của lần đăng nhập gần nhất, null nếu chưa đăng nhập
    fun cachedUser(): ApiUser? = try {
        Api.tokenStore.userJson()?.let { ApiUser.from(JSONObject(it)) }
    } catch (e: Exception) {
        null
    }

    suspend fun changePassword(currentPassword: String, newPassword: String): PasswordChangeOutcome = try {
        val json = Api.client().postAndReplaceTokens(
            "auth/change-password",
            JSONObject().put("currentPassword", currentPassword).put("newPassword", newPassword),
        )
        remember(ApiUser.from(json.getJSONObject("user")))
        PasswordChangeOutcome(PasswordChange.CHANGED)
    } catch (e: ApiError) {
        if (e.code == "WRONG_PASSWORD") PasswordChangeOutcome(PasswordChange.WRONG_CURRENT, e.message)
        else if (e.code == ApiError.TEMP_PASSWORD_EXPIRED) PasswordChangeOutcome(PasswordChange.TEMP_EXPIRED, e.message)
        else PasswordChangeOutcome(PasswordChange.FAILED, e.message)
    }

    // Xóa token trên máy NGAY (đồng bộ), rồi mới báo server thu hồi ở nền, chạy tiếp kể cả khi màn hình đóng.
    // Lượt chạy nền chỉ mang refresh token CŨ nên không đụng tới phiên của người đăng nhập kế tiếp.
    fun logout() {
        val client = try {
            Api.client()
        } catch (e: ApiError) {
            Api.tokenStore.clear() // chưa cấu hình kết nối: vẫn xóa dữ liệu đăng nhập trên máy
            return
        }
        val oldRefresh = client.forgetLocalSession() ?: return
        appScope.launch { client.revokeRefreshToken(oldRefresh) }
    }

    private fun remember(user: ApiUser) = Api.tokenStore.saveUserJson(user.toJson().toString())

    companion object {
        private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
