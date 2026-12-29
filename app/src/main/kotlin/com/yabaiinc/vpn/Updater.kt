package com.yabaiinc.vpn

import android.content.Context
import android.os.SystemClock
import com.yabaiinc.vpn.finding.Release
import com.yabaiinc.vpn.finding.Releases
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Knows whether there is a newer version. The user downloads and installs it. */
class Updater(context: Context, private val scope: CoroutineScope) {
    val release = MutableStateFlow<Release?>(null)
    val version: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    private var looked = 0L

    /** When the app is opened, but not each time. */
    fun look() {
        val now = SystemClock.elapsedRealtime()
        if (looked != 0L && now - looked < 6 * 60 * 60 * 1000L) return
        looked = now
        scope.launch {
            try {
                release.value = withContext(Dispatchers.IO) { Releases.newest(version) }
            } catch (_: IOException) {
                looked = 0
            }
        }
    }
}
