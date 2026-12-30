package cc.tanin.qingyu.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.CoreProfileInfo
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.SubItem
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.LatencyBadge
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyProgress
import cc.tanin.qingyu.ui.components.QyPullRefreshBox
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SettingsGroupRow
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors

private fun matchesNode(n: NodeItem, q: String): Boolean =
    q.isEmpty() || n.name.lowercase().contains(q) || n.code.lowercase().contains(q) ||
        n.proto.lowercase().contains(q) || n.host.lowercase().contains(q)

/**
 * UI-51：按延迟排序时 ms <= 0 表示未测 / 超时 / 失效，必须排到末尾，
 * 不能因 0 最小而排到最顶。ms > 0 按延迟升序，同延迟（及未测组内）按 name 稳定排序。
 */
private fun List<NodeItem>.sortedByLatency(connected: Boolean): List<NodeItem> =
    // UI-105：未连接时 ms 只是估算，不参与延迟排序（保持原顺序）；已连接时
    // ms <= 0（未测/超时/失败）沉底，实测值升序，同延迟按 name 稳定排序。
    if (!connected) this
    else sortedWith(compareBy({ if (it.ms <= 0) Int.MAX_VALUE else it.ms }, { it.name }))

private val SubIntervals = listOf("6h", "12h", "24h", "手动")

/**
 * UI-32：折叠状态 Set<String> 的保存器——以 List<String> 存入 savedInstanceState，
 * 配置变更 / 后台杀进程重建后恢复，避免折叠态丢失全部展开。
 */
private val StringSetSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() },
)

/**
 * UI-20：节点页高级分层——订阅源 / 本地为一级折叠，地区（NodeItem.code）为二级折叠。
 * [code] 为空表示平铺段（延迟排序时保持全局排序，不按地区重排，不改变既有排序逻辑）。
 */
private data class RegionSection(
    val code: String,
    val key: String,
    val all: List<NodeItem>,
    val visible: List<NodeItem>,
    val expanded: Boolean,
)

private fun regionSections(
    prefix: String,
    nodes: List<NodeItem>,
    flat: Boolean,
    forceExpand: Boolean,
    collapsedKeys: Set<String>,
): List<RegionSection> {
    if (flat) {
        return if (nodes.isEmpty()) emptyList()
        else listOf(RegionSection(code = "", key = prefix, all = nodes, visible = nodes, expanded = true))
    }
    return nodes.groupBy { it.code.ifBlank { "其他" } }.map { (code, regionNodes) ->
        val key = "${prefix}_$code"
        val expanded = forceExpand || key !in collapsedKeys
        RegionSection(
            code = code,
            key = key,
            all = regionNodes,
            visible = if (expanded) regionNodes else emptyList(),
            expanded = expanded,
        )
    }
}

/**
 * NODE-63：订阅 URL 默认打码——只保留 scheme 与 host，隐去 userinfo、路径与查询串
 * （token 通常藏在路径段或 query 里）。非 URL 形态一律全打码，不回显任何片段。
 */
private fun maskedSubUrl(url: String): String {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return ""
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return "••••••"
    val scheme = trimmed.substring(0, schemeEnd)
    val rest = trimmed.substring(schemeEnd + 3)
    val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
    val host = authority.substringAfterLast('@')
    if (host.isEmpty()) return "$scheme://••••••"
    val hasSensitiveTail = rest.length > authority.length
    return if (hasSensitiveTail) "$scheme://$host/••••••" else "$scheme://$host"
}

/**
 * UI-88：节点 host:port 默认脱敏——只保留首段与端口，其余打码，
 * 避免截图 / 旁观时直接暴露完整服务器地址；点按元信息行可切换明文。
 */
private fun maskedHostPort(host: String): String {
    val trimmed = host.trim()
    if (trimmed.isEmpty()) return "••••••"
    val authority = trimmed.substringAfter("://", trimmed)
        .substringAfterLast('@')
        .takeWhile { it != '/' && it != '?' && it != '#' }
    if (authority.isEmpty()) return "••••••"
    val port = authority.substringAfterLast(':', "")
    val hasPort = port.isNotEmpty() && port.all { it.isDigit() } && authority.contains(':')
    val hostPart = if (hasPort) authority.dropLast(port.length + 1) else authority
    val first = hostPart.substringBefore('.')
    val masked = when {
        hostPart.contains('.') -> "$first.••••••"
        first.length > 2 -> "${first.take(2)}••••••"
        else -> "••••••"
    }
    return if (hasPort) "$masked:$port" else masked
}

/**
 * UI-88：最快延迟摘要口径与首页一致——未连接时数值只是本地估算，
 * 必须标「估算 · 最快 ~Xms」，无数值时写「未测速」，不冒充真实测速。
 */
private fun bestLatencyLabel(bestMs: Int?, connected: Boolean): String = when {
    bestMs == null -> "未测速"
    connected -> "最快 $bestMs ms"
    else -> "估算 · 最快 ~${bestMs}ms"
}

/** 地区代码 → 中文名（仅常见代码，未知代码原样显示）。 */
private fun regionLabel(code: String): String = when (code.uppercase()) {
    "HK" -> "香港"
    "TW" -> "台湾"
    "JP" -> "日本"
    "SG" -> "新加坡"
    "KR" -> "韩国"
    "US" -> "美国"
    "GB", "UK" -> "英国"
    "DE" -> "德国"
    "FR" -> "法国"
    "AU" -> "澳大利亚"
    "CA" -> "加拿大"
    "IN" -> "印度"
    else -> code
}

/** 状态点颜色：与 LatencyBadge 同阈值（<120 绿 / <260 黄 / 其余红），未测 / 估算为灰。 */
@Composable
private fun latencyDotColor(ms: Int?, estimated: Boolean = false): Color {
    val c = LocalQyColors.current
    return when {
        estimated || ms == null || ms <= 0 -> c.text3
        ms < 120 -> c.ok
        ms < 260 -> c.warn
        else -> c.bad
    }
}

@Composable
fun NodesScreen(
    state: AppState,
    onRefreshSubs: () -> Unit,
    onUpdateSub: (String) -> Unit = {},
    onAddSub: (String, String, String, Double, Double, String) -> Unit,
    onDeleteSub: (String) -> Unit,
    onGoUriImport: () -> Unit,
    onGoYaml: () -> Unit,
    onGoImportYaml: () -> Unit,
    onToggleFilter: (String) -> Unit,
    onToggleChain: (String) -> Unit,
    onAddNode: (NodeItem) -> Unit,
    onUpdateNode: (NodeItem) -> Unit,
    onDeleteNode: (String) -> Unit,
    onSelectNode: (String) -> Unit = {},
    onTestLatency: (String) -> Unit,
    onTestAll: () -> Unit,
    coreProfileInfo: CoreProfileInfo? = null,
    testNotice: String? = null,
    onDismissTestNotice: () -> Unit = {},
    isRefreshing: Boolean = false,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    var search by remember { mutableStateOf("") }
    var sortByLatency by remember { mutableStateOf(false) }
    var showAddSub by remember { mutableStateOf(false) }
    var showAddNode by remember { mutableStateOf(false) }
    var editingNode by remember { mutableStateOf<NodeItem?>(null) }
    var pendingDeleteNode by remember { mutableStateOf<NodeItem?>(null) }
    var pendingDeleteSub by remember { mutableStateOf<SubItem?>(null) }
    var showFilters by remember { mutableStateOf(false) }
    // UI-88：顶部横幅可关闭；横幅内容（档案文案 / 测速提示）变化时重新出现，不永久吞掉新提示。
    val bannerKey = (coreProfileInfo?.bannerText ?: "") + "|" + testNotice.orEmpty()
    var bannerDismissed by rememberSaveable(bannerKey) { mutableStateOf(false) }
    var showChains by remember { mutableStateOf(false) }
    // UI-20 分层折叠状态：一级=订阅源 / 本地，二级=地区。搜索时强制展开，保证匹配节点可见。
    // UI-32：折叠集合用 rememberSaveable + StringSetSaver，配置变更 / 进程重建后保留。
    var collapsedSubIds by rememberSaveable(stateSaver = StringSetSaver) {
        mutableStateOf<Set<String>>(emptySet())
    }
    var subCollapseInitialized by rememberSaveable { mutableStateOf(false) }
    var collapsedRegionKeys by rememberSaveable(stateSaver = StringSetSaver) {
        mutableStateOf<Set<String>>(emptySet())
    }
    var localExpanded by rememberSaveable { mutableStateOf(true) }
    var localExpansionInitialized by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.subs) {
        // 首次拿到订阅列表：默认只展开当前订阅（无当前则第一个），其余折叠扫读
        if (!subCollapseInitialized && state.subs.isNotEmpty()) {
            val keepId = state.subs.firstOrNull { it.active }?.id ?: state.subs.first().id
            collapsedSubIds = state.subs.map { it.id }.filter { it != keepId }.toSet()
            subCollapseInitialized = true
        }
        // UI-98：本地节点默认展开/折叠也等真实订阅加载后再初始化——冷启动首帧
        // state.subs 往往还是空列表（DataStore 未读完），若用 LaunchedEffect(Unit)
        // 在首帧就按「无订阅」锁死展开，订阅随后到达也不会再折叠。
        // 无订阅时保持默认展开且不锁死；用户手动切换过则已标记初始化，不再覆盖。
        if (!localExpansionInitialized && state.subs.isNotEmpty()) {
            localExpanded = false
            localExpansionInitialized = true
        }
    }

    // ---- 派生数据全部用 remember 缓存：搜索词 / 延迟排序 / 节点列表不变时，滚动与开关切换不重算 ----
    val q = remember(search) { search.trim().lowercase() }
    val localAll = remember(state.nodes) { state.nodes.filter { it.source == "local" } }
    val localNodes = remember(localAll, q, sortByLatency, state.connected) {
        localAll.filter { matchesNode(it, q) }
            .let { list -> if (sortByLatency) list.sortedByLatency(state.connected) else list }
    }
    val subNodesBySub = remember(state.nodes, state.subs, q, sortByLatency, state.connected) {
        val grouped = state.nodes.filter { it.source == "sub" }.groupBy { it.subId }
        state.subs.associate { sub ->
            val matched = grouped[sub.id].orEmpty().filter { matchesNode(it, q) }
            sub.id to if (sortByLatency) matched.sortedByLatency(state.connected) else matched
        }
    }
    val subTotalCounts = remember(state.nodes, state.subs) {
        val grouped = state.nodes.filter { it.source == "sub" }.groupBy { it.subId }
        state.subs.associate { it.id to grouped[it.id].orEmpty().size }
    }
    // UI-20：每个订阅的已测数 / 最快延迟（折叠头行状态摘要），只在节点变化时重算
    // UI-105：未连接时 ms 只是估算，「已测」计数必须为 0，不得虚报已测数量。
    val subStats = remember(state.nodes, state.subs, state.connected) {
        val grouped = state.nodes.filter { it.source == "sub" }.groupBy { it.subId }
        state.subs.associate { sub ->
            val msList = grouped[sub.id].orEmpty().map { it.ms }.filter { it > 0 }
            sub.id to ((if (state.connected) msList.size else 0) to msList.minOrNull())
        }
    }
    // NODE-63：任一策略组当前选中的成员键（可能是节点 id 或真实节点名），行内标「已选」
    val selectedItemKeys = remember(state.groupSelections) { state.groupSelections.values.toSet() }
    val enabledFilters = remember(state.filters) { state.filters.count { it.on } }
    val enabledChains = remember(state.chains) { state.chains.count { it.on } }

    // UI-105：节点 Tab 首次进入回到顶部，不停留在上次的滚动位置。
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { listState.scrollToItem(0) }

    QyPullRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefreshSubs,
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            QyTopBar(
                title = "节点",
                actions = {
                    TopActionButton(text = "全部更新", onClick = onRefreshSubs)
                    Spacer(Modifier.width(8.dp))
                    TopActionButton(text = "+ 订阅", onClick = { showAddSub = true }, primary = true)
                },
            )
        }

        // v0.3.4：当前内核档案横幅 + 诚实测速提示合并为「至多 1 条」横幅，不再叠两个互相打架的黄框
        if (coreProfileInfo != null && !bannerDismissed) {
            item(key = "core_profile_banner", contentType = "header") {
                CoreProfileBanner(
                    info = coreProfileInfo,
                    notice = testNotice.orEmpty(),
                    onDismissNotice = onDismissTestNotice,
                    onDismiss = { bannerDismissed = true },
                )
            }
        } else if (coreProfileInfo == null && !testNotice.isNullOrBlank()) {
            item(key = "test_notice_card", contentType = "header") {
                TestNoticeCard(text = testNotice.orEmpty(), onDismiss = onDismissTestNotice)
            }
        }

        // 快速入口：节点筛选 / 链式代理
        item(key = "quick_tiles", contentType = "header") {
            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QuickTile(
                        title = "节点筛选",
                        value = "$enabledFilters/${state.filters.size} ›",
                        modifier = Modifier.weight(1f),
                        onClick = { showFilters = true },
                    )
                    QuickTile(
                        title = "链式代理",
                        value = "$enabledChains/${state.chains.size} ›",
                        modifier = Modifier.weight(1f),
                        onClick = { showChains = true },
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        // 导入 Clash YAML（v0.2.2：直接把机场 Clash / Mihomo YAML 作为内核基础配置）
        item(key = "import_yaml_entry", contentType = "header") {
            Column {
                GlassGroup {
                    SettingsGroupRow(
                        title = "导入 Clash YAML",
                        sub = if (state.useCustomYaml && state.customYamlName.isNotBlank()) {
                            "正在使用自定义 YAML：${state.customYamlName}"
                        } else {
                            "从链接下载 / 粘贴 Clash YAML，直接跑真实机场配置"
                        },
                        icon = Icons.Rounded.Description,
                        iconStart = Color(0xFF5AC8FA),
                        iconEnd = Color(0xFF0A84FF),
                        showChevron = true,
                        showDivider = false,
                        trailing = if (state.useCustomYaml) {
                            { Tag(text = "已启用", kind = "ok") }
                        } else null,
                        onClick = onGoImportYaml,
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        // 搜索 / 排序 / 测速
        item(key = "search_row", contentType = "header") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    QyField(
                        value = search,
                        onValueChange = { search = it },
                        label = "搜索节点 / 地区 / 协议",
                        placeholder = "如 HK、Hysteria2",
                        modifier = Modifier.weight(1f),
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "搜索",
                                tint = c.text3,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    TopActionButton(
                        text = if (sortByLatency) "延迟↑" else "默认排序",
                        onClick = { sortByLatency = !sortByLatency },
                    )
                    Spacer(Modifier.width(8.dp))
                    TopActionButton(text = "测速", onClick = {
                        haptics.confirm()
                        onTestAll()
                    }, primary = false)
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        // ---------------------------------------------------- 订阅节点
        item(key = "subs_header", contentType = "header") {
            SectionHeader(title = "订阅节点", actionText = "${state.subs.size} 个订阅 · 点卡片折叠")
        }
        if (state.subs.isEmpty()) {
            item(key = "subs_empty", contentType = "header") {
                GlassGroup { EmptyState("暂无订阅，点右上角「+ 订阅」添加") }
            }
        }
        state.subs.forEach { sub ->
            val subNodes = subNodesBySub[sub.id].orEmpty()
            // UI-20：一级折叠=订阅源（默认只展开当前/第一个）；搜索时强制展开
            val subExpanded = q.isNotEmpty() || sub.id !in collapsedSubIds
            // 二级折叠=地区；延迟排序时平铺保持全局排序，不按地区重排
            val sections = if (!subExpanded) emptyList() else regionSections(
                prefix = "sub_${sub.id}",
                nodes = subNodes,
                flat = sortByLatency,
                forceExpand = q.isNotEmpty(),
                collapsedKeys = collapsedRegionKeys,
            )
            val groupCount = 1 + sections.sumOf { (if (it.code.isEmpty()) 0 else 1) + it.visible.size }
            item(key = "sub_head_${sub.id}", contentType = "sub_header") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassGroupItem(index = 0, count = groupCount, colors = c),
                ) {
                    val (testedCount, bestMs) = subStats[sub.id] ?: (0 to null)
                    SubCardHeader(
                        sub = sub,
                        totalNodeCount = subTotalCounts[sub.id] ?: 0,
                        searchActive = q.isNotEmpty(),
                        matchCount = subNodes.size,
                        hasNodes = subNodes.isNotEmpty(),
                        expanded = subExpanded,
                        testedCount = testedCount,
                        bestMs = bestMs,
                        connected = state.connected,
                        onToggleExpand = {
                            haptics.tick()
                            if (q.isEmpty()) {
                                collapsedSubIds = if (sub.id in collapsedSubIds) {
                                    collapsedSubIds - sub.id
                                } else {
                                    collapsedSubIds + sub.id
                                }
                            }
                        },
                        onUpdate = { onUpdateSub(sub.id) },
                        onDelete = { pendingDeleteSub = sub },
                    )
                }
            }
            var nextIndex = 1
            sections.forEach { section ->
                if (section.code.isNotEmpty()) {
                    val regionIndex = nextIndex++
                    item(key = "region_${section.key}", contentType = "region_header") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .glassGroupItem(index = regionIndex, count = groupCount, colors = c),
                        ) {
                            RegionHeader(
                                code = section.code,
                                totalCount = section.all.size,
                                bestMs = section.all.map { it.ms }.filter { it > 0 }.minOrNull(),
                                connected = state.connected,
                                expanded = section.expanded,
                                onToggle = {
                                    haptics.tick()
                                    if (q.isEmpty()) {
                                        collapsedRegionKeys = if (section.key in collapsedRegionKeys) {
                                            collapsedRegionKeys - section.key
                                        } else {
                                            collapsedRegionKeys + section.key
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
                val nodeStart = nextIndex
                nextIndex += section.visible.size
                itemsIndexed(
                    items = section.visible,
                    key = { _, node -> "subnode_${node.id}" },
                    contentType = { _, _ -> "sub_node" },
                ) { index, node ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index = nodeStart + index, count = groupCount, colors = c),
                    ) {
                        NodeRow(
                            node = node,
                            connected = state.connected,
                            showDivider = false,
                            selected = node.id in selectedItemKeys || node.name in selectedItemKeys,
                            onSelect = { onSelectNode(node.id) },
                            onEdit = { editingNode = node },
                            onTest = { onTestLatency(node.id) },
                            onDelete = null,
                        )
                    }
                }
            }
            item(key = "sub_gap_${sub.id}", contentType = "spacer") {
                Spacer(Modifier.height(10.dp))
            }
        }

        // ---------------------------------------------------- 本地节点
        // UI-20：本地节点一级可折叠（有订阅时默认折叠），展开后按地区二级折叠
        val localVisible = q.isNotEmpty() || localExpanded
        val localSections = if (!localVisible) emptyList() else regionSections(
            prefix = "local",
            nodes = localNodes,
            flat = sortByLatency,
            forceExpand = q.isNotEmpty(),
            collapsedKeys = collapsedRegionKeys,
        )
        val localGroupCount = localSections.sumOf { (if (it.code.isEmpty()) 0 else 1) + it.visible.size }
        item(key = "local_header", contentType = "header") {
            val localChevron by animateFloatAsState(
                targetValue = if (localVisible) 180f else 0f,
                animationSpec = tween(durationMillis = 200),
                label = "localChevron",
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // UI-88：本地节点头行与订阅卡同款卡片边框，不再是无边框裸行。
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.surface)
                    .border(0.5.dp, c.line, RoundedCornerShape(16.dp))
                    .clickable {
                        haptics.tick()
                        if (q.isEmpty()) {
                            localExpanded = !localExpanded
                            // UI-98：手动切换即视为已初始化，订阅随后加载不再覆盖用户选择
                            localExpansionInitialized = true
                        }
                    }
                    .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val localBestMs = localAll.map { it.ms }.filter { it > 0 }.minOrNull()
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(latencyDotColor(localBestMs, estimated = !state.connected)),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "本地节点 · ${localAll.size} 个 · " +
                        bestLatencyLabel(localBestMs, state.connected) +
                        if (!localVisible) " · 已折叠" else "",
                    color = c.text2,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "粘贴 URI",
                    color = c.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onGoUriImport() }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (localVisible) "收起本地节点" else "展开本地节点",
                    tint = if (localVisible) c.accent else c.text3,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(localChevron),
                )
            }
        }
        if (localVisible) {
            // 额外的 "+ 节点" 入口行（仅展开时显示，折叠态保持紧凑）
            item(key = "add_node_entry", contentType = "header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TopActionButton(text = "+ 节点", onClick = { showAddNode = true }, primary = true)
                }
            }
            if (localNodes.isEmpty()) {
                item(key = "local_empty", contentType = "header") {
                    GlassGroup {
                        EmptyState(if (q.isNotEmpty()) "没有匹配的本地节点" else "暂无本地节点，点「粘贴 URI」或「+ 节点」添加")
                    }
                }
            } else {
                var localNextIndex = 0
                localSections.forEach { section ->
                    if (section.code.isNotEmpty()) {
                        val regionIndex = localNextIndex++
                        item(key = "region_${section.key}", contentType = "region_header") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .glassGroupItem(index = regionIndex, count = localGroupCount, colors = c),
                            ) {
                                RegionHeader(
                                    code = section.code,
                                    totalCount = section.all.size,
                                    bestMs = section.all.map { it.ms }.filter { it > 0 }.minOrNull(),
                                    connected = state.connected,
                                    expanded = section.expanded,
                                    onToggle = {
                                        haptics.tick()
                                        if (q.isEmpty()) {
                                            collapsedRegionKeys = if (section.key in collapsedRegionKeys) {
                                                collapsedRegionKeys - section.key
                                            } else {
                                                collapsedRegionKeys + section.key
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                    val nodeStart = localNextIndex
                    localNextIndex += section.visible.size
                    itemsIndexed(
                        items = section.visible,
                        key = { _, node -> "localnode_${node.id}" },
                        contentType = { _, _ -> "local_node" },
                    ) { index, node ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .glassGroupItem(index = nodeStart + index, count = localGroupCount, colors = c),
                        ) {
                            NodeRow(
                                node = node,
                                connected = state.connected,
                                showDivider = false,
                                selected = node.id in selectedItemKeys || node.name in selectedItemKeys,
                                onSelect = { onSelectNode(node.id) },
                                onEdit = { editingNode = node },
                                onTest = { onTestLatency(node.id) },
                                onDelete = { pendingDeleteNode = node },
                            )
                        }
                    }
                }
            }
        }

        // ---------------------------------------------------- 配置导出
        item(key = "export_header", contentType = "header") {
            Column {
                Spacer(Modifier.height(12.dp))
                SectionHeader(title = "配置导出")
            }
        }
        item(key = "export_group", contentType = "header") {
            GlassGroup {
                GlassRow(
                    title = "mihomo YAML 配置",
                    sub = "实时预览、复制并导出 .yaml 备份",
                    showChevron = true,
                    showDivider = false,
                    onClick = onGoYaml,
                )
            }
        }
        item(key = "footer_note", contentType = "footer") {
            Column {
                Spacer(Modifier.height(8.dp))
                InfoNote("连接 mihomo 内核后测速为真实延迟（GET /proxies/{node}/delay）；未连接时为按地区估算的本地数值，不代表真实延迟。订阅更新通过 OkHttp 拉取真实链接。下拉可一键更新全部订阅。")
            }
        }
    }
    }

    if (showAddSub) {
        AddSubDialog(
            onDismiss = { showAddSub = false },
            onConfirm = { name, url, interval, used, total, expire ->
                onAddSub(name, url, interval, used, total, expire)
                showAddSub = false
            },
        )
    }

    if (showAddNode) {
        NodeEditDialog(
            initial = null,
            onDismiss = { showAddNode = false },
            onSave = { node ->
                onAddNode(node)
                showAddNode = false
            },
        )
    }

    editingNode?.let { node ->
        NodeEditDialog(
            initial = node,
            onDismiss = { editingNode = null },
            onSave = { updated ->
                onUpdateNode(updated)
                editingNode = null
            },
        )
    }

    pendingDeleteNode?.let { node ->
        ConfirmDialog(
            title = "删除节点",
            message = "确定删除「${node.name}」？会同步从策略组、链路、筛选与规则目标中移除。",
            onConfirm = { onDeleteNode(node.id) },
            onDismiss = { pendingDeleteNode = null },
        )
    }

    pendingDeleteSub?.let { sub ->
        ConfirmDialog(
            title = "删除订阅",
            message = "确定删除「${sub.name}」及其全部订阅节点？",
            onConfirm = { onDeleteSub(sub.id) },
            onDismiss = { pendingDeleteSub = null },
        )
    }

    if (showFilters) {
        FilterChainDialog(
            state = state,
            mode = "filters",
            onToggleFilter = onToggleFilter,
            onToggleChain = onToggleChain,
            onDismiss = { showFilters = false },
        )
    }
    if (showChains) {
        FilterChainDialog(
            state = state,
            mode = "chains",
            onToggleFilter = onToggleFilter,
            onToggleChain = onToggleChain,
            onDismiss = { showChains = false },
        )
    }
}

@Composable
private fun CoreProfileBanner(
    info: CoreProfileInfo,
    notice: String = "",
    onDismissNotice: () -> Unit = {},
    onDismiss: () -> Unit = {},
) {
    val c = LocalQyColors.current
    val hasNotice = notice.isNotBlank()
    val danger = info.listMismatch || info.audit.isEmpty || info.audit.placeholderOnly || hasNotice
    val shape = RoundedCornerShape(16.dp)
    val bg = if (danger) c.warnSoft else c.accentSoft
    val fg = if (danger) c.warn else c.accent
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(shape)
            .background(bg)
            .border(0.5.dp, fg.copy(alpha = 0.35f), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(fg),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = info.bannerText,
                color = c.text,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 17.sp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "✕",
                color = c.text3,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onDismiss() }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
        if (danger && !hasNotice) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = when {
                    info.audit.isEmpty -> "当前档案没有任何节点，开启前会被防呆拦截；请先导入配置或切换到有节点的档案"
                    info.audit.placeholderOnly -> "全部是示例占位节点（example.com / your-server 等），不能真正上网"
                    else -> "节点列表与内核实际加载的档案不一致：测速只对内核里真实存在的节点生效"
                },
                color = c.text2,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
        }
        if (hasNotice) {
            // 诚实测速提示直接并进同一条横幅（不再另起第二个黄框）；文案主语永远是上方「实际加载的档案」
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = notice,
                    color = c.text2,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "知道了",
                    color = c.warn,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onDismissNotice() }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun TestNoticeCard(text: String, onDismiss: () -> Unit) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(shape)
            .background(c.warnSoft)
            .border(0.5.dp, c.warn.copy(alpha = 0.4f), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = c.text,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "知道了",
            color = c.warn,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onDismiss() }
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun QuickTile(title: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(c.surface)
            .border(0.5.dp, c.line, shape)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, color = c.text2, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(text = value, color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** UI-20：地区二级折叠头行——状态点 + 地区 + 节点数 + 最快延迟，紧凑单行。 */
@Composable
private fun RegionHeader(
    code: String,
    totalCount: Int,
    bestMs: Int?,
    connected: Boolean = false,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val c = LocalQyColors.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "regionChevron",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surface2)
            .clickable { onToggle() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(latencyDotColor(bestMs, estimated = !connected)),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${regionLabel(code)} · $totalCount 个",
            color = c.text2,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = bestLatencyLabel(bestMs, connected),
            color = if (bestMs != null && connected) latencyDotColor(bestMs) else c.text3,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = if (expanded) "收起地区" else "展开地区",
            tint = if (expanded) c.accent else c.text3,
            modifier = Modifier
                .size(18.dp)
                .rotate(chevronRotation),
        )
    }
}

/**
 * 订阅卡片头部（无外框，外框与行背景由 LazyColumn 的 glassGroupItem 逐行绘制）。
 * UI-20：整卡头可点按折叠/展开；折叠态只留名称 + 状态摘要一行（隐藏 URL / 流量条），
 * 展开态显示完整信息。更新 / 删除按钮点击不触发折叠（子级 clickable 先消费）。
 */
@Composable
private fun SubCardHeader(
    sub: SubItem,
    totalNodeCount: Int,
    searchActive: Boolean,
    matchCount: Int,
    hasNodes: Boolean,
    expanded: Boolean,
    testedCount: Int,
    bestMs: Int?,
    connected: Boolean = false,
    onToggleExpand: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalQyColors.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "subChevron",
    )
    // NODE-63：订阅 URL 默认打码，点击 URL 或「显示 / 隐藏」切换明文；
    // 用 remember 而非 rememberSaveable，重建后回到打码态。
    var urlRevealed by remember(sub.id) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .clickable { onToggleExpand() }
            .padding(
                start = 14.dp,
                end = 14.dp,
                top = 12.dp,
                bottom = if (expanded && hasNodes) 8.dp else 12.dp,
            ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(latencyDotColor(bestMs, estimated = !connected)),
            )
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = sub.name,
                        color = c.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (sub.active) {
                        Spacer(Modifier.width(6.dp))
                        Tag(text = "当前", kind = "sub")
                    }
                }
                // UI-98：订阅卡展开区（URL / 流量详情）用 AnimatedVisibility 过渡，
                // 节点行仍是 LazyColumn 分项以保留回收，不整卡塞进单个 item。
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically(),
                    exit = shrinkVertically(),
                ) {
                    Column {
                        Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (urlRevealed) sub.url else maskedSubUrl(sub.url),
                            color = c.text3,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { urlRevealed = !urlRevealed }
                                .padding(vertical = 2.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (urlRevealed) "隐藏" else "显示",
                            color = c.accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { urlRevealed = !urlRevealed }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    }
                }
            }
            TopActionButton(text = "更新", onClick = onUpdate)
            // UI-88：危险删除与更新 / 展开拉开间距（≥16dp），删除仍走二次确认弹窗，防误触。
            Spacer(Modifier.width(16.dp))
            Text(
                text = "✕",
                color = c.bad,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onDelete() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
            Spacer(Modifier.width(12.dp))
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "收起订阅" else "展开订阅",
                tint = if (expanded) c.accent else c.text3,
                modifier = Modifier
                    .size(22.dp)
                    .rotate(chevronRotation),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(),
            exit = shrinkVertically(),
        ) {
            Column {
                Spacer(Modifier.height(10.dp))
            if (sub.totalGb > 0) {
                QyProgress(fraction = (sub.usedGb / sub.totalGb).toFloat().coerceIn(0f, 1f))
                Spacer(Modifier.height(6.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    // UI-88：流量未知（未填 / 订阅未提供）如实写未知，不再展示假 0/100。
                    text = if (sub.totalGb > 0) {
                        "已用 ${"%.1f".format(sub.usedGb)} / ${"%.0f".format(sub.totalGb)} GB"
                    } else {
                        "流量未知"
                    },
                    color = c.text2,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "到期 ${sub.expire.ifBlank { "未知" }}",
                    color = c.text2,
                    fontSize = 12.sp,
                )
            }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            // UI-98：折叠态摘要精简为「N 节点 · 已用 X/Y GB」（流量未知如实写未知），
            // 不再塞自动更新/已测/最快延迟一长串被 maxLines=1 硬截断；允许换行完整显示。
            text = if (!expanded) {
                "$totalNodeCount 个节点 · " + if (sub.totalGb > 0) {
                    "已用 ${"%.1f".format(sub.usedGb)} / ${"%.0f".format(sub.totalGb)} GB"
                } else {
                    "流量未知"
                }
            } else {
                "自动更新 · ${sub.interval} · $totalNodeCount 个节点" +
                    (if (searchActive) "（匹配 $matchCount 个）" else "") +
                    (if (connected) " · 已测 $testedCount" else "") +
                    " · " + bestLatencyLabel(bestMs, connected)
            },
            color = c.text3,
            fontSize = 11.5.sp,
            // UI-105：摘要副文允许换行完整显示，不用 maxLines=1 硬截断。
            lineHeight = 15.sp,
            softWrap = true,
        )
    }
}

/**
 * UI-20 紧凑单行：状态点 + 名称 + 弱化元信息（地区 · 协议 · 主机，text3 小字）+ 延迟徽标。
 * 已按订阅源/地区分组，行内不再重复「订阅/本地」标签；未测徽标降透明度弱化，
 * 已测延迟保持完整视觉层级。
 * NODE-63：点行一键切换到该节点（onSelect），编辑改为独立「编辑」入口，两者不冲突；
 * 点徽标测速不变。已被任一策略组选中时名称旁标「已选」。
 */
@Composable
private fun NodeRow(
    node: NodeItem,
    connected: Boolean = false,
    showDivider: Boolean,
    selected: Boolean = false,
    onSelect: () -> Unit = {},
    onEdit: () -> Unit,
    onTest: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val rejected = node.policy.startsWith("REJECT")
    // UI-88：host:port 默认脱敏，点按元信息行切换明文；remember 而非 saveable，重建回打码态。
    var hostRevealed by remember(node.id) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    haptics.confirm()
                    onSelect()
                }
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(
                        if (rejected) c.bad
                        else latencyDotColor(node.ms.takeIf { it > 0 }, estimated = !connected)
                    ),
            )
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = node.name,
                        color = if (selected) c.accent else c.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (selected) {
                        Spacer(Modifier.width(6.dp))
                        Tag(text = "已选", kind = "sub")
                    }
                }
                Spacer(Modifier.height(1.dp))
                Text(
                    text = "${node.code} · ${node.proto} · " +
                        (if (hostRevealed) node.host else maskedHostPort(node.host)) +
                        (if (hostRevealed) " · 隐藏" else " · 显示"),
                    color = c.text3,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { hostRevealed = !hostRevealed }
                        .padding(vertical = 2.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "编辑",
                color = c.accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onEdit() }
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            )
            Spacer(Modifier.width(4.dp))
            Box(modifier = Modifier.alpha(if (node.ms > 0 || rejected) 1f else 0.55f)) {
                // UI-105：未连接时延迟只是估算，pill 统一虚线灰底带「估」（同策略页 UI-89）。
                LatencyBadge(ms = node.ms, rejected = rejected, isEstimated = !connected, onClick = {
                    haptics.confirm()
                    onTest()
                })
            }
            if (onDelete != null) {
                // UI-88：危险删除与测速徽标拉开间距，删除仍走二次确认弹窗。
                Spacer(Modifier.width(16.dp))
                Text(
                    text = "✕",
                    color = c.bad,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onDelete() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
        if (showDivider) HorizontalDivider(thickness = 0.5.dp, color = c.line)
    }
}

@Composable
private fun AddSubDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, Double, Double, String) -> Unit,
) {
    val c = LocalQyColors.current
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var interval by remember { mutableStateOf("24h") }
    // UI-88：不再预填假流量 0/100 与假到期日，留空表示未知。
    var used by remember { mutableStateOf("") }
    var total by remember { mutableStateOf("") }
    var expire by remember { mutableStateOf("") }
    val canSubmit = name.isNotBlank() && url.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "添加订阅", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                QyField(value = name, onValueChange = { name = it }, label = "订阅名称", placeholder = "如：备用机场")
                Spacer(Modifier.height(10.dp))
                QyField(value = url, onValueChange = { url = it }, label = "订阅链接（mihomo YAML / Loon 订阅）", placeholder = "https://...")
                if (!canSubmit) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "订阅名称和链接不能为空，填写后才能添加",
                        color = c.bad,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(text = "自动更新周期", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SubIntervals.forEach { i -> PillChip(text = i, selected = interval == i, onClick = { interval = i }) }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QyField(value = used, onValueChange = { used = it }, label = "已用流量（GB）", placeholder = "留空为未知", modifier = Modifier.weight(1f))
                    QyField(value = total, onValueChange = { total = it }, label = "总流量（GB）", placeholder = "留空为未知", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                QyField(value = expire, onValueChange = { expire = it }, label = "到期日期", placeholder = "YYYY-MM-DD，留空为未知")
            }
        },
        confirmButton = {
            TextButton(
                // UI-88：名称 / 链接为空时禁用主按钮，不静默关闭弹窗。
                enabled = canSubmit,
                onClick = {
                    onConfirm(
                        name.trim(), url.trim(), interval,
                        used.toDoubleOrNull() ?: 0.0,
                        total.toDoubleOrNull() ?: 0.0,
                        expire.trim(),
                    )
                },
            ) {
                Text(
                    text = "添加并设为当前",
                    color = if (canSubmit) c.accent else c.text3,
                    fontWeight = FontWeight.SemiBold,
                )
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
private fun NodeEditDialog(
    initial: NodeItem?,
    onDismiss: () -> Unit,
    onSave: (NodeItem) -> Unit,
) {
    val c = LocalQyColors.current
    val base = remember(initial) { initial ?: NodeItem(id = "", code = "UR", name = "", proto = "VLESS", host = "") }
    var name by remember(initial) { mutableStateOf(base.name) }
    var host by remember(initial) { mutableStateOf(if (base.host == "node.example.com:443") "" else base.host) }
    var proto by remember(initial) { mutableStateOf(base.proto) }
    var sni by remember(initial) { mutableStateOf(base.sni) }
    var alpn by remember(initial) { mutableStateOf(base.alpn) }
    var mport by remember(initial) { mutableStateOf(base.mport) }
    var hop by remember(initial) { mutableStateOf(base.hopInterval) }
    var pin by remember(initial) { mutableStateOf(base.pinSHA256) }
    var udp by remember(initial) { mutableStateOf(base.udp) }
    var skipCert by remember(initial) { mutableStateOf(base.skipCert) }
    var fastOpen by remember(initial) { mutableStateOf(base.fastOpen) }
    var tls by remember(initial) { mutableStateOf(base.tls) }
    var showAdv by remember { mutableStateOf(false) }

    // 配置预览只在相关字段变化时重算，输入其他字段不会重复拼接
    val previewText = remember(initial, name, host, proto, sni, alpn, mport, hop, pin) {
        if (initial != null && initial.source == "local") {
            YamlExporter.buildNodeConfigText(
                base.copy(
                    name = name,
                    host = host.ifBlank { base.host },
                    proto = proto,
                    sni = sni,
                    alpn = alpn,
                    mport = mport,
                    hopInterval = hop,
                    pinSHA256 = pin,
                ),
            )
        } else {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = if (initial == null) "添加节点" else "编辑节点", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                QyField(value = name, onValueChange = { name = it }, label = "节点名称", placeholder = "如：香港-IEPL-01")
                Spacer(Modifier.height(10.dp))
                QyField(value = host, onValueChange = { host = it }, label = "服务器:端口", placeholder = "hk1.example.com:443")
                Spacer(Modifier.height(10.dp))
                Text(text = "协议", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Defaults.protocols.forEach { p -> PillChip(text = p, selected = proto == p, onClick = { proto = p }) }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (showAdv) "高级参数（Hysteria2 / 证书）▴" else "高级参数（Hysteria2 / 证书）▾",
                    color = c.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showAdv = !showAdv }
                        .padding(vertical = 6.dp),
                )
                if (showAdv) {
                    QyField(value = sni, onValueChange = { sni = it }, label = "SNI", placeholder = "example.com")
                    Spacer(Modifier.height(8.dp))
                    QyField(value = alpn, onValueChange = { alpn = it }, label = "ALPN（逗号分隔）", placeholder = "h2, http/1.1")
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QyField(value = mport, onValueChange = { mport = it }, label = "端口跳跃 mport", placeholder = "20000-20050", modifier = Modifier.weight(1f))
                        QyField(value = hop, onValueChange = { hop = it }, label = "跳跃间隔（秒）", placeholder = "30", modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    QyField(value = pin, onValueChange = { pin = it }, label = "证书指纹 pinSHA256", placeholder = "sha256 十六进制")
                    Spacer(Modifier.height(10.dp))
                    SwitchLine("UDP", udp) { udp = it }
                    SwitchLine("跳过证书验证（skip-cert-verify）", skipCert) { skipCert = it }
                    SwitchLine("TCP Fast Open", fastOpen) { fastOpen = it }
                    SwitchLine("启用 TLS", tls) { tls = it }
                }
                if (previewText != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = previewText,
                        color = c.text3,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 15.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    base.copy(
                        name = name,
                        host = host.ifBlank { base.host },
                        proto = proto,
                        sni = sni,
                        alpn = alpn,
                        mport = mport,
                        hopInterval = hop,
                        pinSHA256 = pin,
                        udp = udp,
                        skipCert = skipCert,
                        fastOpen = fastOpen,
                        tls = tls,
                    )
                )
            }) {
                Text(text = if (initial == null) "添加" else "保存", color = c.accent, fontWeight = FontWeight.SemiBold)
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
private fun SwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        QySwitch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun FilterChainDialog(
    state: AppState,
    mode: String,
    onToggleFilter: (String) -> Unit,
    onToggleChain: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalQyColors.current
    // 配置文本只在对应数据变化时生成，拨动开关不再逐行重拼字符串
    val filterTexts = remember(state.filters, state.subs) {
        state.filters.associate { it.id to YamlExporter.buildFilterConfigText(state, it) }
    }
    val chainTexts = remember(state.chains, state.nodes, state.groups) {
        state.chains.associate { it.id to YamlExporter.buildChainConfigText(state, it) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = {
            Text(
                text = if (mode == "filters") "节点筛选（Remote Filter）" else "链式代理（Proxy Chain）",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (mode == "filters") {
                    if (state.filters.isEmpty()) EmptyState("暂无节点筛选")
                    state.filters.forEach { f ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = f.name, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = filterTexts[f.id] ?: "",
                                    color = c.text3,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 15.sp,
                                )
                            }
                            QySwitch(checked = f.on, onCheckedChange = { onToggleFilter(f.id) })
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    InfoNote("Loon [Remote Filter]：NodeSelect 手动选择 / NameKeyword 关键词 / NameRegex 正则；(?i) 内联标志在真机内核侧会转换为不区分大小写。")
                } else {
                    if (state.chains.isEmpty()) EmptyState("暂无链式代理")
                    state.chains.forEach { chain ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = chain.name, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = chainTexts[chain.id] ?: "",
                                    color = c.text3,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 15.sp,
                                )
                            }
                            QySwitch(checked = chain.on, onCheckedChange = { onToggleChain(chain.id) })
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    InfoNote("启用的链路会在 YAML 里为落地节点写入 dialer-proxy，经由中转节点出站。")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "完成", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}
