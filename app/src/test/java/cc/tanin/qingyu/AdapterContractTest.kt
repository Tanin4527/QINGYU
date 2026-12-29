package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.ConfigImporter
import cc.tanin.qingyu.core.adapter.CoreAdapter
import cc.tanin.qingyu.core.adapter.CoreCapabilities
import cc.tanin.qingyu.core.adapter.CoreFeature
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.ImportResult
import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossRedactor
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.RenderOptions
import cc.tanin.qingyu.core.adapter.RenderResult
import cc.tanin.qingyu.core.adapter.ValidationResult
import cc.tanin.qingyu.core.model.ConfigMetadata
import cc.tanin.qingyu.core.model.DnsEnhancedMode
import cc.tanin.qingyu.core.model.DnsSpec
import cc.tanin.qingyu.core.model.GeneralSettings
import cc.tanin.qingyu.core.model.ListenerSpec
import cc.tanin.qingyu.core.model.ListenerType
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSetBehavior
import cc.tanin.qingyu.core.model.RuleSetSpec
import cc.tanin.qingyu.core.model.RuleSetType
import cc.tanin.qingyu.core.model.RuleSpec
import cc.tanin.qingyu.core.model.TlsSpec
import cc.tanin.qingyu.core.model.TransportSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A-01 M0 契约测试：LossReport 合并与脱敏边界、CoreCapabilities 查询、
 * QingyuConfig 不可变构造，以及 Importer / Adapter 接口可被实现。
 * 样例一律使用 example.com / example.invalid 占位，不含真实凭据。
 */
class AdapterContractTest {

    private fun sampleConfig(): QingyuConfig = QingyuConfig(
        metadata = ConfigMetadata(name = "sample", sourceFormat = "uri-list"),
        general = GeneralSettings(mixedPort = 7890),
        listeners = listOf(ListenerSpec(name = "mixed-in", type = ListenerType.MIXED, port = 7890)),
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
                tls = TlsSpec(enabled = true, serverName = "hk1.example.com"),
                transport = TransportSpec(network = "ws", path = "/ws", host = "hk1.example.com"),
            ),
            ProxySpec.BuiltIn(name = "DIRECT", policy = "DIRECT"),
        ),
        proxyGroups = listOf(
            ProxyGroupSpec(
                name = "PROXY",
                type = ProxyGroupType.URL_TEST,
                proxies = listOf("HK-1"),
                url = "https://www.example.com/generate_204",
                intervalSeconds = 300,
            ),
        ),
        rules = listOf(
            RuleSpec(type = "DOMAIN-SUFFIX", payload = "example.com", policy = "PROXY"),
            RuleSpec(type = "MATCH", policy = "DIRECT"),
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

    // ============================================================ QingyuConfig

    @Test fun emptyConfigHasSafeDefaults() {
        val config = QingyuConfig()
        assertTrue(config.proxies.isEmpty())
        assertTrue(config.proxyGroups.isEmpty())
        assertTrue(config.rules.isEmpty())
        assertTrue(config.ruleSets.isEmpty())
        assertTrue(config.listeners.isEmpty())
        assertFalse(config.dns.enabled)
        assertEquals(0, config.general.mixedPort)
    }

    @Test fun configIsImmutableByCopy() {
        val original = sampleConfig()
        val changed = original.copy(
            proxies = original.proxies + ProxySpec.Trojan(
                name = "JP-1",
                server = "jp1.example.com",
                port = 443,
            ),
        )
        assertEquals(2, original.proxies.size)
        assertEquals(3, changed.proxies.size)
        assertEquals("sample", changed.metadata.name)
        assertEquals(original.rules, changed.rules)
    }

    @Test fun proxySpecTypesAreStableLowercaseIds() {
        assertEquals("vless", sampleConfig().proxies[0].type)
        assertEquals("builtin", sampleConfig().proxies[1].type)
        assertEquals(
            "shadowsocks",
            ProxySpec.Shadowsocks(name = "SS-1", server = "ss.example.com", port = 8388).type,
        )
        assertEquals(
            "hysteria2",
            ProxySpec.Hysteria2(name = "HY-1", server = "hy.example.com", port = 443).type,
        )
        val unknown = ProxySpec.Unknown(name = "X-1", type = "future-proto")
        assertEquals("future-proto", unknown.type)
    }

    // ============================================================ LossReport

    private fun item(severity: LossSeverity, code: String = "x.y"): LossItem =
        LossItem(severity = severity, code = code, sourceItem = "item", reason = "why")

    @Test fun lossReportPlusMergesWithoutMutatingOriginal() {
        val a = LossReport.of(item(LossSeverity.INFO))
        val b = LossReport.of(item(LossSeverity.DROPPED), item(LossSeverity.UNSUPPORTED))
        val merged = a + b
        assertEquals(1, a.items.size)
        assertEquals(3, merged.items.size)
        assertTrue(merged.hasBlockingLoss)
        assertFalse(a.hasBlockingLoss)
        assertEquals(merged, merged + LossReport.EMPTY)
        assertEquals(2, (a + item(LossSeverity.APPROXIMATED)).items.size)
        assertTrue(LossReport.EMPTY.isEmpty)
    }

    @Test fun lossReportCountsBySeverity() {
        val report = LossReport.of(
            item(LossSeverity.INFO),
            item(LossSeverity.INFO),
            item(LossSeverity.DROPPED),
        )
        assertEquals(2, report.bySeverity(LossSeverity.INFO).size)
        assertEquals(1, report.countBySeverity()[LossSeverity.DROPPED])
        assertNull(report.countBySeverity()[LossSeverity.UNSUPPORTED])
    }

    // ============================================================ 脱敏边界

    @Test fun redactorMasksCredentials() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        assertFalse(LossRedactor.redact("uuid=$uuid").contains(uuid))
        assertFalse(LossRedactor.redact("password: hunter2-example").contains("hunter2"))
        assertFalse(
            LossRedactor.redact("https://sub.example.com/feed?token=abc123example&x=1")
                .contains("abc123example"),
        )
        val userInfo = LossRedactor.redact("https://user:pass-example@sub.example.com/feed")
        assertFalse(userInfo.contains("pass-example"))
        assertTrue(userInfo.contains("sub.example.com"))
        assertFalse(LossRedactor.redact("Authorization: Bearer abc.def-example").contains("abc.def"))
    }

    @Test fun redactorKeepsOrdinaryTextAndTruncatesLongInput() {
        val rule = "DOMAIN-SUFFIX,example.com,PROXY"
        assertEquals(rule, LossRedactor.redact(rule))
        assertEquals("", LossRedactor.redact(""))
        val long = LossRedactor.redact("a ".repeat(300))
        assertTrue(long.length <= 241)
        assertTrue(long.endsWith("…"))
    }

    @Test fun lossItemRedactsAllTextFields() {
        val loss = LossItem(
            severity = LossSeverity.DROPPED,
            code = "proxy.protocol",
            sourceItem = "node password=should-not-appear",
            reason = "token=also-hidden",
            fallback = "https://user:hidden-pass@example.invalid/",
        )
        assertFalse(loss.sourceItem.contains("should-not-appear"))
        assertFalse(loss.reason.contains("also-hidden"))
        assertFalse(loss.fallback.contains("hidden-pass"))
    }

    // ============================================================ CoreCapabilities

    private fun capabilities(): CoreCapabilities = CoreCapabilities(
        coreId = "example-core",
        supportedProtocols = setOf("vless", "shadowsocks", "hysteria2"),
        supportedGroupTypes = setOf(ProxyGroupType.SELECT, ProxyGroupType.URL_TEST),
        supportedRuleTypes = setOf("DOMAIN-SUFFIX", "IP-CIDR", "MATCH"),
        supportedRuleSetBehaviors = setOf(RuleSetBehavior.DOMAIN, RuleSetBehavior.CLASSICAL),
        supportedDnsModes = setOf(DnsEnhancedMode.FAKE_IP),
        supportedTransports = setOf("", "ws", "grpc"),
        features = setOf(CoreFeature.TUN, CoreFeature.UDP),
    )

    @Test fun capabilitiesQueryIsCaseInsensitiveAndAliasAware() {
        val caps = capabilities()
        assertTrue(caps.supportsProtocol("VLESS"))
        assertTrue(caps.supportsProtocol("ss"))
        assertTrue(caps.supportsProtocol("hy2"))
        assertFalse(caps.supportsProtocol("tuic"))
        assertTrue(caps.supportsRuleType("domain-suffix"))
        assertTrue(caps.supportsRuleType("IP_CIDR"))
        assertFalse(caps.supportsRuleType("GEOIP"))
        assertTrue(caps.supportsGroupType(ProxyGroupType.URL_TEST))
        assertFalse(caps.supportsGroupType(ProxyGroupType.LOAD_BALANCE))
        assertTrue(caps.supportsDnsMode(DnsEnhancedMode.FAKE_IP))
        assertFalse(caps.supportsDnsMode(DnsEnhancedMode.REDIR_HOST))
        assertTrue(caps.supportsTransport("WS"))
        assertTrue(caps.supportsTransport(""))
        assertFalse(caps.supportsTransport("quic"))
        assertTrue(caps.supportsFeature(CoreFeature.TUN))
        assertFalse(caps.supportsFeature(CoreFeature.MITM))
        assertTrue(caps.supportsRuleSetBehavior(RuleSetBehavior.DOMAIN))
    }

    // ============================================================ 结果与接口

    @Test fun validationAndResultSuccessSemantics() {
        assertTrue(ValidationResult.OK.isValid)
        val failed = ValidationResult.error("config.empty", "no proxies")
        assertFalse(failed.isValid)
        assertEquals(1, failed.errors.size)
        assertFalse((ValidationResult.OK + failed).isValid)

        assertTrue(ImportResult(config = sampleConfig()).isSuccess)
        assertFalse(ImportResult(config = null, validation = failed).isSuccess)
        assertTrue(RenderResult(content = "mixed-port: 7890").isSuccess)
        assertFalse(RenderResult(content = null).isSuccess)
    }

    @Test fun importerAndAdapterInterfacesAreImplementable() {
        val importer = object : ConfigImporter {
            override val sourceFormat: String = "uri-list"
            override fun canImport(input: String, hint: String): Boolean =
                input.startsWith("vless://")

            override fun importConfig(input: String, options: ImportOptions): ImportResult =
                ImportResult(config = sampleConfig(), sourceFormat = sourceFormat)
        }
        assertTrue(importer.canImport("vless://example.invalid"))
        assertTrue(importer.importConfig("vless://example.invalid").isSuccess)

        val adapter = object : CoreAdapter {
            override val capabilities: CoreCapabilities = capabilities()
            override fun validate(config: QingyuConfig): ValidationResult =
                if (config.proxies.isEmpty()) {
                    ValidationResult.error("config.empty", "no proxies")
                } else {
                    ValidationResult.OK
                }

            override fun render(config: QingyuConfig, options: RenderOptions): RenderResult =
                RenderResult(
                    content = "proxies: ${config.proxies.size}",
                    format = "example-yaml",
                    lossReport = LossReport(unsupportedItems(config)),
                    validation = validate(config),
                )
        }

        val rendered = adapter.render(sampleConfig())
        assertTrue(rendered.isSuccess)
        // sample 中 vless / url-test / 规则 / fake-ip 均在能力内，无损失。
        assertTrue(rendered.lossReport.isEmpty)

        val withUnsupported = sampleConfig().copy(
            proxies = sampleConfig().proxies + ProxySpec.Tuic(
                name = "TU-1",
                server = "tu.example.com",
                port = 443,
            ),
            rules = sampleConfig().rules + RuleSpec(type = "GEOIP", payload = "CN", policy = "DIRECT"),
        )
        val loss = adapter.unsupportedItems(withUnsupported)
        assertEquals(2, loss.size)
        assertTrue(loss.any { it.code == "proxy.protocol" && it.severity == LossSeverity.UNSUPPORTED })
        assertTrue(loss.any { it.code == "rule.type" && it.severity == LossSeverity.DROPPED })
    }
}
