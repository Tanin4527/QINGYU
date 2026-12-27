package cc.tanin.qingyu

import cc.tanin.qingyu.core.parser.DeepLinkParser
import cc.tanin.qingyu.core.parser.DeepLinkRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H-02 深链解析测试：外部请求必须先变成明确类型并要求确认，
 * 导入链接只允许 http/https，摘要不得泄露 URL 路径或查询串。
 */
class DeepLinkParserTest {

    @Test
    fun onAndOffRequireConfirm() {
        val on = DeepLinkParser.parse("qingyu://on")
        assertTrue(on is DeepLinkRequest.Connect)
        assertTrue(on!!.requiresConfirm)

        val off = DeepLinkParser.parse("qingyu://off")
        assertTrue(off is DeepLinkRequest.Disconnect)
        assertTrue(off!!.requiresConfirm)
    }

    @Test
    fun modeAcceptsWhitelistAndDefaultsToRule() {
        assertEquals(
            DeepLinkRequest.SetMode("rule"),
            DeepLinkParser.parse("qingyu://mode?v=rule"),
        )
        assertEquals(
            DeepLinkRequest.SetMode("global"),
            DeepLinkParser.parse("qingyu://mode?v=global"),
        )
        assertEquals(
            DeepLinkRequest.SetMode("direct"),
            DeepLinkParser.parse("qingyu://mode?v=direct"),
        )
        assertEquals(
            DeepLinkRequest.SetMode("rule"),
            DeepLinkParser.parse("qingyu://mode"),
        )
        assertTrue(DeepLinkParser.parse("qingyu://mode?v=direct")!!.requiresConfirm)
    }

    @Test
    fun modeRejectsUnknownValueWithoutConfirm() {
        val request = DeepLinkParser.parse("qingyu://mode?v=everything")
        assertTrue(request is DeepLinkRequest.Unknown)
        assertFalse(request!!.requiresConfirm)
    }

    @Test
    fun importHttpsUrlIsParsedAndSummaryIsRedacted() {
        val request = DeepLinkParser.parse(
            "qingyu://import?url=https%3A%2F%2Fexample.com%2Fsub%2Fconfig.yaml%3Ftoken%3Dabc123&name=%E7%A4%BA%E4%BE%8B%E9%85%8D%E7%BD%AE",
        )

        assertTrue(request is DeepLinkRequest.ImportUrl)
        request as DeepLinkRequest.ImportUrl
        assertTrue(request.requiresConfirm)
        assertEquals("https://example.com/sub/config.yaml?token=abc123", request.url)
        assertEquals("示例配置", request.name)
        assertEquals("example.com", request.host)
        assertEquals("https://example.com/…", request.redactedUrl)
        assertFalse(request.summary.contains("abc123"))
        assertFalse(request.summary.contains("token="))
        assertFalse(request.summary.contains("/sub/"))
    }

    @Test
    fun importHttpUrlIsAccepted() {
        val request = DeepLinkParser.parse(
            "qingyu://import?url=http%3A%2F%2Fexample.com%2Fconfig.yaml",
        )
        assertTrue(request is DeepLinkRequest.ImportUrl)
        assertEquals("http://example.com/…", (request as DeepLinkRequest.ImportUrl).redactedUrl)
    }

    @Test
    fun importRejectsMissingUrlAndNonHttpSchemes() {
        val missing = DeepLinkParser.parse("qingyu://import?name=example")
        assertTrue(missing is DeepLinkRequest.Unknown)
        assertFalse(missing!!.requiresConfirm)

        val file = DeepLinkParser.parse(
            "qingyu://import?url=file%3A%2F%2F%2Fsdcard%2Fconfig.yaml",
        )
        assertTrue(file is DeepLinkRequest.Unknown)
        assertFalse(file!!.requiresConfirm)

        val script = DeepLinkParser.parse(
            "qingyu://import?url=javascript%3Aalert(1)",
        )
        assertTrue(script is DeepLinkRequest.Unknown)
    }

    @Test
    fun nodeAndUpdateRequireConfirm() {
        val node = DeepLinkParser.parse("qingyu://node?id=hk1")
        assertEquals(DeepLinkRequest.SelectNode("hk1"), node)
        assertTrue(node!!.requiresConfirm)

        val missingNode = DeepLinkParser.parse("qingyu://node")
        assertTrue(missingNode is DeepLinkRequest.Unknown)
        assertFalse(missingNode!!.requiresConfirm)

        val update = DeepLinkParser.parse("qingyu://update")
        assertTrue(update is DeepLinkRequest.RefreshSubscriptions)
        assertTrue(update!!.requiresConfirm)
    }

    @Test
    fun unknownHostAndNonQingyuLinksDoNotExecute() {
        val unknown = DeepLinkParser.parse("qingyu://wipe-everything")
        assertTrue(unknown is DeepLinkRequest.Unknown)
        assertFalse(unknown!!.requiresConfirm)

        assertNull(DeepLinkParser.parse("https://example.com/config.yaml"))
        assertNull(DeepLinkParser.parse(""))
        assertNull(DeepLinkParser.parse(null))
    }

    @Test
    fun actionViewAcceptsYamlAndConfFiles() {
        val yaml = DeepLinkParser.parseActionView(
            rawUri = "content://com.example.provider/document/config.yaml",
            mimeType = "application/octet-stream",
            source = "com.example.provider",
        )
        assertTrue(yaml is DeepLinkRequest.ImportFile)
        yaml as DeepLinkRequest.ImportFile
        assertTrue(yaml.requiresConfirm)
        assertEquals("config.yaml", yaml.fileName)
        assertTrue(yaml.summary.contains("com.example.provider"))
        assertFalse(yaml.summary.contains("content://"))

        val conf = DeepLinkParser.parseActionView(
            rawUri = "file:///storage/emulated/0/Download/example.conf",
            mimeType = null,
        )
        assertTrue(conf is DeepLinkRequest.ImportFile)
        assertEquals("example.conf", (conf as DeepLinkRequest.ImportFile).fileName)
    }

    @Test
    fun actionViewAcceptsYamlMimeWithoutConfigExtension() {
        val request = DeepLinkParser.parseActionView(
            rawUri = "content://com.example.provider/document/12345",
            mimeType = "application/x-yaml; charset=utf-8",
        )
        assertTrue(request is DeepLinkRequest.ImportFile)
        assertTrue(request!!.requiresConfirm)
    }

    @Test
    fun actionViewRejectsGenericTextAndNonFileSchemes() {
        assertNull(
            DeepLinkParser.parseActionView(
                rawUri = "content://com.example.provider/document/notes.txt",
                mimeType = "text/plain",
            ),
        )
        assertNull(
            DeepLinkParser.parseActionView(
                rawUri = "content://com.example.provider/document/12345",
                mimeType = "text/plain",
            ),
        )
        assertNull(
            DeepLinkParser.parseActionView(
                rawUri = "https://example.com/config.yaml",
                mimeType = "application/yaml",
            ),
        )
    }

    @Test
    fun redactUrlKeepsOnlySchemeHostAndPort() {
        assertEquals(
            "https://example.com:8443/…",
            DeepLinkParser.redactUrl(
                "https://user:password@example.com:8443/sub/config.yaml?token=abc123#fragment",
            ),
        )
        assertEquals("链接已脱敏", DeepLinkParser.redactUrl("not a url"))
    }
}
