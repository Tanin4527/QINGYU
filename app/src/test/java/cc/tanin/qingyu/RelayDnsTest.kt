package cc.tanin.qingyu

import cc.tanin.qingyu.core.net.LocalProxy
import cc.tanin.qingyu.core.net.RelayDns
import cc.tanin.qingyu.core.net.RouteChannel
import cc.tanin.qingyu.core.net.RoutePlanner
import cc.tanin.qingyu.core.net.SmartHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * v0.3.5 单元测试：根治电信 IPv6 DNS 污染 + 心跳 / 更新自动走本机代理。
 *
 * - [RelayDns.isPoisonedIp]：Facebook IPv6 黑洞段 `2a03:2880:*` / `face:b00c` 判为污染，Cloudflare IPv4 正常；
 * - [RelayDns.filterAndOrderHosts] / [filterAndOrderAddresses]：IPv4 排在 IPv6 前，污染地址被剔除；
 * - [RelayDns.SafeDns]：系统 DNS 干净 IPv4 直接用；只有污染 IPv6 / 只有 IPv6 / 空 → DoH 回退取 IPv4；IP 字面量不查 DNS；
 * - DoH 响应解析（wire-format / JSON API）；
 * - [RoutePlanner] 路由顺序与 [SmartHttp] 直连失败自动切本机代理（真实本地 socket 实测）；
 * - [LocalProxy.isListening] 端口探测。
 */
class RelayDnsTest {

    // ============================================================ 污染识别

    @Test fun isPoisonedIpFlagsFacebookIpv6AndCleanCloudflareIp() {
        assertTrue(RelayDns.isPoisonedIp("2a03:2880:f131:83:face:b00c:0:25de"))
        assertFalse(RelayDns.isPoisonedIp("104.21.10.20"))
        // 任意 2a03:2880 段都是 Facebook IPv6（污染 *.workers.dev 的典型返回值）
        assertTrue(RelayDns.isPoisonedIp("2a03:2880:f130:83::1"))
        // face:b00c 彩蛋 hextet 无论出现在哪一段都判污染
        assertTrue(RelayDns.isPoisonedIp("2001:db8::face:b00c"))
        // 正常的 Cloudflare IPv6 / IPv4 不能误判
        assertFalse(RelayDns.isPoisonedIp("2606:4700:3108::ac42:18a4"))
        assertFalse(RelayDns.isPoisonedIp("172.67.1.1"))
        // 回环 / 链路本地 / 未指定地址
        assertTrue(RelayDns.isPoisonedIp("127.0.0.1"))
        assertTrue(RelayDns.isPoisonedIp("::1"))
        assertTrue(RelayDns.isPoisonedIp("fe80::1"))
        assertTrue(RelayDns.isPoisonedIp("0.0.0.0"))
    }

    @Test fun ipv4EntriesAreOrderedAheadOfIpv6AndPoisonedStripped() {
        val hosts = listOf(
            "2606:4700:3108::ac42:18a4",
            "2a03:2880:f131:83:face:b00c:0:25de",
            "172.67.1.1",
            "104.21.10.20",
            "104.21.10.20",
            "::1",
        )
        assertEquals(
            listOf("172.67.1.1", "104.21.10.20", "2606:4700:3108::ac42:18a4"),
            RelayDns.filterAndOrderHosts(hosts),
        )

        val addresses = listOf(
            InetAddress.getByName("2606:4700:3108::ac42:18a4"),
            InetAddress.getByName("2a03:2880:f131:83:face:b00c:0:25de"),
            InetAddress.getByName("104.21.10.20"),
            InetAddress.getByName("172.67.1.1"),
        )
        val ordered = RelayDns.filterAndOrderAddresses(addresses)
        assertEquals(listOf("104.21.10.20", "172.67.1.1"), ordered.take(2).map { it.hostAddress })
        assertTrue(ordered[0] is Inet4Address)
        assertTrue(ordered[1] is Inet4Address)
        assertEquals("2606:4700:3108:0:0:0:ac42:18a4", ordered[2].hostAddress)
        assertEquals(3, ordered.size)
    }

    // ============================================================ SafeDns

    @Test fun safeDnsUsesCleanSystemIpv4FirstWithoutDoh() {
        val dns = RelayDns.SafeDns(
            systemLookup = {
                listOf(
                    InetAddress.getByName("2606:4700:3108::ac42:18a4"),
                    InetAddress.getByName("104.21.10.20"),
                )
            },
            dohA = { throw AssertionError("系统 DNS 有干净 IPv4 时不应该查 DoH") },
            dohAAAA = { throw AssertionError("不应该查 AAAA") },
        )
        val out = dns.lookup("api.github.com")
        assertEquals(2, out.size)
        assertEquals("104.21.10.20", out[0].hostAddress)
        assertTrue(out[0] is Inet4Address)
    }

    @Test fun safeDnsFallsBackToDohWhenSystemDnsReturnsPoisonedIpv6() {
        val dns = RelayDns.SafeDns(
            systemLookup = { listOf(InetAddress.getByName("2a03:2880:f131:83:face:b00c:0:25de")) },
            dohA = { listOf("104.21.10.20") },
            dohAAAA = { emptyList() },
        )
        val out = dns.lookup("qingyu-relay.tanin4527.workers.dev")
        assertEquals(1, out.size)
        assertEquals("104.21.10.20", out[0].hostAddress)
        assertTrue(out[0] is Inet4Address)
    }

    @Test fun safeDnsPrefersDohIpv4OverSystemOnlyIpv6() {
        val dns = RelayDns.SafeDns(
            systemLookup = { listOf(InetAddress.getByName("2606:4700:3108::ac42:18a4")) },
            dohA = { listOf("104.21.10.20") },
            dohAAAA = { emptyList() },
        )
        val out = dns.lookup("api.github.com")
        assertEquals("104.21.10.20", out[0].hostAddress)
        assertTrue(out[0] is Inet4Address)
        assertEquals(2, out.size)
    }

    // ============================================================ v0.3.10 假 IPv4 污染 + workers.dev DoH 优先

    @Test fun isPoisonedIpFlagsFakeIpv4PrefixesFromCarrierDns() {
        // 实锤：电信把 qingyu-relay.tanin4527.workers.dev 解析成 Twitter/X 段 199.59.148.247
        assertTrue(RelayDns.isPoisonedIp("199.59.148.247"))
        assertTrue(RelayDns.isPoisonedIp("199.59.149.10"))
        assertTrue(RelayDns.isPoisonedIp("199.59.150.1"))
        assertTrue(RelayDns.isPoisonedIp("104.244.42.1"))
        assertTrue(RelayDns.isPoisonedIp("104.244.43.5"))
        assertTrue(RelayDns.isPoisonedIp("31.13.70.36"))
        assertTrue(RelayDns.isPoisonedIp("157.240.1.35"))
        assertTrue(RelayDns.isPoisonedIp("69.63.176.13"))
        assertTrue(RelayDns.isPoisonedIp("173.252.100.1"))
        // 原有规则保留
        assertTrue(RelayDns.isPoisonedIp("2a03:2880:f131:83:face:b00c:0:25de"))
        assertTrue(RelayDns.isPoisonedIp("59.24.3.173"))
        assertTrue(RelayDns.isPoisonedIp("127.0.0.1"))
        // 正常 Cloudflare / GitHub IPv4 不误判
        assertFalse(RelayDns.isPoisonedIp("104.21.51.58"))
        assertFalse(RelayDns.isPoisonedIp("172.67.221.170"))
        assertFalse(RelayDns.isPoisonedIp("140.82.112.3"))
    }

    @Test fun isPoisonedIpFlagsDropboxPoisonedSegment108160165() {
        // DNS-48 回归：日版 S20 直连 *.workers.dev 被运营商污染为 Dropbox 网段 108.160.165.212 导致 5s 超时
        assertTrue(RelayDns.isPoisonedIp("108.160.165.212"))
        // 整个 108.160.165.0/24 都拉黑（含网段边界）
        assertTrue(RelayDns.isPoisonedIp("108.160.165.0"))
        assertTrue(RelayDns.isPoisonedIp("108.160.165.255"))
        // 相邻网段不误判
        assertFalse(RelayDns.isPoisonedIp("108.160.164.212"))
        assertFalse(RelayDns.isPoisonedIp("108.160.166.212"))
        // 过滤层同样剔除该污染地址
        assertEquals(
            listOf("104.21.51.58"),
            RelayDns.filterAndOrderHosts(listOf("108.160.165.212", "104.21.51.58")),
        )
    }

    @Test fun safeDnsFallsBackToDohWhenSystemDnsReturns108160165Poison() {
        // 系统 DNS 只返回污染地址 108.160.165.212 时无可用 IPv4，必须触发 DoH 回退拿干净结果
        val dns = RelayDns.SafeDns(
            systemLookup = { listOf(InetAddress.getByName("108.160.165.212")) },
            dohA = { listOf("104.21.51.58") },
            dohAAAA = { emptyList() },
        )
        val out = dns.lookup("api.github.com")
        assertEquals(1, out.size)
        assertEquals("104.21.51.58", out[0].hostAddress)
        assertTrue(out[0] is Inet4Address)
    }

    @Test fun isDohFirstHostMatchesWorkersDevOnly() {
        assertTrue(RelayDns.isDohFirstHost("qingyu-relay.tanin4527.workers.dev"))
        assertTrue(RelayDns.isDohFirstHost("QINGYU-RELAY.TANIN4527.WORKERS.DEV"))
        assertFalse(RelayDns.isDohFirstHost("api.github.com"))
        assertFalse(RelayDns.isDohFirstHost("notworkers.dev"))
        assertFalse(RelayDns.isDohFirstHost("workers.dev"))
    }

    @Test fun safeDnsUsesDohFirstForWorkersDevEvenWhenSystemReturnsUnlistedFakeIpv4() {
        // 系统 DNS 返回一个没被拉黑的假 IPv4（203.0.113.9），workers.dev DoH 优先必须返回 DoH 的干净结果
        val dns = RelayDns.SafeDns(
            systemLookup = { listOf(InetAddress.getByName("203.0.113.9")) },
            dohA = { listOf("104.21.51.58") },
            dohAAAA = { throw AssertionError("DoH 拿到干净 IPv4 后不应再查 AAAA") },
        )
        val out = dns.lookup("qingyu-relay.tanin4527.workers.dev")
        assertEquals(1, out.size)
        assertEquals("104.21.51.58", out[0].hostAddress)
        assertTrue(out[0] is Inet4Address)
    }

    @Test fun safeDnsWorkersDevFallsBackToFilteredSystemDnsWhenDohFailsOrReturnsPoison() {
        val system: (String) -> List<InetAddress> = {
            listOf(
                InetAddress.getByName("199.59.148.247"),
                InetAddress.getByName("104.21.51.58"),
            )
        }
        // DoH 全部空结果
        val dnsEmpty = RelayDns.SafeDns(
            systemLookup = system,
            dohA = { emptyList() },
            dohAAAA = { emptyList() },
        )
        val outEmpty = dnsEmpty.lookup("qingyu-relay.tanin4527.workers.dev")
        assertEquals(1, outEmpty.size)
        assertEquals("104.21.51.58", outEmpty[0].hostAddress)
        // DoH 抛异常（全部失败）
        val dnsDown = RelayDns.SafeDns(
            systemLookup = system,
            dohA = { throw java.net.UnknownHostException("doh down") },
            dohAAAA = { throw java.net.UnknownHostException("doh down") },
        )
        val outDown = dnsDown.lookup("qingyu-relay.tanin4527.workers.dev")
        assertEquals(1, outDown.size)
        assertEquals("104.21.51.58", outDown[0].hostAddress)
        // DoH 只返回假 IPv4（被过滤）→ 回落系统 DNS 过滤结果（199.59.148.247 被剔除）
        val dnsPoison = RelayDns.SafeDns(
            systemLookup = system,
            dohA = { listOf("199.59.148.247") },
            dohAAAA = { emptyList() },
        )
        val outPoison = dnsPoison.lookup("qingyu-relay.tanin4527.workers.dev")
        assertEquals(1, outPoison.size)
        assertEquals("104.21.51.58", outPoison[0].hostAddress)
    }

    @Test fun safeDnsWrapsLiteralIpWithoutSystemLookup() {
        val dns = RelayDns.SafeDns(
            systemLookup = { throw AssertionError("IP 字面量不应再查系统 DNS") },
            dohA = { throw AssertionError("IP 字面量不应查 DoH") },
            dohAAAA = { throw AssertionError("IP 字面量不应查 DoH") },
        )
        assertEquals("104.21.10.20", dns.lookup("104.21.10.20").single().hostAddress)
        assertEquals("2606:4700:3108:0:0:0:ac42:18a4", dns.lookup("2606:4700:3108::ac42:18a4").single().hostAddress)
    }

    // ============================================================ DoH 响应解析

    @Test fun dohWireAndJsonResponsesParseAddressesAndStripPoison() {
        // 构造一份 DNS 响应：1 个问题 + A(104.21.10.20) + AAAA(2a03:2880:f131:83:face:b00c:0:25de)
        val query = RelayDns.buildDnsWireQuery("qingyu-relay.tanin4527.workers.dev", 1)
        val resp = ByteArrayOutputStream()
        fun be16(v: Int) { resp.write((v shr 8) and 0xFF); resp.write(v and 0xFF) }
        be16(0); be16(0x8180); be16(1); be16(2); be16(0); be16(0)
        // 问题段直接复用 query 的第 13 字节起（QNAME + QTYPE + QCLASS）
        resp.write(query, 12, query.size - 12)
        // Answer 1: A 104.21.10.20（名字用 C00C 压缩指针）
        be16(0xC00C); be16(1); be16(1); resp.write(byteArrayOf(0, 0, 0, 60)); be16(4)
        resp.write(byteArrayOf(104, 21, 10, 20))
        // Answer 2: AAAA 垃圾回答（2a03:2880:f131:83:face:b00c:0:25de）
        be16(0xC00C); be16(28); be16(1); resp.write(byteArrayOf(0, 0, 0, 60)); be16(16)
        be16(0x2a03); be16(0x2880); be16(0xf131); be16(0x0083); be16(0xface); be16(0xb00c); be16(0x0000); be16(0x25de)
        val bytes = resp.toByteArray()

        assertEquals(listOf("104.21.10.20"), RelayDns.parseDnsWireResponse(bytes, 1))
        val aaaa = RelayDns.parseDnsWireResponse(bytes, 28)
        assertEquals(listOf("2a03:2880:f131:83:face:b00c:0:25de"), aaaa)
        // 过滤后污染 AAAA 被剔除
        assertEquals(emptyList<String>(), RelayDns.filterAndOrderHosts(aaaa))

        val jsonBody = """
            {"Status":0,"Answer":[
              {"name":"qingyu-relay.tanin4527.workers.dev","type":28,"TTL":60,"data":"2a03:2880:f131:83:face:b00c:0:25de"},
              {"name":"qingyu-relay.tanin4527.workers.dev","type":1,"TTL":60,"data":"104.21.10.20"}
            ]}
        """.trimIndent()
        assertEquals(listOf("104.21.10.20"), RelayDns.parseDohJsonResponse(jsonBody, 1))
        assertEquals(1, RelayDns.parseDohJsonResponse(jsonBody, 28).size)
    }

    // ============================================================ 路由与 SmartHttp

    @Test fun routePlannerOrdersChannelsByPreferenceAndReachability() {
        assertEquals(listOf(RouteChannel.LOCAL_PROXY, RouteChannel.DIRECT), RoutePlanner.plan(preferProxy = true, proxyReachable = true))
        assertEquals(listOf(RouteChannel.DIRECT, RouteChannel.LOCAL_PROXY), RoutePlanner.plan(preferProxy = false, proxyReachable = true))
        assertEquals(listOf(RouteChannel.DIRECT), RoutePlanner.plan(preferProxy = true, proxyReachable = false))
        assertEquals(listOf(RouteChannel.DIRECT), RoutePlanner.plan(preferProxy = false, proxyReachable = false))
        assertEquals("直连", RouteChannel.DIRECT.label)
        assertEquals("本机代理", RouteChannel.LOCAL_PROXY.label)
    }

    @Test fun localProxyProbeDetectsListeningLoopbackSocket() {
        val server = ServerSocket()
        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val port = server.localPort
        try {
            assertTrue(LocalProxy.isListening(port, 500))
        } finally {
            server.close()
        }
        // 已关闭的端口（用刚释放的端口探测，未监听应为 false）
        assertFalse(LocalProxy.isListening(port, 200))
    }

    @Test fun smartHttpDirectFailureFallsBackToLocalProxyChannel() {
        // 直连端口：拿一个空闲端口后立即关闭 → 连接被拒（IOException）
        val deadSocket = ServerSocket()
        deadSocket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val deadPort = deadSocket.localPort
        deadSocket.close()

        // 本机代理：极简 HTTP 代理（OkHttp 对 http:// URL 会发绝对 URI 请求），返回 200 + JSON
        val proxyServer = ServerSocket()
        proxyServer.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val proxyPort = proxyServer.localPort
        val seenRequestLine = AtomicReference("")
        val proxyThread = thread(start = true, isDaemon = true) {
            runCatching {
                proxyServer.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val firstLine = input.readLine().orEmpty()
                    seenRequestLine.set(firstLine)
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = "{\"ok\":true}"
                    val out = socket.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body")
                            .toByteArray(Charsets.US_ASCII)
                    )
                    out.flush()
                }
            }
        }

        try {
            val direct = OkHttpClient.Builder()
                .proxy(java.net.Proxy.NO_PROXY)
                .connectTimeout(600, TimeUnit.MILLISECONDS)
                .readTimeout(1, TimeUnit.SECONDS)
                .callTimeout(2, TimeUnit.SECONDS)
                .build()
            val fallbackLogs = ArrayList<String>()
            val http = SmartHttp(
                directClient = direct,
                proxyPortProvider = { proxyPort },
                proxyProbe = { it == proxyPort },
                onFallbackLog = { fallbackLogs.add(it) },
            )
            val attempts = ArrayList<RouteChannel>()
            val request = Request.Builder().url("http://127.0.0.1:$deadPort/v1/device/heartbeat").build()
            val routed = http.execute(preferProxy = false, onAttempt = { attempts.add(it) }) { client, _ ->
                client.newCall(request).execute().use { resp -> resp.code to (resp.body?.string().orEmpty()) }
            }
            assertEquals(RouteChannel.LOCAL_PROXY, routed.channel)
            assertEquals(200, routed.value.first)
            assertTrue(routed.value.second.contains("\"ok\":true"))
            assertEquals(listOf(RouteChannel.DIRECT, RouteChannel.LOCAL_PROXY), attempts)
            assertEquals(1, fallbackLogs.size)
            assertTrue(fallbackLogs.single().contains("疑似 DNS 污染/IPv6 超时"))
            proxyThread.join(2000)
            assertTrue(seenRequestLine.get().contains("/v1/device/heartbeat"))
        } finally {
            runCatching { proxyServer.close() }
        }
    }

    @Test fun downloadStatusTextLabelsProxyVsDirectAndVersionFromAssetName() {
        assertEquals("v0.3.5", cc.tanin.qingyu.core.net.UpdateManager.versionFromAssetName("qingyu-release-0.3.5.apk"))
        assertEquals("新版本", cc.tanin.qingyu.core.net.UpdateManager.versionFromAssetName("qingyu-release.apk"))
    }
}
