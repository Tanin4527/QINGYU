package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

import androidx.compose.animation.animateContentSize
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
import androidx.compose.ui.platform.LocalContext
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
    // COPY-67：显示实际配置端口（通用设置），不显示运行时变量的过期默认值
    val configuredPort = state.general.wifiHttpPort.takeIf { it in 1..65535 }
        ?: state.general.wifiSocks5Port.takeIf { it in 1..65535 }
        ?: MihomoRuntime.DEFAULT_MIXED_PORT

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "运行模式", onBack = onBack)

        SectionHeader(title = "运行模式")
        SegmentedToggle(
            options = listOf("免 Root", "Root"),
            selectedIndex = if (isRoot) 1 else 0,
            onSelect = { onSetRunMode(if (it == 0) RunMode.VPN else RunMode.ROOT) },
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isRoot) "当前：Root 模式 · 不占用系统 VPN" else "当前：免 Root 模式 · 本机代理端口 $configuredPort · 不占用系统 VPN",
            color = c.text3,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 4.dp),
        )

        SectionHeader(title = "模式能力")
        GlassGroup(modifier = Modifier.animateContentSize()) {
            Column(modifier = Modifier.padding(14.dp)) {
                CapabilityRow(
                    title = "免 Root（默认）",
                    desc = "端口模式：不建立系统 VPN，也不占用 VPN 槽位。内核以应用进程提供本机代理端口 $configuredPort，需把 Wi-Fi 手动代理或应用自己的代理设置指向该端口才会走代理。移动数据不受 Wi-Fi 代理影响，很多应用也会忽略系统代理。此模式不包含 HTTPS 解密、系统证书与透明代理。",
                    current = !isRoot,
                )
                Spacer(Modifier.height(10.dp))
                CapabilityRow(
                    title = "Root",
                    desc = "以更高权限运行，不占用系统 VPN。默认由 mihomo 直开 /dev/tun 接管流量；也可开启 TPROXY 透明代理（IPv4，与 TUN 互斥，连接时下发 iptables 规则）。MITM HTTPS 解密、系统级 CA 与银行 / 支付绕过仍为规划中功能。",
                    current = isRoot,
                )
            }
        }

        SectionHeader(title = "Root 模式选项")
        GlassGroup(modifier = Modifier.animateContentSize()) {
            Defaults.rootOptMeta.forEachIndexed { index, (key, label, sub) ->
                // FEAT-193：TPROXY 已真接通，不再规划中；MITM / 系统 CA /
                // 银行绕过仍未实现（尚未实现），保持「规划中」徽标 + 禁用 + 灰字，
                // 开关视觉回左（不展示已保存的开启态，避免误以为已生效）。
                val planned = key in setOf("mitm", "sysCa", "pinBypass")
                val isTproxy = key == "tproxy"
                val rootGranted = rootStatus?.available == true
                // 无 Root 授权时 TPROXY 禁用并明示降级，不静默失败；
                // 已开启时允许关闭（清理规则不依赖授权状态展示）。
                val tproxyEnabled = isRoot && (rootGranted || o.tproxy)
                val checked = if (planned) {
                    false
                } else when (key) {
                    "mitm" -> o.mitm
                    "sysCa" -> o.sysCa
                    "tproxy" -> o.tproxy
                    "pinBypass" -> o.pinBypass
                    else -> false
                }
                GlassRow(
                    title = label,
                    sub = when {
                        isTproxy && !isRoot -> "仅 Root 模式可用；免 Root 请走本机代理端口模式"
                        isTproxy && !rootGranted && !o.tproxy ->
                            "未获得 Root 授权，已禁用：先点下方「授权」，或走 /dev/tun 直开 TUN"
                        isTproxy -> sub
                        planned -> "规划中：当前不可用 · $sub"
                        else -> "$sub · 暂仅保存配置"
                    },
                    titleColor = if (isRoot && !planned && (!isTproxy || tproxyEnabled)) c.text else c.text3,
                    showDivider = index < Defaults.rootOptMeta.lastIndex,
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (planned) {
                                Tag(text = "规划中", kind = "muted")
                                Spacer(Modifier.width(6.dp))
                            }
                            QySwitch(
                                checked = checked,
                                enabled = if (isTproxy) tproxyEnabled else isRoot && !planned,
                                onCheckedChange = { onSetRootOpt(key, it) },
                            )
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        InfoNote(
            if (isRoot) "TPROXY 与 /dev/tun 互斥：开启后连接时下发 iptables 规则接管 IPv4 流量，关闭或断开即清理；切换开关后需断开重连才切换接管路径。其余选项仍为规划中，开关已禁用。"
            else "当前为免 Root 模式，以上选项不可用；切换到 Root 后将请求 Root 授权。"
        )

        SectionHeader(title = "Root 授权")
        GlassGroup {
            GlassRow(
                title = "请求 Root 授权",
                sub = rootStatus?.detail ?: "点击后将弹出 Root 授权提示（最长等待 30 秒）",
                showDivider = false,
                trailing = { TopActionButton(text = "授权", onClick = onCheckRoot) },
            )
        }
        // FIX-197：授权被拒 / 超时且可能未弹窗时，给出当前包名与 UID 并引导
        // 手动开启（卸载重装后 UID 变化，旧授权记录对新 UID 不生效）。
        val failure = rootStatus?.failure
        if (rootStatus?.available == false &&
            (failure == RootManager.RootFailure.DENIED || failure == RootManager.RootFailure.TIMEOUT)
        ) {
            Spacer(Modifier.height(6.dp))
            InfoNote(
                "若未弹出授权窗口：当前包名 ${LocalContext.current.packageName}，UID ${android.os.Process.myUid()}。" +
                    "卸载重装后 UID 会变化，旧授权记录不生效（可删除旧条目）。" +
                    "请打开 Magisk → 超级用户，找到轻羽手动开启授权（KernelSU / APatch 在其超级用户 / 授权管理中开启），然后再点「授权」。",
            )
        }
        Spacer(Modifier.height(6.dp))
        InfoNote("说明：部分应用的证书校验无法绕过，轻羽不承诺适用于所有应用。")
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
