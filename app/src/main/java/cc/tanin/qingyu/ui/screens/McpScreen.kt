package cc.tanin.qingyu.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.McpConfig
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.remote.RemoteRuntime
import cc.tanin.qingyu.core.remote.RootDaemonInstaller
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SettingsGroupRow
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

private val McpExpiryOptions = listOf(
    "1h" to "1小时",
    "24h" to "24小时",
    "7d" to "7天",
    "forever" to "永久",
)
private val McpClients = listOf("Claude Code", "Codex", "Antigravity", "Muse Code")


/** CORE-15：双层连接状态的总体判定（纯函数格式化，见 McpStatusFormatterTest）。 */
enum class McpOverallState {
    /** Layer 1 App 心跳与 Layer 2 Root 守护都在线。 */
    ALL_ONLINE,
    /** App 心跳瞬时断连/重连中，但 Root 守护仍在线——中性提示，不吓人。 */
    APP_RECONNECTING_DAEMON_ONLINE,
    /** 两层都确认离线。 */
    BOTH_OFFLINE,
    /** App 在线但守护未运行。 */
    APP_ONLINE_DAEMON_OFFLINE,
    /** 守护状态尚待确认（探测中 / su 不可用），不臆断离线。 */
    DAEMON_UNKNOWN,
    /** 未启用 Root 守护（免 Root 模式等），只看 Layer 1。 */
    DAEMON_NOT_APPLICABLE,
    /** App 远程心跳未启用或未配置。 */
    APP_INACTIVE,
}

enum class McpDaemonState { ONLINE, OFFLINE, UNKNOWN, NOT_APPLICABLE }

enum class McpStatusTone { OK, NEUTRAL, WARN }

data class McpStatusSummary(
    val overall: McpOverallState,
    val tone: McpStatusTone,
    val headline: String,
    val detail: String,
    val appLine: String,
    val daemonLine: String,
)

private fun mcpAgeText(atMs: Long, nowMs: Long, verb: String): String {
    if (atMs <= 0L) return "尚无${verb}记录"
    val ageSec = ((nowMs - atMs) / 1000L).coerceAtLeast(0L)
    return when {
        ageSec <= 15L -> "刚刚$verb"
        ageSec < 60L -> "${ageSec}秒前$verb"
        ageSec < 3600L -> "${ageSec / 60L}分钟前$verb"
        else -> "${ageSec / 3600L}小时前$verb"
    }
}

/**
 * CORE-15：把 Layer 1（App 前台心跳）与 Layer 2（Root 独立守护）并列格式化。
 *
 * 冷启动偶发 `connection closed` 时 App 心跳会短暂失败并自动退避重连；只要守护仍在线，
 * 这只是瞬时重连，用中性文案说明，不再只挂「尚未成功心跳」的吓人红字。
 * 守护的「最近活跃」以最近一次 su 探测确认时间为准（如实标注为确认时间，不伪造守护心跳时刻）。
 */
fun formatMcpStatus(
    appOnline: Boolean,
    appRetrying: Boolean = false,
    appActive: Boolean = true,
    lastHeartbeatAt: Long = 0L,
    daemonState: McpDaemonState,
    daemonPid: Int = 0,
    daemonProbedAt: Long = 0L,
    nowMs: Long = System.currentTimeMillis(),
): McpStatusSummary {
    val appLine = when {
        !appActive -> "Layer 1 · App 心跳：未启用或未配置"
        appOnline -> "Layer 1 · App 心跳：在线 · ${mcpAgeText(lastHeartbeatAt, nowMs, "心跳")}"
        appRetrying -> "Layer 1 · App 心跳：重连中 · ${mcpAgeText(lastHeartbeatAt, nowMs, "心跳")}"
        else -> "Layer 1 · App 心跳：离线 · ${mcpAgeText(lastHeartbeatAt, nowMs, "心跳")}"
    }
    val daemonLine = when (daemonState) {
        McpDaemonState.ONLINE ->
            "Layer 2 · Root 守护：在线" +
                (if (daemonPid > 0) " · PID $daemonPid" else "") +
                " · ${mcpAgeText(daemonProbedAt, nowMs, "确认")}"
        McpDaemonState.OFFLINE -> "Layer 2 · Root 守护：未运行"
        McpDaemonState.UNKNOWN -> "Layer 2 · Root 守护：状态待确认"
        McpDaemonState.NOT_APPLICABLE -> "Layer 2 · Root 守护：未启用（免 Root 模式）"
    }
    val (overall, tone, headline, detail) = when {
        !appActive -> Quad(
            McpOverallState.APP_INACTIVE, McpStatusTone.NEUTRAL,
            "App 心跳未启用",
            "开启远程连接并填好中继后，这里会并列显示 App 心跳与 Root 守护两层状态。",
        )
        appOnline && daemonState == McpDaemonState.ONLINE -> Quad(
            McpOverallState.ALL_ONLINE, McpStatusTone.OK,
            "双层在线",
            "App 前台心跳与 Root 独立守护都在工作。",
        )
        !appOnline && daemonState == McpDaemonState.ONLINE -> Quad(
            McpOverallState.APP_RECONNECTING_DAEMON_ONLINE, McpStatusTone.NEUTRAL,
            "App 瞬时重连中 · Root 守护仍在线",
            "冷启动偶发 connection closed 多为瞬时断连，守护层仍在工作，App 会自动重连，无需处理。",
        )
        !appOnline && daemonState == McpDaemonState.OFFLINE -> Quad(
            McpOverallState.BOTH_OFFLINE, McpStatusTone.WARN,
            "双层都离线",
            "App 心跳与 Root 守护都未在线，请检查网络与远程连接配置，或到「AI / MCP 远程连接」查看详情。",
        )
        appOnline && daemonState == McpDaemonState.OFFLINE -> Quad(
            McpOverallState.APP_ONLINE_DAEMON_OFFLINE, McpStatusTone.NEUTRAL,
            "App 心跳在线 · Root 守护未运行",
            "当前靠 Layer 1 前台服务保持连接；如需开机常驻守护，可到「AI / MCP 远程连接」安装。",
        )
        daemonState == McpDaemonState.NOT_APPLICABLE -> Quad(
            McpOverallState.DAEMON_NOT_APPLICABLE, McpStatusTone.NEUTRAL,
            if (appOnline) "App 心跳在线" else "App 心跳重连中",
            "当前未启用 Root 守护（Layer 2），连接由 Layer 1 前台服务维持，断连后会自动重连。",
        )
        else -> Quad(
            McpOverallState.DAEMON_UNKNOWN, McpStatusTone.NEUTRAL,
            if (appOnline) "App 心跳在线 · Root 守护状态待确认" else "App 心跳重连中 · Root 守护状态待确认",
            "守护状态尚在确认中，先不下离线结论；App 心跳断连后会自动重连。",
        )
    }
    return McpStatusSummary(overall, tone, headline, detail, appLine, daemonLine)
}

private data class Quad(
    val overall: McpOverallState,
    val tone: McpStatusTone,
    val headline: String,
    val detail: String,
)

/**
 * v0.3.0：Loon 3.5.5 风格「AI / MCP」设置页（路由 `ai_mcp`）。
 * - 主页：MCP 启用 / MCP 接入 / 功能权限（读取配置 / 网络诊断 / 配置管理）/ 敏感权限（抓包 / 脚本 / MITM 管理 · Phase 2 标注）；
 * - 「MCP 接入」子页：允许局域网访问、授权 Key（复制 + 2 分钟后自动清空剪贴板 + 有效期选择 + 一键重置确认）、
 *   端口 2729、局域网 IP、云端中继地址（`[secret]/mcp`，无需 Tailscale）、客户端接入示例（自动填入真实 URL + Key，一键复制）。
 */
@Composable
fun McpScreen(
    state: AppState,
    onBack: () -> Unit,
    onSave: (McpConfig) -> Unit,
    onRotateKey: () -> Unit,
    onToast: (String) -> Unit,
) {
    var page by remember { mutableStateOf(0) } // 0 主页 / 1 MCP 接入
    if (page == 1) {
        McpAccessPage(
            state = state,
            onBack = { page = 0 },
            onSave = onSave,
            onRotateKey = onRotateKey,
            onToast = onToast,
        )
    } else {
        McpMainPage(
            state = state,
            onBack = onBack,
            onSave = onSave,
            onOpenAccess = { page = 1 },
        )
    }
}

@Composable
private fun McpMainPage(
    state: AppState,
    onBack: () -> Unit,
    onSave: (McpConfig) -> Unit,
    onOpenAccess: () -> Unit,
) {
    val c = LocalQyColors.current
    val cfg = state.mcp

    // CORE-15：双层状态——Layer 1 直接读进程内 RemoteRuntime；Layer 2 仅在 Root 模式/
    // 已装守护时 su 探测 PID（免 Root 用户不触发 su），探测不到如实显示「待确认」。
    val remoteState by RemoteRuntime.state.collectAsState()
    var daemonStatus by remember { mutableStateOf<RootDaemonInstaller.DaemonStatus?>(null) }
    var daemonProbedAt by remember { mutableStateOf(0L) }
    val daemonApplicable = state.runMode == RunMode.ROOT || state.remoteDaemonInstalled
    androidx.compose.runtime.LaunchedEffect(state.runMode, state.remoteDaemonInstalled) {
        if (daemonApplicable) {
            val probed = withContext(Dispatchers.IO) { RootDaemonInstaller.status() }
            daemonStatus = probed
            daemonProbedAt = System.currentTimeMillis()
        } else {
            daemonStatus = null
            daemonProbedAt = 0L
        }
    }
    // UI-21：敏感权限与长说明默认折叠，首屏只突出双层状态与常用权限
    var sensitiveExpanded by remember { mutableStateOf(false) }
    var notesExpanded by remember { mutableStateOf(false) }
    val sensitiveOnCount = listOf(cfg.sensitiveCapture, cfg.sensitiveScript, cfg.sensitiveMitm).count { it }
    val appActive = state.remoteEnabled && RemoteRuntime.isConfigured(state)
    val mcpStatus = formatMcpStatus(
        appOnline = appActive && remoteState.online,
        appRetrying = appActive && (remoteState.retrying || (remoteState.running && !remoteState.online)),
        appActive = appActive,
        lastHeartbeatAt = remoteState.lastHeartbeatAt,
        daemonState = when {
            !daemonApplicable -> McpDaemonState.NOT_APPLICABLE
            daemonStatus == null || daemonStatus?.rootOk != true -> McpDaemonState.UNKNOWN
            daemonStatus?.daemonRunning == true -> McpDaemonState.ONLINE
            else -> McpDaemonState.OFFLINE
        },
        daemonPid = daemonStatus?.pid ?: 0,
        daemonProbedAt = daemonProbedAt,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "AI / MCP", onBack = onBack)

        SectionHeader(title = "连接状态（双层）")
        GlassGroup {
            Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(9.dp).background(
                            when (mcpStatus.tone) {
                                McpStatusTone.OK -> c.ok
                                McpStatusTone.WARN -> c.warn
                                McpStatusTone.NEUTRAL -> c.text3
                            },
                            CircleShape,
                        ),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = mcpStatus.headline,
                        color = when (mcpStatus.tone) {
                            McpStatusTone.OK -> c.ok
                            McpStatusTone.WARN -> c.warn
                            McpStatusTone.NEUTRAL -> c.text
                        },
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(text = mcpStatus.appLine, color = c.text2, fontSize = 12.5.sp, lineHeight = 17.sp)
                Text(text = mcpStatus.daemonLine, color = c.text2, fontSize = 12.5.sp, lineHeight = 17.sp)
                Spacer(Modifier.height(4.dp))
                Text(text = mcpStatus.detail, color = c.text3, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }


        SectionHeader(title = "MCP")
        GlassGroup {
            SettingsGroupRow(
                title = "启用",
                sub = if (cfg.enabled) "MCP 已启用 · 授权 Key ${if (cfg.authKey.isBlank()) "未生成" else "已生成"}" else "MCP 已关闭（默认）",
                trailing = { QySwitch(checked = cfg.enabled, onCheckedChange = { onSave(cfg.copy(enabled = it)) }) },
                onClick = { onSave(cfg.copy(enabled = !cfg.enabled)) },
            )
            SettingsGroupRow(
                title = "MCP 接入",
                sub = "授权 Key · 端口 ${cfg.port} · 云端中继 · 客户端接入示例",
                showChevron = true,
                showDivider = false,
                onClick = onOpenAccess,
            )
        }
        Spacer(Modifier.height(6.dp))
        InfoNote("MCP 让 AI 助手能够连接轻羽，在你的授权下查看运行状态、诊断网络问题和管理配置。")

        SectionHeader(title = "功能权限")
        GlassGroup {
            PermissionRow(
                title = "读取配置文件",
                desc = "查看配置原文，可能包含节点密码、订阅链接和私钥。",
                checked = cfg.featureReadConfig,
                onChange = { onSave(cfg.copy(featureReadConfig = it)) },
            )
            PermissionRow(
                title = "网络诊断",
                desc = "查看日志、调整日志等级，查看和清理 DNS 缓存，开启请求记录保留，分析和导出请求。记录可能包含访问过的域名和登录凭证。",
                checked = cfg.featureNetworkDiag,
                onChange = { onSave(cfg.copy(featureNetworkDiag = it)) },
            )
            PermissionRow(
                title = "配置管理",
                desc = "创建或导入配置，管理节点、订阅、筛选、策略组、规则、Host、复写和插件。可开关复写，切换直连、分流或全局代理模式。",
                checked = cfg.featureConfigManage,
                onChange = { onSave(cfg.copy(featureConfigManage = it)) },
                showDivider = false,
            )
        }

        McpCollapsibleHeader(
            title = "敏感权限",
            summary = "抓包 · 脚本 · MITM · 已开启 $sensitiveOnCount/3 项 · Phase 2",
            expanded = sensitiveExpanded,
            onToggle = { sensitiveExpanded = !sensitiveExpanded },
        )
        AnimatedVisibility(visible = sensitiveExpanded, enter = expandVertically(), exit = shrinkVertically()) {
            GlassGroup {
                PermissionRow(
                    title = "抓包管理",
                    desc = "开关抓包，查看和导出正文，管理收藏和任务。删除任务会永久移除未收藏的数据。",
                    checked = cfg.sensitiveCapture,
                    onChange = { onSave(cfg.copy(sensitiveCapture = it)) },
                    phase2 = true,
                )
                PermissionRow(
                    title = "脚本管理",
                    desc = "控制脚本总开关，安装、修改、删除和运行脚本。脚本可访问网络、读写脚本存储和修改请求与响应。",
                    checked = cfg.sensitiveScript,
                    onChange = { onSave(cfg.copy(sensitiveScript = it)) },
                    phase2 = true,
                )
                PermissionRow(
                    title = "MITM 管理",
                    desc = "开关 MITM，管理 HTTPS 解密域名。临时域名可覆盖排除项，断开 VPN 后失效。",
                    checked = cfg.sensitiveMitm,
                    onChange = { onSave(cfg.copy(sensitiveMitm = it)) },
                    phase2 = true,
                    showDivider = false,
                )
            }
        }
        McpCollapsibleHeader(
            title = "说明",
            summary = "Phase 2 标注 · 中继通道与本地服务边界",
            expanded = notesExpanded,
            onToggle = { notesExpanded = !notesExpanded },
        )
        AnimatedVisibility(visible = notesExpanded, enter = expandVertically(), exit = shrinkVertically()) {
            Column {
                InfoNote("敏感权限标注 Phase 2：当前版本仅记录你的授权选择；抓包 / 脚本 / MITM 的执行引擎将在 Root MitM 阶段接入，接入后严格按这里的开关放行。")
                InfoNote("本版本 MCP 页负责授权 Key 与权限配置；云端中继通道沿用「AI / MCP 远程连接」的自建中继（无需 Tailscale）。本机 MCP 监听端口 2729 的本地服务将在后续版本接入，接入后 Bearer Token 使用上方授权 Key。")
            }
        }
    }
}


/**
 * UI-21：可折叠分组头（低频配置 / 长说明默认收起，点按展开/收起）。
 * 与 [SectionHeader] 同字号，右侧显示摘要与展开指示。
 */
@Composable
private fun McpCollapsibleHeader(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onToggle() }
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, color = c.text2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(8.dp))
        Text(
            text = summary,
            color = c.text3,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (expanded) "收起 ▾" else "展开 ▸",
            color = c.accent,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun PermissionRow(
    title: String,
    desc: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    showDivider: Boolean = true,
    phase2: Boolean = false,
) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = title, color = c.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    if (phase2) {
                        Spacer(Modifier.width(6.dp))
                        Tag(text = "Phase 2", kind = "warn")
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(text = desc, color = c.text2, fontSize = 12.sp, lineHeight = 17.sp)
            }
            Spacer(Modifier.width(8.dp))
            QySwitch(checked = checked, onCheckedChange = onChange)
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .padding(start = 15.dp)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(c.line),
            )
        }
    }
}

@Composable
private fun McpAccessPage(
    state: AppState,
    onBack: () -> Unit,
    onSave: (McpConfig) -> Unit,
    onRotateKey: () -> Unit,
    onToast: (String) -> Unit,
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    val cfg = state.mcp
    var confirmReset by remember { mutableStateOf(false) }
    var pendingClipClear by remember { mutableStateOf<String?>(null) }
    var selectedClient by remember { mutableStateOf(McpClients.first()) }
    // UI-21：中继地址详情与长接入示例默认折叠
    var relayExpanded by remember { mutableStateOf(false) }
    var snippetExpanded by remember { mutableStateOf(false) }

    // 复制后 2 分钟自动清空剪贴板（仅当剪贴板内容仍是本次复制的值时才清空，避免误删用户后来复制的内容）
    androidx.compose.runtime.LaunchedEffect(pendingClipClear) {
        val copied = pendingClipClear ?: return@LaunchedEffect
        delay(120_000L)
        runCatching {
            val cm = context.getSystemService(ClipboardManager::class.java)
            val current = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            if (cm != null && current == copied) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) cm.clearPrimaryClip()
                else cm.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
        pendingClipClear = null
    }

    fun copyAndAutoClear(label: String, text: String) {
        runCatching {
            val cm = context.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("qingyu", text))
        }
        pendingClipClear = text
        onToast("已复制$label · 2 分钟后自动清空剪贴板")
    }

    val localIp = remember { mcpLocalLanIp() }
    val localHost = if (cfg.lanAccess && !localIp.isNullOrBlank()) localIp else "127.0.0.1"
    val localUrl = "http://$localHost:${cfg.port}/mcp"
    val relayBase = state.remoteRelayUrl.trim().trimEnd('/')
    val cloudUrl = if (relayBase.isNotBlank()) "$relayBase/mcp" else ""
    val cloudDisplay = if (cloudUrl.isNotBlank()) "${maskUrlSecret(cloudUrl)}" else ""
    // 客户端示例优先使用云端中继（当前已可用，无需 Tailscale）；未配置中继时回落本机地址
    val snippetUrl = cloudUrl.ifBlank { localUrl }
    val snippetKey = cfg.authKey.ifBlank { "<先在「AI / MCP」启用 MCP 生成授权 Key>" }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "MCP 接入", onBack = onBack)

        SectionHeader(title = "连接设置")
        GlassGroup {
            SettingsGroupRow(
                title = "允许局域网访问",
                sub = "开启后局域网内设备可访问本机 MCP 端口（${cfg.port}）",
                trailing = { QySwitch(checked = cfg.lanAccess, onCheckedChange = { onSave(cfg.copy(lanAccess = it)) }) },
                onClick = { onSave(cfg.copy(lanAccess = !cfg.lanAccess)) },
            )
            // 授权 Key
            Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "授权 Key", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (cfg.authKey.isBlank()) "尚未生成（开启 MCP 自动生成）" else maskKey(cfg.authKey),
                            color = if (cfg.authKey.isBlank()) c.text3 else c.text2,
                            fontSize = 12.5.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TopActionButton(
                        text = "复制",
                        onClick = {
                            if (cfg.authKey.isBlank()) onToast("请先启用 MCP 生成授权 Key")
                            else copyAndAutoClear("授权 Key", cfg.authKey)
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    TopActionButton(text = "重置", onClick = { confirmReset = true })
                }
                Spacer(Modifier.height(6.dp))
                Text(text = "有效期（占位：本地 MCP 服务接入后生效）", color = c.text3, fontSize = 11.5.sp)
                Spacer(Modifier.height(5.dp))
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    McpExpiryOptions.forEach { (key, label) ->
                        PillChip(text = label, selected = cfg.keyExpiry == key, onClick = { onSave(cfg.copy(keyExpiry = key)) })
                    }
                }
            }
            SettingsGroupRow(
                title = "端口",
                sub = "${cfg.port}（与 Loon 一致，固定）",
                showDivider = true,
            )
            SettingsGroupRow(
                title = "局域网 IP",
                sub = localIp ?: "未检测到局域网 IPv4（请确认已连接 Wi-Fi）",
                showDivider = true,
            )
            SettingsGroupRow(
                title = "本机接入地址",
                sub = localUrl,
                trailing = { TopActionButton(text = "复制", onClick = { copyAndAutoClear("本机地址", localUrl) }) },
                onClick = { copyAndAutoClear("本机地址", localUrl) },
                showDivider = false,
            )
        }
        InfoNote("连接时请保持轻羽 VPN / 内核开启。本机地址仅供此设备上的客户端使用。认证方式选择 Bearer Token，填入授权 Key。")

        // ------------------------------------------------------------ 云端中继地址
        McpCollapsibleHeader(
            title = "云端中继地址（无需 Tailscale）",
            summary = if (cloudDisplay.isBlank()) "未配置自建中继" else "已配置 · [secret]/mcp",
            expanded = relayExpanded,
            onToggle = { relayExpanded = !relayExpanded },
        )
        AnimatedVisibility(visible = relayExpanded, enter = expandVertically(), exit = shrinkVertically()) {
            GlassGroup {
                Column(modifier = Modifier.padding(14.dp)) {
                    if (cloudDisplay.isBlank()) {
                        Text(
                            text = "未配置自建中继：请先到「设置 → AI / MCP 远程连接」填写 Relay URL 与设备令牌。配置后会显示 [secret]/mcp 形式的云端地址。",
                            color = c.text2,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                        )
                    } else {
                        Text(text = cloudDisplay, color = c.text, fontSize = 14.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "经自建中继 + 设备令牌访问（与「AI / MCP 远程连接」同一通道），不走 Tailscale；完整地址中的密钥段以 [secret] 隐藏，复制示例时会填入真实地址。",
                            color = c.text2,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TopActionButton(text = "复制地址（[secret]）", onClick = { copyAndAutoClear("云端中继地址（[secret] 占位）", cloudDisplay) })
                            TopActionButton(
                                text = "复制完整地址",
                                onClick = { copyAndAutoClear("云端中继地址", cloudUrl) },
                                primary = true,
                            )
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------ 客户端接入示例
        McpCollapsibleHeader(
            title = "客户端接入示例",
            summary = "Claude Code · Codex · Antigravity · Muse Code",
            expanded = snippetExpanded,
            onToggle = { snippetExpanded = !snippetExpanded },
        )
        AnimatedVisibility(visible = snippetExpanded, enter = expandVertically(), exit = shrinkVertically()) {
            Column {
                GlassGroup {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            McpClients.forEach { client ->
                                PillChip(text = client, selected = selectedClient == client, onClick = { selectedClient = client })
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = if (cloudUrl.isNotBlank()) "已自动填入：云端中继地址 + 授权 Key" else "已自动填入：本机地址 + 授权 Key（未配置云端中继）",
                            color = c.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                        val snippet = remember(selectedClient, snippetUrl, snippetKey) { clientSnippet(selectedClient, snippetUrl, snippetKey) }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.surface2)
                                .border(0.5.dp, c.line, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = snippet,
                                    color = c.text,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 16.sp,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        TopActionButton(
                            text = "复制 $selectedClient 接入示例",
                            onClick = { copyAndAutoClear(" $selectedClient 接入示例", snippet) },
                            primary = true,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "认证方式：Bearer Token（Authorization: Bearer <授权 Key>）",
                            color = c.text3,
                            fontSize = 11.5.sp,
                        )
                    }
                }
                InfoNote("示例里的地址与 Key 来自当前配置，复制后粘贴到对应客户端即可。若更换授权 Key（重置），旧 Key 立即失效，请同步更新各客户端。复制的内容会在 2 分钟后自动从剪贴板清空。")
            }
        }
    }

    if (confirmReset) {
        ConfirmDialog(
            title = "重置授权 Key",
            message = "将生成新的授权 Key，旧 Key 立即失效，已接入的客户端需要重新填写新 Key。",
            confirmText = "重置",
            onConfirm = { onRotateKey() },
            onDismiss = { confirmReset = false },
        )
    }
}

private fun maskKey(key: String): String = when {
    key.isEmpty() -> ""
    key.length <= 10 -> "•".repeat(key.length)
    else -> key.take(6) + "••••••••" + key.takeLast(4)
}

/** 把 URL 中的密钥段（长路径段 / 查询参数值）替换为 [secret]。 */
private fun maskUrlSecret(url: String): String {
    val qIdx = url.indexOf('?')
    val base = if (qIdx >= 0) url.substring(0, qIdx) else url
    val maskedBase = Regex("(?<=/)[A-Za-z0-9_-]{16,}").replace(base) { "[secret]" }
    return if (qIdx >= 0) "$maskedBase?[secret]" else maskedBase
}

private fun clientSnippet(client: String, url: String, key: String): String = when (client) {
    "Claude Code" ->
        "claude mcp add --transport http qingyu \"$url\" \\\n  --header \"Authorization: Bearer $key\""
    "Codex" ->
        "# ~/.codex/config.toml\n[mcp_servers.qingyu]\nurl = \"$url\"\nhttp_headers = { Authorization = \"Bearer $key\" }"
    else ->
        "{\n  \"mcpServers\": {\n    \"qingyu\": {\n      \"url\": \"$url\",\n      \"headers\": {\n        \"Authorization\": \"Bearer $key\"\n      }\n    }\n  }\n}"
}

private fun mcpLocalLanIp(): String? = runCatching {
    val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
    val found = ArrayList<Inet4Address>()
    while (interfaces.hasMoreElements()) {
        val nif = interfaces.nextElement()
        if (!nif.isUp || nif.isLoopback) continue
        val addrs = nif.inetAddresses
        while (addrs.hasMoreElements()) {
            val addr = addrs.nextElement()
            if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) found.add(addr)
        }
    }
    found.firstOrNull()?.hostAddress
}.getOrNull()
