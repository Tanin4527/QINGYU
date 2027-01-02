package cc.tanin.qingyu.ui

import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.ProxyGroup
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * FIX-196：从 QingyuViewModel.kt 原样抽离的首批独立纯函数（零行为变更）。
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
