package cc.tanin.qingyu.core.rewrite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RW-154 明文 HTTP 重写引擎测试：Surge / Loon / QX 三种 Rewrite 语法
 * 各覆盖重定向、拒绝、改请求头；关闭开关与非明文 HTTP 原样透传
 * （同一实例）；不支持的动作进 LossReport，已支持的不报跳过；
 * 吞吐基准可运行并输出数据。样例一律 example.com 占位。
 */
class RewriteEngineTest {

    private fun request(
        url: String = "http://api.example.com/v1/items",
        headers: List<HttpHeader> = listOf(
            HttpHeader("Host", "api.example.com"),
            HttpHeader("User-Agent", "Example/1.0"),
        ),
    ): HttpRequestHead = HttpRequestHead(method = "GET", url = url, headers = headers)

    private fun engineFrom(
        text: String,
        source: RewriteSource,
    ): Pair<RewriteEngine, RewriteRuleParser.ParseResult> {
        val parsed = RewriteRuleParser.parse(text, source)
        return RewriteEngine(parsed.rules, enabled = true) to parsed
    }

    // ------------------------------------------------------------ Surge

    @Test
    fun surgeRedirect302WithCaptureGroup() {
        val (engine, parsed) = engineFrom(
            """
            [URL Rewrite]
            ^http://old\.example\.com/(.*) https://new.example.com/${'$'}1 302
            """.trimIndent(),
            RewriteSource.SURGE,
        )
        assertTrue(parsed.lossReport.isEmpty)
        val outcome = engine.process(request(url = "http://old.example.com/a/b?x=1"))
        val response = outcome as RewriteOutcome.LocalResponse
        assertEquals(302, response.status)
        assertEquals("https://new.example.com/a/b?x=1", response.header("Location"))
        assertEquals(0, response.body.size)
    }

    @Test
    fun surgeRedirect307KeepsStatusAndPathSuffix() {
        val (engine, _) = engineFrom(
            """^http://www\.example\.com http://example.com 307""",
            RewriteSource.SURGE,
        )
        val outcome = engine.process(request(url = "http://www.example.com/path"))
        val response = outcome as RewriteOutcome.LocalResponse
        assertEquals(307, response.status)
        assertEquals("http://example.com/path", response.header("Location"))
    }

    @Test
    fun surgeRejectFamily() {
        val (engine, parsed) = engineFrom(
            """
            [URL Rewrite]
            ^http://ad\.example\.com/ _ reject
            ^http://empty\.example\.com/ _ reject-200
            ^http://gif\.example\.com/ _ reject-tinygif
            ^http://dict\.example\.com/ _ reject-dict
            ^http://array\.example\.com/ _ reject-array
            """.trimIndent(),
            RewriteSource.SURGE,
        )
        assertTrue(parsed.lossReport.isEmpty)
        assertEquals(5, parsed.rules.size)

        val notFound = engine.process(request(url = "http://ad.example.com/banner"))
            as RewriteOutcome.LocalResponse
        assertEquals(404, notFound.status)
        assertEquals(0, notFound.body.size)

        val empty = engine.process(request(url = "http://empty.example.com/x"))
            as RewriteOutcome.LocalResponse
        assertEquals(200, empty.status)
        assertEquals(0, empty.body.size)
        assertEquals("0", empty.header("Content-Length"))

        val gif = engine.process(request(url = "http://gif.example.com/pixel"))
            as RewriteOutcome.LocalResponse
        assertEquals(200, gif.status)
        assertEquals("image/gif", gif.header("Content-Type"))
        assertEquals(43, gif.body.size)
        assertEquals("GIF89a", String(gif.body.copyOfRange(0, 6), Charsets.US_ASCII))

        val dict = engine.process(request(url = "http://dict.example.com/x"))
            as RewriteOutcome.LocalResponse
        assertEquals("{}", String(dict.body, Charsets.UTF_8))

        val array = engine.process(request(url = "http://array.example.com/x"))
            as RewriteOutcome.LocalResponse
        assertEquals("[]", String(array.body, Charsets.UTF_8))
    }

    @Test
    fun surgeHeaderRewriteAddDeleteReplace() {
        val (engine, parsed) = engineFrom(
            """
            [Header Rewrite]
            http-request ^http://api\.example\.com/ header-replace User-Agent Qingyu/1.0
            http-request ^http://api\.example\.com/ header-add X-Rewrite on
            http-request ^http://api\.example\.com/ header-del X-Track
            http-response ^http://api\.example\.com/ header-add X-Resp nope
            """.trimIndent(),
            RewriteSource.SURGE,
        )
        // 响应头改写不在本层范围：记一条损失，其余三条不报跳过。
        assertEquals(3, parsed.rules.size)
        assertEquals(1, parsed.lossReport.items.size)
        assertEquals("rewrite.unsupported", parsed.lossReport.items[0].code)

        val outcome = engine.process(
            request(
                headers = listOf(
                    HttpHeader("Host", "api.example.com"),
                    HttpHeader("User-Agent", "Example/1.0"),
                    HttpHeader("X-Track", "abc"),
                ),
            ),
        )
        val forwarded = (outcome as RewriteOutcome.Forward).request
        assertEquals("Qingyu/1.0", forwarded.header("User-Agent"))
        assertEquals("on", forwarded.header("X-Rewrite"))
        assertEquals(null, forwarded.header("X-Track"))
    }

    @Test
    fun surgeTransparentRewriteSyncsHostAndAppliesOnce() {
        val (engine, _) = engineFrom(
            """
            [URL Rewrite]
            ^http://mirror\.example\.com https://api.example.com header
            ^https://api\.example\.com https://other.example.com header
            """.trimIndent(),
            RewriteSource.SURGE,
        )
        val outcome = engine.process(
            request(
                url = "http://mirror.example.com/v1",
                headers = listOf(HttpHeader("Host", "mirror.example.com")),
            ),
        )
        val forwarded = (outcome as RewriteOutcome.Forward).request
        // 只取第一条透明改写，第二条不再叠加。
        assertEquals("https://api.example.com/v1", forwarded.url)
        assertEquals("api.example.com", forwarded.header("Host"))
    }

    // ------------------------------------------------------------ Loon

    @Test
    fun loonRedirectRejectAndHeader() {
        val (engine, parsed) = engineFrom(
            """
            [Rewrite]
            ^http://old\.example\.com/(.*) https://new.example.com/${'$'}1 302
            ^http://ad\.example\.com/ reject-200
            ^http://api\.example\.com/ request-header User-Agent Qingyu Agent/1.0
            ^http://api\.example\.com/ request-header-del X-Track
            ^http://api\.example\.com/ response-body old new
            """.trimIndent(),
            RewriteSource.LOON,
        )
        assertEquals(4, parsed.rules.size)
        assertEquals(1, parsed.lossReport.items.size)
        assertEquals("rewrite.unsupported", parsed.lossReport.items[0].code)

        val redirect = engine.process(request(url = "http://old.example.com/x"))
            as RewriteOutcome.LocalResponse
        assertEquals(302, redirect.status)
        assertEquals("https://new.example.com/x", redirect.header("Location"))

        val reject = engine.process(request(url = "http://ad.example.com/banner"))
            as RewriteOutcome.LocalResponse
        assertEquals(200, reject.status)
        assertEquals(0, reject.body.size)

        val forwarded = (engine.process(
            request(
                headers = listOf(
                    HttpHeader("Host", "api.example.com"),
                    HttpHeader("User-Agent", "Example/1.0"),
                    HttpHeader("X-Track", "abc"),
                ),
            ),
        ) as RewriteOutcome.Forward).request
        assertEquals("Qingyu Agent/1.0", forwarded.header("User-Agent"))
        assertEquals(null, forwarded.header("X-Track"))
    }

    @Test
    fun loonHeaderColonFormAndAdd() {
        val (engine, parsed) = engineFrom(
            """
            [Rewrite]
            ^http://api\.example\.com/ request-header X-Mode: rewrite
            ^http://api\.example\.com/ request-header-add X-Extra extra-value
            """.trimIndent(),
            RewriteSource.LOON,
        )
        assertTrue(parsed.lossReport.isEmpty)
        val forwarded = (engine.process(request()) as RewriteOutcome.Forward).request
        assertEquals("rewrite", forwarded.header("X-Mode"))
        assertEquals("extra-value", forwarded.header("X-Extra"))
    }

    // ------------------------------------------------------------ QX

    @Test
    fun qxRedirectRejectAndRegexHeader() {
        val (engine, parsed) = engineFrom(
            """
            [rewrite_local]
            ^http://old\.example\.com/(.*) url 307 https://new.example.com/${'$'}1
            ^http://ad\.example\.com/ url reject-img
            ^http://api\.example\.com/ url request-header (\r\n)User-Agent:.+(\r\n) request-header ${'$'}1User-Agent: Qingyu/1.0${'$'}2
            ^http://api\.example\.com/ url echo-response text/plain hello
            """.trimIndent(),
            RewriteSource.QUANTUMULT_X,
        )
        assertEquals(3, parsed.rules.size)
        assertEquals(1, parsed.lossReport.items.size)
        assertEquals("rewrite.unsupported", parsed.lossReport.items[0].code)

        val redirect = engine.process(request(url = "http://old.example.com/x"))
            as RewriteOutcome.LocalResponse
        assertEquals(307, redirect.status)
        assertEquals("https://new.example.com/x", redirect.header("Location"))

        val gif = engine.process(request(url = "http://ad.example.com/pixel"))
            as RewriteOutcome.LocalResponse
        assertEquals(200, gif.status)
        assertEquals("image/gif", gif.header("Content-Type"))

        val forwarded = (engine.process(request()) as RewriteOutcome.Forward).request
        assertEquals("Qingyu/1.0", forwarded.header("User-Agent"))
        assertEquals("api.example.com", forwarded.header("Host"))
    }

    // ------------------------------------------------------------ 开关与透传

    @Test
    fun disabledByDefaultPassesThroughSameInstance() {
        val parsed = RewriteRuleParser.parse(
            "^http://ad\\.example\\.com/ reject-200",
            RewriteSource.LOON,
        )
        val engine = RewriteEngine(parsed.rules) // enabled 缺省 false
        val req = request(url = "http://ad.example.com/banner")
        val outcome = engine.process(req)
        assertTrue(outcome is RewriteOutcome.PassThrough)
        assertSame(req, (outcome as RewriteOutcome.PassThrough).request)
    }

    @Test
    fun httpsAndNoMatchPassThroughSameInstance() {
        val (engine, _) = engineFrom(
            "^https?://ad\\.example\\.com/ reject-200",
            RewriteSource.LOON,
        )
        val httpsReq = request(url = "https://ad.example.com/banner")
        assertSame(
            httpsReq,
            (engine.process(httpsReq) as RewriteOutcome.PassThrough).request,
        )
        val otherReq = request(url = "http://other.example.com/")
        assertSame(
            otherReq,
            (engine.process(otherReq) as RewriteOutcome.PassThrough).request,
        )
    }

    @Test
    fun headerSetReplacesDuplicatesAndAddKeeps() {
        val (engine, _) = engineFrom(
            """
            [Rewrite]
            ^http://api\.example\.com/ request-header X-Mode single
            ^http://api\.example\.com/ request-header-add X-Tag second
            """.trimIndent(),
            RewriteSource.LOON,
        )
        val forwarded = (engine.process(
            request(
                headers = listOf(
                    HttpHeader("X-Mode", "a"),
                    HttpHeader("x-mode", "b"),
                    HttpHeader("X-Tag", "first"),
                ),
            ),
        ) as RewriteOutcome.Forward).request
        assertEquals(1, forwarded.headers.count { it.name.equals("X-Mode", true) })
        assertEquals("single", forwarded.header("X-Mode"))
        assertEquals(
            listOf("first", "second"),
            forwarded.headers.filter { it.name == "X-Tag" }.map { it.value },
        )
    }

    // ------------------------------------------------------------ 解析损失

    @Test
    fun parserReportsInvalidRegexAndUnknownSource() {
        val parsed = RewriteRuleParser.parse(
            "^http://([invalid reject-200",
            RewriteSource.LOON,
        )
        assertTrue(parsed.rules.isEmpty())
        assertEquals(1, parsed.lossReport.items.size)
        assertEquals("rewrite.invalid-regex", parsed.lossReport.items[0].code)

        val unknown = RewriteRuleParser.parse("^http://ad\\.example\\.com/ reject-200")
        assertTrue(unknown.rules.isEmpty())
        assertEquals("rewrite.unknown-source", unknown.lossReport.items[0].code)
    }

    @Test
    fun parserAutoDetectsSourceBySection() {
        val surge = RewriteRuleParser.parse(
            "[URL Rewrite]\n^http://ad\\.example\\.com/ _ reject-200",
        )
        assertEquals(1, surge.rules.size)
        assertEquals(RewriteSource.SURGE, surge.rules[0].source)

        val qx = RewriteRuleParser.parse(
            "[rewrite_local]\n^http://ad\\.example\\.com/ url reject-200",
        )
        assertEquals(1, qx.rules.size)
        assertEquals(RewriteSource.QUANTUMULT_X, qx.rules[0].source)

        val loon = RewriteRuleParser.parse(
            "[Rewrite]\n^http://ad\\.example\\.com/ reject-200",
        )
        assertEquals(1, loon.rules.size)
        assertEquals(RewriteSource.LOON, loon.rules[0].source)
    }

    @Test
    fun parserIgnoresOtherSectionsAndComments() {
        val parsed = RewriteRuleParser.parse(
            """
            #!name=示例插件
            [Rule]
            DOMAIN-SUFFIX,example.com,DIRECT
            [Rewrite]
            # 注释行
            ^http://ad\.example\.com/ reject-200
            [MITM]
            hostname = *.example.com
            """.trimIndent(),
            RewriteSource.LOON,
        )
        assertEquals(1, parsed.rules.size)
        assertTrue(parsed.lossReport.isEmpty)
    }

    // ------------------------------------------------------------ 基准

    @Test
    fun benchmarkProducesThroughputData() {
        val result = RewriteBenchmark.run(iterations = 2_000, warmup = 200)
        println(result.summary())
        assertEquals(2_000, result.iterations)
        assertTrue(result.disabledNsPerOp >= 0)
        assertTrue(result.enabledNoMatchNsPerOp >= 0)
        assertTrue(result.enabledMatchNsPerOp >= 0)
        // 每轮：关闭 1 + 未命中 1 + 命中 (2 + 4 个头) = 8。
        assertEquals(8L * (2_000 + 200), result.checksum)
        assertTrue(result.summary().contains("ns/op"))
    }
}
