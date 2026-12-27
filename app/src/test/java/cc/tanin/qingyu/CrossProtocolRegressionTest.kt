package cc.tanin.qingyu

import cc.tanin.qingyu.core.loon.LoonConfConverter
import cc.tanin.qingyu.core.loon.UriParser
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.NodeItem
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA-10 跨协议回归门禁。
 *
 * 这里断言的是 06 / 07 / 08 三个工位全部合入后的目标行为：
 * - 06（S-02）：YamlExporter 的 servername/sni、ipMode/ipv6、fake-ip-filter 与 CORS；
 * - 07（P-01）：UriParser 的 plugin、gRPC、fp、allowInsecure、TUIC 与 SOCKS5；
 * - 08（P-02）：LoonConfConverter 的 Hysteria v1、AnyTLS 与 XHTTP。
 *
 * 在 08 合入前，LoonConfConverter 相关用例预期红灯；本文件应随 Draft PR 等待
 * 06 / 07 / 08 合并后 rebase origin/main，再转 Ready。所有域名与凭据均为占位值。
 */
class CrossProtocolRegressionTest {

    // ------------------------------------------------------------------ 06

    @Test
    fun yamlExporterUsesServernameForVmessAndVlessOnly() {
        val vmess = exportNode(proto = "VMess")
        val vless = exportNode(proto = "VLESS")
        listOf(vmess, vless).forEach { lines ->
            assertTrue(lines.any { it.trim() == "servername: \"x.example.com\"" })
            assertFalse(lines.any { it.trim().startsWith("sni:") })
        }

        val trojan = exportNode(proto = "Trojan")
        val hysteria2 = exportNode(proto = "Hysteria2")
        val anyTls = exportNode(proto = "AnyTLS")
        listOf(trojan, hysteria2, anyTls).forEach { lines ->
            assertTrue(lines.any { it.trim() == "sni: \"x.example.com\"" })
            assertFalse(lines.any { it.trim().startsWith("servername:") })
        }
    }

    @Test
    fun yamlExporterExportsAnyTlsClientFingerprint() {
        val lines = exportNode(proto = "AnyTLS", tlsProfile = "firefox")

        assertTrue(lines.any { it.trim() == "type: anytls" })
        assertTrue(lines.any { it.trim() == "client-fingerprint: firefox" })
    }

    @Test
    fun buildYamlLocksDownCorsAndDerivesIpv6FromIpMode() {
        val dual = YamlExporter.buildYaml(AppState())
        assertTrue(
            dual.contains(
                "\nexternal-controller-cors:\n" +
                    "  allow-origins: []\n" +
                    "  allow-private-network: false",
            ),
        )
        assertEquals(
            listOf("ipv6: true", "ipv6: true"),
            dual.lines().map { it.trim() }.filter { it.startsWith("ipv6:") },
        )

        val state = AppState()
        val v4Only = YamlExporter.buildYaml(
            state.copy(general = state.general.copy(ipMode = "v4-only")),
        )
        assertEquals(
            listOf("ipv6: false", "ipv6: false"),
            v4Only.lines().map { it.trim() }.filter { it.startsWith("ipv6:") },
        )
    }

    @Test
    fun buildYamlAlwaysExportsDefaultFakeIpFilter() {
        val state = AppState()
        val yaml = YamlExporter.buildYaml(
            state.copy(dns = state.dns.copy(realIp = "")),
        )

        assertTrue(yaml.contains("  fake-ip-filter:"))
        listOf("+.local", "*.lan", "captive.apple.com").forEach { item ->
            assertTrue("fake-ip-filter 应含 $item", yaml.contains("    - '$item'"))
        }
    }

    @Test
    fun defaultYamlSmokeContainsCoreSectionsAndPlaceholderNodes() {
        val yaml = YamlExporter.buildYaml(AppState())

        assertTrue(yaml.isNotBlank())
        assertTrue(yaml.contains("proxies:"))
        assertTrue(yaml.contains("rules:"))
        assertTrue(yaml.contains("MATCH,"))
        assertTrue(yaml.contains("example.com"))
    }

    // ------------------------------------------------------------------ 07

    @Test
    fun uriParserPreservesShadowsocksPlugin() {
        val userInfo = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("aes-256-gcm:example-pass".toByteArray(Charsets.UTF_8))
        val node = parsed(
            "ss://$userInfo@example.com:8388" +
                "?plugin=obfs-local;obfs=http;obfs-host=example.com#QA-SS",
        )

        assertEquals("Shadowsocks", node.proto)
        assertEquals("obfs-local", node.plugin)
        assertTrue(node.pluginOpts.contains("obfs=http"))
        assertTrue(node.pluginOpts.contains("obfs-host=example.com"))
    }

    @Test
    fun uriParserPreservesGrpcServiceNameFingerprintAndAllowInsecure() {
        val node = parsed(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?type=grpc&serviceName=svc&security=tls&fp=firefox&allowInsecure=1#QA-GRPC",
        )

        assertEquals("grpc", node.transport)
        assertEquals("svc", node.wsPath)
        assertEquals("firefox", node.tlsProfile)
        assertTrue(node.skipCert)
    }

    @Test
    fun uriParserParsesTuicAndSocks5() {
        val tuic = parsed(
            "tuic://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee:example-pass@example.com:443" +
                "?congestion_control=bbr&alpn=h3#QA-TUIC",
        )
        assertEquals("TUIC", tuic.proto)
        assertEquals("example.com:443", tuic.host)
        assertEquals("bbr", tuic.tuicCongestion)
        assertEquals("h3", tuic.alpn)

        val socks = parsed("socks5://example-user:example-pass@example.com:1080#QA-SOCKS")
        assertEquals("SOCKS5", socks.proto)
        assertEquals("example.com:1080", socks.host)
        assertEquals("example-user", socks.username)
        assertEquals("example-pass", socks.password)
    }

    // ------------------------------------------------------------------ 08

    @Test
    fun loonHysteriaV1StaysHysteriaInsteadOfBecomingHysteria2() {
        val result = LoonConfConverter.convert(
            """
            [Proxy]
            QA-Hy1 = Hysteria, hy1.example.com, 443, auth1, up=10 Mbps, down=50 Mbps, protocol=udp, obfs=xplus, obfs-password=example-obfs, sni=hy1.example.com
            [Proxy Group]
            QA = select, QA-Hy1
            [Rule]
            FINAL,QA
            """.trimIndent(),
        )

        assertEquals(1, result.report.convertedProxies)
        val block = proxyBlock(result.yaml, "QA-Hy1")
        assertTrue(block.lines().any { it.trim() == "type: hysteria" })
        assertFalse(block.lines().any { it.trim() == "type: hysteria2" })
        assertTrue(block.contains("auth-str:"))
        assertTrue(block.contains("auth1"))
        assertTrue(block.contains("up:"))
        assertTrue(block.contains("10"))
        assertTrue(block.contains("down:"))
        assertTrue(block.contains("50"))
        assertTrue(block.contains("protocol:"))
        assertTrue(block.contains("obfs:"))
        assertTrue(block.contains("obfs-password:"))
        assertTrue(block.contains("sni: \"hy1.example.com\""))
        assertTrue(LoonConfConverter.sanityCheck(result.yaml).isEmpty())
    }

    @Test
    fun loonAnyTlsDropsRealityOptsAndKeepsIdleSessionParameters() {
        val result = LoonConfConverter.convert(
            """
            [Proxy]
            QA-AnyTLS = AnyTLS, anytls.example.com, 443, "example-pass", sni=anytls.example.com, public-key=example-pubkey, short-id=0123abcd, idle-session-check-interval=15, idle-session-timeout=30, min-idle-session=2
            [Proxy Group]
            QA = select, QA-AnyTLS
            [Rule]
            FINAL,QA
            """.trimIndent(),
        )

        assertEquals(1, result.report.convertedProxies)
        val block = proxyBlock(result.yaml, "QA-AnyTLS")
        assertTrue(block.lines().any { it.trim() == "type: anytls" })
        assertFalse(block.contains("reality-opts:"))
        assertTrue(block.contains("idle-session-check-interval:"))
        assertTrue(block.contains("idle-session-timeout:"))
        assertTrue(block.contains("30"))
        assertTrue(block.contains("min-idle-session:"))
        assertTrue(
            result.report.warnings.any {
                it.contains("QA-AnyTLS") && it.contains("reality", ignoreCase = true)
            },
        )
        assertTrue(LoonConfConverter.sanityCheck(result.yaml).isEmpty())
    }

    @Test
    fun loonXhttpTransportIsConvertedInsteadOfSkipped() {
        val result = LoonConfConverter.convert(
            """
            [Proxy]
            QA-XHTTP = VLESS, xhttp.example.com, 443, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", transport=xhttp, path=/xhttp, host=cdn.example.com, xhttp-mode=packet-up, over-tls=true, sni=x.example.com
            [Proxy Group]
            QA = select, QA-XHTTP
            [Rule]
            FINAL,QA
            """.trimIndent(),
        )

        assertEquals(1, result.report.convertedProxies)
        val block = proxyBlock(result.yaml, "QA-XHTTP")
        assertTrue(block.lines().any { it.trim() == "type: vless" })
        assertTrue(block.lines().any { it.trim() == "network: xhttp" })
        assertTrue(block.lines().any { it.trim() == "xhttp-opts:" })
        assertTrue(block.contains("/xhttp"))
        assertTrue(block.contains("cdn.example.com"))
        assertTrue(block.contains("packet-up"))
        assertTrue(LoonConfConverter.sanityCheck(result.yaml).isEmpty())
    }

    // -------------------------------------------------------------- helpers

    private fun exportNode(
        proto: String,
        tlsProfile: String = "default",
    ): List<String> = YamlExporter.proxyEntryLines(
        NodeItem(
            id = "qa-${proto.lowercase()}",
            name = "QA $proto",
            proto = proto,
            host = "example.com:443",
            sni = "x.example.com",
            tlsProfile = tlsProfile,
            uuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
            password = "example-pass",
            cipher = "auto",
            tls = true,
        ),
    )

    private fun parsed(uri: String): UriParser.ParsedUriNode {
        val result = UriParser.parseLine(uri)
        assertTrue("expected ok for $uri, error=${result.error}", result.ok)
        assertNotNull(result.node)
        return result.node!!
    }

    private fun proxyBlock(yaml: String, name: String): String {
        val marker = "  - name: \"$name\""
        assertTrue("proxies 应含节点 $name", yaml.contains(marker))
        return yaml.substringAfter(marker).substringBefore("\n  - name:")
    }
}
