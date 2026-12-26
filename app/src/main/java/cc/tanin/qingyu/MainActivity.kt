package cc.tanin.qingyu

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.vpn.QingyuVpnService
import cc.tanin.qingyu.ui.QingyuNavHost
import cc.tanin.qingyu.ui.QingyuViewModel
import cc.tanin.qingyu.ui.theme.QingyuTheme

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
            val state by viewModel.state.collectAsState()
            val toastMessage by viewModel.toast.collectAsState()

            QingyuTheme(theme = state.theme) {
                DisposableEffect(Unit) {
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) {
                            if (intent?.action == QingyuVpnService.BROADCAST_STATUS) {
                                viewModel.onVpnStatus(
                                    connected = intent.getBooleanExtra(QingyuVpnService.EXTRA_CONNECTED, false),
                                    engine = intent.getBooleanExtra(QingyuVpnService.EXTRA_ENGINE, false),
                                )
                            }
                        }
                    }
                    ContextCompat.registerReceiver(
                        this@MainActivity,
                        receiver,
                        IntentFilter(QingyuVpnService.BROADCAST_STATUS),
                        ContextCompat.RECEIVER_NOT_EXPORTED,
                    )
                    onDispose { runCatching { this@MainActivity.unregisterReceiver(receiver) } }
                }

                QingyuNavHost(
                    viewModel = viewModel,
                    toastMessage = toastMessage,
                    onToastConsumed = { viewModel.clearToast() },
                    onToggleConnect = { toggleConnect() },
                )
            }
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
            val prepare = VpnService.prepare(this)
            if (prepare != null) {
                vpnConsentLauncher.launch(prepare)
            } else {
                connectNow()
            }
        }
    }

    private fun connectNow() {
        val runMode = viewModel.state.value.runMode
        viewModel.setConnected(true)
        QingyuVpnService.start(this, runMode.storageKey)
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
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
                val url = data.getQueryParameter("url")
                if (url.isNullOrBlank()) {
                    viewModel.showToast("深链缺少 url 参数")
                } else {
                    viewModel.importSubscription(url)
                    viewModel.navigateTo("uri_import")
                }
            }
            "node" -> {
                val id = data.getQueryParameter("id")
                if (id.isNullOrBlank()) viewModel.showToast("深链缺少 id 参数") else viewModel.selectNode(id)
            }
            "update" -> viewModel.refreshSubscriptions()
            else -> DiagLog.add("DEEPLINK", "未识别的深链：$data")
        }
    }
}
