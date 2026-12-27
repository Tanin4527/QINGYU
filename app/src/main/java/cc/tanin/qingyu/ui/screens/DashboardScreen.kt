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
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.MihomoConnections
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.RuntimeGuardrails
import cc.tanin.qingyu.core.engine.TrafficSnapshot
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.ModePill
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.StatusPill
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.currentExitLabel
import cc.tanin.qingyu.ui.currentExitNode
import cc.tanin.qingyu.ui.selectedItemId
import cc.tanin.qingyu.ui.theme.LocalQyColors
import java.util.Locale

private val dashModes = listOf("rule", "global", "direct")
private val dashModeLabels = listOf("自动分流", "全局代理", "全局直连")
private val HeroShape = RoundedCornerShape(24.dp)
private val BentoShape = RoundedCornerShape(18.dp)
private val SpeedShape = RoundedCornerShape(14.dp)

@Composable
fun DashboardScreen(
    state: AppState,
    connecting: Boolean,
    traffic: TrafficSnapshot,
    trafficHistory: List<TrafficSnapshot>,
    engineVersion: String,
    connections: MihomoConnections,
    onToggleConnect: () -> Unit,
    onSelectMode: (String) -> Unit,
    onToggleChart: () -> Unit,
    onGoPolicies: () -> Unit,
    onGoRules: () -> Unit,
    onGoConnections: () -> Unit,
    onTestAll: () -> Unit,
    onGoNodes: () -> Unit = {},
    onGoAi: () -> Unit = {},
    onGoConfig: () -> Unit = {},
    onGoDns: () -> Unit = {},
    onGoExtensions: () -> Unit = {},
    onGoLan: () -> Unit = {},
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
    val activeConnections = connections.connections.size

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
            StatusPill(
                text = when {
                    state.connected -> "已连接"
                    connecting -> "连接中…"
                    else -> "未连接"
                },
                active = state.connected,
            )
        }

        HeroCard(
            state = state,
            connecting = connecting,
            traffic = traffic,
            trafficHistory = trafficHistory,
            engineVersion = engineVersion,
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
                    sub = if (state.connected) "点击全部测速（mihomo 实测）" else "点击全部测速（本地估算）",
                    valueColor = msColor,
                    modifier = Modifier.weight(1f),
                    onClick = onTestAll,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BentoCard(
                    title = "实时连接",
                    value = when {
                        state.connected -> "$activeConnections 条连接"
                        connecting -> "启动中…"
                        else -> "未连接"
                    },
                    sub = if (state.connected) {
                        "累计 ↓ ${formatTotalBytes(connections.downloadTotal)} · ↑ ${formatTotalBytes(connections.uploadTotal)}"
                    } else "查看实时连接与内核状态",
                    modifier = Modifier.weight(1f),
                    onClick = onGoConnections,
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

        // ------------------------------------------------------------ v0.3.0：Loon 3.5.5 风格 2 列「快捷方式」宫格
        val lanIp = remember { localLanIp() }
        val lanOn = state.general.allowWifiAccess
        SectionHeader(title = "快捷方式")
        val shortcuts = listOf(
            ShortcutItem(
                title = "AI",
                value = if (state.mcp.enabled) "MCP 已启用" else "MCP 未启用",
                dot = if (state.mcp.enabled) c.ok else c.text3,
                icon = Icons.Rounded.SmartToy,
                onClick = onGoAi,
            ),
            ShortcutItem(
                title = "节点",
                value = "${state.nodes.count { !it.builtin }} 个",
                dot = c.accent,
                icon = Icons.Rounded.Hub,
                onClick = onGoNodes,
            ),
            ShortcutItem(
                title = "规则",
                value = "$enabledRules 条 · $enabledSets 集",
                dot = c.accent,
                icon = Icons.Rounded.Layers,
                onClick = onGoRules,
            ),
            ShortcutItem(
                title = "连接",
                value = when {
                    state.connected -> "$activeConnections 条活跃"
                    connecting -> "启动中…"
                    else -> "未连接"
                },
                dot = if (state.connected) c.ok else c.text3,
                icon = Icons.Rounded.SwapVert,
                onClick = onGoConnections,
            ),
            ShortcutItem(
                title = "配置",
                value = when {
                    state.useCustomYaml -> state.customYamlName.ifBlank { "自定义配置" }
                    else -> "内置配置"
                },
                dot = if (state.useCustomYaml) c.ok else c.text3,
                icon = Icons.Rounded.Description,
                onClick = onGoConfig,
            ),
            ShortcutItem(
                title = "DNS",
                value = dnsTag,
                dot = c.accent,
                icon = Icons.Rounded.Dns,
                onClick = onGoDns,
            ),
            ShortcutItem(
                title = "插件",
                value = "${state.plugins.size} 个",
                dot = c.accent,
                icon = Icons.Rounded.Extension,
                onClick = onGoExtensions,
            ),
            ShortcutItem(
                title = "局域网共享",
                value = if (lanOn) (lanIp ?: "已开启 :${MihomoRuntime.MIXED_PORT}") else "未开启",
                dot = if (lanOn) c.ok else c.text3,
                icon = Icons.Rounded.Lan,
                onClick = onGoLan,
            ),
        )
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            shortcuts.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { item ->
                        ShortcutCard(
                            item = item,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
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
        val footerCore = RuntimeGuardrails.versionDisplay(engineVersion, MihomoRuntime.BUNDLED_CORE_VERSION)
        Text(
            text = "当前版本 ${Defaults.APP_VERSION} · mihomo $footerCore（arm64-v8a）· " +
                "Root 直开 TUN / 免 Root 本机混合端口 ${MihomoRuntime.MIXED_PORT}",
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
    connecting: Boolean,
    traffic: TrafficSnapshot,
    trafficHistory: List<TrafficSnapshot>,
    engineVersion: String,
    exitLabel: String,
    onToggleConnect: () -> Unit,
    onToggleChart: () -> Unit,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val connected = state.connected
    val engineReady = state.engineReady
    val shape = HeroShape
    val isRoot = state.runMode == RunMode.ROOT
    val modeText = Defaults.modeLabels[state.mode] ?: state.mode
    // v0.3.2：已运行时以二进制 /version 自报为准（与内置构建资产标签不同时标成「构建资产」）
    val versionText = if (engineVersion.isNotBlank()) {
        "mihomo ${RuntimeGuardrails.versionDisplay(engineVersion, MihomoRuntime.BUNDLED_CORE_VERSION)}"
    } else {
        "mihomo 内核（未运行）"
    }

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
                        text = when {
                            connected -> "轻羽已连接"
                            connecting -> "轻羽连接中…"
                            else -> "轻羽已就绪"
                        },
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
                    text = when {
                        connected && engineReady && isRoot -> "$modeText · $versionText · Root 直开 /dev/tun"
                        connected && engineReady -> "$modeText · $versionText · 本机 :${MihomoRuntime.MIXED_PORT}（VpnService 未接管路由）"
                        connected -> "$modeText · $versionText"
                        connecting -> "正在启动内核并验证 GET /version …"
                        else -> "点击右侧开关开启连接"
                    },
                    color = if (connected) c.accent else c.text3,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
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
                    .clickable {
                        haptics.confirm()
                        onToggleConnect()
                    },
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
                Text(
                    text = formatSpeed(if (connected && engineReady) traffic.downBytesPerSec else 0L),
                    color = c.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(22.dp))
            Column {
                Text(text = "↑ 上行", color = c.text3, fontSize = 11.5.sp)
                Text(
                    text = formatSpeed(if (connected && engineReady) traffic.upBytesPerSec else 0L),
                    color = c.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = if (connected && engineReady) "实时速率 · /traffic" else "尚未接管流量",
                color = c.text3,
                fontSize = 11.sp,
            )
        }

        // 图表头：图例 + 折线 / 柱状切换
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
            active = connected && engineReady,
            history = trafficHistory,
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

/**
 * 速率图：数据来自 mihomo `/traffic` 流（最近 24 个采样点，按当前最大值归一化）。
 * 未连接时画一条贴着底部的零基线并标注「连接并验证内核后显示实时速率」。
 */
@Composable
private fun SpeedChart(chartType: String, active: Boolean, history: List<TrafficSnapshot>, modifier: Modifier = Modifier) {
    val c = LocalQyColors.current
    val gridColor = c.line
    val lineDown = c.accent
    val lineUp = c.accent2

    val data = remember(active, history) {
        val down = LongArray(24)
        val up = LongArray(24)
        if (active && history.isNotEmpty()) {
            val offset = 24 - history.size.coerceAtMost(24)
            history.takeLast(24).forEachIndexed { idx, s ->
                val pos = (offset + idx).coerceIn(0, 23)
                down[pos] = s.downBytesPerSec
                up[pos] = s.upBytesPerSec
            }
        }
        var max = 1L
        for (v in down) if (v > max) max = v
        for (v in up) if (v > max) max = v
        FloatArray(24) { down[it].toFloat() / max } to FloatArray(24) { up[it].toFloat() / max }
    }
    val downFractions = data.first
    val upFractions = data.second

    Box(
        modifier = modifier
            .clip(SpeedShape)
            .background(c.surface2)
            .border(0.5.dp, c.line, SpeedShape)
            .drawBehind {
                val pad = 6.dp.toPx()
                val w = size.width
                val h = size.height
                val cw = (w - pad * 2f).coerceAtLeast(0f)
                val ch = (h - pad * 2f).coerceAtLeast(0f)
                val isBar = chartType == "bar"

                // 三条水平网格线
                for (i in 1..3) {
                    val y = pad + ch * i / 4f
                    drawLine(color = gridColor, start = Offset(pad, y), end = Offset(pad + cw, y), strokeWidth = 1f)
                }

                if (isBar) {
                    val gap = cw / 24f
                    val barW = (gap * 0.34f).coerceAtLeast(1f)
                    for (i in 0 until 24) {
                        val base = pad + ch
                        val dF = if (active) downFractions[i] else 0f
                        val uF = if (active) upFractions[i] else 0f
                        val x0 = pad + i * gap + gap * 0.12f
                        val dH = if (active) (ch * dF).coerceAtLeast(1f) else 1f
                        val uH = if (active) (ch * uF).coerceAtLeast(1f) else 1f
                        drawRoundRect(
                            color = lineDown,
                            topLeft = Offset(x0, base - dH),
                            size = Size(barW, dH),
                            cornerRadius = CornerRadius(1.5f, 1.5f),
                        )
                        drawRoundRect(
                            color = lineUp,
                            topLeft = Offset(x0 + barW, base - uH),
                            size = Size(barW, uH),
                            cornerRadius = CornerRadius(1.5f, 1.5f),
                        )
                    }
                } else {
                    val pDown = Path()
                    val pUp = Path()
                    for (i in 0 until 24) {
                        val x = pad + cw * i / 23f
                        val dF = if (active) downFractions[i] else 0f
                        val uF = if (active) upFractions[i] else 0f
                        val yD = pad + ch - (if (active) ch * dF else 2f)
                        val yU = pad + ch - (if (active) ch * uF else 2f)
                        if (i == 0) {
                            pDown.moveTo(x, yD)
                            pUp.moveTo(x, yU)
                        } else {
                            pDown.lineTo(x, yD)
                            pUp.lineTo(x, yU)
                        }
                    }
                    drawPath(pUp, color = lineUp, style = Stroke(width = 2f))
                    drawPath(pDown, color = lineDown, style = Stroke(width = 2.5f))
                }
            },
    ) {
        if (!active) {
            Text(
                text = "连接并验证内核后显示实时速率",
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

private data class ShortcutItem(
    val title: String,
    val value: String,
    val dot: Color?,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

@Composable
private fun ShortcutCard(item: ShortcutItem, modifier: Modifier = Modifier) {
    val c = LocalQyColors.current
    val shape = BentoShape
    Column(
        modifier = modifier
            .clip(shape)
            .background(c.surface)
            .border(0.5.dp, c.line, shape)
            .clickable { item.onClick() }
            .padding(horizontal = 13.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = item.title,
                color = c.text2,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (item.dot != null) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(item.dot),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.value,
            color = c.text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "›",
                color = c.text3,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = item.icon,
                    contentDescription = item.title,
                    tint = c.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** 本机局域网 IPv4（局域网共享卡片用；失败返回 null，不弹权限）。 */
private fun localLanIp(): String? = runCatching {
    val interfaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return null
    val list = ArrayList<java.net.Inet4Address>()
    while (interfaces.hasMoreElements()) {
        val nif = interfaces.nextElement()
        if (!nif.isUp || nif.isLoopback) continue
        val addrs = nif.inetAddresses
        while (addrs.hasMoreElements()) {
            val addr = addrs.nextElement()
            if (addr is java.net.Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) list.add(addr)
        }
    }
    list.firstOrNull()?.hostAddress
}.getOrNull()

private fun formatSpeed(bytesPerSec: Long): String = when {
    bytesPerSec >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
    bytesPerSec >= 1024L -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0)
    else -> "$bytesPerSec B/s"
}

private fun formatTotalBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
