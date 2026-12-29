package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.transform.RuleNormalizer
import cc.tanin.qingyu.core.adapter.transform.TransformPipeline
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyProviderSpec
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSetSpec
import cc.tanin.qingyu.core.model.RuleSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A-04 转换管线测试：规则归一化、假节点过滤、纯中文订阅防串组、
 * 去重保序、连续执行两次结构 / 字节级幂等、订阅顺序无关。
 * 样例一律使用 example.com / example.invalid 占位，不含真实凭据。
 */
class TransformPipelineTest {

    private fun node(name: String): ProxySpec =
        ProxySpec.Trojan(name = name, server = "node.example.com", port = 443)

    // ============================================================ RuleNormalizer

    @Test fun ruleAliasesAreUnified() {
        val result = RuleNormalizer.normalize(
            listOf(
                RuleSpec(type = "DEST-PORT", payload = "443", policy = "PROXY"),
                RuleSpec(type = "domain_suffix", payload = "Example.COM.", policy = "DIRECT"),
                RuleSpec(type = "MATCH", policy = "PROXY"),
            ),
        )
        assertEquals(
            listOf(
                RuleSpec(type = "DST-PORT", payload = "443", policy = "PROXY"),
                RuleSpec(type = "DOMAIN-SUFFIX", payload = "example.com", policy = "DIRECT"),
                RuleSpec(type = "FINAL", policy = "PROXY"),
            ),
            result.rules,
        )
        assertTrue(result.lossReport.items.any { it.code == "rule.type.alias" })
        assertEquals("DST-PORT", RuleNormalizer.normalizeType("dest-port"))
        assertEquals("FINAL", RuleNormalizer.normalizeType("MATCH"))
    }

    @Test fun ruleDedupeKeepsFirstOccurrenceOrder() {
        val result = RuleNormalizer.normalize(
            listOf(
                RuleSpec(type = "DOMAIN-SUFFIX", payload = "b.example.com", policy = "PROXY"),
                RuleSpec(type = "DOMAIN-SUFFIX", payload = "a.example.com", policy = "PROXY"),
                // 与第一条归一后完全相同（别名 / 大小写差异），应去重且不重排。
                RuleSpec(type = "domain-suffix", payload = "B.EXAMPLE.COM", policy = "PROXY"),
                RuleSpec(type = "FINAL", policy = "DIRECT"),
            ),
        )
        assertEquals(
            listOf("b.example.com", "a.example.com", ""),
            result.rules.map { it.payload },
        )
        assertTrue(result.lossReport.items.any { it.code == "rule.duplicate" })
    }

    @Test fun abnormalRulesAreDroppedIntoLossReport() {
        val result = RuleNormalizer.normalize(
            listOf(
                RuleSpec(type = "", payload = "example.com", policy = "PROXY"),
                RuleSpec(type = "DOMAIN", payload = "", policy = "PROXY"),
                RuleSpec(type = "DOMAIN", payload = "example.com", policy = ""),
                RuleSpec(type = "DST-PORT", payload = "99999", policy = "PROXY"),
                RuleSpec(type = "NETWORK", payload = "SCTP", policy = "PROXY"),
                RuleSpec(type = "DOMAIN", payload = "ok.example.com", policy = "PROXY"),
            ),
        )
        assertEquals(1, result.rules.size)
        val dropped = result.lossReport.bySeverity(LossSeverity.DROPPED)
        assertEquals(5, dropped.size)
        assertTrue(result.lossReport.hasBlockingLoss)
    }

    @Test fun unknownRuleTypeIsKeptAndReported() {
        val result = RuleNormalizer.normalize(
            listOf(RuleSpec(type = "FUTURE-RULE", payload = "x", policy = "PROXY")),
        )
        assertEquals(1, result.rules.size)
        assertEquals("FUTURE-RULE", result.rules[0].type)
        assertTrue(
            result.lossReport.items.any {
                it.code == "rule.type.unknown" && it.severity == LossSeverity.UNSUPPORTED
            },
        )
    }

    @Test fun multiPortExpandsAndLogicSubRuleAliasNormalizes() {
        val result = RuleNormalizer.normalize(
            listOf(
                RuleSpec(type = "DEST-PORT", payload = "80,443", policy = "PROXY"),
                RuleSpec(
                    type = "AND",
                    payload = "((NETWORK,UDP),(DEST-PORT,443))",
                    policy = "REJECT",
                ),
            ),
        )
        assertEquals(
            listOf(
                RuleSpec(type = "DST-PORT", payload = "80", policy = "PROXY"),
                RuleSpec(type = "DST-PORT", payload = "443", policy = "PROXY"),
                RuleSpec(
                    type = "AND",
                    payload = "((NETWORK,UDP),(DST-PORT,443))",
                    policy = "REJECT",
                ),
            ),
            result.rules,
        )
    }

    @Test fun finalIsMovedToEndAndOnlyFirstKept() {
        val result = RuleNormalizer.normalize(
            listOf(
                RuleSpec(type = "MATCH", policy = "PROXY"),
                RuleSpec(type = "DOMAIN", payload = "example.com", policy = "DIRECT"),
                RuleSpec(type = "FINAL", policy = "DIRECT"),
            ),
        )
        assertEquals(listOf("DOMAIN", "FINAL"), result.rules.map { it.type })
        assertEquals("PROXY", result.rules.last().policy)
        assertTrue(result.lossReport.items.any { it.code == "rule.final.moved" })
        assertTrue(result.lossReport.items.any { it.code == "rule.final.duplicate" })
    }

    @Test fun finalPolicyMayArriveInPayload() {
        val result = RuleNormalizer.normalize(
            listOf(RuleSpec(type = "MATCH", payload = "DIRECT")),
        )
        assertEquals(listOf(RuleSpec(type = "FINAL", policy = "DIRECT")), result.rules)
    }

    // ============================================================ 假节点与去重

    @Test fun fakeInfoNodesAreFilteredEverywhere() {
        val config = QingyuConfig(
            proxies = listOf(
                node("香港 01"),
                node("剩余流量：114.53 GB"),
                node("官网：example.com"),
                ProxySpec.BuiltIn(name = "DIRECT", policy = "DIRECT"),
            ),
            proxyGroups = listOf(
                ProxyGroupSpec(
                    name = "PROXY",
                    proxies = listOf("香港 01", "剩余流量：114.53 GB", "DIRECT"),
                ),
            ),
            rules = listOf(
                RuleSpec(type = "DOMAIN", payload = "example.com", policy = "官网：example.com"),
                RuleSpec(type = "MATCH", policy = "PROXY"),
            ),
        )
        val result = TransformPipeline.transform(config)
        assertEquals(listOf("香港 01", "DIRECT"), result.config.proxies.map { it.name })
        assertEquals(listOf("香港 01", "DIRECT"), result.config.proxyGroups[0].proxies)
        assertEquals(listOf("FINAL"), result.config.rules.map { it.type })
        assertEquals(
            2,
            result.lossReport.items.count { it.code == "proxy.fake-info" },
        )
        assertTrue(TransformPipeline.isFakeInfoNodeName("距离下次重置剩余：24 天"))
        assertFalse(TransformPipeline.isFakeInfoNodeName("香港 01"))
        assertFalse(TransformPipeline.isFakeInfoNodeName("US-LA-02"))
    }

    @Test fun duplicateNamesKeepFirstAndReport() {
        val config = QingyuConfig(
            proxies = listOf(node("HK-1"), node("HK-1"), node("JP-1")),
            proxyGroups = listOf(
                ProxyGroupSpec(name = "PROXY", proxies = listOf("HK-1", "HK-1", "JP-1")),
                ProxyGroupSpec(name = "PROXY", proxies = listOf("JP-1")),
            ),
            ruleSets = listOf(
                RuleSetSpec(name = "cn", url = "https://rules.example.com/cn.yaml"),
                RuleSetSpec(name = "cn", url = "https://rules.example.com/other.yaml"),
            ),
        )
        val result = TransformPipeline.transform(config)
        assertEquals(listOf("HK-1", "JP-1"), result.config.proxies.map { it.name })
        assertEquals(1, result.config.proxyGroups.size)
        assertEquals(listOf("HK-1", "JP-1"), result.config.proxyGroups[0].proxies)
        assertEquals(1, result.config.ruleSets.size)
        assertTrue(result.lossReport.items.any { it.code == "proxy.duplicate-name" })
        assertTrue(result.lossReport.items.any { it.code == "proxy-group.duplicate-name" })
        assertTrue(result.lossReport.items.any { it.code == "rule-set.duplicate-name" })
    }

    // ============================================================ 纯中文防串组

    private fun chineseSubscriptionConfig(providerOrder: List<String>): QingyuConfig {
        val providers = providerOrder.map { name ->
            ProxyProviderSpec(
                name = name,
                url = "https://sub.example.com/" + name.hashCode() + ".yaml",
            )
        }
        return QingyuConfig(
            proxies = listOf(node("香港 01")),
            proxyGroups = listOf(
                ProxyGroupSpec(name = "甲组", use = listOf("机场甲")),
                ProxyGroupSpec(name = "乙组", use = listOf("机场乙")),
            ),
            proxyProviders = providers,
            rules = listOf(RuleSpec(type = "MATCH", policy = "甲组")),
        )
    }

    @Test fun pureChineseSubscriptionsGetDeterministicHashNames() {
        val result = TransformPipeline.transform(
            chineseSubscriptionConfig(listOf("机场甲", "机场乙")),
        )
        val names = result.config.proxyProviders.map { it.name }
        assertEquals(2, names.distinct().size)
        assertTrue(names.all { it.matches(Regex("qingyu-sub-pool-[0-9a-f]{8}")) })
        // 组引用与各自订阅同名，不串组：甲组 use 的正是机场甲改名后的名字。
        val byOriginal = result.config.proxyProviders.associateBy { it.url }
        val jia = TransformPipeline.providerNameForSubscriptionName("机场甲")
        val yi = TransformPipeline.providerNameForSubscriptionName("机场乙")
        assertEquals(listOf(jia), result.config.proxyGroups[0].use)
        assertEquals(listOf(yi), result.config.proxyGroups[1].use)
        assertTrue(byOriginal.values.map { it.name }.containsAll(listOf(jia, yi)))
        assertTrue(result.lossReport.items.any { it.code == "proxy-provider.renamed" })
        // 报告不泄露订阅 URL。
        assertFalse(result.lossReport.items.any { it.sourceItem.contains("sub.example.com") })
    }

    @Test fun subscriptionOrderSwapDoesNotCrossGroups() {
        val forward = TransformPipeline.transform(
            chineseSubscriptionConfig(listOf("机场甲", "机场乙")),
        ).config
        val reversed = TransformPipeline.transform(
            chineseSubscriptionConfig(listOf("机场乙", "机场甲")),
        ).config
        assertEquals(forward, reversed)
        assertEquals(forward.toString(), reversed.toString())
    }

    @Test fun slugCollidingSubscriptionsAreDisambiguatedDeterministically() {
        fun config(order: List<String>) = QingyuConfig(
            proxyProviders = order.map {
                ProxyProviderSpec(name = it, url = "https://sub.example.com/feed.yaml")
            },
            proxyGroups = listOf(
                ProxyGroupSpec(name = "G1", use = listOf("Hong Kong")),
                ProxyGroupSpec(name = "G2", use = listOf("hong-kong")),
            ),
        )
        val forward = TransformPipeline.transform(config(listOf("Hong Kong", "hong-kong"))).config
        val reversed = TransformPipeline.transform(config(listOf("hong-kong", "Hong Kong"))).config
        assertEquals(forward, reversed)
        val names = forward.proxyProviders.map { it.name }
        assertEquals(2, names.distinct().size)
        assertTrue(forward.proxyGroups[0].use[0] != forward.proxyGroups[1].use[0])
    }

    @Test fun ordinaryProviderNamesAreLeftAlone() {
        val config = QingyuConfig(
            proxyProviders = listOf(
                ProxyProviderSpec(name = "iKeLee", url = "https://sub.example.com/a.yaml"),
            ),
            proxyGroups = listOf(ProxyGroupSpec(name = "PROXY", use = listOf("iKeLee"))),
        )
        val result = TransformPipeline.transform(config)
        assertEquals("iKeLee", result.config.proxyProviders[0].name)
        assertEquals(listOf("iKeLee"), result.config.proxyGroups[0].use)
        assertTrue(result.lossReport.isEmpty)
    }

    // ============================================================ 幂等

    @Test fun transformIsIdempotentStructurallyAndBytewise() {
        val config = QingyuConfig(
            proxies = listOf(
                node("香港 01"),
                node("剩余流量：10 GB"),
                node("香港 01"),
                node("JP-1"),
            ),
            proxyGroups = listOf(
                ProxyGroupSpec(
                    name = "PROXY",
                    proxies = listOf("香港 01", "剩余流量：10 GB", "JP-1"),
                    use = listOf("机场乙", "机场甲"),
                ),
            ),
            proxyProviders = listOf(
                ProxyProviderSpec(name = "机场甲", url = "https://sub.example.com/a.yaml"),
                ProxyProviderSpec(name = "机场乙", url = "https://sub.example.com/b.yaml"),
            ),
            rules = listOf(
                RuleSpec(type = "DEST-PORT", payload = "80,443", policy = "PROXY"),
                RuleSpec(type = "domain-suffix", payload = "Example.com", policy = "DIRECT"),
                RuleSpec(type = "DOMAIN-SUFFIX", payload = "example.com", policy = "DIRECT"),
                RuleSpec(type = "MATCH", policy = "PROXY"),
            ),
            ruleSets = listOf(
                RuleSetSpec(name = "zeta", url = "https://rules.example.com/z.yaml"),
                RuleSetSpec(name = "alpha", url = "https://rules.example.com/a.yaml"),
            ),
            extensions = mapOf("b" to "2", "a" to "1"),
        )
        val once = TransformPipeline.transform(config)
        val twice = TransformPipeline.transform(once.config)
        assertEquals(once.config, twice.config)
        // 字节级：规范形态的文本表示连续两次完全一致。
        assertEquals(once.config.toString(), twice.config.toString())
        assertEquals(
            once.config.toString().toByteArray(Charsets.UTF_8).toList(),
            twice.config.toString().toByteArray(Charsets.UTF_8).toList(),
        )
        // 已规范的配置再跑一遍不产生新的损失条目。
        assertTrue(twice.lossReport.isEmpty)
        // 规则顺序保优先级，FINAL 在末尾；注册表集合按名排序。
        assertEquals(
            listOf("DST-PORT", "DST-PORT", "DOMAIN-SUFFIX", "FINAL"),
            once.config.rules.map { it.type },
        )
        assertEquals(listOf("alpha", "zeta"), once.config.ruleSets.map { it.name })
        assertEquals(
            once.config.proxyProviders.map { it.name }.sorted(),
            once.config.proxyProviders.map { it.name },
        )
    }

    @Test fun emptyConfigPassesThroughClean() {
        val result = TransformPipeline.transform(QingyuConfig())
        assertEquals(QingyuConfig(), result.config)
        assertTrue(result.lossReport.isEmpty)
    }

    @Test fun optionsCanDisableSteps() {
        val config = QingyuConfig(
            proxies = listOf(node("剩余流量：10 GB")),
            proxyProviders = listOf(
                ProxyProviderSpec(name = "机场甲", url = "https://sub.example.com/a.yaml"),
            ),
            rules = listOf(RuleSpec(type = "MATCH", policy = "DIRECT")),
        )
        val result = TransformPipeline.transform(
            config,
            TransformPipeline.Options(
                filterFakeInfoNodes = false,
                canonicalizeProviderNames = false,
                normalizeRules = false,
            ),
        )
        assertEquals(1, result.config.proxies.size)
        assertEquals("机场甲", result.config.proxyProviders[0].name)
        assertEquals("MATCH", result.config.rules[0].type)
    }
}
