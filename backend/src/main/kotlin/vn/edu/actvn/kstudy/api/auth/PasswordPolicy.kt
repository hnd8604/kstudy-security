package vn.edu.actvn.kstudy.api.auth

import vn.edu.actvn.kstudy.api.common.ApiException

object PasswordPolicy {
    // bcrypt chỉ dùng 72 byte đầu: hai mật khẩu dài khác nhau ở phần sau sẽ cho cùng một hash
    private const val BCRYPT_MAX_BYTES = 72

    fun validate(password: String, username: String) {
        fun fail(message: String): Nothing = throw ApiException.badRequest("WEAK_PASSWORD", message)

        if (password.length < 8) fail("Mật khẩu phải có ít nhất 8 ký tự")
        if (password.toByteArray(Charsets.UTF_8).size > BCRYPT_MAX_BYTES) fail("Mật khẩu quá dài (tối đa 72 byte)")
        if (!password.any(Char::isLetter) || !password.any(Char::isDigit)) fail("Mật khẩu phải có cả chữ và số")
        if (username.isNotBlank() && password.lowercase().contains(username.lowercase())) {
            fail("Mật khẩu không được chứa tên đăng nhập")
        }
    }
}
