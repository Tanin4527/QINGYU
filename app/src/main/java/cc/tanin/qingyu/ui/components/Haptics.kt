package cc.tanin.qingyu.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * v0.3.3 · 全局触感震动总开关（由 MainActivity 根组合从 AppState.hapticsEnabled 注入）。
 * 关闭后 [rememberQyHaptics] 创建的所有触感实例立即静默，无需逐页改动。
 */
val LocalQyHapticsEnabled = staticCompositionLocalOf { true }

/**
 * v0.3.3 · 轻羽全局触感反馈（iOS / Loon 手感）。
 *
 * 统一基于 Compose [LocalHapticFeedback] 封装三种克制的触感，避免每个页面各自持有 feedback：
 * - [tick]：轻触（点选成员、切换 Tab、过滤标签、下拉越过触发阈值时的「吸附」）；
 * - [confirm]：确认（电源开关连接 / 断开、策略切换、触发测速、下拉松手刷新）；
 * - [warn]：警示（规则长按菜单、删除 / 清空确认）。
 *
 * [enabled] 默认读取 [LocalQyHapticsEnabled]（设置 → 外观与主题 →「触感震动反馈」），
 * 关闭时全部调用变为空操作，重新打开即时恢复。
 */
@Stable
class QyHaptics(private val perform: (HapticFeedbackType) -> Unit) {

    /** 清脆短促的轻触：选择 / 切换 / 阈值吸附。 */
    fun tick() {
        perform(HapticFeedbackType.TextHandleMove)
    }

    /** 略重的确认触感：电源开关、策略切换、测速。 */
    fun confirm() {
        perform(HapticFeedbackType.LongPress)
    }

    /** 警示触感：长按菜单、删除 / 清空。 */
    fun warn() {
        perform(HapticFeedbackType.LongPress)
    }
}

/** 在 Composable 中取得 [QyHaptics]；同一组合内记住，不重复分配。 */
@Composable
fun rememberQyHaptics(enabled: Boolean = LocalQyHapticsEnabled.current): QyHaptics {
    val feedback = LocalHapticFeedback.current
    val currentEnabled by rememberUpdatedState(enabled)
    return remember(feedback) {
        QyHaptics { type ->
            if (currentEnabled) runCatching { feedback.performHapticFeedback(type) }
        }
    }
}
