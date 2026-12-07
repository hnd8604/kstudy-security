package vn.edu.actvn.kstudy.ui.teacher

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.data.location.DeviceLocation
import vn.edu.actvn.kstudy.data.remote.ApiClass
import vn.edu.actvn.kstudy.data.remote.userMessage
import vn.edu.actvn.kstudy.data.remote.ApiSession
import vn.edu.actvn.kstudy.data.repository.SecureSessionRepository
import vn.edu.actvn.kstudy.util.CheckInRules

// Giảng viên mở phiên điểm danh cho lớp (danh sách từ backend: chỉ lớp mình dạy) tại vị trí hiện tại.
// Mã QR/PIN do server sinh bằng HMAC, app giảng viên không giữ bí mật nào.
class TeacherSessionStartFragment : Fragment() {

    private val repository = SecureSessionRepository()
    private var preferredClassName: String = ""
    // false khi mở từ lớp đang ngoài khung giờ học: chỉ cho xem lại phiên đang mở, không cho mở phiên mới
    private var allowOpen: Boolean = true
    private var loadJob: Job? = null
    // Đang mở một phiên: khóa mọi nút để không mở hai phiên
    private var opening = false
    private val actionButtons = mutableListOf<Button>()

    // Sau khi giảng viên trả lời hộp xin quyền vị trí thì mở phiên (không có quyền vẫn mở được, không kiểm tra vị trí)
    private var afterLocationPermission: (() -> Unit)? = null
    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        afterLocationPermission?.invoke()
        afterLocationPermission = null
    }

    companion object {
        fun newInstance(preferredClassName: String = "", allowOpen: Boolean = true): TeacherSessionStartFragment =
            TeacherSessionStartFragment().apply {
                arguments = Bundle().apply {
                    putString("preferredClassName", preferredClassName)
                    putBoolean("allowOpen", allowOpen)
                }
            }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        preferredClassName = arguments?.getString("preferredClassName").orEmpty()
        allowOpen = arguments?.getBoolean("allowOpen", true) ?: true
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, saved: Bundle?): View {
        val view = inflater.inflate(R.layout.fragment_teacher_session_start, container, false)
        view.findViewById<View>(R.id.btnBackSessionStart).setOnClickListener { parentFragmentManager.popBackStack() }
        return view
    }

    // Tải mỗi khi giao diện được tạo (kể cả khi quay lại từ màn QR). Không tải ở onResume: hộp thoại xin quyền
    // vị trí cũng làm Fragment pause/resume và sẽ dựng lại danh sách giữa lúc đang mở phiên.
    override fun onViewCreated(view: View, saved: Bundle?) {
        super.onViewCreated(view, saved)
        loadClasses()
    }

    private fun loadClasses() {
        val view = view ?: return
        val status = view.findViewById<TextView>(R.id.tvSessionStartStatus)
        val list = view.findViewById<LinearLayout>(R.id.layoutSecureClasses)
        status.text = "Đang tải danh sách lớp…"
        loadJob?.cancel()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                // Mở từ màn chi tiết một lớp: chỉ hiện đúng lớp đó (khung giờ học allowOpen là của lớp này, không áp cho lớp khác)
                val classes = repository.classes()
                    .filter { preferredClassName.isBlank() || it.name.equals(preferredClassName, ignoreCase = true) }
                list.removeAllViews()
                actionButtons.clear()
                status.text = when {
                    classes.isEmpty() && preferredClassName.isNotBlank() -> "Không tìm thấy lớp \"$preferredClassName\" trong các lớp bạn dạy trên máy chủ."
                    classes.isEmpty() -> "Bạn chưa được phân công lớp nào trên máy chủ."
                    allowOpen -> "Chọn lớp để mở phiên điểm danh:"
                    else -> "Ngoài khung giờ học: chỉ xem lại được phiên đang mở."
                }
                for (c in classes) {
                    // Lỗi khi tải trạng thái một lớp (429...) không làm mất cả danh sách
                    val session = try {
                        Result.success(repository.activeSession(c.id))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    list.addView(classRow(list, c, session))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                list.removeAllViews()
                actionButtons.clear()
                status.text = e.userMessage()
            }
        }
    }

    private fun classRow(parent: LinearLayout, c: ApiClass, sessionResult: Result<ApiSession?>): View {
        val row = LayoutInflater.from(requireContext()).inflate(R.layout.item_secure_class, parent, false)
        row.findViewById<TextView>(R.id.tvSecureClassName).text = c.name
        val room = if (c.room.isNotBlank()) " • Phòng ${c.room}" else ""
        row.findViewById<TextView>(R.id.tvSecureClassInfo).text = "Năm học ${c.academicYear}$room • ${c.studentCount} sinh viên"
        val button = row.findViewById<Button>(R.id.btnSecureClassAction)
        actionButtons += button
        val session = sessionResult.getOrNull()
        when {
            sessionResult.isFailure -> {
                button.text = "Không tải được trạng thái phiên – tải lại"
                button.setOnClickListener { if (!opening) loadClasses() }
            }
            session != null -> {
                button.text = "Phiên đang mở – xem mã QR"
                button.setOnClickListener { if (!opening) openQrScreen(c, session) }
            }
            allowOpen -> {
                button.text = "Mở điểm danh"
                button.setOnClickListener { if (!opening) askLateMinutes(c, button) }
            }
            else -> {
                button.text = "Chỉ mở được trong khung giờ học"
                button.isEnabled = false
            }
        }
        return row
    }

    private fun askLateMinutes(c: ApiClass, button: Button) {
        val options = CheckInRules.LATE_OPTIONS_MINUTES
        var selected = options.indexOf(CheckInRules.DEFAULT_LATE_AFTER_MINUTES).coerceAtLeast(0)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Tính đi muộn nếu quét sau")
            .setSingleChoiceItems(options.map { "$it phút kể từ khi mở phiên" }.toTypedArray(), selected) { _, which ->
                selected = which
            }
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Mở phiên") { _, _ ->
                val open = { openSession(c, options[selected], button) }
                if (DeviceLocation.hasPermission(requireContext())) open() else {
                    afterLocationPermission = open
                    locationPermissionLauncher.launch(DeviceLocation.PERMISSIONS)
                }
            }
            .show()
    }

    private fun setOpening(value: Boolean) {
        opening = value
        actionButtons.forEach { it.isEnabled = !value }
    }

    private fun openSession(c: ApiClass, lateAfterMinutes: Int, button: Button) {
        if (opening) return
        setOpening(true)
        button.text = "Đang lấy vị trí…"
        viewLifecycleOwner.lifecycleScope.launch {
            val position = DeviceLocation.current(requireContext())
            if (position?.isMock == true) {
                Toast.makeText(requireContext(), "Phát hiện vị trí giả lập, không mở phiên.", Toast.LENGTH_LONG).show()
                setOpening(false)
                button.text = "Mở điểm danh"
                return@launch
            }
            if (position == null) {
                Toast.makeText(
                    requireContext(),
                    "Không lấy được vị trí của bạn nên phiên này không kiểm tra vị trí sinh viên.",
                    Toast.LENGTH_LONG
                ).show()
            }
            try {
                val session = repository.open(
                    classId = c.id,
                    lateAfterMinutes = lateAfterMinutes,
                    durationMinutes = 15,
                    location = position?.location,
                    radiusMeters = CheckInRules.MAX_DISTANCE_METERS,
                )
                opening = false
                openQrScreen(c, session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(requireContext(), e.userMessage(), Toast.LENGTH_LONG).show()
                setOpening(false)
                button.text = "Mở điểm danh"
            }
        }
    }

    private fun openQrScreen(c: ApiClass, session: ApiSession) {
        val fragment = TeacherQrCodeFragment.newInstance(
            sessionId = session.id,
            className = c.name,
            academicYear = c.academicYear,
            requireLocation = session.requireLocation,
            radiusMeters = session.radiusMeters,
            lateAfterMinutes = session.lateAfterMinutes,
        )
        parentFragmentManager.beginTransaction()
            .replace(R.id.teacherFragmentContainer, fragment)
            .addToBackStack(null)
            .commit()
    }
}
