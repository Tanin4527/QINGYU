package cc.tanin.qingyu.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.ui.screens.AppearanceThemeScreen
import cc.tanin.qingyu.ui.screens.CoreManageScreen
import cc.tanin.qingyu.ui.screens.McpScreen
import cc.tanin.qingyu.ui.screens.TailscaleScreen
import cc.tanin.qingyu.ui.screens.AppIconScreen
import cc.tanin.qingyu.ui.screens.ConnectionsScreen
import cc.tanin.qingyu.ui.screens.DashboardScreen
import cc.tanin.qingyu.ui.screens.DataResetScreen
import cc.tanin.qingyu.ui.screens.DiagLogScreen
import cc.tanin.qingyu.ui.screens.DnsScreen
import cc.tanin.qingyu.ui.screens.ExtensionsScreen
import cc.tanin.qingyu.ui.screens.GeneralScreen
import cc.tanin.qingyu.ui.screens.ImportYamlScreen
import cc.tanin.qingyu.ui.screens.NetworkSwitchesScreen
import cc.tanin.qingyu.ui.screens.NodesScreen
import cc.tanin.qingyu.ui.screens.PerAppScreen
import cc.tanin.qingyu.ui.screens.PoliciesScreen
import cc.tanin.qingyu.ui.screens.RemoteControlScreen
import cc.tanin.qingyu.ui.screens.RootModeScreen
import cc.tanin.qingyu.ui.screens.RulesScreen
import cc.tanin.qingyu.ui.screens.SettingsScreen
import cc.tanin.qingyu.ui.screens.SoftwareUpdateScreen
import cc.tanin.qingyu.ui.screens.UriImportScreen
import cc.tanin.qingyu.ui.screens.WifiAutoScreen
import cc.tanin.qingyu.ui.screens.YamlPreviewScreen
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private data class BottomTab(val route: String, val label: String, val icon: ImageVector)

private val topLevelRoutes = setOf("home", "policy", "rules", "nodes", "settings")

private val bottomTabs = listOf(
    BottomTab("home", "仪表盘", Icons.Filled.Home),
    BottomTab("policy", "策略", Icons.Filled.Layers),
    BottomTab("rules", "规则", Icons.AutoMirrored.Filled.Rule),
    BottomTab("nodes", "节点", Icons.Filled.Hub),
    BottomTab("settings", "设置", Icons.Filled.Settings),
)

/**
 * 页面切换过渡：全部使用 [EnterTransition.None] / [ExitTransition.None]（瞬时切换）。
 *
 * 之前的 150ms / 90ms 淡入淡出在真机录屏里出现了「两个 Tab 叠影」：
 * 淡出中的旧页与淡入中的新页同时绘制且背景透明，切 Tab 时能看到两屏内容重影。
 * 改为无过渡动画 + 每个页面根容器自身不透明背景（colors.bg），切换瞬时、干净、无叠影。
 */

/**
 * UI-110：当前出口节点所在的地区/策略组 id（首页「当前节点」锚点目标）。
 * 沿主入口组当前选中逐层穿透嵌套组，落到直接包含出口节点的组；
 * 穿透失败时回落到包含当前节点的组（优先当前选中正是该节点、成员最少者），
 * 再不行回落主入口组。无可用出口返回 null，调用方改走节点页。
 * 与 ViewModel 出口解析同口径，但只在导航层算锚点，不改状态。
 */
internal fun currentNodeAnchorGroupId(state: AppState): String? {
    val keywords = listOf("主策略", "主入口", "节点选择", "手动选择", "proxy", "兜底")
    var group = state.groups.firstOrNull { g -> keywords.any { k -> g.name.lowercase().contains(k) } }
        ?: state.groups.firstOrNull { it.type == "select" && it.items.size > 1 }
        ?: state.groups.firstOrNull { it.items.isNotEmpty() }
        ?: return null
    val mainGroup = group
    val visited = HashSet<String>()
    var guard = 0
    while (guard < 8 && visited.add(group.id)) {
        guard++
        val sel = state.groupSelections[group.id]?.trim()?.takeIf { it.isNotBlank() }
            ?: group.items.firstOrNull()?.trim().orEmpty()
        if (sel.isBlank() || sel.equals("COMPATIBLE", ignoreCase = true)) break
        val asGroup = state.groups.firstOrNull { it.id == sel || it.name == sel }
        if (asGroup == null) {
            // sel 是出口节点 / 内置项：当前组即它所在的地区/策略组
            return group.id
        }
        group = asGroup
    }
    val node = currentExitNode(state) ?: return mainGroup.id
    return state.groups
        .filter { g -> node.id in g.items || node.name in g.items }
        .minWithOrNull(
            compareBy<cc.tanin.qingyu.core.model.ProxyGroup> { g ->
                val selected = state.groupSelections[g.id]
                if (selected == node.id || selected == node.name) 0 else 1
            }.thenBy { it.items.size },
        )?.id ?: mainGroup.id
}

/**
 * 根导航。
 *
 * 性能要点：
 * - 这里**不**直接收集 `viewModel.state` / `DiagLog.lines` / `rootStatus`，改由每个目的地页面在自身作用域内收集：
 *   任何一次状态或日志变化只重组当前可见的那一屏，不会重建 NavHost / NavGraph，也不会连带重组其它 Tab；
 * - 5 个底部 Tab 切换使用 `popUpTo + saveState + restoreState + launchSingleTop`，切回时直接恢复已保存的列表滚动位置，
 *   不重建页面、不闪屏；
 * - 所有页面过渡为 None（瞬时），不再使用 alpha 叠加淡入淡出（避免旧页/新页同时绘制造成叠影）。
 */
@Composable
fun QingyuNavHost(
    viewModel: QingyuViewModel,
    toastMessage: String?,
    onToastConsumed: () -> Unit,
    onToggleConnect: () -> Unit,
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: "home"
    // v0.3.0：底部 Tab 顺序可自定义（只收集 tabOrder，其他状态变化不会重组 NavHost）
    val tabOrder by remember(viewModel) {
        viewModel.state.map { it.tabOrder }.distinctUntilChanged()
    }.collectAsState(initial = Defaults.TAB_ROUTES)

    // UI-110：策略页锚点（目标组 id + 请求序号），首页「当前节点」点击时写入，
    // PoliciesScreen 消费后回调清掉 id；序号递增保证重复点击同一组也重新定位。
    var policyAnchorGroupId by remember { mutableStateOf<String?>(null) }
    var policyAnchorRequest by remember { mutableIntStateOf(0) }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
            onToastConsumed()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.routeRequests.collect { route ->
            runCatching { navController.navigate(route) { launchSingleTop = true } }
        }
    }

    fun switchTab(route: String) {
        if (route == currentRoute) return
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = LocalQyColors.current.bg,
        bottomBar = {
            if (currentRoute in topLevelRoutes) {
                QyBottomBar(currentRoute = currentRoute, order = tabOrder, onSelect = { switchTab(it) })
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(innerPadding),
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
        ) {
            // ------------------------------------------------ 5 个底部 Tab
            composable("home") {
                val state by viewModel.state.collectAsState()
                val connecting by viewModel.connecting.collectAsState()
                val traffic by viewModel.traffic.collectAsState()
                val trafficHistory by viewModel.trafficHistory.collectAsState()
                val engineVersion by viewModel.engineVersion.collectAsState()
                val connections by viewModel.connections.collectAsState()
                DashboardScreen(
                    state = state,
                    connecting = connecting,
                    traffic = traffic,
                    trafficHistory = trafficHistory,
                    engineVersion = engineVersion,
                    connections = connections,
                    onToggleConnect = onToggleConnect,
                    onSelectMode = { viewModel.setMode(it) },
                    onToggleChart = { viewModel.toggleChartType() },
                    onGoPolicies = { switchTab("policy") },
                    onGoRules = { switchTab("rules") },
                    onGoConnections = { navController.navigate("connections") { launchSingleTop = true } },
                    onTestAll = { viewModel.testAllLatency() },
                    // UI-110：首页「当前节点」卡片跳策略页并锚点定位当前节点所在组
                    // （展开 + 滚动 + 高亮），不再固定落在某个地区；无可用出口时回落节点页。
                    // 注：DashboardScreen 不在本单白名单，其「节点」快捷方式共用此回调，
                    // 拆分回调需维护者跟进（见 PR 说明）。
                    onGoNodes = {
                        val anchor = currentNodeAnchorGroupId(state)
                        if (anchor != null) {
                            policyAnchorGroupId = anchor
                            policyAnchorRequest++
                            switchTab("policy")
                        } else {
                            switchTab("nodes")
                        }
                    },
                    onGoAi = { navController.navigate("ai_mcp") { launchSingleTop = true } },
                    onGoConfig = { navController.navigate("import_yaml") { launchSingleTop = true } },
                    onGoDns = { navController.navigate("dns") { launchSingleTop = true } },
                    onGoExtensions = { navController.navigate("extensions") { launchSingleTop = true } },
                    onGoLan = { navController.navigate("network_switches") { launchSingleTop = true } },
                )
            }
            composable("policy") {
                val state by viewModel.state.collectAsState()
                val testingAll by viewModel.testingAll.collectAsState()
                PoliciesScreen(
                    state = state,
                    onSelectItem = { groupId, itemId -> viewModel.selectGroupItem(groupId, itemId) },
                    onAddGroup = { name, type -> viewModel.addGroup(name, type) },
                    onUpdateGroup = { viewModel.updateGroup(it) },
                    onMoveGroup = { id, delta -> viewModel.moveGroup(id, delta) },
                    onDeleteGroup = { viewModel.deleteGroup(it) },
                    onTestAll = { viewModel.testAllLatency() },
                    isRefreshing = testingAll,
                    anchorGroupId = policyAnchorGroupId,
                    anchorRequest = policyAnchorRequest,
                    onAnchorConsumed = { policyAnchorGroupId = null },
                )
            }
            composable("rules") {
                val state by viewModel.state.collectAsState()
                RulesScreen(
                    state = state,
                    onAddRule = { name, matchType, pattern, action, target ->
                        viewModel.addRule(name, matchType, pattern, action, target)
                    },
                    onUpdateRule = { viewModel.updateRule(it) },
                    onToggleRule = { viewModel.toggleRule(it) },
                    onDeleteRule = { viewModel.deleteRule(it) },
                    onMoveRule = { id, delta -> viewModel.moveRule(id, delta) },
                    onAddRuleSet = { name, url, action, target ->
                        viewModel.addRuleSet(name, url, action, target)
                    },
                    onToggleRuleSet = { viewModel.toggleRuleSet(it) },
                    onDeleteRuleSet = { viewModel.deleteRuleSet(it) },
                )
            }
            composable("nodes") {
                val state by viewModel.state.collectAsState()
                val coreProfileInfo by viewModel.coreProfileInfo.collectAsState()
                val testNotice by viewModel.testNotice.collectAsState()
                val subsRefreshing by viewModel.subsRefreshing.collectAsState()
                NodesScreen(
                    state = state,
                    onRefreshSubs = { viewModel.refreshSubscriptions() },
                    onUpdateSub = { viewModel.updateSubscription(it) },
                    onAddSub = { name, url, interval, used, total, expire ->
                        viewModel.addSub(name, url, interval, used, total, expire)
                    },
                    onDeleteSub = { viewModel.deleteSub(it) },
                    onGoUriImport = { navController.navigate("uri_import") },
                    onGoYaml = { navController.navigate("yaml_preview") },
                    onGoImportYaml = { navController.navigate("import_yaml") { launchSingleTop = true } },
                    onToggleFilter = { viewModel.toggleFilter(it) },
                    onToggleChain = { viewModel.toggleChain(it) },
                    onAddNode = { viewModel.addNode(it) },
                    onUpdateNode = { viewModel.updateNode(it) },
                    onDeleteNode = { viewModel.deleteNode(it) },
                    onSelectNode = { viewModel.selectNode(it) },
                    onTestLatency = { viewModel.testLatency(it) },
                    onTestAll = { viewModel.testAllLatency() },
                    coreProfileInfo = coreProfileInfo,
                    testNotice = testNotice,
                    onDismissTestNotice = { viewModel.dismissTestNotice() },
                    isRefreshing = subsRefreshing,
                )
            }
            composable("settings") {
                val state by viewModel.state.collectAsState()
                val updateState by viewModel.updateState.collectAsState()
                // 只在日志条数真正变化时重组设置页（而不是每来一条日志就重组整页）
                val logCount by remember {
                    DiagLog.lines.map { it.size }.distinctUntilChanged()
                }.collectAsState(initial = DiagLog.lines.value.size)
                val engineVersion by viewModel.engineVersion.collectAsState()
                val remoteState by viewModel.remoteState.collectAsState()
                SettingsScreen(
                    state = state,
                    logCount = logCount,
                    engineVersion = engineVersion,
                    updateState = updateState,
                    remoteState = remoteState,
                    onOpenRoute = { route -> navController.navigate(route) { launchSingleTop = true } },
                )
            }

            // ------------------------------------------------ 全屏子页
            composable("remote_control") {
                val state by viewModel.state.collectAsState()
                val remoteState by viewModel.remoteState.collectAsState()
                val daemonStatus by viewModel.rootDaemonStatus.collectAsState()
                RemoteControlScreen(
                    state = state,
                    remoteState = remoteState,
                    daemonStatus = daemonStatus,
                    onBack = { navController.popBackStack() },
                    onSaveConfig = { enabled, url, token -> viewModel.setRemoteConfig(enabled, url, token) },
                    onSetEnabled = { viewModel.setRemoteEnabled(it) },
                    onPing = { viewModel.pingRemote() },
                    onInstallDaemon = { viewModel.installRemoteDaemon() },
                    onUninstallDaemon = { viewModel.uninstallRemoteDaemon() },
                    onRefreshDaemon = { viewModel.refreshRemoteDaemonStatus() },
                )
            }
            composable("root_mode") {
                val state by viewModel.state.collectAsState()
                val rootStatus by viewModel.rootStatus.collectAsState()
                RootModeScreen(
                    state = state,
                    rootStatus = rootStatus,
                    onBack = { navController.popBackStack() },
                    onSetRunMode = { viewModel.setRunMode(it) },
                    onSetRootOpt = { key, value -> viewModel.setRootOpt(key, value) },
                    onCheckRoot = { viewModel.requestRoot() },
                )
            }
            composable("connections") {
                val state by viewModel.state.collectAsState()
                val connections by viewModel.connections.collectAsState()
                val engineVersion by viewModel.engineVersion.collectAsState()
                val connectionsRefreshing by viewModel.connectionsRefreshing.collectAsState()
                ConnectionsScreen(
                    connections = connections,
                    engineVersion = engineVersion,
                    connected = state.connected && state.engineReady,
                    onBack = { navController.popBackStack() },
                    isRefreshing = connectionsRefreshing,
                    onRefresh = { viewModel.refreshConnectionsNow() },
                )
            }
            composable("uri_import") {
                UriImportScreen(
                    onBack = { navController.popBackStack() },
                    onImport = { viewModel.importParsedUris(it) },
                    onToast = { viewModel.showToast(it) },
                )
            }
            composable("yaml_preview") {
                val state by viewModel.state.collectAsState()
                YamlPreviewScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onToast = { viewModel.showToast(it) },
                    onGoImportYaml = { navController.navigate("import_yaml") { launchSingleTop = true } },
                )
            }
            composable("diag_log") {
                val logs by DiagLog.lines.collectAsState()
                DiagLogScreen(
                    lines = logs,
                    onBack = { navController.popBackStack() },
                    onClear = { DiagLog.clear() },
                )
            }
            composable("dns") {
                val state by viewModel.state.collectAsState()
                DnsScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSave = { viewModel.setDns(it) },
                    onAddHostmap = { type, key, value, useInProxy ->
                        viewModel.addHostmap(type, key, value, useInProxy)
                    },
                    onDeleteHostmap = { viewModel.deleteHostmap(it) },
                )
            }
            composable("general") {
                val state by viewModel.state.collectAsState()
                GeneralScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSave = { viewModel.setGeneral(it) },
                )
            }
            composable("extensions") {
                val state by viewModel.state.collectAsState()
                ExtensionsScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onToggleRewrite = { viewModel.toggleRewrite(it) },
                    onDeleteRewrite = { viewModel.deleteRewrite(it) },
                    onToggleScript = { viewModel.toggleScript(it) },
                    onDeleteScript = { viewModel.deleteScript(it) },
                    onTogglePlugin = { viewModel.togglePlugin(it) },
                    onDeletePlugin = { viewModel.deletePlugin(it) },
                    onToast = { viewModel.showToast(it) },
                )
            }

            // ------------------------------------------------ 设置子页（v0.2.2 Loon / iOS 27 分级设置）
            composable("per_app") {
                val state by viewModel.state.collectAsState()
                PerAppScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onToggleAppBypass = { viewModel.toggleAppBypass(it) },
                )
            }
            composable("wifi_auto") {
                val state by viewModel.state.collectAsState()
                WifiAutoScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSetSsidTrigger = { viewModel.setSsidTrigger(it) },
                    onAddSsid = { ssid, mode -> viewModel.addSsidRule(ssid, mode) },
                    onToggleSsid = { viewModel.toggleSsidRule(it) },
                    onDeleteSsid = { viewModel.deleteSsidRule(it) },
                )
            }
            composable("network_switches") {
                val state by viewModel.state.collectAsState()
                NetworkSwitchesScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onToggleOption = { viewModel.toggleOption(it) },
                    onSetWifiAuth = { enabled, user, pass ->
                        viewModel.setWifiAuth(enabled, user, pass)
                    },
                )
            }
            composable("app_icon") {
                val state by viewModel.state.collectAsState()
                AppIconScreen(
                    selected = state.appIcon,
                    onBack = { navController.popBackStack() },
                    onSetAppIcon = { viewModel.setAppIcon(it) },
                )
            }
            composable("appearance_theme") {
                val state by viewModel.state.collectAsState()
                AppearanceThemeScreen(
                    theme = state.theme,
                    onBack = { navController.popBackStack() },
                    onSetTheme = { viewModel.setTheme(it) },
                    tabOrder = state.tabOrder,
                    onMoveTab = { route, delta -> viewModel.moveTab(route, delta) },
                    hapticsEnabled = state.hapticsEnabled,
                    onSetHapticsEnabled = { viewModel.setHapticsEnabled(it) },
                )
            }
            composable("software_update") {
                val state by viewModel.state.collectAsState()
                val updateState by viewModel.updateState.collectAsState()
                val mirrorProbe by viewModel.mirrorProbe.collectAsState()
                SoftwareUpdateScreen(
                    state = state,
                    updateState = updateState,
                    mirrorProbe = mirrorProbe,
                    onBack = { navController.popBackStack() },
                    onCheckUpdate = { viewModel.checkForUpdates(manual = true) },
                    onToggleAutoCheck = { viewModel.setAutoCheckUpdate(it) },
                    onDownloadUpdate = { viewModel.downloadUpdate(it) },
                    onInstallUpdate = { viaRoot -> viewModel.installUpdate(viaRoot) },
                    onDismissUpdate = { viewModel.dismissUpdate() },
                    onDiscardUpdate = { viewModel.discardUpdate() },
                    onSetUpdateChannel = { viewModel.setUpdateChannel(it) },
                    onSelectMirror = { viewModel.setSelectedMirror(it) },
                    onSetCustomMirrorUrl = { viewModel.setCustomMirrorUrl(it) },
                    onProbeMirrors = { viewModel.probeUpdateMirrors() },
                )
            }
            composable("data_reset") {
                val state by viewModel.state.collectAsState()
                val logCount by remember {
                    DiagLog.lines.map { it.size }.distinctUntilChanged()
                }.collectAsState(initial = DiagLog.lines.value.size)
                DataResetScreen(
                    state = state,
                    logCount = logCount,
                    onBack = { navController.popBackStack() },
                    onReset = { viewModel.resetAll() },
                )
            }
            // ------------------------------------------------ 配置管理与导入（v0.2.3：多配置档案 + Loon 转换）
            composable("import_yaml") {
                val state by viewModel.state.collectAsState()
                val importing by viewModel.yamlImporting.collectAsState()
                val revision by viewModel.profileRevision.collectAsState()
                ImportYamlScreen(
                    state = state,
                    importing = importing,
                    profileRevision = revision,
                    onBack = { navController.popBackStack() },
                    onDownload = { url, name -> viewModel.importCustomYamlFromUrl(url, name) },
                    onImportText = { name, text -> viewModel.importCustomYamlText(name, text) },
                    onImportUri = { uri -> viewModel.importConfigFromUri(uri) },
                    onActivateProfile = { viewModel.activateProfile(it) },
                    onRenameProfile = { id, name -> viewModel.renameProfile(id, name) },
                    onDeleteProfile = { viewModel.deleteProfile(it) },
                    onLoadDefaultTemplate = { viewModel.loadDefaultTemplate() },
                    onSetUseCustomYaml = { viewModel.setUseCustomYaml(it) },
                    onSaveProfileYaml = { id, raw -> viewModel.saveProfileYaml(id, raw) },
                    onToast = { viewModel.showToast(it) },
                )
            }
            // ------------------------------------------------ v0.3.0：AI / MCP · Tailscale 组网 · 内核管理（热更新）
            composable("ai_mcp") {
                val state by viewModel.state.collectAsState()
                // NAV-102：「MCP 接入」是 McpScreen 内部子页、不是 Nav 目的地，
                // NavController 的系统返回会把整个 ai_mcp 弹出、跳过 MCP 主页直达设置。
                // NavHost 无法感知内部子页状态，故在目的地层做分层返回：
                // 首次系统返回重建 McpScreen 回到 MCP 主页（内部页状态随之复位），
                // 再次系统返回才真正弹出到上一级（设置 / 仪表盘）。
                // 重建后只要点按屏幕（可能再次打开「MCP 接入」子页）就解除武装，
                // 保证重开子页后返回仍先回 MCP 主页、不会跳过；
                // 顶栏返回仍走 onBack 一次弹出，不受影响。弹窗由弹窗窗口先消费返回，
                // 其余二级页均为真实 Nav 目的地、逐层弹出。
                val mcpBackArmed = remember { mutableStateOf(false) }
                val mcpResetKey = remember { mutableIntStateOf(0) }
                Box(
                    modifier = Modifier.pointerInput(Unit) {
                        // 只观测不消费：小位移短按（点按，如点开「MCP 接入」行）才解除武装；
                        // 边缘滑动返回 / 滚动拖动位移大，不解除，避免手势返回被反复拦截无法退出
                        awaitPointerEventScope {
                            var downId: Long? = null
                            var downX = 0f
                            var downY = 0f
                            var downAt = 0L
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                for (change in event.changes) {
                                    if (change.pressed && !change.previousPressed) {
                                        downId = change.id.value
                                        downX = change.position.x
                                        downY = change.position.y
                                        downAt = change.uptimeMillis
                                    } else if (!change.pressed && change.previousPressed &&
                                        change.id.value == downId
                                    ) {
                                        val dx = change.position.x - downX
                                        val dy = change.position.y - downY
                                        val slop = viewConfiguration.touchSlop
                                        if (change.uptimeMillis - downAt < 600 &&
                                            dx * dx + dy * dy < slop * slop
                                        ) {
                                            mcpBackArmed.value = false
                                        }
                                        downId = null
                                    }
                                }
                            }
                        }
                    },
                ) {
                    key(mcpResetKey.intValue) {
                        McpScreen(
                            state = state,
                            onBack = { navController.popBackStack() },
                            onSave = { viewModel.setMcp(it) },
                            onRotateKey = { viewModel.rotateMcpKey() },
                            onToast = { viewModel.showToast(it) },
                        )
                    }
                }
                // 放在 McpScreen 之后注册，确保本层分层返回优先于 NavController 的整页弹出
                BackHandler(enabled = !mcpBackArmed.value) {
                    mcpBackArmed.value = true
                    mcpResetKey.intValue++
                }
            }
            composable("tailscale") {
                val state by viewModel.state.collectAsState()
                TailscaleScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSave = { viewModel.setTailscale(it) },
                )
            }
            composable("core_manage") {
                val coreMeta by viewModel.coreMeta.collectAsState()
                val coreState by viewModel.coreState.collectAsState()
                CoreManageScreen(
                    coreMeta = coreMeta,
                    coreState = coreState,
                    onBack = { navController.popBackStack() },
                    onCheck = { channel -> viewModel.checkCoreUpdate(channel) },
                    onDownload = { release -> viewModel.downloadCoreUpdate(release) },
                    onRestore = { viewModel.restoreBundledCore() },
                )
            }
        }
    }
}

@Composable
private fun QyBottomBar(currentRoute: String, order: List<String>, onSelect: (String) -> Unit) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    // v0.3.0：按用户自定义顺序排布（规范化：只保留已知路由、补齐缺失、设置固定最后）
    val ordered = remember(order) {
        val known = Defaults.TAB_ROUTES.filter { it != "settings" }
        val seen = order.filter { it in known }.distinct()
        val routes = seen + known.filter { it !in seen } + "settings"
        routes.mapNotNull { route -> bottomTabs.firstOrNull { it.route == route } }
    }
    NavigationBar(
        containerColor = c.tabBg,
        tonalElevation = 0.dp,
        windowInsets = NavigationBarDefaults.windowInsets,
    ) {
        ordered.forEach { tab ->
            val selected = currentRoute == tab.route
            NavigationBarItem(
                selected = selected,
                onClick = {
                    if (!selected) haptics.tick()
                    onSelect(tab.route)
                },
                icon = {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        modifier = Modifier.size(22.dp),
                    )
                },
                label = {
                    Text(
                        text = tab.label,
                        fontSize = 10.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = c.accent,
                    selectedTextColor = c.accent,
                    indicatorColor = c.accentSoft,
                    unselectedIconColor = c.text3,
                    unselectedTextColor = c.text3,
                ),
            )
        }
    }
}
