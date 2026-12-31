package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.remote.RemoteController
import cc.tanin.qingyu.core.remote.RemoteRuntime
import cc.tanin.qingyu.core.remote.RootDaemonInstaller
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.StatusPill
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「AI / MCP 远程连接」全屏页（v0.2.1）：
 * - 总开关 + Relay URL + Device Token（密码框，支持显示 / 隐藏与一键粘贴）；
 * - 连接状态胶囊（已关闭 / 未配置 / 已断开 / 重连中 / 在线 · 刚刚心跳）+ 最近心跳与错误；
 * - 一键「忽略电池优化」；
 * - Root 专属：一键安装 / 卸载开机常驻守护（Magisk / KernelSU service.d）+ 实时状态探测；
 * - 明确的隐私声明：默认只上传脱敏诊断日志、状态、连接域名与速率。
 */
@Composable
fun RemoteControlScreen(
    state: AppState,
    remoteState: RemoteRuntime.State,
    daemonStatus: RootDaemonInstaller.DaemonStatus?,
    onBack: () -> Unit,
    onSaveConfig: (Boolean, String, String) -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onPing: () -> Unit,
    onInstallDaemon: () -> Unit,
    onUninstallDaemon: () -> Unit,
    onRefreshDaemon: () -> Unit,
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val deviceId = remember(context) { RemoteController.deviceId(context) }

    var relayUrl by remember(state.remoteRelayUrl) { mutableStateOf(state.remoteRelayUrl) }
    var token by remember(state.remoteDeviceToken) { mutableStateOf(state.remoteDeviceToken) }
    var showToken by remember { mutableStateOf(false) }
    var batteryIgnored by remember { mutableStateOf(isIgnoringBattery(context)) }

    LaunchedEffect(state.runMode, state.remoteDaemonInstalled) {
        onRefreshDaemon()
    }
    LaunchedEffect(Unit) {
        while (true) {
            batteryIgnored = isIgnoringBattery(context)
            delay(2000)
        }
    }

    val configured = relayUrl.isNotBlank() && token.isNotBlank()
    val label = RemoteRuntime.statusLabel(state, remoteState)
    val online = state.remoteEnabled && configured && remoteState.online

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "AI / MCP 远程连接", onBack = onBack)

        InfoNote("隐私声明：默认只上传脱敏诊断日志、状态、连接域名与速率；绝不上传订阅 URL、节点密码、私钥或 controller.secret。中继地址与 Device Token 只保存在本机（DataStore / remote.env），代码与安装包里没有任何硬编码地址或令牌。")

        // ------------------------------------------------------------ 总开关 + 状态
        SectionHeader(title = "远程诊断与控制")
        GlassGroup {
            GlassRow(
                title = "启用远程连接",
                sub = "前台服务每 ~10 秒心跳中继：直连优先（安全 DNS · IPv4 优先 · DoH 回退），直连异常自动切本机代理 127.0.0.1:${MihomoRuntime.MIXED_PORT}（HTTP 代理端口；双端口拆分时 SOCKS5 走通用设置的 SOCKS5 端口）",
                trailing = {
                    QySwitch(
                        checked = state.remoteEnabled,
                        onCheckedChange = { checked -> onSaveConfig(checked, relayUrl, token) },
                    )
                },
            )
            GlassRow(
                title = "连接状态",
                sub = if (label != "已关闭" && remoteState.lastHeartbeatAt > 0L) {
                    "最近心跳 ${formatTime(remoteState.lastHeartbeatAt)} · 已处理指令 ${remoteState.handledCommands} 条"
                } else {
                    "尚未成功心跳"
                },
                trailing = { StatusPill(text = label, active = online) },
            )
            GlassRow(
                title = "本机设备标识（deviceId）",
                sub = "$deviceId · 心跳时自动上报，同一令牌下的多台设备互不覆盖",
                showDivider = false,
                trailing = {
                    TopActionButton(
                        text = "复制",
                        onClick = { clipboard.setText(AnnotatedString(deviceId)) },
                    )
                },
            )
        }
        Spacer(Modifier.height(4.dp))
        InfoNote("建议使用自定义域名替代 *.workers.dev 作为中继地址，避免部分运营商 DNS 污染导致心跳或更新不稳定。")
        if (remoteState.lastError.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "最近错误：${remoteState.lastError}",
                color = c.bad,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
        if (remoteState.lastCommandSummary.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "最近远程指令：${remoteState.lastCommandSummary}",
                color = c.text2,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QyButton(
                text = "立即心跳",
                onClick = onPing,
                primary = false,
                enabled = state.remoteEnabled && configured,
                modifier = Modifier.weight(1f),
            )
            QyButton(
                text = "保存并应用",
                onClick = { onSaveConfig(state.remoteEnabled, relayUrl, token) },
                primary = true,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(4.dp))
        InfoNote("保存并应用：写入 Relay URL / Device Token 并按开关启停远程前台服务；开关打开前两项必须都已填写。远程指令白名单：status / logs / set_mode / select_proxy / test_delay / close_connection / start_core / stop_core / restart_core。")

        // ------------------------------------------------------------ 中继配置
        SectionHeader(title = "中继与令牌（自行配置）")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = relayUrl,
                    onValueChange = { relayUrl = it.trim() },
                    label = "Relay URL",
                    placeholder = "https://relay.example.com",
                )
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = token,
                    onValueChange = { token = it.trim() },
                    label = "Device Token（Bearer）",
                    placeholder = "粘贴你的 DEVICE_TOKEN",
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { showToken = !showToken }) {
                            Text(text = if (showToken) "隐藏" else "显示", color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TopActionButton(
                        text = "粘贴 Token",
                        onClick = {
                            val pasted = readClipboard(context)
                            if (pasted.isNotBlank()) token = pasted.trim()
                        },
                    )
                    TopActionButton(
                        text = "清空",
                        onClick = { token = "" },
                    )
                    Text(
                        text = if (configured) "已填写" else "未填写",
                        color = if (configured) c.ok else c.text3,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        InfoNote("还有一层 Root 独立守护（Layer 2）：/data/adb/service.d/99-qingyu-remote.sh 开机即起，每 ~10 秒直连中继心跳；App 远程前台服务被杀时尝试用 am start-foreground-service 复活；App 进程不在时由守护直接以 root 处理 restart_core / start_core / stop_core / logs 并回执。")

        // ------------------------------------------------------------ 电池优化
        SectionHeader(title = "后台保活 · 电池优化")
        GlassGroup {
            GlassRow(
                title = "忽略电池优化",
                sub = if (batteryIgnored) "已忽略 · 系统不会因省电策略限制后台心跳" else "尚未忽略 · 系统可能杀后台导致心跳中断",
                showDivider = false,
                trailing = {
                    TopActionButton(
                        text = if (batteryIgnored) "已忽略" else "忽略",
                        primary = !batteryIgnored,
                        onClick = { openBatteryOptimizationSettings(context) },
                    )
                },
            )
        }
        Spacer(Modifier.height(4.dp))
        InfoNote("部分国产 ROM（MIUI / HyperOS / ColorOS 等）除电池优化外还有「自启动 / 后台运行」限制，需要同时在系统管家里允许轻羽自启动。")

        // ------------------------------------------------------------ Root 常驻守护
        SectionHeader(title = "Root 开机常驻守护（Magisk / KernelSU service.d）")
        val isRoot = state.runMode == RunMode.ROOT
        GlassGroup {
            GlassRow(
                title = "守护实时状态",
                sub = daemonStatus?.detail ?: if (isRoot) "点右侧「刷新」实时探测" else "当前为免 Root 模式，切换到 Root 模式后可安装",
                trailing = {
                    TopActionButton(
                        text = "刷新",
                        onClick = onRefreshDaemon,
                    )
                },
            )
            GlassRow(
                title = "安装开机常驻守护",
                sub = "写入 /data/adb/service.d/99-qingyu-remote.sh（755）+ /data/adb/qingyu/remote.env（600）",
                titleColor = if (isRoot) c.text else c.text3,
                trailing = {
                    TopActionButton(
                        text = "安装",
                        primary = isRoot && configured,
                        onClick = { if (isRoot) onInstallDaemon() },
                    )
                },
            )
            GlassRow(
                title = "卸载守护",
                sub = "停止守护进程并移除脚本、remote.env 与 PID 文件",
                titleColor = if (isRoot) c.bad else c.text3,
                showDivider = false,
                trailing = {
                    TopActionButton(
                        text = "卸载",
                        onClick = { if (isRoot) onUninstallDaemon() },
                    )
                },
            )
        }
        Spacer(Modifier.height(4.dp))
        InfoNote(
            if (isRoot) {
                "安装前请先保存 Relay URL 与 Device Token，并保持远程开关为开启；安装会请求 Root 授权（Magisk / KernelSU 弹窗）。状态为每次实时 su 探测：脚本是否存在、remote.env 是否存在、PID 是否存活。"
            } else {
                "当前为免 Root 模式：可正常使用 Layer 1 前台服务 + 开机自启（BootReceiver）；Layer 2 的 service.d 守护需要 Magisk / KernelSU Root，请先到「设置 → 运行模式」切到 Root 并授予授权。"
            }
        )
        Spacer(Modifier.height(8.dp))
        InfoNote("诚实说明：开机常驻守护依赖 Magisk / KernelSU 的 service.d 正常执行；不同机型 / Root 方案对开机后台自启限制不同，若守护未存活请查看 /data/adb/qingyu/remote-daemon.log。守护心跳只上传 daemonAlive / mihomoRunning / appServiceAlive 与脱敏后的 mihomo 日志尾部。")
    }
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

private fun isIgnoringBattery(context: Context): Boolean {
    return runCatching {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }.getOrDefault(false)
}

private fun readClipboard(context: Context): String {
    return runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip ?: return@runCatching ""
        if (clip.itemCount <= 0) "" else clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    }.getOrDefault("")
}

private fun openBatteryOptimizationSettings(context: Context) {
    val pkg = context.packageName
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:$pkg"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val ok = runCatching {
        context.startActivity(direct)
        true
    }.getOrDefault(false)
    if (ok) return
    val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val ok2 = runCatching {
        context.startActivity(listIntent)
        true
    }.getOrDefault(false)
    if (!ok2) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
