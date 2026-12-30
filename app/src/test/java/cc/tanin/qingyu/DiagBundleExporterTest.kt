package cc.tanin.qingyu

import cc.tanin.qingyu.core.remote.DiagBundleExporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class DiagBundleExporterTest {

    @Test
    fun subscriptionUrlAndSecretsAreRedacted() {
        val log = "21:57:10 [SUB] 拉取订阅 https://sub.example.com/api/v1/client/subscribe?token=abc123secret " +
            "secret=hunter2secret password: p@ssw0rd-value Bearer abcdefghijklmnop"
        val out = DiagBundleExporter.redactDiagText(log)
        assertFalse(out.contains("sub.example.com"))
        assertFalse(out.contains("abc123secret"))
        assertFalse(out.contains("hunter2secret"))
        assertFalse(out.contains("p@ssw0rd-value"))
        assertFalse(out.contains("abcdefghijklmnop"))
        // 时间戳保留可读
        assertTrue(out.startsWith("21:57:10"))
    }

    @Test
    fun nodeServerHostAndPublicIpsAreRedacted() {
        val config = """
            proxies:
              - name: node-a
                type: vless
                server: sg-node.example.net
                port: 443
                uuid: 550e8400-e29b-41d4-a716-446655440000
              - name: node-b
                type: ss
                server: 203.0.113.77
                password: "example-quoted-value"
              - name: node-c
                type: trojan
                server: singlelabelhost
            external-controller: 127.0.0.1:9090
            secret: controller-secret-value
        """.trimIndent()
        val out = DiagBundleExporter.redactDiagText(config)
        assertFalse(out.contains("sg-node.example.net"))
        assertFalse(out.contains("203.0.113.77"))
        assertFalse(out.contains("singlelabelhost"))
        assertFalse(out.contains("550e8400"))
        assertFalse(out.contains("example-quoted-value"))
        assertFalse(out.contains("controller-secret-value"))
        // 回环控制器地址与结构保留
        assertTrue(out.contains("127.0.0.1:9090"))
        assertTrue(out.contains("server: [已脱敏]"))
        assertTrue(out.contains("password: \"[已脱敏]\""))
    }

    @Test
    fun ipv6DomainAndMacInFreeTextAreRedacted() {
        val log = "dial tcp [2001:db8:85a3::8a2e:370:7334]:443 failed, retry 2001:db8::1 via " +
            "gateway.example.org mac aa:bb:cc:dd:ee:ff version v1.19.36 file mihomo.log"
        val out = DiagBundleExporter.redactDiagText(log)
        assertFalse(out.contains("2001:db8"))
        assertFalse(out.contains("gateway.example.org"))
        assertFalse(out.contains("aa:bb:cc:dd:ee:ff"))
        assertTrue(out.contains("v1.19.36"))
        assertTrue(out.contains("mihomo.log"))
    }

    @Test
    fun envJsonContainsRequiredFields() {
        val json = DiagBundleExporter.buildEnvJson(
            DiagBundleExporter.DiagEnv(
                exportedAt = "2026-12-30T21:57:10+08:00",
                appVersion = "0.3.31",
                appVersionCode = 39,
                coreVersion = "v1.19.36",
                bundledCoreVersion = "v1.19.36",
                coreRunning = true,
                runMode = "root",
                fdCount = 42,
                pssKb = 123456,
                androidSdk = 35,
            )
        )
        assertTrue(json.contains("\"appVersion\": \"0.3.31\""))
        assertTrue(json.contains("\"coreVersion\": \"v1.19.36\""))
        assertTrue(json.contains("\"runMode\": \"root\""))
        assertTrue(json.contains("\"fdCount\": 42"))
        assertTrue(json.contains("\"pssKb\": 123456"))
    }

    @Test
    fun zipContainsThreeEntriesWithoutSensitiveStrings() {
        val log = DiagBundleExporter.redactDiagText("connect sg-node.example.net token=abc123secret")
        val config = DiagBundleExporter.redactDiagText("server: 203.0.113.77\nsecret: hunter2secret")
        val env = DiagBundleExporter.buildEnvJson(
            DiagBundleExporter.DiagEnv(
                exportedAt = "2026-12-30T21:57:10+08:00",
                appVersion = "0.3.31",
                appVersionCode = 39,
                coreVersion = "",
                bundledCoreVersion = "v1.19.36",
                coreRunning = false,
                runMode = "vpn",
                fdCount = 7,
                pssKb = 1024,
                androidSdk = 35,
            )
        )
        val bytes = ByteArrayOutputStream().also { out ->
            DiagBundleExporter.writeZip(log, config, env, out, entryTimeMs = 1_700_000_000_000L)
        }.toByteArray()

        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                entry = zip.nextEntry
            }
        }
        assertEquals(
            listOf(DiagBundleExporter.LOG_ENTRY, DiagBundleExporter.CONFIG_ENTRY, DiagBundleExporter.ENV_ENTRY),
            entries.keys.toList(),
        )
        val all = entries.values.joinToString("\n")
        assertFalse(all.contains("sg-node.example.net"))
        assertFalse(all.contains("abc123secret"))
        assertFalse(all.contains("203.0.113.77"))
        assertFalse(all.contains("hunter2secret"))
        assertTrue(entries.getValue(DiagBundleExporter.ENV_ENTRY).contains("\"runMode\": \"vpn\""))
    }
}
