package vn.edu.actvn.kstudy

import android.app.Application
import vn.edu.actvn.kstudy.data.remote.Api
import vn.edu.actvn.kstudy.ui.common.ReportSharer

class KstudyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Api.init(this)
        // Tệp tạm nhạy cảm (minh chứng, danh sách mật khẩu tạm) còn sót từ phiên trước
        ReportSharer.clearSensitiveLeftovers(this)
    }
}
