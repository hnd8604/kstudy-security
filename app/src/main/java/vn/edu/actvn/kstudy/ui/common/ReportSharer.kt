package vn.edu.actvn.kstudy.ui.common

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import vn.edu.actvn.kstudy.util.AttachmentRules
import vn.edu.actvn.kstudy.util.AttendanceReportBuilder
import vn.edu.actvn.kstudy.util.TempFiles
import vn.edu.actvn.kstudy.viewmodel.ExportedReport
import java.io.File

// Lưu file Excel đã xuất vào cache của app và đưa cho app khác qua FileProvider (không cần quyền lưu trữ).
object ReportSharer {

    private const val REPORTS_DIR = "reports"

    // Thư mục riêng cho file chứa mật khẩu tạm (khác thư mục báo cáo để xóa riêng và xóa ngay khi xong việc)
    private const val CREDENTIALS_DIR = "credentials"

    // Minh chứng đơn nghỉ tải về để xem: cũng chỉ tạm trong cache, xóa khi rời màn hình và khi đăng xuất
    private const val ATTACHMENTS_DIR = "attachments"

    fun save(context: Context, report: ExportedReport): Uri = write(context, REPORTS_DIR, report)

    // File danh sách tài khoản có MẬT KHẨU TẠM: chỉ ghi ra đĩa khi admin bấm "Chia sẻ", và phải được xóa
    // bằng deleteCredentials khi đóng hộp thoại kết quả (cũng xóa khi đăng xuất, xem clearAll).
    fun saveCredentials(context: Context, report: ExportedReport): Uri = write(context, CREDENTIALS_DIR, report)

    fun deleteCredentials(context: Context) {
        File(context.cacheDir, CREDENTIALS_DIR).deleteRecursively()
    }

    // Ghi tệp minh chứng vào cache với tên do APP đặt (id + đuôi theo loại đã kiểm), không dùng tên từ server
    fun saveAttachment(context: Context, attachmentId: String, contentType: String, bytes: ByteArray): Uri {
        val safeId = attachmentId.filter { it.isDigit() }.ifEmpty { "0" }
        val name = "minh-chung-$safeId.${AttachmentRules.extensionOf(contentType)}"
        return write(context, ATTACHMENTS_DIR, ExportedReport(name, bytes))
    }

    // Không xóa ngay khi rời màn: app xem ngoài có thể còn đọc tệp. Gọi khi người dùng quay lại màn, chỉ xóa tệp đã cũ.
    fun deleteOldAttachments(context: Context) {
        TempFiles.deleteOlderThan(File(context.cacheDir, ATTACHMENTS_DIR), System.currentTimeMillis(), TempFiles.ATTACHMENT_MAX_AGE_MS)
    }

    // Khởi động app: tiến trình cũ có thể bị hệ thống tắt trước khi kịp dọn, nên bỏ hẳn mọi tệp nhạy cảm còn sót
    fun clearSensitiveLeftovers(context: Context) {
        File(context.cacheDir, ATTACHMENTS_DIR).deleteRecursively()
        File(context.cacheDir, CREDENTIALS_DIR).deleteRecursively()
    }

    // Đăng xuất: không để lại file nào của người dùng trước (báo cáo điểm danh, danh sách tài khoản, minh chứng)
    fun clearAll(context: Context) {
        File(context.cacheDir, ATTACHMENTS_DIR).deleteRecursively()
        File(context.cacheDir, CREDENTIALS_DIR).deleteRecursively()
        File(context.cacheDir, REPORTS_DIR).deleteRecursively()
    }

    private fun write(context: Context, directoryName: String, report: ExportedReport): Uri {
        val directory = File(context.cacheDir, directoryName)
        directory.mkdirs()
        val file = File(directory, report.fileName)
        file.writeBytes(report.bytes)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    // Trả về false khi máy không có app nào mở được loại file này
    fun open(context: Context, uri: Uri, mimeType: String = AttendanceReportBuilder.MIME_TYPE): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    fun share(context: Context, uri: Uri, subject: String, chooserTitle: String = "Chia sẻ báo cáo điểm danh") {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = AttendanceReportBuilder.MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            // Phần xem trước của hộp chọn app cũng cần quyền đọc qua ClipData
            clipData = ClipData.newRawUri(subject, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }
}
