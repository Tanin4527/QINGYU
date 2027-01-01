package cc.tanin.qingyu.core.parser

import cc.tanin.qingyu.core.adapter.ConfigImporter
import cc.tanin.qingyu.core.adapter.FormatSniffer
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.SourceFormat
import cc.tanin.qingyu.core.adapter.engine.MihomoAdapter
import cc.tanin.qingyu.core.adapter.importer.QuantumultXImporter
import cc.tanin.qingyu.core.adapter.importer.ShadowrocketImporter
import cc.tanin.qingyu.core.adapter.importer.SingBoxImporter
import cc.tanin.qingyu.core.adapter.importer.StashImporter
import cc.tanin.qingyu.core.loon.LoonConfConverter
import cc.tanin.qingyu.core.loon.UriParser
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.util.Base64
import java.util.Locale

/**
 * 万能资源解析器（v0.3.0）。
 *
 * **节点订阅 / 节点列表（全部解析为真实 [ParsedUriNode]，可写入 `state.nodes`）**：
 * - Clash / Mihomo / Clash.Meta YAML 的 `proxies:` 列表（块风格与 `- {name: …}` 单行流风格都支持）；
 * - Base64 编码的 URI 列表（标准 / URL-safe、缺 `=` 补位、含换行与空白都容错）；
 * - 纯文本 URI 列表（`ss://` `ssr://` `vmess://` `vless://` `trojan://` `hysteria2://` `hy2://` `tuic://` `anytls://` …）；
 * - SIP008 JSON（`{"servers":[…]}`）；
 * - Loon / Surge `[Proxy]` 节点行（`name = Shadowsocks/Trojan/VMess/VLESS/Hysteria2,…`，复用 [LoonConfConverter] 转换后再解析）；
 * - Quantumult X 配置 / 节点行（`[server_local]` / `[filter_local]` 等段，或 `shadowsocks=host:port, …` 裸行）；
 * - Shadowrocket `.conf`（`[Proxy]` / `[Rule]` / FINAL，靠其专有键与小写协议名与 Surge / Loon 区分）；
 * - Stash YAML（Clash YAML 超集，带 script / tiles / test-url / smart 组等独有字段）；
 * - sing-box JSON（顶层含 outbounds / route，不与 SIP008 的 servers 混淆）。
 *
 * 后四种格式先经 [FormatSniffer] 按优先级嗅探（高于通用 Loon / Surge /
 * Clash / SIP008），再实际调用对应 ConfigImporter
 * （QuantumultXImporter / ShadowrocketImporter / StashImporter /
 * SingBoxImporter）解析为 IR 并由 MihomoAdapter 渲染为 mihomo YAML，
 * 预览标题、计数与导出产物与实际 Importer 一一对应。
 *
 * **扩展资源（规则 / 复写 / 脚本 / MITM）**：
 * - Loon 插件 `.lpx` / `.plugin`（`[Rule]` `[Host]` `[Rewrite]` `[Script]` `[MITM]` 等）；
 * - Surge 模块 `.sgmodule`（`[Rule]` `[Host]` `[Map Local]` `[Script]` `[MITM]`）；
 * - 纯规则集 `.list`（`DOMAIN,` `DOMAIN-SUFFIX,` `IP-CIDR,` …）；
 * - 完整 Loon / Surge `.conf`（按 Surge 特征区分标题）与 Clash YAML 也能被识别（交给 ProfileManager 处理）。
 *
 * 输出：结构化 [ParsedResource] + 兼容性摘要 [compatLines]（已生效 / 需 Root MitM / 已跳过）+ [toMihomoYaml]（mihomo 兼容 YAML）。
 * 本对象为纯 Kotlin（不依赖 android.*），可直接在 JVM 单元测试中验证。
 */
enum class ResourceKind(val label: String) {
    CLASH_YAML("Clash / Mihomo YAML"),
    LOON_CONF("Loon .conf 配置"),
    SURGE_CONF("Surge .conf 配置"),
    LOON_PLUGIN("Loon 插件 (.lpx / .plugin)"),
    SURGE_MODULE("Surge 模块 (.sgmodule)"),
    RULE_LIST("规则集 (.list)"),
    V2RAY_BASE64("Base64 订阅（V2Ray / 机场通用）"),
    URI_LIST("节点 URI 列表"),
    SIP008("SIP008 JSON 订阅"),
    LOON_SURGE_PROXY("Loon / Surge [Proxy] 节点行"),
    QUANTUMULT_X("Quantumult X 配置"),
    SHADOWROCKET_CONF("Shadowrocket .conf 配置"),
    STASH_YAML("Stash YAML"),
    SING_BOX_JSON("sing-box JSON"),
    UNKNOWN("未识别的资源"),
}

enum class CompatStatus(val label: String) {
    EFFECTIVE("已生效"),
    NEED_ROOT_MITM("需 Root MitM"),
    SKIPPED("已跳过"),
}

data class CompatLine(
    val title: String,
    val count: Int,
    val status: CompatStatus,
    val detail: String = "",
)

data class ParsedRule(
    val type: String,
    val value: String,
    val policy: String = "",
    val noResolve: Boolean = false,
)

/**
 * 完整配置（Clash YAML / Loon·Surge .conf）的真实解析计数。
 *
 * 完整配置不把节点 / 规则逐条塞进 [ParsedResource] 的列表字段（导入时由 ProfileManager
 * 整体转换），但预览需要真实计数来判断「有没有可导入的条目」，故单独汇总计数：
 * .conf 取 [LoonConfConverter] 转换报告的 converted* 计数，Clash YAML 取顶层段条目数。
 */
data class FullConfigSummary(
    val proxies: Int = 0,
    val providers: Int = 0,
    val filters: Int = 0,
    val groups: Int = 0,
    val rules: Int = 0,
    val ruleProviders: Int = 0,
    val hosts: Int = 0,
    val dnsPolicies: Int = 0,
) {
    val total: Int
        get() = proxies + providers + filters + groups + rules + ruleProviders + hosts + dnsPolicies
}

data class ParsedResource(
    val kind: ResourceKind,
    val sourceName: String = "",
    val rules: List<ParsedRule> = emptyList(),
    val skippedRules: List<String> = emptyList(),
    val hosts: List<Pair<String, String>> = emptyList(),
    val mapLocal: List<String> = emptyList(),
    val rewrites: List<String> = emptyList(),
    val scripts: List<String> = emptyList(),
    val mitmHosts: List<String> = emptyList(),
    val proxies: List<UriParser.ParsedUriNode> = emptyList(),
    val skippedProxies: List<String> = emptyList(),
    val unknownLines: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    /** v0.3.4：被过滤掉的机场提示信息假节点名（剩余流量 / 距离下次重置 / 到期时间 / 官网 等，不是真实节点）。 */
    val fakeInfoNodes: List<String> = emptyList(),
    /** 完整配置的真实解析计数（节点 / 策略组 / 规则等）；非完整配置为 null。 */
    val fullConfigSummary: FullConfigSummary? = null,
    /**
     * 经对应 ConfigImporter + MihomoAdapter 转换好的 mihomo YAML
     * （Quantumult X / Shadowrocket / Stash / sing-box）；其余格式为空，
     * 导出时由 [UniversalResourceParser.toMihomoYaml] 现场生成。
     */
    val convertedYaml: String = "",
) {
    /**
     * 是否把原文直接交给 ProfileManager 保存（Clash YAML / Loon·Surge
     * .conf 由其内部处理）。Quantumult X / Shadowrocket / Stash /
     * sing-box 已在本解析器内转换为 mihomo YAML，故不算完整配置直通，
     * 界面与 ViewModel 应走 toMihomoYaml 导出转换产物，而不是保存原文。
     */
    val isFullConfig: Boolean
        get() = kind == ResourceKind.CLASH_YAML || kind == ResourceKind.LOON_CONF || kind == ResourceKind.SURGE_CONF

    val hasNodes: Boolean get() = proxies.isNotEmpty()

    /**
     * 可导入条目总数（有效计数）：列表字段与完整配置计数取较大者，避免同一批条目重复计数。
     * 已有转换产物时至少为 1（渲染成功即有可导入内容，如只有
     * proxy-providers / 规则的配置），保证预览导入按钮正常放开。
     * 为 0 时预览应显示「没有可导入的条目」并禁用导入按钮。
     */
    val importableCount: Int
        get() = maxOf(
            proxies.size + rules.size + hosts.size + rewrites.size + mapLocal.size + scripts.size + mitmHosts.size,
            fullConfigSummary?.total ?: 0,
            if (convertedYaml.isNotBlank()) 1 else 0,
        )
}

object UniversalResourceParser {

    /** 解析器可识别的节点 URI scheme。 */
    val URI_SCHEMES = listOf(
        "ss", "ssr", "vmess", "vless", "trojan", "hysteria2", "hy2", "hysteria", "tuic", "anytls", "wireguard", "wg",
    )

    /** mihomo 能导出的节点类型（其余类型解析进 skippedProxies，不会写出半残 YAML）。 */
    private val EXPORTABLE_TYPES = setOf("ss", "vmess", "vless", "trojan", "hysteria2", "hysteria", "anytls", "tuic", "socks5", "http")

    /** WIRE-122：纯 URI / Base64 订阅的默认策略组（与 UriImporter 一致）。 */
    const val SELECT_GROUP_NAME = "节点选择"
    const val AUTO_GROUP_NAME = "自动选择"

    /** 与默认组 / mihomo 内置策略同名的节点必须改名，避免 duplicate proxy name。 */
    private val RESERVED_NODE_NAMES = setOf(
        SELECT_GROUP_NAME, AUTO_GROUP_NAME,
        "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
    )

    private val CLASH_TOP_KEY = Regex(
        "(?m)^\\s*(proxies|proxy-groups|proxy-providers|rules|rule-providers|mixed-port|port|socks-port|dns|hosts|tun)\\s*:"
    )

    // ============================================================ 检测入口

    fun normalize(raw: String): String =
        raw.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')

    fun looksLikeClashYaml(text: String): Boolean = CLASH_TOP_KEY.containsMatchIn(text)

    /** 非空、且解析器能识别（任何受支持格式）即返回 true。 */
    fun recognizes(text: String, nameHint: String = ""): Boolean =
        detect(text, nameHint).kind != ResourceKind.UNKNOWN

    // ------------------------------------------------------------ v0.3.4 机场提示信息假节点

    /** 机场订阅常把「剩余流量 / 距离下次重置 / 到期时间 / 官网 / Traffic / Expire / Reset / Website」伪装成节点行。 */
    private val FAKE_INFO_PATTERNS = listOf(
        Regex("(?i)(剩余流量|已用流量|流量剩余|总流量|流量重置|距离下次|下次重置|重置剩余|套餐到期|到期时间|到期日|过期时间|有效期至?|套餐信息|订阅信息|更新订阅|订阅更新|官方网站|官网|官方群|群组|发布页|最新地址|备用网址)"),
        Regex("(?i)(剩余|到期|重置|过期|有效)[:：]?\\s*\\d+(\\.\\d+)?\\s*(天|日|小时|分钟|个月|年|GB|TB|MB|G|M)"),
        Regex("(?i)(?<![A-Za-z])(traffic|expire|expired|expiration|reset|remaining|website|official|renew)(?![A-Za-z])"),
    )

    /**
     * 判断一个节点名是不是机场订阅里的「提示信息假节点」（不是真实可用节点）。
     * 例：`剩余流量：114.53 GB`、`距离下次重置剩余：24 天`、`套餐到期：2028-05-24`、`官网：example.com` → true；
     * `🇭🇰 香港 01`、`US-LA-02` → false。
     */
    fun isFakeInfoNodeName(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty()) return false
        return FAKE_INFO_PATTERNS.any { it.containsMatchIn(n) }
    }

    /** 过滤掉假节点：移入 skippedProxies（附原因）并记入 [ParsedResource.fakeInfoNodes]。 */
    private fun filterFakeInfoNodes(res: ParsedResource): ParsedResource {
        if (res.proxies.isEmpty()) return res
        val real = ArrayList<UriParser.ParsedUriNode>()
        val fake = ArrayList<String>()
        for (p in res.proxies) {
            if (isFakeInfoNodeName(p.name)) fake.add(p.name) else real.add(p)
        }
        if (fake.isEmpty()) return res
        return res.copy(
            proxies = real,
            skippedProxies = res.skippedProxies + fake.map { "$it（机场提示信息，非真实节点）" },
            fakeInfoNodes = fake,
            notes = res.notes + listOf("已过滤 ${fake.size} 个机场提示信息假节点（剩余流量 / 到期时间 / 官网 等，不是真实节点）"),
        )
    }

    /**
     * 自动识别并解析任意资源文本。
     * @param nameHint 文件名 / URL 末段之类的提示（用于区分 `.sgmodule` / `.lpx` 等扩展名）
     */
    fun detect(rawText: String, nameHint: String = ""): ParsedResource =
        filterFakeInfoNodes(detectInternal(rawText, nameHint))

    private fun detectInternal(rawText: String, nameHint: String = ""): ParsedResource {
        val text = normalize(rawText)
        val hint = nameHint.trim()
        val lowerHint = hint.lowercase(Locale.US)
        if (text.isBlank()) return ParsedResource(ResourceKind.UNKNOWN, sourceName = hint, notes = listOf("内容为空"))

        // 0) 四种新格式优先分发（PARSE-130）：FormatSniffer 已把 Quantumult X /
        //    Shadowrocket / Stash / sing-box 的识别优先级放在通用 Loon / Surge /
        //    Clash / SIP008 之前，这里按嗅探结果实际调用对应 Importer，避免
        //    QX 被当 Loon .conf、Shadowrocket 被当 Surge、Stash 显示为 Clash、
        //    sing-box 被当 SIP008 且预览为空。Base64 包裹时按内层格式分发。
        val sniffed = FormatSniffer.sniff(text, hint)
        val effectiveFormat =
            if (sniffed.format == SourceFormat.BASE64_SUBSCRIPTION) sniffed.innerFormat else sniffed.format
        val effectiveText =
            if (sniffed.format == SourceFormat.BASE64_SUBSCRIPTION && sniffed.decodedText.isNotBlank()) {
                sniffed.decodedText
            } else {
                text
            }
        when (effectiveFormat) {
            SourceFormat.QUANTUMULT_X ->
                return parseQuantumultXViaImporter(effectiveText, hint)
            SourceFormat.SHADOWROCKET_INI ->
                return parseViaImporter(
                    ResourceKind.SHADOWROCKET_CONF, ShadowrocketImporter(), "ShadowrocketImporter",
                    effectiveText, hint,
                )
            SourceFormat.STASH_YAML ->
                return parseViaImporter(
                    ResourceKind.STASH_YAML, StashImporter(), "StashImporter", effectiveText, hint,
                )
            SourceFormat.SING_BOX_JSON ->
                return parseViaImporter(
                    ResourceKind.SING_BOX_JSON, SingBoxImporter(), "SingBoxImporter", effectiveText, hint,
                )
            else -> Unit // 其余格式走下方既有分支，行为不变。
        }

        val sections = sectionNames(text)
        val hasFullConfSection = sections.any {
            it in setOf("proxy", "proxy group", "remote proxy", "remote rule", "remote filter", "proxy chain", "remote script")
        }
        val hasGeneralWithProxy = "general" in sections && ("proxy" in sections || "proxy group" in sections || "rule" in sections)
        // Surge 模块判定：.sgmodule 扩展名，或含 Surge 特有的 Map Local / URL Rewrite / Header Rewrite / Body Rewrite 段
        // （[Script] / [MITM] 在 Loon 插件里同样存在，不能作为 Surge 判据）
        val isSurgeHint = lowerHint.endsWith(".sgmodule") || sections.any {
            it in setOf("map local", "url rewrite", "header rewrite", "body rewrite")
        }

        // 1) 完整 Loon / Surge .conf：含完整配置段、或 [General] + 节点/策略组/规则段，
        //    或带 Surge 特征的 [General] 片段（见 isSurgeConf）。必须排在插件 / 模块之前，
        //    否则含 [URL Rewrite] 等段的 Surge 配置会被误判为 Surge 模块。
        val surgeConf = isSurgeConf(text, sections, lowerHint)
        val pluginish = sections.any {
            it in setOf("rule", "host", "rewrite", "script", "mitm", "map local", "plugin", "url rewrite", "header rewrite", "body rewrite")
        }
        if (LoonConfConverter.isLoonConf(text) && !looksLikeClashYaml(text) &&
            !(pluginish && !hasFullConfSection && !hasGeneralWithProxy && !surgeConf)
        ) {
            val kind = if (surgeConf) ResourceKind.SURGE_CONF else ResourceKind.LOON_CONF
            // 用转换报告的真实计数填充预览（节点 / 策略组 / 规则等），避免预览误报「没有可导入的条目」
            val report = runCatching { LoonConfConverter.convert(text, hint).report }.getOrNull()
            val summary = report?.let {
                FullConfigSummary(
                    proxies = it.convertedProxies,
                    providers = it.convertedProviders,
                    filters = it.convertedFilters,
                    groups = it.convertedGroups,
                    // convertedRules 恒含转换器追加的 MATCH 兜底：无 FINAL 时扣掉自动追加的那条，
                    // 避免只有 [General] 的空配置也被算作有 1 条规则；有 FINAL 时它本身就是真实条目。
                    rules = (it.convertedRules - 1).coerceAtLeast(0) + if (hasFinalRule(text)) 1 else 0,
                    ruleProviders = it.convertedRuleProviders,
                    hosts = it.convertedHosts,
                    dnsPolicies = it.convertedDnsPolicies,
                )
            }
            return ParsedResource(
                kind = kind,
                sourceName = hint,
                notes = listOf("完整 ${kind.label} 会由 LoonConfConverter 转换为 mihomo YAML 后保存为配置档案"),
                fullConfigSummary = summary,
            )
        }

        // 2) Loon 插件 / Surge 模块（不含完整配置段）
        if (pluginish && !hasFullConfSection && !hasGeneralWithProxy) {
            val kind = if (isSurgeHint || lowerHint.endsWith(".sgmodule")) ResourceKind.SURGE_MODULE else ResourceKind.LOON_PLUGIN
            return parsePluginOrModule(text, kind, hint, sections)
        }

        // 3) Clash / Mihomo YAML
        if (looksLikeClashYaml(text)) {
            val nodes = parseClashProxies(text)
            val skipped = ArrayList<String>()
            return ParsedResource(
                kind = ResourceKind.CLASH_YAML,
                sourceName = hint,
                proxies = nodes.filter { it.unsupportedReason.isBlank() },
                skippedProxies = nodes.filter { it.unsupportedReason.isNotBlank() }
                    .map { "${it.name}（${it.unsupportedReason}）" },
                notes = listOf("完整 Clash YAML 可直接作为配置档案启用；解析出的 ${nodes.size} 个节点也可同步到节点列表"),
                fullConfigSummary = clashSummary(text, nodes.count { it.unsupportedReason.isBlank() }),
            )
        }

        // 4) SIP008 JSON
        if (looksLikeSip008(text)) {
            return parseSip008(text, hint)
        }

        // 5) Base64 编码的 URI 列表（单行 / 换行折叠 / URL-safe / 缺补位都容错）
        val decoded = tryDecodeBase64(text)
        if (decoded != null && looksLikeUriList(decoded)) {
            return parseUriList(decoded, hint, ResourceKind.V2RAY_BASE64)
        }

        // 6) 纯文本 URI 列表
        if (looksLikeUriList(text)) {
            return parseUriList(text, hint, ResourceKind.URI_LIST)
        }

        // 7) Quantumult X 节点行
        if (looksLikeQuantumultX(text)) {
            return parseQuantumultX(text, hint)
        }

        // 8) Loon / Surge [Proxy] 节点行（无段头的裸节点行）
        if (looksLikeProxyLines(text)) {
            return parseLoonProxyLines(text, hint)
        }

        // 9) 纯规则集 .list
        val ruleLike = text.lineSequence().count { isRuleLineCandidate(it) }
        val nonComment = text.lineSequence().count { it.isNotBlank() && !it.trimStart().startsWith("#") }
        if (ruleLike > 0 && ruleLike * 2 >= nonComment.coerceAtLeast(1)) {
            return parseRuleList(text, hint)
        }

        return ParsedResource(ResourceKind.UNKNOWN, sourceName = hint, unknownLines = text.lineSequence().take(5).toList())
    }

    /**
     * 判断完整 .conf 是否为 Surge 配置（与 Loon .conf 区分识别标题）。
     *
     * 按独有特征计分比较：Surge 独有键（loglevel / bypass-system /
     * allow-wifi-access / internet-test-url / proxy-test-url）、独有段
     * （[URL Rewrite] / [Header Rewrite] / [Body Rewrite] / [Map Local]）与
     * %APPEND% 记 Surge 分；Loon 独有段（[Rewrite] / [Plugin] /
     * [Remote Proxy] / [Remote Filter]）与 resource-parser 键记 Loon 分。
     * dns-server / skip-proxy 是两家共用键，权重为零，不参与判定——
     * Surge 配置带上这两项也不能被误判为 Loon。Surge 分严格大于 Loon 分
     * 且具备完整配置上下文（[General] 或 [Proxy] / [Proxy Group] 段）时
     * 判为 Surge；文件名含 surge 的 .conf 且无 Loon 独有特征时也判为 Surge。
     * .sgmodule / .lpx / .plugin 是模块 / 插件扩展名，不判为完整配置。
     * 无任何区分特征的 .conf 仍按 Loon 显示（两家语法高度重叠，无法可靠区分）。
     */
    private fun isSurgeConf(text: String, sections: List<String>, lowerHint: String): Boolean {
        if (lowerHint.endsWith(".sgmodule") || lowerHint.endsWith(".lpx") || lowerHint.endsWith(".plugin")) return false
        val sectionSet = sections.toSet()
        val surgeScore = sectionSet.count {
            it in setOf("url rewrite", "header rewrite", "body rewrite", "map local")
        } + listOf("loglevel", "bypass-system", "allow-wifi-access", "internet-test-url", "proxy-test-url")
            .count { key -> Regex("(?im)^\\s*$key\\s*=").containsMatchIn(text) } +
            if ("%APPEND%" in text) 1 else 0
        val loonScore = sectionSet.count {
            it in setOf("rewrite", "plugin", "remote proxy", "remote filter")
        } + if (Regex("(?im)^\\s*resource-parser\\s*=").containsMatchIn(text)) 1 else 0
        val hasConfContext = "general" in sectionSet || "proxy" in sectionSet || "proxy group" in sectionSet
        if (hasConfContext && surgeScore > loonScore) return true
        if (loonScore > 0) return false
        return lowerHint.endsWith(".conf") && lowerHint.contains("surge")
    }

    /** .conf 的 [Rule] 段是否含 FINAL / MATCH 兜底规则（真实条目，而非转换器自动追加）。 */
    private fun hasFinalRule(text: String): Boolean {
        var inRule = false
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            val section = Regex("^\\[([^\\]]+)]$").find(line)
            if (section != null) {
                inRule = section.groupValues[1].trim().lowercase(Locale.US) == "rule"
                continue
            }
            if (!inRule || line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val type = line.substringBefore(',').trim().uppercase(Locale.US)
            if (type == "FINAL" || type == "MATCH") return true
        }
        return false
    }

    /** Clash YAML 顶层段条目计数（块风格列表项 + 非空流风格至少计 1），供完整配置预览使用。 */
    private fun clashSummary(text: String, proxyCount: Int): FullConfigSummary {
        var groups = 0
        var rules = 0
        var providers = 0
        var ruleProviders = 0
        var hosts = 0
        var current = ""
        var entryIndent = -1
        val topKey = Regex("^([A-Za-z][A-Za-z0-9_-]*)\\s*:(.*)$")
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trimEnd()
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val top = if (!line.first().isWhitespace()) topKey.find(line) else null
            if (top != null) {
                current = top.groupValues[1].lowercase(Locale.US)
                entryIndent = -1
                val inline = top.groupValues[2].trim()
                // 流风格非空值（如 rules: [MATCH,DIRECT]）至少有 1 条，避免预览误报为空
                if (inline.isNotEmpty() && inline != "[]" && inline != "{}") {
                    when (current) {
                        "proxy-groups" -> groups = maxOf(groups, 1)
                        "rules" -> rules = maxOf(rules, 1)
                        "proxy-providers" -> providers = maxOf(providers, 1)
                        "rule-providers" -> ruleProviders = maxOf(ruleProviders, 1)
                        "hosts" -> hosts = maxOf(hosts, 1)
                    }
                }
                continue
            }
            val trimmed = line.trimStart()
            // 只数段内首个条目的缩进层级，嵌套列表（如策略组内的 proxies）不重复计数
            val indent = line.length - trimmed.length
            if (entryIndent < 0) entryIndent = indent
            if (indent != entryIndent) continue
            when (current) {
                "proxy-groups" -> if (trimmed.startsWith("- ") || trimmed == "-") groups++
                "rules" -> if (trimmed.startsWith("- ") || trimmed == "-") rules++
                "proxy-providers" -> if (Regex("^[A-Za-z0-9_\"'][^:]*:\\s*$").matches(trimmed)) providers++
                "rule-providers" -> if (Regex("^[A-Za-z0-9_\"'][^:]*:\\s*$").matches(trimmed)) ruleProviders++
                "hosts" -> if (trimmed.contains(':')) hosts++
            }
        }
        return FullConfigSummary(
            proxies = proxyCount,
            providers = providers,
            groups = groups,
            rules = rules,
            ruleProviders = ruleProviders,
            hosts = hosts,
        )
    }

    // ============================================================ 节点解析

    /** 把解析出的节点转换为 [NodeItem]（id 由调用方覆盖，如写入订阅时用真实 uid）。 */
    fun toNodeItems(resource: ParsedResource, idPrefix: String = "imp"): List<NodeItem> =
        resource.proxies.mapIndexed { idx, p ->
            val id = "${idPrefix}_${idx + 1}"
            UriParser.toNodeItem(p, id, UriParser.estimateLatency(p.code, p.name)).copy(
                source = "local",
                subId = "",
                builtin = false,
                policy = "",
            )
        }

    /** 解码 Base64（标准 / URL-safe / 缺 `=` 补位 / 含空白）且结果像文本时返回解码结果，否则 null。 */
    fun tryDecodeBase64(input: String): String? {
        val cleaned = input.trim().replace(Regex("\\s+"), "")
        if (cleaned.length < 16) return null
        if (!Regex("^[A-Za-z0-9+/=_-]+$").matches(cleaned)) return null
        var s = cleaned.replace('-', '+').replace('_', '/').trimEnd('=')
        while (s.length % 4 != 0) s += "="
        val bytes = runCatching { Base64.getDecoder().decode(s) }.getOrNull() ?: return null
        val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull() ?: return null
        // 只接受看起来是 URI 列表 / JSON 的解码结果，避免把随机文本误判
        val printable = text.all { it == '\n' || it == '\r' || it == '\t' || it.code in 32..126 || it.code > 127 }
        if (!printable) return null
        return if (text.contains("://") || text.contains("\"servers\"")) text else null
    }

    private fun hasUriScheme(line: String): Boolean {
        val m = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://").find(line.trim()) ?: return false
        return m.groupValues[1].lowercase(Locale.US) in URI_SCHEMES
    }

    private fun looksLikeUriList(text: String): Boolean =
        text.lineSequence().any { hasUriScheme(it) }

    private fun parseUriList(text: String, hint: String, kind: ResourceKind): ParsedResource {
        val uriLines = ArrayList<String>()
        val unknown = ArrayList<String>()
        var expandedBase64Block = false
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
            when {
                hasUriScheme(line) -> uriLines.add(line)
                else -> {
                    // WIRE-122 混合导入：明文 URI 行之间夹 Base64 订阅块时展开一层，
                    // 与 UriImporter 的逐行收集一致，而不是把该行当未知行丢弃。
                    val decoded = tryDecodeBase64(line)
                    if (decoded != null && looksLikeUriList(decoded)) {
                        expandedBase64Block = true
                        decoded.lineSequence().map { it.trim() }
                            .filter { it.isNotEmpty() && !it.startsWith("#") }
                            .forEach { inner ->
                                if (hasUriScheme(inner)) uriLines.add(inner) else unknown.add(inner.take(60))
                            }
                    } else {
                        unknown.add(line.take(60))
                    }
                }
            }
        }
        // WIRE-122：必须走 UriParser.parseLines 的重名去重（name 2 / name 3），
        // 逐行 parseLine 会保留同名节点，导出 YAML 后 mihomo -t 报 duplicate name。
        val nodes = ArrayList<UriParser.ParsedUriNode>()
        val skipped = ArrayList<String>()
        UriParser.parseLines(uriLines.joinToString("\n")).forEachIndexed { idx, res ->
            val node = res.node
            if (res.ok && node != null) {
                nodes.add(node)
            } else {
                skipped.add("${res.error}：${uriLines.getOrNull(idx).orEmpty().take(40)}…")
            }
        }
        val deduped = dedupeNodeNames(nodes)
        val notes = ArrayList<String>()
        if (kind == ResourceKind.V2RAY_BASE64) notes.add("已自动解码 Base64（支持 URL-safe / 缺 = / 换行折叠）")
        if (expandedBase64Block) notes.add("已展开混合输入中的 Base64 订阅块")
        deduped.second.forEach { notes.add(it) }
        return ParsedResource(
            kind = kind,
            sourceName = hint,
            proxies = deduped.first,
            skippedProxies = skipped,
            unknownLines = unknown,
            notes = notes,
        )
    }

    /**
     * 节点重名确定性改名为 `name 2`、`name 3`…；默认组名与 mihomo 内置
     * 策略名预先占用，同名节点同样改名。返回改名后的节点与改名说明。
     */
    private fun dedupeNodeNames(
        nodes: List<UriParser.ParsedUriNode>,
    ): Pair<List<UriParser.ParsedUriNode>, List<String>> {
        val used = HashSet(RESERVED_NODE_NAMES)
        val renames = ArrayList<String>()
        val out = nodes.map { node ->
            if (used.add(node.name)) {
                node
            } else {
                var suffix = 2
                var candidate = "${node.name} $suffix"
                while (!used.add(candidate)) {
                    suffix++
                    candidate = "${node.name} $suffix"
                }
                renames.add("节点重名「${node.name}」已改名为「$candidate」")
                node.copy(name = candidate)
            }
        }
        return out to renames
    }

    // ------------------------------------------------------------ SIP008 JSON

    private fun looksLikeSip008(text: String): Boolean {
        val t = text.trim()
        if (!t.startsWith("{")) return false
        return t.contains("\"servers\"") && t.contains("\"server\"")
    }

    private fun parseSip008(text: String, hint: String): ParsedResource {
        val nodes = ArrayList<UriParser.ParsedUriNode>()
        val skipped = ArrayList<String>()
        val notes = ArrayList<String>()
        runCatching {
            val root = Json.parseToJsonElement(text.trim()).jsonObject
            val servers = root["servers"]?.jsonArray ?: JsonArray(emptyList())
            servers.forEachIndexed { idx, el ->
                val o = el.jsonObject
                val server = o.str("server")
                val port = o.str("server_port")
                val method = o.str("method")
                val password = o.str("password")
                val remarks = o.str("remarks").ifBlank { "SIP008-${idx + 1}" }
                val plugin = o.str("plugin")
                val pluginOpts = o.str("plugin_opts")
                if (server.isBlank() || port.isBlank()) {
                    skipped.add("$remarks（缺少 server / server_port）")
                    return@forEachIndexed
                }
                if (plugin.isNotBlank()) {
                    notes.add("$remarks 带 SIP008 plugin=$plugin（${pluginOpts.take(30)}），mihomo 节点未导出插件参数")
                }
                nodes.add(
                    UriParser.ParsedUriNode(
                        name = remarks,
                        code = UriParser.guessCode(remarks),
                        proto = "Shadowsocks",
                        host = "$server:$port",
                        cipher = method,
                        password = password,
                    )
                )
            }
        }.onFailure { e ->
            notes.add("SIP008 JSON 解析失败：${e.message ?: e.javaClass.simpleName}")
        }
        return ParsedResource(
            kind = ResourceKind.SIP008,
            sourceName = hint,
            proxies = nodes,
            skippedProxies = skipped,
            notes = notes,
        )
    }

    private fun JsonObject.str(key: String): String {
        val el = this[key] ?: return ""
        return when (el) {
            is JsonPrimitive -> el.contentOrNull ?: ""
            else -> el.toString()
        }
    }

    // ------------------------------------------------------------ Clash YAML proxies

    /**
     * 解析 Clash / Mihomo YAML 的 `proxies:` 列表（不需要完整 YAML 库）：
     * 支持块风格（`- name: X` + 子键）与单行流风格（`- {name: X, type: ss, …}`）、
     * 以及 `ws-opts` / `headers` / `grpc-opts` / `reality-opts` 一层嵌套。
     */
    fun parseClashProxies(yaml: String): List<UriParser.ParsedUriNode> {
        val lines = normalize(yaml).split('\n')
        val start = lines.indexOfFirst { Regex("^proxies\\s*:").containsMatchIn(it) }
        if (start < 0) return emptyList()
        val tailAfterColon = lines[start].substringAfter(':', "").trim()
        if (tailAfterColon.startsWith("[") && tailAfterColon.endsWith("]")) {
            // 流式顶层列表：proxies: [{name: …}, {name: …}] —— 极少数来源，拆开后按单行对象解析
            return splitFlowItems(tailAfterColon).mapNotNull { parseFlowObject(it) }
        }
        // 收集 proxies 区块的原始行（直到下一个顶层键）
        val block = ArrayList<String>()
        for (i in start + 1 until lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                block.add(line)
                continue
            }
            val indent = line.indexOfFirst { it != ' ' && it != '\t' }
            val isTopLevelKey = indent == 0 && !trimmed.startsWith("-")
            if (isTopLevelKey) break
            block.add(line)
        }
        // 切分成单个节点块
        val itemBlocks = ArrayList<List<String>>()
        var current: ArrayList<String>? = null
        var itemIndent = -1
        for (line in block) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = line.indexOfFirst { it != ' ' && it != '\t' }
            val isDash = trimmed == "-" || trimmed.startsWith("- ")
            if (isDash && (itemIndent < 0 || indent <= itemIndent)) {
                itemIndent = indent
                current = ArrayList()
                itemBlocks.add(current)
                current!!.add(line)
            } else if (current != null) {
                current!!.add(line)
            }
        }
        return itemBlocks.mapNotNull { parseClashItem(it) }
    }

    private fun splitFlowItems(raw: String): List<String> {
        val inner = raw.trim().removePrefix("[").removeSuffix("]")
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0
        var quote: Char? = null
        for (ch in inner) {
            when {
                quote != null -> {
                    sb.append(ch)
                    if (ch == quote) quote = null
                }
                ch == '"' || ch == '\'' -> {
                    quote = ch
                    sb.append(ch)
                }
                ch == '{' -> {
                    depth++
                    sb.append(ch)
                }
                ch == '}' -> {
                    depth--
                    sb.append(ch)
                }
                ch == ',' && depth == 0 -> {
                    if (sb.isNotBlank()) out.add(sb.toString().trim())
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotBlank()) out.add(sb.toString().trim())
        return out
    }

    private fun parseClashItem(itemLines: List<String>): UriParser.ParsedUriNode? {
        val first = itemLines.first().trim().removePrefix("-").trim()
        val kv = LinkedHashMap<String, String>()
        if (first.startsWith("{")) {
            return parseFlowObject(first)
        }
        // 第一行的 name: xxx（或其它键）
        Regex("^([A-Za-z0-9_.-]+)\\s*:\\s*(.*)$").find(first)?.let { m ->
            kv[m.groupValues[1].lowercase(Locale.US)] = unquote(m.groupValues[2])
        }
        // 后续行的嵌套键
        val stack = ArrayList<Pair<Int, String>>() // (indent, key)
        for (idx in 1 until itemLines.size) {
            val raw = itemLines[idx]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = raw.indexOfFirst { it != ' ' && it != '\t' }
            val m = Regex("^([A-Za-z0-9_.-]+)\\s*:\\s*(.*)$").find(trimmed)
            if (m == null) {
                // 列表子项（如 alpn: 下的 - h2）—— 忽略
                continue
            }
            val key = m.groupValues[1].lowercase(Locale.US)
            var value = m.groupValues[2].trim()
            while (stack.isNotEmpty() && stack.last().first >= indent) stack.removeAt(stack.size - 1)
            val path = (stack.map { it.second } + key).joinToString(".")
            if (value.isEmpty()) {
                stack.add(indent to key)
                continue
            }
            // 行内列表 / 注释
            if (value.startsWith("\"") && value.endsWith("\"") && value.length >= 2) value = value.substring(1, value.length - 1)
            else if (value.startsWith("'") && value.endsWith("'") && value.length >= 2) value = value.substring(1, value.length - 1)
            kv[path] = value.replace("\\\"", "\"")
        }
        return mapClashKvToNode(kv)
    }

    private fun parseFlowObject(raw: String): UriParser.ParsedUriNode? {
        val inner = raw.trim().removePrefix("{").removeSuffix("}")
        val kv = LinkedHashMap<String, String>()
        // 顶层逗号分割（尊重引号 / 嵌套括号）
        val parts = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0
        var quote: Char? = null
        for (ch in inner) {
            when {
                quote != null -> {
                    sb.append(ch)
                    if (ch == quote) quote = null
                }
                ch == '"' || ch == '\'' -> {
                    quote = ch
                    sb.append(ch)
                }
                ch == '{' || ch == '[' -> {
                    depth++
                    sb.append(ch)
                }
                ch == '}' || ch == ']' -> {
                    depth--
                    sb.append(ch)
                }
                ch == ',' && depth == 0 -> {
                    parts.add(sb.toString())
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotBlank()) parts.add(sb.toString())
        parts.forEach { part ->
            val ix = part.indexOf(':')
            if (ix <= 0) return@forEach
            val k = part.substring(0, ix).trim().trim('"', '\'').lowercase(Locale.US)
            var v = part.substring(ix + 1).trim()
            if ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'"))) {
                if (v.length >= 2) v = v.substring(1, v.length - 1)
            }
            kv[k] = v
        }
        return mapClashKvToNode(kv)
    }

    private fun mapClashKvToNode(kv: Map<String, String>): UriParser.ParsedUriNode? {
        val name = kv["name"].orEmpty().ifBlank { kv["servername"].orEmpty() }
        val type = kv["type"].orEmpty().lowercase(Locale.US)
        if (type.isBlank()) return null
        val server = kv["server"].orEmpty()
        val port = kv["port"].orEmpty()
        val host = if (server.contains(':') && !server.contains(']') && server.count { it == ':' } > 1) "[$server]:$port" else "$server:$port"
        val network = kv["network"].orEmpty().lowercase(Locale.US).ifBlank { "tcp" }
        val wsPath = kv["ws-opts.path"].orEmpty().ifBlank { kv["ws-path"].orEmpty() }
        val wsHost = kv["ws-opts.headers.host"].orEmpty().ifBlank { kv["ws-headers.host"].orEmpty() }
        val grpcName = kv["grpc-opts.grpc-service-name"].orEmpty()
        val tlsFlag = kv["tls"].orEmpty().lowercase(Locale.US) == "true"
        val isTlsProto = type in setOf("trojan", "hysteria2", "hysteria", "anytls", "tuic")
        val sni = kv["sni"].orEmpty().ifBlank { kv["servername"].orEmpty() }
        val alpn = kv["alpn"].orEmpty().trim().removePrefix("[").removeSuffix("]").replace("\"", "").replace("'", "")
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")
        val nodeName = name.ifBlank { "${type.uppercase(Locale.US)} ${server.ifBlank { "node" }}" }
        val unsupported = if (type !in EXPORTABLE_TYPES) "类型 $type 暂不支持导出为 mihomo 节点" else ""
        return UriParser.ParsedUriNode(
            name = nodeName,
            code = UriParser.guessCode(nodeName),
            proto = clashProtoName(type),
            host = host,
            sni = sni,
            alpn = alpn,
            mport = kv["ports"].orEmpty(),
            hopInterval = kv["hop-interval"].orEmpty(),
            pinSHA256 = kv["fingerprint"].orEmpty(),
            uuid = kv["uuid"].orEmpty(),
            password = kv["password"].orEmpty(),
            cipher = kv["cipher"].orEmpty(),
            transport = if (network == "ws" || network == "grpc" || network == "http" || network == "h2") network else "tcp",
            wsPath = if (network == "grpc") grpcName else wsPath,
            wsHost = wsHost,
            flow = kv["flow"].orEmpty(),
            realityPublicKey = kv["reality-opts.public-key"].orEmpty(),
            realityShortId = kv["reality-opts.short-id"].orEmpty(),
            tls = tlsFlag || isTlsProto,
            obfsPassword = kv["obfs-password"].orEmpty(),
            skipCert = kv["skip-cert-verify"].orEmpty().lowercase(Locale.US) == "true",
            udp = kv["udp"].orEmpty().lowercase(Locale.US) != "false",
            unsupportedReason = unsupported,
        )
    }

    private fun clashProtoName(type: String): String = when (type) {
        "ss" -> "Shadowsocks"
        "ssr" -> "ShadowsocksR"
        "vmess" -> "VMess"
        "vless" -> "VLESS"
        "trojan" -> "Trojan"
        "hysteria2" -> "Hysteria2"
        "hysteria" -> "Hysteria"
        "anytls" -> "AnyTLS"
        "socks5" -> "SOCKS5"
        "http" -> "HTTP"
        "snell" -> "Snell"
        "tuic" -> "Tuic"
        "wireguard" -> "WireGuard"
        "mieru" -> "Mieru"
        else -> type
    }

    private fun unquote(v: String): String {
        var s = v.trim()
        if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
            if (s.length >= 2) s = s.substring(1, s.length - 1)
        }
        return s
    }

    // ------------------------------------------------------------ Loon / Surge [Proxy] 节点行

    private val PROXY_LINE_RE = Regex(
        "(?i)^[^#=\\[].+?=\\s*(ShadowsocksR?|VMess|VLESS|Trojan|Hysteria2|Hysteria|HTTP|HTTPS|SOCKS5|Snell|AnyTLS|WireGuard|Tuic)\\s*,"
    )

    private fun looksLikeProxyLines(text: String): Boolean =
        text.lineSequence().count { PROXY_LINE_RE.containsMatchIn(it.trim()) } >= 1

    private fun parseLoonProxyLines(text: String, hint: String): ParsedResource {
        val body = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith(";") }
            .filter { PROXY_LINE_RE.containsMatchIn(it) }.joinToString("\n")
        val conf = "[General]\nproxy-test-url = http://www.gstatic.com/generate_204\n\n[Proxy]\n$body\n"
        val res = runCatching { LoonConfConverter.convert(conf, hint) }.getOrNull()
        if (res == null) {
            return ParsedResource(ResourceKind.LOON_SURGE_PROXY, sourceName = hint, notes = listOf("Loon / Surge [Proxy] 节点行转换失败"))
        }
        val parsed = parseClashProxies(res.yaml)
        return ParsedResource(
            kind = ResourceKind.LOON_SURGE_PROXY,
            sourceName = hint,
            proxies = parsed.filter { it.unsupportedReason.isBlank() },
            skippedProxies = parsed.filter { it.unsupportedReason.isNotBlank() }.map { "${it.name}（${it.unsupportedReason}）" },
            notes = listOf("经 LoonConfConverter 转换为 Clash proxies 后解析（${parsed.size} 个节点）"),
        )
    }

    // ------------------------------------------------------------ 四种新格式：Importer 接线（PARSE-130）

    /**
     * Quantumult X 优先经 [QuantumultXImporter] 导入；导入器尚未建模的
     * hysteria2 / hy2 裸节点行（导入结果为空）回落既有节点行解析，
     * 避免新接线反而丢掉旧入口能解析的节点。
     */
    private fun parseQuantumultXViaImporter(text: String, hint: String): ParsedResource {
        val parsed = parseViaImporter(
            ResourceKind.QUANTUMULT_X, QuantumultXImporter(), "QuantumultXImporter", text, hint,
        )
        if (parsed.convertedYaml.isNotBlank() || parsed.proxies.isNotEmpty()) return parsed
        if (looksLikeQuantumultX(text)) {
            val legacy = parseQuantumultX(text, hint)
            if (legacy.proxies.isNotEmpty()) {
                return legacy.copy(
                    notes = legacy.notes + "QuantumultXImporter 未产出节点，已回落节点行解析（hysteria2 等）",
                )
            }
        }
        return parsed
    }

    /**
     * 调用对应 ConfigImporter 把源文本解析为 IR，再由 MihomoAdapter 渲染为
     * mihomo YAML 存入 [ParsedResource.convertedYaml]；预览计数取 IR 的
     * 真实条目数，转换损失与校验问题写入 notes（不静默丢弃）。
     * 导入失败时仍返回准确的 kind 标题与失败原因，importableCount 为 0，
     * 预览按钮保持禁用，而不是误报成其它格式。
     */
    private fun parseViaImporter(
        kind: ResourceKind,
        importer: ConfigImporter,
        importerName: String,
        text: String,
        hint: String,
    ): ParsedResource {
        val result = runCatching {
            importer.importConfig(text, ImportOptions(sourceName = hint))
        }.getOrElse { e ->
            return ParsedResource(
                kind = kind,
                sourceName = hint,
                notes = listOf("$importerName 导入失败：${e.message ?: e.javaClass.simpleName}"),
            )
        }
        val config = result.config
        if (config == null) {
            val errors = result.validation.errors.map { it.message }.ifEmpty {
                listOf("$importerName 未能导入任何条目")
            }
            return ParsedResource(
                kind = kind,
                sourceName = hint,
                notes = errors + lossNotes(result.lossReport.items.map { it.reason }),
            )
        }
        val rendered = runCatching { MihomoAdapter().render(config) }.getOrNull()
        val yaml = rendered?.content.orEmpty()
        val notes = ArrayList<String>()
        notes.add("经 $importerName 导入并由 MihomoAdapter 渲染为 mihomo YAML")
        result.validation.warnings.forEach { notes.add(it.message) }
        if (yaml.isBlank()) {
            val renderErrors = rendered?.validation?.errors?.map { it.message }.orEmpty()
            notes.addAll(renderErrors.ifEmpty { listOf("转换后 YAML 为空，未产出可导入配置") })
        }
        notes.addAll(
            lossNotes(
                result.lossReport.items.map { "${it.sourceItem}：${it.reason}" } +
                    rendered?.lossReport?.items.orEmpty().map { "${it.sourceItem}：${it.reason}" },
            ),
        )
        val proxies = ArrayList<UriParser.ParsedUriNode>()
        val skipped = ArrayList<String>()
        for (spec in config.proxies) {
            val node = spec.toParsedUriNode()
            when {
                node != null -> proxies.add(node)
                spec is ProxySpec.BuiltIn -> Unit // DIRECT / REJECT 等内置策略不算节点
                else -> skipped.add("${spec.name}（${spec.type} 已写入转换后 YAML，节点列表暂不单独展示）")
            }
        }
        return ParsedResource(
            kind = kind,
            sourceName = hint,
            rules = config.rules.map { rule ->
                ParsedRule(
                    type = rule.type,
                    value = rule.payload,
                    policy = rule.policy,
                    noResolve = rule.options.any { it.equals("no-resolve", ignoreCase = true) },
                )
            },
            hosts = config.dns.hosts.entries.map { it.key to it.value },
            proxies = proxies,
            skippedProxies = skipped,
            notes = notes,
            fullConfigSummary = importerSummary(config),
            convertedYaml = yaml,
        )
    }

    /** 转换损失备注：最多展开前 6 条，其余汇总计数，避免预览被刷屏。 */
    private fun lossNotes(reasons: List<String>): List<String> {
        val distinct = reasons.filter { it.isNotBlank() }.distinct()
        if (distinct.isEmpty()) return emptyList()
        val shown = distinct.take(6).map { "转换提醒：$it" }
        return if (distinct.size > shown.size) {
            shown + "转换提醒：其余 ${distinct.size - shown.size} 条未在此展开"
        } else {
            shown
        }
    }

    /** IR 真实计数（节点不含内置策略），供预览与导入按钮判定。 */
    private fun importerSummary(config: QingyuConfig): FullConfigSummary = FullConfigSummary(
        proxies = config.proxies.count { it !is ProxySpec.BuiltIn },
        providers = config.proxyProviders.size,
        groups = config.proxyGroups.size,
        rules = config.rules.size,
        ruleProviders = config.ruleSets.size,
        hosts = config.dns.hosts.size,
        dnsPolicies = config.dns.nameserverPolicy.size,
    )

    /** IR 节点映射为预览 / 节点列表用的 [UriParser.ParsedUriNode]；未建模类型返回 null。 */
    private fun ProxySpec.toParsedUriNode(): UriParser.ParsedUriNode? = when (this) {
        is ProxySpec.Shadowsocks -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "Shadowsocks",
            host = "$server:$port", cipher = cipher, password = password,
            plugin = plugin, pluginOpts = pluginOpts, udp = udp,
        )
        is ProxySpec.Vmess -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "VMess",
            host = "$server:$port", uuid = uuid, cipher = cipher,
            transport = transport.network.ifBlank { "tcp" },
            wsPath = transport.path.ifBlank { transport.serviceName },
            wsHost = transport.host.ifBlank { transport.headers["Host"].orEmpty() },
            tls = tls.enabled, sni = tls.serverName, alpn = tls.alpn.joinToString(","),
            skipCert = tls.skipCertVerify, udp = udp,
        )
        is ProxySpec.Vless -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "VLESS",
            host = "$server:$port", uuid = uuid, flow = flow,
            transport = transport.network.ifBlank { "tcp" },
            wsPath = transport.path.ifBlank { transport.serviceName },
            wsHost = transport.host.ifBlank { transport.headers["Host"].orEmpty() },
            tls = tls.enabled, sni = tls.serverName, alpn = tls.alpn.joinToString(","),
            realityPublicKey = tls.realityPublicKey, realityShortId = tls.realityShortId,
            skipCert = tls.skipCertVerify, udp = udp,
        )
        is ProxySpec.Trojan -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "Trojan",
            host = "$server:$port", password = password,
            transport = transport.network.ifBlank { "tcp" },
            wsPath = transport.path.ifBlank { transport.serviceName },
            wsHost = transport.host.ifBlank { transport.headers["Host"].orEmpty() },
            tls = true, sni = tls.serverName, alpn = tls.alpn.joinToString(","),
            skipCert = tls.skipCertVerify, udp = udp,
        )
        is ProxySpec.Hysteria2 -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "Hysteria2",
            host = "$server:$port", password = password, mport = ports,
            hopInterval = if (hopIntervalSeconds > 0) hopIntervalSeconds.toString() else "",
            obfsPassword = obfsPassword, tls = true, sni = tls.serverName,
            alpn = tls.alpn.joinToString(","), skipCert = tls.skipCertVerify,
        )
        is ProxySpec.Tuic -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "Tuic",
            host = "$server:$port", uuid = uuid, password = password,
            tuicCongestion = congestionControl, tuicUdpRelayMode = udpRelayMode,
            tls = true, sni = tls.serverName, alpn = tls.alpn.joinToString(","),
            skipCert = tls.skipCertVerify,
        )
        is ProxySpec.Socks5 -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "SOCKS5",
            host = "$server:$port", username = username, password = password,
            tls = tls.enabled, sni = tls.serverName, skipCert = tls.skipCertVerify, udp = udp,
        )
        is ProxySpec.Http -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "HTTP",
            host = "$server:$port", username = username, password = password,
            tls = tls.enabled, sni = tls.serverName, skipCert = tls.skipCertVerify,
        )
        is ProxySpec.AnyTls -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "AnyTLS",
            host = "$server:$port", password = password,
            tls = tls.enabled, sni = tls.serverName, alpn = tls.alpn.joinToString(","),
            skipCert = tls.skipCertVerify, udp = udp,
        )
        is ProxySpec.ShadowsocksR -> UriParser.ParsedUriNode(
            name = name, code = UriParser.guessCode(name), proto = "ShadowsocksR",
            host = "$server:$port", cipher = cipher, password = password, udp = udp,
        )
        is ProxySpec.WireGuard, is ProxySpec.Hysteria, is ProxySpec.Snell,
        is ProxySpec.BuiltIn, is ProxySpec.Unknown -> null
    }

    // ------------------------------------------------------------ Quantumult X 节点行

    private val QX_KEYS = setOf("shadowsocks", "vmess", "trojan", "vless", "hysteria2", "hy2", "socks5", "http")

    private fun looksLikeQuantumultX(text: String): Boolean =
        text.lineSequence().any { line ->
            val t = line.trim()
            val ix = t.indexOf('=')
            ix > 0 && t.substring(0, ix).trim().lowercase(Locale.US) in QX_KEYS && t.substring(ix + 1).contains(",")
        }

    private fun parseQuantumultX(text: String, hint: String): ParsedResource {
        val nodes = ArrayList<UriParser.ParsedUriNode>()
        val skipped = ArrayList<String>()
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith(";") }.forEach { line ->
            val ix = line.indexOf('=')
            if (ix <= 0) return@forEach
            val scheme = line.substring(0, ix).trim().lowercase(Locale.US)
            if (scheme !in QX_KEYS) return@forEach
            val parts = splitCsvRespectQuotes(line.substring(ix + 1)).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) return@forEach
            val hp = parts[0]
            val opts = LinkedHashMap<String, String>()
            parts.drop(1).forEach { p ->
                val kIx = p.indexOf('=')
                if (kIx > 0) opts[p.substring(0, kIx).trim().lowercase(Locale.US)] = unquote(p.substring(kIx + 1).trim())
            }
            val (h, p) = UriParser.splitHostPort(hp)
            if (h.isBlank()) {
                skipped.add("缺少服务器地址：${line.take(40)}…")
                return@forEach
            }
            val tag = opts["tag"].orEmpty().ifBlank {
                val code = UriParser.guessCode(h)
                "$scheme · $h"
            }
            val obfs = opts["obfs"].orEmpty().lowercase(Locale.US)
            val overTls = opts["over-tls"].orEmpty().lowercase(Locale.US) == "true" || obfs == "wss" || obfs == "over-tls"
            val transport = when {
                obfs == "ws" || obfs == "wss" -> "ws"
                obfs == "grpc" -> "grpc"
                else -> "tcp"
            }
            val tlsHost = opts["tls-host"].orEmpty().ifBlank { opts["obfs-host"].orEmpty() }
            when (scheme) {
                "shadowsocks" -> nodes.add(
                    UriParser.ParsedUriNode(
                        name = tag, code = UriParser.guessCode(tag), proto = "Shadowsocks", host = "$h:$p",
                        cipher = opts["method"].orEmpty(), password = opts["password"].orEmpty(),
                        obfsPassword = opts["obfs-password"].orEmpty(),
                    )
                )
                "vmess" -> nodes.add(
                    UriParser.ParsedUriNode(
                        name = tag, code = UriParser.guessCode(tag), proto = "VMess", host = "$h:$p",
                        uuid = opts["password"].orEmpty(), cipher = opts["method"].orEmpty(),
                        transport = transport, wsPath = opts["obfs-uri"].orEmpty().ifBlank { opts["obfs-path"].orEmpty() },
                        wsHost = tlsHost, tls = overTls, sni = tlsHost,
                        skipCert = opts["tls-verification"].orEmpty().lowercase(Locale.US) == "false",
                        udp = opts["udp-relay"].orEmpty().lowercase(Locale.US) != "false",
                    )
                )
                "trojan" -> nodes.add(
                    UriParser.ParsedUriNode(
                        name = tag, code = UriParser.guessCode(tag), proto = "Trojan", host = "$h:$p",
                        password = opts["password"].orEmpty(), transport = transport,
                        wsPath = opts["obfs-uri"].orEmpty(), wsHost = tlsHost, tls = true,
                        sni = tlsHost.ifBlank { h },
                        skipCert = opts["tls-verification"].orEmpty().lowercase(Locale.US) == "false",
                    )
                )
                "vless" -> nodes.add(
                    UriParser.ParsedUriNode(
                        name = tag, code = UriParser.guessCode(tag), proto = "VLESS", host = "$h:$p",
                        uuid = opts["password"].orEmpty(), flow = opts["flow"].orEmpty(),
                        transport = transport, wsPath = opts["obfs-uri"].orEmpty(), wsHost = tlsHost,
                        tls = overTls, sni = tlsHost,
                        realityPublicKey = opts["public-key"].orEmpty(),
                        realityShortId = opts["short-id"].orEmpty(),
                    )
                )
                "hysteria2", "hy2" -> nodes.add(
                    UriParser.ParsedUriNode(
                        name = tag, code = UriParser.guessCode(tag), proto = "Hysteria2", host = "$h:$p",
                        password = opts["password"].orEmpty(), tls = true, sni = tlsHost.ifBlank { h },
                        obfsPassword = opts["obfs-password"].orEmpty(), alpn = opts["alpn"].orEmpty(),
                        skipCert = opts["tls-verification"].orEmpty().lowercase(Locale.US) == "false",
                    )
                )
                else -> skipped.add("Quantumult X $scheme 行暂不支持：${line.take(40)}…")
            }
        }
        return ParsedResource(
            kind = ResourceKind.QUANTUMULT_X,
            sourceName = hint,
            proxies = nodes,
            skippedProxies = skipped,
            notes = listOf("Quantumult X server 行（shadowsocks= / vmess= / trojan= / vless= / hysteria2=）"),
        )
    }

    private fun splitCsvRespectQuotes(raw: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quote: Char? = null
        for (ch in raw) {
            when {
                quote != null -> {
                    if (ch == quote) quote = null else sb.append(ch)
                }
                ch == '"' || ch == '\'' -> quote = ch
                ch == ',' -> {
                    out.add(sb.toString())
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotBlank()) out.add(sb.toString())
        return out
    }

    // ============================================================ 扩展资源：Loon 插件 / Surge 模块

    private fun sectionNames(text: String): List<String> {
        val out = ArrayList<String>()
        text.lineSequence().forEach { line ->
            val m = Regex("^\\s*\\[([^\\]]+)]\\s*$").find(line)
            if (m != null) out.add(m.groupValues[1].trim().lowercase(Locale.US))
        }
        return out
    }

    private fun parsePluginOrModule(
        text: String,
        kind: ResourceKind,
        hint: String,
        sections: List<String>,
    ): ParsedResource {
        val buckets = LinkedHashMap<String, MutableList<String>>()
        var current = ""
        text.lineSequence().forEach { rawLine ->
            val m = Regex("^\\s*\\[([^\\]]+)]\\s*$").find(rawLine)
            if (m != null) {
                current = m.groupValues[1].trim().lowercase(Locale.US)
                buckets.getOrPut(current) { ArrayList() }
                return@forEach
            }
            if (current.isNotEmpty()) buckets[current]!!.add(rawLine)
        }

        val rules = ArrayList<ParsedRule>()
        val skippedRules = ArrayList<String>()
        val hosts = ArrayList<Pair<String, String>>()
        val rewrites = ArrayList<String>()
        val scripts = ArrayList<String>()
        val mitmHosts = ArrayList<String>()
        val mapLocal = ArrayList<String>()
        val unknown = ArrayList<String>()
        val notes = ArrayList<String>()

        // 元数据 [Plugin]
        buckets["plugin"]?.map { it.trim() }?.filter { it.isNotEmpty() && !it.startsWith("#") }?.forEach { line ->
            val ix = line.indexOf('=')
            if (ix > 0) {
                val k = line.substring(0, ix).trim().lowercase(Locale.US)
                if (k == "name" || k == "desc" || k == "author" || k == "version" || k == "homepage") {
                    notes.add("插件信息：$k = ${line.substring(ix + 1).trim()}")
                }
            }
        }

        // [Rule]
        buckets["rule"]?.forEach { rawLine ->
            val line = stripRuleComment(rawLine).trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") || line.startsWith("//")) return@forEach
            val parsed = parseRuleLine(line)
            if (parsed.ok && parsed.rule != null) rules.add(parsed.rule)
            else skippedRules.add("${parsed.error}：${line.take(60)}")
        }

        // [Host]
        buckets["host"]?.forEach { rawLine ->
            val line = stripRuleComment(rawLine).trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return@forEach
            val ix = line.indexOf('=')
            if (ix <= 0) {
                unknown.add("[Host] ${line.take(60)}")
                return@forEach
            }
            val key = line.substring(0, ix).trim()
            val value = line.substring(ix + 1).trim()
            if (looksLikeIpOrHostList(value)) {
                hosts.add(key to value)
            } else {
                // 如 server:https://… / server:system → mihomo hosts 不支持，转 notes（需 DNS 策略）
                notes.add("[Host] $key = $value 不是纯 IP，未写入 hosts（可在 DNS 页配置分流）")
            }
        }

        // 复写 / 重写类段
        listOf("rewrite", "url rewrite", "header rewrite", "body rewrite").forEach { sec ->
            buckets[sec]?.forEach { rawLine ->
                val line = stripRuleComment(rawLine).trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") || line.startsWith("//")) return@forEach
                rewrites.add(line)
            }
        }

        // [Map Local]（Surge，需 MITM）
        buckets["map local"]?.forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            mapLocal.add(line)
        }

        // [Script]
        buckets["script"]?.forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") || line.startsWith("//")) return@forEach
            scripts.add(line)
        }

        // [MITM]
        buckets["mitm"]?.forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val ix = line.indexOf('=')
            val key = (if (ix > 0) line.substring(0, ix) else line).trim().lowercase(Locale.US)
            val value = if (ix > 0) line.substring(ix + 1).trim() else ""
            when (key) {
                "hostname" -> value.split(',', '，', ' ', '\t').map { it.trim() }.filter { it.isNotEmpty() && it != "%APPEND%" }
                    .forEach { mitmHosts.add(it) }
                "password" -> notes.add("[MITM] passphrase 字段仅记录，不导出到 mihomo")
                "skip-server-cert-verify" -> notes.add("[MITM] skip-server-cert-verify=$value")
                "h2" -> notes.add("[MITM] h2=$value")
                else -> if (line.isNotBlank()) notes.add("[MITM] $line".take(80))
            }
        }

        // 其它未识别段
        buckets.forEach { (sec, lines) ->
            if (sec !in setOf("rule", "host", "rewrite", "url rewrite", "header rewrite", "body rewrite", "map local", "script", "mitm", "plugin")) {
                lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.take(3)
                    .forEach { unknown.add("[$sec] ${it.take(60)}") }
            }
            if (sec == "general") {
                lines.map { it.trim() }.filter { it.isNotEmpty() && it.contains('=') && !it.startsWith("#") }
                    .forEach { unknown.add("[General] ${it.take(60)}") }
            }
        }

        return ParsedResource(
            kind = kind,
            sourceName = hint,
            rules = rules,
            skippedRules = skippedRules,
            hosts = hosts,
            mapLocal = mapLocal,
            rewrites = rewrites,
            scripts = scripts,
            mitmHosts = mitmHosts,
            unknownLines = unknown,
            notes = notes,
        )
    }

    private fun looksLikeIpOrHostList(value: String): Boolean {
        val first = value.split(',', ' ').firstOrNull()?.trim().orEmpty().trim('"', '\'')
        if (first.isEmpty()) return false
        if (first.contains('/')) return false
        return Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(first) || Regex("^[0-9a-fA-F:]+$").matches(first) && first.contains(':')
    }

    // ============================================================ 规则集 .list

    private val RULE_TYPE_MAP = mapOf(
        "DOMAIN" to "DOMAIN",
        "DOMAIN-SUFFIX" to "DOMAIN-SUFFIX",
        "DOMAIN-KEYWORD" to "DOMAIN-KEYWORD",
        "DOMAIN-WILDCARD" to "DOMAIN-WILDCARD",
        "IP-CIDR" to "IP-CIDR",
        "IP-CIDR6" to "IP-CIDR6",
        "GEOIP" to "GEOIP",
        "IP-ASN" to "IP-ASN",
        "USER-AGENT" to "USER-AGENT",
        "URL-REGEX" to "URL-REGEX",
        "DEST-PORT" to "DST-PORT",
        "DST-PORT" to "DST-PORT",
        "SRC-PORT" to "SRC-PORT",
        "PROCESS-NAME" to "PROCESS-NAME",
        "NETWORK" to "NETWORK",
        "FINAL" to "MATCH",
        "MATCH" to "MATCH",
    )

    private val SKIPPED_RULE_TYPES = mapOf(
        "RULE-SET" to "RULE-SET 需要远程规则集，请用「规则集」入口添加",
        "PROTOCOL" to "mihomo 无 PROTOCOL 规则类型（QUIC 拦截请用规则集）",
        "DOMAIN-SET" to "Loon DOMAIN-SET 为私有语法",
        "PCRE" to "Loon PCRE 私有语法",
        "AND" to "逻辑规则 AND/OR/NOT 需在规则页手工建立",
        "OR" to "逻辑规则 AND/OR/NOT 需在规则页手工建立",
        "NOT" to "逻辑规则 AND/OR/NOT 需在规则页手工建立",
        "SRC-IP" to "Loon SRC-IP 私有语法",
    )

    data class RuleParse(val ok: Boolean, val rule: ParsedRule? = null, val error: String = "")

    fun isRuleLineCandidate(rawLine: String): Boolean {
        val line = stripRuleComment(rawLine).trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") || line.startsWith("//")) return false
        val type = line.substringBefore(',').trim().uppercase(Locale.US)
        return type in RULE_TYPE_MAP || type in SKIPPED_RULE_TYPES
    }

    /** 解析单行规则（`.list` / `[Rule]`）：`TYPE,VALUE[,POLICY][,no-resolve]`。 */
    fun parseRuleLine(line: String): RuleParse {
        val typeRaw = line.substringBefore(',').trim().uppercase(Locale.US)
        if (typeRaw in SKIPPED_RULE_TYPES) return RuleParse(false, error = SKIPPED_RULE_TYPES.getValue(typeRaw))
        val target = RULE_TYPE_MAP[typeRaw] ?: return RuleParse(false, error = "不支持的规则类型 $typeRaw")
        val parts = splitCsvRespectQuotes(line).map { it.trim() }
        var value = parts.getOrNull(1).orEmpty()
        if (target != "MATCH") {
            if (value.isBlank()) return RuleParse(false, error = "缺少匹配内容")
            if (target == "DOMAIN-WILDCARD") {
                // mihomo 叫 DOMAIN-WILDCARD 也支持，但部分版本只支持 DOMAIN-REGEX；保持原名
            }
        } else {
            value = ""
        }
        // 提取 no-resolve（IP 类规则常见）
        var policy = ""
        var noResolve = false
        for (i in 2 until parts.size) {
            val p = parts[i]
            if (p.equals("no-resolve", ignoreCase = true)) {
                noResolve = true
            } else if (policy.isEmpty() && p.isNotEmpty()) {
                policy = p
            }
        }
        if (target == "MATCH") {
            // FINAL,POLICY / MATCH,POLICY —— 策略在第二段
            policy = parts.getOrNull(1).orEmpty().ifBlank { policy }
            value = ""
        }
        return RuleParse(
            true,
            ParsedRule(type = target, value = value, policy = policy, noResolve = noResolve && target in setOf("IP-CIDR", "IP-CIDR6", "GEOIP", "IP-ASN")),
        )
    }

    private fun stripRuleComment(raw: String): String {
        val t = raw.trim()
        if (t.startsWith("#") || t.startsWith(";") || t.startsWith("//")) return t
        // 行内注释：` #` 之后（避免伤到 URL 里的 #）
        val idx = t.indexOf(" #")
        return if (idx > 0) t.substring(0, idx) else t
    }

    private fun parseRuleList(text: String, hint: String): ParsedResource {
        val rules = ArrayList<ParsedRule>()
        val skipped = ArrayList<String>()
        val unknown = ArrayList<String>()
        text.lineSequence().forEach { rawLine ->
            val line = stripRuleComment(rawLine).trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") || line.startsWith("//")) return@forEach
            val parsed = parseRuleLine(line)
            if (parsed.ok && parsed.rule != null) rules.add(parsed.rule)
            else if (line.contains(',')) skipped.add("${parsed.error}：${line.take(60)}")
            else unknown.add(line.take(60))
        }
        return ParsedResource(
            kind = ResourceKind.RULE_LIST,
            sourceName = hint,
            rules = rules,
            skippedRules = skipped,
            unknownLines = unknown,
        )
    }

    // ============================================================ 兼容性摘要

    /** 统一兼容性摘要：每行 = 标题 + 数量 + 状态（已生效 / 需 Root MitM / 已跳过）。 */
    fun compatLines(r: ParsedResource): List<CompatLine> {
        val out = ArrayList<CompatLine>()
        val summary = r.fullConfigSummary
        val proxyCount = maxOf(r.proxies.size, summary?.proxies ?: 0)
        if (proxyCount > 0) {
            out.add(CompatLine("节点", proxyCount, CompatStatus.EFFECTIVE, "解析为真实 mihomo 节点（可写入节点列表 / proxies）"))
        }
        if (r.skippedProxies.isNotEmpty()) {
            out.add(CompatLine("不支持的节点", r.skippedProxies.size, CompatStatus.SKIPPED, r.skippedProxies.first().take(60)))
        }
        if (summary != null && summary.providers > 0) {
            out.add(CompatLine("订阅", summary.providers, CompatStatus.EFFECTIVE, "转换为 proxy-providers"))
        }
        if (summary != null && summary.filters > 0) {
            out.add(CompatLine("筛选", summary.filters, CompatStatus.EFFECTIVE, "转换为带 filter 的策略组"))
        }
        if (summary != null && summary.groups > 0) {
            out.add(CompatLine("策略组", summary.groups, CompatStatus.EFFECTIVE, "转换为 mihomo proxy-groups"))
        }
        val ruleCount = maxOf(r.rules.size, summary?.rules ?: 0)
        if (ruleCount > 0) {
            out.add(CompatLine("规则", ruleCount, CompatStatus.EFFECTIVE, "转换为 mihomo rules"))
        }
        if (summary != null && summary.ruleProviders > 0) {
            out.add(CompatLine("远程规则集", summary.ruleProviders, CompatStatus.EFFECTIVE, "转换为 rule-providers"))
        }
        val hostCount = maxOf(r.hosts.size, summary?.hosts ?: 0)
        if (hostCount > 0) {
            out.add(CompatLine("Host 映射", hostCount, CompatStatus.EFFECTIVE, "写入 hosts"))
        }
        if (summary != null && summary.dnsPolicies > 0) {
            out.add(CompatLine("DNS 分流", summary.dnsPolicies, CompatStatus.EFFECTIVE, "写入 dns.nameserver-policy"))
        }
        if (r.skippedRules.isNotEmpty()) {
            out.add(CompatLine("不支持的规则", r.skippedRules.size, CompatStatus.SKIPPED, r.skippedRules.first().take(60)))
        }
        if (r.rewrites.isNotEmpty()) {
            out.add(CompatLine("Rewrite 复写", r.rewrites.size, CompatStatus.NEED_ROOT_MITM, "记录在转换报告中，Phase 2 Root MitM 执行"))
        }
        if (r.mapLocal.isNotEmpty()) {
            out.add(CompatLine("Map Local", r.mapLocal.size, CompatStatus.NEED_ROOT_MITM, "记录在转换报告中，Phase 2 Root MitM 执行"))
        }
        if (r.scripts.isNotEmpty()) {
            out.add(CompatLine("脚本", r.scripts.size, CompatStatus.NEED_ROOT_MITM, "记录在转换报告中，Phase 2 脚本引擎执行"))
        }
        if (r.mitmHosts.isNotEmpty()) {
            out.add(CompatLine("MITM 主机名", r.mitmHosts.size, CompatStatus.NEED_ROOT_MITM, "记录在转换报告中，Phase 2 MitM 使用"))
        }
        if (r.unknownLines.isNotEmpty()) {
            out.add(CompatLine("无法识别的行", r.unknownLines.size, CompatStatus.SKIPPED, r.unknownLines.first().take(60)))
        }
        return out
    }

    /** 一行摘要（日志 / 通知用）：`节点 32 · 规则 12 · 复写 3（需 Root MitM）`。 */
    fun summaryLine(r: ParsedResource): String {
        val parts = ArrayList<String>()
        val summary = r.fullConfigSummary
        val proxyCount = maxOf(r.proxies.size, summary?.proxies ?: 0)
        if (proxyCount > 0) parts.add("节点 $proxyCount")
        if (r.skippedProxies.isNotEmpty()) parts.add("跳过节点 ${r.skippedProxies.size}")
        if (summary != null && summary.providers > 0) parts.add("订阅 ${summary.providers}")
        if (summary != null && summary.groups > 0) parts.add("策略组 ${summary.groups}")
        val ruleCount = maxOf(r.rules.size, summary?.rules ?: 0)
        if (ruleCount > 0) parts.add("规则 $ruleCount")
        if (summary != null && summary.ruleProviders > 0) parts.add("远程规则集 ${summary.ruleProviders}")
        val hostCount = maxOf(r.hosts.size, summary?.hosts ?: 0)
        if (hostCount > 0) parts.add("Host $hostCount")
        if (r.skippedRules.isNotEmpty()) parts.add("跳过规则 ${r.skippedRules.size}")
        val mitm = r.rewrites.size + r.mapLocal.size + r.scripts.size + r.mitmHosts.size
        if (mitm > 0) parts.add("需 Root MitM $mitm 项")
        if (r.unknownLines.isNotEmpty()) parts.add("未识别 ${r.unknownLines.size}")
        return if (parts.isEmpty()) "无可用条目" else parts.joinToString(" · ")
    }

    // ============================================================ 转换为 mihomo YAML

    /**
     * 把解析结果转换为可被 mihomo 加载的 YAML（proxies / rules / hosts）。
     * 规则里的自定义策略（不在 DIRECT / REJECT* 之列）统一映射为 [defaultTarget] 并在注释中列出。
     */
    fun toMihomoYaml(resource: ParsedResource, defaultTarget: String = "DIRECT", groupName: String? = "PROXY"): String {
        // 四种新格式已由对应 Importer + MihomoAdapter 渲染完整 YAML
        // （含策略组 / 规则 / DNS），直接导出，不再用节点列表重组而丢信息。
        if (resource.convertedYaml.isNotBlank()) return resource.convertedYaml
        val out = ArrayList<String>()
        out.add("# 轻羽 v0.3.6 · 万能资源解析器转换结果（${resource.kind.label}${if (resource.sourceName.isNotBlank()) " · ${resource.sourceName}" else ""}）")
        compatLines(resource).forEach { line ->
            out.add("# [${line.status.label}] ${line.title} ${line.count}${if (line.detail.isNotBlank()) " · ${line.detail}" else ""}")
        }
        val isUriSubscription = resource.kind == ResourceKind.URI_LIST ||
            resource.kind == ResourceKind.V2RAY_BASE64
        // WIRE-122：URI / Base64 资源在导出层再兜底去重一次（保留名避让），
        // 即使 ParsedResource 不是经 parseUriList 构造，YAML 也不会同名。
        val items = if (isUriSubscription) {
            val used = HashSet(RESERVED_NODE_NAMES)
            toNodeItems(resource).map { item ->
                if (used.add(item.name)) {
                    item
                } else {
                    var suffix = 2
                    var candidate = "${item.name} $suffix"
                    while (!used.add(candidate)) {
                        suffix++
                        candidate = "${item.name} $suffix"
                    }
                    item.copy(name = candidate)
                }
            }
        } else {
            toNodeItems(resource)
        }
        if (items.isNotEmpty()) {
            out.add("proxies:")
            items.forEach { n -> YamlExporter.proxyEntryLines(n).forEach { out.add(it) } }
        } else {
            out.add("proxies: []")
        }
        val hasNodes = items.isNotEmpty()
        if (hasNodes && groupName != null && isUriSubscription) {
            // WIRE-122：纯 URI / Base64 订阅生成默认「节点选择」（select，首选
            // 「自动选择」，其后全部节点与 DIRECT）+「自动选择」（url-test，
            // 测速参数与 UriImporter / DefaultTemplate 一致），MATCH 指向
            // 「节点选择」，不再落回旧 PROXY 兜底生成器。两种导入按钮与
            // 文件导入都经 detect → toMihomoYaml，故在此统一接线。
            val nodeNames = items.map { it.name }
            out.add("proxy-groups:")
            out.add("  - name: ${yamlStr(SELECT_GROUP_NAME)}")
            out.add("    type: select")
            out.add("    proxies: [${(listOf(AUTO_GROUP_NAME) + nodeNames + "DIRECT").joinToString(", ") { yamlStr(it) }}]")
            out.add("  - name: ${yamlStr(AUTO_GROUP_NAME)}")
            out.add("    type: url-test")
            out.add("    url: ${yamlStr("http://www.gstatic.com/generate_204")}")
            out.add("    interval: 300")
            out.add("    tolerance: 50")
            out.add("    proxies: [${nodeNames.joinToString(", ") { yamlStr(it) }}]")
        } else if (hasNodes && groupName != null) {
            // 其它节点列表资源：生成一个 select 策略组（全部节点 + DIRECT），MATCH 兜底指向它，导入即可直接使用
            out.add("proxy-groups:")
            out.add("  - name: ${yamlStr(groupName)}")
            out.add("    type: select")
            out.add("    proxies: [${(items.map { it.name } + "DIRECT").joinToString(", ") { yamlStr(it) }}]")
        } else {
            out.add("proxy-groups: []")
        }

        val unknownPolicies = LinkedHashSet<String>()
        val nonMatch = ArrayList<String>()
        var matchLine: String? = null
        resource.rules.forEach { r ->
            val pol = mapPolicyForYaml(r.policy, defaultTarget, unknownPolicies)
            if (r.type == "MATCH") {
                matchLine = "  - MATCH,$pol"
            } else {
                nonMatch.add("  - ${r.type},${r.value},$pol${if (r.noResolve) ",no-resolve" else ""}")
            }
        }
        val rules = ArrayList<String>(nonMatch)
        val fallbackTarget = when {
            hasNodes && groupName != null && isUriSubscription -> SELECT_GROUP_NAME
            hasNodes && groupName != null -> groupName
            else -> defaultTarget
        }
        rules.add(matchLine ?: "  - MATCH,$fallbackTarget")
        // 规则去重（保持顺序）
        val dedup = LinkedHashSet<String>()
        out.add("rules:")
        rules.forEach { line ->
            if (dedup.add(line)) out.add(line)
        }
        if (resource.hosts.isNotEmpty()) {
            out.add("hosts:")
            resource.hosts.forEach { (k, v) -> out.add("  '${k.replace("'", "''")}': ${yamlScalar(v)}") }
        }
        if (resource.notes.isNotEmpty() || unknownPolicies.isNotEmpty()) {
            out.add("# 备注：")
            resource.notes.forEach { out.add("#   $it") }
            if (unknownPolicies.isNotEmpty()) {
                out.add("#   自定义策略 ${unknownPolicies.joinToString("、")} 不在当前配置中，已映射为 $defaultTarget")
            }
        }
        return out.joinToString("\n") + "\n"
    }

    private fun mapPolicyForYaml(policyRaw: String, defaultTarget: String, unknown: MutableSet<String>): String {
        val p = policyRaw.trim()
        if (p.isEmpty()) return defaultTarget
        val u = p.uppercase(Locale.US)
        return when {
            u == "DIRECT" -> "DIRECT"
            u == "REJECT" || u.startsWith("REJECT-") -> if (u == "REJECT-DROP") "REJECT-DROP" else "REJECT"
            else -> {
                unknown.add(p)
                defaultTarget
            }
        }
    }

    private fun yamlStr(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun yamlScalar(v: String): String {
        val t = v.trim()
        val isIp = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(t) || (t.contains(':') && Regex("^[0-9a-fA-F:]+$").matches(t))
        return if (isIp && !t.contains(',')) t else "\"${t.replace("\\", "\\\\").replace("\"", "\\\"")}\""
    }
}
