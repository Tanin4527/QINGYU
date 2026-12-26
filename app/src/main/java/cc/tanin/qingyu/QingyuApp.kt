package cc.tanin.qingyu

import android.app.Application
import cc.tanin.qingyu.core.data.ConfigStore
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.model.AppState

/**
 * 轻羽 Application：
 * - 持有全局唯一的 [ConfigStore]（DataStore Preferences）；
 * - 持有最近一次内存中的 [latestState]（同进程内 VpnService 启动 mihomo 内核时直接读取，不等待 DataStore 异步写盘）；
 * - 启动时写入一条诊断日志（对应原型 addLog("APP", ...)）。
 */
class QingyuApp : Application() {

    lateinit var configStore: ConfigStore
        private set

    @Volatile
    var latestState: AppState = AppState()
        private set

    /** 是否已从 DataStore 或 ViewModel 写入过真实状态（false 时 latestState 只是默认示例数据）。 */
    @Volatile
    var stateLoaded: Boolean = false
        private set

    fun updateState(state: AppState) {
        latestState = state
        stateLoaded = true
    }

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore(this)
        latestState = AppState()
        DiagLog.add("APP", "轻羽 v${BuildConfig.VERSION_NAME} 启动 · 内置 mihomo 真内核（Root 直开 TUN / 免 Root 本机混合端口）")
    }
}
