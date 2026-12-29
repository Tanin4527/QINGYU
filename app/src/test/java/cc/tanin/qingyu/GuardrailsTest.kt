package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.ProfileCandidate
import cc.tanin.qingyu.core.engine.RuntimeGuardrails
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.2 防呆护栏（RuntimeGuardrails）单元测试：
 * - tun.exclude-package 注入 cc.tanin.qingyu（缺失创建 / 已有去重 / 流式 / 块级 / 段缺失）；
 * - DOMAIN,qingyu-relay.tanin4527.workers.dev,DIRECT 置顶到 rules（块 / 流 / 缺失 / 去重 / 自定义 relayUrl）；
 * - 配置预检：空配置 / 全示例占位 / 节点极少（<=2）vs Kitty 32 节点备选档案；
 * - 诚实版本显示：/version 与内置构建资产标签不一致时标注「构建资产」；
 * - 内置 YAML 与自定义 YAML 走 applyRuntimeGuardrails 后结构仍然可用。
 */
class GuardrailsTest {

    private val self = RuntimeGuardrails.SELF_PACKAGE
    private val relayRule = "DOMAIN,${RuntimeGuardrails.RELAY_HOST},DIRECT"

    // ============================================================ tun.exclude-package

    @Test fun injectsSelfIntoMissingTunExcludePackage() {
        val yaml = """
            mixed-port: 7890
            mode: rule
            tun:
              enable: true
              stack: mixed
              dns-hijack:
                - "any:53"
            proxies:
              - {name: HK1, type: vless, server: hk1.kitty-air.net, port: 443, uuid: 11111111-2222-3333-4444-555555555555}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val out = RuntimeGuardrails.ensureTunExcludePackage(yaml, self)
        assertTrue(out.contains("  exclude-package:\n"))
        assertTrue(out.contains("- \"$self\""))
        // 原有 tun 字段与顺序保持不变
        assertTrue(out.contains("  enable: true"))
        assertTrue(out.contains("  stack: mixed"))
        assertTrue(out.indexOf("stack: mixed") < out.indexOf("exclude-package:"))

        // 完全没有 tun 段时 → 创建 tun + exclude-package
        val noTun = "mixed-port: 7890\nproxies: []\nrules:\n  - MATCH,DIRECT\n"
        val created = RuntimeGuardrails.ensureTunExcludePackage(noTun, self)
        assertTrue(created.contains("tun:\n  exclude-package:\n    - \"$self\""))
        assertTrue(created.contains("proxies: []"))
    }

    @Test fun preservesOtherPackagesAndDedupesSelfInTunExcludePackage() {
        val yaml = """
            tun:
              enable: true
              exclude-package:
                - "com.android.chrome"
                - cc.tanin.qingyu
                - "cc.tanin.qingyu"
                - com.tencent.mm
              stack: mixed
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val out = RuntimeGuardrails.ensureTunExcludePackage(yaml, self)
        val excludeBlock = out.substringAfter("exclude-package:").substringBefore("stack: mixed")
        assertEquals(1, Regex(Regex.escape(self)).findAll(excludeBlock).count())
        assertTrue(out.contains("\"com.android.chrome\""))
        assertTrue(out.contains("\"com.tencent.mm\""))
        assertTrue(out.contains("stack: mixed"))
        assertTrue(out.contains("enable: true"))
        // 去重后再调用一次不再变化
        assertEquals(out, RuntimeGuardrails.ensureTunExcludePackage(out, self))

        // 已包含且无重复 → 原样返回，不动文本
        val clean = "tun:\n  enable: true\n  exclude-package:\n    - \"$self\"\n    - com.a\n"
        assertEquals(clean, RuntimeGuardrails.ensureTunExcludePackage(clean, self))
    }

    @Test fun handlesFlowStyleTunExcludePackage() {
        val already = """
            tun:
              enable: true
              exclude-package: [com.a, "$self"]
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val out1 = RuntimeGuardrails.ensureTunExcludePackage(already, self)
        assertEquals(already, out1)

        val needAdd = """
            tun:
              enable: true
              exclude-package: [com.a, "com.b"]
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val out2 = RuntimeGuardrails.ensureTunExcludePackage(needAdd, self)
        val listPart = out2.substringAfter("exclude-package:").substringBefore("rules:")
        assertTrue(listPart.contains("com.a"))
        assertTrue(listPart.contains("com.b"))
        assertEquals(1, Regex(Regex.escape(self)).findAll(out2).count())
        assertTrue(out2.contains("enable: true"))

        // extractTunExcludePackages 能读出原有条目（引擎合并时保留自定义 YAML 的排除包）
        assertEquals(listOf("com.a", "com.b"), RuntimeGuardrails.extractTunExcludePackages(needAdd))
    }

    // ============================================================ relay DIRECT 置顶

    @Test fun prependsRelayDirectRuleToBlockRulesKeepingOrder() {
        val yaml = """
            mixed-port: 7890
            rules:
              - DOMAIN-SUFFIX,google.com,PROXY
              - IP-CIDR,10.0.0.0/8,DIRECT,no-resolve
              - MATCH,PROXY
            proxies:
              - {name: HK1, type: vless, server: hk1.kitty-air.net, port: 443}
        """.trimIndent()
        val out = RuntimeGuardrails.prependRules(yaml, RuntimeGuardrails.relayDirectRules())
        val rulesIdx = out.indexOf("rules:")
        val relayIdx = out.indexOf("- $relayRule")
        val googleIdx = out.indexOf("- DOMAIN-SUFFIX,google.com,PROXY")
        val cidrIdx = out.indexOf("- IP-CIDR,10.0.0.0/8,DIRECT,no-resolve")
        val matchIdx = out.indexOf("- MATCH,PROXY")
        assertTrue(rulesIdx in 0 until relayIdx)
        assertTrue(relayIdx < googleIdx && googleIdx < cidrIdx && cidrIdx < matchIdx)
        // 只保留一个顶层 rules:
        assertEquals(1, Regex("(?m)^rules:").findAll(out).count())
        // 规则缩进与原文件一致（2 空格）
        assertTrue(out.contains("\n  - $relayRule\n"))
        // 其余顶层段未受影响
        assertTrue(out.contains("proxies:\n  - {name: HK1, type: vless, server: hk1.kitty-air.net, port: 443}"))

        // 幂等：再调用一次不变
        assertEquals(out, RuntimeGuardrails.prependRules(out, RuntimeGuardrails.relayDirectRules()))
    }

    @Test fun prependsRelayDirectRuleToFlowRulesAndDedupes() {
        val yaml = """
            mixed-port: 7890
            rules: ["DOMAIN-SUFFIX,google.com,PROXY", "MATCH,DIRECT"]
            proxies:
              - {name: HK1, type: vless, server: hk1.kitty-air.net, port: 443}
        """.trimIndent()
        val out = RuntimeGuardrails.prependRules(yaml, RuntimeGuardrails.relayDirectRules())
        assertTrue(out.contains("rules:\n  - $relayRule\n  - DOMAIN-SUFFIX,google.com,PROXY\n  - MATCH,DIRECT"))
        assertFalse(out.contains("rules: ["))
        assertEquals(1, Regex("(?m)^rules:").findAll(out).count())
        // 去重：重复 prepend 不再新增
        val again = RuntimeGuardrails.prependRules(out, RuntimeGuardrails.relayDirectRules())
        assertEquals(out, again)
    }

    @Test fun addsCustomRelayHostAndIpRelayRule() {
        // 自定义 relayUrl 主机（带端口 / 路径）追加为 DIRECTION 规则
        val hosts = RuntimeGuardrails.relayHosts("https://my-relay.myhost.org:8443/v1/heartbeat?x=1")
        assertEquals(listOf(RuntimeGuardrails.RELAY_HOST, "my-relay.myhost.org"), hosts)
        val rules = RuntimeGuardrails.relayDirectRules("https://my-relay.myhost.org:8443/v1")
        assertEquals(listOf(relayRule, "DOMAIN,my-relay.myhost.org,DIRECT"), rules)

        // 与默认中继相同的主机不重复追加
        assertEquals(listOf(RuntimeGuardrails.RELAY_HOST), RuntimeGuardrails.relayHosts("https://${RuntimeGuardrails.RELAY_HOST}/"))
        // 纯 IP 中继 → IP-CIDR ... no-resolve
        val ipRules = RuntimeGuardrails.relayDirectRules("http://203.0.113.9:8787/v1")
        assertEquals(listOf(relayRule, "IP-CIDR,203.0.113.9/32,DIRECT,no-resolve"), ipRules)
        // 无协议 / 带端口 / 带用户信息
        assertEquals("relay.example.net", RuntimeGuardrails.hostOf("relay.example.net:443/path"))
        assertEquals("relay.example.net", RuntimeGuardrails.hostOf("https://user:pass@relay.example.net/v1"))
        assertEquals("", RuntimeGuardrails.hostOf("   "))
    }

    @Test fun createsRulesSectionWhenAbsent() {
        val yaml = "mixed-port: 7890\nproxies:\n  - {name: HK1, type: vless, server: hk1.kitty-air.net, port: 443}\n"
        val out = RuntimeGuardrails.prependRules(yaml, RuntimeGuardrails.relayDirectRules())
        assertTrue(out.contains("rules:\n  - $relayRule"))
        assertEquals(1, Regex("(?m)^rules:").findAll(out).count())
        // 幂等
        assertEquals(out, RuntimeGuardrails.prependRules(out, RuntimeGuardrails.relayDirectRules()))
    }

    // ============================================================ 配置预检

    @Test fun auditsEmptyPlaceholderAndRealProxies() {
        // 空 / 无 proxies
        val empty = RuntimeGuardrails.auditConfig("mixed-port: 7890\nrules:\n  - MATCH,DIRECT\n")
        assertEquals(0, empty.proxyCount)
        assertTrue(empty.isEmpty)
        assertTrue(RuntimeGuardrails.auditConfig("proxies: []\n").isEmpty)

        // 全示例占位（example.com / your-server / 空密码）
        val placeholderYaml = """
            proxies:
              - {name: "香港 示例", type: ss, server: hk.example.com, port: 8388, password: "pw"}
              - {name: "Your Server", type: trojan, server: your-server.net, port: 443, password: ""}
              - name: "JP"
                type: vless
                server: jp1.your-server.net
                port: 443
                uuid: 11111111-2222-3333-4444-555555555555
            proxy-groups:
              - name: PROXY
                type: select
                proxies: [ "香港 示例", "JP" ]
        """.trimIndent()
        val placeholder = RuntimeGuardrails.auditConfig(placeholderYaml)
        assertEquals(3, placeholder.proxyCount)
        assertEquals(3, placeholder.placeholderCount)
        assertTrue(placeholder.placeholderOnly)
        assertEquals(0, placeholder.realProxyCount)
        assertFalse(placeholder.isEmpty)

        // 混合：1 个占位 + 2 个真实 → 不是 placeholderOnly
        val mixed = RuntimeGuardrails.auditConfig(
            """
            proxies:
              - {name: Demo, type: trojan, server: demo.example.org, port: 443, password: "x"}
              - {name: "🇭🇰 香港 01", type: vless, server: hk1.kitty-air.net, port: 443, uuid: 11111111-2222-3333-4444-555555555555}
              - {name: "🇯🇵 日本 01", type: trojan, server: jp2.kitty-air.net, port: 443, password: "pw"}
            """.trimIndent()
        )
        assertEquals(3, mixed.proxyCount)
        assertEquals(1, mixed.placeholderCount)
        assertFalse(mixed.placeholderOnly)
        assertEquals(2, mixed.realProxyCount)

        // 真实 Kitty 风格：流式 + 块级混合，全部真实
        val kitty = RuntimeGuardrails.auditConfig(kittyYaml(32))
        assertEquals(32, kitty.proxyCount)
        assertEquals(0, kitty.placeholderCount)
        assertFalse(kitty.placeholderOnly)
        assertEquals(32, kitty.realProxyCount)
        assertTrue(kitty.proxyNames.contains("🇭🇰 香港 01"))
        assertTrue(kitty.proxyNames.contains("🇸🇬 新加坡 03"))
        assertTrue(kitty.proxyNames.contains("🇺🇸 美国 32"))
    }

    @Test fun countsProxyProvidersAndProvidersOnly() {
        val yaml = """
            proxy-providers:
              iKeLee:
                type: http
                url: "https://sub.ikelee.example/sub"
                path: ./providers/ikelee.yaml
              Backup:
                type: http
                url: "https://sub.backup.example/sub"
                path: ./providers/backup.yaml
            proxies:
              - {name: "HK#1", type: trojan, server: hk1.ikelee.net, port: 443, password: "pw"}
            rules:
              - MATCH,PROXY
        """.trimIndent()
        val audit = RuntimeGuardrails.auditConfig(yaml)
        assertEquals(1, audit.proxyCount)
        assertEquals(2, audit.providerCount)
        assertEquals(0, audit.placeholderCount)
        assertFalse(audit.providersOnly)

        val providersOnly = RuntimeGuardrails.auditConfig(
            """
            proxy-providers:
              iKeLee:
                type: http
                url: "https://sub.ikelee.example/sub"
            proxy-groups:
              - name: PROXY
                type: select
                use: [ iKeLee ]
            """.trimIndent()
        )
        assertEquals(0, providersOnly.proxyCount)
        assertEquals(1, providersOnly.providerCount)
        assertTrue(providersOnly.providersOnly)
        assertFalse(providersOnly.isEmpty)
    }

    @Test fun preflightBlocksEmptyAndPlaceholderWithKittyAlternative() {
        val kitty = ProfileCandidate("p_kitty", "Kitty", RuntimeGuardrails.auditConfig(kittyYaml(32)))
        val ikelee = ProfileCandidate("p_ikelee", "iKeLee.lcf", RuntimeGuardrails.auditConfig(twoNodeRealYaml()))

        // 0 节点 + 0 providers → 必定拦截（reason=empty），备选自动挑真实节点最多的 Kitty
        val emptyDecision = RuntimeGuardrails.preflightDecision("空配置", RuntimeGuardrails.auditConfig("rules:\n  - MATCH,DIRECT\n"), listOf(ikelee, kitty))
        assertNotNull(emptyDecision)
        assertEquals("empty", emptyDecision!!.reason)
        assertEquals("当前配置没有可用节点", emptyDecision.title)
        assertEquals("p_kitty", emptyDecision.alternativeId)
        assertEquals("Kitty", emptyDecision.alternativeName)
        assertEquals(32, emptyDecision.alternativeProxyCount)
        assertTrue(emptyDecision.message.contains("Kitty"))

        // 没有任何备选档案也要拦截，只是没有一键切换
        val noAlt = RuntimeGuardrails.preflightDecision("空配置", RuntimeGuardrails.auditConfig(""), emptyList())
        assertNotNull(noAlt)
        assertEquals("", noAlt!!.alternativeId)

        // 只有示例占位节点（内置示例配置 12 个 example.com）→ reason=placeholder
        val builtInAudit = RuntimeGuardrails.auditConfig(YamlExporter.buildYaml(AppState()))
        assertEquals(12, builtInAudit.proxyCount)
        assertTrue(builtInAudit.placeholderOnly)
        val placeholderDecision = RuntimeGuardrails.preflightDecision("内置示例配置", builtInAudit, listOf(ikelee, kitty))
        assertNotNull(placeholderDecision)
        assertEquals("placeholder", placeholderDecision!!.reason)
        assertEquals("Kitty", placeholderDecision.alternativeName)
        assertTrue(placeholderDecision.title.contains("示例节点"))
    }

    @Test fun preflightPassesHealthyConfigAndFewNodeOnlyWithAlternative() {
        val kittyAudit = RuntimeGuardrails.auditConfig(kittyYaml(32))
        val ikeleeAudit = RuntimeGuardrails.auditConfig(twoNodeRealYaml())
        val kitty = ProfileCandidate("p_kitty", "Kitty", kittyAudit)
        val ikelee = ProfileCandidate("p_ikelee", "iKeLee.lcf", ikeleeAudit)

        // 配置健康（Kitty 32 真实节点，备选更少）→ 直接放行
        assertNull(RuntimeGuardrails.preflightDecision("Kitty", kittyAudit, listOf(ikelee)))

        // v0.3.4：带 proxy-providers 的分流模板（iKeLee.lcf：2 个本地节点 + 3 个 provider）不再被误拦为 few / providers_not_loaded
        val providerShell = RuntimeGuardrails.auditConfig(twoNodeRealYaml())
        assertEquals(2, providerShell.providerCount)
        assertEquals(2, providerShell.proxyCount)
        assertNull(RuntimeGuardrails.preflightDecision("iKeLee.lcf", providerShell, listOf(kitty)))
        assertNull(RuntimeGuardrails.preflightDecision("iKeLee.lcf", providerShell, listOf(kitty), hasSubscriptionPool = true))

        // 只有 proxy-providers（0 本地节点）也是正经模板，直接放行
        val providersOnly = RuntimeGuardrails.auditConfig("proxy-providers:\n  A:\n    type: http\n    url: https://x.example/sub\n")
        assertNull(RuntimeGuardrails.preflightDecision("订阅档案", providersOnly, listOf(kitty)))
        assertNull(RuntimeGuardrails.preflightDecision("订阅档案", providersOnly, emptyList()))

        // 纯 2 节点、没有任何 provider 的档案：有订阅池可自动合体 → 不拦；没有订阅池 → 拦截（reason=few）
        val plainTwo = RuntimeGuardrails.auditConfig(
            "proxies:\n  - {name: \"HK#1\", type: trojan, server: hk1.ikelee.net, port: 443, password: \"pw1\"}\n  - {name: \"JP#1\", type: ss, server: jp1.ikelee.net, port: 8388, cipher: aes-128-gcm, password: \"pw2\"}\nproxy-groups:\n  - name: PROXY\n    type: select\n    proxies: [\"HK#1\", \"JP#1\"]\nrules:\n  - MATCH,PROXY\n"
        )
        assertEquals(0, plainTwo.providerCount)
        assertNull(RuntimeGuardrails.preflightDecision("两节点模板", plainTwo, listOf(kitty), hasSubscriptionPool = true))
        val few = RuntimeGuardrails.preflightDecision("两节点模板", plainTwo, listOf(kitty))
        assertNotNull(few)
        assertEquals("few", few!!.reason)
        assertEquals("p_kitty", few.alternativeId)
        assertTrue(few.message.contains("Kitty"))
        assertTrue(few.title.contains("2"))

        // 只有这一个 2 节点档案（没有更多真实节点的备选）→ 不拦
        assertNull(RuntimeGuardrails.preflightDecision("两节点模板", plainTwo, emptyList()))
    }

    // ============================================================ 版本显示

    @Test fun versionDisplayLabelsBundledAssetWhenDifferent() {
        assertEquals("v1.19.35（构建资产 v1.19.36）", RuntimeGuardrails.versionDisplay("v1.19.35", "v1.19.36"))
        assertEquals("v1.19.36", RuntimeGuardrails.versionDisplay("v1.19.36", "v1.19.36"))
        assertEquals("1.19.35", RuntimeGuardrails.versionDisplay("1.19.35", "v1.19.35"))
        assertEquals("构建资产 v1.19.36", RuntimeGuardrails.versionDisplay("", "v1.19.36"))
        assertEquals("内核未运行", RuntimeGuardrails.versionDisplay("", ""))
    }

    // ============================================================ 整链护栏

    @Test fun applyRuntimeGuardrailsKeepsBuiltInYamlUsable() {
        // 内置配置（按界面状态生成）：同样是示例节点（example.com），但护栏必须注入成功
        val builtIn = YamlExporter.buildYaml(AppState())
        val guarded = RuntimeGuardrails.applyRuntimeGuardrails(builtIn, self, "https://relay.myhost.org/v1")
        assertTrue(guarded.contains("exclude-package:"))
        assertTrue(guarded.contains("- \"$self\""))
        assertTrue(guarded.contains("- $relayRule"))
        assertTrue(guarded.contains("- DOMAIN,relay.myhost.org,DIRECT"))
        assertEquals(1, Regex("(?m)^tun:").findAll(guarded).count())
        assertEquals(1, Regex("(?m)^rules:").findAll(guarded).count())
        // 置顶规则在原有第一条规则之前
        val relayIdx = guarded.indexOf("- $relayRule")
        val firstOriginalRule = guarded.indexOf("- DOMAIN-SUFFIX,openai.com")
        assertTrue(relayIdx in 0 until firstOriginalRule)
        // 原配置的 dns / proxies / proxy-groups 仍在
        assertTrue(guarded.contains("dns:"))
        assertTrue(guarded.contains("proxies:"))
        assertTrue(guarded.contains("proxy-groups:"))
        // 原代理与策略组统计不受护栏影响
        assertEquals(12, RuntimeGuardrails.auditConfig(guarded).proxyCount)

        // 自定义 Clash YAML（Kitty 风格，有自己的 tun 段与 rules）也走同一套护栏
        val custom = kittyYaml(32, withTunAndRules = true)
        val guardedCustom = RuntimeGuardrails.applyRuntimeGuardrails(custom, self, "")
        assertTrue(guardedCustom.contains("  exclude-package:"))
        assertEquals(1, Regex(Regex.escape(self)).findAll(guardedCustom.substringAfter("tun:").substringBefore("proxies:")).count())
        assertEquals(1, Regex("(?m)^rules:").findAll(guardedCustom).count())
        val customFirstRule = guardedCustom.indexOf("- $relayRule")
        val customOriginal = guardedCustom.indexOf("- DOMAIN-SUFFIX,google.com,PROXY")
        assertTrue(customFirstRule in 0 until customOriginal)
        assertEquals(32, RuntimeGuardrails.auditConfig(guardedCustom).proxyCount)
        // 幂等：再套一次护栏不重复注入
        assertEquals(guardedCustom, RuntimeGuardrails.applyRuntimeGuardrails(guardedCustom, self, ""))
    }

    // ============================================================ GUARD-58 rule-providers format: text

    @Test fun addsTextFormatToRuleProvidersMissingFormat() {
        val yaml = """
            rule-providers:
              # 文本规则集注释保留
              lsr-set:
                type: http
                behavior: classical
                url: "https://rules.example.com/a.lsr" # 行尾注释保留
                path: ./ruleset/a.yaml
                interval: 86400
              list-set:
                type: http
                behavior: classical
                url: https://rules.example.com/b.list?token=example
                path: ./ruleset/b.yaml
              snippet-set: {type: http, behavior: classical, url: "https://rules.example.com/c.snippet", path: ./ruleset/c.yaml}
              txt-set:
                type: http
                url: 'https://rules.example.com/d.txt?x=1'
            rules:
              - RULE-SET,lsr-set,PROXY
              - MATCH,DIRECT
        """.trimIndent()
        val out = RuntimeGuardrails.ensureRuleProviderTextFormat(yaml)
        // 块式条目：format: text 紧跟 url 行、沿用字段缩进
        assertTrue(out.contains("url: \"https://rules.example.com/a.lsr\" # 行尾注释保留\n    format: text\n    path:"))
        assertTrue(out.contains("url: https://rules.example.com/b.list?token=example\n    format: text"))
        assertTrue(out.contains("url: 'https://rules.example.com/d.txt?x=1'\n    format: text"))
        // 流式条目：在闭合 } 前补入
        assertTrue(out.contains("path: ./ruleset/c.yaml, format: text}"))
        assertEquals(4, Regex("(?m)format: text").findAll(out).count())
        // 注释与其它段保持原样；幂等
        assertTrue(out.contains("# 文本规则集注释保留"))
        assertTrue(out.contains("- RULE-SET,lsr-set,PROXY"))
        assertEquals(out, RuntimeGuardrails.ensureRuleProviderTextFormat(out))
    }

    @Test fun keepsExistingFormatAndNonTextRuleProvidersUntouched() {
        val yaml = """
            proxy-providers:
              sub:
                type: http
                url: "https://sub.example.com/nodes.txt"
            rule-providers:
              already-yaml:
                type: http
                behavior: classical
                format: yaml
                url: "https://rules.example.com/a.txt"
              already-text:
                type: http
                format: text
                url: "https://rules.example.com/b.lsr"
              yaml-set:
                type: http
                behavior: classical
                url: "https://rules.example.com/c.yaml?x=1"
              mrs-set:
                type: http
                behavior: domain
                url: "https://rules.example.com/d.mrs"
              nested-header:
                type: http
                behavior: classical
                url: "https://rules.example.com/e.yaml"
                header:
                  format: text
                  url: "https://rules.example.com/nested.txt"
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        // 已有 format / .yaml / .mrs / proxy-providers / 嵌套 header 里的 url 都不触发补齐 → 原样返回
        assertEquals(yaml, RuntimeGuardrails.ensureRuleProviderTextFormat(yaml))
        // 无 rule-providers 段 → 原样返回
        val noSection = "mixed-port: 7890\nrules:\n  - MATCH,DIRECT\n"
        assertEquals(noSection, RuntimeGuardrails.ensureRuleProviderTextFormat(noSection))
    }

    @Test fun applyRuntimeGuardrailsAddsTextFormatForCustomYaml() {
        val yaml = """
            mixed-port: 7890
            rule-providers:
              custom:
                type: http
                behavior: classical
                url: "https://rules.example.com/custom.list"
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val out = RuntimeGuardrails.applyRuntimeGuardrails(yaml, self, "")
        assertTrue(out.contains("url: \"https://rules.example.com/custom.list\"\n    format: text"))
        assertTrue(out.contains("- \"$self\""))
        assertTrue(out.contains("- $relayRule"))
        assertEquals(out, RuntimeGuardrails.applyRuntimeGuardrails(out, self, ""))
    }

    // ============================================================ fixtures

    /** 生成 n 个真实节点的 Kitty 风格 YAML（流式 + 块级混合）；可选带 tun / rules / proxy-providers。 */
    private fun kittyYaml(n: Int, withTunAndRules: Boolean = false): String {
        val sb = StringBuilder()
        sb.appendLine("mixed-port: 7890")
        sb.appendLine("mode: rule")
        if (withTunAndRules) {
            sb.appendLine("tun:")
            sb.appendLine("  enable: true")
            sb.appendLine("  stack: mixed")
            sb.appendLine("  exclude-package: [com.android.chrome]")
            sb.appendLine("rules:")
            sb.appendLine("  - DOMAIN-SUFFIX,google.com,PROXY")
            sb.appendLine("  - MATCH,PROXY")
        }
        sb.appendLine("proxy-providers:")
        sb.appendLine("  kitty:")
        sb.appendLine("    type: http")
        sb.appendLine("    url: \"https://sub.kitty-air.net/clash\"")
        sb.appendLine("proxies:")
        for (i in 1..n) {
            val region = when ((i - 1) % 4) {
                0 -> "🇭🇰 香港"
                1 -> "🇯🇵 日本"
                2 -> "🇸🇬 新加坡"
                else -> "🇺🇸 美国"
            }
            val name = String.format("%s %02d", region, i)
            if (i % 2 == 0) {
                sb.appendLine("  - {name: \"$name\", type: vless, server: hk$i.kitty-air.net, port: 443, uuid: 11111111-2222-3333-4444-555555555555, tls: true}")
            } else {
                sb.appendLine("  - name: \"$name\"")
                sb.appendLine("    type: trojan")
                sb.appendLine("    server: jp$i.kitty-air.net")
                sb.appendLine("    port: 443")
                sb.appendLine("    password: \"pw$i\"")
            }
        }
        sb.appendLine("proxy-groups:")
        sb.appendLine("  - name: \"🚀 节点选择\"")
        sb.appendLine("    type: select")
        sb.appendLine("    proxies:")
        sb.appendLine("      - \"🇭🇰 香港 01\"")
        sb.appendLine("      - DIRECT")
        if (!withTunAndRules) {
            sb.appendLine("rules:")
            sb.appendLine("  - DOMAIN-SUFFIX,google.com,PROXY")
            sb.appendLine("  - MATCH,PROXY")
        }
        return sb.toString()
    }

    /** 类似 iKeLee.lcf 转换后的配置：只有 2 个真实本地节点 + 2 个 proxy-providers。 */
    private fun twoNodeRealYaml(): String = """
        mixed-port: 7890
        proxy-providers:
          iKeLee:
            type: http
            url: "https://sub.ikelee.net/a"
          iKeLee2:
            type: http
            url: "https://sub.ikelee.net/b"
        proxies:
          - name: "HK#1"
            type: trojan
            server: hk1.ikelee.net
            port: 443
            password: "pw1"
          - {name: "JP#1", type: ss, server: jp1.ikelee.net, port: 8388, cipher: aes-128-gcm, password: "pw2"}
        proxy-groups:
          - name: "PROXY"
            type: select
            use: [ "iKeLee", "iKeLee2" ]
        rules:
          - MATCH,PROXY
    """.trimIndent()
}
