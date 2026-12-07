package vn.edu.actvn.kstudy

import android.app.Application
import vn.edu.actvn.kstudy.data.remote.Api

class KstudyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCheckInstaller.install()
        Api.init(this)
    }
}
