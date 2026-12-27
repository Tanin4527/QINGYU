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
                lines = attached.first.toMutableList()
                groupsUpdated = attached.second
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
                    lines = attached.first.toMutableList()
                    groupsUpdated = attached.second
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

    /**
     * 把合成 provider 名称追加到顶层 `proxy-groups:` 里所有带 `use:` 的策略组
     * （`iKeLee.lcf` 的 9 个 Remote Filter 过滤组：use + filter）。
     * 返回（新行列表, 实际追加的策略组数）。块级 / 流式 / 单值 `use` 都支持；已包含则不重复添加。
     */
    internal fun attachProviderToUseGroups(lines: List<String>, providerKey: String): Pair<List<String>, Int> {
        if (providerKey.isBlank()) return lines to 0
        val groupKeyIdx = lines.indexOfFirst { Regex("^proxy-groups\\s*:").matches(it) }
        if (groupKeyIdx < 0) return lines to 0
        var groupEnd = sectionEnd(lines, groupKeyIdx)
        val out = ArrayList(lines)
        var updated = 0
        var i = groupKeyIdx + 1
        var groupIndent = -1
        while (i < groupEnd) {
            val line = out[i]
            val trimmed = line.trim()
            val indent = line.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) 0 else it }
            val isItemStart = trimmed.startsWith("- ") && (groupIndent < 0 || indent <= groupIndent) &&
                Regex("^\\s*-\\s+name\\s*:").containsMatchIn(line)
            if (isItemStart) {
                if (groupIndent < 0) groupIndent = indent
                // 找该组块的结尾
                var j = i + 1
                while (j < groupEnd) {
                    val l2 = out[j]
                    val t2 = l2.trim()
                    val ind2 = l2.indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) 0 else it }
                    if (t2.isNotEmpty() && ind2 <= groupIndent && t2.startsWith("- ")) break
                    j++
                }
                val useIdx = (i + 1 until j).firstOrNull { idx ->
                    Regex("^\\s+use\\s*:(.*)$").matches(out[idx])
                }
                if (useIdx != null) {
                    val m = Regex("^(\\s+)use\\s*:(.*)$").find(out[useIdx])!!
                    val useIndent = m.groupValues[1]
                    val rest = m.groupValues[2].trim()
                    if (rest.startsWith("[")) {
                        val inner = rest.removePrefix("[").removeSuffix("]")
                        val parts = inner.split(',').map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
                        if (parts.none { it == providerKey }) {
                            val merged = (parts + providerKey).joinToString(", ")
                            out[useIdx] = "${useIndent}use: [$merged]"
                            updated++
                        }
                    } else if (rest.isNotEmpty()) {
                        val existing = rest.trim('"', '\'')
                        if (existing != providerKey) {
                            out[useIdx] = "${useIndent}use: [$existing, $providerKey]"
                            updated++
                        }
                    } else {
                        // 块级列表：use:\n  - a\n  - b
                        var k = useIdx + 1
                        var itemIndent = ""
                        var lastItem: Int = useIdx!!
                        var found = false
                        while (k < j) {
                            val l3 = out[k]
                            val t3 = l3.trim()
                            if (t3.isEmpty()) {
                                k++
                                continue
                            }
                            if (!t3.startsWith("- ")) break
                            val ind3 = l3.indexOfFirst { it != ' ' && it != '\t' }
                            if (itemIndent.isEmpty()) itemIndent = l3.substring(0, ind3)
                            val val3 = t3.removePrefix("- ").trim().trim('"', '\'')
                            if (val3 == providerKey) {
                                found = true
                                break
                            }
                            lastItem = k
                            k++
                        }
                        if (!found) {
                            val ins = itemIndent.ifEmpty { "$useIndent  " }
                            out.add(lastItem + 1, "$ins- $providerKey")
                            groupEnd++
                            j++
                            updated++
                        }
                    }
                }
                i = j
            } else {
                i++
            }
        }
        return out.toList() to updated
    }
}
