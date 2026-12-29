package cc.tanin.qingyu.core.adapter

import cc.tanin.qingyu.core.model.ProxySpec
import cc.tanin.qingyu.core.model.QingyuConfig

/**
 * 轻羽 · 导入 / 渲染适配器契约（M0 契约冻结，A-01）
 *
 * 数据流：源文本 --[ConfigImporter]--> QingyuConfig --[CoreAdapter]-->
 * 目标核心配置文本。两段都返回结构化结果 + [LossReport]，失败用
 * [ValidationResult] 说明原因，不抛异常跨越契约边界（实现内部
 * 捕获解析异常并转成 ValidationIssue）。
 */

enum class ValidationSeverity { ERROR, WARNING, INFO }

data class ValidationIssue(
    val severity: ValidationSeverity,
    /** 稳定的机器可读分类码，如 "config.empty" / "proxy.duplicate-name"。 */
    val code: String,
    val message: String,
    /** 出问题的位置描述，如 "proxies[HK-1]"，无具体位置时为空。 */
    val path: String = "",
)

data class ValidationResult(
    val issues: List<ValidationIssue> = emptyList(),
) {
    /** 无 ERROR 即视为可用；WARNING / INFO 不阻断。 */
    val isValid: Boolean
        get() = issues.none { it.severity == ValidationSeverity.ERROR }

    val errors: List<ValidationIssue>
        get() = issues.filter { it.severity == ValidationSeverity.ERROR }

    val warnings: List<ValidationIssue>
        get() = issues.filter { it.severity == ValidationSeverity.WARNING }

    operator fun plus(other: ValidationResult): ValidationResult =
        if (other.issues.isEmpty()) this else ValidationResult(issues + other.issues)

    companion object {
        val OK: ValidationResult = ValidationResult()

        fun error(code: String, message: String, path: String = ""): ValidationResult =
            ValidationResult(listOf(ValidationIssue(ValidationSeverity.ERROR, code, message, path)))
    }
}

data class ImportOptions(
    /** true 时任何无法无损导入的条目都升级为校验错误。 */
    val strict: Boolean = false,
    /** 来源名称（文件名 / 订阅名），仅用于元信息与报错定位。 */
    val sourceName: String = "",
)

data class ImportResult(
    /** 解析失败时为 null，原因见 [validation]。 */
    val config: QingyuConfig?,
    val lossReport: LossReport = LossReport.EMPTY,
    val validation: ValidationResult = ValidationResult.OK,
    val sourceFormat: String = "",
) {
    val isSuccess: Boolean get() = config != null && validation.isValid
}

data class RenderOptions(
    /** true 时任何损失条目都升级为校验错误（不产出可用结果）。 */
    val strict: Boolean = false,
)

data class RenderResult(
    /** 渲染失败时为 null，原因见 [validation]。 */
    val content: String?,
    /** 目标格式标识，如 "mihomo-yaml"。 */
    val format: String = "",
    val lossReport: LossReport = LossReport.EMPTY,
    val validation: ValidationResult = ValidationResult.OK,
) {
    val isSuccess: Boolean get() = content != null && validation.isValid
}

/** 把一种源格式解析成 IR。一个实现只负责一种 [sourceFormat]。 */
interface ConfigImporter {
    val sourceFormat: String

    /** 轻量嗅探：[hint] 可为文件名 / MIME / 用户指定格式，可为空。 */
    fun canImport(input: String, hint: String = ""): Boolean

    fun importConfig(input: String, options: ImportOptions = ImportOptions()): ImportResult
}

/** 把 IR 渲染成某个核心的配置文本，并声明该核心的能力边界。 */
interface CoreAdapter {
    val capabilities: CoreCapabilities

    /** 只做结构与能力校验，不渲染；渲染实现应先调用它。 */
    fun validate(config: QingyuConfig): ValidationResult

    fun render(config: QingyuConfig, options: RenderOptions = RenderOptions()): RenderResult

    /**
     * 按 [capabilities] 列出本核心无法表达的条目，供渲染实现直接
     * 并入 LossReport；默认实现覆盖协议、策略组、规则类型、DNS 模式。
     */
    fun unsupportedItems(config: QingyuConfig): List<LossItem> {
        val items = mutableListOf<LossItem>()
        for (proxy in config.proxies) {
            if (proxy is ProxySpec.BuiltIn) continue
            if (!capabilities.supportsProtocol(proxy.type)) {
                items += LossItem(
                    severity = LossSeverity.UNSUPPORTED,
                    code = "proxy.protocol",
                    sourceItem = "${proxy.name} (${proxy.type})",
                    reason = "${capabilities.coreId} 不支持协议 ${proxy.type}",
                )
            }
        }
        for (group in config.proxyGroups) {
            if (!capabilities.supportsGroupType(group.type)) {
                items += LossItem(
                    severity = LossSeverity.UNSUPPORTED,
                    code = "proxy-group.type",
                    sourceItem = "${group.name} (${group.type})",
                    reason = "${capabilities.coreId} 不支持策略组类型 ${group.type}",
                )
            }
        }
        for (rule in config.rules) {
            if (!capabilities.supportsRuleType(rule.type)) {
                items += LossItem(
                    severity = LossSeverity.DROPPED,
                    code = "rule.type",
                    sourceItem = "${rule.type},${rule.payload},${rule.policy}",
                    reason = "${capabilities.coreId} 不支持规则类型 ${rule.type}",
                )
            }
        }
        if (config.dns.enabled && !capabilities.supportsDnsMode(config.dns.enhancedMode)) {
            items += LossItem(
                severity = LossSeverity.APPROXIMATED,
                code = "dns.mode",
                sourceItem = "dns enhanced-mode=${config.dns.enhancedMode}",
                reason = "${capabilities.coreId} 不支持 DNS 模式 ${config.dns.enhancedMode}",
                fallback = "回退到核心默认 DNS 模式",
            )
        }
        return items
    }
}
