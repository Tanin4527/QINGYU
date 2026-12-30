package cc.tanin.qingyu.core.diag

/**
 * UA-134：诊断日志同类警告折叠汇总（纯 Kotlin，便于单测）。
 *
 * 背景：mihomo 不支持 USER-AGENT 规则类型，规则集里每条 USER-AGENT 行
 * 都会在内核日志刷一条 `unsupported rule type: USER-AGENT`（真机曾一次
 * 68 条），诊断日志页与脱敏诊断包都被同类警告刷屏、淹没真正的错误。
 * 本层把全量同类警告折叠为 1 行汇总（见 [collapse]），其余日志原样保留。
 * 这是展示 / 导出层收口，与 MihomoEngine 的 rule-provider 预处理落盘
 * （过滤 USER-AGENT 行、改 type: file）互为两层：预处理防新刷屏，
 * 折叠让已有日志也可读。
 *
 * 路径说明：本单 filesTouched 白名单为 `core/diag/DiagBundleExporter.kt`，
 * 而实际诊断包导出器在 `core/remote/DiagBundleExporter.kt`（白名单外，
 * 本单未改）。故共享折叠纯函数放在白名单路径下，由 DiagLogScreen 在
 * 展示 / 复制 / 导出前统一折叠传入的诊断日志；导出器内部读取的
 * mihomo.log 内核日志尾部接入同一函数需维护者改 core/remote 一行
 * （已写进 PR「需要维护者跟进」）。
 */
object DiagLogCollapser {

    /** 内核同类警告识别：大小写不敏感，容忍 `unsupported rule type:USER-AGENT` 等间距变体。 */
    private val unsupportedUserAgentRegex =
        Regex("""(?i)unsupported rule type:\s*USER-AGENT\b""")

    /** 汇总行前缀：折叠结果再过一遍折叠时不重复计数（幂等）。 */
    private const val SUMMARY_PREFIX = "[汇总] 已折叠 "

    /** 该行是否为 `unsupported rule type: USER-AGENT` 同类警告（汇总行本身不算）。 */
    fun isUnsupportedUserAgentWarning(line: String): Boolean =
        !line.trimStart().startsWith(SUMMARY_PREFIX) &&
            unsupportedUserAgentRegex.containsMatchIn(line)

    /** 折叠汇总行文案：只保留计数与原因，不含规则内容本身。 */
    fun summaryLine(count: Int): String =
        "$SUMMARY_PREFIX$count 条 unsupported rule type: USER-AGENT 警告" +
            "（mihomo 不支持该规则类型，本地预处理已过滤 USER-AGENT 规则行）"

    /**
     * 把全量同类警告折叠为 1 行汇总，汇总行落在第一条警告的原位置，
     * 其余日志顺序与内容不变。0 / 1 条警告时原样返回（单条保留原文
     * 更有信息量）；已折叠的汇总行不重复计数，重复调用结果不变。
     */
    fun collapse(lines: List<String>): List<String> {
        val count = lines.count { isUnsupportedUserAgentWarning(it) }
        if (count <= 1) return lines
        val out = ArrayList<String>(lines.size - count + 1)
        var summaryPlaced = false
        for (line in lines) {
            if (isUnsupportedUserAgentWarning(line)) {
                if (!summaryPlaced) {
                    out.add(summaryLine(count))
                    summaryPlaced = true
                }
                // 其余同类警告整行折叠掉，不再逐条展示 / 导出。
            } else {
                out.add(line)
            }
        }
        return out
    }

    /** 文本版折叠（供导出层对整段日志文本调用）：按行折叠后拼回，保留末尾换行形态。 */
    fun collapseText(text: String): String {
        if (text.isEmpty()) return text
        return collapse(text.split('\n')).joinToString("\n")
    }
}
