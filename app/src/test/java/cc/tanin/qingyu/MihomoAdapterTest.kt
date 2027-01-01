package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.CoreFeature
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.RenderOptions
import cc.tanin.qingyu.core.adapter.engine.MihomoAdapter
import cc.tanin.qingyu.core.adapter.importer.ClashYamlImporter
import cc.tanin.qingyu.core.model.ConfigMetadata
import cc.tanin.qingyu.core.model.DnsEnhancedMode
import cc.tanin.qingyu.core.model.DnsSpec
import cc.tanin.qingyu.core.model.GeneralSettings
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxyProviderSpec
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSetBehavior
import cc.tanin.qingyu.core.model.RuleSetSpec
import cc.tanin.qingyu.core.model.RuleSetType
import cc.tanin.qingyu.core.model.RuleSpec
import cc.tanin.qingyu.core.model.TlsSpec
import cc.tanin.qingyu.core.model.TransportSpec
import cc.tanin.qingyu.core.model.TunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A-05 MihomoAdapter 测试：能力声明、YAML 渲染、validate() 与
 * LossReport（不支持项零静默丢失、敏感值不进报告）。
 * 样例一律 example.com / example.invalid 占位，不含真实凭据。
 */
class MihomoAdapterTest {

    private val adapter = MihomoAdapter()

    private fun sampleConfig(): QingyuConfig = QingyuConfig(
        metadata = ConfigMetadata(name = "sample", sourceFormat = "uri-list"),
        general = GeneralSettings(mixedPort = 7890, externalController = "127.0.0.1:9090"),
        tun = TunSpec(enabled = true, stack = "mixed", autoRoute = true),
        dns = DnsSpec(
            enabled = true,
            enhancedMode = DnsEnhancedMode.FAKE_IP,
            fakeIpRange = "198.18.0.1/16",
            nameserver = listOf("https://dns.example.com/dns-query"),
        ),
        proxies = listOf(
            ProxySpec.Vless(
                name = "HK-1",
                server = "hk1.example.com",
                port = 443,
                uuid = "00000000-0000-0000-0000-000000000001",
                flow = "xtls-rprx-vision",
                tls = TlsSpec(
                    enabled = true,
                    serverName = "hk1.example.com",
                    realityPublicKey = "example-public-key",
                    realityShortId = "abcd",
                ),
                transport = TransportSpec(network = "ws", path = "/ws", host = "hk1.example.com"),
                extensions = mapOf("dialer-proxy" to "JP-1"),
            ),
            ProxySpec.Shadowsocks(
                name = "JP-1",
                server = "jp1.example.com",
                port = 8388,
                cipher = "aes-128-gcm",
                password = "example-password",
            ),
            ProxySpec.BuiltIn(name = "DIRECT", policy = "DIRECT"),
        ),
        proxyGroups = listOf(
            ProxyGroupSpec(
                name = "PROXY",
                type = ProxyGroupType.URL_TEST,
                proxies = listOf("HK-1", "JP-1"),
                url = "https://www.example.com/generate_204",
                intervalSeconds = 300,
            ),
        ),
        proxyProviders = listOf(
            ProxyProviderSpec(
                name = "sub-a",
                type = "http",
                url = "https://provider.example.com/sub.yaml",
                intervalSeconds = 3600,
            ),
        ),
        rules = listOf(
            RuleSpec(type = "DOMAIN-SUFFIX", payload = "example.com", policy = "PROXY"),
            RuleSpec(type = "RULE-SET", payload = "cn-domain", policy = "DIRECT"),
            RuleSpec(type = "MATCH", policy = "PROXY"),
        ),
        ruleSets = listOf(
            RuleSetSpec(
                name = "cn-domain",
                type = RuleSetType.HTTP,
                behavior = RuleSetBehavior.DOMAIN,
                url = "https://rules.example.com/cn.yaml",
            ),
        ),
    )

    // ============================================================ capabilities

    @Test fun capabilitiesDeclareMihomoSurface() {
        val caps = adapter.capabilities
        assertEquals("mihomo", caps.coreId)
        for (protocol in listOf(
            "shadowsocks", "vmess", "vless", "trojan", "hysteria2",
            "tuic", "socks5", "http", "wireguard",
        )) {
            assertTrue(protocol, caps.supportsProtocol(protocol))
        }
        assertTrue(caps.supportsProtocol("ss"))
        assertTrue(caps.supportsProtocol("hy2"))
        assertFalse(caps.supportsProtocol("future-proto"))
        assertTrue(caps.supportsGroupType(ProxyGroupType.URL_TEST))
        assertTrue(caps.supportsGroupType(ProxyGroupType.LOAD_BALANCE))
        assertTrue(caps.supportsRuleType("DOMAIN-SUFFIX"))
        assertTrue(caps.supportsRuleType("RULE-SET"))
        assertTrue(caps.supportsRuleType("MATCH"))
        assertFalse(caps.supportsRuleType("SCRIPT"))
        assertTrue(caps.supportsRuleSetBehavior(RuleSetBehavior.DOMAIN))
        assertTrue(caps.supportsRuleSetBehavior(RuleSetBehavior.IP_CIDR))
        assertTrue(caps.supportsRuleSetBehavior(RuleSetBehavior.CLASSICAL))
        assertTrue(caps.supportsDnsMode(DnsEnhancedMode.FAKE_IP))
        assertTrue(caps.supportsDnsMode(DnsEnhancedMode.REDIR_HOST))
        assertTrue(caps.supportsTransport("ws"))
        assertTrue(caps.supportsTransport("grpc"))
        assertFalse(caps.supportsTransport("quic"))
        assertTrue(caps.supportsFeature(CoreFeature.TUN))
        assertTrue(caps.supportsFeature(CoreFeature.REALITY))
        assertTrue(caps.supportsFeature(CoreFeature.RULE_SET_HTTP))
        assertFalse(caps.supportsFeature(CoreFeature.MITM))
        assertFalse(caps.supportsFeature(CoreFeature.SCRIPT))
    }

    // ============================================================ render

    @Test fun renderProducesMihomoYamlWithoutLoss() {
        val result = adapter.render(sampleConfig())
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        assertEquals("mihomo-yaml", result.format)
        assertTrue(result.lossReport.items.toString(), result.lossReport.isEmpty)
        val yaml = result.content!!
        assertTrue(yaml.contains("mixed-port: 7890"))
        assertTrue(yaml.contains("external-controller: \"127.0.0.1:9090\""))
        assertTrue(yaml.contains("tun:"))
        assertTrue(yaml.contains("enhanced-mode: \"fake-ip\"") || yaml.contains("enhanced-mode: fake-ip"))
        assertTrue(yaml.contains("name: \"HK-1\""))
        assertTrue(yaml.contains("type: vless"))
        assertTrue(yaml.contains("flow: \"xtls-rprx-vision\""))
        assertTrue(yaml.contains("reality-opts:"))
        assertTrue(yaml.contains("public-key: \"example-public-key\""))
        assertTrue(yaml.contains("network: ws"))
        assertTrue(yaml.contains("ws-opts:"))
        assertTrue(yaml.contains("dialer-proxy: \"JP-1\""))
        assertTrue(yaml.contains("type: ss"))
        assertTrue(yaml.contains("proxy-groups:"))
        assertTrue(yaml.contains("type: url-test"))
        assertTrue(yaml.contains("proxy-providers:"))
        assertTrue(yaml.contains("rule-providers:"))
        assertTrue(yaml.contains("behavior: domain"))
        assertTrue(yaml.contains("- \"DOMAIN-SUFFIX,example.com,PROXY\""))
        assertTrue(yaml.contains("- \"RULE-SET,cn-domain,DIRECT\""))
        assertTrue(yaml.contains("- \"MATCH,PROXY\""))
        // BuiltIn DIRECT 是 mihomo 内置策略，不渲染为 proxies 条目。
        assertFalse(yaml.contains("name: \"DIRECT\""))
    }

    @Test fun renderEscapesYamlStrings() {
        val config = QingyuConfig(
            proxies = listOf(
                ProxySpec.Trojan(
                    name = "a\"b\\c",
                    server = "tj.example.com",
                    port = 443,
                    password = "example-password",
                ),
            ),
        )
        val yaml = adapter.render(config).content!!
        assertTrue(yaml, yaml.contains("name: \"a\\\"b\\\\c\""))
    }

    // ============================================================ LossReport

    @Test fun unsupportedItemsAreReportedNotSilentlyDropped() {
        val secret = "example-secret-value"
        val config = QingyuConfig(
            proxies = listOf(
                ProxySpec.Unknown(
                    name = "X-1",
                    type = "future-proto",
                    options = mapOf("password" to secret),
                ),
                ProxySpec.Vmess(
                    name = "VM-1",
                    server = "vm.example.com",
                    port = 443,
                    uuid = "00000000-0000-0000-0000-000000000002",
                    transport = TransportSpec(network = "quic"),
                ),
                ProxySpec.Shadowsocks(
                    name = "SS-1",
                    server = "ss.example.com",
                    port = 8388,
                    cipher = "aes-128-gcm",
                    password = secret,
                    extensions = mapOf("mystery-field" to secret),
                ),
            ),
            proxyGroups = listOf(
                ProxyGroupSpec(
                    name = "PROXY",
                    type = ProxyGroupType.SELECT,
                    proxies = listOf("SS-1", "X-1", "GHOST"),
                ),
            ),
            rules = listOf(
                RuleSpec(type = "SCRIPT", payload = "x", policy = "PROXY"),
                RuleSpec(type = "DOMAIN", payload = "example.com", policy = "X-1"),
                RuleSpec(type = "MATCH", policy = "PROXY"),
            ),
        )
        val result = adapter.render(config)
        assertTrue(result.isSuccess)
        val codes = result.lossReport.items.map { it.code }
        assertTrue(codes.toString(), "proxy.protocol" in codes)
        assertTrue(codes.toString(), "proxy.transport" in codes)
        assertTrue(codes.toString(), "extension.unsupported" in codes)
        assertTrue(codes.toString(), "proxy-group.member" in codes)
        assertTrue(codes.toString(), "rule.type" in codes)
        assertTrue(codes.toString(), "rule.policy" in codes)
        assertTrue(result.lossReport.hasBlockingLoss)
        assertTrue(
            result.lossReport.items.any {
                it.code == "proxy.protocol" && it.severity == LossSeverity.UNSUPPORTED
            },
        )
        // 敏感值绝不进 LossReport；丢弃项也不进 YAML。
        val reportText = result.lossReport.items.joinToString("\n") {
            "${it.sourceItem} ${it.reason} ${it.fallback}"
        }
        assertFalse(reportText.contains(secret))
        val yaml = result.content!!
        assertFalse(yaml.contains("X-1"))
        assertFalse(yaml.contains("VM-1"))
        assertFalse(yaml.contains("GHOST"))
        assertTrue(yaml.contains("name: \"SS-1\""))
    }

    @Test fun strictModeUpgradesLossToFailure() {
        val config = QingyuConfig(
            proxies = listOf(ProxySpec.Unknown(name = "X-1", type = "future-proto")),
        )
        val relaxed = adapter.render(config)
        assertTrue(relaxed.isSuccess)
        val strict = adapter.render(config, RenderOptions(strict = true))
        assertFalse(strict.isSuccess)
        assertNull(strict.content)
        assertTrue(strict.validation.errors.any { it.code == "render.strict-loss" })
        assertFalse(strict.lossReport.isEmpty)
    }

    // ============================================================ validate

    @Test fun validateFlagsStructuralErrors() {
        assertTrue(
            adapter.validate(QingyuConfig()).errors.any { it.code == "config.empty" },
        )

        val duplicate = QingyuConfig(
            proxies = listOf(
                ProxySpec.Shadowsocks(name = "A", server = "a.example.com", port = 8388),
                ProxySpec.Shadowsocks(name = "A", server = "b.example.com", port = 8388),
            ),
        )
        assertFalse(adapter.validate(duplicate).isValid)
        assertTrue(
            adapter.validate(duplicate).errors.any { it.code == "proxy.duplicate-name" },
        )
        // 结构错误时 render 不产出内容，但仍返回损失报告对象。
        val rendered = adapter.render(duplicate)
        assertNull(rendered.content)
        assertFalse(rendered.isSuccess)

        val badPort = QingyuConfig(
            proxies = listOf(
                ProxySpec.Trojan(name = "T", server = "tj.example.com", port = 70000),
            ),
        )
        assertTrue(adapter.validate(badPort).errors.any { it.code == "proxy.port" })

        val blankServer = QingyuConfig(
            proxies = listOf(ProxySpec.Trojan(name = "T", server = "", port = 443)),
        )
        assertTrue(adapter.validate(blankServer).errors.any { it.code == "proxy.server" })
    }

    @Test fun validateWarnsOnUnsupportedAndMissingCredentials() {
        val config = QingyuConfig(
            proxies = listOf(
                ProxySpec.Unknown(name = "X-1", type = "future-proto"),
                ProxySpec.Vless(name = "V-1", server = "v.example.com", port = 443),
            ),
            rules = listOf(RuleSpec(type = "SCRIPT", payload = "x", policy = "DIRECT")),
        )
        val result = adapter.validate(config)
        // 能力问题是 WARNING（渲染时记 LossReport），不阻断 validate。
        assertTrue(result.isValid)
        val codes = result.warnings.map { it.code }
        assertTrue(codes.toString(), "proxy.protocol" in codes)
        assertTrue(codes.toString(), "proxy.uuid" in codes)
        assertTrue(codes.toString(), "rule.type" in codes)
    }

    @Test fun validateAcceptsSampleConfig() {
        val result = adapter.validate(sampleConfig())
        assertTrue(result.issues.toString(), result.isValid)
        assertTrue(result.issues.toString(), result.warnings.isEmpty())
    }

    // ============================================================ ADPT-170 告警

    @Test fun validateWarnsOnDegenerateAutoGroups() {
        val config = QingyuConfig(
            proxies = listOf(
                ProxySpec.Shadowsocks(
                    name = "HK-1", server = "hk1.example.com", port = 8388,
                    cipher = "aes-128-gcm", password = "example-password",
                ),
            ),
            proxyGroups = listOf(
                ProxyGroupSpec(
                    name = "INNER", type = ProxyGroupType.SELECT, proxies = listOf("HK-1"),
                ),
                // 成员为空的自动组。
                ProxyGroupSpec(
                    name = "AUTO-EMPTY", type = ProxyGroupType.URL_TEST,
                    url = "https://www.example.com/generate_204",
                ),
                // 唯一成员是策略组的自动组。
                ProxyGroupSpec(
                    name = "AUTO-SINGLE-GROUP", type = ProxyGroupType.FALLBACK,
                    proxies = listOf("INNER"),
                    url = "https://www.example.com/generate_204",
                ),
                ProxyGroupSpec(
                    name = "AUTO-LB", type = ProxyGroupType.LOAD_BALANCE,
                    proxies = listOf("INNER"),
                    url = "https://www.example.com/generate_204",
                ),
                // 健康自动组：两个真实节点 / use 动态成员 / 唯一真实节点，
                // 以及 select 组，都不应报退化。
                ProxyGroupSpec(
                    name = "AUTO-OK", type = ProxyGroupType.URL_TEST,
                    proxies = listOf("HK-1", "INNER"),
                    url = "https://www.example.com/generate_204",
                ),
                ProxyGroupSpec(
                    name = "AUTO-USE", type = ProxyGroupType.URL_TEST,
                    use = listOf("sub-a"),
                    url = "https://www.example.com/generate_204",
                ),
                ProxyGroupSpec(
                    name = "AUTO-SINGLE-NODE", type = ProxyGroupType.URL_TEST,
                    proxies = listOf("HK-1"),
                    url = "https://www.example.com/generate_204",
                ),
            ),
            proxyProviders = listOf(
                ProxyProviderSpec(
                    name = "sub-a", type = "http",
                    url = "https://provider.example.com/sub.yaml",
                ),
            ),
        )
        val degeneratePaths = adapter.validate(config).warnings
            .filter { it.code == "proxy-group.auto-degenerate" }
            .map { it.path }
        assertEquals(
            listOf(
                "proxy-groups[AUTO-EMPTY]",
                "proxy-groups[AUTO-SINGLE-GROUP]",
                "proxy-groups[AUTO-LB]",
            ),
            degeneratePaths,
        )
    }

    @Test fun validateWarnsOnDanglingGroupFilter() {
        val config = QingyuConfig(
            proxies = listOf(
                ProxySpec.Shadowsocks(
                    name = "HK-1", server = "hk1.example.com", port = 8388,
                    cipher = "aes-128-gcm", password = "example-password",
                ),
            ),
            proxyGroups = listOf(
                // 悬空 filter / exclude-filter：无 use、无 include-all*。
                ProxyGroupSpec(
                    name = "FILTER-ONLY", type = ProxyGroupType.SELECT,
                    proxies = listOf("HK-1"), filter = "HK",
                ),
                ProxyGroupSpec(
                    name = "EXCLUDE-ONLY", type = ProxyGroupType.SELECT,
                    proxies = listOf("HK-1"), excludeFilter = "JP",
                ),
                // 有动态成员来源时 filter 有效，不应告警。
                ProxyGroupSpec(
                    name = "FILTER-USE", type = ProxyGroupType.SELECT,
                    use = listOf("sub-a"), filter = "HK",
                ),
                ProxyGroupSpec(
                    name = "FILTER-INCLUDE-ALL", type = ProxyGroupType.SELECT,
                    includeAll = true, filter = "HK",
                ),
                ProxyGroupSpec(
                    name = "FILTER-INCLUDE-PROXIES", type = ProxyGroupType.SELECT,
                    filter = "HK",
                    extensions = mapOf("include-all-proxies" to "true"),
                ),
            ),
            proxyProviders = listOf(
                ProxyProviderSpec(
                    name = "sub-a", type = "http",
                    url = "https://provider.example.com/sub.yaml",
                ),
            ),
        )
        val danglingPaths = adapter.validate(config).warnings
            .filter { it.code == "proxy-group.dangling-filter" }
            .map { it.path }
        assertEquals(
            listOf("proxy-groups[FILTER-ONLY]", "proxy-groups[EXCLUDE-ONLY]"),
            danglingPaths,
        )
    }

    @Test fun importerReportsIncludeAllVariantsInsteadOfIgnoringThem() {
        val yaml = """
            proxies:
              - name: HK-1
                type: ss
                server: hk1.example.com
                port: 8388
                cipher: aes-128-gcm
                password: example-password
            proxy-groups:
              - name: LOCAL
                type: select
                include-all-proxies: true
                filter: HK
              - name: REMOTE
                type: select
                include-all-providers: true
              - name: OFF
                type: select
                proxies: [HK-1]
                include-all-proxies: false
            rules:
              - MATCH,LOCAL
        """.trimIndent()
        val result = ClashYamlImporter().importConfig(yaml)
        val config = result.config!!
        val groups = config.proxyGroups.associateBy { it.name }
        // IR 无独立字段：近似为 includeAll=true；false 不触发近似。
        assertTrue(groups.getValue("LOCAL").includeAll)
        assertTrue(groups.getValue("REMOTE").includeAll)
        assertFalse(groups.getValue("OFF").includeAll)
        // LossReport 逐项说明降级，而不是无声忽略 / 通用 field.ignored。
        val variantLosses = result.lossReport.items
            .filter { it.code == "proxy-group.include-all-variant" }
        assertEquals(2, variantLosses.size)
        assertTrue(variantLosses.all { it.severity == LossSeverity.APPROXIMATED })
        assertTrue(
            variantLosses.map { it.sourceItem }.toString(),
            variantLosses.any { it.sourceItem.contains("include-all-proxies") },
        )
        assertTrue(
            variantLosses.any { it.sourceItem.contains("include-all-providers") },
        )
        assertFalse(
            result.lossReport.items.any {
                it.code == "field.ignored" && it.sourceItem.contains("include-all")
            },
        )
        // 近似后 filter 有动态成员来源，validate 不再报悬空 filter。
        assertFalse(
            adapter.validate(config).warnings
                .any { it.code == "proxy-group.dangling-filter" },
        )
    }

    @Test fun renderPreservesIncludeAllVariantExtensions() {
        val config = QingyuConfig(
            proxies = listOf(
                ProxySpec.Shadowsocks(
                    name = "HK-1", server = "hk1.example.com", port = 8388,
                    cipher = "aes-128-gcm", password = "example-password",
                ),
            ),
            proxyGroups = listOf(
                ProxyGroupSpec(
                    name = "LOCAL", type = ProxyGroupType.SELECT,
                    filter = "HK",
                    extensions = mapOf("include-all-proxies" to "true"),
                ),
            ),
        )
        val result = adapter.render(config)
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        assertTrue(result.content!!.contains("include-all-proxies: true"))
        assertFalse(
            result.lossReport.items.any {
                it.code == "extension.unsupported" &&
                    it.sourceItem.contains("include-all-proxies")
            },
        )
    }
}
