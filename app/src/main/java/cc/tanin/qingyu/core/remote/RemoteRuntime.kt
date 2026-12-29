package cc.tanin.qingyu.core.remote

import cc.tanin.qingyu.core.model.AppState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI

/**
 * 远程诊断 / 白名单控制的进程内运行时状态（[QingyuRemoteService] 写入，UI 只读）。
 *
 * 与 [AppState]（持久化配置）分开：心跳时间 / 在线状态每 10 秒变化一次，放进 AppState 会频繁写盘。
 */
object RemoteRuntime {

    data class State(
        /** 远程前台服务是否存活 */
        val running: Boolean = false,
        /** 最近一次心跳是否成功 */
        val online: Boolean = false,
        /** 最近一次心跳失败、正在按退避间隔重试 */
        val retrying: Boolean = false,
        val lastHeartbeatAt: Long = 0L,
        val lastAttemptAt: Long = 0L,
        val lastError: String = "",
        val handledCommands: Int = 0,
        val lastCommandAt: Long = 0L,
        val lastCommandSummary: String = "",
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** 远程指令（set_mode / select_proxy）更新本地 AppState 后广播给存活的 ViewModel，让界面同步。 */
    private val _stateUpdates = MutableSharedFlow<AppState>(extraBufferCapacity = 8)
    val stateUpdates: SharedFlow<AppState> = _stateUpdates.asSharedFlow()

    fun update(transform: (State) -> State) {
        _state.value = transform(_state.value)
    }

    fun reset() {
        _state.value = _state.value.copy(running = false, online = false, retrying = false)
    }

    fun emitStateUpdate(state: AppState) {
        _stateUpdates.tryEmit(state)
    }

    /**
     * Relay URL 与 Device Token 是否都已填写且 URL 安全（默认都是空字符串，绝不硬编码）。
     *
     * REMOTE-71 / S5：Device Token 会随心跳以 Bearer 头发出，禁止非 loopback 的 `http://`
     * 明文 relay，避免令牌与远程指令在链路上被窃听 / 篡改。`https://` 任意 host 可用；
     * `http://` 只允许本机 loopback（localhost / 127.0.0.0/8 / ::1）供本地调试；
     * 其他 scheme、无 host、带 userinfo 的 URL 一律视为未配置。
     */
    fun isConfigured(state: AppState): Boolean =
        state.remoteDeviceToken.isNotBlank() && isRelayUrlAllowed(state.remoteRelayUrl)

    /** Relay URL 是否允许使用：https 任意 host；http 仅 loopback；其余拒绝。 */
    fun isRelayUrlAllowed(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val host = uri.host?.trim()?.trim('[', ']')?.trimEnd('.')?.lowercase().orEmpty()
        if (host.isBlank() || !uri.userInfo.isNullOrBlank()) return false
        return when (uri.scheme?.lowercase()) {
            "https" -> true
            "http" -> isLoopbackHost(host)
            else -> false
        }
    }

    private fun isLoopbackHost(host: String): Boolean {
        if (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1") return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        return octets.all { it in 0..255 } && octets[0] == 127
    }

    /** 连接状态胶囊文字：已关闭 / 未配置 / 已断开 / 重连中 / 在线 · 刚刚心跳 */
    fun statusLabel(state: AppState, s: State, nowMs: Long = System.currentTimeMillis()): String {
        if (!state.remoteEnabled) return "已关闭"
        if (!isConfigured(state)) return "未配置"
        if (s.online) {
            val ageSec = ((nowMs - s.lastHeartbeatAt) / 1000L).coerceAtLeast(0L)
            return if (ageSec <= 15L) "在线 · 刚刚心跳" else "在线 · ${ageSec}秒前心跳"
        }
        if (!s.running) return "已断开"
        return "重连中"
    }
}
