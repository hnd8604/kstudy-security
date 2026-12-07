package vn.edu.actvn.kstudy.ui.student

import vn.edu.actvn.kstudy.security.SecureScreen
import android.app.DatePickerDialog
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.ui.common.LeaveAttachmentOpener
import vn.edu.actvn.kstudy.util.AttachmentRules
import vn.edu.actvn.kstudy.util.AttachmentSelection
import vn.edu.actvn.kstudy.ui.adapter.AttendanceHistoryAdapter
import vn.edu.actvn.kstudy.ui.common.AttendanceViews
import vn.edu.actvn.kstudy.ui.common.FormFields
import vn.edu.actvn.kstudy.util.LeaveRequestRules
import vn.edu.actvn.kstudy.ui.common.showErrorsOf
import vn.edu.actvn.kstudy.viewmodel.StudentViewModel
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class StudentClassDetailFragment : Fragment() {

    private var studentId: String = ""
    private var classId: String = ""
    private var className: String = ""
    private var academicYear: String = ""

    private lateinit var viewModel: StudentViewModel
    private lateinit var historyAdapter: AttendanceHistoryAdapter

    companion object {
        fun newInstance(
            studentId: String,
            classId: String,
            className: String,
            academicYear: String
        ): StudentClassDetailFragment {
            return StudentClassDetailFragment().apply {
                arguments = Bundle().apply {
                    putString("studentId", studentId)
                    putString("classId", classId)
                    putString("className", className)
                    putString("academicYear", academicYear)
                }
            }
        }
    }

    // Minh chứng đã chọn cho đơn đang soạn (đã kiểm loại + dung lượng); mất khi đóng hộp thoại.
    // Đọc tệp chạy ngầm: nút "Gửi đơn" bị khóa lúc đang đọc và kết quả của hộp thoại cũ bị bỏ (xem AttachmentSelection).
    private val selection = AttachmentSelection()
    private var attachmentsLabel: TextView? = null
    private var submitButton: android.widget.Button? = null
    private val attachmentOpener = LeaveAttachmentOpener(this)

    // Trình chọn tệp của hệ thống (Storage Access Framework): không cần xin quyền bộ nhớ
    private val pickAttachments = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onAttachmentsPicked(uris)
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        // Đơn nghỉ có lý do/minh chứng (có thể là dữ liệu sức khỏe): chặn chụp màn hình và ảnh đa nhiệm
        SecureScreen.protect(this)
        arguments?.let {
            studentId = it.getString("studentId") ?: ""
            classId = it.getString("classId") ?: ""
            className = it.getString("className") ?: ""
            academicYear = it.getString("academicYear") ?: ""
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        saved: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_student_class_detail, container, false)

        viewModel = ViewModelProvider(this)[StudentViewModel::class.java]
        showErrorsOf(viewModel)

        val tvSubject = view.findViewById<TextView>(R.id.tvStudentDetailSubject)
        val tvInfo = view.findViewById<TextView>(R.id.tvStudentDetailClassInfo)
        val btnBack = view.findViewById<View>(R.id.btnBackStudentDetail)

        btnBack.setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        tvSubject.text = className
        tvInfo.text = "Năm học: $academicYear"

        val tvRate = view.findViewById<TextView>(R.id.tvStudentDetailRate)
        val tvPresent = view.findViewById<TextView>(R.id.tvStudentDetailPresentCount)
        val tvAbsent = view.findViewById<TextView>(R.id.tvStudentDetailAbsentCount)

        val rv = view.findViewById<RecyclerView>(R.id.rvStudentClassHistory)
        rv.layoutManager = LinearLayoutManager(requireContext())
        historyAdapter = AttendanceHistoryAdapter(emptyList())
        rv.adapter = historyAdapter

        val tvHistoryEmpty = view.findViewById<View>(R.id.tvStudentClassHistoryEmpty)

        viewModel.history.observe(viewLifecycleOwner) { history ->
            historyAdapter.updateList(history)
            tvHistoryEmpty.visibility = if (history.isEmpty()) View.VISIBLE else View.GONE

            val total = history.size
            if (total > 0) {
                val present = history.filter { it.status == "PRESENT" }.size
                val late = history.filter { it.status == "LATE" }.size
                val absent = history.filter { it.status == "ABSENT" }.size
                val rate = ((present + late) * 100) / total

                tvRate.text = "$rate%"
                tvPresent.text = "$present"
                tvAbsent.text = "$absent"
            } else {
                tvRate.text = "100%"
                tvPresent.text = "0"
                tvAbsent.text = "0"
            }
        }

        val layoutLeaveRequests = view.findViewById<LinearLayout>(R.id.layoutStudentLeaveRequests)
        view.findViewById<View>(R.id.btnRequestLeave).setOnClickListener {
            showLeaveRequestDialog()
        }

        viewModel.leaveRequests.observe(viewLifecycleOwner) { requests ->
            layoutLeaveRequests.removeAllViews()
            if (requests.isEmpty()) {
                AttendanceViews.addEmptyNote(layoutLeaveRequests, "Bạn chưa gửi đơn xin nghỉ nào cho lớp này.")
            }
            for (request in requests) {
                AttendanceViews.addLeaveRequest(
                    layoutLeaveRequests, request, forTeacher = false,
                    onOpenAttachment = { attachment -> attachmentOpener.open(request, attachment) }
                )
            }
        }

        viewModel.leaveResult.observe(viewLifecycleOwner) { result ->
            if (result != null) {
                Toast.makeText(requireContext(), result.second, Toast.LENGTH_LONG).show()
                viewModel.clearLeaveResult()
            }
        }

        viewModel.loadHistory(studentId, classId)
        viewModel.loadLeaveRequests(studentId, classId)

        return view
    }

    // A request is for one day of this class; it may be sent before the lesson or afterwards
    private fun showLeaveRequestDialog() {
        val content = layoutInflater.inflate(R.layout.dialog_leave_request, null)
        val etDate = content.findViewById<EditText>(R.id.etLeaveDate)
        val tilReason = content.findViewById<TextInputLayout>(R.id.tilLeaveReason)
        val etReason = content.findViewById<EditText>(R.id.etLeaveReason)

        val formatter = SimpleDateFormat(LeaveRequestRules.DATE_PATTERN, Locale.US)
        val day = Calendar.getInstance()
        etDate.setText(formatter.format(day.time))
        etDate.setOnClickListener {
            DatePickerDialog(
                requireContext(),
                { _, year, month, dayOfMonth ->
                    day.set(year, month, dayOfMonth)
                    etDate.setText(formatter.format(day.time))
                },
                day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH)
            ).show()
        }

        selection.reset()
        attachmentsLabel = content.findViewById(R.id.tvLeaveAttachments)
        content.findViewById<View>(R.id.btnPickAttachments).setOnClickListener {
            pickAttachments.launch(AttachmentRules.ALLOWED_TYPES)
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Xin nghỉ phép • $className")
            .setView(content)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Gửi đơn", null)
            .setOnDismissListener {
                attachmentsLabel = null
                submitButton = null
                selection.reset()
            }
            .show()
        // Lý do nghỉ có thể là dữ liệu sức khỏe: không cho chụp/quay hộp thoại này
        SecureScreen.protect(dialog)
        FormFields.clearErrorOnEdit(tilReason)
        submitButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        // Set after show() so that an empty reason keeps the dialog open instead of closing it
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val reason = etReason.text.toString().trim()
            if (!selection.canSubmit) {
                attachmentsLabel?.text = "Đang đọc tệp, vui lòng chờ một chút"
            } else if (reason.isEmpty()) {
                FormFields.setError(tilReason, "Vui lòng nhập lý do xin nghỉ")
            } else {
                viewModel.submitLeaveRequest(studentId, classId, etDate.text.toString(), reason, selection.files)
                dialog.dismiss()
            }
        }
    }

    // Đọc và kiểm từng tệp đã chọn TRƯỚC khi gửi: tối đa 3 tệp, mỗi tệp JPEG/PNG/PDF và <= 5 MB.
    // Một tệp sai thì bỏ cả lượt chọn và báo lý do (không gửi tệp không hợp lệ lên server).
    private fun onAttachmentsPicked(uris: List<Uri>) {
        val tooMany = AttachmentRules.problemWithCount(uris.size)
        if (tooMany != null) {
            selection.reset()
            attachmentsLabel?.text = tooMany
            submitButton?.isEnabled = true
            return
        }
        val token = selection.startReading()
        attachmentsLabel?.text = "Đang đọc tệp..."
        submitButton?.isEnabled = false
        val resolver = requireContext().applicationContext.contentResolver
        viewLifecycleOwner.lifecycleScope.launch {
            val checked = withContext(Dispatchers.IO) {
                uris.mapIndexed { index, uri ->
                    val bytes = try {
                        resolver.openInputStream(uri)?.use { AttachmentRules.readCapped(it) }
                    } catch (e: IOException) {
                        ByteArray(0)
                    } catch (e: SecurityException) {
                        ByteArray(0)
                    }
                    AttachmentRules.check(resolver.getType(uri), bytes, index)
                }
            }
            val problem = checked.firstNotNullOfOrNull { it.problem }
            val parts = if (problem != null) emptyList() else checked.mapNotNull { it.part }
            // Hộp thoại đã đóng/mở lại hoặc đã chọn lượt khác: bỏ kết quả này, không đụng tới giao diện
            if (!selection.finish(token, parts)) return@launch
            submitButton?.isEnabled = true
            attachmentsLabel?.text = problem
                ?: ("Đã chọn ${parts.size} tệp: " + parts.joinToString(", ") { it.fileName })
        }
    }

    // Quay lại màn (kể cả sau khi xem minh chứng ở app khác): dọn các tệp minh chứng tạm đã cũ
    override fun onStart() {
        super.onStart()
        attachmentOpener.clearOld()
    }
}
