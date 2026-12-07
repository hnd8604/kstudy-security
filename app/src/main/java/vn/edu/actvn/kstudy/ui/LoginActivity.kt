package vn.edu.actvn.kstudy.ui

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.textfield.TextInputLayout
import vn.edu.actvn.kstudy.R
import vn.edu.actvn.kstudy.data.model.Role
import vn.edu.actvn.kstudy.data.model.User
import vn.edu.actvn.kstudy.data.notification.NotificationCenter
import vn.edu.actvn.kstudy.data.remote.ApiError
import vn.edu.actvn.kstudy.data.repository.PasswordChange
import vn.edu.actvn.kstudy.ui.admin.AdminMainActivity
import vn.edu.actvn.kstudy.ui.common.ChangePasswordDialog
import vn.edu.actvn.kstudy.ui.common.FormFields
import vn.edu.actvn.kstudy.ui.student.StudentMainActivity
import vn.edu.actvn.kstudy.ui.teacher.TeacherMainActivity
import vn.edu.actvn.kstudy.viewmodel.AuthViewModel

class LoginActivity : AppCompatActivity() {

    private lateinit var viewModel: AuthViewModel

    // Open while an account signed in with a password an admin chose has to replace it
    private var passwordDialog: ChangePasswordDialog? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        setContentView(R.layout.activity_login)

        viewModel = ViewModelProvider(this)[AuthViewModel::class.java]

        // Nobody is signed in on this screen: stop listening for the account that was
        NotificationCenter.stop()
        // Cũng là đường đăng xuất khi hết phiên: dọn mọi file xuất ra (báo cáo, danh sách tài khoản kèm mật khẩu tạm)
        vn.edu.actvn.kstudy.ui.common.ReportSharer.clearAll(applicationContext)

        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true

        val tilUsername = findViewById<TextInputLayout>(R.id.tilUsername)
        val tilPassword = findViewById<TextInputLayout>(R.id.tilPassword)
        val etUsername = findViewById<EditText>(R.id.etUsername)
        val etPassword = findViewById<EditText>(R.id.etPassword)
        val tvError = findViewById<TextView>(R.id.tvLoginError)
        val btnLogin = findViewById<Button>(R.id.btnLogin)

        FormFields.clearErrorOnEdit(tilUsername, tilPassword)

        // The button is locked while the account is being checked, so it cannot be sent twice
        fun setSigningIn(signingIn: Boolean) {
            btnLogin.isEnabled = !signingIn
            btnLogin.text = if (signingIn) "Đang đăng nhập…" else "Đăng nhập"
        }

        btnLogin.setOnClickListener {
            val user = etUsername.text.toString().trim()
            val pass = etPassword.text.toString().trim()

            tvError.visibility = View.GONE
            FormFields.setError(tilUsername, if (user.isEmpty()) "Vui lòng nhập tên đăng nhập" else null)
            FormFields.setError(tilPassword, if (pass.isEmpty()) "Vui lòng nhập mật khẩu" else null)
            if (user.isEmpty() || pass.isEmpty()) return@setOnClickListener

            setSigningIn(true)
            viewModel.login(user, pass)
        }

        // Observe results
        viewModel.loginResult.observe(this) { (success, message) ->
            setSigningIn(false)
            if (success) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            } else {
                tvError.text = message
                tvError.visibility = View.VISIBLE
            }
        }

        viewModel.currentUser.observe(this) { user ->
            if (user == null) return@observe
            if (user.mustChangePassword) askForOwnPassword() else openMain(user)
        }

        viewModel.passwordResult.observe(this) { result ->
            if (result == null) return@observe
            viewModel.clearPasswordResult()
            if (result == PasswordChange.CHANGED) {
                passwordDialog?.dismiss()
                passwordDialog = null
                val notice = viewModel.deviceNotice
                Toast.makeText(
                    this,
                    listOfNotNull("Đã lưu mật khẩu mới!", notice).joinToString(" "),
                    if (notice != null) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                ).show()
                viewModel.currentUser.value?.let { openMain(it) }
            } else if (result == PasswordChange.TEMP_EXPIRED) {
                // Đã đăng xuất cục bộ: đóng hộp thoại đổi mật khẩu và nói rõ lý do
                passwordDialog?.dismiss()
                passwordDialog = null
                Toast.makeText(this, ApiError.TEMP_PASSWORD_EXPIRED_MESSAGE, Toast.LENGTH_LONG).show()
            } else {
                passwordDialog?.setBusy(false)
                Toast.makeText(
                    this,
                    viewModel.passwordErrorMessage ?: "Không lưu được mật khẩu. Vui lòng kiểm tra mạng và thử lại!",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // The password was chosen by an admin (imported, added by hand or reset): the account opens
    // only once its owner has replaced it with one nobody else knows
    private fun askForOwnPassword() {
        if (passwordDialog != null) return
        passwordDialog = ChangePasswordDialog(
            this,
            signedInPassword = viewModel.signedInPassword,
            onSignOut = {
                passwordDialog = null
                viewModel.logout()
            }
        ) { currentPassword, newPassword ->
            viewModel.changePassword(currentPassword, newPassword)
        }.also { it.show() }
    }

    private fun openMain(user: User) {
        val intent = when (user.role) {
            Role.ADMIN -> Intent(this, AdminMainActivity::class.java)
            Role.TEACHER -> Intent(this, TeacherMainActivity::class.java)
            Role.STUDENT -> Intent(this, StudentMainActivity::class.java)
        }
        // Store user context in intent or global singleton (Intent extras here)
        intent.putExtra("USER_ID", user.id)
        startActivity(intent)
        finish()
    }

    override fun onDestroy() {
        // A dialog must not outlive the screen it belongs to
        passwordDialog?.dismiss()
        passwordDialog = null
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev?.action == MotionEvent.ACTION_DOWN) {
            val v = currentFocus
            if (v is EditText) {
                val outRect = Rect()
                v.getGlobalVisibleRect(outRect)
                if (!outRect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    v.clearFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.hideSoftInputFromWindow(v.windowToken, 0)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}
