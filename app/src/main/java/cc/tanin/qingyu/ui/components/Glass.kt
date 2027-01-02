@file:OptIn(ExperimentalMaterial3Api::class)

package cc.tanin.qingyu.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.remember
import androidx.compose.foundation.Image
import android.net.Uri
import android.os.Build
import android.graphics.BitmapFactory
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import cc.tanin.qingyu.ui.theme.LocalQyColors
import cc.tanin.qingyu.ui.theme.QyColors
import cc.tanin.qingyu.ui.theme.onAccentFor
import cc.tanin.qingyu.ui.theme.qyDitheredBackdrop
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

private val PillShape = RoundedCornerShape(999.dp)
private val TagShape = RoundedCornerShape(6.dp)

/**
 * UI-157 真毛玻璃底座：全局唯一的 [HazeState]，由 QingyuNavHost 根层创建并通过本
 * CompositionLocal 下发；根层 QyGlassBackdrop 以 hazeSource 注册为模糊源，卡片 / 列表行 /
 * 底栏以 hazeEffect 采样它。未提供（预览 / 独立组合）或用户把模糊度调到 0 时为 null /
 * 不启用，容器自动回落到原有的半透明底 + 发丝边框，不崩溃、不遮挡触控。
 */
val LocalHazeState = staticCompositionLocalOf<HazeState?> { null }

/**
 * UI-161 嵌套玻璃深度：GlassGroup / GlassCard 向其内容下发 depth+1，内层玻璃容器
 * （嵌套卡片、分段控件、顶栏圆钮等）据此跳过 hazeEffect，只用半透明底 + 高光描边。
 * 避免玻璃套玻璃时重复采样同一背景源、叠加 tint 把卡面糊成实底，也省一层离屏模糊；
 * 模糊源始终只有根层 QyGlassBackdrop，容器本身永不注册为 source，不会自采样。
 */
val LocalQyGlassDepth = staticCompositionLocalOf { 0 }

/**
 * 当前是否真正启用 Haze 真模糊：有根层状态、外观「模糊度」大于 0，且系统为
 * Android 12（API 31）+（原生 RenderEffect 模糊）。API 26–30 无原生模糊，
 * 平滑回落到半透明底 + 高光描边（见各容器回落分支），不走近实色的 fallback scrim。
 */
@Composable
fun qyHazeActive(colors: QyColors): Boolean =
    LocalHazeState.current != null && colors.blurDp > 0.5f &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * 由动态令牌生成 Haze 样式：模糊半径直接联动外观「模糊度」[QyColors.blurDp]（0–40dp），
 * tint 用 surface 色按容器不透明度缩放，保证文字对比度；低版本（Android 11 及以下，
 * 无原生 RenderEffect 模糊）走 Haze 的 fallback scrim，fallbackTint 抬到至少 88% 不透明，
 * 回落为近实色半透明底 + 调用方描边，安全不崩。Android 12+ 走原生模糊。
 */
fun qyHazeStyle(colors: QyColors, surfaceAlpha: Float): HazeStyle {
    val alpha = surfaceAlpha.coerceIn(0.05f, 1f)
    return HazeStyle(
        backgroundColor = colors.surface,
        tints = listOf(HazeTint(colors.surface.copy(alpha = alpha * 0.22f))),
        blurRadius = colors.blurDp.coerceIn(1f, 40f).dp,
        // UI-172：零噪点——Haze 默认噪点在玻璃卡片上呈白颗粒，点击时尤为刺眼，彻底关闭。
        noiseFactor = 0f,
        fallbackTint = HazeTint(colors.surface.copy(alpha = alpha.coerceAtLeast(0.88f))),
    )
}

/**
 * 给玻璃容器接真实 hazeEffect；未启用时原样返回（回落半透明底）。
 * 调用方须先 clip 到容器形状，否则模糊层是直角矩形、会溢出圆角。
 * inputScale=Auto 让大面积卡片用降采样输入做模糊，控制滚动时的 GPU 成本；
 * 该修饰符只绘制背景、不消费指针事件，不遮挡触控 / 滚动手势。
 */
@Composable
fun Modifier.qyHazeGlass(colors: QyColors, surfaceAlpha: Float): Modifier {
    val state = LocalHazeState.current
    // FIX-190：HazeStyle 必须 remember 稳定化。此前每次重组都新建 style 对象，
    // hazeEffect 修饰符随之失效重建 RenderEffect 并整层重绘；流量（1s）/ 连接（2s）
    // 等周期状态让整屏重组时，所有玻璃容器被连带重绘，是 SlowDraw 的一来源。
    // colors 为 data class，值不变时 remember 不重建，模糊层可被 GPU 缓存复用。
    val style = remember(colors, surfaceAlpha) { qyHazeStyle(colors, surfaceAlpha) }
    // 嵌套在另一层玻璃内（depth > 0）时不再采样，防重复模糊 / tint 叠加；
    // API < 31 回落半透明底 + 描边。两种情况都原样返回，触控不受影响。
    if (state == null || !qyHazeActive(colors) || LocalQyGlassDepth.current > 0) return this
    return this.hazeEffect(state = state, style = style) {
        inputScale = HazeInputScale.Auto
    }
}

/**
 * 折叠 / 展开与状态切换容器的尺寸过渡辅助：220ms 缓动，避免内容增减时高度跳变。
 * 只作用于普通容器（GlassGroup 等）；LazyColumn 行不要用，以免与列表滚动定位打架。
 */
fun Modifier.qyAnimateContentSize(): Modifier =
    this.animateContentSize(
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
    )

/**
 * UI-172 轻按压态：按下时微缩放（默认 0.98）+ 轻压暗，替代 Compose 默认刺眼的亮白
 * Ripple 水波纹（indication = null）。玻璃表面上水波纹会泛白破坏毛玻璃质感，
 * 改用与 iOS 一致的整体缩放反馈；松手自动回弹，不消费额外手势、不影响滚动。
 */
@Composable
fun Modifier.qySoftPressable(
    enabled: Boolean = true,
    pressedScale: Float = 0.98f,
    onClick: () -> Unit,
): Modifier {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        label = "qySoftPressScale",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            alpha = if (pressed && enabled) 0.92f else 1f
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick,
        )
}

/**
 * UI-172 统一不透底圆角毛玻璃面板：26.dp 大圆角、高不透明（约 97%）深/浅玻璃底色、
 * 0.5.dp 高光描边、统一顶栏（标题 + 关闭钮）。弹窗是独立窗口、采样不到根层 hazeSource，
 * 故不用半透明底硬凑毛玻璃——高不透明底色杜绝透底重影，靠渐变 + 顶部内高光保留玻璃质感。
 * 供弹窗 / 底部面板 / 界外页面统一迁移使用，只新增不破坏既有调用方。
 */
@Composable
fun QyGlassPanel(
    modifier: Modifier = Modifier,
    title: String? = null,
    onClose: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(26.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        c.surface.copy(alpha = 0.97f),
                        c.surface2.copy(alpha = 0.97f),
                    ),
                ),
            )
            .qyGlassHighlight(c, 26.dp)
            .border(0.5.dp, c.glassBorder, shape),
    ) {
        if (title != null || onClose != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 14.dp, top = 16.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title.orEmpty(),
                    color = c.text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onClose != null) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(c.surface3.copy(alpha = 0.8f))
                            .qySoftPressable { onClose() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = "✕", color = c.text2, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Column(
            modifier = Modifier.padding(
                start = 20.dp,
                end = 20.dp,
                top = if (title != null || onClose != null) 8.dp else 20.dp,
                bottom = 20.dp,
            ),
            content = content,
        )
    }
}

/** UI-172 统一玻璃弹窗：[QyGlassPanel] + Dialog 外壳，点外部 / 返回键走 [onDismiss]。 */
@Composable
fun QyGlassDialog(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        QyGlassPanel(
            modifier = modifier.fillMaxWidth(),
            title = title,
            onClose = onDismiss,
            content = content,
        )
    }
}

/**
 * UI-172 统一玻璃底部面板容器：顶部拖拽柄 + [QyGlassPanel] 同款不透底大圆角底色。
 * 调用方负责定位（底部对齐 / ModalBottomSheet 的 sheetContent 等），本容器只管外观与顶栏。
 */
@Composable
fun QyGlassSheetContainer(
    modifier: Modifier = Modifier,
    title: String? = null,
    onClose: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalQyColors.current
    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(bottom = 8.dp)
                .size(width = 36.dp, height = 4.dp)
                .clip(PillShape)
                .background(c.lineStrong),
        )
        QyGlassPanel(
            modifier = Modifier.fillMaxWidth(),
            title = title,
            onClose = onClose,
            content = content,
        )
    }
}

/**
 * 液态玻璃光影：顶部柔和光晕 + 顶部内高光细线（颜色取动态令牌 glassHi，无写死蓝 / 黑 / 白）。
 * 须放在 background 之后、border 之前绘制；只画不拦截触控。
 */
fun Modifier.qyGlassHighlight(colors: QyColors, radius: Dp): Modifier = this.drawBehind {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@drawBehind
    val r = radius.toPx().coerceAtMost(minOf(w, h) / 2f)
    val sheenAlpha = (colors.glassHi.alpha * if (colors.isDark) 1.6f else 0.25f)
        .coerceIn(0f, 0.35f)
    // 顶部光晕：上亮下透，营造玻璃受光面。
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(colors.glassHi.copy(alpha = sheenAlpha), Color.Transparent),
            startY = 0f,
            endY = h * 0.5f,
        ),
        cornerRadius = CornerRadius(r, r),
    )
    // 顶部内高光：避开圆角弧段的一条细亮线。
    val inset = r * 0.55f
    if (w > inset * 2f) {
        drawLine(
            color = colors.glassHi.copy(alpha = colors.glassHi.alpha * 0.8f),
            start = Offset(inset, 1.dp.toPx() / 2f),
            end = Offset(w - inset, 1.dp.toPx() / 2f),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

/**
 * iOS 27 Liquid Glass 卡片容器：20–24dp 圆角 + 0.5dp 发丝细边 + 真毛玻璃。
 *
 * UI-157：clip 后接 hazeEffect 采样根层 QyGlassBackdrop（模糊半径联动 c.blurDp），
 * 再叠一层按 cardAlpha 缩放的半透明 surface 与顶部内高光；未启用 Haze（无根层状态 /
 * 模糊度为 0 / 低版本回落）时保持原有半透明底 + 描边。展开 / 收起带 animateContentSize
 * 过渡。仍不使用 shadow()，避免每张卡片单独建阴影层。
 */
@Composable
fun GlassGroup(
    modifier: Modifier = Modifier,
    radius: Dp = 22.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(radius)
    val hazeActive = qyHazeActive(c)
    val depth = LocalQyGlassDepth.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .qyAnimateContentSize()
            .clip(shape)
            .qyHazeGlass(c, c.cardAlpha)
            // UI-161：启用真模糊时卡面只留 cardAlpha 的约 1/3 作 tint 层，让滚动时
            // 背景（壁纸 / 柔光）透过模糊层真正可见，而不是被近实底盖住；
            // 回落（API < 31 / 模糊度 0 / 无根层状态）用足 cardAlpha 保可读性。
            .background(
                c.surface.copy(
                    alpha = if (hazeActive && depth == 0) c.cardAlpha * 0.35f else c.cardAlpha,
                ),
            )
            .qyGlassHighlight(c, radius)
            .border(0.5.dp, c.glassBorder, shape),
    ) {
        // 内容里的内层玻璃容器 depth+1，不再重复采样（防自采样 / tint 叠加）。
        CompositionLocalProvider(LocalQyGlassDepth provides depth + 1) {
            content()
        }
    }
}

/**
 * 通用玻璃卡片（UI-161）：与 [GlassGroup] 同一套真毛玻璃表面——API 31+ 接
 * LocalHazeState 的 hazeEffect（模糊半径联动 c.blurDp、tint 联动 c.cardAlpha），
 * 低版本 / 模糊度 0 回落半透明底 + 高光描边，嵌套时不重复采样。
 * 语义上区别于「分组列表」：单张信息卡用 GlassCard，一组设置行用 GlassGroup。
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = 22.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassGroup(modifier = modifier, radius = radius, content = content)
}

/**
 * LazyColumn 列表项专用的「零阴影玻璃分组」修饰符。
 *
 * 与 [GlassGroup] 视觉一致（20dp 圆角、0.5dp 发丝边框、0.5dp 行间分隔线），但每一行都是独立的
 * Lazy 项：只有首行/末行画圆角与外沿边框，中间行只画左右细边。
 *
 * FIX-190：行不再逐行接 hazeEffect。此前每个可见行都是一次独立模糊采样（源为整屏
 * 内容），滚动时每帧十余次离屏模糊叠加，是 S20 实测 SlowDraw 85 / Janky 13.09% 的
 * 主因。行改为与嵌套玻璃（depth > 0）相同的半透明底（足 cardAlpha）+ 高光描边，
 * 视觉仍为玻璃面；真模糊只保留在非列表的 [GlassGroup] 卡片与底栏等少数容器上。
 */
@Composable
fun Modifier.glassGroupItem(
    index: Int,
    count: Int,
    colors: QyColors,
    radius: Dp = 22.dp,
): Modifier {
    val firstRow = index <= 0
    val lastRow = index >= count - 1
    // 先按整组轮廓裁切本行（首 / 末行圆角），模糊层才不会溢出圆角；
    // 裁切同时让行内点击水波纹收在玻璃轮廓内，不影响触控与滚动手势本身。
    val rowShape = RoundedCornerShape(
        topStart = if (firstRow) radius else 0.dp,
        topEnd = if (firstRow) radius else 0.dp,
        bottomEnd = if (lastRow) radius else 0.dp,
        bottomStart = if (lastRow) radius else 0.dp,
    )
    return this
        .clip(rowShape)
        .drawBehind {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@drawBehind
        val first = index <= 0
        val last = index >= count - 1
        val r = radius.toPx().coerceAtMost(minOf(w, h) / 2f)
        val stroke = 0.5.dp.toPx()
        val half = stroke / 2f
        val inset = half

        // 1) 背景：首行 / 末行带圆角，中间行直角延续
        val bg = Path().apply {
            addRoundRect(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = w,
                    bottom = h,
                    topLeftCornerRadius = CornerRadius(if (first) r else 0f),
                    topRightCornerRadius = CornerRadius(if (first) r else 0f),
                    bottomRightCornerRadius = CornerRadius(if (last) r else 0f),
                    bottomLeftCornerRadius = CornerRadius(if (last) r else 0f),
                ),
            )
        }
        // FIX-190：行无模糊层垫底，用足 cardAlpha 保可读性（同嵌套玻璃回落口径）。
        drawPath(bg, colors.surface.copy(alpha = colors.cardAlpha))
        // 首行顶部光晕 + 内高光，与 GlassGroup 的液态玻璃光影一致。
        if (first) {
            val sheenAlpha = (colors.glassHi.alpha * if (colors.isDark) 1.6f else 0.25f)
                .coerceIn(0f, 0.35f)
            drawPath(
                path = bg,
                brush = Brush.verticalGradient(
                    colors = listOf(colors.glassHi.copy(alpha = sheenAlpha), Color.Transparent),
                    startY = 0f,
                    endY = h * 0.6f,
                ),
            )
            val highlightInset = r * 0.55f
            if (w > highlightInset * 2f) {
                drawLine(
                    color = colors.glassHi.copy(alpha = colors.glassHi.alpha * 0.8f),
                    start = Offset(highlightInset, 1.dp.toPx() / 2f),
                    end = Offset(w - highlightInset, 1.dp.toPx() / 2f),
                    strokeWidth = 1.dp.toPx(),
                )
            }
        }

        // 2) 外沿 0.5dp 边框（只画整组外轮廓，不画行与行之间的接缝）
        val ir = (r - inset).coerceAtLeast(0f)
        val l = inset
        val t = inset
        val rr = w - inset
        val b = h - inset
        val borderPath = Path().apply {
            when {
                first && last -> {
                    addRoundRect(
                        RoundRect(
                            left = l, top = t, right = rr, bottom = b,
                            topLeftCornerRadius = CornerRadius(ir),
                            topRightCornerRadius = CornerRadius(ir),
                            bottomRightCornerRadius = CornerRadius(ir),
                            bottomLeftCornerRadius = CornerRadius(ir),
                        ),
                    )
                }
                first -> {
                    moveTo(l, h)
                    lineTo(l, t + ir)
                    arcTo(Rect(l, t, l + 2 * ir, t + 2 * ir), 180f, 90f, false)
                    lineTo(rr - ir, t)
                    arcTo(Rect(rr - 2 * ir, t, rr, t + 2 * ir), 270f, 90f, false)
                    lineTo(rr, h)
                }
                last -> {
                    moveTo(l, 0f)
                    lineTo(l, b - ir)
                    arcTo(Rect(l, b - 2 * ir, l + 2 * ir, b), 180f, -90f, false)
                    lineTo(rr - ir, b)
                    arcTo(Rect(rr - 2 * ir, b - 2 * ir, rr, b), 90f, -90f, false)
                    lineTo(rr, 0f)
                }
                else -> {
                    moveTo(l, 0f)
                    lineTo(l, h)
                    moveTo(rr, 0f)
                    lineTo(rr, h)
                }
            }
        }
        drawPath(borderPath, colors.glassBorder, style = Stroke(width = stroke))

        // 3) 行间 0.5dp 发丝分隔线（最后一行不画）
        if (!last) {
            drawLine(
                color = colors.line,
                start = Offset(0f, h - half),
                end = Offset(w, h - half),
                strokeWidth = stroke,
            )
        }
        }
}

/** 分组行：标题 + 副标题 + 右侧槽位；默认底部 0.5dp 发丝线。 */
@Composable
fun GlassRow(
    title: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    titleColor: Color = LocalQyColors.current.text,
    onClick: (() -> Unit)? = null,
    showChevron: Boolean = false,
    showDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = LocalQyColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.qySoftPressable { onClick() } else Modifier),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 54.dp)
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = titleColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!sub.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = sub,
                        color = c.text2,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
            if (showChevron) {
                Spacer(Modifier.width(4.dp))
                Text(text = "›", color = c.text3, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (showDivider) HorizontalDivider(thickness = 0.5.dp, color = c.line)
    }
}

@Composable
fun StatusPill(text: String, active: Boolean = false) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier
            .background(if (active) c.okSoft else c.surface, PillShape)
            .border(0.5.dp, if (active) Color.Transparent else c.line, PillShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(7.dp)
                .background(if (active) c.ok else c.text3, CircleShape),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = if (active) c.ok else c.text2,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun ModePill(text: String, isRoot: Boolean) {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .background(if (isRoot) c.warnSoft else c.accentSoft, PillShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            color = if (isRoot) c.warn else c.accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val c = LocalQyColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = c.text2,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (actionText != null && onAction != null) {
            Text(
                text = actionText,
                color = c.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .qySoftPressable { onAction() }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
fun SegmentedToggle(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalQyColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(PillShape)
            .qyHazeGlass(c, c.cardAlpha)
            .background(if (c.isDark) c.surface3.copy(alpha = 0.55f) else c.surface3.copy(alpha = 0.7f))
            .border(0.5.dp, if (c.isDark) c.line else Color.Transparent, PillShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { index, label ->
            val active = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(PillShape)
                    .background(if (active) c.surface else Color.Transparent)
                    .border(
                        width = if (active && !c.isDark) 0.5.dp else 0.dp,
                        color = if (active && !c.isDark) c.line else Color.Transparent,
                        shape = PillShape,
                    )
                    .qySoftPressable { onSelect(index) }
                    .padding(vertical = 9.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (active) c.text else c.text2,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun PillChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .clip(PillShape)
            .background(if (selected) c.accentSoft else c.surface)
            .border(0.5.dp, if (selected) c.accent else c.line, PillShape)
            .qySoftPressable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text = text,
            color = if (selected) c.accent else c.text2,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/** 测速徽标的 6 种状态：拦截 / 未测 / 超时 / 失败 / 正常延迟 / 估算延迟。 */
enum class LatencyBadgeState { REJECT, UNTESTED, TIMEOUT, FAILED, OK, ESTIMATED }

data class LatencyBadgeSpec(
    val state: LatencyBadgeState,
    val label: String,
    val isEstimated: Boolean = false,
)

/**
 * 测速徽标纯映射（可单测，不依赖 Compose）：
 * - rejected（内置 REJECT* 策略节点）→「拦截」，与 ms 无关；
 * - ms > 0 且 isEstimated →「估 N ms」（估算值，不冒充实测）；
 * - ms > 0 →「N ms」；
 * - ms <= 0 且 error 含超时字样 →「超时」；error 非空 →「失败」；
 * - 其余 ms <= 0（新建未测节点）→「未测」，不再误报「拦截」。
 */
fun latencyBadgeSpec(
    ms: Int,
    error: String = "",
    rejected: Boolean = false,
    isEstimated: Boolean = false,
): LatencyBadgeSpec = when {
    rejected -> LatencyBadgeSpec(LatencyBadgeState.REJECT, "拦截")
    ms > 0 && isEstimated ->
        LatencyBadgeSpec(LatencyBadgeState.ESTIMATED, "估 $ms ms", isEstimated = true)
    ms > 0 -> LatencyBadgeSpec(LatencyBadgeState.OK, "$ms ms")
    error.contains("timeout", ignoreCase = true) ||
        error.contains("timed out", ignoreCase = true) ||
        error.contains("超时") ->
        LatencyBadgeSpec(LatencyBadgeState.TIMEOUT, "超时")
    error.isNotBlank() -> LatencyBadgeSpec(LatencyBadgeState.FAILED, "失败")
    else -> LatencyBadgeSpec(LatencyBadgeState.UNTESTED, "未测")
}

@Composable
fun LatencyBadge(
    ms: Int,
    error: String = "",
    rejected: Boolean = false,
    onClick: (() -> Unit)? = null,
    isEstimated: Boolean = false,
) {
    val c = LocalQyColors.current
    val spec = latencyBadgeSpec(ms = ms, error = error, rejected = rejected, isEstimated = isEstimated)
    val (fg, bg) = when (spec.state) {
        LatencyBadgeState.REJECT, LatencyBadgeState.FAILED -> c.bad to c.badSoft
        LatencyBadgeState.TIMEOUT -> c.warn to c.warnSoft
        LatencyBadgeState.UNTESTED, LatencyBadgeState.ESTIMATED -> c.text2 to c.surface3
        LatencyBadgeState.OK -> when {
            ms < 120 -> c.ok to c.okSoft
            ms < 260 -> c.warn to c.warnSoft
            else -> c.bad to c.badSoft
        }
    }
    val pillModifier = if (onClick != null) {
        Modifier.clip(PillShape).background(bg).qySoftPressable { onClick() }
    } else {
        Modifier.background(bg, PillShape)
    }
    // 估算态：灰底（见上）+ 虚线描边，与实测的实色徽标一眼可分。
    val estimatedModifier = if (spec.state == LatencyBadgeState.ESTIMATED) {
        Modifier.drawBehind {
            val stroke = 1.dp.toPx()
            drawRoundRect(
                color = fg,
                topLeft = Offset(stroke / 2f, stroke / 2f),
                size = androidx.compose.ui.geometry.Size(
                    width = (size.width - stroke).coerceAtLeast(0f),
                    height = (size.height - stroke).coerceAtLeast(0f),
                ),
                cornerRadius = CornerRadius(size.height / 2f),
                style = Stroke(
                    width = stroke,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f)),
                ),
            )
        }
    } else {
        Modifier
    }
    Box(
        modifier = pillModifier.then(estimatedModifier).padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text = spec.label,
            color = fg,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun Tag(text: String, kind: String = "muted") {
    val c = LocalQyColors.current
    val fg = when (kind) {
        "sub" -> c.accent
        "local" -> c.text2
        "warn" -> c.warn
        "ok" -> c.ok
        "bad" -> c.bad
        else -> c.text2
    }
    val bg = when (kind) {
        "sub" -> c.accentSoft
        "warn" -> c.warnSoft
        "ok" -> c.okSoft
        "bad" -> c.badSoft
        else -> c.surface3
    }
    Box(
        modifier = Modifier
            .background(bg, TagShape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text = text, color = fg, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** 页面顶部栏（主 Tab 与二级页共用）；onBack 非空时显示「‹ 返回」。 */
@Composable
fun QyTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = LocalQyColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .qyHazeGlass(c, c.cardAlpha)
                    .background(c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.55f)))
                    .border(0.5.dp, if (c.isDark) c.glassBorder else c.line, CircleShape)
                    .qySoftPressable { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = c.text,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = title,
                color = c.text,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Text(
                text = title,
                color = c.text,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        actions()
    }
}

@Composable
fun QyField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    placeholder: String = "",
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val c = LocalQyColors.current
    val placeholderContent: (@Composable () -> Unit)? = if (placeholder.isNotEmpty()) {
        { Text(text = placeholder, color = c.text3, fontSize = 13.sp) }
    } else null
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(text = label, fontSize = 12.sp) },
        placeholder = placeholderContent,
        trailingIcon = trailingIcon,
        visualTransformation = visualTransformation,
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine,
        minLines = minLines,
        textStyle = TextStyle(fontSize = 14.sp, color = c.text),
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = c.accent,
            unfocusedBorderColor = c.lineStrong,
            focusedLabelColor = c.accent,
            unfocusedLabelColor = c.text3,
            cursorColor = c.accent,
            focusedContainerColor = c.surface2,
            unfocusedContainerColor = c.surface2,
        ),
    )
}

@Composable
fun QySwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val c = LocalQyColors.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = c.onAccent,
            checkedTrackColor = if (enabled) c.accent else c.text3,
            uncheckedThumbColor = if (c.isDark) Color(0xFFE5E7EB) else Color.White,
            uncheckedTrackColor = c.surface3,
            uncheckedBorderColor = c.lineStrong,
        ),
    )
}

@Composable
fun QyButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                when {
                    !enabled -> c.surface3
                    primary -> c.accent
                    else -> c.surface
                }
            )
            .border(0.5.dp, if (primary || !enabled) Color.Transparent else c.line, shape)
            .qySoftPressable(enabled = enabled) { onClick() }
            .padding(vertical = 13.dp, horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> c.text3
                primary -> c.onAccent
                else -> c.accent
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

/** 主 Tab 右上角圆形玻璃深浅色快捷切换钮（对齐 v2 原型 ◐）。 */
@Composable
fun QyThemeToggleButton(modifier: Modifier = Modifier) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    val haptics = rememberQyHaptics()
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(CircleShape)
            .qyHazeGlass(c, c.cardAlpha)
            .background(c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.55f)))
            .border(0.5.dp, if (c.isDark) c.glassBorder else c.line, CircleShape)
            .qySoftPressable {
                haptics.tick()
                val cur = cc.tanin.qingyu.ui.theme.QyAppearanceStore.load(context)
                val nextMode = if (c.isDark) "light" else "dark"
                cc.tanin.qingyu.ui.theme.QyAppearanceStore.save(context, cur.copy(mode = nextMode))
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Contrast,
            contentDescription = if (c.isDark) "切换浅色模式" else "切换深色模式",
            tint = c.text,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
fun TopActionButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (primary) c.accent else c.surface)
            .border(0.5.dp, if (primary) Color.Transparent else c.line, shape)
            .qySoftPressable { onClick() }
            .padding(horizontal = 13.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = if (primary) c.onAccent else c.accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    val c = LocalQyColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = c.text3, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun QyProgress(fraction: Float, modifier: Modifier = Modifier) {
    val c = LocalQyColors.current
    LinearProgressIndicator(
        progress = { fraction.coerceIn(0f, 1f) },
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(999.dp)),
        color = c.accent,
        trackColor = c.surface3,
    )
}

@Composable
fun InfoNote(text: String, modifier: Modifier = Modifier) {
    val c = LocalQyColors.current
    Text(
        text = text,
        color = c.text3,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 8.dp),
    )
}

/**
 * iOS / Loon 风格彩色圆角方形图标徽章：30dp、8.5dp 圆角、竖向微渐变底 + 白色 Material 矢量图标。
 */
@Composable
fun SettingIconBadge(
    icon: ImageVector,
    start: Color,
    end: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(30.dp)
            .clip(RoundedCornerShape(8.5.dp))
            .background(Brush.verticalGradient(listOf(start, end))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = onAccentFor(end),
            modifier = Modifier.size(17.dp),
        )
    }
}

/**
 * Loon / iOS 27 风格设置行：可选彩色图标徽章 + 标题 + 副标题 + 右侧槽位 / ›。
 * 发丝分隔线从图标之后（58dp）开始对齐（无图标行从 15dp 开始）。
 */
@Composable
fun SettingsGroupRow(
    title: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    icon: ImageVector? = null,
    iconStart: Color = LocalQyColors.current.accent2,
    iconEnd: Color = LocalQyColors.current.accent,
    titleColor: Color = LocalQyColors.current.text,
    onClick: (() -> Unit)? = null,
    showChevron: Boolean = false,
    showDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = LocalQyColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.qySoftPressable { onClick() } else Modifier),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                SettingIconBadge(icon = icon, start = iconStart, end = iconEnd)
                Spacer(Modifier.width(13.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = titleColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!sub.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = sub,
                        color = c.text2,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
            if (showChevron) {
                Spacer(Modifier.width(4.dp))
                Text(text = "›", color = c.text3, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .padding(start = if (icon != null) 58.dp else 15.dp)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(c.line),
            )
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmText: String = "删除",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalQyColors.current
    // UI-172：统一走不透底玻璃弹窗容器，不再用 Material AlertDialog 的实底 + 默认水波纹。
    QyGlassDialog(onDismiss = onDismiss, title = title) {
        Text(text = message, color = c.text2, fontSize = 14.sp, lineHeight = 20.sp)
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
            }
            TextButton(onClick = { onConfirm(); onDismiss() }) {
                Text(text = confirmText, color = c.bad, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * THEME-138 / GLASS：液态玻璃全局背景。读取动态令牌（渐变 / 壁纸 URI / 模糊度），
 * 在壁纸或渐变上叠两团 accent 柔光；壁纸带半透明遮罩保证文字可读。
 * NavHost 根层铺此背景，并以 hazeSource 注册为 UI-157 真毛玻璃的模糊源；
 * 各页根容器须保持透明，不可再铺不透明 c.bg。
 */
@Composable
fun QyGlassBackdrop(modifier: Modifier = Modifier) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    // 外观页选中的壁纸 URI：全局背景真正展示它（以前只在外观预览卡里出现）。
    val wallpaper = remember(c.wallpaperUri) {
        val raw = c.wallpaperUri.trim()
        if (raw.isEmpty()) null else runCatching {
            context.contentResolver.openInputStream(Uri.parse(raw))?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()?.asImageBitmap()
    }
    Box(modifier = modifier) {
        if (wallpaper != null) {
            Image(
                bitmap = wallpaper,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // 半透明遮罩：保证深/浅色文字在壁纸上仍可读（对齐 v2 原型的玻璃底）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (c.isDark) Color(0xCC0A0C10) else Color(0xB3F2F3F7),
                    ),
            )
        } else {
            // UI-172：无壁纸时走 Theme 的 dither 渐变底（线性底 + 两团径向柔光一并抖动），
            // 抗暗色 8-bit 色阶断层；下方柔光层只在壁纸分支叠加，避免重复绘制。
            Box(modifier = Modifier.fillMaxSize().qyDitheredBackdrop(c))
            return@Box
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val blur = c.blurDp.dp.toPx().coerceAtLeast(1f)
                    val topAlpha = if (c.isDark) 0.15f else 0.10f
                    val sideAlpha = if (c.isDark) 0.10f else 0.07f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c.accent.copy(alpha = topAlpha), Color.Transparent),
                            center = Offset(size.width * 0.86f, size.height * 0.06f),
                            radius = size.width * 0.55f + blur * 3f,
                        ),
                        radius = size.width * 0.55f + blur * 3f,
                        center = Offset(size.width * 0.86f, size.height * 0.06f),
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c.accent2.copy(alpha = sideAlpha), Color.Transparent),
                            center = Offset(size.width * 0.10f, size.height * 0.30f),
                            radius = size.width * 0.45f + blur * 3f,
                        ),
                        radius = size.width * 0.45f + blur * 3f,
                        center = Offset(size.width * 0.10f, size.height * 0.30f),
                    )
                },
        )
    }
}
