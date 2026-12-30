package cc.tanin.qingyu

import cc.tanin.qingyu.core.loon.UriParser
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    // ---------------------------------------------------------- URI-121 全协议回归

    private fun stdB64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    @Test
    fun shadowsocksTraditionalWholeBase64Parses() {
        // 传统格式：ss://Base64(method:password@host:port)#name（标准与 URL-safe 无 padding 两种）
        val payload = "aes-256-gcm:pass123@example.com:8388"
        for (encoded in listOf(stdB64(payload), b64(payload))) {
            val node = parsed("ss://$encoded#SS-Traditional")
            assertEquals("Shadowsocks", node.proto)
            assertEquals("SS-Traditional", node.name)
            assertEquals("example.com:8388", node.host)
            assertEquals("aes-256-gcm", node.cipher)
            assertEquals("pass123", node.password)
        }
    }

    @Test
    fun vmessStandardBase64JsonParses() {
        val json = """{"v":"2","ps":"VMess HK","add":"example.com","port":"443",""" +
            """"id":"11111111-1111-1111-1111-111111111111","aid":"0","scy":"auto",""" +
            """"net":"ws","host":"cdn.example.com","path":"/ws","tls":"tls","sni":"sni.example.com"}"""
        for (encoded in listOf(stdB64(json), b64(json))) {
            val node = parsed("vmess://$encoded")
            assertEquals("VMess", node.proto)
            assertEquals("VMess HK", node.name)
            assertEquals("example.com:443", node.host)
            assertEquals("11111111-1111-1111-1111-111111111111", node.uuid)
            assertEquals("auto", node.cipher)
            assertEquals("ws", node.transport)
            assertEquals("/ws", node.wsPath)
            assertEquals("cdn.example.com", node.wsHost)
            assertEquals("sni.example.com", node.sni)
            assertTrue(node.tls)
        }
    }

    @Test
    fun vlessTlsWsFlowAndXtlsArePreserved() {
        val ws = parsed(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?encryption=none&security=tls&type=ws&path=%2Fws&host=cdn.example.com" +
                "&sni=sni.example.com#VLESS-WS",
        )
        assertEquals("VLESS", ws.proto)
        assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", ws.uuid)
        assertEquals("ws", ws.transport)
        assertEquals("/ws", ws.wsPath)
        assertEquals("cdn.example.com", ws.wsHost)
        assertEquals("sni.example.com", ws.sni)
        assertTrue(ws.tls)

        val reality = parsed(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?encryption=none&security=reality&pbk=public-key&sid=abcd&fp=chrome" +
                "&flow=xtls-rprx-vision&type=tcp#VLESS-Reality",
        )
        assertTrue(reality.tls)
        assertEquals("xtls-rprx-vision", reality.flow)
        assertEquals("public-key", reality.realityPublicKey)
        assertEquals("abcd", reality.realityShortId)
        assertEquals("chrome", reality.tlsProfile)
        assertEquals("xtls-rprx-vision", UriParser.toNodeItem(reality, "v1", 0).flow)

        val xtls = parsed(
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443" +
                "?security=xtls&flow=xtls-rprx-direct&type=tcp#VLESS-XTLS",
        )
        assertTrue(xtls.tls)
        assertEquals("xtls-rprx-direct", xtls.flow)
    }

    @Test
    fun trojanWsAndSniArePreserved() {
        val node = parsed(
            "trojan://pass123@example.com:443?security=tls&type=ws&path=%2Ftrojan" +
                "&host=cdn.example.com&sni=sni.example.com#Trojan-WS",
        )
        assertEquals("Trojan", node.proto)
        assertEquals("Trojan-WS", node.name)
        assertEquals("example.com:443", node.host)
        assertEquals("pass123", node.password)
        assertEquals("", node.uuid)
        assertEquals("ws", node.transport)
        assertEquals("/trojan", node.wsPath)
        assertEquals("cdn.example.com", node.wsHost)
        assertEquals("sni.example.com", node.sni)
        assertTrue(node.tls)
    }

    @Test
    fun hysteria2AndHy2AliasParseWithObfsAndInsecure() {
        for (scheme in listOf("hysteria2", "hy2")) {
            val node = parsed(
                "$scheme://pass123@example.com:443?sni=sni.example.com&insecure=1" +
                    "&obfs=salamander&obfs-password=obfs-pass&mport=20000-30000" +
                    "&pinSHA256=AA:BB&alpn=h3#HY2-HK",
            )
            assertEquals(scheme, "Hysteria2", node.proto)
            assertEquals("HY2-HK", node.name)
            assertEquals("example.com:443", node.host)
            assertEquals("pass123", node.password)
            assertEquals("sni.example.com", node.sni)
            assertEquals("obfs-pass", node.obfsPassword)
            assertEquals("20000-30000", node.mport)
            assertEquals("AA:BB", node.pinSHA256)
            assertEquals("h3", node.alpn)
            assertTrue(node.tls)
            assertTrue(scheme, node.skipCert)
            assertTrue(node.rawQuery.contains("obfs=salamander"))
        }
    }

    @Test
    fun decodeBase64AcceptsUrlSafeWithoutPadding() {
        // ">>>???" 的标准 Base64 含 + 与 /，URL-safe 形式含 - 与 _，且无 padding 需补位。
        assertEquals(">>>???", UriParser.decodeBase64("Pj4-Pz8_"))
        assertEquals(">>>???", UriParser.decodeBase64("Pj4+Pz8/"))
        assertEquals(">>>???", UriParser.decodeBase64(" Pj4-\nPz8_ "))
        assertNull(UriParser.decodeBase64("not-valid-base64!!!"))
        assertNull(UriParser.decodeBase64(""))
    }

    @Test
    fun wholeBase64SubscriptionParsesAllNodes() {
        val lines = listOf(
            "trojan://pass123@example.com:443#节点名",
            "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@example.com:443?security=tls#节点名",
            "hy2://pass123@example.com:443#HY2",
        ).joinToString("\n")
        // 标准带 padding、URL-safe 无 padding、以及折行三种整体编码都要能解。
        val urlSafe = b64(lines)
        val folded = urlSafe.chunked(16).joinToString("\n")
        for (encoded in listOf(stdB64(lines), urlSafe, folded)) {
            val results = UriParser.parseLines(encoded)
            assertEquals(3, results.size)
            assertTrue(results.all { it.ok })
            assertEquals(
                listOf("节点名", "节点名 2", "HY2"),
                results.map { it.node!!.name },
            )
        }
    }

    @Test
    fun badLineIsSkippedWithoutAffectingOthers() {
        val results = UriParser.parseLines(
            listOf(
                "trojan://pass123@example.com:443#Good-1",
                "not a uri line",
                "unknown://example.com:443#Bad",
                "vmess://not-valid-base64!!!",
                "hy2://pass123@example.com:443#Good-2",
            ).joinToString("\n"),
        )
        assertEquals(5, results.size)
        assertEquals(
            listOf("Good-1", "Good-2"),
            results.filter { it.ok }.map { it.node!!.name },
        )
        assertTrue(results.filter { !it.ok }.all { it.error.isNotBlank() })
    }

    @Test
    fun duplicateNamesGetSequentialSuffixes() {
        val results = UriParser.parseLines(
            listOf(
                "trojan://pass123@example.com:443#节点名",
                "trojan://pass123@example.com:8443#节点名",
                "trojan://pass123@example.com:9443#节点名",
                "trojan://pass123@example.com:10443#Other",
            ).joinToString("\n"),
        )
        assertTrue(results.all { it.ok })
        assertEquals(
            listOf("节点名", "节点名 2", "节点名 3", "Other"),
            results.map { it.node!!.name },
        )
    }
}
