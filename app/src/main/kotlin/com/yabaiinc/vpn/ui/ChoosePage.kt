package com.yabaiinc.vpn.ui

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yabaiinc.vpn.App
import com.yabaiinc.vpn.Controller
import com.yabaiinc.vpn.Screen
import com.yabaiinc.vpn.Updater
import com.yabaiinc.vpn.finding.Judge
import com.yabaiinc.vpn.finding.Server
import com.yabaiinc.vpn.finding.Service
import com.yabaiinc.vpn.finding.Services
import com.yabaiinc.vpn.finding.TestResult
import com.yabaiinc.vpn.finding.UNSURE
import kotlinx.coroutines.delay
import java.util.Locale

/** Pick a country, then one of its best servers. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun ChoosePage(app: App, screen: Screen, globe: GlobeState, ball: Modifier, high: Dp, scroll: ScrollState, accuracy: () -> Unit) {
    val controller = app.controller
    // With servers to show, the globe makes room for them. Without, it is large, and everything is in
    // the middle, so that the screen does not look empty.
    val compact = screen.testing || screen.choices.isNotEmpty()
    val country = screen.settings.country
    var picking by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val wanted = Services.wanted(screen.settings)
    LookaheadScope {
        // Everything glides to its new place.
        @Composable fun Modifier.glide() = animateBounds(this@LookaheadScope, boundsTransform = { _, _ -> tween(320) })
        val inner = if (compact) Alignment.Start else Alignment.CenterHorizontally
        Column(Modifier.fillMaxWidth().heightIn(min = high), Arrangement.spacedBy(12.dp, if (compact) Alignment.Top else Alignment.CenterVertically), inner) {
            if (screen.settings.checkUpdates) NewVersion(app.updater, Modifier.glide())
            Top(compact, Modifier.fillMaxWidth(),
                globe = { Globe(globe, Modifier.glide().then(ball)) },
                controls = {
                    Column(Modifier.glide(), Arrangement.spacedBy(10.dp), inner) {
                        Text(tr("Not connected"), Modifier.semantics { heading() }, LocalColors.current.text, style = Type.title)
                        CountryBox(country, screen) { picking = true }
                        Push(tr("Choose for me"), Kind.CHOOSE, Modifier.fillMaxWidth(), !screen.choosing && (country.isEmpty() || screen.here > 0) && screen.countries.isNotEmpty(),
                            onClick = controller::chooseForMe)
                    }
                })
            FlowRow(Modifier.glide(), Arrangement.spacedBy(8.dp, inner), itemVerticalAlignment = Alignment.CenterVertically) {
                for (service in Services.offered(screen.settings)) {
                    Tick(service.name, service in wanted, country.isEmpty() || service.offeredIn(country)) { controller.tickService(service.key, it) }
                }
                Push(tr("Edit…"), Kind.QUIET, about = "${tr("Streaming services")}: ${tr("Edit…")}") { editing = true }
            }
            if (screen.known.isNotEmpty()) Known(screen, Modifier.glide(), inner, controller)
            Results(screen, wanted, compact, controller, Modifier.glide(), scroll, accuracy)
        }
    }
    if (picking) CountryList(screen, close = { picking = false }, controller)
    if (editing) ServiceList(screen, close = { editing = false }, controller)
}

/** Only here and not while connected, as an update ends the connection. */
@Composable
private fun NewVersion(updater: Updater, modifier: Modifier) {
    val state by updater.state.collectAsState()
    val release = state.release ?: return
    val c = LocalColors.current
    val version = "version" to release.version
    // The gear is at the right of the title.
    Column(modifier.fillMaxWidth().padding(end = 40.dp).card().padding(16.dp, 12.dp), Arrangement.spacedBy(8.dp)) {
        val progress = state.progress
        Text(if (progress == null) tr("Version {version} is available", version) else tr("Downloading version {version}…", version),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, c.text, style = Type.strong)
        Text(tr(state.problem.ifEmpty { "The app closes while it updates. Open it again afterwards." }), color = if (state.problem.isEmpty()) c.muted else c.bad, style = Type.small)
        if (progress == null) Push(tr("Update now"), Kind.STRONG, onClick = updater::update)
        else LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), c.progress, c.line, StrokeCap.Butt, 0.dp) {}
    }
}

/** The globe above the controls, or, if [compact], small and on their left. */
@Composable
private fun Top(compact: Boolean, modifier: Modifier, globe: @Composable () -> Unit, controls: @Composable () -> Unit) =
    Layout({ Box { globe() }; Box { controls() } }, modifier) { (ball, rest), limits ->
        val wide = limits.maxWidth
        val gap = 18.dp.roundToPx()
        if (compact) {
            val size = minOf(148.dp.roundToPx(), wide * 36 / 100)
            val first = ball.measure(Constraints.fixed(size, size))
            val second = rest.measure(Constraints.fixedWidth(wide - size - gap))
            val high = maxOf(size, second.height)
            layout(wide, high) {
                first.place(0, (high - size) / 2)
                second.place(size + gap, (high - second.height) / 2)
            }
        } else {
            val size = minOf(260.dp.roundToPx(), wide * 72 / 100)
            val first = ball.measure(Constraints.fixed(size, size))
            val second = rest.measure(Constraints.fixedWidth(minOf(wide, 420.dp.roundToPx())))
            layout(wide, size + gap + second.height) {
                first.place((wide - size) / 2, 0)
                second.place((wide - second.width) / 2, size + gap)
            }
        }
    }

@Composable
private fun CountryBox(country: String, screen: Screen, onClick: () -> Unit) {
    val c = LocalColors.current
    Row(Modifier.fillMaxWidth().clip(SQUARE).background(c.surface).border(1.dp, c.edge, SQUARE)
        .clickable(role = Role.DropdownList, onClickLabel = tr("Choose a country"), onClick = onClick)
        .defaultMinSize(minHeight = 48.dp).padding(12.dp, 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        if (country.isNotEmpty()) Flag(country)
        val found = screen.countries.firstOrNull { it.code == country }
        Text(if (country.isEmpty()) tr("Choose a country") else "${Texts.country(country, found?.name.orEmpty())}   (${screen.here})",
            Modifier.weight(1f), c.text, style = Type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("▾", color = c.muted, style = Type.body)
    }
}

/** One tap to where the user was before. */
@Composable
private fun Known(screen: Screen, modifier: Modifier, align: Alignment.Horizontal, controller: Controller) =
    FlowRow(modifier, Arrangement.spacedBy(8.dp, align), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Text(tr("Connect again:"), color = LocalColors.current.muted, style = Type.small)
        for ((server, favourite) in screen.known) {
            Push((if (favourite) "★ " else "") + "${Texts.country(server.code, server.country)} · ${server.hostname}", Kind.PLAIN, enabled = !screen.choosing,
                before = { Flag(server.code); Spacer(Modifier.width(8.dp)) }) { controller.connectTo(server) }
        }
    }

private fun message(screen: Screen): String {
    val place = Texts.country(screen.settings.country)
    return when {
        screen.choosing -> tr("Finding the best server for you…")
        screen.checking -> tr("Checking the best servers with your Netflix account…")
        screen.testing -> if (screen.good > 0) tr("Testing servers in {country}… Good servers so far: {n}", "country" to place, "n" to screen.good)
            else tr("Testing servers in {country}. This takes about 10 seconds.", "country" to place)
        screen.problem.isNotEmpty() -> tr(screen.problem)
        screen.countries.isEmpty() -> tr(if (screen.loading) "Loading servers…" else "The server list could not be loaded. Check your internet connection.")
        screen.settings.country.isEmpty() -> "" // The list above says it.
        screen.here == 0 -> tr("No servers in {country} are listed right now.", "country" to place)
        screen.choices.isNotEmpty() -> tr("The best servers in {country} right now:", "country" to place)
        screen.attempted -> tr("No working server was found. Try again soon, or choose another country.")
        else -> tr("Choose “Test again” to find the fastest servers.")
    }
}

@Composable
private fun Results(screen: Screen, wanted: List<Service>, compact: Boolean, controller: Controller, modifier: Modifier, scroll: ScrollState, accuracy: () -> Unit) {
    val c = LocalColors.current
    val message = message(screen)
    val canTest = screen.testing || screen.here > 0
    val canLoad = screen.countries.isEmpty() && !screen.loading
    if (message.isEmpty() && !canTest) return
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), if (compact) Alignment.Start else Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(3.dp)) { // Always there, so that nothing jumps.
            val about = Modifier.fillMaxWidth()
            if (screen.testing && screen.done > 0) LinearProgressIndicator({ screen.done.toFloat() / screen.total }, about, c.progress, c.line, StrokeCap.Butt, 0.dp) {}
            else if (screen.testing) LinearProgressIndicator(about, c.progress, c.line, StrokeCap.Butt, 0.dp)
        }
        val said = @Composable { modifier: Modifier ->
            Text(message, modifier.semantics { liveRegion = LiveRegionMode.Polite }, c.muted, style = Type.small, textAlign = if (compact) TextAlign.Start else TextAlign.Center)
        }
        val usesNetflix = Services.NETFLIX in wanted && screen.settings.useAccount
        val again = @Composable {
            if (canTest) Push(tr(if (screen.testing) "Stop" else "Test again"), Kind.PLAIN) { if (screen.testing) controller.stopTest() else controller.testAgain() }
            else if (canLoad) Push(tr("Try again"), Kind.PLAIN, onClick = controller::load)
        }
        if (compact) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { said(Modifier.weight(1f)); again() }
        else { said(Modifier); again() }
        if (screen.choices.isNotEmpty() && usesNetflix && screen.account?.ended != false) {
            Push(tr(if (screen.account == null) "Increase test accuracy" else "Sign in to Netflix again"), Kind.QUIET, onClick = accuracy)
        }
        if (usesNetflix) ProfileButton(controller, screen)
        if (screen.limited && !screen.testing && screen.choices.take(AT_ONCE).any { (server, result) ->
                Services.verdict(Services.NETFLIX, result.services[Services.NETFLIX.key], server.code) == UNSURE }) {
            Text(tr("The daily limit for checks with your account is used up, so new servers show a “?” for now. You can raise it in the settings."), color = c.muted, style = Type.small)
        }
        // The rest follows as the user scrolls down to it.
        var shown by remember(screen.settings.country) { mutableIntStateOf(AT_ONCE) }
        LaunchedEffect(scroll, screen.settings.country) {
            snapshotFlow { scroll.value > 0 && scroll.maxValue - scroll.value < 1200 }.collect { near ->
                while (near && shown < MOST && scroll.maxValue - scroll.value < 1200) { shown += AT_ONCE; delay(60) }
            }
        }
        for ((server, result) in screen.choices.take(shown)) key(server.key) {
            ServerCard(server, result, wanted, screen.seen[result.address].orEmpty(), !screen.testing, server.key in screen.settings.favourites, controller)
        }
        if (screen.testing) repeat(Controller.CHOICES - screen.choices.size) { Waiting() }
    }
}

private const val AT_ONCE = 8
private const val MOST = 60

private fun speed(result: TestResult) = tr("{speed} Mbps", "speed" to String.format(Locale.ROOT, if (result.speed >= 10) "%.0f" else "%.1f", result.speed))

/** One server to choose, described by what matters to a viewer. */
@Composable
private fun ServerCard(server: Server, result: TestResult, wanted: List<Service>, seen: List<Pair<String, Boolean?>>, ready: Boolean, favourite: Boolean, controller: Controller) {
    val c = LocalColors.current
    val title = if (result.speed > 0) tr(when {
        result.speed >= 25 -> "Very fast"
        result.speed >= 10 -> "Fast"
        result.speed >= 4 -> "Usable"
        else -> "Slow"
    }) + " · " + speed(result) else tr(if (ready) "Speed not measured" else "Measuring speed…")
    Column(Modifier.fillMaxWidth().card().padding(start = 16.dp, end = 12.dp, top = 4.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), c.text, style = Type.strong)
            Star(favourite) { controller.star(server) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Verdicts(wanted.mapNotNull { service -> result.services[service.key]?.let { service.key to it } }.toMap(), server.code, table = false, seen = seen)
                Text(listOfNotNull(result.ping?.let { tr("{ping} ms", "ping" to it) }, server.hostname, if (server.sessions > Judge.CROWDED) tr("busy") else null)
                    .joinToString("  ·  "), color = c.muted, style = Type.small)
            }
            Push(tr("Connect"), Kind.STRONG, Modifier.widthIn(min = 104.dp), ready, "${tr("Connect")}: $title, ${server.hostname}") { controller.connectTo(server) }
        }
    }
}

/** The outline of a server that is still looked for. */
@Composable
private fun Waiting() = Row(Modifier.fillMaxWidth().card().height(112.dp).padding(16.dp), Arrangement.SpaceBetween, Alignment.Bottom) {
    val raised = LocalColors.current.raised
    @Composable fun bar(wide: Dp, high: Dp) = Spacer(Modifier.size(wide, high).background(raised, SQUARE))
    Column(Modifier.align(Alignment.CenterVertically), Arrangement.spacedBy(12.dp)) { bar(130.dp, 13.dp); bar(170.dp, 10.dp); bar(110.dp, 10.dp) }
    bar(104.dp, 44.dp)
}

// -- lists ------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, close: () -> Unit, whole: Boolean = false, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(close, sheetState = rememberBottomSheetState(SheetValue.Hidden,
        if (whole) setOf(SheetValue.Hidden, SheetValue.Expanded) else SheetValue.entries.toSet()), containerColor = LocalColors.current.surface, shape = SQUARE) {
        Text(title, Modifier.padding(20.dp, 0.dp, 20.dp, 10.dp).semantics { heading() }, LocalColors.current.text, style = Type.title)
        content()
    }

@Composable
private fun CountryList(screen: Screen, close: () -> Unit, controller: Controller) = Sheet(tr("Choose a country"), close) {
    val c = LocalColors.current
    LazyColumn(Modifier.navigationBarsPadding()) {
        items(screen.countries, { it.code }) { country ->
            val chosen = country.code == screen.settings.country
            Row(Modifier.fillMaxWidth().background(if (chosen) c.selection else c.surface)
                .clickable(role = Role.Button) { close(); controller.chooseCountry(country.code) }
                .defaultMinSize(minHeight = 50.dp).padding(20.dp, 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Flag(country.code)
                Text(Texts.country(country.code, country.name), Modifier.weight(1f), c.text, style = Type.body)
                Text(country.servers.toString(), color = c.muted, style = Type.body)
            }
        }
        if (screen.loading) item { Text(tr("Loading servers…"), Modifier.padding(20.dp, 14.dp), c.muted, style = Type.small) }
    }
}

/** Which services can be ticked on the main screen. */
@Composable
private fun ServiceList(screen: Screen, close: () -> Unit, controller: Controller) = Sheet(tr("Streaming services"), close) {
    val groups = remember {
        listOf(tr("In many countries") to Services.MAJOR) + Services.byCountry
            .map { (places, services) -> (if (places.size > 1) null else Texts.country(places.first())) to services }
            .sortedWith(compareBy({ it.first == null }, { it.first })).map { (name, services) -> (name ?: tr("Several countries")) to services }
    }
    val offered = screen.settings.offered
    LazyColumn(Modifier.navigationBarsPadding()) {
        items(groups) { (name, services) ->
            Column(Modifier.padding(horizontal = 20.dp).padding(top = 10.dp)) {
                Text(name, color = LocalColors.current.muted, style = Type.small)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (service in services) Tick(service.name, service.key in offered) { on ->
                        controller.offerServices(if (on) offered + service.key else offered - service.key)
                    }
                }
            }
        }
    }
}
