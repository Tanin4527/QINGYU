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
        // hk1 是 AnyTLS —— 不在 vmess/vless/trojan/hysteria2 的 client-fingerprint 导出范围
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
        assertFalse(yaml.contains("client-fingerprint: safari"))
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
