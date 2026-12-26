package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.ui.buildItemLabels
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.ModePill
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.theme.LocalQyColors

private val GroupTypes = listOf("select", "url-test", "fallback", "load-balance", "ssid")

@Composable
fun PoliciesScreen(
    state: AppState,
    onSelectItem: (String, String) -> Unit,
    onAddGroup: (String, String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onTestAll: () -> Unit,
) {
    val c = LocalQyColors.current
    var expandedId by remember { mutableStateOf<String?>(state.groups.firstOrNull()?.id) }
    var showAdd by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ProxyGroup?>(null) }
    // id → 名称 与 每个策略组当前选中的成员：只在节点/策略组/选择变化时计算
    val labels = remember(state.nodes, state.groups) { buildItemLabels(state) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            QyTopBar(
                title = "策略",
                actions = { TopActionButton(text = "+ 策略组", onClick = { showAdd = true }, primary = true) },
            )
        }
        item(key = "summary", contentType = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 2.dp, end = 2.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${state.groups.size} 个策略组",
                    color = c.text2,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                TopActionButton(text = "全部测速", onClick = onTestAll)
            }
        }
        if (state.groups.isEmpty()) {
            item(key = "empty", contentType = "header") {
                GlassGroup { EmptyState("暂无策略组，点右上角「+ 策略组」创建") }
            }
        }
        items(
            items = state.groups,
            key = { group -> "group_${group.id}" },
            contentType = { "group" },
        ) { group ->
            GroupCard(
                labels = labels,
                group = group,
                expanded = expandedId == group.id,
                selected = selectedIdOf(state, group),
                onToggleExpand = { expandedId = if (expandedId == group.id) null else group.id },
                onSelectItem = onSelectItem,
                onDelete = { pendingDelete = group },
            )
        }
        item(key = "note", contentType = "footer") {
            Column {
                Spacer(Modifier.height(2.dp))
                InfoNote("策略组支持嵌套其他策略组；fallback 按成员顺序故障转移，url-test 自动选延迟最低，load-balance 按算法分配。")
            }
        }
    }

    if (showAdd) {
        AddGroupDialog(
            onDismiss = { showAdd = false },
            onConfirm = { name, type ->
                onAddGroup(name, type)
                showAdd = false
            },
        )
    }

    pendingDelete?.let { group ->
        ConfirmDialog(
            title = "删除策略组",
            message = "确定删除「${group.name}」？引用它的规则会回落到第一个策略组。",
            onConfirm = { onDeleteGroup(group.id) },
            onDismiss = { pendingDelete = null },
        )
    }
}

/** 策略组当前选中的成员 id（失效时回落到第一个成员）。 */
private fun selectedIdOf(state: AppState, group: ProxyGroup): String {
    val sel = state.groupSelections[group.id]
    if (sel != null && (group.items.contains(sel) || state.groups.any { it.id == sel } || state.nodes.any { it.id == sel })) {
        return sel
    }
    return group.items.firstOrNull() ?: "direct"
}

@Composable
private fun GroupCard(
    labels: Map<String, String>,
    group: ProxyGroup,
    expanded: Boolean,
    selected: String,
    onToggleExpand: () -> Unit,
    onSelectItem: (String, String) -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalQyColors.current
    val typeLabel = Defaults.groupTypeLabels[group.type] ?: group.type
    val typeShort = typeLabel.substringBefore(" ·")
    val selectedLabel = remember(labels, selected) { labels[selected] ?: selected.ifBlank { "-" } }
    // 配置文本只在展开且策略组内容变化时生成，折叠状态切换开关不会重复拼接
    val configText = remember(group, labels, expanded) {
        if (expanded) YamlExporter.buildGroupConfigText(group, labels) else ""
    }

    GlassGroup(modifier = Modifier.padding(bottom = 12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleExpand() }
                .padding(horizontal = 15.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = group.name,
                        color = c.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    ModePill(text = typeShort, isRoot = group.type == "fallback")
                }
                Spacer(Modifier.height(3.dp))
                // 只展示当前生效的节点 / 子策略组：去掉冗长的类型说明，保证节点名不被截断
                Text(
                    text = "当前：$selectedLabel",
                    color = c.text2,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (expanded) "⌃" else "⌄",
                color = c.text3,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (expanded) {
            HorizontalDivider(thickness = 0.5.dp, color = c.line)
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
                Text(text = "选择成员（点一下切换）", color = c.text3, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                group.items.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { memberId ->
                            MemberChip(
                                label = labels[memberId] ?: memberId.ifBlank { "-" },
                                selected = memberId == selected,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectItem(group.id, memberId) },
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }

                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "配置文本（Loon 草案）", color = c.text3, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(
                        text = "删除策略组",
                        color = c.bad,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onDelete() }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Text(
                        text = configText,
                        color = c.text2,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun MemberChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (selected) c.accentSoft else c.surface2)
            .border(0.5.dp, if (selected) c.accent else c.line, shape)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 11.dp),
    ) {
        Text(
            text = label,
            color = if (selected) c.accent else c.text,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AddGroupDialog(onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    val c = LocalQyColors.current
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("select") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "新建策略组", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                QyField(value = name, onValueChange = { name = it }, label = "策略组名称", placeholder = "如：游戏加速")
                Spacer(Modifier.height(12.dp))
                Text(text = "类型", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GroupTypes.forEach { t ->
                        PillChip(text = t, selected = type == t, onClick = { type = t })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, type) }) {
                Text(text = "创建", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}
