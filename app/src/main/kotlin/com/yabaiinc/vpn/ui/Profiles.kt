package com.yabaiinc.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.yabaiinc.vpn.Controller
import com.yabaiinc.vpn.Screen
import com.yabaiinc.vpn.finding.Confirmed
import kotlinx.coroutines.launch

/**
 * Says which Netflix profile the servers are checked with, and opens a list to choose another one, or
 * several to try in turn. Only there with an account that can be used.
 */
@Composable
fun ProfileButton(controller: Controller, screen: Screen, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val account = screen.account?.takeUnless { it.ended } ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    val names = account.names
    val text = when {
        screen.entering -> tr("Opening the profile…")
        account.cycling -> tr("Netflix profiles: {n} of {total}", "n" to names.size, "total" to maxOf(names.size, account.profiles.size))
        else -> tr("Netflix profile: {name}", "name" to names[0].let { if (it.length <= 18) it else it.take(17) + "…" })
    }
    Push("$text ▾", Kind.PLAIN, modifier, enabled && !screen.entering, "$text: ${names.joinToString()}") { open = true }
    if (open) ProfileList(controller, account) { open = false }
}

/** A choice counts once the list is closed, because each one means new questions to Netflix. */
@Composable
private fun ProfileList(controller: Controller, account: Confirmed.Account, close: () -> Unit) {
    val c = LocalColors.current
    val life = rememberCoroutineScope()
    var cycling by remember { mutableStateOf(account.cycling) }
    var ticked by remember { mutableStateOf(account.asked.toSet()) }
    var loading by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf(false) }
    val all = account.profiles

    fun done() {
        close()
        // In the order of the list. With none ticked, everything stays as it was.
        controller.useProfiles(all.keys.filter(ticked::contains), cycling)
    }

    fun load() {
        loading = true
        life.launch {
            problem = !controller.refreshProfiles()
            loading = false
        }
    }

    LaunchedEffect(Unit) { if (all.isEmpty()) load() } // Signed in with an earlier version.
    Sheet(tr("Which profile do you watch with?"), ::done, whole = true) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp, 0.dp, 20.dp, 20.dp).navigationBarsPadding(), Arrangement.spacedBy(6.dp)) {
            if (all.size > 1) {
                Tick(tr("Profile cycling"), cycling) { on ->
                    cycling = on
                    ticked = if (on) account.chosen.filter(all::contains).ifEmpty { all.keys }.toSet() else setOf(account.number)
                }
                Text(tr("If Netflix refuses one profile on a server, the next one is tried. Each additional profile sends more requests to Netflix from your account."),
                    Modifier.padding(bottom = 6.dp), c.muted, style = Type.small)
            }
            Column(if (cycling) Modifier else Modifier.selectableGroup()) {
                for ((number, name) in all) {
                    if (cycling) Tick(name, number in ticked) { on -> ticked = if (on) ticked + number else ticked - number }
                    else Row(Modifier.fillMaxWidth().background(if (number in ticked) c.selection else c.surface)
                        .selectable(number in ticked, role = Role.RadioButton) { ticked = setOf(number); done() }
                        .defaultMinSize(minHeight = 50.dp).padding(12.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, color = c.text, style = Type.body)
                    }
                }
            }
            if (problem) Text(tr("Netflix did not show your profiles. Try again in a moment."), color = c.bad, style = Type.small)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                if (cycling) Push(tr(if (ticked.containsAll(all.keys)) "Deselect all" else "Select all"), Kind.QUIET) {
                    ticked = if (ticked.containsAll(all.keys)) emptySet() else all.keys.toSet()
                }
                Push(tr(if (loading) "Loading your profiles…" else "Refresh the list"), Kind.QUIET, enabled = !loading) { load() }
            }
            Push(tr("Close"), Kind.STRONG, Modifier.fillMaxWidth(), onClick = ::done)
        }
    }
}

/** Says which profiles Netflix did not open. */
@Composable
fun NotOpened(controller: Controller, screen: Screen) {
    if (screen.notOpened.isEmpty()) return
    AlertDialog(controller::noticedProfiles, { TextButton(controller::noticedProfiles) { Text(tr("Close")) } },
        text = { Text(tr("Netflix could not open: {names}. Profiles locked with a PIN cannot be used.", "names" to screen.notOpened.joinToString())) })
}
