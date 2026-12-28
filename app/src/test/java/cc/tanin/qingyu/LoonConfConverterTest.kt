package cc.tanin.qingyu

import cc.tanin.qingyu.core.loon.DefaultTemplate
import cc.tanin.qingyu.core.loon.LoonConfConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoonConfConverterTest {

    /**
     * 端到端真实场景：BOM + CRLF、引号内逗号密码、带 `: #` 的节点名、obfs、VLESS 空 cipher、
     * Reality、Hysteria2、[Remote Proxy]、[Remote Filter] 三种模式 + glob + 负向先行、
     * [Proxy Group]（select/url-test/fallback/load-balance/ssid/img-url/policy-regex-filter/悬空引用/空组）、
     * [Rule]（含逻辑规则/QUIC/USER-AGENT 跳过）、[Remote Rule]、[Host]（IP/多 IP/DNS 分流/SSID/别名）、
     * [MITM]/[Rewrite]/[Script]/[Plugin]/[Proxy Chain]（零静默丢弃警告）。
     */
    private val realistic: String = "\uFEFF" + listOf(
        "[General]",
        "skip-proxy = 192.168.0.0/16,localhost,*.local",
        "bypass-tun = 10.0.0.0/8,192.168.0.0/16,localhost",
        "dns-server = system,119.29.29.29,223.5.5.5",
        "doh-server = https://dns.alidns.com/dns-query",
        "doq-server = quic://dns.adguard-dns.com:853",
        "doh3-server = h3://dns.google/dns-query",
        "hijack-dns = *:53",
        "allow-wifi-access = true",
        "wifi-access-http-port = 7222",
        "wifi-access-socket5-port = 7221",
        "proxy-test-url = http://www.gstatic.com/generate_204",
        "test-timeout = 5",
        "real-ip = *.apple.com, *.icloud.com",
        "ipv6-vif = auto",
        "resource-parser = https://example.com/resource-parser.js",
        "",
        "[Proxy]",
        "HK-SS = Shadowsocks, hk.example.com, 443, aes-128-gcm, \"pass,word-#1\", fast-open=true, udp=true, obfs-name=tls, obfs-host=cdn.example.com",
        "JP-Obfs = Shadowsocks, jp.example.com, 80, aes-128-gcm, \"example-pass\", obfs-name=http, obfs-host=www.example.com",
        "US-VMess = VMess, us.example.com, 443, aes-128-gcm, \"11111111-2222-3333-4444-555555555555\", transport=ws, alterId=0, path=/ws, host=cdn.example.com, over-tls=true, tls-name=us.example.com, skip-cert-verify=true",
        "SG-VLESS = VLESS, sg.example.com, 443, \"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\", , transport=tcp, flow=xtls-rprx-vision, public-key=\"example-pubkey\", short-id=0123abcd, over-tls=true, sni=www.example.com",
        "TW-Trojan = Trojan, tw.example.com, 8443, \"example-pass\", sni=tw.example.com, skip-cert-verify=false, udp=true",
        "KR-Hy2 = Hysteria2, kr.example.com, 443, \"example-pass\", sni=kr.example.com, salamander-password=obfs, server-ports=\"443,8443-8450\", hop-interval=30, alpn=\"h3\"",
        "Alias:节点 #1 = Shadowsocks, alias.example.com, 8388, chacha20-ietf-poly1305, \"example-pass\"",
        "Unsupported = Tailscale, control-url=https://controlplane.tailscale.com, auth-key=\"example-key\"",
        "",
        "[Remote Proxy]",
        "Subs = https://sub.example.com/clash.yaml, udp=default, block-quic=true",
        "DisabledSub = https://sub.example.com/off.yaml, enabled=false",
        "",
        "[Remote Filter]",
        "Selected = NodeSelect,Subs",
        "Hulu = NameKeyword,Subs,FilterKey = Hulu",
        "HK = NameRegex,Subs,FilterKey = *HK",
        "RegexSub = NameRegex,Subs,FilterKey = \"(?i)(SG|香港)\"",
        "NoAds = NameRegex,Subs,FilterKey = \"^(?!.*过期)\"",
        "NoProxy = NameRegex,MissingSub,FilterKey = \"(?i)JP\"",
        "",
        "[Proxy Group]",
        "PROXY = select, Auto, Fallback, LoadBalance, HK-SS, Subs, HK, RegexSub, Hulu, DIRECT, img-url=network.system, img-bg-color=#1E90FF",
        "Auto = url-test, HK-SS, US-VMess, Subs, url=http://www.gstatic.com/generate_204, interval=600, tolerance=50",
        "Fallback = fallback, HK-SS, JP-Obfs, Subs, interval=300, max-timeout=3000",
        "LoadBalance = load-balance, HK-SS, JP-Obfs, Subs, algorithm=pcc, max-timeout=3000",
        "SSIDGroup = ssid, default=PROXY, cellular=DIRECT, \"Example Wi-Fi\"=DIRECT",
        "FilterGroup = select, HK-SS, Subs, policy-regex-filter=\"(?i)HK|SG\"",
        "EmptyGroup = select, MissingNode",
        "DanglingGroup = select, HK-SS, GhostNode, Subs",
        "",
        "[Rule]",
        "DOMAIN-SUFFIX,example.com,PROXY",
        "DOMAIN,google.com,PROXY",
        "DOMAIN-KEYWORD,ads,REJECT-IMG",
        "DOMAIN-WILDCARD,*.google.com,PROXY",
        "IP-CIDR,192.0.2.0/24,DIRECT,no-resolve",
        "IP-CIDR6,2001:db8::/32,DIRECT,no-resolve",
        "GEOIP,CN,DIRECT",
        "IP-ASN,13335,PROXY,no-resolve",
        "DEST-PORT,443,PROXY",
        "DEST-PORT,>=443,PROXY",
        "PROTOCOL,QUIC,REJECT",
        "PROTOCOL,HTTP,REJECT",
        "PROTOCOL,UDP,PROXY",
        "AND,((PROTOCOL,UDP),(DEST-PORT,443)),REJECT",
        "NOT,((DOMAIN-SUFFIX,example.org)),DIRECT",
        "USER-AGENT,Apple*,DIRECT",
        "URL-REGEX,^http://example\\.com,PROXY",
        "FINAL,PROXY",
        "",
        "[Remote Rule]",
        "https://raw.githubusercontent.com/Loon0x00/LoonExampleConfig/master/Rule/ExampleRule.lsr,policy=PROXY,tag=Example,enabled=true",
        "https://example.com/rules/cn.list,policy=DIRECT,tag=CN_List,enabled=false",
        "",
        "[Host]",
        "fixed.example.com = 192.0.2.20",
        "multi.example.com = \"192.0.2.21,192.0.2.22,2001:db8::20\"",
        "dns.example.com = server:8.8.8.8",
        "doh.example.com = server:\"https://dns.alidns.com/dns-query,223.5.5.5\"",
        "ssid:LOON WIFI = server:system",
        "alias.example.com = origin.example.com,use-in-proxy=true",
        "198.51.100.10 = 192.0.2.20",
        "",
        "[MITM]",
        "hostname = *.example.com,-excluded.example.com",
        "ca-p12 = examplebase64examplebase64",
        "ca-passphrase = example-passphrase",
        "",
        "[Rewrite]",
        "^https?:\\/\\/(www.)?(google)\\.com https://www.example.com 302",
        "",
        "[Script]",
        "http-request ^https?://api.example.com script-path=req.js,tag=req,enable=true",
        "",
        "[Plugin]",
        "https://example.com/plugin.lpx,tag=ExamplePlugin,policy=PROXY,enabled=true",
        "",
        "[Proxy Chain]",
        "Chain = HK-SS,TW-Trojan,udp=true",
    ).joinToString("\r\n")

    private fun section(yaml: String, key: String): String {
        val lines = yaml.split('\n')
        val out = ArrayList<String>()
        var inside = false
        for (line in lines) {
            if (line.startsWith("$key:")) {
                inside = true
                out.add(line)
                continue
            }
            if (inside) {
                if (line.isNotEmpty() && !line.startsWith(" ") && !line.startsWith("#")) break
                if (line.startsWith("# =====")) break
                out.add(line)
            }
        }
        return out.joinToString("\n")
    }

    @Test
    fun detectsLoonConfButNotClashYaml() {
        assertTrue(LoonConfConverter.isLoonConf(realistic))
        assertTrue(LoonConfConverter.isLoonConf("[General]\ndns-server = 223.5.5.5"))
        assertFalse(LoonConfConverter.isLoonConf("proxies:\n  - name: a\ntype: ss"))
        assertFalse(LoonConfConverter.isLoonConf(""))
    }

    @Test
    fun realisticLoonConfConvertsEndToEnd() {
        val result = LoonConfConverter.convert(realistic, "realistic.conf")
        val yaml = result.yaml
        val report = result.report

        // ---------- 统计 ----------
        assertEquals(7, report.convertedProxies)           // Tailscale 不支持被跳过
        assertEquals(1, report.convertedProviders)         // DisabledSub 被跳过
        assertEquals(6, report.convertedFilters)           // Selected/Hulu/HK/RegexSub/NoAds/NoProxy(无订阅保留 filter)
        assertEquals(8, report.convertedGroups)
        assertEquals(1, report.convertedRuleProviders)     // CN_List enabled=false 跳过
        assertEquals(4, report.convertedHosts)             // fixed/multi/alias/198.51.100.10
        assertEquals(2, report.convertedDnsPolicies)       // dns.example.com / doh.example.com
        assertEquals(15, report.convertedRules)            // 13 本地（URL-REGEX 已跳过）+ 1 RULE-SET + 1 MATCH
        assertTrue(report.warnings.isNotEmpty())

        // ---------- 基础格式 ----------
        assertFalse(yaml.startsWith("\uFEFF"))
        assertFalse(yaml.contains("\r"))
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())

        // ---------- 节点 ----------
        val proxies = section(yaml, "proxies")
        assertTrue(proxies.contains("- name: \"HK-SS\""))
        assertTrue(proxies.contains("password: \"pass,word-#1\""))     // 引号内逗号 / # 完整保留
        assertTrue(proxies.contains("plugin: obfs"))
        assertTrue(proxies.contains("mode: tls"))
        assertTrue(proxies.contains("host: \"cdn.example.com\""))
        assertTrue(proxies.contains("- name: \"Alias:节点 #1\""))       // 特殊字符名称被双引号包裹
        assertTrue(proxies.contains("type: vmess"))
        assertTrue(proxies.contains("servername: \"us.example.com\""))
        assertTrue(proxies.contains("network: ws"))
        assertTrue(proxies.contains("path: \"/ws\""))
        assertTrue(proxies.contains("Host: \"cdn.example.com\""))
        assertTrue(proxies.contains("type: vless"))
        assertTrue(proxies.contains("flow: \"xtls-rprx-vision\""))
        assertTrue(proxies.contains("reality-opts:"))
        assertTrue(proxies.contains("public-key: \"example-pubkey\""))
        assertTrue(proxies.contains("short-id: \"0123abcd\""))
        assertTrue(proxies.contains("client-fingerprint: chrome"))
        assertTrue(proxies.contains("type: trojan"))
        assertTrue(proxies.contains("type: hysteria2"))
        assertTrue(proxies.contains("obfs: salamander"))
        assertTrue(proxies.contains("obfs-password: \"obfs\""))
        assertTrue(proxies.contains("ports: \"443,8443-8450\""))
        assertTrue(proxies.contains("hop-interval: \"30\""))
        assertFalse(proxies.contains("Tailscale"))

        // ---------- 订阅 proxy-providers / 筛选 use+filter ----------
        val providers = section(yaml, "proxy-providers")
        assertTrue(providers.contains("\"Subs\":"))
        assertTrue(providers.contains("type: http"))
        assertTrue(providers.contains("url: \"https://sub.example.com/clash.yaml\""))
        assertTrue(providers.contains("interval: 86400"))
        assertTrue(providers.contains("path: ./providers/Subs_1.yaml"))
        assertTrue(providers.contains("health-check:"))
        assertFalse(providers.contains("\"DisabledSub\":"))

        val groups = section(yaml, "proxy-groups")
        assertTrue(groups.contains("- name: \"Selected\""))
        assertTrue(groups.contains("use: [\"Subs\"]"))
        // NodeSelect：无 filter 行；NameKeyword / NameRegex 带 filter
        val selectedBlock = groups.substringAfter("- name: \"Selected\"").substringBefore("- name:")
        assertFalse(selectedBlock.contains("filter:"))
        assertTrue(groups.contains("filter: '(?i)Hulu'"))
        assertTrue(groups.contains("filter: '(?i)^.*HK$'"))              // glob *HK → 正则
        assertTrue(groups.contains("filter: '(?i)(SG|香港)'"))            // 正则原样保留
        assertTrue(groups.contains("filter: '^(?!.*过期)'"))              // 负向先行保留
        assertTrue(groups.contains("- name: \"NoProxy\""))
        val noProxyBlock = groups.substringAfter("- name: \"NoProxy\"").substringBefore("- name:")
        // CFG-23：无可用订阅时保留 filter 意图，同时补 proxies: ["DIRECT"] 占位防零成员组
        assertTrue(noProxyBlock.contains("filter: '(?i)JP'"))
        assertTrue(noProxyBlock.contains("proxies: [\"DIRECT\"]"))

        // 策略组
        val proxyBlock = groups.substringAfter("- name: \"PROXY\"").substringBefore("- name: \"Auto\"")
        assertTrue(proxyBlock.contains("use: [\"Subs\"]"))
        assertTrue(proxyBlock.contains("\"HK\""))
        assertTrue(proxyBlock.contains("\"DIRECT\""))
        assertFalse(proxyBlock.contains("img-url"))
        assertFalse(yaml.contains("img-url"))
        assertFalse(yaml.contains("#1E90FF"))
        assertTrue(groups.contains("- name: \"SSIDGroup\""))
        val ssidBlock = groups.substringAfter("- name: \"SSIDGroup\"").substringBefore("- name:")
        assertTrue(ssidBlock.contains("type: select"))
        assertTrue(ssidBlock.contains("\"PROXY\""))
        assertTrue(ssidBlock.contains("\"DIRECT\""))
        assertTrue(groups.contains("filter: '(?i)HK|SG'"))                 // policy-regex-filter
        val emptyBlock = groups.substringAfter("- name: \"EmptyGroup\"").substringBefore("- name:")
        assertTrue(emptyBlock.contains("proxies: [\"DIRECT\"]"))           // 空组兜底
        assertFalse(groups.contains("GhostNode"))                          // 悬空引用被移除
        val danglingBlock = groups.substringAfter("- name: \"DanglingGroup\"").substringBefore("\n\n")
        assertTrue(danglingBlock.contains("\"HK-SS\""))
        assertTrue(danglingBlock.contains("use: [\"Subs\"]"))

        // ---------- 规则 ----------
        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"DOMAIN-SUFFIX,example.com,PROXY\""))
        assertTrue(rules.contains("  - \"DOMAIN-KEYWORD,ads,REJECT\""))               // REJECT-IMG → REJECT
        assertTrue(rules.contains("  - \"IP-CIDR,192.0.2.0/24,DIRECT,no-resolve\""))
        assertTrue(rules.contains("  - \"IP-CIDR6,2001:db8::/32,DIRECT,no-resolve\""))
        assertTrue(rules.contains("  - \"GEOIP,CN,DIRECT\""))
        assertTrue(rules.contains("  - \"DST-PORT,443,PROXY\""))                      // DEST-PORT → DST-PORT
        assertTrue(rules.contains("  - \"NETWORK,UDP,PROXY\""))                       // PROTOCOL,UDP → NETWORK,UDP
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(DST-PORT,443)),REJECT\""))
        assertTrue(rules.contains("  - \"NOT,((DOMAIN-SUFFIX,example.org)),DIRECT\""))
        assertFalse(rules.contains("URL-REGEX"))                              // CFG-23：mihomo 不支持，已跳过
        assertTrue(rules.contains("  - \"RULE-SET,Example,PROXY\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,PROXY\""))
        assertFalse(rules.contains("USER-AGENT"))
        assertFalse(rules.contains(">=443"))
        assertFalse(rules.contains("PROTOCOL,HTTP"))
        assertFalse(rules.contains("CN_List"))

        // ---------- Remote Rule → rule-providers ----------
        val ruleProviders = section(yaml, "rule-providers")
        assertTrue(ruleProviders.contains("\"Example\":"))
        assertTrue(ruleProviders.contains("behavior: classical"))
        assertTrue(ruleProviders.contains("path: ./ruleset/Example_1.yaml"))
        assertFalse(ruleProviders.contains("CN_List"))

        // ---------- Hosts / DNS ----------
        val hosts = section(yaml, "hosts")
        assertTrue(hosts.contains("\"fixed.example.com\": \"192.0.2.20\""))
        assertTrue(hosts.contains("\"multi.example.com\": [\"192.0.2.21\", \"192.0.2.22\", \"2001:db8::20\"]"))
        assertTrue(hosts.contains("\"198.51.100.10\": \"192.0.2.20\""))
        val dns = section(yaml, "dns")
        assertTrue(dns.contains("\"119.29.29.29\""))
        assertTrue(dns.contains("\"223.5.5.5\""))
        assertTrue(dns.contains("\"https://dns.alidns.com/dns-query\""))
        assertTrue(dns.contains("\"https://dns.google/dns-query\""))          // CFG-23：h3:// 降级 https://
        assertFalse(dns.contains("h3://"))
        assertTrue(dns.contains("enhanced-mode: fake-ip"))
        assertTrue(dns.contains("\"*.apple.com\""))
        assertTrue(dns.contains("nameserver-policy:"))
        assertTrue(dns.contains("\"dns.example.com\":"))
        assertTrue(dns.contains("\"doh.example.com\":"))
        assertTrue(dns.contains("- \"8.8.8.8\""))
        assertFalse(dns.contains("ssid:LOON WIFI"))

        // ---------- [General] 映射 ----------
        assertTrue(yaml.contains("allow-lan: true"))
        assertTrue(yaml.contains("ipv6: true"))
        assertTrue(yaml.contains("tun:"))
        assertTrue(yaml.contains("dns-hijack:"))
        assertTrue(yaml.contains("- \"any:53\""))
        assertTrue(yaml.contains("route-exclude-address:"))
        assertTrue(yaml.contains("- \"10.0.0.0/8\""))
        assertFalse(yaml.contains("\"localhost\"\n    - \"10")) // localhost 非 CIDR 不进入 route-exclude-address

        // ---------- 零静默丢弃：提醒覆盖所有跳过项 ----------
        val w = report.warnings.joinToString("\n")
        assertTrue(w.contains("Tailscale"))
        assertTrue(w.contains("DisabledSub"))
        assertTrue(w.contains("MissingSub"))
        assertTrue(w.contains("GhostNode"))
        assertTrue(w.contains("ssid 类型"))
        assertTrue(w.contains(">=443"))
        assertTrue(w.contains("USER-AGENT"))
        assertTrue(w.contains("URL-REGEX"))
        assertTrue(w.contains("h3://"))
        assertTrue(w.contains("降级为 https://"))
        assertTrue(w.contains("PROTOCOL,HTTP"))
        assertTrue(w.contains("max-timeout"))
        assertTrue(w.contains("wifi-access-socket5-port"))
        assertTrue(w.contains("ssid:LOON WIFI"))
        assertTrue(w.contains("[MITM] 已忽略 ca-p12"))
        assertTrue(w.contains("[MITM] 已忽略 ca-passphrase"))
        assertFalse(w.contains("examplebase64"))      // 不回显证书 base64
        assertTrue(w.contains("[Rewrite]"))
        assertTrue(w.contains("[Script]"))
        assertTrue(w.contains("[Plugin]"))
        assertTrue(w.contains("[Proxy Chain]"))
        assertTrue(w.contains("use-in-proxy"))
        assertTrue(w.contains("域名别名"))
    }

    @Test
    fun missingFinalFallsBackToMatchDirectWithWarning() {
        val conf = """
            [General]
            dns-server = 223.5.5.5
            [Proxy]
            A = Shadowsocks, a.example.com, 443, aes-128-gcm, "example-pass"
            [Proxy Group]
            G = select, A
            [Rule]
            DOMAIN-SUFFIX,example.com,G
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        val rules = section(res.yaml, "rules")
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,DIRECT\""))
        assertTrue(res.report.warnings.any { it.contains("缺少 FINAL") })
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
    }

    @Test
    fun emptyGroupNeverEmitsEmptyProxiesList() {
        val conf = """
            [Proxy Group]
            OnlyDangling = select, DoesNotExist
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        val groups = section(res.yaml, "proxy-groups")
        assertTrue(groups.contains("proxies: [\"DIRECT\"]"))
        assertFalse(groups.contains("proxies: []"))
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
        assertTrue(res.report.warnings.any { it.contains("OnlyDangling") })
    }

    @Test
    fun danglingRuleTargetFallsBackWithWarning() {
        val conf = """
            [Proxy]
            A = Shadowsocks, a.example.com, 443, aes-128-gcm, "example-pass"
            [Proxy Group]
            G = select, A
            [Rule]
            DOMAIN-SUFFIX,example.com,NoSuchGroup
            FINAL,NoSuchFinal
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        val rules = section(res.yaml, "rules")
        assertTrue(rules.contains("\"DOMAIN-SUFFIX,example.com,G\""))
        assertTrue(rules.contains("\"MATCH,G\""))
        assertTrue(res.report.warnings.any { it.contains("NoSuchGroup") })
        assertTrue(res.report.warnings.any { it.contains("NoSuchFinal") })
    }

    @Test
    fun remoteFilterWithoutSubscriptionKeepsFilterIntentForNineGroups() {
        // CFG-23：无订阅 URL 导入 iKeLee.lcf 模板时，9 个地区/全球筛选组引用的订阅不存在。
        // 必须同时保留 filter: 意图并补 proxies: ["DIRECT"] 占位——只有 filter: 是零成员组，
        // mihomo 校验报 "use or proxies missing"；合入订阅时自动补挂 use: [provider]。
        val conf = """
            [Proxy]
            A = Shadowsocks, a.example.com, 443, aes-128-gcm, "example-pass"
            [Remote Filter]
            香港节点 = NameKeyword,MissingSub,FilterKey = 香港
            台湾节点 = NameKeyword,MissingSub,FilterKey = 台湾
            日本节点 = NameKeyword,MissingSub,FilterKey = 日本
            韩国节点 = NameKeyword,MissingSub,FilterKey = 韩国
            新国节点 = NameKeyword,MissingSub,FilterKey = 新加坡
            美国节点 = NameKeyword,MissingSub,FilterKey = 美国
            德国节点 = NameKeyword,MissingSub,FilterKey = 德国
            游戏节点 = NameKeyword,MissingSub,FilterKey = 游戏
            全球节点 = NodeSelect,MissingSub
            [Proxy Group]
            策略 = select, 香港节点, DIRECT
            [Rule]
            FINAL,策略
        """.trimIndent()
        val res = LoonConfConverter.convert(conf, "iKeLee.lcf")
        assertEquals(9, res.report.convertedFilters)
        assertEquals(0, res.report.convertedProviders)
        val groups = section(res.yaml, "proxy-groups")
        for (key in listOf("香港", "台湾", "日本", "韩国", "新加坡", "美国", "德国", "游戏")) {
            assertTrue("应保留 filter: (?i)$key", groups.contains("filter: '(?i)$key'"))
        }
        // NodeSelect 全球组保留全选 filter 意图 + DIRECT 占位
        val globalBlock = groups.substringAfter("- name: \"全球节点\"").substringBefore("- name:")
        assertTrue(globalBlock.contains("filter: '.*'"))
        assertTrue(globalBlock.contains("proxies: [\"DIRECT\"]"))
        // 9 个筛选组（策略组之前）每组都同时含 filter: 与 proxies: ["DIRECT"]
        val filterPart = groups.substringBefore("- name: \"策略\"")
        assertEquals(9, Regex("proxies: \\[\"DIRECT\"\\]").findAll(filterPart).count())
        assertEquals(9, Regex("filter:").findAll(filterPart).count())
        assertTrue(res.report.warnings.any { it.contains("保留 filter") })
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
    }

    @Test
    fun unknownProtocolDoesNotCrashAndWarns() {
        val conf = """
            [Proxy]
            Weird = MagicProto, a.example.com, 443, foo=bar
            Good = Shadowsocks, b.example.com, 443, aes-128-gcm, "example-pass"
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        assertEquals(1, res.report.convertedProxies)
        assertTrue(res.report.warnings.any { it.contains("MagicProto") })
    }

    @Test
    fun officialLegacyExampleConfSyntaxConvertsCleanly() {
        // 来自 Loon0x00/LoonExampleConfig 的官方 example.conf 真实语法（节选）
        val legacy = listOf(
            "[General]",
            "skip-proxy = 192.168.0.0/16,10.0.0.0/8,172.16.0.0/12,localhost,*.local,e.crashlynatics.com",
            "bypass-tun = 10.0.0.0/8,100.64.0.0/10,127.0.0.0/8,192.168.0.0/16",
            "dns-server = system,119.29.29.29,223.5.5.5",
            "doh-server = https://example.com/dns-query",
            "allow-wifi-access = true",
            "wifi-access-http-port = 7222",
            "wifi-access-socket5-port = 7221",
            "proxy-test-url = http://www.qualcomm.cn/generate_204",
            "test-timeout = 3",
            "resource-parser = http://www.example.com/parser.js",
            "ssid-trigger = SSID-DIRECT",
            "real-ip = *.apple.com, *apple.com",
            "",
            "[Proxy]",
            "ss1 = Shadowsocks,example.com,443,aes-128-gcm,\"example-pass\",fast-open=false,udp=true",
            "ssObfs1 = Shadowsocks,example.com,80,aes-128-gcm,\"example-pass\",obfs-name=http,obfs-host=www.example.com,fast-open=true,udp=true",
            "ssr1 = ShadowsocksR,example.com,443,aes-256-cfb,\"example-pass\",protocol=orig,obfs=http_simple,obfs-param=download.example.com,fast-open=false,udp=true",
            "http2 = http,example.com,80,username,\"example-pass\"",
            "https3 = https,example.com,443,username,\"example-pass\",skip-cert-verify=true,tls-name=example.com",
            "vmess4 = vmess,example.com,10086,aes-128-gcm,\"11111111-2222-3333-4444-555555555555\",transport=ws,path=/,host=v3.example.com,over-tls=true,tls-name=example.com,skip-cert-verify=true",
            "vless1 = VLESS,example.com,10087,\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\",,transport=tcp,path=/,host=v3.example.com,over-tls=false",
            "vless2 = VLESS,example.com,10087,\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\",transport=ws,path=/,host=v3.example.com,over-tls=true,tls-name=example.com,skip-cert-verify=true",
            "trojan1 = trojan,example.com,443,\"example-pass\",skip-cert-verify=false,tls-name=example.com",
            "",
            "[Remote Proxy]",
            "Subs = https://example.com/server-complete.txt",
            "Subs2 = https://example2.com/server-complete.txt",
            "",
            "[Remote Filter]",
            "Netflix = NodeSelect,Subs",
            "Hulu = NameKeyword,Subs,Subs2,FilterKey = Hulu",
            "HK = NameRegex,Subs,FilterKey = *HK",
            "",
            "[Proxy Group]",
            "PROXY = select,Auto,1,2,3,4,Subs",
            "Auto = url-test,ss1,vmess4,Subs,url = http://bing.com/,interval = 600",
            "SSID = ssid, default = PROXY, cellular = DIRECT, \"DivineEngine\" = PROXY",
            "LoadBalance = load-balance,ss1,ssObfs1,Subs, url = http://bing.com, interval = 600,algorithm = pcc, max-timeout=3000",
            "Advertising = select,REJECT,DIRECT",
            "Final = select,PROXY,DIRECT",
            "",
            "[Rule]",
            "DOMAIN,google.com,PROXY",
            "GEOIP,CN,DIRECT",
            "FINAL,Final",
            "",
            "[Remote Rule]",
            "https://raw.githubusercontent.com/Loon0x00/LoonExampleConfig/master/Rule/ExampleRule.list,policy=PROXY,enabled=true",
            "",
            "[Host]",
            "*.testflight.apple.com = server:8.8.4.4",
            "ssid:LOON WIFI = server:system",
        ).joinToString("\n")
        val res = LoonConfConverter.convert(legacy, "example.conf")
        val yaml = res.yaml
        assertEquals(9, res.report.convertedProxies)
        assertEquals(2, res.report.convertedProviders)
        assertEquals(3, res.report.convertedFilters)
        assertEquals(6, res.report.convertedGroups)
        assertEquals(1, res.report.convertedRuleProviders)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())

        val proxies = section(yaml, "proxies")
        assertTrue(proxies.contains("type: ssr"))
        assertTrue(proxies.contains("type: http"))
        assertTrue(proxies.contains("sni: \"example.com\""))          // https3 tls-name → sni
        assertTrue(proxies.contains("type: vless"))
        assertTrue(proxies.contains("servername: \"example.com\""))    // vmess4/vless2 tls-name → servername
        assertTrue(proxies.contains("type: trojan"))
        assertTrue(proxies.contains("network: ws"))

        val groups = section(yaml, "proxy-groups")
        assertTrue(groups.contains("- name: \"Netflix\""))
        assertTrue(groups.contains("- name: \"Hulu\""))
        assertTrue(groups.contains("use: [\"Subs\", \"Subs2\"]"))
        assertTrue(groups.contains("filter: '(?i)Hulu'"))
        assertTrue(groups.contains("filter: '(?i)^.*HK$'"))
        val proxyBlock = groups.substringAfter("- name: \"PROXY\"").substringBefore("- name: \"Auto\"")
        assertTrue(proxyBlock.contains("\"Auto\""))
        assertTrue(proxyBlock.contains("use: [\"Subs\"]"))
        val ssidBlock = groups.substringAfter("- name: \"SSID\"").substringBefore("- name:")
        assertTrue(ssidBlock.contains("type: select"))
        assertTrue(ssidBlock.contains("\"DIRECT\""))

        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"MATCH,Final\""))
        assertTrue(rules.contains("  - \"RULE-SET,ExampleRule,PROXY\""))
        val dns = section(yaml, "dns")
        assertTrue(dns.contains("\"*.testflight.apple.com\":"))
        assertTrue(dns.contains("- \"8.8.4.4\""))
        assertTrue(res.report.warnings.any { it.contains("ssid:LOON WIFI") })
        assertTrue(res.report.warnings.any { it.contains("wifi-access-socket5-port") })
    }

    @Test
    fun hysteriaV1IsSplitFromHysteria2() {
        val conf = """
            [Proxy]
            Hy1 = Hysteria, hy1.example.com, 443, my-auth, up=30 Mbps, down=100 Mbps, protocol=udp, obfs=xplus, obfs-password=pw, sni=hy1.example.com, skip-cert-verify=true, alpn=h3
            Hy2 = Hysteria2, hy2.example.com, 443, "example-pass", sni=hy2.example.com, salamander-password=obfs
            Hy2Alias = hy2, alias.example.com, 8443, "example-pass", sni=alias.example.com
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        assertEquals(3, res.report.convertedProxies)
        val proxies = section(res.yaml, "proxies")
        val hy1Block = proxies.substringAfter("- name: \"Hy1\"").substringBefore("- name: \"Hy2\"")
        assertTrue(hy1Block.contains("type: hysteria"))
        assertFalse(hy1Block.contains("type: hysteria2"))
        assertTrue(hy1Block.contains("auth-str: \"my-auth\""))
        assertTrue(hy1Block.contains("up: \"30 Mbps\""))
        assertTrue(hy1Block.contains("down: \"100 Mbps\""))
        assertTrue(hy1Block.contains("protocol: udp"))
        assertTrue(hy1Block.contains("obfs: xplus"))
        assertTrue(hy1Block.contains("obfs-password: \"pw\""))
        assertTrue(hy1Block.contains("sni: \"hy1.example.com\""))
        assertTrue(hy1Block.contains("skip-cert-verify: true"))
        val hy2Block = proxies.substringAfter("- name: \"Hy2\"").substringBefore("- name: \"Hy2Alias\"")
        assertTrue(hy2Block.contains("type: hysteria2"))
        assertTrue(hy2Block.contains("password: \"example-pass\""))
        val aliasBlock = proxies.substringAfter("- name: \"Hy2Alias\"")
        assertTrue(aliasBlock.contains("type: hysteria2"))
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
    }

    @Test
    fun anyTlsDropsRealityAndMapsIdleParameters() {
        val conf = """
            [Proxy]
            Any = AnyTLS, any.example.com, 443, "example-pass", sni=any.example.com, public-key=example-pubkey, short-id=0123abcd, idle-session-check-interval=30, idle-session-timeout=60, min-idle-session=2, max-stream-count=10
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        assertEquals(1, res.report.convertedProxies)
        val proxies = section(res.yaml, "proxies")
        assertTrue(proxies.contains("type: anytls"))
        assertFalse(proxies.contains("reality-opts:"))
        assertTrue(proxies.contains("idle-session-check-interval: 30"))
        assertTrue(proxies.contains("idle-session-timeout: 60"))
        assertTrue(proxies.contains("min-idle-session: 2"))
        val w = res.report.warnings.joinToString("\n")
        assertTrue(w.contains("不支持 AnyTLS+Reality"))
        assertFalse(w.contains("idle-session-timeout 在 mihomo 中无对应"))
        assertTrue(w.contains("max-stream-count 在 mihomo 中无对应"))
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
    }

    @Test
    fun xhttpTransportIsConvertedInsteadOfSkipped() {
        val conf = """
            [Proxy]
            Xhttp = VLESS, x.example.com, 443, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", transport=xhttp, path=/xhttp, host=cdn.example.com, xhttp-mode=packet-up, over-tls=true, sni=x.example.com, public-key=example-pubkey, short-id=0123abcd
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        assertEquals(1, res.report.convertedProxies)
        val proxies = section(res.yaml, "proxies")
        assertTrue(proxies.contains("type: vless"))
        assertTrue(proxies.contains("reality-opts:")) // VLESS Reality 回归：仍保留
        assertTrue(proxies.contains("network: xhttp"))
        assertTrue(proxies.contains("xhttp-opts:"))
        assertTrue(proxies.contains("path: \"/xhttp\""))
        assertTrue(proxies.contains("host: \"cdn.example.com\""))
        assertTrue(proxies.contains("mode: packet-up"))
        assertFalse(res.report.warnings.any { it.contains("xhttp") && it.contains("已跳过") })
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
    }

    @Test
    fun multiPortRulesAreSplitAndUnsupportedRuleTypesSkipped() {
        // CFG-23：DEST-PORT,80,443,PROXY 多端口拆分；URL-REGEX 跳过；doh3 h3:// 降级。
        val conf = """
            [General]
            doh3-server = h3://dns.example.com/dns-query
            [Proxy]
            A = Shadowsocks, a.example.com, 443, aes-128-gcm, "example-pass"
            [Proxy Group]
            PROXY = select, A, DIRECT
            [Rule]
            DEST-PORT,80,443,PROXY
            SRC-PORT,1000-1002,8443,DIRECT
            DEST-PORT,99999,PROXY
            AND,((NETWORK,UDP),(DEST-PORT,80,443)),REJECT
            OR,((PROTOCOL,TCP),(DEST-PORT,8443)),DIRECT
            URL-REGEX,^http://example\.com,PROXY
            FINAL,PROXY
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        val rules = section(res.yaml, "rules")
        assertTrue(rules.contains("  - \"DST-PORT,80,PROXY\""))
        assertTrue(rules.contains("  - \"DST-PORT,443,PROXY\""))
        assertFalse(rules.contains("DST-PORT,80,443"))
        assertTrue(rules.contains("  - \"SRC-PORT,1000-1002,DIRECT\""))
        assertTrue(rules.contains("  - \"SRC-PORT,8443,DIRECT\""))
        assertFalse(rules.contains("99999"))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(OR,((DST-PORT,80),(DST-PORT,443)))),REJECT\""))
        assertTrue(rules.contains("  - \"OR,((NETWORK,TCP),(DST-PORT,8443)),DIRECT\""))
        assertFalse(rules.contains("URL-REGEX"))
        val dns = section(res.yaml, "dns")
        assertTrue(dns.contains("\"https://dns.example.com/dns-query\""))
        assertFalse(dns.contains("h3://"))
        val w = res.report.warnings.joinToString("\n")
        assertTrue(w.contains("多端口 80,443 已拆分"))
        assertTrue(w.contains("URL-REGEX"))
        assertTrue(w.contains("降级为 https://"))
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
    }

    @Test
    fun sanityCheckDetectsZeroMemberGroups() {
        // CFG-23：只有 filter: / 空 proxies / 空 use 都是零成员组，必须被检出。
        val bad = """
            proxy-groups:
              - name: "FilterOnly"
                type: select
                filter: '(?i)HK'
              - name: "EmptyProxies"
                type: select
                proxies: []
              - name: "EmptyUse"
                type: select
                use: []
                filter: '.*'
            rules:
              - "MATCH,DIRECT"
        """.trimIndent()
        val issues = LoonConfConverter.sanityCheck(bad)
        assertEquals(3, issues.count { it.contains("零成员组") })
        assertTrue(issues.any { it.contains("FilterOnly") })
        assertTrue(issues.any { it.contains("EmptyProxies") })
        assertTrue(issues.any { it.contains("EmptyUse") })

        val good = """
            proxy-groups:
              - name: "WithDirect"
                type: select
                filter: '(?i)HK'
                proxies: ["DIRECT"]
              - name: "WithUse"
                type: select
                use:
                  - "Subs"
                filter: '.*'
              - name: "WithProxiesList"
                type: select
                proxies:
                  - "DIRECT"
              - name: "IncludeAll"
                type: select
                include-all: true
            rules:
              - "MATCH,DIRECT"
        """.trimIndent()
        assertTrue(LoonConfConverter.sanityCheck(good).isEmpty())

        // h3:// 与 URL-REGEX 残留同样被检出（注释行不误报）
        val illegal = """
            dns:
              nameserver:
                - "h3://dns.example.com/dns-query"
            # 提醒：h3:// 已降级、URL-REGEX 已跳过
            rules:
              - "URL-REGEX,^http://example.com,DIRECT"
              - "MATCH,DIRECT"
        """.trimIndent()
        val illegalIssues = LoonConfConverter.sanityCheck(illegal)
        assertEquals(1, illegalIssues.count { it.contains("h3://") })
        assertEquals(1, illegalIssues.count { it.contains("URL-REGEX") })
    }

    @Test
    fun defaultTemplateIsValidAndReadyToRun() {
        val yaml = DefaultTemplate.YAML
        assertFalse(LoonConfConverter.isLoonConf(yaml))
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())
        assertTrue(yaml.contains("- name: \"全球代理\""))
        assertTrue(yaml.contains("- name: \"自动选择\""))
        assertTrue(yaml.contains("- name: \"故障转移\""))
        assertTrue(yaml.contains("- name: \"流媒体\""))
        assertTrue(yaml.contains("- name: \"AI 服务\""))
        assertTrue(yaml.contains("- name: \"苹果服务\""))
        assertTrue(yaml.contains("- name: \"广告拦截\""))
        assertTrue(yaml.contains("- name: \"漏网之鱼\""))
        assertTrue(yaml.contains("MATCH,漏网之鱼"))
        assertTrue(yaml.contains("GEOIP,CN,DIRECT"))
        assertTrue(yaml.contains("119.29.29.29"))
        assertTrue(yaml.contains("223.5.5.5"))
        assertTrue(yaml.contains("enhanced-mode: fake-ip"))
        assertTrue(yaml.contains("fallback-filter:"))
        // 每个策略组都带有效兜底成员，不出现空 proxies 列表
        val groups = section(yaml, "proxy-groups")
        assertFalse(groups.contains("proxies: []"))
        assertTrue(groups.contains("proxies:\n      - \"DIRECT\""))
        assertNotNull(DefaultTemplate.PROFILE_NAME)
    }
}
