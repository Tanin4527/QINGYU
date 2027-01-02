package cc.tanin.qingyu

import cc.tanin.qingyu.core.root.RootManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ROOT-136：RootManager.managerName() 纯函数识别（su -v/-V 关键词、/data/adb 目录、管理器包名）。 */
class RootManagerDetectTest {

    private fun name(
        versionOut: String = "",
        idOut: String = "uid=0(root) gid=0(root)",
        found: String? = "/system/bin/su",
        available: Boolean = true,
        versionCodeOut: String = "",
        managerDirs: Set<String> = emptySet(),
        installedPackages: Set<String> = emptySet(),
    ): String = RootManager.managerName(
        versionOut, idOut, found, available,
        versionCodeOut = versionCodeOut,
        managerDirs = managerDirs,
        installedPackages = installedPackages,
    )

    @Test fun specificVariantKeywordsWin() {
        assertEquals("SukiSU Nova", name(versionOut = "3.0.0:SukiSU Nova"))
        assertEquals("SukiSU Nova", name(versionOut = "sukisu-nova 3.0.0"))
        assertEquals("SukiSU Ultra", name(versionOut = "4.1.0:SukiSU Ultra"))
        assertEquals("KernelSU Next", name(versionOut = "3.4.2:KernelSU Next"))
        assertEquals("KernelSU Next", name(versionOut = "ksunext 33355"))
        // Kitsune 的版本串含 magisk 字样，须先于通用 Magisk 命中
        assertEquals("Kitsune Mask", name(versionOut = "31.0-kitsune:MAGISKSU"))
        assertEquals("Kitsune Mask", name(versionOut = "27.2:Magisk Delta"))
    }

    @Test fun versionCodeOutputAlsoParsed() {
        assertEquals("KernelSU Next", name(versionOut = "33355", versionCodeOut = "KernelSU-Next"))
        assertEquals("SukiSU Ultra", name(versionCodeOut = "sukisu_ultra"))
    }

    @Test fun genericVersionRefinedBySameFamilyPackage() {
        // Nova / Next 的 su -v 只报通用 KernelSU，靠包名区分
        assertEquals(
            "SukiSU Nova",
            name(versionOut = "3.0.0:KernelSU", installedPackages = setOf("com.sukisu.nova")),
        )
        assertEquals(
            "SukiSU Ultra",
            name(versionOut = "3.0.0:KernelSU", installedPackages = setOf("com.sukisu.ultra")),
        )
        assertEquals(
            "KernelSU Next",
            name(versionOut = "3.4.2:KernelSU", installedPackages = setOf("com.rifsxd.ksunext")),
        )
        assertEquals(
            "KernelSU",
            name(versionOut = "3.3.1:KernelSU", installedPackages = setOf("me.weishu.kernelsu")),
        )
        assertEquals(
            "Kitsune Mask",
            name(versionOut = "31.0:MAGISKSU", installedPackages = setOf("io.github.huskydg.magisk")),
        )
        assertEquals(
            "Magisk",
            name(versionOut = "30.7:MAGISKSU", installedPackages = setOf("com.topjohnwu.magisk")),
        )
    }

    @Test fun leftoverOtherFamilyPackageDoesNotOverride() {
        // 当前 Magisk + 残留 KernelSU 管理器包名，仍应报 Magisk
        assertEquals(
            "Magisk",
            name(versionOut = "30.7:MAGISKSU", installedPackages = setOf("me.weishu.kernelsu")),
        )
        // 当前 KernelSU + 残留 Magisk 目录，仍应报 KernelSU
        assertEquals(
            "KernelSU",
            name(versionOut = "3.3.1:KernelSU", managerDirs = setOf("magisk")),
        )
    }

    @Test fun bareSukisuIsUltraEraSignal() {
        assertEquals("SukiSU Ultra", name(versionOut = "4.0.0:sukisu"))
    }

    @Test fun genericManagersAndFallbacks() {
        assertEquals("KernelSU", name(versionOut = "3.3.1:KernelSU"))
        assertEquals("APatch", name(versionOut = "0.11.2:APatch"))
        assertEquals("Magisk", name(versionOut = "30.7:MAGISKSU"))
        assertEquals("Root", name(versionOut = "1.0:su"))
        assertEquals("none", name(versionOut = "", idOut = "", found = null, available = false))
    }

    @Test fun idContextAndSuPathSignals() {
        assertEquals(
            "SukiSU Nova",
            name(idOut = "uid=0(root) context=u:r:ksu:s0", installedPackages = setOf("com.sukisu.nova")),
        )
        assertEquals("KernelSU", name(idOut = "uid=0(root) context=u:r:ksu:s0"))
        assertEquals("Magisk", name(idOut = "uid=0(root) context=u:r:magisk:s0"))
        assertEquals("KernelSU", name(found = "/data/adb/ksu/bin/su"))
        assertEquals("APatch", name(found = "/data/adb/ap/bin/su"))
        assertEquals("Magisk", name(found = "/data/adb/magisk/su"))
    }

    @Test fun packageOnlyAndDirOnlySignals() {
        assertEquals("SukiSU Nova", name(installedPackages = setOf("com.sukisu.nova")))
        assertEquals("KernelSU Next", name(installedPackages = setOf("com.rifsxd.ksunext")))
        assertEquals("APatch", name(installedPackages = setOf("me.bmax.apatch")))
        // 多包共存按优先级：Nova 先于 Ultra（改名过渡期）
        assertEquals(
            "SukiSU Nova",
            name(installedPackages = setOf("com.sukisu.ultra", "com.sukisu.nova")),
        )
        assertEquals("KernelSU", name(managerDirs = setOf("ksu")))
        assertEquals("KernelSU", name(managerDirs = setOf("ksud")))
        assertEquals("APatch", name(managerDirs = setOf("ap")))
        assertEquals("APatch", name(managerDirs = setOf("apd")))
        assertEquals("Magisk", name(managerDirs = setOf("magisk")))
    }

    @Test fun legacyBooleanDirFlagsStillWork() {
        assertEquals(
            "KernelSU",
            RootManager.managerName("", "", null, available = true, ksuDirDetected = true),
        )
        assertEquals(
            "APatch",
            RootManager.managerName("", "", null, available = true, apDirDetected = true),
        )
        assertEquals(
            "Magisk",
            RootManager.managerName("", "", null, available = true, magiskDirDetected = true),
        )
    }

    // ------------------------------------------------------------ FEAT-193 TPROXY

    @Test fun tproxyPlanMarksOutputAndTproxiesPrerouting() {
        val plan = RootManager.buildTproxyPlan(tproxyPort = 7893)
        // 策略路由：带标流量回 lo 本地投递
        assertTrue(plan.any { it.startsWith("ip rule add fwmark ") && it.contains("lookup ${RootManager.TPROXY_TABLE}") })
        assertTrue(plan.any { it == "ip route add local default dev lo table ${RootManager.TPROXY_TABLE}" })
        // PREROUTING 接管链：TCP/UDP 都 TPROXY 到 tproxy-port
        assertTrue(plan.contains("iptables -t mangle -N ${RootManager.TPROXY_CHAIN}"))
        assertTrue(plan.any { it.contains("-A ${RootManager.TPROXY_CHAIN} -p tcp") && it.contains("-j TPROXY --on-port 7893") })
        assertTrue(plan.any { it.contains("-A ${RootManager.TPROXY_CHAIN} -p udp") && it.contains("-j TPROXY --on-port 7893") })
        assertTrue(plan.contains("iptables -t mangle -A PREROUTING -p tcp -j ${RootManager.TPROXY_CHAIN}"))
        assertTrue(plan.contains("iptables -t mangle -A PREROUTING -p udp -j ${RootManager.TPROXY_CHAIN}"))
        // OUTPUT 打标链：root 内核出站与私网目的不接管，其余 TCP/UDP 打标
        assertTrue(plan.any { it.contains("-A ${RootManager.TPROXY_OUTPUT_CHAIN} -m owner --uid-owner 0 -j RETURN") })
        assertTrue(plan.any { it.contains("-d 127.0.0.0/8 -j RETURN") })
        assertTrue(plan.any { it.contains("-d 192.168.0.0/16 -j RETURN") })
        // CGNAT/Tailscale 内层流量豁免，防打标送 mihomo 断远控
        assertTrue(plan.any { it.contains("-d 100.64.0.0/10 -j RETURN") })
        assertTrue(plan.any { it.contains("-A ${RootManager.TPROXY_OUTPUT_CHAIN} -p tcp -j MARK") })
        assertTrue(plan.any { it.contains("-A ${RootManager.TPROXY_OUTPUT_CHAIN} -p udp -j MARK") })
        assertTrue(plan.contains("iptables -t mangle -A OUTPUT -p tcp -j ${RootManager.TPROXY_OUTPUT_CHAIN}"))
        // TPROXY 目标绝不直接挂 OUTPUT（只在 PREROUTING 有效）
        assertFalse(plan.any { it.contains("-A OUTPUT") && it.contains("-j TPROXY") })
    }

    @Test fun tproxyCleanupRemovesChainsAndPolicyRoutingIdempotently() {
        val script = RootManager.buildTproxyCleanupScript()
        assertTrue(script.contains("-D OUTPUT -p tcp -j ${RootManager.TPROXY_OUTPUT_CHAIN}"))
        assertTrue(script.contains("-D PREROUTING -p udp -j ${RootManager.TPROXY_CHAIN}"))
        assertTrue(script.contains("-F ${RootManager.TPROXY_CHAIN}"))
        assertTrue(script.contains("-X ${RootManager.TPROXY_CHAIN}"))
        assertTrue(script.contains("-F ${RootManager.TPROXY_OUTPUT_CHAIN}"))
        assertTrue(script.contains("-X ${RootManager.TPROXY_OUTPUT_CHAIN}"))
        assertTrue(script.contains("ip rule del fwmark"))
        assertTrue(script.contains("ip route del local default dev lo table ${RootManager.TPROXY_TABLE}"))
        assertTrue(script.trimEnd().endsWith("echo QINGYU_TPROXY_REMOVED"))
        // 清理后复查：跳转/自建链残留时非零退出，不无条件报成功
        assertTrue(script.contains("-S OUTPUT") && script.contains("grep -q QINGYU_TPROXY"))
        assertTrue(script.contains("-S PREROUTING"))
        assertTrue(script.contains("-S ${RootManager.TPROXY_CHAIN}"))
        assertTrue(script.contains("-S ${RootManager.TPROXY_OUTPUT_CHAIN}"))
        assertTrue(script.contains("QINGYU_TPROXY_REMOVE_FAILED; exit 1"))
        // 每步容错：链不存在时重复清理也成功
        assertTrue(script.lineSequence().filter { it.isNotBlank() && !it.startsWith("echo") }
            .all { "|| true" in it || it.startsWith("while ") })
    }

    @Test fun tproxyApplyScriptCleansFirstThenFailsFast() {
        val script = RootManager.buildTproxyApplyScript(tproxyPort = 7893)
        val cleanupIdx = script.indexOf("-X ${RootManager.TPROXY_CHAIN}")
        val setEIdx = script.indexOf("set -e")
        val applyIdx = script.indexOf("-N ${RootManager.TPROXY_CHAIN}")
        assertTrue(cleanupIdx in 0 until setEIdx)
        assertTrue(setEIdx in 0 until applyIdx)
        assertTrue(script.contains("--on-port 7893"))
        assertTrue(script.trimEnd().endsWith("echo QINGYU_TPROXY_APPLIED"))
    }

    @Test fun tproxyResultRequiresExitZeroAndMarker() {
        assertTrue(RootManager.tproxyResult(0, "QINGYU_TPROXY_APPLIED", "QINGYU_TPROXY_APPLIED", "规则下发").success)
        // su/iptables 任一步失败（非零退出或缺成功标记）都判失败，调用方回滚开关
        assertFalse(RootManager.tproxyResult(1, "iptables: No chain/target/match by that name", "QINGYU_TPROXY_APPLIED", "规则下发").success)
        assertFalse(RootManager.tproxyResult(0, "", "QINGYU_TPROXY_APPLIED", "规则下发").success)
        assertFalse(RootManager.tproxyResult(-1, "", "QINGYU_TPROXY_APPLIED", "规则下发").success)
        assertTrue(RootManager.tproxyResult(1, "Permission denied", "QINGYU_TPROXY_APPLIED", "规则下发").detail.contains("Permission denied"))
    }

    // ------------------------------------------------------------ FIX-197 授权失败分类

    @Test fun classifyRootFailureDistinguishesDeniedTimeoutAndMissingSu() {
        val denied = RootManager.RootFailure.DENIED
        // S20 实测：重装后 UID 变化，Magisk 未弹窗直接回 Permission denied
        assertEquals(denied, RootManager.classifyRootFailure(1, "Permission denied"))
        assertEquals(denied, RootManager.classifyRootFailure(13, "su: permission denied"))
        assertEquals(denied, RootManager.classifyRootFailure(1, "not allowed"))
        assertEquals(
            RootManager.RootFailure.TIMEOUT,
            RootManager.classifyRootFailure(-1, "", timedOut = true),
        )
        // 超时优先于已捕捉的输出，避免把未确认弹窗误报为已拒绝
        assertEquals(
            RootManager.RootFailure.TIMEOUT,
            RootManager.classifyRootFailure(-1, "Permission denied", timedOut = true),
        )
        assertEquals(
            RootManager.RootFailure.SU_MISSING,
            RootManager.classifyRootFailure(-1, "Cannot run program \"su\"", launchFailed = true),
        )
        assertEquals(
            RootManager.RootFailure.SU_MISSING,
            RootManager.classifyRootFailure(127, "su: not found"),
        )
        assertEquals(
            RootManager.RootFailure.UNKNOWN,
            RootManager.classifyRootFailure(1, "something else"),
        )
        assertEquals(
            RootManager.RootFailure.NONE,
            RootManager.classifyRootFailure(0, "uid=0(root) gid=0(root)"),
        )
    }

    @Test fun rootFailureDetailGuidesManualGrantAndKeepsRawOutput() {
        val denied = RootManager.rootFailureDetail(
            RootManager.RootFailure.DENIED, "Permission denied",
        )
        assertTrue(denied.contains("Magisk → 超级用户"))
        assertTrue(denied.contains("手动为轻羽开启授权"))
        assertTrue(denied.contains("UID 变化"))
        assertTrue(denied.contains("Permission denied"))
        val timeout = RootManager.rootFailureDetail(RootManager.RootFailure.TIMEOUT, "")
        assertTrue(timeout.contains("超时"))
        assertTrue(timeout.contains("手动为轻羽开启授权"))
        val missing = RootManager.rootFailureDetail(RootManager.RootFailure.SU_MISSING, "")
        assertTrue(missing.contains("未找到可用的 su"))
    }

    @Test fun cleanSuEnvironmentDropsInjectedVarsAndPinsSystemPath() {
        val env = mutableMapOf(
            "LD_LIBRARY_PATH" to "/data/app/example/lib",
            "LD_PRELOAD" to "/data/app/example/hook.so",
            "CLASSPATH" to "/data/app/example/base.apk",
            "PATH" to "/data/app/example/bin",
            "HOME" to "/data/user/0/cc.tanin.qingyu",
        )
        RootManager.cleanSuEnvironment(env)
        assertFalse(env.containsKey("LD_LIBRARY_PATH"))
        assertFalse(env.containsKey("LD_PRELOAD"))
        assertFalse(env.containsKey("CLASSPATH"))
        assertTrue(env.getValue("PATH").startsWith("/system/bin:"))
        assertFalse(env.getValue("PATH").contains("/data/app/"))
        // 无关变量保留，不把 su 子进程环境清空
        assertEquals("/data/user/0/cc.tanin.qingyu", env["HOME"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun tproxyPlanRejectsInvalidPort() {
        RootManager.buildTproxyPlan(tproxyPort = 0)
    }
}
