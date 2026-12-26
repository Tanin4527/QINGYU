package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.McpConfig
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.theme.LocalQyColors

private val SettingsThemes = listOf("auto", "light", "dark")
private val SettingsThemeLabels = listOf("跟随系统", "浅色", "深色")
private val PerAppRows = Defaults.sampleApps

@Composable
fun SettingsScreen(
    state: AppState,
    logCount: Int,
    onSetTheme: (String) -> Unit,
    onSetRunMode: (RunMode) -> Unit,
    onToggleOption: (String) -> Unit,
    onToggleAppBypass: (String) -> Unit,
    onOpenRoute: (String) -> Unit,
    onSetMcp: (McpConfig) -> Unit,
    onReset: () -> Unit,
) {
    val c = LocalQyColors.current
    var showPerApp by remember { mutableStateOf(false) }
    var showMcp by remember { mutableStateOf(false) }
    var showReset by remember { mutableStateOf(false) }

    val excludedApps = remember(state.appBypass) { state.appBypass.count { it.value } }
    val dohCount = remember(state.dns) { state.dns.dohServer.size + state.dns.doqServer.size + state.dns.doh3Server.size }
    val enabledSsids = remember(state.ssids) { state.ssids.count { it.on } }
    val rewriteCounts = remember(state.rewrites) { state.rewrites.size to state.rewrites.count { it.on } }
    val scriptCounts = remember(state.scripts) { state.scripts.size to state.scripts.count { it.on } }
    val pluginArgCount = remember(state.plugins) { state.plugins.sumOf { it.argCount } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "设置")

        SecTitle("外观主题")
        SegmentedToggle(
            options = SettingsThemeLabels,
            selectedIndex = SettingsThemes.indexOf(state.theme).coerceAtLeast(0),
            onSelect = { onSetTheme(SettingsThemes[it]) },
        )
        Spacer(Modifier.height(12.dp))

        SecTitle("运行模式")
        SegmentedToggle(
            options = listOf("免 Root", "Root"),
            selectedIndex = if (state.runMode == RunMode.ROOT) 1 else 0,
            onSelect = { onSetRunMode(if (it == 0) RunMode.VPN else RunMode.ROOT) },
        )
        Spacer(Modifier.height(10.dp))
        GlassGroup {
            GlassRow(
                title = "Root 与 MITM 选项",
                sub = if (state.runMode == RunMode.ROOT) "Root · TPROXY / MITM 预留" else "免 Root · VpnService",
                showChevron = true,
                showDivider = false,
                onClick = { onOpenRoute("root_mode") },
            )
        }

        SecTitle("网络与自动化")
        GlassGroup {
            GlassRow(
                title = "分应用代理",
                sub = "已排除 $excludedApps 个应用走直连",
                showChevron = true,
                onClick = { showPerApp = true },
            )
            GlassRow(
                title = "Wi-Fi SSID 自动化",
                sub = "$enabledSsids 条启用 / ${state.ssids.size} 条 Wi-Fi 规则",
                showChevron = true,
                onClick = { onOpenRoute("general") },
            )
            GlassRow(
                title = "DNS 设置",
                sub = "${if (state.dns.mode == "fake-ip") "Fake-IP" else "Redir-Host"} · $dohCount 个加密上游",
                showChevron = true,
                onClick = { onOpenRoute("dns") },
            )
            GlassRow(
                title = "Host Map（DNS 映射）",
                sub = "${state.hostmap.size} 条映射",
                showChevron = true,
                onClick = { onOpenRoute("dns") },
            )
            GlassRow(
                title = "通用参数",
                sub = "${Defaults.ipModeLabels[state.general.ipMode] ?: state.general.ipMode} · " +
                    "${Defaults.ifaceLabels[state.general.interfaceMode] ?: state.general.interfaceMode} · 测速 ${state.general.testTimeout}s",
                showChevron = true,
                showDivider = false,
                onClick = { onOpenRoute("general") },
            )
        }

        SecTitle("网络开关")
        GlassGroup {
            GlassRow(
                title = "局域网共享",
                sub = "允许同 Wi-Fi 设备走本机代理",
                trailing = { QySwitch(checked = state.general.allowWifiAccess, onCheckedChange = { onToggleOption("lan") }) },
            )
            GlassRow(
                title = "IPv6 路由",
                sub = "接管 IPv6 流量防泄漏",
                trailing = { QySwitch(checked = state.options["ipv6"] ?: false, onCheckedChange = { onToggleOption("ipv6") }) },
            )
            GlassRow(
                title = "绕过私有地址",
                sub = "内网路由器与 NAS 默认直连（写入 bypass-tun）",
                showDivider = false,
                trailing = { QySwitch(checked = state.options["bypass_lan"] ?: false, onCheckedChange = { onToggleOption("bypass_lan") }) },
            )
        }

        SecTitle("扩展能力")
        GlassGroup {
            GlassRow(
                title = "Rewrite 复写",
                sub = "${rewriteCounts.first} 条 · ${rewriteCounts.second} 条启用",
                showChevron = true,
                onClick = { onOpenRoute("extensions") },
            )
            GlassRow(
                title = "脚本管理",
                sub = "${scriptCounts.first} 个 · ${scriptCounts.second} 个启用",
                showChevron = true,
                onClick = { onOpenRoute("extensions") },
            )
            GlassRow(
                title = "插件管理（.lpx）",
                sub = "${state.plugins.size} 个 · $pluginArgCount 个参数",
                showChevron = true,
                onClick = { onOpenRoute("extensions") },
            )
            GlassRow(
                title = "快捷指令与深链",
                sub = "qingyu://on · off · mode · import",
                showChevron = true,
                showDivider = false,
                onClick = { onOpenRoute("extensions") },
            )
        }

        SecTitle("AI 与诊断")
        GlassGroup {
            GlassRow(
                title = "MCP / AI 控制口",
                sub = if (state.mcp.enabled) {
                    "已启用（${if (state.mcp.readonly) "只读" else "读写"}，${state.mcp.listen}）"
                } else "已关闭（默认）",
                showChevron = true,
                onClick = { showMcp = true },
            )
            GlassRow(
                title = "诊断日志",
                sub = "连接、测速与配置操作记录",
                showChevron = true,
                onClick = { onOpenRoute("diag_log") },
                trailing = { Text(text = "$logCount 条", color = c.text3, fontSize = 12.5.sp) },
            )
            GlassRow(
                title = "重置示例配置",
                sub = "恢复默认全部数据（保留主题与图表偏好）",
                titleColor = c.bad,
                showChevron = true,
                showDivider = false,
                onClick = { showReset = true },
            )
        }

        InfoNote("轻羽 ${Defaults.APP_VERSION} · 对齐 Loon 3.5.5 / Mac 0.6.0 · 免 Root / Root 双模式（含 MITM / TPROXY 预留）")
    }

    if (showPerApp) {
        PerAppDialog(
            state = state,
            onToggle = onToggleAppBypass,
            onDismiss = { showPerApp = false },
        )
    }

    if (showMcp) {
        McpDialog(
            initial = state.mcp,
            onDismiss = { showMcp = false },
            onSave = { cfg ->
                onSetMcp(cfg)
                showMcp = false
            },
        )
    }

    if (showReset) {
        ConfirmDialog(
            title = "重置示例配置",
            message = "会清空当前全部节点、策略组、规则、订阅与扩展配置，并恢复默认示例数据。",
            confirmText = "确认重置",
            onConfirm = onReset,
            onDismiss = { showReset = false },
        )
    }
}

@Composable
private fun SecTitle(text: String) {
    val c = LocalQyColors.current
    Text(
        text = text,
        color = c.text2,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
    )
}

@Composable
private fun PerAppDialog(state: AppState, onToggle: (String) -> Unit, onDismiss: () -> Unit) {
    val c = LocalQyColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "分应用代理（绕过走直连）", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                PerAppRows.forEach { app ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = app.second,
                            color = c.text,
                            fontSize = 13.5.sp,
                            modifier = Modifier.weight(1f),
                        )
                        QySwitch(
                            checked = state.appBypass[app.first] ?: app.third,
                            onCheckedChange = { onToggle(app.first) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                InfoNote("开启后该应用走直连（免 Root 模式按 UID 在 VpnService 的 addDisallowedApplication 中排除）。")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "完成", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
private fun McpDialog(initial: McpConfig, onDismiss: () -> Unit, onSave: (McpConfig) -> Unit) {
    val c = LocalQyColors.current
    var enabled by remember { mutableStateOf(initial.enabled) }
    var readonly by remember { mutableStateOf(initial.readonly) }
    var listen by remember { mutableStateOf(initial.listen) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "MCP / AI 控制口", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "启用 MCP", color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    QySwitch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "只读模式", color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    QySwitch(checked = readonly, onCheckedChange = { readonly = it })
                }
                Spacer(Modifier.height(8.dp))
                QyField(value = listen, onValueChange = { listen = it }, label = "监听地址", placeholder = "127.0.0.1:9090")
                Spacer(Modifier.height(6.dp))
                InfoNote("v0.1.1 仅保存配置，不启动任何监听端口；原生 MCP 工具与 Bearer 鉴权在真机阶段接入。")
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(McpConfig(enabled = enabled, readonly = readonly, listen = listen)) }) {
                Text(text = "保存", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}
