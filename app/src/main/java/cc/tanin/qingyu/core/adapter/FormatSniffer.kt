package cc.tanin.qingyu.core.adapter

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

    /** sing-box JSON（顶层含 outbounds / inbounds 等键）。 */
    SING_BOX_JSON("sing-box-json"),

    /** Loon / Surge INI 配置（[General] / [Proxy] 等段，或裸 [Proxy] 节点行）。 */
    LOON_INI("loon"),

    /** Quantumult X 节点行或其 [server_local] 等段。 */
    QUANTUMULT_X("quantumult-x"),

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
        "script", "mitm", "plugin", "maplocal", "urlrewrite", "dns", "ssid", "argument",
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

        // 2) INI 段头：QX 专有段优先于 Loon（两边都有 [general]）。
        if (sections.isNotEmpty()) {
            val qxOnly = sections.filter { it in QX_SECTIONS && it !in LOON_SECTIONS }
            if (qxOnly.isNotEmpty()) {
                return SniffResult(SourceFormat.QUANTUMULT_X, reason = "含 Quantumult X 段 [${qxOnly.first()}]")
            }
            val loon = sections.filter { it in LOON_SECTIONS }
            if (loon.isNotEmpty()) {
                return SniffResult(SourceFormat.LOON_INI, reason = "含 Loon 段 [${loon.first()}]")
            }
        }

        // 3) Clash / Mihomo YAML 顶层键（须在 URI 之前：YAML 里可含订阅 URL）。
        YAML_TOP_KEY.find(text)?.let { m ->
            return SniffResult(SourceFormat.MIHOMO_YAML, reason = "含 YAML 顶层键 ${m.groupValues[1]}:")
        }

        // 4) Quantumult X 节点行。
        if (lines.any { isQuantumultXLine(it) }) {
            return SniffResult(SourceFormat.QUANTUMULT_X, reason = "含 Quantumult X 节点行")
        }

        // 5) Loon / Surge 裸 [Proxy] 节点行（无段头）。
        if (lines.any { LOON_PROXY_LINE.containsMatchIn(it) }) {
            return SniffResult(SourceFormat.LOON_INI, reason = "含 Loon 节点行")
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
            "无法识别输入格式：不是 YAML / sing-box JSON / Loon INI / Quantumult X / URI 列表 / Base64 订阅$hintNote",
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
            if ('@' !in authority) return null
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

    private fun sniffJson(trimmed: String): SniffResult {
        if (SING_BOX_STRONG_KEY.containsMatchIn(trimmed)) {
            return SniffResult(SourceFormat.SING_BOX_JSON, reason = "含 sing-box 顶层键 outbounds/inbounds")
        }
        val weakHits = SING_BOX_WEAK_KEYS.count { it.containsMatchIn(trimmed) }
        if (weakHits >= 2) {
            return SniffResult(SourceFormat.SING_BOX_JSON, reason = "含 sing-box 顶层键组合（dns/route/experimental）")
        }
        return unknown(
            "format.json-unknown",
            "输入是 JSON，但缺少 sing-box 顶层键（outbounds/inbounds），无法确定其格式",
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
