package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
        QyTopBar(title = "Root 与 MITM 选项", onBack = onBack)

        SegmentedToggle(
            options = listOf("免 Root", "Root"),
            selectedIndex = if (isRoot) 1 else 0,
            onSelect = { onSetRunMode(if (it == 0) RunMode.VPN else RunMode.ROOT) },
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isRoot) "当前：Root 模式（Magisk / KernelSU）" else "当前：免 Root 模式（VpnService）",
            color = c.text3,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 4.dp),
        )

        SectionHeader(title = "模式能力")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                CapabilityRow(
                    title = "免 Root（默认）",
                    desc = "VpnService + mihomo 内核；支持策略分流、规则集、节点 / 链式代理 / 订阅、DNS / Host Map、分应用代理、Cron 与面板脚本。不含 MITM、系统级 CA 与 TPROXY；改包脚本与 Rewrite 仅保存配置不生效。",
                    current = !isRoot,
                )
                Spacer(Modifier.height(10.dp))
                CapabilityRow(
                    title = "Root（Magisk / KernelSU）",
                    desc = "同一 mihomo 内核，可选 TPROXY 透明代理（不占用 VPN 图标）；解锁系统级 CA 自动挂载、本地 MITM 代理层 + QuickJS 改包脚本 / Rewrite；银行与支付类 App 默认绕过 MITM。",
                    current = isRoot,
                )
            }
        }

        SectionHeader(title = "Root 模式选项")
        GlassGroup {
            Defaults.rootOptMeta.forEachIndexed { index, (key, label, sub) ->
                val checked = when (key) {
                    "mitm" -> o.mitm
                    "sysCa" -> o.sysCa
                    "tproxy" -> o.tproxy
                    "pinBypass" -> o.pinBypass
                    else -> false
                }
                GlassRow(
                    title = label,
                    sub = sub,
                    titleColor = if (isRoot) c.text else c.text3,
                    showDivider = index < Defaults.rootOptMeta.lastIndex,
                    trailing = {
                        QySwitch(
                            checked = checked,
                            enabled = isRoot,
                            onCheckedChange = { onSetRootOpt(key, it) },
                        )
                    },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        InfoNote(
            if (isRoot) "Root 模式下可自由开关以上选项，配置会实时保存；真正的 CA 挂载、MITM 与 TPROXY 规则在真机检测到 su 可用后生效。"
            else "当前为免 Root 模式，以上选项已置灰；切换到 Root 后可配置。"
        )

        SectionHeader(title = "su 检测")
        GlassGroup {
            GlassRow(
                title = "检测 Root（su）",
                sub = rootStatus?.detail ?: "只读检测 Magisk / KernelSU 的 su 是否可用",
                showDivider = false,
                trailing = { TopActionButton(text = "检测", onClick = onCheckRoot) },
            )
        }
        Spacer(Modifier.height(6.dp))
        InfoNote("诚实说明：SSL Pinning 严格的 App 仍需另行处理（如 frida / 定制模块），轻羽不承诺绕过所有 Pinning；系统 CA 会同时挂载到 /system/etc/security/cacerts 与 APEX Conscrypt 目录。")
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
