package com.yabaiinc.vpn

import android.Manifest
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import com.yabaiinc.vpn.ui.MainScreen
import com.yabaiinc.vpn.ui.Texts

class MainActivity : ComponentActivity() {
    private val app get() = application as App

    private val vpn = registerForActivityResult(StartActivityForResult()) { app.phone.answered(it.resultCode == RESULT_OK) }
    private val notices = registerForActivityResult(RequestPermission()) { ask() } // Either answer will do.

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Texts.follow(this)
        setContent { MainScreen(app, quit = ::finishAndRemoveTask) }
    }

    override fun onStart() {
        super.onStart()
        app.phone.askUser = ::askAll
        if (app.controller.screen.value.settings.noticeAccepted) app.controller.resumed()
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
