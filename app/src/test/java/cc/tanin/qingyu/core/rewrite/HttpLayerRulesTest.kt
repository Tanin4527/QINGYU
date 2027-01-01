package cc.tanin.qingyu.core.rewrite

import cc.tanin.qingyu.core.adapter.HttpLayerSupport
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.engine.MihomoAdapter
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MITM-156：解密后能力——reject-tinygif/200、reject-dict/array 等
 * 响应伪造，USER-AGENT / URL-REGEX 规则在明文 HTTP 与白名单解密
 * HTTPS 上命中、非白名单 HTTPS 不命中；转换器（MihomoAdapter）
 * 不再把这些条目报为跳过 / 丢弃，不支持的边界（非法正则、未知
 * 策略、非白名单 HTTPS 无伪造体）仍提示。样例一律 example.com。
 */
class HttpLayerRulesTest {

    private fun request(
        url: String = "http://api.example.com/v1/items",
        ua: String? = "ExampleApp/1.0 (TwitterBot)",
    ): HttpRequestHead = HttpRequestHead(
        method = "GET",
        url = url,
        headers = buildList {
            add(HttpHeader("Host", "api.example.com"))
            if (ua != null) add(HttpHeader("User-Agent", ua))
        },
    )

    private fun engine(
        httpRules: List<HttpLayerRule>,
        hosts: List<String> = emptyList(),
        enabled: Boolean = true,
    ): RewriteEngine = RewriteEngine(
        enabled = enabled,
        httpLayerRules = httpRules,
        decryptedHosts = MitmDecryptedHosts(hosts),
    )

    // ---------------------------------------------------- 响应伪造

    @Test
    fun rejectFamilyPoliciesMapToLocalResponses() {
        val cases = listOf(
            "REJECT" to (404 to ""),
            "REJECT-200" to (200 to ""),
            "reject-200" to (200 to ""),
            "REJECT-DICT" to (200 to "{}"),
            "REJECT-ARRAY" to (200 to "[]"),
            "REJECT-DICT-NO-DROP" to (200 to "{}"),
        )
        for ((policy, expected) in cases) {
            val outcome = engine(
                listOf(HttpLayerRule(HttpLayerRuleType.USER_AGENT, "*Twitter*", policy)),
            ).process(request())
            val response = outcome as RewriteOutcome.LocalResponse
            assertEquals(policy, expected.first, response.status)
            assertEquals(policy, expected.second, String(response.body, Charsets.UTF_8))
            assertEquals(policy, response.body.size.toString(), response.header("Content-Length"))
        }
    }

    @Test
    fun rejectTinygifAndImgAndVideo() {
        for (policy in listOf("REJECT-TINYGIF", "reject-tinygif", "REJECT-IMG", "REJECT-IMG-NO-DROP")) {
            val response = engine(
                listOf(HttpLayerRule(HttpLayerRuleType.URL_REGEX, "ads\\.example\\.com", policy)),
            ).process(request(url = "http://ads.example.com/banner")) as RewriteOutcome.LocalResponse
            assertEquals(policy, 200, response.status)
            assertEquals(policy, "image/gif", response.header("Content-Type"))
            assertEquals(policy, 43, response.body.size)
            assertEquals(policy, "GIF89a", String(response.body.copyOfRange(0, 6), Charsets.US_ASCII))
        }
        val video = engine(
            listOf(HttpLayerRule(HttpLayerRuleType.USER_AGENT, "*", "REJECT-VIDEO")),
        ).process(request()) as RewriteOutcome.LocalResponse
        assertEquals(200, video.status)
        assertEquals("video/mp4", video.header("Content-Type"))
        assertEquals(0, video.body.size)
    }

    @Test
    fun rejectDropAndUnknownPolicyAreNotForged() {
        assertNull(RejectKind.fromPolicy("REJECT-DROP"))
        assertNull(RejectKind.fromPolicy("PROXY"))
        val outcome = engine(
            listOf(HttpLayerRule(HttpLayerRuleType.USER_AGENT, "*", "REJECT-DROP")),
        ).process(request())
        assertEquals("REJECT-DROP", (outcome as RewriteOutcome.PolicyDecision).policy)
    }

    // ---------------------------------------------------- USER-AGENT

    @Test
    fun userAgentWildcardMatchesOnHttpOnlyWhenPresent() {
        val rule = HttpLayerRule(HttpLayerRuleType.USER_AGENT, "*twitter*", "DIRECT")
        val hit = engine(listOf(rule)).process(request())
        assertEquals("DIRECT", (hit as RewriteOutcome.PolicyDecision).policy)
        assertSame(rule, hit.rule)

        val miss = engine(listOf(rule)).process(request(ua = "ExampleApp/1.0"))
        assertTrue(miss is RewriteOutcome.PassThrough)

        val noUa = engine(listOf(rule)).process(request(ua = null))
        assertTrue(noUa is RewriteOutcome.PassThrough)
    }

    // ---------------------------------------------------- URL-REGEX

    @Test
    fun urlRegexMatchesFullUrlOnHttp() {
        val rule = HttpLayerRule(
            HttpLayerRuleType.URL_REGEX,
            "^http://ads\\.example\\.com/banner\\?id=\\d+",
            "REJECT-200",
        )
        val hit = engine(listOf(rule)).process(request(url = "http://ads.example.com/banner?id=42"))
        assertEquals(200, (hit as RewriteOutcome.LocalResponse).status)
        val miss = engine(listOf(rule)).process(request(url = "http://ads.example.com/other"))
        assertTrue(miss is RewriteOutcome.PassThrough)
    }

    @Test
    fun invalidUrlRegexNeverMatchesAndIsFlagged() {
        val rule = HttpLayerRule(HttpLayerRuleType.URL_REGEX, "([invalid", "REJECT")
        assertFalse(rule.isValid)
        assertTrue(engine(listOf(rule)).process(request()) is RewriteOutcome.PassThrough)
        assertFalse(HttpLayerSupport.isValidRulePayload("URL-REGEX", "([invalid"))
    }

    @Test
    fun ruleLineParsingKeepsCommasInUrlRegex() {
        val ua = HttpLayerRule.fromRuleLine("USER-AGENT,*Twitter*,Proxy")!!
        assertEquals(HttpLayerRuleType.USER_AGENT, ua.type)
        assertEquals("*Twitter*", ua.pattern)
        assertEquals("Proxy", ua.policy)

        val url = HttpLayerRule.fromRuleLine("URL-REGEX,^https://ads\\.example\\.com/(a,b),REJECT")!!
        assertEquals("^https://ads\\.example\\.com/(a,b)", url.pattern)
        assertEquals("REJECT", url.policy)

        assertNull(HttpLayerRule.fromRuleLine("DOMAIN,example.com,DIRECT"))
        assertNull(HttpLayerRule.fromRuleLine("USER-AGENT,only-two"))
    }

    // ---------------------------------------------------- HTTPS 白名单

    @Test
    fun httpsOnlyMatchesWhitelistedDecryptedHosts() {
        val rule = HttpLayerRule(HttpLayerRuleType.USER_AGENT, "*Twitter*", "REJECT-TINYGIF")
        val https = request(url = "https://api.example.com/v1/items")

        // 未配置白名单：HTTPS 透传（与 RW-154 行为一致）。
        assertTrue(engine(listOf(rule)).process(https) is RewriteOutcome.PassThrough)
        // 白名单不含该主机：透传。
        assertTrue(
            engine(listOf(rule), hosts = listOf("other.example.com")).process(https)
                is RewriteOutcome.PassThrough,
        )
        // 精确主机命中：伪造 tinygif。
        val hit = engine(listOf(rule), hosts = listOf("api.example.com")).process(https)
        assertEquals("image/gif", (hit as RewriteOutcome.LocalResponse).header("Content-Type"))
        // 子域通配命中子域、不含裸域。
        assertTrue(
            engine(listOf(rule), hosts = listOf("*.example.com")).process(https)
                is RewriteOutcome.LocalResponse,
        )
        assertTrue(
            engine(listOf(rule), hosts = listOf("*.example.com"))
                .process(request(url = "https://example.com/")) is RewriteOutcome.PassThrough,
        )
        // 排除项优先。
        assertTrue(
            engine(listOf(rule), hosts = listOf("*.example.com", "-api.example.com"))
                .process(https) is RewriteOutcome.PassThrough,
        )
    }

    @Test
    fun urlRegexAndRewriteRejectApplyOnWhitelistedHttps() {
        val urlRule = HttpLayerRule(
            HttpLayerRuleType.URL_REGEX,
            "^https://ads\\.example\\.com/",
            "REJECT-DICT",
        )
        val hit = engine(listOf(urlRule), hosts = listOf("ads.example.com"))
            .process(request(url = "https://ads.example.com/x"))
        assertEquals("{}", String((hit as RewriteOutcome.LocalResponse).body, Charsets.UTF_8))

        val rewrite = RewriteEngine(
            rules = listOf(
                CompiledRewriteRule(
                    source = RewriteSource.MANUAL,
                    rawLine = "^https://ads\\.example\\.com/ reject-200",
                    urlPattern = Regex("^https://ads\\.example\\.com/"),
                    action = RewriteAction.Reject(RejectKind.OK_EMPTY),
                ),
            ),
            enabled = true,
            decryptedHosts = MitmDecryptedHosts(listOf("ads.example.com")),
        )
        assertEquals(
            200,
            (rewrite.process(request(url = "https://ads.example.com/x"))
                as RewriteOutcome.LocalResponse).status,
        )
        assertTrue(
            rewrite.process(request(url = "https://other.example.com/x"))
                is RewriteOutcome.PassThrough,
        )
    }

    @Test
    fun disabledEnginePassesThroughHttpLayerRules() {
        val req = request()
        val outcome = engine(
            listOf(HttpLayerRule(HttpLayerRuleType.USER_AGENT, "*", "REJECT")),
            enabled = false,
        ).process(req)
        assertSame(req, (outcome as RewriteOutcome.PassThrough).request)
    }

    @Test
    fun firstHttpLayerRuleWinsAndDecisionSurvivesRewrite() {
        val rules = listOf(
            HttpLayerRule(HttpLayerRuleType.USER_AGENT, "*Twitter*", "PROXY"),
            HttpLayerRule(HttpLayerRuleType.USER_AGENT, "*", "REJECT"),
        )
        val outcome = engine(rules).process(request())
        assertEquals("PROXY", (outcome as RewriteOutcome.PolicyDecision).policy)

        val withRewrite = RewriteEngine(
            rules = listOf(
                CompiledRewriteRule(
                    source = RewriteSource.MANUAL,
                    rawLine = "^http://api\\.example\\.com/ request-header X-Rewrite on",
                    urlPattern = Regex("^http://api\\.example\\.com/"),
                    action = RewriteAction.RequestHeader(HeaderOp.SET, "X-Rewrite", "on"),
                ),
            ),
            enabled = true,
            httpLayerRules = rules,
        )
        val forwarded = withRewrite.process(request()) as RewriteOutcome.Forward
        assertEquals("PROXY", forwarded.policy)
        assertEquals("on", forwarded.request.header("X-Rewrite"))
    }

    // ---------------------------------------------------- 转换器

    private fun config(rules: List<RuleSpec>): QingyuConfig = QingyuConfig(
        proxies = listOf(
            ProxySpec.Shadowsocks(
                name = "JP-1",
                server = "jp1.example.com",
                port = 8388,
                cipher = "aes-128-gcm",
                password = "example-password",
            ),
        ),
        proxyGroups = listOf(
            ProxyGroupSpec(name = "PROXY", type = ProxyGroupType.SELECT, proxies = listOf("JP-1")),
        ),
        rules = rules,
    )

    @Test
    fun converterNoLongerDropsHttpLayerEntries() {
        val result = MihomoAdapter().render(
            config(
                listOf(
                    RuleSpec("USER-AGENT", "*Twitter*", "PROXY"),
                    RuleSpec("URL-REGEX", "^https://ads\\.example\\.com", "REJECT"),
                    RuleSpec("DOMAIN-SUFFIX", "ads.example.com", "REJECT-TINYGIF"),
                    RuleSpec("DOMAIN-SUFFIX", "empty.example.com", "REJECT-200"),
                    RuleSpec("MATCH", "", "PROXY"),
                ),
            ),
        )
        val yaml = result.content!!
        // 不再报跳过 / 丢弃：无 DROPPED / UNSUPPORTED。
        assertFalse(result.lossReport.hasBlockingLoss)
        assertTrue(result.lossReport.items.none { it.severity == LossSeverity.DROPPED })
        // HTTP 层条目以 INFO / APPROXIMATED 说明边界，并可按 code 取出。
        assertEquals(4, result.lossReport.httpLayerItems().size)
        assertTrue(
            result.lossReport.items.any {
                it.code == LossReport.HTTP_LAYER_RULE_CODE && it.severity == LossSeverity.INFO
            },
        )
        assertTrue(
            result.lossReport.items.any {
                it.code == LossReport.HTTP_LAYER_POLICY_CODE &&
                    it.severity == LossSeverity.APPROXIMATED
            },
        )
        // mihomo rules 里没有内核不支持的行；原文以注释保留；
        // reject 家族策略在 mihomo 侧折叠为 REJECT 兜底。
        assertFalse(yaml.contains("- \"USER-AGENT"))
        assertFalse(yaml.contains("- \"URL-REGEX"))
        assertTrue(yaml.contains("# qingyu-http-layer: USER-AGENT,*Twitter*,PROXY"))
        assertTrue(yaml.contains("# qingyu-http-layer: URL-REGEX,^https://ads\\.example\\.com,REJECT"))
        assertTrue(yaml.contains("- \"DOMAIN-SUFFIX,ads.example.com,REJECT\""))
        assertTrue(yaml.contains("- \"DOMAIN-SUFFIX,empty.example.com,REJECT\""))
        assertTrue(yaml.contains("非白名单 HTTPS 不命中"))
    }

    @Test
    fun converterStillFlagsUnsupportedBoundaries() {
        val adapter = MihomoAdapter()
        val invalid = adapter.render(
            config(listOf(RuleSpec("URL-REGEX", "([invalid", "REJECT"))),
        )
        assertTrue(
            invalid.lossReport.items.any {
                it.severity == LossSeverity.DROPPED && it.code == "rule.payload"
            },
        )
        assertTrue(adapter.validate(config(listOf(RuleSpec("URL-REGEX", "([invalid", "REJECT"))))
            .issues.any { it.code == "rule.payload" })

        val unknownPolicy = adapter.render(
            config(listOf(RuleSpec("USER-AGENT", "*Twitter*", "NO-SUCH-GROUP"))),
        )
        assertTrue(
            unknownPolicy.lossReport.items.any {
                it.severity == LossSeverity.DROPPED && it.code == "rule.policy"
            },
        )
        // 合法的 HTTP 层条目 validate 不再警告丢弃。
        val ok = adapter.validate(
            config(
                listOf(
                    RuleSpec("USER-AGENT", "*Twitter*", "PROXY"),
                    RuleSpec("URL-REGEX", "^https://ads\\.example\\.com", "REJECT-TINYGIF"),
                ),
            ),
        )
        assertTrue(ok.issues.none { it.code == "rule.type" })
    }
}
