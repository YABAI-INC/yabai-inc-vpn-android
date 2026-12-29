package com.yabaiinc.vpn.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.yabaiinc.vpn.App
import com.yabaiinc.vpn.Controller
import com.yabaiinc.vpn.R
import com.yabaiinc.vpn.Screen
import com.yabaiinc.vpn.finding.Netflix
import com.yabaiinc.vpn.finding.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsSheet(app: App, screen: Screen, close: () -> Unit, accuracy: () -> Unit) = Sheet(tr("Settings"), close, whole = true) {
    val c = LocalColors.current
    val controller = app.controller
    val activity = LocalActivity.current
    val same = "" to tr("Same as the phone")
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp, 0.dp, 20.dp, 20.dp).navigationBarsPadding(), Arrangement.spacedBy(12.dp)) {
        Choice(tr("Language"), listOf(same) + Texts.LANGUAGES.toList(), app.language) { app.chooseLanguage(it, activity) }
        Choice(tr("Appearance"), listOf(same, "light" to tr("Light"), "dark" to tr("Dark")), screen.settings.theme, controller::chooseTheme)
        Tick(tr("Tell me when a new version is available"), screen.settings.checkUpdates) { on ->
            controller.lookForUpdates(on)
            if (on) app.updater.look()
        }
        Text("${stringResource(R.string.app_name)} ${app.updater.version}", color = c.muted, style = Type.small)
        Text("Netflix", Modifier.padding(top = 10.dp).semantics { heading() }, c.text, style = Type.strong)
        val account = screen.account
        val on = screen.settings.useAccount
        Slider(tr("Check servers with your Netflix account"), on, controller::useAccount)
        if (on && account?.ended == false) Text(tr("Turn this off to stop these checks. You stay signed in."), color = c.muted, style = Type.small)
        Text(when {
            account == null -> tr("Netflix refuses many VPN servers only once you are signed in. The usual tests run without an account, so they cannot detect this.")
            account.ended -> tr("Netflix has ended the session.")
            else -> tr("Signed in. Profile: {name}", "name" to account.names.joinToString())
        }, color = c.muted, style = Type.small)
        if (account?.ended == false) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileButton(controller, screen, enabled = on)
            Push(tr("Sign out"), Kind.PLAIN) { signOut(app) }
        }
        else Push(tr(if (account == null) "Increase test accuracy" else "Sign in to Netflix again"), Kind.PLAIN, enabled = on) { close(); accuracy() }
        AccountChecks(controller, screen.settings, on)
        if (account?.ended == false) {
            if (account.cycling) {
                Tick(tr("Profile cycling: stop at the first profile that works"), screen.settings.firstProfileOnly, on, controller::stopAtFirstProfile)
                Text(tr("Turn this off to check every selected profile on each server. This sends more requests from your account."), color = c.muted, style = Type.small)
            }
            Tick(tr("Also check with your account after connecting"), screen.settings.accountOnConnect, on, controller::askOnConnect)
            Text(tr("Checks each selected profile with Netflix again every time you connect. This sends more requests from your account."), color = c.muted, style = Type.small)
        }
    }
}

/** How often the account is used, and who hears of the results. */
@Composable
fun AccountChecks(controller: Controller, settings: Settings, enabled: Boolean = true) {
    val c = LocalColors.current
    val number = settings.accountChecks
    val title = tr("Servers to check with your account (maximum)")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, color = if (enabled) c.text else c.muted, style = Type.body)
            Text(tr("Per test. The daily limit is five times this number."), color = c.muted, style = Type.small)
        }
        Push("−", Kind.PLAIN, enabled = enabled && number > Settings.ACCOUNT_CHECKS.first, about = "$title: ${number - 1}") { controller.checkWithAccount(number - 1) }
        Text("$number", Modifier.widthIn(min = 32.dp).semantics { liveRegion = LiveRegionMode.Polite }, if (enabled) c.text else c.muted, style = Type.strong, textAlign = TextAlign.Center)
        Push("+", Kind.PLAIN, enabled = enabled && number < Settings.ACCOUNT_CHECKS.last, about = "$title: ${number + 1}") { controller.checkWithAccount(number + 1) }
    }
    Tick(tr("Share the results with other users"), settings.shareChecks, onChange = controller::shareChecks)
}

/** Forgets the session, and tells Netflix as a browser would. It may accept the old one for some minutes more. */
private fun signOut(app: App) {
    val confirmed = app.controller.confirmed
    val account = confirmed.account ?: return
    app.scope.launch {
        withContext(Dispatchers.IO) { confirmed.signOut() }
        app.controller.accountChanged()
        Netflix.signOut(account.cookies)
    }
}

/** One of several, by their keys. */
@Composable
fun Choice(title: String, all: List<Pair<String, String>>, chosen: String, choose: (String) -> Unit) {
    val c = LocalColors.current
    var open by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), c.text, style = Type.body)
        Box {
            Row(Modifier.clip(SQUARE).border(1.dp, c.edge, SQUARE).clickable(role = Role.DropdownList, onClickLabel = title) { open = true }
                .defaultMinSize(minHeight = 48.dp).widthIn(180.dp, 220.dp).padding(12.dp, 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Text(all.firstOrNull { it.first == chosen }?.second.orEmpty(), Modifier.weight(1f), c.text, style = Type.body)
                Text("▾", color = c.muted, style = Type.body)
            }
            DropdownMenu(open, { open = false }, containerColor = c.surface) {
                for ((key, name) in all) DropdownMenuItem({ Text(name, color = c.text, style = Type.body) }, { open = false; if (key != chosen) choose(key) },
                    Modifier.background(if (key == chosen) c.selection else c.surface))
            }
        }
    }
}
