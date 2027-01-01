package cc.tanin.qingyu.core.adapter

import cc.tanin.qingyu.core.adapter.importer.SingBoxImporter
import cc.tanin.qingyu.core.adapter.importer.StashImporter
import cc.tanin.qingyu.core.loon.UriParser
import java.util.Locale

/**
 * 轻羽 · 输入格式嗅探（M1，A-02）
 *
 * 确定性识别订阅 / 配置文本的来源格式，供各 [ConfigImporter] 分发：
 * 只看内容本身的强特征（顶层键、段头、节点行形态、URI scheme、
 * Base64 解码结果），[hint]（文件名 / MIME）仅作辅助说明，
 * 不单独作为判定依据，避免扩展名与内容不一致时误判。
 *
 * 未知输入不抛异常：返回 [SourceFormat.UNKNOWN] 并在
 * [SniffResult.errorCode] / [SniffResult.errorMessage] 给出明确原因。
 * 纯 Kotlin，零 android.* / Compose 依赖。
 */

/** 来源格式标识；[id] 与 QingyuConfig 元信息的 sourceFormat 对齐。 */
enum class SourceFormat(val id: String) {
    /** Clash / Mihomo YAML（顶层含 proxies / proxy-groups 等键）。 */
    MIHOMO_YAML("mihomo-yaml"),

    /** Stash YAML（Clash YAML 形态且带 Stash 专有特征，见 [StashImporter.sniff]）。 */
    STASH_YAML("stash-yaml"),

    /** sing-box JSON（顶层含 outbounds / inbounds 等键）。 */
    SING_BOX_JSON("sing-box-json"),

    /** Loon INI 配置（[General] / [Proxy] 等段，或裸 [Proxy] 节点行）。 */
    LOON_INI("loon"),

    /** Surge INI 配置（与 Loon 语法高度重叠，靠 Surge 专有键 / 段加权区分）。 */
    SURGE_INI("surge"),

    /** Loon 插件（.plugin / .lpx：#!name 元数据 + [Rule] / [Rewrite] / [Script] / [MITM] 等段，无完整配置段）。 */
    LOON_PLUGIN("loon-plugin"),

    /** Surge 模块（.sgmodule：#!name 元数据 + [Rule] / [URL Rewrite] / [Map Local] / [Script] / [MITM] 等段）。 */
    SURGE_MODULE("surge-module"),

    /** Quantumult X 节点行或其 [server_local] 等段。 */
    QUANTUMULT_X("quantumult-x"),

    /** Shadowrocket INI 配置（与 Loon / Surge 同构，靠 SR 专有键 / 小写协议名加权区分）。 */
    SHADOWROCKET_INI("shadowrocket"),

    /** 明文节点 URI 列表（ss:// / vmess:// / vless:// 等，一行一个）。 */
    URI_LIST("uri-list"),

    /** Base64 编码的订阅（解码后为 URI 列表或其它已知格式）。 */
    BASE64_SUBSCRIPTION("base64-subscription"),

    UNKNOWN("unknown"),
}

data class SniffResult(
    val format: SourceFormat,
    /** 命中的判定依据（人类可读，不含原文凭据）。 */
    val reason: String = "",
    /** format 为 UNKNOWN 时的稳定机器可读错误码，其余为空。 */
    val errorCode: String = "",
    val errorMessage: String = "",
    /** Base64 订阅解码后的内层格式；非 Base64 时与 [format] 相同。 */
    val innerFormat: SourceFormat = format,
    /** Base64 订阅的解码文本，供导入器直接复用；其余格式为空。 */
    val decodedText: String = "",
) {
    val isKnown: Boolean get() = format != SourceFormat.UNKNOWN
}

object FormatSniffer {

    /** 节点 URI scheme（与 UriParser 支持集 + 常见未支持协议，嗅探只认形态）。 */
    private val URI_SCHEMES = setOf(
        "ss", "ssr", "vmess", "vless", "trojan", "hysteria2", "hy2", "hysteria",
        "tuic", "anytls", "wireguard", "wg", "naive", "socks5", "socks", "http", "https",
    )

    /** http(s) / socks 只有带 userinfo 时才算节点 URI，避免把订阅 URL 本身误判。 */
    private val USERINFO_REQUIRED_SCHEMES = setOf("http", "https", "socks", "socks5")

    private val SCHEME_REGEX = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://")

    /** Clash / Mihomo YAML 顶层键（行首、无缩进）。 */
    private val YAML_TOP_KEY = Regex(
        "(?m)^(proxies|proxy-groups|proxy-providers|rules|rule-providers|" +
            "mixed-port|socks-port|redir-port|tproxy-port|allow-lan|external-controller|dns|tun|hosts)\\s*:",
    )

    /** sing-box JSON 顶层键；至少命中一个强键才判定。 */
    private val SING_BOX_STRONG_KEY = Regex("\"(outbounds|inbounds)\"\\s*:")
    private val SING_BOX_WEAK_KEYS = listOf(
        Regex("\"dns\"\\s*:"), Regex("\"route\"\\s*:"), Regex("\"experimental\"\\s*:"),
    )

    private val SECTION_REGEX = Regex("^\\s*\\[([^]]+)]\\s*$")

    /** Loon / Surge 段名（归一化：小写、去空格/下划线/连字符）。 */
    private val LOON_SECTIONS = setOf(
        "general", "proxy", "proxygroup", "remoteproxy", "remotefilter", "proxychain",
        "rule", "remoterule", "host", "rewrite", "remotescript", "remoterewrite",
        "script", "mitm", "plugin", "maplocal", "urlrewrite", "headerrewrite",
        "bodyrewrite", "dns", "ssid", "argument",
    )

    /** Quantumult X 专有段名（归一化同上）。 */
    private val QX_SECTIONS = setOf(
        "serverlocal", "serverremote", "filterlocal", "filterremote", "rewritelocal",
        "rewriteremote", "tasklocal", "serverdns", "policy", "general",
    )

    /** QX 节点行：`shadowsocks=host:port, method=…, password=…, tag=…`。 */
    private val QX_LINE_KEYS = setOf(
        "shadowsocks", "vmess", "trojan", "vless", "hysteria2", "hy2", "socks5", "http", "https", "anytls",
    )

    /** Loon / Surge 裸节点行：`节点名 = Shadowsocks, host, port, …`。 */
    private val LOON_PROXY_LINE = Regex(
        "(?i)^[^#=\\[].+?=\\s*(ShadowsocksR?|VMess|VLESS|Trojan|Hysteria2|Hysteria|" +
            "HTTP|HTTPS|SOCKS5|Snell|AnyTLS|WireGuard|Tuic)\\s*,",
    )

    /** Surge 专有段（归一化名），每段 +4。 */
    private val SURGE_SECTIONS = setOf("urlrewrite", "headerrewrite", "bodyrewrite", "maplocal")

    /** Loon 专有段（归一化名），每段 +4。 */
    private val LOON_ONLY_SECTIONS = setOf(
        "remoteproxy", "remotefilter", "remoterule", "remotescript", "remoterewrite",
        "proxychain", "plugin", "rewrite",
    )

    /** Surge [General] 特征键权重；dns-server / skip-proxy 为共用键，零权重不入表。 */
    private val SURGE_GENERAL_KEYS = mapOf(
        "loglevel" to 3, "bypass-system" to 3, "allow-wifi-access" to 3,
        "internet-test-url" to 2, "proxy-test-url" to 2,
    )

    /** Loon [General] 特征键权重。 */
    private val LOON_GENERAL_KEYS = mapOf(
        "resource-parser" to 3, "geoip-url" to 3, "bypass-tun" to 3,
        "doh-server" to 2, "doh3-server" to 2, "dot-server" to 2,
        "doq-server" to 2, "real-ip" to 2,
    )

    /**
     * Quantumult X 专有段权重（归一化名）：节点 / 规则段最强，
     * rewrite / task 等私有段次之，policy / server-dns 较弱。
     * [general] 与 Loon 共用，零权重不入表。
     */
    private val QX_SECTION_WEIGHTS = mapOf(
        "serverlocal" to 4, "filterlocal" to 4,
        "serverremote" to 3, "filterremote" to 3,
        "rewritelocal" to 3, "rewriteremote" to 3, "tasklocal" to 3,
        "serverdns" to 2, "policy" to 2,
    )

    /** Shadowrocket [General] 专有键权重（与 Surge / Loon 共用键零权重不入表）。 */
    private val SHADOWROCKET_GENERAL_KEYS = mapOf(
        "tun-excluded-routes" to 4, "dns-direct-system" to 4,
        "icmp-forwarding" to 4, "use-local-host-item-for-proxy" to 4,
        "udp-policy-not-supported-behaviour" to 4, "dns-direct-fallback-proxy" to 4,
        "always-real-ip" to 3, "private-ip-answer" to 3,
        "reconnect" to 2, "prefer-ipv6" to 2,
    )

    /**
     * Shadowrocket 节点行：协议名小写 / 短名，如
     * `节点名 = ss, host, port, encrypt-method=…`、`节点名 = trojan, host, …`。
     * Loon / Surge 的 [Proxy] 行协议名首字母大写（Shadowsocks / Trojan），
     * 故小写形态是 Shadowrocket 的强特征（PARSE-130：带 [Proxy] / [Rule] /
     * FINAL 的 Shadowrocket 配置不再被 Surge 通用特征抢判）。
     */
    private val SHADOWROCKET_PROXY_LINE = Regex(
        "^[^#=\\[].+?=\\s*(ss|ssr|vmess|vless|trojan|hysteria2|http|https|socks5|custom)\\s*,",
    )

    /** Stash 独有顶层段 tiles（StashImporter.sniff 未覆盖，在此补齐）。 */
    private val STASH_TILES = Regex("(?m)^tiles\\s*:")

    /** Stash 独有字段标记（与 StashImporter 口径一致，另含 tiles）。 */
    private val STASH_MARKERS = listOf(
        Regex("(?m)^(script|script-providers|http|mitm|rewrite|tiles)\\s*:"),
        Regex("(?m)^\\s*(test-url|benchmark-url)\\s*:"),
        Regex("(?m)^\\s*type\\s*:\\s*[\"']?smart[\"']?\\s*(#.*)?$"),
    )

    private val BASE64_ALPHABET = Regex("^[A-Za-z0-9+/=_-]+$")

    /**
     * 嗅探 [input] 的格式。[hint] 可为文件名 / MIME，仅写入未知原因的
     * 说明里帮助定位，不改变判定结果。
     */
    fun sniff(input: String, hint: String = ""): SniffResult {
        val text = normalize(input)
        if (text.isBlank()) {
            return unknown("format.empty", "输入为空，无法识别格式")
        }
        val trimmed = text.trim()

        // 1) JSON：只认 sing-box 强特征；普通 JSON 明确报未知，不猜。
        // 注意 INI 段头也以 [ 开头（[General]），JSON 数组的次字符只会是 { / " / [。
        val secondChar = trimmed.drop(1).trimStart().firstOrNull()
        if (trimmed.startsWith("{") ||
            (trimmed.startsWith("[") && secondChar in setOf('{', '"', '['))
        ) {
            return sniffJson(trimmed)
        }

        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val sections = lines.mapNotNull { line ->
            SECTION_REGEX.find(line)?.groupValues?.get(1)?.let { canonicalSection(it) }
        }

        // 2) INI 段头：QX 专有段按权重计分并优先于 Loon（两边都有 [general]）。
        if (sections.isNotEmpty()) {
            val qxHits = sections.toSet().filter { it in QX_SECTIONS && it !in LOON_SECTIONS }
            val qxScore = qxHits.sumOf { QX_SECTION_WEIGHTS[it] ?: 1 }
            if (qxScore > 0) {
                return SniffResult(
                    SourceFormat.QUANTUMULT_X,
                    reason = "Quantumult X 段特征加权命中（$qxScore 分，" +
                        qxHits.joinToString(", ") { "[$it]" } + "）",
                )
            }
            val loon = sections.filter { it in LOON_SECTIONS }
            if (loon.isNotEmpty()) {
                // 插件 / 模块先于完整配置判定：只有 [Rule] / [Rewrite] /
                // [Script] / [MITM] 等扩展段、没有 [Proxy] 等完整配置段时，
                // 它是 Loon 插件或 Surge 模块，不是完整 .conf。
                classifyPluginOrModule(text, sections, hint)?.let { return it }
                return classifyIni(text, lines, sections)
            }
        }

        // 3) Clash / Mihomo YAML 顶层键（须在 URI 之前：YAML 里可含订阅 URL）。
        //    Stash 是 Clash YAML 超集：带 Stash 独有字段（script /
        //    script-providers / http / mitm / tiles / test-url / type: smart）
        //    时优先判 Stash（PARSE-130），纯 Mihomo 仍归 MIHOMO_YAML；
        //    无 Clash 顶层键但同时带两个以上 Stash 独有标记也判 Stash。
        val yamlTop = YAML_TOP_KEY.find(text)
        if (yamlTop != null || looksLikeStashYaml(text)) {
            if (looksLikeStashYaml(text)) {
                return SniffResult(
                    SourceFormat.STASH_YAML,
                    reason = "带 Stash 独有字段（script / tiles / test-url / smart 等），优先于通用 Clash YAML",
                )
            }
            if (yamlTop != null) {
                return SniffResult(
                    SourceFormat.MIHOMO_YAML,
                    reason = "含 YAML 顶层键 ${yamlTop.groupValues[1]}:",
                )
            }
        }

        // 4) Quantumult X 节点行。
        if (lines.any { isQuantumultXLine(it) }) {
            return SniffResult(SourceFormat.QUANTUMULT_X, reason = "含 Quantumult X 节点行")
        }

        // 5) Shadowrocket 裸节点行（小写协议名 ss / trojan / vmess 等，无段头）。
        if (lines.any { SHADOWROCKET_PROXY_LINE.containsMatchIn(it) }) {
            return SniffResult(SourceFormat.SHADOWROCKET_INI, reason = "含 Shadowrocket 小写协议名节点行")
        }

        // 6) Loon / Surge 裸 [Proxy] 节点行（无段头）。
        if (lines.any { LOON_PROXY_LINE.containsMatchIn(it) }) {
            return SniffResult(SourceFormat.LOON_INI, reason = "含 Loon / Surge 节点行（裸节点行两家同构，按 Loon 处理）")
        }

        // 6) 明文 URI 列表（允许混有注释 / 空行 / 个别坏行，由导入器逐行报告）。
        val uriLines = lines.count { uriSchemeOf(it) != null }
        if (uriLines > 0) {
            return SniffResult(SourceFormat.URI_LIST, reason = "含 $uriLines 行节点 URI")
        }

        // 7) Base64 订阅：整体解码后能识别为已知格式才判定，避免随机串误判。
        decodeBase64Subscription(text)?.let { decoded ->
            val inner = sniff(decoded)
            if (inner.isKnown && inner.format != SourceFormat.BASE64_SUBSCRIPTION) {
                return SniffResult(
                    format = SourceFormat.BASE64_SUBSCRIPTION,
                    reason = "Base64 解码后为 ${inner.format.id}",
                    innerFormat = inner.format,
                    decodedText = decoded,
                )
            }
        }

        val hintNote = if (hint.isBlank()) "" else "（hint=$hint 不足以判定）"
        return unknown(
            "format.unknown",
            "无法识别输入格式：不是 YAML / sing-box JSON / Loon·Surge·Shadowrocket INI / Quantumult X / URI 列表 / Base64 订阅$hintNote",
        )
    }

    /** 该行是否为节点 URI，返回小写 scheme；不是则返回 null。 */
    fun uriSchemeOf(line: String): String? {
        val t = line.trim()
        val m = SCHEME_REGEX.find(t) ?: return null
        val scheme = m.groupValues[1].lowercase(Locale.US)
        if (scheme !in URI_SCHEMES) return null
        if (scheme in USERINFO_REQUIRED_SCHEMES) {
            val rest = t.substring(m.value.length)
            val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
            if ('@' !in authority && !isBareProxyAuthority(rest, authority)) return null
        }
        return scheme
    }

    /**
     * 尝试把整体文本按 Base64 订阅解码（标准 / URL-safe、缺 `=` 补位、
     * 含换行空白都容错，复用 UriParser 的解码）。不是 Base64 形态、
     * 或解码结果不像文本时返回 null。
     */
    fun decodeBase64Subscription(input: String): String? {
        val cleaned = input.trim().replace(Regex("\\s+"), "")
        if (cleaned.length < 16) return null
        if (!BASE64_ALPHABET.matches(cleaned)) return null
        // 填充符只允许出现在末尾。
        val firstPad = cleaned.indexOf('=')
        if (firstPad >= 0 && cleaned.substring(firstPad).any { it != '=' }) return null
        val decoded = UriParser.decodeBase64(cleaned) ?: return null
        val printable = decoded.all {
            it == '\n' || it == '\r' || it == '\t' || it.code in 32..126 || it.code > 127
        }
        return if (printable && decoded.isNotBlank()) decoded else null
    }

    /**
     * 无凭据的 socks5 / http(s) 节点 URI：authority 必须带显式数字端口，
     * 且 authority 之后只能为空、单个 `/` 或 `#节点名`。带路径 / 查询串的
     * http(s) URL 是订阅地址而非节点，不在此列，避免误判。
     */
    private fun isBareProxyAuthority(rest: String, authority: String): Boolean {
        val tail = rest.substring(authority.length)
        if (tail.isNotEmpty() && tail != "/" && !tail.startsWith("#") && !tail.startsWith("/#")) {
            return false
        }
        val hostPort = authority.substringAfterLast('@')
        val portText = if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close < 0 || close + 1 >= hostPort.length || hostPort[close + 1] != ':') return false
            hostPort.substring(close + 2)
        } else {
            if (hostPort.count { it == ':' } != 1) return false
            hostPort.substringAfter(':')
        }
        val port = portText.toIntOrNull() ?: return false
        return port in 1..65535 && hostPort.substringBefore(':').isNotBlank()
    }

    /** 插件 / 模块可含的扩展段（归一化名）；[General] 仅在有 #! 元数据或扩展名提示时允许。 */
    private val PLUGIN_MODULE_SECTIONS = setOf(
        "rule", "host", "rewrite", "script", "mitm", "argument",
        "urlrewrite", "headerrewrite", "bodyrewrite", "maplocal", "dns",
    )

    /** 完整配置段：出现任一即不是插件 / 模块（[Plugin] 在 .conf 里是插件订阅列表段）。 */
    private val FULL_CONF_SECTIONS = setOf(
        "proxy", "proxygroup", "remoteproxy", "remotefilter", "remoterule",
        "proxychain", "plugin", "remotescript", "remoterewrite", "ssid",
    )

    /** Surge 模块专有段（归一化名）。 */
    private val SURGE_MODULE_SECTIONS = setOf(
        "urlrewrite", "headerrewrite", "bodyrewrite", "maplocal",
    )

    /** 插件 / 模块头部元数据：`#!name=…` / `#!desc=…` 等。 */
    private val PLUGIN_METADATA = Regex("""(?im)^\s*#!\s*(name|desc|author|category|arguments|homepage|icon)\s*=""")

    /**
     * Loon 插件 / Surge 模块判定（CONV-153）：段集合全部落在扩展段内、
     * 无完整配置段，且带 `#!` 元数据、扩展名提示（.plugin / .lpx /
     * .sgmodule），或至少两个扩展段，才判为插件 / 模块；单个 [Rule]
     * 之类的裸片段保持既有 Loon / Surge 判定，避免把 .conf 片段抢判。
     * 两家区分：Surge 专有段（[URL Rewrite] / [Header Rewrite] /
     * [Body Rewrite] / [Map Local]）、`#!category` / `#!arguments`、
     * `{{{参数}}}` 占位判 Surge 模块；[Rewrite] / [Argument] 判 Loon
     * 插件；其余（只有 [Rule] / [MITM] / [Script] 等共用段）由扩展名
     * 提示决定，无提示时按 Loon 插件（与既有向后兼容口径一致）。
     * 不是插件 / 模块时返回 null，交回 [classifyIni]。
     */
    private fun classifyPluginOrModule(
        text: String,
        sections: List<String>,
        hint: String,
    ): SniffResult? {
        val distinct = sections.toSet()
        if (distinct.any { it in FULL_CONF_SECTIONS }) return null
        val lowerHint = hint.lowercase(Locale.US)
        val hintKind = when {
            lowerHint.endsWith(".sgmodule") -> SourceFormat.SURGE_MODULE
            lowerHint.endsWith(".plugin") || lowerHint.endsWith(".lpx") ->
                SourceFormat.LOON_PLUGIN
            else -> null
        }
        val hasMetadata = PLUGIN_METADATA.containsMatchIn(text)
        val allowed = if (hasMetadata || hintKind != null) {
            PLUGIN_MODULE_SECTIONS + "general"
        } else {
            PLUGIN_MODULE_SECTIONS
        }
        if (distinct.any { it !in allowed }) return null
        if (distinct.none { it in PLUGIN_MODULE_SECTIONS }) return null
        val extensionSections = distinct.count { it in PLUGIN_MODULE_SECTIONS }
        if (!hasMetadata && hintKind == null && extensionSections < 2) return null

        val surgeMarkers = distinct.any { it in SURGE_MODULE_SECTIONS } ||
            Regex("""(?im)^\s*#!\s*(category|arguments)\s*=""").containsMatchIn(text) ||
            "{{{" in text
        val loonMarkers = "rewrite" in distinct || "argument" in distinct
        val format = when {
            surgeMarkers && !loonMarkers -> SourceFormat.SURGE_MODULE
            loonMarkers && !surgeMarkers -> SourceFormat.LOON_PLUGIN
            hintKind != null -> hintKind
            surgeMarkers -> SourceFormat.SURGE_MODULE
            else -> SourceFormat.LOON_PLUGIN
        }
        val label = if (format == SourceFormat.SURGE_MODULE) "Surge 模块" else "Loon 插件"
        val basis = when {
            hasMetadata -> "含 #! 元数据与扩展段 ${distinct.joinToString(", ") { "[$it]" }}"
            hintKind != null -> "扩展名提示与扩展段 ${distinct.joinToString(", ") { "[$it]" }}"
            else -> "只有扩展段 ${distinct.joinToString(", ") { "[$it]" }}，无完整配置段"
        }
        return SniffResult(format, reason = "$label：$basis")
    }

    /**
     * Loon / Surge / Shadowrocket 加权区分（URI-120 / IMP-125）：
     * 三家 INI 语法高度重叠，只给专有特征计分，共用键
     * （dns-server / skip-proxy）零权重，不让它们把 Surge /
     * Shadowrocket 配置抢判成 Loon。
     *
     * Surge 权重：[URL Rewrite] / [Header Rewrite] / [Body Rewrite] /
     * [Map Local] 段与 %APPEND% 各 +4；[General] 的 loglevel /
     * bypass-system / allow-wifi-access 各 +3，internet-test-url /
     * proxy-test-url 各 +2。Loon 权重：[Remote Proxy] 等远程段 /
     * [Proxy Chain] / [Plugin] / [Rewrite] 各 +4；[General] 的
     * resource-parser / geoip-url / bypass-tun 各 +3，doh-server /
     * doh3-server / dot-server / doq-server / real-ip 各 +2。
     * Shadowrocket 权重：[General] 的 tun-excluded-routes /
     * dns-direct-system / icmp-forwarding 等专有键 +4（见
     * [SHADOWROCKET_GENERAL_KEYS]）；小写协议名节点行（= ss / trojan /
     * custom）+4，节点行 udp-relay / tls-host / ws-path 各 +2，
     * encrypt-method +1（与 Surge 共用，只作弱信号）。
     * Surge 分须达到 3 且严格高于 Loon 与 Shadowrocket 分才判 Surge；
     * Shadowrocket 分须达到 4 且严格高于 Surge 与 Loon 分才判
     * Shadowrocket；其余（无区分特征或打平）按既有行为判 Loon，
     * 保证向后兼容。
     */
    private fun classifyIni(text: String, lines: List<String>, sections: List<String>): SniffResult {
        val distinctSections = sections.toSet()
        var surgeScore = 0
        var loonScore = 0
        var shadowrocketScore = 0
        val surgeHits = mutableListOf<String>()
        val loonHits = mutableListOf<String>()
        val shadowrocketHits = mutableListOf<String>()

        for (section in distinctSections) {
            when (section) {
                in SURGE_SECTIONS -> { surgeScore += 4; surgeHits += "[$section]" }
                in LOON_ONLY_SECTIONS -> { loonScore += 4; loonHits += "[$section]" }
            }
        }
        if ("%APPEND%" in text) {
            surgeScore += 4
            surgeHits += "%APPEND%"
        }
        if (distinctSections.any { it.startsWith("wireguard") }) {
            surgeScore += 6
            surgeHits += "[WireGuard ...]"
        }
        if (Regex("(?im)^\\s*encrypted-dns-server\\s*=").containsMatchIn(text)) {
            surgeScore += 4
            surgeHits += "encrypted-dns-server"
        }
        if (Regex("(?im)\\btuic-v5\\b|\\bsocks5-tls\\b|\\bport-hopping\\s*=").containsMatchIn(text)) {
            surgeScore += 4
            surgeHits += "Surge 协议参数"
        }
        if (Regex("(?im)\\bpolicy-path\\s*=|\\binclude-all-proxies\\s*=|\\binclude-other-group\\s*=").containsMatchIn(text)) {
            surgeScore += 4
            surgeHits += "Surge 策略组参数"
        }

        var currentSection = ""
        val generalKeys = LinkedHashSet<String>()
        for (line in lines) {
            val section = SECTION_REGEX.find(line)?.groupValues?.get(1)
            if (section != null) {
                currentSection = canonicalSection(section)
                continue
            }
            if (currentSection != "general") continue
            if (line.startsWith("#") || line.startsWith(";")) continue
            val key = line.substringBefore('=', "").trim().lowercase(Locale.US)
            if (key.isNotEmpty()) generalKeys += key
        }
        for (key in generalKeys) {
            val surgeWeight = SURGE_GENERAL_KEYS[key] ?: 0
            if (surgeWeight > 0) { surgeScore += surgeWeight; surgeHits += key }
            val loonWeight = LOON_GENERAL_KEYS[key] ?: 0
            if (loonWeight > 0) { loonScore += loonWeight; loonHits += key }
            val shadowrocketWeight = SHADOWROCKET_GENERAL_KEYS[key] ?: 0
            if (shadowrocketWeight > 0) {
                shadowrocketScore += shadowrocketWeight
                shadowrocketHits += key
            }
        }

        // Shadowrocket 节点行特征（每类只计一次，避免节点数放大权重）。
        if (lines.any { SHADOWROCKET_PROXY_LINE.containsMatchIn(it) }) {
            shadowrocketScore += 4
            shadowrocketHits += "小写协议名节点行"
        }
        for ((marker, weight) in listOf(
            "udp-relay=" to 2, "tls-host=" to 2, "ws-path=" to 2, "encrypt-method=" to 1,
            "allow-insecure=" to 2, "obfs-host=" to 1,
        )) {
            if (lines.any { marker in it.lowercase(Locale.US) }) {
                shadowrocketScore += weight
                shadowrocketHits += marker.removeSuffix("=")
            }
        }

        return when {
            shadowrocketScore >= 4 && shadowrocketScore > surgeScore &&
                shadowrocketScore > loonScore -> SniffResult(
                SourceFormat.SHADOWROCKET_INI,
                reason = "Shadowrocket 特征加权胜出（Shadowrocket $shadowrocketScore : " +
                    "Surge $surgeScore : Loon $loonScore，命中 ${shadowrocketHits.joinToString(", ")}）",
            )
            surgeScore >= 3 && surgeScore > loonScore && surgeScore > shadowrocketScore ->
                SniffResult(
                    SourceFormat.SURGE_INI,
                    reason = "Surge 特征加权胜出（Surge $surgeScore : Loon $loonScore : " +
                        "Shadowrocket $shadowrocketScore，命中 ${surgeHits.joinToString(", ")}）",
                )
            else -> {
                val detail = if (loonHits.isNotEmpty()) {
                    "Loon 特征加权胜出（Loon $loonScore : Surge $surgeScore : " +
                        "Shadowrocket $shadowrocketScore，命中 ${loonHits.joinToString(", ")}）"
                } else {
                    "含 Loon 段 [${distinctSections.first()}]，无足够 Surge / Shadowrocket 专有特征"
                }
                SniffResult(SourceFormat.LOON_INI, reason = detail)
            }
        }
    }

    /**
     * Stash YAML 判定：复用 [StashImporter.sniff]，另补 tiles 顶层段；
     * 无 Clash 顶层键时须同时命中两个以上 Stash 独有标记，避免把普通
     * YAML 里单个 script / http 字段误判为 Stash。
     */
    private fun looksLikeStashYaml(text: String): Boolean {
        if (StashImporter.sniff(text)) return true
        val markerHits = STASH_MARKERS.count { it.containsMatchIn(text) }
        if (markerHits == 0) return false
        if (YAML_TOP_KEY.containsMatchIn(text)) return STASH_TILES.containsMatchIn(text)
        return markerHits >= 2
    }

    private fun sniffJson(trimmed: String): SniffResult {
        // sing-box 判定复用 SingBoxImporter.sniff（outbounds/route 强键或弱键组合），
        // 保留原有 inbounds 强键与 dns/route/experimental 组合兜底，行为不回归。
        if (SING_BOX_STRONG_KEY.containsMatchIn(trimmed) || SingBoxImporter.sniff(trimmed)) {
            return SniffResult(SourceFormat.SING_BOX_JSON, reason = "含 sing-box 顶层键 outbounds/route/inbounds，优先于 SIP008")
        }
        val weakHits = SING_BOX_WEAK_KEYS.count { it.containsMatchIn(trimmed) }
        if (weakHits >= 2) {
            return SniffResult(SourceFormat.SING_BOX_JSON, reason = "含 sing-box 顶层键组合（dns/route/experimental）")
        }
        return unknown(
            "format.json-unknown",
            "输入是 JSON，但缺少 sing-box 顶层键（outbounds/route/inbounds），无法确定其格式",
        )
    }

    private fun isQuantumultXLine(line: String): Boolean {
        if (line.startsWith("#") || line.startsWith(";")) return false
        val ix = line.indexOf('=')
        if (ix <= 0) return false
        val key = line.substring(0, ix).trim().lowercase(Locale.US)
        return key in QX_LINE_KEYS && line.substring(ix + 1).contains(",")
    }

    private fun canonicalSection(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(Regex("[\\s_-]+"), "")

    private fun normalize(raw: String): String =
        raw.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')

    private fun unknown(code: String, message: String): SniffResult =
        SniffResult(format = SourceFormat.UNKNOWN, errorCode = code, errorMessage = message)
}
