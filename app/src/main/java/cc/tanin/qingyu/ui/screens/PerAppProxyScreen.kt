package cc.tanin.qingyu.ui.screens

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.vpn.PerAppProxyConfig
import cc.tanin.qingyu.core.vpn.PerAppProxyMode
import cc.tanin.qingyu.core.vpn.PerAppProxyStore
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyField
import cc.tanin.qingyu.ui.components.QySwitch
import cc.tanin.qingyu.ui.components.QyTopBar
import cc.tanin.qingyu.ui.components.SectionHeader
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class InstalledApp(
    val label: String,
    val packageName: String,
    val system: Boolean,
)

private enum class AppFilter { ALL, USER, SYSTEM }

/**
 * APP-128：分应用代理页。三态（关闭 / 绕过勾选 / 仅代理勾选）+ 已安装应用列表
 * （搜索、用户/系统应用筛选、勾选持久化到 [PerAppProxyStore]）。
 * 自身包名不出现在列表中：它永远被排除在 VPN 之外，防控制器/远控链路死锁。
 */
@Composable
fun PerAppProxyScreen(onBack: () -> Unit) {
    val c = LocalQyColors.current
    val context = LocalContext.current
    var config by remember { mutableStateOf(PerAppProxyStore.load(context)) }
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(AppFilter.USER) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            runCatching {
                val pm = context.packageManager
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
                    .filter { it.packageName != context.packageName }
                    .map { info ->
                        InstalledApp(
                            label = pm.getApplicationLabel(info).toString(),
                            packageName = info.packageName,
                            system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                        )
                    }
                    .sortedBy { it.label.lowercase() }
            }.getOrDefault(emptyList())
        }
    }

    fun update(next: PerAppProxyConfig) {
        config = next
        PerAppProxyStore.save(context, next)
    }

    val visible = remember(apps, query, filter, config.packages) {
        val q = query.trim().lowercase()
        (apps ?: emptyList())
            .filter { app ->
                when (filter) {
                    AppFilter.ALL -> true
                    AppFilter.USER -> !app.system
                    AppFilter.SYSTEM -> app.system
                }
            }
            .filter { q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
            // 已勾选置顶，方便核对名单。
            .sortedWith(compareByDescending<InstalledApp> { it.packageName in config.packages }.thenBy { it.label.lowercase() })
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar") { QyTopBar(title = "分应用代理", onBack = onBack) }
        item(key = "mode") {
            SectionHeader(title = "模式 · 已勾选 ${config.packages.size} 个应用")
            GlassGroup {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PillChip("关闭", config.mode == PerAppProxyMode.OFF) {
                            update(config.copy(mode = PerAppProxyMode.OFF))
                        }
                        PillChip("绕过勾选（黑名单）", config.mode == PerAppProxyMode.BYPASS) {
                            update(config.copy(mode = PerAppProxyMode.BYPASS))
                        }
                        PillChip("仅代理勾选（白名单）", config.mode == PerAppProxyMode.PROXY_ONLY) {
                            update(config.copy(mode = PerAppProxyMode.PROXY_ONLY))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = when (config.mode) {
                            PerAppProxyMode.OFF -> "所有应用都走代理（轻羽自身除外）。"
                            PerAppProxyMode.BYPASS -> "勾选的应用走直连，其余走代理。"
                            PerAppProxyMode.PROXY_ONLY ->
                                if (config.packages.isEmpty()) {
                                    "尚未勾选任何应用：此状态无法生效，连接时会回退为全部走代理并在日志告警，请先勾选。"
                                } else {
                                    "只有勾选的应用走代理，其余直连。"
                                }
                        },
                        color = if (config.mode == PerAppProxyMode.PROXY_ONLY && config.packages.isEmpty()) c.bad else c.text2,
                        fontSize = 12.5.sp,
                    )
                }
            }
        }
        item(key = "search") {
            Spacer(Modifier.height(12.dp))
            QyField(
                value = query,
                onValueChange = { query = it },
                label = "搜索应用名或包名",
                placeholder = "例如 微信 / com.tencent.mm",
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillChip("用户应用", filter == AppFilter.USER) { filter = AppFilter.USER }
                PillChip("系统应用", filter == AppFilter.SYSTEM) { filter = AppFilter.SYSTEM }
                PillChip("全部", filter == AppFilter.ALL) { filter = AppFilter.ALL }
            }
            SectionHeader(
                title = when {
                    apps == null -> "正在加载已安装应用…"
                    visible.isEmpty() -> "没有匹配的应用"
                    else -> "应用列表 · ${visible.size} 个"
                },
            )
        }
        items(visible, key = { it.packageName }) { app ->
            GlassGroup {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = app.label,
                            color = c.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(
                            text = app.packageName + if (app.system) " · 系统应用" else "",
                            color = c.text2,
                            fontSize = 12.sp,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    QySwitch(
                        checked = app.packageName in config.packages,
                        onCheckedChange = { checked ->
                            val next = if (checked) {
                                config.packages + app.packageName
                            } else {
                                config.packages - app.packageName
                            }
                            update(config.copy(packages = next))
                        },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        item(key = "note") {
            InfoNote("修改后重新连接生效。免 Root 模式经 VpnService 黑白名单应用；轻羽自身永远不进入 VPN，避免控制器与远控链路死锁。已卸载应用的包名会被自动忽略。")
        }
    }
}
