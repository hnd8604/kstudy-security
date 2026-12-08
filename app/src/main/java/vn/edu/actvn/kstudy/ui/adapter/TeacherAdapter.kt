package vn.edu.actvn.kstudy.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.data.model.Teacher
import vn.edu.actvn.kstudy.util.TempPasswordLabel

class TeacherAdapter(
    private var list: List<Teacher>,
    private val onEditClick: (Teacher) -> Unit,
    private val onDeleteClick: (Teacher) -> Unit,
    private val onResetPasswordClick: (Teacher) -> Unit
) : RecyclerView.Adapter<TeacherAdapter.ViewHolder>() {

    fun updateList(newList: List<Teacher>) {
        list = newList
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_teacher, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val teacher = list[position]
        holder.bind(teacher, onEditClick, onDeleteClick, onResetPasswordClick)
    }

    override fun getItemCount(): Int = list.size

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val tvName: TextView = view.findViewById(R.id.tvTeacherName)
        private val tvSubject: TextView = view.findViewById(R.id.tvTeacherSubject)
        private val tvPhone: TextView = view.findViewById(R.id.tvTeacherPhone)
        private val btnEdit: Button = view.findViewById(R.id.btnEditTeacher)
        private val btnDelete: Button = view.findViewById(R.id.btnDeleteTeacher)
        private val btnResetPassword: Button = view.findViewById(R.id.btnResetTeacherPassword)
        private val tvInitials: TextView = view.findViewById(R.id.tvInitials)
        private val tvTempPassword: TextView = view.findViewById(R.id.tvTeacherTempPassword)

        fun bind(
            teacher: Teacher,
            onEdit: (Teacher) -> Unit,
            onDelete: (Teacher) -> Unit,
            onResetPassword: (Teacher) -> Unit
        ) {
            // Tài khoản bị khóa (thay cho xóa) hiện rõ, nút "Xóa" đổi thành "Mở khóa"
            tvName.text = if (teacher.enabled) teacher.name else "${teacher.name} (Đã khóa)"
            btnDelete.text = if (teacher.enabled) "Khóa" else "Mở khóa"
            tvSubject.text = teacher.subject
            tvPhone.text = "SĐT: ${teacher.phone.ifBlank { "N/A" }}"
            
            // initials for avatar
            val initials = if (teacher.name.isNotBlank()) {
                val parts = teacher.name.split(" ")
                if (parts.size >= 2) {
                    "${parts[parts.size - 2].take(1)}${parts.last().take(1)}"
                } else {
                    teacher.name.take(2)
                }
            } else {
                "GV"
            }
            tvInitials.text = initials.uppercase()

            // Hạn của mật khẩu tạm để admin biết khi nào cần cấp lại
            val tempLabel = TempPasswordLabel.of(teacher.tempPasswordExpiresAt, System.currentTimeMillis())
            tvTempPassword.text = tempLabel.orEmpty()
            tvTempPassword.visibility = if (tempLabel == null) View.GONE else View.VISIBLE

            btnEdit.setOnClickListener { onEdit(teacher) }
            btnDelete.setOnClickListener { onDelete(teacher) }
            btnResetPassword.setOnClickListener { onResetPassword(teacher) }
        }
    }
}
