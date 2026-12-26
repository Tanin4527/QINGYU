package cc.tanin.qingyu

import cc.tanin.qingyu.core.remote.RemoteSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSanitizerTest {

    @Test
    fun subscriptionUrlsAndNodeUrisAreRedacted() {
        val line = "10:00:00 [SUB] 深链导入订阅：https://sub.example.com/api/v1/client/subscribe?token=secret123456"
        val out = RemoteSanitizer.redactText(line)
        assertFalse(out.contains("sub.example.com"))
        assertFalse(out.contains("secret123456"))
        assertTrue(out.contains("[链接已脱敏]"))

        val uri = "vless://11111111-2222-3333-4444-555555555555@sg.example.com:443?security=tls#name"
        val out2 = RemoteSanitizer.redactText(uri)
        assertFalse(out2.contains("sg.example.com"))
        assertFalse(out2.contains("11111111-2222"))
    }

    @Test
    fun bearerTokensHexSecretsAndKeyValuesAreRedacted() {
        val bearer = "Bearer abcdefghijklmnop1234567890"
        assertFalse(RemoteSanitizer.redactText(bearer).contains("abcdefghijklmnop"))

        val hex = "控制器 secret 0123456789abcdef0123456789abcdef0123456789abcdef"
        val outHex = RemoteSanitizer.redactText(hex)
        assertFalse(outHex.contains("0123456789abcdef0123"))

        val kv = "password=hunter2 token=abc12345 uuid=550e8400-e29b-41d4-a716-446655440000"
        val outKv = RemoteSanitizer.redactText(kv)
        assertFalse(outKv.contains("hunter2"))
        assertFalse(outKv.contains("abc12345"))
        assertFalse(outKv.contains("550e8400"))
    }

    @Test
    fun sanitizeLogsKeepsLatestLimitAndIsSafeForPlainLines() {
        val lines = (1..150).map { "line-$it" }
        val out = RemoteSanitizer.sanitizeLogs(lines, 100)
        assertEquals(100, out.size)
        assertEquals("line-51", out.first())
        assertEquals("line-150", out.last())
        assertEquals("启动 mihomo 成功", RemoteSanitizer.redactText("启动 mihomo 成功"))
    }
}
