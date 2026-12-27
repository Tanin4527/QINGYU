package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.CoreMeta
import cc.tanin.qingyu.core.engine.CoreRelease
import cc.tanin.qingyu.core.engine.CoreUpdater
import cc.tanin.qingyu.core.net.RelayDns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * S-01 单元测试：热更内核强制 SHA-256 + 16 KB ELF p_align + SafeDns。
 *
 * - 官方摘要规范化 / Release assets[].digest 解析 / 无摘要 fail-closed；
 * - ELF64 PT_LOAD p_align 解析与 16 KB 强制校验；
 * - 文件 SHA-256 校验与 hasValidHotCore 的 meta 复算（篡改 / 无 meta 无效）；
 * - 两个 OkHttpClient 都走 RelayDns.SafeDns.INSTANCE。
 */
class CoreUpdaterVerifyTest {

    private val shaA = "a".repeat(64)
    private val shaB = "0123456789abcdef".repeat(4)

    // ============================================================ 官方摘要

    @Test fun normalizeSha256AcceptsPrefixAndCaseRejectsGarbage() {
        assertEquals(shaB, CoreUpdater.normalizeSha256("sha256:${shaB.uppercase()}"))
        assertEquals(shaA, CoreUpdater.normalizeSha256("  $shaA  "))
        assertNull(CoreUpdater.normalizeSha256(""))
        assertNull(CoreUpdater.normalizeSha256("sha256:not-a-digest"))
        assertNull(CoreUpdater.normalizeSha256("a".repeat(63)))
        assertNull(CoreUpdater.normalizeSha256("g".repeat(64)))
    }

    @Test fun parseReleaseAssetDigestMatchesAssetNameOnly() {
        val json = """
            {"assets":[
              {"name":"other.gz","digest":"sha256:$shaA"},
              {"name":"mihomo-android-arm64-v8-v1.gz","digest":"sha256:$shaB"},
              {"name":"no-digest.gz"}
            ]}
        """.trimIndent()
        assertEquals(
            "sha256:$shaB",
            CoreUpdater.parseReleaseAssetDigest(json, "mihomo-android-arm64-v8-v1.gz"),
        )
        assertEquals("", CoreUpdater.parseReleaseAssetDigest(json, "missing.gz"))
        assertEquals("", CoreUpdater.parseReleaseAssetDigest(json, "no-digest.gz"))
        assertEquals("", CoreUpdater.parseReleaseAssetDigest("not json", "mihomo-android-arm64-v8-v1.gz"))
    }

    @Test fun requireOfficialSha256FailsClosedWithoutDigest() {
        // release.sha256 优先，其次查到的 assets[].digest
        assertEquals(shaA, CoreUpdater.requireOfficialSha256(CoreRelease(sha256 = shaA), "sha256:$shaB"))
        assertEquals(shaB, CoreUpdater.requireOfficialSha256(CoreRelease(), "sha256:$shaB"))
        // 两者都拿不到有效摘要：fail-closed，绝不无校验安装
        assertThrows(IllegalStateException::class.java) {
            CoreUpdater.requireOfficialSha256(CoreRelease())
        }
        assertThrows(IllegalStateException::class.java) {
            CoreUpdater.requireOfficialSha256(CoreRelease(sha256 = "bogus"), "sha256:also-bogus")
        }
    }

    @Test fun verifySha256PassesOnMatchAndThrowsOnMismatch() {
        val file = tempFile("qingyu-core-sha")
        try {
            file.writeBytes("hello qingyu".toByteArray(Charsets.UTF_8))
            val actual = CoreUpdater.sha256(file)
            CoreUpdater.verifySha256(file, "sha256:${actual.uppercase()}")
            assertThrows(IllegalStateException::class.java) {
                CoreUpdater.verifySha256(file, shaA)
            }
            assertThrows(IllegalStateException::class.java) {
                CoreUpdater.verifySha256(file, "")
            }
        } finally {
            file.delete()
        }
    }

    // ============================================================ ELF p_align

    /** 构造最小 ELF64 小端头 + 一个 PT_LOAD 程序头（可再加一个非 LOAD 段）。 */
    private fun elf64(loadAlign: Long, extraNonLoadAlign: Long? = null, size: Int = 4096): ByteArray {
        val phNum = if (extraNonLoadAlign == null) 1 else 2
        val bytes = ByteArray(size)
        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2 // ELF64
        bytes[5] = 1 // little endian
        fun put(offset: Int, value: Long, width: Int) {
            for (i in 0 until width) bytes[offset + i] = ((value shr (8 * i)) and 0xFF).toByte()
        }
        put(32, 64, 8) // e_phoff
        put(54, 56, 2) // e_phentsize
        put(56, phNum.toLong(), 2) // e_phnum
        // PT_LOAD
        put(64, 1, 4) // p_type
        put(64 + 48, loadAlign, 8) // p_align
        if (extraNonLoadAlign != null) {
            val base = 64 + 56
            put(base, 2, 4) // PT_DYNAMIC，不是 PT_LOAD，不应计入
            put(base + 48, extraNonLoadAlign, 8)
        }
        return bytes
    }

    @Test fun elfLoadMaxAlignReadsPtLoadOnly() {
        assertEquals(0x4000L, CoreUpdater.elfLoadMaxAlign(elf64(0x4000)))
        assertEquals(0x1000L, CoreUpdater.elfLoadMaxAlign(elf64(0x1000)))
        // 非 PT_LOAD 段的大 align 不能冒充 16 KB 对齐
        assertEquals(0x1000L, CoreUpdater.elfLoadMaxAlign(elf64(0x1000, extraNonLoadAlign = 0x10000)))
        assertEquals(0L, CoreUpdater.elfLoadMaxAlign(ByteArray(128)))
        assertEquals(0L, CoreUpdater.elfLoadMaxAlign(elf64(0x4000).copyOf(80))) // 程序头截断
    }

    @Test fun verifyElf16kAlignEnforcesMinimum() {
        val ok = tempFile("qingyu-core-align-ok")
        val bad = tempFile("qingyu-core-align-bad")
        try {
            ok.writeBytes(elf64(0x4000))
            bad.writeBytes(elf64(0x1000))
            CoreUpdater.verifyElf16kAlign(ok)
            assertEquals(0x4000L, CoreUpdater.elfLoadMaxAlign(ok))
            assertThrows(IllegalStateException::class.java) {
                CoreUpdater.verifyElf16kAlign(bad)
            }
        } finally {
            ok.delete()
            bad.delete()
        }
    }

    // ============================================================ hasValidHotCore 复算

    @Test fun isValidHotCoreRechecksMetaSha256() {
        val file = tempFile("qingyu-hot-core")
        try {
            // 达到 MIN_CORE_BYTES 下限的 ELF64（16 KB 对齐）文件
            val bytes = elf64(0x4000, size = (CoreUpdater.MIN_CORE_BYTES + 4096).toInt())
            file.writeBytes(bytes)
            val meta = CoreMeta(tag = "v1", sha256 = CoreUpdater.sha256(file))
            assertTrue(CoreUpdater.isValidHotCore(file, meta))

            // 篡改后 meta 摘要对不上：无效
            val tampered = bytes.copyOf()
            tampered[tampered.size - 1] = 0x55
            file.writeBytes(tampered)
            assertFalse(CoreUpdater.isValidHotCore(file, meta))

            // 无 meta / meta 无摘要：无效（不能把来历不明的二进制当热更内核）
            file.writeBytes(bytes)
            assertFalse(CoreUpdater.isValidHotCore(file, null))
            assertFalse(CoreUpdater.isValidHotCore(file, CoreMeta(tag = "v1", sha256 = "")))
            assertFalse(CoreUpdater.isValidHotCore(file, CoreMeta(tag = "v1", sha256 = shaA)))

            // 摘要对但只有 4 KB 对齐：无效
            val lowAlign = elf64(0x1000, size = (CoreUpdater.MIN_CORE_BYTES + 4096).toInt())
            file.writeBytes(lowAlign)
            assertFalse(
                CoreUpdater.isValidHotCore(file, CoreMeta(tag = "v1", sha256 = CoreUpdater.sha256(file))),
            )
        } finally {
            file.delete()
        }
    }

    // ============================================================ SafeDns

    @Test fun bothOkHttpClientsUseSafeDns() {
        assertSame(RelayDns.SafeDns.INSTANCE, CoreUpdater.client.dns)
        assertSame(RelayDns.SafeDns.INSTANCE, CoreUpdater.noRedirectClient.dns)
    }

    private fun tempFile(prefix: String): File =
        Files.createTempFile(prefix, ".tmp").toFile()
}
