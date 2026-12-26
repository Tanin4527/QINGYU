package cc.tanin.qingyu.core.remote

import cc.tanin.qingyu.core.model.AppState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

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

    /** Relay URL 与 Device Token 是否都已填写（默认都是空字符串，绝不硬编码）。 */
    fun isConfigured(state: AppState): Boolean =
        state.remoteRelayUrl.isNotBlank() && state.remoteDeviceToken.isNotBlank()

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
