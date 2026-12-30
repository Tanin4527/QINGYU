package cc.tanin.qingyu.core.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import cc.tanin.qingyu.MainActivity
import cc.tanin.qingyu.QingyuApp
import cc.tanin.qingyu.R
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoEngine
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.runtimePorts
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.root.RootManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 轻羽连接服务（v0.2.0 · mihomo 真内核）。
 *
 * - **Root 模式**：先 [RootManager.requestRoot] 主动请求授权，再由 [MihomoEngine] 通过 `su -c` 启动
 *   `libmihomo.so`，配置 `tun.enable: true` 由 mihomo 直开 `/dev/tun`（不占用系统 VPN 槽位）。
 * - **免 Root 模式**：用 `VpnService.Builder` 建立无路由占位 TUN（`addAddress("172.19.0.1", 30)`，
 *   不添加默认路由、不劫持流量；按 `state.appBypass` 排除应用），再由 [MihomoEngine] 以应用进程启动
 *   `libmihomo.so`，提供本机 `mixed-port: 7890` 与本地控制器 `127.0.0.1:9090`。
 * - 启动、停止全部在服务级协程作用域 [serviceScope] 上由 [lifecycleMutex] 串行执行（su / 进程等待不能阻塞主线程，全部以挂起函数 + 协程串行执行）。
 * - 只有 [MihomoEngine.start] 内部轮询 `GET /version` 成功后才广播 `connected=true`；
 *   失败时广播真实错误文本（[EXTRA_MESSAGE]），绝不伪造已连接。
 */
class QingyuVpnService : VpnService() {

    companion object {
        const val ACTION_START = "cc.tanin.qingyu.action.START_VPN"
        const val ACTION_STOP = "cc.tanin.qingyu.action.STOP_VPN"
        const val EXTRA_RUN_MODE = "extra_run_mode"
        const val BROADCAST_STATUS = "cc.tanin.qingyu.broadcast.VPN_STATUS"
        const val EXTRA_CONNECTED = "connected"
        const val EXTRA_ENGINE = "engine"
        const val EXTRA_VERSION = "engine_version"
        const val EXTRA_MESSAGE = "message"

        private const val NETWORK_RECONNECT_DEBOUNCE_MS = 1_000L
        private const val NETWORK_EVENT_SUPPRESS_MS = 2_000L
        private const val CHANNEL_ID = "qingyu_vpn"
        private const val NOTIFICATION_ID = 1001

        /** 分应用代理样例 key → 真实包名（Settings 里的「分应用代理」开关）。 */
        private val bypassPackages = mapOf(
            "wechat" to "com.tencent.mm",
            "amap" to "com.autonavi.minimap",
            "chrome" to "com.android.chrome",
            "telegram" to "org.telegram.messenger",
            "youtube" to "com.google.android.youtube",
        )

        private var instance: QingyuVpnService? = null

        fun isRunning(): Boolean = instance?.connected == true

        fun start(context: Context, runMode: String) {
            val intent = Intent(context, QingyuVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RUN_MODE, runMode)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, QingyuVpnService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }.onFailure {
                context.stopService(Intent(context, QingyuVpnService::class.java))
            }
        }
    }

    private val engine: MihomoEngine by lazy { MihomoEngine(applicationContext) }
    /** v0.3.3：服务级协程作用域 + 互斥锁，取代原来的单线程 Executor 与 runBlocking。 */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stopping = AtomicBoolean(false)

    @Volatile
    private var connected: Boolean = false
    private var tunInterface: ParcelFileDescriptor? = null

    @Volatile
    private var currentRunMode: RunMode = RunMode.VPN

    // VPN-59：默认网络切换（Wi-Fi/蜂窝）时防抖重连，避免内核 TUN 接口丢失后
    // 内核自行退出而界面仍显示已连接。回调只在连接态注册，停止/销毁时注销。
    private val networkCallbackRegistered = AtomicBoolean(false)
    private val networkReconnectRunning = AtomicBoolean(false)

    @Volatile
    private var networkDebounceJob: Job? = null

    @Volatile
    private var lastDefaultNetwork: Network? = null

    @Volatile
    private var lastLinkSignature: String? = null

    /** 注册/重连刚完成时的网络事件多为自身 TUN 变化引起的，短暂抑制防自触发循环。 */
    @Volatile
    private var networkEventsSuppressedUntilMs: Long = 0L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!connected || stopping.get()) return
            val previous = lastDefaultNetwork
            if (previous == network) return
            lastDefaultNetwork = network
            // previous == null 表示此前无默认网络（离线后恢复）或基线未建立；
            // 注册时已用 activeNetwork 建立基线，故这里视为真实网络切换/恢复。
            scheduleNetworkReconnect("默认网络变更")
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (!connected || stopping.get()) return
            if (network != lastDefaultNetwork) return
            val signature = linkSignature(linkProperties)
            if (signature == lastLinkSignature) return
            lastLinkSignature = signature
            scheduleNetworkReconnect("链路属性变更")
        }

        override fun onLost(network: Network) {
            if (network == lastDefaultNetwork) {
                lastDefaultNetwork = null
                lastLinkSignature = null
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        engine.onUnexpectedExit = {
            mainHandler.post {
                if (connected) {
                    connected = false
                    runCatching { tunInterface?.close() }
                    tunInterface = null
                    unregisterNetworkCallback()
                    DiagLog.add("VPN", "mihomo 内核已退出，连接断开")
                    broadcastStatus(message = "mihomo 内核已退出，连接已断开")
                    updateNotification()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent == null -> {
                // H-04：系统回收后 START_STICKY 重建。不能用 RunMode.fromKey(null)
                // 回落成 VPN（Root 会被静默降级成占位 TUN），先恢复上次真实 runMode。
                // DataStore 读取是异步的，返回时还不知道结果：保持 START_STICKY，
                // 否则恢复成功后下一次被回收就不会再重建；读不到时 restore 分支会
                // 明确 stopForeground + stopSelf()，显式停止后系统不会再重启本服务。
                restoreAfterSystemRecreate()
            }
            intent.action == ACTION_STOP -> {
                stopVpnAsync(stopSelfAfter = true)
                return START_NOT_STICKY
            }
            else -> {
                val runMode = RunMode.fromKey(intent.getStringExtra(EXTRA_RUN_MODE))
                startVpn(runMode)
            }
        }
        return START_STICKY
    }

    /**
     * H-04：`intent == null`（系统重建）时恢复上次运行模式。
     *
     * 内存里已有真实状态（`stateLoaded`）就直接用；否则在协程里读 DataStore
     * （3 秒超时，不阻塞主线程）。拿到真实状态才 [startVpn]；读不到就不自动
     * 连接，记日志、广播并自退出，不残留前台通知。
     */
    private fun restoreAfterSystemRecreate() {
        val app = application as? QingyuApp
        if (app != null && app.stateLoaded) {
            val runMode = app.latestState.runMode
            DiagLog.add("VPN", "服务被系统回收，按上次运行模式恢复：${runMode.storageKey}")
            startVpn(runMode)
            return
        }
        // 读盘期间先保持前台状态；读不到时 stopSelfAfterFailure 会移除通知并自退出。
        startForegroundCompat()
        serviceScope.launch {
            val loaded = lifecycleMutex.withLock {
                runCatching {
                    withTimeoutOrNull(3_000) { app?.configStore?.state?.first() }
                }.getOrNull()
            }
            if (loaded == null) {
                DiagLog.add("VPN", "服务被系统回收，未自动重连（读不到真实配置）")
                stopSelfAfterFailure("服务被系统回收，未自动重连（读不到真实配置）")
                return@launch
            }
            app?.updateState(loaded)
            // 读盘期间收到停止指令就不要再把连接拉起来。
            if (stopping.get()) return@launch
            DiagLog.add("VPN", "服务被系统回收，按上次运行模式恢复：${loaded.runMode.storageKey}")
            startVpn(loaded.runMode)
        }
    }

    /**
     * H-12：启动失败统一收尾。主线程广播错误、刷新通知后移除前台通知并
     * `stopSelf()`，避免失败后通知栏残留一个「未连接」的前台服务。
     * `updateNotification()` 必须在 `stopForeground(STOP_FOREGROUND_REMOVE)`
     * 之前调用，否则会把刚移除的通知重新贴回去。
     */
    private fun stopSelfAfterFailure(message: String) {
        connected = false
        unregisterNetworkCallback()
        mainHandler.post {
            broadcastStatus(message = message)
            updateNotification()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onRevoke() {
        DiagLog.add("VPN", "系统或其他 VPN 应用撤销了轻羽的 VPN 权限")
        stopVpnAsync(stopSelfAfter = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        runCatching { engine.stop() }
        runCatching { tunInterface?.close() }
        tunInterface = null
        connected = false
        MihomoRuntime.setRunning(false)
        engine.onUnexpectedExit = null
        instance = null
        serviceScope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------ 启动

    private fun startVpn(runMode: RunMode) {
        currentRunMode = runMode
        stopping.set(false)
        startForegroundCompat()
        serviceScope.launch {
            lifecycleMutex.withLock {
                runCatching { startInternal(runMode) }.onFailure { e -> handleStartFailure(e) }
                // VPN-59：连接建立（含旧隧道保留）后才注册网络回调；
                // 已注册时 registerNetworkCallback 内部直接返回，不重复注册。
                if (connected && !stopping.get()) registerNetworkCallback()
            }
        }
    }

    private fun handleStartFailure(e: Throwable) {
        DiagLog.add("VPN", "启动异常：${e.message ?: e.javaClass.simpleName}")
        if (engine.isRunning()) {
            // VPN-54：启动异常但旧内核仍在线时保留旧 TUN 与连接状态，
            // 不停内核、不自退出，避免 connected=true && tunInterface==null。
            connected = true
            mainHandler.post {
                broadcastStatus(message = "启动异常，旧隧道保持运行：${e.message ?: "未知错误"}")
                updateNotification()
            }
        } else {
            connected = false
            runCatching { engine.stop() }
            // H-12：异常也要自退出，不残留前台通知。
            stopSelfAfterFailure("启动失败：${e.message ?: "未知错误"}")
        }
    }

    // ------------------------------------------------------------ VPN-59 网络切换重连

    private fun linkSignature(linkProperties: LinkProperties): String =
        buildString {
            append(linkProperties.interfaceName ?: "")
            append('|')
            append(linkProperties.dnsServers.joinToString(","))
            append('|')
            append(linkProperties.routes.joinToString(",") { "${it.destination}/${it.gateway}" })
        }

    /** 以当前默认网络为基线，避免注册时立刻回调的 onAvailable 误触发重连。 */
    private fun refreshNetworkBaseline() {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val active = runCatching { manager.activeNetwork }.getOrNull()
        lastDefaultNetwork = active
        lastLinkSignature = active
            ?.let { runCatching { manager.getLinkProperties(it) }.getOrNull() }
            ?.let { linkSignature(it) }
        networkEventsSuppressedUntilMs = SystemClock.elapsedRealtime() + NETWORK_EVENT_SUPPRESS_MS
    }

    private fun registerNetworkCallback() {
        if (!networkCallbackRegistered.compareAndSet(false, true)) return
        val manager = getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            networkCallbackRegistered.set(false)
            return
        }
        refreshNetworkBaseline()
        runCatching {
            manager.registerDefaultNetworkCallback(networkCallback, mainHandler)
        }.onFailure { e ->
            networkCallbackRegistered.set(false)
            DiagLog.add("VPN", "网络回调注册失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun unregisterNetworkCallback() {
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        if (!networkCallbackRegistered.compareAndSet(true, false)) return
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { manager.unregisterNetworkCallback(networkCallback) }
    }

    /**
     * 防抖 ~1s 后重连：窗口内连续事件只保留最后一次；
     * 已有重连在跑时直接忽略，避免并发重复重启内核。
     */
    private fun scheduleNetworkReconnect(reason: String) {
        if (!connected || stopping.get()) return
        if (SystemClock.elapsedRealtime() < networkEventsSuppressedUntilMs) return
        if (networkReconnectRunning.get()) return
        networkDebounceJob?.cancel()
        networkDebounceJob = serviceScope.launch {
            delay(NETWORK_RECONNECT_DEBOUNCE_MS)
            // 进入实际重连后不再让 unregister 取消本协程：
            // 停止指令会经 lifecycleMutex 串行排在重连之后执行。
            networkDebounceJob = null
            if (!connected || stopping.get()) return@launch
            if (!networkReconnectRunning.compareAndSet(false, true)) return@launch
            try {
                lifecycleMutex.withLock {
                    // 锁内复查：等待期间可能已收到停止指令或连接已断开。
                    if (!connected || stopping.get()) return@withLock
                    DiagLog.add("VPN", "网络切换触发内核重连（$reason）")
                    runCatching { startInternal(currentRunMode) }
                        .onFailure { e -> handleStartFailure(e) }
                }
            } finally {
                networkReconnectRunning.set(false)
                // 重连本身会改变 TUN/默认网络，刷新基线并短暂抑制，
                // 防止自身引起的网络事件再次触发重连形成循环。
                // 回调在整个重连期间保持注册，不在此重复注册。
                if (connected && !stopping.get()) refreshNetworkBaseline()
            }
        }
    }

    private suspend fun startInternal(runMode: RunMode) {
        val app = application as? QingyuApp
        // v0.2.1：服务可能在 App 进程刚被拉起（UI 未打开 / 由远程指令或 Root 守护 am 启动）时运行，
        // 此时 latestState 还只是默认示例数据——先同步从 DataStore 读出真实配置，再生成运行时 YAML。
        val state: AppState = if (app != null && app.stateLoaded) {
            app.latestState
        } else {
            val loaded = runCatching {
                app?.configStore?.state?.first()
            }.getOrNull()
            if (loaded != null) {
                app?.updateState(loaded)
                loaded
            } else {
                app?.latestState ?: AppState()
            }
        }
        // VPN-54：冷启动时 MihomoRuntime.MIXED_PORT 还是过期默认值（7890），
        // engine.start() 尚未回写；按 state.general 现算本次实际混合/HTTP 端口再打日志。
        val runtimeHttpPort = runtimePorts(state.general.wifiHttpPort, state.general.wifiSocks5Port).httpPort
        DiagLog.add(
            "VPN",
            "开始连接：${if (runMode == RunMode.ROOT) "Root 模式（mihomo 直开 /dev/tun）" else "免 Root 模式（mihomo 本机混合端口 $runtimeHttpPort）"}"
        )

        // v0.3.7（S-03 收尾）：不再在 engine.start() 之前提前 engine.stop()——
        // 由 MihomoEngine.start() 先对候选配置跑 mihomo -t 预检，预检失败时旧隧道保持运行。
        // VPN-54：旧 tunInterface 同理不在这里关——仅在 engine.start() 返回 true 后
        // 才关闭旧 TUN 并替换新 pfd；预检/启动失败且旧内核仍在线时保留旧 TUN，
        // connected 也保持旧隧道的真实状态，不提前置 false。

        if (runMode == RunMode.ROOT) {
            val root = RootManager.requestRoot()
            mainHandler.post { broadcastStatus(message = root.detail) }
            if (!root.available) {
                if (engine.isRunning()) {
                    // VPN-54：Root 预检失败但旧内核仍在线——保留旧 TUN，不自退出。
                    DiagLog.add("VPN", "Root 模式连接中止，旧隧道保持运行：${root.detail}")
                    connected = true
                    mainHandler.post {
                        broadcastStatus(message = "Root 模式连接中止，旧隧道保持运行：${root.detail}")
                        updateNotification()
                    }
                    return
                }
                DiagLog.add("VPN", "Root 模式连接中止：${root.detail}")
                connected = false
                // H-12：Root 不可用也要自退出，不残留前台通知。
                stopSelfAfterFailure(root.detail)
                return
            }
        }

        var pfd: ParcelFileDescriptor? = null
        if (runMode == RunMode.VPN) {
            pfd = establishPlaceholderTun(state)
            if (pfd != null) {
                DiagLog.add(
                    "VPN",
                    "免 Root：VpnService TUN 占位接口已建立（172.19.0.1/30，不添加路由、不接管流量）；mihomo 以应用进程运行于 127.0.0.1:$runtimeHttpPort"
                )
            } else {
                DiagLog.add("VPN", "VpnService TUN 占位接口建立失败；mihomo 仍会尝试以本机混合端口运行")
            }
        }

        val ok = engine.start(state, pfd?.fd)
        if (!ok) {
            // VPN-54：失败只关本次新建的 pfd，绝不碰旧 tunInterface。
            if (pfd != null && pfd !== tunInterface) runCatching { pfd.close() }
            val err = MihomoRuntime.lastError.value.ifBlank { "mihomo 内核启动失败" }
            if (engine.isRunning()) {
                // v0.3.7：新配置预检失败但旧隧道仍在运行（S-03）——保留旧隧道，不 stopSelf、不停内核。
                // VPN-54：旧 tunInterface 原样保留，避免 connected=true && tunInterface==null。
                DiagLog.add("VPN", "新配置未生效，旧隧道保持运行：$err")
                connected = true
                mainHandler.post {
                    broadcastStatus(message = "新配置未生效，旧隧道保持运行：$err")
                    updateNotification()
                }
                return
            }
            DiagLog.add("VPN", "连接失败：$err")
            // 旧内核也不在线时才清理旧 TUN（成功/保留路径都不会走到这里）。
            runCatching { tunInterface?.close() }
            tunInterface = null
            connected = false
            // H-12：内核启动失败也要自退出，不残留前台通知。
            stopSelfAfterFailure(err)
            return
        }
        // VPN-54：engine.start() 成功后才替换并关闭旧 TUN（先赋值再关旧的，无 null 窗口）。
        val oldTunInterface = tunInterface
        tunInterface = pfd
        if (oldTunInterface != null && oldTunInterface !== pfd) {
            runCatching { oldTunInterface.close() }
        }
        connected = true
        val ver = MihomoRuntime.version.value.ifBlank { "?" }
        val modeText = if (runMode == RunMode.ROOT) "Root 直开 /dev/tun" else "本机混合端口 $runtimeHttpPort"
        DiagLog.add("VPN", "连接成功：mihomo $ver · $modeText")
        mainHandler.post {
            broadcastStatus(message = "已连接 · mihomo $ver · $modeText")
            updateNotification()
        }
    }

    private fun establishPlaceholderTun(state: AppState): ParcelFileDescriptor? {
        return runCatching {
            val builder = Builder()
                .setSession("轻羽 · mihomo")
                .setMtu(1500)
                .addAddress("172.19.0.1", 30)
            // APP-128 分应用代理：独立存储三态（OFF/BYPASS/PROXY_ONLY）优先；
            // 未显式保存过时沿用旧版示例绕过开关，避免升级后行为突变。
            // plan() 保证自身永不进 VPN（控制器/远控链路防死锁），allowed/disallowed 不混用；
            // 不存在的包名逐个 try/catch 容错，不让单个失效包名拖垮 TUN 建立。
            val legacyBypass = state.appBypass.entries
                .filter { it.value }
                .mapNotNull { bypassPackages[it.key] }
            val plan = PerAppProxyStore.resolvePlan(
                config = PerAppProxyStore.load(this),
                configured = PerAppProxyStore.isConfigured(this),
                legacyBypassPackages = legacyBypass,
                selfPackage = packageName,
            )
            if (plan.emptyProxyOnly) {
                DiagLog.add("VPN", "分应用代理为「仅代理勾选」但未勾选任何应用，已回退为全部走代理（自身除外）")
            }
            plan.allowed.forEach { pkg ->
                runCatching { builder.addAllowedApplication(pkg) }
                    .onFailure { DiagLog.add("VPN", "分应用白名单跳过 $pkg：${it.message ?: it.javaClass.simpleName}") }
            }
            plan.disallowed.forEach { pkg ->
                runCatching { builder.addDisallowedApplication(pkg) }
                    .onFailure { DiagLog.add("VPN", "分应用黑名单跳过 $pkg：${it.message ?: it.javaClass.simpleName}") }
            }
            builder.establish()
        }.onFailure { e ->
            DiagLog.add("VPN", "TUN 建立异常：${e.message ?: e.javaClass.simpleName}")
        }.getOrNull()
    }

    // ------------------------------------------------------------ 停止

    private fun stopVpnAsync(stopSelfAfter: Boolean) {
        if (!stopping.compareAndSet(false, true)) return
        unregisterNetworkCallback()
        serviceScope.launch {
            try {
                lifecycleMutex.withLock {
                    runCatching { engine.stop() }.onFailure { e -> DiagLog.add("VPN", "停止内核异常：${e.message}") }
                    runCatching { tunInterface?.close() }
                    tunInterface = null
                    val wasConnected = connected
                    connected = false
                    if (wasConnected) DiagLog.add("VPN", "轻羽连接已断开")
                }
            } finally {
                mainHandler.post {
                    broadcastStatus()
                    updateNotification()
                    if (stopSelfAfter) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    stopping.set(false)
                }
            }
        }
    }

    // ------------------------------------------------------------ 状态广播 / 通知

    private fun broadcastStatus(message: String = "") {
        val intent = Intent(BROADCAST_STATUS)
            .setPackage(packageName)
            .putExtra(EXTRA_CONNECTED, connected)
            .putExtra(EXTRA_ENGINE, MihomoRuntime.running.value)
            .putExtra(EXTRA_VERSION, MihomoRuntime.version.value)
            .putExtra(EXTRA_MESSAGE, message)
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.vpn_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = getString(R.string.vpn_channel_desc) }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, QingyuVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val modeLabel = if (currentRunMode == RunMode.ROOT) "Root 模式" else "免 Root 模式"
        val ver = MihomoRuntime.version.value
        val engineLabel = when {
            connected && ver.isNotBlank() -> "mihomo $ver 运行中"
            connected -> "mihomo 运行中"
            else -> "未连接"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_qingyu)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText("$modeLabel · $engineLabel")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.vpn_action_stop), stopIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundCompat() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        }.onFailure { DiagLog.add("VPN", "前台通知启动失败：${it.message}") }
    }

    private fun updateNotification() {
        runCatching {
            val manager = NotificationManagerCompat.from(this)
            if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }
}
