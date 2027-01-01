package cc.tanin.qingyu.core.adapter.engine

import cc.tanin.qingyu.core.adapter.CoreAdapter
import cc.tanin.qingyu.core.adapter.CoreCapabilities
import cc.tanin.qingyu.core.adapter.CoreFeature
import cc.tanin.qingyu.core.adapter.HttpLayerSupport
import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.RenderOptions
import cc.tanin.qingyu.core.adapter.RenderResult
import cc.tanin.qingyu.core.adapter.ValidationIssue
import cc.tanin.qingyu.core.adapter.ValidationResult
import cc.tanin.qingyu.core.adapter.ValidationSeverity
import cc.tanin.qingyu.core.model.DnsEnhancedMode
import cc.tanin.qingyu.core.model.ListenerType
import cc.tanin.qingyu.core.model.LogLevel
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RoutingMode
import cc.tanin.qingyu.core.model.RuleSetBehavior
import cc.tanin.qingyu.core.model.RuleSetType
import cc.tanin.qingyu.core.model.TlsSpec
import cc.tanin.qingyu.core.model.TransportSpec

/**
 * 轻羽 · mihomo 核心适配器（M1，A-05）
 *
 * 基于 M0 契约把 [QingyuConfig] 渲染为 mihomo YAML：不改动现有
 * YamlExporter.kt，零 android.* / Compose 依赖。凡是 mihomo 无法
 * 表达或本适配器未建模的条目（不支持协议 / 传输层 / 规则类型、
 * 未知 extensions、指向已丢弃节点的引用等）一律写入 [LossReport]，
 * 不静默丢失；LossItem 只写节点名、协议与字段名，绝不写凭据值。
 *
 * dialer-proxy 经 extensions 透传：proxy / proxy-group 的
 * `extensions["dialer-proxy"]` 会渲染为同名字段，其余未知
 * extensions 记为 DROPPED 损失。
 */
class MihomoAdapter : CoreAdapter {

    override val capabilities: CoreCapabilities = CoreCapabilities(
        coreId = "mihomo",
        displayName = "mihomo",
        supportedProtocols = setOf(
            "shadowsocks", "vmess", "vless", "trojan", "hysteria2",
            "tuic", "socks5", "http", "wireguard",
            "anytls", "ssr", "hysteria", "snell",
        ),
        supportedGroupTypes = setOf(
            ProxyGroupType.SELECT,
            ProxyGroupType.URL_TEST,
            ProxyGroupType.FALLBACK,
            ProxyGroupType.LOAD_BALANCE,
            ProxyGroupType.RELAY,
        ),
        supportedRuleTypes = setOf(
            "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD", "DOMAIN-REGEX",
            "GEOSITE", "IP-CIDR", "IP-CIDR6", "IP-SUFFIX", "IP-ASN", "GEOIP",
            "SRC-GEOIP", "SRC-IP-CIDR", "SRC-IP-SUFFIX", "DST-PORT",
            "SRC-PORT", "IN-PORT", "IN-TYPE", "IN-USER", "IN-NAME",
            "PROCESS-PATH", "PROCESS-PATH-REGEX", "PROCESS-NAME",
            "PROCESS-NAME-REGEX", "UID", "NETWORK", "DSCP", "RULE-SET",
            "AND", "OR", "NOT", "SUB-RULE", "MATCH",
        ),
        supportedRuleSetBehaviors = setOf(
            RuleSetBehavior.DOMAIN,
            RuleSetBehavior.IP_CIDR,
            RuleSetBehavior.CLASSICAL,
        ),
        supportedDnsModes = setOf(
            DnsEnhancedMode.NORMAL,
            DnsEnhancedMode.FAKE_IP,
            DnsEnhancedMode.REDIR_HOST,
        ),
        supportedTransports = setOf("", "tcp", "ws", "grpc", "h2", "http", "httpupgrade"),
        features = setOf(
            CoreFeature.TUN,
            CoreFeature.FAKE_IP,
            CoreFeature.RULE_SET_HTTP,
            CoreFeature.RULE_SET_INLINE,
            CoreFeature.PROXY_PROVIDER_HTTP,
            CoreFeature.URL_TEST,
            CoreFeature.LOAD_BALANCE,
            CoreFeature.REALITY,
            CoreFeature.UDP,
            CoreFeature.IPV6,
            CoreFeature.EXTERNAL_CONTROLLER,
        ),
    )

    // ============================================================ validate

    override fun validate(config: QingyuConfig): ValidationResult {
        val issues = mutableListOf<ValidationIssue>()
        fun error(code: String, message: String, path: String = "") {
            issues += ValidationIssue(ValidationSeverity.ERROR, code, message, path)
        }
        fun warn(code: String, message: String, path: String = "") {
            issues += ValidationIssue(ValidationSeverity.WARNING, code, message, path)
        }

        if (config.proxies.isEmpty() && config.proxyGroups.isEmpty() &&
            config.proxyProviders.isEmpty()
        ) {
            error("config.empty", "配置没有任何节点、策略组或 proxy-provider")
        }

        val generalPorts = listOf(
            "mixedPort" to config.general.mixedPort,
            "socksPort" to config.general.socksPort,
            "httpPort" to config.general.httpPort,
            "redirPort" to config.general.redirPort,
            "tproxyPort" to config.general.tproxyPort,
        )
        for ((field, port) in generalPorts) {
            if (port !in 0..65535) {
                error("general.port", "端口超出 0..65535 范围", "general.$field")
            }
        }
        for (listener in config.listeners) {
            if (listener.name.isBlank()) {
                error("listener.name", "监听器名称为空", "listeners")
            }
            if (listener.port !in 0..65535) {
                error("listener.port", "监听端口超出 0..65535 范围", "listeners[${listener.name}]")
            }
        }

        // mihomo 中 proxies 与 proxy-groups 共用同一命名空间。
        val seenNames = mutableSetOf<String>()
        for (proxy in config.proxies) {
            val path = "proxies[${proxy.name}]"
            if (proxy.name.isBlank()) {
                error("proxy.name", "节点名称为空", "proxies")
            } else if (proxy !is ProxySpec.BuiltIn && !seenNames.add(proxy.name)) {
                error("proxy.duplicate-name", "节点 / 策略组名称重复", path)
            }
            if (proxy is ProxySpec.BuiltIn) continue
            if (proxy is ProxySpec.Unknown || !capabilities.supportsProtocol(proxy.type)) {
                warn("proxy.protocol", "mihomo 适配器不支持协议 ${proxy.type}，渲染时将丢弃", path)
                continue
            }
            val server = serverOf(proxy)
            val port = portOf(proxy)
            if (server != null && server.isBlank()) {
                error("proxy.server", "节点服务器地址为空", path)
            }
            if (port != null && port !in 1..65535) {
                error("proxy.port", "节点端口超出 1..65535 范围", path)
            }
            val transport = transportOf(proxy)
            if (transport != null && !capabilities.supportsTransport(transport.network)) {
                warn(
                    "proxy.transport",
                    "mihomo 适配器不支持传输层 ${transport.network}，渲染时将丢弃该节点",
                    path,
                )
            }
            when (proxy) {
                is ProxySpec.Shadowsocks -> {
                    if (proxy.cipher.isBlank()) warn("proxy.cipher", "Shadowsocks 未指定加密方式", path)
                    if (proxy.password.isBlank()) warn("proxy.password", "Shadowsocks 密码为空", path)
                }
                is ProxySpec.Vmess ->
                    if (proxy.uuid.isBlank()) warn("proxy.uuid", "VMess UUID 为空", path)
                is ProxySpec.Vless ->
                    if (proxy.uuid.isBlank()) warn("proxy.uuid", "VLESS UUID 为空", path)
                is ProxySpec.Trojan ->
                    if (proxy.password.isBlank()) warn("proxy.password", "Trojan 密码为空", path)
                is ProxySpec.Hysteria2 ->
                    if (proxy.password.isBlank()) warn("proxy.password", "Hysteria2 密码为空", path)
                is ProxySpec.Tuic ->
                    if (proxy.uuid.isBlank()) warn("proxy.uuid", "TUIC UUID 为空", path)
                is ProxySpec.WireGuard -> {
                    if (proxy.privateKey.isBlank()) warn("proxy.private-key", "WireGuard 私钥为空", path)
                    if (proxy.publicKey.isBlank()) warn("proxy.public-key", "WireGuard 公钥为空", path)
                }
                else -> Unit
            }
        }

        val groupNames = config.proxyGroups.map { it.name }.toSet()
        for (group in config.proxyGroups) {
            val path = "proxy-groups[${group.name}]"
            if (group.name.isBlank()) {
                error("proxy-group.name", "策略组名称为空", "proxy-groups")
            } else if (!seenNames.add(group.name)) {
                error("proxy.duplicate-name", "节点 / 策略组名称重复", path)
            }
            if (!capabilities.supportsGroupType(group.type)) {
                warn("proxy-group.type", "mihomo 不支持策略组类型 ${group.type}", path)
            }
            // include-all* 既可由 IR 的 includeAll 表达，也可能以
            // extensions 透传（include-all-proxies / include-all-providers）。
            val hasIncludeAll = group.includeAll || INCLUDE_ALL_EXTENSION_KEYS.any { key ->
                group.extensions[key]?.trim().equals("true", ignoreCase = true)
            }
            val hasDynamicMembers = group.use.isNotEmpty() || hasIncludeAll
            if (group.proxies.isEmpty() && !hasDynamicMembers) {
                warn("proxy-group.empty", "策略组没有成员节点也没有引用 proxy-provider", path)
            }
            // ADPT-170：自动策略组退化——url-test/fallback/load-balance
            // 没有可自动选择的节点池（成员为空，或唯一成员还是策略组），
            // 测速/故障转移/负载均衡都无从发挥，静默退化成直通。
            if (group.type in AUTO_GROUP_TYPES && !hasDynamicMembers &&
                (group.proxies.isEmpty() ||
                    (group.proxies.size == 1 && group.proxies.single() in groupNames))
            ) {
                warn(
                    "proxy-group.auto-degenerate",
                    "自动策略组退化：成员为空或唯一成员是策略组，无法自动选节点",
                    path,
                )
            }
            // ADPT-170：悬空 filter——mihomo 的 filter/exclude-filter 只过滤
            // use / include-all* 拉入的成员；两者皆无时 filter 被忽略，
            // 组实际成员与配置意图不一致却不报错。
            if ((group.filter.isNotBlank() || group.excludeFilter.isNotBlank()) &&
                !hasDynamicMembers
            ) {
                warn(
                    "proxy-group.dangling-filter",
                    "策略组带 filter/exclude-filter 但既无 use 也无 include-all*，mihomo 会忽略该过滤条件",
                    path,
                )
            }
            if (group.type != ProxyGroupType.SELECT && group.type != ProxyGroupType.RELAY &&
                group.url.isBlank()
            ) {
                warn("proxy-group.url", "测速类策略组未指定健康检查 URL", path)
            }
        }

        for (provider in config.proxyProviders) {
            if (provider.name.isBlank()) {
                error("proxy-provider.name", "proxy-provider 名称为空", "proxy-providers")
            }
            if (provider.type.trim().lowercase() !in PROVIDER_TYPES) {
                warn(
                    "proxy-provider.type",
                    "mihomo 不支持 proxy-provider 类型 ${provider.type}，渲染时将丢弃",
                    "proxy-providers[${provider.name}]",
                )
            }
        }

        for (ruleSet in config.ruleSets) {
            if (ruleSet.name.isBlank()) {
                error("rule-set.name", "rule-provider 名称为空", "rule-providers")
            }
            if (!capabilities.supportsRuleSetBehavior(ruleSet.behavior)) {
                warn(
                    "rule-set.behavior",
                    "mihomo 不支持规则集 behavior ${ruleSet.behavior}",
                    "rule-providers[${ruleSet.name}]",
                )
            }
        }

        for (rule in config.rules) {
            val path = "rules[${rule.type}]"
            if (rule.type.isBlank()) {
                error("rule.type", "规则类型为空", "rules")
                continue
            }
            if (HttpLayerSupport.isHttpLayerRuleType(rule.type)) {
                // MITM-156：USER-AGENT / URL-REGEX 由 HTTP 处理层执行，
                // 不写入 mihomo rules，也不再报丢弃；仅 payload 非法时提示边界。
                if (!HttpLayerSupport.isValidRulePayload(rule.type, rule.payload)) {
                    warn(
                        "rule.payload",
                        "${rule.type} payload 为空或正则非法，HTTP 处理层无法执行，渲染时将丢弃",
                        path,
                    )
                }
            } else if (!capabilities.supportsRuleType(rule.type)) {
                warn("rule.type", "mihomo 不支持规则类型 ${rule.type}，渲染时将丢弃", path)
            }
            if (rule.policy.isBlank()) {
                error("rule.policy", "规则未指定策略", path)
            }
            if (!rule.type.equals("MATCH", ignoreCase = true) &&
                !HttpLayerSupport.isHttpLayerRuleType(rule.type) && rule.payload.isBlank()
            ) {
                warn("rule.payload", "规则 payload 为空", path)
            }
        }

        if (config.dns.enabled) {
            if (!capabilities.supportsDnsMode(config.dns.enhancedMode)) {
                warn("dns.mode", "mihomo 不支持 DNS 模式 ${config.dns.enhancedMode}", "dns")
            }
            if (config.dns.enhancedMode == DnsEnhancedMode.FAKE_IP &&
                config.dns.fakeIpRange.isBlank()
            ) {
                warn("dns.fake-ip-range", "fake-ip 模式未指定 fake-ip-range，将用核心默认", "dns")
            }
        }

        return ValidationResult(issues)
    }

    // ============================================================ render

    override fun render(config: QingyuConfig, options: RenderOptions): RenderResult {
        val validation = validate(config)
        val built = buildYaml(config)
        val loss = LossReport(built.losses)

        if (!validation.isValid) {
            return RenderResult(
                content = null,
                format = FORMAT,
                lossReport = loss,
                validation = validation,
            )
        }
        if (options.strict && !loss.isEmpty) {
            return RenderResult(
                content = null,
                format = FORMAT,
                lossReport = loss,
                validation = validation + ValidationResult.error(
                    "render.strict-loss",
                    "strict 模式下存在 ${loss.items.size} 条转换损失，不产出配置",
                ),
            )
        }
        return RenderResult(
            content = built.yaml,
            format = FORMAT,
            lossReport = loss,
            validation = validation,
        )
    }

    // ============================================================ YAML 构建

    private class Built(val yaml: String, val losses: List<LossItem>)

    private fun buildYaml(config: QingyuConfig): Built {
        val losses = mutableListOf<LossItem>()
        val out = mutableListOf<String>()

        fun loss(
            severity: LossSeverity,
            code: String,
            sourceItem: String,
            reason: String,
            fallback: String = "",
        ) {
            losses += LossItem(severity, code, sourceItem, reason, fallback)
        }

        fun extensionLosses(
            owner: String,
            extensions: Map<String, String>,
            renderedKeys: Set<String>,
        ) {
            for (key in extensions.keys) {
                if (key !in renderedKeys) {
                    loss(
                        LossSeverity.DROPPED,
                        "extension.unsupported",
                        "$owner.extensions[$key]",
                        "mihomo 适配器未建模该扩展字段，渲染时丢弃（值不写入报告）",
                    )
                }
            }
        }

        // ---- 元信息以注释保留，不参与路由 ----
        val meta = config.metadata
        if (meta.name.isNotBlank()) out += "# ${comment(meta.name)}"
        if (meta.description.isNotBlank()) out += "# ${comment(meta.description)}"
        if (meta.sourceFormat.isNotBlank()) {
            out += "# source-format: ${comment(meta.sourceFormat)}"
        }
        if (meta.sourceVersion.isNotBlank() || meta.importedAtEpochMillis != 0L) {
            loss(
                LossSeverity.INFO,
                "metadata.unrendered",
                "metadata",
                "sourceVersion / importedAtEpochMillis 不参与 mihomo 路由，未渲染",
            )
        }
        extensionLosses("metadata", meta.extensions, emptySet())

        // ---- general ----
        val g = config.general
        if (g.mixedPort > 0) out += "mixed-port: ${g.mixedPort}"
        if (g.socksPort > 0) out += "socks-port: ${g.socksPort}"
        if (g.httpPort > 0) out += "port: ${g.httpPort}"
        if (g.redirPort > 0) out += "redir-port: ${g.redirPort}"
        if (g.tproxyPort > 0) out += "tproxy-port: ${g.tproxyPort}"
        out += "allow-lan: ${g.allowLan}"
        if (g.bindAddress.isNotBlank()) out += "bind-address: ${q(g.bindAddress)}"
        out += "mode: ${modeName(g.mode)}"
        out += "log-level: ${logLevelName(g.logLevel)}"
        out += "ipv6: ${g.ipv6}"
        if (g.tcpConcurrent) out += "tcp-concurrent: true"
        if (g.unifiedDelay) out += "unified-delay: true"
        if (g.externalController.isNotBlank()) {
            out += "external-controller: ${q(g.externalController)}"
        }
        for (key in GENERAL_EXTENSION_KEYS) {
            val value = g.extensions[key] ?: continue
            val asInt = value.toIntOrNull()
            out += if (asInt != null) "$key: $asInt" else "$key: ${q(value)}"
        }
        extensionLosses("general", g.extensions, GENERAL_EXTENSION_KEYS)

        // ---- listeners ----
        if (config.listeners.isNotEmpty()) {
            out += "listeners:"
            for (listener in config.listeners) {
                out += "  - name: ${q(listener.name)}"
                out += "    type: ${listenerTypeName(listener.type)}"
                if (listener.port > 0) out += "    port: ${listener.port}"
                if (listener.listen.isNotBlank()) out += "    listen: ${q(listener.listen)}"
                if (listener.proxy.isNotBlank()) out += "    proxy: ${q(listener.proxy)}"
                extensionLosses("listeners[${listener.name}]", listener.extensions, emptySet())
            }
        }

        // ---- tun ----
        if (config.tun.enabled) {
            val tun = config.tun
            out += "tun:"
            out += "  enable: true"
            if (tun.stack.isNotBlank()) out += "  stack: ${q(tun.stack)}"
            out += "  auto-route: ${tun.autoRoute}"
            out += "  auto-detect-interface: ${tun.autoDetectInterface}"
            if (tun.strictRoute) out += "  strict-route: true"
            if (tun.mtu > 0) out += "  mtu: ${tun.mtu}"
            if (tun.dnsHijack.isNotEmpty()) {
                out += "  dns-hijack:"
                tun.dnsHijack.forEach { out += "    - ${q(it)}" }
            }
            if (tun.excludePackages.isNotEmpty()) {
                out += "  exclude-package:"
                tun.excludePackages.forEach { out += "    - ${q(it)}" }
            }
            for (key in TUN_EXTENSION_KEYS) {
                val value = tun.extensions[key] ?: continue
                out += "  $key: ${q(value)}"
            }
            extensionLosses("tun", tun.extensions, TUN_EXTENSION_KEYS)
        } else if (config.tun.extensions.isNotEmpty()) {
            extensionLosses("tun", config.tun.extensions, emptySet())
        }

        // ---- dns ----
        if (config.dns.enabled) {
            val dns = config.dns
            out += "dns:"
            out += "  enable: true"
            out += "  ipv6: ${dns.ipv6}"
            if (dns.listen.isNotBlank()) out += "  listen: ${q(dns.listen)}"
            out += "  enhanced-mode: ${dnsModeName(dns.enhancedMode)}"
            if (dns.fakeIpRange.isNotBlank()) out += "  fake-ip-range: ${q(dns.fakeIpRange)}"
            stringList(out, "  ", "fake-ip-filter", dns.fakeIpFilter)
            stringList(out, "  ", "default-nameserver", dns.defaultNameserver)
            stringList(out, "  ", "nameserver", dns.nameserver)
            stringList(out, "  ", "fallback", dns.fallback)
            stringList(out, "  ", "proxy-server-nameserver", dns.proxyServerNameserver)
            if (dns.nameserverPolicy.isNotEmpty()) {
                out += "  nameserver-policy:"
                for ((pattern, servers) in dns.nameserverPolicy) {
                    out += "    ${q(pattern)}:"
                    servers.forEach { out += "      - ${q(it)}" }
                }
            }
            if (dns.respectRules) out += "  respect-rules: true"
            if (dns.useHosts) out += "  use-hosts: true"
            if (dns.hosts.isNotEmpty()) {
                out += "  hosts:"
                for ((host, target) in dns.hosts) {
                    out += "    ${q(host)}: ${q(target)}"
                }
            }
            for (key in DNS_EXTENSION_KEYS) {
                val value = dns.extensions[key] ?: continue
                out += "  $key: ${q(value)}"
            }
            extensionLosses("dns", dns.extensions, DNS_EXTENSION_KEYS)
        } else if (config.dns.extensions.isNotEmpty()) {
            extensionLosses("dns", config.dns.extensions, emptySet())
        }

        // ---- proxies ----
        val renderedProxyNames = mutableSetOf<String>()
        val proxyLines = mutableListOf<String>()
        for (proxy in config.proxies) {
            if (proxy is ProxySpec.BuiltIn) {
                val policy = proxy.policy.trim().uppercase()
                if (policy in BUILTIN_POLICIES && proxy.name == policy) {
                    // mihomo 内置策略，无需渲染条目，语义无损。
                } else {
                    loss(
                        LossSeverity.DROPPED,
                        "proxy.builtin-alias",
                        "${proxy.name} (builtin)",
                        "mihomo 内置策略无法别名，渲染时丢弃该别名",
                        "规则 / 策略组中直接引用内置策略名",
                    )
                }
                extensionLosses("proxies[${proxy.name}]", proxy.extensions, emptySet())
                continue
            }
            if (!capabilities.supportsProtocol(proxy.type)) {
                loss(
                    LossSeverity.UNSUPPORTED,
                    "proxy.protocol",
                    "${proxy.name} (${proxy.type})",
                    "mihomo 适配器不支持协议 ${proxy.type}",
                )
                continue
            }
            val transport = transportOf(proxy)
            if (transport != null && !capabilities.supportsTransport(transport.network)) {
                loss(
                    LossSeverity.UNSUPPORTED,
                    "proxy.transport",
                    "${proxy.name} (${proxy.type}/${transport.network})",
                    "mihomo 适配器不支持传输层 ${transport.network}，丢弃该节点",
                )
                continue
            }
            proxyLines += renderProxy(proxy, ::loss, ::extensionLosses)
            renderedProxyNames += proxy.name
        }
        if (proxyLines.isNotEmpty()) {
            out += "proxies:"
            out += proxyLines
        }

        // ---- proxy-providers ----
        val renderedProviderNames = mutableSetOf<String>()
        val providerLines = mutableListOf<String>()
        for (provider in config.proxyProviders) {
            val type = provider.type.trim().lowercase()
            if (type !in PROVIDER_TYPES) {
                loss(
                    LossSeverity.UNSUPPORTED,
                    "proxy-provider.type",
                    "${provider.name} ($type)",
                    "mihomo 不支持 proxy-provider 类型 $type",
                )
                continue
            }
            providerLines += "  ${q(provider.name)}:"
            providerLines += "    type: $type"
            if (provider.url.isNotBlank()) providerLines += "    url: ${q(provider.url)}"
            if (provider.path.isNotBlank()) providerLines += "    path: ${q(provider.path)}"
            if (provider.intervalSeconds > 0) {
                providerLines += "    interval: ${provider.intervalSeconds}"
            }
            if (provider.filter.isNotBlank()) {
                providerLines += "    filter: ${q(provider.filter)}"
            }
            if (provider.excludeFilter.isNotBlank()) {
                providerLines += "    exclude-filter: ${q(provider.excludeFilter)}"
            }
            if (provider.healthCheckUrl.isNotBlank() || provider.healthCheckIntervalSeconds > 0) {
                providerLines += "    health-check:"
                providerLines += "      enable: true"
                if (provider.healthCheckUrl.isNotBlank()) {
                    providerLines += "      url: ${q(provider.healthCheckUrl)}"
                }
                if (provider.healthCheckIntervalSeconds > 0) {
                    providerLines += "      interval: ${provider.healthCheckIntervalSeconds}"
                }
            }
            extensionLosses("proxy-providers[${provider.name}]", provider.extensions, emptySet())
            renderedProviderNames += provider.name
        }
        if (providerLines.isNotEmpty()) {
            out += "proxy-providers:"
            out += providerLines
        }

        // ---- proxy-groups ----
        val groupNames = config.proxyGroups.map { it.name }.toSet()
        val renderedGroupNames = mutableSetOf<String>()
        val groupLines = mutableListOf<String>()
        for (group in config.proxyGroups) {
            if (!capabilities.supportsGroupType(group.type)) {
                loss(
                    LossSeverity.UNSUPPORTED,
                    "proxy-group.type",
                    "${group.name} (${group.type})",
                    "mihomo 不支持策略组类型 ${group.type}",
                )
                continue
            }
            val members = mutableListOf<String>()
            for (member in group.proxies) {
                if (member in renderedProxyNames || member in groupNames ||
                    member.uppercase() in BUILTIN_POLICIES
                ) {
                    members += member
                } else {
                    loss(
                        LossSeverity.DROPPED,
                        "proxy-group.member",
                        "${group.name} -> $member",
                        "成员节点未渲染（不存在或已被丢弃），从策略组中移除",
                    )
                }
            }
            val uses = mutableListOf<String>()
            for (use in group.use) {
                if (use in renderedProviderNames) {
                    uses += use
                } else {
                    loss(
                        LossSeverity.DROPPED,
                        "proxy-group.use",
                        "${group.name} -> $use",
                        "引用的 proxy-provider 未渲染，从策略组中移除",
                    )
                }
            }
            groupLines += "  - name: ${q(group.name)}"
            groupLines += "    type: ${groupTypeName(group.type)}"
            if (members.isNotEmpty()) {
                groupLines += "    proxies:"
                members.forEach { groupLines += "      - ${q(it)}" }
            }
            if (uses.isNotEmpty()) {
                groupLines += "    use:"
                uses.forEach { groupLines += "      - ${q(it)}" }
            }
            if (group.url.isNotBlank()) groupLines += "    url: ${q(group.url)}"
            if (group.intervalSeconds > 0) {
                groupLines += "    interval: ${group.intervalSeconds}"
            }
            if (group.tolerance > 0) groupLines += "    tolerance: ${group.tolerance}"
            if (group.lazy) groupLines += "    lazy: true"
            if (group.includeAll) groupLines += "    include-all: true"
            // ADPT-170：include-all-proxies / include-all-providers 经
            // extensions 透传时原样渲染，不静默丢弃（IR 暂无独立字段）。
            val renderedIncludeVariants = INCLUDE_ALL_EXTENSION_KEYS.filter { key ->
                key != "include-all" &&
                    group.extensions[key]?.trim().equals("true", ignoreCase = true)
            }
            renderedIncludeVariants.forEach { key -> groupLines += "    $key: true" }
            if (group.strategy.isNotBlank()) groupLines += "    strategy: ${q(group.strategy)}"
            if (group.filter.isNotBlank()) groupLines += "    filter: ${q(group.filter)}"
            if (group.excludeFilter.isNotBlank()) {
                groupLines += "    exclude-filter: ${q(group.excludeFilter)}"
            }
            if (group.hidden) groupLines += "    hidden: true"
            if (group.icon.isNotBlank()) groupLines += "    icon: ${q(group.icon)}"
            group.extensions["dialer-proxy"]?.takeIf { it.isNotBlank() }?.let {
                groupLines += "    dialer-proxy: ${q(it)}"
            }
            extensionLosses(
                "proxy-groups[${group.name}]",
                group.extensions,
                setOf("dialer-proxy") + renderedIncludeVariants,
            )
            renderedGroupNames += group.name
        }
        if (groupLines.isNotEmpty()) {
            out += "proxy-groups:"
            out += groupLines
        }

        // ---- rule-providers ----
        val ruleSetLines = mutableListOf<String>()
        for (ruleSet in config.ruleSets) {
            if (!capabilities.supportsRuleSetBehavior(ruleSet.behavior)) {
                loss(
                    LossSeverity.UNSUPPORTED,
                    "rule-set.behavior",
                    "${ruleSet.name} (${ruleSet.behavior})",
                    "mihomo 不支持规则集 behavior ${ruleSet.behavior}",
                )
                continue
            }
            ruleSetLines += "  ${q(ruleSet.name)}:"
            ruleSetLines += "    type: ${ruleSetTypeName(ruleSet.type)}"
            ruleSetLines += "    behavior: ${ruleSetBehaviorName(ruleSet.behavior)}"
            if (ruleSet.url.isNotBlank()) ruleSetLines += "    url: ${q(ruleSet.url)}"
            if (ruleSet.path.isNotBlank()) ruleSetLines += "    path: ${q(ruleSet.path)}"
            if (ruleSet.intervalSeconds > 0) {
                ruleSetLines += "    interval: ${ruleSet.intervalSeconds}"
            }
            if (ruleSet.format.isNotBlank()) {
                ruleSetLines += "    format: ${q(ruleSet.format)}"
            }
            if (ruleSet.proxy.isNotBlank()) ruleSetLines += "    proxy: ${q(ruleSet.proxy)}"
            if (ruleSet.payload.isNotEmpty()) {
                ruleSetLines += "    payload:"
                ruleSet.payload.forEach { ruleSetLines += "      - ${q(it)}" }
            }
            extensionLosses("rule-providers[${ruleSet.name}]", ruleSet.extensions, emptySet())
        }
        if (ruleSetLines.isNotEmpty()) {
            out += "rule-providers:"
            out += ruleSetLines
        }

        // ---- rules ----
        val ruleLines = mutableListOf<String>()
        // MITM-156：HTTP 处理层条目以注释保留在渲染结果里（供接线层
        // 解析回 HttpLayerRule），不写成 mihomo 规则行——内核不支持
        // USER-AGENT / URL-REGEX，写进去只会刷 unsupported 警告。
        val httpLayerComments = mutableListOf<String>()
        val knownPolicies = renderedProxyNames + renderedGroupNames + BUILTIN_POLICIES
        for (rule in config.rules) {
            val type = CoreCapabilities.normalizeRuleType(rule.type)
            val policyKnown = rule.policy in knownPolicies ||
                HttpLayerSupport.isLocalRejectPolicy(rule.policy)
            if (HttpLayerSupport.isHttpLayerRuleType(type)) {
                if (!HttpLayerSupport.isValidRulePayload(type, rule.payload)) {
                    loss(
                        LossSeverity.DROPPED,
                        "rule.payload",
                        "$type -> ${rule.policy}",
                        "$type payload 为空或正则非法，HTTP 处理层无法执行",
                    )
                    continue
                }
                if (rule.policy.isBlank() || !policyKnown) {
                    loss(
                        LossSeverity.DROPPED,
                        "rule.policy",
                        "$type -> ${rule.policy}",
                        "规则策略未渲染（不存在或已被丢弃），HTTP 处理层无从选路",
                    )
                    continue
                }
                val preserved = (listOf(type, rule.payload, rule.policy) + rule.options)
                    .joinToString(",")
                httpLayerComments += "# qingyu-http-layer: ${comment(preserved)}"
                loss(
                    LossSeverity.INFO,
                    LossReport.HTTP_LAYER_RULE_CODE,
                    "$type -> ${rule.policy}",
                    "$type 规则不写入 mihomo rules，${HttpLayerSupport.BOUNDARY_NOTE}",
                    "渲染结果注释中保留原文供 HTTP 处理层接线",
                )
                extensionLosses("rules[$type]", rule.extensions, emptySet())
                continue
            }
            if (!capabilities.supportsRuleType(type)) {
                loss(
                    LossSeverity.DROPPED,
                    "rule.type",
                    "$type -> ${rule.policy}",
                    "mihomo 不支持规则类型 $type",
                )
                continue
            }
            if (rule.policy.isNotBlank() && !policyKnown) {
                loss(
                    LossSeverity.DROPPED,
                    "rule.policy",
                    "$type -> ${rule.policy}",
                    "规则策略未渲染（不存在或已被丢弃），丢弃该规则以保持 YAML 合规",
                )
                continue
            }
            // reject 家族策略（REJECT-TINYGIF / REJECT-200 / REJECT-DICT 等）：
            // HTTP 处理层可本地伪造应答；mihomo 侧折叠为 REJECT 兜底，
            // 不再整条丢弃。REJECT 本身是内置策略，无需说明。
            val foldedPolicy = if (HttpLayerSupport.isLocalRejectPolicy(rule.policy) &&
                !rule.policy.equals("REJECT", ignoreCase = true)
            ) {
                val preserved = (listOf(type, rule.payload, rule.policy) + rule.options)
                    .joinToString(",")
                httpLayerComments += "# qingyu-http-layer: ${comment(preserved)}"
                loss(
                    LossSeverity.APPROXIMATED,
                    LossReport.HTTP_LAYER_POLICY_CODE,
                    "$type -> ${rule.policy}",
                    "${rule.policy} 伪造应答${HttpLayerSupport.BOUNDARY_NOTE}；" +
                        "mihomo 侧折叠为 REJECT 兜底（非白名单 HTTPS 只有拒绝、无伪造体）",
                    "渲染结果注释中保留原文供 HTTP 处理层接线",
                )
                "REJECT"
            } else {
                rule.policy
            }
            val rendered = if (type == "MATCH") {
                (listOf(type, foldedPolicy) + rule.options).joinToString(",")
            } else {
                (listOf(type, rule.payload, foldedPolicy) + rule.options).joinToString(",")
            }
            ruleLines += "  - ${q(rendered)}"
            extensionLosses("rules[$type]", rule.extensions, emptySet())
        }
        if (ruleLines.isNotEmpty()) {
            out += "rules:"
            out += ruleLines
        }
        if (httpLayerComments.isNotEmpty()) {
            out += "# HTTP 处理层条目（MITM-156）：${HttpLayerSupport.BOUNDARY_NOTE}"
            out += httpLayerComments
        }

        extensionLosses("config", config.extensions, emptySet())

        return Built(out.joinToString("\n") + "\n", losses)
    }

    private fun renderProxy(
        proxy: ProxySpec,
        loss: (LossSeverity, String, String, String, String) -> Unit,
        extensionLosses: (String, Map<String, String>, Set<String>) -> Unit,
    ): List<String> {
        val lines = mutableListOf<String>()
        lines += "  - name: ${q(proxy.name)}"
        when (proxy) {
            is ProxySpec.Shadowsocks -> {
                lines += "    type: ss"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.cipher.isNotBlank()) lines += "    cipher: ${q(proxy.cipher)}"
                if (proxy.password.isNotBlank()) lines += "    password: ${q(proxy.password)}"
                lines += "    udp: ${proxy.udp}"
                if (proxy.plugin.isNotBlank()) {
                    val rawPlugin = proxy.plugin.trim()
                    val normPlugin = if (rawPlugin.equals("obfs-local", ignoreCase = true) || rawPlugin.equals("simple-obfs", ignoreCase = true)) "obfs" else rawPlugin
                    lines += "    plugin: ${q(normPlugin)}"
                    val opts = parsePluginOpts(proxy.pluginOpts)
                    if (opts.isNotEmpty()) {
                        lines += "    plugin-opts:"
                        for ((key, value) in opts) {
                            val nk = if (normPlugin == "obfs") when (key.lowercase()) {
                                "obfs" -> "mode"
                                "obfs-host" -> "host"
                                else -> key
                            } else key
                            val formatted = if (value.equals("true", ignoreCase = true) || value.equals("false", ignoreCase = true)) value.lowercase() else q(value)
                            lines += "      $nk: $formatted"
                        }
                    } else if (proxy.pluginOpts.isNotBlank()) {
                        loss(
                            LossSeverity.APPROXIMATED,
                            "proxy.plugin-opts",
                            "${proxy.name} (shadowsocks)",
                            "pluginOpts 不是 key=value 形态，无法渲染为 plugin-opts 映射",
                            "保留 plugin 本身，丢弃 plugin-opts",
                        )
                    }
                } else if (proxy.pluginOpts.isNotBlank()) {
                    loss(
                        LossSeverity.DROPPED,
                        "proxy.plugin-opts",
                        "${proxy.name} (shadowsocks)",
                        "未指定 plugin 却带有 pluginOpts，渲染时丢弃",
                        "",
                    )
                }
            }
            is ProxySpec.Vmess -> {
                lines += "    type: vmess"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.uuid.isNotBlank()) lines += "    uuid: ${q(proxy.uuid)}"
                lines += "    alterId: ${proxy.alterId}"
                lines += "    cipher: ${q(proxy.cipher)}"
                lines += "    udp: ${proxy.udp}"
                lines += tlsLines(proxy.tls, serverNameKey = "servername")
                lines += transportLines(proxy.transport)
            }
            is ProxySpec.Vless -> {
                lines += "    type: vless"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.uuid.isNotBlank()) lines += "    uuid: ${q(proxy.uuid)}"
                if (proxy.flow.isNotBlank()) lines += "    flow: ${q(proxy.flow)}"
                lines += "    udp: ${proxy.udp}"
                lines += tlsLines(proxy.tls, serverNameKey = "servername")
                lines += transportLines(proxy.transport)
            }
            is ProxySpec.Trojan -> {
                lines += "    type: trojan"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.password.isNotBlank()) lines += "    password: ${q(proxy.password)}"
                lines += "    udp: ${proxy.udp}"
                lines += tlsLines(proxy.tls, serverNameKey = "sni")
                lines += transportLines(proxy.transport)
            }
            is ProxySpec.Hysteria2 -> {
                lines += "    type: hysteria2"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.ports.isNotBlank()) lines += "    ports: ${q(proxy.ports)}"
                if (proxy.hopIntervalSeconds > 0) {
                    lines += "    hop-interval: ${proxy.hopIntervalSeconds}"
                }
                if (proxy.password.isNotBlank()) lines += "    password: ${q(proxy.password)}"
                if (proxy.obfs.isNotBlank()) lines += "    obfs: ${q(proxy.obfs)}"
                if (proxy.obfsPassword.isNotBlank()) {
                    lines += "    obfs-password: ${q(proxy.obfsPassword)}"
                }
                if (proxy.bandwidthUp.isNotBlank()) lines += "    up: ${q(proxy.bandwidthUp)}"
                if (proxy.bandwidthDown.isNotBlank()) {
                    lines += "    down: ${q(proxy.bandwidthDown)}"
                }
                lines += tlsLines(proxy.tls, serverNameKey = "sni")
            }
            is ProxySpec.Tuic -> {
                lines += "    type: tuic"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.uuid.isNotBlank()) lines += "    uuid: ${q(proxy.uuid)}"
                if (proxy.password.isNotBlank()) lines += "    password: ${q(proxy.password)}"
                if (proxy.congestionControl.isNotBlank()) {
                    lines += "    congestion-controller: ${q(proxy.congestionControl)}"
                }
                if (proxy.udpRelayMode.isNotBlank()) {
                    lines += "    udp-relay-mode: ${q(proxy.udpRelayMode)}"
                }
                lines += tlsLines(proxy.tls, serverNameKey = "sni")
            }
            is ProxySpec.Socks5 -> {
                lines += "    type: socks5"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.username.isNotBlank()) lines += "    username: ${q(proxy.username)}"
                if (proxy.password.isNotBlank()) lines += "    password: ${q(proxy.password)}"
                lines += "    udp: ${proxy.udp}"
                lines += tlsLines(proxy.tls, serverNameKey = "sni")
            }
            is ProxySpec.Http -> {
                lines += "    type: http"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.username.isNotBlank()) lines += "    username: ${q(proxy.username)}"
                if (proxy.password.isNotBlank()) lines += "    password: ${q(proxy.password)}"
                lines += tlsLines(proxy.tls, serverNameKey = "sni")
            }
            is ProxySpec.WireGuard -> {
                lines += "    type: wireguard"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.privateKey.isNotBlank()) {
                    lines += "    private-key: ${q(proxy.privateKey)}"
                }
                if (proxy.publicKey.isNotBlank()) {
                    lines += "    public-key: ${q(proxy.publicKey)}"
                }
                if (proxy.preSharedKey.isNotBlank()) {
                    lines += "    pre-shared-key: ${q(proxy.preSharedKey)}"
                }
                if (proxy.ip.isNotBlank()) lines += "    ip: ${q(proxy.ip)}"
                if (proxy.ipv6.isNotBlank()) lines += "    ipv6: ${q(proxy.ipv6)}"
                if (proxy.reserved.isNotEmpty()) {
                    lines += "    reserved: [${proxy.reserved.joinToString(", ")}]"
                }
                if (proxy.mtu > 0) lines += "    mtu: ${proxy.mtu}"
                lines += "    udp: ${proxy.udp}"
            }
            is ProxySpec.AnyTls -> {
                lines += "    type: anytls"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                lines += "    password: ${q(proxy.password)}"
                lines += "    udp: ${proxy.udp}"
                lines += tlsLines(proxy.tls.copy(enabled = false), serverNameKey = "sni")
            }
            is ProxySpec.ShadowsocksR -> {
                lines += "    type: ssr"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                lines += "    cipher: ${q(proxy.cipher)}"
                lines += "    password: ${q(proxy.password)}"
                lines += "    protocol: ${q(proxy.protocol.ifBlank { "origin" })}"
                if (proxy.protocolParam.isNotBlank()) lines += "    protocol-param: ${q(proxy.protocolParam)}"
                lines += "    obfs: ${q(proxy.obfs.ifBlank { "plain" })}"
                if (proxy.obfsParam.isNotBlank()) lines += "    obfs-param: ${q(proxy.obfsParam)}"
                lines += "    udp: ${proxy.udp}"
            }
            is ProxySpec.Hysteria -> {
                lines += "    type: hysteria"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                if (proxy.authStr.isNotBlank()) lines += "    auth-str: ${q(proxy.authStr)}"
                if (proxy.bandwidthUp.isNotBlank()) lines += "    up: ${q(proxy.bandwidthUp)}"
                if (proxy.bandwidthDown.isNotBlank()) lines += "    down: ${q(proxy.bandwidthDown)}"
                if (proxy.obfs.isNotBlank()) lines += "    obfs: ${q(proxy.obfs)}"
                if (proxy.protocol.isNotBlank()) lines += "    protocol: ${q(proxy.protocol)}"
                lines += tlsLines(proxy.tls.copy(enabled = false), serverNameKey = "sni")
            }
            is ProxySpec.Snell -> {
                lines += "    type: snell"
                lines += "    server: ${q(proxy.server)}"
                lines += "    port: ${proxy.port}"
                lines += "    psk: ${q(proxy.psk)}"
                if (proxy.version > 0) lines += "    version: ${proxy.version}"
                if (proxy.obfs.isNotBlank()) {
                    lines += "    obfs-opts:"
                    lines += "      mode: ${q(proxy.obfs)}"
                    if (proxy.obfsHost.isNotBlank()) lines += "      host: ${q(proxy.obfsHost)}"
                }
                lines += "    udp: ${proxy.udp}"
            }
            is ProxySpec.BuiltIn, is ProxySpec.Unknown -> Unit // 调用方已处理
        }
        val tfo = when (proxy) {
            is ProxySpec.Shadowsocks -> proxy.tfo
            is ProxySpec.Vmess -> proxy.tfo
            is ProxySpec.Vless -> proxy.tfo
            is ProxySpec.Trojan -> proxy.tfo
            is ProxySpec.Hysteria2 -> proxy.tfo
            is ProxySpec.Tuic -> proxy.tfo
            is ProxySpec.Socks5 -> proxy.tfo
            is ProxySpec.Http -> proxy.tfo
            is ProxySpec.WireGuard -> proxy.tfo
            is ProxySpec.AnyTls -> proxy.tfo
            is ProxySpec.ShadowsocksR -> proxy.tfo
            is ProxySpec.Hysteria -> proxy.tfo
            is ProxySpec.Snell -> proxy.tfo
            is ProxySpec.BuiltIn, is ProxySpec.Unknown -> false
        }
        if (tfo) lines += "    tfo: true"
        for (key in PROXY_EXTENSION_KEYS) {
            val value = proxy.extensions[key] ?: continue
            if (value.isNotBlank()) lines += "    $key: ${q(value)}"
        }
        extensionLosses("proxies[${proxy.name}]", proxy.extensions, PROXY_EXTENSION_KEYS)
        val tls = when (proxy) {
            is ProxySpec.Vmess -> proxy.tls
            is ProxySpec.Vless -> proxy.tls
            is ProxySpec.Trojan -> proxy.tls
            is ProxySpec.Hysteria2 -> proxy.tls
            is ProxySpec.Tuic -> proxy.tls
            is ProxySpec.Socks5 -> proxy.tls
            is ProxySpec.Http -> proxy.tls
            is ProxySpec.AnyTls -> proxy.tls
            is ProxySpec.Hysteria -> proxy.tls
            else -> null
        }
        if (tls != null) {
            extensionLosses("proxies[${proxy.name}].tls", tls.extensions, emptySet())
        }
        val transport = transportOf(proxy)
        if (transport != null) {
            extensionLosses(
                "proxies[${proxy.name}].transport",
                transport.extensions,
                emptySet(),
            )
        }
        return lines
    }

    private fun tlsLines(tls: TlsSpec, serverNameKey: String): List<String> {
        val lines = mutableListOf<String>()
        if (tls.enabled) lines += "    tls: true"
        if (tls.serverName.isNotBlank()) lines += "    $serverNameKey: ${q(tls.serverName)}"
        if (tls.alpn.isNotEmpty()) {
            lines += "    alpn:"
            tls.alpn.forEach { lines += "      - ${q(it)}" }
        }
        if (tls.skipCertVerify) lines += "    skip-cert-verify: true"
        if (tls.fingerprint.isNotBlank()) {
            lines += "    client-fingerprint: ${q(tls.fingerprint)}"
        }
        if (tls.realityPublicKey.isNotBlank() || tls.realityShortId.isNotBlank()) {
            lines += "    reality-opts:"
            if (tls.realityPublicKey.isNotBlank()) {
                lines += "      public-key: ${q(tls.realityPublicKey)}"
            }
            if (tls.realityShortId.isNotBlank()) {
                lines += "      short-id: ${q(tls.realityShortId)}"
            }
        }
        return lines
    }

    private fun transportLines(transport: TransportSpec): List<String> {
        val network = transport.network.trim().lowercase()
        if (network.isEmpty() || network == "tcp") return emptyList()
        val lines = mutableListOf<String>()
        lines += "    network: $network"
        when (network) {
            "ws", "httpupgrade" -> {
                lines += "    ws-opts:"
                if (transport.path.isNotBlank()) lines += "      path: ${q(transport.path)}"
                val headers = transport.headers.toMutableMap()
                if (transport.host.isNotBlank() && headers.keys.none { it.equals("Host", true) }) {
                    headers["Host"] = transport.host
                }
                if (headers.isNotEmpty()) {
                    lines += "      headers:"
                    for ((key, value) in headers) lines += "        ${q(key)}: ${q(value)}"
                }
                if (network == "httpupgrade") {
                    lines += "      v2ray-http-upgrade: true"
                }
            }
            "grpc" -> {
                if (transport.serviceName.isNotBlank()) {
                    lines += "    grpc-opts:"
                    lines += "      grpc-service-name: ${q(transport.serviceName)}"
                }
            }
            "h2" -> {
                lines += "    h2-opts:"
                if (transport.host.isNotBlank()) {
                    lines += "      host:"
                    lines += "        - ${q(transport.host)}"
                }
                if (transport.path.isNotBlank()) lines += "      path: ${q(transport.path)}"
            }
            "http" -> {
                lines += "    http-opts:"
                if (transport.path.isNotBlank()) {
                    lines += "      path:"
                    lines += "        - ${q(transport.path)}"
                }
                val headers = transport.headers.toMutableMap()
                if (transport.host.isNotBlank() && headers.keys.none { it.equals("Host", true) }) {
                    headers["Host"] = transport.host
                }
                if (headers.isNotEmpty()) {
                    lines += "      headers:"
                    for ((key, value) in headers) {
                        lines += "        ${q(key)}:"
                        lines += "          - ${q(value)}"
                    }
                }
            }
        }
        return lines
    }

    // ============================================================ 辅助

    private fun serverOf(proxy: ProxySpec): String? = when (proxy) {
        is ProxySpec.Shadowsocks -> proxy.server
        is ProxySpec.Vmess -> proxy.server
        is ProxySpec.Vless -> proxy.server
        is ProxySpec.Trojan -> proxy.server
        is ProxySpec.Hysteria2 -> proxy.server
        is ProxySpec.Tuic -> proxy.server
        is ProxySpec.Socks5 -> proxy.server
        is ProxySpec.Http -> proxy.server
        is ProxySpec.WireGuard -> proxy.server
        is ProxySpec.AnyTls -> proxy.server
        is ProxySpec.ShadowsocksR -> proxy.server
        is ProxySpec.Hysteria -> proxy.server
        is ProxySpec.Snell -> proxy.server
        is ProxySpec.BuiltIn, is ProxySpec.Unknown -> null
    }

    private fun portOf(proxy: ProxySpec): Int? = when (proxy) {
        is ProxySpec.Shadowsocks -> proxy.port
        is ProxySpec.Vmess -> proxy.port
        is ProxySpec.Vless -> proxy.port
        is ProxySpec.Trojan -> proxy.port
        is ProxySpec.Hysteria2 -> proxy.port
        is ProxySpec.Tuic -> proxy.port
        is ProxySpec.Socks5 -> proxy.port
        is ProxySpec.Http -> proxy.port
        is ProxySpec.WireGuard -> proxy.port
        is ProxySpec.AnyTls -> proxy.port
        is ProxySpec.ShadowsocksR -> proxy.port
        is ProxySpec.Hysteria -> proxy.port
        is ProxySpec.Snell -> proxy.port
        is ProxySpec.BuiltIn, is ProxySpec.Unknown -> null
    }

    private fun transportOf(proxy: ProxySpec): TransportSpec? = when (proxy) {
        is ProxySpec.Vmess -> proxy.transport
        is ProxySpec.Vless -> proxy.transport
        is ProxySpec.Trojan -> proxy.transport
        else -> null
    }

    private fun parsePluginOpts(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val opts = linkedMapOf<String, String>()
        for (part in raw.split(';', ',')) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val eq = trimmed.indexOf('=')
            if (eq <= 0) return emptyMap()
            opts[trimmed.substring(0, eq).trim()] = trimmed.substring(eq + 1).trim()
        }
        return opts
    }

    private fun stringList(
        out: MutableList<String>,
        indent: String,
        key: String,
        values: List<String>,
    ) {
        if (values.isEmpty()) return
        out += "$indent$key:"
        values.forEach { out += "$indent  - ${q(it)}" }
    }

    private fun modeName(mode: RoutingMode): String = when (mode) {
        RoutingMode.RULE -> "rule"
        RoutingMode.GLOBAL -> "global"
        RoutingMode.DIRECT -> "direct"
    }

    private fun logLevelName(level: LogLevel): String = when (level) {
        LogLevel.SILENT -> "silent"
        LogLevel.ERROR -> "error"
        LogLevel.WARNING -> "warning"
        LogLevel.INFO -> "info"
        LogLevel.DEBUG -> "debug"
    }

    private fun listenerTypeName(type: ListenerType): String = when (type) {
        ListenerType.MIXED -> "mixed"
        ListenerType.SOCKS -> "socks"
        ListenerType.HTTP -> "http"
        ListenerType.REDIR -> "redir"
        ListenerType.TPROXY -> "tproxy"
        ListenerType.TUN -> "tun"
    }

    private fun dnsModeName(mode: DnsEnhancedMode): String = when (mode) {
        DnsEnhancedMode.NORMAL -> "normal"
        DnsEnhancedMode.FAKE_IP -> "fake-ip"
        DnsEnhancedMode.REDIR_HOST -> "redir-host"
    }

    private fun groupTypeName(type: ProxyGroupType): String = when (type) {
        ProxyGroupType.SELECT -> "select"
        ProxyGroupType.URL_TEST -> "url-test"
        ProxyGroupType.FALLBACK -> "fallback"
        ProxyGroupType.LOAD_BALANCE -> "load-balance"
        ProxyGroupType.RELAY -> "relay"
    }

    private fun ruleSetTypeName(type: RuleSetType): String = when (type) {
        RuleSetType.HTTP -> "http"
        RuleSetType.FILE -> "file"
        RuleSetType.INLINE -> "inline"
    }

    private fun ruleSetBehaviorName(behavior: RuleSetBehavior): String = when (behavior) {
        RuleSetBehavior.DOMAIN -> "domain"
        RuleSetBehavior.IP_CIDR -> "ipcidr"
        RuleSetBehavior.CLASSICAL -> "classical"
    }

    /** YAML 双引号字符串：转义反斜杠、引号与控制字符。 */
    private fun q(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** 注释单行化：去掉换行，避免元信息注入额外 YAML 行。 */
    private fun comment(value: String): String =
        value.replace(Regex("\\s+"), " ").trim()

    companion object {
        const val FORMAT: String = "mihomo-yaml"

        private val BUILTIN_POLICIES = setOf(
            "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
        )
        private val PROVIDER_TYPES = setOf("http", "file", "inline")
        private val AUTO_GROUP_TYPES = setOf(
            ProxyGroupType.URL_TEST,
            ProxyGroupType.FALLBACK,
            ProxyGroupType.LOAD_BALANCE,
        )
        private val INCLUDE_ALL_EXTENSION_KEYS = setOf(
            "include-all", "include-all-proxies", "include-all-providers",
        )
        private val PROXY_EXTENSION_KEYS = setOf("dialer-proxy", "interface-name", "ip-version")
        private val GENERAL_EXTENSION_KEYS = setOf(
            "find-process-mode", "global-client-fingerprint",
            "keep-alive-idle", "keep-alive-interval",
        )
        private val TUN_EXTENSION_KEYS = setOf("device", "inet4-address", "inet6-address")
        private val DNS_EXTENSION_KEYS = setOf("fake-ip-filter-mode", "cache-algorithm")
    }
}
