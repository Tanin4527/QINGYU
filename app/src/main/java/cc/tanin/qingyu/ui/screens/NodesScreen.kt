package cc.tanin.qingyu.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.LocalIndication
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.tanin.qingyu.core.engine.CoreProfileInfo
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ChainItem
import cc.tanin.qingyu.core.model.FilterItem
import cc.tanin.qingyu.core.model.SubItem
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.LatencyBadge
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyGlassDialog
import cc.tanin.qingyu.ui.components.QyProgress
import cc.tanin.qingyu.ui.components.QyPullRefreshBox
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import org.json.JSONArray

/**
 * UI-175：Compose 1.7 起 LocalIndication 的类型是非空 Indication，`provides null` 编译不过。
 * 这里给一个只调用 drawContent()、不绘制水波纹/叠加色的 no-op Indication，
 * 保持本页「点击态无亮白水波纹、靠背景与触感反馈」的原意。
 */
private object NoIndication : IndicationNodeFactory {
    private class NoIndicationNode : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            drawContent()
        }
    }

    override fun create(interactionSource: InteractionSource): DelegatableNode = NoIndicationNode()

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = 0
}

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

/** NODES-140：排列顺序 List<String> 的保存器（同 StringSetSaver 的存法）。 */
private val StringListSaver = listSaver<List<String>, String>(
    save = { it },
    restore = { it },
)

/**
 * NODES-147：排列顺序落盘（独立 SharedPreferences，不进 AppState，避免与配置模型碰撞）。
 * 顺序以 JSON 数组字符串保存（保序且 id 转义安全，不能用 StringSet——会丢顺序）；
 * 冷启动时读回，id 已不存在的条目在显示时忽略、新条目按原序补在后面（见 orderedSubs）。
 */
private const val NodesOrderPrefs = "qingyu_nodes_order"
private const val KeySubOrder = "sub_order"
private const val KeyLocalOrder = "local_order"

private fun decodeOrder(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { id -> id.isNotBlank() } }
            .distinct()
    } catch (_: Exception) {
        // 落盘数据损坏时回退默认顺序，不让节点页崩溃；下一次排列会覆盖写回。
        emptyList()
    }
}

private fun encodeOrder(ids: List<String>): String = JSONArray(ids).toString()

/**
 * NODES-140：本地节点 17 种代理协议（复刻 Loon 添加页的协议选择器）。
 * 与 Defaults.protocols 的编辑页口径略有不同（多了 Hysteria / TUIC / SSH，
 * 少了 Custom），故在本文件内单独定义，不改共享模型。
 */
private val LocalNodeProtocols = listOf(
    "Shadowsocks", "ShadowsocksR", "HTTP", "HTTPS", "SOCKS5", "VMess", "VLESS",
    "Trojan", "Hysteria", "Hysteria2", "TUIC", "AnyTLS", "Snell", "Mieru",
    "WireGuard", "SSH", "Tailscale",
)

/** NODES-140：添加页网络接口选择器选项。 */
private val NetworkInterfaces = listOf("自动", "Wi-Fi", "蜂窝", "以太网")

/** NODES-140：添加订阅的 6 项三态开关（默认 / 开 / 关）。 */
private val SubTriStateOptions = listOf(
    "UDP 转发", "TCP Fast Open", "跳过证书验证", "允许不安全连接", "IPv6", "资源流量统计",
)

/** NODES-140：添加订阅的资源解析器选择器选项。 */
private val ResourceParsers = listOf("默认", "Clash", "Loon", "Surge", "Quantumult X", "sing-box")

/** NODES-140：本地节点 IP Mode 选择器选项。 */
private val IpModes = listOf("IPv4", "IPv6", "双栈")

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
    // NODES-140：节点改为子页（仪表盘统计卡进入），顶栏带 ← 返回
    onBack: () -> Unit = {},
    onRefreshSubs: () -> Unit,
    onUpdateSub: (String) -> Unit = {},
    onAddSub: (String, String, String, Double, Double, String) -> Unit,
    onDeleteSub: (String) -> Unit,
    onGoUriImport: () -> Unit,
    onGoYaml: () -> Unit,
    onGoImportYaml: () -> Unit,
    onToggleFilter: (String) -> Unit,
    onToggleChain: (String) -> Unit,
    // UI-175：订阅编辑（id, 名称, URL, 自定义 UA）与筛选/链式真实增删改
    onEditSub: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onSaveFilter: (FilterItem) -> Unit = {},
    onDeleteFilter: (String) -> Unit = {},
    onSaveChain: (ChainItem) -> Unit = {},
    onDeleteChain: (String) -> Unit = {},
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
    // NODES-140：右上角「+」打开双标签添加页（添加订阅 / 本地节点）
    var showAddSheet by remember { mutableStateOf(false) }
    // NODES-140：顶栏「≡」排列/删除模式开关
    var arrangeMode by rememberSaveable { mutableStateOf(false) }
    // NODES-140：节点行手风琴——同一时间只展开一行详情
    var expandedNodeId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingNode by remember { mutableStateOf<NodeItem?>(null) }
    var pendingDeleteNode by remember { mutableStateOf<NodeItem?>(null) }
    var pendingDeleteSub by remember { mutableStateOf<SubItem?>(null) }
    var editingSub by remember { mutableStateOf<SubItem?>(null) }
    // UI-175：排列模式多选（订阅 id / 本地节点 id 分开记，批量删除走既有删除回调）
    var selectedSubIds by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf<Set<String>>(emptySet()) }
    var selectedLocalIds by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf<Set<String>>(emptySet()) }
    var confirmBatchDelete by remember { mutableStateOf(false) }
    var showFilters by remember { mutableStateOf(false) }
    // UI-88：顶部横幅可关闭；横幅内容（档案文案 / 测速提示）变化时重新出现，不永久吞掉新提示。
    val bannerKey = (coreProfileInfo?.bannerText ?: "") + "|" + testNotice.orEmpty()
    var bannerDismissed by rememberSaveable(bannerKey) { mutableStateOf(false) }
    var showChains by remember { mutableStateOf(false) }
    // NODES-140：所有节点默认全部收起——订阅卡首次初始化时把全部订阅 id
    // 放进折叠集合，本地节点默认折叠；用户手动展开后记住（rememberSaveable）。
    // 搜索时仍强制展开匹配项，保证匹配节点可见。
    // UI-32：折叠集合用 rememberSaveable + StringSetSaver，配置变更 / 进程重建后保留。
    var collapsedSubIds by rememberSaveable(stateSaver = StringSetSaver) {
        mutableStateOf<Set<String>>(emptySet())
    }
    var subCollapseInitialized by rememberSaveable { mutableStateOf(false) }
    var localExpanded by rememberSaveable { mutableStateOf(false) }
    // NODES-147：≡ 排列顺序（订阅卡 / 本地节点）落盘保存、冷启动恢复。
    // 初值从 SharedPreferences 读回；rememberSaveable 仍保留，配置变更 / 进程重建
    // 时恢复同一份顺序（每次移动都同步写盘，两处始终一致）。
    val context = LocalContext.current
    val orderPrefs = remember(context) {
        context.getSharedPreferences(NodesOrderPrefs, android.content.Context.MODE_PRIVATE)
    }
    var subOrder by rememberSaveable(stateSaver = StringListSaver) {
        mutableStateOf(decodeOrder(orderPrefs.getString(KeySubOrder, null)))
    }
    var localOrder by rememberSaveable(stateSaver = StringListSaver) {
        mutableStateOf(decodeOrder(orderPrefs.getString(KeyLocalOrder, null)))
    }
    LaunchedEffect(state.subs) {
        // 首次拿到真实订阅列表（冷启动首帧常为空）：默认全部收起，不再只展开当前订阅
        if (!subCollapseInitialized && state.subs.isNotEmpty()) {
            collapsedSubIds = state.subs.map { it.id }.toSet()
            subCollapseInitialized = true
        }
    }

    // ---- 派生数据全部用 remember 缓存：搜索词 / 延迟排序 / 节点列表不变时，滚动与开关切换不重算 ----
    val q = remember(search) { search.trim().lowercase() }
    val localAll = remember(state.nodes) { state.nodes.filter { it.source == "local" } }
    // NODES-140：本地节点按排列顺序显示（顺序里没有的新节点按原序补在后面）
    val localAllOrdered = remember(localAll, localOrder) {
        val byId = localAll.associateBy { it.id }
        localOrder.mapNotNull { byId[it] } + localAll.filter { it.id !in localOrder }
    }
    val localNodes = remember(localAllOrdered, q, sortByLatency, state.connected) {
        localAllOrdered.filter { matchesNode(it, q) }
            .let { list -> if (sortByLatency) list.sortedByLatency(state.connected) else list }
    }
    // NODES-140：订阅卡按排列顺序显示（同上，新订阅补在后面）
    val orderedSubs = remember(state.subs, subOrder) {
        val byId = state.subs.associateBy { it.id }
        subOrder.mapNotNull { byId[it] } + state.subs.filter { it.id !in subOrder }
    }

    // NODES-140：排列模式 ↑ / ↓ 移动（与相邻一项交换）。
    // NODES-147：移动后立即落盘（以当前完整显示顺序为准，顺带清掉已删除的旧 id、
    // 把新条目纳入顺序），冷启动按同一顺序恢复；本地节点置顶规则不受影响。
    fun moveSub(id: String, delta: Int) {
        val ids = orderedSubs.map { it.id }.toMutableList()
        val from = ids.indexOf(id)
        val to = from + delta
        if (from < 0 || to !in ids.indices) return
        val tmp = ids[from]; ids[from] = ids[to]; ids[to] = tmp
        subOrder = ids
        orderPrefs.edit().putString(KeySubOrder, encodeOrder(ids)).apply()
    }
    fun moveLocalNode(id: String, delta: Int) {
        val ids = localAllOrdered.map { it.id }.toMutableList()
        val from = ids.indexOf(id)
        val to = from + delta
        if (from < 0 || to !in ids.indices) return
        val tmp = ids[from]; ids[from] = ids[to]; ids[to] = tmp
        localOrder = ids
        orderPrefs.edit().putString(KeyLocalOrder, encodeOrder(ids)).apply()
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
    // NODE-63/UI-175：任一策略组当前选中的成员键（可能是节点 id 或真实节点名），行内标「已选」。
    // 同名节点（多订阅常见）按名匹配会同时标两个「已选」：名字只有在全表唯一时才按名标，
    // 重名时只认 id 精确匹配，保证至多一行被标。
    val selectedItemKeys = remember(state.groupSelections) { state.groupSelections.values.toSet() }
    val uniqueNodeNames = remember(state.nodes) {
        state.nodes.groupingBy { it.name }.eachCount().filterValues { it == 1 }.keys
    }
    fun isNodeSelected(node: NodeItem): Boolean =
        node.id in selectedItemKeys || (node.name in uniqueNodeNames && node.name in selectedItemKeys)
    val enabledFilters = remember(state.filters) { state.filters.count { it.on } }
    val enabledChains = remember(state.chains) { state.chains.count { it.on } }

    // UI-105：「所有节点」子页首次进入回到顶部，不停留在上次的滚动位置。
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { listState.scrollToItem(0) }

    // NODES-140：订阅区 / 本地区抽成 LazyListScope 局部函数——正常模式订阅在前、
    // 本地在后；≡ 排列模式下本地节点固定置顶（排在订阅卡之前且不可移动）。
    fun LazyListScope.subsSection() {
        if (arrangeMode) {
            item(key = "subs_header", contentType = "header") {
                SectionHeader(title = "订阅节点", actionText = "排列中 · ↑↓ 调整 · ✕ 删除")
            }
        }
        if (state.subs.isEmpty()) {
            item(key = "subs_empty", contentType = "header") {
                GlassGroup { EmptyState("暂无订阅，点右上角「+」添加") }
            }
        }
        orderedSubs.forEachIndexed { subIndex, sub ->
            val subNodes = subNodesBySub[sub.id].orEmpty()
            // NODES-140：默认全部收起；搜索时强制展开匹配项；排列模式下卡片收起只做排列/删除。
            // 展开后节点平铺显示（不再有地区二级折叠头）。
            val subExpanded = !arrangeMode && (q.isNotEmpty() || sub.id !in collapsedSubIds)
            val groupCount = 1 + if (subExpanded) subNodes.size else 0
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
                        arrangeMode = arrangeMode,
                        canMoveUp = subIndex > 0,
                        canMoveDown = subIndex < orderedSubs.lastIndex,
                        onMoveUp = { moveSub(sub.id, -1) },
                        onMoveDown = { moveSub(sub.id, 1) },
                        onToggleExpand = {
                            haptics.tick()
                            if (q.isEmpty() && !arrangeMode) {
                                collapsedSubIds = if (sub.id in collapsedSubIds) {
                                    collapsedSubIds - sub.id
                                } else {
                                    collapsedSubIds + sub.id
                                }
                            }
                        },
                        onUpdate = { onUpdateSub(sub.id) },
                        onEdit = { editingSub = sub },
                        onDelete = { pendingDeleteSub = sub },
                        multiSelected = sub.id in selectedSubIds,
                        onToggleMultiSelect = {
                            selectedSubIds = if (sub.id in selectedSubIds) selectedSubIds - sub.id else selectedSubIds + sub.id
                        },
                    )
                }
            }
            if (subExpanded) {
                itemsIndexed(
                    items = subNodes,
                    key = { _, node -> "subnode_${node.id}" },
                    contentType = { _, _ -> "sub_node" },
                ) { index, node ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index = 1 + index, count = groupCount, colors = c),
                    ) {
                        NodeRow(
                            node = node,
                            connected = state.connected,
                            showDivider = false,
                            selected = isNodeSelected(node),
                            expanded = expandedNodeId == node.id,
                            onToggleExpand = {
                                expandedNodeId = if (expandedNodeId == node.id) null else node.id
                            },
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
    }

    fun LazyListScope.localSection() {
        // NODES-140：本地节点默认收起；搜索时强制展开；排列模式下强制展开以便 ↑↓/删除。
        val localVisible = arrangeMode || q.isNotEmpty() || localExpanded
        item(key = "local_header", contentType = "header") {
            val localShape = RoundedCornerShape(22.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = if (localVisible) 6.dp else 10.dp)
                    .clip(localShape)
                    .background(c.surface.copy(alpha = c.cardAlpha))
                    .border(0.5.dp, c.glassBorder, localShape)
                    .clickable {
                        haptics.tick()
                        if (q.isEmpty() && !arrangeMode) localExpanded = !localExpanded
                    }
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "本地节点",
                        color = c.text,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (arrangeMode) {
                        Text(text = if (localAll.isEmpty()) "暂无本地节点" else "排列中 · ↑↓ 调整 · 多选删除", color = c.warn, fontSize = 11.sp)
                    }
                }
                Text(
                    text = "${localAll.size}",
                    color = c.text2,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(c.surface3.copy(alpha = 0.72f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = if (localVisible) "收起本地节点" else "展开本地节点",
                        tint = if (localVisible) c.accent else c.text2,
                        modifier = Modifier
                            .size(16.dp)
                            .rotate(if (localVisible) 0f else -90f),
                    )
                }
            }
        }
        if (localVisible) {
            if (localNodes.isEmpty()) {
                item(key = "local_empty", contentType = "header") {
                    GlassGroup {
                        EmptyState(
                            if (q.isNotEmpty()) "没有匹配的本地节点"
                            else "暂无本地节点，点右上角「+」添加（本地节点标签内可粘贴 URI 导入）",
                        )
                    }
                }
            } else {
                // NODES-140：展开后节点平铺（不再地区二级折叠），按排列顺序显示
                itemsIndexed(
                    items = localNodes,
                    key = { _, node -> "localnode_${node.id}" },
                    contentType = { _, _ -> "local_node" },
                ) { index, node ->
                    val fullIndex = localAllOrdered.indexOfFirst { it.id == node.id }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index = index, count = localNodes.size, colors = c),
                    ) {
                        NodeRow(
                            node = node,
                            connected = state.connected,
                            showDivider = false,
                            selected = isNodeSelected(node),
                            expanded = expandedNodeId == node.id,
                            onToggleExpand = {
                                expandedNodeId = if (expandedNodeId == node.id) null else node.id
                            },
                            onSelect = { onSelectNode(node.id) },
                            onEdit = { editingNode = node },
                            onTest = { onTestLatency(node.id) },
                            onDelete = { pendingDeleteNode = node },
                            arrangeMode = arrangeMode,
                            canMoveUp = fullIndex > 0,
                            canMoveDown = fullIndex in 0 until localAllOrdered.lastIndex,
                            onMoveUp = { moveLocalNode(node.id, -1) },
                            onMoveDown = { moveLocalNode(node.id, 1) },
                            multiSelected = node.id in selectedLocalIds,
                            onToggleMultiSelect = {
                                selectedLocalIds = if (node.id in selectedLocalIds) selectedLocalIds - node.id else selectedLocalIds + node.id
                            },
                        )
                    }
                }
            }
        }
        item(key = "local_gap", contentType = "spacer") {
            Spacer(Modifier.height(10.dp))
        }
    }

    // UI-175：点击态去掉刺眼亮白水波纹（本页统一无 indication，靠背景/触感反馈）
    CompositionLocalProvider(LocalIndication provides NoIndication) {
    QyPullRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefreshSubs,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            // NODES-140：子页顶栏——「所有节点」+ ← 返回，右侧 ≡ 排列/删除与 + 添加
            // （全部更新改为下拉刷新 + 各订阅卡「更新」，顶栏不再放按钮）
            QyTopBar(
                title = "所有节点",
                onBack = onBack,
                actions = {
                    NodeCircleIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "刷新订阅",
                        onClick = {
                            haptics.confirm()
                            onRefreshSubs()
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    NodeCircleIconButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = "添加节点或订阅",
                        primary = true,
                        onClick = { showAddSheet = true },
                    )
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

        // UI-175：工具栏默认常驻展开（搜索、排序、全部测速、排列、节点筛选、链式代理），
        // 不再藏进顶栏按钮；配置导入/导出已移出节点页（统一在设置/配置管理入口操作）。
        run {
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
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // UI-186：与右侧「手动排列」区分——这里是按延迟重排显示顺序（高亮 = 已启用），
                        // 手动排列是手动调整订阅卡 / 本地节点的上下位置。
                        TopActionButton(
                            text = if (sortByLatency) "延迟优先" else "按延迟排序",
                            onClick = { sortByLatency = !sortByLatency },
                            primary = sortByLatency,
                        )
                        TopActionButton(
                            text = "全部测速",
                            onClick = {
                                haptics.confirm()
                                onTestAll()
                            },
                        )
                        TopActionButton(
                            text = if (arrangeMode) "完成排列" else "手动排列",
                            onClick = {
                                haptics.tick()
                                arrangeMode = !arrangeMode
                            },
                            primary = arrangeMode,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }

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
                    Spacer(Modifier.height(10.dp))
                }
            }

        }

        if (arrangeMode) {
            item(key = "arrange_hint", contentType = "header") {
                Column {
                    InfoNote(
                        "排列模式：订阅卡与本地节点可用 ↑ / ↓ 调整顺序；勾选多项后可批量删除（需确认），单个 ✕ 仍可删。" +
                            "顺序保存在本机，冷启动后自动恢复；点「完成排列」退出。",
                    )
                    val batchCount = selectedSubIds.size + selectedLocalIds.size
                    if (batchCount > 0) {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "已选 $batchCount 项", color = c.text2, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                            TopActionButton(text = "取消选择", onClick = { selectedSubIds = emptySet(); selectedLocalIds = emptySet() })
                            Spacer(Modifier.width(8.dp))
                            TopActionButton(text = "删除所选", primary = true, onClick = { confirmBatchDelete = true })
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }

        // UI-175：本地节点为空时不硬置顶占位置，先订阅后本地；有本地节点时本地在前。
        if (localAll.isEmpty()) {
            subsSection()
            localSection()
        } else {
            localSection()
            subsSection()
        }

    }
    }
    }

    if (showAddSheet) {
        AddSheetDialog(
            onDismiss = { showAddSheet = false },
            onConfirmSub = { name, url, interval, used, total, expire ->
                onAddSub(name, url, interval, used, total, expire)
                showAddSheet = false
            },
            onConfirmNode = { node ->
                onAddNode(node)
                showAddSheet = false
            },
            onGoUriImport = {
                showAddSheet = false
                onGoUriImport()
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

    if (confirmBatchDelete) {
        ConfirmDialog(
            title = "批量删除",
            message = "确定删除所选 ${selectedSubIds.size} 个订阅与 ${selectedLocalIds.size} 个本地节点？订阅下的全部节点会一并删除，此操作不可恢复。",
            onConfirm = {
                selectedLocalIds.forEach { onDeleteNode(it) }
                selectedSubIds.forEach { onDeleteSub(it) }
                selectedSubIds = emptySet()
                selectedLocalIds = emptySet()
                confirmBatchDelete = false
            },
            onDismiss = { confirmBatchDelete = false },
        )
    }
    editingSub?.let { sub ->
        SubEditDialog(
            sub = sub,
            onDismiss = { editingSub = null },
            onSave = { name, url, ua ->
                onEditSub(sub.id, name, url, ua)
                editingSub = null
            },
        )
    }
    if (showFilters) {
        FilterChainDialog(
            state = state,
            mode = "filters",
            onToggleFilter = onToggleFilter,
            onToggleChain = onToggleChain,
            onSaveFilter = onSaveFilter,
            onDeleteFilter = onDeleteFilter,
            onSaveChain = onSaveChain,
            onDeleteChain = onDeleteChain,
            onDismiss = { showFilters = false },
        )
    }
    if (showChains) {
        FilterChainDialog(
            state = state,
            mode = "chains",
            onToggleFilter = onToggleFilter,
            onToggleChain = onToggleChain,
            onSaveFilter = onSaveFilter,
            onDeleteFilter = onDeleteFilter,
            onSaveChain = onSaveChain,
            onDeleteChain = onDeleteChain,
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
    // UI-186：全部占位时副标题已说明，标题再带「· 全部为示例占位」既重复又会把
    // 「占位）」挤成孤字折行，展示时去掉该后缀（有测速提示占副标题时保留，避免信息丢失）。
    val bannerTitle = if (info.audit.placeholderOnly && !hasNotice) {
        info.bannerText.replace(" · 全部为示例占位）", "）")
    } else {
        info.bannerText
    }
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
                text = bannerTitle,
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
                // UI-186：副标题只留后果 / 动作，不再复述标题已说的状态。
                text = when {
                    info.audit.isEmpty -> "开启前会被防呆拦截；请先导入配置或切换到有节点的档案"
                    info.audit.placeholderOnly -> "全部是示例占位节点，不能真正上网；请导入真实节点或订阅"
                    else -> "测速只对内核里真实存在的节点生效"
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

/**
 * 订阅卡片头部（无外框，外框与行背景由 LazyColumn 的 glassGroupItem 逐行绘制）。
 * UI-20：整卡头可点按折叠/展开；折叠态只留名称 + 状态摘要一行（隐藏 URL / 流量条），
 * 展开态显示完整信息。更新 / 删除按钮点击不触发折叠（子级 clickable 先消费）。
 */
@Composable
private fun NodeCircleIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (primary) c.accent else c.surface.copy(alpha = c.cardAlpha.coerceAtLeast(0.72f)))
            .border(0.5.dp, if (primary) Color.Transparent else c.glassBorder, CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (primary) c.onAccent else c.text,
            modifier = Modifier.size(19.dp),
        )
    }
}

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
    // NODES-140：≡ 排列模式下显示 ↑ / ↓（删除仍走原 ✕ 确认），隐藏「更新」
    arrangeMode: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onToggleExpand: () -> Unit,
    onUpdate: () -> Unit,
    onEdit: () -> Unit = {},
    onDelete: () -> Unit,
    multiSelected: Boolean = false,
    onToggleMultiSelect: () -> Unit = {},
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
            // UI-175：左侧无功能装饰假药丸已删除，只留真实状态点。
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(latencyDotColor(bestMs, estimated = !connected)),
            )
            Spacer(Modifier.width(10.dp))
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
            Spacer(Modifier.width(8.dp))
            Text(
                text = "$totalNodeCount",
                color = c.text2,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(c.surface3.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起订阅" else "展开订阅",
                    tint = if (expanded) c.accent else c.text2,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(chevronRotation),
                )
            }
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
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (!expanded) {
                    val trafficPart = if (sub.totalGb > 0) {
                        "${"%.2f".format(sub.usedGb)} / ${"%.0f".format(sub.totalGb)} GB"
                    } else {
                        "流量未知"
                    }
                    if (sub.expire.isNotBlank() && sub.totalGb > 0) "${sub.expire} · $trafficPart" else trafficPart
                } else {
                    "自动更新 · ${sub.interval}" +
                        (if (searchActive) " · 匹配 $matchCount" else "") +
                        (if (connected) " · 已测 $testedCount" else "") +
                        " · " + bestLatencyLabel(bestMs, connected)
                },
                color = c.text3,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                softWrap = true,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            if (arrangeMode) {
                MultiCheckBox(checked = multiSelected, onClick = onToggleMultiSelect)
                Spacer(Modifier.width(4.dp))
                ArrangeArrow(text = "↑", enabled = canMoveUp, onClick = onMoveUp)
                Spacer(Modifier.width(4.dp))
                ArrangeArrow(text = "↓", enabled = canMoveDown, onClick = onMoveDown)
            } else {
                // UI-175：订阅卡「编辑」入口（名称 / URL / UA）
                Text(
                    text = "编辑",
                    color = c.text2,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.surface3.copy(alpha = 0.72f))
                        .clickable { onEdit() }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "更新",
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.accentSoft)
                        .clickable { onUpdate() }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            // UI-88：危险删除与更新拉开间距，删除走二次确认弹窗防误触。
            Spacer(Modifier.width(12.dp))
            Text(
                text = "✕",
                color = c.bad,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onDelete() }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

/**
 * NODES-140：节点行手风琴（复刻 Loon）——点行展开/收起该行详情（同一时间只展开一行，
 * 状态在 NodesScreen 的 expandedNodeId），详情内含延迟测试、⌄、协议徽标、UDP 时的
 * 「U」徽标、延迟徽标、设为当前、编辑与（本地节点）删除。
 * 注意行为变化：原「点行 = 选中」改为「点行 = 展开」，选中走详情内「设为当前」；
 * 行内延迟徽标点击仍可直接测速。行本身保留名称 / 元信息 / 延迟摘要。
 * ≡ 排列模式下行尾换成 ↑ / ↓ / ✕，不展开详情。
 */
@Composable
private fun NodeRow(
    node: NodeItem,
    connected: Boolean = false,
    showDivider: Boolean,
    selected: Boolean = false,
    expanded: Boolean = false,
    onToggleExpand: () -> Unit = {},
    onSelect: () -> Unit = {},
    onEdit: () -> Unit,
    onTest: () -> Unit,
    onDelete: (() -> Unit)?,
    arrangeMode: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    multiSelected: Boolean = false,
    onToggleMultiSelect: () -> Unit = {},
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val rejected = node.policy.startsWith("REJECT")
    // UI-88：host:port 默认脱敏，点按元信息行切换明文；remember 而非 saveable，重建回打码态。
    var hostRevealed by remember(node.id) { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "nodeChevron",
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    if (!arrangeMode) {
                        haptics.tick()
                        onToggleExpand()
                    }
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
            if (arrangeMode) {
                if (onDelete != null) {
                    MultiCheckBox(checked = multiSelected, onClick = onToggleMultiSelect)
                    Spacer(Modifier.width(4.dp))
                }
                ArrangeArrow(text = "↑", enabled = canMoveUp, onClick = onMoveUp)
                Spacer(Modifier.width(4.dp))
                ArrangeArrow(text = "↓", enabled = canMoveDown, onClick = onMoveDown)
                if (onDelete != null) {
                    Spacer(Modifier.width(12.dp))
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
            } else {
                Box(modifier = Modifier.alpha(if (node.ms > 0 || rejected) 1f else 0.55f)) {
                    // UI-105：未连接时延迟只是估算，pill 统一虚线灰底带「估」（同策略页 UI-89）。
                    LatencyBadge(ms = node.ms, rejected = rejected, isEstimated = !connected, onClick = {
                        haptics.confirm()
                        onTest()
                    })
                }
                Spacer(Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起节点详情" else "展开节点详情",
                    tint = if (expanded) c.accent else c.text3,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(chevronRotation),
                )
            }
        }
        // NODES-140：手风琴详情区（展开/收起带高度动画）
        AnimatedVisibility(
            visible = expanded && !arrangeMode,
            enter = expandVertically(),
            exit = shrinkVertically(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 30.dp, end = 14.dp, top = 2.dp, bottom = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Tag(text = node.proto, kind = "sub")
                    if (node.udp) {
                        Spacer(Modifier.width(6.dp))
                        Tag(text = "U", kind = "ok")
                    }
                    Spacer(Modifier.width(6.dp))
                    LatencyBadge(ms = node.ms, rejected = rejected, isEstimated = !connected, onClick = {
                        haptics.confirm()
                        onTest()
                    })
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "⌄",
                        color = c.accent,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.rotate(chevronRotation),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TopActionButton(text = "延迟测试", onClick = {
                        haptics.confirm()
                        onTest()
                    })
                    TopActionButton(text = "设为当前", onClick = {
                        haptics.confirm()
                        onSelect()
                    }, primary = true)
                    TopActionButton(text = "编辑", onClick = onEdit)
                    if (onDelete != null) {
                        Text(
                            text = "删除",
                            color = c.bad,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onDelete() }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        if (showDivider) HorizontalDivider(thickness = 0.5.dp, color = c.line)
    }
}

/** UI-175：排列模式多选勾选框（真实勾选态，批量删除在排列提示区确认）。 */
@Composable
private fun MultiCheckBox(checked: Boolean, onClick: () -> Unit) {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (checked) c.accent else Color.Transparent)
            .border(1.dp, if (checked) c.accent else c.lineStrong, RoundedCornerShape(6.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Text(text = "✓", color = c.onAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** NODES-140：排列模式 ↑ / ↓ 小按钮（到顶/到底时置灰禁用）。 */
@Composable
private fun ArrangeArrow(text: String, enabled: Boolean, onClick: () -> Unit) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    Text(
        text = text,
        color = if (enabled) c.accent else c.text3,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) {
                haptics.tick()
                onClick()
            }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** NODES-140：添加页表单小节标题。 */
@Composable
private fun FormLabel(text: String) {
    val c = LocalQyColors.current
    Text(text = text, color = c.text2, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
}

/** NODES-140：pill 单选网格（每行 [perRow] 个，超出自动换行）。 */
@Composable
private fun ChoicePills(
    options: List<String>,
    selected: String,
    perRow: Int = 4,
    onSelect: (String) -> Unit,
) {
    options.chunked(perRow).forEach { rowOptions ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            rowOptions.forEach { option ->
                PillChip(text = option, selected = selected == option, onClick = { onSelect(option) })
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

/** NODES-140：三态开关行——默认（0）/ 开（1）/ 关（2）三选一。 */
@Composable
private fun TriStateRow(label: String, value: Int, onChange: (Int) -> Unit) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("默认", "开", "关").forEachIndexed { index, text ->
                PillChip(text = text, selected = value == index, onClick = { onChange(index) })
            }
        }
    }
}

/**
 * NODES-140：右上角「+」双标签添加页（复刻 Loon）——「添加订阅」/「本地节点」可切换。
 *
 * 订阅标签确认走现有 onConfirmSub（名称/链接/周期/流量/到期）；DNS、网络接口、
 * 6 项三态开关、图标、资源解析器目前没有后端持久化回调，只保留为可交互表单状态，
 * 界面内如实标注「随订阅保存功能待接线」，不假装已保存。
 * 本地节点标签保存走 onConfirmNode；URI 不在此解析（走 URI 导入页）、二维码不假装能扫，
 * IP Mode / 网络接口同样待接线并如实标注。
 */
@Composable
private fun AddSheetDialog(
    onDismiss: () -> Unit,
    onConfirmSub: (String, String, String, Double, Double, String) -> Unit,
    onConfirmNode: (NodeItem) -> Unit,
    onGoUriImport: () -> Unit,
) {
    val c = LocalQyColors.current
    // 0 = 添加订阅，1 = 本地节点
    var tab by remember { mutableStateOf(0) }

    // ---- 添加订阅表单 ----
    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }
    var interval by remember { mutableStateOf("24h") }
    var subDns by remember { mutableStateOf("") }
    var subIface by remember { mutableStateOf(NetworkInterfaces.first()) }
    var triStates by remember { mutableStateOf(List(SubTriStateOptions.size) { 0 }) }
    var subIcon by remember { mutableStateOf("") }
    var parser by remember { mutableStateOf(ResourceParsers.first()) }
    // UI-88：不再预填假流量 0/100 与假到期日，留空表示未知。
    var used by remember { mutableStateOf("") }
    var total by remember { mutableStateOf("") }
    var expire by remember { mutableStateOf("") }
    val canSubmitSub = subName.isNotBlank() && subUrl.isNotBlank()

    // ---- 本地节点表单 ----
    var proto by remember { mutableStateOf("VLESS") }
    var nodeName by remember { mutableStateOf("") }
    var nodeHost by remember { mutableStateOf("") }
    var nodeUri by remember { mutableStateOf("") }
    var showQrHint by remember { mutableStateOf(false) }
    var ipMode by remember { mutableStateOf(IpModes.last()) }
    var nodeIface by remember { mutableStateOf(NetworkInterfaces.first()) }
    val canSubmitNode = nodeName.isNotBlank() && nodeHost.isNotBlank()
    val canSubmit = if (tab == 0) canSubmitSub else canSubmitNode

    // NODES-147：原 AlertDialog 的主按钮在可滚动 text 之外，软键盘弹起时整块
    // 底部（含「添加并设为当前」）被键盘全遮挡且无处滚动。改为自绘 Dialog：
    // decorFitsSystemWindows=false 让窗口收到 IME insets，外层 Box 用 imePadding
    // 把弹窗约束在键盘上方可见区；表单区 weight(1f, fill=false) 可滚动收缩，
    // 标题与底部按钮行固定，键盘弹起时主按钮始终可见可点（同 PolicyPicker 模式）。
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                color = c.surface,
                contentColor = c.text,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 640.dp)
                    .border(0.5.dp, c.line, RoundedCornerShape(20.dp)),
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                    Text(text = "添加", color = c.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(12.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        // 双标签切换
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillChip(text = "添加订阅", selected = tab == 0, onClick = { tab = 0 })
                            PillChip(text = "本地节点", selected = tab == 1, onClick = { tab = 1 })
                        }
                        Spacer(Modifier.height(14.dp))

                        if (tab == 0) {
                            QyField(value = subName, onValueChange = { subName = it }, label = "订阅名称", placeholder = "如：备用机场")
                            Spacer(Modifier.height(10.dp))
                            QyField(value = subUrl, onValueChange = { subUrl = it }, label = "订阅链接（mihomo YAML / Loon 订阅）", placeholder = "https://example.com/sub")
                            if (!canSubmitSub) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "订阅名称和链接不能为空，填写后才能添加",
                                    color = c.bad,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            FormLabel("自动更新周期")
                            Spacer(Modifier.height(6.dp))
                            ChoicePills(options = SubIntervals, selected = interval) { interval = it }
                            QyField(value = subDns, onValueChange = { subDns = it }, label = "DNS 服务器", placeholder = "如：https://dns.example.com/dns-query，留空为默认")
                            Spacer(Modifier.height(10.dp))
                            FormLabel("网络接口")
                            Spacer(Modifier.height(6.dp))
                            ChoicePills(options = NetworkInterfaces, selected = subIface) { subIface = it }
                            FormLabel("订阅选项（三态）")
                            Spacer(Modifier.height(4.dp))
                            SubTriStateOptions.forEachIndexed { index, label ->
                                TriStateRow(label = label, value = triStates[index]) { value ->
                                    triStates = triStates.toMutableList().also { it[index] = value }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            QyField(value = subIcon, onValueChange = { subIcon = it }, label = "图标（名称或 URL）", placeholder = "如：机场 / https://example.com/icon.png")
                            Spacer(Modifier.height(10.dp))
                            FormLabel("资源解析器")
                            Spacer(Modifier.height(6.dp))
                            ChoicePills(options = ResourceParsers, selected = parser, perRow = 3) { parser = it }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QyField(value = used, onValueChange = { used = it }, label = "已用流量（GB）", placeholder = "留空为未知", modifier = Modifier.weight(1f))
                                QyField(value = total, onValueChange = { total = it }, label = "总流量（GB）", placeholder = "留空为未知", modifier = Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(10.dp))
                            QyField(value = expire, onValueChange = { expire = it }, label = "到期日期", placeholder = "YYYY-MM-DD，留空为未知")
                            Spacer(Modifier.height(10.dp))
                            InfoNote("DNS 服务器、网络接口、6 项三态开关、图标与资源解析器随订阅保存功能待接线：当前仅保存名称、链接、更新周期、流量与到期日，以上选项暂不落盘。")
                        } else {
                            FormLabel("代理协议（17 种）")
                            Spacer(Modifier.height(6.dp))
                            ChoicePills(options = LocalNodeProtocols, selected = proto, perRow = 2) { proto = it }
                            QyField(value = nodeName, onValueChange = { nodeName = it }, label = "节点名称", placeholder = "如：香港-IEPL-01")
                            Spacer(Modifier.height(10.dp))
                            QyField(value = nodeHost, onValueChange = { nodeHost = it }, label = "服务器:端口", placeholder = "hk1.example.com:443")
                            if (!canSubmitNode) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "节点名称和服务器不能为空，填写后才能添加",
                                    color = c.bad,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                QyField(
                                    value = nodeUri,
                                    onValueChange = { nodeUri = it },
                                    label = "URI（可选）",
                                    placeholder = "粘贴分享链接后走 URI 导入解析",
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                TopActionButton(text = "二维码", onClick = { showQrHint = !showQrHint })
                            }
                            if (showQrHint) {
                                Spacer(Modifier.height(8.dp))
                                InfoNote("扫码导入暂未接线：请把二维码内容复制为 URI 后粘贴导入，或打开 URI 导入页粘贴分享链接解析。")
                                Spacer(Modifier.height(6.dp))
                                TopActionButton(text = "打开 URI 导入页", onClick = onGoUriImport, primary = true)
                            } else if (nodeUri.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                TopActionButton(text = "用 URI 导入页解析这条链接", onClick = onGoUriImport)
                            }
                            Spacer(Modifier.height(10.dp))
                            FormLabel("IP Mode")
                            Spacer(Modifier.height(6.dp))
                            ChoicePills(options = IpModes, selected = ipMode, perRow = 3) { ipMode = it }
                            FormLabel("网络接口")
                            Spacer(Modifier.height(6.dp))
                            ChoicePills(options = NetworkInterfaces, selected = nodeIface) { nodeIface = it }
                            InfoNote("IP Mode 与网络接口随本地节点保存功能待接线：当前保存名称、协议与服务器，URI 请走 URI 导入页解析后添加。")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(
                            // 名称/链接（或名称/服务器）为空时禁用主按钮，不静默关闭弹窗。
                            enabled = canSubmit,
                            onClick = {
                                if (tab == 0) {
                                    onConfirmSub(
                                        subName.trim(), subUrl.trim(), interval,
                                        used.toDoubleOrNull() ?: 0.0,
                                        total.toDoubleOrNull() ?: 0.0,
                                        expire.trim(),
                                    )
                                } else {
                                    onConfirmNode(
                                        NodeItem(
                                            id = "",
                                            code = "UR",
                                            name = nodeName.trim(),
                                            proto = proto,
                                            host = nodeHost.trim(),
                                            source = "local",
                                        ),
                                    )
                                }
                            },
                        ) {
                            Text(
                                text = if (tab == 0) "添加并设为当前" else "添加本地节点",
                                color = if (canSubmit) c.accent else c.text3,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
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

/** UI-175：订阅编辑弹窗（名称 / URL / 自定义 UA），保存走 onEditSub 真落盘。 */
@Composable
private fun SubEditDialog(
    sub: SubItem,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    val c = LocalQyColors.current
    var name by remember(sub.id) { mutableStateOf(sub.name) }
    var url by remember(sub.id) { mutableStateOf(sub.url) }
    var ua by remember(sub.id) { mutableStateOf(sub.userAgent) }
    val canSave = name.isNotBlank() && (url.startsWith("http://") || url.startsWith("https://"))
    QyGlassDialog(onDismiss = onDismiss, title = "编辑订阅") {
        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
            QyField(value = name, onValueChange = { name = it }, label = "订阅名称", placeholder = "如：备用机场")
            Spacer(Modifier.height(10.dp))
            QyField(value = url, onValueChange = { url = it }, label = "订阅链接", placeholder = "https://example.com/sub")
            Spacer(Modifier.height(10.dp))
            QyField(
                value = ua,
                onValueChange = { ua = it },
                label = "User-Agent（可选）",
                placeholder = "留空使用默认 UA 拉取",
            )
            Spacer(Modifier.height(8.dp))
            InfoNote("保存后点订阅卡「更新」按新链接 / UA 重新拉取；已有节点不会被清空。")
            if (!canSave) {
                Spacer(Modifier.height(6.dp))
                Text(text = "名称不能为空，链接需以 http(s):// 开头", color = c.bad, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold) }
            TextButton(enabled = canSave, onClick = { onSave(name.trim(), url.trim(), ua.trim()) }) {
                Text(text = "保存", color = if (canSave) c.accent else c.text3, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** UI-175：节点单选列表（链式中转/落地）；同名节点按 id 区分，副标题带协议与来源。 */
@Composable
private fun NodePickList(
    nodes: List<NodeItem>,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    val c = LocalQyColors.current
    if (nodes.isEmpty()) {
        EmptyState("暂无可用节点，请先添加订阅或本地节点")
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 168.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        nodes.forEach { node ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (node.id == selectedId) c.accentSoft else Color.Transparent)
                    .clickable { onSelect(node.id) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (node.id == selectedId) "●" else "○",
                    color = if (node.id == selectedId) c.accent else c.text3,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = node.name, color = c.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(text = "${node.proto} · ${if (node.source == "local") "本地" else "订阅"}", color = c.text3, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun FilterChainDialog(
    state: AppState,
    mode: String,
    onToggleFilter: (String) -> Unit,
    onToggleChain: (String) -> Unit,
    onSaveFilter: (FilterItem) -> Unit = {},
    onDeleteFilter: (String) -> Unit = {},
    onSaveChain: (ChainItem) -> Unit = {},
    onDeleteChain: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val c = LocalQyColors.current
    val filterTexts = remember(state.filters, state.subs) {
        state.filters.associate { it.id to YamlExporter.buildFilterConfigText(state, it) }
    }
    val chainTexts = remember(state.chains, state.nodes, state.groups) {
        state.chains.associate { it.id to YamlExporter.buildChainConfigText(state, it) }
    }
    // UI-175：真实增删改表单状态（editing 为空 id = 新增，null = 列表态）
    var editingFilter by remember { mutableStateOf<FilterItem?>(null) }
    var editingChain by remember { mutableStateOf<ChainItem?>(null) }
    var pendingDeleteFilter by remember { mutableStateOf<FilterItem?>(null) }
    var pendingDeleteChain by remember { mutableStateOf<ChainItem?>(null) }
    val pickableNodes = remember(state.nodes) { state.nodes.filter { !it.builtin } }

    QyGlassDialog(
        onDismiss = onDismiss,
        title = if (mode == "filters") "节点筛选（Remote Filter）" else "链式代理（Proxy Chain）",
    ) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
            if (mode == "filters") {
                val editing = editingFilter
                if (editing == null) {
                    if (state.filters.isEmpty()) EmptyState("暂无节点筛选，点下方「+ 新增」创建")
                    state.filters.forEach { f ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = f.name, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = filterTexts[f.id] ?: "",
                                    color = c.text3, fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace, lineHeight = 15.sp,
                                )
                            }
                            TextButton(onClick = { editingFilter = f }) {
                                Text(text = "编辑", color = c.accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = { pendingDeleteFilter = f }) {
                                Text(text = "删除", color = c.bad, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                            QySwitch(checked = f.on, onCheckedChange = { onToggleFilter(f.id) })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TopActionButton(
                        text = "+ 新增筛选",
                        primary = true,
                        onClick = {
                            editingFilter = FilterItem(
                                id = "", name = "", type = "NameRegex",
                                source = state.subs.firstOrNull()?.id ?: "", key = "", on = true,
                            )
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                    InfoNote("Loon [Remote Filter]：NodeSelect 手动选择 / NameKeyword 关键词 / NameRegex 正则；保存后立即落盘并写入导出配置注释。")
                } else {
                    var name by remember(editing.id, editing.name) { mutableStateOf(editing.name) }
                    var type by remember(editing.id) { mutableStateOf(editing.type) }
                    var source by remember(editing.id) { mutableStateOf(editing.source) }
                    var key by remember(editing.id) { mutableStateOf(editing.key) }
                    var selectedItems by remember(editing.id) { mutableStateOf(editing.items.toSet()) }
                    val canSave = name.isNotBlank() &&
                        (if (type == "NodeSelect") selectedItems.isNotEmpty() else key.isNotBlank())
                    FormLabel(if (editing.id.isBlank()) "新增筛选" else "编辑筛选")
                    Spacer(Modifier.height(8.dp))
                    QyField(value = name, onValueChange = { name = it }, label = "筛选名称", placeholder = "如：香港节点")
                    Spacer(Modifier.height(10.dp))
                    FormLabel("筛选类型")
                    Spacer(Modifier.height(6.dp))
                    ChoicePills(options = listOf("NameRegex", "NameKeyword", "NodeSelect"), selected = type, perRow = 3) { type = it }
                    if (state.subs.isNotEmpty()) {
                        FormLabel("来源订阅")
                        Spacer(Modifier.height(6.dp))
                        ChoicePills(
                            options = state.subs.map { it.name },
                            selected = state.subs.firstOrNull { it.id == source }?.name ?: "",
                            perRow = 3,
                        ) { picked -> source = state.subs.firstOrNull { it.name == picked }?.id ?: source }
                    }
                    if (type == "NodeSelect") {
                        FormLabel("选择节点（可多选）")
                        Spacer(Modifier.height(6.dp))
                        if (pickableNodes.isEmpty()) {
                            EmptyState("暂无可用节点，请先添加订阅或本地节点")
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                pickableNodes.forEach { node ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (node.id in selectedItems) c.accentSoft else Color.Transparent)
                                            .clickable {
                                                selectedItems = if (node.id in selectedItems) {
                                                    selectedItems - node.id
                                                } else {
                                                    selectedItems + node.id
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        MultiCheckBox(checked = node.id in selectedItems, onClick = {
                                            selectedItems = if (node.id in selectedItems) {
                                                selectedItems - node.id
                                            } else {
                                                selectedItems + node.id
                                            }
                                        })
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = node.name, color = c.text, fontSize = 13.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(text = node.proto, color = c.text3, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    } else {
                        QyField(
                            value = key,
                            onValueChange = { key = it },
                            label = if (type == "NameRegex") "正则（FilterKey）" else "关键词（FilterKey）",
                            placeholder = if (type == "NameRegex") "(?i)(HK|香港)" else "香港",
                        )
                    }
                    if (!canSave) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "名称不能为空；关键词/正则类型需填 FilterKey，手动选择需至少选一个节点",
                            color = c.bad, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { editingFilter = null }) {
                            Text(text = "返回列表", color = c.text2, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(
                            enabled = canSave,
                            onClick = {
                                onSaveFilter(
                                    editing.copy(
                                        name = name.trim(), type = type, source = source,
                                        key = key.trim(), items = selectedItems.toList(),
                                    ),
                                )
                                editingFilter = null
                            },
                        ) {
                            Text(text = "保存", color = if (canSave) c.accent else c.text3, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                val editing = editingChain
                if (editing == null) {
                    if (state.chains.isEmpty()) EmptyState("暂无链式代理，点下方「+ 新增」创建")
                    state.chains.forEach { chain ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = chain.name, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = chainTexts[chain.id] ?: "",
                                    color = c.text3, fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace, lineHeight = 15.sp,
                                )
                            }
                            TextButton(onClick = { editingChain = chain }) {
                                Text(text = "编辑", color = c.accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = { pendingDeleteChain = chain }) {
                                Text(text = "删除", color = c.bad, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                            QySwitch(checked = chain.on, onCheckedChange = { onToggleChain(chain.id) })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TopActionButton(
                        text = "+ 新增链路",
                        primary = true,
                        onClick = { editingChain = ChainItem(id = "", name = "", relay = "", exit = "", on = true) },
                    )
                    Spacer(Modifier.height(6.dp))
                    InfoNote("启用的链路会在 YAML 里为落地节点写入 dialer-proxy，经由中转节点出站。")
                } else {
                    var name by remember(editing.id, editing.name) { mutableStateOf(editing.name) }
                    var relay by remember(editing.id) { mutableStateOf(editing.relay) }
                    var exit by remember(editing.id) { mutableStateOf(editing.exit) }
                    val canSave = name.isNotBlank() && relay.isNotBlank() && exit.isNotBlank() && relay != exit
                    FormLabel(if (editing.id.isBlank()) "新增链路" else "编辑链路")
                    Spacer(Modifier.height(8.dp))
                    QyField(value = name, onValueChange = { name = it }, label = "链路名称", placeholder = "如：香港中转 → 美国落地")
                    Spacer(Modifier.height(10.dp))
                    FormLabel("中转节点（relay）")
                    Spacer(Modifier.height(6.dp))
                    NodePickList(nodes = pickableNodes, selectedId = relay, onSelect = { relay = it })
                    Spacer(Modifier.height(10.dp))
                    FormLabel("落地节点（exit）")
                    Spacer(Modifier.height(6.dp))
                    NodePickList(nodes = pickableNodes, selectedId = exit, onSelect = { exit = it })
                    if (!canSave) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "名称不能为空，中转与落地需各选一个且不能相同",
                            color = c.bad, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { editingChain = null }) {
                            Text(text = "返回列表", color = c.text2, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(
                            enabled = canSave,
                            onClick = {
                                onSaveChain(editing.copy(name = name.trim(), relay = relay, exit = exit))
                                editingChain = null
                            },
                        ) {
                            Text(text = "保存", color = if (canSave) c.accent else c.text3, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) {
                Text(text = "完成", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    pendingDeleteFilter?.let { f ->
        ConfirmDialog(
            title = "删除节点筛选",
            message = "确定删除「${f.name}」？",
            onConfirm = { onDeleteFilter(f.id) },
            onDismiss = { pendingDeleteFilter = null },
        )
    }
    pendingDeleteChain?.let { chain ->
        ConfirmDialog(
            title = "删除链式代理",
            message = "确定删除「${chain.name}」？落地节点的 dialer-proxy 会随之移除。",
            onConfirm = { onDeleteChain(chain.id) },
            onDismiss = { pendingDeleteChain = null },
        )
    }
}
