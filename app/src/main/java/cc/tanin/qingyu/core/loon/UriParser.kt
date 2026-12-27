package cc.tanin.qingyu.core.loon

import java.util.Base64
import cc.tanin.qingyu.core.model.NodeItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.net.URLDecoder
import java.util.Locale
import kotlin.math.abs

/**
 * 节点分享链接解析（v0.8.1 原型 `parseShareUri()` 的 Kotlin 移植）。
 *
 * 支持：ss:// · vmess:// · vless:// · trojan:// · hysteria2:// / hy2://
 * 全部在本机内存完成，不发出任何网络请求。
 */
object UriParser {

    data class ParsedUriNode(
        val name: String,
        val code: String,
        val proto: String,
        val host: String,
        val sni: String = "",
        val alpn: String = "",
        val mport: String = "",
        val hopInterval: String = "",
        val pinSHA256: String = "",
        val uuid: String = "",
        val password: String = "",
        val cipher: String = "",
        val transport: String = "tcp",
        val wsPath: String = "",
        val wsHost: String = "",
        val flow: String = "",
        val realityPublicKey: String = "",
        val realityShortId: String = "",
        val tls: Boolean = false,
        val obfsPassword: String = "",
        // ---- v0.3.0：Clash YAML / Quantumult X 解析补充字段（URI 解析默认值不变） ----
        val skipCert: Boolean = false,
        val udp: Boolean = true,
        /** 非空表示该节点类型 / 字段暂不支持导出为 mihomo 节点（解析器会放进 skippedProxies）。 */
        val unsupportedReason: String = "",
    )

    data class ParseResult(
        val ok: Boolean,
        val node: ParsedUriNode? = null,
        val error: String = "",
        val raw: String = "",
    )

    private val schemeRegex = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://")

    fun parseLines(text: String): List<ParseResult> =
        text.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }.map { parseLine(it) }

    fun parseLine(rawLine: String): ParseResult {
        val raw = rawLine.trim()
        if (raw.isEmpty()) return ParseResult(false, error = "空行", raw = raw)
        val m = schemeRegex.find(raw) ?: return ParseResult(false, error = "不是 URI 分享链接", raw = raw)
        val scheme = m.groupValues[1].lowercase()
        return try {
            when (scheme) {
                "vmess" -> parseVmess(raw, m.value.length)
                "hysteria2", "hy2" -> parseHysteria2(raw, m.value.length)
                "ss" -> parseShadowsocks(raw, m.value.length)
                "vless", "trojan" -> parseStandard(raw, m.value.length, scheme)
                else -> ParseResult(false, error = "暂不支持 $scheme:// 格式", raw = raw)
            }
        } catch (t: Throwable) {
            ParseResult(false, error = "解析失败：${t.message ?: "格式错误"}", raw = raw)
        }
    }

    // ------------------------------------------------------------------ vmess

    private fun parseVmess(raw: String, schemeLen: Int): ParseResult {
        val body = raw.substring(schemeLen).substringBefore("#")
        val txt = decodeBase64(body)
            ?: return ParseResult(false, error = "vmess 内容不是有效的 Base64", raw = raw)
        // v0.3.0：vmess 的 JSON 载荷改用 kotlinx.serialization 解析（不再依赖 android 的 org.json），
        // 纯 JVM 单元测试可直接验证 Base64 订阅解析。
        val j: JsonObject = runCatching { Json.parseToJsonElement(txt).jsonObject }.getOrNull()
            ?: return ParseResult(false, error = "vmess 内容不是有效的 JSON", raw = raw)
        fun optStr(key: String): String {
            val el = j[key] ?: return ""
            return when (el) {
                is JsonPrimitive -> el.contentOrNull ?: ""
                else -> el.toString()
            }
        }
        val name = optStr("ps").ifBlank { optStr("remark") }.ifBlank { "VMess 节点" }
        val host = optStr("add").trim()
        val port = optStr("port").toIntOrNull() ?: 443
        if (host.isEmpty()) return ParseResult(false, error = "vmess 缺少服务器地址", raw = raw)
        val tls = optStr("tls").lowercase() == "tls" || optStr("tls") == "true"
        val net = optStr("net").ifBlank { "tcp" }
        val node = ParsedUriNode(
            name = name,
            code = guessCode(name),
            proto = "VMess",
            host = "$host:$port",
            sni = optStr("sni").ifBlank { optStr("host") },
            uuid = optStr("id"),
            cipher = optStr("scy").ifBlank { "auto" },
            transport = net,
            wsPath = optStr("path"),
            wsHost = optStr("host"),
            tls = tls,
        )
        return ParseResult(true, node = node, raw = raw)
    }

    // -------------------------------------------------------------- hysteria2

    private fun parseHysteria2(raw: String, schemeLen: Int): ParseResult {
        val body0 = raw.substring(schemeLen)
        var body = body0
        var name = ""
        val hi = body.indexOf('#')
        if (hi >= 0) {
            name = safeDecode(body.substring(hi + 1)).trim()
            body = body.substring(0, hi)
        }
        var qpart = ""
        val qi = body.indexOf('?')
        if (qi >= 0) {
            qpart = body.substring(qi + 1)
            body = body.substring(0, qi)
        }
        val at = body.lastIndexOf('@')
        val userInfo = if (at >= 0) body.substring(0, at) else ""
        val hp = splitHostPort(if (at >= 0) body.substring(at + 1) else body)
        if (hp.first.isEmpty()) return ParseResult(false, error = "hysteria2 缺少服务器地址", raw = raw)
        val q = parseQuery(qpart)
        if (name.isEmpty()) name = "${hp.first}:${hp.second}"
        val tlsProfileSni = q["sni"] ?: q["peer"] ?: ""
        val node = ParsedUriNode(
            name = name,
            code = guessCode(name),
            proto = "Hysteria2",
            host = "${hp.first}:${hp.second}",
            sni = tlsProfileSni,
            alpn = q["alpn"] ?: "",
            mport = q["mport"] ?: q["ports"] ?: "",
            hopInterval = q["hopInterval"] ?: q["hop-interval"] ?: "",
            pinSHA256 = q["pinSHA256"] ?: q["pin"] ?: q["tls-cert-sha256"] ?: "",
            password = safeDecode(userInfo),
            obfsPassword = q["obfs-password"] ?: "",
            tls = true,
        )
        return ParseResult(true, node = node, raw = raw)
    }

    // ------------------------------------------------------------ shadowsocks

    private fun parseShadowsocks(raw: String, schemeLen: Int): ParseResult {
        var body = raw.substring(schemeLen)
        var name = ""
        val hi = body.indexOf('#')
        if (hi >= 0) {
            name = safeDecode(body.substring(hi + 1)).trim()
            body = body.substring(0, hi)
        }
        val qi = body.indexOf('?')
        if (qi >= 0) body = body.substring(0, qi)
        body = body.trimEnd('/')

        var userInfo = ""
        var hostport: String
        val at = body.lastIndexOf('@')
        if (at >= 0) {
            userInfo = body.substring(0, at)
            hostport = body.substring(at + 1)
        } else {
            val dec = decodeBase64(body)
                ?: return ParseResult(false, error = "ss 内容不是有效的 Base64", raw = raw)
            val decAt = dec.lastIndexOf('@')
            if (decAt < 0) return ParseResult(false, error = "ss 内容不是有效的 Base64", raw = raw)
            userInfo = dec.substring(0, decAt)
            hostport = dec.substring(decAt + 1)
        }
        val hp = splitHostPort(hostport)
        if (hp.first.isEmpty()) return ParseResult(false, error = "ss 缺少服务器地址", raw = raw)
        if (name.isEmpty()) name = "${hp.first}:${hp.second}"

        val decodedUser = decodeBase64(userInfo) ?: safeDecode(userInfo)
        val colon = decodedUser.indexOf(':')
        val cipher = if (colon > 0) decodedUser.substring(0, colon) else ""
        val password = if (colon > 0) decodedUser.substring(colon + 1) else decodedUser
        val node = ParsedUriNode(
            name = name,
            code = guessCode(name),
            proto = "Shadowsocks",
            host = "${hp.first}:${hp.second}",
            password = password,
            cipher = cipher,
        )
        return ParseResult(true, node = node, raw = raw)
    }

    // ------------------------------------------------------------ vless/trojan

    private fun parseStandard(raw: String, schemeLen: Int, scheme: String): ParseResult {
        var body = raw.substring(schemeLen)
        var name = ""
        val hi = body.indexOf('#')
        if (hi >= 0) {
            name = safeDecode(body.substring(hi + 1)).trim()
            body = body.substring(0, hi)
        }
        var qpart = ""
        val qi = body.indexOf('?')
        if (qi >= 0) {
            qpart = body.substring(qi + 1)
            body = body.substring(0, qi)
        }
        body = body.trimEnd('/')
        val at = body.lastIndexOf('@')
        val userInfo = safeDecode(if (at >= 0) body.substring(0, at) else "")
        val hp = splitHostPort(if (at >= 0) body.substring(at + 1) else body)
        if (hp.first.isEmpty()) return ParseResult(false, error = "$scheme 缺少服务器地址", raw = raw)
        if (name.isEmpty()) name = hp.first
        val q = parseQuery(qpart)
        val security = (q["security"] ?: "").lowercase()
        val node = ParsedUriNode(
            name = name,
            code = guessCode(name),
            proto = if (scheme == "vless") "VLESS" else "Trojan",
            host = "${hp.first}:${hp.second}",
            sni = q["sni"] ?: q["peer"] ?: "",
            alpn = q["alpn"] ?: "",
            mport = q["mport"] ?: q["ports"] ?: "",
            hopInterval = q["hopInterval"] ?: q["hop-interval"] ?: "",
            pinSHA256 = q["pinSHA256"] ?: q["tls-cert-sha256"] ?: "",
            uuid = if (scheme == "vless") userInfo else "",
            password = if (scheme == "trojan") userInfo else "",
            transport = q["type"] ?: "tcp",
            wsPath = q["path"] ?: "",
            wsHost = q["host"] ?: "",
            flow = q["flow"] ?: "",
            realityPublicKey = q["pbk"] ?: "",
            realityShortId = q["sid"] ?: "",
            tls = security == "tls" || security == "reality" || scheme == "trojan",
        )
        return ParseResult(true, node = node, raw = raw)
    }

    // ------------------------------------------------------------------ utils

    fun toNodeItem(p: ParsedUriNode, id: String, ms: Int): NodeItem = NodeItem(
        id = id,
        code = p.code,
        name = p.name,
        proto = p.proto,
        host = p.host,
        ms = ms,
        source = "local",
        sni = p.sni,
        alpn = p.alpn,
        mport = p.mport,
        hopInterval = p.hopInterval,
        pinSHA256 = p.pinSHA256,
        uuid = p.uuid,
        password = p.password,
        cipher = p.cipher,
        transport = p.transport,
        wsPath = p.wsPath,
        wsHost = p.wsHost,
        flow = p.flow,
        realityPublicKey = p.realityPublicKey,
        realityShortId = p.realityShortId,
        tls = p.tls,
        obfsPassword = p.obfsPassword,
        skipCert = p.skipCert,
        udp = p.udp,
    )

    fun decodeBase64(input: String): String? {
        // v0.3.0：改用 JDK 的 java.util.Base64（minSdk 26 起可用），不依赖 android.util.Base64，
        // 便于 JVM 单元测试直接验证 Base64 订阅解码；容错 URL-safe / 缺 = 补位 / 换行空白。
        var s = input.trim().replace('-', '+').replace('_', '/').replace(Regex("\\s+"), "").trimEnd('=')
        if (s.isEmpty()) return null
        while (s.length % 4 != 0) s += "="
        val bytes = runCatching { Base64.getDecoder().decode(s) }
            .recoverCatching { Base64.getMimeDecoder().decode(s) }
            .getOrNull() ?: return null
        return runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
    }

    fun safeDecode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    fun parseQuery(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        qs.split('&').forEach { kv ->
            if (kv.isNotEmpty()) {
                val ix = kv.indexOf('=')
                val k = if (ix >= 0) kv.substring(0, ix) else kv
                val v = if (ix >= 0) kv.substring(ix + 1) else ""
                out[safeDecode(k).replace('+', ' ')] = safeDecode(v).replace('+', ' ')
            }
        }
        return out
    }

    fun splitHostPort(hp: String): Pair<String, Int> {
        val s = hp.trimEnd('/').trim()
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end > 0) {
                val host = s.substring(1, end)
                val rest = s.substring(end + 1).removePrefix(":")
                val port = rest.toIntOrNull() ?: 443
                return host to port
            }
        }
        val ix = s.lastIndexOf(':')
        if (ix > 0) {
            val port = s.substring(ix + 1).toIntOrNull()
            if (port != null) return s.substring(0, ix) to port
        }
        return s to 443
    }

    /** 数字 + 流量单位（"114.53 GB" 的 GB 是流量单位，不是英国）与时长单位（"24 天"）。 */
    private val numericUnitRegex = Regex("(?i)\\d+(?:\\.\\d+)?\\s*(?:[KMGT]i?B|[KMGT]B|B)\\b")
    private val durationUnitRegex = Regex("\\d+\\s*(?:天|日|小时|分钟|个月|年|周)")

    /** 中文别名 / 完整英文国家地区名（可信度最高，直接命中）。 */
    private val regionWordPatterns: List<Pair<Regex, String>> = listOf(
        Regex("香港|Hong\\s?Kong|HongKong", RegexOption.IGNORE_CASE) to "HK",
        Regex("日本|Japan|东京|東京|大阪|Tokyo|Osaka", RegexOption.IGNORE_CASE) to "JP",
        Regex("新加坡|狮城|Singapore", RegexOption.IGNORE_CASE) to "SG",
        Regex("美国|美國|United\\s?States|USA|洛杉矶|硅谷|西雅图|圣何塞|纽约|芝加哥|达拉斯|Los\\s?Angeles|Seattle|San\\s?Jose|New\\s?York|Chicago", RegexOption.IGNORE_CASE) to "US",
        Regex("台湾|臺灣|台灣|Taiwan|台北", RegexOption.IGNORE_CASE) to "TW",
        Regex("韩国|韓國|Korea|首尔|首爾|Seoul", RegexOption.IGNORE_CASE) to "KR",
        Regex("英国|英國|Britain|London|伦敦|曼彻斯特", RegexOption.IGNORE_CASE) to "GB",
        Regex("德国|德國|Germany|法兰克福|Frankfurt", RegexOption.IGNORE_CASE) to "DE",
        Regex("法国|法國|France|巴黎|Paris", RegexOption.IGNORE_CASE) to "FR",
        Regex("加拿大|Canada|多伦多|温哥华|Toronto|Vancouver", RegexOption.IGNORE_CASE) to "CA",
        Regex("荷兰|荷蘭|Netherlands|Amsterdam|阿姆斯特丹", RegexOption.IGNORE_CASE) to "NL",
        Regex("澳大利亚|澳洲|Australia|Sydney|悉尼", RegexOption.IGNORE_CASE) to "AU",
        Regex("俄罗斯|俄羅斯|Russia|莫斯科|Moscow", RegexOption.IGNORE_CASE) to "RU",
        Regex("印度|India|Mumbai", RegexOption.IGNORE_CASE) to "IN",
        Regex("土耳其|Turkey|Istanbul", RegexOption.IGNORE_CASE) to "TR",
        Regex("马来西亚|馬來西亞|Malaysia", RegexOption.IGNORE_CASE) to "MY",
        Regex("泰国|泰國|Thailand|Bangkok", RegexOption.IGNORE_CASE) to "TH",
        Regex("越南|Vietnam", RegexOption.IGNORE_CASE) to "VN",
        Regex("菲律宾|菲律賓|Philippines", RegexOption.IGNORE_CASE) to "PH",
        Regex("印尼|印度尼西亚|Indonesia", RegexOption.IGNORE_CASE) to "ID",
        Regex("澳门|澳門|Macau|Macao", RegexOption.IGNORE_CASE) to "MO",
        Regex("阿根廷|Argentina", RegexOption.IGNORE_CASE) to "AR",
        Regex("巴西|Brazil", RegexOption.IGNORE_CASE) to "BR",
        Regex("意大利|義大利|Italy|米兰", RegexOption.IGNORE_CASE) to "IT",
        Regex("西班牙|Spain|马德里", RegexOption.IGNORE_CASE) to "ES",
        Regex("瑞典|Sweden", RegexOption.IGNORE_CASE) to "SE",
        Regex("瑞士|Switzerland", RegexOption.IGNORE_CASE) to "CH",
        Regex("奥地利|Austria", RegexOption.IGNORE_CASE) to "AT",
        Regex("比利时|Belgium", RegexOption.IGNORE_CASE) to "BE",
        Regex("波兰|Poland", RegexOption.IGNORE_CASE) to "PL",
        Regex("乌克兰|Ukraine", RegexOption.IGNORE_CASE) to "UA",
        Regex("芬兰|Finland", RegexOption.IGNORE_CASE) to "FI",
        Regex("挪威|Norway", RegexOption.IGNORE_CASE) to "NO",
        Regex("丹麦|Denmark", RegexOption.IGNORE_CASE) to "DK",
        Regex("爱尔兰|Ireland", RegexOption.IGNORE_CASE) to "IE",
        Regex("新西兰|紐西蘭|New\\s?Zealand", RegexOption.IGNORE_CASE) to "NZ",
        Regex("南非|South\\s?Africa", RegexOption.IGNORE_CASE) to "ZA",
        Regex("墨西哥|Mexico", RegexOption.IGNORE_CASE) to "MX",
        Regex("智利|Chile", RegexOption.IGNORE_CASE) to "CL",
        Regex("阿联酋|迪拜|Dubai|UAE", RegexOption.IGNORE_CASE) to "AE",
        Regex("沙特|Saudi", RegexOption.IGNORE_CASE) to "SA",
        Regex("以色列|Israel", RegexOption.IGNORE_CASE) to "IL",
        Regex("埃及|Egypt", RegexOption.IGNORE_CASE) to "EG",
        Regex("哈萨克|Kazakhstan", RegexOption.IGNORE_CASE) to "KZ",
    )

    /** 独立的两字母国家/地区代码（必须词边界，避免 Russia→US、update→DE、in/it 等英文单词误判）。 */
    private val latinCodeRegex = Regex(
        "(?i)(?<![A-Za-z])(HK|JP|SG|US|TW|KR|UK|GB|DE|FR|CA|NL|AU|RU|IN|TR|MY|TH|VN|PH|ID|MO|AR|BR|IT|ES|SE|CH|AT|BE|PL|UA|FI|NO|DK|IE|NZ|ZA|MX|CL|AE|SA|IL|EG|KZ)(?![A-Za-z])"
    )
    private val latinCodeMap = mapOf(
        "UK" to "GB",
    )

    /**
     * 地区 / 国家代码猜测（v0.3.4 修复乱配国旗）：
     * - 先剥离「114.53 GB / 24 天」这类流量、时长单位，避免把单位 GB 当成英国；
     * - 中文别名与完整英文国名优先；
     * - 两字母代码要求词边界，且只认全大写（US / HK / GB）或紧邻数字（us01 / hk-1）的写法，
     *   避免 Russia→US、update→DE、URL→UR、in/it/no 等英文单词误命中；
     * - 无任何真实地区命中时统一返回未知代码 "UR"。
     */
    fun guessCode(name: String): String {
        if (name.isBlank()) return "UR"
        val s = name.replace(numericUnitRegex, " ").replace(durationUnitRegex, " ")
        for ((regex, code) in regionWordPatterns) if (regex.containsMatchIn(s)) return code
        for (m in latinCodeRegex.findAll(s)) {
            val token = m.groupValues[1]
            val upper = token.uppercase(Locale.US)
            val start = m.range.first
            val end = m.range.last
            val prev = if (start > 0) s[start - 1] else ' '
            val next = if (end + 1 < s.length) s[end + 1] else ' '
            val isUpperToken = token == upper
            val attachedToDigit = prev.isDigit() || next.isDigit()
            if (!isUpperToken && !attachedToDigit) continue
            return latinCodeMap[upper] ?: upper
        }
        return "UR"
    }

    /**
     * 本地延迟估算（原型 fakeLatency 的移植）：
     * 仅在 mihomo 内核未运行时作为「本地估算」兜底（日志会如实标注）；连接后测速由 /proxies/{node}/delay 实测。
     */
    fun estimateLatency(code: String, seed: String): Int {
        val base = when (code.uppercase()) {
            "HK" -> 29
            "TW" -> 68
            "JP" -> 58
            "SG" -> 45
            "KR" -> 82
            "US" -> 150
            "GB" -> 190
            "DE" -> 200
            "FR" -> 205
            "CA" -> 170
            "NL" -> 210
            else -> 120
        }
        val jitter = abs((seed.hashCode() + code.hashCode()) % 24) - 10
        return (base + jitter).coerceAtLeast(5)
    }
}
