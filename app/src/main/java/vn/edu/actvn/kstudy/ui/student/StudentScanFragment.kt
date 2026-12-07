package vn.edu.actvn.kstudy.ui.student

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.data.location.DeviceLocation
import vn.edu.actvn.kstudy.security.SecureScreen
import vn.edu.actvn.kstudy.ui.common.showErrorsOf
import vn.edu.actvn.kstudy.viewmodel.StudentViewModel

class StudentScanFragment : Fragment() {

    private var studentUserId: String = ""
    private lateinit var viewModel: StudentViewModel

    private val barcodeLauncher = registerForActivityResult(
        com.journeyapps.barcodescanner.ScanContract()
    ) { result ->
        if (result.contents == null) {
            Toast.makeText(requireContext(), "Đã hủy quét", Toast.LENGTH_SHORT).show()
        } else {
            // Mã QR sống ~15 giây: gửi ngay, không hiện vào ô nhập (không để lộ mã trên màn hình)
            viewModel.markAttendance(result.contents)
        }
    }

    // What to carry on with once the student has answered the location permission dialog
    private var afterLocationPermission: (() -> Unit)? = null

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Carry on whatever the answer: a session without a location check still works, and one
        // with a check explains what is missing when it refuses the scan.
        afterLocationPermission?.invoke()
        afterLocationPermission = null
    }

    companion object {
        fun newInstance(userId: String): StudentScanFragment {
            return StudentScanFragment().apply {
                arguments = Bundle().apply {
                    putString("userId", userId)
                }
            }
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        SecureScreen.protect(this)
        arguments?.let {
            studentUserId = it.getString("userId") ?: ""
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        saved: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_student_scan, container, false)

        viewModel = ViewModelProvider(this)[StudentViewModel::class.java]
        showErrorsOf(viewModel)

        val etCode = view.findViewById<EditText>(R.id.etScanCode)
        val btnSubmit = view.findViewById<Button>(R.id.btnSubmitScanCode)
        val btnStartScan = view.findViewById<Button>(R.id.btnStartCameraScan)

        val btnBack = view.findViewById<View>(R.id.btnBackStudentScan)
        btnBack.setOnClickListener {
            (activity as? StudentMainActivity)?.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.studentBottomNav)?.selectedItemId = R.id.menu_student_classes
        }

        btnStartScan.setOnClickListener {
            // The permission is asked before the camera opens, so nothing stands between
            // scanning the code and sending it while the code is still valid
            withLocationPermission {
                val options = com.journeyapps.barcodescanner.ScanOptions().apply {
                    setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                    setPrompt("Đưa mã QR điểm danh của giáo viên vào khung quét")
                    setCameraId(0)
                    setBeepEnabled(true)
                    setBarcodeImageEnabled(false)
                    setOrientationLocked(true)
                }
                barcodeLauncher.launch(options)
            }
        }

        btnSubmit.setOnClickListener {
            val code = etCode.text.toString().trim()
            withLocationPermission {
                viewModel.markAttendance(code)
            }
        }

        // Máy root / máy ảo / bật Developer Options: báo trước, server có thể từ chối
        val warnings = viewModel.deviceWarnings()
        if (warnings.isNotEmpty()) {
            Toast.makeText(
                requireContext(),
                "Cảnh báo: ${warnings.joinToString("; ")}. Máy chủ có thể từ chối điểm danh.",
                Toast.LENGTH_LONG
            ).show()
        }

        viewModel.checkingIn.observe(viewLifecycleOwner) { checking ->
            btnSubmit.isEnabled = !checking
            btnStartScan.isEnabled = !checking
            btnSubmit.text = if (checking) "Đang kiểm tra…" else "Xác nhận điểm danh"
        }

        viewModel.attendanceResult.observe(viewLifecycleOwner) { result ->
            if (result != null) {
                val (success, message) = result
                Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
                if (success) {
                    etCode.text.clear()
                }
                viewModel.clearAttendanceResult()
            }
        }

        return view
    }

    private fun withLocationPermission(action: () -> Unit) {
        if (DeviceLocation.hasPermission(requireContext())) {
            action()
        } else {
            afterLocationPermission = action
            locationPermissionLauncher.launch(DeviceLocation.PERMISSIONS)
        }
    }
}
