package vn.edu.actvn.kstudy.data.notification

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.data.model.AppNotification
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.repository.ApiAuthRepository
import vn.edu.actvn.kstudy.data.repository.NotificationRepository
import vn.edu.actvn.kstudy.util.NotificationRules
import java.util.concurrent.TimeUnit

// Thông báo của người dùng đang đăng nhập. Thông báo do SERVER tạo; máy lấy về bằng cách HỎI ĐỊNH KỲ:
//  - nền: WorkManager mỗi 15 phút gọi GET /api/notifications?afterId=<id cuối> rồi hiện lên thanh trạng thái;
//  - khi màn thông báo đang mở: hỏi lại mỗi FOREGROUND_POLL_MS (xem pollWhileVisible).
// "id cuối" đã báo được lưu trong SharedPreferences thường: đó là một con số, không phải dữ liệu nhạy cảm.
// Việc nền dừng khi đăng xuất (signOut) hoặc khi phiên hết hạn.
object NotificationCenter {

    // Nhiều hơn số này thông báo mới cùng lúc thì gộp thành một dòng thay vì báo dồn dập
    private const val MAX_SEPARATE_ANNOUNCEMENTS = 3
    private const val PREFERENCES = "notifications"
    private const val SUMMARY_ID = 1
    private const val WORK_NAME = "kstudy_notification_poll"
    private const val POLL_PAGE = 100
    private const val MAX_POLL_PAGES = 5

    // Chu kỳ tối thiểu của WorkManager là 15 phút
    const val BACKGROUND_PERIOD_MINUTES = 15L
    const val FOREGROUND_POLL_MS = 30_000L

    private val repository by lazy { NotificationRepository() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val announceLock = Any()
    private var userId = ""

    private val _notifications = MutableLiveData<List<AppNotification>>(emptyList())

    // Mới nhất trước
    val notifications: LiveData<List<AppNotification>> = _notifications

    // Gọi khi một học sinh hoặc giáo viên vừa đăng nhập
    fun start(context: Context, userId: String) {
        if (userId.isEmpty()) return
        if (userId != this.userId) {
            this.userId = userId
            _notifications.value = emptyList()
        }
        val appContext = context.applicationContext
        scheduleBackground(appContext)
        scope.launch { refresh(appContext) }
    }

    // Đăng xuất trên máy dùng chung: người dùng kế tiếp không được nhận thông báo của tài khoản này,
    // không thấy chúng trên thanh trạng thái, và nhắc lịch học của tài khoản này không được nổ nữa
    fun signOut(context: Context) {
        stop()
        cancelBackground(context)
        SystemNotifier.cancelAll(context)
        ClassReminders.cancelAll(context)
    }

    // Ngừng theo dõi tài khoản, ví dụ khi hiện màn đăng nhập (lúc đó không ai đăng nhập)
    fun stop() {
        userId = ""
        _notifications.value = emptyList()
    }

    // Lấy danh sách mới nhất (GET /api/notifications) cho màn hình và báo những thông báo chưa báo.
    // Lỗi mạng bỏ qua: danh sách đang hiển thị giữ nguyên và lần hỏi sau thử lại.
    suspend fun refresh(context: Context) {
        val signedIn = userId
        if (signedIn.isEmpty()) return
        try {
            val batch = repository.fetch()
            if (signedIn != userId) return // đã đổi tài khoản trong lúc chờ
            _notifications.value = NotificationRules.newestFirst(batch.items)
            announce(context.applicationContext, signedIn, batch.items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleSessionLoss(context, e)
        }
    }

    // Gắn vòng hỏi định kỳ vào vòng đời của giao diện: chạy khi hiện (STARTED) và dừng khi ẩn
    fun pollWhileVisible(owner: androidx.lifecycle.LifecycleOwner, context: Context) {
        val appContext = context.applicationContext
        owner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            private var job: kotlinx.coroutines.Job? = null

            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                job = scope.launch {
                    while (true) {
                        refresh(appContext)
                        kotlinx.coroutines.delay(FOREGROUND_POLL_MS)
                    }
                }
            }

            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                job?.cancel()
                job = null
            }
        })
    }

    // Đánh dấu đã đọc các thông báo CHƯA ĐỌC đang hiển thị, rồi báo server đúng các id đó. Không gửi
    // {"all": true}: thông báo mới tới sau lần làm mới cuối sẽ bị đánh dấu đọc khi chưa ai thấy, nên không
    // bao giờ được hiện. Danh sách rỗng thì không gọi (server trả 400 khi không có ids và không có all).
    // Lỗi mạng thì lần hỏi sau lấy lại trạng thái đúng.
    fun markShownRead(context: Context) {
        val current = _notifications.value.orEmpty()
        val unreadIds = current.filter { !it.read }.map { it.id }
        if (unreadIds.isEmpty()) return
        val appContext = context.applicationContext
        val unread = unreadIds.toSet()
        _notifications.value = current.map { if (it.id in unread) it.copy(read = true) else it }
        // Thông báo đã đọc trong app cũng rời thanh trạng thái
        for (id in unreadIds) SystemNotifier.cancel(appContext, id.hashCode())
        SystemNotifier.cancel(appContext, SUMMARY_ID)
        scope.launch {
            try {
                repository.markRead(unreadIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Trạng thái đúng được lấy lại ở lần hỏi kế tiếp
            }
        }
    }

    fun clearAll(context: Context) {
        val appContext = context.applicationContext
        _notifications.value = emptyList()
        SystemNotifier.cancel(appContext, SUMMARY_ID)
        scope.launch {
            try {
                repository.deleteAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refresh(appContext)
            }
        }
    }

    // Gọi khi người dùng vừa cho phép thông báo: những gì đến lúc chưa được phép giờ có thể hiện
    fun onNotificationsAllowed(context: Context) {
        scope.launch { refresh(context.applicationContext) }
    }

    // --- Việc nền (WorkManager) ---

    fun scheduleBackground(context: Context) {
        val request = PeriodicWorkRequestBuilder<NotificationPollWorker>(BACKGROUND_PERIOD_MINUTES, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        // KEEP: mở app nhiều lần không đặt lại chu kỳ 15 phút
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancelBackground(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    // Một lượt hỏi nền: lấy các thông báo có id > id cuối đã báo rồi hiện lên thanh trạng thái.
    // Không có phiên đăng nhập thì dừng việc nền. Lỗi mạng bỏ qua (chu kỳ kế tiếp thử lại).
    suspend fun pollInBackground(context: Context) {
        val appContext = context.applicationContext
        val user = try {
            if (!Api.client().hasSession()) null else ApiAuthRepository().cachedUser()
        } catch (e: ApiError) {
            null
        }
        if (user == null) {
            cancelBackground(appContext)
            return
        }
        val id = user.id.toString()
        try {
            var last = lastAnnouncedId(appContext, id)
            if (last == null) {
                // Chưa từng báo trên máy này: lấy các thông báo mới nhất rồi báo những cái chưa đọc
                announce(appContext, id, repository.fetch(limit = POLL_PAGE).items)
                return
            }
            repeat(MAX_POLL_PAGES) {
                val items = repository.fetch(afterId = last, limit = POLL_PAGE).items
                announce(appContext, id, items)
                if (items.size < POLL_PAGE) return
                last = items.maxOf { it.id.toLongOrNull() ?: 0L }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleSessionLoss(appContext, e)
        }
    }

    private fun handleSessionLoss(context: Context, e: Exception) {
        if (e is ApiError && e.code == ApiError.SESSION_EXPIRED) cancelBackground(context.applicationContext)
    }

    private fun lastAnnouncedId(context: Context, userId: String): Long? {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        return if (preferences.contains(key(userId))) preferences.getLong(key(userId), 0L) else null
    }

    private fun key(userId: String) = "last_id_$userId"

    // Đưa thanh trạng thái khớp với danh sách thông báo. Id cuối máy đã xử lý được nhớ qua các lần khởi động
    // nên đăng nhập lại không báo lặp; thông báo đến lúc app đóng sẽ được báo ở lượt hỏi nền kế tiếp
    // hoặc lần đăng nhập kế tiếp.
    private fun announce(context: Context, userId: String, notifications: List<AppNotification>) {
        synchronized(announceLock) {
            val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            val last = lastAnnouncedId(context, userId)
            val plan = NotificationRules.planAnnouncements(notifications, last, SystemNotifier.canNotify(context))

            val fresh = plan.post
            if (fresh.size > MAX_SEPARATE_ANNOUNCEMENTS) {
                SystemNotifier.show(
                    context, SUMMARY_ID,
                    title = "Bạn có ${fresh.size} thông báo mới",
                    body = fresh.last().title,
                    channel = SystemNotifier.CHANNEL_CLASS_ACTIVITY
                )
            } else {
                for (notification in fresh) {
                    SystemNotifier.show(
                        context, notification.id.hashCode(),
                        notification.title, notification.body, SystemNotifier.CHANNEL_CLASS_ACTIVITY
                    )
                }
            }
            val newLast = plan.newLastId
            if (newLast != null && newLast != last) preferences.edit().putLong(key(userId), newLast).apply()
        }
    }
}
