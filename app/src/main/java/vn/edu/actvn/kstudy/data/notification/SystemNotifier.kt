package vn.edu.actvn.kstudy.data.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import vn.edu.actvn.kstudy.R

// Android 13 trở lên chỉ hiện thông báo sau khi người dùng cho phép
object NotificationPermission {

    // Hỏi quyền sau khi người dùng đã đăng nhập. Sau hai lần từ chối Android không hiện câu hỏi nữa
    // và hàm này không làm gì.
    fun requestIfNeeded(context: Context, launcher: ActivityResultLauncher<String>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

// Đưa thông báo lên thanh trạng thái của máy
object SystemNotifier {

    // Việc xảy ra ở lớp học: mở phiên điểm danh, ghi vắng, đơn xin nghỉ có tiến triển
    const val CHANNEL_CLASS_ACTIVITY = "class_activity"

    // "Còn 15 phút nữa đến giờ lên lớp"
    const val CHANNEL_REMINDERS = "class_reminders"

    // Nội dung hiện trên màn hình khóa thay cho tiêu đề và nội dung thật
    private const val PUBLIC_TEXT = "Bạn có thông báo mới từ Kstudy"

    // id: hiện lại thông báo với cùng id thì thay thế cái cũ chứ không chất chồng
    fun show(context: Context, id: Int, title: String, body: String, channel: String) {
        if (!canNotify(context)) return
        ensureChannels(context)

        // Giống chạm vào biểu tượng app: app quay lại đúng trạng thái đang dở
        val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
            PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notifications)
            .setColor(ContextCompat.getColor(context, R.color.primary))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // Trên màn hình khóa chỉ hiện nội dung chung: tên lớp, ngày vắng không lộ cho người đứng cạnh
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_notifications)
                    .setColor(ContextCompat.getColor(context, R.color.primary))
                    .setContentTitle(PUBLIC_TEXT)
                    .build()
            )
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (e: SecurityException) {
            // Quyền bị thu hồi giữa lúc kiểm tra và lúc gọi
        }
    }

    fun cancel(context: Context, id: Int) {
        NotificationManagerCompat.from(context).cancel(id)
    }

    // Gỡ mọi thông báo của app khỏi thanh trạng thái
    fun cancelAll(context: Context) {
        NotificationManagerCompat.from(context).cancelAll()
    }

    // Android 13 trở lên chỉ hiện thông báo khi người dùng đã cho phép
    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    // Tạo lại kênh đã có thì không thay đổi gì
    private fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_CLASS_ACTIVITY, "Hoạt động lớp học", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Mở phiên điểm danh, kết quả điểm danh, đơn xin nghỉ"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDERS, "Nhắc lịch học", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Nhắc trước giờ lên lớp"
            }
        )
    }
}
