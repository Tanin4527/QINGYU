
package cc.tanin.qingyu

import cc.tanin.qingyu.core.vpn.PerAppProxyConfig
import cc.tanin.qingyu.core.vpn.PerAppProxyMode
import cc.tanin.qingyu.core.vpn.PerAppProxyPlan
import cc.tanin.qingyu.core.vpn.PerAppProxyStore
import cc.tanin.qingyu.core.vpn.PerAppRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Root TUN 分应用代理：PerAppProxyStore 三态 → tun include-package / exclude-package。 */
class RootTunPerAppProxyTest {

    private val self = "cc.tanin.qingyu"

    private fun tun(config: PerAppProxyConfig, custom: List<String> = emptyList()) =
        PerAppProxyStore.tunPackages(PerAppProxyStore.plan(config, self), custom, self)

    @Test
    fun offExcludesOnlySelfAndCustomExcludes() {
        val r = tun(PerAppProxyConfig(PerAppProxyMode.OFF), listOf("com.example.custom"))
        assertTrue(r.include.isEmpty())
        assertEquals(listOf("com.example.custom", self), r.exclude)
    }

    @Test
    fun bypassBlacklistExcludesSelectedAndSelf() {
        val r = tun(PerAppProxyConfig(PerAppProxyMode.BYPASS, setOf("com.example.bank", "com.example.mail")))
        assertTrue(r.include.isEmpty())
        assertEquals(listOf("com.example.bank", "com.example.mail", self), r.exclude)
    }

    @Test
    fun proxyOnlyWhitelistWritesIncludeWithoutSelf() {
        val r = tun(PerAppProxyConfig(PerAppProxyMode.PROXY_ONLY, setOf("com.example.browser", self)))
        assertEquals(listOf("com.example.browser"), r.include)
        assertTrue(r.exclude.isEmpty())
    }

    @Test
    fun proxyOnlyRemovesCustomExcludedPackagesFromInclude() {
        val r = tun(
            PerAppProxyConfig(PerAppProxyMode.PROXY_ONLY, setOf("com.example.browser", "com.example.custom")),
            listOf("com.example.custom"),
        )
        assertEquals(listOf("com.example.browser"), r.include)
    }

    @Test
    fun emptyProxyOnlyFallsBackToExcludeSelf() {
        val r = tun(PerAppProxyConfig(PerAppProxyMode.PROXY_ONLY, emptySet()))
        assertTrue(r.include.isEmpty())
        assertEquals(listOf(self), r.exclude)
    }

    @Test
    fun explicitThreeStateOverridesAreHonored() {
        // 黑名单模式下把 com.example.bank 显式设为代理 → 不再排除
        val cfg = PerAppProxyConfig(
            mode = PerAppProxyMode.BYPASS,
            packages = setOf("com.example.bank"),
            routes = mapOf("com.example.bank" to PerAppRoute.PROXY, "com.example.chat" to PerAppRoute.DIRECT),
        )
        val r = tun(cfg)
        assertFalse("com.example.bank" in r.exclude)
        assertTrue("com.example.chat" in r.exclude)
        assertTrue(self in r.exclude)

        // 关闭模式下显式设为代理的应用进入白名单
        val only = tun(
            PerAppProxyConfig(mode = PerAppProxyMode.OFF, routes = mapOf("com.example.work" to PerAppRoute.PROXY)),
        )
        // OFF 默认全部代理：显式 PROXY 不改变「默认进隧道」，仍走 exclude 列表
        assertTrue(only.include.isEmpty())
        assertEquals(listOf(self), only.exclude)
    }

    @Test
    fun selfAlwaysExcludedEvenIfPlanIsOdd() {
        val r = PerAppProxyStore.tunPackages(PerAppProxyPlan(disallowed = emptySet()), emptyList(), self)
        assertTrue(self in r.exclude)
        val w = PerAppProxyStore.tunPackages(PerAppProxyPlan(allowed = setOf(self, "com.example.a")), emptyList(), self)
        assertFalse(self in w.include)
    }

    @Test
    fun legacyBypassUsedWhenNeverConfigured() {
        val plan = PerAppProxyStore.resolvePlan(
            config = PerAppProxyConfig(),
            configured = false,
            legacyBypassPackages = listOf("com.tencent.mm"),
            selfPackage = self,
        )
        val r = PerAppProxyStore.tunPackages(plan, emptyList(), self)
        assertEquals(listOf("com.tencent.mm", self), r.exclude)
    }
}
