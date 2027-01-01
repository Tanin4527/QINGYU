package cc.tanin.qingyu.core.adapter.importer

import cc.tanin.qingyu.core.adapter.ConfigImporter
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.ImportResult
import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.ValidationIssue
import cc.tanin.qingyu.core.adapter.ValidationResult
import cc.tanin.qingyu.core.adapter.ValidationSeverity
import cc.tanin.qingyu.core.model.DnsEnhancedMode
import cc.tanin.qingyu.core.model.DnsSpec
import cc.tanin.qingyu.core.model.GeneralSettings
import cc.tanin.qingyu.core.model.ListenerSpec
import cc.tanin.qingyu.core.model.ListenerType
import cc.tanin.qingyu.core.model.LogLevel
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSpec
import cc.tanin.qingyu.core.model.TlsSpec
import cc.tanin.qingyu.core.model.TransportSpec
import cc.tanin.qingyu.core.model.TunSpec
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 轻羽 · sing-box JSON 导入器（IMP-126，基于 M0 契约）
 *
 * 识别含 `outbounds` / `route` 的 sing-box JSON 配置，解析主流出站
 * 节点（shadowsocks / vmess / vless / trojan / hysteria2 / tuic，另含
 * socks / http / 旧式 wireguard 出站）、selector / urltest 策略组、
 * 基础路由规则（domain / domain_suffix / domain_keyword / ip_cidr 等）
 * 与 DNS / 入站，映射到 IR [QingyuConfig]，再由 MihomoAdapter 渲染为
 * 标准 Mihomo YAML。本单不改 FormatSniffer，接线由主线合并后统一做；
 * [sniff] 静态方法供后续接线复用。
 *
 * 零静默丢弃：不支持的协议保留为 [ProxySpec.Unknown] 并记
 * UNSUPPORTED；endpoints / services 记 UNSUPPORTED；无法映射的字段、
 * 规则条件与顶层段逐项记入 [LossReport]（只写字段名，不写凭据值）。
 * 节点 / 策略组共用 Mihomo 命名空间，重名自动加后缀去重，引用按
 * 首个同名 tag 解析。纯 Kotlin、零 android.* 依赖，内置 JSON 子集
 * 解析器（与 ClashYamlImporter 的 MiniYamlParser 同风格）；失败经
 * [ValidationResult] 返回，不抛异常跨越契约边界。
 */
class SingBoxImporter : ConfigImporter {

    override val sourceFormat: String = "sing-box-json"

    override fun canImport(input: String, hint: String): Boolean {
        if (input.isBlank()) return false
        val h = hint.lowercase(Locale.US)
        if (h.contains("sing-box") || h.contains("singbox")) return true
        return sniff(input)
    }

    override fun importConfig(input: String, options: ImportOptions): ImportResult {
        if (input.isBlank()) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error("config.empty", "输入为空，无法导入"),
                sourceFormat = sourceFormat,
            )
        }
        val root = try {
            MiniJsonParser().parse(input)
        } catch (e: MiniJsonException) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error("sing-box.parse", "JSON 解析失败：${e.message}"),
                sourceFormat = sourceFormat,
            )
        }
        val map = root as? Map<*, *>
            ?: return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    "sing-box.unrecognized", "顶层不是 JSON object，不像 sing-box 配置",
                ),
                sourceFormat = sourceFormat,
            )
        @Suppress("UNCHECKED_CAST")
        val top = map as Map<String, Any?>
        if ("outbounds" !in top && "route" !in top) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    "sing-box.unrecognized",
                    "未找到 outbounds / route 等 sing-box 顶层键",
                ),
                sourceFormat = sourceFormat,
            )
        }
        return SingBoxImport(top, options, sourceFormat).run()
    }

    companion object {
        private val STRONG_KEY = Regex("\"(outbounds|route)\"\\s*:")
        private val WEAK_KEYS = listOf(
            Regex("\"inbounds\"\\s*:"), Regex("\"dns\"\\s*:"),
            Regex("\"experimental\"\\s*:"),
        )

        /**
         * 轻量嗅探：JSON object 且含 outbounds / route 强键，
         * 或 inbounds + dns / experimental 弱键组合。不做完整解析，
         * 供 FormatSniffer 后续接线时复用同一判定口径。
         */
        fun sniff(text: String): Boolean {
            val t = text.trimStart('\uFEFF').trim()
            if (!t.startsWith("{")) return false
            if (STRONG_KEY.containsMatchIn(t)) return true
            return WEAK_KEYS.count { it.containsMatchIn(t) } >= 2
        }
    }
}

/** 一次 sing-box 导入的全部中间状态，避免把 losses 等参数层层透传。 */
private class SingBoxImport(
    private val top: Map<String, Any?>,
    private val options: ImportOptions,
    private val sourceFormat: String,
) {
    private val losses = mutableListOf<LossItem>()
    private val issues = mutableListOf<ValidationIssue>()

    /** tag -> IR 中的名字（节点 / 策略组 / 内置策略），首个同名 tag 胜出。 */
    private val nameByTag = LinkedHashMap<String, String>()

    /** 已占用名字（Mihomo 节点与策略组共用命名空间，内置策略名预留）。 */
    private val usedNames = BUILTIN_POLICIES.toMutableSet()

    /** 因无效 / 成员为空被丢弃的 IR 名字，引用到它们时一并清理。 */
    private val droppedNames = mutableSetOf<String>()

    private val proxies = mutableListOf<ProxySpec>()
    private val groups = mutableListOf<ProxyGroupSpec>()
    private val listeners = mutableListOf<ListenerSpec>()
    private val listenerNameByTag = LinkedHashMap<String, String>()
    private var tun = TunSpec()
    private var dns = DnsSpec()
    private val rules = mutableListOf<RuleSpec>()

    private var logLevel = LogLevel.INFO
    private var externalController = ""
    private var routingModeName = ""

    private enum class Kind { PROXY, GROUP, BUILTIN, DNS_OUTBOUND }

    private data class Entry(
        val map: Map<String, Any?>,
        val type: String,
        val tag: String,
        val name: String,
        val kind: Kind,
    )

    private val entries = mutableListOf<Entry>()

    fun run(): ImportResult {
        scanOutbounds()
        parseInbounds()
        parseDns()
        buildOutbounds()
        parseRoute()
        parseLogAndExperimental()
        parseUnsupportedSections()

        if (proxies.isEmpty() && groups.isEmpty() && rules.isEmpty()) {
            issues += ValidationIssue(
                ValidationSeverity.WARNING, "config.empty-content",
                "配置不含可用节点 / 策略组 / 规则",
            )
        }
        val lossReport = LossReport(losses)
        if (options.strict && !lossReport.isEmpty) {
            issues += ValidationIssue(
                ValidationSeverity.ERROR, "import.strict-loss",
                "严格模式：存在 ${losses.size} 条无法无损导入的内容",
            )
        }
        val config = QingyuConfig(
            metadata = cc.tanin.qingyu.core.model.ConfigMetadata(
                name = options.sourceName,
                sourceFormat = sourceFormat,
            ),
            general = GeneralSettings(
                mode = when (routingModeName.lowercase(Locale.US)) {
                    "global" -> cc.tanin.qingyu.core.model.RoutingMode.GLOBAL
                    "direct" -> cc.tanin.qingyu.core.model.RoutingMode.DIRECT
                    else -> cc.tanin.qingyu.core.model.RoutingMode.RULE
                },
                logLevel = logLevel,
                ipv6 = dns.ipv6,
                externalController = externalController,
            ),
            listeners = listeners,
            tun = tun,
            dns = dns,
            proxies = proxies,
            proxyGroups = groups,
            rules = rules,
        )
        return ImportResult(
            config = config,
            lossReport = lossReport,
            validation = ValidationResult(issues),
            sourceFormat = sourceFormat,
        )
    }

    private fun loss(
        severity: LossSeverity,
        code: String,
        sourceItem: String,
        reason: String,
        fallback: String = "",
    ) {
        losses += LossItem(severity, code, sourceItem, reason, fallback)
    }

    // ------------------------------------------------------------ outbounds 第一遍：命名

    private fun scanOutbounds() {
        val list = top["outbounds"].jList()
        if (top.containsKey("outbounds") && list.isEmpty() && top["outbounds"] != null) {
            // outbounds 存在但不是数组 / 为空数组：继续导入其余段并提醒。
            if (top["outbounds"] !is List<*>) {
                loss(
                    LossSeverity.DROPPED, "sing-box.outbounds",
                    "outbounds", "outbounds 不是数组，已忽略",
                )
            }
        }
        list.forEachIndexed { index, item ->
            val m = item.jMap()
            if (m.isEmpty()) {
                loss(
                    LossSeverity.DROPPED, "sing-box.outbound-invalid",
                    "outbounds[$index]", "出站条目不是 object，已跳过",
                )
                return@forEachIndexed
            }
            val type = m.jStr("type").trim().lowercase(Locale.US)
            val tag = m.jStr("tag").trim()
            when (type) {
                "direct", "block", "reject" -> {
                    val policy = if (type == "direct") "DIRECT" else "REJECT"
                    if (tag.isNotBlank()) nameByTag.putIfAbsent(tag, policy)
                    if (tag.isNotBlank() && tag != type && tag != policy) {
                        loss(
                            LossSeverity.INFO, "sing-box.builtin-outbound",
                            "$tag ($type)", "内置出站 $tag 映射为 Mihomo 内置策略 $policy",
                            fallback = policy,
                        )
                    } else if (type == "block") {
                        loss(
                            LossSeverity.INFO, "sing-box.builtin-outbound",
                            tag.ifBlank { type }, "block 出站映射为 Mihomo 内置策略 REJECT",
                            fallback = "REJECT",
                        )
                    }
                    entries += Entry(m, type, tag, policy, Kind.BUILTIN)
                }
                "dns" -> {
                    // 旧式 dns 出站：DNS 劫持语义，IR 无对应策略，引用到它时丢弃。
                    if (tag.isNotBlank()) {
                        loss(
                            LossSeverity.DROPPED, "sing-box.dns-outbound",
                            tag, "旧式 dns 出站无 Mihomo 策略对应，引用它的规则将被丢弃",
                        )
                    }
                    entries += Entry(m, type, tag, "", Kind.DNS_OUTBOUND)
                }
                "selector", "urltest" -> {
                    val name = claimName(tag.ifBlank { "sing-box-$type-${index + 1}" }, type)
                    if (tag.isNotBlank()) nameByTag.putIfAbsent(tag, name)
                    entries += Entry(m, type, tag, name, Kind.GROUP)
                }
                else -> {
                    val name = claimName(tag.ifBlank { "sing-box-${type.ifBlank { "proxy" }}-${index + 1}" }, type)
                    if (tag.isNotBlank()) nameByTag.putIfAbsent(tag, name)
                    if (type in KNOWN_PROXY_TYPES && !isUsableProxy(m, type)) {
                        droppedNames += name
                        loss(
                            LossSeverity.DROPPED, "sing-box.outbound-invalid",
                            "$name ($type)",
                            "节点缺少有效 server / server_port，已丢弃，引用它的组与规则一并清理",
                        )
                    }
                    entries += Entry(m, type, tag, name, Kind.PROXY)
                }
            }
        }
    }

    private fun isUsableProxy(m: Map<String, Any?>, type: String): Boolean {
        if (m.jStr("server").isBlank()) return false
        return effectivePort(m, type) in 1..65535
    }

    /** hysteria2 只有 server_ports 时取首个端口作为 Mihomo 的 port。 */
    private fun effectivePort(m: Map<String, Any?>, type: String): Int {
        val port = m.jInt("server_port")
        if (port in 1..65535) return port
        if (type == "hysteria2") {
            val first = m["server_ports"].jStrList().firstOrNull().orEmpty()
            return first.substringBefore(':').trim().toIntOrNull() ?: 0
        }
        return port
    }

    private fun claimName(base: String, type: String): String {
        if (usedNames.add(base)) return base
        var i = 2
        while (!usedNames.add("$base #$i")) i++
        val renamed = "$base #$i"
        loss(
            LossSeverity.INFO, "sing-box.duplicate-name",
            "$base ($type)",
            "节点 / 策略组名与已有条目或 Mihomo 内置策略重名，已改名为 $renamed（引用按首个同名 tag 解析）",
            fallback = renamed,
        )
        return renamed
    }

    /** tag -> IR 名字；未知 tag 或目标已被丢弃时返回 null。 */
    private fun resolveRef(tag: String): String? {
        val name = nameByTag[tag.trim()] ?: return null
        return if (name in droppedNames) null else name
    }

    // ------------------------------------------------------------ outbounds 第二遍：构建

    private fun buildOutbounds() {
        for (entry in entries) {
            when (entry.kind) {
                Kind.BUILTIN, Kind.DNS_OUTBOUND -> Unit
                Kind.GROUP -> buildGroup(entry)
                Kind.PROXY -> if (entry.name !in droppedNames) buildProxy(entry)
            }
        }
    }

    private fun buildGroup(entry: Entry) {
        val m = entry.map
        val members = mutableListOf<String>()
        for (memberTag in m["outbounds"].jStrList()) {
            val resolved = resolveRef(memberTag)
            if (resolved == null) {
                loss(
                    LossSeverity.DROPPED, "sing-box.group-member",
                    "${entry.name} -> $memberTag",
                    "策略组成员不存在或已被丢弃，从策略组中移除",
                )
            } else if (resolved !in members) {
                members += resolved
            }
        }
        if (members.isEmpty()) {
            droppedNames += entry.name
            loss(
                LossSeverity.DROPPED, "sing-box.group-empty",
                entry.name, "策略组没有可用成员，已丢弃，引用它的规则一并清理",
            )
            return
        }
        val known = mutableSetOf("type", "tag", "outbounds")
        val group = if (entry.type == "selector") {
            known += "default"
            val defaultTag = m.jStr("default").trim()
            if (defaultTag.isNotBlank()) {
                val resolved = resolveRef(defaultTag)
                if (resolved != null && resolved in members) {
                    // Mihomo select 组以首个成员为默认，借此保留 default 语义。
                    members.remove(resolved)
                    members.add(0, resolved)
                    loss(
                        LossSeverity.INFO, "sing-box.selector-default",
                        entry.name, "selector default $defaultTag 已置于成员首位作为 Mihomo 默认选择",
                        fallback = resolved,
                    )
                } else {
                    loss(
                        LossSeverity.APPROXIMATED, "sing-box.selector-default",
                        entry.name, "selector default $defaultTag 不在可用成员中，已忽略",
                    )
                }
            }
            ProxyGroupSpec(name = entry.name, type = ProxyGroupType.SELECT, proxies = members)
        } else {
            known += setOf("url", "interval", "tolerance")
            val url = m.jStr("url").ifBlank {
                loss(
                    LossSeverity.INFO, "sing-box.default-applied",
                    entry.name, "urltest 未指定 url，使用 sing-box 默认测速地址",
                    fallback = DEFAULT_URLTEST_URL,
                )
                DEFAULT_URLTEST_URL
            }
            ProxyGroupSpec(
                name = entry.name,
                type = ProxyGroupType.URL_TEST,
                proxies = members,
                url = url,
                intervalSeconds = parseDurationSeconds(m.jStr("interval")),
                tolerance = m.jInt("tolerance"),
            )
        }
        reportUnknownFields(m, known, "outbounds[${entry.name}]", "sing-box.outbound-field")
        groups += group
    }

    private fun buildProxy(entry: Entry) {
        val m = entry.map
        val name = entry.name
        val server = m.jStr("server")
        val port = effectivePort(m, entry.type)
        val tfo = m.jBool("tcp_fast_open")
        val extensions = commonExtensions(entry)
        val udp = udpFlag(entry)
        val known = COMMON_OUTBOUND_KEYS.toMutableSet()
        val proxy: ProxySpec = when (entry.type) {
            "shadowsocks" -> {
                known += setOf("method", "password", "plugin", "plugin_opts", "udp_over_tcp")
                if (m.jHas("udp_over_tcp")) {
                    loss(
                        LossSeverity.APPROXIMATED, "sing-box.outbound-field",
                        "$name (shadowsocks)", "udp_over_tcp 未建模，UDP 按普通方式处理",
                    )
                }
                val (plugin, pluginOpts) = mapSsPlugin(entry)
                ProxySpec.Shadowsocks(
                    name = name, server = server, port = port,
                    cipher = m.jStr("method"), password = m.jStr("password"),
                    udp = udp, plugin = plugin, pluginOpts = pluginOpts,
                    extensions = extensions,
                )
            }
            "vmess" -> {
                known += setOf("uuid", "security", "alter_id", "tls", "transport")
                ProxySpec.Vmess(
                    name = name, server = server, port = port,
                    uuid = m.jStr("uuid"), alterId = m.jInt("alter_id"),
                    cipher = m.jStr("security").ifBlank { "auto" },
                    udp = udp, tls = parseTls(entry, forceEnabled = false),
                    transport = parseTransport(entry), extensions = extensions,
                )
            }
            "vless" -> {
                known += setOf("uuid", "flow", "tls", "transport")
                ProxySpec.Vless(
                    name = name, server = server, port = port,
                    uuid = m.jStr("uuid"), flow = m.jStr("flow"),
                    udp = udp, tls = parseTls(entry, forceEnabled = false),
                    transport = parseTransport(entry), extensions = extensions,
                )
            }
            "trojan" -> {
                known += setOf("password", "tls", "transport")
                ProxySpec.Trojan(
                    name = name, server = server, port = port,
                    password = m.jStr("password"), udp = udp,
                    tls = parseTls(entry, forceEnabled = true),
                    transport = parseTransport(entry), extensions = extensions,
                )
            }
            "hysteria2" -> {
                known += setOf(
                    "password", "obfs", "up_mbps", "down_mbps", "server_ports",
                    "hop_interval", "tls",
                )
                val obfs = m["obfs"].jMap()
                val obfsType = obfs.jStr("type").lowercase(Locale.US)
                if (obfsType.isNotBlank() && obfsType != "salamander") {
                    loss(
                        LossSeverity.UNSUPPORTED, "sing-box.hysteria2-obfs",
                        name, "hysteria2 obfs 类型 $obfsType 非 salamander，Mihomo 无法表达，已忽略混淆",
                    )
                }
                ProxySpec.Hysteria2(
                    name = name, server = server, port = port,
                    password = m.jStr("password"),
                    ports = m["server_ports"].jStrList().joinToString(",") { portRange(it) },
                    hopIntervalSeconds = parseDurationSeconds(m.jStr("hop_interval")),
                    obfs = if (obfsType == "salamander") "salamander" else "",
                    obfsPassword = if (obfsType == "salamander") obfs.jStr("password") else "",
                    bandwidthUp = m.jInt("up_mbps").takeIf { it > 0 }?.let { "$it Mbps" }.orEmpty(),
                    bandwidthDown = m.jInt("down_mbps").takeIf { it > 0 }?.let { "$it Mbps" }.orEmpty(),
                    tls = parseTls(entry, forceEnabled = true), tfo = tfo,
                    extensions = extensions,
                )
            }
            "tuic" -> {
                known += setOf(
                    "uuid", "password", "congestion_control", "udp_relay_mode", "tls",
                )
                ProxySpec.Tuic(
                    name = name, server = server, port = port,
                    uuid = m.jStr("uuid"), password = m.jStr("password"),
                    congestionControl = m.jStr("congestion_control"),
                    udpRelayMode = m.jStr("udp_relay_mode"),
                    tls = parseTls(entry, forceEnabled = true), tfo = tfo,
                    extensions = extensions,
                )
            }
            "socks" -> {
                known += setOf("version", "username", "password", "tls")
                val version = m.jStr("version")
                if (version.isNotBlank() && version != "5") {
                    loss(
                        LossSeverity.APPROXIMATED, "sing-box.outbound-field",
                        "$name (socks)", "socks version $version 近似为 socks5",
                        fallback = "socks5",
                    )
                }
                ProxySpec.Socks5(
                    name = name, server = server, port = port,
                    username = m.jStr("username"), password = m.jStr("password"),
                    udp = udp, tls = parseTls(entry, forceEnabled = false), tfo = tfo,
                    extensions = extensions,
                )
            }
            "http" -> {
                known += setOf("username", "password", "path", "headers", "tls")
                if (m.jHas("path") || m.jHas("headers")) {
                    loss(
                        LossSeverity.DROPPED, "sing-box.outbound-field",
                        "$name (http)", "http 出站的 path / headers 未建模，已忽略",
                    )
                }
                ProxySpec.Http(
                    name = name, server = server, port = port,
                    username = m.jStr("username"), password = m.jStr("password"),
                    tls = parseTls(entry, forceEnabled = false), tfo = tfo,
                    extensions = extensions,
                )
            }
            "wireguard" -> {
                known += setOf(
                    "private_key", "peer_public_key", "pre_shared_key",
                    "local_address", "mtu",
                )
                val addresses = m["local_address"].jStrList()
                ProxySpec.WireGuard(
                    name = name, server = server, port = port,
                    privateKey = m.jStr("private_key"),
                    publicKey = m.jStr("peer_public_key"),
                    preSharedKey = m.jStr("pre_shared_key"),
                    ip = addresses.firstOrNull { ':' !in it }.orEmpty(),
                    ipv6 = addresses.firstOrNull { ':' in it }.orEmpty(),
                    mtu = m.jInt("mtu"), udp = udp,
                    reserved = (m["reserved"] as? List<*>).orEmpty().mapNotNull { it?.toString()?.trim()?.toIntOrNull() },
                    tfo = tfo, extensions = extensions,
                ).also { known += "reserved" }
            }
            "anytls" -> {
                known += setOf("password", "tls", "idle_session_check_interval", "idle_session_timeout", "min_idle_session")
                ProxySpec.AnyTls(
                    name = name, server = server, port = port,
                    password = m.jStr("password"), udp = udp, tfo = tfo,
                    tls = parseTls(entry, forceEnabled = true),
                    extensions = extensions,
                )
            }
            else -> {
                loss(
                    LossSeverity.UNSUPPORTED, "proxy.protocol",
                    "$name (${entry.type})",
                    "协议 ${entry.type} 未建模，原始选项不保留（避免凭据进入 IR），渲染时将丢弃该节点",
                    fallback = "ProxySpec.Unknown",
                )
                ProxySpec.Unknown(
                    name = name, type = entry.type,
                    options = buildMap {
                        if (server.isNotBlank()) put("server", server)
                        if (port > 0) put("port", port.toString())
                    },
                    extensions = extensions,
                )
            }
        }
        if (entry.type in KNOWN_PROXY_TYPES) {
            reportUnknownFields(m, known, "outbounds[$name]", "sing-box.outbound-field")
        }
        proxies += proxy
    }

    /** detour / bind_interface / domain_strategy 等拨号字段到 IR extensions 的映射。 */
    private fun commonExtensions(entry: Entry): Map<String, String> {
        val m = entry.map
        val ext = LinkedHashMap<String, String>()
        val detour = m.jStr("detour").trim()
        if (detour.isNotBlank()) {
            val resolved = resolveRef(detour)
            if (resolved != null) {
                ext["dialer-proxy"] = resolved
            } else {
                loss(
                    LossSeverity.DROPPED, "sing-box.detour",
                    "${entry.name} -> $detour", "detour 目标不存在或已被丢弃，链式代理已忽略",
                )
            }
        }
        val bindInterface = m.jStr("bind_interface").trim()
        if (bindInterface.isNotBlank()) ext["interface-name"] = bindInterface
        when (val strategy = m.jStr("domain_strategy").trim().lowercase(Locale.US)) {
            "" -> Unit
            "ipv4_only" -> ext["ip-version"] = "ipv4"
            "ipv6_only" -> ext["ip-version"] = "ipv6"
            "prefer_ipv4" -> ext["ip-version"] = "ipv4-prefer"
            "prefer_ipv6" -> ext["ip-version"] = "ipv6-prefer"
            else -> loss(
                LossSeverity.APPROXIMATED, "sing-box.outbound-field",
                entry.name, "domain_strategy $strategy 无 Mihomo ip-version 对应，已忽略",
            )
        }
        if (m.jHas("multiplex")) {
            loss(
                LossSeverity.APPROXIMATED, "sing-box.multiplex",
                entry.name, "multiplex（含 brutal 拥塞参数）未建模，节点按普通连接处理",
            )
        }
        return ext
    }

    private fun udpFlag(entry: Entry): Boolean =
        when (val network = entry.map.jStr("network").trim().lowercase(Locale.US)) {
            "", "tcp,udp", "udp,tcp" -> true
            "tcp" -> false
            "udp" -> {
                loss(
                    LossSeverity.APPROXIMATED, "sing-box.outbound-field",
                    entry.name, "network=udp（禁用 TCP）未建模，节点仍同时提供 TCP",
                )
                true
            }
            else -> {
                loss(
                    LossSeverity.APPROXIMATED, "sing-box.outbound-field",
                    entry.name, "network $network 未识别，按 TCP+UDP 处理",
                )
                true
            }
        }

    /** sing-box 的 obfs-local 插件形态转 Mihomo 的 obfs + mode/host。 */
    private fun mapSsPlugin(entry: Entry): Pair<String, String> {
        val m = entry.map
        var plugin = m.jStr("plugin").trim()
        var opts = m.jStr("plugin_opts").trim()
        if (plugin == "obfs-local") {
            plugin = "obfs"
            opts = opts.split(';', ',').joinToString(",") { part ->
                val p = part.trim()
                when {
                    p.startsWith("obfs-host=") -> "host=" + p.removePrefix("obfs-host=")
                    p.startsWith("obfs=") -> "mode=" + p.removePrefix("obfs=")
                    else -> p
                }
            }
            loss(
                LossSeverity.INFO, "sing-box.ss-plugin",
                entry.name, "shadowsocks plugin obfs-local 已映射为 Mihomo obfs 插件形态",
                fallback = "obfs",
            )
        }
        return plugin to opts
    }

    private fun parseTls(entry: Entry, forceEnabled: Boolean): TlsSpec {
        val tls = entry.map["tls"].jMap()
        if (tls.isEmpty()) return TlsSpec(enabled = forceEnabled)
        val reality = tls["reality"].jMap()
        val utls = tls["utls"].jMap()
        val enabled = forceEnabled || tls.jBool("enabled") || reality.jBool("enabled")
        val known = setOf(
            "enabled", "server_name", "alpn", "insecure", "utls", "reality",
            "disable_sni",
        )
        val unknown = tls.keys.filter { it !in known }
        if (unknown.isNotEmpty()) {
            loss(
                LossSeverity.APPROXIMATED, "sing-box.tls-field",
                entry.name,
                "tls 字段 ${unknown.joinToString(", ")} 未建模，已忽略（证书等敏感值不保留）",
            )
        }
        if (tls.jBool("disable_sni")) {
            loss(
                LossSeverity.APPROXIMATED, "sing-box.tls-field",
                entry.name, "tls.disable_sni 未建模，SNI 仍会发送",
            )
        }
        return TlsSpec(
            enabled = enabled,
            serverName = tls.jStr("server_name"),
            alpn = tls["alpn"].jStrList(),
            skipCertVerify = tls.jBool("insecure"),
            fingerprint = utls.jStr("fingerprint"),
            realityPublicKey = reality.jStr("public_key"),
            realityShortId = reality.jStr("short_id"),
        )
    }

    private fun parseTransport(entry: Entry): TransportSpec {
        val transport = entry.map["transport"].jMap()
        if (transport.isEmpty()) return TransportSpec()
        val type = transport.jStr("type").trim().lowercase(Locale.US)
        val headers = LinkedHashMap<String, String>()
        transport["headers"].jMap().forEach { (k, v) ->
            headers[k] = v.jStrList().firstOrNull() ?: jStringify(v)
        }
        val hostFromHeaders = headers.entries
            .firstOrNull { it.key.equals("host", ignoreCase = true) }?.value.orEmpty()
        return when (type) {
            "ws", "httpupgrade" -> {
                val extra = transport.keys.filter {
                    it !in setOf("type", "path", "headers", "host")
                }
                if (extra.isNotEmpty()) {
                    loss(
                        LossSeverity.APPROXIMATED, "sing-box.transport-field",
                        entry.name,
                        "$type transport 字段 ${extra.joinToString(", ")} 未建模，已忽略",
                    )
                }
                TransportSpec(
                    network = type,
                    path = transport.jStr("path"),
                    host = transport.jStr("host").ifBlank { hostFromHeaders },
                    headers = headers,
                )
            }
            "grpc" -> TransportSpec(
                network = "grpc",
                serviceName = transport.jStr("service_name"),
                headers = headers,
            )
            "http" -> TransportSpec(
                network = "h2",
                path = transport.jStr("path"),
                host = transport["host"].jStrList().firstOrNull().orEmpty()
                    .ifBlank { hostFromHeaders },
                headers = headers,
            )
            else -> {
                loss(
                    LossSeverity.UNSUPPORTED, "sing-box.transport",
                    "${entry.name} (${entry.type}/$type)",
                    "transport 类型 $type 未建模，节点按直连 TCP 处理，连接可能失败",
                )
                TransportSpec()
            }
        }
    }

    /** 未知字段聚合为一条损失（只列字段名，不列值，避免凭据进入报告）。 */
    private fun reportUnknownFields(
        map: Map<String, Any?>,
        known: Set<String>,
        owner: String,
        code: String,
    ) {
        val unknown = map.keys.filter { it !in known }
        if (unknown.isNotEmpty()) {
            loss(
                LossSeverity.APPROXIMATED, code, owner,
                "字段 ${unknown.joinToString(", ")} 未建模，已忽略",
            )
        }
    }

    // ------------------------------------------------------------ inbounds

    private fun parseInbounds() {
        val usedListenerNames = mutableSetOf<String>()
        top["inbounds"].jList().forEachIndexed { index, item ->
            val m = item.jMap()
            if (m.isEmpty()) {
                loss(
                    LossSeverity.DROPPED, "sing-box.inbound-invalid",
                    "inbounds[$index]", "入站条目不是 object，已跳过",
                )
                return@forEachIndexed
            }
            val type = m.jStr("type").trim().lowercase(Locale.US)
            val tag = m.jStr("tag").trim()
            if (m.jHas("platform")) {
                loss(
                    LossSeverity.DROPPED, "sing-box.inbound-field",
                    tag.ifBlank { type }, "inbound platform 平台专属字段无对应，已忽略",
                )
            }
            if (type == "tun") {
                parseTunInbound(m, tag)
                if (tag.isNotBlank()) listenerNameByTag.putIfAbsent(tag, tag)
                return@forEachIndexed
            }
            val listenerType = when (type) {
                "mixed" -> ListenerType.MIXED
                "socks" -> ListenerType.SOCKS
                "http" -> ListenerType.HTTP
                "redirect" -> ListenerType.REDIR
                "tproxy" -> ListenerType.TPROXY
                else -> {
                    loss(
                        LossSeverity.DROPPED, "sing-box.inbound-type",
                        tag.ifBlank { type }, "入站类型 $type 无 Mihomo listener 对应，已忽略",
                    )
                    return@forEachIndexed
                }
            }
            var name = tag.ifBlank { "sing-box-$type-in-${index + 1}" }
            if (!usedListenerNames.add(name)) {
                var i = 2
                while (!usedListenerNames.add("$name #$i")) i++
                name = "$name #$i"
            }
            if (tag.isNotBlank()) listenerNameByTag.putIfAbsent(tag, name)
            if (m.jHas("users")) {
                loss(
                    LossSeverity.DROPPED, "sing-box.inbound-field",
                    name, "inbound users 鉴权未建模，凭据不保留，listener 将无鉴权",
                )
            }
            reportUnknownFields(
                m,
                setOf("type", "tag", "listen", "listen_port", "users", "platform"),
                "inbounds[$name]", "sing-box.inbound-field",
            )
            listeners += ListenerSpec(
                name = name,
                type = listenerType,
                port = m.jInt("listen_port"),
                listen = m.jStr("listen"),
            )
        }
    }

    private fun parseTunInbound(m: Map<String, Any?>, tag: String) {
        val addresses = m["address"].jStrList() +
            m["inet4_address"].jStrList() + m["inet6_address"].jStrList()
        val ext = LinkedHashMap<String, String>()
        addresses.firstOrNull { ':' !in it }?.let { ext["inet4-address"] = it }
        addresses.firstOrNull { ':' in it }?.let { ext["inet6-address"] = it }
        m.jStr("interface_name").takeIf { it.isNotBlank() }?.let { ext["device"] = it }
        if (m.jHas("include_package")) {
            loss(
                LossSeverity.DROPPED, "sing-box.inbound-field",
                tag.ifBlank { "tun" }, "tun include_package（仅代理指定应用）未建模，已忽略",
            )
        }
        reportUnknownFields(
            m,
            setOf(
                "type", "tag", "address", "inet4_address", "inet6_address",
                "interface_name", "mtu", "stack", "auto_route", "strict_route",
                "exclude_package", "include_package", "platform",
            ),
            "inbounds[${tag.ifBlank { "tun" }}]", "sing-box.inbound-field",
        )
        tun = TunSpec(
            enabled = true,
            stack = m.jStr("stack"),
            autoRoute = m.jBool("auto_route"),
            autoDetectInterface = tun.autoDetectInterface,
            strictRoute = m.jBool("strict_route"),
            mtu = m.jInt("mtu"),
            excludePackages = m["exclude_package"].jStrList(),
            extensions = ext,
        )
    }

    // ------------------------------------------------------------ dns

    private fun parseDns() {
        val dnsMap = top["dns"].jMap()
        if (dnsMap.isEmpty()) return
        val serverAddressByTag = LinkedHashMap<String, String>()
        val nameservers = mutableListOf<String>()
        var fakeIpRange = ""
        var sawFakeIp = false

        for (item in dnsMap["servers"].jList()) {
            val s = item.jMap()
            if (s.isEmpty()) continue
            val tag = s.jStr("tag").trim()
            val type = s.jStr("type").trim().lowercase(Locale.US)
            val server = s.jStr("server").trim()
            val port = s.jInt("server_port")
            if (s.jHas("detour")) {
                loss(
                    LossSeverity.APPROXIMATED, "sing-box.dns-server",
                    tag.ifBlank { type }, "DNS server detour（经代理解析）未建模，按直连解析处理",
                )
            }
            val address: String? = when {
                type.isBlank() && s.jStr("address").isNotBlank() -> {
                    loss(
                        LossSeverity.INFO, "sing-box.dns-server",
                        tag, "旧式 DNS address 写法已直接作为 nameserver 使用",
                    )
                    s.jStr("address").trim()
                }
                type == "udp" || type == "tcp" ->
                    if (server.isBlank()) null
                    else if (port > 0 && port != 53) "$server:$port" else server
                type == "https" || type == "h3" -> {
                    if (server.isBlank()) null else {
                        val path = s.jStr("path").ifBlank { "/dns-query" }
                        val portPart = if (port > 0 && port != 443) ":$port" else ""
                        "https://$server$portPart$path"
                    }
                }
                type == "tls" ->
                    if (server.isBlank()) null
                    else "tls://$server" + if (port > 0 && port != 853) ":$port" else ""
                type == "quic" ->
                    if (server.isBlank()) null
                    else "quic://$server" + if (port > 0 && port != 853) ":$port" else ""
                type == "fakeip" -> {
                    sawFakeIp = true
                    fakeIpRange = s.jStr("inet4_range").ifBlank { "198.18.0.0/15" }
                    loss(
                        LossSeverity.APPROXIMATED, "sing-box.dns-server",
                        tag.ifBlank { type },
                        "fakeip 地址池语义近似为 Mihomo fake-ip 模式，地址池细节不迁移",
                        fallback = "enhanced-mode: fake-ip",
                    )
                    null
                }
                else -> {
                    loss(
                        LossSeverity.DROPPED, "sing-box.dns-server",
                        tag.ifBlank { type }, "DNS server 类型 $type 无 Mihomo nameserver 对应，已忽略",
                    )
                    null
                }
            }
            if (address != null) {
                nameservers += address
                if (tag.isNotBlank()) serverAddressByTag.putIfAbsent(tag, address)
            }
            reportUnknownFields(
                s,
                setOf(
                    "type", "tag", "server", "server_port", "path", "detour", "tls",
                    "address", "inet4_range", "inet6_range",
                ),
                "dns.servers[${tag.ifBlank { type }}]", "sing-box.dns-server",
            )
        }

        // dns.final 置于 nameserver 首位，近似 sing-box 的默认解析器语义。
        val finalTag = dnsMap.jStr("final").trim()
        if (finalTag.isNotBlank()) {
            val finalAddress = serverAddressByTag[finalTag]
            if (finalAddress != null && nameservers.firstOrNull() != finalAddress) {
                nameservers.remove(finalAddress)
                nameservers.add(0, finalAddress)
                loss(
                    LossSeverity.INFO, "sing-box.dns-final",
                    finalTag, "dns.final 已置于 nameserver 首位",
                    fallback = finalAddress,
                )
            }
        }

        val policy = LinkedHashMap<String, List<String>>()
        for (item in dnsMap["rules"].jList()) {
            val rule = item.jMap()
            if (rule.isEmpty()) continue
            val serverTag = rule.jStr("server").trim()
            val address = serverAddressByTag[serverTag]
            val categories = listOf("domain", "domain_suffix")
                .filter { rule[it].jStrList().isNotEmpty() }
            val otherKeys = rule.keys.filter {
                it !in setOf("domain", "domain_suffix", "server", "action", "invert")
            }
            if (address == null || categories.size != 1 || otherKeys.isNotEmpty() ||
                rule.jBool("invert")
            ) {
                loss(
                    LossSeverity.DROPPED, "sing-box.dns-rule",
                    "dns.rules -> $serverTag",
                    "DNS 规则条件无法映射为 nameserver-policy，已丢弃" +
                        if (otherKeys.isNotEmpty()) "（含 ${otherKeys.joinToString(", ")}）" else "",
                )
                continue
            }
            val category = categories.single()
            for (value in rule[category].jStrList()) {
                val key = if (category == "domain_suffix") {
                    "+." + value.trim().removePrefix(".")
                } else {
                    value.trim()
                }
                if (key.isNotBlank()) policy[key] = listOf(address)
            }
        }

        if (dnsMap.jHas("client_subnet")) {
            loss(
                LossSeverity.DROPPED, "sing-box.dns-field",
                "dns.client_subnet", "ECS 子网提示无 Mihomo 对应字段，已忽略",
            )
        }
        reportUnknownFields(
            dnsMap,
            setOf("servers", "rules", "final", "strategy", "client_subnet"),
            "dns", "sing-box.dns-field",
        )

        val strategy = dnsMap.jStr("strategy").trim().lowercase(Locale.US)
        if (nameservers.isEmpty()) {
            loss(
                LossSeverity.DROPPED, "sing-box.dns-field",
                "dns", "没有可映射的 DNS server，DNS 段未启用",
            )
            return
        }
        dns = DnsSpec(
            enabled = true,
            ipv6 = strategy == "prefer_ipv6" || strategy == "ipv6_only",
            enhancedMode = if (sawFakeIp) DnsEnhancedMode.FAKE_IP else DnsEnhancedMode.NORMAL,
            fakeIpRange = if (sawFakeIp) fakeIpRange else "",
            nameserver = nameservers,
            nameserverPolicy = policy,
        )
    }

    // ------------------------------------------------------------ route

    private data class Atom(val type: String, val payload: String, val options: List<String> = emptyList()) {
        fun render(): String = (listOf(type, payload) + options).joinToString(",")
    }

    private fun parseRoute() {
        val route = top["route"].jMap()
        if (route.isEmpty()) {
            if (top.containsKey("route")) {
                loss(
                    LossSeverity.DROPPED, "sing-box.route",
                    "route", "route 不是 object，已忽略",
                )
            }
            return
        }
        for (item in route["rule_set"].jList()) {
            val set = item.jMap()
            val tag = set.jStr("tag").ifBlank { "rule_set" }
            loss(
                LossSeverity.DROPPED, "sing-box.rule-set",
                tag,
                "sing-box rule-set（srs / source JSON）与 Mihomo rule-provider 格式不兼容，" +
                    "未生成 rule-provider，引用它的规则一并丢弃",
            )
        }
        route["rules"].jList().forEachIndexed { index, item ->
            val rule = item.jMap()
            if (rule.isEmpty()) {
                loss(
                    LossSeverity.DROPPED, "sing-box.route-rule",
                    "route.rules[$index]", "路由规则不是 object，已跳过",
                )
                return@forEachIndexed
            }
            parseRouteRule(rule, index)
        }

        val finalTag = route.jStr("final").trim()
        val finalPolicy = when {
            finalTag.isNotBlank() -> resolveRef(finalTag)
            entries.isNotEmpty() -> {
                // sing-box 语义：final 为空时使用第一个 outbound。
                val first = entries.first()
                val resolved = when (first.kind) {
                    Kind.BUILTIN -> first.name
                    Kind.DNS_OUTBOUND -> null
                    else -> if (first.name in droppedNames) null else first.name
                }
                if (resolved != null) {
                    loss(
                        LossSeverity.INFO, "sing-box.route-final",
                        "route.final", "route.final 为空，按 sing-box 语义使用第一个 outbound 作为 MATCH",
                        fallback = resolved,
                    )
                }
                resolved
            }
            else -> null
        }
        if (finalPolicy != null) {
            rules += RuleSpec(type = "MATCH", policy = finalPolicy)
        } else if (finalTag.isNotBlank()) {
            loss(
                LossSeverity.DROPPED, "sing-box.route-final",
                finalTag, "route.final 指向不存在或已被丢弃的 outbound，未生成 MATCH 规则",
            )
        }

        if (route.jBool("auto_detect_interface")) {
            if (tun.enabled) {
                tun = tun.copy(autoDetectInterface = true)
            } else {
                loss(
                    LossSeverity.APPROXIMATED, "sing-box.route-field",
                    "route.auto_detect_interface", "无 TUN 入站时 auto_detect_interface 无对应，已忽略",
                )
            }
        }
        reportUnknownFields(
            route,
            setOf("rules", "rule_set", "final", "auto_detect_interface"),
            "route", "sing-box.route-field",
        )
    }

    private fun parseRouteRule(rule: Map<String, Any?>, index: Int) {
        val action = rule.jStr("action").trim().lowercase(Locale.US)
        val outboundTag = rule.jStr("outbound").trim()
        val policy: String? = when (action) {
            "", "route" -> resolveRef(outboundTag)
            "reject" -> if (rule.jStr("method").trim().lowercase(Locale.US) == "drop") {
                "REJECT-DROP"
            } else {
                "REJECT"
            }
            "sniff", "hijack-dns", "resolve", "route-options" -> {
                loss(
                    LossSeverity.DROPPED, "sing-box.route-action",
                    "route.rules[$index] action=$action",
                    "action $action 是 sing-box 流量处理动作而非路由规则，无 Mihomo 规则对应，已丢弃",
                )
                return
            }
            else -> {
                loss(
                    LossSeverity.DROPPED, "sing-box.route-action",
                    "route.rules[$index] action=$action",
                    "未知 route action $action，整条规则已丢弃",
                )
                return
            }
        }
        if (policy == null) {
            loss(
                LossSeverity.DROPPED, "sing-box.route-rule",
                "route.rules[$index] -> $outboundTag",
                "规则 outbound 不存在或已被丢弃，整条规则已丢弃",
            )
            return
        }
        if (rule.jStr("type").equals("logical", ignoreCase = true)) {
            val mode = rule.jStr("mode").trim().uppercase(Locale.US)
            val subRules = (rule["rules"] as? List<*>).orEmpty().map { it.jMap() }.filter { it.isNotEmpty() }
            if ((mode == "AND" || mode == "OR") && subRules.isNotEmpty()) {
                val subExprs = subRules.mapNotNull { sub -> buildSubRuleExpr(sub, index) }
                if (subExprs.size == subRules.size) {
                    val combined = "(${subExprs.joinToString(",")})"
                    val invertLogical = rule.jBool("invert")
                    if (invertLogical) {
                        rules += RuleSpec(type = "NOT", payload = "(($mode,$combined))", policy = policy)
                    } else {
                        rules += RuleSpec(type = mode, payload = combined, policy = policy)
                    }
                    return
                }
            }
            loss(
                LossSeverity.DROPPED, "sing-box.route-rule",
                "route.rules[$index] -> $policy",
                "logical 规则含无法映射的子条件，整条规则已丢弃",
            )
            return
        }

        val categories = mutableListOf<List<Atom>>()
        val unknownConditions = mutableListOf<String>()
        for ((key, value) in rule) {
            when (key) {
                "outbound", "action", "invert", "method", "no_drop" -> Unit
                "domain" -> categories += atoms("DOMAIN", value.jStrList(), index)
                "domain_suffix" -> categories += atoms(
                    "DOMAIN-SUFFIX",
                    value.jStrList().map { it.trim().removePrefix(".") }, index,
                )
                "domain_keyword" -> categories += atoms("DOMAIN-KEYWORD", value.jStrList(), index)
                "domain_regex" -> categories += atoms("DOMAIN-REGEX", value.jStrList(), index)
                "geoip" -> categories += value.jStrList().mapNotNull { v ->
                    val c = v.trim().uppercase(Locale.US)
                    if (c.isBlank() || ',' in c) null else Atom("GEOIP", c, listOf("no-resolve"))
                }
                "geosite" -> categories += atoms("GEOSITE", value.jStrList(), index)
                "ip_cidr" -> categories += cidrAtoms(value.jStrList(), source = false, index)
                "source_ip_cidr" -> categories += cidrAtoms(value.jStrList(), source = true, index)
                "ip_is_private" -> if (value.jBoolValue()) {
                    categories += listOf(Atom("GEOIP", "private", listOf("no-resolve")))
                } else {
                    unknownConditions += key
                }
                "source_ip_is_private" -> if (value.jBoolValue()) {
                    categories += listOf(Atom("SRC-GEOIP", "private"))
                } else {
                    unknownConditions += key
                }
                "port" -> categories += atoms("DST-PORT", value.jStrList(), index)
                "source_port" -> categories += atoms("SRC-PORT", value.jStrList(), index)
                "port_range" -> categories += atoms(
                    "DST-PORT", value.jStrList().map { portRange(it) }, index,
                )
                "source_port_range" -> categories += atoms(
                    "SRC-PORT", value.jStrList().map { portRange(it) }, index,
                )
                "network" -> {
                    val networks = value.jStrList().map { it.trim().uppercase(Locale.US) }
                    if (networks.all { it == "TCP" || it == "UDP" }) {
                        categories += atoms("NETWORK", networks, index)
                    } else {
                        unknownConditions += key
                    }
                }
                "process_name" -> categories += atoms("PROCESS-NAME", value.jStrList(), index)
                "process_path" -> categories += atoms("PROCESS-PATH", value.jStrList(), index)
                "process_path_regex" ->
                    categories += atoms("PROCESS-PATH-REGEX", value.jStrList(), index)
                "user_id" -> categories += atoms("UID", value.jStrList(), index)
                "inbound" -> categories += atoms(
                    "IN-NAME",
                    value.jStrList().map { listenerNameByTag[it.trim()] ?: it.trim() },
                    index,
                )
                else -> unknownConditions += key
            }
        }
        val usable = categories.filter { it.isNotEmpty() }
        if (unknownConditions.isNotEmpty()) {
            // 丢掉未知条件会放宽匹配范围，宁可整条丢弃也不改变语义。
            loss(
                LossSeverity.DROPPED, "sing-box.route-rule",
                "route.rules[$index] -> $policy",
                "规则含无法映射的条件 ${unknownConditions.joinToString(", ")}，整条规则已丢弃以免放宽匹配",
            )
            return
        }
        if (usable.isEmpty()) {
            loss(
                LossSeverity.DROPPED, "sing-box.route-rule",
                "route.rules[$index] -> $policy", "规则没有任何可映射的匹配条件，已丢弃",
            )
            return
        }

        val invert = rule.jBool("invert")
        when {
            invert && usable.size == 1 -> {
                val atoms = usable.single()
                val inner = if (atoms.size == 1) {
                    "(${atoms.single().render()})"
                } else {
                    "(OR,(${atoms.joinToString(",") { "(${it.render()})" }}))"
                }
                rules += RuleSpec(type = "NOT", payload = "($inner)", policy = policy)
            }
            invert -> loss(
                LossSeverity.DROPPED, "sing-box.route-rule",
                "route.rules[$index] -> $policy",
                "多条件规则的 invert 无法安全映射为 Mihomo 逻辑规则，整条规则已丢弃",
            )
            usable.size == 1 -> usable.single().forEach { atom ->
                rules += RuleSpec(
                    type = atom.type, payload = atom.payload,
                    policy = policy, options = atom.options,
                )
            }
            else -> {
                // sing-box 多条件为 AND；同类多值为 OR，用 Mihomo 逻辑规则保留语义。
                val payload = usable.joinToString(",") { atoms ->
                    if (atoms.size == 1) {
                        "(${atoms.single().render()})"
                    } else {
                        "(OR,(${atoms.joinToString(",") { "(${it.render()})" }}))"
                    }
                }
                rules += RuleSpec(type = "AND", payload = "($payload)", policy = policy)
            }
        }
    }

    private fun buildSubRuleExpr(sub: Map<String, Any?>, index: Int): String? {
        val cats = mutableListOf<List<Atom>>()
        for ((key, value) in sub) {
            when (key) {
                "invert" -> Unit
                "domain" -> cats += atoms("DOMAIN", value.jStrList(), index)
                "domain_suffix" -> cats += atoms("DOMAIN-SUFFIX", value.jStrList().map { it.trim().removePrefix(".") }, index)
                "domain_keyword" -> cats += atoms("DOMAIN-KEYWORD", value.jStrList(), index)
                "domain_regex" -> cats += atoms("DOMAIN-REGEX", value.jStrList(), index)
                "geoip" -> cats += value.jStrList().mapNotNull { v ->
                    val c = v.trim().uppercase(Locale.US)
                    if (c.isBlank() || ',' in c) null else Atom("GEOIP", c)
                }
                "geosite" -> cats += atoms("GEOSITE", value.jStrList(), index)
                "ip_cidr" -> cats += cidrAtoms(value.jStrList(), source = false, index)
                "source_ip_cidr" -> cats += cidrAtoms(value.jStrList(), source = true, index)
                "port" -> cats += atoms("DST-PORT", value.jStrList(), index)
                "source_port" -> cats += atoms("SRC-PORT", value.jStrList(), index)
                "port_range" -> cats += atoms("DST-PORT", value.jStrList().map { portRange(it) }, index)
                "network" -> {
                    val nets = value.jStrList().map { it.trim().uppercase(Locale.US) }
                    if (nets.all { it == "TCP" || it == "UDP" }) cats += atoms("NETWORK", nets, index) else return null
                }
                "process_name" -> cats += atoms("PROCESS-NAME", value.jStrList(), index)
                else -> return null
            }
        }
        val usable = cats.filter { it.isNotEmpty() }
        if (usable.isEmpty()) return null
        val parts = usable.map { atoms ->
            if (atoms.size == 1) "(${atoms.single().render()})" else "(OR,(${atoms.joinToString(",") { "(${it.render()})" }}))"
        }
        val expr = if (parts.size == 1) parts.single() else "(AND,(${parts.joinToString(",")}))"
        return if (sub.jBool("invert")) "(NOT,($expr))" else expr
    }

    private fun atoms(type: String, values: List<String>, ruleIndex: Int): List<Atom> =
        values.mapNotNull { raw ->
            val value = raw.trim()
            when {
                value.isBlank() -> null
                ',' in value -> {
                    loss(
                        LossSeverity.DROPPED, "sing-box.route-rule",
                        "route.rules[$ruleIndex] $type",
                        "规则值含逗号，无法写入 Mihomo 规则行，已跳过该值",
                    )
                    null
                }
                else -> Atom(type, value)
            }
        }

    private fun cidrAtoms(values: List<String>, source: Boolean, ruleIndex: Int): List<Atom> =
        values.mapNotNull { raw ->
            var value = raw.trim()
            if (value.isBlank()) return@mapNotNull null
            val isV6 = ':' in value.substringBefore('/')
            if ('/' !in value) value += if (isV6) "/128" else "/32"
            if (',' in value) {
                loss(
                    LossSeverity.DROPPED, "sing-box.route-rule",
                    "route.rules[$ruleIndex] ip_cidr", "规则值含逗号，已跳过该值",
                )
                return@mapNotNull null
            }
            when {
                source -> Atom("SRC-IP-CIDR", value)
                isV6 -> Atom("IP-CIDR6", value, listOf("no-resolve"))
                else -> Atom("IP-CIDR", value, listOf("no-resolve"))
            }
        }

    /** sing-box "8000:9000" / ":9000" / "8000:" -> Mihomo "8000-9000" 形态。 */
    private fun portRange(raw: String): String {
        val value = raw.trim()
        if (':' !in value) return value
        val start = value.substringBefore(':').ifBlank { "0" }
        val end = value.substringAfter(':').ifBlank { "65535" }
        return "$start-$end"
    }

    // ------------------------------------------------------------ log / experimental / 其余顶层段

    private fun parseLogAndExperimental() {
        val log = top["log"].jMap()
        if (log.isNotEmpty()) {
            logLevel = when {
                log.jBool("disabled") -> LogLevel.SILENT
                else -> when (log.jStr("level").trim().lowercase(Locale.US)) {
                    "trace", "debug" -> LogLevel.DEBUG
                    "info" -> LogLevel.INFO
                    "warn", "warning" -> LogLevel.WARNING
                    "error" -> LogLevel.ERROR
                    "fatal", "panic" -> LogLevel.ERROR
                    else -> LogLevel.INFO
                }
            }
            reportUnknownFields(
                log, setOf("level", "disabled"), "log", "sing-box.log-field",
            )
        }

        val experimental = top["experimental"].jMap()
        if (experimental.isEmpty()) return
        val clashApi = experimental["clash_api"].jMap()
        if (clashApi.isNotEmpty()) {
            externalController = clashApi.jStr("external_controller").trim()
            routingModeName = clashApi.jStr("default_mode").trim()
            if (clashApi.jHas("secret")) {
                loss(
                    LossSeverity.DROPPED, "sing-box.clash-api",
                    "experimental.clash_api.secret",
                    "clash_api secret 未建模，值不保留",
                )
            }
            reportUnknownFields(
                clashApi,
                setOf("external_controller", "secret", "default_mode"),
                "experimental.clash_api", "sing-box.clash-api",
            )
        }
        for (key in experimental.keys) {
            if (key == "clash_api") continue
            loss(
                LossSeverity.DROPPED, "sing-box.experimental",
                "experimental.$key", "experimental.$key 无 Mihomo 对应，已忽略",
            )
        }
    }

    private fun parseUnsupportedSections() {
        for (section in listOf("endpoints", "services")) {
            for (item in top[section].jList()) {
                val m = item.jMap()
                val type = m.jStr("type").ifBlank { section }
                val tag = m.jStr("tag")
                loss(
                    LossSeverity.UNSUPPORTED, "sing-box.$section",
                    if (tag.isBlank()) type else "$tag ($type)",
                    "$section 条目在 IR 中无对应概念，未导入",
                )
            }
        }
        for (key in top.keys) {
            if (key !in KNOWN_TOP_KEYS) {
                loss(
                    LossSeverity.DROPPED, "sing-box.unknown-field",
                    key, "未知顶层字段 $key 已忽略（值不保留）",
                )
            }
        }
    }

    companion object {
        private const val DEFAULT_URLTEST_URL = "https://www.gstatic.com/generate_204"
        private val BUILTIN_POLICIES = setOf(
            "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
        )
        private val KNOWN_PROXY_TYPES = setOf(
            "shadowsocks", "vmess", "vless", "trojan", "hysteria2", "tuic",
            "socks", "http", "wireguard", "anytls",
        )
        // 只列已真正处理的拨号字段；domain_resolver / routing_mark 等
        // 未建模字段不在此列，会被聚合记入 LossReport。
        private val COMMON_OUTBOUND_KEYS = setOf(
            "type", "tag", "server", "server_port", "network", "detour",
            "bind_interface", "domain_strategy", "multiplex",
        )
        private val KNOWN_TOP_KEYS = setOf(
            "log", "dns", "inbounds", "outbounds", "route", "experimental",
            "endpoints", "services",
        )
    }
}

// ------------------------------------------------------------------ 值访问工具

private fun Any?.jMap(): Map<String, Any?> {
    val map = this as? Map<*, *> ?: return emptyMap()
    val out = LinkedHashMap<String, Any?>()
    for ((k, v) in map) out[k.toString()] = v
    return out
}

private fun Any?.jList(): List<Any?> = (this as? List<*>) ?: emptyList()

private fun Map<String, Any?>.jStr(key: String): String = jStringify(this[key])

private fun Map<String, Any?>.jInt(key: String): Int = when (val v = this[key]) {
    is Number -> v.toInt()
    is String -> v.trim().toIntOrNull() ?: v.trim().toDoubleOrNull()?.toInt() ?: 0
    else -> 0
}

private fun Map<String, Any?>.jBool(key: String, default: Boolean = false): Boolean =
    this[key]?.jBoolValue() ?: default

private fun Any?.jBoolValue(): Boolean = when (this) {
    is Boolean -> this
    is String -> trim().lowercase(Locale.US) in setOf("true", "yes", "on", "1")
    is Number -> toDouble() != 0.0
    else -> false
}

private fun Map<String, Any?>.jHas(key: String): Boolean =
    containsKey(key) && this[key] != null

/** sing-box 许多字段可写单值或数组，统一成字符串列表。 */
private fun Any?.jStrList(): List<String> = when (this) {
    null -> emptyList()
    is List<*> -> map { jStringify(it).trim() }.filter { it.isNotEmpty() }
    else -> listOf(jStringify(this).trim()).filter { it.isNotEmpty() }
}

private fun jStringify(value: Any?): String = when (value) {
    null -> ""
    is String -> value
    is Double -> if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
    is Map<*, *> -> value.entries.joinToString(",") { "${it.key}=${jStringify(it.value)}" }
    is List<*> -> value.joinToString(",") { jStringify(it) }
    else -> value.toString()
}

/** Go duration（"3m" / "1m30s" / "300ms"）或纯秒数 -> 秒；无法解析返回 0。 */
private fun parseDurationSeconds(raw: String): Int {
    val text = raw.trim()
    if (text.isEmpty()) return 0
    text.toIntOrNull()?.let { return it }
    val segment = Regex("""(\d+(?:\.\d+)?)(ns|us|µs|μs|ms|s|m|h)""")
    if (segment.replace(text, "").isNotBlank()) return 0
    var seconds = 0.0
    for (match in segment.findAll(text)) {
        val amount = match.groupValues[1].toDouble()
        seconds += amount * when (match.groupValues[2]) {
            "h" -> 3600.0
            "m" -> 60.0
            "s" -> 1.0
            "ms" -> 0.001
            "us", "µs", "μs" -> 0.000001
            else -> 0.000000001
        }
    }
    if (seconds <= 0.0) return 0
    return maxOf(1, seconds.roundToInt())
}

// ------------------------------------------------------------------ JSON 解析器

private class MiniJsonException(message: String) : Exception(message)

/**
 * 标准 JSON 递归下降解析器（对象 / 数组 / 字符串 / 数字 / 布尔 /
 * null），输出 Map<String, Any?> / List<Any?> / String / Long /
 * Double / Boolean / null。带深度上限防栈溢出，错误带字符位置；
 * 不支持注释与尾随逗号（sing-box 配置为标准 JSON）。
 */
private class MiniJsonParser {

    private var text: String = ""
    private var pos: Int = 0

    fun parse(input: String): Any? {
        text = input.trimStart('\uFEFF')
        pos = 0
        val value = parseValue(0)
        skipWhitespace()
        if (pos != text.length) fail("顶层值之后有多余内容")
        return value
    }

    private fun fail(reason: String): Nothing =
        throw MiniJsonException("$reason（位置 $pos）")

    private fun skipWhitespace() {
        while (pos < text.length && text[pos] in " \t\r\n") pos++
    }

    private fun peek(): Char {
        skipWhitespace()
        if (pos >= text.length) fail("输入意外结束")
        return text[pos]
    }

    private fun parseValue(depth: Int): Any? {
        if (depth > MAX_DEPTH) fail("嵌套层级过深")
        return when (peek()) {
            '{' -> parseObject(depth)
            '[' -> parseArray(depth)
            '"' -> parseString()
            't' -> parseLiteral("true", true)
            'f' -> parseLiteral("false", false)
            'n' -> parseLiteral("null", null)
            else -> parseNumber()
        }
    }

    private fun parseObject(depth: Int): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        pos++ // {
        if (peek() == '}') {
            pos++
            return out
        }
        while (true) {
            if (peek() != '"') fail("object 键必须是字符串")
            val key = parseString()
            if (peek() != ':') fail("object 键后缺少冒号")
            pos++
            out[key] = parseValue(depth + 1)
            when (peek()) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return out
                }
                else -> fail("object 中缺少逗号或右花括号")
            }
        }
    }

    private fun parseArray(depth: Int): List<Any?> {
        val out = mutableListOf<Any?>()
        pos++ // [
        if (peek() == ']') {
            pos++
            return out
        }
        while (true) {
            out += parseValue(depth + 1)
            when (peek()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return out
                }
                else -> fail("array 中缺少逗号或右方括号")
            }
        }
    }

    private fun parseString(): String {
        pos++ // opening quote
        val sb = StringBuilder()
        while (true) {
            if (pos >= text.length) fail("字符串未闭合")
            val c = text[pos++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= text.length) fail("转义序列不完整")
                    when (val esc = text[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) fail("\\u 转义不完整")
                            val hex = text.substring(pos, pos + 4)
                            val code = hex.toIntOrNull(16) ?: fail("\\u 转义不是十六进制")
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> fail("未知转义 \\$esc")
                    }
                }
                else -> {
                    if (c.code < 0x20) fail("字符串含未转义控制字符")
                    sb.append(c)
                }
            }
        }
    }

    private fun parseLiteral(word: String, value: Any?): Any? {
        if (!text.startsWith(word, pos)) fail("无法识别的字面量")
        pos += word.length
        return value
    }

    private fun parseNumber(): Any {
        val start = pos
        if (pos < text.length && text[pos] == '-') pos++
        var isDouble = false
        while (pos < text.length) {
            val c = text[pos]
            when {
                c.isDigit() -> pos++
                c == '.' || c == 'e' || c == 'E' -> {
                    isDouble = true
                    pos++
                }
                (c == '+' || c == '-') && pos > start &&
                    (text[pos - 1] == 'e' || text[pos - 1] == 'E') -> pos++
                else -> break
            }
        }
        if (pos == start) fail("无法识别的值")
        val raw = text.substring(start, pos)
        return if (isDouble) {
            raw.toDoubleOrNull() ?: fail("数字格式错误：$raw")
        } else {
            raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: fail("数字格式错误：$raw")
        }
    }

    companion object {
        private const val MAX_DEPTH = 200
    }
}
