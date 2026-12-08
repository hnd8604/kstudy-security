package vn.edu.actvn.kstudy.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.edu.actvn.kstudy.data.ai.AiServiceException
import vn.edu.actvn.kstudy.data.ai.AiTurn
import vn.edu.actvn.kstudy.data.model.ChatMessage
import vn.edu.actvn.kstudy.data.model.Role
import vn.edu.actvn.kstudy.testutil.FakeAiService
import vn.edu.actvn.kstudy.testutil.FakeAttendanceDataSource
import vn.edu.actvn.kstudy.testutil.MainDispatcherRule
import vn.edu.actvn.kstudy.testutil.TestData
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class AiChatViewModelTest {

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val dataSource = FakeAttendanceDataSource(listOf(TestData.sampleClass(), TestData.emptyClass()))
    private val ai = FakeAiService()
    private var clock = 1_000_000L
    private val viewModel = AiChatViewModel(dataSource, ai, today = { "Chủ Nhật, 11/10/2026" }, nowMillis = { clock })

    private val messages: List<ChatMessage> get() = viewModel.messages.value!!

    private fun startAsStudent() = viewModel.start("s3", Role.STUDENT, "Học sinh 3")

    @Test
    fun start_showsWelcomeMessageWithTheUsersName() {
        startAsStudent()

        assertEquals(1, messages.size)
        assertFalse(messages[0].fromUser)
        assertFalse(messages[0].isError)
        assertTrue(messages[0].text.startsWith("Xin chào Học sinh 3!"))
        assertTrue(ai.requests.isEmpty())
    }

    @Test
    fun start_publishesTheSuggestedQuestionsOfTheRole() {
        assertTrue(viewModel.suggestions.value!!.isEmpty())

        startAsStudent()
        assertEquals(AiChatViewModel.suggestionsFor(Role.STUDENT), viewModel.suggestions.value)

        viewModel.start("t1", Role.TEACHER, "Nguyễn Văn An")
        assertEquals(AiChatViewModel.suggestionsFor(Role.TEACHER), viewModel.suggestions.value)
    }

    @Test
    fun start_calledAgainForTheSameUser_keepsTheConversation() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        viewModel.sendMessage("Em vắng mấy buổi?")
        advanceUntilIdle()

        startAsStudent()

        assertEquals(3, messages.size)
    }

    @Test
    fun start_forAnotherUser_resetsTheConversation() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        viewModel.sendMessage("Em vắng mấy buổi?")
        advanceUntilIdle()

        viewModel.start("t1", Role.TEACHER, "Nguyễn Văn An")
        viewModel.sendMessage("Ai vắng nhiều nhất?")
        advanceUntilIdle()

        assertTrue(messages[0].text.startsWith("Xin chào Nguyễn Văn An!"))
        assertEquals(3, messages.size)
        assertTrue("history of the previous user must not be sent", ai.requests.last().history.isEmpty())
    }

    @Test
    fun sendMessage_appendsQuestionAndAnswer() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()

        viewModel.sendMessage("  Em vắng mấy buổi?  ")
        advanceUntilIdle()

        assertEquals(3, messages.size)
        assertEquals(ChatMessage("Em vắng mấy buổi?", fromUser = true), messages[1])
        assertEquals(ChatMessage("Trả lời cho: Em vắng mấy buổi?", fromUser = false), messages[2])
        assertEquals(false, viewModel.isSending.value)
    }

    @Test
    fun sendMessage_showsQuestionImmediatelyAndMarksAsSending() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()

        viewModel.sendMessage("Em vắng mấy buổi?")

        assertEquals("the question is visible before the AI answers", 2, messages.size)
        assertEquals(true, viewModel.isSending.value)

        advanceUntilIdle()
        assertEquals(false, viewModel.isSending.value)
    }

    @Test
    fun sendMessage_whileWaitingForAnAnswer_isRejected() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()

        val first = viewModel.sendMessage("Câu 1")
        val second = viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertTrue(first)
        assertFalse("the screen must be told that the second question was not sent", second)
        assertEquals(listOf("Câu 1"), ai.requests.map { it.message })
        assertEquals(3, messages.size)
    }

    @Test
    fun sendMessage_blankText_isRejected() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()

        val accepted = viewModel.sendMessage("   ")
        advanceUntilIdle()

        assertFalse(accepted)
        assertEquals(1, messages.size)
        assertTrue(ai.requests.isEmpty())
    }

    @Test
    fun sendMessage_beforeTheUserIsKnown_isRejectedSoTheTextIsNotLost() = runTest(mainDispatcherRule.dispatcher) {
        val accepted = viewModel.sendMessage("Xin chào")
        advanceUntilIdle()

        assertFalse(accepted)
        assertTrue(messages.isEmpty())
        assertTrue(ai.requests.isEmpty())
    }

    @Test
    fun sendMessage_onceTheUserIsKnown_acceptsTheQuestionThatWasRejectedBefore() =
        runTest(mainDispatcherRule.dispatcher) {
            assertFalse(viewModel.sendMessage("Em vắng mấy buổi?"))

            startAsStudent()
            val accepted = viewModel.sendMessage("Em vắng mấy buổi?")
            advanceUntilIdle()

            assertTrue(accepted)
            assertEquals("Trả lời cho: Em vắng mấy buổi?", messages.last().text)
        }

    @Test
    fun isReady_turnsTrueOnlyWhenARealUserStartsTheChat() {
        assertEquals(false, viewModel.isReady.value)

        viewModel.start("", Role.STUDENT, "")
        assertEquals("an empty user id means the profile is not loaded yet", false, viewModel.isReady.value)

        startAsStudent()
        assertEquals(true, viewModel.isReady.value)
    }

    @Test
    fun sendMessage_asStudent_sendsOnlyThatStudentsData() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()

        viewModel.sendMessage("Em vắng mấy buổi?")
        advanceUntilIdle()

        val instruction = ai.requests.single().context
        assertEquals(listOf("student:s3"), dataSource.calls)
        // Họ tên và mã của sinh viên được thay bằng bí danh: chính sinh viên này là SV01
        assertTrue(instruction.contains("học sinh SV01"))
        assertFalse(instruction.contains("Học sinh 3"))
        assertFalse(instruction.contains("SV003"))
        assertTrue(instruction.contains("Hôm nay là Chủ Nhật, 11/10/2026"))
        assertTrue(instruction.contains("có mặt 2, muộn 1, vắng 2, tỷ lệ đi học 60%"))
        assertFalse(instruction.contains("Học sinh 1"))
        assertFalse(instruction.contains("Học sinh 2"))
    }

    @Test
    fun sendMessage_asTeacher_sendsTheTeachersClasses() = runTest(mainDispatcherRule.dispatcher) {
        viewModel.start("t1", Role.TEACHER, "Nguyễn Văn An")

        viewModel.sendMessage("Ai vắng nhiều nhất?")
        advanceUntilIdle()

        val instruction = ai.requests.single().context
        assertEquals(listOf("teacher:t1"), dataSource.calls)
        assertTrue(instruction.contains("giáo viên Nguyễn Văn An"))
        assertTrue(instruction.contains("Số lớp đang dạy: 1"))
        // Danh sách từng sinh viên chỉ có bí danh, không có họ tên hay mã thật
        assertTrue(Regex("SV\\d\\d: có mặt 2, muộn 1, vắng 2").containsMatchIn(instruction))
        assertFalse(instruction.contains("Học sinh 3"))
        assertFalse(instruction.contains("SV003"))
        assertFalse("classes of other teachers are not included", instruction.contains("Anh văn B1"))
    }

    @Test
    fun sendMessage_asAdmin_sendsTheWholeSystem() = runTest(mainDispatcherRule.dispatcher) {
        viewModel.start("a1", Role.ADMIN, "Admin")

        viewModel.sendMessage("Tóm tắt")
        advanceUntilIdle()

        val instruction = ai.requests.single().context
        assertEquals(listOf("all"), dataSource.calls)
        assertTrue(instruction.contains("Toàn hệ thống: 2 lớp học."))
    }

    // Bí danh: yêu cầu gửi đi không có họ tên/mã sinh viên; câu trả lời được đổi ngược khi hiển thị
    @Test
    fun sendMessage_asTeacher_requestHasNoNamesOrCodes_andTheReplyIsMappedBack() = runTest(mainDispatcherRule.dispatcher) {
        viewModel.start("t1", Role.TEACHER, "Nguyễn Văn An")
        // Bí danh do app cấp: tìm bí danh của sinh viên vắng 2 buổi (Học sinh 3) trong ngữ cảnh nhận được
        ai.reply = { request ->
            val alias = Regex("(SV\\d\\d): có mặt 2, muộn 1, vắng 2").find(request.context)!!.groupValues[1]
            "$alias vắng nhiều nhất."
        }

        viewModel.sendMessage("Ai vắng nhiều nhất?")
        advanceUntilIdle()

        val request = ai.requests.single()
        for (n in 1..3) {
            assertFalse(request.context.contains("Học sinh $n"))
            assertFalse(request.context.contains("SV00$n"))
        }
        assertFalse(request.message.contains("Học sinh"))
        assertFalse(request.history.any { it.question.contains("Học sinh") })
        assertEquals("Học sinh 3 (SV003) vắng nhiều nhất.", messages.last().text)
    }

    @Test
    fun sendMessage_hidesNamesAndCodesTheUserTypedInTheQuestion() = runTest(mainDispatcherRule.dispatcher) {
        viewModel.start("t1", Role.TEACHER, "Nguyễn Văn An")

        viewModel.sendMessage("Học sinh 3 và sv002 vắng bao nhiêu buổi?")
        advanceUntilIdle()

        val request = ai.requests.single()
        assertFalse(request.message.contains("Học sinh 3", ignoreCase = true))
        assertFalse(request.message.contains("sv002", ignoreCase = true))
        assertTrue(Regex("^SV\\d\\d và SV\\d\\d vắng bao nhiêu buổi\\?$").matches(request.message))
        // Màn hình vẫn hiện nguyên câu hỏi người dùng gõ
        assertEquals("Học sinh 3 và sv002 vắng bao nhiêu buổi?", messages[1].text)
    }

    @Test
    fun aliases_stayTheSameWhenTheCacheIsRefreshed_andInTheHistory() = runTest(mainDispatcherRule.dispatcher) {
        viewModel.start("t1", Role.TEACHER, "Nguyễn Văn An")
        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()
        clock += AiChatViewModel.DATA_TTL_MS + 1
        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertEquals(listOf("teacher:t1", "teacher:t1"), dataSource.calls)
        assertEquals(ai.requests[0].context, ai.requests[1].context)
    }

    @Test
    fun clearConversation_issuesAliasesAgainFromTheStart() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()
        viewModel.clearConversation()
        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertTrue(ai.requests[1].context.contains("học sinh SV01"))
    }

    // Mỗi lần tải dữ liệu là 1 + (số lớp) yêu cầu mà server giới hạn 120/phút: tải một lần cho cả cuộc hội thoại
    @Test
    fun sendMessage_loadsTheDataOnceForTheWholeConversation() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()
        clock += 60_000L
        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()
        viewModel.sendMessage("Câu 3")
        advanceUntilIdle()

        assertEquals(listOf("student:s3"), dataSource.calls)
        assertEquals(3, ai.requests.size)
        assertEquals(ai.requests[0].context, ai.requests[2].context)
    }

    @Test
    fun sendMessage_afterTheCacheExpires_reloadsSoANewlyClosedSessionShowsUp() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()

        // Giáo viên đóng thêm một buổi mà s3 vắng
        val sample = TestData.sampleClass()
        dataSource.classes = listOf(
            sample.copy(
                sessions = sample.sessions + TestData.session("d6", "05/10/2026 07:30"),
                records = sample.records + TestData.record("d6", "s3", "ABSENT")
            )
        )
        clock += AiChatViewModel.DATA_TTL_MS + 1
        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertEquals(listOf("student:s3", "student:s3"), dataSource.calls)
        assertTrue(ai.requests[1].context.contains("có mặt 2, muộn 1, vắng 3, tỷ lệ đi học 50%"))
    }

    @Test
    fun clearConversation_reloadsTheDataForTheNextQuestion() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()

        viewModel.clearConversation()
        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertEquals(listOf("student:s3", "student:s3"), dataSource.calls)
    }

    @Test
    fun sendMessage_whenLoadingFailed_triesToLoadAgainOnTheNextQuestion() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        dataSource.failure = IOException("no network")
        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()
        dataSource.failure = null

        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertEquals(listOf("student:s3", "student:s3"), dataSource.calls)
        assertEquals(1, ai.requests.size)
    }

    @Test
    fun start_forAnotherUser_doesNotReuseTheDataOfThePreviousOne() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()

        viewModel.start("s2", Role.STUDENT, "Học sinh 2")
        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertEquals(listOf("student:s3", "student:s2"), dataSource.calls)
    }

    @Test
    fun sendMessage_passesEarlierTurnsAsHistory() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()

        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()
        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertTrue(ai.requests[0].history.isEmpty())
        assertEquals(listOf(AiTurn("Câu 1", "Trả lời cho: Câu 1")), ai.requests[1].history)
        assertEquals("Câu 2", ai.requests[1].message)
    }

    @Test
    fun sendMessage_limitsTheHistorySentToTheModel() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()

        repeat(AiChatViewModel.MAX_HISTORY_TURNS + 3) { index ->
            viewModel.sendMessage("Câu $index")
            advanceUntilIdle()
        }

        val lastHistory = ai.requests.last().history
        assertEquals(AiChatViewModel.MAX_HISTORY_TURNS, lastHistory.size)
        assertEquals("Câu ${AiChatViewModel.MAX_HISTORY_TURNS + 1}", lastHistory.last().question)
    }

    @Test
    fun sendMessage_stripsMarkdownFromTheAnswer() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        ai.reply = { "**Bạn** đã vắng 2 buổi:\n* 01/09\n* 08/09" }

        viewModel.sendMessage("Em vắng mấy buổi?")
        advanceUntilIdle()

        assertEquals("Bạn đã vắng 2 buổi:\n- 01/09\n- 08/09", messages.last().text)
    }

    @Test
    fun sendMessage_whenAiFails_showsItsMessageAsAnError() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        ai.failure = AiServiceException("Không có kết nối mạng.")

        viewModel.sendMessage("Em vắng mấy buổi?")
        advanceUntilIdle()

        assertEquals(ChatMessage("Không có kết nối mạng.", fromUser = false, isError = true), messages.last())
        assertEquals(false, viewModel.isSending.value)
    }

    @Test
    fun sendMessage_afterAFailure_doesNotReplayTheFailedQuestion() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        ai.failure = AiServiceException("lỗi")
        viewModel.sendMessage("Câu lỗi")
        advanceUntilIdle()

        ai.failure = null
        viewModel.sendMessage("Câu sau")
        advanceUntilIdle()

        assertTrue(ai.requests.last().history.isEmpty())
        assertEquals("Trả lời cho: Câu sau", messages.last().text)
        assertFalse(messages.last().isError)
    }

    @Test
    fun sendMessage_whenDataCannotBeLoaded_showsErrorWithoutCallingAi() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        dataSource.failure = IOException("offline")

        viewModel.sendMessage("Em vắng mấy buổi?")
        advanceUntilIdle()

        assertEquals(ChatMessage(AiChatViewModel.DATA_FAILED, fromUser = false, isError = true), messages.last())
        assertTrue(ai.requests.isEmpty())
        assertEquals(false, viewModel.isSending.value)
    }

    @Test
    fun sendMessage_whenAiReturnsNothing_showsError() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        ai.reply = { "   " }

        viewModel.sendMessage("Em vắng mấy buổi?")
        advanceUntilIdle()

        assertEquals(ChatMessage(AiChatViewModel.EMPTY_ANSWER, fromUser = false, isError = true), messages.last())
    }

    @Test
    fun clearConversation_goesBackToTheWelcomeMessageAndForgetsHistory() = runTest(mainDispatcherRule.dispatcher) {
        startAsStudent()
        viewModel.sendMessage("Câu 1")
        advanceUntilIdle()

        viewModel.clearConversation()
        viewModel.sendMessage("Câu 2")
        advanceUntilIdle()

        assertEquals(3, messages.size)
        assertTrue(messages[0].text.startsWith("Xin chào Học sinh 3!"))
        assertTrue(ai.requests.last().history.isEmpty())
    }

    @Test
    fun suggestions_existForEveryRole() {
        for (role in Role.values()) {
            val suggestions = AiChatViewModel.suggestionsFor(role)
            assertTrue(suggestions.size >= 3)
            assertTrue(suggestions.all { it.isNotBlank() })
        }
    }
}
