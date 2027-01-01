package cc.tanin.qingyu.core.adapter.transform

import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyProviderSpec
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSetSpec
import java.security.MessageDigest
import java.util.Locale

/**
 * 轻羽 · 转换管线（A-04，M1/M2）
 *
 * 输入 IR [QingyuConfig]，输出清洗后的 IR + [LossReport]，纯函数、
 * 零 android.* / Compose 依赖，不做网络请求、不读文件。步骤：
 *
 * 1. 假节点过滤：机场提示信息假节点（剩余流量 / 到期 / 官网等，
 *    与 v0.3.4 起 UniversalResourceParser 的判定对齐）从 proxies
 *    与策略组成员中移除，指向它的规则一并丢弃，全部记 LossReport；
 * 2. 节点 / 策略组 / 规则集去重：同名保留首次出现，丢弃记报告；
 * 3. 纯中文订阅防串组：proxy-provider（订阅）名清洗成 slug 后
 *    为空（纯中文 / 纯符号）时，改用原名 SHA-256 前 8 位拼
 *    `qingyu-sub-pool-<hash>`（与 SubscriptionMerger /
 *    ProfileUiSync 的 SUB-53 规则一致）；不同订阅 slug 撞车时
 *    全部追加原名短哈希后缀。改名只取决于原名本身、与订阅
 *    列表顺序无关，策略组的 `use:`（及占位成员）引用同步改写，
 *    多订阅乱序输入不串组；
 * 4. 规则归一化：交给 [RuleNormalizer]（别名 / 去重 / FINAL 置末）；
 * 5. 稳定排序：名称注册表类集合（proxyProviders / ruleSets 按名、
 *    策略组 `use:` 按名）做确定性排序；顺序有语义的集合
 *    （proxies / proxyGroups / 组成员 / rules）只去重保序，
 *    绝不重排用户顺序与规则优先级。
 *
 * 幂等：对输出再跑一遍管线，结构（及据此渲染的字节）不变；
 * 已规范的配置不产生新的损失条目（未知规则类型、空策略组等
 * 仍存在的事实性提示除外）。所有丢失 / 降级 / 改名都记入
 * LossReport，零静默丢失；报告只写名称与原因，不写订阅 URL
 * 等可能含令牌的字段（LossItem 本身还会再脱敏一层）。
 */
object TransformPipeline {

    data class Options(
        /** 过滤机场提示信息假节点（默认开）。 */
        val filterFakeInfoNodes: Boolean = true,
        /** 纯中文 / 撞 slug 的订阅 provider 名改确定性短哈希名（默认开）。 */
        val canonicalizeProviderNames: Boolean = true,
        /** 规则别名归一化与去重（默认开）。 */
        val normalizeRules: Boolean = true,
    )

    data class Result(
        val config: QingyuConfig,
        val lossReport: LossReport = LossReport.EMPTY,
    )

    fun transform(config: QingyuConfig, options: Options = Options()): Result {
        val losses = mutableListOf<LossItem>()

        // ---- 1. 节点：trim、假节点过滤、同名去重（保首次） ----
        val fakeNames = LinkedHashSet<String>()
        val proxies = mutableListOf<ProxySpec>()
        val seenProxyNames = HashSet<String>()
        for (proxy in config.proxies) {
            val name = proxy.name.trim()
            if (name.isEmpty()) {
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "proxy.name.blank",
                    sourceItem = proxy.type,
                    reason = "节点名为空，已丢弃",
                )
                continue
            }
            if (options.filterFakeInfoNodes && proxy !is ProxySpec.BuiltIn &&
                isFakeInfoNodeName(name)
            ) {
                fakeNames += name
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "proxy.fake-info",
                    sourceItem = name,
                    reason = "机场提示信息假节点（剩余流量 / 到期 / 官网等），不是真实节点，已过滤",
                )
                continue
            }
            if (!seenProxyNames.add(name)) {
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "proxy.duplicate-name",
                    sourceItem = name,
                    reason = "同名节点已存在，保留首次出现，后续同名节点已丢弃",
                )
                continue
            }
            proxies += if (name == proxy.name) proxy else renameProxy(proxy, name)
        }
        val proxyNames = proxies.mapTo(HashSet()) { it.name }

        // ---- 2. 订阅 provider：防串组改名、去重、按名稳定排序 ----
        val providerOutcome = canonicalizeProviders(config.proxyProviders, options, losses)
        val providers = providerOutcome.providers
        val providerRenames = providerOutcome.renames

        // ---- 3. 策略组：trim、成员去重保序、引用改写、同名去重 ----
        val groupNameSet = config.proxyGroups.mapTo(HashSet()) { it.name.trim() }
        val groups = mutableListOf<ProxyGroupSpec>()
        val seenGroupNames = HashSet<String>()
        for (group in config.proxyGroups) {
            val name = group.name.trim()
            if (name.isEmpty()) {
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "proxy-group.name.blank",
                    sourceItem = group.type.name,
                    reason = "策略组名为空，已丢弃",
                )
                continue
            }
            if (!seenGroupNames.add(name)) {
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "proxy-group.duplicate-name",
                    sourceItem = name,
                    reason = "同名策略组已存在，保留首次出现，后续同名策略组已丢弃",
                )
                continue
            }
            val members = mutableListOf<String>()
            for (rawMember in group.proxies) {
                var member = rawMember.trim()
                if (member.isEmpty()) continue
                if (member in fakeNames && member !in proxyNames) {
                    losses += LossItem(
                        severity = LossSeverity.INFO,
                        code = "proxy-group.member-removed",
                        sourceItem = "$name <- $member",
                        reason = "成员是已过滤的假节点，已从策略组移除",
                    )
                    continue
                }
                // 占位成员若指向被改名的订阅 provider，同步改写；
                // 与真实节点 / 策略组同名时以节点 / 组为准，不改写。
                val renamed = providerRenames[member]
                if (renamed != null && member !in proxyNames && member !in groupNameSet) {
                    member = renamed
                }
                if (member !in members) members += member
            }
            val use = group.use
                .map { providerRenames[it.trim()] ?: it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
            val cleaned = group.copy(name = name, proxies = members, use = use)
            if (members.isEmpty() && use.isEmpty()) {
                losses += LossItem(
                    severity = LossSeverity.APPROXIMATED,
                    code = "proxy-group.empty",
                    sourceItem = name,
                    reason = "策略组清洗后无成员也无订阅来源，保留原组，渲染时由目标核心决定如何处理",
                )
            }
            groups += cleaned
        }

        // ---- 4. 规则集：trim、同名去重、按名稳定排序 ----
        val ruleSets = mutableListOf<RuleSetSpec>()
        val seenRuleSetNames = HashSet<String>()
        for (ruleSet in config.ruleSets) {
            val name = ruleSet.name.trim()
            if (name.isEmpty()) {
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "rule-set.name.blank",
                    sourceItem = ruleSet.type.name,
                    reason = "规则集名为空，已丢弃",
                )
                continue
            }
            if (!seenRuleSetNames.add(name)) {
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "rule-set.duplicate-name",
                    sourceItem = name,
                    reason = "同名规则集已存在，保留首次出现，后续同名规则集已丢弃",
                )
                continue
            }
            ruleSets += if (name == ruleSet.name) ruleSet else ruleSet.copy(name = name)
        }
        ruleSets.sortBy { it.name }

        // ---- 5. 规则：指向假节点的规则丢弃，其余交给 RuleNormalizer ----
        val survivingRules = config.rules.filter { rule ->
            val policy = rule.policy.trim()
            val pointsToFake = policy in fakeNames && policy !in proxyNames &&
                policy !in seenGroupNames
            if (pointsToFake) {
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "rule.policy.fake-info",
                    sourceItem = "${rule.type.trim()},${rule.payload.trim()},$policy",
                    reason = "规则策略指向已过滤的假节点，已丢弃该规则",
                )
            }
            !pointsToFake
        }
        val rules = if (options.normalizeRules) {
            val normalized = RuleNormalizer.normalize(survivingRules)
            losses += normalized.lossReport.items
            normalized.rules
        } else {
            survivingRules
        }

        val cleaned = config.copy(
            proxies = proxies,
            proxyGroups = groups,
            proxyProviders = providers,
            rules = rules,
            ruleSets = ruleSets,
            extensions = config.extensions.toSortedMap(),
        )
        return Result(cleaned, LossReport(losses))
    }

    // ============================================================ 订阅防串组

    private class ProviderOutcome(
        val providers: List<ProxyProviderSpec>,
        /** 原名 -> 规范名，仅含实际改名的条目。 */
        val renames: Map<String, String>,
    )

    private fun canonicalizeProviders(
        input: List<ProxyProviderSpec>,
        options: Options,
        losses: MutableList<LossItem>,
    ): ProviderOutcome {
        val trimmed = mutableListOf<ProxyProviderSpec>()
        for (provider in input) {
            val name = provider.name.trim()
            if (name.isEmpty()) {
                losses += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "proxy-provider.name.blank",
                    sourceItem = provider.type,
                    reason = "订阅 provider 名为空，已丢弃",
                )
                continue
            }
            trimmed += if (name == provider.name) provider else provider.copy(name = name)
        }
        if (!options.canonicalizeProviderNames) {
            return ProviderOutcome(dedupeProviders(trimmed, losses).sortedBy { it.name }, emptyMap())
        }

        // slug 撞车判定只看名字集合，与列表顺序无关：
        // 同一 slug 对应多个不同原名时，全部改确定性哈希名，谁都不占便宜。
        val namesBySlug = trimmed.groupBy { slugOf(it.name) }
        val collidingSlugs = namesBySlug
            .filterValues { specs -> specs.map { it.name }.distinct().size > 1 }
            .keys

        val renamed = trimmed.map { provider ->
            val canonical = canonicalProviderName(provider.name, collidingSlugs)
            if (canonical == provider.name) provider else provider.copy(name = canonical)
        }
        val disambiguated = disambiguateProviderNames(renamed)
        val deduped = dedupeProviders(disambiguated, losses).sortedBy { it.name }

        // 原名 -> 最终名映射：同名原 provider 内容不同被拆名时，
        // 引用无法区分归属，指向按名排序后的第一个并在报告中说明。
        val renames = LinkedHashMap<String, String>()
        for ((original, final) in trimmed.zip(disambiguated)) {
            if (original.name != final.name && original.name !in renames) {
                renames[original.name] = final.name
            }
        }
        for ((original, final) in renames) {
            losses += LossItem(
                severity = LossSeverity.INFO,
                code = "proxy-provider.renamed",
                sourceItem = original,
                reason = "订阅名已改为确定性规范名 $final（防纯中文 / slug 撞车串组），策略组引用已同步改写",
            )
        }
        return ProviderOutcome(deduped, renames)
    }

    /**
     * 单个订阅名的规范名：slug 非空且不撞车时原样保留（不打扰已有
     * 配置）；slug 为空（纯中文 / 纯符号）时用短哈希名；slug 撞车
     * 时全部追加原名短哈希。已是规范形态的名字再次进入结果不变。
     */
    private fun canonicalProviderName(name: String, collidingSlugs: Set<String>): String {
        val slug = slugOf(name)
        return when {
            slug.isEmpty() -> PROVIDER_PREFIX + "pool-" + shortHash(name)
            slug in collidingSlugs ->
                PROVIDER_PREFIX + slug.take(24) + "-" + shortHash(name)
            else -> name
        }
    }

    /**
     * 改名后仍同名但内容不同的 provider（同名订阅、或哈希名与已有
     * 条目撞上）：全部追加内容短哈希后缀拆开，顺序无关；
     * 内容完全相同的留给去重。哈希只进名字，不进报告。
     */
    private fun disambiguateProviderNames(
        providers: List<ProxyProviderSpec>,
    ): List<ProxyProviderSpec> {
        val byName = providers.groupBy { it.name }
        if (byName.values.none { specs -> specs.distinct().size > 1 }) return providers
        return providers.map { provider ->
            val siblings = byName.getValue(provider.name)
            if (siblings.distinct().size <= 1) {
                provider
            } else {
                provider.copy(name = provider.name + "-" + shortHash(provider.toString()))
            }
        }
    }

    private fun dedupeProviders(
        providers: List<ProxyProviderSpec>,
        losses: MutableList<LossItem>,
    ): List<ProxyProviderSpec> {
        val seen = HashSet<ProxyProviderSpec>()
        val out = mutableListOf<ProxyProviderSpec>()
        for (provider in providers) {
            if (seen.add(provider)) {
                out += provider
            } else {
                losses += LossItem(
                    severity = LossSeverity.INFO,
                    code = "proxy-provider.duplicate",
                    sourceItem = provider.name,
                    reason = "与先前订阅 provider 完全相同，已去重",
                )
            }
        }
        return out
    }

    /**
     * 订阅名 -> 合成 provider 名，与 SubscriptionMerger /
     * ProfileUiSync 的 SUB-53 规则完全一致：小写、非 `[a-z0-9_-]`
     * 折叠为 `-`、去首尾 `-`、截断 24 字符；清洗后为空（纯中文 /
     * 纯符号）用 `pool-<原名 SHA-256 前 8 位>`；空名回落 `pool`。
     * 结果与订阅列表顺序无关，不同纯中文订阅互不串组。
     */
    fun providerNameForSubscriptionName(subscriptionName: String): String {
        val trimmed = subscriptionName.trim()
        val slug = slugOf(trimmed)
        return PROVIDER_PREFIX + when {
            slug.isNotEmpty() -> slug.take(24)
            trimmed.isEmpty() -> "pool"
            else -> "pool-" + shortHash(trimmed)
        }
    }

    private fun slugOf(name: String): String =
        name.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9_-]+"), "-").trim('-')

    /** 确定性短哈希（SHA-256 前 8 位 hex），与 SUB-53 完全一致。 */
    private fun shortHash(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            .take(8)

    private const val PROVIDER_PREFIX = "qingyu-sub-"

    // ============================================================ 假节点

    // 与 UniversalResourceParser.FAKE_INFO_PATTERNS（v0.3.4）对齐；
    // 管线层不反向依赖解析层，故在此保留一份判定，改动时两处同步。
    private val FAKE_INFO_PATTERNS = listOf(
        Regex("(?i)(剩余流量|已用流量|流量剩余|总流量|流量重置|距离下次|下次重置|重置剩余|套餐到期|到期时间|到期日|过期时间|有效期至?|套餐信息|订阅信息|更新订阅|订阅更新|官方网站|官网|官方群|群组|发布页|最新地址|备用网址)"),
        Regex("(?i)(剩余|到期|重置|过期|有效)[:：]?\\s*\\d+(\\.\\d+)?\\s*(天|日|小时|分钟|个月|年|GB|TB|MB|G|M)"),
        Regex("(?i)(?<![A-Za-z])(traffic|expire|expired|expiration|reset|remaining|website|official|renew)(?![A-Za-z])"),
    )

    /**
     * 节点名是不是机场订阅里的「提示信息假节点」。
     * 例：`剩余流量：114.53 GB`、`官网：example.com` -> true；
     * `香港 01`、`US-LA-02` -> false。
     */
    fun isFakeInfoNodeName(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty()) return false
        return FAKE_INFO_PATTERNS.any { it.containsMatchIn(n) }
    }

    // ============================================================ 小工具

    private fun renameProxy(proxy: ProxySpec, name: String): ProxySpec = when (proxy) {
        is ProxySpec.Shadowsocks -> proxy.copy(name = name)
        is ProxySpec.Vmess -> proxy.copy(name = name)
        is ProxySpec.Vless -> proxy.copy(name = name)
        is ProxySpec.Trojan -> proxy.copy(name = name)
        is ProxySpec.Hysteria2 -> proxy.copy(name = name)
        is ProxySpec.Tuic -> proxy.copy(name = name)
        is ProxySpec.Socks5 -> proxy.copy(name = name)
        is ProxySpec.Http -> proxy.copy(name = name)
        is ProxySpec.WireGuard -> proxy.copy(name = name)
        is ProxySpec.AnyTls -> proxy.copy(name = name)
        is ProxySpec.ShadowsocksR -> proxy.copy(name = name)
        is ProxySpec.Hysteria -> proxy.copy(name = name)
        is ProxySpec.Snell -> proxy.copy(name = name)
        is ProxySpec.BuiltIn -> proxy.copy(name = name)
        is ProxySpec.Unknown -> proxy.copy(name = name)
    }
}
