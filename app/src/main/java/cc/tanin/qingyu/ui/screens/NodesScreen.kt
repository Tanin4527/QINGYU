package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.SubItem
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.LatencyBadge
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyProgress
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.theme.LocalQyColors

@Composable
fun NodesScreen(
    state: AppState,
    onRefreshSubs: () -> Unit,
    onAddSub: (String, String, String, Double, Double, String) -> Unit,
    onDeleteSub: (String) -> Unit,
    onGoUriImport: () -> Unit,
    onGoYaml: () -> Unit,
    onToggleFilter: (String) -> Unit,
    onToggleChain: (String) -> Unit,
    onAddNode: (NodeItem) -> Unit,
    onUpdateNode: (NodeItem) -> Unit,
    onDeleteNode: (String) -> Unit,
    onTestLatency: (String) -> Unit,
    onTestAll: () -> Unit,
) {
    val c = LocalQyColors.current
    var search by remember { mutableStateOf("") }
    var sortByLatency by remember { mutableStateOf(false) }
    var showAddSub by remember { mutableStateOf(false) }
    var showAddNode by remember { mutableStateOf(false) }
    var editingNode by remember { mutableStateOf<NodeItem?>(null) }
    var pendingDeleteNode by remember { mutableStateOf<NodeItem?>(null) }
    var pendingDeleteSub by remember { mutableStateOf<SubItem?>(null) }
    var showFilters by remember { mutableStateOf(false) }
    var showChains by remember { mutableStateOf(false) }

    val q = search.trim().lowercase()
    fun matches(n: NodeItem): Boolean =
        q.isEmpty() || n.name.lowercase().contains(q) || n.code.lowercase().contains(q) ||
            n.proto.lowercase().contains(q) || n.host.lowercase().contains(q)

    val localNodes = state.nodes.filter { it.source == "local" && matches(it) }
        .let { list -> if (sortByLatency) list.sortedBy { it.ms } else list }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        QyTopBar(
            title = "节点",
            actions = {
                TopActionButton(text = "全部更新", onClick = onRefreshSubs)
                Spacer(Modifier.width(8.dp))
                TopActionButton(text = "+ 订阅", onClick = { showAddSub = true }, primary = true)
            },
        )

        // 快速入口：节点筛选 / 链式代理
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickTile(
                title = "节点筛选",
                value = "${state.filters.count { it.on }}/${state.filters.size} ›",
                modifier = Modifier.weight(1f),
                onClick = { showFilters = true },
            )
            QuickTile(
                title = "链式代理",
                value = "${state.chains.count { it.on }}/${state.chains.size} ›",
                modifier = Modifier.weight(1f),
                onClick = { showChains = true },
            )
        }
        Spacer(Modifier.height(12.dp))

        // 搜索 / 排序 / 测速
        Row(verticalAlignment = Alignment.CenterVertically) {
            QyField(
                value = search,
                onValueChange = { search = it },
                label = "搜索节点 / 地区 / 协议",
                placeholder = "如 HK、Hysteria2",
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            TopActionButton(
                text = if (sortByLatency) "延迟↑" else "默认排序",
                onClick = { sortByLatency = !sortByLatency },
            )
            Spacer(Modifier.width(8.dp))
            TopActionButton(text = "测速", onClick = onTestAll, primary = false)
        }
        Spacer(Modifier.height(12.dp))

        // ---------------------------------------------------- 订阅节点
        SectionHeader(title = "订阅节点", actionText = "${state.subs.size} 个订阅")
        if (state.subs.isEmpty()) {
            GlassGroup { EmptyState("暂无订阅，点右上角「+ 订阅」添加") }
        }
        state.subs.forEach { sub ->
            val subNodes = state.nodes.filter { it.source == "sub" && it.subId == sub.id && matches(it) }
                .let { list -> if (sortByLatency) list.sortedBy { it.ms } else list }
            SubCard(
                sub = sub,
                nodes = subNodes,
                totalNodeCount = state.nodes.count { it.source == "sub" && it.subId == sub.id },
                searchActive = q.isNotEmpty(),
                onDelete = { pendingDeleteSub = sub },
                onEditNode = { editingNode = it },
                onTestLatency = onTestLatency,
            )
            Spacer(Modifier.height(10.dp))
        }

        // ---------------------------------------------------- 本地节点
        SectionHeader(
            title = "本地节点 · ${state.nodes.count { it.source == "local" }} 个",
            actionText = "粘贴 URI",
            onAction = onGoUriImport,
        )
        // 额外的 "+ 节点" 入口行
        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.End) {
            TopActionButton(text = "+ 节点", onClick = { showAddNode = true }, primary = true)
        }
        GlassGroup {
            if (localNodes.isEmpty()) {
                EmptyState(if (q.isNotEmpty()) "没有匹配的本地节点" else "暂无本地节点，点「粘贴 URI」或「+ 节点」添加")
            } else {
                localNodes.forEachIndexed { index, node ->
                    NodeRow(
                        state = state,
                        node = node,
                        showDivider = index < localNodes.lastIndex,
                        sourceKind = "local",
                        onEdit = { editingNode = node },
                        onTest = { onTestLatency(node.id) },
                        onDelete = { pendingDeleteNode = node },
                    )
                }
            }
        }

        // ---------------------------------------------------- 配置导出
        SectionHeader(title = "配置导出")
        GlassGroup {
            GlassRow(
                title = "mihomo YAML 配置",
                sub = "实时预览、复制并导出 .yaml 备份",
                showChevron = true,
                showDivider = false,
                onClick = onGoYaml,
            )
        }
        Spacer(Modifier.height(8.dp))
        InfoNote("测速在内核接入前为按地区估算的本地数值，不代表真实延迟；订阅更新通过 OkHttp 拉取真实链接。")
    }

    if (showAddSub) {
        AddSubDialog(
            onDismiss = { showAddSub = false },
            onConfirm = { name, url, interval, used, total, expire ->
                onAddSub(name, url, interval, used, total, expire)
                showAddSub = false
            },
        )
    }

    if (showAddNode) {
        NodeEditDialog(
            initial = null,
            onDismiss = { showAddNode = false },
            onSave = { node ->
                onAddNode(node)
                showAddNode = false
            },
        )
    }

    editingNode?.let { node ->
        NodeEditDialog(
            initial = node,
            onDismiss = { editingNode = null },
            onSave = { updated ->
                onUpdateNode(updated)
                editingNode = null
            },
        )
    }

    pendingDeleteNode?.let { node ->
        ConfirmDialog(
            title = "删除节点",
            message = "确定删除「${node.name}」？会同步从策略组、链路、筛选与规则目标中移除。",
            onConfirm = { onDeleteNode(node.id) },
            onDismiss = { pendingDeleteNode = null },
        )
    }

    pendingDeleteSub?.let { sub ->
        ConfirmDialog(
            title = "删除订阅",
            message = "确定删除「${sub.name}」及其全部订阅节点？",
            onConfirm = { onDeleteSub(sub.id) },
            onDismiss = { pendingDeleteSub = null },
        )
    }

    if (showFilters) {
        FilterChainDialog(
            state = state,
            mode = "filters",
            onToggleFilter = onToggleFilter,
            onToggleChain = onToggleChain,
            onDismiss = { showFilters = false },
        )
    }
    if (showChains) {
        FilterChainDialog(
            state = state,
            mode = "chains",
            onToggleFilter = onToggleFilter,
            onToggleChain = onToggleChain,
            onDismiss = { showChains = false },
        )
    }
}

@Composable
private fun QuickTile(title: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalQyColors.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(c.surface)
            .border(0.5.dp, c.line, shape)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, color = c.text2, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(text = value, color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SubCard(
    sub: SubItem,
    nodes: List<NodeItem>,
    totalNodeCount: Int,
    searchActive: Boolean,
    onDelete: () -> Unit,
    onEditNode: (NodeItem) -> Unit,
    onTestLatency: (String) -> Unit,
) {
    val c = LocalQyColors.current
    GlassGroup {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = sub.name,
                            color = c.text,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (sub.active) {
                            Spacer(Modifier.width(6.dp))
                            Tag(text = "当前", kind = "sub")
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = sub.url,
                        color = c.text3,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "✕",
                    color = c.bad,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onDelete() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            QyProgress(fraction = (sub.usedGb / sub.totalGb.coerceAtLeast(1.0)).toFloat())
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "已用 ${"%.1f".format(sub.usedGb)} / ${"%.0f".format(sub.totalGb)} GB",
                    color = c.text2,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "到期 ${sub.expire.ifBlank { "—" }}",
                    color = c.text2,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "自动更新 · ${sub.interval} · $totalNodeCount 个节点" + if (searchActive) "（匹配 ${nodes.size} 个）" else "",
                color = c.text3,
                fontSize = 11.5.sp,
            )
            if (nodes.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(thickness = 0.5.dp, color = c.line)
                nodes.forEachIndexed { index, node ->
                    NodeRow(
                        state = null,
                        node = node,
                        showDivider = index < nodes.lastIndex,
                        sourceKind = "sub",
                        onEdit = { onEditNode(node) },
                        onTest = { onTestLatency(node.id) },
                        onDelete = null,
                    )
                }
            }
        }
    }
}

@Composable
private fun NodeRow(
    state: AppState?,
    node: NodeItem,
    showDivider: Boolean,
    sourceKind: String,
    onEdit: () -> Unit,
    onTest: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val c = LocalQyColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onEdit() }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = node.name,
                        color = c.text,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    Tag(text = if (sourceKind == "sub") "订阅" else "本地", kind = if (sourceKind == "sub") "sub" else "local")
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${node.code} · ${node.proto} · ${node.host}",
                    color = c.text2,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            LatencyBadge(ms = node.ms, onClick = onTest)
            if (onDelete != null) {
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
        if (showDivider) HorizontalDivider(thickness = 0.5.dp, color = c.line)
    }
}

@Composable
private fun AddSubDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, Double, Double, String) -> Unit,
) {
    val c = LocalQyColors.current
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var interval by remember { mutableStateOf("24h") }
    var used by remember { mutableStateOf("0") }
    var total by remember { mutableStateOf("100") }
    var expire by remember { mutableStateOf("2027-06-01") }
    val intervals = listOf("6h", "12h", "24h", "手动")

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = "添加订阅", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                QyField(value = name, onValueChange = { name = it }, label = "订阅名称", placeholder = "如：备用机场")
                Spacer(Modifier.height(10.dp))
                QyField(value = url, onValueChange = { url = it }, label = "订阅链接（mihomo YAML / Loon 订阅）", placeholder = "https://...")
                Spacer(Modifier.height(10.dp))
                Text(text = "自动更新周期", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    intervals.forEach { i -> PillChip(text = i, selected = interval == i, onClick = { interval = i }) }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QyField(value = used, onValueChange = { used = it }, label = "已用流量（GB）", modifier = Modifier.weight(1f))
                    QyField(value = total, onValueChange = { total = it }, label = "总流量（GB）", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                QyField(value = expire, onValueChange = { expire = it }, label = "到期日期", placeholder = "YYYY-MM-DD")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(
                    name, url, interval,
                    used.toDoubleOrNull() ?: 0.0,
                    total.toDoubleOrNull() ?: 100.0,
                    expire,
                )
            }) {
                Text(text = "添加并设为当前", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
private fun NodeEditDialog(
    initial: NodeItem?,
    onDismiss: () -> Unit,
    onSave: (NodeItem) -> Unit,
) {
    val c = LocalQyColors.current
    val base = initial ?: NodeItem(id = "", code = "UR", name = "", proto = "VLESS", host = "")
    var name by remember { mutableStateOf(base.name) }
    var host by remember { mutableStateOf(if (base.host == "node.example.com:443") "" else base.host) }
    var proto by remember { mutableStateOf(base.proto) }
    var sni by remember { mutableStateOf(base.sni) }
    var alpn by remember { mutableStateOf(base.alpn) }
    var mport by remember { mutableStateOf(base.mport) }
    var hop by remember { mutableStateOf(base.hopInterval) }
    var pin by remember { mutableStateOf(base.pinSHA256) }
    var udp by remember { mutableStateOf(base.udp) }
    var skipCert by remember { mutableStateOf(base.skipCert) }
    var fastOpen by remember { mutableStateOf(base.fastOpen) }
    var tls by remember { mutableStateOf(base.tls) }
    var showAdv by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = { Text(text = if (initial == null) "添加节点" else "编辑节点", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                QyField(value = name, onValueChange = { name = it }, label = "节点名称", placeholder = "如：香港-IEPL-01")
                Spacer(Modifier.height(10.dp))
                QyField(value = host, onValueChange = { host = it }, label = "服务器:端口", placeholder = "hk1.example.com:443")
                Spacer(Modifier.height(10.dp))
                Text(text = "协议", color = c.text2, fontSize = 12.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Defaults.protocols.forEach { p -> PillChip(text = p, selected = proto == p, onClick = { proto = p }) }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (showAdv) "高级参数（Hysteria2 / 证书）▴" else "高级参数（Hysteria2 / 证书）▾",
                    color = c.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showAdv = !showAdv }
                        .padding(vertical = 6.dp),
                )
                if (showAdv) {
                    QyField(value = sni, onValueChange = { sni = it }, label = "SNI", placeholder = "example.com")
                    Spacer(Modifier.height(8.dp))
                    QyField(value = alpn, onValueChange = { alpn = it }, label = "ALPN（逗号分隔）", placeholder = "h2, http/1.1")
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QyField(value = mport, onValueChange = { mport = it }, label = "端口跳跃 mport", placeholder = "20000-20050", modifier = Modifier.weight(1f))
                        QyField(value = hop, onValueChange = { hop = it }, label = "跳跃间隔（秒）", placeholder = "30", modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    QyField(value = pin, onValueChange = { pin = it }, label = "证书指纹 pinSHA256", placeholder = "sha256 十六进制")
                    Spacer(Modifier.height(10.dp))
                    SwitchLine("UDP", udp) { udp = it }
                    SwitchLine("跳过证书验证（skip-cert-verify）", skipCert) { skipCert = it }
                    SwitchLine("TCP Fast Open", fastOpen) { fastOpen = it }
                    SwitchLine("启用 TLS", tls) { tls = it }
                }
                if (initial != null && initial.source == "local") {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = YamlExporter.buildNodeConfigText(base.copy(name = name, host = host.ifBlank { base.host }, proto = proto, sni = sni, alpn = alpn, mport = mport, hopInterval = hop, pinSHA256 = pin)),
                        color = c.text3,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 15.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    base.copy(
                        name = name,
                        host = host.ifBlank { base.host },
                        proto = proto,
                        sni = sni,
                        alpn = alpn,
                        mport = mport,
                        hopInterval = hop,
                        pinSHA256 = pin,
                        udp = udp,
                        skipCert = skipCert,
                        fastOpen = fastOpen,
                        tls = tls,
                    )
                )
            }) {
                Text(text = if (initial == null) "添加" else "保存", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
private fun SwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        QySwitch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun FilterChainDialog(
    state: AppState,
    mode: String,
    onToggleFilter: (String) -> Unit,
    onToggleChain: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalQyColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        title = {
            Text(
                text = if (mode == "filters") "节点筛选（Remote Filter）" else "链式代理（Proxy Chain）",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (mode == "filters") {
                    if (state.filters.isEmpty()) EmptyState("暂无节点筛选")
                    state.filters.forEach { f ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = f.name, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = YamlExporter.buildFilterConfigText(state, f),
                                    color = c.text3,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 15.sp,
                                )
                            }
                            QySwitch(checked = f.on, onCheckedChange = { onToggleFilter(f.id) })
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    InfoNote("Loon [Remote Filter]：NodeSelect 手动选择 / NameKeyword 关键词 / NameRegex 正则；(?i) 内联标志在真机内核侧会转换为不区分大小写。")
                } else {
                    if (state.chains.isEmpty()) EmptyState("暂无链式代理")
                    state.chains.forEach { chain ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = chain.name, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = YamlExporter.buildChainConfigText(state, chain),
                                    color = c.text3,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 15.sp,
                                )
                            }
                            QySwitch(checked = chain.on, onCheckedChange = { onToggleChain(chain.id) })
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    InfoNote("启用的链路会在 YAML 里为落地节点写入 dialer-proxy，经由中转节点出站。")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "完成", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}
