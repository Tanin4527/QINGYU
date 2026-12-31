package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.AppAttribution
import cc.tanin.qingyu.core.engine.ConnectionsLogPolicy
import cc.tanin.qingyu.core.engine.ConnectionsStreamHandle
import cc.tanin.qingyu.core.engine.ConnectionsWebSocketUrl
import cc.tanin.qingyu.core.engine.MihomoApiClient
import cc.tanin.qingyu.core.engine.MihomoConnection
import cc.tanin.qingyu.core.engine.MihomoConnections
import cc.tanin.qingyu.core.engine.ProcNetParser
import cc.tanin.qingyu.core.engine.ProcNetUidResolver
import cc.tanin.qingyu.ui.screens.connectionsClearFeedback
import cc.tanin.qingyu.ui.screens.connectionsFilterFeedback
import cc.tanin.qingyu.ui.screens.connectionsStatusText
import cc.tanin.qingyu.ui.screens.visibleConnections
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CONN-124 单元测试：
 * - /proc/net/tcp 与 tcp6 解析（源端口十六进制 → uid、ESTABLISHED 优先、畸形行跳过）；
 * - /connections JSON 解析（host/destinationIP/sourcePort/uid/chains/rule 等新字段）；
 * - UI 节流 1s、内存上限 500 条、实时速率差分、关键词/策略组筛选；
 * - WS 句柄显式关闭清理（close 帧 + cancel、幂等、对端关闭只清理一次）；
 * - ProcNetUidResolver 注入假 /proc 文本的归因与未知兜底。
 * 全部使用 example.com 等占位值，不含真实订阅或节点凭据。
 */
class ConnectionsAndUidTest {

    // ============================================================ /proc/net/tcp 解析

    @Test
    fun procNetTcpParsesHexPortToUid() {
        // 0xC350 = 50000，0x1F90 = 8080；uid 列为第 8 列（下标 7）
        val tcp = """
              sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
               0: 0100007F:C350 0200007F:01BB 01 00000000:00000000 00:00000000 00000000 10123        0 123456 1 0000000000000000 20 4 30 10 -1
               1: 00000000:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 234567 1 0000000000000000 100 0 0 10 -1
        """.trimIndent()
        val map = ProcNetParser.parse(tcp)
        assertEquals(10123, map[50000])
        assertEquals(1000, map[8080])
        assertEquals(2, map.size)
    }

    @Test
    fun procNetTcpEstablishedWinsAndMalformedSkipped() {
        val tcp = """
              sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
               0: 0100007F:C351 0200007F:01BB 06 00000000:00000000 00:00000000 00000000  9999        0 111 1 0 20 4 30 10 -1
               1: 0100007F:C351 0200007F:01BB 01 00000000:00000000 00:00000000 00000000 10123        0 222 1 0 20 4 30 10 -1
               2: garbage line
               3: 0100007F:ZZZZ 0200007F:01BB 01 00000000:00000000 00:00000000 00000000 10123        0 333 1 0 20 4 30 10 -1
               4: 0100007F:0000 0200007F:01BB 01 00000000:00000000 00:00000000 00000000 10123        0 444 1 0 20 4 30 10 -1
        """.trimIndent()
        val map = ProcNetParser.parse(tcp)
        // 同端口 ESTABLISHED(01) 的 uid 胜出；畸形行与 0 端口跳过
        assertEquals(mapOf(50001 to 10123), map)
    }

    @Test
    fun procNetTcp6MergedWithoutOverwritingTcp() {
        val tcp = " 0: 0100007F:C350 0200007F:01BB 01 00000000:00000000 00:00000000 00000000 10123 0 111 1 0"
        val tcp6 = """
             0: 00000000000000000000000001000000:C350 00000000000000000000000002000000:01BB 01 00000000:00000000 00:00000000 00000000 10999 0 222 1 0
             1: 00000000000000000000000001000000:C352 00000000000000000000000002000000:01BB 01 00000000:00000000 00:00000000 00000000 10222 0 333 1 0
        """.trimIndent()
        val map = ProcNetParser.parseAll(tcp, tcp6)
        assertEquals(10123, map[50000])
        assertEquals(10222, map[50002])
    }

    // ============================================================ /connections JSON 解析

    @Test
    fun parseConnectionsExtractsAttributionFields() {
        val client = MihomoApiClient("http://127.0.0.1:9090") { "example-secret" }
        val body = """
            {"downloadTotal": 2048, "uploadTotal": 1024, "memory": 4096, "connections": [
              {"id": "conn-1", "upload": 100, "download": 200, "start": "2026-12-30T00:00:00Z",
               "chains": ["节点选择", "example-node"], "rule": "DOMAIN-SUFFIX", "rulePayload": "example.com",
               "metadata": {"network": "tcp", "type": "Tun", "sourceIP": "198.18.0.1", "sourcePort": "50000",
                            "destinationIP": "93.184.216.34", "destinationPort": "443",
                            "host": "www.example.com", "uid": 10123, "process": "com.example.app",
                            "inboundName": "tun-in"}}
            ]}
        """.trimIndent()
        val snapshot = client.parseConnections(body)
        assertEquals(2048L, snapshot.downloadTotal)
        assertEquals(1024L, snapshot.uploadTotal)
        assertEquals(1, snapshot.connections.size)
        val conn = snapshot.connections[0]
        assertEquals("www.example.com", conn.host)
        assertEquals("www.example.com:443", conn.destination)
        assertEquals("93.184.216.34", conn.destinationIP)
        assertEquals(443, conn.destinationPort)
        assertEquals(50000, conn.sourcePort)
        assertEquals(10123, conn.uid)
        assertEquals("TCP", conn.network)
        assertEquals(listOf("节点选择", "example-node"), conn.chains)
        assertEquals("DOMAIN-SUFFIX", conn.rule)
        assertEquals("conn-1", conn.stableKey)
        client.close()
    }

    @Test
    fun parseConnectionsToleratesGarbageAndMissingMetadata() {
        val client = MihomoApiClient("http://127.0.0.1:9090") { "example-secret" }
        assertEquals(0, client.parseConnections("not json").connections.size)
        assertEquals(0, client.parseConnections("{}").connections.size)
        val snapshot = client.parseConnections(
            """{"connections": [{"id": "x", "upload": 1, "download": 2}]}""",
        )
        assertEquals(1, snapshot.connections.size)
        assertEquals(-1, snapshot.connections[0].uid)
        assertEquals(0, snapshot.connections[0].sourcePort)
        assertEquals("-", snapshot.connections[0].host)
        client.close()
    }

    // ============================================================ 节流 / 上限 / 速率 / 筛选

    @Test
    fun throttleEmitsAtMostOncePerSecond() {
        assertTrue(ConnectionsLogPolicy.shouldEmit(0L, 10_000L))
        assertFalse(ConnectionsLogPolicy.shouldEmit(10_000L, 10_500L))
        assertFalse(ConnectionsLogPolicy.shouldEmit(10_000L, 10_999L))
        assertTrue(ConnectionsLogPolicy.shouldEmit(10_000L, 11_000L))
        assertEquals(1000L, ConnectionsLogPolicy.UI_THROTTLE_MS)
    }

    @Test
    fun capKeepsAtMost500ByTraffic() {
        val many = (1..600).map { i ->
            MihomoConnection(id = "c$i", download = i.toLong(), upload = 0)
        }
        val capped = ConnectionsLogPolicy.cap(MihomoConnections(connections = many))
        assertEquals(500, capped.connections.size)
        assertEquals(500, ConnectionsLogPolicy.MAX_RETAINED)
        // 保留流量最大的 500 条：最小保留 download=101，c100 被裁掉
        assertTrue(capped.connections.none { it.id == "c100" })
        assertTrue(capped.connections.any { it.id == "c600" })
        // 未超限原样返回
        val small = MihomoConnections(connections = many.take(3))
        assertEquals(small, ConnectionsLogPolicy.cap(small))
    }

    @Test
    fun ratesDiffAdjacentFrames() {
        val prev = MihomoConnections(
            connections = listOf(
                MihomoConnection(id = "a", upload = 1000, download = 2000),
                MihomoConnection(id = "gone", upload = 5, download = 5),
            ),
        )
        val curr = MihomoConnections(
            connections = listOf(
                MihomoConnection(id = "a", upload = 3000, download = 6000),
                MihomoConnection(id = "new", upload = 999, download = 999),
            ),
        )
        val rates = ConnectionsLogPolicy.rates(prev, curr, elapsedMs = 2000)
        assertEquals(1000L, rates["a"]?.uploadPerSec)
        assertEquals(2000L, rates["a"]?.downloadPerSec)
        // 新连接无上一帧不伪造速率；间隔非正返回空表
        assertFalse(rates.containsKey("new"))
        assertTrue(ConnectionsLogPolicy.rates(prev, curr, elapsedMs = 0).isEmpty())
        assertTrue(ConnectionsLogPolicy.rates(null, curr, elapsedMs = 1000).isEmpty())
    }

    @Test
    fun keywordAndGroupFiltering() {
        val conn = MihomoConnection(
            id = "a",
            host = "www.example.com",
            destination = "www.example.com:443",
            rule = "DOMAIN-SUFFIX",
            rulePayload = "example.com",
            chains = listOf("节点选择", "example-node"),
            network = "TCP",
            type = "Tun",
        )
        assertTrue(ConnectionsLogPolicy.matchesKeyword(conn, ""))
        assertTrue(ConnectionsLogPolicy.matchesKeyword(conn, "example"))
        assertTrue(ConnectionsLogPolicy.matchesKeyword(conn, "节点选择"))
        assertFalse(ConnectionsLogPolicy.matchesKeyword(conn, "other.invalid"))
        assertTrue(ConnectionsLogPolicy.matchesGroup(conn, ""))
        assertTrue(ConnectionsLogPolicy.matchesGroup(conn, "节点选择"))
        assertFalse(ConnectionsLogPolicy.matchesGroup(conn, "自动选择"))
        assertEquals(
            listOf("example-node", "节点选择"),
            ConnectionsLogPolicy.chainNames(MihomoConnections(connections = listOf(conn))),
        )
    }

    // ============================================================ WS 关闭清理

    private class FakeWebSocket : WebSocket {
        var closeCode: Int? = null
        var cancelled = false
        override fun request(): Request =
            Request.Builder().url("ws://127.0.0.1:9090/connections").build()
        override fun queueSize(): Long = 0
        override fun send(text: String): Boolean = true
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean {
            closeCode = code
            return true
        }
        override fun cancel() {
            cancelled = true
        }
    }

    @Test
    fun streamHandleCloseIsExplicitAndIdempotent() {
        val socket = FakeWebSocket()
        var cleanups = 0
        val handle = ConnectionsStreamHandle(socket) { cleanups++ }
        assertFalse(handle.isClosed)
        handle.close()
        assertTrue(handle.isClosed)
        assertEquals(1000, socket.closeCode)
        assertTrue(socket.cancelled)
        assertEquals(1, cleanups)
        // 幂等：重复 close / 对端关闭回调都不再重复清理
        handle.close()
        handle.markClosedByPeer()
        assertEquals(1, cleanups)
    }

    @Test
    fun streamHandlePeerCloseCleansUpOnceWithoutCloseFrame() {
        val socket = FakeWebSocket()
        var cleanups = 0
        val handle = ConnectionsStreamHandle(socket) { cleanups++ }
        handle.markClosedByPeer()
        assertTrue(handle.isClosed)
        assertTrue(socket.cancelled)
        assertEquals(null, socket.closeCode)
        handle.close()
        assertEquals(1, cleanups)
    }

    // ============================================================ WS-132 URL 鉴权 / 脱敏 / 重连退避

    @Test
    fun wsUrlCarriesActualPortAndEncodedToken() {
        // 随机端口必须原样保留（不能回落默认 9090），secret 走 ?token= 且被编码
        val url = ConnectionsWebSocketUrl.build(
            "http://127.0.0.1:49152",
            "example secret+/=",
        )
        assertEquals(
            "ws://127.0.0.1:49152/connections?token=example%20secret%2B%2F%3D",
            url,
        )
    }

    @Test
    fun wsUrlHttpsPathPrefixBlankSecretAndInvalidBase() {
        assertEquals(
            "wss://127.0.0.1:8443/api/connections?token=example-secret",
            ConnectionsWebSocketUrl.build("https://127.0.0.1:8443/api/", "example-secret"),
        )
        // 无 secret 时不拼空 token；非法 base 返回 null 而不是抛异常
        assertEquals(
            "ws://127.0.0.1:9090/connections",
            ConnectionsWebSocketUrl.build("http://127.0.0.1:9090", ""),
        )
        assertEquals(null, ConnectionsWebSocketUrl.build("not a url", "example-secret"))
    }

    @Test
    fun wsFailureRedactionStripsSecretAndToken() {
        val secret = "example-secret-value"
        val redacted = ConnectionsWebSocketUrl.redact(
            "failed ws://127.0.0.1:49152/connections?token=$secret Bearer $secret",
            secret,
        )
        assertFalse(redacted.contains(secret))
        assertTrue(redacted.contains("token=***"))
        assertEquals("未知原因", ConnectionsWebSocketUrl.redact(null, secret))
        assertEquals("未知原因", ConnectionsWebSocketUrl.redact("", secret))
    }

    @Test
    fun wsRetryBackoffCapsAtTenSeconds() {
        assertEquals(1_000L, ConnectionsLogPolicy.wsRetryDelayMs(0))
        assertEquals(1_000L, ConnectionsLogPolicy.wsRetryDelayMs(1))
        assertEquals(2_000L, ConnectionsLogPolicy.wsRetryDelayMs(2))
        assertEquals(5_000L, ConnectionsLogPolicy.wsRetryDelayMs(3))
        assertEquals(10_000L, ConnectionsLogPolicy.wsRetryDelayMs(4))
        assertEquals(10_000L, ConnectionsLogPolicy.wsRetryDelayMs(99))
    }

    @Test
    fun closedClientReturnsClosedStreamHandle() {
        val client = MihomoApiClient("http://127.0.0.1:9090") { "example-secret" }
        client.close()
        val handle = client.openConnectionsStream(onSnapshot = { })
        assertTrue(handle.isClosed)
        assertEquals(0, client.activeConnectionStreamCount)
    }

    // ============================================================ 归因解析器

    @Test
    fun resolverFallsBackToUnknownAndProcessName() {
        val procText = " 0: 0100007F:C350 0200007F:01BB 01 00000000:00000000 00:00000000 00000000 10123 0 111 1 0"
        // context=null：uid 映射不到包名时诚实未知，不抛异常
        val resolver = ProcNetUidResolver(null, rootEnabled = true, procReader = { procText })
        assertEquals(AppAttribution.UNKNOWN_DISPLAY, resolver.resolveBySourcePort(50000).displayName)
        assertEquals(AppAttribution.UNKNOWN_DISPLAY, resolver.resolveBySourcePort(59999).displayName)
        assertEquals(AppAttribution.UNKNOWN_DISPLAY, resolver.resolveBySourcePort(0).displayName)
        assertEquals("系统", resolver.resolveByUid(1000).displayName)
        // 内核进程名兜底
        val byProcess = resolver.resolveFor(
            MihomoConnection(id = "a", sourcePort = 59999, process = "com.example.app"),
        )
        assertEquals("com.example.app", byProcess.displayName)
        // 批量归因不抛异常且键齐全
        val all = resolver.resolveAll(
            MihomoConnections(
                connections = listOf(
                    MihomoConnection(id = "a", sourcePort = 50000),
                    MihomoConnection(id = "b", process = "com.example.other"),
                ),
            ),
        )
        assertEquals(setOf("a", "b"), all.keys)
        resolver.clearCache()
    }

    // ============================================================ CONN-149 筛选反馈 / 暂停清空 / 状态诚实

    @Test
    fun statusTextNeverClaimsOnlineWhenDisconnectedPausedOrBackground() {
        // 断开后即使 wsActive 残留 true 也不标在线/已订阅
        val disconnected = connectionsStatusText(
            connected = false, paused = false, foreground = true, wsActive = true,
        )
        assertTrue(disconnected.contains("未连接"))
        assertFalse(disconnected.contains("已订阅"))
        // 暂停优先于 wsActive 残留
        val paused = connectionsStatusText(
            connected = true, paused = true, foreground = true, wsActive = true,
        )
        assertTrue(paused.contains("已暂停"))
        assertFalse(paused.contains("已订阅"))
        // 切后台不标在线
        val background = connectionsStatusText(
            connected = true, paused = false, foreground = false, wsActive = true,
        )
        assertTrue(background.contains("切后台"))
        assertFalse(background.contains("已订阅"))
        // 真正订阅才标已订阅；未连通如实回落轮询
        assertTrue(
            connectionsStatusText(true, paused = false, foreground = true, wsActive = true)
                .contains("WebSocket 已订阅"),
        )
        assertTrue(
            connectionsStatusText(true, paused = false, foreground = true, wsActive = false)
                .contains("回落轮询"),
        )
    }

    @Test
    fun filterFeedbackExplainsEmptyAndDisconnectedStates() {
        val disconnected = connectionsFilterFeedback(
            label = "全部策略组", connected = false, totalCount = 0, matchedCount = 0,
        )
        assertTrue(disconnected.contains("已筛选：全部策略组"))
        assertTrue(disconnected.contains("未连接"))
        assertTrue(disconnected.contains("连接后自动"))
        val emptyConnected = connectionsFilterFeedback(
            label = "节点选择", connected = true, totalCount = 0, matchedCount = 0,
        )
        assertTrue(emptyConnected.contains("没有活跃连接"))
        val matched = connectionsFilterFeedback(
            label = "节点选择", connected = true, totalCount = 5, matchedCount = 2,
        )
        assertEquals("已筛选：节点选择 · 匹配 2/5 条", matched)
    }

    @Test
    fun clearFeedbackCoversEmptyAndCleared() {
        assertTrue(connectionsClearFeedback(0).contains("已为空"))
        val cleared = connectionsClearFeedback(3)
        assertTrue(cleared.contains("已清空 3 条"))
        assertTrue(cleared.contains("不断开连接"))
    }

    @Test
    fun visibleConnectionsHidesClearedButShowsNewAndKeepsFilters() {
        val a = MihomoConnection(
            id = "a", host = "www.example.com", destination = "www.example.com:443",
            chains = listOf("节点选择"), download = 300,
        )
        val b = MihomoConnection(
            id = "b", host = "api.example.invalid", destination = "api.example.invalid:443",
            chains = listOf("自动选择"), download = 200,
        )
        val fresh = MihomoConnection(
            id = "c", host = "new.example.com", destination = "new.example.com:443",
            chains = listOf("节点选择"), download = 100,
        )
        val all = listOf(a, b, fresh)
        // 清空 a/b 后只剩新连接 c；已清空条目不因额外命中（归因）复活
        assertEquals(
            listOf("c"),
            visibleConnections(all, hiddenKeys = setOf("a", "b"), query = "", groupFilter = "") { true }
                .map { it.id },
        )
        // 搜索 + 策略组筛选不回归（大小写/空白归一化）
        assertEquals(
            listOf("a", "c"),
            visibleConnections(all, hiddenKeys = emptySet(), query = " EXAMPLE.com ", groupFilter = "节点选择")
                .map { it.id },
        )
        assertEquals(
            listOf("b"),
            visibleConnections(all, hiddenKeys = emptySet(), query = "", groupFilter = "自动选择")
                .map { it.id },
        )
        // 无筛选时按流量降序
        assertEquals(
            listOf("a", "b", "c"),
            visibleConnections(all, hiddenKeys = emptySet(), query = "", groupFilter = "").map { it.id },
        )
    }
}
