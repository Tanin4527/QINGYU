package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoApiClient
import cc.tanin.qingyu.core.engine.MihomoConfigsPorts
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.OutboundInterfaceCandidate
import cc.tanin.qingyu.core.engine.OutboundInterfacePlan
import cc.tanin.qingyu.core.engine.isVirtualInterfaceName
import cc.tanin.qingyu.core.engine.planOutboundInterface
import cc.tanin.qingyu.core.engine.shouldRefreshOutboundInterface
import cc.tanin.qingyu.core.engine.controllerFingerprintMatches
import cc.tanin.qingyu.core.engine.injectTailscaleProxyYaml
import cc.tanin.qingyu.core.engine.findOwnMihomoPids
import cc.tanin.qingyu.core.engine.isControllerPortFree
import cc.tanin.qingyu.core.engine.lanAuthenticationYamlLines
import cc.tanin.qingyu.core.engine.matchesOwnMihomoCmdline
import cc.tanin.qingyu.core.engine.reapOwnMihomoProcesses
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
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * S-03：自定义 YAML 托管顶层键剥离扩容。
 *
 * listeners / external-ui* / tunnels / authentication / lan-* / profile 等
 * 由轻羽运行时统一管理的键必须被剥掉并写进 DiagLog；
 * TAKEOVER-70：external-controller-cors 一并纳入托管剥离（运行时回注锁定值），
 * hosts / proxies / dns / rules 等用户配置必须保留。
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
              allow-origins: ['*']
              allow-private-network: true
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
            "interface-name", "routing-mark", "experimental", "external-controller-cors",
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

        // TAKEOVER-70：自定义 YAML 放宽的 CORS 必须整段剥掉（含子键值），运行时再回注锁定值
        assertFalse(stripped.contains("allow-origins"))
        assertFalse(stripped.contains("allow-private-network"))
        // 用户配置保留，嵌套同名键不受影响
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
              allow-origins: ['*']
            proxies: []
        """.trimIndent()

        stripManagedTopLevelKeys(yaml)

        val log = DiagLog.lines.value.joinToString("\n")
        assertTrue(log.contains("托管顶层键已剥离"))
        assertTrue(log.contains("listeners"))
        assertTrue(log.contains("profile"))
        // 重复出现的键只记一次（剥离清单里 listeners、profile 各一次）；
        // TAKEOVER-70：external-controller-cors 已托管剥离，须进日志
        assertTrue(log.contains("listeners、profile、external-controller-cors"))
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
            hosts:
              example.com: 1.2.3.4
            proxies:
              - name: HK 01
                type: ss
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        assertEquals(yaml, stripManagedTopLevelKeys(yaml))
        assertTrue(DiagLog.lines.value.isEmpty())
    }

    @Test
    fun stripsFlowStyleExternalControllerCors() {
        // TAKEOVER-70：流式写法的放宽 CORS 同样剥离，不能绕过托管
        val yaml = """
            external-controller-cors: {allow-origins: ['*'], allow-private-network: true}
            proxies: []
        """.trimIndent()

        val stripped = stripManagedTopLevelKeys(yaml)

        assertEquals("proxies: []", stripped)
        assertTrue(DiagLog.lines.value.any { it.contains("external-controller-cors") })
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
    // ------------------------------------------------------------ PROC-65 残留进程回收

    private val ownDataDir = "/data/user/0/cc.tanin.qingyu/files/mihomo"
    private val ownBundledCmdline =
        "/data/app/~~example/cc.tanin.qingyu-example==/lib/arm64/libmihomo.so" +
            "\u0000-d\u0000$ownDataDir\u0000-f\u0000$ownDataDir/config.yaml\u0000"

    @Test
    fun matchesOwnBundledAndHotCoreCmdline() {
        // 内置内核：nativeLibraryDir 下的 libmihomo.so + 自家工作目录/正式配置
        assertTrue(matchesOwnMihomoCmdline(ownBundledCmdline, ownDataDir))
        assertTrue(matchesOwnMihomoCmdline(ownBundledCmdline.toByteArray(Charsets.UTF_8), ownDataDir))
        // 热更内核：filesDir/mihomo/core/mihomo（basename 为 mihomo）
        val hotCore = "$ownDataDir/core/mihomo -d $ownDataDir -f $ownDataDir/config.yaml"
        assertTrue(matchesOwnMihomoCmdline(hotCore, ownDataDir))
        // -d=/-f= 形式与 dataDir 尾斜杠同样匹配
        val eqForm = "$ownDataDir/core/mihomo\u0000-d=$ownDataDir\u0000-f=$ownDataDir/config.yaml"
        assertTrue(matchesOwnMihomoCmdline(eqForm, "$ownDataDir/"))
    }

    @Test
    fun matchesOwnRejectsThirdPartyAndLookalikes() {
        // Box for Root 等第三方内核：路径不含本包名、工作目录也不是自家的
        val boxForRoot = "/data/adb/box/bin/mihomo\u0000-d\u0000/data/adb/box\u0000-f\u0000/data/adb/box/config.yaml"
        assertFalse(matchesOwnMihomoCmdline(boxForRoot, ownDataDir))
        // 第三方内核即使 -d 指向自家目录，argv0 不含本包名也不匹配（防冒充/误杀）
        val impostor = "/data/adb/box/bin/libmihomo.so -d $ownDataDir -f $ownDataDir/config.yaml"
        assertFalse(matchesOwnMihomoCmdline(impostor, ownDataDir))
        // 自家二进制但工作目录不同（其它实例/其它用户）不匹配
        val otherDir = "/data/app/cc.tanin.qingyu-x/lib/arm64/libmihomo.so" +
            " -d /data/user/10/cc.tanin.qingyu/files/mihomo" +
            " -f /data/user/10/cc.tanin.qingyu/files/mihomo/config.yaml"
        assertFalse(matchesOwnMihomoCmdline(otherDir, ownDataDir))
        // -t 预检进程用 candidate 配置，绝不匹配（不会误杀正在预检的进程）
        val precheck = "/data/app/cc.tanin.qingyu-x/lib/arm64/libmihomo.so" +
            " -t -d $ownDataDir -f $ownDataDir/config.yaml.candidate"
        assertFalse(matchesOwnMihomoCmdline(precheck, ownDataDir))
        // 仅在参数里提到 libmihomo.so 的 grep 不匹配；空 cmdline 不匹配
        assertFalse(matchesOwnMihomoCmdline("grep\u0000libmihomo.so\u0000-d\u0000$ownDataDir", ownDataDir))
        assertFalse(matchesOwnMihomoCmdline("", ownDataDir))
        assertFalse(matchesOwnMihomoCmdline(ownBundledCmdline, ""))
    }

    private fun fakeProc(procDir: File, pid: Int, cmdline: String?) {
        val dir = File(procDir, pid.toString())
        dir.mkdirs()
        if (cmdline != null) File(dir, "cmdline").writeBytes(cmdline.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun findOwnMihomoPidsScansOnlyOwnProcesses() {
        val procDir = Files.createTempDirectory("qingyu-proc65-proc").toFile()
        fakeProc(procDir, 4101, ownBundledCmdline)
        fakeProc(procDir, 4102, "$ownDataDir/core/mihomo -d $ownDataDir -f $ownDataDir/config.yaml")
        fakeProc(procDir, 4103, "/data/adb/box/bin/mihomo -d /data/adb/box -f /data/adb/box/config.yaml")
        fakeProc(procDir, 4104, "cc.tanin.qingyu")
        fakeProc(procDir, 1, ownBundledCmdline)
        File(procDir, "not-a-pid").mkdirs()
        assertEquals(listOf(4101, 4102), findOwnMihomoPids(procDir, ownDataDir))
    }

    @Test
    fun reapTermsThenKillsRemainingAndCleansRuntimeFiles() {
        val root = Files.createTempDirectory("qingyu-proc65-reap").toFile()
        val procDir = File(root, "proc").apply { mkdirs() }
        val workDir = File(root, "work").apply { mkdirs() }
        fakeProc(procDir, 4201, ownBundledCmdline)
        fakeProc(procDir, 4202, ownBundledCmdline)
        fakeProc(procDir, 4203, "/data/adb/box/bin/mihomo -d /data/adb/box -f /data/adb/box/config.yaml")
        val pidFile = File(workDir, "mihomo.pid").apply { writeText("4202") }
        val apiPortFile = File(workDir, "api.port").apply { writeText("9090") }
        val signals = ArrayList<Triple<List<Int>, Boolean, Boolean>>()
        val result = reapOwnMihomoProcesses(
            dataDir = ownDataDir,
            procDir = procDir,
            pidFile = pidFile,
            apiPortFile = apiPortFile,
            useRoot = true,
            killPids = { pids, force, useRoot ->
                signals.add(Triple(pids, force, useRoot))
                // TERM 只带走 4201，4202 顽固存活到 KILL 才退出；第三方 4203 永不被信号
                val gone = if (force) pids else pids.filter { it == 4201 }
                gone.forEach { File(procDir, it.toString()).deleteRecursively() }
            },
            pollIntervalMs = 1,
            termWaitMs = 5,
            killWaitMs = 5,
        )
        assertEquals(listOf(4201, 4202), result.found)
        assertTrue(result.remaining.isEmpty())
        assertEquals(
            listOf(
                Triple(listOf(4201, 4202), false, true),
                Triple(listOf(4202), true, true),
            ),
            signals,
        )
        assertTrue("第三方内核进程不得被回收", File(procDir, "4203").exists())
        assertFalse("回收干净后清理 mihomo.pid", pidFile.exists())
        assertFalse("回收干净后清理过期 api.port", apiPortFile.exists())
        assertTrue(DiagLog.lines.value.joinToString("\n").contains("PROC-65"))
    }

    @Test
    fun reapIncludesPidFilePidWhenCmdlineUnreadable() {
        // Root 内核在 hidepid 下 cmdline 不可读：靠 PID 文件锁定，目录消失即视为回收
        val root = Files.createTempDirectory("qingyu-proc65-pidfile").toFile()
        val procDir = File(root, "proc").apply { mkdirs() }
        fakeProc(procDir, 4301, null)
        val pidFile = File(root, "mihomo.pid").apply { writeText("4301") }
        val apiPortFile = File(root, "api.port").apply { writeText("18080") }
        val result = reapOwnMihomoProcesses(
            dataDir = ownDataDir,
            procDir = procDir,
            pidFile = pidFile,
            apiPortFile = apiPortFile,
            useRoot = true,
            killPids = { pids, _, _ -> pids.forEach { File(procDir, it.toString()).deleteRecursively() } },
            pollIntervalMs = 1,
            termWaitMs = 5,
            killWaitMs = 5,
        )
        assertEquals(listOf(4301), result.found)
        assertTrue(result.remaining.isEmpty())
        assertFalse(pidFile.exists())
        assertFalse(apiPortFile.exists())
    }

    @Test
    fun reapNeverKillsReusedPidFromStalePidFile() {
        // pid 文件过期且 pid 已被其它进程复用：cmdline 可读且非自家内核，绝不误杀
        val root = Files.createTempDirectory("qingyu-proc65-reuse").toFile()
        val procDir = File(root, "proc").apply { mkdirs() }
        fakeProc(procDir, 4401, "com.example.other\u0000--flag")
        val pidFile = File(root, "mihomo.pid").apply { writeText("4401") }
        val apiPortFile = File(root, "api.port").apply { writeText("9090") }
        var killCalled = false
        val result = reapOwnMihomoProcesses(
            dataDir = ownDataDir,
            procDir = procDir,
            pidFile = pidFile,
            apiPortFile = apiPortFile,
            killPids = { _, _, _ -> killCalled = true },
            pollIntervalMs = 1,
            termWaitMs = 5,
            killWaitMs = 5,
        )
        assertTrue(result.found.isEmpty())
        assertFalse(killCalled)
        assertTrue(File(procDir, "4401").exists())
        // 无自家残留时过期 pid/api.port 被清理
        assertFalse(pidFile.exists())
        assertFalse(apiPortFile.exists())
    }

    @Test
    fun reapEscalatesToRootWhenAppKillCannotReap() {
        // 上次 Root 残留、pid 文件已删：免 Root TERM/KILL 无效后升级 su 回收
        val root = Files.createTempDirectory("qingyu-proc65-escalate").toFile()
        val procDir = File(root, "proc").apply { mkdirs() }
        fakeProc(procDir, 4501, ownBundledCmdline)
        val signals = ArrayList<Triple<List<Int>, Boolean, Boolean>>()
        val result = reapOwnMihomoProcesses(
            dataDir = ownDataDir,
            procDir = procDir,
            useRoot = false,
            killPids = { pids, force, useRoot ->
                signals.add(Triple(pids, force, useRoot))
                if (useRoot) pids.forEach { File(procDir, it.toString()).deleteRecursively() }
            },
            pollIntervalMs = 1,
            termWaitMs = 5,
            killWaitMs = 5,
        )
        assertEquals(listOf(4501), result.found)
        assertTrue(result.remaining.isEmpty())
        assertEquals(
            listOf(
                Triple(listOf(4501), false, false),
                Triple(listOf(4501), true, false),
                Triple(listOf(4501), false, true),
            ),
            signals,
        )
    }

    @Test
    fun reapKeepsPidAndApiPortFilesWhenStillRemaining() {
        // 始终杀不掉：保留 mihomo.pid/api.port 供下次重试，不制造假状态
        val root = Files.createTempDirectory("qingyu-proc65-stuck").toFile()
        val procDir = File(root, "proc").apply { mkdirs() }
        fakeProc(procDir, 4601, ownBundledCmdline)
        val pidFile = File(root, "mihomo.pid").apply { writeText("4601") }
        val apiPortFile = File(root, "api.port").apply { writeText("9090") }
        val result = reapOwnMihomoProcesses(
            dataDir = ownDataDir,
            procDir = procDir,
            pidFile = pidFile,
            apiPortFile = apiPortFile,
            useRoot = true,
            killPids = { _, _, _ -> },
            pollIntervalMs = 1,
            termWaitMs = 5,
            killWaitMs = 5,
        )
        assertEquals(listOf(4601), result.remaining)
        assertTrue(pidFile.exists())
        assertTrue(apiPortFile.exists())
    }

    // ------------------------------------------------------------ TUN-108 出站接口

    @Test
    fun virtualInterfaceNamesAreRecognized() {
        for (name in listOf(
            "tun0", "tun1", "tap0", "tailscale0", "wg0", "ppp0", "lo", "dummy0",
            "Meta", "meta0", "utun3", "vpn0",
        )) {
            assertTrue("$name 应判为虚拟接口", isVirtualInterfaceName(name))
        }
        for (name in listOf("wlan0", "rmnet_data0", "rmnet_ipa0", "eth0", "ccmni1", "wwan0")) {
            assertFalse("$name 不应判为虚拟接口", isVirtualInterfaceName(name))
        }
    }

    @Test
    fun planExcludesTailscaleTunAndLocksPhysicalWifi() {
        // 真机场景：Tailscale tun1 是默认接口，wlan0 是真实物理出站
        val plan = planOutboundInterface(
            listOf(
                OutboundInterfaceCandidate("lo", isLoopback = true),
                OutboundInterfaceCandidate("tun1", isVirtual = true, isPreferredNetwork = true),
                OutboundInterfaceCandidate("tailscale0", isVirtual = true),
                OutboundInterfaceCandidate("wg0"),
                OutboundInterfaceCandidate("wlan0", transportRank = 0, isValidated = true),
                OutboundInterfaceCandidate("rmnet_data0", transportRank = 1),
            ),
        )
        assertEquals("wlan0", plan.physicalInterface)
        assertEquals(listOf("lo", "tailscale0", "tun1", "wg0"), plan.excludedVirtualInterfaces)
        assertFalse(plan.autoDetectInterface)
        assertEquals(listOf("interface-name: \"wlan0\""), plan.topLevelYamlLines())
        assertEquals(
            listOf(
                "  auto-detect-interface: false",
                "  exclude-interface:",
                "    - \"lo\"",
                "    - \"tailscale0\"",
                "    - \"tun1\"",
                "    - \"wg0\"",
            ),
            plan.tunYamlLines(),
        )
    }

    @Test
    fun planPrefersUnderlyingCellularOverIdleWifi() {
        // 默认 VPN 的 underlying 是蜂窝时，即使 wlan0 还在，也必须绑 rmnet
        val plan = planOutboundInterface(
            listOf(
                OutboundInterfaceCandidate("tun1", isVirtual = true),
                OutboundInterfaceCandidate("wlan0", transportRank = 0),
                OutboundInterfaceCandidate(
                    "rmnet_data0",
                    transportRank = 1,
                    isValidated = true,
                    isPreferredNetwork = true,
                ),
            ),
        )
        assertEquals("rmnet_data0", plan.physicalInterface)
        assertEquals(listOf("interface-name: \"rmnet_data0\""), plan.topLevelYamlLines())
    }

    @Test
    fun planFallsBackToAutoDetectWithoutPhysicalInterface() {
        // 只有虚拟接口 / 物理接口已 down / 名称不合法：不写假值，回落 auto-detect
        val plan = planOutboundInterface(
            listOf(
                OutboundInterfaceCandidate("tun1", isVirtual = true),
                OutboundInterfaceCandidate("wlan0", isUp = false),
                OutboundInterfaceCandidate("bad name: injected"),
            ),
        )
        assertEquals(null, plan.physicalInterface)
        assertTrue(plan.autoDetectInterface)
        assertTrue(plan.topLevelYamlLines().isEmpty())
        assertEquals(
            listOf(
                "  auto-detect-interface: true",
                "  exclude-interface:",
                "    - \"tun1\"",
            ),
            plan.tunYamlLines(),
        )
        // 无任何候选时同样安全兜底，且不输出空 exclude-interface
        val empty = planOutboundInterface(emptyList())
        assertEquals(null, empty.physicalInterface)
        assertEquals(listOf("  auto-detect-interface: true"), empty.tunYamlLines())
    }

    @Test
    fun planPicksEthernetAndCellularByPrefixWithoutTransportInfo() {
        // 仅接口枚举（无 ConnectivityManager 信息）时按前缀 wlan > eth > rmnet
        assertEquals(
            "eth0",
            planOutboundInterface(
                listOf(
                    OutboundInterfaceCandidate("rmnet_data0"),
                    OutboundInterfaceCandidate("eth0"),
                    OutboundInterfaceCandidate("tun0"),
                ),
            ).physicalInterface,
        )
        assertEquals(
            "rmnet_data0",
            planOutboundInterface(
                listOf(
                    OutboundInterfaceCandidate("ccmni1"),
                    OutboundInterfaceCandidate("rmnet_data0"),
                ),
            ).physicalInterface,
        )
    }

    @Test
    fun refreshOnlyWhenPhysicalInterfaceActuallyChanges() {
        val wifi = OutboundInterfacePlan("wlan0", listOf("tun1"))
        val cellular = OutboundInterfacePlan("rmnet_data0", listOf("tun1"))
        val none = OutboundInterfacePlan(null, listOf("tun1"))
        // Wi-Fi → 蜂窝：刷新；接口没变：不刷新
        assertTrue(shouldRefreshOutboundInterface(wifi, cellular))
        assertFalse(shouldRefreshOutboundInterface(wifi, wifi))
        // 飞行模式检测不到物理接口：不重启回落 auto-detect
        assertFalse(shouldRefreshOutboundInterface(wifi, none))
        // 启动时未锁定、切网后检测到物理接口：刷新锁定
        assertTrue(shouldRefreshOutboundInterface(none, wifi))
        assertTrue(shouldRefreshOutboundInterface(null, wifi))
    }

    // ------------------------------------------------------------ FD-123 控制器连接生命周期 + /traffic

    @Test
    fun parseTrafficAcceptsNdjsonSseAndStringOrFloatNumbers() {
        val client = MihomoApiClient("http://127.0.0.1:9090") { "example-secret" }
        try {
            val plain = client.parseTraffic("""{"up":111,"down":222}""")
            assertEquals(111L, plain?.upBytesPerSec)
            assertEquals(222L, plain?.downBytesPerSec)
            // SSE 前缀 / 数字字符串 / 浮点都认，负数钳到 0
            val sse = client.parseTraffic("""data: {"up":"300","down":400.9}""")
            assertEquals(300L, sse?.upBytesPerSec)
            assertEquals(400L, sse?.downBytesPerSec)
            assertEquals(0L, client.parseTraffic("""{"up":-5,"down":0}""")?.upBytesPerSec)
            // up/down 都缺失或非数字：不是采样，绝不能当 0/0 推给 UI 掩盖死流
            assertEquals(null, client.parseTraffic("""{"message":"unauthorized"}"""))
            assertEquals(null, client.parseTraffic("""{"up":"fast"}"""))
            assertEquals(null, client.parseTraffic("not json"))
            assertEquals(null, client.parseTraffic(""))
        } finally {
            client.close()
        }
    }

    /** 本机假控制器：按 path 路由，handler 返回是否保持连接（keep-alive 复用）。 */
    private fun fakeController(
        routes: Map<String, (BufferedWriter) -> Boolean>,
    ): Pair<ServerSocket, Int> {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val acceptThread = Thread {
            while (!server.isClosed) {
                val socket: Socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                        val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))
                        while (true) {
                            val requestLine = reader.readLine() ?: break
                            var header = reader.readLine()
                            while (!header.isNullOrEmpty()) header = reader.readLine()
                            val path = requestLine.split(" ").getOrNull(1)?.substringBefore("?").orEmpty()
                            val keepOpen = routes[path]?.invoke(writer) ?: false
                            writer.flush()
                            if (!keepOpen) break
                        }
                    }
                    runCatching { socket.close() }
                }.apply { isDaemon = true }.start()
            }
        }
        acceptThread.isDaemon = true
        acceptThread.start()
        return server to server.localPort
    }

    private fun writeHttpHead(writer: BufferedWriter, contentLength: Int?) {
        writer.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n")
        if (contentLength != null) {
            writer.write("Content-Length: $contentLength\r\nConnection: keep-alive\r\n")
        } else {
            writer.write("Connection: close\r\n")
        }
        writer.write("\r\n")
    }

    private fun awaitTrue(timeoutMs: Long = 3000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(25)
        }
        return condition()
    }

    @Test
    fun closeCancelsTrafficStreamEvictsPoolAndIsIdempotent() {
        val (server, port) = fakeController(
            mapOf(
                "/version" to { writer: BufferedWriter ->
                    val body = """{"version":"v1.19.36"}"""
                    writeHttpHead(writer, body.toByteArray().size)
                    writer.write(body)
                    true
                },
                "/traffic" to { writer: BufferedWriter ->
                    writeHttpHead(writer, null)
                    writer.write("""{"up":111,"down":222}""" + "\n")
                    writer.flush()
                    // 保持流打开，直到客户端 close 取消为止
                    Thread.sleep(5000)
                    false
                },
            ),
        )
        val client = MihomoApiClient("http://127.0.0.1:$port") { "example-secret" }
        try {
            assertEquals("v1.19.36", client.fetchVersion().getOrNull())
            assertTrue("keep-alive 连接应留在池中", awaitTrue { client.pooledConnectionCount() >= 1 })

            val sample = AtomicReference<Pair<Long, Long>?>(null)
            val latch = CountDownLatch(1)
            val call = client.openTrafficStream { snapshot ->
                sample.set(snapshot.upBytesPerSec to snapshot.downBytesPerSec)
                latch.countDown()
            }
            assertTrue("应收到 /traffic 采样", latch.await(3, TimeUnit.SECONDS))
            assertEquals(111L to 222L, sample.get())

            client.close()
            assertTrue(client.isClosed)
            assertTrue("close 必须取消进行中的 /traffic 流", call.isCanceled())
            assertTrue("进行中请求应全部清理", awaitTrue { client.activeCallCount == 0 })
            assertTrue("连接池应被 evictAll 清空", awaitTrue { client.pooledConnectionCount() == 0 })

            client.close() // 幂等，不抛异常
            assertTrue(client.fetchVersion().isFailure)
            assertTrue(client.fetchTrafficOnce().isFailure)
            assertTrue("已关闭客户端开流应直接返回已取消的 Call", client.openTrafficStream {}.isCanceled())
        } finally {
            client.close()
            runCatching { server.close() }
        }
    }

    @Test
    fun fetchTrafficOnceParsesFirstValidLineAndReleasesCall() {
        val (server, port) = fakeController(
            mapOf(
                "/traffic" to { writer: BufferedWriter ->
                    writeHttpHead(writer, null)
                    writer.write("\n")
                    writer.write("""{"up":"300","down":400.9}""" + "\n")
                    writer.flush()
                    Thread.sleep(5000)
                    false
                },
            ),
        )
        val client = MihomoApiClient("http://127.0.0.1:$port") { "example-secret" }
        try {
            val snapshot = client.fetchTrafficOnce().getOrThrow()
            assertEquals(300L, snapshot.upBytesPerSec)
            assertEquals(400L, snapshot.downBytesPerSec)
            assertTrue("读完首行后请求必须释放", awaitTrue { client.activeCallCount == 0 })
        } finally {
            client.close()
            runCatching { server.close() }
        }
    }

    @Test
    fun switchingOrClearingRuntimeApiClosesPreviousClient() {
        val old = MihomoApiClient("http://127.0.0.1:9090") { "example-secret" }
        val next = MihomoApiClient("http://127.0.0.1:9091") { "example-secret" }
        try {
            MihomoRuntime.setApi(old)
            MihomoRuntime.setApi(next)
            assertTrue("切换 api 实例必须关闭旧客户端", old.isClosed)
            assertFalse(next.isClosed)
            MihomoRuntime.setApi(null)
            assertTrue("清空 api 必须关闭当前客户端", next.isClosed)
        } finally {
            MihomoRuntime.setApi(null)
            old.close()
            next.close()
        }
    }
}
