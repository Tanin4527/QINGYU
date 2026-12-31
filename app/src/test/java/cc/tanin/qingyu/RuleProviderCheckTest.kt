package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.MihomoApiClient
import cc.tanin.qingyu.core.engine.MihomoRuleProvider
import cc.tanin.qingyu.core.engine.RuleProvidersSummary
import cc.tanin.qingyu.core.engine.isHtmlProviderContent
import cc.tanin.qingyu.core.engine.isHtmlProviderFile
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.cleanHtmlRuleProviderCaches
import cc.tanin.qingyu.core.engine.externalControllerYamlLine
import cc.tanin.qingyu.core.engine.isControllerPortFree
import cc.tanin.qingyu.core.diag.DiagLogCollapser
import cc.tanin.qingyu.core.engine.prefetchHttpRuleProviderCaches
import cc.tanin.qingyu.core.engine.prefetchHttpRuleProviders
import cc.tanin.qingyu.core.engine.rewriteRuleProvidersToFile
import cc.tanin.qingyu.core.engine.pickControllerPort
import cc.tanin.qingyu.core.engine.sanitizeRuleProvidersYaml
import cc.tanin.qingyu.core.engine.stripUnsupportedUserAgentRules
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.GeneralSettings
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSetItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * RULE-64 · 规则集静默失效检测单元测试：
 * - parseRuleProvidersSummary：正常 ruleCount、零规则名单、全 0 告警、异常字段容错；
 * - isLikelyHtmlChallenge：Cloudflare / HTML 挑战页识别，合法 YAML / 文本 / JSON 不误报。
 * 样例一律使用 example.com / example.invalid 占位，不含任何真实订阅或密钥。
 */
class RuleProviderCheckTest {

    private val client = MihomoApiClient("http://127.0.0.1:9090") { "example-secret" }

    @After
    fun restoreControllerPort() {
        // RULE-127：pickControllerPort 会改进程级 API_PORT，测后恢复默认，避免用例间串扰
        MihomoRuntime.setApiPort(MihomoRuntime.DEFAULT_API_PORT)
    }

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

    // ============================================================ RULE-111 HTML 污染拦截

    @Test
    fun isHtmlProviderContentDetectsHtmlPages() {
        assertTrue(isHtmlProviderContent("<!DOCTYPE html>\n<html lang=\"en\"><head><title>x</title></head>"))
        assertTrue(isHtmlProviderContent("  \n\t<!doctype HTML><html><body>example</body></html>"))
        assertTrue(isHtmlProviderContent("\uFEFF<HTML><body>example</body></HTML>"))
        assertTrue(isHtmlProviderContent("\uFEFF  \n<html>"))
        // 前部注释后紧跟 HTML 标记同样拦截
        assertTrue(isHtmlProviderContent("<!-- example -->\n<html><body>x</body></html>"))
    }

    @Test
    fun isHtmlProviderContentAllowsYamlAndTextRulesets() {
        // 正常 yaml 规则集放行
        assertFalse(isHtmlProviderContent("payload:\n  - DOMAIN-SUFFIX,example.com\n"))
        assertFalse(isHtmlProviderContent("# comment\npayload:\n  - '+.example.com'\n"))
        // 正常文本规则集放行（含 html 字样的规则不误报）
        assertFalse(
            isHtmlProviderContent(
                "DOMAIN-SUFFIX,example.com\nDOMAIN-KEYWORD,html\nIP-CIDR,192.0.2.0/24,no-resolve\n",
            ),
        )
        assertFalse(isHtmlProviderContent(""))
        assertFalse(isHtmlProviderContent("   \n  "))
        assertFalse(isHtmlProviderContent(null))
    }

    @Test
    fun isHtmlProviderFileReadsOnlyHeadAndFlagsPollutedCache() {
        val dir = Files.createTempDirectory("rule111").toFile()
        try {
            val html = File(dir, "AI.yaml").apply {
                writeText("<!DOCTYPE html>\n<html><body>" + "x".repeat(5000) + "</body></html>")
            }
            val yaml = File(dir, "Netflix_4.yaml").apply {
                writeText("payload:\n  - DOMAIN-SUFFIX,example.com\n")
            }
            val text = File(dir, "CN.list").apply {
                writeText("DOMAIN-SUFFIX,example.com\nDOMAIN-KEYWORD,html\n")
            }
            val empty = File(dir, "empty.yaml").apply { writeText("") }
            assertTrue(isHtmlProviderFile(html))
            assertFalse(isHtmlProviderFile(yaml))
            assertFalse(isHtmlProviderFile(text))
            assertFalse(isHtmlProviderFile(empty))
            assertFalse(isHtmlProviderFile(File(dir, "missing.yaml")))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ============================================================ RULE-111 URL / format 核对

    @Test
    fun normalizeRuleProviderUrlRewritesGithubPageLinksToRaw() {
        assertEquals(
            "https://raw.githubusercontent.com/example-owner/example-repo/main/rules/AI.list",
            YamlExporter.normalizeRuleProviderUrl(
                "https://github.com/example-owner/example-repo/blob/main/rules/AI.list",
            ),
        )
        assertEquals(
            "https://raw.githubusercontent.com/example-owner/example-repo/main/rules/CN.lsr",
            YamlExporter.normalizeRuleProviderUrl(
                "https://github.com/example-owner/example-repo/blob/main/rules/CN.lsr?raw=true",
            ),
        )
        assertEquals(
            "https://raw.githubusercontent.com/example-owner/example-repo/main/rules/LAN.list",
            YamlExporter.normalizeRuleProviderUrl(
                "https://www.github.com/example-owner/example-repo/raw/main/rules/LAN.list",
            ),
        )
        // 已是直链 / 其它 CDN 原样保留
        assertEquals(
            "https://raw.githubusercontent.com/example-owner/example-repo/main/rules/AI.list",
            YamlExporter.normalizeRuleProviderUrl(
                "https://raw.githubusercontent.com/example-owner/example-repo/main/rules/AI.list",
            ),
        )
        assertEquals(
            "https://example.com/rules/AI.list",
            YamlExporter.normalizeRuleProviderUrl("https://example.com/rules/AI.list"),
        )
        // 目录页无法推断文件，不改写
        assertEquals(
            "https://github.com/example-owner/example-repo/tree/main/rules",
            YamlExporter.normalizeRuleProviderUrl("https://github.com/example-owner/example-repo/tree/main/rules"),
        )
    }

    @Test
    fun ruleProviderFormatMatchesUrlSuffix() {
        assertEquals("text", YamlExporter.ruleProviderFormat("https://example.com/rules/AI.list"))
        assertEquals("text", YamlExporter.ruleProviderFormat("https://example.com/rules/CN.lsr"))
        assertEquals("text", YamlExporter.ruleProviderFormat("https://example.com/rules/LAN.txt?v=1"))
        assertEquals("text", YamlExporter.ruleProviderFormat("https://example.com/rules/x.snippet#frag"))
        assertEquals("yaml", YamlExporter.ruleProviderFormat("https://example.com/rules/Netflix_4.yaml"))
        assertEquals("yaml", YamlExporter.ruleProviderFormat("https://example.com/rules/x.yml"))
        // URL 无后缀时回落名称后缀；都无法判断时不猜
        assertEquals("text", YamlExporter.ruleProviderFormat("https://example.com/rules", "AI.list"))
        assertNull(YamlExporter.ruleProviderFormat("https://example.com/rules", "AI"))
        assertNull(YamlExporter.ruleProviderFormat("https://example.com/rules/x.mrs", "AI.mrs"))
    }

    @Test
    fun sanitizeRuleProvidersYamlFixesUrlFormatAndPath() {
        val yaml = """
            proxy-providers:
              sub:
                type: http
                url: "https://github.com/example-owner/example-repo/blob/main/sub.yaml"
                path: ./providers/sub.yaml
            rule-providers:
              AI:
                type: http
                behavior: classical
                format: yaml
                url: "https://github.com/example-owner/example-repo/blob/main/rules/AI.list"
                path: ./ruleset/AI.yaml
                interval: 86400
              Netflix_4:
                type: http
                behavior: classical
                url: "https://example.com/rules/Netflix_4.yaml"
                path: ./ruleset/Netflix_4.yaml
            rules:
              - RULE-SET,AI,PROXY
              - MATCH,DIRECT
        """.trimIndent()
        val result = sanitizeRuleProvidersYaml(yaml)
        // GitHub 网页链 → raw 直链，format 纠正为 text，缓存 path 对齐 .list
        assertTrue(result.yaml.contains("https://raw.githubusercontent.com/example-owner/example-repo/main/rules/AI.list"))
        assertTrue(result.yaml.contains("format: text"))
        assertTrue(result.yaml.contains("path: \"./ruleset/AI.list\""))
        // yaml 规则集补显式 format: yaml，path 不动
        assertTrue(result.yaml.contains("format: yaml"))
        assertTrue(result.yaml.contains("path: ./ruleset/Netflix_4.yaml"))
        // proxy-providers 段不碰
        assertTrue(result.yaml.contains("https://github.com/example-owner/example-repo/blob/main/sub.yaml"))
        assertTrue(result.notes.isNotEmpty())
        // 幂等：再修正一次无变化、无新说明
        val again = sanitizeRuleProvidersYaml(result.yaml)
        assertEquals(result.yaml, again.yaml)
        assertEquals(emptyList<String>(), again.notes)
    }

    @Test
    fun sanitizeRuleProvidersYamlLeavesCorrectConfigUntouched() {
        val yaml = """
            rule-providers:
              CN_REGION:
                type: http
                behavior: classical
                format: text
                url: "https://raw.githubusercontent.com/example-owner/example-repo/main/rules/CN.lsr"
                path: ./ruleset/CN_REGION.list
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val result = sanitizeRuleProvidersYaml(yaml)
        assertEquals(yaml, result.yaml)
        assertEquals(emptyList<String>(), result.notes)
        // 无 rule-providers 段原样返回
        assertEquals("rules:\n  - MATCH,DIRECT", sanitizeRuleProvidersYaml("rules:\n  - MATCH,DIRECT").yaml)
    }

    @Test
    fun yamlExporterExportsMatchingFormatAndRawUrl() {
        val state = AppState(
            ruleSets = listOf(
                RuleSetItem(
                    id = "rs_ai",
                    name = "AI",
                    url = "https://github.com/example-owner/example-repo/blob/main/rules/AI.list",
                    action = "proxy",
                    target = "PROXY",
                    on = true,
                ),
                RuleSetItem(
                    id = "rs_nf",
                    name = "Netflix_4.yaml",
                    url = "https://example.com/rules/Netflix_4.yaml",
                    action = "proxy",
                    target = "PROXY",
                    on = true,
                ),
            ),
        )
        val yaml = YamlExporter.buildYaml(state)
        assertTrue(yaml.contains("format: text"))
        assertTrue(yaml.contains("https://raw.githubusercontent.com/example-owner/example-repo/main/rules/AI.list"))
        assertTrue(yaml.contains("path: ./ruleset/AI.list"))
        assertTrue(yaml.contains("format: yaml"))
        assertTrue(yaml.contains("path: ./ruleset/Netflix_4.yaml"))
        assertFalse(yaml.contains("github.com/example-owner"))
    }

    // ============================================================ RULE-114 kelee 直链与缓存防污染

    @Test
    fun normalizeRuleProviderUrlRewritesKnownKeleeRulesToRealDirectLinks() {
        val cases = mapOf(
            "https://kelee.one/rules/TikTok.lsr" to "https://rule.kelee.one/Loon/TikTok.lsr",
            "https://kelee.one/rules/AI.lsr" to "https://rule.kelee.one/Loon/OpenAI.lsr",
            "https://kelee.one/rules/SpeedtestInternational.lsr" to "https://rule.kelee.one/Loon/Speedtest.lsr",
            "https://kelee.one/rules/LAN_SPLITTER.lsr" to "https://rule.kelee.one/Loon/Lan.lsr",
            "https://kelee.one/rules/REGION_SPLITTER.lsr" to "https://rule.kelee.one/Loon/ChinaMax.lsr",
        )
        for ((from, to) in cases) {
            assertEquals(to, YamlExporter.normalizeRuleProviderUrl(from))
            assertFalse(YamlExporter.isUnmappedKeleeRulesUrl(from))
            // 已是真实直链原样保留
            assertEquals(to, YamlExporter.normalizeRuleProviderUrl(to))
        }
        // 未知 kelee 文件不猜测映射，原样保留且可被识别为待告警
        val unknown = "https://kelee.one/rules/UnknownExample.lsr"
        assertEquals(unknown, YamlExporter.normalizeRuleProviderUrl(unknown))
        assertTrue(YamlExporter.isUnmappedKeleeRulesUrl(unknown))
        assertFalse(YamlExporter.isUnmappedKeleeRulesUrl("https://example.com/rules/AI.lsr"))
        // 脱敏：去掉 userinfo 与 query / fragment
        assertEquals(
            "https://kelee.one/rules/AI.lsr",
            YamlExporter.redactedRuleProviderUrl("https://user:example-pass@kelee.one/rules/AI.lsr?token=example-secret#frag"),
        )
    }

    @Test
    fun sanitizeRuleProvidersYamlRewritesKeleeAndWarnsOnUnknown() {
        val yaml = """
            rule-providers:
              AI:
                type: http
                behavior: classical
                url: "https://kelee.one/rules/AI.lsr"
                path: ./ruleset/AI.yaml
              Mystery:
                type: http
                behavior: classical
                format: text
                url: "https://kelee.one/rules/UnknownExample.lsr?token=example-secret"
                path: ./ruleset/Mystery.list
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val result = sanitizeRuleProvidersYaml(yaml)
        assertTrue(result.yaml.contains("https://rule.kelee.one/Loon/OpenAI.lsr"))
        assertFalse(result.yaml.contains("kelee.one/rules/AI.lsr"))
        // .lsr 文本规则集 format 对齐为 text，缓存 path 对齐 .list
        assertTrue(result.yaml.contains("format: text"))
        assertTrue(result.yaml.contains("path: \"./ruleset/AI.list\""))
        // 未知 kelee 明确告警，且告警不含查询参数敏感值
        val warning = result.notes.firstOrNull { it.contains("未知 kelee.one/rules") }
        assertTrue(warning != null)
        assertTrue(warning!!.contains("https://kelee.one/rules/UnknownExample.lsr"))
        assertFalse(warning.contains("example-secret"))
        // YAML 幂等：再修正一次内容不变
        assertEquals(result.yaml, sanitizeRuleProvidersYaml(result.yaml).yaml)
    }

    @Test
    fun cleanHtmlRuleProviderCachesDeletesPollutedAndKeepsRealRules() {
        val workDir = Files.createTempDirectory("rule114").toFile()
        try {
            val ruleset = File(workDir, "ruleset").apply { mkdirs() }
            val polluted = File(ruleset, "AI.list").apply {
                writeText("<!DOCTYPE html>\n<html><body>" + "x".repeat(5000) + "</body></html>")
            }
            val orphan = File(ruleset, "Orphan.yaml").apply {
                writeText("\uFEFF  \n<HTML><body>example</body></HTML>")
            }
            val real = File(ruleset, "CN.list").apply {
                writeText("DOMAIN-SUFFIX,example.com\nDOMAIN-KEYWORD,html\n")
            }
            val yaml = """
                rule-providers:
                  AI:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://rule.kelee.one/Loon/OpenAI.lsr?token=example-secret"
                    path: ./ruleset/AI.list
                  CN:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.com/rules/CN.list"
                    path: ./ruleset/CN.list
                rules:
                  - MATCH,DIRECT
            """.trimIndent()
            val warnings = cleanHtmlRuleProviderCaches(workDir, yaml)
            // HTML 污染缓存（含孤儿文件）删除，正常规则文件放行保留
            assertFalse(polluted.exists())
            assertFalse(orphan.exists())
            assertTrue(real.exists())
            assertEquals(2, warnings.size)
            // 已知 provider 告警含名称与脱敏 URL，不含查询参数敏感值
            val aiWarning = warnings.first { it.contains("「AI」") }
            assertTrue(aiWarning.contains("https://rule.kelee.one/Loon/OpenAI.lsr"))
            assertFalse(aiWarning.contains("example-secret"))
            // 再清理一次无新告警
            assertEquals(emptyList<String>(), cleanHtmlRuleProviderCaches(workDir, yaml))
        } finally {
            workDir.deleteRecursively()
        }
    }
    // ============================================================ RULE-127 USER-AGENT 过滤

    @Test
    fun filterUserAgentRuleLinesCountsAndKeepsOtherRules() {
        val text = listOf(
            "DOMAIN-SUFFIX,example.com,DIRECT",
            "USER-AGENT,ExampleApp*,DIRECT",
            "  user-agent , *ExampleBot*,REJECT",
            "  - 'USER-AGENT,ExampleYaml*,DIRECT'",
            "- \"User-Agent,ExampleQuoted*,DIRECT\"",
            "# USER-AGENT,commented-out,DIRECT",
            "DOMAIN-SUFFIX,user-agent.example.com,DIRECT",
            "USER-AGENTX,not-a-rule,DIRECT",
            "MATCH,DIRECT",
        ).joinToString("\n") + "\n"
        val result = YamlExporter.filterUserAgentRuleLines(text)
        assertEquals(4, result.skipped)
        assertEquals(
            listOf(
                "DOMAIN-SUFFIX,example.com,DIRECT",
                "# USER-AGENT,commented-out,DIRECT",
                "DOMAIN-SUFFIX,user-agent.example.com,DIRECT",
                "USER-AGENTX,not-a-rule,DIRECT",
                "MATCH,DIRECT",
            ).joinToString("\n") + "\n",
            result.text,
        )
        // 无 USER-AGENT 行时原样返回、计数为 0
        val clean = "DOMAIN,example.com\r\nMATCH,DIRECT\r\n"
        val untouched = YamlExporter.filterUserAgentRuleLines(clean)
        assertEquals(0, untouched.skipped)
        assertEquals(clean, untouched.text)
    }

    @Test
    fun cleanHtmlRuleProviderCachesFiltersUserAgentLinesWithSingleSummary() {
        val workDir = Files.createTempDirectory("rule127").toFile()
        try {
            val ruleset = File(workDir, "ruleset").apply { mkdirs() }
            val cache = File(ruleset, "Example.list").apply {
                writeText(
                    "DOMAIN-SUFFIX,example.com\n" +
                        "USER-AGENT,ExampleApp*,DIRECT\n" +
                        "  user-agent,ExampleBot*,REJECT\n" +
                        "MATCH,DIRECT\n",
                )
            }
            val backup = File(ruleset, "Example.list.qingyu-bak").apply {
                writeText("USER-AGENT,ExampleBackup*,DIRECT\nDOMAIN,example.invalid\n")
            }
            val yaml = """
                rule-providers:
                  Example:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.com/rules/Example.list"
                    path: ./ruleset/Example.list
                rules:
                  - MATCH,DIRECT
            """.trimIndent()
            val warnings = cleanHtmlRuleProviderCaches(workDir, yaml)
            // 全部文件只汇总一行计数（缓存 2 条 + 备份 1 条）
            assertEquals(1, warnings.size)
            assertTrue(warnings[0].contains("RULE-127"))
            assertTrue(warnings[0].contains("共 3 条"))
            assertEquals(
                "DOMAIN-SUFFIX,example.com\nMATCH,DIRECT\n",
                cache.readText(),
            )
            assertEquals("DOMAIN,example.invalid\n", backup.readText())
            // 再处理一次无新告警（幂等）
            assertEquals(emptyList<String>(), cleanHtmlRuleProviderCaches(workDir, yaml))
        } finally {
            workDir.deleteRecursively()
        }
    }

    // ============================================================ RULE-127 固定控制器端口

    @Test
    fun fixedControllerPortDefaultsToAutoAndValidatesRange() {
        // 旧 JSON 缺失字段时靠默认值回落 0（自动）
        assertEquals(0, QingyuConfig().general.fixedControllerPort)
        assertEquals(0, GeneralSettings().fixedControllerPort)
        assertEquals(9090, GeneralSettings(fixedControllerPort = 9090).fixedControllerPort)
        assertTrue(MihomoRuntime.isValidFixedControllerPort(0))
        assertTrue(MihomoRuntime.isValidFixedControllerPort(1024))
        assertTrue(MihomoRuntime.isValidFixedControllerPort(9090))
        assertTrue(MihomoRuntime.isValidFixedControllerPort(65535))
        assertFalse(MihomoRuntime.isValidFixedControllerPort(80))
        assertFalse(MihomoRuntime.isValidFixedControllerPort(1023))
        assertFalse(MihomoRuntime.isValidFixedControllerPort(65536))
        assertFalse(MihomoRuntime.isValidFixedControllerPort(-1))
    }

    @Test
    fun pickControllerPortUsesFixedPortWhenFree() {
        val chosen = pickControllerPort(
            preferred = 9090,
            fixedPort = 19090,
            isPortFree = { true },
            allocateFreePort = { 23456 },
        )
        assertEquals(19090, chosen)
        assertEquals(19090, MihomoRuntime.API_PORT)
    }

    @Test
    fun pickControllerPortFallsBackToRandomWhenFixedPortOccupiedOrReserved() {
        val occupied = pickControllerPort(
            preferred = 9090,
            fixedPort = 19090,
            isPortFree = { false },
            allocateFreePort = { 23456 },
            fixedPortProbeAttempts = 1,
            sleep = {},
        )
        assertEquals(23456, occupied)
        val reserved = pickControllerPort(
            preferred = 9090,
            fixedPort = 7222,
            reservedPorts = setOf(7222, 7221),
            isPortFree = { true },
            allocateFreePort = { 23457 },
        )
        assertEquals(23457, reserved)
    }

    @Test
    fun pickControllerPortFallsBackToRandomWhenFixedPortInvalid() {
        for (invalid in listOf(80, 1023, 65536, -1)) {
            val chosen = pickControllerPort(
                preferred = 9090,
                fixedPort = invalid,
                isPortFree = { true },
                allocateFreePort = { 23458 },
            )
            assertEquals("fixedPort=$invalid 应回退随机端口", 23458, chosen)
        }
    }


    // ============================================================ CORE-131 固定端口真实生效

    @Test
    fun externalControllerYamlLineWritesFixedPort9090() {
        // 运行时 config.yaml 必须原样写入用户固定端口，内核才绑到 9090
        assertEquals("external-controller: 127.0.0.1:9090", externalControllerYamlLine(9090))
        assertEquals("external-controller: 127.0.0.1:19090", externalControllerYamlLine(19090))
    }

    @Test
    fun pickControllerPortUsesFixedPortOnReconnectFromRandomPort() {
        // 真机场景：上一轮自动端口落在随机端口，开启固定 9090 后重连，
        // 旧内核占的是随机端口、9090 空闲，必须切到 9090 而非继续随机。
        val chosen = pickControllerPort(
            preferred = 40669,
            fixedPort = 9090,
            assumePreferredOurs = true,
            isPortFree = { it == 9090 },
            allocateFreePort = { 40133 },
            sleep = {},
        )
        assertEquals(9090, chosen)
        assertEquals(9090, MihomoRuntime.API_PORT)
        assertEquals(
            "external-controller: 127.0.0.1:9090",
            externalControllerYamlLine(MihomoRuntime.API_PORT),
        )
    }

    @Test
    fun pickControllerPortRetriesFixedPortProbeBeforeFallingBack() {
        // 重连时旧内核 / 残留进程正在退出：前两次探活失败、第三次释放，
        // 必须等到 9090 而不是一次失败就回退随机端口。
        var probes = 0
        var sleeps = 0
        val chosen = pickControllerPort(
            preferred = 40669,
            fixedPort = 9090,
            assumePreferredOurs = true,
            isPortFree = { ++probes >= 3 },
            allocateFreePort = { 40133 },
            sleep = { sleeps++ },
        )
        assertEquals(9090, chosen)
        assertEquals(3, probes)
        assertEquals(2, sleeps)
    }

    @Test
    fun isControllerPortFreeDetectsActiveListener() {
        // SO_REUSEADDR 探活仍须识别活跃监听者（真被占用才回退随机端口）
        java.net.ServerSocket().use { server ->
            server.reuseAddress = true
            server.bind(java.net.InetSocketAddress("127.0.0.1", 0))
            assertFalse(isControllerPortFree(server.localPort))
        }
    }

    // ============================================================ CORE-131 HTTP rule-provider 预拉取过滤

    @Test
    fun prefetchHttpRuleProviderCachesFiltersUserAgentBeforeWritingCache() {
        val workDir = Files.createTempDirectory("core131").toFile()
        try {
            val yaml = """
                rule-providers:
                  ExampleA:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.com/rules/ExampleA.list"
                    path: ./ruleset/ExampleA.list
                    interval: 86400
                  ExampleB:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.com/rules/ExampleB.list"
                    path: ./ruleset/ExampleB.list
                    interval: 86400
                rules:
                  - MATCH,DIRECT
            """.trimIndent()
            val fetchedUrls = ArrayList<String>()
            val logs = prefetchHttpRuleProviderCaches(workDir, yaml, fetch = { url ->
                fetchedUrls.add(url)
                when {
                    url.endsWith("ExampleA.list") -> (
                        "DOMAIN-SUFFIX,example.com\n" +
                            "USER-AGENT,ExampleApp*,DIRECT\n" +
                            "  user-agent,ExampleBot*,REJECT\n" +
                            "MATCH,DIRECT\n"
                        ).toByteArray(Charsets.UTF_8)
                    else -> "DOMAIN,example.invalid\nUSER-AGENT,ExampleOther*,DIRECT\n"
                        .toByteArray(Charsets.UTF_8)
                }
            })
            assertEquals(2, fetchedUrls.size)
            // 缓存写入前已过滤，内核复用时不会再刷 unsupported rule type
            assertEquals(
                "DOMAIN-SUFFIX,example.com\nMATCH,DIRECT\n",
                File(workDir, "ruleset/ExampleA.list").readText(),
            )
            assertEquals(
                "DOMAIN,example.invalid\n",
                File(workDir, "ruleset/ExampleB.list").readText(),
            )
            // 跳过计数只汇总一行：2 + 1 = 3 条
            assertEquals(1, logs.size)
            assertTrue(logs[0].contains("CORE-131"))
            assertTrue(logs[0].contains("共 3 条"))
            // 缓存已存在时不重复拉取、不覆盖
            val again = prefetchHttpRuleProviderCaches(workDir, yaml, fetch = {
                throw AssertionError("缓存已存在不应再拉取")
            })
            assertEquals(emptyList<String>(), again)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun prefetchHttpRuleProviderCachesRejectsHtmlAndKeepsFailureNonBlocking() {
        val workDir = Files.createTempDirectory("core131-html").toFile()
        try {
            val yaml = """
                rule-providers:
                  ExampleHtml:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.com/rules/ExampleHtml.list"
                    path: ./ruleset/ExampleHtml.list
                  ExampleDown:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.invalid/rules/ExampleDown.list"
                    path: ./ruleset/ExampleDown.list
                rules:
                  - MATCH,DIRECT
            """.trimIndent()
            val logs = prefetchHttpRuleProviderCaches(workDir, yaml, fetch = { url ->
                if (url.contains("ExampleHtml")) {
                    "<!DOCTYPE html><html><body>USER-AGENT,ExampleApp*</body></html>"
                        .toByteArray(Charsets.UTF_8)
                } else {
                    null
                }
            })
            // HTML 污染校验保留：网页内容绝不写缓存；拉取失败不写半截文件
            assertFalse(File(workDir, "ruleset/ExampleHtml.list").exists())
            assertFalse(File(workDir, "ruleset/ExampleDown.list").exists())
            assertEquals(1, logs.size)
            assertTrue(logs[0].contains("预拉取失败 2 个"))
            assertTrue(logs[0].contains("HTML"))
        } finally {
            workDir.deleteRecursively()
        }
    }


    // ============================================================ UA-134 预处理落盘 + 日志折叠

    @Test
    fun prefetchSuccessMarksFileProviderAndRewriteDropsHttpFields() {
        val workDir = Files.createTempDirectory("ua134").toFile()
        try {
            val yaml = """
                rule-providers:
                  ExampleA:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.com/rules/ExampleA.list"
                    path: ./ruleset/ExampleA.list
                    interval: 86400
                    proxy: DIRECT
                  ExampleFlow: {type: http, behavior: classical, format: text, url: "https://example.com/rules/ExampleFlow.list", path: ./ruleset/ExampleFlow.list, interval: 86400}
                  ExampleKeep:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.invalid/rules/ExampleKeep.list"
                    path: ./ruleset/ExampleKeep.list
                rules:
                  - MATCH,DIRECT
            """.trimIndent()
            val result = prefetchHttpRuleProviders(workDir, yaml, fetch = { url ->
                when {
                    url.endsWith("ExampleA.list") ->
                        "DOMAIN-SUFFIX,example.com\nUSER-AGENT,ExampleApp*,DIRECT\n  user-agent,ExampleBot*,REJECT\n"
                            .toByteArray(Charsets.UTF_8)
                    url.endsWith("ExampleFlow.list") ->
                        "DOMAIN,example.invalid\nUSER-AGENT,ExampleFlow*,DIRECT\n".toByteArray(Charsets.UTF_8)
                    else -> null // ExampleKeep 拉取失败 -> 回退 http
                }
            })
            // 拉取成功落盘过滤、标 file；失败标 http 回退；过滤汇总只一行
            assertEquals(setOf("ExampleA", "ExampleFlow"), result.fileProviderNames)
            assertEquals(setOf("ExampleKeep"), result.httpFallbackProviderNames)
            assertEquals(
                "DOMAIN-SUFFIX,example.com\n",
                File(workDir, "ruleset/ExampleA.list").readText(),
            )
            assertFalse(File(workDir, "ruleset/ExampleA.list").readText().contains("USER-AGENT", ignoreCase = true))
            assertEquals(2, result.logs.size)
            assertTrue(result.logs[0].contains("共 3 条"))
            assertTrue(result.logs[0].contains("type: file"))
            assertTrue(result.logs[1].contains("type: http"))

            val rewritten = rewriteRuleProvidersToFile(yaml, result.fileProviderNames)
            assertEquals(listOf("ExampleA", "ExampleFlow"), rewritten.rewrittenNames)
            val out = rewritten.yaml
            // 块式：type 改 file，url / interval / proxy 去掉，path / behavior / format 保留
            assertTrue(out.contains("  ExampleA:\n    type: file\n    behavior: classical"))
            assertTrue(out.contains("path: ./ruleset/ExampleA.list"))
            assertFalse(out.contains("ExampleA.list\"\n"))
            // 流式：同样改 file 并去掉 url / interval
            assertTrue(out.contains("ExampleFlow: {type: file, behavior: classical, format: text, path: ./ruleset/ExampleFlow.list}"))
            // 未成功者保持 http 原样；rules 段不动
            assertTrue(out.contains("  ExampleKeep:\n    type: http"))
            assertTrue(out.contains("url: \"https://example.invalid/rules/ExampleKeep.list\""))
            assertTrue(out.endsWith("rules:\n  - MATCH,DIRECT"))
            // 幂等：已是 file 的再改写无变化
            assertEquals(out, rewriteRuleProvidersToFile(out, result.fileProviderNames).yaml)
            // 空名单原样返回
            assertEquals(yaml, rewriteRuleProvidersToFile(yaml, emptySet()).yaml)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun prefetchHtmlAndFailureFallBackToHttpWithoutWritingCache() {
        val workDir = Files.createTempDirectory("ua134-html").toFile()
        try {
            val yaml = """
                rule-providers:
                  ExampleHtml:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.com/rules/ExampleHtml.list"
                    path: ./ruleset/ExampleHtml.list
                  ExampleDown:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.invalid/rules/ExampleDown.list"
                    path: ./ruleset/ExampleDown.list
                rules:
                  - MATCH,DIRECT
            """.trimIndent()
            val result = prefetchHttpRuleProviders(workDir, yaml, fetch = { url ->
                if (url.contains("ExampleHtml")) {
                    "<!DOCTYPE html><html><body>USER-AGENT,ExampleApp*</body></html>"
                        .toByteArray(Charsets.UTF_8)
                } else {
                    null
                }
            })
            // HTML 防护不被绕过：不写缓存、不改 file，全部回退 http
            assertEquals(emptySet<String>(), result.fileProviderNames)
            assertEquals(setOf("ExampleHtml", "ExampleDown"), result.httpFallbackProviderNames)
            assertFalse(File(workDir, "ruleset/ExampleHtml.list").exists())
            assertFalse(File(workDir, "ruleset/ExampleDown.list").exists())
            assertEquals(yaml, rewriteRuleProvidersToFile(yaml, result.fileProviderNames).yaml)
            assertTrue(result.logs.any { it.contains("HTML") && it.contains("type: http") })
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun freshCacheReusedAsFileAndStaleCacheRefreshedOrFallsBack() {
        val workDir = Files.createTempDirectory("ua134-cache").toFile()
        try {
            val ruleset = File(workDir, "ruleset").apply { mkdirs() }
            val cache = File(ruleset, "Example.list").apply {
                writeText("DOMAIN-SUFFIX,example.com\nUSER-AGENT,ExampleApp*,DIRECT\n")
            }
            val yaml = """
                rule-providers:
                  Example:
                    type: http
                    behavior: classical
                    format: text
                    url: "https://example.com/rules/Example.list"
                    path: ./ruleset/Example.list
                    interval: 3600
                rules:
                  - MATCH,DIRECT
            """.trimIndent()
            val now = System.currentTimeMillis()
            cache.setLastModified(now)
            // 未过期缓存：不拉取、就地过滤残留 USER-AGENT 行后改 file 复用
            val fresh = prefetchHttpRuleProviders(
                workDir, yaml,
                fetch = { throw AssertionError("未过期缓存不应拉取") },
                nowMillis = now,
            )
            assertEquals(setOf("Example"), fresh.fileProviderNames)
            assertEquals("DOMAIN-SUFFIX,example.com\n", cache.readText())
            assertEquals(1, fresh.logs.size)
            assertTrue(fresh.logs[0].contains("共 1 条"))

            // 过期缓存刷新成功：覆盖为新过滤内容，仍改 file
            cache.setLastModified(now - 7_200_000)
            val refreshed = prefetchHttpRuleProviders(
                workDir, yaml,
                fetch = { "DOMAIN,example.invalid\nUSER-AGENT,ExampleNew*,DIRECT\n".toByteArray(Charsets.UTF_8) },
                nowMillis = now,
            )
            assertEquals(setOf("Example"), refreshed.fileProviderNames)
            assertEquals("DOMAIN,example.invalid\n", cache.readText())

            // LOG-148：过期缓存刷新失败不再回退 http（内核直连未过滤规则集
            // 会把 USER-AGENT 刷屏带回来），保留已过滤旧缓存改 file
            cache.writeText("DOMAIN,example.invalid\nUSER-AGENT,ExampleStale*,DIRECT\n")
            cache.setLastModified(now - 7_200_000)
            val failed = prefetchHttpRuleProviders(
                workDir, yaml,
                fetch = { null },
                nowMillis = now,
            )
            assertEquals(setOf("Example"), failed.fileProviderNames)
            assertEquals(emptySet<String>(), failed.httpFallbackProviderNames)
            assertEquals("DOMAIN,example.invalid\n", cache.readText())
            assertTrue(failed.logs.any { it.contains("LOG-148") && it.contains("type: file") })
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun diagLogCollapserFoldsUserAgentWarningsIntoOneSummary() {
        val warnings = (1..68).map { i ->
            "12:00:${"%02d".format(i % 60)} [ENGINE] level=warning msg=\"[Rule] unsupported rule type: USER-AGENT\""
        }
        val lines = listOf("12:00:00 [ENGINE] 启动") + warnings.take(10) +
            listOf("12:01:00 [VPN] 已连接") + warnings.drop(10) +
            listOf("12:02:00 [ENGINE] 就绪")
        val collapsed = DiagLogCollapser.collapse(lines)
        // 全量同类警告只剩 1 行汇总，其余日志顺序保留，汇总落在首条警告位置
        assertEquals(4, collapsed.size)
        assertEquals("12:00:00 [ENGINE] 启动", collapsed[0])
        assertTrue(collapsed[1].startsWith("[汇总] 已折叠 68 条 unsupported rule type: USER-AGENT"))
        assertEquals("12:01:00 [VPN] 已连接", collapsed[2])
        assertEquals("12:02:00 [ENGINE] 就绪", collapsed[3])
        // 幂等：汇总行不重复计数
        assertEquals(collapsed, DiagLogCollapser.collapse(collapsed))
        // 0 / 1 条警告原样返回；大小写与间距变体也识别
        assertEquals(listOf("a", "b"), DiagLogCollapser.collapse(listOf("a", "b")))
        val single = listOf("unsupported rule type: USER-AGENT")
        assertEquals(single, DiagLogCollapser.collapse(single))
        val variants = DiagLogCollapser.collapse(
            listOf(
                "Unsupported Rule Type:USER-AGENT",
                "unsupported rule type:  user-agent",
                "unsupported rule type: DOMAIN-SUFFIX",
            ),
        )
        assertEquals(2, variants.size)
        assertTrue(variants[0].contains("已折叠 2 条"))
        assertEquals("unsupported rule type: DOMAIN-SUFFIX", variants[1])
        // 文本版（导出层整段日志）同样折叠
        val text = DiagLogCollapser.collapseText(lines.joinToString("\n") + "\n")
        assertEquals(1, text.lines().count { it.startsWith("[汇总] 已折叠 68 条") })
        assertFalse(text.contains("level=warning"))
    }

    // ============================================================ LOG-148 生成侧内联过滤

    @Test
    fun stripUnsupportedUserAgentRulesCommentsInlineRulesAndKeepsRouting() {
        val yaml = """
            proxies:
              - name: USER-AGENT-example
                type: direct
            rule-providers:
              ExampleInline:
                type: inline
                behavior: classical
                payload:
                  - DOMAIN-SUFFIX,example.com
                  - USER-AGENT,ExampleApp*,DIRECT
                  - 'user-agent,ExampleBot*,REJECT'
            rules:
              - DOMAIN-SUFFIX,baidu.com,DIRECT
              - DOMAIN-SUFFIX,google.com,Proxy
              - USER-AGENT,ExampleApp*,DIRECT
              - "USER-AGENT,ExampleQuoted*,REJECT"
              - AND,((DOMAIN-SUFFIX,example.com),(USER-AGENT,ExampleApp*)),DIRECT
              - DOMAIN-SUFFIX,user-agent.example.com,DIRECT
              - MATCH,Proxy
        """.trimIndent()
        val result = stripUnsupportedUserAgentRules(yaml)
        // payload 2 条 + rules 3 条（含逻辑子规则整条）被注释保留
        assertEquals(5, result.stripped)
        val active = result.yaml.lines().filter { it.trimStart().startsWith("-") }
        assertFalse(active.any { it.contains("USER-AGENT,", ignoreCase = true) })
        // 分流不回归：baidu 直连、google 走代理、值含 user-agent 的域名规则保留
        assertTrue(result.yaml.contains("- DOMAIN-SUFFIX,baidu.com,DIRECT"))
        assertTrue(result.yaml.contains("- DOMAIN-SUFFIX,google.com,Proxy"))
        assertTrue(result.yaml.contains("- DOMAIN-SUFFIX,user-agent.example.com,DIRECT"))
        assertTrue(result.yaml.contains("- MATCH,Proxy"))
        // 注释留痕而非静默丢弃；proxies 段同名条目不动
        assertEquals(5, result.yaml.lines().count { it.contains("[LOG-148]") })
        assertTrue(result.yaml.contains("- name: USER-AGENT-example"))
        // 幂等：再过滤无新增
        assertEquals(0, stripUnsupportedUserAgentRules(result.yaml).stripped)
        // 无 USER-AGENT 时原样返回
        val clean = "rules:\n  - MATCH,DIRECT\n"
        assertEquals(clean, stripUnsupportedUserAgentRules(clean).yaml)
    }

    @Test
    fun stripUnsupportedUserAgentRulesHandlesFlowLists() {
        val yaml = """
            rule-providers:
              ExampleInline:
                type: inline
                behavior: classical
                payload: ['DOMAIN-SUFFIX,example.com', 'USER-AGENT,ExampleApp*,DIRECT']
            rules: ['DOMAIN-SUFFIX,baidu.com,DIRECT', 'USER-AGENT,ExampleApp*,DIRECT', 'MATCH,Proxy']
        """.trimIndent()
        val result = stripUnsupportedUserAgentRules(yaml)
        assertEquals(2, result.stripped)
        assertTrue(result.yaml.contains("payload: ['DOMAIN-SUFFIX,example.com']"))
        assertTrue(result.yaml.contains("rules: ['DOMAIN-SUFFIX,baidu.com,DIRECT', 'MATCH,Proxy']"))
        assertFalse(result.yaml.contains("USER-AGENT"))
    }

    @Test
    fun prefetchUnknownExtensionStillFiltersUserAgent() {
        val workDir = Files.createTempDirectory("log148-ext").toFile()
        try {
            // URL 无后缀推断不出 format、path 扩展名不在旧白名单：此前被跳过
            // 预拉取，内核直连未过滤规则集刷屏；现在同样预拉取过滤改 file
            val yaml = """
                rule-providers:
                  ExampleOdd:
                    type: http
                    behavior: classical
                    url: "https://example.com/rules/get?id=example"
                    path: ./ruleset/ExampleOdd.rule
                rules:
                  - MATCH,DIRECT
            """.trimIndent()
            val result = prefetchHttpRuleProviders(workDir, yaml, fetch = {
                "DOMAIN-SUFFIX,example.com\nUSER-AGENT,ExampleApp*,DIRECT\n".toByteArray(Charsets.UTF_8)
            })
            assertEquals(setOf("ExampleOdd"), result.fileProviderNames)
            assertEquals(
                "DOMAIN-SUFFIX,example.com\n",
                File(workDir, "ruleset/ExampleOdd.rule").readText(),
            )
        } finally {
            workDir.deleteRecursively()
        }
    }
}
