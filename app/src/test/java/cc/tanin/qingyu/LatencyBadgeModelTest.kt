package cc.tanin.qingyu

import cc.tanin.qingyu.ui.components.LatencyBadgeState
import cc.tanin.qingyu.ui.components.latencyBadgeSpec
import org.junit.Assert.assertEquals
import org.junit.Test

/** H-01：测速徽标 5 种状态映射（ms==0 不再一律显示「拦截」）。 */
class LatencyBadgeModelTest {

    @Test fun rejectedShowsInterceptRegardlessOfMs() {
        val spec = latencyBadgeSpec(ms = 0, rejected = true)
        assertEquals(LatencyBadgeState.REJECT, spec.state)
        assertEquals("拦截", spec.label)
        // REJECT-IMG / REJECT-DROP 等同样由 rejected=true 传入，ms 有值也不改口径
        assertEquals("拦截", latencyBadgeSpec(ms = 42, rejected = true).label)
    }

    @Test fun untestedNewNodeShowsUntestedNotIntercept() {
        val spec = latencyBadgeSpec(ms = 0)
        assertEquals(LatencyBadgeState.UNTESTED, spec.state)
        assertEquals("未测", spec.label)
        assertEquals(LatencyBadgeState.UNTESTED, latencyBadgeSpec(ms = -1).state)
    }

    @Test fun timeoutErrorShowsTimeout() {
        assertEquals(LatencyBadgeState.TIMEOUT, latencyBadgeSpec(ms = 0, error = "timeout").state)
        assertEquals("超时", latencyBadgeSpec(ms = 0, error = "Connection timed out").label)
        assertEquals(LatencyBadgeState.TIMEOUT, latencyBadgeSpec(ms = 0, error = "测速超时").state)
    }

    @Test fun otherErrorShowsFailed() {
        val spec = latencyBadgeSpec(ms = 0, error = "connection refused")
        assertEquals(LatencyBadgeState.FAILED, spec.state)
        assertEquals("失败", spec.label)
    }

    @Test fun positiveMsShowsLatency() {
        val spec = latencyBadgeSpec(ms = 86)
        assertEquals(LatencyBadgeState.OK, spec.state)
        assertEquals("86 ms", spec.label)
        // 有真实延迟时旧 error 不覆盖读数
        assertEquals("86 ms", latencyBadgeSpec(ms = 86, error = "timeout").label)
    }
}
