package cc.tanin.qingyu.core.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import cc.tanin.qingyu.MainActivity
import cc.tanin.qingyu.R
import cc.tanin.qingyu.core.engine.CoreEngine
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoEngineStub
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.root.RootManager

/**
 * 轻羽 Android `VpnService` 生命周期脚手架（免 Root 模式）。
 *
 * 当前 v0.1.0 的诚实边界：
 * - 只建立 VPN 接口（TUN）与前台通知，**不添加任何路由**，因此不会接管/劫持用户流量；
 * - 内核 [MihomoEngineStub] 尚未接入 `libclash.aar`，不会处理真实流量；
 * - 接入 mihomo 后，把 `tunInterface.detachFd()` 交给 Go 内核并在 `Builder` 里
 *   `addRoute("0.0.0.0", 0)` / `addAddress(...)` 即可接管全部流量。
 *
 * Root 模式下真机阶段走 TPROXY / iptables（[RootManager]），不占用 VPN 图标。
 */
class QingyuVpnService : VpnService() {

    companion object {
        const val ACTION_START = "cc.tanin.qingyu.action.START_VPN"
        const val ACTION_STOP = "cc.tanin.qingyu.action.STOP_VPN"
        const val EXTRA_RUN_MODE = "extra_run_mode"
        const val BROADCAST_STATUS = "cc.tanin.qingyu.broadcast.VPN_STATUS"
        const val EXTRA_CONNECTED = "connected"
        const val EXTRA_ENGINE = "engine"

        private const val CHANNEL_ID = "qingyu_vpn"
        private const val NOTIFICATION_ID = 1001

        private var instance: QingyuVpnService? = null

        fun isRunning(): Boolean = instance?.established == true

        fun start(context: Context, runMode: String) {
            val intent = Intent(context, QingyuVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RUN_MODE, runMode)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, QingyuVpnService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }.onFailure {
                context.stopService(Intent(context, QingyuVpnService::class.java))
            }
        }
    }

    private val engine: CoreEngine = MihomoEngineStub()
    private var established: Boolean = false
    private var tunInterface: ParcelFileDescriptor? = null
    private var currentRunMode: RunMode = RunMode.VPN

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startVpn(RunMode.fromKey(intent?.getStringExtra(EXTRA_RUN_MODE)))
        }
        return START_STICKY
    }

    override fun onRevoke() {
        DiagLog.add("VPN", "系统或其他 VPN 应用撤销了轻羽的 VPN 权限")
        stopVpn()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        instance = null
        super.onDestroy()
    }

    private fun startVpn(runMode: RunMode) {
        currentRunMode = runMode
        startForegroundCompat()

        if (!established) {
            if (runMode == RunMode.VPN) {
                val builder = Builder()
                    .setSession("轻羽")
                    .setMtu(1500)
                // 无路由占位：TUN 接口存在但不捕获任何流量，直到 mihomo 内核接入。
                val pfd = runCatching { builder.establish() }.getOrNull()
                tunInterface = pfd
                established = pfd != null
            } else {
                // Root 模式：真机阶段走 TPROXY / iptables；v0.1.0 只检测 su。
                established = RootManager.checkRoot().available
            }
        }

        val configNote = if (engine.available) "mihomo 已启动" else "内核待接入"
        DiagLog.add(
            "VPN",
            when (runMode) {
                RunMode.VPN -> "免 Root 模式：VpnService ${if (established) "已建立（无路由占位）" else "建立失败"} · $configNote"
                RunMode.ROOT -> "Root 模式：${if (established) "已检测到 su" else "未检测到 su（仅保存配置）"} · $configNote"
            }
        )
        updateNotification()
        broadcastStatus()
    }

    private fun stopVpn() {
        engine.stop()
        runCatching { tunInterface?.close() }
        tunInterface = null
        if (established) DiagLog.add("VPN", "轻羽连接已断开")
        established = false
        broadcastStatus()
    }

    private fun broadcastStatus() {
        val intent = Intent(BROADCAST_STATUS)
            .setPackage(packageName)
            .putExtra(EXTRA_CONNECTED, established)
            .putExtra(EXTRA_ENGINE, engine.available)
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.vpn_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = getString(R.string.vpn_channel_desc) }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, QingyuVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val modeLabel = if (currentRunMode == RunMode.ROOT) "Root 模式" else "免 Root 模式"
        val engineLabel = if (engine.available) "mihomo 运行中" else "内核待接入（未接管流量）"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_qingyu)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText("$modeLabel · $engineLabel")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.vpn_action_stop), stopIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundCompat() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        }.onFailure { DiagLog.add("VPN", "前台通知启动失败：${it.message}") }
    }

    private fun updateNotification() {
        runCatching {
            val manager = NotificationManagerCompat.from(this)
            if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }
}
