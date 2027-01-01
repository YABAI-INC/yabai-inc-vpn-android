package com.yabaiinc.vpn

import android.app.Activity
import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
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
    lateinit var updater: Updater
        private set

    /** Whether the user has seen the app since it was started. */
    var opened = false

    override fun onCreate() {
        super.onCreate()
        val storage = Storage(filesDir, KeystoreVault)
        language = storage.settings.language
        followLanguage(this)
        phone = Phone(this)
        controller = Controller(storage, phone, scope)
        updater = Updater(this, scope)
        if (storage.settings.noticeAccepted) controller.start()
        scope.launch {
            controller.screen.distinctUntilChangedBy { it.connection?.run { Triple(server.key, phase, country) } }
                .collect { phone.service.value?.showNotice() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        followLanguage(this)
    }

    /** The one chosen for this app, or empty. Since Android 13 that is in the phone's settings, too. */
    var language: String = ""
        get() = if (Build.VERSION.SDK_INT < 33) field else getSystemService(LocaleManager::class.java).applicationLocales.run { if (isEmpty) "" else Texts.nearest(this) }
        private set

    fun chooseLanguage(code: String, activity: Activity?) {
        if (Build.VERSION.SDK_INT >= 33) { // Starts the activity again by itself.
            getSystemService(LocaleManager::class.java).applicationLocales = Texts.locales(code)
            return
        }
        controller.chooseLanguage(code)
        language = code
        followLanguage(this)
        activity?.recreate()
    }

    fun followLanguage(context: Context) {
        val wanted = if (Build.VERSION.SDK_INT < 33 && language.isNotEmpty()) Texts.locales(language) else context.resources.configuration.locales
        if (Build.VERSION.SDK_INT < 33) LocaleList.setDefault(wanted) // Chinese and Japanese share characters, but not their shapes.
        Texts.follow(context, wanted)
    }

    /** Only the user ends a connection for good. */
    fun disconnect() {
        phone.service.value?.keepTrying(false)
        controller.disconnect()
    }
}
