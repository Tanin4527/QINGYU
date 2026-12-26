package cc.tanin.qingyu

import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.RunMode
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
}
