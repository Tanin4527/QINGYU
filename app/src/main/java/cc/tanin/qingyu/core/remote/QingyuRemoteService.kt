package cc.tanin.qingyu.core.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import cc.tanin.qingyu.MainActivity
import cc.tanin.qingyu.QingyuApp
import cc.tanin.qingyu.R
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.net.RelayDns
import cc.tanin.qingyu.core.net.RouteChannel
import cc.tanin.qingyu.core.net.Routed
import cc.tanin.qingyu.core.net.SmartHttp
import cc.tanin.qingyu.core.model.Defaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Layer 1 · App 远程诊断 / 白名单控制前台服务（v0.2.1）。
 *
 * - `START_STICKY` 前台服务：低优先级静默通知渠道 `qingyu_remote`（独立于 VPN 通知 1001，本服务 1002）；
 * - 心跳循环：在线 ~10 秒一次；失败按 3s → 5s → 15s → 30s 指数退避（封顶 30s）；
 * - [ConnectivityManager.NetworkCallback] 监听网络变化：Wi-Fi ↔ 蜂窝切换时立刻唤醒心跳（不等退避计时）；
 * - v0.3.5 双通道智能心跳：直连优先（OkHttp `Proxy.NO_PROXY` + [RelayDns.SafeDns]：过滤 `2a03:2880:*` / `face:b00c`
 *   等污染地址、IPv4 优先、系统 DNS 没有干净 IPv4 时自动 DoH 回退）；直连异常（疑似 DNS 污染 / IPv6 超时）
 *   且本机 mihomo 混合端口 `127.0.0.1:7890` 可达时，自动改走本机 HTTP 代理完成心跳（mihomo 用干净 DNS 解析），
 *   日志记「直连异常（疑似 DNS 污染/IPv6 超时），已自动切换本机代理通道恢复心跳」；直连恢复后自动切回；
 * - 心跳：`POST <relayUrl>/v1/device/heartbeat`（`Authorization: Bearer <remoteDeviceToken>`），上传
 *   [RemoteSnapshot] 脱敏快照；解析返回的 `commands` 白名单指令（[RemoteCommandExecutor]）并逐条
 *   `POST <relayUrl>/v1/device/ack` 回执；
 * - 配置（Relay URL / Device Token / 开关）只从本机 DataStore 读取，代码与仓库里没有任何硬编码地址或令牌。
 */
class QingyuRemoteService : Service() {

    companion object {
        const val ACTION_START = "cc.tanin.qingyu.action.REMOTE_START"
        const val ACTION_STOP = "cc.tanin.qingyu.action.REMOTE_STOP"
        const val ACTION_PING = "cc.tanin.qingyu.action.REMOTE_PING"

        private const val CHANNEL_ID = "qingyu_remote"
        private const val NOTIFICATION_ID = 1002

        /** 在线心跳间隔 */
        const val HEARTBEAT_ONLINE_MS = 10_000L
        /** 失败退避：3s → 5s → 15s → 30s（封顶 30s） */
        private val BACKOFF_MS = longArrayOf(3_000L, 5_000L, 15_000L, 30_000L)

        /** REMOTE-71 / S5：单次心跳最多执行指令条数，超出部分丢弃（防中继异常批量刷指令）。 */
        private const val MAX_COMMANDS_PER_HEARTBEAT = 20

        /** REMOTE-71 / S5：持久化保留的最近已处理指令 id 上限（防重启后重放）。 */
        private const val MAX_PROCESSED_IDS = 200

        private const val PROCESSED_IDS_PREFS = "qingyu_remote_processed"
        private const val PROCESSED_IDS_KEY = "processed_command_ids"

        @Volatile
        private var instance: QingyuRemoteService? = null

        fun isRunning(): Boolean = instance?.loopStarted == true

        fun start(context: Context) {
            val intent = Intent(context, QingyuRemoteService::class.java).apply { action = ACTION_START }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, QingyuRemoteService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }.onFailure {
                context.stopService(Intent(context, QingyuRemoteService::class.java))
            }
        }

        fun ping(context: Context) {
            val intent = Intent(context, QingyuRemoteService::class.java).apply { action = ACTION_PING }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var loopStarted = false

    @Volatile
    private var lastNotificationText = ""

    @Volatile
    private var wasOnline = false

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /** 直连客户端：Proxy.NO_PROXY + 安全 DNS（过滤污染地址、IPv4 优先、DoH 回退）。 */
    private val directClient: OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(RelayDns.SafeDns.INSTANCE)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** v0.3.5 双通道执行器：直连（安全 DNS）优先 → 直连异常且本机代理 127.0.0.1:7890 可达时自动切本机代理。 */
    private val relayHttp = SmartHttp(
        directClient = directClient,
        proxyPortProvider = { MihomoRuntime.MIXED_PORT },
    )

    /** 最近一次成功心跳 / 回执所走的通道（用于只在切换时记日志，避免每 10 秒刷屏）。 */
    @Volatile
    private var lastRelayRoute: RouteChannel? = null

    private val store by lazy { (application as QingyuApp).configStore }
    private val executor by lazy { RemoteCommandExecutor(applicationContext) }

    /** v0.3.16 · DEV-49：本机稳定 deviceId，只算一次，随每次心跳上报做多机隔离。 */
    private val deviceId by lazy { RemoteController.deviceId(applicationContext) }

    /**
     * 已处理过的指令 id（防止中继重复投递 / 服务重启后重放时重复执行；只保留最近 200 个）。
     * REMOTE-71 / S5：从 SharedPreferences 持久化恢复，新增时同步落盘（执行前先记账，at-most-once）。
     */
    private val processedIds = LinkedHashSet<String>()
    private var processedIdsLoaded = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRemote()
                return START_NOT_STICKY
            }
            ACTION_PING -> {
                startForegroundCompat()
                ensureLoop()
                wake.trySend(Unit)
            }
            else -> {
                startForegroundCompat()
                ensureLoop()
                wake.trySend(Unit)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        loopStarted = false
        loopJob?.cancel()
        loopJob = null
        unregisterNetworkCallback()
        if (instance === this) instance = null
        wasOnline = false
        RemoteRuntime.reset()
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------ 心跳循环

    private fun ensureLoop() {
        if (loopStarted) return
        loopStarted = true
        RemoteRuntime.update { it.copy(running = true) }
        registerNetworkCallback()
        loopJob = scope.launch { heartbeatLoop() }
    }

    private suspend fun heartbeatLoop() {
        var backoffIndex = 0
        DiagLog.add("REMOTE", "远程诊断服务已启动（直连优先：安全 DNS · IPv4 优先 · DoH 回退；直连异常且本机 127.0.0.1:${MihomoRuntime.MIXED_PORT} 可达时自动切本机代理）")
        try {
            while (scope.isActive) {
                val state = runCatching { store.state.first() }.getOrNull()
                if (state == null || !state.remoteEnabled || !RemoteRuntime.isConfigured(state)) {
                    DiagLog.add("REMOTE", "远程连接已关闭或未配置，停止远程服务")
                    stopRemote()
                    return
                }
                val ok = runCatching { heartbeatOnce(state) }.getOrElse { e ->
                    val msg = "心跳异常：${e.message ?: e.javaClass.simpleName}"
                    RemoteRuntime.update {
                        it.copy(running = true, online = false, retrying = true, lastAttemptAt = System.currentTimeMillis(), lastError = msg)
                    }
                    if (wasOnline) DiagLog.add("REMOTE", msg)
                    wasOnline = false
                    refreshNotification()
                    false
                }
                refreshNotification()
                val waitMs = if (ok) {
                    backoffIndex = 0
                    HEARTBEAT_ONLINE_MS
                } else {
                    val d = BACKOFF_MS[backoffIndex.coerceAtMost(BACKOFF_MS.lastIndex)]
                    backoffIndex++
                    d
                }
                // 退避 / 心跳间隔等待；网络切换（NetworkCallback）或 ACTION_PING 会提前唤醒
                withTimeoutOrNull(waitMs) { wake.receive() }
            }
        } finally {
            loopStarted = false
        }
    }

    private suspend fun heartbeatOnce(state: AppState): Boolean {
        val base = state.remoteRelayUrl.trim().trimEnd('/')
        val token = state.remoteDeviceToken.trim()
        val nowMap = MihomoRuntime.activeApi()?.let { api ->
            runCatching { api.fetchProxiesNow().getOrNull() }.getOrNull()
        }
        val payload = RemoteSnapshot.build(state, nowMap, deviceId)
        val url = "$base/v1/device/heartbeat"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", "QingYu/${Defaults.APP_VERSION} (Android Remote)")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        val routed = executeRelay(request)
        val code = routed.value.first
        val body = routed.value.second
        val attemptAt = System.currentTimeMillis()
        if (code !in 200..299) {
            val msg = "心跳失败：HTTP $code${if (body.isNotBlank()) " · ${RemoteSanitizer.redactText(body).take(160)}" else ""}"
            RemoteRuntime.update {
                it.copy(running = true, online = false, retrying = true, lastAttemptAt = attemptAt, lastError = msg)
            }
            if (wasOnline || !loopStarted) DiagLog.add("REMOTE", msg)
            wasOnline = false
            return false
        }
        val was = wasOnline
        wasOnline = true
        RemoteRuntime.update {
            it.copy(
                running = true,
                online = true,
                retrying = false,
                lastHeartbeatAt = attemptAt,
                lastAttemptAt = attemptAt,
                lastError = "",
            )
        }
        if (!was) DiagLog.add("REMOTE", "远程连接已在线（心跳成功 · 通道=${routed.channel.label} · 中继 host=${runCatching { java.net.URI(base).host }.getOrNull() ?: "?"}）")

        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val commands: List<JsonElement> = root?.get("commands")?.let { el ->
            runCatching { el.jsonArray }.getOrNull()
        } ?: emptyList()
        if (commands.size > MAX_COMMANDS_PER_HEARTBEAT) {
            DiagLog.add("REMOTE", "单次心跳指令 ${commands.size} 条超过上限 $MAX_COMMANDS_PER_HEARTBEAT，仅执行前 $MAX_COMMANDS_PER_HEARTBEAT 条，其余丢弃")
        }
        for (el in commands.take(MAX_COMMANDS_PER_HEARTBEAT)) {
            val obj: JsonObject = runCatching { el.jsonObject }.getOrNull() ?: continue
            runCatching { handleCommand(state, obj) }.onFailure { e ->
                DiagLog.add("REMOTE", "处理远程指令异常：${e.message ?: e.javaClass.simpleName}")
            }
        }
        return true
    }

    private suspend fun handleCommand(state: AppState, cmd: JsonObject) {
        val id = cmd.strOf("id").trim()
        val type = cmd.strOf("type")
        // REMOTE-71 / S5：空 id 无法去重、也无法可靠回执，直接拒绝执行，不让空 id 绕过去重。
        if (id.isBlank()) {
            DiagLog.add("REMOTE", "拒绝执行无 id 的远程指令（type=${type.ifBlank { "?" }}）：空 id 无法去重")
            return
        }
        synchronized(processedIds) {
            ensureProcessedIdsLoadedLocked()
            if (processedIds.contains(id)) return
            processedIds.add(id)
            while (processedIds.size > MAX_PROCESSED_IDS) processedIds.remove(processedIds.first())
            persistProcessedIdsLocked()
        }
        val ack = executor.execute(cmd)
        val summary = "${type.ifBlank { "?" }} → ${ack.status}${if (ack.message.isNotBlank()) " · ${ack.message.take(80)}" else ""}"
        RemoteRuntime.update {
            it.copy(
                handledCommands = it.handledCommands + 1,
                lastCommandAt = System.currentTimeMillis(),
                lastCommandSummary = summary,
            )
        }
        DiagLog.add("REMOTE", "执行远程指令 $summary")
        postAck(state, ack)
    }

    /** 首次使用时从 SharedPreferences 恢复最近已处理 id（调用方须持有 processedIds 锁）。 */
    private fun ensureProcessedIdsLoadedLocked() {
        if (processedIdsLoaded) return
        processedIdsLoaded = true
        val raw = runCatching {
            getSharedPreferences(PROCESSED_IDS_PREFS, Context.MODE_PRIVATE)
                .getString(PROCESSED_IDS_KEY, null)
        }.getOrNull() ?: return
        val ids = runCatching {
            json.parseToJsonElement(raw).jsonArray.mapNotNull { el ->
                runCatching { el.jsonPrimitive.contentOrNull }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
            }
        }.getOrDefault(emptyList())
        // 只保留最近 MAX_PROCESSED_IDS 条，并保持原顺序做 FIFO 淘汰。
        processedIds.addAll(ids.takeLast(MAX_PROCESSED_IDS))
    }

    /** 同步落盘已处理 id（调用方须持有 processedIds 锁）；commit 保证进程被杀前已记账。 */
    private fun persistProcessedIdsLocked() {
        val encoded = buildJsonArray { processedIds.forEach { add(JsonPrimitive(it)) } }.toString()
        runCatching {
            getSharedPreferences(PROCESSED_IDS_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(PROCESSED_IDS_KEY, encoded)
                .commit()
        }.onFailure { DiagLog.add("REMOTE", "已处理指令 id 持久化失败：${it.message ?: it.javaClass.simpleName}") }
    }

    private suspend fun postAck(state: AppState, ack: RemoteCommandExecutor.Ack) {
        val base = state.remoteRelayUrl.trim().trimEnd('/')
        val token = state.remoteDeviceToken.trim()
        val body = buildJsonObject {
            put("id", ack.id)
            put("status", ack.status)
            put("ok", ack.ok)
            put("message", ack.message)
            put("result", ack.result)
            put("source", "app")
            put("appVersion", Defaults.APP_VERSION)
            put("at", System.currentTimeMillis())
        }
        val request = Request.Builder()
            .url("$base/v1/device/ack")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(body.toString().toRequestBody(jsonMedia))
            .build()
        var lastErr = ""
        repeat(2) { attempt ->
            val ok = runCatching {
                val code = executeRelay(request).value.first
                if (code in 200..299) {
                    true
                } else {
                    lastErr = "HTTP $code"
                    false
                }
            }.getOrElse { e ->
                lastErr = e.message ?: "网络错误"
                false
            }
            if (ok) return
            if (attempt == 0) delay(1000)
        }
        DiagLog.add("REMOTE", "回执上报失败（${ack.id.take(12)}）：$lastErr")
    }

    /**
     * v0.3.5：执行一次中继请求（心跳 / 回执）——直连（安全 DNS · IPv4 优先 · DoH 回退）优先，
     * 直连抛 IOException（DNS 污染 / IPv6 超时 / 连接失败）且本机代理可达时自动切 127.0.0.1:7890 重试。
     * 只在通道发生切换时写一条诊断日志。
     */
    private fun executeRelay(request: Request): Routed<Pair<Int, String>> {
        val routed = relayHttp.execute(preferProxy = false) { client, _ ->
            client.newCall(request).execute().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
        }
        val previous = lastRelayRoute
        if (routed.channel == RouteChannel.LOCAL_PROXY && previous != RouteChannel.LOCAL_PROXY) {
            DiagLog.add("REMOTE", "直连异常（疑似 DNS 污染/IPv6 超时），已自动切换本机代理通道恢复心跳")
        } else if (routed.channel == RouteChannel.DIRECT && previous == RouteChannel.LOCAL_PROXY) {
            DiagLog.add("REMOTE", "直连通道已恢复（安全 DNS · IPv4 优先 · DoH 回退）")
        }
        lastRelayRoute = routed.channel
        return routed
    }

    // ------------------------------------------------------------ 网络变化监听

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wake.trySend(Unit)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                wake.trySend(Unit)
            }

            override fun onLost(network: Network) {
                wake.trySend(Unit)
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { cm.registerNetworkCallback(request, cb) }
            .onSuccess { networkCallback = cb }
            .onFailure { DiagLog.add("REMOTE", "网络变化监听注册失败：${it.message ?: "未知错误"}") }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    // ------------------------------------------------------------ 停止 / 通知

    private fun stopRemote() {
        loopStarted = false
        loopJob?.cancel()
        loopJob = null
        unregisterNetworkCallback()
        wasOnline = false
        RemoteRuntime.reset()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.remote_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.remote_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun statusLine(): String {
        val s = RemoteRuntime.state.value
        val base = when {
            s.online -> {
                val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(s.lastHeartbeatAt))
                "在线 · 最近心跳 $stamp"
            }
            s.running && s.lastError.isNotBlank() -> "重连中 · ${s.lastError.take(40)}"
            s.running -> "重连中…"
            else -> "已断开"
        }
        return base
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
            2,
            Intent(this, QingyuRemoteService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_qingyu)
            .setContentTitle(getString(R.string.remote_notification_title))
            .setContentText(statusLine())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.remote_action_stop), stopIntent)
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
        }.onFailure { DiagLog.add("REMOTE", "远程前台通知启动失败：${it.message}") }
    }

    private fun refreshNotification() {
        val text = statusLine()
        if (text == lastNotificationText) return
        lastNotificationText = text
        runCatching {
            val manager = NotificationManagerCompat.from(this)
            if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }
}
