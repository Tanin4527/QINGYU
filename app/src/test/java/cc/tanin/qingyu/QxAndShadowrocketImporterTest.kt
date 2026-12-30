package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.FormatSniffer
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.SourceFormat
import cc.tanin.qingyu.core.adapter.engine.MihomoAdapter
import cc.tanin.qingyu.core.adapter.importer.QuantumultXImporter
import cc.tanin.qingyu.core.adapter.importer.ShadowrocketImporter
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-125：Quantumult X / Shadowrocket 导入器与 FormatSniffer 判定。
 * 样例一律使用 example.com 占位，不含真实凭据 / 订阅地址。
 */
class QxAndShadowrocketImporterTest {

    private val uuid = "11111111-2222-3333-4444-555555555555"

    private val qxConf = """
        [general]
        dns-server = 223.5.5.5
        doh-server = https://dns.example.com/dns-query
        server_check_url = https://www.example.com/generate_204

        [server_local]
        shadowsocks=hk.example.com:8388, method=aes-256-gcm, password=example-pass, obfs=http, obfs-host=cdn.example.com, udp-relay=true, tag=HK-SS
        vmess=jp.example.com:443, method=aes-128-gcm, password=$uuid, obfs=wss, obfs-host=cdn.example.com, obfs-uri=/ws, tls-verification=false, tls-host=jp.example.com, tag=JP-VMess
        trojan=tw.example.com:8443, password=example-pass, over-tls=true, tls-host=tw.example.com, tls-verification=true, tag=TW-Trojan
        vless=sg.example.com:443, method=none, password=$uuid, obfs=over-tls, tls-host=sg.example.com, tag=SG-VLESS
        http=us.example.com:8080, username=example-user, password=example-pass, over-tls=false, tag=US-HTTP
        shadowsocks=hk.example.com:8388, method=aes-256-gcm, password=example-pass, obfs=http, obfs-host=cdn.example.com, udp-relay=true, tag=HK-SS

        [policy]
        static=Proxy, HK-SS, JP-VMess, direct, img-url=https://example.com/icon.png
        available=Auto, HK-SS, TW-Trojan, check-interval=600, tolerance=80

        [filter_local]
        host, api.example.com, Proxy
        host-suffix, example.com, Proxy
        host-keyword, tracker, reject
        ip-cidr, 192.0.2.0/24, direct
        geoip, cn, direct
        user-agent, ExampleApp*, Proxy
        final, Proxy

        [rewrite_local]
        ^https://api.example.com/ad url reject

        [task_local]
        0 8 * * * https://example.com/task.js, tag=ExampleTask

        [mitm]
        hostname = *.example.com
    """.trimIndent()

    @Test
    fun quantumultXImportsServersPoliciesAndFilters() {
        val importer = QuantumultXImporter()
        assertTrue(importer.canImport(qxConf))
        assertFalse(importer.canImport(""))
        assertFalse(importer.canImport("[Proxy]\nHK = Shadowsocks, hk.example.com, 443, aes-128-gcm, \"example-pass\""))

        val result = importer.importConfig(qxConf, ImportOptions(sourceName = "sample-qx.conf"))
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        assertEquals("quantumult-x", result.sourceFormat)
        val config = result.config!!
        assertEquals("quantumult-x", config.metadata.sourceFormat)
        assertEquals("sample-qx.conf", config.metadata.name)
        assertTrue(config.dns.enabled)
        assertTrue("223.5.5.5" in config.dns.nameserver)

        // 完全相同的重复 SS 节点去重，5 个唯一节点。
        assertEquals(5, config.proxies.size)
        val ss = config.proxies.filterIsInstance<ProxySpec.Shadowsocks>().single()
        assertEquals("HK-SS", ss.name)
        assertEquals("hk.example.com", ss.server)
        assertEquals(8388, ss.port)
        assertEquals("aes-256-gcm", ss.cipher)
        assertEquals("obfs", ss.plugin)
        assertTrue(ss.pluginOpts.contains("mode=http"))
        assertTrue(ss.pluginOpts.contains("host=cdn.example.com"))

        val vmess = config.proxies.filterIsInstance<ProxySpec.Vmess>().single()
        assertEquals(uuid, vmess.uuid)
        assertEquals("aes-128-gcm", vmess.cipher)
        assertEquals("ws", vmess.transport.network)
        assertEquals("/ws", vmess.transport.path)
        assertEquals("cdn.example.com", vmess.transport.host)
        assertTrue(vmess.tls.enabled)
        assertTrue(vmess.tls.skipCertVerify)
        assertEquals("jp.example.com", vmess.tls.serverName)

        val trojan = config.proxies.filterIsInstance<ProxySpec.Trojan>().single()
        assertTrue(trojan.tls.enabled)
        assertFalse(trojan.tls.skipCertVerify)
        assertEquals("tw.example.com", trojan.tls.serverName)

        val vless = config.proxies.filterIsInstance<ProxySpec.Vless>().single()
        assertEquals(uuid, vless.uuid)
        assertTrue(vless.tls.enabled)
        assertEquals("sg.example.com", vless.tls.serverName)

        val http = config.proxies.filterIsInstance<ProxySpec.Http>().single()
        assertEquals("example-user", http.username)
        assertFalse(http.tls.enabled)

        val groups = config.proxyGroups.associateBy { it.name }
        assertEquals(ProxyGroupType.SELECT, groups["Proxy"]!!.type)
        assertEquals(listOf("HK-SS", "JP-VMess", "DIRECT"), groups["Proxy"]!!.proxies)
        assertEquals(ProxyGroupType.URL_TEST, groups["Auto"]!!.type)
        assertEquals(600, groups["Auto"]!!.intervalSeconds)
        assertEquals(80, groups["Auto"]!!.tolerance)

        val rules = config.rules
        assertTrue(rules.any { it.type == "DOMAIN" && it.payload == "api.example.com" && it.policy == "Proxy" })
        assertTrue(rules.any { it.type == "DOMAIN-SUFFIX" && it.payload == "example.com" })
        assertTrue(rules.any { it.type == "DOMAIN-KEYWORD" && it.policy == "REJECT" })
        assertTrue(rules.any { it.type == "IP-CIDR" && it.payload == "192.0.2.0/24" && it.policy == "DIRECT" })
        assertTrue(rules.any { it.type == "GEOIP" && it.payload == "CN" && it.policy == "DIRECT" })
        assertEquals("MATCH", rules.last().type)
        assertEquals("Proxy", rules.last().policy)

        // rewrite / task / mitm 私有段与 user-agent 规则集中进 LossReport，不报错。
        val codes = result.lossReport.items.map { it.code }
        assertTrue(codes.toString(), "qx.private-section" in codes)
        assertTrue(codes.toString(), "rule.type-unsupported" in codes)
        assertTrue(codes.toString(), "proxy.duplicate" in codes)
        assertTrue(
            result.lossReport.items.filter { it.code == "qx.private-section" }
                .all { it.severity == LossSeverity.UNSUPPORTED },
        )
        // 凭据与原文不进损失报告。
        assertFalse(result.lossReport.items.any { "example-pass" in it.sourceItem + it.reason })
        assertFalse(result.lossReport.items.any { uuid in it.sourceItem + it.reason })
        assertFalse(result.lossReport.items.any { "task.js" in it.sourceItem + it.reason })

        // 渲染为有效 Mihomo YAML，引用完整。
        val rendered = MihomoAdapter().render(config)
        assertTrue(rendered.validation.issues.toString(), rendered.isSuccess)
        assertTrue(rendered.content!!.contains("HK-SS"))
        assertTrue(rendered.content!!.contains("MATCH,Proxy"))
    }

    @Test
    fun quantumultXWithoutPolicyGetsDefaultGroupsAndFinal() {
        val conf = """
            [server_local]
            trojan=tw.example.com:443, password=example-pass, over-tls=true, tag=TW
            trojan=tw2.example.com:443, password=example-pass, over-tls=true, tag=TW

            [filter_local]
            host-suffix, example.com, proxy
        """.trimIndent()
        val result = QuantumultXImporter().importConfig(conf)
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        val config = result.config!!
        // 同名不同配置改名保留。
        assertEquals(listOf("TW", "TW 2"), config.proxies.map { it.name })
        assertEquals(listOf("节点选择", "自动选择"), config.proxyGroups.map { it.name })
        assertEquals("MATCH", config.rules.last().type)
        assertEquals("节点选择", config.rules.last().policy)
        assertTrue(config.rules.any { it.type == "DOMAIN-SUFFIX" && it.policy == "节点选择" })
        assertTrue(MihomoAdapter().render(config).isSuccess)
    }

    @Test
    fun quantumultXBadInputAndStrictMode() {
        val importer = QuantumultXImporter()
        val empty = importer.importConfig("  ")
        assertNull(empty.config)
        assertTrue(empty.validation.errors.any { it.code == "config.empty" })

        val notQx = importer.importConfig("proxies:\n  - name: HK\n")
        assertNull(notQx.config)
        assertTrue(notQx.validation.errors.any { it.code == "import.unsupported-format" })

        val strict = importer.importConfig(qxConf, ImportOptions(strict = true))
        assertNotNull(strict.config)
        assertFalse(strict.isSuccess)
        assertTrue(strict.validation.errors.any { it.code == "import.strict-loss" })
    }

    private val shadowrocketConf = """
        [General]
        bypass-system = true
        skip-proxy = 127.0.0.1, localhost
        tun-excluded-routes = 192.0.2.0/24
        dns-direct-system = true
        icmp-forwarding = true
        dns-server = system, 223.5.5.5

        [Proxy]
        HK-SS = ss, hk.example.com, 8388, encrypt-method=aes-256-gcm, password=example-pass, obfs=http, obfs-host=cdn.example.com, udp-relay=true
        HK-SS = ss, hk.example.com, 8388, encrypt-method=aes-256-gcm, password=example-pass, obfs=http, obfs-host=cdn.example.com, udp-relay=true
        JP-VMess = vmess, jp.example.com, 443, username=$uuid, ws=true, ws-path=/ws, ws-headers=Host:cdn.example.com, tls=true, tls-host=jp.example.com, skip-cert-verify=true
        TW-Trojan = trojan, tw.example.com, 8443, password=example-pass, tls-host=tw.example.com
        SG-VLESS = vless, sg.example.com, 443, username=$uuid, tls=true, tls-host=sg.example.com

        [Proxy Group]
        Proxy = select, HK-SS, JP-VMess, TW-Trojan, DIRECT
        Auto = url-test, HK-SS, JP-VMess, url=https://www.example.com/generate_204, interval=600

        [Rule]
        DOMAIN-SUFFIX,example.com,Proxy
        IP-CIDR,192.0.2.0/24,DIRECT,no-resolve
        FINAL,Proxy

        [URL Rewrite]
        ^https://api.example.com/ad reject

        [MITM]
        hostname = *.example.com
        ca-passphrase = example-passphrase
    """.trimIndent()

    @Test
    fun shadowrocketImportsViaLoonChainWithDedupe() {
        val importer = ShadowrocketImporter()
        assertTrue(importer.canImport(shadowrocketConf))
        assertTrue(importer.canImport(shadowrocketConf, "shadowrocket.conf"))
        assertFalse(importer.canImport(""))
        assertFalse(importer.canImport(qxConf))

        val result = importer.importConfig(
            shadowrocketConf,
            ImportOptions(sourceName = "sample-sr.conf"),
        )
        assertTrue(result.validation.issues.toString(), result.isSuccess)
        assertEquals("shadowrocket", result.sourceFormat)
        val config = result.config!!
        assertEquals("shadowrocket", config.metadata.sourceFormat)

        // 完全相同的重复 SS 节点去重。
        val names = config.proxies.map { it.name }
        assertEquals(names.toString(), names.distinct(), names)
        assertTrue(names.toString(), "HK-SS" in names)
        assertTrue(names.toString(), "JP-VMess" in names)
        assertTrue(names.toString(), "TW-Trojan" in names)
        assertTrue(names.toString(), "SG-VLESS" in names)

        val ss = config.proxies.filterIsInstance<ProxySpec.Shadowsocks>().single()
        assertEquals("aes-256-gcm", ss.cipher)
        val vmess = config.proxies.filterIsInstance<ProxySpec.Vmess>().single()
        assertEquals(uuid, vmess.uuid)
        assertEquals("ws", vmess.transport.network)
        assertEquals("/ws", vmess.transport.path)
        assertEquals("cdn.example.com", vmess.transport.host)
        assertTrue(vmess.tls.enabled)
        assertTrue(vmess.tls.skipCertVerify)
        val trojan = config.proxies.filterIsInstance<ProxySpec.Trojan>().single()
        assertEquals("tw.example.com", trojan.tls.serverName)
        val vless = config.proxies.filterIsInstance<ProxySpec.Vless>().single()
        assertEquals(uuid, vless.uuid)

        val groupNames = config.proxyGroups.map { it.name }
        assertTrue(groupNames.toString(), "Proxy" in groupNames)
        assertTrue(groupNames.toString(), "Auto" in groupNames)
        assertTrue(config.rules.any { it.type == "DOMAIN-SUFFIX" && it.policy == "Proxy" })
        assertTrue(config.rules.any { it.type == "MATCH" && it.policy == "Proxy" })

        val codes = result.lossReport.items.map { it.code }
        assertTrue(codes.toString(), "proxy.duplicate" in codes)
        assertFalse(result.lossReport.items.any { "example-passphrase" in it.sourceItem + it.reason })
        assertFalse(result.lossReport.items.any { "example-pass" in it.sourceItem + it.reason })

        // 输出标准 IR，渲染为有效 Mihomo YAML。
        val rendered = MihomoAdapter().render(config)
        assertTrue(rendered.validation.issues.toString(), rendered.isSuccess)
        assertTrue(rendered.content!!.contains("HK-SS"))
        assertTrue(rendered.content!!.contains("MATCH,Proxy"))
    }

    @Test
    fun shadowrocketBadInputAndStrictMode() {
        val importer = ShadowrocketImporter()
        val empty = importer.importConfig("")
        assertNull(empty.config)
        assertTrue(empty.validation.errors.any { it.code == "config.empty" })

        val notSr = importer.importConfig(qxConf)
        assertNull(notSr.config)
        assertTrue(notSr.validation.errors.any { it.code == "import.unsupported-format" })

        val strict = importer.importConfig(shadowrocketConf, ImportOptions(strict = true))
        assertNotNull(strict.config)
        assertFalse(strict.isSuccess)
        assertTrue(strict.validation.errors.any { it.code == "import.strict-loss" })
    }

    @Test
    fun sniffQuantumultXSectionWeights() {
        assertEquals(SourceFormat.QUANTUMULT_X, FormatSniffer.sniff(qxConf).format)
        val rewriteOnly = "[rewrite_local]\n^https://example.com/ad url reject"
        val result = FormatSniffer.sniff(rewriteOnly)
        assertEquals(SourceFormat.QUANTUMULT_X, result.format)
        assertTrue(result.reason, result.reason.contains("rewritelocal"))
        val taskOnly = "[task_local]\n0 8 * * * https://example.com/task.js"
        assertEquals(SourceFormat.QUANTUMULT_X, FormatSniffer.sniff(taskOnly).format)
    }

    @Test
    fun sniffShadowrocketFeaturesBeatLoonAndSurge() {
        val result = FormatSniffer.sniff(shadowrocketConf)
        assertEquals(result.reason, SourceFormat.SHADOWROCKET_INI, result.format)
        assertEquals("shadowrocket", result.format.id)

        val bare = "HK = ss, hk.example.com, 8388, encrypt-method=aes-256-gcm, password=example-pass"
        assertEquals(SourceFormat.SHADOWROCKET_INI, FormatSniffer.sniff(bare).format)

        // 既有 Surge / Loon 判定不被 Shadowrocket 权重抢判。
        val surge = """
            [General]
            loglevel = notify
            bypass-system = true
            allow-wifi-access = false
            internet-test-url = http://www.example.com/generate_204
            [Proxy]
            HK = Shadowsocks, hk.example.com, 8388, aes-256-gcm, "example-pass"
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        assertEquals(SourceFormat.SURGE_INI, FormatSniffer.sniff(surge).format)

        val loon = """
            [General]
            proxy-test-url = http://www.example.com/generate_204
            resource-parser = https://example.com/parser.js
            doh-server = https://dns.example.com/dns-query
            [Remote Proxy]
            sub = https://example.com/sub
            [Proxy]
            HK = Shadowsocks, hk.example.com, 8388, aes-256-gcm, "example-pass"
        """.trimIndent()
        assertEquals(SourceFormat.LOON_INI, FormatSniffer.sniff(loon).format)

        val clash = "proxies:\n  - name: HK\n    type: ss\n"
        assertEquals(SourceFormat.MIHOMO_YAML, FormatSniffer.sniff(clash).format)
        val uri = "ss://example@example.com:8388#HK"
        assertEquals(SourceFormat.URI_LIST, FormatSniffer.sniff(uri).format)
    }
}
