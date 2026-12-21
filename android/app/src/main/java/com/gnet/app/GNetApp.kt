package com.gnet.app

import android.app.Application
import com.gnet.app.ca.CaManager

class GNetApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Replace Android's stripped "BC" provider with the bundled
        // BouncyCastle (see CaManager.installBundledBouncyCastle).
        CaManager.installBundledBouncyCastle()
    }
}
