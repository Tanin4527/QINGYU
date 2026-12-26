package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.theme.LocalQyColors

@Composable
fun DiagLogScreen(
    lines: List<String>,
    onBack: () -> Unit,
    onClear: () -> Unit,
) {
    val c = LocalQyColors.current
    // 最新日志在最上方：只在日志变化时反转一次，滚动/重组不再重复复制列表
    val newestFirst = remember(lines) { lines.asReversed() }

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        ) {
            item(key = "topbar", contentType = "header") {
                QyTopBar(
                    title = "诊断日志",
                    onBack = onBack,
                    actions = {
                        if (lines.isNotEmpty()) TopActionButton(text = "清空", onClick = onClear)
                    },
                )
            }
            if (newestFirst.isEmpty()) {
                item(key = "empty", contentType = "header") {
                    GlassGroup { EmptyState("暂无日志") }
                }
            } else {
                itemsIndexed(
                    items = newestFirst,
                    key = { index, _ -> "log_$index" },
                    contentType = { _, _ -> "log" },
                ) { index, line ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index, newestFirst.size, c),
                    ) {
                        SelectionContainer {
                            Text(
                                text = line,
                                color = c.text2,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(
                                    start = 14.dp,
                                    end = 14.dp,
                                    top = if (index == 0) 14.dp else 2.dp,
                                    bottom = if (index == newestFirst.size - 1) 14.dp else 2.dp,
                                ),
                            )
                        }
                    }
                }
            }
            item(key = "note", contentType = "footer") {
                Column {
                    Spacer(Modifier.height(6.dp))
                    InfoNote("最新日志在最上方，最多保留 300 条（与原型诊断日志环形缓冲一致）。")
                }
            }
        }
    }
}
