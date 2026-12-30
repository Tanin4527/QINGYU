package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.FormatSniffer
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.ImportResult
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.SourceFormat
import cc.tanin.qingyu.core.adapter.engine.MihomoAdapter
import cc.tanin.qingyu.core.adapter.importer.ClashYamlImporter
import cc.tanin.qingyu.core.adapter.importer.SingBoxImporter
import cc.tanin.qingyu.core.adapter.importer.StashImporter
import cc.tanin.qingyu.core.model.DnsEnhancedMode
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-126：StashImporter + SingBoxImporter。
 * 样例一律使用 example.com / example.invalid 占位，不含真实凭据。
 * 「输出有效 Mihomo YAML」以 MihomoAdapter 渲染 + ClashYamlImporter
 * 回读双向验证，不只断言 IR 字段。
 */
class StashAndSingBoxImporterTest {

    private val stashImporter = StashImporter()
    private val singBoxImporter = SingBoxImporter()

    private fun lossText(result: ImportResult): String =
        result.lossReport.items.joinToString("\n") {
            "${it.severity} ${it.code} ${it.sourceItem} ${it.reason} ${it.fallback}"
        }

    private fun renderMihomoYaml(config: QingyuConfig): String {
        val rendered = MihomoAdapter().render(config)
        assertTrue(
            "渲染校验应通过：${rendered.validation.issues}",
            rendered.validation.isValid,
        )
        assertNotNull("应渲染出 Mihomo YAML", rendered.content)
        return rendered.content!!
    }

    private fun assertRoundTrips(config: QingyuConfig): String {
        val yaml = renderMihomoYaml(config)
        val reparsed = ClashYamlImporter().importConfig(yaml)
        assertNotNull("渲染出的 YAML 应可被 ClashYamlImporter 回读", reparsed.config)
        assertTrue(reparsed.validation.isValid)
        return yaml
    }

    // ------------------------------------------------------------ Stash

    private val stashYaml = """
        mixed-port: 7890
        mode: rule
        log-level: info
        dns:
          enable: true
          enhanced-mode: fake-ip
          fake-ip-range: 198.18.0.1/16
          nameserver:
            - https://dns.example.com/dns-query
        proxies:
          - name: HK-SS
            type: ss
            server: hk.example.com
            port: 8388
            cipher: aes-128-gcm
            password: example-ss-password
            udp: true
          - name: JP-VLESS
            type: vless
            server: jp.example.com
            port: 443
            uuid: 00000000-0000-4000-8000-000000000002
            tls: true
            servername: jp.example.com
            network: ws
            ws-opts:
              path: /example-ws
              headers:
                Host: cdn.example.com
        proxy-groups:
          - name: PROXY
            type: select
            proxies: [HK-SS, JP-VLESS, DIRECT]
          - name: Smart
            type: smart
            proxies: [HK-SS, JP-VLESS]
            test-url: https://www.example.com/generate_204
            interval: 300
        rules:
          - DOMAIN-SUFFIX,example.invalid,DIRECT
          - MATCH,PROXY
        script:
          shortcuts:
            example-shortcut: "example-script-body"
        script-providers:
          example-provider:
            url: https://example.com/script.js
            interval: 86400
        mitm:
          enabled: true
          hostname: [example.com]
    """.trimIndent()

    @Test
    fun stashSniffRecognizesStashMarkersOnly() {
        assertTrue(StashImporter.sniff(stashYaml))
        assertTrue(stashImporter.canImport(stashYaml))
        val plainClash = """
            proxies:
              - {name: A, type: ss, server: a.example.com, port: 8388, cipher: aes-128-gcm, password: example-password}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        assertFalse("纯 Clash YAML 不应被 Stash 嗅探抢单", StashImporter.sniff(plainClash))
        assertTrue("已知来源时 hint 可放行", stashImporter.canImport(plainClash, hint = "stash.yaml"))
        assertFalse(StashImporter.sniff(""))
        assertFalse(StashImporter.sniff("""{"outbounds": []}"""))
    }

    @Test
    fun formatSnifferRoutesStashAndSingBox() {
        assertEquals(SourceFormat.STASH_YAML, FormatSniffer.sniff(stashYaml).format)
        val plainClash = """
            proxies:
              - {name: A, type: ss, server: a.example.com, port: 8388, cipher: aes-128-gcm, password: example-password}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        assertEquals(SourceFormat.MIHOMO_YAML, FormatSniffer.sniff(plainClash).format)
        assertEquals(SourceFormat.SING_BOX_JSON, FormatSniffer.sniff(singBoxJson).format)
        val wrapped = java.util.Base64.getEncoder().encodeToString(stashYaml.toByteArray(Charsets.UTF_8))
        val decoded = FormatSniffer.sniff(wrapped)
        assertEquals(SourceFormat.BASE64_SUBSCRIPTION, decoded.format)
        assertEquals(SourceFormat.STASH_YAML, decoded.innerFormat)
    }

    @Test
    fun stashImportMapsExtensionsAndReportsPrivateSections() {
        val result = stashImporter.importConfig(stashYaml, ImportOptions(sourceName = "stash.yaml"))
        assertTrue(result.isSuccess)
        assertEquals("stash-yaml", result.sourceFormat)
        val config = result.config!!
        assertEquals("stash-yaml", config.metadata.sourceFormat)
        assertEquals(listOf("HK-SS", "JP-VLESS"), config.proxies.map { it.name })
        assertEquals(2, config.proxyGroups.size)
        assertEquals(2, config.rules.size)
        assertTrue(config.dns.enabled)
        assertEquals(DnsEnhancedMode.FAKE_IP, config.dns.enhancedMode)

        // smart 组近似 select，test-url 映射为 url。
        val smart = config.proxyGroups.first { it.name == "Smart" }
        assertEquals(ProxyGroupType.SELECT, smart.type)
        assertEquals("https://www.example.com/generate_204", smart.url)
        assertFalse(smart.extensions.containsKey("test-url"))

        // 私有段逐项 UNSUPPORTED，内容不进 IR / LossReport。
        val privateSections = result.lossReport.items
            .filter { it.code == "stash.private-section" }
            .map { it.sourceItem }
        assertEquals(setOf("script", "script-providers", "mitm"), privateSections.toSet())
        assertTrue(
            result.lossReport.items
                .filter { it.code == "stash.private-section" }
                .all { it.severity == LossSeverity.UNSUPPORTED },
        )
        assertFalse(config.extensions.containsKey("script"))
        assertFalse(config.extensions.containsKey("mitm"))
        assertFalse(lossText(result).contains("example-script-body"))
        assertTrue(lossText(result).contains("stash.group-type"))
        assertTrue(lossText(result).contains("stash.field-mapped"))

        val yaml = assertRoundTrips(config)
        assertTrue(yaml.contains("HK-SS"))
        assertTrue(yaml.contains("MATCH,PROXY"))
        assertFalse(yaml.contains("example-script-body"))
    }

    @Test
    fun stashImportPlainClashYamlStillWorks() {
        val plainClash = """
            proxies:
              - {name: A, type: trojan, server: a.example.com, port: 443, password: example-password, sni: a.example.com}
            proxy-groups:
              - {name: PROXY, type: select, proxies: [A, DIRECT]}
            rules:
              - MATCH,PROXY
        """.trimIndent()
        val result = stashImporter.importConfig(plainClash)
        assertTrue(result.isSuccess)
        assertEquals(1, result.config!!.proxies.size)
        assertTrue(result.lossReport.items.none { it.code.startsWith("stash.") })
        assertRoundTrips(result.config!!)
    }

    @Test
    fun stashDedupesProxyAndGroupNames() {
        val yaml = """
            proxies:
              - {name: Node, type: ss, server: a.example.com, port: 8388, cipher: aes-128-gcm, password: example-password}
              - {name: Node, type: ss, server: b.example.com, port: 8388, cipher: aes-128-gcm, password: example-password}
              - {name: DIRECT, type: ss, server: c.example.com, port: 8388, cipher: aes-128-gcm, password: example-password}
            proxy-groups:
              - {name: Node, type: select, proxies: [Node, DIRECT]}
            rules:
              - MATCH,Node
        """.trimIndent()
        val result = stashImporter.importConfig(yaml)
        assertTrue(result.isSuccess)
        val config = result.config!!
        val allNames = config.proxies.map { it.name } + config.proxyGroups.map { it.name }
        assertEquals("去重后名字应唯一", allNames.size, allNames.toSet().size)
        assertFalse(allNames.contains("DIRECT"))
        assertTrue(lossText(result).contains("stash.duplicate-name"))
        // 渲染不应因重名校验失败。
        renderMihomoYaml(config)
    }

    @Test
    fun stashRejectsEmptyAndUnrecognizedAndStrictLoss() {
        assertNull(stashImporter.importConfig("").config)
        assertNull(stashImporter.importConfig("hello: world").config)
        val strict = stashImporter.importConfig(stashYaml, ImportOptions(strict = true))
        assertFalse("严格模式下私有段损失应使校验失败", strict.validation.isValid)
        assertNotNull(strict.config)
    }

    // ------------------------------------------------------------ sing-box

    private val singBoxJson = """
        {
          "log": {"level": "warn", "timestamp": true},
          "dns": {
            "servers": [
              {"type": "https", "tag": "dns-remote", "server": "dns.example.com", "path": "/dns-query"},
              {"type": "udp", "tag": "dns-local", "server": "192.0.2.53"}
            ],
            "rules": [
              {"domain_suffix": ["example.invalid"], "server": "dns-local"}
            ],
            "final": "dns-remote",
            "strategy": "ipv4_only"
          },
          "inbounds": [
            {"type": "mixed", "tag": "mixed-in", "listen": "127.0.0.1", "listen_port": 7890}
          ],
          "outbounds": [
            {"type": "selector", "tag": "proxy", "outbounds": ["auto", "ss-example", "direct"], "default": "ss-example"},
            {"type": "urltest", "tag": "auto", "outbounds": ["ss-example", "vmess-example"], "url": "https://www.example.com/generate_204", "interval": "3m", "tolerance": 50},
            {"type": "shadowsocks", "tag": "ss-example", "server": "ss.example.com", "server_port": 8388, "method": "2022-blake3-aes-128-gcm", "password": "example-ss-password", "network": "tcp"},
            {"type": "vmess", "tag": "vmess-example", "server": "vmess.example.com", "server_port": 443, "uuid": "00000000-0000-4000-8000-000000000001", "security": "auto", "alter_id": 0,
             "transport": {"type": "ws", "path": "/example-ws", "headers": {"Host": "vmess.example.com"}},
             "tls": {"enabled": true, "server_name": "vmess.example.com", "utls": {"enabled": true, "fingerprint": "chrome"}}},
            {"type": "vless", "tag": "vless-example", "server": "vless.example.com", "server_port": 443, "uuid": "00000000-0000-4000-8000-000000000002", "flow": "xtls-rprx-vision",
             "tls": {"enabled": true, "server_name": "www.example.com", "utls": {"enabled": true, "fingerprint": "chrome"},
                     "reality": {"enabled": true, "public_key": "example-reality-public-key", "short_id": "0123456789abcdef"}}},
            {"type": "trojan", "tag": "trojan-example", "server": "trojan.example.com", "server_port": 443, "password": "example-trojan-password",
             "tls": {"enabled": true, "server_name": "trojan.example.com"}},
            {"type": "hysteria2", "tag": "hy2-example", "server": "hy2.example.com", "server_port": 443, "password": "example-hy2-password",
             "obfs": {"type": "salamander", "password": "example-obfs-password"},
             "tls": {"enabled": true, "server_name": "hy2.example.com", "alpn": ["h3"]}},
            {"type": "tuic", "tag": "tuic-example", "server": "tuic.example.com", "server_port": 443, "uuid": "00000000-0000-4000-8000-000000000003", "password": "example-tuic-password",
             "congestion_control": "bbr", "udp_relay_mode": "native",
             "tls": {"enabled": true, "server_name": "tuic.example.com", "alpn": ["h3"]}},
            {"type": "direct", "tag": "direct"}
          ],
          "route": {
            "rules": [
              {"action": "sniff"},
              {"protocol": "dns", "action": "hijack-dns"},
              {"domain": ["exact.example.invalid"], "outbound": "direct"},
              {"domain_suffix": ["example.invalid"], "outbound": "direct"},
              {"domain_keyword": ["example-keyword"], "outbound": "proxy"},
              {"ip_cidr": ["192.0.2.0/24", "2001:db8::/32"], "outbound": "direct"},
              {"ip_is_private": true, "outbound": "direct"}
            ],
            "final": "proxy",
            "auto_detect_interface": true
          }
        }
    """.trimIndent()

    @Test
    fun singBoxSniff() {
        assertTrue(SingBoxImporter.sniff(singBoxJson))
        assertTrue(singBoxImporter.canImport(singBoxJson))
        assertTrue(SingBoxImporter.sniff("""{"route": {"rules": []}}"""))
        assertFalse(SingBoxImporter.sniff("""{"servers": []}"""))
        assertFalse(SingBoxImporter.sniff("proxies:\n  - name: A"))
        assertFalse(SingBoxImporter.sniff(""))
    }

    @Test
    fun singBoxImportMainstreamOutboundsAndRules() {
        val result = singBoxImporter.importConfig(singBoxJson, ImportOptions(sourceName = "sing-box.json"))
        assertTrue("导入应成功：${result.validation.issues}", result.isSuccess)
        assertEquals("sing-box-json", result.sourceFormat)
        val config = result.config!!

        // 六类主流协议全部建模。
        val byName = config.proxies.associateBy { it.name }
        assertEquals(
            setOf("shadowsocks", "vmess", "vless", "trojan", "hysteria2", "tuic"),
            config.proxies.map { it.type }.toSet(),
        )
        val ss = byName["ss-example"] as ProxySpec.Shadowsocks
        assertEquals("2022-blake3-aes-128-gcm", ss.cipher)
        assertFalse("network=tcp 应关闭 UDP", ss.udp)
        val vmess = byName["vmess-example"] as ProxySpec.Vmess
        assertEquals("ws", vmess.transport.network)
        assertEquals("/example-ws", vmess.transport.path)
        assertEquals("vmess.example.com", vmess.transport.host)
        assertTrue(vmess.tls.enabled)
        assertEquals("chrome", vmess.tls.fingerprint)
        val vless = byName["vless-example"] as ProxySpec.Vless
        assertEquals("xtls-rprx-vision", vless.flow)
        assertEquals("example-reality-public-key", vless.tls.realityPublicKey)
        assertEquals("0123456789abcdef", vless.tls.realityShortId)
        val hy2 = byName["hy2-example"] as ProxySpec.Hysteria2
        assertEquals("salamander", hy2.obfs)
        assertEquals(listOf("h3"), hy2.tls.alpn)
        val tuic = byName["tuic-example"] as ProxySpec.Tuic
        assertEquals("bbr", tuic.congestionControl)
        assertEquals("native", tuic.udpRelayMode)

        // selector default 置首，direct 映射 DIRECT；urltest interval 解析。
        val proxyGroup = config.proxyGroups.first { it.name == "proxy" }
        assertEquals(ProxyGroupType.SELECT, proxyGroup.type)
        assertEquals(listOf("ss-example", "auto", "DIRECT"), proxyGroup.proxies)
        val auto = config.proxyGroups.first { it.name == "auto" }
        assertEquals(ProxyGroupType.URL_TEST, auto.type)
        assertEquals(180, auto.intervalSeconds)
        assertEquals(50, auto.tolerance)

        // 四类基础规则 + 私网 + MATCH；sniff / hijack-dns 记损失。
        val ruleTypes = config.rules.map { it.type }
        assertTrue(ruleTypes.containsAll(listOf("DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "IP-CIDR", "IP-CIDR6", "GEOIP", "MATCH")))
        val ipRule = config.rules.first { it.type == "IP-CIDR" }
        assertEquals("192.0.2.0/24", ipRule.payload)
        assertEquals("DIRECT", ipRule.policy)
        assertTrue(ipRule.options.contains("no-resolve"))
        assertEquals("proxy", config.rules.last().policy)
        assertEquals(2, result.lossReport.items.count { it.code == "sing-box.route-action" })

        // DNS 与入站。
        assertTrue(config.dns.enabled)
        assertEquals("https://dns.example.com/dns-query", config.dns.nameserver.first())
        assertEquals(listOf("192.0.2.53"), config.dns.nameserverPolicy["+.example.invalid"])
        assertEquals(1, config.listeners.size)
        assertEquals(7890, config.listeners.single().port)

        // LossReport 不含凭据。
        val losses = lossText(result)
        assertFalse(losses.contains("example-ss-password"))
        assertFalse(losses.contains("00000000-0000-4000-8000-000000000001"))
        assertFalse(losses.contains("example-obfs-password"))

        val yaml = assertRoundTrips(config)
        assertTrue(yaml.contains("type: ss") || yaml.contains("type: \"ss\""))
        assertTrue(yaml.contains("DOMAIN-SUFFIX,example.invalid,DIRECT"))
        assertTrue(yaml.contains("MATCH,proxy"))
    }

    @Test
    fun singBoxDedupesDuplicateTagsAndReservedNames() {
        val json = """
            {
              "outbounds": [
                {"type": "selector", "tag": "proxy", "outbounds": ["node", "DIRECT"]},
                {"type": "shadowsocks", "tag": "node", "server": "a.example.com", "server_port": 8388, "method": "aes-128-gcm", "password": "example-password"},
                {"type": "shadowsocks", "tag": "node", "server": "b.example.com", "server_port": 8388, "method": "aes-128-gcm", "password": "example-password"},
                {"type": "trojan", "tag": "DIRECT", "server": "c.example.com", "server_port": 443, "password": "example-password", "tls": {"enabled": true, "server_name": "c.example.com"}},
                {"type": "direct", "tag": "direct"}
              ],
              "route": {"final": "proxy"}
            }
        """.trimIndent()
        val result = singBoxImporter.importConfig(json)
        assertTrue(result.isSuccess)
        val config = result.config!!
        val allNames = config.proxies.map { it.name } + config.proxyGroups.map { it.name }
        assertEquals(allNames.size, allNames.toSet().size)
        assertTrue(allNames.contains("node"))
        assertTrue(allNames.contains("node #2"))
        assertFalse("保留名 DIRECT 不应被节点占用", config.proxies.any { it.name == "DIRECT" })
        // 组内引用按 tag 精确解析：node 取首个同名节点；
        // DIRECT 是那个 trojan 节点的 tag，解析到它改名后的 DIRECT #2，
        // 而不是 Mihomo 内置策略。
        assertEquals(
            listOf("node", "DIRECT #2"),
            config.proxyGroups.single().proxies,
        )
        assertTrue(lossText(result).contains("sing-box.duplicate-name"))
        renderMihomoYaml(config)
    }

    @Test
    fun singBoxRouteLogicInvertAndUnknownCondition() {
        val json = """
            {
              "outbounds": [
                {"type": "selector", "tag": "proxy", "outbounds": ["direct"]},
                {"type": "direct", "tag": "direct"}
              ],
              "route": {
                "rules": [
                  {"domain_suffix": ["example.com", "example.org"], "network": "udp", "outbound": "proxy"},
                  {"domain_keyword": ["ads-example"], "invert": true, "outbound": "direct"},
                  {"wifi_ssid": ["ExampleWiFi"], "domain_suffix": ["example.net"], "outbound": "direct"},
                  {"port": [443], "action": "reject", "method": "drop"},
                  {"domain_regex": ["^example\\\\.invalid$"], "outbound": "proxy"}
                ],
                "final": "direct"
              }
            }
        """.trimIndent()
        val result = singBoxImporter.importConfig(json)
        assertTrue(result.isSuccess)
        val config = result.config!!
        val andRule = config.rules.first { it.type == "AND" }
        assertEquals("proxy", andRule.policy)
        assertTrue(andRule.payload.contains("DOMAIN-SUFFIX,example.com"))
        assertTrue(andRule.payload.contains("NETWORK,UDP"))
        val notRule = config.rules.first { it.type == "NOT" }
        assertTrue(notRule.payload.contains("DOMAIN-KEYWORD,ads-example"))
        assertTrue(config.rules.any { it.type == "DST-PORT" && it.policy == "REJECT-DROP" })
        assertTrue(config.rules.any { it.type == "DOMAIN-REGEX" })
        // wifi_ssid 条件整条丢弃并记损失，不放宽匹配。
        assertFalse(config.rules.any { it.payload.contains("example.net") })
        assertTrue(lossText(result).contains("wifi_ssid"))
        val yaml = assertRoundTrips(config)
        assertTrue(yaml.contains("AND,"))
    }

    @Test
    fun singBoxDnsFakeIpTunAndExperimental() {
        val json = """
            {
              "dns": {
                "servers": [
                  {"type": "fakeip", "tag": "dns-fake", "inet4_range": "198.18.0.0/15"},
                  {"type": "tls", "tag": "dns-tls", "server": "dot.example.com"},
                  {"type": "local", "tag": "dns-local"}
                ],
                "client_subnet": "192.0.2.0/24"
              },
              "inbounds": [
                {"type": "tun", "tag": "tun-in", "address": ["172.19.0.1/30"], "mtu": 9000,
                 "auto_route": true, "strict_route": true, "stack": "mixed",
                 "platform": {"http_proxy": {"enabled": true}}}
              ],
              "outbounds": [
                {"type": "direct", "tag": "direct"}
              ],
              "route": {"final": "direct", "auto_detect_interface": true},
              "experimental": {
                "clash_api": {"external_controller": "127.0.0.1:9090", "secret": "example-secret", "external_ui": "ui"},
                "cache_file": {"enabled": true}
              },
              "endpoints": [{"type": "wireguard", "tag": "wg-endpoint"}],
              "services": [{"type": "derp", "tag": "derp-service"}],
              "x-unknown-example": true
            }
        """.trimIndent()
        val result = singBoxImporter.importConfig(json)
        assertTrue(result.isSuccess)
        val config = result.config!!
        assertTrue(config.dns.enabled)
        assertEquals(DnsEnhancedMode.FAKE_IP, config.dns.enhancedMode)
        assertEquals("198.18.0.0/15", config.dns.fakeIpRange)
        assertEquals(listOf("tls://dot.example.com"), config.dns.nameserver)
        assertTrue(config.tun.enabled)
        assertTrue(config.tun.autoRoute)
        assertTrue(config.tun.autoDetectInterface)
        assertEquals(9000, config.tun.mtu)
        assertEquals("127.0.0.1:9090", config.general.externalController)

        val losses = lossText(result)
        assertTrue(losses.contains("dns.client_subnet"))
        assertTrue(losses.contains("platform"))
        assertTrue(losses.contains("experimental.clash_api.secret"))
        assertTrue(losses.contains("experimental.cache_file"))
        assertTrue(losses.contains("wg-endpoint"))
        assertTrue(losses.contains("derp-service"))
        assertTrue(losses.contains("x-unknown-example"))
        assertFalse("secret 值不得进入报告", losses.contains("example-secret"))
        assertTrue(
            result.lossReport.items
                .filter { it.code == "sing-box.endpoints" || it.code == "sing-box.services" }
                .all { it.severity == LossSeverity.UNSUPPORTED },
        )
    }

    @Test
    fun singBoxInvalidOutboundUnknownProtocolAndDetour() {
        val json = """
            {
              "outbounds": [
                {"type": "selector", "tag": "proxy", "outbounds": ["broken", "mystery", "chained", "direct"]},
                {"type": "shadowsocks", "tag": "broken", "server": "", "server_port": 0, "method": "aes-128-gcm", "password": "example-password"},
                {"type": "anytls", "tag": "mystery", "server": "any.example.com", "server_port": 443, "password": "example-password"},
                {"type": "trojan", "tag": "chained", "server": "chain.example.com", "server_port": 443, "password": "example-password",
                 "detour": "direct", "multiplex": {"enabled": true, "protocol": "smux"},
                 "tls": {"enabled": true, "server_name": "chain.example.com"}},
                {"type": "direct", "tag": "direct"}
              ],
              "route": {
                "rules": [
                  {"domain_suffix": ["broken.example.invalid"], "outbound": "broken"}
                ],
                "final": "proxy"
              }
            }
        """.trimIndent()
        val result = singBoxImporter.importConfig(json)
        assertTrue(result.isSuccess)
        val config = result.config!!
        assertFalse(config.proxies.any { it.name == "broken" })
        val mystery = config.proxies.first { it.name == "mystery" }
        assertTrue(mystery is ProxySpec.Unknown)
        assertEquals("anytls", mystery.type)
        val chained = config.proxies.first { it.name == "chained" }
        assertEquals("DIRECT", chained.extensions["dialer-proxy"])
        assertEquals(
            listOf("mystery", "chained", "DIRECT"),
            config.proxyGroups.single().proxies,
        )
        assertFalse(config.rules.any { it.payload.contains("broken.example.invalid") })
        val losses = lossText(result)
        assertTrue(losses.contains("sing-box.outbound-invalid"))
        assertTrue(losses.contains("proxy.protocol"))
        assertTrue(losses.contains("sing-box.multiplex"))
        val yaml = renderMihomoYaml(config)
        assertTrue(yaml.contains("dialer-proxy"))
    }

    @Test
    fun singBoxPluginAndHysteria2PortHopping() {
        val json = """
            {
              "outbounds": [
                {"type": "shadowsocks", "tag": "ss-obfs", "server": "ss.example.com", "server_port": 8388,
                 "method": "aes-128-gcm", "password": "example-password",
                 "plugin": "obfs-local", "plugin_opts": "obfs=http;obfs-host=cdn.example.com"},
                {"type": "hysteria2", "tag": "hy2-hop", "server": "hy2.example.com",
                 "server_ports": ["20000:30000"], "hop_interval": "30s",
                 "password": "example-password", "up_mbps": 100, "down_mbps": 200,
                 "tls": {"enabled": true, "server_name": "hy2.example.com"}},
                {"type": "direct", "tag": "direct"}
              ],
              "route": {"final": "direct"}
            }
        """.trimIndent()
        val result = singBoxImporter.importConfig(json)
        assertTrue(result.isSuccess)
        val config = result.config!!
        val ss = config.proxies.first { it.name == "ss-obfs" } as ProxySpec.Shadowsocks
        assertEquals("obfs", ss.plugin)
        assertTrue(ss.pluginOpts.contains("mode=http"))
        assertTrue(ss.pluginOpts.contains("host=cdn.example.com"))
        val hy2 = config.proxies.first { it.name == "hy2-hop" } as ProxySpec.Hysteria2
        assertEquals(20000, hy2.port)
        assertEquals("20000:30000", hy2.ports)
        assertEquals(30, hy2.hopIntervalSeconds)
        assertEquals("100 Mbps", hy2.bandwidthUp)
        assertEquals("200 Mbps", hy2.bandwidthDown)
        assertRoundTrips(config)
    }

    @Test
    fun singBoxRejectsEmptyInvalidAndUnrecognized() {
        assertNull(singBoxImporter.importConfig("").config)
        val invalid = singBoxImporter.importConfig("""{"outbounds": [}""")
        assertNull(invalid.config)
        assertTrue(invalid.validation.errors.any { it.code == "sing-box.parse" })
        val unrecognized = singBoxImporter.importConfig("""{"servers": []}""")
        assertNull(unrecognized.config)
        assertTrue(unrecognized.validation.errors.any { it.code == "sing-box.unrecognized" })
        val strict = singBoxImporter.importConfig(singBoxJson, ImportOptions(strict = true))
        assertFalse(strict.validation.isValid)
        assertNotNull(strict.config)
    }

    @Test
    fun singBoxRouteFinalDefaultsToFirstOutbound() {
        val json = """
            {
              "outbounds": [
                {"type": "selector", "tag": "proxy", "outbounds": ["direct"]},
                {"type": "direct", "tag": "direct"}
              ],
              "route": {"rules": [{"domain_suffix": ["example.invalid"], "outbound": "direct"}]}
            }
        """.trimIndent()
        val result = singBoxImporter.importConfig(json)
        assertTrue(result.isSuccess)
        val match = result.config!!.rules.last()
        assertEquals("MATCH", match.type)
        assertEquals("proxy", match.policy)
    }
}
