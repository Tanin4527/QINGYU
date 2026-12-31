package cc.tanin.qingyu.ui.screens

import androidx.compose.ui.graphics.Color

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.tanin.qingyu.core.vpn.PerAppProxyConfig
import cc.tanin.qingyu.core.vpn.PerAppProxyMode
import cc.tanin.qingyu.core.vpn.PerAppProxyStore
import cc.tanin.qingyu.core.vpn.PerAppRoute
import cc.tanin.qingyu.ui.components.GlassGroup
import cc.tanin.qingyu.ui.components.InfoNote
import cc.tanin.qingyu.ui.components.PillChip
import cc.tanin.qingyu.ui.components.QyField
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
 * APP-128 + PERAPP-145：分应用代理页。右侧胶囊三态循环（代理 → 直连 → 绕过），
 * 颜色区分（主题色 / 绿 / 橙）；已安装应用列表保留搜索、用户/系统筛选与批量设置，
 * 三态持久化到 [PerAppProxyStore]，并与旧黑白名单数据兼容（见 store 的 routeFor 派生）。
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

    val visible = remember(apps, query, filter, config) {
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
            // 非代理（直连/绕过）置顶，方便核对名单。
            .sortedWith(
                compareByDescending<InstalledApp> {
                    PerAppProxyStore.routeFor(config, it.packageName) != PerAppRoute.PROXY
                }.thenBy { it.label.lowercase() },
            )
    }

    // 顶部计数按已加载的真实应用列表统计当前生效三态，未加载完不编造数字。
    val routeCounts = remember(apps, config) {
        apps?.groupingBy { PerAppProxyStore.routeFor(config, it.packageName) }?.eachCount()
    }
    // 旧白名单模式下若没有任何应用生效为代理，连接时会回退并告警，页内先提示。
    val proxyOnlyEmpty = config.mode == PerAppProxyMode.PROXY_ONLY &&
        (config.packages + config.routes.keys).none {
            PerAppProxyStore.routeFor(config, it) == PerAppRoute.PROXY
        }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "topbar") { QyTopBar(title = "分应用代理", onBack = onBack) }
        item(key = "mode") {
            SectionHeader(
                title = if (routeCounts == null) {
                    "胶囊三态 · 点按循环"
                } else {
                    "胶囊三态 · 代理 ${routeCounts[PerAppRoute.PROXY] ?: 0}" +
                        " · 直连 ${routeCounts[PerAppRoute.DIRECT] ?: 0}" +
                        " · 绕过 ${routeCounts[PerAppRoute.BYPASS] ?: 0}"
                },
            )
            GlassGroup {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "点按右侧胶囊循环：代理（进隧道按规则走代理）→ 直连（不走代理、系统网络直连，仍留在名单内）→ 绕过（完全不进 VPN 隧道）。" +
                            "现阶段直连与绕过均不进隧道，区别在名单语义；隧道内直连规则待维护者接入内核后区分。",
                        color = c.text2,
                        fontSize = 12.5.sp,
                    )
                    if (proxyOnlyEmpty) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "当前为旧「仅代理勾选」名单且没有任何应用为代理：此状态无法生效，连接时会回退为全部走代理并在日志告警，请把需要的应用点为代理。",
                            color = c.bad,
                            fontSize = 12.5.sp,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "批量设置当前列表（${visible.size} 个，含搜索/筛选结果）：",
                        color = c.text2,
                        fontSize = 12.5.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillChip("全部代理", false) {
                            update(
                                PerAppProxyStore.withRoute(
                                    config, visible.map { it.packageName }, PerAppRoute.PROXY,
                                ),
                            )
                        }
                        PillChip("全部直连", false) {
                            update(
                                PerAppProxyStore.withRoute(
                                    config, visible.map { it.packageName }, PerAppRoute.DIRECT,
                                ),
                            )
                        }
                        PillChip("全部绕过", false) {
                            update(
                                PerAppProxyStore.withRoute(
                                    config, visible.map { it.packageName }, PerAppRoute.BYPASS,
                                ),
                            )
                        }
                    }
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
            val route = PerAppProxyStore.routeFor(config, app.packageName)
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
                    RouteCapsule(route = route) {
                        update(PerAppProxyStore.cycled(config, app.packageName))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        item(key = "note") {
            InfoNote("修改后重新连接生效。免 Root 模式经 VpnService 黑白名单应用；轻羽自身永远不进入 VPN，避免控制器与远控链路死锁。已卸载应用的包名会被自动忽略。旧黑白名单已选不会丢失：黑名单勾选显示为绕过、白名单勾选显示为代理，点按胶囊即在此基础上调整。")
        }
    }
}

/** PERAPP-145 三态胶囊：代理=主题色、直连=绿、绕过=橙，点按循环到下一态。 */
@Composable
private fun RouteCapsule(route: PerAppRoute, onClick: () -> Unit) {
    val c = LocalQyColors.current
    val (label, fg, bg) = when (route) {
        PerAppRoute.PROXY -> Triple("代理", c.accent, c.accentSoft)
        PerAppRoute.DIRECT -> Triple("直连", c.ok, c.okSoft)
        PerAppRoute.BYPASS -> Triple("绕过", c.warn, c.warnSoft)
    }
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(bg)
            .border(0.5.dp, fg, shape)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
