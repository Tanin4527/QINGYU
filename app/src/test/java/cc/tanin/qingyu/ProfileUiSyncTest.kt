package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.ProfileUiSync
import cc.tanin.qingyu.core.engine.SubscriptionMerger
import cc.tanin.qingyu.core.loon.DefaultTemplate
import cc.tanin.qingyu.core.loon.LoonConfConverter
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.SubItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.1 激活配置 → 界面同步（ProfileUiSync）单元测试：
 * - 真实 Clash / Mihomo YAML（类似 Kitty 订阅）：块风格 + 流风格 `proxy-groups` + 各类 `rules`；
 * - Loon 转换后的 YAML（类似 iKeLee.lcf）：20 个策略组（含 `use:` / `filter:` / `strategy:`）+ 22 条规则 + `MATCH`；
 * - 顶层流式列表、YAML 引号 / 转义 / 行内注释；空配置与内置默认模板。
 */
class ProfileUiSyncTest {

    // ============================================================ 真实 Clash YAML（Kitty 风格）

    private val clashKittyYaml = """
        mixed-port: 7890
        allow-lan: false
        mode: rule
        log-level: info
        external-controller: 127.0.0.1:9090

        proxies:
          - {name: "🇭🇰 香港 01 | IEPL", type: vless, server: hk.example.com, port: 443, uuid: 11111111-2222-3333-4444-555555555555, tls: true}
          - {name: "🇯🇵 日本 01 | BGP", type: trojan, server: jp.example.com, port: 443, password: "pw"}
          - name: "🇸🇬 新加坡 01"
            type: ss
            server: sg.example.com
            port: 8388
            cipher: aes-256-gcm
            password: "pass"

        proxy-groups:
          - name: "🚀 节点选择"
            type: select
            proxies:
              - "♻️ 自动选择"
              - "⚡ 手动选择"
              - "🇭🇰 香港 01 | IEPL"
              - DIRECT
          - name: "⚡ 手动选择"
            type: select
            proxies:
              - "🇭🇰 香港 01 | IEPL"
              - "🇯🇵 日本 01 | BGP"
              - "🇸🇬 新加坡 01"
            # 这一行是注释：proxies: [不存在的项]
          - name: "♻️ 自动选择"
            type: url-test
            proxies: ["🇭🇰 香港 01 | IEPL", '🇯🇵 日本 01 | BGP', "🇸🇬 新加坡 01"]
            url: 'http://www.gstatic.com/generate_204'
            interval: 300
            tolerance: 50
          - {name: "🎬 流媒体", type: select, proxies: ["🚀 节点选择", "⚡ 手动选择", DIRECT]}
          - {name: "⚖️ 负载均衡", type: load-balance, proxies: ["🇭🇰 香港 01 | IEPL", "🇯🇵 日本 01 | BGP"], url: "http://www.gstatic.com/generate_204", interval: 180, strategy: consistent-hashing}
          - name: "🔁 故障转移"
            type: fallback
            proxies:
              - "🚀 节点选择"
              - "DIRECT"
            url: http://cp.cloudflare.com/generate_204
            interval: 120
          - name: "🤖 AI 服务"
            type: select
            proxies:
              - "🚀 节点选择"
              - "🇯🇵 日本 01 | BGP"
              - DIRECT

        rules:
          - DOMAIN-SUFFIX,openai.com,🤖 AI 服务
          - 'DOMAIN-SUFFIX,anthropic.com,🤖 AI 服务'
          - "DOMAIN-KEYWORD,doubleclick,REJECT"
          - IP-CIDR,192.168.0.0/16,DIRECT,no-resolve
          - 'IP-CIDR6,2001:db8::/32,DIRECT,no-resolve'
          - GEOIP,CN,DIRECT
          - DOMAIN-SUFFIX,netflix.com,🎬 流媒体
          - PROCESS-NAME,com.tencent.mm,DIRECT
          - MATCH,🚀 节点选择
    """.trimIndent()

    @Test
    fun clashKittyYamlBlockAndFlowGroupsAndRulesSync() {
        val synced = ProfileUiSync.parse(clashKittyYaml)

        assertEquals(7, synced.groupCount)
        assertEquals(9, synced.ruleCount)
        assertEquals(synced.groups.size, synced.groupCount)
        assertEquals(synced.rules.size, synced.ruleCount)

        // 策略组顺序 / 名称 / 类型 / 成员
        assertEquals(
            listOf("🚀 节点选择", "⚡ 手动选择", "♻️ 自动选择", "🎬 流媒体", "⚖️ 负载均衡", "🔁 故障转移", "🤖 AI 服务"),
            synced.groups.map { it.name },
        )
        // 同步出的策略组 id 就是真实组名（与 mihomo PUT /proxies/{name} 一致）
        assertEquals(synced.groups.map { it.name }, synced.groups.map { it.id })

        val main = synced.groups[0]
        assertEquals("select", main.type)
        assertEquals(listOf("♻️ 自动选择", "⚡ 手动选择", "🇭🇰 香港 01 | IEPL", "DIRECT"), main.items)

        val manual = synced.groups[1]
        assertEquals("select", manual.type)
        assertEquals(listOf("🇭🇰 香港 01 | IEPL", "🇯🇵 日本 01 | BGP", "🇸🇬 新加坡 01"), manual.items)

        val auto = synced.groups[2]
        assertEquals("url-test", auto.type)
        assertEquals(listOf("🇭🇰 香港 01 | IEPL", "🇯🇵 日本 01 | BGP", "🇸🇬 新加坡 01"), auto.items)
        assertEquals("http://www.gstatic.com/generate_204", auto.url)
        assertEquals(300, auto.interval)
        assertEquals(50, auto.tolerance)

        val media = synced.groups[3]
        assertEquals("select", media.type)
        assertEquals(listOf("🚀 节点选择", "⚡ 手动选择", "DIRECT"), media.items)

        val lb = synced.groups[4]
        assertEquals("load-balance", lb.type)
        assertEquals(listOf("🇭🇰 香港 01 | IEPL", "🇯🇵 日本 01 | BGP"), lb.items)
        assertEquals("consistent-hashing", lb.algorithm)
        assertEquals(180, lb.interval)

        val fb = synced.groups[5]
        assertEquals("fallback", fb.type)
        assertEquals(listOf("🚀 节点选择", "DIRECT"), fb.items)
        assertEquals("http://cp.cloudflare.com/generate_204", fb.url)
        assertEquals(120, fb.interval)

        val ai = synced.groups[6]
        assertEquals("select", ai.type)
        assertEquals(listOf("🚀 节点选择", "🇯🇵 日本 01 | BGP", "DIRECT"), ai.items)
        assertEquals("", ai.filter)

        // 规则：类型 / 内容 / 策略 / no-resolve / 友好名称
        val rules = synced.rules
        assertEquals(9, rules.map { it.id }.distinct().size)
        assertTrue(rules.all { it.on })

        assertEquals("DOMAIN-SUFFIX", rules[0].matchType)
        assertEquals("openai.com", rules[0].pattern)
        assertEquals("proxy", rules[0].action)
        assertEquals("🤖 AI 服务", rules[0].target)
        assertEquals("openai.com", rules[0].name)
        assertFalse(rules[0].noResolve)

        assertEquals("DOMAIN-SUFFIX", rules[1].matchType)
        assertEquals("anthropic.com", rules[1].pattern)
        assertEquals("🤖 AI 服务", rules[1].target)

        assertEquals("DOMAIN-KEYWORD", rules[2].matchType)
        assertEquals("doubleclick", rules[2].pattern)
        assertEquals("reject", rules[2].action)
        assertEquals("REJECT", rules[2].target)

        assertEquals("IP-CIDR", rules[3].matchType)
        assertEquals("192.168.0.0/16", rules[3].pattern)
        assertEquals("direct", rules[3].action)
        assertEquals("direct", rules[3].target)
        assertTrue(rules[3].noResolve)

        assertEquals("IP-CIDR6", rules[4].matchType)
        assertEquals("2001:db8::/32", rules[4].pattern)
        assertEquals("direct", rules[4].action)
        assertTrue(rules[4].noResolve)

        assertEquals("GEOIP", rules[5].matchType)
        assertEquals("CN", rules[5].pattern)
        assertEquals("direct", rules[5].action)

        assertEquals("DOMAIN-SUFFIX", rules[6].matchType)
        assertEquals("netflix.com", rules[6].pattern)
        assertEquals("proxy", rules[6].action)
        assertEquals("🎬 流媒体", rules[6].target)

        assertEquals("PROCESS-NAME", rules[7].matchType)
        assertEquals("com.tencent.mm", rules[7].pattern)
        assertEquals("direct", rules[7].action)

        // 兜底 MATCH,DIRECT / MATCH,policy → 规范类型 FINAL
        val finalRule = rules.last()
        assertEquals("FINAL", finalRule.matchType)
        assertEquals("", finalRule.pattern)
        assertEquals("proxy", finalRule.action)
        assertEquals("🚀 节点选择", finalRule.target)
        assertEquals("Final 兜底", finalRule.name)
    }

    // ============================================================ Loon 转换 YAML（iKeLee.lcf 风格：20 组 + 22 条规则）

    private val loonConvertedIkeLeeYaml = """
        # 轻羽 v0.3.1 · Loon .conf → mihomo 自动转换
        mode: rule
        log-level: info
        allow-lan: false
        ipv6: false

        dns:
          enable: true
          enhanced-mode: fake-ip

        proxy-providers:
          "iKeLee":
            type: http
            url: "https://sub.example.com/ikelee"
            path: ./providers/ikelee.yaml
            interval: 86400
          "Airport-A":
            type: http
            url: "https://sub.example.com/a"
            path: ./providers/a.yaml
            interval: 86400
          "Airport-B":
            type: http
            url: "https://sub.example.com/b"
            path: ./providers/b.yaml
            interval: 86400

        proxies:
          - name: "自建-香港"
            type: ss
            server: hk.example.com
            port: 8388
            cipher: aes-128-gcm
            password: "pw"
          - name: "自建-日本"
            type: vmess
            server: jp.example.com
            port: 443
            uuid: 11111111-2222-3333-4444-555555555555
            alterId: 0
            cipher: auto

        proxy-groups:
          - name: "🇭🇰 香港节点"
            type: select
            use: ["iKeLee"]
            filter: '(?i)(HK|Hong Kong|香港)'
          - name: "🇹🇼 台湾节点"
            type: select
            use: ["iKeLee"]
            filter: '(?i)(TW|Taiwan|台湾)'
          - name: "🇯🇵 日本节点"
            type: select
            use: ["iKeLee"]
            filter: '(?i)(JP|Japan|日本)'
          - name: "🇸🇬 新加坡节点"
            type: select
            use: ["iKeLee"]
            filter: '(?i)(SG|Singapore|新加坡)'
          - name: "🇺🇸 美国节点"
            type: select
            use: ["iKeLee"]
            filter: '(?i)(US|United States|美国)'
          - name: "🇰🇷 韩国节点"
            type: select
            use: ["iKeLee"]
            filter: '(?i)(KR|Korea|韩国)'
          - name: "🌍 其他地区"
            type: select
            use: ["iKeLee"]
            filter: '(?i)^(?!.*(HK|TW|JP|SG|US|KR)).*$'
          - name: "🎬 流媒体解锁"
            type: select
            use: ["Airport-A", "Airport-B"]
            filter: '(?i)(Netflix|Disney|HBO|YouTube)'
          - name: "🤖 AI 解锁"
            type: select
            use: ["Airport-A"]
            filter: '(?i)(ChatGPT|OpenAI|Claude|Gemini)'
          - name: "🚀 默认代理"
            type: select
            proxies: ["♻️ 自动选择", "🇭🇰 香港节点", "🇹🇼 台湾节点", "🇯🇵 日本节点", "🇸🇬 新加坡节点", "🇺🇸 美国节点", "🇰🇷 韩国节点", "🌍 其他地区", "DIRECT"]
          - name: "♻️ 自动选择"
            type: url-test
            proxies: ["🇭🇰 香港节点", "🇹🇼 台湾节点", "🇯🇵 日本节点", "🇸🇬 新加坡节点", "🇺🇸 美国节点", "🇰🇷 韩国节点"]
            url: "http://www.gstatic.com/generate_204"
            interval: 300
            tolerance: 50
          - name: "🔯 故障转移"
            type: fallback
            proxies: ["🇭🇰 香港节点", "🇯🇵 日本节点", "🇸🇬 新加坡节点", "🇺🇸 美国节点"]
            url: "http://www.gstatic.com/generate_204"
            interval: 300
          - name: "⚖️ 负载均衡"
            type: load-balance
            proxies: ["🇭🇰 香港节点", "🇯🇵 日本节点", "🇸🇬 新加坡节点", "🇺🇸 美国节点"]
            url: "http://www.gstatic.com/generate_204"
            interval: 300
            strategy: consistent-hashing
          - name: "📱 电报消息"
            type: select
            proxies: ["🚀 默认代理", "🇸🇬 新加坡节点", "🇺🇸 美国节点", "DIRECT"]
          - name: "🎥 YouTube"
            type: select
            proxies: ["🎬 流媒体解锁", "🚀 默认代理", "🇭🇰 香港节点", "DIRECT"]
          - name: "🎬 Netflix"
            type: select
            proxies: ["🎬 流媒体解锁", "🚀 默认代理", "🇺🇸 美国节点", "DIRECT"]
          - name: "🎵 Spotify"
            type: select
            proxies: ["🚀 默认代理", "🌍 其他地区", "DIRECT"]
          - name: "🍎 苹果服务"
            type: select
            proxies: ["DIRECT", "🚀 默认代理"]
          - name: "🐟 漏网之鱼"
            type: select
            proxies: ["🚀 默认代理", "♻️ 自动选择", "DIRECT"]
          - name: "🛑 广告拦截"
            type: select
            proxies: ["REJECT", "DIRECT"]

        rules:
          - "DOMAIN-SUFFIX,local,DIRECT"
          - "IP-CIDR,192.168.0.0/16,DIRECT,no-resolve"
          - "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve"
          - "IP-CIDR,172.16.0.0/12,DIRECT,no-resolve"
          - "RULE-SET,iKeLee-Ads,🛑 广告拦截"
          - "DOMAIN-SUFFIX,google.com,🚀 默认代理"
          - "DOMAIN-SUFFIX,github.com,🚀 默认代理"
          - "DOMAIN-SUFFIX,openai.com,🤖 AI 解锁"
          - "DOMAIN-SUFFIX,claude.ai,🤖 AI 解锁"
          - "DOMAIN-SUFFIX,gemini.google.com,🤖 AI 解锁"
          - "DOMAIN-SUFFIX,youtube.com,🎥 YouTube"
          - "DOMAIN-SUFFIX,googlevideo.com,🎥 YouTube"
          - "DOMAIN-SUFFIX,netflix.com,🎬 Netflix"
          - "DOMAIN-SUFFIX,nflxvideo.net,🎬 Netflix"
          - "DOMAIN-SUFFIX,spotify.com,🎵 Spotify"
          - "DOMAIN-SUFFIX,telegram.org,📱 电报消息"
          - "DOMAIN-SUFFIX,t.me,📱 电报消息"
          - "DOMAIN-SUFFIX,apple.com,🍎 苹果服务"
          - "DOMAIN-SUFFIX,icloud.com,🍎 苹果服务"
          - "GEOIP,CN,DIRECT"
          - "IP-CIDR,1.1.1.1/32,🚀 默认代理"
          - "MATCH,🐟 漏网之鱼"
    """.trimIndent()

    @Test
    fun loonConvertedIkeLeeYamlWithUseAndFilterGroupsSync() {
        val synced = ProfileUiSync.parse(loonConvertedIkeLeeYaml)

        assertEquals(20, synced.groupCount)
        assertEquals(22, synced.ruleCount)
        assertEquals(20, synced.groups.size)
        assertEquals(22, synced.rules.size)

        // 前 9 个是 [Remote Filter] 生成的 use + filter 策略组（成员 = proxy-providers 名称，界面不为空组）
        val hk = synced.groups[0]
        assertEquals("🇭🇰 香港节点", hk.name)
        assertEquals("select", hk.type)
        assertEquals(listOf("iKeLee"), hk.items)
        assertEquals("(?i)(HK|Hong Kong|香港)", hk.filter)

        val others = synced.groups[6]
        assertEquals("🌍 其他地区", others.name)
        assertEquals(listOf("iKeLee"), others.items)
        assertEquals("(?i)^(?!.*(HK|TW|JP|SG|US|KR)).*$", others.filter)

        val unlock = synced.groups[7]
        assertEquals("🎬 流媒体解锁", unlock.name)
        assertEquals(listOf("Airport-A", "Airport-B"), unlock.items)
        assertEquals("(?i)(Netflix|Disney|HBO|YouTube)", unlock.filter)

        val aiUnlock = synced.groups[8]
        assertEquals("🤖 AI 解锁", aiUnlock.name)
        assertEquals(listOf("Airport-A"), aiUnlock.items)

        // 后 11 个是 [Proxy Group]
        val main = synced.groups[9]
        assertEquals("🚀 默认代理", main.name)
        assertEquals("select", main.type)
        assertEquals(
            listOf("♻️ 自动选择", "🇭🇰 香港节点", "🇹🇼 台湾节点", "🇯🇵 日本节点", "🇸🇬 新加坡节点", "🇺🇸 美国节点", "🇰🇷 韩国节点", "🌍 其他地区", "DIRECT"),
            main.items,
        )

        val auto = synced.groups[10]
        assertEquals("♻️ 自动选择", auto.name)
        assertEquals("url-test", auto.type)
        assertEquals(6, auto.items.size)
        assertEquals("http://www.gstatic.com/generate_204", auto.url)
        assertEquals(300, auto.interval)
        assertEquals(50, auto.tolerance)

        val fallback = synced.groups[11]
        assertEquals("🔯 故障转移", fallback.name)
        assertEquals("fallback", fallback.type)
        assertEquals(listOf("🇭🇰 香港节点", "🇯🇵 日本节点", "🇸🇬 新加坡节点", "🇺🇸 美国节点"), fallback.items)

        val lb = synced.groups[12]
        assertEquals("⚖️ 负载均衡", lb.name)
        assertEquals("load-balance", lb.type)
        assertEquals("consistent-hashing", lb.algorithm)
        assertEquals(300, lb.interval)

        val telegram = synced.groups[13]
        assertEquals("📱 电报消息", telegram.name)
        assertEquals("select", telegram.type)
        assertEquals(listOf("🚀 默认代理", "🇸🇬 新加坡节点", "🇺🇸 美国节点", "DIRECT"), telegram.items)

        // 组里可以直接引用其他策略组 / 节点真实名称
        val missed = synced.groups[18]
        assertEquals("🐟 漏网之鱼", missed.name)
        assertEquals("select", missed.type)
        assertEquals(listOf("🚀 默认代理", "♻️ 自动选择", "DIRECT"), missed.items)

        val names = synced.groups.map { it.name }
        assertEquals("🛑 广告拦截", names.last())
        assertEquals(listOf("REJECT", "DIRECT"), synced.groups.last().items)
        assertTrue(names.containsAll(listOf("🇭🇰 香港节点", "🎬 流媒体解锁", "🤖 AI 解锁", "🚀 默认代理", "♻️ 自动选择", "🔯 故障转移", "⚖️ 负载均衡", "📱 电报消息", "🎥 YouTube", "🎬 Netflix", "🎵 Spotify", "🍎 苹果服务", "🐟 漏网之鱼", "🛑 广告拦截")))
        assertEquals(20, names.distinct().size)
        assertEquals(names, synced.groups.map { it.id })

        // 规则
        val rules = synced.rules
        assertEquals(22, rules.map { it.id }.distinct().size)
        assertEquals("DOMAIN-SUFFIX", rules[0].matchType)
        assertEquals("local", rules[0].pattern)
        assertEquals("direct", rules[0].action)

        assertEquals("IP-CIDR", rules[3].matchType)
        assertEquals("172.16.0.0/12", rules[3].pattern)
        assertEquals("direct", rules[3].action)
        assertTrue(rules[3].noResolve)

        assertEquals("RULE-SET", rules[4].matchType)
        assertEquals("iKeLee-Ads", rules[4].pattern)
        assertEquals("proxy", rules[4].action)
        assertEquals("🛑 广告拦截", rules[4].target)
        assertEquals("规则集 iKeLee-Ads", rules[4].name)

        assertEquals("DOMAIN-SUFFIX", rules[7].matchType)
        assertEquals("openai.com", rules[7].pattern)
        assertEquals("🤖 AI 解锁", rules[7].target)

        assertEquals("GEOIP", rules[19].matchType)
        assertEquals("CN", rules[19].pattern)
        assertEquals("direct", rules[19].action)

        assertEquals("IP-CIDR", rules[20].matchType)
        assertEquals("1.1.1.1/32", rules[20].pattern)
        assertEquals("🚀 默认代理", rules[20].target)

        val finalRule = rules.last()
        assertEquals("FINAL", finalRule.matchType)
        assertEquals("", finalRule.pattern)
        assertEquals("🐟 漏网之鱼", finalRule.target)
        assertEquals("proxy", finalRule.action)
        assertEquals("Final 兜底", finalRule.name)
    }

    // ============================================================ 流式顶层列表 + 引号 / 转义 / 行内注释

    @Test
    fun flowTopLevelListsQuotesEscapesAndCommentsAreHandled() {
        val yaml = """
            proxy-groups: [
              {name: "A \"主\" 选择 #1", type: select, proxies: ["B, 副", 'C ''单''', DIRECT]}, # 同行注释
              {name: 'B, 副', type: relay, proxies: ["C '单'", "DIRECT"]}
            ]
            rules: ["DOMAIN-SUFFIX,a.com,A \"主\" 选择 #1", 'MATCH,DIRECT'] # 兜底
        """.trimIndent()

        val synced = ProfileUiSync.parse(yaml)
        assertEquals(2, synced.groupCount)
        assertEquals(2, synced.ruleCount)

        val first = synced.groups[0]
        assertEquals("A \"主\" 选择 #1", first.name)
        assertEquals(first.name, first.id)
        assertEquals("select", first.type)
        assertEquals(listOf("B, 副", "C '单'", "DIRECT"), first.items)

        val second = synced.groups[1]
        assertEquals("B, 副", second.name)
        assertEquals("relay", second.type)
        assertEquals(listOf("C '单'", "DIRECT"), second.items)

        assertEquals("DOMAIN-SUFFIX", synced.rules[0].matchType)
        assertEquals("a.com", synced.rules[0].pattern)
        assertEquals("A \"主\" 选择 #1", synced.rules[0].target)
        assertEquals("proxy", synced.rules[0].action)

        assertEquals("FINAL", synced.rules[1].matchType)
        assertEquals("direct", synced.rules[1].action)
        assertEquals("direct", synced.rules[1].target)
    }

    // ============================================================ 空配置 / 无关文本 / 内置默认模板

    @Test
    fun emptyOrUnrelatedYamlReturnsEmptySync() {
        val empty = ProfileUiSync.parse("")
        assertEquals(0, empty.groupCount)
        assertEquals(0, empty.ruleCount)
        assertTrue(empty.groups.isEmpty())
        assertTrue(empty.rules.isEmpty())

        val unrelated = ProfileUiSync.parse("foo: bar\nproxies: []\n")
        assertEquals(0, unrelated.groupCount)
        assertEquals(0, unrelated.ruleCount)

        val emptyLists = ProfileUiSync.parse("proxy-groups: []\nrules: []\n")
        assertEquals(0, emptyLists.groupCount)
        assertEquals(0, emptyLists.ruleCount)
    }

    @Test
    fun defaultTemplateSyncsAllGroupsAndRules() {
        val synced = ProfileUiSync.parse(DefaultTemplate.YAML)
        assertEquals(8, synced.groupCount)
        assertEquals(36, synced.ruleCount)
        assertEquals(
            listOf("全球代理", "自动选择", "故障转移", "流媒体", "AI 服务", "苹果服务", "广告拦截", "漏网之鱼"),
            synced.groups.map { it.name },
        )
        val auto = synced.groups[1]
        assertEquals("url-test", auto.type)
        assertEquals(listOf("DIRECT"), auto.items)
        assertEquals(300, auto.interval)
        assertEquals(50, auto.tolerance)

        val finalRule = synced.rules.last()
        assertEquals("FINAL", finalRule.matchType)
        assertEquals("漏网之鱼", finalRule.target)
        assertEquals("proxy", finalRule.action)

        val privateIp = synced.rules.first { it.pattern == "10.0.0.0/8" }
        assertEquals("IP-CIDR", privateIp.matchType)
        assertEquals("direct", privateIp.action)
        assertTrue(privateIp.noResolve)
    }

    // ============================================================ 真实 Loon .conf → 转换器输出 → 界面同步 端到端

    @Test
    fun convertedRealisticLoonConfSyncsGroupsAndRules() {
        val loon = listOf(
            "[General]",
            "dns-server = 119.29.29.29, 223.5.5.5",
            "proxy-test-url = http://www.gstatic.com/generate_204",
            "",
            "[Proxy]",
            "HK#1 = Shadowsocks, hk.example.com, 443, aes-128-gcm, \"example-pass\"",
            "Alias:节点 #1 = Trojan, alias.example.com, 443, \"example-pass\", sni=alias.example.com",
            "",
            "[Remote Proxy]",
            "Subs = https://sub.example.com/clash.yaml",
            "",
            "[Remote Filter]",
            "HK = NameRegex,Subs,FilterKey = *HK",
            "AI = NameRegex,Subs,FilterKey = \"(?i)(OpenAI|ChatGPT)\"",
            "",
            "[Proxy Group]",
            "PROXY = select, Auto, Fallback, LoadBalance, HK, AI, HK#1, Alias:节点 #1, DIRECT",
            "Auto = url-test, HK#1, Subs, url=http://www.gstatic.com/generate_204, interval=300, tolerance=50",
            "Fallback = fallback, HK#1, DIRECT, interval=300, max-timeout=3000",
            "LoadBalance = load-balance, HK#1, DIRECT, algorithm=pcc, max-timeout=3000",
            "",
            "[Rule]",
            "DOMAIN-SUFFIX,example.com,PROXY",
            "AND,((PROTOCOL,UDP),(DEST-PORT,443)),REJECT",
            "IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
            "FINAL,PROXY",
        ).joinToString("\n")

        val converted = LoonConfConverter.convert(loon, "round-trip.conf")
        val report = converted.report
        assertEquals(2, report.convertedFilters)
        assertEquals(4, report.convertedGroups)
        assertEquals(4, report.convertedRules)

        val synced = ProfileUiSync.parse(converted.yaml)
        // 过滤器组（2）+ [Proxy Group]（4）= 6 个策略组；规则 4 条（含兜底 MATCH）
        assertEquals(report.convertedFilters + report.convertedGroups, synced.groupCount)
        assertEquals(6, synced.groupCount)
        assertEquals(report.convertedRules, synced.ruleCount)
        assertEquals(4, synced.ruleCount)

        val hk = synced.groups.first { it.name == "HK" }
        assertEquals("select", hk.type)
        assertEquals(listOf("Subs"), hk.items)
        assertEquals("(?i)^.*HK$", hk.filter)

        val ai = synced.groups.first { it.name == "AI" }
        assertEquals(listOf("Subs"), ai.items)
        assertEquals("(?i)(OpenAI|ChatGPT)", ai.filter)

        val proxy = synced.groups.first { it.name == "PROXY" }
        assertEquals("select", proxy.type)
        assertTrue(proxy.items.contains("HK#1"))
        assertTrue(proxy.items.contains("Alias:节点 #1"))
        assertTrue(proxy.items.contains("DIRECT"))
        assertTrue(proxy.items.contains("Auto"))

        val auto = synced.groups.first { it.name == "Auto" }
        assertEquals("url-test", auto.type)
        assertEquals(listOf("HK#1", "Subs"), auto.items)
        assertEquals(300, auto.interval)
        assertEquals(50, auto.tolerance)

        val lb = synced.groups.first { it.name == "LoadBalance" }
        assertEquals("load-balance", lb.type)
        // Loon 的 algorithm=pcc → mihomo strategy: consistent-hashing，界面原样保留（strategy / algorithm → ProxyGroup.algorithm）
        assertEquals("consistent-hashing", lb.algorithm)

        val rules = synced.rules
        assertEquals("DOMAIN-SUFFIX", rules[0].matchType)
        assertEquals("example.com", rules[0].pattern)
        assertEquals("PROXY", rules[0].target)

        assertEquals("AND", rules[1].matchType)
        // 转换器把 Loon 的 PROTOCOL,UDP 规范化成 mihomo 的 NETWORK,UDP
        assertEquals("((NETWORK,UDP),(DST-PORT,443))", rules[1].pattern)
        assertEquals("reject", rules[1].action)
        assertEquals("REJECT", rules[1].target)
        assertEquals("AND 逻辑规则", rules[1].name)

        assertEquals("IP-CIDR", rules[2].matchType)
        assertEquals("direct", rules[2].action)
        assertTrue(rules[2].noResolve)

        assertEquals("FINAL", rules[3].matchType)
        assertEquals("PROXY", rules[3].target)
        assertEquals("Final 兜底", rules[3].name)
    }

    // ============================================================ v0.3.8 按真实节点展开筛选策略组

    private fun sampleNodes(): List<NodeItem> = listOf(
        NodeItem(id = "n1", name = "🇭🇰 香港 01 | IEPL", source = "sub", subId = "s1"),
        NodeItem(id = "n2", name = "HK-02 香港专线", source = "sub", subId = "s1"),
        NodeItem(id = "n3", name = "🇹🇼 台湾 01", source = "sub", subId = "s1"),
        NodeItem(id = "n4", name = "🇯🇵 日本东京 01", source = "sub", subId = "s1"),
        NodeItem(id = "n5", name = "🇸🇬 新加坡 01", source = "sub", subId = "s1"),
        NodeItem(id = "n6", name = "🇺🇸 美国洛杉矶 01", source = "sub", subId = "s1"),
        NodeItem(id = "n7", name = "🇰🇷 韩国首尔 01", source = "sub", subId = "s1"),
        NodeItem(id = "n8", name = "🇬🇧 英国伦敦 01", source = "sub", subId = "s1"),
        NodeItem(id = "n9", name = "🇭🇰 香港 02 | IPLC", source = "local"),
        NodeItem(id = "n10", name = "剩余流量：114.53 GB", source = "sub", subId = "s1"),
        NodeItem(id = "direct", name = "DIRECT 直连", source = "builtin", builtin = true, policy = "DIRECT"),
        NodeItem(id = "reject", name = "REJECT 拦截", source = "builtin", builtin = true, policy = "REJECT"),
    )

    @Test
    fun expandGroupsWithNodesMatchesFilterRegexAndSkipsFakeBuiltinNodes() {
        val parsed = ProfileUiSync.parse(loonConvertedIkeLeeYaml)
        val expanded = ProfileUiSync.expandGroupsWithNodes(parsed.groups, sampleNodes())

        val hk = expanded.first { it.name == "🇭🇰 香港节点" }
        // (?i)(HK|Hong Kong|香港)：命中两个香港订阅节点 + 手工添加的本地香港节点，不含 provider 占位名
        assertEquals(listOf("🇭🇰 香港 01 | IEPL", "HK-02 香港专线", "🇭🇰 香港 02 | IPLC"), hk.items)
        assertFalse(hk.items.contains("iKeLee"))

        val tw = expanded.first { it.name == "🇹🇼 台湾节点" }
        assertEquals(listOf("🇹🇼 台湾 01"), tw.items)

        val jp = expanded.first { it.name == "🇯🇵 日本节点" }
        assertEquals(listOf("🇯🇵 日本东京 01"), jp.items)

        val others = expanded.first { it.name == "🌍 其他地区" }
        assertTrue(others.items.contains("🇬🇧 英国伦敦 01"))
        assertFalse(others.items.contains("剩余流量：114.53 GB"))
        assertFalse(others.items.any { it.startsWith("DIRECT") || it.startsWith("REJECT") })

        // 没有 filter 的策略组（显式 proxies）原样保留
        val main = expanded.first { it.name == "🚀 默认代理" }
        assertEquals(parsed.groups.first { it.name == "🚀 默认代理" }.items, main.items)

        // 机场提示假节点不会出现在任何策略组；内置策略节点也不会被当作真实节点
        assertTrue(expanded.none { g -> g.items.any { it.contains("剩余流量") } })
        assertTrue(expanded.none { g -> g.items.any { it.contains("DIRECT 直连") || it.contains("REJECT 拦截") } })

        // 幂等：对展开结果再次展开完全一致
        assertEquals(expanded, ProfileUiSync.expandGroupsWithNodes(expanded, sampleNodes()))
    }

    @Test
    fun expandGroupsWithNodesKeepsExplicitProxiesAtTopAndPreservesGroupRefs() {
        val groups = listOf(
            ProxyGroup(id = "🚀 默认代理", name = "🚀 默认代理", type = "select", items = listOf("DIRECT")),
            ProxyGroup(
                id = "🇭🇰 香港节点",
                name = "🇭🇰 香港节点",
                type = "select",
                filter = "(?i)港|HK|Hong Kong",
                items = listOf("DIRECT", "🚀 默认代理", "🇯🇵 日本东京 01", "iKeLee"),
                useProviders = listOf("iKeLee"),
            ),
        )
        val expanded = ProfileUiSync.expandGroupsWithNodes(groups, sampleNodes())
        val hk = expanded.first { it.name == "🇭🇰 香港节点" }
        // 显式 proxies（DIRECT、嵌套策略组、精确节点名）保持最上方，后面接 filter 命中的真实节点
        assertEquals(
            listOf("DIRECT", "🚀 默认代理", "🇯🇵 日本东京 01", "🇭🇰 香港 01 | IEPL", "HK-02 香港专线", "🇭🇰 香港 02 | IPLC"),
            hk.items,
        )
        assertEquals(groups[0], expanded[0])
    }

    @Test
    fun expandGroupsWithNodesInvalidRegexFallsBackGracefully() {
        val groups = listOf(
            ProxyGroup(
                id = "坏正则组",
                name = "坏正则组",
                type = "select",
                filter = "(?i)(HK|香港",
                items = listOf("DIRECT", "iKeLee"),
                useProviders = listOf("iKeLee"),
            ),
        )
        // 非法正则：不崩溃，原样保留
        assertEquals(groups, ProfileUiSync.expandGroupsWithNodes(groups, sampleNodes()))
        assertEquals(null, ProfileUiSync.compileNodeFilter("(?i)(HK|香港"))
    }

    @Test
    fun expandGroupsWithNodesUseProviderWithoutFilterShowsAllRealNodes() {
        val groups = listOf(
            ProxyGroup(
                id = "全部节点",
                name = "全部节点",
                type = "select",
                items = listOf("DIRECT", "iKeLee"),
                useProviders = listOf("iKeLee"),
            ),
        )
        val expanded = ProfileUiSync.expandGroupsWithNodes(groups, sampleNodes())
        val g = expanded.first()
        assertEquals("DIRECT", g.items.first())
        assertFalse(g.items.contains("iKeLee"))
        // 显式 DIRECT + 9 个非内置、非假节点的真实节点（含手工添加节点）
        assertEquals(10, g.items.size)
        assertTrue(g.items.contains("🇬🇧 英国伦敦 01"))
        assertFalse(g.items.any { it.contains("剩余流量") })
    }

    @Test
    fun expandGroupsWithNodesNoMatchKeepsProviderPlaceholder() {
        val groups = listOf(
            ProxyGroup(
                id = "冷门组",
                name = "冷门组",
                type = "select",
                filter = "(?i)(Mars|火星)",
                items = listOf("iKeLee"),
                useProviders = listOf("iKeLee"),
            ),
        )
        // 没有命中节点时保留 provider 占位名（界面不会变空组）
        assertEquals(groups, ProfileUiSync.expandGroupsWithNodes(groups, sampleNodes()))
        // 节点列表为空时原样返回
        assertEquals(groups, ProfileUiSync.expandGroupsWithNodes(groups, emptyList()))
    }

    // ============================================================ CFG-25 use 归属 / exclude-filter / include-all* / 大小写

    private fun multiSubNodes(): List<NodeItem> = listOf(
        NodeItem(id = "a1", name = "HK-A 香港", source = "sub", subId = "Airport-A"),
        NodeItem(id = "a2", name = "JP-A 日本", source = "sub", subId = "Airport-A"),
        NodeItem(id = "b1", name = "HK-B 香港", source = "sub", subId = "Airport-B"),
        NodeItem(id = "b2", name = "hk-b 小写香港", source = "sub", subId = "Airport-B"),
        NodeItem(id = "l1", name = "HK-本地", source = "local"),
    )

    @Test
    fun cfg25FilterIsCaseSensitiveUnlessExplicitIgnoreCase() {
        val groups = listOf(
            ProxyGroup(
                id = "大写HK", name = "大写HK", type = "select", filter = "HK",
                items = listOf("Airport-B"), useProviders = listOf("Airport-B"),
            ),
            ProxyGroup(
                id = "忽略大小写HK", name = "忽略大小写HK", type = "select", filter = "(?i)HK",
                items = listOf("Airport-B"), useProviders = listOf("Airport-B"),
            ),
        )
        val expanded = ProfileUiSync.expandGroupsWithNodes(groups, multiSubNodes())
        // filter: HK 仅匹配大写 HK（mihomo regexp2 语义），(?i) 才匹配 hk
        assertEquals(listOf("HK-B 香港"), expanded[0].items)
        assertEquals(listOf("HK-B 香港", "hk-b 小写香港"), expanded[1].items)
        assertTrue(ProfileUiSync.compileNodeFilter("HK")!!.containsMatchIn("HK-01"))
        assertFalse(ProfileUiSync.compileNodeFilter("HK")!!.containsMatchIn("hk-01"))
        assertTrue(ProfileUiSync.compileNodeFilter("(?i)HK")!!.containsMatchIn("hk-01"))
    }

    @Test
    fun cfg25UseProvidersIsolateMultipleSubscriptions() {
        val groups = listOf(
            ProxyGroup(
                id = "A香港", name = "A香港", type = "select", filter = "HK",
                items = listOf("Airport-A"), useProviders = listOf("Airport-A"),
            ),
            ProxyGroup(
                id = "B全部", name = "B全部", type = "select",
                items = listOf("DIRECT", "Airport-B"), useProviders = listOf("Airport-B"),
            ),
        )
        val expanded = ProfileUiSync.expandGroupsWithNodes(groups, multiSubNodes())
        // 多订阅隔离：A 组只见 Airport-A 节点，B 组只见 Airport-B 节点，本地节点不串入 use 组
        assertEquals(listOf("HK-A 香港"), expanded[0].items)
        assertEquals(listOf("DIRECT", "HK-B 香港", "hk-b 小写香港"), expanded[1].items)
        assertEquals(expanded, ProfileUiSync.expandGroupsWithNodes(expanded, multiSubNodes()))
    }

    @Test
    fun cfg25ExcludeFilterAndIncludeAllVariantsFromYaml() {
        val yaml = """
            proxy-groups:
              - name: "排除组"
                type: select
                use: ["Airport-A", "Airport-B"]
                filter: "(?i)HK"
                exclude-filter: "小写"
              - name: "本地组"
                type: select
                include-all-proxies: true
                filter: "HK"
              - name: "订阅组"
                type: select
                include-all-providers: true
                filter: "HK"
              - name: "全部组"
                type: select
                include-all: true
                exclude-filter: "(?i)hk-b"
              - name: "只有filter组"
                type: select
                proxies: ["DIRECT"]
                filter: "HK"
        """.trimIndent()
        val expanded = ProfileUiSync.expandGroupsWithNodes(ProfileUiSync.parse(yaml).groups, multiSubNodes())
        val byName = expanded.associateBy { it.name }
        assertEquals(listOf("HK-A 香港", "HK-B 香港"), byName.getValue("排除组").items)
        assertEquals(listOf("HK-本地"), byName.getValue("本地组").items)
        assertEquals(listOf("HK-A 香港", "HK-B 香港"), byName.getValue("订阅组").items)
        assertEquals(
            listOf("HK-A 香港", "JP-A 日本", "HK-本地"),
            byName.getValue("全部组").items,
        )
        // mihomo 语义：只有 filter、没有 use/include-all* 时不拉节点
        assertEquals(listOf("DIRECT"), byName.getValue("只有filter组").items)
        // 内部标记不进成员列表
        assertTrue(expanded.none { g -> g.items.any { it.startsWith("__qingyu_") } })
        assertEquals(expanded, ProfileUiSync.expandGroupsWithNodes(expanded, multiSubNodes()))
    }

    // ============================================================ MAP-30 subId ↔ qingyu-sub-<slug> 映射

    /** 真实数据形态：节点 subId 是 sub_######，provider 名是 qingyu-sub-<订阅名 slug>，两者天然对不上。 */
    private fun mappedSubNodes(): List<NodeItem> = listOf(
        NodeItem(id = "a1", name = "HK-A 香港", source = "sub", subId = "sub_111111"),
        NodeItem(id = "a2", name = "JP-A 日本", source = "sub", subId = "sub_111111"),
        NodeItem(id = "b1", name = "HK-B 香港", source = "sub", subId = "sub_222222"),
        NodeItem(id = "b2", name = "JP-B 日本", source = "sub", subId = "sub_222222"),
        NodeItem(id = "l1", name = "HK-本地", source = "local"),
    )

    private fun mappedSubGroups(): List<ProxyGroup> = listOf(
        ProxyGroup(
            id = "A香港", name = "A香港", type = "select", filter = "HK",
            items = listOf("qingyu-sub-alpha"), useProviders = listOf("qingyu-sub-alpha"),
        ),
        ProxyGroup(
            id = "B全部", name = "B全部", type = "select",
            items = listOf("DIRECT", "qingyu-sub-beta"), useProviders = listOf("qingyu-sub-beta"),
        ),
    )

    @Test
    fun map30SubscriptionProviderMappingIsolatesMultipleSubscriptions() {
        // 映射值写完整 provider 名与直接写订阅名都应命中
        val mapping = mapOf("sub_111111" to "qingyu-sub-alpha", "sub_222222" to "Beta")
        val expanded = ProfileUiSync.expandGroupsWithNodes(mappedSubGroups(), mappedSubNodes(), mapping)
        // 多订阅真隔离：A 组只见 sub_111111 的香港节点，B 组只见 sub_222222 全部节点，本地节点不串入
        assertEquals(listOf("HK-A 香港"), expanded[0].items)
        assertEquals(listOf("DIRECT", "HK-B 香港", "JP-B 日本"), expanded[1].items)
        // 幂等：带同一映射再次展开完全一致
        assertEquals(expanded, ProfileUiSync.expandGroupsWithNodes(expanded, mappedSubNodes(), mapping))
    }

    @Test
    fun map30EmptyMappingWithMultipleSubscriptionsFallsBackToAllRealNodes() {
        // 空映射（旧两参调用）：多订阅归属未知，保持兼容回落全部真实节点，避免界面变空组
        val expanded = ProfileUiSync.expandGroupsWithNodes(mappedSubGroups(), mappedSubNodes())
        assertEquals(listOf("HK-A 香港", "HK-B 香港", "HK-本地"), expanded[0].items)
        assertEquals(
            listOf("DIRECT", "HK-A 香港", "JP-A 日本", "HK-B 香港", "JP-B 日本", "HK-本地"),
            expanded[1].items,
        )
    }

    @Test
    fun map30SingleSubscriptionQingyuProviderExcludesLocalNodesWithoutMapping() {
        val nodes = listOf(
            NodeItem(id = "a1", name = "HK-A 香港", source = "sub", subId = "sub_111111"),
            NodeItem(id = "a2", name = "JP-A 日本", source = "sub", subId = "sub_111111"),
            NodeItem(id = "l1", name = "HK-本地", source = "local"),
        )
        val groups = listOf(
            ProxyGroup(
                id = "A香港", name = "A香港", type = "select", filter = "HK",
                items = listOf("qingyu-sub-alpha"), useProviders = listOf("qingyu-sub-alpha"),
            ),
        )
        // 单订阅空映射：qingyu-sub-* 必然是这唯一订阅，只取其节点，不混入本地节点
        val expanded = ProfileUiSync.expandGroupsWithNodes(groups, nodes)
        assertEquals(listOf("HK-A 香港"), expanded[0].items)
    }

    @Test
    fun map30MappedProviderWithoutNodesDoesNotFallBackToOtherSubscription() {
        val mapping = mapOf("sub_111111" to "qingyu-sub-alpha", "sub_222222" to "qingyu-sub-beta")
        // 只有 Beta 订阅的节点在场：Alpha 组严格保留占位名，绝不串入 Beta / 本地节点
        val betaOnly = mappedSubNodes().filter { it.subId != "sub_111111" }
        val groups = mappedSubGroups() + ProxyGroup(
            id = "已删订阅组", name = "已删订阅组", type = "select",
            items = listOf("qingyu-sub-gamma"), useProviders = listOf("qingyu-sub-gamma"),
        )
        val expanded = ProfileUiSync.expandGroupsWithNodes(groups, betaOnly, mapping)
        assertEquals(listOf("qingyu-sub-alpha"), expanded[0].items)
        assertEquals(listOf("DIRECT", "HK-B 香港", "JP-B 日本"), expanded[1].items)
        // 有映射时映射里查不到的 qingyu-sub-* 同样严格不回落
        assertEquals(listOf("qingyu-sub-gamma"), expanded[2].items)
    }

    @Test
    fun map30SubscriptionProviderMapBuildsSlugNamesAndDisambiguates() {
        val mapping = ProfileUiSync.subscriptionProviderMap(
            listOf(
                SubItem(id = "sub_111111", name = "Alpha Airport"),
                SubItem(id = "sub_222222", name = "Alpha Airport"),
                SubItem(id = "sub_333333", name = ""),
                SubItem(id = "", name = "No Id"),
                SubItem(id = "sub_111111", name = "Duplicate Id"),
            ),
        )
        assertEquals(
            mapOf(
                "sub_111111" to "qingyu-sub-alpha-airport",
                "sub_222222" to "qingyu-sub-alpha-airport_2",
                "sub_333333" to "qingyu-sub-pool",
            ),
            mapping,
        )
        assertEquals("qingyu-sub-kitty", ProfileUiSync.providerNameForSubscriptionName("Kitty"))
    }

    @Test
    fun sub53PureCjkSubscriptionNamesMapToStableDistinctProvidersRegardlessOfOrder() {
        val primary = SubItem(id = "sub_111111", name = "主力机场")
        val backup = SubItem(id = "sub_222222", name = "备用机场")
        val forward = ProfileUiSync.subscriptionProviderMap(listOf(primary, backup))
        val reversed = ProfileUiSync.subscriptionProviderMap(listOf(backup, primary))

        // 任意顺序映射完全一致，且不再退化成 pool / pool_2 串组
        assertEquals(forward, reversed)
        assertEquals("qingyu-sub-pool-2ffb6876", forward.getValue("sub_111111"))
        assertEquals("qingyu-sub-pool-18e8b797", forward.getValue("sub_222222"))
        assertNotEquals(forward.getValue("sub_111111"), forward.getValue("sub_222222"))

        // 单名推导与映射一致；首尾空白不影响；空名仍 pool；纯符号名也不与 pool 串组
        assertEquals(
            forward.getValue("sub_111111"),
            ProfileUiSync.providerNameForSubscriptionName(" 主力机场 "),
        )
        assertEquals("qingyu-sub-pool", ProfileUiSync.providerNameForSubscriptionName(""))
        assertNotEquals("qingyu-sub-pool", ProfileUiSync.providerNameForSubscriptionName("!!!"))

        // SubscriptionMerger 生成的 provider 键与 ProfileUiSync 推导完全一致
        val shell = """
            proxies:
              - {name: "HK#1", type: ss, server: hk.example.com, port: 443, cipher: aes-128-gcm, password: "pw"}
            proxy-providers:
              existing:
                type: http
                url: "https://example.com/existing.yaml"
                path: ./providers/existing.yaml
            proxy-groups:
              - name: "香港节点"
                type: url-test
                use: ["existing"]
                filter: "(?i)HK"
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        for (sub in listOf(primary, backup)) {
            val merged = SubscriptionMerger.merge(
                shellYaml = shell,
                profileName = "shell",
                subName = sub.name,
                subUrl = "https://example.com/${sub.id}.yaml",
                subNodes = emptyList(),
            )
            assertEquals(forward.getValue(sub.id), merged.providerKey)
        }
    }

    @Test
    fun cfg25InvalidExcludeFilterFallsBackGracefully() {
        val yaml = """
            proxy-groups:
              - name: "坏排除组"
                type: select
                use: ["Airport-A"]
                exclude-filter: "(HK"
        """.trimIndent()
        val parsed = ProfileUiSync.parse(yaml).groups
        assertEquals(parsed, ProfileUiSync.expandGroupsWithNodes(parsed, multiSubNodes()))
    }
}
