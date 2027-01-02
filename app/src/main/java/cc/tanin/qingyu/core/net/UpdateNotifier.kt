package cc.tanin.qingyu.core.net

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import cc.tanin.qingyu.MainActivity
import cc.tanin.qingyu.QingyuApp
import cc.tanin.qingyu.R
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.model.Defaults

/**
 * v0.3.0：远程指令 `check_update` 的检查与通知投递。
 *
 * - 复用 [UpdateManager.fetchLatestRelease]（releases/latest 302 取 tag，不消耗 api.github.com 配额）；
 * - 有新版本时发一条系统通知（渠道 `qingyu_updates`，点按打开轻羽）；无新版本 / 失败只写诊断日志；
 * - Android 13+ 需要 POST_NOTIFICATIONS 已授权且系统通知总开关开启，否则静默跳过通知（日志仍记录）；
 *   v0.3.2：返回结果里带 `notified: false` + 明确的 `reason`（如 `notification_permission_denied`），
 *   让 `/mcp` 的 `check_update` 回执一眼看出为什么没弹通知。
 */
object UpdateNotifier {

    const val CHANNEL_ID = "qingyu_updates"
    const val CHANNEL_NAME = "软件更新"
    const val NOTIFICATION_ID = 2001

    data class CheckResult(
        val ok: Boolean,
        val newer: Boolean,
        val currentVersion: String,
        val latestVersion: String = "",
        val message: String,
        val downloadUrl: String = "",
        val htmlUrl: String = "",
        val notified: Boolean = false,
        /** 未发通知的原因：notification_permission_denied / notifications_disabled / notify_disabled_by_command / notify_failed；已发或无需发时为空。 */
        val reason: String = "",
    )

    /** 检查最新 Release；有新版时按需发通知。v0.3.6：遵守 App 里保存的更新下载通道（自动 / 本机代理 / 镜像加速 / 直连）。 */
    suspend fun checkAndNotify(context: Context, notify: Boolean = true): CheckResult {
        val current = Defaults.APP_VERSION
        val betaChannel = UpdateManager.isBetaChannel()
        val betaTag = UpdateManager.currentBetaPreviewTag()
        val currentLabel = if (betaChannel) betaTag else "v$current"
        val state = (context.applicationContext as? QingyuApp)?.latestState
        val config = state?.let { UpdateDownloadConfig.fromState(it) } ?: UpdateDownloadConfig()
        return UpdateManager.fetchLatestRelease(current, config).fold(
            onSuccess = { release ->
                val newer = if (betaChannel) {
                    UpdateManager.isNewerBetaPreview(release.tag_name, betaTag)
                } else {
                    UpdateManager.isNewerVersion(release.tag_name, current)
                }
                val label = UpdateManager.versionLabel(release.tag_name)
                val asset = UpdateManager.pickApkAsset(release.assets)
                if (newer) {
                    val blockedReason = if (notify) notificationBlockedReason(context) else "notify_disabled_by_command"
                    val notified = if (notify) postNewVersionNotification(context, label, release.body, currentLabel, betaChannel) else false
                    val reason = when {
                        notified -> ""
                        blockedReason.isNotBlank() -> blockedReason
                        else -> "notify_failed"
                    }
                    DiagLog.add(
                        "UPDATE",
                        "远程指令 check_update：发现${if (betaChannel) "新预览版" else "新版本"} $label（当前 $currentLabel）" +
                            if (notified) " · 已发系统通知" else " · 通知未发送（reason=$reason）"
                    )
                    CheckResult(
                        ok = true,
                        newer = true,
                        currentVersion = current,
                        latestVersion = label,
                        message = if (notified) "发现${if (betaChannel) "新预览版" else "新版本"} $label"
                        else "发现${if (betaChannel) "新预览版" else "新版本"} $label（通知未发送：$reason）",
                        downloadUrl = asset?.browser_download_url.orEmpty(),
                        htmlUrl = release.html_url,
                        notified = notified,
                        reason = reason,
                    )
                } else {
                    DiagLog.add("UPDATE", "远程指令 check_update：已是最新${if (betaChannel) "预览版" else "版本"} $currentLabel（远端 $label）")
                    CheckResult(
                        ok = true,
                        newer = false,
                        currentVersion = current,
                        latestVersion = label,
                        message = if (betaChannel) "已是最新预览版" else "已是最新版本 v$current",
                        htmlUrl = release.html_url,
                    )
                }
            },
            onFailure = { e ->
                val msg = e.message ?: "检查更新失败"
                DiagLog.add("UPDATE", "远程指令 check_update 失败：$msg")
                CheckResult(ok = false, newer = false, currentVersion = current, message = msg)
            },
        )
    }

    /** 当前无法发通知的原因；空串表示权限与总开关都正常（可以尝试发通知）。 */
    fun notificationBlockedReason(context: Context): String {
        // Android 13+ 先看运行时权限：未授权时 areNotificationsEnabled() 也会是 false，要报出更准确的原因
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return "notification_permission_denied"
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return "notifications_disabled"
        if (!manager.areNotificationsEnabled()) return "notifications_disabled"
        return ""
    }

    /** 发新版本通知；返回是否真正提交给 NotificationManager。 */
    fun postNewVersionNotification(
        context: Context,
        versionLabel: String,
        releaseBody: String = "",
        currentLabel: String = "v${Defaults.APP_VERSION}",
        preview: Boolean = false,
    ): Boolean = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (notificationBlockedReason(context).isNotEmpty()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "轻羽新版本 / 内核更新提醒"
            }
            manager.createNotificationChannel(channel)
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = "当前 $currentLabel，已发布 $versionLabel。点按打开轻羽：设置 → 软件更新。"
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_qingyu)
            .setContentTitle("轻羽有新${if (preview) "预览版" else "版本"} $versionLabel")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (releaseBody.isBlank()) text else "$text\n${releaseBody.take(200)}"))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        true
    }.getOrDefault(false)
}
