package cc.tanin.qingyu

import cc.tanin.qingyu.core.root.RootManager
import org.junit.Assert.assertEquals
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
}
