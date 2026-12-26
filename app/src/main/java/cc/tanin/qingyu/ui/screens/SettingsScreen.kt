package cc.tanin.qingyu.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.R
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.icon.AppIconManager
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.McpConfig
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.net.GithubRelease
import cc.tanin.qingyu.core.net.UpdateManager
import cc.tanin.qingyu.core.remote.RemoteRuntime
import cc.tanin.qingyu.ui.UpdateUiState
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyProgress
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.theme.LocalQyColors
import java.util.Locale

private val SettingsThemes = listOf("auto", "light", "dark")
private val SettingsThemeLabels = listOf("跟随系统", "浅色", "深色")
private val PerAppRows = Defaults.sampleApps

@Composable
fun SettingsScreen(
    state: AppState,
    logCount: Int,
    engineVersion: String,
    updateState: UpdateUiState,
    remoteState: RemoteRuntime.State,
    onSetTheme: (String) -> Unit,
    onSetAppIcon: (String) -> Unit,
    onSetRunMode: (RunMode) -> Unit,
    onToggleOption: (String) -> Unit,
    onToggleAppBypass: (String) -> Unit,
    onOpenRoute: (String) -> Unit,
    onSetMcp: (McpConfig) -> Unit,
    onReset: () -> Unit,
    onCheckUpdate: () -> Unit,
    onToggleAutoCheck: (Boolean) -> Unit,
    onDownloadUpdate: (GithubRelease) -> Unit,
    onInstallUpdate: (Boolean) -> Unit,
    onDismissUpdate: () -> Unit,
    onDiscardUpdate: () -> Unit,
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
            .background(c.bg)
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

        SecTitle("应用图标")
        AppIconPicker(selected = state.appIcon, onSelect = onSetAppIcon)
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

        SecTitle("软件更新")
        GlassGroup {
            GlassRow(
                title = "检查更新",
                sub = updateSubtitle(updateState),
                showChevron = true,
                onClick = onCheckUpdate,
                trailing = { Text(text = "v${Defaults.APP_VERSION}", color = c.text3, fontSize = 12.5.sp) },
            )
            GlassRow(
                title = "启动时自动检查更新",
                sub = "每次启动静默查询 GitHub Releases，离线时不打扰",
                showDivider = false,
                trailing = { QySwitch(checked = state.autoCheckUpdate, onCheckedChange = onToggleAutoCheck) },
            )
        }

        SecTitle("AI 与诊断")
        GlassGroup {
            GlassRow(
                title = "mihomo 内核",
                sub = if (state.engineReady) {
                    "运行中 · ${engineVersion.ifBlank { MihomoRuntime.BUNDLED_CORE_VERSION }} · 控制器 127.0.0.1:${MihomoRuntime.API_PORT}"
                } else {
                    "未运行 · 内置 ${MihomoRuntime.BUNDLED_CORE_VERSION}（arm64-v8a）· 连接后以 /version 实测为准"
                },
            )
            GlassRow(
                title = "AI / MCP 远程连接",
                sub = remoteSubtitle(state, remoteState),
                showChevron = true,
                onClick = { onOpenRoute("remote_control") },
            )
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

        InfoNote("轻羽 ${Defaults.APP_VERSION} · 内置 MetaCubeX/mihomo ${MihomoRuntime.BUNDLED_CORE_VERSION} 真内核 · 免 Root 本机混合端口 ${MihomoRuntime.MIXED_PORT} / Root 直开 /dev/tun")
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

    when (val u = updateState) {
        is UpdateUiState.Available,
        is UpdateUiState.Downloading,
        is UpdateUiState.ReadyToInstall,
        is UpdateUiState.InstallingRoot,
        is UpdateUiState.Error -> UpdateDialog(
            state = u,
            runMode = state.runMode,
            onDownload = onDownloadUpdate,
            onInstallSystem = { onInstallUpdate(false) },
            onInstallRoot = { onInstallUpdate(true) },
            onRetry = onCheckUpdate,
            onDismiss = onDismissUpdate,
            onDiscard = onDiscardUpdate,
        )
        else -> Unit
    }
}

private fun remoteSubtitle(state: AppState, rs: RemoteRuntime.State): String = when {
    !state.remoteEnabled -> "已关闭（默认）· 需自行填写中继与 Token"
    !RemoteRuntime.isConfigured(state) -> "未配置 · 请填写 Relay URL 与 Device Token"
    else -> RemoteRuntime.statusLabel(state, rs)
}

private fun updateSubtitle(state: UpdateUiState): String = when (state) {
    is UpdateUiState.Idle -> "v${Defaults.APP_VERSION} · 点一下立即检查"
    is UpdateUiState.Checking -> "检查中…"
    is UpdateUiState.UpToDate -> "已是最新版本"
    is UpdateUiState.Available -> "发现新版 ${UpdateManager.versionLabel(state.release.tag_name)}"
    is UpdateUiState.Downloading -> "下载中 ${(state.progress * 100).toInt()}%"
    is UpdateUiState.ReadyToInstall -> "更新包已就绪，点一下安装"
    is UpdateUiState.InstallingRoot -> "Root 静默安装中…"
    is UpdateUiState.Error -> "检查失败：${state.message}"
}

private fun formatBytes(bytes: Long): String = when {
    bytes <= 0L -> "未知大小"
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun UpdateDialog(
    state: UpdateUiState,
    runMode: RunMode,
    onDownload: (GithubRelease) -> Unit,
    onInstallSystem: () -> Unit,
    onInstallRoot: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onDiscard: () -> Unit,
) {
    val c = LocalQyColors.current
    val title = when (state) {
        is UpdateUiState.Error -> "检查更新失败"
        is UpdateUiState.Available -> "发现新版本 ${UpdateManager.versionLabel(state.release.tag_name)}"
        is UpdateUiState.Downloading -> "正在下载 ${UpdateManager.versionLabel(state.release.tag_name)}"
        is UpdateUiState.ReadyToInstall -> "更新包已就绪 ${UpdateManager.versionLabel(state.release.tag_name)}"
        is UpdateUiState.InstallingRoot -> "正在 Root 静默安装"
        else -> "软件更新"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = title, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                when (state) {
                    is UpdateUiState.Available -> {
                        ReleaseNotesBody(state.release)
                        Spacer(Modifier.height(8.dp))
                        InfoNote(
                            if (runMode == RunMode.ROOT) "当前为 Root 模式：下载完成后可 Root 静默安装（pm install -r 免弹窗覆盖）。"
                            else "下载完成后将调起系统安装器，按提示确认即可。"
                        )
                    }
                    is UpdateUiState.Downloading -> {
                        val progress = state.progress
                        Text(
                            text = if (state.total > 0L) {
                                "正在下载 ${(progress * 100).toInt()}% · ${formatBytes(state.downloaded)} / ${formatBytes(state.total)}"
                            } else {
                                "正在下载 · ${formatBytes(state.downloaded)}"
                            },
                            color = c.text,
                            fontSize = 13.5.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        QyProgress(progress)
                    }
                    is UpdateUiState.ReadyToInstall -> {
                        ReleaseNotesBody(state.release)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "更新包已就绪：${state.file.name}（${formatBytes(state.file.length())}）",
                            color = c.ok,
                            fontSize = 13.sp,
                        )
                        if (runMode == RunMode.ROOT) {
                            InfoNote("Root 静默安装会通过 su 执行 pm install -r 覆盖安装，完成后应用重启到新版本。")
                        } else {
                            InfoNote("点击安装将调起系统安装器；若尚未授权「安装未知应用」，会先跳到系统设置页，授权后返回可直接继续安装（安装包已保存在本机，无需重新下载）。")
                        }
                    }
                    is UpdateUiState.InstallingRoot -> {
                        Text(text = "正在通过 Root 静默安装…", color = c.text, fontSize = 14.sp)
                        Spacer(Modifier.height(10.dp))
                        QyProgress(1f)
                        InfoNote("pm install -r 完成后应用会自动重启到新版本；若长时间无响应，请检查 Root 授权弹窗。")
                    }
                    is UpdateUiState.Error -> {
                        Text(text = state.message, color = c.bad, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateUiState.Available -> TextButton(onClick = { onDownload(state.release) }) {
                    Text(text = "下载更新", color = c.accent, fontWeight = FontWeight.SemiBold)
                }
                is UpdateUiState.ReadyToInstall -> Row(verticalAlignment = Alignment.CenterVertically) {
                    if (runMode == RunMode.ROOT) {
                        TextButton(onClick = onInstallSystem) {
                            Text(text = "安装", color = c.text2, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(onClick = onInstallRoot) {
                            Text(text = "Root 静默安装", color = c.accent, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        TextButton(onClick = onInstallSystem) {
                            Text(text = "安装", color = c.accent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                is UpdateUiState.Error -> TextButton(onClick = onRetry) {
                    Text(text = "重试", color = c.accent, fontWeight = FontWeight.SemiBold)
                }
                else -> Unit
            }
        },
        dismissButton = {
            when (state) {
                is UpdateUiState.Downloading -> TextButton(onClick = onDismiss) {
                    Text(text = "取消下载", color = c.text2, fontWeight = FontWeight.SemiBold)
                }
                is UpdateUiState.InstallingRoot -> Unit
                is UpdateUiState.ReadyToInstall -> Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDiscard) {
                        Text(text = "删除安装包", color = c.bad, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = onDismiss) {
                        Text(text = "稍后", color = c.text2, fontWeight = FontWeight.SemiBold)
                    }
                }
                else -> TextButton(onClick = onDismiss) {
                    Text(text = "稍后", color = c.text2, fontWeight = FontWeight.SemiBold)
                }
            }
        },
    )
}

@Composable
private fun ReleaseNotesBody(release: GithubRelease) {
    val c = LocalQyColors.current
    val notes = remember(release.tag_name, release.body) {
        release.body.trim().ifBlank { release.name.trim().ifBlank { "该版本没有附带更新说明" } }
    }
    Text(text = notes, color = c.text2, fontSize = 13.sp, lineHeight = 19.sp)
    val asset = remember(release.assets) { UpdateManager.pickApkAsset(release.assets) }
    if (asset != null) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "安装包：${asset.name} · ${formatBytes(asset.size)}",
            color = c.text3,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun AppIconPicker(selected: String, onSelect: (String) -> Unit) {
    val c = LocalQyColors.current
    val previews = remember {
        mapOf(
            "dark" to R.drawable.ic_preview_dark,
            "light" to R.drawable.ic_preview_light,
            "glass" to R.drawable.ic_preview_glass,
            "gold" to R.drawable.ic_preview_gold,
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppIconManager.OPTIONS.forEach { opt ->
            val active = opt.key == selected
            val shape = RoundedCornerShape(14.dp)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(shape)
                    .background(if (active) c.accentSoft else c.surface)
                    .border(0.5.dp, if (active) c.accent else c.glassBorder, shape)
                    .clickable { onSelect(opt.key) }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box {
                    Image(
                        painter = painterResource(id = previews[opt.key] ?: R.drawable.ic_preview_dark),
                        contentDescription = opt.label,
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(13.dp)),
                    )
                    if (active) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(18.dp)
                                .background(c.accent, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(text = "✓", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    text = opt.label,
                    color = if (active) c.accent else c.text2,
                    fontSize = 11.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    InfoNote("4 套桌面图标（冰蓝暗夜 / 纯白浅昼 / 液态玻璃 / 曜石香槟金）通过 activity-alias 切换，同一时刻只保留一个桌面入口；切换后桌面图标可能需要几秒刷新，部分桌面需返回桌面或重启桌面才会更新。")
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
                InfoNote("v0.2.0 仅保存 MCP 配置，不启动 MCP 监听端口；本地 REST 控制器 127.0.0.1:${MihomoRuntime.API_PORT} 由 mihomo 内核提供并启用 Bearer 随机 secret 鉴权。")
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
