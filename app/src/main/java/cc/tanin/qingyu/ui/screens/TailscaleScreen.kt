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
 * 配置保存到 [AppState.tailscale]；启用且校验通过时，[cc.tanin.qingyu.core.engine.MihomoEngine] 会在运行时 YAML 的
 * `proxies:` 中注入 `type: tailscale` 出站（名称固定 `qingyu-tailscale`），其余场景不会写入。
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
            .background(c.bg)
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
                            text = "开启并保存后，内核启动时向 proxies 注入 `type: tailscale` 出站（名称 ${TailscaleConfig.PROXY_NAME}）；关闭则移除。",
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
                    Tag(text = "校验通过 · 重连内核后注入", kind = "ok")
                }
            }
        }

        SectionHeader(title = "登录与设备")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = draft.hostname,
                    onValueChange = { draft = draft.copy(hostname = it) },
                    label = "设备名（hostname，留空由 tsnet 处理）",
                    placeholder = "qingyu",
                )
                Spacer(Modifier.height(12.dp))
                QyField(
                    value = draft.authKey,
                    onValueChange = { draft = draft.copy(authKey = it) },
                    label = "登录密钥（auth-key：tskey-auth-… / tskey-client-…）",
                    placeholder = "留空则首次启动由内核日志输出交互式登录 URL",
                )
                Spacer(Modifier.height(12.dp))
                QyField(
                    value = draft.controlUrl,
                    onValueChange = { draft = draft.copy(controlUrl = it) },
                    label = "control-url（自定义 control server / Headscale，留空用官方默认）",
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
                        Text(text = "接受 Tailnet 中发布的 subnet routes（mihomo accept-routes）", color = c.text2, fontSize = 12.sp)
                    }
                    QySwitch(checked = draft.acceptRoutes, onCheckedChange = { draft = draft.copy(acceptRoutes = it) })
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "启用 UDP（udp）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(text = "是否允许通过该出站转发 UDP（mihomo 默认 false，轻羽默认开启）", color = c.text2, fontSize = 12.sp)
                    }
                    QySwitch(checked = draft.udp, onCheckedChange = { draft = draft.copy(udp = it) })
                }
                Spacer(Modifier.height(12.dp))
                QyField(
                    value = draft.exitNode,
                    onValueChange = { draft = draft.copy(exitNode = it) },
                    label = "出口节点（exit-node：节点 IP 或 auto:any，留空不用出口节点）",
                    placeholder = "100.64.0.1",
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "出口节点允许访问局域网（exit-node-allow-lan-access）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(text = "使用 exit node 时仍允许访问本地 LAN", color = c.text2, fontSize = 12.sp)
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
                    label = "前置代理（dialer-proxy：节点 / 策略组名称，可选）",
                    placeholder = "如：节点选择",
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "当目标不在 Tailscale 路由内且未配置 exit-node / subnet routes 时，连接会直接报错，不会回退直连。",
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

        InfoNote("官方 mihomo 说明（懒启动）：tailscale 只是一个可选代理节点，只有规则 / 策略组 / 路由把流量指向它时才会开始连接，并不会随内核同步启动；第一次访问 Tailscale 节点超时属于正常情况，请多次尝试直到 Tailscale 正常加载完成。")
        InfoNote("如何把流量指向它：出站名称固定为 ${TailscaleConfig.PROXY_NAME}。界面策略组只引用已保存节点 / 策略组，因此在自定义 YAML 的规则 / 策略组中按名称引用它（例如 rules 里 `DOMAIN-SUFFIX,ts.net,${TailscaleConfig.PROXY_NAME}`），或把 dialer-proxy 指向已有节点。")
        InfoNote("MagicDNS（可选）：如需解析 tailnet 内域名，可在自定义 YAML 的 dns.nameserver 中追加 `ts://${TailscaleConfig.PROXY_NAME}`。本页只负责把配置保存到内核运行时 YAML；账号登录、ACL 与密钥权限以 Tailscale 控制台为准。")
    }
}
