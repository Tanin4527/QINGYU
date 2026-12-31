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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.parser.DeepLinkParser
import cc.tanin.qingyu.core.parser.DeepLinkRequest
import cc.tanin.qingyu.core.vpn.QingyuVpnService
import cc.tanin.qingyu.ui.QingyuNavHost
import cc.tanin.qingyu.ui.QingyuViewModel
import cc.tanin.qingyu.ui.components.ConnectPreflightDialog
import cc.tanin.qingyu.ui.components.LocalQyHapticsEnabled
import cc.tanin.qingyu.ui.theme.LocalQyColors
import cc.tanin.qingyu.ui.theme.QingyuTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 轻羽主 Activity：
 * - edge-to-edge + Compose 根容器；
 * - `qingyu://on|off|mode|import|node|update` 深链与 ACTION_VIEW 文件导入：
 *   先经 [DeepLinkParser] 解析并排队，等真实状态读盘完成后再弹确认框，
 *   用户确认前不执行任何外部请求；
 * - VPN 授权弹窗（`VpnService.prepare`，仅免 Root 模式）与 [QingyuVpnService]
 *   的启停、状态广播接收。
 */
class MainActivity : ComponentActivity() {

    private val viewModel: QingyuViewModel by viewModels()

    /** 已解析、等待状态就绪或等待用户逐个确认的外部请求队列。 */
    private val pendingDeepLinks = ArrayDeque<DeepLinkRequest>()

    /** 当前正在弹窗确认的外部请求；同一时间只展示一个。 */
    private var pendingRequest by mutableStateOf<DeepLinkRequest?>(null)

    /** 是否已有一个协程在等待 [QingyuApp.stateLoaded]，避免重复轮询。 */
    private var waitingForStateLoaded = false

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
        // 在进入组合之前取一次快照，作为 collectAsState 的初始值（首帧即正确，且不触发 Lint）
        val initialSnapshot = viewModel.state.value
        val initialLogCount = DiagLog.lines.value.size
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
                pendingDeepLink = pendingRequest,
                onConfirmDeepLink = { confirmPendingDeepLink() },
                onCancelDeepLink = { cancelPendingDeepLink() },
                initialTheme = initialSnapshot.theme,
                initialHapticsEnabled = initialSnapshot.hapticsEnabled,
                initialLogCount = initialLogCount,
            )
        }
        handleDeepLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        // 冷启动排队的请求若在后台期间已等到状态就绪，回到前台时再弹确认框。
        flushPendingDeepLinks()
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

    /**
     * 预检通过（或用户选择「仍然启动」/ 一键切换后）：启动内核。
     *
     * Root 模式走 TUN / Root 通道，不需要系统 VPN 授权，直接启动；
     * 只有免 Root 的 VPN 模式才调用 [VpnService.prepare] 并按需弹授权框。
     */
    private fun proceedVpnConnect() {
        if (viewModel.state.value.runMode == RunMode.ROOT) {
            connectNow()
            return
        }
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

    /**
     * 外部入口只做解析与排队，绝不直接执行：
     * - `qingyu://...` 交给 [DeepLinkParser.parse]；
     * - ACTION_VIEW 的 content/file 配置文件交给 [DeepLinkParser.parseActionView]；
     * - 未知 / 参数非法的请求只记日志与提示，不改变任何状态。
     */
    private fun handleDeepLink(intent: Intent?) {
        if (intent == null) return
        val data = intent.data ?: return

        if (intent.action == Intent.ACTION_VIEW && data.scheme != "qingyu") {
            handleViewFile(data)
            return
        }
        if (data.scheme != "qingyu") return

        val request = DeepLinkParser.parse(data.toString()) ?: return
        enqueueDeepLink(request)
    }

    /** ACTION_VIEW：外部应用「用轻羽打开」.yaml / .yml / .conf 文件，同样先排队确认。 */
    private fun handleViewFile(uri: Uri) {
        val mime = runCatching { contentResolver.getType(uri) }.getOrNull().orEmpty()
        val source = referrer?.host?.takeIf { it.isNotBlank() }
            ?: uri.authority.orEmpty()
        val request = DeepLinkParser.parseActionView(
            rawUri = uri.toString(),
            mimeType = mime,
            source = source,
        )
        if (request == null) {
            // 不把完整 URI 写进日志：content URI 可能带文档 id 等外部信息。
            DiagLog.add(
                "DEEPLINK",
                "忽略非配置文件：scheme=${uri.scheme.orEmpty()}，type=${mime.ifBlank { "未知" }}",
            )
            return
        }
        enqueueDeepLink(request)
    }

    private fun enqueueDeepLink(request: DeepLinkRequest) {
        if (request is DeepLinkRequest.Unknown || !request.requiresConfirm) {
            DiagLog.add("DEEPLINK", request.summary)
            viewModel.showToast(request.summary)
            return
        }
        pendingDeepLinks.addLast(request)
        DiagLog.add("DEEPLINK", "收到外部请求，等待确认：${request.summary}")
        flushPendingDeepLinks()
    }

    /**
     * 冷启动竞态防护：真实状态从 DataStore 读完前只排队，不弹框、不 mutate，
     * 避免把默认示例状态写回。状态就绪后只把队首请求送进确认框，
     * 因此每个请求最多被展示 / 执行一次。
     */
    private fun flushPendingDeepLinks() {
        if (pendingRequest != null || pendingDeepLinks.isEmpty()) return
        if (!isStateLoaded()) {
            waitForStateLoaded()
            return
        }
        pendingRequest = pendingDeepLinks.removeFirst()
    }

    private fun isStateLoaded(): Boolean =
        (application as? QingyuApp)?.stateLoaded == true

    private fun waitForStateLoaded() {
        if (waitingForStateLoaded) return
        waitingForStateLoaded = true
        lifecycleScope.launch {
            try {
                while (!isStateLoaded()) {
                    delay(100)
                }
            } finally {
                waitingForStateLoaded = false
            }
            flushPendingDeepLinks()
        }
    }

    private fun confirmPendingDeepLink() {
        val request = pendingRequest ?: return
        // 先清掉当前请求再执行，保证同一请求不会被重复确认或重复执行。
        pendingRequest = null
        executeDeepLink(request)
        flushPendingDeepLinks()
    }

    private fun cancelPendingDeepLink() {
        val request = pendingRequest ?: return
        pendingRequest = null
        DiagLog.add("DEEPLINK", "用户拒绝外部请求：${request.summary}")
        viewModel.showToast("已取消外部请求")
        flushPendingDeepLinks()
    }

    /** 仅在用户已确认、且真实状态已就绪后调用。 */
    private fun executeDeepLink(request: DeepLinkRequest) {
        when (request) {
            DeepLinkRequest.Connect -> {
                if (viewModel.state.value.connected) {
                    // qingyu://on 幂等：已连接时什么都不做，绝不 toggle 成断开。
                    DiagLog.add("DEEPLINK", "qingyu://on：已连接，保持连接")
                    viewModel.showToast("已连接")
                } else {
                    DiagLog.add("DEEPLINK", "用户确认外部请求：${request.summary}")
                    viewModel.requestConnectPreflight()
                }
            }
            DeepLinkRequest.Disconnect -> {
                DiagLog.add("DEEPLINK", "用户确认外部请求：${request.summary}")
                viewModel.setConnected(false)
                QingyuVpnService.stop(this)
            }
            is DeepLinkRequest.SetMode -> {
                DiagLog.add("DEEPLINK", "用户确认外部请求：${request.summary}")
                viewModel.setMode(request.mode)
            }
            is DeepLinkRequest.ImportUrl -> {
                // 日志只写脱敏链接，原始 url 可能带订阅 token。
                DiagLog.add("DEEPLINK", "用户确认外部请求：${request.summary}")
                viewModel.importConfigFromUrl(request.url, request.name, autoActivate = false)
                viewModel.navigateTo("import_yaml")
            }
            is DeepLinkRequest.SelectNode -> {
                DiagLog.add("DEEPLINK", "用户确认外部请求：${request.summary}")
                viewModel.selectNode(request.id)
            }
            DeepLinkRequest.RefreshSubscriptions -> {
                DiagLog.add("DEEPLINK", "用户确认外部请求：${request.summary}")
                viewModel.refreshSubscriptions()
            }
            is DeepLinkRequest.ImportFile -> {
                DiagLog.add("DEEPLINK", "用户确认外部请求：${request.summary}")
                viewModel.importConfigFromUri(Uri.parse(request.uri), autoActivate = false)
                viewModel.navigateTo("import_yaml")
            }
            is DeepLinkRequest.Unknown -> {
                DiagLog.add("DEEPLINK", request.summary)
                viewModel.showToast(request.summary)
            }
        }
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
    pendingDeepLink: DeepLinkRequest?,
    onConfirmDeepLink: () -> Unit,
    onCancelDeepLink: () -> Unit,
    // 组合开始前在 Activity.onCreate 里读到的初始值，避免在组合期间直接读 StateFlow.value（Lint StateFlowValueCalledInComposition）
    initialTheme: String,
    initialHapticsEnabled: Boolean,
    initialLogCount: Int,
) {
    val theme by remember {
        viewModel.state.map { it.theme }.distinctUntilChanged()
    }.collectAsState(initial = initialTheme)
    // v0.3.3：全局触感震动开关（设置 → 外观与主题 → 触感震动反馈），关闭后全 App 触感即时静默
    val hapticsEnabled by remember {
        viewModel.state.map { it.hapticsEnabled }.distinctUntilChanged()
    }.collectAsState(initial = initialHapticsEnabled)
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
                initialLogCount = initialLogCount,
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
            // H-02：外部深链 / 文件导入确认框。未确认不执行，取消只记日志。
            pendingDeepLink?.let { request ->
                val colors = LocalQyColors.current
                AlertDialog(
                    onDismissRequest = onCancelDeepLink,
                    containerColor = colors.surface,
                    titleContentColor = colors.text,
                    title = {
                        Text(
                            text = "来自外部的请求",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    text = {
                        Text(
                            text = "${request.summary}\n\n确认后才会执行；取消不会改变当前状态。",
                            color = colors.text2,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = onConfirmDeepLink) {
                            Text(
                                text = "确定",
                                color = colors.accent,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = onCancelDeepLink) {
                            Text(
                                text = "取消",
                                color = colors.text2,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    },
                )
            }
        }
    }
}
