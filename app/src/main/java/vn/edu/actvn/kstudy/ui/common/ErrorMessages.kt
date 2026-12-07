package vn.edu.actvn.kstudy.ui.common

import android.widget.Toast
import androidx.fragment.app.Fragment
import vn.edu.actvn.kstudy.viewmodel.StudentViewModel

// Báo lỗi tải dữ liệu (mất mạng, phiên hết hạn...) của StudentViewModel một lần rồi xóa
fun Fragment.showErrorsOf(viewModel: StudentViewModel) {
    viewModel.errorMessage.observe(viewLifecycleOwner) { message ->
        if (message != null) {
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
            viewModel.clearErrorMessage()
        }
    }
}
