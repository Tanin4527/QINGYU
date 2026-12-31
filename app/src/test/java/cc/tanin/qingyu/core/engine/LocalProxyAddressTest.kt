package cc.tanin.qingyu.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalProxyAddressTest {
    @Test
    fun defaultSplitPortsMatchEngineRuntimePorts() {
        val snap = localProxySnapshot(
            wifiHttpPort = 7222,
            wifiSocks5Port = 7221,
            allowLan = false,
            lanIpv4 = "192.168.1.8",
            connected = false,
            runtimeMixedPort = 7890,
        )
        assertTrue(snap.split)
        assertEquals(listOf("127.0.0.1:7222", "127.0.0.1:7221"), snap.addresses.map { it.text })
        assertEquals("127.0.0.1:7222\n127.0.0.1:7221", snap.copyText)
    }

    @Test
    fun samePortsUseSingleMixedAddress() {
        val snap = localProxySnapshot(7890, 7890, false, null, false, 7890)
        assertFalse(snap.split)
        assertEquals("127.0.0.1:7890", snap.primary.text)
        assertEquals("mixed", snap.primary.kind)
    }

    @Test
    fun invalidPortsFallBackToDefaultMixed() {
        val snap = localProxySnapshot(0, -1, false, null, false, 1234)
        assertEquals("127.0.0.1:${MihomoRuntime.DEFAULT_MIXED_PORT}", snap.primary.text)
    }

    @Test
    fun connectedUsesRuntimeMixedPortWrittenByEngine() {
        val snap = localProxySnapshot(7222, 7222, false, null, true, 18080)
        assertEquals("127.0.0.1:18080", snap.primary.text)
    }

    @Test
    fun disconnectedIgnoresStaleDefaultRuntimePort() {
        val snap = localProxySnapshot(7222, 7222, false, null, false, 7890)
        assertEquals("127.0.0.1:7222", snap.primary.text)
    }

    @Test
    fun allowLanAddsLanAddressOnlyWhenLanIpKnown() {
        val on = localProxySnapshot(7890, 7890, true, "192.168.1.8", true, 7890)
        assertEquals(listOf("127.0.0.1:7890", "192.168.1.8:7890"), on.addresses.map { it.text })
        val missing = localProxySnapshot(7890, 7890, true, null, true, 7890)
        assertEquals(listOf("127.0.0.1:7890"), missing.addresses.map { it.text })
        val off = localProxySnapshot(7890, 7890, false, "192.168.1.8", true, 7890)
        assertEquals(listOf("127.0.0.1:7890"), off.addresses.map { it.text })
    }
}
