package vn.edu.actvn.kstudy.data.ai

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import vn.edu.actvn.kstudy.data.repository.RepositoryTestBase

class ApiAiServiceTest : RepositoryTestBase() {

    private val service = ApiAiService()

    private fun sentBody(): JSONObject {
        skipRefresh()
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/ai/chat", request.path)
        return JSONObject(request.body.readUtf8())
    }

    @Test
    fun `gui context history message va tra ve cau tra loi`() = runBlocking {
        server.enqueue(json("""{"answer":"  Lớp đi học 80%.  "}"""))

        val answer = service.generate(
            "DỮ LIỆU", listOf(AiTurn("Hỏi 1", "Đáp 1")), "Tình hình lớp thế nào?"
        )

        assertEquals("Lớp đi học 80%.", answer)
        val body = sentBody()
        assertEquals("DỮ LIỆU", body.getString("context"))
        assertEquals("Tình hình lớp thế nào?", body.getString("message"))
        val turn = body.getJSONArray("history").getJSONObject(0)
        assertEquals("Hỏi 1", turn.getString("question"))
        assertEquals("Đáp 1", turn.getString("answer"))
    }

    @Test
    fun `yeu cau luon nam trong gioi han cua hop dong`() = runBlocking {
        server.enqueue(json("""{"answer":"ok"}"""))
        val history = (1..15).map { AiTurn("q".repeat(5_000) + it, "a".repeat(5_000)) }

        service.generate("c".repeat(50_000), history, "m".repeat(3_000))

        val body = sentBody()
        assertTrue(body.getString("context").length <= AiLimits.MAX_CONTEXT)
        assertEquals(AiLimits.MAX_HISTORY_TURNS, body.getJSONArray("history").length())
        for (i in 0 until body.getJSONArray("history").length()) {
            val turn = body.getJSONArray("history").getJSONObject(i)
            assertTrue(turn.getString("question").length <= AiLimits.MAX_TURN_CHARS)
            assertTrue(turn.getString("answer").length <= AiLimits.MAX_TURN_CHARS)
        }
        assertEquals(AiLimits.MAX_MESSAGE, body.getString("message").length)
        assertFalse("giữ các lượt GẦN NHẤT", body.getJSONArray("history").getJSONObject(0).getString("question").endsWith("5"))
    }

    private fun failureFor(status: Int, code: String, headers: Map<String, String> = emptyMap()): String = runBlocking {
        val response = json("""{"code":"$code","message":"thông báo server"}""", status)
        headers.forEach { (k, v) -> response.addHeader(k, v) }
        server.enqueue(response)
        try {
            service.generate("c", emptyList(), "m")
            fail("phải ném AiServiceException")
            ""
        } catch (e: AiServiceException) {
            e.message!!
        }
    }

    @Test
    fun `AI_DISABLED AI_BUSY AI_BLOCKED RATE_LIMITED duoc doi sang tieng Viet`() {
        assertTrue(failureFor(503, "AI_DISABLED").contains("chưa được bật"))
    }

    @Test
    fun `AI_BUSY thanh thong bao ban`() {
        assertTrue(failureFor(503, "AI_BUSY").contains("đang bận"))
    }

    @Test
    fun `AI_BLOCKED thanh thong bao bo loc an toan`() {
        assertTrue(failureFor(422, "AI_BLOCKED").contains("bộ lọc an toàn"))
    }

    @Test
    fun `RATE_LIMITED neu thoi gian cho tu Retry-After`() {
        val message = failureFor(429, "RATE_LIMITED", mapOf("Retry-After" to "30"))
        assertTrue(message, message.contains("quá nhiều"))
        assertTrue(message, message.contains("30 giây"))
    }
}
