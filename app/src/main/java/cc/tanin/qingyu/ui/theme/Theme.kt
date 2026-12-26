package cc.tanin.qingyu.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * iOS 27 Liquid Glass 颜色令牌 —— 与 v0.8.1 原型 CSS 变量一一对应。
 */
data class QyColors(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val surface3: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val line: Color,
    val border: Color,
    val lineStrong: Color,
    val accent: Color,
    val accentSoft: Color,
    val accent2: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val bad: Color,
    val badSoft: Color,
    val tabBg: Color,
    val glassBorder: Color,
    val glassHi: Color,
    val shadowHero: Color,
    val isDark: Boolean,
)

val LightQyColors = QyColors(
    bg = Color(0xFFF2F3F7),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFF7F8FB),
    surface3 = Color(0xFFECEEF4),
    text = Color(0xFF111318),
    text2 = Color(0xFF5D6472),
    text3 = Color(0xFF8890A0),
    line = Color(0x14111318),
    border = Color(0x14111318),
    lineStrong = Color(0x24111318),
    accent = Color(0xFF0A84FF),
    accentSoft = Color(0x1C0A84FF),
    accent2 = Color(0xFF22B8CF),
    ok = Color(0xFF16A34A),
    okSoft = Color(0x1F16A34A),
    warn = Color(0xFFD97706),
    warnSoft = Color(0x21D97706),
    bad = Color(0xFFDC2626),
    badSoft = Color(0x1FDC2626),
    tabBg = Color(0xEBFFFFFF),
    glassBorder = Color(0x140F172A),
    glassHi = Color(0xA6FFFFFF),
    shadowHero = Color(0x2E0A84FF),
    isDark = false,
)

val DarkQyColors = QyColors(
    bg = Color(0xFF000000),
    surface = Color(0xFF14161A),
    surface2 = Color(0xFF1C1F26),
    surface3 = Color(0xFF252933),
    text = Color(0xFFF4F6FA),
    text2 = Color(0xFF9AA2B2),
    text3 = Color(0xFF6C7484),
    line = Color(0x14FFFFFF),
    border = Color(0x14FFFFFF),
    lineStrong = Color(0x24FFFFFF),
    accent = Color(0xFF3B9EFF),
    accentSoft = Color(0x293B9EFF),
    accent2 = Color(0xFF2DD4BF),
    ok = Color(0xFF34D399),
    okSoft = Color(0x2634D399),
    warn = Color(0xFFFBBF24),
    warnSoft = Color(0x26FBBF24),
    bad = Color(0xFFF87171),
    badSoft = Color(0x26F87171),
    tabBg = Color(0xEB14161A),
    glassBorder = Color(0x1AFFFFFF),
    glassHi = Color(0x0DFFFFFF),
    shadowHero = Color(0x383B9EFF),
    isDark = true,
)

val LocalQyColors = staticCompositionLocalOf { LightQyColors }

@Composable
fun QingyuTheme(theme: String, content: @Composable () -> Unit) {
    val dark = when (theme) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val c = if (dark) DarkQyColors else LightQyColors
    val scheme = if (dark) {
        darkColorScheme(
            primary = c.accent,
            onPrimary = Color.White,
            secondary = c.accent2,
            background = c.bg,
            onBackground = c.text,
            surface = c.surface,
            onSurface = c.text,
            surfaceVariant = c.surface2,
            onSurfaceVariant = c.text2,
            outline = c.lineStrong,
            error = c.bad,
            onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = c.accent,
            onPrimary = Color.White,
            secondary = c.accent2,
            background = c.bg,
            onBackground = c.text,
            surface = c.surface,
            onSurface = c.text,
            surfaceVariant = c.surface2,
            onSurfaceVariant = c.text2,
            outline = c.lineStrong,
            error = c.bad,
            onError = Color.White,
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }

    CompositionLocalProvider(LocalQyColors provides c) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
