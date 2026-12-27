package cc.tanin.qingyu.ui.components

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import cc.tanin.qingyu.ui.theme.LocalQyColors

/**
 * v0.3.2：Android 13+ 未授予 POST_NOTIFICATIONS（或系统通知总开关关闭）时，
 * 在「设置 → 软件更新」/ 设置主页顶部显示一条紧凑的一键引导横幅：
 * - 首次点按用 ActivityResultContracts.RequestPermission 弹系统授权；
 * - 被拒或系统总开关关闭时回落到应用通知设置页。
 * 远程 `check_update` 只有拿到通知权限才能弹出更新提醒（否则回执 reason=notification_permission_denied）。
 */
@Composable
fun NotificationPermissionBanner(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    val lifecycleOwner = context as? LifecycleOwner
    var blocked by remember { mutableStateOf(notificationsBlocked(context)) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        blocked = notificationsBlocked(context)
        if (!granted) openNotificationSettings(context)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) blocked = notificationsBlocked(context)
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { lifecycleOwner?.lifecycle?.removeObserver(observer) }
    }

    if (!blocked) return

    val shape = RoundedCornerShape(if (compact) 14.dp else 18.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.warnSoft)
            .border(0.5.dp, c.warn.copy(alpha = 0.4f), shape)
            .clickable {
                val needsRuntimePermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (needsRuntimePermission) {
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    openNotificationSettings(context)
                }
            }
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "开启通知权限以接收推更新",
                    color = c.text,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!compact) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Android 13+ 未授权通知时，远程 check_update 只能返回 notified: false（notification_permission_denied），无法弹出更新提醒。",
                        color = c.text2,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(text = "一键开启 ›", color = c.warn, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** 通知是否被挡住（Android 13+ 未授权通知权限，或系统通知总开关关闭）。 */
fun notificationsBlocked(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        return true
    }
    val manager = context.getSystemService(NotificationManager::class.java) ?: return true
    return !manager.areNotificationsEnabled()
}

/** 打开系统里的本应用通知设置页。 */
fun openNotificationSettings(context: Context) {
    runCatching {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            )
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
