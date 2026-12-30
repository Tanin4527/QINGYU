package cc.tanin.qingyu.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.SafetyCheck
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.R
import cc.tanin.qingyu.core.engine.CoreMeta
import cc.tanin.qingyu.core.engine.CoreUpdater
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.RuntimeGuardrails
import cc.tanin.qingyu.core.icon.AppIconManager
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.remote.RemoteRuntime
import cc.tanin.qingyu.core.root.RootManager
import cc.tanin.qingyu.core.vpn.PerAppProxyMode
import cc.tanin.qingyu.core.vpn.PerAppProxyStore
import cc.tanin.qingyu.ui.UpdateUiState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.ModePill
import cc.tanin.qingyu.ui.components.NotificationPermissionBanner
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SettingsGroupRow
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---- 彩色图标徽章配色（竖向渐变 起→止） ----
private val BadgeBlue = Color(0xFF5AC8FA) to Color(0xFF0A84FF)
private val BadgeIndigo = Color(0xFF7B8CFF) to Color(0xFF4F46E5)
private val BadgeTeal = Color(0xFF40E0D0) to Color(0xFF0EA5A4)
private val BadgePurple = Color(0xFFB07CFF) to Color(0xFF7C3AED)
private val BadgeGreen = Color(0xFF5BE584) to Color(0xFF16A34A)
private val BadgeSlate = Color(0xFF8E9AAF) to Color(0xFF5B6475)
private val BadgeGold = Color(0xFFF7D47A) to Color(0xFFD4A017)
private val BadgePink = Color(0xFFFF6FAE) to Color(0xFFE11D74)
private val BadgeOrange = Color(0xFFFFB340) to Color(0xFFF97316)
private val BadgeCyan = Color(0xFF56CCF2) to Color(0xFF2D9CDB)
private val BadgeRed = Color(0xFFFF7A7A) to Color(0xFFDC2626)

private fun onOff(v: Boolean): String = if (v) "开" else "关"

private fun themeLabel(theme: String): String = when (theme) {
    "light" -> "浅色"
    "dark" -> "深色"
    else -> "跟随系统"
}

/**
 * UI-107：按设备实际环境动态识别 Root 方案，不再写死 KernelSU。
 * 先查各方案在 /data/adb 下的标志文件/目录（与 RootManager 的 su 路径一致）；
 * 文件不可见（SELinux 限制）时再退到管理器 App 包名探测。都检测不到返回 null，
 * 调用方只显示「Root · 直开 TUN」。只做只读探测，不执行 su、不弹授权。
 */
private fun detectRootFlavor(context: android.content.Context): String? {
    val byFile = listOf(
        // UI-110：Magisk 目录检测统一走 RootManager.hasMagiskDir()，与 Root 授权口径一致
        "Magisk" to listOf("/sbin/.magisk"),
        "KernelSU" to listOf("/data/adb/ksu/bin/su", "/data/adb/ksu", "/data/adb/ksud"),
        "APatch" to listOf("/data/adb/ap/bin/su", "/data/adb/ap", "/data/adb/apd"),
    ).filter { (flavor, paths) ->
        (flavor == "Magisk" && RootManager.hasMagiskDir()) ||
            paths.any { path -> runCatching { java.io.File(path).exists() }.getOrDefault(false) }
    }.map { it.first }
    if (byFile.isNotEmpty()) return byFile.joinToString(" / ")
    val byPackage = listOf(
        "Magisk" to "com.topjohnwu.magisk",
        "KernelSU" to "me.weishu.kernelsu",
        "APatch" to "me.bmax.apatch",
    ).filter { (_, pkg) ->
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }.map { it.first }
    return byPackage.takeIf { it.isNotEmpty() }?.joinToString(" / ")
}

/**
 * UI-110：扩展启用数实时统计（Rewrite 启用数 to 脚本启用数）。
 * 与扩展页 UI-107 口径一致：内置示例项（Defaults 种子、id+名称双匹配）在一次性
 * 归一化完成前按「默认关闭」计，不把种子数据里的 on=true 算成启用——否则默认全关时
 * 设置页会误报「2 条启用 / 1 个启用」。归一化后尊重用户手动开关，按真实 on 统计。
 */
internal fun effectiveExtensionEnabledCounts(state: AppState, examplesDefaulted: Boolean): Pair<Int, Int> {
    val rewrites = state.rewrites.count { r ->
        r.on && (examplesDefaulted || Defaults.rewrites.none { it.id == r.id && it.name == r.name })
    }
    val scripts = state.scripts.count { sc ->
        sc.on && (examplesDefaulted || Defaults.scripts.none { it.id == sc.id && it.name == sc.name })
    }
    return rewrites to scripts
}

/**
 * 设置主页：分级设置架构。
 *
 * - 顶部身份卡片 [SettingsHeroCard]：当前图标缩略图 + 轻羽 + 版本胶囊 + mihomo 版本 + 运行模式 / 应用远程状态胶囊，
 *   点一下进入「桌面图标」子页；
 * - UI-21 减法重组：原「核心与网络」拆为 常用连接 / 网络与 DNS / 内核与 Root，
 *   加 外观与体验 / 扩展与自动化（低频，默认折叠）/ 远程与诊断 / 关于与更新；全部入口保留；
 * - 主界面不再塞内联开关，所有开关与表单都进各自独立子页（网络开关、外观主题、软件更新、数据与重置等）。
 */
@Composable
fun SettingsScreen(
    state: AppState,
    logCount: Int,
    engineVersion: String,
    updateState: UpdateUiState,
    remoteState: RemoteRuntime.State,
    onOpenRoute: (String) -> Unit,
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    // v0.3.0：热更内核元数据（内核管理入口副标题）
    val coreMeta by produceState<CoreMeta?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) { CoreUpdater.readMeta(context.applicationContext) }
    }

    // NAV-133：副标题与新三态页同源（PerAppProxyStore），每次重组现读，
    // 从分应用代理页改完模式/勾选返回即刷新，不再显示旧示例开关的排除计数。
    val perAppProxy = PerAppProxyStore.load(context)
    val perAppProxySub = when (perAppProxy.mode) {
        PerAppProxyMode.OFF -> "已关闭 · 黑白名单三态"
        PerAppProxyMode.BYPASS -> "绕过勾选（黑名单）· 已勾选 ${perAppProxy.packages.size} 个应用"
        PerAppProxyMode.PROXY_ONLY -> "仅代理勾选（白名单）· 已勾选 ${perAppProxy.packages.size} 个应用"
    }
    val dohCount = remember(state.dns) { state.dns.dohServer.size + state.dns.doqServer.size + state.dns.doh3Server.size }
    val enabledSsids = remember(state.ssids) { state.ssids.count { it.on } }
    // UI-110：扩展摘要实时统计真实启用数；示例项默认关的归一化标记与扩展页共用同一
    // SharedPreferences，每次重组现读，从扩展页改完开关返回即刷新，不写死数字。
    val examplesDefaulted = remember(context) {
        context.getSharedPreferences("qingyu_ui107", android.content.Context.MODE_PRIVATE)
    }.getBoolean("examples_defaulted_off", false)
    val extensionEnabled = remember(state.rewrites, state.scripts, examplesDefaulted) {
        effectiveExtensionEnabledCounts(state, examplesDefaulted)
    }
    val rewriteCounts = state.rewrites.size to extensionEnabled.first
    val scriptCounts = state.scripts.size to extensionEnabled.second
    val pluginArgCount = remember(state.plugins) { state.plugins.sumOf { it.argCount } }
    // UI-21：低频的「扩展与自动化」默认折叠，减少首屏平铺噪声
    var extensionsExpanded by remember { mutableStateOf(false) }
    val hasUpdateBadge = updateState is UpdateUiState.Available || updateState is UpdateUiState.ReadyToInstall
    // UI-107：Root 方案动态识别（仅 Root 模式探测；检测不到为 null）
    val rootFlavor = remember(context, state.runMode) {
        if (state.runMode == RunMode.ROOT) detectRootFlavor(context) else null
    }
    // MAGISK-113：文件/包名探测在 SELinux 下看不到 /data/adb/magisk 会误判回落；
    // Root 模式下再异步经 su 特权检测（checkRoot 内查 /data/adb/{magisk,ksu,ap}），
    // 检测到 Magisk 显示 Magisk，未检测到保留文件/包名结果，再无则回落为 Root。
    val privilegedManager by produceState<String?>(initialValue = null, state.runMode) {
        value = if (state.runMode == RunMode.ROOT) {
            withContext(Dispatchers.IO) {
                RootManager.checkRoot().manager.takeIf { it in setOf("Magisk", "KernelSU", "APatch") }
            }
        } else {
            null
        }
    }
    val rootFlavorDisplay = privilegedManager ?: rootFlavor

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "设置")

        // ------------------------------------------------------------ 顶部身份卡片
        SettingsHeroCard(
            state = state,
            engineVersion = engineVersion,
            remoteState = remoteState,
            onClick = { onOpenRoute("app_icon") },
        )
        Spacer(Modifier.height(12.dp))
        // v0.3.2：未授予通知权限时顶部一键引导（远程 check_update 推更新需要它）
        NotificationPermissionBanner(compact = true, modifier = Modifier.padding(bottom = 12.dp))

        // ------------------------------------------------------------ ① 常用连接（UI-21）
        SectionHeader(title = "常用连接")
        GlassGroup {
            SettingsGroupRow(
                title = "常用网络开关",
                sub = "局域网共享 ${onOff(state.general.allowWifiAccess)} · IPv6 ${onOff(state.options["ipv6"] ?: false)} · 绕过私有地址 ${onOff(state.options["bypass_lan"] ?: false)}",
                icon = Icons.Rounded.PowerSettingsNew,
                iconStart = BadgeSlate.first,
                iconEnd = BadgeSlate.second,
                showChevron = true,
                onClick = { onOpenRoute("network_switches") },
            )
            SettingsGroupRow(
                title = "分应用代理",
                sub = perAppProxySub,
                icon = Icons.Rounded.Apps,
                iconStart = BadgePurple.first,
                iconEnd = BadgePurple.second,
                showChevron = true,
                onClick = { onOpenRoute("per_app") }, // NAV-133：直达新三态 PerAppProxyScreen
            )
            SettingsGroupRow(
                title = "Wi-Fi 自动化",
                sub = "$enabledSsids 条启用 / ${state.ssids.size} 条 Wi-Fi 规则",
                icon = Icons.Rounded.Wifi,
                iconStart = BadgeGreen.first,
                iconEnd = BadgeGreen.second,
                showChevron = true,
                onClick = { onOpenRoute("wifi_auto") },
                showDivider = false,
            )
        }

        // ------------------------------------------------------------ ② 网络与 DNS（UI-21）
        SectionHeader(title = "网络与 DNS")
        GlassGroup {
            SettingsGroupRow(
                title = "通用参数",
                sub = "${Defaults.ipModeLabels[state.general.ipMode] ?: state.general.ipMode} · " +
                    "${Defaults.ifaceLabels[state.general.interfaceMode] ?: state.general.interfaceMode} · 测速 ${state.general.testTimeout}s",
                icon = Icons.Rounded.Tune,
                iconStart = BadgeIndigo.first,
                iconEnd = BadgeIndigo.second,
                showChevron = true,
                onClick = { onOpenRoute("general") },
            )
            SettingsGroupRow(
                title = "DNS 与 Host Map",
                sub = "${if (state.dns.mode == "fake-ip") "Fake-IP" else "Redir-Host"} · $dohCount 个加密上游 · Host Map ${state.hostmap.size} 条",
                icon = Icons.Rounded.Dns,
                iconStart = BadgeTeal.first,
                iconEnd = BadgeTeal.second,
                showChevron = true,
                onClick = { onOpenRoute("dns") },
            )
            SettingsGroupRow(
                title = "Tailscale 组网",
                sub = if (state.tailscale.enabled) {
                    "已启用 · 设备名 ${state.tailscale.hostname.ifBlank { "默认" }}"
                } else "未启用 · 可选的组网出站",
                icon = Icons.Rounded.SafetyCheck,
                iconStart = BadgeTeal.first,
                iconEnd = BadgeTeal.second,
                showChevron = true,
                onClick = { onOpenRoute("tailscale") },
                showDivider = false,
            )
        }

        // ------------------------------------------------------------ ③ 内核与 Root（UI-21）
        SectionHeader(title = "内核与 Root")
        GlassGroup {
            SettingsGroupRow(
                title = "运行模式",
                sub = when {
                    state.runMode != RunMode.ROOT -> "免 Root · VpnService"
                    rootFlavorDisplay != null -> "Root · $rootFlavorDisplay · 直开 TUN"
                    else -> "Root · 直开 TUN"
                },
                icon = Icons.Rounded.Router,
                iconStart = BadgeBlue.first,
                iconEnd = BadgeBlue.second,
                showChevron = true,
                trailing = { ModePill(text = if (state.runMode == RunMode.ROOT) "Root" else "免 Root", isRoot = state.runMode == RunMode.ROOT) },
                onClick = { onOpenRoute("root_mode") },
            )
            SettingsGroupRow(
                title = "内核管理（热更新）",
                sub = if (coreMeta != null) {
                    "当前：热更内核 ${coreMeta!!.versionLabel} · ${if (coreMeta!!.channel == CoreUpdater.CHANNEL_ALPHA) "Alpha" else "Stable"}"
                } else "当前：内置内核 ${MihomoRuntime.BUNDLED_CORE_VERSION} · 检查并更新内核",
                icon = Icons.Rounded.Memory,
                iconStart = BadgeIndigo.first,
                iconEnd = BadgeIndigo.second,
                showChevron = true,
                onClick = { onOpenRoute("core_manage") },
                showDivider = false,
            )
        }

        // ------------------------------------------------------------ ④ 外观与体验
        SectionHeader(title = "外观与体验")
        GlassGroup {
            SettingsGroupRow(
                title = "桌面图标",
                sub = "当前：${AppIconManager.label(state.appIcon)}",
                icon = Icons.Rounded.Wallpaper,
                iconStart = BadgeGold.first,
                iconEnd = BadgeGold.second,
                showChevron = true,
                onClick = { onOpenRoute("app_icon") },
            )
            SettingsGroupRow(
                title = "外观主题",
                sub = "当前：${themeLabel(state.theme)}",
                icon = Icons.Rounded.Palette,
                iconStart = BadgePink.first,
                iconEnd = BadgePink.second,
                showChevron = true,
                onClick = { onOpenRoute("appearance_theme") },
                showDivider = false,
            )
        }

        // ------------------------------------------------------------ ⑤ 扩展与自动化（低频，默认折叠）
        CollapsibleSectionHeader(
            title = "扩展与自动化",
            summary = "Rewrite ${rewriteCounts.second} 条已勾选（规划中）· 脚本 ${scriptCounts.second} 个已勾选（规划中）· 插件 · 快捷指令与深链",
            expanded = extensionsExpanded,
            onToggle = { extensionsExpanded = !extensionsExpanded },
        )
        AnimatedVisibility(visible = extensionsExpanded, enter = expandVertically(), exit = shrinkVertically()) {
            GlassGroup {
                SettingsGroupRow(
                    title = "Rewrite 复写",
                    sub = "${rewriteCounts.first} 条 · ${rewriteCounts.second} 条已勾选（规划中）",
                    icon = Icons.Rounded.SwapHoriz,
                    iconStart = BadgeBlue.first,
                    iconEnd = BadgeBlue.second,
                    showChevron = true,
                    onClick = { onOpenRoute("extensions") },
                )
                SettingsGroupRow(
                    title = "脚本管理",
                    sub = "${scriptCounts.first} 个 · ${scriptCounts.second} 个已勾选（规划中）",
                    icon = Icons.Rounded.Code,
                    iconStart = BadgeIndigo.first,
                    iconEnd = BadgeIndigo.second,
                    showChevron = true,
                    onClick = { onOpenRoute("extensions") },
                )
                SettingsGroupRow(
                    title = "插件管理（.lpx）",
                    sub = "${state.plugins.size} 个 · $pluginArgCount 个参数",
                    icon = Icons.Rounded.Extension,
                    iconStart = BadgePink.first,
                    iconEnd = BadgePink.second,
                    showChevron = true,
                    onClick = { onOpenRoute("extensions") },
                )
                SettingsGroupRow(
                    title = "快捷指令与深链",
                    sub = "qingyu://on · off · mode · import",
                    icon = Icons.Rounded.Bolt,
                    iconStart = BadgeOrange.first,
                    iconEnd = BadgeOrange.second,
                    showChevron = true,
                    onClick = { onOpenRoute("extensions") },
                    showDivider = false,
                )
            }
        }

        // ------------------------------------------------------------ ⑥ 远程与诊断
        SectionHeader(title = "远程与诊断")
        GlassGroup {
            SettingsGroupRow(
                title = "AI / MCP 远程连接",
                sub = remoteSubtitle(state, remoteState),
                icon = Icons.Rounded.Cloud,
                iconStart = BadgeGreen.first,
                iconEnd = BadgeGreen.second,
                showChevron = true,
                // MCP-68：已安装 ≠ 在线，守护存活状态在远程连接页探测显示，这里只标安装事实
                trailing = if (state.remoteDaemonInstalled) {
                    { Tag(text = "守护已安装", kind = "ok") }
                } else null,
                onClick = { onOpenRoute("remote_control") },
            )
            SettingsGroupRow(
                title = "AI / MCP",
                // enabled 只是 MCP 授权配置开关，与顶栏「应用远程」是两回事，副标题标明主体防同屏矛盾。
                sub = if (state.mcp.enabled) {
                    "MCP 授权配置已开启 · 端口 ${state.mcp.port} · 授权 Key ${if (state.mcp.authKey.isBlank()) "未生成" else "已生成"}"
                } else "MCP 授权未开启（默认）· 功能权限 / 敏感权限 / 授权 Key / 客户端接入示例",
                icon = Icons.Rounded.SmartToy,
                iconStart = BadgeCyan.first,
                iconEnd = BadgeCyan.second,
                showChevron = true,
                onClick = { onOpenRoute("ai_mcp") },
            )
            SettingsGroupRow(
                title = "诊断日志",
                sub = "连接、测速与配置操作记录",
                icon = Icons.Rounded.BugReport,
                iconStart = BadgeSlate.first,
                iconEnd = BadgeSlate.second,
                showChevron = true,
                trailing = { Text(text = "$logCount 条", color = c.text3, fontSize = 12.5.sp) },
                onClick = { onOpenRoute("diag_log") },
                showDivider = false,
            )
        }

        // ------------------------------------------------------------ ⑦ 关于与更新
        SectionHeader(title = "关于与更新")
        GlassGroup {
            SettingsGroupRow(
                title = "软件更新",
                sub = updateSubtitle(updateState),
                icon = Icons.Rounded.CloudDownload,
                iconStart = BadgeBlue.first,
                iconEnd = BadgeBlue.second,
                showChevron = true,
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (hasUpdateBadge) {
                            Box(Modifier.size(7.dp).background(c.bad, CircleShape))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(text = "v${Defaults.APP_VERSION}", color = c.text3, fontSize = 12.5.sp)
                    }
                },
                onClick = { onOpenRoute("software_update") },
            )
            SettingsGroupRow(
                title = "数据与重置",
                sub = "重置示例配置（危险操作）",
                icon = Icons.Rounded.DeleteSweep,
                iconStart = BadgeRed.first,
                iconEnd = BadgeRed.second,
                showChevron = true,
                onClick = { onOpenRoute("data_reset") },
                showDivider = false,
            )
        }

        InfoNote("轻羽 ${Defaults.APP_VERSION}")
    }

}


/**
 * UI-21：可折叠分组头（低频分组默认收起，点按展开/收起）。
 * 与 [SectionHeader] 同高同字号，右侧显示摘要与展开指示，减少同屏平铺噪声。
 */
@Composable
private fun CollapsibleSectionHeader(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val c = LocalQyColors.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "sectionChevron",
    )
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
            text = if (expanded) "收起" else "展开",
            color = c.accent,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = if (expanded) "收起" else "展开",
            tint = c.accent,
            modifier = Modifier
                .size(20.dp)
                .rotate(chevronRotation),
        )
    }
}

@Composable
private fun SettingsHeroCard(
    state: AppState,
    engineVersion: String,
    remoteState: RemoteRuntime.State,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    val previews = remember {
        mapOf(
            "dark" to R.drawable.ic_preview_dark,
            "light" to R.drawable.ic_preview_light,
            "glass" to R.drawable.ic_preview_glass,
            "gold" to R.drawable.ic_preview_gold,
        )
    }
    val shape = RoundedCornerShape(24.dp)
    val thumbShape = RoundedCornerShape(14.dp)
    val isRoot = state.runMode == RunMode.ROOT
    val remoteOnline = state.remoteEnabled && RemoteRuntime.isConfigured(state) && remoteState.online
    // v0.3.2：以二进制 GET /version 自报为准；未运行时才展示内置构建资产标签
    val coreVersionText = RuntimeGuardrails.versionDisplay(engineVersion, MihomoRuntime.BUNDLED_CORE_VERSION)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(0.5.dp, c.glassBorder, shape)
            .clickable { onClick() }
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(id = previews[state.appIcon] ?: R.drawable.ic_preview_dark),
                contentDescription = "当前桌面图标",
                modifier = Modifier
                    .size(58.dp)
                    .shadow(8.dp, thumbShape)
                    .clip(thumbShape)
                    .border(0.5.dp, c.glassBorder, thumbShape),
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "轻羽", color = c.text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .background(c.surface3, RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = Defaults.APP_VERSION,
                            color = c.text2,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "内核 $coreVersionText",
                    color = c.text2,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(text = "›", color = c.text3, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            HeroPill(
                text = if (isRoot) "Root 模式" else "免 Root 模式",
                accent = !isRoot,
            )
            // MCP-68：顶栏只报「应用远程」（remoteEnabled + 心跳），与守护存活、MCP 授权开关分开标主体
            HeroPill(
                text = when {
                    remoteOnline -> "应用远程已开启 · 在线"
                    state.remoteEnabled && !RemoteRuntime.isConfigured(state) -> "应用远程已开启 · 未配置"
                    state.remoteEnabled -> "应用远程已开启 · 连接中"
                    else -> "应用远程未开启"
                },
                dot = true,
                ok = remoteOnline,
            )
            if (state.remoteDaemonInstalled) {
                HeroPill(text = "守护已安装")
            }
        }
    }
}

@Composable
private fun HeroPill(
    text: String,
    dot: Boolean = false,
    ok: Boolean = false,
    accent: Boolean = false,
) {
    val c = LocalQyColors.current
    val bg = when {
        ok -> c.okSoft
        accent -> c.accentSoft
        else -> c.surface3
    }
    val fg = when {
        ok -> c.ok
        accent -> c.accent
        else -> c.text2
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) {
            Box(Modifier.size(6.dp).background(if (ok) c.ok else c.text3, CircleShape))
            Spacer(Modifier.width(5.dp))
        }
        Text(text = text, color = fg, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

internal fun remoteSubtitle(state: AppState, rs: RemoteRuntime.State): String = when {
    !state.remoteEnabled -> "应用远程已关闭（默认）· 需自行填写中继与 Token"
    !RemoteRuntime.isConfigured(state) -> "应用远程已开启 · 未配置，请填写 Relay URL 与 Device Token"
    else -> "应用远程已开启 · ${RemoteRuntime.statusLabel(state, rs)}"
}

internal fun updateSubtitle(state: UpdateUiState): String = when (state) {
    is UpdateUiState.Idle -> "v${Defaults.APP_VERSION} · 点一下立即检查"
    is UpdateUiState.Checking -> "检查中…"
    is UpdateUiState.UpToDate -> "已是最新版本"
    is UpdateUiState.Available -> "发现新版 ${cc.tanin.qingyu.core.net.UpdateManager.versionLabel(state.release.tag_name)}"
    is UpdateUiState.Downloading -> if (state.statusText.isNotBlank()) "${state.statusText} ${(state.progress * 100).toInt()}%" else "下载中 ${(state.progress * 100).toInt()}%"
    is UpdateUiState.ReadyToInstall -> "更新包已就绪，点一下安装"
    is UpdateUiState.InstallingRoot -> "Root 静默安装中…"
    is UpdateUiState.Error -> "检查失败：${state.message}"
}

/**
 * 桌面图标选择器（v0.2.2：2×2 大缩略图网格 + 勾选 + activity-alias 备注）。
 * 设置主页顶部卡片与「桌面图标」子页共用。
 */
@Composable
internal fun AppIconPicker(selected: String, onSelect: (String) -> Unit) {
    val c = LocalQyColors.current
    val previews = remember {
        mapOf(
            "dark" to R.drawable.ic_preview_dark,
            "light" to R.drawable.ic_preview_light,
            "glass" to R.drawable.ic_preview_glass,
            "gold" to R.drawable.ic_preview_gold,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppIconManager.OPTIONS.chunked(2).forEach { rowItems ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                rowItems.forEach { opt ->
                    val active = opt.key == selected
                    val shape = RoundedCornerShape(18.dp)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(shape)
                            .background(if (active) c.accentSoft else c.surface)
                            .border(1.dp, if (active) c.accent else c.glassBorder, shape)
                            .clickable { onSelect(opt.key) }
                            .padding(vertical = 14.dp, horizontal = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box {
                            Image(
                                painter = painterResource(id = previews[opt.key] ?: R.drawable.ic_preview_dark),
                                contentDescription = opt.label,
                                modifier = Modifier
                                    .size(96.dp)
                                    .clip(RoundedCornerShape(22.dp)),
                            )
                            if (active) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(24.dp)
                                        .background(c.accent, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(text = "✓", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = opt.label,
                            color = if (active) c.accent else c.text,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                            maxLines = 1,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = opt.alias,
                            color = c.text3,
                            fontSize = 10.sp,
                            maxLines = 1,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    InfoNote("4 套桌面图标（冰蓝暗夜 / 纯白浅昼 / 液态玻璃 / 曜石香槟金）通过 activity-alias 切换，同一时刻只保留一个桌面入口；切换后桌面图标可能需要几秒刷新，部分桌面需返回桌面或重启桌面才会更新。")
}
