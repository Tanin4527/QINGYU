package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.FormatSniffer
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.SourceFormat
import cc.tanin.qingyu.core.adapter.engine.MihomoAdapter
import cc.tanin.qingyu.core.adapter.importer.QuantumultXImporter
import cc.tanin.qingyu.core.adapter.importer.ShadowrocketImporter
import cc.tanin.qingyu.core.adapter.importer.SingBoxImporter
import cc.tanin.qingyu.core.adapter.importer.StashImporter
import cc.tanin.qingyu.core.adapter.importer.UriImporter
import cc.tanin.qingyu.core.loon.LoonConfConverter
import cc.tanin.qingyu.core.loon.UriParser
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.parser.UniversalResourceParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * 全格式配置转换保真度回归测试（覆盖 Surge / Loon / Quantumult X / Shadowrocket /
 * Stash / sing-box / Clash YAML / 分享 URI & Base64 订阅）。
 */
class ConversionFidelityTest {

    private val adapter = MihomoAdapter()
    private val dummyRealityPubKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

    @Test
    fun surgeFullConfigSniffsAndConvertsAllProtocolsGroupsAndRules() {
        val conf = """
            [General]
            loglevel = notify
            dns-server = 223.5.5.5, 119.29.29.29
            encrypted-dns-server = https://dns.alidns.com/dns-query
            skip-proxy = 127.0.0.1, 192.168.0.0/16
            ipv6 = true
            proxy-test-url = http://www.gstatic.com/generate_204

            [Proxy]
            HK-SS = ss, hk.example.com, 8388, encrypt-method=aes-256-gcm, password=dummy-ss-pass, obfs=tls, obfs-host=cdn.example.com, udp-relay=true, tfo=true
            JP-VMess = vmess, jp.example.com, 443, username=11111111-1111-1111-1111-111111111111, ws=true, ws-path=/vmess, ws-headers=Host:jp-ws.example.com, tls=true, sni=jp-ws.example.com, skip-cert-verify=true
            SG-Trojan = trojan, sg.example.com, 443, password=dummy-tr-pass, sni=sg.example.com, ws=true, ws-path=/tr, ws-headers=Host:sg-tr.example.com
            US-Hy2 = hysteria2, us.example.com, 8443, password=dummy-hy2-pass, download-bandwidth=100, sni=us.example.com, skip-cert-verify=true, port-hopping=20000-30000
            UK-Tuic = tuic-v5, uk.example.com, 443, uuid=22222222-2222-2222-2222-222222222222, password=dummy-tuic-pass, sni=uk.example.com, alpn=h3, skip-cert-verify=true
            DE-Snell = snell, de.example.com, 6160, psk=dummy-snell-psk, version=4, obfs=http, obfs-host=de.example.com
            FR-Socks5 = socks5, fr.example.com, 1080, username=user1, password=pass1
            FR-Socks5-TLS = socks5-tls, fr.example.com, 1443, username=user1, password=pass1, sni=fr.example.com, skip-cert-verify=true
            NL-HTTP = https, nl.example.com, 443, username=u2, password=p2, sni=nl.example.com
            WG-Node = wireguard, section-name=WG1

            [WireGuard WG1]
            private-key = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
            self-ip = 10.66.66.2
            self-ip-v6 = fd42:42:42::2
            mtu = 1420
            peer = (public-key = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=, allowed-ips = "0.0.0.0/0, ::/0", endpoint = wg.example.com:51820, preshared-key = CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC=, reserved = [1, 2, 3])

            [Proxy Group]
            Proxy = select, Auto, HK-SS, JP-VMess, SG-Trojan, US-Hy2, UK-Tuic, DE-Snell, FR-Socks5, FR-Socks5-TLS, NL-HTTP, WG-Node, SubGroup, AllSelect, SmartGroup, HomeSSID, DIRECT
            Auto = url-test, HK-SS, JP-VMess, url=http://www.gstatic.com/generate_204, interval=300, tolerance=50
            SubGroup = select, policy-path=https://sub.example.com/surge.list, policy-regex-filter=(HK|JP), update-interval=86400
            AllSelect = select, include-all-proxies=1, policy-regex-filter=^HK
            SmartGroup = smart, HK-SS, JP-VMess, url=http://www.gstatic.com/generate_204, interval=300
            HomeSSID = subnet, default = Proxy, "MyWifi" = DIRECT

            [Rule]
            DOMAIN-WILDCARD,*.anthropic.com,Proxy
            IP-ASN,13335,Proxy,no-resolve
            SRC-IP,192.168.1.100,DIRECT
            RULE-SET,https://rules.example.com/reject.list,REJECT-TINYGIF
            DOMAIN-SET,https://rules.example.com/direct-domains.list,DIRECT
            AND,((DOMAIN-SUFFIX,example.org),(DEST-PORT,8443)),Proxy
            USER-AGENT,*Twitter*,Proxy
            URL-REGEX,^https://ads\.example\.com,REJECT
            FINAL,Proxy,dns-failed

            [Host]
            *.lan = 192.168.1.1
            corp.example.com = server:8.8.8.8

            [URL Rewrite]
            ^https?://(www.)?g.cn https://www.google.com 302

            [MITM]
            hostname = *.example.com
        """.trimIndent()

        assertEquals(SourceFormat.SURGE_INI, FormatSniffer.sniff(conf, "surge.conf").format)

        val res = LoonConfConverter.convert(conf, "surge.conf")
        val yaml = res.yaml
        assertEquals(10, res.report.convertedProxies)
        assertTrue(yaml.contains("ipv6: true"))
        assertTrue(yaml.contains("https://dns.alidns.com/dns-query"))
        assertTrue(yaml.contains("- name: \"JP-VMess\""))
        assertTrue(yaml.contains("uuid: \"11111111-1111-1111-1111-111111111111\""))
        assertTrue(yaml.contains("path: \"/vmess\""))
        assertTrue(yaml.contains("- name: \"UK-Tuic\""))
        assertTrue(yaml.contains("type: tuic"))
        assertTrue(yaml.contains("ports: \"20000-30000\""))
        assertTrue(yaml.contains("- name: \"FR-Socks5-TLS\""))
        assertTrue(yaml.contains("username: \"user1\""))
        assertTrue(yaml.contains("password: \"pass1\""))
        assertTrue(yaml.contains("- name: \"WG-Node\""))
        assertTrue(yaml.contains("reserved: [1, 2, 3]"))
        // CONV-168：include-all-proxies 原生映射，不再写会混入订阅节点的 include-all
        assertTrue(yaml.contains("include-all-proxies: true"))
        assertFalse(yaml.contains("include-all: true"))
        assertTrue(yaml.contains("use: [\"SubGroup_sub\"]"))
        assertTrue(yaml.contains("filter: '(HK|JP)'"))
        assertTrue(yaml.contains("- name: \"SmartGroup\"\n    type: url-test"))
        assertTrue(yaml.contains("\"DOMAIN-WILDCARD,*.anthropic.com,Proxy\""))
        assertTrue(yaml.contains("\"IP-ASN,13335,Proxy,no-resolve\""))
        assertTrue(yaml.contains("\"SRC-IP-CIDR,192.168.1.100/32,DIRECT\""))
        assertTrue(yaml.contains("behavior: domain"))
        assertTrue(yaml.contains("behavior: classical"))
        // Unsupported features reported clearly
        assertTrue(res.report.warnings.any { "USER-AGENT" in it })
        assertTrue(res.report.warnings.any { "URL-REGEX" in it })
        assertTrue(res.report.warnings.any { "MITM" in it })
        assertTrue(res.report.warnings.any { "URL Rewrite" in it })
        // CONV-168：FINAL 附加选项 dns-failed 明确告警，不静默丢弃
        assertTrue(res.report.warnings.any { "FINAL" in it && "dns-failed" in it })
    }

    @Test
    fun loonFullConfigConvertsTuicSalsa20PositionalRemoteFilterAndIpv6() {
        val conf = """
            [General]
            ipv6 = true
            dns-server = 223.5.5.5
            doh-server = https://dns.alidns.com/dns-query

            [Proxy]
            DE-Hy2 = Hysteria2, de.example.com, 8443, "dummy-hy2-pass", tls-name=de.example.com, skip-cert-verify=true, mport=20000-30000, download-bandwidth=100, upload-bandwidth=50, salsa20=obfs-secret
            AU-Tuic = Tuic, au.example.com, 443, "33333333-3333-3333-3333-333333333333", "dummy-tuic-pass", tls-name=au.example.com, alpn=h3, skip-cert-verify=true
            NL-AnyTLS = AnyTLS, nl.example.com, 443, "dummy-anytls-pass", tls-name=nl.example.com, skip-cert-verify=true

            [Remote Proxy]
            AirportSub = https://sub.example.com/loon, enabled=true

            [Remote Filter]
            HKFilter = NameKeyword, AirportSub, "HK", "香港"
            JPFilter = NameRegex, AirportSub, "(JP|日本)"

            [Proxy Group]
            Proxy = select, DE-Hy2, AU-Tuic, NL-AnyTLS, HKFilter, JPFilter, DIRECT

            [Rule]
            FINAL,Proxy

            [Plugin]
            https://plugins.example.com/adblock.plugin, enabled=true
        """.trimIndent()

        val res = LoonConfConverter.convert(conf, "loon.conf")
        val yaml = res.yaml
        assertEquals(3, res.report.convertedProxies)
        assertEquals(2, res.report.convertedFilters)
        assertTrue(yaml.contains("ipv6: true"))
        assertTrue(yaml.contains("obfs: salamander"))
        assertTrue(yaml.contains("obfs-password: \"obfs-secret\""))
        assertTrue(yaml.contains("- name: \"AU-Tuic\""))
        assertTrue(yaml.contains("type: tuic"))
        // CONV-167：筛选不再生成独立假组，内联进引用它的 Proxy 组（use + 多筛选正则并联）
        assertFalse(yaml.contains("- name: \"HKFilter\""))
        assertFalse(yaml.contains("- name: \"JPFilter\""))
        assertTrue(yaml.contains("use: [\"AirportSub\"]"))
        assertTrue(yaml.contains("filter: '(?:(?i)(HK|香港))|(?:(JP|日本))'"))
        assertTrue(res.report.warnings.any { "Plugin" in it })
    }

    @Test
    fun quantumultXConvertsVmessCipherWsPluginHy2DnsRemoteAndPolicies() {
        val conf = """
            [dns]
            no-system
            server=223.5.5.5
            doh-server=https://dns.alidns.com/dns-query
            host=app.example.com:10.0.0.5

            [policy]
            static=Proxy, Auto, HK-Nodes, HK-SS, HK-SS-WS, JP-VMess, US-Hy2, direct
            url-latency-benchmark=Auto, HK-SS, JP-VMess, server-tag-regex=^(HK|JP), check-interval=300, tolerance=50
            round-robin=Balance, HK-SS, JP-VMess
            static=HK-Nodes, resource-tag-regex=^MainSub, server-tag-regex=HK
            ssid=NetPolicy, default=Proxy, "HomeWifi"=direct

            [server_remote]
            https://sub.example.com/qx, tag=MainSub, update-interval=86400, enabled=true

            [filter_remote]
            https://rules.example.com/qx-reject.list, tag=AdBlock, force-policy=reject-tinygif, update-interval=86400, enabled=true

            [server_local]
            shadowsocks=hk.example.com:8388, method=aes-256-gcm, password=dummy-ss-pass, obfs=tls, obfs-host=cdn.example.com, fast-open=true, tag=HK-SS
            shadowsocks=hk2.example.com:443, method=chacha20-ietf-poly1305, password=dummy-ss2, obfs=wss, obfs-host=ws.example.com, obfs-uri=/ssws, tls-verification=false, tag=HK-SS-WS
            vmess=jp.example.com:443, method=chacha20-ietf-poly1305, password=11111111-1111-1111-1111-111111111111, obfs=wss, obfs-host=jp.example.com, obfs-uri=/vmess, tls-verification=false, aead=true, tag=JP-VMess
            hysteria2=de.example.com:8443, password=dummy-hy2-pass, tls-host=de.example.com, tag=US-Hy2

            [filter_local]
            HOST-WILDCARD,*.anthropic.com,Proxy
            IP-ASN,13335,Proxy,no-resolve
            HOST,ads.example.com,reject-tinygif
            HOST,banner.example.com,reject-200
            HOST,drop.example.com,reject-no-drop
            USER-AGENT,*Twitter*,Proxy
            FINAL,Proxy

            [rewrite_local]
            ^https?://g.cn url 302 https://www.google.com
        """.trimIndent()

        val result = QuantumultXImporter().importConfig(conf, ImportOptions(sourceName = "qx.conf"))
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        val cfg = result.config!!

        // Proxies
        assertEquals(4, cfg.proxies.size)
        val vmess = cfg.proxies.first { it.name == "JP-VMess" } as ProxySpec.Vmess
        assertEquals("chacha20-poly1305", vmess.cipher) // mihomo-compatible!
        val ssWs = cfg.proxies.first { it.name == "HK-SS-WS" } as ProxySpec.Shadowsocks
        assertEquals("v2ray-plugin", ssWs.plugin)
        assertTrue(cfg.proxies.any { it.name == "US-Hy2" && it is ProxySpec.Hysteria2 })
        assertTrue((cfg.proxies.first { it.name == "HK-SS" } as ProxySpec.Shadowsocks).tfo)

        // DNS & hosts from [dns]
        assertTrue("223.5.5.5" in cfg.dns.nameserver)
        assertEquals("10.0.0.5", cfg.dns.hosts["app.example.com"])

        // Remote proxy & filter
        assertEquals(1, cfg.proxyProviders.size)
        assertEquals("MainSub", cfg.proxyProviders.single().name)
        assertEquals(1, cfg.ruleSets.size)
        assertEquals("AdBlock", cfg.ruleSets.single().name)

        // Groups: no fake reject-tinygif or key=value groups!
        val groupNames = cfg.proxyGroups.map { it.name }.toSet()
        assertFalse("reject-tinygif" in groupNames)
        assertFalse("reject-200" in groupNames)
        assertFalse("default=Proxy" in groupNames)
        val auto = cfg.proxyGroups.first { it.name == "Auto" }
        assertEquals(ProxyGroupType.URL_TEST, auto.type)
        // 显式成员原样保留；server-tag-regex 不再写成组 filter（mihomo 对
        // 显式 proxies 会忽略 filter，CONV-169）。
        assertEquals(listOf("HK-SS", "JP-VMess"), auto.proxies)
        assertEquals("", auto.filter)
        val hkNodes = cfg.proxyGroups.first { it.name == "HK-Nodes" }
        // resource-tag-regex 只匹配 provider 写入 use；server-tag-regex
        // 单独在导入期过滤本地节点写入 proxies，两者不共用 filter。
        assertEquals(listOf("MainSub"), hkNodes.use)
        assertEquals(listOf("HK-SS", "HK-SS-WS"), hkNodes.proxies)
        assertEquals("", hkNodes.filter)
        val netPol = cfg.proxyGroups.first { it.name == "NetPolicy" }
        assertEquals(listOf("Proxy", "DIRECT"), netPol.proxies)

        // Rules
        assertTrue(cfg.rules.any { it.type == "DOMAIN-WILDCARD" && it.payload == "*.anthropic.com" })
        assertTrue(cfg.rules.any { it.type == "IP-ASN" && it.payload == "13335" })
        assertTrue(cfg.rules.any { it.type == "RULE-SET" && it.payload == "AdBlock" && it.policy == "REJECT" })
        assertTrue(cfg.rules.any { it.payload == "ads.example.com" && it.policy == "REJECT" })

        // Rendered YAML must have unquoted bool in v2ray-plugin plugin-opts
        val rendered = adapter.render(cfg)
        assertTrue(rendered.isSuccess)
        val yaml = rendered.content!!
        assertTrue(yaml.contains("tls: true"))
        assertFalse(yaml.contains("tls: \"true\""))
        assertTrue(result.lossReport.items.any { it.code == "qx.private-section" })
        assertTrue(result.lossReport.items.any { it.code == "rule.type-unsupported" })
    }

    @Test
    fun quantumultXServerTagRegexFiltersLocalNodesAndResourceTagRegexMatchesProviders() {
        // CONV-169：无显式成员时 server-tag-regex 在导入期过滤本地节点，
        // US-01 不得误入组；resource-tag-regex 单独匹配 provider 写入 use。
        val conf = """
            [policy]
            static=Proxy, Auto, ResGroup, direct
            url-latency-benchmark=Auto, server-tag-regex=^(HK|JP), check-interval=300, tolerance=50
            static=ResGroup, resource-tag-regex=^MainSub, server-tag-regex=^HK

            [server_remote]
            https://sub.example.com/qx, tag=MainSub, update-interval=86400, enabled=true
            https://sub.example.com/qx2, tag=OtherSub, update-interval=86400, enabled=true

            [server_local]
            shadowsocks=hk.example.com:8388, method=aes-256-gcm, password=dummy-ss-pass, tag=HK-01
            shadowsocks=jp.example.com:8388, method=aes-256-gcm, password=dummy-ss-pass, tag=JP-01
            shadowsocks=us.example.com:8388, method=aes-256-gcm, password=dummy-ss-pass, tag=US-01

            [filter_local]
            FINAL,Proxy
        """.trimIndent()

        val result = QuantumultXImporter().importConfig(conf, ImportOptions(sourceName = "qx.conf"))
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        val cfg = result.config!!

        val auto = cfg.proxyGroups.first { it.name == "Auto" }
        assertEquals(listOf("HK-01", "JP-01"), auto.proxies)
        assertFalse("US-01" in auto.proxies)
        assertEquals("", auto.filter)
        assertTrue(auto.use.isEmpty())

        val resGroup = cfg.proxyGroups.first { it.name == "ResGroup" }
        assertEquals(listOf("MainSub"), resGroup.use)
        assertEquals(listOf("HK-01"), resGroup.proxies)
        assertEquals("", resGroup.filter)
    }

    @Test
    fun shadowrocketPreservesVlessUuidRealityShortIdAndTuic() {
        val conf = """
            [General]
            bypass-system = true
            dns-server = 223.5.5.5
            ipv6 = true
            prefer-ipv6 = false

            [Proxy]
            US-VLESS = vless, us.example.com, 443, username=22222222-2222-2222-2222-222222222222, flow=xtls-rprx-vision, reality-public-key=$dummyRealityPubKey, reality-short-id=abcd1234, sni=www.microsoft.com, tls=true, tfo=1
            UK-Tuic = tuic, uk.example.com, 443, uuid=33333333-3333-3333-3333-333333333333, password=dummy-tuic-pass, sni=uk.example.com, alpn=h3, allow-insecure=1

            [Proxy Group]
            PROXY = select, US-VLESS, UK-Tuic, DIRECT

            [Rule]
            RULE-SET,https://rules.example.com/sr-proxy.list,PROXY
            DOMAIN-SET,https://rules.example.com/sr-direct.list,DIRECT
            FINAL,PROXY,dns-failed
        """.trimIndent()

        val result = ShadowrocketImporter().importConfig(conf, ImportOptions(sourceName = "sr.conf"))
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        val cfg = result.config!!
        val vless = cfg.proxies.first { it.name == "US-VLESS" } as ProxySpec.Vless
        assertEquals("22222222-2222-2222-2222-222222222222", vless.uuid)
        assertEquals(dummyRealityPubKey, vless.tls.realityPublicKey)
        assertEquals("abcd1234", vless.tls.realityShortId)
        assertTrue(vless.tfo)
        assertTrue(cfg.proxies.any { it.name == "UK-Tuic" && it is ProxySpec.Tuic })
        assertEquals(2, cfg.ruleSets.size)
        assertTrue(cfg.general.ipv6)
    }

    @Test
    fun stashPreservesAnyTlsTfoStrategyIncludeAllAndMapsSmartToUrlTest() {
        val yamlIn = """
            # Stash config
            mixed-port: 7890
            mode: rule
            ipv6: true
            proxies:
              - name: HK-SS
                type: ss
                server: hk.example.com
                port: 8388
                cipher: aes-256-gcm
                password: dummy-ss-pass
                tfo: true
              - name: NL-AnyTLS
                type: anytls
                server: nl.example.com
                port: 443
                password: dummy-anytls-pass
                sni: nl.example.com
                skip-cert-verify: true
            proxy-groups:
              - name: SmartAuto
                type: smart
                proxies: [HK-SS, NL-AnyTLS]
                benchmark-url: http://www.gstatic.com/generate_204
                interval: 300
              - name: Balance
                type: load-balance
                strategy: consistent-hashing
                proxies: [HK-SS, NL-AnyTLS]
                url: http://www.gstatic.com/generate_204
                interval: 300
              - name: AllNodes
                type: select
                include-all: true
                filter: "HK"
            rules:
              - MATCH,SmartAuto
            tiles:
              - name: IPCheck
        """.trimIndent()

        val result = StashImporter().importConfig(yamlIn, ImportOptions(sourceName = "stash.yaml"))
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        val cfg = result.config!!
        assertTrue((cfg.proxies.first { it.name == "HK-SS" } as ProxySpec.Shadowsocks).tfo)
        assertTrue(cfg.proxies.any { it.name == "NL-AnyTLS" && it is ProxySpec.AnyTls })
        assertEquals(ProxyGroupType.URL_TEST, cfg.proxyGroups.first { it.name == "SmartAuto" }.type)
        assertEquals("consistent-hashing", cfg.proxyGroups.first { it.name == "Balance" }.strategy)
        assertTrue(cfg.proxyGroups.first { it.name == "AllNodes" }.includeAll)
        // mixed-port must NOT be reported as unknown field
        assertFalse(result.lossReport.items.any { it.sourceItem == "mixed-port" })
        // tiles reported as unsupported
        assertTrue(result.lossReport.items.any { "tiles" in it.sourceItem })

        val rendered = adapter.render(cfg).content!!
        assertTrue(rendered.contains("type: anytls"))
        assertTrue(rendered.contains("tfo: true"))
        assertTrue(rendered.contains("include-all: true"))
        assertTrue(rendered.contains("strategy: \"consistent-hashing\""))
    }

    @Test
    fun singBoxConvertsHy2PortsAnyTlsWgReservedGeoAndLogicalRules() {
        val json = """
            {
              "outbounds": [
                {"type": "selector", "tag": "Proxy", "outbounds": ["DE-Hy2", "CA-WG", "NL-AnyTLS", "direct"]},
                {
                  "type": "hysteria2", "tag": "DE-Hy2", "server": "de.example.com", "server_port": 8443,
                  "server_ports": ["20000:30000"], "password": "dummy-hy2-pass",
                  "up_mbps": 50, "down_mbps": 100, "tcp_fast_open": true,
                  "tls": {"enabled": true, "server_name": "de.example.com", "insecure": true}
                },
                {
                  "type": "wireguard", "tag": "CA-WG", "server": "wg.example.com", "server_port": 51820,
                  "local_address": ["10.66.66.2/32"], "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                  "peer_public_key": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=", "reserved": [1, 2, 3], "mtu": 1420
                },
                {
                  "type": "anytls", "tag": "NL-AnyTLS", "server": "nl.example.com", "server_port": 443,
                  "password": "dummy-anytls-pass", "tls": {"enabled": true, "server_name": "nl.example.com"}
                },
                {"type": "direct", "tag": "direct"}
              ],
              "route": {
                "rules": [
                  {"geoip": ["cn"], "outbound": "direct"},
                  {"geosite": ["geolocation-!cn"], "outbound": "Proxy"},
                  {
                    "type": "logical", "mode": "and",
                    "rules": [{"domain_suffix": ["example.com"]}, {"port": [8443]}],
                    "outbound": "Proxy"
                  }
                ],
                "final": "Proxy"
              }
            }
        """.trimIndent()

        val result = SingBoxImporter().importConfig(json, ImportOptions(sourceName = "singbox.json"))
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        val cfg = result.config!!
        val hy2 = cfg.proxies.first { it.name == "DE-Hy2" } as ProxySpec.Hysteria2
        assertEquals("20000-30000", hy2.ports)
        assertTrue(hy2.tfo)
        val wg = cfg.proxies.first { it.name == "CA-WG" } as ProxySpec.WireGuard
        assertEquals(listOf(1, 2, 3), wg.reserved)
        assertTrue(cfg.proxies.any { it.name == "NL-AnyTLS" && it is ProxySpec.AnyTls })
        assertTrue(cfg.rules.any { it.type == "GEOIP" && it.payload == "CN" && it.policy == "DIRECT" })
        assertTrue(cfg.rules.any { it.type == "GEOSITE" && it.payload == "geolocation-!cn" && it.policy == "Proxy" })
        assertTrue(cfg.rules.any { it.type == "AND" && it.payload == "((DOMAIN-SUFFIX,example.com),(DST-PORT,8443))" })

        val rendered = adapter.render(cfg).content!!
        assertTrue(rendered.contains("ports: \"20000-30000\""))
        assertTrue(rendered.contains("reserved: [1, 2, 3]"))
        assertTrue(rendered.contains("type: anytls"))
    }

    @Test
    fun shareUrisAndBase64SupportAllProtocolsIncludingWgAnyTlsSsrAndObfsNormalization() {
        val uris = listOf(
            "ss://YWVzLTI1Ni1nY206ZHVtbXktc3MtcGFzcw@hk.example.com:8388?plugin=obfs-local%3Bobfs%3Dtls%3Bobfs-host%3Dcdn.example.com#HK-SS",
            "ssr://" + Base64.getUrlEncoder().withoutPadding().encodeToString(
                "jp.example.com:8389:auth_aes128_md5:aes-256-cfb:tls1.2_ticket_auth:ZHVtbXktc3NyLXBhc3M/?obfsparam=Y2RuLmV4YW1wbGUuY29t&protoparam=MTIzNA&remarks=SlAtU1NS".toByteArray(),
            ),
            "hysteria2://dummy-hy2-pass@de.example.com:8443?sni=de.example.com&insecure=1&obfs=salamander&obfs-password=obfs-secret&mport=20000-30000&up=50&down=100#DE-Hy2",
            "wireguard://AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA%3D@wg.example.com:51820?publickey=BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB%3D&address=10.66.66.2%2F32&reserved=1%2C2%2C3&mtu=1420#CA-WG",
            "anytls://dummy-anytls-pass@nl.example.com:443?sni=nl.example.com&insecure=1&alpn=h2#NL-AnyTLS",
            "https://u2:p2@es.example.com:443?sni=es.example.com#ES-HTTPS",
        ).joinToString("\n")

        val b64 = Base64.getEncoder().encodeToString(uris.toByteArray())
        val res = UriImporter().importConfig(b64, ImportOptions(sourceName = "sub.txt"))
        assertTrue(res.validation.issues.toString(), res.isSuccess)
        val cfg = res.config!!
        assertEquals(6, cfg.proxies.size)
        assertTrue(cfg.proxies.any { it.name == "JP-SSR" && it is ProxySpec.ShadowsocksR })
        assertTrue(cfg.proxies.any { it.name == "CA-WG" && it is ProxySpec.WireGuard })
        assertTrue(cfg.proxies.any { it.name == "NL-AnyTLS" && it is ProxySpec.AnyTls })
        val hy2 = cfg.proxies.first { it.name == "DE-Hy2" } as ProxySpec.Hysteria2
        assertEquals("50 Mbps", hy2.bandwidthUp)
        assertEquals("100 Mbps", hy2.bandwidthDown)
        val https = cfg.proxies.first { it.name == "ES-HTTPS" } as ProxySpec.Http
        assertEquals("es.example.com", https.tls.serverName)

        // MihomoAdapter renders normalized obfs plugin + ssr + wireguard + anytls
        val yaml = adapter.render(cfg).content!!
        assertTrue(yaml.contains("plugin: \"obfs\""))
        assertTrue(yaml.contains("mode: \"tls\""))
        assertTrue(yaml.contains("host: \"cdn.example.com\""))
        assertTrue(yaml.contains("type: ssr"))
        assertTrue(yaml.contains("protocol: \"auth_aes128_md5\""))
        assertTrue(yaml.contains("type: wireguard"))
        assertTrue(yaml.contains("reserved: [1, 2, 3]"))
        assertTrue(yaml.contains("type: anytls"))

        // YamlExporter path also exports SSR / WireGuard / AnyTLS cleanly
        val parsed = UniversalResourceParser.detect(b64, "sub.txt")
        val nodes = parsed.proxies.mapIndexed { idx, p -> UriParser.toNodeItem(p, "n$idx", 50) }
        val exported = YamlExporter.buildYaml(
            AppState(
                nodes = nodes,
                groups = listOf(ProxyGroup(id = "g1", name = "Proxy", type = "select", items = nodes.map { it.id })),
                rules = emptyList(),
            ),
        )
        assertTrue(exported.contains("protocol: \"auth_aes128_md5\""))
        assertTrue(exported.contains("type: wireguard"))
        assertTrue(exported.contains("type: anytls"))
    }
}
