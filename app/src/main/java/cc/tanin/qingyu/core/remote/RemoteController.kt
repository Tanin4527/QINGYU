package cc.tanin.qingyu.core.remote

import android.content.Context
import android.os.Build
import android.provider.Settings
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

    /**
     * v0.3.16 · DEV-49：本机稳定设备标识（零手工填写，纯确定性）。
     *
     * 由机型归一化名 + `Settings.Secure.ANDROID_ID` 的 SHA-256 前 6 位组成；
     * 读取异常或为空时依次回落到 Build 指纹字段，仍为空则由 [DeviceId] 安全降级。
     */
    fun deviceId(context: Context): String {
        val model = runCatching { Build.MODEL }.getOrNull().orEmpty()
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        val fallback = runCatching { "${Build.BRAND}/${Build.DEVICE}/${Build.FINGERPRINT}" }.getOrNull().orEmpty()
        return DeviceId.format(model, androidId, fallback)
    }
}
