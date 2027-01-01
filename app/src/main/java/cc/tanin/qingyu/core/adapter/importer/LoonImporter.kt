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
import java.util.Locale

/**
 * 轻羽 · Loon `.conf` 导入器（A-03，基于 M0 契约）
 *
 * 复用既有 [LoonConfConverter] 的解析语义：先把 Loon 配置转换成
 * mihomo YAML，再交给 [ClashYamlImporter] 解析成 IR，避免维护第二套
 * Loon 语法解析。转换器的每条 warning 都转成结构化 [LossItem]：
 * `[Script]` / `[MITM]` / `[Plugin]` / `[Rewrite]` / `[Proxy Chain]`
 * 等 Loon 私有段记 UNSUPPORTED（code=loon.private-section），
 * 已忽略 / 已跳过记 DROPPED，近似 / 降级 / 回落记 APPROXIMATED，
 * 其余记 INFO。LossItem 构造时统一脱敏，MITM 证书等敏感内容
 * 不会进入报告（转换器本身也不把证书内容写进 warning）。
 *
 * 纯 Kotlin、零 android.* / Compose 依赖；失败经 [ValidationResult]
 * 返回，不抛异常跨越契约边界。
 */
class LoonImporter(
    private val clashImporter: ClashYamlImporter = ClashYamlImporter(),
    private val pluginImporter: PluginModuleImporter = PluginModuleImporter(),
) : ConfigImporter {

    override val sourceFormat: String = "loon"

    override fun canImport(input: String, hint: String): Boolean {
        if (input.isBlank()) return false
        // Loon 插件（.plugin / .lpx）不是完整 .conf，交给插件导入器。
        if (FormatSniffer.sniff(input, hint).format == SourceFormat.LOON_PLUGIN) {
            return true
        }
        val h = hint.lowercase(Locale.US)
        if (h.contains("loon") || h.endsWith(".conf")) {
            return LoonConfConverter.isLoonConf(input) || h.contains("loon")
        }
        return LoonConfConverter.isLoonConf(input)
    }

    override fun importConfig(input: String, options: ImportOptions): ImportResult {
        if (input.isBlank()) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error("config.empty", "输入为空，无法导入"),
                sourceFormat = sourceFormat,
            )
        }
        // 插件只有 [Rule] / [Rewrite] / [Script] / [MITM] 等扩展段，
        // 不能按完整 .conf 转换（会凭空补 MATCH 等），转交插件导入器，
        // 其 LossReport 按类型列出被跳过的段。
        if (FormatSniffer.sniff(input, options.sourceName).format ==
            SourceFormat.LOON_PLUGIN
        ) {
            return pluginImporter.importConfig(input, options)
        }
        if (!LoonConfConverter.isLoonConf(input)) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    "loon.unrecognized",
                    "未找到 [General] / [Proxy] / [Proxy Group] / [Rule] 等 Loon 段头",
                ),
                sourceFormat = sourceFormat,
            )
        }

        val converted = try {
            LoonConfConverter.convert(input, options.sourceName)
        } catch (e: Exception) {
            return ImportResult(
                config = null,
                validation = ValidationResult.error(
                    "loon.convert-failed",
                    "Loon 转换失败：${e.message ?: e.javaClass.simpleName}",
                ),
                sourceFormat = sourceFormat,
            )
        }

        // 先以非严格模式解析中间 YAML，严格判定统一在本层按合并后的损失做。
        val parsed = clashImporter.importConfig(
            converted.yaml,
            ImportOptions(strict = false, sourceName = options.sourceName),
        )
        val config = parsed.config ?: return ImportResult(
            config = null,
            lossReport = parsed.lossReport,
            validation = parsed.validation,
            sourceFormat = sourceFormat,
        )

        val warningLosses = converted.report.warnings.map { warning ->
            val (severity, code) = classify(warning)
            LossItem(severity, code, warning, "Loon 转换提醒：$warning")
        }
        val lossReport = LossReport(warningLosses) + parsed.lossReport

        val issues = parsed.validation.issues.toMutableList()
        if (options.strict && !lossReport.isEmpty) {
            issues += ValidationIssue(
                ValidationSeverity.ERROR, "import.strict-loss",
                "严格模式：存在 ${lossReport.items.size} 条无法无损导入的内容",
            )
        }

        return ImportResult(
            config = config.copy(
                metadata = config.metadata.copy(
                    name = options.sourceName.ifBlank { config.metadata.name },
                    sourceFormat = sourceFormat,
                    extensions = config.metadata.extensions + mapOf(
                        "loon.convertedProxies" to converted.report.convertedProxies.toString(),
                        "loon.convertedGroups" to converted.report.convertedGroups.toString(),
                        "loon.convertedRules" to converted.report.convertedRules.toString(),
                    ),
                ),
            ),
            lossReport = lossReport,
            validation = ValidationResult(issues),
            sourceFormat = sourceFormat,
        )
    }

    private fun classify(warning: String): Pair<LossSeverity, String> = when {
        PRIVATE_SECTION_TAGS.any { warning.startsWith(it) } ->
            LossSeverity.UNSUPPORTED to "loon.private-section"
        "近似" in warning || "降级" in warning || "回落" in warning || "映射" in warning ->
            LossSeverity.APPROXIMATED to "loon.approximated"
        "已忽略" in warning || "已跳过" in warning || "未转换" in warning ||
            "不支持" in warning || "无法识别" in warning || "无对应" in warning ||
            "无直接对应" in warning ->
            LossSeverity.DROPPED to "loon.dropped"
        else -> LossSeverity.INFO to "loon.warning"
    }

    companion object {
        /** Loon 私有段：IR 无对应建模，整段记 UNSUPPORTED。 */
        private val PRIVATE_SECTION_TAGS = listOf(
            "[Script]", "[MITM]", "[Plugin]", "[Rewrite]", "[Remote Script]",
            "[Remote Rewrite]", "[Proxy Chain]",
        )
    }
}
