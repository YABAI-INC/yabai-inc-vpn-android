package com.yabaiinc.vpn.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yabaiinc.vpn.App
import com.yabaiinc.vpn.R

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MainScreen(app: App, quit: () -> Unit) = Theme {
    val screen by app.controller.screen.collectAsState()
    val globe = remember { GlobeState() }
    val connection = screen.connection
    GlobeLife(globe, LocalContext.current, connection?.country ?: screen.settings.country, when {
        connection == null -> if (screen.testing) Mood.BUSY else Mood.IDLE
        connection.problem -> Mood.PROBLEM
        connection.busy -> Mood.BUSY
        else -> Mood.DONE
    })
    Box(Modifier.fillMaxSize().background(LocalColors.current.window)) {
        SharedTransitionLayout {
            // Which of the two is shown. What it says may change without a transition.
            AnimatedContent(connection, transitionSpec = { fadeIn(tween(260, 60)) togetherWith fadeOut(tween(160)) },
                contentKey = { it != null }, label = "page") { shown ->
                val ball = Modifier.sharedElement(rememberSharedContentState("globe"), this)
                Page { high ->
                    if (shown != null) ConnectedPage(app, screen, shown, globe, ball, high)
                    else ChoosePage(app, screen, globe, ball, high)
                }
            }
        }
    }
    if (!screen.settings.noticeAccepted) Notice(accept = { app.controller.acceptNotice(); app.controller.start() }, quit)
}

/** One column in the middle that scrolls if it has to. */
@Composable
private fun Page(content: @Composable (high: Dp) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
    val high = maxHeight
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(min = high).padding(20.dp, 16.dp)) { content(high - 32.dp) }
    }
}

/** Said once, before anything else happens. */
@Composable
private fun Notice(accept: () -> Unit, quit: () -> Unit) = AlertDialog(
    onDismissRequest = {},
    title = { Text(tr("Welcome to {app}", "app" to stringResource(R.string.app_name))) },
    text = {
        Text(tr("These servers are run by volunteers.") + "\n\n" +
            tr("They let you see the internet as it looks in another country. The people running them can see which sites you visit, and many keep logs.\n\nDo not use them for anything private, and follow the law where you live."),
            Modifier.verticalScroll(rememberScrollState()))
    },
    confirmButton = { TextButton(accept) { Text(tr("I understand")) } },
    dismissButton = { TextButton(quit) { Text(tr("Quit")) } },
)
