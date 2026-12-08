package vn.edu.actvn.kstudy.data.repository

import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.PersonalInfo
import vn.edu.actvn.kstudy.data.model.User
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiUser

// Kết quả của một lần đổi mật khẩu của chính mình
// TEMP_EXPIRED: mật khẩu tạm đã hết hạn, phiên đã bị đăng xuất cục bộ, phải liên hệ admin để được cấp lại
enum class PasswordChange { CHANGED, WRONG_CURRENT, TEMP_EXPIRED, FAILED }

// Hồ sơ của CHÍNH người đăng nhập qua /api/me (id lấy từ token ở server, không gửi id trong thân).
// Hàm lỗi ném ApiError với thông báo tiếng Việt của server.
class UserRepository {

    // userId chỉ để khớp chữ ký cũ: server luôn trả hồ sơ của người giữ token
    suspend fun getUserProfile(@Suppress("UNUSED_PARAMETER") userId: String): User? {
        val api = ApiUser.from(JSONObject(Api.client().get("me")))
        remember(api)
        return api.toUser()
    }

    // Những gì người dùng được tự sửa; thông tin học tập và công tác do admin quản lý
    suspend fun updateUserProfile(@Suppress("UNUSED_PARAMETER") userId: String, fullName: String, phone: String, personal: PersonalInfo): User {
        val body = JSONObject().put("fullName", fullName.trim()).putPersonal(phone, personal)
        val api = ApiUser.from(JSONObject(Api.client().put("me", body)))
        remember(api)
        return api.toUser()
    }

    // Bản lưu mã hóa của hồ sơ (ApiAuthRepository.cachedUser) luôn theo hồ sơ mới nhất
    private fun remember(user: ApiUser) = Api.tokenStore.saveUserJson(user.toJson().toString())
}
