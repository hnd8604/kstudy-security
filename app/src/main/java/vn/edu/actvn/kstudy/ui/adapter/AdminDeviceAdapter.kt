package vn.edu.actvn.kstudy.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.data.model.AdminDevice
import vn.edu.actvn.kstudy.data.model.DeviceStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Danh sách thiết bị cho admin. Chế độ "chờ duyệt": nút Duyệt + Từ chối. Chế độ "máy của một sinh viên":
// chỉ nút Thu hồi cho máy ACTIVE/PENDING (máy đã thu hồi không có nút nào).
class AdminDeviceAdapter(
    private var list: List<AdminDevice>,
    private val pendingMode: Boolean,
    private val onApprove: (AdminDevice) -> Unit,
    private val onRevoke: (AdminDevice) -> Unit,
) : RecyclerView.Adapter<AdminDeviceAdapter.ViewHolder>() {

    fun updateList(newList: List<AdminDevice>) {
        list = newList
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_admin_device, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(list[position], pendingMode, onApprove, onRevoke)

    override fun getItemCount(): Int = list.size

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val tvOwner: TextView = view.findViewById(R.id.tvDeviceOwner)
        private val tvName: TextView = view.findViewById(R.id.tvDeviceName)
        private val tvStatus: TextView = view.findViewById(R.id.tvDeviceStatus)
        private val actions: View = view.findViewById(R.id.layoutDeviceActions)
        private val btnApprove: Button = view.findViewById(R.id.btnDeviceApprove)
        private val btnReject: Button = view.findViewById(R.id.btnDeviceReject)

        fun bind(device: AdminDevice, pendingMode: Boolean, onApprove: (AdminDevice) -> Unit, onRevoke: (AdminDevice) -> Unit) {
            val code = if (device.studentCode.isBlank()) "" else " (${device.studentCode})"
            tvOwner.text = "${device.fullName.ifBlank { device.username }}$code"
            tvName.text = "Máy: ${device.name.ifBlank { "không rõ" }}"
            val format = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US)
            val since = if (device.createdAt > 0) " • đăng ký ${format.format(Date(device.createdAt))}" else ""
            tvStatus.text = DeviceStatus.label(device.status) + since

            if (pendingMode) {
                actions.visibility = View.VISIBLE
                btnApprove.visibility = View.VISIBLE
                btnApprove.setOnClickListener { onApprove(device) }
                btnReject.text = "Từ chối"
                btnReject.setOnClickListener { onRevoke(device) }
            } else {
                btnApprove.visibility = View.GONE
                val revocable = device.status == DeviceStatus.ACTIVE || device.status == DeviceStatus.PENDING
                actions.visibility = if (revocable) View.VISIBLE else View.GONE
                btnReject.text = "Thu hồi"
                btnReject.setOnClickListener { onRevoke(device) }
            }
        }
    }
}
