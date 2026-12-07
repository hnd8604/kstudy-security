package vn.edu.actvn.kstudy.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.data.ai.AiLimits
import vn.edu.actvn.kstudy.data.ai.AiService
import vn.edu.actvn.kstudy.data.ai.AiServiceException
import vn.edu.actvn.kstudy.data.ai.AiTurn
import vn.edu.actvn.kstudy.data.model.ChatMessage
import vn.edu.actvn.kstudy.data.model.Role
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.repository.AttendanceDataSource
import vn.edu.actvn.kstudy.util.AiAliases
import vn.edu.actvn.kstudy.util.AiPromptBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AiChatViewModel(
    private val dataSource: AttendanceDataSource,
    private val aiService: AiService,
    private val today: () -> String = { SimpleDateFormat("EEEE, dd/MM/yyyy", Locale.forLanguageTag("vi-VN")).format(Date()) },
    private val nowMillis: () -> Long = System::currentTimeMillis
) : ViewModel() {

    private val _messages = MutableLiveData<List<ChatMessage>>(emptyList())
    val messages: LiveData<List<ChatMessage>> = _messages

    private val _isSending = MutableLiveData(false)
    val isSending: LiveData<Boolean> = _isSending

    // False cho đến khi start() nhận được người dùng đang đăng nhập: chưa thể hỏi trước đó
    private val _isReady = MutableLiveData(false)
    val isReady: LiveData<Boolean> = _isReady

    // Câu hỏi gợi ý dạng chip, tùy vai trò của người dùng
    private val _suggestions = MutableLiveData<List<String>>(emptyList())
    val suggestions: LiveData<List<String>> = _suggestions

    // Chỉ những lượt hỏi đáp có câu trả lời thật mới được gửi lại cho mô hình
    private val turns = mutableListOf<AiTurn>()

    private var userId: String = ""
    private var role: Role = Role.STUDENT
    private var userName: String = ""

    // Dữ liệu điểm danh dạng văn bản của cả cuộc hội thoại: tải một lần rồi dùng lại, vì mỗi lần tải là
    // 1 + (số lớp) yêu cầu mà server giới hạn 120 yêu cầu/phút. Làm mới khi quá DATA_TTL_MS hoặc khi xóa hội thoại.
    private var cachedData: String? = null
    private var cachedUserLabel: String = ""
    private var cachedAt = 0L

    // Bí danh học sinh (SV01...) của cuộc hội thoại: họ tên và mã sinh viên không bao giờ được gửi đi. Giữ nguyên khi
    // cache dữ liệu làm mới (lịch sử đã gửi dùng các bí danh này); bỏ khi xóa hội thoại hoặc đổi tài khoản.
    private var aliases = AiAliases()

    // Gọi mỗi lần mở màn hình đều an toàn: hội thoại được giữ trừ khi đổi sang tài khoản khác
    fun start(userId: String, role: Role, userName: String) {
        if (userId.isEmpty()) return
        this.userName = userName
        if (userId == this.userId) return
        this.userId = userId
        this.role = role
        turns.clear()
        cachedData = null
        aliases = AiAliases()
        _messages.value = listOf(ChatMessage(welcomeText(role, userName), fromUser = false))
        _suggestions.value = suggestionsFor(role)
        _isReady.value = true
    }

    // Trả về false khi câu hỏi không được nhận (trống, chưa có người dùng, hoặc đang chờ câu trả lời),
    // để màn hình biết phải giữ nguyên chữ người dùng đã gõ.
    fun sendMessage(text: String): Boolean {
        val question = text.trim()
        if (question.isEmpty() || userId.isEmpty() || _isSending.value == true) return false
        if (question.length > AiLimits.MAX_MESSAGE) {
            // Giữ nguyên chữ người dùng đã gõ để họ rút gọn: không gửi, không cắt câu hỏi
            append(ChatMessage(TOO_LONG, fromUser = false, isError = true))
            return false
        }

        append(ChatMessage(question, fromUser = true))
        _isSending.value = true
        viewModelScope.launch {
            val reply = try {
                val data = dataForQuestion()
                val context = AiPromptBuilder.chatContext(role, cachedUserLabel, today(), data)
                // Tên/mã sinh viên người dùng gõ trong câu hỏi cũng đổi sang bí danh trước khi gửi (sau khi dữ liệu đã
                // nạp, vì bảng bí danh được lập từ dữ liệu); lịch sử gửi lại cũng là bản đã bí danh hóa
                val sentQuestion = aliases.hide(question)
                val answer = AiPromptBuilder.cleanReply(
                    aiService.generate(context, turns.takeLast(MAX_HISTORY_TURNS), sentQuestion)
                )
                if (answer.isEmpty()) {
                    ChatMessage(EMPTY_ANSWER, fromUser = false, isError = true)
                } else {
                    turns.add(AiTurn(sentQuestion, answer))
                    // Hiển thị: bí danh -> họ tên (mã)
                    ChatMessage(aliases.restore(answer), fromUser = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiServiceException) {
                ChatMessage(e.message ?: AI_FAILED, fromUser = false, isError = true)
            } catch (e: ApiError) {
                // Không tải được dữ liệu điểm danh (mất mạng, phiên hết hạn...): giữ thông báo của server/tầng mạng
                ChatMessage(e.message, fromUser = false, isError = true)
            } catch (e: Exception) {
                ChatMessage(DATA_FAILED, fromUser = false, isError = true)
            }
            append(reply)
            _isSending.value = false
        }
        return true
    }

    fun clearConversation() {
        if (userId.isEmpty() || _isSending.value == true) return
        turns.clear()
        // Cuộc hội thoại mới là lúc hợp lý để lấy lại dữ liệu mới nhất, và bí danh được cấp lại từ đầu
        cachedData = null
        aliases = AiAliases()
        _messages.value = listOf(ChatMessage(welcomeText(role, userName), fromUser = false))
    }

    // Dùng lại dữ liệu đã tải trong DATA_TTL_MS; quá hạn (ví dụ có phiên vừa đóng) thì tải lại.
    // Tải lỗi thì không lưu gì, câu hỏi sau sẽ thử tải lại.
    private suspend fun dataForQuestion(): String {
        val cached = cachedData
        if (cached != null && nowMillis() - cachedAt < DATA_TTL_MS) return cached
        val data = loadData()
        cachedData = data
        cachedAt = nowMillis()
        return data
    }

    // Văn bản dữ liệu gửi đi chỉ chứa bí danh học sinh. Sinh viên: tên của chính họ trong lời chào của context
    // cũng là bí danh (họ là một học sinh trong dữ liệu).
    private suspend fun loadData(): String = when (role) {
        Role.STUDENT -> {
            val classes = dataSource.getAttendanceForStudent(userId)
            val own = classes.flatMap { it.students }.firstOrNull { it.id == userId }
            cachedUserLabel = own?.let { aliases.aliasOf(it) } ?: ""
            AiPromptBuilder.studentData(userId, classes, aliases)
        }
        Role.TEACHER -> {
            cachedUserLabel = userName
            AiPromptBuilder.teacherData(dataSource.getAttendanceForTeacher(userId), aliases)
        }
        Role.ADMIN -> {
            cachedUserLabel = userName
            AiPromptBuilder.adminData(dataSource.getAllAttendance(), aliases)
        }
    }

    private fun append(message: ChatMessage) {
        _messages.value = (_messages.value ?: emptyList()) + message
    }

    private fun welcomeText(role: Role, userName: String): String {
        val greeting = if (userName.isBlank()) "Xin chào!" else "Xin chào $userName!"
        val scope = when (role) {
            Role.STUDENT -> "Bạn có thể hỏi mình về số buổi vắng, tỷ lệ chuyên cần hay nguy cơ cấm thi của bạn."
            Role.TEACHER -> "Thầy/cô có thể hỏi mình về tình hình chuyên cần của các lớp đang dạy."
            Role.ADMIN -> "Bạn có thể hỏi mình về tình hình chuyên cần của toàn hệ thống."
        }
        return "$greeting Mình là trợ lý AI của Kstudy. $scope"
    }

    companion object {
        const val MAX_HISTORY_TURNS = AiLimits.MAX_HISTORY_TURNS

        // Thời gian dùng lại dữ liệu điểm danh giữa các câu hỏi
        const val DATA_TTL_MS = 5 * 60_000L
        val TOO_LONG = "Câu hỏi quá dài (tối đa ${AiLimits.MAX_MESSAGE} ký tự). Bạn hãy rút gọn rồi gửi lại."
        const val EMPTY_ANSWER = "AI chưa trả lời được câu hỏi này. Bạn thử hỏi lại theo cách khác nhé."
        const val AI_FAILED = "Không kết nối được với trợ lý AI. Vui lòng thử lại sau."
        const val DATA_FAILED = "Không tải được dữ liệu điểm danh. Vui lòng kiểm tra kết nối mạng và thử lại."

        fun suggestionsFor(role: Role): List<String> = when (role) {
            Role.STUDENT -> listOf(
                "Em đã vắng bao nhiêu buổi?",
                "Em có nguy cơ bị cấm thi không?",
                "Lớp nào em đi học đầy đủ nhất?",
                "Lịch học của em thế nào?"
            )
            Role.TEACHER -> listOf(
                "Học sinh nào vắng nhiều nhất?",
                "Ai có nguy cơ bị cấm thi?",
                "Tóm tắt chuyên cần các lớp của tôi",
                "Buổi nào vắng nhiều nhất?"
            )
            Role.ADMIN -> listOf(
                "Lớp nào có tỷ lệ đi học thấp nhất?",
                "Có bao nhiêu học sinh nguy cơ cấm thi?",
                "Tóm tắt chuyên cần toàn hệ thống"
            )
        }
    }
}
