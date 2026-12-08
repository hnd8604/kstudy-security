package vn.edu.actvn.kstudy.api.common

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.leave.LeaveAttackTestBase

// Trần phân trang áp dụng cho MỌI endpoint có page/size: danh sách đơn của tôi, đơn của lớp, nhật ký audit (admin).
// page 0..10000 hợp lệ, vượt trần → 400 INVALID_PAGE; số âm được kẹp về 0; size được kẹp vào [1, tối đa]; giá trị không phải số → 400.
// Không trường hợp nào được ra 5xx hay lộ chi tiết nội bộ.
class PagingLimitsTest : LeaveAttackTestBase() {

    private class Endpoint(val name: String, val url: String, val token: String, val maxSize: Int)

    private fun endpoints() = listOf(
        Endpoint("đơn của tôi", "/api/leave-requests/me", student, 100),
        Endpoint("đơn của lớp", "/api/classes/$classId/leave-requests", teacher, 100),
        Endpoint("nhật ký audit", "/api/admin/audit-logs", admin, 200),
    )

    private fun Endpoint.call(query: String) = get("$url?$query", token).reply()

    private fun Reply.int(path: String): Int = JsonPath.read(body, path)

    @Test
    fun `page dung tran 10000 duoc phuc vu, vuot tran 1 don vi la 400 INVALID_PAGE, o ca ba endpoint`() {
        createRequest(student, session(openSession())) // có dữ liệu thật để danh sách không rỗng ở trang 0
        for (e in endpoints()) {
            val atLimit = e.call("page=10000&size=${e.maxSize}")
            assertThat(atLimit.status).describedAs("${e.name}: $atLimit").isEqualTo(200)
            assertThat(atLimit.int("$.page")).isEqualTo(10000)
            assertThat(JsonPath.read<List<Any>>(atLimit.body, "$.items")).describedAs("${e.name}: trang quá xa thì rỗng").isEmpty()

            for (query in listOf("page=10001", "page=10001&size=1", "page=100000", "page=2147483647", "page=2147483647&size=2147483647")) {
                val r = e.call(query)
                assertThat(r.status).describedAs("${e.name} $query -> $r").isEqualTo(400)
                assertThat(r.code).describedAs("${e.name} $query").isEqualTo("INVALID_PAGE")
                assertThat(r.body).doesNotContain("Exception", "hibernate", "SELECT")
            }
        }
    }

    @Test
    fun `page am duoc ke ve 0, size duoc ke vao khoang hop le, khong bao gio 500`() {
        createRequest(student, session(openSession()))
        for (e in endpoints()) {
            for (query in listOf("page=-1", "page=-2147483648", "page=-1&size=-1")) {
                val r = e.call(query)
                assertThat(r.status).describedAs("${e.name} $query -> $r").isEqualTo(200)
                assertThat(r.int("$.page")).describedAs("${e.name} $query").isEqualTo(0)
            }
            for (size in listOf(100000, 2147483647, e.maxSize + 1)) {
                val r = e.call("size=$size")
                assertThat(r.status).describedAs("${e.name} size=$size -> ${r.status}").isEqualTo(200)
                assertThat(r.int("$.size")).describedAs("${e.name} size=$size bị kẹp về tối đa").isEqualTo(e.maxSize)
                assertThat(JsonPath.read<List<Any>>(r.body, "$.items").size).isLessThanOrEqualTo(e.maxSize)
            }
            for (size in listOf(0, -1, -2147483648)) {
                val r = e.call("size=$size")
                assertThat(r.status).describedAs("${e.name} size=$size -> ${r.status}").isEqualTo(200)
                assertThat(r.int("$.size")).describedAs("${e.name} size=$size bị kẹp về 1").isEqualTo(1)
            }
        }
    }

    @Test
    fun `gia tri khong phai so hoac tran so nguyen thi 400, khong 500 va khong lo chi tiet`() {
        val bad = listOf(
            "page=abc", "size=abc", "page=1.5", "size=2.0", "page=1e3", "page=%20", "size=%00", "page=1;DROP%20TABLE%20users",
            "page=99999999999999999999", "page=-99999999999999999999", "size=99999999999999999999", "page=2147483648", "size=2147483648",
            "page=%E0%A4%A6", "page=NaN", "page=null", "page=true",
        )
        for (e in endpoints()) {
            for (query in bad) {
                val r = e.call(query)
                assertThat(r.status).describedAs("${e.name} $query -> $r").isEqualTo(400)
                assertThat(r.body).describedAs("${e.name} $query").doesNotContain("Exception", "hibernate", "NumberFormat", "SELECT", "jdbc")
            }
        }
        // Tham số lặp: Spring lấy giá trị đầu tiên; điều cần giữ là không bao giờ 5xx
        for (e in endpoints()) {
            val r = e.call("page=1&page=x")
            assertThat(r.status).describedAs("${e.name} page lặp -> $r").isLessThan(500)
        }
        // Dữ liệu vẫn nguyên vẹn (không có gì bị thực thi)
        assertThat(count("SELECT count(*) FROM users")).isGreaterThan(0)
    }

    @Test
    fun `khong dang nhap hoac sai vai tro thi bi chan truoc khi xet tham so phan trang`() {
        val url = "/api/admin/audit-logs?page=2147483647"
        assertThat(get(url).reply().status).isEqualTo(401)
        assertThat(get(url, student).reply().status).isEqualTo(403)
        assertThat(get(url, teacher).reply().status).isEqualTo(403)
        assertThat(get("/api/classes/$classId/leave-requests?page=2147483647", student).reply().status).isEqualTo(403)
    }
}
