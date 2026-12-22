package com.gnet.app

import android.app.Application
import com.gnet.app.ca.CaManager
import com.gnet.app.data.QuotaStore
import com.gnet.app.data.SiteStats

class GNetApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Replace Android's stripped "BC" provider with the bundled
        // BouncyCastle (see CaManager.installBundledBouncyCastle).
        CaManager.installBundledBouncyCastle()
        QuotaStore.init(this)
        SiteStats.init(this)
    }
}
