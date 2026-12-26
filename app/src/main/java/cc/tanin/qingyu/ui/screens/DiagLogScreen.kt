package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.theme.LocalQyColors

@Composable
fun DiagLogScreen(
    lines: List<String>,
    onBack: () -> Unit,
    onClear: () -> Unit,
) {
    val c = LocalQyColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(
            title = "诊断日志",
            onBack = onBack,
            actions = {
                if (lines.isNotEmpty()) TopActionButton(text = "清空", onClick = onClear)
            },
        )

        GlassGroup {
            if (lines.isEmpty()) {
                EmptyState("暂无日志")
            } else {
                SelectionContainer {
                    Column(modifier = Modifier.padding(14.dp)) {
                        lines.reversed().forEach { line ->
                            Text(
                                text = line,
                                color = c.text2,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        InfoNote("最新日志在最上方，最多保留 300 条（与原型诊断日志环形缓冲一致）。")
    }
}
