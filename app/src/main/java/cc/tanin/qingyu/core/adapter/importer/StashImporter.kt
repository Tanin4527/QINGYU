package cc.tanin.qingyu.core.adapter.importer

import cc.tanin.qingyu.core.adapter.ConfigImporter
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.ImportResult
import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.ValidationIssue
import cc.tanin.qingyu.core.adapter.ValidationResult
import cc.tanin.qingyu.core.adapter.ValidationSeverity
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import java.util.Locale

/**
 * 轻羽 · Stash YAML 导入器（IMP-126，基于 M0 契约）
 *
 * Stash 配置是 Clash / Mihomo YAML 的超集：proxies / proxy-groups /
 * proxy-providers / rules / dns 等主体字段与 Mihomo 兼容，另有脚本、
 * MITM、URL 重写等 Stash 私有段。本导入器复用 [ClashYamlImporter]
 * 解析主体（不维护第二套 YAML 解析），再做三件 Stash 专属处理：
 *
 * 1. 私有段（`script` / `script-providers` / `http` / `mitm` /
 *    `rewrite`）记 UNSUPPORTED 并从 extensions 中移除，脚本与证书
 *    内容不进入 IR，也不进入 LossReport（只写段名）；
 * 2. 可映射的扩展字段落到 IR：策略组的 `test-url` / `benchmark-url`
 *    映射为 Mihomo 的 `url`；`smart` 策略组近似为 select 并说明；
 * 3. 节点 / 策略组重名去重（Mihomo 共用命名空间，含 DIRECT 等
 *    内置策略名），保证渲染出的 Mihomo YAML 有效。
 *
 * 其余不支持字段由 ClashYamlImporter 逐条记入 LossReport，不静默
 * 丢弃。本单不改 FormatSniffer，[sniff] 静态方法供后续接线复用。
 * 纯 Kotlin、零 android.* 依赖；失败经 [ValidationResult] 返回。
 */
class StashImporter(
    private val clashImporter: ClashYamlImporter = ClashYamlImporter(),
) : ConfigImporter {

    override val sourceFormat: String = "stash-yaml"

    override fun canImport(input: String, hint: String): Boolean {
        if (input.isBlank()) return false
        val h = hint.lowercase(Locale.US)
        if (h.contains("stash")) return looksLikeClashYaml(input)
        return sniff(input)
    }

    override fun importConfig(input: String, options: ImportOptions): ImportResult {
        if (input.isBlank()) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error("config.empty", "输入为空，无法导入"),
                sourceFormat = sourceFormat,
            )
        }
        if (!looksLikeClashYaml(input)) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    "stash.unrecognized",
                    "未找到 proxies / proxy-groups / rules 等 Clash 顶层键，不像 Stash 配置",
                ),
                sourceFormat = sourceFormat,
            )
        }

        // 先以非严格模式解析，严格判定统一在本层按处理后的损失做。
        val parsed = clashImporter.importConfig(
            input,
            ImportOptions(strict = false, sourceName = options.sourceName),
        )
        val config = parsed.config ?: return ImportResult(
            config = null,
            lossReport = parsed.lossReport,
            validation = parsed.validation,
            sourceFormat = sourceFormat,
        )

        val losses = parsed.lossReport.items.toMutableList()
        val extensions = config.extensions.toMutableMap()

        // 1) Stash 私有段：替换 Clash 的通用未知字段提醒，值不保留。
        for (section in topLevelKeys(input)) {
            if (section !in PRIVATE_SECTIONS) continue
            losses.removeAll {
                it.code == "config.unknown-field" && it.sourceItem == section
            }
            extensions.remove(section)
            losses += LossItem(
                LossSeverity.UNSUPPORTED, "stash.private-section", section,
                "Stash 私有段 $section（脚本 / MITM / 重写等）在 Mihomo 中无对应，未导入，内容不保留",
            )
        }

        // 2) smart 策略组：把通用近似提醒换成 Stash 语义说明。
        val smartLossIndexes = losses.indices.filter {
            losses[it].code == "proxy-group.type" &&
                losses[it].sourceItem.endsWith("(smart)")
        }
        for (index in smartLossIndexes) {
            val old = losses[index]
            losses[index] = LossItem(
                LossSeverity.APPROXIMATED, "stash.group-type", old.sourceItem,
                "Stash smart 策略组（按延迟 / 可用性自动选择）已近似映射为 Mihomo url-test",
                fallback = "url-test",
            )
        }

        // 3) smart -> url-test + test-url / benchmark-url -> url；4) 重名去重。
        val smartNames = smartLossIndexes.map { losses[it].sourceItem.substringBefore(" (") }.toSet()
        val groups = config.proxyGroups.map { group ->
            val withUrl = mapGroupTestUrl(group, losses)
            if (withUrl.name in smartNames) {
                withUrl.copy(
                    type = ProxyGroupType.URL_TEST,
                    url = withUrl.url.ifBlank { "http://www.gstatic.com/generate_204" },
                    intervalSeconds = if (withUrl.intervalSeconds > 0) withUrl.intervalSeconds else 300,
                )
            } else withUrl
        }
        val (proxies, dedupedGroups) = dedupeNames(config.proxies, groups, losses)

        val lossReport = LossReport(losses)
        val issues = parsed.validation.issues.toMutableList()
        if (options.strict && !lossReport.isEmpty) {
            issues += ValidationIssue(
                ValidationSeverity.ERROR, "import.strict-loss",
                "严格模式：存在 ${losses.size} 条无法无损导入的内容",
            )
        }

        return ImportResult(
            config = config.copy(
                metadata = config.metadata.copy(
                    name = options.sourceName.ifBlank { config.metadata.name },
                    sourceFormat = sourceFormat,
                ),
                proxies = proxies,
                proxyGroups = dedupedGroups,
                extensions = extensions,
            ),
            lossReport = lossReport,
            validation = ValidationResult(issues),
            sourceFormat = sourceFormat,
        )
    }

    private fun mapGroupTestUrl(
        group: ProxyGroupSpec,
        losses: MutableList<LossItem>,
    ): ProxyGroupSpec {
        if (group.url.isNotBlank()) return group
        val key = listOf("test-url", "benchmark-url")
            .firstOrNull { group.extensions[it]?.isNotBlank() == true }
            ?: return group
        val url = group.extensions.getValue(key)
        losses.removeAll {
            it.code == "field.ignored" &&
                it.sourceItem == "proxy-groups[${group.name}].$key"
        }
        losses += LossItem(
            LossSeverity.INFO, "stash.field-mapped",
            "proxy-groups[${group.name}].$key",
            "Stash 策略组 $key 已映射为 Mihomo url",
            fallback = "url",
        )
        return group.copy(url = url, extensions = group.extensions - key)
    }

    /**
     * Mihomo 中 proxies 与 proxy-groups 共用命名空间且 DIRECT 等为
     * 内置策略：重名条目加 " #2" 后缀，组内引用与规则策略仍指向
     * 首个同名条目（与源配置的歧义解析一致）。
     */
    private fun dedupeNames(
        proxies: List<ProxySpec>,
        groups: List<ProxyGroupSpec>,
        losses: MutableList<LossItem>,
    ): Pair<List<ProxySpec>, List<ProxyGroupSpec>> {
        val used = BUILTIN_POLICIES.toMutableSet()
        fun claim(base: String, kind: String): String {
            if (used.add(base)) return base
            var i = 2
            while (!used.add("$base #$i")) i++
            val renamed = "$base #$i"
            losses += LossItem(
                LossSeverity.INFO, "stash.duplicate-name", base,
                "$kind 名与已有条目或 Mihomo 内置策略重名，已改名为 $renamed（引用按首个同名条目解析）",
                fallback = renamed,
            )
            return renamed
        }
        val dedupedProxies = proxies.map { proxy ->
            // BuiltIn 本身就是内置策略别名，不参与改名，但占用其名字。
            if (proxy is ProxySpec.BuiltIn) {
                used += proxy.name
                proxy
            } else {
                val name = claim(proxy.name, "节点")
                if (name == proxy.name) proxy else renameProxy(proxy, name)
            }
        }
        val dedupedGroups = groups.map { group ->
            val name = claim(group.name, "策略组")
            if (name == group.name) group else group.copy(name = name)
        }
        return dedupedProxies to dedupedGroups
    }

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

    companion object {
        /** Stash 私有顶层段：IR 无对应建模，整段记 UNSUPPORTED。 */
        private val PRIVATE_SECTIONS = setOf(
            "script", "script-providers", "http", "mitm", "rewrite",
        )

        private val BUILTIN_POLICIES = setOf(
            "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
        )

        private val TOP_KEY_REGEX = Regex("^([A-Za-z0-9_-]+)\\s*:")
        private val CLASH_TOP_KEYS = setOf(
            "proxies", "proxy-groups", "proxy-providers", "rules",
            "rule-providers", "mixed-port", "socks-port", "dns", "tun",
        )

        /** Stash 特征标记：私有段、smart 组、test-url / benchmark-url。 */
        private val STASH_MARKERS = listOf(
            Regex("(?m)^(script|script-providers|http|mitm|rewrite)\\s*:"),
            Regex("(?m)^\\s*(test-url|benchmark-url)\\s*:"),
            Regex("(?m)^\\s*type\\s*:\\s*[\"']?smart[\"']?\\s*(#.*)?$"),
            Regex("(?im)^#.*\\bstash\\b"),
        )

        /**
         * 轻量嗅探：Clash YAML 形态且带 Stash 独有特征。
         * 纯 Clash / Mihomo YAML 返回 false，避免与 ClashYamlImporter 抢单；
         * 调用方已知来源是 Stash 时可直接用本导入器（兼容纯 Clash 形态）。
         */
        fun sniff(text: String): Boolean {
            if (text.isBlank() || !looksLikeClashYaml(text)) return false
            return STASH_MARKERS.any { it.containsMatchIn(text) }
        }

        private fun looksLikeClashYaml(text: String): Boolean =
            topLevelKeys(text).any { it in CLASH_TOP_KEYS }

        private fun topLevelKeys(text: String): List<String> =
            text.lineSequence()
                .mapNotNull { line ->
                    if (line.startsWith(" ") || line.startsWith("\t")) null
                    else TOP_KEY_REGEX.find(line)?.groupValues?.get(1)
                }
                .toList()
    }
}
