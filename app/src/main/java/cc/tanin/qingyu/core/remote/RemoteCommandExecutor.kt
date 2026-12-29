package cc.tanin.qingyu.core.remote

import android.content.Context
import android.os.PowerManager
import cc.tanin.qingyu.QingyuApp
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.RuntimeGuardrails
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.net.UpdateNotifier
import cc.tanin.qingyu.core.vpn.QingyuVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI

/**
 * 执行中继下发的**白名单**指令（由 [QingyuRemoteService] 在心跳返回 `commands` 后调用）：
 *
 * `status` / `logs` / `set_mode` / `select_proxy` / `test_delay` / `close_connection` /
 * `start_core` / `stop_core` / `restart_core` / `check_update`（v0.3.0：检查轻羽新版本并发系统通知）。
 *
 * 其他类型（含未知字段）一律拒绝并回执 error，绝不做任意命令执行。
 * 指令参数兼容三种写法：命令对象里的 `args` / `params` / `payload` 子对象，或直接平铺在命令对象顶层字段。
 */
class RemoteCommandExecutor(private val context: Context) {

    data class Ack(
        val id: String,
        val ok: Boolean,
        val status: String,
        val message: String,
        val result: JsonElement = JsonNull,
    )

    private val app: QingyuApp? get() = context.applicationContext as? QingyuApp

    suspend fun execute(cmd: JsonObject): Ack {
        val id = cmd.strOf("id")
        val type = cmd.strOf("type").trim().lowercase()
        return try {
            when (type) {
                "status" -> ok(id, "状态快照", buildStatus())
                "logs" -> cmdLogs(id, cmd)
                "set_mode" -> cmdSetMode(id, cmd)
                "select_proxy" -> cmdSelectProxy(id, cmd)
                "test_delay" -> cmdTestDelay(id, cmd)
                "close_connection" -> cmdCloseConnection(id, cmd)
                "start_core" -> cmdStartCore(id)
                "stop_core" -> cmdStopCore(id)
                "restart_core" -> cmdRestartCore(id)
                "check_update" -> cmdCheckUpdate(id, cmd)
                else -> err(
                    id,
                    "不支持的指令类型：${type.ifBlank { "（空）" }}（白名单：status / logs / set_mode / select_proxy / " +
                        "test_delay / close_connection / start_core / stop_core / restart_core / check_update）"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            err(id, e.message ?: e.javaClass.simpleName)
        }
    }

    // ------------------------------------------------------------ 指令实现

    private suspend fun buildStatus(): JsonObject {
        val s = currentState()
        val traffic = MihomoRuntime.traffic.value
        val conns = MihomoRuntime.connections.value
        val nowMap = MihomoRuntime.activeApi()?.let { api ->
            withContext(Dispatchers.IO) { api.fetchProxiesNow().getOrNull() }
        }
        val pm = context.getSystemService(PowerManager::class.java)
        val batteryIgnored = runCatching { pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false }.getOrDefault(false)
        return buildJsonObject {
            put("appVersion", Defaults.APP_VERSION)
            put("runMode", s.runMode.storageKey)
            put("connected", s.connected && MihomoRuntime.running.value)
            put("mihomoRunning", MihomoRuntime.running.value)
            // v0.3.2 诚实版本：mihomoVersion = 二进制 /version 自报（未运行为空）；内置资产标签单独给出
            put("mihomoVersion", MihomoRuntime.version.value)
            put("mihomoVersionDisplay", RuntimeGuardrails.versionDisplay(MihomoRuntime.version.value, MihomoRuntime.BUNDLED_CORE_VERSION))
            put("bundledAssetTag", MihomoRuntime.BUNDLED_CORE_VERSION)
            put("mode", s.mode)
            put("traffic", buildJsonObject {
                put("up", traffic.upBytesPerSec)
                put("down", traffic.downBytesPerSec)
                put("memory", traffic.memoryBytes)
            })
            put("activeConnectionsCount", conns.connections.size)
            put("groups", buildJsonArray {
                s.groups.forEach { g ->
                    add(buildJsonObject {
                        put("name", g.name)
                        put("type", g.type)
                        put("now", nowMap?.get(g.name)?.takeIf { it.isNotBlank() } ?: RemoteSnapshot.currentMemberLabel(s, g))
                    })
                }
            })
            put("remoteEnabled", s.remoteEnabled)
            put("daemonInstalled", s.remoteDaemonInstalled)
            put("remoteServiceRunning", RemoteRuntime.state.value.running)
            put("batteryOptimizationIgnored", batteryIgnored)
            put("diagLogCount", DiagLog.lines.value.size)
        }
    }

    private fun cmdLogs(id: String, cmd: JsonObject): Ack {
        val limit = cmd.arg("limit").ifBlank { cmd.arg("lines") }.ifBlank { cmd.arg("count") }
            .trim().toIntOrNull()?.coerceIn(1, 200) ?: 100
        val lines = RemoteSanitizer.sanitizeLogs(DiagLog.lines.value, limit)
        return ok(id, "最近 ${lines.size} 条脱敏诊断日志", buildJsonObject {
            put("count", lines.size)
            put("lines", buildJsonArray { lines.forEach { add(it) } })
        })
    }

    private suspend fun cmdSetMode(id: String, cmd: JsonObject): Ack {
        val mode = cmd.arg("mode").trim().lowercase()
        if (mode !in setOf("rule", "global", "direct")) {
            return err(id, "无效的 mode：${mode.ifBlank { "（空）" }}（可选 rule / global / direct）")
        }
        val api = MihomoRuntime.activeApi()
        var controllerOk = true
        val controllerMsg: String
        if (api != null) {
            val r = withContext(Dispatchers.IO) { api.updateMode(mode) }
            controllerOk = r.isSuccess
            controllerMsg = r.fold({ "内核已切换" }, { "内核切换失败：${it.message ?: "控制器无响应"}" })
        } else {
            controllerMsg = "内核未运行，仅保存配置"
        }
        updateState { it.copy(mode = mode) }
        val label = Defaults.modeLabels[mode] ?: mode
        DiagLog.add("MODE", "远程指令：分流模式 → $label（$controllerMsg）")
        val result = buildJsonObject {
            put("mode", mode)
            put("controller", controllerMsg)
        }
        return if (controllerOk) ok(id, "已切换为 $label · $controllerMsg", result)
        else err(id, "已保存为 $label，但$controllerMsg")
    }

    private suspend fun cmdSelectProxy(id: String, cmd: JsonObject): Ack {
        val group = cmd.arg("group").ifBlank { cmd.arg("groupName") }.ifBlank { cmd.arg("group_name") }.trim()
        val node = cmd.arg("node").ifBlank { cmd.arg("proxy") }.ifBlank { cmd.arg("name") }.ifBlank { cmd.arg("member") }.trim()
        if (group.isBlank() || node.isBlank()) return err(id, "select_proxy 需要 group 与 node")
        val api = MihomoRuntime.activeApi() ?: return err(id, "mihomo 内核未运行，无法切换节点")
        val res = withContext(Dispatchers.IO) { api.selectProxy(group, node) }
        if (res.isFailure) return err(id, "切换失败：${res.exceptionOrNull()?.message ?: "控制器无响应"}")
        updateState { s ->
            val g = s.groups.firstOrNull { it.name == group } ?: return@updateState s
            val itemId = memberIdByLabel(s, node) ?: return@updateState s
            if (g.items.contains(itemId) || s.groups.any { it.id == itemId } || s.nodes.any { it.id == itemId }) {
                s.copy(groupSelections = s.groupSelections + (g.id to itemId))
            } else s
        }
        DiagLog.add("POLICY", "远程指令：$group → $node")
        return ok(id, "$group → $node", buildJsonObject {
            put("group", group)
            put("node", node)
        })
    }

    private suspend fun cmdTestDelay(id: String, cmd: JsonObject): Ack {
        val node = cmd.arg("node").ifBlank { cmd.arg("proxy") }.ifBlank { cmd.arg("name") }.trim()
        if (node.isBlank()) return err(id, "test_delay 需要 node")
        val s = currentState()
        val url = cmd.arg("url").trim().ifBlank { s.general.proxyTestUrl }
        // REMOTE-71 / S5：目标 URL 先过 SSRF 校验，内网 / 回环 / 非 http(s) 一律拒绝，不发给内核。
        if (isBlockedTestDelayUrl(url)) {
            return err(id, "test_delay 目标 URL 被拒绝：仅允许公网 http/https，禁止 file/localhost/内网/回环地址")
        }
        val api = MihomoRuntime.activeApi() ?: return err(id, "mihomo 内核未运行，无法测速")
        val rawTimeout = cmd.arg("timeout").ifBlank { cmd.arg("timeoutMs") }.trim().toIntOrNull()
        val timeoutMs = (rawTimeout?.let { if (it < 100) it * 1000 else it } ?: (s.general.testTimeout.coerceIn(1, 15) * 1000))
            .coerceIn(1000, 15000)
        val res = withContext(Dispatchers.IO) { api.testDelay(node, url, timeoutMs) }
        return res.fold(
            onSuccess = { ms ->
                DiagLog.add("TEST", "远程指令：$node 实测 ${ms}ms")
                ok(id, "$node → ${ms}ms", buildJsonObject {
                    put("node", node)
                    put("delayMs", ms)
                    put("url", RemoteSanitizer.redactText(url))
                })
            },
            onFailure = { e -> err(id, "$node 测速失败：${e.message ?: "超时"}") },
        )
    }

    private suspend fun cmdCloseConnection(id: String, cmd: JsonObject): Ack {
        // REMOTE-71 / S5：连接 id 只读独立字段（connectionId / connection_id / connId），
        // 严禁回落顶层命令 id——否则每条 close_connection 都会拿命令 id 去关连接（关错 / 关不掉）。
        val connId = cmd.arg("connectionId").ifBlank { cmd.arg("connection_id") }
            .ifBlank { cmd.arg("connId") }.trim()
        val all = cmd.arg("all").trim().let { it.equals("true", true) || it == "1" } || connId == "all" || connId == "*"
        if (!all && connId.isBlank()) {
            return err(id, "close_connection 需要 connectionId（独立连接 id 字段，或 all=true 关闭全部）；命令 id 不是连接 id")
        }
        val api = MihomoRuntime.activeApi() ?: return err(id, "mihomo 内核未运行，无法关闭连接")
        val res = withContext(Dispatchers.IO) {
            if (all) api.closeAllConnections() else api.closeConnection(connId)
        }
        return res.fold(
            onSuccess = {
                DiagLog.add("CONN", if (all) "远程指令：关闭全部活跃连接" else "远程指令：关闭连接 ${connId.take(12)}")
                ok(id, if (all) "已关闭全部连接" else "已关闭连接", buildJsonObject { put("all", all) })
            },
            onFailure = { e -> err(id, "关闭连接失败：${e.message ?: "控制器无响应"}") },
        )
    }

    private suspend fun cmdStartCore(id: String): Ack {
        val (okFlag, msg) = startCoreInternal()
        return if (okFlag) ok(id, msg, buildJsonObject {
            put("mihomoRunning", MihomoRuntime.running.value)
            put("mihomoVersion", MihomoRuntime.version.value)
        }) else err(id, msg)
    }

    private suspend fun cmdStopCore(id: String): Ack {
        val (okFlag, msg) = stopCoreInternal()
        return if (okFlag) ok(id, msg, buildJsonObject {
            put("mihomoRunning", MihomoRuntime.running.value)
        }) else err(id, msg)
    }

    private suspend fun cmdRestartCore(id: String): Ack {
        val (stopped, stopMsg) = stopCoreInternal()
        if (!stopped) return err(id, "重启失败：$stopMsg")
        val (started, startMsg) = startCoreInternal()
        return if (started) ok(id, "已重启 · $startMsg", buildJsonObject {
            put("mihomoRunning", MihomoRuntime.running.value)
            put("mihomoVersion", MihomoRuntime.version.value)
        }) else err(id, "已停止旧内核，但重启失败：$startMsg")
    }

    /**
     * v0.3.0：远程推送 `check_update` → 检查 GitHub Releases 最新版本；有新版本时发系统通知（点按打开轻羽）。
     * 参数（可选）：`notify=false` 只返回结果不发通知。
     */
    private suspend fun cmdCheckUpdate(id: String, cmd: JsonObject): Ack {
        val notify = cmd.arg("notify").trim().lowercase().let { it != "false" && it != "0" }
        val res = UpdateNotifier.checkAndNotify(context, notify)
        val result = buildJsonObject {
            put("currentVersion", res.currentVersion)
            put("latestVersion", res.latestVersion)
            put("newer", res.newer)
            put("notified", res.notified)
            if (res.reason.isNotBlank()) put("reason", res.reason)
            if (res.downloadUrl.isNotBlank()) put("downloadUrl", res.downloadUrl)
            if (res.htmlUrl.isNotBlank()) put("htmlUrl", res.htmlUrl)
        }
        return if (res.ok) ok(id, res.message, result) else err(id, res.message)
    }

    // ------------------------------------------------------------ 内核启停

    private suspend fun startCoreInternal(): Pair<Boolean, String> {
        if (MihomoRuntime.running.value) return true to "内核已在运行（${MihomoRuntime.version.value.ifBlank { "?" }}）"
        val s = currentState()
        DiagLog.add("REMOTE", "远程指令：启动内核（${s.runMode.storageKey}）")
        runCatching { QingyuVpnService.start(context, s.runMode.storageKey) }
            .onFailure { return false to "无法启动连接服务：${it.message ?: "未知错误"}" }
        val started = withTimeoutOrNull(15_000L) { MihomoRuntime.running.first { it } } ?: false
        return if (started) {
            true to "内核已启动（${MihomoRuntime.version.value.ifBlank { "?" }}）"
        } else {
            false to "启动失败或超时：${MihomoRuntime.lastError.value.ifBlank { "15 秒内 /version 未就绪" }}"
        }
    }

    private suspend fun stopCoreInternal(): Pair<Boolean, String> {
        if (!MihomoRuntime.running.value) return true to "内核未在运行"
        DiagLog.add("REMOTE", "远程指令：停止内核")
        runCatching { QingyuVpnService.stop(context) }
        val stopped = withTimeoutOrNull(6_000L) { MihomoRuntime.running.first { !it } } ?: !MihomoRuntime.running.value
        return if (stopped) true to "内核已停止" else false to "停止超时，内核仍在运行"
    }

    // ------------------------------------------------------------ 状态读写工具

    private suspend fun currentState(): AppState = app?.latestState ?: AppState()

    private suspend fun updateState(transform: (AppState) -> AppState): AppState {
        val a = app ?: return transform(currentState())
        val next = transform(a.latestState)
        a.updateState(next)
        runCatching { a.configStore.save(next) }
        RemoteRuntime.emitStateUpdate(next)
        return next
    }

    private fun memberIdByLabel(state: AppState, label: String): String? {
        state.nodes.firstOrNull { it.name == label && !it.builtin }?.let { return it.id }
        state.groups.firstOrNull { it.name == label }?.let { return it.id }
        state.nodes.firstOrNull { it.builtin && (it.policy.equals(label, ignoreCase = true) || it.name.equals(label, ignoreCase = true)) }
            ?.let { return it.id }
        return when (label.uppercase()) {
            "DIRECT" -> "direct"
            "REJECT" -> "reject"
            "REJECT-DROP" -> "reject_drop"
            else -> null
        }
    }

    private fun ok(id: String, message: String, result: JsonObject): Ack =
        Ack(id, true, "done", RemoteSanitizer.redactText(message), result)

    private fun err(id: String, message: String): Ack =
        Ack(id, false, "error", RemoteSanitizer.redactText(message), JsonNull)
}

/** 读取命令对象上的字符串字段（数字 / 布尔会转成文本；对象 / 数组返回空串）。 */
internal fun JsonObject.strOf(key: String): String =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()

/** 指令参数：优先读 `args` / `params` / `payload` 子对象，再回落命令对象顶层同名字段。 */
internal fun JsonObject.arg(name: String): String {
    for (key in listOf("args", "params", "payload")) {
        val nested = runCatching { this[key]?.jsonObject }.getOrNull() ?: continue
        val v = runCatching { nested[name]?.jsonPrimitive?.contentOrNull }.getOrNull()
        if (!v.isNullOrBlank()) return v
    }
    return strOf(name)
}

/**
 * REMOTE-71 / S5：`test_delay` 目标 URL 的 SSRF 校验。
 *
 * 只允许公网 `http` / `https`；拒绝其他 scheme（file 等）、带 userinfo、无 host，
 * 以及 localhost / *.localhost / *.local / *.internal 与回环、私网、链路本地、
 * CGNAT、组播 / 保留等非公网 IP（含 127.1、2130706433、0x7f000001 等 inet_aton 式写法）。
 * 注：域名解析结果由内核侧决定，这里只做字面 host 校验，不做本地 DNS 解析。
 */
internal fun isBlockedTestDelayUrl(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return true
    if (uri.scheme?.lowercase() !in setOf("http", "https")) return true
    if (!uri.userInfo.isNullOrBlank()) return true
    val host = uri.host?.trim()?.trim('[', ']')?.trimEnd('.')?.lowercase().orEmpty()
    if (host.isBlank()) return true
    if (host == "localhost" || host.endsWith(".localhost") ||
        host.endsWith(".local") || host.endsWith(".internal")
    ) return true
    if (host.contains(':')) return isBlockedIpv6(host)
    val ipv4 = parseIpv4Literal(host)
    if (ipv4 != null) return isBlockedIpv4(ipv4)
    // 形似数字 IP 却解析不合法（如 999.1.1.1）：拒绝，避免内核侧宽松解析绕过。
    if (host.all { it.isDigit() || it == '.' || it == 'x' || it in 'a'..'f' } &&
        host.any { it.isDigit() }
    ) return true
    return false
}

private fun isBlockedIpv4(octets: IntArray): Boolean {
    val a = octets[0]; val b = octets[1]
    return when {
        a == 0 -> true                                   // 0.0.0.0/8 本机网络
        a == 10 -> true                                  // 10/8 私网
        a == 127 -> true                                 // 127/8 回环
        a == 169 && b == 254 -> true                     // 169.254/16 链路本地（含云元数据）
        a == 172 && b in 16..31 -> true                  // 172.16/12 私网
        a == 192 && b == 168 -> true                     // 192.168/16 私网
        a == 192 && b == 0 -> true                       // 192.0.0/24、192.0.2/24 保留/文档
        a == 100 && b in 64..127 -> true                 // 100.64/10 CGNAT
        a == 198 && (b == 18 || b == 19 || b == 51) -> true // 198.18/15 基准、198.51.100/24 文档
        a == 203 && b == 0 -> true                       // 203.0.113/24 文档
        a >= 224 -> true                                 // 组播 / 保留 / 广播
        else -> false
    }
}

private fun isBlockedIpv6(host: String): Boolean {
    val h = host.substringBefore('%') // 去掉 zone id
    if (h == "::" || h == "::1" || h == "0:0:0:0:0:0:0:0" || h == "0:0:0:0:0:0:0:1") return true
    // IPv4-mapped / compatible 尾巴，如 ::ffff:127.0.0.1
    val tail = h.substringAfterLast(':')
    if (tail.contains('.')) {
        val v4 = parseIpv4Literal(tail) ?: return true
        if (isBlockedIpv4(v4)) return true
    }
    // IPv4-mapped（::ffff:a.b.c.d / ::ffff:xxxx:xxxx）按内嵌 IPv4 判定，不误判为组播
    if (h.startsWith("::ffff:") || h.startsWith("0:0:0:0:0:ffff:")) {
        if (tail.contains('.')) return false // 内嵌 IPv4 已在上面校验且为公网
        val segs = h.substringAfterLast("ffff:").split(':')
        if (segs.size == 2) {
            val hi = segs[0].toIntOrNull(16) ?: return true
            val lo = segs[1].toIntOrNull(16) ?: return true
            return isBlockedIpv4(intArrayOf(hi shr 8, hi and 0xff, lo shr 8, lo and 0xff))
        }
        return true
    }
    val first = h.split(':').firstOrNull { it.isNotBlank() }?.toIntOrNull(16) ?: return true
    return when {
        first in 0xfe80..0xfebf -> true  // fe80::/10 链路本地
        first in 0xfc00..0xfdff -> true  // fc00::/7 唯一本地
        first in 0xff00..0xffff -> true  // ff00::/8 组播
        first == 0x2001 && h.startsWith("2001:db8") -> true // 文档地址
        else -> false
    }
}

/**
 * 解析 IPv4 字面量，兼容 inet_aton 写法：1–4 段，每段十进制 / 八进制(0 前缀) / 十六进制(0x 前缀)，
 * 末段可占剩余字节（如 127.1、2130706433）。不是数字 IP 时返回 null。
 */
private fun parseIpv4Literal(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size !in 1..4) return null
    val values = LongArray(parts.size)
    for ((i, part) in parts.withIndex()) {
        if (part.isBlank()) return null
        val v = when {
            part.startsWith("0x", ignoreCase = true) -> part.drop(2).toLongOrNull(16)
            part.length > 1 && part.startsWith("0") -> part.toLongOrNull(8)
            part.all { it.isDigit() } -> part.toLongOrNull(10)
            else -> null
        } ?: return null
        if (v < 0) return null
        values[i] = v
    }
    // 前 n-1 段各占 1 字节，末段占剩余字节
    for (i in 0 until values.lastIndex) if (values[i] > 255) return null
    val lastBytes = 4 - values.lastIndex
    if (values.last() >= (1L shl (8 * lastBytes))) return null
    val octets = IntArray(4)
    for (i in 0 until values.lastIndex) octets[i] = values[i].toInt()
    var rest = values.last()
    for (i in 3 downTo values.lastIndex) {
        octets[i] = (rest and 0xff).toInt()
        rest = rest shr 8
    }
    return octets
}
