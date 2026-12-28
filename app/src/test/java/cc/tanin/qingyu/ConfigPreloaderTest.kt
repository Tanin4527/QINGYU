package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.ConfigPreloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * HOT-29 · ConfigPreloader 单元测试：
 * - 指纹（SHA-256 稳定 / 正文不同指纹不同）；
 * - 预加载缓存 hit / miss / invalidate / clear / status、TTL 过期、LRU 淘汰；
 * - canHotReload：节点 / 策略组 / 规则 / DNS / provider 变更可热切，
 *   listener / tun / external-controller / mixed-port 等底座键与未知键变更不可热切；
 * - PUT /configs?force=true 请求体构造与响应解析。
 * 样例一律使用 example.com 占位，不含任何真实订阅或密钥。
 */
class ConfigPreloaderTest {

    private val baseYaml = """
        mixed-port: 7890
        mode: rule
        external-controller: 127.0.0.1:9090
        tun:
          enable: true
          stack: mixed
        dns:
          enable: true
          nameserver:
            - 223.5.5.5
        proxies:
          - {name: HK1, type: vless, server: hk1.example.com, port: 443, uuid: 11111111-2222-3333-4444-555555555555}
        proxy-groups:
          - {name: PROXY, type: select, proxies: [HK1, DIRECT]}
        rules:
          - MATCH,PROXY
    """.trimIndent() + "\n"

    // ============================================================ 指纹

    @Test fun fingerprintIsStableSha256Hex() {
        val fp = ConfigPreloader.fingerprint(baseYaml)
        assertEquals(64, fp.length)
        assertTrue(fp.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(fp, ConfigPreloader.fingerprint(baseYaml))
        // 已知向量：SHA-256("") 与 SHA-256("abc")
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            ConfigPreloader.fingerprint(""),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ConfigPreloader.fingerprint("abc"),
        )
        assertNotEquals(fp, ConfigPreloader.fingerprint(baseYaml + "# x\n"))
    }

    // ============================================================ 缓存 hit / invalidate / status

    @Test fun putThenHitByYamlAndFingerprint() {
        var now = 1_000L
        val preloader = ConfigPreloader(clock = { now })
        val fp = preloader.put(baseYaml)
        assertEquals(ConfigPreloader.fingerprint(baseYaml), fp)

        val byYaml = preloader.hit(baseYaml)
        assertNotNull(byYaml)
        assertEquals(baseYaml, byYaml!!.yaml)
        assertEquals(1_000L, byYaml.validatedAtMs)
        assertEquals(baseYaml.toByteArray(Charsets.UTF_8).size, byYaml.byteSize)

        assertEquals(byYaml, preloader.hitByFingerprint(fp))

        // 未存入的配置 miss；空白正文 miss
        assertNull(preloader.hit(baseYaml + "rules:\n  - MATCH,DIRECT\n"))
        assertNull(preloader.hit("  \n"))
        assertNull(preloader.hitByFingerprint("0".repeat(64)))

        now = 2_000L
        val status = preloader.status()
        assertEquals(1, status.size)
        assertEquals(listOf(fp), status.fingerprints)
        assertEquals(1_000L, status.latestValidatedAtMs)
        assertEquals(byYaml.byteSize, status.totalBytes)
    }

    @Test fun invalidateAndClear() {
        val preloader = ConfigPreloader(clock = { 0L })
        val other = baseYaml.replace("HK1", "JP1")
        preloader.put(baseYaml)
        preloader.put(other)
        assertEquals(2, preloader.status().size)

        assertTrue(preloader.invalidate(baseYaml))
        assertFalse(preloader.invalidate(baseYaml)) // 重复失效返回 false
        assertNull(preloader.hit(baseYaml))
        assertNotNull(preloader.hit(other))

        assertTrue(preloader.invalidateByFingerprint(ConfigPreloader.fingerprint(other)))
        assertEquals(0, preloader.status().size)
        assertNull(preloader.status().latestValidatedAtMs)

        preloader.put(baseYaml)
        preloader.clear()
        assertEquals(0, preloader.status().size)
        assertNull(preloader.hit(baseYaml))
    }

    @Test fun rePutSameYamlRefreshesTimestampWithoutDuplicating() {
        var now = 100L
        val preloader = ConfigPreloader(clock = { now })
        preloader.put(baseYaml)
        now = 500L
        preloader.put(baseYaml)
        assertEquals(1, preloader.status().size)
        assertEquals(500L, preloader.hit(baseYaml)!!.validatedAtMs)
    }

    @Test fun ttlExpiryEvictsOnHitAndStatus() {
        var now = 0L
        val preloader = ConfigPreloader(ttlMs = 1_000L, clock = { now })
        preloader.put(baseYaml)
        now = 1_000L
        assertNotNull(preloader.hit(baseYaml)) // 恰好等于 TTL 仍有效
        now = 1_001L
        assertNull(preloader.hit(baseYaml))
        assertEquals(0, preloader.status().size)

        // ttlMs <= 0 表示不过期
        val forever = ConfigPreloader(ttlMs = 0L, clock = { now })
        forever.put(baseYaml, validatedAtMs = 0L)
        now = Long.MAX_VALUE / 2
        assertNotNull(forever.hit(baseYaml))
    }

    @Test fun lruEvictsLeastRecentlyHit() {
        val preloader = ConfigPreloader(maxEntries = 2, ttlMs = 0L, clock = { 0L })
        val a = "proxies: []\n# a\n"
        val b = "proxies: []\n# b\n"
        val c = "proxies: []\n# c\n"
        preloader.put(a)
        preloader.put(b)
        assertNotNull(preloader.hit(a)) // a 变为最近使用，b 成为最久未用
        preloader.put(c)
        assertEquals(2, preloader.status().size)
        assertNull(preloader.hit(b))
        assertNotNull(preloader.hit(a))
        assertNotNull(preloader.hit(c))
        // status 指纹顺序：最久未用在前
        assertEquals(
            listOf(ConfigPreloader.fingerprint(a), ConfigPreloader.fingerprint(c)),
            preloader.status().fingerprints,
        )
    }

    @Test fun blankYamlAndBadCapacityRejected() {
        val preloader = ConfigPreloader()
        try {
            preloader.put("  \n")
            fail("空白 candidate 应被拒绝")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            ConfigPreloader(maxEntries = 0)
            fail("maxEntries=0 应被拒绝")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    // ============================================================ canHotReload：可热切

    @Test fun identicalAndCosmeticOnlyChangesCanHotReload() {
        assertTrue(ConfigPreloader.canHotReload(baseYaml, baseYaml))
        // 仅注释 / 空行 / 行尾空白 / CRLF 差异
        val cosmetic = "# 新注释\n\n" + baseYaml.replace("\n", "  \r\n")
        assertTrue(ConfigPreloader.canHotReload(baseYaml, cosmetic))
        assertEquals(emptyList<String>(), ConfigPreloader.hotReloadBlockers(baseYaml, cosmetic))
    }

    @Test fun proxyGroupRuleDnsProviderChangesCanHotReload() {
        // 节点变更
        assertTrue(
            ConfigPreloader.canHotReload(
                baseYaml,
                baseYaml.replace("hk1.example.com", "hk2.example.com"),
            ),
        )
        // 策略组变更
        assertTrue(
            ConfigPreloader.canHotReload(
                baseYaml,
                baseYaml.replace("proxies: [HK1, DIRECT]", "proxies: [HK1, DIRECT, REJECT]"),
            ),
        )
        // 规则变更（新增规则行）
        assertTrue(
            ConfigPreloader.canHotReload(
                baseYaml,
                baseYaml.replace("- MATCH,PROXY", "- DOMAIN,example.com,DIRECT\n  - MATCH,PROXY"),
            ),
        )
        // DNS 变更
        assertTrue(
            ConfigPreloader.canHotReload(
                baseYaml,
                baseYaml.replace("223.5.5.5", "119.29.29.29"),
            ),
        )
        // 新增 proxy-providers / rule-providers / hosts 段
        assertTrue(
            ConfigPreloader.canHotReload(
                baseYaml,
                baseYaml + """
                    proxy-providers:
                      sub1:
                        type: http
                        url: "https://example.com/sub.yaml"
                        interval: 3600
                    rule-providers:
                      ads:
                        type: http
                        behavior: domain
                        url: "https://example.com/ads.yaml"
                    hosts:
                      example.com: 127.0.0.1
                """.trimIndent() + "\n",
            ),
        )
        // 删除 rules 段也属于白名单内变更
        assertTrue(
            ConfigPreloader.canHotReload(
                baseYaml,
                baseYaml.replace("rules:\n  - MATCH,PROXY\n", ""),
            ),
        )
    }

    // ============================================================ canHotReload：不可热切

    @Test fun baseKeyChangesCannotHotReload() {
        val cases = mapOf(
            "mixed-port" to baseYaml.replace("mixed-port: 7890", "mixed-port: 7891"),
            "external-controller" to
                baseYaml.replace("127.0.0.1:9090", "127.0.0.1:9091"),
            "tun" to baseYaml.replace("stack: mixed", "stack: gvisor"),
            "mode" to baseYaml.replace("mode: rule", "mode: global"),
        )
        for ((key, changed) in cases) {
            assertFalse("$key 变更不应热切", ConfigPreloader.canHotReload(baseYaml, changed))
            assertEquals(listOf(key), ConfigPreloader.hotReloadBlockers(baseYaml, changed))
        }
        // 新增 listeners / secret 底座段
        val withListeners = baseYaml + """
            listeners:
              - {name: in1, type: socks, port: 1080}
            secret: "example-secret"
        """.trimIndent() + "\n"
        assertFalse(ConfigPreloader.canHotReload(baseYaml, withListeners))
        assertEquals(
            listOf("listeners", "secret"),
            ConfigPreloader.hotReloadBlockers(baseYaml, withListeners),
        )
        // 删除 tun 段同样不可热切
        val noTun = baseYaml.replace("tun:\n  enable: true\n  stack: mixed\n", "")
        assertFalse(ConfigPreloader.canHotReload(baseYaml, noTun))
        assertEquals(listOf("tun"), ConfigPreloader.hotReloadBlockers(baseYaml, noTun))
    }

    @Test fun unknownKeyAndEmptyNewYamlCannotHotReload() {
        val unknown = baseYaml + "some-future-key: true\n"
        assertFalse(ConfigPreloader.canHotReload(baseYaml, unknown))
        assertEquals(
            listOf("some-future-key"),
            ConfigPreloader.hotReloadBlockers(baseYaml, unknown),
        )
        // 热切键与底座键同时变更 → 整体不可热切，只报底座键
        val mixed = baseYaml
            .replace("hk1.example.com", "hk2.example.com")
            .replace("mixed-port: 7890", "mixed-port: 7891")
        assertFalse(ConfigPreloader.canHotReload(baseYaml, mixed))
        assertEquals(listOf("mixed-port"), ConfigPreloader.hotReloadBlockers(baseYaml, mixed))

        assertFalse(ConfigPreloader.canHotReload(baseYaml, ""))
        assertFalse(ConfigPreloader.canHotReload(baseYaml, "  \n# only comment\n"))
        assertEquals(listOf("<empty>"), ConfigPreloader.hotReloadBlockers(baseYaml, ""))
        // 旧配置为空、新配置含底座键 → 不可热切（无从确认底座一致）
        assertFalse(ConfigPreloader.canHotReload("", baseYaml))
    }

    @Test fun topLevelSectionsSplitAndNormalize() {
        val sections = ConfigPreloader.topLevelSections(baseYaml)
        assertEquals(
            setOf("mixed-port", "mode", "external-controller", "tun", "dns", "proxies", "proxy-groups", "rules"),
            sections.keys,
        )
        assertEquals("mixed-port: 7890", sections["mixed-port"])
        assertTrue(sections["tun"]!!.contains("  stack: mixed"))
        // 流式写法与块级写法只要正文不同就视为变更（保守）
        assertFalse(
            ConfigPreloader.canHotReload(
                "mixed-port: 7890\ntun: {enable: true}\n",
                "mixed-port: 7890\ntun:\n  enable: true\n",
            ),
        )
        // 文档标记不影响判定
        assertTrue(ConfigPreloader.canHotReload(baseYaml, "---\n$baseYaml...\n"))
    }

    // ============================================================ PUT /configs?force=true

    @Test fun buildPutConfigsRequestByPayloadAndPath() {
        val byPayload = ConfigPreloader.buildPutConfigsRequest(baseYaml)
        assertEquals("PUT", byPayload.method)
        assertEquals("/configs?force=true", byPayload.path)
        // payload 须为 JSON 字符串且完整还原正文（引号 / 换行已转义）
        assertTrue(byPayload.bodyJson.startsWith("{\"payload\":\""))
        assertTrue(byPayload.bodyJson.contains("mixed-port: 7890\\n"))
        assertFalse(byPayload.bodyJson.contains("\n"))

        val byPath = ConfigPreloader.buildPutConfigsRequestByPath("/data/example/config.yaml")
        assertEquals("PUT", byPath.method)
        assertEquals("/configs?force=true", byPath.path)
        assertEquals("{\"path\":\"/data/example/config.yaml\"}", byPath.bodyJson)

        try {
            ConfigPreloader.buildPutConfigsRequest(" \n")
            fail("空白正文应被拒绝")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            ConfigPreloader.buildPutConfigsRequestByPath("")
            fail("空白路径应被拒绝")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun parsePutConfigsResponseSuccessAndErrors() {
        val ok204 = ConfigPreloader.parsePutConfigsResponse(204, "")
        assertTrue(ok204.success)
        assertEquals(204, ok204.statusCode)
        assertEquals("", ok204.message)
        assertTrue(ConfigPreloader.parsePutConfigsResponse(200, null).success)

        val jsonError = ConfigPreloader.parsePutConfigsResponse(
            400,
            """{"message":"yaml: unmarshal errors"}""",
        )
        assertFalse(jsonError.success)
        assertEquals(400, jsonError.statusCode)
        assertEquals("yaml: unmarshal errors", jsonError.message)

        val plainError = ConfigPreloader.parsePutConfigsResponse(500, "internal error")
        assertFalse(plainError.success)
        assertEquals("internal error", plainError.message)

        val emptyError = ConfigPreloader.parsePutConfigsResponse(401, null)
        assertFalse(emptyError.success)
        assertEquals("HTTP 401", emptyError.message)

        // 超长非 JSON 错误体截断，避免日志刷屏
        val longError = ConfigPreloader.parsePutConfigsResponse(502, "x".repeat(500))
        assertEquals(200, longError.message.length)
    }
}
