package cc.tanin.qingyu.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.ui.theme.LocalQyColors

private val CapsuleShape = RoundedCornerShape(999.dp)

/**
 * 策略胶囊（v0.3.0 Loon 风格）：DIRECT → 绿；REJECT* → 红；其余代理 / 策略组 → 蓝；停用时灰化。
 */
@Composable
fun PolicyCapsule(
    text: String,
    action: String = "",
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val c = LocalQyColors.current
    val upper = text.trim().uppercase()
    val (fg, bg) = when {
        !enabled -> c.text3 to c.surface3
        action == "reject" || upper == "REJECT" || upper.startsWith("REJECT-") -> c.bad to c.badSoft
        action == "direct" || upper == "DIRECT" -> c.ok to c.okSoft
        else -> c.accent to c.accentSoft
    }
    Box(
        modifier = modifier
            .clip(CapsuleShape)
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 统一「可用策略」选择器（Loon 3.5.5 风格，v0.3.0）：
 * 按 内置 (12) / 节点 / 策略组 分组，内置 12 项带说明文字；选中后回调 `(action, target)`：
 * - DIRECT → `("direct", "direct")`；REJECT* → `("reject", 策略名)`；节点 / 策略组 → `("proxy", id)`。
 */
@Composable
fun AvailablePoliciesSheet(
    state: AppState,
    title: String = "可用策略",
    currentAction: String = "",
    currentTarget: String = "",
    onDismiss: () -> Unit,
    onPick: (action: String, target: String) -> Unit,
) {
    val c = LocalQyColors.current
    var expanded by remember { mutableStateOf(setOf("builtin")) }
    val nodes = remember(state.nodes) { state.nodes.filter { !it.builtin } }
    val groups = remember(state.groups) { state.groups }
    val curUpper = currentTarget.trim().uppercase()

    fun toggle(section: String) {
        expanded = if (section in expanded) expanded - section else expanded + section
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.bg)
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = 16.dp),
        ) {
            QyTopBar(title = title, onBack = onDismiss)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "sec_builtin") {
                    GlassGroup {
                        PickerSectionHeader(
                            title = "内置 (${Defaults.builtinPolicies.size})",
                            expanded = "builtin" in expanded,
                            note = "REJECT 类型的策略只有在 HTTP 或者解密后的 HTTPS 中有效，其他情况下除了 REJECT-DROP 之外直接断开连接",
                            onClick = { toggle("builtin") },
                        )
                        if ("builtin" in expanded) {
                            Defaults.builtinPolicies.forEachIndexed { idx, (name, desc) ->
                                val selected = (name == "DIRECT" && currentAction == "direct") ||
                                    (name != "DIRECT" && (currentAction == "reject" || currentAction == "proxy") &&
                                        curUpper == name && name.startsWith("REJECT"))
                                PolicyOptionRow(
                                    title = name,
                                    sub = desc,
                                    selected = selected,
                                    showDivider = idx < Defaults.builtinPolicies.lastIndex,
                                    accentTitle = true,
                                    onClick = {
                                        if (name == "DIRECT") onPick("direct", "direct") else onPick("reject", name)
                                    },
                                )
                            }
                        }
                    }
                }
                item(key = "sec_nodes") {
                    GlassGroup {
                        PickerSectionHeader(
                            title = "节点 (${nodes.size})",
                            expanded = "nodes" in expanded,
                            note = "",
                            onClick = { toggle("nodes") },
                        )
                        if ("nodes" in expanded) {
                            if (nodes.isEmpty()) {
                                EmptyState("暂无节点，可在节点页导入订阅 / URI")
                            } else {
                                nodes.forEachIndexed { idx, n ->
                                    PolicyOptionRow(
                                        title = n.name,
                                        sub = "${n.proto} · ${n.host}",
                                        selected = currentAction == "proxy" && currentTarget == n.id,
                                        showDivider = idx < nodes.lastIndex,
                                        onClick = { onPick("proxy", n.id) },
                                    )
                                }
                            }
                        }
                    }
                }
                item(key = "sec_groups") {
                    GlassGroup {
                        PickerSectionHeader(
                            title = "策略组 (${groups.size})",
                            expanded = "groups" in expanded,
                            note = "",
                            onClick = { toggle("groups") },
                        )
                        if ("groups" in expanded) {
                            if (groups.isEmpty()) {
                                EmptyState("暂无策略组")
                            } else {
                                groups.forEachIndexed { idx, g ->
                                    PolicyOptionRow(
                                        title = g.name,
                                        sub = "${Defaults.groupTypeLabels[g.type] ?: g.type} · ${g.items.size} 个成员",
                                        selected = currentAction == "proxy" && currentTarget == g.id,
                                        showDivider = idx < groups.lastIndex,
                                        onClick = { onPick("proxy", g.id) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerSectionHeader(
    title: String,
    expanded: Boolean,
    note: String,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 15.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                color = c.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(text = if (expanded) "⌃" else "⌄", color = c.text3, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        if (note.isNotBlank() && expanded) {
            Spacer(Modifier.height(4.dp))
            Text(text = note, color = c.text3, fontSize = 11.5.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun PolicyOptionRow(
    title: String,
    sub: String,
    selected: Boolean,
    showDivider: Boolean,
    accentTitle: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth().clickable { onClick() }) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = when {
                        selected -> c.accent
                        accentTitle -> c.text
                        else -> c.text
                    },
                    fontSize = 14.sp,
                    fontWeight = if (selected || accentTitle) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (sub.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(text = sub, color = c.text2, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CapsuleShape)
                        .background(c.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "✓", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .padding(start = 15.dp)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(c.line),
            )
        }
    }
}

/** 策略组成员候选项（策略组编辑页的成员选择器用）。 */
data class PolicyMemberOption(
    val id: String,
    val title: String,
    val sub: String,
    val group: String,
)

/** 构建成员候选列表：内置策略 / 节点 / 策略组（排除自身）。 */
fun buildMemberOptions(state: AppState, excludeGroupId: String?): List<PolicyMemberOption> {
    val out = ArrayList<PolicyMemberOption>()
    state.nodes.filter { it.builtin }.forEach { n ->
        out.add(PolicyMemberOption(n.id, n.name, n.policy.ifBlank { n.host }, "内置策略"))
    }
    state.nodes.filter { !it.builtin }.forEach { n ->
        out.add(PolicyMemberOption(n.id, n.name, "${n.proto} · ${n.host}", "节点"))
    }
    state.groups.filter { it.id != excludeGroupId }.forEach { g ->
        out.add(PolicyMemberOption(g.id, g.name, Defaults.groupTypeLabels[g.type] ?: g.type, "策略组"))
    }
    return out
}

/** 策略组成员多选列表（分组标题 + 勾选行）。 */
@Composable
fun PolicyMemberPicker(
    options: List<PolicyMemberOption>,
    selected: List<String>,
    onToggle: (String) -> Unit,
) {
    val c = LocalQyColors.current
    val selectedSet = remember(selected) { selected.toSet() }
    Column(modifier = Modifier.fillMaxWidth()) {
        options.groupBy { it.group }.forEach { (groupName, list) ->
            Text(
                text = "${groupName} (${list.size})",
                color = c.text3,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
            list.forEach { opt ->
                val on = opt.id in selectedSet
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (on) c.accentSoft else Color.Transparent)
                        .clickable { onToggle(opt.id) }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = opt.title,
                            color = if (on) c.accent else c.text,
                            fontSize = 13.5.sp,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(text = opt.sub, color = c.text3, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .border(1.dp, if (on) c.accent else c.lineStrong, RoundedCornerShape(6.dp))
                            .background(if (on) c.accent else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (on) Text(text = "✓", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
