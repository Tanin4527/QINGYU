package cc.tanin.qingyu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.engine.MihomoConnection
import cc.tanin.qingyu.core.engine.MihomoConnections
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.ui.components.EmptyState
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.GlassRow
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QyPullRefreshBox
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.glassGroupItem
import cc.tanin.qingyu.ui.components.rememberQyHaptics
import cc.tanin.qingyu.ui.theme.LocalQyColors
import java.util.Locale

private fun matchesConnection(conn: MihomoConnection, q: String): Boolean {
    if (q.isEmpty()) return true
    return conn.host.lowercase().contains(q) ||
        conn.destination.lowercase().contains(q) ||
        conn.rule.lowercase().contains(q) ||
        conn.rulePayload.lowercase().contains(q) ||
        conn.process.lowercase().contains(q) ||
        conn.type.lowercase().contains(q) ||
        conn.network.lowercase().contains(q) ||
        conn.chains.any { it.lowercase().contains(q) }
}

/**
 * 实时连接页（每 2 秒刷新）：展示代理核心状态、累计流量与活跃连接列表。
 * 顶部搜索栏按主机 / 域名 / 规则 / 策略链过滤，下拉可立即刷新。
 */
@Composable
fun ConnectionsScreen(
    connections: MihomoConnections,
    engineVersion: String,
    connected: Boolean,
    onBack: () -> Unit,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    var search by remember { mutableStateOf("") }
    val q = remember(search) { search.trim().lowercase() }
    val list = remember(connections, q) {
        connections.connections
            .filter { conn -> matchesConnection(conn, q) }
            .sortedByDescending { it.download + it.upload }
    }
    val totalCount = connections.connections.size

    QyPullRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        ) {
            item(key = "topbar", contentType = "header") {
                QyTopBar(title = "实时连接", onBack = onBack)
            }
            item(key = "search", contentType = "header") {
                Column {
                    QyField(
                        value = search,
                        onValueChange = { search = it },
                        label = "搜索主机 / 域名 / 规则 / 策略链",
                        placeholder = "如 github、openai、REJECT、自动选择",
                        trailingIcon = if (search.isNotEmpty()) {
                            {
                                Text(
                                    text = "✕",
                                    color = c.text3,
                                    fontSize = 14.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            haptics.tick()
                                            search = ""
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        } else null,
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }
            item(key = "summary", contentType = "header") {
                Column {
                    GlassGroup {
                        GlassRow(
                            title = "代理核心",
                            sub = if (connected) {
                                "运行中 · 版本 ${cc.tanin.qingyu.core.engine.RuntimeGuardrails.versionDisplay(engineVersion, MihomoRuntime.BUNDLED_CORE_VERSION)}"
                            } else {
                                "未运行 · 内置版本 ${MihomoRuntime.BUNDLED_CORE_VERSION}"
                            },
                            showDivider = true,
                        )
                        GlassRow(
                            title = if (q.isNotEmpty()) "活跃连接 · 匹配 ${list.size}/$totalCount" else "活跃连接 · $totalCount",
                            sub = "累计 ↓ ${formatConnBytes(connections.downloadTotal)} · ↑ ${formatConnBytes(connections.uploadTotal)} · 内存 ${formatConnBytes(connections.memory)}",
                            showDivider = false,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
            if (totalCount == 0) {
                item(key = "empty", contentType = "header") {
                    Column {
                        GlassGroup {
                            EmptyState(
                                if (connected) "当前没有活跃连接（有流量经过时会出现在这里；下拉可立即刷新）"
                                else "尚未连接，暂无连接数据"
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        InfoNote(
                            "免 Root 模式仅在本机提供代理，不接管系统流量；" +
                                "Root 模式接管全部流量。"
                        )
                    }
                }
            } else if (list.isEmpty()) {
                item(key = "search_empty", contentType = "header") {
                    GlassGroup { EmptyState("没有匹配「$search」的活跃连接（共 $totalCount 条）") }
                }
            } else {
                itemsIndexed(
                    items = list,
                    key = { index, item -> item.id.ifBlank { "${item.destination}:${item.start}:$index" } },
                    contentType = { _, _ -> "conn" },
                ) { index, conn ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassGroupItem(index = index, count = list.size, colors = c)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = conn.destination,
                                color = c.text,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(text = conn.network.ifBlank { "-" }, color = c.text3, fontSize = 11.5.sp)
                        }
                        Spacer(Modifier.height(3.dp))
                        val ruleText = if (conn.rule.isNotBlank()) {
                            if (conn.rulePayload.isNotBlank()) "${conn.rule},${conn.rulePayload}" else conn.rule
                        } else ""
                        Text(
                            text = listOfNotNull(
                                conn.type.takeIf { it.isNotBlank() },
                                conn.process.takeIf { it.isNotBlank() },
                                ruleText.takeIf { it.isNotBlank() },
                            ).joinToString(" · ").ifBlank { "—" },
                            color = c.text2,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "↓ ${formatConnBytes(conn.download)} · ↑ ${formatConnBytes(conn.upload)} · 链路 ${conn.chains.joinToString(" ← ").ifBlank { "-" }}",
                            color = c.text3,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                item(key = "foot", contentType = "footer") {
                    Column {
                        Spacer(Modifier.height(8.dp))
                        InfoNote("连接列表每 2 秒自动刷新，下拉可立即刷新一次。")
                    }
                }
            }
        }
    }
}

private fun formatConnBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
