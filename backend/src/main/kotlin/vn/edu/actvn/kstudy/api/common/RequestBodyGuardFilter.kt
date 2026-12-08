package vn.edu.actvn.kstudy.api.common

import jakarta.servlet.FilterChain
import jakarta.servlet.MultipartConfigElement
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletContext
import jakarta.servlet.ServletException
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.Part
import org.apache.catalina.core.ApplicationPart
import org.apache.tomcat.util.http.fileupload.FileUpload
import org.apache.tomcat.util.http.fileupload.FileUploadException
import org.apache.tomcat.util.http.fileupload.UploadContext
import org.apache.tomcat.util.http.fileupload.disk.DiskFileItemFactory
import org.apache.tomcat.util.http.fileupload.impl.InvalidContentTypeException
import org.apache.tomcat.util.http.fileupload.impl.SizeException
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import vn.edu.actvn.kstudy.api.config.AppProperties
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

// Thân request quá lớn (T1). Ném ra từ luồng đọc thân; GlobalExceptionHandler (và bộ lọc, nếu chưa có ai bắt) đổi thành 413 BODY_TOO_LARGE.
class BodyTooLargeException(message: String) : IOException(message)

// Client gửi thân quá chậm: quá hạn TỔNG thời gian đọc thân (T2). Đổi thành 408 REQUEST_TIMEOUT rồi đóng kết nối.
class BodyReadTimeoutException(message: String) : IOException(message)

// Tìm ngoại lệ giới hạn thân trong chuỗi nguyên nhân (Spring/Jackson/Tomcat đều bọc IOException vào ngoại lệ của chúng)
fun findBodyLimitException(e: Throwable): IOException? {
    var current: Throwable? = e
    var depth = 0
    while (current != null && depth++ < MAX_CAUSE_DEPTH) {
        if (current is BodyTooLargeException || current is BodyReadTimeoutException) return current as IOException
        val next = current.cause
        current = if (next === current) null else next
    }
    return null
}

private const val MAX_CAUSE_DEPTH = 20

// Luồng đọc thân có HAI giới hạn (T1, T2):
//  - maxBytes: tổng số byte đọc ra (khi không có Content-Length, tức chunked, đây là lớp chặn duy nhất); âm = không giới hạn (multipart có trần riêng);
//  - timeoutNanos: TỔNG thời gian đọc thân, tính từ lần đọc đầu tiên. connection-timeout của Tomcat chỉ là thời gian KHÔNG có byte nào và được tính lại sau mỗi
//    byte, nên client gửi 1 byte mỗi (timeout - 1) giây giữ luồng xử lý vô thời hạn (slow body); hạn tổng này là thứ cắt được nó. Kiểm tra TRƯỚC mỗi lần đọc và
//    SAU mỗi lần đọc trả về dữ liệu, nên thời gian giữ thực tế tối đa = hạn + một lần chờ byte (<= connection-timeout).
// Ném IOException thì Spring trả lỗi và Tomcat đóng kết nối (thân chưa gửi hết + max-swallow-size = 0), không đọc bỏ phần còn lại.
internal class GuardedServletInputStream(
    private val delegate: ServletInputStream,
    private val maxBytes: Long,
    private val timeoutNanos: Long,
    private val nanoTime: () -> Long = System::nanoTime,
) : ServletInputStream() {
    private var startedAt = 0L
    private var started = false
    private var count = 0L

    // Số byte đã đọc ra và ứng dụng đã bắt đầu đọc chưa (cho test và theo dõi)
    val bytesRead: Long get() = count
    val touched: Boolean get() = started

    // Lỗi đầu tiên (hết thời gian chờ của Tomcat, client ngắt, quá hạn, quá lớn) được GHI NHỚ và ném lại cho mọi lần đọc sau, không đọc tiếp từ kết nối. Cần thiết vì
    // bộ phân tích multipart gọi read() thêm vài lần sau khi gặp lỗi (đọc bỏ phần còn lại của phần đang đọc): mỗi lần như vậy lại chờ thêm một connection-timeout,
    // nên một client im lặng bị giữ gấp nhiều lần hạn thay vì bị cắt ngay.
    private var failure: IOException? = null

    private inline fun <T> guard(read: () -> T): T {
        failure?.let { throw it }
        // Kiểm hạn TRƯỚC khi đọc (U1): một lần đọc không trả dữ liệu nào (chỉ chờ) cũng không được kéo dài quá hạn. Kiểm sau khi đọc (account) chỉ thấy lần đọc
        // trả dữ liệu, nên trước đây client giữ kết nối bằng cách khác ngoài byte dữ liệu thì lách được hạn tổng.
        if (started && nanoTime() - startedAt > timeoutNanos) {
            val e = timeoutException()
            failure = e
            throw e
        }
        try {
            return read()
        } catch (e: IOException) {
            failure = e
            throw e
        }
    }

    private fun timeoutException() =
        BodyReadTimeoutException("Client gửi thân request quá chậm (quá ${TimeUnit.NANOSECONDS.toSeconds(timeoutNanos)} giây)")

    private fun begin() {
        if (!started) {
            started = true
            startedAt = nanoTime()
        }
    }

    private fun account(bytes: Int) {
        count += bytes
        val exceeded: IOException? = when {
            maxBytes >= 0 && count > maxBytes -> BodyTooLargeException("Thân request vượt quá $maxBytes byte")
            nanoTime() - startedAt > timeoutNanos -> timeoutException()
            else -> null
        }
        if (exceeded != null) {
            failure = exceeded
            throw exceeded
        }
    }

    override fun read(): Int {
        begin()
        val b = guard { delegate.read() }
        if (b >= 0) account(1)
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        begin()
        val n = guard { delegate.read(b, off, len) }
        if (n > 0) account(n)
        return n
    }

    override fun available(): Int = delegate.available()
    override fun isFinished(): Boolean = delegate.isFinished
    override fun isReady(): Boolean = delegate.isReady
    override fun setReadListener(readListener: ReadListener?) = delegate.setReadListener(readListener)
    override fun close() = delegate.close()
}

// Bộ lọc đứng TRƯỚC Spring Security (cạnh RateLimitFilter) lo phần "thân request" mà Nginx từng lo (T1, T2, T3):
//  1) multipart chỉ được nhận ở đúng POST /api/classes/{id}/leave-requests; chỗ khác 415 NGAY, không đọc thân. Lý do: DispatcherServlet phân tích multipart
//     TRƯỚC khi controller chạy, kể cả ở endpoint permitAll như /api/auth/login, nên kẻ chưa đăng nhập gửi multipart nhỏ giọt sẽ giữ luồng và chỗ upload;
//  2) thân không phải multipart: Content-Length lớn hơn app.limits.max-body-bytes thì 413 ngay và đóng kết nối, không đọc thân (trước đây một request
//     ~80 MB tới /api/auth/login làm hết heap, JVM thoát vì OutOfMemoryError và container khởi động lại liên tục);
//  3) bọc luồng đọc thân bằng GuardedServletInputStream: đếm byte (chunked không có Content-Length) và hạn TỔNG thời gian đọc;
//  4) với multipart: Tomcat tự phân tích bằng getParts() đọc thẳng từ kết nối, KHÔNG đi qua getInputStream() của bất kỳ wrapper nào, nên hạn thời gian
//     ở (3) không áp được. Wrapper ở đây tự phân tích multipart bằng bộ phân tích chính của Tomcat (cùng mã, cùng giới hạn spring.servlet.multipart.*)
//     nhưng đọc qua luồng có hạn thời gian, trả về cùng loại Part (ApplicationPart) nên phần còn lại của Spring không đổi.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
class RequestBodyGuardFilter(props: AppProperties, private val multipartConfig: MultipartConfigElement) : OncePerRequestFilter() {
    private val maxBodyBytes = props.limits.maxBodyBytes
    private val jsonTimeoutNanos = props.limits.jsonReadTimeout.toNanos()
    private val multipartTimeoutNanos = props.limits.multipartReadTimeout.toNanos()

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        // Không nhận Transfer-Encoding (chunked) ở bất kỳ đường dẫn nào (U1): thân phải khai Content-Length. Thân chunked cho phép "chunk-extension"/trailer nhỏ giọt mà
        // byte của chúng không tính là dữ liệu (không dính max-swallow-size, không dính bộ đếm byte, mỗi byte làm connection-timeout được tính lại). OkHttp luôn gửi
        // Content-Length cho JSON và MultipartBody. Từ chối TRƯỚC khi đọc thân; Valve (DisableSwallowOnUnreadBodyValve) đóng kết nối mà không đọc bỏ phần thân.
        if (request.getHeader("Transfer-Encoding") != null) {
            reject(response, 411, "LENGTH_REQUIRED", "Yêu cầu phải khai Content-Length, không nhận Transfer-Encoding (chunked)")
            return
        }
        // Chỉ nhận ĐÚNG multipart/form-data (U3). Mọi multipart/* khác (mixed, related, byteranges...) bị 415 ngay: Tomcat với strict-servlet-compliance = false vẫn coi
        // chúng là multipart và getParts() của nó đọc thẳng luồng kết nối, KHÔNG qua bộ đếm byte và hạn tổng thời gian của GuardedServletInputStream.
        val mediaType = request.contentType?.substringBefore(';')?.trim()
        val multipartFamily = mediaType?.startsWith("multipart/", ignoreCase = true) == true
        val multipart = mediaType.equals("multipart/form-data", ignoreCase = true)
        val declared = request.contentLengthLong
        if (multipartFamily) {
            if (!multipart || request.method != "POST" || !UPLOAD_PATH.matches(request.requestURI)) {
                reject(response, 415, "MULTIPART_NOT_ALLOWED", "Đường dẫn này không nhận dữ liệu multipart")
                return
            }
            // Trần cả request multipart (spring.servlet.multipart.max-request-size): từ chối theo Content-Length, không đợi đọc thân
            if (multipartConfig.maxRequestSize >= 0 && declared > multipartConfig.maxRequestSize) {
                reject(response, 413, "FILE_TOO_LARGE", "Tệp tải lên quá lớn")
                return
            }
        } else if (declared > maxBodyBytes) {
            reject(response, 413, "BODY_TOO_LARGE", "Dữ liệu gửi lên quá lớn")
            return
        }
        val guarded = GuardedRequest(
            request, multipart, if (multipart) -1 else maxBodyBytes,
            if (multipart) multipartTimeoutNanos else jsonTimeoutNanos, multipartConfig,
        )
        try {
            chain.doFilter(guarded, response)
        } catch (e: Exception) {
            // Thường GlobalExceptionHandler đã đổi ngoại lệ thành 413/408; đây là lưới đỡ cho đường nào ném ra tận bộ lọc
            val limit = findBodyLimitException(e)
            if (limit == null || response.isCommitted) throw e
            response.reset()
            writeLimitResponse(response, limit)
        } finally {
            guarded.cleanup()
        }
    }

    private fun writeLimitResponse(response: HttpServletResponse, limit: IOException) {
        if (limit is BodyReadTimeoutException) {
            reject(response, 408, "REQUEST_TIMEOUT", "Gửi dữ liệu quá chậm, vui lòng thử lại")
        } else {
            reject(response, 413, "BODY_TOO_LARGE", "Dữ liệu gửi lên quá lớn")
        }
    }

    // Từ chối KHÔNG đọc thân và đóng kết nối sau khi trả lời (Connection: close; Tomcat cũng đóng vì max-swallow-size = 0)
    private fun reject(response: HttpServletResponse, status: Int, code: String, message: String) {
        response.status = status
        response.setHeader("Connection", "close")
        response.contentType = "application/json;charset=UTF-8"
        response.writer.write("""{"code":"$code","message":"$message"}""")
    }

    private companion object {
        // Khớp CHÍNH XÁC đường dẫn thô (không giải mã, không bỏ ";tham-số"): biến thể lạ thì 415, thiên về từ chối
        val UPLOAD_PATH = Regex("^/api/classes/\\d{1,18}/leave-requests$")
    }
}

private class GuardedRequest(
    request: HttpServletRequest,
    private val multipart: Boolean,
    maxBytes: Long,
    timeoutNanos: Long,
    private val multipartConfig: MultipartConfigElement,
) : HttpServletRequestWrapper(request) {
    // Lấy luồng của Tomcat NGAY: Tomcat ghi nhận "đã dùng getInputStream", nên sau đó getParameter*() không tự đọc thân để phân tích form/multipart
    // (đường đọc không có hạn). Chỉ tham số query string còn được trả.
    private val guarded = GuardedServletInputStream(request.inputStream, maxBytes, timeoutNanos)
    private var parts: List<Part>? = null
    private var reader: BufferedReader? = null

    override fun getInputStream(): ServletInputStream = guarded

    override fun getReader(): BufferedReader =
        reader ?: BufferedReader(InputStreamReader(guarded, Charset.forName(characterEncoding ?: "UTF-8"))).also { reader = it }

    // KHÔNG BAO GIỜ gọi super.getParts() (U3): Tomcat sẽ tự phân tích bằng cách đọc thẳng luồng kết nối, không qua bộ đếm byte và hạn thời gian. Bộ lọc chỉ cho
    // multipart/form-data tới đây (loại khác đã bị 415), nên request không phải multipart/form-data mà gọi getParts() là lỗi lập trình hoặc bị lách: từ chối.
    override fun getParts(): Collection<Part> {
        if (!multipart) throw ServletException("Yêu cầu không phải multipart/form-data")
        return parts ?: parseParts().also { parts = it }
    }

    override fun getPart(name: String): Part? = getParts().firstOrNull { it.name == name }

    private fun parseParts(): List<Part> {
        val location = (servletContext.getAttribute(ServletContext.TEMPDIR) as? File) ?: File(System.getProperty("java.io.tmpdir"))
        val upload = FileUpload()
        upload.fileItemFactory = DiskFileItemFactory(multipartConfig.fileSizeThreshold, location)
        upload.fileSizeMax = multipartConfig.maxFileSize
        upload.sizeMax = multipartConfig.maxRequestSize
        // Cùng mặc định với Tomcat (connector maxPartCount = 10, maxPartHeaderSize = 512)
        upload.setFileCountMax(MAX_PARTS)
        upload.setPartHeaderSizeMax(MAX_PART_HEADER_BYTES)
        // UploadContext (không phải RequestContext trơn): bộ phân tích ép kiểu sang UploadContext để lấy Content-Length
        val context = object : UploadContext {
            override fun contentLength(): Long = this@GuardedRequest.contentLengthLong
            override fun getCharacterEncoding(): String? = this@GuardedRequest.characterEncoding
            override fun getContentType(): String? = this@GuardedRequest.contentType
            override fun getInputStream(): InputStream = guarded
        }
        try {
            return upload.parseRequest(context).map { ApplicationPart(it, location) }
        } catch (e: SizeException) {
            // Giống Tomcat: Spring đổi thông báo "size ... exceed" thành MaxUploadSizeExceededException (413 FILE_TOO_LARGE)
            throw IllegalStateException(e)
        } catch (e: InvalidContentTypeException) {
            throw ServletException(e)
        } catch (e: FileUploadException) {
            // Hết hạn thời gian hay thân quá lớn nằm trong chuỗi nguyên nhân: ném lại đúng loại để được đổi thành 408/413
            throw findBodyLimitException(e) ?: IOException(e)
        }
    }

    // Đã XÓA drainSmallLeftover (bước 10): hàm này từng đọc nốt phần thân thừa nhỏ (<= 8 KB) vì lo response chunked bị cụt khi max-swallow-size = 0 làm Tomcat đóng kết nối
    // sớm. Đo lại (BodyAfterRejectionTest, thân JSON thừa 0..30000 byte, cả khi tắt Valve) thấy response vẫn trọn vẹn; từ U1, DisableSwallowOnUnreadBodyValve đóng kết nối
    // SAU khi response đã ghi xong, nên không còn lý do đọc nốt.

    // Xóa tệp tạm của các phần đã phân tích (Tomcat không biết về chúng vì không tự phân tích)
    fun cleanup() {
        parts?.forEach { runCatching { it.delete() } }
    }

    private companion object {
        const val MAX_PARTS = 10L
        const val MAX_PART_HEADER_BYTES = 512
    }
}
