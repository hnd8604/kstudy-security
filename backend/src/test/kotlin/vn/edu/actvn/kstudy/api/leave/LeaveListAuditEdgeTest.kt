package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import com.jayway.jsonpath.JsonPath
import java.time.LocalDate

// R5 (bổ sung cho LeaveListAuditTest): metadata của LEAVE_LISTED là một HỢP ĐỒNG CHẶT (đúng 5 khóa, chỉ ID/số/tên trạng thái), nên không
// thể chứa dữ liệu nhạy cảm dù lọc theo trạng thái nào (đơn đã duyệt/từ chối có thêm ghi chú của giảng viên); và phân trang ngoài phạm vi
// không ghi ID rác (null, ID của lớp khác, ID của trang khác).
class LeaveListAuditEdgeTest : LeaveAttackTestBase() {

    private val secretReason = "Em di kham HIV tai benh vien X"
    private val secretNote = "Ghi-chu-rieng-benh-lao-phoi"
    private val secretFile = "ket-qua-HIV-duong-tinh.png"

    private fun day(n: Long) = LocalDate.now(clock).plusDays(n).toString()

    // details của mỗi dòng LEAVE_LISTED dưới dạng Map (khóa -> giá trị JSON thô: số là Number, mảng là List, null là null)
    private fun listedRows(): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT details FROM audit_logs WHERE action = 'LEAVE_LISTED' ORDER BY id", String::class.java)
            .map { JsonPath.read<Map<String, Any?>>(it, "$") }

    private fun Map<String, Any?>.idList(): List<Any?> = this["leaveRequestIds"] as List<*>

    private fun ids(d: Map<String, Any?>): List<Long> = d.idList().map { (it as Number).toLong() }

    private fun int(d: Map<String, Any?>, key: String): Int = (d[key] as Number).toInt()

    @Test
    fun `loc theo tung trang thai, giang vien va admin, metadata chi co dung 5 khoa va khong co du lieu nhay cam`() {
        // 3 đơn có lý do/tệp nhạy cảm; một được duyệt kèm ghi chú nhạy cảm, một bị từ chối kèm ghi chú, một còn chờ
        val pending = createRequest(student, mapOf("reason" to secretReason, "leaveDate" to day(1)), file(secretFile, png))
        val approved = createRequest(student, mapOf("reason" to secretReason, "leaveDate" to day(2)), file(secretFile, png))
        val rejected = createRequest(classmate, mapOf("reason" to secretReason, "leaveDate" to day(3)), file(secretFile, png))
        post("/api/leave-requests/$approved/approve", mapOf("note" to secretNote), teacher).andExpect(status().isOk)
        post("/api/leave-requests/$rejected/reject", mapOf("note" to secretNote), teacher).andExpect(status().isOk)

        val expected = mapOf("PENDING" to listOf(pending), "APPROVED" to listOf(approved), "REJECTED" to listOf(rejected))
        for (token in listOf(teacher, admin)) {
            for ((statusName, expectedIds) in expected) {
                val body = get("/api/classes/$classId/leave-requests?status=$statusName", token).andExpect(status().isOk).bodyText()
                // Phản hồi thì có lý do (người xem có quyền), nhưng audit thì không
                assertThat(body).contains("HIV")
                assertThat(JsonPath.read<List<Number>>(body, "$.items[*].id").map { it.toLong() }).containsExactlyElementsOf(expectedIds)
            }
        }

        val rows = listedRows()
        assertThat(rows).hasSize(6)
        rows.forEach { d ->
            assertThat(d.keys).describedAs("khóa của metadata: $d")
                .containsExactlyInAnyOrder("classId", "page", "size", "status", "leaveRequestIds")
            assertThat((d["classId"] as Number).toLong()).isEqualTo(classId)
            assertThat(d["status"]).isIn("PENDING", "APPROVED", "REJECTED")
            assertThat(d.idList().all { it is Int || it is Long }).describedAs("chỉ là số nguyên").isTrue()
        }
        assertThat(rows.map { it["status"] }).containsExactly("PENDING", "APPROVED", "REJECTED", "PENDING", "APPROVED", "REJECTED")
        assertThat(rows.map { ids(it) }).containsExactly(
            listOf(pending), listOf(approved), listOf(rejected), listOf(pending), listOf(approved), listOf(rejected),
        )

        val everything = jdbc.queryForList(
            "SELECT coalesce(details,'') || coalesce(actor_username,'') || coalesce(target_type,'') || coalesce(ip,'') FROM audit_logs", String::class.java,
        ).joinToString("\n")
        assertThat(everything).doesNotContain("HIV", "lao-phoi", ".png", "benh-vien", "Em di kham", "Người dùng sv01", "AT1", "AT2", "\"reason\"", "\"note\"")
        assertThat(auditService.verifyChain().valid).isTrue()
    }

    @Test
    fun `phan trang ngoai pham vi chi ghi danh sach id rong va so trang that, khong ghi id rac`() {
        val id1 = createRequest(student, mapOf("reason" to reason, "leaveDate" to day(1)))
        val id2 = createRequest(classmate, mapOf("reason" to reason, "leaveDate" to day(2)))
        // Lớp khác có đơn: ID đó tuyệt đối không được xuất hiện trong audit của lớp A
        val foreign = createRequest(otherStudent, mapOf("reason" to reason, "leaveDate" to day(1)), forClass = otherClassId)

        // 1) Trang xa hơn dữ liệu: 200, nội dung rỗng, audit ghi mảng rỗng (không null, không ID trang khác)
        get("/api/classes/$classId/leave-requests?page=50&size=20", teacher).andExpect(status().isOk)
        val beyond = listedRows().last()
        assertThat(int(beyond, "page")).isEqualTo(50)
        assertThat(int(beyond, "size")).isEqualTo(20)
        assertThat(beyond["leaveRequestIds"]).isInstanceOf(List::class.java)
        assertThat(beyond.idList()).isEmpty()

        // 2) Trang cuối cỡ nhỏ: chỉ đúng ID trong trang đó (đơn mới nhất xếp trước: trang 0 = id2, trang 1 = id1, trang 2 = rỗng)
        get("/api/classes/$classId/leave-requests?page=0&size=1", teacher).andExpect(status().isOk)
        get("/api/classes/$classId/leave-requests?page=1&size=1", teacher).andExpect(status().isOk)
        get("/api/classes/$classId/leave-requests?page=2&size=1", teacher).andExpect(status().isOk)
        val pages = listedRows().takeLast(3)
        assertThat(pages.map { ids(it) }).containsExactly(listOf(id2), listOf(id1), emptyList())
        assertThat(pages.map { int(it, "page") }).containsExactly(0, 1, 2)

        // 3) page âm bị đưa về 0, size ngoài khoảng bị kẹp về 1..100: audit ghi giá trị THẬT đã dùng, không ghi giá trị client gửi
        get("/api/classes/$classId/leave-requests?page=-7&size=0", teacher).andExpect(status().isOk)
        get("/api/classes/$classId/leave-requests?page=0&size=100000", teacher).andExpect(status().isOk)
        val clamped = listedRows().takeLast(2)
        assertThat(int(clamped[0], "page")).isZero()
        assertThat(int(clamped[0], "size")).isEqualTo(1)
        assertThat(ids(clamped[0])).containsExactly(id2)
        assertThat(int(clamped[1], "size")).isEqualTo(100)
        assertThat(ids(clamped[1])).containsExactly(id2, id1)

        // 4) Không ID rác nào ở mọi dòng: không null, không ID của lớp khác
        listedRows().forEach { d ->
            assertThat(d.idList().none { it == null }).describedAs("$d").isTrue()
            assertThat(ids(d)).doesNotContain(foreign)
            assertThat(ids(d)).isSubsetOf(id1, id2)
        }
    }

    @Test
    fun `yeu cau bi tu choi (trang vuot tran, trang thai la, lop khac) khong ghi LEAVE_LISTED`() {
        createRequest(student, mapOf("reason" to reason, "leaveDate" to day(1)))
        get("/api/classes/$classId/leave-requests?page=10001", teacher).andExpect(status().isBadRequest)
        get("/api/classes/$classId/leave-requests?page=2147483647", teacher).andExpect(status().isBadRequest)
        get("/api/classes/$classId/leave-requests?status=HACKED", teacher).andExpect(status().isBadRequest)
        get("/api/classes/$classId/leave-requests?status=PENDING'%20OR%20'1'='1", teacher).andExpect(status().isBadRequest)
        get("/api/classes/$otherClassId/leave-requests", teacher).andExpect(status().isNotFound)
        get("/api/classes/abc/leave-requests", teacher).andExpect(status().isBadRequest)
        assertThat(listedRows()).isEmpty()
    }
}
