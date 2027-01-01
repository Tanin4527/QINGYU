package cc.tanin.qingyu.core.mitm

import cc.tanin.qingyu.core.rewrite.MitmDecryptedHosts
import cc.tanin.qingyu.core.rewrite.HttpHeader
import cc.tanin.qingyu.core.rewrite.HttpRequestHead
import cc.tanin.qingyu.core.rewrite.RewriteEngine
import cc.tanin.qingyu.core.rewrite.RewriteOutcome
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * 轻羽 · HTTPS 解密（MITM）引擎（MITM-155）
 *
 * 显式 HTTP 代理形态（RES-152 推荐的 P1 入口）：只绑回环地址，客户端以
 * CONNECT 接入；仅当总开关开启 **且** 主机名命中用户白名单时才做 TLS 终止
 * （叶子证书由 [CertificateManager] 即时签发），其余一律透传隧道、零解密。
 * 解密后的请求交给 RW-154 的 [RewriteEngine]，使重写规则对 HTTPS 生效；
 * 上游一律经本机 mihomo 混合端口出网，分流仍由 mihomo 决定。
 *
 * 安全边界（与 RES-152 §6 一致）：
 * - **默认关闭**：[MitmConfig.enabled] 缺省 false，关闭时 [start] 不监听；
 * - 白名单为空 = 不解密任何主机；拒绝裸 `*` / `*.*`；`-host` 排除项优先；
 * - 监听只绑 `127.0.0.1`，不提供局域网开放代理；
 * - 上游 TLS 正常校验主机名，校验失败即断开，绝不忽略校验继续；
 * - 握手失败（如证书固定）的主机记入失败缓存，TTL 内直接透传；
 * - 不记录主机名 / 请求内容日志，只保留解密 / 透传计数供审计展示。
 *
 * 协议边界：解密侧 ALPN 只宣告 `http/1.1`；每条解密连接处理一个请求后
 * 关闭（`Connection: close`），不支持 HTTP/2 帧级重写与 WebSocket 帧改写。
 * 设置页开关、白名单编辑与数据面接线不在本单 filesTouched 内，由后续
 * 接线单把用户配置注入 [MitmConfig] 并在 VPN / 内核生命周期内启停本引擎。
 */

/**
 * MITM 配置。
 *
 * @param enabled 总开关，默认关闭
 * @param whitelist 主机名白名单：精确主机名或 `*.example.com` 通配，
 *   `-host` / `-*.example.com` 为排除项（优先于白名单）
 * @param listenPort 回环监听端口（0 = 系统分配，单测用）
 * @param upstreamHost 上游代理地址（本机 mihomo 混合端口）
 * @param upstreamPort 上游代理端口
 */
data class MitmConfig(
    val enabled: Boolean = false,
    val whitelist: List<String> = emptyList(),
    val listenPort: Int = DEFAULT_LISTEN_PORT,
    val upstreamHost: String = "127.0.0.1",
    val upstreamPort: Int = DEFAULT_UPSTREAM_PORT,
) {
    companion object {
        const val DEFAULT_LISTEN_PORT = 18080
        const val DEFAULT_UPSTREAM_PORT = 7890
    }
}

/** 单条连接的处置决定。 */
enum class MitmDecision {
    /** 不解密：透传隧道。 */
    PASS_THROUGH,

    /** 解密：TLS 终止后交给重写引擎。 */
    DECRYPT,
}

/** 主机名白名单匹配（纯函数，可单测）。 */
object HostWhitelist {

    /**
     * 规范化一条白名单条目：去空白、去尾点、小写；不合法返回 null。
     * 拒绝裸 `*` / `*.*`、带 scheme / 端口 / 路径的条目、空标签。
     */
    fun normalizePattern(raw: String): String? {
        var pattern = raw.trim().trimEnd('.').lowercase()
        if (pattern.isEmpty()) return null
        val excluded = pattern.startsWith("-")
        if (excluded) pattern = pattern.substring(1).trim()
        if (pattern.isEmpty() || pattern == "*" || pattern == "*.*") return null
        if (pattern.any { it.isWhitespace() || it == '/' || it == ':' || it == '@' }) return null
        val hostPart = if (pattern.startsWith("*.")) pattern.substring(2) else pattern
        if ('*' in hostPart) return null
        if (hostPart.isEmpty() || hostPart.startsWith(".") || hostPart.endsWith(".")) return null
        if (hostPart.split('.').any { it.isEmpty() }) return null
        if (!hostPart.all { it.isLetterOrDigit() || it == '-' || it == '.' }) return null
        // 通配必须落在至少两级域名上（*.com 这类过宽通配拒绝）。
        if (pattern.startsWith("*.") && hostPart.count { it == '.' } < 1) return null
        return if (excluded) "-$pattern" else pattern
    }

    /** 规范化整个白名单，丢弃不合法条目并去重。 */
    fun normalizeAll(patterns: List<String>): List<String> =
        patterns.mapNotNull { normalizePattern(it) }.distinct()

    /**
     * [host] 是否应解密：先看排除项（命中即不解密），再看白名单；
     * `*.example.com` 匹配任意层级子域名，不匹配裸 `example.com`。
     */
    fun shouldDecrypt(host: String, patterns: List<String>): Boolean {
        val normalizedHost = host.trim().trimEnd('.').lowercase()
        if (normalizedHost.isEmpty()) return false
        var whitelisted = false
        for (raw in patterns) {
            val pattern = normalizePattern(raw) ?: continue
            if (pattern.startsWith("-")) {
                if (matches(normalizedHost, pattern.substring(1))) return false
            } else if (matches(normalizedHost, pattern)) {
                whitelisted = true
            }
        }
        return whitelisted
    }

    private fun matches(host: String, pattern: String): Boolean =
        if (pattern.startsWith("*.")) {
            val suffix = pattern.substring(1) // ".example.com"
            host.length > suffix.length && host.endsWith(suffix)
        } else {
            host == pattern
        }
}

/**
 * 解密失败缓存：握手失败（证书固定 / 客户端不信任 CA）的主机在 TTL 内
 * 直接透传，避免每次连接都让应用报错。时钟可注入便于单测。
 */
class DecryptFailureCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val failures = HashMap<String, Long>()

    @Synchronized
    fun recordFailure(host: String) {
        failures[host.lowercase()] = clockMs()
    }

    @Synchronized
    fun isSuppressed(host: String): Boolean {
        val at = failures[host.lowercase()] ?: return false
        if (clockMs() - at >= ttlMs) {
            failures.remove(host.lowercase())
            return false
        }
        return true
    }

    @Synchronized
    fun clear() = failures.clear()

    companion object {
        const val DEFAULT_TTL_MS = 60L * 60 * 1000
    }
}

/** 上游连接器：返回一条已连到目标 [host]:[port] 的明文套接字（隧道）。 */
fun interface UpstreamConnector {
    @Throws(IOException::class)
    fun connect(host: String, port: Int): Socket
}

/**
 * 经本机 HTTP 代理（mihomo 混合端口）CONNECT 出网的上游连接器。
 * 分流 / 节点选择仍由 mihomo 决定，MITM 层不做分流决策。
 */
class HttpProxyUpstreamConnector(
    private val proxyHost: String = "127.0.0.1",
    private val proxyPort: Int = MitmConfig.DEFAULT_UPSTREAM_PORT,
    private val timeoutMs: Int = 15_000,
) : UpstreamConnector {

    override fun connect(host: String, port: Int): Socket {
        val socket = Socket()
        socket.connect(java.net.InetSocketAddress(proxyHost, proxyPort), timeoutMs)
        socket.soTimeout = timeoutMs
        try {
            val out = socket.getOutputStream()
            out.write(
                ("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n" +
                    "Proxy-Connection: keep-alive\r\n\r\n").toByteArray(Charsets.US_ASCII),
            )
            out.flush()
            val statusLine = readHead(socket.getInputStream()).lineSequence().firstOrNull().orEmpty()
            if (!statusLine.contains(" 200")) {
                throw IOException("upstream proxy CONNECT failed: $statusLine")
            }
            socket.soTimeout = 0
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }
}

/**
 * MITM 代理引擎。线程模型：一个 accept 线程 + 每连接一个工作线程（守护线程池）。
 *
 * @param config 总开关与白名单（默认关闭）
 * @param certificateManager CA 与叶子签发
 * @param rewriteEngine 解密后请求的重写引擎；null 表示只解密不重写
 * @param upstream 上游连接器，缺省经 [MitmConfig] 的本机代理端口出网
 * @param upstreamSocketFactory 上游 TLS 套接字工厂（单测可注入信任测试 CA 的工厂）
 */
class MitmEngine(
    private val config: MitmConfig = MitmConfig(),
    private val certificateManager: CertificateManager = CertificateManager(),
    private val rewriteEngine: RewriteEngine? = null,
    private val upstream: UpstreamConnector =
        HttpProxyUpstreamConnector(config.upstreamHost, config.upstreamPort),
    private val upstreamSocketFactory: SSLSocketFactory =
        SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val failureCache: DecryptFailureCache = DecryptFailureCache(),
) : Closeable {

    /** 已解密连接数（审计展示用，不含主机名）。 */
    val decryptedCount = AtomicLong(0)

    /** 已透传连接数。 */
    val passthroughCount = AtomicLong(0)

    private val whitelist: List<String> = HostWhitelist.normalizeAll(config.whitelist)

    /**
     * 生效的重写引擎：保留调用方的规则与开关，把本引擎的白名单注入为
     * [MitmDecryptedHosts]——MITM-156 起 [RewriteEngine] 只处理白名单
     * 解密主机的 https 请求，与本引擎的解密范围严格一致。
     */
    private val effectiveRewriteEngine: RewriteEngine? = rewriteEngine?.let { engine ->
        RewriteEngine(
            rules = engine.rules,
            enabled = engine.enabled,
            httpLayerRules = engine.httpLayerRules,
            decryptedHosts = MitmDecryptedHosts(whitelist),
        )
    }

    private val leafCache = object : LinkedHashMap<String, LeafMaterial>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LeafMaterial>?): Boolean =
            size > MAX_LEAF_CACHE
    }

    @Volatile
    private var serverSocket: ServerSocket? = null

    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "qingyu-mitm").apply { isDaemon = true }
    }

    /** 实际监听端口（未启动为 -1）。 */
    val boundPort: Int get() = serverSocket?.localPort ?: -1

    val isRunning: Boolean get() = serverSocket?.isClosed == false

    /**
     * 判定一条连接是否解密：开关关闭、白名单未命中、或主机在失败
     * 缓存 TTL 内，一律透传。
     */
    fun decide(host: String): MitmDecision {
        if (!config.enabled) return MitmDecision.PASS_THROUGH
        if (!HostWhitelist.shouldDecrypt(host, whitelist)) return MitmDecision.PASS_THROUGH
        if (failureCache.isSuppressed(host)) return MitmDecision.PASS_THROUGH
        return MitmDecision.DECRYPT
    }

    /**
     * 启动回环监听。开关关闭时不监听并返回 false（默认关闭的硬保证）；
     * 已在运行时返回 true。
     */
    @Synchronized
    fun start(): Boolean {
        if (!config.enabled) return false
        if (isRunning) return true
        val socket = ServerSocket(config.listenPort, BACKLOG, InetAddress.getLoopbackAddress())
        serverSocket = socket
        executor.execute {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                executor.execute { handleClient(client) }
            }
        }
        return true
    }

    /** 停止监听并清空叶子缓存（一键关闭后旧叶子不再复用）。 */
    @Synchronized
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        synchronized(leafCache) { leafCache.clear() }
    }

    override fun close() {
        stop()
        executor.shutdownNow()
    }

    // ------------------------------------------------------------ 连接处理

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = IO_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            val head = readHead(input)
            if (head.isEmpty()) {
                client.close()
                return
            }
            val lines = head.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val parts = requestLine.split(' ')
            if (parts.size < 3) {
                writeSimpleResponse(client.getOutputStream(), 400, "Bad Request")
                client.close()
                return
            }
            val method = parts[0].uppercase()
            val target = parts[1]
            val headers = parseHeaders(lines.drop(1))
            if (method == "CONNECT") {
                handleConnect(client, input, target)
            } else {
                handlePlainHttp(client, input, method, target, headers)
            }
        } catch (e: Exception) {
            runCatching { client.close() }
        }
    }

    private fun handleConnect(client: Socket, input: InputStream, target: String) {
        val hostPort = parseHostPort(target, defaultPort = 443)
        if (hostPort == null) {
            writeSimpleResponse(client.getOutputStream(), 400, "Bad Request")
            client.close()
            return
        }
        val (host, port) = hostPort
        if (decide(host) != MitmDecision.DECRYPT) {
            tunnel(client, input, host, port)
            return
        }
        // 解密路径：先应答 CONNECT，再在同一套接字上做 TLS 终止。
        val out = client.getOutputStream()
        out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
        val tlsSocket = try {
            wrapServerTls(client, host)
        } catch (e: Exception) {
            // 证书固定 / 不信任 CA：记入失败缓存，后续连接直接透传。
            failureCache.recordFailure(host)
            runCatching { client.close() }
            return
        }
        decryptedCount.incrementAndGet()
        tlsSocket.use { socket ->
            socket.soTimeout = IO_TIMEOUT_MS
            serveDecrypted(socket, host, port)
        }
    }

    /** 透传隧道：上游 CONNECT 后双向拷贝字节，不解密、不重写。 */
    private fun tunnel(client: Socket, clientInput: InputStream, host: String, port: Int) {
        val upstreamSocket = try {
            upstream.connect(host, port)
        } catch (e: Exception) {
            writeSimpleResponse(client.getOutputStream(), 502, "Bad Gateway")
            client.close()
            return
        }
        passthroughCount.incrementAndGet()
        val out = client.getOutputStream()
        out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
        client.soTimeout = 0
        upstreamSocket.soTimeout = 0
        val upstreamToClient = Thread {
            runCatching { copyStream(upstreamSocket.getInputStream(), out) }
            runCatching { client.close() }
            runCatching { upstreamSocket.close() }
        }.apply { isDaemon = true }
        upstreamToClient.start()
        runCatching { copyStream(clientInput, upstreamSocket.getOutputStream()) }
        runCatching { upstreamSocket.close() }
        runCatching { client.close() }
    }

    /** 明文 HTTP 绝对 URI 请求：经重写引擎后以绝对 URI 形式交上游代理。 */
    private fun handlePlainHttp(
        client: Socket,
        input: InputStream,
        method: String,
        target: String,
        headers: List<HttpHeader>,
    ) {
        val body = readBody(input, headers)
        val request = HttpRequestHead(method, target, headers)
        when (val outcome = effectiveRewriteEngine?.process(request) ?: RewriteOutcome.PassThrough(request)) {
            is RewriteOutcome.LocalResponse -> {
                writeLocalResponse(client.getOutputStream(), outcome)
                client.close()
            }
            is RewriteOutcome.PassThrough -> forwardPlain(client, outcome.request, body)
            is RewriteOutcome.Forward -> forwardPlain(client, outcome.request, body)
            // USER-AGENT / URL-REGEX 命中非 reject 策略：本层暂按默认上游
            // 转发，策略选路（DIRECT / 策略组）由后续接线单实现。
            is RewriteOutcome.PolicyDecision -> forwardPlain(client, outcome.request, body)
        }
    }

    private fun forwardPlain(client: Socket, request: HttpRequestHead, body: ByteArray) {
        val uri = runCatching { URI(request.url) }.getOrNull()
        if (uri == null || uri.host == null) {
            writeSimpleResponse(client.getOutputStream(), 400, "Bad Request")
            client.close()
            return
        }
        // 明文请求直接交给上游代理（绝对 URI 形式），不建 CONNECT 隧道。
        val upstreamSocket = try {
            Socket().apply {
                connect(
                    java.net.InetSocketAddress(config.upstreamHost, config.upstreamPort),
                    IO_TIMEOUT_MS,
                )
                soTimeout = IO_TIMEOUT_MS
            }
        } catch (e: Exception) {
            writeSimpleResponse(client.getOutputStream(), 502, "Bad Gateway")
            client.close()
            return
        }
        upstreamSocket.use { socket ->
            val out = socket.getOutputStream()
            writeRequestHead(out, request.method, request.url, request.headers, body.size)
            out.write(body)
            out.flush()
            relayResponse(socket.getInputStream(), client.getOutputStream())
        }
        client.close()
    }

    /** 解密后处理一个 HTTP 请求：重写 → 本地应答或上游 TLS 转发。 */
    private fun serveDecrypted(socket: SSLSocket, connectHost: String, connectPort: Int) {
        val input = BufferedInputStream(socket.getInputStream())
        val head = readHead(input)
        if (head.isEmpty()) return
        val lines = head.split("\r\n")
        val parts = lines.firstOrNull().orEmpty().split(' ')
        if (parts.size < 3) {
            writeSimpleResponse(socket.getOutputStream(), 400, "Bad Request")
            return
        }
        val method = parts[0].uppercase()
        val path = parts[1]
        val headers = parseHeaders(lines.drop(1))
        val body = readBody(input, headers)
        val hostHeader = headers.firstOrNull { it.name.equals("Host", ignoreCase = true) }?.value
        val authority = hostHeader?.takeIf { it.isNotBlank() } ?: authorityOf(connectHost, connectPort)
        val httpsUrl = "https://$authority$path"
        val engineRequest = HttpRequestHead(method, httpsUrl, headers)
        val outcome = effectiveRewriteEngine?.process(engineRequest)
            ?: RewriteOutcome.PassThrough(engineRequest)
        when (outcome) {
            is RewriteOutcome.LocalResponse ->
                writeLocalResponse(socket.getOutputStream(), outcome)
            is RewriteOutcome.PassThrough ->
                forwardDecrypted(socket, method, httpsUrl, headers, body)
            is RewriteOutcome.Forward ->
                forwardDecrypted(socket, method, outcome.request.url, outcome.request.headers, body)
            is RewriteOutcome.PolicyDecision ->
                forwardDecrypted(socket, method, outcome.request.url, outcome.request.headers, body)
        }
    }

    /** 把解密请求经上游隧道 + TLS 转发到目标，响应原样回写客户端。 */
    private fun forwardDecrypted(
        client: SSLSocket,
        method: String,
        url: String,
        headers: List<HttpHeader>,
        body: ByteArray,
    ) {
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host
        if (uri == null || host == null) {
            writeSimpleResponse(client.getOutputStream(), 400, "Bad Request")
            return
        }
        val isHttps = uri.scheme.equals("https", ignoreCase = true)
        val port = if (uri.port > 0) uri.port else if (isHttps) 443 else 80
        val tunnelSocket = try {
            upstream.connect(host, port)
        } catch (e: Exception) {
            writeSimpleResponse(client.getOutputStream(), 502, "Bad Gateway")
            return
        }
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            uri.rawQuery?.let { append('?').append(it) }
        }
        if (!isHttps) {
            tunnelSocket.use { socket ->
                socket.soTimeout = IO_TIMEOUT_MS
                val out = socket.getOutputStream()
                writeRequestHead(out, method, path, headers, body.size)
                out.write(body)
                out.flush()
                relayResponse(socket.getInputStream(), client.getOutputStream())
            }
            return
        }
        val upstreamTls = try {
            wrapClientTls(tunnelSocket, host, port)
        } catch (e: Exception) {
            // 上游证书校验失败即断开，绝不忽略校验继续。
            runCatching { tunnelSocket.close() }
            writeSimpleResponse(client.getOutputStream(), 502, "Bad Gateway")
            return
        }
        upstreamTls.use { socket ->
            socket.soTimeout = IO_TIMEOUT_MS
            val out = socket.getOutputStream()
            writeRequestHead(out, method, path, headers, body.size)
            out.write(body)
            out.flush()
            relayResponse(socket.getInputStream(), client.getOutputStream())
        }
    }

    // ------------------------------------------------------------ TLS 包装

    private fun leafFor(host: String): LeafMaterial = synchronized(leafCache) {
        leafCache.getOrPut(host.lowercase()) { certificateManager.issueLeaf(host) }
    }

    private fun wrapServerTls(socket: Socket, host: String): SSLSocket {
        val leaf = leafFor(host)
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf(LeafKeyManager(leaf)), null, null)
        val tls = context.socketFactory.createSocket(
            socket,
            socket.inetAddress?.hostAddress,
            socket.port,
            true,
        ) as SSLSocket
        tls.useClientMode = false
        // 只宣告 http/1.1，迫使客户端降级（h2 帧级重写不在本单范围）。
        setAlpnProtocols(tls, listOf("http/1.1"))
        tls.soTimeout = IO_TIMEOUT_MS
        tls.startHandshake()
        return tls
    }

    private fun wrapClientTls(socket: Socket, host: String, port: Int): SSLSocket {
        val tls = upstreamSocketFactory.createSocket(socket, host, port, true) as SSLSocket
        tls.useClientMode = true
        val params: SSLParameters = tls.sslParameters
        params.endpointIdentificationAlgorithm = "HTTPS"
        tls.sslParameters = params
        setAlpnProtocols(tls, listOf("http/1.1"))
        tls.soTimeout = IO_TIMEOUT_MS
        tls.startHandshake()
        return tls
    }

    /** ALPN 设置走反射：SSLParameters.setApplicationProtocols 在 API 29+ 才有。 */
    private fun setAlpnProtocols(socket: SSLSocket, protocols: List<String>) {
        runCatching {
            val params = socket.sslParameters
            val method = params.javaClass.getMethod(
                "setApplicationProtocols",
                Array<String>::class.java,
            )
            method.invoke(params, protocols.toTypedArray())
            socket.sslParameters = params
        }
    }

    private class LeafKeyManager(private val leaf: LeafMaterial) : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<Principal>?): Array<String> =
            arrayOf(ALIAS)

        override fun chooseClientAlias(
            keyType: Array<String>?,
            issuers: Array<Principal>?,
            socket: Socket?,
        ): String = ALIAS

        override fun getServerAliases(keyType: String?, issuers: Array<Principal>?): Array<String> =
            arrayOf(ALIAS)

        override fun chooseServerAlias(
            keyType: String?,
            issuers: Array<Principal>?,
            socket: Socket?,
        ): String = ALIAS

        override fun chooseEngineClientAlias(
            keyType: Array<String>?,
            issuers: Array<Principal>?,
            engine: SSLEngine?,
        ): String = ALIAS

        override fun chooseEngineServerAlias(
            keyType: String?,
            issuers: Array<Principal>?,
            engine: SSLEngine?,
        ): String = ALIAS

        override fun getCertificateChain(alias: String?): Array<X509Certificate> =
            leaf.chain.toTypedArray()

        override fun getPrivateKey(alias: String?): PrivateKey = leaf.privateKey

        companion object {
            private const val ALIAS = "qingyu-mitm-leaf"
        }
    }

    companion object {
        private const val BACKLOG = 64
        private const val IO_TIMEOUT_MS = 30_000
        private const val MAX_LEAF_CACHE = 256
        private const val MAX_BODY_BYTES = 32 * 1024 * 1024

        internal fun parseHostPort(target: String, defaultPort: Int): Pair<String, Int>? {
            val trimmed = target.trim()
            if (trimmed.isEmpty()) return null
            // IPv6 字面量 [::1]:443
            if (trimmed.startsWith("[")) {
                val close = trimmed.indexOf(']')
                if (close <= 0) return null
                val host = trimmed.substring(1, close)
                val rest = trimmed.substring(close + 1)
                val port = if (rest.startsWith(":")) {
                    rest.substring(1).toIntOrNull() ?: return null
                } else {
                    defaultPort
                }
                return host to port
            }
            val colon = trimmed.lastIndexOf(':')
            return if (colon > 0) {
                val port = trimmed.substring(colon + 1).toIntOrNull() ?: return null
                trimmed.substring(0, colon) to port
            } else {
                trimmed to defaultPort
            }
        }

        private fun authorityOf(host: String, port: Int): String =
            if (port == 443) host else "$host:$port"

        private fun parseHeaders(lines: List<String>): List<HttpHeader> =
            lines.mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon <= 0) {
                    null
                } else {
                    HttpHeader(line.substring(0, colon).trim(), line.substring(colon + 1).trim())
                }
            }

        private fun writeRequestHead(
            out: OutputStream,
            method: String,
            target: String,
            headers: List<HttpHeader>,
            bodySize: Int,
        ) {
            val sb = StringBuilder()
            sb.append(method).append(' ').append(target).append(" HTTP/1.1\r\n")
            var hasContentLength = false
            for (header in headers) {
                val name = header.name.lowercase()
                // 逐跳头与长度头由本层重写，避免分块 / 长度不一致。
                if (name in HOP_BY_HOP_HEADERS) continue
                if (name == "content-length") {
                    hasContentLength = true
                    continue
                }
                sb.append(header.name).append(": ").append(header.value).append("\r\n")
            }
            if (bodySize > 0 || hasContentLength) {
                sb.append("Content-Length: ").append(bodySize).append("\r\n")
            }
            sb.append("Connection: close\r\n\r\n")
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        }

        private val HOP_BY_HOP_HEADERS = setOf(
            "connection",
            "proxy-connection",
            "keep-alive",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
            "proxy-authorization",
        )

        private fun writeLocalResponse(out: OutputStream, response: RewriteOutcome.LocalResponse) {
            val sb = StringBuilder()
            sb.append("HTTP/1.1 ").append(response.status).append(' ')
                .append(reasonPhrase(response.status)).append("\r\n")
            for (header in response.headers) {
                sb.append(header.name).append(": ").append(header.value).append("\r\n")
            }
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
            out.write(response.body)
            out.flush()
        }

        private fun writeSimpleResponse(out: OutputStream, status: Int, reason: String) {
            runCatching {
                out.write(
                    "HTTP/1.1 $status $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII),
                )
                out.flush()
            }
        }

        private fun reasonPhrase(status: Int): String = when (status) {
            200 -> "OK"
            302 -> "Found"
            307 -> "Temporary Redirect"
            400 -> "Bad Request"
            404 -> "Not Found"
            502 -> "Bad Gateway"
            else -> "Response"
        }

        private fun relayResponse(input: InputStream, out: OutputStream) {
            copyStream(input, out)
            runCatching { out.flush() }
        }

        private fun copyStream(input: InputStream, out: OutputStream) {
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                out.flush()
            }
        }

        /** 按 Content-Length / chunked 读取请求体（上限 [MAX_BODY_BYTES]）。 */
        private fun readBody(input: InputStream, headers: List<HttpHeader>): ByteArray {
            val transferEncoding = headers.firstOrNull {
                it.name.equals("Transfer-Encoding", ignoreCase = true)
            }?.value?.lowercase().orEmpty()
            if ("chunked" in transferEncoding) return readChunkedBody(input)
            val length = headers.firstOrNull {
                it.name.equals("Content-Length", ignoreCase = true)
            }?.value?.toIntOrNull() ?: 0
            if (length <= 0) return ByteArray(0)
            require(length <= MAX_BODY_BYTES) { "request body too large" }
            val body = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = input.read(body, offset, length - offset)
                if (read < 0) break
                offset += read
            }
            return if (offset == length) body else body.copyOf(offset)
        }

        private fun readChunkedBody(input: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            val lineBuffer = StringBuilder()
            while (true) {
                lineBuffer.setLength(0)
                var prev = -1
                while (true) {
                    val b = input.read()
                    if (b < 0) return out.toByteArray()
                    if (prev == '\r'.code && b == '\n'.code) break
                    if (b != '\r'.code) lineBuffer.append(b.toChar())
                    prev = b
                }
                val size = lineBuffer.toString().trim().substringBefore(';')
                    .toIntOrNull(16) ?: return out.toByteArray()
                if (size == 0) {
                    // 读掉 trailer：逐行读到空行（含无 trailer 时的单个空行）。
                    while (true) {
                        val line = readAsciiLine(input) ?: break
                        if (line.isEmpty()) break
                    }
                    return out.toByteArray()
                }
                require(out.size() + size <= MAX_BODY_BYTES) { "request body too large" }
                var remaining = size
                val buffer = ByteArray(8192)
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                    if (read < 0) return out.toByteArray()
                    out.write(buffer, 0, read)
                    remaining -= read
                }
                // chunk 尾随 CRLF
                input.read()
                input.read()
            }
        }
    }
}

/** 读取一行 ASCII（以 CRLF 或 LF 结尾，不含行尾）；EOF 且无数据返回 null。 */
internal fun readAsciiLine(input: InputStream): String? {
    val sb = StringBuilder()
    var any = false
    while (true) {
        val b = input.read()
        if (b < 0) return if (any) sb.toString() else null
        any = true
        if (b == '\n'.code) break
        if (b != '\r'.code) sb.append(b.toChar())
        if (sb.length > 8192) break
    }
    return sb.toString()
}

/** 读取 HTTP 头部块（到 \r\n\r\n 为止），返回不含结尾空行的文本。 */
internal fun readHead(input: InputStream): String {
    val out = ByteArrayOutputStream()
    var matched = 0
    val terminator = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
    while (out.size() < 64 * 1024) {
        val b = input.read()
        if (b < 0) break
        out.write(b)
        matched = if (b.toByte() == terminator[matched]) {
            matched + 1
        } else if (b.toByte() == terminator[0]) {
            1
        } else {
            0
        }
        if (matched == terminator.size) break
    }
    val text = out.toString(Charsets.US_ASCII.name())
    return text.removeSuffix("\r\n\r\n").removeSuffix("\r\n")
}
