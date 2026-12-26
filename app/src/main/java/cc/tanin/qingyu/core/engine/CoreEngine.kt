package cc.tanin.qingyu.core.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 内核实时流量快照（字节/秒）。 */
data class TrafficSnapshot(
    val downBytesPerSec: Long = 0,
    val upBytesPerSec: Long = 0,
    val memoryBytes: Long = 0,
)

/**
 * 代理内核抽象。真机阶段由 mihomo（Clash.Meta）Go 内核实现这一层：
 *
 * - 把 GitHub Actions / 本地构建出的 `libclash.aar` 放进 `app/libs/libclash.aar`，
 *   在 `app/build.gradle.kts` 里加 `implementation(files("libs/libclash.aar"))`；
 * - 用 `MihomoEngine` 实现本接口：把 [start] 的 YAML 写入
 *   `context.filesDir/mihomo/config.yaml`，调用 Go 侧的 `startCore(homeDir, configPath, fd)`，
 *   再把 [QingyuVpnService] establish() 得到的 TUN fd 通过 `detachFd()` 交给内核；
 * - [stop] 调 `stopCore()` 并关闭 fd；[queryTraffic] 从内核 `/traffic` / `clash.traffic` 回调读取。
 *
 * 在 v0.1.0 里只有 [MihomoEngineStub]：它**不会**处理任何真实流量，只负责把
 * 「内核尚未接入」的事实如实写进诊断日志，保证界面与 VPN 生命周期能跑通且不误导用户。
 */
interface CoreEngine {
    val name: String
    val available: Boolean

    fun start(configYaml: String, tunFd: Int?): Boolean

    fun stop()

    fun isRunning(): Boolean

    fun queryTraffic(): TrafficSnapshot

    fun close() {}
}

/** v0.1.0 占位实现：不启动任何真实代理，不夸大能力。 */
class MihomoEngineStub : CoreEngine {
    override val name: String = "mihomo (stub)"
    override val available: Boolean = false
    private var running: Boolean = false

    override fun start(configYaml: String, tunFd: Int?): Boolean {
        running = false
        DiagLog.add("ENGINE", "mihomo 内核尚未接入（libclash.aar 未绑定）；本次配置 ${configYaml.length} 字节，未处理真实流量")
        return false
    }

    override fun stop() {
        if (running) DiagLog.add("ENGINE", "mihomo 内核已停止")
        running = false
    }

    override fun isRunning(): Boolean = running

    override fun queryTraffic(): TrafficSnapshot = TrafficSnapshot()
}

/**
 * 诊断日志环形缓冲（最多 300 条），对应原型里的诊断日志页。
 * 任何模块都可以调用 [add]；界面通过 [lines] 订阅。
 */
object DiagLog {
    private const val MAX_LINES = 300
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Synchronized
    fun add(tag: String, message: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val line = "$stamp [$tag] $message"
        _lines.value = (_lines.value + line).takeLast(MAX_LINES)
    }

    @Synchronized
    fun clear() {
        _lines.value = emptyList()
    }
}
