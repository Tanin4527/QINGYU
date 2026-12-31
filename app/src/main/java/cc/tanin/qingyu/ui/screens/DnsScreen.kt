package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import cc.tanin.qingyu.core.model.DnsConfig
import cc.tanin.qingyu.core.model.HostMapEntry
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.SegmentedToggle
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.theme.LocalQyColors

private val SplitListRegex = Regex("[,，\\n]+")
private val DnsModeOptions = listOf("Fake-IP", "Redir-Host")
private val HostmapDialogTypes = listOf("ip", "ip2ip", "alias", "dns", "ipmode")

private fun splitList(text: String): List<String> =
    text.split(SplitListRegex).map { it.trim() }.filter { it.isNotEmpty() }

@Composable
fun DnsScreen(
    state: AppState,
    onBack: () -> Unit,
    onSave: (DnsConfig) -> Unit,
    onAddHostmap: (String, String, String, Boolean) -> Unit,
    onDeleteHostmap: (String) -> Unit,
) {
    val c = LocalQyColors.current

    var mode by remember { mutableStateOf(state.dns.mode) }
    var dnsServerText by remember { mutableStateOf(state.dns.dnsServer.joinToString(", ")) }
    var dohServerText by remember { mutableStateOf(state.dns.dohServer.joinToString("\n")) }
    var doqServerText by remember { mutableStateOf(state.dns.doqServer.joinToString("\n")) }
    var doh3ServerText by remember { mutableStateOf(state.dns.doh3Server.joinToString("\n")) }
    var realIpText by remember { mutableStateOf(state.dns.realIp) }
    var fallback by remember { mutableStateOf(state.dns.fallback) }
    var policyText by remember { mutableStateOf(state.dns.policy) }

    var showAddHm by remember { mutableStateOf(false) }
    var pendingDeleteHm by remember { mutableStateOf<HostMapEntry?>(null) }
    // v0.2.2：DNS 服务器 / Host Map 映射 同页两段标签
    var tab by remember { mutableStateOf(0) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            Column {
                QyTopBar(title = "DNS 与 Host Map", onBack = onBack)
                SegmentedToggle(
                    options = listOf("DNS 服务器", "Host Map 映射"),
                    selectedIndex = tab,
                    onSelect = { tab = it },
                )
            }
        }
        if (tab == 0) {
            item(key = "dns_header", contentType = "header") {
                Column {
                    Spacer(Modifier.height(6.dp))
                    SectionHeader(title = "DNS 服务器")
                }
            }
        item(key = "dns_form", contentType = "form") {
            GlassGroup {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(text = "增强模式", color = c.text2, fontSize = 12.5.sp)
                    Spacer(Modifier.height(6.dp))
                    SegmentedToggle(
                        options = DnsModeOptions,
                        selectedIndex = if (mode == "redir-host") 1 else 0,
                        onSelect = { mode = if (it == 0) "fake-ip" else "redir-host" },
                    )
                    Spacer(Modifier.height(12.dp))
                    QyField(
                        value = dnsServerText,
                        onValueChange = { dnsServerText = it },
                        label = "普通 DNS 服务器（UDP，逗号分隔）",
                        placeholder = "223.5.5.5, 119.29.29.29",
                    )
                    Spacer(Modifier.height(10.dp))
                    QyField(
                        value = dohServerText,
                        onValueChange = { dohServerText = it },
                        label = "加密 DNS · DoH（每行一条）",
                        placeholder = "https://dns.alidns.com/dns-query",
                        singleLine = false,
                        minLines = 2,
                    )
                    Spacer(Modifier.height(10.dp))
                    QyField(
                        value = doqServerText,
                        onValueChange = { doqServerText = it },
                        label = "加密 DNS · DoQ（每行一条）",
                        placeholder = "quic://dns.adguard-dns.com:853",
                        singleLine = false,
                        minLines = 1,
                    )
                    Spacer(Modifier.height(10.dp))
                    QyField(
                        value = doh3ServerText,
                        onValueChange = { doh3ServerText = it },
                        label = "加密 DNS · DoH3（每行一条）",
                        placeholder = "h3://dns.google/dns-query",
                        singleLine = false,
                        minLines = 1,
                    )
                    Spacer(Modifier.height(10.dp))
                    QyField(
                        value = realIpText,
                        onValueChange = { realIpText = it },
                        label = "不走 Fake-IP 的域名（逗号分隔）",
                        placeholder = "*.apple.com, *.icloud.com",
                    )
                    Spacer(Modifier.height(10.dp))
                    QyField(
                        value = policyText,
                        onValueChange = { policyText = it },
                        label = "按域名分流 DNS（每行：域名 → 上游）",
                        placeholder = "openai.com → https://cloudflare-dns.com/dns-query",
                        singleLine = false,
                        minLines = 2,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "加密 DNS 失败回落普通 DNS", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(text = "加密 DNS 不可用时改用普通 DNS 解析", color = c.text2, fontSize = 12.sp)
                        }
                        QySwitch(checked = fallback, onCheckedChange = { fallback = it })
                    }
                    Spacer(Modifier.height(12.dp))
                    QyButton(
                        text = "保存 DNS 设置",
                        onClick = {
                            onSave(
                                DnsConfig(
                                    mode = mode,
                                    dnsServer = splitList(dnsServerText),
                                    dohServer = splitList(dohServerText),
                                    doqServer = splitList(doqServerText),
                                    doh3Server = splitList(doh3ServerText),
                                    realIp = realIpText.trim(),
                                    fallback = fallback,
                                    policy = policyText.trim(),
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        item(key = "dns_summary", contentType = "footer") {
            Column {
                Spacer(Modifier.height(6.dp))
                GlassGroup {
                    GlassRow(
                        title = "当前 DNS 摘要",
                        sub = "${if (state.dns.mode == "fake-ip") "Fake-IP" else "Redir-Host"} · ${state.dns.dnsServer.size} 个 UDP · " +
                            "${state.dns.dohServer.size} 个 DoH · ${state.dns.doqServer.size} 个 DoQ · ${state.dns.doh3Server.size} 个 DoH3",
                        showDivider = false,
                    )
                }
                Spacer(Modifier.height(6.dp))
                InfoNote("修改 DNS 后在仪表盘重新连接内核生效；Host Map 的 ip / ip2ip 类型会写入内核配置。")
            }
        }
        } else {
        item(key = "hostmap_header", contentType = "header") {
            Column {
                Spacer(Modifier.height(6.dp))
                SectionHeader(
                    title = "Host Map（DNS 映射）· ${state.hostmap.size} 条",
                    actionText = "+ 映射",
                    onAction = { showAddHm = true },
                )
            }
        }
        if (state.hostmap.isEmpty()) {
            item(key = "hostmap_empty", contentType = "form") {
                GlassGroup { EmptyState("暂无 Host Map 映射") }
            }
        } else {
            itemsIndexed(
                items = state.hostmap,
                key = { _, entry -> "hostmap_${entry.id}" },
                contentType = { _, _ -> "hostmap" },
            ) { index, entry ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassGroupItem(index, state.hostmap.size, c),
                ) {
                    HostmapRow(entry = entry, onDelete = { pendingDeleteHm = entry })
                }
            }
        }
        item(key = "hostmap_note", contentType = "footer") {
            Column {
                Spacer(Modifier.height(6.dp))
                InfoNote("ip / ip2ip 类型会写入内核配置的 hosts；其余类型以注释形式保留。IP → IP 映射也会在「路由命中测试」里生效。")
                Spacer(Modifier.height(8.dp))
            }
        }
        }
    }

    if (showAddHm) {
        AddHostmapDialog(
            onDismiss = { showAddHm = false },
            onConfirm = { type, key, value, useInProxy ->
                onAddHostmap(type, key, value, useInProxy)
                showAddHm = false
            },
        )
    }

    pendingDeleteHm?.let { entry ->
        ConfirmDialog(
            title = "删除映射",
            message = "确定删除「${entry.key} → ${entry.value}」？",
            onConfirm = { onDeleteHostmap(entry.id) },
            onDismiss = { pendingDeleteHm = null },
        )
    }
}

@Composable
private fun HostmapRow(entry: HostMapEntry, onDelete: () -> Unit) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = entry.key,
                        color = c.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (entry.type != "ip" && entry.type != "ip2ip") {
                        Spacer(Modifier.width(6.dp))
                        Tag(text = "示例 / 规划中", kind = "warn")
                    }
                    if (entry.useInProxy) {
                        Spacer(Modifier.width(6.dp))
                        Tag(text = "use-in-proxy", kind = "sub")
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${Defaults.hostmapTypes[entry.type] ?: entry.type} · ${entry.value}",
                    color = c.text2,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // UI-91：内容区与删除 × 区隔 ≥16dp（删除另有确认弹窗）
            Spacer(Modifier.width(16.dp))
            Text(
                text = "✕",
                color = c.bad,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onDelete() }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun AddHostmapDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, Boolean) -> Unit,
) {
    val c = LocalQyColors.current
    var type by remember { mutableStateOf("ip") }
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var useInProxy by remember { mutableStateOf(false) }

    val keyHint = when (type) {
        "ip2ip" -> "198.51.100.10"
        "dns" -> "example.com 或 ssid:Office WiFi"
        "ipmode" -> "example.com"
        else -> "example.com"
    }
    val valueHint = when (type) {
        "ip" -> "192.0.2.10"
        "ip2ip" -> "192.0.2.20"
        "alias" -> "origin.example.net"
        "dns" -> "https://dns.alidns.com/dns-query 或 system"
        else -> "prefer-v4 / dual / …"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "新增 Host Map 映射", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(text = "映射类型", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HostmapDialogTypes.forEach { t ->
                        PillChip(
                            text = Defaults.hostmapTypes[t] ?: t,
                            selected = type == t,
                            onClick = {
                                type = t
                                useInProxy = false
                            },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                QyField(value = key, onValueChange = { key = it }, label = "键（域名 / IP / SSID）", placeholder = keyHint)
                Spacer(Modifier.height(10.dp))
                QyField(value = value, onValueChange = { value = it }, label = "值", placeholder = valueHint)
                if (type == "ip" || type == "ip2ip" || type == "alias") {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = "use-in-proxy（代理连接内也使用映射）", color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        QySwitch(checked = useInProxy, onCheckedChange = { useInProxy = it })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(type, key, value, useInProxy) }) {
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
