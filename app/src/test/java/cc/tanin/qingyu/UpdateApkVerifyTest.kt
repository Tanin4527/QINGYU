package cc.tanin.qingyu

import cc.tanin.qingyu.core.net.UpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UPD-62 单元测试：更新包安装前校验（包名 + 签名证书 SHA-256 指纹）。
 *
 * - 指纹一致（格式 / 大小写 / 多签名者顺序不同也算一致）→ 通过；
 * - 指纹不一致、包名不匹配、多出签名者 → 拒绝；
 * - 任一侧指纹为空 / 无效 → 拒绝（fail-closed，绝不因读不到指纹放行）。
 */
class UpdateApkVerifyTest {

    private val pkg = "cc.tanin.qingyu"

    // 64 位十六进制的占位指纹（非真实证书指纹）
    private val fpA = "AA".repeat(32)
    private val fpB = "BB".repeat(32)
    private val fpC = "0123456789ABCDEF".repeat(4)

    private fun colonSeparated(fp: String): String =
        fp.chunked(2).joinToString(":").lowercase()

    @Test fun matchingFingerprintPasses() {
        val result = UpdateManager.verifyApkSignatureMatch(
            expectedPackageName = pkg,
            archivePackageName = pkg,
            installedFingerprints = listOf(fpA),
            archiveFingerprints = listOf(fpA),
        )
        assertTrue(result.ok)
    }

    @Test fun matchingFingerprintPassesAcrossFormats() {
        // 已安装侧是冒号分隔小写、更新包侧是纯大写，规范化后应判定一致
        val result = UpdateManager.verifyApkSignatureMatch(
            expectedPackageName = pkg,
            archivePackageName = pkg,
            installedFingerprints = listOf(colonSeparated(fpC)),
            archiveFingerprints = listOf(fpC),
        )
        assertTrue(result.ok)
    }

    @Test fun multipleSignersPassRegardlessOfOrder() {
        val result = UpdateManager.verifyApkSignatureMatch(
            expectedPackageName = pkg,
            archivePackageName = pkg,
            installedFingerprints = listOf(fpA, fpB),
            archiveFingerprints = listOf(fpB, fpA),
        )
        assertTrue(result.ok)
    }

    @Test fun mismatchedFingerprintRejected() {
        val result = UpdateManager.verifyApkSignatureMatch(
            expectedPackageName = pkg,
            archivePackageName = pkg,
            installedFingerprints = listOf(fpA),
            archiveFingerprints = listOf(fpB),
        )
        assertFalse(result.ok)
        assertTrue(result.message.contains("签名"))
    }

    @Test fun extraSignerInArchiveRejected() {
        // 更新包多出一个签名者：集合不完全一致，拒绝
        val result = UpdateManager.verifyApkSignatureMatch(
            expectedPackageName = pkg,
            archivePackageName = pkg,
            installedFingerprints = listOf(fpA),
            archiveFingerprints = listOf(fpA, fpB),
        )
        assertFalse(result.ok)
    }

    @Test fun emptyFingerprintsRejected() {
        // 更新包指纹为空
        assertFalse(
            UpdateManager.verifyApkSignatureMatch(pkg, pkg, listOf(fpA), emptyList()).ok,
        )
        // 当前版本指纹为空
        assertFalse(
            UpdateManager.verifyApkSignatureMatch(pkg, pkg, emptyList(), listOf(fpA)).ok,
        )
        // 两侧都为空也不能放行
        assertFalse(
            UpdateManager.verifyApkSignatureMatch(pkg, pkg, emptyList(), emptyList()).ok,
        )
        // 只有空白 / 无效指纹同样按空处理
        assertFalse(
            UpdateManager.verifyApkSignatureMatch(pkg, pkg, listOf(fpA), listOf("", "  ", "not-a-fingerprint")).ok,
        )
    }

    @Test fun mismatchedPackageNameRejected() {
        val result = UpdateManager.verifyApkSignatureMatch(
            expectedPackageName = pkg,
            archivePackageName = "com.example.other",
            installedFingerprints = listOf(fpA),
            archiveFingerprints = listOf(fpA),
        )
        assertFalse(result.ok)
        assertTrue(result.message.contains("包名"))
    }

    @Test fun blankArchivePackageNameRejected() {
        assertFalse(
            UpdateManager.verifyApkSignatureMatch(pkg, null, listOf(fpA), listOf(fpA)).ok,
        )
        assertFalse(
            UpdateManager.verifyApkSignatureMatch(pkg, "  ", listOf(fpA), listOf(fpA)).ok,
        )
    }

    @Test fun normalizeFingerprintValidatesShape() {
        assertEquals(fpC, UpdateManager.normalizeCertificateFingerprint(colonSeparated(fpC)))
        assertEquals(fpA, UpdateManager.normalizeCertificateFingerprint(" ${fpA.lowercase()} "))
        // 长度不对 / 含非十六进制字符 → 空串（无效）
        assertEquals("", UpdateManager.normalizeCertificateFingerprint("AABB"))
        assertEquals("", UpdateManager.normalizeCertificateFingerprint("GG".repeat(32)))
        assertEquals("", UpdateManager.normalizeCertificateFingerprint(""))
    }

    @Test fun certificateSha256HexMatchesKnownVector() {
        // SHA-256("abc") 的标准测试向量
        assertEquals(
            "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD",
            UpdateManager.certificateSha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
        assertEquals("", UpdateManager.certificateSha256Hex(ByteArray(0)))
    }
}
