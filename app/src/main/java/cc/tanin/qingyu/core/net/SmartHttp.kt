package cc.tanin.qingyu.core.net

import cc.tanin.qingyu.core.engine.MihomoRuntime
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/** 请求实际走过的通道（用于状态文案与日志）。 */
enum class RouteChannel(val label: String) {
    /** 直连（安全 DNS：IPv4 优先 + 过滤污染 + DoH 回退） */
    DIRECT("直连"),

    /** 本机 mihomo 混合端口（HTTP 代理 127.0.0.1:7890，由 mihomo 用干净 DNS 解析） */
    LOCAL_PROXY("本机代理"),
}

/**
 * 本机 mihomo 混合端口探测（纯 JVM，单测可直接用 ServerSocket 验证）。
 * 只要 `127.0.0.1:7890` 能 TCP 连上，就认为本机代理可用（Root / 免 Root 都会监听 mixed-port 7890）。
 */
object LocalProxy {
    const val HOST = "127.0.0.1"

    fun defaultPort(): Int = MihomoRuntime.MIXED_PORT

    fun isListening(port: Int = defaultPort(), timeoutMs: Int = 350): Boolean {
        if (port !in 1..65535) return false
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(HOST, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }
}

/**
 * 纯逻辑路由顺序（JVM 可单测）：
 * - [preferProxy]=true（更新下载：mihomo 在跑就优先走本机代理，失败再回落直连）；
 * - [preferProxy]=false（远程心跳：直连优先，失败且本机代理可达时自动切到本机代理）；
 * - 本机代理不可达就只直连。
 */
object RoutePlanner {
    fun plan(preferProxy: Boolean, proxyReachable: Boolean): List<RouteChannel> = when {
        preferProxy && proxyReachable -> listOf(RouteChannel.LOCAL_PROXY, RouteChannel.DIRECT)
        proxyReachable -> listOf(RouteChannel.DIRECT, RouteChannel.LOCAL_PROXY)
        else -> listOf(RouteChannel.DIRECT)
    }
}

data class Routed<T>(val value: T, val channel: RouteChannel)

/**
 * v0.3.5 · 双通道智能 HTTP 执行器（远程心跳 / 更新检查 / APK 下载共用）。
 *
 * - [directClient] 由调用方构造（应带 `Proxy.NO_PROXY` + `RelayDns.SafeDns()` + 合适超时）；
 * - 本机代理客户端从 [directClient] 派生：`Proxy(Type.HTTP, InetSocketAddress("127.0.0.1", port))`，
 *   域名由 mihomo 自己解析（不经过被污染的系统 DNS）；
 * - 按 [RoutePlanner] 依次尝试：通道抛 [IOException]（DNS 污染 / IPv6 超时 / 连接失败 / 流中断）时
 *   自动切换备用通道并回调 [onFallbackLog]；HTTP 状态码错误（非 2xx）属于“请求已到达服务器”，不触发通道切换；
 * - 每次尝试前回调 [onAttempt]，调用方据此更新日志 / UI 文案（如「正在通过本机代理下载 v0.3.5…」）。
 */
class SmartHttp(
    private val directClient: OkHttpClient,
    private val proxyPortProvider: () -> Int = { LocalProxy.defaultPort() },
    private val proxyProbe: (Int) -> Boolean = { LocalProxy.isListening(it) },
    private val onFallbackLog: (String) -> Unit = {},
) {
    private val proxyClients = ConcurrentHashMap<Int, OkHttpClient>()

    fun proxyClient(port: Int = proxyPortProvider()): OkHttpClient =
        proxyClients.getOrPut(port) {
            directClient.newBuilder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(LocalProxy.HOST, port)))
                .build()
        }

    fun currentProxyPort(): Int = proxyPortProvider()

    fun isProxyReachable(): Boolean {
        val port = proxyPortProvider()
        return runCatching { proxyProbe(port) }.getOrDefault(false)
    }

    fun <T> execute(
        preferProxy: Boolean = false,
        onAttempt: (RouteChannel) -> Unit = {},
        block: (OkHttpClient, RouteChannel) -> T,
    ): Routed<T> {
        val port = proxyPortProvider()
        val reachable = runCatching { proxyProbe(port) }.getOrDefault(false)
        val plan = RoutePlanner.plan(preferProxy, reachable)
        val errors = ArrayList<String>()
        var last: IOException? = null
        for ((idx, route) in plan.withIndex()) {
            onAttempt(route)
            try {
                val client = if (route == RouteChannel.LOCAL_PROXY) proxyClient(port) else directClient
                return Routed(block(client, route), route)
            } catch (e: IOException) {
                last = e
                val reason = e.message ?: e.javaClass.simpleName
                errors += "${route.label}失败：$reason"
                if (idx < plan.lastIndex) {
                    onFallbackLog("${route.label}通道异常（疑似 DNS 污染/IPv6 超时）：$reason；已自动切换${plan[idx + 1].label}通道")
                }
            }
        }
        throw IOException(errors.joinToString("；").ifBlank { last?.message ?: "网络请求失败" }, last)
    }
}
