package vn.edu.actvn.kstudy.util

import vn.edu.actvn.kstudy.data.remote.FilePart

// Trạng thái minh chứng của MỘT hộp thoại xin nghỉ. Việc đọc tệp chạy ngầm nên có hai nguy cơ:
//  - bấm "Gửi đơn" khi chưa đọc xong sẽ gửi danh sách rỗng: nút Gửi phải khóa khi canSubmit == false;
//  - kết quả đọc đến muộn (sau khi đóng hộp thoại, hoặc sau một lượt chọn mới) không được ghi đè trạng thái:
//    mỗi lượt có một "thế hệ", kết quả mang thế hệ cũ bị bỏ.
// Không phụ thuộc Android để test được.
class AttachmentSelection {

    var files: List<FilePart> = emptyList()
        private set

    var reading: Boolean = false
        private set

    private var generation = 0

    val canSubmit: Boolean get() = !reading

    // Hộp thoại mới mở hoặc vừa đóng: xóa hết và vô hiệu mọi kết quả đang chờ
    fun reset() {
        generation++
        files = emptyList()
        reading = false
    }

    // Bắt đầu đọc một lượt chọn mới; trả về thế hệ để gắn với kết quả
    fun startReading(): Int {
        generation++
        files = emptyList()
        reading = true
        return generation
    }

    // Trả về true nếu kết quả còn hiệu lực và đã được áp dụng (parts rỗng nghĩa là lượt chọn bị từ chối)
    fun finish(token: Int, parts: List<FilePart>): Boolean {
        if (token != generation) return false
        files = parts
        reading = false
        return true
    }
}
