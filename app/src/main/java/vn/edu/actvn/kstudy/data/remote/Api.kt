package vn.edu.actvn.kstudy.data.remote

import android.content.Context
import androidx.annotation.VisibleForTesting
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.security.SecureTokenStore

// Một ApiClient dùng chung cho cả app, tạo lần đầu khi cần (đọc CA và pin lúc đó)
object Api {
    private lateinit var appContext: Context
    @Volatile private var instance: ApiClient? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    val tokenStore: SecureTokenStore by lazy { SecureTokenStore(appContext) }

    // Ném ApiError NOT_CONFIGURED nếu thiếu CA/pin: lỗi hiện ra trên màn hình, app không crash
    fun client(): ApiClient = instance ?: synchronized(this) {
        instance ?: create().also { instance = it }
    }

    // Chỉ dùng trong test: trỏ client dùng chung vào MockWebServer (null để xóa)
    @VisibleForTesting
    internal fun installClientForTest(client: ApiClient?) {
        instance = client
    }

    private fun create(): ApiClient {
        val caPem = appContext.resources.openRawResource(R.raw.kstudy_ca).use { it.readBytes() }
        val pins = try {
            ApiConfig.pins
        } catch (e: IllegalArgumentException) {
            throw ApiError(0, ApiError.NOT_CONFIGURED, "Cấu hình SSL pinning sai định dạng (kstudy.apiPins).")
        }
        val http = SecureHttp.build(caPem, ApiConfig.baseUrl, pins)
        return ApiClient(http, ApiConfig.baseUrl, tokenStore)
    }
}
