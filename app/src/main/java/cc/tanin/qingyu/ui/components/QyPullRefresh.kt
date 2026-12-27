@file:OptIn(ExperimentalMaterial3Api::class)

package cc.tanin.qingyu.ui.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import cc.tanin.qingyu.ui.theme.LocalQyColors
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * v0.3.3 · 统一的下拉刷新容器（Material 3 [PullToRefreshBox] + 轻羽触感）。
 *
 * - 指示器沿用 Material 3 默认圆形进度并套上轻羽主题色（`surface` 底 + `accent` 进度）；
 * - 下拉越过触发阈值（`state.distanceFraction >= 1f`）的一瞬间给一次清脆轻触，形成「吸附」手感；
 * - 松手触发刷新时给一次确认触感，再调用 [onRefresh]。
 *
 * 内容必须是可滚动组件（LazyColumn / verticalScroll），否则手势不会生效。
 */
@Composable
fun QyPullRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = LocalQyColors.current
    val haptics = rememberQyHaptics()
    val state = rememberPullToRefreshState()
    val currentOnRefresh by rememberUpdatedState(onRefresh)

    // 越过阈值时吸附一次：distanceFraction 从 <1 变 >=1 才触发，回落 / 刷新后重新武装
    LaunchedEffect(state) {
        snapshotFlow { state.distanceFraction >= 1f }
            .distinctUntilChanged()
            .collect { armed -> if (armed) haptics.tick() }
    }

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = {
            haptics.confirm()
            currentOnRefresh()
        },
        modifier = modifier,
        state = state,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = state,
                isRefreshing = isRefreshing,
                modifier = Modifier.align(Alignment.TopCenter),
                containerColor = c.surface,
                color = c.accent,
            )
        },
        content = content,
    )
}
