package cc.tanin.qingyu.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.ui.platform.LocalContext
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
import cc.tanin.qingyu.core.engine.localProxySnapshot
import cc.tanin.qingyu.core.engine.RuntimeGuardrails
import cc.tanin.qingyu.core.engine.TrafficSnapshot
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.net.ExitProbe
import cc.tanin.qingyu.core.root.RootManager
import cc.tanin.qingyu.core.vpn.PerAppProxyMode
import cc.tanin.qingyu.core.vpn.PerAppProxyStore
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.ModePill
import cc.tanin.qingyu.ui.components.QyThemeToggleButton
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
    onGoPerApp: () -> Unit = {},
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    // 真实连接时长（仅当 state.connected 为 true 时由当前会话计时，断开归零，绝不编造）
    var connectedSinceMs by rememberSaveable { mutableStateOf(0L) }
    var elapsedSec by remember { mutableStateOf(0L) }
    LaunchedEffect(state.connected) {
        if (state.connected) {
            if (connectedSinceMs == 0L) connectedSinceMs = System.currentTimeMillis()
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - connectedSinceMs) / 1000L).coerceAtLeast(0L)
                delay(1000L)
            }
        } else {
            connectedSinceMs = 0L
            elapsedSec = 0L
        }
    }
    val perAppSummary = remember(context, state.connected) {
        val cfg = runCatching { PerAppProxyStore.load(context) }.getOrNull()
        when (cfg?.mode) {
            PerAppProxyMode.BYPASS -> "绕过勾选（黑名单）· 已勾选 ${cfg.packages.size} 个应用"
            PerAppProxyMode.PROXY_ONLY -> "仅代理勾选（白名单）· 已勾选 ${cfg.packages.size} 个应用"
            else -> "三态模式：代理 / 直连 / 绕过（当前未启用）"
        }
    }
    val rootFlavor = remember(context, state.runMode) {
        if (state.runMode != RunMode.ROOT) null
        else when {
            RootManager.hasMagiskDir() -> "Magisk"
            runCatching { java.io.File("/data/adb/ksu").exists() }.getOrDefault(false) -> "KernelSU"
            runCatching { java.io.File("/data/adb/ap").exists() }.getOrDefault(false) -> "APatch"
            else -> null
        }
    }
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

    // UI-159：根容器保持全透明，不铺实色底，透出 NavHost 层 QyGlassBackdrop 光晕；
    // 卡片本身仍用 surface×cardAlpha 的玻璃面，深浅色均无割裂底色块。
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(top = 12.dp, bottom = 32.dp),
    ) {
        // 顶部栏：羽标 + 轻羽 + 真实版本号胶囊（对齐 v2 原型）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                val logoRes = when {
                    state.appIcon == "light" -> R.drawable.ic_preview_light
                    state.appIcon == "glass" -> R.drawable.ic_preview_glass
                    state.appIcon == "gold" -> R.drawable.ic_preview_gold
                    !c.isDark -> R.drawable.ic_preview_light
                    else -> R.drawable.ic_preview_dark
                }
                Image(
                    painter = painterResource(id = logoRes),
                    contentDescription = "轻羽",
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .border(Dp.Hairline, c.glassBorder, RoundedCornerShape(11.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Text(text = "轻羽", color = c.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.surface.copy(alpha = c.cardAlpha))
                        .border(Dp.Hairline, c.glassBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "v${Defaults.APP_VERSION}",
                        color = c.text2,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            QyThemeToggleButton()
        }

        val ms = exitNode?.ms ?: 0
        val msColor = when {
            !state.connected || exitUnavailable || ms == 0 -> c.text3
            ms < 120 -> c.ok
            ms < 260 -> c.warn
            else -> c.bad
        }
        HeroCard(
            state = state,
            connecting = connecting,
            elapsedSec = elapsedSec,
            rootFlavor = rootFlavor,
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
                    .background(c.bad.copy(alpha = 0.12f))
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

        // 三联统计卡：节点 / 策略组 / 规则集（真实计数，对齐 v2 原型）
        val nodeCountTop = state.nodes.count { !it.builtin && it.source != "builtin" }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LoonStatCard(
                title = "节点",
                count = nodeCountTop,
                icon = Icons.Rounded.Hub,
                iconTint = c.accent,
                modifier = Modifier.weight(1f),
                onClick = onGoNodes,
            )
            LoonStatCard(
                title = "策略组",
                count = state.groups.size,
                icon = Icons.Rounded.Router,
                iconTint = c.ok,
                modifier = Modifier.weight(1f),
                onClick = onGoPolicies,
            )
            LoonStatCard(
                title = "规则集",
                count = state.ruleSets.size,
                icon = Icons.Rounded.Layers,
                iconTint = c.accent2,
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

        // 常用入口（对齐 v2 原型分组卡片，全部真实状态与文案）
        SectionHeader(title = "常用入口")
        GlassGroup(radius = 22.dp) {
            ProtoEntryRow(
                title = "配置与订阅导入",
                sub = if (state.useCustomYaml && state.customYamlName.isNotBlank()) {
                    "当前档案：${state.customYamlName}"
                } else {
                    "支持 Loon · Surge · QX · Clash · sing-box"
                },
                showDivider = true,
                onClick = onGoConfig,
            )
            ProtoEntryRow(
                title = "实时连接",
                sub = when {
                    state.connected && state.engineReady ->
                        "$activeConnections 条活跃 · 累计 ↓ ${formatTotalBytes(connections.downloadTotal)} · ↑ ${formatTotalBytes(connections.uploadTotal)}"
                    connecting -> "内核启动中…"
                    else -> "未连接 · 查看连接记录与运行状态"
                },
                badge = if (state.connected && state.engineReady) "在线" else null,
                showDivider = true,
                onClick = onGoConnections,
            )
            ProtoEntryRow(
                title = "分应用代理",
                sub = perAppSummary,
                showDivider = true,
                onClick = onGoPerApp,
            )
            ProtoEntryRow(
                title = "扩展与自动化",
                sub = "Rewrite · 脚本 · 插件 · 快捷指令与深链",
                showDivider = false,
                onClick = onGoExtensions,
            )
        }

        Spacer(Modifier.height(14.dp))

        // 低频内容默认折叠：流量图表、快捷方式、快捷策略与版本信息（保留全部功能）。
        val lanIp = remember { localLanIp() }
        val lanOn = state.general.allowWifiAccess
        val shortcuts = listOf(
            ShortcutItem(
                title = "AI",
                value = "查看与设置",
                dot = c.accent,
                icon = Icons.Rounded.SmartToy,
                onClick = onGoAi,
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
                SectionHeader(title = "快捷方式")
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    shortcuts.chunked(2).forEach { pair ->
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

@Composable
private fun ProtoEntryRow(
    title: String,
    sub: String,
    badge: String? = null,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onClick() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = c.text,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = sub,
                    color = c.text2,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!badge.isNullOrBlank()) {
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.okSoft)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = badge,
                        color = c.ok,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(text = "›", color = c.text3, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                thickness = Dp.Hairline,
                color = c.line,
            )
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
            .background(c.surface.copy(alpha = c.cardAlpha))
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
            .background(c.surface.copy(alpha = c.cardAlpha))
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
                    .background(c.surface2.copy(alpha = 0.68f))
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

private fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}

@Composable
private fun HeroCard(
    state: AppState,
    connecting: Boolean,
    elapsedSec: Long,
    rootFlavor: String?,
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
    val pulseTransition = rememberInfiniteTransition(label = "heroPulse")
    val pulse by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.035f,
        animationSpec = infiniteRepeatable(animation = tween(1600), repeatMode = RepeatMode.Reverse),
        label = "heroPulseScale",
    )
    var pendingToggle by remember { mutableStateOf(false) }
    var sawConnecting by remember { mutableStateOf(false) }
    val transitioning = connecting || pendingToggle
    LaunchedEffect(connected) { pendingToggle = false }
    LaunchedEffect(connecting) {
        if (connecting) sawConnecting = true
        else if (sawConnecting) { sawConnecting = false; pendingToggle = false }
    }
    LaunchedEffect(pendingToggle) {
        if (pendingToggle) {
            delay(15_000)
            pendingToggle = false
        }
    }

    var showLan by rememberSaveable { mutableStateOf(false) }
    val probe = exitProbe?.takeIf { it.viaProxy == connected }
    val probeFailed = connected && probeError != null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface.copy(alpha = c.cardAlpha))
            .border(
                width = if (connected && !exitUnavailable) 1.dp else Dp.Hairline,
                color = if (connected && !exitUnavailable) c.accent.copy(alpha = 0.40f) else c.glassBorder,
                shape = shape,
            )
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        // 1) 状态胶囊 + 元信息 chips + 54dp 圆形电源键
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                val statusBg = when {
                    exitUnavailable -> c.badSoft
                    connected -> c.okSoft
                    connecting -> c.warnSoft
                    else -> c.surface3.copy(alpha = 0.72f)
                }
                val statusFg = when {
                    exitUnavailable -> c.bad
                    connected -> c.ok
                    connecting -> c.warn
                    else -> c.text2
                }
                val statusLabel = when {
                    exitUnavailable -> "连接异常"
                    connected -> "已连接 · ${formatDuration(elapsedSec)}"
                    connecting -> "连接中…"
                    else -> "未连接"
                }
                // UI-159：状态胶囊底色/字色随连接态平滑过渡，宽度变化（未连接→已连接·时长）
                // 由 animateContentSize 缓动，不再硬切跳变。
                val animatedStatusBg by animateColorAsState(
                    targetValue = statusBg,
                    animationSpec = tween(280),
                    label = "statusCapsuleBg",
                )
                val animatedStatusFg by animateColorAsState(
                    targetValue = statusFg,
                    animationSpec = tween(280),
                    label = "statusCapsuleFg",
                )
                Row(
                    modifier = Modifier
                        .animateContentSize(animationSpec = tween(280))
                        .clip(RoundedCornerShape(999.dp))
                        .background(animatedStatusBg)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(animatedStatusFg),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = statusLabel,
                        color = animatedStatusFg,
                        style = TabularStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val modeChipText = when {
                        isRoot && !rootFlavor.isNullOrBlank() -> "Root · $rootFlavor"
                        isRoot -> "Root 模式"
                        else -> "免 Root"
                    }
                    HeroMetaChip(
                        text = modeChipText,
                        bg = if (isRoot) c.accentSoft else c.surface3.copy(alpha = 0.72f),
                        fg = if (isRoot) c.accent else c.text2,
                    )
                    if (state.tailscale.enabled) {
                        HeroMetaChip(
                            text = "Tailscale 共存",
                            bg = c.okSoft,
                            fg = c.ok,
                        )
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .scale(if (connected || connecting) pulse else 1f)
                    .shadow(
                        elevation = if (connected) 12.dp else 2.dp,
                        shape = CircleShape,
                        ambientColor = c.accent.copy(alpha = 0.5f),
                        spotColor = c.accent.copy(alpha = 0.5f),
                    )
                    .clip(CircleShape)
                    .background(
                        brush = when {
                            connected -> Brush.linearGradient(listOf(c.accent, c.accent2))
                            transitioning -> SolidColor(c.accentSoft)
                            else -> SolidColor(c.surface3.copy(alpha = 0.85f))
                        },
                        shape = CircleShape,
                    )
                    .border(
                        width = if (transitioning && !connected) 1.dp else Dp.Hairline,
                        color = when {
                            connected -> Color.Transparent
                            transitioning -> c.accent.copy(alpha = 0.65f)
                            else -> c.glassBorder
                        },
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
                        modifier = Modifier.size(24.dp),
                        color = if (connected) c.onAccent else c.accent,
                        trackColor = if (connected) c.onAccent.copy(alpha = 0.25f) else c.accent.copy(alpha = 0.22f),
                        strokeWidth = 3.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.PowerSettingsNew,
                        contentDescription = "连接开关",
                        tint = if (connected) c.onAccent else c.text2,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }

        if (!isRoot) {
            val proxySnap = localProxySnapshot(
                wifiHttpPort = state.general.wifiHttpPort,
                wifiSocks5Port = state.general.wifiSocks5Port,
                allowLan = state.general.allowWifiAccess,
                lanIpv4 = lanInfo?.ipv4,
                connected = connected && engineReady,
                runtimeMixedPort = MihomoRuntime.MIXED_PORT,
            )
            var showPortGuide by rememberSaveable { mutableStateOf(false) }
            Spacer(Modifier.height(10.dp))
            // UI-162：本机代理端口不再占 Hero 大块，收成一行入口，详情点开弹窗看。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surface3.copy(alpha = 0.45f))
                    .clickable { showPortGuide = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "本机代理端口",
                    color = c.text2,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = proxySnap.primary.text,
                    color = c.text3,
                    style = TabularStyle.copy(fontSize = 12.sp),
                    maxLines = 1,
                )
                Spacer(Modifier.width(4.dp))
                Text(text = "›", color = c.text3, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            if (showPortGuide) {
                PortModeGuideDialog(
                    snapshot = proxySnap,
                    allowLan = state.general.allowWifiAccess,
                    onDismiss = { showPortGuide = false },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // 2) 模式分段器
        SegmentedToggle(
            options = dashModeLabels,
            selectedIndex = dashModes.indexOf(state.mode).coerceAtLeast(0),
            onSelect = { idx -> onSelectMode(dashModes[idx]) },
        )

        Spacer(Modifier.height(12.dp))

        // 3) WAN / LAN 内嵌玻璃卡（点 WAN/LAN 互切）
        val innerShape = RoundedCornerShape(18.dp)
        val innerBg = if (c.isDark) c.surface2.copy(alpha = 0.55f) else c.surface2.copy(alpha = 0.68f)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // UI-159：WAN↔LAN 内容高度差由 animateContentSize 平滑过渡。
                .animateContentSize(animationSpec = tween(280))
                .clip(innerShape)
                .background(innerBg)
                .border(Dp.Hairline, c.glassBorder, innerShape)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            haptics.tick()
                            showLan = !showLan
                        }
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AnimatedContent(
                        targetState = showLan,
                        transitionSpec = {
                            fadeIn(animationSpec = tween(220)) togetherWith fadeOut(animationSpec = tween(160))
                        },
                    ) { lan ->
                        Text(
                            text = if (lan) "LAN" else "WAN",
                            color = c.text2,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = "切换 WAN / LAN",
                        tint = c.text3,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (showLan) {
                    HeroMetaChip(text = "内网", bg = c.surface3.copy(alpha = 0.72f), fg = c.text2)
                    Spacer(Modifier.width(6.dp))
                    DetailChip(text = "详情", onClick = onLanDetail)
                } else {
                    HeroMetaChip(
                        text = if (connected) "出口" else "直连",
                        bg = c.surface3.copy(alpha = 0.72f),
                        fg = c.text2,
                    )
                    if (connected && !exitUnavailable && delayMs > 0) {
                        Spacer(Modifier.width(6.dp))
                        val dColor = if (delayColor == Color.Unspecified) c.warn else delayColor
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(dColor.copy(alpha = 0.16f))
                                .clickable { onDelayClick() }
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = "$delayMs ms",
                                color = dColor,
                                style = TabularStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    DetailChip(text = "详情", onClick = onWanDetail)
                }
            }

            Spacer(Modifier.height(10.dp))

            // UI-159：WAN↔LAN 卡片内容交叉淡入淡出切换，不再硬切。
            AnimatedContent(
                targetState = showLan,
                transitionSpec = {
                    fadeIn(animationSpec = tween(260)) togetherWith fadeOut(animationSpec = tween(180))
                },
            ) { lan ->
              Column {
            if (lan) {
                WanKvRow(
                    label = "IP",
                    value = lanInfo?.ipv4 ?: "未检测到内网 IP",
                    isMono = true,
                    onClick = onLanDetail,
                )
                Spacer(Modifier.height(6.dp))
                WanKvRow(
                    label = "接口",
                    value = lanInfo?.interfaceName ?: "无",
                    isMono = true,
                    onClick = onLanDetail,
                )
            } else {
                val ipText = when {
                    exitUnavailable -> "无可用节点"
                    probeFailed -> "探测失败"
                    probe != null -> probe.ipv4
                    probeLoading -> "探测中…"
                    else -> "待探测"
                }
                val regionText = when {
                    exitUnavailable -> "请切换节点或检查订阅"
                    probeFailed -> "未确认代理出口"
                    probe != null -> {
                        // UI-162：国旗 + 中文国家-城市（如 🇺🇸 美国-洛杉矶），
                        // 未收录城市诚实回落上游名称，不编造。
                        val loc = ExitProbe.formatLocation(
                            probe.countryCode, probe.country, probe.city, probe.region,
                        )
                        if (loc == ExitProbe.UNAVAILABLE_LABEL) {
                            if (connected) exitLabel else "本地直连"
                        } else {
                            loc
                        }
                    }
                    connected -> exitLabel
                    else -> "本地直连"
                }
                WanKvRow(
                    label = "IP",
                    value = ipText,
                    valueColor = if (exitUnavailable || probeFailed) c.bad else c.text,
                    isMono = true,
                    onClick = onWanDetail,
                )
                Spacer(Modifier.height(6.dp))
                WanKvRow(
                    label = "地区",
                    value = regionText,
                    valueColor = if (exitUnavailable || probeFailed) c.bad else c.text,
                    isMono = false,
                    onClick = { if (connected) onExitClick() else onWanDetail() },
                )
            }
              }
            }
        }

        Spacer(Modifier.height(10.dp))

        // 4) 下行实时 / 上行实时 双槽位
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SpeedTile(
                label = "下行实时",
                value = formatSpeed(if (connected && engineReady) traffic.downBytesPerSec else 0L),
                modifier = Modifier.weight(1f),
            )
            SpeedTile(
                label = "上行实时",
                value = formatSpeed(if (connected && engineReady) traffic.upBytesPerSec else 0L),
                modifier = Modifier.weight(1f),
            )
        }

        if (!connected && !connecting) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (isRoot) "未连接 · 点击右上角开关启动 Root 内核" else "未连接 · 点击右上角开关启动代理",
                color = c.text3,
                fontSize = 11.5.sp,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun HeroMetaChip(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun WanKvRow(
    label: String,
    value: String,
    valueColor: Color = Color.Unspecified,
    isMono: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = c.text2,
            fontSize = 13.sp,
            modifier = Modifier.width(44.dp),
        )
        Text(
            text = value,
            color = if (valueColor == Color.Unspecified) c.text else valueColor,
            style = if (isMono) TabularStyle.copy(fontSize = 15.5.sp, fontWeight = FontWeight.Bold) else TextStyle(fontSize = 15.5.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SpeedTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(14.dp)
    val bg = if (c.isDark) c.surface2.copy(alpha = 0.55f) else c.surface2.copy(alpha = 0.78f)
    Row(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(Dp.Hairline, if (c.isDark) c.glassBorder else c.line, shape)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = c.text3,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            color = c.text,
            style = TabularStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
            softWrap = false,
        )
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
    iconTint: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    val tint = if (iconTint != Color.Unspecified) iconTint else c.accent
    val badgeShape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .height(94.dp)
            .clip(BentoShape)
            .background(c.surface.copy(alpha = c.cardAlpha))
            .border(Dp.Hairline, if (c.isDark) c.glassBorder else c.line, BentoShape)
            .clickable { onClick() }
            .padding(horizontal = 13.dp, vertical = 11.dp),
    ) {
        Text(text = title, color = c.text, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Text(
            text = count.toString(),
            color = c.text2,
            style = TabularStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(c.surface3.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "›", color = c.text2, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .shadow(
                        elevation = 6.dp,
                        shape = badgeShape,
                        ambientColor = tint.copy(alpha = 0.45f),
                        spotColor = tint.copy(alpha = 0.45f),
                    )
                    .clip(badgeShape)
                    .background(Brush.linearGradient(listOf(tint, tint.copy(alpha = 0.78f)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = c.onAccent,
                    modifier = Modifier.size(16.dp),
                )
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
                        .background(c.surface3.copy(alpha = 0.72f))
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
                        val location = ExitProbe.formatLocation(
                            p.countryCode, p.country, p.city, p.region,
                        ).takeIf { it != ExitProbe.UNAVAILABLE_LABEL }.orEmpty()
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
                                .background(c.surface3.copy(alpha = 0.72f)),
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
                        .background(c.surface3.copy(alpha = 0.72f))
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
                                color = c.onAccent,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = c.onAccent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (loading) "探测中…" else "重新探测",
                            color = c.onAccent,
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
                        .background(c.surface3.copy(alpha = 0.72f))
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
                        .background(c.surface3.copy(alpha = 0.72f))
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
                    Text(text = "局域网共享设置", color = c.onAccent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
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
    val loc = ExitProbe.formatLocation(p.countryCode, p.country, p.city, p.region)
    if (loc != ExitProbe.UNAVAILABLE_LABEL) appendLine("位置：$loc")
    if (p.isp.isNotBlank()) appendLine("ISP：${p.isp}")
    if (p.asn.isNotBlank()) appendLine("ASN：${p.asn}")
    if (p.org.isNotBlank()) appendLine("组织：${p.org}")
    p.purityScore?.let { appendLine("纯净度：$it / 100 · ${purityLabel(it)}") }
}.trimEnd()

/** 公网出口探测结果（HERO-139）；地区文案统一走 ExitProbe.formatLocation（UI-162）。 */
private data class ExitProbeInfo(
    /** true = 经本机代理探测的代理出口；false = 直连出口。两者绝不混显。 */
    val viaProxy: Boolean,
    val ipv4: String,
    val ipv6: String?,
    /** ISO 国家代码（上游 country_code），供国旗 + 中文短名格式化；缺失为空串。 */
    val countryCode: String = "",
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
                    countryCode = who.optString("country_code"),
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
                    countryCode = api.optString("country_code"),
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
            .background(c.surface2.copy(alpha = 0.55f))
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
            .background(c.surface.copy(alpha = c.cardAlpha))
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
            .background(c.surface.copy(alpha = c.cardAlpha))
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
