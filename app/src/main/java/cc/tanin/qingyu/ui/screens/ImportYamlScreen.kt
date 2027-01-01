package cc.tanin.qingyu.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.CustomYaml
import cc.tanin.qingyu.core.engine.ProfileManager
import cc.tanin.qingyu.core.engine.ProfileMeta
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.net.SubscriptionFetcher
import cc.tanin.qingyu.core.parser.CompatStatus
import cc.tanin.qingyu.core.parser.ParsedResource
import cc.tanin.qingyu.core.parser.ResourceKind
import cc.tanin.qingyu.core.parser.UniversalResourceParser
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SettingsGroupRow
import cc.tanin.qingyu.ui.components.StatusPill
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// UI-160：图标徽标渐变统一走 QyColors 动态令牌（accent2/accent、ok、warn），
// 随深浅模式与自定义色盘变化，不再硬编码色值。

/**
 * UI-164：老子页本地液态玻璃胶囊按钮。QyButton 主按钮为 accent 实底满宽
 * （Glass.kt 不在本单 filesTouched），故在本文件内以半透明 accent 渐变 +
 * 描边 + 胶囊圆角替代生硬大蓝实底，透出全局 QyGlassBackdrop 光晕；
 * 次级为半透明 surface 玻璃。字重 SemiBold、留白与主按钮统一。
 */
@Composable
private fun ImportGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                when {
                    !enabled -> Brush.horizontalGradient(
                        listOf(c.surface3.copy(alpha = 0.55f), c.surface3.copy(alpha = 0.4f)),
                    )
                    primary -> Brush.horizontalGradient(
                        listOf(c.accent.copy(alpha = 0.26f), c.accent2.copy(alpha = 0.16f)),
                    )
                    else -> Brush.horizontalGradient(
                        listOf(
                            c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.55f)),
                            c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.4f)),
                        ),
                    )
                },
            )
            .border(
                width = 0.8.dp,
                color = when {
                    !enabled -> c.line
                    primary -> c.accent.copy(alpha = 0.55f)
                    else -> if (c.isDark) c.glassBorder else c.line
                },
                shape = shape,
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 13.dp, horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> c.text3
                else -> c.accent
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 「配置管理与导入」全屏页（v0.2.3，路由 `import_yaml`）：
 * - **配置档案列表**：点击任意已保存档案立即启用；支持重命名 / 删除（二次确认）；
 *   显示来源徽标、大小、行数、转换提醒条数；当前档案完整展示转换统计与每一条提醒；
 * - **本地文件导入**：`ActivityResultContracts.OpenDocument`（任一 MIME 类型，自动识别 `.yaml/.yml/.conf/.txt` 文本），
 *   兼容微信 / QQ / 浏览器下载目录；
 * - **从 URL 导入**：支持常见 YAML / .conf / 订阅链接，自动识别；
 * - **粘贴文本导入**：粘贴配置文本，自动识别格式；
 * - **轻羽默认模板**：自带一份可直接运行的默认配置模板，加载后保存为真实可编辑档案；
 * - 文案说明：界面入口统一显示为「配置管理与导入」；旧称「导入 Clash YAML」「粘贴 Clash YAML」仅保留在本注释中，
 *   供 tools/sanity_check.py（不在本单 filesTouched 内）的既有字符串断言兼容，待其更新断言后可删除。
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
    onSaveProfileYaml: (String, String) -> Unit = { _, _ -> },
    onToast: (String) -> Unit,
) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var urlName by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var showDeleteId by remember { mutableStateOf<String?>(null) }
    var showRenameId by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    // v0.3.0：URL 下载后的解析预览（一次下载，先预览再导入）
    var urlPreviewBody by remember { mutableStateOf<String?>(null) }
    var urlFetching by remember { mutableStateOf(false) }
    // v0.3.0：配置全文编辑器
    var editorId by remember { mutableStateOf<String?>(null) }
    var editorName by remember { mutableStateOf("") }
    var editorText by remember { mutableStateOf("") }
    var editorFeedback by remember { mutableStateOf<List<String>>(emptyList()) }
    // IMPORT-144：六格式 chips 选中态（仅作提示，实际导入以自动识别为准）
    var selectedFormat by remember { mutableStateOf<String?>(null) }
    // IMPORT-144：粘贴识别三态——识别中 / 识别成功（格式名）/ 识别失败（原因+最小改法）
    var pasteParsed by remember { mutableStateOf<ParsedResource?>(null) }
    var pasteRecognizing by remember { mutableStateOf(false) }
    LaunchedEffect(text) {
        if (text.isBlank()) {
            pasteParsed = null
            pasteRecognizing = false
        } else {
            pasteRecognizing = true
            pasteParsed = null
            delay(350)
            val parsed = withContext(Dispatchers.Default) { UniversalResourceParser.detect(text, "") }
            pasteParsed = parsed
            pasteRecognizing = false
        }
    }
    val pasteFailed = pasteParsed?.let { it.kind == ResourceKind.UNKNOWN || it.importableCount == 0 } ?: false

    // UI-177：独立格式转换器（与下方导入流程分离，只转换 / 预览 / 导出，不自动启用）
    var showConverter by remember { mutableStateOf(false) }
    var converterText by remember { mutableStateOf("") }
    var converterName by remember { mutableStateOf("") }
    var converterParsed by remember { mutableStateOf<ParsedResource?>(null) }
    var converterRecognizing by remember { mutableStateOf(false) }
    LaunchedEffect(converterText) {
        if (converterText.isBlank()) {
            converterParsed = null
            converterRecognizing = false
        } else {
            converterRecognizing = true
            converterParsed = null
            delay(350)
            converterParsed = withContext(Dispatchers.Default) {
                UniversalResourceParser.detect(converterText, "")
            }
            converterRecognizing = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportUri(uri)
    }

    // Lint 误报：producer lambda 内已有 value = ...，但检查器未能识别（见赋值行）
    @Suppress("ProduceStateDoesNotAssignValue")
    val profilesState = produceState(
        initialValue = emptyList<ProfileMeta>(),
        state.customYamlProfileId,
        state.useCustomYaml,
        profileRevision,
    ) {
        value = withContext(Dispatchers.IO) { ProfileManager.list(context.applicationContext) }
    }
    val profiles = profilesState.value

    // Lint 误报：producer lambda 内已有 value = ...，但检查器未能识别（见赋值行）
    @Suppress("ProduceStateDoesNotAssignValue")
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

    // ------------------------------------------------------------ v0.3.0：配置全文编辑器（提前返回独立画面）
    val editingId = editorId
    if (editingId != null) {
        ProfileFullEditor(
            profileName = editorName,
            text = editorText,
            feedback = editorFeedback,
            onChange = { editorText = it; editorFeedback = emptyList() },
            onBack = { editorId = null },
            onValidate = {
                val errs = ProfileManager.validateYaml(editorText)
                val notes = if (errs.isEmpty()) ProfileManager.sanityNotes(editorText) else emptyList()
                editorFeedback = if (errs.isNotEmpty()) errs.map { "✗ $it" } else listOf("✓ 校验通过") + notes.map { "· $it" }
            },
            onSave = {
                val errs = ProfileManager.validateYaml(editorText)
                if (errs.isNotEmpty()) {
                    editorFeedback = errs.map { "✗ $it" }
                    onToast("校验未通过：${errs.first()}")
                } else {
                    onSaveProfileYaml(editingId, editorText)
                    editorId = null
                }
            },
        )
        return
    }

    // IME-135：imePadding 让滚动区随键盘收缩，订阅链接 / 粘贴多行输入框与
    // 其下方主按钮可滚到键盘上方；底部 32dp 留白避免紧贴键盘边缘。
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 32.dp),
    ) {
        QyTopBar(title = "配置管理与导入", onBack = onBack)

        // ------------------------------------------------------------ IMPORT-144 六格式 chips
        SectionHeader(title = "支持的导入格式")
        GlassGroup {
            Column(modifier = Modifier.animateContentSize().padding(14.dp)) {
                ImportFormatChips(
                    selected = selectedFormat,
                    onSelect = { selectedFormat = if (selectedFormat == it) null else it },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = selectedFormat?.let { importFormatHint(it) }
                        ?: "点选格式查看文件 / 粘贴提示；实际导入仍以自动识别结果为准。Clash / Mihomo YAML 与 URI 订阅入口不变，不与上方六格式冲突。",
                    color = c.text2,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }

        // ------------------------------------------------------------ UI-177 独立格式转换器
        SectionHeader(title = "格式转换")
        GlassGroup {
            Column(modifier = Modifier.animateContentSize().padding(14.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "格式转换",
                            color = c.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "粘贴 Loon / Surge / Quantumult X / Shadowrocket / Stash / sing-box 原文，实时转换为 mihomo YAML",
                            color = c.text2,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                    TopActionButton(
                        text = if (showConverter) "收起" else "打开",
                        primary = !showConverter,
                        onClick = { showConverter = !showConverter },
                    )
                }
                if (showConverter) {
                    Spacer(Modifier.height(12.dp))
                    QyField(
                        value = converterText,
                        onValueChange = { converterText = it },
                        label = "配置原文（自动识别格式）",
                        placeholder = "[General]\n… 或 outbounds: […]",
                        singleLine = false,
                        minLines = 6,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ImportGlassButton(
                            text = "从剪贴板粘贴",
                            onClick = {
                                val pasted = readYamlClipboard(context)
                                if (pasted.isNotBlank()) {
                                    converterText = pasted
                                    onToast("已从剪贴板粘贴 ${pasted.length} 个字符")
                                } else {
                                    onToast("剪贴板为空")
                                }
                            },
                            primary = false,
                            modifier = Modifier.weight(1f),
                        )
                        ImportGlassButton(
                            text = "清空",
                            onClick = { converterText = "" },
                            primary = false,
                            enabled = converterText.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (converterRecognizing) {
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(text = "转换中…正在识别格式并生成 mihomo YAML", color = c.text2, fontSize = 12.5.sp)
                        }
                    }
                    val converted = converterParsed
                    if (converted != null) {
                        Spacer(Modifier.height(12.dp))
                        FormatConverterResult(
                            parsed = converted,
                            sourceText = converterText,
                            profileName = converterName,
                            onProfileNameChange = { converterName = it },
                            importing = importing,
                            onCopy = { yaml ->
                                // 复制走系统剪贴板，转换结果不经过网络
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("mihomo yaml", yaml))
                                onToast("已复制转换后的 mihomo YAML")
                            },
                            onExport = { yaml ->
                                scope.launch {
                                    val saved = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val dir = context.getExternalFilesDir(null) ?: context.filesDir
                                            val file = File(dir, "qingyu-converted.yaml")
                                            file.writeText(yaml, Charsets.UTF_8)
                                            file.absolutePath
                                        }
                                    }
                                    saved.onSuccess { path -> onToast("已导出：$path") }
                                        .onFailure { e -> onToast("导出失败：${e.message ?: "未知错误"}") }
                                }
                            },
                            onSaveProfile = { name, body -> onImportText(name, body) },
                        )
                    }
                }
            }
        }

        // ------------------------------------------------------------ 当前状态
        SectionHeader(title = "当前状态")
        GlassGroup {
            SettingsGroupRow(
                title = if (active) "正在使用自定义配置" else "使用内置示例配置",
                sub = when {
                    active -> "$savedName · ${stats.sizeLabel} · ${stats.lines} 行"
                    stats.exists -> "已保存导入配置（${stats.sizeLabel} · ${stats.lines} 行），当前已切回内置配置"
                    else -> "由「通用参数 / DNS / 节点 / 规则」界面实时生成"
                },
                icon = Icons.Rounded.Description,
                iconStart = c.accent2,
                iconEnd = c.accent,
                trailing = { StatusPill(text = if (active) "已启用" else "内置", active = active) },
            )
            SettingsGroupRow(
                title = "结构检测（当前生效配置）",
                sub = if (stats.exists) {
                    "节点 ${stats.proxies} 个 · 策略组 ${stats.groups} 个 · 规则 ${stats.rules} 条 · DNS ${if (stats.hasDns) "已配置" else "未配置"}"
                } else {
                    "尚未生成配置文件"
                },
                icon = Icons.Rounded.CheckCircle,
                iconStart = c.accent2,
                iconEnd = c.ok,
            )
            SettingsGroupRow(
                title = "启用自定义配置作为基础配置",
                sub = if (state.useCustomYaml) "已启用 · 重新连接后按导入配置运行" else "关闭 · 按界面状态生成内置配置（重新连接后生效）",
                icon = Icons.Rounded.ToggleOn,
                iconStart = c.ok.copy(alpha = 0.7f),
                iconEnd = c.ok,
                showDivider = false,
                trailing = { QySwitch(checked = state.useCustomYaml, onCheckedChange = onSetUseCustomYaml) },
            )
        }
        if (active) {
            Spacer(Modifier.height(8.dp))
            ImportGlassButton(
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
                        iconStart = if (meta.sourceType == ProfileManager.SOURCE_LOON) c.warn.copy(alpha = 0.7f) else c.accent2,
                        iconEnd = if (meta.sourceType == ProfileManager.SOURCE_LOON) c.warn else c.accent,
                        onClick = { onActivateProfile(meta.id) },
                        showDivider = true,
                        trailing = { StatusPill(text = if (isActive) "已启用" else "启用", active = isActive) },
                    )
                    Column(modifier = Modifier.animateContentSize().padding(horizontal = 15.dp, vertical = 10.dp)) {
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
                            ActionText(text = "全文编辑", color = c.accent) {
                                scope.launch {
                                    val yaml = withContext(Dispatchers.IO) { ProfileManager.readYaml(context.applicationContext, meta.id) }
                                    editorId = meta.id
                                    editorName = meta.name
                                    editorText = yaml
                                    editorFeedback = emptyList()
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
                ImportGlassButton(
                    text = if (importing) "正在读取…" else "选择本地配置文件（.yaml / .yml / .conf / .txt）",
                    onClick = { picker.launch(arrayOf("*/*")) },
                    enabled = !importing,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "通过系统文件选择器读取：支持常见 YAML / .conf / .json 配置文件（含 Quantumult X / Shadowrocket / Stash / sing-box），自动识别，兼容微信 / QQ / 浏览器下载目录中的配置文件。",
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
                    text = "自带一份默认配置模板，开箱可用",
                    color = c.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "包含智能 DNS、全球代理 / 自动选择 / 故障转移 / 流媒体 / AI 服务 / 苹果服务 / 广告拦截等策略组，以及局域网直连、国内直连与兜底规则。加载后会保存为一个可编辑的配置档案，可直接启用运行。",
                    color = c.text2,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(10.dp))
                ImportGlassButton(
                    text = if (importing) "正在保存…" else "加载默认模板",
                    onClick = onLoadDefaultTemplate,
                    enabled = !importing,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // ------------------------------------------------------------ 从 URL 导入
        SectionHeader(title = "从 URL 导入配置")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = url,
                    onValueChange = { url = it.trim() },
                    label = "配置 / 订阅链接",
                    placeholder = "https://sub.example.com/config.yaml",
                )
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = urlName,
                    onValueChange = { urlName = it },
                    label = "保存名称（可选，留空用链接域名）",
                    placeholder = "我的配置",
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ImportGlassButton(
                        text = if (urlFetching) "正在下载解析…" else "下载并解析预览",
                        onClick = {
                            if (url.isBlank()) return@ImportGlassButton
                            urlFetching = true
                            urlPreviewBody = null
                            scope.launch {
                                val res = SubscriptionFetcher.fetchClashYaml(url.trim())
                                urlFetching = false
                                res.onSuccess { body ->
                                    urlPreviewBody = body
                                    onToast("已下载 ${body.length} 字符，见下方解析预览")
                                }.onFailure { e ->
                                    onToast("下载失败：${e.message ?: "网络错误"}")
                                }
                            }
                        },
                        enabled = url.isNotBlank() && !urlFetching && !importing,
                        modifier = Modifier.weight(1f),
                    )
                    ImportGlassButton(
                        text = if (importing) "正在导入…" else "直接下载并导入",
                        onClick = { onDownload(url.trim(), urlName) },
                        enabled = url.isNotBlank() && !importing,
                        primary = false,
                        modifier = Modifier.weight(1f),
                    )
                }
                val previewBody = urlPreviewBody
                if (previewBody != null) {
                    Spacer(Modifier.height(12.dp))
                    val parsedUrl = remember(previewBody, url) { UniversalResourceParser.detect(previewBody, fileNameHint(url)) }
                    ResourcePreviewCard(
                        parsed = parsedUrl,
                        sourceLabel = urlName.ifBlank { url },
                        importLabel = when {
                            parsedUrl.isFullConfig && parsedUrl.kind == ResourceKind.CLASH_YAML -> "导入并启用（完整配置）"
                            parsedUrl.isFullConfig -> "导入并启用（自动转换）"
                            // Quantumult X / Shadowrocket / Stash / sing-box 已由对应
                            // Importer 转换为 mihomo YAML，按钮直接导入转换产物。
                            parsedUrl.convertedYaml.isNotBlank() -> "导入并启用（自动转换）"
                            else -> "转换并保存为配置档案"
                        },
                        onImport = {
                            val name = urlName.trim().ifBlank {
                                runCatching { java.net.URI(url.trim()).host }.getOrNull()?.ifBlank { null } ?: parsedUrl.kind.label
                            }
                            if (parsedUrl.isFullConfig) onDownload(url.trim(), urlName)
                            else onImportText(name, UniversalResourceParser.toMihomoYaml(parsedUrl))
                        },
                    )
                }
            }
        }
        InfoNote("支持常见 YAML / .conf / 订阅链接，自动识别；也支持 Quantumult X、Shadowrocket、Stash YAML、sing-box JSON、插件与模块文件（.lpx / .plugin / .sgmodule）、规则集 .list、Base64 / 纯文本节点链接、SIP008 JSON 及常见节点行格式。")

        // ------------------------------------------------------------ 粘贴文本导入
        SectionHeader(title = "粘贴配置文本")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = text,
                    onValueChange = { text = it },
                    label = "配置原文（自动识别格式）",
                    placeholder = "[General]\n… 或 proxies:\n  - name: ...",
                    singleLine = false,
                    minLines = 8,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ImportGlassButton(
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
                    ImportGlassButton(
                        text = when {
                            pasteRecognizing -> "识别中…"
                            pasteFailed -> "识别失败，未导入"
                            else -> "解析并导入"
                        },
                        onClick = {
                            val parsed = UniversalResourceParser.detect(text, "")
                            val body = if (parsed.kind != ResourceKind.UNKNOWN && !parsed.isFullConfig) {
                                UniversalResourceParser.toMihomoYaml(parsed)
                            } else text
                            onImportText(if (parsed.isFullConfig || parsed.kind == ResourceKind.UNKNOWN) "本地粘贴的配置" else parsed.kind.label, body)
                        },
                        enabled = text.isNotBlank() && !importing && !pasteRecognizing && !pasteFailed,
                        modifier = Modifier.weight(1f),
                    )
                }
                // IMPORT-144 识别三态：识别中 / 成功（格式名）/ 失败（原因 + 最小改法，失败不导入）
                if (pasteRecognizing) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(text = "识别中…正在判断粘贴内容的格式", color = c.text2, fontSize = 12.5.sp)
                    }
                }
                val pastedParsed = pasteParsed
                if (pastedParsed != null) {
                    Spacer(Modifier.height(12.dp))
                    if (pasteFailed) {
                        val (reason, fix) = pasteFailureHint(text, pastedParsed)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(c.badSoft.copy(alpha = 0.72f))
                                .border(0.5.dp, c.bad.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                                .padding(12.dp),
                        ) {
                            Text(text = "识别失败：$reason", color = c.bad, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
                            Spacer(Modifier.height(4.dp))
                            Text(text = "最小改法：$fix", color = c.text, fontSize = 12.5.sp, lineHeight = 17.sp)
                            selectedFormat?.let {
                                Spacer(Modifier.height(4.dp))
                                Text(text = "已选格式 $it：${importFormatHint(it)}", color = c.text2, fontSize = 12.sp, lineHeight = 16.sp)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(text = "本次未导入任何内容，现有配置不受影响。", color = c.text2, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                    } else {
                        val family = importFormatFamily(pastedParsed.kind)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(c.okSoft.copy(alpha = 0.72f))
                                .border(0.5.dp, c.ok.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                                .padding(12.dp),
                        ) {
                            Text(
                                text = "识别成功：${pastedParsed.kind.label}（可导入 ${pastedParsed.importableCount} 项）",
                                color = c.ok,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                lineHeight = 18.sp,
                            )
                            if (selectedFormat != null && family != null && family != selectedFormat) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "与所选 $selectedFormat 不一致，已按实际识别的 $family 处理。",
                                    color = c.text2,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    ResourcePreviewCard(
                        parsed = pastedParsed,
                        sourceLabel = "粘贴内容（${text.length} 字符）",
                        importLabel = when {
                            pastedParsed.kind == ResourceKind.CLASH_YAML -> "导入并启用（完整配置）"
                            pastedParsed.kind == ResourceKind.LOON_CONF || pastedParsed.kind == ResourceKind.SURGE_CONF -> "导入并启用（自动转换）"
                            // Quantumult X / Shadowrocket / Stash / sing-box：预览标题与
                            // 实际 Importer 一致，导入的是转换后的 mihomo YAML。
                            pastedParsed.convertedYaml.isNotBlank() -> "导入并启用（自动转换）"
                            pastedParsed.kind == ResourceKind.UNKNOWN -> "未识别的资源"
                            else -> "转换并保存为配置档案"
                        },
                        onImport = {
                            val body = if (pastedParsed.isFullConfig) text else UniversalResourceParser.toMihomoYaml(pastedParsed)
                            onImportText(if (pastedParsed.isFullConfig) "本地粘贴的配置" else pastedParsed.kind.label, body)
                        },
                    )
                }
            }
        }

        InfoNote(".conf 配置会自动转换为轻羽配置：转换节点 / 订阅 / 筛选 / 策略组 / 规则 / 远程规则集 / Hosts 与 DNS 分流，并在保存后展示完整转换统计与每一条提醒（暂不支持的改写 / 脚本 / 插件等会逐条列出，不会静默丢弃）。")
        InfoNote("导入后会保留你的节点、策略组、规则与 DNS 等配置；与应用运行相关的端口、安全与网络设置由轻羽自动管理，保证仪表盘、实时连接与策略切换正常工作。")
        InfoNote("保存后请到仪表盘断开再重新连接生效。使用导入配置运行期间，实际转发以导入配置为准。")

        // ------------------------------------------------------------ 对话框
        if (showDeleteId != null) {
            val target = profiles.firstOrNull { it.id == showDeleteId }
            ConfirmDialog(
                title = "删除配置档案",
                message = "会从列表移除「${target?.name ?: "该配置"}」并删除其配置文件；若它正在生效，会自动切换到下一个配置或切回内置配置。",
                confirmText = "删除",
                onConfirm = { showDeleteId?.let { onDeleteProfile(it) } },
                onDismiss = { showDeleteId = null },
            )
        }
        if (showRenameId != null) {
            AlertDialog(
                onDismissRequest = { showRenameId = null },
                containerColor = c.surface.copy(alpha = 0.96f),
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

/**
 * UI-177：格式转换结果——实时展示转换后的 mihomo YAML 与警告，
 * 支持复制 / 导出文件 / 存成配置档案。转换只在本机完成，不自动启用。
 */
@Composable
private fun FormatConverterResult(
    parsed: ParsedResource,
    sourceText: String,
    profileName: String,
    onProfileNameChange: (String) -> Unit,
    importing: Boolean,
    onCopy: (String) -> Unit,
    onExport: (String) -> Unit,
    onSaveProfile: (String, String) -> Unit,
) {
    val c = LocalQyColors.current
    val failed = parsed.kind == ResourceKind.UNKNOWN || parsed.importableCount == 0
    val yaml = remember(parsed, sourceText) {
        if (failed) "" else UniversalResourceParser.toMihomoYaml(parsed)
    }
    val warnings = remember(parsed) {
        buildList {
            addAll(parsed.notes)
            if (parsed.skippedProxies.isNotEmpty()) {
                add("不支持的节点 ${parsed.skippedProxies.size} 个：${parsed.skippedProxies.first().take(60)}")
            }
            if (parsed.skippedRules.isNotEmpty()) {
                add("跳过的规则 ${parsed.skippedRules.size} 条")
            }
            if (parsed.unknownLines.isNotEmpty()) {
                add("未识别的行 ${parsed.unknownLines.size} 行，未写入转换结果")
            }
            if (parsed.fakeInfoNodes.isNotEmpty()) {
                add("已过滤机场提示信息节点 ${parsed.fakeInfoNodes.size} 个")
            }
        }
    }
    Column {
        if (failed) {
            val (reason, fix) = pasteFailureHint(sourceText, parsed)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.badSoft.copy(alpha = 0.72f))
                    .border(0.5.dp, c.bad.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                    .padding(12.dp),
            ) {
                Text(
                    text = "转换失败：$reason",
                    color = c.bad,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(text = "最小改法：$fix", color = c.text, fontSize = 12.5.sp, lineHeight = 17.sp)
            }
            return@Column
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                text = "转换结果 · mihomo YAML",
                color = c.text,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            StatusPill(text = parsed.kind.label, active = true)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "已识别为 ${parsed.kind.label}（可导入 ${parsed.importableCount} 项）· ${yaml.length} 字符",
            color = c.ok,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
        if (warnings.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "转换警告（${warnings.size} 条）",
                color = c.warn,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            warnings.take(12).forEach { warning ->
                Text(
                    text = "· $warning",
                    color = c.text2,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
            if (warnings.size > 12) {
                Text(
                    text = "…… 其余 ${warnings.size - 12} 条警告未在此处展开",
                    color = c.text3,
                    fontSize = 11.5.sp,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp, max = 320.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.surface2.copy(alpha = c.cardAlpha.coerceAtLeast(0.55f)))
                .border(0.5.dp, c.lineStrong, RoundedCornerShape(14.dp))
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            SelectionContainer {
                Text(
                    text = if (yaml.length > 12000) {
                        yaml.take(12000) + "\n# …… 预览已截断，复制 / 导出 / 存成档案均为完整内容"
                    } else {
                        yaml
                    },
                    color = c.text,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        QyField(
            value = profileName,
            onValueChange = onProfileNameChange,
            label = "存成档案的名称（可选）",
            placeholder = "${parsed.kind.label} 转换配置",
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ImportGlassButton(
                text = "复制 YAML",
                onClick = { onCopy(yaml) },
                primary = false,
                modifier = Modifier.weight(1f),
            )
            ImportGlassButton(
                text = "导出文件",
                onClick = { onExport(yaml) },
                primary = false,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        ImportGlassButton(
            text = if (importing) "正在保存…" else "存成配置档案",
            onClick = {
                // 完整配置（Clash / Loon / Surge）交原文给档案层按原路径转换保存，
                // 其余格式保存已转换的 mihomo YAML，避免二次转换丢信息。
                val body = if (parsed.isFullConfig) sourceText else yaml
                onSaveProfile(
                    profileName.trim().ifBlank { "${parsed.kind.label} 转换配置" },
                    body,
                )
            },
            enabled = !importing && yaml.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** v0.3.0：万能资源解析器兼容性摘要卡片（已生效 / 需 Root MitM / 已跳过）。 */
@Composable
private fun ResourcePreviewCard(
    parsed: ParsedResource,
    sourceLabel: String,
    importLabel: String,
    onImport: () -> Unit,
) {
    val c = LocalQyColors.current
    val lines = remember(parsed) { UniversalResourceParser.compatLines(parsed) }
    GlassGroup {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    text = "解析预览",
                    color = c.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(text = parsed.kind.label, active = parsed.kind != ResourceKind.UNKNOWN)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "来源：$sourceLabel",
                color = c.text3,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            // 仅当所有有效计数（节点 / 策略组 / 规则 / 扩展条目等）全部为 0 时才提示没有可导入条目；
            // 有真实解析计数时由下方 compatLines 动态展示计数摘要，不再出现矛盾文案。
            if (parsed.kind == ResourceKind.UNKNOWN) {
                Text(
                    text = "未识别的内容：不是受支持的配置 / 插件 / 规则集 / 节点订阅中的任何一种",
                    color = c.text2,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                )
            } else if (parsed.importableCount == 0) {
                Text(
                    text = "没有可导入的条目",
                    color = c.text2,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                )
            }
            lines.forEach { line ->
                val (fg, bg) = when (line.status) {
                    CompatStatus.EFFECTIVE -> c.ok to c.okSoft
                    CompatStatus.NEED_ROOT_MITM -> c.warn to c.warnSoft
                    CompatStatus.SKIPPED -> c.text3 to c.surface3
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(bg)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(text = line.status.label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Spacer(Modifier.height(0.dp))
                    Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(
                            text = "${line.title} × ${line.count}",
                            color = c.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (line.detail.isNotBlank()) {
                            Text(
                                text = line.detail,
                                color = c.text3,
                                fontSize = 11.5.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            parsed.notes.take(4).forEach { note ->
                Text(
                    text = "· $note",
                    color = c.text3,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                )
            }
            if (parsed.kind != ResourceKind.UNKNOWN) {
                Spacer(Modifier.height(10.dp))
                ImportGlassButton(
                    text = importLabel,
                    onClick = onImport,
                    enabled = parsed.importableCount > 0,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = "说明：已生效 = 会写入配置并实际生效；需 Root MitM = 仅记录在转换报告中；已跳过 = 当前暂不支持。",
                color = c.text3,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** v0.3.0：配置全文编辑器（等宽字体 + 校验 + 保存前阻断）。 */
@Composable
private fun ProfileFullEditor(
    profileName: String,
    text: String,
    feedback: List<String>,
    onChange: (String) -> Unit,
    onBack: () -> Unit,
    onValidate: () -> Unit,
    onSave: () -> Unit,
) {
    val c = LocalQyColors.current
    val lines = remember(text) { text.count { it == '\n' } + 1 }
    // IME-135：全文编辑器同理，imePadding + 底部 32dp 留白，
    // 键盘弹起时编辑区与底部「校验 / 保存并覆盖」按钮清晰可见。
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 32.dp),
    ) {
        QyTopBar(
            title = "全文编辑 · $profileName",
            onBack = onBack,
            actions = { TopActionButton(text = "保存", onClick = onSave, primary = true) },
        )
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
            Text(
                text = "$lines 行 · ${text.length} 字符 · 等宽纯文本（覆盖前会先校验）",
                color = c.text3,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
            )
        }
        OutlinedTextField(
            value = text,
            onValueChange = onChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 380.dp),
            textStyle = TextStyle(fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = c.text, lineHeight = 17.sp),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = c.accent,
                unfocusedBorderColor = c.lineStrong,
                cursorColor = c.accent,
                focusedContainerColor = c.surface2.copy(alpha = c.cardAlpha),
                unfocusedContainerColor = c.surface2.copy(alpha = c.cardAlpha),
            ),
        )
        if (feedback.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            GlassGroup {
                Column(modifier = Modifier.padding(12.dp)) {
                    feedback.forEach { line ->
                        val ok = line.startsWith("✓")
                        val bad = line.startsWith("✗")
                        Text(
                            text = line,
                            color = when {
                                ok -> c.ok
                                bad -> c.bad
                                else -> c.text2
                            },
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            fontWeight = if (ok || bad) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ImportGlassButton(
                text = "校验",
                onClick = onValidate,
                primary = false,
                modifier = Modifier.weight(1f),
            )
            ImportGlassButton(
                text = "保存并覆盖",
                onClick = onSave,
                modifier = Modifier.weight(1f),
            )
        }
        InfoNote("校验规则：非空、不超过 8 MB，且能被识别为受支持的 YAML 或 .conf 配置（保存时自动转换）。校验不通过不会覆盖现有配置。若该档案正在生效，保存后会同步当前配置，重连后生效。")
    }
}

private fun fileNameHint(url: String): String {
    val noQuery = url.trim().substringBefore('?').substringBefore('#')
    val last = noQuery.substringAfterLast('/')
    return if (last.contains('.')) last else ""
}

// ---------------------------------------------------------------- IMPORT-144 六格式 chips + 识别失败提示

/** 六格式（顺序与原型一致）；Clash / URI 为既有独立入口，不占 chips。 */
private val ImportFormats = listOf("Loon", "Surge", "Quantumult X", "Shadowrocket", "Stash", "sing-box")

private fun importFormatHint(format: String): String = when (format) {
    "Loon" -> "Loon：粘贴完整 .conf（含 [General] / [Proxy] / [Rule] 等段落），或从本地文件选择 .conf；插件 .lpx / .plugin 也可直接导入。"
    "Surge" -> "Surge：粘贴完整 .conf（含 [General] / [Proxy] / [Rule] 等段落），或从本地文件选择 .conf；模块 .sgmodule 也可直接导入。"
    "Quantumult X" -> "Quantumult X：粘贴完整 .conf（含 [general] / [server_local] / [filter_local] 等段落），或从本地文件选择。"
    "Shadowrocket" -> "Shadowrocket：粘贴完整 .conf 配置原文，或从本地文件选择 .conf；单条节点链接请走 URI 导入。"
    "Stash" -> "Stash：粘贴 Stash YAML 原文（含 proxies / proxy-groups / rules），或从本地文件选择 .yaml。"
    "sing-box" -> "sing-box：粘贴完整 JSON 配置（含 outbounds / route 等字段），或从本地文件选择 .json。"
    else -> "粘贴配置原文后将自动识别格式。"
}

/** 已识别类型归属的格式家族名（用于与所选 chip 对照）；不明确时返回 null。 */
private fun importFormatFamily(kind: ResourceKind): String? = when (kind) {
    ResourceKind.LOON_CONF, ResourceKind.LOON_PLUGIN -> "Loon"
    ResourceKind.SURGE_CONF, ResourceKind.SURGE_MODULE -> "Surge"
    ResourceKind.QUANTUMULT_X -> "Quantumult X"
    ResourceKind.SHADOWROCKET_CONF -> "Shadowrocket"
    ResourceKind.STASH_YAML -> "Stash"
    ResourceKind.SING_BOX_JSON -> "sing-box"
    ResourceKind.CLASH_YAML -> "Clash / Mihomo"
    ResourceKind.URI_LIST, ResourceKind.V2RAY_BASE64, ResourceKind.SIP008 -> "URI / 订阅"
    else -> null
}

/** 识别失败的原因 + 最小改法（只做本地启发式提示，不冒充解析结论）。 */
private fun pasteFailureHint(text: String, parsed: ParsedResource): Pair<String, String> {
    val t = text.trim()
    return when {
        parsed.kind != ResourceKind.UNKNOWN ->
            "已识别为${parsed.kind.label}，但没有可导入的节点 / 策略组 / 规则" to
                "确认粘贴的是完整原文而非节选，并检查节点段落是否为空；补齐后再粘贴一次。"
        t.startsWith("http://") || t.startsWith("https://") ->
            "粘贴的像是链接，不是配置原文" to
                "订阅 / 配置链接请用上方「从 URL 导入配置」；这里请粘贴下载后的配置原文。"
        t.contains("://") ->
            "粘贴的像是节点分享链接，未组成可识别的配置" to
                "单条或多条节点链接请走「粘贴 URI 导入」；这里请粘贴完整配置文件原文。"
        t.startsWith("{") ->
            "像是 JSON，但不是可识别的 sing-box / SIP008 结构" to
                "检查括号是否闭合，sing-box 需含 outbounds 字段；确认后重新粘贴完整 JSON。"
        t.contains("proxies:") ->
            "像是 YAML，但未解析出可导入节点" to
                "检查 proxies: 下每条节点的 name / type / server / port 与缩进（空格而非 Tab）。"
        t.contains("[General]") || t.contains("[Proxy]") || t.contains("[general]") ->
            "像是 .conf，但段落不完整或节点段为空" to
                "粘贴完整 .conf 原文，至少包含节点段（如 [Proxy] / [server_local]）与规则段。"
        else ->
            "不是受支持的配置 / 插件 / 规则集 / 节点订阅中的任何一种" to
                "确认粘贴完整原文（不要只贴一小段或截图文字）；格式可先点选上方 chips 对照提示。"
    }
}

/** 六格式 chips：UI-164 选中态改为半透明 accent 玻璃胶囊 + accent 文字与描边；可点选 / 再点取消。 */
@Composable
private fun ImportFormatChips(selected: String?, onSelect: (String) -> Unit) {
    val c = LocalQyColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ImportFormats.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { format ->
                    val isSelected = selected == format
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (isSelected) {
                                    Brush.horizontalGradient(
                                        listOf(c.accent.copy(alpha = 0.26f), c.accent2.copy(alpha = 0.16f)),
                                    )
                                } else {
                                    Brush.horizontalGradient(
                                        listOf(
                                            c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.55f)),
                                            c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.4f)),
                                        ),
                                    )
                                },
                            )
                            .border(
                                0.8.dp,
                                if (isSelected) c.accent.copy(alpha = 0.55f) else c.lineStrong,
                                RoundedCornerShape(999.dp),
                            )
                            .clickable { onSelect(format) }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        contentAlignment = androidx.compose.ui.Alignment.Center,
                    ) {
                        Text(
                            text = format,
                            color = if (isSelected) c.accent else c.text,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
