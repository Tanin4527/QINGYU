package cc.tanin.qingyu.ui.screens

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
import cc.tanin.qingyu.ui.components.QyProgress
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
 * 独立「内核管理」（v0.3.0，路由 `core_manage`）：
 * - 当前生效内核：内置 `libmihomo.so`（MihomoRuntime.BUNDLED_CORE_VERSION）或热更内核（filesDir/mihomo/core/mihomo）；
 * - 通道：Stable（releases/latest 302）/ Alpha（Prerelease-Alpha）；
 * - 检查并更新内核 → 下载 `.gz` → 解压 → ELF 魔数校验 → chmod 755 → 原子替换；
 * - 恢复内置内核（删除热更内核与元数据）。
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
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
                    title = "安装时间 / 原始资产",
                    sub = "${formatTime(coreMeta.installedAt)} · ${coreMeta.assetName.ifBlank { coreMeta.tag }}",
                    showDivider = false,
                )
            } else {
                SettingsGroupRow(
                    title = "内置构建资产 ${MihomoRuntime.BUNDLED_CORE_VERSION}",
                    sub = "APK 内置 libmihomo.so（arm64-v8a，legacy packaging 解压到 nativeLibraryDir）；实际版本号以二进制 GET /version 自报为准",
                    trailing = { StatusPill(text = "内置", active = false) },
                    showDivider = false,
                )
            }
        }
        if (hotActive) {
            Spacer(Modifier.height(8.dp))
            InfoNote("内核启动时优先使用热更内核；若热更内核缺失、校验失败或启动失败，会自动回落到 APK 内置构建资产 ${MihomoRuntime.BUNDLED_CORE_VERSION}，不会影响正常连接。内置资产标签与二进制 /version 自报不一致时，界面一律以 /version 为准并标注「构建资产」。")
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
                        text = "Alpha（Prerelease）",
                        selected = channel == CoreUpdater.CHANNEL_ALPHA,
                        onClick = { channel = CoreUpdater.CHANNEL_ALPHA },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (channel == CoreUpdater.CHANNEL_ALPHA) {
                        "Alpha 通道跟随 MetaCubeX/mihomo 的 Prerelease-Alpha 标签（最新提交构建，可能不稳定）。"
                    } else {
                        "Stable 通道通过 github.com/MetaCubeX/mihomo/releases/latest 的 302 跳转取最新 tag，不调用 api.github.com（避免 403）。"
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
                        Text(text = "正在查询 MetaCubeX/mihomo 最新发布…", color = c.text2, fontSize = 13.sp)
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
                        Text(text = "资产 ${coreState.release.assetName} · ${coreState.release.note}", color = c.text3, fontSize = 12.sp)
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
                            text = "${CoreUpdater.sizeLabel(d.downloaded)} / ${if (d.total > 0) CoreUpdater.sizeLabel(d.total) else "未知大小"} · 下载完成后自动解压、校验 ELF 魔数并 chmod 755",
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
                            Tag(text = "已校验 ELF", kind = "ok")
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
                    text = if (hotActive) "删除热更内核与元数据，重连后使用 APK 内置构建资产 ${MihomoRuntime.BUNDLED_CORE_VERSION}。" else "当前正在使用内置内核；恢复操作只会清理残余的热更文件。",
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

        InfoNote("热更内核保存在 filesDir/mihomo/core/mihomo（chmod 755，已校验 \\x7FELF 魔数与体积）。Android 10+ 禁止从应用私有可写目录 execve：Root 模式下经 su 启动不受限，可用热更内核；免 Root 模式下若无法启动会自动回落 APK 内置 libmihomo.so（诊断日志会记录回落原因）。")
        InfoNote("下载安装包较大（约 15–30 MB gz），建议在 Wi-Fi 下更新。任何一步失败（HTTP 错误、解压失败、非 ELF、体积异常）都会保留现有内核不变。")
        Spacer(Modifier.height(8.dp))
        Text(
            text = "MetaCubeX/mihomo · android-arm64-v8 · 仅替换内核二进制，不修改你的节点 / 规则 / 配置",
            color = c.text3,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (confirmRestore) {
        ConfirmDialog(
            title = "恢复内置内核",
            message = "将删除热更内核（filesDir/mihomo/core/mihomo）与元数据，重连内核后改用 APK 内置构建资产 ${MihomoRuntime.BUNDLED_CORE_VERSION}。",
            confirmText = "恢复内置",
            onConfirm = { onRestore() },
            onDismiss = { confirmRestore = false },
        )
    }
}

private fun formatTime(millis: Long): String =
    if (millis <= 0L) "—" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
