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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.loon.UriParser
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyButton
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.components.Tag
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val UriLineSplitRegex = Regex("\\r?\\n")

@Composable
fun UriImportScreen(
    onBack: () -> Unit,
    onImport: (List<UriParser.ParsedUriNode>) -> Unit,
    onToast: (String) -> Unit,
) {
    val c = LocalQyColors.current
    var text by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf<List<UriParser.ParseResult>>(emptyList()) }
    // IMPORT-144：六格式 chips 选中态 + 识别中态（与配置导入页口径一致）
    var selectedFormat by remember { mutableStateOf<String?>(null) }
    var recognizing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun runParse() {
        val tokens = text.split(UriLineSplitRegex).map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            parsed = emptyList()
            onToast("请先粘贴至少一条分享链接")
            return
        }
        // 解析放到 Default 线程，粘贴几十条链接时主线程不卡顿
        recognizing = true
        scope.launch {
            val result = withContext(Dispatchers.Default) { tokens.map { UriParser.parseLine(it) } }
            parsed = result
            recognizing = false
        }
    }

    val okNodes = remember(parsed) { parsed.filter { it.ok }.mapNotNull { it.node } }

    // IME-135：imePadding 让列表随键盘收缩，多行 URI 输入框与「解析预览 /
    // 导入」按钮不被键盘盖住；底部 32dp contentPadding 留呼吸间距。
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
    ) {
        item(key = "topbar", contentType = "header") {
            QyTopBar(title = "粘贴 URI 导入", onBack = onBack)
        }
        item(key = "input_form", contentType = "form") {
            GlassGroup {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(text = "分享链接（每行一条）", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "支持 ss:// · vmess:// · vless:// · trojan:// · hysteria2:// / hy2://，可一次粘贴多条",
                        color = c.text2,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    UriFormatChips(
                        selected = selectedFormat,
                        onSelect = { selectedFormat = if (selectedFormat == it) null else it },
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = selectedFormat?.let {
                            "已选 $it：完整 $it 配置请走「配置管理与导入」自动识别；本页只导入节点分享链接（URI），入口不冲突。"
                        } ?: "上方为六种完整配置格式；本页导入节点 URI，完整配置请走「配置管理与导入」，Clash YAML 入口不变。",
                        color = c.text2,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    QyField(
                        value = text,
                        onValueChange = { text = it; parsed = emptyList() },
                        label = "URI 列表",
                        placeholder = "ss://...#节点名称\nvmess://Base64…\nvless://uuid@host:443?...",
                        singleLine = false,
                        minLines = 5,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Defaults.sampleUris.forEach { (label, uri) ->
                            PillChip(
                                text = "$label 示例",
                                selected = text.contains(uri),
                                onClick = {
                                    val cur = text.trim()
                                    text = when {
                                        cur.isEmpty() -> uri
                                        cur.contains(uri) -> cur
                                        else -> cur + "\n" + uri
                                    }
                                    runParse()
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "二维码扫码导入",
                            color = c.text,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Tag(text = "即将支持", kind = "warn")
                    }
                    Text(text = "扫码功能即将推出，当前可粘贴分享链接导入", color = c.text3, fontSize = 11.5.sp)
                }
            }
        }

        item(key = "parse_btn", contentType = "form") {
            Column {
                Spacer(Modifier.height(10.dp))
                QyButton(text = if (recognizing) "识别中…" else "解析预览", onClick = { runParse() }, enabled = !recognizing, modifier = Modifier.fillMaxWidth())
            }
        }

        if (recognizing) {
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

        if (parsed.isNotEmpty()) {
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
                                text = "最小改法：每行一条完整链接（ss:// / vmess:// / vless:// / trojan:// / hysteria2://），不要粘贴完整配置文件；完整配置请走「配置管理与导入」。",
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
                                text = "识别成功：节点 URI 列表（可导入 ${okNodes.size} / ${parsed.size} 条）",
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
            item(key = "import_btn", contentType = "form") {
                if (okNodes.isNotEmpty()) {
                    Column {
                        Spacer(Modifier.height(10.dp))
                        QyButton(
                            text = "导入 ${okNodes.size} 个到本地节点",
                            onClick = {
                                onImport(okNodes)
                                onBack()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        item(key = "note", contentType = "footer") {
            Column {
                Spacer(Modifier.height(8.dp))
                InfoNote("所有解析仅在本机完成，不发出网络请求；导入后写入「节点 → 本地节点」，并自动加入第一个策略组。凭据（uuid / 密码 / 混淆密码）只保存在本机 DataStore。")
            }
        }
    }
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

// ---------------------------------------------------------------- IMPORT-144 六格式 chips

/** 六格式（与配置导入页一致）；本页只做 URI 导入，chips 仅作入口提示。 */
private val UriImportFormats = listOf("Loon", "Surge", "Quantumult X", "Shadowrocket", "Stash", "sing-box")

/** 六格式 chips：选中态用 accent 实底 + onAccent 文字，保证对比度；可点选 / 再点取消。 */
@Composable
private fun UriFormatChips(selected: String?, onSelect: (String) -> Unit) {
    val c = LocalQyColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        UriImportFormats.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { format ->
                    val isSelected = selected == format
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (isSelected) c.accent else c.surface3)
                            .border(1.dp, if (isSelected) c.accent else c.lineStrong, RoundedCornerShape(999.dp))
                            .clickable { onSelect(format) }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = format,
                            color = if (isSelected) c.onAccent else c.text,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
