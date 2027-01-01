package com.yabaiinc.vpn

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.yabaiinc.vpn.ui.MainScreen

class MainActivity : ComponentActivity() {
    private val app get() = application as App

    private val vpn = registerForActivityResult(StartActivityForResult()) { app.phone.answered(it.resultCode == RESULT_OK) }
    private val notices = registerForActivityResult(RequestPermission()) { ask() } // Either answer will do.

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.followLanguage(this)
        // Turning the phone also makes this anew, but is not opening the app. Android may have ended it meanwhile, though.
        if (savedInstanceState == null || !app.opened) app.controller.opened()
        app.opened = true
        setContent {
            val screen by app.controller.screen.collectAsState()
            val dark = when (screen.settings.theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            LaunchedEffect(dark) { // The phone's own icons at the edges must be readable, too.
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(style, style)
            }
            MainScreen(app, screen, dark, quit = ::finishAndRemoveTask)
        }
    }

    override fun onStart() {
        super.onStart()
        app.phone.askUser = ::askAll
        val settings = app.controller.screen.value.settings
        if (settings.noticeAccepted) app.controller.resumed()
        if (settings.noticeAccepted && settings.checkUpdates) app.updater.look()
    }

    override fun onStop() {
        app.phone.askUser = null
        super.onStop()
    }

    /** Before the first connection: first for notifications, which show it, and then for the VPN. */
    private fun askAll() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notices.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else ask()
    }

    private fun ask() {
        VpnService.prepare(this)?.let(vpn::launch) ?: app.phone.answered(true)
    }
}
