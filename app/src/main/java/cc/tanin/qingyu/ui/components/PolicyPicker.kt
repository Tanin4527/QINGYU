package cc.tanin.qingyu.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.policy.PolicyDisplay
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
 * 统一「可用策略」选择器（Loon 3.5.5 风格，v0.3.0；v0.3.13 顺序/收敛重构）：
 * 分区顺序改为 **策略组 (N) → 节点 (N) → 内置策略**（用户 99% 要选的排最上面）。
 * 内置策略主列表只常显核心项（`DIRECT` / `REJECT` / `REJECT-DROP` / `PASS`），
 * 其余 9 个 `REJECT-*` 兼容变体默认折叠进「更多兼容策略（9）」（标注 mihomo 兼容映射，实际按 REJECT 处理）；
 * 顶部搜索框有关键词时自动展开全部区块并搜到所有内置变体（功能零丢失）。
 * 选中后回调 `(action, target)`：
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
    var query by remember { mutableStateOf("") }
    // UI-100：内置策略可能 builtin=false 但 source="builtin"，两者都过滤，节点计数只显示真实节点。
    val nodes = remember(state.nodes) { state.nodes.filter { !it.builtin && it.source != "builtin" } }
    val groups = remember(state.groups) { state.groups }
    // POL-69：默认展开「当前选中项所在区块」，否则当前策略藏在折叠区里看不到选中标记；
    // 当前项是 REJECT-* 兼容变体时同时展开「更多兼容策略」。
    val initialSection = remember(currentAction, currentTarget, groups, nodes) {
        when {
            currentAction == "proxy" && groups.any { it.id == currentTarget } -> "groups"
            currentAction == "proxy" && nodes.any { it.id == currentTarget } -> "nodes"
            else -> "builtin"
        }
    }
    var expanded by remember(initialSection) { mutableStateOf(setOf(initialSection)) }
    var showMoreBuiltin by remember(currentTarget) {
        mutableStateOf(
            currentTarget.trim().uppercase().let { cur ->
                Defaults.builtinPolicies.any { (name, _) ->
                    name == cur && !PolicyDisplay.isCoreBuiltinPolicy(name)
                }
            },
        )
    }
    val curUpper = currentTarget.trim().uppercase()
    val q = query.trim().lowercase()
    val searching = q.isNotEmpty()
    val coreBuiltins = remember { Defaults.builtinPolicies.filter { PolicyDisplay.isCoreBuiltinPolicy(it.first) } }
    val extraBuiltins = remember { Defaults.builtinPolicies.filterNot { PolicyDisplay.isCoreBuiltinPolicy(it.first) } }
    val filteredGroups = remember(groups, q) {
        if (!searching) groups
        else groups.filter { g ->
            g.name.lowercase().contains(q) ||
                (Defaults.groupTypeLabels[g.type] ?: g.type).lowercase().contains(q)
        }
    }
    val filteredNodes = remember(nodes, q) {
        if (!searching) nodes
        else nodes.filter { n ->
            n.name.lowercase().contains(q) || n.proto.lowercase().contains(q) || n.host.lowercase().contains(q)
        }
    }
    val matchedBuiltins = remember(q) {
        if (!searching) Defaults.builtinPolicies
        else Defaults.builtinPolicies.filter { (name, desc) ->
            name.lowercase().contains(q) || desc.lowercase().contains(q)
        }
    }

    fun toggle(section: String) {
        expanded = if (section in expanded) expanded - section else expanded + section
    }

    Dialog(
        onDismissRequest = onDismiss,
        // UI-100：decorFitsSystemWindows=false 让 Dialog 收到 IME insets，imePadding 才能避让键盘。
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Transparent)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = 16.dp),
        ) {
            QyTopBar(title = title, onBack = onDismiss)
            // UI-100：放大镜图标 + 占位文字用 text2（深色下比 text3 对比度更高，看得清）。
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(text = "搜索可用策略", fontSize = 12.sp) },
                placeholder = { Text(text = "搜索策略组 / 节点 / 内置策略", color = c.text2, fontSize = 13.sp) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索",
                        tint = c.text2,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        Text(
                            text = "✕",
                            color = c.text2,
                            fontSize = 14.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { query = "" }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                } else null,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                singleLine = true,
                textStyle = TextStyle(fontSize = 14.sp, color = c.text),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = c.text,
                    unfocusedTextColor = c.text,
                    focusedPlaceholderColor = c.text2,
                    unfocusedPlaceholderColor = c.text2,
                    focusedBorderColor = c.accent,
                    unfocusedBorderColor = c.lineStrong,
                    focusedLabelColor = c.accent,
                    unfocusedLabelColor = c.text2,
                    cursorColor = c.accent,
                    focusedContainerColor = c.surface2,
                    unfocusedContainerColor = c.surface2,
                ),
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (searching && filteredGroups.isEmpty() && filteredNodes.isEmpty() && matchedBuiltins.isEmpty()) {
                    item(key = "search_empty") {
                        GlassGroup { EmptyState("没有匹配「$query」的策略组 / 节点 / 内置策略") }
                    }
                }
                // ============================================================ 1. 策略组（最常用，排最上面）
                if (!searching || filteredGroups.isNotEmpty()) {
                    item(key = "sec_groups") {
                        GlassGroup {
                            PickerSectionHeader(
                                title = "策略组 (${filteredGroups.size})",
                                expanded = searching || "groups" in expanded,
                                note = "",
                                onClick = { if (!searching) toggle("groups") },
                            )
                            AnimatedVisibility(
                                visible = searching || "groups" in expanded,
                                enter = expandVertically(animationSpec = tween(280)) + fadeIn(animationSpec = tween(280)),
                                exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(180)),
                            ) {
                              Column {
                                if (filteredGroups.isEmpty()) {
                                    EmptyState("暂无策略组")
                                } else {
                                    filteredGroups.forEachIndexed { idx, g ->
                                        PolicyOptionRow(
                                            title = g.name,
                                            sub = "${Defaults.groupTypeLabels[g.type] ?: g.type} · ${g.items.size} 个成员",
                                            selected = currentAction == "proxy" && currentTarget == g.id,
                                            showDivider = idx < filteredGroups.lastIndex,
                                            onClick = { onPick("proxy", g.id) },
                                        )
                                    }
                                }
                              }
                            }
                        }
                    }
                }
                // ============================================================ 2. 节点
                if (!searching || filteredNodes.isNotEmpty()) {
                    item(key = "sec_nodes") {
                        GlassGroup {
                            PickerSectionHeader(
                                title = "节点 (${filteredNodes.size})",
                                expanded = searching || "nodes" in expanded,
                                note = "",
                                onClick = { if (!searching) toggle("nodes") },
                            )
                            AnimatedVisibility(
                                visible = searching || "nodes" in expanded,
                                enter = expandVertically(animationSpec = tween(280)) + fadeIn(animationSpec = tween(280)),
                                exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(180)),
                            ) {
                              Column {
                                if (filteredNodes.isEmpty()) {
                                    EmptyState("暂无节点，可在节点页导入订阅 / URI")
                                } else {
                                    filteredNodes.forEachIndexed { idx, n ->
                                        PolicyOptionRow(
                                            title = n.name,
                                            sub = "${n.proto} · ${n.host}",
                                            selected = currentAction == "proxy" && currentTarget == n.id,
                                            showDivider = idx < filteredNodes.lastIndex,
                                            onClick = { onPick("proxy", n.id) },
                                        )
                                    }
                                }
                              }
                            }
                        }
                    }
                }
                // ============================================================ 3. 内置策略（核心常显 + 兼容变体折叠）
                if (!searching || matchedBuiltins.isNotEmpty()) {
                    item(key = "sec_builtin") {
                        GlassGroup {
                            PickerSectionHeader(
                                title = "内置策略 (${if (searching) matchedBuiltins.size else Defaults.builtinPolicies.size})",
                                expanded = searching || "builtin" in expanded,
                                note = "REJECT 类型的策略只有在 HTTP 或者解密后的 HTTPS 中有效，其他情况下除了 REJECT-DROP 之外直接断开连接",
                                onClick = { if (!searching) toggle("builtin") },
                            )
                            AnimatedVisibility(
                                visible = searching || "builtin" in expanded,
                                enter = expandVertically(animationSpec = tween(280)) + fadeIn(animationSpec = tween(280)),
                                exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(180)),
                            ) {
                              Column {
                            if (searching) {
                                // 搜索时直接平铺全部命中变体（含 REJECT-* 兼容变体），功能零丢失
                                matchedBuiltins.forEachIndexed { idx, (name, desc) ->
                                    BuiltinPolicyRow(
                                        name = name,
                                        desc = desc,
                                        currentAction = currentAction,
                                        curUpper = curUpper,
                                        showDivider = idx < matchedBuiltins.lastIndex,
                                        onPick = onPick,
                                    )
                                }
                            } else if ("builtin" in expanded) {
                                coreBuiltins.forEachIndexed { idx, (name, desc) ->
                                    BuiltinPolicyRow(
                                        name = name,
                                        desc = desc,
                                        currentAction = currentAction,
                                        curUpper = curUpper,
                                        showDivider = true,
                                        onPick = onPick,
                                    )
                                }
                                MoreBuiltinHeader(
                                    count = extraBuiltins.size,
                                    expanded = showMoreBuiltin,
                                    onClick = { showMoreBuiltin = !showMoreBuiltin },
                                )
                                AnimatedVisibility(
                                    visible = showMoreBuiltin,
                                    enter = expandVertically(animationSpec = tween(280)) + fadeIn(animationSpec = tween(280)),
                                    exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(180)),
                                ) {
                                  Column {
                                    extraBuiltins.forEachIndexed { idx, (name, desc) ->
                                        BuiltinPolicyRow(
                                            name = name,
                                            desc = if (idx == 0) "${PolicyDisplay.COMPAT_BUILTIN_NOTE} · $desc" else desc,
                                            currentAction = currentAction,
                                            curUpper = curUpper,
                                            showDivider = idx < extraBuiltins.lastIndex,
                                            onPick = onPick,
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
            }
        }
    }
}

/** v0.3.13：内置策略行（核心项与兼容变体共用；选中判定与旧版一致）。 */
@Composable
private fun BuiltinPolicyRow(
    name: String,
    desc: String,
    currentAction: String,
    curUpper: String,
    showDivider: Boolean,
    onPick: (action: String, target: String) -> Unit,
) {
    val selected = (name == "DIRECT" && currentAction == "direct") ||
        (name != "DIRECT" && (currentAction == "reject" || currentAction == "proxy") &&
            curUpper == name && name.startsWith("REJECT"))
    PolicyOptionRow(
        title = name,
        sub = desc,
        selected = selected,
        showDivider = showDivider,
        accentTitle = true,
        onClick = {
            if (name == "DIRECT") onPick("direct", "direct") else onPick("reject", name)
        },
    )
}

/** v0.3.13：折叠的「更多兼容策略（N）」子项头（默认收起，不把常用项挤下去）。 */
@Composable
private fun MoreBuiltinHeader(
    count: Int,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    // UI-100：统一 KeyboardArrowDown 0°→180° 旋转（与 Dashboard/Settings 折叠箭头一致）。
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "moreBuiltinChevron",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 15.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "更多兼容策略（$count）",
                color = c.text2,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = if (expanded) c.accent else c.text3,
                modifier = Modifier.size(22.dp).rotate(rotation),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = tween(280)) + fadeIn(animationSpec = tween(280)),
            exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(180)),
        ) {
            Column {
                Spacer(Modifier.height(3.dp))
                Text(text = PolicyDisplay.COMPAT_BUILTIN_NOTE, color = c.text3, fontSize = 11.5.sp, lineHeight = 15.sp)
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
    // UI-100：统一 KeyboardArrowDown 0°→180° 旋转（与 Dashboard/Settings 折叠箭头一致）。
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "pickerSectionChevron",
    )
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
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = if (expanded) c.accent else c.text3,
                modifier = Modifier.size(24.dp).rotate(rotation),
            )
        }
        AnimatedVisibility(
            visible = note.isNotBlank() && expanded,
            enter = expandVertically(animationSpec = tween(280)) + fadeIn(animationSpec = tween(280)),
            exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(180)),
        ) {
            Column {
                Spacer(Modifier.height(4.dp))
                Text(text = note, color = c.text3, fontSize = 11.5.sp, lineHeight = 16.sp)
            }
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
    // POL-69：副标题与标题重复时不显示，避免标题/副标题同文案叠两行。
    val showSub = sub.isNotBlank() && !sub.trim().equals(title.trim(), ignoreCase = true)
    Column(modifier = Modifier.fillMaxWidth().clickable { onClick() }) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // POL-69：当前选中项整行高亮（此前只有标题变色，扫视时不易定位）。
                .background(if (selected) c.accentSoft else Color.Transparent)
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
                if (showSub) {
                    Spacer(Modifier.height(2.dp))
                    Text(text = sub, color = c.text2, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                // POL-69：「当前」徽标 + 勾选图标双标记，明确这是正在生效的策略。
                Box(
                    modifier = Modifier
                        .clip(CapsuleShape)
                        .background(c.accent)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "当前", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(6.dp))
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

/** 构建成员候选列表：策略组 / 节点 / 内置策略（排除自身；v0.3.13 常用策略组、节点排最上面）。 */
fun buildMemberOptions(state: AppState, excludeGroupId: String?): List<PolicyMemberOption> {
    val out = ArrayList<PolicyMemberOption>()
    state.groups.filter { it.id != excludeGroupId }.forEach { g ->
        out.add(PolicyMemberOption(g.id, g.name, Defaults.groupTypeLabels[g.type] ?: g.type, "策略组"))
    }
    state.nodes.filter { !it.builtin && it.source != "builtin" }.forEach { n ->
        out.add(PolicyMemberOption(n.id, n.name, "${n.proto} · ${n.host}", "节点"))
    }
    state.nodes.filter { it.builtin || it.source == "builtin" }.forEach { n ->
        val compat = n.policy.isNotBlank() && n.policy.startsWith("REJECT") && !PolicyDisplay.isCoreBuiltinPolicy(n.policy)
        out.add(
            PolicyMemberOption(
                n.id,
                n.name,
                if (compat) PolicyDisplay.COMPAT_BUILTIN_NOTE else n.policy.ifBlank { n.host },
                "内置策略",
            )
        )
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
                        if (opt.sub.isNotBlank() && !opt.sub.trim().equals(opt.title.trim(), ignoreCase = true)) {
                            Text(text = opt.sub, color = c.text3, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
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
