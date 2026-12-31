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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.SwapHoriz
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.tanin.qingyu.R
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
import cc.tanin.qingyu.ui.selectedItemId
import cc.tanin.qingyu.ui.theme.LocalQyColors
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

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
    // HERO-141：未连接时 WAN 只标直连出口，绝不并列已选节点名误导为当前出口。
    val displayExitLabel = if (state.connected) exitLabel else "直连出口"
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
    // HERO-139：公网 IP 探测状态。断开时直连探测刷新真实直连出口；连接且内核就绪时
    // 经本机 mixed 代理探测，拿到的是代理出口而非本机直连地址。
    var exitProbe by remember { mutableStateOf<ExitProbeInfo?>(null) }
    var probeLoading by remember { mutableStateOf(false) }
    var probeError by remember { mutableStateOf<String?>(null) }
    var probeNonce by remember { mutableStateOf(0) }
    var showIpDetail by rememberSaveable { mutableStateOf(false) }
    var showLanDetail by rememberSaveable { mutableStateOf(false) }
    val lanInfo = remember(state.connected) { localLanInfo() }
    // HERO-141：首连内核自停回未连接时给可见报错（原因未知就写未知，不静默）。
    // 只认本次连接尝试窗口内的回落；用户手动断开由 onToggleConnect 包装标记抑制。
    var connectError by rememberSaveable { mutableStateOf<String?>(null) }
    var connectAttemptAt by remember { mutableStateOf(0L) }
    var manualDisconnect by remember { mutableStateOf(false) }
    var prevConnecting by remember { mutableStateOf(connecting) }
    var prevConnected by remember { mutableStateOf(state.connected) }
    LaunchedEffect(connecting, state.connected) {
        val now = System.currentTimeMillis()
        if (connecting && !prevConnecting && !state.connected) {
            connectAttemptAt = now
            manualDisconnect = false
            connectError = null
        }
        if (state.connected && !prevConnected) {
            if (connectAttemptAt == 0L) connectAttemptAt = now
            connectError = null
        }
        val fellBack = !state.connected && prevConnected
        val attemptEnded = !connecting && prevConnecting && !state.connected
        if ((fellBack || attemptEnded) && !manualDisconnect &&
            connectAttemptAt != 0L && now - connectAttemptAt <= 120_000L
        ) {
            connectError = "连接失败：内核已停止，原因未知。未建立连接，请重试或查看日志。"
        }
        if (fellBack || attemptEnded) {
            connectAttemptAt = 0L
            manualDisconnect = false
        }
        prevConnecting = connecting
        prevConnected = state.connected
    }
    LaunchedEffect(state.connected, state.engineReady, state.mode, probeNonce) {
        if (state.connected && !state.engineReady) {
            // 内核未就绪时旧直连探针结果立即失效，避免并列直连 IP 冒充代理出口。
            if (exitProbe?.viaProxy != true) exitProbe = null
            probeError = null
            probeLoading = true
            return@LaunchedEffect
        }
        val viaProxy = state.connected && state.engineReady
        if (exitProbe?.viaProxy != viaProxy) exitProbe = null
        probeLoading = true
        probeError = null
        val result = probeExitInfo(viaProxy = viaProxy)
        probeLoading = false
        if (result != null) {
            exitProbe = result
            probeError = null
        } else {
            // HERO-141：探针失败不保留任何旧 IP（尤其直连 IP），显式降级报错。
            exitProbe = null
            probeError = if (viaProxy) {
                "探测失败/连接异常：未能确认代理出口，未显示直连 IP"
            } else {
                "探测失败，点击重新探测"
            }
        }
    }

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
                // HERO-139：顶栏 42dp 羽标（随桌面图标风格）+ 26sp 粗体「轻羽」。
                val logoRes = when (state.appIcon) {
                    "light" -> R.drawable.ic_preview_light
                    "glass" -> R.drawable.ic_preview_glass
                    "gold" -> R.drawable.ic_preview_gold
                    else -> R.drawable.ic_preview_dark
                }
                Image(
                    painter = painterResource(id = logoRes),
                    contentDescription = "轻羽",
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(Dp.Hairline, c.glassBorder, RoundedCornerShape(12.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Text(text = "轻羽", color = c.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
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

        val ms = exitNode?.ms ?: 0
        // 未连接时不展示估算延迟，避免把估算值误读为真实测速结果。
        val msColor = when {
            !state.connected || exitUnavailable || ms == 0 -> c.text3
            ms < 120 -> c.ok
            ms < 260 -> c.warn
            else -> c.bad
        }
        HeroCard(
            state = state,
            connecting = connecting,
            traffic = traffic,
            exitLabel = displayExitLabel,
            exitUnavailable = exitUnavailable,
            exitGroupName = exitGroupName,
            delayMs = ms,
            delayColor = msColor,
            lanInfo = lanInfo,
            exitProbe = exitProbe,
            probeLoading = probeLoading,
            probeError = probeError,
            onToggleConnect = {
                if (state.connected) {
                    manualDisconnect = true
                } else {
                    manualDisconnect = false
                    connectError = null
                }
                onToggleConnect()
            },
            onSelectMode = onSelectMode,
            onWanDetail = { showIpDetail = true },
            onLanDetail = { showLanDetail = true },
            onExitClick = {
                onGoNodesInGroup(exitGroupName)
                onGoNodes()
            },
            onDelayClick = onTestAll,
        )

        if (connectError != null && !state.connected && !connecting) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(BentoShape)
                    .background(c.bad.copy(alpha = 0.10f))
                    .border(Dp.Hairline, c.bad.copy(alpha = 0.35f), BentoShape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = connectError.orEmpty(),
                    color = c.bad,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "知道了",
                    color = c.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { connectError = null }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // HERO-139：Loon 统计卡三联（节点 / 策略组 / 规则集）。
        val nodeCountTop = state.nodes.count { !it.builtin && it.source != "builtin" }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LoonStatCard(
                title = "节点",
                count = nodeCountTop,
                icon = Icons.Rounded.Hub,
                modifier = Modifier.weight(1f),
                onClick = onGoNodes,
            )
            LoonStatCard(
                title = "策略组",
                count = state.groups.size,
                icon = Icons.Rounded.Router,
                modifier = Modifier.weight(1f),
                onClick = onGoPolicies,
            )
            LoonStatCard(
                title = "规则集",
                count = state.ruleSets.size,
                icon = Icons.Rounded.Layers,
                modifier = Modifier.weight(1f),
                onClick = onGoRules,
            )
        }

        if (showIpDetail) {
            PublicIpDetailDialog(
                connected = state.connected,
                exitLabel = displayExitLabel,
                probe = exitProbe,
                loading = probeLoading,
                error = probeError,
                onDismiss = { showIpDetail = false },
                onReprobe = { probeNonce++ },
            )
        }
        if (showLanDetail) {
            LanDetailDialog(
                lanInfo = lanInfo,
                lanSharingOn = state.general.allowWifiAccess,
                onDismiss = { showLanDetail = false },
                onGoLan = {
                    showLanDetail = false
                    onGoLan()
                },
            )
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
    exitGroupName: String = "",
    delayMs: Int = 0,
    delayColor: Color = Color.Unspecified,
    lanInfo: LanInfo? = null,
    exitProbe: ExitProbeInfo? = null,
    probeLoading: Boolean = false,
    probeError: String? = null,
    onToggleConnect: () -> Unit,
    onSelectMode: (String) -> Unit,
    onWanDetail: () -> Unit,
    onLanDetail: () -> Unit,
    onExitClick: () -> Unit,
    onDelayClick: () -> Unit,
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
            .padding(horizontal = 18.dp, vertical = 18.dp),
    ) {
        // 1) 连接状态 + 52dp 开关
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    exitUnavailable -> c.bad
                                    connected -> c.ok
                                    connecting -> c.warn
                                    else -> c.text3
                                },
                            ),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when {
                            exitUnavailable -> "连接异常"
                            connected -> "已连接"
                            connecting -> "连接中…"
                            else -> "未连接"
                        },
                        color = c.text,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    ModePill(text = if (isRoot) "Root" else "免 Root", isRoot = isRoot)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when {
                        exitUnavailable -> "无可用节点，请更新订阅或切换配置档案"
                        connected && engineReady && isRoot -> "$modeText · Root 模式接管全部流量"
                        connected && engineReady -> "$modeText · 本机代理模式"
                        connected -> modeText
                        connecting -> "正在启动连接服务…"
                        else -> "点击右侧开关开启连接"
                    },
                    color = if (connected && !exitUnavailable) c.accent else c.text3,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                )
            }
            Spacer(Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .scale(if (connected || connecting) pulse else 1f)
                    .shadow(
                        elevation = if (connected) 12.dp else 2.dp,
                        shape = CircleShape,
                        ambientColor = c.accent.copy(alpha = 0.5f),
                        spotColor = c.accent.copy(alpha = 0.5f),
                    )
                    .clip(CircleShape)
                    .background(
                        brush = if (connected) Brush.linearGradient(listOf(c.accent, c.accent2)) else SolidColor(c.surface3),
                        shape = CircleShape,
                    )
                    .border(Dp.Hairline, if (connected) Color.Transparent else c.glassBorder, CircleShape)
                    .clickable(enabled = !transitioning) {
                        haptics.confirm()
                        pendingToggle = true
                        onToggleConnect()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (transitioning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = if (connected) Color.White else c.accent,
                        strokeWidth = 3.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.PowerSettingsNew,
                        contentDescription = "连接开关",
                        tint = if (connected) Color.White else c.text2,
                        modifier = Modifier.size(25.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // 2) 三模式分段器
        SegmentedToggle(
            options = dashModeLabels,
            selectedIndex = dashModes.indexOf(state.mode).coerceAtLeast(0),
            onSelect = { idx -> onSelectMode(dashModes[idx]) },
        )

        Spacer(Modifier.height(14.dp))

        // 3) WAN ↔ LAN 骨架卡
        WanLanSkeletonCard(
            connected = connected,
            exitLabel = exitLabel,
            exitUnavailable = exitUnavailable,
            exitGroupName = exitGroupName,
            delayMs = delayMs,
            delayColor = if (delayColor == Color.Unspecified) c.text3 else delayColor,
            lanInfo = lanInfo,
            lanSharingOn = state.general.allowWifiAccess,
            exitProbe = exitProbe,
            probeLoading = probeLoading,
            probeError = probeError,
            onWanDetail = onWanDetail,
            onLanDetail = onLanDetail,
            onExitClick = onExitClick,
            onDelayClick = onDelayClick,
        )

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(thickness = Dp.Hairline, color = c.line)

        // 4) 横排上下行速率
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
                    style = TabularStyle.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
                )
            }
            Spacer(Modifier.width(26.dp))
            Column {
                Text(text = "↑ 上行", color = c.text3, fontSize = 11.5.sp)
                Text(
                    text = formatSpeed(if (connected && engineReady) traffic.upBytesPerSec else 0L),
                    color = c.text,
                    style = TabularStyle.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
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

/**
 * WAN↔LAN 骨架卡（HERO-141）：点 ⇄ 图标或 WAN/LAN 标签互切上下位置，
 * 「详情」弹窗入口保留不变。未连接时 WAN 只标直连出口、不并列已选节点名；
 * 已连接但探针失败时显式降级为「探测失败/连接异常」，不显示直连 IP，
 * 延迟未知显式标注。
 */
@Composable
private fun WanLanSkeletonCard(
    connected: Boolean,
    exitLabel: String,
    exitUnavailable: Boolean,
    exitGroupName: String,
    delayMs: Int,
    delayColor: Color,
    lanInfo: LanInfo?,
    lanSharingOn: Boolean,
    exitProbe: ExitProbeInfo?,
    probeLoading: Boolean,
    probeError: String? = null,
    onWanDetail: () -> Unit,
    onLanDetail: () -> Unit,
    onExitClick: () -> Unit,
    onDelayClick: () -> Unit,
) {
    val c = LocalQyColors.current
    val innerShape = RoundedCornerShape(20.dp)
    var wanFirst by rememberSaveable { mutableStateOf(true) }
    val toggleOrder = { wanFirst = !wanFirst }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(innerShape)
            .background(c.surface2)
            .border(Dp.Hairline, c.line, innerShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        if (wanFirst) {
            WanSection(
                connected = connected,
                exitLabel = exitLabel,
                exitUnavailable = exitUnavailable,
                exitGroupName = exitGroupName,
                delayMs = delayMs,
                delayColor = delayColor,
                exitProbe = exitProbe,
                probeLoading = probeLoading,
                probeError = probeError,
                onToggleOrder = toggleOrder,
                onWanDetail = onWanDetail,
                onExitClick = onExitClick,
                onDelayClick = onDelayClick,
            )
        } else {
            LanSection(
                lanInfo = lanInfo,
                lanSharingOn = lanSharingOn,
                onToggleOrder = toggleOrder,
                onLanDetail = onLanDetail,
            )
        }

        // 中段双向链路：⇄ 图标可点互切 WAN/LAN 位置
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            contentAlignment = Alignment.Center,
        ) {
            HorizontalDivider(
                thickness = Dp.Hairline,
                color = if (connected && !exitUnavailable) c.accent.copy(alpha = 0.45f) else c.lineStrong,
                modifier = Modifier.padding(horizontal = 26.dp),
            )
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(if (connected && !exitUnavailable) c.accentSoft else c.surface3)
                    .border(
                        Dp.Hairline,
                        if (connected && !exitUnavailable) c.accent.copy(alpha = 0.4f) else c.line,
                        CircleShape,
                    )
                    .clickable { toggleOrder() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SwapHoriz,
                    contentDescription = "互切 WAN 与 LAN 位置",
                    tint = if (connected && !exitUnavailable) c.accent else c.text3,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        if (wanFirst) {
            LanSection(
                lanInfo = lanInfo,
                lanSharingOn = lanSharingOn,
                onToggleOrder = toggleOrder,
                onLanDetail = onLanDetail,
            )
        } else {
            WanSection(
                connected = connected,
                exitLabel = exitLabel,
                exitUnavailable = exitUnavailable,
                exitGroupName = exitGroupName,
                delayMs = delayMs,
                delayColor = delayColor,
                exitProbe = exitProbe,
                probeLoading = probeLoading,
                probeError = probeError,
                onToggleOrder = toggleOrder,
                onWanDetail = onWanDetail,
                onExitClick = onExitClick,
                onDelayClick = onDelayClick,
            )
        }
    }
}

/** 出口段（右对齐）：标签可点互切，详情 chip 独立打开公网 IP 弹窗。 */
@Composable
private fun WanSection(
    connected: Boolean,
    exitLabel: String,
    exitUnavailable: Boolean,
    exitGroupName: String,
    delayMs: Int,
    delayColor: Color,
    exitProbe: ExitProbeInfo?,
    probeLoading: Boolean,
    probeError: String?,
    onToggleOrder: () -> Unit,
    onWanDetail: () -> Unit,
    onExitClick: () -> Unit,
    onDelayClick: () -> Unit,
) {
    val c = LocalQyColors.current
    // 只认与当前连接态同源的探针结果：连接态只显代理出口，未连接只显直连出口。
    val probe = exitProbe?.takeIf { it.viaProxy == connected }
    val probeFailed = connected && probeError != null
    Row(modifier = Modifier.fillMaxWidth()) {
        Spacer(Modifier.weight(1f))
        Column(
            modifier = Modifier.fillMaxWidth(0.86f),
            horizontalAlignment = Alignment.End,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onToggleOrder() }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        tint = c.accent,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (connected) "出口 · WAN ⇄" else "直连出口 · WAN ⇄",
                        color = c.text2,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(8.dp))
                DetailChip(text = "详情", onClick = onWanDetail)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = when {
                    exitUnavailable -> "无可用节点"
                    probeFailed -> "探测失败/连接异常"
                    connected -> exitLabel
                    probe != null -> probe.ipv4
                    probeLoading -> "直连出口探测中…"
                    probeError != null -> "直连出口探测失败"
                    else -> "直连出口待探测"
                },
                color = if (exitUnavailable || probeFailed) c.bad else c.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { if (connected) onExitClick() else onWanDetail() }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when {
                        probeFailed -> "未能确认代理出口，未显示直连 IP"
                        connected -> probe?.ipv4
                            ?: if (probeLoading) "公网 IP 探测中…" else "公网 IP 待探测"
                        else -> "未连接 · 当前为直连"
                    },
                    color = if (probeFailed) c.bad else c.text3,
                    fontSize = 11.5.sp,
                    style = TabularStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.surface3)
                        .clickable { onDelayClick() }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = when {
                            probeFailed || !connected || exitUnavailable || delayMs == 0 -> "延迟未知"
                            else -> "延迟 $delayMs ms"
                        },
                        color = delayColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TabularStyle,
                    )
                }
            }
            if (connected && exitGroupName.isNotBlank() && !exitUnavailable) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = exitGroupName,
                    color = c.text3,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

/** 内网段（左对齐）：标签可点互切，详情 chip 独立打开 LAN 弹窗。 */
@Composable
private fun LanSection(
    lanInfo: LanInfo?,
    lanSharingOn: Boolean,
    onToggleOrder: () -> Unit,
    onLanDetail: () -> Unit,
) {
    val c = LocalQyColors.current
    Row(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth(0.86f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onToggleOrder() }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lan,
                        contentDescription = null,
                        tint = c.accent2,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "内网 · LAN ⇄",
                        color = c.text2,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(8.dp))
                DetailChip(text = "详情", onClick = onLanDetail)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = lanInfo?.ipv4 ?: "未获取内网地址",
                color = c.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                style = TabularStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    lanInfo?.interfaceName?.takeIf { it.isNotBlank() },
                    if (lanSharingOn) "局域网共享已开启 :${MihomoRuntime.MIXED_PORT}" else "局域网共享未开启",
                ).joinToString(" · "),
                color = c.text3,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun DetailChip(text: String, onClick: () -> Unit) {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(c.accentSoft)
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(text = text, color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Loon 统计卡：左上标题 + 数量、左下圆底 ›、右下发光图标。 */
@Composable
private fun LoonStatCard(
    title: String,
    count: Int,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    Column(
        modifier = modifier
            .height(108.dp)
            .clip(BentoShape)
            .background(c.surface)
            .border(Dp.Hairline, c.glassBorder, BentoShape)
            .clickable { onClick() }
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Text(text = title, color = c.text2, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Text(
            text = count.toString(),
            color = c.text,
            style = TabularStyle.copy(fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(c.surface3),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "›", color = c.text2, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier.size(40.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(c.accent.copy(alpha = 0.14f)),
                )
                Box(
                    modifier = Modifier
                        .size(31.dp)
                        .shadow(
                            elevation = 10.dp,
                            shape = CircleShape,
                            ambientColor = c.accent.copy(alpha = 0.55f),
                            spotColor = c.accent.copy(alpha = 0.55f),
                        )
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(c.accent, c.accent2))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = Color.White,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }
}

/** 居中磨砂「公网 IP 详情」弹窗：IPv4 详尽字段 / 纯净度 / IPv6 / 复制 / 重新探测。 */
@Composable
private fun PublicIpDetailDialog(
    connected: Boolean,
    exitLabel: String,
    probe: ExitProbeInfo?,
    loading: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onReprobe: () -> Unit,
) {
    val c = LocalQyColors.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .shadow(elevation = 24.dp, shape = HeroShape, ambientColor = c.shadowHero, spotColor = c.shadowHero)
                .clip(HeroShape)
                .background(
                    Brush.verticalGradient(
                        listOf(c.surface.copy(alpha = 0.97f), c.surface2.copy(alpha = 0.94f)),
                    ),
                )
                .border(Dp.Hairline, c.glassBorder, HeroShape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        tint = c.accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(11.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "公网 IP 详情", color = c.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (connected) "代理出口 · $exitLabel" else "直连出口 · 未连接时真实状态",
                        color = c.text3,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(c.surface3)
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = c.text2,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                when {
                    probe == null && loading -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), color = c.accent, strokeWidth = 2.5.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(text = "正在探测公网出口…", color = c.text2, fontSize = 13.5.sp)
                        }
                    }
                    probe == null -> {
                        Text(
                            text = error ?: "尚未探测到公网出口",
                            color = c.bad,
                            fontSize = 13.5.sp,
                            modifier = Modifier.padding(vertical = 18.dp),
                        )
                    }
                    else -> {
                        val p = probe!!
                        Text(text = "IPv4", color = c.text3, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = p.ipv4,
                            color = c.text,
                            style = TabularStyle.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val location = listOf(p.country, p.region, p.city)
                            .filter { it.isNotBlank() }
                            .distinct()
                            .joinToString(" · ")
                        if (location.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(text = location, color = c.text2, fontSize = 13.sp)
                        }

                        Spacer(Modifier.height(14.dp))
                        // 纯净度
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "纯净度",
                                color = c.text2,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = p.purityScore?.let { "$it / 100 · ${purityLabel(it)}" } ?: "数据源未提供",
                                color = p.purityScore?.let { purityColor(it, c.ok, c.warn, c.bad) } ?: c.text3,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                style = TabularStyle,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(c.surface3),
                        ) {
                            val score = p.purityScore
                            if (score != null) {
                                Box(
                                    Modifier
                                        .fillMaxWidth((score.coerceIn(0, 100)) / 100f)
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(purityColor(score, c.ok, c.warn, c.bad)),
                                )
                            }
                        }
                        val flags = listOfNotNull(
                            p.isProxy?.let { "代理 ${if (it) "是" else "否"}" },
                            p.isVpn?.let { "VPN ${if (it) "是" else "否"}" },
                            p.isTor?.let { "Tor ${if (it) "是" else "否"}" },
                        )
                        if (flags.isNotEmpty()) {
                            Spacer(Modifier.height(5.dp))
                            Text(text = flags.joinToString(" · "), color = c.text3, fontSize = 11.5.sp)
                        }

                        Spacer(Modifier.height(14.dp))
                        HorizontalDivider(thickness = Dp.Hairline, color = c.line)
                        Spacer(Modifier.height(12.dp))
                        val fields = listOf(
                            "国家 / 地区" to p.country,
                            "省 / 州" to p.region,
                            "城市" to p.city,
                            "ISP" to p.isp,
                            "ASN" to p.asn,
                            "组织" to p.org,
                            "时区" to p.timezone,
                            "经纬度" to p.coordinates,
                        )
                        fields.chunked(2).forEach { pair ->
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                pair.forEach { (label, value) ->
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(text = label, color = c.text3, fontSize = 11.sp)
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = value.ifBlank { "—" },
                                            color = c.text,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            style = TabularStyle,
                                        )
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(11.dp))
                        }
                        Column {
                            Text(text = "IPv6", color = c.text3, fontSize = 11.sp)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = p.ipv6?.takeIf { it.isNotBlank() } ?: "未探测到 IPv6 出口",
                                color = c.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = TabularStyle,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.surface3)
                        .clickable(enabled = probe != null) {
                            if (probe != null) {
                                clipboard.setText(AnnotatedString(probeSummary(probe)))
                                copied = true
                            }
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = if (probe != null) c.text else c.text3,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (copied) "已复制" else "复制",
                            color = if (probe != null) c.text else c.text3,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Brush.linearGradient(listOf(c.accent, c.accent2)))
                        .clickable(enabled = !loading) {
                            copied = false
                            onReprobe()
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = Color.White,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (loading) "探测中…" else "重新探测",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/** 内网详情弹窗：接口 / IPv4 / IPv6 / 广播 / 共享状态。 */
@Composable
private fun LanDetailDialog(
    lanInfo: LanInfo?,
    lanSharingOn: Boolean,
    onDismiss: () -> Unit,
    onGoLan: () -> Unit,
) {
    val c = LocalQyColors.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .shadow(elevation = 24.dp, shape = HeroShape, ambientColor = c.shadowHero, spotColor = c.shadowHero)
                .clip(HeroShape)
                .background(
                    Brush.verticalGradient(
                        listOf(c.surface.copy(alpha = 0.97f), c.surface2.copy(alpha = 0.94f)),
                    ),
                )
                .border(Dp.Hairline, c.glassBorder, HeroShape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lan,
                        contentDescription = null,
                        tint = c.accent2,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(11.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "内网详情", color = c.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(text = "本机局域网接口", color = c.text3, fontSize = 11.5.sp)
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(c.surface3)
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = c.text2,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            val fields = listOf(
                "接口" to (lanInfo?.interfaceName ?: ""),
                "IPv4" to (lanInfo?.ipv4 ?: ""),
                "IPv6" to (lanInfo?.ipv6 ?: ""),
                "广播地址" to (lanInfo?.broadcast ?: ""),
                "局域网共享" to if (lanSharingOn) "已开启 :${MihomoRuntime.MIXED_PORT}" else "未开启",
            )
            fields.forEachIndexed { idx, (label, value) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = label, color = c.text3, fontSize = 12.5.sp, modifier = Modifier.width(86.dp))
                    Text(
                        text = value.ifBlank { "—" },
                        color = c.text,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TabularStyle,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (idx < fields.lastIndex) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(thickness = Dp.Hairline, color = c.line)
                    Spacer(Modifier.height(10.dp))
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.surface3)
                        .clickable(enabled = lanInfo?.ipv4 != null) {
                            lanInfo?.ipv4?.let {
                                clipboard.setText(AnnotatedString(it))
                                copied = true
                            }
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (copied) "已复制" else "复制 IPv4",
                        color = if (lanInfo?.ipv4 != null) c.text else c.text3,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Brush.linearGradient(listOf(c.accent, c.accent2)))
                        .clickable { onGoLan() }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "局域网共享设置", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun purityLabel(score: Int): String = when {
    score >= 90 -> "纯净"
    score >= 70 -> "良好"
    score >= 45 -> "一般"
    else -> "风险较高"
}

private fun purityColor(score: Int, ok: Color, warn: Color, bad: Color): Color = when {
    score >= 70 -> ok
    score >= 45 -> warn
    else -> bad
}

private fun probeSummary(p: ExitProbeInfo): String = buildString {
    appendLine("公网 IP 详情")
    appendLine("IPv4：${p.ipv4}")
    p.ipv6?.takeIf { it.isNotBlank() }?.let { appendLine("IPv6：$it") }
    val loc = listOf(p.country, p.region, p.city).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    if (loc.isNotBlank()) appendLine("位置：$loc")
    if (p.isp.isNotBlank()) appendLine("ISP：${p.isp}")
    if (p.asn.isNotBlank()) appendLine("ASN：${p.asn}")
    if (p.org.isNotBlank()) appendLine("组织：${p.org}")
    p.purityScore?.let { appendLine("纯净度：$it / 100 · ${purityLabel(it)}") }
}.trimEnd()

/** 公网出口探测结果（HERO-139 本文件内自包含；IP-137 的 ExitProbe 合入后可再切换）。 */
private data class ExitProbeInfo(
    /** true = 经本机代理探测的代理出口；false = 直连出口。两者绝不混显。 */
    val viaProxy: Boolean,
    val ipv4: String,
    val ipv6: String?,
    val country: String,
    val region: String,
    val city: String,
    val isp: String,
    val asn: String,
    val org: String,
    val timezone: String,
    val coordinates: String,
    val purityScore: Int?,
    val isProxy: Boolean?,
    val isVpn: Boolean?,
    val isTor: Boolean?,
)

/**
 * 探测公网出口：连接时经本机 mixed 代理（拿到代理出口），断开时直连刷新真实直连状态。
 * 主源 ipwho.is（带 connection / security 字段时算纯净度），失败回落 ipapi.co；
 * IPv6 单独经 api6.ipify 探测，拿不到就如实显示未探测到，不编造。
 */
private suspend fun probeExitInfo(viaProxy: Boolean): ExitProbeInfo? = withContext(Dispatchers.IO) {
    runCatching {
        val builder = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
        if (viaProxy) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", MihomoRuntime.MIXED_PORT)))
        } else {
            builder.proxy(Proxy.NO_PROXY)
        }
        val client = builder.build()
        fun getJson(url: String): JSONObject? = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "Qingyu/${Defaults.APP_VERSION}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) null else JSONObject(body)
            }
        }.getOrNull()

        var info: ExitProbeInfo? = null
        val who = getJson("https://ipwho.is/")
        if (who != null && who.optBoolean("success", true)) {
            val ip = who.optString("ip")
            if (ip.isNotBlank()) {
                val conn = who.optJSONObject("connection")
                val sec = who.optJSONObject("security")
                val isProxy = sec?.takeIf { it.has("proxy") }?.optBoolean("proxy")
                val isVpn = sec?.takeIf { it.has("vpn") }?.optBoolean("vpn")
                val isTor = sec?.takeIf { it.has("tor") }?.optBoolean("tor")
                val purity = if (isProxy == null && isVpn == null && isTor == null) {
                    null
                } else {
                    (100 - (if (isProxy == true) 40 else 0) - (if (isVpn == true) 35 else 0) -
                        (if (isTor == true) 50 else 0)).coerceIn(0, 100)
                }
                val asnRaw = conn?.opt("asn")?.toString().orEmpty()
                info = ExitProbeInfo(
                    viaProxy = viaProxy,
                    ipv4 = ip,
                    ipv6 = null,
                    country = who.optString("country"),
                    region = who.optString("region"),
                    city = who.optString("city"),
                    isp = conn?.optString("isp").orEmpty(),
                    asn = if (asnRaw.isBlank() || asnRaw == "null") "" else "AS$asnRaw",
                    org = conn?.optString("org").orEmpty(),
                    timezone = who.optJSONObject("timezone")?.optString("id").orEmpty(),
                    coordinates = formatCoordinates(who.optDouble("latitude"), who.optDouble("longitude")),
                    purityScore = purity,
                    isProxy = isProxy,
                    isVpn = isVpn,
                    isTor = isTor,
                )
            }
        }
        if (info == null) {
            val api = getJson("https://ipapi.co/json/")
            val ip = api?.optString("ip").orEmpty()
            if (api != null && ip.isNotBlank()) {
                info = ExitProbeInfo(
                    viaProxy = viaProxy,
                    ipv4 = ip,
                    ipv6 = null,
                    country = api.optString("country_name"),
                    region = api.optString("region"),
                    city = api.optString("city"),
                    isp = api.optString("org"),
                    asn = api.optString("asn"),
                    org = api.optString("org"),
                    timezone = api.optString("timezone"),
                    coordinates = formatCoordinates(api.optDouble("latitude"), api.optDouble("longitude")),
                    purityScore = null,
                    isProxy = null,
                    isVpn = null,
                    isTor = null,
                )
            }
        }
        val base = info ?: return@runCatching null
        val v6 = getJson("https://api6.ipify.org?format=json")?.optString("ip")
            ?.takeIf { it.contains(':') }
        base.copy(ipv6 = v6)
    }.getOrNull()
}

private fun formatCoordinates(lat: Double, lon: Double): String =
    if (lat.isNaN() || lon.isNaN() || (lat == 0.0 && lon == 0.0)) {
        ""
    } else {
        String.format(Locale.US, "%.4f, %.4f", lat, lon)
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

/** 本机内网接口信息（WAN↔LAN 骨架卡与内网详情弹窗用）。 */
private data class LanInfo(
    val interfaceName: String,
    val ipv4: String?,
    val ipv6: String?,
    val broadcast: String?,
)

/** 探测本机内网接口：优先非回环、非链路本地的 IPv4；失败返回 null，不弹权限。 */
private fun localLanInfo(): LanInfo? = runCatching {
    val interfaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return null
    var best: LanInfo? = null
    while (interfaces.hasMoreElements()) {
        val nif = interfaces.nextElement()
        if (!nif.isUp || nif.isLoopback) continue
        var v4: String? = null
        var v6: String? = null
        var broadcast: String? = null
        for (ia in nif.interfaceAddresses) {
            val addr = ia.address ?: continue
            when {
                addr is java.net.Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress -> {
                    if (v4 == null) {
                        v4 = addr.hostAddress
                        broadcast = ia.broadcast?.hostAddress
                    }
                }
                addr is java.net.Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress -> {
                    if (v6 == null) v6 = addr.hostAddress?.substringBefore('%')
                }
            }
        }
        if (v4 != null) {
            val info = LanInfo(nif.displayName ?: nif.name ?: "", v4, v6, broadcast)
            // wlan / eth 等真实网卡优先于 tun / ppp 等虚拟接口。
            val name = (nif.name ?: "").lowercase()
            if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en")) return info
            if (best == null) best = info
        }
    }
    best
}.getOrNull()

/** 本机局域网 IPv4（局域网共享卡片用；失败返回 null，不弹权限）。 */
private fun localLanIp(): String? = localLanInfo()?.ipv4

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
