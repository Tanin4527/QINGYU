package cc.tanin.qingyu

import cc.tanin.qingyu.core.vpn.PerAppProxyConfig
import cc.tanin.qingyu.core.vpn.PerAppProxyMode
import cc.tanin.qingyu.core.vpn.PerAppProxyStore
import cc.tanin.qingyu.core.vpn.PerAppRoute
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

    // PERAPP-145：胶囊三态循环顺序 代理 → 直连 → 绕过 → 代理。
    @Test
    fun routeCycleOrder() {
        assertEquals(PerAppRoute.DIRECT, PerAppRoute.PROXY.next())
        assertEquals(PerAppRoute.BYPASS, PerAppRoute.DIRECT.next())
        assertEquals(PerAppRoute.PROXY, PerAppRoute.BYPASS.next())
    }

    // PERAPP-145：旧黑白名单派生三态，已选不丢。
    @Test
    fun routeForDerivesFromLegacyModes() {
        val off = PerAppProxyConfig(PerAppProxyMode.OFF, setOf("com.example.a"))
        assertEquals(PerAppRoute.PROXY, PerAppProxyStore.routeFor(off, "com.example.a"))
        assertEquals(PerAppRoute.PROXY, PerAppProxyStore.routeFor(off, "com.example.b"))

        val blacklist = PerAppProxyConfig(PerAppProxyMode.BYPASS, setOf("com.example.a"))
        assertEquals(PerAppRoute.BYPASS, PerAppProxyStore.routeFor(blacklist, "com.example.a"))
        assertEquals(PerAppRoute.PROXY, PerAppProxyStore.routeFor(blacklist, "com.example.b"))

        val whitelist = PerAppProxyConfig(PerAppProxyMode.PROXY_ONLY, setOf("com.example.a"))
        assertEquals(PerAppRoute.PROXY, PerAppProxyStore.routeFor(whitelist, "com.example.a"))
        assertEquals(PerAppRoute.BYPASS, PerAppProxyStore.routeFor(whitelist, "com.example.b"))
    }

    // PERAPP-145：显式覆盖优先，且点按循环只写覆盖、不动旧 mode/packages。
    @Test
    fun cycledWritesOverrideOnly() {
        val legacy = PerAppProxyConfig(PerAppProxyMode.BYPASS, setOf("com.example.a"))
        val once = PerAppProxyStore.cycled(legacy, "com.example.a") // 绕过 → 代理
        assertEquals(PerAppRoute.PROXY, PerAppProxyStore.routeFor(once, "com.example.a"))
        assertEquals(PerAppProxyMode.BYPASS, once.mode)
        assertEquals(setOf("com.example.a"), once.packages)
        val twice = PerAppProxyStore.cycled(once, "com.example.a") // 代理 → 直连
        assertEquals(PerAppRoute.DIRECT, PerAppProxyStore.routeFor(twice, "com.example.a"))
        // 非法包名不写入。
        assertEquals(legacy, PerAppProxyStore.cycled(legacy, "not a package"))
    }

    // PERAPP-145：三态覆盖真实改变 plan（黑名单下代理覆盖重新入隧道、直连排除）。
    @Test
    fun planAppliesRouteOverridesInBypassMode() {
        val config = PerAppProxyConfig(
            mode = PerAppProxyMode.BYPASS,
            packages = setOf("com.example.a"),
            routes = mapOf(
                "com.example.a" to PerAppRoute.PROXY,
                "com.example.b" to PerAppRoute.DIRECT,
                "com.example.c" to PerAppRoute.BYPASS,
            ),
        )
        val plan = PerAppProxyStore.plan(config, self)
        assertTrue(plan.allowed.isEmpty())
        assertEquals(setOf("com.example.b", "com.example.c", self), plan.disallowed)
    }

    // PERAPP-145：白名单下代理覆盖加入 allowed、直连覆盖移出 allowed。
    @Test
    fun planAppliesRouteOverridesInProxyOnlyMode() {
        val config = PerAppProxyConfig(
            mode = PerAppProxyMode.PROXY_ONLY,
            packages = setOf("com.example.a", "com.example.b"),
            routes = mapOf(
                "com.example.b" to PerAppRoute.DIRECT,
                "com.example.c" to PerAppRoute.PROXY,
            ),
        )
        val plan = PerAppProxyStore.plan(config, self)
        assertEquals(setOf("com.example.a", "com.example.c"), plan.allowed)
        assertTrue(plan.disallowed.isEmpty())
        assertFalse(plan.emptyProxyOnly)
    }

    // PERAPP-145：关闭模式下把应用点为直连/绕过也真实排除，代理则不排除。
    @Test
    fun planAppliesRouteOverridesInOffMode() {
        val config = PerAppProxyConfig(
            mode = PerAppProxyMode.OFF,
            routes = mapOf(
                "com.example.a" to PerAppRoute.DIRECT,
                "com.example.b" to PerAppRoute.PROXY,
            ),
        )
        val plan = PerAppProxyStore.plan(config, self)
        assertEquals(setOf("com.example.a", self), plan.disallowed)
    }

    // PERAPP-145：批量设置与三态编码往返，非法条目丢弃。
    @Test
    fun bulkRouteAndEncodeDecodeRoundTrip() {
        val config = PerAppProxyStore.withRoute(
            PerAppProxyConfig(),
            listOf("com.example.a", "com.example.b", "bad"),
            PerAppRoute.DIRECT,
        )
        assertEquals(PerAppRoute.DIRECT, PerAppProxyStore.routeFor(config, "com.example.a"))
        assertEquals(PerAppRoute.DIRECT, PerAppProxyStore.routeFor(config, "com.example.b"))

        val encoded = PerAppProxyStore.encodeRoutes(config.routes)
        assertEquals(config.routes, PerAppProxyStore.decodeRoutes(encoded))
        assertEquals(
            mapOf("com.example.a" to PerAppRoute.BYPASS),
            PerAppProxyStore.decodeRoutes(
                listOf("com.example.a=BYPASS", "bad=PROXY", "com.example.b=NOPE", "garbage"),
            ),
        )
    }
}
