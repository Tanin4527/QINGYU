package cc.tanin.qingyu.core.loon

import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.ChainItem
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.FilterItem
import cc.tanin.qingyu.core.model.HostMapEntry
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.RewriteRule
import cc.tanin.qingyu.core.model.RuleItem
import cc.tanin.qingyu.core.model.RuleSetItem
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.model.ScriptItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * mihomo (Clash.Meta) YAML 导出 —— v0.8.1 原型 `buildYaml()` 的 Kotlin 移植。
 *
 * 与原型保持同样的输出结构：proxies / proxy-groups / rule-providers / rules /
 * hosts / dns / tun / allow-lan / ipv6 / mode，末尾以注释保留 Loon 专有项
 * （Rewrite / 脚本 / 插件 / 链路 / 筛选 / SSID / [General] / MCP）。
 */
object YamlExporter {

    private const val VERSION_LABEL = "v0.4.0-beta3"

    /** v0.3.8：Android 兼容 DNS 默认值（显式 IP / DoH；绝不使用会读 /etc/resolv.conf 的 "system"）。 */
    val DEFAULT_NAMESERVERS: List<String> = listOf("223.5.5.5", "119.29.29.29")
    val DEFAULT_BOOTSTRAP_NAMESERVERS: List<String> = listOf("223.5.5.5", "119.29.29.29")
    val DEFAULT_DOH_NAMESERVERS: List<String> = listOf("https://dns.alidns.com/dns-query", "https://doh.pub/dns-query")
    val DEFAULT_FALLBACK_NAMESERVERS: List<String> = listOf("https://1.1.1.1/dns-query", "https://dns.google/dns-query")

    /** `system` / `system://` 在 Android 上会读取不存在的 `/etc/resolv.conf` 而解析失败。 */
    fun isSystemDnsServer(raw: String): Boolean {
        val v = raw.trim().trim('"', '\'')
        return v.equals("system", ignoreCase = true) || v.equals("system://", ignoreCase = true)
    }

    /**
     * 丢弃空值与 "system"；其余原样保留（用于 nameserver / DoH / fallback 等列表）。
     * CFG-22：mihomo 不认 `h3://` scheme（真实 -t 报 unsupport scheme），DoH3 端点
     * 安全降级为同 host/path 的 `https://`（DoH over HTTP/2），而不是整条丢弃。
     */
    fun sanitizeDnsServer(raw: String): String? {
        val v = raw.trim().trim('"', '\'')
        if (v.isEmpty() || isSystemDnsServer(v)) return null
        if (v.startsWith("h3://", ignoreCase = true)) {
            return "https://" + v.substring(5)
        }
        return raw.trim()
    }

    /** 原始值是否为会被 [sanitizeDnsServer] 降级的 DoH3（h3://）端点。 */
    fun isH3DnsServer(raw: String): Boolean =
        raw.trim().trim('"', '\'').startsWith("h3://", ignoreCase = true)

    /**
     * CFG-22：Loon 规则类型 → mihomo 规则类型。mihomo 只认 `DST-PORT`，
     * 写 `DEST-PORT` 会让真实 mihomo -t 直接报 unsupported rule type；
     * 顶层规则与 AND/OR/NOT 子规则都必须经此映射（含旧持久化数据里的 DEST-PORT）。
     */
    fun mihomoRuleType(raw: String): String =
        when (val t = raw.trim().uppercase(Locale.US)) {
            "DEST-PORT" -> "DST-PORT"
            else -> t
        }

    /** mihomo 不支持、导出时只能注释保留的 Loon 规则类型（CFG-22）。 */
    fun isUnsupportedMihomoRuleType(raw: String): Boolean =
        raw.trim().uppercase(Locale.US) in setOf("URL-REGEX", "USER-AGENT", "PROTOCOL")

    /** RULE-127：[filterUserAgentRuleLines] 结果；[skipped] 为被过滤的 USER-AGENT 行数。 */
    data class UserAgentRuleFilterResult(
        val text: String,
        val skipped: Int,
    )

    // RULE-127 / CORE-131：规则集文本 / YAML payload 里的 USER-AGENT 行——
    // 允许前导空格 / BOM、YAML 列表的 "- " 前缀与引号，类型大小写不敏感，
    // 且必须以 "USER-AGENT," 开头（注释行、DOMAIN-SUFFIX,USER-AGENT.example.com
    // 等不误伤）。HTTP rule-provider 本地预拉取写缓存前与缓存清理共用此过滤。
    private val USER_AGENT_RULE_LINE = Regex(
        """^[\s\uFEFF]*(?:-\s*)?["']?\s*USER-AGENT\s*,""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * RULE-127：过滤规则集拉取 / 缓存文本中的 USER-AGENT 规则行。
     * mihomo 不支持该类型，Loon 文本规则集（如 .lsr）里每条都会在
     * mihomo.log 刷一条 `unsupported rule type: USER-AGENT`；启动前在
     * 缓存预处理层整行剔除，调用方按 [UserAgentRuleFilterResult.skipped]
     * 只打印一行汇总计数日志。无可过滤行时原样返回（不改动换行等细节）。
     */
    fun filterUserAgentRuleLines(text: String): UserAgentRuleFilterResult {
        if (!text.contains("USER-AGENT", ignoreCase = true)) {
            return UserAgentRuleFilterResult(text, 0)
        }
        var skipped = 0
        val kept = ArrayList<String>()
        for (line in text.split('\n')) {
            if (USER_AGENT_RULE_LINE.containsMatchIn(line)) {
                skipped++
            } else {
                kept.add(line)
            }
        }
        return if (skipped == 0) {
            UserAgentRuleFilterResult(text, 0)
        } else {
            UserAgentRuleFilterResult(kept.joinToString("\n"), skipped)
        }
    }

    /**
     * RULE-114：kelee.one/rules/<file>.lsr 现在是 SPA 网页（带任何 UA 都返回
     * ~132KB HTML），真实规则直链在 rule.kelee.one/Loon/ 下，且文件名不完全
     * 对应。以下 5 条为逐个实测 HTTP 200 的精确映射（键为小写文件名）；
     * 未知文件不猜测映射，见 [isUnmappedKeleeRulesUrl] 的告警路径。
     */
    private val KELEE_RULES_REDIRECTS: Map<String, String> = mapOf(
        "tiktok.lsr" to "TikTok.lsr",
        "ai.lsr" to "OpenAI.lsr",
        "speedtestinternational.lsr" to "Speedtest.lsr",
        "lan_splitter.lsr" to "Lan.lsr",
        "region_splitter.lsr" to "ChinaMax.lsr",
    )

    private val KELEE_RULES_URL = Regex(
        """^https?://(?:www\.)?kelee\.one/rules/([^/\s?#]+)([?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )

    /** RULE-114：kelee.one/rules/<file>.lsr 且不在已知映射内（无法改写，调用方必须告警）。 */
    fun isUnmappedKeleeRulesUrl(raw: String): Boolean {
        val url = raw.trim().trim('"', '\'')
        val file = KELEE_RULES_URL.find(url)?.groupValues?.get(1) ?: return false
        return file.lowercase(Locale.US).endsWith(".lsr") &&
            file.lowercase(Locale.US) !in KELEE_RULES_REDIRECTS
    }

    /** RULE-114：日志用脱敏 URL——去掉 userinfo 与 query / fragment 中的敏感值。 */
    fun redactedRuleProviderUrl(raw: String): String {
        val url = raw.trim().trim('"', '\'')
        val noUserInfo = url.replace(Regex("""^(https?://)[^/@\s]+@""", RegexOption.IGNORE_CASE), "$1")
        return noUserInfo.substringBefore('?').substringBefore('#')
    }

    /**
     * RULE-111 / RULE-114：rule-provider URL 规范化。GitHub 网页链接
     * （github.com/<owner>/<repo>/blob/<branch>/<path>，含 /raw/ 形式）与
     * kelee.one/rules/<file>.lsr 网页 SPA 链下载到的都是 HTML 页面而非规则文件
     * 本身——真机上多个 ruleset 因此被下成同一份 <!DOCTYPE html> 页面并
     * 刷爆 parse classical rule 日志。GitHub 链统一改写为
     * raw.githubusercontent.com 直链，已知 kelee 链按 [KELEE_RULES_REDIRECTS]
     * 精确改写为 rule.kelee.one/Loon/ 直链；已是 raw / CDN / 其它直链的
     * 一律原样保留，/tree/ 目录页与未知 kelee 文件无法推断，不改写。
     */
    fun normalizeRuleProviderUrl(raw: String): String {
        val url = raw.trim().trim('"', '\'')
        KELEE_RULES_URL.find(url)?.let { kelee ->
            val target = KELEE_RULES_REDIRECTS[kelee.groupValues[1].lowercase(Locale.US)]
            if (target != null) {
                return "https://rule.kelee.one/Loon/$target" + kelee.groupValues[2]
            }
            return url
        }
        val m = Regex(
            """^https?://(?:www\.)?github\.com/([^/\s]+)/([^/\s]+)/(?:blob|raw)/(.+)$""",
            RegexOption.IGNORE_CASE,
        ).find(url) ?: return url
        val (owner, repo, rest) = m.destructured
        // 去掉网页链接常见的 ?raw=true，其余 query / fragment 原样保留
        val path = rest.substringBefore('?').substringBefore('#')
        val query = rest.substringAfter('?', "").substringBefore('#')
            .split('&').filter { it.isNotEmpty() && !it.equals("raw=true", ignoreCase = true) }
        val fragment = rest.substringAfter('#', "")
        return buildString {
            append("https://raw.githubusercontent.com/$owner/$repo/$path")
            if (query.isNotEmpty()) append('?').append(query.joinToString("&"))
            if (fragment.isNotEmpty()) append('#').append(fragment)
        }
    }

    /**
     * RULE-111：按 URL 路径后缀（忽略 ?query / #fragment）推断 rule-provider 的
     * mihomo `format`：.yaml / .yml → yaml；.list / .lsr / .snippet / .txt → text
     * （Loon 文本规则集必须显式 format: text，否则 mihomo 按默认 yaml 解析必然失败）。
     * URL 无可识别后缀时回落到规则集名称后缀；仍无法判断（含 .mrs 二进制格式，
     * 其 behavior 不是 classical）时返回 null，由调用方不写 format、保持原语义。
     */
    fun ruleProviderFormat(url: String, nameHint: String = ""): String? {
        fun bySuffix(value: String): String? {
            val path = value.trim().trim('"', '\'')
                .substringBefore('?').substringBefore('#')
                .lowercase(Locale.US)
            return when {
                path.endsWith(".yaml") || path.endsWith(".yml") -> "yaml"
                path.endsWith(".list") || path.endsWith(".lsr") ||
                    path.endsWith(".snippet") || path.endsWith(".txt") -> "text"
                else -> null
            }
        }
        return bySuffix(url) ?: bySuffix(nameHint)
    }

    /**
     * fake-ip-filter 默认清单（S-02）：系统连通性 / captive portal / NTP / STUN / 局域网 /
     * VoWiFi 等必须拿真实 IP 的域名。导出时与用户 `dns.realIp` 合并去重，用户项在前。
     */
    internal val DEFAULT_FAKE_IP_FILTER: List<String> = listOf(
        "+.apple.com",
        "+.icloud.com",
        "*.lan",
        "+.local",
        "+.msftconnecttest.com",
        "+.msftncsi.com",
        "connectivitycheck.gstatic.com",
        "captive.apple.com",
        "time.*.com",
        "ntp.*.com",
        "pool.ntp.org",
        "+.stun.*.*",
        "localhost.ptlogin2.qq.com",
        "+.pub.3gppnetwork.org",
        "+.push.apple.com",
        "Mijia Cloud",
    )

    /** 全局 TLS 指纹（Loon TLS Fingerprint → mihomo global-client-fingerprint）：default 返回空串（不写入）。 */
    fun globalFingerprintValue(key: String): String {
        val k = key.trim().lowercase(Locale.US)
        if (k.isEmpty() || k == "default") return ""
        return when (k) {
            "chrome", "firefox", "safari", "ios", "edge", "random", "android", "360", "qq" -> k
            else -> ""
        }
    }

    /** 节点级 client-fingerprint：优先节点 tls-profile，其 `global` 跟随全局设置；default 返回空串（跟随全局 / 内核默认）。 */
    fun nodeFingerprintValue(tlsProfile: String, globalKey: String = "default"): String {
        val p = tlsProfile.trim().lowercase(Locale.US)
        return when {
            p.isEmpty() || p == "default" -> ""
            p == "global" -> globalFingerprintValue(globalKey).ifEmpty { "chrome" }
            p.startsWith("safari") -> "safari"
            p.startsWith("chrome") -> "chrome"
            p.startsWith("firefox") -> "firefox"
            p.startsWith("ios") -> "ios"
            p.startsWith("edge") -> "edge"
            p == "random" -> "random"
            else -> ""
        }
    }

    /**
     * 导出单个节点为 mihomo `proxies:` 列表项（以 `  - name:` 开头的多行）。
     * 供 [buildYaml] 与万能资源解析器（节点 URI 列表 / V2Ray Base64）复用。
     */
    fun proxyEntryLines(n: NodeItem, relayName: String? = null, globalFingerprint: String = "default"): List<String> {
        val out = ArrayList<String>()
        val (h, p) = nodeAddr(n)
        val type = yamlProto(n.proto)
        out.add("  - name: ${yamlStr(n.name)}")
        out.add("    type: $type")
        out.add("    server: ${yamlStr(h)}")
        out.add("    port: ${p.toIntOrNull() ?: 443}")

        // 协议凭据（来自 URI 导入或节点编辑）
        if (type == "ss") {
            out.add("    cipher: ${yamlStr(n.cipher.ifBlank { "aes-128-gcm" })}")
            if (n.password.isNotEmpty()) out.add("    password: ${yamlStr(n.password)}")
            if (n.plugin.isNotBlank()) out.addAll(ssPluginLines(n))
        }
        if (type == "ssr") {
            out.add("    cipher: ${yamlStr(n.cipher.ifBlank { "aes-256-cfb" })}")
            out.add("    password: ${yamlStr(n.password)}")
            out.add("    protocol: ${yamlStr(n.ssrProtocol.ifBlank { "origin" })}")
            if (n.ssrProtocolParam.isNotBlank()) out.add("    protocol-param: ${yamlStr(n.ssrProtocolParam)}")
            out.add("    obfs: ${yamlStr(n.ssrObfs.ifBlank { "plain" })}")
            if (n.ssrObfsParam.isNotBlank()) out.add("    obfs-param: ${yamlStr(n.ssrObfsParam)}")
        }
        if (type == "wireguard") {
            if (n.wgPrivateKey.isNotBlank()) out.add("    private-key: ${yamlStr(n.wgPrivateKey)}")
            if (n.wgPublicKey.isNotBlank()) out.add("    public-key: ${yamlStr(n.wgPublicKey)}")
            if (n.wgPreSharedKey.isNotBlank()) out.add("    pre-shared-key: ${yamlStr(n.wgPreSharedKey)}")
            if (n.wgIp.isNotBlank()) out.add("    ip: ${yamlStr(n.wgIp)}")
            if (n.wgIpv6.isNotBlank()) out.add("    ipv6: ${yamlStr(n.wgIpv6)}")
            if (n.wgReserved.isNotBlank()) {
                val nums = Regex("\\d+").findAll(n.wgReserved).mapNotNull { it.value.toIntOrNull() }.toList()
                if (nums.size == 3) out.add("    reserved: [${nums.joinToString(", ")}]")
            }
            if (n.wgMtu > 0) out.add("    mtu: ${n.wgMtu}")
            out.add("    udp: true")
        }
        if (type == "tuic") {
            if (n.uuid.isNotEmpty()) out.add("    uuid: ${yamlStr(n.uuid)}")
            if (n.password.isNotEmpty()) out.add("    password: ${yamlStr(n.password)}")
            if (n.tuicCongestion.isNotBlank()) {
                out.add("    congestion-controller: ${yamlStr(n.tuicCongestion)}")
            }
            if (n.tuicUdpRelayMode.isNotBlank()) {
                out.add("    udp-relay-mode: ${yamlStr(n.tuicUdpRelayMode)}")
            }
            if (n.tuicReduceRtt) out.add("    reduce-rtt: true")
            if (n.tuicDisableSni) out.add("    disable-sni: true")
        }
        if (type == "vmess") {
            if (n.uuid.isNotEmpty()) out.add("    uuid: ${yamlStr(n.uuid)}")
            out.add("    alterId: 0")
            out.add("    cipher: ${yamlStr(n.cipher.ifBlank { "auto" })}")
            if (n.tls) out.add("    tls: true")
        }
        if (type == "vless") {
            if (n.uuid.isNotEmpty()) out.add("    uuid: ${yamlStr(n.uuid)}")
            if (n.flow.isNotBlank()) out.add("    flow: ${yamlStr(n.flow)}")
            if (n.tls) out.add("    tls: true")
            if (n.realityPublicKey.isNotBlank()) {
                out.add("    reality-opts:")
                out.add("      public-key: ${yamlStr(n.realityPublicKey)}")
                if (n.realityShortId.isNotBlank()) out.add("      short-id: ${yamlStr(n.realityShortId)}")
            }
        }
        if (type == "trojan") {
            if (n.password.isNotEmpty()) out.add("    password: ${yamlStr(n.password)}")
        }
        if (type == "hysteria2") {
            if (n.password.isNotEmpty()) out.add("    password: ${yamlStr(n.password)}")
            if (n.obfsPassword.isNotBlank()) {
                out.add("    obfs: salamander")
                out.add("    obfs-password: ${yamlStr(n.obfsPassword)}")
            }
            if (n.bandwidthUp.isNotBlank()) {
                val upVal = if (n.bandwidthUp.all { it.isDigit() }) "${n.bandwidthUp} Mbps" else n.bandwidthUp
                out.add("    up: ${yamlStr(upVal)}")
            }
            if (n.bandwidthDown.isNotBlank()) {
                val downVal = if (n.bandwidthDown.all { it.isDigit() }) "${n.bandwidthDown} Mbps" else n.bandwidthDown
                out.add("    down: ${yamlStr(downVal)}")
            }
        }
        if (type == "anytls" && n.password.isNotEmpty()) {
            out.add("    password: ${yamlStr(n.password)}")
        }
        if (type == "socks5" || type == "http") {
            if (n.username.isNotEmpty()) out.add("    username: ${yamlStr(n.username)}")
            if (n.password.isNotEmpty()) out.add("    password: ${yamlStr(n.password)}")
            if (type == "http" && n.tls) out.add("    tls: true")
        }

        if (n.sni.isNotBlank()) {
            // mihomo 的 VMess / VLESS 只认 servername:（写 sni: 会被静默忽略）；
            // Trojan / Hysteria2 / AnyTLS 等仍用 sni:。
            val sniKey = if (type == "vmess" || type == "vless") "servername" else "sni"
            out.add("    $sniKey: ${yamlStr(n.sni)}")
        }
        if (n.skipCert) out.add("    skip-cert-verify: true")
        if (n.fastOpen) out.add("    tfo: true")
        if (!n.udp) out.add("    udp: false")
        if (n.alpn.isNotBlank()) {
            val alpnList = n.alpn.split(Regex("[,，]")).map { it.trim() }.filter { it.isNotEmpty() }
            out.add("    alpn: [${alpnList.joinToString(", ") { yamlStr(it) }}]")
        }
        if (type == "hysteria2" && n.mport.isNotBlank()) out.add("    ports: ${yamlStr(n.mport)}")
        if (type == "hysteria2" && n.hopInterval.isNotBlank()) {
            val hop = n.hopInterval.toIntOrNull()
            out.add("    hop-interval: ${hop ?: n.hopInterval}")
        }
        if (n.pinSHA256.isNotBlank()) out.add("    fingerprint: ${yamlStr(n.pinSHA256)}")
        if (n.transport != "tcp" && (type == "vmess" || type == "vless" || type == "trojan")) {
            out.add("    network: ${n.transport}")
            if (n.transport == "ws") {
                out.add("    ws-opts:")
                out.add("      path: ${yamlStr(n.wsPath.ifBlank { "/" })}")
                if (n.wsHost.isNotBlank()) {
                    out.add("      headers:")
                    out.add("        Host: ${yamlStr(n.wsHost)}")
                }
            }
            if (n.transport == "grpc") {
                out.add("    grpc-opts:")
                out.add("      grpc-service-name: ${yamlStr(n.wsPath)}")
            }
            if (n.transport == "xhttp") {
                out.add("    xhttp-opts:")
                out.add("      path: ${yamlStr(n.wsPath.ifBlank { "/" })}")
                if (n.wsHost.isNotBlank()) out.add("      host: ${yamlStr(n.wsHost)}")
                val mode = n.xhttpMode.trim().lowercase(Locale.US)
                if (mode in setOf("auto", "stream-one", "stream-up", "packet-up")) {
                    out.add("      mode: $mode")
                }
            }
        }
        if (relayName != null && relayName != n.name) out.add("    dialer-proxy: ${yamlStr(relayName)}")
        // v0.3.0：节点级 TLS 指纹（节点 tls-profile → client-fingerprint）；
        // Reality 节点即便未指定也保持原先写入 chrome 的行为。
        if (type == "vmess" || type == "vless" || type == "trojan" || type == "hysteria2" || type == "anytls" || type == "tuic") {
            var fp = nodeFingerprintValue(n.tlsProfile, globalFingerprint)
            if (fp.isEmpty() && n.realityPublicKey.isNotBlank()) {
                fp = globalFingerprintValue(globalFingerprint).ifEmpty { "chrome" }
            }
            if (fp.isNotEmpty()) out.add("    client-fingerprint: $fp")
        }
        return out
    }

    /**
     * Shadowsocks SIP002 plugin → mihomo `plugin` + `plugin-opts`。
     * obfs-local / simple-obfs 归一为 mihomo 的 `obfs`（mode 取 obfs=，host 取 obfs-host=）；
     * 其余插件（v2ray-plugin / shadow-tls 等）原样保留名称，分号参数串逐项映射，
     * 布尔/整数值不加引号，其余值加引号。无参数时只写 plugin 行。
     */
    fun ssPluginLines(n: NodeItem): List<String> {
        val rawName = n.plugin.trim()
        val opts = LinkedHashMap<String, String>()
        n.pluginOpts.split(';').forEach { part ->
            val kv = part.trim()
            if (kv.isEmpty()) return@forEach
            val ix = kv.indexOf('=')
            if (ix > 0) opts[kv.substring(0, ix).trim()] = kv.substring(ix + 1).trim()
            else opts[kv] = "true"
        }
        val out = ArrayList<String>()
        when (rawName.lowercase(Locale.US)) {
            "obfs-local", "simple-obfs", "obfs" -> {
                out.add("    plugin: obfs")
                out.add("    plugin-opts:")
                val mode = (opts["obfs"] ?: opts["mode"] ?: "http").lowercase(Locale.US)
                out.add("      mode: ${if (mode == "tls") "tls" else "http"}")
                val host = opts["obfs-host"] ?: opts["host"] ?: ""
                if (host.isNotBlank()) out.add("      host: ${yamlStr(host)}")
            }
            else -> {
                out.add("    plugin: ${yamlStr(rawName)}")
                if (opts.isNotEmpty()) {
                    out.add("    plugin-opts:")
                    opts.forEach { (k, v) ->
                        val rendered = when {
                            v == "true" || v == "false" -> v
                            v.toIntOrNull() != null -> v
                            else -> yamlStr(v)
                        }
                        out.add("      $k: $rendered")
                    }
                }
            }
        }
        return out
    }

    fun buildYaml(state: AppState, now: String = defaultTime()): String {
        val out = ArrayList<String>()
        fun push(vararg xs: String) { xs.forEach { out.add(it) } }

        val activeChains = state.chains.filter { it.on }
        val chainByExit = HashMap<String, String>()
        activeChains.forEach { c -> if (c.relay != c.exit) chainByExit[c.exit] = c.relay }
        val proxyNodes = state.nodes.filter { !it.builtin }
        // IPv6 唯一真相是 general.ipMode：v4-only 关，其余（dual / prefer-v4 / prefer-v6 / v6-only）开。
        // 不再读旧的 options["ipv6"]，避免界面显示双栈、导出却是 ipv6: false。
        val ipv6 = state.general.ipMode != "v4-only"
        val mode = when (state.mode) {
            "global" -> "global"
            "direct" -> "direct"
            else -> "rule"
        }

        push("# 轻羽 $VERSION_LABEL · 按当前界面生成的 mihomo (Clash.Meta) 配置")
        push(
            if (state.runMode == RunMode.ROOT) "# 运行模式: Root (TPROXY / MITM 预留)"
            else "# 运行模式: 免 Root (VpnService)"
        )
        push("# 生成时间：$now")
        push("mixed-port: ${state.general.wifiHttpPort.takeIf { it != 0 } ?: 7890}")
        push("allow-lan: ${state.general.allowWifiAccess}")
        push("mode: $mode")
        push("log-level: info")
        // 控制器 CORS 限制：不写时 mihomo 默认 allow-origins: ['*'] + allow-private-network: true，
        // 任意网页都能跨域打本地控制器；显式收紧为不允许任何来源。
        push("external-controller-cors:")
        push("  allow-origins: []")
        push("  allow-private-network: false")
        val globalFp = globalFingerprintValue(state.general.globalFingerprint)
        if (globalFp.isNotEmpty()) push("global-client-fingerprint: $globalFp")
        push("ipv6: $ipv6")
        // FIX-180：统一延迟顶级键，与 GeneralScreen 开关一致（默认 true）
        push("unified-delay: ${state.general.unifiedDelay}")
        push(
            "# 局域网共享：" + if (state.general.allowWifiAccess)
                "已开启（HTTP ${state.general.wifiHttpPort} / SOCKS5 ${state.general.wifiSocks5Port}）"
            else "未开启"
        )
        push("")

        // ------------------------------------------------------------ hosts
        val hostEntries = state.hostmap.filter { it.type == "ip" || it.type == "ip2ip" }
        val loonHost = state.hostmap.filter { it.type != "ip" && it.type != "ip2ip" }
        if (hostEntries.isNotEmpty()) {
            push("hosts:")
            hostEntries.forEach { e ->
                val raw = e.value
                val valText = if (Regex("[,\\s]").containsMatchIn(raw)) {
                    yamlStr(raw.replace(Regex("\\s+"), ""))
                } else {
                    raw.trim('"')
                }
                push("  ${yamlSingle(e.key)}: $valText")
            }
            push("")
        }
        if (loonHost.isNotEmpty()) {
            push("# Loon-only Host Map（mihomo 需手工折算）：")
            loonHost.forEach { e ->
                push("#   ${Defaults.hostmapTypes[e.type] ?: e.type}: ${buildHostConfigText(e)}")
            }
            push("")
        }

        // -------------------------------------------------------------- dns
        val dns = state.dns
        val dnsList = ArrayList<String>()
        // CFG-22：h3:// 降级记录，写进导出 YAML 注释留痕（不静默改用户配置语义）。
        val dnsDowngradeNotes = ArrayList<String>()
        fun addDns(raw: String) {
            val clean = sanitizeDnsServer(raw) ?: return
            if (isH3DnsServer(raw)) {
                val note = "# DNS 降级：DoH3 端点已改写为 https（mihomo 不支持 h3 scheme）：$clean"
                if (note !in dnsDowngradeNotes) dnsDowngradeNotes.add(note)
            }
            if (clean !in dnsList) dnsList.add(clean)
        }
        dns.dnsServer.forEach { addDns(it) }
        dns.dohServer.forEach { addDns(it) }
        dns.doqServer.forEach { addDns(it) }
        dns.doh3Server.forEach { addDns(it) }
        push("dns:")
        push("  enable: true")
        push("  enhanced-mode: ${if (dns.mode == "redir-host") "redir-host" else "fake-ip"}")
        push("  ipv6: $ipv6")
        // v0.3.8：Android 上没有 /etc/resolv.conf，绝不依赖 "system"；
        // default-nameserver / proxy-server-nameserver 恒输出显式 IP（解析 DoH 域名与节点域名本身，避免成环）。
        push("  default-nameserver:")
        DEFAULT_BOOTSTRAP_NAMESERVERS.forEach { u -> push("    - $u") }
        val safeDnsList = dnsList.ifEmpty { DEFAULT_NAMESERVERS }
        push("  nameserver:")
        safeDnsList.forEach { u -> push("    - ${yamlStr(u)}") }
        push("  proxy-server-nameserver:")
        safeDnsList.forEach { u -> push("    - ${yamlStr(u)}") }

        val policyPairs = ArrayList<Pair<String, String>>()
        val policySkipped = ArrayList<String>()
        val policyRegex = Regex(
            "^(.+?)\\s*(?:→|=>|=)\\s*(https?://\\S+|quic://\\S+|h3://\\S+|system)\\s*$",
            RegexOption.IGNORE_CASE,
        )
        dns.policy.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            val m = policyRegex.find(line)
            if (m != null) {
                val key = m.groupValues[1].trim('"', '\'').trim()
                // v0.3.8：按域名分流 DNS 写成 system 时同样替换为显式安全 DNS；
                // CFG-22：h3:// 同样经 sanitizeDnsServer 降级为 https:// 并留痕。
                val server = sanitizeDnsServer(m.groupValues[2]) ?: DEFAULT_NAMESERVERS.first()
                if (isH3DnsServer(m.groupValues[2])) {
                    val note = "# DNS 降级：nameserver-policy 的 DoH3 端点已改写为 https（mihomo 不支持 h3 scheme）：$key → $server"
                    if (note !in dnsDowngradeNotes) dnsDowngradeNotes.add(note)
                }
                policyPairs.add(key to server)
            } else {
                policySkipped.add(line)
            }
        }
        if (policyPairs.isNotEmpty()) {
            push("  nameserver-policy:")
            policyPairs.forEach { (k, v) -> push("    ${yamlSingle(k)}: ${yamlStr(v)}") }
        }
        if (policySkipped.isNotEmpty()) {
            push("# 未识别的「按域名分流 DNS」行（需手工整理）：")
            policySkipped.forEach { l -> push("#   $l") }
        }
        dnsDowngradeNotes.forEach { push(it) }
        if (dns.fallback) {
            // fallback 用境外 DoH（显式 IP 端点），fallback-filter 按 GeoIP 过滤被污染结果。
            push("  fallback:")
            DEFAULT_FALLBACK_NAMESERVERS.forEach { u -> push("    - ${yamlStr(u)}") }
            push("  fallback-filter:")
            push("    geoip: true")
            push("    geoip-code: CN")
        }
        // fake-ip-filter 恒输出：用户 dns.realIp ∪ 默认清单，去重且用户项在前；
        // 即使 realIp 为空也要输出默认清单。
        val fakeFilter = (
            dns.realIp.split(Regex("[\\n,]+")).map { it.trim() }.filter { it.isNotEmpty() } +
                DEFAULT_FAKE_IP_FILTER
            ).distinct()
        push("  fake-ip-filter:")
        fakeFilter.forEach { x -> push("    - ${yamlSingle(x)}") }
        push("# 加密 DNS 失败回落普通 DNS：${if (!dns.fallback) "否" else "是"}")
        push("")

        // -------------------------------------------------------------- tun
        val bypassItems = state.general.bypassTun.split(Regex("[\\n,]+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (bypassItems.isNotEmpty() || state.general.hijackDns.isNotBlank()) {
            push("tun:")
            push("  enable: true")
            if (bypassItems.isNotEmpty()) {
                push("  route-exclude-address:")
                bypassItems.forEach { b -> push("    - ${yamlStr(b)}") }
            }
            if (state.general.hijackDns.isNotBlank()) {
                val hij = state.general.hijackDns.split(Regex("[\\n,]+"))
                    .map { it.trim() }.filter { it.isNotEmpty() }
                    .map { if (it == "*:53") "any:53" else it }
                push("  dns-hijack: [${hij.joinToString(", ") { yamlStr(it) }}]")
            }
            push("")
        }

        // ---------------------------------------------------------- proxies
        if (proxyNodes.isNotEmpty()) {
            push("proxies:")
            proxyNodes.forEach { n ->
                val relayId = chainByExit[n.id]
                val relay = if (relayId != null && relayId != n.id) state.nodes.firstOrNull { it.id == relayId } else null
                proxyEntryLines(n, relay?.name, state.general.globalFingerprint).forEach { push(it) }
            }
            push("")
        } else {
            push("proxies: []")
            push("")
        }

        // ----------------------------------------------------- proxy-groups
        val typeMap = mapOf(
            "select" to "select",
            "url-test" to "url-test",
            "fallback" to "fallback",
            "load-balance" to "load-balance",
            "ssid" to "select",
        )
        push("proxy-groups:")
        if (state.groups.isEmpty()) push("  []")
        state.groups.forEach { g ->
            push("  - name: ${yamlStr(g.name)}")
            push("    type: ${typeMap[g.type] ?: "select"}")
            // mihomo 内置出站只认 DIRECT / REJECT / REJECT-DROP：内置策略节点折叠为真实名称并去重，避免真内核加载时报「proxy not found」
            val members = g.items.map { groupItemLabel(state, it) }.distinct()
            push("    proxies: [${members.joinToString(", ") { yamlStr(it) }}]")
            if (g.type == "url-test") {
                push("    url: ${yamlStr(g.url.ifBlank { "http://cp.cloudflare.com/generate_204" })}")
                push("    interval: ${g.interval.takeIf { it != 0 } ?: 600}")
                push("    tolerance: ${g.tolerance}")
            }
            if (g.type == "fallback") {
                push("    url: ${yamlStr(g.url.ifBlank { "http://cp.cloudflare.com/generate_204" })}")
                push("    interval: ${g.interval.takeIf { it != 0 } ?: 600}")
            }
            if (g.type == "load-balance") {
                val strat = if (g.algorithm == "Round-Robin" || g.algorithm == "Random") "round-robin" else "consistent-hashing"
                push("    url: ${yamlStr(g.url.ifBlank { "http://cp.cloudflare.com/generate_204" })}")
                push("    interval: ${g.interval.takeIf { it != 0 } ?: 600}")
                push("    strategy: $strat")
            }
            if (g.type == "ssid") push("    # Loon ssid 组已折算为 select（按 Wi-Fi 切换由 App 侧完成）")
        }
        push("")

        // ------------------------------------------------------ rule-providers
        val enabledSets = state.ruleSets.filter { it.on }
        if (enabledSets.isNotEmpty()) {
            push("rule-providers:")
            enabledSets.forEach { s ->
                // RULE-111：URL 先规范化（GitHub 网页链 → raw 直链），format 与
                // 缓存 path 后缀随 URL 实际格式走——文本规则集写 format: text +
                // .list 缓存，不再把 .list/.lsr 当 yaml 下载解析、也不再复用可能
                // 已被 HTML 页面污染的旧 .yaml 缓存文件。
                val url = normalizeRuleProviderUrl(s.url)
                val format = ruleProviderFormat(url, s.name)
                val baseName = (s.name.ifBlank { "ruleset" })
                    .replace(Regex("(?i)\\.(yaml|yml|list|lsr|snippet|txt|mrs)$"), "")
                    .replace(Regex("[^A-Za-z0-9_.-]"), "_")
                    .ifBlank { "ruleset" }
                val cacheExt = if (format == "text") "list" else "yaml"
                push("  ${yamlStr(s.name)}:")
                push("    type: http")
                push("    behavior: classical")
                if (format != null) push("    format: $format")
                push("    url: ${yamlStr(url)}")
                push("    path: ./ruleset/$baseName.$cacheExt")
                push("    interval: 86400")
            }
            push("")
        }

        // ------------------------------------------------------------- rules
        val ruleLines = ArrayList<String>()
        state.rules.filter { it.on && it.matchType != "FINAL" }.forEach { r ->
            val tgt = yamlRuleTarget(state, r)
            // CFG-22：DEST-PORT → DST-PORT（顶层与逻辑子规则一致），
            // URL-REGEX / USER-AGENT / PROTOCOL 是 mihomo 不支持的类型，
            // 原样写出会让 mihomo -t 报 unsupported rule type，改为注释保留并留痕，
            // 绝不静默丢弃、也不删子规则改写逻辑语义。
            val type = mihomoRuleType(r.matchType)
            if (type in Defaults.logicTypes) {
                val subs = r.subRules.joinToString(",") { "(${mihomoRuleType(it.type)},${it.pattern})" }
                val line = "  - $type,($subs),$tgt"
                val hasUnsupportedSub = r.subRules.any { sub ->
                    isUnsupportedMihomoRuleType(sub.type) ||
                        ((mihomoRuleType(sub.type) == "SRC-PORT" || mihomoRuleType(sub.type) == "DST-PORT") &&
                            Regex("[<>=]").containsMatchIn(sub.pattern))
                }
                ruleLines.add(
                    if (hasUnsupportedSub) {
                        "  # [Loon-only] 含 mihomo 不支持的子规则，整条注释保留：${line.trim().removePrefix("- ")}"
                    } else {
                        line
                    }
                )
                return@forEach
            }
            val raw = r.pattern.trim()
            if (isUnsupportedMihomoRuleType(type)) {
                ruleLines.add("  # [Loon-only] mihomo 不支持此规则类型，注释保留：$type,$raw,$tgt")
                return@forEach
            }
            val pats = raw.split(Regex("[,，]+")).map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
            pats.forEach { pat ->
                val unsupported = (type == "SRC-PORT" || type == "DST-PORT") &&
                    Regex("[<>=]").containsMatchIn(pat)
                val noRes = if (r.noResolve && type in setOf("IP-CIDR", "IP-CIDR6", "GEOIP", "IP-ASN")) ",no-resolve" else ""
                val line = "  - $type,$pat,$tgt$noRes"
                ruleLines.add(if (unsupported) "  # [Loon-only] ${line.trim().removePrefix("- ")}" else line)
            }
        }
        enabledSets.forEach { s ->
            val tgt = ruleSetTarget(state, s)
            ruleLines.add("  - RULE-SET,${s.name},$tgt")
        }
        if (state.general.disableStun) ruleLines.add("  - DST-PORT,3478,REJECT")
        state.general.disableUdpPorts.split(Regex("[\\n,]+")).map { it.trim() }.filter { it.isNotEmpty() }.forEach { p ->
            ruleLines.add("  - AND,((NETWORK,UDP),(DST-PORT,$p)),REJECT")
        }
        val finalRule = state.rules.firstOrNull { it.on && it.matchType == "FINAL" }
        val finalTarget = if (finalRule != null) yamlRuleTarget(state, finalRule)
        else state.groups.firstOrNull()?.name ?: "DIRECT"
        ruleLines.add("  - MATCH,$finalTarget")
        push("rules:")
        ruleLines.forEach { push(it) }
        push("")

        // ---------------------------------------------------- Loon-only 注释
        push("# ===== Loon 专有能力（轻羽界面已配置，mihomo YAML 无直接对应） =====")
        push("# Rewrite 复写：${state.rewrites.size} 条（启用 ${state.rewrites.count { it.on }} 条）")
        state.rewrites.forEach { r ->
            val extra = rewriteValueSuffix(r)
            push("#   ${r.name} · ${r.action} · /${r.pattern}/$extra${if (r.on) "" else " （停用）"}")
        }
        push("# 脚本：${state.scripts.size} 个（启用 ${state.scripts.count { it.on }} 个）")
        state.scripts.forEach { s ->
            push("#   ${s.name} · ${s.type} · ${s.pattern.ifBlank { "-" }} · ${s.script.ifBlank { "-" }}${if (s.on) "" else " （停用）"}")
        }
        push("# 插件：${state.plugins.size} 个（启用 ${state.plugins.count { it.on }} 个，参数 ${state.plugins.sumOf { it.argCount }} 个）")
        state.plugins.forEach { p ->
            push("#   ${p.name} · ${p.url}${if (p.on) "" else " （停用）"}")
        }
        if (state.chains.isNotEmpty()) {
            push("# 链式代理：${state.chains.size} 条（启用 ${activeChains.size} 条，已通过 dialer-proxy 写入 proxies）")
            state.chains.forEach { c ->
                push("#   ${c.name} = ${itemLabel(state, c.relay)},${itemLabel(state, c.exit)}${if (!c.on) " （停用）" else ""}")
            }
        }
        if (state.filters.isNotEmpty()) {
            push("# 节点筛选（Remote Filter）：${state.filters.size} 个")
            state.filters.forEach { f ->
                push("#   ${buildFilterConfigText(state, f)}${if (!f.on) " （停用）" else ""}")
            }
        }
        push("# Wi-Fi SSID 自动化：${buildSsidTriggerText(state)}")
        push("# Loon [General] 专用参数（未直接映射）：")
        push("#   interface-mode = ${state.general.interfaceMode} · test-timeout = ${state.general.testTimeout}s · proxy-test-url = ${state.general.proxyTestUrl}")
        push("#   internet-test-url = ${state.general.internetTestUrl} · skip-proxy = ${state.general.skipProxy.ifBlank { "-" }} · include-tun = ${state.general.includeTun.ifBlank { "-" }}")
        push("#   domain-reject-mode = ${state.general.domainRejectMode} · dns-reject-mode = ${state.general.dnsRejectMode} · udp-fallback-mode = ${state.general.udpFallbackMode}")
        if (state.general.switchNodeAfterFailure != 0) {
            push("#   switch-node-after-failure-times = ${state.general.switchNodeAfterFailure}（Loon 3.2.3+ 已弃用）")
        }
        push(
            "# MCP / AI 控制口：" + if (state.mcp.enabled)
                "已启用（${if (state.mcp.readonly) "只读" else "读写"}，${state.mcp.listen}）"
            else "已关闭"
        )
        return out.joinToString("\n") + "\n"
    }

    // -------------------------------------------------------------- 辅助函数

    fun yamlProto(p: String): String = when (p) {
        "Shadowsocks" -> "ss"
        "ShadowsocksR" -> "ssr"
        "HTTP" -> "http"
        "HTTPS" -> "http"
        "SOCKS5" -> "socks5"
        "VMess" -> "vmess"
        "VLESS" -> "vless"
        "Trojan" -> "trojan"
        "Hysteria2" -> "hysteria2"
        "AnyTLS" -> "anytls"
        "Snell" -> "snell"
        "Mieru" -> "mieru"
        "WireGuard" -> "wireguard"
        "Tailscale" -> "tailscale"
        "Custom" -> "custom"
        else -> p.lowercase()
    }

    /** mihomo 只有 REJECT / REJECT-DROP 两种拒绝策略；Loon 的 REJECT-IMG / VIDEO / DICT / ARRAY 统一折叠为 REJECT。 */
    fun yamlReject(p: String): String = when (p) {
        "REJECT-DROP" -> "REJECT-DROP"
        else -> "REJECT"
    }

    fun yamlStr(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    fun yamlSingle(s: String): String = "'" + s.replace("'", "''") + "'"

    fun nodeAddr(n: NodeItem): Pair<String, String> {
        val host = n.host.ifBlank { "node.example.com:443" }
        val idx = host.lastIndexOf(':')
        if (idx > 0 && host.substring(idx + 1).all { it.isDigit() } && host.substring(idx + 1).isNotEmpty()) {
            return host.substring(0, idx) to host.substring(idx + 1)
        }
        if (n.proto == "HTTP" || n.proto == "http") return host to "80"
        return host to "443"
    }

    fun itemLabel(state: AppState, id: String): String {
        if (id.isBlank()) return "-"
        state.nodes.firstOrNull { it.id == id }?.let { return it.name }
        state.groups.firstOrNull { it.id == id }?.let { return it.name }
        return id
    }

    /**
     * 策略组成员在 mihomo YAML / REST 控制器里的真实名称：内置策略节点映射为 mihomo 内置出站
     * （DIRECT / REJECT / REJECT-DROP），其余用节点或策略组名称。
     * 导出 YAML 与「连接状态下切换节点（PUT /proxies/{group}）」都必须使用这个名称。
     */
    fun groupItemLabel(state: AppState, id: String): String {
        val node = state.nodes.firstOrNull { it.id == id }
        if (node != null && node.builtin) {
            val policy = node.policy.ifBlank { node.name }
            val upper = policy.uppercase()
            return when {
                upper == "DIRECT" -> "DIRECT"
                upper == "REJECT-DROP" -> "REJECT-DROP"
                upper.startsWith("REJECT") -> "REJECT"
                else -> itemLabel(state, id)
            }
        }
        return itemLabel(state, id)
    }

    fun yamlRuleTarget(state: AppState, r: RuleItem): String {
        if (r.action == "reject") return yamlReject(r.target)
        if (r.action == "direct") return "DIRECT"
        state.groups.firstOrNull { it.id == r.target }?.let { return it.name }
        state.nodes.firstOrNull { it.id == r.target }?.let { return it.name }
        return "DIRECT"
    }

    private fun ruleSetTarget(state: AppState, s: RuleSetItem): String {
        if (s.action == "reject") return yamlReject(s.target)
        if (s.action == "direct") return "DIRECT"
        state.groups.firstOrNull { it.id == s.target }?.let { return it.name }
        state.nodes.firstOrNull { it.id == s.target }?.let { return it.name }
        return "DIRECT"
    }

    private fun rewriteValueSuffix(r: RewriteRule): String {
        val needsValue = r.action != "reject" && r.action != "reject-dict" && r.action != "reject-array"
        return if (needsValue && r.value.isNotBlank()) " → " + r.value.lineSequence().first() else ""
    }

    fun buildNodeConfigText(n: NodeItem): String {
        val (h, p) = nodeAddr(n)
        val sb = StringBuilder("${n.name} = ${n.proto},$h,$p")
        if (n.sni.isNotBlank()) sb.append(",sni=${n.sni}")
        if (n.alpn.isNotBlank()) sb.append(",alpn=${n.alpn}")
        if (n.mport.isNotBlank()) sb.append(",server-ports=${n.mport}")
        if (n.hopInterval.isNotBlank()) sb.append(",hop-interval=${n.hopInterval}")
        if (n.pinSHA256.isNotBlank()) sb.append(",tls-cert-sha256=${n.pinSHA256}")
        if (n.tlsProfile.isNotBlank() && n.tlsProfile != "default") sb.append(",tls-profile=${n.tlsProfile}")
        if (n.serverDns.isNotBlank()) sb.append(",server-dns=\"${n.serverDns}\"")
        sb.append(",udp=${n.udp}")
        sb.append(",skip-cert-verify=${n.skipCert}")
        if (n.fastOpen) sb.append(",fast-open=true")
        return sb.toString()
    }

    fun buildGroupConfigText(state: AppState, g: ProxyGroup): String =
        buildGroupConfigText(g) { itemLabel(state, it) }

    /** 列表场景：用预计算的 id → 名称表生成配置文本，避免每行重组时线性查找。 */
    fun buildGroupConfigText(g: ProxyGroup, labels: Map<String, String>): String =
        buildGroupConfigText(g) { labels[it] ?: it.ifBlank { "-" } }

    private fun buildGroupConfigText(g: ProxyGroup, labelOf: (String) -> String): String {
        val sb = StringBuilder("${g.name} = ${g.type},${g.items.joinToString(",") { labelOf(it) }}")
        if (g.type == "url-test") {
            sb.append(",url=${g.url.ifBlank { "http://cp.cloudflare.com/generate_204" }},interval=${g.interval.takeIf { it != 0 } ?: 600},tolerance=${g.tolerance}")
        }
        if (g.type == "fallback") {
            sb.append(",url=${g.url.ifBlank { "http://cp.cloudflare.com/generate_204" }},interval=${g.interval.takeIf { it != 0 } ?: 600},max-timeout=${g.maxTimeout.takeIf { it != 0 } ?: 3000}")
        }
        if (g.type == "load-balance") {
            sb.append(",url=${g.url.ifBlank { "http://cp.cloudflare.com/generate_204" }},interval=${g.interval.takeIf { it != 0 } ?: 600},algorithm=${g.algorithm.lowercase()},max-timeout=${g.maxTimeout.takeIf { it != 0 } ?: 3000}")
        }
        if (g.type == "ssid") {
            sb.append(",default=${labelOf(g.ssid.default)},cellular=${labelOf(g.ssid.cellular)}")
            g.ssid.wifi.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
                val ix = line.indexOf('=')
                if (ix > 0) sb.append(",\"${line.substring(0, ix).trim()}\"=${line.substring(ix + 1).trim()}")
            }
        }
        return sb.toString()
    }

    fun buildChainConfigText(state: AppState, c: ChainItem): String =
        "${c.name} = ${itemLabel(state, c.relay)},${itemLabel(state, c.exit)},udp=true"

    fun buildFilterConfigText(state: AppState, f: FilterItem): String {
        val subName = state.subs.firstOrNull { it.id == f.source }?.name ?: "订阅"
        if (f.type == "NodeSelect") return "${f.name} = NodeSelect,$subName"
        return "${f.name} = ${f.type},$subName,FilterKey=\"${f.key}\""
    }

    fun buildHostConfigText(e: HostMapEntry): String = when (e.type) {
        "dns" -> "${e.key} = server:${e.value}"
        "ipmode" -> "${e.key} = ip-mode:${e.value}"
        else -> "${e.key} = ${e.value}${if (e.useInProxy) ",use-in-proxy=true" else ""}"
    }

    fun buildSsidTriggerText(state: AppState): String {
        val lines = ArrayList<String>()
        lines.add("\"default\":${state.ssidTrigger.default}")
        lines.add("\"cellular\":${state.ssidTrigger.cellular}")
        state.ssids.filter { it.on }.forEach { s -> lines.add("\"${s.ssid}\":${s.mode}") }
        return "ssid-trigger = " + lines.joinToString(", ")
    }

    private fun defaultTime(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
}
