package cc.tanin.qingyu.core.adapter.transform

import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.model.RuleSpec
import java.util.Locale

/**
 * 轻羽 · 规则归一化器（A-04，M1/M2 转换管线）
 *
 * 把各生态导入到 IR 的规则收敛成一份规范形态，纯函数、零
 * android.* / Compose 依赖：
 * - 类型别名统一：`DEST-PORT -> DST-PORT`、`MATCH -> FINAL`
 *   （IR 规范型为 FINAL，渲染 mihomo 时再写回 MATCH）、
 *   下划线与大小写差异（`domain_suffix` -> `DOMAIN-SUFFIX`）；
 * - payload 规范化：域名类小写去尾点、端口类校验并展开 Loon
 *   多端口（`DEST-PORT,80,443` 在 IR 里 payload 为 "80,443"，
 *   拆成两条 DST-PORT）、NETWORK / GEOIP 大写；
 * - 去重保持首次出现顺序（规则顺序即优先级，绝不字母排序），
 *   唯一例外是 FINAL 兜底恒置于末尾且只保留第一条；
 * - 异常规则（空类型 / 空策略 / 缺 payload / 端口越界等）丢弃
 *   并记入 [LossReport]；未知类型保留原样但记 UNSUPPORTED，
 *   交给各核心适配器按能力决定，不在管线层静默吞掉新类型；
 * - 所有别名改名、payload 规范化、去重、丢弃都记入 LossReport，
 *   零静默丢失。对规范形态再次归一化是恒等变换（幂等），
 *   且不产生新的损失条目（未知类型的 UNSUPPORTED 提示除外，
 *   它描述的是仍存在的事实）。
 */
object RuleNormalizer {

    data class Result(
        val rules: List<RuleSpec>,
        val lossReport: LossReport = LossReport.EMPTY,
    )

    /** IR 规范规则类型集合；不在其中的类型视为未知（保留 + 报告）。 */
    private val KNOWN_TYPES = setOf(
        "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD",
        "DOMAIN-REGEX", "IP-CIDR", "IP-CIDR6", "IP-SUFFIX", "GEOIP",
        "IP-ASN", "SRC-IP-CIDR", "SRC-PORT", "DST-PORT", "PROCESS-NAME",
        "PROCESS-PATH", "NETWORK", "IN-TYPE", "IN-USER", "IN-NAME",
        "RULE-SET", "AND", "OR", "NOT", "SUB-RULE", "USER-AGENT",
        "URL-REGEX", "FINAL",
    )

    private val TYPE_ALIASES = mapOf(
        "DEST-PORT" to "DST-PORT",
        "MATCH" to "FINAL",
        "IP6-CIDR" to "IP-CIDR6",
        "GEO-IP" to "GEOIP",
    )

    private val PORT_TYPES = setOf("DST-PORT", "SRC-PORT")
    private val LOGIC_TYPES = setOf("AND", "OR", "NOT")

    /** 类型别名归一：trim、大写、下划线转连字符，再查别名表。 */
    fun normalizeType(rawType: String): String {
        val folded = rawType.trim().uppercase(Locale.US).replace('_', '-')
        return TYPE_ALIASES[folded] ?: folded
    }

    fun isKnownType(rawType: String): Boolean = normalizeType(rawType) in KNOWN_TYPES

    fun normalize(rules: List<RuleSpec>): Result {
        val losses = mutableListOf<LossItem>()
        val normalized = mutableListOf<RuleSpec>()

        for (rule in rules) {
            normalized += normalizeOne(rule, losses)
        }

        // 去重：保留首次出现，顺序即优先级，不做任何重排。
        val seen = HashSet<RuleSpec>()
        val deduped = mutableListOf<RuleSpec>()
        for (rule in normalized) {
            if (seen.add(rule)) {
                deduped += rule
            } else {
                losses += LossItem(
                    severity = LossSeverity.INFO,
                    code = "rule.duplicate",
                    sourceItem = describe(rule),
                    reason = "与先前规则完全相同，已去重（保留首次出现）",
                )
            }
        }

        // FINAL 兜底：只保留第一条并恒置末尾，其余 FINAL 不可达。
        val finals = deduped.filter { it.type == "FINAL" }
        val body = deduped.filter { it.type != "FINAL" }
        if (finals.isEmpty()) return Result(body, LossReport(losses))
        for (extra in finals.drop(1)) {
            losses += LossItem(
                severity = LossSeverity.DROPPED,
                code = "rule.final.duplicate",
                sourceItem = describe(extra),
                reason = "已有 FINAL 兜底规则，多余的 FINAL 已丢弃",
            )
        }
        if (deduped.indexOf(finals.first()) != deduped.lastIndex) {
            losses += LossItem(
                severity = LossSeverity.INFO,
                code = "rule.final.moved",
                sourceItem = describe(finals.first()),
                reason = "FINAL 兜底规则不在末尾，已移到规则列表末尾",
            )
        }
        return Result(body + finals.first(), LossReport(losses))
    }

    /** 单条规则归一化；多端口展开为多条，异常规则返回空列表。 */
    private fun normalizeOne(rule: RuleSpec, losses: MutableList<LossItem>): List<RuleSpec> {
        val type = normalizeType(rule.type)
        if (type.isEmpty()) {
            losses += dropped(rule, "rule.type.blank", "规则类型为空，已丢弃")
            return emptyList()
        }
        if (type != rule.type.trim()) {
            losses += LossItem(
                severity = LossSeverity.INFO,
                code = "rule.type.alias",
                sourceItem = describe(rule),
                reason = "规则类型 ${rule.type.trim()} 已归一为 $type",
            )
        }
        if (type !in KNOWN_TYPES) {
            losses += LossItem(
                severity = LossSeverity.UNSUPPORTED,
                code = "rule.type.unknown",
                sourceItem = describe(rule),
                reason = "未知规则类型 $type，管线层保留原样，由目标核心适配器决定是否支持",
            )
        }

        var payload = rule.payload.trim()
        var policy = rule.policy.trim()

        if (type == "FINAL") {
            // MATCH,DIRECT 一类写法被导入器拆成 payload=DIRECT、policy 为空时，
            // 第二段其实是策略；两段都有且不同时 payload 无意义，丢弃并报告。
            if (policy.isEmpty() && payload.isNotEmpty()) {
                policy = payload
                payload = ""
                losses += LossItem(
                    severity = LossSeverity.INFO,
                    code = "rule.final.policy-from-payload",
                    sourceItem = describe(rule),
                    reason = "FINAL 的第二段已识别为策略 $policy",
                )
            } else if (payload.isNotEmpty()) {
                losses += LossItem(
                    severity = LossSeverity.INFO,
                    code = "rule.final.payload-dropped",
                    sourceItem = describe(rule),
                    reason = "FINAL 不带匹配内容，payload「$payload」已丢弃",
                )
                payload = ""
            }
        }

        if (policy.isEmpty()) {
            losses += dropped(rule, "rule.policy.blank", "规则缺少策略（policy），已丢弃")
            return emptyList()
        }
        if (type != "FINAL" && payload.isEmpty()) {
            losses += dropped(rule, "rule.payload.blank", "规则缺少匹配内容（payload），已丢弃")
            return emptyList()
        }

        val options = normalizeOptions(rule, type, losses)

        // 端口类：校验并展开多端口，非法端口逐个丢弃并报告。
        if (type in PORT_TYPES) {
            val out = mutableListOf<RuleSpec>()
            for (piece in payload.split(',', ';')) {
                val port = normalizePort(piece.trim())
                if (port == null) {
                    losses += LossItem(
                        severity = LossSeverity.DROPPED,
                        code = "rule.port.invalid",
                        sourceItem = describe(rule),
                        reason = "端口「${piece.trim()}」不是合法的端口 / 端口范围，已丢弃该条",
                    )
                } else {
                    out += rule.copy(type = type, payload = port, policy = policy, options = options)
                }
            }
            return out
        }

        val canonicalPayload = normalizePayload(type, payload)
        if (canonicalPayload == null) {
            losses += dropped(rule, "rule.payload.invalid", "payload「$payload」不符合 $type 的形态，已丢弃")
            return emptyList()
        }
        if (canonicalPayload != rule.payload) {
            losses += LossItem(
                severity = LossSeverity.INFO,
                code = "rule.payload.normalized",
                sourceItem = describe(rule),
                reason = "payload 已规范化为「$canonicalPayload」",
            )
        }
        return listOf(
            rule.copy(type = type, payload = canonicalPayload, policy = policy, options = options),
        )
    }

    private fun normalizeOptions(
        rule: RuleSpec,
        type: String,
        losses: MutableList<LossItem>,
    ): List<String> {
        val out = mutableListOf<String>()
        for (raw in rule.options) {
            val option = raw.trim()
            if (option.isEmpty()) continue
            val canonical =
                if (option.equals("no-resolve", ignoreCase = true)) "no-resolve" else option
            if (canonical !in out) out += canonical
        }
        if (type == "FINAL" && out.isNotEmpty()) {
            losses += LossItem(
                severity = LossSeverity.INFO,
                code = "rule.final.options-dropped",
                sourceItem = describe(rule),
                reason = "FINAL 不支持选项 ${out.joinToString(",")}，已丢弃",
            )
            return emptyList()
        }
        return out
    }

    /** 返回规范 payload；形态非法时返回 null（调用方丢弃并报告）。 */
    private fun normalizePayload(type: String, payload: String): String? = when (type) {
        "DOMAIN", "DOMAIN-SUFFIX" ->
            payload.lowercase(Locale.US).trim('.').ifEmpty { null }
        "DOMAIN-KEYWORD" -> payload.lowercase(Locale.US)
        "NETWORK" -> payload.uppercase(Locale.US).takeIf { it == "TCP" || it == "UDP" }
        "GEOIP" -> payload.uppercase(Locale.US)
        "IP-ASN" -> payload.takeIf { it.all(Char::isDigit) }
        "IP-CIDR", "IP-CIDR6", "SRC-IP-CIDR" -> normalizeCidr(type, payload)
        in LOGIC_TYPES -> normalizeLogicPayload(payload)
        else -> payload
    }

    private fun normalizeCidr(type: String, payload: String): String? {
        val slash = payload.lastIndexOf('/')
        if (slash <= 0) return null
        val address = payload.substring(0, slash).trim()
        val prefix = payload.substring(slash + 1).trim().toIntOrNull() ?: return null
        val maxPrefix = if (type == "IP-CIDR6" || ':' in address) 128 else 32
        if (address.isEmpty() || prefix !in 0..maxPrefix) return null
        return "$address/$prefix"
    }

    /** 逻辑规则子表达式里的类型别名同样归一，如 (DEST-PORT,443)。 */
    private fun normalizeLogicPayload(payload: String): String =
        payload.replace(Regex("(?i)(?<![A-Za-z0-9_-])DEST-PORT(?![A-Za-z0-9_-])"), "DST-PORT")

    /**
     * 端口规范化：单端口、范围 `8000-9000`、比较式 `>=443` 等
     * （Loon 形态）都接受并去掉前导零；越界 / 形态非法返回 null。
     */
    private fun normalizePort(raw: String): String? {
        if (raw.isEmpty()) return null
        val comparison = Regex("^(>=|<=|>|<)(\\d+)$").matchEntire(raw)
        if (comparison != null) {
            val value = comparison.groupValues[2].toIntOrNull() ?: return null
            return if (value in 1..65535) "${comparison.groupValues[1]}$value" else null
        }
        val range = Regex("^(\\d+)\\s*-\\s*(\\d+)$").matchEntire(raw)
        if (range != null) {
            val from = range.groupValues[1].toIntOrNull() ?: return null
            val to = range.groupValues[2].toIntOrNull() ?: return null
            return if (from in 1..65535 && to in from..65535) "$from-$to" else null
        }
        val single = raw.toIntOrNull() ?: return null
        return if (single in 1..65535) single.toString() else null
    }

    private fun dropped(rule: RuleSpec, code: String, reason: String): LossItem = LossItem(
        severity = LossSeverity.DROPPED,
        code = code,
        sourceItem = describe(rule),
        reason = reason,
    )

    private fun describe(rule: RuleSpec): String = buildString {
        append(rule.type.trim().ifEmpty { "?" })
        if (rule.payload.isNotBlank()) append(',').append(rule.payload.trim())
        if (rule.policy.isNotBlank()) append(',').append(rule.policy.trim())
    }
}
