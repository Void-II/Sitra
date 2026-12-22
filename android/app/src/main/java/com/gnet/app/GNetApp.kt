package com.gnet.app

import android.app.Application
import com.gnet.app.ca.CaManager
import com.gnet.app.data.QuotaStore
import com.gnet.app.data.SettingsStore
import com.gnet.app.data.SiteStats
import com.gnet.app.download.DownloadManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class GNetApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Replace Android's stripped "BC" provider with the bundled
        // BouncyCastle (see CaManager.installBundledBouncyCastle).
        CaManager.installBundledBouncyCastle()
        QuotaStore.init(this)
        SiteStats.init(this)
        // Downloader engine: settings are read lazily per fetch so the
        // manager always sees the current outbound/script selection.
        val store = SettingsStore(this)
        var cached = com.gnet.app.data.GNetSettings()
        CoroutineScope(Dispatchers.IO).launch {
            store.settings.collect { cached = it }
        }
        DownloadManager.init(this) { cached }
    }
}
