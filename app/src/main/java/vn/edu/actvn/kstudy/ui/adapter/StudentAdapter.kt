package vn.edu.actvn.kstudy.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.core.content.ContextCompat
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.data.model.Student
import vn.edu.actvn.kstudy.util.TempPasswordLabel

class StudentAdapter(
    private var list: List<Student>,
    private val onEditClick: ((Student) -> Unit)? = null,
    private val onDeleteClick: ((Student) -> Unit)? = null,
    private val onActionClick: ((Student) -> Unit)? = null,
    private val actionText: String? = null,
    // Chỉ màn quản lý sinh viên của admin truyền hàm này: mở danh sách thiết bị của sinh viên
    private val onDevicesClick: ((Student) -> Unit)? = null
) : RecyclerView.Adapter<StudentAdapter.ViewHolder>() {

    fun updateList(newList: List<Student>) {
        list = newList
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_student, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val student = list[position]
        holder.bind(student, onEditClick, onDeleteClick, onActionClick, actionText, onDevicesClick)
    }

    override fun getItemCount(): Int = list.size

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val tvName: TextView = view.findViewById(R.id.tvStudentName)
        private val tvCode: TextView = view.findViewById(R.id.tvStudentCode)
        private val tvClass: TextView = view.findViewById(R.id.tvStudentClass)
        private val tvPhone: TextView = view.findViewById(R.id.tvStudentPhone)
        private val btnEdit: Button = view.findViewById(R.id.btnEditStudent)
        private val btnDelete: Button = view.findViewById(R.id.btnDeleteStudent)
        private val btnAction: Button = view.findViewById(R.id.btnActionStudent)
        private val tvInitials: TextView = view.findViewById(R.id.tvStudentInitials)
        private val actions: View = view.findViewById(R.id.layoutStudentActions)
        private val btnDevices: Button = view.findViewById(R.id.btnDevicesStudent)
        private val tvTempPassword: TextView = view.findViewById(R.id.tvStudentTempPassword)

        fun bind(
            student: Student,
            onEdit: ((Student) -> Unit)?,
            onDelete: ((Student) -> Unit)?,
            onAction: ((Student) -> Unit)?,
            actionLabel: String?,
            onDevices: ((Student) -> Unit)?
        ) {
            // Tài khoản bị khóa (thay cho xóa) hiện rõ, nút "Xóa" đổi thành "Mở khóa"
            tvName.text = if (student.enabled) student.name else "${student.name} (Đã khóa)"
            btnDelete.text = if (student.enabled) "Khóa" else "Mở khóa"
            tvCode.text = "Mã: ${student.studentCode}"
            tvClass.text = "Lớp: ${student.className}"
            tvPhone.text = "SĐT: ${student.phone.ifBlank { "N/A" }}"

            // initials
            val initials = if (student.name.isNotBlank()) {
                val parts = student.name.split(" ")
                if (parts.size >= 2) {
                    "${parts[parts.size - 2].take(1)}${parts.last().take(1)}"
                } else {
                    student.name.take(2)
                }
            } else {
                "HS"
            }
            tvInitials.text = initials.uppercase()

            // Admin edit/delete buttons
            if (onEdit != null && onDelete != null) {
                btnEdit.visibility = View.VISIBLE
                btnDelete.visibility = View.VISIBLE
                btnEdit.setOnClickListener { onEdit(student) }
                btnDelete.setOnClickListener { onDelete(student) }
            } else {
                btnEdit.visibility = View.GONE
                btnDelete.visibility = View.GONE
            }

            // Custom context action (e.g. Enroll/Unenroll)
            if (onAction != null && actionLabel != null) {
                btnAction.visibility = View.VISIBLE
                btnAction.text = actionLabel
                btnAction.setOnClickListener { onAction(student) }

                // A removal is written in the error colour, any other action in the primary one
                val context = btnAction.context
                val isRemoval = actionLabel.contains("Xóa", ignoreCase = true)
                btnAction.setTextColor(
                    ContextCompat.getColorStateList(context, if (isRemoval) R.color.danger_text else R.color.primary)
                )
            } else {
                btnAction.visibility = View.GONE
            }

            // Hạn của mật khẩu tạm (chỉ admin thấy, vì chỉ /api/admin/users trả temporaryPasswordExpiresAt)
            val tempLabel = TempPasswordLabel.of(student.tempPasswordExpiresAt, System.currentTimeMillis())
            tvTempPassword.text = tempLabel.orEmpty()
            tvTempPassword.visibility = if (tempLabel == null) View.GONE else View.VISIBLE

            if (onDevices != null) {
                btnDevices.visibility = View.VISIBLE
                btnDevices.setOnClickListener { onDevices(student) }
            } else {
                btnDevices.visibility = View.GONE
            }

            // Hàng chỉ xem (danh sách lớp giáo viên thấy) không có nút nào nên bỏ cả hàng hành động
            val hasActions = btnEdit.visibility == View.VISIBLE || btnAction.visibility == View.VISIBLE ||
                btnDevices.visibility == View.VISIBLE
            actions.visibility = if (hasActions) View.VISIBLE else View.GONE
        }
    }
}
