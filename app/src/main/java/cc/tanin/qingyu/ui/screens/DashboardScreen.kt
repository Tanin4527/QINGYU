package cc.tanin.qingyu.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.ModePill
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.StatusPill
import cc.tanin.qingyu.ui.currentExitLabel
import cc.tanin.qingyu.ui.currentExitNode
import cc.tanin.qingyu.ui.selectedItemId
import cc.tanin.qingyu.ui.theme.LocalQyColors

private val dashModes = listOf("rule", "global", "direct")
private val dashModeLabels = listOf("自动分流", "全局代理", "全局直连")
private val HeroShape = RoundedCornerShape(24.dp)
private val BentoShape = RoundedCornerShape(18.dp)
private val SpeedShape = RoundedCornerShape(14.dp)

@Composable
fun DashboardScreen(
    state: AppState,
    onToggleConnect: () -> Unit,
    onSelectMode: (String) -> Unit,
    onToggleChart: () -> Unit,
    onGoPolicies: () -> Unit,
    onGoRules: () -> Unit,
    onGoLog: () -> Unit,
    onTestAll: () -> Unit,
) {
    val c = LocalQyColors.current
    // 只在真正影响结果的字段变化时重算，避免每次重组都遍历节点/策略组。
    val exitLabel = remember(state.nodes, state.groups, state.groupSelections) { currentExitLabel(state) }
    val exitNode = remember(state.nodes, state.groups, state.groupSelections) { currentExitNode(state) }
    val enabledRules = remember(state.rules) { state.rules.count { it.on } }
    val enabledSets = remember(state.ruleSets) { state.ruleSets.count { it.on } }
    val dnsTag = remember(state.dns) {
        (listOf("Fake-IP", "Redir-Host")[if (state.dns.mode == "redir-host") 1 else 0]) +
            " · " + if ((state.dns.dohServer + state.dns.doh3Server + state.dns.doqServer).isNotEmpty()) "DoH" else "UDP"
    }
    val quickGroups = remember(state.groups) { state.groups.take(3) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        // 顶部栏：品牌 + 连接状态胶囊
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(text = "轻羽", color = c.accent, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            }
            StatusPill(text = if (state.connected) "已连接" else "未连接", active = state.connected)
        }

        HeroCard(
            state = state,
            exitLabel = exitLabel,
            onToggleConnect = onToggleConnect,
            onToggleChart = onToggleChart,
        )

        Spacer(Modifier.height(12.dp))

        SegmentedToggle(
            options = dashModeLabels,
            selectedIndex = dashModes.indexOf(state.mode).coerceAtLeast(0),
            onSelect = { idx -> onSelectMode(dashModes[idx]) },
        )

        Spacer(Modifier.height(12.dp))

        // Bento 四宫格
        val ms = exitNode?.ms ?: 0
        val msColor = when {
            ms == 0 -> c.text3
            ms < 120 -> c.ok
            ms < 260 -> c.warn
            else -> c.bad
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BentoCard(
                    title = "当前节点",
                    value = exitLabel,
                    sub = "${Defaults.modeLabels[state.mode] ?: state.mode} · ${exitNode?.proto ?: "策略组"}",
                    modifier = Modifier.weight(1f),
                    onClick = onGoPolicies,
                )
                BentoCard(
                    title = "节点延迟",
                    value = if (ms == 0) "—" else "$ms ms",
                    sub = "点击全部测速（本地估算）",
                    valueColor = msColor,
                    modifier = Modifier.weight(1f),
                    onClick = onTestAll,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BentoCard(
                    title = "实时连接",
                    value = if (state.engineReady) "内核运行中" else "内核待接入",
                    sub = if (state.engineReady) "域名 / 规则 / 断开" else "未接管流量 · 查看日志",
                    modifier = Modifier.weight(1f),
                    onClick = onGoLog,
                )
                BentoCard(
                    title = "分流规则",
                    value = "$enabledRules 条启用",
                    sub = "$enabledSets 集 · $dnsTag",
                    modifier = Modifier.weight(1f),
                    onClick = onGoRules,
                )
            }
        }

        SectionHeader(title = "快捷策略", actionText = "全部 ›", onAction = onGoPolicies)

        GlassGroup {
            if (quickGroups.isEmpty()) {
                EmptyState("暂无策略组，点「全部 ›」新建")
            } else {
                quickGroups.forEachIndexed { idx, g ->
                    key(g.id) {
                        QuickPolicyRow(state = state, group = g, showDivider = idx < quickGroups.lastIndex, onClick = onGoPolicies)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = "当前版本 ${Defaults.APP_VERSION} · 免 Root（VpnService）/ Root（TPROXY · MITM 预留）双模式",
            color = c.text3,
            fontSize = 11.5.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun QuickPolicyRow(state: AppState, group: ProxyGroup, showDivider: Boolean, onClick: () -> Unit) {
    val c = LocalQyColors.current
    val selected = selectedItemId(state, group)
    val typeShort = Defaults.groupTypeLabels[group.type]?.substringBefore(" ·") ?: group.type
    GlassRow(
        title = group.name,
        sub = "$typeShort · 当前：${YamlExporter.itemLabel(state, selected)}",
        showDivider = showDivider,
        onClick = onClick,
        showChevron = true,
        trailing = { ModePill(text = typeShort, isRoot = group.type == "fallback") },
    )
}

@Composable
private fun HeroCard(
    state: AppState,
    exitLabel: String,
    onToggleConnect: () -> Unit,
    onToggleChart: () -> Unit,
) {
    val c = LocalQyColors.current
    val connected = state.connected
    val shape = HeroShape
    val isRoot = state.runMode == RunMode.ROOT

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(0.5.dp, if (connected) c.accent.copy(alpha = 0.35f) else c.glassBorder, shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (connected) "轻羽已连接" else "轻羽已就绪",
                        color = c.text,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(8.dp))
                    ModePill(text = if (isRoot) "Root" else "免 Root", isRoot = isRoot)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "当前出口 · $exitLabel",
                    color = c.text2,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (connected) {
                        "${Defaults.modeLabels[state.mode] ?: state.mode} · " +
                            if (state.engineReady) "mihomo 运行中" else "内核待接入（未接管流量）"
                    } else "点击右侧开关开启连接",
                    color = if (connected) c.accent else c.text3,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                )
            }
            Spacer(Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(
                        brush = if (connected) Brush.linearGradient(listOf(c.accent, c.accent2)) else SolidColor(c.surface3),
                        shape = CircleShape,
                    )
                    .clickable { onToggleConnect() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PowerSettingsNew,
                    contentDescription = "连接开关",
                    tint = if (connected) Color.White else c.text2,
                    modifier = Modifier.size(30.dp),
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(thickness = 0.5.dp, color = c.line)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text(text = "↓ 下行", color = c.text3, fontSize = 11.5.sp)
                Text(text = "0.0 KB/s", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(22.dp))
            Column {
                Text(text = "↑ 上行", color = c.text3, fontSize = 11.5.sp)
                Text(text = "0.0 KB/s", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = if (state.engineReady) "实时速率" else "尚未接管流量",
                color = c.text3,
                fontSize = 11.sp,
            )
        }

        // 图表头：图例 + 折线/柱状切换
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                LegendDot(color = c.accent)
                Text(text = "下行", color = c.text3, fontSize = 11.5.sp)
                Spacer(Modifier.width(10.dp))
                LegendDot(color = c.accent2)
                Text(text = "上行", color = c.text3, fontSize = 11.5.sp)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(c.surface2)
                    .border(0.5.dp, c.line, RoundedCornerShape(999.dp))
                    .clickable { onToggleChart() }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = if (state.chartType == "bar") "柱状图 ⇄" else "折线图 ⇄",
                    color = c.accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        SpeedChart(
            chartType = state.chartType,
            active = state.connected && state.engineReady,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .height(104.dp),
        )
    }
}

@Composable
private fun LegendDot(color: Color) {
    Box(
        Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color),
    )
    Spacer(Modifier.width(4.dp))
}

/** 速率图：内核未接入时画一条贴着底部的零基线并标注「内核接入后显示实时速率」。
 * Path / 柱高数组用 drawWithCache + remember 预计算，绘制阶段不分配对象、不触发重组。 */
@Composable
private fun SpeedChart(chartType: String, active: Boolean, modifier: Modifier = Modifier) {
    val c = LocalQyColors.current
    val gridColor = c.line
    val lineColor = c.accent
    val barA = c.accent.copy(alpha = 0.75f)
    val barB = c.accent2.copy(alpha = 0.75f)
    // 24 根柱/折线的高度比例只与 active 有关
    val fractions = remember(active) {
        FloatArray(24) { i -> if (active) 0.08f + ((i * 37) % 40) / 200f else 0f }
    }
    Box(
        modifier = modifier
            .clip(SpeedShape)
            .background(c.surface2)
            .border(0.5.dp, c.line, SpeedShape)
            .drawWithCache {
                val pad = 6.dp.toPx()
                val w = size.width
                val h = size.height
                val cw = (w - pad * 2f).coerceAtLeast(0f)
                val ch = (h - pad * 2f).coerceAtLeast(0f)
                val isBar = chartType == "bar"
                val linePath = if (!isBar) {
                    Path().apply {
                        val steps = 24
                        moveTo(pad, pad + ch - 2f)
                        for (i in 0..steps) {
                            val x = pad + cw * i / steps
                            val f = fractions[i % fractions.size]
                            val y = if (active) pad + ch - ch * f else pad + ch - 2f
                            lineTo(x, y)
                        }
                    }
                } else {
                    null
                }
                onDrawBehind {
                    // 三条水平网格线
                    for (i in 1..3) {
                        val y = pad + ch * i / 4f
                        drawLine(color = gridColor, start = Offset(pad, y), end = Offset(pad + cw, y), strokeWidth = 1f)
                    }
                    if (isBar) {
                        val gap = cw / fractions.size
                        val barW = gap * 0.55f
                        fractions.forEachIndexed { i, f ->
                            val barH = if (active) ch * f else 2f
                            val x = pad + i * gap + (gap - barW) / 2f
                            drawRoundRect(
                                color = if (i % 2 == 0) barA else barB,
                                topLeft = Offset(x, pad + ch - barH),
                                size = Size(barW, barH),
                                cornerRadius = CornerRadius(2f, 2f),
                            )
                        }
                    } else if (linePath != null) {
                        drawPath(linePath, color = lineColor, style = Stroke(width = 2.5f))
                    }
                }
            },
    ) {
        if (!active) {
            Text(
                text = "内核接入后显示实时速率",
                color = c.text3,
                fontSize = 11.5.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

@Composable
private fun BentoCard(
    title: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    val shape = BentoShape
    Column(
        modifier = modifier
            .clip(shape)
            .background(c.surface)
            .border(0.5.dp, c.line, shape)
            .clickable { onClick() }
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = title, color = c.text2, fontSize = 12.5.sp)
            Text(text = "›", color = c.text3, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = value,
            color = valueColor ?: c.text,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = sub,
            color = c.text3,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
