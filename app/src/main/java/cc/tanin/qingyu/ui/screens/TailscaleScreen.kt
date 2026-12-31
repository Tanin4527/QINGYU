package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.TailscaleConfig
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.theme.LocalQyColors

/**
 * Tailscale 组网（v0.3.0，路由 `tailscale`）。
 *
 * 配置保存到 [AppState.tailscale]；启用且校验通过时，重新连接后将启用 Tailscale 出站
 * （名称固定 `qingyu-tailscale`），其余场景不会启用。
 */
@Composable
fun TailscaleScreen(
    state: AppState,
    onBack: () -> Unit,
    onSave: (TailscaleConfig) -> Unit,
) {
    val c = LocalQyColors.current
    var draft by remember { mutableStateOf(state.tailscale) }
    val err = draft.validationError()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "Tailscale 组网", onBack = onBack)

        SectionHeader(title = "总开关")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "启用 Tailscale 出站", color = c.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "开启并保存后，重新连接时将启用 Tailscale 出站（名称 ${TailscaleConfig.PROXY_NAME}）；关闭后移除。",
                            color = c.text2,
                            fontSize = 12.sp,
                        )
                    }
                    QySwitch(checked = draft.enabled, onCheckedChange = { draft = draft.copy(enabled = it) })
                }
                if (draft.enabled && err != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(text = "配置校验未通过：$err", color = c.bad, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                } else if (draft.enabled) {
                    Spacer(Modifier.height(8.dp))
                    Tag(text = "校验通过 · 重新连接后生效", kind = "ok")
                }
            }
        }

        SectionHeader(title = "登录与设备")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = draft.hostname,
                    onValueChange = { draft = draft.copy(hostname = it) },
                    label = "设备名（hostname，留空自动生成）",
                    placeholder = "qingyu",
                )
                Spacer(Modifier.height(12.dp))
                QyField(
                    value = draft.authKey,
                    onValueChange = { draft = draft.copy(authKey = it) },
                    label = "登录密钥（auth-key：tskey-auth-… / tskey-client-…）",
                    placeholder = "留空时首次连接后按提示完成登录",
                )
                Spacer(Modifier.height(12.dp))
                QyField(
                    value = draft.controlUrl,
                    onValueChange = { draft = draft.copy(controlUrl = it) },
                    label = "控制服务器地址（control-url，留空使用官方默认）",
                    placeholder = "https://controlplane.tailscale.com",
                )
            }
        }

        SectionHeader(title = "路由与出口")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "接受子网路由（accept-routes）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(text = "接受组网中其他设备发布的子网路由", color = c.text2, fontSize = 12.sp)
                    }
                    QySwitch(checked = draft.acceptRoutes, onCheckedChange = { draft = draft.copy(acceptRoutes = it) })
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "启用 UDP（udp）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(text = "允许通过 Tailscale 转发 UDP 流量（默认开启）", color = c.text2, fontSize = 12.sp)
                    }
                    QySwitch(checked = draft.udp, onCheckedChange = { draft = draft.copy(udp = it) })
                }
                Spacer(Modifier.height(12.dp))
                QyField(
                    value = draft.exitNode,
                    onValueChange = { draft = draft.copy(exitNode = it) },
                    label = "出口节点（exit-node，填写节点地址，留空不使用）",
                    placeholder = "100.64.0.1",
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "出口节点允许访问局域网（exit-node-allow-lan-access）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(text = "使用出口节点时，仍可访问本地局域网", color = c.text2, fontSize = 12.sp)
                    }
                    QySwitch(
                        checked = draft.exitNodeAllowLanAccess,
                        onCheckedChange = { draft = draft.copy(exitNodeAllowLanAccess = it) },
                        enabled = draft.exitNode.isNotBlank(),
                    )
                }
                Spacer(Modifier.height(12.dp))
                QyField(
                    value = draft.dialerProxy,
                    onValueChange = { draft = draft.copy(dialerProxy = it) },
                    label = "前置代理（dialer-proxy，填写节点或策略组名称，可选）",
                    placeholder = "如：节点选择",
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "当目标不在 Tailscale 路由范围内且未配置出口节点或子网路由时，连接将失败，不会自动改为直连。",
                    color = c.text3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        QyButton(
            text = "保存 Tailscale 配置",
            onClick = { onSave(draft) },
            modifier = Modifier.fillMaxWidth(),
        )

        InfoNote("Tailscale 为按需连接（懒启动）：只有规则或策略组把流量指向它时才会开始连接，不会随应用同步启动；首次访问组网设备时可能较慢，请稍候重试。")
        InfoNote("如何使用：出站名称固定为 ${TailscaleConfig.PROXY_NAME}。可在自定义配置的规则或策略组中按名称引用它（例如 `DOMAIN-SUFFIX,ts.net,${TailscaleConfig.PROXY_NAME}`），或将前置代理指向已有节点。")
        InfoNote("MagicDNS（可选）：如需解析组网内域名，可在自定义配置的 DNS 服务器中追加 `ts://${TailscaleConfig.PROXY_NAME}`。账号登录与密钥权限以 Tailscale 控制台为准。")
    }
}
