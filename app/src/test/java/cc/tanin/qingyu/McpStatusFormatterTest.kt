package cc.tanin.qingyu

import cc.tanin.qingyu.ui.screens.McpDaemonState
import cc.tanin.qingyu.ui.screens.McpOverallState
import cc.tanin.qingyu.ui.screens.McpStatusTone
import cc.tanin.qingyu.ui.screens.formatMcpStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CORE-15：AI / MCP 页双层状态格式化——全在线 / App 重连但守护在线 / 双离线三态。 */
class McpStatusFormatterTest {

    private val now = 1_700_000_000_000L

    @Test fun allOnlineShowsBothLayersWithPid() {
        val s = formatMcpStatus(
            appOnline = true,
            lastHeartbeatAt = now - 5_000L,
            daemonState = McpDaemonState.ONLINE,
            daemonPid = 4242,
            daemonProbedAt = now - 2_000L,
            nowMs = now,
        )
        assertEquals(McpOverallState.ALL_ONLINE, s.overall)
        assertEquals(McpStatusTone.OK, s.tone)
        assertTrue(s.appLine.contains("Layer 1"))
        assertTrue(s.appLine.contains("在线"))
        assertTrue(s.daemonLine.contains("Layer 2"))
        assertTrue(s.daemonLine.contains("PID 4242"))
    }

    @Test fun appReconnectingButDaemonOnlineIsNeutralNotScary() {
        // 冷启动偶发 connection closed：App 尚未心跳成功，但守护在线
        val s = formatMcpStatus(
            appOnline = false,
            appRetrying = true,
            lastHeartbeatAt = 0L,
            daemonState = McpDaemonState.ONLINE,
            daemonPid = 4242,
            daemonProbedAt = now - 2_000L,
            nowMs = now,
        )
        assertEquals(McpOverallState.APP_RECONNECTING_DAEMON_ONLINE, s.overall)
        assertEquals(McpStatusTone.NEUTRAL, s.tone)
        assertTrue(s.headline.contains("守护仍在线"))
        assertTrue(s.detail.contains("自动重连"))
        // 不再用吓人的「尚未成功心跳」口径
        assertFalse(s.headline.contains("尚未成功心跳"))
        assertFalse(s.appLine.contains("尚未成功心跳"))
        assertFalse(s.detail.contains("尚未成功心跳"))
    }

    @Test fun bothOfflineWarns() {
        val s = formatMcpStatus(
            appOnline = false,
            appRetrying = true,
            lastHeartbeatAt = now - 120_000L,
            daemonState = McpDaemonState.OFFLINE,
            nowMs = now,
        )
        assertEquals(McpOverallState.BOTH_OFFLINE, s.overall)
        assertEquals(McpStatusTone.WARN, s.tone)
        assertTrue(s.headline.contains("双层都离线"))
        assertTrue(s.daemonLine.contains("未运行"))
    }

    @Test fun daemonUnknownDoesNotClaimBothOffline() {
        val s = formatMcpStatus(
            appOnline = false,
            appRetrying = true,
            daemonState = McpDaemonState.UNKNOWN,
            nowMs = now,
        )
        assertEquals(McpOverallState.DAEMON_UNKNOWN, s.overall)
        assertEquals(McpStatusTone.NEUTRAL, s.tone)
    }
}
