package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.RewriteRule
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.theme.LocalQyColors
import cc.tanin.qingyu.ui.theme.QyColors
import kotlinx.coroutines.launch

@Composable
fun ExtensionsScreen(
    state: AppState,
    onBack: () -> Unit,
    onToggleRewrite: (String) -> Unit,
    onDeleteRewrite: (String) -> Unit,
    onToggleScript: (String) -> Unit,
    onDeleteScript: (String) -> Unit,
    onTogglePlugin: (String) -> Unit,
    onDeletePlugin: (String) -> Unit,
    onToast: (String) -> Unit,
    /** 从设置页某个扩展入口进入时定位到对应段：rewrite / script / plugin / deeplink；空串表示顶部。 */
    initialSection: String = "",
) {
    val c = LocalQyColors.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val isRoot = state.runMode == RunMode.ROOT
    // UI-107：内置示例项（Defaults 种子、id+名称双匹配）默认关闭。一次性归一化：
    // 首次进入本页把仍开着的示例项关掉并落标记，之后尊重用户手动开关，不再强制。
    // Defaults.kt 不在白名单内，故不在种子数据层改默认值。
    val examplePrefs = remember(context) {
        context.getSharedPreferences("qingyu_ui107", android.content.Context.MODE_PRIVATE)
    }
    var examplesDefaulted by remember {
        mutableStateOf(examplePrefs.getBoolean("examples_defaulted_off", false))
    }
    LaunchedEffect(Unit) {
        if (!examplesDefaulted) {
            state.rewrites.filter { it.on && isExampleRewrite(it.id, it.name) }
                .forEach { onToggleRewrite(it.id) }
            state.scripts.filter { it.on && isExampleScript(it.id, it.name) }
                .forEach { onToggleScript(it.id) }
            examplePrefs.edit().putBoolean("examples_defaulted_off", true).apply()
            examplesDefaulted = true
        }
    }
    val hintShape = RoundedCornerShape(14.dp)
    // 待确认删除的扩展项：(类型, id, 名称)
    var pendingDelete by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    // UI-91：四入口定位对应段（按各段实际条数计算 LazyColumn 下标，空段占 1 项）
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val rewriteHeaderIndex = 1
    val scriptHeaderIndex = rewriteHeaderIndex + 1 + maxOf(1, state.rewrites.size)
    val pluginHeaderIndex = scriptHeaderIndex + 1 + maxOf(1, state.scripts.size) + 1
    val deeplinkHeaderIndex = pluginHeaderIndex + 1 + maxOf(1, state.plugins.size) + 1
    LaunchedEffect(initialSection) {
        val target = when (initialSection) {
            "rewrite" -> rewriteHeaderIndex
            "script" -> scriptHeaderIndex
            "plugin" -> pluginHeaderIndex
            "deeplink" -> deeplinkHeaderIndex
            else -> null
        }
        if (target != null) listState.scrollToItem(target)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            Column {
                QyTopBar(title = "扩展与快捷指令", onBack = onBack)
                // 运行模式提示条
                Text(
                    text = if (isRoot) {
                        "当前为 Root 模式：脚本与复写规则的执行功能规划中，开关暂仅保存配置"
                    } else {
                        "当前为免 Root 模式：扩展执行功能规划中，开关暂仅保存配置"
                    },
                    color = if (isRoot) c.warn else c.accent,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(hintShape)
                        .background(if (isRoot) c.warnSoft else c.accentSoft)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillChip(text = "复写规则", selected = false, onClick = { scope.launch { listState.animateScrollToItem(rewriteHeaderIndex) } })
                    PillChip(text = "脚本", selected = false, onClick = { scope.launch { listState.animateScrollToItem(scriptHeaderIndex) } })
                    PillChip(text = "插件", selected = false, onClick = { scope.launch { listState.animateScrollToItem(pluginHeaderIndex) } })
                    PillChip(text = "快捷指令", selected = false, onClick = { scope.launch { listState.animateScrollToItem(deeplinkHeaderIndex) } })
                }
            }
        }

        // -------------------------------------------------- Rewrite
        item(key = "rewrites_header", contentType = "header") {
            SectionHeader(title = "复写规则 · ${state.rewrites.size} 条")
        }
        if (state.rewrites.isEmpty()) {
            item(key = "rewrites_empty", contentType = "form") {
                GlassGroup { EmptyState("暂无复写规则") }
            }
        } else {
            itemsIndexed(
                items = state.rewrites,
                key = { _, r -> "rewrite_${r.id}" },
                contentType = { _, _ -> "rewrite" },
            ) { index, r ->
                RewriteItem(
                    rule = r,
                    isExample = isExampleRewrite(r.id, r.name),
                    examplesDefaulted = examplesDefaulted,
                    index = index,
                    count = state.rewrites.size,
                    colors = c,
                    onToggle = { onToggleRewrite(r.id) },
                    onDelete = { pendingDelete = Triple("rewrite", r.id, r.name) },
                )
            }
        }

        // -------------------------------------------------- 脚本
        item(key = "scripts_header", contentType = "header") {
            SectionHeader(title = "脚本管理 · ${state.scripts.size} 个")
        }
        if (state.scripts.isEmpty()) {
            item(key = "scripts_empty", contentType = "form") {
                GlassGroup { EmptyState("暂无脚本") }
            }
        } else {
            itemsIndexed(
                items = state.scripts,
                key = { _, s -> "script_${s.id}" },
                contentType = { _, _ -> "script" },
            ) { index, s ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassGroupItem(index, state.scripts.size, c),
                ) {
                    ExtensionRow(
                        title = s.name,
                        lines = listOf(
                            "${Defaults.scriptTypes[s.type] ?: s.type} · ${s.pattern.ifBlank { "-" }} · ${s.script.ifBlank { "-" }}",
                        ),
                        // UI-107：归一化完成前示例项先按关闭展示，避免闪一下开
                        checked = s.on && (examplesDefaulted || !isExampleScript(s.id, s.name)),
                        isExample = isExampleScript(s.id, s.name),
                        onToggle = { onToggleScript(s.id) },
                        onDelete = { pendingDelete = Triple("script", s.id, s.name) },
                        showDivider = false,
                    )
                }
            }
        }
        item(key = "scripts_note", contentType = "footer") {
            InfoNote("当前不会运行任何脚本，开关仅保存配置。")
        }

        // -------------------------------------------------- 插件
        item(key = "plugins_header", contentType = "header") {
            SectionHeader(title = "插件管理 · ${state.plugins.size} 个")
        }
        if (state.plugins.isEmpty()) {
            item(key = "plugins_empty", contentType = "form") {
                GlassGroup { EmptyState("暂无插件") }
            }
        } else {
            itemsIndexed(
                items = state.plugins,
                key = { _, p -> "plugin_${p.id}" },
                contentType = { _, _ -> "plugin" },
            ) { index, p ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassGroupItem(index, state.plugins.size, c),
                ) {
                    ExtensionRow(
                        title = p.name,
                        lines = listOf(p.url, "${p.argCount} 个参数"),
                        checked = p.on,
                        onToggle = { onTogglePlugin(p.id) },
                        onDelete = { pendingDelete = Triple("plugin", p.id, p.name) },
                        showDivider = false,
                    )
                }
            }
        }
        item(key = "plugins_note", contentType = "footer") {
            InfoNote("插件下载与规则合并尚未推出，开关仅保存配置；推出后规则优先级为本地、插件、订阅。")
        }

        // -------------------------------------------------- 深链
        item(key = "deeplinks_header", contentType = "header") {
            SectionHeader(title = "快捷指令")
        }
        itemsIndexed(
            items = Defaults.deepLinks,
            key = { index, _ -> "deeplink_$index" },
            contentType = { _, _ -> "deeplink" },
        ) { index, (title, desc, uri) ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassGroupItem(index, Defaults.deepLinks.size, c),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 15.dp, vertical = 11.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = title, color = c.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(2.dp))
                            Text(text = desc, color = c.text2, fontSize = 12.sp, lineHeight = 17.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        TopActionButton(
                            text = "复制",
                            onClick = {
                                clipboard.setText(AnnotatedString(uri))
                                onToast("已复制 $uri")
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    SelectionContainer {
                        Text(
                            text = uri,
                            color = c.accent,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
        item(key = "deeplinks_note", contentType = "footer") {
            Column {
                Spacer(Modifier.height(6.dp))
                InfoNote("可通过快捷指令或其他应用打开上方链接，也可以复制后粘贴到支持打开链接的应用中使用。")
            }
        }
    }

    pendingDelete?.let { (kind, id, name) ->
        ConfirmDialog(
            title = "删除「$name」",
            message = "删除后将无法恢复，确定要删除吗？",
            confirmText = "删除",
            onConfirm = {
                when (kind) {
                    "rewrite" -> onDeleteRewrite(id)
                    "script" -> onDeleteScript(id)
                    else -> onDeletePlugin(id)
                }
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@Composable
private fun RewriteItem(
    rule: RewriteRule,
    isExample: Boolean,
    examplesDefaulted: Boolean,
    index: Int,
    count: Int,
    colors: QyColors,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glassGroupItem(index, count, colors),
    ) {
        ExtensionRow(
            title = rule.name,
            lines = listOf(
                "${Defaults.rewriteActions[rule.action] ?: rule.action} · /${rule.pattern}/" +
                    if (rule.value.isNotBlank()) " → ${rule.value.lineSequence().first()}" else "",
            ),
            // UI-107：归一化完成前示例项先按关闭展示，避免闪一下开
            checked = rule.on && (examplesDefaulted || !isExample),
            isExample = isExample,
            onToggle = onToggle,
            onDelete = onDelete,
            showDivider = false,
        )
    }
}

@Composable
private fun ExtensionRow(
    title: String,
    lines: List<String>,
    checked: Boolean,
    // UI-107：仅内置示例项显示「示例」徽标，用户自建项与插件不带
    isExample: Boolean = false,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    showDivider: Boolean,
) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = if (checked) c.text else c.text3,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isExample || !checked) {
                    Spacer(Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isExample) {
                            Tag(text = "示例", kind = "warn")
                            if (!checked) Spacer(Modifier.width(6.dp))
                        }
                        if (!checked) {
                            Tag(text = "停用", kind = "muted")
                        }
                    }
                }
                lines.forEach { line ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = line,
                        color = c.text2,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            QySwitch(checked = checked, onCheckedChange = { onToggle() })
            // UI-91：开关与删除 × 区隔 ≥16dp，避免误触危险操作（删除另有确认弹窗）
            Spacer(Modifier.width(16.dp))
            Text(
                text = "✕",
                color = c.bad,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onDelete() }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            )
        }
        if (showDivider) HorizontalDivider(thickness = 0.5.dp, color = c.line)
    }
}

/** UI-107：是否为 Defaults 内置的 Rewrite 示例项（id + 名称双匹配，用户改名后不再视为示例）。 */
private fun isExampleRewrite(id: String, name: String): Boolean =
    Defaults.rewrites.any { it.id == id && it.name == name }

/** UI-107：是否为 Defaults 内置的脚本示例项（id + 名称双匹配，用户改名后不再视为示例）。 */
private fun isExampleScript(id: String, name: String): Boolean =
    Defaults.scripts.any { it.id == id && it.name == name }
