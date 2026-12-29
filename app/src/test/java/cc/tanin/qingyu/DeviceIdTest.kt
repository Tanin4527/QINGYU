package cc.tanin.qingyu

import cc.tanin.qingyu.core.remote.DeviceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdTest {

    @Test
    fun normalizeModelFoldsSeparatorsAndCapsLength() {
        assertEquals("sm-s908n", DeviceId.normalizeModel("SM-S908N"))
        assertEquals("pixel-8-pro", DeviceId.normalizeModel("  Pixel__8   Pro  "))
        assertEquals("device", DeviceId.normalizeModel(""))
        assertEquals("device", DeviceId.normalizeModel(" -_/ "))
        assertEquals(24, DeviceId.normalizeModel("a".repeat(40)).length)
    }

    @Test
    fun shortHashIsSixLowercaseHexAndStable() {
        val h1 = DeviceId.shortHash("0123456789abcdef")
        val h2 = DeviceId.shortHash("  0123456789abcdef  ")
        assertEquals(h1, h2)
        assertEquals(6, h1.length)
        assertTrue(h1.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(h1, DeviceId.shortHash("fedcba9876543210"))
        assertEquals(DeviceId.UNKNOWN_HASH, DeviceId.shortHash(""))
        assertEquals(DeviceId.UNKNOWN_HASH, DeviceId.shortHash("   "))
    }

    @Test
    fun formatIsDeterministicAndDegradesSafely() {
        val a = DeviceId.format("SM-S908N", "android-id-1", "fallback-seed")
        val b = DeviceId.format("sm s908n", "android-id-1")
        assertEquals(a, b)
        assertTrue(a.startsWith("sm-s908n-"))
        assertNotEquals(a, DeviceId.format("SM-S908N", "android-id-2"))
        // ANDROID_ID 为空时回落 Build 指纹种子，而不是同一机型全部撞车
        val fallback = DeviceId.format("SM-S908N", "", "brand/device/fingerprint")
        assertEquals(fallback, DeviceId.format("SM-S908N", "   ", "brand/device/fingerprint"))
        assertNotEquals(a, fallback)
        // 两者皆空时安全降级为固定占位摘要
        assertEquals("sm-s908n-${DeviceId.UNKNOWN_HASH}", DeviceId.format("SM-S908N", "", ""))
    }
}
