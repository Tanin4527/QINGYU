package cc.tanin.qingyu

import android.app.Application
import cc.tanin.qingyu.core.data.ConfigStore
import cc.tanin.qingyu.core.engine.DiagLog

/**
 * 轻羽 Application：
 * - 持有全局唯一的 [ConfigStore]（DataStore Preferences）；
 * - 启动时写入一条诊断日志（对应原型 addLog("APP", ...)）。
 */
class QingyuApp : Application() {

    lateinit var configStore: ConfigStore
        private set

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore(this)
        DiagLog.add("APP", "轻羽 v${BuildConfig.VERSION_NAME} 启动 · 双运行模式（免 Root / Root）")
    }
}
