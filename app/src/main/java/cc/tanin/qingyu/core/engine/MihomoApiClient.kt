package cc.tanin.qingyu.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 一条 mihomo 活跃连接（GET /connections 的单条记录）。 */
data class MihomoConnection(
    val id: String = "",
    /** 目标主机（优先 host / sniffHost / destinationIP）。 */
    val host: String = "-",
    /** 目标 host:port。 */
    val destination: String = "-",
    val network: String = "",
    val type: String = "",
    val process: String = "",
    val chains: List<String> = emptyList(),
    val rule: String = "",
    val rulePayload: String = "",
    val upload: Long = 0,
    val download: Long = 0,
    val start: String = "",
)

/** /connections 快照：活跃连接列表 + 累计流量 / 内存。 */
data class MihomoConnections(
    val connections: List<MihomoConnection> = emptyList(),
    val uploadTotal: Long = 0,
    val downloadTotal: Long = 0,
    val memory: Long = 0,
)

/** GET /providers/rules 里单个 rule-provider 的健康摘要（RULE-64 静默失效检测用）。 */
data class MihomoRuleProvider(
    val name: String = "",
    /** 内核实际加载的规则条数；缺失 / 非数字 / 负数一律按 0 处理（即视为未加载）。 */
    val ruleCount: Int = 0,
    val vehicleType: String = "",
    val behavior: String = "",
    val updatedAt: String = "",
)

/**
 * GET /providers/rules 健康摘要：各 provider 的 ruleCount + 零规则名单。
 *
 * 远程规则集若拉到的是 HTML 挑战页 / 空文件，内核往往不报错、只是 ruleCount 静默为 0，
 * 分流随之失效；[zeroRuleProviders] 就是给诊断与界面告警直接用的名单。
 */
data class RuleProvidersSummary(
    val providers: List<MihomoRuleProvider> = emptyList(),
) {
    /** ruleCount 为 0（未加载到任何规则）的 provider 名称，按名称排序。 */
    val zeroRuleProviders: List<String>
        get() = providers.filter { it.ruleCount <= 0 }.map { it.name }

    /** 全部 provider 的规则总数。 */
    val totalRuleCount: Int
        get() = providers.sumOf { it.ruleCount.coerceAtLeast(0) }

    /** 是否所有 provider 都零规则（无 provider 时为 false，避免把「未配置」误报成「全失效」）。 */
    val isAllZero: Boolean
        get() = providers.isNotEmpty() && zeroRuleProviders.size == providers.size
}


/** GET /providers/proxies 里单个 proxy-provider 的健康摘要（FLOW-104）。 */
data class MihomoProxyProvider(
    val name: String = "",
    val vehicleType: String = "",
    val updatedAt: String = "",
    /** provider 内全部成员名（含 COMPATIBLE 等占位）。 */
    val proxyNames: List<String> = emptyList(),
) {
    /** 真实可用节点数：不含 COMPATIBLE（空组占位假连接）/ REJECT / DIRECT。 */
    val usableProxyCount: Int
        get() = proxyNames.count { !isPlaceholderProxy(it) }

    /** 没有任何真实可用节点（拉取失败 / 缓存为空 / 只剩 COMPATIBLE）。 */
    val isEmpty: Boolean get() = usableProxyCount <= 0

    companion object {
        fun isPlaceholderProxy(name: String): Boolean =
            name.trim().uppercase() in setOf("COMPATIBLE", "REJECT", "DIRECT", "GLOBAL")
    }
}

/** GET /proxies 里单个策略组的健康摘要（FLOW-104）：当前选中 now 与成员名单。 */
data class MihomoProxyGroup(
    val name: String = "",
    val type: String = "",
    /** 当前选中成员（内核 `now` 字段）。 */
    val now: String = "",
    val all: List<String> = emptyList(),
) {
    /** 成员全是 COMPATIBLE 占位（provider 没拉到节点时的假连接组）。 */
    val allCompatible: Boolean
        get() = all.isNotEmpty() && all.all { it.trim().equals("COMPATIBLE", ignoreCase = true) }

    /** 当前选中就是 COMPATIBLE 占位。 */
    val nowCompatible: Boolean get() = now.trim().equals("COMPATIBLE", ignoreCase = true)

    /** 真实可用成员数（不含 COMPATIBLE / REJECT / DIRECT / GLOBAL 占位）。 */
    val usableCount: Int get() = all.count { !MihomoProxyProvider.isPlaceholderProxy(it) }
}

/**
 * FLOW-104：provider + 策略组健康摘要（/providers/proxies 与 /proxies 合并读回）。
 *
 * 用来在启动后如实判定「内核起来了但 provider 为空 / 全 COMPATIBLE」这类假就绪，
 * 而不是只看 /version 就报正常连接。
 */
data class ProviderHealthSummary(
    val proxyProviders: List<MihomoProxyProvider> = emptyList(),
    val groups: List<MihomoProxyGroup> = emptyList(),
) {
    /** 全部 provider 的真实可用节点总数。 */
    val totalUsableNodes: Int get() = proxyProviders.sumOf { it.usableProxyCount }

    /** 0 可用节点的 provider 名称（按名称排序）。 */
    val emptyProviders: List<String>
        get() = proxyProviders.filter { it.isEmpty }.map { it.name }

    /** 成员全是 COMPATIBLE 的策略组名称（按名称排序）。 */
    val allCompatibleGroups: List<String>
        get() = groups.filter { it.allCompatible }.map { it.name }

    /** 当前选中为 COMPATIBLE 的策略组名称。 */
    val nowCompatibleGroups: List<String>
        get() = groups.filter { it.nowCompatible }.map { it.name }

    /** 各组当前选中 now（组名 → now），供诊断 / 界面直接展示。 */
    val groupNow: Map<String, String>
        get() = groups.filter { it.now.isNotBlank() }.associate { it.name to it.now }

    /** 有 provider 却 0 可用节点，或存在全 COMPATIBLE 组：假就绪，必须显式告警。 */
    val isDegraded: Boolean
        get() = (proxyProviders.isNotEmpty() && totalUsableNodes <= 0) || allCompatibleGroups.isNotEmpty()

    /** 一行健康摘要，例如 `provider 2 个（可用节点 30）· 策略组 8 个`，异常时点名空 provider / COMPATIBLE 组。 */
    val summary: String
        get() = buildString {
            append("proxy-providers ${proxyProviders.size} 个（可用节点 $totalUsableNodes）")
            if (emptyProviders.isNotEmpty()) append("，空 provider：${emptyProviders.joinToString("、")}")
            append(" · 策略组 ${groups.size} 个")
            if (allCompatibleGroups.isNotEmpty()) {
                append("，全 COMPATIBLE 组：${allCompatibleGroups.joinToString("、")}")
            }
        }
}

/** GET /configs 应答的代理端口指纹（CTRL-56 防串台校验用，未设置的端口为 0）。 */
data class MihomoConfigsPorts(
    /** `port`（HTTP 代理端口，双端口拆分时生效）。 */
    val port: Int = 0,
    /** `socks-port`（SOCKS5 代理端口，双端口拆分时生效）。 */
    val socksPort: Int = 0,
    /** `mixed-port`（HTTP/SOCKS5 混合端口）。 */
    val mixedPort: Int = 0,
)

/**
 * mihomo 本地 REST 控制器客户端（`http://127.0.0.1:<API_PORT>`，默认 9090、冲突时动态切换，
 * 每次请求带 `Authorization: Bearer <secret>`）。
 *
 * 所有方法都在调用线程同步执行，调用方请放到 IO 线程。
 * - [fetchVersion]：GET /version → 内核真实版本号；
 * - [fetchConfigsPorts]：GET /configs → 代理端口指纹（port / socks-port / mixed-port）；
 * - [fetchTrafficOnce] / [openTrafficStream]：GET /traffic（每秒一行 JSON）→ 实时上下行速率；
 * - [fetchConnections]：GET /connections → 活跃连接（Connections 页面）；
 * - [fetchRuleProviders]：GET /providers/rules → 各 rule-provider 的 ruleCount 与零规则名单（RULE-64）；
 * - [fetchProviderHealth]：GET /providers/proxies + GET /proxies → provider 可用节点数与各组 now / 全 COMPATIBLE 判定（FLOW-104）；
 * - [selectProxy]：PUT /proxies/{group} {"name": node} → 连接状态下切换策略组成员；
 * - [testDelay]：GET /proxies/{node}/delay?url=&timeout= → mihomo 实测延迟；
 * - [updateMode]：PATCH /configs {"mode": ...} → 连接状态下切换分流模式。
 *
 * secret 由调用方以 `secretProvider` 提供（存在 `filesDir/mihomo/controller.secret`，随安装随机生成，绝不硬编码）。
 */
class MihomoApiClient(
    private val baseUrl: String = "http://${MihomoRuntime.API_HOST}:${MihomoRuntime.API_PORT}",
    private val secretProvider: () -> String,
) : Closeable {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    // FD-123：四个超时档位共用同一个连接池与 Dispatcher（newBuilder 派生），
    // close() 一次即可取消全部进行中请求并 evictAll 全部空闲连接。此前每档一个
    // 独立 OkHttpClient、且从不关闭：每轮开关 VPN 新建一个 ApiClient，旧池里的
    // keep-alive 连接在内核退出后变成 CLOSE-WAIT 挂在主进程里逐轮累积（FD 泄漏）。
    // 池上限压到 3 条、keep-alive 60 秒：控制器是本机回环，watch 每 2 秒轮询足够复用。
    private val connectionPool = ConnectionPool(3, 60, TimeUnit.SECONDS)

    private val baseHttp: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(connectionPool)
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val fastHttp: OkHttpClient = baseHttp.newBuilder()
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    private val oneShotHttp: OkHttpClient = baseHttp.newBuilder()
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val delayHttp: OkHttpClient = baseHttp.newBuilder()
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(24, TimeUnit.SECONDS)
        .build()

    private val streamHttp: OkHttpClient = baseHttp.newBuilder()
        // FD-123：/traffic 每秒推一行，15 秒无数据即判定半开连接已死并断开，
        // 由 MihomoEngine 的看门狗重连到当前 port/secret；此前 readTimeout=0
        // 会让死掉的流线程永远挂在 read 上，UI 速率恒 0 且 socket 不释放。
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val closedFlag = AtomicBoolean(false)

    /** 是否已 [close]；关闭后所有新请求立即失败，绝不复活旧连接池。 */
    val isClosed: Boolean get() = closedFlag.get()

    /** 进行中的请求（含 /traffic 长连接），close() 时逐个 cancel。 */
    private val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()

    /** 测试可见：当前进行中请求数。 */
    internal val activeCallCount: Int get() = activeCalls.size

    /** 测试可见：连接池里现存连接数（空闲 + 使用中）。 */
    internal fun pooledConnectionCount(): Int = connectionPool.connectionCount()

    private fun trackedCall(client: OkHttpClient, request: Request): Call {
        val call = client.newCall(request)
        activeCalls.add(call)
        // close() 与建请求竞态时，新请求也必须被取消，不能漏网。
        if (isClosed) call.cancel()
        return call
    }

    /** 同步执行并确保响应体关闭、请求从跟踪集移除；已关闭时直接抛错。 */
    private inline fun <T> executeTracked(
        client: OkHttpClient,
        request: Request,
        block: (Response) -> T,
    ): T {
        check(!isClosed) { "控制器客户端已关闭" }
        val call = trackedCall(client, request)
        try {
            return call.execute().use(block)
        } finally {
            activeCalls.remove(call)
        }
    }

    /**
     * FD-123：显式关闭本客户端的全部连接——取消所有进行中 HTTP/SSE 请求
     * （含 /traffic 长连接）、清空连接池、停掉 Dispatcher 线程池。
     * 幂等；断开 VPN / 停止服务 / 重启控制器 / 切换 api 实例时必须调用，
     * 否则旧池的空闲连接会在内核退出后以 CLOSE-WAIT 形式逐轮累积。
     */
    override fun close() {
        if (!closedFlag.compareAndSet(false, true)) return
        activeCalls.forEach { runCatching { it.cancel() } }
        runCatching { baseHttp.dispatcher.cancelAll() }
        runCatching { connectionPool.evictAll() }
        runCatching { baseHttp.dispatcher.executorService.shutdown() }
    }

    /** [close] 的别名，语义相同：断开与控制器的全部连接。 */
    fun disconnect() = close()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun base(): String = baseUrl.trimEnd('/')

    private fun authed(url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${secretProvider()}")
            .header("Accept", "application/json")

    // ------------------------------------------------------------ /version

    fun fetchVersion(): Result<String> = runCatching {
        val request = authed("${base()}/version").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val version = runCatching {
                json.parseToJsonElement(body).jsonObject["version"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            version?.takeIf { it.isNotBlank() } ?: error("响应缺少 version 字段")
        }
    }

    // ------------------------------------------------------------ /configs 端口指纹（CTRL-56）

    /**
     * 读取 GET /configs 的代理端口指纹（port / socks-port / mixed-port）。
     *
     * 启动就绪判定用它核对应答的到底是不是自家内核：控制器端口若被其它 mihomo 实例
     * 占住，对方 /version 也会回 200，但其代理端口指纹通常与本次预期不同。
     */
    fun fetchConfigsPorts(): Result<MihomoConfigsPorts> = runCatching {
        val request = authed("${base()}/configs").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            parseConfigsPorts(body)
        }
    }

    /** 解析 /configs 响应体里的 port / socks-port / mixed-port；缺失或非数字字段按 0 处理。 */
    fun parseConfigsPorts(body: String): MihomoConfigsPorts {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return MihomoConfigsPorts()
        fun portOf(key: String): Int {
            // 只认 JSON 数字：字符串 "7890" 的 intOrNull 也会解析成功，指纹校验须按非法字段处理为 0
            val primitive = runCatching { root[key]?.jsonPrimitive }.getOrNull() ?: return 0
            if (primitive.isString) return 0
            return primitive.intOrNull?.takeIf { it in 0..65535 } ?: 0
        }
        return MihomoConfigsPorts(
            port = portOf("port"),
            socksPort = portOf("socks-port"),
            mixedPort = portOf("mixed-port"),
        )
    }

    // ------------------------------------------------------------ /providers/rules（RULE-64）

    /**
     * 读取 GET /providers/rules 的健康摘要：各 rule-provider 实际加载的 ruleCount
     * 与零规则名单。远程规则集静默失效（拉到挑战页 / 空文件）时 ruleCount 为 0，
     * 调用方据此告警，而不是等分流失效后靠猜。
     */
    fun fetchRuleProviders(): Result<RuleProvidersSummary> = runCatching {
        val request = authed("${base()}/providers/rules").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            if (isLikelyHtmlChallenge(body)) error("响应是 HTML 页面而非 /providers/rules JSON")
            parseRuleProvidersSummary(body)
        }
    }

    /**
     * 解析 /providers/rules 响应体：`{"providers": {"<name>": {"ruleCount": N, ...}}}`。
     *
     * 容错：providers 为数组、或根对象本身就是 provider 映射时也尽量解析；
     * ruleCount 缺失 / 非 JSON 数字 / 负数按 0 处理（进入 zeroRuleProviders 名单），
     * 整体不是 JSON 时返回空摘要，不抛异常。结果按 provider 名称排序，保证输出稳定。
     */
    fun parseRuleProvidersSummary(body: String): RuleProvidersSummary {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            ?: return RuleProvidersSummary()
        val entries = ArrayList<Pair<String, JsonObject>>()
        val providersEl = runCatching { root.jsonObject["providers"] }.getOrNull()
        when {
            providersEl != null -> collectRuleProviderEntries(providersEl, entries)
            else -> collectRuleProviderEntries(root, entries)
        }
        val providers = entries.mapNotNull { (key, obj) ->
            val name = key.ifBlank { obj.str("name") }.trim()
            if (name.isBlank()) return@mapNotNull null
            MihomoRuleProvider(
                name = name,
                ruleCount = ruleCountOf(obj),
                vehicleType = obj.str("vehicleType"),
                behavior = obj.str("behavior"),
                updatedAt = obj.str("updatedAt"),
            )
        }.sortedBy { it.name }
        return RuleProvidersSummary(providers = providers)
    }

    private fun collectRuleProviderEntries(
        element: kotlinx.serialization.json.JsonElement,
        out: MutableList<Pair<String, JsonObject>>,
    ) {
        runCatching { element.jsonObject }.getOrNull()?.let { map ->
            for ((name, value) in map) {
                val obj = runCatching { value.jsonObject }.getOrNull() ?: continue
                out.add(name to obj)
            }
            return
        }
        runCatching { element.jsonArray }.getOrNull()?.forEach { item ->
            val obj = runCatching { item.jsonObject }.getOrNull() ?: return@forEach
            out.add(obj.str("name") to obj)
        }
    }

    private fun ruleCountOf(obj: JsonObject): Int {
        // 只认 JSON 数字：字符串 "12" 视为字段异常，按 0 进入零规则告警名单
        val primitive = runCatching { obj["ruleCount"]?.jsonPrimitive }.getOrNull() ?: return 0
        if (primitive.isString) return 0
        return primitive.intOrNull?.coerceAtLeast(0) ?: 0
    }

    /**
     * 判断响应体是否疑似 Cloudflare / HTML 挑战页（而非预期的规则集 YAML / 文本 / JSON）。
     *
     * 远程规则集 URL 若被 Cloudflare 拦截，拉回的是一整页 HTML，内核解析不出规则却不报错，
     * 最终表现为 ruleCount 静默为 0；下载 / 诊断路径可用本函数提前识别并告警。
     *
     * 判定（纯函数，无副作用）：
     * - 强标记：正文头部出现 cf-challenge / challenge-platform / _cf_chl_opt 等 Cloudflare 挑战特征；
     * - HTML 页：去掉 BOM 与前导空白后以 `<!DOCTYPE html` / `<html` / `<head` 开头，
     *   或以 `<` 开头且头部含 `<html` 与 `<title` / `</html>`。
     * 合法 YAML（payload: ...）、文本规则列表、JSON 均不命中；正文中间偶然出现
     * `<html>` 字样（如规则注释）不误报。
     */
    fun isLikelyHtmlChallenge(body: String?): Boolean {
        if (body.isNullOrBlank()) return false
        val head = body.take(8192).lowercase()
        val strongMarkers = listOf(
            "cf-challenge",
            "challenge-platform",
            "cdn-cgi/challenge",
            "_cf_chl_opt",
            "cf_chl_",
            "just a moment...",
            "attention required! | cloudflare",
            "checking your browser before accessing",
        )
        if (strongMarkers.any { it in head }) return true
        val trimmed = head.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (trimmed.startsWith("<!doctype html") ||
            trimmed.startsWith("<html") ||
            trimmed.startsWith("<head")
        ) {
            return true
        }
        // 以标签开头且头部同时有 <html 与标题 / 闭合标签：整页 HTML，而非规则文本
        if (trimmed.startsWith("<") && "<html" in head.take(1024) &&
            ("<title" in head || "</html>" in head)
        ) {
            return true
        }
        return false
    }


    // ------------------------------------------------------------ /providers/proxies + /proxies 健康（FLOW-104）

    /**
     * 读取 provider 健康摘要：GET /providers/proxies（各 provider 真实可用节点数）
     * + GET /proxies（各策略组 now、是否全 COMPATIBLE）。
     * 任一端点失败即整体失败（健康状态未知时不伪造「正常」），调用方据此降级告警。
     */
    fun fetchProviderHealth(): Result<ProviderHealthSummary> = runCatching {
        val providers = fetchProxyProviders().getOrThrow()
        val groups = fetchProxyGroups().getOrThrow()
        ProviderHealthSummary(proxyProviders = providers, groups = groups)
    }

    /** 读取 GET /providers/proxies：各 proxy-provider 的成员名单与可用节点数。 */
    fun fetchProxyProviders(): Result<List<MihomoProxyProvider>> = runCatching {
        val request = authed("${base()}/providers/proxies").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            if (isLikelyHtmlChallenge(body)) error("响应是 HTML 页面而非 /providers/proxies JSON")
            parseProxyProviders(body)
        }
    }

    /**
     * 解析 /providers/proxies 响应体：`{"providers": {"<name>": {"proxies": [{"name": ...}], ...}}}`。
     * 容错：providers 为数组、或根对象本身就是 provider 映射时也尽量解析；
     * 成员可为对象数组或字符串数组；整体不是 JSON 时返回空列表，不抛异常。按名称排序。
     */
    fun parseProxyProviders(body: String): List<MihomoProxyProvider> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        val entries = ArrayList<Pair<String, JsonObject>>()
        val providersEl = runCatching { root.jsonObject["providers"] }.getOrNull()
        collectRuleProviderEntries(providersEl ?: root, entries)
        return entries.mapNotNull { (key, obj) ->
            val name = key.ifBlank { obj.str("name") }.trim()
            if (name.isBlank()) return@mapNotNull null
            val names = ArrayList<String>()
            val arr = runCatching { obj["proxies"]?.jsonArray }.getOrNull()
            arr?.forEach { item ->
                val member = runCatching { item.jsonObject.str("name") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: runCatching { item.jsonPrimitive.contentOrNull }.getOrNull()
                if (!member.isNullOrBlank()) names.add(member.trim())
            }
            MihomoProxyProvider(
                name = name,
                vehicleType = obj.str("vehicleType"),
                updatedAt = obj.str("updatedAt"),
                proxyNames = names,
            )
        }.sortedBy { it.name }
    }

    /** 读取 GET /proxies 的策略组健康摘要：各组 type / now / 成员名单。 */
    fun fetchProxyGroups(): Result<List<MihomoProxyGroup>> = runCatching {
        val request = authed("${base()}/proxies").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            if (isLikelyHtmlChallenge(body)) error("响应是 HTML 页面而非 /proxies JSON")
            parseProxyGroups(body)
        }
    }

    /**
     * 解析 /proxies 响应体里的策略组：带 `all` 成员数组或 type 为组类型
     * （select / url-test / fallback / load-balance / relay）的条目；
     * 普通节点（ss / trojan 等、无 all）不算组。按名称排序，整体不是 JSON 时返回空列表。
     */
    fun parseProxyGroups(body: String): List<MihomoProxyGroup> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return emptyList()
        val proxies = runCatching { root["proxies"]?.jsonObject }.getOrNull() ?: return emptyList()
        val groupTypes = setOf("select", "url-test", "fallback", "load-balance", "relay")
        val out = ArrayList<MihomoProxyGroup>()
        for ((key, el) in proxies) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            val type = obj.str("type").trim().lowercase()
            val all = runCatching {
                obj["all"]?.jsonArray?.mapNotNull { item ->
                    runCatching { item.jsonPrimitive.contentOrNull }.getOrNull()?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }
            }.getOrNull()
            if (all == null && type !in groupTypes) continue
            val name = key.ifBlank { obj.str("name") }.trim()
            if (name.isBlank()) continue
            out.add(
                MihomoProxyGroup(
                    name = name,
                    type = type,
                    now = obj.str("now").trim(),
                    all = all.orEmpty(),
                ),
            )
        }
        return out.sortedBy { it.name }
    }

    /**
     * 触发单个 proxy-provider 立即更新（PUT /providers/proxies/{name}）。
     * FLOW-104 缓存恢复后用它让内核重读本地缓存 / 按 DIRECT 重新拉取，不必重启内核。
     */
    fun updateProxyProvider(name: String): Result<Unit> =
        updateProvider("proxies", name)

    /** 触发单个 rule-provider 立即更新（PUT /providers/rules/{name}）。 */
    fun updateRuleProvider(name: String): Result<Unit> =
        updateProvider("rules", name)

    private fun updateProvider(kind: String, name: String): Result<Unit> = runCatching {
        val url = (base().toHttpUrlOrNull() ?: error("控制器地址无效"))
            .newBuilder()
            .addPathSegment("providers")
            .addPathSegment(kind)
            .addPathSegment(name)
            .build()
            .toString()
        val request = authed(url).put("".toRequestBody(jsonMedia)).build()
        // provider 更新可能要等远程拉取完成，给足时间但不无限等
        executeTracked(oneShotHttp, request) { resp ->
            if (resp.isSuccessful || resp.code == 204) Unit else error("HTTP ${resp.code}")
        }
    }

    // ------------------------------------------------------------ /traffic

    /**
     * 解析一行 /traffic 采样：`{"up":N,"down":N}`（字节/秒）。
     *
     * FD-123 容错：兼容 NDJSON 逐行、SSE `data:` 前缀、WS 帧里夹带的 JSON 对象，
     * up/down 接受整数 / 浮点 / 数字字符串，负数钳到 0。up 与 down 都缺失或
     * 非数字时返回 null——此前这类行（如错误 JSON）会被当成 0/0 采样推给 UI，
     * 还会刷新「最近采样时间」掩盖死掉的流，让速率恒显 0 B/s。
     */
    fun parseTraffic(line: String): TrafficSnapshot? = runCatching {
        var text = line.trim().removePrefix("data:").trim()
        val objStart = text.indexOf('{')
        val objEnd = text.lastIndexOf('}')
        if (objStart < 0 || objEnd <= objStart) return@runCatching null
        text = text.substring(objStart, objEnd + 1)
        val obj = json.parseToJsonElement(text).jsonObject
        val down = trafficLong(obj, "down")
        val up = trafficLong(obj, "up")
        if (down == null && up == null) return@runCatching null
        TrafficSnapshot(
            downBytesPerSec = (down ?: 0L).coerceAtLeast(0L),
            upBytesPerSec = (up ?: 0L).coerceAtLeast(0L),
            memoryBytes = (trafficLong(obj, "memory") ?: 0L).coerceAtLeast(0L),
        )
    }.getOrNull()

    /** /traffic 数值字段：JSON 数字（整数/浮点）或数字字符串都认，其余返回 null。 */
    private fun trafficLong(obj: JsonObject, key: String): Long? {
        val primitive = runCatching { obj[key]?.jsonPrimitive }.getOrNull() ?: return null
        return primitive.longOrNull
            ?: primitive.doubleOrNull?.toLong()
            ?: primitive.contentOrNull?.trim()?.toLongOrNull()
            ?: primitive.contentOrNull?.trim()?.toDoubleOrNull()?.toLong()
    }

    /** 读取 /traffic 的第一条有效采样后关闭（/traffic 是每秒推送的流）。 */
    fun fetchTrafficOnce(): Result<TrafficSnapshot> = runCatching {
        check(!isClosed) { "控制器客户端已关闭" }
        val request = authed("${base()}/traffic").get().build()
        val call = trackedCall(oneShotHttp, request)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val source = resp.body?.source() ?: error("响应为空")
                var guard = 0
                while (guard < 8) {
                    guard++
                    val line = source.readUtf8Line() ?: break
                    if (line.isBlank()) continue
                    parseTraffic(line)?.let { return@runCatching it }
                }
                error("未收到 /traffic 数据")
            }
        } finally {
            // 流式响应只读第一行：cancel + use{} 关响应体，确保 socket 立即释放、
            // 不回连接池冒充可复用连接（FD-123）。
            call.cancel()
            activeCalls.remove(call)
        }
    }

    /**
     * 打开 /traffic 长连接，每秒回调一次采样，直到 [Call.cancel]、[close] 或连接结束。
     * 回调发生在后台线程（`qingyu-mihomo-traffic`）。客户端已关闭时返回一个
     * 已取消的 Call，不建连接、不起线程，调用方 cancel 它也安全。
     */
    fun openTrafficStream(onSample: (TrafficSnapshot) -> Unit): Call {
        val request = authed("${base()}/traffic").get().build()
        val call = trackedCall(streamHttp, request)
        if (isClosed) {
            call.cancel()
            activeCalls.remove(call)
            return call
        }
        val thread = Thread({
            try {
                runCatching {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val source = resp.body?.source() ?: error("响应为空")
                        while (!call.isCanceled()) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isBlank()) continue
                            parseTraffic(line)?.let(onSample)
                        }
                    }
                }.onFailure { e ->
                    if (!call.isCanceled() && !isClosed) {
                        DiagLog.add("ENGINE", "流量流读取中断：${e.message ?: "连接关闭"}")
                    }
                }
            } finally {
                activeCalls.remove(call)
            }
        }, "qingyu-mihomo-traffic")
        thread.isDaemon = true
        thread.start()
        return call
    }

    // ------------------------------------------------------------ /connections

    fun fetchConnections(): Result<MihomoConnections> = runCatching {
        val request = authed("${base()}/connections").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            parseConnections(body)
        }
    }

    fun parseConnections(body: String): MihomoConnections {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return MihomoConnections()
        val list = ArrayList<MihomoConnection>()
        val arr = runCatching { root["connections"]?.jsonArray }.getOrNull()
        arr?.forEach { item ->
            val obj = runCatching { item.jsonObject }.getOrNull() ?: return@forEach
            val meta = runCatching { obj["metadata"]?.jsonObject }.getOrNull()
            val hostRaw = meta?.str("host").orEmpty()
                .ifBlank { meta?.str("sniffHost").orEmpty() }
                .ifBlank { meta?.str("destinationIP").orEmpty() }
            val port = meta?.str("destinationPort").orEmpty()
            val destination = when {
                hostRaw.isBlank() -> "-"
                port.isBlank() -> hostRaw
                else -> "$hostRaw:$port"
            }
            val chains = obj["chains"]?.let { el ->
                runCatching {
                    el.jsonArray.mapNotNull { c -> runCatching { c.jsonPrimitive.contentOrNull }.getOrNull() }
                }.getOrNull()
            }.orEmpty()
            list.add(
                MihomoConnection(
                    id = obj.str("id"),
                    host = hostRaw.ifBlank { "-" },
                    destination = destination,
                    network = meta?.str("network").orEmpty().uppercase(),
                    type = meta?.str("type").orEmpty(),
                    process = meta?.str("process").orEmpty(),
                    chains = chains,
                    rule = obj.str("rule"),
                    rulePayload = obj.str("rulePayload"),
                    upload = obj.long("upload"),
                    download = obj.long("download"),
                    start = obj.str("start"),
                )
            )
        }
        return MihomoConnections(
            connections = list,
            uploadTotal = root.long("uploadTotal"),
            downloadTotal = root.long("downloadTotal"),
            memory = root.long("memory"),
        )
    }

    /** 读取运行中的 mihomo 实际加载的全部节点 / 策略组名称（GET /proxies 的所有 key）。v0.3.2 诚实测速用。 */
    fun fetchProxyNames(): Result<Set<String>> = runCatching {
        val request = authed("${base()}/proxies").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = json.parseToJsonElement(body).jsonObject
            val proxies = runCatching { root["proxies"]?.jsonObject }.getOrNull() ?: return@runCatching emptySet()
            proxies.keys.toSet()
        }
    }

    // ------------------------------------------------------------ /proxies 当前选择

    /** 读取所有策略组 / 节点的当前选中项（GET /proxies → 每个对象里的 `now` 字段，如 {"节点选择":"自动优选"}）。 */
    fun fetchProxiesNow(): Result<Map<String, String>> = runCatching {
        val request = authed("${base()}/proxies").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = json.parseToJsonElement(body).jsonObject
            val proxies = runCatching { root["proxies"]?.jsonObject }.getOrNull() ?: return@runCatching emptyMap()
            val out = HashMap<String, String>()
            for ((name, el) in proxies) {
                val now = runCatching { el.jsonObject["now"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                if (!now.isNullOrBlank()) out[name] = now
            }
            out
        }
    }

    /**
     * 读取 GET /proxies 原始响应体（FD-123：供 ViewModel 解析叶子 alive，
     * 统一走本客户端的连接池与 close/cancel 管理，不再另开 HttpURLConnection
     * 直读控制器，避免又一条无人关闭的连接路径）。
     */
    fun fetchProxiesBody(): Result<String> = runCatching {
        val request = authed("${base()}/proxies").get().build()
        executeTracked(fastHttp, request) { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            body
        }
    }

    // ------------------------------------------------------------ /connections 关闭

    /** 关闭单条活跃连接（DELETE /connections/{id}）。 */
    fun closeConnection(id: String): Result<Unit> = runCatching {
        val url = (base().toHttpUrlOrNull() ?: error("控制器地址无效"))
            .newBuilder()
            .addPathSegment("connections")
            .addPathSegment(id)
            .build()
            .toString()
        val request = authed(url).delete().build()
        executeTracked(fastHttp, request) { resp ->
            if (resp.isSuccessful || resp.code == 404) Unit else error("HTTP ${resp.code}")
        }
    }

    /** 关闭全部活跃连接（DELETE /connections）。 */
    fun closeAllConnections(): Result<Unit> = runCatching {
        val request = authed("${base()}/connections").delete().build()
        executeTracked(fastHttp, request) { resp ->
            if (resp.isSuccessful) Unit else error("HTTP ${resp.code}")
        }
    }

    // ------------------------------------------------------------ /proxies/{group}

    /** 在运行中的内核里切换策略组成员（group 为策略组名，node 为成员名 / DIRECT / REJECT）。 */
    fun selectProxy(group: String, node: String): Result<Unit> = runCatching {
        val url = (base().toHttpUrlOrNull() ?: error("控制器地址无效"))
            .newBuilder()
            .addPathSegment("proxies")
            .addPathSegment(group)
            .build()
            .toString()
        val payload = buildJsonObject { put("name", node) }.toString().toRequestBody(jsonMedia)
        val request = authed(url).put(payload).build()
        executeTracked(fastHttp, request) { resp ->
            if (resp.isSuccessful) {
                Unit
            } else {
                val text = resp.body?.string().orEmpty()
                error("HTTP ${resp.code}${if (text.isNotBlank()) " · ${text.take(160)}" else ""}")
            }
        }
    }

    // ------------------------------------------------------------ /proxies/{node}/delay

    /** 真实延迟测试（GET /proxies/{node}/delay?url=...&timeout=...），返回毫秒数。 */
    fun testDelay(node: String, url: String, timeoutMs: Int): Result<Int> = runCatching {
        val timeout = timeoutMs.coerceIn(1000, 15000)
        val target = (base().toHttpUrlOrNull() ?: error("控制器地址无效"))
            .newBuilder()
            .addPathSegment("proxies")
            .addPathSegment(node)
            .addPathSegment("delay")
            .addQueryParameter("url", url.ifBlank { "http://cp.cloudflare.com/generate_204" })
            .addQueryParameter("timeout", timeout.toString())
            .build()
            .toString()
        val request = authed(target).get().build()
        executeTracked(delayHttp, request) { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { json.parseToJsonElement(text).jsonObject.str("message") }.getOrNull().orEmpty()
                error(if (msg.isNotBlank()) msg else "HTTP ${resp.code}")
            }
            val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: error("响应不是 JSON")
            val delay = obj["delay"]?.jsonPrimitive?.intOrNull ?: error("响应缺少 delay")
            if (delay <= 0) error("超时") else delay
        }
    }

    // ------------------------------------------------------------ /configs mode

    fun updateMode(mode: String): Result<Unit> = runCatching {
        val payload = buildJsonObject { put("mode", mode) }.toString().toRequestBody(jsonMedia)
        val request = authed("${base()}/configs").patch(payload).build()
        executeTracked(fastHttp, request) { resp ->
            if (resp.isSuccessful) Unit else error("HTTP ${resp.code}")
        }
    }
}

private fun JsonObject.str(key: String): String =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()

private fun JsonObject.long(key: String): Long =
    runCatching { this[key]?.jsonPrimitive?.longOrNull }.getOrNull() ?: 0L
