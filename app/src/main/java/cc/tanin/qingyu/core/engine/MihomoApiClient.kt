package cc.tanin.qingyu.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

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
 * - [selectProxy]：PUT /proxies/{group} {"name": node} → 连接状态下切换策略组成员；
 * - [testDelay]：GET /proxies/{node}/delay?url=&timeout= → mihomo 实测延迟；
 * - [updateMode]：PATCH /configs {"mode": ...} → 连接状态下切换分流模式。
 *
 * secret 由调用方以 `secretProvider` 提供（存在 `filesDir/mihomo/controller.secret`，随安装随机生成，绝不硬编码）。
 */
class MihomoApiClient(
    private val baseUrl: String = "http://${MihomoRuntime.API_HOST}:${MihomoRuntime.API_PORT}",
    private val secretProvider: () -> String,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val fastHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val oneShotHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val delayHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(24, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val streamHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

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
        fastHttp.newCall(request).execute().use { resp ->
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
        fastHttp.newCall(request).execute().use { resp ->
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

    // ------------------------------------------------------------ /traffic

    fun parseTraffic(line: String): TrafficSnapshot? = runCatching {
        val obj = json.parseToJsonElement(line).jsonObject
        TrafficSnapshot(
            downBytesPerSec = obj["down"]?.jsonPrimitive?.longOrNull ?: 0L,
            upBytesPerSec = obj["up"]?.jsonPrimitive?.longOrNull ?: 0L,
            memoryBytes = obj["memory"]?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }.getOrNull()

    /** 读取 /traffic 的第一条采样后关闭（/traffic 是每秒推送的流）。 */
    fun fetchTrafficOnce(): Result<TrafficSnapshot> = runCatching {
        val request = authed("${base()}/traffic").get().build()
        val call = oneShotHttp.newCall(request)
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
            call.cancel()
        }
    }

    /**
     * 打开 /traffic 长连接，每秒回调一次采样，直到 [Call.cancel] 或连接结束。
     * 回调发生在后台线程（`qingyu-mihomo-traffic`）。
     */
    fun openTrafficStream(onSample: (TrafficSnapshot) -> Unit): Call {
        val request = authed("${base()}/traffic").get().build()
        val call = streamHttp.newCall(request)
        val thread = Thread({
            runCatching {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val source = resp.body?.source() ?: error("响应为空")
                    while (!call.isCanceled() && !source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        parseTraffic(line)?.let(onSample)
                    }
                }
            }.onFailure { e ->
                if (!call.isCanceled()) DiagLog.add("ENGINE", "流量流读取中断：${e.message ?: "连接关闭"}")
            }
        }, "qingyu-mihomo-traffic")
        thread.isDaemon = true
        thread.start()
        return call
    }

    // ------------------------------------------------------------ /connections

    fun fetchConnections(): Result<MihomoConnections> = runCatching {
        val request = authed("${base()}/connections").get().build()
        fastHttp.newCall(request).execute().use { resp ->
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
        fastHttp.newCall(request).execute().use { resp ->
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
        fastHttp.newCall(request).execute().use { resp ->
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
        fastHttp.newCall(request).execute().use { resp ->
            if (resp.isSuccessful || resp.code == 404) Unit else error("HTTP ${resp.code}")
        }
    }

    /** 关闭全部活跃连接（DELETE /connections）。 */
    fun closeAllConnections(): Result<Unit> = runCatching {
        val request = authed("${base()}/connections").delete().build()
        fastHttp.newCall(request).execute().use { resp ->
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
        fastHttp.newCall(request).execute().use { resp ->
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
        delayHttp.newCall(request).execute().use { resp ->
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
        fastHttp.newCall(request).execute().use { resp ->
            if (resp.isSuccessful) Unit else error("HTTP ${resp.code}")
        }
    }
}

private fun JsonObject.str(key: String): String =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()

private fun JsonObject.long(key: String): Long =
    runCatching { this[key]?.jsonPrimitive?.longOrNull }.getOrNull() ?: 0L
