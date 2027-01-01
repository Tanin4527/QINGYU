package cc.tanin.qingyu.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.loon.UriParser
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.ui.components.ConfirmDialog
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val UriLineSplitRegex = Regex("\\r?\\n")

/** UI-177：本地节点协议单行二级单选（与 URI 解析支持的协议一致）。 */
private val LocalProtocols = listOf("SS", "VMess", "VLESS", "Trojan", "Hysteria2")

/**
 * UI-177：添加节点 / 订阅页按 Loon 录屏精简。
 *
 * 顶栏为 `× · [本地节点 | 添加订阅] · ✓`，无底部按钮条：✓ 即确认
 * （本地节点导入解析结果或手填节点）；协议收进单行二级单选；
 * 「从 URI 解析」就地弹窗粘贴回填，不跳页；有改动时 × / 系统返回先弹确认；
 * 表单统一左标题 + 右值 + 细分隔线，不再用长方形 OutlinedTextField。
 * 完整配置统一走「配置管理与导入」。
 *
 * 注：本页现有回调只有 onImport（本地节点），没有订阅保存回调；
 * 「添加订阅」标签如实标注并把链接复制到剪贴板供节点页「+」粘贴，
 * 不假装已保存订阅（NodesScreen 添加页不在本单 filesTouched 内）。
 */
@Composable
fun UriImportScreen(
    onBack: () -> Unit,
    onImport: (List<UriParser.ParsedUriNode>) -> Unit,
    onToast: (String) -> Unit,
) {
    val c = LocalQyColors.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    // 0 = 本地节点，1 = 添加订阅
    var tab by remember { mutableStateOf(0) }
    var protocol by remember { mutableStateOf("VLESS") }
    var nodeName by remember { mutableStateOf("") }
    var nodeHost by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf<List<UriParser.ParseResult>>(emptyList()) }
    var recognizing by remember { mutableStateOf(false) }
    var showUriDialog by remember { mutableStateOf(false) }
    var uriDraft by remember { mutableStateOf("") }
    var showExitConfirm by remember { mutableStateOf(false) }
    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }

    val dirty = text.isNotBlank() || nodeName.isNotBlank() || nodeHost.isNotBlank() ||
        subName.isNotBlank() || subUrl.isNotBlank()
    val okNodes = remember(parsed) { parsed.filter { it.ok }.mapNotNull { it.node } }
    val uriLineCount = remember(text) {
        text.split(UriLineSplitRegex).count { it.trim().isNotEmpty() }
    }

    fun requestExit() {
        if (dirty) showExitConfirm = true else onBack()
    }
    BackHandler(enabled = dirty && !showUriDialog && !showExitConfirm) { showExitConfirm = true }

    fun parseText(input: String) {
        val tokens = input.split(UriLineSplitRegex).map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            parsed = emptyList()
            onToast("请先粘贴至少一条分享链接")
            return
        }
        recognizing = true
        scope.launch {
            val result = withContext(Dispatchers.Default) { tokens.map { UriParser.parseLine(it) } }
            parsed = result
            recognizing = false
            // 回填首个成功节点到表单（名称 / 服务器 / 协议），与 Loon 就地回填一致
            result.firstOrNull { it.ok }?.node?.let { node ->
                if (nodeName.isBlank()) nodeName = node.name
                if (nodeHost.isBlank()) nodeHost = node.host
                LocalProtocols.firstOrNull { it.equals(node.proto, ignoreCase = true) }
                    ?.let { protocol = it }
            }
        }
    }

    fun confirm() {
        if (tab == 1) {
            when {
                subName.isBlank() || subUrl.isBlank() -> onToast("订阅名称和链接不能为空")
                !subUrl.trim().startsWith("http://") && !subUrl.trim().startsWith("https://") ->
                    onToast("订阅链接需以 http:// 或 https:// 开头")
                else -> {
                    clipboard.setText(AnnotatedString(subUrl.trim()))
                    onToast("链接已复制：请在节点页右上角「+」粘贴完成添加订阅")
                }
            }
            return
        }
        when {
            okNodes.isNotEmpty() -> {
                onImport(okNodes)
                onBack()
            }
            text.isNotBlank() && parsed.isEmpty() -> parseText(text)
            nodeName.isNotBlank() && nodeHost.isNotBlank() -> {
                onImport(
                    listOf(
                        UriParser.ParsedUriNode(
                            name = nodeName.trim(),
                            code = protocolCode(protocol),
                            proto = protocol,
                            host = nodeHost.trim(),
                        ),
                    ),
                )
                onBack()
            }
            else -> {
                uriDraft = text
                showUriDialog = true
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            LoonAddTopBar(
                tab = tab,
                onTab = { tab = it },
                onClose = { requestExit() },
                onConfirm = { confirm() },
                confirmEnabled = !recognizing,
            )
        }

        if (tab == 0) {
            item(key = "local_form", contentType = "form") {
                GlassGroup {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                        LoonValueRow(
                            title = "名称",
                            value = nodeName,
                            placeholder = "节点名称",
                            onValueChange = { nodeName = it },
                        )
                        LoonDivider()
                        LoonValueRow(
                            title = "服务器",
                            value = nodeHost,
                            placeholder = "host:port",
                            onValueChange = { nodeHost = it },
                        )
                        LoonDivider()
                        // 协议：左标题 + 右侧单行横向滚动二级单选
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "协议",
                                color = c.text,
                                fontSize = 14.sp,
                                modifier = Modifier.width(72.dp),
                            )
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                LocalProtocols.forEach { proto ->
                                    val selected = protocol == proto
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (selected) c.accent else c.surface3)
                                            .border(
                                                0.5.dp,
                                                if (selected) c.accent else c.lineStrong,
                                                RoundedCornerShape(999.dp),
                                            )
                                            .clickable { protocol = proto }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = proto,
                                            color = if (selected) c.onAccent else c.text,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                        LoonDivider()
                        LoonNavRow(
                            title = "从 URI 解析",
                            value = if (uriLineCount > 0) "已粘贴 $uriLineCount 条" else "粘贴分享链接",
                            onClick = {
                                uriDraft = text
                                showUriDialog = true
                            },
                        )
                        LoonDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(text = "二维码扫码", color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Tag(text = "即将支持", kind = "warn")
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "支持 ss:// · vmess:// · vless:// · trojan:// · hysteria2:// / hy2://；完整配置请走「配置管理与导入」。",
                    color = c.text3,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
        } else {
            item(key = "sub_form", contentType = "form") {
                GlassGroup {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                        LoonValueRow(
                            title = "名称",
                            value = subName,
                            placeholder = "订阅名称",
                            onValueChange = { subName = it },
                        )
                        LoonDivider()
                        LoonValueRow(
                            title = "链接",
                            value = subUrl,
                            placeholder = "https://example.com/sub",
                            onValueChange = { subUrl = it.trim() },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "订阅保存在节点页右上角「+」中完成；在此填写点 ✓ 会校验并复制链接，粘贴过去即可。完整配置请走「配置管理与导入」。",
                    color = c.text3,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
        }

        if (tab == 0 && recognizing) {
            item(key = "recognizing", contentType = "status") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(text = "识别中…正在逐条解析分享链接", color = c.text2, fontSize = 12.5.sp)
                }
            }
        }

        if (tab == 0 && parsed.isNotEmpty()) {
            item(key = "recognize_result", contentType = "status") {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    if (okNodes.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.badSoft)
                                .border(0.5.dp, c.bad, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                        ) {
                            Text(
                                text = "识别失败：${parsed.firstOrNull()?.error?.ifBlank { null } ?: "没有可导入的节点链接"}",
                                color = c.bad,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                lineHeight = 18.sp,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "最小改法：每行一条完整链接，不要粘贴完整配置文件；完整配置请走「配置管理与导入」。",
                                color = c.text,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(text = "本次未导入任何节点，现有节点不受影响。", color = c.text2, fontSize = 12.sp)
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.okSoft)
                                .border(0.5.dp, c.ok, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                        ) {
                            Text(
                                text = "识别成功：可导入 ${okNodes.size} / ${parsed.size} 条，点右上角 ✓ 导入",
                                color = c.ok,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                lineHeight = 18.sp,
                            )
                            if (okNodes.size < parsed.size) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "其余 ${parsed.size - okNodes.size} 条识别失败，原因见下方逐条说明；导入只写入可导入的节点。",
                                    color = c.text2,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                )
                            }
                        }
                    }
                }
            }
            item(key = "preview_header", contentType = "header") {
                Column {
                    Spacer(Modifier.height(10.dp))
                    SectionHeader(title = "解析预览 · 可导入 ${okNodes.size} / ${parsed.size}")
                }
            }
            itemsIndexed(
                items = parsed,
                key = { index, _ -> "parsed_$index" },
                contentType = { _, r -> if (r.ok && r.node != null) "parsed_ok" else "parsed_err" },
            ) { index, r ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassGroupItem(index, parsed.size, c),
                ) {
                    if (r.ok && r.node != null) {
                        ParsedOkRow(node = r.node)
                    } else {
                        ParsedErrRow(index = index, result = r)
                    }
                }
            }
        }

        item(key = "note", contentType = "footer") {
            Column {
                Spacer(Modifier.height(8.dp))
                InfoNote("所有解析仅在本机完成，不发出网络请求；导入后写入「节点 → 本地节点」，并自动加入第一个策略组。")
            }
        }
    }

    // ------------------------------------------------------------ 从 URI 解析：就地弹窗回填，不跳页
    if (showUriDialog) {
        AlertDialog(
            onDismissRequest = { showUriDialog = false },
            containerColor = c.surface.copy(alpha = 0.96f),
            titleContentColor = c.text,
            textContentColor = c.text2,
            title = { Text(text = "从 URI 解析", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        text = "粘贴分享链接（每行一条），解析后回填到本页，不跳页。",
                        color = c.text2,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 110.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.surface2)
                            .border(0.5.dp, c.lineStrong, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                    ) {
                        if (uriDraft.isEmpty()) {
                            Text(
                                text = "ss://...#节点名称\nvless://uuid@host:443?...",
                                color = c.text3,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        BasicTextField(
                            value = uriDraft,
                            onValueChange = { uriDraft = it },
                            textStyle = TextStyle(color = c.text, fontSize = 13.sp, lineHeight = 18.sp),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PillChip(
                            text = "从剪贴板粘贴",
                            selected = false,
                            onClick = {
                                val pasted = clipboard.getText()?.text.orEmpty()
                                if (pasted.isNotBlank()) uriDraft = pasted else onToast("剪贴板为空")
                            },
                        )
                        Defaults.sampleUris.forEach { (label, uri) ->
                            PillChip(
                                text = "$label 示例",
                                selected = uriDraft.contains(uri),
                                onClick = {
                                    val cur = uriDraft.trim()
                                    uriDraft = when {
                                        cur.isEmpty() -> uri
                                        cur.contains(uri) -> cur
                                        else -> cur + "\n" + uri
                                    }
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    text = uriDraft
                    parsed = emptyList()
                    showUriDialog = false
                    parseText(uriDraft)
                }) {
                    Text(text = "解析并回填", color = c.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUriDialog = false }) {
                    Text(text = "取消", color = c.text2, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }

    if (showExitConfirm) {
        ConfirmDialog(
            title = "放弃未保存的改动？",
            message = "已填写的内容尚未导入，退出后将丢失。",
            confirmText = "放弃并退出",
            onConfirm = { onBack() },
            onDismiss = { showExitConfirm = false },
        )
    }
}

private fun protocolCode(protocol: String): String = when (protocol) {
    "SS" -> "SS"
    "VMess" -> "VM"
    "VLESS" -> "VL"
    "Trojan" -> "TJ"
    "Hysteria2" -> "HY"
    else -> "UR"
}

/** UI-177 顶栏：× · [本地节点 | 添加订阅] 分段 · ✓，无底部按钮条。 */
@Composable
private fun LoonAddTopBar(
    tab: Int,
    onTab: (Int) -> Unit,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean,
) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(c.surface.copy(alpha = 0.72f))
                .border(0.5.dp, c.line, CircleShape)
                .clickable { onClose() },
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "×", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(10.dp))
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(999.dp))
                .background(c.surface3)
                .border(0.5.dp, c.line, RoundedCornerShape(999.dp))
                .padding(3.dp),
        ) {
            listOf("本地节点", "添加订阅").forEachIndexed { index, label ->
                val selected = tab == index
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (selected) c.accent else Color.Transparent)
                        .clickable { onTab(index) }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (selected) c.onAccent else c.text2,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (confirmEnabled) c.accent else c.surface3)
                .clickable(enabled = confirmEnabled) { onConfirm() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "✓",
                color = if (confirmEnabled) c.onAccent else c.text3,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** 左标题 + 右值（可编辑）行，无边框输入。 */
@Composable
private fun LoonValueRow(
    title: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, color = c.text, fontSize = 14.sp, modifier = Modifier.width(72.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = c.text3,
                    fontSize = 14.sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = c.text, fontSize = 14.sp, textAlign = TextAlign.End),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 左标题 + 右值（可点）行。 */
@Composable
private fun LoonNavRow(title: String, value: String, onClick: () -> Unit) {
    val c = LocalQyColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(text = value, color = c.text2, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(4.dp))
        Text(text = "›", color = c.text3, fontSize = 16.sp)
    }
}

@Composable
private fun LoonDivider() {
    val c = LocalQyColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 72.dp)
            .height(0.5.dp)
            .background(c.line),
    )
}

@Composable
private fun ParsedOkRow(node: UriParser.ParsedUriNode) {
    val c = LocalQyColors.current
    val extra = remember(node) {
        ArrayList<String>().apply {
            if (node.sni.isNotBlank()) add("sni=${node.sni}")
            if (node.alpn.isNotBlank()) add("alpn=${node.alpn}")
            if (node.mport.isNotBlank()) add("mport=${node.mport}")
            if (node.hopInterval.isNotBlank()) add("hop=${node.hopInterval}s")
            if (node.pinSHA256.isNotBlank()) add("pin=${node.pinSHA256.take(10)}…")
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(c.accentSoft)
                .padding(horizontal = 7.dp, vertical = 4.dp),
        ) {
            Text(text = node.code, color = c.accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = node.name,
                color = c.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(text = "${node.proto} · ${node.host}", color = c.text2, fontSize = 12.sp)
            if (extra.isNotEmpty()) {
                Text(
                    text = extra.joinToString(" · "),
                    color = c.text3,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Tag(text = "可导入", kind = "ok")
    }
}

@Composable
private fun ParsedErrRow(index: Int, result: UriParser.ParseResult) {
    val c = LocalQyColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(text = "第 ${index + 1} 条无法解析", color = c.bad, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        Text(
            text = result.error + " · " + result.raw.take(48) + if (result.raw.length > 48) "…" else "",
            color = c.text3,
            fontSize = 11.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
