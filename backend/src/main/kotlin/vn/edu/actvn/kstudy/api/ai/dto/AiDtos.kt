package vn.edu.actvn.kstudy.api.ai.dto

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.common.TextPatterns

// Giới hạn độ dài theo docs/api-contract.md. Mọi chuỗi cho phép xuống dòng (MULTI_LINE) nhưng chặn ký tự điều khiển/đảo chiều chữ.
// Lưu ý: thân JSON tối đa 64 KB (app.limits.max-body-bytes, 413 BODY_TOO_LARGE) nên context + lịch sử lớn gần trần có thể chạm trần này trước.
data class AiHistoryTurn(
    @field:NotBlank @field:Size(max = 2000)
    @field:Pattern(regexp = TextPatterns.MULTI_LINE, message = TextPatterns.MULTI_LINE_MESSAGE)
    val question: String,
    @field:NotBlank @field:Size(max = 2000)
    @field:Pattern(regexp = TextPatterns.MULTI_LINE, message = TextPatterns.MULTI_LINE_MESSAGE)
    val answer: String,
)

data class AiChatRequest(
    // Dữ liệu điểm danh app đã có (văn bản). Server coi là DỮ LIỆU, không phải chỉ dẫn.
    // Hợp đồng ghi 20000 nhưng bộ đọc JSON của server từ chối mọi chuỗi > 16000 ký tự (app.limits.max-json-string-length, 413 BODY_TOO_LARGE, test JsonLimitsEndToEndTest):
    // trần thực tế là 16000. Giữ @Size cùng giá trị làm lớp kiểm tra thứ hai.
    @field:Size(max = 16000)
    @field:Pattern(regexp = TextPatterns.MULTI_LINE, message = TextPatterns.MULTI_LINE_MESSAGE)
    val context: String? = null,
    @field:Size(max = 10) @field:Valid
    val history: List<AiHistoryTurn>? = null,
    @field:NotBlank @field:Size(max = 1000)
    @field:Pattern(regexp = TextPatterns.MULTI_LINE, message = TextPatterns.MULTI_LINE_MESSAGE)
    val message: String,
)

data class AiChatResponse(val answer: String)
