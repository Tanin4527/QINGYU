package cc.tanin.qingyu.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import cc.tanin.qingyu.core.engine.AppAttribution
import cc.tanin.qingyu.core.engine.ConnectionRate
import cc.tanin.qingyu.core.engine.ConnectionsLogPolicy
import cc.tanin.qingyu.core.engine.MihomoConnection
import cc.tanin.qingyu.core.engine.MihomoConnections
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.ProcNetUidResolver
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyPullRefreshBox
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun matchesConnection(conn: MihomoConnection, q: String): Boolean =
    ConnectionsLogPolicy.matchesKeyword(conn, q)

/**
 * 实时连接页（CONN-124）：打开页面（且实时记录开启、在前台、已连接）时订阅
 * Mihomo /connections WebSocket，离开页面 / 切后台 / 关闭记录 / 断开时显式
 * 关闭 WS，绝不留 CLOSE-WAIT。UI 刷新 1 秒节流、内存保留上限 500 条；
 * 展示目标域名/IP、端口、协议、命中规则、出口链路、实时/累计上下行与
 * App 归因（Root 下经 /proc/net/tcp 反查 uid，查不到显示「未知 / 系统」），
 * 支持关键词 / 策略组筛选与一键断开单条连接。WS 不可用时回落到外部传入的
 * 轮询快照（[connections]），不伪造实时状态。
 *
 * [isRootMode] 由导航层传入当前运行模式（默认 false 时只用 metadata.uid /
 * 进程名归因，不经 su 读 /proc，避免为归因弹 Root 授权）。
 */
@Composable
fun ConnectionsScreen(
    connections: MihomoConnections,
    engineVersion: String,
    connected: Boolean,
    onBack: () -> Unit,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    isRootMode: Boolean = false,
    onCloseConnection: ((String) -> Unit)? = null,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var search by remember { mutableStateOf("") }
    var groupFilter by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf(true) }
    var foreground by remember { mutableStateOf(true) }
    var wsActive by remember { mutableStateOf(false) }
    // WS-132：握手失败后的重连代次；递增即重跑下方 DisposableEffect 重新订阅。
    var wsRetryAttempt by remember { mutableStateOf(0) }
    val wsFailureCount = remember { AtomicInteger(0) }
    var live by remember { mutableStateOf(ConnectionsLogPolicy.cap(connections)) }
    var rates by remember { mutableStateOf<Map<String, ConnectionRate>>(emptyMap()) }
    var attributions by remember { mutableStateOf<Map<String, AppAttribution>>(emptyMap()) }

    val handler = remember { Handler(Looper.getMainLooper()) }
    val liveRef = remember { AtomicReference(live) }
    val lastEmitMs = remember { AtomicLong(0L) }
    val lastFrameMs = remember { AtomicLong(0L) }
    val pending = remember { AtomicReference<MihomoConnections?>(null) }
    val flushScheduled = remember { AtomicBoolean(false) }
    val resolver = remember(context, isRootMode) {
        ProcNetUidResolver(context, rootEnabled = isRootMode)
    }

    // 把一帧快照应用到 UI：裁到 500 条、与上一帧差分实时速率。任意线程可调用。
    fun applySnapshot(snapshot: MihomoConnections) {
        val capped = ConnectionsLogPolicy.cap(snapshot)
        val now = System.currentTimeMillis()
        val prev = liveRef.get()
        val elapsed = if (lastFrameMs.get() > 0L) now - lastFrameMs.get() else 0L
        rates = ConnectionsLogPolicy.rates(prev, capped, elapsed)
        lastFrameMs.set(now)
        liveRef.set(capped)
        live = capped
    }

    // 前台 / 后台监听：切后台立即关 WS（下方 DisposableEffect 依赖 foreground）。
    DisposableEffect(context) {
        val owner = context as? LifecycleOwner
        if (owner != null) {
            foreground = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> foreground = true
                Lifecycle.Event.ON_STOP -> foreground = false
                else -> Unit
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }

    // WS-132：每次重组都取当前 activeApi（含本次运行实际端口/secret）；
    // 控制器重启换了 api 实例时，下方 effect 以实例为键自动退订旧、订阅新。
    val activeApi = if (connected) MihomoRuntime.activeApi() else null

    // WS 订阅生命周期：仅在打开页面 + 记录开启 + 前台 + 已连接时订阅，
    // 任一条件不满足或离开页面（onDispose）都显式 close 句柄释放 FD。
    // 握手失败按退避自动重连（wsRetryAttempt 递增重跑本 effect），
    // 不再一次失败就永久回落轮询；切后台/关记录时 onDispose 取消待重连。
    DisposableEffect(activeApi, connected, recording, foreground, wsRetryAttempt) {
        if (!connected || !recording || !foreground) {
            wsActive = false
            wsFailureCount.set(0)
            onDispose { }
        } else {
            val api = activeApi
            if (api == null) {
                wsActive = false
                onDispose { }
            } else {
                // 握手成功（onOpen）前不算已订阅，界面如实显示回落轮询。
                wsActive = false
                val retryScheduled = AtomicBoolean(false)
                fun scheduleRetry() {
                    // 同一次失败可能既走 onFailure 又被下方 isClosed 命中，只排一次。
                    if (!retryScheduled.compareAndSet(false, true)) return
                    val failures = wsFailureCount.incrementAndGet()
                    handler.postDelayed(
                        { wsRetryAttempt++ },
                        ConnectionsLogPolicy.wsRetryDelayMs(failures),
                    )
                }
                val handle = api.openConnectionsStream(
                    onSnapshot = { snapshot ->
                        val now = System.currentTimeMillis()
                        if (ConnectionsLogPolicy.shouldEmit(lastEmitMs.get(), now)) {
                            lastEmitMs.set(now)
                            pending.set(null)
                            applySnapshot(snapshot)
                        } else {
                            // 节流窗口内只留最新一帧，到期由主线程 flush。
                            pending.set(snapshot)
                            if (flushScheduled.compareAndSet(false, true)) {
                                val delay = (ConnectionsLogPolicy.UI_THROTTLE_MS -
                                    (now - lastEmitMs.get())).coerceAtLeast(0L)
                                handler.postDelayed({
                                    flushScheduled.set(false)
                                    pending.getAndSet(null)?.let { latest ->
                                        lastEmitMs.set(System.currentTimeMillis())
                                        applySnapshot(latest)
                                    }
                                }, delay)
                            }
                        }
                    },
                    onFailure = {
                        wsActive = false
                        scheduleRetry()
                    },
                    onOpen = {
                        wsFailureCount.set(0)
                        wsActive = true
                    },
                )
                // 客户端已关闭等同步失败不会有回调：同样走退避重连，
                // 重连时重新取 activeApi，拿到重启后的新端口/secret。
                if (handle.isClosed) scheduleRetry()
                onDispose {
                    handle.close()
                    handler.removeCallbacksAndMessages(null)
                    flushScheduled.set(false)
                    pending.set(null)
                    wsActive = false
                }
            }
        }
    }

    // WS 未订阅（未连接 / 记录关闭 / WS 失败）时回落外部轮询快照；记录关闭则冻结。
    LaunchedEffect(connections, wsActive, recording) {
        if (!wsActive && recording) applySnapshot(connections)
        if (!connected) {
            attributions = emptyMap()
            resolver.clearCache()
        }
    }

    // App 归因：每帧在 IO 线程批量反查（端口表 TTL 缓存、uid 缓存，不逐条 fork su）。
    LaunchedEffect(live, connected) {
        attributions = if (connected && live.connections.isNotEmpty()) {
            withContext(Dispatchers.IO) { resolver.resolveAll(live) }
        } else {
            emptyMap()
        }
    }

    val q = remember(search) { search.trim().lowercase() }
    val chainNames = remember(live) { ConnectionsLogPolicy.chainNames(live) }
    val list = remember(live, q, groupFilter, attributions) {
        live.connections
            .filter { conn ->
                ConnectionsLogPolicy.matchesGroup(conn, groupFilter) &&
                    (matchesConnection(conn, q) ||
                        attributions[conn.stableKey]?.let { attr ->
                            attr.displayName.lowercase().contains(q) ||
                                (attr.packageName?.lowercase()?.contains(q) == true)
                        } == true)
            }
            .sortedByDescending { it.download + it.upload }
    }
    val totalCount = live.connections.size

    fun closeOne(conn: MihomoConnection) {
        haptics.confirm()
        val removeLocal = {
            val next = liveRef.get().copy(
                connections = liveRef.get().connections.filter { it.stableKey != conn.stableKey },
            )
            liveRef.set(next)
            live = next
        }
        if (onCloseConnection != null) {
            onCloseConnection(conn.id)
            removeLocal()
            return
        }
        val api = MihomoRuntime.activeApi() ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { api.closeConnection(conn.id).isSuccess }
            if (ok) removeLocal()
        }
    }

    QyPullRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        ) {
            item(key = "topbar", contentType = "header") {
                QyTopBar(title = "实时连接", onBack = onBack)
            }
            item(key = "search", contentType = "header") {
                Column {
                    QyField(
                        value = search,
                        onValueChange = { search = it },
                        label = "搜索主机 / 域名 / 规则 / 策略链",
                        placeholder = "如 github、openai、REJECT、自动选择",
                        trailingIcon = if (search.isNotEmpty()) {
                            {
                                Text(
                                    text = "✕",
                                    color = c.text3,
                                    fontSize = 14.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            haptics.tick()
                                            search = ""
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        } else null,
                    )
                    Spacer(Modifier.height(10.dp))
                    // 策略组筛选：全部 + 快照里出现过的出口链路名。
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        GroupChip(
                            label = "全部策略组",
                            selected = groupFilter.isBlank(),
                            onClick = { haptics.tick(); groupFilter = "" },
                        )
                        chainNames.forEach { name ->
                            Spacer(Modifier.width(8.dp))
                            GroupChip(
                                label = name,
                                selected = groupFilter == name,
                                onClick = { haptics.tick(); groupFilter = name },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
            item(key = "summary", contentType = "header") {
                Column {
                    GlassGroup {
                        GlassRow(
                            title = "代理核心",
                            sub = if (connected) {
                                "运行中 · 版本 ${cc.tanin.qingyu.core.engine.RuntimeGuardrails.versionDisplay(engineVersion, MihomoRuntime.BUNDLED_CORE_VERSION)}"
                            } else {
                                "未运行 · 内置版本 ${MihomoRuntime.BUNDLED_CORE_VERSION}"
                            },
                            showDivider = true,
                        )
                        GlassRow(
                            title = "实时记录",
                            sub = when {
                                !connected -> "未连接，不订阅 /connections"
                                !recording -> "已关闭，WebSocket 已断开、列表冻结"
                                !foreground -> "切后台已断开 WebSocket"
                                wsActive -> "WebSocket 已订阅 · 1 秒节流 · 上限 500 条"
                                else -> "WebSocket 未连通，回落轮询快照（下拉可刷新）"
                            },
                            onClick = {
                                haptics.tick()
                                recording = !recording
                            },
                            trailing = {
                                Text(
                                    text = if (recording) "开" else "关",
                                    color = if (recording) c.accent else c.text3,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            },
                            showDivider = true,
                        )
                        GlassRow(
                            title = if (q.isNotEmpty() || groupFilter.isNotBlank()) {
                                "活跃连接 · 匹配 ${list.size}/$totalCount"
                            } else {
                                "活跃连接 · $totalCount"
                            },
                            sub = "累计 ↓ ${formatConnBytes(live.downloadTotal)} · ↑ ${formatConnBytes(live.uploadTotal)} · 内存 ${formatConnBytes(live.memory)}",
                            showDivider = false,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
            if (totalCount == 0) {
                item(key = "empty", contentType = "header") {
                    Column {
                        GlassGroup {
                            EmptyState(
                                if (connected) "当前没有活跃连接（有流量经过时会出现在这里；下拉可立即刷新）"
                                else "尚未连接，暂无连接数据"
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        InfoNote(
                            "免 Root 模式仅在本机提供代理，不接管系统流量；" +
                                "Root 模式接管全部流量。"
                        )
                    }
                }
            } else if (list.isEmpty()) {
                item(key = "search_empty", contentType = "header") {
                    GlassGroup { EmptyState("没有匹配当前筛选的活跃连接（共 $totalCount 条）") }
                }
            } else {
                itemsIndexed(
                    items = list,
                    key = { index, item -> item.stableKey.ifBlank { "${item.destination}:${item.start}:$index" } },
                    contentType = { _, _ -> "conn" },
                ) { index, conn ->
                    val attr = attributions[conn.stableKey] ?: AppAttribution.UNKNOWN
                    val rate = rates[conn.stableKey]
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index = index, count = list.size, colors = c)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppIcon(attr.icon)
                            if (attr.icon != null) Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = conn.destination,
                                    color = c.text,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = buildString {
                                        append(attr.displayName)
                                        attr.packageName?.takeIf {
                                            it.isNotBlank() && it != attr.displayName
                                        }?.let { append(" · $it") }
                                        if (conn.sourcePort > 0) append(" · 源端口 ${conn.sourcePort}")
                                    },
                                    color = c.text2,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = listOf(conn.network, conn.type)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                    .ifBlank { "-" },
                                color = c.text3,
                                fontSize = 11.5.sp,
                            )
                            if (conn.id.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "断开",
                                    color = c.bad,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(c.badSoft)
                                        .clickable { closeOne(conn) }
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(3.dp))
                        val ruleText = if (conn.rule.isNotBlank()) {
                            if (conn.rulePayload.isNotBlank()) "${conn.rule},${conn.rulePayload}" else conn.rule
                        } else ""
                        Text(
                            text = listOfNotNull(
                                ruleText.takeIf { it.isNotBlank() }?.let { "规则 $it" },
                                conn.destinationIP.takeIf {
                                    it.isNotBlank() && it != conn.host
                                }?.let { "IP $it" },
                                conn.inboundName.takeIf { it.isNotBlank() },
                            ).joinToString(" · ").ifBlank { "—" },
                            color = c.text2,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "累计 ↓ ${formatConnBytes(conn.download)} · ↑ ${formatConnBytes(conn.upload)}" +
                                " · 实时 ↓ ${formatConnBytes(rate?.downloadPerSec ?: 0)}/s · ↑ ${formatConnBytes(rate?.uploadPerSec ?: 0)}/s" +
                                " · 链路 ${conn.chains.joinToString(" ← ").ifBlank { "-" }}",
                            color = c.text3,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                item(key = "foot", contentType = "footer") {
                    Column {
                        Spacer(Modifier.height(8.dp))
                        InfoNote(
                            "仅在本页打开且实时记录开启时订阅 /connections WebSocket；" +
                                "离开页面、切后台或断开连接都会显式关闭。刷新 1 秒节流、最多保留 500 条；" +
                                "App 归因查不到时显示「未知 / 系统」。"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalQyColors.current
    Text(
        text = label,
        color = if (selected) c.accent else c.text2,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) c.accentSoft else c.surface2)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun AppIcon(icon: Drawable?) {
    if (icon == null) return
    val bitmap = remember(icon) {
        runCatching {
            if (icon is BitmapDrawable && icon.bitmap != null) {
                icon.bitmap
            } else {
                val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                icon.setBounds(0, 0, canvas.width, canvas.height)
                icon.draw(canvas)
                bmp
            }
        }.getOrNull()
    } ?: return
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = null,
        modifier = Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(5.dp)),
    )
}

private fun formatConnBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
