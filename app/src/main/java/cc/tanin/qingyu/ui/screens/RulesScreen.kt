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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.loon.RouteTester
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.RuleItem
import cc.tanin.qingyu.core.model.RuleSetItem
import cc.tanin.qingyu.ui.buildItemLabels
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.theme.LocalQyColors

private val RuleSubTabs = listOf("分流规则", "远程规则集")
private val RuleFilterChips = listOf("all" to "全部", "proxy" to "代理", "direct" to "直连", "reject" to "拦截")
private val RuleMatchTypes = listOf(
    "DOMAIN-SUFFIX", "DOMAIN", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD", "IP-CIDR", "IP-CIDR6",
    "GEOIP", "IP-ASN", "SRC-PORT", "DEST-PORT", "PROTOCOL", "PROCESS-NAME", "USER-AGENT",
    "URL-REGEX", "FINAL",
)
private val RuleActions = listOf("proxy" to "代理", "direct" to "直连", "reject" to "拦截")
private val RouteProtoOptions = listOf("auto", "HTTP", "HTTPS", "TCP", "QUIC", "STUN", "UDP")

@Composable
fun RulesScreen(
    state: AppState,
    onAddRule: (String, String, String, String, String) -> Unit,
    onToggleRule: (String) -> Unit,
    onDeleteRule: (String) -> Unit,
    onMoveRule: (String, Int) -> Unit,
    onAddRuleSet: (String, String, String, String) -> Unit,
    onToggleRuleSet: (String) -> Unit,
    onDeleteRuleSet: (String) -> Unit,
) {
    val c = LocalQyColors.current
    var subTab by remember { mutableStateOf(0) } // 0 rules / 1 sets
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") }
    var showAddRule by remember { mutableStateOf(false) }
    var showAddSet by remember { mutableStateOf(false) }
    var pendingDeleteRule by remember { mutableStateOf<RuleItem?>(null) }
    var pendingDeleteSet by remember { mutableStateOf<RuleSetItem?>(null) }

    // id → 名称查表，避免每行 RuleRow 重组时都遍历 nodes/groups
    val labels = remember(state.nodes, state.groups) { buildItemLabels(state) }
    val q = remember(search) { search.trim().lowercase() }
    // 搜索 / 筛选只在规则列表或关键词变化时执行，切换开关、任何无关状态变化都不再重新过滤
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

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            QyTopBar(
                title = "规则",
                actions = {
                    if (subTab == 0) {
                        TopActionButton(text = "+ 规则", onClick = { showAddRule = true }, primary = true)
                    } else {
                        TopActionButton(text = "+ 规则集", onClick = { showAddSet = true }, primary = true)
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
            // ------------------------------------------------ 路由命中测试
            item(key = "route_tester", contentType = "header") {
                Column {
                    GlassGroup {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "路由命中测试",
                                    color = c.text,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(text = "按顺序自上而下匹配", color = c.text3, fontSize = 11.5.sp)
                            }
                            Spacer(Modifier.height(8.dp))
                            RouteTesterBox(state = state)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }

            item(key = "search", contentType = "header") {
                Column {
                    QyField(
                        value = search,
                        onValueChange = { search = it },
                        label = "搜索规则名称 / 域名 / 类型",
                        placeholder = "如 openai、DOMAIN-SUFFIX、REJECT",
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
                            PillChip(text = label, selected = filter == key, onClick = { filter = key })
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
                            showDivider = false,
                            onToggle = { onToggleRule(rule.id) },
                            onDelete = { pendingDeleteRule = rule },
                            onMoveUp = { onMoveRule(rule.id, -1) },
                            onMoveDown = { onMoveRule(rule.id, 1) },
                        )
                    }
                }
            }
            item(key = "rules_note", contentType = "footer") {
                Column {
                    Spacer(Modifier.height(8.dp))
                    InfoNote("规则来源优先级：本地规则 > 插件规则 > 订阅规则；全部未命中时走 FINAL 兜底策略。")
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
                    Text(text = "${state.ruleSets.size} 个规则集", color = c.text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TopActionButton(text = "全部更新", onClick = { /* 由订阅更新入口处理网络刷新 */ })
                }
            }
            if (state.ruleSets.isEmpty()) {
                item(key = "sets_empty", contentType = "header") {
                    GlassGroup { EmptyState("暂无规则集，点右上角「+ 规则集」添加") }
                }
            } else {
                itemsIndexed(
                    items = state.ruleSets,
                    key = { _, set -> "set_${set.id}" },
                    contentType = { _, _ -> "ruleset" },
                ) { index, set ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index, state.ruleSets.size, c),
                    ) {
                        RuleSetRow(
                            labels = labels,
                            set = set,
                            showDivider = false,
                            onToggle = { onToggleRuleSet(set.id) },
                            onDelete = { pendingDeleteSet = set },
                        )
                    }
                }
            }
            item(key = "sets_note", contentType = "footer") {
                Column {
                    Spacer(Modifier.height(8.dp))
                    InfoNote("远程规则集对应 mihomo 的 rule-providers（classical），每条启用规则集会生成一条 RULE-SET 规则。")
                }
            }
        }
    }

    if (showAddRule) {
        AddRuleDialog(
            state = state,
            onDismiss = { showAddRule = false },
            onConfirm = { name, matchType, pattern, action, target ->
                onAddRule(name, matchType, pattern, action, target)
                showAddRule = false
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

    pendingDeleteRule?.let { rule ->
        ConfirmDialog(
            title = "删除规则",
            message = "确定删除「${rule.name}」？",
            onConfirm = { onDeleteRule(rule.id) },
            onDismiss = { pendingDeleteRule = null },
        )
    }

    pendingDeleteSet?.let { set ->
        ConfirmDialog(
            title = "删除规则集",
            message = "确定删除「${set.name}」？",
            onConfirm = { onDeleteRuleSet(set.id) },
            onDismiss = { pendingDeleteSet = null },
        )
    }
}

@Composable
private fun RouteTesterBox(state: AppState) {
    val c = LocalQyColors.current
    var input by remember { mutableStateOf("") }
    var proto by remember { mutableStateOf("auto") }
    var app by remember { mutableStateOf("") }
    var ua by remember { mutableStateOf("") }
    var showAdv by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<RouteTester.Outcome?>(null) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        QyField(
            value = input,
            onValueChange = { input = it },
            label = "域名 / IP / URL / host:port",
            placeholder = "如 openai.com:443",
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        QyButton(
            text = "测试",
            onClick = { outcome = RouteTester.test(state, input, proto, app, ua) },
            modifier = Modifier.width(78.dp),
        )
    }
    Spacer(Modifier.height(4.dp))
    Text(
        text = if (showAdv) "更多条件 ▴" else "更多条件（协议 / 应用 / UA）▾",
        color = c.accent,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable { showAdv = !showAdv }
            .padding(vertical = 6.dp, horizontal = 2.dp),
    )
    if (showAdv) {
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
        QyField(value = app, onValueChange = { app = it }, label = "来源应用包名（可选）", placeholder = "如 com.tencent.mm")
        Spacer(Modifier.height(8.dp))
        QyField(value = ua, onValueChange = { ua = it }, label = "User-Agent（可选）", placeholder = "如 Apple*")
    }
    outcome?.let { o ->
        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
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

@Composable
private fun RuleRow(
    labels: Map<String, String>,
    rule: RuleItem,
    showDivider: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val c = LocalQyColors.current
    val targetText = remember(labels, rule.action, rule.target) {
        when (rule.action) {
            "reject" -> rule.target.ifBlank { "REJECT" }
            "direct" -> "DIRECT"
            else -> labels[rule.target] ?: rule.target.ifBlank { "-" }
        }
    }
    val patternText = remember(rule.matchType, rule.pattern, rule.subRules) {
        if (rule.matchType in Defaults.logicTypes && rule.subRules.isNotEmpty()) {
            rule.subRules.joinToString(" ") { "(${it.type},${it.pattern})" }
        } else if (rule.pattern.isBlank()) "—" else rule.pattern
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = rule.name.ifBlank { rule.matchType },
                    color = if (rule.on) c.text else c.text3,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${rule.matchType} · $patternText → $targetText${if (rule.noResolve) " · no-resolve" else ""}",
                    color = c.text2,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 优先级 ↑↓
            Column(modifier = Modifier.padding(horizontal = 4.dp)) {
                SmallArrow("↑", onMoveUp)
                Spacer(Modifier.height(2.dp))
                SmallArrow("↓", onMoveDown)
            }
            QySwitch(checked = rule.on, onCheckedChange = { onToggle() })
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

@Composable
fun SmallArrow(text: String, onClick: () -> Unit) {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(c.surface2)
            .border(0.5.dp, c.line, RoundedCornerShape(7.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = c.text2, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun RuleSetRow(
    labels: Map<String, String>,
    set: RuleSetItem,
    showDivider: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalQyColors.current
    val targetText = remember(labels, set.action, set.target) {
        when (set.action) {
            "reject" -> set.target.ifBlank { "REJECT" }
            "direct" -> "DIRECT"
            else -> labels[set.target] ?: set.target.ifBlank { "-" }
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = set.name,
                    color = if (set.on) c.text else c.text3,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${set.count} 条 · 更新 ${set.updated.ifBlank { "—" }} → $targetText",
                    color = c.text2,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = set.url,
                    color = c.text3,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            QySwitch(checked = set.on, onCheckedChange = { onToggle() })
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

@Composable
private fun AddRuleDialog(
    state: AppState,
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, String, String) -> Unit,
) {
    val c = LocalQyColors.current
    var name by remember { mutableStateOf("") }
    var matchType by remember { mutableStateOf("DOMAIN-SUFFIX") }
    var pattern by remember { mutableStateOf("") }
    var action by remember { mutableStateOf("proxy") }
    var target by remember { mutableStateOf(state.groups.firstOrNull()?.id ?: "direct") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "新增规则", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                QyField(value = name, onValueChange = { name = it }, label = "规则名称（可选）", placeholder = "如：AI 服务")
                Spacer(Modifier.height(10.dp))
                Text(text = "匹配类型", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RuleMatchTypes.forEach { t -> PillChip(text = t, selected = matchType == t, onClick = { matchType = t }) }
                }
                Spacer(Modifier.height(10.dp))
                if (matchType != "FINAL" && matchType !in Defaults.logicTypes) {
                    QyField(
                        value = pattern,
                        onValueChange = { pattern = it },
                        label = "匹配内容（多个用逗号分隔）",
                        placeholder = when (matchType) {
                            "IP-CIDR" -> "192.0.2.0/24"
                            "DOMAIN-WILDCARD" -> "*.example.com"
                            "DEST-PORT" -> "443"
                            "URL-REGEX" -> "^https?://api\\.example\\.com/"
                            else -> "example.com, example.net"
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                }
                Text(text = "动作", color = c.text2, fontSize = 12.5.sp)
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
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.groups.forEach { g ->
                            PillChip(
                                text = g.name,
                                selected = target == g.id && target != "direct" && target !in Defaults.rejectPolicies,
                                onClick = { target = g.id },
                            )
                        }
                    }
                } else if (action == "reject") {
                    Text(text = "拒绝策略（Loon 内置 REJECT 系列）", color = c.text2, fontSize = 12.5.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Defaults.rejectPolicies.forEach { p ->
                            PillChip(text = p, selected = target == p, onClick = { target = p })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, matchType, pattern, action, target) }) {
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

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "新增远程规则集", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                QyField(value = name, onValueChange = { name = it }, label = "规则集名称", placeholder = "如：Ad_Reject.list")
                Spacer(Modifier.height(10.dp))
                QyField(value = url, onValueChange = { url = it }, label = "规则集链接（.list / .mrs）", placeholder = "https://example.com/rules/ads.list")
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
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.groups.forEach { g ->
                            PillChip(text = g.name, selected = target == g.id, onClick = { target = g.id })
                        }
                    }
                } else if (action == "reject") {
                    Text(text = "拒绝策略", color = c.text2, fontSize = 12.5.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Defaults.rejectPolicies.forEach { p ->
                            PillChip(text = p, selected = target == p, onClick = { target = p })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, url, action, target) }) {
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
