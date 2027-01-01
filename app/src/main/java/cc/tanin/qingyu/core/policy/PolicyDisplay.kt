package cc.tanin.qingyu.core.policy

import cc.tanin.qingyu.core.model.ProxyGroup
import java.util.Locale

/**
 * v0.3.13：策略展示层纯逻辑（不依赖 android.* / Compose，JVM 单测可直接覆盖）。
 *
 * 1. **彻底隐藏内部 provider 占位 ID**（如 `qingyu-sub-kitty` 或命中 `useProviders` 的 provider 名）：
 *    - 绝不把内部占位名裸展示成「当前：qingyu-sub-kitty」或成员按钮；
 *    - 展示为「无匹配节点」/「订阅筛选无命中」等友好文案，且不参与无效点选；
 *    - 仅在展示层处理，**绝不改动 mihomo YAML / `use:` 语义**。
 * 2. **嵌套策略组穿透**：[resolveEffectiveTarget] 沿选中项一层层穿透到真实末端节点
 *    （如「香港节点 → 🇭🇰 Hong Kong 03」），带 visited 防环、最多 [MAX_DEPTH] 层嵌套。
 * 3. **策略组引导文案**：[groupHint] 按 `type` 给出准确的 url-test / fallback / load-balance / select 说明。
 * 4. **可用策略内置项收敛**：[isCoreBuiltinPolicy] 区分常用核心内置策略与 REJECT 兼容变体。
 */
data class EffectiveTarget(
    /** 可直接用于摘要行的展示文本：如「香港节点 → 🇭🇰 Hong Kong 03」或「香港节点 → 无匹配节点」。 */
    val display: String,
    /** 穿透后的末端节点 / 内置项 id；末端是内部占位名或空组时为 null。 */
    val leafId: String?,
    /** 穿透经过的成员 id（从当前组选中项开始：嵌套组 + 末端）。 */
    val chain: List<String>,
    /** 末端是否落到「无匹配节点」（内部 provider 占位名 / 空组 / 空成员 / 空选择）。 */
    val unresolved: Boolean,
    /** 是否检测到循环引用（A → B → A）。 */
    val cycle: Boolean,
    /** 是否因超过最大嵌套层数（[PolicyDisplay.MAX_DEPTH]）而停止。 */
    val truncated: Boolean,
)

object PolicyDisplay {

    /** 嵌套穿透最多层数（防止极端配置无限递归）。 */
    const val MAX_DEPTH = 6

    const val UNMATCHED_SHORT = "无匹配节点"
    const val UNMATCHED_DETAIL = "无匹配节点（未命中筛选条件）"
    const val SUB_FILTER_EMPTY = "订阅筛选无命中"
    const val CYCLE_LABEL = "循环引用"
    const val TRUNCATED_LABEL = "…"
    const val PROVIDER_PREFIX = "qingyu-sub-"
    const val COMPAT_BUILTIN_NOTE = "mihomo 兼容映射，实际按 REJECT 处理"

    /** ProfileUiSync 内部标记前缀（`__qingyu_*`），不是真正的 provider 名。 */
    private const val MARKER_PREFIX = "__qingyu_"

    /** mihomo 原生支持 / 常用核心内置策略：主列表常显，其余 REJECT-* 变体默认折叠。 */
    private val CORE_BUILTIN = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")

    fun isCoreBuiltinPolicy(name: String): Boolean =
        name.trim().uppercase(Locale.US) in CORE_BUILTIN

    /** 是否为内核自动决定出口的策略组（不支持 PUT /proxies/{group} 手动切换）。 */
    fun isAutoGroupType(type: String): Boolean =
        type.trim().lowercase(Locale.US) in setOf("url-test", "fallback", "load-balance", "relay")

    /** 是否允许用户在界面中手动点选成员。 */
    fun isManualSelectable(type: String): Boolean = !isAutoGroupType(type)

    /** 策略组简短中文类型标签（区分手动 vs 自动）。 */
    fun shortTypeLabel(type: String): String = when (type.trim().lowercase(Locale.US)) {
        "select" -> "手动"
        "url-test" -> "自动优选"
        "fallback" -> "故障转移"
        "load-balance" -> "自动均衡"
        "ssid" -> "按网络"
        "relay" -> "链式"
        else -> type
    }

    /** 判断成员键 [memberId] 与当前已选键 [selected] 是否指向同一成员（兼容 node.id 与 node.name）。 */
    fun matchesSelection(memberId: String, selected: String?, labels: Map<String, String>): Boolean {
        val sel = selected?.trim().orEmpty()
        if (sel.isEmpty()) return false
        if (memberId == sel) return true
        val selName = labels[sel]?.trim()
        if (!selName.isNullOrEmpty() && selName == memberId) return true
        val memName = labels[memberId]?.trim()
        if (!memName.isNullOrEmpty() && memName == sel) return true
        return false
    }

    /**
     * 是否是内部 provider 占位名：
     * - 形如 `qingyu-sub-*` 的合成占位名；
     * - 或命中该组 `useProviders` 声明的 provider 名（排除 `__qingyu_*` 内部标记）。
     */
    fun isInternalProviderPlaceholder(item: String, group: ProxyGroup? = null): Boolean {
        val t = item.trim()
        if (t.isEmpty()) return false
        if (t.startsWith(PROVIDER_PREFIX)) return true
        val declared = group?.useProviders.orEmpty()
        return declared.any { p ->
            val d = p.trim()
            d.isNotEmpty() && !d.startsWith(MARKER_PREFIX) && d == t
        }
    }

    /** 成员按钮 / 已选文案的友好展示名：占位名统一替换为「订阅筛选无命中」，不裸露内部 id。 */
    fun memberLabel(item: String, group: ProxyGroup, labels: Map<String, String>): String =
        if (isInternalProviderPlaceholder(item, group)) SUB_FILTER_EMPTY
        else labels[item]?.takeIf { it.isNotBlank() } ?: item.ifBlank { "-" }

    /** 组内成员是否全部是内部 provider 占位名（空组不算，返回 false）。 */
    fun allMembersPlaceholder(group: ProxyGroup): Boolean =
        group.items.isNotEmpty() && group.items.all { isInternalProviderPlaceholder(it, group) }

    /** 策略组展开卡片顶部引导文案（按 `type`，与 mihomo 语义一致）。 */
    fun groupHint(type: String): String = when (type.trim().lowercase(Locale.US)) {
        "url-test" -> "自动测速优选最低延迟节点（以下为组内候选）"
        "fallback" -> "按顺序自动故障切换（前者不可用时切换）"
        "load-balance" -> "按策略自动负载均衡分发"
        "select" -> "选择成员（点一下切换）"
        else -> "成员列表"
    }

    /**
     * 解析策略组「当前选中 → 真实末端目标」：
     * - 当前选中是普通节点 / 内置项 → 直接返回其显示名；
     * - 当前选中是另一个策略组 → 穿透该组当前选中项继续解析，展示为 `外层 → 内层 → 末端`；
     * - 当前选中（或穿透后的某一层）是内部 provider 占位名 / 空组 → 末端显示「无匹配节点」；
     * - 循环引用（如 A → B → A）→ 追加「循环引用」并停止；
     * - 嵌套超过 [maxDepth] 层 → 追加 `…` 并标记 [EffectiveTarget.truncated]。
     *
     * @param group 起始策略组（其自身 `id` / `name` 会先加入 visited，防止绕回自己）
     * @param groupsById 策略组索引（调用方应同时按 `id` 与 `name` 建键）
     * @param groupSelections 组 id → 当前选中成员 id（也兼容存节点 id、而成员列表存节点名的形态，见下）
     * @param labels id → 显示名（节点名 / 策略组名）；同时用作 node.id → node.name 的映射，
     *   使「选择存 node.id、[ProxyGroup.items] 存 node.name」时仍能命中选中项，
     *   避免折叠摘要回落到第一个成员、与展开卡片不一致
     */
    fun resolveEffectiveTarget(
        group: ProxyGroup,
        groupsById: Map<String, ProxyGroup>,
        groupSelections: Map<String, String>,
        labels: Map<String, String>,
        maxDepth: Int = MAX_DEPTH,
    ): EffectiveTarget {
        val chain = ArrayList<String>()
        val parts = ArrayList<String>()
        val visited = HashSet<String>()
        visited.add(group.id)
        if (group.name.isNotBlank()) visited.add(group.name)
        var current = group
        var depth = 0
        val depthLimit = maxDepth.coerceAtLeast(0)
        while (true) {
            val sel = selectedIdOf(current, groupsById, groupSelections, labels)
            if (sel.isNullOrBlank()) {
                parts.add(UNMATCHED_SHORT)
                return EffectiveTarget(
                    display = parts.joinToString(SEP),
                    leafId = null,
                    chain = chain,
                    unresolved = true,
                    cycle = false,
                    truncated = false,
                )
            }
            if (isInternalProviderPlaceholder(sel, current)) {
                chain.add(sel)
                parts.add(UNMATCHED_SHORT)
                return EffectiveTarget(
                    display = parts.joinToString(SEP),
                    leafId = null,
                    chain = chain,
                    unresolved = true,
                    cycle = false,
                    truncated = false,
                )
            }
            // 注意：不在这里排除「指向自己」——交给下面的 visited 判定，自环（A → A）统一报「循环引用」
            val nested = groupsById[sel]
            if (nested != null) {
                val nestedKeys = listOf(sel, nested.id, nested.name).filter { it.isNotBlank() }
                if (nestedKeys.any { it in visited }) {
                    parts.add(CYCLE_LABEL)
                    return EffectiveTarget(
                        display = parts.joinToString(SEP),
                        leafId = null,
                        chain = chain,
                        unresolved = false,
                        cycle = true,
                        truncated = false,
                    )
                }
                if (depth >= depthLimit) {
                    parts.add(TRUNCATED_LABEL)
                    return EffectiveTarget(
                        display = parts.joinToString(SEP),
                        leafId = null,
                        chain = chain,
                        unresolved = false,
                        cycle = false,
                        truncated = true,
                    )
                }
                parts.add(labelOf(nested, sel, labels))
                chain.add(sel)
                nestedKeys.forEach { visited.add(it) }
                current = nested
                depth++
                continue
            }
            // 末端：真实节点 / 内置项 / 未知 id（原样展示但不会是内部占位名）
            chain.add(sel)
            parts.add(labels[sel]?.takeIf { it.isNotBlank() } ?: sel)
            return EffectiveTarget(
                display = parts.joinToString(SEP),
                leafId = sel,
                chain = chain,
                unresolved = false,
                cycle = false,
                truncated = false,
            )
        }
    }

    private const val SEP = " → "

    private fun labelOf(group: ProxyGroup, id: String, labels: Map<String, String>): String =
        labels[id]?.takeIf { it.isNotBlank() }
            ?: labels[group.id]?.takeIf { it.isNotBlank() }
            ?: group.name.takeIf { it.isNotBlank() }
            ?: id

    /**
     * 策略组当前选中的成员 id：选择有效则用选择，否则回落第一个成员。有效判定兼容三种形态：
     * 1. 选择直接在成员列表里，或指向某个策略组（id / name 键）；
     * 2. 选择存的是 node.id（如 `sub_123456`）、成员列表存的是 node.name
     *    （ProfileUiSync 展开形态）：经 [labels] 把 id 映射回 name 后命中成员列表即有效。
     *    此时仍返回原始 id，使末端 `leafId` 保持 node.id（调用方按 id 查延迟），
     *    展示名则由 [labels] 给出；若映射到的成员名是内部 provider 占位名，
     *    返回该成员名，让上层走「无匹配节点」分支而不是把 id 当真实节点展示。
     * 映射不到成员列表的选择（节点已不在组内 / 无 label）仍视为失效，回落第一个成员。
     */
    private fun selectedIdOf(
        group: ProxyGroup,
        groupsById: Map<String, ProxyGroup>,
        selections: Map<String, String>,
        labels: Map<String, String>,
    ): String? {
        val sel = selections[group.id]?.trim()
        if (!sel.isNullOrEmpty()) {
            if (sel in group.items || groupsById.containsKey(sel)) return sel
            val mappedName = labels[sel]?.trim()?.takeIf { it.isNotEmpty() }
            if (mappedName != null && mappedName in group.items) {
                return if (isInternalProviderPlaceholder(mappedName, group)) mappedName else sel
            }
        }
        return group.items.firstOrNull()
    }
}
