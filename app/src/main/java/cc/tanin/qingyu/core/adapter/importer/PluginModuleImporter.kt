package cc.tanin.qingyu.core.adapter.importer

import cc.tanin.qingyu.core.adapter.ConfigImporter
import cc.tanin.qingyu.core.adapter.FormatSniffer
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.ImportResult
import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.SourceFormat
import cc.tanin.qingyu.core.adapter.ValidationIssue
import cc.tanin.qingyu.core.adapter.ValidationResult
import cc.tanin.qingyu.core.adapter.ValidationSeverity
import cc.tanin.qingyu.core.model.ConfigMetadata
import cc.tanin.qingyu.core.model.DnsSpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSetBehavior
import cc.tanin.qingyu.core.model.RuleSetSpec
import cc.tanin.qingyu.core.model.RuleSetType
import cc.tanin.qingyu.core.model.RuleSpec
import java.util.Locale

/**
 * 轻羽 · Loon 插件 / Surge 模块导入器（CONV-153）
 *
 * 支持 Loon `.plugin` / `.lpx` 与 Surge `.sgmodule`（本地文件与 URL
 * 拉取后的文本走同一入口，[ImportOptions.sourceName] 带文件名即可）：
 * - `[Rule]` 段转成 mihomo 规则 IR（[RuleSpec]）：域名 / IP / GEOIP /
 *   端口 / 进程 / 逻辑规则等直转，`DEST-PORT -> DST-PORT`、
 *   `FINAL -> MATCH`、`PROTOCOL,UDP -> NETWORK,UDP` 等别名归一；
 * - `RULE-SET,<url>,<policy>` 与 `DOMAIN-SET,<url>,<policy>` 转成
 *   规则集（[RuleSetSpec]，classical / domain behavior）加一条
 *   `RULE-SET,<name>,<policy>` 规则，合并到当前配置时由
 *   [mergeInto] 处理重名；
 * - `[Host]` 的纯 IP 映射写入 dns.hosts，非 IP 值记损失；
 * - `[Rewrite]` / `[URL Rewrite]` / `[Header Rewrite]` /
 *   `[Body Rewrite]` / `[Script]` / `[MITM]` / `[Map Local]` 等
 *   mihomo 暂不支持的段逐条写入 [LossReport]，code 形如
 *   `plugin.skipped-section.rewrite`，导入界面可用
 *   [LossReport.skippedSectionCounts] / [LossReport.summaryLines]
 *   按类型列出被跳过的条目数，绝不静默丢弃；
 * - Surge `#!arguments=name:default` 的默认值用于替换规则里的
 *   `{{{name}}}` 占位；无默认值的占位规则记 DROPPED，不猜策略。
 *
 * 纯 Kotlin、零 android.* / Compose 依赖；失败经 [ValidationResult]
 * 返回，不抛异常跨越契约边界。样例与测试一律使用 example.com 占位。
 */
class PluginModuleImporter : ConfigImporter {

    override val sourceFormat: String = "plugin-module"

    override fun canImport(input: String, hint: String): Boolean {
        if (input.isBlank()) return false
        val format = FormatSniffer.sniff(input, hint).format
        return format == SourceFormat.LOON_PLUGIN || format == SourceFormat.SURGE_MODULE
    }

    override fun importConfig(input: String, options: ImportOptions): ImportResult {
        if (input.isBlank()) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error("config.empty", "输入为空，无法导入"),
                sourceFormat = sourceFormat,
            )
        }
        val sniffed = FormatSniffer.sniff(input, options.sourceName)
        if (sniffed.format != SourceFormat.LOON_PLUGIN &&
            sniffed.format != SourceFormat.SURGE_MODULE
        ) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    "plugin-module.unrecognized",
                    "不是 Loon 插件 / Surge 模块（嗅探结果 ${sniffed.format.id}）：" +
                        "需要 #!name 元数据或 .plugin / .lpx / .sgmodule 来源，" +
                        "且只含 [Rule] / [Rewrite] / [Script] / [MITM] 等扩展段",
                ),
                sourceFormat = sourceFormat,
            )
        }
        val isSurge = sniffed.format == SourceFormat.SURGE_MODULE
        val formatId = sniffed.format.id
        val label = if (isSurge) "Surge 模块" else "Loon 插件"

        val text = input.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')
        val metadata = LinkedHashMap<String, String>()
        val arguments = LinkedHashMap<String, String>()
        val sections = LinkedHashMap<String, MutableList<String>>()
        val sectionTitles = LinkedHashMap<String, String>()
        var current = ""
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            val meta = METADATA_LINE.find(line)
            if (meta != null && current.isEmpty()) {
                val key = meta.groupValues[1].lowercase(Locale.US)
                val value = meta.groupValues[2].trim()
                if (key == "arguments") {
                    parseArgumentDefaults(value, arguments)
                } else if (value.isNotEmpty()) {
                    metadata[key] = value
                }
                continue
            }
            val section = SECTION_LINE.find(line)
            if (section != null) {
                val title = section.groupValues[1].trim()
                current = canonicalSection(title)
                sectionTitles.putIfAbsent(current, title)
                sections.getOrPut(current) { mutableListOf() }
                continue
            }
            if (current.isNotEmpty()) sections.getValue(current) += rawLine
        }

        val losses = mutableListOf<LossItem>()
        val rules = mutableListOf<RuleSpec>()
        val ruleSets = mutableListOf<RuleSetSpec>()
        val hosts = LinkedHashMap<String, String>()
        val pluginName = metadata["name"].orEmpty()
            .ifBlank { options.sourceName.substringBeforeLast('.') }
            .ifBlank { label }

        for ((section, lines) in sections) {
            val title = sectionTitles[section] ?: section
            when (section) {
                "rule" -> for (raw in lines) {
                    parseRuleLine(raw, pluginName, arguments, rules, ruleSets, losses)
                }
                "host" -> for (raw in lines) parseHostLine(raw, hosts, losses)
                "argument" -> Unit // 参数定义本身不产生配置，默认值见 #!arguments / 规则占位处理
                else -> recordSkippedSection(section, title, lines, label, losses)
            }
        }

        // 去重保持顺序；MATCH 兜底只保留第一条并置于末尾。
        val deduped = dedupeRules(rules, losses)

        val lossReport = LossReport(losses)
        val issues = mutableListOf<ValidationIssue>()
        if (options.strict && !lossReport.isEmpty) {
            issues += ValidationIssue(
                ValidationSeverity.ERROR, "import.strict-loss",
                "严格模式：存在 ${lossReport.items.size} 条无法无损导入的内容",
            )
        }

        val extensions = LinkedHashMap<String, String>()
        extensions["plugin.kind"] = formatId
        metadata["author"]?.let { extensions["plugin.author"] = it }
        metadata["desc"]?.let { extensions["plugin.description"] = it }
        for ((type, count) in lossReport.skippedSectionCounts()) {
            extensions["plugin.skipped.$type"] = count.toString()
        }

        return ImportResult(
            config = QingyuConfig(
                metadata = ConfigMetadata(
                    name = pluginName,
                    description = metadata["desc"].orEmpty(),
                    sourceFormat = formatId,
                    extensions = extensions,
                ),
                dns = DnsSpec(enabled = hosts.isNotEmpty(), hosts = hosts),
                rules = deduped,
                ruleSets = ruleSets,
            ),
            lossReport = lossReport,
            validation = ValidationResult(issues),
            sourceFormat = formatId,
        )
    }

    /** [mergeInto] 的结果：合并后的配置 + 合并阶段产生的损失。 */
    data class MergeResult(
        val config: QingyuConfig,
        val lossReport: LossReport = LossReport.EMPTY,
    )

    /**
     * 把插件 / 模块导入结果合并到当前配置：
     * - 规则插到当前配置 MATCH 兜底之前（插件规则先生效），与已有
     *   规则完全相同的不重复插入；插件自带的 MATCH 在合并时丢弃并
     *   记损失，避免遮蔽当前配置的兜底与后续规则；
     * - 规则集按名合并，同名但 URL 不同时改名为 `<name>-2` 并同步
     *   改写引用它的 RULE-SET 规则；
     * - hosts 冲突时保留当前配置的值并记损失。
     */
    fun mergeInto(base: QingyuConfig, imported: QingyuConfig): MergeResult {
        val losses = mutableListOf<LossItem>()

        val ruleSets = base.ruleSets.toMutableList()
        val renamed = HashMap<String, String>()
        for (ruleSet in imported.ruleSets) {
            val existing = ruleSets.firstOrNull { it.name == ruleSet.name }
            when {
                existing == null -> ruleSets += ruleSet
                existing.url == ruleSet.url && existing.behavior == ruleSet.behavior -> Unit
                else -> {
                    var suffix = 2
                    var candidate = "${ruleSet.name}-$suffix"
                    while (ruleSets.any { it.name == candidate }) {
                        suffix++
                        candidate = "${ruleSet.name}-$suffix"
                    }
                    renamed[ruleSet.name] = candidate
                    ruleSets += ruleSet.copy(name = candidate)
                    losses += LossItem(
                        LossSeverity.INFO, "plugin.merge.rule-set-renamed",
                        "规则集 ${ruleSet.name}",
                        "与当前配置同名规则集 URL 不同，合并时改名为 $candidate",
                    )
                }
            }
        }

        val incoming = mutableListOf<RuleSpec>()
        for (rule in imported.rules) {
            if (rule.type.equals("MATCH", ignoreCase = true) ||
                rule.type.equals("FINAL", ignoreCase = true)
            ) {
                losses += LossItem(
                    LossSeverity.DROPPED, "plugin.merge.match-dropped",
                    "MATCH,${rule.policy}",
                    "插件 / 模块自带的 MATCH 兜底在合并时丢弃，保留当前配置的兜底规则",
                )
                continue
            }
            incoming += if (rule.type.equals("RULE-SET", ignoreCase = true) &&
                renamed.containsKey(rule.payload)
            ) {
                rule.copy(payload = renamed.getValue(rule.payload))
            } else {
                rule
            }
        }

        val existingRules = base.rules.toHashSet()
        val fresh = incoming.filter { rule ->
            if (rule in existingRules) {
                losses += LossItem(
                    LossSeverity.INFO, "plugin.merge.rule-duplicate",
                    "${rule.type},${rule.payload},${rule.policy}",
                    "与当前配置已有规则相同，合并时不重复插入",
                )
                false
            } else {
                true
            }
        }
        val matchIndex = base.rules.indexOfFirst {
            it.type.equals("MATCH", ignoreCase = true) ||
                it.type.equals("FINAL", ignoreCase = true)
        }
        val mergedRules = if (matchIndex < 0) {
            base.rules + fresh
        } else {
            base.rules.subList(0, matchIndex) + fresh +
                base.rules.subList(matchIndex, base.rules.size)
        }

        val hosts = LinkedHashMap(base.dns.hosts)
        for ((host, value) in imported.dns.hosts) {
            val existing = hosts[host]
            when {
                existing == null -> hosts[host] = value
                existing != value -> losses += LossItem(
                    LossSeverity.APPROXIMATED, "plugin.merge.host-conflict",
                    "[Host] $host",
                    "当前配置已有 $host = $existing，保留原值，未采用插件的 $value",
                )
            }
        }

        return MergeResult(
            config = base.copy(
                dns = base.dns.copy(
                    enabled = base.dns.enabled || hosts.isNotEmpty(),
                    hosts = hosts,
                ),
                rules = mergedRules,
                ruleSets = ruleSets,
            ),
            lossReport = LossReport(losses),
        )
    }

    // ------------------------------------------------------------ [Rule]

    private fun parseRuleLine(
        raw: String,
        pluginName: String,
        arguments: Map<String, String>,
        rules: MutableList<RuleSpec>,
        ruleSets: MutableList<RuleSetSpec>,
        losses: MutableList<LossItem>,
    ) {
        var line = stripComment(raw).trim()
        if (line.isEmpty()) return
        // Surge 模块可用 %APPEND% 表示追加到主配置规则之后；合并语义
        // 由 mergeInto 统一处理，这里只去掉标记。
        if (line.startsWith("%APPEND%")) line = line.removePrefix("%APPEND%").trim()
        if (line.isEmpty()) return

        // {{{参数}}} 占位：有 #!arguments 默认值才替换，否则整条丢弃并报告。
        val placeholder = PLACEHOLDER.find(line)
        if (placeholder != null) {
            val name = placeholder.groupValues[1].trim()
            val default = arguments[name]
            if (default == null) {
                losses += LossItem(
                    LossSeverity.DROPPED, "plugin.rule.argument-unresolved",
                    line.take(80),
                    "规则含参数占位 {{{$name}}} 且无默认值，已跳过该条规则",
                )
                return
            }
            line = PLACEHOLDER.replace(line) { match ->
                arguments[match.groupValues[1].trim()] ?: match.value
            }
            if (PLACEHOLDER.containsMatchIn(line)) {
                losses += LossItem(
                    LossSeverity.DROPPED, "plugin.rule.argument-unresolved",
                    line.take(80),
                    "规则仍含无默认值的参数占位，已跳过该条规则",
                )
                return
            }
        }

        val typeRaw = line.substringBefore(',').trim().uppercase(Locale.US)
        val rest = line.substringAfter(',', "")
        when (typeRaw) {
            "FINAL", "MATCH" -> {
                val policy = splitTopLevel(rest).firstOrNull()?.trim().orEmpty()
                if (policy.isEmpty()) {
                    droppedRule(line, "FINAL / MATCH 缺少策略，已跳过", losses)
                } else {
                    rules += RuleSpec(type = "MATCH", policy = policy)
                }
            }
            in LOGIC_TYPES -> {
                // AND,((DOMAIN-SUFFIX,example.com),(NETWORK,UDP)),REJECT
                val lastComma = rest.lastIndexOf(',')
                if (lastComma < 0) {
                    droppedRule(line, "逻辑规则缺少策略列，已跳过", losses)
                    return
                }
                val payload = rest.substring(0, lastComma).trim()
                val policy = rest.substring(lastComma + 1).trim()
                if (payload.isEmpty() || policy.isEmpty()) {
                    droppedRule(line, "逻辑规则缺少匹配内容或策略，已跳过", losses)
                } else {
                    rules += RuleSpec(type = typeRaw, payload = payload, policy = policy)
                }
            }
            "RULE-SET", "DOMAIN-SET" -> parseRemoteRuleSet(
                line, typeRaw, rest, pluginName, rules, ruleSets, losses,
            )
            in DIRECT_TYPES, "DEST-PORT", "PROTOCOL", "SRC-IP" -> {
                val parts = splitTopLevel(rest).map { it.trim() }
                if (parts.size < 2) {
                    droppedRule(line, "规则缺少匹配内容或策略，已跳过", losses)
                    return
                }
                // URL-REGEX / DOMAIN-REGEX 的正则本身可含逗号：策略与
                // 选项从尾部剥离，中间整体是 payload。
                val (payload, policy, options) = splitPayloadPolicyOptions(parts, line, losses)
                    ?: return
                if (payload.isEmpty() || policy.isEmpty()) {
                    droppedRule(line, "规则缺少匹配内容或策略，已跳过", losses)
                    return
                }
                val type = when (typeRaw) {
                    "DEST-PORT" -> "DST-PORT"
                    "PROTOCOL" -> "NETWORK"
                    "SRC-IP" -> "SRC-IP-CIDR"
                    else -> typeRaw
                }
                val normalizedPayload = when {
                    typeRaw == "PROTOCOL" -> payload.uppercase(Locale.US)
                    typeRaw == "SRC-IP" && '/' !in payload ->
                        if (':' in payload) "$payload/128" else "$payload/32"
                    type in DOMAIN_TYPES -> payload.lowercase(Locale.US).trimEnd('.')
                    type == "GEOIP" -> payload.uppercase(Locale.US)
                    type == "NETWORK" -> payload.uppercase(Locale.US)
                    // Loon 多端口 DEST-PORT,80,443 -> mihomo DST-PORT,80/443
                    type == "DST-PORT" || type == "SRC-PORT" ->
                        payload.replace(',', '/').replace(" ", "")
                    else -> payload
                }
                if (type != typeRaw) {
                    losses += LossItem(
                        LossSeverity.INFO, "plugin.rule.type-alias",
                        line.take(80),
                        "规则类型 $typeRaw 已归一为 $type",
                    )
                }
                rules += RuleSpec(
                    type = type, payload = normalizedPayload,
                    policy = policy, options = options,
                )
            }
            else -> losses += LossItem(
                LossSeverity.DROPPED, "plugin.rule.unsupported-type",
                line.take(80),
                "不支持的规则类型 $typeRaw，已跳过该条规则",
            )
        }
    }

    /** RULE-SET / DOMAIN-SET 远程规则集 -> RuleSetSpec + RULE-SET 规则。 */
    private fun parseRemoteRuleSet(
        line: String,
        typeRaw: String,
        rest: String,
        pluginName: String,
        rules: MutableList<RuleSpec>,
        ruleSets: MutableList<RuleSetSpec>,
        losses: MutableList<LossItem>,
    ) {
        val parts = splitTopLevel(rest).map { it.trim() }
        if (parts.size < 2) {
            droppedRule(line, "$typeRaw 缺少 URL 或策略，已跳过", losses)
            return
        }
        val url = parts[0]
        val (policy, options) = extractPolicyOptions(parts.drop(1), line, losses)
        if (policy.isEmpty()) {
            droppedRule(line, "$typeRaw 缺少策略，已跳过", losses)
            return
        }
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            droppedRule(line, "$typeRaw 的规则集地址不是 http(s) URL，已跳过", losses)
            return
        }
        val behavior = if (typeRaw == "DOMAIN-SET") {
            RuleSetBehavior.DOMAIN
        } else {
            RuleSetBehavior.CLASSICAL
        }
        val existing = ruleSets.firstOrNull { it.url == url && it.behavior == behavior }
        val name = existing?.name ?: run {
            val base = ruleSetName(pluginName, url, ruleSets.size + 1)
            var candidate = base
            var suffix = 2
            while (ruleSets.any { it.name == candidate }) {
                candidate = "$base-$suffix"
                suffix++
            }
            val format = when {
                url.substringBefore('?').endsWith(".yaml", true) ||
                    url.substringBefore('?').endsWith(".yml", true) -> "yaml"
                url.substringBefore('?').endsWith(".mrs", true) -> "mrs"
                else -> "text"
            }
            ruleSets += RuleSetSpec(
                name = candidate,
                type = RuleSetType.HTTP,
                behavior = behavior,
                url = url,
                path = "./ruleset/$candidate.${if (format == "text") "list" else format}",
                intervalSeconds = 86400,
                format = format,
            )
            candidate
        }
        rules += RuleSpec(
            type = "RULE-SET", payload = name, policy = policy, options = options,
        )
    }

    /**
     * 从 `payload...,policy[,option...]` 拆出三部分：尾部已知选项
     * （no-resolve 等）先剥离，其前一段是策略，其余拼回 payload。
     * 未知选项记 APPROXIMATED 并丢弃该选项，规则本身保留。
     */
    private fun splitPayloadPolicyOptions(
        parts: List<String>,
        line: String,
        losses: MutableList<LossItem>,
    ): Triple<String, String, List<String>>? {
        val options = mutableListOf<String>()
        var end = parts.size
        while (end > 2) {
            val tail = parts[end - 1].lowercase(Locale.US)
            when {
                tail in KNOWN_OPTIONS -> {
                    if (tail == "no-resolve") options.add(0, tail)
                    end--
                }
                tail in DROPPED_OPTIONS -> {
                    losses += LossItem(
                        LossSeverity.APPROXIMATED, "plugin.rule.option-dropped",
                        line.take(80),
                        "规则选项 $tail 在 mihomo 无对应，已丢弃该选项、保留规则",
                    )
                    end--
                }
                else -> break
            }
        }
        if (end < 2) return null
        val policy = parts[end - 1]
        val payload = parts.subList(0, end - 1).joinToString(",")
        return Triple(payload, policy, options)
    }

    /** RULE-SET 尾部 `policy[,option...]` 的拆分，口径同上。 */
    private fun extractPolicyOptions(
        tail: List<String>,
        line: String,
        losses: MutableList<LossItem>,
    ): Pair<String, List<String>> {
        val options = mutableListOf<String>()
        for (part in tail.drop(1)) {
            val option = part.lowercase(Locale.US)
            when {
                option == "no-resolve" -> options += option
                option in KNOWN_OPTIONS -> Unit
                option in DROPPED_OPTIONS -> losses += LossItem(
                    LossSeverity.APPROXIMATED, "plugin.rule.option-dropped",
                    line.take(80),
                    "规则选项 $option 在 mihomo 无对应，已丢弃该选项、保留规则",
                )
                part.isNotEmpty() -> losses += LossItem(
                    LossSeverity.APPROXIMATED, "plugin.rule.option-dropped",
                    line.take(80),
                    "无法识别的规则选项 $part，已丢弃该选项、保留规则",
                )
            }
        }
        return tail.firstOrNull().orEmpty() to options
    }

    private fun droppedRule(line: String, reason: String, losses: MutableList<LossItem>) {
        losses += LossItem(
            LossSeverity.DROPPED, "plugin.rule.invalid", line.take(80), reason,
        )
    }

    private fun dedupeRules(
        rules: List<RuleSpec>,
        losses: MutableList<LossItem>,
    ): List<RuleSpec> {
        val seen = HashSet<RuleSpec>()
        val body = mutableListOf<RuleSpec>()
        var match: RuleSpec? = null
        for (rule in rules) {
            if (!seen.add(rule)) {
                losses += LossItem(
                    LossSeverity.INFO, "plugin.rule.duplicate",
                    "${rule.type},${rule.payload},${rule.policy}",
                    "与先前规则完全相同，已去重（保留首次出现）",
                )
                continue
            }
            if (rule.type == "MATCH") {
                if (match == null) {
                    match = rule
                } else {
                    losses += LossItem(
                        LossSeverity.DROPPED, "plugin.rule.match-duplicate",
                        "MATCH,${rule.policy}",
                        "已有 MATCH 兜底规则，多余的 MATCH 已丢弃",
                    )
                }
            } else {
                body += rule
            }
        }
        return if (match == null) body else body + match
    }

    // ------------------------------------------------------------ [Host] 与跳过段

    private fun parseHostLine(
        raw: String,
        hosts: MutableMap<String, String>,
        losses: MutableList<LossItem>,
    ) {
        val line = stripComment(raw).trim()
        if (line.isEmpty()) return
        val ix = line.indexOf('=')
        if (ix <= 0) {
            losses += LossItem(
                LossSeverity.DROPPED, "plugin.host.invalid",
                "[Host] ${line.take(80)}", "[Host] 行缺少 =，已跳过",
            )
            return
        }
        val host = line.substring(0, ix).trim().lowercase(Locale.US)
        val value = line.substring(ix + 1).trim().trim('"', '\'')
        val first = value.split(',', ' ').firstOrNull()?.trim().orEmpty()
        if (isIpLiteral(first)) {
            hosts[host] = first
        } else {
            losses += LossItem(
                LossSeverity.UNSUPPORTED,
                LossReport.SKIPPED_SECTION_PREFIX + "host",
                "[Host] $host = ${value.take(60)}",
                "[Host] 的非 IP 映射（server: 等）在 mihomo hosts 无对应，已跳过",
            )
        }
    }

    /**
     * 不支持段逐条记入 LossReport：code 带段类型供按类型计数，
     * [MITM] 的 hostname 列表按主机名逐个计数，其余按行计数。
     * 空行与注释不计数。
     */
    private fun recordSkippedSection(
        section: String,
        title: String,
        lines: List<String>,
        label: String,
        losses: MutableList<LossItem>,
    ) {
        val type = sectionType(section)
        val code = LossReport.SKIPPED_SECTION_PREFIX + type
        val reason = "[$title] 段在 mihomo 无对应（$label 的复写 / 脚本 / MITM 等能力暂不支持），已跳过"
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") ||
                line.startsWith("//")
            ) {
                continue
            }
            if (section == "mitm") {
                val ix = line.indexOf('=')
                val key = (if (ix > 0) line.substring(0, ix) else line)
                    .trim().lowercase(Locale.US)
                if (key == "hostname" && ix > 0) {
                    val names = line.substring(ix + 1)
                        .split(',', ' ', '\t')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && it != "%APPEND%" }
                    if (names.isEmpty()) continue
                    for (name in names) {
                        losses += LossItem(
                            LossSeverity.UNSUPPORTED, code,
                            "[$title] hostname: $name", reason,
                        )
                    }
                    continue
                }
            }
            losses += LossItem(
                LossSeverity.UNSUPPORTED, code,
                "[$title] ${line.take(80)}", reason,
            )
        }
    }

    // ------------------------------------------------------------ helpers

    /** 段名归一化 -> 跳过类型标识（headerrewrite -> header-rewrite）。 */
    private fun sectionType(section: String): String = when (section) {
        "urlrewrite" -> "url-rewrite"
        "headerrewrite" -> "header-rewrite"
        "bodyrewrite" -> "body-rewrite"
        "maplocal" -> "map-local"
        else -> section
    }

    private fun ruleSetName(pluginName: String, url: String, index: Int): String {
        val file = url.substringBefore('?').substringBefore('#')
            .substringAfterLast('/')
            .substringBeforeLast('.')
        val cleaned = (pluginName + "-" + file)
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(48)
            .trim('-')
        return cleaned.ifBlank { "plugin-rules-$index" }
    }

    private fun parseArgumentDefaults(value: String, out: MutableMap<String, String>) {
        // #!arguments=name1:default1,name2:default2（值可带引号）
        for (part in splitTopLevel(value)) {
            val ix = part.indexOf(':')
            if (ix <= 0) continue
            val name = part.substring(0, ix).trim()
            val default = part.substring(ix + 1).trim().trim('"', '\'')
            if (name.isNotEmpty() && default.isNotEmpty()) out[name] = default
        }
    }

    /** 顶层逗号分割：尊重引号与括号深度（逻辑规则 / 正则里的逗号不拆）。 */
    private fun splitTopLevel(raw: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var depth = 0
        var quote: Char? = null
        for (ch in raw) {
            when {
                quote != null -> {
                    sb.append(ch)
                    if (ch == quote) quote = null
                }
                ch == '"' || ch == '\'' -> {
                    quote = ch
                    sb.append(ch)
                }
                ch == '(' || ch == '[' -> {
                    depth++
                    sb.append(ch)
                }
                ch == ')' || ch == ']' -> {
                    if (depth > 0) depth--
                    sb.append(ch)
                }
                ch == ',' && depth == 0 -> {
                    out += sb.toString()
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        out += sb.toString()
        return out
    }

    private fun stripComment(raw: String): String {
        val t = raw.trim()
        if (t.startsWith("#") || t.startsWith(";") || t.startsWith("//")) return ""
        val idx = t.indexOf(" #")
        return if (idx > 0) t.substring(0, idx) else t
    }

    private fun isIpLiteral(value: String): Boolean {
        if (value.isEmpty() || '/' in value) return false
        if (IPV4.matches(value)) {
            return value.split('.').all { (it.toIntOrNull() ?: 256) in 0..255 }
        }
        return ':' in value && value.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
    }

    private fun canonicalSection(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(Regex("[\\s_-]+"), "")

    companion object {
        private val SECTION_LINE = Regex("""^\[([^]]+)]\s*$""")
        private val METADATA_LINE = Regex("""^#!\s*([A-Za-z-]+)\s*=\s*(.*)$""")
        private val PLACEHOLDER = Regex("""\{\{\{\s*([^{}]+?)\s*}}}""")
        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        private val LOGIC_TYPES = setOf("AND", "OR", "NOT")

        private val DOMAIN_TYPES = setOf(
            "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD",
        )

        /** 可直转 mihomo 的规则类型（别名 DEST-PORT / PROTOCOL / SRC-IP 另行归一）。 */
        private val DIRECT_TYPES = setOf(
            "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD",
            "DOMAIN-REGEX", "IP-CIDR", "IP-CIDR6", "IP-SUFFIX", "IP-ASN",
            "GEOIP", "SRC-IP-CIDR", "SRC-PORT", "DST-PORT", "PROCESS-NAME",
            "PROCESS-PATH", "USER-AGENT", "URL-REGEX", "NETWORK",
        )

        /** mihomo 认识的规则尾部选项；只有 no-resolve 写入 IR。 */
        private val KNOWN_OPTIONS = setOf("no-resolve")

        /** Surge / Loon 私有选项：丢弃选项、保留规则并记损失。 */
        private val DROPPED_OPTIONS = setOf(
            "extended-matching", "dns-failed", "pre-matching",
        )
    }
}
