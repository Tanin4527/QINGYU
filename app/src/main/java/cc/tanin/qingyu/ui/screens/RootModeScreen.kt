package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.model.RootOptions
import cc.tanin.qingyu.core.root.RootManager
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.theme.LocalQyColors

@Composable
fun RootModeScreen(
    state: AppState,
    rootStatus: RootManager.RootStatus?,
    onBack: () -> Unit,
    onSetRunMode: (RunMode) -> Unit,
    onSetRootOpt: (String, Boolean) -> Unit,
    onCheckRoot: () -> Unit,
) {
    val c = LocalQyColors.current
    val isRoot = state.runMode == RunMode.ROOT
    val o = state.rootOpts

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "运行模式", onBack = onBack)

        SectionHeader(title = "运行模式")
        SegmentedToggle(
            options = listOf("免 Root · VpnService", "Root · KernelSU / 直开 TUN"),
            selectedIndex = if (isRoot) 1 else 0,
            onSelect = { onSetRunMode(if (it == 0) RunMode.VPN else RunMode.ROOT) },
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isRoot) "当前：Root 模式（Magisk / KernelSU）· 直开 /dev/tun，不占用系统 VPN 槽位" else "当前：免 Root 模式（VpnService）· 本机混合端口 127.0.0.1:${MihomoRuntime.MIXED_PORT}",
            color = c.text3,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 4.dp),
        )

        SectionHeader(title = "模式能力")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                CapabilityRow(
                    title = "免 Root（默认）",
                    desc = "mihomo 内核以应用进程运行：本机混合端口 127.0.0.1:${MihomoRuntime.MIXED_PORT}（HTTP/SOCKS5）+ 本地控制器 127.0.0.1:${MihomoRuntime.API_PORT}；VpnService 只建立无路由占位 TUN（官方 Android 二进制非 Root 无法读取 packages.xml 构建 TUN 规则），系统流量不会自动接管；不含 MITM、系统级 CA 与 TPROXY。",
                    current = !isRoot,
                )
                Spacer(Modifier.height(10.dp))
                CapabilityRow(
                    title = "Root（Magisk / KernelSU）",
                    desc = "同一 mihomo 内核通过 su 运行，直开 /dev/tun（stack: mixed · auto-route · auto-detect-interface · dns-hijack any:53），不占用系统 VPN 槽位；TPROXY 透明代理（iptables）尚未实现，Root 模式目前一律走 /dev/tun（不写入 tproxy-port、不执行 iptables）；MITM / 系统级 CA 仍仅保存选项。",
                    current = isRoot,
                )
            }
        }

        SectionHeader(title = "Root 模式选项")
        GlassGroup {
            Defaults.rootOptMeta.forEachIndexed { index, (key, label, sub) ->
                val tproxyUnimplemented = key == "tproxy"
                val checked = when (key) {
                    "mitm" -> o.mitm
                    "sysCa" -> o.sysCa
                    // v0.3.2 TPROXY 诚实护栏：iptables TPROXY 尚未实现，永远显示关闭
                    "tproxy" -> false
                    "pinBypass" -> o.pinBypass
                    else -> false
                }
                GlassRow(
                    title = if (tproxyUnimplemented) "$label（未实现）" else label,
                    sub = sub,
                    titleColor = if (isRoot && !tproxyUnimplemented) c.text else c.text3,
                    showDivider = index < Defaults.rootOptMeta.lastIndex,
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (tproxyUnimplemented) {
                                Tag(text = "未实现", kind = "muted")
                                Spacer(Modifier.width(6.dp))
                            }
                            QySwitch(
                                checked = checked,
                                enabled = isRoot && !tproxyUnimplemented,
                                onCheckedChange = { onSetRootOpt(key, it) },
                            )
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        InfoNote(
            if (isRoot) "Root 模式下可自由开关 MITM / 系统 CA / SSL Pinning 绕过等选项，配置会实时保存；连接时 mihomo 直开 /dev/tun。TPROXY 透明代理（iptables）尚未实现，已禁用：不会写入 tproxy-port，也不执行任何 iptables 规则，流量一律走 /dev/tun。"
            else "当前为免 Root 模式，以上选项已置灰；切换到 Root 后会主动请求 Root 授权（Magisk / KernelSU 弹窗）。"
        )

        SectionHeader(title = "Root 授权（su）")
        GlassGroup {
            GlassRow(
                title = "请求 Root 授权",
                sub = rootStatus?.detail ?: "主动执行 su -c id，弹出 Magisk / KernelSU 授权提示（最长等 30 秒）",
                showDivider = false,
                trailing = { TopActionButton(text = "授权", onClick = onCheckRoot) },
            )
        }
        Spacer(Modifier.height(6.dp))
        InfoNote("诚实说明：TPROXY 透明代理（iptables）尚未实现，Root 模式当前一律走 /dev/tun；SSL Pinning 严格的 App 仍需另行处理（如 frida / 定制模块），轻羽不承诺绕过所有 Pinning；系统 CA 自动挂载（/system/etc/security/cacerts 与 APEX Conscrypt）与 MITM 仅生成计划文本、不执行。")
    }
}

@Composable
private fun CapabilityRow(title: String, desc: String, current: Boolean) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                color = if (current) c.accent else c.text,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (current) {
                Spacer(Modifier.height(0.dp))
                Text(
                    text = "  · 当前",
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(text = desc, color = c.text2, fontSize = 12.5.sp, lineHeight = 18.sp)
    }
}
