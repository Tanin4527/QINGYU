package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.importer.ClashYamlImporter
import cc.tanin.qingyu.core.adapter.importer.LoonImporter
import cc.tanin.qingyu.core.model.DnsEnhancedMode
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.RoutingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A-03：LoonImporter + ClashYamlImporter 导入与 LossReport 捕获。
 * 样例一律使用 example.com 占位，不含真实凭据 / 订阅地址。
 */
class LoonAndClashImporterTest {

    private val clashYaml = """
        mixed-port: 7890
        allow-lan: true
        mode: rule
        log-level: warning
        ipv6: true
        secret: example-secret
        sniffer:
          enable: true
        dns:
          enable: true
          enhanced-mode: fake-ip
          fake-ip-range: 198.18.0.1/16
          nameserver:
            - https://dns.example.com/dns-query
          fake-ip-filter: ["*.example.com", "+.example.org"]
        hosts:
          fixed.example.com: 192.0.2.20
        proxies:
          - name: "HK: SS #1"
            type: ss
            server: hk.example.com
            port: 443
            cipher: aes-128-gcm
            password: example-pass
            udp: true
            dialer-proxy: JP-1
          - {name: JP-1, type: vless, server: jp.example.com, port: 443, uuid: "11111111-2222-3333-4444-555555555555", network: ws, tls: true, servername: jp.example.com, ws-opts: {path: /ws, headers: {Host: cdn.example.com}}}
          - name: TW-Trojan
            type: trojan
            server: tw.example.com
            port: 8443
            password: example-pass
            sni: tw.example.com
            skip-cert-verify: true
          - name: Mystery
            type: tailscale
            server: ts.example.com
            port: 41641
        proxy-groups:
          - name: PROXY
            type: select
            proxies: ["HK: SS #1", JP-1, DIRECT]
          - name: Auto
            type: url-test
            proxies:
              - TW-Trojan
            url: https://www.example.com/generate_204
            interval: 300
            tolerance: 50
        proxy-providers:
          Subs:
            type: http
            url: "https://sub.example.com/clash.yaml"
            interval: 3600
            health-check:
              enable: true
              url: https://www.example.com/generate_204
              interval: 600
        rule-providers:
          cn-domain:
            type: http
            behavior: domain
            format: yaml
            url: "https://rules.example.com/cn.yaml"
            interval: 86400
        rules:
          - DOMAIN-SUFFIX,example.com,PROXY
          - IP-CIDR,192.0.2.0/24,DIRECT,no-resolve
          - AND,((NETWORK,UDP),(DST-PORT,443)),REJECT
          - RULE-SET,cn-domain,DIRECT
          - MATCH,PROXY
    """.trimIndent()

    @Test
    fun clashYamlImportsIntoIr() {
        val importer = ClashYamlImporter()
        assertTrue(importer.canImport(clashYaml))
        assertTrue(importer.canImport(clashYaml, "profile.yaml"))
        assertFalse(importer.canImport(""))
        assertFalse(importer.canImport("[General]\ndns-server = 223.5.5.5"))

        val result = importer.importConfig(clashYaml, ImportOptions(sourceName = "sample.yaml"))
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        assertEquals("clash-yaml", result.sourceFormat)
        val config = result.config!!
        assertEquals("sample.yaml", config.metadata.name)
        assertEquals(7890, config.general.mixedPort)
        assertTrue(config.general.allowLan)
        assertEquals(RoutingMode.RULE, config.general.mode)
        assertTrue(config.general.ipv6)

        assertEquals(DnsEnhancedMode.FAKE_IP, config.dns.enhancedMode)
        assertEquals(listOf("https://dns.example.com/dns-query"), config.dns.nameserver)
        assertEquals(listOf("*.example.com", "+.example.org"), config.dns.fakeIpFilter)
        assertEquals("192.0.2.20", config.dns.hosts["fixed.example.com"])

        assertEquals(4, config.proxies.size)
        val ss = config.proxies[0] as ProxySpec.Shadowsocks
        assertEquals("HK: SS #1", ss.name)
        assertEquals("hk.example.com", ss.server)
        assertEquals("aes-128-gcm", ss.cipher)
        // 未建模字段保留在 extensions 并记损失，不静默丢弃。
        assertEquals("JP-1", ss.extensions["dialer-proxy"])
        val vless = config.proxies[1] as ProxySpec.Vless
        assertEquals("ws", vless.transport.network)
        assertEquals("/ws", vless.transport.path)
        assertEquals("cdn.example.com", vless.transport.host)
        assertTrue(vless.tls.enabled)
        assertEquals("jp.example.com", vless.tls.serverName)
        val trojan = config.proxies[2] as ProxySpec.Trojan
        assertTrue(trojan.tls.enabled)
        assertTrue(trojan.tls.skipCertVerify)

        assertEquals(2, config.proxyGroups.size)
        assertEquals(ProxyGroupType.SELECT, config.proxyGroups[0].type)
        assertEquals(listOf("HK: SS #1", "JP-1", "DIRECT"), config.proxyGroups[0].proxies)
        assertEquals(ProxyGroupType.URL_TEST, config.proxyGroups[1].type)
        assertEquals(300, config.proxyGroups[1].intervalSeconds)
        assertEquals(50, config.proxyGroups[1].tolerance)

        assertEquals(1, config.proxyProviders.size)
        assertEquals("Subs", config.proxyProviders[0].name)
        assertEquals(3600, config.proxyProviders[0].intervalSeconds)
        assertEquals(600, config.proxyProviders[0].healthCheckIntervalSeconds)

        assertEquals(1, config.ruleSets.size)
        assertEquals("cn-domain", config.ruleSets[0].name)

        assertEquals(5, config.rules.size)
        assertEquals("DOMAIN-SUFFIX", config.rules[0].type)
        assertEquals("example.com", config.rules[0].payload)
        assertEquals(listOf("no-resolve"), config.rules[1].options)
        assertEquals("AND", config.rules[2].type)
        assertEquals("((NETWORK,UDP),(DST-PORT,443))", config.rules[2].payload)
        assertEquals("REJECT", config.rules[2].policy)
        assertEquals("MATCH", config.rules[4].type)
        assertEquals("PROXY", config.rules[4].policy)
    }

    @Test
    fun clashUnknownProtocolAndIgnoredFieldsEnterLossReport() {
        val result = ClashYamlImporter().importConfig(clashYaml)
        val config = result.config!!
        val unknown = config.proxies.filterIsInstance<ProxySpec.Unknown>().single()
        assertEquals("Mystery", unknown.name)
        assertEquals("tailscale", unknown.type)
        assertEquals("ts.example.com", unknown.options["server"])

        val codes = result.lossReport.items.map { it.code }
        assertTrue(codes.toString(), "proxy.protocol" in codes)
        assertTrue(codes.toString(), "config.ignored-section" in codes)
        assertTrue(codes.toString(), "field.ignored" in codes)
        assertTrue(result.lossReport.hasBlockingLoss)
        // secret 值不进 IR 也不进损失报告文本。
        assertFalse(config.extensions.values.any { "example-secret" in it })
        assertFalse(result.lossReport.items.any { "example-secret" in it.sourceItem + it.reason })
        assertTrue(
            result.lossReport.items.any {
                it.severity == LossSeverity.UNSUPPORTED && it.code == "proxy.protocol"
            },
        )
    }

    @Test
    fun clashStrictModeAndBadInput() {
        val importer = ClashYamlImporter()
        val strict = importer.importConfig(clashYaml, ImportOptions(strict = true))
        assertNotNull(strict.config)
        assertFalse(strict.isSuccess)
        assertTrue(strict.validation.errors.any { it.code == "import.strict-loss" })

        val empty = importer.importConfig("  ")
        assertNull(empty.config)
        assertTrue(empty.validation.errors.any { it.code == "config.empty" })

        val unrecognized = importer.importConfig("foo: bar\nbaz: qux\n")
        assertNull(unrecognized.config)
        assertTrue(unrecognized.validation.errors.any { it.code == "config.unrecognized" })
    }

    private val loonConf = listOf(
        "[General]",
        "dns-server = system,223.5.5.5",
        "proxy-test-url = https://www.example.com/generate_204",
        "",
        "[Proxy]",
        "HK-SS = Shadowsocks, hk.example.com, 443, aes-128-gcm, \"example-pass\", udp=true",
        "JP-VMess = VMess, jp.example.com, 443, aes-128-gcm, \"11111111-2222-3333-4444-555555555555\", transport=ws, path=/ws, host=cdn.example.com, over-tls=true, tls-name=jp.example.com",
        "",
        "[Proxy Group]",
        "PROXY = select, HK-SS, JP-VMess, DIRECT",
        "Auto = url-test, HK-SS, JP-VMess, url=https://www.example.com/generate_204, interval=600",
        "",
        "[Rule]",
        "DOMAIN-SUFFIX,example.com,PROXY",
        "IP-CIDR,192.0.2.0/24,DIRECT,no-resolve",
        "FINAL,PROXY",
        "",
        "[Script]",
        "http-request ^https?://api.example.com script-path=req.js,tag=req,enable=true",
        "",
        "[MITM]",
        "hostname = *.example.com",
        "ca-passphrase = example-passphrase",
        "",
        "[Plugin]",
        "https://example.com/plugin.lpx,tag=ExamplePlugin,policy=PROXY,enabled=true",
    ).joinToString("\n")

    @Test
    fun loonConfImportsIntoIrWithPrivateSectionLosses() {
        val importer = LoonImporter()
        assertTrue(importer.canImport(loonConf))
        assertTrue(importer.canImport(loonConf, "sample.conf"))
        assertFalse(importer.canImport(clashYaml))
        assertFalse(importer.canImport(""))

        val result = importer.importConfig(loonConf, ImportOptions(sourceName = "sample.conf"))
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        assertEquals("loon", result.sourceFormat)
        val config = result.config!!
        assertEquals("loon", config.metadata.sourceFormat)
        assertEquals("sample.conf", config.metadata.name)

        val names = config.proxies.map { it.name }
        assertTrue(names.toString(), "HK-SS" in names)
        assertTrue(names.toString(), "JP-VMess" in names)
        val ss = config.proxies.filterIsInstance<ProxySpec.Shadowsocks>().single()
        assertEquals("hk.example.com", ss.server)
        assertEquals("aes-128-gcm", ss.cipher)
        val vmess = config.proxies.filterIsInstance<ProxySpec.Vmess>().single()
        assertEquals("ws", vmess.transport.network)
        assertTrue(vmess.tls.enabled)

        val groupNames = config.proxyGroups.map { it.name }
        assertTrue(groupNames.toString(), "PROXY" in groupNames)
        assertTrue(groupNames.toString(), "Auto" in groupNames)
        assertTrue(config.rules.any { it.type == "DOMAIN-SUFFIX" && it.policy == "PROXY" })
        assertTrue(config.rules.any { it.type == "MATCH" })

        // [Script] / [MITM] / [Plugin] 私有段必须进 LossReport，且不带凭据原文。
        val privateLosses = result.lossReport.items.filter { it.code == "loon.private-section" }
        assertTrue(privateLosses.toString(), privateLosses.isNotEmpty())
        assertTrue(privateLosses.all { it.severity == LossSeverity.UNSUPPORTED })
        assertFalse(result.lossReport.items.any { "example-passphrase" in it.sourceItem + it.reason })
    }

    @Test
    fun loonBadInputAndStrictMode() {
        val importer = LoonImporter()
        val empty = importer.importConfig("")
        assertNull(empty.config)
        assertTrue(empty.validation.errors.any { it.code == "config.empty" })

        val notLoon = importer.importConfig(clashYaml)
        assertNull(notLoon.config)
        assertTrue(notLoon.validation.errors.any { it.code == "loon.unrecognized" })

        val strict = importer.importConfig(loonConf, ImportOptions(strict = true))
        assertNotNull(strict.config)
        assertFalse(strict.isSuccess)
        assertTrue(strict.validation.errors.any { it.code == "import.strict-loss" })
    }
}
