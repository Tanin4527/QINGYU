package cc.tanin.qingyu.core.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.Locale

/**
 * IP-137 · 真实公网出口 / 地区 / 纯净度与 LAN 接口探测助手（纯 Kotlin / JVM，可单测）。
 *
 * 数据来源（全部为真实网络请求，严禁造假 / 演示数据）：
 * - 地区与 ISP/ASN：`https://ipapi.co/json/`（返回出口 IP、国家、城市、org/asn）；
 * - 公网 IPv4 / IPv6 分别补齐：`https://api4.ipify.org?format=json` /
 *   `https://api6.ipify.org?format=json`（只补地区接口未返回的那一族）；
 * - 可选风控 / 纯净度标记：`https://ipwho.is/` 的 `security` 字段
 *   （proxy / vpn / tor / hosting / anonymous），同时作为地区接口失败时的兜底。
 * - LAN IPv4 与接口名：[NetworkInterface] 真实枚举（wlan0 / eth0 / tun0 等）。
 *
 * 诚实降级原则：
 * - 总超时严格 <= [MAX_TIMEOUT_MS]（5s）：各子请求共享同一 deadline 并分片，
 *   任一子请求挂起都不会把总耗时拖过上限；
 * - 断网 / 受限 / 接口报错时对应字段为 null、状态降级为
 *   [Status.PARTIAL] / [Status.UNAVAILABLE]，纯净度无数据时显示「暂不可用」，
 *   绝不填充任何虚构 IP、地区或风控结论；
 * - 纯净度只如实转述上游标记（「检出标记：…」/「未检出…标记」），不做超出数据的断言。
 *
 * [probe] 为阻塞调用，调用方应在后台线程执行，不要在主线程调用。
 */
object ExitProbe {

    /** 总超时硬上限：5 秒。传入更大的 timeoutMs 也会被钳制到此值。 */
    const val MAX_TIMEOUT_MS = 5_000

    /** 无数据时的统一展示文案。 */
    const val UNAVAILABLE_LABEL = "暂不可用"

    const val GEO_URL = "https://ipapi.co/json/"
    const val IPV4_URL = "https://api4.ipify.org?format=json"
    const val IPV6_URL = "https://api6.ipify.org?format=json"
    const val PURITY_URL = "https://ipwho.is/"

    /** 探测完整度：地区+公网 IP 齐全 / 只有部分数据 / 公网数据全无。 */
    enum class Status { AVAILABLE, PARTIAL, UNAVAILABLE }

    /** 一块真实 LAN 接口与其 IPv4 地址（如 wlan0 / 192.168.1.23）。 */
    data class LanInterface(
        val name: String,
        val ipv4: String,
        val isVirtual: Boolean = false,
    ) {
        val label: String get() = "$name · $ipv4"
    }

    /**
     * 上游风控 / 纯净度标记。字段为 null 表示上游未提供该项（未知），
     * 不得当作 false 解读。
     */
    data class Purity(
        val proxy: Boolean? = null,
        val vpn: Boolean? = null,
        val tor: Boolean? = null,
        val hosting: Boolean? = null,
        val anonymous: Boolean? = null,
    ) {
        /** 是否至少拿到一项真实标记。 */
        val hasAnyData: Boolean
            get() = listOf(proxy, vpn, tor, hosting, anonymous).any { it != null }

        /** 被检出的标记名（仅 true 项）。 */
        val detectedFlags: List<String>
            get() = buildList {
                if (proxy == true) add("代理")
                if (vpn == true) add("VPN")
                if (tor == true) add("Tor")
                if (hosting == true) add("机房/托管")
                if (anonymous == true) add("匿名")
            }

        val label: String
            get() = when {
                !hasAnyData -> UNAVAILABLE_LABEL
                detectedFlags.isNotEmpty() -> "检出标记：" + detectedFlags.joinToString("、")
                else -> "未检出代理/VPN/Tor 标记"
            }
    }

    /** 地区接口解析结果；[ip] 已通过格式校验，非法地址会被丢弃为 null。 */
    data class GeoInfo(
        val ip: String? = null,
        val countryCode: String? = null,
        val countryName: String? = null,
        val region: String? = null,
        val city: String? = null,
        val isp: String? = null,
        val asn: String? = null,
    ) {
        val hasLocation: Boolean
            get() = !countryCode.isNullOrBlank() || !countryName.isNullOrBlank() ||
                !city.isNullOrBlank() || !region.isNullOrBlank()
    }

    /** ipwho.is 解析结果：地区（兜底）+ 纯净度标记。 */
    data class IpwhoInfo(
        val geo: GeoInfo,
        val purity: Purity,
    )

    /** 一次完整探测的结果；所有公网字段无数据时为 null，绝不造假。 */
    data class Result(
        val status: Status,
        val publicIpv4: String? = null,
        val publicIpv6: String? = null,
        val countryCode: String? = null,
        val countryName: String? = null,
        val region: String? = null,
        val city: String? = null,
        val isp: String? = null,
        val asn: String? = null,
        val purity: Purity? = null,
        val lanInterfaces: List<LanInterface> = emptyList(),
        /** 各子请求失败的简短原因（仅异常类型 / HTTP 码，不含敏感信息）。 */
        val errors: List<String> = emptyList(),
    ) {
        /** 首选公网 IP（IPv4 优先），无数据为 null。 */
        val primaryPublicIp: String? get() = publicIpv4 ?: publicIpv6

        /** 国旗 + 国家-城市，如「🇭🇰 香港-九龙」；无地区数据时为「暂不可用」。 */
        val locationLabel: String
            get() = formatLocation(countryCode, countryName, city, region)

        /** 纯净度文案；未拿到上游标记时为「暂不可用」。 */
        val purityLabel: String get() = purity?.label ?: UNAVAILABLE_LABEL

        /** ISP / ASN 文案，如「AS15169 · Google LLC」；无数据时为「暂不可用」。 */
        val ispLabel: String
            get() = listOfNotNull(asn, isp).joinToString(" · ")
                .ifBlank { UNAVAILABLE_LABEL }
    }

    /** 可注入的 HTTP GET，便于单测用假实现替换真实网络。 */
    fun interface Fetcher {
        /** 在 [timeoutMs] 内 GET [url] 并返回响应体；失败抛异常。 */
        fun get(url: String, timeoutMs: Int): String
    }

    /** 默认实现：HttpURLConnection，连接与读取超时都钳制在传入预算内。 */
    val defaultFetcher = Fetcher { url, timeoutMs ->
        val budget = timeoutMs.coerceAtLeast(1)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = budget
            readTimeout = budget
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Qingyu-ExitProbe/1.0")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            conn.inputStream.use { input ->
                // 先按字节拼齐再整体解码，避免多字节字符被分片截断。
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (out.size() + read > MAX_RESPONSE_BYTES) {
                        throw IOException("response too large")
                    }
                    out.write(buffer, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
        } finally {
            conn.disconnect()
        }
    }

    private const val MAX_RESPONSE_BYTES = 64 * 1024

    /**
     * 执行一次完整探测。总耗时严格 <= [MAX_TIMEOUT_MS]：
     * 地区接口最多占一半预算，IPv4/IPv6 补齐各占一小片并为纯净度预留时间，
     * 所有子请求共享同一 deadline。任何子请求失败只降级对应字段，永不抛异常。
     */
    fun probe(
        timeoutMs: Int = MAX_TIMEOUT_MS,
        fetcher: Fetcher = defaultFetcher,
        lanProvider: () -> List<LanInterface> = { readLanInterfaces() },
        clock: () -> Long = System::currentTimeMillis,
    ): Result {
        val budget = timeoutMs.coerceIn(1, MAX_TIMEOUT_MS)
        val deadline = clock() + budget
        fun remainingMs(): Int = (deadline - clock()).coerceIn(0L, budget.toLong()).toInt()

        val errors = mutableListOf<String>()
        var geo: GeoInfo? = null
        var ipv4: String? = null
        var ipv6: String? = null
        var purity: Purity? = null

        fun assignIp(ip: String?) {
            when {
                ip == null -> Unit
                isValidIpv4(ip) -> if (ipv4 == null) ipv4 = ip
                isValidIpv6(ip) -> if (ipv6 == null) ipv6 = ip
            }
        }

        // 1) 地区 + ISP/ASN（最多占一半预算，避免挂起吃光全部时间）。
        run {
            val slice = minOf(remainingMs(), maxOf(1, budget / 2))
            if (slice > 0) {
                geo = fetchOrNull("geo", GEO_URL, slice, fetcher, errors) { parseIpapi(it) }
                assignIp(geo?.ip)
            }
        }

        // 2) 补齐缺失的公网 IPv4 / IPv6（各一小片，为纯净度预留约 1/5 预算）。
        val purityReserve = minOf(1_000, budget / 5)
        for ((url, present) in listOf(IPV4_URL to (ipv4 != null), IPV6_URL to (ipv6 != null))) {
            if (present) continue
            val usable = remainingMs() - purityReserve
            if (usable <= 0) break
            val slice = minOf(usable, maxOf(1, budget / 4))
            val ip = fetchOrNull("ip", url, slice, fetcher, errors) { parseIpify(it) }
            assignIp(ip)
        }

        // 3) 纯净度标记（用剩余全部预算）；同时兜底补齐地区与出口 IP。
        run {
            val slice = remainingMs()
            if (slice > 0) {
                val info = fetchOrNull("purity", PURITY_URL, slice, fetcher, errors) {
                    parseIpwho(it)
                }
                if (info != null) {
                    if (info.purity.hasAnyData) purity = info.purity
                    geo = mergeGeo(geo, info.geo)
                    assignIp(info.geo.ip)
                }
            }
        }

        val lan = runCatching { sortLanInterfaces(lanProvider()) }
            .getOrElse {
                errors += "lan: ${it.javaClass.simpleName}"
                emptyList()
            }

        val hasPublicIp = ipv4 != null || ipv6 != null
        val status = when {
            hasPublicIp && geo?.hasLocation == true -> Status.AVAILABLE
            hasPublicIp || geo?.hasLocation == true -> Status.PARTIAL
            else -> Status.UNAVAILABLE
        }
        return Result(
            status = status,
            publicIpv4 = ipv4,
            publicIpv6 = ipv6,
            countryCode = geo?.countryCode,
            countryName = geo?.countryName,
            region = geo?.region,
            city = geo?.city,
            isp = geo?.isp,
            asn = geo?.asn,
            purity = purity,
            lanInterfaces = lan,
            errors = errors,
        )
    }

    private fun <T> fetchOrNull(
        stage: String,
        url: String,
        timeoutMs: Int,
        fetcher: Fetcher,
        errors: MutableList<String>,
        parse: (String) -> T?,
    ): T? {
        if (timeoutMs <= 0) return null
        return try {
            val parsed = parse(fetcher.get(url, timeoutMs))
            if (parsed == null) errors += "$stage: unparsable response"
            parsed
        } catch (e: Exception) {
            errors += "$stage: ${e.javaClass.simpleName}" +
                (e.message?.takeIf { it.startsWith("HTTP ") }?.let { " $it" } ?: "")
            null
        }
    }

    /** 主地区结果优先，空白字段用兜底结果补齐。 */
    private fun mergeGeo(primary: GeoInfo?, fallback: GeoInfo): GeoInfo {
        if (primary == null) return fallback
        fun pick(a: String?, b: String?): String? = a?.takeIf { it.isNotBlank() } ?: b
        return GeoInfo(
            ip = pick(primary.ip, fallback.ip),
            countryCode = pick(primary.countryCode, fallback.countryCode),
            countryName = pick(primary.countryName, fallback.countryName),
            region = pick(primary.region, fallback.region),
            city = pick(primary.city, fallback.city),
            isp = pick(primary.isp, fallback.isp),
            asn = pick(primary.asn, fallback.asn),
        )
    }

    // ------------------------------------------------------------------ 解析

    /** 解析 ipapi.co 响应；error 响应 / 非 JSON 返回 null，非法 IP 丢弃为 null。 */
    fun parseIpapi(json: String): GeoInfo? {
        val root = parseJsonObject(json) ?: return null
        if (boolField(root, "error") == true) return null
        val (asnFromOrg, ispFromOrg) = splitAsnOrg(strField(root, "org"))
        return GeoInfo(
            ip = validIpOrNull(strField(root, "ip")),
            countryCode = normalizeCountryCode(strField(root, "country_code")),
            countryName = strField(root, "country_name"),
            region = strField(root, "region"),
            city = strField(root, "city"),
            isp = ispFromOrg,
            asn = normalizeAsn(strField(root, "asn")) ?: asnFromOrg,
        )
    }

    /** 解析 ipwho.is 响应；success=false / 非 JSON 返回 null。 */
    fun parseIpwho(json: String): IpwhoInfo? {
        val root = parseJsonObject(json) ?: return null
        if (boolField(root, "success") == false) return null
        val connection = objField(root, "connection")
        val security = objField(root, "security")
        val asnRaw = connection?.let {
            strField(it, "asn") ?: longField(it, "asn")?.toString()
        }
        return IpwhoInfo(
            geo = GeoInfo(
                ip = validIpOrNull(strField(root, "ip")),
                countryCode = normalizeCountryCode(strField(root, "country_code")),
                countryName = strField(root, "country"),
                region = strField(root, "region"),
                city = strField(root, "city"),
                isp = connection?.let { strField(it, "isp") ?: strField(it, "org") },
                asn = normalizeAsn(asnRaw),
            ),
            purity = Purity(
                proxy = security?.let { boolField(it, "proxy") },
                vpn = security?.let { boolField(it, "vpn") },
                tor = security?.let { boolField(it, "tor") },
                hosting = security?.let { boolField(it, "hosting") },
                anonymous = security?.let { boolField(it, "anonymous") },
            ),
        )
    }

    /** 解析 ipify 响应 `{"ip":"…"}`；非法 / 缺失返回 null。 */
    fun parseIpify(json: String): String? {
        val root = parseJsonObject(json) ?: return null
        return validIpOrNull(strField(root, "ip"))
    }

    private fun parseJsonObject(json: String): JsonObject? =
        runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull()

    private fun strField(obj: JsonObject, key: String): String? =
        runCatching { obj[key]?.jsonPrimitive?.contentOrNull }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            ?.take(120)

    private fun boolField(obj: JsonObject, key: String): Boolean? =
        runCatching { obj[key]?.jsonPrimitive?.booleanOrNull }.getOrNull()

    private fun longField(obj: JsonObject, key: String): Long? =
        runCatching { obj[key]?.jsonPrimitive?.longOrNull }.getOrNull()

    private fun objField(obj: JsonObject, key: String): JsonObject? =
        runCatching { obj[key]?.jsonObject }.getOrNull()

    /** ipapi 的 org 形如 "AS15169 Google LLC" 或纯 ISP 名，拆出 ASN 与 ISP。 */
    private fun splitAsnOrg(org: String?): Pair<String?, String?> {
        if (org.isNullOrBlank()) return null to null
        val match = Regex("""^(AS\d+)\s+(.+)$""", RegexOption.IGNORE_CASE).find(org.trim())
        return if (match != null) {
            match.groupValues[1].uppercase(Locale.US) to match.groupValues[2].trim()
        } else {
            null to org.trim()
        }
    }

    private fun normalizeAsn(raw: String?): String? {
        val value = raw?.trim()?.uppercase(Locale.US) ?: return null
        return when {
            Regex("""^AS\d+$""").matches(value) -> value
            Regex("""^\d+$""").matches(value) -> "AS$value"
            else -> null
        }
    }

    private fun normalizeCountryCode(raw: String?): String? {
        val value = raw?.trim()?.uppercase(Locale.US) ?: return null
        return value.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
    }

    // ------------------------------------------------------------------ 格式化

    /** ISO 国家代码 → 国旗 emoji；非法代码返回空串。 */
    fun flagEmoji(countryCode: String?): String {
        val code = normalizeCountryCode(countryCode) ?: return ""
        return code.map { c -> String(Character.toChars(0x1F1E6 + (c - 'A'))) }
            .joinToString("")
    }

    /**
     * 国旗 + 国家-城市详细地区，如「🇭🇰 香港-九龙」「🇺🇸 美国-圣何塞」。
     * 国家名优先中文映射，其次上游英文名，再次国家代码；城市优先中文映射，
     * 城市与国家同名时改用地区（如香港-九龙）；全部缺失返回「暂不可用」。
     */
    fun formatLocation(
        countryCode: String?,
        countryName: String?,
        city: String?,
        region: String?,
    ): String {
        // UI-162：上游只给英文国家名、没给代码时，按常见英文名反查代码补国旗；
        // 反查不到就诚实回落英文名，不编造国旗。
        val code = normalizeCountryCode(countryCode)
            ?: countryName?.trim()?.lowercase(Locale.US)?.let { COUNTRY_CODES_BY_NAME_EN[it] }
        val country = code?.let { COUNTRY_NAMES_ZH[it] }
            ?: countryName?.trim()?.takeIf { it.isNotEmpty() }
            ?: code
        val cityDisplay = localizePlace(city)
        val regionDisplay = localizePlace(region)
        val place = when {
            cityDisplay == null -> regionDisplay
            country != null && cityDisplay == country && regionDisplay != null &&
                regionDisplay != cityDisplay -> regionDisplay
            else -> cityDisplay
        }
        val body = when {
            country != null && place != null && place != country -> "$country-$place"
            country != null -> country
            place != null -> place
            else -> return UNAVAILABLE_LABEL
        }
        val flag = flagEmoji(code)
        return if (flag.isEmpty()) body else "$flag $body"
    }

    /**
     * UI-173 中英双语地区：中文国家-城市后保留上游英文城市名，
     * 如「🇺🇸 美国-洛杉矶 Los Angeles」。未收录城市原样英文显示、不重复拼接；
     * 只有国家时补英文国家名（如「🇯🇵 日本 Japan」），无英文来源则只显示中文。
     * [formatLocation] 保持原有格式不变，供既有调用与单测使用。
     */
    fun formatLocationBilingual(
        countryCode: String?,
        countryName: String?,
        city: String?,
        region: String?,
    ): String {
        val base = formatLocation(countryCode, countryName, city, region)
        if (base == UNAVAILABLE_LABEL) return base
        val code = normalizeCountryCode(countryCode)
            ?: countryName?.trim()?.lowercase(Locale.US)?.let { COUNTRY_CODES_BY_NAME_EN[it] }
        val countryZh = code?.let { COUNTRY_NAMES_ZH[it] }
        val cityDisplay = localizePlace(city)
        val regionDisplay = localizePlace(region)
        val useRegion = cityDisplay != null && countryZh != null && cityDisplay == countryZh &&
            regionDisplay != null && regionDisplay != cityDisplay
        val placeDisplay = when {
            cityDisplay == null -> regionDisplay
            useRegion -> regionDisplay
            else -> cityDisplay
        }
        val placeEnglish = (if (useRegion || cityDisplay == null) region else city)
            ?.trim()?.takeIf { it.isNotEmpty() }
        if (placeDisplay != null && placeEnglish != null &&
            !placeEnglish.equals(placeDisplay, ignoreCase = true)
        ) {
            return "$base $placeEnglish"
        }
        if (placeDisplay == null && countryZh != null) {
            val countryEnglish = countryName?.trim()?.takeIf {
                it.isNotEmpty() && !it.equals(countryZh, ignoreCase = true)
            }
            if (countryEnglish != null) return "$base $countryEnglish"
        }
        return base
    }

    /** UI-173 单地名中英双语：收录城市「洛杉矶 Los Angeles」，未收录原样显示。 */
    fun formatPlaceBilingual(raw: String?): String {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return ""
        val zh = localizePlace(value) ?: return value
        return if (zh.equals(value, ignoreCase = true)) value else "$zh $value"
    }

    /** UI-173 国家中英双语：如「美国 United States」；缺一项时只显示已有的一项。 */
    fun formatCountryBilingual(countryCode: String?, countryName: String?): String {
        val code = normalizeCountryCode(countryCode)
            ?: countryName?.trim()?.lowercase(Locale.US)?.let { COUNTRY_CODES_BY_NAME_EN[it] }
        val zh = code?.let { COUNTRY_NAMES_ZH[it] }
        val en = countryName?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            zh != null && en != null && !zh.equals(en, ignoreCase = true) -> "$zh $en"
            zh != null -> zh
            en != null -> en
            else -> code.orEmpty()
        }
    }

    private fun localizePlace(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val key = value.lowercase(Locale.US).replace(Regex("\\s+"), " ")
        return PLACE_NAMES_ZH[key] ?: value
    }

    // ------------------------------------------------------------------ IP 校验

    fun isValidIpv4(ip: String?): Boolean {
        if (ip.isNullOrBlank()) return false
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.length == 1 || part[0] != '0') &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    fun isValidIpv6(ip: String?): Boolean {
        if (ip.isNullOrBlank()) return false
        val value = ip.trim().substringBefore('%')
        if (!value.contains(':')) return false
        if (value.count { it == ':' } > 7 && !value.contains("::")) return false
        // 允许末段内嵌 IPv4（如 ::ffff:192.0.2.1）。
        val groups = value.split(":")
        if (groups.size > 8) return false
        var emptyGroups = 0
        for ((index, group) in groups.withIndex()) {
            when {
                group.isEmpty() -> emptyGroups++
                group.contains('.') ->
                    if (index != groups.lastIndex || !isValidIpv4(group)) return false
                group.length > 4 || !group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } ->
                    return false
            }
        }
        // "::" 压缩至多出现一次。
        if (value.contains(":::")) return false
        if (value.split("::").size > 2) return false
        if (!value.contains("::") && emptyGroups > 0) return false
        return true
    }

    private fun validIpOrNull(ip: String?): String? =
        ip?.trim()?.takeIf { isValidIpv4(it) || isValidIpv6(it) }

    // ------------------------------------------------------------------ LAN

    /**
     * 真实枚举本机 LAN 接口：已启用、非回环接口上的非回环 / 非链路本地 IPv4。
     * 包含 tun0 等虚拟接口（[LanInterface.isVirtual] 标注），排序见 [sortLanInterfaces]。
     */
    fun readLanInterfaces(): List<LanInterface> {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val result = mutableListOf<LanInterface>()
        for (ni in interfaces) {
            val up = runCatching { ni.isUp }.getOrDefault(false)
            val loopback = runCatching { ni.isLoopback }.getOrDefault(true)
            if (!up || loopback) continue
            val addresses = ni.inetAddresses?.toList().orEmpty()
            for (addr in addresses) {
                if (addr !is Inet4Address) continue
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) {
                    continue
                }
                val ip = addr.hostAddress ?: continue
                if (!isValidIpv4(ip)) continue
                result += LanInterface(
                    name = ni.name ?: continue,
                    ipv4 = ip,
                    isVirtual = runCatching { ni.isVirtual }.getOrDefault(false),
                )
            }
        }
        return sortLanInterfaces(result)
    }

    /** wlan 优先、eth 次之、tun 等虚拟接口靠后；同名同址去重。 */
    fun sortLanInterfaces(list: List<LanInterface>): List<LanInterface> =
        list.distinctBy { it.name to it.ipv4 }
            .sortedWith(
                compareBy<LanInterface> { lanPriority(it.name) }
                    .thenBy { it.name }
                    .thenBy { it.ipv4 },
            )

    private fun lanPriority(name: String): Int {
        val lower = name.lowercase(Locale.US)
        return when {
            lower.startsWith("wlan") || lower.startsWith("wifi") || lower.startsWith("wl") -> 0
            lower.startsWith("eth") || lower.startsWith("en") -> 1
            lower.startsWith("tun") || lower.startsWith("utun") || lower.startsWith("ppp") -> 2
            else -> 3
        }
    }

    // ------------------------------------------------------------------ 中文名映射

    /** 常见国家/地区中文名；未收录时回落上游英文名，不造假。 */
    private val COUNTRY_NAMES_ZH: Map<String, String> = mapOf(
        "CN" to "中国", "HK" to "香港", "TW" to "台湾", "MO" to "澳门",
        "US" to "美国", "JP" to "日本", "KR" to "韩国", "SG" to "新加坡",
        "GB" to "英国", "DE" to "德国", "FR" to "法国", "NL" to "荷兰",
        "AU" to "澳大利亚", "CA" to "加拿大", "IN" to "印度", "RU" to "俄罗斯",
        "BR" to "巴西", "IT" to "意大利", "ES" to "西班牙", "CH" to "瑞士",
        "SE" to "瑞典", "NO" to "挪威", "FI" to "芬兰", "DK" to "丹麦",
        "PL" to "波兰", "TR" to "土耳其", "AE" to "阿联酋", "SA" to "沙特阿拉伯",
        "TH" to "泰国", "VN" to "越南", "MY" to "马来西亚", "ID" to "印度尼西亚",
        "PH" to "菲律宾", "NZ" to "新西兰", "MX" to "墨西哥", "AR" to "阿根廷",
        "ZA" to "南非", "EG" to "埃及", "IL" to "以色列", "UA" to "乌克兰",
        "CZ" to "捷克", "AT" to "奥地利", "BE" to "比利时", "IE" to "爱尔兰",
        "PT" to "葡萄牙", "GR" to "希腊", "HU" to "匈牙利", "RO" to "罗马尼亚",
        "BG" to "保加利亚", "HR" to "克罗地亚", "SK" to "斯洛伐克", "LT" to "立陶宛",
        "LV" to "拉脱维亚", "EE" to "爱沙尼亚", "IS" to "冰岛", "LU" to "卢森堡",
    )

    /** 常见城市/地区中文名（键为小写英文名）；未收录时原样显示上游名称。 */
    private val PLACE_NAMES_ZH: Map<String, String> = mapOf(
        "hong kong" to "香港", "kowloon" to "九龙", "kowloon city" to "九龙",
        "new territories" to "新界", "taipei" to "台北", "taichung" to "台中",
        "kaohsiung" to "高雄", "beijing" to "北京", "shanghai" to "上海",
        "shenzhen" to "深圳", "guangzhou" to "广州", "chengdu" to "成都",
        "hangzhou" to "杭州", "nanjing" to "南京", "wuhan" to "武汉",
        "xi'an" to "西安", "chongqing" to "重庆", "tianjin" to "天津",
        "san jose" to "圣何塞", "los angeles" to "洛杉矶", "new york" to "纽约",
        "san francisco" to "旧金山", "seattle" to "西雅图", "chicago" to "芝加哥",
        "dallas" to "达拉斯", "denver" to "丹佛", "atlanta" to "亚特兰大",
        "miami" to "迈阿密", "phoenix" to "凤凰城", "ashburn" to "阿什本",
        "tokyo" to "东京", "osaka" to "大阪", "nagoya" to "名古屋",
        "seoul" to "首尔", "busan" to "釜山", "singapore" to "新加坡",
        "london" to "伦敦", "frankfurt" to "法兰克福", "amsterdam" to "阿姆斯特丹",
        "paris" to "巴黎", "madrid" to "马德里", "milan" to "米兰",
        "zurich" to "苏黎世", "stockholm" to "斯德哥尔摩", "sydney" to "悉尼",
        "melbourne" to "墨尔本", "toronto" to "多伦多", "vancouver" to "温哥华",
        "montreal" to "蒙特利尔", "mumbai" to "孟买", "delhi" to "德里",
        "new delhi" to "新德里", "bangalore" to "班加罗尔", "bangkok" to "曼谷",
        "jakarta" to "雅加达", "kuala lumpur" to "吉隆坡", "manila" to "马尼拉",
        "ho chi minh city" to "胡志明市", "hanoi" to "河内", "dubai" to "迪拜",
        "moscow" to "莫斯科", "sao paulo" to "圣保罗", "auckland" to "奥克兰",
        // UI-162 补充常见出口城市（未收录仍原样显示上游名称）。
        "new york city" to "纽约", "fremont" to "弗里蒙特", "santa clara" to "圣克拉拉",
        "san diego" to "圣地亚哥", "sacramento" to "萨克拉门托", "portland" to "波特兰",
        "houston" to "休斯顿", "austin" to "奥斯汀", "las vegas" to "拉斯维加斯",
        "washington" to "华盛顿", "boston" to "波士顿", "philadelphia" to "费城",
        "columbus" to "哥伦布", "kansas city" to "堪萨斯城", "salt lake city" to "盐湖城",
        "minneapolis" to "明尼阿波利斯", "detroit" to "底特律", "nashville" to "纳什维尔",
        "charlotte" to "夏洛特", "orlando" to "奥兰多", "tampa" to "坦帕",
        "pittsburgh" to "匹兹堡", "cincinnati" to "辛辛那提", "cleveland" to "克利夫兰",
        "st. louis" to "圣路易斯", "baltimore" to "巴尔的摩", "richmond" to "里士满",
        "buffalo" to "布法罗", "honolulu" to "檀香山", "anchorage" to "安克雷奇",
        "kyoto" to "京都", "fukuoka" to "福冈", "sapporo" to "札幌",
        "incheon" to "仁川", "daejeon" to "大田", "taoyuan" to "桃园", "tainan" to "台南",
        "macau" to "澳门", "macao" to "澳门", "zhuhai" to "珠海", "xiamen" to "厦门",
        "berlin" to "柏林", "munich" to "慕尼黑", "hamburg" to "汉堡", "vienna" to "维也纳",
        "prague" to "布拉格", "warsaw" to "华沙", "budapest" to "布达佩斯",
        "bucharest" to "布加勒斯特", "sofia" to "索非亚", "zagreb" to "萨格勒布",
        "bratislava" to "布拉迪斯拉发", "vilnius" to "维尔纽斯", "riga" to "里加",
        "tallinn" to "塔林", "reykjavik" to "雷克雅未克", "luxembourg" to "卢森堡",
        "brussels" to "布鲁塞尔", "dublin" to "都柏林", "lisbon" to "里斯本",
        "athens" to "雅典", "rome" to "罗马", "barcelona" to "巴塞罗那",
        "valencia" to "瓦伦西亚", "marseille" to "马赛", "lyon" to "里昂",
        "geneva" to "日内瓦", "oslo" to "奥斯陆", "copenhagen" to "哥本哈根",
        "gothenburg" to "哥德堡", "perth" to "珀斯", "brisbane" to "布里斯班",
        "adelaide" to "阿德莱德", "wellington" to "惠灵顿", "christchurch" to "基督城",
        "calgary" to "卡尔加里", "ottawa" to "渥太华", "edmonton" to "埃德蒙顿",
        "mexico city" to "墨西哥城", "buenos aires" to "布宜诺斯艾利斯",
        "johannesburg" to "约翰内斯堡", "cape town" to "开普敦", "cairo" to "开罗",
        "tel aviv" to "特拉维夫", "kyiv" to "基辅", "kiev" to "基辅",
        "chennai" to "金奈", "hyderabad" to "海得拉巴", "pune" to "浦那",
        "kolkata" to "加尔各答", "ahmedabad" to "艾哈迈达巴德", "surat" to "苏拉特",
        "istanbul" to "伊斯坦布尔", "ankara" to "安卡拉", "riyadh" to "利雅得",
        "jeddah" to "吉达", "doha" to "多哈", "kuwait city" to "科威特城",
        "muscat" to "马斯喀特", "karachi" to "卡拉奇", "lahore" to "拉合尔",
        "dhaka" to "达卡", "colombo" to "科伦坡", "kathmandu" to "加德满都",
        "yangon" to "仰光", "phnom penh" to "金边", "vientiane" to "万象",
        "surabaya" to "泗水", "bandung" to "万隆", "medan" to "棉兰",
        "cebu city" to "宿务", "davao city" to "达沃", "penang" to "槟城",
        "johor bahru" to "新山", "chiang mai" to "清迈", "pattaya" to "芭堤雅",
        "da nang" to "岘港", "can tho" to "芹苴",
    )

    /** 常见英文国家名 → ISO 代码（键为小写）；仅用于上游缺代码时补国旗与中文名。 */
    private val COUNTRY_CODES_BY_NAME_EN: Map<String, String> = mapOf(
        "china" to "CN", "hong kong" to "HK", "taiwan" to "TW", "macau" to "MO",
        "macao" to "MO", "united states" to "US", "united states of america" to "US",
        "usa" to "US", "japan" to "JP", "south korea" to "KR", "korea" to "KR",
        "singapore" to "SG", "united kingdom" to "GB", "great britain" to "GB",
        "germany" to "DE", "france" to "FR", "netherlands" to "NL", "australia" to "AU",
        "canada" to "CA", "india" to "IN", "russia" to "RU", "brazil" to "BR",
        "italy" to "IT", "spain" to "ES", "switzerland" to "CH", "sweden" to "SE",
        "norway" to "NO", "finland" to "FI", "denmark" to "DK", "poland" to "PL",
        "turkey" to "TR", "united arab emirates" to "AE", "saudi arabia" to "SA",
        "thailand" to "TH", "vietnam" to "VN", "malaysia" to "MY", "indonesia" to "ID",
        "philippines" to "PH", "new zealand" to "NZ", "mexico" to "MX",
        "argentina" to "AR", "south africa" to "ZA", "egypt" to "EG", "israel" to "IL",
        "ukraine" to "UA", "czechia" to "CZ", "czech republic" to "CZ", "austria" to "AT",
        "belgium" to "BE", "ireland" to "IE", "portugal" to "PT", "greece" to "GR",
        "hungary" to "HU", "romania" to "RO", "bulgaria" to "BG", "croatia" to "HR",
        "slovakia" to "SK", "lithuania" to "LT", "latvia" to "LV", "estonia" to "EE",
        "iceland" to "IS", "luxembourg" to "LU",
    )
}
