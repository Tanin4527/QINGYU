package cc.tanin.qingyu.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.model.SsidRule
import cc.tanin.qingyu.core.model.SsidTrigger
import cc.tanin.qingyu.core.model.UpdateChannel
import cc.tanin.qingyu.core.net.GithubRelease
import cc.tanin.qingyu.core.net.LocalProxy
import cc.tanin.qingyu.core.net.MirrorProbeResult
import cc.tanin.qingyu.core.net.SpeedFormat
import cc.tanin.qingyu.core.net.UpdateManager
import cc.tanin.qingyu.core.net.UpdateMirrors
import cc.tanin.qingyu.ui.MirrorProbeState
import cc.tanin.qingyu.ui.UpdateUiState
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.NotificationPermissionBanner
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyProgress
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.components.SettingsGroupRow
import cc.tanin.qingyu.ui.components.StatusPill
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import cc.tanin.qingyu.ui.theme.QyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

// UI-158：图标徽章渐变不再写死硬编码色值，统一由 QyColors 动态令牌派生
// （深浅色与用户自定义色盘下均跟随主题；图标前景由 SettingIconBadge 按 onAccentFor 自动对比）。
// 语义映射：蓝=accent、靛=accent 向 text 压暗、紫=accent 与 bad 混色、绿=ok、
// 灰=text3→text2、青=accent2、橙=warn、红=bad。起点为令牌向 surface 提亮的同色系浅色。
private fun subBadge(c: QyColors, end: Color): Pair<Color, Color> = lerp(end, c.surface, 0.35f) to end
private fun subBadgeBlue(c: QyColors) = subBadge(c, c.accent)
private fun subBadgeIndigo(c: QyColors) = subBadge(c, lerp(c.accent, c.text, 0.25f))
private fun subBadgePurple(c: QyColors) = subBadge(c, lerp(c.accent, c.bad, 0.45f))
private fun subBadgeGreen(c: QyColors) = subBadge(c, c.ok)
private fun subBadgeSlate(c: QyColors) = c.text3 to c.text2
private fun subBadgeTeal(c: QyColors) = subBadge(c, c.accent2)
private fun subBadgeOrange(c: QyColors) = subBadge(c, c.warn)
private fun subBadgeRed(c: QyColors) = subBadge(c, c.bad)

/**
 * UI-164：老子页本地液态玻璃胶囊按钮。QyButton 主按钮为 accent 实底满宽
 * （Glass.kt 不在本单 filesTouched），故在本文件内以半透明 accent 渐变 +
 * 描边 + 胶囊圆角替代生硬大蓝实底，透出全局 QyGlassBackdrop 光晕；
 * 次级为半透明 surface 玻璃。字重 SemiBold、留白与主按钮统一。
 */
@Composable
private fun SettingsGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                when {
                    !enabled -> Brush.horizontalGradient(
                        listOf(c.surface3.copy(alpha = 0.55f), c.surface3.copy(alpha = 0.4f)),
                    )
                    primary -> Brush.horizontalGradient(
                        listOf(c.accent.copy(alpha = 0.26f), c.accent2.copy(alpha = 0.16f)),
                    )
                    else -> Brush.horizontalGradient(
                        listOf(
                            c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.55f)),
                            c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.4f)),
                        ),
                    )
                },
            )
            .border(
                width = 0.8.dp,
                color = when {
                    !enabled -> c.line
                    primary -> c.accent.copy(alpha = 0.55f)
                    else -> if (c.isDark) c.glassBorder else c.line
                },
                shape = shape,
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 13.dp, horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> c.text3
                else -> c.accent
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

private val ThemeOptions = listOf("auto", "light", "dark")
private val ThemeLabels = listOf("跟随系统", "浅色", "深色")
private val ThemeSubs = listOf("根据系统深浅色自动切换", "始终使用浅色界面", "始终使用深色界面（OLED 纯黑底）")

private val WifiModeOptions = listOf("自动分流", "全局代理", "全局直连")
private val WifiModeKeys = listOf("rule", "global", "direct")
private val WifiDialogModes = listOf("direct", "rule", "global")

// ---------------------------------------------------------------------------------------------
// 桌面图标（app_icon）
// ---------------------------------------------------------------------------------------------

@Composable
fun AppIconScreen(
    selected: String,
    onBack: () -> Unit,
    onSetAppIcon: (String) -> Unit,
) {
    val c = LocalQyColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "桌面图标", onBack = onBack)
        SectionHeader(title = "选择桌面图标")
        AppIconPicker(selected = selected, onSelect = onSetAppIcon)
    }
}

// ---------------------------------------------------------------------------------------------
// 外观主题（appearance_theme）
// ---------------------------------------------------------------------------------------------

@Composable
fun AppearanceThemeScreen(
    theme: String,
    onBack: () -> Unit,
    onSetTheme: (String) -> Unit,
    tabOrder: List<String> = Defaults.TAB_ROUTES,
    onMoveTab: (String, Int) -> Unit = { _, _ -> },
    hapticsEnabled: Boolean = true,
    onSetHapticsEnabled: (Boolean) -> Unit = {},
) {
    val known = Defaults.TAB_ROUTES.filter { it != "settings" }
    val ordered = tabOrder.filter { it in known }.distinct().let { seen -> seen + known.filter { it !in seen } } + "settings"
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val systemHaptic = LocalHapticFeedback.current
    val icons = listOf(Icons.Rounded.BrightnessAuto, Icons.Rounded.LightMode, Icons.Rounded.DarkMode)
    val badges = listOf(subBadgeIndigo(c), subBadgeOrange(c), subBadgeSlate(c))
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "外观主题", onBack = onBack)
        SectionHeader(title = "深浅色模式")
        GlassGroup {
            ThemeOptions.forEachIndexed { index, key ->
                val active = theme == key || (index == 0 && theme !in ThemeOptions)
                SettingsGroupRow(
                    title = ThemeLabels[index],
                    sub = ThemeSubs[index],
                    icon = icons[index],
                    iconStart = badges[index].first,
                    iconEnd = badges[index].second,
                    titleColor = if (active) c.accent else c.text,
                    showDivider = index < ThemeOptions.lastIndex,
                    trailing = if (active) {
                        { Icon(imageVector = Icons.Rounded.Check, contentDescription = "已选", tint = c.accent, modifier = Modifier.width(20.dp).height(20.dp)) }
                    } else null,
                    onClick = {
                        haptics.tick()
                        onSetTheme(key)
                    },
                )
            }
        }
        InfoNote("主题即时生效：跟随系统会随系统深浅色自动切换；深色主题使用 OLED 纯黑底，浅色主题为 iOS 27 液态玻璃浅色卡片。")

        // ---- v0.3.3：全局触感震动反馈开关（持久化到 AppState.hapticsEnabled）
        SectionHeader(title = "触感反馈")
        GlassGroup {
            SettingsGroupRow(
                title = "触感震动反馈",
                sub = if (hapticsEnabled) {
                    "已开启 · 电源键、策略切换、测速、规则长按、底部 Tab 与下拉刷新都会轻微震动"
                } else {
                    "已关闭 · 全局触感已静默，打开后立即恢复"
                },
                icon = Icons.Rounded.Vibration,
                iconStart = subBadgeTeal(c).first,
                iconEnd = subBadgeTeal(c).second,
                showDivider = false,
                trailing = {
                    QySwitch(
                        checked = hapticsEnabled,
                        onCheckedChange = { enabled ->
                            onSetHapticsEnabled(enabled)
                            if (enabled) {
                                // 开启瞬间全局开关刚打开，直接给一次确认触感（系统禁用震动时安全忽略）
                                runCatching { systemHaptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                            }
                        },
                    )
                },
            )
        }
        InfoNote("关闭后立即生效：仪表盘电源键连接 / 断开、策略页成员选择与全部测速、规则长按菜单 / 启用禁用 / 删除确认、底部 Tab 切换、下拉刷新阈值吸附、诊断日志复制等都不再震动；本开关随配置持久保存，重置配置后恢复为默认开启。")

        // ---- v0.3.0：底部导航顺序（可自定义；设置固定最后，防止把自己锁在外面）
        SectionHeader(title = "底部导航顺序")
        GlassGroup {
            ordered.forEachIndexed { idx, route ->
                val isSettings = route == "settings"
                val reorderable = ordered.filter { it != "settings" }
                val pos = reorderable.indexOf(route)
                SettingsGroupRow(
                    title = Defaults.TAB_LABELS[route] ?: route,
                    sub = if (isSettings) "固定显示在最后（不可移动）" else "第 ${pos + 1} 个 Tab",
                    showDivider = idx < ordered.lastIndex,
                    trailing = if (isSettings) {
                        { Tag(text = "固定", kind = "muted") }
                    } else {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TabMoveButton(up = true, enabled = pos > 0) { onMoveTab(route, -1) }
                                Spacer(Modifier.width(6.dp))
                                TabMoveButton(up = false, enabled = pos < reorderable.lastIndex) { onMoveTab(route, 1) }
                            }
                        }
                    },
                )
            }
        }
        InfoNote("底部 5 个 Tab（仪表盘 / 策略 / 规则 / 节点 / 设置）可点上下箭头调整顺序；「设置」始终保留在最后，避免隐藏后无法再进入设置。")
    }
}

// ---------------------------------------------------------------------------------------------
// 常用网络开关（network_switches）
// ---------------------------------------------------------------------------------------------

@Composable
fun NetworkSwitchesScreen(
    state: AppState,
    onBack: () -> Unit,
    onToggleOption: (String) -> Unit,
    // SEC-42：局域网共享鉴权（开关 / 账号 / 密码）回写 GeneralConfig；
    // 由 QingyuNavHost 接线到 QingyuViewModel.setWifiAuth 持久化。
    onSetWifiAuth: (enabled: Boolean, user: String, pass: String) -> Unit = { _, _, _ -> },
) {
    val c = LocalQyColors.current
    // COPY-67：显示实际配置端口（通用设置 wifiHttpPort，次选 wifiSocks5Port），
    // 不用运行时变量 MihomoRuntime.MIXED_PORT 的过期默认值（未连接时仍为默认端口）。
    val configuredPort = state.general.wifiHttpPort.takeIf { it in 1..65535 }
        ?: state.general.wifiSocks5Port.takeIf { it in 1..65535 }
        ?: MihomoRuntime.DEFAULT_MIXED_PORT
    var wifiAuthEnabled by remember { mutableStateOf(state.general.wifiAuthEnabled) }
    var wifiAuthUser by remember { mutableStateOf(state.general.wifiAuthUser) }
    var wifiAuthPass by remember { mutableStateOf(state.general.wifiAuthPass) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "常用网络开关", onBack = onBack)
        SectionHeader(title = "网络开关")
        GlassGroup {
            SettingsGroupRow(
                title = "局域网共享",
                sub = "允许同 Wi-Fi 设备走本机代理（allow-lan · 配置端口 $configuredPort）",
                icon = Icons.Rounded.Wifi,
                iconStart = subBadgeGreen(c).first,
                iconEnd = subBadgeGreen(c).second,
                trailing = { QySwitch(checked = state.general.allowWifiAccess, onCheckedChange = { onToggleOption("lan") }) },
            )
            if (state.general.allowWifiAccess) {
                SettingsGroupRow(
                    title = "局域网代理鉴权",
                    sub = when {
                        wifiAuthEnabled && wifiAuthUser.isNotBlank() && wifiAuthPass.isNotBlank() ->
                            "已开启 · 同 Wi-Fi 设备需输入账号密码才能使用本机代理"
                        wifiAuthEnabled ->
                            "已开启但账号或密码为空 · 未生效，同 Wi-Fi 设备仍可直接使用本机代理"
                        else ->
                            "未开启 · 同 Wi-Fi 设备可直接使用本机代理，无需账号密码"
                    },
                    icon = Icons.Rounded.Lan,
                    iconStart = subBadgeOrange(c).first,
                    iconEnd = subBadgeOrange(c).second,
                    trailing = {
                        QySwitch(
                            checked = wifiAuthEnabled,
                            onCheckedChange = { enabled ->
                                wifiAuthEnabled = enabled
                                onSetWifiAuth(enabled, wifiAuthUser, wifiAuthPass)
                            },
                        )
                    },
                )
                if (wifiAuthEnabled) {
                    Column(modifier = Modifier.animateContentSize().padding(horizontal = 15.dp, vertical = 10.dp)) {
                        QyField(
                            value = wifiAuthUser,
                            onValueChange = { user ->
                                wifiAuthUser = user
                                onSetWifiAuth(wifiAuthEnabled, user, wifiAuthPass)
                            },
                            label = "鉴权账号（不能含冒号）",
                            placeholder = "qingyu",
                        )
                        Spacer(Modifier.height(10.dp))
                        QyField(
                            value = wifiAuthPass,
                            onValueChange = { pass ->
                                wifiAuthPass = pass
                                onSetWifiAuth(wifiAuthEnabled, wifiAuthUser, pass)
                            },
                            label = "鉴权密码",
                            placeholder = "设置一个只有你知道的密码",
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                }
            }
            SettingsGroupRow(
                title = "IPv6 路由",
                sub = "接管 IPv6 流量，防止 IPv6 绕过代理泄漏",
                icon = Icons.Rounded.Public,
                iconStart = subBadgeBlue(c).first,
                iconEnd = subBadgeBlue(c).second,
                trailing = { QySwitch(checked = state.options["ipv6"] ?: false, onCheckedChange = { onToggleOption("ipv6") }) },
            )
            SettingsGroupRow(
                title = "绕过私有地址",
                sub = "内网路由器与 NAS 默认直连（写入 bypass-tun / route-exclude-address）",
                icon = Icons.Rounded.Lan,
                iconStart = subBadgePurple(c).first,
                iconEnd = subBadgePurple(c).second,
                showDivider = false,
                trailing = { QySwitch(checked = state.options["bypass_lan"] ?: false, onCheckedChange = { onToggleOption("bypass_lan") }) },
            )
        }
        // UI-91：运行模式动态显示实际状态，不写死某一 Root 方案名
        InfoNote(
            if (state.runMode == RunMode.ROOT) {
                "当前运行模式：Root（直开 TUN）。切换运行模式请到设置页的「运行模式」。"
            } else {
                "当前运行模式：免 Root（本机代理端口）。切换运行模式请到设置页的「运行模式」。"
            },
        )
        InfoNote(
            when {
                !state.general.allowWifiAccess ->
                    "局域网共享未开启：本机代理配置端口 127.0.0.1:$configuredPort（通用设置的 HTTP/mixed 配置端口；双端口拆分时 SOCKS5 为通用设置的 SOCKS5 端口）只对本机开放。开启后同 Wi-Fi 设备可走本机代理；绕过私有地址会把内网网段写入 bypass-tun（Root 模式同时写入 tun.route-exclude-address）。修改后在仪表盘重新连接内核生效。"
                wifiAuthEnabled && wifiAuthUser.isNotBlank() && wifiAuthPass.isNotBlank() ->
                    "安全提示：局域网共享已开启且鉴权已设置，同 Wi-Fi 设备需输入账号密码才能使用本机代理（配置端口 $configuredPort）。密码只保存在本机配置里，不会写进日志；请勿与重要账号共用同一密码。修改后在仪表盘重新连接内核生效。"
                else ->
                    "安全风险：局域网共享已开启但未开启鉴权（或账号密码未填齐），同一 Wi-Fi 下的任何设备都可直接使用本机代理（配置端口 $configuredPort），无需账号密码。在公共 / 合租 Wi-Fi 下尤其危险，建议开启上方「局域网代理鉴权」并设置密码，或关闭局域网共享。修改后在仪表盘重新连接内核生效。"
            },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// 分应用代理（per_app）
// ---------------------------------------------------------------------------------------------

@Composable
fun PerAppScreen(
    state: AppState,
    onBack: () -> Unit,
    onToggleAppBypass: (String) -> Unit,
) {
    val c = LocalQyColors.current
    val rows = Defaults.sampleApps
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "分应用代理", onBack = onBack)
        SectionHeader(title = "绕过走直连的应用")
        GlassGroup {
            rows.forEachIndexed { index, app ->
                val label = app.second
                val pkg = if (label.contains(" (")) label.substringAfter(" (").trimEnd(')') else ""
                SettingsGroupRow(
                    title = label.substringBefore(" ("),
                    sub = pkg.ifBlank { app.first },
                    icon = Icons.Rounded.Apps,
                    iconStart = subBadgePurple(c).first,
                    iconEnd = subBadgePurple(c).second,
                    showDivider = index < rows.lastIndex,
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Tag(text = "示例 / 规划中", kind = "warn")
                            Spacer(Modifier.width(8.dp))
                            QySwitch(
                                checked = state.appBypass[app.first] ?: app.third,
                                onCheckedChange = { onToggleAppBypass(app.first) },
                            )
                        }
                    },
                )
            }
        }
        InfoNote("开启后该应用走直连（免 Root 模式按 UID 在 VpnService 的 addDisallowedApplication 中排除）。当前为示例应用清单，修改后重新连接生效。")
    }
}

// ---------------------------------------------------------------------------------------------
// Wi-Fi 自动化（wifi_auto）
// ---------------------------------------------------------------------------------------------

@Composable
fun WifiAutoScreen(
    state: AppState,
    onBack: () -> Unit,
    onSetSsidTrigger: (SsidTrigger) -> Unit,
    onAddSsid: (String, String) -> Unit,
    onToggleSsid: (String) -> Unit,
    onDeleteSsid: (String) -> Unit,
) {
    val c = LocalQyColors.current
    var showAddSsid by remember { mutableStateOf(false) }
    var pendingDeleteSsid by remember { mutableStateOf<SsidRule?>(null) }
    val enabledCount = remember(state.ssids) { state.ssids.count { it.on } }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            QyTopBar(title = "Wi-Fi 自动化", onBack = onBack)
        }
        item(key = "ssid_header", contentType = "header") {
            SectionHeader(
                title = "Wi-Fi SSID 规则 · $enabledCount 条启用 / ${state.ssids.size} 条",
                actionText = "+ Wi-Fi 规则",
                onAction = { showAddSsid = true },
            )
        }
        item(key = "ssid_defaults", contentType = "form") {
            GlassGroup {
                Column(modifier = Modifier.padding(14.dp)) {
                    WifiPickerRow(
                        label = "默认网络（default）",
                        options = WifiModeOptions,
                        keys = WifiModeKeys,
                        selected = state.ssidTrigger.default,
                        onSelect = { onSetSsidTrigger(state.ssidTrigger.copy(default = it)) },
                    )
                    Spacer(Modifier.height(12.dp))
                    WifiPickerRow(
                        label = "蜂窝网络（cellular）",
                        options = WifiModeOptions,
                        keys = WifiModeKeys,
                        selected = state.ssidTrigger.cellular,
                        onSelect = { onSetSsidTrigger(state.ssidTrigger.copy(cellular = it)) },
                    )
                }
            }
        }
        if (state.ssids.isEmpty()) {
            item(key = "ssid_empty", contentType = "form") {
                Column {
                    Spacer(Modifier.height(10.dp))
                    GlassGroup { EmptyState("暂无 Wi-Fi 规则，点「+ Wi-Fi 规则」添加") }
                }
            }
        } else {
            item(key = "ssid_gap", contentType = "spacer") { Spacer(Modifier.height(10.dp)) }
            itemsIndexed(
                items = state.ssids,
                key = { _, rule -> "ssid_${rule.id}" },
                contentType = { _, _ -> "ssid" },
            ) { index, rule ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassGroupItem(index, state.ssids.size, c),
                ) {
                    WifiSsidRow(rule = rule, onToggle = { onToggleSsid(rule.id) }, onDelete = { pendingDeleteSsid = rule })
                }
            }
        }
        item(key = "note", contentType = "footer") {
            Column {
                Spacer(Modifier.height(6.dp))
                InfoNote("按当前 Wi-Fi SSID 切换分流模式由 App 侧用 ConnectivityManager / WifiManager 实现（真机阶段接入）。停用的 Wi-Fi 规则不会写入 ssid-trigger。")
            }
        }
    }

    pendingDeleteSsid?.let { rule ->
        ConfirmDialog(
            title = "删除 Wi-Fi 规则",
            message = "确定删除「${rule.ssid}」？删除后将无法恢复。",
            confirmText = "删除",
            onConfirm = { onDeleteSsid(rule.id) },
            onDismiss = { pendingDeleteSsid = null },
        )
    }

    if (showAddSsid) {
        WifiAddSsidDialog(
            onDismiss = { showAddSsid = false },
            onConfirm = { ssid, mode ->
                onAddSsid(ssid, mode)
                showAddSsid = false
            },
        )
    }
}

@Composable
private fun WifiSsidRow(rule: SsidRule, onToggle: () -> Unit, onDelete: () -> Unit) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 15.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = rule.ssid,
                    color = c.text,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                // UI-158：仅内置种子规则标「示例」，用户自建规则不再误带占位徽标
                if (rule.id in setOf("ss_home", "ss_office")) {
                    Spacer(Modifier.width(6.dp))
                    Tag(text = "示例", kind = "warn")
                }
            }
            Text(
                text = "切到 · ${Defaults.modeLabels[rule.mode] ?: rule.mode}",
                color = c.text2,
                fontSize = 12.sp,
            )
        }
        if (!rule.on) {
            Tag(text = "停用", kind = "muted")
        }
        QySwitch(checked = rule.on, onCheckedChange = { onToggle() })
        // UI-91：开关与删除 × 区隔 ≥16dp，避免误触危险操作（删除另有确认弹窗）
        Spacer(Modifier.width(16.dp))
        Text(
            text = "✕",
            color = c.bad,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onDelete() }
                .padding(horizontal = 8.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun WifiPickerRow(
    label: String,
    options: List<String>,
    keys: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, color = c.text2, fontSize = 12.5.sp)
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEachIndexed { i, opt ->
                PillChip(text = opt, selected = selected == keys[i], onClick = { onSelect(keys[i]) })
            }
        }
    }
}

@Composable
private fun WifiAddSsidDialog(onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    val c = LocalQyColors.current
    var ssid by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("direct") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface.copy(alpha = 0.96f),
        titleContentColor = c.text,
        title = { Text(text = "添加 Wi-Fi 规则", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                QyField(value = ssid, onValueChange = { ssid = it }, label = "Wi-Fi SSID 名称", placeholder = "如：Home_5G")
                Spacer(Modifier.height(10.dp))
                Text(text = "切到模式", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WifiDialogModes.forEach { m ->
                        PillChip(text = Defaults.modeLabels[m] ?: m, selected = mode == m, onClick = { mode = m })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(ssid, mode) }) {
                Text(text = "添加", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

// ---------------------------------------------------------------------------------------------
// 软件更新（software_update）
// ---------------------------------------------------------------------------------------------

@Composable
fun SoftwareUpdateScreen(
    state: AppState,
    updateState: UpdateUiState,
    mirrorProbe: MirrorProbeState,
    onBack: () -> Unit,
    onCheckUpdate: () -> Unit,
    onToggleAutoCheck: (Boolean) -> Unit,
    onDownloadUpdate: (GithubRelease) -> Unit,
    onInstallUpdate: (Boolean) -> Unit,
    onDismissUpdate: () -> Unit,
    onDiscardUpdate: () -> Unit,
    onSetUpdateChannel: (UpdateChannel) -> Unit = {},
    onSelectMirror: (String) -> Unit = {},
    onSetCustomMirrorUrl: (String) -> Unit = {},
    onProbeMirrors: () -> Unit = {},
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val busy = updateState is UpdateUiState.Checking || updateState is UpdateUiState.Downloading || updateState is UpdateUiState.InstallingRoot
    // v0.3.6：本机代理 127.0.0.1:<MihomoRuntime.MIXED_PORT>（HTTP/mixed 实际端口）是否在线（IO 线程探测，不阻塞主线程）
    var proxyOnline by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(state.updateChannel, mirrorProbe.probing) {
        proxyOnline = withContext(Dispatchers.IO) { LocalProxy.isListening() }
    }
    val customNormalized = remember(state.customMirrorUrl) { UpdateMirrors.normalizePrefix(state.customMirrorUrl) }
    val customMirror = remember(state.customMirrorUrl) { UpdateMirrors.customMirror(state.customMirrorUrl) }
    val showMirrors = state.updateChannel == UpdateChannel.AUTO || state.updateChannel == UpdateChannel.MIRROR

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "软件更新", onBack = onBack)

        // v0.3.2：Android 13+ 未授予通知权限时，一键开启（否则远程 check_update 推更新无法弹通知）
        NotificationPermissionBanner(modifier = Modifier.padding(bottom = 10.dp))

        GlassGroup {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = if (UpdateManager.isBetaChannel()) "轻羽 Beta" else "轻羽", color = c.text2, fontSize = 12.5.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (UpdateManager.isBetaChannel()) UpdateManager.currentBetaPreviewTag() else "v${Defaults.APP_VERSION}",
                            color = c.text,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    StatusPill(text = updateStatusLabel(updateState), active = updateState is UpdateUiState.UpToDate)
                }
                if (UpdateManager.isBetaChannel()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "预览版通道 · 当前 ${UpdateManager.currentBetaPreviewTag()}",
                        color = c.accent,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(text = updateSubtitle(updateState), color = c.text2, fontSize = 13.sp, lineHeight = 18.sp)
                Spacer(Modifier.height(14.dp))
                SettingsGlassButton(
                    text = when (updateState) {
                        is UpdateUiState.Checking -> "正在检查…"
                        is UpdateUiState.Downloading -> "正在下载 ${(updateState.progress * 100).toInt()}%"
                        is UpdateUiState.InstallingRoot -> "Root 静默安装中…"
                        else -> "检查更新"
                    },
                    onClick = onCheckUpdate,
                    primary = false,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // ---- v0.3.6：下载通道（自动 / 本机代理 / 镜像加速 / 直连）----
        if (UpdateManager.isBetaChannel()) {
            InfoNote("预览版通道：当前内置 ${UpdateManager.currentBetaPreviewTag()}；只检查 GitHub Pre-release 里的 v0.4.0-preview.uiN 并取最新一条，不会拉取正式版 releases/latest。远端 uiN 严格大于当前版本时才提示更新，否则显示「已是最新预览版」。")
        }
        SectionHeader(title = "下载通道")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                SegmentedToggle(
                    options = UpdateChannel.OPTIONS.map { it.label },
                    selectedIndex = UpdateChannel.OPTIONS.indexOf(state.updateChannel).coerceAtLeast(0),
                    onSelect = { idx ->
                        haptics.tick()
                        onSetUpdateChannel(UpdateChannel.OPTIONS[idx])
                    },
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = channelHintText(state.updateChannel, proxyOnline),
                    color = c.text2,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(
                                when (proxyOnline) {
                                    true -> c.ok
                                    false -> c.bad
                                    null -> c.text3
                                },
                                CircleShape,
                            ),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "本机代理 127.0.0.1:${MihomoRuntime.MIXED_PORT} · " + when (proxyOnline) {
                            true -> "在线"
                            false -> "未运行"
                            null -> "检测中…"
                        },
                        color = c.text3,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        if (showMirrors) {
            Column(modifier = Modifier.animateContentSize()) {
            SectionHeader(
                title = if (mirrorProbe.probing) "镜像节点 · 测速中…" else "镜像节点",
                actionText = if (mirrorProbe.probing) null else "测速",
                onAction = if (mirrorProbe.probing) null else ({ haptics.tick(); onProbeMirrors() }),
            )
            GlassGroup {
                MirrorRow(
                    title = "自动择优",
                    sub = "按测速结果从快到慢依次尝试全部镜像（未测速时按默认顺序）",
                    selected = state.selectedMirrorId == UpdateMirrors.AUTO_ID ||
                        (state.selectedMirrorId != UpdateMirrors.CUSTOM_ID && UpdateMirrors.builtinById(state.selectedMirrorId) == null),
                    probe = null,
                    showDivider = true,
                    onClick = { haptics.tick(); onSelectMirror(UpdateMirrors.AUTO_ID) },
                )
                UpdateMirrors.BUILTIN.forEach { mirror ->
                    MirrorRow(
                        title = mirror.name,
                        sub = mirror.prefix,
                        selected = state.selectedMirrorId == mirror.id,
                        probe = mirrorProbe.resultFor(mirror.id),
                        showDivider = true,
                        onClick = { haptics.tick(); onSelectMirror(mirror.id) },
                    )
                }
                // 自定义镜像（可选）：1 个自定义镜像前缀 URL + 验证提示 + 测速结果
                Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "自定义镜像",
                                color = if (state.selectedMirrorId == UpdateMirrors.CUSTOM_ID) c.accent else c.text,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = when {
                                    state.customMirrorUrl.isBlank() -> "可选：填写 1 个自定义镜像前缀，如 https://my-mirror.example.com/"
                                    customMirror != null -> "✓ 已生效：${customMirror.name}（$customNormalized）"
                                    else -> "地址无效：需以 http(s):// 开头，不含空格与查询参数"
                                },
                                color = when {
                                    state.customMirrorUrl.isBlank() -> c.text2
                                    customMirror != null -> c.ok
                                    else -> c.bad
                                },
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        mirrorProbe.resultFor(UpdateMirrors.CUSTOM_ID)?.let { probe ->
                            Spacer(Modifier.width(6.dp))
                            ProbeBadge(probe)
                        }
                        Spacer(Modifier.width(8.dp))
                        PillChip(
                            text = if (state.selectedMirrorId == UpdateMirrors.CUSTOM_ID) "已选用" else "选用",
                            selected = state.selectedMirrorId == UpdateMirrors.CUSTOM_ID,
                            onClick = {
                                haptics.tick()
                                onSelectMirror(UpdateMirrors.CUSTOM_ID)
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    QyField(
                        value = state.customMirrorUrl,
                        onValueChange = onSetCustomMirrorUrl,
                        label = "自定义镜像前缀 URL（可选）",
                        placeholder = "https://my-mirror.example.com/",
                    )
                }
            }
            InfoNote("镜像只改写 GitHub 地址（镜像前缀 + 原 GitHub URL）。点「测速」会并发请求全部镜像的 Range 0-65535 字节（6 秒超时、跟随重定向），显示真实延迟；302 重定向会标出「302 → 正常」。「自动择优」会按测速结果从快到慢依次尝试。")
            }
        }

        Spacer(Modifier.height(10.dp))
        GlassGroup {
            SettingsGroupRow(
                title = "启动时自动检查更新",
                sub = "每次启动静默查询 GitHub Releases，离线时不打扰",
                icon = Icons.Rounded.Sync,
                iconStart = subBadgeTeal(c).first,
                iconEnd = subBadgeTeal(c).second,
                showDivider = false,
                trailing = { QySwitch(checked = state.autoCheckUpdate, onCheckedChange = onToggleAutoCheck) },
            )
        }

        InfoNote("v0.3.6 起可选下载通道：自动（本机代理 → 镜像加速 → 直连）/ 本机代理（仅 127.0.0.1:${MihomoRuntime.MIXED_PORT}，HTTP 代理端口；双端口拆分时 SOCKS5 走通用设置的 SOCKS5 端口）/ 镜像加速（5 大镜像 + 自定义镜像）/ 直连（安全 DNS）；检查更新与下载都遵守所选通道，一条通道失败自动切下一条。下载没有总时长上限（callTimeout = 0），只要数据还在到达就会跑完；connectTimeout 15s / readTimeout 60s 只用于发现完全卡死的连接；单条通道最多重试 3 次，切换通道时保留 .part 并用 Range 断点续传，完成前按 asset.size 精确校验。")
        InfoNote("更新器通过 releases/latest 的 302 重定向读取最新 tag（绕开 GitHub API 403 限流）；下载完成后 Root 模式可静默安装（pm install -r），免 Root 调起系统安装器；授权「安装未知应用」被系统重启后也能恢复已下载的更新包。")
        InfoNote("轻羽 ${Defaults.APP_VERSION} · 内置 MetaCubeX/mihomo 构建资产 ${MihomoRuntime.BUNDLED_CORE_VERSION}（版本号以二进制 /version 自报为准）· 沿用同一把签名 keystore，可直接覆盖安装。")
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

/** v0.3.6：当前下载通道的说明文案（按本机代理在线状态变化）。 */
private fun channelHintText(channel: UpdateChannel, proxyOnline: Boolean?): String = when (channel) {
    UpdateChannel.AUTO -> "自动顺序：本机代理 → 镜像加速 → 直连" + when (proxyOnline) {
        true -> "（本机代理在线，将优先走 127.0.0.1:${MihomoRuntime.MIXED_PORT}）"
        false -> "（本机代理未运行，将依次尝试镜像与直连）"
        null -> ""
    }
    UpdateChannel.PROXY -> "仅通过本机代理 127.0.0.1:${MihomoRuntime.MIXED_PORT} 下载；内核未运行时会明确提示，不会切到其它通道"
    UpdateChannel.MIRROR -> "仅通过 GitHub 镜像节点下载（5 大内置镜像 + 可选自定义镜像）"
    UpdateChannel.DIRECT -> "仅直连 GitHub（安全 DNS · IPv4 优先 · DoH 回退）"
}

@Composable
private fun MirrorRow(
    title: String,
    sub: String,
    selected: Boolean,
    probe: MirrorProbeResult?,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    SettingsGroupRow(
        title = title,
        sub = sub,
        titleColor = if (selected) c.accent else c.text,
        showDivider = showDivider,
        onClick = onClick,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (probe != null) {
                    ProbeBadge(probe)
                }
                if (selected) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "已选",
                        tint = c.accent,
                        modifier = Modifier
                            .width(20.dp)
                            .height(20.dp),
                    )
                }
            }
        },
    )
}

@Composable
private fun ProbeBadge(probe: MirrorProbeResult) {
    val kind = when {
        !probe.reachable -> "bad"
        probe.latencyMs < 200L -> "ok"
        probe.latencyMs < 800L -> "warn"
        else -> "bad"
    }
    Tag(text = probe.label, kind = kind)
}

private fun updateStatusLabel(state: UpdateUiState): String = when (state) {
    is UpdateUiState.Idle -> "未检查"
    is UpdateUiState.Checking -> "检查中"
    is UpdateUiState.UpToDate -> if (UpdateManager.isBetaChannel()) "已是最新预览版" else "已是最新"
    is UpdateUiState.Available -> "发现新版"
    is UpdateUiState.Downloading -> "下载中"
    is UpdateUiState.ReadyToInstall -> "待安装"
    is UpdateUiState.InstallingRoot -> "安装中"
    is UpdateUiState.Error -> "检查失败"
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
        is UpdateUiState.Available -> if (UpdateManager.isBetaChannel()) {
            "发现新预览版 ${UpdateManager.versionLabel(state.release.tag_name)}"
        } else {
            "发现新版本 ${UpdateManager.versionLabel(state.release.tag_name)}"
        }
        is UpdateUiState.Downloading -> "正在下载 ${UpdateManager.versionLabel(state.release.tag_name)}"
        is UpdateUiState.ReadyToInstall -> "更新包已就绪 ${UpdateManager.versionLabel(state.release.tag_name)}"
        is UpdateUiState.InstallingRoot -> "正在 Root 静默安装"
        else -> "软件更新"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface.copy(alpha = 0.96f),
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
                        // v0.3.6：显示当前来源（本机代理 / 镜像 xxx / 直连）+ 实时速度（如「· 4.2 MB/s」）
                        val speedLabel = SpeedFormat.format(state.speedBps)
                        val baseStatus = state.statusText.ifBlank { "正在下载" }
                        Text(
                            text = if (speedLabel.isNotBlank()) {
                                "${baseStatus.trimEnd('…')} · $speedLabel"
                            } else baseStatus,
                            color = c.text2,
                            fontSize = 12.5.sp,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = buildString {
                                if (state.total > 0L) {
                                    append("正在下载 ${(progress * 100).toInt()}% · ${formatBytes(state.downloaded)} / ${formatBytes(state.total)}")
                                } else {
                                    append("正在下载 · ${formatBytes(state.downloaded)}")
                                }
                                if (speedLabel.isNotBlank()) append(" · $speedLabel")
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

// ---------------------------------------------------------------------------------------------
// 数据与重置（data_reset）
// ---------------------------------------------------------------------------------------------

@Composable
fun DataResetScreen(
    state: AppState,
    logCount: Int,
    onBack: () -> Unit,
    onReset: () -> Unit,
) {
    val c = LocalQyColors.current
    var armed by remember { mutableStateOf(false) }
    val extCount = state.rewrites.size + state.scripts.size + state.plugins.size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "数据与重置", onBack = onBack)

        SectionHeader(title = "当前数据摘要")
        GlassGroup {
            SettingsGroupRow(
                title = "节点与策略组",
                sub = "${state.nodes.size} 个节点 · ${state.groups.size} 个策略组",
                icon = Icons.Rounded.Layers,
                iconStart = subBadgeBlue(c).first,
                iconEnd = subBadgeBlue(c).second,
            )
            SettingsGroupRow(
                title = "规则与规则集",
                sub = "${state.rules.size} 条规则 · ${state.ruleSets.size} 个规则集",
                icon = Icons.Rounded.Checklist,
                iconStart = subBadgeIndigo(c).first,
                iconEnd = subBadgeIndigo(c).second,
            )
            SettingsGroupRow(
                title = "订阅",
                sub = "${state.subs.size} 个订阅",
                icon = Icons.Rounded.Cloud,
                iconStart = subBadgeGreen(c).first,
                iconEnd = subBadgeGreen(c).second,
            )
            SettingsGroupRow(
                title = "扩展配置",
                sub = "$extCount 项（Rewrite ${state.rewrites.size} · 脚本 ${state.scripts.size} · 插件 ${state.plugins.size}）",
                icon = Icons.Rounded.Extension,
                iconStart = subBadgeOrange(c).first,
                iconEnd = subBadgeOrange(c).second,
            )
            SettingsGroupRow(
                title = "内核基础配置来源",
                sub = if (state.useCustomYaml) {
                    "配置管理与导入：自定义配置 ${state.customYamlName.ifBlank { "custom_config.yaml" }}"
                } else "内置配置（按界面状态实时生成）",
                icon = Icons.Rounded.Description,
                iconStart = subBadgeTeal(c).first,
                iconEnd = subBadgeTeal(c).second,
            )
            SettingsGroupRow(
                title = "诊断日志",
                sub = "最多保留 300 条",
                icon = Icons.Rounded.BugReport,
                iconStart = subBadgeSlate(c).first,
                iconEnd = subBadgeSlate(c).second,
                showDivider = false,
                trailing = { Text(text = "$logCount 条", color = c.text3, fontSize = 12.5.sp) },
            )
        }

        SectionHeader(title = "危险操作")
        GlassGroup {
            if (!armed) {
                SettingsGroupRow(
                    title = "重置全部数据与配置",
                    sub = "删除订阅、节点与远程凭证等全部数据（仅保留主题、图表与自动检查更新偏好）",
                    titleColor = c.bad,
                    icon = Icons.Rounded.DeleteSweep,
                    iconStart = subBadgeRed(c).first,
                    iconEnd = subBadgeRed(c).second,
                    showChevron = true,
                    showDivider = false,
                    onClick = { armed = true },
                )
            } else {
                Column(modifier = Modifier.animateContentSize().padding(15.dp)) {
                    Text(text = "确认重置全部数据与配置？", color = c.bad, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "会删除全部订阅、节点、策略组、规则、扩展配置、已保存的配置档案与 custom_config.yaml，并清空远程凭证（中继地址与设备令牌）、关闭远程连接、卸载 Root 守护、清空诊断日志，恢复默认数据；仅保留外观主题、图表类型与启动自动检查更新偏好。此操作不可撤销。",
                        color = c.text2,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingsGlassButton(
                            text = "取消",
                            onClick = { armed = false },
                            primary = false,
                            modifier = Modifier.weight(1f),
                        )
                        DangerButton(
                            text = "确认重置",
                            onClick = {
                                armed = false
                                onReset()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        InfoNote("重置会删除 filesDir/mihomo/custom_config.yaml 与全部配置档案，清空订阅、节点、策略组、规则、扩展配置与远程凭证（中继地址与设备令牌），并把运行模式、DNS、通用参数、网络开关与分应用代理恢复默认；仅保留外观主题、图表类型与启动自动检查更新偏好。")
    }
}

@Composable
private fun DangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalQyColors.current
    // UI-164：危险按钮同步液态玻璃胶囊（bad 半透明渐变 + 描边），不再实色满底。
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    listOf(c.bad.copy(alpha = 0.22f), c.bad.copy(alpha = 0.13f)),
                ),
            )
            .border(0.8.dp, c.bad.copy(alpha = 0.55f), shape)
            .clickable { onClick() }
            .padding(vertical = 13.dp, horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = c.bad,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

/** UI-178：底部导航顺序调整改统一矢量图标 + 玻璃行内按钮，不再用文本箭头字形。 */
@Composable
private fun TabMoveButton(up: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (enabled) c.surface2 else c.surface3.copy(alpha = 0.5f))
            .border(0.5.dp, c.line, RoundedCornerShape(7.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (up) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = if (up) "上移" else "下移",
            tint = if (enabled) c.text2 else c.text3,
            modifier = Modifier.size(16.dp),
        )
    }
}
