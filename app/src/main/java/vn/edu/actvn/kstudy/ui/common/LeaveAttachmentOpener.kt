package vn.edu.actvn.kstudy.ui.common

import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.data.model.LeaveAttachment
import vn.edu.actvn.kstudy.data.model.LeaveRequest
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.userMessage
import vn.edu.actvn.kstudy.data.repository.LeaveRequestRepository

// Tải minh chứng của đơn xin nghỉ rồi mở bằng app xem tệp qua FileProvider. Tệp chỉ nằm tạm trong
// cacheDir/attachments/ (tên do app đặt). Không xóa ngay khi rời màn (app xem ngoài có thể còn đọc): clearOld()
// được gọi khi người dùng quay lại màn (onStart) và chỉ xóa tệp đã cũ; khởi động app và đăng xuất xóa sạch
// (KstudyApplication, ReportSharer.clearAll).
class LeaveAttachmentOpener(private val fragment: Fragment) {

    private val repository = LeaveRequestRepository()
    private var busy = false

    fun open(request: LeaveRequest, attachment: LeaveAttachment) {
        if (busy) return // tránh bấm dồn nhiều lượt tải (server giới hạn số lượt tải đồng thời)
        busy = true
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val file = repository.downloadAttachment(request, attachment)
                val context = fragment.context ?: return@launch
                val uri = ReportSharer.saveAttachment(context, attachment.id, file.contentType, file.bytes)
                if (!ReportSharer.open(context, uri, file.contentType)) {
                    Toast.makeText(context, "Máy chưa có ứng dụng nào mở được tệp này", Toast.LENGTH_LONG).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (e is ApiError) e.userMessage() else "Không tải được minh chứng. Vui lòng thử lại!"
                fragment.context?.let { Toast.makeText(it, message, Toast.LENGTH_LONG).show() }
            } finally {
                busy = false
            }
        }
    }

    fun clearOld() {
        fragment.context?.let { ReportSharer.deleteOldAttachments(it) }
    }
}
