package cc.tanin.qingyu.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.navArgument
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
import cc.tanin.qingyu.ui.components.LocalHazeState
import cc.tanin.qingyu.ui.components.QyGlassBackdrop
import cc.tanin.qingyu.ui.components.qyGlassHighlight
import cc.tanin.qingyu.ui.components.qyHazeActive
import cc.tanin.qingyu.ui.components.qyHazeStyle
import cc.tanin.qingyu.ui.components.qySoftPressable
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private data class BottomTab(val route: String, val label: String, val icon: ImageVector)

// NODES-140：底部精简为 3 栏（仪表盘 / 策略 / 设置）；规则与节点改为子页，
// 分别从仪表盘统计卡进入并带返回，不再占用底栏。rules / nodes 路由本身保留。
private val topLevelRoutes = setOf("home", "policy", "settings")

private val bottomTabs = listOf(
    BottomTab("home", "仪表盘", Icons.Outlined.Home),
    BottomTab("policy", "策略", Icons.Outlined.Tune),
    BottomTab("settings", "设置", Icons.Outlined.Settings),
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
    /** 进入组合前读到的诊断日志条数，作为 collectAsState 初始值（避免组合期间读 StateFlow.value）。 */
    initialLogCount: Int = 0,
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

    // THEME-138 接线：根层铺全局液态玻璃背景（双色渐变 + 柔光），内容透明让背景透出。
    // UI-157：根层创建全局 HazeState 并经 LocalHazeState 下发，QyGlassBackdrop 注册为
    // hazeSource（模糊源），各页 GlassGroup / glassGroupItem 与底部导航以 hazeEffect 采样；
    // 模糊半径联动外观「模糊度」c.blurDp，低版本由 Haze 自动回落半透明 scrim。
    // UI-172：去掉 Scaffold.bottomBar 硬切槽位——真实滚动内容整体以 hazeSource 包裹，
    // 胶囊底栏改 Box 叠放悬浮于内容之上，滚动时内容从底栏下方穿过并被真实模糊；
    // 内容底部留 84dp 安全留白（底栏高 58 + 上下边距），末项不被遮挡、顶部仍有
    // 一段内容滑入底栏下方供穿透模糊。状态栏 / 导航栏 inset 手动避开（原 Scaffold 职责）。
    val hazeState = remember { HazeState() }
    CompositionLocalProvider(LocalHazeState provides hazeState) {
    Box(modifier = Modifier.fillMaxSize()) {
        QyGlassBackdrop(modifier = Modifier.fillMaxSize().hazeSource(state = hazeState))
        Box(modifier = Modifier.fillMaxSize().hazeSource(state = hazeState)) {
            NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(bottom = if (currentRoute in topLevelRoutes) 84.dp else 0.dp),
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
                    onGoPerApp = { navController.navigate("per_app") { launchSingleTop = true } },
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
                    onBack = { navController.popBackStack() },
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
                    onEditSub = { id, name, url, ua -> viewModel.updateSubMeta(id, name, url, ua) },
                    onSaveFilter = { viewModel.saveFilter(it) },
                    onDeleteFilter = { viewModel.deleteFilter(it) },
                    onSaveChain = { viewModel.saveChain(it) },
                    onDeleteChain = { viewModel.deleteChain(it) },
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
                }.collectAsState(initial = initialLogCount)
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
            // 设置页扩展分组的四个入口带 section 参数，进入后定位到对应段（复写 / 脚本 / 插件 / 快捷指令与深链）
            composable(
                route = "extensions?section={section}",
                arguments = listOf(
                    navArgument("section") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                ),
            ) { entry ->
                val state by viewModel.state.collectAsState()
                ExtensionsScreen(
                    state = state,
                    initialSection = entry.arguments?.getString("section").orEmpty(),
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
            // NAV-133：设置首页「分应用代理」与「通用参数 -> 打开分应用代理」统一
            // 直达新三态 PerAppProxyScreen，不再跳旧示例页 PerAppScreen（5 个示例应用）。
            composable("per_app") {
                PerAppProxyScreen(
                    onBack = { navController.popBackStack() },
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
                // THEME-138 接线：改用轻羽 v2 外观工作室（QyAppearanceStore 实时持久化）。
                val state by viewModel.state.collectAsState()
                AppearanceScreen(
                    onBack = { navController.popBackStack() },
                    theme = state.theme,
                    onSetTheme = { viewModel.setTheme(it) },
                    hapticsEnabled = state.hapticsEnabled,
                    onSetHapticsEnabled = { viewModel.setHapticsEnabled(it) },
                    appIcon = state.appIcon,
                    onSetAppIcon = { viewModel.setAppIcon(it) },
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
                }.collectAsState(initial = initialLogCount)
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
            
            composable("import_report") {
                val report by viewModel.lastImportReport.collectAsState()
                val importSummary by viewModel.lastImportSummary.collectAsState()
                ImportReportScreen(
                    report = report,
                    summary = importSummary,
                    onBack = { navController.popBackStack() },
                    onContinue = { navController.popBackStack() },
                )
            }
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
        // UI-172：悬浮胶囊底栏（Box 叠放，不占布局槽位）；二级页不显示、返回路径不变。
        if (currentRoute in topLevelRoutes) {
            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                QyBottomBar(currentRoute = currentRoute, order = tabOrder, onSelect = { switchTab(it) })
            }
        }
        // UI-161：顶部柔和渐变——状态栏到内容区之间一层由背景色向透明的淡出，
        // 滚动内容（外观页等）上滑时不硬顶进状态栏。纯绘制、无指针输入，不挡触控；
        // NavHost 已 statusBarsPadding 避开状态栏，这里只做视觉过渡、不改布局。
        val rootColors = LocalQyColors.current
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(84.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            rootColors.bgStart.copy(alpha = if (rootColors.isDark) 0.5f else 0.55f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
    }
    }
}

@Composable
internal fun QyBottomBar(currentRoute: String, order: List<String>, onSelect: (String) -> Unit) {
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
    // NAV-143：悬浮胶囊底栏（对齐 v2 原型）——四周留边距、大圆角、磨砂半透明 + 玻璃描边，
    // 不再全宽贴边。UI-172 起由根层 Box 叠放悬浮（不再进 Scaffold 槽位），内容以
    // hazeSource 包裹从底栏下方穿过；NavHost 底部 84dp 安全留白保证末项不被遮挡。
    val capsuleShape = RoundedCornerShape(999.dp)
    val itemPillShape = RoundedCornerShape(999.dp)
    // UI-161：悬浮通透胶囊——启用真模糊（API 31+）时不透明度下限放宽到 0.24，
    // 让外观「导航栏不透明度」默认值 0.32 真正生效、背景透过模糊层可见；
    // 回落（无 Haze / 模糊度 0 / API < 31 半透明底）保持 0.68 下限保文字可读。
    val hazeState = LocalHazeState.current
    val hazeActive = qyHazeActive(c)
    val navAlpha = if (hazeActive) {
        c.navAlpha.coerceIn(0.24f, 0.96f)
    } else {
        c.navAlpha.coerceIn(0.68f, 0.96f)
    }
    Box(
        modifier = Modifier
            .navigationBarsPadding()
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .height(58.dp)
            .shadow(elevation = 6.dp, shape = capsuleShape, clip = false)
            .clip(capsuleShape)
            .then(
                if (hazeState != null && hazeActive) {
                    Modifier.hazeEffect(state = hazeState, style = qyHazeStyle(c, navAlpha)) {
                        inputScale = HazeInputScale.Auto
                    }
                } else {
                    Modifier
                },
            )
            .background(c.surface.copy(alpha = if (hazeActive) navAlpha * 0.45f else navAlpha))
            .qyGlassHighlight(c, 30.dp)
            .border(width = 0.5.dp, color = if (c.isDark) c.glassBorder else c.lineStrong, shape = capsuleShape)
            .padding(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ordered.forEach { tab ->
                val selected = currentRoute == tab.route
                // UI-161：选中态收成贴合图标+文字的小胶囊（不再整栏满高蓝色大椭圆），
                // 底色再压一档透明度，整栏点击区域不变。
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(itemPillShape)
                        .qySoftPressable {
                            if (!selected) haptics.tick()
                            onSelect(tab.route)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .clip(itemPillShape)
                            .background(
                                if (selected) c.accentSoft.copy(alpha = c.accentSoft.alpha * 0.75f)
                                else Color.Transparent,
                            )
                            .padding(horizontal = 18.dp, vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) c.accent else c.text2,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = tab.label,
                            color = if (selected) c.accent else c.text2,
                            fontSize = 10.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
