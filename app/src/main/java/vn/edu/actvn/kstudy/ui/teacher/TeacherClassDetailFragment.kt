package vn.edu.actvn.kstudy.ui.teacher

import vn.edu.actvn.kstudy.security.SecureScreen
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.text.InputFilter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import vn.edu.actvn.kstudy.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import vn.edu.actvn.kstudy.data.model.LeaveRequest
import vn.edu.actvn.kstudy.data.model.LeaveStatus
import vn.edu.actvn.kstudy.ui.adapter.StudentAdapter
import vn.edu.actvn.kstudy.ui.common.AttendanceViews
import vn.edu.actvn.kstudy.ui.common.LeaveAttachmentOpener
import vn.edu.actvn.kstudy.util.ScheduleUtils
import vn.edu.actvn.kstudy.viewmodel.TeacherViewModel

class TeacherClassDetailFragment : Fragment() {

    private var classId: String = ""
    private var className: String = ""
    private var academicYear: String = ""
    private var schedule: String = ""

    private lateinit var viewModel: TeacherViewModel
    private val attachmentOpener = LeaveAttachmentOpener(this)
    private lateinit var studentAdapter: StudentAdapter


    companion object {
        fun newInstance(
            classId: String, className: String, academicYear: String, schedule: String
        ): TeacherClassDetailFragment {
            return TeacherClassDetailFragment().apply {
                arguments = Bundle().apply {
                    putString("classId", classId)
                    putString("className", className)
                    putString("academicYear", academicYear)
                    putString("schedule", schedule)
                }
            }
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        // Đơn nghỉ có lý do/minh chứng (có thể là dữ liệu sức khỏe): chặn chụp màn hình và ảnh đa nhiệm
        SecureScreen.protect(this)
        arguments?.let {
            classId = it.getString("classId") ?: ""
            className = it.getString("className") ?: ""
            academicYear = it.getString("academicYear") ?: ""
            schedule = it.getString("schedule") ?: ""
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        saved: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_teacher_class_detail, container, false)

        viewModel = ViewModelProvider(this)[TeacherViewModel::class.java]

        val tvSubject = view.findViewById<TextView>(R.id.tvDetailSubject)
        val tvInfo = view.findViewById<TextView>(R.id.tvDetailClassInfo)
        
        tvSubject.text = className
        tvInfo.text = "Năm học: $academicYear • Sĩ số: -- học sinh"

        val btnBack = view.findViewById<View>(R.id.btnBackClassDetail)
        btnBack.setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        val layoutNoActive = view.findViewById<View>(R.id.layoutNoActiveSession)
        val layoutActive = view.findViewById<View>(R.id.layoutActiveSession)
        val btnCreate = view.findViewById<Button>(R.id.btnCreateSession)
        val btnOpenActive = view.findViewById<Button>(R.id.btnOpenActiveSession)
        val tvScheduleHint = view.findViewById<TextView>(R.id.tvScheduleHint)
        val layoutSessionHistoryHeader = view.findViewById<LinearLayout>(R.id.layoutSessionHistoryHeader)
        val ivSessionHistoryToggle = view.findViewById<ImageView>(R.id.ivSessionHistoryToggle)
        val layoutSessionHistory = view.findViewById<LinearLayout>(R.id.layoutSessionHistory)

        layoutSessionHistoryHeader.setOnClickListener {
            val expand = layoutSessionHistory.visibility != View.VISIBLE
            layoutSessionHistory.visibility = if (expand) View.VISIBLE else View.GONE
            ivSessionHistoryToggle.rotation = if (expand) 0f else -90f
        }

        val rv = view.findViewById<RecyclerView>(R.id.rvClassDetailStudents)
        rv.layoutManager = LinearLayoutManager(requireContext())
        studentAdapter = StudentAdapter(emptyList())
        rv.adapter = studentAdapter

        val canOpenNow = ScheduleUtils.isWithinScheduledTime(schedule)
        btnCreate.isEnabled = canOpenNow
        tvScheduleHint.text = if (schedule.isBlank()) {
            "Lớp học chưa có lịch học cụ thể."
        } else if (canOpenNow) {
            "Lịch học: $schedule • Đang trong giờ học, có thể mở điểm danh."
        } else {
            "Lịch học: $schedule • Chỉ có thể mở điểm danh trong khung giờ học."
        }

        // Phiên điểm danh mở trên backend (mã QR/PIN do server ký)
        btnCreate.setOnClickListener { openSecureSession(allowOpen = canOpenNow) }
        btnOpenActive.setOnClickListener { openSecureSession(allowOpen = canOpenNow) }

        val tvLeaveRequestsTitle = view.findViewById<TextView>(R.id.tvLeaveRequestsTitle)
        val layoutLeaveRequests = view.findViewById<LinearLayout>(R.id.layoutLeaveRequests)
        viewModel.leaveRequests.observe(viewLifecycleOwner) { requests ->
            val pending = requests.count { it.status == LeaveStatus.PENDING }
            tvLeaveRequestsTitle.text =
                if (pending > 0) "Đơn xin nghỉ phép ($pending chờ duyệt)" else "Đơn xin nghỉ phép"
            layoutLeaveRequests.removeAllViews()
            if (requests.isEmpty()) {
                AttendanceViews.addEmptyNote(layoutLeaveRequests, "Chưa có đơn xin nghỉ nào.")
            }
            for (request in requests) {
                AttendanceViews.addLeaveRequest(
                    layoutLeaveRequests, request, forTeacher = true,
                    onOpenAttachment = { attachment -> attachmentOpener.open(request, attachment) }
                ) { approve ->
                    if (approve) viewModel.decideLeaveRequest(request, true) else askRejectNote(request)
                }
            }
        }

        view.findViewById<View>(R.id.btnOpenClassStats).setOnClickListener {
            val fragment = TeacherClassStatsFragment.newInstance(classId, className)
            parentFragmentManager.beginTransaction()
                .replace(R.id.teacherFragmentContainer, fragment)
                .addToBackStack(null)
                .commit()
        }

        viewModel.activeSession.observe(viewLifecycleOwner) { sess ->
            if (sess != null) {
                layoutNoActive.visibility = View.GONE
                layoutActive.visibility = View.VISIBLE
            } else {
                layoutNoActive.visibility = View.VISIBLE
                layoutActive.visibility = View.GONE
            }
        }

        viewModel.classStudents.observe(viewLifecycleOwner) { students ->
            studentAdapter.updateList(students)
            tvInfo.text = "Năm học: $academicYear • Sĩ số: ${students.size} học sinh"
        }

        viewModel.operationResult.observe(viewLifecycleOwner) { (success, message) ->
            if (!success) {
                Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
            }
        }

        viewModel.pastSessions.observe(viewLifecycleOwner) { sessions ->
            layoutSessionHistory.removeAllViews()
            if (sessions.isEmpty()) {
                AttendanceViews.addEmptyNote(layoutSessionHistory, "Chưa có phiên điểm danh nào trước đó.")
            } else {
                for (session in sessions) {
                    val item = LayoutInflater.from(requireContext())
                        .inflate(R.layout.item_session_history, layoutSessionHistory, false)
                    item.findViewById<TextView>(R.id.tvSessionHistoryDate).text = "Ngày ${session.date}"
                    item.findViewById<TextView>(R.id.tvSessionHistorySummary).text = "Chạm để xem/chỉnh sửa"
                    item.setOnClickListener {
                        val fragment = TeacherAttendanceDetailFragment.newInstance(session.id, className, academicYear)
                        parentFragmentManager.beginTransaction()
                            .replace(R.id.teacherFragmentContainer, fragment)
                            .addToBackStack(null)
                            .commit()
                    }
                    layoutSessionHistory.addView(item)
                }
            }
        }

        viewModel.loadClassStudents(classId)
        viewModel.loadActiveSession(classId)
        viewModel.loadPastSessions(classId)
        viewModel.loadLeaveRequests(classId)

        return view
    }

    // Từ chối đơn bắt buộc có ghi chú (server lưu và học sinh xem được)
    private fun askRejectNote(request: LeaveRequest) {
        val context = requireContext()
        val input = EditText(context).apply {
            hint = "Lý do từ chối"
            filters = arrayOf(InputFilter.LengthFilter(500))
        }
        val holder = FrameLayout(context).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("Từ chối đơn xin nghỉ")
            .setView(holder)
            .setPositiveButton("Từ chối", null)
            .setNegativeButton("Hủy", null)
            .create()
        // Ghi chú từ chối nói về lý do nghỉ (có thể là dữ liệu sức khỏe): không cho chụp/quay hộp thoại này
        SecureScreen.protect(dialog)
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val note = input.text.toString().trim()
                if (note.isEmpty()) {
                    input.error = "Vui lòng nhập lý do từ chối"
                } else {
                    viewModel.decideLeaveRequest(request, false, note)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    // Quay lại màn (kể cả sau khi xem minh chứng ở app khác): dọn các tệp minh chứng tạm đã cũ
    override fun onStart() {
        super.onStart()
        attachmentOpener.clearOld()
    }

    // Khung giờ học vẫn do lịch của lớp quyết định: ngoài giờ chỉ xem lại được phiên đang mở trên máy chủ
    private fun openSecureSession(allowOpen: Boolean) {
        parentFragmentManager.beginTransaction()
            .replace(R.id.teacherFragmentContainer, TeacherSessionStartFragment.newInstance(className, allowOpen))
            .addToBackStack(null)
            .commit()
    }
}
