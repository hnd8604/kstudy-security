package vn.edu.actvn.kstudy.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vn.edu.actvn.kstudy.data.model.PersonalInfo
import vn.edu.actvn.kstudy.data.model.User
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.remote.ApiUser
import vn.edu.actvn.kstudy.data.remote.userMessage
import vn.edu.actvn.kstudy.data.model.Role
import vn.edu.actvn.kstudy.data.repository.ApiAuthRepository
import vn.edu.actvn.kstudy.data.repository.CheckInRepository
import vn.edu.actvn.kstudy.data.repository.PasswordChange
import vn.edu.actvn.kstudy.data.repository.UserRepository
import vn.edu.actvn.kstudy.util.ProfileRules

class AuthViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = UserRepository(application.applicationContext)
    private val auth = ApiAuthRepository()
    private val checkIns = CheckInRepository(application.applicationContext)

    private val _currentUser = MutableLiveData<User?>()
    val currentUser: LiveData<User?> = _currentUser

    private val _loginResult = MutableLiveData<Pair<Boolean, String>>()
    val loginResult: LiveData<Pair<Boolean, String>> = _loginResult

    // Outcome of the last profile update; the profile screen clears it once it has shown it
    private val _profileResult = MutableLiveData<Pair<Boolean, String>?>()
    val profileResult: LiveData<Pair<Boolean, String>?> = _profileResult

    // Outcome of the last password change; the profile screen clears it once it has handled it
    private val _passwordResult = MutableLiveData<PasswordChange?>()
    val passwordResult: LiveData<PasswordChange?> = _passwordResult

    // Thông báo của server khi đổi mật khẩu thất bại (mật khẩu yếu, tài khoản đang bị khóa...)
    var passwordErrorMessage: String? = null
        private set

    // Lời nhắn về thiết bị sau khi đổi mật khẩu tạm (chờ duyệt / đã gắn với tài khoản khác), null nếu không có
    var deviceNotice: String? = null
        private set

    // The password the user has just signed in with. An account whose password an admin chose
    // must replace it before going any further, and must not be asked to type it twice.
    var signedInPassword: String = ""
        private set

    fun login(username: String, pass: String) {
        if (username.isBlank() || pass.isBlank()) {
            _loginResult.value = Pair(false, "Vui lòng điền đầy đủ thông tin!")
            return
        }
        viewModelScope.launch {
            // Xác thực ở backend (bcrypt, khóa tạm khi sai nhiều lần, rate limit). Vai trò lấy từ server.
            val apiUser = try {
                auth.login(username, pass)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Lỗi API giữ thông báo của server; JSON hỏng, Keystore lỗi... báo chung, không crash
                _loginResult.value = Pair(false, e.userMessage())
                return@launch
            }
            // Hồ sơ Firestore cùng tên đăng nhập, chỉ để các màn chưa chuyển sang API còn chạy
            val legacy = repository.findProfileByUsername(apiUser.username)
            val notice = if (apiUser.role == Role.STUDENT && !apiUser.mustChangePassword) registerDevice(apiUser) else null
            val message = listOfNotNull("Đăng nhập thành công!", notice).joinToString(" ")
            signedInPassword = pass
            _currentUser.value = toAppUser(apiUser, legacy)
            _loginResult.value = Pair(true, message)
        }
    }

    // Đăng ký khóa thiết bị ngay khi đăng nhập / sau khi đổi mật khẩu tạm. Trả lời nhắn cho sinh viên nếu máy chưa dùng
    // được để điểm danh (chờ duyệt, đã gắn với tài khoản khác); lỗi khác thì để lần điểm danh đầu tiên thử lại.
    private suspend fun registerDevice(user: ApiUser): String? = try {
        if (checkIns.ensureDeviceRegistered(user.id) == "PENDING") {
            "Thiết bị mới đang chờ quản trị viên duyệt trước khi điểm danh được."
        } else {
            null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiError) {
        // DEVICE_KEY_IN_USE: máy này đã gắn với tài khoản khác, không điểm danh hộ được
        if (e.code == "DEVICE_KEY_IN_USE") e.message else null
    } catch (e: Exception) {
        null
    }

    // Vai trò, họ tên và cờ đổi mật khẩu luôn theo server; id Firestore giữ lại cho các màn cũ
    private fun toAppUser(api: ApiUser, legacy: User?): User = (legacy ?: User(id = "api-${api.id}")).copy(
        username = api.username,
        passwordHash = "",
        fullName = api.fullName.ifBlank { legacy?.fullName.orEmpty() },
        role = api.role,
        mustChangePassword = api.mustChangePassword,
        studentCode = api.studentCode.ifBlank { legacy?.studentCode.orEmpty() },
    )

    fun initializeMockData() {
        viewModelScope.launch {
            repository.initializeMockDataIfNeeded()
        }
    }

    fun logout() {
        signedInPassword = ""
        _currentUser.value = null
        auth.logout()
    }

    fun refreshProfile() {
        val current = _currentUser.value ?: return
        viewModelScope.launch {
            val fresh = repository.getUserProfile(current.id)
            if (fresh != null) {
                _currentUser.value = fresh
            }
        }
    }

    fun loadUser(userId: String) {
        viewModelScope.launch {
            val user = repository.getUserProfile(userId)
            if (user != null) {
                _currentUser.value = user
            }
        }
    }

    fun updateProfile(fullName: String, phone: String, personal: PersonalInfo) {
        val current = _currentUser.value ?: return
        if (fullName.isBlank()) {
            _profileResult.value = Pair(false, "Họ tên không được để trống!")
            return
        }
        if (!ProfileRules.isValidEmail(personal.email)) {
            _profileResult.value = Pair(false, ProfileRules.INVALID_EMAIL)
            return
        }
        viewModelScope.launch {
            val ok = repository.updateUserProfile(current.id, fullName, phone, personal)
            if (ok) {
                refreshProfile()
                _profileResult.value = Pair(true, "Cập nhật hồ sơ thành công!")
            } else {
                _profileResult.value = Pair(false, "Cập nhật thất bại!")
            }
        }
    }

    fun clearProfileResult() {
        _profileResult.value = null
    }

    // The dialog has already checked the new password against PasswordRules
    fun changePassword(currentPassword: String, newPassword: String) {
        val current = _currentUser.value
        if (current == null) {
            _passwordResult.value = PasswordChange.FAILED
            return
        }
        viewModelScope.launch {
            val outcome = auth.changePassword(currentPassword, newPassword)
            passwordErrorMessage = outcome.message
            if (outcome.result == PasswordChange.CHANGED) {
                // Không đổi currentUser ở đây: LoginActivity mở màn chính khi nhận CHANGED (tránh mở hai lần)
                deviceNotice = auth.cachedUser()?.takeIf { it.role == Role.STUDENT }?.let { registerDevice(it) }
            }
            _passwordResult.value = outcome.result
        }
    }

    fun clearPasswordResult() {
        _passwordResult.value = null
    }
}
