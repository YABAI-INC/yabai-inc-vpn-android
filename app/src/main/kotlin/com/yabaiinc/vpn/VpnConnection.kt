package com.yabaiinc.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.yabaiinc.vpn.engine.Tunnel
import com.yabaiinc.vpn.ui.Texts
import com.yabaiinc.vpn.ui.tr
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What Android sees of a connection. It exists only while there is one. */
class VpnConnection : VpnService() {
    private val app get() = application as App
    private val notices get() = getSystemService(NotificationManager::class.java)
    private var trying: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            app.disconnect()
            if (app.controller.screen.value.connection == null) stopSelf()
            return START_NOT_STICKY
        }
        startNotice()
        app.phone.service.value = this
        if (app.controller.screen.value.connection == null) {
            // The user has changed their mind already, or it was not the app that started this, but
            // "Always-on VPN", or Android after having stopped it.
            if (intent?.action == START) ended() else keepTrying(true)
        }
        return START_STICKY
    }

    /** With "Always-on VPN" nobody may be there to try again. */
    fun keepTrying(on: Boolean) {
        trying?.cancel()
        trying = if (!on) null else app.scope.launch {
            while (true) {
                app.controller.screen.value.let { if (it.connection == null && !it.choosing) app.controller.connectWhenReady() }
                delay(30_000)
            }
        }
    }

    /** Null if another app is the VPN now. */
    fun takeTraffic(tunnel: Tunnel): ParcelFileDescriptor? = try {
        Builder().setSession(getString(R.string.app_name)).setConfigureIntent(openApp())
            // Without an address for IPv6, Android lets none of that past the VPN.
            .addAddress(tunnel.address, 32).addRoute("0.0.0.0", 0)
            .setMtu(minOf(tunnel.mtu, 1400)) // With what we add it still fits through most networks.
            .apply {
                tunnel.resolvers.forEach(::addDnsServer)
                if (Build.VERSION.SDK_INT >= 29) setMetered(false) // As the network below it.
            }.establish()
    } catch (_: IllegalArgumentException) { // An address that makes no sense.
        null
    } catch (_: IllegalStateException) {
        null
    }

    fun ended() {
        if (trying != null) return showNotice()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        app.phone.service.value = null
    }

    override fun onRevoke() = app.disconnect() // The user has chosen another VPN.

    override fun onDestroy() {
        if (app.phone.service.value === this) {
            app.phone.service.value = null
            app.disconnect()
        }
        trying?.cancel()
        super.onDestroy()
    }

    // -- notifications ------------------------------------------------------

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun startNotice() {
        for ((id, name, importance) in listOf(
            Triple(STATUS, "Connection", NotificationManager.IMPORTANCE_LOW),
            Triple(PROBLEMS, "Connection problems", NotificationManager.IMPORTANCE_HIGH))) {
            notices.createNotificationChannel(NotificationChannel(id, tr(name), importance).apply { setShowBadge(false) })
        }
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        else startForeground(1, notice())
    }

    fun showNotice() = notices.notify(1, notice())

    private fun notice(): Notification {
        val connection = app.controller.screen.value.connection
        val place = connection?.let { Texts.country(it.country, it.server.country) }.orEmpty()
        val title = when (connection?.phase) {
            null -> tr("Connecting…")
            Phase.CONNECTING -> tr("Connecting to {country}…", "country" to place)
            Phase.RECONNECTING -> tr("Reconnecting…")
            Phase.CONNECTED -> tr("Connected to {country}", "country" to place)
        }
        val stop = PendingIntent.getService(this, 1, Intent(this, VpnConnection::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val word = tr(if (connection?.phase == Phase.CONNECTED) "Disconnect" else "Cancel")
        return builder(STATUS).setContentTitle(title).setContentText(connection?.server?.hostname)
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null as Icon?, word, stop).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    fun warn(text: String) = notices.notify(2, builder(PROBLEMS).setContentTitle(tr("Not connected"))
        .setContentText(tr(text)).setStyle(Notification.BigTextStyle().bigText(tr(text))).setAutoCancel(true).build())

    private fun builder(channel: String) = Notification.Builder(this, channel).setSmallIcon(R.drawable.waves)
        .setColor(getColor(R.color.notice)).setContentIntent(openApp()).setShowWhen(false)

    companion object {
        const val START = "start"
        private const val STOP = "stop"
        private const val STATUS = "status"
        private const val PROBLEMS = "problems"
    }
}
