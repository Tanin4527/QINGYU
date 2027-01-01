package cc.tanin.qingyu

import cc.tanin.qingyu.core.policy.PolicyDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyModeAndSelectionTest {
    @Test fun autoVsManualGroupTypes() {
        assertTrue(PolicyDisplay.isAutoGroupType("url-test"))
        assertTrue(PolicyDisplay.isAutoGroupType("fallback"))
        assertTrue(PolicyDisplay.isAutoGroupType("load-balance"))
        assertTrue(PolicyDisplay.isAutoGroupType("relay"))
        assertFalse(PolicyDisplay.isAutoGroupType("select"))
        assertFalse(PolicyDisplay.isAutoGroupType("ssid"))
        assertTrue(PolicyDisplay.isManualSelectable("select"))
        assertFalse(PolicyDisplay.isManualSelectable("url-test"))
        assertFalse(PolicyDisplay.isManualSelectable("fallback"))
        assertFalse(PolicyDisplay.isManualSelectable("load-balance"))
    }

    @Test fun shortChineseLabelsAreDistinct() {
        assertEquals("手动", PolicyDisplay.shortTypeLabel("select"))
        assertEquals("自动优选", PolicyDisplay.shortTypeLabel("url-test"))
        assertEquals("故障转移", PolicyDisplay.shortTypeLabel("fallback"))
        assertEquals("自动均衡", PolicyDisplay.shortTypeLabel("load-balance"))
    }

    @Test fun matchesSelectionHandlesIdAndNameForms() {
        val labels = mapOf("sub_101" to "香港-IEPL-01", "sub_102" to "日本-02")
        assertTrue(PolicyDisplay.matchesSelection("香港-IEPL-01", "sub_101", labels))
        assertTrue(PolicyDisplay.matchesSelection("sub_101", "香港-IEPL-01", labels))
        assertTrue(PolicyDisplay.matchesSelection("sub_101", "sub_101", labels))
        assertFalse(PolicyDisplay.matchesSelection("日本-02", "sub_101", labels))
        assertFalse(PolicyDisplay.matchesSelection("香港-IEPL-01", null, labels))
    }
}
