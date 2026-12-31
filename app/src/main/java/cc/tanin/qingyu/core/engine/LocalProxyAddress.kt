package cc.tanin.qingyu.core.engine

/** 免 Root 本机代理的一条可复制地址。 */
data class LocalProxyAddress(
    /** mixed / http / socks */
    val kind: String,
    val host: String,
    val port: Int,
    val lan: Boolean = false,
) {
    val text: String get() = "$host:$port"

    val kindLabel: String
        get() = when (kind) {
            "http" -> "HTTP"
            "socks" -> "SOCKS5"
            else -> "HTTP / SOCKS5"
        }
}

data class LocalProxySnapshot(
    val split: Boolean,
    val addresses: List<LocalProxyAddress>,
) {
    /** 一键复制：本机地址在前，允许局域网时附带局域网地址。 */
    val copyText: String
        get() = addresses.joinToString("\n") { it.text }

    val primary: LocalProxyAddress get() = addresses.first()
}

/**
 * 免 Root 仪表盘展示的本机代理地址。
 *
 * 端口与 [MihomoEngine] 写入运行时配置的 [runtimePorts] 一致：
 * HTTP 与 SOCKS5 都有效且不同时拆成两个端口，否则是单个 mixed 端口。
 * 代理端口本身不会自动改号；若内核已在运行且 [MihomoRuntime.MIXED_PORT]
 * 与当前设置算出的 HTTP/mixed 端口不同，以内核本次实际写入的端口为准
 * （冷启动前 MIXED_PORT 仍是默认 7890，未连接时不用它）。
 */
fun localProxySnapshot(
    wifiHttpPort: Int,
    wifiSocks5Port: Int,
    allowLan: Boolean,
    lanIpv4: String?,
    connected: Boolean,
    runtimeMixedPort: Int,
): LocalProxySnapshot {
    val configured = runtimePorts(wifiHttpPort, wifiSocks5Port)
    val split = configured.httpPort != configured.socksPort
    val httpPort = if (connected && runtimeMixedPort in 1..65535) runtimeMixedPort else configured.httpPort
    val socksPort = if (split) configured.socksPort else httpPort
    val local = if (split) {
        listOf(
            LocalProxyAddress("http", "127.0.0.1", httpPort),
            LocalProxyAddress("socks", "127.0.0.1", socksPort),
        )
    } else {
        listOf(LocalProxyAddress("mixed", "127.0.0.1", httpPort))
    }
    val lanHost = lanIpv4?.trim()?.takeIf { allowLan && it.isNotEmpty() && it != "127.0.0.1" }
    val lan = if (lanHost == null) emptyList() else local.map { it.copy(host = lanHost, lan = true) }
    return LocalProxySnapshot(split = split, addresses = local + lan)
}
