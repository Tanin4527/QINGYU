package cc.tanin.qingyu.core.icon

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import cc.tanin.qingyu.core.engine.DiagLog

/**
 * 4 套可切换的 Loon 风格桌面图标（v0.2.1）。
 *
 * Manifest 中声明了 4 个指向 `.MainActivity` 的 `<activity-alias>`（MainActivity 本身不带 LAUNCHER），
 * 同一时刻只启用其中一个别名，桌面永远只有一个图标：
 * - `dark`  · 冰蓝暗夜（默认，`#10141C` 底）
 * - `light` · 纯白浅昼（`#F5F7FB` 底）
 * - `glass` · 液态玻璃（`#0B101A` 底）
 * - `gold`  · 曜石香槟金（`#0A0C10` 底）
 *
 * 切换通过 `PackageManager.setComponentEnabledSetting(..., ENABLED / DISABLED, DONT_KILL_APP)` 完成：
 * 先启用目标别名，再禁用其他别名，避免出现「桌面一个图标都没有」的瞬间。
 * 当前状态已是目标图标时直接跳过，不做无意义的组件状态写入（避免每次启动都让桌面刷新图标）。
 */
object AppIconManager {

    data class Option(val key: String, val label: String, val alias: String)

    val OPTIONS: List<Option> = listOf(
        Option("dark", "冰蓝暗夜", "MainActivityDark"),
        Option("light", "纯白浅昼", "MainActivityLight"),
        Option("glass", "液态玻璃", "MainActivityGlass"),
        Option("gold", "曜石香槟金", "MainActivityGold"),
    )

    const val DEFAULT_KEY = "dark"

    val KEYS: List<String> = OPTIONS.map { it.key }

    fun isValid(key: String?): Boolean = key != null && OPTIONS.any { it.key == key }

    fun label(key: String): String = OPTIONS.firstOrNull { it.key == key }?.label ?: key

    private fun component(context: Context, opt: Option): ComponentName =
        ComponentName(context.packageName, context.packageName + "." + opt.alias)

    private fun settingOf(pm: PackageManager, comp: ComponentName): Int =
        runCatching { pm.getComponentEnabledSetting(comp) }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)

    /** Manifest 默认只有 dark 启用：COMPONENT_ENABLED_STATE_DEFAULT 对 dark 视为启用，其余视为禁用。 */
    private fun isEffectivelyEnabled(key: String, setting: Int): Boolean = when (setting) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
        else -> key == DEFAULT_KEY
    }

    /** 应用图标别名（幂等）：已是目标状态则什么都不做；返回 true 表示发生了实际切换。 */
    fun apply(context: Context, iconKey: String): Boolean {
        val key = if (isValid(iconKey)) iconKey else DEFAULT_KEY
        val pm = context.packageManager
        val settings = HashMap<String, Int>()
        OPTIONS.forEach { opt -> settings[opt.key] = settingOf(pm, component(context, opt)) }
        val targetEnabled = isEffectivelyEnabled(key, settings[key] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val others = OPTIONS.filter { it.key != key && isEffectivelyEnabled(it.key, settings[it.key] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) }
        if (targetEnabled && others.isEmpty()) return false

        val target = OPTIONS.first { it.key == key }
        if (!targetEnabled) {
            runCatching {
                pm.setComponentEnabledSetting(
                    component(context, target),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
        others.forEach { opt ->
            runCatching {
                pm.setComponentEnabledSetting(
                    component(context, opt),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
        DiagLog.add("APP", "应用图标 → ${label(key)}（alias ${target.alias} · 桌面图标稍后刷新）")
        return true
    }
}
