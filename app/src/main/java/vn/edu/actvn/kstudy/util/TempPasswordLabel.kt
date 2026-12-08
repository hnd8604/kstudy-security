package vn.edu.actvn.kstudy.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Dòng nhắc admin về hạn của mật khẩu tạm (từ temporaryPasswordExpiresAt của server).
// Không phụ thuộc Android để test được.
object TempPasswordLabel {

    // expiresAtMillis = 0: tài khoản không có mật khẩu tạm đang chờ đổi -> không hiện gì (null)
    fun of(expiresAtMillis: Long, nowMillis: Long): String? = when {
        expiresAtMillis <= 0L -> null
        expiresAtMillis <= nowMillis -> "Mật khẩu tạm đã hết hạn, hãy đặt lại mật khẩu"
        else -> "Mật khẩu tạm hết hạn ngày " + SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(expiresAtMillis))
    }
}
