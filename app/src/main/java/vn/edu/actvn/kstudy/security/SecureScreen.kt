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

    // Bật suốt thời gian giao diện của Fragment còn tồn tại; chỉ tắt khi giao diện bị hủy (chuyển sang màn khác).
    // KHÔNG tắt ở onPause/onStop: ảnh thu nhỏ trong màn đa nhiệm được chụp SAU onPause, và Activity
    // bị che một phần (chia đôi màn hình, hộp thoại xin quyền) vẫn đang hiện mã.
    fun protect(fragment: Fragment) {
        fragment.viewLifecycleOwnerLiveData.observe(fragment) { owner ->
            owner ?: return@observe
            fragment.activity?.window?.let { secure(it) }
            owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    fragment.activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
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
