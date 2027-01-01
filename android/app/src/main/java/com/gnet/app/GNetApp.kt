package com.gnet.app

import android.app.Application
import com.gnet.app.ca.CaManager
import com.gnet.app.data.QuotaStore
import com.gnet.app.data.SiteStats
import com.gnet.app.download.DownloadManager
import com.gnet.app.features.PythonPreload
import com.gnet.app.ui.CurrentSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class GNetApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Heavy startup work off the main thread: BouncyCastle
        // provider install, SharedPreferences ledger loads, download
        // store load. All are idempotent/thread-safe and merge
        // pre-init state. Nothing here blocks first frame.
        // Chaquopy/Python preload (default on, Settings toggle) is
        // scheduled idle-after-launch, never on the startup path;
        // with the toggle off Telegram starts it lazily as before.
        PythonPreload.schedule(this)
        CoroutineScope(Dispatchers.IO).launch {
            CaManager.installBundledBouncyCastle()
            QuotaStore.init(this@GNetApp)
            SiteStats.init(this@GNetApp)
            // Downloader engine: settings are read lazily per fetch
            // from the UI-mirrored snapshot, so the manager always
            // sees the current outbound/script selection without a
            // second DataStore collector re-parsing the settings
            // JSON (and re-decrypting the admin key) on every
            // change for the life of the process.
            DownloadManager.init(this@GNetApp) {
                CurrentSettings.value
            }
        }
    }
}
