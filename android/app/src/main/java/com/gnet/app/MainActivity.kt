package com.gnet.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.gnet.app.ui.GNetRoot
import com.gnet.app.ui.LocalAppLanguage
import com.gnet.app.ui.GNetTheme
import com.gnet.app.ui.GNetViewModel

class MainActivity : ComponentActivity() {

    private val vm: GNetViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            val settings by vm.settings.collectAsState()
            val persian = settings.language == "fa"
            GNetTheme(
                darkTheme = settings.darkMode ?: isSystemInDarkTheme(),
                dynamicColor = settings.dynamicColor,
                amoled = settings.amoled,
                accentSeed = settings.accentSeed,
                persian = persian,
            ) {
                // Persian: RTL layout direction app-wide (Telegram
                // opts back to LTR in UtilitiesScreen) + fa strings.
                CompositionLocalProvider(
                    LocalAppLanguage provides settings.language,
                    LocalLayoutDirection provides
                        if (persian) LayoutDirection.Rtl
                        else LayoutDirection.Ltr,
                ) {
                    GNetRoot(vm)
                }
            }
        }
    }
}
