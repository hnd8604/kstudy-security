package vn.edu.actvn.kstudy.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.data.model.AdminDevice
import vn.edu.actvn.kstudy.data.remote.userMessage
import vn.edu.actvn.kstudy.data.repository.AdminDeviceRepository

// Yêu cầu duyệt một máy đang chờ: replacesActive = true khi tài khoản còn máy ACTIVE (duyệt sẽ thu hồi máy đó)
class ApproveRequest(val device: AdminDevice, val replacesActive: Boolean)

// Duyệt / từ chối / thu hồi thiết bị của sinh viên
class AdminDevicesViewModel(
    private val repository: AdminDeviceRepository = AdminDeviceRepository()
) : ViewModel() {

    private val _devices = MutableLiveData<List<AdminDevice>?>()
    // null: chưa tải xong lần đầu
    val devices: LiveData<List<AdminDevice>?> = _devices

    private val _approveRequest = MutableLiveData<ApproveRequest?>()
    val approveRequest: LiveData<ApproveRequest?> = _approveRequest

    private val _message = MutableLiveData<String?>()
    val message: LiveData<String?> = _message

    private var userId: String? = null

    // userId = null: các máy đang chờ duyệt của mọi tài khoản; có userId: mọi máy của tài khoản đó
    fun load(userId: String?) {
        this.userId = userId
        run("Không tải được danh sách thiết bị!") {
            _devices.value = if (userId == null) repository.pending() else repository.forUser(userId)
        }
    }

    // Bước 1 của duyệt: kiểm tài khoản còn máy ACTIVE không để màn hình biết có cần hỏi xác nhận
    fun prepareApprove(device: AdminDevice) {
        run("Không kiểm tra được thiết bị của tài khoản này!") {
            _approveRequest.value = ApproveRequest(device, repository.hasActiveDevice(device.userId))
        }
    }

    fun approve(device: AdminDevice) {
        run("Không duyệt được thiết bị!") {
            repository.approve(device.id)
            _message.value = "Đã duyệt thiết bị của ${device.fullName}."
            reload()
        }
    }

    // Dùng cho "Từ chối" (yêu cầu chờ duyệt) và "Thu hồi" (máy đang dùng hoặc đang chờ)
    fun revoke(device: AdminDevice) {
        run("Không thu hồi được thiết bị!") {
            repository.revoke(device.id)
            _message.value = "Đã thu hồi thiết bị."
            reload()
        }
    }

    fun clearApproveRequest() {
        _approveRequest.value = null
    }

    fun clearMessage() {
        _message.value = null
    }

    private suspend fun reload() {
        val id = userId
        _devices.value = if (id == null) repository.pending() else repository.forUser(id)
    }

    private fun run(failure: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Lỗi API giữ thông báo của server (ví dụ 409 DEVICE_ALREADY_REVOKED); lỗi khác báo chung
                _message.value = if (e is vn.edu.actvn.kstudy.data.remote.ApiError) e.userMessage() else failure
                if (_devices.value == null) _devices.value = emptyList()
            }
        }
    }
}
