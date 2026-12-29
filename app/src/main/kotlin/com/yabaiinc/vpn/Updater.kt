package com.yabaiinc.vpn

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.yabaiinc.vpn.finding.Release
import com.yabaiinc.vpn.finding.Releases
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Replaces the app with a newer version. Settings and everything else stay. */
class Updater(private val context: Context, private val scope: CoroutineScope) {
    data class State(
        /** One that can be installed. */
        val release: Release? = null,
        /** How much of it is here, from 0 to 1. Null: it is not being fetched. */
        val progress: Float? = null,
        val problem: String = "",
    )

    val state = MutableStateFlow(State())
    val version: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    private var looked = 0L
    private var waiting = false

    /** When the app is opened, but not each time. */
    fun look() {
        val now = SystemClock.elapsedRealtime()
        if (looked != 0L && now - looked < 6 * 60 * 60 * 1000L || state.value.progress != null) return
        looked = now
        scope.launch {
            val found = try {
                withContext(Dispatchers.IO) { Releases.newest(version) }
            } catch (_: IOException) {
                looked = 0
                return@launch
            }
            if (state.value.progress == null) state.value = State(found)
        }
    }

    fun update() {
        val release = state.value.release ?: return
        if (state.value.progress != null) return
        if (!context.packageManager.canRequestPackageInstalls()) return askLeave()
        state.value = State(release, 0f)
        scope.launch {
            val problem = try {
                val file = withContext(Dispatchers.IO) { Releases.download(release) { state.value = State(release, it) } }
                try {
                    withContext(Dispatchers.IO) { hand(file) }
                    return@launch // Android continues, and says how it went.
                } catch (_: IOException) {
                    NOT_STARTED
                } catch (_: RuntimeException) { // If Android does not allow it on this phone.
                    NOT_STARTED
                }
            } catch (_: IOException) {
                "The update could not be downloaded. Try again later."
            }
            state.value = State(release, problem = problem)
        }
    }

    /**
     * Once, the user has to allow that this app installs anything. Android would ask by itself, but newer
     * versions then forget what was to be installed.
     */
    private fun askLeave() {
        val page = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        try {
            context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waiting = true
        } catch (_: ActivityNotFoundException) {
            state.value = State(state.value.release, problem = NOT_STARTED)
        }
    }

    /** The user is back from there, or from somewhere else. */
    fun resumed() {
        if (waiting && context.packageManager.canRequestPackageInstalls()) update()
        waiting = false
    }

    /** Give the file to Android, which asks the user and then closes this app. */
    private fun hand(file: ByteArray) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { installer.abandonSession(it.sessionId) } // Left from an earlier try.
        val about = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        about.setAppPackageName(context.packageName)
        about.setSize(file.size.toLong())
        // The user has just asked for it. Android itself asks at least the first time.
        if (Build.VERSION.SDK_INT >= 31) about.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        installer.openSession(installer.createSession(about)).use { session ->
            session.openWrite("app", 0, file.size.toLong()).use { it.write(file); session.fsync(it) }
            val answer = Intent(context, Answer::class.java)
            val how = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0 // Android adds what happened.
            session.commit(PendingIntent.getBroadcast(context, 0, answer, how).intentSender)
        }
    }

    private fun answered(intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION") val question = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (question != null) context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            val declined = status == PackageInstaller.STATUS_FAILURE_ABORTED
            state.value = State(state.value.release, problem = if (declined) "" else NOT_STARTED)
        }
    }

    /** Only Android can send this, as nobody else reaches it. */
    class Answer : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = (context.applicationContext as App).updater.answered(intent)
    }

    private companion object {
        const val NOT_STARTED = "The update could not be started."
    }
}
