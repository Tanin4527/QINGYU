package cc.tanin.qingyu.ui

import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ProxyGroup
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * FIX-196 / FIX-198：从 QingyuViewModel.kt 原样抽离的独立纯函数（零行为变更）。
 *
 * 保持包名 cc.tanin.qingyu.ui 与原有签名不变，既有调用点（含跨文件 import）无需改动。
 * 本文件只放无副作用的格式化 / 解析 / 选择回落等纯辅助函数，不持有状态、不做 IO。
 */

/** id → 显示名映射（节点与策略组）。列表逐项查表用，避免每次重组都线性扫描 nodes/groups。 */
fun buildItemLabels(state: AppState): Map<String, String> {
    val map = HashMap<String, String>(state.nodes.size + state.groups.size)
    state.nodes.forEach { map[it.id] = it.name }
    state.groups.forEach { map[it.id] = it.name }
    return map
}

/** 当前策略组选中的成员 id（失效时回落到第一个成员）。 */
fun selectedItemId(state: AppState, group: ProxyGroup): String {
    val sel = state.groupSelections[group.id]
    if (sel != null && (group.items.contains(sel) || state.groups.any { it.id == sel } || state.nodes.any { it.id == sel })) {
        return sel
    }
    return group.items.firstOrNull() ?: "direct"
}

/**
 * HOTFIX-103：首页出口优先读主入口组（与 PoliciesScreen.preferredMainGroupId 同口径：
 * 名称含「主策略 / 节点选择 / Proxy / 兜底」），否则第一个多成员 select 组；
 * 都没有时才回落到第一个有成员的组，避免死锁在第一个地区组（如香港）。
 */
fun preferredMainExitGroup(groups: List<ProxyGroup>): ProxyGroup? {
    val keywords = listOf("主策略", "节点选择", "proxy", "兜底")
    return groups.firstOrNull { g -> keywords.any { k -> g.name.lowercase().contains(k) } }
        ?: groups.firstOrNull { it.type == "select" && it.items.size > 1 }
        ?: groups.firstOrNull { it.items.isNotEmpty() }
}

/**
 * ALIVE-112：解析 GET /proxies 中叶子节点的真实 `alive`（名称 → 是否存活）。
 *
 * 只收带显式布尔 `alive` 字段的叶子条目：策略组（select / url-test 等）的 alive
 * 是成员聚合值，不能当叶子计数；DIRECT / REJECT / COMPATIBLE / GLOBAL 等内置占位
 * 永远「存活」，混进来会让「全部叶子 alive=false」永远不成立，必须剔除。
 * 字段缺失 / 类型不对 / 响应不是 JSON 时返回空表，表示「未知」，调用方不得据此降级。
 */
fun parseLeafAlive(body: String): Map<String, Boolean> {
    val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        ?: return emptyMap()
    val proxies = runCatching { root["proxies"]?.jsonObject }.getOrNull() ?: return emptyMap()
    val groupTypes = setOf("select", "selector", "url-test", "urltest", "fallback", "load-balance", "loadbalance", "relay")
    val placeholders = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL")
    val out = HashMap<String, Boolean>()
    for ((key, el) in proxies) {
        val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
        val name = key.trim().ifBlank {
            runCatching { obj["name"]?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim().orEmpty()
        }
        if (name.isBlank() || name.uppercase() in placeholders) continue
        val type = runCatching { obj["type"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            ?.trim()?.lowercase().orEmpty()
        if (type in groupTypes) continue
        val alive = runCatching { obj["alive"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
            ?: continue
        out[name] = alive
    }
    return out
}

/**
 * ALIVE-112：真实 alive 证据是否要求首页强降级。
 *
 * [leafAlive] 为空（未读到 / 字段未知）时返回 false，绝不凭未知误报；
 * 全部叶子 `alive=false` 时为 true；当前出口叶子明确 `alive=false` 时也为 true
 * （select 组不会自动切到备选，出口流量实际已断，不能因别处有活节点报已连接）。
 * [exitLeafName] 为当前出口叶子名（解析不出时传内核 now / 降级前原选择），
 * 出口为 DIRECT 等内置策略或全局直连模式时不降级。
 */
fun liveExitDegraded(state: AppState, leafAlive: Map<String, Boolean>, exitLeafName: String): Boolean {
    if (!state.connected || state.mode == "direct" || leafAlive.isEmpty()) return false
    val exit = exitLeafName.trim()
    if (exit.uppercase() in setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")) return false
    if (leafAlive.values.none { it }) return true
    return exit.isNotEmpty() && leafAlive[exit] == false
}

/** UI-105：核心组无可用成员时 mihomo 在 /proxies 里回的占位名，以及界面统一的无出口文案。 */
const val COMPATIBLE_EXIT = "COMPATIBLE"
const val NO_AVAILABLE_EXIT_LABEL = "无可用节点 / 代理拉取失败"

/**
 * UI-105：沿主入口组逐层解析真实出口成员键；任一层出现 COMPATIBLE、空选择、
 * 或已失效的旧选择（不在成员里且查无节点 / 组，如订阅拉取失败后残留的旧节点名）
 * 都返回 null，绝不回落到第一个成员伪造健康出口。无显式选择时才用组内首成员
 * （与内核默认选择一致）。
 */
private fun resolveExitMemberKey(state: AppState): String? {
    var group = preferredMainExitGroup(state.groups) ?: return null
    var guard = 0
    while (guard < 8) {
        guard++
        val explicit = state.groupSelections[group.id]?.trim()
        val sel = explicit ?: group.items.firstOrNull()?.trim().orEmpty()
        if (sel.isBlank() || sel.equals(COMPATIBLE_EXIT, ignoreCase = true)) return null
        val asGroup = state.groups.firstOrNull { it.id == sel || it.name == sel }
        if (asGroup != null) {
            group = asGroup
            continue
        }
        val known = sel in group.items ||
            // provider 组在界面侧可能没有成员列表，内核 now 同步回来的真实节点名仍是出口真相。
            group.items.isEmpty() ||
            state.nodes.any { it.id == sel || it.name == sel } ||
            sel.uppercase() in setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")
        return if (known) sel else null
    }
    return null
}

/** 主入口组的当前出口名称（仪表盘「当前节点」）；无可用出口时如实显示无可用节点。 */
fun currentExitLabel(state: AppState): String {
    val sel = resolveExitMemberKey(state) ?: return NO_AVAILABLE_EXIT_LABEL
    return YamlExporter.itemLabel(state, sel)
}

/** 当前出口所属节点（用于延迟 bento 卡片）；无可用出口 / 出口为内置策略时为 null。 */
fun currentExitNode(state: AppState): NodeItem? {
    val sel = resolveExitMemberKey(state) ?: return null
    return state.nodes.firstOrNull { it.id == sel || it.name == sel }
}

/** 真实节点（剔除内置策略占位），与首页节点计数口径一致。 */
private fun realNodes(state: AppState): List<NodeItem> =
    state.nodes.filter { !it.builtin && it.source != "builtin" }

/**
 * ALIVE-112：首页连接态是否必须降级为「连接异常」。
 *
 * ALIVE-109 只在出口标签等于无可用文案时降级；但内核 `now` 仍指向真实节点名
 * （如 Hong Kong 03）时，即使该节点与全部叶子节点都已 `alive=false`、测速全失败，
 * 出口链仍能解析出节点名，首页便继续报「已连接」。因此降级判定不能只看标签：
 * 连接态下出口链解析不出可用成员（COMPATIBLE / 空选择 / 失效旧选择）即为异常；
 * 全局直连模式不依赖代理出口，不因代理节点全死误报。
 * 真实 `alive` 证据由周期同步写入 COMPATIBLE 选择（见 syncLiveProxySelections），
 * 本函数是 Dashboard 顶部标签与主标题共用的唯一判定口径。
 */
fun dashboardExitUnavailable(state: AppState): Boolean {
    if (!state.connected || state.mode == "direct") return false
    return resolveExitMemberKey(state) == null
}

/**
 * ALIVE-109：当前真实选中节点所在的地区 / 策略组名（首页「当前节点」卡片点击时传出，
 * 避免为空或固定落到某个地区）。沿主入口组逐层跟随选择，返回直接选中出口节点的那一层组名；
 * 出口无可用（COMPATIBLE 等）时返回出问题那一层组名；链路走不通时回落到包含已选节点的组，
 * 再回落主入口组名，都没有才为空串。
 */
fun currentExitGroupName(state: AppState): String {
    var group = preferredMainExitGroup(state.groups)
    var guard = 0
    while (group != null && guard < 8) {
        guard++
        val explicit = state.groupSelections[group.id]?.trim()
        val sel = explicit ?: group.items.firstOrNull()?.trim().orEmpty()
        if (sel.isBlank() || sel.equals(COMPATIBLE_EXIT, ignoreCase = true)) return group.name
        val asGroup = state.groups.firstOrNull { it.id == sel || it.name == sel }
        if (asGroup != null) {
            group = asGroup
            continue
        }
        // sel 是出口节点（或内置策略）：当前这一层就是它所在的地区 / 策略组。
        return group.name
    }
    val selected = realNodes(state).firstOrNull { node ->
        state.groupSelections.values.any { it == node.id || it == node.name }
    }
    if (selected != null) {
        state.groups.firstOrNull { g -> g.items.any { it == selected.id || it == selected.name } }
            ?.let { return it.name }
    }
    return preferredMainExitGroup(state.groups)?.name.orEmpty()
}

/**
 * ALIVE-109：未连接时「已选节点」的显示名。连接期间内核回 COMPATIBLE 会把选择写成占位名，
 * 断开后绝不能把「无可用节点 / 代理拉取失败」粘连在已选节点上：优先用仍有效的出口链，
 * 其次用任一策略组里仍保存的真实节点选择（用户原本选中的节点），再回落到主入口组链路上的
 * 第一个真实成员 / 第一个真实节点；确实一个真实节点都没有时才显示无可用文案。
 * 仅供未连接展示，连接态的出口真相仍以 [currentExitLabel] 为准，不用本函数伪造健康出口。
 */
fun selectedExitLabel(state: AppState): String {
    resolveExitMemberKey(state)?.let { return YamlExporter.itemLabel(state, it) }
    val reals = realNodes(state)
    if (reals.isEmpty()) return NO_AVAILABLE_EXIT_LABEL
    // 用户原本选中的节点：任一组的保存选择仍指向真实节点时用它（主入口组优先）。
    val mainGroup = preferredMainExitGroup(state.groups)
    val orderedSelections = buildList {
        mainGroup?.let { state.groupSelections[it.id]?.let(::add) }
        addAll(state.groupSelections.values)
    }
    for (sel in orderedSelections) {
        val node = reals.firstOrNull { it.id == sel.trim() || it.name == sel.trim() }
        if (node != null) return node.name
    }
    // 选择已被 COMPATIBLE 覆盖（如连接异常时进程被杀、重启后未连接）：回落主入口组
    // 链路上的第一个真实成员，至少显示用户所在地区的真实节点名而非粘连文案。
    var group = mainGroup
    var guard = 0
    while (group != null && guard < 8) {
        guard++
        val firstReal = group.items.firstNotNullOfOrNull { item ->
            reals.firstOrNull { it.id == item || it.name == item }
        }
        if (firstReal != null) return firstReal.name
        val nextSel = state.groupSelections[group.id]?.trim().orEmpty()
        group = state.groups.firstOrNull { it.id == nextSel || it.name == nextSel }
            ?: group.items.firstNotNullOfOrNull { item ->
                state.groups.firstOrNull { it.id == item || it.name == item }
            }
    }
    return reals.first().name
}
