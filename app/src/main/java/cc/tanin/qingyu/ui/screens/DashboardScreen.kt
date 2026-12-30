package cc.tanin.qingyu.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import cc.tanin.qingyu.ui.currentExitGroupName
import cc.tanin.qingyu.ui.currentExitLabel
import cc.tanin.qingyu.ui.currentExitNode
import cc.tanin.qingyu.ui.dashboardExitUnavailable
import cc.tanin.qingyu.ui.selectedExitLabel
import cc.tanin.qingyu.ui.selectedItemId
import cc.tanin.qingyu.ui.theme.LocalQyColors
import java.util.Locale
import kotlinx.coroutines.delay

private val dashModes = listOf("rule", "global", "direct")
private val dashModeLabels = listOf("自动分流", "全局代理", "全局直连")
// UI-19：全页统一圆角梯度（主卡 28 / 普通卡 20 / 内嵌面 16），描边一律 1px 高光线（Dp.Hairline）。
private val HeroShape = RoundedCornerShape(28.dp)
private val BentoShape = RoundedCornerShape(20.dp)
private val SpeedShape = RoundedCornerShape(16.dp)
/** 等宽数字：网速/延迟/计数跳动时不左右抖动。 */
private val TabularStyle = TextStyle(fontFeatureSettings = "tnum")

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
    // ALIVE-109：点击「当前节点」卡片时传出当前真实选中节点所在的地区 / 策略组名，
    // 供上层定位到对应组（避免为空或固定落到某个地区）；未接线时仍走 onGoNodes 进节点页。
    onGoNodesInGroup: (String) -> Unit = {},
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
    // ALIVE-109 / ALIVE-112：连接态出口无可用（全部叶子 alive=false / 当前出口明确
    // 不可用 / COMPATIBLE / 实测全超时）= 连接异常，不报已连接。判定统一走
    // dashboardExitUnavailable，不再只比对出口标签——内核 now 仍是真实节点名时
    // 标签不等于无可用文案，旧判定会漏报。顶部状态标签与 Hero 主标题共用此值，
    // 两处同步降级为「连接异常」。未连接时显示用户原本选中的节点，不粘连无可用文案。
    val exitUnavailable = dashboardExitUnavailable(state)
    val selectedLabel = remember(state.nodes, state.groups, state.groupSelections) {
        selectedExitLabel(state)
    }
    val displayExitLabel = if (state.connected) exitLabel else selectedLabel
    val exitGroupName = remember(state.nodes, state.groups, state.groupSelections) {
        currentExitGroupName(state)
    }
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
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 32.dp),
    ) {
        // 顶部栏：品牌 + 连接状态胶囊
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(text = "轻羽", color = c.accent, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
            }
            StatusPill(
                text = when {
                    // UI-105 / ALIVE-109：无可用出口时不报健康「已连接」，降级为连接异常。
                    exitUnavailable -> "连接异常"
                    state.connected -> "已连接"
                    connecting -> "连接中…"
                    else -> "未连接"
                },
                active = state.connected && !exitUnavailable,
            )
        }

        HeroCard(
            state = state,
            connecting = connecting,
            traffic = traffic,
            exitLabel = displayExitLabel,
            exitUnavailable = exitUnavailable,
            onToggleConnect = onToggleConnect,
        )

        Spacer(Modifier.height(16.dp))

        SegmentedToggle(
            options = dashModeLabels,
            selectedIndex = dashModes.indexOf(state.mode).coerceAtLeast(0),
            onSelect = { idx -> onSelectMode(dashModes[idx]) },
        )

        Spacer(Modifier.height(16.dp))

        // 首屏只留当前节点 + 延迟；连接/规则等低频指标收进下方折叠抽屉。
        val ms = exitNode?.ms ?: 0
        // 未连接时不展示估算延迟，避免把估算值误读为真实测速结果。
        val msColor = when {
            !state.connected || exitUnavailable || ms == 0 -> c.text3
            ms < 120 -> c.ok
            ms < 260 -> c.warn
            else -> c.bad
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BentoCard(
                    // UI-105：未连接时与上方「已选节点（连接后生效）」口径一致；
                    // ALIVE-109：未连接显示原本选中的节点名，不粘连无可用文案。
                    title = if (state.connected) "当前节点" else "已选节点",
                    value = displayExitLabel,
                    valueColor = if (exitUnavailable) c.bad else c.text,
                    sub = when {
                        exitUnavailable -> "代理拉取失败 · 点击更新订阅或切换档案"
                        // ALIVE-109：副标题显示当前选中节点真实所在的地区 / 策略组。
                        exitGroupName.isNotBlank() -> "$exitGroupName · 点击选全地区节点"
                        else -> "${Defaults.modeLabels[state.mode] ?: state.mode} · 点击选全地区节点"
                    },
                    modifier = Modifier.weight(1f),
                    // HOTFIX-103：直达「节点」页选全地区节点，不再只进第一个地区组。
                    // ALIVE-109：同时把当前选中节点所在的地区 / 策略组名传给上层定位。
                    onClick = {
                        onGoNodesInGroup(exitGroupName)
                        onGoNodes()
                    },
                )
                BentoCard(
                    title = "节点延迟",
                    value = when {
                        !state.connected -> "未测速"
                        // ALIVE-109：连接异常时不展示历史 / 估算延迟冒充实测。
                        exitUnavailable || ms == 0 -> "—"
                        else -> "$ms ms"
                    },
                    sub = when {
                        exitUnavailable -> "无可用节点 · 点击全部测速"
                        state.connected -> "点击全部测速"
                        else -> "请先连接后测速"
                    },
                    valueColor = msColor,
                    modifier = Modifier.weight(1f),
                    onClick = onTestAll,
                )
            }
        }

        // 2 列「快捷方式」宫格
        val lanIp = remember { localLanIp() }
        val lanOn = state.general.allowWifiAccess
        SectionHeader(title = "快捷方式")
        // HOTFIX-103：节点计数剔除内置策略（builtin 标记或 source 为 builtin）。
        val nodeCount = state.nodes.count { !it.builtin && it.source != "builtin" }
        val shortcuts = listOf(
            ShortcutItem(
                title = "AI",
                value = "查看与设置",
                dot = c.accent,
                icon = Icons.Rounded.SmartToy,
                onClick = onGoAi,
            ),
            ShortcutItem(
                title = "节点",
                value = "$nodeCount 个",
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
        // 首屏快捷入口只露前排 4 个，其余（配置/DNS/插件/局域网）进折叠抽屉，功能不删。
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            shortcuts.take(4).chunked(2).forEach { pair ->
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

        Spacer(Modifier.height(20.dp))

        // 低频内容默认折叠：流量图表、连接/规则指标、其余快捷入口、快捷策略与版本信息。
        var detailsExpanded by rememberSaveable { mutableStateOf(false) }
        DetailsDrawerHeader(expanded = detailsExpanded) { detailsExpanded = !detailsExpanded }
        AnimatedVisibility(
            visible = detailsExpanded,
            enter = expandVertically(animationSpec = tween(280)) + fadeIn(animationSpec = tween(280)),
            exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(180)),
        ) {
            Column {
                Spacer(Modifier.height(12.dp))
                TrafficChartCard(
                    state = state,
                    active = state.connected && state.engineReady,
                    trafficHistory = trafficHistory,
                    engineVersion = engineVersion,
                    onToggleChart = onToggleChart,
                )
                Spacer(Modifier.height(10.dp))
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
                        } else "查看实时连接与运行状态",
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
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    shortcuts.drop(4).chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { item ->
                                ShortcutCard(item = item, modifier = Modifier.weight(1f))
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
                    text = "当前版本 ${Defaults.APP_VERSION} · 代理核心 $footerCore",
                    color = c.text3,
                    fontSize = 11.5.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** 折叠抽屉头：整行可点，箭头随展开状态旋转。 */
@Composable
private fun DetailsDrawerHeader(expanded: Boolean, onToggle: () -> Unit) {
    val c = LocalQyColors.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "detailsChevron",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(BentoShape)
            .background(c.surface)
            .border(Dp.Hairline, c.glassBorder, BentoShape)
            .clickable { onToggle() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = "详情与诊断", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(
                text = "流量图表 · 连接与规则 · 更多入口 · 快捷策略",
                color = c.text3,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = if (expanded) "收起" else "展开",
            tint = if (expanded) c.accent else c.text3,
            modifier = Modifier
                .size(24.dp)
                .rotate(rotation),
        )
    }
}

/** 详细流量图表卡（原 Hero 内图表，UI-19 移入折叠抽屉；图例与折线/柱状切换保留）。 */
@Composable
private fun TrafficChartCard(
    state: AppState,
    active: Boolean,
    trafficHistory: List<TrafficSnapshot>,
    engineVersion: String,
    onToggleChart: () -> Unit,
) {
    val c = LocalQyColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(BentoShape)
            .background(c.surface)
            .border(Dp.Hairline, c.glassBorder, BentoShape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
                    .border(Dp.Hairline, c.line, RoundedCornerShape(999.dp))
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
            active = active,
            history = trafficHistory,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .height(104.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (engineVersion.isNotBlank()) {
                "代理核心 ${RuntimeGuardrails.versionDisplay(engineVersion, MihomoRuntime.BUNDLED_CORE_VERSION)}"
            } else {
                "代理核心未运行"
            },
            color = c.text3,
            fontSize = 11.5.sp,
            style = TabularStyle,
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
    exitLabel: String,
    exitUnavailable: Boolean = false,
    onToggleConnect: () -> Unit,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val connected = state.connected
    val engineReady = state.engineReady
    val shape = HeroShape
    val isRoot = state.runMode == RunMode.ROOT
    val modeText = Defaults.modeLabels[state.mode] ?: state.mode
    // 主状态呼吸感：连接中/已连接时开关轻微缩放，未连接静止。
    val pulseTransition = rememberInfiniteTransition(label = "heroPulse")
    val pulse by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.035f,
        animationSpec = infiniteRepeatable(animation = tween(1600), repeatMode = RepeatMode.Reverse),
        label = "heroPulseScale",
    )
    // 启停过渡：点击后立即进入 loading，直到连接态翻转或 connecting 回落；
    // 15 秒兜底清掉，避免启动失败且状态未变化时开关被永久禁用。
    var pendingToggle by remember { mutableStateOf(false) }
    var sawConnecting by remember { mutableStateOf(false) }
    val transitioning = connecting || pendingToggle
    LaunchedEffect(connected) { pendingToggle = false }
    LaunchedEffect(connecting) {
        if (connecting) {
            sawConnecting = true
        } else if (sawConnecting) {
            sawConnecting = false
            pendingToggle = false
        }
    }
    LaunchedEffect(pendingToggle) {
        if (pendingToggle) {
            delay(15_000)
            pendingToggle = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(Dp.Hairline, if (connected) c.accent.copy(alpha = 0.35f) else c.glassBorder, shape)
            .padding(horizontal = 20.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = when {
                            exitUnavailable -> "连接异常"
                            connected -> "轻羽已连接"
                            connecting -> "轻羽连接中…"
                            else -> "轻羽已就绪"
                        },
                        color = c.text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    ModePill(text = if (isRoot) "Root" else "免 Root", isRoot = isRoot)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    // 未连接时所选节点尚未接管流量，不冒充「当前出口」。
                    text = if (exitUnavailable) {
                        // ALIVE-112：连接异常时不把已死的旧出口名报成「当前出口」。
                        "当前出口 · 无可用节点"
                    } else if (connected) {
                        "当前出口 · $exitLabel"
                    } else {
                        "已选节点（连接后生效） · $exitLabel"
                    },
                    color = if (exitUnavailable) c.bad else c.text2,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    // 版本等诊断信息移入折叠抽屉，首屏只留模式与接管方式。
                    text = when {
                        exitUnavailable ->
                            "无可用节点，请更新订阅或切换配置档案"
                        connected && engineReady && isRoot -> "$modeText · Root 模式接管全部流量"
                        connected && engineReady -> "$modeText · 本机代理模式"
                        connected -> modeText
                        connecting -> "正在启动连接服务…"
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
                    .size(72.dp)
                    .scale(if (connected || connecting) pulse else 1f)
                    .clip(CircleShape)
                    .background(
                        brush = if (connected) Brush.linearGradient(listOf(c.accent, c.accent2)) else SolidColor(c.surface3),
                        shape = CircleShape,
                    )
                    .clickable(enabled = !transitioning) {
                        haptics.confirm()
                        pendingToggle = true
                        onToggleConnect()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (transitioning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(30.dp),
                        color = if (connected) Color.White else c.accent,
                        strokeWidth = 3.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.PowerSettingsNew,
                        contentDescription = "连接开关",
                        tint = if (connected) Color.White else c.text2,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        HorizontalDivider(thickness = Dp.Hairline, color = c.line)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text(text = "↓ 下行", color = c.text3, fontSize = 11.5.sp)
                Text(
                    text = formatSpeed(if (connected && engineReady) traffic.downBytesPerSec else 0L),
                    color = c.text,
                    style = TabularStyle.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
                )
            }
            Spacer(Modifier.width(22.dp))
            Column {
                Text(text = "↑ 上行", color = c.text3, fontSize = 11.5.sp)
                Text(
                    text = formatSpeed(if (connected && engineReady) traffic.upBytesPerSec else 0L),
                    color = c.text,
                    style = TabularStyle.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = if (connected && engineReady) "实时速率" else "尚未接管流量",
                color = c.text3,
                fontSize = 11.sp,
            )
        }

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
 * 速率图：最近 24 个采样点，按当前最大值归一化。
 * 未连接时画一条贴着底部的零基线并标注「连接后显示实时速率」。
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
            .border(Dp.Hairline, c.line, SpeedShape)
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
                text = "连接后显示实时速率",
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
            .border(Dp.Hairline, c.glassBorder, shape)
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
            style = TabularStyle.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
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
            .border(Dp.Hairline, c.glassBorder, shape)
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
            style = TabularStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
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
