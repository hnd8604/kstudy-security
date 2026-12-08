package vn.edu.actvn.kstudy.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

// Nơi lưu refresh token (bản thật mã hóa bằng khóa trong Android Keystore, xem SecureTokenStore)
interface TokenStore {
    fun refreshToken(): String?
    fun saveRefreshToken(token: String)
    fun clear()
}

// Một tệp đính kèm trong yêu cầu multipart (nội dung đã đọc vào bộ nhớ, tối đa vài MB)
class FilePart(val fileName: String, val contentType: String, val bytes: ByteArray)

// Gọi REST API của backend. Access token chỉ giữ trong bộ nhớ; refresh token nằm trong TokenStore.
//  - Không gửi Authorization tới login/refresh/logout (api-contract).
//  - Gặp 401 (kể cả TOKEN_REVOKED) thì làm mới token MỘT lần rồi thử lại; vẫn 401 thì đăng xuất cục bộ.
//  - refresh và logout tuần tự qua một Mutex: server coi hai refresh song song là dùng lại token
//    và thu hồi cả họ token; logout chen giữa refresh thì token mới vẫn sống (U9).
class ApiClient(
    private val http: OkHttpClient,
    baseUrl: String,
    private val store: TokenStore,
) {
    private val base: HttpUrl
    @Volatile private var accessToken: String? = null
    private val authMutex = Mutex()
    // Khóa ngắn (không treo) cho mọi thay đổi token: đăng xuất xóa token NGAY, không phải chờ refresh đang chạy
    private val tokenLock = Any()
    // "Thế hệ phiên": tăng mỗi lần đăng nhập/đăng xuất. Request bắt đầu ở phiên cũ không bao giờ được gửi lại
    // bằng token của phiên mới (máy dùng chung: A đăng xuất, B đăng nhập trong lúc request của A đang chạy).
    @Volatile private var epoch = 0L

    init {
        ApiConfig.requireHttps(baseUrl)
        base = (if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/").toHttpUrl()
    }

    fun hasSession(): Boolean = accessToken != null || store.refreshToken() != null

    // Đăng nhập: endpoint công khai, lưu cặp token trong phản hồi
    suspend fun login(username: String, password: String): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().put("username", username).put("password", password)
        val json = JSONObject(execute("POST", "auth/login", jsonBody("POST", body), null).use { read(it) })
        authMutex.withLock {
            val previous = store.refreshToken()
            applyTokens(json, newSession = true)
            // Đăng nhập lại mà chưa đăng xuất: thu hồi refresh token cũ để không còn phiên mồ côi trên server
            if (previous != null && previous != json.getString("refreshToken")) sendLogout(previous)
        }
        json
    }

    suspend fun get(path: String): String = authed("GET", path, null)
    suspend fun post(path: String, body: JSONObject? = null): String = authed("POST", path, jsonBody("POST", body))
    suspend fun put(path: String, body: JSONObject): String = authed("PUT", path, jsonBody("PUT", body))
    suspend fun delete(path: String): String = authed("DELETE", path, null)

    // Gửi multipart/form-data: một phần `data` (JSON) cùng các tệp `files` (đơn xin nghỉ có minh chứng).
    // Thân dựng từ mảng byte nên OkHttp biết độ dài và luôn gửi Content-Length (server từ chối chunked: 411),
    // đồng thời gửi lại được khi phải làm mới token sau 401.
    suspend fun postMultipart(path: String, data: JSONObject, files: List<FilePart> = emptyList()): String {
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("data", null, data.toString().toRequestBody(JSON))
        for (file in files) {
            builder.addFormDataPart("files", file.fileName, file.bytes.toRequestBody(file.contentType.toMediaType()))
        }
        return authed("POST", path, builder.build())
    }

    // Đổi mật khẩu trả cặp token MỚI và server thu hồi mọi refresh token cũ. Gọi TRONG authMutex: không có refresh nào
    // dùng token cũ chen vào giữa (server sẽ coi là dùng lại token, thu hồi luôn cặp mới và ghi audit REFRESH_TOKEN_REUSED giả).
    suspend fun postAndReplaceTokens(path: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val (startEpoch, current) = snapshot()
        var token = current ?: refresh(null, startEpoch)
        repeat(2) { attempt ->
            val json = authMutex.withLock {
                if (epoch != startEpoch) throw ApiError.sessionExpired()
                val before = store.refreshToken() ?: throw ApiError.sessionExpired()
                execute("POST", path, jsonBody("POST", body), token).use { resp ->
                    if (resp.code == 401) {
                        // 401 vì mật khẩu tạm đã hết hạn không phải do access token cũ: báo ngay, không làm mới rồi thử lại
                        val failure = errorOf(401, errorText(resp), null)
                        if (failure.code == ApiError.TEMP_PASSWORD_EXPIRED) throw failure
                        return@withLock null
                    }
                    JSONObject(read(resp)).also {
                        if (!applyTokens(it, expectedRefresh = before)) throw ApiError.sessionExpired()
                    }
                }
            }
            if (json != null) return@withContext json
            // Access token hết hạn: làm mới (ngoài khóa) rồi thử lại đúng một lần
            if (attempt == 0) token = refresh(token, startEpoch)
        }
        throw ApiError.sessionExpired()
    }

    private fun snapshot(): Pair<Long, String?> = synchronized(tokenLock) { epoch to accessToken }

    // Đăng xuất phần trên máy: xóa token ngay (đồng bộ), trả refresh token cũ để báo server thu hồi sau.
    // Đăng nhập tài khoản khác ngay sau đó không bị lượt thu hồi chạy nền xóa nhầm token mới.
    fun forgetLocalSession(): String? = synchronized(tokenLock) {
        val refresh = store.refreshToken()
        epoch++
        accessToken = null
        store.clear()
        refresh
    }

    // Báo server thu hồi một refresh token đã lấy ra bằng forgetLocalSession. Chạy trong authMutex (U9: không chen giữa một refresh).
    // Lỗi mạng thì bỏ qua: token trên máy đã mất, refresh token hết hạn theo thời gian.
    suspend fun revokeRefreshToken(refreshToken: String) = withContext(Dispatchers.IO) {
        authMutex.withLock { sendLogout(refreshToken) }
    }

    suspend fun logout() {
        forgetLocalSession()?.let { revokeRefreshToken(it) }
    }

    private fun sendLogout(refreshToken: String) {
        try {
            execute("POST", "auth/logout", jsonBody("POST", JSONObject().put("refreshToken", refreshToken)), null).close()
        } catch (_: IOException) {
        }
    }

    // Tải một tệp nhị phân (minh chứng đơn nghỉ) vào bộ nhớ, tối đa maxBytes: vượt thì dừng đọc và ném lỗi
    // (không đọc vô hạn dù server trả gì). Cùng quy tắc token/401 như các lệnh khác.
    suspend fun getBytes(path: String, maxBytes: Long): ByteArray =
        authedCall("GET", path, null, "*/*") { readBytes(it, maxBytes) }

    private suspend fun authed(method: String, path: String, body: RequestBody?): String =
        authedCall(method, path, body, "application/json") { read(it) }

    private suspend fun <T> authedCall(
        method: String, path: String, body: RequestBody?, accept: String, parse: (Response) -> T
    ): T = withContext(Dispatchers.IO) {
        val (startEpoch, current) = snapshot()
        val token = current ?: refresh(null, startEpoch)
        val first = execute(method, path, body, token, accept)
        if (first.code != 401) return@withContext first.use { parse(it) }
        first.close()
        val renewed = refresh(token, startEpoch)
        execute(method, path, body, renewed, accept).use { second ->
            if (second.code == 401) {
                authMutex.withLock {
                    synchronized(tokenLock) {
                        // Chỉ xóa nếu vẫn là phiên đã dùng cho request này (không xóa phiên của lần đăng nhập mới)
                        if (accessToken == renewed) {
                            accessToken = null
                            store.clear()
                        }
                    }
                }
                throw ApiError.sessionExpired()
            }
            parse(second)
        }
    }

    // failed = access token vừa bị từ chối; nếu luồng khác đã làm mới xong (cùng phiên) thì dùng luôn token mới.
    // startEpoch = thế hệ phiên lúc request bắt đầu: đã đăng nhập/đăng xuất từ đó thì không làm mới, không gửi lại.
    private suspend fun refresh(failed: String?, startEpoch: Long): String = authMutex.withLock {
        if (epoch != startEpoch) throw ApiError.sessionExpired()
        accessToken?.let { if (it != failed) return@withLock it }
        val refresh = store.refreshToken() ?: throw ApiError.sessionExpired()
        execute("POST", "auth/refresh", jsonBody("POST", JSONObject().put("refreshToken", refresh)), null).use { resp ->
            if (resp.code == 400 || resp.code == 401) {
                // Refresh token hết hạn/bị thu hồi: phải đăng nhập lại (nếu trong lúc chờ chưa có lần đăng nhập mới)
                synchronized(tokenLock) {
                    if (store.refreshToken() == refresh) {
                        accessToken = null
                        store.clear()
                    }
                }
                throw ApiError.sessionExpired()
            }
            val json = JSONObject(read(resp))
            // Trong lúc chờ server, người dùng đã đăng xuất (hoặc đăng nhập tài khoản khác): không ghi cặp token
            // mới vào máy, và thu hồi luôn refresh token vừa nhận để nó không còn sống trên server.
            if (!applyTokens(json, expectedRefresh = refresh)) {
                sendLogout(json.getString("refreshToken"))
                throw ApiError.sessionExpired()
            }
            json.getString("accessToken")
        }
    }

    // Gọi trong authMutex. expectedRefresh: chỉ ghi nếu máy vẫn đang giữ refresh token này.
    // newSession = true (đăng nhập): luôn ghi và bắt đầu thế hệ phiên mới.
    private fun applyTokens(json: JSONObject, expectedRefresh: String? = null, newSession: Boolean = false): Boolean {
        val access = json.getString("accessToken")
        val refresh = json.getString("refreshToken")
        synchronized(tokenLock) {
            if (!newSession && store.refreshToken() != expectedRefresh) return false
            if (newSession) epoch++
            store.saveRefreshToken(refresh)
            accessToken = access
        }
        return true
    }

    // Thân JSON dạng byte nên OkHttp luôn gửi Content-Length (server từ chối chunked: 411)
    private fun jsonBody(method: String, body: JSONObject?): RequestBody? = when {
        body != null -> body.toString().toRequestBody(JSON)
        method == "POST" -> ByteArray(0).toRequestBody(JSON)
        else -> null
    }

    private fun execute(
        method: String, path: String, requestBody: RequestBody?, token: String?, accept: String = "application/json"
    ): Response {
        require(!path.startsWith("/") && !path.contains("..")) { "Đường dẫn API không hợp lệ" }
        val request = Request.Builder()
            .url(base.resolve(path) ?: throw IllegalArgumentException("Đường dẫn API không hợp lệ"))
            .method(method, requestBody)
            .header("Accept", accept)
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        return try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            // retryOnConnectionFailure tắt để không gửi trùng POST/PUT. GET không đổi dữ liệu nên được thử lại đúng một lần
            // (vd kết nối keep-alive vừa bị server đóng). Lỗi TLS / sai pin và hết thời gian chờ thì không thử lại
            // (thử lại khi timeout chỉ làm người dùng chờ gấp đôi).
            if (method != "GET" || e is javax.net.ssl.SSLException || e is java.io.InterruptedIOException) throw ApiError.fromIo(e)
            try {
                http.newCall(request).execute()
            } catch (again: IOException) {
                throw ApiError.fromIo(again)
            }
        }
    }

    private fun read(resp: Response): String {
        if (!resp.isSuccessful) throw errorOf(resp.code, errorText(resp), resp.header("Retry-After"))
        return try {
            resp.body?.string().orEmpty()
        } catch (e: IOException) {
            throw ApiError.fromIo(e)
        }
    }

    // Thân của phản hồi lỗi chỉ đọc tối đa MAX_ERROR_BODY: server (hay một proxy xen giữa) trả thân khổng lồ
    // cũng không làm app nạp cả vào bộ nhớ. Phần đọc được đủ để lấy code/message.
    private fun errorText(resp: Response): String = try {
        resp.peekBody(MAX_ERROR_BODY).string()
    } catch (e: IOException) {
        throw ApiError.fromIo(e)
    }

    // Đọc thân nhị phân có giới hạn; lỗi HTTP thì chuyển thành ApiError như read()
    private fun readBytes(resp: Response, maxBytes: Long): ByteArray {
        if (!resp.isSuccessful) read(resp)
        val declared = resp.body?.contentLength() ?: -1L
        if (declared > maxBytes) throw tooLarge()
        try {
            val source = resp.body?.source() ?: return ByteArray(0)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                total += n
                if (total > maxBytes) throw tooLarge()
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        } catch (e: IOException) {
            throw ApiError.fromIo(e)
        }
    }

    private fun tooLarge() = ApiError(0, "FILE_TOO_LARGE", "Tệp tải về quá lớn nên bị từ chối")

    companion object {
        private const val MAX_ERROR_BODY = 64L * 1024
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun errorOf(status: Int, body: String, retryAfterHeader: String?): ApiError {
            val retryAfter = retryAfterHeader?.trim()?.toLongOrNull()?.coerceIn(0, 3600)
            val parsed = try {
                JSONObject(body)
            } catch (e: JSONException) {
                null
            }
            val code = parsed?.optString("code").orEmpty().ifBlank { defaultCode(status) }
            val serverMessage = parsed?.optString("message").orEmpty().take(300)
            val message = when {
                code == ApiError.TEMP_PASSWORD_EXPIRED -> ApiError.TEMP_PASSWORD_EXPIRED_MESSAGE
                status == 429 -> "Bạn thao tác quá nhanh. Vui lòng thử lại sau ${retryAfter ?: 60} giây."
                serverMessage.isNotBlank() -> serverMessage
                status == 401 -> "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại"
                status == 403 -> "Bạn không có quyền thực hiện thao tác này"
                status == 404 -> "Không tìm thấy dữ liệu"
                status >= 500 -> "Máy chủ đang gặp sự cố, vui lòng thử lại sau"
                else -> "Yêu cầu không hợp lệ (mã $status)"
            }
            return ApiError(status, code, message, retryAfter, fieldsOf(parsed))
        }

        // "fields" chỉ có ở VALIDATION_FAILED / IMPORT_CONFLICT: tên trường -> lý do (giới hạn độ dài để không phình bộ nhớ)
        private fun fieldsOf(parsed: JSONObject?): Map<String, String> {
            val o = parsed?.optJSONObject("fields") ?: return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (key in o.keys()) {
                if (result.size >= 400) break
                result[key.take(100)] = o.optString(key).take(300)
            }
            return result
        }

        private fun defaultCode(status: Int) = when (status) {
            401 -> "UNAUTHORIZED"
            403 -> "FORBIDDEN"
            404 -> "NOT_FOUND"
            429 -> "RATE_LIMITED"
            else -> "HTTP_$status"
        }
    }
}
