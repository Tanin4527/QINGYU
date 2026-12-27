package cc.tanin.qingyu.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.PreflightDecision
import cc.tanin.qingyu.ui.theme.LocalQyColors

/**
 * v0.3.2 启动前防呆弹窗：
 * - 当前配置 0 节点 / 全是示例占位节点 / 节点极少时阻止盲目进入 TUN；
 * - 有可用备选档案时一键「切换到「Kitty」并启动」，否则 / 备选也可选「仍然启动」。
 */
@Composable
fun ConnectPreflightDialog(
    decision: PreflightDecision,
    onSwitchAndConnect: (String) -> Unit,
    onProceedAnyway: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalQyColors.current
    val altId = decision.alternativeId
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = decision.title, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(text = decision.message.trim(), color = c.text2, fontSize = 13.sp, lineHeight = 19.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "防自断联已开启：轻羽自身与中继域名已强制豁免 TUN / 直连，但配置里没有真实可用节点时，流量仍可能无处可去。",
                    color = c.text3,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                )
            }
        },
        confirmButton = {
            if (altId.isNotBlank()) {
                TextButton(onClick = { onSwitchAndConnect(altId) }) {
                    Text(
                        text = "切换到「${decision.alternativeName}」并启动",
                        color = c.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                TextButton(onClick = onProceedAnyway) {
                    Text(text = "仍然启动", color = c.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            if (altId.isNotBlank()) {
                TextButton(onClick = onProceedAnyway) {
                    Text(text = "仍然启动", color = c.text2, fontWeight = FontWeight.SemiBold)
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
                }
            }
        },
    )
}
