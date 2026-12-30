package cc.tanin.qingyu.core.engine

import java.util.Locale

/**
 * 轻羽 v0.3.2 · 运行期防呆护栏（纯 Kotlin，JVM 可单测，不依赖 android.*）。
 *
 * 负责 5 大防呆里与「配置文本 / 预检」相关的纯逻辑：
 * 1. **防自断联**：生成运行时 YAML 时强制把自身包名 [SELF_PACKAGE] 注入 `tun.exclude-package`
 *    （没有该列表就创建、已有就保留其他项并去重），并把中继域名的 `DIRECT` 保底规则置顶到 `rules:`，
 *    保证轻羽自身与 `qingyu-relay` 心跳 / MCP 永远不经过代理节点、不被坏节点黑洞。
 * 2. **配置预检**：统计配置里的真实 `proxies:` 条目与 `proxy-providers:` 条目，识别示例 / 占位节点
 *    （`example.com` / `your-server` / 空密码 / 空 uuid 等），给出启动前拦截决策 [PreflightDecision]。
 * 3. **诚实版本显示**：以二进制 `/version` 自报为准，与内置构建资产标签不一致时单独标注「构建资产」。
 */
data class ConfigAudit(
    val proxyCount: Int = 0,
    val providerCount: Int = 0,
    val placeholderCount: Int = 0,
    val proxyNames: List<String> = emptyList(),
    val placeholderNames: List<String> = emptyList(),
    /** 带 `filter:` 或 `use:` 的筛选型策略组数量（iKeLee 2025-11-08 模板等 0 节点纯 Remote Filter 配置壳也能识别）。 */
    val filterGroupCount: Int = 0,
    /** TOAST-66：顶层 `rules:` 条目数（0 = 无分流规则）。 */
    val ruleCount: Int = 0,
    /** TOAST-66：顶层 `rule-providers:` 条目数。 */
    val ruleProviderCount: Int = 0,
    /** TOAST-66：`rules:` 里 `RULE-SET,...` 引用规则集的条目数。 */
    val ruleSetRuleCount: Int = 0,
) {
    /** 真实（非示例占位）节点数。 */
    val realProxyCount: Int get() = (proxyCount - placeholderCount).coerceAtLeast(0)

    /** 0 个节点且 0 个 proxy-providers：启动后必然没有任何可用出口（带筛选组且有订阅池可合体时见 preflightDecision）。 */
    val isEmpty: Boolean get() = proxyCount == 0 && providerCount == 0

    /** 有节点但全部是示例 / 占位节点（example.com / your-server / 空密码 等）。 */
    val placeholderOnly: Boolean get() = proxyCount > 0 && placeholderCount == proxyCount

    /** 节点极少（<= 2 个）：大概率是示例或漏导入。 */
    val suspiciouslyFew: Boolean get() = proxyCount in 1..2

    /** 只有 proxy-providers，还没解析出真实节点。 */
    val providersOnly: Boolean get() = proxyCount == 0 && providerCount > 0

    /** TOAST-66：没有任何分流规则。 */
    val hasNoRules: Boolean get() = ruleCount == 0

    /** TOAST-66：声明了 rule-providers 却没有 RULE-SET 引用，规则集可能空加载 / 不生效。 */
    val ruleProvidersUnused: Boolean get() = ruleProviderCount > 0 && ruleSetRuleCount == 0

    val summary: String
        get() = buildString {
            append("$proxyCount 个节点")
            if (providerCount > 0) append(" + $providerCount 个订阅")
            if (placeholderOnly) append(" · 全部为示例占位")
            else if (placeholderCount > 0) append(" · 含 $placeholderCount 个示例占位")
        }
}

/** 预检时候选的一键切换档案。 */
data class ProfileCandidate(
    val id: String,
    val name: String,
    val audit: ConfigAudit,
)

/** 启动前防呆决策；null 表示无需拦截、可以直接启动。 */
data class PreflightDecision(
    /** empty | placeholder | few（v0.3.4：带 proxy-providers 的模板不再拦截） */
    val reason: String,
    val title: String,
    val message: String,
    val activeName: String,
    val activeAudit: ConfigAudit,
    val alternativeId: String = "",
    val alternativeName: String = "",
    val alternativeProxyCount: Int = 0,
)

/** 「节点」页顶部「当前内核档案」横幅数据（v0.3.2；v0.3.4 增加自动合体的订阅池信息）。 */
data class CoreProfileInfo(
    val name: String,
    val isBuiltIn: Boolean,
    val running: Boolean,
    val audit: ConfigAudit,
    val uiNodeCount: Int,
    val matchedUiNodeCount: Int,
    val listProfileName: String = "",
    /** v0.3.4：运行时自动并入配置壳的订阅名（如 Kitty）；空 = 未合体。 */
    val mergedSubName: String = "",
    /** v0.3.4：自动并入的订阅真实节点数（已剔除机场提示假节点）。 */
    val mergedNodeCount: Int = 0,
) {
    /** 界面节点列表里没有任何一个节点出现在内核即将 / 正在加载的配置里。 */
    val listMismatch: Boolean get() = uiNodeCount > 0 && matchedUiNodeCount == 0

    /** 一行紧凑摘要，例如：`当前内核档案：iKeLee.lcf（32 个节点 + 4 个订阅）· 已自动并入订阅「Kitty」30 个真实节点`。 */
    val bannerText: String
        get() = buildString {
            append(if (running) "当前内核档案：" else "下次启动加载：")
            append(name)
            append("（")
            append(audit.summary)
            append("）")
            if (mergedNodeCount > 0) {
                append(" · 已自动并入订阅「")
                append(mergedSubName.ifBlank { "订阅" })
                append("」")
                append(mergedNodeCount)
                append(" 个真实节点")
            }
            if (listMismatch) {
                append(" · 与节点列表不一致（列表 $uiNodeCount 个")
                if (listProfileName.isNotBlank()) append("，来自「$listProfileName」")
                append("；当前档案匹配 $matchedUiNodeCount 个）")
            }
        }
}

object RuntimeGuardrails {

    /** 轻羽自身包名：强制写入 tun.exclude-package，永远不进 TUN。 */
    const val SELF_PACKAGE = "cc.tanin.qingyu"

    /** 默认 Cloudflare 中继域名（qingyu-relay）：强制 DIRECT 保底，心跳 / MCP 永不被代理节点吞掉。 */
    const val RELAY_HOST = "qingyu-relay.tanin4527.workers.dev"

    private val placeholderHostTokens = listOf(
        "example.com", "example.org", "example.net",
        "your-server", "your_server", "placeholder", "replace-me", "replace_me",
        "127.0.0.1", "localhost",
    )
    private val placeholderNameTokens = listOf("示例", "example", "demo")

    // ============================================================ 保底规则 / 自身豁免

    /** 需要强制直连的中继主机：默认 Cloudflare 中继 + 用户自己配置的 relayUrl 主机（不同时追加）。 */
    fun relayHosts(configuredRelayUrl: String = ""): List<String> {
        val out = LinkedHashSet<String>()
        out.add(RELAY_HOST)
        val host = hostOf(configuredRelayUrl)
        if (host.isNotBlank()) out.add(host.lowercase(Locale.US))
        return out.toList()
    }

    /** 从 relayUrl 里取主机名（支持带协议 / 端口 / 路径 / 用户信息；IPv6 字面量取括号内）。 */
    fun hostOf(rawUrl: String): String {
        var s = rawUrl.trim()
        if (s.isEmpty()) return ""
        val scheme = s.indexOf("://")
        if (scheme >= 0) s = s.substring(scheme + 3)
        s = s.substringBefore('/').substringBefore('?').substringBefore('#')
        s = s.substringAfterLast('@')
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            return if (end > 0) s.substring(1, end).trim().lowercase(Locale.US) else ""
        }
        if (s.count { it == ':' } == 1) s = s.substringBefore(':')
        return s.trim().lowercase(Locale.US)
    }

    /** 置顶的保底直连规则：域名用 `DOMAIN,<host>,DIRECT`；纯 IP 中继用 `IP-CIDR`。 */
    fun relayDirectRules(configuredRelayUrl: String = ""): List<String> =
        relayHosts(configuredRelayUrl).map { directRuleForHost(it) }

    private fun directRuleForHost(host: String): String = when {
        isIpv4(host) -> "IP-CIDR,$host/32,DIRECT,no-resolve"
        host.contains(':') -> "IP-CIDR6,$host/128,DIRECT,no-resolve"
        else -> "DOMAIN,$host,DIRECT"
    }

    private fun isIpv4(host: String): Boolean =
        Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host) &&
            host.split('.').all { (it.toIntOrNull() ?: 256) in 0..255 }

    /**
     * 把 `DOMAIN,<relay>,DIRECT` 等保底规则置顶到顶层 `rules:` 列表（块风格 / 流风格 / 缺失都支持），
     * 同样规则已存在时不重复添加；其余规则顺序与原文保持不变。
     */
    fun prependRules(yaml: String, rules: List<String>): String {
        val wanted = rules.map { it.trim() }.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return yaml
        val text = normalize(yaml)
        val lines = text.split('\n').toMutableList()
        val keyIdx = findTopLevelKey(lines, "rules")
        if (keyIdx < 0) {
            val sb = StringBuilder(text.trimEnd('\n'))
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append("# 轻羽防自断联：保底直连规则（远程诊断 / MCP 心跳永不经过代理节点）\n")
            sb.append("rules:\n")
            wanted.forEach { sb.append("  - ").append(it).append('\n') }
            return sb.toString().trimEnd('\n')
        }
        val rest = lines[keyIdx].substringAfter(':', "").trim()
        if (rest.startsWith("[")) {
            // 顶层流式 rules: [a, b]（可跨多行）→ 改写为块级列表并置顶保底规则
            val buf = StringBuilder(rest)
            var j = keyIdx + 1
            while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                val t = stripComment(lines[j]).trim()
                if (t.isNotEmpty()) buf.append(' ').append(t)
                j++
            }
            val inner = stripOuter(buf.toString(), '[', ']')
            val existing = splitTopLevel(inner, ',').map { unquoteScalar(it.trim()) }.filter { it.isNotEmpty() }
            val merged = mergeRuleItems(wanted, existing)
            val out = ArrayList<String>()
            out.addAll(lines.subList(0, keyIdx))
            out.add("rules:")
            merged.forEach { out.add("  - $it") }
            out.addAll(lines.subList(j.coerceAtMost(lines.size), lines.size))
            return out.joinToString("\n")
        }
        if (rest.isNotEmpty()) {
            // 非列表标量（如 rules: none）：按空规则重建，只留保底规则
            val out = ArrayList<String>()
            out.addAll(lines.subList(0, keyIdx))
            out.add("rules:")
            wanted.forEach { out.add("  - $it") }
            out.addAll(lines.subList(keyIdx + 1, lines.size))
            return out.joinToString("\n")
        }
        // 块级列表：保留原文，只把缺失的保底规则插到 rules: 之后、其它规则之前
        val sectionEnd = findSectionEnd(lines, keyIdx)
        val itemRegex = Regex("^([ \\t]*)-\\s+(.+)$")
        val existing = ArrayList<String>()
        var insertIndent = "  "
        var firstItemSeen = false
        for (k in keyIdx + 1 until sectionEnd) {
            val m = itemRegex.find(stripComment(lines[k])) ?: continue
            if (!firstItemSeen) {
                insertIndent = m.groupValues[1]
                firstItemSeen = true
            }
            existing.add(unquoteScalar(m.groupValues[2].trim()))
        }
        val existingNorm = existing.map { normalizeRule(it) }.toSet()
        val toPrepend = wanted.filter { normalizeRule(it) !in existingNorm }
        if (toPrepend.isEmpty()) return yaml
        val out = ArrayList<String>()
        out.addAll(lines.subList(0, keyIdx + 1))
        toPrepend.forEach { out.add("$insertIndent- $it") }
        out.addAll(lines.subList(keyIdx + 1, lines.size))
        return out.joinToString("\n")
    }

    private fun mergeRuleItems(wanted: List<String>, existing: List<String>): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (r in wanted) {
            val n = normalizeRule(r)
            if (seen.add(n)) out.add(r.trim())
        }
        for (r in existing) {
            val n = normalizeRule(r)
            if (seen.add(n)) out.add(r.trim())
        }
        return out
    }

    private fun normalizeRule(rule: String): String =
        rule.trim().trim('"', '\'').replace(Regex("\\s+"), "").lowercase(Locale.US)

    /** 读取配置里已有的 `tun.exclude-package` 条目（去引号）。 */
    fun extractTunExcludePackages(yaml: String): List<String> {
        val lines = normalize(yaml).split('\n')
        val keyIdx = findTopLevelKey(lines, "tun")
        if (keyIdx < 0) return emptyList()
        val end = findSectionEnd(lines, keyIdx)
        return scanExcludePackage(lines, keyIdx + 1, end)?.items.orEmpty()
    }

    /**
     * 确保顶层 `tun.exclude-package` 包含 [packageName]：
     * - 没有 `tun:` 段 → 创建 `tun:\n  exclude-package:\n    - "包名"`；
     * - `tun:` 段里没有 `exclude-package` → 在段末追加；
     * - 已有流式 `[a, b]` / 块级列表 / 单值 → 保留其它项并去重，只补缺失的包名；
     * - 已经包含且无重复 → 原样返回（不改动文本）。
     */
    fun ensureTunExcludePackage(yaml: String, packageName: String = SELF_PACKAGE): String {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return yaml
        val text = normalize(yaml)
        val lines = text.split('\n').toMutableList()
        val keyIdx = findTopLevelKey(lines, "tun")
        if (keyIdx < 0) {
            val sb = StringBuilder(text.trimEnd('\n'))
            if (sb.isNotEmpty()) sb.append("\n")
            sb.append("# 轻羽防自断联：强制豁免轻羽自身（$pkg）走 TUN，防止自断联\n")
            sb.append("tun:\n")
            sb.append("  exclude-package:\n")
            sb.append("    - \"$pkg\"\n")
            return sb.toString()
        }
        val end = findSectionEnd(lines, keyIdx)
        val scan = scanExcludePackage(lines, keyIdx + 1, end)
        if (scan == null) {
            val childIndent = detectChildIndent(lines, keyIdx + 1, end) ?: "  "
            val insert = listOf(
                "${childIndent}exclude-package:",
                "$childIndent  - \"$pkg\"",
            )
            lines.addAll(end, insert)
            return lines.joinToString("\n")
        }
        val deduped = scan.items.distinct()
        val hasPkg = deduped.any { it == pkg }
        if (hasPkg && deduped.size == scan.items.size) return yaml
        val finalItems = if (hasPkg) deduped else deduped + pkg
        // 统一重写为块级列表（保留原有条目顺序 + 去重 + 补入包名）
        val rewritten = ArrayList<String>()
        rewritten.add(scan.headerIndent + "exclude-package:")
        finalItems.forEach { rewritten.add(scan.itemIndent + "- ${quoteYaml(it)}") }
        lines.subList(scan.headerLine, scan.lastItemLine + 1).clear()
        lines.addAll(scan.headerLine, rewritten)
        return lines.joinToString("\n")
    }

    private data class ExcludeScan(
        val headerLine: Int,
        val headerIndent: String,
        val headerRest: String,
        val items: List<String>,
        val itemIndent: String,
        val lastItemLine: Int,
        val flow: Boolean,
    )

    private fun scanExcludePackage(lines: List<String>, start: Int, end: Int): ExcludeScan? {
        val headerRegex = Regex("^([ \\t]+)exclude-package\\s*:(.*)$")
        for (i in start until end) {
            val raw = stripComment(lines[i])
            val m = headerRegex.find(raw) ?: continue
            val indent = m.groupValues[1]
            val rest = m.groupValues[2].trim()
            if (rest.startsWith("[")) {
                val inner = stripOuter(rest, '[', ']')
                val items = splitTopLevel(inner, ',').map { unquoteScalar(it.trim()) }.filter { it.isNotEmpty() }
                return ExcludeScan(i, indent, rest, items, indent + "  ", i, true)
            }
            if (rest.isNotEmpty()) {
                return ExcludeScan(i, indent, rest, listOf(unquoteScalar(rest)), indent + "  ", i, false)
            }
            // 块级列表
            val items = ArrayList<String>()
            var itemIndent = ""
            var j = i + 1
            var lastItem = i
            val itemRegex = Regex("^([ \\t]*)-\\s+(.+)$")
            while (j < end) {
                val nc = stripComment(lines[j])
                if (nc.isBlank()) {
                    j++
                    continue
                }
                val mm = itemRegex.find(nc) ?: break
                val ind = mm.groupValues[1]
                if (itemIndent.isEmpty()) itemIndent = ind
                if (ind.length < itemIndent.length) break
                items.add(unquoteScalar(mm.groupValues[2].trim()))
                lastItem = j
                j++
            }
            return ExcludeScan(i, indent, "", items, itemIndent.ifEmpty { indent + "  " }, lastItem, false)
        }
        return null
    }

    private val textRuleProviderSuffixes = listOf(".lsr", ".list", ".snippet", ".txt")

    /** url 路径（忽略 ?query / #fragment）是否指向文本规则集。 */
    private fun isTextRuleProviderUrl(rawUrl: String): Boolean {
        val path = unquoteScalar(rawUrl.trim())
            .substringBefore('?')
            .substringBefore('#')
            .trim()
            .lowercase(Locale.US)
        return textRuleProviderSuffixes.any { path.endsWith(it) }
    }

    /**
     * GUARD-58：为自定义 YAML 的 `rule-providers` 条目补 `format: text` 兜底。
     *
     * 只扫描顶层 `rule-providers:` 段（不碰 `proxy-providers:`）：条目缺 `format:` 且其
     * `url:` 路径以 .lsr / .list / .snippet / .txt 结尾（忽略 ?query）时，在 url 行后按
     * 原字段缩进插入 `format: text`；流式条目则在闭合 `}` 前补入。已有 `format:` 的条目、
     * 以及 .yaml / .mrs 等非文本后缀条目一律原样保留，不改动其缩进与注释；无可补条目时
     * 原样返回入参。嵌套映射（如 header:）里的 url / format 不算条目字段。
     */
    fun ensureRuleProviderTextFormat(yaml: String): String {
        val text = normalize(yaml)
        val lines = text.split('\n').toMutableList()
        val keyIdx = findTopLevelKey(lines, "rule-providers")
        if (keyIdx < 0) return yaml
        val rest = stripComment(lines[keyIdx]).substringAfter(':', "").trim()
        if (rest.startsWith("{")) {
            // 顶层流式 rule-providers: {name: {url: ...}, ...}（可跨多行）
            val buf = StringBuilder(rest)
            var j = keyIdx + 1
            while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                val t = stripComment(lines[j]).trim()
                if (t.isNotEmpty()) buf.append(' ').append(t)
                j++
            }
            val inner = stripOuter(buf.toString(), '{', '}')
            var changed = false
            val parts = splitTopLevel(inner, ',').map { part ->
                val trimmed = part.trim()
                val kv = splitKeyValue(trimmed) ?: return@map trimmed
                val value = kv.second.trim()
                if (!value.startsWith("{")) return@map trimmed
                val fixed = ensureFlowEntryTextFormat(value)
                if (fixed != value) changed = true
                "${kv.first.trim()}: $fixed"
            }
            if (!changed) return yaml
            val out = ArrayList<String>()
            out.addAll(lines.subList(0, keyIdx))
            out.add("rule-providers: {" + parts.joinToString(", ") + "}")
            out.addAll(lines.subList(j.coerceAtMost(lines.size), lines.size))
            return out.joinToString("\n")
        }
        if (rest.isNotEmpty()) return yaml

        val sectionEnd = findSectionEnd(lines, keyIdx)
        // 条目缩进 = 段内首个非空、非注释行的缩进；条目为该缩进下的映射键。
        var entryIndent = -1
        for (i in keyIdx + 1 until sectionEnd) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) continue
            entryIndent = leadingIndent(raw)
            break
        }
        if (entryIndent <= 0) return yaml
        val entryStarts = ArrayList<Int>()
        for (i in keyIdx + 1 until sectionEnd) {
            val raw = stripComment(lines[i])
            if (raw.isBlank() || leadingIndent(raw) != entryIndent) continue
            if (splitKeyValue(raw.trim()) != null) entryStarts.add(i)
        }
        if (entryStarts.isEmpty()) return yaml

        // 收集插入 / 改写动作，最后倒序落盘，避免行号漂移。
        val insertions = ArrayList<Pair<Int, String>>() // 在该行之后插入
        val rewrites = HashMap<Int, String>()
        for ((idx, start) in entryStarts.withIndex()) {
            val entryEnd = if (idx + 1 < entryStarts.size) entryStarts[idx + 1] else sectionEnd
            val headerRest = splitKeyValue(stripComment(lines[start]).trim())?.second?.trim().orEmpty()
            if (headerRest.startsWith("{")) {
                // 流式条目（可跨多行）：在闭合 } 前补 format: text
                val joined = (start until entryEnd).joinToString(" ") { stripComment(lines[it]).trim() }
                val mapText = joined.substringAfter('{', "")
                if (flowEntryNeedsTextFormat("{$mapText")) {
                    for (i in entryEnd - 1 downTo start) {
                        val brace = lines[i].lastIndexOf('}')
                        if (brace >= 0) {
                            val before = lines[i].substring(0, brace).trimEnd()
                            val sep = if (before.endsWith("{") || before.endsWith(",")) " " else ", "
                            rewrites[i] = before + sep + "format: text" + lines[i].substring(brace)
                            break
                        }
                    }
                }
                continue
            }
            if (headerRest.isNotEmpty()) continue

            var urlValue = ""
            var urlLine = -1
            var urlIndent = ""
            var formatLine = -1
            var formatValue: String? = null
            // 嵌套映射（如 header:）的父键缩进栈：栈内行不是条目的直接字段。
            val nestedParents = ArrayDeque<Int>()
            var i = start + 1
            while (i < entryEnd) {
                val raw = stripComment(lines[i])
                if (raw.isBlank()) {
                    i++
                    continue
                }
                val ind = leadingIndent(raw)
                while (nestedParents.isNotEmpty() && nestedParents.last() >= ind) nestedParents.removeLast()
                val trimmed = raw.trim()
                val kv = if (trimmed.startsWith("-")) null else splitKeyValue(trimmed)
                if (kv != null && nestedParents.isEmpty()) {
                    when (unquoteScalar(kv.first).trim().lowercase(Locale.US)) {
                        "url" -> {
                            urlLine = i
                            urlIndent = raw.substring(0, ind)
                            val v = kv.second.trim()
                            if ((v.isEmpty() || v.startsWith(">") || v.startsWith("|")) && i + 1 < entryEnd) {
                                // 折叠 / 字面块标量：url 本体在下一行，插入点随之顺延
                                urlValue = stripComment(lines[i + 1]).trim()
                                urlLine = i + 1
                            } else {
                                urlValue = v
                            }
                        }
                        "format" -> {
                            formatLine = i
                            formatValue = kv.second.trim()
                        }
                    }
                }
                if (kv != null && kv.second.trim().isEmpty()) nestedParents.addLast(ind)
                i++
            }
            if (urlLine < 0 || !isTextRuleProviderUrl(urlValue)) continue
            when {
                formatValue == null -> insertions.add(urlLine to "${urlIndent}format: text")
                formatValue.isEmpty() && formatLine >= 0 -> {
                    // format: 写了但为空：原地补值，保留缩进与行尾注释，不新增重复键
                    val rawLine = lines[formatLine]
                    val comment = rawLine.substring(stripComment(rawLine).length)
                    val ind = rawLine.substring(0, leadingIndent(rawLine))
                    rewrites[formatLine] = ind + "format: text" + comment
                }
                else -> Unit // 已有 format:（含 .yaml / .mrs 条目）保持原样
            }
        }
        if (insertions.isEmpty() && rewrites.isEmpty()) return yaml
        for ((line, newText) in rewrites) lines[line] = newText
        for ((afterLine, newLine) in insertions.sortedByDescending { it.first }) {
            lines.add(afterLine + 1, newLine)
        }
        return lines.joinToString("\n")
    }

    /** 流式条目 `{type: http, url: "..."}` 是否缺 format 且 url 指向文本规则集。 */
    private fun flowEntryNeedsTextFormat(flowMap: String): Boolean {
        if (Regex("[\"']?format[\"']?\\s*:").containsMatchIn(flowMap)) return false
        val url = Regex("[\"']?url[\"']?\\s*:\\s*(\"[^\"]*\"|'[^']*'|[^,}]+)")
            .find(flowMap)?.groupValues?.get(1).orEmpty()
        return url.isNotEmpty() && isTextRuleProviderUrl(url)
    }

    private fun ensureFlowEntryTextFormat(flowMap: String): String {
        if (!flowEntryNeedsTextFormat(flowMap)) return flowMap
        val brace = flowMap.lastIndexOf('}')
        if (brace < 0) return flowMap
        val before = flowMap.substring(0, brace).trimEnd()
        val sep = if (before.endsWith("{") || before.endsWith(",")) " " else ", "
        return before + sep + "format: text" + flowMap.substring(brace)
    }

    // ============================================================ FLOW-104 provider 拉取防死循环

    /** FLOW-104：provider 拉取强制走的出站（绝不经策略组 / TUN 兜底，避免 COMPATIBLE 死循环）。 */
    const val PROVIDER_FETCH_PROXY = "DIRECT"

    /** FLOW-104：bootstrap 解析用的显式 IP（解析订阅 / 规则集域名本身，不依赖 DoH 域名或 system）。 */
    val BOOTSTRAP_NAMESERVERS = listOf("223.5.5.5", "119.29.29.29")

    private data class ProviderEntryView(
        val section: String,
        val name: String,
        val fields: Map<String, String>,
    ) {
        val type: String get() = fields["type"].orEmpty().trim().lowercase(Locale.US)
        val url: String get() = fields["url"].orEmpty().trim()
        val hasMerge: Boolean get() = fields.containsKey("<<")
        /** 是否需要远程拉取：type=http、或未写 type 但有 url、或锚点合并（<<）来源未知时按远程处理。 */
        val isRemoteFetch: Boolean
            get() = type == "http" || (type.isEmpty() && (url.isNotEmpty() || hasMerge))
    }

    /**
     * FLOW-104：强制所有远程 `proxy-providers` / `rule-providers` 带 `proxy: DIRECT` 拉取。
     *
     * 拉取流量若自走 TUN → 策略组兜底 → 节点尚未拉到只能落 COMPATIBLE → DNS / 拉取超时，
     * 形成死循环且界面假连接。已有 `proxy:` 写了别的策略组也一律改回 DIRECT（运行时护栏，
     * 不改用户档案原文）；`type: file` / `inline` 不拉取网络，原样保留。块式 / 流式条目、
     * 顶层流式段、锚点合并（`<<: *anchor`，显式字段覆盖锚点）均处理；已全是 DIRECT 时原样返回。
     */
    fun ensureProviderDirectFetch(yaml: String): String {
        var out = yaml
        for (section in listOf("proxy-providers", "rule-providers")) {
            out = rewriteProviderSection(out, section) { entry ->
                if (!entry.isRemoteFetch) emptyMap()
                else if (entry.fields["proxy"].orEmpty().trim().equals(PROVIDER_FETCH_PROXY, ignoreCase = true)) emptyMap()
                else mapOf("proxy" to PROVIDER_FETCH_PROXY)
            }
        }
        return out
    }

    /**
     * FLOW-104：为缺 `path:` 的远程 provider 补确定性本地缓存路径
     * （`./providers/<name>.yaml` / `./ruleset/<name>.yaml`，相对内核工作目录）。
     *
     * 有固定 path，mihomo 上次成功拉取的缓存文件才能在重启 / 本次拉取失败时被复用，
     * 而不是每次冷启动都从 0 节点重新拉；[providerCachePaths] 也据此做备份 / 恢复。
     * 已有 path 的条目、file / inline 条目、锚点合并条目（path 可能来自锚点）不改。
     */
    fun ensureProviderCachePaths(yaml: String): String {
        var out = yaml
        for (section in listOf("proxy-providers", "rule-providers")) {
            out = rewriteProviderSection(out, section) { entry ->
                val needsPath = entry.isRemoteFetch && !entry.hasMerge &&
                    entry.fields["path"].orEmpty().isBlank()
                if (!needsPath) emptyMap()
                else mapOf("path" to defaultProviderCachePath(section, entry.name))
            }
        }
        return out
    }

    private fun defaultProviderCachePath(section: String, name: String): String {
        val dir = if (section == "rule-providers") "ruleset" else "providers"
        val safe = name.map { ch ->
            if (ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-') ch else '_'
        }.joinToString("").trim('.', '_', '-').ifBlank { "provider" }
        // 名字被清洗过时带短哈希，避免两个不同 provider 落到同一缓存文件互相覆盖
        val suffix = if (safe == name) "" else "-" + (name.hashCode().toUInt().toString(16).takeLast(6))
        return "./$dir/$safe$suffix.yaml"
    }

    /** FLOW-104：配置里全部远程 provider 的 url 主机（去重、小写；只取主机，绝不回显完整订阅地址）。 */
    fun providerFetchHosts(yaml: String): List<String> =
        collectProviderEntries(yaml)
            .filter { it.isRemoteFetch && it.url.isNotEmpty() }
            .map { hostOf(it.url) }
            .filter { it.isNotBlank() }
            .distinct()

    /**
     * FLOW-104：provider 拉取域名的置顶 DIRECT 规则（与 `proxy: DIRECT` 双保险：
     * 即使旧内核忽略 provider 的 proxy 字段，拉取域名也不进策略组兜底 / COMPATIBLE）。
     */
    fun providerDirectRules(yaml: String): List<String> =
        providerFetchHosts(yaml).map { directRuleForHost(it) }

    /** FLOW-104：全部远程 provider 的本地缓存 path（相对内核工作目录，去重）。 */
    fun providerCachePaths(yaml: String): List<String> =
        collectProviderEntries(yaml)
            .filter { it.isRemoteFetch }
            .map { it.fields["path"].orEmpty().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    /**
     * FLOW-104：确保 `dns.default-nameserver`（bootstrap）至少含一个显式 IP。
     *
     * default-nameserver 负责解析 DoH / 订阅 / 规则集域名本身；若只有 DoH 域名或 `system`，
     * 冷启动时 provider 域名解析不出来，拉取死循环。已有显式 IP 时原样返回；缺 dns 段时
     * 补最小 dns 段（其余键由 AndroidDns 兜底补齐）；流式 dns 同样处理。
     */
    fun ensureBootstrapNameserver(yaml: String): String {
        val text = normalize(yaml)
        val lines = text.split('\n').toMutableList()
        val keyIdx = findTopLevelKey(lines, "dns")
        if (keyIdx < 0) {
            val sb = StringBuilder(text.trimEnd('\n'))
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append("# FLOW-104：bootstrap 解析（显式 IP，解析订阅 / 规则集域名不依赖 DoH 域名）\n")
            sb.append("dns:\n")
            sb.append("  default-nameserver:\n")
            BOOTSTRAP_NAMESERVERS.forEach { sb.append("    - $it\n") }
            return sb.toString().trimEnd('\n')
        }
        val rest = stripComment(lines[keyIdx]).substringAfter(':', "").trim()
        if (rest.startsWith("{")) {
            // 流式 dns（可跨多行）：已有显式 IP 的 default-nameserver 则不动，否则补 / 改
            val buf = StringBuilder(rest)
            var j = keyIdx + 1
            while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                val t = stripComment(lines[j]).trim()
                if (t.isNotEmpty()) buf.append(' ').append(t)
                j++
            }
            val flow = buf.toString()
            val existing = Regex("[\"']?default-nameserver[\"']?\\s*:\\s*(\\[[^]]*]|\"[^\"]*\"|'[^']*'|[^,}]+)")
                .find(flow)?.groupValues?.get(1).orEmpty()
            if (dnsServerTokens(existing).any { isPlainIpServer(it) }) return yaml
            val replacement = "default-nameserver: [${BOOTSTRAP_NAMESERVERS.joinToString(", ")}]"
            val fixed = if (existing.isNotEmpty()) {
                flow.replace(
                    Regex("[\"']?default-nameserver[\"']?\\s*:\\s*(\\[[^]]*]|\"[^\"]*\"|'[^']*'|[^,}]+)"),
                    replacement,
                )
            } else {
                val brace = flow.lastIndexOf('}')
                if (brace < 0) return yaml
                val before = flow.substring(0, brace).trimEnd()
                val sep = if (before.endsWith("{") || before.endsWith(",")) " " else ", "
                before + sep + replacement + flow.substring(brace)
            }
            val out = ArrayList<String>()
            out.addAll(lines.subList(0, keyIdx))
            out.add("dns: $fixed")
            out.addAll(lines.subList(j.coerceAtMost(lines.size), lines.size))
            return out.joinToString("\n")
        }
        if (rest.isNotEmpty()) return yaml

        val sectionEnd = findSectionEnd(lines, keyIdx)
        var childIndent = -1
        var headerLine = -1
        var headerRest = ""
        for (i in keyIdx + 1 until sectionEnd) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) continue
            val ind = leadingIndent(raw)
            if (childIndent < 0) childIndent = ind
            if (ind != childIndent) continue
            val kv = splitKeyValue(raw.trim()) ?: continue
            if (unquoteScalar(kv.first).trim().lowercase(Locale.US) == "default-nameserver") {
                headerLine = i
                headerRest = kv.second.trim()
                break
            }
        }
        val indentStr = " ".repeat(if (childIndent > 0) childIndent else 2)
        if (headerLine < 0) {
            lines.addAll(
                keyIdx + 1,
                listOf("${indentStr}default-nameserver:") +
                    BOOTSTRAP_NAMESERVERS.map { "$indentStr  - $it" },
            )
            return lines.joinToString("\n")
        }
        if (headerRest.startsWith("[")) {
            val tokens = dnsServerTokens(headerRest)
            if (tokens.any { isPlainIpServer(it) }) return yaml
            val merged = (BOOTSTRAP_NAMESERVERS + tokens).distinct()
            val comment = lines[headerLine].substring(stripComment(lines[headerLine]).length)
            lines[headerLine] = "${indentStr}default-nameserver: [${merged.joinToString(", ")}]$comment"
            return lines.joinToString("\n")
        }
        if (headerRest.isNotEmpty()) {
            // 标量（如单个 DoH 域名 / system）：改块级列表，显式 IP 置顶，system 直接丢弃
            val scalar = unquoteScalar(headerRest)
            if (isPlainIpServer(scalar)) return yaml
            val kept = if (scalar.equals("system", ignoreCase = true)) emptyList() else listOf(scalar)
            val block = listOf("${indentStr}default-nameserver:") +
                (BOOTSTRAP_NAMESERVERS + kept).distinct().map { "$indentStr  - $it" }
            lines.removeAt(headerLine)
            lines.addAll(headerLine, block)
            return lines.joinToString("\n")
        }
        // 块级列表：收集已有条目，已有显式 IP 则不动，否则在列表头插入 IP
        var itemIndent = "$indentStr  "
        var hasPlainIp = false
        var i = headerLine + 1
        while (i < sectionEnd) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) { i++; continue }
            val ind = leadingIndent(raw)
            val trimmed = raw.trim()
            if (!trimmed.startsWith("-") || ind <= childIndent) break
            itemIndent = raw.substring(0, ind)
            if (isPlainIpServer(unquoteScalar(trimmed.removePrefix("-").trim()))) hasPlainIp = true
            i++
        }
        if (hasPlainIp) return yaml
        lines.addAll(headerLine + 1, BOOTSTRAP_NAMESERVERS.map { "$itemIndent- $it" })
        return lines.joinToString("\n")
    }

    private fun dnsServerTokens(raw: String): List<String> {
        val s = raw.trim()
        val inner = if (s.startsWith("[")) stripOuter(s, '[', ']') else s
        return splitTopLevel(inner, ',').map { unquoteScalar(it.trim()) }.filter { it.isNotEmpty() }
    }

    /** DNS 服务器是否为显式 IP（可带 `#DIRECT` 之类出站后缀或端口的 IPv4 / IPv6 字面量）。 */
    private fun isPlainIpServer(raw: String): Boolean {
        var s = unquoteScalar(raw.trim()).substringBefore('#').trim()
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end <= 0) return false
            s = s.substring(1, end)
            return s.contains(':') && s.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        }
        if (s.count { it == ':' } == 1) s = s.substringBefore(':')
        return isIpv4(s)
    }

    /**
     * FLOW-104：provider 健康诊断文案（null = 健康 / 无 provider，不静默报正常就绪）。
     *
     * [usableNodeCount] 为 /providers/proxies 读回的真实可用节点数（不含 COMPATIBLE / REJECT / DIRECT），
     * [emptyProviders] 为 0 节点 provider 名单，[allCompatibleGroups] 为成员全是 COMPATIBLE 的策略组名单，
     * [hasLocalRealProxies] 表示配置本身还有本地真实节点（此时 provider 空是降级而非无出口）。
     */
    fun providerHealthWarning(
        activeName: String,
        providerCount: Int,
        usableNodeCount: Int,
        emptyProviders: List<String> = emptyList(),
        allCompatibleGroups: List<String> = emptyList(),
        hasLocalRealProxies: Boolean = false,
    ): String? {
        if (providerCount <= 0 && allCompatibleGroups.isEmpty()) return null
        val active = activeName.trim().ifBlank { "当前配置" }
        val empty = emptyProviders.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val compat = allCompatibleGroups.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return when {
            providerCount > 0 && usableNodeCount <= 0 && !hasLocalRealProxies ->
                "「$active」的 $providerCount 个 proxy-providers 可用节点为 0" +
                    (if (empty.isNotEmpty()) "（空 provider：${empty.joinToString("、")}）" else "") +
                    (if (compat.isNotEmpty()) "，策略组 ${compat.joinToString("、")} 全为 COMPATIBLE 假连接" else "") +
                    "；内核虽已启动但没有可用出口，不视为正常就绪。请检查订阅链接与网络，provider 已强制 DIRECT 拉取并优先复用本地缓存"
            providerCount > 0 && usableNodeCount <= 0 ->
                "「$active」的 $providerCount 个 proxy-providers 可用节点为 0" +
                    (if (empty.isNotEmpty()) "（空 provider：${empty.joinToString("、")}）" else "") +
                    "，当前靠本地节点降级运行；请检查订阅链接与网络"
            compat.isNotEmpty() ->
                "「$active」的策略组 ${compat.joinToString("、")} 全为 COMPATIBLE 假连接，provider 节点未真正加载；请检查订阅链接与网络后重新连接"
            empty.isNotEmpty() ->
                "「$active」的 provider ${empty.joinToString("、")} 可用节点为 0，其余 provider 共 $usableNodeCount 个可用节点；请检查该订阅链接"
            else -> null
        }
    }

    /** 收集 proxy-providers / rule-providers 全部条目的直接字段（块式 / 流式 / 顶层流式均识别）。 */
    private fun collectProviderEntries(yaml: String): List<ProviderEntryView> {
        val out = ArrayList<ProviderEntryView>()
        for (section in listOf("proxy-providers", "rule-providers")) {
            val lines = normalize(yaml).split('\n')
            val keyIdx = findTopLevelKey(lines, section)
            if (keyIdx < 0) continue
            val rest = stripComment(lines[keyIdx]).substringAfter(':', "").trim()
            if (rest.startsWith("{")) {
                val buf = StringBuilder(rest)
                var j = keyIdx + 1
                while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                    val t = stripComment(lines[j]).trim()
                    if (t.isNotEmpty()) buf.append(' ').append(t)
                    j++
                }
                val inner = stripOuter(buf.toString(), '{', '}')
                for (part in splitTopLevel(inner, ',')) {
                    val kv = splitKeyValue(part.trim()) ?: continue
                    val value = kv.second.trim()
                    if (!value.startsWith("{")) continue
                    out.add(
                        ProviderEntryView(
                            section,
                            unquoteScalar(kv.first).trim(),
                            parseFlowMap(value).orEmpty(),
                        ),
                    )
                }
                continue
            }
            if (rest.isNotEmpty()) continue
            val sectionEnd = findSectionEnd(lines, keyIdx)
            val entryStarts = providerEntryStarts(lines, keyIdx, sectionEnd)
            for ((idx, start) in entryStarts.withIndex()) {
                val entryEnd = if (idx + 1 < entryStarts.size) entryStarts[idx + 1] else sectionEnd
                val headerKv = splitKeyValue(stripComment(lines[start]).trim()) ?: continue
                val name = unquoteScalar(headerKv.first).trim()
                val headerRest = headerKv.second.trim()
                val fields = if (headerRest.startsWith("{")) {
                    val joined = (start until entryEnd).joinToString(" ") { stripComment(lines[it]).trim() }
                    parseFlowMap("{" + joined.substringAfter('{', "")).orEmpty()
                } else if (headerRest.isEmpty()) {
                    scanDirectFields(lines, start + 1, entryEnd).mapValues { it.value.second }
                } else {
                    emptyMap()
                }
                out.add(ProviderEntryView(section, name, fields))
            }
        }
        return out
    }

    private fun providerEntryStarts(lines: List<String>, keyIdx: Int, sectionEnd: Int): List<Int> {
        var entryIndent = -1
        for (i in keyIdx + 1 until sectionEnd) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) continue
            entryIndent = leadingIndent(raw)
            break
        }
        if (entryIndent <= 0) return emptyList()
        val starts = ArrayList<Int>()
        for (i in keyIdx + 1 until sectionEnd) {
            val raw = stripComment(lines[i])
            if (raw.isBlank() || leadingIndent(raw) != entryIndent) continue
            if (splitKeyValue(raw.trim()) != null) starts.add(i)
        }
        return starts
    }

    /**
     * 扫描块式条目的直接字段：返回字段名（小写）→ (行号, 值)。
     * 嵌套映射（header: / health-check: / override: 等）里的同名字段不算直接字段。
     */
    private fun scanDirectFields(
        lines: List<String>,
        start: Int,
        end: Int,
    ): Map<String, Pair<Int, String>> {
        val fields = LinkedHashMap<String, Pair<Int, String>>()
        val nestedParents = ArrayDeque<Int>()
        var i = start
        while (i < end) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) { i++; continue }
            val ind = leadingIndent(raw)
            while (nestedParents.isNotEmpty() && nestedParents.last() >= ind) nestedParents.removeLast()
            val trimmed = raw.trim()
            val kv = if (trimmed.startsWith("-")) null else splitKeyValue(trimmed)
            if (kv != null && nestedParents.isEmpty()) {
                val key = unquoteScalar(kv.first).trim().lowercase(Locale.US)
                var value = kv.second.trim()
                var valueLine = i
                if ((value.isEmpty() || value.startsWith(">") || value.startsWith("|")) &&
                    key == "url" && i + 1 < end
                ) {
                    value = stripComment(lines[i + 1]).trim()
                    valueLine = i + 1
                }
                if (key !in fields) fields[key] = valueLine to unquoteScalar(value)
            }
            if (kv != null && kv.second.trim().isEmpty()) nestedParents.addLast(ind)
            i++
        }
        return fields
    }

    /**
     * 对某个 provider 段逐条目应用 [desired] 返回的字段赋值（字段名 → 值）：
     * 已有字段原地改值（保留缩进与行尾注释），缺失字段插入到条目直接字段之后；
     * 流式条目在闭合 `}` 前补入 / 原地改值。无任何条目需要改动时原样返回入参（幂等）。
     */
    private fun rewriteProviderSection(
        yaml: String,
        section: String,
        desired: (ProviderEntryView) -> Map<String, String>,
    ): String {
        val text = normalize(yaml)
        val lines = text.split('\n').toMutableList()
        val keyIdx = findTopLevelKey(lines, section)
        if (keyIdx < 0) return yaml
        val rest = stripComment(lines[keyIdx]).substringAfter(':', "").trim()
        if (rest.startsWith("{")) {
            val buf = StringBuilder(rest)
            var j = keyIdx + 1
            while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                val t = stripComment(lines[j]).trim()
                if (t.isNotEmpty()) buf.append(' ').append(t)
                j++
            }
            val inner = stripOuter(buf.toString(), '{', '}')
            var changed = false
            val parts = splitTopLevel(inner, ',').map { part ->
                val trimmed = part.trim()
                val kv = splitKeyValue(trimmed) ?: return@map trimmed
                val value = kv.second.trim()
                if (!value.startsWith("{")) return@map trimmed
                val name = unquoteScalar(kv.first).trim()
                val entry = ProviderEntryView(section, name, parseFlowMap(value).orEmpty())
                val want = desired(entry)
                if (want.isEmpty()) return@map trimmed
                changed = true
                "${kv.first.trim()}: ${applyFlowFields(value, want)}"
            }
            if (!changed) return yaml
            val out = ArrayList<String>()
            out.addAll(lines.subList(0, keyIdx))
            out.add("$section: {" + parts.joinToString(", ") + "}")
            out.addAll(lines.subList(j.coerceAtMost(lines.size), lines.size))
            return out.joinToString("\n")
        }
        if (rest.isNotEmpty()) return yaml

        val sectionEnd = findSectionEnd(lines, keyIdx)
        val entryStarts = providerEntryStarts(lines, keyIdx, sectionEnd)
        if (entryStarts.isEmpty()) return yaml
        val insertions = ArrayList<Pair<Int, List<String>>>() // 在该行之后插入
        val rewrites = HashMap<Int, String>()
        for ((idx, start) in entryStarts.withIndex()) {
            val entryEnd = if (idx + 1 < entryStarts.size) entryStarts[idx + 1] else sectionEnd
            val headerKv = splitKeyValue(stripComment(lines[start]).trim()) ?: continue
            val name = unquoteScalar(headerKv.first).trim()
            val headerRest = headerKv.second.trim()
            if (headerRest.startsWith("{")) {
                val joined = (start until entryEnd).joinToString(" ") { stripComment(lines[it]).trim() }
                val mapText = "{" + joined.substringAfter('{', "")
                val entry = ProviderEntryView(section, name, parseFlowMap(mapText).orEmpty())
                val want = desired(entry)
                if (want.isEmpty()) continue
                // 在闭合 } 所在行原地改写（流式条目通常单行；跨行时字段都补在闭合行前）
                for (i in entryEnd - 1 downTo start) {
                    val brace = lines[i].lastIndexOf('}')
                    if (brace < 0) continue
                    if (i == start) {
                        val braceAt = lines[i].indexOf('{')
                        val head = lines[i].substring(0, braceAt)
                        val flow = lines[i].substring(braceAt, brace + 1)
                        rewrites[i] = head + applyFlowFields(flow, want) + lines[i].substring(brace + 1)
                    } else {
                        val before = lines[i].substring(0, brace).trimEnd()
                        val sep = if (before.endsWith("{") || before.endsWith(",")) " " else ", "
                        val additions = want.entries.joinToString(", ") { "${it.key}: ${it.value}" }
                        rewrites[i] = before + sep + additions + lines[i].substring(brace)
                    }
                    break
                }
                continue
            }
            if (headerRest.isNotEmpty()) continue
            val scanned = scanDirectFields(lines, start + 1, entryEnd)
            val entry = ProviderEntryView(section, name, scanned.mapValues { it.value.second })
            val want = desired(entry)
            if (want.isEmpty()) continue
            val entryIndent = leadingIndent(lines[start])
            val missing = ArrayList<Pair<String, String>>()
            for ((field, value) in want) {
                val existing = scanned[field]
                if (existing != null) {
                    val lineNo = existing.first
                    val rawLine = lines[lineNo]
                    val comment = rawLine.substring(stripComment(rawLine).length)
                    val ind = rawLine.substring(0, leadingIndent(rawLine))
                    rewrites[lineNo] = "$ind$field: $value$comment"
                } else {
                    missing.add(field to value)
                }
            }
            if (missing.isNotEmpty()) {
                // 插入锚点：直接字段里最靠后的 path/interval/format/proxy/url/type（非空值），
                // 避免插进 header/health-check 等嵌套映射；都没有则锚点合并行 / 条目头行。
                val anchorCandidates = listOf("path", "interval", "format", "proxy", "url", "type")
                    .mapNotNull { scanned[it] }
                    .filter { it.second.isNotBlank() }
                val anchor = anchorCandidates.maxByOrNull { it.first }
                    ?: scanned["<<"]
                val anchorLine = anchor?.first ?: start
                val fieldIndent = anchor?.let {
                    lines[it.first].substring(0, leadingIndent(lines[it.first]))
                } ?: scanned.values.firstOrNull()?.let {
                    lines[it.first].substring(0, leadingIndent(lines[it.first]))
                } ?: " ".repeat(entryIndent + 2)
                insertions.add(anchorLine to missing.map { "$fieldIndent${it.first}: ${it.second}" })
            }
        }
        if (insertions.isEmpty() && rewrites.isEmpty()) return yaml
        for ((line, newText) in rewrites) lines[line] = newText
        for ((afterLine, newLines) in insertions.sortedByDescending { it.first }) {
            lines.addAll(afterLine + 1, newLines)
        }
        return lines.joinToString("\n")
    }

    /** 把字段赋值应用到流式映射文本：已有键原地改值，缺失键补在闭合 `}` 前。 */
    private fun applyFlowFields(flowMap: String, want: Map<String, String>): String {
        var out = flowMap
        for ((field, value) in want) {
            val regex = Regex("([\"']?${Regex.escape(field)}[\"']?\\s*:\\s*)(\"[^\"]*\"|'[^']*'|[^,}]+)")
            out = if (regex.containsMatchIn(out)) {
                regex.replace(out) { m -> m.groupValues[1] + value }
            } else {
                val brace = out.lastIndexOf('}')
                if (brace < 0) out else {
                    val before = out.substring(0, brace).trimEnd()
                    val sep = if (before.endsWith("{") || before.endsWith(",")) " " else ", "
                    before + sep + "$field: $value" + out.substring(brace)
                }
            }
        }
        return out
    }

    /**
     * 运行时 YAML 的最终护栏：强制自身豁免（tun.exclude-package）+ 置顶中继 DIRECT 规则
     * + rule-providers 文本规则集补 format: text（GUARD-58）
     * + FLOW-104：provider 强制 `proxy: DIRECT` 拉取、补本地缓存 path、bootstrap 显式 IP、
     *   provider 拉取域名置顶 DIRECT 规则（防拉取自走 TUN → COMPATIBLE 死循环）。
     * 内置配置与自定义 YAML 档案走同一套（都经过这里），且整体幂等。
     */
    fun applyRuntimeGuardrails(
        yaml: String,
        packageName: String = SELF_PACKAGE,
        configuredRelayUrl: String = "",
    ): String {
        var out = ensureTunExcludePackage(yaml, packageName)
        out = ensureRuleProviderTextFormat(out)
        out = ensureProviderDirectFetch(out)
        out = ensureProviderCachePaths(out)
        out = ensureBootstrapNameserver(out)
        out = prependRules(out, relayDirectRules(configuredRelayUrl) + providerDirectRules(out))
        return out
    }

    // ============================================================ 配置预检

    /** 统计一份 Clash / mihomo YAML 的真实节点数、proxy-providers 数、示例占位节点与规则 / 规则集数量。 */
    fun auditConfig(yaml: String): ConfigAudit {
        val lines = normalize(yaml).split('\n')
        val entries = parseProxyEntries(lines)
        val placeholders = entries.filter { it.placeholder }
        val rules = parseRuleEntries(lines)
        return ConfigAudit(
            proxyCount = entries.size,
            providerCount = countProxyProviders(lines),
            placeholderCount = placeholders.size,
            proxyNames = entries.map { it.name },
            placeholderNames = placeholders.map { it.name },
            filterGroupCount = countFilterGroups(lines),
            ruleCount = rules.size,
            ruleProviderCount = countTopLevelMapEntries(lines, "rule-providers"),
            ruleSetRuleCount = rules.count { it.startsWith("RULE-SET,", ignoreCase = true) },
        )
    }

    /**
     * TOAST-66：启动预检的零规则 / 规则集空加载告警（非阻塞提示，null = 无风险）。
     * - 有 rule-providers 但 rules 为 0，或 rules 里没有 RULE-SET 引用：规则集不会被引用，可能空加载 / 不生效；
     * - 完全没有 rules：分流可能全部走默认策略。
     * 文案给出可操作排查方向（规则集链接 / format / RULE-SET 引用），供预检日志、弹窗与 Toast 共用。
     */
    fun emptyRulesWarning(activeName: String, audit: ConfigAudit): String? {
        val active = activeName.trim().ifBlank { "当前配置" }
        return when {
            audit.ruleProviderCount > 0 && audit.ruleCount == 0 ->
                "「$active」声明了 ${audit.ruleProviderCount} 个 rule-providers，但 rules 为 0 条，规则集不会被引用、可能空加载而不生效；请检查规则集链接与 format，并添加 RULE-SET 规则后重试"
            audit.ruleProvidersUnused ->
                "「$active」有 ${audit.ruleProviderCount} 个 rule-providers，但 ${audit.ruleCount} 条 rules 里没有 RULE-SET 引用，规则集可能未加载 / 不生效；请确认规则集名称与 RULE-SET 引用一致"
            audit.hasNoRules ->
                "「$active」没有 rules 分流规则，流量可能全部走默认策略；请确认配置是否漏导入规则"
            else -> null
        }
    }

    /**
     * TOAST-66：内核运行后按 rule-providers 实际 ruleCount 判断空加载（供 /providers/rule 汇总复用）。
     * [ruleProviderCount] 个规则集的 [totalRuleCount] 合计为 0 时给出可操作告警；部分为 0 时点名提醒；无规则集或全部有规则返回 null。
     */
    fun zeroRuleProvidersWarning(
        activeName: String,
        ruleProviderCount: Int,
        totalRuleCount: Int,
        zeroRuleProviders: List<String> = emptyList(),
    ): String? {
        if (ruleProviderCount <= 0) return null
        val active = activeName.trim().ifBlank { "当前配置" }
        val zero = zeroRuleProviders.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return when {
            totalRuleCount <= 0 ->
                "「$active」的 $ruleProviderCount 个 rule-providers 已加载规则合计为 0，规则集可能空加载；请检查规则集链接、format 与网络后重新连接"
            zero.isNotEmpty() ->
                "「$active」的规则集 ${zero.joinToString("、")} 已加载规则为 0，可能空加载；请检查其链接与 format"
            else -> null
        }
    }

    /**
     * 启动前预检决策（v0.3.4：不再误拦带 `proxy-providers:` 的分流模板）：
     * - 0 个节点且 0 个 proxy-providers → 必定拦截（reason=empty），有可用备选档案时附带一键切换；
     * - 只有示例占位节点且没有 proxy-providers → 拦截（reason=placeholder）；
     * - **带 `proxy-providers:` 的正经分流模板（如 `iKeLee.lcf`：2 个本地节点 + 3 个订阅源）一律放行**
     *   （启动时 [SubscriptionMerger] 会把它与订阅池合体，且 mihomo 自己也会拉 provider）；
     * - 节点极少（<=2）且没有 provider、也没有可合体的订阅池、又有更多真实节点的备选档案 → 拦截（reason=few）；
     * - 其余（配置健康）→ 返回 null，直接放行。
     */
    fun preflightDecision(
        activeName: String,
        active: ConfigAudit,
        alternatives: List<ProfileCandidate>,
        hasSubscriptionPool: Boolean = false,
    ): PreflightDecision? {
        val best = alternatives
            .filter { it.audit.realProxyCount > active.realProxyCount && it.audit.realProxyCount > 0 }
            .maxByOrNull { it.audit.realProxyCount }

        val altLine = if (best != null) {
            "已找到有真实节点的档案「${best.name}」（${best.audit.summary}），可一键切换后再启动。"
        } else ""

        if (active.isEmpty) {
            // 2025-11-08 新模板（0 本地节点 / 0 Remote Proxy，只有 8 个 Remote Filter 筛选组）:
            // 有订阅池可自动合体时不当空配置拦截，由 SubscriptionMerger 挂订阅源后照常启动。
            if (hasSubscriptionPool && active.filterGroupCount > 0) return null
            return PreflightDecision(
                reason = "empty",
                title = "当前配置没有可用节点",
                message = "「$activeName」里没有任何节点（proxies 0 个、proxy-providers 0 个）。\n" +
                    "直接启动会让系统流量进入一个没有出口的 TUN，可能断网甚至远程诊断一起失联。\n" +
                    altLine +
                    (emptyRulesWarning(activeName, active)?.let { "\n$it" } ?: ""),
                activeName = activeName,
                activeAudit = active,
                alternativeId = best?.id.orEmpty(),
                alternativeName = best?.name.orEmpty(),
                alternativeProxyCount = best?.audit?.proxyCount ?: 0,
            )
        }

        val reason = when {
            // 带 proxy-providers 的模板是正经配置壳，不算「节点极少 / 未拉取」——直接放行
            active.providerCount > 0 -> return null
            active.placeholderOnly -> "placeholder"
            active.suspiciouslyFew && !hasSubscriptionPool && best != null -> "few"
            else -> return null
        }
        val title = when (reason) {
            "placeholder" -> "当前配置只有示例节点"
            "few" -> "当前配置节点极少（${active.proxyCount} 个）"
            else -> "启动前提醒"
        }
        val detail = when (reason) {
            "placeholder" -> "「$activeName」的 ${active.proxyCount} 个节点看起来全是示例占位（example.com / your-server / 空密码等），启动后大概率没有可用出口。"
            "few" -> "「$activeName」只有 ${active.proxyCount} 个节点，也没有 proxy-providers / 订阅池可自动合并，而其他档案里还有更多真实节点，可能是示例或漏导入。"
            else -> "「$activeName」只有 proxy-providers（${active.providerCount} 个），还没解析出真实节点。"
        }
        return PreflightDecision(
            reason = reason,
            title = title,
            message = "$detail\n$altLine" +
                (emptyRulesWarning(activeName, active)?.let { "\n$it" } ?: ""),
            activeName = activeName,
            activeAudit = active,
            alternativeId = best?.id.orEmpty(),
            alternativeName = best?.name.orEmpty(),
            alternativeProxyCount = best?.audit?.proxyCount ?: 0,
        )
    }

    private data class ProxyEntry(val name: String, val server: String, val placeholder: Boolean)

    private fun parseProxyEntries(lines: List<String>): List<ProxyEntry> {
        val keyIdx = findTopLevelKey(lines, "proxies")
        if (keyIdx < 0) return emptyList()
        val rest = lines[keyIdx].substringAfter(':', "").trim()
        if (rest.startsWith("[")) {
            val buf = StringBuilder(rest)
            var j = keyIdx + 1
            while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                val t = stripComment(lines[j]).trim()
                if (t.isNotEmpty()) buf.append(' ').append(t)
                j++
            }
            val inner = stripOuter(buf.toString(), '[', ']')
            if (inner.isBlank()) return emptyList()
            val out = ArrayList<ProxyEntry>()
            for (part in splitTopLevel(inner, ',')) {
                val item = part.trim()
                if (item.isEmpty()) continue
                val map = if (item.startsWith("{")) parseFlowMap(item) else parseBlockMap(listOf(item))
                if (map != null) out.add(toEntry(map))
            }
            return out
        }
        if (rest.isNotEmpty()) return emptyList()
        val end = findSectionEnd(lines, keyIdx)
        val itemStart = Regex("^([ \\t]*)-[ \\t]*(.*)$")
        val items = ArrayList<MutableList<Pair<Int, String>>>()
        var baseIndent = -1
        var cur: MutableList<Pair<Int, String>>? = null
        for (i in keyIdx + 1 until end) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) continue
            val ind = leadingIndent(raw)
            val m = itemStart.find(raw)
            if (m != null && (baseIndent < 0 || ind == baseIndent)) {
                if (baseIndent < 0) baseIndent = ind
                cur = ArrayList()
                items.add(cur)
                val afterDash = m.groupValues[2].trim()
                val extra = leadingIndent(m.groupValues[2])
                cur.add((ind + 1 + extra) to afterDash)
            } else if (cur != null && ind > baseIndent) {
                cur.add(ind to raw.trim())
            }
        }
        val out = ArrayList<ProxyEntry>()
        for (itemLines in items) {
            if (itemLines.isEmpty()) continue
            val firstText = itemLines.first().second
            val map = if (firstText.startsWith("{")) {
                val joined = itemLines.joinToString(" ") { it.second }
                parseFlowMap(joined)
            } else {
                parseBlockMap(itemLines.map { it.second })
            }
            if (map != null) out.add(toEntry(map))
        }
        return out
    }

    private fun toEntry(map: Map<String, String>): ProxyEntry {
        val name = map["name"].orEmpty()
        val server = map["server"].orEmpty()
        return ProxyEntry(name, server, looksPlaceholder(map))
    }

    private fun looksPlaceholder(map: Map<String, String>): Boolean {
        val name = map["name"].orEmpty().lowercase(Locale.US)
        val server = map["server"].orEmpty().trim().lowercase(Locale.US)
        if (server.isEmpty()) return true
        if (server == "0.0.0.0") return true
        if (placeholderHostTokens.any { server.contains(it) }) return true
        if (placeholderNameTokens.any { name.contains(it) }) return true
        if (map.containsKey("password") && map["password"].orEmpty().isBlank()) return true
        if (map.containsKey("uuid") && map["uuid"].orEmpty().isBlank()) return true
        if (map["port"].orEmpty().trim() == "0") return true
        return false
    }

    private fun parseFlowMap(raw: String): Map<String, String>? {
        val body = stripOuter(raw.trim(), '{', '}').trim()
        if (body.isEmpty()) return null
        val out = HashMap<String, String>()
        for (part in splitTopLevel(body, ',')) {
            val kv = splitKeyValue(part.trim()) ?: continue
            val key = unquoteScalar(kv.first).trim().lowercase(Locale.US)
            val value = kv.second.trim()
            out[key] = if (value.startsWith("{") || value.startsWith("[")) value else unquoteScalar(value)
        }
        return out
    }

    private fun parseBlockMap(lines: List<String>): Map<String, String>? {
        val out = HashMap<String, String>()
        for (raw in lines) {
            val text = stripComment(raw).trim()
            if (text.isEmpty() || text.startsWith("-") || text.startsWith("{")) continue
            val kv = splitKeyValue(text) ?: continue
            val key = unquoteScalar(kv.first).trim().lowercase(Locale.US)
            val value = kv.second.trim()
            out[key] = if (value.startsWith("{") || value.startsWith("[")) value else unquoteScalar(value)
        }
        return if (out.isEmpty()) null else out
    }

    /** 统计 `proxy-groups:` 中带 `filter:` / `use:` 的筛选型策略组（块式与流式均识别）。 */
    private fun countFilterGroups(lines: List<String>): Int {
        val keyIdx = findTopLevelKey(lines, "proxy-groups")
        if (keyIdx < 0) return 0
        val rest = lines[keyIdx].substringAfter(':', "").trim()
        val keyToken = Regex("[\"']?(?:filter|use)[\"']?\\s*:")
        if (rest.isNotEmpty() && !rest.startsWith("#")) {
            if (rest.startsWith("{")) return keyToken.findAll(rest).count().coerceAtLeast(1)
            return 0
        }
        val end = findSectionEnd(lines, keyIdx)
        var count = 0
        var inGroup = false
        var groupHasFilterKey = false
        var groupIndent = -1
        fun flush() {
            if (inGroup && groupHasFilterKey) count++
        }
        for (i in keyIdx + 1 until end) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) continue
            val ind = leadingIndent(raw)
            val t = raw.trim()
            val isStart = t == "-" || t.startsWith("- ")
            if (isStart && (groupIndent < 0 || ind == groupIndent)) {
                flush()
                inGroup = true
                groupHasFilterKey = false
                if (groupIndent < 0) groupIndent = ind
                val body = t.removePrefix("-").trim()
                if (keyToken.containsMatchIn(body)) groupHasFilterKey = true
                continue
            }
            if (inGroup && keyToken.containsMatchIn(t)) {
                groupHasFilterKey = true
            }
        }
        flush()
        return count
    }

    /** TOAST-66：顶层 `rules:` 条目原文（块式列表 / 流式列表均识别；空列表与标量返回空）。 */
    private fun parseRuleEntries(lines: List<String>): List<String> {
        val keyIdx = findTopLevelKey(lines, "rules")
        if (keyIdx < 0) return emptyList()
        val rest = stripComment(lines[keyIdx]).substringAfter(':', "").trim()
        if (rest.startsWith("[")) {
            val buf = StringBuilder(rest)
            var j = keyIdx + 1
            while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                val t = stripComment(lines[j]).trim()
                if (t.isNotEmpty()) buf.append(' ').append(t)
                j++
            }
            val inner = stripOuter(buf.toString(), '[', ']')
            if (inner.isBlank()) return emptyList()
            return splitTopLevel(inner, ',')
                .map { unquoteScalar(it.trim()) }
                .filter { it.isNotEmpty() }
        }
        if (rest.isNotEmpty()) return emptyList()
        val end = findSectionEnd(lines, keyIdx)
        val itemStart = Regex("^([ \\t]*)-[ \\t]+(.+)$")
        val out = ArrayList<String>()
        var baseIndent = -1
        for (i in keyIdx + 1 until end) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) continue
            val m = itemStart.find(raw) ?: continue
            val ind = m.groupValues[1].length
            if (baseIndent < 0) baseIndent = ind
            if (ind != baseIndent) continue
            val item = unquoteScalar(m.groupValues[2].trim())
            if (item.isNotEmpty()) out.add(item)
        }
        return out
    }

    private fun countProxyProviders(lines: List<String>): Int =
        countTopLevelMapEntries(lines, "proxy-providers")

    /** 顶层映射段（如 proxy-providers / rule-providers）的直接子条目数（块式与流式均识别）。 */
    private fun countTopLevelMapEntries(lines: List<String>, key: String): Int {
        val keyIdx = findTopLevelKey(lines, key)
        if (keyIdx < 0) return 0
        val rest = lines[keyIdx].substringAfter(':', "").trim()
        if (rest.startsWith("[")) return 0
        if (rest.startsWith("{")) {
            val buf = StringBuilder(rest)
            var j = keyIdx + 1
            while (bracketBalance(buf.toString()) > 0 && j < lines.size) {
                val t = stripComment(lines[j]).trim()
                if (t.isNotEmpty()) buf.append(' ').append(t)
                j++
            }
            val inner = stripOuter(buf.toString(), '{', '}')
            if (inner.isBlank()) return 0
            return splitTopLevel(inner, ',').count { it.trim().isNotEmpty() }
        }
        if (rest.isNotEmpty()) return 0
        val end = findSectionEnd(lines, keyIdx)
        var childIndent = -1
        var count = 0
        for (i in keyIdx + 1 until end) {
            val raw = stripComment(lines[i])
            if (raw.isBlank()) continue
            val ind = leadingIndent(raw)
            if (ind == 0) continue
            if (childIndent < 0) childIndent = ind
            if (ind == childIndent) {
                val t = raw.trim()
                if (t.startsWith("-")) continue
                if (splitKeyValue(t) != null) count++
            }
        }
        return count
    }

    // ============================================================ v0.3.4 诚实测速提示文案（永远以「实际加载的档案」为主语）

    /**
     * 「全部节点不在当前内核里」的诚实测速提示：主语永远是实际加载的档案 [activeName]，
     * 建议切换的 [suggestionName] 与之同名时不再输出「请切换到「Kitty」」这种自相矛盾的话。
     */
    fun testBlockedNotice(activeName: String, nodeCount: Int, suggestionName: String = ""): String {
        val active = activeName.trim().ifBlank { "当前配置" }
        val sug = suggestionName.trim()
        val tail = if (sug.isNotBlank() && sug != active) {
            "请先切换到「$sug」档案或重新开启"
        } else {
            "请先重新开启连接，或确认该档案已导入真实节点"
        }
        return "当前内核加载的是「$active」，不包含这 $nodeCount 个节点；$tail"
    }

    /** 单个节点不在当前内核里时的诚实测速提示。 */
    fun testBlockedNodeNotice(activeName: String, nodeName: String, suggestionName: String = ""): String {
        val active = activeName.trim().ifBlank { "当前配置" }
        val sug = suggestionName.trim()
        val tail = if (sug.isNotBlank() && sug != active) {
            "请先切换到「$sug」档案或重新开启"
        } else {
            "请先重新开启连接，或确认该档案已导入该节点"
        }
        return "当前内核加载的是「$active」，不包含节点「$nodeName」；$tail"
    }

    /** 部分节点不在当前内核里时的诚实测速提示。 */
    fun testPartialNotice(
        activeName: String,
        missingCount: Int,
        sample: String,
        more: String = "",
        suggestionName: String = "",
    ): String {
        val active = activeName.trim().ifBlank { "当前配置" }
        val sug = suggestionName.trim()
        val tail = if (sug.isNotBlank() && sug != active) {
            "请切换到「$sug」档案"
        } else {
            "请切换到包含它们的档案或重新开启"
        }
        return "已按当前内核「$active」核对：$missingCount 个节点不在内核中（未测速）：$sample$more；$tail"
    }

    // ============================================================ 版本显示

    fun cleanVersion(v: String): String = v.trim().trimStart('v', 'V').trim()

    /**
     * mihomo 版本显示：以二进制 `GET /version` 自报为准；与内置构建资产标签不一致时，
     * 把资产标签单独标成「构建资产」。
     * - live=v1.19.35, tag=v1.19.36 → `v1.19.35（构建资产 v1.19.36）`
     * - live=v1.19.36, tag=v1.19.36 → `v1.19.36`
     * - live 为空（内核未运行）→ `构建资产 v1.19.36`
     */
    fun versionDisplay(liveVersion: String, bundledAssetTag: String): String {
        val live = liveVersion.trim()
        val tag = bundledAssetTag.trim()
        if (live.isEmpty()) return if (tag.isEmpty()) "内核未运行" else "构建资产 $tag"
        if (tag.isEmpty() || cleanVersion(live) == cleanVersion(tag)) return live
        return "$live（构建资产 $tag）"
    }

    // ============================================================ YAML 小工具

    private fun normalize(raw: String): String =
        raw.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')

    private fun findTopLevelKey(lines: List<String>, key: String): Int {
        val regex = Regex("^([A-Za-z0-9_-]+)\\s*:")
        for (i in lines.indices) {
            val m = regex.find(lines[i]) ?: continue
            if (m.groupValues[1] == key) return i
        }
        return -1
    }

    /** 顶层段结束行号（下一个 0 缩进的非注释、非数列项行）。 */
    private fun findSectionEnd(lines: List<String>, keyIdx: Int): Int {
        var i = keyIdx + 1
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                i++
                continue
            }
            val first = line[0]
            if (first == ' ' || first == '\t' || first == '#') {
                i++
                continue
            }
            if (line == "-" || line.startsWith("- ")) {
                i++
                continue
            }
            break
        }
        return i
    }

    private fun detectChildIndent(lines: List<String>, start: Int, end: Int): String? {
        for (i in start until end) {
            val raw = stripComment(lines[i])
            if (raw.isBlank() || raw.startsWith("#")) continue
            val ind = leadingIndent(raw)
            if (ind > 0) return raw.substring(0, ind)
        }
        return null
    }

    private fun quoteYaml(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun leadingIndent(s: String): Int {
        var n = 0
        while (n < s.length && (s[n] == ' ' || s[n] == '\t')) n++
        return n
    }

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
                if (ch == quote) quote = null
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
                if (ch == quote) quote = null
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

    private fun unquoteScalar(raw: String): String {
        val s = raw.trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }
        if (s.length >= 2 && s.startsWith("'") && s.endsWith("'")) {
            return s.substring(1, s.length - 1).replace("''", "'")
        }
        return s
    }

    private fun stripOuter(text: String, open: Char, close: Char): String {
        var s = text.trim()
        if (s.startsWith(open.toString())) s = s.substring(1)
        if (s.endsWith(close.toString())) s = s.substring(0, s.length - 1)
        return s
    }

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
                if (ch == quote) quote = null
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
}
