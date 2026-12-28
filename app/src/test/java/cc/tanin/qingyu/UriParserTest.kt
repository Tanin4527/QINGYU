package cc.tanin.qingyu

import cc.tanin.qingyu.core.loon.UriParser
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P-01 URI 解析测试：分享链接里的 plugin / gRPC / uTLS / 跳过证书校验字段不能静默丢失，
 * 新增协议也必须在解析层完整保留。全部使用 example.com 占位地址。
 */
class UriParserTest {

    private fun b64(text: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun parsed(uri: String): UriParser.ParsedUriNode {
        val result = UriParser.parseLine(uri)
        assertTrue("expected ok for $uri, error=${result.error}", result.ok)
        assertNotNull(result.node)
        return result.node!!
    }

    @Test
    fun shadowsocksPluginAndOptsArePreserved() {
        val userInfo = b64("aes-256-gcm:pass123")
        val node = parsed(
            "ss://$userInfo@example.com:8388" +
                "?plugin=obfs-local;obfs=http;obfs-host=www.bing.com#HK",
        )

        assertEquals("Shadowsocks", node.proto)
        assertEquals("HK", node.name)
        assertEquals("example.com:8388", node.host)
        assertEquals("aes-256-gcm", node.cipher)
        assertEquals("pass123", node.password)
        assertEquals("obfs-local", node.plugin)
        assertTrue(node.pluginOpts.contains("obfs=http"))
        assertTrue(node.pluginOpts.contains("obfs-host=www.bing.com"))
        assertTrue(node.rawQuery.contains("plugin=obfs-local"))
    }

    @Test
    fun shadowsocksWithoutPluginStillParses() {
        val userInfo = b64("aes-128-gcm:pass123")
        val node = parsed("ss://$userInfo@example.com:8388#SS")

        assertEquals("Shadowsocks", node.proto)
        assertEquals("", node.plugin)
        assertEquals("", node.pluginOpts)
        assertEquals("", node.rawQuery)
    }

    @Test
    fun vlessGrpcServiceNameFallsBackWhenPathIsMissing() {
        val node = parsed(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?type=grpc&serviceName=my-svc&security=tls#GRPC",
        )

        assertEquals("grpc", node.transport)
        assertEquals("my-svc", node.wsPath)
    }

    @Test
    fun vlessGrpcPathWinsOverServiceName() {
        val node = parsed(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?type=grpc&path=%2Fx&serviceName=my-svc&security=tls#GRPC",
        )

        assertEquals("/x", node.wsPath)
    }

    @Test
    fun vlessFingerprintAndAllowInsecureArePreserved() {
        val node = parsed(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?security=reality&pbk=public-key&sid=abcd&fp=firefox&allowInsecure=1#REALITY",
        )

        assertEquals("firefox", node.tlsProfile)
        assertTrue(node.skipCert)
        assertEquals("public-key", node.realityPublicKey)
        assertEquals("abcd", node.realityShortId)
        assertEquals("firefox", UriParser.toNodeItem(node, "test", 0).tlsProfile)
    }

    @Test
    fun skipCertAcceptsCommonTruthySpellings() {
        for (query in listOf("insecure=true", "skip-cert-verify=yes", "allowInsecure=1")) {
            val node = parsed(
                "trojan://pass123@example.com:443?sni=example.com&$query#TROJAN",
            )
            assertTrue(query, node.skipCert)
            assertEquals("default", node.tlsProfile)
        }

        val strict = parsed(
            "trojan://pass123@example.com:443?sni=example.com&allowInsecure=0#TROJAN",
        )
        assertFalse(strict.skipCert)
    }

    @Test
    fun tuicFieldsArePreserved() {
        val node = parsed(
            "tuic://11111111-1111-1111-1111-111111111111:pw@example.com:443" +
                "?congestion_control=bbr&udp_relay_mode=native&alpn=h3" +
                "&sni=tuic.example.com&reduce_rtt=1&disable_sni=0&allow_insecure=1#TUIC-HK",
        )

        assertEquals("TUIC", node.proto)
        assertEquals("TUIC-HK", node.name)
        assertEquals("example.com:443", node.host)
        assertEquals("11111111-1111-1111-1111-111111111111", node.uuid)
        assertEquals("pw", node.password)
        assertEquals("tuic.example.com", node.sni)
        assertEquals("h3", node.alpn)
        assertTrue(node.tls)
        assertTrue(node.skipCert)
        assertEquals("bbr", node.tuicCongestion)
        assertEquals("native", node.tuicUdpRelayMode)
        assertTrue(node.tuicReduceRtt)
        assertFalse(node.tuicDisableSni)
    }

    @Test
    fun tuicPasswordOnlyUserInfoIsPreserved() {
        val node = parsed("tuic://only-password@example.com:443#TUIC")

        assertEquals("", node.uuid)
        assertEquals("only-password", node.password)
    }

    @Test
    fun socks5AndHttpCredentialsArePreserved() {
        val socks = parsed("socks5://user:pass@example.com:1080#S5")
        assertEquals("SOCKS5", socks.proto)
        assertEquals("S5", socks.name)
        assertEquals("example.com:1080", socks.host)
        assertEquals("user", socks.username)
        assertEquals("pass", socks.password)
        assertFalse(socks.tls)

        val http = parsed("http://user:pass@example.com:8080#H")
        assertEquals("HTTP", http.proto)
        assertEquals("H", http.name)
        assertEquals("example.com:8080", http.host)
        assertEquals("user", http.username)
        assertEquals("pass", http.password)
        assertFalse(http.tls)
    }

    @Test
    fun socksAndHttpsAliasesParse() {
        val socks = parsed("socks://user@example.com#S")
        assertEquals("SOCKS5", socks.proto)
        assertEquals("example.com:1080", socks.host)
        assertEquals("user", socks.username)
        assertEquals("", socks.password)

        val https = parsed("https://user:pass@example.com#HS")
        assertEquals("HTTP", https.proto)
        assertEquals("example.com:443", https.host)
        assertTrue(https.tls)
    }

    @Test
    fun shadowsocksRParsesButIsMarkedUnsupportedForMihomo() {
        val payload = "example.com:8388:origin:aes-256-cfb:plain:${b64("ssr-pass")}" +
            "/?obfsparam=${b64("obfs.example.com")}" +
            "&protoparam=${b64("proto-param")}" +
            "&remarks=${b64("SSR HK")}" +
            "&group=${b64("example")}"
        val node = parsed("ssr://${b64(payload)}")

        assertEquals("ShadowsocksR", node.proto)
        assertEquals("SSR HK", node.name)
        assertEquals("example.com:8388", node.host)
        assertEquals("aes-256-cfb", node.cipher)
        assertEquals("ssr-pass", node.password)
        assertTrue(node.unsupportedReason.isNotBlank())
        assertTrue(node.rawQuery.contains("remarks="))
    }

    @Test
    fun invalidAndUnknownSchemesReturnReadableErrors() {
        for (uri in listOf(
            "unknown://example.com:443#X",
            "tuic://",
            "socks5://",
            "http://",
            "ssr://not-valid-base64!!!",
        )) {
            val result = UriParser.parseLine(uri)
            assertFalse(uri, result.ok)
            assertTrue(uri, result.error.isNotBlank())
        }
    }

    @Test
    fun httpAndHttpsDefaultPortsAndExplicitPortWins() {
        assertEquals("example.com:80", parsed("http://user:pass@example.com#H").host)
        assertEquals("example.com:443", parsed("https://user:pass@example.com#HS").host)
        assertEquals("example.com:8443", parsed("https://user:pass@example.com:8443#HS").host)
        assertEquals("example.com:8080", parsed("http://user:pass@example.com:8080#H").host)
    }

    @Test
    fun protoFieldsSurviveToNodeItem() {
        val ss = UriParser.toNodeItem(
            parsed("ss://${b64("aes-256-gcm:pass123")}@example.com:8388?plugin=obfs-local;obfs=http;obfs-host=www.bing.com#HK"),
            "ss1", 0,
        )
        assertEquals("obfs-local", ss.plugin)
        assertTrue(ss.pluginOpts.contains("obfs=http"))

        val http = UriParser.toNodeItem(parsed("https://user:pass@example.com#HS"), "h1", 0)
        assertEquals("user", http.username)
        assertTrue(http.tls)
        assertEquals("example.com:443", http.host)

        val tuic = UriParser.toNodeItem(
            parsed(
                "tuic://11111111-1111-1111-1111-111111111111:pw@example.com:443" +
                    "?congestion_control=bbr&udp_relay_mode=native&reduce_rtt=1&disable_sni=1#TUIC",
            ),
            "t1", 0,
        )
        assertEquals("bbr", tuic.tuicCongestion)
        assertEquals("native", tuic.tuicUdpRelayMode)
        assertTrue(tuic.tuicReduceRtt)
        assertTrue(tuic.tuicDisableSni)

        val xhttp = parsed(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?type=xhttp&path=%2Fxhttp&host=cdn.example.com&mode=packet-up&security=tls#XH",
        )
        assertEquals("xhttp", xhttp.transport)
        assertEquals("/xhttp", xhttp.wsPath)
        assertEquals("cdn.example.com", xhttp.wsHost)
        assertEquals("packet-up", xhttp.xhttpMode)
        assertEquals("packet-up", UriParser.toNodeItem(xhttp, "x1", 0).xhttpMode)
    }
}
