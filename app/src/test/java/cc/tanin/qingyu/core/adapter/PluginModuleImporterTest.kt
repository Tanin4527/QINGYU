package cc.tanin.qingyu.core.adapter

import cc.tanin.qingyu.core.adapter.engine.MihomoAdapter
import cc.tanin.qingyu.core.adapter.importer.LoonImporter
import cc.tanin.qingyu.core.adapter.importer.PluginModuleImporter
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSetBehavior
import cc.tanin.qingyu.core.model.RuleSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CONV-153：Loon 插件 / Surge 模块规则导入。
 * 夹具为真实风格样例（3 个 Loon 插件 + 2 个 Surge 模块），
 * 域名与 URL 一律使用 example.com / example.invalid 占位。
 */
class PluginModuleImporterTest {

    private val importer = PluginModuleImporter()

    // ------------------------------------------------------------ 夹具

    /** Loon 插件 1：广告拦截（规则 + 远程规则集 + Rewrite / Script / MITM）。 */
    private val loonAdBlock = """
        #!name=AdBlock 示例
        #!desc=拦截广告域名与追踪
        #!author=example
        #!homepage=https://example.com/adblock

        [Rule]
        DOMAIN-SUFFIX,ads.example.com,REJECT
        DOMAIN-KEYWORD,tracking,REJECT
        DOMAIN,metrics.example.net,REJECT
        IP-CIDR,198.51.100.0/24,REJECT,no-resolve
        DOMAIN-SET,https://example.com/rules/ad-domains.list,REJECT
        RULE-SET,https://example.com/rules/ad-rules.list,REJECT

        [Rewrite]
        ^https://ads\.example\.com/banner reject
        ^https://example\.com/api/ad - reject-dict

        [Script]
        http-response ^https://example\.com/api script-path=https://example.com/ad.js, requires-body=true

        [MITM]
        hostname = ads.example.com, api.example.com
    """.trimIndent()

    /** Loon 插件 2：拦截 HTTPDNS（PROTOCOL / DEST-PORT 别名 + Host + Argument）。 */
    private val loonHttpDns = """
        #!name=Block HTTPDNS 示例
        #!desc=阻止应用绕过系统 DNS

        [Argument]
        enable = switch, true, tag=启用

        [Rule]
        PROTOCOL,UDP,REJECT
        DEST-PORT,80,443,REJECT
        AND,((DOMAIN-SUFFIX,doh.example.com),(NETWORK,UDP)),REJECT
        USER-AGENT,ExampleApp*,REJECT

        [Host]
        doh.example.com = 192.0.2.53
        dns.example.com = server:https://dns.example.com/dns-query
    """.trimIndent()

    /** Loon 插件 3：流媒体分流（自定义策略 + GEOIP + FINAL + 重复规则）。 */
    private val loonStreaming = """
        #!name=Streaming 示例
        #!desc=流媒体走代理组

        [Rule]
        DOMAIN-SUFFIX,video.example.com,PROXY
        DOMAIN-SUFFIX,cdn.example.net,PROXY
        DOMAIN-SUFFIX,video.example.com,PROXY
        GEOIP,CN,DIRECT,no-resolve
        FINAL,PROXY
    """.trimIndent()

    /** Surge 模块 1：带参数默认值与全部复写类段。 */
    private val surgeAdBlock = """
        #!name=Surge AdBlock 示例
        #!desc=广告拦截模块
        #!category=广告拦截
        #!arguments=policy:REJECT

        [Rule]
        DOMAIN-SUFFIX,ads.example.org,{{{policy}}}
        DOMAIN-KEYWORD,adservice,REJECT
        RULE-SET,https://example.com/rules/surge-ads.list,REJECT,no-resolve

        [URL Rewrite]
        ^https://ads\.example\.org/ - reject

        [Header Rewrite]
        http-response ^https://example\.org/ header-del X-Ad-Track

        [Body Rewrite]
        http-response-jq ^https://example\.org/api '.ad = null'

        [Map Local]
        ^https://example\.org/config data-type=text data="{}" status-code=200

        [Script]
        ExampleScript = type=http-response, pattern=^https://example\.org/api, script-path=https://example.com/surge-ad.js

        [MITM]
        hostname = %APPEND% ads.example.org, api.example.org
    """.trimIndent()

    /** Surge 模块 2：无 #! 元数据，靠 .sgmodule 扩展名识别；含私有选项与未知规则。 */
    private val surgeMinimal = """
        [Rule]
        SRC-IP-CIDR,192.0.2.0/24,DIRECT
        IP-CIDR6,2001:db8::/32,REJECT,no-resolve
        PROCESS-NAME,ExampleBrowser,PROXY
        DOMAIN-SUFFIX,example.com,REJECT,extended-matching
        DOMAIN-SET,https://example.invalid/domains.list,{{{missing}}}
        PCRE,^https://example\.com/,REJECT

        [MITM]
        hostname = example.com
    """.trimIndent()

    // ------------------------------------------------------------ 嗅探

    @Test
    fun sniffDistinguishesPluginModuleAndFullConf() {
        assertEquals(
            SourceFormat.LOON_PLUGIN,
            FormatSniffer.sniff(loonAdBlock, "adblock.plugin").format,
        )
        assertEquals(
            SourceFormat.LOON_PLUGIN,
            FormatSniffer.sniff(loonHttpDns).format,
        )
        assertEquals(
            SourceFormat.SURGE_MODULE,
            FormatSniffer.sniff(surgeAdBlock, "adblock.sgmodule").format,
        )
        assertEquals(
            SourceFormat.SURGE_MODULE,
            FormatSniffer.sniff(surgeMinimal, "minimal.sgmodule").format,
        )
        // 完整 .conf 不得被抢判为插件 / 模块。
        val fullConf = """
            [General]
            dns-server = system
            [Proxy]
            HK = Shadowsocks, hk.example.com, 443, aes-128-gcm, "pw"
            [Rule]
            FINAL,DIRECT
            [Script]
            cron "0 8 * * *" script-path=https://example.com/cron.js
        """.trimIndent()
        assertEquals(SourceFormat.LOON_INI, FormatSniffer.sniff(fullConf).format)
        // 单个 [Rule] 裸片段保持既有判定，不抢判。
        assertEquals(
            SourceFormat.LOON_INI,
            FormatSniffer.sniff("[Rule]\nDOMAIN-SUFFIX,example.com,DIRECT").format,
        )
    }

    // ------------------------------------------------------------ Loon 插件

    @Test
    fun loonAdBlockConvertsRulesRuleSetsAndCountsSkipped() {
        val result = importer.importConfig(
            loonAdBlock, ImportOptions(sourceName = "adblock.plugin"),
        )
        assertTrue(result.isSuccess)
        assertEquals("loon-plugin", result.sourceFormat)
        val config = result.config!!
        assertEquals("AdBlock 示例", config.metadata.name)

        assertEquals(
            listOf(
                "DOMAIN-SUFFIX,ads.example.com,REJECT",
                "DOMAIN-KEYWORD,tracking,REJECT",
                "DOMAIN,metrics.example.net,REJECT",
                "IP-CIDR,198.51.100.0/24,REJECT",
            ),
            config.rules.take(4).map { "${it.type},${it.payload},${it.policy}" },
        )
        assertEquals(listOf("no-resolve"), config.rules[3].options)

        // DOMAIN-SET -> domain behavior，RULE-SET -> classical behavior。
        assertEquals(2, config.ruleSets.size)
        assertEquals(RuleSetBehavior.DOMAIN, config.ruleSets[0].behavior)
        assertEquals(RuleSetBehavior.CLASSICAL, config.ruleSets[1].behavior)
        assertEquals("https://example.com/rules/ad-domains.list", config.ruleSets[0].url)
        val ruleSetRules = config.rules.filter { it.type == "RULE-SET" }
        assertEquals(
            config.ruleSets.map { it.name },
            ruleSetRules.map { it.payload },
        )
        assertTrue(ruleSetRules.all { it.policy == "REJECT" })

        // 被跳过的段按类型计数：Rewrite 2 / Script 1 / MITM 主机名 2。
        assertEquals(
            mapOf("rewrite" to 2, "script" to 1, "mitm" to 2),
            result.lossReport.skippedSectionCounts(),
        )
        assertEquals("2", config.metadata.extensions["plugin.skipped.rewrite"])
        assertTrue(
            result.lossReport.summaryLines().any { it.contains("等 2 条") },
        )
    }

    @Test
    fun loonHttpDnsNormalizesAliasesAndHosts() {
        val result = importer.importConfig(
            loonHttpDns, ImportOptions(sourceName = "block-httpdns.lpx"),
        )
        assertTrue(result.isSuccess)
        val config = result.config!!
        assertEquals(
            listOf(
                RuleSpec("NETWORK", "UDP", "REJECT"),
                RuleSpec("DST-PORT", "80/443", "REJECT"),
                RuleSpec(
                    "AND",
                    "((DOMAIN-SUFFIX,doh.example.com),(NETWORK,UDP))",
                    "REJECT",
                ),
                RuleSpec("USER-AGENT", "ExampleApp*", "REJECT"),
            ),
            config.rules,
        )
        // 纯 IP 的 [Host] 写入 dns.hosts，非 IP 映射记入跳过计数。
        assertEquals(mapOf("doh.example.com" to "192.0.2.53"), config.dns.hosts)
        assertEquals(mapOf("host" to 1), result.lossReport.skippedSectionCounts())
    }

    @Test
    fun loonStreamingDedupesAndKeepsMatchLast() {
        val result = importer.importConfig(
            loonStreaming, ImportOptions(sourceName = "streaming.plugin"),
        )
        assertTrue(result.isSuccess)
        val rules = result.config!!.rules
        assertEquals(4, rules.size)
        assertEquals(RuleSpec("MATCH", "", "PROXY"), rules.last())
        assertEquals(listOf("no-resolve"), rules[2].options)
        assertTrue(
            result.lossReport.items.any { it.code == "plugin.rule.duplicate" },
        )
    }

    // ------------------------------------------------------------ Surge 模块

    @Test
    fun surgeModuleSubstitutesArgumentDefaultsAndCountsSkipped() {
        val result = importer.importConfig(
            surgeAdBlock, ImportOptions(sourceName = "adblock.sgmodule"),
        )
        assertTrue(result.isSuccess)
        assertEquals("surge-module", result.sourceFormat)
        val config = result.config!!
        assertEquals(
            RuleSpec("DOMAIN-SUFFIX", "ads.example.org", "REJECT"),
            config.rules[0],
        )
        assertEquals(1, config.ruleSets.size)
        assertEquals(RuleSetBehavior.CLASSICAL, config.ruleSets.single().behavior)
        val ruleSetRule = config.rules.single { it.type == "RULE-SET" }
        assertEquals(listOf("no-resolve"), ruleSetRule.options)

        assertEquals(
            mapOf(
                "url-rewrite" to 1,
                "header-rewrite" to 1,
                "body-rewrite" to 1,
                "map-local" to 1,
                "script" to 1,
                "mitm" to 2,
            ),
            result.lossReport.skippedSectionCounts(),
        )
    }

    @Test
    fun surgeMinimalDropsUnresolvedPlaceholderAndUnknownType() {
        val result = importer.importConfig(
            surgeMinimal, ImportOptions(sourceName = "minimal.sgmodule"),
        )
        assertTrue(result.isSuccess)
        val config = result.config!!
        assertEquals(
            listOf(
                "SRC-IP-CIDR,192.0.2.0/24,DIRECT",
                "IP-CIDR6,2001:db8::/32,REJECT",
                "PROCESS-NAME,ExampleBrowser,PROXY",
                "DOMAIN-SUFFIX,example.com,REJECT",
            ),
            config.rules.map { "${it.type},${it.payload},${it.policy}" },
        )
        // 无默认值占位与未知类型都记 DROPPED，不静默丢弃；
        // extended-matching 选项丢弃但规则保留。
        val codes = result.lossReport.countByCode()
        assertEquals(1, codes["plugin.rule.argument-unresolved"])
        assertEquals(1, codes["plugin.rule.unsupported-type"])
        assertEquals(1, codes["plugin.rule.option-dropped"])
        assertEquals(mapOf("mitm" to 1), result.lossReport.skippedSectionCounts())
        assertTrue(config.ruleSets.isEmpty())
    }

    // ------------------------------------------------------------ 合并与渲染

    @Test
    fun mergeIntoInsertsBeforeMatchAndRendersMihomoYaml() {
        val base = QingyuConfig(
            proxyGroups = listOf(
                ProxyGroupSpec(name = "PROXY", proxies = listOf("DIRECT")),
            ),
            rules = listOf(
                RuleSpec("DOMAIN-SUFFIX", "example.internal", "DIRECT"),
                RuleSpec("MATCH", "", "PROXY"),
            ),
        )
        val imported = importer.importConfig(
            loonAdBlock, ImportOptions(sourceName = "adblock.plugin"),
        ).config!!
        val merged = importer.mergeInto(base, imported)
        val rules = merged.config.rules
        // 插件规则在 MATCH 之前，MATCH 仍是最后一条。
        assertEquals(RuleSpec("MATCH", "", "PROXY"), rules.last())
        assertEquals("DOMAIN-SUFFIX", rules[1].type)
        assertEquals(2, merged.config.ruleSets.size)

        // 合并结果可渲染为 mihomo YAML：规则与 rule-providers 齐全，
        // 且没有因策略不存在而丢规则的损失。
        val rendered = MihomoAdapter().render(merged.config)
        assertTrue(rendered.isSuccess)
        val yaml = rendered.content!!
        assertTrue(yaml.contains("rule-providers:"))
        assertTrue(yaml.contains("DOMAIN-SUFFIX,ads.example.com,REJECT"))
        assertTrue(yaml.contains("MATCH,PROXY"))
        assertFalse(
            rendered.lossReport.items.any { it.code == "rule.policy" },
        )
    }

    @Test
    fun mergeIntoDropsPluginMatchAndRenamesConflictingRuleSet() {
        val imported = importer.importConfig(
            loonStreaming, ImportOptions(sourceName = "streaming.plugin"),
        ).config!!
        val base = QingyuConfig(
            proxyGroups = listOf(
                ProxyGroupSpec(name = "PROXY", proxies = listOf("DIRECT")),
            ),
            rules = listOf(RuleSpec("MATCH", "", "DIRECT")),
        )
        val merged = importer.mergeInto(base, imported)
        assertEquals(
            listOf("DOMAIN-SUFFIX", "DOMAIN-SUFFIX", "GEOIP", "MATCH"),
            merged.config.rules.map { it.type },
        )
        assertEquals("DIRECT", merged.config.rules.last().policy)
        assertTrue(
            merged.lossReport.items.any { it.code == "plugin.merge.match-dropped" },
        )
    }

    // ------------------------------------------------------------ 入口与失败

    @Test
    fun loonImporterDelegatesPluginInput() {
        val loonImporter = LoonImporter()
        assertTrue(loonImporter.canImport(loonAdBlock, "adblock.plugin"))
        val result = loonImporter.importConfig(
            loonAdBlock, ImportOptions(sourceName = "adblock.plugin"),
        )
        assertTrue(result.isSuccess)
        assertEquals("loon-plugin", result.sourceFormat)
        assertNotNull(result.config)
        assertEquals(
            mapOf("rewrite" to 2, "script" to 1, "mitm" to 2),
            result.lossReport.skippedSectionCounts(),
        )
    }

    @Test
    fun unrecognizedAndStrictModes() {
        val unknown = importer.importConfig("[General]\ndns-server = system")
        assertNull(unknown.config)
        assertTrue(
            unknown.validation.errors.any {
                it.code == "plugin-module.unrecognized"
            },
        )
        val strict = importer.importConfig(
            loonAdBlock,
            ImportOptions(strict = true, sourceName = "adblock.plugin"),
        )
        assertFalse(strict.isSuccess)
        assertTrue(
            strict.validation.errors.any { it.code == "import.strict-loss" },
        )
        assertTrue(importer.canImport(surgeAdBlock, "adblock.sgmodule"))
        assertFalse(importer.canImport("proxies:\n  - name: a", "a.yaml"))
    }
}
