package vn.edu.actvn.kstudy.util

import org.junit.Assert.assertEquals
import org.junit.Test
import vn.edu.actvn.kstudy.data.model.Student

class ImportConflictsTest {

    private fun batch(count: Int, firstLine: Int = 2) = (0 until count).map {
        ImportedStudent("u$it", "", Student(name = "Tên $it"), line = firstLine + it)
    }

    @Test
    fun describe_mapsBatchIndexToTheLineOfTheFile() {
        val lines = ImportConflicts.describe(
            mapOf("students[2].username" to "Đã tồn tại", "students[0].email" to "Trùng email"),
            batch(5, firstLine = 202)
        )

        assertEquals(
            listOf("Dòng 202 (email): Trùng email", "Dòng 204 (tên đăng nhập): Đã tồn tại"),
            lines
        )
    }

    @Test
    fun describe_limitsTheListAndCountsTheRest() {
        val fields = (0 until 15).associate { "students[$it].studentCode" to "Trùng" }

        val lines = ImportConflicts.describe(fields, batch(15))

        assertEquals(11, lines.size)
        assertEquals("và 5 lỗi khác", lines.last())
    }

    @Test
    fun describe_unknownKeysAreIgnoredAndMissingRowsGetAGenericLabel() {
        val lines = ImportConflicts.describe(mapOf("classId" to "x", "students[9].phone" to "Sai"), batch(2))

        assertEquals(listOf("Một dòng (số điện thoại): Sai"), lines)
    }
}
