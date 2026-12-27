package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.stripManagedTopLevelKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * S-03：自定义 YAML 托管顶层键剥离扩容。
 *
 * listeners / external-ui* / tunnels / authentication / lan-* / profile 等
 * 由轻羽运行时统一管理的键必须被剥掉并写进 DiagLog；
 * external-controller-cors / hosts / proxies / dns / rules 等用户配置必须保留。
 */
class MihomoEngineStripTest {

    @Before
    fun clearDiagLog() {
        DiagLog.clear()
    }

    @Test
    fun stripsExpandedManagedKeysAndKeepsUserConfig() {
        val yaml = """
            listeners:
              - name: inbound-1
                type: mixed
                port: 1080
            external-doh-server: /dns-query
            external-ui: ./ui
            external-ui-url: https://example.com/ui.zip
            external-ui-name: dashboard
            tunnels:
            - tcp,127.0.0.1:6553,1.1.1.1:53,DIRECT
            authentication:
            - user:pass
            skip-auth-prefixes:
              - 127.0.0.1/32
            lan-allowed-ips:
              - 0.0.0.0/0
            lan-disallowed-ips: [192.168.0.0/16]
            interface-name: wlan0
            routing-mark: 6666
            experimental:
              quic-go-disable-gso: true
            profile:
              store-selected: true
            external-controller-cors:
              allow-origins: []
              allow-private-network: false
            hosts:
              example.com: 1.2.3.4
            proxies:
              - name: HK 01
                type: ss
                server: a.example.com
                port: 443
            dns:
              enable: true
              profile: nested-value-must-stay
              nameserver:
                - 223.5.5.5
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val stripped = stripManagedTopLevelKeys(yaml)

        val managed = listOf(
            "listeners", "external-doh-server", "external-ui", "external-ui-url", "external-ui-name",
            "tunnels", "authentication", "skip-auth-prefixes", "lan-allowed-ips", "lan-disallowed-ips",
            "interface-name", "routing-mark", "experimental", "profile",
        )
        for (key in managed) {
            assertFalse("顶层键 $key 应被剥离", Regex("(?m)^$key:").containsMatchIn(stripped))
        }
        // 被剥段落的值也不能残留（顶格列表项 / 缩进块）
        assertFalse(stripped.contains("inbound-1"))
        assertFalse(stripped.contains("user:pass"))
        assertFalse(stripped.contains("store-selected"))
        assertFalse(stripped.contains("wlan0"))

        // 用户配置保留，external-controller-cors 不被误剥，嵌套同名键不受影响
        assertTrue(stripped.contains("external-controller-cors:"))
        assertTrue(stripped.contains("allow-private-network: false"))
        assertTrue(stripped.contains("hosts:"))
        assertTrue(stripped.contains("proxies:"))
        assertTrue(stripped.contains("HK 01"))
        assertTrue(stripped.contains("dns:"))
        assertTrue(stripped.contains("profile: nested-value-must-stay"))
        assertTrue(stripped.contains("rules:"))
        assertTrue(stripped.contains("MATCH,DIRECT"))
    }

    @Test
    fun strippedKeysAreWrittenToDiagLog() {
        val yaml = """
            listeners:
              - name: inbound-1
                type: mixed
            profile:
              store-selected: true
            profile:
              store-fake-ip: true
            external-controller-cors:
              allow-origins: []
            proxies: []
        """.trimIndent()

        stripManagedTopLevelKeys(yaml)

        val log = DiagLog.lines.value.joinToString("\n")
        assertTrue(log.contains("托管顶层键已剥离"))
        assertTrue(log.contains("listeners"))
        assertTrue(log.contains("profile"))
        // 重复出现的键只记一次
        assertEquals(1, Regex("profile").findAll(log).count())
        // 没被剥的键不进日志
        assertFalse(log.contains("external-controller-cors"))
    }

    @Test
    fun stripsOriginalManagedKeysAndExtraManaged() {
        val yaml = """
            tun:
              enable: true
            external-controller: 0.0.0.0:9090
            secret: user-secret
            mixed-port: 7890
            allow-lan: true
            sniffer:
              enable: true
            geox-url:
              mmdb: https://example.com/geo.mmdb
            global-client-fingerprint: chrome
            proxies: []
        """.trimIndent()

        val withoutExtra = stripManagedTopLevelKeys(yaml)
        assertFalse(Regex("(?m)^tun:").containsMatchIn(withoutExtra))
        assertFalse(withoutExtra.contains("user-secret"))
        assertFalse(Regex("(?m)^sniffer:").containsMatchIn(withoutExtra))
        // extraManaged 没传时，这两个键按用户配置保留
        assertTrue(withoutExtra.contains("geox-url:"))
        assertTrue(withoutExtra.contains("global-client-fingerprint: chrome"))

        val withExtra = stripManagedTopLevelKeys(yaml, setOf("geox-url", "global-client-fingerprint"))
        assertFalse(withExtra.contains("geox-url:"))
        assertFalse(withExtra.contains("global-client-fingerprint"))
        assertTrue(withExtra.contains("proxies: []"))
    }

    @Test
    fun stripsQuotedTopLevelKey() {
        val yaml = """
            "profile":
              store-selected: true
            proxies: []
        """.trimIndent()

        val stripped = stripManagedTopLevelKeys(yaml)

        assertFalse(stripped.contains("store-selected"))
        assertTrue(stripped.contains("proxies: []"))
    }

    @Test
    fun yamlWithoutManagedKeysIsUnchangedAndLogsNothing() {
        val yaml = """
            external-controller-cors:
              allow-origins: []
            proxies:
              - name: HK 01
                type: ss
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        assertEquals(yaml, stripManagedTopLevelKeys(yaml))
        assertTrue(DiagLog.lines.value.isEmpty())
    }
}
