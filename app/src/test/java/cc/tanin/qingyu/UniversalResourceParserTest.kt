package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.FormatSniffer
import cc.tanin.qingyu.core.adapter.SourceFormat
import cc.tanin.qingyu.core.model.TailscaleConfig
import cc.tanin.qingyu.core.parser.CompatStatus
import cc.tanin.qingyu.core.parser.ResourceKind
import cc.tanin.qingyu.core.parser.UniversalResourceParser
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.0 万能资源解析器测试：
 * - 真实事故回归：单行 Base64 订阅（机场「Kitty」返回 `1 行 · 13740 字节`）必须解码为真实 NodeItem；
 * - 覆盖 Clash YAML / Base64（标准 + URL-safe + 缺补位）/ 纯文本 URI / SIP008 JSON /
 *   Loon·Surge [Proxy] 行 / Quantumult X 行 / 规则集 .list / Loon 插件 .lpx / Surge 模块 .sgmodule。
 */
class UniversalResourceParserTest {

    private fun b64(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    private val vmessJson = """{"v":"2","ps":"香港 VMess 01","add":"hk.example.com","port":"443","id":"11111111-2222-3333-4444-555555555555","aid":"0","scy":"auto","net":"ws","type":"none","host":"cdn.example.com","path":"/ws","tls":"tls","sni":"hk.example.com"}"""
    private val vmessUri = "vmess://" + b64(vmessJson)
    private val ssUri = "ss://" + b64("aes-128-gcm:pass123") + "@sg.example.com:8388#新加坡 SS 01"
    private val trojanUri = "trojan://pass123@jp.example.com:443?sni=jp.example.com&type=ws&path=%2Ftrojan#日本 Trojan 01"
    private val vlessUri = "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@us.example.com:443?encryption=none&security=tls&sni=us.example.com&flow=xtls-rprx-vision#美国 VLESS 01"

    // ------------------------------------------------------------ Base64 订阅（真实事故回归）

    @Test
    fun singleLineBase64SubscriptionParsesIntoRealNodes() {
        val list = listOf(vmessUri, ssUri, trojanUri).joinToString("\n")
        val encoded = Base64.getEncoder().encodeToString(list.toByteArray(Charsets.UTF_8))
        // 真实机场返回的就是单行 Base64（无换行）
        assertFalse(encoded.contains("\n"))

        val parsed = UniversalResourceParser.detect(encoded, "sub")
        assertEquals(ResourceKind.V2RAY_BASE64, parsed.kind)
        assertEquals(3, parsed.proxies.size)
        assertTrue(parsed.skippedProxies.isEmpty())

        val nodes = UniversalResourceParser.toNodeItems(parsed)
        assertEquals(3, nodes.size)
        val vmess = nodes.first { it.name == "香港 VMess 01" }
        assertEquals("VMess", vmess.proto)
        assertEquals("hk.example.com:443", vmess.host)
        assertEquals("11111111-2222-3333-4444-555555555555", vmess.uuid)
        assertEquals("ws", vmess.transport)
        assertEquals("/ws", vmess.wsPath)
        assertEquals("hk.example.com", vmess.sni)
        assertTrue(vmess.tls)

        val ss = nodes.first { it.name == "新加坡 SS 01" }
        assertEquals("Shadowsocks", ss.proto)
        assertEquals("sg.example.com:8388", ss.host)
        assertEquals("aes-128-gcm", ss.cipher)
        assertEquals("pass123", ss.password)

        val trojan = nodes.first { it.name == "日本 Trojan 01" }
        assertEquals("Trojan", trojan.proto)
        assertEquals("jp.example.com:443", trojan.host)
        assertEquals("pass123", trojan.password)
        assertEquals("jp.example.com", trojan.sni)
    }

    @Test
    fun urlSafeBase64WithoutPaddingAndWithLineWrapsStillDecodes() {
        val list = listOf(ssUri, trojanUri).joinToString("\n")
        // URL-safe（- _），去掉 '=' 补位，再人为插入换行与空白
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(list.toByteArray(Charsets.UTF_8))
        val wrapped = encoded.chunked(40).joinToString("\n  ")
        val decoded = UniversalResourceParser.tryDecodeBase64(wrapped)
        assertNotNull(decoded)
        assertTrue(decoded!!.contains("ss://"))

        val parsed = UniversalResourceParser.detect(wrapped, "")
        assertEquals(ResourceKind.V2RAY_BASE64, parsed.kind)
        assertEquals(2, parsed.proxies.size)
    }

    @Test
    fun plainTextUriListParsesAllSupportedSchemes() {
        val text = listOf(vmessUri, ssUri, trojanUri, vlessUri).joinToString("\n")
        val parsed = UniversalResourceParser.detect(text, "")
        assertEquals(ResourceKind.URI_LIST, parsed.kind)
        assertEquals(4, parsed.proxies.size)
        val vless = parsed.proxies.first { it.name == "美国 VLESS 01" }
        assertEquals("VLESS", vless.proto)
        assertEquals("xtls-rprx-vision", vless.flow)
        assertTrue(vless.tls)
    }

    // ------------------------------------------------------------ Clash YAML

    @Test
    fun clashYamlBlockAndFlowProxiesParseIntoNodes() {
        val yaml = """
            mixed-port: 7890
            proxies:
              - name: "HK SS 01"
                type: ss
                server: hk.example.com
                port: 8388
                cipher: aes-256-gcm
                password: "secret-pass"
              - name: "JP VMess 02"
                type: vmess
                server: jp.example.com
                port: 443
                uuid: 11111111-2222-3333-4444-555555555555
                alterId: 0
                cipher: auto
                tls: true
                servername: jp.example.com
                network: ws
                ws-opts:
                  path: /ws
                  headers:
                    Host: cdn.example.com
              - {name: "US Trojan 03", type: trojan, server: us.example.com, port: 443, password: pw, sni: us.example.com}
              - name: "WG 04"
                type: wireguard
                server: wg.example.com
                port: 51820
            proxy-groups: []
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(yaml, "airport.yaml")
        assertEquals(ResourceKind.CLASH_YAML, parsed.kind)
        assertTrue(parsed.isFullConfig)
        assertEquals(3, parsed.proxies.size)
        assertEquals(1, parsed.skippedProxies.size)
        assertTrue(parsed.skippedProxies.first().contains("wireguard"))

        val nodes = UniversalResourceParser.toNodeItems(parsed)
        val ss = nodes.first { it.name == "HK SS 01" }
        assertEquals("Shadowsocks", ss.proto)
        assertEquals("aes-256-gcm", ss.cipher)
        assertEquals("secret-pass", ss.password)
        val vmess = nodes.first { it.name == "JP VMess 02" }
        assertEquals("ws", vmess.transport)
        assertEquals("/ws", vmess.wsPath)
        assertEquals("cdn.example.com", vmess.wsHost)
        assertEquals("jp.example.com", vmess.sni)
        assertTrue(vmess.tls)
        val trojan = nodes.first { it.name == "US Trojan 03" }
        assertEquals("Trojan", trojan.proto)
        assertEquals("pw", trojan.password)
        assertTrue(trojan.tls)
    }

    // ------------------------------------------------------------ SIP008 JSON

    @Test
    fun sip008JsonParsesServers() {
        val json = """
            {
              "version": 1,
              "servers": [
                {"id":"s1","remarks":"香港 SIP008","server":"hk.example.com","server_port":8388,"password":"pw1","method":"chacha20-ietf-poly1305"},
                {"id":"s2","remarks":"日本 SIP008","server":"jp.example.com","server_port":443,"password":"pw2","method":"aes-128-gcm"}
              ]
            }
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(json, "")
        assertEquals(ResourceKind.SIP008, parsed.kind)
        assertEquals(2, parsed.proxies.size)
        val nodes = UniversalResourceParser.toNodeItems(parsed)
        assertEquals("Shadowsocks", nodes[0].proto)
        assertEquals("hk.example.com:8388", nodes[0].host)
        assertEquals("chacha20-ietf-poly1305", nodes[0].cipher)
        assertEquals("pw1", nodes[0].password)
    }

    // ------------------------------------------------------------ Loon / Surge [Proxy] 行

    @Test
    fun loonProxyLinesParseThroughConverter() {
        val lines = """
            HK-Loon = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pass-word"
            JP-Loon = Trojan, jp.example.com, 8443, "pass2", sni=jp.example.com
            US-Loon = VMess, us.example.com, 443, aes-128-gcm, "11111111-2222-3333-4444-555555555555", transport=ws, path=/ws, host=cdn.example.com, over-tls=true, tls-name=us.example.com
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(lines, "")
        assertEquals(ResourceKind.LOON_SURGE_PROXY, parsed.kind)
        assertEquals(3, parsed.proxies.size)
        val nodes = UniversalResourceParser.toNodeItems(parsed)
        assertTrue(nodes.any { it.name == "HK-Loon" && it.proto == "Shadowsocks" && it.password == "pass-word" })
        assertTrue(nodes.any { it.name == "JP-Loon" && it.proto == "Trojan" && it.sni == "jp.example.com" })
        assertTrue(nodes.any { it.name == "US-Loon" && it.proto == "VMess" && it.transport == "ws" })
    }

    // ------------------------------------------------------------ Quantumult X

    @Test
    fun quantumultXServerLinesParse() {
        val text = """
            ; Quantumult X sample
            shadowsocks=sg.example.com:8388, method=aes-128-gcm, password=pass123, tag=SG QX
            vmess=us.example.com:443, method=chacha20-poly1305, password=11111111-2222-3333-4444-555555555555, obfs=wss, obfs-host=cdn.example.com, obfs-uri=/ws, tls-verification=true, tag=US QX
            trojan=jp.example.com:443, password=pw, over-tls=true, tls-host=jp.example.com, tag=JP QX
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(text, "")
        assertEquals(ResourceKind.QUANTUMULT_X, parsed.kind)
        assertEquals(3, parsed.proxies.size)
        val nodes = UniversalResourceParser.toNodeItems(parsed)
        assertTrue(nodes.any { it.name == "SG QX" && it.proto == "Shadowsocks" && it.cipher == "aes-128-gcm" })
        val vmess = nodes.first { it.name == "US QX" }
        assertEquals("VMess", vmess.proto)
        assertEquals("ws", vmess.transport)
        assertEquals("/ws", vmess.wsPath)
        assertTrue(vmess.tls)
        assertTrue(nodes.any { it.name == "JP QX" && it.proto == "Trojan" && it.tls })
    }

    // ------------------------------------------------------------ 规则集 .list

    @Test
    fun plainRuleListParsesAndMapsMissingPolicy() {
        val list = """
            # Ad rules
            DOMAIN-SUFFIX,ads.example.com
            DOMAIN,click.example.com,REJECT
            IP-CIDR,192.0.2.0/24,DIRECT,no-resolve
            DEST-PORT,8000-9000,REJECT-DROP
            PROTOCOL,QUIC,REJECT
            PROCESS-NAME,com.example.app,DIRECT
            https://not-a-rule.example.com/path
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(list, "ads.list")
        assertEquals(ResourceKind.RULE_LIST, parsed.kind)
        assertEquals(5, parsed.rules.size)
        assertEquals(1, parsed.skippedRules.size) // PROTOCOL 跳过（mihomo 无对应）
        val ip = parsed.rules.first { it.type == "IP-CIDR" }
        assertTrue(ip.noResolve)
        val port = parsed.rules.first { it.type == "DST-PORT" }
        assertEquals("8000-9000", port.value)

        val yaml = UniversalResourceParser.toMihomoYaml(parsed)
        assertTrue(yaml.contains("- DOMAIN-SUFFIX,ads.example.com,DIRECT")) // 空策略 → 默认 DIRECT
        assertTrue(yaml.contains("- DOMAIN,click.example.com,REJECT"))
        assertTrue(yaml.contains("- IP-CIDR,192.0.2.0/24,DIRECT,no-resolve"))
        assertTrue(yaml.contains("- DST-PORT,8000-9000,REJECT-DROP"))
        assertTrue(yaml.contains("- MATCH,DIRECT"))
        val compat = UniversalResourceParser.compatLines(parsed).associateBy { it.title }
        assertEquals(CompatStatus.EFFECTIVE, compat["规则"]?.status)
        assertEquals(CompatStatus.SKIPPED, compat["不支持的规则"]?.status)
    }

    // ------------------------------------------------------------ Loon 插件 / Surge 模块

    @Test
    fun loonPluginRulesHostsEffectiveAndRewriteScriptMitmNeedRootMitm() {
        val lpx = """
            #!name = 去广告测试
            [Rule]
            DOMAIN-SUFFIX,ads.example.com,REJECT
            DOMAIN-KEYWORD,tracking,REJECT-DICT
            IP-CIDR,198.51.100.0/24,DIRECT,no-resolve
            FINAL,兜底策略
            [Host]
            api.example.com = 192.0.2.10
            cdn.example.com = server:https://dns.alidns.com/dns-query
            [Rewrite]
            https://api.example.com/ads url reject-dict
            [Script]
            api.example.com script-path=https://scripts.example.com/ad.js, requires-body=true
            [MITM]
            hostname = api.example.com, cdn.example.com
            [Plugin]
            name = 去广告测试
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(lpx, "adblock.lpx")
        assertEquals(ResourceKind.LOON_PLUGIN, parsed.kind)
        assertEquals(4, parsed.rules.size) // 2 REJECT + 1 IP-CIDR + FINAL（type 归一化为 MATCH）
        assertTrue(parsed.rules.any { it.type == "MATCH" && it.policy == "兜底策略" })
        assertEquals(1, parsed.hosts.size)
        assertEquals("api.example.com" to "192.0.2.10", parsed.hosts.first())
        assertEquals(1, parsed.rewrites.size)
        assertEquals(1, parsed.scripts.size)
        assertEquals(2, parsed.mitmHosts.size)

        val compat = UniversalResourceParser.compatLines(parsed).associateBy { it.title }
        assertEquals(CompatStatus.EFFECTIVE, compat["规则"]?.status)
        assertEquals(CompatStatus.EFFECTIVE, compat["Host 映射"]?.status)
        assertEquals(CompatStatus.NEED_ROOT_MITM, compat["Rewrite 复写"]?.status)
        assertEquals(CompatStatus.NEED_ROOT_MITM, compat["脚本"]?.status)
        assertEquals(CompatStatus.NEED_ROOT_MITM, compat["MITM 主机名"]?.status)

        val yaml = UniversalResourceParser.toMihomoYaml(parsed)
        assertTrue(yaml.contains("proxies: []"))
        assertTrue(yaml.contains("- DOMAIN-SUFFIX,ads.example.com,REJECT"))
        assertTrue(yaml.contains("- DOMAIN-KEYWORD,tracking,REJECT"))
        assertTrue(yaml.contains("- IP-CIDR,198.51.100.0/24,DIRECT,no-resolve"))
        // 自定义策略「兜底策略」不在内置策略里 → 映射为默认 DIRECT 并写入注释
        assertTrue(yaml.contains("- MATCH,DIRECT"))
        assertTrue(yaml.contains("兜底策略"))
        assertTrue(yaml.contains("hosts:"))
        assertTrue(yaml.contains("'api.example.com': 192.0.2.10"))
        // 自检：转换结果能被 ProfileManager 的 Clash 检测规则识别
        assertTrue(UniversalResourceParser.looksLikeClashYaml(yaml))
    }

    @Test
    fun surgeModuleMapLocalNeedsRootMitm() {
        val sgmodule = """
            #!name=Surge 模块
            [Rule]
            DOMAIN-SUFFIX,ad.example.com,REJECT
            [Map Local]
            https://api.example.com/config data-type=text data="{}" status-code=200
            [MITM]
            hostname = api.example.com
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(sgmodule, "demo.sgmodule")
        assertEquals(ResourceKind.SURGE_MODULE, parsed.kind)
        assertEquals(1, parsed.rules.size)
        assertEquals(1, parsed.mapLocal.size)
        assertEquals(1, parsed.mitmHosts.size)
        val compat = UniversalResourceParser.compatLines(parsed).associateBy { it.title }
        assertEquals(CompatStatus.NEED_ROOT_MITM, compat["Map Local"]?.status)
    }

    // ------------------------------------------------------------ 完整配置识别

    @Test
    fun fullLoonConfIsRecognizedAsFullConfig() {
        val conf = """
            [General]
            dns-server = system, 223.5.5.5
            [Proxy]
            HK = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pw"
            [Rule]
            DOMAIN-SUFFIX,example.com,DIRECT
            FINAL,PROXY
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(conf, "config.lcf")
        assertEquals(ResourceKind.LOON_CONF, parsed.kind)
        assertTrue(parsed.isFullConfig)
    }

    @Test
    fun surgeConfIsDistinguishedFromLoonConf() {
        // 典型 Surge 片段：[General] + loglevel / bypass-system
        val surge = """
            [General]
            loglevel = notify
            bypass-system = true
            dns-server = system, 223.5.5.5
            [Proxy]
            HK = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pw"
            [Proxy Group]
            PROXY = select, HK, DIRECT
            [Rule]
            DOMAIN-SUFFIX,example.com,PROXY
            FINAL,PROXY
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(surge, "")
        assertEquals(ResourceKind.SURGE_CONF, parsed.kind)
        assertEquals("Surge .conf 配置", parsed.kind.label)
        assertTrue(parsed.isFullConfig)
        // 预览计数来自真实转换报告：节点 1 / 策略组 1 / 规则 2，不再误报「没有可导入的条目」
        assertEquals(1, parsed.fullConfigSummary?.proxies)
        assertEquals(1, parsed.fullConfigSummary?.groups)
        assertEquals(2, parsed.fullConfigSummary?.rules)
        assertTrue(parsed.importableCount > 0)
        val compat = UniversalResourceParser.compatLines(parsed).associateBy { it.title }
        assertEquals(1, compat["节点"]?.count)
        assertEquals(1, compat["策略组"]?.count)
        assertEquals(2, compat["规则"]?.count)

        // [General] + [URL Rewrite] 段也判为 Surge 完整配置（不是 Surge 模块）
        val surgeRewrite = """
            [General]
            dns-server = system
            [Proxy]
            HK = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pw"
            [URL Rewrite]
            ^https://ads\.example\.com/ - reject
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        assertEquals(ResourceKind.SURGE_CONF, UniversalResourceParser.detect(surgeRewrite, "").kind)

        // 文件名含 surge 的 .conf 判为 Surge；同内容无提示仍为 Loon
        val generic = """
            [General]
            dns-server = system, 223.5.5.5
            [Proxy]
            HK = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pw"
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        assertEquals(ResourceKind.SURGE_CONF, UniversalResourceParser.detect(generic, "my-surge.conf").kind)
        assertEquals(ResourceKind.LOON_CONF, UniversalResourceParser.detect(generic, "config.conf").kind)
        assertEquals("Loon .conf 配置", UniversalResourceParser.detect(generic, "config.conf").kind.label)

        // skip-proxy 是 Surge / Loon 共用键：与 Surge 独有键 loglevel 同现时仍为 Surge
        val surgeWithSkipProxy = """
            [General]
            loglevel = notify
            skip-proxy = 192.168.0.0/16, localhost
            [Proxy]
            HK = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pw"
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        assertEquals(ResourceKind.SURGE_CONF, UniversalResourceParser.detect(surgeWithSkipProxy, "").kind)
    }

    @Test
    fun surgeUniqueFeaturesOutweighSharedDnsAndSkipProxyKeys() {
        // 回归（SNIFF-118）：dns-server / skip-proxy 为共用键，权重为零；
        // 任一 Surge 独有特征与之同现都应识别为 Surge，而不是 Loon。
        fun confWith(generalExtra: String = "", extraSection: String = "") = """
            [General]
            dns-server = system
            skip-proxy = 192.168.0.0/16, localhost
            $generalExtra
            [Proxy]
            HK = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pw"
            [Rule]
            FINAL,DIRECT
            $extraSection
        """.trimIndent()

        val surgeGeneralKeys = listOf(
            "loglevel = notify",
            "bypass-system = true",
            "allow-wifi-access = true",
            "internet-test-url = https://example.com/generate_204",
            "proxy-test-url = https://example.com/generate_204",
        )
        for (keyLine in surgeGeneralKeys) {
            assertEquals(
                "含 Surge 独有键「$keyLine」应识别为 Surge",
                ResourceKind.SURGE_CONF,
                UniversalResourceParser.detect(confWith(generalExtra = keyLine), "").kind,
            )
        }

        val surgeSections = listOf(
            "[URL Rewrite]\n^https://ads\\.example\\.com/ - reject",
            "[Map Local]\n^https://example\\.com/ data-type=text data=\"ok\"",
            "[Header Rewrite]\nhttp-request ^https://example\\.com/ header-add X-Test ok",
            "[Body Rewrite]\nhttp-response ^https://example\\.com/ response-body-replace ok ok",
            "[MITM]\nhostname = %APPEND% example.com",
        )
        for (section in surgeSections) {
            assertEquals(
                "含 Surge 独有段「${section.lineSequence().first()}」应识别为 Surge",
                ResourceKind.SURGE_CONF,
                UniversalResourceParser.detect(confWith(extraSection = section), "").kind,
            )
        }

        // 典型 Loon 配置：共用键 + Loon 独有特征，仍识别为 Loon
        val loon = """
            [General]
            dns-server = system
            skip-proxy = 192.168.0.0/16, localhost
            resource-parser = https://example.com/resource-parser.js
            [Proxy]
            HK = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pw"
            [Remote Proxy]
            Remote = https://example.com/proxy.list
            [Remote Filter]
            Filter = NameKeyword, HK
            [Rewrite]
            ^https://ads\.example\.com/ reject
            [Plugin]
            Example = https://example.com/plugin.lpx
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        assertEquals(ResourceKind.LOON_CONF, UniversalResourceParser.detect(loon, "").kind)
        assertEquals("Loon .conf 配置", UniversalResourceParser.detect(loon, "").kind.label)
    }

    @Test
    fun emptyConfHasZeroImportableCount() {
        // 只有 [General]、没有任何节点 / 策略组 / 规则：有效计数全为 0，预览应提示并禁用导入
        val conf = """
            [General]
            dns-server = system
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(conf, "empty.conf")
        assertEquals(ResourceKind.LOON_CONF, parsed.kind)
        assertEquals(0, parsed.importableCount)
        assertTrue(UniversalResourceParser.compatLines(parsed).isEmpty())
    }

    @Test
    fun clashYamlSummaryCountsGroupsAndRules() {
        val yaml = """
            mixed-port: 7890
            proxies:
              - name: "HK SS 01"
                type: ss
                server: hk.example.com
                port: 8388
                cipher: aes-256-gcm
                password: "secret-pass"
            proxy-groups:
              - name: "PROXY"
                type: select
                proxies:
                  - "HK SS 01"
                  - DIRECT
            rules:
              - DOMAIN-SUFFIX,example.com,PROXY
              - MATCH,DIRECT
        """.trimIndent()
        val parsed = UniversalResourceParser.detect(yaml, "airport.yaml")
        assertEquals(ResourceKind.CLASH_YAML, parsed.kind)
        assertEquals(1, parsed.fullConfigSummary?.proxies)
        assertEquals(1, parsed.fullConfigSummary?.groups)
        assertEquals(2, parsed.fullConfigSummary?.rules)
        assertTrue(parsed.importableCount > 0)
    }

    @Test
    fun unknownTextIsNotRecognized() {
        val parsed = UniversalResourceParser.detect("hello world\nthis is not a config", "")
        assertEquals(ResourceKind.UNKNOWN, parsed.kind)
        assertFalse(UniversalResourceParser.recognizes("<html><body>403 Forbidden</body></html>"))
    }

    // ------------------------------------------------------------ 节点资源 → 可运行 YAML

    @Test
    fun nodeResourceConvertsToUsableProfileWithProxyGroup() {
        val encoded = Base64.getEncoder().encodeToString(listOf(vmessUri, ssUri).joinToString("\n").toByteArray())
        val parsed = UniversalResourceParser.detect(encoded, "")
        val yaml = UniversalResourceParser.toMihomoYaml(parsed)
        assertTrue(yaml.contains("proxies:"))
        assertTrue(yaml.contains("  - name: \"香港 VMess 01\""))
        assertTrue(yaml.contains("    type: vmess"))
        assertTrue(yaml.contains("proxy-groups:"))
        // WIRE-122：Base64 订阅走默认「节点选择 / 自动选择」，不再是旧 PROXY 组
        assertTrue(yaml.contains("  - name: \"节点选择\""))
        assertTrue(yaml.contains("    type: select"))
        assertTrue(yaml.contains("    proxies: [\"自动选择\", \"香港 VMess 01\", \"新加坡 SS 01\", \"DIRECT\"]"))
        assertTrue(yaml.contains("  - name: \"自动选择\""))
        assertTrue(yaml.contains("    type: url-test"))
        assertTrue(yaml.contains("    proxies: [\"香港 VMess 01\", \"新加坡 SS 01\"]"))
        assertTrue(yaml.contains("- MATCH,节点选择"))
        assertFalse(yaml.contains("MATCH,PROXY"))
    }

    // ------------------------------------------------------------ WIRE-122 URI/Base64 接线

    private fun ssUriNamed(name: String, host: String): String =
        "ss://" + b64("aes-128-gcm:pass123") + "@" + host + ":8388#" + name

    /**
     * WIRE-122 端到端集成测试：入口与 ImportYamlScreen 两种导入按钮一致
     * （detect → toMihomoYaml），断言最终 YAML 字符串。3 个同名 QY-SS
     * 必须去重为 QY-SS / QY-SS 2 / QY-SS 3（否则 mihomo -t 报
     * duplicate name），且策略组为「节点选择 / 自动选择」+ MATCH,节点选择。
     * 明文 URI、Base64 订阅、明文+Base64 块混合三种输入都覆盖。
     */
    @Test
    fun duplicateUriNamesDedupeAndDefaultGroupsInFinalYaml() {
        val lines = listOf(
            ssUriNamed("QY-SS", "a.example.com"),
            ssUriNamed("QY-SS", "b.example.com"),
            ssUriNamed("QY-SS", "c.example.com"),
        )
        val inputs = listOf(
            lines.joinToString("\n"),
            Base64.getEncoder().encodeToString(lines.joinToString("\n").toByteArray(Charsets.UTF_8)),
            // 混合：第一行明文，后两行打包成一个 Base64 块
            lines[0] + "\n" + Base64.getEncoder()
                .encodeToString(lines.drop(1).joinToString("\n").toByteArray(Charsets.UTF_8)),
        )
        for (input in inputs) {
            val parsed = UniversalResourceParser.detect(input, "")
            assertEquals(listOf("QY-SS", "QY-SS 2", "QY-SS 3"), parsed.proxies.map { it.name })
            val yaml = UniversalResourceParser.toMihomoYaml(parsed)
            assertTrue(yaml, yaml.contains("  - name: \"QY-SS\""))
            assertTrue(yaml, yaml.contains("  - name: \"QY-SS 2\""))
            assertTrue(yaml, yaml.contains("  - name: \"QY-SS 3\""))
            assertTrue(yaml, yaml.contains("  - name: \"节点选择\""))
            assertTrue(yaml, yaml.contains("    type: select"))
            assertTrue(
                yaml,
                yaml.contains("    proxies: [\"自动选择\", \"QY-SS\", \"QY-SS 2\", \"QY-SS 3\", \"DIRECT\"]"),
            )
            assertTrue(yaml, yaml.contains("  - name: \"自动选择\""))
            assertTrue(yaml, yaml.contains("    type: url-test"))
            assertTrue(yaml, yaml.contains("    proxies: [\"QY-SS\", \"QY-SS 2\", \"QY-SS 3\"]"))
            assertTrue(yaml, yaml.contains("- MATCH,节点选择"))
            assertFalse(yaml, yaml.contains("PROXY"))
        }
    }

    @Test
    fun uriNodeNamedLikeDefaultGroupIsRenamed() {
        // 保留名避让：节点叫「节点选择 / 自动选择 / DIRECT」时改名，不与组/内置策略撞名
        val input = listOf(
            ssUriNamed("节点选择", "a.example.com"),
            ssUriNamed("自动选择", "b.example.com"),
            ssUriNamed("DIRECT", "c.example.com"),
        ).joinToString("\n")
        val parsed = UniversalResourceParser.detect(input, "")
        assertEquals(listOf("节点选择 2", "自动选择 2", "DIRECT 2"), parsed.proxies.map { it.name })
        val yaml = UniversalResourceParser.toMihomoYaml(parsed)
        assertTrue(yaml, yaml.contains("  - name: \"节点选择 2\""))
        assertTrue(yaml, yaml.contains("- MATCH,节点选择"))
    }

    // ------------------------------------------------------------ PARSE-130 四种新格式接线

    /**
     * PARSE-130 集成测试：从 UI 入口函数 detect 出发，QX / Shadowrocket /
     * Stash / sing-box 的识别优先级须高于通用 Loon / Surge / Clash / SIP008，
     * 预览标题与实际 Importer 一一对应，预览条目非空（导入按钮放开），
     * 且 toMihomoYaml 导出产物非空并含真实节点。样例只用 example.com 占位。
     */
    @Test
    fun quantumultXConfRoutesToQxImporterNotLoon() {
        val conf = """
            [general]
            dns-server = 223.5.5.5
            [server_local]
            shadowsocks=hk.example.com:8388, method=aes-256-gcm, password=example-pass, tag=HK-QX
            trojan=jp.example.com:443, password=example-pass, over-tls=true, tls-host=jp.example.com, tag=JP-QX
            [filter_local]
            host-suffix, example.com, proxy
            final, proxy
            [rewrite_local]
            ^https://ads\.example\.com/ url reject
        """.trimIndent()
        assertEquals(SourceFormat.QUANTUMULT_X, FormatSniffer.sniff(conf).format)
        val parsed = UniversalResourceParser.detect(conf, "qx.conf")
        assertEquals(ResourceKind.QUANTUMULT_X, parsed.kind)
        assertEquals("Quantumult X 配置", parsed.kind.label)
        assertTrue(parsed.proxies.map { it.name }.toString(), parsed.proxies.any { it.name == "HK-QX" })
        assertTrue("预览条目非空，导入按钮应放开", parsed.importableCount > 0)
        assertTrue(parsed.notes.any { it.contains("QuantumultXImporter") })
        val yaml = UniversalResourceParser.toMihomoYaml(parsed)
        assertTrue(yaml, yaml.contains("proxies:"))
        assertTrue(yaml, yaml.contains("HK-QX"))
        assertTrue(yaml, yaml.contains("MATCH"))
    }

    @Test
    fun shadowrocketConfRoutesToShadowrocketImporterNotSurge() {
        val conf = """
            [General]
            bypass-system = true
            skip-proxy = 127.0.0.1, localhost
            tun-excluded-routes = 192.0.2.0/24
            dns-server = system, 223.5.5.5
            [Proxy]
            HK-SR = ss, hk.example.com, 8388, encrypt-method=aes-256-gcm, password=example-pass, udp-relay=true
            JP-SR = trojan, jp.example.com, 443, password=example-pass, tls-host=jp.example.com
            [Proxy Group]
            Proxy = select, HK-SR, JP-SR, DIRECT
            [Rule]
            DOMAIN-SUFFIX,example.com,Proxy
            FINAL,Proxy
        """.trimIndent()
        assertEquals(SourceFormat.SHADOWROCKET_INI, FormatSniffer.sniff(conf).format)
        val parsed = UniversalResourceParser.detect(conf, "shadowrocket.conf")
        assertEquals(ResourceKind.SHADOWROCKET_CONF, parsed.kind)
        assertEquals("Shadowrocket .conf 配置", parsed.kind.label)
        assertTrue(parsed.importableCount > 0)
        assertTrue(parsed.notes.any { it.contains("ShadowrocketImporter") })
        val yaml = UniversalResourceParser.toMihomoYaml(parsed)
        assertTrue(yaml, yaml.contains("HK-SR"))
        assertTrue(yaml, yaml.contains("MATCH,Proxy"))

        // 只有 Surge 共用键 + 小写协议名节点行时也不被 Surge 抢判。
        val minimal = """
            [General]
            bypass-system = true
            [Proxy]
            HK-SR = trojan, hk.example.com, 443, password=example-pass, tls-host=hk.example.com
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        assertEquals(SourceFormat.SHADOWROCKET_INI, FormatSniffer.sniff(minimal).format)
        assertEquals(
            ResourceKind.SHADOWROCKET_CONF,
            UniversalResourceParser.detect(minimal, "").kind,
        )
    }

    @Test
    fun stashYamlRoutesToStashImporterNotClash() {
        val yaml = """
            mixed-port: 7890
            proxies:
              - name: HK-STASH
                type: ss
                server: hk.example.com
                port: 8388
                cipher: aes-128-gcm
                password: example-pass
            proxy-providers:
              example-provider:
                type: http
                url: https://example.com/sub.yaml
                interval: 86400
            proxy-groups:
              - name: PROXY
                type: smart
                proxies: [HK-STASH, DIRECT]
                test-url: https://www.example.com/generate_204
            rules:
              - MATCH,PROXY
            script:
              shortcuts:
                example-shortcut: "example-script-body"
            tiles:
              - name: Example Tile
        """.trimIndent()
        assertEquals(SourceFormat.STASH_YAML, FormatSniffer.sniff(yaml).format)
        val parsed = UniversalResourceParser.detect(yaml, "stash.yaml")
        assertEquals(ResourceKind.STASH_YAML, parsed.kind)
        assertEquals("Stash YAML", parsed.kind.label)
        assertTrue(parsed.importableCount > 0)
        assertTrue(parsed.notes.any { it.contains("StashImporter") })
        val exported = UniversalResourceParser.toMihomoYaml(parsed)
        assertTrue(exported, exported.contains("HK-STASH"))
        assertTrue(exported, exported.contains("MATCH,PROXY"))
        assertFalse("Stash 私有脚本内容不进入导出产物", exported.contains("example-script-body"))

        // 只有 tiles 独有段 + proxies 时也判 Stash，而不是通用 Clash。
        val tilesOnly = """
            proxies:
              - {name: HK-STASH, type: ss, server: hk.example.com, port: 8388, cipher: aes-128-gcm, password: example-pass}
            rules:
              - MATCH,DIRECT
            tiles:
              - name: Example Tile
        """.trimIndent()
        assertEquals(SourceFormat.STASH_YAML, FormatSniffer.sniff(tilesOnly).format)
        assertEquals(ResourceKind.STASH_YAML, UniversalResourceParser.detect(tilesOnly, "").kind)
    }

    @Test
    fun singBoxJsonRoutesToSingBoxImporterNotSip008() {
        val json = """
            {
              "dns": {
                "servers": [
                  {"type": "udp", "tag": "dns-local", "server": "192.0.2.53"}
                ],
                "final": "dns-local"
              },
              "outbounds": [
                {"type": "selector", "tag": "proxy", "outbounds": ["ss-example", "direct"], "default": "ss-example"},
                {"type": "shadowsocks", "tag": "ss-example", "server": "ss.example.com", "server_port": 8388, "method": "aes-128-gcm", "password": "example-pass"},
                {"type": "direct", "tag": "direct"}
              ],
              "route": {
                "rules": [
                  {"domain_suffix": ["example.invalid"], "outbound": "direct"}
                ],
                "final": "proxy"
              }
            }
        """.trimIndent()
        assertEquals(SourceFormat.SING_BOX_JSON, FormatSniffer.sniff(json).format)
        val parsed = UniversalResourceParser.detect(json, "sing-box.json")
        assertEquals(ResourceKind.SING_BOX_JSON, parsed.kind)
        assertEquals("sing-box JSON", parsed.kind.label)
        assertTrue(parsed.proxies.map { it.name }.toString(), parsed.proxies.any { it.name == "ss-example" })
        assertTrue("预览条目非空，导入按钮应放开", parsed.importableCount > 0)
        assertTrue(parsed.notes.any { it.contains("SingBoxImporter") })
        val yaml = UniversalResourceParser.toMihomoYaml(parsed)
        assertTrue(yaml, yaml.contains("proxies:"))
        assertTrue(yaml, yaml.contains("ss-example"))
        assertTrue(yaml, yaml.contains("MATCH"))
    }

    // ------------------------------------------------------------ TailscaleConfig 校验（v0.3.0）

    @Test
    fun tailscaleConfigValidation() {
        assertNull(TailscaleConfig().validationError()) // 默认关闭 → 不校验也通过（但不可注入）
        assertFalse(TailscaleConfig().injectable)
        assertTrue(TailscaleConfig(enabled = true).injectable) // hostname 默认 qingyu、controlUrl 默认官网

        assertNotNull(TailscaleConfig(enabled = true, hostname = "bad host name!").validationError())
        assertNotNull(TailscaleConfig(enabled = true, controlUrl = "ftp://control.example.com").validationError())
        assertNotNull(TailscaleConfig(enabled = true, authKey = "tskey-auth-abc def").validationError())
        assertNotNull(TailscaleConfig(enabled = true, dialerProxy = TailscaleConfig.PROXY_NAME).validationError())

        val ok = TailscaleConfig(
            enabled = true,
            hostname = "qingyu-phone",
            authKey = "tskey-auth-k1234567890",
            controlUrl = "https://controlplane.tailscale.com",
            exitNode = "100.64.0.1",
            dialerProxy = "节点选择",
        )
        assertNull(ok.validationError())
        assertTrue(ok.injectable)
    }
}
