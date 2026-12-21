package com.gnet.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.gnet.app.ui.GNetRoot
import com.gnet.app.ui.GNetTheme
import com.gnet.app.ui.GNetViewModel

class MainActivity : ComponentActivity() {

    private val vm: GNetViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            GNetTheme {
                GNetRoot(vm)
            }
        }
    }
}
