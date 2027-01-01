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
        // CONV-167：筛选不再生成独立 select 假组；未被策略组/规则引用的筛选不出现在 proxy-groups
        for (filterName in listOf("Selected", "Hulu", "HK", "RegexSub", "NoAds", "NoProxy")) {
            assertFalse("不应有假筛选组 $filterName", groups.contains("- name: \"$filterName\""))
        }
        assertTrue(groups.contains("use: [\"Subs\"]"))

        // 策略组
        val proxyBlock = groups.substringAfter("- name: \"PROXY\"").substringBefore("- name: \"Auto\"")
        assertTrue(proxyBlock.contains("use: [\"Subs\"]"))
        // CONV-167：HK/RegexSub/Hulu 三个筛选内联为多正则并联，筛选名不进 proxies
        assertTrue(proxyBlock.contains("filter: '(?:(?i)^.*HK$)|(?:(?i)(SG|香港))|(?:(?i)Hulu)'"))
        assertFalse(proxyBlock.contains("\"HK\""))
        assertFalse(proxyBlock.contains("\"RegexSub\""))
        assertFalse(proxyBlock.contains("\"Hulu\""))
        assertTrue(proxyBlock.contains("\"DIRECT\""))
        assertFalse(proxyBlock.contains("img-url"))
        assertFalse(yaml.contains("img-url"))
        // CONV-168：img-url 映射为 icon，img-bg-color 未映射只报键名不报值
        assertTrue(proxyBlock.contains("icon: \"network.system\""))
        assertFalse(yaml.contains("#1E90FF"))
        assertTrue(groups.contains("# ssid 降级标记：原 Loon ssid 场景组"))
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
        assertTrue(w.contains("1 个 ssid 场景组已降级为普通手动组"))
        assertEquals(1, report.warnings.count { it.contains("个 ssid 场景组已降级为普通手动组") })
        assertTrue(w.contains(">=443"))
        assertTrue(w.contains("USER-AGENT"))
        assertTrue(w.contains("URL-REGEX"))
        assertTrue(w.contains("h3://"))
        assertTrue(w.contains("降级为 https://"))
        assertTrue(w.contains("PROTOCOL,HTTP"))
        assertTrue(w.contains("max-timeout"))
        assertTrue(w.contains("img-bg-color"))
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
        // CFG-23 + CONV-167：无订阅时筛选不生成假组；引用筛选的策略组内联保留 filter: 意图
        // 并补 proxies: ["DIRECT"] 占位——只有 filter: 是零成员组，mihomo 校验报
        // "use or proxies missing"；合入订阅时自动补挂 use: [provider]。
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
        // CONV-167：9 个筛选均不生成假组，只有「策略」一个真实策略组
        for (filterName in listOf("香港节点", "台湾节点", "日本节点", "韩国节点", "新国节点", "美国节点", "德国节点", "游戏节点", "全球节点")) {
            assertFalse("不应有假筛选组 $filterName", groups.contains("- name: \"$filterName\""))
        }
        // 「策略」内联香港筛选：filter 意图 + DIRECT 占位，筛选名不进 proxies
        val strategyBlock = groups.substringAfter("- name: \"策略\"")
        assertTrue(strategyBlock.contains("filter: '(?i)香港'"))
        assertTrue(strategyBlock.contains("proxies: [\"DIRECT\"]"))
        assertFalse(strategyBlock.contains("\"香港节点\""))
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
        // CONV-167：Netflix/Hulu/HK 筛选未被策略组引用，不生成假筛选组
        for (filterName in listOf("Netflix", "Hulu", "HK")) {
            assertFalse("不应有假筛选组 $filterName", groups.contains("- name: \"$filterName\""))
        }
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
    fun dstPortSpellingAcceptedInLogicAndTopLevelRules() {
        // CONV-115：已写成 mihomo 拼写 DST-PORT 的逻辑子条件与顶层规则不得被判不支持而跳过；
        // 与 DEST-PORT 同等输出 DST-PORT，多端口同样展开。
        val conf = """
            [Proxy]
            A = Shadowsocks, a.example.com, 443, aes-128-gcm, "example-pass"
            [Proxy Group]
            PROXY = select, A, DIRECT
            [Rule]
            DST-PORT,443,PROXY
            DST-PORT,80,8443,PROXY
            AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT
            OR,((DOMAIN-SUFFIX,example.com),(DST-PORT,8443)),DIRECT
            NOT,((DST-PORT,53)),DIRECT
            AND,((NETWORK,UDP),(DST-PORT,8080,8443)),REJECT
            FINAL,PROXY
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        val rules = section(res.yaml, "rules")
        assertTrue(rules.contains("  - \"DST-PORT,443,PROXY\""))
        assertTrue(rules.contains("  - \"DST-PORT,80,PROXY\""))
        assertTrue(rules.contains("  - \"DST-PORT,8443,PROXY\""))
        assertFalse(rules.contains("DST-PORT,80,8443"))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT\""))
        assertTrue(rules.contains("  - \"OR,((DOMAIN-SUFFIX,example.com),(DST-PORT,8443)),DIRECT\""))
        assertTrue(rules.contains("  - \"NOT,((DST-PORT,53)),DIRECT\""))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(OR,((DST-PORT,8080),(DST-PORT,8443)))),REJECT\""))
        val w = res.report.warnings.joinToString("\n")
        assertFalse(w.contains("逻辑子规则类型 DST-PORT"))
        assertFalse(w.contains("不支持的规则类型"))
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

    @Test
    fun ssidGroupsMergeIntoOneSummaryWarningAndKeepRuleReferences() {
        // POL-92A：多个 ssid 场景组 → 一条汇总提醒 + 逐组注释标记，组名不变、规则引用完整
        val conf = listOf(
            "[General]",
            "dns-server = 223.5.5.5",
            "",
            "[Proxy]",
            "HK-SS = Shadowsocks, hk.example.com, 8388, aes-128-gcm, \"example-pass\"",
            "",
            "[Proxy Group]",
            "HomeScene = ssid, default=HK-SS, cellular=DIRECT, \"Example Wi-Fi\"=DIRECT",
            "OfficeScene = ssid, default=DIRECT, cellular=HK-SS",
            "TravelScene = ssid, default=HK-SS, cellular=HK-SS",
            "Manual = select, HK-SS, DIRECT",
            "",
            "[Rule]",
            "DOMAIN-SUFFIX,example.com,HomeScene",
            "DOMAIN-SUFFIX,example.org,OfficeScene",
            "FINAL,TravelScene",
        ).joinToString("\n")
        val res = LoonConfConverter.convert(conf, "ssid-merge.conf")
        val yaml = res.yaml
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())

        val ssidWarnings = res.report.warnings.filter { it.contains("个 ssid 场景组已降级为普通手动组") }
        assertEquals(1, ssidWarnings.size)
        assertTrue(ssidWarnings[0].contains("3 个 ssid 场景组已降级为普通手动组"))
        assertTrue(ssidWarnings[0].contains("「HomeScene」"))
        assertTrue(ssidWarnings[0].contains("「OfficeScene」"))
        assertTrue(ssidWarnings[0].contains("「TravelScene」"))
        assertFalse(res.report.warnings.any { it.contains("为 ssid 类型") })

        val groups = section(yaml, "proxy-groups")
        assertEquals(3, occurrences(groups, "# ssid 降级标记"))
        for (name in listOf("HomeScene", "OfficeScene", "TravelScene")) {
            val block = groups.substringAfter("- name: \"$name\"").substringBefore("- name:")
            assertTrue(block.contains("type: select"))
        }
        // 非 ssid 组不带降级标记
        val manualBlock = groups.substringAfter("- name: \"Manual\"").substringBefore("\n\n")
        assertFalse(manualBlock.contains("ssid 降级标记"))

        // 规则引用不破：仍指向原组名，FINAL → MATCH 指向降级后的 TravelScene
        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"DOMAIN-SUFFIX,example.com,HomeScene\""))
        assertTrue(rules.contains("  - \"DOMAIN-SUFFIX,example.org,OfficeScene\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,TravelScene\""))
    }

    // ============================================================ iKeLee 2025-11-08 真实模板矩阵（8 份）

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/$name")) { "缺少测试夹具 /fixtures/$name" }
            .use { it.readBytes().toString(Charsets.UTF_8) }

    private fun occurrences(text: String, regex: String): Int = Regex(regex).findAll(text).count()

    @Test
    fun ikeleeAdvancedTemplateConvertsAllBlocksEndToEnd() {
        val raw = fixture("ikelee-advanced.lcf")
        assertTrue(LoonConfConverter.isLoonConf(raw))
        val res = LoonConfConverter.convert(raw, "Loon_Advanced_Config_By_iKeLee.lcf")
        val yaml = res.yaml
        val report = res.report

        assertEquals(0, report.convertedProxies)
        assertEquals(0, report.convertedProviders)
        assertEquals(8, report.convertedFilters)
        assertEquals(29, report.convertedGroups)
        assertEquals(12, report.convertedRules)
        assertEquals(6, report.convertedRuleProviders)
        assertEquals(0, report.convertedHosts)
        assertEquals(0, report.convertedDnsPolicies)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())
        // 头部提醒计数与最终 report 完全一致（回归：渲染 tun 阶段追加提醒后不再少 1 条）
        assertTrue(yaml.contains("# 转换提醒：${report.warnings.size} 条"))
        assertTrue(yaml.contains("# ===== 转换提醒 ${report.warnings.size} 条"))

        // [General] → 顶层 / tun / dns
        assertTrue(yaml.contains("allow-lan: false"))
        assertTrue(yaml.contains("ipv6: false"))
        assertTrue(yaml.contains("enhanced-mode: fake-ip"))
        assertTrue(yaml.contains("fake-ip-range: 198.18.0.1/16"))
        assertTrue(yaml.contains("- \"system\""))
        assertTrue(yaml.contains("dns-hijack:"))
        assertTrue(yaml.contains("- \"any:53\""))
        assertTrue(yaml.contains("route-exclude-address:"))
        assertTrue(yaml.contains("- \"10.0.0.0/8\""))
        assertTrue(yaml.contains("- \"255.255.255.255/32\""))

        // CONV-167：8 个 NameRegex 筛选不生成假组，内联进引用它的手动/自动组（无订阅 → filter + DIRECT 占位）
        val groups = section(yaml, "proxy-groups")
        for (filterName in listOf("香港节点", "台湾节点", "日本节点", "韩国节点", "新国节点", "美国节点", "游戏节点", "全球节点")) {
            assertFalse("不应有假筛选组 $filterName", groups.contains("- name: \"$filterName\""))
        }
        assertEquals(14, occurrences(groups, "proxies: \\[\"DIRECT\"\\]"))  // 8 手动 + 6 自动组内联占位
        assertTrue(groups.contains("(?=.*((?i)🇭🇰|香港|(\\b(HK|HKG|Hong)(\\d+)?\\b)))"))
        // 负向先行（排除 游戏 / 流量 / 到期）必须原样保留给 mihomo(regexp2)
        assertTrue(groups.contains("(?!.*((?i)回国|校园|游戏|🎮|(\\b(GAME)\\b)))"))
        assertTrue(groups.contains("(?!.*((?i)群|邀请|返利|循环|官网|客服|"))

        // [Proxy Group] 14 个 ssid 场景组 → select + 区域策略 + DIRECT；8 个手动 select；6 个 url-test；1 个 fallback
        assertTrue(groups.contains("- name: \"香港手动场景\"\n    type: select\n    proxies: [\"香港手动策略\", \"DIRECT\"]"))
        assertTrue(groups.contains("- name: \"美国自动场景\"\n    type: select\n    proxies: [\"美国自动策略\", \"DIRECT\"]"))
        assertEquals(6, occurrences(groups, "type: url-test"))
        assertEquals(1, occurrences(groups, "type: fallback"))
        // POL-92A：14 个 ssid 场景组只出一条汇总提醒（不再逐组刷屏），逐组注释标记 14 处
        assertEquals(1, report.warnings.count { it.contains("个 ssid 场景组已降级为普通手动组") })
        assertTrue(report.warnings.any { it.contains("14 个 ssid 场景组已降级为普通手动组") })
        assertEquals(0, occurrences(report.warnings.joinToString("\n"), "为 ssid 类型"))
        assertEquals(14, occurrences(groups, "# ssid 降级标记"))
        // CONV-167：url-test 自动组直接带 filter + DIRECT 占位，不再单成员指向 select 假组
        val hkAutoBlock = groups.substringAfter("- name: \"香港自动策略\"").substringBefore("- name:")
        assertTrue(hkAutoBlock.contains("type: url-test"))
        assertTrue(hkAutoBlock.contains("proxies: [\"DIRECT\"]"))
        assertTrue(hkAutoBlock.contains("filter: '^(?=.*((?i)🇭🇰|香港|"))
        assertFalse(hkAutoBlock.contains("\"香港节点\""))
        assertTrue(hkAutoBlock.contains("url: \"http://www.gstatic.com/generate_204\""))
        assertTrue(hkAutoBlock.contains("interval: 60"))
        assertTrue(hkAutoBlock.contains("tolerance: 50"))
        val fallbackBlock = groups.substringAfter("- name: \"兜底后备策略\"").substringBefore("\n\n")
        assertTrue(fallbackBlock.contains("type: fallback"))
        assertTrue(
            fallbackBlock.contains(
                "proxies: [\"香港自动场景\", \"台湾自动场景\", \"日本自动场景\", \"韩国自动场景\", \"新国自动场景\", \"美国自动场景\"]",
            ),
        )
        assertTrue(fallbackBlock.contains("interval: 60"))
        assertFalse(yaml.contains("img-url"))
        assertFalse(yaml.contains("max-timeout:"))
        assertTrue(report.warnings.any { it.contains("max-timeout") })

        // [Rule] + [Remote Rule]
        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"IP-CIDR,28.0.0.1/8,DIRECT\""))
        assertTrue(rules.contains("  - \"IP-CIDR6,fc00::/18,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,TikTok,新国手动场景\""))
        assertTrue(rules.contains("  - \"RULE-SET,AI,美国手动场景\""))
        assertTrue(rules.contains("  - \"RULE-SET,Speedtest Intl,全球手动场景\""))
        assertTrue(rules.contains("  - \"RULE-SET,Netflix,新国手动场景\""))
        assertTrue(rules.contains("  - \"RULE-SET,LAN,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,CN REGION,DIRECT\""))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,兜底后备策略\""))

        val rps = section(yaml, "rule-providers")
        assertEquals(6, occurrences(rps, "type: http"))
        assertEquals(6, occurrences(rps, "behavior: classical"))
        assertTrue(rps.contains("\"Speedtest Intl\":"))
        assertTrue(rps.contains("path: ./ruleset/Speedtest_Intl_3.yaml"))
        assertTrue(rps.contains("url: \"https://kelee.one/rules/TikTok.lsr\""))

        // [Host] ssid 行被诚实告警忽略（不写入 hosts）
        assertFalse(yaml.contains("\nhosts:"))
        val w = report.warnings.joinToString("\n")
        assertTrue(w.contains("[Host] SSID 指定 DNS「ssid: PHICOMM_5G」"))
        // [Plugin] 9 条、[MITM] 敏感字段不落 YAML 不回显内容
        assertEquals(9, report.warnings.count { it.startsWith("[Plugin] 未转换") })
        assertTrue(w.contains("[MITM] 已忽略 ca-p12"))
        assertTrue(w.contains("[MITM] 已忽略 ca-passphrase"))
        assertTrue(w.contains("dns-reject-mode=LoopbackIP"))
        assertTrue(w.contains("ipv6-vif=off"))
        assertTrue(w.contains("disable-stun=true"))
    }

    @Test
    fun ikeleeAutoTemplateConvertsFiltersFallbackAndRules() {
        val res = LoonConfConverter.convert(fixture("ikelee-auto.lcf"), "Loon_Auto_Config_By_iKeLee.lcf")
        val yaml = res.yaml
        val report = res.report
        assertEquals(0, report.convertedProxies)
        assertEquals(0, report.convertedProviders)
        assertEquals(8, report.convertedFilters)
        assertEquals(15, report.convertedGroups)
        assertEquals(8, report.convertedRules)
        assertEquals(6, report.convertedRuleProviders)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())

        val groups = section(yaml, "proxy-groups")
        // CONV-167：无假筛选组；8 手动 + 6 自动组内联筛选（filter + DIRECT 占位）
        assertFalse(groups.contains("- name: \"香港节点\""))
        assertEquals(14, occurrences(groups, "proxies: \\[\"DIRECT\"\\]"))
        assertEquals(6, occurrences(groups, "type: url-test"))
        assertEquals(1, occurrences(groups, "type: fallback"))
        val hkManualBlock = groups.substringAfter("- name: \"香港手动策略\"").substringBefore("- name:")
        assertTrue(hkManualBlock.contains("type: select"))
        assertTrue(hkManualBlock.contains("filter: '^(?=.*((?i)🇭🇰|香港|"))
        assertFalse(hkManualBlock.contains("\"香港节点\""))
        val hkAutoBlock = groups.substringAfter("- name: \"香港时延优选\"").substringBefore("- name:")
        assertTrue(hkAutoBlock.contains("type: url-test"))
        assertTrue(hkAutoBlock.contains("filter: '^(?=.*((?i)🇭🇰|香港|"))
        assertFalse(hkAutoBlock.contains("\"香港节点\""))
        val fb = groups.substringAfter("- name: \"兜底后备策略\"").substringBefore("\n\n")
        assertTrue(fb.contains("type: fallback"))
        assertTrue(fb.contains("proxies: [\"香港时延优选\", \"台湾时延优选\", \"日本时延优选\", \"韩国时延优选\", \"新国时延优选\", \"美国时延优选\"]"))

        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"RULE-SET,Telegram,兜底后备策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,TikTok,新国手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,AI,美国手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,Speedtest Intl,全球手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,LAN,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,CN REGION,DIRECT\""))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,兜底后备策略\""))
        assertEquals(6, occurrences(section(yaml, "rule-providers"), "behavior: classical"))
        val w = report.warnings.joinToString("\n")
        assertEquals(8, report.warnings.count { it.contains("暂无可用订阅") })
        assertEquals(9, report.warnings.count { it.startsWith("[Plugin] 未转换") })
        assertTrue(w.contains("[MITM] 已忽略 ca-p12"))
        assertTrue(w.contains("max-timeout"))
        assertTrue(yaml.contains("# 转换提醒：${report.warnings.size} 条"))
    }

    @Test
    fun ikeleeBeginnerTemplateConvertsSingleGlobalGroup() {
        val res = LoonConfConverter.convert(fixture("ikelee-beginner.lcf"), "Loon_Beginner_Config_By_iKeLee.lcf")
        val yaml = res.yaml
        val report = res.report
        assertEquals(0, report.convertedProxies)
        assertEquals(0, report.convertedProviders)
        assertEquals(1, report.convertedFilters)
        assertEquals(1, report.convertedGroups)
        assertEquals(5, report.convertedRuleProviders)
        assertEquals(7, report.convertedRules)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())

        val groups = section(yaml, "proxy-groups")
        // CONV-167：全球筛选内联进全球手动策略，不生成假组
        assertFalse(groups.contains("- name: \"全球节点\""))
        val globalManualBlock = groups.substringAfter("- name: \"全球手动策略\"")
        assertTrue(globalManualBlock.contains("type: select"))
        assertTrue(globalManualBlock.contains("filter: '^(?=.*(.))(?!.*((?i)群|邀请|"))
        assertTrue(globalManualBlock.contains("proxies: [\"DIRECT\"]"))
        assertFalse(globalManualBlock.contains("\"全球节点\""))

        val rps = section(yaml, "rule-providers")
        assertTrue(rps.contains("\"TikTok\":"))
        assertTrue(rps.contains("\"AI\":"))
        assertTrue(rps.contains("\"Speedtest Intl\":"))
        assertTrue(rps.contains("\"LAN\":"))
        assertTrue(rps.contains("\"CN REGION\":"))
        assertEquals(5, occurrences(rps, "behavior: classical"))

        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"RULE-SET,TikTok,全球手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,AI,全球手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,Speedtest Intl,全球手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,LAN,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,CN REGION,DIRECT\""))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,全球手动策略\""))
        val w = report.warnings.joinToString("\n")
        assertEquals(1, report.warnings.count { it.contains("暂无可用订阅") })
        assertEquals(9, report.warnings.count { it.startsWith("[Plugin] 未转换") })
        assertTrue(w.contains("[MITM] 已忽略 ca-p12"))
        assertTrue(yaml.contains("# 转换提醒：${report.warnings.size} 条"))
    }

    @Test
    fun ikeleeDebugTemplateHasNoGroupsAndMapsBuiltinProxyToDirect() {
        val res = LoonConfConverter.convert(fixture("ikelee-debug.lcf"), "Loon_Debug_Config_By_iKeLee.lcf")
        val yaml = res.yaml
        val report = res.report
        assertEquals(0, report.convertedProxies)
        assertEquals(0, report.convertedProviders)
        assertEquals(0, report.convertedFilters)
        assertEquals(0, report.convertedGroups)
        assertEquals(2, report.convertedRuleProviders)
        assertEquals(4, report.convertedRules)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())
        assertFalse(yaml.contains("proxy-groups:"))
        assertFalse(yaml.contains("proxies:"))
        assertFalse(yaml.contains("proxy-providers:"))

        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"RULE-SET,LAN,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,CN REGION,DIRECT\""))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,DIRECT\""))
        val w = report.warnings.joinToString("\n")
        assertTrue(w.contains("Loon 内置策略 PROXY 没有同名策略组可对应，已统一映射为「DIRECT」"))
        assertEquals(1, report.warnings.count { it.startsWith("[Plugin] 未转换") })
        assertTrue(w.contains("[MITM] 已忽略 ca-p12"))
        assertTrue(yaml.contains("# 转换提醒：${report.warnings.size} 条"))
    }

    @Test
    fun ikeleeManualSelectTemplateConvertsEightFiltersAndEightGroups() {
        val res = LoonConfConverter.convert(fixture("ikelee-manual-select.lcf"), "Loon_Manual_Select_Config_By_iKeLee.lcf")
        val yaml = res.yaml
        val report = res.report
        assertEquals(0, report.convertedProxies)
        assertEquals(0, report.convertedProviders)
        assertEquals(8, report.convertedFilters)
        assertEquals(8, report.convertedGroups)
        assertEquals(6, report.convertedRuleProviders)
        assertEquals(8, report.convertedRules)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())

        val groups = section(yaml, "proxy-groups")
        // CONV-167：本模板无 [Remote Proxy]，筛选省略订阅名也无 enabled 订阅可挂，
        // 8 个手动组内联 filter + DIRECT 占位（合入订阅后由 SubscriptionMerger 补挂 use）
        for (filterName in listOf("香港节点", "台湾节点", "日本节点", "韩国节点", "新国节点", "美国节点", "游戏节点", "全球节点")) {
            assertFalse("不应有假筛选组 $filterName", groups.contains("- name: \"$filterName\""))
        }
        assertEquals(8, occurrences(groups, "proxies: \\[\"DIRECT\"\\]"))
        assertEquals(0, occurrences(groups, "use:"))
        assertEquals(0, occurrences(groups, "type: url-test"))
        assertEquals(0, occurrences(groups, "type: fallback"))
        assertEquals(0, report.warnings.count { it.contains("个 ssid 场景组已降级为普通手动组") })
        assertEquals(0, occurrences(groups, "# ssid 降级标记"))
        // CONV-167：手动组内联筛选 filter，不指向假筛选组
        assertFalse(groups.contains("- name: \"香港节点\""))
        assertFalse(groups.contains("- name: \"全球节点\""))
        val hkManualBlock = groups.substringAfter("- name: \"香港手动策略\"").substringBefore("- name:")
        assertTrue(hkManualBlock.contains("type: select"))
        assertTrue(hkManualBlock.contains("filter: '^(?=.*((?i)🇭🇰|香港|"))
        assertFalse(hkManualBlock.contains("\"香港节点\""))
        val globalManualBlock = groups.substringAfter("- name: \"全球手动策略\"")
        assertTrue(globalManualBlock.contains("filter: '^(?=.*(.))(?!.*((?i)群|邀请|"))
        assertFalse(globalManualBlock.contains("\"全球节点\""))

        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"RULE-SET,TikTok,全球手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,AI,全球手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,Netflix,新国手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,LAN,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,CN REGION,DIRECT\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,香港手动策略\""))
        assertEquals(9, report.warnings.count { it.startsWith("[Plugin] 未转换") })
        assertTrue(yaml.contains("# 转换提醒：${report.warnings.size} 条"))
    }

    @Test
    fun ikeleeReturnToChinaTemplateConvertsDohAndTwoFilters() {
        val res = LoonConfConverter.convert(fixture("ikelee-return-to-china.lcf"), "Loon_Return_to_China_Config_By_iKeLee.lcf")
        val yaml = res.yaml
        val report = res.report
        assertEquals(0, report.convertedProxies)
        assertEquals(0, report.convertedProviders)
        assertEquals(2, report.convertedFilters)
        assertEquals(2, report.convertedGroups)
        assertEquals(8, report.convertedRuleProviders)
        assertEquals(10, report.convertedRules)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())

        val dns = section(yaml, "dns")
        assertTrue(dns.contains("- \"system\""))
        assertTrue(dns.contains("- \"https://1.1.1.1/dns-query\""))
        assertTrue(dns.contains("- \"https://dns.google/dns-query\""))

        val groups = section(yaml, "proxy-groups")
        // CONV-167：回国/其他筛选内联进手动组，不生成假组
        assertFalse(groups.contains("- name: \"回国节点\""))
        assertFalse(groups.contains("- name: \"其他节点\""))
        val homeBlock = groups.substringAfter("- name: \"回国手动策略\"").substringBefore("- name: \"其他手动策略\"")
        assertTrue(homeBlock.contains("filter: '"))
        assertTrue(homeBlock.contains("🇨🇳|回国|中国|上海|广州|北京"))
        assertTrue(homeBlock.contains("\\b(CN|China)(\\d+)?\\b"))
        assertTrue(homeBlock.contains("proxies: [\"DIRECT\"]"))
        assertFalse(homeBlock.contains("\"回国节点\""))
        val otherBlock = groups.substringAfter("- name: \"其他手动策略\"")
        assertTrue(otherBlock.contains("(?!.*((?i)🇨🇳|回国|中国|上海|广州|北京"))
        assertTrue(otherBlock.contains("proxies: [\"DIRECT\"]"))
        assertFalse(otherBlock.contains("\"其他节点\""))

        val rps = section(yaml, "rule-providers")
        for (tag in listOf("爱奇艺视频", "优酷视频", "腾讯视频", "哔哩哔哩", "网易云音乐", "喜马拉雅", "LAN", "CN REGION")) {
            assertTrue("缺少远程规则集 $tag", rps.contains("\"$tag\":"))
        }
        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"RULE-SET,爱奇艺视频,回国手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,网易云音乐,回国手动策略\""))
        assertTrue(rules.contains("  - \"RULE-SET,LAN,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,CN REGION,回国手动策略\""))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,DIRECT\""))
        val w = report.warnings.joinToString("\n")
        assertFalse(w.contains("不存在"))
        assertEquals(9, report.warnings.count { it.startsWith("[Plugin] 未转换") })
        assertTrue(yaml.contains("# 转换提醒：${report.warnings.size} 条"))
    }

    @Test
    fun ikeleeTvosTemplateConvertsSelectorsUrlTestFallbackAnd18RuleProviders() {
        val res = LoonConfConverter.convert(fixture("ikelee-tvos.lcf"), "Loon_tvOS_Config_By_iKeLee.lcf")
        val yaml = res.yaml
        val report = res.report
        assertEquals(0, report.convertedProxies)
        assertEquals(0, report.convertedProviders)
        assertEquals(8, report.convertedFilters)
        assertEquals(22, report.convertedGroups)
        assertEquals(18, report.convertedRuleProviders)
        assertEquals(20, report.convertedRules)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())

        val groups = section(yaml, "proxy-groups")
        // CONV-167：8 个筛选不再占组数，只剩 22 个真实策略组
        assertEquals(22, occurrences(groups, "- name: "))
        assertEquals(15, occurrences(groups, "type: select"))
        assertEquals(6, occurrences(groups, "type: url-test"))
        assertEquals(1, occurrences(groups, "type: fallback"))
        assertFalse(groups.contains("- name: \"香港节点\""))
        val hkAutoBlock = groups.substringAfter("- name: \"香港时延优选\"").substringBefore("- name:")
        assertTrue(hkAutoBlock.contains("type: url-test"))
        assertTrue(hkAutoBlock.contains("filter: '^(?=.*((?i)🇭🇰|香港|"))
        assertTrue(hkAutoBlock.contains("tolerance: 20"))
        assertFalse(hkAutoBlock.contains("\"香港节点\""))
        assertTrue(
            groups.contains(
                "- name: \"YouTube\"\n    type: select\n" +
                    "    proxies: [\"香港时延优选\", \"台湾时延优选\", \"日本时延优选\", \"韩国时延优选\", \"新国时延优选\", \"美国时延优选\"]",
            ),
        )
        assertTrue(groups.contains("- name: \"Apple Account\"\n    type: select\n    proxies: [\"DIRECT\", \"香港时延优选\""))
        val fb = groups.substringAfter("- name: \"兜底后备策略\"").substringBefore("\n\n")
        assertTrue(fb.contains("type: fallback"))
        assertTrue(fb.contains("proxies: [\"香港时延优选\", \"台湾时延优选\", \"日本时延优选\", \"韩国时延优选\", \"新国时延优选\", \"美国时延优选\"]"))

        val rps = section(yaml, "rule-providers")
        assertEquals(18, occurrences(rps, "behavior: classical"))
        assertTrue(rps.contains("\"Speedtest Intl\":"))
        assertTrue(rps.contains("path: ./ruleset/Speedtest_Intl_2.yaml"))
        assertTrue(rps.contains("\"Prime Video\":"))
        assertTrue(rps.contains("path: ./ruleset/Prime_Video_7.yaml"))

        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"RULE-SET,AI,AI\""))
        assertTrue(rules.contains("  - \"RULE-SET,Speedtest Intl,Speedtest Intl\""))
        assertTrue(rules.contains("  - \"RULE-SET,Youtube,YouTube\""))
        assertTrue(rules.contains("  - \"RULE-SET,CN REGION,DIRECT\""))
        assertTrue(rules.contains("  - \"AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,兜底后备策略\""))
        val w = report.warnings.joinToString("\n")
        assertFalse(w.contains("不存在"))
        assertEquals(8, report.warnings.count { it.contains("暂无可用订阅") })
        assertEquals(1, report.warnings.count { it.startsWith("[Plugin] 未转换") })
        assertTrue(w.contains("max-timeout"))
        assertTrue(yaml.contains("# 转换提醒：${report.warnings.size} 条"))
    }

    @Test
    fun ikeleeDefaultMinimalTemplateConvertsWarpWireGuardAndFullSkeleton() {
        // 夹具为第 8 份 default 模板的脱敏版：私有订阅 URL / 私钥 / reserved / 个人 SSID / CA 证书均替换为演示值。
        val res = LoonConfConverter.convert(fixture("ikelee-default-minimal.lcf"), "default.lcf")
        val yaml = res.yaml
        val report = res.report
        assertEquals(1, report.convertedProxies)
        assertEquals(1, report.convertedProviders)
        assertEquals(8, report.convertedFilters)
        assertEquals(48, report.convertedGroups)
        assertEquals(32, report.convertedRules)
        assertEquals(19, report.convertedRuleProviders)
        assertEquals(0, report.convertedHosts)
        assertEquals(0, report.convertedDnsPolicies)
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())
        assertTrue(yaml.contains("allow-lan: true"))
        assertTrue(yaml.contains("ipv6: true"))

        // [Proxy] WireGuard peers=[{...}] 带引号内的逗号与 reserved=[...]：修复前被 splitCsv 拆散导致整节点被跳过
        val proxies = section(yaml, "proxies")
        assertTrue(proxies.contains("- name: \"WARP\""))
        assertTrue(proxies.contains("type: wireguard"))
        assertTrue(proxies.contains("server: \"engage.nanocat.cloud\""))
        assertTrue(proxies.contains("port: 2408"))
        assertTrue(proxies.contains("ip: \"172.16.0.2\""))
        assertTrue(proxies.contains("ipv6: \"2606:4700:cf1:1000::7\""))
        assertTrue(proxies.contains("private-key: \"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\""))
        assertTrue(proxies.contains("public-key: \"bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=\""))
        assertTrue(proxies.contains("reserved: [1, 2, 3]"))
        assertTrue(proxies.contains("mtu: 1280"))
        assertTrue(proxies.contains("dns: [\"1.1.1.1\", \"2606:4700:4700::1111\"]"))
        assertTrue(proxies.contains("remote-dns-resolve: true"))
        assertTrue(proxies.contains("udp: true"))
        assertTrue(proxies.contains("persistent-keepalive: 45"))
        val w = report.warnings.joinToString("\n")
        assertFalse(w.contains("reserved="))
        assertFalse(w.contains("keepalive 参数在 mihomo 中无对应"))

        // [Remote Proxy] 启用的订阅 → proxy-provider；enabled=false 的 Kitty 跳过
        val providers = section(yaml, "proxy-providers")
        assertTrue(providers.contains("\"微斯人，吾谁与归\":"))
        assertTrue(providers.contains("url: \"https://sub.example.com/ikelee-default.yaml\""))
        assertTrue(providers.contains("path: ./providers/item_1.yaml"))
        assertFalse(providers.contains("Kitty"))
        assertTrue(w.contains("「Kitty」标记 enabled=false，已跳过"))

        // [Proxy Group] 14 ssid + 48 组（含 6 url-test / 6 fallback 故障转移 + 1 兜底 / 6 load-balance）
        val groups = section(yaml, "proxy-groups")
        // CONV-167：筛选组内联 use 自带订阅，不再需要 DIRECT 占位
        assertEquals(0, occurrences(groups, "proxies: \\[\"DIRECT\"\\]"))
        assertEquals(26, occurrences(groups, "use: \\[\"微斯人，吾谁与归\"\\]"))  // 8 手动 + 6 时延优选 + 6 故障转移 + 6 负载均衡
        // POL-92A：同 advanced，14 个 ssid 组合并为一条汇总提醒 + 14 处注释标记
        assertEquals(1, report.warnings.count { it.contains("个 ssid 场景组已降级为普通手动组") })
        assertTrue(report.warnings.any { it.contains("14 个 ssid 场景组已降级为普通手动组") })
        assertEquals(14, occurrences(groups, "# ssid 降级标记"))
        assertEquals(6, occurrences(groups, "type: url-test"))
        assertEquals(7, occurrences(groups, "type: fallback"))
        assertEquals(6, occurrences(groups, "type: load-balance"))
        assertTrue(groups.contains("- name: \"代理链测速\"\n    type: select\n    proxies: [\"WARP\"]"))
        assertTrue(w.contains("策略组「代理链测速」引用了不存在的节点 / 订阅 / 筛选「美国代理链」"))
        assertTrue(groups.contains("- name: \"香港手动场景\"\n    type: select\n    proxies: [\"香港手动策略\", \"DIRECT\"]"))
        val hkLbBlock = groups.substringAfter("- name: \"香港负载均衡\"").substringBefore("- name:")
        assertTrue(hkLbBlock.contains("type: load-balance"))
        assertTrue(hkLbBlock.contains("use: [\"微斯人，吾谁与归\"]"))
        assertTrue(hkLbBlock.contains("filter: '^(?=.*((?i)🇭🇰|香港|"))
        assertTrue(hkLbBlock.contains("strategy: consistent-hashing"))
        assertFalse(hkLbBlock.contains("\"香港节点\""))
        val fb = groups.substringAfter("- name: \"兜底后备策略\"").substringBefore("\n\n")
        assertTrue(fb.contains("type: fallback"))
        assertTrue(fb.contains("proxies: [\"香港自动场景\", \"台湾自动场景\", \"日本自动场景\", \"美国自动场景\", \"韩国自动场景\", \"新国自动场景\"]"))

        // [Rule] / [Remote Rule]：policy=WARP 直接解析到 WireGuard 节点；enabled=false 跳过
        val rules = section(yaml, "rules")
        assertTrue(rules.contains("  - \"DOMAIN-SUFFIX,apple-relay.apple.com,美国自动场景\""))
        assertTrue(rules.contains("  - \"IP-CIDR,28.0.0.1/8,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,Bybit,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,Steam.lsr,WARP\""))
        assertTrue(rules.contains("  - \"RULE-SET,Youtube,WARP\""))
        assertTrue(rules.contains("  - \"RULE-SET,Apple Account,DIRECT\""))
        assertTrue(rules.contains("  - \"RULE-SET,CN REGION,DIRECT\""))
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,兜底后备策略\""))
        assertFalse(rules.contains("Pinduoduo.lsr"))
        assertFalse(rules.contains("AppStore.lsr"))
        assertFalse(rules.contains("DST-PORT,3478"))   // disable-stun = false
        val rps = section(yaml, "rule-providers")
        assertEquals(19, occurrences(rps, "behavior: classical"))
        assertFalse(rps.contains("Pinduoduo.lsr"))
        assertFalse(rps.contains("AppStore.lsr"))

        // [Host] / [Plugin] / [Proxy Chain] / [MITM]
        assertFalse(yaml.contains("\nhosts:"))
        assertTrue(w.contains("[Host] SSID 指定 DNS「ssid:HomeWiFi」"))
        assertEquals(43, report.warnings.count { it.startsWith("[Plugin] 未转换") })
        assertEquals(2, report.warnings.count { it.startsWith("[Proxy Chain] 未转换") })
        assertTrue(w.contains("[MITM] 已忽略 ca-p12"))
        assertTrue(w.contains("[MITM] 已忽略 ca-passphrase"))
        assertTrue(yaml.contains("# 转换提醒：${report.warnings.size} 条"))
        assertTrue(yaml.contains("# ===== 转换提醒 ${report.warnings.size} 条"))
    }

    @Test
    fun allEightIkeleeTemplatesKeepWarningCountsInSyncAndNeverEmitZeroMemberGroups() {
        val files = listOf(
            "ikelee-advanced.lcf",
            "ikelee-auto.lcf",
            "ikelee-beginner.lcf",
            "ikelee-debug.lcf",
            "ikelee-manual-select.lcf",
            "ikelee-return-to-china.lcf",
            "ikelee-tvos.lcf",
            "ikelee-default-minimal.lcf",
        )
        for (name in files) {
            val res = LoonConfConverter.convert(fixture(name), name)
            assertTrue("$name 转换出现内部校验问题", LoonConfConverter.sanityCheck(res.yaml).isEmpty())
            assertTrue(
                "$name 头部提醒计数与 report 不一致：" +
                    res.yaml.lineSequence().firstOrNull { it.startsWith("# 转换提醒：") },
                res.yaml.contains("# 转换提醒：${res.report.warnings.size} 条"),
            )
            assertTrue(
                "$name 底部提醒计数与 report 不一致",
                res.yaml.contains("# ===== 转换提醒 ${res.report.warnings.size} 条"),
            )
            // 严禁出现零成员策略组（既无 proxies 又无 use）
            val groups = section(res.yaml, "proxy-groups")
            if (groups.isNotBlank()) {
                assertFalse("$name 产出空 proxies", groups.contains("proxies: []"))
                assertFalse("$name 产出空 use", groups.contains("use: []"))
            }
        }
    }

    @Test
    fun textRuleProvidersGetFormatTextButYamlDoesNot() {
        // RULE-57：.lsr/.list/.snippet/.txt 未写 format: text 时 mihomo 报
        // "file must have a payload field" 或静默 ruleCount: 0；判定忽略 ?query 且不区分大小写，
        // 普通 .yaml 规则集不误加 format: text。
        val conf = """
            [Remote Rule]
            https://example.com/rules/Example.LSR,policy=DIRECT,tag=LsrRule
            https://example.com/rules/cn.list?token=example,policy=DIRECT,tag=ListRule
            https://example.com/rules/ads.snippet,policy=DIRECT,tag=SnippetRule
            https://example.com/rules/plain.txt,policy=DIRECT,tag=TxtRule
            https://example.com/rules/classical.yaml,policy=DIRECT,tag=YamlRule
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        assertEquals(5, res.report.convertedRuleProviders)
        val rps = section(res.yaml, "rule-providers")
        assertEquals(5, occurrences(rps, "behavior: classical"))
        assertEquals(4, occurrences(rps, "format: text"))

        val lsrBlock = rps.substringAfter("\"LsrRule\":").substringBefore("\"ListRule\":")
        assertTrue(lsrBlock.contains("behavior: classical\n    format: text"))
        val listBlock = rps.substringAfter("\"ListRule\":").substringBefore("\"SnippetRule\":")
        assertTrue(listBlock.contains("behavior: classical\n    format: text"))
        assertTrue(listBlock.contains("url: \"https://example.com/rules/cn.list?token=example\""))
        val snippetBlock = rps.substringAfter("\"SnippetRule\":").substringBefore("\"TxtRule\":")
        assertTrue(snippetBlock.contains("format: text"))
        val txtBlock = rps.substringAfter("\"TxtRule\":").substringBefore("\"YamlRule\":")
        assertTrue(txtBlock.contains("format: text"))
        val yamlBlock = rps.substringAfter("\"YamlRule\":")
        assertTrue(yamlBlock.contains("behavior: classical"))
        assertFalse(yamlBlock.contains("format:"))
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
    }

    @Test
    fun surgeShadowsocksEncryptMethodParamIsConverted() {
        // SS-119：Surge 风格 ss 节点用 encrypt-method=/password= 命名参数，
        // 不应再报「缺少加密方式」被跳过；原有 Loon 位置参数写法与 method=/cipher= 保持兼容，
        // 且位置参数优先于命名参数。
        val conf = """
            [Proxy]
            SurgeSS = ss, surge.example.com, 8388, encrypt-method=aes-128-gcm, password=example-pass
            LoonSS = Shadowsocks, loon.example.com, 443, chacha20-ietf-poly1305, "example-pass", encrypt-method=aes-256-gcm
            MethodSS = ss, method.example.com, 8388, method=aes-256-gcm, password=example-pass
            CipherSS = ss, cipher.example.com, 8388, cipher=aes-192-gcm, password=example-pass
            [Proxy Group]
            PROXY = select, SurgeSS, LoonSS, MethodSS, CipherSS
            [Rule]
            FINAL,PROXY
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        assertEquals(4, res.report.convertedProxies)
        assertFalse(res.report.warnings.any { it.contains("缺少加密方式") })
        val proxies = section(res.yaml, "proxies")
        val surge = proxies.substringAfter("\"SurgeSS\"").substringBefore("\"LoonSS\"")
        assertTrue(surge.contains("type: ss"))
        assertTrue(surge.contains("server: \"surge.example.com\""))
        assertTrue(surge.contains("port: 8388"))
        assertTrue(surge.contains("cipher: \"aes-128-gcm\""))
        assertTrue(surge.contains("password: \"example-pass\""))
        // 位置参数优先：LoonSS 的位置 cipher 不被 encrypt-method= 覆盖
        val loon = proxies.substringAfter("\"LoonSS\"").substringBefore("\"MethodSS\"")
        assertTrue(loon.contains("cipher: \"chacha20-ietf-poly1305\""))
        assertFalse(loon.contains("aes-256-gcm"))
        val method = proxies.substringAfter("\"MethodSS\"").substringBefore("\"CipherSS\"")
        assertTrue(method.contains("cipher: \"aes-256-gcm\""))
        val cipher = proxies.substringAfter("\"CipherSS\"")
        assertTrue(cipher.contains("cipher: \"aes-192-gcm\""))
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
    }

    @Test
    fun remoteFilterInlinesIntoAutoGroupAndOmittedProviderDefaultsToAllEnabled() {
        // CONV-167：省略订阅名 = 作用于全部 enabled [Remote Proxy]；自动组引用筛选时内联
        // use + filter 并保留原类型；多筛选正则并联；NodeSelect 不加 filter；
        // 仅被规则直接引用的筛选才兜底保留 select 组并告警。
        val conf = """
            [Remote Proxy]
            SubsA = https://a.example.com/clash.yaml
            SubsB = https://b.example.com/clash.yaml
            DisabledSub = https://off.example.com/clash.yaml, enabled=false
            [Remote Filter]
            HKFilter = NameKeyword, FilterKey = HK
            JPFilter = NameKeyword, SubsA, FilterKey = JP
            AllNodes = NodeSelect
            RuleOnly = NameKeyword, FilterKey = SG
            [Proxy Group]
            Auto = url-test, HKFilter, JPFilter, interval=300
            Manual = select, AllNodes
            [Rule]
            DOMAIN-SUFFIX,example.com,RuleOnly
            FINAL,Auto
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        assertEquals(4, res.report.convertedFilters)
        assertEquals(2, res.report.convertedProviders)
        assertTrue(LoonConfConverter.sanityCheck(res.yaml).isEmpty())
        val groups = section(res.yaml, "proxy-groups")

        // Auto：保留 url-test，use 挂全部 enabled 订阅，多筛选正则 (?:re1)|(?:re2) 并联
        val autoBlock = groups.substringAfter("- name: \"Auto\"").substringBefore("- name:")
        assertTrue(autoBlock.contains("type: url-test"))
        assertTrue(autoBlock.contains("use: [\"SubsA\", \"SubsB\"]"))
        assertTrue(autoBlock.contains("filter: '(?:(?i)HK)|(?:(?i)JP)'"))
        assertFalse(autoBlock.contains("proxies:"))
        assertFalse(autoBlock.contains("\"HKFilter\""))
        assertFalse(autoBlock.contains("\"JPFilter\""))

        // Manual：NodeSelect 省略订阅名 → use 全部 enabled 订阅且不加 filter
        val manualBlock = groups.substringAfter("- name: \"Manual\"").substringBefore("- name:")
        assertTrue(manualBlock.contains("type: select"))
        assertTrue(manualBlock.contains("use: [\"SubsA\", \"SubsB\"]"))
        assertFalse(manualBlock.contains("filter:"))
        assertFalse(groups.contains("- name: \"HKFilter\""))
        assertFalse(groups.contains("- name: \"JPFilter\""))
        assertFalse(groups.contains("- name: \"AllNodes\""))
        assertFalse(groups.contains("DisabledSub"))

        // RuleOnly 被规则直接引用 → 兜底保留 select 组 + 告警，规则指向不变
        val ruleOnlyBlock = groups.substringAfter("- name: \"RuleOnly\"").substringBefore("- name:")
        assertTrue(ruleOnlyBlock.contains("type: select"))
        assertTrue(ruleOnlyBlock.contains("use: [\"SubsA\", \"SubsB\"]"))
        assertTrue(ruleOnlyBlock.contains("filter: '(?i)SG'"))
        assertTrue(res.report.warnings.any { it.contains("筛选「RuleOnly」被规则直接引用") })
        assertFalse(res.report.warnings.any { it.contains("暂无可用订阅") })
        val rules = section(res.yaml, "rules")
        assertTrue(rules.contains("\"DOMAIN-SUFFIX,example.com,RuleOnly\""))
        assertTrue(rules.trimEnd().endsWith("\"MATCH,Auto\""))
    }

    @Test
    fun ikeleeEightTemplatesHaveNoFakeFilterGroupsOrAutoGroupNesting() {
        // CONV-167 验收：8 份 ikelee 模板转换后无假 select 筛选组，
        // url-test/fallback/load-balance 自动组不再单成员指向 select 假组。
        val fixtures = listOf(
            "ikelee-advanced.lcf", "ikelee-auto.lcf", "ikelee-beginner.lcf", "ikelee-debug.lcf",
            "ikelee-default-minimal.lcf", "ikelee-manual-select.lcf", "ikelee-return-to-china.lcf",
            "ikelee-tvos.lcf",
        )
        for (name in fixtures) {
            val raw = fixture(name)
            // 从夹具 [Remote Filter] 段提取筛选名
            val filterNames = ArrayList<String>()
            var inFilter = false
            for (line in raw.lineSequence()) {
                val t = line.trim()
                if (t.startsWith("[") && t.endsWith("]")) {
                    inFilter = t.equals("[Remote Filter]", ignoreCase = true)
                    continue
                }
                if (inFilter && t.isNotEmpty() && !t.startsWith("#") && t.contains('=')) {
                    filterNames.add(t.substringBefore('=').trim())
                }
            }
            val res = LoonConfConverter.convert(raw, name)
            assertTrue("$name sanity", LoonConfConverter.sanityCheck(res.yaml).isEmpty())
            val groups = section(res.yaml, "proxy-groups")
            val groupNames = Regex("- name: \"([^\"]+)\"").findAll(groups).map { it.groupValues[1] }.toList()
            for (filterName in filterNames) {
                assertFalse("$name 不应有假筛选组 $filterName", filterName in groupNames)
            }
            // 自动组块内不得出现指向筛选名的 proxies 成员
            val blocks = groups.split("\n  - name: ").drop(1)
            for (block in blocks) {
                val isAuto = block.contains("type: url-test") || block.contains("type: fallback") ||
                    block.contains("type: load-balance")
                if (!isAuto) continue
                for (filterName in filterNames) {
                    assertFalse(
                        "$name 自动组不应指向筛选组 $filterName",
                        block.contains("proxies: [\"$filterName\"]"),
                    )
                }
            }
        }
    }

    @Test
    fun groupParamsFidelityIconHiddenIncludeAllProxiesWarningsAndStunOrder() {
        // CONV-168：img-url→icon、hidden=true→hidden、include-all-proxies 原生映射；
        // 未映射/未知组参数与 FINAL 附加选项均告警；disable-stun REJECT 排在远程规则集之前。
        val conf = """
            [General]
            disable-stun = true
            [Proxy]
            A = Shadowsocks, a.example.com, 443, aes-128-gcm, "example-pass"
            [Proxy Group]
            PROXY = select, A, DIRECT, img-url=https://example.com/icon.png, hidden=true, img-bg-color=#112233, no-alert=true, custom-flag=1
            All = select, include-all-proxies=true, policy-regex-filter=^A, unknown-early=1
            Early = select, A, mystery-param=1
            Scene = ssid, default=PROXY, cellular=DIRECT, img-url=https://example.com/ssid.png, hidden=true, tag=scene
            [Remote Rule]
            https://example.com/rules/ads.list,policy=REJECT,tag=Ads,enabled=true
            [Rule]
            DOMAIN-SUFFIX,example.com,PROXY
            FINAL,PROXY,dns-failed
        """.trimIndent()
        val res = LoonConfConverter.convert(conf)
        val yaml = res.yaml
        val groups = section(yaml, "proxy-groups")
        val proxyBlock = groups.substringAfter("- name: \"PROXY\"").substringBefore("- name: \"All\"")
        assertTrue(proxyBlock.contains("icon: \"https://example.com/icon.png\""))
        assertTrue(proxyBlock.contains("hidden: true"))
        assertFalse(yaml.contains("img-url"))
        assertFalse(yaml.contains("#112233"))
        val allBlock = groups.substringAfter("- name: \"All\"").substringBefore("- name: \"Early\"")
        assertTrue(allBlock.contains("include-all-proxies: true"))
        assertFalse(yaml.contains("include-all: true"))
        val sceneBlock = groups.substringAfter("- name: \"Scene\"")
        assertTrue(sceneBlock.contains("icon: \"https://example.com/ssid.png\""))
        assertTrue(sceneBlock.contains("hidden: true"))
        val w = res.report.warnings.joinToString("\n")
        // 未映射键（img-bg-color/no-alert/tag）与未知键（custom-flag/unknown-early/mystery-param）均告警
        for (key in listOf("img-bg-color", "no-alert", "tag", "custom-flag", "unknown-early", "mystery-param")) {
            assertTrue("缺少组参数告警：$key", w.contains(key))
        }
        assertTrue(w.contains("FINAL") && w.contains("dns-failed"))
        // disable-stun 系统规则在远程规则集之前、MATCH 仍兜底
        val rules = section(yaml, "rules")
        val stunIdx = rules.indexOf("AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT")
        val ruleSetIdx = rules.indexOf("RULE-SET,Ads,REJECT")
        assertTrue(stunIdx >= 0 && ruleSetIdx >= 0 && stunIdx < ruleSetIdx)
        assertTrue(rules.trimEnd().endsWith("  - \"MATCH,PROXY\""))
        assertTrue(LoonConfConverter.sanityCheck(yaml).isEmpty())
    }

}
