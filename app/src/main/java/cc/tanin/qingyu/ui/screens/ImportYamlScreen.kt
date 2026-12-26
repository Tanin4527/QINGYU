package cc.tanin.qingyu.ui.screens

import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.CustomYaml
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SettingsGroupRow
import cc.tanin.qingyu.ui.components.StatusPill
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val YamlBadgeBlue = Color(0xFF5AC8FA) to Color(0xFF0A84FF)
private val YamlBadgeGreen = Color(0xFF5BE584) to Color(0xFF16A34A)
private val YamlBadgeTeal = Color(0xFF40E0D0) to Color(0xFF0EA5A4)

/**
 * 「导入 Clash YAML」全屏页（v0.2.2，路由 `import_yaml`）：
 * - 从 URL 下载（UA: clash-verge/v1.7.7）或粘贴 YAML 文本；
 * - 保存到 filesDir/mihomo/custom_config.yaml 并切为 `useCustomYaml = true`；
 * - 展示当前是否启用、大小 / 行数 / proxies / proxy-groups / rules / dns 结构检测；
 * - 一键「切回内置配置」或删除已保存的自定义 YAML。
 */
@Composable
fun ImportYamlScreen(
    state: AppState,
    importing: Boolean,
    onBack: () -> Unit,
    onDownload: (String) -> Unit,
    onImportText: (String, String) -> Unit,
    onSetUseCustomYaml: (Boolean) -> Unit,
    onDeleteCustomYaml: () -> Unit,
    onToast: (String) -> Unit,
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    var url by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var showDelete by remember { mutableStateOf(false) }

    val statsState = produceState(
        initialValue = CustomYaml.Stats(),
        state.useCustomYaml,
        state.customYamlName,
    ) {
        value = withContext(Dispatchers.IO) { CustomYaml.stats(context.applicationContext) }
    }
    val stats = statsState.value
    val active = state.useCustomYaml && stats.exists
    val savedName = state.customYamlName.ifBlank { CustomYaml.FILE_NAME }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "导入 Clash YAML", onBack = onBack)

        // ------------------------------------------------------------ 当前状态
        SectionHeader(title = "当前状态")
        GlassGroup {
            SettingsGroupRow(
                title = if (active) "正在使用自定义 YAML" else "使用内置配置",
                sub = when {
                    active -> "$savedName · ${stats.sizeLabel} · ${stats.lines} 行"
                    stats.exists -> "已保存 $savedName（${stats.sizeLabel} · ${stats.lines} 行），当前未启用"
                    else -> "由「通用参数 / DNS / 节点 / 规则」界面实时生成"
                },
                icon = Icons.Rounded.Description,
                iconStart = YamlBadgeBlue.first,
                iconEnd = YamlBadgeBlue.second,
                trailing = { StatusPill(text = if (active) "已启用" else "内置", active = active) },
            )
            SettingsGroupRow(
                title = "结构检测",
                sub = if (stats.exists) {
                    "proxies: ${stats.proxies} 个 · proxy-groups: ${stats.groups} 个 · rules: ${stats.rules} 条 · dns: ${if (stats.hasDns) "有" else "无"}"
                } else {
                    "尚未导入 YAML 文件"
                },
                icon = Icons.Rounded.CheckCircle,
                iconStart = YamlBadgeTeal.first,
                iconEnd = YamlBadgeTeal.second,
            )
            SettingsGroupRow(
                title = "启用自定义 YAML 作为基础配置",
                sub = if (state.useCustomYaml) "已启用 · 重连内核后按自定义 YAML 运行" else "关闭 · 按界面状态生成内置配置（重连内核后生效）",
                icon = Icons.Rounded.ToggleOn,
                iconStart = YamlBadgeGreen.first,
                iconEnd = YamlBadgeGreen.second,
                showDivider = false,
                trailing = { QySwitch(checked = state.useCustomYaml, onCheckedChange = onSetUseCustomYaml) },
            )
        }

        // ------------------------------------------------------------ 从 URL 下载
        SectionHeader(title = "从 URL 下载")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = url,
                    onValueChange = { url = it.trim() },
                    label = "Clash / Mihomo YAML 链接或订阅链接",
                    placeholder = "https://sub.example.com/clash.yaml",
                )
                Spacer(Modifier.height(10.dp))
                QyButton(
                    text = if (importing) "正在下载…" else "下载并启用",
                    onClick = { onDownload(url) },
                    enabled = url.isNotBlank() && !importing,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        InfoNote("下载请求带 User-Agent: clash-verge/v1.7.7 与 Accept: */*，机场 / 订阅面板才会返回完整 Clash YAML（而不是 Base64 节点列表）。")

        // ------------------------------------------------------------ 粘贴 YAML 文本
        SectionHeader(title = "粘贴 Clash YAML 文本")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = text,
                    onValueChange = { text = it },
                    label = "YAML 原文（含 proxies / proxy-groups / rules）",
                    placeholder = "proxies:\n  - name: ...",
                    singleLine = false,
                    minLines = 8,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QyButton(
                        text = "从剪贴板粘贴",
                        onClick = {
                            val pasted = readYamlClipboard(context)
                            if (pasted.isNotBlank()) {
                                text = pasted
                                onToast("已从剪贴板粘贴 ${pasted.length} 个字符")
                            } else {
                                onToast("剪贴板为空")
                            }
                        },
                        primary = false,
                        modifier = Modifier.weight(1f),
                    )
                    QyButton(
                        text = "导入并启用",
                        onClick = { onImportText("本地粘贴的 Clash YAML", text) },
                        enabled = text.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // ------------------------------------------------------------ 删除已保存 YAML
        if (stats.exists) {
            Spacer(Modifier.height(12.dp))
            QyButton(
                text = "删除已保存的自定义 YAML（切回内置配置）",
                onClick = { showDelete = true },
                primary = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        InfoNote("导入后轻羽保留你 YAML 的 proxies / proxy-groups / rules / dns / hosts / proxy-providers 等业务配置；external-controller、secret、mixed-port、allow-lan 以及 Root 模式的 tun（enable / stack: mixed / auto-route / auto-detect-interface / dns-hijack）由轻羽运行时注入覆盖，保证仪表盘、实时连接、策略切换与远程中继都能正常工作。")
        InfoNote("保存后请到仪表盘断开再重连内核生效。自定义 YAML 运行期间，界面里的节点 / 规则页仍显示内置示例数据，不影响内核实际按自定义 YAML 转发。")
    }

    if (showDelete) {
        ConfirmDialog(
            title = "删除自定义 Clash YAML",
            message = "会删除 filesDir/mihomo/custom_config.yaml 并切回内置配置（按界面状态生成）。",
            confirmText = "删除",
            onConfirm = onDeleteCustomYaml,
            onDismiss = { showDelete = false },
        )
    }
}

private fun readYamlClipboard(context: Context): String {
    return runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip ?: return@runCatching ""
        if (clip.itemCount <= 0) "" else clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    }.getOrDefault("")
}
