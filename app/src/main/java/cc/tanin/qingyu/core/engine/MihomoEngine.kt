package cc.tanin.qingyu.core.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.GeneralConfig
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.model.TailscaleConfig
import cc.tanin.qingyu.core.root.RootManager
import cc.tanin.qingyu.core.vpn.PerAppProxyStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进程级 mihomo 运行时状态（VpnService / ViewModel / UI 共享）。
 *
 * 只有 [MihomoEngine] 会写这些状态；UI 只读。
 * - [running]：内核是否真实在跑（以 `/version` 探测成功 / 进程存活为准，绝不伪造）；
 * - [version]：`GET /version` 返回的真实 mihomo 版本号；
 * - [statusText]：当前运行模式的一句话描述（如 `Root · 直开 /dev/tun · mihomo v1.19.36`）；
 * - [traffic]：`/traffic` 流式推送的上下行速率；
 * - [connections]：`/connections` 轮询到的活跃连接；
 * - [lastError]：最近一次启动 / 运行失败的真实错误文本。
 */
object MihomoRuntime {
    const val API_HOST = "127.0.0.1"
    /** 首选控制器端口；被其它 mihomo 实例（如 Box for Root）占住时启动会切到空闲端口（CTRL-56）。 */
    const val DEFAULT_API_PORT = 9090

    /**
     * RULE-127：固定控制器端口的本机持久化（SharedPreferences）。
     * Models.kt / QingyuNavHost 不在本单白名单内，无法经 AppState / 回调
     * 传递该设置，故 CoreManageScreen 写入、[MihomoEngine] 启动时读取
     * 同一键；语义与 QingyuConfig.GeneralSettings.fixedControllerPort 一致：
     * 0 = 自动，1024..65535 = 固定端口。
     */
    const val FIXED_CONTROLLER_PORT_PREFS = "qingyu_controller"
    const val FIXED_CONTROLLER_PORT_KEY = "fixed_controller_port"

    /** RULE-127：固定控制器端口取值是否合法（0 = 自动，或 1024..65535）。 */
    fun isValidFixedControllerPort(port: Int): Boolean =
        port == 0 || port in 1024..65535

    /** 本次运行实际使用的控制器端口，默认 [DEFAULT_API_PORT]，由 [pickControllerPort] 在启动时选定。 */
    @Volatile
    var API_PORT: Int = DEFAULT_API_PORT
        private set

    internal fun setApiPort(port: Int) {
        API_PORT = port
    }

    /** 默认本机代理端口；启动时按通用设置 wifiHttpPort/wifiSocks5Port 更新为实际 HTTP/mixed 端口。 */
    const val DEFAULT_MIXED_PORT = 7890

    @Volatile
    var MIXED_PORT: Int = DEFAULT_MIXED_PORT
        private set

    internal fun setMixedPort(port: Int) {
        MIXED_PORT = port
    }
    const val TPROXY_PORT = 7893
    /** 与 CI 下载步骤锁定的 MetaCubeX/mihomo 版本一致（仅用于界面展示；真实版本以 /version 为准）。 */
    const val BUNDLED_CORE_VERSION = "v1.19.36"
    const val BIN_NAME = "libmihomo.so"

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _version = MutableStateFlow("")
    val version: StateFlow<String> = _version.asStateFlow()

    private val _statusText = MutableStateFlow("")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _lastError = MutableStateFlow("")
    val lastError: StateFlow<String> = _lastError.asStateFlow()

    /**
     * FEAT-193：TPROXY iptables 规则是否已实际下发（以 su 脚本成功标记为准）。
     * 开关的持久化状态在 AppState.rootOpts.tproxy；本标记只表示规则真实在生效，
     * 关闭开关 / 断开连接时清理规则并置 false，绝不拿开关状态冒充已生效。
     */
    private val _tproxyApplied = MutableStateFlow(false)
    val tproxyApplied: StateFlow<Boolean> = _tproxyApplied.asStateFlow()

    /**
     * FEAT-193：最近一次 TPROXY 下发失败原因（空 = 无失败）。引擎下发失败时写入，
     * ViewModel 观察到后回滚 rootOpts.tproxy 开关并提示，避免假开启态。
     */
    private val _tproxyFailure = MutableStateFlow("")
    val tproxyFailure: StateFlow<String> = _tproxyFailure.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val _connections = MutableStateFlow(MihomoConnections())
    val connections: StateFlow<MihomoConnections> = _connections.asStateFlow()

    @Volatile
    var api: MihomoApiClient? = null
        private set

    internal fun setRunning(running: Boolean) {
        _running.value = running
        if (!running) {
            _traffic.value = TrafficSnapshot()
            _connections.value = MihomoConnections()
        }
    }

    internal fun setVersion(version: String) {
        _version.value = version
    }

    internal fun setStatus(text: String) {
        _statusText.value = text
    }

    internal fun setError(message: String) {
        _lastError.value = message
    }

    internal fun setTproxyApplied(applied: Boolean) {
        _tproxyApplied.value = applied
    }

    internal fun setTproxyFailure(message: String) {
        _tproxyFailure.value = message
    }

    internal fun setApi(client: MihomoApiClient?) {
        val old = api
        api = client
        // FD-123：切换 / 清空 api 实例时显式关闭旧客户端（取消进行中请求 +
        // 清空连接池）。此前只置 null，旧池的 keep-alive 连接在内核退出后
        // 变成 CLOSE-WAIT 挂在主进程里，每轮开关 VPN 累积一条、FD 逐轮涨。
        if (old != null && old !== client) runCatching { old.close() }
    }

    internal fun setTraffic(snapshot: TrafficSnapshot) {
        _traffic.value = snapshot
    }

    internal fun setConnections(value: MihomoConnections) {
        _connections.value = value
    }

    /** 控制器操作（切节点 / 切模式）用；内核未运行或未就绪时返回 null。 */
    fun activeApi(): MihomoApiClient? = if (_running.value) api else null
}

/**
 * mihomo（MetaCubeX/mihomo · Clash.Meta）真内核实现。
 *
 * 二进制来源：GitHub Actions 从 MetaCubeX/mihomo releases 下载 android-arm64-v8a 可执行文件，
 * 以 `jniLibs/arm64-v8a/libmihomo.so` + `useLegacyPackaging = true` / `extractNativeLibs = "true"`
 * 打进 APK，安装后由系统解压到 `applicationInfo.nativeLibraryDir/libmihomo.so`
 * （该目录允许 execve；Android 10+ 应用私有目录里的文件不允许执行）。
 *
 * - **Root 模式**：`su -c` 以 root 身份运行 `libmihomo.so -d <workdir> -f config.yaml`，配置里
 *   `tun.enable: true`（`stack: mixed`、`auto-route: true`、`auto-detect-interface: true`、`dns-hijack: ["any:53"]`），
 *   由 mihomo 自己直开 `/dev/tun`，不占用 Android VPN 槽位；PID 写入 `filesDir/mihomo/mihomo.pid`，断开按 PID 停止。
 * - **免 Root 模式**：以应用进程运行 `libmihomo.so -d <workdir> -f config.yaml`，开启本机
 *   `mixed-port: 7890` 与本地控制器 `127.0.0.1:<API_PORT>`（默认 9090，被占时切空闲端口，CTRL-56）。
 *   官方 Android 二进制在非 Root 下无法读取
 *   `/data/system/packages.xml` 构建 TUN 规则，因此免 Root 不启用 mihomo 自己的 TUN；系统级流量接管需要 Root 模式。
 * - **启动校验**：启动后轮询 `GET /version`（免 Root 5 秒 / Root 8 秒，含授权弹窗时间），
 *   并校验 `GET /configs` 的代理端口指纹与本次预期一致（防操控到别人的 mihomo 实例），
 *   两者都通过才把状态切为已连接；任何失败（二进制缺失、不可执行、su 被拒、配置错误、超时、指纹不匹配）
 *   都会把真实错误写入诊断日志并返回 false。
 */
class MihomoEngine(private val context: Context) : CoreEngine {

    override val name: String = "mihomo"

    private val workDir: File get() = File(context.filesDir, WORK_DIR)
    /** APK 内置内核（jniLibs/arm64-v8a/libmihomo.so 经 legacy packaging 解压到 nativeLibraryDir，允许 execve）。 */
    private val bundledBin: File get() = File(context.applicationInfo.nativeLibraryDir ?: "", MihomoRuntime.BIN_NAME)
    /** v0.3.0 热更内核（CoreUpdater 下载、校验 ELF 后写入 filesDir/mihomo/core/mihomo）。 */
    private val hotCoreBin: File get() = CoreUpdater.coreBinaryFile(context)

    /** 最近一次启动实际使用的内核来源（`热更内核 v…` / `内置内核 v1.19.36`）。 */
    @Volatile
    var activeBinaryLabel: String = ""
        private set

    private var appProcess: Process? = null
    private var rootProcess: Process? = null
    private var trafficCall: Call? = null
    private var watchThread: Thread? = null
    @Volatile private var active = false
    @Volatile private var lastTrafficAt = 0L
    /** FD-123：/traffic 流本身最近一次采样时间（fetchTrafficOnce 兜底不刷新它，看门狗据此判流死活）。 */
    @Volatile private var lastTrafficStreamAt = 0L
    @Volatile private var lastTrafficRestartAt = 0L

    // FLOW-104：本次启动的 provider 健康判定上下文（watch 线程启动后一次性核对用）
    @Volatile private var lastConfigSourceLabel: String = ""
    @Volatile private var lastProviderCount: Int = 0
    @Volatile private var lastHasLocalRealProxies: Boolean = false
    @Volatile private var lastProviderCachePaths: List<String> = emptyList()
    @Volatile private var lastProviderWarning: String = ""

    // TUN-108：本次启动实际生效的出站接口计划（物理 interface-name + 虚拟接口排除名单）。
    // pending 在 buildRuntimeYaml 生成、内核就绪后才转正为 applied；预检失败保留旧隧道时
    // applied 不变，切网回调据此判断物理接口是否真的变了，避免无谓重启。
    @Volatile private var pendingOutboundPlan: OutboundInterfacePlan? = null
    @Volatile private var appliedOutboundPlan: OutboundInterfacePlan? = null
    @Volatile private var lastStartState: AppState? = null
    @Volatile private var lastStartTunFd: Int? = null
    /** 每次 stopInternal 自增；切网重启前核对代次，防用户已停止后被回调复活。 */
    @Volatile private var startGeneration: Int = 0
    private var interfaceCallback: ConnectivityManager.NetworkCallback? = null
    private val interfaceRefreshScheduled = AtomicBoolean(false)

    /** 内核在运行中被观察到退出时回调（VpnService 用来把 UI 状态改回未连接）。 */
    @Volatile
    var onUnexpectedExit: (() -> Unit)? = null

    override val available: Boolean
        get() = candidateBinaries().isNotEmpty()

    /** 内核二进制的可读摘要（诊断 / 界面用）。 */
    val binarySummary: String
        get() {
            val parts = ArrayList<String>()
            if (CoreUpdater.hasValidHotCore(context)) {
                val meta = CoreUpdater.readMeta(context)
                val label = meta?.versionLabel?.ifBlank { null } ?: "未知版本"
                parts.add("热更内核 $label（${hotCoreBin.length() / (1024 * 1024)} MB）")
            }
            if (bundledBin.exists()) {
                parts.add(String.format(Locale.US, "内置构建资产 %s（%.1f MB）", MihomoRuntime.BUNDLED_CORE_VERSION, bundledBin.length() / (1024.0 * 1024.0)))
            }
            return if (parts.isEmpty()) "未找到 mihomo 内核（热更目录与 nativeLibraryDir 均为空）" else parts.joinToString(" + ")
        }

    /**
     * 内核候选列表（按优先级）：
     * 1. 热更内核（需通过 ELF 魔数 + 体积校验）；
     * 2. APK 内置 libmihomo.so。
     */
    private fun candidateBinaries(): List<Pair<String, File>> {
        val out = ArrayList<Pair<String, File>>()
        if (CoreUpdater.hasValidHotCore(context)) {
            val meta = CoreUpdater.readMeta(context)
            val ver = meta?.versionLabel?.takeIf { it.isNotBlank() }
            // 旧版本下载的热更内核可能仍是 755：启动前收紧为 700（属主不变，root 仍可执行带执行位的文件）。
            if (hotCoreBin.canExecute()) runCatching { CoreUpdater.restrictToOwner(hotCoreBin) }
            out.add((if (ver != null) "热更内核 $ver" else "热更内核") to hotCoreBin)
        }
        if (bundledBin.exists()) out.add("内置构建资产 ${MihomoRuntime.BUNDLED_CORE_VERSION}" to bundledBin)
        return out
    }

    // ------------------------------------------------------------ 连接生命周期

    @Synchronized
    override fun start(state: AppState, tunFd: Int?): Boolean {
        // S-03：先写候选配置并对候选内核跑 mihomo -t 预检，预检通过前绝不停旧隧道，
        // 也不覆盖旧隧道正在使用的 config.yaml / 控制器 API / 版本状态。
        val wasActive = active || appProcess != null || rootProcess != null
        val root = state.runMode == RunMode.ROOT
        val ports = runtimePorts(state.general.wifiHttpPort, state.general.wifiSocks5Port)
        MihomoRuntime.setMixedPort(ports.httpPort)
        val useTproxy = root && state.rootOpts.tproxy
        val modeLabel = when {
            useTproxy -> "Root · TPROXY 透明代理"
            root -> "Root · 直开 /dev/tun"
            else -> "免 Root · 本机代理端口 ${ports.label}"
        }
        val dir = workDir
        if (!dir.exists() && !dir.mkdirs()) {
            return failBeforeStop("无法创建内核工作目录：${dir.absolutePath}", wasActive)
        }
        // v0.3.12：把本次运行确定的 HTTP/mixed 端口写给 Root 守护（$APP_FILES/mihomo/proxy.port，root 可读）；
        // 守护据此决定走本机代理兜底的端口（不再写死 7890）。尽力而为，失败绝不阻塞启动。
        runCatching { File(dir, PROXY_PORT_NAME).writeText(ports.httpPort.toString()) }

        // PROC-65：冷启动（本实例未在跑）先回收自家残留 libmihomo.so——反复连接/断开或
        // App 重启后可能残留多个自家内核占着 7221/7222/9090 与 Meta TUN。必须在选控制器
        // 端口前回收，否则残留占住 9090 会误触发 CTRL-56 切端口、且新实例与残留叠加。
        // wasActive（重连）时不提前回收：旧隧道要等候选配置预检通过后才停（S-03），
        // 届时 stopInternal() 会做同样的全量回收。Root 残留经 su 结束（pid 文件存在即
        // 说明上次是 Root 启动，即使本次切回免 Root 也要清掉 Root 残留的 TUN）。
        if (!wasActive) {
            val reaped = reapOwnMihomoProcesses(
                dataDir = dir.absolutePath,
                pidFile = File(dir, PID_NAME),
                apiPortFile = File(dir, API_PORT_NAME),
                useRoot = root || readPid() > 0,
            )
            if (reaped.found.isNotEmpty()) {
                MihomoRuntime.setRunning(false)
                MihomoRuntime.setApi(null)
            }
        }

        // TAKEOVER-61/70：选控制器端口前先独占接管——仅用户显式开启时（默认关）才自动结束
        // 其它代理内核（如 Box for Root 的 mihomo，严格排除本应用 cc.tanin.qingyu）并等待
        // 端口/TUN 释放；关闭时仅记录日志，
        // 由下方 CTRL-56 动态空闲端口避让。Root 模式经 su 结束 root 内核，失败不阻塞启动。
        ProxyConflictGuard.takeoverOtherProxies(state.general.exclusiveTakeover, useRoot = root)

        // CTRL-56：选定本次控制器端口。旧隧道在跑时复用它正在用的端口（停旧隧道后由新内核接管，
        // 预检失败也不会动旧隧道）；冷启动首选 9090，被 Box for Root 等占住则切空闲端口，
        // 避免配置写死 9090 导致 bind 失败、却把别人的 /version 应答误判为自己就绪。
        // RULE-127：用户在「内核管理」设了固定控制器端口时优先绑定该端口；
        // 非法 / 被占用 / 与代理端口冲突时回退随机端口并写明日志，不阻塞启动。
        val fixedControllerPort = runCatching {
            context.getSharedPreferences(
                MihomoRuntime.FIXED_CONTROLLER_PORT_PREFS,
                Context.MODE_PRIVATE,
            ).getInt(MihomoRuntime.FIXED_CONTROLLER_PORT_KEY, 0)
        }.getOrElse { e ->
            DiagLog.add(
                "ENGINE",
                "读取固定控制器端口设置失败：${e.message ?: e.javaClass.simpleName}，本次按自动端口启动",
            )
            0
        }
        DiagLog.add(
            "ENGINE",
            if (fixedControllerPort != 0) {
                "CORE-131 固定控制器端口设置已读取：$fixedControllerPort（优先绑定 127.0.0.1:$fixedControllerPort，" +
                    "仅端口确实被占用 / 与代理端口冲突时才回退随机端口）"
            } else {
                "CORE-131 固定控制器端口未开启（0 = 自动，首选 ${MihomoRuntime.DEFAULT_API_PORT}）"
            },
        )
        pickControllerPort(
            preferred = if (wasActive) MihomoRuntime.API_PORT else MihomoRuntime.DEFAULT_API_PORT,
            fixedPort = fixedControllerPort,
            portFile = File(dir, API_PORT_NAME),
            reservedPorts = setOf(ports.httpPort, ports.socksPort),
            assumePreferredOurs = wasActive,
        )

        val secret = ensureSecret()
        var api = MihomoApiClient("http://${MihomoRuntime.API_HOST}:${MihomoRuntime.API_PORT}") { secret }

        val configFile = File(dir, CONFIG_NAME)
        val candidateFile = File(dir, CANDIDATE_NAME)
        var yaml = buildRuntimeYaml(state, secret)
        // LOG-148：生成侧过滤配置内联的 USER-AGENT 规则（顶层 rules 与
        // inline provider payload），规则集缓存过滤覆盖不到这条链路；
        // 注释保留、只记一行汇总，避免 mihomo.log 逐条刷 unsupported。
        val uaStripped = stripUnsupportedUserAgentRules(yaml)
        if (uaStripped.stripped > 0) {
            yaml = uaStripped.yaml
            DiagLog.add(
                "ENGINE",
                "LOG-148 生成配置已注释内联 USER-AGENT 规则共 ${uaStripped.stripped} 条" +
                    "（mihomo 不支持该类型，其余规则与分流原样保留）",
            )
        }
        val written = runCatching {
            val tmp = File(dir, "$CANDIDATE_NAME.tmp")
            tmp.writeText(yaml)
            if (candidateFile.exists()) candidateFile.delete()
            if (!tmp.renameTo(candidateFile)) {
                tmp.copyTo(candidateFile, overwrite = true)
                tmp.delete()
            }
        }
        if (written.isFailure) {
            val err = written.exceptionOrNull()?.message ?: "未知错误"
            // FD-123：本次新建的 api 尚未安装（旧隧道可能还在跑），关掉它不影响旧实例。
            runCatching { api.close() }
            return failBeforeStop("写入 mihomo 候选配置失败：$err", wasActive)
        }
        DiagLog.add(
            "ENGINE",
            "候选配置已写入 ${candidateFile.absolutePath}（${yaml.length} 字节）· 控制器 127.0.0.1:${MihomoRuntime.API_PORT}（Bearer 随机 secret 已持久化于 controller.secret）· 预检通过前不覆盖 ${configFile.name}"
        )
        // v0.3.2 预检透明度：明确写出 mihomo 实际加载的是哪份配置、有多少真实节点
        val loadedAudit = RuntimeGuardrails.auditConfig(yaml)
        val configSourceLabel = if (state.useCustomYaml) {
            val profileName = state.customYamlName.ifBlank { "custom_config.yaml" }
            val profileId = state.customYamlProfileId.ifBlank { "-" }
            "自定义配置「$profileName」（档案 $profileId）"
        } else {
            "内置配置（按界面状态生成）"
        }
        DiagLog.add("ENGINE", "mihomo 实际将加载：$configSourceLabel · ${loadedAudit.summary}（proxy-providers ${loadedAudit.providerCount} 个）")
        // FLOW-104：启动前保护 provider 本地缓存——上次成功拉取的缓存文件先备份，
        // 缓存缺失 / 为空而备份还在时先恢复，绝不让本次拉取失败把可用节点清成 0。
        lastConfigSourceLabel = configSourceLabel
        lastProviderCount = loadedAudit.providerCount
        lastHasLocalRealProxies = loadedAudit.realProxyCount > 0
        lastProviderCachePaths = RuntimeGuardrails.providerCachePaths(yaml)
        lastProviderWarning = ""
        // RULE-114：启动内核前先清理 ruleset/ 下已被 HTML 页面污染的缓存
        // （含不在当前配置里的孤儿文件），告警含 provider 名与脱敏 URL；
        // 清理后 mihomo 才会按修正后的直链重新拉取真规则。
        // RULE-127：同一预处理还过滤文本规则缓存中的 USER-AGENT 行，
        // 只返回一行跳过计数汇总，避免 mihomo.log 刷 unsupported rule type。
        cleanHtmlRuleProviderCaches(dir, yaml).forEach { warning ->
            DiagLog.add("ENGINE", warning)
        }
        // CORE-131：清缓存后缓存缺失时，mihomo 会自行下载 HTTP rule-provider
        // 并把未过滤的 USER-AGENT 行解析进日志——启动前清理覆盖不到这次下载。
        // 故缓存缺失 / 为空的 HTTP 文本规则集先由本地并行预拉取、过滤
        // USER-AGENT 行并做 HTML 污染校验后写入 ruleset 缓存，内核直接复用；
        // 预拉取失败不阻塞启动，回落内核自行拉取。
        // UA-134：预拉取成功（或已有未过期干净缓存）的 provider 在候选配置里
        // 改写为 type: file 指向本地过滤缓存，内核不再直连 HTTP 拉取未过滤
        // 规则集（否则 interval 到期自更新会把 USER-AGENT 行带回来刷日志）；
        // 拉取失败 / 超时 / HTML 污染的保持 type: http 安全回退。候选配置
        // 改写失败同样保持 http，不阻塞首启与断网恢复。
        val prefetch = prefetchHttpRuleProviders(dir, yaml, fetch = ::fetchRuleProviderBytes)
        prefetch.logs.forEach { note -> DiagLog.add("ENGINE", note) }
        if (prefetch.fileProviderNames.isNotEmpty()) {
            val rewritten = rewriteRuleProvidersToFile(yaml, prefetch.fileProviderNames)
            if (rewritten.rewrittenNames.isNotEmpty()) {
                if (writeTextAtomically(candidateFile, rewritten.yaml)) {
                    yaml = rewritten.yaml
                    DiagLog.add(
                        "ENGINE",
                        "UA-134 rule-provider 预处理落盘：${rewritten.rewrittenNames.size} 个 provider " +
                            "已改 type: file 指向本地过滤缓存（内核不再直连 HTTP 拉取未过滤规则集）；" +
                            "无可用缓存且拉取失败的保持 type: http 回退",
                    )
                } else {
                    DiagLog.add(
                        "ENGINE",
                        "UA-134 候选配置改写 type: file 失败，保持 type: http 回退（本地缓存已过滤，不阻塞启动）",
                    )
                }
            }
        }
        val cacheState = preserveProviderCaches(dir, lastProviderCachePaths)
        if (loadedAudit.providerCount > 0 || loadedAudit.ruleProviderCount > 0) {
            DiagLog.add(
                "ENGINE",
                "FLOW-104 provider 拉取护栏：proxy-providers ${loadedAudit.providerCount} 个 / rule-providers ${loadedAudit.ruleProviderCount} 个" +
                    "已强制 proxy: DIRECT + 拉取域名 DIRECT 规则 + bootstrap 显式 IP；" +
                    "本地缓存可用 ${cacheState.usableCaches} 个（新备份 ${cacheState.backedUp}，恢复 ${cacheState.restored}" +
                    (if (cacheState.cleanedHtmlCaches > 0) "，清理 HTML 污染缓存 ${cacheState.cleanedHtmlCaches} 个" else "") + "）",
            )
            if (cacheState.usableCaches == 0) {
                DiagLog.add(
                    "ENGINE",
                    "FLOW-104 启动预检警告：provider 尚无本地缓存可兜底，首次拉取必须经 DIRECT 成功；" +
                        "若拉取失败将出现空 provider / 全 COMPATIBLE，启动后健康检查会显式报错、不报正常就绪",
                )
            }
        }
        if (useTproxy) {
            DiagLog.add(
                "ENGINE",
                "FEAT-193 Root TPROXY：配置写入 tproxy-port ${MihomoRuntime.TPROXY_PORT} 且不启用 tun（与 /dev/tun 互斥）；" +
                    "内核就绪后经 su 下发 iptables ${RootManager.TPROXY_CHAIN} 链，下发失败将停止内核并回滚开关"
            )
        }

        // v0.3.0：优先热更内核，缺失 / 校验失败 / 启动失败时自动回落到 APK 内置 libmihomo.so
        val candidates = candidateBinaries()
        if (candidates.isEmpty()) {
            runCatching { api.close() }
            return failBeforeStop(
                "未找到 mihomo 内核：热更目录（${hotCoreBin.absolutePath}）与内置 ${MihomoRuntime.BIN_NAME}（${bundledBin.absolutePath}）均不存在；" +
                    "请确认安装的是含 arm64-v8a 内核的 0.4.0-beta3 安装包",
                wasActive,
            )
        }

        // S-03：逐个候选内核对候选配置跑 mihomo -t。全部失败时直接返回，
        // 不调用 stopInternal()，旧隧道与旧 config.yaml 保持原样；
        // 至少一个通过后才停旧隧道，并只从预检通过的内核里启动。
        val prechecked = ArrayList<Pair<String, File>>()
        val precheckErrors = ArrayList<String>()
        for ((label, bin) in candidates) {
            if (!bin.exists()) {
                precheckErrors.add("[$label] 内核文件不存在：${bin.absolutePath}")
                continue
            }
            if (!bin.canExecute()) runCatching { bin.setExecutable(true, false) }
            if (!bin.canExecute()) {
                precheckErrors.add("[$label] 内核文件不可执行：${bin.absolutePath}")
                continue
            }
            val result = runConfigPrecheck(bin, dir, candidateFile, root)
            if (result.ok) {
                prechecked.add(label to bin)
                DiagLog.add("ENGINE", "mihomo -t 预检通过：[$label] ${candidateFile.name}")
            } else {
                precheckErrors.add("[$label] ${result.error}")
                DiagLog.add("ENGINE", "mihomo -t 预检失败：[$label] ${result.error}")
            }
        }
        if (prechecked.isEmpty()) {
            runCatching { api.close() }
            val keepNote = if (wasActive) "旧隧道保持运行，未停止" else "未启动内核"
            return failBeforeStop(
                "mihomo -t 预检失败，$keepNote：${precheckErrors.joinToString("；")}",
                wasActive,
            )
        }

        // FEAT-193：本次不用 TPROXY 时，先清掉可能残留的 TPROXY 链（上次崩溃 /
        // 进程被杀时规则可能还在），避免与 TUN 双重接管；已下发状态由
        // stopInternal 清理，这里只处理标记外的残留。预检已通过、旧隧道即将
        // 停止，此时清理不会误伤仍在运行的旧 TPROXY 连接。
        if (!useTproxy && root && !MihomoRuntime.tproxyApplied.value) {
            val cleaned = RootManager.removeTproxy()
            if (!cleaned.success) {
                DiagLog.add("ENGINE", "FEAT-193 清理残留 TPROXY 链未确认：${cleaned.detail}；继续以 /dev/tun 启动")
            }
        }
        if (wasActive) stopInternal()
        val promoted = runCatching {
            if (configFile.exists()) configFile.delete()
            if (!candidateFile.renameTo(configFile)) {
                candidateFile.copyTo(configFile, overwrite = true)
                candidateFile.delete()
            }
        }
        if (promoted.isFailure) {
            val err = promoted.exceptionOrNull()?.message ?: "未知错误"
            runCatching { api.close() }
            MihomoRuntime.setApi(null)
            return fail("候选配置预检已通过，但写入正式配置失败：$err")
        }
        DiagLog.add("ENGINE", "候选配置已转正为 ${configFile.absolutePath}，开始启动预检通过的内核")
        MihomoRuntime.setApi(api)
        MihomoRuntime.setVersion("")

        var lastError = ""
        for ((idx, candidate) in prechecked.withIndex()) {
            val (label, bin) = candidate
            // FD-123：上一候选失败时 stopInternal() 已关闭并卸载旧 api；
            // 回落到下一候选前必须重建客户端（绑当前 API_PORT + secret），
            // 不能拿已关闭的实例去探测 /version、更不能复活旧连接池。
            if (api.isClosed) {
                api = MihomoApiClient("http://${MihomoRuntime.API_HOST}:${MihomoRuntime.API_PORT}") { secret }
                MihomoRuntime.setApi(api)
            }
            DiagLog.add("ENGINE", "启动 mihomo（$modeLabel）：[$label] ${bin.absolutePath}")
            if (!bin.exists()) {
                lastError = "内核文件不存在：${bin.absolutePath}"
                continue
            }
            if (!bin.canExecute()) runCatching { bin.setExecutable(true, false) }
            if (!bin.canExecute()) {
                lastError = "内核文件不可执行：${bin.absolutePath}"
                DiagLog.add("ENGINE", "[$label] $lastError")
                continue
            }
            runCatching { File(dir, PID_NAME).delete() }
            runCatching { File(dir, LOG_NAME).writeText("") }
            runCatching { File(dir, SU_LOG_NAME).writeText("") }

            val launched = if (root) launchViaRoot(bin, dir, configFile) else launchAsApp(bin, dir, configFile)
            if (!launched) {
                lastError = MihomoRuntime.lastError.value.ifBlank { "内核进程启动失败（$label）" }
                stopInternal(keepError = true)
            } else if (waitUntilReady(api, root, dir, modeLabel, label, ports)) {
                // FEAT-193：内核就绪（tproxy-port 已监听）后才下发 iptables，
                // 避免被接管流量打到无监听端口；下发失败不假装已连接——
                // 停内核、记录失败原因供 ViewModel 回滚开关，并如实报错。
                if (useTproxy) {
                    val applied = RootManager.applyTproxy(MihomoRuntime.TPROXY_PORT)
                    if (!applied.success) {
                        MihomoRuntime.setTproxyApplied(false)
                        MihomoRuntime.setTproxyFailure(applied.detail)
                        stopInternal(keepError = true)
                        runCatching { api.close() }
                        MihomoRuntime.setApi(null)
                        return fail("TPROXY 规则下发失败，已停止内核并回滚开关：${applied.detail}")
                    }
                    MihomoRuntime.setTproxyApplied(true)
                    MihomoRuntime.setTproxyFailure("")
                }
                activeBinaryLabel = label
                // TUN-108：就绪后才转正出站接口计划并监听物理网络切换（Wi-Fi ↔ 蜂窝）；
                // 切网时重检接口、物理接口变了才带最新 state 重启内核刷新绑定。
                appliedOutboundPlan = pendingOutboundPlan
                lastStartState = state
                lastStartTunFd = tunFd
                registerInterfaceCallback()
                return true
            } else {
                lastError = MihomoRuntime.lastError.value.ifBlank { "mihomo 内核未就绪（$label）" }
                stopInternal(keepError = true)
            }
            if (idx < prechecked.lastIndex) {
                DiagLog.add("ENGINE", "[$label] 启动失败，自动回落到下一个内核：$lastError")
            }
        }
        runCatching { api.close() }
        MihomoRuntime.setApi(null)
        return fail(lastError.ifBlank { "mihomo 内核未就绪（预检通过的内核均启动失败）" })
    }

    @Synchronized
    override fun stop() {
        // PROC-65：即使本实例没有活动进程引用（App 重启、界面已显示未连接），也可能有
        // 自家 libmihomo.so 残留在跑（端口仍监听、Meta TUN 仍 UP）。stop() 必须照样走
        // stopInternal() 做 PID 文件 + /proc 全量回收，绝不能因内存标记为空就直接返回。
        stopInternal()
    }

    /**
     * PROC-65：运行态以真实进程存活为准，不信陈旧内存标记——[active] / MihomoRuntime.running
     * 为 true 但内核进程已死（watch 线程还没察觉）时返回 false；反之只有残留进程、
     * 本实例未启动时也不冒充已连接（残留由 stop()/start() 回收）。
     */
    override fun isRunning(): Boolean = active && isProcessAlive()

    override fun queryTraffic(): TrafficSnapshot = MihomoRuntime.traffic.value

    override fun close() {
        stop()
    }

    // ------------------------------------------------------------ 启动方式

    private fun launchAsApp(bin: File, dir: File, configFile: File): Boolean {
        return try {
            val log = File(dir, LOG_NAME)
            val pb = ProcessBuilder(bin.absolutePath, "-d", dir.absolutePath, "-f", configFile.absolutePath)
                .directory(dir)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
            val p = pb.start()
            appProcess = p
            DiagLog.add("ENGINE", "免 Root：以应用进程启动 ${bin.name} -d ${dir.absolutePath} -f config.yaml")
            true
        } catch (e: Exception) {
            fail("无法执行内核进程：${e.message ?: e.javaClass.simpleName}（${bin.absolutePath}）")
            false
        }
    }

    private fun launchViaRoot(bin: File, dir: File, configFile: File): Boolean {
        return try {
            val script = File(dir, RUN_SCRIPT_NAME)
            val log = File(dir, LOG_NAME)
            val pid = File(dir, PID_NAME)
            val scriptText = buildString {
                appendLine("#!/system/bin/sh")
                appendLine("cd ${shQuote(dir.absolutePath)} || exit 1")
                appendLine("${shQuote(bin.absolutePath)} -d ${shQuote(dir.absolutePath)} -f ${shQuote(configFile.absolutePath)} >> ${shQuote(log.absolutePath)} 2>&1 &")
                appendLine("echo \$! > ${shQuote(pid.absolutePath)}")
                appendLine("wait \$!")
            }
            script.writeText(scriptText)
            runCatching { script.setExecutable(true, false) }
            val suLog = File(dir, SU_LOG_NAME)
            val pb = ProcessBuilder("su", "-c", "sh ${shQuote(script.absolutePath)}")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(suLog))
            val p = pb.start()
            rootProcess = p
            DiagLog.add("ENGINE", "Root：已通过 su 启动 libmihomo.so（PID 写入 mihomo.pid）")
            true
        } catch (e: Exception) {
            fail("su 启动失败：${e.message ?: "su 不可用或未授权 Root"}")
            false
        }
    }

    private fun shQuote(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"

    private data class PrecheckResult(val ok: Boolean, val error: String = "")

    /**
     * S-03：用候选内核对候选配置跑 `mihomo -t -d <workdir> -f <candidate>`。
     *
     * Root 模式经 `su -c` 以 root 身份预检（与正式启动同身份，避免 TUN 相关校验在
     * 应用身份下误报）；免 Root 直接以应用进程预检。失败时原样带回 mihomo 输出。
     */
    private fun runConfigPrecheck(bin: File, dir: File, candidateFile: File, root: Boolean): PrecheckResult {
        val command = if (root) {
            listOf(
                "su", "-c",
                "${shQuote(bin.absolutePath)} -t -d ${shQuote(dir.absolutePath)} -f ${shQuote(candidateFile.absolutePath)}",
            )
        } else {
            listOf(bin.absolutePath, "-t", "-d", dir.absolutePath, "-f", candidateFile.absolutePath)
        }
        return try {
            val process = ProcessBuilder(command)
                .directory(dir)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            val reader = Thread(Runnable {
                runCatching {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) {
                                if (output.length < PRECHECK_OUTPUT_LIMIT) output.appendLine(line)
                            }
                        }
                    }
                }
            }, "qingyu-mihomo-precheck")
            reader.isDaemon = true
            reader.start()
            val timeoutMs = if (root) ROOT_PRECHECK_TIMEOUT_MS else PRECHECK_TIMEOUT_MS
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroy() }
                if (!runCatching { process.waitFor(1, TimeUnit.SECONDS) }.getOrDefault(false)) {
                    runCatching { process.destroyForcibly() }
                }
                runCatching { reader.join(500) }
                val text = synchronized(output) { output.toString() }.trim()
                val suffix = if (text.isBlank()) "" else "：$text"
                return PrecheckResult(false, "mihomo -t 预检超时（${timeoutMs / 1000} 秒）$suffix")
            }
            runCatching { reader.join(1000) }
            val text = synchronized(output) { output.toString() }.trim()
            val code = process.exitValue()
            if (code == 0) {
                PrecheckResult(true)
            } else {
                PrecheckResult(false, text.ifBlank { "mihomo -t 退出码 $code" })
            }
        } catch (e: Exception) {
            PrecheckResult(false, "无法执行 mihomo -t 预检：${e.message ?: e.javaClass.simpleName}（${bin.absolutePath}）")
        }
    }

    // ------------------------------------------------------------ 启动校验（/version）

    private fun waitUntilReady(
        api: MihomoApiClient,
        root: Boolean,
        dir: File,
        modeLabel: String,
        sourceLabel: String,
        expectedPorts: RuntimePorts,
    ): Boolean {
        val timeoutMs = if (root) 8000L else 5000L
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastProbe = "connection refused"
        var version = ""
        while (System.currentTimeMillis() < deadline) {
            if (!isProcessAlive()) {
                lastProbe = exitReason()
                break
            }
            val probe = api.fetchVersion()
            if (probe.isSuccess) {
                // CTRL-56/TAKEOVER-70：/version 有应答不等于应答的是自己的内核——控制器
                // 端口若被 Box for Root 等其它 mihomo 实例占住（或选端口后被抢占），无 secret
                // 的对方实例也会对带 Bearer 的请求回 200：自家 secret 只能防别人操控自家
                // 内核，不能证明应答者身份。必须再核对 /configs 的代理端口指纹与本次预期
                // 一致才判定就绪；指纹不匹配立即报错、/configs 读不到（身份不明）轮询到
                // 超时仍不就绪——fail-closed，绝不误判、绝不操控对方。
                val configs = api.fetchConfigsPorts()
                if (configs.isSuccess) {
                    val actual = configs.getOrThrow()
                    if (controllerFingerprintMatches(actual, expectedPorts)) {
                        version = probe.getOrThrow()
                    } else {
                        lastProbe = "控制器端口指纹不匹配：预期代理端口 ${expectedPorts.fingerprintLabel()}，" +
                            "但 127.0.0.1:${MihomoRuntime.API_PORT} 的 /configs 应答 " +
                            "port=${actual.port} / socks-port=${actual.socksPort} / mixed-port=${actual.mixedPort}，" +
                            "疑似串台到其它 mihomo 实例（如 Box for Root），拒绝判定就绪"
                    }
                    break
                }
                // /version 通但 /configs 读不到：指纹未经校验同样不能判定就绪，继续轮询到超时。
                lastProbe = "/configs 端口指纹校验失败：${configs.exceptionOrNull()?.message ?: "无响应"}"
            } else {
                lastProbe = probe.exceptionOrNull()?.message ?: "无响应"
            }
            try {
                Thread.sleep(250)
            } catch (e: InterruptedException) {
                break
            }
        }
        if (version.isBlank()) {
            val detail = collectFailureDetail(dir)
            stopInternal(keepError = true)
            MihomoRuntime.setApi(null)
            val reason = "mihomo 内核未就绪：${lastProbe.ifBlank { "5 秒内 /version 无响应" }}"
            return fail(if (detail.isBlank()) reason else "$reason · $detail")
        }
        active = true
        lastTrafficAt = 0L
        // PROC-65：候选内核回落路径的 stopInternal() 会清理 api.port，成功就绪时把
        // 本次实际控制器端口重新落盘，保证运行期间 api.port 与真实监听一致。
        runCatching { File(dir, API_PORT_NAME).writeText(MihomoRuntime.API_PORT.toString()) }
        MihomoRuntime.setRunning(true)
        MihomoRuntime.setVersion(version)
        // v0.3.2 诚实版本显示：以二进制 /version 自报为准；与内置构建资产标签不一致时单独标注「构建资产」
        val displayVersion = RuntimeGuardrails.versionDisplay(version, MihomoRuntime.BUNDLED_CORE_VERSION)
        MihomoRuntime.setStatus("$modeLabel · mihomo $displayVersion")
        MihomoRuntime.setError("")
        val tag = RuntimeGuardrails.cleanVersion(MihomoRuntime.BUNDLED_CORE_VERSION)
        val versionNote = if (sourceLabel.contains("内置") && RuntimeGuardrails.cleanVersion(version) != tag) {
            "（二进制 /version 自报 $version，内置构建资产标签为 ${MihomoRuntime.BUNDLED_CORE_VERSION}，以 /version 为准）"
        } else ""
        DiagLog.add(
            "ENGINE",
            "mihomo 内核已就绪：$version · $modeLabel · 来源 [$sourceLabel]$versionNote · GET /version + /configs 端口指纹校验通过（控制器 127.0.0.1:${MihomoRuntime.API_PORT}，代理端口指纹 ${expectedPorts.fingerprintLabel()}）"
        )
        startStreaming(api)
        startWatch(api)
        return true
    }

    private fun startStreaming(api: MihomoApiClient) {
        trafficCall?.cancel()
        trafficCall = null
        // FD-123：已关闭的客户端绝不重开流（停止后看门狗竞态也不能复活旧连接）。
        if (api.isClosed) return
        lastTrafficRestartAt = System.currentTimeMillis()
        trafficCall = api.openTrafficStream { snapshot ->
            // 只认当前安装的 api 的采样：旧实例的残余回调不得覆盖新一轮速率。
            if (MihomoRuntime.api !== api) return@openTrafficStream
            val now = System.currentTimeMillis()
            lastTrafficAt = now
            lastTrafficStreamAt = now
            MihomoRuntime.setTraffic(snapshot)
        }
    }

    private fun startWatch(api: MihomoApiClient) {
        watchThread?.interrupt()
        val t = Thread({
            var providerHealthChecked = false
            while (active) {
                try {
                    Thread.sleep(2000)
                } catch (e: InterruptedException) {
                    break
                }
                if (!active) break
                if (!isProcessAlive()) {
                    if (active) handleUnexpectedExit()
                    break
                }
                // FLOW-104：就绪后一次性核对 provider 真实可用节点 / 全 COMPATIBLE，
                // 空 provider 时先恢复本地缓存并触发 provider 更新再复核，绝不静默报正常。
                if (!providerHealthChecked) {
                    providerHealthChecked = true
                    runCatching { checkProviderHealth(api) }
                        .onFailure { e ->
                            DiagLog.add("ENGINE", "FLOW-104 provider 健康检查异常：${e.message ?: "未知错误"}（可用节点未经确认）")
                        }
                    if (!active) break
                }
                api.fetchConnections().onSuccess { MihomoRuntime.setConnections(it) }
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastTrafficAt > 4000) {
                    api.fetchTrafficOnce().onSuccess {
                        lastTrafficAt = System.currentTimeMillis()
                        if (MihomoRuntime.api === api) MihomoRuntime.setTraffic(it)
                    }
                }
                // FD-123 流量看门狗：/traffic 流本身超过 6 秒没采样（半开连接、
                // 控制器重启换端口、流被服务端关闭）就取消旧流并重建，绑当前
                // 安装的 api（最新 port/secret）；10 秒节流防重连风暴。此前只靠
                // fetchTrafficOnce 兜底读首行，流死了也永远不重建，UI 速率恒 0。
                if (active && MihomoRuntime.api === api && !api.isClosed &&
                    nowMs - lastTrafficStreamAt > 6000 &&
                    nowMs - lastTrafficRestartAt > 10000
                ) {
                    DiagLog.add("ENGINE", "FD-123：/traffic 流超过 6 秒无采样，取消旧流并重建监听（控制器 127.0.0.1:${MihomoRuntime.API_PORT}）")
                    startStreaming(api)
                }
            }
        }, "qingyu-mihomo-watch")
        t.isDaemon = true
        watchThread = t
        t.start()
    }


    // ------------------------------------------------------------ FLOW-104 provider 缓存与健康

    private data class ProviderCacheState(
        val usableCaches: Int = 0,
        val backedUp: Int = 0,
        val restored: Int = 0,
        val cleanedHtmlCaches: Int = 0,
    )

    /**
     * CORE-131：本地预拉取 HTTP rule-provider 的真实下载（直连，不经内核代理；
     * 本应用自身在 TUN 排除名单内）。短超时 + 体积上限，失败返回 null 由
     * 调用方回落内核自行拉取，绝不阻塞 / 中断启动。URL 不写日志（可能含敏感参数）。
     */
    private fun fetchRuleProviderBytes(url: String): ByteArray? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 4_000
            conn.readTimeout = 6_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Qingyu/CORE-131")
            conn.setRequestProperty("Accept", "text/plain, application/yaml, */*")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@runCatching null
            conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > 32 * 1024 * 1024) return@runCatching null
                    out.write(buf, 0, n)
                }
                out.toByteArray().takeIf { it.isNotEmpty() }
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    /** provider 缓存 path → 工作目录内文件；路径逃出工作目录（绝对路径 / ../）一律拒绝，防越界读写。 */
    private fun providerCacheFile(dir: File, relPath: String): File? {
        val rel = relPath.trim().removePrefix("./")
        if (rel.isBlank() || rel.contains("://")) return null
        val base = runCatching { dir.canonicalFile }.getOrNull() ?: return null
        val file = runCatching {
            if (File(rel).isAbsolute) File(rel).canonicalFile else File(base, rel).canonicalFile
        }.getOrNull() ?: return null
        return if (file.path.startsWith(base.path + File.separator)) file else null
    }

    private fun providerBackupFile(cache: File): File =
        File(cache.parentFile, cache.name + PROVIDER_CACHE_BACKUP_SUFFIX)

    /**
     * FLOW-104：启动前保护 provider 本地缓存。
     * 缓存可用且无备份 → 备份一份；缓存缺失 / 为空而备份可用 → 恢复备份；
     * 两者都可用时不动（当前缓存由 mihomo 优先复用，拉取失败也不会被清成 0）。
     */
    private fun preserveProviderCaches(dir: File, relPaths: List<String>): ProviderCacheState {
        var usable = 0
        var backedUp = 0
        var restored = 0
        var cleanedHtml = 0
        for (rel in relPaths) {
            val cache = providerCacheFile(dir, rel) ?: continue
            val backup = providerBackupFile(cache)
            // RULE-111：启动前拦截已被 HTML 页面污染的缓存 / 备份——删掉后
            // mihomo 才会重新拉取，而不是每轮把 HTML 当规则集解析、刷爆
            // parse classical rule 日志且规则静默失效。每个文件只记一条告警。
            if (cache.isFile && isHtmlProviderFile(cache)) {
                if (cache.delete()) cleanedHtml++
                DiagLog.add(
                    "ENGINE",
                    "RULE-111 provider 缓存是 HTML 页面而非规则集，已清理等待重新拉取：$rel",
                )
            }
            if (backup.isFile && isHtmlProviderFile(backup)) {
                if (backup.delete()) cleanedHtml++
                DiagLog.add(
                    "ENGINE",
                    "RULE-111 provider 缓存备份是 HTML 页面而非规则集，已清理：$rel$PROVIDER_CACHE_BACKUP_SUFFIX",
                )
            }
            val cacheOk = cache.isFile && cache.length() > 0
            val backupOk = backup.isFile && backup.length() > 0
            when {
                cacheOk && !backupOk -> {
                    if (copyProviderCache(cache, backup)) backedUp++
                    usable++
                }
                !cacheOk && backupOk -> {
                    if (copyProviderCache(backup, cache)) {
                        restored++
                        usable++
                    }
                }
                cacheOk -> usable++
            }
        }
        return ProviderCacheState(
            usableCaches = usable,
            backedUp = backedUp,
            restored = restored,
            cleanedHtmlCaches = cleanedHtml,
        )
    }

    /** FLOW-104：健康确认后把当前缓存刷新为备份（已知可用版本，供下次拉取失败时恢复）。 */
    private fun refreshProviderCacheBackups(dir: File, relPaths: List<String>): Int {
        var refreshed = 0
        var filteredUserAgentLines = 0
        for (rel in relPaths) {
            val cache = providerCacheFile(dir, rel) ?: continue
            // RULE-111：内核本轮若把 HTML 页面下进了缓存，绝不备份成「可用版本」；
            // 删掉污染文件，下次启动重新拉取（本轮内存中已加载的规则不受影响）。
            if (cache.isFile && isHtmlProviderFile(cache)) {
                cache.delete()
                DiagLog.add(
                    "ENGINE",
                    "RULE-111 provider 缓存是 HTML 页面而非规则集，已清理且不备份，下次启动重新拉取：$rel",
                )
                continue
            }
            // CORE-131：内核本轮若自行拉取并把未过滤的 USER-AGENT 行写回缓存，
            // 备份前先过滤，保证备份与下次启动复用的缓存都是干净版本。
            if (cache.isFile && cache.length() in 1..(64L * 1024 * 1024)) {
                val ext = cache.name.substringAfterLast('.', "").lowercase(Locale.US)
                if (ext in setOf("list", "yaml", "yml", "txt", "lsr", "snippet", "conf", "")) {
                    val filtered = runCatching {
                        YamlExporter.filterUserAgentRuleLines(cache.readText(Charsets.UTF_8))
                    }.getOrNull()
                    if (filtered != null && filtered.skipped > 0 &&
                        writeTextAtomically(cache, filtered.text)
                    ) {
                        filteredUserAgentLines += filtered.skipped
                    }
                }
            }
            if (cache.isFile && cache.length() > 0 && copyProviderCache(cache, providerBackupFile(cache))) {
                refreshed++
            }
        }
        if (filteredUserAgentLines > 0) {
            DiagLog.add(
                "ENGINE",
                "CORE-131 规则集缓存备份前已过滤 USER-AGENT 规则行共 $filteredUserAgentLines 条（mihomo 不支持该类型）",
            )
        }
        return refreshed
    }

    /** FLOW-104：把备份恢复回缓存文件（健康检查发现空 provider 时用），返回恢复个数。 */
    private fun restoreProviderCaches(dir: File, relPaths: List<String>): Int {
        var restored = 0
        for (rel in relPaths) {
            val cache = providerCacheFile(dir, rel) ?: continue
            val backup = providerBackupFile(cache)
            // RULE-111：HTML 污染的备份绝不恢复回缓存，清理后等重新拉取。
            if (backup.isFile && isHtmlProviderFile(backup)) {
                backup.delete()
                DiagLog.add(
                    "ENGINE",
                    "RULE-111 provider 缓存备份是 HTML 页面而非规则集，已清理、不恢复：$rel$PROVIDER_CACHE_BACKUP_SUFFIX",
                )
                continue
            }
            if (backup.isFile && backup.length() > 0 && copyProviderCache(backup, cache)) restored++
        }
        return restored
    }

    private fun copyProviderCache(from: File, to: File): Boolean {
        // RULE-111：最后一道闸——HTML 页面永不写入有效缓存 / 备份。
        if (isHtmlProviderFile(from)) return false
        return runCatching {
            to.parentFile?.mkdirs()
            val tmp = File(to.parentFile, to.name + ".tmp")
            from.copyTo(tmp, overwrite = true)
            if (to.exists()) to.delete()
            if (!tmp.renameTo(to)) {
                tmp.copyTo(to, overwrite = true)
                tmp.delete()
            }
            to.isFile && to.length() > 0
        }.getOrDefault(false)
    }

    /**
     * FLOW-104：启动后 provider 健康判定。读 /providers/proxies + /proxies：
     * 空 provider / 全 COMPATIBLE 时显式报错（DiagLog + lastError + 状态降级标注），
     * 并尝试恢复本地缓存后触发空 provider 更新、复核一次；健康时刷新缓存备份并清掉旧告警。
     * 健康状态读不到时只记日志说明未经确认，不伪造正常。
     */
    private fun checkProviderHealth(api: MihomoApiClient) {
        val health = api.fetchProviderHealth()
        if (health.isFailure) {
            DiagLog.add(
                "ENGINE",
                "FLOW-104 provider 健康检查失败：${health.exceptionOrNull()?.message ?: "无响应"}" +
                    "（/providers/proxies 与 /proxies 未读回，可用节点未经确认，不视为已验证就绪）",
            )
            return
        }
        var summary = health.getOrThrow()
        DiagLog.add("ENGINE", "FLOW-104 provider 健康检查：${summary.summary}")
        var warning = providerWarningFor(summary)
        if (warning == null) {
            onProviderHealthy(summary)
            return
        }
        DiagLog.add("ENGINE", "FLOW-104 provider 降级诊断：$warning")
        // 先恢复本地缓存再触发空 provider 更新（DIRECT 拉取 / 重读缓存），复核一次
        val restored = restoreProviderCaches(workDir, lastProviderCachePaths)
        if (restored > 0) {
            DiagLog.add("ENGINE", "FLOW-104 已恢复 $restored 个 provider 本地缓存，触发空 provider 更新后复核")
        }
        summary.emptyProviders.take(8).forEach { name ->
            api.updateProxyProvider(name).onFailure { e ->
                DiagLog.add("ENGINE", "FLOW-104 provider「$name」更新触发失败：${e.message ?: "无响应"}")
            }
        }
        if (restored > 0 || summary.emptyProviders.isNotEmpty()) {
            api.fetchProviderHealth().onSuccess { rechecked ->
                summary = rechecked
                DiagLog.add("ENGINE", "FLOW-104 provider 复核：${summary.summary}")
                warning = providerWarningFor(summary)
            }
        }
        if (warning == null) {
            onProviderHealthy(summary)
        } else {
            lastProviderWarning = warning.orEmpty()
            MihomoRuntime.setError(warning.orEmpty())
            val status = MihomoRuntime.statusText.value
            if (!status.contains("provider 降级")) {
                MihomoRuntime.setStatus("$status · provider 降级（见诊断日志）")
            }
            DiagLog.add("ENGINE", "FLOW-104 provider 仍降级：$warning")
        }
    }

    private fun providerWarningFor(summary: ProviderHealthSummary): String? =
        RuntimeGuardrails.providerHealthWarning(
            activeName = lastConfigSourceLabel.ifBlank { "当前配置" },
            providerCount = maxOf(lastProviderCount, summary.proxyProviders.size),
            usableNodeCount = summary.totalUsableNodes,
            emptyProviders = summary.emptyProviders,
            allCompatibleGroups = summary.allCompatibleGroups,
            hasLocalRealProxies = lastHasLocalRealProxies,
        )

    private fun onProviderHealthy(summary: ProviderHealthSummary) {
        val refreshed = refreshProviderCacheBackups(workDir, lastProviderCachePaths)
        if (refreshed > 0) {
            DiagLog.add("ENGINE", "FLOW-104 provider 健康（可用节点 ${summary.totalUsableNodes}），已刷新 $refreshed 个本地缓存备份")
        }
        if (lastProviderWarning.isNotEmpty()) {
            lastProviderWarning = ""
            MihomoRuntime.setError("")
            MihomoRuntime.setStatus(MihomoRuntime.statusText.value.removeSuffix(" · provider 降级（见诊断日志）"))
        }
    }

    private fun handleUnexpectedExit() {
        val wasActive = active
        active = false
        startGeneration++
        unregisterInterfaceCallback()
        lastStartState = null
        lastStartTunFd = null
        trafficCall?.cancel()
        trafficCall = null
        val code = runCatching { (appProcess ?: rootProcess)?.exitValue() }.getOrNull()
        val detail = collectFailureDetail(workDir)
        val msg = "mihomo 进程已退出${if (code != null) "（exit=$code）" else ""}${if (detail.isNotBlank()) " · $detail" else ""}"
        DiagLog.add("ENGINE", msg)
        appProcess = null
        rootProcess = null
        // PROC-65：主进程已退出时顺带回收可能残留的其它自家实例并清理 pid/api.port，
        // 避免界面显示未连接但端口/TUN 仍被残留占着。watch 线程里不升级 su 授权弹窗。
        reapOwnMihomoProcesses(
            dataDir = workDir.absolutePath,
            pidFile = File(workDir, PID_NAME),
            apiPortFile = File(workDir, API_PORT_NAME),
            useRoot = readPid() > 0,
            escalateToRoot = false,
        )
        MihomoRuntime.setRunning(false)
        MihomoRuntime.setApi(null)
        MihomoRuntime.setError(msg)
        if (wasActive) runCatching { onUnexpectedExit?.invoke() }
    }

    private fun isProcessAlive(): Boolean {
        val p = appProcess ?: rootProcess ?: return false
        return runCatching { p.isAlive }.getOrDefault(false)
    }

    private fun exitReason(): String {
        val p = appProcess ?: rootProcess
        val code = runCatching { p?.exitValue() }.getOrNull()
        val base = if (code != null) "内核进程已退出（exit=$code）" else "内核进程已退出"
        val su = tailOf(File(workDir, SU_LOG_NAME))
        return if (su.isNotBlank()) "$base · su 输出：$su" else base
    }

    private fun collectFailureDetail(dir: File): String {
        val su = tailOf(File(dir, SU_LOG_NAME))
        val log = tailOf(File(dir, LOG_NAME))
        val parts = ArrayList<String>()
        if (su.isNotBlank()) parts.add("su: $su")
        if (log.isNotBlank()) parts.add("mihomo: $log")
        return parts.joinToString(" | ")
    }

    private fun tailOf(file: File, maxLines: Int = 4): String = runCatching {
        if (!file.exists()) {
            ""
        } else {
            file.readLines().filter { it.isNotBlank() }.takeLast(maxLines).joinToString(" / ") { it.take(180) }
        }
    }.getOrDefault("")

    // ------------------------------------------------------------ 停止

    private fun stopInternal(keepError: Boolean = false) {
        val wasRunning = active || appProcess != null || rootProcess != null
        active = false
        // FEAT-193：断开 / 重启先撤 TPROXY 规则再停内核，避免流量被送往
        // 正在退出的 tproxy-port；清理失败如实记日志，下次 Root 连接会重试清理。
        if (MihomoRuntime.tproxyApplied.value) {
            val removed = RootManager.removeTproxy()
            MihomoRuntime.setTproxyApplied(false)
            if (!removed.success) {
                DiagLog.add("ENGINE", "FEAT-193 断开时清理 TPROXY 链未确认：${removed.detail}")
            }
        }
        // TUN-108：停止即注销切网回调并递增代次，已排队的切网重启不得在停止后复活内核；
        // 重连路径（start 内 stopInternal）成功后会重新注册并回填 lastStartState。
        startGeneration++
        unregisterInterfaceCallback()
        lastStartState = null
        lastStartTunFd = null
        watchThread?.interrupt()
        watchThread = null
        trafficCall?.cancel()
        trafficCall = null

        // PROC-65：全量回收自家 libmihomo.so——不止本实例引用的那一个进程，还包括
        // PID 文件指向的 Root 内核与 /proc 扫描到的全部自家残留（反复连接/断开后
        // 可残留多个）。先对应用进程发 destroy（SIGTERM），再由回收逻辑对全部目标
        // TERM → 等待 → KILL（Root 经 su；免 Root 杀不掉的残留升级 su 再试），
        // 回收干净后清理 mihomo.pid 与过期 api.port；仍有残留时保留 pid 文件，
        // 下次 stop()/start() 还能凭它重试，绝不假装已停干净。
        val pidFilePid = readPid()
        val app = appProcess
        if (app != null) runCatching { app.destroy() }
        val reaped = reapOwnMihomoProcesses(
            dataDir = workDir.absolutePath,
            pidFile = File(workDir, PID_NAME),
            apiPortFile = File(workDir, API_PORT_NAME),
            useRoot = rootProcess != null || pidFilePid > 0,
        )
        val root = rootProcess
        if (root != null) {
            // run.sh 以 wait 等待内核子进程：内核被回收后 su 包装进程应自行退出。
            val exited = runCatching { root.waitFor(800, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) {
                if (pidFilePid > 0) runSuQuiet("kill -9 $pidFilePid")
                runCatching { root.destroy() }
            }
            rootProcess = null
        }
        if (app != null) {
            val exited = runCatching { app.waitFor(1000, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) runCatching { app.destroyForcibly() }
            appProcess = null
        }
        if (reaped.remaining.isNotEmpty()) {
            DiagLog.add(
                "ENGINE",
                "PROC-65：仍有自家 libmihomo.so 残留未回收（pid=${reaped.remaining.joinToString(",")}），" +
                    "端口/TUN 可能仍被占用；已保留 mihomo.pid，下次停止/启动将重试回收",
            )
        }
        // FD-123：setApi(null) 会 close 旧客户端（取消 /traffic 等全部请求 + 清空连接池）。
        MihomoRuntime.setApi(null)
        MihomoRuntime.setRunning(false)
        if (!keepError) MihomoRuntime.setError("")
        if (wasRunning && reaped.remaining.isEmpty()) DiagLog.add("ENGINE", "mihomo 内核已停止")
    }

    private fun readPid(): Int = runCatching {
        File(workDir, PID_NAME).readText().trim().toIntOrNull()
    }.getOrNull() ?: 0

    private fun runSuQuiet(command: String) {
        runCatching {
            val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val finished = p.waitFor(2, TimeUnit.SECONDS)
            if (!finished) p.destroy()
        }
    }

    private fun fail(message: String): Boolean {
        DiagLog.add("ENGINE", "启动失败：$message")
        MihomoRuntime.setRunning(false)
        MihomoRuntime.setError(message)
        return false
    }

    /**
     * 预检通过前（尚未停旧隧道）的失败：只记录错误，不把仍在运行的旧隧道
     * 误标为未运行，也不清掉它的控制器 API。
     */
    private fun failBeforeStop(message: String, wasActive: Boolean): Boolean {
        DiagLog.add("ENGINE", "启动失败：$message")
        if (!wasActive) MihomoRuntime.setRunning(false)
        MihomoRuntime.setError(message)
        return false
    }

    // ------------------------------------------------------------ 配置注入

    private fun ensureSecret(): String {
        val file = File(workDir, SECRET_NAME)
        if (file.exists()) {
            val existing = runCatching { file.readText().trim() }.getOrDefault("")
            if (existing.length >= 16) return existing
        }
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val secret = bytes.joinToString("") { "%02x".format(it) }
        workDir.mkdirs()
        runCatching { file.writeText(secret) }
        return secret
    }

    /**
     * 生成运行时配置：
     * - 若 `state.useCustomYaml == true` 且 `filesDir/mihomo/custom_config.yaml` 存在非空，
     *   则以导入的 Clash / Mihomo / Loon 转换后的 YAML 为基础配置（否则回落 [YamlExporter.buildYaml]）；
     * - 无论来源为何，都去掉我们自己管理的顶层段（tun / 端口 / 控制器 / allow-lan / sniffer /
     *   listeners / external-ui* / tunnels / authentication / lan-* / profile 等，见 [stripManagedTopLevelKeys]），
     *   再按当前运行模式与「通用参数 → 高级路由与嗅探」注入实际生效的运行时配置：
     *   控制器 + 随机 secret + 混合端口 + Root tun + sniffer（SNI 辅助规则匹配）+ 可选 geox-url。
     */
    private fun buildRuntimeYaml(state: AppState, secret: String): String {
        val geoIp = state.general.geoIpUrl.trim()
        val asn = state.general.asnUrl.trim()
        val geoOverride = geoIp.isNotEmpty() || asn.isNotEmpty()
        val gfp = YamlExporter.globalFingerprintValue(state.general.globalFingerprint)
        val managedExtra = HashSet<String>()
        if (geoOverride) managedExtra.add("geox-url")
        if (gfp.isNotEmpty()) managedExtra.add("global-client-fingerprint")
        val base: String = if (state.useCustomYaml) {
            val custom = CustomYaml.read(context)
            if (custom.isNotBlank()) {
                val profileName = state.customYamlName.ifBlank { CustomYaml.FILE_NAME }
                DiagLog.add(
                    "ENGINE",
                    "使用自定义 Clash YAML 作为基础配置：$profileName（${custom.toByteArray(Charsets.UTF_8).size} 字节）",
                )
                // v0.3.4 Loon 式「配置壳 + 订阅池」自动合体：
                // iKeLee.lcf 这类带 proxy-providers / 本地节点 <= 2 的分流模板，启动时自动并入订阅池里的真实节点。
                val merged = runCatching { SubscriptionMerger.mergeForState(custom, state, profileName) }.getOrNull()
                if (merged != null && merged.merged) {
                    DiagLog.add("ENGINE", merged.logLine)
                    merged.yaml
                } else {
                    custom
                }
            } else {
                DiagLog.add("ENGINE", "已启用自定义 YAML 但 custom_config.yaml 不存在或为空，回落内置配置（按界面状态生成）")
                YamlExporter.buildYaml(state)
            }
        } else {
            YamlExporter.buildYaml(state)
        }
        // RULE-111：启动前修正 rule-providers 的 URL / format / 缓存 path——
        // GitHub 网页链改 raw 直链（否则下载到 HTML 页面）、.list/.lsr 等文本
        // 规则集补/纠 format: text、缓存 path 后缀与 format 对齐。必须在
        // RuntimeGuardrails 之前做，provider 拉取域名的 DIRECT 规则才能按
        // 修正后的 raw 域名生成。
        val sanitizedProviders = sanitizeRuleProvidersYaml(stripManagedTopLevel(base, managedExtra))
        sanitizedProviders.notes.forEach { note -> DiagLog.add("ENGINE", "RULE-111/114 rule-provider 修正：$note") }
        val body = sanitizedProviders.yaml
        val sb = StringBuilder()
        // v0.3.0：Tailscale 组网（仅启用且校验通过时注入 type: tailscale 出站）
        val tailscaleInjectable = state.tailscale.injectable
        if (tailscaleInjectable) {
            val injected = injectTailscaleProxy(body, state.tailscale)
            sb.append(injected.first.trimEnd())
            if (sb.isNotEmpty()) sb.append("\n")
            DiagLog.add(
                "ENGINE",
                if (injected.second) {
                    "Tailscale 出站已注入：${TailscaleConfig.PROXY_NAME}（hostname=${state.tailscale.hostname.ifBlank { "tsnet 默认" }}；首次访问懒启动可能超时，请多次尝试）"
                } else {
                    "Tailscale 出站未重复注入：${injected.third}"
                }
            )
        } else {
            sb.append(body.trimEnd())
            if (state.tailscale.enabled) {
                DiagLog.add("ENGINE", "Tailscale 已启用但校验未通过（${state.tailscale.validationError() ?: "未知原因"}），未注入 type: tailscale 出站")
            }
        }
        if (sb.isNotEmpty()) sb.append("\n\n")
        sb.append("# ===== 轻羽运行时注入：控制器 / 本地端口 / TUN（mihomo 内核实际生效） =====\n")
        sb.append(externalControllerYamlLine(MihomoRuntime.API_PORT)).append("\n")
        sb.append("secret: ${YamlExporter.yamlStr(secret)}\n")
        // TAKEOVER-70：external-controller-cors 已纳入托管剥离（自定义 YAML 不得放宽），
        // 这里回注锁定值；不写时 mihomo 默认 allow-origins: ['*'] + allow-private-network: true，
        // 剥离后不回注反而会放宽控制器 CORS。
        sb.append("external-controller-cors:\n")
        sb.append("  allow-origins: []\n")
        sb.append("  allow-private-network: false\n")
        val ports = runtimePorts(state.general.wifiHttpPort, state.general.wifiSocks5Port)
        ports.yamlLines.forEach { sb.append(it).append('\n') }
        DiagLog.add("ENGINE", "运行时端口已按通用设置注入：${ports.label}（wifiHttpPort=${state.general.wifiHttpPort} / wifiSocks5Port=${state.general.wifiSocks5Port}）")
        if (gfp.isNotEmpty()) sb.append("global-client-fingerprint: $gfp\n")
        sb.append("allow-lan: ${state.general.allowWifiAccess}\n")
        if (state.general.allowWifiAccess) sb.append("bind-address: \"*\"\n")
        // SEC-42：局域网共享鉴权——自定义 YAML 的 authentication 已被托管剥离，
        // 这里按设置重新注入；日志只记开关状态，绝不记账号密码。
        val lanAuthLines = lanAuthenticationYamlLines(state.general)
        lanAuthLines.forEach { sb.append(it).append('\n') }
        if (state.general.allowWifiAccess) {
            DiagLog.add(
                "ENGINE",
                when {
                    lanAuthLines.isNotEmpty() -> "局域网共享已开启且已注入 authentication 鉴权 + skip-auth-prefixes 回环放行（账号密码不写日志）"
                    state.general.wifiAuthEnabled -> "局域网共享已开启但鉴权账号或密码为空、或账号含冒号，未注入 authentication：同 Wi-Fi 设备可直接使用本机代理"
                    else -> "局域网共享已开启且未开启鉴权：同 Wi-Fi 设备可直接使用本机代理"
                },
            )
        }
        // TUN-108：出站接口治理——真机上 Tailscale 的 tun1 成为默认接口后，mihomo 的
        // auto-detect monitor 会把出站改绑 tun1，provider / ruleset / 节点域名拉取全
        // timeout。每次生成配置都动态重检：锁定真实物理接口（wlan*/eth*/rmnet_* 等）
        // 写顶层 interface-name（provider DIRECT 拉取、direct-nameserver、DIRECT 出站
        // 共用默认拨号接口），Root TUN 再写 tun.exclude-interface 排除现存虚拟接口并
        // 关闭 auto-detect，禁止 monitor 改绑虚拟接口；检测不到物理接口时不写假值、
        // 回落 auto-detect。自定义 YAML 的 interface-name 已被托管剥离，不会冲突。
        val outboundPlan = detectOutboundInterfacePlan()
        pendingOutboundPlan = outboundPlan
        outboundPlan.topLevelYamlLines().forEach { sb.append(it).append('\n') }
        DiagLog.add(
            "ENGINE",
            "TUN-108 出站接口：物理接口=${outboundPlan.physicalInterface ?: "未检测到（不写 interface-name，回落 auto-detect）"}" +
                "；排除虚拟接口=${outboundPlan.excludedVirtualInterfaces.joinToString(",").ifBlank { "无" }}" +
                "；tun auto-detect-interface=${outboundPlan.autoDetectInterface}",
        )
        if (state.runMode == RunMode.ROOT && state.rootOpts.tproxy) {
            // FEAT-193：TPROXY 与 TUN 互斥——开启 TPROXY 时不启用 tun，
            // 写 tproxy-port 监听，流量由 iptables QINGYU_TPROXY 链送入；
            // 分应用代理（tun include/exclude-package）在 TPROXY 下不适用。
            sb.append("# FEAT-193 TPROXY 透明代理（IPv4）：与 /dev/tun 互斥，tun 不启用\n")
            sb.append("tun:\n")
            sb.append("  enable: false\n")
            sb.append("tproxy-port: ${MihomoRuntime.TPROXY_PORT}\n")
            DiagLog.add(
                "ENGINE",
                "FEAT-193 运行时配置：tproxy-port ${MihomoRuntime.TPROXY_PORT} 已写入，tun enable=false（TPROXY/TUN 互斥）",
            )
        } else if (state.runMode == RunMode.ROOT) {
            // 保留自定义 YAML 里原有的 exclude-package，并强制补入轻羽自身包名（防自断联）
            // AUDIT：Root TUN 同样遵守「分应用代理」三态（PerAppProxyStore），与免 Root VpnService 同源规划；
            // 修改后需重新连接才会重新生成配置（与分应用代理页提示一致）。
            val perAppPlan = PerAppProxyStore.resolvePlan(
                config = PerAppProxyStore.load(context),
                configured = PerAppProxyStore.isConfigured(context),
                legacyBypassPackages = state.appBypass.entries
                    .filter { it.value }
                    .mapNotNull { LEGACY_BYPASS_PACKAGES[it.key] },
                selfPackage = RuntimeGuardrails.SELF_PACKAGE,
            )
            val tunPackages = PerAppProxyStore.tunPackages(
                plan = perAppPlan,
                customExcludePackages = RuntimeGuardrails.extractTunExcludePackages(base),
                selfPackage = RuntimeGuardrails.SELF_PACKAGE,
            )
            if (perAppPlan.emptyProxyOnly) {
                DiagLog.add("ENGINE", "分应用代理为「仅代理勾选」但最终没有可代理的应用，Root TUN 已回退为全部走代理（自身除外）")
            }
            val hijack = state.general.hijackDns.split(Regex("[,\\n]+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { if (it == "*:53") "any:53" else it }
                .ifEmpty { listOf("any:53") }
            val bypass = state.general.bypassTun.split(Regex("[,\\n]+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            sb.append("tun:\n")
            sb.append("  enable: true\n")
            sb.append("  stack: mixed\n")
            sb.append("  auto-route: ${state.general.tunAutoRoute}\n")
            if (!state.general.tunAutoRoute) sb.append("  # 不作为默认路由（Loon 同名选项）：不接管系统默认路由，部分流量不会进入 TUN\n")
            // TUN-108：已锁定物理接口时 auto-detect-interface: false（防 monitor 改绑
            // tun1 等虚拟接口）+ exclude-interface 排除现存虚拟接口；未检测到物理
            // 接口时保持 auto-detect-interface: true 兜底。见 OutboundInterfacePlan。
            outboundPlan.tunYamlLines().forEach { sb.append(it).append('\n') }
            sb.append("  dns-hijack:\n")
            hijack.forEach { sb.append("    - ${YamlExporter.yamlStr(it)}\n") }
            if (bypass.isNotEmpty()) {
                sb.append("  route-exclude-address:\n")
                bypass.forEach { sb.append("    - ${YamlExporter.yamlStr(it)}\n") }
            }
            // v0.3.2 防自断联：轻羽自身永远不进 TUN（否则节点不通时会把远程诊断 / 更新下载一起黑洞）
            if (tunPackages.include.isNotEmpty()) {
                sb.append("  # 分应用代理：仅代理勾选（白名单），轻羽自身不在白名单内\n")
                sb.append("  include-package:\n")
                tunPackages.include.forEach { sb.append("    - ${YamlExporter.yamlStr(it)}\n") }
            } else {
                sb.append("  exclude-package:\n")
                tunPackages.exclude.forEach { sb.append("    - ${YamlExporter.yamlStr(it)}\n") }
            }
            DiagLog.add(
                "ENGINE",
                if (tunPackages.include.isNotEmpty()) {
                    "Root TUN 分应用代理：include-package ${tunPackages.include.size} 个应用（白名单）"
                } else {
                    "Root TUN 分应用代理：exclude-package ${tunPackages.exclude.size} 个应用（含自身）"
                },
            )
        } else {
            sb.append("# 免 Root：不启用 tun（官方 Android 二进制在非 Root 下无法读取 /data/system/packages.xml 构建 TUN 规则）；\n")
            sb.append("# 本机代理监听 ${ports.label}（开启局域网共享时对外网卡可访问）。\n")
        }
        if (state.general.sniSniffing) {
            sb.append("# ===== 轻羽运行时注入：SNI 辅助规则匹配（sniffer） =====\n")
            sb.append("sniffer:\n")
            sb.append("  enable: true\n")
            sb.append("  parse-pure-ip: true\n")
            sb.append("  sniff:\n")
            sb.append("    TLS:\n")
            sb.append("      ports: [443, 8443]\n")
            sb.append("    HTTP:\n")
            sb.append("      ports: [80, 8080-8880]\n")
        }
        if (geoOverride) {
            sb.append("# ===== 轻羽运行时注入：GeoIP / ASN 数据库（geox-url） =====\n")
            sb.append("geox-url:\n")
            if (geoIp.isNotEmpty()) sb.append("  mmdb: ${YamlExporter.yamlStr(geoIp)}\n")
            if (asn.isNotEmpty()) sb.append("  asn: ${YamlExporter.yamlStr(asn)}\n")
        }
        if (tailscaleInjectable) {
            sb.append("# Tailscale MagicDNS（可选）：如需解析 tailnet 内域名，可在 dns.nameserver 中追加 ts://${TailscaleConfig.PROXY_NAME}（mihomo ts:// 上游）\n")
        }
        // v0.3.2 运行时护栏（内置配置与自定义 YAML 档案都必经）：
        // 1. tun.exclude-package 强制包含 cc.tanin.qingyu；2. rules 顶部置顶中继域名的 DIRECT 保底规则。
        val guarded = RuntimeGuardrails.applyRuntimeGuardrails(sb.toString(), RuntimeGuardrails.SELF_PACKAGE, state.remoteRelayUrl)
        DiagLog.add(
            "ENGINE",
            "防呆护栏已注入：tun.exclude-package 含 ${RuntimeGuardrails.SELF_PACKAGE}；保底直连规则置顶 ${RuntimeGuardrails.relayDirectRules(state.remoteRelayUrl).joinToString(" | ")}；" +
                "FLOW-104 provider 已强制 proxy: DIRECT 拉取（拉取域名 DIRECT 规则 ${RuntimeGuardrails.providerDirectRules(guarded).size} 条、本地缓存 path 与 bootstrap 显式 IP 已补齐）"
        )
        // v0.3.8：Android 没有 /etc/resolv.conf——dns 段里的 system / 缺失 default-nameserver / 缺失 dns 段
        // 都会让 Go 内核报「failed to read /etc/resolv.conf」，这里统一改成显式 IP / DoH 兜底。
        val dnsFixed = AndroidDns.ensureAndroidSafe(
            yaml = guarded,
            fallback = state.dns.fallback,
            fakeIp = state.dns.mode != "redir-host",
            ipv6 = state.general.ipMode != "v4-only",
        )
        dnsFixed.notes.forEach { note -> DiagLog.add("ENGINE", "Android DNS 兜底：$note") }
        return dnsFixed.yaml
    }

    /**
     * 向基础 YAML 注入 `type: tailscale` 出站（名称 [TailscaleConfig.PROXY_NAME]）。
     * 返回（新 YAML, 是否注入, 备注）；基础 YAML 已存在同名出站时不重复注入。
     */
    private fun injectTailscaleProxy(yaml: String, ts: TailscaleConfig): Triple<String, Boolean, String> =
        injectTailscaleProxyYaml(yaml, ts)

    /** 旧入口名保留为委托：纯逻辑已抽到同文件顶层 [stripManagedTopLevelKeys] 以便单测。 */
    private fun stripManagedTopLevel(yaml: String, extraManaged: Set<String> = emptySet()): String =
        stripManagedTopLevelKeys(yaml, extraManaged)

    // ------------------------------------------------------------ TUN-108 出站接口

    /**
     * TUN-108：动态检测当前真实物理出站接口与现存虚拟接口，生成 [OutboundInterfacePlan]。
     *
     * 数据源合并两路：[NetworkInterface] 枚举（接口名 / up / virtual / loopback）+
     * [ConnectivityManager]（每个 Network 的 transport、validated、LinkProperties 接口名）。
     * 默认网络是 VPN（如 Tailscale tun1）时，靠 allNetworks 里的 Wi-Fi / 蜂窝
     * transport + validated 扫描真实物理网络（underlyingNetworks 是隐藏 API 不可用）；
     * 任一路读不到都不阻塞启动，纯选择逻辑见 [planOutboundInterface]（可单测）。
     */
    private fun detectOutboundInterfacePlan(): OutboundInterfacePlan {
        val byName = LinkedHashMap<String, OutboundInterfaceCandidate>()
        runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .forEach { ni ->
                val name = runCatching { ni.name }.getOrNull()?.trim().orEmpty()
                if (name.isEmpty()) return@forEach
                byName[name] = OutboundInterfaceCandidate(
                    name = name,
                    isUp = runCatching { ni.isUp }.getOrDefault(false),
                    isVirtual = runCatching { ni.isVirtual }.getOrDefault(false),
                    isLoopback = runCatching { ni.isLoopback }.getOrDefault(false),
                )
            }
        val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        if (cm != null) {
            val activeNetwork = runCatching { cm.activeNetwork }.getOrNull()
            // 默认网络为 VPN 时，真实物理网络仍在 allNetworks 里，靠 transport +
            // validated 区分（VPN 的 underlying 物理网络通常 validated，闲置 Wi-Fi 不）。
            val networks = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
            for (network in networks) {
                val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: continue
                val iface = runCatching { cm.getLinkProperties(network)?.interfaceName }
                    .getOrNull()?.trim().orEmpty()
                if (iface.isEmpty()) continue
                val isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                val transportRank = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 1
                    isVpn -> 3
                    else -> 2
                }
                val existing = byName[iface]
                byName[iface] = OutboundInterfaceCandidate(
                    name = iface,
                    // ConnectivityManager 报告的网络视为可用，即使枚举里 isUp 读不到。
                    isUp = true,
                    isVirtual = (existing?.isVirtual ?: false) || isVpn,
                    isLoopback = existing?.isLoopback ?: false,
                    transportRank = transportRank,
                    isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    isPreferredNetwork = !isVpn && network == activeNetwork,
                )
            }
        }
        return planOutboundInterface(byName.values)
    }

    /**
     * TUN-108：监听 Wi-Fi / 蜂窝 / 以太网物理网络变化。切网后防抖重检接口，
     * 物理接口与已生效计划不同时带最新 state 重启内核，刷新 interface-name 与
     * tun.exclude-interface；接口没变（注册时立即回调、VPN 内部变化等）不重启。
     * 与 QingyuVpnService 的默认网络重连并存：谁先完成重启都会更新 applied 计划 /
     * 递增代次，另一路核对后自动放弃，不重复重启、不在用户停止后复活。
     */
    private fun registerInterfaceCallback() {
        if (interfaceCallback != null) return
        val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = scheduleInterfaceRefresh()
            override fun onLost(network: Network) = scheduleInterfaceRefresh()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                scheduleInterfaceRefresh()
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runCatching { cm.registerNetworkCallback(request, cb) }
            .onSuccess { interfaceCallback = cb }
            .onFailure {
                DiagLog.add("ENGINE", "TUN-108 物理网络监听注册失败：${it.message ?: "未知错误"}（切网后靠下次启动重检接口）")
            }
    }

    private fun unregisterInterfaceCallback() {
        val cb = interfaceCallback ?: return
        interfaceCallback = null
        runCatching {
            context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        }
    }

    private fun scheduleInterfaceRefresh() {
        if (!active) return
        if (!interfaceRefreshScheduled.compareAndSet(false, true)) return
        val generation = startGeneration
        val t = Thread({
            try {
                // 防抖：切网瞬间接口可能短暂消失 / 抖动，等链路稳定再重检。
                Thread.sleep(INTERFACE_REFRESH_DEBOUNCE_MS)
                if (!active || generation != startGeneration) return@Thread
                val detected = detectOutboundInterfacePlan()
                if (!shouldRefreshOutboundInterface(appliedOutboundPlan, detected)) return@Thread
                DiagLog.add(
                    "ENGINE",
                    "TUN-108 物理网络已切换：出站接口 ${appliedOutboundPlan?.physicalInterface ?: "未锁定"} → " +
                        "${detected.physicalInterface}，重启内核刷新 interface-name / exclude-interface",
                )
                restartForInterfaceChange(generation)
            } catch (e: InterruptedException) {
                // 线程被中断（停止 / 重连路径）：放弃本次刷新。
            } finally {
                interfaceRefreshScheduled.set(false)
            }
        }, "qingyu-interface-refresh")
        t.isDaemon = true
        t.start()
    }

    /**
     * TUN-108：切网重启的串行入口。与 stop() 共用同一把锁并核对代次：
     * 用户停止先完成时代次已变、直接放弃；重启先完成时随后 stop() 会停掉新实例。
     * 必须在独立线程调用——start() 内的 stopInternal 会中断 watch 线程。
     */
    @Synchronized
    private fun restartForInterfaceChange(generation: Int) {
        if (!active || generation != startGeneration) return
        val state = lastStartState ?: return
        val ok = start(state, lastStartTunFd)
        if (!ok) {
            DiagLog.add("ENGINE", "TUN-108 切网刷新重启失败：${MihomoRuntime.lastError.value}（见上方启动失败日志）")
        }
    }

    companion object {
        /** 旧版示例绕过开关（AppState.appBypass）的 id 到包名，与 QingyuVpnService 的 bypassPackages 一致。 */
        private val LEGACY_BYPASS_PACKAGES = mapOf(
            "wechat" to "com.tencent.mm",
            "amap" to "com.autonavi.minimap",
            "chrome" to "com.android.chrome",
            "telegram" to "org.telegram.messenger",
            "youtube" to "com.google.android.youtube",
        )

        const val WORK_DIR = "mihomo"
        const val CONFIG_NAME = "config.yaml"
        const val CANDIDATE_NAME = "config.yaml.candidate"
        const val SECRET_NAME = "controller.secret"
        const val PID_NAME = "mihomo.pid"
        const val LOG_NAME = "mihomo.log"
        const val SU_LOG_NAME = "su.log"
        const val RUN_SCRIPT_NAME = "run.sh"
        /** v0.3.12：写给 Root 守护的本机代理端口文件（守护 resolve_proxy_port 读取）。 */
        const val PROXY_PORT_NAME = "proxy.port"
        /** CTRL-56：本次实际控制器端口落盘文件（filesDir/mihomo/api.port，默认 9090、冲突时为切换后的空闲端口）。 */
        const val API_PORT_NAME = "api.port"
        /** FLOW-104：provider 本地缓存备份后缀（与缓存同目录，拉取失败时恢复）。 */
        private const val PROVIDER_CACHE_BACKUP_SUFFIX = ".qingyu-bak"
        /** TUN-108：物理网络切换后重检接口的防抖等待。 */
        private const val INTERFACE_REFRESH_DEBOUNCE_MS = 1_500L
        private const val PRECHECK_TIMEOUT_MS = 10_000L
        private const val ROOT_PRECHECK_TIMEOUT_MS = 15_000L
        private const val PRECHECK_OUTPUT_LIMIT = 12_000
    }
}

/**
 * TUN-108：一个候选网络接口的检测快照（纯数据，可单测）。
 *
 * [transportRank] 来自 ConnectivityManager：0 = Wi-Fi / 以太网，1 = 蜂窝，
 * 2 = 其它物理 transport，3 = 未知（仅接口枚举）或 VPN。
 * [isPreferredNetwork] 表示该接口是当前默认物理网络，或默认 VPN 的 underlying 网络。
 */
internal data class OutboundInterfaceCandidate(
    val name: String,
    val isUp: Boolean = true,
    val isVirtual: Boolean = false,
    val isLoopback: Boolean = false,
    val transportRank: Int = 3,
    val isValidated: Boolean = false,
    val isPreferredNetwork: Boolean = false,
)

/**
 * TUN-108：出站接口计划——锁定的真实物理接口 + 要排除的现存虚拟接口。
 *
 * [physicalInterface] 非空时写顶层 `interface-name` 锁定默认拨号接口，并把
 * tun 的 auto-detect 关掉，禁止 mihomo monitor 把出站改绑到 tun1 等虚拟接口；
 * 为空时不写假值、回落 auto-detect。虚拟接口名单写入 `tun.exclude-interface`
 * （mihomo 支持字段：排除这些接口的路由），绝不把它们选作出站。
 */
internal data class OutboundInterfacePlan(
    val physicalInterface: String?,
    val excludedVirtualInterfaces: List<String>,
) {
    val autoDetectInterface: Boolean get() = physicalInterface == null

    /** 顶层 YAML 行：仅检测到真实物理接口时写 `interface-name`。 */
    fun topLevelYamlLines(): List<String> =
        physicalInterface?.let { listOf("interface-name: ${YamlExporter.yamlStr(it)}") } ?: emptyList()

    /** tun 段 YAML 行（两空格缩进）：auto-detect 开关 + 虚拟接口排除名单。 */
    fun tunYamlLines(): List<String> {
        val lines = ArrayList<String>()
        if (autoDetectInterface) {
            lines.add("  auto-detect-interface: true")
        } else {
            lines.add("  auto-detect-interface: false")
        }
        if (excludedVirtualInterfaces.isNotEmpty()) {
            lines.add("  exclude-interface:")
            excludedVirtualInterfaces.forEach { lines.add("    - ${YamlExporter.yamlStr(it)}") }
        }
        return lines
    }
}

/** TUN-108：虚拟接口名前缀（tun/tap/tailscale/wg/ppp/dummy/meta/utun/vpn）+ 回环 lo。 */
private val VIRTUAL_INTERFACE_PREFIXES = listOf(
    "tun", "tap", "tailscale", "wg", "ppp", "dummy", "meta", "utun", "vpn",
)

/** 接口名只允许字母数字与 `_.-`，防异常名称注入 YAML / 配置。 */
private val INTERFACE_NAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*$")

internal fun isVirtualInterfaceName(name: String): Boolean {
    val lower = name.trim().lowercase(Locale.ROOT)
    if (lower == "lo") return true
    return VIRTUAL_INTERFACE_PREFIXES.any { lower.startsWith(it) }
}

/** 物理接口名前缀优先级：wlan 最先，其次以太网、蜂窝（rmnet/ccmni/wwan），未知物理名最后。 */
private fun physicalInterfacePrefixRank(name: String): Int {
    val lower = name.lowercase(Locale.ROOT)
    return when {
        lower.startsWith("wlan") -> 0
        lower.startsWith("eth") || lower.startsWith("en") -> 1
        lower.startsWith("rmnet") -> 2
        lower.startsWith("ccmni") || lower.startsWith("wwan") -> 3
        else -> 4
    }
}

/**
 * TUN-108：从候选接口生成出站计划（纯函数，可单测）。
 *
 * - 排除名单：现存虚拟接口（虚拟名前缀 / [OutboundInterfaceCandidate.isVirtual] /
 *   loopback），去重排序；名称不合法的直接丢弃。
 * - 物理接口：在 up、非虚拟、名称合法的候选里选——优先默认 / underlying 物理网络，
 *   其次 validated，再按 transport（Wi-Fi / 以太网 > 蜂窝 > 其它 > 未知）与
 *   接口名前缀（wlan > eth/en > rmnet/ccmni/wwan）排序；一个都没有时返回 null，
 *   调用方不写 interface-name、回落 auto-detect，绝不写假值。
 */
internal fun planOutboundInterface(candidates: Collection<OutboundInterfaceCandidate>): OutboundInterfacePlan {
    val valid = candidates.filter { INTERFACE_NAME_REGEX.matches(it.name.trim()) }
        .map { it.copy(name = it.name.trim()) }
    val excluded = valid
        .filter { it.isVirtual || it.isLoopback || isVirtualInterfaceName(it.name) }
        .map { it.name }
        .distinct()
        .sorted()
    val physical = valid
        .filter { it.isUp && !it.isVirtual && !it.isLoopback && !isVirtualInterfaceName(it.name) }
        .sortedWith(
            compareByDescending<OutboundInterfaceCandidate> { it.isPreferredNetwork }
                .thenByDescending { it.isValidated }
                .thenBy { it.transportRank }
                .thenBy { physicalInterfacePrefixRank(it.name) }
                .thenBy { it.name },
        )
        .firstOrNull()
        ?.name
    return OutboundInterfacePlan(
        physicalInterface = physical,
        excludedVirtualInterfaces = excluded,
    )
}

/**
 * TUN-108：切网后是否需要重启刷新绑定（纯函数，可单测）。
 * 仅当新检测到真实物理接口且与已生效计划不同才刷新；检测不到物理接口
 * （飞行模式等）时不重启、不回落到可能绑虚拟接口的 auto-detect 配置。
 */
internal fun shouldRefreshOutboundInterface(
    applied: OutboundInterfacePlan?,
    detected: OutboundInterfacePlan,
): Boolean {
    val next = detected.physicalInterface ?: return false
    return next != applied?.physicalInterface
}

/**
 * SEC-42 / SEC-44：局域网共享（allow-lan）鉴权的运行时 YAML 行（纯函数，可单测）。
 *
 * 仅当 allowWifiAccess && wifiAuthEnabled 且账号、密码均非空白时才注入
 * `authentication: ["user:pass"]`（经 [YamlExporter.yamlStr] 转义，密码含引号 / 反斜杠也安全），
 * 并同步注入 `skip-auth-prefixes: ["127.0.0.1/8", "::1/128"]` 放行回环——否则 authentication
 * 会同时拦截 127.0.0.1，导致 App SmartHttp 与 Root 守护兜底吃 407（SEC-44）。
 * 任一条件不满足返回空列表——关闭鉴权或账号密码不完整都不输出 authentication，
 * 保持原有无鉴权行为（风险由设置页文案与 DiagLog 提示）。
 * 账号首尾空白会被去掉；冒号是 user:pass 分隔符，账号 trim 后含冒号时拒绝注入，
 * 并记录不含密码的警告日志（SEC-44）。
 */
internal fun lanAuthenticationYamlLines(general: GeneralConfig): List<String> {
    if (!general.allowWifiAccess || !general.wifiAuthEnabled) return emptyList()
    val user = general.wifiAuthUser.trim()
    val pass = general.wifiAuthPass.trim()
    if (user.isBlank() || pass.isBlank()) return emptyList()
    if (':' in user) {
        DiagLog.add("ENGINE", "警告：局域网鉴权账号含冒号（user:pass 分隔符），已拒绝注入 authentication，请修改账号后重试（密码不写日志）")
        return emptyList()
    }
    return listOf(
        "authentication: [${YamlExporter.yamlStr("$user:$pass")}]",
        "skip-auth-prefixes: [\"127.0.0.1/8\", \"::1/128\"]",
    )
}

/**
 * S-03：剥离基础 YAML 里由轻羽运行时统一管理的顶层键，返回剥离后的 YAML。
 *
 * 托管集合除原有的 tun / 端口 / 控制器 / allow-lan / sniffer 外，扩容覆盖
 * listeners、external-doh-server、external-ui、external-ui-url、external-ui-name、
 * tunnels、authentication、skip-auth-prefixes、lan-allowed-ips、lan-disallowed-ips、
 * interface-name、routing-mark、experimental；TAKEOVER-70 再纳入
 * external-controller-cors，避免自定义 YAML 放宽控制器 CORS（运行时回注锁定值，
 * 见 buildRuntimeYaml）；profile 按 CFG-27 策略仅保留 store-selected/store-fake-ip；[extraManaged] 再叠加
 * 调用方按状态决定的键（如 geox-url、global-client-fingerprint）。
 *
 * 只按顶层键名精确匹配：hosts、proxies、dns、rules
 * 等用户配置一律保留，嵌套的同名键也不受影响。被剥掉的键（去重、按出现顺序）
 * 写进 [DiagLog]，方便诊断页核对自定义 YAML 到底被托管了什么。
 */
internal fun stripManagedTopLevelKeys(yaml: String, extraManaged: Set<String> = emptySet()): String {
    val managed = setOf(
        "tun", "external-controller", "secret", "mixed-port", "allow-lan", "bind-address", "tproxy-port",
        "port", "socks-port", "redir-port", "external-controller-tls", "external-controller-unix", "external-controller-pipe",
        "external-controller-cors",
        "sniffer",
        "listeners", "external-doh-server", "external-ui", "external-ui-url", "external-ui-name",
        "tunnels", "authentication", "skip-auth-prefixes", "lan-allowed-ips", "lan-disallowed-ips",
        "interface-name", "routing-mark", "experimental",
    ) + extraManaged
    // CFG-27 profile 策略：只保留 mihomo 合法且无害的 store-selected / store-fake-ip，
    // 其余 profile 子键（如 tracing）剥离；有剥离时在 DiagLog 记录 profile。
    val profileAllowed = setOf("store-selected", "store-fake-ip")
    val out = ArrayList<String>()
    val stripped = LinkedHashSet<String>()
    var skipping = false
    var inProfile = false
    var profileKept = ArrayList<String>()
    var profileDropped = false
    fun flushProfile() {
        if (!inProfile) return
        if (profileKept.isNotEmpty()) {
            out.add("profile:")
            out.addAll(profileKept)
        }
        if (profileDropped || profileKept.isEmpty()) stripped.add("profile")
        inProfile = false
        profileKept = ArrayList()
        profileDropped = false
    }
    val topKey = Regex("""^["']?([A-Za-z0-9_-]+)["']?\s*:\s*(.*)$""")
    val subKey = Regex("""^\s+["']?([A-Za-z0-9_-]+)["']?\s*:\s*(\S.*)?$""")
    for (line in yaml.split('\n')) {
        val m = topKey.find(line)
        if (m != null) {
            flushProfile()
            val key = m.groupValues[1]
            if (key == "profile") {
                inProfile = true
                skipping = false
                val inline = m.groupValues[2].trim()
                if (inline.startsWith("{")) {
                    // 流式 profile: {store-selected: true, tracing: true}
                    val inner = inline.removePrefix("{").substringBeforeLast("}")
                    for (item in splitFlowItems(inner)) {
                        val kv = item.split(":", limit = 2)
                        val sub = kv[0].trim().trim('"', '\'')
                        if (sub in profileAllowed && kv.size == 2) {
                            profileKept.add("  $sub: ${kv[1].trim()}")
                        } else {
                            profileDropped = true
                        }
                    }
                    flushProfile()
                } else if (inline.isNotEmpty() && !inline.startsWith("#")) {
                    profileDropped = true
                    flushProfile()
                }
                continue
            }
            skipping = key in managed
            if (skipping) {
                stripped.add(key)
                continue
            }
        } else if (inProfile) {
            if (line.trim() == "---" || line.trim() == "...") {
                flushProfile()
            } else {
                val sub = subKey.find(line)
                if (sub != null && sub.groupValues[1] in profileAllowed && sub.groupValues[2].isNotBlank()) {
                    profileKept.add("  ${sub.groupValues[1]}: ${sub.groupValues[2].trim()}")
                } else if (line.isNotBlank()) {
                    profileDropped = true
                }
                continue
            }
        } else if (skipping) {
            // 顶层映射里非键行都是上一键的值（缩进块、顶格列表项、流式集合续行等），
            // 直到下一个顶层键或文档分隔符为止都属于被剥段落。
            if (line.trim() == "---" || line.trim() == "...") {
                skipping = false
            } else {
                continue
            }
        }
        out.add(line)
    }
    flushProfile()
    if (stripped.isNotEmpty()) {
        DiagLog.add(
            "ENGINE",
            "基础 YAML 托管顶层键已剥离：${stripped.joinToString("、")}（由轻羽运行时统一注入/管理；profile 仅保留 store-selected/store-fake-ip）",
        )
    }
    return out.joinToString("\n")
}

/**
 * RULE-111：provider 内容是否为 HTML 页面。忽略 BOM / 前导空白与大小写，
 * 只看前部内容（调用方传头部片段）：前部出现 `<!doctype html` 或 `<html`
 * 即判定为网页（GitHub 网页链、重定向落地页、挑战页等），绝不能当规则集
 * 写入 / 复用缓存。正常 yaml（payload:）与文本规则列表（DOMAIN-SUFFIX,...）
 * 前部不会出现这两个标记，不误报。
 */
internal fun isHtmlProviderContent(head: String?): Boolean {
    if (head.isNullOrEmpty()) return false
    val probe = head.trimStart { it.isWhitespace() || it == '\uFEFF' }
        .take(2048)
        .lowercase(Locale.US)
    return probe.contains("<!doctype html") || probe.contains("<html")
}

/** RULE-111：只读文件头部判定 provider 缓存是否已被 HTML 页面污染。 */
internal fun isHtmlProviderFile(file: File): Boolean = runCatching {
    if (!file.isFile || file.length() == 0L) return@runCatching false
    file.inputStream().use { input ->
        val buf = ByteArray(2048)
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        total > 0 && isHtmlProviderContent(String(buf, 0, total, Charsets.UTF_8))
    }
}.getOrDefault(false)

/** RULE-114：运行时 YAML 中一个 rule-provider 的名称 / URL / 缓存 path（供缓存清理告警定位）。 */
internal data class RuleProviderCacheEntry(
    val name: String,
    val url: String,
    val path: String,
    val type: String = "",
    val format: String = "",
    /** UA-134：provider 自动更新间隔（秒）；0 / 缺失表示未声明，调用方按默认间隔处理。 */
    val intervalSeconds: Long = 0,
)

/**
 * RULE-114：解析顶层 `rule-providers:` 段的块式与流式条目，取 name / url / path。
 * 只做缓存清理所需的最小解析；解析不到的条目跳过（ruleset/ 目录扫描仍兜底）。
 */
internal fun ruleProviderCacheEntries(yaml: String): List<RuleProviderCacheEntry> {
    val lines = yaml.split('\n')
    val sectionStart = lines.indexOfFirst { Regex("""^rule-providers\s*:""").containsMatchIn(it) }
    if (sectionStart < 0) return emptyList()
    var sectionEnd = lines.size
    for (i in sectionStart + 1 until lines.size) {
        val line = lines[i]
        if (Regex("""^[A-Za-z0-9_-]+\s*:""").containsMatchIn(line) ||
            line.trim() == "---" || line.trim() == "..."
        ) {
            sectionEnd = i
            break
        }
    }
    fun unquote(value: String): String = value.trim().trim('"', '\'').trim()
    val entries = ArrayList<RuleProviderCacheEntry>()
    var entryIndent = -1
    for (i in sectionStart + 1 until sectionEnd) {
        val line = lines[i]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        entryIndent = line.length - line.trimStart().length
        break
    }
    if (entryIndent <= 0) return emptyList()
    val entryHeader = Regex("""^(\s+)(.+?):\s*(\{.*)?$""")
    val fieldLine = Regex("""^(\s+)([A-Za-z0-9_-]+)\s*:\s*(.*?)\s*$""")
    var name = ""
    var url = ""
    var path = ""
    var type = ""
    var format = ""
    var intervalSeconds = 0L
    var fieldIndent = -1
    fun flush() {
        if (name.isNotEmpty() && path.isNotEmpty()) {
            entries.add(RuleProviderCacheEntry(name, url, path, type, format, intervalSeconds))
        }
        name = ""; url = ""; path = ""; type = ""; format = ""; intervalSeconds = 0L; fieldIndent = -1
    }
    for (i in sectionStart + 1 until sectionEnd) {
        val line = lines[i]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        val indent = line.length - line.trimStart().length
        if (indent == entryIndent && !line.trimStart().startsWith("-")) {
            val header = entryHeader.find(line) ?: continue
            flush()
            name = unquote(header.groupValues[2])
            val flow = header.groupValues[3]
            if (flow.isNotEmpty()) {
                url = unquote(
                    Regex("""url\s*:\s*("[^"]*"|'[^']*'|[^,}]+)""").find(flow)?.groupValues?.get(1).orEmpty(),
                )
                path = unquote(
                    Regex("""path\s*:\s*("[^"]*"|'[^']*'|[^,}]+)""").find(flow)?.groupValues?.get(1).orEmpty(),
                )
                type = unquote(
                    Regex("""type\s*:\s*("[^"]*"|'[^']*'|[^,}]+)""").find(flow)?.groupValues?.get(1).orEmpty(),
                )
                format = unquote(
                    Regex("""format\s*:\s*("[^"]*"|'[^']*'|[^,}]+)""").find(flow)?.groupValues?.get(1).orEmpty(),
                )
                intervalSeconds = Regex("""interval\s*:\s*([0-9]+)""")
                    .find(flow)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            }
            continue
        }
        if (name.isEmpty()) continue
        val m = fieldLine.find(line) ?: continue
        if (fieldIndent < 0) fieldIndent = m.groupValues[1].length
        if (m.groupValues[1].length != fieldIndent) continue
        when (m.groupValues[2].lowercase(Locale.US)) {
            "url" -> url = unquote(m.groupValues[3])
            "path" -> path = unquote(m.groupValues[3])
            "type" -> type = unquote(m.groupValues[3])
            "format" -> format = unquote(m.groupValues[3])
            "interval" -> intervalSeconds = unquote(m.groupValues[3]).toLongOrNull() ?: 0L
        }
    }
    flush()
    return entries
}

/**
 * RULE-114 / RULE-127：启动内核前预处理 rule-provider 缓存。
 * 覆盖两类文件：当前配置 rule-providers 的缓存 path，以及工作目录
 * `ruleset/` 下的全部已有文件（含不在当前配置里的孤儿缓存与 .qingyu-bak 备份）。
 * 头部（忽略 BOM / 空白 / 大小写）含 `<!doctype html` 或 `<html` 的文件
 * 立即删除不留盘，每个被删文件返回一行告警，含 provider 名称与脱敏 URL
 * （不含查询参数敏感值），由调用方写诊断日志。
 * 非 HTML 的文本规则缓存再过滤 USER-AGENT, 开头的规则行（mihomo 不支持
 * 该类型，见 [YamlExporter.filterUserAgentRuleLines]），全部文件处理完
 * 只返回一行跳过计数汇总；二进制缓存（.mrs 等）不读不改。
 * 路径逃出工作目录（绝对路径 / ../）的条目一律拒绝，防越界删除。
 */
internal fun cleanHtmlRuleProviderCaches(workDir: File, yaml: String): List<String> {
    val base = runCatching { workDir.canonicalFile }.getOrNull() ?: return emptyList()
    fun resolveInside(relPath: String): File? {
        val rel = relPath.trim().removePrefix("./")
        if (rel.isBlank() || rel.contains("://")) return null
        val file = runCatching {
            if (File(rel).isAbsolute) File(rel).canonicalFile else File(base, rel).canonicalFile
        }.getOrNull() ?: return null
        return if (file.path.startsWith(base.path + File.separator)) file else null
    }
    val byFile = LinkedHashMap<File, RuleProviderCacheEntry?>()
    for (entry in ruleProviderCacheEntries(yaml)) {
        val file = resolveInside(entry.path) ?: continue
        if (file !in byFile) byFile[file] = entry
    }
    val rulesetDir = File(base, "ruleset")
    if (rulesetDir.isDirectory) {
        rulesetDir.walkTopDown().maxDepth(3)
            .filter { it.isFile }
            .forEach { file ->
                val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return@forEach
                if (canonical !in byFile) byFile[canonical] = null
            }
    }
    val warnings = ArrayList<String>()
    var filteredUserAgentLines = 0
    var filteredFiles = 0
    var filterFailures = 0
    // RULE-127：只处理文本规则缓存；.mrs 等二进制格式读改会损坏内容，一律跳过。
    val textExts = setOf("list", "yaml", "yml", "txt", "lsr", "snippet", "conf", "")
    val binaryExts = setOf("mrs", "dat", "bin", "gz", "zip", "mmdb", "db")
    for ((file, entry) in byFile) {
        if (!file.isFile) continue
        if (isHtmlProviderFile(file)) {
            val rel = file.path.removePrefix(base.path + File.separator)
            val deleted = runCatching { file.delete() }.getOrDefault(false)
            val providerLabel = entry?.name?.ifBlank { file.name } ?: file.name
            val urlLabel = entry?.url?.takeIf { it.isNotBlank() }
                ?.let { YamlExporter.redactedRuleProviderUrl(it) }
                ?: "未知（不在当前配置中）"
            warnings.add(
                "RULE-114 rule-provider「$providerLabel」缓存是 HTML 页面而非规则集，" +
                    (if (deleted) "已清理等待重新拉取" else "清理失败请手动删除") +
                    "：$rel（url=$urlLabel）",
            )
            continue
        }
        // 备份文件形如 <name>.list.qingyu-bak，按去掉备份后缀后的扩展名判定。
        val effectiveName = file.name.removeSuffix(".qingyu-bak")
        val ext = effectiveName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in binaryExts) continue
        if (entry == null && ext !in textExts) continue
        if (file.length() > 64L * 1024 * 1024) continue
        val filtered = runCatching {
            YamlExporter.filterUserAgentRuleLines(file.readText(Charsets.UTF_8))
        }.getOrNull() ?: continue
        if (filtered.skipped == 0) continue
        val written = runCatching {
            val tmp = File(file.parentFile, file.name + ".rule127.tmp")
            tmp.writeText(filtered.text, Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }.isSuccess
        if (written) {
            filteredUserAgentLines += filtered.skipped
            filteredFiles++
        } else {
            filterFailures++
        }
    }
    if (filteredUserAgentLines > 0 || filterFailures > 0) {
        warnings.add(
            "RULE-127 规则集缓存预处理已过滤 USER-AGENT 规则行共 $filteredUserAgentLines 条" +
                "（$filteredFiles 个文件，mihomo 不支持该类型）" +
                if (filterFailures > 0) "；$filterFailures 个文件写入失败，启动后日志可能仍有 USER-AGENT 报错" else "",
        )
    }
    return warnings
}

/** CORE-131：文本原子写（临时文件 + rename），失败返回 false 且不留半截文件。 */
internal fun writeTextAtomically(file: File, text: String): Boolean = runCatching {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, file.name + ".core131.tmp")
    tmp.writeText(text, Charsets.UTF_8)
    if (file.exists()) file.delete()
    if (!tmp.renameTo(file)) {
        tmp.copyTo(file, overwrite = true)
        tmp.delete()
    }
    file.isFile
}.getOrDefault(false)

/**
 * UA-134：[prefetchHttpRuleProviders] 结果。
 * [fileProviderNames] 为本地缓存已落盘过滤、可改写为 `type: file` 的 provider；
 * [httpFallbackProviderNames] 为拉取失败 / 超时 / HTML 污染、保持 `type: http`
 * 回退内核自行拉取的 provider；[logs] 为可写诊断日志的汇总行（过滤计数只一行）。
 */
internal data class RuleProviderPrefetchResult(
    val logs: List<String>,
    val fileProviderNames: Set<String> = emptySet(),
    val httpFallbackProviderNames: Set<String> = emptySet(),
)

/**
 * CORE-131 / UA-134：启动内核前本地预拉取 HTTP 文本 rule-provider 并落盘过滤。
 *
 * 背景：清缓存重连后 mihomo.log 仍刷 67–68 条 `unsupported rule type:
 * USER-AGENT`——启动前清理只能处理已存在的缓存，缓存缺失时内核自行下载
 * kelee .list 并直接解析，未过滤行照样进日志；且只写缓存不改 provider
 * 类型时，内核 interval 到期自更新仍会直连 HTTP 把未过滤行带回来。
 * 这里在内核启动前并行拉取（总时限 [deadlineMillis]，超时 / 失败不阻塞
 * 启动、回落内核自行拉取），先做 HTML 污染校验（HTML 页面绝不写缓存，
 * 保留 RULE-111 防护），再过滤 USER-AGENT, 开头的行（大小写不敏感、
 * 允许前导空格，见 [YamlExporter.filterUserAgentRuleLines]）后原子写入
 * ruleset 缓存；拉取成功者由调用方把对应 provider 改写为 `type: file`
 * 指向本地缓存（见 [rewriteRuleProvidersToFile]），失败者保持 `type: http`。
 *
 * 已有未过期（未超过 provider interval，未声明时按 86400 秒）的非空非 HTML
 * 缓存不重复拉取：先就地过滤残留 USER-AGENT 行，干净后同样改 `type: file`
 * 复用，避免每次启动都联网拉取、断网时也可用；缓存过期才尝试刷新。
 * LOG-148：过期缓存刷新失败（超时 / HTML / 过滤后为空）时不再回退
 * `type: http`——那会让内核 interval 自更新直连下载未过滤规则集、
 * USER-AGENT 刷屏照旧；改为保留本地已过滤的旧缓存并改 `type: file`
 * （规则可能略旧，下次启动重试刷新），分流不中断。无可用旧缓存时
 * 才回退 `type: http`。缓存 path 为未知文本扩展名（URL 无后缀推断不出
 * format 时）同样预拉取过滤，不因扩展名不在白名单就放行内核直连。
 * 二进制格式（.mrs 等）不处理，路径逃出工作目录的条目拒绝。
 * 返回日志行：过滤跳过计数只汇总一行，预拉取失败另汇总一行（不含 URL，
 * 避免敏感参数进日志）。
 *
 * [fetch] 可注入以便单测；默认调用方传入真实直连下载。
 */
internal fun prefetchHttpRuleProviders(
    workDir: File,
    yaml: String,
    fetch: (String) -> ByteArray?,
    deadlineMillis: Long = 10_000,
    nowMillis: Long = System.currentTimeMillis(),
): RuleProviderPrefetchResult {
    val base = runCatching { workDir.canonicalFile }.getOrNull()
        ?: return RuleProviderPrefetchResult(emptyList())
    fun resolveInside(relPath: String): File? {
        val rel = relPath.trim().removePrefix("./")
        if (rel.isBlank() || rel.contains("://")) return null
        val file = runCatching {
            if (File(rel).isAbsolute) File(rel).canonicalFile else File(base, rel).canonicalFile
        }.getOrNull() ?: return null
        return if (file.path.startsWith(base.path + File.separator)) file else null
    }
    val binaryExts = setOf("mrs", "dat", "bin", "gz", "zip", "mmdb", "db")
    val fileProviderNames = LinkedHashSet<String>()
    val httpFallbackProviderNames = LinkedHashSet<String>()
    var reusedFilteredLines = 0
    var reusedFilterFailures = 0
    // Triple 第三项：是否有可用的过期旧缓存（刷新失败时保留改 file，见 LOG-148）。
    val candidates = ArrayList<Triple<RuleProviderCacheEntry, File, Boolean>>()
    for (entry in ruleProviderCacheEntries(yaml)) {
        val url = entry.url.trim()
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) continue
        if (entry.type.isNotBlank() && !entry.type.equals("http", ignoreCase = true)) continue
        val format = entry.format.lowercase(Locale.US)
        if (format in binaryExts) continue
        val cache = resolveInside(entry.path) ?: continue
        val ext = cache.name.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in binaryExts) continue
        // LOG-148：未知扩展名不再跳过预拉取（URL 无后缀时 format 推断不出、
        // path 扩展名也不在旧白名单的 provider 会被放行内核直连未过滤
        // 规则集）；JSON 内容逐行过滤可能破坏结构，仍跳过。
        if (ext == "json" || format == "json") continue
        val cacheUsable = cache.isFile && cache.length() > 0 && !isHtmlProviderFile(cache)
        if (cacheUsable) {
            val intervalSeconds = entry.intervalSeconds.takeIf { it > 0 } ?: 86_400L
            val ageMillis = nowMillis - cache.lastModified()
            if (ageMillis < intervalSeconds * 1_000) {
                // UA-134：未过期缓存直接复用，但先就地过滤残留 USER-AGENT 行，
                // 保证 type: file 指向的本地缓存不含 USER-AGENT, 行。
                var reusable = true
                if (cache.length() <= 64L * 1024 * 1024) {
                    val filtered = runCatching {
                        YamlExporter.filterUserAgentRuleLines(cache.readText(Charsets.UTF_8))
                    }.getOrNull()
                    if (filtered != null && filtered.skipped > 0) {
                        if (writeTextAtomically(cache, filtered.text)) {
                            reusedFilteredLines += filtered.skipped
                        } else {
                            reusable = false
                            reusedFilterFailures++
                        }
                    }
                }
                if (reusable) fileProviderNames.add(entry.name) else httpFallbackProviderNames.add(entry.name)
                continue
            }
            // 缓存已过期：尝试刷新；失败保留旧缓存改 file（LOG-148）。
        }
        candidates.add(Triple(entry, cache, cacheUsable))
    }
    val logs = ArrayList<String>()
    if (candidates.isEmpty()) {
        if (reusedFilteredLines > 0 || reusedFilterFailures > 0) {
            logs.add(
                "UA-134 规则集本地缓存预处理已过滤 USER-AGENT 规则行共 $reusedFilteredLines 条" +
                    "（mihomo 不支持该类型，对应 provider 改 type: file 复用本地缓存）" +
                    if (reusedFilterFailures > 0) "；$reusedFilterFailures 个文件写入失败，保持 type: http 回退" else "",
            )
        }
        return RuleProviderPrefetchResult(logs, fileProviderNames, httpFallbackProviderNames)
    }

    val pool = Executors.newFixedThreadPool(minOf(6, candidates.size)) { runnable ->
        Thread(runnable, "qingyu-rule-prefetch").apply { isDaemon = true }
    }
    val futures = candidates.map { candidate ->
        candidate to pool.submit(Callable { runCatching { fetch(candidate.first.url.trim()) }.getOrNull() })
    }
    pool.shutdown()
    var prefetched = 0
    var staleKept = 0
    var filteredUserAgentLines = reusedFilteredLines
    var failures = reusedFilterFailures
    var htmlRejected = 0
    // LOG-148：刷新失败但有可用旧缓存时，就地过滤后保留改 type: file，
    // 不回退 http 让内核直连未过滤规则集；返回是否保留成功。
    fun keepStaleCache(entry: RuleProviderCacheEntry, cache: File, staleUsable: Boolean): Boolean {
        if (!staleUsable || cache.length() > 64L * 1024 * 1024) return false
        val filtered = runCatching {
            YamlExporter.filterUserAgentRuleLines(cache.readText(Charsets.UTF_8))
        }.getOrNull() ?: return false
        if (filtered.text.isBlank()) return false
        if (filtered.skipped > 0 && !writeTextAtomically(cache, filtered.text)) return false
        filteredUserAgentLines += filtered.skipped
        staleKept++
        fileProviderNames.add(entry.name)
        return true
    }
    val deadlineNanos = System.nanoTime() + deadlineMillis.coerceAtLeast(0) * 1_000_000
    for ((candidate, future) in futures) {
        val (entry, cache, staleUsable) = candidate
        val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000
        val bytes = if (remainingMs <= 0) {
            future.cancel(true)
            null
        } else {
            runCatching { future.get(remainingMs, TimeUnit.MILLISECONDS) }.getOrNull()
        }
        if (bytes == null || bytes.isEmpty() || bytes.size > 32 * 1024 * 1024) {
            if (!keepStaleCache(entry, cache, staleUsable)) {
                failures++
                httpFallbackProviderNames.add(entry.name)
            }
            continue
        }
        val text = String(bytes, Charsets.UTF_8)
        // HTML 污染校验不受过滤影响：网页内容绝不写入 ruleset 缓存。
        if (isHtmlProviderContent(text)) {
            htmlRejected++
            if (!keepStaleCache(entry, cache, staleUsable)) {
                failures++
                httpFallbackProviderNames.add(entry.name)
            }
            continue
        }
        val filtered = YamlExporter.filterUserAgentRuleLines(text)
        // 过滤后为空（整份只有 USER-AGENT 行）不写空缓存；有旧缓存保留
        // 改 file，无旧缓存才回退 http。
        if (filtered.text.isBlank() || !writeTextAtomically(cache, filtered.text)) {
            if (!keepStaleCache(entry, cache, staleUsable)) {
                failures++
                httpFallbackProviderNames.add(entry.name)
            }
            continue
        }
        runCatching { cache.setLastModified(nowMillis) }
        prefetched++
        filteredUserAgentLines += filtered.skipped
        fileProviderNames.add(entry.name)
    }
    if (prefetched > 0 || reusedFilteredLines > 0) {
        logs.add(
            "CORE-131 HTTP rule-provider 本地预拉取完成：$prefetched 个规则集已过滤 " +
                "USER-AGENT 规则行共 $filteredUserAgentLines 条后写入 ruleset 缓存" +
                "（mihomo 不支持该类型，对应 provider 改 type: file 指向本地过滤缓存，" +
                "内核不再直连 HTTP 拉取未过滤规则集）",
        )
    }
    if (staleKept > 0) {
        logs.add(
            "LOG-148 HTTP rule-provider 刷新失败 $staleKept 个，已保留本地已过滤旧缓存并改 type: file" +
                "（规则可能略旧，下次启动重试刷新；不回退 http，避免内核直连未过滤规则集刷 USER-AGENT 警告）",
        )
    }
    if (failures > 0) {
        logs.add(
            "CORE-131 HTTP rule-provider 本地预拉取失败 $failures 个" +
                (if (htmlRejected > 0) "（其中 $htmlRejected 个返回 HTML 页面、已拒绝写入缓存）" else "") +
                "，对应 provider 保持 type: http 回落内核自行拉取，不阻塞启动",
        )
    }
    return RuleProviderPrefetchResult(logs, fileProviderNames, httpFallbackProviderNames)
}

/** CORE-131 兼容入口：只取汇总日志行（新调用方用 [prefetchHttpRuleProviders] 拿改写名单）。 */
internal fun prefetchHttpRuleProviderCaches(
    workDir: File,
    yaml: String,
    fetch: (String) -> ByteArray?,
    deadlineMillis: Long = 10_000,
): List<String> = prefetchHttpRuleProviders(workDir, yaml, fetch, deadlineMillis).logs

/** UA-134：[rewriteRuleProvidersToFile] 结果；[rewrittenNames] 为实际改成 `type: file` 的 provider。 */
internal data class RuleProviderFileRewriteResult(
    val yaml: String,
    val rewrittenNames: List<String> = emptyList(),
)

/**
 * UA-134：把顶层 `rule-providers:` 段中指定 provider 改写为 `type: file`，
 * 指向其既有本地缓存 path，并去掉 `url` / `interval` / `proxy` 字段
 * （file provider 不再直连 HTTP，内核 interval 自更新不会把未过滤的
 * USER-AGENT 行带回来）。块式与流式条目都覆盖；未指定、已是 file 或
 * 不在段内的条目原样保留。运行时 YAML 每轮启动重新生成，改写只作用于
 * 本轮候选配置，不影响用户档案里的原始 provider 定义。
 */
internal fun rewriteRuleProvidersToFile(
    yaml: String,
    providerNames: Set<String>,
): RuleProviderFileRewriteResult {
    if (providerNames.isEmpty()) return RuleProviderFileRewriteResult(yaml)
    val entriesByName = ruleProviderCacheEntries(yaml).associateBy { it.name }
    val targets = providerNames.filter { name ->
        val entry = entriesByName[name] ?: return@filter false
        entry.type.isBlank() || entry.type.equals("http", ignoreCase = true)
    }.toSet()
    if (targets.isEmpty()) return RuleProviderFileRewriteResult(yaml)

    val lines = yaml.split('\n')
    val sectionStart = lines.indexOfFirst { Regex("""^rule-providers\s*:""").containsMatchIn(it) }
    if (sectionStart < 0) return RuleProviderFileRewriteResult(yaml)
    var sectionEnd = lines.size
    for (i in sectionStart + 1 until lines.size) {
        val line = lines[i]
        if (Regex("""^[A-Za-z0-9_-]+\s*:""").containsMatchIn(line) ||
            line.trim() == "---" || line.trim() == "..."
        ) {
            sectionEnd = i
            break
        }
    }
    var entryIndent = -1
    for (i in sectionStart + 1 until sectionEnd) {
        val line = lines[i]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        entryIndent = line.length - line.trimStart().length
        break
    }
    if (entryIndent <= 0) return RuleProviderFileRewriteResult(yaml)

    fun unquote(value: String): String = value.trim().trim('"', '\'').trim()
    val entryHeader = Regex("""^(\s+)(.+?):\s*(\{.*)?$""")
    val fieldLine = Regex("""^(\s+)([A-Za-z0-9_-]+)\s*:\s*(.*?)\s*$""")
    val dropFields = setOf("url", "interval", "proxy")
    val out = ArrayList<String>(lines.size)
    val rewritten = ArrayList<String>()
    var currentName = ""
    var currentIsTarget = false
    var fieldIndent = -1
    for (i in lines.indices) {
        val line = lines[i]
        if (i <= sectionStart || i >= sectionEnd) {
            out.add(line)
            continue
        }
        if (line.isBlank() || line.trimStart().startsWith("#")) {
            out.add(line)
            continue
        }
        val indent = line.length - line.trimStart().length
        if (indent == entryIndent && !line.trimStart().startsWith("-")) {
            val header = entryHeader.find(line)
            if (header == null) {
                currentName = ""
                currentIsTarget = false
                out.add(line)
                continue
            }
            currentName = unquote(header.groupValues[2])
            currentIsTarget = currentName in targets
            fieldIndent = -1
            val flow = header.groupValues[3]
            if (currentIsTarget && flow.isNotEmpty()) {
                // 流式条目：按顶层逗号拆字段（引号内的逗号不拆），
                // type 改 file、去掉 url / interval / proxy，其余原样保留。
                val inner = flow.trim().removePrefix("{").removeSuffix("}")
                val parts = ArrayList<String>()
                var depthQuote: Char? = null
                var partStart = 0
                for (j in inner.indices) {
                    val ch = inner[j]
                    when {
                        depthQuote != null -> if (ch == depthQuote) depthQuote = null
                        ch == '"' || ch == '\'' -> depthQuote = ch
                        ch == ',' -> {
                            parts.add(inner.substring(partStart, j))
                            partStart = j + 1
                        }
                    }
                }
                parts.add(inner.substring(partStart))
                var sawType = false
                val kept = ArrayList<String>()
                for (part in parts) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val key = trimmed.substringBefore(':').trim().lowercase(Locale.US)
                    when (key) {
                        in dropFields -> Unit
                        "type" -> {
                            sawType = true
                            kept.add("type: file")
                        }
                        else -> kept.add(trimmed)
                    }
                }
                if (!sawType) kept.add(0, "type: file")
                out.add("${header.groupValues[1]}${header.groupValues[2]}: {${kept.joinToString(", ")}}")
                rewritten.add(currentName)
                continue
            }
            out.add(line)
            if (currentIsTarget && entriesByName[currentName]?.type.isNullOrBlank()) {
                // 块式条目未声明 type：紧跟标题插入 type: file。
                out.add(" ".repeat(entryIndent + 2) + "type: file")
                rewritten.add(currentName)
            }
            continue
        }
        if (!currentIsTarget) {
            out.add(line)
            continue
        }
        val m = fieldLine.find(line)
        if (m == null) {
            out.add(line)
            continue
        }
        if (fieldIndent < 0) fieldIndent = m.groupValues[1].length
        if (m.groupValues[1].length != fieldIndent) {
            out.add(line)
            continue
        }
        when (m.groupValues[2].lowercase(Locale.US)) {
            in dropFields -> Unit // 去掉 url / interval / proxy 行
            "type" -> {
                out.add("${m.groupValues[1]}type: file")
                if (currentName !in rewritten) rewritten.add(currentName)
            }
            else -> out.add(line)
        }
    }
    return if (rewritten.isEmpty()) {
        RuleProviderFileRewriteResult(yaml)
    } else {
        RuleProviderFileRewriteResult(out.joinToString("\n"), rewritten)
    }
}

/** LOG-148：[stripUnsupportedUserAgentRules] 结果；[stripped] 为被注释保留的 USER-AGENT 规则条数。 */
internal data class UserAgentRuleStripResult(
    val yaml: String,
    val stripped: Int,
)

/**
 * LOG-148：生成侧过滤运行时配置内联的 USER-AGENT 规则。
 *
 * 背景：UA-134 后真机 mihomo.log 仍逐条刷 68 条 `unsupported rule type:
 * USER-AGENT`。规则集缓存 / HTTP 预拉取已过滤（RULE-127 / CORE-131 /
 * UA-134），但配置本身内联的规则不在那条链路上：自定义 YAML 顶层
 * `rules:` 里的 `- USER-AGENT,...`、含 USER-AGENT 子规则的逻辑规则
 * （AND/OR/NOT）、以及 `type: inline` rule-provider 的 `payload:` 列表，
 * 内核启动解析时照样逐条告警。这里在候选配置落盘前把这类行注释保留
 * （与 YamlExporter 对内置导出同类规则的处理一致：不静默丢弃、不删
 * 子规则改写逻辑语义），其余规则原样保留，分流不受损；调用方按
 * [UserAgentRuleStripResult.stripped] 只记一行汇总。只动顶层 `rules:`
 * 段与 rule-providers 的 payload 列表，不碰 proxies 等其它段；
 * `DOMAIN-SUFFIX,user-agent.example.com` 等值里含 user-agent 的规则
 * 不误伤（类型必须在行首）。流式列表只处理单行引号条目
 * （`rules: ['USER-AGENT,...', 'MATCH,DIRECT']`），解析不了的形态
 * 原样保留。无可过滤行时原样返回。
 */
internal fun stripUnsupportedUserAgentRules(yaml: String): UserAgentRuleStripResult {
    if (!yaml.contains("USER-AGENT", ignoreCase = true)) {
        return UserAgentRuleStripResult(yaml, 0)
    }
    val userAgentRule = Regex("""^["']?\s*USER-AGENT\s*,""", RegexOption.IGNORE_CASE)
    val logicalRule = Regex("""^["']?\s*(AND|OR|NOT)\s*,""", RegexOption.IGNORE_CASE)
    val userAgentSubRule = Regex("""\(\s*USER-AGENT\s*,""", RegexOption.IGNORE_CASE)
    fun isUnsupported(rule: String): Boolean {
        val trimmed = rule.trim()
        return userAgentRule.containsMatchIn(trimmed) ||
            (logicalRule.containsMatchIn(trimmed) && userAgentSubRule.containsMatchIn(trimmed))
    }
    // 单行流式列表（引号条目）：剔除 USER-AGENT 条目后重组；含未引号条目时返回 null 原样保留。
    fun stripFlowList(rest: String): Pair<String, Int>? {
        val trimmed = rest.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return null
        val inner = trimmed.substring(1, trimmed.length - 1)
        val quoted = Regex("'([^']*)'|\"([^\"]*)\"").findAll(inner).toList()
        val residue = inner.replace(Regex("'[^']*'|\"[^\"]*\""), "")
        if (residue.any { !it.isWhitespace() && it != ',' }) return null
        val entries = quoted.map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        val kept = entries.filterNot { isUnsupported(it) }
        val removed = entries.size - kept.size
        if (removed == 0) return null
        val rebuilt = kept.joinToString(", ") { "'" + it.replace("'", "''") + "'" }
        return "[$rebuilt]" to removed
    }

    val topLevelKey = Regex("""^["']?([A-Za-z0-9_-]+)["']?\s*:\s*(.*?)\s*$""")
    val listItem = Regex("""^(\s*)-\s+(.*?)\s*$""")
    val payloadKey = Regex("""^(\s*)payload\s*:\s*(.*?)\s*$""")
    val lines = yaml.split('\n')
    val out = ArrayList<String>(lines.size)
    var stripped = 0
    var section = ""
    var payloadIndent = -1
    for (line in lines) {
        val top = if (line.isNotEmpty() && !line[0].isWhitespace()) {
            topLevelKey.find(line)
        } else {
            null
        }
        if (top != null) {
            section = top.groupValues[1].lowercase(Locale.US)
            payloadIndent = -1
            if (section == "rules" && top.groupValues[2].isNotEmpty()) {
                val flow = stripFlowList(top.groupValues[2])
                if (flow != null) {
                    stripped += flow.second
                    out.add("rules: ${flow.first}")
                    continue
                }
            }
            out.add(line)
            continue
        }
        if (line.isBlank() || line.trimStart().startsWith("#")) {
            out.add(line)
            continue
        }
        val indent = line.length - line.trimStart().length
        // payload 列表项允许与 payload 键同缩进；同缩进的非列表行才是 payload 结束。
        if (payloadIndent >= 0 && indent < payloadIndent) payloadIndent = -1
        if (payloadIndent >= 0 && indent == payloadIndent &&
            !line.trimStart().startsWith("-")
        ) {
            payloadIndent = -1
        }
        if (section == "rule-providers") {
            val payload = payloadKey.find(line)
            if (payload != null) {
                val rest = payload.groupValues[2]
                if (rest.isEmpty()) {
                    payloadIndent = payload.groupValues[1].length
                    out.add(line)
                    continue
                }
                val flow = stripFlowList(rest)
                if (flow != null) {
                    stripped += flow.second
                    out.add("${payload.groupValues[1]}payload: ${flow.first}")
                    continue
                }
                out.add(line)
                continue
            }
        }
        val inRuleList = section == "rules" || (section == "rule-providers" && payloadIndent >= 0)
        if (inRuleList) {
            val item = listItem.find(line)
            if (item != null && isUnsupported(item.groupValues[2])) {
                stripped++
                out.add(
                    "${item.groupValues[1]}# [LOG-148] mihomo 不支持 USER-AGENT，注释保留：" +
                        item.groupValues[2].trim().trim('"', '\''),
                )
                continue
            }
        }
        out.add(line)
    }
    return if (stripped == 0) {
        UserAgentRuleStripResult(yaml, 0)
    } else {
        UserAgentRuleStripResult(out.joinToString("\n"), stripped)
    }
}

/** RULE-111：[sanitizeRuleProvidersYaml] 结果；[notes] 为可写诊断日志的修正说明（不含完整 URL）。 */
internal data class RuleProviderSanitizeResult(
    val yaml: String,
    val notes: List<String> = emptyList(),
)

/**
 * RULE-111：修正顶层 `rule-providers:` 段的 URL / format / 缓存 path 匹配关系，
 * 内置导出与自定义 YAML 走同一套（在 [MihomoEngine] 生成运行时配置时调用）：
 * 1. GitHub 网页链（/blob/、/raw/）改写为 raw.githubusercontent.com 直链，
 *    已知 kelee.one/rules/<file>.lsr 网页 SPA 链精确改写为 rule.kelee.one/Loon/
 *    真实直链（RULE-114），否则 mihomo 下载到的是 HTML 页面（真机 5/6 个
 *    ruleset 同为约 132KB HTML、日志刷爆 parse classical rule 的根因）；
 *    未知 kelee.one/rules/<file>.lsr 无法映射时在 notes 里明确告警、不静默放过；
 * 2. 按 URL 后缀推断 format（.list/.lsr/.snippet/.txt → text，.yaml/.yml → yaml），
 *    缺失时补上、写错时纠正；
 * 3. 缓存 path 后缀与 format 对齐（text ↔ .list、yaml ↔ .yaml），避免复用
 *    已被 HTML 污染的旧缓存文件。
 * 只动 rule-providers 段，不碰 proxy-providers 与其它段；无可修正项时原样返回。
 * 流式条目只做 URL 改写（format 兜底由 RuntimeGuardrails 的 GUARD-58 负责）。
 */
internal fun sanitizeRuleProvidersYaml(yaml: String): RuleProviderSanitizeResult {
    val lines = yaml.split('\n').toMutableList()
    val sectionStart = lines.indexOfFirst { Regex("""^rule-providers\s*:""").containsMatchIn(it) }
    if (sectionStart < 0) return RuleProviderSanitizeResult(yaml)
    var sectionEnd = lines.size
    for (i in sectionStart + 1 until lines.size) {
        val line = lines[i]
        if (Regex("""^[A-Za-z0-9_-]+\s*:""").containsMatchIn(line) ||
            line.trim() == "---" || line.trim() == "..."
        ) {
            sectionEnd = i
            break
        }
    }
    val notes = LinkedHashSet<String>()

    // 1) URL 改写（块式与流式条目都覆盖；只在 rule-providers 段内）
    val githubPageUrl = Regex(
        """https?://(?:www\.)?github\.com/[^/\s"',}]+/[^/\s"',}]+/(?:blob|raw)/[^\s"',}]+""",
        RegexOption.IGNORE_CASE,
    )
    val keleeRulesUrl = Regex(
        """https?://(?:www\.)?kelee\.one/rules/[^\s"',}]+""",
        RegexOption.IGNORE_CASE,
    )
    for (i in sectionStart until sectionEnd) {
        var line = githubPageUrl.replace(lines[i]) { m ->
            YamlExporter.normalizeRuleProviderUrl(m.value)
        }
        if (line != lines[i]) {
            notes.add("rule-provider URL 已由 GitHub 网页链改写为 raw 直链（避免下载到 HTML 页面）")
        }
        line = keleeRulesUrl.replace(line) { m ->
            val normalized = YamlExporter.normalizeRuleProviderUrl(m.value)
            if (normalized != m.value) {
                notes.add(
                    "rule-provider URL 已由 kelee.one/rules 网页链改写为 " +
                        "${YamlExporter.redactedRuleProviderUrl(normalized)} 真实直链（避免下载到 HTML 页面）",
                )
            } else if (YamlExporter.isUnmappedKeleeRulesUrl(m.value)) {
                notes.add(
                    "警告：未知 kelee.one/rules 规则集无法映射到 rule.kelee.one/Loon 直链，" +
                        "原样保留但下载到的可能是 HTML 页面：${YamlExporter.redactedRuleProviderUrl(m.value)}",
                )
            }
            normalized
        }
        lines[i] = line
    }

    // 2) 块式条目的 format / path 对齐
    fun unquote(value: String): String = value.trim().trim('"', '\'').trim()
    var entryIndent = -1
    for (i in sectionStart + 1 until sectionEnd) {
        val line = lines[i]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        entryIndent = line.length - line.trimStart().length
        break
    }
    if (entryIndent <= 0) {
        return RuleProviderSanitizeResult(lines.joinToString("\n"), notes.toList())
    }
    val entryHeader = Regex("""^(\s+)(.+?):\s*(?:#.*)?$""")
    val entryStarts = ArrayList<Int>()
    for (i in sectionStart + 1 until sectionEnd) {
        val line = lines[i]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        val indent = line.length - line.trimStart().length
        if (indent == entryIndent && !line.trimStart().startsWith("-") && entryHeader.matches(line)) {
            entryStarts.add(i)
        }
    }
    val fieldLine = Regex("""^(\s+)([A-Za-z0-9_-]+)\s*:\s*(.*?)\s*$""")
    // 倒序处理条目，插入 format 行不影响前面条目的行号
    for (entryIdx in entryStarts.indices.reversed()) {
        val start = entryStarts[entryIdx]
        val end = if (entryIdx + 1 < entryStarts.size) entryStarts[entryIdx + 1] else sectionEnd
        val name = unquote(entryHeader.find(lines[start])?.groupValues?.get(2).orEmpty())
        var fieldIndent = -1
        var urlLine = -1
        var urlValue = ""
        var formatLine = -1
        var formatValue = ""
        var pathLine = -1
        var pathValue = ""
        for (i in start + 1 until end) {
            val m = fieldLine.find(lines[i]) ?: continue
            val indent = m.groupValues[1].length
            if (fieldIndent < 0) fieldIndent = indent
            if (indent != fieldIndent) continue // 嵌套映射（如 header:）的字段不算条目字段
            when (m.groupValues[2].lowercase(Locale.US)) {
                "url" -> { urlLine = i; urlValue = unquote(m.groupValues[3]) }
                "format" -> { formatLine = i; formatValue = unquote(m.groupValues[3]) }
                "path" -> { pathLine = i; pathValue = unquote(m.groupValues[3]) }
            }
        }
        if (urlLine < 0 || fieldIndent < 0) continue
        val inferred = YamlExporter.ruleProviderFormat(urlValue, name) ?: continue
        val indentStr = " ".repeat(fieldIndent)
        when {
            formatLine >= 0 && !formatValue.equals(inferred, ignoreCase = true) -> {
                lines[formatLine] = "${indentStr}format: $inferred"
                notes.add("「$name」format 已纠正为 $inferred（与 URL 后缀匹配）")
            }
            formatLine < 0 -> {
                lines.add(urlLine + 1, "${indentStr}format: $inferred")
                notes.add("「$name」已补 format: $inferred（与 URL 后缀匹配）")
            }
        }
        if (pathLine >= 0 && pathValue.isNotEmpty()) {
            val ext = pathValue.substringAfterLast('.', "").lowercase(Locale.US)
            val desiredExt = when {
                inferred == "text" && ext in setOf("yaml", "yml") -> "list"
                inferred == "yaml" && ext in setOf("list", "lsr", "snippet", "txt") -> "yaml"
                else -> null
            }
            if (desiredExt != null) {
                val newPath = pathValue.dropLast(ext.length) + desiredExt
                // format 插入行在 urlLine 之后，若 path 在其后行号已 +1
                val effectivePathLine = if (formatLine < 0 && pathLine > urlLine) pathLine + 1 else pathLine
                lines[effectivePathLine] = "${indentStr}path: ${YamlExporter.yamlStr(newPath)}"
                notes.add("「$name」缓存 path 后缀已对齐为 .$desiredExt（避开可能已被 HTML 污染的旧缓存）")
            }
        }
    }
    return RuleProviderSanitizeResult(lines.joinToString("\n"), notes.toList())
}

/**
 * CFG-27：运行时端口注入结果。[httpPort] 为本机 HTTP/mixed 实际端口（回写 MihomoRuntime.MIXED_PORT）；
 * [socksPort] 为 SOCKS5 实际端口（双端口拆分时与 [httpPort] 不同，mixed 时与之相同，CTRL-56 指纹校验用）。
 */
internal data class RuntimePorts(
    val httpPort: Int,
    val yamlLines: List<String>,
    val label: String,
    val socksPort: Int = httpPort,
) {
    /** CTRL-56：本次预期在 /configs 里看到的代理端口指纹（双端口拆分看 port/socks-port，mixed 看 mixed-port）。 */
    fun fingerprintLabel(): String =
        if (httpPort != socksPort) "port=$httpPort / socks-port=$socksPort" else "mixed-port=$httpPort"
}

/**
 * CFG-27：按通用设置 wifiHttpPort / wifiSocks5Port 生成运行时端口行，不再写死 7890。
 * - 两者有效且不同：`port:`（HTTP）+ `socks-port:`（SOCKS5）分别生效；
 * - 两者相同、或只有一个有效：单个 `mixed-port:` 同时服务 HTTP/SOCKS5；
 * - 都无效（<=0 或 >65535）：回落默认 `mixed-port: 7890`。
 */
internal fun runtimePorts(wifiHttpPort: Int, wifiSocks5Port: Int): RuntimePorts {
    val http = wifiHttpPort.takeIf { it in 1..65535 }
    val socks = wifiSocks5Port.takeIf { it in 1..65535 }
    return when {
        http != null && socks != null && http != socks -> RuntimePorts(
            httpPort = http,
            yamlLines = listOf("port: $http", "socks-port: $socks"),
            label = "HTTP $http / SOCKS5 $socks",
            socksPort = socks,
        )
        http != null || socks != null -> {
            val port = http ?: socks!!
            RuntimePorts(port, listOf("mixed-port: $port"), "mixed-port $port")
        }
        else -> RuntimePorts(
            MihomoRuntime.DEFAULT_MIXED_PORT,
            listOf("mixed-port: ${MihomoRuntime.DEFAULT_MIXED_PORT}"),
            "mixed-port ${MihomoRuntime.DEFAULT_MIXED_PORT}（通用端口设置无效，回落默认）",
        )
    }
}

/**
 * CORE-131：运行时 config.yaml 的控制器行。固定端口选定后必须原样写入
 * `external-controller: 127.0.0.1:<port>`（如 9090），内核才真正绑到该端口；
 * 抽为纯函数供单测锁定，避免生成链路里端口被改写 / 丢弃。
 */
internal fun externalControllerYamlLine(port: Int): String =
    "external-controller: ${MihomoRuntime.API_HOST}:$port"

/**
 * CTRL-56 / RULE-127：选定本次运行的控制器端口并回写 [MihomoRuntime.API_PORT]。
 *
 * - [fixedPort] 为合法固定端口（1024..65535）且空闲、不与代理端口冲突时直接用它；
 *   被占用 / 与 [reservedPorts] 冲突时回退随机空闲端口并写明日志，不阻塞启动；
 * - [fixedPort] 非法（非 0 且不在 1024..65535）时直接回退随机空闲端口并写明日志；
 * - [fixedPort] 为 0（自动）时维持 CTRL-56 行为：[preferred]（默认 9090）空闲直接用，
 *   被占（如 Box for Root 等其它 mihomo 实例已监听 9090）或与代理端口冲突时
 *   改用 `ServerSocket(0)` 分配的空闲端口（跳过 [reservedPorts] 与 [preferred] 本身）；
 * - [assumePreferredOurs] 为 true 时（重连、旧隧道还在跑）[preferred] 正被自家旧内核占用，
 *   固定端口等于 [preferred] 或自动模式时直接复用，不做空闲探测——新内核在停旧隧道后
 *   接管同一端口，候选配置预检失败也不惊动旧隧道；
 * - 随机端口分配异常时回落 [preferred] 并写日志，靠 waitUntilReady 的 /configs 指纹校验
 *   兜底防串台，绝不因选端口失败而崩溃启动流程。
 * 实际端口落盘 [portFile]（filesDir/mihomo/api.port）。
 *
 * [isPortFree] / [allocateFreePort] 可注入以便单测；默认实现真实绑定 127.0.0.1 探测 / 分配。
 */
internal fun pickControllerPort(
    preferred: Int = MihomoRuntime.DEFAULT_API_PORT,
    fixedPort: Int = 0,
    portFile: File? = null,
    reservedPorts: Set<Int> = emptySet(),
    assumePreferredOurs: Boolean = false,
    isPortFree: (Int) -> Boolean = ::isControllerPortFree,
    allocateFreePort: () -> Int = ::allocateFreeControllerPort,
    fixedPortProbeAttempts: Int = 5,
    fixedPortProbeDelayMs: Long = 400,
    sleep: (Long) -> Unit = { Thread.sleep(it) },
): Int {
    fun allocateRandom(exclude: Set<Int>): Int? {
        var attempts = 0
        while (attempts < 16) {
            attempts++
            val candidate = runCatching { allocateFreePort() }.getOrNull() ?: return null
            if (candidate in 1..65535 && candidate !in exclude && candidate !in reservedPorts) {
                return candidate
            }
        }
        return null
    }

    var chosen: Int? = null
    var logMessage: String? = null
    when {
        fixedPort != 0 && !MihomoRuntime.isValidFixedControllerPort(fixedPort) -> {
            chosen = allocateRandom(setOf(preferred, fixedPort))
            logMessage = if (chosen != null) {
                "固定控制器端口 $fixedPort 非法（须为 1024..65535，0 为自动），" +
                    "已回退随机空闲端口 127.0.0.1:$chosen，不阻塞内核启动"
            } else {
                "固定控制器端口 $fixedPort 非法且随机端口分配失败，回落首选端口 127.0.0.1:$preferred；" +
                    "就绪判定仍会校验 /configs 端口指纹，串台时拒绝判定就绪"
            }
        }
        fixedPort != 0 -> {
            // CORE-131：固定端口探活重试——重连时旧内核 / 残留进程可能正在
            // 退出、端口尚未释放，一次探活失败就回退随机端口会让用户设的
            // 9090 永远不生效。短暂重试后仍被占才回退（真被占用才回退）。
            var probeAttempts = 0
            fun probeFixedPort(): Boolean {
                val maxAttempts = fixedPortProbeAttempts.coerceIn(1, 10)
                while (probeAttempts < maxAttempts) {
                    probeAttempts++
                    if (runCatching { isPortFree(fixedPort) }.getOrDefault(false)) return true
                    if (probeAttempts < maxAttempts && fixedPortProbeDelayMs > 0) {
                        runCatching { sleep(fixedPortProbeDelayMs) }
                    }
                }
                return false
            }
            val fixedUsable = fixedPort !in reservedPorts &&
                ((assumePreferredOurs && fixedPort == preferred) || probeFixedPort())
            if (fixedUsable) {
                chosen = fixedPort
                logMessage = "控制器端口选定 127.0.0.1:$fixedPort（固定控制器端口可用" +
                    (if (probeAttempts > 1) "，探活第 $probeAttempts 次成功" else "") + "）"
            } else {
                chosen = allocateRandom(setOf(preferred, fixedPort))
                val reason = if (fixedPort in reservedPorts) {
                    "与本次代理端口冲突"
                } else {
                    "已被占用"
                }
                logMessage = if (chosen != null) {
                    "固定控制器端口 127.0.0.1:$fixedPort $reason，" +
                        "已回退随机空闲端口 127.0.0.1:$chosen，不阻塞内核启动"
                } else {
                    "固定控制器端口 127.0.0.1:$fixedPort $reason 且随机端口分配失败，" +
                        "回落首选端口 127.0.0.1:$preferred；就绪判定仍会校验 /configs 端口指纹，串台时拒绝判定就绪"
                }
            }
        }
        else -> {
            val preferredUsable = preferred in 1..65535 && preferred !in reservedPorts &&
                (assumePreferredOurs || runCatching { isPortFree(preferred) }.getOrDefault(false))
            if (preferredUsable) {
                chosen = preferred
                logMessage = "控制器端口选定 127.0.0.1:$preferred（首选端口可用）"
            } else {
                chosen = allocateRandom(setOf(preferred))
                logMessage = if (chosen != null) {
                    "控制器首选端口 127.0.0.1:$preferred 已被占用或与代理端口冲突（疑似 Box for Root 等其它 mihomo 实例），" +
                        "已自动切换到空闲端口 127.0.0.1:$chosen，避免串台操控对方实例"
                } else {
                    "控制器空闲端口分配失败，回落首选端口 127.0.0.1:$preferred；" +
                        "就绪判定仍会校验 /configs 端口指纹，串台时拒绝判定就绪"
                }
            }
        }
    }
    val port = chosen ?: preferred
    MihomoRuntime.setApiPort(port)
    logMessage?.let { DiagLog.add("ENGINE", it) }
    if (portFile != null) {
        runCatching {
            portFile.parentFile?.mkdirs()
            portFile.writeText(port.toString())
        }.onFailure { e ->
            DiagLog.add("ENGINE", "控制器端口落盘 ${portFile.name} 失败：${e.message ?: e.javaClass.simpleName}（实际端口 $port 不受影响）")
        }
    }
    return port
}

/**
 * CTRL-56 / CORE-131：真实绑定 127.0.0.1:[port] 探测是否空闲（绑上立即释放；
 * 对方绑 0.0.0.0 同端口也会探测为占用）。
 * 探活必须开 SO_REUSEADDR：旧控制器连接关闭后残留的 TIME_WAIT 会让
 * reuseAddress=false 的绑定误报占用，用户设的固定端口 9090 因此被误判
 * 「被占用」而回退随机端口；开 REUSEADDR 后仍无法与活跃监听者同绑，
 * 真被占用时依然正确返回 false，mihomo 本身绑定亦带 REUSEADDR。
 */
internal fun isControllerPortFree(port: Int): Boolean = runCatching {
    ServerSocket().use { socket ->
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName(MihomoRuntime.API_HOST), port))
    }
    true
}.getOrDefault(false)

/** CTRL-56：用 `ServerSocket(0)` 在 127.0.0.1 上分配一个当前空闲端口（绑上取号后立即释放给 mihomo）。 */
internal fun allocateFreeControllerPort(): Int =
    ServerSocket().use { socket ->
        socket.reuseAddress = false
        socket.bind(InetSocketAddress(InetAddress.getByName(MihomoRuntime.API_HOST), 0))
        socket.localPort
    }

/**
 * CTRL-56：/configs 应答的代理端口指纹是否与本次预期一致（纯函数，可单测）。
 *
 * 双端口拆分（HTTP/SOCKS5 不同）要求 port 与 socks-port 都对上；mixed 模式要求
 * mixed-port 对上。不要求其余字段为 0，避免不同内核版本对未设置端口的回报差异误杀自家实例；
 * 对方实例只要代理端口配置不同（如 Box for Root 的 mixed-port 与本次预期不同）即判不匹配。
 */
internal fun controllerFingerprintMatches(actual: MihomoConfigsPorts, expected: RuntimePorts): Boolean =
    if (expected.httpPort != expected.socksPort) {
        actual.port == expected.httpPort && actual.socksPort == expected.socksPort
    } else {
        actual.mixedPort == expected.httpPort
    }

/**
 * CFG-27：向基础 YAML 注入 `type: tailscale` 出站（名称 [TailscaleConfig.PROXY_NAME]）。
 * 返回（新 YAML, 是否注入, 备注）；已存在同名出站时不重复注入。
 *
 * 流式 `proxies: [{...}, {...}]`（含跨行）不再被覆盖丢弃：原有流式节点逐个转成
 * 块级列表项保全，Tailscale 出站插在最前。空流式 `proxies: []` 直接转块级。
 */
internal fun injectTailscaleProxyYaml(yaml: String, ts: TailscaleConfig): Triple<String, Boolean, String> {
    val name = TailscaleConfig.PROXY_NAME
    val exists = Regex("""name\s*:\s*["']?${Regex.escape(name)}["']?\s*(?:$|[,}\]])""", RegexOption.MULTILINE)
        .containsMatchIn(yaml)
    if (exists) return Triple(yaml, false, "基础配置里已存在同名出站 $name")
    val block = ArrayList<String>()
    block.add("  - name: ${YamlExporter.yamlStr(name)}")
    block.add("    type: tailscale")
    if (ts.hostname.isNotBlank()) block.add("    hostname: ${YamlExporter.yamlStr(ts.hostname.trim())}")
    if (ts.authKey.isNotBlank()) block.add("    auth-key: ${YamlExporter.yamlStr(ts.authKey.trim())}")
    if (ts.controlUrl.isNotBlank()) block.add("    control-url: ${YamlExporter.yamlStr(ts.controlUrl.trim())}")
    block.add("    state-dir: ./tailscale")
    block.add("    ephemeral: false")
    block.add("    udp: ${ts.udp}")
    block.add("    accept-routes: ${ts.acceptRoutes}")
    if (ts.exitNode.isNotBlank()) {
        block.add("    exit-node: ${YamlExporter.yamlStr(ts.exitNode.trim())}")
        block.add("    exit-node-allow-lan-access: ${ts.exitNodeAllowLanAccess}")
    }
    if (ts.dialerProxy.isNotBlank()) block.add("    dialer-proxy: ${YamlExporter.yamlStr(ts.dialerProxy.trim())}")
    val lines = yaml.split('\n').toMutableList()
    val keyRegex = Regex("""^["']?proxies["']?\s*:\s*(.*)$""")
    val keyIdx = lines.indexOfFirst { keyRegex.containsMatchIn(it) }
    if (keyIdx < 0) {
        val head = StringBuilder()
        head.append("proxies:\n")
        block.forEach { head.append(it).append('\n') }
        head.append(yaml)
        return Triple(head.toString(), true, "")
    }
    val inline = keyRegex.find(lines[keyIdx])!!.groupValues[1].trim()
    if (!inline.startsWith("[")) {
        lines.addAll(keyIdx + 1, block)
        return Triple(lines.joinToString("\n"), true, "")
    }
    // 流式 proxies：收集到配平的 ] 为止（含跨行），原节点逐个转块级保全。
    var depth = 0
    var endIdx = keyIdx
    val flowText = StringBuilder()
    var closed = false
    while (endIdx < lines.size && !closed) {
        val part = if (endIdx == keyIdx) inline else lines[endIdx]
        flowText.append(part).append('\n')
        var inSingle = false
        var inDouble = false
        for (c in part) {
            when {
                inSingle -> if (c == '\'') inSingle = false
                inDouble -> if (c == '"') inDouble = false
                c == '\'' -> inSingle = true
                c == '"' -> inDouble = true
                c == '[' || c == '{' -> depth++
                c == ']' || c == '}' -> {
                    depth--
                    if (depth == 0) closed = true
                }
            }
        }
        if (!closed) endIdx++
    }
    if (!closed) {
        // 流式列表未配平：不冒险改写原配置，明确报未注入原因。
        return Triple(yaml, false, "proxies 流式列表未配平（缺少 ]），为保全原节点未注入 Tailscale 出站")
    }
    val inner = flowText.toString().trim().removePrefix("[").let { text ->
        val close = text.lastIndexOf(']')
        if (close >= 0) text.substring(0, close) else text
    }
    val preserved = splitFlowItems(inner).map { "  - $it" }
    val replacement = ArrayList<String>()
    replacement.add("proxies:")
    replacement.addAll(block)
    replacement.addAll(preserved)
    val out = ArrayList<String>()
    out.addAll(lines.subList(0, keyIdx))
    out.addAll(replacement)
    out.addAll(lines.subList(endIdx + 1, lines.size))
    return Triple(out.joinToString("\n"), true, "")
}

/** 按顶层逗号拆分流式集合内容，尊重引号与嵌套 []/{}。 */
internal fun splitFlowItems(inner: String): List<String> {
    val items = ArrayList<String>()
    val cur = StringBuilder()
    var depth = 0
    var inSingle = false
    var inDouble = false
    for (c in inner) {
        when {
            inSingle -> {
                cur.append(c)
                if (c == '\'') inSingle = false
            }
            inDouble -> {
                cur.append(c)
                if (c == '"') inDouble = false
            }
            c == '\'' -> { inSingle = true; cur.append(c) }
            c == '"' -> { inDouble = true; cur.append(c) }
            c == '[' || c == '{' -> { depth++; cur.append(c) }
            c == ']' || c == '}' -> { depth--; cur.append(c) }
            c == ',' && depth == 0 -> {
                val item = cur.toString().trim()
                if (item.isNotEmpty()) items.add(item.replace(Regex("\\s*\n\\s*"), " "))
                cur.clear()
            }
            else -> cur.append(c)
        }
    }
    val last = cur.toString().trim()
    if (last.isNotEmpty()) items.add(last.replace(Regex("\\s*\n\\s*"), " "))
    return items
}

/**
 * PROC-65：一次自家残留进程回收的结果，供诊断日志与单测核对。
 * [found] 为回收前锁定的全部自家目标 pid（PID 文件 + /proc 扫描，去重排序）；
 * [remaining] 为 TERM/KILL（及可能的 su 升级）后仍可观测存活的目标 pid。
 */
internal data class OwnMihomoReapResult(
    val found: List<Int>,
    val remaining: List<Int>,
)

/**
 * PROC-65：判断一段 /proc cmdline 是否为**本应用自己**的 mihomo 内核进程（纯函数，可单测）。
 *
 * 精确匹配三件套，缺一不可，绝不做子串误判：
 * 1. argv0 的 basename 必须是 `libmihomo.so`（内置内核）或 `mihomo`（热更内核），
 *    且 argv0 路径含本应用包名段 `cc.tanin.qingyu`（含 `cc.tanin.qingyu-…` 安装目录段）；
 * 2. `-d` 参数必须精确等于 [dataDir]（本应用 filesDir/mihomo 工作目录）；
 * 3. `-f` 参数必须精确等于 `[dataDir]/config.yaml`（正式配置；`-t` 预检用的是
 *    candidate 文件，天然被排除，不会误杀正在预检的进程）。
 *
 * 因此 Box for Root 等第三方内核（可执行路径不含本包名、`-d` 指向它自己的目录）
 * 以及仅在参数里提到 libmihomo.so 的 grep/编辑器进程都不会匹配。
 * cmdline 可为 NUL 分隔（/proc 原始格式）或空格拼接（个别 ROM / 单测）。
 */
internal fun matchesOwnMihomoCmdline(cmdline: String, dataDir: String): Boolean {
    val dir = dataDir.trim().trimEnd('/')
    if (dir.isEmpty()) return false
    val nulTokens = cmdline.split('\u0000').map { it.trim() }.filter { it.isNotEmpty() }
    if (nulTokens.isEmpty()) return false
    val tokens = if (nulTokens.size == 1 && nulTokens[0].contains(' ')) {
        nulTokens[0].split(Regex("\\s+")).filter { it.isNotEmpty() }
    } else {
        nulTokens
    }
    val argv0 = tokens[0].trim('"', '\'')
    val baseName = argv0.substringAfterLast('/').lowercase(Locale.US)
    if (baseName != MihomoRuntime.BIN_NAME && baseName != "mihomo") return false
    val ownPackageSegment = argv0.split('/').any { segment ->
        segment == "cc.tanin.qingyu" || segment.startsWith("cc.tanin.qingyu-")
    }
    if (!ownPackageSegment) return false
    var workDirArg: String? = null
    var configArg: String? = null
    var i = 1
    while (i < tokens.size) {
        val token = tokens[i]
        when {
            token == "-d" && i + 1 < tokens.size -> { workDirArg = tokens[i + 1]; i += 2 }
            token.startsWith("-d=") -> { workDirArg = token.removePrefix("-d="); i++ }
            token == "-f" && i + 1 < tokens.size -> { configArg = tokens[i + 1]; i += 2 }
            token.startsWith("-f=") -> { configArg = token.removePrefix("-f="); i++ }
            else -> i++
        }
    }
    return workDirArg?.trim()?.trimEnd('/') == dir &&
        configArg?.trim()?.trimEnd('/') == "$dir/${MihomoEngine.CONFIG_NAME}"
}

/** PROC-65：[matchesOwnMihomoCmdline] 的 /proc 原始字节版本。 */
internal fun matchesOwnMihomoCmdline(cmdline: ByteArray, dataDir: String): Boolean =
    matchesOwnMihomoCmdline(String(cmdline, Charsets.UTF_8), dataDir)

/**
 * PROC-65：扫描 [procDir]（默认 /proc，单测可注入临时目录）下数字 pid 目录，
 * 返回 cmdline 精确匹配本应用内核的全部 pid（排序、排除自身 pid 与 pid<=1）。
 * 读不到 cmdline 的进程（已退出 / 无权限 / hidepid）直接跳过——Root 残留由
 * PID 文件兜底锁定（见 [reapOwnMihomoProcesses]）。
 */
internal fun findOwnMihomoPids(procDir: File, dataDir: String): List<Int> {
    val ownPid = runCatching { File(procDir, "self").canonicalFile.name.toIntOrNull() }.getOrNull() ?: -1
    val entries = runCatching { procDir.listFiles() }.getOrNull() ?: return emptyList()
    val found = ArrayList<Int>()
    for (entry in entries) {
        val pid = entry.name.toIntOrNull() ?: continue
        if (pid <= 1 || pid == ownPid) continue
        val cmdline = runCatching { File(entry, "cmdline").readBytes() }.getOrNull() ?: continue
        if (cmdline.isEmpty()) continue
        if (matchesOwnMihomoCmdline(cmdline, dataDir)) found.add(pid)
    }
    return found.sorted()
}

/**
 * PROC-65：回收全部自家 libmihomo.so 残留进程（stop 与冷启动 start 共用）。
 *
 * 目标锁定 = [findOwnMihomoPids] 扫描结果 ∪ [pidFile] 指向的 pid：
 * - PID 文件是 Root 内核的唯一可靠句柄（hidepid 下应用 uid 可能看不到 root 进程）；
 *   但若该 pid 的 cmdline 可读且明确不是自家内核，说明 pid 已被复用，绝不误杀。
 * - 信号顺序：TERM → 短暂等待 → 对残留 KILL → 再等待；[useRoot]=true 时全程经 su；
 *   免 Root 杀不掉（上次 Root 残留、pid 文件已被删等）且 [escalateToRoot]=true 时
 *   升级 su 再 TERM/KILL 一轮。任何失败都不抛异常、不阻塞调用方太久。
 * - 回收干净（[OwnMihomoReapResult.remaining] 为空）后清理 [pidFile] 与过期
 *   [apiPortFile]；仍有残留时保留两者，下次停止/启动可凭 pid 文件重试，
 *   且 api.port 仍与真实监听一致，不制造假状态。
 *
 * [killPids] 可注入以便单测：参数依次为 (pids, force=KILL, useRoot)。
 */
internal fun reapOwnMihomoProcesses(
    dataDir: String,
    procDir: File = File("/proc"),
    pidFile: File? = null,
    apiPortFile: File? = null,
    useRoot: Boolean = false,
    escalateToRoot: Boolean = true,
    killPids: (pids: List<Int>, force: Boolean, useRoot: Boolean) -> Unit = { pids, force, root ->
        defaultKillOwnMihomo(pids, force, root)
    },
    pollIntervalMs: Long = 100L,
    termWaitMs: Long = 800L,
    killWaitMs: Long = 600L,
): OwnMihomoReapResult {
    val pidFilePid = pidFile?.let { file ->
        runCatching { file.readText().trim().toIntOrNull() }.getOrNull()
    } ?: 0
    val targets = ownMihomoTargetPids(procDir, dataDir, pidFilePid)
    if (targets.isEmpty()) {
        // 无残留：顺手清掉过期的 pid/api.port，避免下次误判运行态。
        cleanStaleRuntimeFiles(pidFile, apiPortFile)
        return OwnMihomoReapResult(found = emptyList(), remaining = emptyList())
    }
    DiagLog.add(
        "ENGINE",
        "PROC-65：发现自家 libmihomo.so 进程 ${targets.size} 个（pid=${targets.joinToString(",")}），" +
            "开始回收${if (useRoot) "（经 su）" else ""}",
    )
    var remaining = signalAndWait(targets, false, useRoot, procDir, dataDir, killPids, pollIntervalMs, termWaitMs)
    if (remaining.isNotEmpty()) {
        remaining = signalAndWait(remaining, true, useRoot, procDir, dataDir, killPids, pollIntervalMs, killWaitMs)
    }
    if (remaining.isNotEmpty() && !useRoot && escalateToRoot) {
        DiagLog.add(
            "ENGINE",
            "PROC-65：免 Root 未能回收残留（pid=${remaining.joinToString(",")}，疑似上次 Root 内核），升级 su 重试",
        )
        remaining = signalAndWait(remaining, false, true, procDir, dataDir, killPids, pollIntervalMs, termWaitMs)
        if (remaining.isNotEmpty()) {
            remaining = signalAndWait(remaining, true, true, procDir, dataDir, killPids, pollIntervalMs, killWaitMs)
        }
    }
    if (remaining.isEmpty()) {
        cleanStaleRuntimeFiles(pidFile, apiPortFile)
        DiagLog.add("ENGINE", "PROC-65：自家 libmihomo.so 残留已全部回收，端口/TUN 应已释放，mihomo.pid 与 api.port 已清理")
    }
    return OwnMihomoReapResult(found = targets, remaining = remaining)
}

/** PROC-65：目标 pid = /proc 扫描匹配 ∪ PID 文件 pid（cmdline 可读且非自家时排除，防 pid 复用误杀）。 */
private fun ownMihomoTargetPids(procDir: File, dataDir: String, pidFilePid: Int): List<Int> {
    val targets = findOwnMihomoPids(procDir, dataDir).toMutableSet()
    if (pidFilePid > 1 && pidFilePid !in targets) {
        val cmdline = runCatching { File(File(procDir, pidFilePid.toString()), "cmdline").readBytes() }.getOrNull()
        val readable = cmdline != null && cmdline.isNotEmpty()
        if (!readable || matchesOwnMihomoCmdline(cmdline!!, dataDir)) {
            targets.add(pidFilePid)
        } else {
            DiagLog.add("ENGINE", "PROC-65：mihomo.pid 指向的 pid=$pidFilePid 已不是自家内核（pid 复用），不结束该进程")
        }
    }
    return targets.sorted()
}

/** PROC-65：对 [pids] 发信号并轮询等待其消失，返回仍可观测存活的 pid。 */
private fun signalAndWait(
    pids: List<Int>,
    force: Boolean,
    useRoot: Boolean,
    procDir: File,
    dataDir: String,
    killPids: (List<Int>, Boolean, Boolean) -> Unit,
    pollIntervalMs: Long,
    waitMs: Long,
): List<Int> {
    runCatching { killPids(pids, force, useRoot) }
    var remaining = pids.filter { pid -> ownMihomoPidAlive(procDir, dataDir, pid) }
    var waited = 0L
    while (remaining.isNotEmpty() && waited < waitMs) {
        runCatching { Thread.sleep(pollIntervalMs) }
        waited += pollIntervalMs
        remaining = pids.filter { pid -> ownMihomoPidAlive(procDir, dataDir, pid) }
    }
    return remaining
}

/**
 * PROC-65：目标 pid 是否仍可观测存活。cmdline 可读时以是否仍匹配自家内核为准
 * （pid 被复用即视为已回收）；cmdline 不可读时以 /proc/<pid> 目录是否可见为准
 * （hidepid 下不可见的 Root 进程发完信号后无法观测，按已回收处理，
 * su 包装进程的退出由 stopInternal 另行等待确认）。
 */
private fun ownMihomoPidAlive(procDir: File, dataDir: String, pid: Int): Boolean {
    val pidDir = File(procDir, pid.toString())
    val cmdline = runCatching { File(pidDir, "cmdline").readBytes() }.getOrNull()
    if (cmdline != null && cmdline.isNotEmpty()) {
        return matchesOwnMihomoCmdline(cmdline, dataDir)
    }
    return runCatching { pidDir.exists() }.getOrDefault(false)
}

private fun cleanStaleRuntimeFiles(pidFile: File?, apiPortFile: File?) {
    if (pidFile != null) runCatching { pidFile.delete() }
    if (apiPortFile != null) runCatching { apiPortFile.delete() }
}

/** PROC-65：默认结束实现：Root 批量 `su -c kill`（一次授权），免 Root 用普通 kill；尽力而为。 */
internal fun defaultKillOwnMihomo(pids: List<Int>, force: Boolean, useRoot: Boolean) {
    if (pids.isEmpty()) return
    val signal = if (force) "-9" else "-TERM"
    val command = if (useRoot) {
        listOf("su", "-c", "kill $signal ${pids.joinToString(" ")}")
    } else {
        listOf("kill", signal) + pids.map { it.toString() }
    }
    runCatching {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroy()
    }
}
