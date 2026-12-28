package cc.tanin.qingyu.core.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 轻羽 v0.3.5 · 安全 DNS（纯 JVM 可单测，不依赖 android.*）。
 *
 * 背景：Root `/dev/tun` 模式下轻羽自身被 `tun.exclude-package` 豁免（防路由环路），
 * App 进程的 OkHttp 直连请求走系统 DNS；在中国电信网络上 `*.workers.dev`（qingyu-relay）与部分 GitHub 域名
 * 会被 DNS 污染成 Facebook 的 IPv6 黑洞段 `2a03:2880:*`（典型 `2a03:2880:f131:83:face:b00c:0:25de`），
 * 导致心跳 / 更新下载 100% 超时。
 *
 * v0.3.10：电信 / 漫游网络还会把 `*.workers.dev` 污染成**假 IPv4**（如 Twitter/X 的 `199.59.148.247`、
 * `104.244.42.*`、Facebook 的 `31.13.*` 等），系统 DNS 返回了「看起来正常」的 IPv4，导致旧逻辑直接采信、
 * 根本没切 DoH。现改为：
 * - [isPoisonedIp] 扩展常见运营商 / GFW 假 IPv4 前缀；
 * - [isDohFirstHost] 对 `*.workers.dev` **DoH 优先**：先查 DoH 拿干净 A 记录，拿到就直接返回、完全不信系统 DNS；
 *   DoH 全部失败才回落到过滤后的系统 DNS。
 *
 * 本文件提供：
 * 1. [isPoisonedIp]：识别已知污染 / 黑洞地址（`2a03:2880:*`、`face:b00c` hextet、回环 / 链路本地 / 已知欺骗 IPv4
 *    与假 IPv4 前缀）；
 * 2. [filterAndOrderHosts] / [filterAndOrderAddresses]：过滤污染地址，并把 IPv4 排在 IPv6 前面；
 * 3. [SafeDns]：OkHttp 自定义 `Dns`——`*.workers.dev` DoH 优先；其余主机系统 DNS 结果过滤 + IPv4 优先；
 *    系统 DNS 没有可用 IPv4（被污染 / 超时 / 只有 IPv6）时自动回退到 DoH（`https://223.5.5.5/dns-query`、
 *    `https://1.1.1.1/dns-query` 标准 wire-format，以及 `https://dns.alidns.com/resolve` /
 *    `https://1.1.1.1/dns-query` 的 JSON API）。
 */
object RelayDns {

    /** 运营商 DNS 污染常返回的 Facebook IPv6 黑洞段（如 2a03:2880:f131:83:face:b00c:0:25de）。 */
    val POISONED_IPV6_PREFIXES = listOf("2a03:2880:")

    /** Facebook 在 IPv6 地址里埋的彩蛋 hextet（face:b00c），被用作污染 AAAA 的典型特征。 */
    const val POISONED_HEXTET_A = "face"
    const val POISONED_HEXTET_B = "b00c"

    /** 已知被公开 DNS 用作黑洞 / 欺骗的 IPv4（含回环与 0.0.0.0）。 */
    val POISONED_IPV4 = setOf(
        "0.0.0.0",
        "127.0.0.1",
        "59.24.4.173",
        "59.24.3.173",
        "243.185.187.39",
        "243.185.187.30",
        "46.82.174.68",
        "78.16.49.15",
        "8.7.198.45",
        "37.61.54.158",
        "93.46.8.89",
    )

    /**
     * v0.3.10：运营商 / GFW 假 IPv4 前缀（把 `*.workers.dev` 等域名污染成 Twitter/X、Facebook 的 IP 段）。
     * 典型现场：`qingyu-relay.tanin4527.workers.dev` 被解析成 `199.59.148.247`（Twitter/X 段）。
     * DNS-48：日版 S20 直连 `*.workers.dev` 还会被污染成 Dropbox 网段 `108.160.165.212`（108.160.165.0/24）导致超时，
     * 一并拉黑该 /24，命中后由 SafeDns 过滤并回退 DoH。
     */
    val POISONED_IPV4_PREFIXES = listOf(
        "108.160.165.",
        "199.59.148.",
        "199.59.149.",
        "199.59.150.",
        "104.244.42.",
        "104.244.43.",
        "31.13.",
        "157.240.",
        "69.63.",
        "173.252.",
    )

    /** v0.3.10：这些后缀的域名直接 DoH 优先（绕开系统 DNS，拿到干净 IPv4 就返回、不信系统 DNS）。 */
    const val DOH_FIRST_SUFFIX = ".workers.dev"

    /** v0.3.10：是否 DoH 优先主机（`*.workers.dev`，大小写不敏感）。 */
    fun isDohFirstHost(host: String): Boolean {
        val h = host.trim().lowercase(Locale.US).trimEnd('.')
        return h.endsWith(DOH_FIRST_SUFFIX)
    }

    /** DoH（标准 wire-format GET）端点：IP 字面量，不依赖系统 DNS。 */
    val DOH_WIRE_ENDPOINTS = listOf(
        "https://223.5.5.5/dns-query",
        "https://1.1.1.1/dns-query",
    )

    /** DoH JSON API 兜底端点（`?name=&type=A`）。 */
    val DOH_JSON_ENDPOINTS = listOf(
        "https://dns.alidns.com/resolve",
        "https://1.1.1.1/dns-query",
    )

    // ------------------------------------------------------------ 污染识别

    /** 是否是已知的 DNS 污染 / 黑洞 / 不可达地址。 */
    fun isPoisonedIp(ip: String): Boolean {
        val raw = ip.trim().trim('"').removePrefix("[").removeSuffix("]").substringBefore('%').lowercase(Locale.US)
        if (raw.isEmpty()) return true
        if (raw.contains(':')) {
            val groups = expandIpv6(raw) ?: return true
            // :: 与 ::1
            if (groups.all { it == "0" }) return true
            if (groups.subList(0, 7).all { it == "0" } && groups[7] == "1") return true
            // 链路本地 fe80::/10（fe80–febf）
            val first = groups[0].toIntOrNull(16) ?: return true
            if (first in 0xfe80..0xfebf) return true
            // 电信 DNS 污染 *.workers.dev 返回的 Facebook IPv6 段
            if (groups[0] == "2a03" && groups[1] == "2880") return true
            // face:b00c 彩蛋 hextet（任意位置相邻出现）
            for (i in 0..6) {
                if (groups[i] == POISONED_HEXTET_A && groups[i + 1] == POISONED_HEXTET_B) return true
            }
            return false
        }
        if (!isIpv4Literal(raw)) return false
        if (raw.startsWith("127.")) return true
        if (raw in POISONED_IPV4) return true
        return POISONED_IPV4_PREFIXES.any { raw.startsWith(it) }
    }

    /** 是否是 IPv4 字面量（严格四段 0..255）。 */
    fun isIpv4Literal(host: String): Boolean {
        val parts = host.trim().split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && (p.toIntOrNull() ?: -1) in 0..255
        }
    }

    /** 是否是 IPv4 / IPv6 字面量。 */
    fun isIpLiteral(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        if (h.isEmpty()) return false
        if (isIpv4Literal(h)) return true
        return h.contains(':') && expandIpv6(h.substringBefore('%').lowercase(Locale.US)) != null
    }

    /** 展开 IPv6（支持 `::` 压缩与内嵌 IPv4 尾部）为 8 个去前导零的十六进制 hextet；非法返回 null。 */
    internal fun expandIpv6(raw: String): List<String>? {
        var s = raw.trim().lowercase(Locale.US)
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length - 1)
        s = s.substringBefore('%')
        if (s.isEmpty()) return null
        if (s.contains('.')) {
            val lastColon = s.lastIndexOf(':')
            if (lastColon < 0) return null
            val v4 = s.substring(lastColon + 1).split('.')
            if (v4.size != 4) return null
            val nums = v4.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
            s = s.substring(0, lastColon + 1) +
                String.format(Locale.US, "%x:%x", (nums[0] shl 8) or nums[1], (nums[2] shl 8) or nums[3])
        }
        val halves = s.split("::")
        if (halves.size > 2) return null
        val head = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
        val tail = if (halves.size == 2 && halves[1].isNotEmpty()) halves[1].split(':') else emptyList()
        val groups: List<String> = if (halves.size == 2) {
            val missing = 8 - head.size - tail.size
            if (missing < 0) return null
            head + List(missing) { "0" } + tail
        } else {
            if (head.size != 8) return null
            head
        }
        if (groups.size != 8) return null
        return groups.map { g ->
            if (g.isEmpty() || g.length > 4) return null
            if (!g.all { it in '0'..'9' || it in 'a'..'f' }) return null
            Integer.toHexString(g.toInt(16))
        }
    }

    // ------------------------------------------------------------ 过滤 + IPv4 优先排序

    /** 过滤污染地址并把 IPv4 排到 IPv6 前面（各自保持原顺序、去重）；非 IP 字面量的主机名原样保留在末尾。 */
    fun filterAndOrderHosts(hosts: List<String>): List<String> {
        val cleaned = hosts
            .map { it.trim().removePrefix("[").removeSuffix("]") }
            .filter { it.isNotEmpty() && !isPoisonedIp(it) }
            .distinct()
        val v4 = cleaned.filter { isIpv4Literal(it) }
        val others = cleaned.filterNot { isIpv4Literal(it) }
        return v4 + others
    }

    /** [InetAddress] 版本：过滤污染地址 → IPv4 在前、IPv6 在后（去重）。 */
    fun filterAndOrderAddresses(addresses: List<InetAddress>): List<InetAddress> {
        val seen = HashSet<String>()
        val cleaned = addresses.filter {
            val host = it.hostAddress.orEmpty()
            host.isNotEmpty() && !isPoisonedIp(host) && seen.add(host)
        }
        val v4 = cleaned.filterIsInstance<Inet4Address>()
        val v6 = cleaned.filterNot { it is Inet4Address }
        return v4 + v6
    }

    // ------------------------------------------------------------ DNS wire-format（RFC 1035 / DoH）

    /** 构造标准 DNS 查询报文（A=1 / AAAA=28），头部 ID=0、RD=1、QDCOUNT=1。 */
    fun buildDnsWireQuery(host: String, type: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) {
            out.write((v shr 8) and 0xFF)
            out.write(v and 0xFF)
        }
        u16(0)          // ID
        u16(0x0100)     // Flags: RD
        u16(1)          // QDCOUNT
        u16(0)          // ANCOUNT
        u16(0)          // NSCOUNT
        u16(0)          // ARCOUNT
        val cleanHost = host.trim().trimEnd('.')
        for (label in cleanHost.split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            val len = bytes.size.coerceAtMost(63)
            out.write(len)
            out.write(bytes, 0, len)
        }
        out.write(0)
        u16(type)
        u16(1)          // QCLASS IN
        return out.toByteArray()
    }

    /** 解析 DNS 响应报文，返回指定类型（1=A / 28=AAAA）的地址字符串列表（未过滤污染，由调用方过滤）。 */
    fun parseDnsWireResponse(data: ByteArray, wantType: Int): List<String> {
        if (data.size < 12) return emptyList()
        fun u16(i: Int): Int = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
        val flags = u16(2)
        if ((flags and 0x0F) != 0) return emptyList()
        val qd = u16(4)
        val an = u16(6)

        fun skipName(start: Int): Int {
            var p = start
            var guard = 0
            while (p < data.size && guard < 256) {
                guard++
                val len = data[p].toInt() and 0xFF
                if (len == 0) return p + 1
                if ((len and 0xC0) == 0xC0) return p + 2  // 压缩指针结束名字
                p += 1 + len
            }
            return p
        }

        var pos = 12
        repeat(qd) {
            if (pos >= data.size) return emptyList()
            pos = skipName(pos)
            pos += 4
        }
        val result = ArrayList<String>()
        repeat(an) {
            if (pos >= data.size) return@repeat
            pos = skipName(pos)
            if (pos + 10 > data.size) return@repeat
            val type = u16(pos)
            val rdlen = u16(pos + 8)
            val rdStart = pos + 10
            if (rdStart + rdlen > data.size) return@repeat
            if (type == wantType) {
                if (type == 1 && rdlen == 4) {
                    result.add(
                        "${data[rdStart].toInt() and 0xFF}.${data[rdStart + 1].toInt() and 0xFF}." +
                            "${data[rdStart + 2].toInt() and 0xFF}.${data[rdStart + 3].toInt() and 0xFF}"
                    )
                } else if (type == 28 && rdlen == 16) {
                    val groups = (0 until 8).map { i ->
                        u16(rdStart + i * 2).toString(16)
                    }
                    result.add(groups.joinToString(":"))
                }
            }
            pos = rdStart + rdlen
        }
        return result
    }

    /** 解析 DoH JSON API（Cloudflare / AliDNS）：`{"Answer":[{"type":1,"data":"1.2.3.4"}]}`。 */
    fun parseDohJsonResponse(body: String, wantType: Int): List<String> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val answers = runCatching { root["Answer"]?.jsonArray }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>()
        for (el in answers) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            val type = runCatching { obj["type"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: continue
            if (type != wantType) continue
            val data = runCatching { obj["data"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: continue
            if (data.isNotBlank()) out.add(data.trim())
        }
        return out
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    /**
     * 通过 DoH 查询主机名：先试 223.5.5.5 / 1.1.1.1 的 wire-format `/dns-query`（GET ?dns=base64url），
     * 再兜底 JSON API 端点。[type] 1=A、28=AAAA。返回已过滤污染并 IPv4 优先排序的地址字符串。
     */
    fun dohLookup(host: String, type: Int): List<String> {
        if (host.isBlank()) return emptyList()
        val wantV4 = type == 1
        fun clean(list: List<String>): List<String> =
            filterAndOrderHosts(list).filter { if (wantV4) isIpv4Literal(it) else !isIpv4Literal(it) }

        val query = Base64.getUrlEncoder().withoutPadding().encodeToString(buildDnsWireQuery(host, type))
        for (endpoint in DOH_WIRE_ENDPOINTS) {
            val ips = runCatching {
                val request = Request.Builder()
                    .url("$endpoint?dns=$query")
                    .header("Accept", "application/dns-message")
                    .header("User-Agent", "QingYu-DoH")
                    .build()
                dohClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList<String>()
                    parseDnsWireResponse(resp.body?.bytes() ?: ByteArray(0), type)
                }
            }.getOrDefault(emptyList())
            val good = clean(ips)
            if (good.isNotEmpty()) return good
        }
        val typeText = if (wantV4) "A" else "AAAA"
        val encodedHost = runCatching { URLEncoder.encode(host, "UTF-8") }.getOrDefault(host)
        for (endpoint in DOH_JSON_ENDPOINTS) {
            val ips = runCatching {
                val request = Request.Builder()
                    .url("$endpoint?name=$encodedHost&type=$typeText")
                    .header("Accept", "application/dns-json")
                    .header("User-Agent", "QingYu-DoH")
                    .build()
                dohClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList<String>()
                    parseDohJsonResponse(resp.body?.string().orEmpty(), type)
                }
            }.getOrDefault(emptyList())
            val good = clean(ips)
            if (good.isNotEmpty()) return good
        }
        return emptyList()
    }

    // ------------------------------------------------------------ OkHttp Dns 实现

    /**
     * OkHttp 自定义 DNS：系统 DNS → 过滤污染 → IPv4 优先；
     * 系统 DNS 没有可用 IPv4（返回空 / 全被污染 / 只有 IPv6 / 超时）时回退 DoH 取干净 IPv4。
     * 构造参数可注入，便于 JVM 单测不联网。
     */
    class SafeDns(
        private val systemLookup: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
        private val dohA: (String) -> List<String> = { dohLookup(it, 1) },
        private val dohAAAA: (String) -> List<String> = { dohLookup(it, 28) },
    ) : Dns {

        override fun lookup(hostname: String): List<InetAddress> {
            val host = hostname.trim().removePrefix("[").removeSuffix("]")
            if (host.isEmpty()) throw UnknownHostException("空主机名")
            if (isIpLiteral(host)) {
                return listOf(InetAddress.getByName(host))
            }
            // v0.3.10：*.workers.dev 直接 DoH 优先——不信系统 DNS（电信 / 漫游下会被污染成假 IPv4）
            if (isDohFirstHost(host)) {
                val dohFirst = runCatching { dohA(host) }.getOrDefault(emptyList())
                    .filter { isIpv4Literal(it) && !isPoisonedIp(it) }
                    .mapNotNull { ip -> runCatching { InetAddress.getByName(ip) }.getOrNull() }
                val orderedDoh = filterAndOrderAddresses(dohFirst)
                if (orderedDoh.isNotEmpty()) return orderedDoh
            }
            val system = runCatching { systemLookup(host) }.getOrDefault(emptyList())
            val cleaned = filterAndOrderAddresses(system)
            // 系统 DNS 给了干净 IPv4 → 直接用（IPv4 排在前面，IPv6 仅作后备）
            if (cleaned.any { it is Inet4Address }) return cleaned

            // 系统 DNS 没有可用 IPv4（超时 / 被污染 / 只有 IPv6）：DoH 取干净 A 记录
            val fromDoh = runCatching { dohA(host) }.getOrDefault(emptyList())
                .filter { isIpv4Literal(it) && !isPoisonedIp(it) }
                .mapNotNull { ip -> runCatching { InetAddress.getByName(ip) }.getOrNull() }
            if (fromDoh.isNotEmpty()) {
                return filterAndOrderAddresses(fromDoh + cleaned)
            }
            // DoH 也没有 IPv4：保留系统返回的干净 IPv6
            if (cleaned.isNotEmpty()) return cleaned
            // 最后尝试 DoH AAAA（同样过滤污染地址）
            val v6 = runCatching { dohAAAA(host) }.getOrDefault(emptyList())
                .filter { !isIpv4Literal(it) && !isPoisonedIp(it) }
                .mapNotNull { ip -> runCatching { InetAddress.getByName(ip) }.getOrNull() }
            val ordered = filterAndOrderAddresses(v6)
            if (ordered.isNotEmpty()) return ordered
            throw UnknownHostException("安全 DNS 解析失败：$host（系统 DNS 无有效地址或已被污染，DoH 亦无结果）")
        }

        companion object {
            val INSTANCE: SafeDns by lazy { SafeDns() }
        }
    }
}
