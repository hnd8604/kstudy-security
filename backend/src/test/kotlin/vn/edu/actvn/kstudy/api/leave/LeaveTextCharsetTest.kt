package vn.edu.actvn.kstudy.api.leave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.text.Normalizer

// Đầu-cuối (qua HTTP, có DB) cho ký tự điều khiển trong đơn nghỉ: NUL và ký tự vô hình bị chặn Ở BƯỚC KIỂM TRA ĐẦU VÀO (400
// VALIDATION_FAILED) chứ không lọt xuống Postgres (khi đó SQLState 22021 làm giao dịch lỗi, mất audit), còn văn bản hợp lệ nhiều dòng,
// tiếng Việt (dựng sẵn và tổ hợp) và emoji được lưu và trả lại NGUYÊN VĂN.
class LeaveTextCharsetTest : LeaveAttackTestBase() {

    private fun day(n: Long = 1) = java.time.LocalDate.now(clock).plusDays(n).toString()

    @Test
    fun `ly do co NUL hoac ky tu dieu khien bi 400 VALIDATION_FAILED, khong tao don, khong ghi tep, khong ghi audit`() {
        // Cc (NUL, BEL, ESC, NEL, tab dọc), bidi (U+202E) và U+2028. KHÔNG gồm U+200B/ZWJ/U+00AD: các ký tự này hợp lệ ở trường nhiều dòng (S8)
        val badReasons = listOf("Em ốm\u0000", "\u0000", "Em ốm\u0007", "Em\u001B[2Jốm", "Em ốm\u2028", "\u202Eốm em", "Em ốm\u0085", "Em ốm\u000B", "Em ốm\u2067")
        badReasons.forEachIndexed { i, bad ->
            submit(classId, mapOf("reason" to bad, "leaveDate" to day(i + 1L)), student, file("a.png", png))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fields.reason").exists())
        }
        assertThat(count("SELECT count(*) FROM leave_requests")).isZero()
        assertThat(count("SELECT count(*) FROM leave_request_attachments")).isZero()
        assertThat(filesOnDisk()).isEmpty()
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'LEAVE_REQUESTED'")).isZero()
        // Sau toàn bộ chuỗi tấn công, gửi đơn bình thường vẫn được (không bị khóa/hỏng trạng thái)
        submit(classId, mapOf("reason" to reason, "leaveDate" to day()), student).andExpect(status().isCreated)
    }

    @Test
    fun `ghi chu duyet va tu choi co NUL bi 400, don van cho duyet, ghi chu hop le nhieu dong duoc luu nguyen van`() {
        val id = createRequest(student, session(openSession()))
        listOf("approve", "reject").forEach { action ->
            post("/api/leave-requests/$id/$action", mapOf("note" to "ghi chú\u0000xấu"), teacher)
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
            post("/api/leave-requests/$id/$action", mapOf("note" to "ghi chú\u202Eđảo chiều"), teacher).andExpect(status().isBadRequest)
        }
        assertThat(requestStatus(id)).isEqualTo("PENDING")
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action IN ('LEAVE_APPROVED','LEAVE_REJECTED')")).isZero()

        val note = "Đã xem giấy khám.\r\nChấp nhận:\tcó mặt bù tuần sau 👍"
        val shown = post("/api/leave-requests/$id/reject", mapOf("note" to note), teacher).andExpect(status().isOk).bodyMap()
        assertThat(shown["reviewNote"]).isEqualTo(note)
        assertThat(jdbc.queryForObject("SELECT review_note_enc FROM leave_requests WHERE id = ?", String::class.java, id)).startsWith("v1:").doesNotContain("giấy khám")
    }

    @Test
    fun `van ban nhieu dong, tieng Viet dung san va to hop, emoji duoc luu va tra lai nguyen van`() {
        val nfc = "Em bị ốm, đau đầu, sốt cao ạ.\nXin phép nghỉ học ở Đại học Kỹ thuật Mật mã 😷🙏"
        val nfd = Normalizer.normalize(nfc, Normalizer.Form.NFD)
        val multiline = "Dòng 1\r\nDòng 2\tcó tab\n\nDòng 4 cuối"
        listOf(nfc, nfd, multiline).forEachIndexed { i, text ->
            val id = createRequest(student, mapOf("reason" to text, "leaveDate" to day(i + 1L)))
            // Trong DB chỉ có bản mã hóa (AES-GCM), không có bản rõ
            assertThat(jdbc.queryForObject("SELECT reason_enc FROM leave_requests WHERE id = ?", String::class.java, id)).describedAs("trong DB #$i").startsWith("v1:").doesNotContain("Dòng", "ốm")
            val shown = get("/api/leave-requests/$id", student).andExpect(status().isOk).bodyMap()
            assertThat(shown["reason"]).describedAs("trả lại #$i").isEqualTo(text)
        }
    }

    // S8: trước đây chặn MỌI ký tự định dạng (Cf) nên emoji ghép bằng ZWJ (👨‍👩‍👧) và U+00AD/U+200B dán từ Word/Zalo bị từ chối oan bằng 400.
    // Nay chỉ chặn Cc, bidi và U+2028/2029: các ký tự đó được lưu và trả lại NGUYÊN VĂN.
    @Test
    fun `emoji ghep bang ZWJ va ky tu vo hinh dan tu Word hay Zalo duoc luu va tra lai nguyen van`() {
        val texts = listOf("Cả nhà 👨\u200D👩\u200D👧 đều ốm", "Em đau\u00ADđầu\u200Bquá", "Bác sĩ 👩\u200D⚕️ dặn nghỉ")
        texts.forEachIndexed { i, text ->
            val id = createRequest(student, mapOf("reason" to text, "leaveDate" to day(i + 1L)))
            assertThat(get("/api/leave-requests/$id", student).andExpect(status().isOk).bodyMap()["reason"]).describedAs("#$i").isEqualTo(text)
        }
    }

    // S8, "đúng trường": cùng một ký tự bị chặn hay không PHỤ THUỘC loại trường. Trường MỘT dòng (tên lớp: qua HTTP thật, lớp DTO + @Valid thật) chặn mọi
    // ký tự định dạng, bidi, U+2028/2029 và surrogate lẻ; trường NHIỀU dòng (lý do nghỉ) chỉ chặn Cc, bidi, U+2028/2029. Hai bên kiểm cùng bộ ký tự.
    @Test
    fun `cung mot ky tu - bi chan o ten lop (mot dong), nhung emoji ZWJ va ZWSP van duoc o ly do nghi (nhieu dong), bidi va U+2028 bi chan o ca hai`() {
        fun createClass(name: String) = post("/api/admin/classes", mapOf("name" to name, "academicYear" to "2026-2027", "teacherId" to teacherId, "schedule" to "Thứ 2 (07:30-09:00)"), admin)
        val bothReject = listOf("\u202Eabc" to "RLO", "a\u2066b" to "LRI", "a\u2067b" to "RLI", "a\u2068b" to "FSI", "a\u2069b" to "PDI", "a\u2028b" to "U+2028", "a\u2029b" to "U+2029",
            // U7 (bước 10): U+FEFF (BOM / zero-width no-break space) ẩn được ở giữa chuỗi nên cũng bị chặn ở trường nhiều dòng
            "a\uFEFFb" to "BOM")
        bothReject.forEachIndexed { i, (text, _) ->
            createClass("Lớp $text").andExpect(status().isBadRequest).andExpect(jsonPath("$.fields.name").exists())
            submit(classId, mapOf("reason" to "Em ốm $text", "leaveDate" to day(i + 1L)), student)
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.fields.reason").exists())
        }
        val onlySingleLineRejects = listOf("👨\u200D👩\u200D👧" to "ZWJ", "a\u200Bb" to "ZWSP", "dài\u00ADdòng" to "soft hyphen")
        onlySingleLineRejects.forEachIndexed { i, (text, label) ->
            createClass("Lớp $text").andExpect(status().isBadRequest).andExpect(jsonPath("$.fields.name").exists())
            val id = createRequest(student, mapOf("reason" to "Em ốm $text", "leaveDate" to day(i + 10L)))
            assertThat(get("/api/leave-requests/$id", student).andExpect(status().isOk).bodyMap()["reason"]).describedAs(label).isEqualTo("Em ốm $text")
        }
        assertThat(count("SELECT count(*) FROM classes WHERE name LIKE 'Lớp %'")).isZero()
    }

    // Surrogate lẻ (nửa cặp UTF-16 hỏng) KHÔNG thể mã hóa thành UTF-8. Ở trường một dòng bị chặn bằng 400 (xem TextPatternsTest). Ở trường nhiều dòng,
    // regex cho qua (chỉ chặn Cc/bidi/U+2028-9), nên điều cần bảo đảm là: KHÔNG gây 5xx, KHÔNG làm vỡ giao dịch (409) và không để lại đơn hỏng.
    @Test
    fun `surrogate le trong ly do nghi khong gay 5xx hay 409, hoac bi tu choi 400 hoac duoc luu doc lai duoc`() {
        listOf("Em ốm \uD800", "\uDC00 Em ốm", "Em \uD83D ốm").forEachIndexed { i, text ->
            val r = submit(classId, mapOf("reason" to text, "leaveDate" to day(i + 1L)), student).reply()
            assertThat(r.status).describedAs("surrogate lẻ #$i: $r").isIn(201, 400)
            if (r.status == 201) {
                val id = com.jayway.jsonpath.JsonPath.read<Int>(r.body, "$.id")
                assertThat(get("/api/leave-requests/$id", student).reply().status).isEqualTo(200)
            }
        }
        // Sau chuỗi trên, gửi đơn bình thường vẫn được
        submit(classId, mapOf("reason" to reason, "leaveDate" to day(20)), student).andExpect(status().isCreated)
    }
}
