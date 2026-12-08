package vn.edu.actvn.kstudy.util

import vn.edu.actvn.kstudy.data.model.Student
import java.text.Normalizer
import java.util.Locale

// Bí danh hóa học sinh cho trợ lý AI: họ tên và mã sinh viên không bao giờ rời máy tới server/Gemini.
// Mỗi học sinh nhận một bí danh ổn định SV01, SV02... trong suốt một cuộc hội thoại (bảng ánh xạ nằm trong
// AiChatViewModel cùng cache dữ liệu). Văn bản gửi đi dùng bí danh; câu trả lời hiển thị thay bí danh về "Họ tên (MÃ)".
// Không phụ thuộc Android để test được.
class AiAliases {

    private val aliasByStudentId = HashMap<String, String>()
    private val studentByAlias = LinkedHashMap<String, Student>()

    // Cấp (hoặc trả lại) bí danh của một học sinh
    fun aliasOf(student: Student): String = aliasByStudentId.getOrPut(student.id) {
        val alias = format(studentByAlias.size + 1)
        studentByAlias[alias] = student
        alias
    }

    val isEmpty: Boolean get() = studentByAlias.isEmpty()

    // Cấp bí danh cho MỌI sinh viên có trong dữ liệu (không chỉ nhóm nguy cơ) trước khi dựng văn bản gửi đi,
    // để hide() biết hết tên/mã cần che dù văn bản không nhắc tới người đó.
    fun registerAll(students: Iterable<Student>) {
        for (student in students) aliasOf(student)
    }

    // Câu hỏi người dùng gõ: đổi sang bí danh các cách gọi sinh viên đã biết, KHÔNG phân biệt hoa/thường và dấu:
    //  - họ tên đầy đủ, mã sinh viên;
    //  - họ đệm + tên (hai từ cuối) và tên riêng (từ cuối, >= 2 ký tự) khi cách gọi đó chỉ thuộc MỘT sinh viên
    //    ("bạn An", "Văn An"); tên trùng ở hai sinh viên thì không đổi tên riêng (chỉ họ tên đầy đủ).
    // Khớp nguyên từ, một lượt duy nhất (không đổi lại chuỗi đã đổi). Mức "cố gắng": biệt danh hay gõ sai vẫn lọt.
    fun hide(text: String): String {
        if (studentByAlias.isEmpty()) return text
        val lookup = lookupTable()
        if (lookup.isEmpty()) return text
        val alternatives = lookup.keys
            .sortedWith(compareByDescending<String> { it.count { c -> c == ' ' } }.thenByDescending { it.length })
            .joinToString("|") { key -> key.split(' ').joinToString("\\s+") { Regex.escape(it) } }
        val pattern = Regex("(?<![\\p{L}\\p{N}])($alternatives)(?![\\p{L}\\p{N}])")

        val source = normalize(text)
        val folded = StringBuilder()
        val origin = ArrayList<Int>() // chỉ số ký tự của source ứng với từng ký tự đã gấp
        for (i in source.indices) {
            for (c in fold(source[i])) {
                folded.append(c)
                origin.add(i)
            }
        }
        val out = StringBuilder()
        var last = 0
        for (match in pattern.findAll(folded)) {
            val alias = lookup[match.value.replace(WHITESPACE, " ")] ?: continue
            val start = origin[match.range.first]
            val end = origin[match.range.last] + 1
            if (start < last) continue
            out.append(source, last, start).append(alias)
            last = end
        }
        out.append(source, last, source.length)
        return out.toString()
    }

    // Khóa đã gấp (bỏ dấu, chữ thường) -> bí danh
    private fun lookupTable(): Map<String, String> {
        val table = LinkedHashMap<String, String>()
        // Họ tên đầy đủ và mã: trùng thì bản đầu giữ bí danh (vẫn che được, chỉ có thể nhầm người)
        for ((alias, student) in studentByAlias) {
            for (token in listOf(student.name, student.studentCode)) {
                val key = foldWords(token)
                if (key.length >= MIN_TOKEN) table.putIfAbsent(key, alias)
            }
        }
        // Hai từ cuối và từ cuối của họ tên: chỉ nhận khi đúng một sinh viên có cách gọi đó
        val partial = HashMap<String, MutableSet<String>>()
        for ((alias, student) in studentByAlias) {
            val words = foldWords(student.name).split(' ').filter { it.isNotEmpty() }
            if (words.size >= 3) partial.getOrPut(words.takeLast(2).joinToString(" ")) { HashSet() }.add(alias)
            if (words.size >= 2 && words.last().length >= MIN_TOKEN) partial.getOrPut(words.last()) { HashSet() }.add(alias)
        }
        for ((key, owners) in partial) {
            if (owners.size == 1 && key !in table) table[key] = owners.first()
        }
        return table
    }

    private fun foldWords(text: String): String =
        normalize(text).map { fold(it) }.joinToString("").replace(WHITESPACE, " ").trim()

    // Bỏ dấu: NFD rồi bỏ dấu kết hợp (\p{Mn}); đ -> d; chữ thường
    private fun fold(c: Char): String {
        if (c == 'đ' || c == 'Đ') return "d"
        val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD).filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
        return base.lowercase(Locale.ROOT)
    }

    // Câu trả lời của AI: bí danh -> "Họ tên (MÃ)". Bí danh lạ (không do app cấp) giữ nguyên.
    fun restore(text: String): String {
        if (studentByAlias.isEmpty()) return text
        return ALIAS.replace(text) { match ->
            val student = studentByAlias[match.value.uppercase()] ?: return@replace match.value
            if (student.studentCode.isBlank()) student.name else "${student.name} (${student.studentCode})"
        }
    }

    private fun format(number: Int) = "SV" + number.toString().padStart(2, '0')

    private fun normalize(text: String) = Normalizer.normalize(text.trim(), Normalizer.Form.NFC)

    private companion object {
        const val MIN_TOKEN = 2
        val WHITESPACE = Regex("\\s+")
        val ALIAS = Regex("(?<![A-Za-z0-9])SV\\d{2,}(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    }
}
