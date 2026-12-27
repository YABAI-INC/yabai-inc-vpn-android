package com.yabaiinc.vpn

import android.app.Application
import android.content.res.Configuration
import com.yabaiinc.vpn.finding.Storage
import com.yabaiinc.vpn.ui.Texts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** Lives as long as the process, and with it everything that has to outlive the screen. */
class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    lateinit var phone: Phone
        private set
    lateinit var controller: Controller
        private set

    override fun onCreate() {
        super.onCreate()
        Texts.follow(this)
        phone = Phone(this)
        val storage = Storage(filesDir)
        controller = Controller(storage, phone, scope)
        if (storage.settings.noticeAccepted) controller.start()
        scope.launch {
            controller.screen.distinctUntilChangedBy { it.connection?.run { Triple(server.key, phase, country) } }
                .collect { phone.service.value?.showNotice() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Texts.follow(this)
    }

    /** Only the user ends a connection for good. */
    fun disconnect() {
        phone.service.value?.keepTrying(false)
        controller.disconnect()
    }
}
