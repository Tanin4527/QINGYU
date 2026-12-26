package cc.tanin.qingyu.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.CustomYaml
import cc.tanin.qingyu.core.engine.ProfileManager
import cc.tanin.qingyu.core.engine.ProfileMeta
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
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
private val YamlBadgeOrange = Color(0xFFFFB340) to Color(0xFFF97316)

/**
 * 「配置管理与导入」全屏页（v0.2.3，路由 `import_yaml`）：
 * - **配置档案列表**：点击任意已保存档案立即启用；支持重命名 / 删除（二次确认）；
 *   显示 `Clash YAML` / `Loon 转换` 徽标、大小、行数、转换提醒条数；当前档案完整展示转换统计与每一条提醒；
 * - **本地文件导入**：`ActivityResultContracts.OpenDocument`（任一 MIME 类型，自动识别 `.yaml/.yml/.conf/.txt` 文本），
 *   兼容微信 / QQ / 浏览器下载目录；
 * - **从 URL 导入**：自动识别 Clash YAML 与 Loon `.conf`（UA: clash-verge/v1.7.7）；
 * - **粘贴文本导入**：自动识别 Clash YAML 与 Loon `.conf`；
 * - **轻羽默认模板**：与 Loon 一样自带一份可直接运行的默认配置模板，加载后保存为真实可编辑档案；
 * - **切回内置示例配置**（保留已保存档案，可随时再启用）。
 */
@Composable
fun ImportYamlScreen(
    state: AppState,
    importing: Boolean,
    profileRevision: Int,
    onBack: () -> Unit,
    onDownload: (String, String) -> Unit,
    onImportText: (String, String) -> Unit,
    onImportUri: (Uri) -> Unit,
    onActivateProfile: (String) -> Unit,
    onRenameProfile: (String, String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onLoadDefaultTemplate: () -> Unit,
    onSetUseCustomYaml: (Boolean) -> Unit,
    onToast: (String) -> Unit,
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    var url by remember { mutableStateOf("") }
    var urlName by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var showDeleteId by remember { mutableStateOf<String?>(null) }
    var showRenameId by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportUri(uri)
    }

    val profilesState = produceState(
        initialValue = emptyList<ProfileMeta>(),
        state.customYamlProfileId,
        state.useCustomYaml,
        profileRevision,
    ) {
        value = withContext(Dispatchers.IO) { ProfileManager.list(context.applicationContext) }
    }
    val profiles = profilesState.value

    val statsState = produceState(
        initialValue = CustomYaml.Stats(),
        state.useCustomYaml,
        state.customYamlName,
        state.customYamlProfileId,
        profileRevision,
    ) {
        value = withContext(Dispatchers.IO) { CustomYaml.stats(context.applicationContext) }
    }
    val stats = statsState.value
    val active = state.useCustomYaml && stats.exists
    val activeProfile = profiles.firstOrNull { it.id == state.customYamlProfileId }
        ?: if (active && profiles.size == 1 && state.customYamlProfileId.isBlank()) profiles.first() else null
    val savedName = activeProfile?.name ?: state.customYamlName.ifBlank { CustomYaml.FILE_NAME }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "配置管理与导入", onBack = onBack)

        // ------------------------------------------------------------ 当前状态
        SectionHeader(title = "当前状态")
        GlassGroup {
            SettingsGroupRow(
                title = if (active) "正在使用自定义配置" else "使用内置示例配置",
                sub = when {
                    active -> "$savedName · ${stats.sizeLabel} · ${stats.lines} 行"
                    stats.exists -> "已保存自定义 YAML（${stats.sizeLabel} · ${stats.lines} 行），当前已切回内置示例配置"
                    else -> "由「通用参数 / DNS / 节点 / 规则」界面实时生成"
                },
                icon = Icons.Rounded.Description,
                iconStart = YamlBadgeBlue.first,
                iconEnd = YamlBadgeBlue.second,
                trailing = { StatusPill(text = if (active) "已启用" else "内置", active = active) },
            )
            SettingsGroupRow(
                title = "结构检测（当前生效的 custom_config.yaml）",
                sub = if (stats.exists) {
                    "proxies: ${stats.proxies} 个 · proxy-groups: ${stats.groups} 个 · rules: ${stats.rules} 条 · dns: ${if (stats.hasDns) "有" else "无"}"
                } else {
                    "尚未生成 custom_config.yaml"
                },
                icon = Icons.Rounded.CheckCircle,
                iconStart = YamlBadgeTeal.first,
                iconEnd = YamlBadgeTeal.second,
            )
            SettingsGroupRow(
                title = "启用自定义配置作为基础配置",
                sub = if (state.useCustomYaml) "已启用 · 重连内核后按自定义 YAML 运行" else "关闭 · 按界面状态生成内置配置（重连内核后生效）",
                icon = Icons.Rounded.ToggleOn,
                iconStart = YamlBadgeGreen.first,
                iconEnd = YamlBadgeGreen.second,
                showDivider = false,
                trailing = { QySwitch(checked = state.useCustomYaml, onCheckedChange = onSetUseCustomYaml) },
            )
        }
        if (active) {
            Spacer(Modifier.height(8.dp))
            QyButton(
                text = "切回内置示例配置（保留已保存的配置档案）",
                onClick = { onSetUseCustomYaml(false) },
                primary = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // ------------------------------------------------------------ 配置档案列表
        SectionHeader(title = "配置档案（点击任意一项立即启用）")
        if (profiles.isEmpty()) {
            GlassGroup {
                EmptyState("还没有保存的配置 · 可从本地文件、URL、剪贴板或下方「轻羽默认模板」导入")
            }
        } else {
            profiles.forEach { meta ->
                val isActive = state.useCustomYaml && state.customYamlProfileId == meta.id
                GlassGroup {
                    SettingsGroupRow(
                        title = meta.name,
                        sub = "${meta.sourceLabel} · ${meta.sizeLabel} · ${meta.lineCount} 行" +
                            if (meta.warningCount > 0) " · 提醒 ${meta.warningCount} 条" else "",
                        icon = Icons.Rounded.Description,
                        iconStart = if (meta.sourceType == ProfileManager.SOURCE_LOON) YamlBadgeOrange.first else YamlBadgeBlue.first,
                        iconEnd = if (meta.sourceType == ProfileManager.SOURCE_LOON) YamlBadgeOrange.second else YamlBadgeBlue.second,
                        onClick = { onActivateProfile(meta.id) },
                        showDivider = true,
                        trailing = { StatusPill(text = if (isActive) "已启用" else "启用", active = isActive) },
                    )
                    Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = meta.summary.ifBlank { "—" },
                                    color = c.text2,
                                    fontSize = 12.5.sp,
                                )
                                if (meta.sourceUrl.isNotBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "来源：${meta.sourceUrl}",
                                        color = c.text3,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                            ActionText(text = "重命名", color = c.accent) {
                                renameDraft = meta.name
                                showRenameId = meta.id
                            }
                            Spacer(Modifier.height(0.dp))
                            ActionText(text = "删除", color = c.bad) { showDeleteId = meta.id }
                        }

                        // 当前生效档案：完整展示转换 / 解析提醒（零静默丢弃）
                        if (isActive && meta.warningCount > 0) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "转换 / 解析提醒（${meta.warningCount} 条）",
                                color = c.warn,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(4.dp))
                            meta.warnings.forEachIndexed { idx, w ->
                                Text(
                                    text = "${idx + 1}. $w",
                                    color = c.text2,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.padding(bottom = 3.dp),
                                )
                            }
                            if (meta.warningCount > meta.warnings.size) {
                                Text(
                                    text = "…… 其余 ${meta.warningCount - meta.warnings.size} 条提醒未在此处展开（已保留在转换报告中）",
                                    color = c.text3,
                                    fontSize = 11.5.sp,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }

        // ------------------------------------------------------------ 本地文件 / 默认模板
        SectionHeader(title = "本地文件导入")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyButton(
                    text = if (importing) "正在读取…" else "选择本地配置文件（.yaml / .yml / .conf / .txt）",
                    onClick = { picker.launch(arrayOf("*/*")) },
                    enabled = !importing,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "通过系统文件选择器读取：自动识别 Clash YAML 与 Loon .conf，兼容微信 / QQ / 浏览器下载目录中的配置文件。",
                    color = c.text3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }

        SectionHeader(title = "轻羽默认模板")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = "和 Loon 一样自带一份默认配置模板",
                    color = c.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "包含 DNS（119.29.29.29 / 223.5.5.5 + DoH + fake-ip + 国外 DoH GEOIP,CN 回落）、全球代理 / 自动选择 / 故障转移 / 流媒体 / AI 服务 / 苹果服务 / 广告拦截 / 漏网之鱼 策略组，以及局域网直连、广告拦截、国内直连、GEOIP,CN,DIRECT、MATCH 兜底规则。加载后会保存为一个可编辑的配置档案（所有策略组都带 DIRECT 兜底成员，直接可被 mihomo 加载）。",
                    color = c.text2,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(10.dp))
                QyButton(
                    text = if (importing) "正在保存…" else "加载默认模板",
                    onClick = onLoadDefaultTemplate,
                    enabled = !importing,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // ------------------------------------------------------------ 从 URL 导入
        SectionHeader(title = "从 URL 导入（自动识别 Clash YAML / Loon .conf）")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = url,
                    onValueChange = { url = it.trim() },
                    label = "Clash YAML / Loon .conf / 订阅链接",
                    placeholder = "https://sub.example.com/clash.yaml",
                )
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = urlName,
                    onValueChange = { urlName = it },
                    label = "保存名称（可选，留空用链接域名）",
                    placeholder = "我的机场",
                )
                Spacer(Modifier.height(10.dp))
                QyButton(
                    text = if (importing) "正在下载…" else "下载并导入",
                    onClick = { onDownload(url, urlName) },
                    enabled = url.isNotBlank() && !importing,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        InfoNote("下载请求带 User-Agent: clash-verge/v1.7.7 与 Accept: */*，机场 / 订阅面板才会返回完整 Clash YAML（而不是 Base64 节点列表）。若返回的是 Loon .conf 也会自动识别并转换。")

        // ------------------------------------------------------------ 粘贴文本导入
        SectionHeader(title = "粘贴 Clash YAML / Loon .conf 文本")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = text,
                    onValueChange = { text = it },
                    label = "配置原文（自动识别 Clash YAML 或 Loon [General]/[Proxy]…）",
                    placeholder = "[General]\n… 或 proxies:\n  - name: ...",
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
                        text = "解析并导入",
                        onClick = { onImportText("本地粘贴的配置", text) },
                        enabled = text.isNotBlank() && !importing,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        InfoNote("Loon .conf 会自动转换为 mihomo YAML：转换节点 / 订阅（proxy-providers）/ 筛选（use + filter）/ 策略组 / 规则 / 远程规则集（rule-providers）/ Hosts 与 DNS 分流，并在保存后展示完整转换统计与每一条提醒（不支持的 Rewrite / Script / Plugin / MITM / Proxy Chain 等会逐条列出，不会静默丢弃）。")
        InfoNote("导入后轻羽保留你配置的 proxies / proxy-groups / rules / dns / hosts / proxy-providers / rule-providers 等业务配置；external-controller、secret、mixed-port、allow-lan、sniffer、geox-url 以及 Root 模式的 tun（enable / stack: mixed / auto-route / auto-detect-interface / dns-hijack）由轻羽运行时注入覆盖，保证仪表盘、实时连接、策略切换与远程中继都能正常工作。")
        InfoNote("保存后请到仪表盘断开再重连内核生效。自定义 YAML 运行期间，界面里的节点 / 规则页仍显示内置示例数据，不影响内核实际按自定义 YAML 转发。")

        // ------------------------------------------------------------ 对话框
        if (showDeleteId != null) {
            val target = profiles.firstOrNull { it.id == showDeleteId }
            ConfirmDialog(
                title = "删除配置档案",
                message = "会从列表移除「${target?.name ?: "该配置"}」并删除其 YAML 文件；若它正在生效，会自动切换到下一个配置或切回内置示例配置。",
                confirmText = "删除",
                onConfirm = { showDeleteId?.let { onDeleteProfile(it) } },
                onDismiss = { showDeleteId = null },
            )
        }
        if (showRenameId != null) {
            AlertDialog(
                onDismissRequest = { showRenameId = null },
                containerColor = c.surface,
                titleContentColor = c.text,
                textContentColor = c.text2,
                title = { Text(text = "重命名配置档案", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
                text = {
                    QyField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        label = "配置名称",
                        placeholder = "如：我的机场",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        val id = showRenameId
                        val newName = renameDraft.trim()
                        if (id != null) {
                            if (newName.isBlank()) onToast("名称不能为空") else {
                                onRenameProfile(id, newName)
                                showRenameId = null
                            }
                        }
                    }) {
                        Text(text = "保存", color = c.accent, fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showRenameId = null }) {
                        Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
                    }
                },
            )
        }
    }
}

@Composable
private fun ActionText(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text = text,
        color = color,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 6.dp, vertical = 4.dp),
    )
}

private fun readYamlClipboard(context: Context): String {
    return runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip ?: return@runCatching ""
        if (clip.itemCount <= 0) "" else clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    }.getOrDefault("")
}
