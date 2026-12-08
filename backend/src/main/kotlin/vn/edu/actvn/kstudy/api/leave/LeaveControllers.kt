package vn.edu.actvn.kstudy.api.leave

import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import vn.edu.actvn.kstudy.api.common.PageResponse
import vn.edu.actvn.kstudy.api.leave.dto.AttachmentDownload
import vn.edu.actvn.kstudy.api.leave.dto.CreateLeaveRequest
import vn.edu.actvn.kstudy.api.leave.dto.LeaveRequestResponse
import vn.edu.actvn.kstudy.api.leave.dto.ReviewRequest
import vn.edu.actvn.kstudy.api.security.AuthUser
import org.slf4j.LoggerFactory
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Callable
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.context.request.async.CallableProcessingInterceptor
import org.springframework.web.context.request.async.WebAsyncUtils
import java.net.URI

// Mỗi endpoint có @PreAuthorize theo vai trò; quyền sở hữu (đúng lớp, đúng chủ đơn) do LeaveRequestService kiểm tra
@RestController
@RequestMapping("/api")
class LeaveRequestController(private val service: LeaveRequestService) {

    // multipart/form-data: phần "data" là JSON (CreateLeaveRequest), phần "files" là các tệp minh chứng
    @PostMapping("/classes/{classId}/leave-requests", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @PreAuthorize("hasRole('STUDENT')")
    fun submit(
        @PathVariable classId: Long,
        @Valid @RequestPart("data") req: CreateLeaveRequest,
        @RequestPart("files", required = false) files: List<MultipartFile>?,
        user: AuthUser,
    ): ResponseEntity<LeaveRequestResponse> {
        val created = service.submit(classId, req, files.orEmpty(), user)
        return ResponseEntity.created(URI.create("/api/leave-requests/${created.id}")).body(created)
    }

    @GetMapping("/leave-requests/me")
    @PreAuthorize("hasRole('STUDENT')")
    fun mine(
        @RequestParam(required = false) status: LeaveStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        user: AuthUser,
    ): PageResponse<LeaveRequestResponse> = service.listMine(status, page, size, user)

    @GetMapping("/classes/{classId}/leave-requests")
    @PreAuthorize("hasAnyRole('TEACHER', 'ADMIN')")
    fun forClass(
        @PathVariable classId: Long,
        @RequestParam(required = false) status: LeaveStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        user: AuthUser,
    ): PageResponse<LeaveRequestResponse> = service.listForClass(classId, status, page, size, user)

    @GetMapping("/leave-requests/{id}")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    fun get(@PathVariable id: Long, user: AuthUser): LeaveRequestResponse = service.get(id, user)

    // Chỉ giảng viên: admin chỉ xem, không duyệt thay giảng viên
    @PostMapping("/leave-requests/{id}/approve")
    @PreAuthorize("hasRole('TEACHER')")
    fun approve(@PathVariable id: Long, @Valid @RequestBody(required = false) req: ReviewRequest?, user: AuthUser): LeaveRequestResponse =
        service.approve(id, req?.note, user)

    @PostMapping("/leave-requests/{id}/reject")
    @PreAuthorize("hasRole('TEACHER')")
    fun reject(@PathVariable id: Long, @Valid @RequestBody req: ReviewRequest, user: AuthUser): LeaveRequestResponse =
        service.reject(id, req.note, user)

    // Tải tệp minh chứng: trả StreamingResponseBody để chỗ trong semaphore tải (AttachmentDownload) được giữ cho tới khi GHI XONG response
    // và nhả trong finally, kể cả khi client ngắt giữa chừng hoặc ghi lỗi/quá hạn (S2). Response chạy bất đồng bộ nên bị giới hạn TỔNG thời gian
    // bởi spring.mvc.async.request-timeout (= app.storage.download-timeout): connection-timeout của Tomcat chỉ là thời gian KHÔNG có tiến triển
    // và được tính lại mỗi khi client nhận thêm một byte, không chặn được client đọc chậm 1 byte mỗi 10 giây.
    @GetMapping("/leave-requests/{id}/attachments/{attachmentId}")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    fun download(
        @PathVariable id: Long, @PathVariable attachmentId: Long, user: AuthUser, request: HttpServletRequest,
    ): ResponseEntity<StreamingResponseBody> {
        val file = service.download(id, attachmentId, user)
        try {
            // T9: nếu xử lý bất đồng bộ bị hủy trước khi luồng ghi kịp chạy (quá hạn, lỗi, executor từ chối việc) thì lambda dưới đây không bao giờ chạy
            // và chỗ tải sẽ mất vĩnh viễn. Gắn thêm callback của vòng đời async: close() nhả chỗ, chạy nhiều lần chỉ nhả một lần.
            WebAsyncUtils.getAsyncManager(request).registerCallableInterceptor("attachment-lease-$attachmentId", ReleaseLeaseInterceptor(file))
            val body = StreamingResponseBody { out ->
                file.use {
                    try {
                        if (it.beginWrite()) writeInChunks(out, it)
                    } catch (e: IOException) {
                        // Client ngắt kết nối hoặc ghi quá hạn: không phải lỗi của server, không ghi stack (và không để GlobalExceptionHandler log lỗi)
                        log.debug("Dừng ghi tệp minh chứng giữa chừng: {}", e.javaClass.simpleName)
                    }
                }
            }
            return ResponseEntity.status(HttpStatus.OK)
                // Content-Type là loại đã kiểm tra bằng magic bytes lúc tải lên, không phải giá trị client từng gửi
                .contentType(MediaType.parseMediaType(file.contentType))
                .contentLength(file.bytes.size.toLong())
                // attachment: trình duyệt luôn tải xuống, không tự mở/chạy nội dung
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName, Charsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body)
        } catch (e: Throwable) {
            file.close() // chưa kịp bàn giao cho StreamingResponseBody: nhả chỗ ngay
            throw e
        }
    }

    // Nhả chỗ tải khi vòng đời async kết thúc theo BẤT KỲ cách nào: xong, quá hạn (onTimeout), lỗi (onError).
    // U8: quá hạn/lỗi KHÔNG đóng phiếu ngay nếu luồng ghi còn đang chạy (nó còn giữ mảng bytes và đang ghi vào response): chỉ đánh dấu bỏ, luồng ghi dừng
    // ở khúc kế tiếp rồi tự nhả chỗ (file.use). Chưa có luồng ghi nào (executor từ chối, việc bị hủy) thì nhả ngay.
    private class ReleaseLeaseInterceptor(private val file: AttachmentDownload) : CallableProcessingInterceptor {
        override fun <T : Any> afterCompletion(request: NativeWebRequest, task: Callable<T>) = file.abandon()
        override fun <T : Any> handleTimeout(request: NativeWebRequest, task: Callable<T>): Any {
            file.abandon()
            return CallableProcessingInterceptor.RESULT_NONE
        }
        override fun <T : Any> handleError(request: NativeWebRequest, task: Callable<T>, t: Throwable): Any {
            file.abandon()
            return CallableProcessingInterceptor.RESULT_NONE
        }
    }

    // Ghi từng khúc nhỏ rồi flush: client đọc chậm thì ghi chậm theo, không dồn cả tệp vào bộ đệm của Tomcat. Vòng đời async đã bị bỏ (quá hạn) thì dừng ngay.
    private fun writeInChunks(out: OutputStream, file: AttachmentDownload) {
        val bytes = file.bytes
        var offset = 0
        while (offset < bytes.size) {
            if (file.abandoned) throw IOException("Lượt tải đã quá hạn hoặc bị hủy")
            val length = minOf(CHUNK_BYTES, bytes.size - offset)
            out.write(bytes, offset, length)
            out.flush()
            offset += length
        }
    }

    private companion object {
        const val CHUNK_BYTES = 64 * 1024
        val log = LoggerFactory.getLogger(LeaveRequestController::class.java)
    }
}
