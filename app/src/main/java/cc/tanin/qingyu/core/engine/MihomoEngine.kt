[... earlier output omitted: 2387 lines, 103998 characters dropped from the start ...]

/** CORE-131 兼容入口：只取汇总日志行（新调用方用 [prefetchHttpRuleProviders] 拿改写名单）。 */
internal fun prefetchHttpRuleProviderCaches(
    workDir: File,
    yaml: String,
    fetch: (String) -> ByteArray?,
    deadlineMillis: Long = 10_000,
): List<String> = prefetchHttpRuleProviders(workDir, yaml, fetch, deadlineMillis).logs

/** UA-134：[rewriteRuleProvidersToFile] 结果；[rewrittenNames] 为实际改成 `type: file` 的 provider。 */
internal data class RuleProviderFileRewriteResult(
    val yaml: String,
    val rewrittenNames: List<String> = emptyList(),
)

/**
 * UA-134：把顶层 `rule-providers:` 段中指定 provider 改写为 `type: file`，
 * 指向其既有本地缓存 path，并去掉 `url` / `interval` / `proxy` 字段
 * （file provider 不再直连 HTTP，内核 interval 自更新不会把未过滤的
 * USER-AGENT 行带回来）。块式与流式条目都覆盖；未指定、已是 file 或
 * 不在段内的条目原样保留。运行时 YAML 每轮启动重新生成，改写只作用于
 * 本轮候选配置，不影响用户档案里的原始 provider 定义。
 */
internal fun rewriteRuleProvidersToFile(
    yaml: String,
    providerNames: Set<String>,
): RuleProviderFileRewriteResult {
    if (providerNames.isEmpty()) return RuleProviderFileRewriteResult(yaml)
    val entriesByName = ruleProviderCacheEntries(yaml).associateBy { it.name }
    val targets = providerNames.filter { name ->
        val entry = entriesByName[name] ?: return@filter false
        entry.type.isBlank() || entry.type.equals("http", ignoreCase = true)
    }.toSet()
    if (targets.isEmpty()) return RuleProviderFileRewriteResult(yaml)

    val lines = yaml.split('\n')
    val sectionStart = lines.indexOfFirst { Regex("""^rule-providers\s*:""").containsMatchIn(it) }
    if (sectionStart < 0) return RuleProviderFileRewriteResult(yaml)
    var sectionEnd = lines.size
    for (i in sectionStart + 1 until lines.size) {
        val line = lines[i]
        if (Regex("""^[A-Za-z0-9_-]+\s*:""").containsMatchIn(line) ||
            line.trim() == "---" || line.trim() == "..."
        ) {
            sectionEnd = i
            break
        }
    }
    var entryIndent = -1
    for (i in sectionStart + 1 until sectionEnd) {
        val line = lines[i]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        entryIndent = line.length - line.trimStart().length
        break
    }
    if (entryIndent <= 0) return RuleProviderFileRewriteResult(yaml)

    fun unquote(value: String): String = value.trim().trim('"', '\'').trim()
    val entryHeader = Regex("""^(\s+)(.+?):\s*(\{.*)?$""")
    val fieldLine = Regex("""^(\s+)([A-Za-z0-9_-]+)\s*:\s*(.*?)\s*$""")
    val dropFields = setOf("url", "interval", "proxy")
    val out = ArrayList<String>(lines.size)
    val rewritten = ArrayList<String>()
    var currentName = ""
    var currentIsTarget = false
    var fieldIndent = -1
    for (i in lines.indices) {
        val line = lines[i]
        if (i <= sectionStart || i >= sectionEnd) {
            out.add(line)
            continue
        }
        if (line.isBlank() || line.trimStart().startsWith("#")) {
            out.add(line)
            continue
        }
        val indent = line.length - line.trimStart().length
        if (indent == entryIndent && !line.trimStart().startsWith("-")) {
            val header = entryHeader.find(line)
            if (header == null) {
                currentName = ""
                currentIsTarget = false
                out.add(line)
                continue
            }
            currentName = unquote(header.groupValues[2])
            currentIsTarget = currentName in targets
            fieldIndent = -1
            val flow = header.groupValues[3]
            if (currentIsTarget && flow.isNotEmpty()) {
                // 流式条目：按顶层逗号拆字段（引号内的逗号不拆），
                // type 改 file、去掉 url / interval / proxy，其余原样保留。
                val inner = flow.trim().removePrefix("{").removeSuffix("}")
                val parts = ArrayList<String>()
                var depthQuote: Char? = null
                var partStart = 0
                for (j in inner.indices) {
                    val ch = inner[j]
                    when {
                        depthQuote != null -> if (ch == depthQuote) depthQuote = null
                        ch == '"' || ch == '\'' -> depthQuote = ch
                        ch == ',' -> {
                            parts.add(inner.substring(partStart, j))
                            partStart = j + 1
                        }
                    }
                }
                parts.add(inner.substring(partStart))
                var sawType = false
                val kept = ArrayList<String>()
                for (part in parts) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val key = trimmed.substringBefore(':').trim().lowercase(Locale.US)
                    when (key) {
                        in dropFields -> Unit
                        "type" -> {
                            sawType = true
                            kept.add("type: file")
                        }
                        else -> kept.add(trimmed)
                    }
                }
                if (!sawType) kept.add(0, "type: file")
                out.add("${header.groupValues[1]}${header.groupValues[2]}: {${kept.joinToString(", ")}}")
                rewritten.add(currentName)
                continue
            }
            out.add(line)
            if (currentIsTarget && entriesByName[currentName]?.type.isNullOrBlank()) {
                // 块式条目未声明 type：紧跟标题插入 type: file。
                out.add(" ".repeat(entryIndent + 2) + "type: file")
                rewritten.add(currentName)
            }
            continue
        }
        if (!currentIsTarget) {
            out.add(line)
            continue
        }
        val m = fieldLine.find(line)
        if (m == null) {
            out.add(line)
            continue
        }
        if (fieldIndent < 0) fieldIndent = m.groupValues[1].length
        if (m.groupValues[1].length != fieldIndent) {
            out.add(line)
            continue
        }
        when (m.groupValues[2].lowercase(Locale.US)) {
            in dropFields -> Unit // 去掉 url / interval / proxy 行
            "type" -> {
                out.add("${m.groupValues[1]}type: file")
                if (currentName !in rewritten) rewritten.add(currentName)
            }
            else -> out.add(line)
        }
    }
    return if (rewritten.isEmpty()) {
        RuleProviderFileRewriteResult(yaml)
    } else {
        RuleProviderFileRewriteResult(out.joinToString("\n"), rewritten)
    }
}

/** LOG-148：[stripUnsupportedUserAgentRules] 结果；[stripped] 为被注释保留的 USER-AGENT 规则条数。 */
internal data class UserAgentRuleStripResult(
    val yaml: String,
    val stripped: Int,
)

/**
 * LOG-148：生成侧过滤运行时配置内联的 USER-AGENT 规则。
 *
 * 背景：UA-134 后真机 mihomo.log 仍逐条刷 68 条 `unsupported rule type:
 * USER-AGENT`。规则集缓存 / HTTP 预拉取已过滤（RULE-127 / CORE-131 /
 * UA-134），但配置本身内联的规则不在那条链路上：自定义 YAML 顶层
 * `rules:` 里的 `- USER-AGENT,...`、含 USER-AGENT 子规则的逻辑规则
 * （AND/OR/NOT）、以及 `type: inline` rule-provider 的 `payload:` 列表，
 * 内核启动解析时照样逐条告警。这里在候选配置落盘前把这类行注释保留
 * （与 YamlExporter 对内置导出同类规则的处理一致：不静默丢弃、不删
 * 子规则改写逻辑语义），其余规则原样保留，分流不受损；调用方按
 * [UserAgentRuleStripResult.stripped] 只记一行汇总。只动顶层 `rules:`
 * 段与 rule-providers 的 payload 列表，不碰 proxies 等其它段；
 * `DOMAIN-SUFFIX,user-agent.example.com` 等值里含 user-agent 的规则
 * 不误伤（类型必须在行首）。流式列表只处理单行引号条目
 * （`rules: ['USER-AGENT,...', 'MATCH,DIRECT']`），解析不了的形态
 * 原样保留。无可过滤行时原样返回。
 */
internal fun stripUnsupportedUserAgentRules(yaml: String): UserAgentRuleStripResult {
    if (!yaml.contains("USER-AGENT", ignoreCase = true)) {
        return UserAgentRuleStripResult(yaml, 0)
    }
    val userAgentRule = Regex("""^["']?\s*USER-AGENT\s*,""", RegexOption.IGNORE_CASE)
    val logicalRule = Regex("""^["']?\s*(AND|OR|NOT)\s*,""", RegexOption.IGNORE_CASE)
    val userAgentSubRule = Regex("""\(\s*USER-AGENT\s*,""", RegexOption.IGNORE_CASE)
    fun isUnsupported(rule: String): Boolean {
        val trimmed = rule.trim()
        return userAgentRule.containsMatchIn(trimmed) ||
            (logicalRule.containsMatchIn(trimmed) && userAgentSubRule.containsMatchIn(trimmed))
    }
    // 单行流式列表（引号条目）：剔除 USER-AGENT 条目后重组；含未引号条目时返回 null 原样保留。
    fun stripFlowList(rest: String): Pair<String, Int>? {
        val trimmed = rest.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return null
        val inner = trimmed.substring(1, trimmed.length - 1)
        val quoted = Regex("'([^']*)'|\"([^\"]*)\"").findAll(inner).toList()
        val residue = inner.replace(Regex("'[^']*'|\"[^\"]*\""), "")
        if (residue.any { !it.isWhitespace() && it != ',' }) return null
        val entries = quoted.map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        val kept = entries.filterNot { isUnsupported(it) }
        val removed = entries.size - kept.size
        if (removed == 0) return null
        val rebuilt = kept.joinToString(", ") { "'" + it.replace("'", "''") + "'" }
        return "[$rebuilt]" to removed
    }

    val topLevelKey = Regex("""^["']?([A-Za-z0-9_-]+)["']?\s*:\s*(.*?)\s*$""")
    val listItem = Regex("""^(\s*)-\s+(.*?)\s*$""")
    val payloadKey = Regex("""^(\s*)payload\s*:\s*(.*?)\s*$""")
    val lines = yaml.split('\n')
    val out = ArrayList<String>(lines.size)
    var stripped = 0
    var section = ""
    var payloadIndent = -1
    for (line in lines) {
        val top = if (line.isNotEmpty() && !line[0].isWhitespace()) {
            topLevelKey.find(line)
        } else {
            null
        }
        if (top != null) {
            section = top.groupValues[1].lowercase(Locale.US)
            payloadIndent = -1
            if (section == "rules" && top.groupValues[2].isNotEmpty()) {
                val flow = stripFlowList(top.groupValues[2])
                if (flow != null) {
                    stripped += flow.second
                    out.add("rules: ${flow.first}")
                    continue
                }
            }
            out.add(line)
            continue
        }
        if (line.isBlank() || line.trimStart().startsWith("#")) {
            out.add(line)
            continue
        }
        val indent = line.length - line.trimStart().length
        // payload 列表项允许与 payload 键同缩进；同缩进的非列表行才是 payload 结束。
        if (payloadIndent >= 0 && indent < payloadIndent) payloadIndent = -1
        if (payloadIndent >= 0 && indent == payloadIndent &&
            !line.trimStart().startsWith("-")
        ) {
            payloadIndent = -1
        }
        if (section == "rule-providers") {
            val payload = payloadKey.find(line)
            if (payload != null) {
                val rest = payload.groupValues[2]
                if (rest.isEmpty()) {
                    payloadIndent = payload.groupValues[1].length
                    out.add(line)
                    continue
                }
                val flow = stripFlowList(rest)
                if (flow != null) {
                    stripped += flow.second
                    out.add("${payload.groupValues[1]}payload: ${flow.first}")
                    continue
                }
                out.add(line)
                continue
            }
        }
        val inRuleList = section == "rules" || (section == "rule-providers" && payloadIndent >= 0)
        if (inRuleList) {
            val item = listItem.find(line)
            if (item != null && isUnsupported(item.groupValues[2])) {
                stripped++
                out.add(
                    "${item.groupValues[1]}# [LOG-148] mihomo 不支持 USER-AGENT，注释保留：" +
                        item.groupValues[2].trim().trim('"', '\''),
                )
                continue
            }
        }
        out.add(line)
    }
    return if (stripped == 0) {
        UserAgentRuleStripResult(yaml, 0)
    } else {
        UserAgentRuleStripResult(out.joinToString("\n"), stripped)
    }
}

/** RULE-111：[sanitizeRuleProvidersYaml] 结果；[notes] 为可写诊断日志的修正说明（不含完整 URL）。 */
internal data class RuleProviderSanitizeResult(
    val yaml: String,
    val notes: List<String> = emptyList(),
)

/**
 * RULE-111：修正顶层 `rule-providers:` 段的 URL / format / 缓存 path 匹配关系，
 * 内置导出与自定义 YAML 走同一套（在 [MihomoEngine] 生成运行时配置时调用）：
 * 1. GitHub 网页链（/blob/、/raw/）改写为 raw.githubusercontent.com 直链，
 *    已知 kelee.one/rules/<file>.lsr 网页 SPA 链精确改写为 rule.kelee.one/Loon/
 *    真实直链（RULE-114），否则 mihomo 下载到的是 HTML 页面（真机 5/6 个
 *    ruleset 同为约 132KB HTML、日志刷爆 parse classical rule 的根因）；
 *    未知 kelee.one/rules/<file>.lsr 无法映射时在 notes 里明确告警、不静默放过；
 * 2. 按 URL 后缀推断 format（.list/.lsr/.snippet/.txt → text，.yaml/.yml → yaml），
 *    缺失时补上、写错时纠正；
 * 3. 缓存 path 后缀与 format 对齐（text ↔ .list、yaml ↔ .yaml），避免复用
 *    已被 HTML 污染的旧缓存文件。
 * 只动 rule-providers 段，不碰 proxy-providers 与其它段；无可修正项时原样返回。
 * 流式条目只做 URL 改写（format 兜底由 RuntimeGuardrails 的 GUARD-58 负责）。
 */
internal fun sanitizeRuleProvidersYaml(yaml: String): RuleProviderSanitizeResult {
    val lines = yaml.split('\n').toMutableList()
    val sectionStart = lines.indexOfFirst { Regex("""^rule-providers\s*:""").containsMatchIn(it) }
    if (sectionStart < 0) return RuleProviderSanitizeResult(yaml)
    var sectionEnd = lines.size
    for (i in sectionStart + 1 until lines.size) {
        val line = lines[i]
        if (Regex("""^[A-Za-z0-9_-]+\s*:""").containsMatchIn(line) ||
            line.trim() == "---" || line.trim() == "..."
        ) {
            sectionEnd = i
            break
        }
    }
    val notes = LinkedHashSet<String>()

    // 1) URL 改写（块式与流式条目都覆盖；只在 rule-providers 段内）
    val githubPageUrl = Regex(
        """https?://(?:www\.)?github\.com/[^/\s"',}]+/[^/\s"',}]+/(?:blob|raw)/[^\s"',}]+""",
        RegexOption.IGNORE_CASE,
    )
    val keleeRulesUrl = Regex(
        """https?://(?:www\.)?kelee\.one/rules/[^\s"',}]+""",
        RegexOption.IGNORE_CASE,
    )
    for (i in sectionStart until sectionEnd) {
        var line = githubPageUrl.replace(lines[i]) { m ->
            YamlExporter.normalizeRuleProviderUrl(m.value)
        }
        if (line != lines[i]) {
            notes.add("rule-provider URL 已由 GitHub 网页链改写为 raw 直链（避免下载到 HTML 页面）")
        }
        line = keleeRulesUrl.replace(line) { m ->
            val normalized = YamlExporter.normalizeRuleProviderUrl(m.value)
            if (normalized != m.value) {
                notes.add(
                    "rule-provider URL 已由 kelee.one/rules 网页链改写为 " +
                        "${YamlExporter.redactedRuleProviderUrl(normalized)} 真实直链（避免下载到 HTML 页面）",
                )
            } else if (YamlExporter.isUnmappedKeleeRulesUrl(m.value)) {
                notes.add(
                    "警告：未知 kelee.one/rules 规则集无法映射到 rule.kelee.one/Loon 直链，" +
                        "原样保留但下载到的可能是 HTML 页面：${YamlExporter.redactedRuleProviderUrl(m.value)}",
                )
            }
            normalized
        }
        lines[i] = line
    }

    // 2) 块式条目的 format / path 对齐
    fun unquote(value: String): String = value.trim().trim('"', '\'').trim()
    var entryIndent = -1
    for (i in sectionStart + 1 until sectionEnd) {
        val line = lines[i]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        entryIndent = line.length - line.trimStart().length
        break
    }
    if (entryIndent <= 0) {
        return RuleProviderSanitizeResult(lines.joinToString("\n"), notes.toList())
    }
    val entryHeader = Regex("""^(\s+)(.+?):\s*(?:#.*)?$""")
    val entryStarts = ArrayList<Int>()
    for (i in sectionStart + 1 until sectionEnd) {
        val line = lines[i]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        val indent = line.length - line.trimStart().length
        if (indent == entryIndent && !line.trimStart().startsWith("-") && entryHeader.matches(line)) {
            entryStarts.add(i)
        }
    }
    val fieldLine = Regex("""^(\s+)([A-Za-z0-9_-]+)\s*:\s*(.*?)\s*$""")
    // 倒序处理条目，插入 format 行不影响前面条目的行号
    for (entryIdx in entryStarts.indices.reversed()) {
        val start = entryStarts[entryIdx]
        val end = if (entryIdx + 1 < entryStarts.size) entryStarts[entryIdx + 1] else sectionEnd
        val name = unquote(entryHeader.find(lines[start])?.groupValues?.get(2).orEmpty())
        var fieldIndent = -1
        var urlLine = -1
        var urlValue = ""
        var formatLine = -1
        var formatValue = ""
        var pathLine = -1
        var pathValue = ""
        for (i in start + 1 until end) {
            val m = fieldLine.find(lines[i]) ?: continue
            val indent = m.groupValues[1].length
            if (fieldIndent < 0) fieldIndent = indent
            if (indent != fieldIndent) continue // 嵌套映射（如 header:）的字段不算条目字段
            when (m.groupValues[2].lowercase(Locale.US)) {
                "url" -> { urlLine = i; urlValue = unquote(m.groupValues[3]) }
                "format" -> { formatLine = i; formatValue = unquote(m.groupValues[3]) }
                "path" -> { pathLine = i; pathValue = unquote(m.groupValues[3]) }
            }
        }
        if (urlLine < 0 || fieldIndent < 0) continue
        val inferred = YamlExporter.ruleProviderFormat(urlValue, name) ?: continue
        val indentStr = " ".repeat(fieldIndent)
        when {
            formatLine >= 0 && !formatValue.equals(inferred, ignoreCase = true) -> {
                lines[formatLine] = "${indentStr}format: $inferred"
                notes.add("「$name」format 已纠正为 $inferred（与 URL 后缀匹配）")
            }
            formatLine < 0 -> {
                lines.add(urlLine + 1, "${indentStr}format: $inferred")
                notes.add("「$name」已补 format: $inferred（与 URL 后缀匹配）")
            }
        }
        if (pathLine >= 0 && pathValue.isNotEmpty()) {
            val ext = pathValue.substringAfterLast('.', "").lowercase(Locale.US)
            val desiredExt = when {
                inferred == "text" && ext in setOf("yaml", "yml") -> "list"
                inferred == "yaml" && ext in setOf("list", "lsr", "snippet", "txt") -> "yaml"
                else -> null
            }
            if (desiredExt != null) {
                val newPath = pathValue.dropLast(ext.length) + desiredExt
                // format 插入行在 urlLine 之后，若 path 在其后行号已 +1
                val effectivePathLine = if (formatLine < 0 && pathLine > urlLine) pathLine + 1 else pathLine
                lines[effectivePathLine] = "${indentStr}path: ${YamlExporter.yamlStr(newPath)}"
                notes.add("「$name」缓存 path 后缀已对齐为 .$desiredExt（避开可能已被 HTML 污染的旧缓存）")
            }
        }
    }
    return RuleProviderSanitizeResult(lines.joinToString("\n"), notes.toList())
}

/**
 * CFG-27：运行时端口注入结果。[httpPort] 为本机 HTTP/mixed 实际端口（回写 MihomoRuntime.MIXED_PORT）；
 * [socksPort] 为 SOCKS5 实际端口（双端口拆分时与 [httpPort] 不同，mixed 时与之相同，CTRL-56 指纹校验用）。
 */
internal data class RuntimePorts(
    val httpPort: Int,
    val yamlLines: List<String>,
    val label: String,
    val socksPort: Int = httpPort,
) {
    /** CTRL-56：本次预期在 /configs 里看到的代理端口指纹（双端口拆分看 port/socks-port，mixed 看 mixed-port）。 */
    fun fingerprintLabel(): String =
        if (httpPort != socksPort) "port=$httpPort / socks-port=$socksPort" else "mixed-port=$httpPort"
}

/**
 * CFG-27：按通用设置 wifiHttpPort / wifiSocks5Port 生成运行时端口行，不再写死 7890。
 * - 两者有效且不同：`port:`（HTTP）+ `socks-port:`（SOCKS5）分别生效；
 * - 两者相同、或只有一个有效：单个 `mixed-port:` 同时服务 HTTP/SOCKS5；
 * - 都无效（<=0 或 >65535）：回落默认 `mixed-port: 7890`。
 */
internal fun runtimePorts(wifiHttpPort: Int, wifiSocks5Port: Int): RuntimePorts {
    val http = wifiHttpPort.takeIf { it in 1..65535 }
    val socks = wifiSocks5Port.takeIf { it in 1..65535 }
    return when {
        http != null && socks != null && http != socks -> RuntimePorts(
            httpPort = http,
            yamlLines = listOf("port: $http", "socks-port: $socks"),
            label = "HTTP $http / SOCKS5 $socks",
            socksPort = socks,
        )
        http != null || socks != null -> {
            val port = http ?: socks!!
            RuntimePorts(port, listOf("mixed-port: $port"), "mixed-port $port")
        }
        else -> RuntimePorts(
            MihomoRuntime.DEFAULT_MIXED_PORT,
            listOf("mixed-port: ${MihomoRuntime.DEFAULT_MIXED_PORT}"),
            "mixed-port ${MihomoRuntime.DEFAULT_MIXED_PORT}（通用端口设置无效，回落默认）",
        )
    }
}

/**
 * CORE-131：运行时 config.yaml 的控制器行。固定端口选定后必须原样写入
 * `external-controller: 127.0.0.1:<port>`（如 9090），内核才真正绑到该端口；
 * 抽为纯函数供单测锁定，避免生成链路里端口被改写 / 丢弃。
 */
internal fun externalControllerYamlLine(port: Int): String =
    "external-controller: ${MihomoRuntime.API_HOST}:$port"

/**
 * CTRL-56 / RULE-127：选定本次运行的控制器端口并回写 [MihomoRuntime.API_PORT]。
 *
 * - [fixedPort] 为合法固定端口（1024..65535）且空闲、不与代理端口冲突时直接用它；
 *   被占用 / 与 [reservedPorts] 冲突时回退随机空闲端口并写明日志，不阻塞启动；
 * - [fixedPort] 非法（非 0 且不在 1024..65535）时直接回退随机空闲端口并写明日志；
 * - [fixedPort] 为 0（自动）时维持 CTRL-56 行为：[preferred]（默认 9090）空闲直接用，
 *   被占（如 Box for Root 等其它 mihomo 实例已监听 9090）或与代理端口冲突时
 *   改用 `ServerSocket(0)` 分配的空闲端口（跳过 [reservedPorts] 与 [preferred] 本身）；
 * - [assumePreferredOurs] 为 true 时（重连、旧隧道还在跑）[preferred] 正被自家旧内核占用，
 *   固定端口等于 [preferred] 或自动模式时直接复用，不做空闲探测——新内核在停旧隧道后
 *   接管同一端口，候选配置预检失败也不惊动旧隧道；
 * - 随机端口分配异常时回落 [preferred] 并写日志，靠 waitUntilReady 的 /configs 指纹校验
 *   兜底防串台，绝不因选端口失败而崩溃启动流程。
 * 实际端口落盘 [portFile]（filesDir/mihomo/api.port）。
 *
 * [isPortFree] / [allocateFreePort] 可注入以便单测；默认实现真实绑定 127.0.0.1 探测 / 分配。
 */
internal fun pickControllerPort(
    preferred: Int = MihomoRuntime.DEFAULT_API_PORT,
    fixedPort: Int = 0,
    portFile: File? = null,
    reservedPorts: Set<Int> = emptySet(),
    assumePreferredOurs: Boolean = false,
    isPortFree: (Int) -> Boolean = ::isControllerPortFree,
    allocateFreePort: () -> Int = ::allocateFreeControllerPort,
    fixedPortProbeAttempts: Int = 5,
    fixedPortProbeDelayMs: Long = 400,
    sleep: (Long) -> Unit = { Thread.sleep(it) },
): Int {
    fun allocateRandom(exclude: Set<Int>): Int? {
        var attempts = 0
        while (attempts < 16) {
            attempts++
            val candidate = runCatching { allocateFreePort() }.getOrNull() ?: return null
            if (candidate in 1..65535 && candidate !in exclude && candidate !in reservedPorts) {
                return candidate
            }
        }
        return null
    }

    var chosen: Int? = null
    var logMessage: String? = null
    when {
        fixedPort != 0 && !MihomoRuntime.isValidFixedControllerPort(fixedPort) -> {
            chosen = allocateRandom(setOf(preferred, fixedPort))
            logMessage = if (chosen != null) {
                "固定控制器端口 $fixedPort 非法（须为 1024..65535，0 为自动），" +
                    "已回退随机空闲端口 127.0.0.1:$chosen，不阻塞内核启动"
            } else {
                "固定控制器端口 $fixedPort 非法且随机端口分配失败，回落首选端口 127.0.0.1:$preferred；" +
                    "就绪判定仍会校验 /configs 端口指纹，串台时拒绝判定就绪"
            }
        }
        fixedPort != 0 -> {
            // CORE-131：固定端口探活重试——重连时旧内核 / 残留进程可能正在
            // 退出、端口尚未释放，一次探活失败就回退随机端口会让用户设的
            // 9090 永远不生效。短暂重试后仍被占才回退（真被占用才回退）。
            var probeAttempts = 0
            fun probeFixedPort(): Boolean {
                val maxAttempts = fixedPortProbeAttempts.coerceIn(1, 10)
                while (probeAttempts < maxAttempts) {
                    probeAttempts++
                    if (runCatching { isPortFree(fixedPort) }.getOrDefault(false)) return true
                    if (probeAttempts < maxAttempts && fixedPortProbeDelayMs > 0) {
                        runCatching { sleep(fixedPortProbeDelayMs) }
                    }
                }
                return false
            }
            val fixedUsable = fixedPort !in reservedPorts &&
                ((assumePreferredOurs && fixedPort == preferred) || probeFixedPort())
            if (fixedUsable) {
                chosen = fixedPort
                logMessage = "控制器端口选定 127.0.0.1:$fixedPort（固定控制器端口可用" +
                    (if (probeAttempts > 1) "，探活第 $probeAttempts 次成功" else "") + "）"
            } else {
                chosen = allocateRandom(setOf(preferred, fixedPort))
                val reason = if (fixedPort in reservedPorts) {
                    "与本次代理端口冲突"
                } else {
                    "已被占用"
                }
                logMessage = if (chosen != null) {
                    "固定控制器端口 127.0.0.1:$fixedPort $reason，" +
                        "已回退随机空闲端口 127.0.0.1:$chosen，不阻塞内核启动"
                } else {
                    "固定控制器端口 127.0.0.1:$fixedPort $reason 且随机端口分配失败，" +
                        "回落首选端口 127.0.0.1:$preferred；就绪判定仍会校验 /configs 端口指纹，串台时拒绝判定就绪"
                }
            }
        }
        else -> {
            val preferredUsable = preferred in 1..65535 && preferred !in reservedPorts &&
                (assumePreferredOurs || runCatching { isPortFree(preferred) }.getOrDefault(false))
            if (preferredUsable) {
                chosen = preferred
                logMessage = "控制器端口选定 127.0.0.1:$preferred（首选端口可用）"
            } else {
                chosen = allocateRandom(setOf(preferred))
                logMessage = if (chosen != null) {
                    "控制器首选端口 127.0.0.1:$preferred 已被占用或与代理端口冲突（疑似 Box for Root 等其它 mihomo 实例），" +
                        "已自动切换到空闲端口 127.0.0.1:$chosen，避免串台操控对方实例"
                } else {
                    "控制器空闲端口分配失败，回落首选端口 127.0.0.1:$preferred；" +
                        "就绪判定仍会校验 /configs 端口指纹，串台时拒绝判定就绪"
                }
            }
        }
    }
    val port = chosen ?: preferred
    MihomoRuntime.setApiPort(port)
    logMessage?.let { DiagLog.add("ENGINE", it) }
    if (portFile != null) {
        runCatching {
            portFile.parentFile?.mkdirs()
            portFile.writeText(port.toString())
        }.onFailure { e ->
            DiagLog.add("ENGINE", "控制器端口落盘 ${portFile.name} 失败：${e.message ?: e.javaClass.simpleName}（实际端口 $port 不受影响）")
        }
    }
    return port
}

/**
 * CTRL-56 / CORE-131：真实绑定 127.0.0.1:[port] 探测是否空闲（绑上立即释放；
 * 对方绑 0.0.0.0 同端口也会探测为占用）。
 * 探活必须开 SO_REUSEADDR：旧控制器连接关闭后残留的 TIME_WAIT 会让
 * reuseAddress=false 的绑定误报占用，用户设的固定端口 9090 因此被误判
 * 「被占用」而回退随机端口；开 REUSEADDR 后仍无法与活跃监听者同绑，
 * 真被占用时依然正确返回 false，mihomo 本身绑定亦带 REUSEADDR。
 */
internal fun isControllerPortFree(port: Int): Boolean = runCatching {
    ServerSocket().use { socket ->
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName(MihomoRuntime.API_HOST), port))
    }
    true
}.getOrDefault(false)

/** CTRL-56：用 `ServerSocket(0)` 在 127.0.0.1 上分配一个当前空闲端口（绑上取号后立即释放给 mihomo）。 */
internal fun allocateFreeControllerPort(): Int =
    ServerSocket().use { socket ->
        socket.reuseAddress = false
        socket.bind(InetSocketAddress(InetAddress.getByName(MihomoRuntime.API_HOST), 0))
        socket.localPort
    }

/**
 * CTRL-56：/configs 应答的代理端口指纹是否与本次预期一致（纯函数，可单测）。
 *
 * 双端口拆分（HTTP/SOCKS5 不同）要求 port 与 socks-port 都对上；mixed 模式要求
 * mixed-port 对上。不要求其余字段为 0，避免不同内核版本对未设置端口的回报差异误杀自家实例；
 * 对方实例只要代理端口配置不同（如 Box for Root 的 mixed-port 与本次预期不同）即判不匹配。
 */
internal fun controllerFingerprintMatches(actual: MihomoConfigsPorts, expected: RuntimePorts): Boolean =
    if (expected.httpPort != expected.socksPort) {
        actual.port == expected.httpPort && actual.socksPort == expected.socksPort
    } else {
        actual.mixedPort == expected.httpPort
    }

/**
 * CFG-27：向基础 YAML 注入 `type: tailscale` 出站（名称 [TailscaleConfig.PROXY_NAME]）。
 * 返回（新 YAML, 是否注入, 备注）；已存在同名出站时不重复注入。
 *
 * 流式 `proxies: [{...}, {...}]`（含跨行）不再被覆盖丢弃：原有流式节点逐个转成
 * 块级列表项保全，Tailscale 出站插在最前。空流式 `proxies: []` 直接转块级。
 */
internal fun injectTailscaleProxyYaml(yaml: String, ts: TailscaleConfig): Triple<String, Boolean, String> {
    val name = TailscaleConfig.PROXY_NAME
    val exists = Regex("""name\s*:\s*["']?${Regex.escape(name)}["']?\s*(?:$|[,}\]])""", RegexOption.MULTILINE)
        .containsMatchIn(yaml)
    if (exists) return Triple(yaml, false, "基础配置里已存在同名出站 $name")
    val block = ArrayList<String>()
    block.add("  - name: ${YamlExporter.yamlStr(name)}")
    block.add("    type: tailscale")
    if (ts.hostname.isNotBlank()) block.add("    hostname: ${YamlExporter.yamlStr(ts.hostname.trim())}")
    if (ts.authKey.isNotBlank()) block.add("    auth-key: ${YamlExporter.yamlStr(ts.authKey.trim())}")
    if (ts.controlUrl.isNotBlank()) block.add("    control-url: ${YamlExporter.yamlStr(ts.controlUrl.trim())}")
    block.add("    state-dir: ./tailscale")
    block.add("    ephemeral: false")
    block.add("    udp: ${ts.udp}")
    block.add("    accept-routes: ${ts.acceptRoutes}")
    if (ts.exitNode.isNotBlank()) {
        block.add("    exit-node: ${YamlExporter.yamlStr(ts.exitNode.trim())}")
        block.add("    exit-node-allow-lan-access: ${ts.exitNodeAllowLanAccess}")
    }
    if (ts.dialerProxy.isNotBlank()) block.add("    dialer-proxy: ${YamlExporter.yamlStr(ts.dialerProxy.trim())}")
    val lines = yaml.split('\n').toMutableList()
    val keyRegex = Regex("""^["']?proxies["']?\s*:\s*(.*)$""")
    val keyIdx = lines.indexOfFirst { keyRegex.containsMatchIn(it) }
    if (keyIdx < 0) {
        val head = StringBuilder()
        head.append("proxies:\n")
        block.forEach { head.append(it).append('\n') }
        head.append(yaml)
        return Triple(head.toString(), true, "")
    }
    val inline = keyRegex.find(lines[keyIdx])!!.groupValues[1].trim()
    if (!inline.startsWith("[")) {
        lines.addAll(keyIdx + 1, block)
        return Triple(lines.joinToString("\n"), true, "")
    }
    // 流式 proxies：收集到配平的 ] 为止（含跨行），原节点逐个转块级保全。
    var depth = 0
    var endIdx = keyIdx
    val flowText = StringBuilder()
    var closed = false
    while (endIdx < lines.size && !closed) {
        val part = if (endIdx == keyIdx) inline else lines[endIdx]
        flowText.append(part).append('\n')
        var inSingle = false
        var inDouble = false
        for (c in part) {
            when {
                inSingle -> if (c == '\'') inSingle = false
                inDouble -> if (c == '"') inDouble = false
                c == '\'' -> inSingle = true
                c == '"' -> inDouble = true
                c == '[' || c == '{' -> depth++
                c == ']' || c == '}' -> {
                    depth--
                    if (depth == 0) closed = true
                }
            }
        }
        if (!closed) endIdx++
    }
    if (!closed) {
        // 流式列表未配平：不冒险改写原配置，明确报未注入原因。
        return Triple(yaml, false, "proxies 流式列表未配平（缺少 ]），为保全原节点未注入 Tailscale 出站")
    }
    val inner = flowText.toString().trim().removePrefix("[").let { text ->
        val close = text.lastIndexOf(']')
        if (close >= 0) text.substring(0, close) else text
    }
    val preserved = splitFlowItems(inner).map { "  - $it" }
    val replacement = ArrayList<String>()
    replacement.add("proxies:")
    replacement.addAll(block)
    replacement.addAll(preserved)
    val out = ArrayList<String>()
    out.addAll(lines.subList(0, keyIdx))
    out.addAll(replacement)
    out.addAll(lines.subList(endIdx + 1, lines.size))
    return Triple(out.joinToString("\n"), true, "")
}

/** 按顶层逗号拆分流式集合内容，尊重引号与嵌套 []/{}。 */
internal fun splitFlowItems(inner: String): List<String> {
    val items = ArrayList<String>()
    val cur = StringBuilder()
    var depth = 0
    var inSingle = false
    var inDouble = false
    for (c in inner) {
        when {
            inSingle -> {
                cur.append(c)
                if (c == '\'') inSingle = false
            }
            inDouble -> {
                cur.append(c)
                if (c == '"') inDouble = false
            }
            c == '\'' -> { inSingle = true; cur.append(c) }
            c == '"' -> { inDouble = true; cur.append(c) }
            c == '[' || c == '{' -> { depth++; cur.append(c) }
            c == ']' || c == '}' -> { depth--; cur.append(c) }
            c == ',' && depth == 0 -> {
                val item = cur.toString().trim()
                if (item.isNotEmpty()) items.add(item.replace(Regex("\\s*\n\\s*"), " "))
                cur.clear()
            }
            else -> cur.append(c)
        }
    }
    val last = cur.toString().trim()
    if (last.isNotEmpty()) items.add(last.replace(Regex("\\s*\n\\s*"), " "))
    return items
}

/**
 * PROC-65：一次自家残留进程回收的结果，供诊断日志与单测核对。
 * [found] 为回收前锁定的全部自家目标 pid（PID 文件 + /proc 扫描，去重排序）；
 * [remaining] 为 TERM/KILL（及可能的 su 升级）后仍可观测存活的目标 pid。
 */
internal data class OwnMihomoReapResult(
    val found: List<Int>,
    val remaining: List<Int>,
)

/**
 * PROC-65：判断一段 /proc cmdline 是否为**本应用自己**的 mihomo 内核进程（纯函数，可单测）。
 *
 * 精确匹配三件套，缺一不可，绝不做子串误判：
 * 1. argv0 的 basename 必须是 `libmihomo.so`（内置内核）或 `mihomo`（热更内核），
 *    且 argv0 路径含本应用包名段 `cc.tanin.qingyu`（含 `cc.tanin.qingyu-…` 安装目录段）；
 * 2. `-d` 参数必须精确等于 [dataDir]（本应用 filesDir/mihomo 工作目录）；
 * 3. `-f` 参数必须精确等于 `[dataDir]/config.yaml`（正式配置；`-t` 预检用的是
 *    candidate 文件，天然被排除，不会误杀正在预检的进程）。
 *
 * 因此 Box for Root 等第三方内核（可执行路径不含本包名、`-d` 指向它自己的目录）
 * 以及仅在参数里提到 libmihomo.so 的 grep/编辑器进程都不会匹配。
 * cmdline 可为 NUL 分隔（/proc 原始格式）或空格拼接（个别 ROM / 单测）。
 */
internal fun matchesOwnMihomoCmdline(cmdline: String, dataDir: String): Boolean {
    val dir = dataDir.trim().trimEnd('/')
    if (dir.isEmpty()) return false
    val nulTokens = cmdline.split('\u0000').map { it.trim() }.filter { it.isNotEmpty() }
    if (nulTokens.isEmpty()) return false
    val tokens = if (nulTokens.size == 1 && nulTokens[0].contains(' ')) {
        nulTokens[0].split(Regex("\\s+")).filter { it.isNotEmpty() }
    } else {
        nulTokens
    }
    val argv0 = tokens[0].trim('"', '\'')
    val baseName = argv0.substringAfterLast('/').lowercase(Locale.US)
    if (baseName != MihomoRuntime.BIN_NAME && baseName != "mihomo") return false
    val ownPackageSegment = argv0.split('/').any { segment ->
        segment == "cc.tanin.qingyu" || segment.startsWith("cc.tanin.qingyu-")
    }
    if (!ownPackageSegment) return false
    var workDirArg: String? = null
    var configArg: String? = null
    var i = 1
    while (i < tokens.size) {
        val token = tokens[i]
        when {
            token == "-d" && i + 1 < tokens.size -> { workDirArg = tokens[i + 1]; i += 2 }
            token.startsWith("-d=") -> { workDirArg = token.removePrefix("-d="); i++ }
            token == "-f" && i + 1 < tokens.size -> { configArg = tokens[i + 1]; i += 2 }
            token.startsWith("-f=") -> { configArg = token.removePrefix("-f="); i++ }
            else -> i++
        }
    }
    return workDirArg?.trim()?.trimEnd('/') == dir &&
        configArg?.trim()?.trimEnd('/') == "$dir/${MihomoEngine.CONFIG_NAME}"
}

/** PROC-65：[matchesOwnMihomoCmdline] 的 /proc 原始字节版本。 */
internal fun matchesOwnMihomoCmdline(cmdline: ByteArray, dataDir: String): Boolean =
    matchesOwnMihomoCmdline(String(cmdline, Charsets.UTF_8), dataDir)

/**
 * PROC-65：扫描 [procDir]（默认 /proc，单测可注入临时目录）下数字 pid 目录，
 * 返回 cmdline 精确匹配本应用内核的全部 pid（排序、排除自身 pid 与 pid<=1）。
 * 读不到 cmdline 的进程（已退出 / 无权限 / hidepid）直接跳过——Root 残留由
 * PID 文件兜底锁定（见 [reapOwnMihomoProcesses]）。
 */
internal fun findOwnMihomoPids(procDir: File, dataDir: String): List<Int> {
    val ownPid = runCatching { File(procDir, "self").canonicalFile.name.toIntOrNull() }.getOrNull() ?: -1
    val entries = runCatching { procDir.listFiles() }.getOrNull() ?: return emptyList()
    val found = ArrayList<Int>()
    for (entry in entries) {
        val pid = entry.name.toIntOrNull() ?: continue
        if (pid <= 1 || pid == ownPid) continue
        val cmdline = runCatching { File(entry, "cmdline").readBytes() }.getOrNull() ?: continue
        if (cmdline.isEmpty()) continue
        if (matchesOwnMihomoCmdline(cmdline, dataDir)) found.add(pid)
    }
    return found.sorted()
}

/**
 * PROC-65：回收全部自家 libmihomo.so 残留进程（stop 与冷启动 start 共用）。
 *
 * 目标锁定 = [findOwnMihomoPids] 扫描结果 ∪ [pidFile] 指向的 pid：
 * - PID 文件是 Root 内核的唯一可靠句柄（hidepid 下应用 uid 可能看不到 root 进程）；
 *   但若该 pid 的 cmdline 可读且明确不是自家内核，说明 pid 已被复用，绝不误杀。
 * - 信号顺序：TERM → 短暂等待 → 对残留 KILL → 再等待；[useRoot]=true 时全程经 su；
 *   免 Root 杀不掉（上次 Root 残留、pid 文件已被删等）且 [escalateToRoot]=true 时
 *   升级 su 再 TERM/KILL 一轮。任何失败都不抛异常、不阻塞调用方太久。
 * - 回收干净（[OwnMihomoReapResult.remaining] 为空）后清理 [pidFile] 与过期
 *   [apiPortFile]；仍有残留时保留两者，下次停止/启动可凭 pid 文件重试，
 *   且 api.port 仍与真实监听一致，不制造假状态。
 *
 * [killPids] 可注入以便单测：参数依次为 (pids, force=KILL, useRoot)。
 */
internal fun reapOwnMihomoProcesses(
    dataDir: String,
    procDir: File = File("/proc"),
    pidFile: File? = null,
    apiPortFile: File? = null,
    useRoot: Boolean = false,
    escalateToRoot: Boolean = true,
    killPids: (pids: List<Int>, force: Boolean, useRoot: Boolean) -> Unit = { pids, force, root ->
        defaultKillOwnMihomo(pids, force, root)
    },
    pollIntervalMs: Long = 100L,
    termWaitMs: Long = 800L,
    killWaitMs: Long = 600L,
): OwnMihomoReapResult {
    val pidFilePid = pidFile?.let { file ->
        runCatching { file.readText().trim().toIntOrNull() }.getOrNull()
    } ?: 0
    val targets = ownMihomoTargetPids(procDir, dataDir, pidFilePid)
    if (targets.isEmpty()) {
        // 无残留：顺手清掉过期的 pid/api.port，避免下次误判运行态。
        cleanStaleRuntimeFiles(pidFile, apiPortFile)
        return OwnMihomoReapResult(found = emptyList(), remaining = emptyList())
    }
    DiagLog.add(
        "ENGINE",
        "PROC-65：发现自家 libmihomo.so 进程 ${targets.size} 个（pid=${targets.joinToString(",")}），" +
            "开始回收${if (useRoot) "（经 su）" else ""}",
    )
    var remaining = signalAndWait(targets, false, useRoot, procDir, dataDir, killPids, pollIntervalMs, termWaitMs)
    if (remaining.isNotEmpty()) {
        remaining = signalAndWait(remaining, true, useRoot, procDir, dataDir, killPids, pollIntervalMs, killWaitMs)
    }
    if (remaining.isNotEmpty() && !useRoot && escalateToRoot) {
        DiagLog.add(
            "ENGINE",
            "PROC-65：免 Root 未能回收残留（pid=${remaining.joinToString(",")}，疑似上次 Root 内核），升级 su 重试",
        )
        remaining = signalAndWait(remaining, false, true, procDir, dataDir, killPids, pollIntervalMs, termWaitMs)
        if (remaining.isNotEmpty()) {
            remaining = signalAndWait(remaining, true, true, procDir, dataDir, killPids, pollIntervalMs, killWaitMs)
        }
    }
    if (remaining.isEmpty()) {
        cleanStaleRuntimeFiles(pidFile, apiPortFile)
        DiagLog.add("ENGINE", "PROC-65：自家 libmihomo.so 残留已全部回收，端口/TUN 应已释放，mihomo.pid 与 api.port 已清理")
    }
    return OwnMihomoReapResult(found = targets, remaining = remaining)
}

/** PROC-65：目标 pid = /proc 扫描匹配 ∪ PID 文件 pid（cmdline 可读且非自家时排除，防 pid 复用误杀）。 */
private fun ownMihomoTargetPids(procDir: File, dataDir: String, pidFilePid: Int): List<Int> {
    val targets = findOwnMihomoPids(procDir, dataDir).toMutableSet()
    if (pidFilePid > 1 && pidFilePid !in targets) {
        val cmdline = runCatching { File(File(procDir, pidFilePid.toString()), "cmdline").readBytes() }.getOrNull()
        val readable = cmdline != null && cmdline.isNotEmpty()
        if (!readable || matchesOwnMihomoCmdline(cmdline!!, dataDir)) {
            targets.add(pidFilePid)
        } else {
            DiagLog.add("ENGINE", "PROC-65：mihomo.pid 指向的 pid=$pidFilePid 已不是自家内核（pid 复用），不结束该进程")
        }
    }
    return targets.sorted()
}

/** PROC-65：对 [pids] 发信号并轮询等待其消失，返回仍可观测存活的 pid。 */
private fun signalAndWait(
    pids: List<Int>,
    force: Boolean,
    useRoot: Boolean,
    procDir: File,
    dataDir: String,
    killPids: (List<Int>, Boolean, Boolean) -> Unit,
    pollIntervalMs: Long,
    waitMs: Long,
): List<Int> {
    runCatching { killPids(pids, force, useRoot) }
    var remaining = pids.filter { pid -> ownMihomoPidAlive(procDir, dataDir, pid) }
    var waited = 0L
    while (remaining.isNotEmpty() && waited < waitMs) {
        runCatching { Thread.sleep(pollIntervalMs) }
        waited += pollIntervalMs
        remaining = pids.filter { pid -> ownMihomoPidAlive(procDir, dataDir, pid) }
    }
    return remaining
}

/**
 * PROC-65：目标 pid 是否仍可观测存活。cmdline 可读时以是否仍匹配自家内核为准
 * （pid 被复用即视为已回收）；cmdline 不可读时以 /proc/<pid> 目录是否可见为准
 * （hidepid 下不可见的 Root 进程发完信号后无法观测，按已回收处理，
 * su 包装进程的退出由 stopInternal 另行等待确认）。
 */
private fun ownMihomoPidAlive(procDir: File, dataDir: String, pid: Int): Boolean {
    val pidDir = File(procDir, pid.toString())
    val cmdline = runCatching { File(pidDir, "cmdline").readBytes() }.getOrNull()
    if (cmdline != null && cmdline.isNotEmpty()) {
        return matchesOwnMihomoCmdline(cmdline, dataDir)
    }
    return runCatching { pidDir.exists() }.getOrDefault(false)
}

private fun cleanStaleRuntimeFiles(pidFile: File?, apiPortFile: File?) {
    if (pidFile != null) runCatching { pidFile.delete() }
    if (apiPortFile != null) runCatching { apiPortFile.delete() }
}

/** PROC-65：默认结束实现：Root 批量 `su -c kill`（一次授权），免 Root 用普通 kill；尽力而为。 */
internal fun defaultKillOwnMihomo(pids: List<Int>, force: Boolean, useRoot: Boolean) {
    if (pids.isEmpty()) return
    val signal = if (force) "-9" else "-TERM"
    val command = if (useRoot) {
        listOf("su", "-c", "kill $signal ${pids.joinToString(" ")}")
    } else {
        listOf("kill", signal) + pids.map { it.toString() }
    }
    runCatching {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroy()
    }
}
