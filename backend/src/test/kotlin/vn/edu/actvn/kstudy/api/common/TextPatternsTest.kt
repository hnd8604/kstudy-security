package vn.edu.actvn.kstudy.api.common

import jakarta.validation.Validation
import jakarta.validation.Validator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.type.filter.RegexPatternTypeFilter
import vn.edu.actvn.kstudy.api.leave.dto.CreateLeaveRequest
import vn.edu.actvn.kstudy.api.leave.dto.ReviewRequest
import vn.edu.actvn.kstudy.api.auth.dto.LoginRequest
import vn.edu.actvn.kstudy.api.classroom.dto.CreateClassRequest
import java.util.regex.Pattern

// Ký tự nguy hiểm bị chặn bằng @Pattern(TextPatterns.*) trên DTO (NUL làm Postgres từ chối tham số, xuống dòng chèn vào log/header,
// U+202E đảo chiều chữ để giả tên). Trường MỘT dòng chặn Cc + MỌI Cf + surrogate lẻ + U+2028/2029; trường NHIỀU dòng chỉ chặn Cc (trừ \n \r \t) +
// bidi (U+202A–202E, U+2066–2069) + U+2028/2029 (S8: không chặn mọi Cf để emoji ghép ZWJ, U+00AD, U+200B dán từ Word/Zalo qua được).
// Test này kiểm cả hai phía: chặn đúng, và KHÔNG chặn nhầm chữ hợp lệ. Thuần đơn vị: dùng Bean Validation trực tiếp, không cần DB.
class TextPatternsTest {
    private val validator: Validator = Validation.buildDefaultValidatorFactory().validator

    private fun reasonOk(value: String) = validator.validateValue(CreateLeaveRequest::class.java, "reason", value).isEmpty()
    private fun noteOk(value: String) = validator.validateValue(ReviewRequest::class.java, "note", value).isEmpty()
    private fun nameOk(value: String) = validator.validateValue(CreateClassRequest::class.java, "name", value).isEmpty()
    private fun usernameOk(value: String) = validator.validateValue(LoginRequest::class.java, "username", value).isEmpty()

    // ---------- trường nhiều dòng (lý do nghỉ, ghi chú duyệt) ----------

    @Test
    fun `truong nhieu dong cho phep xuong dong va tab, ke ca CRLF`() {
        assertThat(reasonOk("Dòng 1\nDòng 2")).isTrue()
        assertThat(reasonOk("Dòng 1\r\nDòng 2\r\n")).isTrue()
        assertThat(reasonOk("Cột 1\tCột 2")).isTrue()
        assertThat(reasonOk("a\n\n\nb\t\t\tc\r")).isTrue()
        assertThat(noteOk("Thiếu giấy khám.\nVui lòng nộp lại.\tCảm ơn")).isTrue()
    }

    @Test
    fun `tieng Viet dung san va to hop deu hop le, khong bi chan nham`() {
        val nfc = "Em bị ốm, đau đầu, sốt cao ạ. Xin phép nghỉ học ở Đại học Kỹ thuật Mật mã."
        val nfd = java.text.Normalizer.normalize(nfc, java.text.Normalizer.Form.NFD)
        assertThat(nfd).describedAs("bản tổ hợp phải khác bản dựng sẵn").isNotEqualTo(nfc)
        assertThat(nfd.any { it == '\u0323' || it == '\u0302' }).isTrue()
        assertThat(reasonOk(nfc)).isTrue()
        assertThat(reasonOk(nfd)).describedAs("dấu phụ tổ hợp (Mn) không bị coi là ký tự định dạng").isTrue()
        assertThat(nameOk(nfc.take(100))).isTrue()
        assertThat(nameOk(nfd.take(100))).isTrue()
    }

    @Test
    fun `emoji don, bien the mau da, co, phim so va chu nuoc ngoai hop le`() {
        listOf(
            "Em ốm 😷", "Hôm nay mệt 🤒🤕", "Cảm ơn thầy 🙏",
            "👍🏽",               // emoji + chỉ định màu da (Sk)
            "❤️",                 // dấu biến thể hiển thị emoji U+FE0F (Mn)
            "🇻🇳",                // cờ = hai ký tự chỉ vùng (So)
            "1️⃣",                // phím số: U+20E3 (Me) + U+FE0F
            "日本語 한국어 العربية ไทย",
        ).forEach { assertThat(reasonOk(it)).describedAs("hợp lệ: $it").isTrue() }
        assertThat(nameOk("Lớp AT18A 🎓")).isTrue()
    }

    // S8: trước đây \p{Cf} bị chặn ở cả trường nhiều dòng nên emoji ghép bằng ZWJ (👨‍👩‍👧, 🏳️‍🌈, 👩‍⚕️) và U+00AD/U+200B dán từ Word/Zalo bị từ chối oan.
    // Nay trường nhiều dòng cho qua chúng (chỉ chặn Cc, bidi, U+2028/2029). Trường MỘT dòng vẫn chặn mọi Cf (tên người không cần ZWJ).
    @Test
    fun `truong nhieu dong cho phep emoji ghep ZWJ, soft hyphen, ZWSP, ZWNJ dan tu Word hay Zalo`() {
        listOf("👨\u200D👩\u200D👧", "🏳️\u200D🌈", "👩\u200D⚕️", "a\u200Cb", "dài\u00ADdòng", "a\u200Bb", "a\u2060b").forEach {
            assertThat(reasonOk(it)).describedAs("hợp lệ ở trường nhiều dòng: ${it.codePoints().toArray().joinToString { c -> "U+%04X".format(c) }}").isTrue()
            assertThat(noteOk(it)).isTrue()
        }
    }

    @Test
    fun `truong mot dong van chan emoji ghep ZWJ va moi ky tu dinh dang Cf`() {
        listOf("👨\u200D👩", "a\u200Cb", "a\u00ADb", "a\u200Bb", "a\u2060b").forEach { assertThat(nameOk(it)).describedAs(it).isFalse() }
    }

    @Test
    fun `ky tu dieu khien, bidi va U+2028-2029 bi chan o truong nhieu dong`() {
        val bad = listOf(
            "\u0000" to "NUL", "a\u0000b" to "NUL giữa chuỗi", "\u0007" to "BEL", "\u001B[31m" to "ESC", "\u007F" to "DEL",
            "\u0085" to "NEL", "\u000B" to "tab dọc", "\u000C" to "sang trang", "\u0008" to "backspace", "\u009B" to "CSI C1",
            "\u202E" to "RLO đảo chiều", "\u202A" to "LRE", "\u202B" to "RLE", "\u202C" to "PDF", "\u202D" to "LRO",
            "\u2066" to "LRI", "\u2067" to "RLI", "\u2068" to "FSI", "\u2069" to "PDI", "\u2028" to "LINE SEPARATOR", "\u2029" to "PARAGRAPH SEPARATOR",
        )
        bad.forEach { (value, label) ->
            assertThat(reasonOk("Em xin nghỉ$value")).describedAs("reason + $label").isFalse()
            assertThat(reasonOk(value)).describedAs("reason = $label").isFalse()
            assertThat(noteOk("Đã duyệt$value")).describedAs("note + $label").isFalse()
        }
        // Chỉ cần MỘT ký tự xấu giữa văn bản dài hợp lệ
        assertThat(reasonOk("Dòng hợp lệ\n".repeat(50) + "\u0000" + "Dòng hợp lệ\n".repeat(50))).isFalse()
    }

    // ---------- trường một dòng (tên, tên đăng nhập, tên lớp...) ----------

    @Test
    fun `truong mot dong chan ca xuong dong va tab, nhung giu tieng Viet va emoji`() {
        listOf("a\nb", "a\rb", "a\tb", "a\r\nX-Injected: 1", "\n", "a\u0000b", "a\u200Bb", "\u202Eabc").forEach {
            assertThat(nameOk(it)).describedAs("tên lớp ${it.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")}").isFalse()
            assertThat(usernameOk(it)).isFalse()
        }
        listOf("Nguyễn Văn Á", "Trần Thị Bích Ngọc 🎓", "O\u0302 to\u0301").forEach {
            assertThat(nameOk(it)).describedAs(it).isTrue()
            assertThat(usernameOk(it)).describedAs(it).isTrue()
        }
    }

    // S8: Cc/Cf không gồm U+2028 (LINE SEPARATOR) và U+2029 (PARAGRAPH SEPARATOR) (loại Zl/Zp), nhưng nhiều bộ đọc dòng coi chúng là xuống dòng,
    // nên chặn riêng ở cả trường một dòng lẫn nhiều dòng. Surrogate lẻ (nửa cặp UTF-16 hỏng, không mã hóa được thành UTF-8) bị chặn ở trường một dòng.
    @Test
    fun `U+2028, U+2029 va surrogate le bi chan o truong mot dong, cap surrogate hop le van qua`() {
        listOf("a\u2028b", "a\u2029b", "a\uD800b", "a\uDC00b", "abc\uD83D").forEach { assertThat(nameOk(it)).describedAs(it.codePoints().toArray().joinToString { c -> "U+%04X".format(c) }).isFalse() }
        assertThat(nameOk("Lớp 🎓 K18")).isTrue() // cặp surrogate hợp lệ (emoji) vẫn qua
        assertThat(reasonOk("a\u2028b")).isFalse()
        assertThat(reasonOk("a\u2029b")).isFalse()
    }

    // Email không dùng TextPatterns mà dùng @Email (+ @Size). Ký tự ĐIỀU KHIỂN (Cc: NUL, xuống dòng, chèn header) phải bị từ chối.
    private fun emailOk(v: String) = validator.validateValue(vn.edu.actvn.kstudy.api.user.dto.UpdateProfileRequest::class.java, "email", v).isEmpty()

    @Test
    fun `email co ky tu dieu khien bi tu choi, email binh thuong hop le`() {
        listOf("a\u0000b@example.com", "ab@exa\u0000mple.com", "a\nb@example.com", "ab@example.com\r\nBcc: x@y.z", "ab@example.com\u0000", "a\tb@example.com")
            .forEach { assertThat(emailOk(it)).describedAs("email ${it.replace("\u0000", "<NUL>").replace("\n", "<LF>")}").isFalse() }
        assertThat(emailOk("sinh.vien+tag@example.com")).isTrue()
    }

    // PHÁT HIỆN (Low): @Email của Hibernate Validator chấp nhận ký tự định dạng vô hình (Cf) trong email, ví dụ "ab\u200B@example.com"
    // (ZWSP ở phần tên). Email là dữ liệu nhạy cảm tra cứu bằng blind index (HMAC): hai email trông GIỐNG HỆT nhưng khác byte là hai tài
    // khoản khác nhau, nên có thể dùng để giả email của người khác trong giao diện. Hiện chưa có chức năng gửi thư/đăng nhập bằng email nên
    // mức Low. Sửa: thêm @Pattern(regexp = TextPatterns.SINGLE_LINE) vào UpdateProfileRequest.email và CreateUserRequest.email.
    // Đã sửa: thêm @Pattern(SINGLE_LINE) cho email ở UpdateProfileRequest và CreateUserRequest (trước đây test này bị @Disabled vì @Email nhận ký tự Cf)
    private fun createEmailOk(v: String) = validator.validateValue(vn.edu.actvn.kstudy.api.user.dto.CreateUserRequest::class.java, "email", v).isEmpty()

    @Test
    fun `email co ky tu vo hinh (Cf) bi tu choi o ca hai DTO, email binh thuong van hop le`() {
        listOf("ab\u200B@example.com", "ab@exa\u200Bmple.com", "ab@example.com\u202E", "\u202Eab@example.com", "a\u2060b@example.com")
            .forEach {
                val label = "email vô hình ${it.length} ký tự: ${it.codePoints().toArray().joinToString { c -> "U+%04X".format(c) }}"
                assertThat(emailOk(it)).describedAs("UpdateProfileRequest, $label").isFalse()
                assertThat(createEmailOk(it)).describedAs("CreateUserRequest, $label").isFalse()
            }
        assertThat(emailOk("sinh.vien+tag@example.com")).isTrue()
        assertThat(createEmailOk("sinh.vien+tag@example.com")).isTrue()
    }

    // ---------- T6: S8 chưa kín (bước 8) ----------

    private fun hex(s: String) = s.codePoints().toArray().joinToString { c -> "U+%04X".format(c) }

    @Test
    fun `truong nhieu dong chan them surrogate le, ky tu tag U+E0000-E007F va LRM RLM ALM`() {
        listOf(
            "a\uD800b", "a\uDC00b", "abc\uD83D",                       // surrogate lẻ (Cs)
            "a\uDB40\uDC01b", "a\uDB40\uDC41b", "\uDB40\uDC7Fx",      // tag U+E0001, U+E0041, U+E007F ("ASCII smuggling")
            "a\u200Eb", "a\u200Fb", "a\u061Cb",                        // LRM, RLM, ALM: đảo chiều ngầm
        ).forEach {
            assertThat(reasonOk(it)).describedAs("reason: ${hex(it)}").isFalse()
            assertThat(noteOk(it)).describedAs("note: ${hex(it)}").isFalse()
        }
    }

    @Test
    fun `truong mot dong chan them ky tu trong khong hien thi (filler, braille trong, CGJ, variation selector)`() {
        listOf(
            "ab\u3164", "\u3164ab", "a\u115Fb", "a\u1160b", "a\uFFA0b", "a\u2800b", "a\u034Fb",   // Hangul filler, braille blank, CGJ
            "a\uFE00b", "a\uFE0Fb", "a\uFE0Eb",                                                        // variation selector U+FE00..FE0F
            "a\uDB40\uDD00b", "a\uDB40\uDDEFb",                                                       // variation selector bổ sung U+E0100..E01EF
        ).forEach {
            assertThat(nameOk(it)).describedAs("tên lớp: ${hex(it)}").isFalse()
            assertThat(usernameOk(it)).describedAs("tên đăng nhập: ${hex(it)}").isFalse()
        }
        // Vẫn hợp lệ: tiếng Việt dựng sẵn/tổ hợp, emoji đơn, chữ Hàn có nghĩa
        listOf("Nguyễn Văn Á", "O\u0302 to\u0301", "Lớp 🎓", "한국어").forEach { assertThat(nameOk(it)).describedAs(it).isTrue() }
    }

    @Test
    fun `chuoi rong sau khi bo khoang trang va ky tu vo hinh bi tu choi (ca hai loai truong), emoji ZWJ va tieng Viet van qua`() {
        listOf(
            "\u200B", "\u200B\u200B\u200B", "\u00AD", "\uFEFF", "\u2060", "\u200D", " \u200B ", "\n\u200B\n",       // chỉ ký tự vô hình (ZWSP, SHY, BOM, WJ, ZWJ)
            "\u00A0", "\u3000", "\u2007\u202F", "\u2800", "\u0301",                                              // NBSP, khoảng CJK, braille trống, dấu tổ hợp trơ trọi
        ).forEach {
            assertThat(reasonOk(it)).describedAs("reason rỗng-về-mặt-hiển-thị: ${hex(it)}").isFalse()
            assertThat(noteOk(it)).describedAs("note: ${hex(it)}").isFalse()
        }
        listOf("\u00A0", "\u3000", "\u2007\u202F").forEach { assertThat(nameOk(it)).describedAs("tên lớp: ${hex(it)}").isFalse() }
        // Có ít nhất một ký tự nhìn thấy được thì hợp lệ
        listOf("👨\u200D👩\u200D👧", "a\u200B", "\u200Bb", "Dòng 1\n\nDòng 2", "Em ốm 🤒", "O\u0302").forEach { assertThat(reasonOk(it)).describedAs(hex(it)).isTrue() }
        // Chuỗi rỗng và toàn khoảng trắng thường vẫn do @NotBlank / trường tùy chọn xử lý như trước (ghi chú duyệt có thể để trống)
        assertThat(noteOk("")).isTrue()
        assertThat(reasonOk("")).describedAs("@NotBlank chặn").isFalse()
        assertThat(reasonOk("   ")).describedAs("@NotBlank chặn").isFalse()
    }

    // ---------- U7 (bước 10): các dải còn lọt ở bước 9 ----------

    // Trường MỘT dòng: bộ chọn biến thể Mông Cổ U+180B-180F, nguyên âm Khmer vô hình U+17B4/17B5 (đều là dấu tổ hợp Mn/Cf trơ trọi, chiếm chỗ mà không hiện gì),
    // ký tự dùng riêng (Co: U+E000-F8FF và hai mặt phẳng dùng riêng) và ký tự không dùng (noncharacter: U+FDD0-FDEF, U+FFFE/FFFF và cuối mỗi mặt phẳng).
    @Test
    fun `truong mot dong chan them selector Mong Co, nguyen am Khmer vo hinh, ky tu dung rieng va noncharacter`() {
        listOf(
            "a\u180Bb", "a\u180Cb", "a\u180Db", "a\u180Eb", "a\u180Fb",              // U+180B..180F
            "a\u17B4b", "a\u17B5b",                                                   // Khmer inherent vowel
            "a\uE000b", "a\uF8FFb", "a\uE123b", "a\uDB80\uDC00b", "a\uDBFF\uDFFDb",   // Co: BMP và mặt phẳng 15/16 (U+F0000, U+10FFFD)
            "a\uFDD0b", "a\uFDEFb", "a\uFFFEb", "a\uFFFFb",                          // noncharacter trong BMP
            "a\uD83F\uDFFEb", "a\uD83F\uDFFFb", "a\uDBFF\uDFFFb",                  // noncharacter cuối mặt phẳng 1 và 16 (U+1FFFE, U+1FFFF, U+10FFFF)
        ).forEach {
            assertThat(nameOk(it)).describedAs("tên lớp: ${hex(it)}").isFalse()
            assertThat(usernameOk(it)).describedAs("tên đăng nhập: ${hex(it)}").isFalse()
        }
        // Chữ thật của các văn tự này (không chứa ký tự bị chặn) và tiếng Việt vẫn hợp lệ
        listOf("Nguyễn Văn Á", "ខ្មែរ", "한국어", "日本語", "Lớp 🎓").forEach { assertThat(nameOk(it)).describedAs(it).isTrue() }
    }

    // Trường NHIỀU dòng: U+2061-2064 (toán tử ẩn: function application, invisible times/separator/plus), U+FFF9-FFFB (ký tự chú thích xen dòng) và U+FEFF (BOM / ZWNBSP).
    // Các Cf thường gặp khi dán văn bản (U+00AD, U+200B, U+200D) và U+2060 vẫn được phép.
    @Test
    fun `truong nhieu dong chan them toan tu an U+2061-2064, chu thich xen dong U+FFF9-FFFB va BOM U+FEFF`() {
        listOf("a\u2061b", "a\u2062b", "a\u2063b", "a\u2064b", "a\uFFF9b", "a\uFFFAb", "a\uFFFBb", "a\uFEFFb", "\uFEFFEm xin nghỉ").forEach {
            assertThat(reasonOk(it)).describedAs("reason: ${hex(it)}").isFalse()
            assertThat(noteOk(it)).describedAs("note: ${hex(it)}").isFalse()
        }
        listOf("👨\u200D👩\u200D👧", "dài\u00ADdòng", "a\u200Bb", "a\u2060b", "Em xin nghỉ\nCảm ơn").forEach {
            assertThat(reasonOk(it)).describedAs("vẫn hợp lệ: ${hex(it)}").isTrue()
        }
    }

    // ---------- cấu trúc: MỌI DTO yêu cầu đều phải chặn ký tự điều khiển ở mọi trường chuỗi ----------

    // Quét mọi lớp *Request trong package ...dto: mỗi trường kiểu String (trừ mật khẩu, được chấp nhận mọi ký tự và chỉ đưa vào bcrypt)
    // phải từ chối chuỗi có NUL và chuỗi có ký tự vô hình. Thêm DTO/trường mới mà quên @Pattern thì test này đỏ (đã gặp: NUL lọt
    // xuống Postgres rồi trả 409 và mất audit).
    @Test
    fun `moi truong chuoi cua moi DTO yeu cau tu choi NUL va ky tu vo hinh, tru mat khau`() {
        val scanner = object : ClassPathScanningCandidateComponentProvider(false) {
            override fun isCandidateComponent(beanDefinition: org.springframework.beans.factory.annotation.AnnotatedBeanDefinition) = true
        }
        scanner.addIncludeFilter(RegexPatternTypeFilter(Pattern.compile(".*\\.dto\\.[A-Za-z]*Request")))
        val classes = scanner.findCandidateComponents("vn.edu.actvn.kstudy.api").map { Class.forName((it as BeanDefinition).beanClassName) }
        assertThat(classes.map { it.simpleName }).describedAs("phải quét được các DTO yêu cầu")
            .contains("LoginRequest", "RegisterRequest", "CreateLeaveRequest", "ReviewRequest", "CreateClassRequest", "CheckInRequest", "AdjustRecordRequest")
        assertThat(classes.size).isGreaterThanOrEqualTo(12)

        val passwordFields = setOf("password", "currentPassword", "newPassword")
        val unprotected = mutableListOf<String>()
        var checkedFields = 0
        for (type in classes) {
            for (field in type.declaredFields.filter { it.type == String::class.java && it.name !in passwordFields && !it.isSynthetic }) {
                checkedFields++
                // Trường nhiều dòng (MULTI_LINE) cố ý nhận ZWSP (S8) nhưng vẫn phải chặn NUL và RLO; trường một dòng chặn cả ba
                val multiLine = field.getAnnotationsByType(jakarta.validation.constraints.Pattern::class.java).any { it.regexp == TextPatterns.MULTI_LINE }
                val probes = if (multiLine) listOf("NUL" to "ab\u0000cd", "RLO" to "ab\u202Ecd")
                else listOf("NUL" to "ab\u0000cd", "ZWSP" to "ab\u200Bcd", "RLO" to "ab\u202Ecd")
                for ((label, value) in probes) {
                    if (validator.validateValue(type, field.name, value).isEmpty()) unprotected += "${type.simpleName}.${field.name} chấp nhận $label"
                }
            }
        }
        assertThat(checkedFields).describedAs("số trường chuỗi đã kiểm").isGreaterThanOrEqualTo(15)
        assertThat(unprotected).describedAs("trường chuỗi không chặn ký tự điều khiển/vô hình").isEmpty()
    }
}
