package cc.tanin.qingyu.core.net

import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.model.UpdateChannel
import java.net.URI
import java.util.Locale

/**
 * 轻羽 v0.3.6 · 更新下载通道（纯 JVM，可单测，不依赖 android.*）。
 *
 * - [UpdateMirrors]：5 个实测可用的 GitHub 镜像节点（gh-proxy.org / gh-proxy.com / hk.gh-proxy.com /
 *   cdn.gh-proxy.com / ghproxy.net）+ 1 个可选的用户自定义镜像前缀；镜像地址构造 `前缀 + 原 GitHub URL`，
 *   前缀统一去重尾部斜杠（不会出现 `//` 或丢失原 URL 的 `https://`）；
 * - [UpdateRoutePlanner]：按用户选择的下载通道（自动 / 本机代理 / 镜像加速 / 直连）与本机代理是否可达，
 *   计算尝试顺序；
 * - [SpeedFormat] / [SpeedMeter]：把字节/秒格式化成 `KB/s` / `MB/s`，并按滑动窗口估算实时下载速度；
 * - [MirrorProbeResult]：镜像测速结果与显示文案（`120 ms` / `不可用` / `302 → 正常`）。
 */

/** 一个 GitHub 镜像节点（id 持久化到 AppState.selectedMirrorId；name 是界面显示名，通常是域名）。 */
data class MirrorNode(
    val id: String,
    val name: String,
    val prefix: String,
) {
    val label: String get() = name
}

object UpdateMirrors {

    /** selectedMirrorId = auto：自动择优（按测速顺序 / 默认顺序依次尝试全部镜像）。 */
    const val AUTO_ID = "auto"

    /** selectedMirrorId = custom：只使用用户填写的自定义镜像前缀。 */
    const val CUSTOM_ID = "custom"

    const val CUSTOM_NAME = "自定义镜像"

    /** 5 个内置镜像（2026-12-27 14:25 实测可用；顺序为默认尝试顺序）。 */
    val BUILTIN: List<MirrorNode> = listOf(
        MirrorNode("gh-proxy-org", "gh-proxy.org", "https://gh-proxy.org/"),
        MirrorNode("gh-proxy-com", "gh-proxy.com", "https://gh-proxy.com/"),
        MirrorNode("hk-gh-proxy-com", "hk.gh-proxy.com", "https://hk.gh-proxy.com/"),
        MirrorNode("cdn-gh-proxy-com", "cdn.gh-proxy.com", "https://cdn.gh-proxy.com/"),
        MirrorNode("ghproxy-net", "ghproxy.net", "https://ghproxy.net/"),
    )

    fun builtinById(id: String): MirrorNode? = BUILTIN.firstOrNull { it.id == id.trim() }

    /**
     * 规范化镜像前缀：去首尾空白；缺省协议补 `https://`；只接受 http/https、必须带主机名、
     * 不允许空白 / 用户信息 / 查询串 / 锚点；路径合并重复斜杠并保证以单个 `/` 结尾。
     * 非法地址返回 null。例：`gh-proxy.org` → `https://gh-proxy.org/`，`https://x.com/gh//` → `https://x.com/gh/`。
     */
    fun normalizePrefix(raw: String): String? {
        var t = raw.trim()
        if (t.isEmpty()) return null
        if (t.any { it.isWhitespace() }) return null
        if (!t.contains("://")) t = "https://$t"
        val uri = runCatching { URI(t) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.trim()?.lowercase(Locale.US).orEmpty()
        if (host.isEmpty()) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val port = if (uri.port in 1..65535) ":${uri.port}" else ""
        val path = uri.rawPath.orEmpty().replace(Regex("/{2,}"), "/").trimEnd('/')
        return "$scheme://$host$port$path/"
    }

    /** 前缀是否合法（可安全用作镜像地址）。 */
    fun isValidPrefix(raw: String): Boolean = normalizePrefix(raw) != null

    /**
     * 构造镜像下载地址：`前缀 + 原 GitHub URL`（原 URL 的 `https://` 原样保留）。
     * 前缀或目标 URL 非法时返回 null。
     */
    fun mirrorUrl(prefix: String, githubUrl: String): String? {
        val p = normalizePrefix(prefix) ?: return null
        val target = githubUrl.trim()
        if (target.isEmpty()) return null
        if (!target.startsWith("https://") && !target.startsWith("http://")) return null
        return p + target.trimStart('/')
    }

    /** 用户自定义镜像节点：地址非法时返回 null；显示名为域名（无主机名时用「自定义镜像」）。 */
    fun customMirror(customUrl: String): MirrorNode? {
        val p = normalizePrefix(customUrl) ?: return null
        val host = runCatching { URI(p).host }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: CUSTOM_NAME
        return MirrorNode(CUSTOM_ID, host, p)
    }

    /** 全部可选镜像（5 个内置 + 可选的合法自定义镜像）。 */
    fun enabledMirrors(customUrl: String): List<MirrorNode> =
        BUILTIN + listOfNotNull(customMirror(customUrl))

    /** 解析当前选中的具体镜像（auto 返回 null；custom 无效 / id 不存在也返回 null）。 */
    fun resolveMirror(selectedMirrorId: String, customUrl: String): MirrorNode? = when (val id = selectedMirrorId.trim()) {
        AUTO_ID, "" -> null
        CUSTOM_ID -> customMirror(customUrl)
        else -> builtinById(id)
    }

    /** 按给定 id 顺序（如测速结果）重排镜像，未列出的镜像按原顺序补在后面。 */
    fun orderMirrors(mirrors: List<MirrorNode>, orderedIds: List<String>): List<MirrorNode> {
        if (orderedIds.isEmpty()) return mirrors
        val byId = mirrors.associateBy { it.id }
        val ordered = orderedIds.mapNotNull { byId[it.trim()] }.distinctBy { it.id }
        return ordered + mirrors.filter { m -> ordered.none { it.id == m.id } }
    }
}

/** 更新传输实际走过的通道类型。 */
enum class UpdateRouteKind(val label: String) {
    /** 本机 mihomo 代理端口 127.0.0.1:<MihomoRuntime.MIXED_PORT>（HTTP/mixed 实际端口，运行时动态读取；双端口拆分时 SOCKS5 走通用设置的 SOCKS5 端口） */
    PROXY("本机代理"),

    /** GitHub 镜像节点（前缀 + 原 GitHub URL） */
    MIRROR("镜像"),

    /** 直连 GitHub（Proxy.NO_PROXY + SafeDns） */
    DIRECT("直连"),
}

/** 一条具体的尝试路线（镜像路线带具体镜像节点）。 */
data class UpdateRoute(
    val kind: UpdateRouteKind,
    val mirror: MirrorNode? = null,
) {
    val label: String
        get() = when (kind) {
            UpdateRouteKind.MIRROR -> "镜像 ${mirror?.name.orEmpty()}".trim()
            else -> kind.label
        }

    companion object {
        val PROXY = UpdateRoute(UpdateRouteKind.PROXY)
        val DIRECT = UpdateRoute(UpdateRouteKind.DIRECT)
        fun mirror(m: MirrorNode) = UpdateRoute(UpdateRouteKind.MIRROR, m)
    }
}

/**
 * 纯逻辑路由规划（JVM 可单测）。
 *
 * - [UpdateChannel.PROXY]：**只**走本机代理 127.0.0.1:<MihomoRuntime.MIXED_PORT>（HTTP 代理端口，运行时动态读取）；代理未监听时返回空列表（调用方给出明确提示）；
 * - [UpdateChannel.DIRECT]：**只**直连（安全 DNS）；
 * - [UpdateChannel.MIRROR]：**只**走镜像——选中具体镜像就只用它；`auto` 按测速顺序 / 默认顺序依次尝试全部镜像；
 *   选中 `custom` 只用自定义镜像（无效则为空列表）；
 * - [UpdateChannel.AUTO]：本机代理可达 → 本机代理 → 镜像（同上）→ 直连；代理未监听 → 镜像 → 直连。
 */
object UpdateRoutePlanner {

    fun mirrorRoutes(
        selectedMirrorId: String = UpdateMirrors.AUTO_ID,
        customMirrorUrl: String = "",
        mirrorOrder: List<String> = emptyList(),
    ): List<UpdateRoute> {
        val id = selectedMirrorId.trim().ifEmpty { UpdateMirrors.AUTO_ID }
        return when (id) {
            UpdateMirrors.AUTO_ID -> {
                val all = UpdateMirrors.orderMirrors(UpdateMirrors.enabledMirrors(customMirrorUrl), mirrorOrder)
                all.map { UpdateRoute.mirror(it) }
            }
            UpdateMirrors.CUSTOM_ID -> listOfNotNull(UpdateMirrors.customMirror(customMirrorUrl)).map { UpdateRoute.mirror(it) }
            else -> listOfNotNull(UpdateMirrors.builtinById(id)).map { UpdateRoute.mirror(it) }
        }
    }

    fun plan(
        channel: UpdateChannel,
        proxyReachable: Boolean,
        selectedMirrorId: String = UpdateMirrors.AUTO_ID,
        customMirrorUrl: String = "",
        mirrorOrder: List<String> = emptyList(),
    ): List<UpdateRoute> {
        val mirrors = mirrorRoutes(selectedMirrorId, customMirrorUrl, mirrorOrder)
        return when (channel) {
            UpdateChannel.PROXY -> if (proxyReachable) listOf(UpdateRoute.PROXY) else emptyList()
            UpdateChannel.DIRECT -> listOf(UpdateRoute.DIRECT)
            UpdateChannel.MIRROR -> mirrors
            UpdateChannel.AUTO -> buildList {
                if (proxyReachable) add(UpdateRoute.PROXY)
                addAll(mirrors)
                add(UpdateRoute.DIRECT)
            }
        }
    }

    /** 规划结果为空时给出可直接展示给用户的中文原因；正常情况返回 null。 */
    fun emptyPlanMessage(
        channel: UpdateChannel,
        proxyReachable: Boolean,
        selectedMirrorId: String = UpdateMirrors.AUTO_ID,
        customMirrorUrl: String = "",
    ): String? {
        val id = selectedMirrorId.trim().ifEmpty { UpdateMirrors.AUTO_ID }
        return when {
            channel == UpdateChannel.PROXY && !proxyReachable ->
                "本机代理未运行（127.0.0.1:${MihomoRuntime.MIXED_PORT} 未监听）：请先在仪表盘连接轻羽内核，或把下载通道改为「自动 / 镜像加速 / 直连」"
            channel == UpdateChannel.MIRROR && id == UpdateMirrors.CUSTOM_ID && customMirrorUrl.isBlank() ->
                "已选择「自定义镜像」，请先填写镜像前缀地址（如 https://my-mirror.example.com/）"
            channel == UpdateChannel.MIRROR && id == UpdateMirrors.CUSTOM_ID && UpdateMirrors.customMirror(customMirrorUrl) == null ->
                "自定义镜像地址无效：请填写以 http(s):// 开头、不含空格与查询参数的镜像前缀"
            channel == UpdateChannel.MIRROR && id != UpdateMirrors.AUTO_ID && id != UpdateMirrors.CUSTOM_ID && UpdateMirrors.builtinById(id) == null ->
                "所选镜像节点不存在，请重新选择镜像节点"
            else -> null
        }
    }
}

/** 实时下载速度格式化：`KB/s` / `MB/s`（0 或负数返回空串）。 */
object SpeedFormat {
    fun format(bytesPerSec: Long): String = when {
        bytesPerSec <= 0L -> ""
        bytesPerSec >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
        bytesPerSec >= 1024L -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
        else -> "$bytesPerSec B/s"
    }
}

/**
 * 滑动窗口测速器（纯 JVM，可注入时钟单测）：每 [windowMs] 毫秒用「窗口内新增字节 / 耗时」估算一次速度。
 * 服务端忽略 Range 从头重写（累计字节变小）时自动重置窗口，不会算出负数或虚高速度。
 */
class SpeedMeter(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val windowMs: Long = 600L,
) {
    private var windowAt = -1L
    private var windowBytes = 0L
    private var lastTotal = 0L
    private var lastBps = 0L

    fun reset() {
        windowAt = -1L
        windowBytes = 0L
        lastTotal = 0L
        lastBps = 0L
    }

    /** 每次进度回调时传入累计已下载字节，返回最新估算速度（字节/秒）。 */
    fun onProgress(totalBytes: Long): Long {
        val now = clockMs()
        if (windowAt < 0L) {
            windowAt = now
            windowBytes = totalBytes
            lastTotal = totalBytes
            return 0L
        }
        if (totalBytes < lastTotal) {
            // 从头重写：重置窗口
            windowAt = now
            windowBytes = totalBytes
            lastTotal = totalBytes
            lastBps = 0L
            return 0L
        }
        lastTotal = totalBytes
        val elapsed = now - windowAt
        if (elapsed >= windowMs) {
            val delta = totalBytes - windowBytes
            if (delta >= 0L) lastBps = delta * 1000L / elapsed
            windowAt = now
            windowBytes = totalBytes
        }
        return lastBps
    }

    val bytesPerSecond: Long get() = lastBps
}

/** 单个镜像的测速结果。 */
data class MirrorProbeResult(
    val mirror: MirrorNode,
    val reachable: Boolean,
    val latencyMs: Long = 0L,
    val httpCode: Int = 0,
    /** 重定向前的首个状态码（如 302）；未重定向时等于 httpCode。 */
    val firstCode: Int = 0,
    val redirected: Boolean = false,
    val error: String = "",
) {
    /** 界面展示：`120 ms` / `不可用` / `40 ms · 302 → 正常`。 */
    val label: String
        get() = when {
            !reachable -> "不可用"
            redirected -> "$latencyMs ms · ${firstCode.takeIf { it > 0 } ?: httpCode} → 正常"
            else -> "$latencyMs ms"
        }

    /** 排序用：可达的按延迟升序在前，不可用的排最后。 */
    val sortKey: Long get() = if (reachable) latencyMs else Long.MAX_VALUE
}

/** 测速结果排序（可达 + 低延迟优先；不可达保持原顺序排后）。 */
fun orderProbeResults(results: List<MirrorProbeResult>): List<MirrorProbeResult> {
    val ok = results.filter { it.reachable }.sortedBy { it.latencyMs }
    val bad = results.filterNot { it.reachable }
    return ok + bad
}

/** 测速结果 → 自动择优顺序（只含可达镜像的 id，按延迟升序）。 */
fun mirrorOrderFromProbe(results: List<MirrorProbeResult>): List<String> =
    orderProbeResults(results).filter { it.reachable }.map { it.mirror.id }
