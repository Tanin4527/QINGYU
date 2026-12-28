package cc.tanin.qingyu.core.engine

import android.content.Context
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.model.TailscaleConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import java.io.File
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit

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
    const val API_PORT = 9090
    const val MIXED_PORT = 7890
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

    internal fun setApi(client: MihomoApiClient?) {
        api = client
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
 *   `mixed-port: 7890` 与本地控制器 `127.0.0.1:9090`。官方 Android 二进制在非 Root 下无法读取
 *   `/data/system/packages.xml` 构建 TUN 规则，因此免 Root 不启用 mihomo 自己的 TUN；系统级流量接管需要 Root 模式。
 * - **启动校验**：启动后轮询 `GET /version`（免 Root 5 秒 / Root 8 秒，含授权弹窗时间），
 *   只有真实拿到版本号才把状态切为已连接；任何失败（二进制缺失、不可执行、su 被拒、配置错误、超时）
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
        val modeLabel = if (root) "Root · 直开 /dev/tun" else "免 Root · 本机混合端口 ${MihomoRuntime.MIXED_PORT}"
        val dir = workDir
        if (!dir.exists() && !dir.mkdirs()) {
            return failBeforeStop("无法创建内核工作目录：${dir.absolutePath}", wasActive)
        }

        val secret = ensureSecret()
        val api = MihomoApiClient("http://${MihomoRuntime.API_HOST}:${MihomoRuntime.API_PORT}") { secret }

        val configFile = File(dir, CONFIG_NAME)
        val candidateFile = File(dir, CANDIDATE_NAME)
        val yaml = buildRuntimeYaml(state, secret)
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
        if (root && state.rootOpts.tproxy) {
            DiagLog.add(
                "ENGINE",
                "Root TPROXY 尚未实现：不写入 tproxy-port、不执行任何 iptables 规则；Root 模式流量一律由 mihomo 直开 /dev/tun 接管（直开 TUN）"
            )
        }

        // v0.3.0：优先热更内核，缺失 / 校验失败 / 启动失败时自动回落到 APK 内置 libmihomo.so
        val candidates = candidateBinaries()
        if (candidates.isEmpty()) {
            return failBeforeStop(
                "未找到 mihomo 内核：热更目录（${hotCoreBin.absolutePath}）与内置 ${MihomoRuntime.BIN_NAME}（${bundledBin.absolutePath}）均不存在；" +
                    "请确认安装的是含 arm64-v8a 内核的 0.3.10 安装包",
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
            val keepNote = if (wasActive) "旧隧道保持运行，未停止" else "未启动内核"
            return failBeforeStop(
                "mihomo -t 预检失败，$keepNote：${precheckErrors.joinToString("；")}",
                wasActive,
            )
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
            MihomoRuntime.setApi(null)
            return fail("候选配置预检已通过，但写入正式配置失败：$err")
        }
        DiagLog.add("ENGINE", "候选配置已转正为 ${configFile.absolutePath}，开始启动预检通过的内核")
        MihomoRuntime.setApi(api)
        MihomoRuntime.setVersion("")

        var lastError = ""
        for ((idx, candidate) in prechecked.withIndex()) {
            val (label, bin) = candidate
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
            } else if (waitUntilReady(api, root, dir, modeLabel, label)) {
                activeBinaryLabel = label
                return true
            } else {
                lastError = MihomoRuntime.lastError.value.ifBlank { "mihomo 内核未就绪（$label）" }
                stopInternal(keepError = true)
            }
            if (idx < prechecked.lastIndex) {
                DiagLog.add("ENGINE", "[$label] 启动失败，自动回落到下一个内核：$lastError")
            }
        }
        MihomoRuntime.setApi(null)
        return fail(lastError.ifBlank { "mihomo 内核未就绪（预检通过的内核均启动失败）" })
    }

    @Synchronized
    override fun stop() {
        if (!active && appProcess == null && rootProcess == null) {
            MihomoRuntime.setRunning(false)
            MihomoRuntime.setApi(null)
            return
        }
        stopInternal()
    }

    override fun isRunning(): Boolean = active || MihomoRuntime.running.value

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

    private fun waitUntilReady(api: MihomoApiClient, root: Boolean, dir: File, modeLabel: String, sourceLabel: String): Boolean {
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
                version = probe.getOrThrow()
                break
            }
            lastProbe = probe.exceptionOrNull()?.message ?: "无响应"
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
            "mihomo 内核已就绪：$version · $modeLabel · 来源 [$sourceLabel]$versionNote · GET /version 校验通过（控制器 127.0.0.1:${MihomoRuntime.API_PORT}）"
        )
        startStreaming(api)
        startWatch(api)
        return true
    }

    private fun startStreaming(api: MihomoApiClient) {
        trafficCall?.cancel()
        trafficCall = api.openTrafficStream { snapshot ->
            lastTrafficAt = System.currentTimeMillis()
            MihomoRuntime.setTraffic(snapshot)
        }
    }

    private fun startWatch(api: MihomoApiClient) {
        watchThread?.interrupt()
        val t = Thread({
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
                api.fetchConnections().onSuccess { MihomoRuntime.setConnections(it) }
                if (System.currentTimeMillis() - lastTrafficAt > 4000) {
                    api.fetchTrafficOnce().onSuccess {
                        lastTrafficAt = System.currentTimeMillis()
                        MihomoRuntime.setTraffic(it)
                    }
                }
            }
        }, "qingyu-mihomo-watch")
        t.isDaemon = true
        watchThread = t
        t.start()
    }

    private fun handleUnexpectedExit() {
        val wasActive = active
        active = false
        trafficCall?.cancel()
        trafficCall = null
        val code = runCatching { (appProcess ?: rootProcess)?.exitValue() }.getOrNull()
        val detail = collectFailureDetail(workDir)
        val msg = "mihomo 进程已退出${if (code != null) "（exit=$code）" else ""}${if (detail.isNotBlank()) " · $detail" else ""}"
        DiagLog.add("ENGINE", msg)
        appProcess = null
        rootProcess = null
        runCatching { File(workDir, PID_NAME).delete() }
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
        watchThread?.interrupt()
        watchThread = null
        trafficCall?.cancel()
        trafficCall = null

        val root = rootProcess
        if (root != null) {
            val pid = readPid()
            if (pid > 0) runSuQuiet("kill $pid")
            val exited = runCatching { root.waitFor(1200, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) {
                if (pid > 0) runSuQuiet("kill -9 $pid")
                runCatching { root.destroy() }
            }
            rootProcess = null
        }
        val app = appProcess
        if (app != null) {
            runCatching { app.destroy() }
            val exited = runCatching { app.waitFor(1000, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) runCatching { app.destroyForcibly() }
            appProcess = null
        }
        runCatching { File(workDir, PID_NAME).delete() }
        MihomoRuntime.setApi(null)
        MihomoRuntime.setRunning(false)
        if (!keepError) MihomoRuntime.setError("")
        if (wasRunning) DiagLog.add("ENGINE", "mihomo 内核已停止")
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
        val body = stripManagedTopLevel(base, managedExtra)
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
        sb.append("external-controller: ${MihomoRuntime.API_HOST}:${MihomoRuntime.API_PORT}\n")
        sb.append("secret: ${YamlExporter.yamlStr(secret)}\n")
        sb.append("mixed-port: ${MihomoRuntime.MIXED_PORT}\n")
        if (gfp.isNotEmpty()) sb.append("global-client-fingerprint: $gfp\n")
        sb.append("allow-lan: ${state.general.allowWifiAccess}\n")
        if (state.general.allowWifiAccess) sb.append("bind-address: \"*\"\n")
        if (state.runMode == RunMode.ROOT) {
            val excludePkgs = LinkedHashSet<String>()
            // 保留自定义 YAML 里原有的 exclude-package，并强制补入轻羽自身包名（防自断联）
            excludePkgs.addAll(RuntimeGuardrails.extractTunExcludePackages(base))
            excludePkgs.add(RuntimeGuardrails.SELF_PACKAGE)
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
            sb.append("  auto-detect-interface: true\n")
            sb.append("  dns-hijack:\n")
            hijack.forEach { sb.append("    - ${YamlExporter.yamlStr(it)}\n") }
            if (bypass.isNotEmpty()) {
                sb.append("  route-exclude-address:\n")
                bypass.forEach { sb.append("    - ${YamlExporter.yamlStr(it)}\n") }
            }
            // v0.3.2 防自断联：轻羽自身永远不进 TUN（否则节点不通时会把远程诊断 / 更新下载一起黑洞）
            sb.append("  exclude-package:\n")
            excludePkgs.forEach { sb.append("    - ${YamlExporter.yamlStr(it)}\n") }
            if (state.rootOpts.tproxy) {
                sb.append("  # TPROXY（iptables）尚未实现：不写入 tproxy-port，Root 流量一律由 /dev/tun 接管\n")
            }
        } else {
            sb.append("# 免 Root：不启用 tun（官方 Android 二进制在非 Root 下无法读取 /data/system/packages.xml 构建 TUN 规则）；\n")
            sb.append("# 本机 HTTP/SOCKS5 混合代理监听 127.0.0.1:${MihomoRuntime.MIXED_PORT}（开启局域网共享时对外网卡可访问）。\n")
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
            "防呆护栏已注入：tun.exclude-package 含 ${RuntimeGuardrails.SELF_PACKAGE}；保底直连规则置顶 ${RuntimeGuardrails.relayDirectRules(state.remoteRelayUrl).joinToString(" | ")}"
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
    private fun injectTailscaleProxy(yaml: String, ts: TailscaleConfig): Triple<String, Boolean, String> {
        val name = TailscaleConfig.PROXY_NAME
        val exists = Regex("(?m)^\\s*-\\s*name:\\s*[\"']?${Regex.escape(name)}[\"']?\\s*$").containsMatchIn(yaml)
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
        val keyIdx = lines.indexOfFirst { Regex("^proxies\\s*:").containsMatchIn(it) }
        return when {
            keyIdx < 0 -> {
                val head = StringBuilder()
                head.append("proxies:\n")
                block.forEach { head.append(it).append('\n') }
                head.append(yaml)
                Triple(head.toString(), true, "")
            }
            lines[keyIdx].substringAfter(':', "").trim().startsWith("[") -> {
                lines[keyIdx] = "proxies:"
                lines.addAll(keyIdx + 1, block)
                Triple(lines.joinToString("\n"), true, "")
            }
            else -> {
                lines.addAll(keyIdx + 1, block)
                Triple(lines.joinToString("\n"), true, "")
            }
        }
    }

    /** 旧入口名保留为委托：纯逻辑已抽到同文件顶层 [stripManagedTopLevelKeys] 以便单测。 */
    private fun stripManagedTopLevel(yaml: String, extraManaged: Set<String> = emptySet()): String =
        stripManagedTopLevelKeys(yaml, extraManaged)

    companion object {
        const val WORK_DIR = "mihomo"
        const val CONFIG_NAME = "config.yaml"
        const val CANDIDATE_NAME = "config.yaml.candidate"
        const val SECRET_NAME = "controller.secret"
        const val PID_NAME = "mihomo.pid"
        const val LOG_NAME = "mihomo.log"
        const val SU_LOG_NAME = "su.log"
        const val RUN_SCRIPT_NAME = "run.sh"
        private const val PRECHECK_TIMEOUT_MS = 10_000L
        private const val ROOT_PRECHECK_TIMEOUT_MS = 15_000L
        private const val PRECHECK_OUTPUT_LIMIT = 12_000
    }
}

/**
 * S-03：剥离基础 YAML 里由轻羽运行时统一管理的顶层键，返回剥离后的 YAML。
 *
 * 托管集合除原有的 tun / 端口 / 控制器 / allow-lan / sniffer 外，扩容覆盖
 * listeners、external-doh-server、external-ui、external-ui-url、external-ui-name、
 * tunnels、authentication、skip-auth-prefixes、lan-allowed-ips、lan-disallowed-ips、
 * interface-name、routing-mark、experimental、profile；[extraManaged] 再叠加
 * 调用方按状态决定的键（如 geox-url、global-client-fingerprint）。
 *
 * 只按顶层键名精确匹配：external-controller-cors、hosts、proxies、dns、rules
 * 等用户配置一律保留，嵌套的同名键也不受影响。被剥掉的键（去重、按出现顺序）
 * 写进 [DiagLog]，方便诊断页核对自定义 YAML 到底被托管了什么。
 */
internal fun stripManagedTopLevelKeys(yaml: String, extraManaged: Set<String> = emptySet()): String {
    val managed = setOf(
        "tun", "external-controller", "secret", "mixed-port", "allow-lan", "bind-address", "tproxy-port",
        "port", "socks-port", "redir-port", "external-controller-tls", "external-controller-unix", "external-controller-pipe",
        "sniffer",
        "listeners", "external-doh-server", "external-ui", "external-ui-url", "external-ui-name",
        "tunnels", "authentication", "skip-auth-prefixes", "lan-allowed-ips", "lan-disallowed-ips",
        "interface-name", "routing-mark", "experimental", "profile",
    ) + extraManaged
    val out = ArrayList<String>()
    val stripped = LinkedHashSet<String>()
    var skipping = false
    val topKey = Regex("""^["']?([A-Za-z0-9_-]+)["']?\s*:""")
    for (line in yaml.split('\n')) {
        val m = topKey.find(line)
        if (m != null) {
            val key = m.groupValues[1]
            skipping = key in managed
            if (skipping) {
                stripped.add(key)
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
    if (stripped.isNotEmpty()) {
        DiagLog.add(
            "ENGINE",
            "基础 YAML 托管顶层键已剥离：${stripped.joinToString("、")}（由轻羽运行时统一注入/管理）",
        )
    }
    return out.joinToString("\n")
}
