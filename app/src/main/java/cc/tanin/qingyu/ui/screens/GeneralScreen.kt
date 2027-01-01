package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

import androidx.compose.foundation.background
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.GeneralConfig
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.theme.LocalQyColors

private val GeneralInterfaceOptions = Defaults.interfaceModes.map { it.second }
private val GeneralInterfaceKeys = Defaults.interfaceModes.map { it.first }
private val GeneralIpOptions = Defaults.ipModes.map { Defaults.ipModeLabels[it] ?: it }
private val UdpFallbackOptions = listOf("直连", "拒绝")
private val UdpFallbackKeys = listOf("DIRECT", "REJECT")
private val DomainRejectOptions = listOf("DNS", "Request")
private val DnsRejectOptions = listOf("LOOPBACKIP", "NOANSWER", "NXDOMAIN")
private val TlsFingerprintKeys = Defaults.tlsFingerprints.map { it.first }
private val TlsFingerprintOptions = Defaults.tlsFingerprints.map { it.second }

/** 通用参数（[General]）：v0.2.2 起只保留 [General] 表单；Wi-Fi SSID 自动化已独立为「Wi-Fi 自动化」子页。 */
@Composable
fun GeneralScreen(
    state: AppState,
    onBack: () -> Unit,
    onSave: (GeneralConfig) -> Unit,
) {
    val c = LocalQyColors.current
    var draft by remember { mutableStateOf(state.general) }
    // 数字框用文本草稿：允许全删暂空再重输，失焦回退到上一个有效值，保存时统一校验。
    var testTimeoutText by remember { mutableStateOf(state.general.testTimeout.toString()) }
    var switchNodeText by remember { mutableStateOf(state.general.switchNodeAfterFailure.toString()) }
    var wifiHttpPortText by remember { mutableStateOf(state.general.wifiHttpPort.toString()) }
    var wifiSocks5PortText by remember { mutableStateOf(state.general.wifiSocks5Port.toString()) }
    var numberError by remember { mutableStateOf<String?>(null) }
    // APP-128：分应用代理入口（独立页内嵌打开，不碰 SettingsScreen / 导航图）。
    var showPerAppProxy by remember { mutableStateOf(false) }
    if (showPerAppProxy) {
        PerAppProxyScreen(onBack = { showPerAppProxy = false })
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(title = "通用参数", onBack = onBack)

        SectionHeader(title = "通用参数")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                InlineField(
                    value = draft.bypassTun,
                    onValueChange = { draft = draft.copy(bypassTun = it) },
                    label = "绕过代理",
                    placeholder = "10.0.0.0/8, 192.168.0.0/16",
                    singleLine = false,
                    minLines = 3,
                )
                RowDivider()
                InlineField(
                    value = draft.skipProxy,
                    onValueChange = { draft = draft.copy(skipProxy = it) },
                    label = "不走代理",
                    placeholder = "192.168.0.0/16, localhost, *.local",
                    singleLine = false,
                    minLines = 2,
                )
                RowDivider()
                InlineField(
                    value = draft.includeTun,
                    onValueChange = { draft = draft.copy(includeTun = it) },
                    label = "强制走代理",
                    placeholder = "可选",
                )
                RowDivider()
                InlineField(
                    value = draft.proxyTestUrl,
                    onValueChange = { draft = draft.copy(proxyTestUrl = it) },
                    label = "测速 URL（自定义）",
                )
                RowDivider()
                InlineField(
                    value = draft.internetTestUrl,
                    onValueChange = { draft = draft.copy(internetTestUrl = it) },
                    label = "连通性检测",
                )
                RowDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField(
                        value = testTimeoutText,
                        fallback = draft.testTimeout,
                        label = "测速超时（秒）",
                        modifier = Modifier.weight(1f),
                        onValueChange = { t ->
                            testTimeoutText = t
                            t.toIntOrNull()?.let { draft = draft.copy(testTimeout = it); numberError = null }
                        },
                    )
                    NumberField(
                        value = switchNodeText,
                        fallback = draft.switchNodeAfterFailure,
                        label = "失败切换次数",
                        modifier = Modifier.weight(1f),
                        onValueChange = { t ->
                            switchNodeText = t
                            t.toIntOrNull()?.let { draft = draft.copy(switchNodeAfterFailure = it); numberError = null }
                        },
                    )
                }
                RowDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField(
                        value = wifiHttpPortText,
                        fallback = draft.wifiHttpPort,
                        label = "局域网 HTTP 端口",
                        modifier = Modifier.weight(1f),
                        onValueChange = { t ->
                            wifiHttpPortText = t
                            t.toIntOrNull()?.let { draft = draft.copy(wifiHttpPort = it); numberError = null }
                        },
                    )
                    NumberField(
                        value = wifiSocks5PortText,
                        fallback = draft.wifiSocks5Port,
                        label = "局域网 SOCKS5 端口",
                        modifier = Modifier.weight(1f),
                        onValueChange = { t ->
                            wifiSocks5PortText = t
                            t.toIntOrNull()?.let { draft = draft.copy(wifiSocks5Port = it); numberError = null }
                        },
                    )
                }
                RowDivider()
                InlineField(
                    value = draft.disableUdpPorts,
                    onValueChange = { draft = draft.copy(disableUdpPorts = it) },
                    label = "禁止 UDP 端口",
                    placeholder = "443,80",
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "阻止 STUN 泄漏", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(text = "减少网页通话暴露真实 IP 的机会", color = c.text2, fontSize = 12.sp)
                    }
                    QySwitch(checked = draft.disableStun, onCheckedChange = { draft = draft.copy(disableStun = it) })
                }
                RowDivider()
                InlineField(
                    value = draft.hijackDns,
                    onValueChange = { draft = draft.copy(hijackDns = it) },
                    label = "DNS 接管目标",
                    placeholder = "*:53",
                )
            }
        }

        SectionHeader(title = "出站与 IP 栈")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                PickerRow(
                    label = "出站接口",
                    options = GeneralInterfaceOptions,
                    keys = GeneralInterfaceKeys,
                    selected = draft.interfaceMode,
                    onSelect = { draft = draft.copy(interfaceMode = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "IP 协议栈",
                    options = GeneralIpOptions,
                    keys = Defaults.ipModes,
                    selected = draft.ipMode,
                    onSelect = { draft = draft.copy(ipMode = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "IPv6 地址",
                    options = Defaults.ipv6Vifs,
                    keys = Defaults.ipv6Vifs,
                    selected = draft.ipv6Vif,
                    onSelect = { draft = draft.copy(ipv6Vif = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "节点不支持 UDP 时",
                    options = UdpFallbackOptions,
                    keys = UdpFallbackKeys,
                    selected = draft.udpFallbackMode,
                    onSelect = { draft = draft.copy(udpFallbackMode = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "域名拒绝方式",
                    options = DomainRejectOptions,
                    keys = DomainRejectOptions,
                    selected = draft.domainRejectMode,
                    onSelect = { draft = draft.copy(domainRejectMode = it) },
                )
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "DNS 拒绝回复",
                    options = DnsRejectOptions,
                    keys = DnsRejectOptions,
                    selected = draft.dnsRejectMode,
                    onSelect = { draft = draft.copy(dnsRejectMode = it) },
                )
            }
        }

        SectionHeader(title = "高级路由与嗅探")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "策略切换时关闭连接", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "开启后，切换策略会断开使用当前策略的连接，让新节点立即生效；否则旧连接将继续使用先前的策略直到自行断开。",
                            color = c.text2,
                            fontSize = 12.sp,
                        )
                    }
                    QySwitch(
                        checked = draft.closeConnOnSwitch,
                        onCheckedChange = { draft = draft.copy(closeConnOnSwitch = it) },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "SNI 辅助规则匹配（sniffer）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "开启后，当请求 Host 是 IP 时，会使用 TLS 证书中的 SNI 进行规则匹配，匹配不到规则时继续用 Host 匹配（运行时注入 sniffer）。",
                            color = c.text2,
                            fontSize = 12.sp,
                        )
                    }
                    QySwitch(
                        checked = draft.sniSniffing,
                        onCheckedChange = { draft = draft.copy(sniSniffing = it) },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "统一延迟（unified-delay）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "开启后，节点延迟测试会扣除握手等固定开销，各节点延迟更可比；保存后写入运行时配置，重新连接生效。",
                            color = c.text2,
                            fontSize = 12.sp,
                        )
                    }
                    QySwitch(
                        checked = draft.unifiedDelay,
                        onCheckedChange = { draft = draft.copy(unifiedDelay = it) },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "不作为默认路由", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (draft.tunAutoRoute) {
                                "关闭中：接管系统默认路由。开启后不将 TUN 设为系统默认路由，可解决部分局域网设备无法访问的问题；代价是一些流量不会进入 TUN。"
                            } else {
                                "已开启：不接管系统默认路由（部分流量不会进入 TUN）。"
                            },
                            color = c.text2,
                            fontSize = 12.sp,
                        )
                    }
                    QySwitch(
                        checked = !draft.tunAutoRoute,
                        onCheckedChange = { draft = draft.copy(tunAutoRoute = !it) },
                    )
                }
                Spacer(Modifier.height(12.dp))
                PickerRow(
                    label = "TLS Fingerprint（全局指纹）", // 写入 global-client-fingerprint
                    options = TlsFingerprintOptions,
                    keys = TlsFingerprintKeys,
                    selected = draft.globalFingerprint,
                    onSelect = { draft = draft.copy(globalFingerprint = it) },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "默认不写入（使用内核默认指纹）；节点自身的指纹设置优先于全局设置。",
                    color = c.text3,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                InlineField(
                    value = draft.geoIpUrl,
                    onValueChange = { draft = draft.copy(geoIpUrl = it.trim()) },
                    label = "GeoIP 数据库 URL（留空使用内置数据库）",
                    placeholder = "https://…/GeoLite2-Country.mmdb",
                )
                Spacer(Modifier.height(10.dp))
                InlineField(
                    value = draft.asnUrl,
                    onValueChange = { draft = draft.copy(asnUrl = it.trim()) },
                    label = "ASN 数据库 URL（留空使用内置数据库）",
                    placeholder = "https://…/GeoLite2-ASN.mmdb",
                )
                Spacer(Modifier.height(10.dp))
                InlineField(
                    value = draft.resourceParserUrl,
                    onValueChange = { draft = draft.copy(resourceParserUrl = it.trim()) },
                    label = "资源解析器 URL（Sub-Store 兼容）",
                    placeholder = "https://…/resource-parser.js",
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "填了数据库地址后，连接时会自动使用；资源解析器只保存地址，当前版本不会运行外部脚本。",
                    color = c.text3,
                    fontSize = 12.sp,
                )
            }
        }

        SectionHeader(title = "分应用代理")
        GlassGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(text = "分应用代理（黑白名单）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "关闭 / 绕过勾选 / 仅代理勾选三态，按已安装应用勾选，修改后重新连接生效。",
                    color = c.text2,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                QyButton(
                    text = "打开分应用代理",
                    onClick = { showPerAppProxy = true },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        numberError?.let { err ->
            Text(text = err, color = c.bad, fontSize = 12.5.sp)
            Spacer(Modifier.height(8.dp))
        }
        QyButton(
            text = "保存通用参数",
            onClick = {
                val timeout = testTimeoutText.toIntOrNull()
                val switchCount = switchNodeText.toIntOrNull()
                val httpPort = wifiHttpPortText.toIntOrNull()
                val socks5Port = wifiSocks5PortText.toIntOrNull()
                numberError = when {
                    timeout == null || timeout !in 1..120 -> "测速超时需为 1–120 秒，请修正后再保存。"
                    switchCount == null || switchCount !in 0..999 -> "失败切换次数需为 0–999，请修正后再保存。"
                    httpPort == null || httpPort !in 1..65535 -> "局域网 HTTP 端口需为 1–65535，请修正后再保存。"
                    socks5Port == null || socks5Port !in 1..65535 -> "局域网 SOCKS5 端口需为 1–65535，请修正后再保存。"
                    else -> null
                }
                if (numberError == null) {
                    onSave(
                        draft.copy(
                            testTimeout = timeout!!,
                            switchNodeAfterFailure = switchCount!!,
                            wifiHttpPort = httpPort!!,
                            wifiSocks5Port = socks5Port!!,
                        )
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        InfoNote("通用参数修改后在仪表盘重新连接内核生效。Wi-Fi 自动化在「设置 → 常用连接 → Wi-Fi 自动化」。")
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

/**
 * 数字输入框：文本草稿允许全删暂空（旧实现 value 直接绑定 Int，删空后 toIntOrNull 为 null 导致无法改写）。
 * 只接受数字；失焦时空值回退到上一个有效值 [fallback]，非空则去掉前导零；范围校验在保存时统一做。
 */
@Composable
private fun NumberField(
    value: String,
    fallback: Int,
    label: String,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    var wasFocused by remember { mutableStateOf(false) }
    InlineField(
        value = value,
        onValueChange = { onValueChange(it.filter { ch -> ch.isDigit() }.take(5)) },
        label = label,
        labelWidth = 72,
        placeholder = fallback.toString(),
        modifier = modifier.onFocusChanged { focusState ->
            if (focusState.isFocused) {
                wasFocused = true
            } else if (wasFocused) {
                wasFocused = false
                val parsed = value.toIntOrNull()
                onValueChange(if (parsed == null) fallback.toString() else parsed.toString())
            }
        },
    )
}

/** UI-178：无方框内联行——左标题、右值/内联输入，行间细分隔线（替代 OutlinedTextField 长方形边框）。 */
@Composable
private fun RowDivider() {
    val c = LocalQyColors.current
    Spacer(Modifier.height(6.dp))
    Box(modifier = Modifier.fillMaxWidth().height(0.5.dp).background(c.line))
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun InlineField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    placeholder: String = "",
    labelWidth: Int = 118,
) {
    val c = LocalQyColors.current
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, color = c.text, fontSize = 13.5.sp, modifier = Modifier.width(labelWidth.dp))
        TextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = if (placeholder.isNotEmpty()) {
                { Text(text = placeholder, color = c.text3, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth()) }
            } else null,
            modifier = Modifier.weight(1f),
            singleLine = singleLine,
            minLines = minLines,
            textStyle = TextStyle(fontSize = 14.sp, color = c.text, textAlign = TextAlign.End),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                cursorColor = c.accent,
            ),
        )
    }
}
