package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.tanin.qingyu.core.engine.LocalProxySnapshot
import cc.tanin.qingyu.ui.theme.LocalQyColors

/** 免 Root 主卡里的本机代理端口：真实地址 + 一键复制 + 使用说明入口。 */
@Composable
internal fun LocalProxyPortBlock(
    snapshot: LocalProxySnapshot,
    connected: Boolean,
    onGuide: () -> Unit,
) {
    val c = LocalQyColors.current
    val clipboard = LocalClipboardManager.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (c.isDark) c.surface2.copy(alpha = 0.55f) else c.surface2.copy(alpha = 0.78f))
            .border(Dp.Hairline, if (c.isDark) c.glassBorder else c.line, shape)
            .padding(horizontal = 13.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "本机代理端口",
                color = c.text2,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "复制",
                color = c.accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { clipboard.setText(AnnotatedString(snapshot.copyText)) }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        snapshot.addresses.forEach { addr ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 1.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = (if (addr.lan) "局域网 · " else "") + addr.kindLabel,
                    color = c.text3,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.widthIn(min = 60.dp),
                )
                Text(
                    text = addr.text,
                    color = c.text,
                    fontSize = 13.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (connected) "如何设置 Wi-Fi / 应用代理 ›" else "启动后监听以上端口 · 查看设置方法 ›",
            color = c.accent,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable { onGuide() },
        )
    }
}

@Composable
internal fun PortModeGuideDialog(
    snapshot: LocalProxySnapshot,
    allowLan: Boolean,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        PortModeGuideContent(snapshot, allowLan, onDismiss)
    }
}

@Composable
internal fun PortModeGuideContent(
    snapshot: LocalProxySnapshot,
    allowLan: Boolean,
    onDismiss: () -> Unit,
) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(24.dp)
    val local = snapshot.addresses.filter { !it.lan }
    val portHint = local.joinToString("，") { it.kindLabel + " " + it.port }
    Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp)
                .heightIn(max = 620.dp)
                .clip(shape)
                .background(c.surface)
                .border(Dp.Hairline, if (c.isDark) c.glassBorder else c.line, shape)
                .padding(18.dp),
        ) {
            Text("免 Root：使用本机代理端口", color = c.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
            Text(
                "免 Root 模式只在本机提供代理端口，不会接管系统全部流量。需要走代理的连接，要由 Wi-Fi 代理或应用自己的代理设置指向这个端口。",
                color = c.text2,
                fontSize = 13.sp,
            )
            GuideSection("当前端口") {
                local.forEach { Text(it.kindLabel + "  " + it.text, color = c.text, fontSize = 14.sp, fontFamily = FontFamily.Monospace) }
                snapshot.addresses.filter { it.lan }.forEach {
                    Text("局域网  " + it.text, color = c.text, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                }
            }
            GuideSection("设置 Wi-Fi 代理") {
                Text("1. 打开系统设置 → 网络和互联网 → 互联网（或 WLAN）。", color = c.text2, fontSize = 13.sp)
                Text("2. 点当前已连接的 Wi-Fi，进入代理，选择「手动」。", color = c.text2, fontSize = 13.sp)
                Text("3. 主机名填 127.0.0.1，端口填 " + portHint + "。", color = c.text2, fontSize = 13.sp)
                Text("4. 保存后，遵循系统代理的应用才会走轻羽。", color = c.text2, fontSize = 13.sp)
            }
            GuideSection("应用自己的代理设置") {
                Text(
                    "部分浏览器、下载工具和终端可以单独填写 HTTP 或 SOCKS5 代理。主机同样是 127.0.0.1，端口用上面列出的对应端口。没有代理选项的应用无法这样接入。",
                    color = c.text2,
                    fontSize = 13.sp,
                )
            }
            GuideSection("做不到的事") {
                Text("· Wi-Fi 手动代理只作用于该 Wi-Fi，移动数据不会走这个代理。", color = c.text2, fontSize = 13.sp)
                Text("· 很多应用不读取系统代理，即使设了 Wi-Fi 代理也仍是直连。", color = c.text2, fontSize = 13.sp)
                Text("· 要接管整台设备的流量，请改用 Root 模式。", color = c.text2, fontSize = 13.sp)
            }
            if (allowLan) {
                val lan = snapshot.addresses.firstOrNull { it.lan }
                GuideSection("局域网") {
                    Text(
                        if (lan != null) {
                            "已允许局域网连接。同一 Wi-Fi 下的其他设备可以把代理设为 " + snapshot.addresses.filter { it.lan }.joinToString("，") { it.kindLabel + " " + it.text } + "。"
                        } else {
                            "已允许局域网连接，但当前没有检测到局域网 IPv4，暂时无法给出局域网地址。"
                        },
                        color = c.text2,
                        fontSize = 13.sp,
                    )
                }
            }
            }
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(thickness = 0.5.dp, color = c.line)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "知道了",
                color = c.accent,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.End)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onDismiss() }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
}

@Composable
private fun GuideSection(title: String, content: @Composable () -> Unit) {
    val c = LocalQyColors.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}
