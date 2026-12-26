package cc.tanin.qingyu.core.engine

import cc.tanin.qingyu.core.model.AppState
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
 * 代理内核抽象。v0.2.0 由 [MihomoEngine]（MetaCubeX/mihomo 真内核，可执行文件 libmihomo.so）实现：
 *
 * - [start]：把当前 [AppState] 导出为 mihomo YAML 写入 `filesDir/mihomo/config.yaml`，
 *   注入 `external-controller: 127.0.0.1:9090` 与随机 per-install `secret`；
 *   Root 模式通过 `su -c` 直开 `/dev/tun`，免 Root 模式以应用进程运行本地混合端口 7890；
 *   启动后必须轮询 `GET /version` 验证内核真的在跑，成功才返回 true。
 * - [stop]：按 PID / 进程句柄停止内核并清理。
 * - [queryTraffic]：读取 [MihomoRuntime.traffic]（由 `/traffic` 流式推送更新）。
 *
 * 旧版 v0.1.x 的 `MihomoEngineStub`（占位、不处理流量）已随 0.2.0 移除。
 */
interface CoreEngine {
    val name: String
    val available: Boolean

    fun start(state: AppState, tunFd: Int?): Boolean

    fun stop()

    fun isRunning(): Boolean

    fun queryTraffic(): TrafficSnapshot

    fun close() {}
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
