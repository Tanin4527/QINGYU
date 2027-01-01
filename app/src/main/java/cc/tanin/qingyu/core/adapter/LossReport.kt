package cc.tanin.qingyu.core.adapter

/**
 * 轻羽 · 转换损失报告（M0 契约冻结，A-01）
 *
 * 导入 / 渲染只要不能无损表达某条内容，就必须在这里留一条记录，
 * 而不是静默丢弃。所有文本字段在构造时统一脱敏（见 [LossRedactor]），
 * 因此 LossReport 可以安全地展示给用户、写入日志或附在 PR / 工单里。
 */

enum class LossSeverity {
    /** 仅提示：语义不变，如字段改名、默认值补齐。 */
    INFO,

    /** 近似表达：能用但语义打折，如不支持的细粒度参数被合并。 */
    APPROXIMATED,

    /** 已丢弃：该条内容在目标中不存在，但其余配置可用。 */
    DROPPED,

    /** 目标核心根本不支持此类内容，通常需要用户改配置或换核心。 */
    UNSUPPORTED,
}

/**
 * 单条损失记录。主构造器私有，统一经伴生 `invoke` 构造，
 * 保证 [sourceItem] / [reason] / [fallback] 必经脱敏与截断。
 */
@ConsistentCopyVisibility
data class LossItem private constructor(
    val severity: LossSeverity,
    /** 稳定的机器可读分类码，如 "proxy.protocol" / "rule.type"。 */
    val code: String,
    /** 脱敏后的来源条目摘要（如节点名 + 协议），不含凭据。 */
    val sourceItem: String,
    val reason: String,
    /** 采用的替代做法；无替代时为空。 */
    val fallback: String,
) {
    companion object {
        operator fun invoke(
            severity: LossSeverity,
            code: String,
            sourceItem: String,
            reason: String,
            fallback: String = "",
        ): LossItem = LossItem(
            severity = severity,
            code = code.trim(),
            sourceItem = LossRedactor.redact(sourceItem),
            reason = LossRedactor.redact(reason),
            fallback = LossRedactor.redact(fallback),
        )
    }
}

/** 不可变的损失条目集合，支持 `plus` 合并（导入与渲染两段可叠加）。 */
data class LossReport(
    val items: List<LossItem> = emptyList(),
) {
    val isEmpty: Boolean get() = items.isEmpty()

    /** 存在 DROPPED / UNSUPPORTED 时为 true：结果与源配置已有实质差异。 */
    val hasBlockingLoss: Boolean
        get() = items.any {
            it.severity == LossSeverity.DROPPED || it.severity == LossSeverity.UNSUPPORTED
        }

    fun bySeverity(severity: LossSeverity): List<LossItem> =
        items.filter { it.severity == severity }

    fun countBySeverity(): Map<LossSeverity, Int> =
        items.groupingBy { it.severity }.eachCount()

    /** 按机器可读分类码计数（保持首次出现顺序），供导入界面按类型汇总。 */
    fun countByCode(): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (item in items) counts[item.code] = (counts[item.code] ?: 0) + 1
        return counts
    }

    /** HTTP 处理层已接管的条目（MITM-156）：INFO 说明边界，不是跳过。 */
    fun httpLayerItems(): List<LossItem> =
        items.filter { it.code == HTTP_LAYER_RULE_CODE || it.code == HTTP_LAYER_POLICY_CODE }

    /**
     * 被跳过段的按类型计数：只统计 code 形如
     * `plugin.skipped-section.<类型>` 的条目，键为类型段
     * （如 `rewrite` / `script` / `mitm` / `header-rewrite`），
     * 值是该类型被跳过的条目数。导入界面据此明确列出
     * 「跳过了什么、各多少条」，而不是只给一个总数。
     */
    fun skippedSectionCounts(): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (item in items) {
            if (!item.code.startsWith(SKIPPED_SECTION_PREFIX)) continue
            val type = item.code.removePrefix(SKIPPED_SECTION_PREFIX)
            if (type.isEmpty()) continue
            counts[type] = (counts[type] ?: 0) + 1
        }
        return counts
    }

    /**
     * 面向导入界面的一行一条汇总：同一 code 的条目合并计数，
     * 附首条的原因。顺序为各 code 首次出现顺序。
     */
    fun summaryLines(): List<String> {
        val firstByCode = LinkedHashMap<String, LossItem>()
        for (item in items) firstByCode.putIfAbsent(item.code, item)
        return countByCode().map { (code, count) ->
            val first = firstByCode.getValue(code)
            if (count == 1) {
                "${first.sourceItem}：${first.reason}"
            } else {
                "${first.sourceItem} 等 $count 条（$code）：${first.reason}"
            }
        }
    }

    operator fun plus(other: LossReport): LossReport =
        if (other.isEmpty) this else LossReport(items + other.items)

    operator fun plus(item: LossItem): LossReport = LossReport(items + item)

    companion object {
        /** 被跳过段条目的 code 前缀，后接段类型（如 `rewrite`）。 */
        const val SKIPPED_SECTION_PREFIX: String = "plugin.skipped-section."

        /** USER-AGENT / URL-REGEX 已由 HTTP 处理层接管（INFO，非跳过）。 */
        const val HTTP_LAYER_RULE_CODE: String = "rule.http-layer"

        /** reject 家族策略已由 HTTP 处理层伪造应答（APPROXIMATED 边界说明）。 */
        const val HTTP_LAYER_POLICY_CODE: String = "rule.reject-policy"

        val EMPTY: LossReport = LossReport()

        fun of(vararg items: LossItem): LossReport = LossReport(items.toList())
    }
}

/**
 * 基础脱敏：把凭据形态的子串替换为 `***`，普通域名 / 规则文本原样保留。
 * 这是展示层防线而非加密；调用方仍不应把整段原始配置塞进 sourceItem。
 */
object LossRedactor {
    private const val MASK = "***"
    private const val MAX_LENGTH = 240

    private val sensitiveKeys =
        "password|passwd|pwd|uuid|token|secret|authorization|cookie|" +
            "private[-_]?key|public[-_]?key|pre[-_]?shared[-_]?key|psk|" +
            "obfs[-_]?password|short[-_]?id|api[-_]?key|credential|auth"

    // scheme://userinfo@host —— 只遮 userinfo，保留 host 便于定位。
    private val urlUserInfo = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@\s]+@""")

    // key=value / key: value / "key": "value"，值取到分隔符为止。
    private val keyValue = Regex(
        """(?i)\b($sensitiveKeys)\b(\s*[:=]\s*"?)([^"\s,;&}\]]+)""",
    )

    // URL 查询串里的敏感参数（keyValue 已覆盖 token= 等，此处兜底引号形态）。
    private val bearer = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")

    private val uuid = Regex(
        """(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b""",
    )

    // 长十六进制 / base64 串（密钥、哈希形态）；短标识与域名不受影响。
    private val longSecret = Regex("""\b[A-Za-z0-9+/=_-]{40,}\b""")

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var out = text
        out = urlUserInfo.replace(out) { "${it.groupValues[1]}$MASK@" }
        out = bearer.replace(out, "Bearer $MASK")
        out = keyValue.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
        out = uuid.replace(out, MASK)
        out = longSecret.replace(out, MASK)
        return if (out.length > MAX_LENGTH) out.take(MAX_LENGTH) + "…" else out
    }
}


/**
 * HTTP 处理层支持面（MITM-156）：mihomo 内核本身不支持 USER-AGENT /
 * URL-REGEX 规则类型，也没有 reject-tinygif / reject-200 等伪造应答
 * 策略；这些条目改由轻羽 HTTP 处理层（明文 HTTP 直接生效，HTTPS
 * 仅限白名单解密主机）执行，转换器因此不再把它们报为跳过 / 丢弃。
 * 不支持的边界仍需提示：非白名单 HTTPS 看不到 UA / 完整 URL，
 * 不命中；正则非法、策略未知时仍记 DROPPED。
 */
object HttpLayerSupport {
    /** 由 HTTP 处理层匹配的规则类型（不写入 mihomo `rules:`）。 */
    val ruleTypes: Set<String> = setOf("USER-AGENT", "URL-REGEX")

    /**
     * 可本地伪造应答的 reject 家族策略（含 -NO-DROP 变体与
     * reject-tinygif / reject-200 的大写形态）。REJECT-DROP 是丢弃
     * 而非应答，不在此列（mihomo 本身支持）。
     */
    val localRejectPolicies: Set<String> = setOf(
        "REJECT", "REJECT-NO-DROP",
        "REJECT-200", "REJECT-200-NO-DROP",
        "REJECT-TINYGIF", "REJECT-TINYGIF-NO-DROP",
        "REJECT-IMG", "REJECT-IMG-NO-DROP",
        "REJECT-VIDEO", "REJECT-VIDEO-NO-DROP",
        "REJECT-DICT", "REJECT-DICT-NO-DROP",
        "REJECT-ARRAY", "REJECT-ARRAY-NO-DROP",
    )

    /** HTTP 层生效边界的一句话说明，供 LossReport / 注释复用。 */
    const val BOUNDARY_NOTE: String =
        "由 HTTP 处理层执行：明文 HTTP 直接生效，HTTPS 仅限白名单解密主机，非白名单 HTTPS 不命中"

    fun isHttpLayerRuleType(type: String): Boolean =
        type.trim().uppercase() in ruleTypes

    fun isLocalRejectPolicy(policy: String): Boolean =
        policy.trim().uppercase() in localRejectPolicies

    /** URL-REGEX 的 payload 是否为可编译正则（USER-AGENT 是通配符，恒合法）。 */
    fun isValidRulePayload(type: String, payload: String): Boolean {
        if (payload.isBlank()) return false
        if (!type.trim().equals("URL-REGEX", ignoreCase = true)) return true
        return runCatching { Regex(payload) }.isSuccess
    }
}
