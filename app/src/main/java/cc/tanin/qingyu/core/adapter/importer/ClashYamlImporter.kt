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
import cc.tanin.qingyu.core.model.ConfigMetadata
import cc.tanin.qingyu.core.model.DnsEnhancedMode
import cc.tanin.qingyu.core.model.DnsSpec
import cc.tanin.qingyu.core.model.GeneralSettings
import cc.tanin.qingyu.core.model.ListenerSpec
import cc.tanin.qingyu.core.model.ListenerType
import cc.tanin.qingyu.core.model.LogLevel
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxyProviderSpec
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RoutingMode
import cc.tanin.qingyu.core.model.RuleSetBehavior
import cc.tanin.qingyu.core.model.RuleSetSpec
import cc.tanin.qingyu.core.model.RuleSetType
import cc.tanin.qingyu.core.model.RuleSpec
import cc.tanin.qingyu.core.model.TlsSpec
import cc.tanin.qingyu.core.model.TransportSpec
import cc.tanin.qingyu.core.model.TunSpec
import java.util.Locale

/**
 * 轻羽 · Clash / mihomo YAML 导入器（A-03，基于 M0 契约）
 *
 * 纯 Kotlin、零 android.* / Compose 依赖：内置一个只覆盖 Clash 配置
 * 常用形态的 YAML 子集解析器（缩进 map/list、flow list/map、单/双
 * 引号、块标量、注释），把 proxies / proxy-groups / proxy-providers /
 * rule-providers / rules / dns / tun / listeners 等映射到 IR
 * [QingyuConfig]。
 *
 * 零静默丢弃：未知协议保留为 [ProxySpec.Unknown] 并记 UNSUPPORTED；
 * 未建模字段保留到 extensions 并记 APPROXIMATED；明确忽略的顶层段
 * （secret / sniffer / profile 等）记 DROPPED，且 secret 值不进 IR。
 * 解析失败不抛异常，原因经 [ValidationResult] 返回。
 */
class ClashYamlImporter : ConfigImporter {

    override val sourceFormat: String = "clash-yaml"

    override fun canImport(input: String, hint: String): Boolean {
        val h = hint.lowercase(Locale.US)
        if (h.contains("clash") || h.contains("mihomo") || h.endsWith(".yaml") || h.endsWith(".yml")) {
            return input.isNotBlank()
        }
        if (input.isBlank()) return false
        // 顶层出现 Clash 标志键即视为可导入；Loon 段头形态不归本导入器。
        return input.lineSequence().take(400).any { line ->
            val t = line.trimEnd()
            TOP_LEVEL_HINT_KEYS.any { key -> t.startsWith("$key:") }
        }
    }

    override fun importConfig(input: String, options: ImportOptions): ImportResult {
        if (input.isBlank()) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error("config.empty", "输入为空，无法导入"),
                sourceFormat = sourceFormat,
            )
        }
        val parser = MiniYamlParser()
        val root = try {
            parser.parse(input)
        } catch (e: MiniYamlException) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error("config.parse", "YAML 解析失败：${e.message}"),
                sourceFormat = sourceFormat,
            )
        }
        val map = root as? Map<*, *>
            ?: return ImportResult(
                config = null,
                validation = ValidationResult.error("config.unrecognized", "顶层不是 YAML map，不像 Clash 配置"),
                sourceFormat = sourceFormat,
            )
        @Suppress("UNCHECKED_CAST")
        val top = map as Map<String, Any?>
        if (top.keys.none { it in KNOWN_TOP_KEYS }) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    "config.unrecognized",
                    "未找到 proxies / proxy-groups / rules 等 Clash 顶层键",
                ),
                sourceFormat = sourceFormat,
            )
        }

        val losses = mutableListOf<LossItem>()
        parser.warnings.forEach { warning ->
            losses += LossItem(LossSeverity.APPROXIMATED, "yaml.syntax", warning, "YAML 高级语法未完整保留")
        }
        val issues = mutableListOf<ValidationIssue>()

        val general = parseGeneral(top, losses)
        val dns = parseDns(top, losses)
        val tun = parseTun(top["tun"], losses)
        val listeners = parseListeners(top["listeners"], losses)
        val proxies = parseProxies(top["proxies"], losses, issues)
        val groups = parseGroups(top["proxy-groups"], losses)
        val providers = parseProviders(top["proxy-providers"], losses)
        val ruleSets = parseRuleSets(top["rule-providers"], losses)
        val rules = parseRules(top["rules"], losses)

        val extensions = LinkedHashMap<String, String>()
        for ((key, value) in top) {
            when {
                key in HANDLED_TOP_KEYS || key in GENERAL_KEYS -> Unit
                key in IGNORED_TOP_KEYS -> losses += LossItem(
                    LossSeverity.DROPPED, "config.ignored-section", key,
                    "顶层段 $key 未建模到 IR，已忽略（值不保留）",
                )
                else -> {
                    extensions[key] = stringify(value)
                    losses += LossItem(
                        LossSeverity.APPROXIMATED, "config.unknown-field", key,
                        "未知顶层字段 $key 保留在 extensions，渲染时可能被忽略",
                        fallback = "extensions[$key]",
                    )
                }
            }
        }

        val config = QingyuConfig(
            metadata = ConfigMetadata(
                name = options.sourceName,
                sourceFormat = sourceFormat,
                extensions = if (options.sourceName.isBlank()) emptyMap()
                else mapOf("sourceName" to options.sourceName),
            ),
            general = general,
            listeners = listeners,
            tun = tun,
            dns = dns,
            proxies = proxies,
            proxyGroups = groups,
            proxyProviders = providers,
            rules = rules,
            ruleSets = ruleSets,
            extensions = extensions,
        )
        if (proxies.isEmpty() && groups.isEmpty() && providers.isEmpty() && rules.isEmpty()) {
            issues += ValidationIssue(
                ValidationSeverity.WARNING, "config.empty-content",
                "配置不含节点 / 策略组 / 订阅 / 规则",
            )
        }
        val lossReport = LossReport(losses)
        if (options.strict && !lossReport.isEmpty) {
            issues += ValidationIssue(
                ValidationSeverity.ERROR, "import.strict-loss",
                "严格模式：存在 ${losses.size} 条无法无损导入的内容",
            )
        }
        return ImportResult(
            config = config,
            lossReport = lossReport,
            validation = ValidationResult(issues),
            sourceFormat = sourceFormat,
        )
    }

    // ------------------------------------------------------------ general / dns / tun

    private fun parseGeneral(top: Map<String, Any?>, losses: MutableList<LossItem>): GeneralSettings {
        val ext = LinkedHashMap<String, String>()
        collectUnknown(
            top, GENERAL_KEYS + HANDLED_TOP_KEYS + IGNORED_TOP_KEYS, "general", ext, losses,
            reportOnlyKeys = GENERAL_KEYS,
        )
        return GeneralSettings(
            mixedPort = top.int("mixed-port"),
            socksPort = top.int("socks-port"),
            httpPort = top.int("port"),
            redirPort = top.int("redir-port"),
            tproxyPort = top.int("tproxy-port"),
            allowLan = top.bool("allow-lan"),
            bindAddress = top.str("bind-address"),
            mode = when (top.str("mode").lowercase(Locale.US)) {
                "global" -> RoutingMode.GLOBAL
                "direct" -> RoutingMode.DIRECT
                else -> RoutingMode.RULE
            },
            logLevel = when (top.str("log-level").lowercase(Locale.US)) {
                "silent" -> LogLevel.SILENT
                "error" -> LogLevel.ERROR
                "warning" -> LogLevel.WARNING
                "debug" -> LogLevel.DEBUG
                else -> LogLevel.INFO
            },
            ipv6 = top.bool("ipv6"),
            tcpConcurrent = top.bool("tcp-concurrent"),
            unifiedDelay = top.bool("unified-delay"),
            externalController = top.str("external-controller"),
            extensions = ext,
        )
    }

    private fun parseDns(top: Map<String, Any?>, losses: MutableList<LossItem>): DnsSpec {
        val dns = top["dns"].asMap()
        val hosts = LinkedHashMap<String, String>()
        top["hosts"].asMap().forEach { (k, v) -> hosts[k] = stringify(v) }
        dns["hosts"].asMap().forEach { (k, v) -> hosts[k] = stringify(v) }
        if (dns.isEmpty()) {
            return if (hosts.isEmpty()) DnsSpec() else DnsSpec(hosts = hosts)
        }
        val ext = LinkedHashMap<String, String>()
        collectUnknown(dns, DNS_KEYS, "dns", ext, losses)
        val policy = LinkedHashMap<String, List<String>>()
        dns["nameserver-policy"].asMap().forEach { (k, v) -> policy[k] = strList(v) }
        return DnsSpec(
            enabled = dns.bool("enable", default = true),
            ipv6 = dns.bool("ipv6"),
            listen = dns.str("listen"),
            enhancedMode = when (dns.str("enhanced-mode").lowercase(Locale.US)) {
                "fake-ip" -> DnsEnhancedMode.FAKE_IP
                "redir-host" -> DnsEnhancedMode.REDIR_HOST
                else -> DnsEnhancedMode.NORMAL
            },
            fakeIpRange = dns.str("fake-ip-range"),
            fakeIpFilter = strList(dns["fake-ip-filter"]),
            defaultNameserver = strList(dns["default-nameserver"]),
            nameserver = strList(dns["nameserver"]),
            fallback = strList(dns["fallback"]),
            proxyServerNameserver = strList(dns["proxy-server-nameserver"]),
            nameserverPolicy = policy,
            respectRules = dns.bool("respect-rules"),
            useHosts = dns.bool("use-hosts"),
            hosts = hosts,
            extensions = ext,
        )
    }

    private fun parseTun(value: Any?, losses: MutableList<LossItem>): TunSpec {
        val tun = value.asMap()
        if (tun.isEmpty()) return TunSpec()
        val ext = LinkedHashMap<String, String>()
        collectUnknown(tun, TUN_KEYS, "tun", ext, losses)
        return TunSpec(
            enabled = tun.bool("enable"),
            stack = tun.str("stack"),
            autoRoute = tun.bool("auto-route"),
            autoDetectInterface = tun.bool("auto-detect-interface"),
            strictRoute = tun.bool("strict-route"),
            mtu = tun.int("mtu"),
            dnsHijack = strList(tun["dns-hijack"]),
            excludePackages = strList(tun["exclude-package"]) + strList(tun["exclude-packages"]),
            extensions = ext,
        )
    }

    private fun parseListeners(value: Any?, losses: MutableList<LossItem>): List<ListenerSpec> =
        value.asList().mapNotNull { item ->
            val m = item.asMap()
            if (m.isEmpty()) return@mapNotNull null
            val typeRaw = m.str("type").lowercase(Locale.US)
            val type = when (typeRaw) {
                "mixed" -> ListenerType.MIXED
                "socks" -> ListenerType.SOCKS
                "http" -> ListenerType.HTTP
                "redir" -> ListenerType.REDIR
                "tproxy" -> ListenerType.TPROXY
                "tun" -> ListenerType.TUN
                else -> {
                    losses += LossItem(
                        LossSeverity.APPROXIMATED, "listener.type",
                        "${m.str("name")} ($typeRaw)", "未知监听类型 $typeRaw 近似为 mixed",
                        fallback = "mixed",
                    )
                    ListenerType.MIXED
                }
            }
            val ext = LinkedHashMap<String, String>()
            collectUnknown(m, LISTENER_KEYS, "listeners[${m.str("name")}]", ext, losses)
            ListenerSpec(
                name = m.str("name"),
                type = type,
                port = m.int("port"),
                listen = m.str("listen"),
                proxy = m.str("proxy"),
                extensions = ext,
            )
        }

    // ------------------------------------------------------------ proxies

    private fun parseProxies(
        value: Any?,
        losses: MutableList<LossItem>,
        issues: MutableList<ValidationIssue>,
    ): List<ProxySpec> {
        val seen = HashSet<String>()
        return value.asList().mapNotNull { item ->
            val m = item.asMap()
            if (m.isEmpty()) {
                losses += LossItem(
                    LossSeverity.DROPPED, "proxy.invalid", stringify(item).take(60),
                    "proxies 条目不是 map，已跳过",
                )
                return@mapNotNull null
            }
            val name = m.str("name")
            val typeRaw = m.str("type").trim().lowercase(Locale.US)
            if (name.isBlank()) {
                losses += LossItem(
                    LossSeverity.DROPPED, "proxy.unnamed", "type=$typeRaw",
                    "节点缺少 name，已跳过",
                )
                return@mapNotNull null
            }
            if (!seen.add(name)) {
                issues += ValidationIssue(
                    ValidationSeverity.WARNING, "proxy.duplicate-name",
                    "节点名重复：$name", path = "proxies[$name]",
                )
            }
            parseProxy(name, typeRaw, m, losses)
        }
    }

    private fun parseProxy(
        name: String,
        typeRaw: String,
        m: Map<String, Any?>,
        losses: MutableList<LossItem>,
    ): ProxySpec {
        val server = m.str("server")
        val port = m.int("port")
        val ext = LinkedHashMap<String, String>()
        collectUnknown(m, PROXY_KEYS, "proxies[$name]", ext, losses)
        val tls = parseTls(m)
        val transport = parseTransport(m)
        val tfo = m.bool("tfo")
        return when (typeRaw) {
            "ss", "shadowsocks" -> ProxySpec.Shadowsocks(
                name = name, server = server, port = port,
                cipher = m.str("cipher"), password = m.str("password"),
                udp = m.bool("udp", default = true),
                plugin = m.str("plugin"),
                pluginOpts = when (val opts = m["plugin-opts"]) {
                    is Map<*, *> -> opts.entries.joinToString(",") { "${it.key}=${stringify(it.value)}" }
                    else -> stringify(opts)
                },
                tfo = tfo,
                extensions = ext,
            )
            "vmess" -> ProxySpec.Vmess(
                name = name, server = server, port = port,
                uuid = m.str("uuid"), alterId = m.int("alterId"),
                cipher = m.str("cipher").ifBlank { "auto" },
                udp = m.bool("udp", default = true), tls = tls, transport = transport,
                tfo = tfo, extensions = ext,
            )
            "vless" -> ProxySpec.Vless(
                name = name, server = server, port = port,
                uuid = m.str("uuid"), flow = m.str("flow"),
                udp = m.bool("udp", default = true), tls = tls, transport = transport,
                tfo = tfo, extensions = ext,
            )
            "trojan" -> ProxySpec.Trojan(
                name = name, server = server, port = port,
                password = m.str("password"), udp = m.bool("udp", default = true),
                tls = tls.copy(enabled = true), transport = transport, tfo = tfo, extensions = ext,
            )
            "hysteria2", "hy2" -> ProxySpec.Hysteria2(
                name = name, server = server, port = port,
                password = m.str("password"), ports = m.str("ports"),
                hopIntervalSeconds = m.int("hop-interval"),
                obfs = m.str("obfs"), obfsPassword = m.str("obfs-password"),
                bandwidthUp = m.str("up"), bandwidthDown = m.str("down"),
                tls = tls.copy(enabled = true), tfo = tfo, extensions = ext,
            )
            "tuic" -> ProxySpec.Tuic(
                name = name, server = server, port = port,
                uuid = m.str("uuid"), password = m.str("password"),
                congestionControl = m.str("congestion-controller"),
                udpRelayMode = m.str("udp-relay-mode"),
                tls = tls.copy(enabled = true), tfo = tfo, extensions = ext,
            )
            "socks5", "socks" -> ProxySpec.Socks5(
                name = name, server = server, port = port,
                username = m.str("username"), password = m.str("password"),
                udp = m.bool("udp", default = true), tls = tls, tfo = tfo, extensions = ext,
            )
            "http", "https" -> ProxySpec.Http(
                name = name, server = server, port = port,
                username = m.str("username"), password = m.str("password"),
                tls = if (typeRaw == "https") tls.copy(enabled = true) else tls,
                tfo = tfo, extensions = ext,
            )
            "wireguard", "wg" -> ProxySpec.WireGuard(
                name = name, server = server, port = port,
                privateKey = m.str("private-key"), publicKey = m.str("public-key"),
                preSharedKey = m.str("pre-shared-key"),
                ip = m.str("ip"), ipv6 = m.str("ipv6"), mtu = m.int("mtu"),
                udp = m.bool("udp", default = true),
                reserved = m["reserved"].asList().mapNotNull { stringify(it).trim().toIntOrNull() },
                tfo = tfo, extensions = ext,
            )
            "anytls" -> ProxySpec.AnyTls(
                name = name, server = server, port = port,
                password = m.str("password"), udp = m.bool("udp", default = true),
                tfo = tfo, tls = tls.copy(enabled = true), extensions = ext,
            )
            "ssr", "shadowsocksr" -> ProxySpec.ShadowsocksR(
                name = name, server = server, port = port,
                cipher = m.str("cipher"), password = m.str("password"),
                protocol = m.str("protocol"), protocolParam = m.str("protocol-param"),
                obfs = m.str("obfs"), obfsParam = m.str("obfs-param"),
                udp = m.bool("udp", default = true), tfo = tfo, extensions = ext,
            )
            "hysteria", "hy" -> ProxySpec.Hysteria(
                name = name, server = server, port = port,
                authStr = m.str("auth-str").ifBlank { m.str("auth_str") },
                bandwidthUp = m.str("up"), bandwidthDown = m.str("down"),
                obfs = m.str("obfs"), protocol = m.str("protocol"),
                udp = m.bool("udp", default = true), tfo = tfo,
                tls = tls.copy(enabled = true), extensions = ext,
            )
            "snell", "opensnell" -> {
                val obfsOpts = m["obfs-opts"].asMap()
                ProxySpec.Snell(
                    name = name, server = server, port = port,
                    psk = m.str("psk"), version = m.int("version").takeIf { it > 0 } ?: 4,
                    obfs = obfsOpts.str("mode").ifBlank { m.str("obfs") },
                    obfsHost = obfsOpts.str("host").ifBlank { m.str("obfs-host") },
                    udp = m.bool("udp", default = true), tfo = tfo, extensions = ext,
                )
            }
            "direct" -> ProxySpec.BuiltIn(name = name, policy = "DIRECT", extensions = ext)
            "reject" -> ProxySpec.BuiltIn(name = name, policy = "REJECT", extensions = ext)
            else -> {
                losses += LossItem(
                    LossSeverity.UNSUPPORTED, "proxy.protocol", "$name ($typeRaw)",
                    "未知 / 未建模协议 $typeRaw，原始选项保留在 Unknown 节点中",
                    fallback = "ProxySpec.Unknown",
                )
                val options = LinkedHashMap<String, String>()
                for ((k, v) in m) {
                    if (k != "name" && k != "type") options[k] = stringify(v)
                }
                ProxySpec.Unknown(name = name, type = typeRaw, options = options, extensions = ext)
            }
        }
    }

    private fun parseTls(m: Map<String, Any?>): TlsSpec {
        val reality = m["reality-opts"].asMap()
        return TlsSpec(
            enabled = m.bool("tls"),
            serverName = m.str("servername").ifBlank { m.str("sni") },
            alpn = strList(m["alpn"]),
            skipCertVerify = m.bool("skip-cert-verify"),
            fingerprint = m.str("client-fingerprint").ifBlank { m.str("fingerprint") },
            realityPublicKey = reality.str("public-key"),
            realityShortId = reality.str("short-id"),
        )
    }

    private fun parseTransport(m: Map<String, Any?>): TransportSpec {
        val network = m.str("network").lowercase(Locale.US)
        val ws = m["ws-opts"].asMap()
        val grpc = m["grpc-opts"].asMap()
        val h2 = m["h2-opts"].asMap()
        val http = m["http-opts"].asMap()
        val headers = LinkedHashMap<String, String>()
        ws["headers"].asMap().forEach { (k, v) -> headers[k] = stringify(v) }
        http["headers"].asMap().forEach { (k, v) -> headers[k] = stringify(v) }
        val host = headers.entries.firstOrNull { it.key.equals("host", ignoreCase = true) }?.value
            ?: strList(h2["host"]).firstOrNull().orEmpty()
        return TransportSpec(
            network = if (network == "tcp") "" else network,
            path = ws.str("path").ifBlank { h2.str("path") }
                .ifBlank { strList(http["path"]).firstOrNull().orEmpty() },
            host = host,
            serviceName = grpc.str("grpc-service-name"),
            headers = headers,
        )
    }

    // ------------------------------------------------------------ groups / providers / rules

    private fun parseGroups(value: Any?, losses: MutableList<LossItem>): List<ProxyGroupSpec> =
        value.asList().mapNotNull { item ->
            val m = item.asMap()
            val name = m.str("name")
            if (name.isBlank()) {
                losses += LossItem(
                    LossSeverity.DROPPED, "proxy-group.unnamed", stringify(item).take(60),
                    "策略组缺少 name，已跳过",
                )
                return@mapNotNull null
            }
            val typeRaw = m.str("type").lowercase(Locale.US)
            val type = when (typeRaw) {
                "select" -> ProxyGroupType.SELECT
                "url-test" -> ProxyGroupType.URL_TEST
                "fallback" -> ProxyGroupType.FALLBACK
                "load-balance" -> ProxyGroupType.LOAD_BALANCE
                "relay" -> ProxyGroupType.RELAY
                else -> {
                    losses += LossItem(
                        LossSeverity.APPROXIMATED, "proxy-group.type", "$name ($typeRaw)",
                        "未知策略组类型 $typeRaw 近似为 select", fallback = "select",
                    )
                    ProxyGroupType.SELECT
                }
            }
            val ext = LinkedHashMap<String, String>()
            collectUnknown(m, GROUP_KEYS, "proxy-groups[$name]", ext, losses)
            // ADPT-170：include-all-proxies / include-all-providers 在 IR
            // 暂无独立字段，近似为 includeAll=true（成员范围可能变宽：
            // 原本只纳入本地节点或只纳入 provider 节点），并逐项记入
            // LossReport 说明降级，绝不无声忽略。
            val includeAllVariants = listOf("include-all-proxies", "include-all-providers")
                .filter { key -> m.bool(key) }
            for (key in includeAllVariants) {
                losses += LossItem(
                    LossSeverity.APPROXIMATED, "proxy-group.include-all-variant",
                    "proxy-groups[$name].$key",
                    "IR 暂无 $key 独立字段，近似为 includeAll=true，成员范围可能变宽",
                    fallback = "includeAll=true",
                )
            }
            ProxyGroupSpec(
                name = name, type = type,
                proxies = strList(m["proxies"]), use = strList(m["use"]),
                url = m.str("url"), intervalSeconds = m.int("interval"),
                tolerance = m.int("tolerance"), lazy = m.bool("lazy"),
                filter = m.str("filter"), excludeFilter = m.str("exclude-filter"),
                hidden = m.bool("hidden"), icon = m.str("icon"),
                includeAll = m.bool("include-all") || includeAllVariants.isNotEmpty(),
                strategy = m.str("strategy"),
                extensions = ext,
            )
        }

    private fun parseProviders(value: Any?, losses: MutableList<LossItem>): List<ProxyProviderSpec> =
        value.asMap().map { (name, item) ->
            val m = item.asMap()
            val health = m["health-check"].asMap()
            val ext = LinkedHashMap<String, String>()
            collectUnknown(m, PROVIDER_KEYS, "proxy-providers[$name]", ext, losses)
            ProxyProviderSpec(
                name = name,
                type = m.str("type").ifBlank { "http" },
                url = m.str("url"), path = m.str("path"),
                intervalSeconds = m.int("interval"),
                healthCheckUrl = health.str("url"),
                healthCheckIntervalSeconds = health.int("interval"),
                filter = m.str("filter"), excludeFilter = m.str("exclude-filter"),
                extensions = ext,
            )
        }

    private fun parseRuleSets(value: Any?, losses: MutableList<LossItem>): List<RuleSetSpec> =
        value.asMap().map { (name, item) ->
            val m = item.asMap()
            val ext = LinkedHashMap<String, String>()
            collectUnknown(m, RULE_SET_KEYS, "rule-providers[$name]", ext, losses)
            RuleSetSpec(
                name = name,
                type = when (m.str("type").lowercase(Locale.US)) {
                    "file" -> RuleSetType.FILE
                    "inline" -> RuleSetType.INLINE
                    else -> RuleSetType.HTTP
                },
                behavior = when (m.str("behavior").lowercase(Locale.US)) {
                    "domain" -> RuleSetBehavior.DOMAIN
                    "ipcidr", "ip-cidr" -> RuleSetBehavior.IP_CIDR
                    else -> RuleSetBehavior.CLASSICAL
                },
                url = m.str("url"), path = m.str("path"),
                intervalSeconds = m.int("interval"), format = m.str("format"),
                proxy = m.str("proxy"), payload = strList(m["payload"]),
                extensions = ext,
            )
        }

    private fun parseRules(value: Any?, losses: MutableList<LossItem>): List<RuleSpec> =
        value.asList().mapNotNull { item ->
            val raw = stringify(item).trim()
            if (raw.isBlank()) return@mapNotNull null
            val firstComma = raw.indexOf(',')
            if (firstComma < 0) {
                losses += LossItem(
                    LossSeverity.DROPPED, "rule.invalid", raw.take(80),
                    "规则缺少分隔符，已跳过",
                )
                return@mapNotNull null
            }
            val type = raw.substring(0, firstComma).trim().uppercase(Locale.US)
            val rest = raw.substring(firstComma + 1)
            if (type == "MATCH" || type == "FINAL") {
                val parts = rest.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                return@mapNotNull RuleSpec(
                    type = "MATCH", policy = parts.firstOrNull().orEmpty(),
                    options = parts.drop(1),
                )
            }
            if (type in LOGIC_RULE_TYPES) {
                // AND,((NETWORK,UDP),(DST-PORT,443)),REJECT —— 末段是策略，中间整体是 payload。
                val lastComma = rest.lastIndexOf(',')
                if (lastComma < 0) {
                    losses += LossItem(
                        LossSeverity.DROPPED, "rule.invalid", raw.take(80),
                        "逻辑规则缺少策略列，已跳过",
                    )
                    return@mapNotNull null
                }
                return@mapNotNull RuleSpec(
                    type = type,
                    payload = rest.substring(0, lastComma).trim(),
                    policy = rest.substring(lastComma + 1).trim(),
                )
            }
            val parts = rest.split(',').map { it.trim() }
            RuleSpec(
                type = type,
                payload = parts.getOrNull(0).orEmpty(),
                policy = parts.getOrNull(1).orEmpty(),
                options = parts.drop(2).filter { it.isNotEmpty() },
            )
        }

    // ------------------------------------------------------------ helpers

    /**
     * 把 [map] 中不在 [known] 内的字段收进 [ext] 并逐条记损失。
     * [reportOnlyKeys] 非空时只报告这些键（顶层 general 复用此函数时，
     * 其余顶层段由调用方统一处理，避免重复报告）。
     */
    private fun collectUnknown(
        map: Map<String, Any?>,
        known: Set<String>,
        path: String,
        ext: MutableMap<String, String>,
        losses: MutableList<LossItem>,
        reportOnlyKeys: Set<String>? = null,
    ) {
        for ((key, value) in map) {
            if (key in known) continue
            if (reportOnlyKeys != null && key !in reportOnlyKeys) continue
            if (key in SENSITIVE_KEYS) {
                losses += LossItem(
                    LossSeverity.DROPPED, "field.ignored", "$path.$key",
                    "敏感字段 $key 未建模，值不保留",
                )
                continue
            }
            ext[key] = stringify(value)
            losses += LossItem(
                LossSeverity.APPROXIMATED, "field.ignored", "$path.$key",
                "字段 $key 未建模，保留在 extensions，渲染时可能被忽略",
                fallback = "extensions[$key]",
            )
        }
    }

    companion object {
        private val TOP_LEVEL_HINT_KEYS = listOf(
            "proxies", "proxy-groups", "proxy-providers", "rule-providers", "rules",
        )
        private val HANDLED_TOP_KEYS = setOf(
            "dns", "tun", "listeners", "proxies", "proxy-groups",
            "proxy-providers", "rule-providers", "rules", "hosts",
        )
        private val IGNORED_TOP_KEYS = setOf(
            "secret", "sniffer", "profile", "experimental", "geodata-mode",
            "geo-auto-update", "geo-update-interval", "geox-url", "global-client-fingerprint",
            "external-ui", "external-ui-url", "authentication", "skip-auth-prefixes",
            "lan-allowed-ips", "lan-disallowed-ips", "find-process-mode", "global-ua",
            "etag-support", "keep-alive-idle", "keep-alive-interval", "disable-keep-alive",
        )
        private val GENERAL_KEYS = setOf(
            "mixed-port", "socks-port", "port", "redir-port", "tproxy-port",
            "allow-lan", "bind-address", "mode", "log-level", "ipv6",
            "tcp-concurrent", "unified-delay", "external-controller",
        )
        private val KNOWN_TOP_KEYS = HANDLED_TOP_KEYS + GENERAL_KEYS + IGNORED_TOP_KEYS
        private val DNS_KEYS = setOf(
            "enable", "ipv6", "listen", "enhanced-mode", "fake-ip-range", "fake-ip-filter",
            "default-nameserver", "nameserver", "fallback", "proxy-server-nameserver",
            "nameserver-policy", "respect-rules", "use-hosts", "hosts",
        )
        private val TUN_KEYS = setOf(
            "enable", "stack", "auto-route", "auto-detect-interface", "strict-route",
            "mtu", "dns-hijack", "exclude-package", "exclude-packages",
        )
        private val LISTENER_KEYS = setOf("name", "type", "port", "listen", "proxy")
        private val PROXY_KEYS = setOf(
            "name", "type", "server", "port", "cipher", "password", "uuid", "alterId",
            "udp", "plugin", "plugin-opts", "flow", "ports", "hop-interval", "obfs",
            "obfs-password", "up", "down", "congestion-controller", "udp-relay-mode",
            "username", "private-key", "public-key", "pre-shared-key", "ip", "ipv6", "mtu",
            "tls", "servername", "sni", "alpn", "skip-cert-verify", "client-fingerprint",
            "fingerprint", "reality-opts", "network", "ws-opts", "grpc-opts", "h2-opts",
            "http-opts", "tfo", "reserved", "protocol", "protocol-param", "obfs-param",
            "auth-str", "auth_str", "psk", "version", "obfs-opts", "obfs-host",
        )
        private val GROUP_KEYS = setOf(
            "name", "type", "proxies", "use", "url", "interval", "tolerance", "lazy",
            "filter", "exclude-filter", "hidden", "icon", "include-all",
            "include-all-proxies", "include-all-providers", "strategy",
        )
        private val PROVIDER_KEYS = setOf(
            "type", "url", "path", "interval", "health-check", "filter", "exclude-filter",
        )
        private val RULE_SET_KEYS = setOf(
            "type", "behavior", "url", "path", "interval", "format", "proxy", "payload",
        )
        private val SENSITIVE_KEYS = setOf("secret", "password", "private-key", "token")
        private val LOGIC_RULE_TYPES = setOf("AND", "OR", "NOT")
    }
}

// ------------------------------------------------------------------ 值访问工具

private fun Any?.asMap(): Map<String, Any?> {
    val map = this as? Map<*, *> ?: return emptyMap()
    val out = LinkedHashMap<String, Any?>()
    for ((k, v) in map) out[k.toString()] = v
    return out
}

private fun Any?.asList(): List<Any?> = (this as? List<*>) ?: emptyList()

private fun Map<String, Any?>.str(key: String): String = stringify(this[key])

private fun Map<String, Any?>.int(key: String): Int =
    stringify(this[key]).trim().toIntOrNull() ?: 0

private fun Map<String, Any?>.bool(key: String, default: Boolean = false): Boolean =
    when (stringify(this[key]).trim().lowercase(Locale.US)) {
        "true", "yes", "on", "1" -> true
        "false", "no", "off", "0" -> false
        else -> default
    }

private fun strList(value: Any?): List<String> = when (value) {
    null -> emptyList()
    is List<*> -> value.map { stringify(it).trim() }.filter { it.isNotEmpty() }
    else -> stringify(value).split(',').map { it.trim() }.filter { it.isNotEmpty() }
}

private fun stringify(value: Any?): String = when (value) {
    null -> ""
    is String -> value
    is Map<*, *> -> value.entries.joinToString(",") { "${it.key}=${stringify(it.value)}" }
    is List<*> -> value.joinToString(",") { stringify(it) }
    else -> value.toString()
}

// ------------------------------------------------------------------ YAML 子集解析器

private class MiniYamlException(message: String) : Exception(message)

/**
 * 只覆盖 Clash 配置常用形态的 YAML 子集解析器：缩进 map/list、
 * flow list/map、单/双引号标量、块标量（| / >）、注释、文档标记。
 * 锚点 / 别名 / merge key 不完整支持，出现时记入 [warnings]。
 * 输出为 Map<String, Any?> / List<Any?> / String / null。
 */
private class MiniYamlParser {

    val warnings = mutableListOf<String>()

    private data class Line(val indent: Int, val text: String, val number: Int)

    private var lines: List<Line> = emptyList()
    private var pos: Int = 0

    fun parse(input: String): Any? {
        lines = preprocess(input)
        pos = 0
        if (lines.isEmpty()) return null
        val result = parseNode(lines.first().indent)
        return result
    }

    private fun preprocess(input: String): List<Line> {
        val out = mutableListOf<Line>()
        input.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')
            .split('\n').forEachIndexed { index, raw ->
                val expanded = raw.replace("\t", "  ")
                val noComment = stripComment(expanded)
                val trimmed = noComment.trim()
                if (trimmed.isEmpty() || trimmed == "---" || trimmed == "...") return@forEachIndexed
                val indent = noComment.length - noComment.trimStart().length
                out += Line(indent, trimmed, index + 1)
            }
        return out
    }

    /** 去掉引号外的 ` #` 注释。 */
    private fun stripComment(line: String): String {
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inDouble && c == '\\' -> i++
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                c == '#' && !inSingle && !inDouble &&
                    (i == 0 || line[i - 1] == ' ') -> return line.substring(0, i).trimEnd()
            }
            i++
        }
        return line.trimEnd()
    }

    private fun peek(): Line? = lines.getOrNull(pos)

    private fun parseNode(minIndent: Int): Any? {
        val line = peek() ?: return null
        if (line.indent < minIndent) return null
        return when {
            isListItem(line.text) -> parseList(line.indent)
            splitKey(line.text) != null -> parseMap(line.indent)
            else -> {
                pos++
                unquote(line.text)
            }
        }
    }

    private fun isListItem(text: String): Boolean = text == "-" || text.startsWith("- ")

    private fun parseList(indent: Int): List<Any?> {
        val out = mutableListOf<Any?>()
        while (true) {
            val line = peek() ?: break
            if (line.indent != indent || !isListItem(line.text)) break
            val content = line.text.removePrefix("-").trimStart()
            val contentIndent = indent + (line.text.length - content.length)
            if (content.isEmpty()) {
                pos++
                val next = peek()
                out += if (next != null && next.indent > indent) parseNode(next.indent) else null
            } else if (splitKey(content) != null || isListItem(content)) {
                // 把 "- name: x" 的首行改写成虚拟行，交给 parseMap/parseList 统一处理。
                lines = lines.toMutableList().also { it[pos] = Line(contentIndent, content, line.number) }
                out += parseNode(contentIndent)
            } else {
                pos++
                out += parseInline(collectFlow(content))
            }
        }
        return out
    }

    private fun parseMap(indent: Int): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        while (true) {
            val line = peek() ?: break
            if (line.indent != indent) break
            val (keyRaw, valueRaw) = splitKey(line.text) ?: break
            val key = unquote(keyRaw.trim())
            pos++
            if (key == "<<") {
                warnings += "merge key（<<）未展开，所在 map 的合并内容可能缺失"
                skipBlock(indent)
                continue
            }
            val value = valueRaw.trim()
            out[key] = when {
                value.isEmpty() -> {
                    val next = peek()
                    when {
                        next == null -> null
                        next.indent > indent -> parseNode(next.indent)
                        next.indent == indent && isListItem(next.text) -> parseList(indent)
                        else -> null
                    }
                }
                value == "|" || value == ">" || value.startsWith("|-") || value.startsWith(">-") ||
                    value.startsWith("|+") || value.startsWith(">+") -> parseBlockScalar(indent, value)
                else -> parseInline(collectFlow(stripAnchor(value)))
            }
        }
        return out
    }

    private fun skipBlock(parentIndent: Int) {
        while (true) {
            val line = peek() ?: return
            if (line.indent <= parentIndent) return
            pos++
        }
    }

    private fun parseBlockScalar(parentIndent: Int, indicator: String): String {
        val parts = mutableListOf<String>()
        while (true) {
            val line = peek() ?: break
            if (line.indent <= parentIndent) break
            parts += line.text
            pos++
        }
        return if (indicator.startsWith(">")) parts.joinToString(" ") else parts.joinToString("\n")
    }

    /** flow 集合跨行时把后续行并进来，直到括号配平。 */
    private fun collectFlow(first: String): String {
        var text = first
        while (!flowBalanced(text)) {
            val next = peek() ?: break
            text += " " + next.text
            pos++
        }
        return text
    }

    private fun flowBalanced(text: String): Boolean {
        var depth = 0
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inDouble && c == '\\' -> i++
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                !inSingle && !inDouble && (c == '[' || c == '{') -> depth++
                !inSingle && !inDouble && (c == ']' || c == '}') -> depth--
            }
            i++
        }
        return depth <= 0
    }

    private fun stripAnchor(value: String): String {
        if (value.startsWith("&")) {
            warnings += "YAML 锚点未保留：${value.take(40)}"
            return value.substringAfter(' ', "").trim()
        }
        if (value.startsWith("*")) {
            warnings += "YAML 别名未展开：${value.take(40)}"
            return ""
        }
        return value
    }

    /** 拆 `key: value`；冒号须在引号/flow 外且后跟空格或行尾。 */
    private fun splitKey(text: String): Pair<String, String>? {
        var inSingle = false
        var inDouble = false
        var depth = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inDouble && c == '\\' -> i++
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                !inSingle && !inDouble && (c == '[' || c == '{') -> depth++
                !inSingle && !inDouble && (c == ']' || c == '}') -> depth--
                c == ':' && !inSingle && !inDouble && depth == 0 &&
                    (i == text.length - 1 || text[i + 1] == ' ') -> {
                    val key = text.substring(0, i)
                    if (key.isBlank()) return null
                    return key to text.substring(i + 1)
                }
            }
            i++
        }
        return null
    }

    private fun parseInline(text: String): Any? {
        val t = text.trim()
        return when {
            t.isEmpty() || t == "~" || t.equals("null", ignoreCase = true) -> null
            t.startsWith("[") && t.endsWith("]") ->
                splitFlow(t.substring(1, t.length - 1)).map { parseInline(it) }
            t.startsWith("{") && t.endsWith("}") -> {
                val out = LinkedHashMap<String, Any?>()
                for (entry in splitFlow(t.substring(1, t.length - 1))) {
                    val kv = splitKey(entry.trim()) ?: continue
                    out[unquote(kv.first.trim())] = parseInline(kv.second)
                }
                out
            }
            else -> unquote(t)
        }
    }

    /** 按顶层逗号拆 flow 内容（引号与嵌套括号内不拆）。 */
    private fun splitFlow(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val out = mutableListOf<String>()
        var depth = 0
        var inSingle = false
        var inDouble = false
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inDouble && c == '\\' -> i++
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                !inSingle && !inDouble && (c == '[' || c == '{') -> depth++
                !inSingle && !inDouble && (c == ']' || c == '}') -> depth--
                c == ',' && !inSingle && !inDouble && depth == 0 -> {
                    out += text.substring(start, i)
                    start = i + 1
                }
            }
            i++
        }
        out += text.substring(start)
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun unquote(text: String): String {
        val t = text.trim()
        if (t.length >= 2 && t.first() == '\'' && t.last() == '\'') {
            return t.substring(1, t.length - 1).replace("''", "'")
        }
        if (t.length >= 2 && t.first() == '"' && t.last() == '"') {
            val body = t.substring(1, t.length - 1)
            val sb = StringBuilder()
            var i = 0
            while (i < body.length) {
                val c = body[i]
                if (c == '\\' && i + 1 < body.length) {
                    when (val esc = body[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'u' -> {
                            val hex = body.substring(i + 2, minOf(i + 6, body.length))
                            val code = hex.toIntOrNull(16)
                            if (code != null && hex.length == 4) {
                                sb.append(code.toChar())
                                i += 4
                            } else {
                                sb.append("\\u")
                            }
                        }
                        else -> sb.append(esc)
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
        return t
    }
}
