package ir.ghasedak.app

import android.app.Application
import ir.ghasedak.app.data.Core

class GhasedakApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Core.init(this).start()
    }
}
