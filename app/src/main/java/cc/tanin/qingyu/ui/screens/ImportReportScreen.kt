package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.theme.LocalQyColors

/**
 * 轻羽 · 导入转换报告页
 *
 * 统一展示 [LossReport]：按严重程度分组，支持一键复制完整报告。
 * 用于任何格式（Loon / Surge / QX / Clash / sing-box 等）导入后的结果反馈。
 */
@Composable
fun ImportReportScreen(
    report: LossReport,
    summary: String = "",
    onBack: () -> Unit,
    onContinue: () -> Unit = onBack,
) {
    val c = LocalQyColors.current
    val clipboard = LocalClipboardManager.current

    val grouped = report.items.groupBy { it.severity }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 32.dp),
    ) {
        QyTopBar(title = "转换报告", onBack = onBack)

        if (summary.isNotBlank()) {
            SectionHeader(title = "概览")
            GlassGroup {
                Text(
                    text = summary,
                    color = c.text,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(14.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        if (report.isEmpty) {
            SectionHeader(title = "损失报告")
            GlassGroup {
                Text(
                    text = "未发现任何损失，配置已完整转换。",
                    color = c.good,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            SectionHeader(title = "损失报告（共 ${report.items.size} 条）")

            SeveritySection(
                title = "不支持",
                color = c.bad,
                items = grouped[LossSeverity.UNSUPPORTED].orEmpty(),
            )
            SeveritySection(
                title = "已丢弃",
                color = c.warn,
                items = grouped[LossSeverity.DROPPED].orEmpty(),
            )
            SeveritySection(
                title = "近似处理",
                color = Color(0xFFFFB340),
                items = grouped[LossSeverity.APPROXIMATED].orEmpty(),
            )
            SeveritySection(
                title = "提示",
                color = c.text2,
                items = grouped[LossSeverity.INFO].orEmpty(),
            )
        }

        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            QyButton(
                text = "复制报告",
                onClick = {
                    clipboard.setText(AnnotatedString(formatReport(report, summary)))
                },
                primary = false,
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.ContentCopy,
            )
            QyButton(
                text = "继续使用",
                onClick = onContinue,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SeveritySection(
    title: String,
    color: Color,
    items: List<LossItem>,
) {
    if (items.isEmpty()) return
    val c = LocalQyColors.current

    Text(
        text = "$title（${items.size}）",
        color = color,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
    GlassGroup {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            items.forEachIndexed { index, item ->
                Text(
                    text = "${index + 1}. ${item.sourceItem.ifBlank { item.code }}",
                    color = c.text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                if (item.reason.isNotBlank()) {
                    Text(
                        text = item.reason,
                        color = c.text2,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
                    )
                }
                if (item.fallback.isNotBlank()) {
                    Text(
                        text = "替代：${item.fallback}",
                        color = c.text3,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

private fun formatReport(report: LossReport, summary: String): String = buildString {
    appendLine("轻羽导入转换报告")
    if (summary.isNotBlank()) {
        appendLine(summary)
        appendLine()
    }
    if (report.isEmpty) {
        appendLine("未发现损失。")
        return@buildString
    }
    appendLine("损失条目（${report.items.size} 条）：")
    report.items.forEachIndexed { i, item ->
        appendLine("${i + 1}. [${item.severity}] ${item.code}")
        if (item.sourceItem.isNotBlank()) appendLine("   来源：${item.sourceItem}")
        if (item.reason.isNotBlank()) appendLine("   原因：${item.reason}")
        if (item.fallback.isNotBlank()) appendLine("   替代：${item.fallback}")
        appendLine()
    }
}
