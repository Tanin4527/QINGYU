package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.CoreMeta
import cc.tanin.qingyu.core.engine.CoreRelease
import cc.tanin.qingyu.core.engine.CoreUpdater
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.ui.CoreUiState
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyProgress
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SettingsGroupRow
import cc.tanin.qingyu.ui.components.StatusPill
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.theme.LocalQyColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「内核管理」页（路由 `core_manage`）：
 * - 当前生效内核：内置内核（MihomoRuntime.BUNDLED_CORE_VERSION）或已下载的热更内核；
 * - 通道：Stable（正式版）/ Alpha（预览版）；
 * - 检查并更新内核 → 下载 → 完整性校验 → 安装；
 * - 恢复内置内核（删除已下载内核与记录）。
 */
@Composable
fun CoreManageScreen(
    coreMeta: CoreMeta?,
    coreState: CoreUiState,
    onBack: () -> Unit,
    onCheck: (String) -> Unit,
    onDownload: (CoreRelease) -> Unit,
    onRestore: () -> Unit,
) {
    val c = LocalQyColors.current
    var channel by remember { mutableStateOf(CoreUpdater.CHANNEL_STABLE) }
    var confirmRestore by remember { mutableStateOf(false) }
    val hotActive = coreMeta != null

    // RULE-127：固定控制器端口。Models.kt / QingyuNavHost 不在本单白名单内，
    // 无法经 AppState / 回调传递，故与 MihomoEngine 约定同一 SharedPreferences
    // 键：本页写入、引擎启动时读取。0 = 自动（首选 9090，被占切随机），
    // 1024..65535 = 固定端口；非法输入不保存，引擎侧亦会回退随机端口。
    val context = LocalContext.current
    val controllerPrefs = remember(context) {
        context.getSharedPreferences(
            MihomoRuntime.FIXED_CONTROLLER_PORT_PREFS,
            android.content.Context.MODE_PRIVATE,
        )
    }
    var savedFixedPort by remember {
        mutableStateOf(controllerPrefs.getInt(MihomoRuntime.FIXED_CONTROLLER_PORT_KEY, 0))
    }
    var fixedPortEnabled by remember { mutableStateOf(savedFixedPort != 0) }
    var fixedPortText by remember {
        mutableStateOf(if (savedFixedPort != 0) savedFixedPort.toString() else "9090")
    }
    val parsedFixedPort = fixedPortText.toIntOrNull()
    val fixedPortValid = parsedFixedPort != null && parsedFixedPort in 1024..65535
    fun saveFixedPort(port: Int) {
        controllerPrefs.edit().putInt(MihomoRuntime.FIXED_CONTROLLER_PORT_KEY, port).apply()
        savedFixedPort = port
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "内核管理", onBack = onBack)

        SectionHeader(title = "当前生效内核")
        GlassGroup {
            if (coreMeta != null) {
                SettingsGroupRow(
                    title = "热更内核 ${coreMeta.versionLabel}",
                    sub = "通道 ${if (coreMeta.channel == CoreUpdater.CHANNEL_ALPHA) "Alpha" else "Stable"} · SHA-256 ${coreMeta.sha256.take(16)}… · ${CoreUpdater.sizeLabel(coreMeta.sizeBytes)}",
                    trailing = { StatusPill(text = "优先", active = true) },
                )
                SettingsGroupRow(
                    title = "安装时间 / 安装包",
                    sub = "${formatTime(coreMeta.installedAt)} · ${coreMeta.assetName.ifBlank { coreMeta.tag }}",
                    showDivider = false,
                )
            } else {
                SettingsGroupRow(
                    title = "内置内核 ${MihomoRuntime.BUNDLED_CORE_VERSION}",
                    sub = "随应用一同安装，适用于 ARM64 设备",
                    trailing = { StatusPill(text = "内置", active = false) },
                    showDivider = false,
                )
            }
        }
        if (hotActive) {
            Spacer(Modifier.height(8.dp))
            InfoNote("启动时优先使用已下载的内核；若其缺失、校验失败或启动失败，将自动改用内置内核 ${MihomoRuntime.BUNDLED_CORE_VERSION}，不会影响正常连接。")
        }

        SectionHeader(title = "内核与 Root · 固定控制器端口")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "固定控制器端口", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (fixedPortEnabled) {
                                "下次启动内核时绑定 127.0.0.1 的固定端口"
                            } else {
                                "自动：首选 9090，被占用时切换随机空闲端口"
                            },
                            color = c.text3,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                    QySwitch(
                        checked = fixedPortEnabled,
                        onCheckedChange = { enabled ->
                            fixedPortEnabled = enabled
                            if (!enabled) {
                                saveFixedPort(0)
                            } else if (fixedPortValid) {
                                saveFixedPort(parsedFixedPort!!)
                            }
                        },
                    )
                }
                if (fixedPortEnabled) {
                    Spacer(Modifier.height(12.dp))
                    QyField(
                        value = fixedPortText,
                        onValueChange = { input ->
                            val digits = input.filter { it.isDigit() }.take(5)
                            fixedPortText = digits
                            val parsed = digits.toIntOrNull()
                            if (parsed != null && parsed in 1024..65535) {
                                saveFixedPort(parsed)
                            }
                        },
                        label = "端口（1024–65535）",
                        placeholder = "9090",
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (fixedPortValid) {
                            "已保存固定端口 $parsedFixedPort，下次启动内核时生效；" +
                                "若该端口被占用或与代理端口冲突，将自动回退随机端口，不阻塞启动。"
                        } else {
                            "请输入 1024–65535 之间的整数（如 9090）；非法输入不会保存，" +
                                "启动时将回退随机端口。"
                        },
                        color = if (fixedPortValid) c.text3 else c.bad,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                } else {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "当前为自动端口；本次运行实际控制器端口 ${MihomoRuntime.API_PORT}。",
                        color = c.text3,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
            }
        }

        SectionHeader(title = "更新通道")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillChip(
                        text = "Stable（正式版）",
                        selected = channel == CoreUpdater.CHANNEL_STABLE,
                        onClick = { channel = CoreUpdater.CHANNEL_STABLE },
                    )
                    PillChip(
                        text = "Alpha（预览版）",
                        selected = channel == CoreUpdater.CHANNEL_ALPHA,
                        onClick = { channel = CoreUpdater.CHANNEL_ALPHA },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (channel == CoreUpdater.CHANNEL_ALPHA) {
                        "Alpha 为预览版，更新更频繁，可能不稳定。"
                    } else {
                        "Stable 为正式版，稳定性更好，推荐大多数用户使用。"
                    },
                    color = c.text3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(12.dp))
                QyButton(
                    text = if (coreState is CoreUiState.Checking) "正在检查…" else "检查并更新内核",
                    onClick = { onCheck(channel) },
                    enabled = coreState !is CoreUiState.Checking && coreState !is CoreUiState.Downloading,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // ------------------------------------------------------------ 更新状态
        when (coreState) {
            is CoreUiState.Idle -> Unit
            is CoreUiState.Checking -> {
                SectionHeader(title = "更新状态")
                GlassGroup {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(text = "正在查询最新内核版本…", color = c.text2, fontSize = 13.sp)
                    }
                }
            }
            is CoreUiState.UpToDate -> {
                SectionHeader(title = "更新状态")
                GlassGroup {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "已是最新内核 ${coreState.release.versionLabel}", color = c.ok, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Tag(text = "最新", kind = "ok")
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(text = "安装包 ${coreState.release.assetName} · ${coreState.release.note}", color = c.text3, fontSize = 12.sp)
                    }
                }
            }
            is CoreUiState.Available -> {
                val rel = coreState.release
                SectionHeader(title = "发现新内核")
                GlassGroup {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(text = rel.versionLabel, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(3.dp))
                        Text(text = "${rel.assetName} · ${rel.note}", color = c.text2, fontSize = 12.5.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(text = rel.downloadUrl, color = c.text3, fontSize = 11.sp, maxLines = 2)
                        Spacer(Modifier.height(12.dp))
                        QyButton(
                            text = "下载并安装 ${rel.versionLabel}",
                            onClick = { onDownload(rel) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            is CoreUiState.Downloading -> {
                val d = coreState
                SectionHeader(title = "正在下载内核")
                GlassGroup {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "${d.release.versionLabel} · ${if (d.total > 0) "${(d.progress * 100).toInt()}%" else "已下载 ${CoreUpdater.sizeLabel(d.downloaded)}"}",
                            color = c.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                        QyProgress(fraction = d.progress)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "${CoreUpdater.sizeLabel(d.downloaded)} / ${if (d.total > 0) CoreUpdater.sizeLabel(d.total) else "未知大小"} · 下载完成后将自动校验完整性",
                            color = c.text3,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
            is CoreUiState.Installed -> {
                val m = coreState.meta
                SectionHeader(title = "热更内核已安装")
                GlassGroup {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = m.versionLabel, color = c.ok, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Tag(text = "已通过完整性校验", kind = "ok")
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(text = "通道 ${if (m.channel == CoreUpdater.CHANNEL_ALPHA) "Alpha" else "Stable"} · ${CoreUpdater.sizeLabel(m.sizeBytes)}", color = c.text2, fontSize = 12.5.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(text = "SHA-256 ${m.sha256.take(16)}…（完整：${m.sha256}）", color = c.text3, fontSize = 11.5.sp, lineHeight = 16.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(text = "在仪表盘断开再重连内核后生效。", color = c.accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            is CoreUiState.Error -> {
                SectionHeader(title = "更新状态")
                GlassGroup {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(text = "更新失败", color = c.bad, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(3.dp))
                        Text(text = coreState.message, color = c.text2, fontSize = 12.5.sp, lineHeight = 17.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(text = "旧内核未被改动；可切换通道或稍后重试。", color = c.text3, fontSize = 12.sp)
                    }
                }
            }
        }

        // ------------------------------------------------------------ 恢复内置
        SectionHeader(title = "恢复内置内核")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = if (hotActive) "删除已下载的内核，重新连接后使用内置内核 ${MihomoRuntime.BUNDLED_CORE_VERSION}。" else "当前正在使用内置内核；恢复操作只会清理残留的已下载文件。",
                    color = c.text2,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(10.dp))
                QyButton(
                    text = "恢复内置内核",
                    onClick = { confirmRestore = true },
                    primary = false,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        InfoNote("已下载的内核会先通过完整性校验再启用。若它无法启动，应用将自动改用内置内核，原因会记录在诊断日志中。")
        InfoNote("下载文件较大（约 15–30 MB），建议在 Wi-Fi 下更新。更新失败时将保留现有内核不变。")
        Spacer(Modifier.height(8.dp))
        Text(
            text = "适用于 ARM64 设备 · 仅更新内核，不修改你的节点、规则与配置",
            color = c.text3,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (confirmRestore) {
        ConfirmDialog(
            title = "恢复内置内核",
            message = "将删除已下载的内核，重新连接后改用内置内核 ${MihomoRuntime.BUNDLED_CORE_VERSION}。",
            confirmText = "恢复内置",
            onConfirm = { onRestore() },
            onDismiss = { confirmRestore = false },
        )
    }
}

private fun formatTime(millis: Long): String =
    if (millis <= 0L) "—" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
