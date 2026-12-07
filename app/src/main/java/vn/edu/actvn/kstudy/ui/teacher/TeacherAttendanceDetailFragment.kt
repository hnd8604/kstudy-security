package vn.edu.actvn.kstudy.ui.teacher

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.text.InputFilter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.ui.adapter.AttendanceRecordAdapter
import vn.edu.actvn.kstudy.viewmodel.TeacherViewModel

class TeacherAttendanceDetailFragment : Fragment() {

    private var sessionId: String = ""
    private var className: String = ""
    private var academicYear: String = ""

    private lateinit var viewModel: TeacherViewModel
    private lateinit var adapter: AttendanceRecordAdapter

    companion object {
        fun newInstance(sessionId: String, className: String, academicYear: String): TeacherAttendanceDetailFragment {
            return TeacherAttendanceDetailFragment().apply {
                arguments = Bundle().apply {
                    putString("sessionId", sessionId)
                    putString("className", className)
                    putString("academicYear", academicYear)
                }
            }
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        arguments?.let {
            sessionId = it.getString("sessionId") ?: ""
            className = it.getString("className") ?: ""
            academicYear = it.getString("academicYear") ?: ""
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        saved: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_teacher_attendance_detail, container, false)

        viewModel = ViewModelProvider(this)[TeacherViewModel::class.java]

        val tvTitle = view.findViewById<TextView>(R.id.tvManualClassTitle)
        tvTitle.text = "$className ($academicYear)"

        val btnBack = view.findViewById<View>(R.id.btnBackAttendanceDetail)
        btnBack.setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        val rv = view.findViewById<RecyclerView>(R.id.rvManualAttendance)
        rv.layoutManager = LinearLayoutManager(requireContext())

        // Sửa tay phải kèm lý do; server ghi trạng thái mới + lý do vào audit
        adapter = AttendanceRecordAdapter(emptyList()) { record, newStatus ->
            askReason(record.studentName) { reason ->
                viewModel.updateRecordStatus(sessionId, record.studentId, newStatus, reason)
            }
        }
        rv.adapter = adapter

        val btnSave = view.findViewById<Button>(R.id.btnSaveManual)
        btnSave.setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        viewModel.records.observe(viewLifecycleOwner) { records ->
            adapter.updateList(records)
        }

        viewModel.operationResult.observe(viewLifecycleOwner) { (success, message) ->
            if (!success) Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
        }

        viewModel.loadRecordsForSession(sessionId)

        return view
    }

    private fun askReason(studentName: String, onReason: (String) -> Unit) {
        val context = requireContext()
        val input = EditText(context).apply {
            hint = "Lý do sửa (3-500 ký tự)"
            filters = arrayOf(InputFilter.LengthFilter(500))
        }
        val holder = FrameLayout(context).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("Sửa điểm danh: $studentName")
            .setView(holder)
            .setPositiveButton("Lưu", null)
            .setNegativeButton("Hủy", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val reason = input.text.toString().trim()
                if (reason.length < TeacherViewModel.MIN_REASON) {
                    input.error = "Lý do cần ít nhất ${TeacherViewModel.MIN_REASON} ký tự"
                } else {
                    onReason(reason)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }
}
