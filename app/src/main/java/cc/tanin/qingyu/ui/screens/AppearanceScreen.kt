package cc.tanin.qingyu.ui.screens

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.R
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import cc.tanin.qingyu.ui.theme.QyAccentPalette
import cc.tanin.qingyu.ui.theme.QyAppearance
import cc.tanin.qingyu.ui.theme.QyAppearanceStore
import kotlin.math.roundToInt


/**
 * UI-164：老子页本地液态玻璃胶囊按钮。QyButton 主按钮为 accent 实底满宽
 * （Glass.kt 不在本单 filesTouched），故在本文件内以半透明 accent 渐变 +
 * 描边 + 胶囊圆角替代生硬大蓝实底，透出全局 QyGlassBackdrop 光晕；
 * 次级为半透明 surface 玻璃。字重 SemiBold、留白与主按钮统一。
 */
@Composable
private fun AppearanceGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                when {
                    !enabled -> Brush.horizontalGradient(
                        listOf(c.surface3.copy(alpha = 0.55f), c.surface3.copy(alpha = 0.4f)),
                    )
                    primary -> Brush.horizontalGradient(
                        listOf(c.accent.copy(alpha = 0.26f), c.accent2.copy(alpha = 0.16f)),
                    )
                    else -> Brush.horizontalGradient(
                        listOf(
                            c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.55f)),
                            c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.4f)),
                        ),
                    )
                },
            )
            .border(
                width = 0.8.dp,
                color = when {
                    !enabled -> c.line
                    primary -> c.accent.copy(alpha = 0.55f)
                    else -> if (c.isDark) c.glassBorder else c.line
                },
                shape = shape,
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 13.dp, horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> c.text3
                else -> c.accent
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

private val ModeKeys = listOf("auto", "light", "dark")
private val ModeLabels = listOf("跟随系统", "浅色", "深色")
private val BgPresetLabels = linkedMapOf(
    "mist" to "雾蓝",
    "mint" to "薄荷",
    "sunset" to "落日",
    "graphite" to "石墨",
)
// 预览必须与桌面实际图标一致：直接用与设置页相同的真实羽毛图标预览资源，
// 不再用「羽」字 + 假渐变冒充（APPEAR-146）。
private val IconStyles = listOf(
    Triple("dark", "深色", R.drawable.ic_preview_dark),
    Triple("light", "浅色", R.drawable.ic_preview_light),
    Triple("glass", "玻璃", R.drawable.ic_preview_glass),
    Triple("gold", "金色", R.drawable.ic_preview_gold),
)

/**
 * THEME-138「外观与主题」工作室（轻羽 v2 原型 1:1 落入 Compose）。
 *
 * 全部选项即时写入 SharedPreferences（[QyAppearanceStore]），[cc.tanin.qingyu.ui.theme.QingyuTheme]
 * 监听同一偏好文件并把动态令牌下发全局；深浅色与震动同时经回调同步 AppState（接线方传入）。
 * 导航接线（以本页替换 SettingsSubpages.AppearanceThemeScreen）不在本单 filesTouched，
 * 见 PR「需要维护者跟进」。
 */
@Composable
fun AppearanceScreen(
    onBack: () -> Unit,
    theme: String = "auto",
    onSetTheme: (String) -> Unit = {},
    hapticsEnabled: Boolean = true,
    onSetHapticsEnabled: (Boolean) -> Unit = {},
    appIcon: String = "dark",
    onSetAppIcon: (String) -> Unit = {},
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    val haptics = rememberQyHaptics()
    var appearance by remember { mutableStateOf(QyAppearanceStore.load(context)) }
    // UI-178：RGB 滑块默认收起，需要精细调色时再展开
    var showRgb by remember { mutableStateOf(false) }
    fun update(next: QyAppearance) {
        appearance = next
        QyAppearanceStore.save(context, next)
    }

    val wallpaperPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            update(appearance.copy(wallpaperUri = uri.toString()))
        }
    }

    // UI-164：根容器全透明透出全局 QyGlassBackdrop 光晕，不再铺不透明双色
    // 渐变遮挡；statusBarsPadding 放在 verticalScroll 外层，滚动视口止于
    // 状态栏下方，内容滑动时不再顶进状态栏与标题栏重叠。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "外观与主题", onBack = onBack)

        AppearancePreview(appearance = appearance)

        SectionHeader(title = "深浅色模式")
        val mode = appearance.mode.ifBlank { theme }
        SegmentedToggle(
            options = ModeLabels,
            selectedIndex = ModeKeys.indexOf(mode).coerceAtLeast(0),
            onSelect = { index ->
                haptics.tick()
                update(appearance.copy(mode = ModeKeys[index]))
                onSetTheme(ModeKeys[index])
            },
        )

        Spacer(Modifier.height(16.dp))
        SectionHeader(title = "主题色")
        GlassGroup {
            Column(modifier = Modifier.padding(15.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QyAccentPalette.forEach { (label, color) ->
                        val selected = appearance.accentArgb == color.toArgb()
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .border(
                                        width = if (selected) 2.5.dp else 0.5.dp,
                                        color = if (selected) c.accent else c.lineStrong,
                                        shape = CircleShape,
                                    )
                                    .clickable {
                                        haptics.tick()
                                        update(appearance.copy(accentArgb = color.toArgb()))
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Text(text = "✓", color = c.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(text = label, color = c.text2, fontSize = 11.sp)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { showRgb = !showRgb },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "自己调颜色", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(text = "选一个喜欢的颜色，或展开慢慢调到顺眼为止", color = c.text2, fontSize = 12.sp)
                    }
                    Text(text = if (showRgb) "收起" else "展开", color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                if (showRgb) {
                    RgbSlider("红", c.accent.red) { v ->
                        update(appearance.copy(accentArgb = Color(v, c.accent.green, c.accent.blue).toArgb()))
                    }
                    RgbSlider("绿", c.accent.green) { v ->
                        update(appearance.copy(accentArgb = Color(c.accent.red, v, c.accent.blue).toArgb()))
                    }
                    RgbSlider("蓝", c.accent.blue) { v ->
                        update(appearance.copy(accentArgb = Color(c.accent.red, c.accent.green, v).toArgb()))
                    }
                }
            }
        }
        InfoNote("颜色选得太亮时，按钮上的字会自动变深，保证看得清。")

        SectionHeader(title = "背景")
        GlassGroup {
            Column(modifier = Modifier.padding(15.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BgPresetLabels.forEach { (key, label) ->
                        PillChip(
                            text = label,
                            selected = appearance.bgPreset == key && appearance.bgStartArgb == 0,
                            onClick = {
                                haptics.tick()
                                update(appearance.copy(bgPreset = key, bgStartArgb = 0, bgEndArgb = 0))
                            },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(text = "自定义双色渐变 · 起始色", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                GradientSwatches(selectedArgb = appearance.bgStartArgb) { color ->
                    update(
                        appearance.copy(
                            bgStartArgb = color.toArgb(),
                            bgEndArgb = if (appearance.bgEndArgb == 0) c.bgEnd.toArgb() else appearance.bgEndArgb,
                        ),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(text = "自定义双色渐变 · 结束色", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                GradientSwatches(selectedArgb = appearance.bgEndArgb) { color ->
                    update(
                        appearance.copy(
                            bgEndArgb = color.toArgb(),
                            bgStartArgb = if (appearance.bgStartArgb == 0) c.bgStart.toArgb() else appearance.bgStartArgb,
                        ),
                    )
                }
            }
            GlassRow(
                title = "自定义壁纸",
                sub = if (appearance.wallpaperUri.isBlank()) "未选择 · 使用上方渐变" else "已选择 · 预览区展示",
                showChevron = true,
                showDivider = appearance.wallpaperUri.isNotBlank(),
                onClick = { wallpaperPicker.launch(arrayOf("image/*")) },
            )
            if (appearance.wallpaperUri.isNotBlank()) {
                GlassRow(
                    title = "清除壁纸",
                    titleColor = c.bad,
                    showDivider = false,
                    onClick = { update(appearance.copy(wallpaperUri = "")) },
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        SectionHeader(title = "液态玻璃")
        GlassGroup {
            Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 6.dp)) {
                AppearanceSlider(
                    label = "背景模糊",
                    valueText = when { appearance.blurDp < 12f -> "轻柔"; appearance.blurDp < 28f -> "适中"; else -> "浓郁" },
                    value = appearance.blurDp,
                    range = 0f..40f,
                ) { update(appearance.copy(blurDp = it)) }
                AppearanceSlider(
                    label = "卡片通透感",
                    valueText = alphaWord(appearance.cardAlpha),
                    value = appearance.cardAlpha,
                    range = 0.2f..1f,
                ) { update(appearance.copy(cardAlpha = it)) }
                AppearanceSlider(
                    label = "底栏通透感",
                    valueText = alphaWord(appearance.navAlpha),
                    value = appearance.navAlpha,
                    range = 0.05f..1f,
                ) { update(appearance.copy(navAlpha = it)) }
            }
        }
        InfoNote("拖动后立刻生效：卡片和底部导航会变得更透或更实，背景柔光也会跟着变。")

        SectionHeader(title = "桌面图标")
        GlassGroup {
            Row(
                modifier = Modifier.padding(15.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                IconStyles.forEach { (key, label, previewRes) ->
                    val selected = (appearance.iconStyle.ifBlank { appIcon }) == key
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    // 已选中再点不重复切别名，避免无谓的组件状态写入。
                                    if (selected) return@clickable
                                    haptics.tick()
                                    update(appearance.copy(iconStyle = key))
                                    onSetAppIcon(key)
                                },
                        ) {
                            Image(
                                painter = painterResource(id = previewRes),
                                contentDescription = "桌面图标预览：$label",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .border(
                                        width = if (selected) 2.5.dp else 0.5.dp,
                                        color = if (selected) c.accent else c.lineStrong,
                                        shape = RoundedCornerShape(14.dp),
                                    ),
                            )
                        }
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = label,
                            color = if (selected) c.accent else c.text2,
                            fontSize = 11.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }

        InfoNote("预览与桌面实际图标一致。切换后选择已保存、新图标立即启用；旧入口会在离开 App 后移除，避免切换时退出到桌面，桌面图标刷新可能稍有延迟。")

        Spacer(Modifier.height(16.dp))
        SectionHeader(title = "触感反馈")
        GlassGroup {
            GlassRow(
                title = "操作震动反馈",
                sub = if (hapticsEnabled) "已开启 · 点选与切换时轻微震动" else "已关闭 · 全局触感静默",
                showDivider = false,
                trailing = {
                    QySwitch(
                        checked = hapticsEnabled,
                        onCheckedChange = { enabled ->
                            update(appearance.copy(hapticsEnabled = enabled))
                            onSetHapticsEnabled(enabled)
                        },
                    )
                },
            )
        }

        Spacer(Modifier.height(18.dp))
        AppearanceGlassButton(
            text = "恢复默认外观",
            primary = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                haptics.tick()
                update(
                    QyAppearance(
                        mode = appearance.mode,
                        iconStyle = appearance.iconStyle,
                        hapticsEnabled = appearance.hapticsEnabled,
                    ),
                )
            },
        )
    }
    // UI-164：滚动边缘柔和渐变，内容滑至顶部时渐隐而非硬切进状态栏区域。
    Box(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(36.dp)
            .background(
                Brush.verticalGradient(
                    listOf(c.bgStart.copy(alpha = 0.72f), Color.Transparent),
                ),
            ),
    )
    }
}

/** 顶部实时预览：背景渐变/壁纸 + 玻璃卡片 + 主按钮 + 底部导航。 */
@Composable
private fun AppearancePreview(appearance: QyAppearance) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    val wallpaper = remember(appearance.wallpaperUri) {
        if (appearance.wallpaperUri.isBlank()) {
            null
        } else {
            runCatching {
                val uri = Uri.parse(appearance.wallpaperUri)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                var sample = 1
                while (bounds.outWidth / sample > 1080) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            }.getOrNull()
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(168.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.verticalGradient(listOf(c.bgStart, c.bgEnd)))
            .border(0.5.dp, c.glassBorder, RoundedCornerShape(22.dp)),
    ) {
        if (wallpaper != null) {
            Image(
                bitmap = wallpaper.asImageBitmap(),
                contentDescription = "自定义壁纸预览",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(150.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(c.accent.copy(alpha = 0.28f), Color.Transparent),
                        ),
                    ),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .size(130.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(c.accent2.copy(alpha = 0.24f), Color.Transparent),
                        ),
                    ),
            )
        }
        Column(modifier = Modifier.padding(16.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.surface.copy(alpha = appearance.cardAlpha))
                    .border(0.5.dp, c.glassBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp),
            ) {
                Column {
                    Text(text = "轻羽", color = c.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(3.dp))
                    Text(text = "液态玻璃预览", color = c.text2, fontSize = 12.5.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(c.accent.copy(alpha = 0.26f), c.accent2.copy(alpha = 0.16f)),
                        ),
                    )
                    .border(0.8.dp, c.accent.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            ) {
                Text(text = "连接", color = c.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(34.dp)
                .background(c.surface.copy(alpha = appearance.navAlpha)),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "底部导航预览", color = c.text2, fontSize = 11.sp)
        }
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun GradientSwatches(selectedArgb: Int, onPick: (Color) -> Unit) {
    val c = LocalQyColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        QyAccentPalette.forEach { (_, color) ->
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(
                        width = if (selectedArgb == color.toArgb()) 2.5.dp else 0.5.dp,
                        color = if (selectedArgb == color.toArgb()) c.accent else c.lineStrong,
                        shape = CircleShape,
                    )
                    .clickable { onPick(color) },
            )
        }
    }
}

@Composable
private fun RgbSlider(label: String, value: Float, onChange: (Float) -> Unit) {
    AppearanceSlider(
        label = label,
        valueText = "${(value * 100).roundToInt()}%",
        value = value,
        range = 0f..1f,
        onChange = onChange,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val c = LocalQyColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, color = c.text, fontSize = 13.5.sp, modifier = Modifier.width(96.dp))
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            // Material3 默认拇指是过长的竖条（APPEAR-146 真机反馈），改正常圆形拇指。
            thumb = {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .background(c.accent, CircleShape)
                        .border(2.dp, c.surface, CircleShape),
                )
            },
            track = { sliderState ->
                SliderDefaults.Track(
                    sliderState = sliderState,
                    drawStopIndicator = null,
                    thumbTrackGapSize = 0.dp,
                    modifier = Modifier.height(5.dp),
                    colors = SliderDefaults.colors(
                        activeTrackColor = c.accent,
                        inactiveTrackColor = c.surface3,
                    ),
                )
            },
            colors = SliderDefaults.colors(
                thumbColor = c.accent,
                activeTrackColor = c.accent,
                inactiveTrackColor = c.surface3,
            ),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(text = valueText, color = c.text2, fontSize = 12.5.sp, modifier = Modifier.width(52.dp))
    }
}

/** UI-178：通透感用大白话分档，不再显示百分比数字。 */
private fun alphaWord(alpha: Float): String = when {
    alpha < 0.45f -> "更透"
    alpha < 0.8f -> "适中"
    else -> "更实"
}
