package vn.edu.actvn.kstudy.ui.admin

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.data.model.AdminDevice
import vn.edu.actvn.kstudy.security.SecureScreen
import vn.edu.actvn.kstudy.ui.adapter.AdminDeviceAdapter
import vn.edu.actvn.kstudy.ui.common.ListState
import vn.edu.actvn.kstudy.viewmodel.AdminDevicesViewModel

// Duyệt thiết bị: hoặc các máy đang chờ duyệt của mọi sinh viên (pending()), hoặc mọi máy của một sinh viên (forStudent())
class AdminDevicesFragment : Fragment() {

    private var userId: String? = null
    private var studentName: String = ""

    private lateinit var viewModel: AdminDevicesViewModel
    private lateinit var adapter: AdminDeviceAdapter
    private lateinit var listState: ListState

    companion object {
        fun pending() = AdminDevicesFragment()

        fun forStudent(userId: String, studentName: String) = AdminDevicesFragment().apply {
            arguments = Bundle().apply {
                putString("userId", userId)
                putString("studentName", studentName)
            }
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        // Tên, mã sinh viên và tên máy của người khác: chặn chụp màn hình như các màn admin khác
        SecureScreen.protect(this)
        userId = arguments?.getString("userId")
        studentName = arguments?.getString("studentName").orEmpty()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, saved: Bundle?): View {
        val view = inflater.inflate(R.layout.fragment_admin_devices, container, false)
        viewModel = ViewModelProvider(this)[AdminDevicesViewModel::class.java]
        val pendingMode = userId == null

        view.findViewById<TextView>(R.id.tvAdminDevicesTitle).text =
            if (pendingMode) "Duyệt thiết bị" else "Thiết bị của học sinh"
        view.findViewById<TextView>(R.id.tvAdminDevicesSubtitle).text =
            if (pendingMode) "Máy mới đang chờ duyệt" else studentName
        view.findViewById<View>(R.id.btnBackAdminDevices).setOnClickListener { parentFragmentManager.popBackStack() }

        val rv = view.findViewById<RecyclerView>(R.id.rvAdminDevices)
        rv.layoutManager = LinearLayoutManager(requireContext())
        adapter = AdminDeviceAdapter(
            emptyList(), pendingMode,
            onApprove = { viewModel.prepareApprove(it) },
            onRevoke = { confirmRevoke(it, pendingMode) }
        )
        rv.adapter = adapter
        listState = ListState(view)

        viewModel.devices.observe(viewLifecycleOwner) { devices ->
            if (devices == null) return@observe
            adapter.updateList(devices)
            listState.show(
                devices.size,
                if (pendingMode) "Không có thiết bị nào đang chờ duyệt." else "Học sinh này chưa đăng ký thiết bị nào."
            )
        }
        viewModel.approveRequest.observe(viewLifecycleOwner) { request ->
            if (request == null) return@observe
            viewModel.clearApproveRequest()
            if (request.replacesActive) confirmApproveReplacing(request.device) else viewModel.approve(request.device)
        }
        viewModel.message.observe(viewLifecycleOwner) { message ->
            if (message == null) return@observe
            viewModel.clearMessage()
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        }

        viewModel.load(userId)
        return view
    }

    // Tài khoản còn máy ACTIVE: duyệt máy mới sẽ thu hồi máy cũ nên phải hỏi lại
    private fun confirmApproveReplacing(device: AdminDevice) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Duyệt máy mới")
            .setMessage("${device.fullName} đang có một máy được dùng để điểm danh. Duyệt máy mới thì máy cũ sẽ bị thu hồi. Tiếp tục?")
            .setPositiveButton("Duyệt, thu hồi máy cũ") { _, _ -> viewModel.approve(device) }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun confirmRevoke(device: AdminDevice, rejecting: Boolean) {
        val title = if (rejecting) "Từ chối thiết bị" else "Thu hồi thiết bị"
        val action = if (rejecting) "Từ chối" else "Thu hồi"
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage("$action máy \"${device.name.ifBlank { "không rõ" }}\" của ${device.fullName}? Máy này sẽ không điểm danh được nữa.")
            .setPositiveButton(action) { _, _ -> viewModel.revoke(device) }
            .setNegativeButton("Hủy", null)
            .show()
    }
}
