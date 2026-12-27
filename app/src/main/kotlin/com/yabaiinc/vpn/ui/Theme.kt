package com.yabaiinc.vpn.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yabaiinc.vpn.R

@Immutable
class Colors(
    val window: Color,
    val surface: Color,
    val raised: Color,
    /** Between parts. */
    val line: Color,
    /** Around what can be used. */
    val edge: Color,
    val text: Color,
    val muted: Color,
    /** Links. */
    val accent: Color,
    /** Buttons of which there are several. Their text is white. */
    val strong: Color,
    val good: Color,
    val warn: Color,
    val bad: Color,
    val star: Color,
    val selection: Color,
    val progress: Color,
)

// As on the desktop: the icon's yellow, and its black. Everything else is a neutral grey, so that
// yellow means "this is what to press", green "works" and blue "a link, or chosen".
val YELLOW = Color(0xFFFFC629)
val NIGHT = Color(0xFF14171D)
val LIGHT = Colors(
    window = Color(0xFFF5F6F8), surface = Color.White, raised = Color(0xFFEEF0F3), line = Color(0xFFDCE0E6),
    edge = Color(0xFFC0C6D0), text = Color(0xFF181B20), muted = Color(0xFF59616D), accent = Color(0xFF1D5FD1),
    strong = Color(0xFF242933), good = Color(0xFF0F7A57), warn = Color(0xFF965800), bad = Color(0xFFC0322B),
    star = Color(0xFFE09A00), selection = Color(0xFFE3ECFB), progress = Color(0xFFF2AB00),
)
val DARK = Colors(
    window = Color(0xFF121419), surface = Color(0xFF1B1E25), raised = Color(0xFF262A33), line = Color(0xFF323844),
    edge = Color(0xFF4A5262), text = Color(0xFFECEEF2), muted = Color(0xFFA0A8B6), accent = Color(0xFF8AB6FF),
    strong = Color(0xFF363D4B), good = Color(0xFF62D0A2), warn = Color(0xFFF0B35C), bad = Color(0xFFFF8A80),
    star = YELLOW, selection = Color(0xFF2A3954), progress = YELLOW,
)

val LocalColors = staticCompositionLocalOf { LIGHT }
val SQUARE = RoundedCornerShape(4.dp)

/** Inter has no Chinese, Japanese or Korean characters. Android adds its own for the language. */
private val INTER = FontFamily(Font(R.font.inter_regular), Font(R.font.inter_semibold, FontWeight.SemiBold))

object Type {
    val body = TextStyle(fontFamily = INTER, fontSize = 15.sp, lineHeight = 21.sp)
    val small = body.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val strong = body.copy(fontWeight = FontWeight.SemiBold)
    val title = strong.copy(fontSize = 19.sp, lineHeight = 26.sp)
}

@Composable
fun Theme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val c = if (dark) DARK else LIGHT
    // Material's own parts, such as sheets and dialogs, get the same colours.
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.accent, onPrimary = c.surface, background = c.window, onBackground = c.text, surface = c.window,
        onSurface = c.text, onSurfaceVariant = c.muted, surfaceContainerLow = c.surface, surfaceContainerHigh = c.surface,
        outline = c.edge, outlineVariant = c.line)
    val shapes = Shapes(SQUARE, SQUARE, SQUARE, SQUARE, SQUARE)
    val type = Typography(bodyLarge = Type.body, bodyMedium = Type.small, labelLarge = Type.strong, headlineSmall = Type.title)
    MaterialTheme(scheme, shapes, type) { CompositionLocalProvider(LocalColors provides c, content = content) }
}
