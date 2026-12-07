package vn.edu.actvn.kstudy.util

import java.io.File

// Dọn tệp tạm trong cache (minh chứng đơn nghỉ). Chỉ dùng java.io để test được.
object TempFiles {

    // Tệp minh chứng được xem bằng app ngoài nên chưa xóa ngay khi rời màn (app đó có thể còn đang đọc);
    // quay lại màn thì xóa các tệp đã cũ hơn ngưỡng này
    const val ATTACHMENT_MAX_AGE_MS = 5 * 60 * 1000L

    // Xóa tệp trong thư mục cũ hơn maxAgeMs (so theo thời điểm sửa cuối); trả về số tệp đã xóa
    fun deleteOlderThan(directory: File, nowMillis: Long, maxAgeMs: Long): Int {
        val files = directory.listFiles() ?: return 0
        var deleted = 0
        for (file in files) {
            if (nowMillis - file.lastModified() >= maxAgeMs && file.deleteRecursively()) deleted++
        }
        return deleted
    }
}
