package cc.tanin.qingyu.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.ui.screens.AppearanceScreen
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
import cc.tanin.qingyu.ui.screens.ImportReportScreen
import cc.tanin.qingyu.ui.screens.NetworkSwitchesScreen
import cc.tanin.qingyu.ui.screens.NodesScreen
import cc.tanin.qingyu.ui.screens.PerAppProxyScreen
import cc.tanin.qingyu.ui.screens.PoliciesScreen
import cc.tanin.qingyu.ui.screens.RemoteControlScreen
import cc.tanin.qingyu.ui.screens.RootModeScreen
import cc.tanin.qingyu.ui.screens.RulesScreen
import cc.tanin.qingyu.ui.screens.SettingsScreen
import cc.tanin.qingyu.ui.screens.SoftwareUpdateScreen
import cc.tanin.qingyu.ui.screens.UriImportScreen
import cc.tanin.qingyu.ui.screens.WifiAutoScreen
import cc.tanin.qingyu.ui.screens.YamlPreviewScreen
import cc.tanin.qingyu.ui.components.QyGlassBackdrop
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private data class BottomTab(val route: String, val label: String, val icon: ImageVector)

// NODES-140：底部精简为 3 栏（仪表盘 / 策略 / 设置）；规则与节点改为子页，
// 分别从仪表盘统计卡进入并带返回，不再占用底栏。rules / nodes 路由本身保留。
private val topLevelRoutes = setOf("home", "policy", "settings")

private val bottomTabs = listOf(
    BottomTab("home", "仪表盘", Icons.Filled.Home),
    BottomTab("policy", "策略", Icons.Filled.Layers),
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
 * 根导航。
 *
 * 性能要点：
 * - 这里**不**直接收集 `viewModel.state` / `DiagLog.lines` / `rootStatus`，改由每个目的地页面在自身作用域内收集：
 *   任何一次状态或日志变化只重组当前可见的那一屏，不会重建 NavHost / NavGraph，也不会连带重组其它 Tab；
 * - 3 栏底部 Tab 切换使用 `popUpTo + saveState + restoreState + launchSingleTop`，切回时直接恢复已保存的列表滚动位置，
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
    // UI-110：Dashboard「当前节点」卡片先调 onGoNodesInGroup(组名) 再调 onGoNodes，
    // 用此标记区分它与「节点」快捷方式（只调 onGoNodes）：前者锚点跳策略页，后者进节点页。
    var policyAnchorPending by remember { mutableStateOf(false) }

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

    // THEME-138 接线：根层铺全局液态玻璃背景（双色渐变 + 柔光），Scaffold 透明让背景透出；
    // 各屏自身的不透明底色保持不变（最小改动）。
    Box(modifier = Modifier.fillMaxSize()) {
        QyGlassBackdrop(modifier = Modifier.fillMaxSize())
        Scaffold(
            containerColor = Color.Transparent,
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
            // ------------------------------------------------ 3 栏底栏 + 规则 / 节点子页（NODES-140）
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
                    // NODES-140：规则不再是底栏 Tab，从仪表盘统计卡以子页进入（带返回）
                    onGoRules = { navController.navigate("rules") { launchSingleTop = true } },
                    onGoConnections = { navController.navigate("connections") { launchSingleTop = true } },
                    onTestAll = { viewModel.testAllLatency() },
                    // UI-110：接线 ALIVE-109 的 onGoNodesInGroup——首页「当前节点」卡片
                    // 传来当前选中节点所在的地区/策略组名，记为锚点；紧随其后的
                    // onGoNodes 据此跳策略页展开该组并滚动定位高亮，不再固定落在
                    // 某个地区。组名为空（无可用出口）时不设锚点，回落「所有节点」子页。
                    onGoNodesInGroup = { groupName ->
                        if (groupName.isNotBlank()) {
                            policyAnchorGroupId = groupName
                            policyAnchorRequest++
                            policyAnchorPending = true
                        }
                    },
                    onGoNodes = {
                        if (policyAnchorPending) {
                            policyAnchorPending = false
                            switchTab("policy")
                        } else {
                            // NODES-140：非锚点时以子页进入「所有节点」（带 ← 返回）
                            navController.navigate("nodes") { launchSingleTop = true }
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
                    onBack = { navController.popBackStack() },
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
                    onImport = { uris -> viewModel.importUris(uris) },
                )
            }
            composable("yaml_preview") {
                val state by viewModel.state.collectAsState()
                YamlPreviewScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                )
            }
            composable("import_yaml") {
                val state by viewModel.state.collectAsState()
                val importing by viewModel.importing.collectAsState()
                val profileRevision by viewModel.profileRevision.collectAsState()
                ImportYamlScreen(
                    state = state,
                    importing = importing,
                    profileRevision = profileRevision,
                    onBack = { navController.popBackStack() },
                    onDownload = { url, name -> viewModel.importYamlFromUrl(url, name) },
                    onImportText = { text, name -> viewModel.importYamlFromText(text, name) },
                    onImportUri = { uri -> viewModel.importYamlFromUri(uri) },
                    onActivateProfile = { id -> viewModel.activateProfile(id) },
                    onRenameProfile = { id, name -> viewModel.renameProfile(id, name) },
                    onDeleteProfile = { id -> viewModel.deleteProfile(id) },
                    onLoadDefaultTemplate = { viewModel.loadDefaultTemplate() },
                    onSetUseCustomYaml = { viewModel.setUseCustomYaml(it) },
                    onSaveProfileYaml = { id, yaml -> viewModel.saveProfileYaml(id, yaml) },
                    onToast = { viewModel.showToast(it) },
                )
            }
            composable("import_report") {
                val report = remember { cc.tanin.qingyu.core.adapter.LossReport.EMPTY }
                ImportReportScreen(
                    report = report,
                    summary = "示例报告（后续将接入真实导入结果）",
                    onBack = { navController.popBackStack() },
                    onContinue = { navController.popBackStack() },
                )
            }
            composable("dns") {
                val state by viewModel.state.collectAsState()
                DnsScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSave = { viewModel.setDns(it) },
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
                    onSaveRewrite = { viewModel.setRewrite(it) },
                    onSaveScript = { viewModel.setScript(it) },
                    onSavePlugin = { viewModel.setPlugin(it) },
                )
            }
            composable("network_switches") {
                val state by viewModel.state.collectAsState()
                NetworkSwitchesScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSet = { key, value -> viewModel.setNetworkSwitch(key, value) },
                )
            }
            composable("wifi_auto") {
                val state by viewModel.state.collectAsState()
                WifiAutoScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSave = { viewModel.setWifiAuto(it) },
                )
            }
            composable("per_app_proxy") {
                val state by viewModel.state.collectAsState()
                PerAppProxyScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSave = { viewModel.setPerAppProxy(it) },
                )
            }
            composable("appearance") {
                val state by viewModel.state.collectAsState()
                AppearanceScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSetTheme = { viewModel.setTheme(it) },
                    onSetTabOrder = { viewModel.setTabOrder(it) },
                )
            }
            composable("app_icon") {
                val state by viewModel.state.collectAsState()
                AppIconScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSetIcon = { viewModel.setAppIcon(it) },
                )
            }
            composable("software_update") {
                val updateState by viewModel.updateState.collectAsState()
                SoftwareUpdateScreen(
                    updateState = updateState,
                    onBack = { navController.popBackStack() },
                    onCheck = { viewModel.checkUpdate() },
                    onDownload = { viewModel.downloadUpdate() },
                )
            }
            composable("data_reset") {
                DataResetScreen(
                    onBack = { navController.popBackStack() },
                    onReset = { viewModel.resetAll() },
                )
            }
            composable("diag_log") {
                DiagLogScreen(
                    onBack = { navController.popBackStack() },
                    onClear = { viewModel.clearDiagLog() },
                )
            }
            composable("ai_mcp") {
                val state by viewModel.state.collectAsState()
                var mcpResetKey by remember { mutableIntStateOf(0) }
                var mcpBackArmed by remember { mutableStateOf(true) }
                // MCP 页内部分层返回优先于整页弹出
                LaunchedEffect(mcpResetKey.intValue) {
                    mcpBackArmed.value = true
                }
                key(mcpResetKey.intValue) {
                    McpScreen(
                        state = state,
                        onBack = { navController.popBackStack() },
                        onSave = { viewModel.setMcp(it) },
                        onRotateKey = { viewModel.rotateMcpKey() },
                        onToast = { viewModel.showToast(it) },
                    )
                }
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
}

@Composable
private fun QyBottomBar(currentRoute: String, order: List<String>, onSelect: (String) -> Unit) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    // v0.3.0：按用户自定义顺序排布（规范化：只保留已知路由、补齐缺失、设置固定最后）
    // NODES-140：tabOrder 排序只在这 3 栏内生效，旧顺序里的 rules / nodes 被过滤掉。
    val ordered = remember(order) {
        val known = bottomTabs.map { it.route }.filter { it != "settings" }
        val seen = order.filter { it in known }.distinct()
        val routes = seen + known.filter { it !in seen } + "settings"
        routes.mapNotNull { route -> bottomTabs.firstOrNull { it.route == route } }
    }
    NavigationBar(
        // NODES-140：透明磨砂底栏——tabBg 本身已是半透明色，再压一层 alpha
        // 让页面内容在底栏下若隐若现（无系统级背景模糊，靠半透明 + 描边营造磨砂感）。
        containerColor = c.tabBg.copy(alpha = 0.85f),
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
