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
        // Heavy startup work off the main thread: BouncyCastle provider
        // install, SharedPreferences ledger loads, download store load.
        // All are idempotent/thread-safe and merge pre-init state.
        CoroutineScope(Dispatchers.IO).launch {
            CaManager.installBundledBouncyCastle()
            QuotaStore.init(this@GNetApp)
            SiteStats.init(this@GNetApp)
        }
        // Downloader engine: settings are read lazily per fetch so the
        // manager always sees the current outbound/script selection.
        val store = SettingsStore(this)
        var cached = com.gnet.app.data.GNetSettings()
        CoroutineScope(Dispatchers.IO).launch {
            store.settings.collect { cached = it }
        }
        CoroutineScope(Dispatchers.IO).launch {
            DownloadManager.init(this@GNetApp) { cached }
        }
    }
}
