package com.yabaiinc.vpn.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.yabaiinc.vpn.finding.BLOCKED
import com.yabaiinc.vpn.finding.CONFIRMED
import com.yabaiinc.vpn.finding.COUNTRY
import com.yabaiinc.vpn.finding.ERROR
import com.yabaiinc.vpn.finding.FULL
import com.yabaiinc.vpn.finding.Found
import com.yabaiinc.vpn.finding.ORIGINALS
import com.yabaiinc.vpn.finding.Service
import com.yabaiinc.vpn.finding.Services
import com.yabaiinc.vpn.finding.UNCONFIRMED
import com.yabaiinc.vpn.finding.UNSURE
import com.yabaiinc.vpn.finding.WRONG_COUNTRY

// -- buttons ----------------------------------------------------------------

/** CHOOSE is the one most important button, STRONG one of several, and QUIET hardly looks like one. */
enum class Kind { CHOOSE, STRONG, PLAIN, DANGER, QUIET }

@Composable
fun Push(text: String, kind: Kind, modifier: Modifier = Modifier, enabled: Boolean = true, about: String = "", before: @Composable (RowScope.() -> Unit)? = null, onClick: () -> Unit) {
    val c = LocalColors.current
    val back = when {
        kind == Kind.QUIET -> Color.Transparent
        !enabled -> c.raised
        kind == Kind.CHOOSE -> YELLOW
        kind == Kind.STRONG -> c.strong
        else -> c.surface
    }
    val shade = when {
        !enabled -> c.muted
        kind == Kind.CHOOSE -> NIGHT
        kind == Kind.STRONG -> Color.White
        kind == Kind.DANGER -> c.bad
        kind == Kind.QUIET -> c.accent
        else -> c.text
    }
    val edge = when (kind) { Kind.PLAIN -> c.edge; Kind.DANGER -> if (enabled) c.bad else c.line; else -> null }
    Surface(onClick, modifier.semantics { role = Role.Button; if (about.isNotEmpty()) contentDescription = about }, enabled, SQUARE,
        back, shade, border = edge?.let { BorderStroke(1.dp, it) }) {
        Row(Modifier.defaultMinSize(minHeight = 48.dp).padding(horizontal = if (kind == Kind.QUIET) 4.dp else 16.dp, vertical = 8.dp),
            Arrangement.Center, Alignment.CenterVertically) {
            before?.invoke(this)
            Text(text, style = if (kind == Kind.PLAIN || kind == Kind.QUIET) Type.body else Type.strong, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun Star(on: Boolean, onClick: () -> Unit) {
    val name = tr(if (on) "Remove from favourites" else "Add to favourites")
    Box(Modifier.size(48.dp).clip(SQUARE).clickable(role = Role.Button, onClickLabel = name, onClick = onClick)
        .semantics { contentDescription = name }, Alignment.Center) {
        Text(if (on) "★" else "☆", color = LocalColors.current.star, style = Type.title)
    }
}

/** Opens the settings. */
@Composable
fun Gear(modifier: Modifier, onClick: () -> Unit) {
    val name = tr("Settings")
    val shade = LocalColors.current.muted
    Box(modifier.size(48.dp).clip(SQUARE).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = name }, Alignment.Center) {
        Canvas(Modifier.size(22.dp)) {
            val wide = size.width
            drawCircle(shade, wide * 0.29f, style = Stroke(wide * 0.17f))
            repeat(8) { tooth ->
                rotate(tooth * 45f) { drawLine(shade, Offset(center.x, wide * 0.02f), Offset(center.x, wide * 0.17f), wide * 0.17f) }
            }
        }
    }
}

@Composable
fun Tick(text: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val c = LocalColors.current
    val back = if (c === LIGHT) c.strong else YELLOW
    Row(Modifier.clip(SQUARE).toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
        .defaultMinSize(minHeight = 48.dp).padding(end = 4.dp).alpha(if (enabled) 1f else 0.45f),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Canvas(Modifier.size(20.dp).clip(SQUARE).background(if (on) back else c.surface).border(1.dp, if (on) back else c.muted, SQUARE)) {
            if (on) drawPath(Path().apply {
                moveTo(size.width * 0.25f, size.height * 0.52f)
                lineTo(size.width * 0.43f, size.height * 0.70f)
                lineTo(size.width * 0.76f, size.height * 0.32f)
            }, if (c === LIGHT) Color.White else NIGHT, style = Stroke(2.dp.toPx(), cap = StrokeCap.Square))
        }
        Text(text, style = Type.body, color = c.text)
    }
}

/** Turns something on as a whole, while [Tick] is for one of its details. */
@Composable
fun Slider(text: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalColors.current
    val back = if (c === LIGHT) c.strong else YELLOW
    val knob = if (!on) c.muted else if (c === LIGHT) Color.White else NIGHT
    Row(Modifier.clip(SQUARE).toggleable(on, role = Role.Switch, onValueChange = onChange).defaultMinSize(minHeight = 48.dp).padding(end = 4.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Canvas(Modifier.size(44.dp, 24.dp).clip(SQUARE).background(if (on) back else c.surface).border(1.dp, if (on) back else c.muted, SQUARE)) {
            val gap = 5.dp.toPx()
            val side = size.height - 2 * gap
            val right = on == (layoutDirection == LayoutDirection.Ltr)
            drawRect(knob, Offset(if (right) size.width - gap - side else gap, gap), Size(side, side))
        }
        Text(text, style = Type.body, color = c.text)
    }
}

/** A frame around something that belongs together. */
@Composable
fun Modifier.card(): Modifier = LocalColors.current.let { c -> clip(SQUARE).background(c.surface).border(1.dp, c.line, SQUARE) }

// -- flags ------------------------------------------------------------------

private const val FLAG_WIDE = 84
private const val FLAG_HIGH = 48

private object Flags {
    private var sheet: ImageBitmap? = null
    private var codes = emptyList<String>()

    fun load(context: Context): Pair<ImageBitmap, List<String>> {
        val found = sheet ?: context.assets.open("flags.png").use(BitmapFactory::decodeStream).asImageBitmap().also {
            sheet = it
            codes = context.assets.open("flags.txt").bufferedReader().use { file -> file.readText().trim().split(' ') }
        }
        return found to codes
    }
}

/** A country's flag, or an empty place of the same size. The name is always beside it. */
@Composable
fun Flag(code: String) {
    val context = LocalContext.current
    val (sheet, codes) = remember { Flags.load(context) }
    val number = codes.indexOf(code)
    Canvas(Modifier.size(24.dp, 16.dp)) {
        if (number >= 0) drawImage(sheet, IntOffset(number % 16 * FLAG_WIDE, number / 16 * FLAG_HIGH), IntSize(72, FLAG_HIGH),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()))
    }
}

// -- what streaming services said -------------------------------------------

private val NAMES = mapOf(FULL to N_("Likely works"), COUNTRY to N_("Right country"), ORIGINALS to N_("Originals only"),
    WRONG_COUNTRY to N_("Wrong country"), UNCONFIRMED to N_("Country unknown"), BLOCKED to N_("Blocked"), ERROR to N_("Test failed"),
    CONFIRMED to N_("Works"), UNSURE to N_("May work"))
private val MEANINGS = mapOf(
    FULL to N_("The service accepts this server, but videos may still not play."),
    COUNTRY to N_("The service sees the right country. It checks for VPNs only when a video starts."),
    ORIGINALS to N_("The service has recognised the VPN and offers only its own titles."),
    WRONG_COUNTRY to N_("The service sees another country."),
    BLOCKED to N_("The service has recognised the VPN and refuses it."),
    ERROR to N_("The service gave no clear answer."),
    CONFIRMED to N_("Checked with a signed-in account: everything is available."),
    UNSURE to N_("Accepted without signing in, but Netflix refuses many such servers once you are signed in. Use “Increase test accuracy” to check."))

/** Marks a text that is translated later, when it is shown. */
private fun N_(text: String) = text

private class Verdict(val service: Service, val kind: String, val region: String) {
    val mark = when (kind) { FULL, COUNTRY, CONFIRMED -> "✓"; ERROR, UNCONFIRMED, UNSURE -> "?"; else -> "✕" }
    val name get() = tr(NAMES.getValue(kind)) + if (kind == WRONG_COUNTRY && region.isNotEmpty()) " (${Texts.country(region)})" else ""

    fun shade(c: Colors) = when (kind) { FULL, COUNTRY, CONFIRMED -> c.good; BLOCKED -> c.bad; ERROR, UNSURE -> c.muted; else -> c.warn }
}

/** Always in the same order. */
private fun verdicts(found: Map<String, Found>, country: String) = Services.ALL.values.mapNotNull { service ->
    found[service.key]?.let { Verdict(service, Services.verdict(service, it, country), it.region) }
}

/** Two columns, each as wide as it has to be. */
@Composable
private fun Pairs(modifier: Modifier, content: @Composable () -> Unit) = Layout(content, modifier) { parts, limits ->
    val gap = 24.dp.roundToPx()
    val between = 7.dp.roundToPx()
    val left = parts.filterIndexed { at, _ -> at % 2 == 0 }.map { it.measure(Constraints(maxWidth = limits.maxWidth / 2)) }
    val across = left.maxOf { it.width } + gap
    val right = parts.filterIndexed { at, _ -> at % 2 == 1 }.map { it.measure(Constraints(maxWidth = maxOf(0, limits.maxWidth - across))) }
    val high = left.zip(right) { one, other -> maxOf(one.height, other.height) }
    layout(across + right.maxOf { it.width }, high.sum() + between * (high.size - 1)) {
        var y = 0
        for ((at, row) in high.withIndex()) {
            left[at].placeRelative(0, y + (row - left[at].height) / 2)
            right[at].placeRelative(across, y + (row - right[at].height) / 2)
            y += row + between
        }
    }
}

/**
 * What each service said, as short marks or as a small table. A tap explains them. [seen] is what each Netflix
 * profile saw, if there are several; Netflix is then underlined, as there is more to read.
 */
@Composable
fun Verdicts(found: Map<String, Found>, country: String, table: Boolean, modifier: Modifier = Modifier, seen: List<Pair<String, Boolean?>> = emptyList()) {
    val all = verdicts(found, country)
    if (all.isEmpty()) return
    val c = LocalColors.current
    val unasked = tr("not checked")
    val working = seen.filter { it.second == true }.joinToString { it.first }
    fun line(one: Verdict) = if (seen.isNotEmpty() && one.service === Services.NETFLIX) TextDecoration.Underline else null
    var explained by remember { mutableStateOf(false) }
    val touch = modifier.clip(SQUARE).clickable(onClickLabel = tr("Streaming services")) { explained = true }
    if (table) Pairs(touch.padding(8.dp, 4.dp)) {
        for (one in all) {
            Text(one.service.name, style = Type.small, color = c.muted, textDecoration = line(one))
            // With the profile to watch with.
            Text("${one.mark}  ${one.name}" + if (one.kind == CONFIRMED && line(one) != null && working.isNotEmpty()) " ($working)" else "", style = Type.small, color = one.shade(c))
        }
    } else FlowRow(touch, Arrangement.spacedBy(14.dp), Arrangement.spacedBy(2.dp)) {
        all.forEach { Text("${it.mark} ${it.service.name}", Modifier.semantics { contentDescription = "${it.service.name}: ${it.name}" }, it.shade(c), style = Type.small, textDecoration = line(it)) }
    }
    if (explained) AlertDialog({ explained = false }, { TextButton({ explained = false }) { Text(tr("Close")) } },
        title = { Text(tr("Streaming services")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                for (one in all) Column {
                    Row { Text(one.service.name, style = Type.strong, color = c.text); Spacer(Modifier.width(10.dp)); Text("${one.mark} ${one.name}", style = Type.small, color = one.shade(c)) }
                    MEANINGS[one.kind]?.let { Text(tr(it), style = Type.small, color = c.muted) }
                    if (line(one) != null) for ((name, works) in seen) Text(when (works) { true -> "✓  $name"; false -> "✕  $name"; null -> "–  $name ($unasked)" },
                        Modifier.padding(top = 4.dp), when (works) { true -> c.good; false -> c.bad; null -> c.muted }, style = Type.small)
                }
            }
        })
}
