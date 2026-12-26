package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.GeneralConfig
import cc.tanin.qingyu.core.model.SsidTrigger
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.theme.LocalQyColors

@Composable
fun GeneralScreen(
    state: AppState,
    onBack: () -> Unit,
    onSave: (GeneralConfig) -> Unit,
    onSetSsidTrigger: (SsidTrigger) -> Unit,
    onAddSsid: (String, String) -> Unit,
    onToggleSsid: (String) -> Unit,
    onDeleteSsid: (String) -> Unit,
) {
    val c = LocalQyColors.current
    var draft by remember { mutableStateOf(state.general) }
    var showAddSsid by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "通用参数 · SSID 自动化", onBack = onBack)

        SectionHeader(title = "[General] 通用参数")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                QyField(
                    value = draft.bypassTun,
                    onValueChange = { draft = draft.copy(bypassTun = it) },
                    label = "bypass-tun（绕过 TUN 的网段 / 域名）",
                    placeholder = "10.0.0.0/8, 192.168.0.0/16",
                    singleLine = false,
                    minLines = 3,
                )
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = draft.skipProxy,
                    onValueChange = { draft = draft.copy(skipProxy = it) },
                    label = "skip-proxy",
                    placeholder = "192.168.0.0/16, localhost, *.local",
                    singleLine = false,
                    minLines = 2,
                )
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = draft.includeTun,
                    onValueChange = { draft = draft.copy(includeTun = it) },
                    label = "include-tun（强制进入 TUN 的 IPv4 CIDR）",
                    placeholder = "可选",
                )
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = draft.proxyTestUrl,
                    onValueChange = { draft = draft.copy(proxyTestUrl = it) },
                    label = "proxy-test-url（节点测速地址）",
                )
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = draft.internetTestUrl,
                    onValueChange = { draft = draft.copy(internetTestUrl = it) },
                    label = "internet-test-url（网络可用性检测）",
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QyField(
                        value = draft.testTimeout.toString(),
                        onValueChange = { t -> t.toIntOrNull()?.let { draft = draft.copy(testTimeout = it) } },
                        label = "test-timeout（秒）",
                        modifier = Modifier.weight(1f),
                    )
                    QyField(
                        value = draft.switchNodeAfterFailure.toString(),
                        onValueChange = { t -> t.toIntOrNull()?.let { draft = draft.copy(switchNodeAfterFailure = it) } },
                        label = "失败切换次数（已弃用）",
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QyField(
                        value = draft.wifiHttpPort.toString(),
                        onValueChange = { t -> t.toIntOrNull()?.let { draft = draft.copy(wifiHttpPort = it) } },
                        label = "局域网 HTTP 端口",
                        modifier = Modifier.weight(1f),
                    )
                    QyField(
                        value = draft.wifiSocks5Port.toString(),
                        onValueChange = { t -> t.toIntOrNull()?.let { draft = draft.copy(wifiSocks5Port = it) } },
                        label = "局域网 SOCKS5 端口",
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = draft.disableUdpPorts,
                    onValueChange = { draft = draft.copy(disableUdpPorts = it) },
                    label = "disable-udp-ports（禁止 UDP 的端口，逗号分隔）",
                    placeholder = "443,80",
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "disable-stun（禁止 STUN UDP）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(text = "减少 WebRTC IP 泄漏，写入 DST-PORT,3478,REJECT", color = c.text2, fontSize = 12.sp)
                    }
                    QySwitch(checked = draft.disableStun, onCheckedChange = { draft = draft.copy(disableStun = it) })
                }
                Spacer(Modifier.height(10.dp))
                QyField(
                    value = draft.hijackDns,
                    onValueChange = { draft = draft.copy(hijackDns = it) },
                    label = "hijack-dns（劫持的 UDP DNS 目标）",
                    placeholder = "*:53",
                )
            }
        }

        SectionHeader(title = "出站与 IP 栈")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                PickerRow(
                    label = "interface-mode（出站接口）",
                    options = Defaults.interfaceModes.map { it.second },
                    keys = Defaults.interfaceModes.map { it.first },
                    selected = draft.interfaceMode,
                    onSelect = { draft = draft.copy(interfaceMode = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "ip-mode（IP 栈）",
                    options = Defaults.ipModes.map { Defaults.ipModeLabels[it] ?: it },
                    keys = Defaults.ipModes,
                    selected = draft.ipMode,
                    onSelect = { draft = draft.copy(ipMode = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "ipv6-vif（TUN 是否配置 IPv6 地址）",
                    options = Defaults.ipv6Vifs,
                    keys = Defaults.ipv6Vifs,
                    selected = draft.ipv6Vif,
                    onSelect = { draft = draft.copy(ipv6Vif = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "udp-fallback-mode（节点不支持 UDP 时）",
                    options = listOf("直连", "拒绝"),
                    keys = listOf("DIRECT", "REJECT"),
                    selected = draft.udpFallbackMode,
                    onSelect = { draft = draft.copy(udpFallbackMode = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "domain-reject-mode（域名拒绝阶段）",
                    options = listOf("DNS", "Request"),
                    keys = listOf("DNS", "Request"),
                    selected = draft.domainRejectMode,
                    onSelect = { draft = draft.copy(domainRejectMode = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "dns-reject-mode（DNS 拒绝响应）",
                    options = listOf("LOOPBACKIP", "NOANSWER", "NXDOMAIN"),
                    keys = listOf("LOOPBACKIP", "NOANSWER", "NXDOMAIN"),
                    selected = draft.dnsRejectMode,
                    onSelect = { draft = draft.copy(dnsRejectMode = it) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        QyButton(
            text = "保存通用参数",
            onClick = { onSave(draft) },
            modifier = Modifier.fillMaxWidth(),
        )

        SectionHeader(
            title = "Wi-Fi SSID 自动化",
            actionText = "+ Wi-Fi 规则",
            onAction = { showAddSsid = true },
        )
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                PickerRow(
                    label = "默认网络（default）",
                    options = listOf("自动分流", "全局代理", "全局直连"),
                    keys = listOf("rule", "global", "direct"),
                    selected = state.ssidTrigger.default,
                    onSelect = { onSetSsidTrigger(state.ssidTrigger.copy(default = it)) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "蜂窝网络（cellular）",
                    options = listOf("自动分流", "全局代理", "全局直连"),
                    keys = listOf("rule", "global", "direct"),
                    selected = state.ssidTrigger.cellular,
                    onSelect = { onSetSsidTrigger(state.ssidTrigger.copy(cellular = it)) },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        GlassGroup {
            if (state.ssids.isEmpty()) {
                EmptyState("暂无 Wi-Fi 规则，点「+ Wi-Fi 规则」添加")
            } else {
                state.ssids.forEachIndexed { index, rule ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 15.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rule.ssid,
                                color = c.text,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "切到 · ${Defaults.modeLabels[rule.mode] ?: rule.mode}",
                                color = c.text2,
                                fontSize = 12.sp,
                            )
                        }
                        if (!rule.on) {
                            Tag(text = "停用", kind = "muted")
                            Spacer(Modifier.height(0.dp))
                        }
                        QySwitch(checked = rule.on, onCheckedChange = { onToggleSsid(rule.id) })
                        Text(
                            text = "✕",
                            color = c.bad,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onDeleteSsid(rule.id) }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                        )
                    }
                    if (index < state.ssids.lastIndex) HorizontalDivider(thickness = 0.5.dp, color = c.line)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        InfoNote("按当前 Wi-Fi SSID 切换分流模式由 App 侧用 ConnectivityManager / WifiManager 实现（真机阶段接入）。停用的 Wi-Fi 规则不会写入 ssid-trigger。")
    }

    if (showAddSsid) {
        AddSsidDialog(
            onDismiss = { showAddSsid = false },
            onConfirm = { ssid, mode ->
                onAddSsid(ssid, mode)
                showAddSsid = false
            },
        )
    }
}

@Composable
private fun PickerRow(
    label: String,
    options: List<String>,
    keys: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, color = c.text2, fontSize = 12.5.sp)
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEachIndexed { i, opt ->
                PillChip(text = opt, selected = selected == keys[i], onClick = { onSelect(keys[i]) })
            }
        }
    }
}

@Composable
private fun AddSsidDialog(onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    val c = LocalQyColors.current
    var ssid by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("direct") }
    val modes = listOf("direct", "rule", "global")

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "添加 Wi-Fi 规则", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                QyField(value = ssid, onValueChange = { ssid = it }, label = "Wi-Fi SSID 名称", placeholder = "如：Home_5G")
                Spacer(Modifier.height(10.dp))
                Text(text = "切到模式", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    modes.forEach { m ->
                        PillChip(text = Defaults.modeLabels[m] ?: m, selected = mode == m, onClick = { mode = m })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(ssid, mode) }) {
                Text(text = "添加", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}
