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
import cc.tanin.qingyu.core.loon.UriParser
import cc.tanin.qingyu.core.model.ConfigMetadata
import cc.tanin.qingyu.core.model.ProxyGroupSpec
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig
import cc.tanin.qingyu.core.model.RuleSpec
import cc.tanin.qingyu.core.model.TlsSpec
import cc.tanin.qingyu.core.model.TransportSpec
import java.util.Locale

/**
 * 轻羽 · URI 列表 / Base64 订阅导入器（M1，A-02）
 *
 * 薄封装现有 [UriParser]（解析逻辑不推倒重写），外层把
 * [UriParser.ParsedUriNode] 映射成 IR 的 [ProxySpec]，输出
 * [ImportResult]（QingyuConfig + LossReport）。
 *
 * 纯 URI / Base64 订阅没有策略组与规则，导入时自动补齐默认
 * 「节点选择」（select）+「自动选择」（url-test）策略组与兜底
 * `MATCH,节点选择` 规则，使导出 YAML 可直接通过 mihomo -t。
 * 节点重名自动加 ` 2` / ` 3` 后缀；默认组名与 mihomo 内置策略名
 * 预先占用，节点同名时同样改名，避免 duplicate proxy name。
 *
 * 零静默丢失：不支持的协议、缺失的必填字段、解析失败的行、
 * 未映射的查询参数、重名改名，全部写入 LossReport；损失条目只含
 * 节点名 / 协议 / 行号 / 参数名，绝不写入原始 URI 或凭据值。
 * 纯 Kotlin，零 android.* / Compose 依赖。
 */
class UriImporter : ConfigImporter {

    override val sourceFormat: String = SourceFormat.URI_LIST.id

    override fun canImport(input: String, hint: String): Boolean {
        val sniffed = FormatSniffer.sniff(input, hint)
        return sniffed.format == SourceFormat.URI_LIST ||
            (sniffed.format == SourceFormat.BASE64_SUBSCRIPTION &&
                sniffed.innerFormat == SourceFormat.URI_LIST)
    }

    override fun importConfig(input: String, options: ImportOptions): ImportResult {
        val sniffed = FormatSniffer.sniff(input, options.sourceName)
        val isUriInput = sniffed.format == SourceFormat.URI_LIST ||
            (sniffed.format == SourceFormat.BASE64_SUBSCRIPTION &&
                sniffed.innerFormat == SourceFormat.URI_LIST)
        if (!isUriInput) {
            val message = if (sniffed.isKnown) {
                "UriImporter 不处理 ${sniffed.format.id} 格式，请改用对应导入器"
            } else {
                sniffed.errorMessage
            }
            return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    code = if (sniffed.isKnown) "import.unsupported-format" else sniffed.errorCode,
                    message = message,
                ),
                sourceFormat = sniffed.format.id,
            )
        }

        val text = if (sniffed.format == SourceFormat.BASE64_SUBSCRIPTION) {
            sniffed.decodedText
        } else {
            input
        }

        val proxies = ArrayList<ProxySpec>()
        val losses = ArrayList<LossItem>()
        // 默认策略组名与 mihomo 内置策略名先占位，节点同名时自动改名，
        // 避免 proxies 与 proxy-groups 共用命名空间时 duplicate proxy name。
        val usedNames = HashSet(RESERVED_NAMES)
        collectLines(text, depth = 0, proxies = proxies, losses = losses, usedNames = usedNames)

        if (proxies.isEmpty()) {
            return ImportResult(
                config = null,
                lossReport = LossReport(losses),
                validation = ValidationResult.error(
                    code = "import.no-proxies",
                    message = "未导入任何节点（共 ${losses.size} 条损失记录，见 LossReport）",
                ),
                sourceFormat = sniffed.format.id,
            )
        }

        val lossReport = LossReport(losses)
        val validation = if (options.strict && !lossReport.isEmpty) {
            ValidationResult(
                listOf(
                    ValidationIssue(
                        severity = ValidationSeverity.ERROR,
                        code = "import.strict-loss",
                        message = "strict 模式：${losses.size} 条内容无法无损导入，见 LossReport",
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
                    sourceFormat = sniffed.format.id,
                ),
                proxies = proxies,
                proxyGroups = defaultGroups(proxies),
                rules = listOf(RuleSpec(type = "MATCH", policy = SELECT_GROUP_NAME)),
            ),
            lossReport = lossReport,
            validation = validation,
            sourceFormat = sniffed.format.id,
        )
    }

    /**
     * 逐行收集节点。明文 URI 行与 Base64 块行可混合出现（机场订阅
     * 常见形态）；Base64 块只展开一层，防止嵌套编码无限递归。
     */
    private fun collectLines(
        text: String,
        depth: Int,
        proxies: MutableList<ProxySpec>,
        losses: MutableList<LossItem>,
        usedNames: MutableSet<String>,
    ) {
        text.lineSequence().forEachIndexed { index, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEachIndexed
            val lineNo = index + 1

            if (FormatSniffer.uriSchemeOf(line) == null) {
                val decoded = if (depth == 0) FormatSniffer.decodeBase64Subscription(line) else null
                if (decoded != null &&
                    decoded.lineSequence().any { FormatSniffer.uriSchemeOf(it) != null }
                ) {
                    collectLines(decoded, depth + 1, proxies, losses, usedNames)
                } else {
                    losses += LossItem(
                        severity = LossSeverity.DROPPED,
                        code = "import.unrecognized-line",
                        sourceItem = "line $lineNo",
                        reason = "该行不是节点 URI，也不是可解码的 Base64 订阅块，已跳过",
                    )
                }
                return@forEachIndexed
            }

            val result = UriParser.parseLine(line)
            val node = result.node
            if (!result.ok || node == null) {
                val scheme = FormatSniffer.uriSchemeOf(line) ?: "unknown"
                val unsupported = result.error.contains("暂不支持")
                losses += LossItem(
                    severity = if (unsupported) LossSeverity.UNSUPPORTED else LossSeverity.DROPPED,
                    code = if (unsupported) "proxy.protocol-unsupported" else "proxy.parse-failed",
                    sourceItem = "line $lineNo ($scheme)",
                    reason = result.error.ifBlank { "URI 解析失败" },
                )
                return@forEachIndexed
            }

            val spec = toProxySpec(node, line, lineNo, losses) ?: return@forEachIndexed
            proxies += dedupeName(spec, losses, usedNames)
        }
    }

    /** 把解析节点映射成 IR；必填字段缺失时记损失并返回 null（丢弃该节点）。 */
    private fun toProxySpec(
        node: UriParser.ParsedUriNode,
        rawLine: String,
        lineNo: Int,
        losses: MutableList<LossItem>,
    ): ProxySpec? {
        val (server, port) = UriParser.splitHostPort(node.host)
        // 单个冒号残留在 server 里说明端口是非数字文本（如 host:notaport），
        // UriParser 会回退默认端口；这里明确丢弃而不是写出半残节点。
        val serverLooksValid = server.isNotBlank() &&
            server.none { it.isWhitespace() || it == '/' || it == '?' || it == '@' } &&
            server.count { it == ':' } != 1
        if (!serverLooksValid || port !in 1..65535) {
            losses += missingField(node, lineNo, "server/port")
            return null
        }
        reportUnmappedQueryKeys(node, losses)
        val vmessExtras = if (node.proto.equals("VMess", ignoreCase = true)) {
            extractVmessExtras(rawLine, node, losses)
        } else {
            VmessExtras()
        }

        val tls = TlsSpec(
            enabled = node.tls,
            serverName = node.sni,
            alpn = node.alpn.ifBlank { vmessExtras.alpn }
                .split(',').map { it.trim() }.filter { it.isNotEmpty() },
            skipCertVerify = node.skipCert,
            fingerprint = node.tlsProfile.takeIf { it.isNotBlank() && it != "default" }
                ?: vmessExtras.fingerprint,
            realityPublicKey = node.realityPublicKey,
            realityShortId = node.realityShortId,
            extensions = buildMap {
                if (node.pinSHA256.isNotBlank()) put("pin-sha256", node.pinSHA256)
            },
        )
        val transport = TransportSpec(
            network = node.transport.ifBlank { "tcp" },
            path = node.wsPath,
            host = node.wsHost,
            serviceName = if (node.transport.equals("grpc", ignoreCase = true)) node.wsPath else "",
            extensions = buildMap {
                if (node.xhttpMode.isNotBlank()) put("xhttp-mode", node.xhttpMode)
            },
        )
        val extra = buildMap {
            if (node.mport.isNotBlank()) put("mport", node.mport)
            if (node.hopInterval.isNotBlank()) put("hop-interval", node.hopInterval)
        }

        return when (node.proto.lowercase(Locale.US)) {
            "shadowsocks" -> {
                if (node.cipher.isBlank() || node.password.isBlank()) {
                    losses += missingField(node, lineNo, if (node.cipher.isBlank()) "cipher" else "password")
                    null
                } else {
                    ProxySpec.Shadowsocks(
                        name = node.name, server = server, port = port,
                        cipher = node.cipher, password = node.password, udp = node.udp,
                        plugin = node.plugin, pluginOpts = node.pluginOpts,
                    )
                }
            }
            "vmess" -> {
                if (node.uuid.isBlank()) {
                    losses += missingField(node, lineNo, "uuid")
                    null
                } else {
                    ProxySpec.Vmess(
                        name = node.name, server = server, port = port,
                        uuid = node.uuid, alterId = vmessExtras.alterId,
                        cipher = node.cipher.ifBlank { "auto" },
                        udp = node.udp, tls = tls, transport = transport, extensions = extra,
                    )
                }
            }
            "vless" -> {
                if (node.uuid.isBlank()) {
                    losses += missingField(node, lineNo, "uuid")
                    null
                } else {
                    ProxySpec.Vless(
                        name = node.name, server = server, port = port,
                        uuid = node.uuid, flow = node.flow,
                        udp = node.udp, tls = tls, transport = transport, extensions = extra,
                    )
                }
            }
            "trojan" -> {
                if (node.password.isBlank()) {
                    losses += missingField(node, lineNo, "password")
                    null
                } else {
                    ProxySpec.Trojan(
                        name = node.name, server = server, port = port,
                        password = node.password, udp = node.udp,
                        tls = tls.copy(enabled = true), transport = transport, extensions = extra,
                    )
                }
            }
            "hysteria2" -> {
                if (node.password.isBlank()) {
                    losses += missingField(node, lineNo, "password")
                    null
                } else {
                    val query = UriParser.parseQuery(node.rawQuery)
                    ProxySpec.Hysteria2(
                        name = node.name, server = server, port = port,
                        password = node.password,
                        ports = node.mport,
                        hopIntervalSeconds = node.hopInterval.trim().removeSuffix("s").toIntOrNull() ?: 0,
                        obfs = query["obfs"] ?: if (node.obfsPassword.isNotBlank()) "salamander" else "",
                        obfsPassword = node.obfsPassword,
                        bandwidthUp = node.bandwidthUp.takeIf { it.isNotBlank() }?.let { if (it.all(Char::isDigit)) "$it Mbps" else it }.orEmpty(),
                        bandwidthDown = node.bandwidthDown.takeIf { it.isNotBlank() }?.let { if (it.all(Char::isDigit)) "$it Mbps" else it }.orEmpty(),
                        tls = tls.copy(enabled = true),
                    )
                }
            }
            "tuic" -> {
                if (node.password.isBlank()) {
                    losses += missingField(node, lineNo, "password")
                    null
                } else {
                    if (node.uuid.isBlank()) {
                        losses += LossItem(
                            severity = LossSeverity.APPROXIMATED,
                            code = "proxy.missing-field",
                            sourceItem = "${node.name} (${node.proto})",
                            reason = "TUIC 节点缺少 uuid，已按仅密码形态导入，目标核心可能拒绝",
                        )
                    }
                    ProxySpec.Tuic(
                        name = node.name, server = server, port = port,
                        uuid = node.uuid, password = node.password,
                        congestionControl = node.tuicCongestion,
                        udpRelayMode = node.tuicUdpRelayMode,
                        tls = tls.copy(enabled = true),
                        extensions = buildMap {
                            if (node.tuicReduceRtt) put("reduce-rtt", "true")
                            if (node.tuicDisableSni) put("disable-sni", "true")
                        },
                    )
                }
            }
            "socks5" -> ProxySpec.Socks5(
                name = node.name, server = server, port = port,
                username = node.username, password = node.password,
                udp = node.udp, tls = tls,
            )
            "http" -> ProxySpec.Http(
                name = node.name, server = server, port = port,
                username = node.username, password = node.password, tls = tls,
            )
            "anytls" -> ProxySpec.AnyTls(
                name = node.name, server = server, port = port,
                password = node.password, udp = node.udp,
                tls = tls.copy(enabled = true),
            )
            "wireguard" -> ProxySpec.WireGuard(
                name = node.name, server = server, port = port,
                privateKey = node.wgPrivateKey, publicKey = node.wgPublicKey,
                preSharedKey = node.wgPreSharedKey,
                ip = node.wgIp, ipv6 = node.wgIpv6, mtu = node.wgMtu,
                udp = true,
                reserved = Regex("\\d+").findAll(node.wgReserved).mapNotNull { it.value.toIntOrNull() }.toList(),
            )
            "shadowsocksr" -> ProxySpec.ShadowsocksR(
                name = node.name, server = server, port = port,
                cipher = node.cipher, password = node.password,
                protocol = node.ssrProtocol.ifBlank { "origin" },
                protocolParam = node.ssrProtocolParam,
                obfs = node.ssrObfs.ifBlank { "plain" },
                obfsParam = node.ssrObfsParam,
                udp = node.udp,
            )
            else -> {
                // IR 尚未建模的协议（如 SSR）：用 Unknown 保留原始选项，
                // 并明确记 UNSUPPORTED，渲染段由 CoreAdapter 再判定。
                losses += LossItem(
                    severity = LossSeverity.UNSUPPORTED,
                    code = "proxy.protocol-unsupported",
                    sourceItem = "${node.name} (${node.proto})",
                    reason = node.unsupportedReason.ifBlank {
                        "协议 ${node.proto} 尚未在 IR 中建模，已保留为 Unknown 节点"
                    },
                    fallback = "保留原始选项，待对应适配器支持",
                )
                ProxySpec.Unknown(
                    name = node.name,
                    type = node.proto.lowercase(Locale.US),
                    options = buildMap {
                        put("server", server)
                        put("port", port.toString())
                        if (node.cipher.isNotBlank()) put("cipher", node.cipher)
                        if (node.password.isNotBlank()) put("password", node.password)
                        if (node.uuid.isNotBlank()) put("uuid", node.uuid)
                    },
                    extensions = extra,
                )
            }
        }
    }

    private fun missingField(node: UriParser.ParsedUriNode, lineNo: Int, field: String): LossItem =
        LossItem(
            severity = LossSeverity.DROPPED,
            code = "proxy.missing-field",
            sourceItem = "line $lineNo (${node.proto})",
            reason = "节点缺少必填字段 $field，已丢弃",
        )

    /**
     * 查询参数里未被 UriParser / 本映射消费的键名记 APPROXIMATED
     * （只记键名，不记值）。已映射键集与 UriParser 的读取保持一致。
     */
    private fun reportUnmappedQueryKeys(node: UriParser.ParsedUriNode, losses: MutableList<LossItem>) {
        if (node.rawQuery.isBlank()) return
        val unmapped = UriParser.parseQuery(node.rawQuery).entries
            .map { it.key.lowercase(Locale.US) to it.value.trim().lowercase(Locale.US) }
            .filter { (key, value) ->
                key !in MAPPED_QUERY_KEYS &&
                    // encryption=none / headerType=none 是无操作默认值，不算损失；
                    // 非 none 的值（如 VLESS Encryption）仍按未映射报告。
                    !(key in NONE_VALUED_KEYS && (value.isEmpty() || value == "none"))
            }
            .map { it.first }
            .distinct()
            .sorted()
        if (unmapped.isEmpty()) return
        losses += LossItem(
            severity = LossSeverity.APPROXIMATED,
            code = "proxy.unmapped-options",
            sourceItem = "${node.name} (${node.proto})",
            reason = "查询参数 ${unmapped.joinToString(", ")} 未映射到 IR，已忽略其值",
        )
    }

    /**
     * 默认策略组：「节点选择」select（首选「自动选择」，其后全部节点
     * 与 DIRECT 兜底）+「自动选择」url-test（全部节点，测速参数与
     * DefaultTemplate 的「自动选择」一致）。成员只引用已导入节点名
     * （重名已去重），保证 MihomoAdapter 渲染后引用完整。
     */
    private fun defaultGroups(proxies: List<ProxySpec>): List<ProxyGroupSpec> {
        val nodeNames = proxies.map { it.name }
        return listOf(
            ProxyGroupSpec(
                name = SELECT_GROUP_NAME,
                type = ProxyGroupType.SELECT,
                proxies = listOf(AUTO_GROUP_NAME) + nodeNames + "DIRECT",
            ),
            ProxyGroupSpec(
                name = AUTO_GROUP_NAME,
                type = ProxyGroupType.URL_TEST,
                proxies = nodeNames,
                url = "http://www.gstatic.com/generate_204",
                intervalSeconds = 300,
                tolerance = 50,
            ),
        )
    }

    /** 重名节点确定性改名为 `name 2`、`name 3`… 并记 INFO 损失。 */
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
            severity = LossSeverity.INFO,
            code = "proxy.duplicate-name",
            sourceItem = "${spec.name} (${spec.type})",
            reason = "节点重名，已改名为 $candidate",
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

    /** UriParser 未透传的 vmess JSON 字段（aid / alpn / fp），由导入层补齐。 */
    private data class VmessExtras(
        val alterId: Int = 0,
        val alpn: String = "",
        val fingerprint: String = "",
    )

    private fun extractVmessExtras(
        rawLine: String,
        node: UriParser.ParsedUriNode,
        losses: MutableList<LossItem>,
    ): VmessExtras {
        val body = rawLine.substringAfter("://", "").substringBefore('#')
        val json = UriParser.decodeBase64(body) ?: return VmessExtras()
        fun field(key: String): String =
            Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(json)?.groupValues?.get(1)?.trim() ?: ""
        fun intField(key: String): Int =
            field(key).toIntOrNull()
                ?: Regex("\"$key\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull()
                ?: 0
        val headerType = field("type")
        if (headerType.isNotEmpty() && !headerType.equals("none", ignoreCase = true)) {
            losses += LossItem(
                severity = LossSeverity.APPROXIMATED,
                code = "proxy.unmapped-options",
                sourceItem = "${node.name} (${node.proto})",
                reason = "vmess 伪装类型 type=$headerType 未映射到 IR，已忽略",
            )
        }
        return VmessExtras(
            alterId = intField("aid"),
            alpn = field("alpn"),
            fingerprint = field("fp"),
        )
    }

    private companion object {
        const val SELECT_GROUP_NAME = "节点选择"
        const val AUTO_GROUP_NAME = "自动选择"

        /** 与默认组 / mihomo 内置策略同名的节点必须改名。 */
        val RESERVED_NAMES = setOf(
            SELECT_GROUP_NAME, AUTO_GROUP_NAME,
            "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
        )
        val NONE_VALUED_KEYS = setOf("encryption", "headertype", "header-type")
        val MAPPED_QUERY_KEYS = setOf(
            "sni", "peer", "alpn", "mport", "ports", "hopinterval", "hop-interval",
            "pinsha256", "pin", "tls-cert-sha256", "obfs", "obfs-password",
            "plugin", "plugin_opts", "plugin-opts", "pluginopts",
            "type", "path", "servicename", "grpc-service-name", "host", "flow",
            "pbk", "sid", "security", "fp", "mode", "xhttp-mode",
            "allowinsecure", "allow_insecure", "insecure", "skip-cert-verify", "skipcertverify",
            "congestion_control", "congestion-control", "congestion",
            "udp_relay_mode", "udp-relay-mode", "reduce_rtt", "reduce-rtt",
            "disable_sni", "disable-sni", "remarks",
        )
    }
}
