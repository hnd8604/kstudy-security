package vn.edu.actvn.kstudy.data.repository

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRepositoryTest : RepositoryTestBase() {

    private val repository = NotificationRepository()

    private val page = """{"items":[
        {"id":11,"type":"SESSION_OPENED","title":"Đang điểm danh","body":"Toán cao cấp A1","createdAt":"2026-12-07T01:30:00Z","read":false},
        {"id":12,"type":"ABSENCE","title":"Vắng buổi học","body":"Ngày 06/12","createdAt":"2026-12-07T02:00:00Z","read":true}],
        "unread":1}"""

    @Test
    fun `fetch voi afterId gui afterId va limit, giu thu tu cu truoc cua server`() = runBlocking {
        server.enqueue(json(page))

        val batch = repository.fetch(afterId = 10L, limit = 100)

        assertEquals(listOf("11", "12"), batch.items.map { it.id })
        assertEquals(1, batch.unread)
        assertEquals("SESSION_OPENED", batch.items[0].type)
        assertFalse(batch.items[0].read)
        assertTrue(batch.items[1].read)
        assertEquals(1_796_607_000_000L, batch.items[0].createdAt)
        skipRefresh()
        assertEquals("/api/notifications?limit=100&afterId=10", server.takeRequest().path)
    }

    @Test
    fun `fetch khong afterId chi gui limit va limit bi chan o 100`() = runBlocking {
        server.enqueue(json("""{"items":[],"unread":0}"""))

        val batch = repository.fetch(limit = 500)

        assertTrue(batch.items.isEmpty())
        skipRefresh()
        assertEquals("/api/notifications?limit=100", server.takeRequest().path)
    }

    @Test
    fun `markRead tach lo 200 id va markAllRead gui all=true`() = runBlocking {
        server.enqueue(json("", 204))
        server.enqueue(json("", 204))
        server.enqueue(json("", 204))

        repository.markRead((1..250).map { it.toString() })
        repository.markAllRead()

        skipRefresh()
        val first = server.takeRequest()
        val second = server.takeRequest()
        val all = server.takeRequest()
        assertEquals("/api/notifications/read", first.path)
        assertEquals(200, JSONObject(first.body.readUtf8()).getJSONArray("ids").length())
        assertEquals(50, JSONObject(second.body.readUtf8()).getJSONArray("ids").length())
        assertTrue(JSONObject(all.body.readUtf8()).getBoolean("all"))
    }

    @Test
    fun `delete va deleteAll dung duong dan cua hop dong`() = runBlocking {
        server.enqueue(json("", 204))
        server.enqueue(json("", 204))

        repository.delete("12")
        repository.deleteAll()

        skipRefresh()
        val one = server.takeRequest()
        val everything = server.takeRequest()
        assertEquals("DELETE", one.method)
        assertEquals("/api/notifications/12", one.path)
        assertEquals("DELETE", everything.method)
        assertEquals("/api/notifications", everything.path)
    }

    // Server trả 400 khi không có ids và không có all: danh sách rỗng thì không được gọi gì
    @Test
    fun `markRead voi danh sach rong khong gui yeu cau nao`() = runBlocking {
        repository.markRead(emptyList())

        assertEquals("không có yêu cầu nào, kể cả refresh", 0, server.requestCount)
    }
}
