package com.yabaiinc.vpn.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.yabaiinc.vpn.App
import com.yabaiinc.vpn.Screen
import com.yabaiinc.vpn.finding.Netflix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Step { EXPLAIN, SIGN_IN, WAIT, PROFILE }

/**
 * Explains, signs in, and asks for the profile. The user signs in on Netflix's own page. Only the session
 * that this page sets is kept, and not the password.
 */
@Composable
fun Accuracy(app: App, screen: Screen, close: () -> Unit) {
    val c = LocalColors.current
    val life = rememberCoroutineScope() // Going back stops whatever is still running.
    var step by remember { mutableStateOf(Step.EXPLAIN) }
    var problem by remember { mutableStateOf("") }
    var cookies by remember { mutableStateOf(emptyMap<String, String>()) }
    var profiles by remember { mutableStateOf(emptyMap<String, String>()) }

    fun enter(number: String) {
        step = Step.WAIT
        life.launch {
            val opened = Netflix.enter(cookies, number)
            if (opened == null) {
                problem = tr("Netflix did not open this profile. If it is locked with a PIN, choose another one, or remove the lock.")
                step = if (profiles.size > 1) Step.PROFILE else Step.EXPLAIN
            } else {
                withContext(Dispatchers.IO) { app.controller.confirmed.signedIn(opened, profiles.getValue(number), profiles) }
                app.controller.accountChanged()
                close()
            }
        }
    }

    fun signedIn(session: Map<String, String>) {
        if (step != Step.SIGN_IN) return
        step = Step.WAIT
        cookies = session
        life.launch {
            profiles = Netflix.profiles(session)
            if (profiles.isEmpty()) {
                problem = tr("Netflix did not show your profiles. Try again in a moment.")
                step = Step.EXPLAIN
            } else if (profiles.size == 1) enter(profiles.keys.first())
            else step = Step.PROFILE
        }
    }

    BackHandler(onBack = close)
    // Taps must not reach what is behind it.
    Column(Modifier.fillMaxSize().background(c.window).clickable(null, null) {}.windowInsetsPadding(WindowInsets.safeDrawing), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(20.dp, 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(tr("Increase test accuracy"), Modifier.weight(1f).semantics { heading() }, c.text, style = Type.title)
            Push(tr("Cancel"), Kind.PLAIN, onClick = close)
        }
        if (step == Step.SIGN_IN) SignIn(Modifier.weight(1f).fillMaxWidth(), ::signedIn)
        else Column(Modifier.weight(1f).widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp, 8.dp), Arrangement.spacedBy(14.dp)) {
            when (step) {
                Step.WAIT -> {
                    Text(tr("Opening the profile…"), color = c.text, style = Type.body)
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), c.progress, c.line)
                }
                Step.PROFILE -> {
                    Text(tr("Which profile do you watch with?"), color = c.text, style = Type.strong)
                    Text(tr("Netflix refuses more servers to some profiles than to others, even within one account."), color = c.muted, style = Type.small)
                    for ((number, name) in profiles) {
                        Box(Modifier.fillMaxWidth().card().clickable(role = Role.Button) { problem = ""; enter(number) }.defaultMinSize(minHeight = 52.dp).padding(16.dp, 8.dp), Alignment.CenterStart) {
                            Text(name, color = c.text, style = Type.strong)
                        }
                    }
                }
                else -> {
                    Text(tr("Netflix refuses many VPN servers only once you are signed in. The usual tests run without an account, so they cannot detect this. If you sign in, the app also checks the best servers with your account."), color = c.text, style = Type.body)
                    Text(tr("You sign in on Netflix's own page. The app does not read your password. It keeps the session on this phone, where other apps cannot read it, and you can sign out in the settings."), color = c.muted, style = Type.small)
                    Text(tr("Use at your own risk: Netflix's terms do not allow automated access, and Netflix may suspend your account. It does not say how many checks are too many, so a low number is safer."), color = c.text, style = Type.body)
                    AccountChecks(app.controller, screen.settings)
                    Text(tr("Only the servers' addresses and whether they work are shared, nothing about you or your account."), color = c.muted, style = Type.small)
                    Push(tr("Sign in…"), Kind.CHOOSE, Modifier.fillMaxWidth()) { problem = ""; step = Step.SIGN_IN }
                }
            }
            if (problem.isNotEmpty()) Text(problem, color = c.bad, style = Type.body)
        }
    }
}

/** Netflix's page, until it has let the user in. */
@SuppressLint("SetJavaScriptEnabled") // The page does not work without. It cannot reach anything of the app's.
@Composable
private fun SignIn(modifier: Modifier, done: (Map<String, String>) -> Unit) {
    val c = LocalColors.current
    var loading by remember { mutableStateOf(true) }
    Box(modifier) {
        AndroidView({ context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = Netflix.AGENT // For phones, there is only advice to get Netflix's own app.
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = object : WebViewClient() {
                    /** Not to other apps. */
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"

                    override fun onPageFinished(view: WebView, url: String) { loading = false; look(url) }

                    override fun doUpdateVisitedHistory(view: WebView, url: String, again: Boolean) = look(url)

                    private fun look(url: String) {
                        if (!Netflix.isInside(url)) return
                        Netflix.session(CookieManager.getInstance().getCookie(Netflix.HOME).orEmpty()).ifEmpty { null }?.let(done)
                    }
                }
                // Not with an earlier session.
                CookieManager.getInstance().removeAllCookies { loadUrl(Netflix.LOGIN) }
            }
        }, Modifier.fillMaxSize(), onRelease = {
            it.stopLoading()
            it.clearCache(true)
            it.destroy()
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies(null) // The session is kept in one place only.
        })
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), c.progress, c.line)
    }
}
