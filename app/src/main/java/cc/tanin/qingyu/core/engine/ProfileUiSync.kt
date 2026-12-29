package cc.tanin.qingyu.core.engine

import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.RuleItem
import cc.tanin.qingyu.core.model.SubItem
import cc.tanin.qingyu.core.parser.UniversalResourceParser
import java.security.MessageDigest
import java.util.Locale

/**
 * 配置档案 → 界面 的同步结果（v0.3.1）。
 *
 * [groups] / [rules] 为从 mihomo / Clash YAML 原文里真实解析出的策略组与规则；
 * [groupCount] / [ruleCount] 方便日志与界面摘要直接使用（恒等于列表大小）。
 */
data class SyncedProfileUi(
    val groups: List<ProxyGroup>,
    val rules: List<RuleItem>,
    val groupCount: Int = groups.size,
    val ruleCount: Int = rules.size,
)

/**
 * 轻羽 v0.3.1 · 激活配置的界面同步器（纯 Kotlin，JVM 可测，不依赖 android.*）。
 *
 * 给定一份合法的 mihomo / Clash YAML 原文，提取其中的真实：
 * - **`proxy-groups:`** → `List<ProxyGroup>`：保留 `name`、`type`（select / url-test / fallback /
 *   load-balance / relay / ssid）、`proxies` 成员列表（若组带 `use:` 订阅（proxy-providers）名称，
 *   也一并补进成员列表，保证只靠订阅选节点的策略组在界面里不是空组）、`filter`、`url`、`interval`、
 *   `tolerance`、`strategy` / `algorithm`（映射到 [ProxyGroup.algorithm]）。
 * - **`rules:`** → `List<RuleItem>`：保留规则类型（`matchType`）、匹配内容（`pattern`）、策略目标
 *   （`target` / `action`）、`noResolve`（`no-resolve`）、`on = true`，并自动生成友好名称。
 *   mihomo 的 `MATCH` 兜底规则会归一化为轻羽应用内的规范类型 `FINAL`（规则页顶部 Final 卡直接显示真实兜底策略）。
 *
 * 解析器同时支持 **块风格**（`- name: ...` + 缩进子键 / 块级 `proxies:` 列表）与 **流风格**
 * （`- { name: ..., type: ..., proxies: [...] }` 以及顶层 `proxy-groups: [ {...}, {...} ]`），
 * 并正确处理 YAML 单引号（`''` 转义）、双引号（`\"` 等转义）与行内注释（` # ...`）。
 *
 * 约定：同步出的 `ProxyGroup.id` **就是策略组名称本身**（与 mihomo REST 控制器 `PUT /proxies/{name}`
 * 的路径段一致），因此规则里的策略目标名、策略组成员里的嵌套策略组名都能直接对应上。
 */
object ProfileUiSync {

    /** 支持的策略组类型（与 mihomo 保持一致）。 */
    val GROUP_TYPES: List<String> = listOf("select", "url-test", "fallback", "load-balance", "relay", "ssid")

    private const val DEFAULT_TEST_URL = "http://cp.cloudflare.com/generate_204"

    // ============================================================ 入口

    /** 解析 YAML 里的 `proxy-groups:` 与 `rules:`；空文本 / 没有对应顶层键时返回空结果（不抛异常）。 */
    fun parse(yaml: String): SyncedProfileUi {
        if (yaml.isBlank()) return SyncedProfileUi(emptyList(), emptyList())
        val groupsSection = extractSection(yaml, "proxy-groups")
        val rulesSection = extractSection(yaml, "rules")
        val groups = groupsSection?.let { parseGroups(it) }.orEmpty()
        val rules = rulesSection?.let { parseRules(it) }.orEmpty()
        return SyncedProfileUi(groups = groups, rules = rules, groupCount = groups.size, ruleCount = rules.size)
    }

    // ============================================================ v0.3.8 按真实节点展开筛选策略组

    /** 内置出站 / 策略名：不算 provider 占位名，也不参与节点正则匹配。 */
    private val BUILTIN_ITEM_NAMES = setOf(
        "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
    )

    private fun isBuiltinItem(name: String): Boolean {
        val u = name.trim().uppercase(Locale.US)
        if (u in BUILTIN_ITEM_NAMES) return true
        return u.startsWith("REJECT")
    }

    /**
     * CFG-25：`exclude-filter:` / `include-all*` 在 [ProxyGroup] 里没有对应字段（Models.kt 不在本单
     * filesTouched 内），解析 YAML 时以内部标记存进 [ProxyGroup.useProviders]，展开时解码；
     * 标记绝不进 items、绝不显示为成员。后续给 ProxyGroup 加正式字段时应迁移掉这套标记。
     */
    internal const val MARKER_EXCLUDE_FILTER = "__qingyu_exclude_filter__:"
    internal const val MARKER_INCLUDE_ALL = "__qingyu_include_all__"
    internal const val MARKER_INCLUDE_ALL_PROXIES = "__qingyu_include_all_proxies__"
    internal const val MARKER_INCLUDE_ALL_PROVIDERS = "__qingyu_include_all_providers__"

    /** 真实节点（展开候选池用）：保留订阅归属，`use:` 隔离靠它。 */
    private data class RealNode(val name: String, val source: String, val subId: String)

    /** [SubscriptionMerger] 合成 provider 名前缀：`qingyu-sub-<订阅名 slug>`。 */
    private const val PROVIDER_PREFIX = "qingyu-sub-"

    /**
     * MAP-30 / SUB-53：订阅名 → 合成 provider 名，与 [SubscriptionMerger] 的 slug 规则保持一致
     * （小写、非 `[a-z0-9_-]` 折叠为 `-`、去首尾 `-`、截断 24 字符）。非空订阅名若清洗后
     * 为空（纯中文 / 纯符号等无 ASCII 字符），改用原名（trim 后）SHA-256 前 8 位拼
     * `pool-<hash>`：不同纯中文订阅互不冲突且与订阅列表顺序无关，不再退化成
     * `pool` / `pool_2` 串组；空名仍回落 `pool`。注意真实 provider 名还可能因 YAML 里
     * 已有同名条目被追加 `_2` 等后缀，或复用配置里已有的 provider 键名；调用方拿到
     * [SubscriptionMerger.Result.providerKey] 时应以它为准覆盖映射里的对应项，
     * 本函数只是无实际键名时的确定性推导。
     */
    fun providerNameForSubscriptionName(subscriptionName: String): String {
        val trimmed = subscriptionName.trim()
        val slug = trimmed.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]+"), "-").trim('-')
        return PROVIDER_PREFIX + when {
            slug.isNotEmpty() -> slug.take(24)
            trimmed.isEmpty() -> "pool"
            else -> "pool-" + shortHash(trimmed)
        }
    }

    /** SUB-53：确定性短哈希（SHA-256 前 8 位 hex），与 [SubscriptionMerger] 完全一致。 */
    private fun shortHash(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            .take(8)

    /**
     * MAP-30：由订阅列表构建 [expandGroupsWithNodes] 的 `subscriptionProviders` 映射
     * （`subId → qingyu-sub-<slug>`）。两个订阅名 slug 相同（或截断后相同）时，后者按
     * 列表顺序追加 `_2`、`_3`……避免两个订阅映射到同一个 provider 名而串组；
     * `id` 为空的订阅跳过，重复 `id` 只保留第一次出现。
     */
    fun subscriptionProviderMap(subscriptions: List<SubItem>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val used = HashSet<String>()
        for (sub in subscriptions) {
            val subId = sub.id.trim()
            if (subId.isEmpty() || subId in out) continue
            val base = providerNameForSubscriptionName(sub.name)
            var provider = base
            var n = 2
            while (!used.add(provider)) {
                provider = "${base}_$n"
                n++
            }
            out[subId] = provider
        }
        return out
    }

    /**
     * v0.3.8 + CFG-25：把带 `filter:` / `use:` / `exclude-filter:` / `include-all*` 的策略组按用户真实节点
     * （订阅 / 手动添加，自动剔除内置策略与机场提示假节点）展开成界面可直接点选的成员列表，严格对齐 mihomo：
     * - 显式 `proxies:` 成员（DIRECT / REJECT / 其他策略组名 / 精确节点名）保持在最上方，顺序不变；
     * - 候选池只来自组声明的来源：`use:` 的 provider 节点、`include-all-proxies` 的本地节点、
     *   `include-all-providers` 的全部订阅节点、`include-all` 的全部真实节点（取并集、按节点顺序、同名去重）；
     * - `use:` 归属按节点 [NodeItem.subId]（或 source）与 provider 名匹配，多订阅互不串组；
     *   MAP-30：真实 provider 名是 `qingyu-sub-<订阅名 slug>`，而节点只有 `sub_######` 形式的
     *   subId，两者天然对不上，调用方应通过 [subscriptionProviders]（`subId → provider 名`，
     *   可用 [subscriptionProviderMap] 由订阅列表构建）补齐对应关系，隔离才真实生效；
     *   映射值也可以直接写订阅名 / slug，会自动补 `qingyu-sub-` 前缀再匹配；
     * - 提供了非空映射时，`qingyu-sub-*` 是本应用自己的命名空间、映射即权威清单：
     *   映射里查不到、或对应订阅当前没有节点的 `qingyu-sub-*` 组严格不回落到其他订阅
     *   （保留 provider 占位名），绝不串组；
     * - 空映射（旧调用）保持兼容回落：只有一个订阅的节点时 `qingyu-sub-*` 组只取该订阅
     *   节点（不混入本地节点）；多订阅且归属完全未知时回落到全部真实节点，避免界面变空组
     *   （兼容回落，非 mihomo 语义）；非 `qingyu-sub-*` 的外部 provider（如模板自带的
     *   `iKeLee`）归属未知时同样回落全部真实节点，行为与旧版一致；
     * - 只有 `filter:`、没有 `use:` / `include-all*` 的组不拉任何节点（mihomo 里 filter 只过滤 use/include-all* 的成员）；
     *   旧持久化状态丢了 useProviders、只剩 provider 占位名时，按旧行为回落全部真实节点；
     * - `filter:` 命中且不被 `exclude-filter:` 命中才入组；两者都大小写敏感，仅正则显式写 `(?i)` 才忽略大小写；
     * - 非法正则（filter 或 exclude-filter）时原样保留该组，绝不崩溃；
     * - 没有任何命中节点时保留原成员（provider 占位名），界面不会变成空组；
     * - 幂等：对展开结果再次调用不会重复追加节点。
     */
    fun expandGroupsWithNodes(
        groups: List<ProxyGroup>,
        nodes: List<NodeItem>,
        subscriptionProviders: Map<String, String> = emptyMap(),
    ): List<ProxyGroup> {
        if (groups.isEmpty() || nodes.isEmpty()) return groups
        val groupNames = groups.mapTo(HashSet()) { it.name.trim() }
        val realNodes = ArrayList<RealNode>()
        for (n in nodes) {
            if (n.builtin || n.source == "builtin") continue
            val nodeName = n.name.trim()
            if (nodeName.isEmpty()) continue
            if (UniversalResourceParser.isFakeInfoNodeName(nodeName)) continue
            realNodes.add(RealNode(nodeName, n.source.trim(), n.subId.trim()))
        }
        if (realNodes.isEmpty()) return groups
        val nodeNameSet = realNodes.mapTo(HashSet()) { it.name }
        val normalizedProviders = normalizeSubscriptionProviders(subscriptionProviders)
        var changedAny = false
        val out = ArrayList<ProxyGroup>(groups.size)
        for (g in groups) {
            val declaredUse = g.useProviders.map { it.trim() }
                .filter { it.isNotEmpty() && !isGroupMarker(it) }
            val excludeFilter = g.useProviders.firstOrNull { it.startsWith(MARKER_EXCLUDE_FILTER) }
                ?.removePrefix(MARKER_EXCLUDE_FILTER)?.trim().orEmpty()
            val includeAll = MARKER_INCLUDE_ALL in g.useProviders
            val includeAllProxies = MARKER_INCLUDE_ALL_PROXIES in g.useProviders
            val includeAllProviders = MARKER_INCLUDE_ALL_PROVIDERS in g.useProviders
            val providers = providerPlaceholders(g, groupNames, nodeNameSet)
            val filter = g.filter.trim()
            val hasSource = declaredUse.isNotEmpty() || includeAll || includeAllProxies ||
                includeAllProviders || providers.isNotEmpty()
            if (!hasSource) {
                // mihomo 语义：filter/exclude-filter 只过滤 use/include-all* 的成员，单独出现不拉节点
                out.add(g)
                continue
            }
            val candidates = candidateNodeNames(
                realNodes, declaredUse, includeAll, includeAllProxies, includeAllProviders,
                legacyPlaceholderOnly = declaredUse.isEmpty() && !includeAll && !includeAllProxies && !includeAllProviders,
                subscriptionProviders = normalizedProviders,
            )
            val filterRegex = if (filter.isEmpty()) null else compileNodeFilter(filter)
            if (filter.isNotEmpty() && filterRegex == null) {
                out.add(g)
                continue
            }
            val excludeRegex = if (excludeFilter.isEmpty()) null else compileNodeFilter(excludeFilter)
            if (excludeFilter.isNotEmpty() && excludeRegex == null) {
                out.add(g)
                continue
            }
            val matched = candidates.filter { name ->
                (filterRegex == null || runCatching { filterRegex.containsMatchIn(name) }.getOrDefault(false)) &&
                    (excludeRegex == null || !runCatching { excludeRegex.containsMatchIn(name) }.getOrDefault(false))
            }
            val explicit = g.items.filter { it !in providers }.distinct()
            val matchedNew = matched.filter { it !in explicit }
            val nextItems = when {
                matchedNew.isNotEmpty() -> (explicit + matchedNew).distinct()
                // 已展开过（真实节点都在 explicit 里）：保持展开结果，不再把 provider 占位名加回来
                matched.isNotEmpty() -> explicit.distinct()
                // 没有任何命中节点：保留原成员（provider 占位名），界面不会变成空组
                else -> (explicit + providers).distinct()
            }
            if (nextItems == g.items) {
                out.add(g)
            } else {
                changedAny = true
                out.add(g.copy(items = nextItems))
            }
        }
        return if (changedAny) out else groups
    }

    private fun isGroupMarker(entry: String): Boolean =
        entry.startsWith(MARKER_EXCLUDE_FILTER) || entry == MARKER_INCLUDE_ALL ||
            entry == MARKER_INCLUDE_ALL_PROXIES || entry == MARKER_INCLUDE_ALL_PROVIDERS

    /**
     * MAP-30：规范化调用方传入的订阅映射。键为 subId（去空白）；值同时保留原文与
     * `qingyu-sub-<slug>` 形式，所以映射值写完整 provider 名、订阅名或 slug 都能命中。
     * 空键 / 空值的条目丢弃，规范化后为空即视为未提供映射（旧调用兼容回落）。
     */
    private fun normalizeSubscriptionProviders(
        subscriptionProviders: Map<String, String>,
    ): Map<String, Set<String>> {
        if (subscriptionProviders.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Set<String>>()
        for ((rawSubId, rawProvider) in subscriptionProviders) {
            val subId = rawSubId.trim()
            val provider = rawProvider.trim()
            if (subId.isEmpty() || provider.isEmpty()) continue
            val names = LinkedHashSet<String>()
            names.add(provider)
            names.add(providerNameForSubscriptionName(provider.removePrefix(PROVIDER_PREFIX)))
            out[subId] = (out[subId].orEmpty() + names)
        }
        return out
    }

    /**
     * 节点是否属于某个 `use:` provider：subId / source 与 provider 名一致、provider 是
     * 合成名 `qingyu-sub-<subId>`，或 MAP-30 映射里该节点 subId 对应的 provider 名命中。
     * 映射若被反着传（provider 名 → subId）也能命中，避免调用方方向写反就静默串组。
     */
    private fun belongsToProvider(
        node: RealNode,
        providers: List<String>,
        subscriptionProviders: Map<String, Set<String>>,
    ): Boolean {
        val mappedNames = if (node.subId.isEmpty()) emptySet()
            else subscriptionProviders[node.subId].orEmpty()
        return providers.any { p ->
            p == node.subId || p == node.source ||
                (p.startsWith(PROVIDER_PREFIX) && p.removePrefix(PROVIDER_PREFIX) == node.subId) ||
                p in mappedNames ||
                (node.subId.isNotEmpty() && node.subId in subscriptionProviders[p].orEmpty())
        }
    }

    /**
     * CFG-25 + MAP-30 候选池：`use:` 归属节点 ∪ include-all* 节点，按原节点顺序、同名只留第一个。
     * 归属判定顺序：映射 / 直接匹配命中 → 只用命中节点；提供了非空映射且 `use:` 全是
     * `qingyu-sub-*` 却无人命中 → 严格空池（映射为权威清单，不串到其他订阅）；
     * 空映射且只有一个订阅时 `qingyu-sub-*` 只取该订阅节点；其余归属完全未知的情况
     * （旧数据 subId 对不上 provider 名、外部 provider）回落全部真实节点，避免空组。
     */
    private fun candidateNodeNames(
        realNodes: List<RealNode>,
        declaredUse: List<String>,
        includeAll: Boolean,
        includeAllProxies: Boolean,
        includeAllProviders: Boolean,
        legacyPlaceholderOnly: Boolean,
        subscriptionProviders: Map<String, Set<String>>,
    ): List<String> {
        val useAttributed = if (declaredUse.isEmpty()) emptyList()
            else realNodes.filter { belongsToProvider(it, declaredUse, subscriptionProviders) }
        val onlyQingyuProviders = declaredUse.isNotEmpty() &&
            declaredUse.all { it.startsWith(PROVIDER_PREFIX) }
        val usePool: Set<RealNode> = when {
            declaredUse.isEmpty() -> emptySet()
            useAttributed.isNotEmpty() -> useAttributed.toSet()
            // MAP-30：有映射时 qingyu-sub-* 查不到 / 对应订阅无节点，严格不回落串组
            onlyQingyuProviders && subscriptionProviders.isNotEmpty() -> emptySet()
            onlyQingyuProviders -> {
                // 空映射单订阅：qingyu-sub-* 必然是这唯一订阅的 provider，只取其节点（含旧数据里 subId 为空的订阅节点）
                val subIds = realNodes.mapNotNull { it.subId.takeIf { id -> id.isNotEmpty() } }.toSet()
                if (subIds.size == 1) {
                    realNodes.filter {
                        it.subId == subIds.single() || (it.source == "sub" && it.subId.isEmpty())
                    }.toSet()
                } else {
                    realNodes.toSet() // 多订阅归属未知：兼容回落
                }
            }
            else -> realNodes.toSet() // 外部 provider 归属未知：兼容回落
        }
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (node in realNodes) {
            val inPool = legacyPlaceholderOnly || includeAll || node in usePool ||
                (includeAllProxies && node.source != "sub") ||
                (includeAllProviders && node.source == "sub")
            if (inPool && seen.add(node.name)) out.add(node.name)
        }
        return out
    }

    /**
     * 识别组里的 provider 占位名：优先用 [ProxyGroup.useProviders]（解析 YAML 时记录的 `use:` 列表）；
     * 旧持久化状态没有该字段时，对带 filter 的组回落到「既不是组名 / 内置策略 / 真实节点」的成员。
     */
    private fun providerPlaceholders(g: ProxyGroup, groupNames: Set<String>, nodeNames: Set<String>): Set<String> {
        val declared = g.useProviders.map { it.trim() }.filter { it.isNotEmpty() && !isGroupMarker(it) }.toSet()
        if (declared.isNotEmpty()) return declared
        // 带 CFG-25 标记的组来源已明确，不再把显式成员误判成 provider 占位名
        if (g.useProviders.any { isGroupMarker(it.trim()) }) return emptySet()
        if (g.filter.isBlank()) return emptySet()
        val out = HashSet<String>()
        for (item in g.items) {
            val t = item.trim()
            if (t.isEmpty()) continue
            if (t in groupNames || t in nodeNames || isBuiltinItem(t)) continue
            out.add(item)
        }
        return out
    }

    /**
     * 编译节点过滤正则（CFG-25）：与 mihomo regexp2 一致，默认大小写敏感，
     * 仅正则显式含 `(?i)`（含 `(?i:...)` 作用域写法）时忽略大小写，不再无条件 IGNORE_CASE；
     * 兼容命名分组 `(?P<name>...)`；非法正则返回 null（调用方原样保留策略组，绝不崩溃）。
     */
    internal fun compileNodeFilter(raw: String): Regex? {
        val pattern = raw.trim().replace("(?P<", "(?<")
        if (pattern.isEmpty()) return null
        return runCatching { Regex(pattern) }.getOrNull()
    }

    // ============================================================ 内部结构

    private data class YLine(val indent: Int, val text: String)

    private sealed interface SectionValue {
        data class Flow(val text: String) : SectionValue
        data class Block(val lines: List<YLine>) : SectionValue
    }

    private class ParsedMapping {
        val scalars = LinkedHashMap<String, String>()
        val lists = LinkedHashMap<String, MutableList<String>>()
    }

    // ============================================================ 顶层 section 抽取

    private fun normalize(raw: String): String =
        raw.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')

    private fun extractSection(yaml: String, key: String): SectionValue? {
        val rawLines = normalize(yaml).split('\n')
        var i = 0
        while (i < rawLines.size) {
            val noComment = stripComment(rawLines[i]).trimEnd()
            if (noComment.isBlank() || leadingIndent(noComment) != 0) {
                i++
                continue
            }
            val kv = splitKeyValue(noComment)
            if (kv == null || unquoteScalar(kv.first) != key) {
                i++
                continue
            }
            val rest = kv.second.trim()
            if (rest.startsWith("[")) {
                // 顶层流式列表：proxy-groups: [{...}, {...}] / rules: ["...", "..."]（可跨多行）
                val buf = StringBuilder(rest)
                var j = i + 1
                while (bracketBalance(buf.toString()) > 0 && j < rawLines.size) {
                    val t = stripComment(rawLines[j]).trim()
                    if (t.isNotEmpty()) buf.append(' ').append(t)
                    j++
                }
                return SectionValue.Flow(stripOuter(buf.toString(), '[', ']'))
            }
            if (rest.isNotEmpty()) {
                // 非列表值（如 rules: none）——视为空
                return SectionValue.Block(emptyList())
            }
            // 块风格：一直收集到下一个顶层键（缩进 0 且不是序列项 `-`）
            val block = ArrayList<YLine>()
            var j = i + 1
            while (j < rawLines.size) {
                val nc = stripComment(rawLines[j]).trimEnd()
                if (nc.isBlank()) {
                    j++
                    continue
                }
                val ind = leadingIndent(nc)
                val text = nc.substring(ind).trimEnd()
                val isDash = text == "-" || text.startsWith("- ")
                if (ind == 0 && !isDash) break
                block.add(YLine(ind, text))
                j++
            }
            return SectionValue.Block(block)
        }
        return null
    }

    // ============================================================ proxy-groups

    private fun parseGroups(section: SectionValue): List<ProxyGroup> {
        val out = LinkedHashMap<String, ProxyGroup>()
        when (section) {
            is SectionValue.Flow -> {
                for (part in splitTopLevel(section.text, ',')) {
                    val obj = part.trim()
                    if (!obj.startsWith("{")) continue
                    val g = buildGroup(parseFlowMap(obj)) ?: continue
                    if (!out.containsKey(g.id)) out[g.id] = g
                }
            }
            is SectionValue.Block -> {
                val lines = section.lines
                val baseIndent = lines.firstOrNull { it.text == "-" || it.text.startsWith("- ") }?.indent ?: return emptyList()
                val items = ArrayList<ArrayList<YLine>>()
                var cur: ArrayList<YLine>? = null
                for (line in lines) {
                    val isDash = line.text == "-" || line.text.startsWith("- ")
                    if (isDash && line.indent == baseIndent) {
                        cur = ArrayList()
                        items.add(cur)
                        val afterDash = line.text.substring(1)
                        val extra = leadingIndent(afterDash)
                        val content = afterDash.trimStart()
                        cur.add(YLine(line.indent + 1 + extra, content))
                    } else if (cur != null) {
                        cur.add(line)
                    }
                }
                for (itemLines in items) {
                    val g = parseGroupItem(itemLines) ?: continue
                    if (!out.containsKey(g.id)) out[g.id] = g
                }
            }
        }
        return out.values.toList()
    }

    private fun parseGroupItem(lines: List<YLine>): ProxyGroup? {
        val firstIdx = lines.indexOfFirst { it.text.isNotBlank() }
        if (firstIdx < 0) return null
        // 流式映射：- {name: ..., type: ..., proxies: [...]}
        if (lines[firstIdx].text.trimStart().startsWith("{")) {
            val buf = StringBuilder()
            var placed = false
            for (k in firstIdx until lines.size) {
                if (lines[k].text.isBlank()) continue
                if (placed) buf.append(' ')
                buf.append(lines[k].text.trim())
                placed = true
                if (bracketBalance(buf.toString()) <= 0) break
            }
            val text = buf.toString().trim()
            if (text.startsWith("{")) return buildGroup(parseFlowMap(text))
        }
        return buildGroup(parseBlockMapping(lines))
    }

    private fun parseBlockMapping(lines: List<YLine>): ParsedMapping {
        val out = ParsedMapping()
        var k = 0
        while (k < lines.size) {
            val line = lines[k]
            val text = line.text.trim()
            if (text.isEmpty()) {
                k++
                continue
            }
            if (text.startsWith("{")) {
                val buf = StringBuilder()
                var j = k
                while (j < lines.size) {
                    if (lines[j].text.isNotBlank()) {
                        if (buf.isNotEmpty()) buf.append(' ')
                        buf.append(lines[j].text.trim())
                    }
                    if (bracketBalance(buf.toString()) <= 0) break
                    j++
                }
                val fm = parseFlowMap(buf.toString().trim())
                fm.scalars.forEach { (key, v) -> if (!out.scalars.containsKey(key)) out.scalars[key] = v }
                fm.lists.forEach { (key, v) -> out.lists[key] = v.toMutableList() }
                k = if (j > k) j + 1 else k + 1
                continue
            }
            if (text == "-" || text.startsWith("- ")) {
                k++
                continue
            }
            val kv = splitKeyValue(text)
            if (kv == null) {
                k++
                continue
            }
            val key = unquoteScalar(kv.first).trim().lowercase(Locale.US)
            val rest = kv.second.trim()
            when {
                rest.startsWith("[") -> {
                    val buf = StringBuilder(rest)
                    var j = k + 1
                    while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                        val t = lines[j].text.trim()
                        if (t.isNotEmpty()) buf.append(' ').append(t)
                        j++
                    }
                    out.lists[key] = parseFlowSeq(buf.toString()).toMutableList()
                    k = j
                }
                rest.startsWith("{") -> {
                    // 嵌套流式映射（策略组里用不到）——跳过整段
                    val buf = StringBuilder(rest)
                    var j = k + 1
                    while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                        val t = lines[j].text.trim()
                        if (t.isNotEmpty()) buf.append(' ').append(t)
                        j++
                    }
                    k = j
                }
                rest.isNotEmpty() -> {
                    out.scalars[key] = unquoteScalar(rest)
                    k++
                }
                else -> {
                    // 块级序列（如 proxies:\n  - "a"\n  - "b"）
                    var j = k + 1
                    val child = ArrayList<YLine>()
                    while (j < lines.size) {
                        val c = lines[j]
                        val ct = c.text.trim()
                        if (ct.isEmpty()) {
                            j++
                            continue
                        }
                        val isDash = ct == "-" || ct.startsWith("- ")
                        if (c.indent > line.indent || (isDash && c.indent >= line.indent)) {
                            child.add(c)
                            j++
                        } else {
                            break
                        }
                    }
                    val seqLines = child.filter { it.text.trim() == "-" || it.text.trim().startsWith("- ") }
                    if (seqLines.isNotEmpty()) {
                        val values = ArrayList<String>()
                        for (c in seqLines) {
                            var item = c.text.trim().substring(1).trim()
                            if (item.isEmpty()) {
                                val pos = child.indexOf(c)
                                if (pos >= 0 && pos + 1 < child.size) item = child[pos + 1].text.trim()
                            }
                            if (item.isEmpty()) continue
                            if (item.startsWith("{")) {
                                val m = parseFlowMap(item)
                                val name = m.scalars["name"]
                                if (name != null) values.add(name)
                            } else {
                                val v = unquoteScalar(item)
                                if (v.isNotEmpty()) values.add(v)
                            }
                        }
                        out.lists[key] = values
                    }
                    k = if (j > k) j else k + 1
                }
            }
        }
        return out
    }

    private fun buildGroup(m: ParsedMapping): ProxyGroup? {
        val name = (m.scalars["name"] ?: return null).trim()
        if (name.isEmpty()) return null
        val type = m.scalars["type"]?.trim()?.lowercase(Locale.US).orEmpty().ifBlank { "select" }
        val proxies = m.lists["proxies"].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        val use = m.lists["use"].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        // proxies 在前；use 里的 proxy-providers 名称补在后面（仅 use 的策略组在界面里也不会是空组）
        val items = (proxies + use).distinct()
        val url = m.scalars["url"]?.trim().orEmpty().ifBlank { DEFAULT_TEST_URL }
        val interval = m.scalars["interval"]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 600
        val tolerance = m.scalars["tolerance"]?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 50
        val algorithm = m.scalars["strategy"]?.trim()?.ifBlank { null }
            ?: m.scalars["algorithm"]?.trim()?.ifBlank { null }
            ?: "PCC"
        val filter = m.scalars["filter"]?.trim().orEmpty()
        // CFG-25：exclude-filter / include-all* 无模型字段，以内部标记存 useProviders（不进 items）
        val markers = ArrayList<String>()
        val excludeFilter = m.scalars["exclude-filter"]?.trim().orEmpty()
        if (excludeFilter.isNotEmpty()) markers.add(MARKER_EXCLUDE_FILTER + excludeFilter)
        fun yamlBool(key: String): Boolean =
            m.scalars[key]?.trim()?.lowercase(Locale.US) in setOf("true", "yes", "on", "1")
        if (yamlBool("include-all")) markers.add(MARKER_INCLUDE_ALL)
        if (yamlBool("include-all-proxies")) markers.add(MARKER_INCLUDE_ALL_PROXIES)
        if (yamlBool("include-all-providers")) markers.add(MARKER_INCLUDE_ALL_PROVIDERS)
        return ProxyGroup(
            id = name,
            name = name,
            type = type,
            filter = filter,
            items = items,
            useProviders = use + markers,
            url = url,
            interval = interval,
            tolerance = tolerance,
            algorithm = algorithm,
        )
    }

    private fun parseFlowMap(raw: String): ParsedMapping {
        val out = ParsedMapping()
        val body = stripOuter(raw.trim(), '{', '}').trim()
        if (body.isEmpty()) return out
        for (part in splitTopLevel(body, ',')) {
            val kv = splitKeyValue(part.trim()) ?: continue
            val key = unquoteScalar(kv.first).trim().lowercase(Locale.US)
            val value = kv.second.trim()
            when {
                value.startsWith("[") -> out.lists[key] = parseFlowSeq(value).toMutableList()
                value.startsWith("{") -> Unit // 嵌套流式映射：策略组字段用不到
                value.isEmpty() -> out.scalars[key] = ""
                else -> out.scalars[key] = unquoteScalar(value)
            }
        }
        return out
    }

    private fun parseFlowSeq(raw: String): List<String> {
        val trimmed = raw.trim()
        val inner = if (trimmed.startsWith("[")) stripOuter(trimmed, '[', ']') else trimmed
        if (inner.isBlank()) return emptyList()
        val out = ArrayList<String>()
        for (part in splitTopLevel(inner, ',')) {
            val item = part.trim()
            if (item.isEmpty()) continue
            if (item.startsWith("{")) {
                val m = parseFlowMap(item)
                val v = m.scalars["name"] ?: m.scalars.values.firstOrNull().orEmpty()
                if (v.isNotEmpty()) out.add(v)
            } else {
                val v = unquoteScalar(item)
                if (v.isNotEmpty()) out.add(v)
            }
        }
        return out
    }

    // ============================================================ rules

    private fun parseRules(section: SectionValue): List<RuleItem> {
        val rawRules = ArrayList<String>()
        when (section) {
            is SectionValue.Flow -> rawRules.addAll(parseFlowSeq("[${section.text}]"))
            is SectionValue.Block -> {
                val lines = section.lines
                var i = 0
                while (i < lines.size) {
                    val text = lines[i].text.trim()
                    if (text == "-" || text.startsWith("- ")) {
                        var item = text.substring(1).trim()
                        if (item.isEmpty() && i + 1 < lines.size) {
                            item = lines[i + 1].text.trim()
                            i++
                        }
                        if (item.isNotEmpty()) rawRules.add(unquoteScalar(item))
                    }
                    i++
                }
            }
        }
        val out = ArrayList<RuleItem>()
        for ((idx, raw) in rawRules.withIndex()) {
            val rule = buildRule(raw, idx) ?: continue
            out.add(rule)
        }
        return out
    }

    private fun buildRule(raw: String, index: Int): RuleItem? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val fields = splitTopLevel(text, ',').map { it.trim() }
        if (fields.isEmpty() || fields[0].isBlank()) return null
        val typeRaw = fields[0].uppercase(Locale.US)
        if (typeRaw.any { it.isWhitespace() }) return null
        // mihomo 的 MATCH 兜底规则 → 轻羽规范类型 FINAL（与 Loon / 规则页 Final 卡一致）
        val isFinal = typeRaw == "MATCH" || typeRaw == "FINAL"
        var value = ""
        var targetRaw = ""
        var noResolve = false
        if (isFinal) {
            targetRaw = fields.getOrNull(1).orEmpty()
            for (i in 2 until fields.size) {
                if (fields[i].equals("no-resolve", ignoreCase = true)) noResolve = true
            }
        } else {
            value = fields.getOrNull(1).orEmpty()
            if (value.isBlank()) return null
            var targetFound = false
            for (i in 2 until fields.size) {
                val f = fields[i]
                if (f.equals("no-resolve", ignoreCase = true)) {
                    noResolve = true
                } else if (!targetFound && f.isNotBlank()) {
                    targetRaw = f
                    targetFound = true
                }
            }
        }
        if (targetRaw.isBlank()) return null
        val (action, target) = mapRuleTarget(targetRaw)
        val type = if (isFinal) "FINAL" else typeRaw
        return RuleItem(
            id = "yrule_${index + 1}",
            matchType = type,
            pattern = if (isFinal) "" else value,
            name = friendlyRuleName(type, value),
            action = action,
            target = target,
            on = true,
            noResolve = noResolve,
        )
    }

    /** mihomo 策略目标 → (action, target)：DIRECT / REJECT* 归一化，其余原样作为策略组 / 节点名。 */
    private fun mapRuleTarget(raw: String): Pair<String, String> {
        val p = raw.trim()
        val upper = p.uppercase(Locale.US)
        return when {
            upper == "DIRECT" -> "direct" to "direct"
            upper == "REJECT-DROP" -> "reject" to "REJECT-DROP"
            upper == "REJECT" || upper.startsWith("REJECT-") -> "reject" to "REJECT"
            else -> "proxy" to p
        }
    }

    private fun friendlyRuleName(type: String, value: String): String {
        if (type == "FINAL") return "Final 兜底"
        if (value.isBlank()) return type
        if (type == "AND" || type == "OR" || type == "NOT") return "$type 逻辑规则"
        if (type == "RULE-SET") return "规则集 $value"
        return if (value.length > 32) value.substring(0, 32) + "…" else value
    }

    // ============================================================ YAML 小工具（引号 / 注释 / 流式切分）

    /** 去掉行内注释（`#` 且位于行首或空白之后，且不在引号内）。 */
    private fun stripComment(line: String): String {
        var quote: Char? = null
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') {
                    i += 2
                    continue
                }
                if (ch == quote) {
                    if (quote == '\'' && i + 1 < line.length && line[i + 1] == '\'') {
                        i += 2
                        continue
                    }
                    quote = null
                }
                i++
                continue
            }
            if (ch == '"' || ch == '\'') {
                quote = ch
            } else if (ch == '#' && (i == 0 || line[i - 1].isWhitespace())) {
                return line.substring(0, i)
            }
            i++
        }
        return line
    }

    /** 找第一个不在引号 / 括号内的 `:`，拆成 key 与 value。 */
    private fun splitKeyValue(text: String): Pair<String, String>? {
        var quote: Char? = null
        var depth = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') {
                    i += 2
                    continue
                }
                if (ch == quote) {
                    if (quote == '\'' && i + 1 < text.length && text[i + 1] == '\'') {
                        i += 2
                        continue
                    }
                    quote = null
                }
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                '[', '{', '(' -> depth++
                ']', '}', ')' -> depth = (depth - 1).coerceAtLeast(0)
                ':' -> if (depth == 0) {
                    val k = text.substring(0, i).trim()
                    if (k.isEmpty()) return null
                    return k to text.substring(i + 1).trim()
                }
            }
            i++
        }
        return null
    }

    /** 按顶层分隔符切分（尊重单 / 双引号、`[]` `{}` `()` 嵌套）。 */
    private fun splitTopLevel(text: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                sb.append(ch)
                if (quote == '"' && ch == '\\' && i + 1 < text.length) {
                    sb.append(text[i + 1])
                    i += 2
                    continue
                }
                if (ch == quote) {
                    if (quote == '\'' && i + 1 < text.length && text[i + 1] == '\'') {
                        sb.append('\'')
                        i += 2
                        continue
                    }
                    quote = null
                }
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    quote = ch
                    sb.append(ch)
                }
                '[', '{', '(' -> {
                    depth++
                    sb.append(ch)
                }
                ']', '}', ')' -> {
                    depth = (depth - 1).coerceAtLeast(0)
                    sb.append(ch)
                }
                sep -> if (depth == 0) {
                    out.add(sb.toString())
                    sb.setLength(0)
                } else {
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
            i++
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    /** 去掉 YAML 标量外层引号：双引号处理常见转义，单引号处理 `''`。 */
    fun unquoteScalar(raw: String): String {
        val s = raw.trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return unescapeDouble(s.substring(1, s.length - 1))
        }
        if (s.length >= 2 && s.startsWith("'") && s.endsWith("'")) {
            return s.substring(1, s.length - 1).replace("''", "'")
        }
        return s
    }

    private fun unescapeDouble(s: String): String {
        if (!s.contains('\\')) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'u' -> {
                        if (i + 5 < s.length) {
                            val code = s.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                                continue
                            }
                        }
                        sb.append(n)
                    }
                    else -> sb.append(n)
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun stripOuter(text: String, open: Char, close: Char): String {
        var s = text.trim()
        if (s.startsWith(open.toString())) s = s.substring(1)
        if (s.endsWith(close.toString())) s = s.substring(0, s.length - 1)
        return s
    }

    /** `[` `{` 与 `]` `}` 的净深度（忽略引号内的括号）。 */
    private fun bracketBalance(text: String): Int {
        var depth = 0
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') {
                    i += 2
                    continue
                }
                if (ch == quote) {
                    if (quote == '\'' && i + 1 < text.length && text[i + 1] == '\'') {
                        i += 2
                        continue
                    }
                    quote = null
                }
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                '[', '{' -> depth++
                ']', '}' -> depth--
            }
            i++
        }
        return depth
    }

    private fun leadingIndent(s: String): Int {
        var n = 0
        while (n < s.length && (s[n] == ' ' || s[n] == '\t')) n++
        return n
    }
}
