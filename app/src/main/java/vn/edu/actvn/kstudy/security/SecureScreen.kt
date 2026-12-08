package vn.edu.actvn.kstudy.security

import android.app.Dialog
import android.view.Window
import android.view.WindowManager
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

// FLAG_SECURE: chặn chụp/quay màn hình và che nội dung trong màn hình đa nhiệm.
// Dùng cho màn QR của giảng viên (chống chụp mã gửi cho người vắng), màn quét và hồ sơ cá nhân.
object SecureScreen {

    // Số giao diện đang yêu cầu FLAG_SECURE trên từng cửa sổ (Activity)
    private val holders = HolderCounter<Window>()

    // Bật suốt thời gian giao diện của Fragment còn tồn tại; chỉ tắt khi giao diện bị hủy (chuyển sang màn khác).
    // KHÔNG tắt ở onPause/onStop: ảnh thu nhỏ trong màn đa nhiệm được chụp SAU onPause, và Activity
    // bị che một phần (chia đôi màn hình, hộp thoại xin quyền) vẫn đang hiện mã.
    fun protect(fragment: Fragment) {
        fragment.viewLifecycleOwnerLiveData.observe(fragment) { owner ->
            owner ?: return@observe
            val window = fragment.activity?.window ?: return@observe
            // Đếm số giao diện đang giữ cờ trên cửa sổ này: fragment cũ bị hủy SAU khi fragment mới (cũng secure)
            // đã tạo view (ví dụ danh sách sinh viên -> Thiết bị) thì không được xóa cờ của fragment mới.
            if (holders.acquire(window)) secure(window)
            owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
                private var released = false
                override fun onDestroy(owner: LifecycleOwner) {
                    if (released) return
                    released = true
                    if (holders.release(window)) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            })
        }
    }

    // Dialog có cửa sổ riêng: phải đặt cờ trên chính cửa sổ đó
    fun protect(dialog: Dialog) {
        dialog.window?.let { secure(it) }
    }

    private fun secure(window: Window) {
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
    }
}

// Đếm số bên đang giữ một tài nguyên dùng chung (ở đây: cờ FLAG_SECURE của một cửa sổ). Không phụ thuộc Android để test được.
// acquire trả true khi đây là bên đầu tiên (phải bật cờ); release trả true khi không còn ai (mới được tắt cờ).
class HolderCounter<K : Any> {
    private val counts = java.util.IdentityHashMap<K, Int>()

    @Synchronized
    fun acquire(key: K): Boolean {
        val next = (counts[key] ?: 0) + 1
        counts[key] = next
        return next == 1
    }

    @Synchronized
    fun release(key: K): Boolean {
        val current = counts[key] ?: return false
        if (current <= 1) {
            counts.remove(key)
            return true
        }
        counts[key] = current - 1
        return false
    }

    @Synchronized
    fun count(key: K): Int = counts[key] ?: 0
}
