package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor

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
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.policy.PolicyDisplay
import cc.tanin.qingyu.ui.buildItemLabels
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.LatencyBadge
import cc.tanin.qingyu.ui.components.ModePill
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.PolicyMemberOption
import cc.tanin.qingyu.ui.components.PolicyMemberPicker
import cc.tanin.qingyu.ui.components.QyPullRefreshBox
import cc.tanin.qingyu.ui.components.QyThemeToggleButton
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.buildMemberOptions
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.delay

private val GroupTypes = listOf("select", "url-test", "fallback", "load-balance", "ssid")
private val LoadBalanceAlgorithms = listOf("PCC", "Round-Robin", "Random")

// UI-174：策略类型在编辑页只显示中文名，英文值仅作内部存储，不再裸露给用户。
private val GroupTypeLabels = mapOf(
    "select" to "手动选择",
    "url-test" to "自动测速",
    "fallback" to "故障转移",
    "load-balance" to "负载均衡",
    "ssid" to "Wi-Fi 场景",
)
private val GroupTypeDescriptions = mapOf(
    "select" to "手动点选成员切换",
    "url-test" to "自动测速并选用延迟最低的成员",
    "fallback" to "按成员顺序故障转移，选用第一个可用成员",
    "load-balance" to "按算法在成员间分配流量",
    "ssid" to "按当前 Wi-Fi / 蜂窝网络场景切换",
)

/**
 * UI-174：本页点击态去掉默认亮白水波纹（深色玻璃卡上刺眼），改以底色 / 描边 /
 * 触感反馈按下状态。共享组件（TopActionButton / PillChip 等）内部的 indication
 * 在 Glass.kt，不在本单 filesTouched 内，留待维护者统一处理。
 */
@Composable
private fun Modifier.qyNoRippleClickable(onClick: () -> Unit): Modifier =
    this.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = onClick,
    )

/**
 * 策略页（v0.3.0 · Loon 3.5.5 风格；UI-20 高级分层）：
 * - **手风琴单展开**：默认全部折叠（v0.3.0 产品决策，sanity_check 门禁锁定；UI-20 座位
 *   「默认展开主组」与该门禁冲突，改为顶栏更多菜单一键「展开主策略组」，其余保持折叠）；
 *   折叠头行清晰显示「状态点 + 当前选中 + 成员数 + 选中节点延迟」，29 组也能一眼扫完；
 * - 圆角箭头 `KeyboardArrowDown` + 180° 平滑旋转动画；展开态头行带 accent 底色区分；
 * - 展开卡片只保留成员切换 + 「编辑策略组 / 删除策略组」；配置文本预览移到编辑页；
 * - 顶栏更多菜单：排序（显示 ↑↓ 移动把手）/ 添加 / 收起全部；
 * - 完整策略组编辑页：名称、类型、url、interval、tolerance、maxTimeout、algorithm、SSID、成员多选。
 */
@Composable
fun PoliciesScreen(
    state: AppState,
    onSelectItem: (String, String) -> Unit,
    onAddGroup: (String, String) -> Unit,
    onUpdateGroup: (ProxyGroup) -> Unit,
    onMoveGroup: (String, Int) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onTestAll: () -> Unit,
    isRefreshing: Boolean = false,
    // UI-110：外部锚点跳转（首页「当前节点」卡片经 NavHost 传入目标组 id）。
    // anchorRequest 每递增一次触发一次 jumpToGroup，消费后回调清掉锚点，
    // 避免切 Tab 恢复 / 重组时重复滚动；不传时行为与旧版一致。
    anchorGroupId: String? = null,
    anchorRequest: Int = 0,
    onAnchorConsumed: () -> Unit = {},
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    // v0.3.3：顶部搜索栏——按策略组名 / 成员节点名过滤（29 组的 Loon 配置如 iKeLee.lcf 必备）
    var search by remember { mutableStateOf("") }
    // UI-20：手风琴单展开（同时只展开一组）。默认全部折叠为 v0.3.0 既定决策且被
    // sanity_check 门禁锁定，故不做默认展开主组；更多菜单提供一键「展开主策略组」。
    // POL-92B：expandedId 用 rememberSaveable，配置变更 / 进程重建后保留展开组。
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    // POL-92B：底部「辅助分组」折叠区展开态（默认折叠），同样跨重建保留。
    var auxExpanded by rememberSaveable { mutableStateOf(false) }
    // POL-92B：嵌套跳转待滚动目标，等搜索清空、列表重建后再定位（见下方 LaunchedEffect）。
    var pendingJumpId by rememberSaveable { mutableStateOf<String?>(null) }
    // UI-106：jumpToGroup 定位后短暂高亮目标卡片，滚动到位后一眼能找到。
    var highlightedId by remember { mutableStateOf<String?>(null) }
    // UI-174：点「+ 策略组」直接打开完整编辑页一步创建，不再先弹窗起名。
    var creating by remember { mutableStateOf(false) }
    // onAddGroup 只接收名称+类型；完整草稿（成员/参数）等新组落入 state 后，
    // 按「创建前不存在的 id」定位新组，再经 onUpdateGroup 一次写回，避免丢成员。
    var pendingCreateDraft by remember { mutableStateOf<ProxyGroup?>(null) }
    var pendingCreateExistingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDelete by remember { mutableStateOf<ProxyGroup?>(null) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var sortMode by remember { mutableStateOf(false) }
    // id → 名称：只在节点 / 策略组变化时计算
    val labels = remember(state.nodes, state.groups) { buildItemLabels(state) }
    // v0.3.13：策略组索引（同时按 id 与 name 建键，兼容 YAML 同步出来的同名单键与内置 id）
    val groupsById = remember(state.groups) {
        HashMap<String, ProxyGroup>(state.groups.size * 2).apply {
            state.groups.forEach { g ->
                put(g.id, g)
                if (g.name.isNotBlank()) putIfAbsent(g.name, g)
            }
        }
    }
    val listState = rememberLazyListState()
    val q = remember(search) { search.trim().lowercase() }
    val filteredGroups = remember(state.groups, state.nodes, state.groupSelections, labels, groupsById, q) {
        if (q.isEmpty()) state.groups
        else state.groups.filter { g ->
            g.name.lowercase().contains(q) ||
                g.type.lowercase().contains(q) ||
                g.items.any { m -> PolicyDisplay.memberLabel(m, g, labels).lowercase().contains(q) } ||
                PolicyDisplay.resolveEffectiveTarget(g, groupsById, state.groupSelections, labels)
                    .display.lowercase().contains(q)
        }
    }
    val editing = editingId?.let { id -> state.groups.firstOrNull { it.id == id } }
    // UI-89：节点查表（头行状态点 / 成员协议+延迟徽标 / 嵌套穿透末端），只在节点变化时重建。
    // 同时按 id 与 name 建键：YAML 同步出来的策略组成员存的是节点名而非 id。
    val nodesByKey = remember(state.nodes) {
        HashMap<String, NodeItem>(state.nodes.size * 2).apply {
            state.nodes.forEach { n ->
                put(n.id, n)
                if (n.name.isNotBlank()) putIfAbsent(n.name, n)
            }
        }
    }
    // UI-89：内核未连接时界面上的延迟是本地估算（VM-55），徽标必须标「估」不得冒充实测。
    val latencyEstimated = !state.connected
    // POL-92B 分层置顶：主入口 / 核心分流组最前，其次多成员可切换组（组内保持原顺序）；
    // 底层单成员包装组与已降级 ssid 场景组归入辅助分组，默认收进底部折叠区。
    // 搜索时不折叠（被折叠的辅助组仍可搜到）；排序模式按原顺序全量展示，保证 ↑↓ 移动可预期。
    val primaryGroups = remember(filteredGroups) {
        filteredGroups.filter { !isAuxiliaryGroup(it) }
            .sortedBy { if (isMainEntryGroup(it)) 0 else 1 }
    }
    val auxiliaryGroups = remember(filteredGroups) {
        filteredGroups.filter { isAuxiliaryGroup(it) }
    }
    val showAuxSection = q.isEmpty() && !sortMode && auxiliaryGroups.isNotEmpty()
    val displayedGroups = remember(primaryGroups, auxiliaryGroups, q, sortMode, auxExpanded) {
        when {
            sortMode -> filteredGroups
            q.isNotEmpty() -> primaryGroups + auxiliaryGroups
            auxExpanded -> primaryGroups + auxiliaryGroups
            else -> primaryGroups
        }
    }
    // v0.3.13 / POL-92B：展开嵌套策略组并滚到对应卡片。清空搜索后不能立刻按旧下标滚动
    // （列表尚未重建、目标可能不在当前过滤结果里），改为记 pendingJumpId，由
    // LaunchedEffect(pendingJumpId, search) 等搜索清空、列表重建后再定位滚动，不丢滚动。
    // LazyColumn 前 3 个 item 固定是 topbar / search_bar / summary，策略组从下标 3 开始；
    // 目标在辅助区时其上方还有一个「辅助分组」折叠头 item，下标再 +1。
    fun jumpToGroup(targetId: String) {
        // UI-106：成员引用存的可能是策略组名称而非 id（YAML 同步口径），
        // 先按 id / 名称解析到真实策略组；旧实现直接拿名称当 id 展开，
        // expandedId 与列表下标都匹配不到，跳转静默失效。
        val target = groupsById[targetId]
            ?: state.groups.firstOrNull { it.id == targetId || it.name == targetId }
            // UI-110：锚点也可能是当前节点键（节点 id / 名称）——落到包含它的
            // 地区/策略组；多个组都包含时优先当前选中正是该节点的组，其次成员最少的组，
            // 避免固定落到列表里第一个地区（如美国）。
            ?: state.groups.filter { g -> targetId in g.items }
                .minWithOrNull(
                    compareBy<ProxyGroup> { g -> if (state.groupSelections[g.id] == targetId) 0 else 1 }
                        .thenBy { it.items.size },
                )
            ?: return
        expandedId = target.id
        // 目标在辅助分组内时先展开辅助区，否则卡片根本不在列表里、无从定位。
        if (isAuxiliaryGroup(target)) {
            auxExpanded = true
        }
        if (search.isNotBlank()) search = ""
        highlightedId = target.id
        pendingJumpId = target.id
    }
    // UI-106：等搜索清空、辅助区展开、列表按新 displayedGroups 重建后再滚动；
    // auxExpanded 变化也要重跑，否则辅助区刚展开的那一帧下标还算不出来。
    LaunchedEffect(pendingJumpId, search, auxExpanded) {
        val targetId = pendingJumpId ?: return@LaunchedEffect
        if (search.isNotBlank()) return@LaunchedEffect
        val idx = displayedGroups.indexOfFirst { it.id == targetId }
        if (idx < 0) return@LaunchedEffect
        val auxHeaderOffset =
            if (showAuxSection && auxExpanded && auxiliaryGroups.any { it.id == targetId }) 1 else 0
        // 空状态 item 存在时其后下标整体 +1（目标存在时通常无此 item，仍如实计入）。
        val emptyOffset = if (state.groups.isEmpty() || filteredGroups.isEmpty()) 1 else 0
        listState.animateScrollToItem(3 + emptyOffset + auxHeaderOffset + idx)
        pendingJumpId = null
    }
    // UI-110：消费外部锚点——展开当前节点所在组并滚动定位高亮（复用 jumpToGroup）。
    LaunchedEffect(anchorRequest, anchorGroupId) {
        val targetId = anchorGroupId ?: return@LaunchedEffect
        if (anchorRequest <= 0) return@LaunchedEffect
        jumpToGroup(targetId)
        onAnchorConsumed()
    }
    // UI-106：高亮只保留约 1.8 秒，之后恢复常规展开态样式。
    LaunchedEffect(highlightedId) {
        val id = highlightedId ?: return@LaunchedEffect
        delay(1800)
        if (highlightedId == id) highlightedId = null
    }

    // UI-174：一步新建的草稿回写——新组出现后立即把完整草稿写入该组。
    LaunchedEffect(pendingCreateDraft, state.groups) {
        val draft = pendingCreateDraft ?: return@LaunchedEffect
        val created = state.groups.firstOrNull { it.id !in pendingCreateExistingIds }
            ?: return@LaunchedEffect
        pendingCreateDraft = null
        pendingCreateExistingIds = emptySet()
        onUpdateGroup(draft.copy(id = created.id))
    }

    // UI-159：根容器保持全透明透出 QyGlassBackdrop 光晕，不铺实色底；
    // imePadding 让列表随软键盘收缩，搜索框聚焦与底部内容不被键盘遮挡。
    QyPullRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onTestAll,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
      LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
      ) {
        item(key = "topbar", contentType = "header") {
            QyTopBar(
                title = "策略",
                actions = {
                    QyThemeToggleButton()
                    Spacer(Modifier.width(8.dp))
                    Box {
                        // UI-174：字符省略号改居中矢量图标按钮，与主题切换钮同高同形。
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(c.surface)
                                .border(0.5.dp, c.line, RoundedCornerShape(999.dp))
                                .qyNoRippleClickable { menuOpen = true }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = "更多操作",
                                tint = c.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            containerColor = c.surface,
                        ) {
                            DropdownMenuItem(
                                text = { Text(text = if (sortMode) "排序模式 · 开" else "排序", color = c.text, fontSize = 14.sp) },
                                onClick = {
                                    sortMode = !sortMode
                                    menuOpen = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(text = "添加", color = c.text, fontSize = 14.sp) },
                                onClick = {
                                    menuOpen = false
                                    creating = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(text = "展开主策略组", color = c.text, fontSize = 14.sp) },
                                onClick = {
                                    // UI-20：只展开常用主策略组，其余 28 组保持折叠
                                    expandedId = preferredMainGroupId(state.groups)
                                    menuOpen = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(text = "收起全部", color = c.text, fontSize = 14.sp) },
                                onClick = {
                                    expandedId = null
                                    sortMode = false
                                    menuOpen = false
                                },
                            )
                        }
                    }
                },
            )
        }
        item(key = "search_bar", contentType = "header") {
            Column {
                // UI-106：搜索框补放大镜，与规则页统一。QyField 没有 leadingIcon
                // 参数（在 Glass.kt，不在本单 filesTouched 内），故按规则页样式
                // 直用 OutlinedTextField，标签/占位/图标用 text2 保证深色对比。
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text(text = "搜索策略组 / 成员节点", fontSize = 12.sp) },
                    placeholder = { Text(text = "如 香港、OpenAI、DIRECT", color = c.text2, fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "搜索",
                            tint = c.text2,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    trailingIcon = if (search.isNotEmpty()) {
                        {
                            Text(
                                text = "✕",
                                color = c.text3,
                                fontSize = 14.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .qyNoRippleClickable {
                                        haptics.tick()
                                        search = ""
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    } else null,
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = c.text),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = c.accent,
                        unfocusedBorderColor = c.lineStrong,
                        focusedLabelColor = c.accent,
                        unfocusedLabelColor = c.text2,
                        cursorColor = c.accent,
                        focusedContainerColor = c.surface.copy(alpha = c.cardAlpha),
                        unfocusedContainerColor = c.surface.copy(alpha = c.cardAlpha),
                        focusedLeadingIconColor = c.accent,
                        unfocusedLeadingIconColor = c.text2,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
            }
        }
        item(key = "summary", contentType = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 2.dp, end = 2.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (q.isNotEmpty()) "匹配 ${filteredGroups.size}/${state.groups.size} 个策略组"
                    else "${state.groups.size} 个策略组" +
                        (if (expandedId != null) " · 已展开 1 组" else " · 全部折叠") +
                        if (sortMode) " · 排序模式" else "",
                    color = if (sortMode) c.accent else c.text2,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                TopActionButton(text = "全部测速", onClick = {
                    haptics.confirm()
                    onTestAll()
                })
                Spacer(Modifier.width(8.dp))
                TopActionButton(text = "+ 策略组", onClick = { creating = true }, primary = true)
            }
        }
        if (state.mode == "direct" || state.mode == "global") {
            item(key = "mode_banner", contentType = "header") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (state.mode == "direct") c.warnSoft else c.accentSoft)
                        .border(
                            0.5.dp,
                            if (state.mode == "direct") c.warn.copy(alpha = 0.35f) else c.accent.copy(alpha = 0.35f),
                            RoundedCornerShape(14.dp),
                        )
                        .padding(horizontal = 13.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = if (state.mode == "direct") {
                            "当前为「全局直连」模式，所有流量直连不经过策略组；切回「自动分流」后策略生效。"
                        } else {
                            "当前为「全局代理」模式，所有流量走主出口（已同步至内核 GLOBAL）。"
                        },
                        // UI-187：橙色（直连）/蓝色横幅文字加深后（见 Theme warn/accentSoft）
                        // 再加 SemiBold，小字在浅色提示条上更可读。
                        color = if (state.mode == "direct") c.warn else c.accent,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        if (state.groups.isEmpty()) {
            item(key = "empty", contentType = "header") {
                GlassGroup { EmptyState("暂无策略组，点右上角「+ 策略组」创建") }
            }
        } else if (filteredGroups.isEmpty()) {
            item(key = "search_empty", contentType = "header") {
                GlassGroup { EmptyState("没有匹配「$search」的策略组或成员节点") }
            }
        }
        items(
            items = if (showAuxSection) primaryGroups else displayedGroups,
            key = { group -> "group_${group.id}" },
            contentType = { "group" },
        ) { group ->
            val selectedId = selectedIdOf(state, group)
            // UI-174：头与展开体同属一个 LazyColumn item，邻近卡片以 animateItem 平滑让位。
            GroupCard(
                modifier = Modifier.animateItem(),
                labels = labels,
                group = group,
                groupsById = groupsById,
                groupSelections = state.groupSelections,
                nodesByKey = nodesByKey,
                latencyEstimated = latencyEstimated,
                expanded = expandedId == group.id,
                highlighted = highlightedId == group.id,
                selected = selectedId,
                sortMode = sortMode,
                canMoveUp = displayedGroups.firstOrNull()?.id != group.id,
                canMoveDown = displayedGroups.lastOrNull()?.id != group.id,
                onToggleExpand = { expandedId = if (expandedId == group.id) null else group.id },
                onSelectItem = onSelectItem,
                onOpenGroup = { nestedId -> jumpToGroup(nestedId) },
                onEdit = { editingId = group.id },
                onDelete = { pendingDelete = group },
                onMoveUp = { onMoveGroup(group.id, -1) },
                onMoveDown = { onMoveGroup(group.id, 1) },
            )
        }
        if (showAuxSection) {
            item(key = "aux_header", contentType = "header") {
                GlassGroup(modifier = Modifier.animateItem().padding(bottom = 10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .qyNoRippleClickable {
                                haptics.tick()
                                auxExpanded = !auxExpanded
                            }
                            .padding(horizontal = 15.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (auxExpanded) {
                                    "辅助分组（点击收起，${auxiliaryGroups.size} 个）"
                                } else {
                                    "辅助分组（点击展开，${auxiliaryGroups.size} 个）"
                                },
                                color = c.text2,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "单成员包装组 / ssid 场景组，搜索仍可找到",
                                color = c.text3,
                                fontSize = 12.sp,
                            )
                        }
                        Text(
                            text = if (auxExpanded) "收起" else "展开",
                            color = c.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            if (auxExpanded) {
                items(
                    items = auxiliaryGroups,
                    key = { group -> "group_${group.id}" },
                    contentType = { "group" },
                ) { group ->
                    val selectedId = selectedIdOf(state, group)
                    GroupCard(
                        modifier = Modifier.animateItem(),
                        labels = labels,
                        group = group,
                        groupsById = groupsById,
                        groupSelections = state.groupSelections,
                        nodesByKey = nodesByKey,
                        latencyEstimated = latencyEstimated,
                        expanded = expandedId == group.id,
                        highlighted = highlightedId == group.id,
                        selected = selectedId,
                        sortMode = sortMode,
                        canMoveUp = displayedGroups.firstOrNull()?.id != group.id,
                        canMoveDown = displayedGroups.lastOrNull()?.id != group.id,
                        onToggleExpand = { expandedId = if (expandedId == group.id) null else group.id },
                        onSelectItem = onSelectItem,
                        onOpenGroup = { nestedId -> jumpToGroup(nestedId) },
                        onEdit = { editingId = group.id },
                        onDelete = { pendingDelete = group },
                        onMoveUp = { onMoveGroup(group.id, -1) },
                        onMoveDown = { onMoveGroup(group.id, 1) },
                    )
                }
            }
        }
        item(key = "note", contentType = "footer") {
            Column {
                Spacer(Modifier.height(2.dp))
                InfoNote("策略组支持嵌套其他策略组；fallback 按成员顺序故障转移，url-test 自动选延迟最低，load-balance 按算法分配。长按或展开后点「编辑策略组」可修改全部参数与成员。顶部搜索可按策略组名或成员节点名过滤；下拉可触发全部测速。")
            }
        }
      }
    }

    if (creating) {
        // UI-174：一步创建——直接进完整编辑页填名称/类型/参数/成员，保存即建组。
        GroupEditScreen(
            state = state,
            group = ProxyGroup(id = "", name = "", type = "select", items = emptyList()),
            labels = labels,
            title = "新建策略组",
            onDismiss = { creating = false },
            onSave = { draft ->
                pendingCreateExistingIds = state.groups.map { it.id }.toSet()
                pendingCreateDraft = draft
                onAddGroup(draft.name.trim(), draft.type)
                creating = false
            },
        )
    }

    editing?.let { group ->
        GroupEditScreen(
            state = state,
            group = group,
            labels = labels,
            onDismiss = { editingId = null },
            onSave = { updated ->
                onUpdateGroup(updated)
                editingId = null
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
    if (sel != null && (group.items.contains(sel) || state.groups.any { it.id == sel || it.name == sel } || state.nodes.any { it.id == sel })) {
        return sel
    }
    return group.items.firstOrNull() ?: "direct"
}

/**
 * UI-20：常用主策略组识别——优先名称含「主策略 / 节点选择 / 手动选择 / Proxy / Select」的组，
 * 其次第一个 select 组，最后第一个组。只决定一键展开哪一组，不改任何选择逻辑。
 */
private fun preferredMainGroupId(groups: List<ProxyGroup>): String? {
    val keywords = listOf("主策略", "节点选择", "手动选择", "proxy", "select")
    return groups.firstOrNull { g -> keywords.any { k -> g.name.lowercase().contains(k) } }?.id
        ?: groups.firstOrNull { it.type == "select" }?.id
        ?: groups.firstOrNull()?.id
}

/**
 * POL-92B：主入口 / 核心分流组识别（与 [preferredMainGroupId] 同口径并补核心分流词）。
 * 主入口永远置顶展示，不进辅助折叠区。
 */
private fun isMainEntryGroup(group: ProxyGroup): Boolean {
    val keywords = listOf("主策略", "主入口", "核心分流", "节点选择", "手动选择", "proxy", "select")
    return keywords.any { k -> group.name.lowercase().contains(k) }
}

/**
 * POL-92B：辅助分组判定——已降级 ssid 场景组（mihomo 无对应类型、近似 select），或
 * 底层单成员（及空成员）包装组，默认收进底部折叠区。带 useProviders / filter 的组
 * 实际成员由订阅展开、并非单成员，不算辅助；主入口组不算辅助。
 */
private fun isAuxiliaryGroup(group: ProxyGroup): Boolean {
    if (isMainEntryGroup(group)) return false
    if (group.type == "ssid") return true
    return group.items.size <= 1 && group.useProviders.isEmpty() && group.filter.isBlank()
}

@Composable
private fun GroupCard(
    modifier: Modifier = Modifier,
    labels: Map<String, String>,
    group: ProxyGroup,
    groupsById: Map<String, ProxyGroup>,
    groupSelections: Map<String, String>,
    nodesByKey: Map<String, NodeItem>,
    latencyEstimated: Boolean,
    expanded: Boolean,
    // UI-106：jumpToGroup 定位后的短暂高亮（accent 描边），与展开态底色叠加。
    highlighted: Boolean = false,
    selected: String,
    sortMode: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggleExpand: () -> Unit,
    onSelectItem: (String, String) -> Unit,
    onOpenGroup: (String) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val isAuto = PolicyDisplay.isAutoGroupType(group.type)
    val isLoadBalance = group.type.equals("load-balance", ignoreCase = true)
    val typeShort = PolicyDisplay.shortTypeLabel(group.type)
    // v0.3.13：内部 provider 占位名（qingyu-sub-* / useProviders 命中）绝不裸展示；
    // 当前选中是嵌套策略组时穿透显示真实末端节点（如「香港节点 → 🇭🇰 Hong Kong 03」）。
    val allPlaceholder = remember(group) { PolicyDisplay.allMembersPlaceholder(group) }
    val resolved = remember(group, groupsById, groupSelections, labels) {
        PolicyDisplay.resolveEffectiveTarget(group, groupsById, groupSelections, labels)
    }
    val selectedMs = nodesByKey[selected]?.ms
    val nestedSelected = groupsById[selected]?.takeIf { it.id != group.id && it.name != group.name }
    val effectiveMs = resolved.leafId?.let { nodesByKey[it]?.ms }
    val shownMs = when {
        allPlaceholder || resolved.unresolved -> null
        nestedSelected != null -> effectiveMs
        else -> selectedMs
    }
    // UI-20 状态点：与 LatencyBadge 同阈值（<120 绿 / <260 黄 / 其余红）；
    // 选中嵌套组或内置项（无延迟）为 accent，空组 / 未命中占位为灰，未测节点为灰。
    val statusColor = when {
        resolved.cycle -> c.warn
        allPlaceholder || group.items.isEmpty() || resolved.unresolved -> c.text3
        shownMs == null -> c.accent
        shownMs <= 0 -> c.text3
        shownMs < 120 -> c.ok
        shownMs < 260 -> c.warn
        else -> c.bad
    }
    val statusText = when {
        resolved.cycle -> PolicyDisplay.CYCLE_LABEL
        allPlaceholder -> "无匹配节点"
        group.items.isEmpty() -> "暂无成员"
        resolved.unresolved -> "无匹配节点"
        nestedSelected != null -> shownMs?.let { latencyText(it, latencyEstimated) } ?: "嵌套组"
        shownMs == null -> "嵌套 / 内置"
        shownMs <= 0 -> "未测"
        else -> latencyText(shownMs, latencyEstimated)
    }
    val summaryCurrent = if (allPlaceholder) PolicyDisplay.UNMATCHED_DETAIL else resolved.display
    // UI-89：删除收进「更多」菜单，不再裸露紧贴编辑按钮（点选后仍走确认弹窗）。
    var moreOpen by remember { mutableStateOf(false) }
    // v0.3.0：圆角箭头 180° 平滑旋转
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "groupChevron",
    )

    GlassGroup(
        modifier = modifier
            // UI-166：这里切勿再加外层尺寸动画（UI-159 曾加，已移除）。
            // 卡片高度只由下方 AnimatedVisibility 的 expand/shrink 一套动画驱动；
            // 外层再套一层尺寸动画会与内层脱节，LazyColumn item 测量高度跟不上，
            // 收起时下方留 200~300dp 黑色断层、展开时被下一张卡片压盖重叠。
            .padding(bottom = 10.dp)
            .then(
                if (highlighted) {
                    Modifier.border(1.5.dp, c.accent, RoundedCornerShape(20.dp))
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 透明底透出液态玻璃卡片，展开态叠轻柔 accentSoft
                .background(if (expanded) c.accentSoft else Color.Transparent)
                .qyNoRippleClickable {
                    haptics.tick()
                    onToggleExpand()
                }
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // UI-20：清晰状态灯（选中节点延迟健康度）
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor),
            )
            Spacer(Modifier.width(10.dp))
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
                    ModePill(text = typeShort, isRoot = isAuto)
                }
                Spacer(Modifier.height(3.dp))
                // UI-89 摘要拆两行：第一行当前选中（含嵌套穿透链路，最多两行不截断），
                // 第二行精简为成员数 + 状态，避免长链路把延迟挤出省略号。
                Text(
                    text = when {
                        isLoadBalance -> "自动均衡 · ${group.items.size} 个可用节点轮询/分流"
                        isAuto -> "自动命中：$summaryCurrent"
                        else -> "当前：$summaryCurrent"
                    },
                    color = c.text2,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${group.items.size} 个成员 · $statusText",
                    color = c.text3,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (sortMode && !expanded) {
                Spacer(Modifier.width(6.dp))
                SmallArrow("↑", onMoveUp, enabled = canMoveUp)
                Spacer(Modifier.width(6.dp))
                SmallArrow("↓", onMoveDown, enabled = canMoveDown)
                Spacer(Modifier.width(6.dp))
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = if (expanded) c.accent else c.text3,
                modifier = Modifier
                    .width(24.dp)
                    .height(24.dp)
                    .rotate(chevronRotation),
            )
        }

        // POL-92B：展开区带 expandVertically / shrinkVertically 过渡，不再硬切。
        // UI-166：手风琴唯一的尺寸动画源。expand/shrink 显式 clip = true，
        // LazyColumn item 高度随动画逐帧同步，下方卡片跟着让位/回收，不留黑洞
        // 也不重叠；modifier 与内层 Column 的 clipToBounds() 再兜一层绘制裁剪，
        // 动画中间帧内容绝不画到卡片边界外。LazyColumn 两处 items 均已用
        // "group_${group.id}" 稳定 key；辅助分组区为整段插入/移除、无尺寸
        // 动画，本页无其他同类双重动画风险。
        AnimatedVisibility(
            visible = expanded,
            modifier = Modifier.clipToBounds(),
            enter = expandVertically(
                animationSpec = tween(durationMillis = 280),
                clip = true,
            ) + fadeIn(animationSpec = tween(durationMillis = 280)),
            exit = shrinkVertically(
                animationSpec = tween(durationMillis = 220),
                clip = true,
            ) + fadeOut(animationSpec = tween(durationMillis = 180)),
        ) {
          Column(modifier = Modifier.fillMaxWidth().clipToBounds()) {
            HorizontalDivider(thickness = 0.5.dp, color = c.line)
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                // 按手动 vs 自动策略展示清晰引导文案，避免自动组误导用户以为可点选。
                // UI-171：当前命中/已选只在顶部摘要与成员卡各说一遍，这里不再括号重复。
                // UI-174：手动组不再挂啰嗦提示行；自动组保留不可手切的必要说明。
                if (isAuto) {
                    Text(
                        text = if (isLoadBalance) {
                            "自动策略 · 由内核按算法分发流量，不可手动切换"
                        } else {
                            "自动策略 · 由内核自动择优，不可手动切换"
                        },
                        color = c.text3,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (allPlaceholder) {
                    // 组内成员全是未命中的内部 provider 占位名：清晰提示，不裸露内部 id、不可点选
                    Text(
                        text = "${PolicyDisplay.UNMATCHED_DETAIL}：当前配置里没有节点命中该策略组的筛选规则，请检查订阅节点或 filter。",
                        color = c.text3,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                    )
                } else {
                    // UI-89：成员整行展示——名称（最多两行）+ 协议标签 + 延迟徽标（估算标「估」）；
                    // 嵌套策略组成员穿透显示最终落点节点 + 其延迟，不再只有光秃秃的名称 chip。
                    group.items.forEach { memberId ->
                        val placeholder = PolicyDisplay.isInternalProviderPlaceholder(memberId, group)
                        val nestedMember = groupsById[memberId]?.takeIf { it.id != group.id && it.name != group.name }
                        val node = if (nestedMember == null) nodesByKey[memberId] else null
                        val nestedTarget = nestedMember?.let {
                            PolicyDisplay.resolveEffectiveTarget(it, groupsById, groupSelections, labels)
                        }
                        val leafNode = nestedTarget?.leafId?.let { nodesByKey[it] }
                        val leafLabel = nestedTarget?.let { t ->
                            when {
                                t.cycle -> PolicyDisplay.CYCLE_LABEL
                                t.unresolved -> PolicyDisplay.UNMATCHED_SHORT
                                else -> t.leafId?.let { labels[it]?.takeIf { n -> n.isNotBlank() } ?: it }
                                    ?: t.display
                            }
                        }
                        MemberChip(
                            label = PolicyDisplay.memberLabel(memberId, group, labels),
                            subtitle = nestedMember?.let {
                                "落点：${leafLabel.orEmpty()}" +
                                    (leafNode?.proto?.takeIf { proto -> proto.isNotBlank() && !leafNode.builtin }
                                        ?.let { proto -> " · $proto" } ?: "")
                            },
                            protoLabel = when {
                                placeholder -> null
                                nestedMember != null -> Defaults.groupTypeLabels[nestedMember.type]
                                    ?.substringBefore(" ·") ?: nestedMember.type
                                node != null -> node.proto.takeIf { it.isNotBlank() }
                                else -> null
                            },
                            ms = when {
                                placeholder -> null
                                nestedMember != null -> leafNode?.takeIf { !it.builtin }?.ms
                                node != null && !node.builtin -> node.ms
                                else -> null
                            },
                            showUntested = !placeholder &&
                                ((nestedMember != null && leafNode != null && !leafNode.builtin) ||
                                    (node != null && !node.builtin)),
                            estimated = latencyEstimated,
                            selected = !isLoadBalance && PolicyDisplay.matchesSelection(memberId, selected, labels),
                            readOnlyAuto = isAuto,
                            // UI-171：自动组不可点选切换，但点嵌套成员卡（或右侧「›」）
                            // 仍跳往目标组，替代原先重复落点的粉字跳转行。
                            enabled = !placeholder && (!isAuto || nestedMember != null),
                            trailingOpen = nestedMember?.let { { onOpenGroup(memberId) } },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                            onClick = {
                                when {
                                    !isAuto -> {
                                        haptics.confirm()
                                        onSelectItem(group.id, memberId)
                                    }
                                    nestedMember != null -> {
                                        haptics.tick()
                                        onOpenGroup(memberId)
                                    }
                                }
                            },
                        )
                    }
                }

                // UI-171：原「嵌套策略组 · 落点…」粉字跳转行与顶部摘要、成员卡
                // 重复同一落点，已删除；跳往嵌套组改由成员卡点击 / 右侧「›」承担。
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TopActionButton(text = "编辑策略组", onClick = onEdit)
                    Spacer(Modifier.weight(1f))
                    // UI-89：删除区隔——收进「更多」菜单，与编辑按钮拉开距离防误触；
                    // 菜单里点「删除策略组」后仍弹确认弹窗（pendingDelete），不会直接删。
                    Box {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .qyNoRippleClickable {
                                    haptics.tick()
                                    moreOpen = true
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = "更多操作",
                                tint = c.text2,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(2.dp))
                            Text(
                                text = "更多",
                                color = c.text2,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        DropdownMenu(
                            expanded = moreOpen,
                            onDismissRequest = { moreOpen = false },
                            containerColor = c.surface,
                        ) {
                            DropdownMenuItem(
                                text = { Text(text = "删除策略组", color = c.bad, fontSize = 14.sp) },
                                onClick = {
                                    moreOpen = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }
          }
        }
    }
}

/** UI-89：延迟文案——估算值带「估」前缀，与实测明确区分。 */
private fun latencyText(ms: Int, estimated: Boolean): String = when {
    // UI-174：未测速（ms<=0）只说「未测」，绝不拼出假「估 0 ms」。
    ms <= 0 -> "未测"
    estimated -> "估 $ms ms"
    else -> "$ms ms"
}

/** UI-89：成员行延迟徽标——复用全仓 LatencyBadge（估算标「估」、未测为灰），无延迟信息时不占位。 */
@Composable
private fun MemberLatencyBadge(ms: Int?, estimated: Boolean, showUntested: Boolean) {
    if ((ms == null || ms <= 0) && !showUntested) return
    LatencyBadge(ms = ms ?: 0, isEstimated = estimated)
}

/**
 * UI-89 成员行：名称（最多两行）+ 嵌套落点副标题 + 协议标签 + 延迟徽标；
 * 成员是嵌套策略组时右侧「›」跳转展开该组（v0.3.13）。
 */
@Composable
private fun MemberChip(
    label: String,
    subtitle: String? = null,
    protoLabel: String? = null,
    ms: Int? = null,
    showUntested: Boolean = false,
    estimated: Boolean = false,
    selected: Boolean,
    readOnlyAuto: Boolean = false,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailingOpen: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(
                when {
                    selected && readOnlyAuto -> c.okSoft
                    selected -> c.accentSoft
                    else -> c.surface2.copy(alpha = if (c.isDark) 0.55f else 0.72f)
                }
            )
            .border(
                0.5.dp,
                when {
                    selected && readOnlyAuto -> c.ok.copy(alpha = 0.5f)
                    selected -> c.accent
                    else -> c.line
                },
                shape,
            )
            .then(if (enabled) Modifier.qyNoRippleClickable { onClick() } else Modifier)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = when {
                    selected && readOnlyAuto -> "● $label"
                    selected -> "✓ $label"
                    else -> label
                },
                color = when {
                    !enabled && !readOnlyAuto -> c.text3
                    selected && readOnlyAuto -> c.ok
                    selected -> c.accent
                    else -> c.text
                },
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = c.text2,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!protoLabel.isNullOrBlank()) {
            Spacer(Modifier.width(6.dp))
            Tag(text = protoLabel)
        }
        Spacer(Modifier.width(6.dp))
        MemberLatencyBadge(ms = ms, estimated = estimated, showUntested = showUntested)
        // v0.3.13：成员是嵌套策略组时，右侧轻量「›」跳转按钮（点击展开并滚到该组）
        if (trailingOpen != null) {
            Text(
                text = "›",
                color = if (selected) c.accent else c.text2,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .qyNoRippleClickable { trailingOpen() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * v0.3.0：策略组完整编辑页（全屏 Dialog）：名称、类型、Test-URL、interval / tolerance / maxTimeout、
 * 负载均衡算法、SSID 映射、成员多选（内置 / 节点 / 策略组分组）+ 配置文本预览（从展开卡片移到这里）。
 */
/**
 * UI-174：编辑页字段行——左标题 + 右值分组列表式排布，不再用描边输入框；
 * 值区为无边框 BasicTextField，分隔线区分行，深/浅底色下均可读。
 */
@Composable
private fun EditorFieldRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    singleLine: Boolean = true,
    minLines: Int = 1,
    showDivider: Boolean = true,
) {
    val c = LocalQyColors.current
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                color = c.text2,
                fontSize = 13.sp,
                modifier = Modifier.width(104.dp),
            )
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                minLines = minLines,
                textStyle = TextStyle(fontSize = 14.sp, color = c.text),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.weight(1f),
                decorationBox = { innerTextField ->
                    Box {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(text = placeholder, color = c.text3, fontSize = 13.sp)
                        }
                        innerTextField()
                    }
                },
            )
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = c.line)
        }
    }
}

/**
 * v0.3.0：策略组完整编辑页（全屏 Dialog）：名称、类型、Test-URL、interval / tolerance / maxTimeout、
 * 负载均衡算法、SSID 映射、成员多选（内置 / 节点 / 策略组分组）+ 配置文本预览（从展开卡片移到这里）。
 * UI-174：同一编辑页兼作一步新建（title =「新建策略组」）；底色改全不透明，
 * 背后策略列表不再穿透成鬼影；只留右上角保存，删底部重复大按钮。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupEditScreen(
    state: AppState,
    group: ProxyGroup,
    labels: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: (ProxyGroup) -> Unit,
    title: String = "编辑策略组",
) {
    val c = LocalQyColors.current
    var draft by remember(group.id) { mutableStateOf(group) }
    var nameError by remember(group.id) { mutableStateOf("") }
    var memberSearch by remember(group.id) { mutableStateOf("") }
    var collapsedMemberGroups by remember(group.id) { mutableStateOf<Set<String>>(emptySet()) }
    val memberOptions = remember(state.nodes, state.groups, group.id) { buildMemberOptions(state, group.id) }
    val previewText = remember(draft, labels) { YamlExporter.buildGroupConfigText(draft, labels) }
    val needsUrl = draft.type in setOf("url-test", "fallback", "load-balance")
    // UI-174 成员选择：搜索过滤 + 已选置顶（按已选顺序）+ 分组折叠（折叠组不进列表）。
    val memberGroupNames = remember(memberOptions) { memberOptions.map { it.group }.distinct() }
    val displayMemberOptions = remember(memberOptions, draft.items, memberSearch, collapsedMemberGroups) {
        val mq = memberSearch.trim().lowercase()
        fun matches(opt: PolicyMemberOption): Boolean =
            mq.isEmpty() || opt.title.lowercase().contains(mq) || opt.sub.lowercase().contains(mq)
        val selectedSet = draft.items.toSet()
        val pinned = draft.items.mapNotNull { id -> memberOptions.firstOrNull { it.id == id } }
            .filter { matches(it) }
            .map { it.copy(group = "已选置顶") }
        val rest = memberOptions.filter {
            it.id !in selectedSet && it.group !in collapsedMemberGroups && matches(it)
        }
        pinned + rest
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                // UI-174：不透底——深色 c.bg / 浅色 c.bg 均为全不透明实色，
                // 杜绝背后列表穿透；内层 GlassGroup 只在这层实底上叠玻璃质感。
                .background(c.bg)
                // UI-159：编辑页多输入框，imePadding 避让软键盘（Dialog 已设
                // decorFitsSystemWindows=false 收到 IME insets，与 PolicyPicker 同口径；
                // statusBars/navigationBarsPadding 补回系统栏避让）。
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp),
        ) {
            QyTopBar(
                title = title,
                onBack = onDismiss,
                actions = {
                    TopActionButton(
                        text = "保存",
                        onClick = {
                            if (draft.name.isBlank()) {
                                nameError = "策略组名称不能为空"
                            } else {
                                onSave(draft.copy(name = draft.name.trim()))
                            }
                        },
                        primary = true,
                    )
                },
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
            ) {
                GlassGroup {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                        EditorFieldRow(
                            label = "名称（必填）",
                            value = draft.name,
                            onValueChange = {
                                draft = draft.copy(name = it)
                                if (it.isNotBlank()) nameError = ""
                            },
                            placeholder = "如：香港时延优选",
                        )
                        if (nameError.isNotEmpty()) {
                            Text(
                                text = nameError,
                                color = c.bad,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "策略类型",
                                color = c.text2,
                                fontSize = 13.sp,
                                modifier = Modifier.width(104.dp),
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                GroupTypes.forEach { t ->
                                    PillChip(
                                        text = GroupTypeLabels[t] ?: t,
                                        selected = draft.type == t,
                                        onClick = { draft = draft.copy(type = t) },
                                    )
                                }
                            }
                        }
                        Text(
                            text = GroupTypeDescriptions[draft.type] ?: "",
                            color = c.text3,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(start = 104.dp, bottom = 10.dp),
                        )
                        if (needsUrl) {
                            HorizontalDivider(thickness = 0.5.dp, color = c.line)
                            EditorFieldRow(
                                label = "测速地址",
                                value = draft.url,
                                onValueChange = { draft = draft.copy(url = it) },
                                placeholder = "https://example.com/generate_204",
                            )
                            EditorFieldRow(
                                label = "测试间隔（秒）",
                                value = draft.interval.toString(),
                                onValueChange = { t -> t.toIntOrNull()?.let { draft = draft.copy(interval = it) } },
                            )
                            EditorFieldRow(
                                label = "最大超时（ms）",
                                value = draft.maxTimeout.toString(),
                                onValueChange = { t -> t.toIntOrNull()?.let { draft = draft.copy(maxTimeout = it) } },
                                showDivider = draft.type == "url-test",
                            )
                            if (draft.type == "url-test") {
                                EditorFieldRow(
                                    label = "容差（ms）",
                                    value = draft.tolerance.toString(),
                                    onValueChange = { t -> t.toIntOrNull()?.let { draft = draft.copy(tolerance = it) } },
                                    showDivider = false,
                                )
                            }
                        }
                        if (draft.type == "load-balance") {
                            HorizontalDivider(thickness = 0.5.dp, color = c.line)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "均衡算法",
                                    color = c.text2,
                                    fontSize = 13.sp,
                                    modifier = Modifier.width(104.dp),
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    LoadBalanceAlgorithms.forEach { a ->
                                        PillChip(text = a, selected = draft.algorithm == a, onClick = { draft = draft.copy(algorithm = a) })
                                    }
                                }
                            }
                            Text(
                                text = "PCC 会让相同主机名的请求锁定同一节点；Round-Robin / Random 轮询 / 随机选择子策略。",
                                color = c.text3,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.padding(start = 104.dp, bottom = 10.dp),
                            )
                        }
                        if (draft.type == "ssid") {
                            HorizontalDivider(thickness = 0.5.dp, color = c.line)
                            EditorFieldRow(
                                label = "默认成员",
                                value = draft.ssid.default,
                                onValueChange = { draft = draft.copy(ssid = draft.ssid.copy(default = it)) },
                                placeholder = "成员 id，如 us2",
                            )
                            EditorFieldRow(
                                label = "蜂窝成员",
                                value = draft.ssid.cellular,
                                onValueChange = { draft = draft.copy(ssid = draft.ssid.copy(cellular = it)) },
                                placeholder = "成员 id，如 hk1",
                            )
                            EditorFieldRow(
                                label = "Wi-Fi 映射",
                                value = draft.ssid.wifi,
                                onValueChange = { draft = draft.copy(ssid = draft.ssid.copy(wifi = it)) },
                                placeholder = "每行 SSID=成员 id",
                                singleLine = false,
                                minLines = 2,
                                showDivider = false,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    text = "成员（点选加入 / 移除，顺序即策略组优先级）",
                    color = c.text2,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
                GlassGroup {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        EditorFieldRow(
                            label = "搜索成员",
                            value = memberSearch,
                            onValueChange = { memberSearch = it },
                            placeholder = "按名称搜索",
                        )
                        Spacer(Modifier.height(8.dp))
                        // UI-174：分组折叠开关——点 chip 展开 / 收起对应分组。
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            memberGroupNames.forEach { groupName ->
                                val collapsed = groupName in collapsedMemberGroups
                                val count = memberOptions.count { it.group == groupName }
                                PillChip(
                                    text = "$groupName ($count) ${if (collapsed) "▸" else "▾"}",
                                    selected = !collapsed,
                                    onClick = {
                                        collapsedMemberGroups =
                                            if (collapsed) collapsedMemberGroups - groupName
                                            else collapsedMemberGroups + groupName
                                    },
                                )
                            }
                        }
                        if (draft.items.isNotEmpty()) {
                            Text(
                                text = "已选 ${draft.items.size} 个：" + draft.items.joinToString("、") { labels[it] ?: it },
                                color = c.text3,
                                fontSize = 11.5.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        if (displayMemberOptions.isEmpty()) {
                            Text(
                                text = if (memberSearch.isNotBlank()) {
                                    "没有匹配「$memberSearch」的成员"
                                } else {
                                    "暂无可显示成员（分组已折叠或暂无候选）"
                                },
                                color = c.text3,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        } else {
                            PolicyMemberPicker(
                                options = displayMemberOptions,
                                selected = draft.items,
                                onToggle = { id ->
                                    val next = if (id in draft.items) draft.items - id else draft.items + id
                                    draft = draft.copy(items = next)
                                },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    text = "配置文本（Loon 草案 · 只读预览）",
                    color = c.text2,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
                GlassGroup {
                    SelectionContainer {
                        Text(
                            text = previewText,
                            color = c.text2,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                // UI-174：底部重复「保存策略组」大按钮已删除，仅右上角保存。
            }
        }
    }
}

private fun groupHint(type: String): String = when (type.lowercase()) {
    "load-balance" -> "内核按算法自动分流 · 不支持手动点选"
    "url-test", "fallback" -> "内核按测速自动择优 · 绿点为当前命中（只读）"
    "ssid" -> "按当前 Wi-Fi / 蜂窝网络自动切换"
    "relay" -> "按顺序链式转发流量 · 不支持手动点选"
    else -> "点击下方任一节点即可手动切换"
}
