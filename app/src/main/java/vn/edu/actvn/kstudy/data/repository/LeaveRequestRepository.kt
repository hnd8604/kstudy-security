package vn.edu.actvn.kstudy.data.repository

import org.json.JSONObject
import vn.edu.actvn.kstudy.data.model.LeaveRequest
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiLeaveRequest
import vn.edu.actvn.kstudy.data.remote.FilePart
import vn.edu.actvn.kstudy.util.ApiDates

// Đơn xin nghỉ qua backend (/api/leave-requests). Mọi hàm ném ApiError (thông báo tiếng Việt của server)
// để ViewModel báo đúng nguyên nhân. Việc đổi trạng thái điểm danh khi duyệt đơn do SERVER làm, cùng transaction:
// app không tự ghi EXCUSED nữa.
class LeaveRequestRepository {

    // Đơn của chính sinh viên cho một lớp (server chỉ trả đơn của người giữ token)
    suspend fun getForStudent(@Suppress("UNUSED_PARAMETER") studentId: String, classId: String): List<LeaveRequest> =
        fetchAllPages("leave-requests/me", ApiLeaveRequest::from)
            .filter { it.classId.toString() == classId }
            .map { it.toLeaveRequest() }

    suspend fun getForClass(classId: String): List<LeaveRequest> =
        fetchAllPages("classes/${apiId(classId)}/leave-requests", ApiLeaveRequest::from).map { it.toLeaveRequest() }

    // Gửi đơn cho đúng một ngày (request.date dạng dd/MM/yyyy). Id sinh viên lấy từ token ở server, không gửi.
    // files: minh chứng (JPEG/PNG/PDF, tối đa 3 tệp, mỗi tệp 5 MB; server kiểm tra theo nội dung thật).
    suspend fun submit(request: LeaveRequest, files: List<FilePart> = emptyList()): LeaveRequest {
        val leaveDate = ApiDates.appDateToIso(request.date) ?: throw IllegalArgumentException("Ngày xin nghỉ không hợp lệ")
        val data = JSONObject().put("reason", request.reason.trim()).put("leaveDate", leaveDate)
        val json = Api.client().postMultipart("classes/${apiId(request.classId)}/leave-requests", data, files)
        return ApiLeaveRequest.from(JSONObject(json)).toLeaveRequest()
    }

    // Duyệt (note tùy chọn) hoặc từ chối (note bắt buộc, server trả NOTE_REQUIRED nếu trống)
    suspend fun decide(request: LeaveRequest, approve: Boolean, note: String = ""): LeaveRequest {
        val body = JSONObject().apply { if (note.isNotBlank()) put("note", note.trim()) }
        val action = if (approve) "approve" else "reject"
        val json = Api.client().post("leave-requests/${apiId(request.id)}/$action", body)
        return ApiLeaveRequest.from(JSONObject(json)).toLeaveRequest()
    }
}
