package cc.tanin.qingyu.core.remote

import android.content.Context
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.model.AppState

/**
 * 根据持久化的 [AppState] 应用远程服务启停（保存配置 / 开关切换 / 重置示例配置时调用）。
 */
object RemoteController {

    fun apply(context: Context, state: AppState) {
        if (state.remoteEnabled && RemoteRuntime.isConfigured(state)) {
            QingyuRemoteService.start(context)
            val host = runCatching { java.net.URI(state.remoteRelayUrl.trim()).host }.getOrNull().orEmpty()
            DiagLog.add("REMOTE", "远程连接已开启：中继 ${host.ifBlank { "已配置" }}（Bearer Token 已保存，共 ${state.remoteDeviceToken.trim().length} 位）")
        } else {
            QingyuRemoteService.stop(context)
        }
    }
}
