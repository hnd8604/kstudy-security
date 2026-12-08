package vn.edu.actvn.kstudy.data.ai

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiError

// Gọi trợ lý AI qua backend (POST /api/ai/chat): khóa Gemini nằm ở server, không có trong APK.
// App chỉ gửi dữ liệu điểm danh (context), lịch sử và câu hỏi. Không ghi log nội dung nào.
class ApiAiService : AiService {

    override suspend fun generate(context: String, history: List<AiTurn>, message: String): String {
        try {
            val json = JSONObject(Api.client().post("ai/chat", AiLimits.request(context, history, message)))
            return json.optString("answer").trim()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            throw AiServiceException(AiLimits.userMessage(e), e)
        } catch (e: Exception) {
            throw AiServiceException("Không kết nối được với trợ lý AI. Vui lòng thử lại sau.", e)
        }
    }
}
