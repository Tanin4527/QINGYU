package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.AndroidDns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.9 热修回归单测：AndroidDns 重建 YAML 时必须保留顶层 `dns:` 标题行。
 *
 * 事故现场（2026-12-28 07:49 真机日志）：
 * - `Android DNS 兜底：dns 段里 1 处 system 解析器已替换为显式安全 DNS（223.5.5.5）`
 * - `Android DNS 兜底：已补 proxy-server-nameserver（显式 IP，解析节点域名不依赖 /etc/resolv.conf）`
 * - `mihomo -t 预检失败：yaml: line 11: mapping values are not allowed in this context`
 *
 * 根因：v0.3.8 的 `ensureAndroidSafe` 在 `changed == true` 重建输出时用 `lines.subList(0, dnsIdx)`，
 * 它不含 `lines[dnsIdx]`（即 `dns:` 标题行），结果把顶层 `dns:` 整行删掉，`  enable: true` 直接接在了
 * 上一个顶层键后面。旧单测用 `substringAfter("dns:")` 取段，找不到分隔符时会原样返回整段，因此漏检。
 */
class AndroidDnsTest {

    /** 顶层（0 缩进、非空、非注释）键行列表。 */
    private fun topLevelLines(yaml: String): List<String> =
        yaml.lines().filter { it.isNotEmpty() && !it.startsWith(" ") && !it.startsWith("\t") && !it.startsWith("#") }

    @Test
    fun androidDnsChangedOutputKeepsTopLevelDnsHeaderAndValidIndentation() {
        val yaml = """
            mixed-port: 7890
            dns:
              enable: true
              nameserver:
                - system
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue("含 system 且缺 proxy-server-nameserver 时必须触发兜底改写", res.changed)
        val outLines = res.yaml.lines()

        // 顶层 dns: 行必须原样保留，且紧跟在前面的顶层键之后
        assertEquals("mixed-port: 7890", outLines[0])
        assertEquals("dns:", outLines[1])
        // 前面的顶层键绝不能被 `  enable: true` 污染
        assertFalse(outLines.any { it.startsWith("mixed-port: 7890  ") })
        assertFalse(outLines.any { it.contains("7890  enable") })
        // 顶层键只有 mixed-port / dns / rules，各出现一次
        assertEquals(listOf("mixed-port: 7890", "dns:", "rules:"), topLevelLines(res.yaml))
        assertEquals(1, outLines.count { it == "dns:" })

        // dns: 与 rules: 之间每一行都必须是缩进行（2 空格键 / 4 空格列表项）
        val dnsIdx = outLines.indexOf("dns:")
        val rulesIdx = outLines.indexOf("rules:")
        assertTrue(rulesIdx > dnsIdx)
        for (i in dnsIdx + 1 until rulesIdx) {
            val line = outLines[i]
            assertTrue("dns 段内不得出现 0 缩进行：[$line]", line.isBlank() || line.startsWith("  "))
            if (!line.trimStart().startsWith("-")) {
                assertTrue("dns 段键行必须 2 空格缩进：[$line]", line.startsWith("  ") && !line.startsWith("    "))
            } else {
                assertTrue("dns 段列表项必须 4 空格缩进：[$line]", line.startsWith("    - "))
            }
        }
        assertTrue(outLines.contains("  enable: true"))
        assertTrue(outLines.contains("  default-nameserver:"))
        assertTrue(outLines.contains("  proxy-server-nameserver:"))
        assertTrue(outLines.contains("    - 223.5.5.5"))
        assertTrue(outLines.contains("    - 119.29.29.29"))

        // 无多余空行
        assertFalse("不得产生连续空行", res.yaml.contains("\n\n"))
        assertFalse(res.yaml.startsWith("\n"))
        // 原有的 rules 段保持完整
        assertTrue(res.yaml.endsWith("rules:\n  - MATCH,DIRECT"))
    }

    @Test
    fun androidDnsRealisticProfileKeepsDnsHeaderLineByLine() {
        val yaml = listOf(
            "mode: rule",
            "log-level: info",
            "dns:",
            "  enable: true",
            "  nameserver:",
            "    - system",
            "  fallback:",
            "    - https://1.1.1.1/dns-query",
            "proxies:",
            "  - name: \"hk-01\"",
            "    type: trojan",
            "    server: hk01.example.com",
            "    port: 443",
            "    password: secret",
            "rules:",
            "  - MATCH,DIRECT",
        ).joinToString("\n")
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue(res.changed)
        val expected = listOf(
            "mode: rule",
            "log-level: info",
            "dns:",
            "  enable: true",
            "  default-nameserver:",
            "    - 223.5.5.5",
            "    - 119.29.29.29",
            "  proxy-server-nameserver:",
            "    - 223.5.5.5",
            "    - 119.29.29.29",
            "  nameserver:",
            "    - 223.5.5.5",
            "  fallback:",
            "    - https://1.1.1.1/dns-query",
            "proxies:",
            "  - name: \"hk-01\"",
            "    type: trojan",
            "    server: hk01.example.com",
            "    port: 443",
            "    password: secret",
            "rules:",
            "  - MATCH,DIRECT",
        ).joinToString("\n")
        assertEquals(expected, res.yaml)
        // 逐行核对关键行号：dns: 在第 3 行（index 2），其后所有键都在 dns 段内
        val outLines = res.yaml.lines()
        assertEquals("dns:", outLines[2])
        assertEquals("  enable: true", outLines[3])
        assertEquals("  default-nameserver:", outLines[4])
        assertEquals("proxies:", outLines[14])
        assertFalse(Regex("system", RegexOption.IGNORE_CASE).containsMatchIn(res.yaml.substringAfter("dns:").substringBefore("\nproxies:")))
    }

    @Test
    fun androidDnsReplacementOfEnableFalseKeepsHeaderAndIndent() {
        val yaml = """
            mixed-port: 7890
            dns:
              enable: false
              nameserver:
                - 223.5.5.5
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue(res.changed)
        val outLines = res.yaml.lines()
        assertEquals("mixed-port: 7890", outLines[0])
        assertEquals("dns:", outLines[1])
        assertEquals("  enable: true", outLines[2])
        assertEquals(listOf("mixed-port: 7890", "dns:", "rules:"), topLevelLines(res.yaml))
        // nameserver 已有内容（223.5.5.5），只需补 default-nameserver / proxy-server-nameserver
        assertEquals(1, outLines.count { it == "  nameserver:" })
        assertTrue(outLines.contains("    - 223.5.5.5"))
        assertTrue(outLines.contains("  default-nameserver:"))
        assertTrue(outLines.contains("  proxy-server-nameserver:"))
        assertFalse(res.yaml.contains("\n\n"))
    }

    @Test
    fun androidDnsKeepsFourSpaceIndentOfCustomDnsSection() {
        val yaml = listOf(
            "mode: rule",
            "dns:",
            "    enable: true",
            "    nameserver:",
            "        - system",
            "proxies:",
            "  - name: \"hk-01\"",
        ).joinToString("\n")
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue(res.changed)
        assertEquals(listOf("mode: rule", "dns:", "proxies:"), topLevelLines(res.yaml))
        val outLines = res.yaml.lines()
        // 新补的键沿用原 4 空格缩进，列表项 6 空格，不与原来的 4/8 空格混成非法缩进
        assertTrue(outLines.contains("    enable: true"))
        assertTrue(outLines.contains("    default-nameserver:"))
        assertTrue(outLines.contains("      - 223.5.5.5"))
        assertTrue(outLines.contains("    proxy-server-nameserver:"))
        assertTrue(outLines.contains("    nameserver:"))
        assertTrue(outLines.contains("        - 223.5.5.5"))
        assertFalse(outLines.any { it.startsWith("  enable:") })
        assertFalse(outLines.any { it == "  default-nameserver:" })
        assertEquals(1, outLines.count { it == "dns:" })
        assertTrue(res.yaml.endsWith("proxies:\n  - name: \"hk-01\""))
    }

    @Test
    fun androidDnsRewritesFlowStyleDnsWithoutDuplicatingHeader() {
        val yaml = listOf(
            "mixed-port: 7890",
            "dns: {enable: true, nameserver: [system], enhanced-mode: redir-host}",
            "proxies:",
            "  - name: \"hk-01\"",
        ).joinToString("\n")
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue(res.changed)
        val outLines = res.yaml.lines()
        assertEquals("mixed-port: 7890", outLines[0])
        assertEquals("dns:", outLines[1])
        assertEquals(listOf("mixed-port: 7890", "dns:", "proxies:"), topLevelLines(res.yaml))
        assertEquals(1, outLines.count { it == "dns:" })
        assertTrue(outLines.contains("  enhanced-mode: redir-host"))
        assertTrue(outLines.contains("  enable: true"))
        assertTrue(outLines.contains("  default-nameserver:"))
        assertTrue(outLines.contains("  proxy-server-nameserver:"))
        assertFalse(res.yaml.contains("[system]"))
        assertFalse(res.yaml.contains("nameserver: ["))
        assertTrue(res.yaml.endsWith("proxies:\n  - name: \"hk-01\""))
    }

    @Test
    fun androidDnsEmptyDnsSectionStillKeepsHeaderWithDefaultIndent() {
        val yaml = listOf(
            "mode: rule",
            "dns:",
            "proxies:",
            "  - name: \"hk-01\"",
        ).joinToString("\n")
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue(res.changed)
        val outLines = res.yaml.lines()
        assertEquals(listOf("mode: rule", "dns:", "proxies:"), topLevelLines(res.yaml))
        val dnsIdx = outLines.indexOf("dns:")
        assertEquals("  enable: true", outLines[dnsIdx + 1])
        assertTrue(outLines.contains("  default-nameserver:"))
        assertTrue(outLines.contains("  nameserver:"))
        assertTrue(outLines.contains("  proxy-server-nameserver:"))
        assertEquals(1, outLines.count { it == "dns:" })
        assertTrue(res.yaml.endsWith("proxies:\n  - name: \"hk-01\""))
    }

    @Test
    fun androidDnsHealthyProfileIsReturnedUntouched() {
        val healthy = listOf(
            "mode: rule",
            "dns:",
            "  enable: true",
            "  nameserver:",
            "    - 223.5.5.5",
            "  default-nameserver:",
            "    - 223.5.5.5",
            "  proxy-server-nameserver:",
            "    - 223.5.5.5",
            "proxies:",
            "  - name: \"hk-01\"",
        ).joinToString("\n")
        val res = AndroidDns.ensureAndroidSafe(healthy)
        assertFalse(res.changed)
        assertEquals(healthy, res.yaml)
    }

    // ---- CFG-28：流式 dns 保键 + 默认 fake-ip-filter + ipv6 同步 ----

    @Test
    fun androidDnsFlowStylePreservesNameserverPolicyAndCustomFakeIpFilter() {
        val yaml = listOf(
            "mixed-port: 7890",
            "dns: {enable: true, ipv6: true, enhanced-mode: fake-ip, nameserver: [223.5.5.5], " +
                "nameserver-policy: {\"+.example.com\": [https://dns.example.com/dns-query], \"geosite:cn\": 223.5.5.5}, " +
                "fake-ip-filter: ['*.custom.example', '+.lan'], fake-ip-range: 198.18.0.1/16}",
            "proxies:",
            "  - name: \"hk-01\"",
        ).joinToString("\n")
        val res = AndroidDns.ensureAndroidSafe(yaml, ipv6 = false)
        assertTrue(res.changed)
        val outLines = res.yaml.lines()
        assertEquals(listOf("mixed-port: 7890", "dns:", "proxies:"), topLevelLines(res.yaml))
        // nameserver-policy 与自定义 fake-ip-filter 原样保留，不被生成块吞掉
        assertTrue(res.yaml.contains("  nameserver-policy: {\"+.example.com\": [https://dns.example.com/dns-query], \"geosite:cn\": 223.5.5.5}"))
        assertTrue(outLines.contains("  fake-ip-filter: ['*.custom.example', '+.lan']"))
        assertTrue(outLines.contains("  fake-ip-range: 198.18.0.1/16"))
        // 自定义 fake-ip-filter 在时不再补默认清单，也不重复键
        assertEquals(1, outLines.count { it.trimStart().startsWith("fake-ip-filter:") })
        assertFalse(res.yaml.contains("captive.apple.com"))
        // 自定义 nameserver 保留，不重复生成
        assertTrue(outLines.contains("  nameserver: [223.5.5.5]"))
        assertEquals(1, outLines.count { it.trimStart().startsWith("nameserver:") })
        // ipv6 按入参同步（流式里是 true，入参 false）
        assertTrue(outLines.contains("  ipv6: false"))
        assertEquals(1, outLines.count { it.trimStart().startsWith("ipv6:") })
        assertTrue(res.yaml.endsWith("proxies:\n  - name: \"hk-01\""))
    }

    @Test
    fun androidDnsMultilineFlowStylePreservesNestedPolicy() {
        val yaml = listOf(
            "mode: rule",
            "dns: {",
            "  enable: true,",
            "  nameserver-policy: {",
            "    \"+.example.com\": [system, 119.29.29.29]",
            "  },",
            "  fake-ip-filter: ['*.lan']",
            "}",
            "rules:",
            "  - MATCH,DIRECT",
        ).joinToString("\n")
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue(res.changed)
        assertEquals(listOf("mode: rule", "dns:", "rules:"), topLevelLines(res.yaml))
        // 嵌套 policy 保留且其中 system 清洗为显式安全 DNS
        assertTrue(res.yaml.contains("  nameserver-policy: { \"+.example.com\": [223.5.5.5, 119.29.29.29] }"))
        assertTrue(res.yaml.lines().contains("  fake-ip-filter: ['*.lan']"))
        assertFalse(Regex("system", RegexOption.IGNORE_CASE).containsMatchIn(res.yaml.substringAfter("dns:").substringBefore("\nrules:")))
        assertTrue(res.yaml.endsWith("rules:\n  - MATCH,DIRECT"))
    }

    @Test
    fun androidDnsGeneratedBlockContainsDefaultFakeIpFilter() {
        val yaml = listOf(
            "mode: rule",
            "proxies:",
            "  - name: \"hk-01\"",
        ).joinToString("\n")
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue(res.changed)
        val outLines = res.yaml.lines()
        assertTrue(outLines.contains("  fake-ip-filter:"))
        assertTrue(outLines.contains("    - 'captive.apple.com'"))
        assertTrue(outLines.contains("    - 'connectivitycheck.gstatic.com'"))
        assertTrue(outLines.contains("    - '*.lan'"))
        assertTrue(outLines.contains("    - '+.msftconnecttest.com'"))
        assertEquals(1, outLines.count { it.trimStart().startsWith("fake-ip-filter:") })
    }

    @Test
    fun androidDnsFlowStyleWithoutFakeIpFilterGetsDefaultFilter() {
        val yaml = "dns: {enable: true, nameserver: [system]}"
        val res = AndroidDns.ensureAndroidSafe(yaml)
        assertTrue(res.changed)
        assertTrue(res.yaml.lines().contains("  fake-ip-filter:"))
        assertTrue(res.yaml.lines().contains("    - 'captive.apple.com'"))
        // nameserver 只剩 system 时仍用默认块，不保留流式写法
        assertFalse(res.yaml.contains("nameserver: ["))
    }

    @Test
    fun androidDnsExistingIpv6IsSyncedToParameter() {
        val base = listOf(
            "dns:",
            "  enable: true",
            "  ipv6: false",
            "  nameserver:",
            "    - 223.5.5.5",
            "  default-nameserver:",
            "    - 223.5.5.5",
            "  proxy-server-nameserver:",
            "    - 223.5.5.5",
            "proxies:",
            "  - name: \"hk-01\"",
        ).joinToString("\n")
        val synced = AndroidDns.ensureAndroidSafe(base, ipv6 = true)
        assertTrue("已有 ipv6=false 与入参 true 不一致时必须同步", synced.changed)
        assertTrue(synced.yaml.lines().contains("  ipv6: true"))
        assertFalse(synced.yaml.lines().contains("  ipv6: false"))
        // 与入参一致时健康段原样返回
        val untouched = AndroidDns.ensureAndroidSafe(base, ipv6 = false)
        assertFalse(untouched.changed)
        assertEquals(base, untouched.yaml)
    }
}
