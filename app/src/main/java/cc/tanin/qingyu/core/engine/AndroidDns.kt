package cc.tanin.qingyu.core.engine

import cc.tanin.qingyu.core.loon.YamlExporter

/**
 * 轻羽 v0.3.8 · Android 兼容 DNS 运行时兜底（纯 Kotlin，JVM 可单测）。
 * v0.3.9 热修：重建 YAML 时必须保留顶层 `dns:` 标题行（此前 subList(0, dnsIdx) 把它整行删掉，导致
 * `yaml: line 11: mapping values are not allowed in this context` 预检失败）；同时沿用原 dns 段缩进。
 *
 * Android 没有 `/etc/resolv.conf`，mihomo（Go 内核）一旦使用 `"system"` DNS 或 dns 段缺失/未启用，
 * 就会报 `failed to read /etc/resolv.conf: no such file or directory`，所有域名解析失败。
 * [ensureAndroidSafe] 在运行时 YAML 交给内核之前统一兜底（内置导出与自定义档案都必经）：
 * 1. 把 dns 段里所有 `"system"` 服务器（nameserver / default-nameserver / fallback /
 *    proxy-server-nameserver / direct-nameserver / nameserver-policy 的列表项或标量）替换为显式安全 DNS；
 * 2. 强制 `enable: true`（缺失则补上；`false` 改 `true`），避免内核回落到系统解析；
 * 3. 缺失或为空的 `default-nameserver` / `nameserver` / `proxy-server-nameserver` 补上显式 IP / DoH
 *    （223.5.5.5、119.29.29.29、https://dns.alidns.com/dns-query、https://doh.pub/dns-query）；
 * 4. 基础 YAML 完全没有 `dns:` 段（或流式 `dns: {...}`）时，生成完整的 Android 兼容 dns 段
 *    （含显式 fallback DoH + fallback-filter，按调用方开关决定；含默认 fake-ip-filter）。
 *    流式写法转换时逐键保留原有键（nameserver-policy、自定义 fake-ip-filter、fallback、
 *    fake-ip-range、listen 等不丢失），仅 enable/enhanced-mode/ipv6 按兜底规则重写；
 * 5. 已有块级 `dns.ipv6` 与入参 [ipv6] 不一致时同步为入参值（缺失时不新增，健康段原样返回）。
 *
 * 已经健康的 dns 段原样返回（changed = false）。
 */
object AndroidDns {

    data class Result(
        val yaml: String,
        val changed: Boolean,
        val notes: List<String> = emptyList(),
    )

    private const val SAFE_SERVER = "223.5.5.5"
    private val DEFAULT_NAMESERVERS = listOf("223.5.5.5", "119.29.29.29")
    private val DEFAULT_NAMESERVERS_WITH_DOH = listOf(
        "223.5.5.5",
        "119.29.29.29",
        "https://dns.alidns.com/dns-query",
        "https://doh.pub/dns-query",
    )
    private val FALLBACK_DOH = listOf(
        "https://1.1.1.1/dns-query",
        "https://dns.google/dns-query",
    )

    /** 清洗服务器列表：丢弃空值与 "system"；全部被丢弃时回落到显式 IP 默认列表。 */
    fun sanitizeServers(raw: List<String>): List<String> {
        val out = ArrayList<String>()
        for (s in raw) {
            val clean = YamlExporter.sanitizeDnsServer(s) ?: continue
            if (clean !in out) out.add(clean)
        }
        return out.ifEmpty { DEFAULT_NAMESERVERS }
    }

    /**
     * 对完整运行时 YAML 做 Android DNS 兜底。
     *
     * @param fallback 基础 YAML 没有 dns 段时，生成的默认块是否带境外 DoH fallback
     * @param fakeIp 基础 YAML 没有 dns 段时，生成的默认块用 fake-ip（true）还是 redir-host（false）
     * @param ipv6 基础 YAML 没有 dns 段时，生成的默认块 dns.ipv6 开关
     */
    fun ensureAndroidSafe(
        yaml: String,
        fallback: Boolean = true,
        fakeIp: Boolean = true,
        ipv6: Boolean = true,
    ): Result {
        if (yaml.isBlank()) return Result(yaml, false, emptyList())
        val normalized = yaml.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n').toMutableList()
        val dnsKeyRegex = Regex("^dns\\s*:(.*)$")
        val dnsIdx = lines.indexOfFirst { dnsKeyRegex.matches(it) }
        if (dnsIdx < 0) {
            val out = ArrayList(lines)
            while (out.isNotEmpty() && out.last().isBlank()) out.removeAt(out.size - 1)
            if (out.isNotEmpty()) out.add("")
            out.addAll(generatedBlock(fallback, fakeIp, ipv6))
            out.add("")
            return Result(
                yaml = out.joinToString("\n"),
                changed = true,
                notes = listOf("基础 YAML 缺少 dns 段，已注入 Android 兼容 DNS（显式 IP + DoH，不依赖 /etc/resolv.conf）"),
            )
        }
        val notes = ArrayList<String>()
        val headerRest = dnsKeyRegex.matchEntire(lines[dnsIdx])!!.groupValues[1].trim()
        if (headerRest.startsWith("{")) {
            // 流式 dns 可能跨多行且内嵌 nameserver-policy: {...} 等嵌套映射：
            // 按花括号深度（跳过引号内字符）找外层闭合 `}` 所在行，避免残留悬空的流式行。
            var flowEnd = dnsIdx + 1
            var depth = 0
            var closed = false
            for (j in dnsIdx until lines.size) {
                depth += braceDelta(lines[j])
                if (depth <= 0) {
                    flowEnd = j + 1
                    closed = true
                    break
                }
            }
            if (!closed) flowEnd = lines.size
            val flowText = lines.subList(dnsIdx, flowEnd).joinToString("\n")
            val preserved = parseFlowDnsEntries(extractFlowBody(flowText))
            val modeVal = preserved.firstOrNull { it.first == "enhanced-mode" }
                ?.second?.trim()?.trim('"', '\'')
                ?: Regex("""enhanced-mode\s*:\s*["']?([A-Za-z0-9_-]+)""").find(headerRest)?.groupValues?.get(1)
            // enable / enhanced-mode / ipv6 由生成块统一重写（ipv6 同步入参）；
            // 其余键逐键保留，nameserver-policy 与自定义 fake-ip-filter 不再丢失。
            val keep = preserved.filter { (key, value) ->
                key !in setOf("enable", "enhanced-mode", "ipv6") && isPreservableFlowValue(key, value)
            }
            val block = generatedBlock(
                fallback,
                modeVal?.let { it != "redir-host" } ?: fakeIp,
                ipv6,
                preserved = keep,
            )
            val out = ArrayList<String>()
            out.addAll(lines.subList(0, dnsIdx))
            out.addAll(block)
            out.addAll(lines.subList(flowEnd, lines.size))
            notes.add("dns 段为流式写法，已改写为 Android 兼容的块级 DNS 配置（显式 IP + DoH，保留原有 nameserver-policy / fake-ip-filter 等键）")
            return Result(out.joinToString("\n"), true, notes)
        }

        val end = sectionEnd(lines, dnsIdx)
        val inner = ArrayList<String>()
        for (i in dnsIdx + 1 until end) inner.add(lines[i])
        var changed = false
        // v0.3.9：沿用 dns 段原有键缩进（默认 2 空格），避免 4 空格缩进的自定义 YAML 被插成混合缩进
        val indent = detectInnerIndent(inner)

        // 1) 把 dns 段里所有 "system" 服务器替换为显式安全 DNS（列表项 / 行内列表 / 标量值）
        var systemReplaced = 0
        for (i in inner.indices) {
            val replaced = sanitizeDnsLine(inner[i])
            if (replaced.second) {
                inner[i] = replaced.first
                systemReplaced++
            }
        }
        if (systemReplaced > 0) {
            changed = true
            notes.add("dns 段里 $systemReplaced 处 system 解析器已替换为显式安全 DNS（$SAFE_SERVER）")
        }

        // 2) 强制 enable: true
        val enableRegex = Regex("^\\s+enable\\s*:(.*)$")
        val enableIdx = inner.indexOfFirst { enableRegex.matches(it) }
        if (enableIdx < 0) {
            inner.add(0, "${indent}enable: true")
            changed = true
            notes.add("dns.enable 缺失，已补 enable: true")
        } else {
            val rest = enableRegex.matchEntire(inner[enableIdx])!!.groupValues[1].trim()
            if (rest.equals("false", ignoreCase = true)) {
                val lead = inner[enableIdx].takeWhile { it == ' ' || it == '\t' }
                inner[enableIdx] = "${lead.ifEmpty { indent }}enable: true"
                changed = true
                notes.add("dns.enable=false 已改为 true（Android 没有 /etc/resolv.conf，关闭 DNS 会回落到系统解析失败）")
            }
        }

        // 2b) 已有 dns.ipv6 与入参不一致时同步为入参（缺失不新增，避免改动健康段）
        val ipv6Regex = Regex("^\\s+ipv6\\s*:(.*)$")
        val ipv6Idx = inner.indexOfFirst { ipv6Regex.matches(it) }
        if (ipv6Idx >= 0) {
            val rest = ipv6Regex.matchEntire(inner[ipv6Idx])!!.groupValues[1]
            val value = rest.substringBefore('#').trim().trim('"', '\'')
            val current = when {
                value.equals("true", ignoreCase = true) -> true
                value.equals("false", ignoreCase = true) -> false
                else -> null
            }
            if (current != null && current != ipv6) {
                val lead = inner[ipv6Idx].takeWhile { it == ' ' || it == '\t' }
                val comment = if (rest.contains('#')) " #" + rest.substringAfter('#') else ""
                inner[ipv6Idx] = "${lead.ifEmpty { indent }}ipv6: $ipv6$comment"
                changed = true
                notes.add("dns.ipv6 已按设置同步为 $ipv6")
            }
        }

        // 3) 补齐 default-nameserver / nameserver / proxy-server-nameserver
        var insertAt = (inner.indexOfFirst { enableRegex.matches(it) }.takeIf { it >= 0 } ?: -1) + 1
        fun ensureKey(key: String, block: List<String>, note: String) {
            val idx = inner.indexOfFirst { Regex("^\\s+${Regex.escape(key)}\\s*:(.*)$").matches(it) }
            if (idx >= 0 && hasUsableContent(inner, idx)) return
            if (idx >= 0) {
                // 空列表 / null：移除旧行（若是空行内写法）再插入完整块
                inner.removeAt(idx)
                if (idx < insertAt) insertAt--
            }
            inner.addAll(insertAt.coerceIn(0, inner.size), block)
            insertAt += block.size
            changed = true
            notes.add(note)
        }
        val item = "$indent  "
        ensureKey(
            "default-nameserver",
            listOf("${indent}default-nameserver:", "$item- 223.5.5.5", "$item- 119.29.29.29"),
            "已补 default-nameserver（223.5.5.5 / 119.29.29.29，用于解析 DoH 域名本身）",
        )
        ensureKey(
            "nameserver",
            listOf(
                "${indent}nameserver:",
                "$item- 223.5.5.5",
                "$item- 119.29.29.29",
                "$item- \"https://dns.alidns.com/dns-query\"",
                "$item- \"https://doh.pub/dns-query\"",
            ),
            "已补 nameserver（显式 IP + 国内 DoH，绝不使用 system）",
        )
        ensureKey(
            "proxy-server-nameserver",
            listOf("${indent}proxy-server-nameserver:", "$item- 223.5.5.5", "$item- 119.29.29.29"),
            "已补 proxy-server-nameserver（显式 IP，解析节点域名不依赖 /etc/resolv.conf）",
        )

        if (!changed) return Result(yaml, false, emptyList())
        val out = ArrayList<String>()
        out.addAll(lines.subList(0, dnsIdx))
        // v0.3.9 热修：subList(0, dnsIdx) 不含 dnsIdx 本身，必须把顶层 `dns:` 标题行原样补回，
        // 否则 `  enable: true` 会直接接在上一个顶层键后面（yaml: line 11: mapping values are not allowed）。
        out.add(lines[dnsIdx])
        out.addAll(inner)
        out.addAll(lines.subList(end, lines.size))
        return Result(out.joinToString("\n"), true, notes)
    }

    // ============================================================ 工具

    /**
     * 生成完整 dns 块。[preserved] 为流式 dns 转换时保留的原有键（键 to 流式值），
     * 已保留的键不再生成默认值，避免重复键；未保留 fake-ip-filter 时补默认清单
     * （与 YamlExporter 导出共用同一份，避免 captive portal / NTP / STUN 被 fake-ip 抓走）。
     */
    private fun generatedBlock(
        fallback: Boolean,
        fakeIp: Boolean,
        ipv6: Boolean,
        preserved: List<Pair<String, String>> = emptyList(),
    ): List<String> {
        val preservedKeys = preserved.map { it.first }.toSet()
        val out = ArrayList<String>()
        out.add("dns:")
        out.add("  enable: true")
        out.add("  enhanced-mode: ${if (fakeIp) "fake-ip" else "redir-host"}")
        out.add("  ipv6: $ipv6")
        if ("default-nameserver" !in preservedKeys) {
            out.add("  default-nameserver:")
            DEFAULT_NAMESERVERS.forEach { out.add("    - $it") }
        }
        if ("nameserver" !in preservedKeys) {
            out.add("  nameserver:")
            DEFAULT_NAMESERVERS_WITH_DOH.forEach { out.add("    - ${YamlExporter.yamlStr(it)}") }
        }
        if ("proxy-server-nameserver" !in preservedKeys) {
            out.add("  proxy-server-nameserver:")
            DEFAULT_NAMESERVERS.forEach { out.add("    - $it") }
        }
        if (fallback && "fallback" !in preservedKeys) {
            out.add("  fallback:")
            FALLBACK_DOH.forEach { out.add("    - ${YamlExporter.yamlStr(it)}") }
        }
        if (fallback && "fallback-filter" !in preservedKeys) {
            out.add("  fallback-filter:")
            out.add("    geoip: true")
            out.add("    geoip-code: CN")
        }
        if ("fake-ip-filter" !in preservedKeys) {
            out.add("  fake-ip-filter:")
            YamlExporter.DEFAULT_FAKE_IP_FILTER.forEach { out.add("    - ${YamlExporter.yamlSingle(it)}") }
        }
        // 保留键原样落块（值保持流式写法，system 解析器仍清洗为显式安全 DNS）
        for ((key, value) in preserved) {
            out.add(sanitizeDnsLine("  $key: $value").first)
        }
        return out
    }

    /** 一行里引号外花括号的净增减（`{` 为 +1，`}` 为 -1）。 */
    private fun braceDelta(line: String): Int {
        var delta = 0
        var quote: Char? = null
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') i++
                else if (ch == quote) quote = null
            } else if (ch == '"' || ch == '\'') {
                quote = ch
            } else if (ch == '#') {
                break
            } else if (ch == '{') {
                delta++
            } else if (ch == '}') {
                delta--
            }
            i++
        }
        return delta
    }

    /** 取流式映射外层 `{...}` 内部文本（按深度匹配闭合，嵌套映射的 `}` 不误截）。 */
    private fun extractFlowBody(flowText: String): String {
        val start = flowText.indexOf('{')
        if (start < 0) return ""
        var depth = 0
        var quote: Char? = null
        var i = start
        while (i < flowText.length) {
            val ch = flowText[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') i++
                else if (ch == quote) quote = null
            } else if (ch == '"' || ch == '\'') {
                quote = ch
            } else if (ch == '{') {
                depth++
            } else if (ch == '}') {
                depth--
                if (depth == 0) return flowText.substring(start + 1, i)
            }
            i++
        }
        return flowText.substring(start + 1)
    }

    /**
     * 解析流式 dns 映射体（外层 `{` 之后的内容）为顶层键值对：
     * 按深度 0 的逗号切分（跳过引号与嵌套 `[]`/`{}` 内的逗号，如 nameserver-policy），
     * 同名键只保留首次出现，值里的换行折叠为空格以便落成单行块级写法。
     */
    private fun parseFlowDnsEntries(flowBody: String): List<Pair<String, String>> {
        val entries = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        for (part in splitTopLevel(flowBody, ',')) {
            val entry = part.trim()
            if (entry.isEmpty()) continue
            val colon = indexOfTopLevel(entry, ':')
            if (colon <= 0) continue
            val key = entry.substring(0, colon).trim().trim('"', '\'')
            if (key.isEmpty() || !seen.add(key)) continue
            val value = collapseFlowWhitespace(entry.substring(colon + 1)).trim()
            entries.add(key to value)
        }
        return entries
    }

    /** 流式值是否值得保留：空值 / null 不保留；服务器类键只剩 system 时不保留（改用默认块）。 */
    private fun isPreservableFlowValue(key: String, value: String): Boolean {
        val v = value.trim()
        if (v.isEmpty() || v == "[]" || v == "{}" || v.equals("null", ignoreCase = true) || v == "~") return false
        if (key in setOf("default-nameserver", "nameserver", "proxy-server-nameserver", "fallback", "direct-nameserver")) {
            val items = if (v.startsWith("[") && v.endsWith("]")) {
                splitTopLevel(v.substring(1, v.length - 1), ',').map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                listOf(v)
            }
            if (items.isEmpty()) return false
            if (items.all { YamlExporter.isSystemDnsServer(it) }) return false
        }
        return true
    }

    /** 按深度 0（引号与 `[]`/`{}` 之外）的分隔符切分流式文本。 */
    private fun splitTopLevel(text: String, delimiter: Char): List<String> {
        val parts = ArrayList<String>()
        var depth = 0
        var quote: Char? = null
        var start = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') i++
                else if (ch == quote) quote = null
            } else if (ch == '"' || ch == '\'') {
                quote = ch
            } else if (ch == '[' || ch == '{') {
                depth++
            } else if (ch == ']' || ch == '}') {
                if (depth > 0) depth--
            } else if (ch == delimiter && depth == 0) {
                parts.add(text.substring(start, i))
                start = i + 1
            }
            i++
        }
        parts.add(text.substring(start))
        return parts
    }

    /** 找深度 0（引号与 `[]`/`{}` 之外）首次出现的字符位置；没有返回 -1。 */
    private fun indexOfTopLevel(text: String, target: Char): Int {
        var depth = 0
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') i++
                else if (ch == quote) quote = null
            } else if (ch == '"' || ch == '\'') {
                quote = ch
            } else if (ch == '[' || ch == '{') {
                depth++
            } else if (ch == ']' || ch == '}') {
                if (depth > 0) depth--
            } else if (ch == target && depth == 0) {
                return i
            }
            i++
        }
        return -1
    }

    /** 把流式值里引号外的换行与连续空白折叠为单个空格，引号内原样保留。 */
    private fun collapseFlowWhitespace(value: String): String {
        val sb = StringBuilder()
        var quote: Char? = null
        var pendingSpace = false
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (quote != null) {
                sb.append(ch)
                if (quote == '"' && ch == '\\' && i + 1 < value.length) {
                    sb.append(value[i + 1])
                    i++
                } else if (ch == quote) {
                    quote = null
                }
            } else if (ch == '"' || ch == '\'') {
                if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                pendingSpace = false
                quote = ch
                sb.append(ch)
            } else if (ch.isWhitespace()) {
                pendingSpace = true
            } else {
                if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                pendingSpace = false
                sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    /** v0.3.9：探测 dns 段内键层级的最小缩进（默认 2 空格）；忽略空行、注释与列表项。 */
    private fun detectInnerIndent(inner: List<String>): String {
        var min = Int.MAX_VALUE
        for (line in inner) {
            if (line.isBlank()) continue
            val trimmedStart = line.trimStart()
            if (trimmedStart.startsWith("#") || trimmedStart.startsWith("-")) continue
            val lead = line.length - trimmedStart.length
            if (lead > 0 && lead < min) min = lead
        }
        return if (min == Int.MAX_VALUE) "  " else " ".repeat(min)
    }

    /** 顶层 `dns:` 段结束行：下一个 0 缩进、非注释、非文档分隔符的行。 */
    private fun sectionEnd(lines: List<String>, keyIdx: Int): Int {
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
            if (line.trim() == "---" || line.trim() == "...") break
            break
        }
        return i
    }

    /** 单独 token 的 system（前后是空白 / 冒号 / 括号 / 逗号 / 行尾）才替换，避免误伤域名与注释。 */
    private val SYSTEM_TOKEN = Regex("""(?i)(?<=[\s:\[,{])["']?system["']?(?=\s*(?:[,\]}])|\s*\z)""")

    /** 把一行里的 system 解析器替换为显式安全 DNS；返回（新行, 是否发生变化）。注释部分不参与替换。 */
    private fun sanitizeDnsLine(line: String): Pair<String, Boolean> {
        val commentIdx = findCommentStart(line)
        val code = if (commentIdx >= 0) line.substring(0, commentIdx) else line
        if (!code.contains("system", ignoreCase = true)) return line to false
        val replaced = SYSTEM_TOKEN.replace(code) { SAFE_SERVER }
        if (replaced == code) return line to false
        val next = if (commentIdx >= 0) replaced + line.substring(commentIdx) else replaced
        return next to true
    }

    /** 找引号外、位于行首或空白之后的 `#` 注释起点；没有返回 -1。 */
    private fun findCommentStart(line: String): Int {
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
                return i
            }
            i++
        }
        return -1
    }

    /** 该键后面是否已有实际内容（非空标量 / 非 `[]`、`{}`、null / 有块级列表项）。 */
    private fun hasUsableContent(lines: List<String>, idx: Int): Boolean {
        val rest = lines[idx].substringAfter(':', "").trim()
        val commentIdx = findCommentStart(rest)
        val code = (if (commentIdx >= 0) rest.substring(0, commentIdx) else rest).trim()
        if (code.isNotEmpty()) {
            if (code == "[]" || code == "{}" || code.equals("null", ignoreCase = true) || code == "~") return false
            if (code.startsWith("[") && code.endsWith("]") && code.substring(1, code.length - 1).isBlank()) return false
            return true
        }
        var j = idx + 1
        while (j < lines.size) {
            val t = lines[j].trim()
            if (t.isEmpty() || t.startsWith("#")) {
                j++
                continue
            }
            return t == "-" || t.startsWith("- ")
        }
        return false
    }
}
