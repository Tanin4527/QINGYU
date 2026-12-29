package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoApiClient
import cc.tanin.qingyu.core.engine.MihomoConfigsPorts
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.controllerFingerprintMatches
import cc.tanin.qingyu.core.engine.injectTailscaleProxyYaml
import cc.tanin.qingyu.core.engine.isControllerPortFree
import cc.tanin.qingyu.core.engine.lanAuthenticationYamlLines
import cc.tanin.qingyu.core.engine.pickControllerPort
import cc.tanin.qingyu.core.engine.runtimePorts
import cc.tanin.qingyu.core.engine.stripManagedTopLevelKeys
import cc.tanin.qingyu.core.model.GeneralConfig
import cc.tanin.qingyu.core.model.TailscaleConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files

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

    @After
    fun restoreApiPort() {
        // CTRL-56：pickControllerPort 会改进程级 API_PORT，测后恢复默认，避免用例间串扰
        MihomoRuntime.setApiPort(MihomoRuntime.DEFAULT_API_PORT)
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
            "interface-name", "routing-mark", "experimental",
        )
        for (key in managed) {
            assertFalse("顶层键 $key 应被剥离", Regex("(?m)^$key:").containsMatchIn(stripped))
        }
        // 被剥段落的值也不能残留（顶格列表项 / 缩进块）
        assertFalse(stripped.contains("inbound-1"))
        assertFalse(stripped.contains("user:pass"))
        // CFG-27：profile 合法键 store-selected 保留
        assertTrue(stripped.contains("profile:"))
        assertTrue(stripped.contains("store-selected: true"))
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
              tracing: true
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
        // 重复出现的键只记一次（剥离清单里 listeners、profile 各一次）
        assertTrue(log.contains("listeners、profile"))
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

        // CFG-27：profile 合法键 store-selected 保留
        assertTrue(stripped.contains("profile:"))
        assertTrue(stripped.contains("store-selected: true"))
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

    // ------------------------------------------------------------ CFG-27 端口

    @Test
    fun runtimePortsUseCustomHttpAndSocksPorts() {
        val ports = runtimePorts(7222, 7221)
        assertEquals(listOf("port: 7222", "socks-port: 7221"), ports.yamlLines)
        assertEquals(7222, ports.httpPort)
    }

    @Test
    fun runtimePortsSameOrSingleValidUsesMixedPort() {
        assertEquals(listOf("mixed-port: 7890"), runtimePorts(7890, 7890).yamlLines)
        assertEquals(listOf("mixed-port: 8080"), runtimePorts(8080, 0).yamlLines)
        assertEquals(listOf("mixed-port: 1080"), runtimePorts(0, 1080).yamlLines)
        assertEquals(1080, runtimePorts(0, 1080).httpPort)
    }

    @Test
    fun runtimePortsInvalidFallsBackToDefault7890() {
        assertEquals(listOf("mixed-port: 7890"), runtimePorts(0, 0).yamlLines)
        assertEquals(listOf("mixed-port: 7890"), runtimePorts(-1, 70000).yamlLines)
        assertEquals(7890, runtimePorts(0, 0).httpPort)
    }

    // ------------------------------------------------------------ CFG-27 Tailscale 流式 proxies

    @Test
    fun tailscaleInjectionPreservesFlowProxies() {
        val yaml = """
            proxies: [{name: HK 01, type: ss, server: a.example.com, port: 443}, {name: "JP, 02", type: vmess, server: b.example.com, port: 443}]
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val (out, injected, _) = injectTailscaleProxyYaml(yaml, TailscaleConfig(enabled = true))
        assertTrue(injected)
        assertTrue(out.contains("qingyu-tailscale"))
        assertTrue(out.contains("type: tailscale"))
        assertTrue("流式节点 HK 01 不得丢失", out.contains("{name: HK 01, type: ss, server: a.example.com, port: 443}"))
        assertTrue("含逗号引号名节点不得丢失/拆碎", out.contains("{name: \"JP, 02\", type: vmess, server: b.example.com, port: 443}"))
        assertTrue(out.contains("MATCH,DIRECT"))
        assertFalse(Regex("(?m)^proxies: \\[ ").containsMatchIn(out))
    }

    @Test
    fun tailscaleInjectionPreservesMultilineFlowProxies() {
        val yaml = """
            proxies: [
              {name: HK 01, type: ss, server: a.example.com, port: 443},
              {name: US 01, type: trojan, server: c.example.com, port: 443}
            ]
            proxy-groups:
              - name: 策略
                type: select
                proxies: [HK 01, US 01]
        """.trimIndent()
        val (out, injected, _) = injectTailscaleProxyYaml(yaml, TailscaleConfig(enabled = true))
        assertTrue(injected)
        assertTrue(out.contains("{name: HK 01, type: ss, server: a.example.com, port: 443}"))
        assertTrue(out.contains("{name: US 01, type: trojan, server: c.example.com, port: 443}"))
        assertTrue(out.contains("proxy-groups:"))
        assertTrue(out.contains("proxies: [HK 01, US 01]"))
    }

    @Test
    fun tailscaleInjectionEmptyFlowAndBlockAndExisting() {
        val empty = injectTailscaleProxyYaml("proxies: []\nrules:\n  - MATCH,DIRECT\n", TailscaleConfig(enabled = true))
        assertTrue(empty.second)
        assertTrue(empty.first.contains("qingyu-tailscale"))
        assertTrue(empty.first.contains("MATCH,DIRECT"))

        val block = injectTailscaleProxyYaml(
            "proxies:\n  - name: HK 01\n    type: ss\n",
            TailscaleConfig(enabled = true),
        )
        assertTrue(block.second)
        assertTrue(block.first.contains("HK 01"))
        assertTrue(block.first.contains("qingyu-tailscale"))

        val existingFlow = injectTailscaleProxyYaml(
            "proxies: [{name: qingyu-tailscale, type: tailscale}]\n",
            TailscaleConfig(enabled = true),
        )
        assertFalse("流式已有同名出站不得重复注入", existingFlow.second)
    }

    // ------------------------------------------------------------ CFG-27 profile 策略

    @Test
    fun profileKeepsOnlyStoreSelectedAndStoreFakeIp() {
        val yaml = """
            profile:
              store-selected: true
              store-fake-ip: false
              tracing: true
            proxies: []
        """.trimIndent()
        val stripped = stripManagedTopLevelKeys(yaml)
        assertTrue(stripped.contains("profile:"))
        assertTrue(stripped.contains("store-selected: true"))
        assertTrue(stripped.contains("store-fake-ip: false"))
        assertFalse(stripped.contains("tracing"))
        assertTrue(DiagLog.lines.value.joinToString("\n").contains("profile"))
    }

    @Test
    fun profileFlowStyleKeepsAllowedKeysOnly() {
        val stripped = stripManagedTopLevelKeys("profile: {store-selected: true, tracing: true}\nproxies: []\n")
        assertTrue(stripped.contains("store-selected: true"))
        assertFalse(stripped.contains("tracing"))
        assertTrue(stripped.contains("proxies: []"))
    }

    // ------------------------------------------------------------ SEC-42 局域网共享鉴权

    @Test
    fun lanAuthEnabledOutputsAuthentication() {
        val lines = lanAuthenticationYamlLines(
            GeneralConfig(
                allowWifiAccess = true,
                wifiAuthEnabled = true,
                wifiAuthUser = "qingyu",
                wifiAuthPass = "example-pass",
            ),
        )
        // SEC-44：authentication 同步注入 skip-auth-prefixes 放行回环，避免本机 SmartHttp / Root 守护吃 407
        assertEquals(
            listOf(
                "authentication: [\"qingyu:example-pass\"]",
                "skip-auth-prefixes: [\"127.0.0.1/8\", \"::1/128\"]",
            ),
            lines,
        )
        // 密码含引号 / 反斜杠时走 yamlStr 转义，不破坏 YAML 结构
        val escaped = lanAuthenticationYamlLines(
            GeneralConfig(
                allowWifiAccess = true,
                wifiAuthEnabled = true,
                wifiAuthUser = "qingyu",
                wifiAuthPass = "a\"b\\c",
            ),
        )
        assertEquals(
            listOf(
                "authentication: [\"qingyu:a\\\"b\\\\c\"]",
                "skip-auth-prefixes: [\"127.0.0.1/8\", \"::1/128\"]",
            ),
            escaped,
        )
    }

    @Test
    fun lanAuthDisabledOrIncompleteOutputsNothing() {
        // 未开启鉴权：不输出（保持原有无鉴权行为）
        assertTrue(
            lanAuthenticationYamlLines(
                GeneralConfig(allowWifiAccess = true, wifiAuthEnabled = false, wifiAuthPass = "example-pass"),
            ).isEmpty(),
        )
        // 密码为空 / 账号为空白：不完整，不输出
        assertTrue(
            lanAuthenticationYamlLines(
                GeneralConfig(allowWifiAccess = true, wifiAuthEnabled = true, wifiAuthUser = "qingyu", wifiAuthPass = ""),
            ).isEmpty(),
        )
        assertTrue(
            lanAuthenticationYamlLines(
                GeneralConfig(allowWifiAccess = true, wifiAuthEnabled = true, wifiAuthUser = "  ", wifiAuthPass = "example-pass"),
            ).isEmpty(),
        )
        // 未开启局域网共享：即使鉴权齐备也不输出
        assertTrue(
            lanAuthenticationYamlLines(
                GeneralConfig(allowWifiAccess = false, wifiAuthEnabled = true, wifiAuthPass = "example-pass"),
            ).isEmpty(),
        )
        // 旧存档兼容：新字段默认值即未开启鉴权、账号 qingyu、密码空
        val legacy = GeneralConfig()
        assertFalse(legacy.wifiAuthEnabled)
        assertEquals("qingyu", legacy.wifiAuthUser)
        assertEquals("", legacy.wifiAuthPass)
    }

    @Test
    fun lanAuthUserWithColonIsRejectedWithoutLoggingPassword() {
        // SEC-44：冒号是 user:pass 分隔符，账号 trim 后含冒号时拒绝注入，警告日志不含密码
        val lines = lanAuthenticationYamlLines(
            GeneralConfig(
                allowWifiAccess = true,
                wifiAuthEnabled = true,
                wifiAuthUser = " qing:yu ",
                wifiAuthPass = "example-pass",
            ),
        )
        assertTrue(lines.isEmpty())
        val log = DiagLog.lines.value.joinToString("\n")
        assertTrue(log.contains("账号含冒号"))
        assertFalse(log.contains("example-pass"))
    }

    @Test
    fun profileWithoutAllowedKeysIsStripped() {
        val stripped = stripManagedTopLevelKeys("profile:\n  tracing: true\nproxies: []\n")
        assertFalse(Regex("(?m)^profile:").containsMatchIn(stripped))
        assertFalse(stripped.contains("tracing"))
    }

    // ------------------------------------------------------------ CTRL-56 控制器端口冲突自动切换

    @Test
    fun apiPortDefaultsTo9090AndSetterUpdatesIt() {
        assertEquals(9090, MihomoRuntime.DEFAULT_API_PORT)
        MihomoRuntime.setApiPort(19090)
        assertEquals(19090, MihomoRuntime.API_PORT)
    }

    @Test
    fun pickControllerPortUsesPreferredWhenFreeAndPersistsIt() {
        val dir = Files.createTempDirectory("qingyu-ctrl56").toFile()
        val portFile = File(dir, "api.port")
        val chosen = pickControllerPort(
            preferred = 9090,
            portFile = portFile,
            isPortFree = { true },
            allocateFreePort = { error("首选端口空闲时不应分配新端口") },
        )
        assertEquals(9090, chosen)
        assertEquals(9090, MihomoRuntime.API_PORT)
        assertEquals("9090", portFile.readText())
        assertTrue(DiagLog.lines.value.joinToString("\n").contains("控制器端口选定 127.0.0.1:9090"))
    }

    @Test
    fun pickControllerPortSwitchesToFreePortWhenPreferredOccupied() {
        val dir = Files.createTempDirectory("qingyu-ctrl56").toFile()
        val portFile = File(dir, "mihomo/api.port")
        val chosen = pickControllerPort(
            preferred = 9090,
            portFile = portFile,
            reservedPorts = setOf(7890),
            isPortFree = { false },
            allocateFreePort = { 18080 },
        )
        assertEquals(18080, chosen)
        assertEquals(18080, MihomoRuntime.API_PORT)
        // 落盘到 filesDir/mihomo/api.port（父目录不存在时自动创建）
        assertEquals("18080", portFile.readText())
        val log = DiagLog.lines.value.joinToString("\n")
        assertTrue(log.contains("已被占用"))
        assertTrue(log.contains("自动切换到空闲端口 127.0.0.1:18080"))
    }

    @Test
    fun pickControllerPortSkipsReservedAndPreferredAllocations() {
        val candidates = ArrayDeque(listOf(7890, 9090, 18081))
        val chosen = pickControllerPort(
            preferred = 9090,
            reservedPorts = setOf(7890),
            isPortFree = { false },
            allocateFreePort = { candidates.removeFirst() },
        )
        assertEquals(18081, chosen)
    }

    @Test
    fun pickControllerPortAllocatesWhenPreferredCollidesWithProxyPort() {
        // 用户把代理端口设成 9090：即使 9090 当前空闲，控制器也不能和自家代理抢同一端口
        val chosen = pickControllerPort(
            preferred = 9090,
            reservedPorts = setOf(9090),
            isPortFree = { true },
            allocateFreePort = { 18082 },
        )
        assertEquals(18082, chosen)
    }

    @Test
    fun pickControllerPortReusesOwnPortOnReconnect() {
        // 重连时首选端口正被自家旧内核占用：复用同一端口，不探测空闲、不分配新端口
        val chosen = pickControllerPort(
            preferred = 18083,
            assumePreferredOurs = true,
            isPortFree = { error("复用自家端口时不应探测空闲") },
            allocateFreePort = { error("复用自家端口时不应分配新端口") },
        )
        assertEquals(18083, chosen)
        assertEquals(18083, MihomoRuntime.API_PORT)
    }

    @Test
    fun pickControllerPortFallsBackToPreferredWhenAllocationFails() {
        val chosen = pickControllerPort(
            preferred = 9090,
            isPortFree = { false },
            allocateFreePort = { error("example allocation failure") },
        )
        assertEquals(9090, chosen)
        assertTrue(DiagLog.lines.value.joinToString("\n").contains("回落首选端口"))
    }

    @Test
    fun pickControllerPortWithRealSocketsAvoidsOccupiedPort() {
        ServerSocket().use { occupied ->
            occupied.reuseAddress = false
            occupied.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            val occupiedPort = occupied.localPort
            assertFalse(isControllerPortFree(occupiedPort))
            val dir = Files.createTempDirectory("qingyu-ctrl56").toFile()
            val portFile = File(dir, "api.port")
            val chosen = pickControllerPort(preferred = occupiedPort, portFile = portFile)
            assertNotEquals(occupiedPort, chosen)
            assertTrue(chosen in 1..65535)
            assertEquals(chosen.toString(), portFile.readText())
            assertTrue(isControllerPortFree(chosen))
        }
    }

    // ------------------------------------------------------------ CTRL-56 /configs 端口指纹

    @Test
    fun parseConfigsPortsReadsPortSocksPortAndMixedPort() {
        val client = MihomoApiClient("http://127.0.0.1:9090") { "example-secret" }
        assertEquals(
            MihomoConfigsPorts(port = 0, socksPort = 0, mixedPort = 7890),
            client.parseConfigsPorts("""{"port":0,"socks-port":0,"mixed-port":7890,"mode":"rule"}"""),
        )
        assertEquals(
            MihomoConfigsPorts(port = 7222, socksPort = 7221, mixedPort = 0),
            client.parseConfigsPorts("""{"port":7222,"socks-port":7221,"mixed-port":0}"""),
        )
        // 缺失 / 非法字段按 0 处理，不抛异常
        assertEquals(MihomoConfigsPorts(), client.parseConfigsPorts("""{"mode":"rule"}"""))
        assertEquals(MihomoConfigsPorts(), client.parseConfigsPorts("not json"))
        assertEquals(
            MihomoConfigsPorts(port = 0, socksPort = 0, mixedPort = 7890),
            client.parseConfigsPorts("""{"port":"7890","mixed-port":7890}"""),
        )
    }

    @Test
    fun fingerprintMatchesMixedAndSplitExpectations() {
        val mixed = runtimePorts(7890, 7890)
        assertEquals(7890, mixed.socksPort)
        assertTrue(controllerFingerprintMatches(MihomoConfigsPorts(mixedPort = 7890), mixed))
        // 对方实例（如 Box for Root）mixed-port 不同：不匹配，绝不误判就绪
        assertFalse(controllerFingerprintMatches(MihomoConfigsPorts(mixedPort = 1080), mixed))
        assertFalse(controllerFingerprintMatches(MihomoConfigsPorts(port = 7890, socksPort = 7891), mixed))
        assertFalse(controllerFingerprintMatches(MihomoConfigsPorts(), mixed))

        val split = runtimePorts(7222, 7221)
        assertEquals(7221, split.socksPort)
        assertTrue(controllerFingerprintMatches(MihomoConfigsPorts(port = 7222, socksPort = 7221), split))
        assertFalse(controllerFingerprintMatches(MihomoConfigsPorts(port = 7222, socksPort = 7222), split))
        assertFalse(controllerFingerprintMatches(MihomoConfigsPorts(mixedPort = 7222), split))
    }
}
