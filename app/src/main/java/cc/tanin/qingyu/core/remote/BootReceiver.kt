package cc.tanin.qingyu.core.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cc.tanin.qingyu.QingyuApp
import cc.tanin.qingyu.core.engine.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 开机自启（Layer 1）：设备重启完成后读取本机 DataStore，若 `remoteEnabled == true` 且已配置
 * Relay URL / Device Token，就自动拉起 [QingyuRemoteService]（START_STICKY 前台服务）。
 *
 * 免 Root 与 Root 模式都生效；Root 模式另有 Layer 2 的 `/data/adb/service.d/99-qingyu-remote.sh`
 * 独立守护，在 App 进程尚未启动或被系统杀掉时先一步心跳并复活 App 远程服务。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) return
        val appContext = context.applicationContext
        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val app = appContext as? QingyuApp
                val state = runCatching { app?.configStore?.state?.first() }.getOrNull()
                if (state != null && state.remoteEnabled && RemoteRuntime.isConfigured(state)) {
                    DiagLog.add("REMOTE", "开机自启：远程连接已开启，拉起 QingyuRemoteService")
                    QingyuRemoteService.start(appContext)
                }
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}
