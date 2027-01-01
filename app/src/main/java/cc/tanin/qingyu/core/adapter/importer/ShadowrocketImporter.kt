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
import cc.tanin.qingyu.core.loon.LoonConfConverter
import cc.tanin.qingyu.core.model.ProxySpec
import java.util.Locale

/**
 * 轻羽 · Shadowrocket `.conf` 导入器（IMP-125，第二批资源解析器）
 *
 * Shadowrocket 配置与 Surge / Loon 同构（[General] / [Proxy] /
 * [Proxy Group] / [Rule] / FINAL），因此不维护第二套 INI 解析：
 * 先把 Shadowrocket 专有写法归一化成 Loon 转换器已支持的形态，
 * 再复用 [LoonImporter]（LoonConfConverter → Mihomo YAML →
 * ClashYamlImporter → IR）的既有解析语义，最后统一去重并输出
 * 标准 IR，可直接经 MihomoAdapter 渲染为有效 Mihomo YAML。
 *
 * 归一化覆盖：vmess / vless 的 `username=<uuid>`、trojan /
 * anytls 的 `password=` 移到位置参数；`ws=true` + `ws-path=` +
 * `ws-headers=Host:…` → `transport=ws` + `path=` + `host=`；
 * `tls-host=` → `tls-name=`；`udp-relay=` → `udp=`；
 * `tfo=` → `fast-open=`；`allow-insecure=` / `insecure=` →
 * `skip-cert-verify=`。其余参数原样透传，未知参数由转换器
 * 逐条写入 LossReport，不静默丢弃。
 *
 * 去重：完全相同的重复节点只保留一份；同名不同配置的节点
 * 自动加 ` 2` / ` 3` 后缀；策略组成员与规则去重。损失条目
 * 只含节点名 / 参数名，绝不写入凭据原文。
 *
 * 纯 Kotlin，零 android.* / Compose 依赖；失败经
 * [ValidationResult] 返回，不抛异常跨越契约边界。
 */
class ShadowrocketImporter(
    private val loonImporter: LoonImporter = LoonImporter(),
) : ConfigImporter {

    override val sourceFormat: String = SourceFormat.SHADOWROCKET_INI.id

    override fun canImport(input: String, hint: String): Boolean {
        if (input.isBlank()) return false
        if (FormatSniffer.sniff(input, hint).format == SourceFormat.SHADOWROCKET_INI) return true
        val h = hint.lowercase(Locale.US)
        return h.contains("shadowrocket") && LoonConfConverter.isLoonConf(input)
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
                    code = if (sniffed.isKnown) "import.unsupported-format" else "shadowrocket.unrecognized",
                    message = if (sniffed.isKnown) {
                        "ShadowrocketImporter 不处理 ${sniffed.format.id} 格式，请改用对应导入器"
                    } else {
                        "未找到 [Proxy] / [Rule] 等 Shadowrocket 段或其专有特征"
                    },
                ),
                sourceFormat = sourceFormat,
            )
        }

        val losses = ArrayList<LossItem>()
        val normalized = normalize(input, losses)
        // 先以非严格模式委托，严格判定统一在本层按合并后的损失做。
        val parsed = loonImporter.importConfig(
            normalized,
            ImportOptions(strict = false, sourceName = options.sourceName),
        )
        val config = parsed.config ?: return ImportResult(
            config = null,
            lossReport = LossReport(losses) + remapLosses(parsed.lossReport),
            validation = parsed.validation,
            sourceFormat = sourceFormat,
        )

        val proxies = dedupeProxies(config.proxies, losses)
        if (proxies.isEmpty() && config.proxyProviders.isEmpty()) {
            return ImportResult(
                config = null,
                lossReport = LossReport(losses) + remapLosses(parsed.lossReport),
                validation = ValidationResult.error(
                    "import.no-proxies",
                    "未导入任何节点，见 LossReport",
                ),
                sourceFormat = sourceFormat,
            )
        }

        val lossReport = LossReport(losses) + remapLosses(parsed.lossReport)
        val issues = parsed.validation.issues.toMutableList()
        if (options.strict && !lossReport.isEmpty) {
            issues += ValidationIssue(
                ValidationSeverity.ERROR, "import.strict-loss",
                "strict 模式：${lossReport.items.size} 条内容无法无损导入，见 LossReport",
            )
        }

        return ImportResult(
            config = config.copy(
                metadata = config.metadata.copy(
                    name = options.sourceName.ifBlank { config.metadata.name },
                    sourceFormat = sourceFormat,
                    extensions = config.metadata.extensions.entries.associate { (key, value) ->
                        key.removePrefix("loon.").let { "shadowrocket.$it" } to value
                    },
                ),
                proxies = proxies,
                proxyGroups = config.proxyGroups.map { group ->
                    group.copy(proxies = group.proxies.distinct(), use = group.use.distinct())
                },
                rules = config.rules.distinct(),
            ),
            lossReport = lossReport,
            validation = ValidationResult(issues),
            sourceFormat = sourceFormat,
        )
    }

    /**
     * 委托层的 loon.* 损失码改名为 shadowrocket.*，文案同步换名。
     * 转换器对同名节点是「重复，已跳过后一条」（去重语义），
     * 统一归为 proxy.duplicate / INFO，与本层去重口径一致。
     */
    private fun remapLosses(report: LossReport): LossReport = LossReport(
        report.items.map { item ->
            val isDuplicate = "节点名" in item.sourceItem && "重复" in item.sourceItem
            LossItem(
                severity = if (isDuplicate) LossSeverity.INFO else item.severity,
                code = if (isDuplicate) {
                    "proxy.duplicate"
                } else {
                    item.code.removePrefix("loon.").let { "shadowrocket.$it" }
                },
                sourceItem = item.sourceItem,
                reason = item.reason
                    .replace("Loon 转换提醒", "Shadowrocket 转换提醒")
                    .replace("Loon 私有段", "Shadowrocket 私有段"),
                fallback = item.fallback,
            )
        },
    )

    private fun dedupeProxies(
        proxies: List<ProxySpec>,
        losses: MutableList<LossItem>,
    ): List<ProxySpec> {
        val seen = HashSet<ProxySpec>()
        val usedNames = HashSet<String>()
        val out = ArrayList<ProxySpec>()
        for (spec in proxies) {
            if (!seen.add(spec)) {
                losses += LossItem(
                    LossSeverity.INFO, "proxy.duplicate",
                    "${spec.name} (${spec.type})", "完全相同的重复节点已去重保留一份",
                )
                continue
            }
            if (usedNames.add(spec.name)) {
                out += spec
                continue
            }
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
            out += rename(spec, candidate)
        }
        return out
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

    // ------------------------------------------------------------ 归一化

    /**
     * 逐行归一化 [Proxy] 段的 Shadowrocket 专有写法；其余段
     * （[General] / [Proxy Group] / [Rule] / FINAL 等）原样透传，
     * 交给 Loon 转换器既有语义处理。
     */
    private fun normalize(input: String, losses: MutableList<LossItem>): String {
        val out = ArrayList<String>()
        var inProxy = false
        for (rawLine in input.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val trimmed = rawLine.trim().trimStart('\uFEFF')
            val section = SECTION_REGEX.find(trimmed)?.groupValues?.get(1)
            if (section != null) {
                inProxy = section.trim().equals("proxy", ignoreCase = true)
                out += rawLine
                continue
            }
            out += if (inProxy) normalizeProxyLine(rawLine, losses) else rawLine
        }
        return out.joinToString("\n")
    }

    private fun normalizeProxyLine(rawLine: String, losses: MutableList<LossItem>): String {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return rawLine
        val eq = line.indexOf('=')
        if (eq <= 0) return rawLine
        val name = line.substring(0, eq).trim()
        val tokens = splitCsv(line.substring(eq + 1)).map { it.trim() }
        if (tokens.size < 3) return rawLine
        val proto = tokens[0].lowercase(Locale.US)
        if (proto !in NORMALIZED_PROTOS) return rawLine

        val positional = ArrayList<String>()
        val params = LinkedHashMap<String, String>()
        val passthrough = ArrayList<String>()
        for (token in tokens.drop(1)) {
            val ix = token.indexOf('=')
            val key = if (ix > 0) token.substring(0, ix).trim().lowercase(Locale.US) else ""
            when {
                key in SR_PARAM_KEYS -> params[key] = unquote(token.substring(ix + 1).trim())
                key.isNotEmpty() -> passthrough += token
                else -> positional += token
            }
        }
        // 无 SR 专有参数时原样返回，避免无谓改写既有 Loon / Surge 行。
        if (params.isEmpty()) return rawLine

        val rebuiltParams = ArrayList<String>()
        rebuiltParams += passthrough

        // vmess / vless 的 username=<uuid>、trojan / anytls 的
        // password= 在 Loon 转换器里是位置参数，缺位时补到 host/port 之后。
        val credential = when (proto) {
            "vmess", "vless" -> params.remove("username")
            "trojan", "anytls" -> params.remove("password")
            else -> null
        }
        if (credential != null && positional.size <= 2) {
            positional += credential
        } else if (credential != null) {
            rebuiltParams += if (proto == "vmess" || proto == "vless") {
                "username=$credential"
            } else {
                "password=$credential"
            }
        }
        params.remove("username")?.let { rebuiltParams += "username=$it" }
        params.remove("password")?.let { rebuiltParams += "password=$it" }

        val ws = parseBool(params.remove("ws"))
        if (ws == true) rebuiltParams += "transport=ws"
        params.remove("ws-path")?.let { rebuiltParams += "path=${quoteIfNeeded(it)}" }
        params.remove("ws-headers")?.let { headers ->
            val host = headers.split(';', ',')
                .map { it.trim() }
                .firstOrNull { it.startsWith("host:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()
            if (!host.isNullOrBlank()) rebuiltParams += "host=${quoteIfNeeded(host)}"
            val others = headers.split(';', ',').map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("host:", ignoreCase = true) }
                .map { it.substringBefore(':').trim() }
                .filter { it.isNotEmpty() }
            if (others.isNotEmpty()) {
                losses += LossItem(
                    LossSeverity.APPROXIMATED, "proxy.unmapped-options",
                    "$name ($proto)",
                    "ws-headers 中的 ${others.joinToString(", ")} 未映射到 IR，已忽略其值",
                )
            }
        }
        params.remove("tls-host")?.let { rebuiltParams += "tls-name=${quoteIfNeeded(it)}" }
        params.remove("peer")?.let { rebuiltParams += "tls-name=${quoteIfNeeded(it)}" }
        params.remove("udp-relay")?.let { rebuiltParams += "udp=$it" }
        params.remove("tfo")?.let { rebuiltParams += "fast-open=$it" }
        params.remove("allow-insecure")?.let { rebuiltParams += "skip-cert-verify=$it" }
        params.remove("insecure")?.let { rebuiltParams += "skip-cert-verify=$it" }
        // 其余 SR 参数原样透传，转换器会逐条报告未知参数。
        for ((key, value) in params) {
            rebuiltParams += "$key=${quoteIfNeeded(value)}"
        }

        return buildString {
            append(name).append(" = ").append(tokens[0])
            for (token in positional) append(", ").append(token)
            for (token in rebuiltParams) append(", ").append(token)
        }
    }

    private fun quoteIfNeeded(value: String): String =
        if (value.any { it == ',' || it == ' ' || it == '#' || it == '"' }) {
            "\"" + value.replace("\"", "\\\"") + "\""
        } else {
            value
        }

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

    private fun parseBool(raw: String?): Boolean? = when (raw?.trim()?.lowercase(Locale.US)) {
        "true", "1", "yes", "on" -> true
        "false", "0", "no", "off" -> false
        else -> null
    }

    private companion object {
        val SECTION_REGEX = Regex("^\\[([^]]+)]\\s*$")
        val NORMALIZED_PROTOS = setOf(
            "ss", "shadowsocks", "ssr", "shadowsocksr", "vmess", "vless",
            "trojan", "anytls", "http", "https", "socks5", "hysteria2", "hy2",
        )
        /** Shadowrocket 专有参数键，归一化时单独处理。 */
        val SR_PARAM_KEYS = setOf(
            "username", "password", "ws", "ws-path", "ws-headers",
            "tls-host", "peer", "udp-relay", "tfo", "allow-insecure", "insecure",
        )
        /** Loon 转换器已认识的参数键，原样透传（与 PROXY_PARAM_KEYS 对齐的子集）。 */
        val KNOWN_PARAM_KEYS = setOf(
            "udp", "block-quic", "fast-open", "skip-cert-verify", "sni", "tls-name",
            "over-tls", "tls", "transport", "path", "host", "alpn", "tls-profile",
            "alterid", "alter-id", "flow", "public-key", "reality-public-key",
            "short-id", "servername", "obfs-name", "obfs-host", "obfs-uri", "obfs",
            "obfs-password", "udp-over-tcp", "encrypt-method", "cipher", "method",
            "auth", "protocol", "protocol-param", "obfs-param", "psk", "version",
            "grpc-service-name", "xhttp-mode", "vmess-aead", "underlying-proxy",
        )
    }
}
