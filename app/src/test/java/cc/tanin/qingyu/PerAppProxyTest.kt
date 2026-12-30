package cc.tanin.qingyu

import cc.tanin.qingyu.core.vpn.PerAppProxyConfig
import cc.tanin.qingyu.core.vpn.PerAppProxyMode
import cc.tanin.qingyu.core.vpn.PerAppProxyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerAppProxyTest {

    private val self = "cc.tanin.qingyu"

    @Test
    fun packageValidationAndNormalization() {
        assertTrue(PerAppProxyStore.isValidPackageName("com.example.app"))
        assertFalse(PerAppProxyStore.isValidPackageName("single"))
        assertFalse(PerAppProxyStore.isValidPackageName("com.example.1bad"))
        assertFalse(PerAppProxyStore.isValidPackageName(""))
        assertEquals(
            setOf("com.example.a", "com.example.b"),
            PerAppProxyStore.normalizePackages(
                listOf(" com.example.b ", "com.example.a", "com.example.a", "not a package", ""),
            ),
        )
    }

    @Test
    fun modeParsingFallsBackToOff() {
        assertEquals(PerAppProxyMode.BYPASS, PerAppProxyStore.parseMode("bypass"))
        assertEquals(PerAppProxyMode.PROXY_ONLY, PerAppProxyStore.parseMode("PROXY_ONLY"))
        assertEquals(PerAppProxyMode.OFF, PerAppProxyStore.parseMode(null))
        assertEquals(PerAppProxyMode.OFF, PerAppProxyStore.parseMode("garbage"))
    }

    @Test
    fun offDisallowsOnlySelfAndProtected() {
        val plan = PerAppProxyStore.plan(
            PerAppProxyConfig(PerAppProxyMode.OFF, setOf("com.example.a")),
            self,
            protectedPackages = setOf("com.example.remote"),
        )
        assertTrue(plan.allowed.isEmpty())
        assertEquals(setOf(self, "com.example.remote"), plan.disallowed)
        assertFalse(plan.emptyProxyOnly)
    }

    @Test
    fun bypassDisallowsSelectedPlusSelf() {
        val plan = PerAppProxyStore.plan(
            PerAppProxyConfig(PerAppProxyMode.BYPASS, setOf("com.example.a", self)),
            self,
        )
        assertTrue(plan.allowed.isEmpty())
        assertEquals(setOf("com.example.a", self), plan.disallowed)
    }

    @Test
    fun proxyOnlyAllowsSelectedButNeverSelfOrProtected() {
        val plan = PerAppProxyStore.plan(
            PerAppProxyConfig(
                PerAppProxyMode.PROXY_ONLY,
                setOf("com.example.a", self, "com.example.remote"),
            ),
            self,
            protectedPackages = setOf("com.example.remote"),
        )
        assertEquals(setOf("com.example.a"), plan.allowed)
        assertTrue(plan.disallowed.isEmpty())
        assertFalse(plan.emptyProxyOnly)
    }

    @Test
    fun proxyOnlyEmptySelectionFlagsFallback() {
        val plan = PerAppProxyStore.plan(
            PerAppProxyConfig(PerAppProxyMode.PROXY_ONLY, setOf(self)),
            self,
        )
        assertTrue(plan.emptyProxyOnly)
        assertTrue(plan.allowed.isEmpty())
        assertEquals(setOf(self), plan.disallowed)
    }

    @Test
    fun legacyBypassAppliesUntilExplicitlyConfigured() {
        val legacy = listOf("com.example.legacy")
        val beforeSave = PerAppProxyStore.resolvePlan(
            config = PerAppProxyConfig(),
            configured = false,
            legacyBypassPackages = legacy,
            selfPackage = self,
        )
        assertEquals(setOf("com.example.legacy", self), beforeSave.disallowed)

        // 用户显式选 OFF 后，旧示例名单不再生效。
        val afterSave = PerAppProxyStore.resolvePlan(
            config = PerAppProxyConfig(PerAppProxyMode.OFF),
            configured = true,
            legacyBypassPackages = legacy,
            selfPackage = self,
        )
        assertEquals(setOf(self), afterSave.disallowed)
    }
}
