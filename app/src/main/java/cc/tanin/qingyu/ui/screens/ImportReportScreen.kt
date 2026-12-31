package cc.tanin.qingyu.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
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
 * 统一展示 [LossReport]：按严重程度分组，支持一键复制完整报告（复制后 Toast 反馈）。
 * 用于任何格式（Loon / Surge / QX / Clash / sing-box 等）导入后的结果反馈。
 * 列表用 LazyColumn 按条懒加载，导入产生大量提醒时也不会一次组合全部条目。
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
    val context = LocalContext.current

    val grouped = report.items.groupBy { it.severity }
    val sections = listOf(
        Triple("不支持", c.bad, grouped[LossSeverity.UNSUPPORTED].orEmpty()),
        Triple("已丢弃", c.warn, grouped[LossSeverity.DROPPED].orEmpty()),
        Triple("近似处理", c.warn, grouped[LossSeverity.APPROXIMATED].orEmpty()),
        Triple("提示", c.text2, grouped[LossSeverity.INFO].orEmpty()),
    ).filter { it.third.isNotEmpty() }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
    ) {
        item(key = "topbar") {
            QyTopBar(title = "转换报告", onBack = onBack)
        }

        if (summary.isNotBlank()) {
            item(key = "summary") {
                Column {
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
            }
        }

        if (report.isEmpty) {
            item(key = "empty") {
                Column {
                    SectionHeader(title = "损失报告")
                    GlassGroup {
                        Text(
                            text = "未发现任何损失，配置已完整转换。",
                            color = c.accent,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            }
        } else {
            item(key = "loss_header") {
                SectionHeader(title = "损失报告（共 ${report.items.size} 条）")
            }
            sections.forEach { (title, color, items) ->
                item(key = "section_${title}") {
                    SeverityHeader(title = title, color = color, count = items.size)
                }
                itemsIndexed(items, key = { index, _ -> "item_${title}_${index}" }) { index, item ->
                    LossRow(
                        index = index,
                        item = item,
                        first = index == 0,
                        last = index == items.lastIndex,
                    )
                }
                item(key = "gap_${title}") {
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        item(key = "actions") {
            Column {
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    QyButton(
                        text = "复制报告",
                        onClick = {
                            clipboard.setText(AnnotatedString(formatReport(report, summary)))
                            Toast.makeText(context, "已复制转换报告", Toast.LENGTH_SHORT).show()
                        },
                        primary = false,
                        modifier = Modifier.weight(1f),
                    )
                    QyButton(
                        text = "继续使用",
                        onClick = onContinue,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SeverityHeader(title: String, color: Color, count: Int) {
    Text(
        text = "${title}（${count}）",
        color = color,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

/** 单条损失；按首 / 尾条目补上原来整组卡片的上下内边距、圆角与描边。 */
@Composable
private fun LossRow(index: Int, item: LossItem, first: Boolean, last: Boolean) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(
        topStart = if (first) 20.dp else 0.dp,
        topEnd = if (first) 20.dp else 0.dp,
        bottomStart = if (last) 20.dp else 0.dp,
        bottomEnd = if (last) 20.dp else 0.dp,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface.copy(alpha = c.cardAlpha))
            .border(0.5.dp, c.glassBorder, shape)
            .padding(horizontal = 14.dp)
            .padding(top = if (first) 10.dp else 0.dp, bottom = if (last) 4.dp else 0.dp),
    ) {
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
