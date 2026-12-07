package vn.edu.actvn.kstudy.data.notification

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

// Việc nền chạy mỗi 15 phút (WorkManager): hỏi server có thông báo mới không và hiện lên thanh trạng thái.
// Không ném lỗi: lỗi mạng thì chu kỳ kế tiếp thử lại, phiên hết hạn thì tự hủy việc nền.
class NotificationPollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        NotificationCenter.pollInBackground(applicationContext)
        return Result.success()
    }
}
