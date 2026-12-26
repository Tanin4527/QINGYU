package cc.tanin.qingyu.ui

import android.widget.Toast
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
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
import kotlinx.coroutines.flow.collect
import cc.tanin.qingyu.ui.screens.DashboardScreen
import cc.tanin.qingyu.ui.screens.DiagLogScreen
import cc.tanin.qingyu.ui.screens.DnsScreen
import cc.tanin.qingyu.ui.screens.ExtensionsScreen
import cc.tanin.qingyu.ui.screens.GeneralScreen
import cc.tanin.qingyu.ui.screens.NodesScreen
import cc.tanin.qingyu.ui.screens.PoliciesScreen
import cc.tanin.qingyu.ui.screens.RootModeScreen
import cc.tanin.qingyu.ui.screens.RulesScreen
import cc.tanin.qingyu.ui.screens.SettingsScreen
import cc.tanin.qingyu.ui.screens.UriImportScreen
import cc.tanin.qingyu.ui.screens.YamlPreviewScreen
import cc.tanin.qingyu.ui.theme.LocalQyColors

private data class BottomTab(val route: String, val label: String, val icon: ImageVector)

private val topLevelRoutes = setOf("home", "policy", "rules", "nodes", "settings")

private val bottomTabs = listOf(
    BottomTab("home", "仪表盘", Icons.Filled.Home),
    BottomTab("policy", "策略", Icons.Filled.Layers),
    BottomTab("rules", "规则", Icons.AutoMirrored.Filled.Rule),
    BottomTab("nodes", "节点", Icons.Filled.Hub),
    BottomTab("settings", "设置", Icons.Filled.Settings),
)

@Composable
fun QingyuNavHost(
    viewModel: QingyuViewModel,
    toastMessage: String?,
    onToastConsumed: () -> Unit,
    onToggleConnect: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val logs by DiagLog.lines.collectAsState()
    val rootStatus by viewModel.rootStatus.collectAsState()
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: "home"

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
            onToastConsumed()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.routeRequests.collect { route ->
            runCatching { navController.navigate(route) { launchSingleTop = true } }
        }
    }

    fun switchTab(route: String) {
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
                QyBottomBar(currentRoute = currentRoute, onSelect = { switchTab(it) })
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(innerPadding),
        ) {
            // ------------------------------------------------ 5 个底部 Tab
            composable("home") {
                DashboardScreen(
                    state = state,
                    onToggleConnect = onToggleConnect,
                    onSelectMode = { viewModel.setMode(it) },
                    onToggleChart = { viewModel.setChartType(if (state.chartType == "bar") "line" else "bar") },
                    onGoPolicies = { switchTab("policy") },
                    onGoRules = { switchTab("rules") },
                    onGoLog = { navController.navigate("diag_log") },
                    onTestAll = { viewModel.testAllLatency() },
                )
            }
            composable("policy") {
                PoliciesScreen(
                    state = state,
                    onSelectItem = { groupId, itemId -> viewModel.selectGroupItem(groupId, itemId) },
                    onAddGroup = { name, type -> viewModel.addGroup(name, type) },
                    onDeleteGroup = { viewModel.deleteGroup(it) },
                    onTestAll = { viewModel.testAllLatency() },
                )
            }
            composable("rules") {
                RulesScreen(
                    state = state,
                    onAddRule = { name, matchType, pattern, action, target ->
                        viewModel.addRule(name, matchType, pattern, action, target)
                    },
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
                NodesScreen(
                    state = state,
                    onRefreshSubs = { viewModel.refreshSubscriptions() },
                    onAddSub = { name, url, interval, used, total, expire ->
                        viewModel.addSub(name, url, interval, used, total, expire)
                    },
                    onDeleteSub = { viewModel.deleteSub(it) },
                    onGoUriImport = { navController.navigate("uri_import") },
                    onGoYaml = { navController.navigate("yaml_preview") },
                    onToggleFilter = { viewModel.toggleFilter(it) },
                    onToggleChain = { viewModel.toggleChain(it) },
                    onAddNode = { viewModel.addNode(it) },
                    onUpdateNode = { viewModel.updateNode(it) },
                    onDeleteNode = { viewModel.deleteNode(it) },
                    onTestLatency = { viewModel.testLatency(it) },
                    onTestAll = { viewModel.testAllLatency() },
                )
            }
            composable("settings") {
                SettingsScreen(
                    state = state,
                    logCount = logs.size,
                    onSetTheme = { viewModel.setTheme(it) },
                    onSetRunMode = { viewModel.setRunMode(it) },
                    onToggleOption = { viewModel.toggleOption(it) },
                    onToggleAppBypass = { viewModel.toggleAppBypass(it) },
                    onOpenRoute = { route -> navController.navigate(route) },
                    onSetMcp = { viewModel.setMcp(it) },
                    onReset = { viewModel.resetAll() },
                )
            }

            // ------------------------------------------------ 全屏子页
            composable("root_mode") {
                RootModeScreen(
                    state = state,
                    rootStatus = rootStatus,
                    onBack = { navController.popBackStack() },
                    onSetRunMode = { viewModel.setRunMode(it) },
                    onSetRootOpt = { key, value -> viewModel.setRootOpt(key, value) },
                    onCheckRoot = { viewModel.checkRoot() },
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
                YamlPreviewScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onToast = { viewModel.showToast(it) },
                )
            }
            composable("diag_log") {
                DiagLogScreen(
                    lines = logs,
                    onBack = { navController.popBackStack() },
                    onClear = { DiagLog.clear() },
                )
            }
            composable("dns") {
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
                GeneralScreen(
                    state = state,
                    onBack = { navController.popBackStack() },
                    onSave = { viewModel.setGeneral(it) },
                    onSetSsidTrigger = { viewModel.setSsidTrigger(it) },
                    onAddSsid = { ssid, mode -> viewModel.addSsidRule(ssid, mode) },
                    onToggleSsid = { viewModel.toggleSsidRule(it) },
                    onDeleteSsid = { viewModel.deleteSsidRule(it) },
                )
            }
            composable("extensions") {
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
        }
    }
}

@Composable
private fun QyBottomBar(currentRoute: String, onSelect: (String) -> Unit) {
    val c = LocalQyColors.current
    NavigationBar(
        containerColor = c.tabBg,
        tonalElevation = 0.dp,
        windowInsets = NavigationBarDefaults.windowInsets,
    ) {
        bottomTabs.forEach { tab ->
            val selected = currentRoute == tab.route
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(tab.route) },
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
