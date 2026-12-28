package cc.tanin.qingyu.core.engine

import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.parser.UniversalResourceParser
import java.util.Locale

/**
 * 轻羽 v0.3.4 · Loon 式「配置壳（Config Shell）+ 订阅池（Subscription Pool）」自动合体（纯 Kotlin，JVM 可单测）。
 *
 * 对齐 Loon 的用法：`iKeLee.lcf` 这类分流模板只有 2 个本地节点 + `proxy-providers:`（Remote Proxy / Remote Filter），
 * 真正上网要用的节点来自用户在「节点」页添加的订阅（如 `Kitty` 的 30 个真实节点）。
 * 以前内核只加载模板 → 内核里根本没有订阅节点，测速 0 命中、防呆误拦；
 * 现在 [merge] 在保留模板全部 `proxy-groups:` 与 `rules:` 的前提下：
 * 1. 把订阅池里的**真实节点**（自动剔除机场提示信息假节点）合并进 `proxies:`（同名不重复）；
 * 2. 把当前订阅的 URL 作为一个真实 `proxy-providers:` 条目挂进模板（mihomo 启动后可在线刷新节点）；
 * 3. 把这个 provider 名字追加到模板里所有带 `use:` 的筛选策略组（如「香港节点」「日本节点」），让订阅节点真正参与分流。
 */
object SubscriptionMerger {

    /** 写入 `proxy-providers:` 的合成 provider 名称前缀。 */
    const val PROVIDER_PREFIX = "qingyu-sub-"

    data class Result(
        val yaml: String,
        val merged: Boolean,
        val subName: String = "",
        val mergedNodeNames: List<String> = emptyList(),
        val skippedFakeCount: Int = 0,
        val providerKey: String = "",
        val providerAttached: Boolean = false,
        val groupsUpdated: Int = 0,
        val logLine: String = "",
        /** 本次新挂上订阅源的筛选策略组名（与 [groupsUpdated] 对应，日志明细用）。 */
        val attachedGroupNames: List<String> = emptyList(),
        /** 识别为筛选组但仍未挂上订阅源的组名（正常应为空，日志告警用）。 */
        val unattachedGroupNames: List<String> = emptyList(),
    )

    /** 订阅池快照：当前订阅名 / URL / 过滤假节点后的真实节点。 */
    data class Pool(
        val subName: String,
        val subUrl: String,
        val nodes: List<NodeItem>,
        val fakeSkipped: Int,
    )

    /**
     * 是否为会被自动合体的「配置壳」：
     * - 带 `proxy-providers:` 的分流模板（如 `iKeLee.lcf`：2 个本地节点 + 3 个 provider）；或
     * - 只有 1–2 个本地节点的自定义 YAML（大概率是漏导入节点的模板）。
     * 0 节点的空配置不算壳（启动前防呆会如实拦截）。
     */
    fun isShellConfig(audit: ConfigAudit): Boolean =
        audit.providerCount > 0 || audit.proxyCount in 1..2

    /** 从应用状态取订阅池：优先当前活跃订阅的真实节点（自动剔除机场提示假节点、按名字去重）。 */
    fun poolOf(state: AppState): Pool {
        val activeSub = state.subs.firstOrNull { it.active } ?: state.subs.firstOrNull()
        val subNodes = state.nodes.filter { it.source == "sub" && !it.builtin }
        var picked = if (activeSub != null) subNodes.filter { it.subId == activeSub.id } else subNodes
        if (picked.isEmpty()) picked = subNodes
        var fake = 0
        val real = ArrayList<NodeItem>()
        val seen = HashSet<String>()
        for (n in picked) {
            val name = n.name.trim()
            if (UniversalResourceParser.isFakeInfoNodeName(name)) {
                fake++
                continue
            }
            if (name.isEmpty()) continue
            if (!seen.add(name)) continue
            real.add(n)
        }
        return Pool(
            subName = activeSub?.name?.trim()?.ifBlank { null } ?: "订阅",
            subUrl = activeSub?.url?.trim().orEmpty(),
            nodes = real,
            fakeSkipped = fake,
        )
    }

    /** 对当前应用状态执行合体（供 [MihomoEngine] / ViewModel 共用）。 */
    fun mergeForState(shellYaml: String, state: AppState, profileName: String): Result {
        val pool = poolOf(state)
        return merge(shellYaml, profileName, pool.subName, pool.subUrl, pool.nodes, pool.fakeSkipped)
    }

    /**
     * 把订阅池合体进配置壳。
     *
     * @param shellYaml 配置壳原文（Clash / mihomo YAML）
     * @param profileName 配置档案名（日志用，如 `Loon_Auto_Select_Config_By_iKeLee.lcf`）
     * @param subName 订阅名（如 `Kitty`）
     * @param subUrl 订阅链接（非空时挂载为 `proxy-providers` 条目并接入 `use:` 筛选组）
     * @param subNodes 订阅池节点（会再做一遍假节点 / 重名过滤）
     */
    fun merge(
        shellYaml: String,
        profileName: String,
        subName: String,
        subUrl: String,
        subNodes: List<NodeItem>,
        preFakeSkipped: Int = 0,
    ): Result {
        val text = shellYaml.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')
        val audit = RuntimeGuardrails.auditConfig(text)
        var fakeSkipped = preFakeSkipped
        if (!isShellConfig(audit) || text.isBlank()) return Result(text, false, skippedFakeCount = fakeSkipped)

        val subLabel = subName.trim().ifBlank { "订阅" }
        val name = profileName.trim().ifBlank { "自定义配置" }
        val existingNames = audit.proxyNames.toSet()
        val addable = ArrayList<NodeItem>()
        val used = HashSet<String>()
        for (n in subNodes) {
            val nodeName = n.name.trim()
            if (UniversalResourceParser.isFakeInfoNodeName(nodeName)) {
                fakeSkipped++
                continue
            }
            if (nodeName.isEmpty()) continue
            if (nodeName in existingNames) continue
            if (!used.add(nodeName)) continue
            addable.add(n)
        }
        val url = subUrl.trim()
        if (addable.isEmpty() && url.isEmpty()) {
            return Result(text, false, subName = subLabel, skippedFakeCount = fakeSkipped)
        }

        var lines = text.split('\n').toMutableList()

        // 1) 订阅池真实节点 → 追加到顶层 proxies:（保留模板原有 proxies）
        var proxiesMerged = false
        if (addable.isNotEmpty()) {
            val entryLines = ArrayList<String>()
            for (n in addable) entryLines.addAll(YamlExporter.proxyEntryLines(n))
            val next = appendToTopLevelBlock(lines, "proxies", entryLines)
            if (next != null) {
                lines = next.toMutableList()
                proxiesMerged = true
            }
        }

        // 2) 订阅链接 → 追加一个真实的 proxy-providers 条目（并接入带 use: 的筛选策略组）
        var providerKey = ""
        var providerAttached = false
        var groupsUpdated = 0
        var reattached = false
        var attachedGroupNames: List<String> = emptyList()
        var unattachedGroupNames: List<String> = emptyList()
        if (url.isNotEmpty()) {
            val baseKey = PROVIDER_PREFIX + slug(subName)
            val escapedUrl = YamlExporter.yamlStr(url)
            val urlLine = "    url: $escapedUrl"
            val alreadyIdx = lines.indexOfFirst { it.trim() == urlLine.trim() }
            if (alreadyIdx >= 0) {
                // v0.3.8 幂等修复：同一个订阅链接已在 proxy-providers 里 → 不重复挂载 provider 条目，
                // 但仍要把该 provider 补挂到缺失它的 use: 筛选策略组（旧版直接跳过 attach，导致筛选组永远是空 / 只显示 provider 占位）。
                providerKey = existingProviderKey(lines, alreadyIdx) ?: baseKey
                val attached = attachProviderToUseGroups(lines, providerKey)
                lines = attached.lines.toMutableList()
                groupsUpdated = attached.updated
                attachedGroupNames = attached.attachedGroupNames
                unattachedGroupNames = attached.unattachedGroupNames
                providerAttached = groupsUpdated > 0
                reattached = groupsUpdated > 0
            } else {
                providerKey = uniqueProviderKey(text, baseKey)
                val block = ArrayList<String>()
                block.add("  $providerKey:")
                block.add("    type: http")
                block.add(urlLine)
                block.add("    path: ./providers/$providerKey.yaml")
                block.add("    interval: 86400")
                block.add("    header:")
                block.add("      User-Agent:")
                block.add("        - \"clash-verge/v1.7.7\"")
                val next = appendToTopLevelBlock(lines, "proxy-providers", block)
                if (next != null) {
                    lines = next.toMutableList()
                    providerAttached = true
                    val attached = attachProviderToUseGroups(lines, providerKey)
                    lines = attached.lines.toMutableList()
                    groupsUpdated = attached.updated
                    attachedGroupNames = attached.attachedGroupNames
                    unattachedGroupNames = attached.unattachedGroupNames
                }
            }
        }

        val mergedNames = if (proxiesMerged) addable.map { it.name.trim() } else emptyList()
        val newYaml = lines.joinToString("\n")
        val logLine = buildString {
            if (mergedNames.isNotEmpty()) {
                append("已将订阅「$subLabel」真实节点（${mergedNames.size} 个）并入配置档案「$name」运行")
                if (providerAttached) {
                    append("；订阅源 $providerKey 已挂载")
                    if (groupsUpdated > 0) append("到 $groupsUpdated 个筛选策略组")
                }
            } else if (reattached) {
                append("已将订阅源 $providerKey 补挂到配置档案「$name」的 $groupsUpdated 个筛选策略组")
            } else if (providerAttached) {
                append("已将订阅「$subLabel」订阅源并入配置档案「$name」（mihomo 启动时在线拉取真实节点）")
            }
            // MERGE-16：日志带挂载组名明细，真机一眼核对 9 个地区/全球组是否全挂上；漏挂组名单独点名。
            if (attachedGroupNames.isNotEmpty()) {
                append("（${attachedGroupNames.joinToString("、")}）")
            }
            if (unattachedGroupNames.isNotEmpty()) {
                if (isNotEmpty()) append("；")
                append("未挂载筛选组：${unattachedGroupNames.joinToString("、")}")
            }
        }
        return Result(
            yaml = newYaml,
            merged = mergedNames.isNotEmpty() || providerAttached,
            subName = subLabel,
            mergedNodeNames = mergedNames,
            skippedFakeCount = fakeSkipped,
            providerKey = providerKey,
            providerAttached = providerAttached,
            groupsUpdated = groupsUpdated,
            logLine = logLine,
            attachedGroupNames = attachedGroupNames,
            unattachedGroupNames = unattachedGroupNames,
        )
    }

    // ============================================================ YAML 小工具

    private fun slug(raw: String): String {
        val s = raw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9_-]+"), "-").trim('-')
        return s.ifBlank { "pool" }.take(24)
    }

    /** 找到某行 `url:` 所属的 proxy-providers 条目名（向上找 2 空格缩进的 `name:` 行）。 */
    private fun existingProviderKey(lines: List<String>, urlIdx: Int): String? {
        for (i in urlIdx - 1 downTo 0) {
            val m = Regex("^  ([A-Za-z0-9_.-]+)\\s*:\\s*$").find(lines[i]) ?: continue
            return m.groupValues[1]
        }
        return null
    }

    private fun uniqueProviderKey(yaml: String, baseKey: String): String {
        var key = baseKey
        var n = 2
        while (Regex("(?m)^\\s+\"?${Regex.escape(key)}\"?\\s*:").containsMatchIn(yaml)) {
            key = "${baseKey}_$n"
            n++
        }
        return key
    }

    /**
     * 在顶层段 `key:` 的末尾追加块级条目（保留其余内容与顺序）。
     * - 段缺失 → 在文末新建该段；
     * - 内联空写法（`proxies: []` / `proxy-providers: {}`）→ 改写成块级列表再追加；
     * - 内联非空写法（`proxies: [{...}]`）→ 返回 null（不冒险改写，由调用方降级）。
     */
    internal fun appendToTopLevelBlock(lines: List<String>, key: String, block: List<String>): List<String>? {
        val keyRegex = Regex("^" + Regex.escape(key) + "\\s*:(.*)$")
        val idx = lines.indexOfFirst { keyRegex.matches(it) }
        if (idx < 0) {
            val out = ArrayList(lines)
            while (out.isNotEmpty() && out.last().isBlank()) out.removeAt(out.size - 1)
            if (out.isNotEmpty()) out.add("")
            out.add("$key:")
            out.addAll(block)
            out.add("")
            return out
        }
        val rest = keyRegex.matchEntire(lines[idx])?.groupValues?.get(1)?.trim().orEmpty()
        if (rest.isNotEmpty()) {
            val compact = rest.replace(" ", "")
            val emptyInline = compact == "[]" || compact == "{}" || compact == "~" || compact.equals("null", ignoreCase = true)
            if (!emptyInline) return null
            val out = ArrayList(lines)
            out[idx] = "$key:"
            out.addAll(idx + 1, block)
            return out
        }
        val end = sectionEnd(lines, idx)
        var insert = end
        while (insert > idx + 1 && lines[insert - 1].isBlank()) insert--
        val out = ArrayList(lines)
        out.addAll(insert, block)
        return out
    }

    /** 顶层段结束行：下一个 0 缩进、非注释、非列表项的行。 */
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
            if (line == "-" || line.startsWith("- ")) {
                i++
                continue
            }
            break
        }
        return i
    }

    /** [attachProviderToUseGroups] 结果：新行列表、新挂载组数、新挂载组名、仍未挂载的筛选组名。 */
    internal data class AttachResult(
        val lines: List<String>,
        val updated: Int,
        val attachedGroupNames: List<String> = emptyList(),
        val unattachedGroupNames: List<String> = emptyList(),
    )

    /**
     * 把合成 provider 名称挂到顶层 `proxy-groups:` 里所有筛选策略组：
     * 带 `use:` 的组追加 provider；只有 `filter:` 没有 `use:` 的组补一行 `use: [provider]`，
     * 让订阅节点真正参与该组的过滤（真机只挂上 2 个组的根因之一就是其余组只有 filter 没有 use）。
     *
     * 兼容真机模板的各种写法（旧版只认 `- name:` 打头的组，漏掉其余形态）：
     * - 组首键不是 name（如 `- type: url-test` 后跟 name）、`-` 独占一行、流式组 `- {name: ..., use: [...]}`；
     * - `proxy-groups:` 行尾带注释、name/use 键带引号、组与键的缩进层级不一；
     * - `use:` 的块级列表、行内数组（可跨行）、单值写法；已包含 provider 时不重复添加。
     */
    /**
     * MERGE-16 退化筛选组识别：真机已存配置里，iKeLee.lcf 的 9 个地区/全球筛选组
     * （香港/台湾/日本/韩国/新国/美国/德国/游戏/全球）在无订阅导入时被写死成
     * `proxies: ["DIRECT"]` 且丢了 use:/filter:。按组名映射回对应的 filter 正则，
     * 合入订阅时补挂 use: [provider] + filter: 并清掉写死的 DIRECT。
     * 「策略」「全局」等普通 select 组不在映射内，绝不误伤；返回 null 表示不是退化筛选组。
     */
    private fun degradedFilterFor(groupName: String): String? {
        val name = groupName.trim()
        if (name.isEmpty()) return null
        // 普通策略组豁免：即使退化成只有 DIRECT 也不补挂
        val exempt = listOf("策略", "全局", "兜底", "直连", "广告", "漏网", "PROXY", "Final", "FINAL", "DIRECT", "REJECT")
        if (exempt.any { name.contains(it, ignoreCase = true) }) return null
        val table: List<Pair<List<String>, String>> = listOf(
            listOf("全球", "全选", "Global", "Worldwide") to ".*",
            listOf("游戏", "Game", "Gaming") to "(?i)(游戏|Game|Gaming)",
            listOf("香港", "Hong Kong", "HongKong") to "(?i)(香港|HK|Hong ?Kong)",
            listOf("台湾", "台灣", "Taiwan") to "(?i)(台湾|台灣|TW|Taiwan)",
            listOf("日本", "Japan") to "(?i)(日本|JP|Japan|东京|大阪)",
            listOf("韩国", "韓國", "Korea") to "(?i)(韩国|韓國|KR|Korea|首尔)",
            listOf("新加坡", "新国", "Singapore") to "(?i)(新加坡|新国|SG|Singapore)",
            listOf("美国", "美國", "United States") to "(?i)(美国|美國|US|USA|United States|洛杉矶|纽约|硅谷)",
            listOf("德国", "德國", "Germany") to "(?i)(德国|德國|DE|Germany|法兰克福)",
            listOf("英国", "英國", "United Kingdom") to "(?i)(英国|英國|UK|GB|United Kingdom|伦敦)",
            listOf("法国", "法國", "France") to "(?i)(法国|法國|FR|France|巴黎)",
            listOf("加拿大", "Canada") to "(?i)(加拿大|CA|Canada)",
            listOf("澳大利亚", "澳洲", "Australia") to "(?i)(澳大利亚|澳洲|AU|Australia|悉尼)",
            listOf("印度", "India") to "(?i)(印度|IN|India|孟买)",
            listOf("泰国", "泰國", "Thailand") to "(?i)(泰国|泰國|TH|Thailand|曼谷)",
            listOf("越南", "Vietnam") to "(?i)(越南|VN|Vietnam)",
            listOf("菲律宾", "Philippines") to "(?i)(菲律宾|PH|Philippines)",
            listOf("马来西亚", "Malaysia") to "(?i)(马来西亚|MY|Malaysia|吉隆坡)",
            listOf("印度尼西亚", "印尼", "Indonesia") to "(?i)(印度尼西亚|印尼|ID|Indonesia|雅加达)",
            listOf("俄罗斯", "俄羅斯", "Russia") to "(?i)(俄罗斯|俄羅斯|RU|Russia|莫斯科)",
            listOf("土耳其", "Turkey") to "(?i)(土耳其|TR|Turkey|伊斯坦布尔)",
            listOf("巴西", "Brazil") to "(?i)(巴西|BR|Brazil)",
            listOf("荷兰", "Netherlands") to "(?i)(荷兰|NL|Netherlands|阿姆斯特丹)",
            listOf("瑞士", "Switzerland") to "(?i)(瑞士|CH|Switzerland)",
            listOf("意大利", "Italy") to "(?i)(意大利|IT|Italy)",
            listOf("西班牙", "Spain") to "(?i)(西班牙|ES|Spain)",
            listOf("新西兰", "New Zealand") to "(?i)(新西兰|NZ|New Zealand)",
        )
        for ((tokens, filter) in table) {
            if (tokens.any { name.contains(it, ignoreCase = true) }) return filter
        }
        return null
    }

    internal fun attachProviderToUseGroups(lines: List<String>, providerKey: String): AttachResult {
        if (providerKey.isBlank()) return AttachResult(lines, 0)
        val sectionRegex = Regex("^proxy-groups\\s*:(.*)$")
        val groupKeyIdx = lines.indexOfFirst { sectionRegex.matches(it) }
        if (groupKeyIdx < 0) return AttachResult(lines, 0)
        val sectionRest = sectionRegex.matchEntire(lines[groupKeyIdx])?.groupValues?.get(1)?.trim().orEmpty()
        if (sectionRest.isNotEmpty() && !sectionRest.startsWith("#")) return AttachResult(lines, 0)
        val groupEnd = sectionEnd(lines, groupKeyIdx)
        val out = ArrayList(lines)

        fun indentOf(line: String): Int =
            line.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) line.length else it }

        // 策略组块的起始行：列表项且内容是映射键 / 流式映射 / 独占一行的 `-`；
        // 组内 proxies:/use: 的标量列表项（如 `- DIRECT`）不算新组。
        val groupKeys = setOf(
            "name", "type", "use", "filter", "proxies", "url", "interval", "tolerance", "lazy",
            "disable-udp", "include-all", "include-all-proxies", "include-all-providers",
            "exclude-type", "expected-status", "hidden", "icon",
        )
        val starts = ArrayList<Int>()
        var firstItemIndent = -1
        for (i in groupKeyIdx + 1 until groupEnd) {
            val trimmed = out[i].trim()
            if (trimmed != "-" && !trimmed.startsWith("- ")) continue
            val indent = indentOf(out[i])
            if (firstItemIndent < 0) firstItemIndent = indent
            val content = trimmed.removePrefix("-").trim()
            val key = Regex("^\"?([A-Za-z][A-Za-z0-9_-]*)\"?\\s*:").find(content)?.groupValues?.get(1)
            val isGroupStart = content.isEmpty() || content.startsWith("{") ||
                (key != null && (key in groupKeys || indent == firstItemIndent))
            if (isGroupStart) starts.add(i)
        }
        if (starts.isEmpty()) return AttachResult(lines, 0)

        val nameRegex = Regex("(?:^|[{,]\\s*|-\\s+|\\s)\"?name\"?\\s*:\\s*(\"[^\"]*\"|'[^']*'|[^,}\\n#]+)")
        val useRegex = Regex("^(\\s*)\"?use\"?\\s*:(.*)$")
        val filterRegex = Regex("^(\\s*)\"?filter\"?\\s*:(.*)$")
        var updated = 0
        val attachedNames = ArrayList<String>()
        val unattachedNames = ArrayList<String>()

        // 倒序处理各组，插入/删除行不影响前面组的下标
        for (blockIdx in starts.indices.reversed()) {
            val start = starts[blockIdx]
            val end = if (blockIdx + 1 < starts.size) starts[blockIdx + 1] else groupEnd
            val groupName = (start until end).firstNotNullOfOrNull { idx ->
                nameRegex.find(out[idx])?.groupValues?.get(1)?.trim()?.trim('"', '\'')?.takeIf { it.isNotBlank() }
            } ?: "未命名策略组${blockIdx + 1}"
            val firstTrimmed = out[start].trim()
            var isFilterGroup = false
            var alreadyMounted = false
            var attachedNow = false

            if (firstTrimmed.startsWith("- {")) {
                // 流式组：- {name: 香港节点, type: url-test, use: [ikelee_1], filter: "(?i)香港"}
                val line = out[start]
                val hasUse = Regex("(?:^|[{,]\\s*)\"?use\"?\\s*:").containsMatchIn(line)
                val hasFilter = Regex("(?:^|[{,]\\s*)\"?filter\"?\\s*:").containsMatchIn(line)
                isFilterGroup = hasUse || hasFilter
                if (isFilterGroup) {
                    val useList = Regex("\"?use\"?\\s*:\\s*\\[([^\\]]*)\\]").find(line)
                    val parts = useList?.groupValues?.get(1)
                        ?.split(',')?.map { it.trim().trim('"', '\'') }?.filter { it.isNotEmpty() }
                        ?: emptyList()
                    alreadyMounted = providerKey in parts
                    if (!alreadyMounted) {
                        out[start] = when {
                            useList != null -> {
                                val merged = (parts + providerKey).joinToString(", ")
                                line.replaceRange(useList.range, "use: [$merged]")
                            }
                            hasUse -> line.replace(
                                Regex("(\"?use\"?\\s*:\\s*)(\"[^\"]*\"|'[^']*'|[^,}\\s]+)"),
                                "$1[$2, $providerKey]",
                            )
                            else -> line.replaceFirst("{", "{use: [$providerKey], ")
                        }
                        attachedNow = out[start] != line
                    }
                } else {
                    // MERGE-16 退化流式组：- {name: "香港节点", type: select, proxies: ["DIRECT"]}
                    // 无 use/filter 且只有 DIRECT 的地区/全球组，补 use + 对应 filter 并清掉 DIRECT。
                    val degradedFilter = degradedFilterFor(groupName)
                    val proxiesList = Regex("\"?proxies\"?\\s*:\\s*\\[([^\\]]*)\\]").find(line)
                    val members = proxiesList?.groupValues?.get(1)
                        ?.split(',')?.map { it.trim().trim('"', '\'') }?.filter { it.isNotEmpty() }
                        ?: emptyList()
                    if (degradedFilter != null && proxiesList != null &&
                        members.size == 1 && members[0].equals("DIRECT", ignoreCase = true)
                    ) {
                        isFilterGroup = true
                        out[start] = line.replaceRange(
                            proxiesList.range,
                            "use: [$providerKey], filter: \"$degradedFilter\"",
                        )
                        attachedNow = out[start] != line
                    }
                }
            } else {
                val useIdx = (start until end).firstOrNull { useRegex.matches(out[it]) }
                val filterIdx = (start until end).firstOrNull { filterRegex.matches(out[it]) }
                isFilterGroup = useIdx != null || filterIdx != null
                if (useIdx != null) {
                    val m = useRegex.find(out[useIdx])!!
                    val useIndent = m.groupValues[1]
                    val rest = m.groupValues[2].trim()
                    when {
                        rest.startsWith("[") -> {
                            // 行内数组（可跨行）：use: [a, b] / use: [\n a,\n]
                            var closeIdx = useIdx
                            while (closeIdx < end && !out[closeIdx].contains(']')) closeIdx++
                            if (closeIdx < end) {
                                val joined = (useIdx..closeIdx).joinToString(" ") { out[it] }
                                val inner = joined.substringAfter('[').substringBefore(']')
                                val parts = inner.split(',')
                                    .map { it.trim().trim('"', '\'') }
                                    .filter { it.isNotEmpty() }
                                alreadyMounted = providerKey in parts
                                if (!alreadyMounted) {
                                    val merged = (parts + providerKey).joinToString(", ")
                                    out[useIdx] = "${useIndent}use: [$merged]"
                                    for (d in closeIdx downTo useIdx + 1) out.removeAt(d)
                                    attachedNow = true
                                }
                            }
                        }
                        rest.isNotEmpty() && !rest.startsWith("#") -> {
                            val existing = rest.substringBefore(" #").trim().trim('"', '\'')
                            alreadyMounted = existing == providerKey
                            if (!alreadyMounted) {
                                out[useIdx] = "${useIndent}use: [$existing, $providerKey]"
                                attachedNow = true
                            }
                        }
                        else -> {
                            // 块级列表：use:\n  - a（列表项缩进可与 use 键同级或更深）
                            var lastItem: Int = useIdx
                            var itemIndent = ""
                            var k = useIdx + 1
                            while (k < end) {
                                val t = out[k].trim()
                                if (t.isEmpty() || t.startsWith("#")) {
                                    k++
                                    continue
                                }
                                if (t != "-" && !t.startsWith("- ")) break
                                if (itemIndent.isEmpty()) {
                                    itemIndent = out[k].substring(0, indentOf(out[k]))
                                }
                                val value = t.removePrefix("-").trim()
                                    .substringBefore(" #").trim().trim('"', '\'')
                                if (value == providerKey) alreadyMounted = true
                                lastItem = k
                                k++
                            }
                            if (!alreadyMounted) {
                                val ins = itemIndent.ifEmpty { "$useIndent  " }
                                out.add(lastItem + 1, "$ins- $providerKey")
                                attachedNow = true
                            }
                        }
                    }
                } else if (filterIdx != null) {
                    // 只有 filter 没有 use：补一行 use，让 provider 节点进入该组的过滤范围
                    val filterIndent = filterRegex.find(out[filterIdx])!!.groupValues[1]
                    out.add(filterIdx + 1, "${filterIndent}use: [$providerKey]")
                    attachedNow = true
                } else {
                    // MERGE-16 退化组：只有 name/type/proxies: ["DIRECT"]、既无 use 也无 filter 的
                    // 地区/全球/游戏筛选组（真机已存配置形态）。补 use + 对应 filter 并清掉写死的
                    // DIRECT；普通 select 组（策略/全局等）不在映射内，不误伤也不静默跳过真筛选组。
                    val degradedFilter = degradedFilterFor(groupName)
                    val proxiesRegex = Regex("^(\\s*)\"?proxies\"?\\s*:(.*)$")
                    val proxiesIdx = (start until end).firstOrNull { proxiesRegex.matches(out[it]) }
                    if (degradedFilter != null && proxiesIdx != null) {
                        val pm = proxiesRegex.find(out[proxiesIdx])!!
                        val proxiesIndent = pm.groupValues[1]
                        val rest = pm.groupValues[2].trim()
                        var members: List<String> = emptyList()
                        var lastMemberIdx: Int = proxiesIdx
                        when {
                            rest.startsWith("[") -> {
                                var closeIdx = proxiesIdx
                                while (closeIdx < end && !out[closeIdx].contains(']')) closeIdx++
                                if (closeIdx < end) {
                                    val joined = (proxiesIdx..closeIdx).joinToString(" ") { out[it] }
                                    members = joined.substringAfter('[').substringBefore(']')
                                        .split(',').map { it.trim().trim('"', '\'') }
                                        .filter { it.isNotEmpty() }
                                    lastMemberIdx = closeIdx
                                } else {
                                    members = emptyList()
                                }
                            }
                            rest.isNotEmpty() && !rest.startsWith("#") -> {
                                members = listOf(rest.substringBefore(" #").trim().trim('"', '\''))
                            }
                            else -> {
                                // 块级列表：proxies:\n  - "DIRECT"
                                val items = ArrayList<String>()
                                var k = proxiesIdx + 1
                                while (k < end) {
                                    val t = out[k].trim()
                                    if (t.isEmpty() || t.startsWith("#")) {
                                        k++
                                        continue
                                    }
                                    if (t != "-" && !t.startsWith("- ")) break
                                    items.add(
                                        t.removePrefix("-").trim()
                                            .substringBefore(" #").trim().trim('"', '\'')
                                    )
                                    lastMemberIdx = k
                                    k++
                                }
                                members = items
                            }
                        }
                        if (members.size == 1 && members[0].equals("DIRECT", ignoreCase = true)) {
                            isFilterGroup = true
                            for (d in lastMemberIdx downTo proxiesIdx + 1) out.removeAt(d)
                            out[proxiesIdx] = "${proxiesIndent}use: [$providerKey]"
                            out.add(proxiesIdx + 1, "${proxiesIndent}filter: \"$degradedFilter\"")
                            attachedNow = true
                        }
                    }
                }
            }

            if (!isFilterGroup) continue
            if (attachedNow) {
                updated++
                attachedNames.add(groupName)
            } else if (!alreadyMounted) {
                unattachedNames.add(groupName)
            }
        }
        return AttachResult(
            lines = out.toList(),
            updated = updated,
            attachedGroupNames = attachedNames.reversed(),
            unattachedGroupNames = unattachedNames.reversed(),
        )
    }
}
