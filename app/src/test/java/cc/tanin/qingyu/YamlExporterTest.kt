package cc.tanin.qingyu

import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.RunMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlExporterTest {

    @Test
    fun defaultStateExportsCoreSections() {
        val yaml = YamlExporter.buildYaml(AppState())
        assertTrue(yaml.contains("proxies:"))
        assertTrue(yaml.contains("proxy-groups:"))
        assertTrue(yaml.contains("rule-providers:"))
        assertTrue(yaml.contains("rules:"))
        assertTrue(yaml.contains("MATCH,"))
        assertTrue(yaml.contains("type: hysteria2"))
        assertTrue(yaml.contains("dns-hijack"))
        assertTrue(yaml.contains("运行模式: 免 Root (VpnService)"))
    }

    @Test
    fun rootModeHeader() {
        val yaml = YamlExporter.buildYaml(AppState(runMode = RunMode.ROOT))
        assertTrue(yaml.contains("运行模式: Root (TPROXY / MITM 预留)"))
    }

    @Test
    fun hostsIncludeIpEntriesAndLoonOnlyComments() {
        val yaml = YamlExporter.buildYaml(AppState())
        assertTrue(yaml.contains("hosts:"))
        assertTrue(yaml.contains("'hk-node.example.com': 192.0.2.10"))
        assertTrue(yaml.contains("# Loon-only Host Map"))
    }

    @Test
    fun hysteria2AdvancedFieldsAreExported() {
        val state = AppState()
        val node = state.nodes.first { it.id == "sg1" }.copy(
            mport = "20000-20050",
            hopInterval = "30",
            alpn = "h3",
            pinSHA256 = "abcdef",
        )
        val yaml = YamlExporter.buildYaml(
            state.copy(nodes = state.nodes.map { if (it.id == "sg1") node else it })
        )
        assertTrue(yaml.contains("ports: \"20000-20050\""))
        assertTrue(yaml.contains("hop-interval: 30"))
        assertTrue(yaml.contains("fingerprint: \"abcdef\""))

        val simple = YamlExporter.buildYaml(AppState())
        assertFalse(simple.contains("ports: \"20000-20050\""))
    }

    // ---- v0.3.0：全局 TLS 指纹（global-client-fingerprint）与节点级 client-fingerprint ----

    @Test
    fun globalFingerprintDefaultIsOmittedAndCustomIsEmitted() {
        val def = YamlExporter.buildYaml(AppState())
        assertFalse(def.contains("global-client-fingerprint"))

        val state = AppState()
        val yaml = YamlExporter.buildYaml(state.copy(general = state.general.copy(globalFingerprint = "firefox")))
        assertTrue(yaml.contains("global-client-fingerprint: firefox"))
        // 未知 / 非法值不写入
        assertEquals("", YamlExporter.globalFingerprintValue("not-a-fp"))
        assertEquals("ios", YamlExporter.globalFingerprintValue("ios"))
    }

    @Test
    fun nodeTlsProfileMapsToClientFingerprint() {
        val state = AppState()
        val node = state.nodes.first { it.id == "hk1" }.copy(tlsProfile = "safari-ios18")
        val yaml = YamlExporter.buildYaml(
            state.copy(nodes = state.nodes.map { if (it.id == "hk1") node else it })
        )
        // hk1 是 AnyTLS —— S-02 起 anytls 也进 client-fingerprint 导出范围
        assertEquals("safari", YamlExporter.nodeFingerprintValue("safari-ios18"))
        assertEquals("chrome", YamlExporter.nodeFingerprintValue("chrome147"))
        assertEquals("", YamlExporter.nodeFingerprintValue("default"))
        assertEquals("firefox", YamlExporter.nodeFingerprintValue("global", "firefox"))
        assertEquals("chrome", YamlExporter.nodeFingerprintValue("global", "default"))

        // Trojan 节点设置 tlsProfile=chrome147 → 导出 client-fingerprint: chrome
        val jp2 = state.nodes.first { it.id == "jp2" }.copy(tlsProfile = "chrome147")
        val yaml2 = YamlExporter.buildYaml(
            state.copy(nodes = state.nodes.map { if (it.id == "jp2") jp2 else it })
        )
        assertTrue(yaml2.contains("client-fingerprint: chrome"))
        // AnyTLS（hk1）tlsProfile=safari-ios18 → client-fingerprint: safari（S-02）
        assertTrue(yaml.contains("client-fingerprint: safari"))
    }

    // ---- S-02：servername/sni 分协议、ipMode 派生 ipv6、DNS fallback/fake-ip-filter、CORS ----

    @Test
    fun vmessAndVlessUseServernameOthersUseSni() {
        val state = AppState()
        fun linesOf(id: String) = YamlExporter.proxyEntryLines(
            state.nodes.first { it.id == id }.copy(sni = "sni.example.com")
        )
        // VLESS（sg2）/ VMess（sub_us）→ servername:，且不写 sni:
        listOf("sg2", "sub_us").forEach { id ->
            val lines = linesOf(id)
            assertTrue("$id 应导出 servername", lines.any { it.trim() == "servername: \"sni.example.com\"" })
            assertFalse("$id 不应导出 sni", lines.any { it.trim().startsWith("sni:") })
        }
        // Trojan（jp2）/ Hysteria2（sg1）/ AnyTLS（hk1）→ sni:，且不写 servername:
        listOf("jp2", "sg1", "hk1").forEach { id ->
            val lines = linesOf(id)
            assertTrue("$id 应导出 sni", lines.any { it.trim() == "sni: \"sni.example.com\"" })
            assertFalse("$id 不应导出 servername", lines.any { it.trim().startsWith("servername:") })
        }
    }

    @Test
    fun ipv6DerivedFromIpModeOnly() {
        fun ipv6Lines(yaml: String) = yaml.lines().map { it.trim() }.filter { it.startsWith("ipv6:") }
        // 默认 ipMode=dual → 顶层与 dns 下都是 ipv6: true
        assertEquals(listOf("ipv6: true", "ipv6: true"), ipv6Lines(YamlExporter.buildYaml(AppState())))
        val state = AppState()
        // v4-only → 两处都关，即使旧 options["ipv6"]=true 也不得覆盖 ipMode
        val v4 = YamlExporter.buildYaml(
            state.copy(
                general = state.general.copy(ipMode = "v4-only"),
                options = state.options + ("ipv6" to true),
            )
        )
        assertEquals(listOf("ipv6: false", "ipv6: false"), ipv6Lines(v4))
        // 其余 ipMode 都开
        listOf("dual", "prefer-v4", "prefer-v6", "v6-only").forEach { mode ->
            val yaml = YamlExporter.buildYaml(state.copy(general = state.general.copy(ipMode = mode)))
            assertEquals("$mode 应开 ipv6", listOf("ipv6: true", "ipv6: true"), ipv6Lines(yaml))
        }
    }

    @Test
    fun dnsFallbackSwitchEmitsRealFallbackBlock() {
        val state = AppState()
        val on = YamlExporter.buildYaml(state.copy(dns = state.dns.copy(fallback = true)))
        assertTrue(on.contains("\n  default-nameserver:\n    - 223.5.5.5\n    - 119.29.29.29"))
        assertTrue(on.contains("\n  proxy-server-nameserver:"))
        assertTrue(on.contains("\n  fallback:\n    - \"https://1.1.1.1/dns-query\""))
        assertTrue(on.contains("\n  fallback-filter:\n    geoip: true\n    geoip-code: CN"))

        val off = YamlExporter.buildYaml(state.copy(dns = state.dns.copy(fallback = false)))
        assertFalse(off.contains("fallback-filter:"))
        assertFalse(off.contains("\n  fallback:"))
        assertFalse(off.contains("default-nameserver:"))
    }

    @Test
    fun fakeIpFilterAlwaysContainsDefaultsMergedWithUserItems() {
        val state = AppState()
        // 用户项（含与默认重复的 +.local）+ 默认清单合并去重
        val yaml = YamlExporter.buildYaml(
            state.copy(dns = state.dns.copy(realIp = "example.org, +.local"))
        )
        assertTrue(yaml.contains("  fake-ip-filter:"))
        listOf(
            "example.org", "+.apple.com", "+.icloud.com", "*.lan", "+.local",
            "+.msftconnecttest.com", "+.msftncsi.com", "connectivitycheck.gstatic.com",
            "captive.apple.com", "time.*.com", "ntp.*.com", "pool.ntp.org",
            "+.stun.*.*", "localhost.ptlogin2.qq.com", "+.pub.3gppnetwork.org",
            "+.push.apple.com", "Mijia Cloud",
        ).forEach { item ->
            assertTrue("fake-ip-filter 应含 $item", yaml.contains("    - '$item'"))
        }
        // 去重：+.local 只出现一次（用户项在前）
        assertEquals(1, yaml.lines().count { it.trim() == "- '+.local'" })
        // realIp 为空时仍恒输出默认清单
        val empty = YamlExporter.buildYaml(state.copy(dns = state.dns.copy(realIp = "")))
        assertTrue(empty.contains("  fake-ip-filter:"))
        assertTrue(empty.contains("    - '+.local'"))
        assertTrue(empty.contains("    - 'captive.apple.com'"))
    }

    @Test
    fun externalControllerCorsIsLockedDown() {
        val yaml = YamlExporter.buildYaml(AppState())
        assertTrue(yaml.contains("\nexternal-controller-cors:\n  allow-origins: []\n  allow-private-network: false"))
    }

    @Test
    fun proxyEntryLinesIsReusableForUniversalParser() {
        val state = AppState()
        val node = state.nodes.first { it.id == "jp2" }
        val lines = YamlExporter.proxyEntryLines(node)
        assertTrue(lines.first().startsWith("  - name:"))
        assertTrue(lines.any { it.trim() == "type: trojan" })
        assertTrue(lines.any { it.trim() == "server: \"jp2.example.com\"" })
    }
}
