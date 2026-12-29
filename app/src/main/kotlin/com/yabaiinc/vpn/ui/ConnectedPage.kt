package com.yabaiinc.vpn.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yabaiinc.vpn.App
import com.yabaiinc.vpn.Connection
import com.yabaiinc.vpn.Phase
import com.yabaiinc.vpn.Screen
import com.yabaiinc.vpn.Traffic
import com.yabaiinc.vpn.finding.Services
import kotlinx.coroutines.delay
import java.util.Locale

private const val OPEN = 3 // Buttons.

@Composable
fun ConnectedPage(app: App, screen: Screen, now: Connection, globe: GlobeState, ball: Modifier, high: Dp, settings: () -> Unit) = Box(Modifier.fillMaxWidth().heightIn(min = high), Alignment.Center) {
    val c = LocalColors.current
    val context = LocalContext.current
    val place = Texts.country(now.country, now.server.country)
    val connected = now.phase == Phase.CONNECTED
    Box(Modifier.fillMaxWidth().card()) {
        Column(Modifier.fillMaxWidth().padding(16.dp, 28.dp, 16.dp, 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Globe(globe, Modifier.widthIn(max = 196.dp).then(ball))
            Spacer(Modifier.height(14.dp))
            val (title, shade) = when {
                now.problem -> tr("Connected, but there is a problem") to c.bad
                connected -> tr("Connected to {country}", "country" to place) to c.good
                now.phase == Phase.RECONNECTING -> tr("Reconnecting…") to c.warn
                else -> tr("Connecting to {country}…", "country" to place) to c.text
            }
            Text(title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, shade, style = Type.title, textAlign = TextAlign.Center)
            if (connected) Text(detail(now), Modifier.padding(top = 6.dp), c.text, style = Type.body.copy(lineBreak = LineBreak.Heading), textAlign = TextAlign.Center)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(now.server.hostname, color = c.muted, style = Type.small)
                Star(now.server.key in screen.settings.favourites) { app.controller.star(now.server) }
            }
            if (connected) Text(usage(now.since, app.phone.traffic), color = c.muted, style = Type.small)
            if (now.services.isNotEmpty()) Verdicts(now.services, now.country, table = true, Modifier.padding(top = 14.dp), screen.seen[now.address?.ip].orEmpty())
            if (now.verified && !now.checkingServices && Services.NETFLIX.key in now.services && screen.settings.useAccount) ProfileButton(app.controller, screen, Modifier.padding(top = 8.dp))
            val sites = if (now.problem) emptyList() else Services.ALL.values.filter { Services.works(it, now.services[it.key], now.country) }.take(OPEN)
            if (sites.isNotEmpty()) FlowRow(Modifier.padding(top = 16.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(8.dp)) {
                for (service in sites) Push(tr("Open {name}", "name" to service.name), Kind.PLAIN) {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(service.site))) } catch (_: ActivityNotFoundException) { }
                }
            }
            Spacer(Modifier.height(26.dp))
            Push(tr(if (connected) "Disconnect" else "Cancel"), if (connected) Kind.DANGER else Kind.PLAIN, Modifier.widthIn(min = 220.dp), onClick = app::disconnect)
            if (now.verified && !now.checkingServices && Services.wanted(screen.settings).any { it.offeredIn(now.server.code) }) {
                Push(tr("Check streaming services again"), Kind.QUIET, Modifier.padding(top = 4.dp), onClick = app.controller::checkServices)
            }
        }
        Gear(Modifier.align(Alignment.TopEnd), settings)
    }
}

/** What to say about the connection. */
private fun detail(now: Connection): String {
    val address = now.address
    return when {
        !now.checked -> tr("Checking what websites see…")
        address == null -> tr("No internet through this server. Try another.")
        !now.verified -> tr(if (now.homeKnown) "Websites still see your normal address." else "Could not check whether your address changed.")
        now.checkingServices -> tr("Checking streaming services…")
        else -> tr("Websites see {address} ({country})", "address" to address.ip, "country" to Texts.country(address.country, "?"))
    }
}

/** How long and how much, such as "0:12:31 · 150 MB down, 12 MB up". */
@Composable
private fun usage(since: Long, traffic: Traffic): String {
    val text by produceState("", since) {
        while (true) {
            val seconds = (System.nanoTime() - since) / 1_000_000_000
            value = String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60) + "  ·  " +
                tr("{down} down, {up} up", "down" to size(traffic.down.get()), "up" to size(traffic.up.get()))
            delay(1000)
        }
    }
    return text
}

/** Such as "150 MB". Counted in thousands, as internet providers do. */
fun size(bytes: Long): String {
    var amount = bytes / 1000.0
    for (unit in listOf("KB", "MB")) {
        if (amount < 1000) return String.format(Locale.ROOT, if (amount >= 10 || unit == "KB") "%.0f %s" else "%.1f %s", amount, unit)
        amount /= 1000
    }
    return String.format(Locale.ROOT, if (amount >= 10) "%.0f GB" else "%.1f GB", amount)
}
