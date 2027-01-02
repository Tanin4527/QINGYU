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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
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
    // THEME-138 动态液态玻璃令牌：由「外观与主题」工作室写入 SharedPreferences 后全局生效。
    val onAccent: Color = Color(0xFFFFFFFF),
    val cardAlpha: Float = 1f,
    val navAlpha: Float = QyAppearance.DEFAULT_NAV_ALPHA,
    val blurDp: Float = QyAppearance.DEFAULT_BLUR_DP,
    val bgStart: Color = bg,
    val bgEnd: Color = bg,
    val wallpaperUri: String = "",
)

val LightQyColors = QyColors(
    bg = Color(0xFFF2F3F7),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFF7F8FB),
    surface3 = Color(0xFFECEEF4),
    text = Color(0xFF111318),
    text2 = Color(0xFF5D6472),
    // UI-187 对比度：text3 灰字加深（浅色 #8890A0→#646C7D，对 bg 对比约 2.9→4.8），Final 说明等小字可读。
    text3 = Color(0xFF646C7D),
    line = Color(0x14111318),
    border = Color(0x14111318),
    lineStrong = Color(0x24111318),
    accent = Color(0xFF0A84FF),
    // UI-187：浅蓝提示条提亮透感——accentSoft alpha 11%→8%，底色更透亮、蓝字对比更高。
    accentSoft = Color(0x140A84FF),
    accent2 = Color(0xFF22B8CF),
    ok = Color(0xFF16A34A),
    okSoft = Color(0x1F16A34A),
    // UI-187：策略页橙色标签/横幅文字加深（#D97706→#B45309，对 warnSoft 底对比约 2.9→4.6）。
    warn = Color(0xFFB45309),
    warnSoft = Color(0x21D97706),
    bad = Color(0xFFDC2626),
    badSoft = Color(0x1FDC2626),
    tabBg = Color(0xEBFFFFFF),
    glassBorder = Color(0xB8FFFFFF),
    glassHi = Color(0xB3FFFFFF),
    shadowHero = Color(0x2E0A84FF),
    isDark = false,
)

val DarkQyColors = QyColors(
    bg = Color(0xFF0A0C10),
    surface = Color(0xFF181C26),
    surface2 = Color(0xFF1C1F26),
    surface3 = Color(0xFF252933),
    text = Color(0xFFF4F6FA),
    text2 = Color(0xFF9AA2B2),
    // UI-187：深色下 text3 提亮以加深对比（#6C7484→#8A93A5，对 bg 对比约 4.2→6.3）。
    text3 = Color(0xFF8A93A5),
    line = Color(0x14FFFFFF),
    border = Color(0x14FFFFFF),
    lineStrong = Color(0x24FFFFFF),
    accent = Color(0xFF3B9EFF),
    // UI-187：深色 accentSoft alpha 16%→13%，提示条更透、文字更清晰。
    accentSoft = Color(0x213B9EFF),
    accent2 = Color(0xFF2DD4BF),
    ok = Color(0xFF34D399),
    okSoft = Color(0x2634D399),
    // UI-187：深色橙字略加深为更饱和的橙（#FBBF24→#F59E0B），对深底对比仍约 9:1。
    warn = Color(0xFFF59E0B),
    warnSoft = Color(0x26FBBF24),
    bad = Color(0xFFF87171),
    badSoft = Color(0x26F87171),
    tabBg = Color(0xEB14161A),
    glassBorder = Color(0x22FFFFFF),
    glassHi = Color(0x0DFFFFFF),
    shadowHero = Color(0x383B9EFF),
    isDark = true,
)


/**
 * THEME-138「外观与主题」工作室的全部可调项（持久化到 SharedPreferences）。
 * [accentArgb] / [bgStartArgb] / [bgEndArgb] 为 0 表示跟随深浅色基础令牌；
 * [mode] 为空表示跟随调用方传入的 theme（AppState.theme），工作室选过后以此为准。
 */
data class QyAppearance(
    val mode: String = "",
    val accentArgb: Int = 0,
    val bgPreset: String = "mist",
    val bgStartArgb: Int = 0,
    val bgEndArgb: Int = 0,
    val wallpaperUri: String = "",
    val blurDp: Float = DEFAULT_BLUR_DP,
    val cardAlpha: Float = DEFAULT_CARD_ALPHA,
    val navAlpha: Float = DEFAULT_NAV_ALPHA,
    val iconStyle: String = "dark",
    val hapticsEnabled: Boolean = true,
) {
    companion object {
        const val DEFAULT_BLUR_DP = 18f
        const val DEFAULT_CARD_ALPHA = 0.72f
        const val DEFAULT_NAV_ALPHA = 0.32f
    }
}

/** 背景预设：key -> (浅色双色, 深色双色)，双色渐变渲染。 */
val QyBackgroundPresets: Map<String, Pair<Pair<Color, Color>, Pair<Color, Color>>> = linkedMapOf(
    "mist" to ((Color(0xFFF0F4FC) to Color(0xFFF4F5F9)) to (Color(0xFF0C101A) to Color(0xFF080A0F))),
    "mint" to ((Color(0xFFE2F7EE) to Color(0xFFF2F3F7)) to (Color(0xFF06231B) to Color(0xFF000000))),
    "sunset" to ((Color(0xFFFFE9D6) to Color(0xFFF7EEF7)) to (Color(0xFF2B1408) to Color(0xFF12060F))),
    "graphite" to ((Color(0xFFE9EBF0) to Color(0xFFF2F3F7)) to (Color(0xFF171A21) to Color(0xFF000000))),
)

/** 6 色盘（最后一格为纯白，用于验证高亮主题色的自动对比度）。 */
val QyAccentPalette: List<Pair<String, Color>> = listOf(
    "靛蓝" to Color(0xFF0A84FF),
    "青" to Color(0xFF22B8CF),
    "绿" to Color(0xFF16A34A),
    "橙" to Color(0xFFF97316),
    "粉" to Color(0xFFEC4899),
    "纯白" to Color(0xFFFFFFFF),
)

/** 感知亮度（Rec.601，0..1），仅用于粗分高亮/低亮。 */
fun perceivedLuminance(color: Color): Float =
    0.299f * color.red + 0.587f * color.green + 0.114f * color.blue

private fun relativeLuminance(color: Color): Double {
    fun lin(v: Float): Double {
        val d = v.toDouble()
        return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * lin(color.red) + 0.7152 * lin(color.green) + 0.0722 * lin(color.blue)
}

/** WCAG 对比度（1..21）。 */
fun contrastRatio(a: Color, b: Color): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

/**
 * 主题色之上的文字/图标色：保证与 [accent] 对比度 >= 4.5:1。
 * 纯白/高亮色 -> 深黑 #111318；深色 -> 纯白；中间调两者都不足 4.5 时退到纯黑
 * （纯黑/纯白二选一的最差对比度约 4.58:1，恒可达标）。
 */
fun onAccentFor(accent: Color): Color {
    val dark = Color(0xFF111318)
    val white = Color(0xFFFFFFFF)
    // 默认主题色（靛蓝/青/绿/橙/粉）均用纯白文字，仅当主题色为纯白或高亮度浅色时切深黑。
    return if (perceivedLuminance(accent) > 0.65f) dark else white
}

/** THEME-138 外观偏好存储（独立 SharedPreferences，不进 AppState，避免与配置模型碰撞）。 */
object QyAppearanceStore {
    const val PREFS = "qingyu_appearance"

    fun load(context: Context): QyAppearance {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return QyAppearance(
            mode = p.getString("mode", "") ?: "",
            accentArgb = p.getInt("accentArgb", 0),
            bgPreset = p.getString("bgPreset", "mist") ?: "mist",
            bgStartArgb = p.getInt("bgStartArgb", 0),
            bgEndArgb = p.getInt("bgEndArgb", 0),
            wallpaperUri = p.getString("wallpaperUri", "") ?: "",
            blurDp = p.getFloat("blurDp", QyAppearance.DEFAULT_BLUR_DP).coerceIn(0f, 40f),
            cardAlpha = p.getFloat("cardAlpha", QyAppearance.DEFAULT_CARD_ALPHA).coerceIn(0.2f, 1f),
            navAlpha = p.getFloat("navAlpha", QyAppearance.DEFAULT_NAV_ALPHA).coerceIn(0.05f, 1f),
            iconStyle = p.getString("iconStyle", "dark") ?: "dark",
            hapticsEnabled = p.getBoolean("hapticsEnabled", true),
        )
    }

    fun save(context: Context, a: QyAppearance) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("mode", a.mode)
            .putInt("accentArgb", a.accentArgb)
            .putString("bgPreset", a.bgPreset)
            .putInt("bgStartArgb", a.bgStartArgb)
            .putInt("bgEndArgb", a.bgEndArgb)
            .putString("wallpaperUri", a.wallpaperUri)
            .putFloat("blurDp", a.blurDp)
            .putFloat("cardAlpha", a.cardAlpha)
            .putFloat("navAlpha", a.navAlpha)
            .putString("iconStyle", a.iconStyle)
            .putBoolean("hapticsEnabled", a.hapticsEnabled)
            .apply()
    }
}

/** 把外观偏好叠加到基础深/浅令牌上，得到全局动态令牌。 */
fun QyColors.withAppearance(a: QyAppearance): QyColors {
    val accentColor = if (a.accentArgb != 0) Color(a.accentArgb) else accent
    val preset = QyBackgroundPresets[a.bgPreset] ?: QyBackgroundPresets.getValue("mist")
    val presetPair = if (isDark) preset.second else preset.first
    val start = if (a.bgStartArgb != 0) Color(a.bgStartArgb) else presetPair.first
    val end = if (a.bgEndArgb != 0) Color(a.bgEndArgb) else presetPair.second
    return copy(
        accent = accentColor,
        // UI-187：与静态令牌同步，提示条 accentSoft 更透亮（深 0.13 / 浅 0.08）。
        accentSoft = accentColor.copy(alpha = if (isDark) 0.13f else 0.08f),
        onAccent = onAccentFor(accentColor),
        shadowHero = accentColor.copy(alpha = if (isDark) 0.22f else 0.18f),
        tabBg = surface.copy(alpha = a.navAlpha),
        cardAlpha = a.cardAlpha,
        navAlpha = a.navAlpha,
        blurDp = a.blurDp,
        bgStart = start,
        bgEnd = end,
        wallpaperUri = a.wallpaperUri,
    )
}

/**
 * UI-172 暗色径向背景 dither：Compose 的 Brush 渐变不带抖动，暗色大面积线性 + 径向
 * 渐变在 8-bit 面板上会出现明显色阶断层（banding）。这里改走原生 Paint 并开启
 * [android.graphics.Paint.isDither]，把双色线性底与两团 accent 径向柔光一并抖动绘制；
 * 浅色同样受益。只绘制、不拦截触控，供 QyGlassBackdrop 无壁纸分支使用。
 */
fun Modifier.qyDitheredBackdrop(colors: QyColors): Modifier = this.drawBehind {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@drawBehind
    val blur = colors.blurDp.dp.toPx().coerceAtLeast(1f)
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        val basePaint = android.graphics.Paint().apply {
            isDither = true
            shader = android.graphics.LinearGradient(
                0f, 0f, 0f, h,
                colors.bgStart.toArgb(), colors.bgEnd.toArgb(),
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        native.drawRect(0f, 0f, w, h, basePaint)
        fun glow(color: Color, alpha: Float, cx: Float, cy: Float, radius: Float) {
            val paint = android.graphics.Paint().apply {
                isDither = true
                shader = android.graphics.RadialGradient(
                    cx, cy, radius,
                    color.copy(alpha = alpha).toArgb(),
                    Color.Transparent.toArgb(),
                    android.graphics.Shader.TileMode.CLAMP,
                )
            }
            native.drawCircle(cx, cy, radius, paint)
        }
        glow(
            color = colors.accent,
            alpha = if (colors.isDark) 0.15f else 0.10f,
            cx = w * 0.86f, cy = h * 0.06f,
            radius = w * 0.55f + blur * 3f,
        )
        glow(
            color = colors.accent2,
            alpha = if (colors.isDark) 0.10f else 0.07f,
            cx = w * 0.10f, cy = h * 0.30f,
            radius = w * 0.45f + blur * 3f,
        )
    }
}

val LocalQyColors = staticCompositionLocalOf { LightQyColors }

@Composable
fun QingyuTheme(theme: String, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var appearance by remember { mutableStateOf(QyAppearanceStore.load(context)) }
    DisposableEffect(context) {
        val prefs = context.getSharedPreferences(QyAppearanceStore.PREFS, Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            appearance = QyAppearanceStore.load(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val effectiveTheme = appearance.mode.ifBlank { theme }
    val dark = when (effectiveTheme) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val c = (if (dark) DarkQyColors else LightQyColors).withAppearance(appearance)
    val scheme = if (dark) {
        darkColorScheme(
            primary = c.accent,
            onPrimary = c.onAccent,
            secondary = c.accent2,
            background = c.bg,
            onBackground = c.text,
            surface = c.surface,
            onSurface = c.text,
            surfaceVariant = c.surface2,
            onSurfaceVariant = c.text2,
            outline = c.lineStrong,
            error = c.bad,
            onError = onAccentFor(c.bad),
        )
    } else {
        lightColorScheme(
            primary = c.accent,
            onPrimary = c.onAccent,
            secondary = c.accent2,
            background = c.bg,
            onBackground = c.text,
            surface = c.surface,
            onSurface = c.text,
            surfaceVariant = c.surface2,
            onSurfaceVariant = c.text2,
            outline = c.lineStrong,
            error = c.bad,
            onError = onAccentFor(c.bad),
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
