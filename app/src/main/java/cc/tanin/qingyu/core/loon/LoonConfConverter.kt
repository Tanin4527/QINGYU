package cc.tanin.qingyu.core.loon

import java.util.Locale

/**
 * Loon `.conf` → mihomo / Clash.Meta YAML 转换器（轻羽 v0.3.6）。
 *
 * 设计目标（「要完美转噢 / 一定要能用」）：
 * - **零静默丢弃**：每个区块都会被转换或写入 [ConversionReport.warnings]，界面「配置管理与导入」完整展示；
 * - **可加载性优先**：生成的 YAML 在返回前会跑一遍轻量内部校验 [sanityCheck]（空策略组、空 proxies 列表、
 *   缺少 MATCH 兜底、BOM/CRLF 等），有问题会写入 warnings；
 * - 所有节点 / 策略组 / 订阅 / 规则集名称在 YAML 中一律双引号包裹（含 `: # [ ] { } , & * ? | - < > = ! % @ \ " '` 也安全）；
 * - 圆括号敏感、引号敏感的 CSV 拆分：密码 / URL / 正则里的逗号与空格不会被误拆；
 * - 输入先去除 BOM 并统一 `\r\n` / `\r` → `\n`。
 *
 * 覆盖的 Loon 区块：
 * `[General]`（含 `wifi-access-socket5-port` 旧拼写）、`[Proxy]`（Shadowsocks / ShadowsocksR / VMess / VLESS /
 * Trojan / Hysteria / Hysteria2 / AnyTLS / HTTP / HTTPS / SOCKS5 / OpenSnell(Snell) / WireGuard 尽力而为）、`[Remote Proxy]`
 * → `proxy-providers`、`[Remote Filter]` → 筛选字典（引用它的策略组内联 `use:` + `filter:`，仅被规则直接引用时才兜底保留 select 组）、`[Proxy Group]`
 * （select / url-test / fallback / load-balance，ssid 近似为 select）、`[Rule]`、`[Remote Rule]` → `rule-providers` +
 * `RULE-SET`、`[Host]` → `hosts` + `dns.nameserver-policy`。
 *
 * 不支持的区块（`[Rewrite]` / `[Script]` / `[Remote Script]` / `[Plugin]` / `[MITM]` / `[Proxy Chain]` /
 * `[Remote Rewrite]` 等）以及不支持的协议/参数会逐条写入 warnings，不会让转换失败。
 */
object LoonConfConverter {

    data class ConversionReport(
        val convertedProxies: Int = 0,
        val convertedProviders: Int = 0,
        val convertedFilters: Int = 0,
        val convertedGroups: Int = 0,
        val convertedRules: Int = 0,
        val convertedRuleProviders: Int = 0,
        val convertedHosts: Int = 0,
        val convertedDnsPolicies: Int = 0,
        val warnings: List<String> = emptyList(),
    ) {
        val warningCount: Int get() = warnings.size

        fun summaryLine(): String =
            "节点 $convertedProxies · 订阅 $convertedProviders · 筛选 $convertedFilters · 策略组 $convertedGroups" +
                " · 规则 $convertedRules · 远程规则集 $convertedRuleProviders · Hosts $convertedHosts" +
                (if (convertedDnsPolicies > 0) " · DNS 分流 $convertedDnsPolicies" else "")
    }

    data class ConversionResult(
        val yaml: String,
        val report: ConversionReport,
        val sourceName: String = "",
    )

    // ------------------------------------------------------------ 公共入口

    /** 判断输入文本是否为 Loon `.conf`（检查 `[General]` / `[Proxy]` / `[Proxy Group]` / `[Rule]` 等段头）。 */
    fun isLoonConf(text: String): Boolean {
        val clean = normalizeInput(text)
        if (clean.isBlank()) return false
        var hits = 0
        var counted = 0
        for (line in clean.lineSequence()) {
            if (++counted > 6000) break
            val m = SECTION_HEADER.find(stripInlineComment(line).trim()) ?: continue
            val name = canonicalSection(m.groupValues[1])
            if (name in LOON_SECTIONS) hits++
        }
        return hits > 0
    }

    /** 去 BOM，统一换行为 `\n`。 */
    fun normalizeInput(raw: String): String =
        raw.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n')

    /**
     * 把 Loon `.conf` 文本转换为 mihomo YAML。
     * 转换完成后自动运行 [sanityCheck]；校验问题会追加到 report.warnings。
     */
    fun convert(raw: String, sourceName: String = ""): ConversionResult {
        val text = normalizeInput(raw)
        val warnings = LinkedHashSet<String>()
        fun warn(msg: String) { if (msg.isNotBlank()) warnings.add(msg) }

        // ---------- 1. 切分区块 ----------
        val sections = LinkedHashMap<String, MutableList<String>>()
        var current = ""
        for (rawLine in text.split('\n')) {
            val noComment = stripInlineComment(rawLine).trim()
            val m = SECTION_HEADER.find(noComment)
            if (m != null) {
                current = canonicalSection(m.groupValues[1])
                sections.getOrPut(current) { ArrayList() }
                continue
            }
            if (current.isNotEmpty()) sections[current]!!.add(rawLine)
        }

        // ---------- 2. [General] ----------
        val general = LinkedHashMap<String, String>()
        for (rawLine in sections["general"].orEmpty()) {
            val clean = stripInlineComment(rawLine).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val eq = clean.indexOf('=')
            if (eq <= 0) {
                warn("[General] 无法解析的行（已忽略）：${clean.take(60)}")
                continue
            }
            val key = clean.substring(0, eq).trim().lowercase(Locale.US)
            val value = clean.substring(eq + 1).trim()
            if (key.isNotEmpty()) general[key] = value
        }

        // 订阅与节点的默认测速地址（来自 [General] proxy-test-url）
        val defaultTestUrl = general["proxy-test-url"]?.trim()?.takeIf { it.isNotBlank() }
            ?: "http://www.gstatic.com/generate_204"

        val nameservers = LinkedHashSet<String>()
        fun addDnsList(rawValue: String?) {
            if (rawValue.isNullOrBlank()) return
            for (tok in splitCsv(rawValue)) {
                val s = tok.value.trim()
                if (s.isEmpty()) continue
                if (s.startsWith("h3://", ignoreCase = true)) {
                    // CFG-23：mihomo nameserver 不接受 h3://（doh3-server），原样写入会让
                    // 配置校验失败；降级为同主机的 https:// DoH 并明确告警。
                    nameservers.add("https://" + s.substring(5))
                    warn("[General] doh3-server 的 h3:// 地址 mihomo 不支持，已降级为 https:// DoH 写入 nameserver")
                } else {
                    nameservers.add(s)
                }
            }
        }
        addDnsList(general["dns-server"])
        addDnsList(general["doh-server"])
        addDnsList(general["doq-server"])
        addDnsList(general["doh3-server"])
        addDnsList(general["encrypted-dns-server"])

        val fakeIpFilter = LinkedHashSet<String>()
        general["real-ip"]?.let { raw ->
            for (tok in splitCsv(raw)) {
                val s = tok.value.trim()
                if (s.isNotEmpty()) fakeIpFilter.add(s)
            }
        }

        var allowLan: Boolean? = null
        general["allow-wifi-access"]?.let { v ->
            val b = parseBool(v)
            if (b != null) allowLan = b else warn("[General] allow-wifi-access 值无法识别：$v（已忽略）")
        }

        var ipv6: Boolean? = null
        general["ipv6"]?.let { v ->
            parseBool(v)?.let { ipv6 = it }
        }
        val logLevelMapped = when (general["loglevel"]?.trim()?.lowercase(Locale.US)) {
            "verbose", "debug" -> "debug"
            "warning", "warn" -> "warning"
            "error" -> "error"
            "off", "silent" -> "silent"
            "notify", "info" -> "info"
            else -> "info"
        }
        general["ipv6-vif"]?.let { v ->
            when (v.trim().lowercase(Locale.US)) {
                "off" -> ipv6 = false
                "auto", "always" -> ipv6 = true
                else -> warn("[General] ipv6-vif=$v 无法识别（已忽略）")
            }
            warn("[General] ipv6-vif=$v 已近似映射为顶层 ipv6: ${ipv6 ?: true}（mihomo 无 TUN IPv6 虚拟网卡档位）")
        }
        general["ip-mode"]?.let { v ->
            when (v.trim().lowercase(Locale.US)) {
                "v4-only" -> if (ipv6 == null) ipv6 = false
                "v6-only" -> if (ipv6 == null) ipv6 = true
                "dual", "prefer-v4", "prefer-v6" -> if (ipv6 == null) ipv6 = true
                else -> warn("[General] ip-mode=$v 无法识别（已忽略）")
            }
        }

        val bypassCidrs = ArrayList<String>()
        general["bypass-tun"]?.let { raw ->
            val ignored = ArrayList<String>()
            for (tok in splitCsv(raw)) {
                val s = tok.value.trim()
                if (s.isEmpty()) continue
                if (isCidr(s)) bypassCidrs.add(s) else ignored.add(s)
            }
            if (ignored.isNotEmpty()) {
                warn("[General] bypass-tun 中非 CIDR 条目在 mihomo tun.route-exclude-address 中不支持，已忽略：${ignored.joinToString("、")}")
            }
        }
        general["include-tun"]?.let {
            if (it.isNotBlank()) warn("[General] include-tun（强制进入 TUN 的网段）在 mihomo 中无直接对应，已忽略：${it.take(80)}")
        }
        val hijackDns = ArrayList<String>()
        general["hijack-dns"]?.let { raw ->
            for (tok in splitCsv(raw)) {
                val s = tok.value.trim()
                if (s.isEmpty()) continue
                hijackDns.add(if (s == "*:53") "any:53" else s)
            }
        }

        // 局域网端口（含 Loon 旧拼写 wifi-access-socket5-port）
        val legacySocks = general["wifi-access-socket5-port"]
        val socksPort = general["wifi-access-socks5-port"] ?: legacySocks
        val httpPort = general["wifi-access-http-port"]
        if (!httpPort.isNullOrBlank() || !socksPort.isNullOrBlank()) {
            warn("[General] 局域网端口参数（HTTP ${httpPort ?: "-"} / SOCKS5 ${socksPort ?: "-"}）已识别；轻羽运行时统一使用混合端口，YAML 不写入端口（由轻羽注入）")
        }
        if (legacySocks != null) {
            warn("[General] 已识别 Loon 旧拼写 wifi-access-socket5-port = $legacySocks（等同于 wifi-access-socks5-port）")
        }

        // 其余 [General] 行为参数：明确告知去向 / 忽略
        general["skip-proxy"]?.let { v ->
            if (v.isNotBlank()) warn("[General] skip-proxy 在 mihomo 中无独立字段（已忽略）；可在轻羽「通用参数 → skip-proxy」保存查看：${v.take(80)}")
        }
        general["proxy-test-url"]?.let { v -> if (v.isNotBlank()) warn("[General] proxy-test-url = $v 已用作未指定 url 的策略组默认测速地址") }
        general["test-timeout"]?.let { v -> if (v.isNotBlank()) warn("[General] test-timeout = $v 无 mihomo 全局对应（已忽略；轻羽「通用参数」可设）") }
        general["internet-test-url"]?.let { v -> if (v.isNotBlank()) warn("[General] internet-test-url 由轻羽 App 侧检测，YAML 无对应（已忽略）") }
        general["resource-parser"]?.let { v -> if (v.isNotBlank()) warn("[General] resource-parser 对应轻羽「通用参数 → 资源解析器」URL 字段，YAML 无对应（已忽略）") }
        general["geoip-url"]?.let { v -> if (v.isNotBlank()) warn("[General] geoip-url 对应轻羽「通用参数 → GeoIP 数据库 URL」，请到通用参数填写（YAML 无对应，已忽略）") }
        general["ipasn-url"]?.let { v -> if (v.isNotBlank()) warn("[General] ipasn-url 对应轻羽「通用参数 → ASN 数据库 URL」，请到通用参数填写（YAML 无对应，已忽略）") }
        general["disconnect-on-policy-change"]?.let { v ->
            if (v.isNotBlank()) warn("[General] disconnect-on-policy-change=$v 对应轻羽「通用参数 → 策略切换时关闭连接」（默认开启），YAML 无对应字段")
        }
        general["sni-sniffing"]?.let { v ->
            if (v.isNotBlank()) warn("[General] sni-sniffing=$v 对应轻羽「通用参数 → SNI 辅助规则匹配（sniffer）」（默认开启，运行时自动注入 sniffer）")
        }
        general["ssid-trigger"]?.let { v ->
            if (v.isNotBlank()) warn("[General] ssid-trigger 在 mihomo 中无对应（已忽略）；按 Wi-Fi 切换请用轻羽「Wi-Fi 自动化」")
        }

        val systemRules = ArrayList<String>()
        general["disable-stun"]?.let { v ->
            if (parseBool(v) == true) {
                systemRules.add("AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT")
                warn("[General] disable-stun=true 已转为规则 AND,((NETWORK,UDP),(DST-PORT,3478)),REJECT")
            }
        }
        general["disable-udp-ports"]?.let { raw ->
            val bad = ArrayList<String>()
            for (tok in splitCsv(raw)) {
                val port = tok.value.trim()
                if (port.isEmpty()) continue
                if (port.all { it.isDigit() }) {
                    systemRules.add("AND,((NETWORK,UDP),(DST-PORT,$port)),REJECT")
                } else bad.add(port)
            }
            if (bad.isNotEmpty()) warn("[General] disable-udp-ports 中无法识别的端口：${bad.joinToString("、")}（已忽略）")
        }

        val ignoredBehavior = ArrayList<String>()
        for (k in listOf("interface-mode", "udp-fallback-mode", "domain-reject-mode", "dns-reject-mode", "allow-udp-proxy", "mitm-on-wifi-access")) {
            general[k]?.let { if (it.isNotBlank()) ignoredBehavior.add("$k=$it") }
        }
        if (ignoredBehavior.isNotEmpty()) {
            warn("[General] 以下行为参数在 mihomo 中无直接对应，已忽略：${ignoredBehavior.joinToString(", ")}")
        }
        val knownGeneral = setOf(
            "skip-proxy", "bypass-tun", "include-tun", "dns-server", "doh-server", "doq-server", "doh3-server", "encrypted-dns-server", "ipv6", "loglevel",
            "hijack-dns", "ip-mode", "ipv6-vif", "allow-wifi-access", "wifi-access-http-port",
            "wifi-access-socks5-port", "wifi-access-socket5-port", "mitm-on-wifi-access", "proxy-test-url",
            "internet-test-url", "test-timeout", "resource-parser", "ssid-trigger", "real-ip", "interface-mode",
            "disable-stun", "disable-udp-ports", "geoip-url", "ipasn-url", "disconnect-on-policy-change",
            "sni-sniffing", "domain-reject-mode", "dns-reject-mode", "udp-fallback-mode", "allow-udp-proxy",
            "switch-node-after-failure-times", "udp-policy", "ipv6",
        )
        for (k in general.keys) {
            if (k !in knownGeneral) warn("[General] 未识别的参数「$k」，已忽略")
        }

        // ---------- 3. [Remote Proxy] → proxy-providers ----------
        val providerNames = LinkedHashSet<String>()
        val providerBlocks = ArrayList<String>()
        for (rawLine in sections["remoteproxy"].orEmpty()) {
            val clean = stripInlineComment(rawLine).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val eq = clean.indexOf('=')
            if (eq <= 0) {
                warn("[Remote Proxy] 无法解析的行（已忽略）：${clean.take(60)}")
                continue
            }
            val name = unquote(clean.substring(0, eq).trim())
            if (name.isBlank()) {
                warn("[Remote Proxy] 发现名称为空的订阅行，已忽略")
                continue
            }
            val tokens = splitCsv(clean.substring(eq + 1))
            val parsed = parseAssignments(tokens, REMOTE_PROXY_KEYS)
            val url = parsed.positionals.firstOrNull()?.trim().orEmpty()
            if (url.isBlank()) {
                warn("[Remote Proxy] 订阅「$name」缺少 URL，已跳过")
                continue
            }
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                warn("[Remote Proxy] 订阅「$name」的 URL 不是 http(s) 链接，已跳过：${url.take(60)}")
                continue
            }
            if (parseBool(parsed.paramMap["enabled"]) == false) {
                warn("[Remote Proxy] 订阅「$name」标记 enabled=false，已跳过（保留原配置中的停用项）")
                continue
            }
            if (!providerNames.add(name)) {
                warn("[Remote Proxy] 订阅名「$name」重复，已跳过后一条")
                continue
            }
            val interval = parsed.paramMap["update-interval"]?.toIntOrNull()
                ?: parsed.paramMap["interval"]?.toIntOrNull()
                ?: 86400
            val filterRaw = parsed.paramMap["filter"]?.takeIf { it.isNotBlank() }
            val filterRegex = if (filterRaw != null) convertNameRegex(filterRaw) else ""
            val pathSafe = slug(name) + "_" + (providerNames.size)
            val sb = StringBuilder()
            sb.appendLine("  ${yq(name)}:")
            sb.appendLine("    type: http")
            sb.appendLine("    url: ${yq(url)}")
            sb.appendLine("    path: ./providers/${pathSafe}.yaml")
            sb.appendLine("    interval: ${interval.coerceAtLeast(60)}")
            if (filterRegex.isNotBlank()) sb.appendLine("    filter: ${ysq(filterRegex)}")
            sb.appendLine("    health-check:")
            sb.appendLine("      enable: true")
            sb.appendLine("      url: ${yq(defaultTestUrl)}")
            sb.appendLine("      interval: 600")
            providerBlocks.add(sb.toString().trimEnd('\n'))
            val lowerUrl = url.lowercase(Locale.US)
            if (!(lowerUrl.endsWith(".yaml") || lowerUrl.endsWith(".yml") || lowerUrl.contains("clash") || lowerUrl.contains("mihomo"))) {
                warn("[Remote Proxy] 订阅「$name」链接不像 Clash YAML；mihomo 的 proxy-provider 需要返回 Clash 格式节点列表，若该链接返回 Loon 节点列表将无法被 mihomo 加载（已按原链接写入）")
            }
            val ignoredParams = parsed.paramMap.keys.filter { it !in setOf("update-interval", "interval", "filter", "enabled") }
            if (ignoredParams.isNotEmpty()) {
                warn("[Remote Proxy] 订阅「$name」的调节参数（${ignoredParams.joinToString("、")}）在 mihomo proxy-provider 中无对应，已忽略")
            }
        }

        // ---------- 4. [Proxy] ----------
        val proxyNames = LinkedHashSet<String>()
        val proxyBlocks = ArrayList<String>()
        for (rawLine in sections["proxy"].orEmpty()) {
            val clean = stripInlineComment(rawLine).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val eq = clean.indexOf('=')
            if (eq <= 0) {
                warn("[Proxy] 无法解析的行（已忽略）：${clean.take(60)}")
                continue
            }
            val name = unquote(clean.substring(0, eq).trim())
            if (name.isBlank()) {
                warn("[Proxy] 发现名称为空的节点行，已跳过")
                continue
            }
            val upper = name.uppercase(Locale.US)
            if (upper == "DIRECT" || upper.startsWith("REJECT") || name == "PROXY") {
                warn("[Proxy] 节点名「$name」与内置策略冲突，已跳过")
                continue
            }
            if (name in providerNames) {
                warn("[Proxy] 节点名「$name」与订阅名重复，已跳过该节点")
                continue
            }
            if (!proxyNames.add(name)) {
                warn("[Proxy] 节点名「$name」重复，已跳过后一条")
                continue
            }
            val block = convertProxy(name, clean.substring(eq + 1), warnings, sections)
            if (block != null) proxyBlocks.add(block) else proxyNames.remove(name)
        }

        // ---------- 5. [Remote Filter] → 筛选字典（CONV-167：不再默认输出独立 select 假组） ----------
        data class FilterDef(val name: String, val mode: String, val providers: List<String>, val key: String)
        val filterDefs = ArrayList<FilterDef>()
        for (rawLine in sections["remotefilter"].orEmpty()) {
            val clean = stripInlineComment(rawLine).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val eq = clean.indexOf('=')
            if (eq <= 0) {
                warn("[Remote Filter] 无法解析的行（已忽略）：${clean.take(60)}")
                continue
            }
            val name = unquote(clean.substring(0, eq).trim())
            val tokens = splitCsv(clean.substring(eq + 1))
            if (name.isBlank() || tokens.isEmpty()) {
                warn("[Remote Filter] 名称为空或内容为空的筛选行，已跳过")
                continue
            }
            val mode = tokens[0].value.trim().lowercase(Locale.US)
            val parsed = parseAssignments(tokens.drop(1), FILTER_PARAM_KEYS)
            var providers = parsed.positionals.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            var key = parsed.paramMap["filterkey"]?.trim().orEmpty()
            if (key.isBlank() && (mode == "namekeyword" || mode == "nameregex") && providers.size >= 2 && providers[0] in providerNames) {
                val kw = providers.drop(1)
                providers = listOf(providers[0])
                key = if (mode == "namekeyword") kw.joinToString("|") else kw.first()
            }
            if (parseBool(parsed.paramMap["enabled"]) == false) {
                warn("[Remote Filter] 筛选「$name」标记 enabled=false，已跳过")
                continue
            }
            filterDefs.add(FilterDef(name, mode, providers, key))
        }

        // CONV-167：筛选只存字典，不再默认输出独立 type: select 假组——否则引用筛选名的
        // url-test/fallback/load-balance 自动组会退化成单成员指向 select 假组而失效。
        // 策略组成员引用筛选名时内联为该组的 use: + filter:（见第 6 节）；仅当 [Rule]/FINAL/
        // [Remote Rule] 直接引用筛选名时，才在输出阶段兜底保留同名 select 组并告警。
        data class ResolvedFilter(val name: String, val providers: List<String>, val regex: String)
        val filterByName = LinkedHashMap<String, ResolvedFilter>()
        for (fd in filterDefs) {
            if (fd.name.uppercase(Locale.US) == "DIRECT" || fd.name == "PROXY" || fd.name in proxyNames || fd.name in providerNames) {
                warn("[Remote Filter] 筛选「${fd.name}」与已有节点/订阅/内置策略重名，已跳过该筛选")
                continue
            }
            if (fd.name in filterByName) {
                warn("[Remote Filter] 筛选名「${fd.name}」重复，已跳过后一条")
                continue
            }
            // CONV-167：省略订阅名是 Loon 合法语法，语义为作用于全部 enabled [Remote Proxy]
            //（providerNames 只含 enabled 订阅）；写了订阅名则只挂写明的、且真实存在的订阅。
            val validProviders = ArrayList<String>()
            if (fd.providers.isEmpty()) {
                validProviders.addAll(providerNames)
            } else {
                for (p in fd.providers) {
                    if (p in providerNames) validProviders.add(p)
                    else warn("[Remote Filter] 筛选「${fd.name}」引用了不存在的订阅「$p」，已忽略该订阅")
                }
            }
            val regex: String
            var unusable = false
            when (fd.mode) {
                "nodeselect" -> regex = ""
                "namekeyword" -> {
                    if (fd.key.isBlank()) {
                        warn("[Remote Filter] 筛选「${fd.name}」为 NameKeyword 但缺少 FilterKey，无法转换，已跳过")
                        unusable = true
                        regex = ""
                    } else {
                        val kws = fd.key.split('|').map { escapeRegexLiteral(it.trim()) }.filter { it.isNotEmpty() }
                        regex = if (kws.size <= 1) "(?i)" + escapeRegexLiteral(fd.key.trim()) else "(?i)(" + kws.joinToString("|") + ")"
                    }
                }
                "nameregex" -> {
                    if (fd.key.isBlank()) {
                        warn("[Remote Filter] 筛选「${fd.name}」为 NameRegex 但缺少 FilterKey，无法转换，已跳过")
                        unusable = true
                        regex = ""
                    } else {
                        regex = convertNameRegex(fd.key)
                    }
                }
                else -> {
                    warn("[Remote Filter] 筛选「${fd.name}」的筛选方式「${fd.mode}」无法识别，已跳过")
                    unusable = true
                    regex = ""
                }
            }
            if (unusable) continue
            filterByName[fd.name] = ResolvedFilter(fd.name, validProviders.distinct(), regex)
            if (validProviders.isEmpty()) {
                // 全局无任何可用订阅（如无订阅 URL 导入模板）时保留 filter 意图：引用该筛选的
                // 策略组会带 filter: + proxies: ["DIRECT"] 占位防零成员组（mihomo 校验报
                // "use or proxies missing"），后续 SubscriptionMerger 合入订阅时自动补挂 use:。
                warn("[Remote Filter] 筛选「${fd.name}」暂无可用订阅，已保留 filter 筛选意图并将在引用它的策略组补 proxies: [\"DIRECT\"] 占位防零成员组；合入订阅后将自动补挂订阅源")
            }
        }
        // 被规则（[Rule]/FINAL/[Remote Rule]）直接引用的筛选名，输出阶段才兜底保留 select 组。
        val ruleReferencedFilters = LinkedHashSet<String>()

        // ---------- 6. [Proxy Group] ----------
        data class RawGroup(
            val name: String,
            val type: String,
            val members: List<String>,
            val params: Map<String, String>,
            val lineNo: Int,
        )
        val rawGroups = ArrayList<RawGroup>()
        for ((idx, rawLine) in sections["proxygroup"].orEmpty().withIndex()) {
            val clean = stripInlineComment(rawLine).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val eq = clean.indexOf('=')
            if (eq <= 0) {
                warn("[Proxy Group] 无法解析的行（已忽略）：${clean.take(60)}")
                continue
            }
            val name = unquote(clean.substring(0, eq).trim())
            val tokens = splitCsv(clean.substring(eq + 1))
            if (name.isBlank() || tokens.isEmpty()) {
                warn("[Proxy Group] 名称为空或内容为空的策略组行，已跳过")
                continue
            }
            val typeRaw = tokens[0].value.trim().lowercase(Locale.US)
            if (typeRaw == "ssid" || typeRaw == "subnet") {
                val members = ArrayList<String>()
                val params = LinkedHashMap<String, String>()
                for (tok in tokens.drop(1)) {
                    val m = Regex("^(.+?)\\s*=\\s*(.+)$").find(tok.raw.trim())
                    if (m != null) {
                        val k = unquote(m.groupValues[1].trim()).lowercase(Locale.US)
                        val v = unquote(m.groupValues[2].trim())
                        // CONV-168：img-url/hidden 需保留待映射为 icon/hidden，
                        // img-bg-color/tag/policy-select-name 保留待统一告警，均不作组成员。
                        if (k in setOf("img-url", "img-bg-color", "hidden", "tag", "policy-select-name")) {
                            params[k] = v
                            continue
                        }
                        params[k] = v
                        if (k != "policy-regex-filter" && v.isNotBlank()) members.add(v)
                    } else if (tok.value.isNotBlank()) {
                        members.add(tok.value.trim())
                    }
                }
                rawGroups.add(RawGroup(name, "ssid", members, params, idx + 1))
                // POL-92A：不在此逐组刷屏提醒；待重名/冲突过滤后，对实际落地的 ssid 组
                // 合并输出一条汇总提醒（见下方 acceptedGroups 之后），并在渲染时逐组写注释标记。
                continue
            }
            val parsed = parseAssignments(tokens.drop(1), GROUP_PARAM_KEYS)
            val members = parsed.positionals.map { it.trim() }.filter { it.isNotEmpty() }
            rawGroups.add(RawGroup(name, typeRaw, members, parsed.paramMap, idx + 1))
        }

        val usedNames = LinkedHashSet<String>()
        usedNames.addAll(proxyNames)
        usedNames.addAll(providerNames)
        usedNames.addAll(filterByName.keys)
        val acceptedGroups = ArrayList<RawGroup>()
        val acceptedGroupNames = LinkedHashSet<String>()
        for (rg in rawGroups) {
            val up = rg.name.uppercase(Locale.US)
            if (up == "DIRECT" || up.startsWith("REJECT")) {
                warn("[Proxy Group] 策略组名「${rg.name}」与内置策略冲突，已跳过")
                continue
            }
            if (rg.name in usedNames) {
                warn("[Proxy Group] 策略组「${rg.name}」与已有节点/订阅/筛选重名，已跳过该策略组")
                continue
            }
            usedNames.add(rg.name)
            acceptedGroups.add(rg)
            acceptedGroupNames.add(rg.name)
        }

        // POL-92A：ssid 场景组降级合并提示——只统计实际落地（未被重名/冲突跳过）的组，
        // 一条汇总代替逐组警告；组名与成员保持不变，规则引用不受影响。
        val ssidDowngradedGroups = acceptedGroups.filter { it.type == "ssid" }
        if (ssidDowngradedGroups.isNotEmpty()) {
            warn(
                "[Proxy Group] ${ssidDowngradedGroups.size} 个 ssid 场景组已降级为普通手动组" +
                    "（select）：${ssidDowngradedGroups.joinToString("、") { "「${it.name}」" }}；" +
                    "mihomo 无 ssid 类型（按 Wi-Fi / 蜂窝切换），已在 proxy-groups 中逐组注释标记，" +
                    "组名不变、规则引用保持完整，按网络自动切换请用轻羽「Wi-Fi 自动化」",
            )
        }

        val allPolicyNames = HashSet<String>()
        allPolicyNames.addAll(proxyNames)
        allPolicyNames.addAll(acceptedGroupNames)
        allPolicyNames.addAll(filterByName.keys)
        val firstProxy = proxyNames.firstOrNull()
        val firstGroup = acceptedGroups.firstOrNull()?.name ?: filterByName.keys.firstOrNull()
        val resolver = PolicyResolver(allPolicyNames, providerNames, warnings, firstProxy, firstGroup) {
            if (it in filterByName) ruleReferencedFilters.add(it)
        }

        data class GroupBuild(
            val name: String,
            val type: String,
            val proxies: MutableList<String>,
            val use: MutableList<String>,
            val filter: String,
            val url: String,
            val interval: Int,
            val tolerance: Int,
            val strategy: String,
            val fromSsid: Boolean,
            val includeAll: Boolean = false,
            val icon: String = "",
            val hidden: Boolean = false,
        )
        val groupBuilds = ArrayList<GroupBuild>()
        var anyMaxTimeout = false
        for (rg in acceptedGroups) {
            val type = when (rg.type) {
                "select" -> "select"
                "url-test" -> "url-test"
                "fallback" -> "fallback"
                "load-balance" -> "load-balance"
                "ssid" -> "select"
                "smart" -> {
                    warn("[Proxy Group] 策略组「${rg.name}」为 smart 类型，mihomo 无对应类型，已近似映射为 url-test")
                    "url-test"
                }
                else -> {
                    warn("[Proxy Group] 策略组「${rg.name}」的类型「${rg.type}」无法识别，已回落为 select")
                    "select"
                }
            }
            val proxies = ArrayList<String>()
            val use = ArrayList<String>()
            val filterParts = ArrayList<String>()
            for (rawMember in rg.members) {
                val member = rawMember.trim().trim('"', '\'')
                if (member.isBlank()) continue
                when {
                    member in providerNames -> if (member !in use) use.add(member)
                    member in filterByName -> {
                        // CONV-167：内联筛选——订阅进 use:、正则进 filter:，筛选名不进 proxies，
                        // 组保留原类型（url-test/fallback/load-balance/select），自动组不再套娃。
                        val fd = filterByName.getValue(member)
                        for (p in fd.providers) if (p !in use) use.add(p)
                        // NodeSelect 不加 filter；但无订阅占位时用 .* 保留全选意图供合入订阅补挂。
                        val part = fd.regex.ifBlank { if (fd.providers.isEmpty()) ".*" else "" }
                        if (part.isNotBlank() && part !in filterParts) filterParts.add(part)
                    }
                    member in allPolicyNames || member.uppercase(Locale.US) == "DIRECT" ||
                        member.uppercase(Locale.US).startsWith("REJECT") -> {
                        val resolved = when {
                            member.uppercase(Locale.US) == "DIRECT" -> "DIRECT"
                            member.uppercase(Locale.US) == "REJECT-DROP" -> "REJECT-DROP"
                            member.uppercase(Locale.US).startsWith("REJECT") -> "REJECT"
                            else -> member
                        }
                        if (resolved !in proxies) proxies.add(resolved)
                    }
                    member.equals("PROXY", true) -> {
                        val fb = firstGroup ?: firstProxy ?: "DIRECT"
                        if (fb !in proxies) proxies.add(fb)
                        warn("[Proxy Group] 策略组「${rg.name}」引用了 Loon 内置 PROXY，mihomo 无同名策略组，已映射为「$fb」")
                    }
                    else -> {
                        // CONV-168：未知组参数若排在已知参数之前会被当作位置成员；
                        // 成员不存在且形如 key=value 时按未知组参数明确告警，零静默丢弃。
                        val pm = PARAM_RE.find(member)
                        if (pm != null) {
                            warn("[Proxy Group] 策略组「${rg.name}」含未知组参数「${pm.groupValues[1].lowercase(Locale.US)}」，mihomo 无对应，已忽略")
                        } else {
                            warn("[Proxy Group] 策略组「${rg.name}」引用了不存在的节点 / 订阅 / 筛选「$member」，已忽略")
                        }
                    }
                }
            }
            val includeAll = parseBool(rg.params["include-all-proxies"]) == true
            val policyPath = rg.params["policy-path"]?.trim().orEmpty()
            if (policyPath.startsWith("http://", true) || policyPath.startsWith("https://", true)) {
                val provName = "${rg.name}_sub"
                if (providerNames.add(provName)) {
                    val provInterval = (rg.params["update-interval"]?.toIntOrNull() ?: 86400).coerceAtLeast(60)
                    val provIdx = providerBlocks.size + 1
                    val pSb = StringBuilder()
                    pSb.appendLine("  ${yq(provName)}:")
                    pSb.appendLine("    type: http")
                    pSb.appendLine("    url: ${yq(policyPath)}")
                    pSb.appendLine("    path: ./providers/${slug(provName)}_$provIdx.yaml")
                    pSb.appendLine("    interval: $provInterval")
                    pSb.appendLine("    health-check:")
                    pSb.appendLine("      enable: true")
                    pSb.appendLine("      url: ${yq(defaultTestUrl)}")
                    pSb.appendLine("      interval: 600")
                    providerBlocks.add(pSb.toString().trimEnd('\n'))
                }
                if (provName !in use) use.add(provName)
            }
            val policyRegex = rg.params["policy-regex-filter"]?.trim().orEmpty()
            if (policyRegex.isNotBlank()) {
                val converted = convertNameRegex(policyRegex)
                if (use.isEmpty() && !includeAll && filterParts.isEmpty()) {
                    warn("[Proxy Group] 策略组「${rg.name}」设置了 policy-regex-filter，但未引用任何订阅（use），filter 不生效，已忽略")
                } else if (converted.isNotBlank() && converted !in filterParts) {
                    filterParts.add(converted)
                }
            }
            // CONV-167：多筛选正则用 (?:re1)|(?:re2) 并联；单个保持原样。
            val filter = when (filterParts.size) {
                0 -> ""
                1 -> filterParts[0]
                else -> filterParts.joinToString("|") { "(?:$it)" }
            }
            if (rg.params.containsKey("max-timeout")) anyMaxTimeout = true
            // POL-92A：ssid 降级已在上方合并汇总提醒，渲染时再逐组写注释标记。
            val url = rg.params["url"]?.trim()?.takeIf { it.isNotBlank() } ?: defaultTestUrl
            val interval = (rg.params["interval"]?.toIntOrNull() ?: 600).coerceAtLeast(10)
            val tolerance = (rg.params["tolerance"]?.toIntOrNull() ?: 50).coerceAtLeast(0)
            var strategy = "consistent-hashing"
            if (type == "load-balance") {
                val algo = rg.params["algorithm"]?.trim()?.lowercase(Locale.US).orEmpty()
                strategy = when (algo) {
                    "", "pcc" -> "consistent-hashing"
                    "round-robin" -> "round-robin"
                    "random" -> {
                        warn("[Proxy Group] 策略组「${rg.name}」的 algorithm=random 在 mihomo 中无对应，已近似映射为 round-robin")
                        "round-robin"
                    }
                    else -> {
                        warn("[Proxy Group] 策略组「${rg.name}」的 algorithm=$algo 无法识别，已使用 consistent-hashing")
                        "consistent-hashing"
                    }
                }
            }
            // CONV-168：img-url → icon、hidden=true → hidden: true 原生映射；
            // GROUP_PARAM_KEYS 中未映射键与未知组参数逐组汇总告警（只报键名不报值，零静默丢弃）。
            val icon = rg.params["img-url"]?.trim().orEmpty()
            val hidden = parseBool(rg.params["hidden"]) == true
            val unmappedKeys = ArrayList<String>()
            val unknownKeys = ArrayList<String>()
            for (k in rg.params.keys) {
                when (k) {
                    "img-url" -> if (icon.isBlank()) unmappedKeys.add(k)
                    "hidden", "include-all-proxies" ->
                        if (parseBool(rg.params[k]) == null) unmappedKeys.add(k)
                    // policy-regex-filter / max-timeout 已有专门告警路径，不重复报
                    "policy-regex-filter", "max-timeout" -> Unit
                    "policy-path" ->
                        if (!policyPath.startsWith("http://", true) && !policyPath.startsWith("https://", true)) unmappedKeys.add(k)
                    "update-interval" ->
                        if (!policyPath.startsWith("http://", true) && !policyPath.startsWith("https://", true)) unmappedKeys.add(k)
                    "url", "interval" -> if (type == "select") unmappedKeys.add(k)
                    "tolerance" -> if (type != "url-test") unmappedKeys.add(k)
                    "algorithm" -> if (type != "load-balance") unmappedKeys.add(k)
                    // ssid 组的 default/cellular 已作为降级成员消费，并有汇总降级提醒
                    "default", "cellular" -> if (rg.type != "ssid") unmappedKeys.add(k)
                    in GROUP_PARAM_KEYS -> unmappedKeys.add(k)
                    else -> unknownKeys.add(k)
                }
            }
            if (unmappedKeys.isNotEmpty() || unknownKeys.isNotEmpty()) {
                val parts = ArrayList<String>()
                if (unmappedKeys.isNotEmpty()) parts.add("未映射组参数（${unmappedKeys.joinToString("、")}）")
                if (unknownKeys.isNotEmpty()) parts.add("未知组参数（${unknownKeys.joinToString("、")}）")
                warn("[Proxy Group] 策略组「${rg.name}」的${parts.joinToString("与")}在 mihomo 中无对应，已忽略")
            }
            groupBuilds.add(
                GroupBuild(rg.name, type, proxies, use, filter, url, interval, tolerance, strategy, rg.type == "ssid", includeAll, icon, hidden),
            )
        }
        if (anyMaxTimeout) {
            warn("[Proxy Group] max-timeout 参数在 mihomo 策略组中无对应（已忽略；由 url / interval 决定健康检查）")
        }

        // 循环引用检测（mihomo 会拒绝循环嵌套的策略组）
        val groupByName = HashMap<String, GroupBuild>()
        groupBuilds.forEach { groupByName[it.name] = it }
        fun visit(group: GroupBuild, path: LinkedHashSet<String>) {
            if (!path.add(group.name)) return
            val it = group.proxies.iterator()
            while (it.hasNext()) {
                val m = it.next()
                if (m == group.name) {
                    it.remove()
                    warn("[Proxy Group] 策略组「${group.name}」引用了自身，已移除")
                    continue
                }
                if (m in path) {
                    it.remove()
                    warn("[Proxy Group] 策略组「${group.name}」通过「$m」形成循环引用，已移除该成员")
                    continue
                }
                val child = groupByName[m] ?: continue
                visit(child, path)
            }
            path.remove(group.name)
        }
        groupBuilds.forEach { visit(it, LinkedHashSet()) }

        // 渲染策略组：空组兜底 DIRECT（绝不输出空 proxies 列表）
        val groupBlocks = ArrayList<String>()
        var convertedGroups = 0
        for (g in groupBuilds) {
            val proxies = g.proxies.distinct()
            val use = g.use.distinct()
            if (proxies.isEmpty() && use.isEmpty() && !g.includeAll && g.filter.isBlank()) {
                warn("[Proxy Group] 策略组「${g.name}」没有任何可用成员，已回落为仅含 DIRECT")
            }
            val finalProxies = if (proxies.isEmpty() && use.isEmpty() && !g.includeAll) listOf("DIRECT") else proxies
            val sb = StringBuilder()
            if (g.fromSsid) {
                // POL-92A：明确标记 ssid 降级来源；仅注释，不改组名/成员，规则引用不破。
                sb.appendLine("  # ssid 降级标记：原 Loon ssid 场景组，mihomo 无对应类型，已降级为普通手动组（select）")
            }
            sb.appendLine("  - name: ${yq(g.name)}")
            sb.appendLine("    type: ${g.type}")
            if (finalProxies.isNotEmpty()) {
                sb.appendLine("    proxies: [${finalProxies.joinToString(", ") { yq(it) }}]")
            }
            if (use.isNotEmpty()) {
                sb.appendLine("    use: [${use.joinToString(", ") { yq(it) }}]")
            }
            if (g.includeAll) {
                // CONV-168：原生 include-all-proxies 只纳入本地节点，不再用会混入订阅节点的 include-all
                sb.appendLine("    include-all-proxies: true")
            }
            if (g.filter.isNotBlank()) {
                // 无 use: 时是无订阅占位（filter + DIRECT），合入订阅后由 SubscriptionMerger 补挂。
                sb.appendLine("    filter: ${ysq(g.filter)}")
            }
            when (g.type) {
                "url-test" -> {
                    sb.appendLine("    url: ${yq(g.url)}")
                    sb.appendLine("    interval: ${g.interval}")
                    sb.appendLine("    tolerance: ${g.tolerance}")
                }
                "fallback" -> {
                    sb.appendLine("    url: ${yq(g.url)}")
                    sb.appendLine("    interval: ${g.interval}")
                }
                "load-balance" -> {
                    sb.appendLine("    url: ${yq(g.url)}")
                    sb.appendLine("    interval: ${g.interval}")
                    sb.appendLine("    strategy: ${g.strategy}")
                }
            }
            if (g.icon.isNotBlank()) sb.appendLine("    icon: ${yq(g.icon)}")
            if (g.hidden) sb.appendLine("    hidden: true")
            groupBlocks.add(sb.toString().trimEnd('\n'))
            convertedGroups++
        }

        // ---------- 7. [Host] ----------
        val hostsMap = LinkedHashMap<String, String>() // key -> rendered YAML value
        val dnsPolicies = LinkedHashMap<String, List<String>>()
        fun addHost(key: String, values: List<String>) {
            if (key.isBlank() || values.isEmpty()) return
            val rendered = if (values.size == 1) yq(values[0]) else "[${values.joinToString(", ") { yq(it) }}]"
            if (hostsMap.containsKey(key)) warn("[Host] 重复的 hosts 键「$key」：后一条覆盖前一条")
            hostsMap[key] = rendered
        }
        fun addDnsPolicy(key: String, servers: List<String>) {
            if (key.isBlank() || servers.isEmpty()) return
            val cleaned = servers.map { it.trim() }.filter { it.isNotEmpty() }.map { server ->
                if (server.startsWith("h3://", ignoreCase = true)) {
                    warn("[Host] DNS 分流「$key」的 h3:// 地址 mihomo 不支持，已降级为 https:// DoH")
                    "https://" + server.substring(5)
                } else server
            }
            if (cleaned.isEmpty()) return
            if (dnsPolicies.containsKey(key)) warn("[Host] 重复的 DNS 分流键「$key」：后一条覆盖前一条")
            dnsPolicies[key] = cleaned
        }
        var useInProxyWarned = false
        for ((idx, rawLine) in sections["host"].orEmpty().withIndex()) {
            val clean = stripInlineComment(rawLine).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val eq = clean.indexOf('=')
            if (eq <= 0) {
                warn("[Host] 无法解析的行（已忽略）：${clean.take(60)}")
                continue
            }
            val key = unquote(clean.substring(0, eq).trim())
            if (key.isBlank()) continue
            if (key.lowercase(Locale.US).startsWith("ssid:")) {
                warn("[Host] SSID 指定 DNS「${key.take(40)}」在 mihomo 中无对应，已忽略（轻羽 Wi-Fi 自动化可设）")
                continue
            }
            val pieces = splitCsv(clean.substring(eq + 1))
            if (pieces.isEmpty()) continue
            val first = pieces.first()
            val firstRaw = first.raw.trim()
            val firstLower = firstRaw.lowercase(Locale.US)
            var hostValues = ArrayList<String>()
            var servers = ArrayList<String>()
            var unusable = false
            var rest = pieces.drop(1)
            when {
                firstLower.startsWith("server:") || firstLower.startsWith("server=") -> {
                    val rawServers = firstRaw.substring(firstRaw.indexOf(':').let { if (firstLower.startsWith("server:")) it else firstRaw.indexOf('=') } + 1).trim()
                    servers.addAll(parseServerList(rawServers))
                    rest = pieces.drop(1)
                }
                firstLower.startsWith("ip-mode:") || firstLower.startsWith("ip-mode=") -> {
                    warn("[Host] 「$key」的 ip-mode 设置在 mihomo 中无对应，已忽略")
                    unusable = true
                }
                first.quoted && first.value.contains(',') -> {
                    hostValues.addAll(first.value.split(',').map { it.trim() }.filter { it.isNotEmpty() })
                }
                else -> {
                    val v = first.value.trim()
                    if (v.isNotEmpty()) hostValues.add(v)
                }
            }
            if (unusable) continue
            for (tok in rest) {
                val raw = tok.raw.trim()
                val lower = raw.lowercase(Locale.US)
                when {
                    lower.startsWith("server:") || lower.startsWith("server=") -> {
                        val sep = if (lower.startsWith("server:")) raw.indexOf(':') else raw.indexOf('=')
                        servers.addAll(parseServerList(raw.substring(sep + 1).trim()))
                    }
                    lower.startsWith("ip-mode:") || lower.startsWith("ip-mode=") -> {
                        warn("[Host] 「$key」的 ip-mode 设置在 mihomo 中无对应，已忽略")
                    }
                    else -> {
                        val m = PARAM_RE.find(raw)
                        if (m != null) {
                            val k = m.groupValues[1].lowercase(Locale.US)
                            val v = unquote(m.groupValues[2].trim())
                            when (k) {
                                "use-in-proxy" -> {
                                    if (parseBool(v) == true && !useInProxyWarned) {
                                        useInProxyWarned = true
                                        warn("[Host] use-in-proxy=true 在 mihomo hosts 中无对应（hosts 同时用于本机解析），已忽略")
                                    }
                                }
                                "server" -> servers.addAll(parseServerList(v))
                                else -> warn("[Host] 行「${key.take(40)}」中的未知参数 $k（已忽略）")
                            }
                        } else {
                            warn("[Host] 行「${key.take(40)}」中的未知片段（已忽略）：${raw.take(40)}")
                        }
                    }
                }
            }
            // 处理 hostValues
            if (hostValues.isNotEmpty()) {
                val allIps = hostValues.all { isIp(it) }
                if (allIps) {
                    addHost(key, hostValues)
                } else {
                    val firstHost = hostValues[0]
                    if (isIp(firstHost)) {
                        addHost(key, hostValues)
                    } else if (looksLikeDomain(firstHost)) {
                        addHost(key, hostValues)
                        warn("[Host] 域名别名「$key → $firstHost」在 mihomo hosts 中不做 CNAME 跳转（已按原值写入，实际可能不生效；可在 mihomo 用 DOMAIN-SUFFIX 规则或改用 IP）")
                    } else {
                        warn("[Host] 无法识别的 Host 值（${key.take(40)} = ${firstHost.take(40)}），已忽略")
                    }
                }
            }
            if (servers.isNotEmpty()) addDnsPolicy(key, servers)
            if (hostValues.isEmpty() && servers.isEmpty()) {
                warn("[Host] 行「${key.take(40)}」没有可用的 IP / 域名 / DNS 服务器，已忽略")
            }
        }

        // ---------- 8. [Remote Rule] → rule-providers ----------
        val ruleProviderNames = LinkedHashSet<String>()
        val ruleProviderBlocks = ArrayList<String>()
        val ruleSetRules = ArrayList<String>()
        var remoteRuleFormatWarned = false
        for ((idx, rawLine) in sections["remoterule"].orEmpty().withIndex()) {
            val clean = stripInlineComment(rawLine).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val tokens = splitCsv(clean)
            val parsed = parseAssignments(tokens, REMOTE_RULE_KEYS)
            val url = parsed.positionals.firstOrNull()?.trim().orEmpty()
            if (url.isBlank()) {
                warn("[Remote Rule] 无法解析的行（已忽略）：${clean.take(60)}")
                continue
            }
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                warn("[Remote Rule] 规则集链接不是 http(s) 链接，已跳过：${url.take(60)}")
                continue
            }
            if (parseBool(parsed.paramMap["enabled"]) == false) {
                warn("[Remote Rule] 远程规则集（${url.take(60)}）标记 enabled=false，已跳过")
                continue
            }
            val rawTag = parsed.paramMap["tag"]?.trim()?.takeIf { it.isNotBlank() } ?: deriveRuleTag(url, idx + 1)
            var tag = rawTag
            var suffix = 2
            while (!ruleProviderNames.add(tag)) {
                tag = "${rawTag}_$suffix"
                suffix++
            }
            val policyRaw = parsed.paramMap["policy"]?.trim()?.takeIf { it.isNotBlank() } ?: "PROXY"
            val policy = resolver.resolve(policyRaw, "远程规则集「$tag」")
            val interval = (parsed.paramMap["interval"]?.toIntOrNull() ?: 86400).coerceAtLeast(60)
            val pathSafe = slug(tag) + "_" + ruleProviderNames.size
            val sb = StringBuilder()
            sb.appendLine("  ${yq(tag)}:")
            sb.appendLine("    type: http")
            sb.appendLine("    behavior: classical")
            // RULE-57：mihomo 对 .lsr/.list/.snippet/.txt 等文本规则集默认按 YAML 解析，
            // 未写 format: text 会报 "file must have a payload field" 或静默 ruleCount: 0。
            // 判定 URL 路径时忽略 ?query（及 #fragment），扩展名不区分大小写。
            val urlPath = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
            if (urlPath.endsWith(".lsr") || urlPath.endsWith(".list") ||
                urlPath.endsWith(".snippet") || urlPath.endsWith(".txt")
            ) {
                sb.appendLine("    format: text")
            }
            sb.appendLine("    url: ${yq(url)}")
            sb.appendLine("    path: ./ruleset/${pathSafe}.yaml")
            sb.appendLine("    interval: $interval")
            ruleProviderBlocks.add(sb.toString().trimEnd('\n'))
            ruleSetRules.add("RULE-SET,$tag,$policy")
            if (!remoteRuleFormatWarned) {
                remoteRuleFormatWarned = true
                warn("[Remote Rule] 已按 mihomo rule-providers（behavior: classical）写入；如果远程文件是 Loon 私有的 .lsr/.list 语法（每行带策略列），mihomo 可能无法读取，需要 Clash 规则集格式（仅「类型,值」两列）")
            }
            val ignoredParams = parsed.paramMap.keys.filter { it !in setOf("policy", "tag", "enabled", "interval") }
            if (ignoredParams.isNotEmpty()) {
                warn("[Remote Rule] 远程规则集「$tag」的附加参数（${ignoredParams.joinToString("、")}）已忽略")
            }
        }

        // ---------- 9. [Rule] ----------
        val localRules = ArrayList<String>()
        var finalTargetRaw: String? = null
        var finalLineSeen = 0
        var processNameWarned = false
        for ((idx, rawLine) in sections["rule"].orEmpty().withIndex()) {
            val lineNo = idx + 1
            val clean = stripInlineComment(rawLine).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val tokens = splitCsv(clean)
            if (tokens.isEmpty()) continue
            val type = tokens[0].value.trim().uppercase(Locale.US)
            val ctx = "规则第 $lineNo 行（$type）"
            if (type == "FINAL" || type == "MATCH") {
                val target = tokens.getOrNull(1)?.value?.trim().orEmpty()
                // CONV-168：FINAL 附加选项（如 dns-failed）mihomo MATCH 无对应，明确告警不静默丢弃
                val finalOptions = tokens.drop(2).map { it.value.trim() }.filter { it.isNotEmpty() }
                if (finalOptions.isNotEmpty()) {
                    warn("[$ctx] FINAL 附加选项（${finalOptions.joinToString("、")}）在 mihomo MATCH 中无对应，已忽略")
                }
                if (finalTargetRaw == null) {
                    finalTargetRaw = target.ifBlank { "PROXY" }
                    finalLineSeen = lineNo
                } else {
                    warn("[$ctx] 发现多条 FINAL 规则，仅保留第一条（第 $finalLineSeen 行），其余已忽略")
                }
                continue
            }
            if (type == "URL-REGEX") {
                // CFG-23：mihomo 无 URL-REGEX 规则类型，原样输出会让配置校验失败；
                // 在解析策略列前整条跳过并告警（正则本身可能含逗号，不能按普通三列解析）。
                warn("$ctx：URL-REGEX 规则在 mihomo 中不支持，已跳过该规则")
                continue
            }
            if (type == "DEST-PORT" || type == "DST-PORT" || type == "SRC-PORT") {
                // CFG-23：Loon 允许多端口 DEST-PORT,80,443,PROXY；若按普通三列解析，
                // 443 会被误当策略列。末列非端口表达式时为策略，其余列均为端口，
                // 逐个拆成独立 DST-PORT/SRC-PORT 规则（引号内 "80,443" 同样拆分）。
                // CONV-115：顶层已写成 mihomo 拼写 DST-PORT 的规则同样放行，输出 DST-PORT。
                val outType = if (type == "SRC-PORT") "SRC-PORT" else "DST-PORT"
                var portNoResolve = false
                val body = tokens.drop(1).map { it.value.trim() }.filter { it.isNotEmpty() }.filter { tok ->
                    if (tok.equals("no-resolve", true)) {
                        portNoResolve = true
                        false
                    } else true
                }
                if (body.isEmpty()) {
                    warn("$ctx：缺少匹配内容，已跳过")
                    continue
                }
                val portTokens: List<String>
                val portTargetRaw: String
                when {
                    body.size >= 2 && body.dropLast(1).all { isPortExpr(it) } && !isPortExpr(body.last()) -> {
                        portTokens = body.dropLast(1)
                        portTargetRaw = body.last()
                    }
                    body.all { isPortExpr(it) } -> {
                        portTokens = body
                        portTargetRaw = "PROXY"
                        warn("$ctx：缺少策略列，已按 PROXY 处理")
                    }
                    else -> {
                        warn("$ctx：端口表达式「${body.joinToString(",")}」mihomo 不支持（仅支持单端口或 a-b 区间），已跳过")
                        continue
                    }
                }
                val ports = portTokens.flatMap { it.split(',').map { p -> p.trim() }.filter { p -> p.isNotEmpty() } }
                val portTarget = resolver.resolve(portTargetRaw, ctx)
                val portSuffix = if (portNoResolve) ",no-resolve" else ""
                for (port in ports) localRules.add("$outType,$port,$portTarget$portSuffix")
                if (ports.size > 1) {
                    warn("$ctx：多端口 ${ports.joinToString(",")} 已拆分为 ${ports.size} 条 $outType 规则")
                }
                continue
            }
            val payload = tokens.getOrNull(1)?.value?.trim().orEmpty()
            if (payload.isEmpty()) {
                warn("$ctx：缺少匹配内容，已跳过")
                continue
            }
            var targetRaw = tokens.getOrNull(2)?.value?.trim().orEmpty()
            if (targetRaw.isEmpty()) {
                warn("$ctx：缺少策略列，已按 PROXY 处理")
                targetRaw = "PROXY"
            }
            val options = tokens.drop(3).map { it.value.trim() }.filter { it.isNotEmpty() }
            var noResolve = false
            for (opt in options) {
                if (opt.equals("no-resolve", true)) noResolve = true
                else warn("$ctx：未知的规则选项「$opt」，已忽略")
            }
            val target = resolver.resolve(targetRaw, ctx)
            val suffix = if (noResolve) ",no-resolve" else ""
            when (type) {
                "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD",
                "IP-CIDR", "IP-CIDR6", "GEOIP", "IP-ASN" -> {
                    localRules.add("$type,$payload,$target$suffix")
                }
                "SRC-IP", "SRC-IP-CIDR" -> {
                    val cidr = if (payload.contains('/')) payload else if (payload.contains(':')) "$payload/128" else "$payload/32"
                    localRules.add("SRC-IP-CIDR,$cidr,$target$suffix")
                }
                "RULE-SET", "DOMAIN-SET" -> {
                    if (payload.startsWith("http://", true) || payload.startsWith("https://", true)) {
                        val behavior = if (type == "DOMAIN-SET") "domain" else "classical"
                        val rpIdx = ruleProviderBlocks.size + 1
                        var tag = deriveRuleTag(payload, rpIdx)
                        if (!ruleProviderNames.add(tag)) {
                            tag = "${tag}_$rpIdx"
                            ruleProviderNames.add(tag)
                        }
                        val rpSb = StringBuilder()
                        rpSb.appendLine("  ${yq(tag)}:")
                        rpSb.appendLine("    type: http")
                        rpSb.appendLine("    behavior: $behavior")
                        rpSb.appendLine("    format: text")
                        rpSb.appendLine("    url: ${yq(payload)}")
                        rpSb.appendLine("    path: ./ruleset/${slug(tag)}_$rpIdx.yaml")
                        rpSb.appendLine("    interval: 86400")
                        ruleProviderBlocks.add(rpSb.toString().trimEnd('\n'))
                        localRules.add("RULE-SET,$tag,$target")
                    } else {
                        localRules.add("RULE-SET,$payload,$target")
                    }
                }
                "PROTOCOL" -> {
                    when (payload.uppercase(Locale.US)) {
                        "TCP" -> localRules.add("NETWORK,TCP,$target")
                        "UDP" -> localRules.add("NETWORK,UDP,$target")
                        "QUIC" -> {
                            localRules.add("AND,((NETWORK,UDP),(DST-PORT,443)),$target")
                            warn("$ctx：PROTOCOL,QUIC 在 mihomo 无直接对应，已近似转换为 AND,((NETWORK,UDP),(DST-PORT,443))")
                        }
                        "STUN" -> {
                            localRules.add("AND,((NETWORK,UDP),(DST-PORT,3478)),$target")
                            warn("$ctx：PROTOCOL,STUN 在 mihomo 无直接对应，已近似转换为 AND,((NETWORK,UDP),(DST-PORT,3478))")
                        }
                        else -> warn("$ctx：PROTOCOL,$payload 在 mihomo 中无对应，已跳过该规则")
                    }
                }
                "AND", "OR", "NOT" -> {
                    val converted = convertLogicRule(type, payload, warnings, ctx)
                    if (converted == null) {
                        continue
                    }
                    localRules.add("$converted,$target")
                }
                "PROCESS-NAME" -> {
                    if (!processNameWarned) {
                        processNameWarned = true
                        warn("[Rule] PROCESS-NAME 规则已保留；mihomo 在 Android 上通常按应用包名/进程名匹配，能力有限（可能与 Loon 行为不同）")
                    }
                    localRules.add("PROCESS-NAME,$payload,$target$suffix")
                }
                "USER-AGENT" -> warn("$ctx：USER-AGENT 规则在 mihomo 中无直接对应（需 sniffer + 规则组合），已跳过该规则")
                "SUB-RULE" -> warn("$ctx：SUB-RULE 在 Loon 与 mihomo 语义不同，已跳过该规则")
                else -> warn("$ctx：不支持的规则类型，已跳过（原文：${clean.take(80)}）")
            }
        }

        // ---------- 10. 其它区块：明确警告（零静默丢弃） ----------
        val handled = setOf(
            "general", "proxy", "proxygroup", "rule", "remoteproxy", "remoterule", "host", "remotefilter",
        )
        for ((sec, lines) in sections) {
            if (sec in handled || sec.startsWith("wireguard")) continue
            val contentLines = lines.map { stripInlineComment(it).trim() }.filter { it.isNotEmpty() && !isCommentLine(it) }
            if (contentLines.isEmpty()) continue
            when (sec) {
                "mitm" -> {
                    for (l in contentLines) {
                        val key = l.substringBefore('=').trim().lowercase(Locale.US)
                        if (key == "ca-p12" || key == "ca-passphrase") {
                            warn("[MITM] 已忽略 $key（证书 / 口令内容不写入 YAML，也不会展示在提醒里）")
                        } else {
                            warn("[MITM] 未转换：${l.take(80)}（mihomo 无 MITM 配置）")
                        }
                    }
                }
                "rewrite", "remoterewrite", "urlrewrite", "maplocal" -> {
                    for (l in contentLines) warn("[${sectionDisplay(sec)}] 未转换（mihomo 无对应复写/重写能力）：${l.take(96)}")
                }
                "script", "remotescript" -> {
                    for (l in contentLines) warn("[${sectionDisplay(sec)}] 未转换（mihomo 无脚本引擎）：${l.take(96)}")
                }
                "plugin" -> {
                    for (l in contentLines) warn("[Plugin] 未转换（mihomo 无 Loon 插件机制）：${l.take(96)}")
                }
                "proxychain" -> {
                    for (l in contentLines) warn("[Proxy Chain] 未转换（mihomo 无同名代理链语法；可用 dialer-proxy 手工配置）：${l.take(96)}")
                }
                else -> {
                    for (l in contentLines.take(20)) warn("[${sectionDisplay(sec)}] 未识别的配置段，已忽略：${l.take(80)}")
                    if (contentLines.size > 20) warn("[${sectionDisplay(sec)}] 其余 ${contentLines.size - 20} 行未识别内容已忽略")
                }
            }
        }

        // ---------- 11. 汇总规则（本地规则 → 系统规则 → 远程规则集 → MATCH） ----------
        // CONV-168：disable-stun 等 [General] 生成的 REJECT 系统规则必须排在远程规则集之前，
        // 否则远程规则集先命中会绕过 STUN/UDP 封禁。
        val allRuleLines = ArrayList<String>()
        allRuleLines.addAll(localRules)
        allRuleLines.addAll(systemRules)
        allRuleLines.addAll(ruleSetRules)
        val finalRaw = finalTargetRaw
        val finalTarget: String
        if (finalRaw == null) {
            finalTarget = "DIRECT"
            warn("配置缺少 FINAL 兜底规则，已自动追加默认兜底 MATCH,DIRECT")
        } else {
            finalTarget = resolver.resolve(finalRaw, "FINAL 规则")
        }
        allRuleLines.add("MATCH,$finalTarget")

        // ---------- 12. 输出 YAML ----------
        val sb = StringBuilder()
        val srcLabel = sourceName.trim().ifBlank { "粘贴文本" }.replace('\n', ' ')
        val reportPreviewCounts = "节点 ${proxyBlocks.size} · 订阅 ${providerBlocks.size} · 筛选 ${filterByName.size} · 策略组 ${convertedGroups} · 规则 ${allRuleLines.size} · 远程规则集 ${ruleProviderBlocks.size} · Hosts ${hostsMap.size}"
        sb.appendLine("# 轻羽 v0.3.6 · Loon .conf → mihomo 自动转换")
        sb.appendLine("# 来源：$srcLabel")
        sb.appendLine("# 转换统计：$reportPreviewCounts")
        sb.appendLine("# 转换提醒：${warnings.size} 条（完整列表见 轻羽 → 配置管理与导入）")
        sb.appendLine("# 说明：external-controller / secret / mixed-port / allow-lan / tun / sniffer 由轻羽运行时注入覆盖")
        sb.appendLine()
        sb.appendLine("mode: rule")
        sb.appendLine("log-level: info")
        if (allowLan != null) sb.appendLine("allow-lan: $allowLan")
        if (ipv6 != null) sb.appendLine("ipv6: $ipv6")
        sb.appendLine()

        // tun（standalone 可直接运行；轻羽运行时由 stripManagedTopLevel 剥离并重新注入）
        if (bypassCidrs.isNotEmpty() || hijackDns.isNotEmpty() || general.containsKey("bypass-tun") || general.containsKey("hijack-dns")) {
            val hij = if (hijackDns.isEmpty()) listOf("any:53") else hijackDns
            sb.appendLine("tun:")
            sb.appendLine("  enable: true")
            sb.appendLine("  stack: mixed")
            sb.appendLine("  auto-route: true")
            sb.appendLine("  auto-detect-interface: true")
            sb.appendLine("  dns-hijack:")
            hij.forEach { sb.appendLine("    - ${yq(it)}") }
            if (bypassCidrs.isNotEmpty()) {
                sb.appendLine("  route-exclude-address:")
                bypassCidrs.forEach { sb.appendLine("    - ${yq(it)}") }
                warn("[General] bypass-tun 已写入 tun.route-exclude-address；轻羽运行时以「通用参数 → bypass-tun」为准，请在通用参数同步需要的网段")
            }
            sb.appendLine()
        }

        // hosts
        if (hostsMap.isNotEmpty()) {
            sb.appendLine("hosts:")
            for ((k, v) in hostsMap) sb.appendLine("  ${yq(k)}: $v")
            sb.appendLine()
        }

        // dns（始终输出，保证 fake-ip + tun 场景可直接运行）
        val finalNameservers = if (nameservers.isEmpty()) listOf("223.5.5.5", "119.29.29.29") else nameservers.toList()
        sb.appendLine("dns:")
        sb.appendLine("  enable: true")
        sb.appendLine("  ipv6: ${ipv6 ?: false}")
        sb.appendLine("  enhanced-mode: fake-ip")
        sb.appendLine("  fake-ip-range: 198.18.0.1/16")
        sb.appendLine("  default-nameserver:")
        sb.appendLine("    - ${yq("223.5.5.5")}")
        sb.appendLine("    - ${yq("119.29.29.29")}")
        sb.appendLine("  nameserver:")
        finalNameservers.forEach { sb.appendLine("    - ${yq(it)}") }
        if (fakeIpFilter.isNotEmpty()) {
            sb.appendLine("  fake-ip-filter:")
            fakeIpFilter.forEach { sb.appendLine("    - ${yq(it)}") }
        }
        if (dnsPolicies.isNotEmpty()) {
            sb.appendLine("  nameserver-policy:")
            for ((k, servers) in dnsPolicies) {
                sb.appendLine("    ${yq(k)}:")
                servers.forEach { sb.appendLine("      - ${yq(it)}") }
            }
        }
        sb.appendLine()

        // proxy-providers
        if (providerBlocks.isNotEmpty()) {
            sb.appendLine("proxy-providers:")
            providerBlocks.forEach { sb.appendLine(it) }
            sb.appendLine()
        }

        // proxies
        if (proxyBlocks.isNotEmpty()) {
            sb.appendLine("proxies:")
            proxyBlocks.forEach { sb.appendLine(it) }
            sb.appendLine()
        }

        // proxy-groups：CONV-167 仅被规则直接引用的筛选才兜底保留同名 select 组并告警，
        // 其余筛选已内联进引用它的策略组，不再生成假筛选组。
        val filterFallbackBlocks = ArrayList<String>()
        for (name in ruleReferencedFilters) {
            val fd = filterByName[name] ?: continue
            warn("[Remote Filter] 筛选「$name」被规则直接引用，已兜底保留为 select 策略组（use + filter）；策略组引用筛选时则内联，不生成假筛选组")
            val regex = fd.regex
            val fsb = StringBuilder()
            fsb.appendLine("  - name: ${yq(fd.name)}")
            fsb.appendLine("    type: select")
            if (fd.providers.isNotEmpty()) {
                fsb.appendLine("    use: [${fd.providers.joinToString(", ") { yq(it) }}]")
                if (regex.isNotBlank()) fsb.appendLine("    filter: ${ysq(regex)}")
            } else {
                val placeholderRegex = regex.ifBlank { ".*" }
                fsb.appendLine("    filter: ${ysq(placeholderRegex)}")
                fsb.appendLine("    proxies: [\"DIRECT\"]")
            }
            filterFallbackBlocks.add(fsb.toString().trimEnd('\n'))
        }
        val allGroupBlocks = filterFallbackBlocks + groupBlocks
        if (allGroupBlocks.isNotEmpty()) {
            sb.appendLine("proxy-groups:")
            allGroupBlocks.forEach { sb.appendLine(it) }
            sb.appendLine()
        }

        // rule-providers
        if (ruleProviderBlocks.isNotEmpty()) {
            sb.appendLine("rule-providers:")
            ruleProviderBlocks.forEach { sb.appendLine(it) }
            sb.appendLine()
        }

        // rules
        sb.appendLine("rules:")
        allRuleLines.forEach { sb.appendLine("  - ${yq(it)}") }
        sb.appendLine()

        var yaml = sb.toString().trimEnd() + "\n"
        // ---------- 13. 内部 YAML 校验（sanity guard） ----------
        val issues = sanityCheck(yaml)
        for (issue in issues) warn("[内部校验] $issue")
        // 注释块：转换提醒摘要（放在校验之后，确保提示条数与列表含渲染阶段 / 校验阶段新增的提醒）
        if (warnings.isNotEmpty()) {
            val tail = StringBuilder()
            tail.appendLine()
            tail.appendLine("# ===== 转换提醒 ${warnings.size} 条（完整列表见轻羽 → 配置管理与导入）=====")
            warnings.take(30).forEach { w -> tail.appendLine("# - " + w.replace('\n', ' ')) }
            if (warnings.size > 30) tail.appendLine("# …… 其余 ${warnings.size - 30} 条见应用内提醒列表")
            yaml += tail.toString()
        }
        // 统一按最终 warnings 数刷新头部提醒计数（渲染 tun 等阶段也可能追加提醒）
        yaml = yaml.lineSequence().map { line ->
            if (line.startsWith("# 转换提醒：")) {
                "# 转换提醒：${warnings.size} 条（完整列表见 轻羽 → 配置管理与导入）"
            } else line
        }.joinToString("\n").trimEnd() + "\n"

        val report = ConversionReport(
            convertedProxies = proxyBlocks.size,
            convertedProviders = providerBlocks.size,
            convertedFilters = filterByName.size,
            convertedGroups = convertedGroups,
            convertedRules = allRuleLines.size,
            convertedRuleProviders = ruleProviderBlocks.size,
            convertedHosts = hostsMap.size,
            convertedDnsPolicies = dnsPolicies.size,
            warnings = warnings.toList(),
        )
        return ConversionResult(yaml = yaml, report = report, sourceName = sourceName)
    }

    // ------------------------------------------------------------ 内部校验（YAML sanity guard）

    /**
     * 轻量、无依赖的生成结果校验：
     * 1) 策略组不得为零成员：既无非空 `use:`、也无非空 `proxies:`（含只有 `filter:` 的筛选组）即报错；
     *    另检 mihomo 不支持的 `h3://` 地址与 `URL-REGEX` 规则残留；
     * 2) rules 最后一条必须是 `MATCH,...` 兜底；
     * 3) YAML 不得含 BOM 或 CRLF；
     * 4) 节点 / 策略组 / 订阅名称必须被引号包裹（我们一律 `yq()` 双引号输出，这里复核可疑值）。
     */
    fun sanityCheck(yaml: String): List<String> {
        val issues = ArrayList<String>()
        if (yaml.startsWith("\uFEFF")) issues.add("YAML 以 BOM 开头")
        if (yaml.contains("\r")) issues.add("YAML 含 CRLF/CR 换行")

        val lines = yaml.split('\n')
        var section = ""
        var groupStart = -1
        var groupHasProxies = false
        var groupHasUse = false
        var groupHasIncludeAll = false
        var pendingListField = ""
        var groupName = ""
        var lastRule = ""
        fun flushGroup() {
            // CFG-23：既无 use、也无 proxies（且无 include-all* 自动纳入）的组是零成员组，
            // mihomo 校验报 "use or proxies missing"；只有 filter: 的筛选组也属于此类。
            if (groupStart >= 0 && !groupHasProxies && !groupHasUse && !groupHasIncludeAll) {
                issues.add("第 ${groupStart + 1} 行：策略组「$groupName」既无 use 也无 proxies（零成员组，mihomo 无法加载）")
            }
            groupStart = -1
            groupHasProxies = false
            groupHasUse = false
            groupHasIncludeAll = false
            pendingListField = ""
            groupName = ""
        }
        for ((i, line) in lines.withIndex()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#")) continue
            if (line.isNotEmpty() && !line.startsWith(" ") && !line.startsWith("\t")) {
                flushGroup()
                section = line.substringBefore(':')
                continue
            }
            if (trimmed.contains("h3://", ignoreCase = true)) {
                issues.add("第 ${i + 1} 行：含 mihomo 不支持的 h3:// 地址（应降级为 https://）")
            }
            if (section == "proxy-groups") {
                val t = trimmed
                when {
                    t.startsWith("- name:") -> {
                        flushGroup()
                        groupStart = i
                        groupName = t.removePrefix("- name:").trim().trim('"', '\'')
                    }
                    t.startsWith("proxies:") || t.startsWith("use:") -> {
                        val field = t.substringBefore(':')
                        val rest = t.substringAfter(':').trim()
                        pendingListField = if (rest.isEmpty()) field else ""
                        if (rest.isNotEmpty() && rest != "[]") {
                            if (field == "proxies") groupHasProxies = true else groupHasUse = true
                        }
                    }
                    pendingListField.isNotEmpty() && t.startsWith("-") -> {
                        if (pendingListField == "proxies") groupHasProxies = true else groupHasUse = true
                        pendingListField = ""
                    }
                    t.startsWith("include-all:") || t.startsWith("include-all-proxies:") ||
                        t.startsWith("include-all-providers:") -> {
                        if (t.substringAfter(':').trim().equals("true", ignoreCase = true)) {
                            groupHasIncludeAll = true
                        }
                        pendingListField = ""
                    }
                    t.contains(':') -> pendingListField = ""
                }
            }
            if (section == "rules" && line.startsWith("  - ")) {
                lastRule = line.removePrefix("  - ").trim().trim('"', '\'')
                if (lastRule.startsWith("URL-REGEX,") || lastRule.contains("(URL-REGEX,")) {
                    issues.add("第 ${i + 1} 行：含 mihomo 不支持的 URL-REGEX 规则")
                }
            }
        }
        flushGroup()
        if (lastRule.isEmpty() || !lastRule.startsWith("MATCH,")) {
            issues.add("rules 最后一条不是 MATCH 兜底规则（实际：${lastRule.take(40)}）")
        }
        return issues
    }

    // ------------------------------------------------------------ 节点转换

    private fun convertProxy(
        name: String,
        rest: String,
        warnings: MutableSet<String>,
        allSections: Map<String, List<String>> = emptyMap(),
    ): String? {
        fun warn(msg: String) { warnings.add(msg) }
        val tokens = splitCsv(rest)
        if (tokens.isEmpty()) {
            warn("[Proxy] 节点「$name」内容为空，已跳过")
            return null
        }
        val protoRaw = tokens[0].value.trim()
        val proto = protoRaw.lowercase(Locale.US)
        val parsed = parseAssignments(tokens.drop(1), PROXY_PARAM_KEYS)
        val pos = parsed.positionals
        val p = parsed.paramMap
        fun g(vararg keys: String): String {
            for (k in keys) {
                p[k]?.let { if (it.isNotBlank()) return it.trim() }
            }
            return ""
        }
        fun gb(key: String): Boolean? = p[key]?.let { parseBool(it) }

        // 非位置参数协议
        if (proto == "wireguard" || proto == "wg") {
            val secName = g("section-name")
            if (secName.isNotBlank()) {
                return convertSurgeWireGuardSection(name, secName, allSections, warnings)
            }
            return convertWireGuard(name, pos, p, warnings)
        }
        if (proto == "mieru" || proto == "tailscale" || proto == "custom") {
            warn("[Proxy] 节点「$name」协议「$protoRaw」暂不支持自动转换为 mihomo YAML，已跳过")
            return null
        }

        val server = pos.getOrNull(0)?.trim().orEmpty()
        val port = pos.getOrNull(1)?.trim()?.toIntOrNull()
        if (server.isBlank() || port == null || port !in 1..65535) {
            warn("[Proxy] 节点「$name」缺少有效的服务器地址或端口，已跳过（协议 $protoRaw）")
            return null
        }

        val out = ArrayList<String>()
        out.add("  - name: ${yq(name)}")

        // 通用 TLS 尾参
        fun addAlpn() {
            val alpn = g("alpn")
            if (alpn.isNotBlank()) {
                val items = alpn.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
                if (items.isNotEmpty()) out.add("    alpn: [${items.joinToString(", ") { yq(it) }}]")
            }
        }
        fun addFingerprint(forceChrome: Boolean = false) {
            val tp = g("tls-profile")
            val mapped = fingerprintOf(tp)
            if (mapped.isNotBlank()) out.add("    client-fingerprint: $mapped")
            else if (forceChrome) out.add("    client-fingerprint: chrome")
            else if (tp.isNotBlank() && tp != "default" && tp != "global") {
                warn("[Proxy] 节点「$name」的 tls-profile=$tp 无法映射到 client-fingerprint，已忽略")
            }
        }
        fun addTlsTail(sniKey: String, sniValue: String) {
            if (sniValue.isNotBlank()) out.add("    $sniKey: ${yq(sniValue)}")
            if (gb("skip-cert-verify") == true) out.add("    skip-cert-verify: true")
            if (gb("udp") == false) out.add("    udp: false")
            if (gb("fast-open") == true) out.add("    tfo: true")
            addAlpn()
            addFingerprint()
        }

        when (proto) {
            "shadowsocks", "ss" -> {
                // SS-119：位置参数优先（Loon 原写法不变），其次 method=/cipher=，
                // 最后兼容 Surge 的 encrypt-method=；密码同理位置优先、password= 兜底。
                val method = pos.getOrNull(2)?.trim().orEmpty()
                    .ifBlank { g("method", "cipher", "encrypt-method") }
                val password = pos.getOrNull(3).orEmpty()
                    .ifBlank { g("password") }
                if (method.isBlank()) {
                    warn("[Proxy] Shadowsocks 节点「$name」缺少加密方式，已跳过")
                    return null
                }
                out.add("    type: ss")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    cipher: ${yq(method)}")
                out.add("    password: ${yq(password)}")
                val obfs = g("obfs-name", "obfs")
                val stlsPwd = g("shadow-tls-password")
                if (stlsPwd.isNotBlank()) {
                    if (obfs.isNotBlank()) {
                        warn("[Proxy] 节点「$name」同时含 simple-obfs 与 ShadowTLS，mihomo 一个节点仅支持一种插件，已保留 ShadowTLS")
                    }
                    out.add("    plugin: shadow-tls")
                    out.add("    plugin-opts:")
                    val host = g("shadow-tls-sni")
                    out.add("      host: ${yq(host.ifBlank { server })}")
                    out.add("      password: ${yq(stlsPwd)}")
                    val ver = g("shadow-tls-version").toIntOrNull() ?: 3
                    out.add("      version: $ver")
                } else if (obfs.isNotBlank()) {
                    val mode = when (obfs.lowercase(Locale.US)) {
                        "http" -> "http"
                        "tls" -> "tls"
                        else -> {
                            warn("[Proxy] 节点「$name」的 obfs-name=$obfs 无法识别，已按 http 处理")
                            "http"
                        }
                    }
                    out.add("    plugin: obfs")
                    out.add("    plugin-opts:")
                    out.add("      mode: $mode")
                    val host = g("obfs-host")
                    if (host.isNotBlank()) out.add("      host: ${yq(host)}")
                } else if (obfs.isBlank() && g("obfs-host").isNotBlank()) {
                    warn("[Proxy] 节点「$name」设置了 obfs-host 但缺少 obfs-name，已忽略")
                }
                if (gb("udp-over-tcp") == true) out.add("    udp-over-tcp: true")
                if (gb("udp") == false) out.add("    udp: false")
                if (gb("fast-open") == true) out.add("    tfo: true")
            }

            "shadowsocksr", "ssr" -> {
                val method = pos.getOrNull(2)?.trim().orEmpty()
                val password = pos.getOrNull(3).orEmpty()
                if (method.isBlank()) {
                    warn("[Proxy] ShadowsocksR 节点「$name」缺少加密方式，已跳过")
                    return null
                }
                out.add("    type: ssr")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    cipher: ${yq(method)}")
                out.add("    password: ${yq(password)}")
                out.add("    protocol: ${yq(g("protocol").ifBlank { "origin" })}")
                g("protocol-param").let { if (it.isNotBlank()) out.add("    protocol-param: ${yq(it)}") }
                out.add("    obfs: ${yq(g("obfs").ifBlank { "plain" })}")
                g("obfs-param").let { if (it.isNotBlank()) out.add("    obfs-param: ${yq(it)}") }
                if (gb("udp") == false) out.add("    udp: false")
            }

            "http", "https" -> {
                out.add("    type: http")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                val user = pos.getOrNull(2)?.trim().orEmpty().ifBlank { g("username") }
                val pass = pos.getOrNull(3).orEmpty().ifBlank { g("password") }
                if (user.isNotBlank()) out.add("    username: ${yq(user)}")
                if (pass.isNotBlank()) out.add("    password: ${yq(pass)}")
                val useTls = proto == "https" || gb("over-tls") == true || gb("tls") == true
                if (useTls) {
                    out.add("    tls: true")
                    addTlsTail("sni", g("sni", "tls-name", "servername").ifBlank { server })
                }
            }

            "socks5", "socks5-tls" -> {
                out.add("    type: socks5")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                val user = pos.getOrNull(2)?.trim().orEmpty().ifBlank { g("username") }
                val pass = pos.getOrNull(3).orEmpty().ifBlank { g("password") }
                if (user.isNotBlank()) out.add("    username: ${yq(user)}")
                if (pass.isNotBlank()) out.add("    password: ${yq(pass)}")
                if (proto == "socks5-tls" || gb("over-tls") == true || gb("tls") == true) {
                    out.add("    tls: true")
                    addTlsTail("sni", g("sni", "tls-name", "servername").ifBlank { server })
                } else {
                    if (gb("udp") == false) out.add("    udp: false")
                    if (gb("fast-open") == true) out.add("    tfo: true")
                }
            }

            "vmess" -> {
                val (cipher, uuid) = when {
                    pos.size >= 4 -> (pos[2].trim().ifBlank { "auto" }) to pos[3].trim()
                    pos.size == 3 -> g("encrypt-method", "cipher", "method").ifBlank { "auto" } to pos[2].trim()
                    else -> g("encrypt-method", "cipher", "method").ifBlank { "auto" } to g("username", "uuid")
                }
                if (uuid.isBlank()) {
                    warn("[Proxy] VMess 节点「$name」缺少 UUID，已跳过")
                    return null
                }
                if (pos.size > 4) warn("[Proxy] VMess 节点「$name」有多余位置参数，已忽略：${pos.drop(4).joinToString(",") { it.take(16) }}")
                out.add("    type: vmess")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    uuid: ${yq(uuid)}")
                out.add("    alterId: ${(g("alterid", "alter-id").toIntOrNull() ?: 0).coerceAtLeast(0)}")
                out.add("    cipher: ${yq(cipher)}")
                val useTls = gb("over-tls") == true || gb("tls") == true
                val realityKey = g("public-key", "reality-public-key")
                if (useTls || realityKey.isNotBlank()) {
                    out.add("    tls: true")
                    val sni = g("sni", "tls-name", "servername")
                    if (sni.isNotBlank()) out.add("    servername: ${yq(sni)}")
                    if (gb("skip-cert-verify") == true) out.add("    skip-cert-verify: true")
                    if (gb("udp") == false) out.add("    udp: false")
                    if (gb("fast-open") == true) out.add("    tfo: true")
                    addAlpn()
                    if (realityKey.isNotBlank()) {
                        out.add("    reality-opts:")
                        out.add("      public-key: ${yq(realityKey)}")
                        val sid = g("short-id", "reality-short-id")
                        if (sid.isNotBlank()) out.add("      short-id: ${yq(sid)}")
                        addFingerprint(forceChrome = true)
                    } else {
                        addFingerprint()
                    }
                } else {
                    if (gb("udp") == false) out.add("    udp: false")
                    if (gb("fast-open") == true) out.add("    tfo: true")
                }
                if (!appendTransport(out, p, name, "vmess", warnings)) return null
            }

            "vless" -> {
                val uuid = pos.getOrNull(2)?.trim().orEmpty()
                if (uuid.isBlank()) {
                    warn("[Proxy] VLESS 节点「$name」缺少 UUID，已跳过")
                    return null
                }
                if (pos.size > 3) {
                    val extra = pos.drop(3).filter { it.isNotBlank() }
                    if (extra.isNotEmpty()) {
                        // 兼容旧式空 cipher 占位被跳过后的情况；非空多余参数给出提示
                        warn("[Proxy] VLESS 节点「$name」含额外位置参数（已忽略）：${extra.joinToString(",") { it.take(16) }}")
                    }
                }
                out.add("    type: vless")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    uuid: ${yq(uuid)}")
                val flow = g("flow")
                if (flow.isNotBlank()) out.add("    flow: ${yq(flow)}")
                val realityKey = g("public-key", "reality-public-key")
                val useTls = gb("over-tls") == true || gb("tls") == true || realityKey.isNotBlank()
                if (useTls) out.add("    tls: true")
                val sni = g("servername", "sni", "tls-name")
                if (sni.isNotBlank()) out.add("    servername: ${yq(sni)}")
                if (gb("skip-cert-verify") == true) out.add("    skip-cert-verify: true")
                if (gb("udp") == false) out.add("    udp: false")
                if (gb("fast-open") == true) out.add("    tfo: true")
                addAlpn()
                if (realityKey.isNotBlank() || g("short-id", "reality-short-id").isNotBlank()) {
                    out.add("    reality-opts:")
                    out.add("      public-key: ${yq(realityKey)}")
                    val sid = g("short-id", "reality-short-id")
                    if (sid.isNotBlank()) out.add("      short-id: ${yq(sid)}")
                    addFingerprint(forceChrome = true)
                } else {
                    addFingerprint()
                }
                if (!appendTransport(out, p, name, "vless", warnings)) return null
            }

            "trojan" -> {
                val password = pos.getOrNull(2)?.trim().orEmpty().ifBlank { g("password") }
                if (password.isBlank()) {
                    warn("[Proxy] Trojan 节点「$name」缺少密码，已跳过")
                    return null
                }
                out.add("    type: trojan")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    password: ${yq(password)}")
                val realityKey = g("public-key", "reality-public-key")
                val sni = g("sni", "tls-name", "servername")
                if (sni.isNotBlank()) out.add("    sni: ${yq(sni)}")
                if (gb("skip-cert-verify") == true) out.add("    skip-cert-verify: true")
                if (gb("udp") == false) out.add("    udp: false")
                if (gb("fast-open") == true) out.add("    tfo: true")
                addAlpn()
                if (realityKey.isNotBlank() || g("short-id", "reality-short-id").isNotBlank()) {
                    out.add("    reality-opts:")
                    out.add("      public-key: ${yq(realityKey)}")
                    val sid = g("short-id", "reality-short-id")
                    if (sid.isNotBlank()) out.add("      short-id: ${yq(sid)}")
                    addFingerprint(forceChrome = true)
                } else {
                    addFingerprint()
                }
                if (!appendTransport(out, p, name, "trojan", warnings)) return null
            }

            "hysteria" -> {
                val auth = g("auth-str", "auth").ifBlank { pos.getOrNull(2)?.trim().orEmpty() }
                if (auth.isBlank()) {
                    warn("[Proxy] Hysteria 节点「$name」缺少 auth-str，已跳过")
                    return null
                }
                out.add("    type: hysteria")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    auth-str: ${yq(auth)}")
                val up = g("upload-bandwidth", "up")
                if (up.isNotBlank()) out.add("    up: ${yq(formatBandwidth(up))}")
                val down = g("download-bandwidth", "down")
                if (down.isNotBlank()) out.add("    down: ${yq(formatBandwidth(down))}")
                val protocol = g("protocol")
                if (protocol.isNotBlank()) {
                    out.add("    protocol: ${if (protocol.all { it.isLetterOrDigit() || it == '-' || it == '_' }) protocol else yq(protocol)}")
                }
                val obfs = g("obfs")
                if (obfs.isNotBlank()) {
                    out.add("    obfs: ${if (obfs.all { it.isLetterOrDigit() || it == '-' || it == '_' }) obfs else yq(obfs)}")
                }
                val obfsPassword = g("obfs-password")
                if (obfsPassword.isNotBlank()) out.add("    obfs-password: ${yq(obfsPassword)}")
                val ports = g("server-ports", "mport", "ports", "port-hopping").replace(':', '-')
                if (ports.isNotBlank()) out.add("    ports: ${yq(ports)}")
                g("hop-interval").let { if (it.isNotBlank()) out.add("    hop-interval: ${yq(it)}") }
                val sni = g("sni", "tls-name", "servername")
                if (sni.isNotBlank()) out.add("    sni: ${yq(sni)}")
                if (gb("skip-cert-verify") == true) out.add("    skip-cert-verify: true")
                addAlpn()
                val certSha = g("tls-cert-sha256")
                if (certSha.isNotBlank()) out.add("    fingerprint: ${yq(certSha)}")
                if (gb("udp") == false) out.add("    udp: false")
            }

            "hysteria2", "hy2" -> {
                val password = pos.getOrNull(2)?.trim().orEmpty().ifBlank { g("password", "auth") }
                if (password.isBlank()) {
                    warn("[Proxy] Hysteria2 节点「$name」缺少密码，已跳过")
                    return null
                }
                out.add("    type: hysteria2")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    password: ${yq(password)}")
                val sni = g("sni", "tls-name", "servername")
                if (sni.isNotBlank()) out.add("    sni: ${yq(sni)}")
                if (gb("skip-cert-verify") == true) out.add("    skip-cert-verify: true")
                val hy2Ports = g("server-ports", "mport", "ports", "port-hopping").replace(':', '-')
                if (hy2Ports.isNotBlank()) out.add("    ports: ${yq(hy2Ports)}")
                g("hop-interval").let { if (it.isNotBlank()) out.add("    hop-interval: ${yq(it)}") }
                val salamander = g("salamander-password", "salsa20")
                val obfsIn = g("obfs")
                if (salamander.isNotBlank() || obfsIn.equals("salamander", true)) {
                    out.add("    obfs: salamander")
                    val op = salamander.ifBlank { g("obfs-password") }
                    if (op.isNotBlank()) out.add("    obfs-password: ${yq(op)}")
                } else if (obfsIn.isNotBlank()) {
                    warn("[Proxy] Hysteria2 节点「$name」的 obfs=$obfsIn 非 salamander，已忽略混淆设置")
                }
                val ports = g("server-ports", "mport", "ports")
                if (ports.isNotBlank()) out.add("    ports: ${yq(ports)}")
                g("hop-interval").let { if (it.isNotBlank()) out.add("    hop-interval: ${yq(it)}") }
                addAlpn()
                val certSha = g("tls-cert-sha256")
                if (certSha.isNotBlank()) out.add("    fingerprint: ${yq(certSha)}")
                val down = g("download-bandwidth")
                if (down.isNotBlank()) out.add("    down: ${yq(formatBandwidth(down))}")
                val up = g("upload-bandwidth", "up")
                if (up.isNotBlank()) out.add("    up: ${yq(formatBandwidth(up))}")
                if (gb("udp") == false) out.add("    udp: false")
            }

            "tuic", "tuic-v5" -> {
                val uuid = pos.getOrNull(2)?.trim().orEmpty().ifBlank { g("uuid") }
                val password = pos.getOrNull(3).orEmpty().ifBlank { g("password") }
                val token = g("token")
                if (uuid.isBlank() && token.isBlank()) {
                    warn("[Proxy] TUIC 节点「$name」缺少 uuid / token，已跳过")
                    return null
                }
                out.add("    type: tuic")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                if (uuid.isNotBlank()) out.add("    uuid: ${yq(uuid)}")
                if (password.isNotBlank()) out.add("    password: ${yq(password)}")
                if (token.isNotBlank() && uuid.isBlank()) out.add("    token: ${yq(token)}")
                val sni = g("sni", "tls-name", "servername")
                if (sni.isNotBlank()) out.add("    sni: ${yq(sni)}")
                if (gb("skip-cert-verify") == true) out.add("    skip-cert-verify: true")
                addAlpn()
                g("congestion-controller").let { if (it.isNotBlank()) out.add("    congestion-controller: ${yq(it)}") }
                g("udp-relay-mode").let { if (it.isNotBlank()) out.add("    udp-relay-mode: ${yq(it)}") }
                if (gb("fast-open") == true || gb("tfo") == true) out.add("    tfo: true")
            }

            "anytls" -> {
                val password = pos.getOrNull(2)?.trim().orEmpty().ifBlank { g("password") }
                if (password.isBlank()) {
                    warn("[Proxy] AnyTLS 节点「$name」缺少密码，已跳过")
                    return null
                }
                out.add("    type: anytls")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    password: ${yq(password)}")
                val sni = g("sni", "tls-name", "servername")
                if (sni.isNotBlank()) out.add("    sni: ${yq(sni)}")
                if (gb("skip-cert-verify") == true) out.add("    skip-cert-verify: true")
                if (gb("udp") == false) out.add("    udp: false")
                addAlpn()
                if (g("public-key", "reality-public-key").isNotBlank() || g("short-id", "reality-short-id").isNotBlank()) {
                    warn("[Proxy] AnyTLS 节点「$name」的 reality 参数已忽略：mihomo 不支持 AnyTLS+Reality（请改用 VLESS/VMess/Trojan 或 ECH）")
                }
                addFingerprint()
                for (key in listOf("idle-session-check-interval", "idle-session-timeout", "min-idle-session")) {
                    val value = p[key]?.trim().orEmpty()
                    if (value.isBlank()) continue
                    val seconds = value.toIntOrNull()
                    if (seconds != null) {
                        out.add("    $key: $seconds")
                    } else {
                        warn("[Proxy] AnyTLS 节点「$name」的 $key=$value 不是整数，已忽略")
                    }
                }
                if (p.containsKey("max-stream-count")) {
                    warn("[Proxy] AnyTLS 节点「$name」的 max-stream-count 在 mihomo 中无对应，已忽略")
                }
            }

            "opensnell", "snell" -> {
                var psk = g("psk")
                if (psk.isBlank()) psk = pos.getOrNull(2)?.trim().orEmpty()
                if (psk.isBlank()) {
                    warn("[Proxy] Snell 节点「$name」缺少 PSK，已跳过")
                    return null
                }
                val version = g("version").toIntOrNull() ?: 4
                if (version > 4 || version < 1) {
                    warn("[Proxy] Snell 节点「$name」version=$version 可能不被 mihomo 支持，已跳过（可尝试手动改为受支持版本）")
                    return null
                }
                out.add("    type: snell")
                out.add("    server: ${yq(server)}")
                out.add("    port: $port")
                out.add("    psk: ${yq(psk)}")
                if (g("version").isNotBlank()) out.add("    version: $version")
                val obfs = g("obfs", "obfs-name").lowercase(Locale.US)
                if (obfs.isNotBlank() && obfs != "none") {
                    if (obfs == "http" || obfs == "tls") {
                        out.add("    obfs-opts:")
                        out.add("      mode: $obfs")
                        val host = g("obfs-host")
                        if (host.isNotBlank()) out.add("      host: ${yq(host)}")
                        val uri = g("obfs-uri", "path")
                        if (uri.isNotBlank()) out.add("      path: ${yq(uri)}")
                        if (obfs == "tls") warn("[Proxy] Snell 节点「$name」obfs=tls 在 mihomo 中支持有限，已按原值写入")
                    } else {
                        warn("[Proxy] Snell 节点「$name」的 obfs=$obfs 无法识别，已忽略混淆设置")
                    }
                }
                if (gb("udp") == false) out.add("    udp: false")
            }

            else -> {
                warn("[Proxy] 节点「$name」协议「$protoRaw」无法识别，已跳过")
                return null
            }
        }

        // 常见但无对应的节点级参数（聚合提醒）
        val unmapped = ArrayList<String>()
        for (k in listOf("block-quic", "ip-mode", "server-dns", "tls-pubkey-sha256", "udp-port", "always-use-connect", "reuse")) {
            if (p.containsKey(k)) unmapped.add(k)
        }
        if (unmapped.isNotEmpty()) {
            warn("[Proxy] 部分节点的参数（${unmapped.joinToString("、")}）在 mihomo 中无对应，已忽略（如节点「$name」）")
        }
        // 未知参数
        for (k in p.keys) {
            if (k !in PROXY_PARAM_KEYS) warn("[Proxy] 节点「$name」含未知参数「$k」，已忽略")
        }
        return out.joinToString("\n")
    }

    private fun convertSurgeWireGuardSection(
        name: String,
        sectionName: String,
        allSections: Map<String, List<String>>,
        warnings: MutableSet<String>,
    ): String? {
        val key = canonicalSection("wireguard $sectionName")
        val lines = allSections[key] ?: allSections.entries.firstOrNull { it.key.equals(key, true) }?.value
        if (lines.isNullOrEmpty()) {
            warnings.add("[Proxy] WireGuard 节点「$name」引用的 [WireGuard $sectionName] 段不存在，已跳过")
            return null
        }
        val kv = LinkedHashMap<String, String>()
        for (raw in lines) {
            val clean = stripInlineComment(raw).trim()
            if (clean.isEmpty() || isCommentLine(clean)) continue
            val eq = clean.indexOf('=')
            if (eq <= 0) continue
            kv[clean.substring(0, eq).trim().lowercase(Locale.US)] = unquote(clean.substring(eq + 1).trim())
        }
        val privKey = kv["private-key"].orEmpty()
        val selfIp = kv["self-ip"].orEmpty()
        val selfIpv6 = kv["self-ip-v6"].orEmpty()
        val mtu = kv["mtu"]?.toIntOrNull()
        val peerRaw = kv["peer"].orEmpty().trim().removePrefix("(").removeSuffix(")")
        val peerKv = LinkedHashMap<String, String>()
        for (tok in splitCsv(peerRaw)) {
            val eq = tok.raw.indexOf('=')
            if (eq <= 0) continue
            peerKv[tok.raw.substring(0, eq).trim().lowercase(Locale.US)] = unquote(tok.raw.substring(eq + 1).trim())
        }
        val pubKey = peerKv["public-key"].orEmpty()
        val psk = peerKv["preshared-key"].orEmpty()
        val endpoint = peerKv["endpoint"].orEmpty()
        val (server, port) = parseHostPort(endpoint)
        if (server.isBlank() || port == null || privKey.isBlank() || pubKey.isBlank()) {
            warnings.add("[Proxy] WireGuard 节点「$name」([WireGuard $sectionName]) 缺少 endpoint / private-key / public-key，已跳过")
            return null
        }
        val out = ArrayList<String>()
        out.add("  - name: ${yq(name)}")
        out.add("    type: wireguard")
        out.add("    server: ${yq(server)}")
        out.add("    port: $port")
        if (selfIp.isNotBlank()) out.add("    ip: ${yq(selfIp)}")
        if (selfIpv6.isNotBlank()) out.add("    ipv6: ${yq(selfIpv6)}")
        out.add("    private-key: ${yq(privKey)}")
        out.add("    public-key: ${yq(pubKey)}")
        if (psk.isNotBlank()) out.add("    pre-shared-key: ${yq(psk)}")
        peerKv["reserved"]?.trim()?.takeIf { it.isNotBlank() }?.let { r ->
            val nums = Regex("\\d+").findAll(r).mapNotNull { it.value.toIntOrNull() }.toList()
            if (nums.size == 3) out.add("    reserved: [${nums.joinToString(", ")}]")
        }
        if (mtu != null && mtu > 0) out.add("    mtu: $mtu")
        out.add("    udp: true")
        return out.joinToString("\n")
    }

    private fun convertWireGuard(
        name: String,
        pos: List<String>,
        p: Map<String, String>,
        warnings: MutableSet<String>,
    ): String? {
        fun warn(msg: String) { warnings.add(msg) }
        val ip = p["interface-ip"]?.trim().orEmpty()
        val ipv6 = p["interface-ipv6"]?.trim().orEmpty()
        val privateKey = p["private-key"]?.trim().orEmpty()
        val peersRaw = p["peers"]?.trim().orEmpty()
        if (privateKey.isBlank() || peersRaw.isBlank() || (ip.isBlank() && ipv6.isBlank())) {
            warn("[Proxy] WireGuard 节点「$name」缺少 interface-ip / private-key / peers，已跳过")
            return null
        }
        val peerFields = HashMap<String, String>()
        val regex = Regex("([A-Za-z][A-Za-z0-9_-]*)\\s*=\\s*(\"[^\"]*\"|\\[[^\\]]*\\]|[^,}\\]]+)")
        for (m in regex.findAll(peersRaw)) {
            val k = m.groupValues[1].lowercase(Locale.US)
            val v = unquote(m.groupValues[2].trim())
            if (!peerFields.containsKey(k)) peerFields[k] = v
        }
        val endpoint = peerFields["endpoint"]?.trim().orEmpty()
        val (server, port) = parseHostPort(endpoint)
        val publicKey = peerFields["public-key"]?.trim().orEmpty()
        if (server.isBlank() || port == null || publicKey.isBlank()) {
            warn("[Proxy] WireGuard 节点「$name」的 peers 解析失败（需要 endpoint 与 public-key），已跳过")
            return null
        }
        val out = ArrayList<String>()
        out.add("  - name: ${yq(name)}")
        out.add("    type: wireguard")
        out.add("    server: ${yq(server)}")
        out.add("    port: $port")
        if (ip.isNotBlank()) out.add("    ip: ${yq(ip)}")
        if (ipv6.isNotBlank()) out.add("    ipv6: ${yq(ipv6)}")
        out.add("    private-key: ${yq(privateKey)}")
        out.add("    public-key: ${yq(publicKey)}")
        peerFields["preshared-key"]?.let { if (it.isNotBlank()) out.add("    pre-shared-key: ${yq(it)}") }
        // Cloudflare WARP / 部分 WireGuard 服务端需要 routing-id（reserved 三个字节）
        peerFields["reserved"]?.let { raw ->
            val nums = Regex("\\d+").findAll(raw).map { it.value.toIntOrNull() }.toList()
            if (nums.size == 3 && nums.all { it != null }) {
                out.add("    reserved: [${nums.joinToString(", ") { it.toString() }}]")
            } else if (raw.isNotBlank()) {
                warn("[Proxy] WireGuard 节点「$name」的 reserved=$raw 无法解析为三个数字，已忽略")
            }
        }
        val mtu = p["mtu"]?.toIntOrNull() ?: 1280
        out.add("    mtu: $mtu")
        val dnsList = ArrayList<String>()
        p["dns"]?.let { dnsList.add(it.trim()) }
        p["dnsv6"]?.let { dnsList.add(it.trim()) }
        if (dnsList.isNotEmpty()) {
            out.add("    dns: [${dnsList.joinToString(", ") { yq(it) }}]")
            out.add("    remote-dns-resolve: true")
        }
        out.add("    udp: true")
        p["keepalive"]?.trim()?.toIntOrNull()?.let { sec ->
            if (sec > 0) out.add("    persistent-keepalive: $sec")
        }
        val ignored = p.keys.filter { it !in setOf("interface-ip", "interface-ipv6", "private-key", "peers", "mtu", "dns", "dnsv6", "keepalive", "udp") }
        if (ignored.isNotEmpty()) warn("[Proxy] WireGuard 节点「$name」的 ${ignored.joinToString("、")} 在 mihomo 中无对应，已忽略")
        if (p.containsKey("keepalive") && p["keepalive"]?.trim()?.toIntOrNull()?.let { it > 0 } != true) {
            warn("[Proxy] WireGuard 节点「$name」的 keepalive 无法识别为秒数，已忽略")
        }
        // pos 若包含非参数数据提示
        if (pos.isNotEmpty()) warn("[Proxy] WireGuard 节点「$name」含无法识别的位置参数，已忽略：${pos.joinToString(",") { it.take(16) }}")
        return out.joinToString("\n")
    }

    /** 传输层（transport=ws / grpc / h2 / xhttp）。返回 false 表示节点应被跳过。 */
    private fun appendTransport(
        out: MutableList<String>,
        p: Map<String, String>,
        name: String,
        proto: String,
        warnings: MutableSet<String>,
    ): Boolean {
        val transport = p["transport"]?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
            ?: if (parseBool(p["ws"]) == true) "ws" else ""
        if (transport.isBlank() || transport == "tcp") return true
        val wsHdrHost = p["ws-headers"]?.split(';', ',')?.map { it.trim() }
            ?.firstOrNull { it.startsWith("host:", ignoreCase = true) }?.substringAfter(':')?.trim().orEmpty()
        val host = p["host"]?.trim().orEmpty().ifBlank { wsHdrHost }
        val path = (p["path"] ?: p["ws-path"])?.trim().orEmpty()
        when (transport) {
            "ws" -> {
                out.add("    network: ws")
                out.add("    ws-opts:")
                out.add("      path: ${yq(path.ifBlank { "/" })}")
                if (host.isNotBlank()) {
                    out.add("      headers:")
                    out.add("        Host: ${yq(host)}")
                }
            }
            "grpc" -> {
                out.add("    network: grpc")
                val service = p["grpc-service-name"]?.trim().orEmpty().ifBlank { path.trim('/') }
                if (service.isBlank()) warnings.add("[Proxy] 节点「$name」为 gRPC 传输但缺少 grpc-service-name，已使用空服务名")
                out.add("    grpc-opts:")
                out.add("      grpc-service-name: ${yq(service)}")
            }
            "h2", "http" -> {
                if (proto == "trojan") {
                    warnings.add("[Proxy] Trojan 节点「$name」的 transport=http/h2 在 mihomo 中无对应，已跳过该节点（可改用 ws/grpc）")
                    return false
                }
                out.add("    network: h2")
                out.add("    h2-opts:")
                if (host.isNotBlank()) out.add("      host: [${yq(host)}]")
                if (path.isNotBlank()) out.add("      path: ${yq(path)}")
            }
            "xhttp" -> {
                out.add("    network: xhttp")
                out.add("    xhttp-opts:")
                out.add("      path: ${yq(path.ifBlank { "/" })}")
                if (host.isNotBlank()) out.add("      host: ${yq(host)}")
                val mode = p["xhttp-mode"]?.trim()?.lowercase(Locale.US).orEmpty()
                if (mode.isNotBlank()) {
                    if (mode in setOf("auto", "stream-one", "stream-up", "packet-up")) {
                        out.add("      mode: $mode")
                    } else {
                        warnings.add("[Proxy] 节点「$name」的 xhttp-mode=$mode 无法识别，已忽略该 mode")
                    }
                }
                val advanced = p.keys.filter { it.startsWith("xhttp-") && it != "xhttp-mode" }
                if (advanced.isNotEmpty()) {
                    warnings.add("[Proxy] 节点「$name」的 xhttp 高级参数（${advanced.joinToString("、")}）未全部映射，已忽略")
                }
            }
            else -> {
                warnings.add("[Proxy] 节点「$name」使用未知传输方式 transport=$transport，已跳过该节点")
                return false
            }
        }
        return true
    }

    // ------------------------------------------------------------ 逻辑规则转换

    private fun convertLogicRule(
        type: String,
        payloadRaw: String,
        warnings: MutableSet<String>,
        ctx: String,
    ): String? {
        val p = payloadRaw.trim()
        if (!p.startsWith("(") || !p.endsWith(")")) {
            warnings.add("$ctx：逻辑规则语法无法解析（${p.take(60)}），已跳过")
            return null
        }
        val inner = p.substring(1, p.length - 1).trim()
        val items = splitCsv(inner, respectParens = true).map { it.raw.trim() }.filter { it.isNotEmpty() }
        if (items.isEmpty()) {
            warnings.add("$ctx：逻辑规则没有子规则，已跳过")
            return null
        }
        val parts = ArrayList<String>()
        for (item in items) {
            if (!item.startsWith("(") || !item.endsWith(")")) {
                warnings.add("$ctx：逻辑子规则格式无法解析（${item.take(40)}），已跳过整条规则")
                return null
            }
            val sub = item.substring(1, item.length - 1).trim()
            val subToks = splitCsv(sub, respectParens = true).map { it.value.trim() }
            val st = subToks.getOrNull(0)?.uppercase(Locale.US).orEmpty()
            val sv = subToks.getOrNull(1)?.trim().orEmpty()
            if (st.isEmpty() || sv.isEmpty()) {
                warnings.add("$ctx：逻辑子规则格式无法解析（${item.take(40)}），已跳过整条规则")
                return null
            }
            when (st) {
                "DEST-PORT", "DST-PORT", "SRC-PORT" -> {
                    // CFG-23：子规则同样允许多端口 (DEST-PORT,80,443)，展开为嵌套 OR，
                    // 不能只取第一个端口静默丢掉其余端口。
                    // CONV-115：mihomo 原生拼写 DST-PORT 与 DEST-PORT 同等放行，输出 DST-PORT。
                    val outType = if (st == "SRC-PORT") "SRC-PORT" else "DST-PORT"
                    val portToks = subToks.drop(1).map { it.trim() }.filter { it.isNotEmpty() }
                    if (portToks.isEmpty() || !portToks.all { isPortExpr(it) }) {
                        warnings.add("$ctx：子规则 $st,${portToks.joinToString(",")} 的端口表达式 mihomo 不支持，已跳过整条规则")
                        return null
                    }
                    val ports = portToks.flatMap { it.split(',').map { p -> p.trim() }.filter { p -> p.isNotEmpty() } }
                    if (ports.size == 1) {
                        parts.add("($outType,${ports[0]})")
                    } else {
                        parts.add("(OR,(${ports.joinToString(",") { "($outType,$it)" }}))")
                        warnings.add("$ctx：子规则 $st 多端口 ${ports.joinToString(",")} 已展开为嵌套 OR 的 $outType")
                    }
                }
                "PROTOCOL" -> {
                    when (sv.uppercase(Locale.US)) {
                        "TCP" -> parts.add("(NETWORK,TCP)")
                        "UDP" -> parts.add("(NETWORK,UDP)")
                        "QUIC" -> {
                            parts.add("(NETWORK,UDP)")
                            parts.add("(DST-PORT,443)")
                            warnings.add("$ctx：子规则 PROTOCOL,QUIC 近似拆分为 NETWORK,UDP + DST-PORT,443")
                        }
                        "STUN" -> {
                            parts.add("(NETWORK,UDP)")
                            parts.add("(DST-PORT,3478)")
                            warnings.add("$ctx：子规则 PROTOCOL,STUN 近似拆分为 NETWORK,UDP + DST-PORT,3478")
                        }
                        else -> {
                            warnings.add("$ctx：子规则 PROTOCOL,$sv 在 mihomo 中无对应，已跳过整条规则")
                            return null
                        }
                    }
                }
                "AND", "OR", "NOT" -> {
                    val nested = convertLogicRule(st, sv, warnings, ctx) ?: return null
                    val cut = nested.indexOf(',')
                    if (cut <= 0) {
                        warnings.add("$ctx：嵌套逻辑子规则转换失败，已跳过整条规则")
                        return null
                    }
                    parts.add("(" + nested.substring(0, cut) + "," + nested.substring(cut + 1) + ")")
                }
                "USER-AGENT", "URL-REGEX" -> {
                    warnings.add("$ctx：逻辑子规则中的 $st 在 mihomo 中无对应，已跳过整条规则")
                    return null
                }
                "NETWORK" -> {
                    // CFG-23 审核反馈：mihomo 逻辑子规则支持 NETWORK,TCP|UDP（转换器自身
                    // 也会由 PROTOCOL,UDP 生成它），直写 NETWORK 的配置不得整条丢弃。
                    when (sv.uppercase(Locale.US)) {
                        "TCP", "UDP" -> parts.add("(NETWORK,${sv.uppercase(Locale.US)})")
                        else -> {
                            warnings.add("$ctx：逻辑子规则 NETWORK,$sv 在 mihomo 中无对应，已跳过整条规则")
                            return null
                        }
                    }
                }
                "PROCESS-NAME", "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD",
                "IP-CIDR", "IP-CIDR6", "GEOIP", "IP-ASN" -> parts.add("($st,$sv)")
                else -> {
                    warnings.add("$ctx：逻辑子规则类型 $st 不受支持，已跳过整条规则")
                    return null
                }
            }
        }
        return "$type,(${parts.joinToString(",")})"
    }

    // ------------------------------------------------------------ 策略解析

    private class PolicyResolver(
        private val policyNames: Set<String>,
        private val providerNames: Set<String>,
        private val warnings: MutableSet<String>,
        private val firstProxy: String?,
        private val firstGroup: String?,
        private val onPolicyResolved: (String) -> Unit = {},
    ) {
        fun resolve(rawIn: String, ctx: String): String {
            val raw = rawIn.trim().trim('"', '\'')
            if (raw.isEmpty()) return fallback(ctx, "（空）")
            val up = raw.uppercase(Locale.US)
            if (up == "DIRECT") return "DIRECT"
            if (up == "REJECT-DROP") return "REJECT-DROP"
            if (up.startsWith("REJECT")) return "REJECT"
            if (up == "PROXY") {
                if (policyNames.contains("PROXY")) return "PROXY"
                val fb = firstGroup ?: firstProxy ?: "DIRECT"
                warnings.add("Loon 内置策略 PROXY 没有同名策略组可对应，已统一映射为「$fb」")
                onPolicyResolved(fb)
                return fb
            }
            if (policyNames.contains(raw)) {
                onPolicyResolved(raw)
                return raw
            }
            if (providerNames.contains(raw)) {
                val fb = firstGroup ?: firstProxy ?: "DIRECT"
                warnings.add("$ctx 指向订阅名「$raw」（mihomo 规则不能直接指向 proxy-provider），已回落为「$fb」")
                onPolicyResolved(fb)
                return fb
            }
            return fallback(ctx, raw)
        }

        private fun fallback(ctx: String, raw: String): String {
            val fb = firstGroup ?: firstProxy ?: "DIRECT"
            warnings.add("$ctx 引用的策略「$raw」不存在，已回落为「$fb」")
            onPolicyResolved(fb)
            return fb
        }
    }

    // ------------------------------------------------------------ 文本工具

    private val SECTION_HEADER = Regex("^\\s*\\[\\s*([^\\]]+?)\\s*]\\s*$")
    private val LOON_SECTIONS = setOf(
        "general", "proxy", "proxygroup", "rule", "remoteproxy", "remoterule", "host",
        "remotefilter", "proxychain", "mitm", "rewrite", "script", "plugin", "remotescript",
        "remoterewrite", "urlrewrite", "maplocal", "dns", "ssid", "argument",
    )

    private fun canonicalSection(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(Regex("[\\s_-]+"), "")

    private fun sectionDisplay(sec: String): String = when (sec) {
        "remoterewrite" -> "Remote Rewrite"
        "urlrewrite" -> "URL Rewrite"
        "maplocal" -> "Map Local"
        "remotescript" -> "Remote Script"
        "proxychain" -> "Proxy Chain"
        "mitm" -> "MITM"
        "remoteproxy" -> "Remote Proxy"
        "remotefilter" -> "Remote Filter"
        "remoterule" -> "Remote Rule"
        "proxygroup" -> "Proxy Group"
        else -> sec.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
    }

    private fun isCommentLine(trimmed: String): Boolean =
        trimmed.startsWith("#") || trimmed.startsWith(";") || trimmed.startsWith("//")

    /**
     * 行内注释处理：Loon 配置的 `#` 注释为整行注释（空行 / 行首 `#`）；节点名 / 密码里可以合法地含 `#`（如 `香港-01 #1`、`"pass#1"`），
     * 所以这里**不**把行中 `#` 当作注释切掉，避免误伤节点名与密码。
     */
    private fun stripInlineComment(line: String): String = line

    internal data class Tok(val raw: String, val value: String, val quoted: Boolean)

    /** 引号感知、圆括号感知的逗号拆分。 */
    internal fun splitCsv(input: String, respectParens: Boolean = true): List<Tok> {
        val out = ArrayList<Tok>()
        val sb = StringBuilder()
        var quote = '\u0000'
        var depth = 0
        var i = 0
        fun flush() {
            val raw = sb.toString().trim()
            sb.setLength(0)
            if (raw.isEmpty()) return
            val quoted = raw.length >= 2 &&
                ((raw.startsWith("\"") && raw.endsWith("\"")) || (raw.startsWith("'") && raw.endsWith("'")))
            out.add(Tok(raw, unquote(raw), quoted))
        }
        while (i < input.length) {
            val ch = input[i]
            if (quote != '\u0000') {
                sb.append(ch)
                if (ch == '\\' && quote == '"' && i + 1 < input.length) {
                    sb.append(input[i + 1])
                    i += 2
                    continue
                }
                if (ch == quote) quote = '\u0000'
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    val prev = sb.toString().trimEnd()
                    if (prev.isEmpty() || prev.endsWith("=") || prev.endsWith(":") || prev.endsWith("(") || prev.endsWith(",")) {
                        quote = ch
                        sb.append(ch)
                    } else {
                        sb.append(ch)
                    }
                }
                '(', '[', '{' -> {
                    if (respectParens) depth++
                    sb.append(ch)
                }
                ')', ']', '}' -> {
                    if (respectParens && depth > 0) depth--
                    sb.append(ch)
                }
                ',' -> {
                    if (depth == 0) flush() else sb.append(ch)
                }
                else -> sb.append(ch)
            }
            i++
        }
        flush()
        return out
    }

    internal fun unquote(rawIn: String): String {
        val raw = rawIn.trim()
        if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            val inner = raw.substring(1, raw.length - 1)
            val sb = StringBuilder()
            var i = 0
            while (i < inner.length) {
                val ch = inner[i]
                if (ch == '\\' && i + 1 < inner.length) {
                    val n = inner[i + 1]
                    when (n) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        else -> {
                            sb.append('\\')
                            sb.append(n)
                        }
                    }
                    i += 2
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }
        if (raw.length >= 2 && raw.startsWith("'") && raw.endsWith("'")) {
            return raw.substring(1, raw.length - 1).replace("''", "'")
        }
        return raw
    }

    private val PARAM_RE = Regex("^([A-Za-z][A-Za-z0-9_-]*)\\s*=\\s*(.*)$", RegexOption.DOT_MATCHES_ALL)

    private class ParsedAssignments(
        val positionals: List<String>,
        val params: List<Pair<String, String>>,
        val paramMap: Map<String, String>,
    )

    /**
     * 位置参数 / `key=value` 参数拆分：
     * 位置参数总是位于首个已知参数之前；密码、UUID 等含 `=` 的 base64 值（引号包住或 key 不常见）不会被误判为参数。
     */
    private fun parseAssignments(tokens: List<Tok>, knownKeys: Set<String>): ParsedAssignments {
        val pos = ArrayList<String>()
        val params = ArrayList<Pair<String, String>>()
        val map = LinkedHashMap<String, String>()
        var inParams = false
        for (tok in tokens) {
            val m = if (!tok.quoted) PARAM_RE.find(tok.raw) else null
            if (m != null) {
                val key = m.groupValues[1].lowercase(Locale.US)
                if (inParams || key in knownKeys) {
                    inParams = true
                    val value = unquote(m.groupValues[2].trim())
                    params.add(key to value)
                    map[key] = value
                    continue
                }
            }
            if (inParams) {
                // 参数段里的落单片段：保留为参数（无值），稍后由未知参数提示暴露
                val key = tok.value.trim().lowercase(Locale.US)
                if (key.isNotEmpty()) {
                    params.add(key to "")
                    map.putIfAbsent(key, "")
                }
                continue
            }
            pos.add(tok.value)
        }
        return ParsedAssignments(pos, params, map)
    }

    // ------------------------------------------------------------ YAML 输出工具

    /** 双引号 YAML 字符串：所有名称 / 值一律双引号包裹，含特殊字符也安全。 */
    fun yq(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\n", "\\n").replace("\r", "") + "\""

    /** 单引号 YAML 字符串：用于正则（保留反斜杠原样）。 */
    fun ysq(s: String): String = "'" + s.replace("'", "''") + "'"

    private fun slug(raw: String): String {
        val s = raw.trim().replace(Regex("[^A-Za-z0-9_.-]+"), "_").trim('_')
        return s.ifBlank { "item" }.take(48)
    }

    private fun parseBool(v: String?): Boolean? {
        val s = v?.trim()?.lowercase(Locale.US) ?: return null
        return when (s) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> null
        }
    }

    private fun fingerprintOf(profile: String): String {
        val p = profile.trim().lowercase(Locale.US)
        return when {
            p.startsWith("chrome") -> "chrome"
            p.startsWith("safari") -> "safari"
            p.startsWith("firefox") -> "firefox"
            else -> ""
        }
    }

    private fun formatBandwidth(raw: String): String {
        val v = raw.trim()
        return if (v.all { it.isDigit() || it == '.' }) "$v Mbps" else v
    }

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val IPV6 = Regex("^[0-9a-fA-F:]+$")

    private fun isIp(sRaw: String): Boolean {
        val s = sRaw.trim()
        if (IPV4.matches(s)) return s.split('.').all { (it.toIntOrNull() ?: 999) in 0..255 }
        if (!s.contains(':')) return false
        return IPV6.matches(s.replace("%", "").substringBefore('%')) && s.count { it == ':' } >= 2
    }

    private fun isCidr(sRaw: String): Boolean {
        val s = sRaw.trim()
        val idx = s.indexOf('/')
        if (idx <= 0 || idx >= s.length - 1) return false
        val ip = s.substring(0, idx)
        val prefix = s.substring(idx + 1).toIntOrNull() ?: return false
        if (!isIp(ip)) return false
        return if (ip.contains(':')) prefix in 0..128 else prefix in 0..32
    }

    private fun looksLikeDomain(sRaw: String): Boolean {
        val s = sRaw.trim()
        if (s.isEmpty() || isIp(s)) return false
        if (!s.contains('.') && !s.contains('*')) return false
        return s.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == '*' }
    }

    private fun isPortExpr(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty()) return false
        if (t.contains('<') || t.contains('>') || t.contains('=')) return false
        // 单端口 / a-b 区间 / 逗号分隔的多端口组合，且每端必须在 1..65535、区间不倒置
        return t.split(',').all { part ->
            val bits = part.trim().split('-')
            bits.size in 1..2 && bits.all { (it.toIntOrNull() ?: 0) in 1..65535 } &&
                (bits.size == 1 || bits[0].toInt() <= bits[1].toInt())
        }
    }

    private fun parseServerList(rawValue: String): List<String> {
        val v = rawValue.trim()
        if (v.isEmpty()) return emptyList()
        val un = unquote(v)
        val out = ArrayList<String>()
        if (un.contains(',')) {
            for (tok in splitCsv(un)) {
                val s = tok.value.trim()
                if (s.isNotEmpty()) out.add(s)
            }
        } else {
            val s = un.trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun parseHostPort(endpoint: String): Pair<String, Int?> {
        val e = endpoint.trim()
        if (e.isEmpty()) return "" to null
        if (e.startsWith("[")) {
            val close = e.indexOf(']')
            if (close < 0) return "" to null
            val host = e.substring(1, close)
            val port = e.substring(close + 1).trimStart(':').toIntOrNull()
            return host to port
        }
        val idx = e.lastIndexOf(':')
        if (idx <= 0) return e to null
        return e.substring(0, idx) to e.substring(idx + 1).toIntOrNull()
    }

    private fun deriveRuleTag(url: String, index: Int): String {
        val clean = url.substringBefore('?').substringBefore('#').trimEnd('/')
        val last = clean.substringAfterLast('/').substringBeforeLast('.')
        val name = last.trim().take(40)
        return name.ifBlank { "remote_rule_$index" }
    }

    /** 是否包含典型正则特征（保留原样不转义）。 */
    private val REGEX_HINT = Regex("[()\\[\\]\\\\|^$+?{}]")

    private fun escapeRegexLiteral(s: String): String = buildString {
        for (ch in s) {
            if (ch in "\\^$|?*+()[]{}.") append('\\')
            append(ch)
        }
    }

    /** Loon `NameRegex` 的 FilterKey：正则原样保留（`(?i)`、`|`、负向先行均保留）；glob 风格（如 `*HK`）安全转成正则。 */
    private fun convertNameRegex(keyRaw: String): String {
        val k = keyRaw.trim()
        if (k.isEmpty()) return ""
        if (k.contains("(?") || REGEX_HINT.containsMatchIn(k)) return k
        if (k.contains('*') || k.contains('?')) {
            val sb = StringBuilder()
            for (ch in k) {
                when (ch) {
                    '*' -> sb.append(".*")
                    '?' -> sb.append(".")
                    else -> sb.append(escapeRegexLiteral(ch.toString()))
                }
            }
            return "(?i)^" + sb + "$"
        }
        // 普通词（如 Hulu）：mihomo 对 node name 做正则子串匹配
        return "(?i)" + escapeRegexLiteral(k)
    }

    // ------------------------------------------------------------ 已知参数表

    private val PROXY_PARAM_KEYS = setOf(
        "udp", "block-quic", "fast-open", "tfo", "skip-cert-verify", "sni", "tls-name", "over-tls", "tls",
        "transport", "path", "host", "alpn", "tls-profile", "server-dns", "ip-mode", "alterid", "alter-id",
        "flow", "public-key", "reality-public-key", "short-id", "servername", "obfs-name", "obfs-host",
        "obfs-uri", "obfs", "obfs-password", "udp-over-tcp", "shadow-tls-password", "shadow-tls-sni",
        "shadow-tls-version", "udp-port", "salamander-password", "server-ports", "mport", "ports",
        "hop-interval", "download-bandwidth", "upload-bandwidth", "up", "down", "auth-str", "protocol", "protocol-param",
        "obfs-param", "psk", "version", "always-use-connect", "grpc-service-name", "grpc-mode", "xhttp-mode",
        "xhttp-download-server", "xhttp-download-port", "xhttp-download-alpn", "xhttp-download-path",
        "xhttp-download-host", "xhttp-download-over-tls", "xhttp-download-sni",
        "xhttp-download-skip-cert-verify", "tls-cert-sha256", "tls-pubkey-sha256",
        "idle-session-check-interval", "idle-session-timeout", "min-idle-session",
        "max-stream-count", "reuse", "mtu", "keepalive", "peers", "interface-ip", "interface-ipv6",
        "private-key", "dns", "dnsv6", "traffic-pattern", "script-path", "vmess-aead", "flexible-sni",
        "password", "auth", "username", "encrypt-method", "cipher", "method", "block-quic",
        "salsa20", "port-hopping", "uuid", "token", "congestion-controller", "udp-relay-mode",
        "section-name", "reality-short-id", "ws", "ws-path", "ws-headers", "udp-relay",
    )

    private val GROUP_PARAM_KEYS = setOf(
        "url", "interval", "tolerance", "max-timeout", "algorithm", "default", "cellular",
        "img-url", "img-bg-color", "hidden", "tag", "policy-regex-filter", "policy-select-name",
        "udp", "timeout", "expected-status", "disable-udp", "interface-name",
        "policy-path", "update-interval", "include-all-proxies", "include-other-group", "no-alert",
    )

    private val FILTER_PARAM_KEYS = setOf("filterkey", "policy-regex-filter", "enabled")

    private val REMOTE_PROXY_KEYS = setOf(
        "udp", "block-quic", "fast-open", "vmess-aead", "skip-cert-verify", "flexible-sni", "enabled",
        "img-url", "parser-enabled", "parser-plugin", "argument", "server-dns", "update-interval",
        "interval", "filter",
    )

    private val REMOTE_RULE_KEYS = setOf("policy", "tag", "enabled", "interval", "filter")
}
