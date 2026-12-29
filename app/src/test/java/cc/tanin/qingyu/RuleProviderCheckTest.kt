package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.MihomoApiClient
import cc.tanin.qingyu.core.engine.MihomoRuleProvider
import cc.tanin.qingyu.core.engine.RuleProvidersSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RULE-64 · 规则集静默失效检测单元测试：
 * - parseRuleProvidersSummary：正常 ruleCount、零规则名单、全 0 告警、异常字段容错；
 * - isLikelyHtmlChallenge：Cloudflare / HTML 挑战页识别，合法 YAML / 文本 / JSON 不误报。
 * 样例一律使用 example.com / example.invalid 占位，不含任何真实订阅或密钥。
 */
class RuleProviderCheckTest {

    private val client = MihomoApiClient("http://127.0.0.1:9090") { "example-secret" }

    // ============================================================ /providers/rules 解析

    @Test
    fun parseRuleProvidersSummaryReadsNormalRuleCounts() {
        val summary = client.parseRuleProvidersSummary(
            """
            {"providers":{
              "reject":{"name":"reject","type":"Rule","vehicleType":"HTTP","behavior":"domain","ruleCount":128,"updatedAt":"2026-12-29T00:00:00Z"},
              "direct":{"name":"direct","type":"Rule","vehicleType":"HTTP","behavior":"classical","ruleCount":42,"updatedAt":"2026-12-29T00:00:00Z"}
            }}
            """.trimIndent(),
        )
        // 按名称排序，输出稳定
        assertEquals(listOf("direct", "reject"), summary.providers.map { it.name })
        assertEquals(42, summary.providers[0].ruleCount)
        assertEquals(128, summary.providers[1].ruleCount)
        assertEquals("HTTP", summary.providers[0].vehicleType)
        assertEquals("domain", summary.providers[1].behavior)
        assertEquals(170, summary.totalRuleCount)
        assertEquals(emptyList<String>(), summary.zeroRuleProviders)
        assertFalse(summary.isAllZero)
    }

    @Test
    fun parseRuleProvidersSummaryListsZeroRuleProviders() {
        val summary = client.parseRuleProvidersSummary(
            """
            {"providers":{
              "ok":{"name":"ok","ruleCount":10},
              "empty":{"name":"empty","ruleCount":0}
            }}
            """.trimIndent(),
        )
        assertEquals(listOf("empty"), summary.zeroRuleProviders)
        assertEquals(10, summary.totalRuleCount)
        assertFalse(summary.isAllZero)
    }

    @Test
    fun parseRuleProvidersSummaryFlagsAllZeroAsAlert() {
        val summary = client.parseRuleProvidersSummary(
            """
            {"providers":{
              "a":{"name":"a","ruleCount":0},
              "b":{"name":"b","ruleCount":0}
            }}
            """.trimIndent(),
        )
        assertEquals(listOf("a", "b"), summary.zeroRuleProviders)
        assertEquals(0, summary.totalRuleCount)
        assertTrue(summary.isAllZero)
    }

    @Test
    fun parseRuleProvidersSummaryTreatsMissingOrInvalidRuleCountAsZero() {
        val summary = client.parseRuleProvidersSummary(
            """
            {"providers":{
              "missing":{"name":"missing"},
              "stringy":{"name":"stringy","ruleCount":"12"},
              "negative":{"name":"negative","ruleCount":-3},
              "fine":{"name":"fine","ruleCount":7}
            }}
            """.trimIndent(),
        )
        assertEquals(listOf("missing", "negative", "stringy"), summary.zeroRuleProviders)
        assertEquals(7, summary.totalRuleCount)
        assertFalse(summary.isAllZero)
    }

    @Test
    fun parseRuleProvidersSummaryHandlesEmptyAndMalformedBodies() {
        assertEquals(RuleProvidersSummary(), client.parseRuleProvidersSummary(""))
        assertEquals(RuleProvidersSummary(), client.parseRuleProvidersSummary("not json"))
        assertEquals(RuleProvidersSummary(), client.parseRuleProvidersSummary("""{"providers":{}}"""))
        assertEquals(RuleProvidersSummary(), client.parseRuleProvidersSummary("""{"mode":"rule"}"""))
        // 无 provider 不是「全零失效」，不误报
        assertFalse(client.parseRuleProvidersSummary("""{"providers":{}}""").isAllZero)
    }

    @Test
    fun parseRuleProvidersSummaryAcceptsArrayForm() {
        val summary = client.parseRuleProvidersSummary(
            """{"providers":[{"name":"one","ruleCount":3},{"name":"two","ruleCount":0}]}""",
        )
        assertEquals(
            listOf(
                MihomoRuleProvider(name = "one", ruleCount = 3),
                MihomoRuleProvider(name = "two", ruleCount = 0),
            ),
            summary.providers,
        )
        assertEquals(listOf("two"), summary.zeroRuleProviders)
    }

    // ============================================================ HTML 挑战页识别

    @Test
    fun isLikelyHtmlChallengeDetectsHtmlAndCloudflarePages() {
        assertTrue(
            client.isLikelyHtmlChallenge(
                "<!DOCTYPE html><html lang=\"en\"><head><title>Just a moment...</title></head>" +
                    "<body><div class=\"cf-challenge\"></div></body></html>",
            ),
        )
        assertTrue(client.isLikelyHtmlChallenge("<html><head><title>Attention Required! | Cloudflare</title></head></html>"))
        assertTrue(
            client.isLikelyHtmlChallenge(
                "  \n<!doctype html>\n<html><body>Checking your browser before accessing example.com</body></html>",
            ),
        )
        assertTrue(
            client.isLikelyHtmlChallenge(
                "<script src=\"https://example.com/cdn-cgi/challenge-platform/scripts/jsd/main.js\"></script>",
            ),
        )
        assertTrue(client.isLikelyHtmlChallenge("\uFEFF<html><body>_cf_chl_opt</body></html>"))
    }

    @Test
    fun isLikelyHtmlChallengeDoesNotFlagValidYamlTextOrJson() {
        // 合法 YAML 规则集（payload 形式）
        assertFalse(
            client.isLikelyHtmlChallenge(
                "payload:\n  - '+.example.com'\n  - '+.example.invalid'\n",
            ),
        )
        // 文本规则列表
        assertFalse(
            client.isLikelyHtmlChallenge(
                "DOMAIN-SUFFIX,example.com\nDOMAIN-KEYWORD,html\nIP-CIDR,192.0.2.0/24,no-resolve\n",
            ),
        )
        // 正文中间偶然出现 <html> 字样（如注释）不误报
        assertFalse(
            client.isLikelyHtmlChallenge(
                "# rules for <html> related domains\npayload:\n  - DOMAIN-SUFFIX,example.com\n",
            ),
        )
        // JSON 响应
        assertFalse(client.isLikelyHtmlChallenge("""{"providers":{"a":{"ruleCount":1}}}"""))
        // 空 / 空白
        assertFalse(client.isLikelyHtmlChallenge(""))
        assertFalse(client.isLikelyHtmlChallenge("   \n  "))
        assertFalse(client.isLikelyHtmlChallenge(null))
    }
}
