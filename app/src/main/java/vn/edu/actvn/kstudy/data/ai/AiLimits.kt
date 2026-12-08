package vn.edu.actvn.kstudy.data.ai

import org.json.JSONArray
import org.json.JSONObject
import vn.edu.actvn.kstudy.data.remote.ApiError

// Giới hạn của POST /api/ai/chat theo hợp đồng và cách app giữ yêu cầu trong giới hạn đó (vượt là server trả 400).
// Thuần Kotlin, không phụ thuộc Android để test được.
object AiLimits {
    // Server: mỗi chuỗi JSON tối đa 16000 ký tự (app.limits.max-json-string-length), dài hơn là 413
    const val MAX_CONTEXT = 16_000
    const val MAX_HISTORY_TURNS = 10
    const val MAX_TURN_CHARS = 2_000
    const val MAX_MESSAGE = 1_000
    // Server từ chối thân JSON trên 64 KB (413 BODY_TOO_LARGE). Tiếng Việt UTF-8 tới 3 byte/ký tự nên
    // context + 10 lượt hội thoại có thể vượt: chừa lề và bỏ bớt lượt cũ nhất, rồi mới rút gọn context.
    const val MAX_BODY_BYTES = 60_000

    private const val TRUNCATED_NOTE = "\n(Dữ liệu đã được rút gọn vì quá dài.)"

    // Dữ liệu dài hơn giới hạn thì cắt ở cuối một dòng (không cắt giữa số liệu) rồi ghi chú đã rút gọn
    fun fitContext(context: String): String {
        val clean = sanitize(context, multiline = true)
        if (clean.length <= MAX_CONTEXT) return clean
        val room = MAX_CONTEXT - TRUNCATED_NOTE.length
        val cut = clean.take(room)
        val atLineEnd = cut.substringBeforeLast('\n', missingDelimiterValue = cut)
        return atLineEnd.trimEnd() + TRUNCATED_NOTE
    }

    // Chỉ giữ tối đa MAX_HISTORY_TURNS lượt gần nhất, mỗi phần tối đa MAX_TURN_CHARS ký tự
    fun fitHistory(history: List<AiTurn>): List<AiTurn> = history.takeLast(MAX_HISTORY_TURNS).map {
        AiTurn(
            sanitize(it.question, multiline = false).take(MAX_TURN_CHARS),
            sanitize(it.answer, multiline = true).take(MAX_TURN_CHARS)
        )
    }

    fun fitMessage(message: String): String = sanitize(message, multiline = false).trim().take(MAX_MESSAGE)

    fun request(context: String, history: List<AiTurn>, message: String): JSONObject {
        var turns = fitHistory(history)
        var fittedContext = fitContext(context)
        val fittedMessage = fitMessage(message)
        fun build(): JSONObject {
            val array = JSONArray()
            for (turn in turns) array.put(JSONObject().put("question", turn.question).put("answer", turn.answer))
            return JSONObject().put("context", fittedContext).put("history", array).put("message", fittedMessage)
        }
        var body = build()
        while (byteSize(body) > MAX_BODY_BYTES && turns.isNotEmpty()) {
            turns = turns.drop(1)
            body = build()
        }
        while (byteSize(body) > MAX_BODY_BYTES && fittedContext.length > TRUNCATED_NOTE.length) {
            fittedContext = shorten(fittedContext, fittedContext.length * 3 / 4)
            body = build()
        }
        return body
    }

    private fun byteSize(json: JSONObject): Int = json.toString().toByteArray(Charsets.UTF_8).size

    private fun shorten(text: String, maxChars: Int): String {
        val base = text.removeSuffix(TRUNCATED_NOTE)
        val cut = base.take((maxChars - TRUNCATED_NOTE.length).coerceAtLeast(0))
        return cut.substringBeforeLast('\n', missingDelimiterValue = cut).trimEnd() + TRUNCATED_NOTE
    }

    // Server từ chối ký tự điều khiển và ký tự định dạng vô hình (400 VALIDATION_FAILED), trừ xuống dòng/tab
    // ở trường nhiều dòng. Bỏ chúng đi (xuống dòng ở trường một dòng thành dấu cách) thay vì để cả yêu cầu hỏng.
    internal fun sanitize(text: String, multiline: Boolean): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            when {
                ch == '\n' -> out.append(if (multiline) '\n' else ' ')
                ch == '\t' -> out.append(if (multiline) '\t' else ' ')
                ch == '\r' -> {}
                ch == ' ' || ch == ' ' -> out.append(if (multiline) '\n' else ' ')
                Character.getType(ch) == Character.CONTROL.toInt() -> {}
                Character.getType(ch) == Character.FORMAT.toInt() -> {}
                Character.isSurrogate(ch) -> out.append(ch) // cặp surrogate hợp lệ (emoji) giữ nguyên
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    // Lỗi của /api/ai/chat -> thông báo tiếng Việt cho người dùng
    fun userMessage(e: ApiError): String = when (e.code) {
        "AI_DISABLED" -> "Trợ lý AI chưa được bật trên máy chủ. Vui lòng liên hệ quản trị viên."
        "AI_BUSY" -> "Trợ lý AI đang bận hoặc tạm thời không phản hồi. Vui lòng thử lại sau ít phút."
        "AI_BLOCKED" -> "Câu hỏi bị bộ lọc an toàn của AI từ chối. Bạn thử diễn đạt lại nhé."
        "RATE_LIMITED" -> {
            val wait = e.retryAfterSeconds?.let { " Hãy thử lại sau khoảng $it giây." }.orEmpty()
            "Bạn đã hỏi quá nhiều (tối đa 10 câu mỗi phút và 100 câu mỗi ngày).$wait"
        }
        "VALIDATION_FAILED" -> "Câu hỏi hoặc dữ liệu gửi đi không hợp lệ. Bạn thử rút gọn câu hỏi rồi hỏi lại."
        // Lỗi mạng, chứng chỉ, phiên hết hạn... đã có thông báo tiếng Việt sẵn
        else -> if (e.httpStatus in 500..599) "Trợ lý AI gặp sự cố, vui lòng thử lại sau." else e.message
    }
}
