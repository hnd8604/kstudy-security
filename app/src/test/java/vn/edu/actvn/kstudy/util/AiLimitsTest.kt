package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.edu.actvn.kstudy.data.ai.AiLimits
import vn.edu.actvn.kstudy.data.ai.AiTurn
import vn.edu.actvn.kstudy.data.remote.ApiError

class AiLimitsTest {

    @Test
    fun fitContext_shortText_isKept() {
        assertEquals("a\nb", AiLimits.fitContext("a\nb"))
    }

    @Test
    fun fitContext_tooLong_isCutAtALineEndWithANote() {
        val text = (1..5_000).joinToString("\n") { "Dòng số $it của dữ liệu" }

        val fitted = AiLimits.fitContext(text)

        assertTrue(fitted.length <= AiLimits.MAX_CONTEXT)
        assertTrue(fitted.endsWith("(Dữ liệu đã được rút gọn vì quá dài.)"))
        assertFalse("không cắt giữa dòng", fitted.substringBeforeLast("\n(Dữ").lines().last().let { it.length < 10 })
    }

    @Test
    fun request_vietnameseTextNearEveryLimit_staysUnderTheServerBodyLimit() {
        val longLine = "Sinh viên Nguyễn Văn Ước vắng 3 buổi, đi muộn 2 buổi, điểm chuyên cần 7,5\n"
        val context = longLine.repeat(400)
        val history = (1..10).map { AiTurn("Câu hỏi số $it ".repeat(200), "Trả lời chi tiết số $it ".repeat(200)) }
        val body = AiLimits.request(context, history, "Ai có nguy cơ cấm thi?")
        assertTrue(body.toString().toByteArray(Charsets.UTF_8).size <= AiLimits.MAX_BODY_BYTES)
        assertTrue(body.getString("context").length <= AiLimits.MAX_CONTEXT)
        val turns = body.getJSONArray("history")
        assertTrue("phải bỏ bớt lượt cũ", turns.length() < 10)
        if (turns.length() > 0) {
            assertTrue("giữ lượt mới nhất", turns.getJSONObject(turns.length() - 1).getString("question").startsWith("Câu hỏi số 10"))
        }
        assertEquals("Ai có nguy cơ cấm thi?", body.getString("message"))
    }

    @Test
    fun fitHistory_keepsTheLastTurnsAndTrimsEachOne() {
        val history = (1..12).map { AiTurn("q$it", "a".repeat(3_000)) }

        val fitted = AiLimits.fitHistory(history)

        assertEquals(10, fitted.size)
        assertEquals("q3", fitted.first().question)
        assertTrue(fitted.all { it.answer.length == AiLimits.MAX_TURN_CHARS })
    }

    @Test
    fun fitMessage_isTrimmedAndLimited() {
        assertEquals("xin chào", AiLimits.fitMessage("  xin chào  "))
        assertEquals(AiLimits.MAX_MESSAGE, AiLimits.fitMessage("x".repeat(2_000)).length)
    }

    @Test
    fun sanitize_removesControlCharactersButKeepsNewlinesOnlyInMultilineFields() {
        assertEquals("a b", AiLimits.fitMessage("a\u0000\nb"))
        assertEquals("a\nb", AiLimits.fitContext("a\u0007\nb"))
        assertEquals("ab", AiLimits.fitMessage("a​b"))
    }

    @Test
    fun userMessage_mapsTheContractErrorsToVietnamese() {
        fun message(status: Int, code: String, retry: Long? = null) =
            AiLimits.userMessage(ApiError(status, code, "server", retry))

        assertTrue(message(503, "AI_DISABLED").contains("chưa được bật"))
        assertTrue(message(503, "AI_BUSY").contains("bận"))
        assertTrue(message(422, "AI_BLOCKED").contains("bộ lọc"))
        assertTrue(message(429, "RATE_LIMITED", 12).contains("12 giây"))
        assertFalse(message(429, "RATE_LIMITED").contains("giây"))
        assertTrue(message(502, "UPSTREAM").contains("sự cố"))
    }
}
