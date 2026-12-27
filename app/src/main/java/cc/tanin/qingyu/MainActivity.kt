package cc.tanin.qingyu

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.vpn.QingyuVpnService
import cc.tanin.qingyu.ui.QingyuNavHost
import cc.tanin.qingyu.ui.QingyuViewModel
import cc.tanin.qingyu.ui.components.ConnectPreflightDialog
import cc.tanin.qingyu.ui.components.LocalQyHapticsEnabled
import cc.tanin.qingyu.ui.theme.QingyuTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 轻羽主 Activity：
 * - edge-to-edge + Compose 根容器；
 * - `qingyu://on|off|mode|import|node|update` 深链处理（对应 v0.8.1 原型深链页）；
 * - VPN 授权弹窗（`VpnService.prepare`）与 [QingyuVpnService] 的启停、状态广播接收。
 */
class MainActivity : ComponentActivity() {

    private val viewModel: QingyuViewModel by viewModels()

    private val vpnConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                connectNow()
            } else {
                DiagLog.add("VPN", "用户取消了系统 VPN 授权")
                viewModel.setConnected(false)
                viewModel.showToast("未授予 VPN 权限，连接未开启")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val toastMessage by viewModel.toast.collectAsState()
            val onToastConsumed: () -> Unit = remember { { viewModel.clearToast() } }
            val onToggleConnect: () -> Unit = remember { { toggleConnect() } }
            QingyuRoot(
                viewModel = viewModel,
                toastMessage = toastMessage,
                onToastConsumed = onToastConsumed,
                onToggleConnect = onToggleConnect,
                onConnectApproved = { proceedVpnConnect() },
            )
        }
        handleDeepLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    private fun toggleConnect() {
        if (viewModel.state.value.connected) {
            viewModel.setConnected(false)
            QingyuVpnService.stop(this)
        } else {
            // v0.3.2：先跑启动前防呆预检；通过后由 connectApproved 回调用 proceedVpnConnect() 发起授权与启动
            viewModel.requestConnectPreflight()
        }
    }

    /** 预检通过（或用户选择「仍然启动」/ 一键切换后）：发起系统 VPN 授权并启动内核。 */
    private fun proceedVpnConnect() {
        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            vpnConsentLauncher.launch(prepare)
        } else {
            connectNow()
        }
    }

    private fun connectNow() {
        val runMode = viewModel.state.value.runMode
        // 不在启动前就把状态置为已连接：必须等内核 /version 验证通过后由服务广播回真实状态
        viewModel.setConnecting(true)
        viewModel.showToast(
            if (runMode == RunMode.ROOT) "正在请求 Root 并启动 mihomo 内核…" else "正在启动 mihomo 内核…"
        )
        QingyuVpnService.start(this, runMode.storageKey)
    }

    private fun handleDeepLink(intent: Intent?) {
        if (intent == null) return
        // v0.2.3：从文件管理器 / 浏览器 / 微信「用其他应用打开」→ ACTION_VIEW 打开 .yaml / .yml / .conf
        if (intent.action == Intent.ACTION_VIEW) {
            val viewData = intent.data
            if (viewData != null && viewData.scheme != "qingyu") {
                handleViewFile(viewData)
                return
            }
        }
        val data = intent.data ?: return
        if (data.scheme != "qingyu") return
        when (data.host) {
            "on" -> {
                DiagLog.add("DEEPLINK", "qingyu://on")
                toggleConnect()
            }
            "off" -> {
                DiagLog.add("DEEPLINK", "qingyu://off")
                viewModel.setConnected(false)
                QingyuVpnService.stop(this)
            }
            "mode" -> viewModel.setMode(data.getQueryParameter("v") ?: "rule")
            "import" -> {
                // v0.2.3：qingyu://import?url=...&name=... → 自动识别 Clash YAML / Loon .conf 并导入配置档案
                val url = data.getQueryParameter("url")
                val name = data.getQueryParameter("name").orEmpty()
                if (url.isNullOrBlank()) {
                    viewModel.showToast("深链缺少 url 参数")
                } else {
                    DiagLog.add("DEEPLINK", "qingyu://import → 导入配置（自动识别 Clash YAML / Loon .conf）")
                    viewModel.importConfigFromUrl(url, name)
                }
                viewModel.navigateTo("import_yaml")
            }
            "node" -> {
                val id = data.getQueryParameter("id")
                if (id.isNullOrBlank()) viewModel.showToast("深链缺少 id 参数") else viewModel.selectNode(id)
            }
            "update" -> viewModel.refreshSubscriptions()
            else -> DiagLog.add("DEEPLINK", "未识别的深链：$data")
        }
    }

    /** 处理 ACTION_VIEW：外部应用「用轻羽打开」.yaml / .yml / .conf 文件。 */
    private fun handleViewFile(uri: Uri) {
        val path = (uri.lastPathSegment ?: uri.path ?: uri.toString()).lowercase()
        val looksConf = path.endsWith(".yaml") || path.endsWith(".yml") || path.endsWith(".conf") || path.endsWith(".txt")
        if (!looksConf) {
            val mime = runCatching { contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
            val looksMime = mime.contains("yaml") || mime.contains("yml") || mime.contains("conf") || mime.startsWith("text/")
            if (!looksMime) {
                DiagLog.add("DEEPLINK", "忽略非配置文件：$uri（type=$mime）")
                return
            }
        }
        DiagLog.add("DEEPLINK", "ACTION_VIEW 打开配置文件：$uri")
        viewModel.importConfigFromUri(uri)
        viewModel.navigateTo("import_yaml")
    }
}

/**
 * 根组合：只在主题（theme）真正变化时重组；主题不变时任何 AppState 变化都不会重组到 NavHost，
 * 状态由各个目的地页面在自身作用域内通过 `viewModel.state.collectAsState()` 收集。
 */
@Composable
private fun QingyuRoot(
    viewModel: QingyuViewModel,
    toastMessage: String?,
    onToastConsumed: () -> Unit,
    onToggleConnect: () -> Unit,
    onConnectApproved: () -> Unit,
) {
    val theme by remember {
        viewModel.state.map { it.theme }.distinctUntilChanged()
    }.collectAsState(initial = viewModel.state.value.theme)
    // v0.3.3：全局触感震动开关（设置 → 外观与主题 → 触感震动反馈），关闭后全 App 触感即时静默
    val hapticsEnabled by remember {
        viewModel.state.map { it.hapticsEnabled }.distinctUntilChanged()
    }.collectAsState(initial = viewModel.state.value.hapticsEnabled)
    val context = LocalContext.current
    val preflight by viewModel.preflight.collectAsState()

    LaunchedEffect(viewModel) {
        viewModel.connectApproved.collect { onConnectApproved() }
    }

    DisposableEffect(viewModel, context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == QingyuVpnService.BROADCAST_STATUS) {
                    viewModel.onVpnStatus(
                        connected = intent.getBooleanExtra(QingyuVpnService.EXTRA_CONNECTED, false),
                        engine = intent.getBooleanExtra(QingyuVpnService.EXTRA_ENGINE, false),
                        message = intent.getStringExtra(QingyuVpnService.EXTRA_MESSAGE).orEmpty(),
                    )
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(QingyuVpnService.BROADCAST_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    CompositionLocalProvider(LocalQyHapticsEnabled provides hapticsEnabled) {
        QingyuTheme(theme = theme) {
            QingyuNavHost(
                viewModel = viewModel,
                toastMessage = toastMessage,
                onToastConsumed = onToastConsumed,
                onToggleConnect = onToggleConnect,
            )
            // v0.3.2：启动前防呆弹窗（挂在根组合，任何入口触发连接都会经过）
            preflight?.let { decision ->
                ConnectPreflightDialog(
                    decision = decision,
                    onSwitchAndConnect = { id -> viewModel.preflightSwitchAndConnect(id) },
                    onProceedAnyway = { viewModel.preflightProceedAnyway() },
                    onDismiss = { viewModel.dismissPreflight() },
                )
            }
        }
    }
}
