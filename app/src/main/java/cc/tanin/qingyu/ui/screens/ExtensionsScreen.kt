package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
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
import cc.tanin.qingyu.ui.theme.QyColors
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.theme.LocalQyColors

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
) {
    val c = LocalQyColors.current
    val clipboard = LocalClipboardManager.current
    val isRoot = state.runMode == RunMode.ROOT
    val hintShape = RoundedCornerShape(14.dp)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            Column {
                QyTopBar(title = "扩展能力 · 深链", onBack = onBack)
                // 运行模式提示条（对应原型 .mode-hint）
                Text(
                    text = if (isRoot) {
                        "当前为 Root 模式：真机开启 MITM + QuickJS 后可执行改包脚本与 Rewrite"
                    } else {
                        "当前为免 Root 模式：仅生效分流 / 拒绝 / Cron / 面板类项，改包脚本需切换至 Root 模式"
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
            }
        }

        // -------------------------------------------------- Rewrite
        item(key = "rewrites_header", contentType = "header") {
            SectionHeader(title = "Rewrite 复写 · ${state.rewrites.size} 条")
        }
        if (state.rewrites.isEmpty()) {
            item(key = "rewrites_empty", contentType = "form") {
                GlassGroup { EmptyState("暂无 Rewrite") }
            }
        } else {
            itemsIndexed(
                items = state.rewrites,
                key = { _, r -> "rewrite_${r.id}" },
                contentType = { _, _ -> "rewrite" },
            ) { index, r ->
                RewriteItem(
                    rule = r,
                    index = index,
                    count = state.rewrites.size,
                    colors = c,
                    onToggle = { onToggleRewrite(r.id) },
                    onDelete = { onDeleteRewrite(r.id) },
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
                        checked = s.on,
                        onToggle = { onToggleScript(s.id) },
                        onDelete = { onDeleteScript(s.id) },
                        showDivider = false,
                    )
                }
            }
        }
        item(key = "scripts_note", contentType = "footer") {
            InfoNote("v0.1.2 仅做配置管理：QuickJS / 原生 JS 执行运行时与 MITM 引擎属于真机阶段（Phase 2），本版本不执行任何脚本。")
        }

        // -------------------------------------------------- 插件
        item(key = "plugins_header", contentType = "header") {
            SectionHeader(title = "插件管理（.lpx）· ${state.plugins.size} 个")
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
                        onDelete = { onDeletePlugin(p.id) },
                        showDivider = false,
                    )
                }
            }
        }
        item(key = "plugins_note", contentType = "footer") {
            InfoNote(".lpx 拉取、解析与规则合并属于真机阶段（Phase 2）；免 Root 模式只应用插件的规则部分（本地规则 > 插件规则 > 订阅规则）。")
        }

        // -------------------------------------------------- 深链
        item(key = "deeplinks_header", contentType = "header") {
            SectionHeader(title = "快捷指令与深链")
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
                InfoNote("深链已由 AndroidManifest 注册（scheme: qingyu），可用 adb shell am start -a android.intent.action.VIEW -d \"qingyu://on\" 测试。")
            }
        }
    }
}

@Composable
private fun RewriteItem(
    rule: RewriteRule,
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
            checked = rule.on,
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
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    showDivider: Boolean,
) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        color = if (checked) c.text else c.text3,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!checked) {
                        Spacer(Modifier.width(6.dp))
                        Tag(text = "停用", kind = "muted")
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
