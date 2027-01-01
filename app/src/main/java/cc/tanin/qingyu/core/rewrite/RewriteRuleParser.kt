package cc.tanin.qingyu.core.rewrite

import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import java.util.Locale
import java.util.regex.PatternSyntaxException

/**
 * 轻羽 · Rewrite 规则解析器（RW-154）
 *
 * 把 Surge / Loon / Quantumult X 三家的 Rewrite 段解析成
 * [CompiledRewriteRule] 供 [RewriteEngine] 执行（仅明文 HTTP 请求侧）：
 *
 * - **Surge** `[URL Rewrite]`：`正则 替换 [302|307|header|reject…]`，
 *   类型缺省为透明改写 `header`，reject 家族替换占位符为 `_`；
 *   `[Header Rewrite]`：`http-request 正则 header-add|header-del|
 *   header-replace 头名 [值]`。
 * - **Loon** `[Rewrite]`：`正则 reject-200`、`正则 替换 302`、
 *   `正则 request-header 头名 值`（含 `-add` / `-del` / `-replace`
 *   后缀与 `头名: 值` 形态）等混排一行一条。
 * - **QX** `[rewrite_local]`：`正则 url <动作> …`，含
 *   `url request-header <正则> request-header <模板>` 的正则式改头。
 *
 * 损失报告复用 CONV-153 的 [LossReport] 机制：**已支持的规则不再
 * 报跳过**；本层不支持的动作（响应头 / 请求体 / 响应体改写、脚本、
 * mock / echo 本地响应等）逐条记 UNSUPPORTED，正则编译失败或语法
 * 不完整的行记 DROPPED，绝不静默丢弃、也不整表失败。
 *
 * 约定：URL 正则为行首第一个空白分隔的 token（社区规则惯例，
 * 正则内空格写 `\s`）；`#` / `;` / `//` 开头为注释行；
 * `{{{参数}}}` 占位无默认值来源时整条记 DROPPED，不猜。
 * 样例一律使用 example.com 占位，不含真实订阅地址。
 */
object RewriteRuleParser {

    /** 解析结果：可执行规则 + 损失报告（支持的规则不产生损失条目）。 */
    data class ParseResult(
        val rules: List<CompiledRewriteRule> = emptyList(),
        val lossReport: LossReport = LossReport.EMPTY,
    )

    /**
     * 按段名自动识别来源后解析：`[rewrite_local]` 为 QX，
     * `[URL Rewrite]` / `[Header Rewrite]` 为 Surge，`[Rewrite]` 为 Loon。
     * 无可识别段名时不猜格式，整段记一条 UNSUPPORTED。
     */
    fun parse(text: String): ParseResult {
        val sections = sectionNames(text)
        val source = when {
            "rewrite local" in sections -> RewriteSource.QUANTUMULT_X
            "url rewrite" in sections || "header rewrite" in sections ->
                RewriteSource.SURGE
            "rewrite" in sections -> RewriteSource.LOON
            else -> null
        }
        if (source == null) {
            return ParseResult(
                lossReport = LossReport.of(
                    LossItem(
                        LossSeverity.UNSUPPORTED, "rewrite.unknown-source",
                        "Rewrite 段",
                        "未找到 [URL Rewrite] / [Header Rewrite] / [Rewrite] / " +
                            "[rewrite_local] 段名，无法识别规则来源，已跳过",
                    ),
                ),
            )
        }
        return parse(text, source)
    }

    /**
     * 按指定来源解析。文本含段头时只取该来源的 Rewrite 段，
     * 其余段忽略（由各自的导入器处理）；无段头时整段按该来源的
     * Rewrite 行解析（Surge 按 `[URL Rewrite]` 行）。
     */
    fun parse(text: String, source: RewriteSource): ParseResult {
        val relevant = relevantSections(source)
        val hasSections = sectionNames(text).isNotEmpty()
        val rules = mutableListOf<CompiledRewriteRule>()
        val losses = mutableListOf<LossItem>()
        var currentSection = if (hasSections) "" else defaultSection(source)

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            val section = SECTION_LINE.find(line)
            if (section != null) {
                currentSection = canonicalSection(section.groupValues[1])
                continue
            }
            if (currentSection !in relevant) continue
            parseLine(line, currentSection, source, rules, losses)
        }
        return ParseResult(rules = rules, lossReport = LossReport(losses))
    }

    // ------------------------------------------------------------ 行分发

    private fun parseLine(
        rawLine: String,
        section: String,
        source: RewriteSource,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        var line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") ||
            line.startsWith("//")
        ) {
            return
        }
        // Surge 模块的 %APPEND% 追加标记：合并语义由导入层处理，这里只去掉标记。
        if (line.startsWith("%APPEND%")) line = line.removePrefix("%APPEND%").trim()
        if (line.isEmpty()) return
        if ("{{{" in line) {
            losses += LossItem(
                LossSeverity.DROPPED, "rewrite.argument-unresolved",
                line.take(80),
                "规则含参数占位 {{{…}}} 且无默认值来源，已跳过该条规则",
            )
            return
        }
        when (source) {
            RewriteSource.SURGE -> if (section == "header rewrite") {
                parseSurgeHeaderLine(line, rules, losses)
            } else {
                parseSurgeUrlLine(line, rules, losses)
            }
            RewriteSource.LOON -> parseLoonLine(line, rules, losses)
            RewriteSource.QUANTUMULT_X -> parseQxLine(line, rules, losses)
            RewriteSource.MANUAL -> Unit
        }
    }

    // ------------------------------------------------------------ Surge

    /** `[URL Rewrite]`：`正则 替换 [类型]`，类型缺省 header（透明改写）。 */
    private fun parseSurgeUrlLine(
        line: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val tokens = line.split(WHITESPACE)
        val pattern = tokens[0]
        when {
            tokens.size == 2 && rejectKind(tokens[1]) != null ->
                addRule(line, RewriteSource.SURGE, pattern,
                    RewriteAction.Reject(rejectKind(tokens[1])!!), rules, losses)
            tokens.size == 2 ->
                addTransparent(line, RewriteSource.SURGE, pattern, tokens[1], rules, losses)
            tokens.size == 3 -> {
                val type = tokens[2].lowercase(Locale.US)
                val kind = rejectKind(type)
                when {
                    kind != null -> addRule(line, RewriteSource.SURGE, pattern,
                        RewriteAction.Reject(kind), rules, losses)
                    type == "302" || type == "307" ->
                        addRedirect(line, RewriteSource.SURGE, pattern,
                            type.toInt(), tokens[1], rules, losses)
                    type == "header" ->
                        addTransparent(line, RewriteSource.SURGE, pattern,
                            tokens[1], rules, losses)
                    else -> invalid(line, "Surge URL Rewrite 类型不认识：${tokens[2]}", losses)
                }
            }
            else -> invalid(line, "Surge URL Rewrite 应为「正则 替换 [类型]」三段式", losses)
        }
    }

    /** `[Header Rewrite]`：`http-request 正则 header-add|header-del|header-replace 头名 [值]`。 */
    private fun parseSurgeHeaderLine(
        line: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val parts = line.split(WHITESPACE, limit = 5)
        if (parts.size < 4) {
            invalid(line, "Surge Header Rewrite 应为「http-request 正则 操作 头名 [值]」", losses)
            return
        }
        val scope = parts[0].lowercase(Locale.US)
        if (scope == "http-response") {
            unsupported(line, "响应头改写不在明文 HTTP 请求层范围", losses)
            return
        }
        if (scope != "http-request") {
            invalid(line, "Surge Header Rewrite 作用域不认识：${parts[0]}", losses)
            return
        }
        val op = when (parts[2].lowercase(Locale.US)) {
            "header-add" -> HeaderOp.ADD
            "header-del", "header-delete" -> HeaderOp.DELETE
            "header-replace", "header-set" -> HeaderOp.SET
            else -> null
        }
        if (op == null) {
            unsupported(line, "Surge Header Rewrite 操作不支持：${parts[2]}", losses)
            return
        }
        addHeaderOp(line, RewriteSource.SURGE, parts[1], op, parts[3],
            parts.getOrNull(4).orEmpty(), rules, losses)
    }

    // ------------------------------------------------------------ Loon

    /** `[Rewrite]` 混排：reject / 重定向 / 透明改写 / request-header 改头。 */
    private fun parseLoonLine(
        line: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val (pattern, rest) = splitFirstToken(line)
        if (rest.isEmpty()) {
            invalid(line, "Loon Rewrite 缺少动作", losses)
            return
        }
        val (head, tail) = splitFirstToken(rest)
        val headLower = head.lowercase(Locale.US)
        val kind = rejectKind(headLower)
        when {
            kind != null && tail.isEmpty() ->
                addRule(line, RewriteSource.LOON, pattern,
                    RewriteAction.Reject(kind), rules, losses)
            headLower == "302" || headLower == "307" ->
                addRedirect(line, RewriteSource.LOON, pattern,
                    headLower.toInt(), tail, rules, losses)
            headLower == "header" ->
                addTransparent(line, RewriteSource.LOON, pattern, tail, rules, losses)
            headLower.startsWith("request-header") ->
                parseLoonHeader(line, pattern, headLower, tail, rules, losses)
            headLower.startsWith("response-") || headLower == "request-body" ||
                headLower.startsWith("mock-") || headLower.startsWith("script") ->
                unsupported(line, "Loon 动作 $head 不在明文 HTTP 请求层范围", losses)
            else -> {
                // 「正则 替换 302|307|header」与单模板透明改写。
                val tokens = rest.split(WHITESPACE)
                val last = tokens.last().lowercase(Locale.US)
                when {
                    tokens.size == 2 && (last == "302" || last == "307") ->
                        addRedirect(line, RewriteSource.LOON, pattern,
                            last.toInt(), tokens[0], rules, losses)
                    tokens.size == 2 && last == "header" ->
                        addTransparent(line, RewriteSource.LOON, pattern,
                            tokens[0], rules, losses)
                    tokens.size == 1 ->
                        addTransparent(line, RewriteSource.LOON, pattern,
                            tokens[0], rules, losses)
                    else -> unsupported(line, "Loon Rewrite 动作不认识：$rest", losses)
                }
            }
        }
    }

    private fun parseLoonHeader(
        line: String,
        pattern: String,
        action: String,
        tail: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        var op = when (action) {
            "request-header" -> HeaderOp.SET
            "request-header-add" -> HeaderOp.ADD
            "request-header-del", "request-header-delete" -> HeaderOp.DELETE
            "request-header-replace", "request-header-set" -> HeaderOp.SET
            else -> null
        }
        if (op == null) {
            unsupported(line, "Loon 请求头动作不支持：$action", losses)
            return
        }
        var rest = tail
        // 「request-header del 头名」的操作词形态。
        val (maybeOp, afterOp) = splitFirstToken(rest)
        when (maybeOp.lowercase(Locale.US)) {
            "del", "delete" -> { op = HeaderOp.DELETE; rest = afterOp }
            "add" -> { op = HeaderOp.ADD; rest = afterOp }
            "replace", "set" -> { op = HeaderOp.SET; rest = afterOp }
        }
        val (name, value) = parseHeaderNameValue(rest)
        addHeaderOp(line, RewriteSource.LOON, pattern, op, name, value, rules, losses)
    }

    // ------------------------------------------------------------ QX

    /** `[rewrite_local]`：`正则 url <动作> …`。 */
    private fun parseQxLine(
        line: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val (pattern, rest) = splitFirstToken(line)
        val (urlKeyword, actionPart) = splitFirstToken(rest)
        if (!urlKeyword.equals("url", ignoreCase = true) || actionPart.isEmpty()) {
            invalid(line, "QX Rewrite 应为「正则 url <动作> …」", losses)
            return
        }
        val (head, tail) = splitFirstToken(actionPart)
        val headLower = head.lowercase(Locale.US)
        val kind = rejectKind(headLower)
        when {
            kind != null && tail.isEmpty() ->
                addRule(line, RewriteSource.QUANTUMULT_X, pattern,
                    RewriteAction.Reject(kind), rules, losses)
            headLower == "302" || headLower == "307" ->
                addRedirect(line, RewriteSource.QUANTUMULT_X, pattern,
                    headLower.toInt(), tail, rules, losses)
            headLower == "header" ->
                addTransparent(line, RewriteSource.QUANTUMULT_X, pattern,
                    tail, rules, losses)
            headLower == "request-header" ->
                parseQxHeader(line, pattern, tail, rules, losses)
            headLower.startsWith("response-") || headLower == "request-body" ||
                headLower == "echo-response" || headLower.startsWith("script") ->
                unsupported(line, "QX 动作 $head 不在明文 HTTP 请求层范围", losses)
            else -> unsupported(line, "QX Rewrite 动作不认识：$head", losses)
        }
    }

    private fun parseQxHeader(
        line: String,
        pattern: String,
        tail: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val separator = " request-header "
        val sepIndex = tail.indexOf(separator)
        if (sepIndex > 0) {
            // 正则式改头：request-header <正则> request-header <模板>。
            val headerPattern = tail.substring(0, sepIndex).trim()
            val template = tail.substring(sepIndex + separator.length).trim()
                .replace("\\r", "\r").replace("\\n", "\n")
            val compiled = compileRegex(line, headerPattern, losses) ?: return
            addRule(line, RewriteSource.QUANTUMULT_X, pattern,
                RewriteAction.RequestHeaderRegex(compiled, template), rules, losses)
            return
        }
        // 简单键值形态兜底：request-header 头名 值。
        val (name, value) = parseHeaderNameValue(tail)
        addHeaderOp(line, RewriteSource.QUANTUMULT_X, pattern,
            HeaderOp.SET, name, value, rules, losses)
    }

    // ------------------------------------------------------------ 共用

    /** 头名 / 值拆分，兼容「头名 值…」「头名: 值…」「头名:值」三种形态。 */
    private fun parseHeaderNameValue(rest: String): Pair<String, String> {
        val trimmed = rest.trim()
        if (trimmed.isEmpty()) return "" to ""
        val (first, tail) = splitFirstToken(trimmed)
        return when {
            first.endsWith(":") -> first.dropLast(1) to tail
            ':' in first -> first.substringBefore(':') to
                listOf(first.substringAfter(':'), tail).filter { it.isNotEmpty() }
                    .joinToString(" ")
            else -> first to tail
        }
    }

    private fun addRedirect(
        line: String,
        source: RewriteSource,
        pattern: String,
        status: Int,
        template: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val target = template.trim()
        if (!isValidTarget(target, allowRelative = true)) {
            invalid(line, "重定向目标不合法（须为 http/https/ws/wss 地址或捕获组模板）：$target", losses)
            return
        }
        addRule(line, source, pattern, RewriteAction.Redirect(status, target), rules, losses)
    }

    private fun addTransparent(
        line: String,
        source: RewriteSource,
        pattern: String,
        template: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val target = template.trim()
        if (!isValidTarget(target, allowRelative = false)) {
            invalid(line, "透明改写目标不合法（只允许 http/https/ws/wss 地址或捕获组模板）：$target", losses)
            return
        }
        addRule(line, source, pattern, RewriteAction.TransparentRewrite(target), rules, losses)
    }

    private fun addHeaderOp(
        line: String,
        source: RewriteSource,
        pattern: String,
        op: HeaderOp,
        name: String,
        value: String,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val headerName = name.trim()
        if (!RewriteEngine.HEADER_NAME.matches(headerName)) {
            invalid(line, "请求头名不合法：$headerName", losses)
            return
        }
        val headerValue = value.trim()
        if (op != HeaderOp.DELETE && headerValue.isEmpty()) {
            invalid(line, "请求头 $headerName 缺少值", losses)
            return
        }
        addRule(line, source, pattern,
            RewriteAction.RequestHeader(op, headerName, headerValue), rules, losses)
    }

    private fun addRule(
        line: String,
        source: RewriteSource,
        pattern: String,
        action: RewriteAction,
        rules: MutableList<CompiledRewriteRule>,
        losses: MutableList<LossItem>,
    ) {
        val compiled = compileRegex(line, pattern, losses) ?: return
        rules += CompiledRewriteRule(
            source = source,
            rawLine = line,
            urlPattern = compiled,
            action = action,
        )
    }

    private fun compileRegex(
        line: String,
        pattern: String,
        losses: MutableList<LossItem>,
    ): Regex? = try {
        Regex(pattern)
    } catch (e: PatternSyntaxException) {
        losses += LossItem(
            LossSeverity.DROPPED, "rewrite.invalid-regex",
            line.take(80),
            "正则编译失败，已跳过该条规则：${e.description}",
        )
        null
    }

    private fun invalid(line: String, reason: String, losses: MutableList<LossItem>) {
        losses += LossItem(LossSeverity.DROPPED, "rewrite.invalid", line.take(80), reason)
    }

    private fun unsupported(line: String, reason: String, losses: MutableList<LossItem>) {
        losses += LossItem(
            LossSeverity.UNSUPPORTED, "rewrite.unsupported", line.take(80), reason,
        )
    }

    private fun rejectKind(token: String): RejectKind? =
        when (token.lowercase(Locale.US)) {
            "reject" -> RejectKind.NOT_FOUND
            "reject-200" -> RejectKind.OK_EMPTY
            "reject-tinygif", "reject-img" -> RejectKind.TINY_GIF
            "reject-dict" -> RejectKind.DICT
            "reject-array" -> RejectKind.ARRAY
            else -> null
        }

    /**
     * 目标模板校验：http/https/ws/wss 绝对地址、以捕获组引用开头的
     * 模板，或（仅重定向）站内相对路径。挡住 `file:` 等危险 scheme。
     */
    private fun isValidTarget(template: String, allowRelative: Boolean): Boolean {
        if (template.isEmpty() || template.any { it.isWhitespace() }) return false
        val lower = template.lowercase(Locale.US)
        return lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("ws://") || lower.startsWith("wss://") ||
            template.startsWith("$") ||
            (allowRelative && template.startsWith("/"))
    }

    private fun splitFirstToken(text: String): Pair<String, String> {
        val trimmed = text.trim()
        val index = trimmed.indexOfFirst { it.isWhitespace() }
        return if (index < 0) {
            trimmed to ""
        } else {
            trimmed.substring(0, index) to trimmed.substring(index).trim()
        }
    }

    private fun relevantSections(source: RewriteSource): Set<String> = when (source) {
        RewriteSource.SURGE -> setOf("url rewrite", "header rewrite")
        RewriteSource.LOON -> setOf("rewrite")
        RewriteSource.QUANTUMULT_X -> setOf("rewrite local")
        RewriteSource.MANUAL -> emptySet()
    }

    private fun defaultSection(source: RewriteSource): String = when (source) {
        RewriteSource.SURGE -> "url rewrite"
        RewriteSource.LOON -> "rewrite"
        RewriteSource.QUANTUMULT_X -> "rewrite local"
        RewriteSource.MANUAL -> ""
    }

    private fun sectionNames(text: String): Set<String> =
        text.lineSequence().mapNotNull { line ->
            SECTION_LINE.find(line.trim())?.groupValues?.get(1)
        }.map { canonicalSection(it) }.toSet()

    /** 段名归一：小写、下划线转空格、空白折叠（`rewrite_local` -> `rewrite local`）。 */
    private fun canonicalSection(title: String): String =
        title.trim().lowercase(Locale.US).replace('_', ' ')
            .split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")

    private val SECTION_LINE = Regex("""^\[(.+)]$""")
    private val WHITESPACE = Regex("""\s+""")
}
