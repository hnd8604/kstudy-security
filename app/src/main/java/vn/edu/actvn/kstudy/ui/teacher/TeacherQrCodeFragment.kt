package vn.edu.actvn.kstudy.ui.teacher

import android.app.Dialog
import android.os.Bundle
import android.text.InputFilter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.data.model.AttendanceRecord
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.SessionCode
import vn.edu.actvn.kstudy.data.remote.StudentAttendance
import vn.edu.actvn.kstudy.data.remote.userMessage
import vn.edu.actvn.kstudy.data.repository.SecureSessionRepository
import vn.edu.actvn.kstudy.security.SecureScreen
import vn.edu.actvn.kstudy.ui.adapter.AttendanceRecordAdapter
import vn.edu.actvn.kstudy.ui.common.QrView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Màn hình phiên điểm danh của giảng viên. Mã QR (có chữ ký HMAC, đổi mỗi 15 giây) và PIN lấy từ server;
// hết hạn thì gọi lại. FLAG_SECURE chặn chụp màn hình để mã không bị chụp gửi cho người vắng mặt.
class TeacherQrCodeFragment : Fragment() {

    private val repository = SecureSessionRepository()

    private var sessionId: Long = 0
    private var className: String = ""
    private var academicYear: String = ""
    private var requireLocation: Boolean = false
    private var radiusMeters: Int = 0
    private var lateAfterMinutes: Int = 0

    // Mọi nơi đang hiện mã: thẻ trên màn hình, và hộp thoại toàn màn hình khi đang mở
    private class CodeViews(val qr: QrView, val code: TextView, val countdown: TextView)

    private var cardViews: CodeViews? = null
    private var dialogViews: CodeViews? = null
    private var currentCode: SessionCode? = null
    private var secondsLeft: Long = 0
    private var loops: List<Job> = emptyList()
    // Số sinh viên chưa điểm danh theo lần tải danh sách gần nhất (null: chưa tải được), dùng cho hộp thoại đóng phiên
    private var unmarkedCount: Int? = null
    private lateinit var adapter: AttendanceRecordAdapter

    companion object {
        private val TIME = DateTimeFormatter.ofPattern("HH:mm")

        fun newInstance(
            sessionId: Long,
            className: String,
            academicYear: String,
            requireLocation: Boolean,
            radiusMeters: Int,
            lateAfterMinutes: Int,
        ): TeacherQrCodeFragment = TeacherQrCodeFragment().apply {
            arguments = Bundle().apply {
                putLong("sessionId", sessionId)
                putString("className", className)
                putString("academicYear", academicYear)
                putBoolean("requireLocation", requireLocation)
                putInt("radiusMeters", radiusMeters)
                putInt("lateAfterMinutes", lateAfterMinutes)
            }
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        SecureScreen.protect(this)
        arguments?.let {
            sessionId = it.getLong("sessionId")
            className = it.getString("className").orEmpty()
            academicYear = it.getString("academicYear").orEmpty()
            requireLocation = it.getBoolean("requireLocation")
            radiusMeters = it.getInt("radiusMeters")
            lateAfterMinutes = it.getInt("lateAfterMinutes")
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, saved: Bundle?): View {
        val view = inflater.inflate(R.layout.fragment_teacher_qr_code, container, false)

        view.findViewById<TextView>(R.id.tvQrClassTitle).text = "$className ($academicYear)"
        cardViews = CodeViews(
            qr = view.findViewById(R.id.qrView),
            code = view.findViewById(R.id.tvManualCode),
            countdown = view.findViewById(R.id.tvQrCountdown),
        )
        view.findViewById<View>(R.id.btnBackQrCode).setOnClickListener { parentFragmentManager.popBackStack() }
        view.findViewById<Button>(R.id.btnZoomQr).setOnClickListener { showFullScreenQrDialog() }

        val locationRule = if (requireLocation) "Vị trí: trong bán kính $radiusMeters m (máy chủ kiểm tra)"
        else "Vị trí: không kiểm tra (chưa lấy được vị trí của giảng viên)"
        val lateRule = if (lateAfterMinutes > 0) " • Đi muộn: quét sau $lateAfterMinutes phút" else ""
        view.findViewById<TextView>(R.id.tvQrRules).text = locationRule + lateRule

        val rv = view.findViewById<RecyclerView>(R.id.rvQrManualAttendance)
        rv.layoutManager = LinearLayoutManager(requireContext())
        adapter = AttendanceRecordAdapter(emptyList()) { record, newStatus -> askReasonAndAdjust(record, newStatus) }
        rv.adapter = adapter

        view.findViewById<Button>(R.id.btnEndSession).setOnClickListener { confirmCloseSession(it as Button) }
        return view
    }

    override fun onStart() {
        super.onStart()
        val scope = viewLifecycleOwner.lifecycleScope
        loops = listOf(
            scope.launch { codeLoop() },
            scope.launch { countdownLoop() },
            scope.launch { recordsLoop() },
        )
    }

    // Dừng gọi server khi màn hình không hiện (tiết kiệm hạn mức request của tài khoản)
    override fun onStop() {
        loops.forEach { it.cancel() }
        loops = emptyList()
        super.onStop()
    }

    override fun onDestroyView() {
        cardViews = null
        super.onDestroyView()
    }

    private suspend fun codeLoop() {
        while (currentCoroutineIsActive()) {
            val wait = try {
                val code = repository.code(sessionId)
                showCode(code)
                // Gọi lại ngay sau khi mã hiện tại hết hạn
                code.validForSeconds.coerceIn(1, 60) * 1000 + 300
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (e.httpStatus in 400..499 && e.httpStatus != 429) {
                    // Phiên đã đóng/hết hạn hoặc không còn quyền: thôi hiện mã
                    showCode(null)
                    cardViews?.countdown?.text = e.message
                    return
                }
                cardViews?.countdown?.text = e.message
                5_000L
            } catch (e: Exception) {
                // Phản hồi hỏng (JSON sai...): không crash, thử lại sau
                cardViews?.countdown?.text = e.userMessage()
                5_000L
            }
            delay(wait)
        }
    }

    private suspend fun countdownLoop() {
        while (currentCoroutineIsActive()) {
            if (currentCode != null) {
                val text = "Tự đổi sau ${secondsLeft.coerceAtLeast(0)} giây"
                listOfNotNull(cardViews, dialogViews).forEach { it.countdown.text = text }
                secondsLeft--
            }
            delay(1_000)
        }
    }

    private suspend fun recordsLoop() {
        while (currentCoroutineIsActive()) {
            refreshRecords()
            delay(3_000)
        }
    }

    private suspend fun currentCoroutineIsActive(): Boolean = kotlin.coroutines.coroutineContext.isActive

    private suspend fun refreshRecords() {
        val view = view ?: return
        try {
            val records = repository.records(sessionId)
            val present = records.count { it.status == "PRESENT" || it.status == "LATE" }
            unmarkedCount = records.count { it.status == null }
            view.findViewById<TextView>(R.id.tvQrStats).text = "Đã điểm danh: $present / ${records.size} sinh viên"
            view.findViewById<ProgressBar>(R.id.pbQrProgress).apply {
                max = records.size
                progress = present
            }
            adapter.updateList(records.map { it.toRecord() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Lần sau thử lại; lỗi mã đã hiện ở phần mã QR. Không giữ số chưa điểm danh cũ cho hộp thoại đóng phiên
            unmarkedCount = null
        }
    }

    private fun StudentAttendance.toRecord() = AttendanceRecord(
        id = studentId.toString(),
        sessionId = sessionId.toString(),
        studentId = studentId.toString(),
        studentName = fullName,
        studentCode = studentCode,
        status = status.orEmpty(),
        timeMarked = checkedInAt?.let { runCatching { TIME.format(Instant.parse(it).atZone(ZoneId.systemDefault())) }.getOrNull() } ?: "-",
    )

    // Sửa tay bắt buộc có lý do: server lưu vào audit log cùng giá trị cũ/mới
    private fun askReasonAndAdjust(record: AttendanceRecord, newStatus: String) {
        val input = EditText(requireContext()).apply {
            hint = "Lý do (ít nhất 3 ký tự)"
            filters = arrayOf(InputFilter.LengthFilter(500))
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Sửa điểm danh: ${record.studentName}")
            .setView(input)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Lưu") { _, _ ->
                val reason = input.text.toString().trim()
                if (reason.length < 3) {
                    Toast.makeText(requireContext(), "Cần ghi lý do (ít nhất 3 ký tự)", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        repository.adjust(sessionId, record.studentId.toLong(), newStatus, reason)
                        refreshRecords()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Toast.makeText(requireContext(), e.userMessage(), Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    // Đóng phiên không hoàn tác được (sinh viên chưa điểm danh bị ghi vắng và nhận thông báo) nên hỏi lại trước
    private fun confirmCloseSession(button: Button) {
        val unmarked = unmarkedCount
        val message = if (unmarked != null && unmarked > 0) {
            "Còn $unmarked sinh viên chưa điểm danh sẽ bị ghi vắng. Sau khi đóng, sinh viên không quét mã được nữa."
        } else {
            "Sau khi đóng, sinh viên không quét mã được nữa; ai chưa điểm danh sẽ bị ghi vắng."
        }
        // Tắt nút trong lúc hộp thoại mở để bấm hai lần không mở hai hộp thoại / gửi đóng phiên hai lần
        button.isEnabled = false
        var confirmed = false
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Chốt danh sách và đóng phiên?")
            .setMessage(message)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Đóng phiên") { _, _ ->
                confirmed = true
                if (view != null) closeSession(button)
            }
            .setOnDismissListener { if (!confirmed) button.isEnabled = true }
            .show()
    }

    private fun closeSession(button: Button) {
        button.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                repository.close(sessionId)
                Toast.makeText(requireContext(), "Đã đóng phiên điểm danh!", Toast.LENGTH_SHORT).show()
                parentFragmentManager.popBackStack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                button.isEnabled = true
                Toast.makeText(requireContext(), e.userMessage(), Toast.LENGTH_LONG).show()
            }
        }
    }

    // Vẽ lại QR chỉ khi mã thật sự đổi
    private fun showCode(code: SessionCode?) {
        val changed = code?.qrToken != currentCode?.qrToken
        currentCode = code
        secondsLeft = code?.validForSeconds ?: 0
        for (views in listOfNotNull(cardViews, dialogViews)) {
            if (code == null) {
                views.code.text = "—"
            } else if (changed || views.code.text.toString() != code.pin) {
                views.qr.setQrCodeText(code.qrToken)
                views.code.text = code.pin
            }
        }
    }

    private fun showFullScreenQrDialog() {
        val dialog = Dialog(requireContext(), android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setContentView(R.layout.dialog_full_screen_qr)
        SecureScreen.protect(dialog)
        dialogViews = CodeViews(
            qr = dialog.findViewById(R.id.dialogQrView),
            code = dialog.findViewById(R.id.dialogTvCode),
            countdown = dialog.findViewById(R.id.dialogTvCountdown),
        )
        currentCode?.let { code ->
            dialogViews?.qr?.setQrCodeText(code.qrToken)
            dialogViews?.code?.text = code.pin
        }
        dialog.findViewById<View>(R.id.btnDismissDialog).setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener { dialogViews = null }
        dialog.show()
    }
}
