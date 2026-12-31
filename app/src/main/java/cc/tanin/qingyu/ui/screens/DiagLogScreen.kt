package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

import android.widget.Toast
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.diag.DiagLogCollapser
import cc.tanin.qingyu.core.remote.DiagBundleExporter
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyPullRefreshBox
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.TopActionButton
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LogFilters = listOf(
    "all" to "全部",
    "error" to "错误",
    "REMOTE" to "REMOTE",
    "ENGINE" to "ENGINE",
    "VPN" to "VPN",
    "CONFIG" to "CONFIG",
)

private val LogErrorKeywords = listOf("错误", "失败", "异常", "超时", "无法", "error", "fail", "exception", "timeout", "unsupported")

/** 日志行匹配（真实格式：`HH:mm:ss [TAG] 消息`；错误按关键词，其余按 [TAG] 前缀）。 */
private fun matchesLogFilter(line: String, filter: String): Boolean = when (filter) {
    "all" -> true
    "error" -> {
        val lower = line.lowercase()
        LogErrorKeywords.any { lower.contains(it) }
    }
    else -> line.contains("[$filter]")
}

/**
 * 诊断日志页（v0.3.3 升级）：
 * - 筛选胶囊：全部 / 错误 / REMOTE / ENGINE / VPN / CONFIG（匹配日志真实 TAG 前缀）；
 * - 一键「复制全部日志」（筛选时复制当前筛选结果）到剪贴板 + Toast + 触感确认；
 * - 下拉刷新 / 「↑ 回到最新」悬浮按钮（最新日志在最上方，长日志也能一键回到顶部）；
 * - 最新日志在最上方，最多保留 300 条。
 */
@Composable
fun DiagLogScreen(
    lines: List<String>,
    onBack: () -> Unit,
    onClear: () -> Unit,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var filter by remember { mutableStateOf("all") }
    var refreshing by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportedPath by remember { mutableStateOf<String?>(null) }

    // UA-134：同类 unsupported rule type: USER-AGENT 警告先折叠为 1 行汇总，
    // 展示 / 复制 / 导出共用折叠后日志，避免 68 条同类警告刷屏淹没真错误；
    // 原始 lines 不改动，清空仍按原始条数确认。
    val collapsedLines = remember(lines) { DiagLogCollapser.collapse(lines) }
    // 最新日志在最上方：只在日志 / 筛选变化时过滤 + 反转一次，滚动/重组不再重复计算
    val filtered = remember(collapsedLines, filter) { collapsedLines.filter { matchesLogFilter(it, filter) } }
    val newestFirst = remember(filtered) { filtered.asReversed() }
    val showJumpToLatest by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 5 }
    }

    val copyLogs: () -> Unit = {
        val out = if (filter == "all") collapsedLines else filtered
        if (out.isEmpty()) {
            Toast.makeText(context, "没有可复制的日志", Toast.LENGTH_SHORT).show()
        } else {
            clipboard.setText(AnnotatedString(out.joinToString("\n")))
            haptics.confirm()
            Toast.makeText(
                context,
                if (filter == "all") "已复制全部 ${out.size} 条日志" else "已复制筛选后的 ${out.size} 条日志",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    // DIAG-129：一键导出脱敏诊断包（mihomo.log + config.yaml + env.json 的 .zip），
    // 显示导出路径并拉起系统分享；导出在 IO 线程，失败如实 Toast 不假装成功。
    val exportDiagBundle: () -> Unit = {
        if (!exporting) {
            exporting = true
            scope.launch {
                val result = runCatching {
                    withContext(Dispatchers.IO) { DiagBundleExporter.export(context, collapsedLines) }
                }
                exporting = false
                result.onSuccess { file ->
                    exportedPath = file.absolutePath
                    haptics.confirm()
                    Toast.makeText(context, "诊断包已导出：${file.name}", Toast.LENGTH_LONG).show()
                    runCatching {
                        context.startActivity(DiagBundleExporter.buildShareIntent(context, file))
                    }.onFailure {
                        Toast.makeText(context, "无法拉起系统分享，文件已保存在导出路径", Toast.LENGTH_LONG).show()
                    }
                }.onFailure { e ->
                    haptics.warn()
                    Toast.makeText(context, "导出诊断包失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        QyPullRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                refreshing = true
                scope.launch {
                    runCatching { listState.animateScrollToItem(0) }
                    delay(450)
                    refreshing = false
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
            ) {
                item(key = "topbar", contentType = "header") {
                    QyTopBar(
                        title = "诊断日志",
                        onBack = onBack,
                        actions = {
                            if (lines.isNotEmpty()) {
                                TopActionButton(text = "复制", onClick = copyLogs, primary = true)
                                Spacer(Modifier.width(8.dp))
                                TopActionButton(text = "清空", onClick = {
                                    showClearConfirm = true
                                })
                            }
                        },
                    )
                }
                item(key = "filters", contentType = "header") {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LogFilters.forEach { (key, label) ->
                                PillChip(
                                    text = label,
                                    selected = filter == key,
                                    onClick = {
                                        haptics.tick()
                                        filter = key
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
                                text = if (collapsedLines.isEmpty()) "共 0 条"
                                else if (filter == "all") "共 ${collapsedLines.size} 条 · 最新在最上"
                                else "筛选 ${newestFirst.size}/${collapsedLines.size} 条 · 最新在最上",
                                color = c.text2,
                                fontSize = 12.5.sp,
                                modifier = Modifier.weight(1f),
                            )
                            TopActionButton(
                                text = if (filter == "all") "复制全部日志" else "复制筛选 ${newestFirst.size} 条",
                                onClick = copyLogs,
                                primary = true,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "脱敏诊断包：日志 + 配置 + 环境摘要（.zip）",
                                color = c.text2,
                                fontSize = 12.5.sp,
                                modifier = Modifier.weight(1f),
                            )
                            TopActionButton(
                                text = if (exporting) "导出中…" else "导出诊断包",
                                onClick = exportDiagBundle,
                                primary = true,
                            )
                        }
                        exportedPath?.let { path ->
                            Spacer(Modifier.height(6.dp))
                            SelectionContainer {
                                Text(
                                    text = "导出路径：$path",
                                    color = c.text2,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
                if (newestFirst.isEmpty()) {
                    item(key = "empty", contentType = "header") {
                        GlassGroup {
                            EmptyState(if (lines.isEmpty()) "暂无日志" else "没有符合「${LogFilters.firstOrNull { it.first == filter }?.second ?: filter}」的日志")
                        }
                    }
                } else {
                    itemsIndexed(
                        items = newestFirst,
                        key = { index, _ -> "log_${filter}_$index" },
                        contentType = { _, _ -> "log" },
                    ) { index, line ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .glassGroupItem(index, newestFirst.size, c),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = line,
                                    color = if (filter == "error") c.warn else c.text2,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(
                                        start = 14.dp,
                                        end = 14.dp,
                                        top = if (index == 0) 14.dp else 2.dp,
                                        bottom = if (index == newestFirst.size - 1) 14.dp else 2.dp,
                                    ),
                                )
                            }
                        }
                    }
                }
                item(key = "note", contentType = "footer") {
                    Column {
                        Spacer(Modifier.height(6.dp))
                        InfoNote("最新日志在最上方，最多保留 300 条；同类 unsupported rule type: USER-AGENT 警告已折叠为 1 行汇总。顶部可按 错误 / REMOTE / ENGINE / VPN / CONFIG 筛选；下拉或点右下角「↑ 最新」回到最新日志。")
                    }
                }
            }
        }

        if (showJumpToLatest && newestFirst.isNotEmpty()) {
            val shape = RoundedCornerShape(999.dp)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 24.dp)
                    .clip(shape)
                    .background(c.surface)
                    .border(0.5.dp, c.lineStrong, shape)
                    .clickable {
                        haptics.tick()
                        scope.launch { listState.animateScrollToItem(0) }
                    }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(
                    text = "↑ 最新",
                    color = c.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(text = "清空诊断日志？") },
            text = { Text(text = "将删除当前全部 ${lines.size} 条日志，此操作无法撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    haptics.warn()
                    onClear()
                }) {
                    Text(text = "清空", color = c.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(text = "取消")
                }
            },
        )
    }
}
