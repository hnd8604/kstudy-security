package vn.edu.actvn.kstudy.util

import vn.edu.actvn.kstudy.data.remote.FilePart
import java.io.InputStream

// Luật cho tệp minh chứng của đơn xin nghỉ, kiểm trên máy TRƯỚC khi gửi (server vẫn kiểm lại theo nội dung thật).
// Không phụ thuộc Android để test được.
object AttachmentRules {

    const val MAX_FILES = 3
    const val MAX_BYTES = 5L * 1024 * 1024

    // Trần khi tải tệp về: lớn hơn MAX_BYTES một chút cho phần dư của giao thức, vượt là từ chối
    const val MAX_DOWNLOAD_BYTES = 6L * 1024 * 1024

    const val JPEG = "image/jpeg"
    const val PNG = "image/png"
    const val PDF = "application/pdf"
    private const val GENERIC_TYPE = "application/octet-stream" // một số nhà cung cấp tệp khai báo chung chung

    // Dùng cho OpenMultipleDocuments: chỉ cho chọn đúng ba loại này
    val ALLOWED_TYPES = arrayOf(JPEG, PNG, PDF)

    const val TOO_MANY_MESSAGE = "Chỉ được đính kèm tối đa $MAX_FILES tệp"
    const val TOO_LARGE_MESSAGE = "Tệp quá lớn, mỗi tệp tối đa 5 MB"
    const val EMPTY_MESSAGE = "Tệp rỗng, không thể đính kèm"
    const val BAD_TYPE_MESSAGE = "Chỉ nhận ảnh JPEG, PNG hoặc tệp PDF"

    // Nhận ra loại tệp theo vài byte đầu (không tin tên tệp hay loại do app khác khai báo)
    fun sniffType(head: ByteArray): String? = when {
        head.size >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte() -> JPEG
        head.size >= 8 && head.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE) -> PNG
        head.size >= 5 && head.copyOfRange(0, 5).contentEquals("%PDF-".toByteArray(Charsets.US_ASCII)) -> PDF
        else -> null
    }

    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun extensionOf(contentType: String): String = when (contentType) {
        JPEG -> "jpg"
        PNG -> "png"
        PDF -> "pdf"
        else -> "bin"
    }

    // Số tệp sau khi thêm: báo lỗi nếu vượt trần
    fun problemWithCount(total: Int): String? = if (total > MAX_FILES) TOO_MANY_MESSAGE else null

    // Đọc tối đa maxBytes; vượt thì trả null (không đọc tiếp, không nạp cả tệp lớn vào bộ nhớ)
    fun readCapped(input: InputStream, maxBytes: Long = MAX_BYTES): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    // Kết quả kiểm một tệp: part để gửi, hoặc problem (tiếng Việt) để báo người dùng
    class Checked(val part: FilePart?, val problem: String?)

    // bytes == null nghĩa là tệp vượt MAX_BYTES khi đọc. declaredType là loại do hệ thống báo (có thể null):
    // phải thuộc danh sách cho phép VÀ khớp nội dung thật. Tên gửi lên do app đặt, không dùng tên gốc của tệp.
    fun check(declaredType: String?, bytes: ByteArray?, index: Int): Checked {
        if (bytes == null) return Checked(null, TOO_LARGE_MESSAGE)
        if (bytes.isEmpty()) return Checked(null, EMPTY_MESSAGE)
        if (bytes.size > MAX_BYTES) return Checked(null, TOO_LARGE_MESSAGE)
        val real = sniffType(bytes) ?: return Checked(null, BAD_TYPE_MESSAGE)
        if (declaredType != null && declaredType !in ALLOWED_TYPES && declaredType != GENERIC_TYPE) return Checked(null, BAD_TYPE_MESSAGE)
        return Checked(FilePart("minh-chung-${index + 1}.${extensionOf(real)}", real, bytes), null)
    }
}
