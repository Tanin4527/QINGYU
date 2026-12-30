package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
    val scope = rememberCoroutineScope()

    fun runParse() {
        val tokens = text.split(UriLineSplitRegex).map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            parsed = emptyList()
            onToast("请先粘贴至少一条分享链接")
            return
        }
        // 解析放到 Default 线程，粘贴几十条链接时主线程不卡顿
        scope.launch {
            val result = withContext(Dispatchers.Default) { tokens.map { UriParser.parseLine(it) } }
            parsed = result
        }
    }

    val okNodes = remember(parsed) { parsed.filter { it.ok }.mapNotNull { it.node } }

    // IME-135：imePadding 让列表随键盘收缩，多行 URI 输入框与「解析预览 /
    // 导入」按钮不被键盘盖住；底部 32dp contentPadding 留呼吸间距。
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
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
                    QyField(
                        value = text,
                        onValueChange = { text = it },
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
                QyButton(text = "解析预览", onClick = { runParse() }, modifier = Modifier.fillMaxWidth())
            }
        }

        if (parsed.isNotEmpty()) {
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
