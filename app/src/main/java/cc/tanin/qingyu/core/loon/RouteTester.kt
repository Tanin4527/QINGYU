package cc.tanin.qingyu.core.loon

import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.RuleItem
import cc.tanin.qingyu.core.model.SubRule

/**
 * 路由命中测试：按界面里启用的规则顺序自上而下做真实求值
 * （域名 / 通配符 / CIDR / 端口 / 逻辑规则 / Host Map 映射），纯本机计算。
 */
object RouteTester {

    data class Outcome(
        val matched: Boolean,
        val ruleName: String,
        val targetLabel: String,
        val note: String,
    )

    fun test(
        state: AppState,
        rawInput: String,
        protocol: String = "auto",
        appPackage: String = "",
        userAgent: String = "",
    ): Outcome {
        val input = rawInput.trim()
        if (input.isEmpty()) return Outcome(false, "", "", "请输入域名 / IP / URL")

        var url = ""
        var host = input
        var port = -1
        if (input.contains("://")) {
            url = input
            val afterScheme = input.substringAfter("://")
            val hostPort = afterScheme.substringBefore("/").substringBefore("?")
            host = hostPort.substringBefore(":")
            port = hostPort.substringAfter(":", "").toIntOrNull() ?: defaultPort(input.substringBefore("://"))
        } else {
            // 可能是 host:port
            val stripped = input.substringBefore("/")
            val colon = stripped.lastIndexOf(':')
            if (colon > 0 && stripped.substring(colon + 1).toIntOrNull() != null) {
                host = stripped.substring(0, colon)
                port = stripped.substring(colon + 1).toInt()
            } else {
                host = stripped
            }
        }

        // Host Map：IP → IP 映射 & 域名 → IP
        val mappedHost = resolveHost(state, host)
        val resolvedIp = if (isIpv4(mappedHost)) mappedHost else lookupHostIp(state, host)

        // 构造测试上下文
        val ctx = Ctx(host = host, ip = resolvedIp, port = port, protocol = protocol, url = url, app = appPackage, ua = userAgent)

        for (rule in state.rules) {
            if (!rule.on || rule.matchType == "FINAL") continue
            val hit = matchRule(rule, ctx)
            if (hit) {
                val label = targetLabel(state, rule.action, rule.target)
                return Outcome(true, rule.name.ifBlank { rule.matchType }, label, "${rule.matchType} · ${rule.pattern.ifBlank { rule.subRules.joinToString(" ") { "${it.type},${it.pattern}" } }}")
            }
        }
        // 未命中本地规则 → 远程规则集与 FINAL
        val enabledSet = state.ruleSets.firstOrNull { it.on }
        if (enabledSet != null) {
            return Outcome(
                false,
                "远程规则集（未在本地求值）",
                targetLabel(state, enabledSet.action, enabledSet.target),
                "本地规则未命中，将由启用规则集 ${enabledSet.name} 在真机内核中匹配",
            )
        }
        val final = state.rules.firstOrNull { it.on && it.matchType == "FINAL" }
        if (final != null) {
            return Outcome(true, final.name.ifBlank { "FINAL" }, targetLabel(state, final.action, final.target), "FINAL 兜底")
        }
        val firstGroup = state.groups.firstOrNull()
        return Outcome(
            false,
            "FINAL 兜底",
            if (firstGroup != null) firstGroup.name else "DIRECT",
            "全部规则未命中 → 兜底策略",
        )
    }

    private data class Ctx(
        val host: String,
        val ip: String?,
        val port: Int,
        val protocol: String,
        val url: String,
        val app: String,
        val ua: String,
    )

    private fun targetLabel(state: AppState, action: String, target: String): String = when (action) {
        "reject" -> target.ifBlank { "REJECT" }
        "direct" -> "DIRECT"
        else -> YamlExporter.itemLabel(state, target)
    }

    private fun matchRule(rule: RuleItem, ctx: Ctx): Boolean {
        if (rule.matchType in Defaults.logicTypes) {
            val results = rule.subRules.map { matchSub(it, ctx) }
            return when (rule.matchType) {
                "AND" -> results.isNotEmpty() && results.all { it }
                "OR" -> results.any { it }
                "NOT" -> results.size == 1 && !results[0]
                else -> false
            }
        }
        return matchPattern(rule.matchType, rule.pattern.trim(), ctx)
    }

    private fun matchSub(s: SubRule, ctx: Ctx): Boolean = matchPattern(s.type, s.pattern.trim(), ctx)

    private fun matchPattern(type: String, rawPattern: String, ctx: Ctx): Boolean {
        val patterns = rawPattern.split(Regex("[,，]+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (patterns.isEmpty()) return false
        return patterns.any { pat ->
            when (type) {
                "DOMAIN" -> ctx.host.equals(pat, ignoreCase = true)
                "DOMAIN-SUFFIX" -> {
                    val h = ctx.host.lowercase()
                    val p = pat.lowercase().trimStart('.')
                    h == p || h.endsWith(".$p")
                }
                "DOMAIN-KEYWORD" -> ctx.host.contains(pat, ignoreCase = true)
                "DOMAIN-WILDCARD" -> wildcardToRegex(pat).matches(ctx.host)
                "IP-CIDR" -> ctx.ip != null && cidr4Contains(pat, ctx.ip)
                "IP-CIDR6" -> ctx.ip != null && ctx.ip.contains(':') && ctx.ip.startsWith(pat.substringBefore('/'), ignoreCase = true)
                "GEOIP" -> {
                    // 真机由 MMDB 判定；本机测试仅做 CN 的近似判断
                    val ip = ctx.ip
                    if (pat.equals("CN", ignoreCase = true)) {
                        ctx.host.endsWith(".cn") || (ip != null && isPrivateIpv4(ip))
                    } else false
                }
                "IP-ASN" -> false
                "SRC-PORT", "DEST-PORT" -> portMatches(pat, ctx.port)
                "PROTOCOL" -> ctx.protocol != "auto" && ctx.protocol.equals(pat, ignoreCase = true)
                "PROCESS-NAME" -> ctx.app.isNotEmpty() && wildcardToRegex(pat).matches(ctx.app)
                "USER-AGENT" -> ctx.ua.isNotEmpty() && wildcardToRegex(pat).matches(ctx.ua)
                "URL-REGEX" -> ctx.url.isNotEmpty() && runCatching { Regex(pat, RegexOption.IGNORE_CASE).containsMatchIn(ctx.url) }.getOrDefault(false)
                else -> false
            }
        }
    }

    private fun portMatches(pat: String, port: Int): Boolean {
        if (port < 0) return false
        val p = pat.trim()
        return when {
            p.startsWith(">=") -> p.removePrefix(">=").toIntOrNull()?.let { port >= it } ?: false
            p.startsWith("<=") -> p.removePrefix("<=").toIntOrNull()?.let { port <= it } ?: false
            p.startsWith(">") -> p.removePrefix(">").toIntOrNull()?.let { port > it } ?: false
            p.startsWith("<") -> p.removePrefix("<").toIntOrNull()?.let { port < it } ?: false
            p.contains('-') -> {
                val (a, b) = p.split('-', limit = 2)
                val lo = a.toIntOrNull()
                val hi = b.toIntOrNull()
                lo != null && hi != null && port in lo..hi
            }
            else -> p.toIntOrNull() == port
        }
    }

    private fun wildcardToRegex(pattern: String): Regex {
        val sb = StringBuilder()
        for (ch in pattern) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                else -> sb.append(Regex.escape(ch.toString()))
            }
        }
        return Regex("^$sb$", RegexOption.IGNORE_CASE)
    }

    private fun defaultPort(scheme: String): Int = if (scheme.equals("http", true)) 80 else 443

    private fun resolveHost(state: AppState, host: String): String {
        val e = state.hostmap.firstOrNull { it.type == "ip2ip" && it.key == host }
        return e?.value ?: host
    }

    private fun lookupHostIp(state: AppState, host: String): String? {
        val e = state.hostmap.firstOrNull { it.type == "ip" && it.key == host }
        if (e != null) return e.value.substringBefore(',').trim()
        return null
    }

    private fun isIpv4(s: String): Boolean {
        val parts = s.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val v = part.toIntOrNull()
            v != null && v in 0..255
        }
    }

    private fun isPrivateIpv4(ip: String): Boolean =
        cidr4Contains("10.0.0.0/8", ip) || cidr4Contains("172.16.0.0/12", ip) || cidr4Contains("192.168.0.0/16", ip)

    private fun cidr4Contains(cidr: String, ip: String): Boolean {
        if (!isIpv4(ip)) return false
        val base = cidr.substringBefore('/')
        val prefix = cidr.substringAfter('/', "32").toIntOrNull() ?: return false
        if (!isIpv4(base)) return false
        val ipInt = ipToLong(ip)
        val baseInt = ipToLong(base)
        if (prefix == 0) return true
        if (prefix > 32) return false
        val mask = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        return (ipInt and mask) == (baseInt and mask)
    }

    private fun ipToLong(ip: String): Long {
        val p = ip.split('.')
        return (p[0].toLong() shl 24) or (p[1].toLong() shl 16) or (p[2].toLong() shl 8) or p[3].toLong()
    }
}
