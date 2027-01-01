package cc.tanin.qingyu.core.adapter.importer

import cc.tanin.qingyu.core.adapter.ConfigImporter
import cc.tanin.qingyu.core.adapter.FormatSniffer
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.ImportResult
import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.SourceFormat
import cc.tanin.qingyu.core.adapter.ValidationIssue
import cc.tanin.qingyu.core.adapter.ValidationResult
import cc.tanin.qingyu.core.adapter.ValidationSeverity
import cc.tanin.qingyu.core.model.ConfigMetadata
import cc.tanin.qingyu.core.model.DnsSpec
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyProviderSpec
import cc.tanin.qingyu.core.model.RuleSetBehavior
import cc.tanin.qingyu.core.model.RuleSetSpec
import cc.tanin.qingyu.core.model.RuleSetType
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSpec
import cc.tanin.qingyu.core.model.TlsSpec
import cc.tanin.qingyu.core.model.TransportSpec
import java.util.Locale

/**
 * 轻羽 · Quantumult X `.conf` 导入器（IMP-125，第二批资源解析器）
 *
 * 解析 [server_local] 的 shadowsocks / vmess / trojan / vless / http
 * （含 https / socks5）节点行与 [filter_local] 的基础分流规则
 * （host / host-suffix / host-keyword / host-wildcard / ip-cidr /
 * ip6-cidr / geoip / final），[policy] 的 static / available /
 * round-robin 策略组映射为 select / url-test / load-balance；
 * 无 [policy] 时自动补齐「节点选择」+「自动选择」默认组与
 * MATCH 兜底（与 UriImporter 口径一致），保证渲染出的 Mihomo
 * YAML 引用完整。
 *
 * 零静默丢失：[rewrite_local] / [task_local] / [mitm] 等私有段、
 * [server_remote] / [filter_remote] 远程段、user-agent 等不支持的
 * 规则类型、未映射的节点参数，集中过滤并写入 LossReport 提醒，
 * 不报错、不中断其余节点导入。损失条目只含段名 / 节点名 / 参数名，
 * 绝不写入密码、uuid 或远程订阅地址原文。
 *
 * 节点重名自动加 ` 2` / ` 3` 后缀；完全相同的重复节点去重保留
 * 一份。纯 Kotlin，零 android.* / Compose 依赖；失败经
 * [ValidationResult] 返回，不抛异常跨越契约边界。
 */
class QuantumultXImporter : ConfigImporter {

    override val sourceFormat: String = SourceFormat.QUANTUMULT_X.id

    override fun canImport(input: String, hint: String): Boolean {
        if (input.isBlank()) return false
        if (FormatSniffer.sniff(input, hint).format == SourceFormat.QUANTUMULT_X) return true
        val h = hint.lowercase(Locale.US)
        return (h.contains("quantumult") || h.contains("qx")) &&
            (input.contains("[server_local]", ignoreCase = true) ||
                input.lineSequence().any { isServerLine(it.trim()) })
    }

    override fun importConfig(input: String, options: ImportOptions): ImportResult {
        if (input.isBlank()) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error("config.empty", "输入为空，无法导入"),
                sourceFormat = sourceFormat,
            )
        }
        if (!canImport(input, options.sourceName)) {
            val sniffed = FormatSniffer.sniff(input, options.sourceName)
            return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    code = if (sniffed.isKnown) "import.unsupported-format" else "quantumult-x.unrecognized",
                    message = if (sniffed.isKnown) {
                        "QuantumultXImporter 不处理 ${sniffed.format.id} 格式，请改用对应导入器"
                    } else {
                        "未找到 [server_local] / [filter_local] 等 Quantumult X 段或节点行"
                    },
                ),
                sourceFormat = sourceFormat,
            )
        }

        val losses = ArrayList<LossItem>()
        val sections = splitSections(input)
        val proxies = ArrayList<ProxySpec>()
        val usedNames = HashSet(RESERVED_NAMES)
        val seenSpecs = HashSet<ProxySpec>()

        // 裸节点行（无段头）与 [server_local] 一并收集。
        val serverLines = sections["serverlocal"].orEmpty() + sections[""].orEmpty()
            .filter { isServerLine(it.trim()) }
        serverLines.forEachIndexed { index, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return@forEachIndexed
            val spec = parseServerLine(line, index + 1, losses) ?: return@forEachIndexed
            if (!seenSpecs.add(spec)) {
                losses += LossItem(
                    LossSeverity.INFO, "proxy.duplicate",
                    "${spec.name} (${spec.type})", "完全相同的重复节点已去重保留一份",
                )
                return@forEachIndexed
            }
            proxies += dedupeName(spec, losses, usedNames)
        }

        val proxyProviders = parseServerRemote(sections["serverremote"].orEmpty(), losses)
        val (ruleSets, remoteRules) = parseFilterRemote(sections["filterremote"].orEmpty(), losses)
        if (proxies.isEmpty() && proxyProviders.isEmpty()) {
            return ImportResult(
                config = null,
                lossReport = LossReport(losses),
                validation = ValidationResult.error(
                    "import.no-proxies",
                    "未导入任何节点（共 ${losses.size} 条损失记录，见 LossReport）",
                ),
                sourceFormat = sourceFormat,
            )
        }

        val groups = parsePolicies(sections["policy"].orEmpty(), proxies, proxyProviders, losses, usedNames)
        val rules = (parseFilters(sections["filterlocal"].orEmpty(), losses) + remoteRules).distinct()
        val dns = parseGeneralAndDns(sections["general"].orEmpty(), sections["dns"].orEmpty(), losses)
        reportUnsupportedSections(sections, losses)

        val finalGroups = ensureGroups(groups, proxies, rules, losses)
        val finalRules = ensureFinalRule(rules, finalGroups)

        val lossReport = LossReport(losses)
        val validation = if (options.strict && !lossReport.isEmpty) {
            ValidationResult(
                listOf(
                    ValidationIssue(
                        ValidationSeverity.ERROR, "import.strict-loss",
                        "strict 模式：${losses.size} 条内容无法无损导入，见 LossReport",
                    ),
                ),
            )
        } else {
            ValidationResult.OK
        }

        return ImportResult(
            config = QingyuConfig(
                metadata = ConfigMetadata(
                    name = options.sourceName,
                    sourceFormat = sourceFormat,
                    extensions = mapOf(
                        "quantumult-x.proxies" to proxies.size.toString(),
                        "quantumult-x.rules" to finalRules.size.toString(),
                    ),
                ),
                dns = dns,
                proxies = proxies,
                proxyGroups = finalGroups,
                proxyProviders = proxyProviders,
                rules = finalRules,
                ruleSets = ruleSets,
            ),
            lossReport = lossReport,
            validation = validation,
            sourceFormat = sourceFormat,
        )
    }

    // ------------------------------------------------------------ 节点行

    private fun isServerLine(line: String): Boolean {
        if (line.startsWith("#") || line.startsWith(";")) return false
        val ix = line.indexOf('=')
        if (ix <= 0) return false
        val key = line.substring(0, ix).trim().lowercase(Locale.US)
        return key in SERVER_PROTOS && line.substring(ix + 1).contains(",")
    }

    private fun parseServerLine(line: String, lineNo: Int, losses: MutableList<LossItem>): ProxySpec? {
        val eq = line.indexOf('=')
        val proto = line.substring(0, eq).trim().lowercase(Locale.US)
        val tokens = splitCsv(line.substring(eq + 1))
        val hostPort = tokens.firstOrNull()?.trim().orEmpty()
        val (server, port) = splitHostPort(hostPort)
        val params = LinkedHashMap<String, String>()
        for (token in tokens.drop(1)) {
            val t = token.trim()
            val ix = t.indexOf('=')
            if (ix <= 0) continue
            params[t.substring(0, ix).trim().lowercase(Locale.US)] =
                unquote(t.substring(ix + 1).trim())
        }
        val name = params["tag"]?.takeIf { it.isNotBlank() }
            ?: if (server.isNotBlank()) "$proto-$server" else "$proto-$lineNo"

        if (server.isBlank() || port !in 1..65535) {
            losses += missingField(proto, lineNo, "server/port")
            return null
        }
        reportUnmappedParams(name, proto, params, losses)

        val udp = parseBool(params["udp-relay"]) ?: parseBool(params["udp"]) ?: true
        val tls = tlsSpec(params)
        val transport = transportSpec(params)
        val tfo = parseBool(params["fast-open"]) == true || parseBool(params["tfo"]) == true

        return when (proto) {
            "shadowsocks" -> {
                val cipher = params["method"].orEmpty()
                val password = params["password"].orEmpty()
                if (cipher.isBlank() || password.isBlank()) {
                    losses += missingField(proto, lineNo, if (cipher.isBlank()) "method" else "password")
                    null
                } else {
                    val obfs = params["obfs"]?.lowercase(Locale.US).orEmpty()
                    val (plugin, pluginOpts) = when (obfs) {
                        "http", "tls" -> "obfs" to buildString {
                            append("mode=").append(obfs)
                            params["obfs-host"]?.takeIf { it.isNotBlank() }
                                ?.let { append(";host=").append(it) }
                        }
                        "ws", "wss" -> "v2ray-plugin" to buildString {
                            append("mode=websocket")
                            if (obfs == "wss") append(";tls=true")
                            params["obfs-host"]?.takeIf { it.isNotBlank() }
                                ?.let { append(";host=").append(it) }
                            params["obfs-uri"]?.takeIf { it.isNotBlank() }
                                ?.let { append(";path=").append(it) }
                            if (parseBool(params["tls-verification"]) == false) {
                                append(";skip-cert-verify=true")
                            }
                        }
                        "" -> "" to ""
                        else -> {
                            losses += LossItem(
                                LossSeverity.APPROXIMATED, "proxy.unmapped-options",
                                "$name ($proto)", "obfs=$obfs 无 mihomo 对应插件模式，已忽略混淆设置",
                            )
                            "" to ""
                        }
                    }
                    ProxySpec.Shadowsocks(
                        name = name, server = server, port = port,
                        cipher = cipher, password = password, udp = udp,
                        plugin = plugin, pluginOpts = pluginOpts, tfo = tfo,
                    )
                }
            }
            "vmess" -> {
                val uuid = params["password"].orEmpty()
                if (uuid.isBlank()) {
                    losses += missingField(proto, lineNo, "password(uuid)")
                    null
                } else {
                    val rawCipher = params["method"]?.trim()?.lowercase(Locale.US).orEmpty()
                    val normCipher = when (rawCipher) {
                        "", "auto" -> "auto"
                        "chacha20-ietf-poly1305", "chacha20-poly1305" -> "chacha20-poly1305"
                        "aes-128-gcm", "none", "zero" -> rawCipher
                        else -> "auto"
                    }
                    val aead = parseBool(params["aead"])
                    val alterId = params["alterid"]?.toIntOrNull()?.coerceAtLeast(0)
                        ?: if (aead == false) 64 else 0
                    ProxySpec.Vmess(
                        name = name, server = server, port = port, uuid = uuid,
                        alterId = alterId, cipher = normCipher,
                        udp = udp, tls = tls, transport = transport, tfo = tfo,
                    )
                }
            }
            "vless" -> {
                val uuid = params["password"].orEmpty()
                if (uuid.isBlank()) {
                    losses += missingField(proto, lineNo, "password(uuid)")
                    null
                } else {
                    ProxySpec.Vless(
                        name = name, server = server, port = port, uuid = uuid,
                        flow = params["flow"].orEmpty(),
                        udp = udp,
                        tls = tls.copy(
                            realityPublicKey = params["reality-base64-pubkey"]
                                ?: params["reality-public-key"] ?: tls.realityPublicKey,
                            realityShortId = params["reality-hex-shortid"]
                                ?: params["reality-short-id"] ?: tls.realityShortId,
                        ),
                        transport = transport, tfo = tfo,
                    )
                }
            }
            "trojan" -> {
                val password = params["password"].orEmpty()
                if (password.isBlank()) {
                    losses += missingField(proto, lineNo, "password")
                    null
                } else {
                    ProxySpec.Trojan(
                        name = name, server = server, port = port, password = password,
                        udp = udp, tls = tls.copy(enabled = true), transport = transport, tfo = tfo,
                    )
                }
            }
            "hysteria2", "hy2" -> {
                val password = params["password"].orEmpty()
                if (password.isBlank()) {
                    losses += missingField(proto, lineNo, "password")
                    null
                } else {
                    ProxySpec.Hysteria2(
                        name = name, server = server, port = port, password = password,
                        ports = (params["mport"] ?: params["ports"] ?: "").replace(':', '-'),
                        obfs = params["obfs"].orEmpty(),
                        obfsPassword = params["obfs-password"] ?: params["salamander-password"] ?: "",
                        bandwidthUp = params["up"] ?: params["upload-bandwidth"] ?: "",
                        bandwidthDown = params["down"] ?: params["download-bandwidth"] ?: "",
                        tls = tls.copy(enabled = true), tfo = tfo,
                    )
                }
            }
            "http", "https" -> ProxySpec.Http(
                name = name, server = server, port = port,
                username = params["username"].orEmpty(),
                password = params["password"].orEmpty(),
                tls = tls.copy(enabled = tls.enabled || proto == "https"), tfo = tfo,
            )
            "socks5" -> ProxySpec.Socks5(
                name = name, server = server, port = port,
                username = params["username"].orEmpty(),
                password = params["password"].orEmpty(),
                udp = udp, tls = tls, tfo = tfo,
            )
            else -> {
                losses += LossItem(
                    LossSeverity.UNSUPPORTED, "proxy.protocol-unsupported",
                    "line $lineNo ($proto)", "协议 $proto 尚未在 Quantumult X 导入器中建模，已跳过",
                )
                null
            }
        }
    }

    private fun tlsSpec(params: Map<String, String>): TlsSpec {
        val obfs = params["obfs"]?.lowercase(Locale.US).orEmpty()
        val enabled = parseBool(params["over-tls"]) == true ||
            obfs == "wss" || obfs == "over-tls" ||
            params.containsKey("reality-base64-pubkey") ||
            params.containsKey("reality-public-key")
        return TlsSpec(
            enabled = enabled,
            serverName = params["tls-host"] ?: params["sni"] ?: params["peer"] ?: "",
            alpn = params["alpn"].orEmpty().split(',')
                .map { it.trim() }.filter { it.isNotEmpty() },
            // QX tls-verification=false 表示不校验书，与 skip-cert-verify 同义。
            skipCertVerify = parseBool(params["tls-verification"]) == false ||
                parseBool(params["skip-cert-verify"]) == true ||
                parseBool(params["allow-insecure"]) == true,
        )
    }

    private fun transportSpec(params: Map<String, String>): TransportSpec {
        val obfs = params["obfs"]?.lowercase(Locale.US).orEmpty()
        val network = when (obfs) {
            "ws", "wss" -> "ws"
            "http" -> "http"
            else -> params["transport"]?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: "tcp"
        }
        return TransportSpec(
            network = network,
            path = params["obfs-uri"] ?: params["path"] ?: "",
            host = params["obfs-host"] ?: params["host"] ?: "",
            serviceName = if (network == "grpc") {
                params["grpc-service-name"] ?: params["service-name"] ?: ""
            } else {
                ""
            },
        )
    }

    private fun reportUnmappedParams(
        name: String,
        proto: String,
        params: Map<String, String>,
        losses: MutableList<LossItem>,
    ) {
        val unmapped = params.keys.filter { it !in MAPPED_PARAMS }.sorted()
        if (unmapped.isEmpty()) return
        losses += LossItem(
            LossSeverity.APPROXIMATED, "proxy.unmapped-options",
            "$name ($proto)",
            "参数 ${unmapped.joinToString(", ")} 未映射到 IR，已忽略其值",
        )
    }

    private fun missingField(proto: String, lineNo: Int, field: String): LossItem = LossItem(
        LossSeverity.DROPPED, "proxy.missing-field",
        "line $lineNo ($proto)", "节点缺少必填字段 $field，已丢弃",
    )

    // ------------------------------------------------------------ 策略组 / 规则

    /** [policy]：static=名,成员… / available=名,成员…,check-interval=… / round-robin / ssid。 */
    private fun parsePolicies(
        lines: List<String>,
        proxies: List<ProxySpec>,
        providers: List<ProxyProviderSpec>,
        losses: MutableList<LossItem>,
        usedNames: MutableSet<String>,
    ): List<ProxyGroupSpec> {
        val groups = ArrayList<ProxyGroupSpec>()
        val nodeNames = proxies.map { it.name }.toSet()
        val providerNames = providers.map { it.name }
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val kind = line.substring(0, eq).trim().lowercase(Locale.US)
            val tokens = splitCsv(line.substring(eq + 1)).map { unquote(it.trim()) }
            val groupName = tokens.firstOrNull()?.takeIf { it.isNotBlank() } ?: continue
            val members = ArrayList<String>()
            val params = LinkedHashMap<String, String>()
            for (token in tokens.drop(1)) {
                val ix = token.indexOf('=')
                val key = if (ix > 0) token.substring(0, ix).trim().lowercase(Locale.US) else ""
                when {
                    key in POLICY_PARAM_KEYS -> params[key] = unquote(token.substring(ix + 1).trim())
                    kind == "ssid" && ix > 0 -> {
                        val rhs = unquote(token.substring(ix + 1).trim())
                        if (rhs.isNotBlank()) members += normalizePolicy(rhs)
                    }
                    ix > 0 -> Unit // ignore unknown policy key=value options instead of creating fake members
                    token.isNotBlank() -> members += normalizePolicy(token)
                }
            }
            val type = when (kind) {
                "static" -> ProxyGroupType.SELECT
                "available", "url-latency-benchmark" -> ProxyGroupType.URL_TEST
                "round-robin" -> ProxyGroupType.LOAD_BALANCE
                "ssid" -> {
                    losses += LossItem(
                        LossSeverity.APPROXIMATED, "proxy-group.type",
                        groupName, "ssid 策略组无 mihomo 对应，已近似为 select",
                    )
                    ProxyGroupType.SELECT
                }
                else -> {
                    losses += LossItem(
                        LossSeverity.UNSUPPORTED, "proxy-group.type",
                        groupName, "策略组类型 $kind 不支持，已跳过该组",
                    )
                    continue
                }
            }
            if (groupName in nodeNames || !usedNames.add(groupName)) {
                losses += LossItem(
                    LossSeverity.DROPPED, "proxy-group.duplicate-name",
                    groupName, "策略组与节点或已有策略组重名，已跳过该组",
                )
                continue
            }
            // server-tag-regex 与 resource-tag-regex 语义拆分（CONV-169）：
            // 前者只在导入期过滤本地节点 tag 并把命中名写入 proxies——mihomo
            // 对显式 proxies 会忽略组 filter，不能把 server-tag-regex 写成
            // filter 等运行时过滤；后者只匹配 proxyProviders 写入 use，
            // 不与前者共用同一个 filter 去过滤 provider。
            val serverTagRegex = params["server-tag-regex"].orEmpty()
            val resourceRegex = params["resource-tag-regex"].orEmpty()
            val matchedUses = if (resourceRegex.isNotBlank()) {
                val re = runCatching { Regex(resourceRegex, RegexOption.IGNORE_CASE) }.getOrNull()
                if (re != null) providerNames.filter { re.containsMatchIn(it) } else emptyList()
            } else {
                emptyList()
            }
            val serverTagPattern = if (serverTagRegex.isNotBlank()) {
                runCatching { Regex(serverTagRegex, RegexOption.IGNORE_CASE) }.getOrNull().also { re ->
                    if (re == null) {
                        losses += LossItem(
                            LossSeverity.APPROXIMATED, "proxy-group.server-tag-regex",
                            groupName,
                            "server-tag-regex $serverTagRegex 不是合法正则，已忽略该过滤",
                        )
                    }
                }
            } else {
                null
            }
            val needsTestUrl = type == ProxyGroupType.URL_TEST || type == ProxyGroupType.LOAD_BALANCE || type == ProxyGroupType.FALLBACK
            val resolvedMembers = members.distinct().ifEmpty {
                when {
                    // 无显式成员且 server-tag-regex 有效：导入期过滤本地节点，
                    // 命中名直接写入 proxies（US 等未命中节点不入组）。
                    serverTagPattern != null ->
                        proxies.map { it.name }.filter { serverTagPattern.containsMatchIn(it) }
                    matchedUses.isNotEmpty() -> emptyList()
                    else -> proxies.map { it.name }
                }
            }
            groups += ProxyGroupSpec(
                name = groupName,
                type = type,
                proxies = resolvedMembers,
                use = matchedUses,
                // server/resource-tag-regex 已在导入期拆分处理，不写组 filter。
                filter = "",
                url = params["check-url"] ?: params["test-url"] ?: params["url"]
                    ?: if (needsTestUrl) DEFAULT_TEST_URL else "",
                intervalSeconds = params["check-interval"]?.toIntOrNull()
                    ?: params["interval"]?.toIntOrNull()
                    ?: if (needsTestUrl) 300 else 0,
                tolerance = params["tolerance"]?.toIntOrNull() ?: 0,
                icon = params["img-url"].orEmpty(),
                strategy = if (type == ProxyGroupType.LOAD_BALANCE) "round-robin" else "",
            )
        }
        return groups
    }

    private fun parseFilters(lines: List<String>, losses: MutableList<LossItem>): List<RuleSpec> {
        val rules = ArrayList<RuleSpec>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val tokens = splitCsv(line).map { unquote(it.trim()) }
            val kind = tokens.firstOrNull()?.lowercase(Locale.US).orEmpty()
            if (kind == "final") {
                val policy = tokens.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "proxy"
                rules += RuleSpec(type = "MATCH", policy = normalizePolicy(policy))
                continue
            }
            val type = FILTER_TYPES[kind]
            if (type == null) {
                // user-agent / script-* 等 QX 私有分流：集中提醒，不报错。
                losses += LossItem(
                    LossSeverity.DROPPED, "rule.type-unsupported",
                    "filter_local ($kind)",
                    "分流类型 $kind 无 mihomo 对应，已过滤该规则",
                )
                continue
            }
            val payload = tokens.getOrNull(1)?.takeIf { it.isNotBlank() }
            val policy = tokens.getOrNull(2)?.takeIf { it.isNotBlank() }
            if (payload == null || policy == null) {
                losses += LossItem(
                    LossSeverity.DROPPED, "rule.malformed",
                    "filter_local ($kind)", "分流规则缺少匹配值或策略，已过滤该规则",
                )
                continue
            }
            val options = tokens.drop(3)
                .filter { it.equals("no-resolve", ignoreCase = true) }
                .map { "no-resolve" }
            rules += RuleSpec(
                type = type,
                payload = if (type == "GEOIP") payload.uppercase(Locale.US) else payload,
                policy = normalizePolicy(policy),
                options = options,
            )
        }
        return rules.distinct()
    }

    /** QX 内置策略名归一：direct / reject 大写；proxy 待组确定后解析。 */
    private fun normalizePolicy(raw: String): String {
        val low = raw.trim().lowercase(Locale.US)
        return when {
            low == "direct" -> "DIRECT"
            low == "reject-drop" -> "REJECT-DROP"
            low == "reject" || low.startsWith("reject-") -> "REJECT"
            else -> raw.trim()
        }
    }

    /**
     * 保证规则引用的策略都存在：无 [policy] 时补默认组；规则引用
     * 未定义的策略名时补一个 select 占位组（全部节点 + DIRECT）
     * 并记 APPROXIMATED，避免渲染出悬空引用。
     */
    private fun ensureGroups(
        groups: List<ProxyGroupSpec>,
        proxies: List<ProxySpec>,
        rules: List<RuleSpec>,
        losses: MutableList<LossItem>,
    ): List<ProxyGroupSpec> {
        val result = groups.toMutableList()
        val nodeNames = proxies.map { it.name }
        if (result.isEmpty()) {
            result += ProxyGroupSpec(
                name = SELECT_GROUP_NAME, type = ProxyGroupType.SELECT,
                proxies = listOf(AUTO_GROUP_NAME) + nodeNames + "DIRECT",
            )
            result += ProxyGroupSpec(
                name = AUTO_GROUP_NAME, type = ProxyGroupType.URL_TEST,
                proxies = nodeNames, url = DEFAULT_TEST_URL,
                intervalSeconds = 300, tolerance = 50,
            )
        }
        val known = HashSet(RESERVED_NAMES)
        known += nodeNames
        known += result.map { it.name }
        // QX 的 proxy 内置策略指向首个策略组（通常即用户的主策略组）。
        val proxyTarget = result.firstOrNull { it.name.equals("proxy", ignoreCase = true) }?.name
            ?: result.first().name
        val referenced = (rules.map { it.policy } +
            result.flatMap { it.proxies }).distinct()
        for (policy in referenced) {
            if (policy.equals("proxy", ignoreCase = true)) continue
            if (policy in known) continue
            result += ProxyGroupSpec(
                name = policy, type = ProxyGroupType.SELECT,
                proxies = nodeNames + "DIRECT",
            )
            known += policy
            losses += LossItem(
                LossSeverity.APPROXIMATED, "qx.policy-placeholder",
                policy, "规则或策略组引用的策略未在 [policy] 定义，已补 select 占位组（全部节点 + DIRECT）",
            )
        }
        // 把 proxy 引用改写到实际组名，保证引用完整；自引用直接剔除。
        return result.map { group ->
            group.copy(
                proxies = group.proxies.map {
                    if (it.equals("proxy", ignoreCase = true)) proxyTarget else it
                }.filter { it != group.name }.distinct()
                    .ifEmpty { if (group.use.isNotEmpty() || group.includeAll) emptyList() else nodeNames + "DIRECT" },
            )
        }
    }

    private fun ensureFinalRule(
        rules: List<RuleSpec>,
        groups: List<ProxyGroupSpec>,
    ): List<RuleSpec> {
        val proxyTarget = groups.firstOrNull { it.name.equals("proxy", ignoreCase = true) }?.name
            ?: groups.firstOrNull()?.name ?: SELECT_GROUP_NAME
        val resolved = rules.map { rule ->
            if (rule.policy.equals("proxy", ignoreCase = true)) {
                rule.copy(policy = proxyTarget)
            } else {
                rule
            }
        }
        return if (resolved.any { it.type == "MATCH" }) {
            resolved
        } else {
            resolved + RuleSpec(type = "MATCH", policy = proxyTarget)
        }
    }

    // ------------------------------------------------------------ general / 不支持段

    private fun parseServerRemote(
        lines: List<String>,
        losses: MutableList<LossItem>,
    ): List<ProxyProviderSpec> {
        val providers = ArrayList<ProxyProviderSpec>()
        val seen = HashSet<String>()
        for ((idx, rawLine) in lines.withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val tokens = splitCsv(line).map { unquote(it.trim()) }
            val url = tokens.firstOrNull()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) } ?: continue
            val params = LinkedHashMap<String, String>()
            for (tok in tokens.drop(1)) {
                val ix = tok.indexOf('=')
                if (ix > 0) params[tok.substring(0, ix).trim().lowercase(Locale.US)] = unquote(tok.substring(ix + 1).trim())
            }
            if (parseBool(params["enabled"]) == false) continue
            val baseTag = params["tag"]?.takeIf { it.isNotBlank() } ?: "qx_sub_${idx + 1}"
            var tag = baseTag
            var seq = 2
            while (!seen.add(tag)) tag = "${baseTag}_${seq++}"
            val interval = params["update-interval"]?.toIntOrNull()?.coerceAtLeast(60) ?: 86400
            val safePath = tag.replace(Regex("[^A-Za-z0-9._-]"), "_")
            providers += ProxyProviderSpec(
                name = tag,
                type = "http",
                url = url,
                path = "./providers/${safePath}_${idx + 1}.yaml",
                intervalSeconds = interval,
                healthCheckUrl = DEFAULT_TEST_URL,
                healthCheckIntervalSeconds = 600,
            )
        }
        return providers
    }

    private fun parseFilterRemote(
        lines: List<String>,
        losses: MutableList<LossItem>,
    ): Pair<List<RuleSetSpec>, List<RuleSpec>> {
        val ruleSets = ArrayList<RuleSetSpec>()
        val rules = ArrayList<RuleSpec>()
        val seen = HashSet<String>()
        for ((idx, rawLine) in lines.withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val tokens = splitCsv(line).map { unquote(it.trim()) }
            val url = tokens.firstOrNull()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) } ?: continue
            val params = LinkedHashMap<String, String>()
            for (tok in tokens.drop(1)) {
                val ix = tok.indexOf('=')
                if (ix > 0) params[tok.substring(0, ix).trim().lowercase(Locale.US)] = unquote(tok.substring(ix + 1).trim())
            }
            if (parseBool(params["enabled"]) == false) continue
            val baseTag = params["tag"]?.takeIf { it.isNotBlank() } ?: "qx_rule_${idx + 1}"
            var tag = baseTag
            var seq = 2
            while (!seen.add(tag)) tag = "${baseTag}_${seq++}"
            val interval = params["update-interval"]?.toIntOrNull()?.coerceAtLeast(60) ?: 86400
            val policy = normalizePolicy(params["force-policy"]?.takeIf { it.isNotBlank() } ?: "proxy")
            val safePath = tag.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ruleSets += RuleSetSpec(
                name = tag,
                type = RuleSetType.HTTP,
                behavior = RuleSetBehavior.CLASSICAL,
                url = url,
                path = "./ruleset/${safePath}_${idx + 1}.yaml",
                intervalSeconds = interval,
                format = "text",
            )
            rules += RuleSpec(type = "RULE-SET", payload = tag, policy = policy)
        }
        return ruleSets to rules
    }

    private fun parseGeneralAndDns(
        generalLines: List<String>,
        dnsLines: List<String>,
        losses: MutableList<LossItem>,
    ): DnsSpec {
        val baseDns = parseGeneral(generalLines, losses)
        val nameservers = LinkedHashSet<String>(baseDns.nameserver)
        val hosts = LinkedHashMap<String, String>(baseDns.hosts)
        for (rawLine in dnsLines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.equals("no-system", ignoreCase = true) || line.equals("no-ipv6", ignoreCase = true)) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase(Locale.US)
            val value = unquote(line.substring(eq + 1).trim())
            when (key) {
                "server", "doh-server", "dot-server", "doq-server" -> {
                    val clean = value.substringBefore(',').trim()
                    if (clean.isNotBlank() && !clean.equals("system", ignoreCase = true)) nameservers += clean
                }
                "host" -> {
                    val sep = if (value.contains('=')) '=' else ':'
                    val i = value.indexOf(sep)
                    if (i > 0) {
                        val dom = value.substring(0, i).trim()
                        val ip = value.substring(i + 1).trim()
                        if (dom.isNotBlank() && ip.isNotBlank()) hosts[dom] = ip
                    }
                }
            }
        }
        return if (nameservers.isEmpty() && hosts.isEmpty()) {
            DnsSpec()
        } else {
            DnsSpec(enabled = true, nameserver = nameservers.toList(), hosts = hosts)
        }
    }

    private fun parseGeneral(lines: List<String>, losses: MutableList<LossItem>): DnsSpec {
        val nameservers = LinkedHashSet<String>()
        val ignoredKeys = LinkedHashSet<String>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase(Locale.US)
            val value = unquote(line.substring(eq + 1).trim())
            when (key) {
                "dns-server", "doh-server", "doq-server", "dot-server" ->
                    splitCsv(value).map { it.trim() }.filter { it.isNotEmpty() }
                        .forEach { nameservers += it }
                else -> ignoredKeys += key
            }
        }
        if (ignoredKeys.isNotEmpty()) {
            losses += LossItem(
                LossSeverity.APPROXIMATED, "qx.general-ignored",
                "[general]",
                "参数 ${ignoredKeys.sorted().joinToString(", ")} 未映射到 IR，已忽略其值",
            )
        }
        return if (nameservers.isEmpty()) {
            DnsSpec()
        } else {
            DnsSpec(enabled = true, nameserver = nameservers.toList())
        }
    }

    private fun reportUnsupportedSections(
        sections: Map<String, List<String>>,
        losses: MutableList<LossItem>,
    ) {
        for ((section, lines) in sections) {
            if (section in HANDLED_SECTIONS) continue
            val count = lines.count {
                val t = it.trim()
                t.isNotEmpty() && !t.startsWith("#") && !t.startsWith(";")
            }
            if (count == 0) continue
            val (severity, code) = when (section) {
                "rewritelocal", "rewriteremote", "tasklocal", "mitm", "script" ->
                    LossSeverity.UNSUPPORTED to "qx.private-section"
                "serverremote", "filterremote" ->
                    LossSeverity.UNSUPPORTED to "qx.remote-section"
                else -> LossSeverity.DROPPED to "qx.unsupported-section"
            }
            losses += LossItem(
                severity, code, "[$section]",
                "该段共 $count 行无 IR 对应，已集中过滤（不含原文）",
            )
        }
    }

    // ------------------------------------------------------------ 工具

    private fun splitSections(input: String): Map<String, List<String>> {
        val sections = LinkedHashMap<String, MutableList<String>>()
        var current = ""
        sections[current] = ArrayList()
        for (rawLine in input.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val trimmed = rawLine.trim().trimStart('\uFEFF')
            val m = SECTION_REGEX.find(trimmed)
            if (m != null) {
                current = m.groupValues[1].trim().lowercase(Locale.US)
                    .replace(Regex("[\\s_-]+"), "")
                sections.getOrPut(current) { ArrayList() }
            } else {
                sections.getOrPut(current) { ArrayList() } += rawLine
            }
        }
        return sections
    }

    /** 圆括号 / 引号敏感的 CSV 拆分：密码与 URL 里的逗号不误拆。 */
    private fun splitCsv(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var inQuote = false
        var depth = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' && (i == 0 || text[i - 1] != '\\') -> {
                    inQuote = !inQuote
                    sb.append(c)
                }
                !inQuote && (c == '(' || c == '[' || c == '{') -> { depth++; sb.append(c) }
                !inQuote && (c == ')' || c == ']' || c == '}') -> {
                    if (depth > 0) depth--
                    sb.append(c)
                }
                c == ',' && !inQuote && depth == 0 -> {
                    out += sb.toString()
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    private fun unquote(value: String): String {
        val t = value.trim()
        return if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            t.substring(1, t.length - 1).replace("\\\"", "\"")
        } else {
            t
        }
    }

    private fun splitHostPort(hostPort: String): Pair<String, Int> {
        val t = hostPort.trim()
        if (t.startsWith("[")) {
            val close = t.indexOf(']')
            if (close > 0 && close + 1 < t.length && t[close + 1] == ':') {
                return t.substring(1, close) to (t.substring(close + 2).toIntOrNull() ?: 0)
            }
            return t.trim('[', ']') to 0
        }
        val ix = t.lastIndexOf(':')
        if (ix <= 0) return t to 0
        return t.substring(0, ix).trim() to (t.substring(ix + 1).trim().toIntOrNull() ?: 0)
    }

    private fun parseBool(raw: String?): Boolean? = when (raw?.trim()?.lowercase(Locale.US)) {
        "true", "1", "yes", "on" -> true
        "false", "0", "no", "off" -> false
        else -> null
    }

    private fun dedupeName(
        spec: ProxySpec,
        losses: MutableList<LossItem>,
        usedNames: MutableSet<String>,
    ): ProxySpec {
        if (usedNames.add(spec.name)) return spec
        var suffix = 2
        var candidate = "${spec.name} $suffix"
        while (!usedNames.add(candidate)) {
            suffix++
            candidate = "${spec.name} $suffix"
        }
        losses += LossItem(
            LossSeverity.INFO, "proxy.duplicate-name",
            "${spec.name} (${spec.type})", "节点重名，已改名为 $candidate",
        )
        return rename(spec, candidate)
    }

    private fun rename(spec: ProxySpec, name: String): ProxySpec = when (spec) {
        is ProxySpec.Shadowsocks -> spec.copy(name = name)
        is ProxySpec.Vmess -> spec.copy(name = name)
        is ProxySpec.Vless -> spec.copy(name = name)
        is ProxySpec.Trojan -> spec.copy(name = name)
        is ProxySpec.Hysteria2 -> spec.copy(name = name)
        is ProxySpec.Tuic -> spec.copy(name = name)
        is ProxySpec.Socks5 -> spec.copy(name = name)
        is ProxySpec.Http -> spec.copy(name = name)
        is ProxySpec.WireGuard -> spec.copy(name = name)
        is ProxySpec.AnyTls -> spec.copy(name = name)
        is ProxySpec.ShadowsocksR -> spec.copy(name = name)
        is ProxySpec.Hysteria -> spec.copy(name = name)
        is ProxySpec.Snell -> spec.copy(name = name)
        is ProxySpec.BuiltIn -> spec.copy(name = name)
        is ProxySpec.Unknown -> spec.copy(name = name)
    }

    private companion object {
        const val SELECT_GROUP_NAME = "节点选择"
        const val AUTO_GROUP_NAME = "自动选择"
        const val DEFAULT_TEST_URL = "http://www.gstatic.com/generate_204"
        val SECTION_REGEX = Regex("^\\[([^]]+)]\\s*$")
        val SERVER_PROTOS = setOf(
            "shadowsocks", "vmess", "trojan", "vless", "hysteria2", "hy2", "http", "https", "socks5",
        )
        val FILTER_TYPES = mapOf(
            "host" to "DOMAIN",
            "host-suffix" to "DOMAIN-SUFFIX",
            "host-keyword" to "DOMAIN-KEYWORD",
            "host-wildcard" to "DOMAIN-WILDCARD",
            "ip-cidr" to "IP-CIDR",
            "ip6-cidr" to "IP-CIDR6",
            "geoip" to "GEOIP",
            "ip-asn" to "IP-ASN",
            "domain" to "DOMAIN",
            "domain-suffix" to "DOMAIN-SUFFIX",
            "domain-keyword" to "DOMAIN-KEYWORD",
            "domain-wildcard" to "DOMAIN-WILDCARD",
        )
        val HANDLED_SECTIONS = setOf("", "general", "dns", "serverlocal", "serverremote", "filterlocal", "filterremote", "policy")
        val POLICY_PARAM_KEYS = setOf(
            "img-url", "check-interval", "interval", "tolerance", "check-url", "test-url", "url",
            "alive-check", "resource-tag", "resource-tag-regex", "server-tag-regex", "policy-path",
            "update-interval", "enabled",
        )
        val RESERVED_NAMES = setOf(
            SELECT_GROUP_NAME, AUTO_GROUP_NAME,
            "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
        )
        val MAPPED_PARAMS = setOf(
            "tag", "method", "password", "username", "obfs", "obfs-host", "obfs-uri",
            "udp-relay", "udp", "fast-open", "over-tls", "tls-host", "tls-verification",
            "skip-cert-verify", "allow-insecure", "sni", "peer", "alpn", "alterid",
            "flow", "transport", "path", "host", "grpc-service-name", "service-name",
            "reality-base64-pubkey", "reality-public-key",
            "reality-hex-shortid", "reality-short-id",
            "aead", "tfo", "mport", "ports", "obfs-password", "salamander-password",
            "up", "down", "upload-bandwidth", "download-bandwidth",
        )
    }
}
