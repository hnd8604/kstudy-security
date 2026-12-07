package vn.edu.actvn.kstudy.data.ai

// One finished exchange of a conversation, replayed to the model so it remembers the context
data class AiTurn(
    val question: String,
    val answer: String
)

// The message is written for the end user and can be shown as is
class AiServiceException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface AiService {
    // context: chỉ là DỮ LIỆU điểm danh (văn bản). System instruction do server cố định theo vai trò.
    // Throws AiServiceException when no answer could be produced
    suspend fun generate(context: String, history: List<AiTurn>, message: String): String
}
