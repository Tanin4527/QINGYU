package cc.tanin.qingyu.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.tanin.qingyu.core.loon.RouteTester
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.RuleItem
import cc.tanin.qingyu.core.model.RuleSetItem
import cc.tanin.qingyu.core.model.SubRule
import cc.tanin.qingyu.ui.buildItemLabels
import cc.tanin.qingyu.ui.components.AvailablePoliciesSheet
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.PolicyCapsule
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val RuleSubTabs = listOf("分流规则", "远程规则集")
private val RuleFilterChips = listOf("all" to "全部", "proxy" to "代理", "direct" to "直连", "reject" to "拦截")
private val RuleMatchTypes = listOf(
    "DOMAIN-SUFFIX", "DOMAIN", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD", "IP-CIDR", "IP-CIDR6",
    "GEOIP", "IP-ASN", "SRC-PORT", "DEST-PORT", "PROTOCOL", "PROCESS-NAME", "USER-AGENT",
    "URL-REGEX", "FINAL",
)
private val RuleActions = listOf("proxy" to "代理", "direct" to "直连", "reject" to "拦截")
private val RouteProtoOptions = listOf("auto", "HTTP", "HTTPS", "TCP", "QUIC", "STUN", "UDP")

/**
 * 规则页（v0.3.0 · Loon 3.5.5 极简行风格）：
 * - 每行只有 标题 + 类型/域名摘要 + 彩色策略胶囊（DIRECT 绿 / REJECT* 红 / 代理蓝）；停用行淡化并显示「已停用」；
 * - 短按 → 规则编辑页（类型 / 内容 / 可用策略 / 启用 / 删除）；
 * - 长按 → 玻璃菜单（启用/禁用 · 上移 · 下移 · 编辑 · 删除）；
 * - 顶栏 ⋯ 菜单：排序模式（仅排序时显示 ↑↓ 把手）/ 添加规则 / 添加规则集；
 * - 顶部固定 `Final` 兜底策略卡（点开选择可用策略）。
 */
@Composable
fun RulesScreen(
    state: AppState,
    onAddRule: (String, String, String, String, String) -> Unit,
    onUpdateRule: (RuleItem) -> Unit,
    onToggleRule: (String) -> Unit,
    onDeleteRule: (String) -> Unit,
    onMoveRule: (String, Int) -> Unit,
    onAddRuleSet: (String, String, String, String) -> Unit,
    onToggleRuleSet: (String) -> Unit,
    onDeleteRuleSet: (String) -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    var subTab by remember { mutableStateOf(0) } // 0 rules / 1 sets
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") }
    var showAddRule by remember { mutableStateOf(false) }
    var showAddSet by remember { mutableStateOf(false) }
    var sortMode by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<RuleItem?>(null) }
    var pendingDeleteRule by remember { mutableStateOf<RuleItem?>(null) }
    var pendingDeleteSet by remember { mutableStateOf<RuleSetItem?>(null) }
    var pickerForFinal by remember { mutableStateOf(false) }
    var showTester by remember { mutableStateOf(false) }
    var setMenuFor by remember { mutableStateOf<RuleSetItem?>(null) }

    // id → 名称查表，避免每行 RuleRow 重组时都遍历 nodes/groups
    val labels = remember(state.nodes, state.groups) { buildItemLabels(state) }
    // RULES-142：远程规则集只显示真实数据（档案 rule-providers / 内核同步 / 用户手动添加）；
    // 历史 example.com 演示条目即使残留在持久化状态里也不显示，计数与列表同源于此。
    val visibleRuleSets = remember(state.ruleSets) {
        state.ruleSets.filterNot {
            it.id in setOf("rs_ai", "rs_cn", "rs_ad") &&
                it.url.contains("example.com", ignoreCase = true)
        }
    }
    val q = remember(search) { search.trim().lowercase() }
    val visibleRules = remember(state.rules, filter, q) {
        state.rules.filter { r ->
            val actionOk = when (filter) {
                "proxy" -> r.action == "proxy"
                "direct" -> r.action == "direct"
                "reject" -> r.action == "reject"
                else -> true
            }
            val searchOk = q.isEmpty() ||
                r.name.lowercase().contains(q) ||
                r.pattern.lowercase().contains(q) ||
                r.matchType.lowercase().contains(q) ||
                r.target.lowercase().contains(q)
            actionOk && searchOk
        }
    }
    val finalRule = remember(state.rules) { state.rules.firstOrNull { it.on && it.matchType == "FINAL" } }

    // UI-101：imePadding 让列表随键盘收缩，底部「路由命中测试」不再被键盘盖死；
    // 底部留足安全间距，获焦时再由 RouteTesterBox 主动滚至可见。
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 48.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            QyTopBar(
                title = "规则",
                onBack = onBack,
                actions = {
                    TopActionButton(
                        text = if (subTab == 0) "+ 规则" else "+ 规则集",
                        onClick = { if (subTab == 0) showAddRule = true else showAddSet = true },
                        primary = true,
                    )
                    Spacer(Modifier.width(8.dp))
                    Box {
                        TopActionButton(text = "⋯", onClick = { menuOpen = true })
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            containerColor = c.surface,
                        ) {
                            DropdownMenuItem(
                                text = { Text(text = if (sortMode) "排序模式 · 开（显示 ↑↓）" else "排序模式", color = c.text, fontSize = 14.sp) },
                                onClick = {
                                    sortMode = !sortMode
                                    menuOpen = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(text = "添加规则", color = c.text, fontSize = 14.sp) },
                                onClick = {
                                    subTab = 0
                                    menuOpen = false
                                    showAddRule = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(text = "添加规则集", color = c.text, fontSize = 14.sp) },
                                onClick = {
                                    subTab = 1
                                    menuOpen = false
                                    showAddSet = true
                                },
                            )
                        }
                    }
                },
            )
        }
        item(key = "subtabs", contentType = "header") {
            Column {
                SegmentedToggle(
                    options = RuleSubTabs,
                    selectedIndex = subTab,
                    onSelect = { subTab = it },
                )
                Spacer(Modifier.height(12.dp))
            }
        }

        if (subTab == 0) {
            // ------------------------------------------------ 固定 Final 兜底策略卡（Loon 风格）
            item(key = "final_card", contentType = "header") {
                Column {
                    val finalLabel = if (finalRule != null) {
                        when (finalRule.action) {
                            "reject" -> finalRule.target.ifBlank { "REJECT" }
                            "direct" -> "DIRECT"
                            else -> labels[finalRule.target] ?: finalRule.target.ifBlank { "-" }
                        }
                    } else {
                        (state.groups.firstOrNull()?.name ?: "DIRECT")
                    }
                    val finalAction = finalRule?.action ?: "proxy"
                    GlassGroup(modifier = Modifier.padding(bottom = 6.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { pickerForFinal = true }
                                .padding(horizontal = 15.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "Final", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(2.dp))
                                Text(text = "兜底后备策略", color = c.text2, fontSize = 12.5.sp)
                            }
                            PolicyCapsule(text = finalLabel, action = finalAction)
                            Spacer(Modifier.width(6.dp))
                            Text(text = "›", color = c.text3, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    InfoNote("兜底规则会在所有其他规则未匹配时进行匹配。点上方 Final 卡可切换可用策略。")
                }
            }

            item(key = "search", contentType = "header") {
                Column {
                    // UI-101：搜索框补放大镜；标签/占位/图标改用 text2（原 text3 深色下对比不足）。
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        label = { Text(text = "搜索规则名称 / 域名 / 类型", fontSize = 12.sp) },
                        placeholder = { Text(text = "如 openai、DOMAIN-SUFFIX、REJECT", color = c.text2, fontSize = 13.sp) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "搜索",
                                tint = c.text2,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 14.sp, color = c.text),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = c.accent,
                            unfocusedBorderColor = c.lineStrong,
                            focusedLabelColor = c.accent,
                            unfocusedLabelColor = c.text2,
                            cursorColor = c.accent,
                            focusedContainerColor = c.surface2,
                            unfocusedContainerColor = c.surface2,
                            focusedLeadingIconColor = c.accent,
                            unfocusedLeadingIconColor = c.text2,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }

            item(key = "filter_chips", contentType = "header") {
                Column {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RuleFilterChips.forEach { (key, label) ->
                            PillChip(text = label, selected = filter == key, onClick = {
                                haptics.tick()
                                filter = key
                            })
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }

            if (visibleRules.isEmpty()) {
                item(key = "rules_empty", contentType = "header") {
                    GlassGroup {
                        EmptyState(if (search.isNotBlank()) "没有匹配的规则" else "暂无规则，点右上角「+ 规则」添加")
                    }
                }
            } else {
                itemsIndexed(
                    items = visibleRules,
                    key = { _, rule -> "rule_${rule.id}" },
                    contentType = { _, _ -> "rule" },
                ) { index, rule ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index, visibleRules.size, c),
                    ) {
                        RuleRow(
                            labels = labels,
                            rule = rule,
                            sortMode = sortMode,
                            canMoveUp = visibleRules.firstOrNull()?.id != rule.id,
                            canMoveDown = visibleRules.lastOrNull()?.id != rule.id,
                            onClick = { editingRule = rule },
                            onToggle = { onToggleRule(rule.id) },
                            onEdit = { editingRule = rule },
                            onDelete = { pendingDeleteRule = rule },
                            onMoveUp = { onMoveRule(rule.id, -1) },
                            onMoveDown = { onMoveRule(rule.id, 1) },
                        )
                    }
                }
            }

            item(key = "route_tester", contentType = "footer") {
                Column {
                    Spacer(Modifier.height(10.dp))
                    GlassGroup {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showTester = !showTester },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "路由命中测试",
                                    color = c.text,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(text = if (showTester) "收起" else "展开", color = c.text2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                AccordionChevron(expanded = showTester)
                            }
                            AnimatedVisibility(
                                visible = showTester,
                                enter = expandVertically(),
                                exit = shrinkVertically(),
                            ) {
                                Column {
                                    Spacer(Modifier.height(8.dp))
                                    RouteTesterBox(state = state)
                                }
                            }
                        }
                    }
                    InfoNote("规则来源优先级：本地规则 > 插件规则 > 订阅规则；全部未命中时走 FINAL 兜底策略。短按规则可编辑，长按弹出 启用/禁用 · 上移 · 下移 · 编辑 · 删除。")
                }
            }
        } else {
            // ------------------------------------------------ 远程规则集
            item(key = "sets_header", contentType = "header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = "${visibleRuleSets.size} 个规则集", color = c.text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TopActionButton(text = "全部更新", onClick = { /* 由订阅更新入口处理网络刷新 */ })
                }
            }
            if (visibleRuleSets.isEmpty()) {
                item(key = "sets_empty", contentType = "header") {
                    GlassGroup { EmptyState("暂无远程规则集：当前配置未声明 rule-providers，点右上角「+ 规则集」可手动添加") }
                }
            } else {
                itemsIndexed(
                    items = visibleRuleSets,
                    key = { _, set -> "set_${set.id}" },
                    contentType = { _, _ -> "ruleset" },
                ) { index, set ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index, visibleRuleSets.size, c),
                    ) {
                        RuleSetRow(
                            labels = labels,
                            set = set,
                            onClick = { setMenuFor = set },
                            onLongClick = { setMenuFor = set },
                        )
                    }
                }
            }
            item(key = "sets_note", contentType = "footer") {
                Column {
                    Spacer(Modifier.height(8.dp))
                    InfoNote("远程规则集来自当前配置档案的 rule-providers（名称 / 类型以档案为准，条目数与更新时间由内核同步）；无真实数据时显示空状态，不回落演示数据。点规则集可启用 / 禁用 / 删除。")
                }
            }
        }
    }

    if (showAddRule) {
        RuleEditorDialog(
            state = state,
            labels = labels,
            initial = RuleItem(
                id = "",
                matchType = "DOMAIN-SUFFIX",
                name = "",
                action = "proxy",
                target = state.groups.firstOrNull()?.id ?: "direct",
                on = true,
            ),
            isNew = true,
            onDismiss = { showAddRule = false },
            onSave = { draft ->
                onAddRule(draft.name, draft.matchType, draft.pattern, draft.action, draft.target)
                showAddRule = false
            },
            onDelete = null,
        )
    }

    editingRule?.let { rule ->
        RuleEditorDialog(
            state = state,
            labels = labels,
            initial = rule,
            isNew = false,
            onDismiss = { editingRule = null },
            onSave = { draft ->
                onUpdateRule(draft)
                editingRule = null
            },
            onDelete = {
                editingRule = null
                pendingDeleteRule = rule
            },
        )
    }

    if (pickerForFinal) {
        AvailablePoliciesSheet(
            state = state,
            title = "Final · 可用策略",
            currentAction = finalRule?.action ?: "proxy",
            currentTarget = finalRule?.target ?: (state.groups.firstOrNull()?.id ?: ""),
            onDismiss = { pickerForFinal = false },
            onPick = { action, target ->
                if (finalRule != null) {
                    onUpdateRule(finalRule.copy(action = action, target = target))
                } else {
                    onAddRule("Final 兜底", "FINAL", "", action, target)
                }
                pickerForFinal = false
            },
        )
    }

    if (showAddSet) {
        AddRuleSetDialog(
            state = state,
            onDismiss = { showAddSet = false },
            onConfirm = { name, url, action, target ->
                onAddRuleSet(name, url, action, target)
                showAddSet = false
            },
        )
    }

    setMenuFor?.let { set ->
        val c2 = LocalQyColors.current
        AlertDialog(
            onDismissRequest = { setMenuFor = null },
            containerColor = c2.surface,
            titleContentColor = c2.text,
            title = { Text(text = set.name, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    MenuActionRow(if (set.on) "禁用" else "启用") {
                        onToggleRuleSet(set.id)
                        setMenuFor = null
                    }
                    MenuActionRow("删除", danger = true) {
                        setMenuFor = null
                        pendingDeleteSet = set
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { setMenuFor = null }) {
                    Text(text = "取消", color = c2.text2, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }

    pendingDeleteRule?.let { rule ->
        ConfirmDialog(
            title = "删除规则",
            message = "确定删除「${rule.name.ifBlank { rule.matchType }}」？",
            onConfirm = {
                haptics.warn()
                onDeleteRule(rule.id)
            },
            onDismiss = { pendingDeleteRule = null },
        )
    }

    pendingDeleteSet?.let { set ->
        ConfirmDialog(
            title = "删除规则集",
            message = "确定删除「${set.name}」？",
            onConfirm = {
                haptics.warn()
                onDeleteRuleSet(set.id)
            },
            onDismiss = { pendingDeleteSet = null },
        )
    }
}

@Composable
private fun MenuActionRow(text: String, danger: Boolean = false, onClick: () -> Unit) {
    val c = LocalQyColors.current
    Text(
        text = text,
        color = if (danger) c.bad else c.text,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(vertical = 11.dp, horizontal = 6.dp),
    )
}

/**
 * UI-101 统一折叠箭头：KeyboardArrowDown + 0°→180° 旋转，
 * 与 Dashboard / Settings / Policies 的折叠规范一致，不再用蓝字 ⌄/▾。
 */
@Composable
private fun AccordionChevron(expanded: Boolean) {
    val c = LocalQyColors.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "rulesAccordionChevron",
    )
    Icon(
        imageVector = Icons.Rounded.KeyboardArrowDown,
        contentDescription = if (expanded) "收起" else "展开",
        tint = if (expanded) c.accent else c.text2,
        modifier = Modifier
            .size(22.dp)
            .rotate(rotation),
    )
}

/** UI-101：子条件类型 → 中文友好名，摘要里不再裸露 (TYPE,pattern) 括号表达式。 */
private fun subRuleTypeLabel(type: String): String = when (type.uppercase()) {
    "DOMAIN" -> "域名"
    "DOMAIN-SUFFIX" -> "域名后缀"
    "DOMAIN-KEYWORD" -> "域名关键词"
    "DOMAIN-WILDCARD" -> "域名通配"
    "IP-CIDR", "IP-CIDR6" -> "IP 段"
    "GEOIP" -> "地区"
    "IP-ASN" -> "ASN"
    "SRC-PORT" -> "来源端口"
    "DEST-PORT", "DST-PORT" -> "目标端口"
    "PROTOCOL" -> "协议"
    "PROCESS-NAME" -> "应用"
    "USER-AGENT" -> "UA"
    "URL-REGEX" -> "URL 正则"
    "RULE-SET" -> "规则集"
    "NETWORK" -> "网络"
    "IN-TYPE" -> "入站类型"
    "IN-NAME" -> "入站名称"
    "IN-USER" -> "入站用户"
    "PROCESS-PATH" -> "应用路径"
    "DSCP" -> "DSCP"
    "UID" -> "UID"
    else -> type
}

/**
 * UI-106：拆出逻辑规则 pattern 顶层的每个括号子条件。
 * 例：((NETWORK,UDP),(DST-PORT,3478)) → ["NETWORK,UDP", "DST-PORT,3478"]；
 * 嵌套逻辑 (OR,((DST-PORT,80),(DST-PORT,443))) 整体保留为一个子条件，
 * 由 [logicPatternParts] 递归渲染。括号不配平 / 无括号子条件时返回空表。
 */
private fun splitLogicSubConditions(pattern: String): List<String> {
    val text = pattern.trim()
    // 去掉最外层一对包裹全部子条件的括号：((A),(B)) → (A),(B)
    val inner = if (text.length >= 2 && text.first() == '(' && text.last() == ')') {
        var depth = 0
        var wrapsAll = true
        for ((index, ch) in text.withIndex()) {
            if (ch == '(') depth++
            if (ch == ')') depth--
            if (depth == 0 && index != text.lastIndex) {
                wrapsAll = false
                break
            }
            if (depth < 0) {
                wrapsAll = false
                break
            }
        }
        if (wrapsAll && depth == 0) text.substring(1, text.lastIndex).trim() else text
    } else {
        text
    }
    // 单个子条件无括号包裹（如 NOT 的 (DOMAIN-SUFFIX,cn) 去外层后）直接成一条。
    if (!inner.contains('(')) {
        return if (inner.contains(',')) listOf(inner) else emptyList()
    }
    val parts = mutableListOf<String>()
    var depth = 0
    var start = -1
    for ((index, ch) in inner.withIndex()) {
        when (ch) {
            '(' -> {
                if (depth == 0) start = index
                depth++
            }
            ')' -> {
                depth--
                if (depth < 0) return emptyList()
                if (depth == 0 && start >= 0) {
                    parts += inner.substring(start + 1, index).trim()
                    start = -1
                }
            }
        }
    }
    return if (depth == 0) parts.filter { it.isNotBlank() } else emptyList()
}

/** UI-106：单个子条件（TYPE,payload）→ 友好文案，如 NETWORK,UDP →「网络 UDP」。 */
private fun subConditionLabel(condition: String): String {
    val type = condition.substringBefore(',').trim().uppercase()
    // payload 本身可含逗号（如 DST-PORT,80,443）；尾参 no-resolve 不进摘要。
    val payload = condition.substringAfter(',', "")
        .removeSuffix(",no-resolve")
        .trim()
    val label = subRuleTypeLabel(type)
    return if (payload.isBlank()) label else "$label $payload"
}

/**
 * UI-106：把 pattern 里的子条件渲染成文案列表，嵌套 AND/OR/NOT 递归展开。
 * 解析不出任何子条件时返回空表，调用方回退到原始 pattern，绝不误报子条件为空。
 */
private fun logicPatternParts(pattern: String): List<String> =
    splitLogicSubConditions(pattern).map { condition ->
        val head = condition.substringBefore(',').trim().uppercase()
        if (head in Defaults.logicTypes) {
            val nested = condition.substringAfter(',', "").trim()
            val nestedParts = logicPatternParts(nested)
            if (nestedParts.isEmpty()) {
                subConditionLabel(condition)
            } else {
                "（" + joinLogicParts(head, nestedParts) + "）"
            }
        } else {
            subConditionLabel(condition)
        }
    }

/** UI-106：按逻辑类型拼接子条件文案。 */
private fun joinLogicParts(matchType: String, parts: List<String>): String =
    when (matchType.uppercase()) {
        "AND" -> "全部满足：" + parts.joinToString(" 且 ")
        "OR" -> "任一满足：" + parts.joinToString(" 或 ")
        "NOT" -> "不满足：" + parts.joinToString("、")
        else -> parts.joinToString("、")
    }

/**
 * UI-106：把 pattern 里的扁平子条件物化成 [SubRule] 列表（编辑页用）。
 * 含嵌套逻辑时返回空表——扁平 SubRule 表达不了嵌套，宁可不物化也不丢条件。
 */
private fun parseFlatSubRules(pattern: String): List<SubRule> {
    val conditions = splitLogicSubConditions(pattern)
    if (conditions.isEmpty()) return emptyList()
    if (conditions.any { it.substringBefore(',').trim().uppercase() in Defaults.logicTypes }) {
        return emptyList()
    }
    return conditions.map { condition ->
        SubRule(
            type = condition.substringBefore(',').trim().uppercase(),
            pattern = condition.substringAfter(',', "").removeSuffix(",no-resolve").trim(),
        )
    }.filter { it.type.isNotBlank() }
}

/**
 * UI-101 / UI-106：AND / OR / NOT 逻辑规则友好摘要。
 * 例：AND + (DOMAIN-SUFFIX,cn)(DST-PORT,443) →「全部满足：域名后缀 cn 且 目标端口 443」。
 * 导入规则的子条件只存在 pattern 里、subRules 为空（如
 * AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT），此时解析 pattern 展示真实
 * 子条件（网络 UDP 且 目标端口 3478），不再误报子条件为空。
 */
private fun logicRuleSummary(
    matchType: String,
    subRules: List<SubRule>,
    pattern: String = "",
): String {
    val parts = if (subRules.isNotEmpty()) {
        subRules.map { sub ->
            val label = subRuleTypeLabel(sub.type)
            if (sub.pattern.isBlank()) label else "$label ${sub.pattern}"
        }
    } else {
        logicPatternParts(pattern)
    }
    if (parts.isNotEmpty()) return joinLogicParts(matchType, parts)
    // 真的没有任何子条件来源时如实标注未配置，不再误导导入规则。
    return if (pattern.isNotBlank()) "$matchType · $pattern" else "$matchType · 子条件未配置"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RouteTesterBox(state: AppState) {
    val c = LocalQyColors.current
    var input by remember { mutableStateOf("") }
    var proto by remember { mutableStateOf("auto") }
    var app by remember { mutableStateOf("") }
    var ua by remember { mutableStateOf("") }
    var showAdv by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<RouteTester.Outcome?>(null) }
    // UI-106：每次提交测试递增，结果区据此滚入可见范围（结果与上次相同时也触发）。
    var testCount by remember { mutableStateOf(0) }
    // UI-101：获焦后等键盘动画与 imePadding 收缩完成，再把输入行滚至键盘上方可见区。
    val scope = rememberCoroutineScope()
    val inputRequester = remember { BringIntoViewRequester() }
    val appRequester = remember { BringIntoViewRequester() }
    val uaRequester = remember { BringIntoViewRequester() }
    val resultRequester = remember { BringIntoViewRequester() }
    fun scrollIntoView(requester: BringIntoViewRequester) {
        scope.launch {
            delay(300)
            requester.bringIntoView()
        }
    }
    // UI-106：命中测试提交后等结果区完成布局，再把它滚入可见范围，
    // 避免结果被键盘或「更多条件」栏挡在屏幕外，用户以为没反应。
    LaunchedEffect(testCount) {
        if (testCount == 0) return@LaunchedEffect
        delay(120)
        resultRequester.bringIntoView()
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.bringIntoViewRequester(inputRequester),
    ) {
        QyField(
            value = input,
            onValueChange = { input = it },
            label = "域名 / IP / URL / host:port",
            placeholder = "如 openai.com:443",
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { if (it.isFocused) scrollIntoView(inputRequester) },
        )
        Spacer(Modifier.width(8.dp))
        QyButton(
            text = "测试",
            onClick = {
                outcome = RouteTester.test(state, input, proto, app, ua)
                testCount++
            },
            modifier = Modifier.width(78.dp),
        )
    }
    Spacer(Modifier.height(4.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { showAdv = !showAdv }
            .padding(vertical = 6.dp, horizontal = 2.dp),
    ) {
        Text(
            text = "更多条件（协议 / 应用 / UA）",
            color = c.text,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        AccordionChevron(expanded = showAdv)
    }
    AnimatedVisibility(
        visible = showAdv,
        enter = expandVertically(),
        exit = shrinkVertically(),
    ) {
        Column {
            Spacer(Modifier.height(4.dp))
        Text(text = "协议", color = c.text2, fontSize = 12.sp)
        Spacer(Modifier.height(5.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RouteProtoOptions.forEach { p -> PillChip(text = p, selected = proto == p, onClick = { proto = p }) }
        }
        Spacer(Modifier.height(8.dp))
        QyField(
            value = app,
            onValueChange = { app = it },
            label = "来源应用包名（可选）",
            placeholder = "如 com.tencent.mm",
            modifier = Modifier
                .bringIntoViewRequester(appRequester)
                .onFocusChanged { if (it.isFocused) scrollIntoView(appRequester) },
        )
        Spacer(Modifier.height(8.dp))
        QyField(
            value = ua,
            onValueChange = { ua = it },
            label = "User-Agent（可选）",
            placeholder = "如 Apple*",
            modifier = Modifier
                .bringIntoViewRequester(uaRequester)
                .onFocusChanged { if (it.isFocused) scrollIntoView(uaRequester) },
        )
        }
    }
    outcome?.let { o ->
        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .bringIntoViewRequester(resultRequester)
                .clip(RoundedCornerShape(12.dp))
                .background(c.surface2)
                .padding(10.dp),
        ) {
            Text(
                text = "${if (o.matched) "命中" else "未命中本地规则"}：${o.ruleName} → ${o.targetLabel}",
                color = if (o.matched) c.ok else c.warn,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (o.note.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(text = o.note, color = c.text2, fontSize = 12.sp)
            }
        }
    }
}

/**
 * v0.3.0 极简规则行：标题 + 类型/域名摘要 + 彩色策略胶囊；
 * 短按 → 编辑；长按 → 启用/禁用 · 上移 · 下移 · 编辑 · 删除；排序模式显示 ↑↓。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RuleRow(
    labels: Map<String, String>,
    rule: RuleItem,
    sortMode: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    var menu by remember(rule.id) { mutableStateOf(false) }
    val targetText = remember(labels, rule.action, rule.target) {
        when (rule.action) {
            "reject" -> rule.target.ifBlank { "REJECT" }
            "direct" -> "DIRECT"
            else -> labels[rule.target] ?: rule.target.ifBlank { "-" }
        }
    }
    val isLogic = rule.matchType in Defaults.logicTypes
    val patternText = remember(rule.matchType, rule.pattern, rule.subRules) {
        if (isLogic) {
            // UI-101：AND/OR/NOT 显示友好摘要，不再裸露括号表达式。
            logicRuleSummary(rule.matchType, rule.subRules, rule.pattern)
        } else if (rule.pattern.isBlank()) "" else rule.pattern
    }
    val summary = when {
        isLogic -> patternText
        rule.matchType == "FINAL" || patternText.isBlank() -> rule.matchType
        else -> "${rule.matchType} · $patternText"
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        haptics.warn()
                        menu = true
                    },
                )
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = rule.name.ifBlank { rule.matchType },
                        color = if (rule.on) c.text else c.text3,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!rule.on) {
                        Spacer(Modifier.width(6.dp))
                        Tag(text = "已停用", kind = "muted")
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = summary + if (rule.noResolve) " · no-resolve" else "",
                    color = if (rule.on) c.text2 else c.text3,
                    fontSize = 12.sp,
                    // UI-101：逻辑摘要允许两行，避免「全部满足：…」被单行截断看不全。
                    maxLines = if (isLogic) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (sortMode) {
                Spacer(Modifier.width(6.dp))
                SmallArrow("↑", onMoveUp, enabled = canMoveUp)
                Spacer(Modifier.width(6.dp))
                SmallArrow("↓", onMoveDown, enabled = canMoveDown)
            }
            Spacer(Modifier.width(8.dp))
            PolicyCapsule(text = targetText, action = rule.action, enabled = rule.on)
        }

        DropdownMenu(
            expanded = menu,
            onDismissRequest = { menu = false },
            containerColor = c.surface,
        ) {
            DropdownMenuItem(
                text = { Text(text = if (rule.on) "禁用" else "启用", color = c.text, fontSize = 14.sp) },
                onClick = {
                    menu = false
                    haptics.confirm()
                    onToggle()
                },
            )
            DropdownMenuItem(
                text = { Text(text = "上移", color = if (canMoveUp) c.text else c.text3, fontSize = 14.sp) },
                enabled = canMoveUp,
                onClick = {
                    menu = false
                    onMoveUp()
                },
            )
            DropdownMenuItem(
                text = { Text(text = "下移", color = if (canMoveDown) c.text else c.text3, fontSize = 14.sp) },
                enabled = canMoveDown,
                onClick = {
                    menu = false
                    onMoveDown()
                },
            )
            DropdownMenuItem(
                text = { Text(text = "编辑", color = c.text, fontSize = 14.sp) },
                onClick = {
                    menu = false
                    onEdit()
                },
            )
            DropdownMenuItem(
                text = { Text(text = "删除", color = c.bad, fontSize = 14.sp) },
                onClick = {
                    menu = false
                    haptics.warn()
                    onDelete()
                },
            )
        }
    }
}

@Composable
fun SmallArrow(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (enabled) c.surface2 else c.surface3.copy(alpha = 0.5f))
            .border(0.5.dp, c.line, RoundedCornerShape(7.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = if (enabled) c.text2 else c.text3, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** v0.3.0 极简规则集行：名称 + 条数/更新时间 + URL + 策略胶囊；点按 / 长按弹操作菜单。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RuleSetRow(
    labels: Map<String, String>,
    set: RuleSetItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val c = LocalQyColors.current
    val targetText = remember(labels, set.action, set.target) {
        when (set.action) {
            "reject" -> set.target.ifBlank { "REJECT" }
            "direct" -> "DIRECT"
            // RULES-142：档案里没有 RULE-SET 引用该 provider 时如实显示「未引用」
            else -> labels[set.target] ?: set.target.ifBlank { "未引用" }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = set.name,
                    color = if (set.on) c.text else c.text3,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!set.on) {
                    Spacer(Modifier.width(6.dp))
                    Tag(text = "已停用", kind = "muted")
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                // RULES-142：条目数只来自内核同步；未同步时如实显示「条目数未知」，
                // updated 承载「类型 · behavior/format · 更新状态」真实信息。
                text = if (set.count > 0) {
                    "${set.count} 条 · ${set.updated.ifBlank { "更新时间未知" }}"
                } else {
                    "条目数未知 · ${set.updated.ifBlank { "未更新" }}"
                },
                color = if (set.on) c.text2 else c.text3,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = set.url.ifBlank { "内核已加载（档案未记录 URL）" },
                color = c.text3,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        PolicyCapsule(text = targetText, action = set.action, enabled = set.on)
    }
}

/**
 * v0.3.0 规则编辑页（全屏 Dialog，新建与编辑共用）：
 * 名称 / 匹配类型 / 匹配内容 / 目标可用策略（打开统一「可用策略」选择器）/ 启用 / 保存 / 删除。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleEditorDialog(
    state: AppState,
    labels: Map<String, String>,
    initial: RuleItem,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (RuleItem) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val c = LocalQyColors.current
    // UI-106：导入的逻辑规则子条件只在 pattern 里；打开编辑页时把扁平子条件
    // 物化进 subRules，摘要与保存校验才看得到真实子条件（嵌套逻辑不物化）。
    var draft by remember(initial.id, isNew) {
        mutableStateOf(
            if (initial.matchType in Defaults.logicTypes && initial.subRules.isEmpty()) {
                val parsed = parseFlatSubRules(initial.pattern)
                if (parsed.isNotEmpty()) initial.copy(subRules = parsed) else initial
            } else {
                initial
            },
        )
    }
    var pickerOpen by remember { mutableStateOf(false) }
    // POL-69：内联校验错误。空内容时不关闭页面、不丢草稿，只在表单内提示。
    var formError by remember(initial.id, isNew) { mutableStateOf("") }
    val isFinal = draft.matchType == "FINAL"
    val isLogic = draft.matchType in Defaults.logicTypes
    val needsNoResolve = draft.matchType in setOf("IP-CIDR", "IP-CIDR6", "GEOIP", "IP-ASN")
    val targetText = when (draft.action) {
        "reject" -> draft.target.ifBlank { "REJECT" }
        "direct" -> "DIRECT"
        else -> labels[draft.target] ?: draft.target.ifBlank { "未选择" }
    }

    // POL-69：唯一主提交入口的校验。校验不过只置 formError 并留在本页（草稿保留），不回调 onSave。
    fun submit() {
        formError = when {
            !isFinal && !isLogic && draft.pattern.isBlank() ->
                "匹配内容不能为空，请填写后再${if (isNew) "添加" else "保存"}"
            isLogic && draft.subRules.isEmpty() ->
                // UI-106：子条件只在 pattern 里且含嵌套逻辑时，扁平 subRules 表达不了，
                // 保存会丢条件，故拦下并说明，而不是误报「缺少子条件」。
                if (draft.pattern.isNotBlank()) {
                    "该逻辑规则含嵌套子条件，暂不支持在此编辑保存，以免丢失子条件"
                } else {
                    "逻辑规则缺少子条件，请补全后再保存"
                }
            draft.action == "proxy" && draft.target.isBlank() ->
                "尚未选择目标策略，请先选择可用策略"
            else -> ""
        }
        if (formError.isEmpty()) onSave(draft)
    }

    Dialog(
        onDismissRequest = onDismiss,
        // IME-135：与 PolicyPicker 同理，decorFitsSystemWindows=false 让全屏
        // Dialog 收到 IME insets，下面的 imePadding 才能避让键盘。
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
                .padding(top = 8.dp),
        ) {
            // POL-69：同屏只保留底部一个主提交按钮，顶栏不再放第二个「保存」入口。
            QyTopBar(
                title = if (isNew) "添加规则" else "编辑规则",
                onBack = onDismiss,
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    // IME-135：底部 32dp 留白，保存/删除按钮不紧贴键盘边缘。
                    .padding(bottom = 32.dp),
            ) {
                GlassGroup {
                    Column(modifier = Modifier.padding(14.dp)) {
                        QyField(
                            value = draft.name,
                            onValueChange = { draft = draft.copy(name = it) },
                            label = "规则名称（可选）",
                            placeholder = "如：AI 服务",
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(text = "匹配类型", color = c.text2, fontSize = 12.5.sp)
                        Spacer(Modifier.height(6.dp))
                        // POL-69：匹配类型 chips 换行排布（此前横向滚动，右侧类型被截断看不见）。
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RuleMatchTypes.forEach { t ->
                                PillChip(text = t, selected = draft.matchType == t, onClick = {
                                    draft = draft.copy(matchType = t)
                                    formError = ""
                                })
                            }
                        }
                        if (!isFinal && !isLogic) {
                            Spacer(Modifier.height(12.dp))
                            QyField(
                                value = draft.pattern,
                                onValueChange = {
                                    draft = draft.copy(pattern = it)
                                    if (it.isNotBlank()) formError = ""
                                },
                                label = "匹配内容（多个用逗号分隔）",
                                placeholder = when (draft.matchType) {
                                    "IP-CIDR" -> "192.0.2.0/24"
                                    "DOMAIN-WILDCARD" -> "*.example.com"
                                    "DEST-PORT" -> "443"
                                    "URL-REGEX" -> "^https?://api\\.example\\.com/"
                                    else -> "example.com, example.net"
                                },
                            )
                        } else if (isLogic) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = if (draft.subRules.isEmpty() && draft.pattern.isBlank()) {
                                    "逻辑规则子条件：（空，请在规则页重新建立）"
                                } else {
                                    // UI-101 / UI-106：编辑页与列表一致，用友好摘要
                                    // 而非括号表达式；子条件只在 pattern 里也照实展示。
                                    "逻辑规则子条件：" +
                                        logicRuleSummary(draft.matchType, draft.subRules, draft.pattern)
                                },
                                color = c.text2,
                                fontSize = 12.sp,
                            )
                        } else {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Final 兜底规则：所有其他规则未匹配时生效，不需要匹配内容。",
                                color = c.text3,
                                fontSize = 12.sp,
                            )
                        }
                        if (needsNoResolve) {
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = "no-resolve", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(text = "只匹配 IP，不触发 DNS 解析（mihomo 规则尾参）", color = c.text2, fontSize = 12.sp)
                                }
                                QySwitch(checked = draft.noResolve, onCheckedChange = { draft = draft.copy(noResolve = it) })
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    text = "目标策略",
                    color = c.text2,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
                GlassGroup {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { pickerOpen = true }
                            .padding(horizontal = 15.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = targetText, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = when (draft.action) {
                                    "direct" -> "动作：直连"
                                    "reject" -> "动作：拦截（Loon 内置 REJECT 系列）"
                                    else -> "动作：代理"
                                } + " · 点按选择可用策略",
                                color = c.text2,
                                fontSize = 12.sp,
                            )
                        }
                        // POL-69：左侧标题已是目标策略名，不再重复同名胶囊。
                        Text(text = "›", color = c.text3, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                Spacer(Modifier.height(12.dp))
                GlassGroup {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 15.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "启用规则", color = c.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(text = if (draft.on) "已启用" else "已停用（不写入运行时 rules）", color = c.text2, fontSize = 12.sp)
                        }
                        QySwitch(checked = draft.on, onCheckedChange = { draft = draft.copy(on = it) })
                    }
                }

                if (formError.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = formError,
                        color = c.bad,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                QyButton(
                    text = if (isNew) "添加规则" else "保存修改",
                    onClick = { submit() },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (onDelete != null) {
                    Spacer(Modifier.height(10.dp))
                    QyButton(
                        text = "删除规则",
                        onClick = onDelete,
                        primary = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (isFinal) {
                    InfoNote("mihomo 里 FINAL 导出为 rules 末尾的 MATCH,<策略>；同一时间只建议保留一条启用的 FINAL 规则。")
                }
            }
        }

        if (pickerOpen) {
            AvailablePoliciesSheet(
                state = state,
                title = "可用策略",
                currentAction = draft.action,
                currentTarget = draft.target,
                onDismiss = { pickerOpen = false },
                onPick = { action, target ->
                    draft = draft.copy(action = action, target = target)
                    formError = ""
                    pickerOpen = false
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddRuleSetDialog(
    state: AppState,
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, String) -> Unit,
) {
    val c = LocalQyColors.current
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var action by remember { mutableStateOf("proxy") }
    var target by remember { mutableStateOf(state.groups.firstOrNull()?.id ?: "direct") }
    // POL-69：空名称/空链接内联报错并保持弹窗打开，不丢已填内容。
    var formError by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "新增远程规则集", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                QyField(value = name, onValueChange = { name = it; if (it.isNotBlank()) formError = "" }, label = "规则集名称", placeholder = "如：Ad_Reject.list")
                Spacer(Modifier.height(10.dp))
                QyField(value = url, onValueChange = { url = it; if (it.isNotBlank()) formError = "" }, label = "规则集链接（.list / .mrs）", placeholder = "https://example.com/rules/ads.list")
                if (formError.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(text = formError, color = c.bad, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(10.dp))
                Text(text = "命中动作", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuleActions.forEach { (k, label) ->
                        PillChip(text = label, selected = action == k, onClick = { action = k })
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (action == "proxy") {
                    Text(text = "目标策略组", color = c.text2, fontSize = 12.5.sp)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.groups.forEach { g ->
                            PillChip(text = g.name, selected = target == g.id, onClick = { target = g.id })
                        }
                    }
                } else if (action == "reject") {
                    Text(text = "拒绝策略", color = c.text2, fontSize = 12.5.sp)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Defaults.rejectPolicies.forEach { p ->
                            PillChip(text = p, selected = target == p, onClick = { target = p })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                formError = when {
                    name.isBlank() -> "规则集名称不能为空"
                    url.isBlank() -> "规则集链接不能为空"
                    else -> ""
                }
                if (formError.isEmpty()) onConfirm(name.trim(), url.trim(), action, target)
            }) {
                Text(text = "添加", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}
