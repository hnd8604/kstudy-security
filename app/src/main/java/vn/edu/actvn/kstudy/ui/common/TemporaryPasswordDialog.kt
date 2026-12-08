package vn.edu.actvn.kstudy.ui.common

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import vn.edu.actvn.kstudy.data.repository.TemporaryCredentials
import vn.edu.actvn.kstudy.security.SecureScreen

// Hộp thoại hiện MẬT KHẨU TẠM do server sinh (tài khoản mới hoặc vừa đặt lại) cho admin chép một lần.
// Cửa sổ có FLAG_SECURE (không chụp/quay màn hình, che trong màn hình đa nhiệm); không thể đóng bằng cách chạm ra ngoài
// để khỏi mất mật khẩu; bản sao vào clipboard được đánh dấu nhạy cảm. Mật khẩu không bao giờ được ghi log.
object TemporaryPasswordDialog {

    private const val CLIP_LABEL = "Mật khẩu tạm"

    // Sau bao lâu thì tự xóa mật khẩu khỏi clipboard
    private const val CLIPBOARD_CLEAR_MS = 60_000L

    // onAcknowledged: admin đã bấm "Đã chép, đóng" (lúc đó mới xóa mật khẩu khỏi bộ nhớ ViewModel)
    fun show(context: Context, credentials: TemporaryCredentials, newAccount: Boolean, onAcknowledged: () -> Unit): AlertDialog {
        val dp = { value: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt() }

        val who = buildString {
            append(credentials.fullName)
            if (credentials.username.isNotBlank()) append("\nTên đăng nhập: ").append(credentials.username)
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(TextView(context).apply {
                text = who
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            })
            addView(TextView(context).apply {
                text = credentials.temporaryPassword
                typeface = android.graphics.Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(16))
            })
            addView(TextView(context).apply {
                text = "Mật khẩu này chỉ hiện MỘT lần và không xem lại được. Hãy chép và gửi cho chủ tài khoản; " +
                    "họ phải đặt mật khẩu riêng ở lần đăng nhập đầu tiên."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(if (newAccount) "Đã tạo tài khoản" else "Đã đặt lại mật khẩu")
            .setView(content)
            .setCancelable(false)
            .setNeutralButton("Sao chép", null)
            .setPositiveButton("Đã chép, đóng") { _, _ ->
                // Mật khẩu không ở lại clipboard sau khi admin đã xong việc
                clearClipboardIfOurs(context.applicationContext)
                onAcknowledged()
            }
            .create()
        SecureScreen.protect(dialog)
        dialog.show()
        // Gán sau show() để bấm "Sao chép" không đóng hộp thoại
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            copy(context, credentials.temporaryPassword)
            Toast.makeText(context, "Đã sao chép mật khẩu tạm (tự xóa khỏi clipboard sau 1 phút)", Toast.LENGTH_SHORT).show()
        }
        return dialog
    }

    private fun copy(context: Context, password: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(CLIP_LABEL, password)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Không hiện bản xem trước nội dung clipboard trên màn hình
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        clipboard.setPrimaryClip(clip)
        // Hẹn xóa sau CLIPBOARD_CLEAR_MS nếu clipboard vẫn là bản sao của app
        val appContext = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({ clearClipboardIfOurs(appContext) }, CLIPBOARD_CLEAR_MS)
    }

    // Chỉ xóa khi clip hiện tại vẫn là của app (nhãn CLIP_LABEL): người dùng đã chép thứ khác thì không đụng vào.
    // Đọc nhãn qua primaryClipDescription vì không cần quyền đọc nội dung clipboard. Android 10+ có thể từ chối
    // ghi clipboard khi app không ở foreground; khi đó việc xóa là "cố gắng hết sức" và nút "Đã chép, đóng" vẫn xóa được.
    private fun clearClipboardIfOurs(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val label = clipboard.primaryClipDescription?.label?.toString()
        if (label != CLIP_LABEL) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        } catch (e: SecurityException) {
            // Hệ thống không cho app ghi clipboard lúc này
        }
    }
}
