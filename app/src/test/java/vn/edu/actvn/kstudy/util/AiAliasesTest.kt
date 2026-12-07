package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.edu.actvn.kstudy.data.model.Student

class AiAliasesTest {

    private val an = Student(id = "1", name = "Nguyễn Văn An", studentCode = "AT180101")
    private val binh = Student(id = "2", name = "Trần Thị Bình", studentCode = "AT180102")

    @Test
    fun aliasOf_isStablePerStudentAndNumberedInOrder() {
        val aliases = AiAliases()

        assertEquals("SV01", aliases.aliasOf(an))
        assertEquals("SV02", aliases.aliasOf(binh))
        assertEquals("the same student keeps the alias", "SV01", aliases.aliasOf(an.copy(name = "Tên khác")))
    }

    @Test
    fun restore_putsTheNameAndCodeBack() {
        val aliases = AiAliases().also { it.aliasOf(an); it.aliasOf(binh) }

        assertEquals(
            "Nguyễn Văn An (AT180101) vắng nhiều hơn Trần Thị Bình (AT180102).",
            aliases.restore("SV01 vắng nhiều hơn SV02.")
        )
    }

    @Test
    fun restore_leavesUnknownAliasesAndLongerNumbersAlone() {
        val aliases = AiAliases().also { it.aliasOf(an) }

        assertEquals("SV09 và SV011 không có", aliases.restore("SV09 và SV011 không có"))
        assertEquals("ASV01B", aliases.restore("ASV01B"))
    }

    @Test
    fun restore_withoutACode_showsOnlyTheName() {
        val aliases = AiAliases().also { it.aliasOf(an.copy(studentCode = "")) }

        assertEquals("Nguyễn Văn An vắng", aliases.restore("SV01 vắng"))
    }

    @Test
    fun hide_replacesExactNamesAndCodesIgnoringCase() {
        val aliases = AiAliases().also { it.aliasOf(an); it.aliasOf(binh) }

        val hidden = aliases.hide("nguyễn văn an và at180102 vắng mấy buổi?")

        assertEquals("SV01 và SV02 vắng mấy buổi?", hidden)
        assertFalse(hidden.contains("an", ignoreCase = false) && hidden.contains("Nguyễn", ignoreCase = true))
    }

    @Test
    fun hide_doesNotTouchPartsOfOtherWords() {
        val aliases = AiAliases().also { it.aliasOf(Student(id = "1", name = "An", studentCode = "A1")) }

        // "An" nằm trong "Ngân hàng" và "A1" nằm trong "A12": không phải khớp nguyên từ
        assertEquals("Ngân hàng A12", aliases.hide("Ngân hàng A12"))
        assertEquals("SV01 vắng", aliases.hide("An vắng"))
    }

    @Test
    fun hide_isASinglePass_soAnAliasIsNeverRewrittenAgain() {
        val aliases = AiAliases().also {
            it.aliasOf(Student(id = "1", name = "SV02", studentCode = "X1"))
            it.aliasOf(Student(id = "2", name = "Bình", studentCode = "X2"))
        }

        assertEquals("SV01", aliases.hide("SV02"))
    }

    @Test
    fun hide_matchesNameInDecomposedUnicode() {
        val aliases = AiAliases().also { it.aliasOf(an) }
        val decomposed = java.text.Normalizer.normalize("Nguyễn Văn An", java.text.Normalizer.Form.NFD)

        assertTrue(aliases.hide("hỏi về $decomposed").contains("SV01"))
    }

    @Test
    fun hide_withNoStudents_returnsTheTextUnchanged() {
        assertEquals("Ai vắng nhiều nhất?", AiAliases().hide("Ai vắng nhiều nhất?"))
    }

    // --- Bỏ dấu và tên riêng ---

    @Test
    fun hide_matchesTheFirstNameAlone_whenOnlyOneStudentHasIt() {
        val aliases = AiAliases().also { it.registerAll(listOf(an, binh)) }

        assertEquals("bạn SV01 vắng mấy buổi?", aliases.hide("bạn An vắng mấy buổi?"))
        assertEquals("SV02 có đi học không", aliases.hide("bình có đi học không"))
    }

    @Test
    fun hide_matchesTheMiddleAndFirstNameTogether() {
        val aliases = AiAliases().also { it.registerAll(listOf(an, binh)) }

        assertEquals("SV01 vắng bao nhiêu?", aliases.hide("Văn An vắng bao nhiêu?"))
    }

    @Test
    fun hide_matchesTheNameWithoutAccents() {
        val aliases = AiAliases().also { it.registerAll(listOf(an, binh, Student(id = "3", name = "Đặng Thị Cúc", studentCode = "AT180103"))) }

        assertEquals("SV01 va SV03", aliases.hide("nguyen van an va dang thi cuc"))
        assertEquals("SV03 vắng", aliases.hide("DANG THI CUC vắng"))
        assertEquals("SV02", aliases.hide("Tran Thi Binh"))
    }

    @Test
    fun hide_matchesAShortFullNameEvenWhenTheLastWordIsOneLetter() {
        val aliases = AiAliases().also { it.aliasOf(Student(id = "9", name = "Nguyễn Văn A", studentCode = "B1")) }

        assertEquals("SV01 vắng", aliases.hide("nguyen van a vắng"))
        // Từ cuối chỉ 1 ký tự nên không dùng làm tên riêng: chữ "a" lẻ không bị đổi
        assertEquals("a b c", aliases.hide("a b c"))
    }

    @Test
    fun hide_doesNotReplaceAFirstNameSharedByTwoStudents() {
        val an2 = Student(id = "3", name = "Lê Hoàng An", studentCode = "AT180103")
        val aliases = AiAliases().also { it.registerAll(listOf(an, binh, an2)) }

        // "An" thuộc hai sinh viên nên không biết là ai: để nguyên; họ tên đầy đủ và hai từ cuối riêng thì vẫn đổi
        assertEquals("bạn An vắng", aliases.hide("bạn An vắng"))
        assertEquals("SV01 vắng", aliases.hide("Nguyễn Văn An vắng"))
        assertEquals("SV03 vắng", aliases.hide("Hoàng An vắng"))
    }

    @Test
    fun hide_aFirstNameThatIsAlsoAnotherStudentsFullNameKeepsThatMeaning() {
        val aliases = AiAliases().also {
            it.aliasOf(Student(id = "1", name = "An", studentCode = "X1"))
            it.aliasOf(an.copy(id = "2"))
        }

        assertEquals("SV01 vắng", aliases.hide("An vắng"))
    }

    @Test
    fun registerAll_numbersEveryStudentInOrder_andIsRepeatable() {
        val aliases = AiAliases()
        aliases.registerAll(listOf(an, binh))
        aliases.registerAll(listOf(binh, an))

        assertEquals("SV01", aliases.aliasOf(an))
        assertEquals("SV02", aliases.aliasOf(binh))
        assertEquals("Trần Thị Bình (AT180102)", aliases.restore("SV02"))
    }

    @Test
    fun hide_keepsTheRestOfTheTextUntouched() {
        val aliases = AiAliases().also { it.registerAll(listOf(an, binh)) }

        assertEquals("Thống kê tuần này: SV01 (đi muộn) so với lớp?", aliases.hide("Thống kê tuần này: Nguyễn Văn An (đi muộn) so với lớp?"))
    }
}
