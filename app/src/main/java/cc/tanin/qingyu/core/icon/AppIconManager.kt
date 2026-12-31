package cc.tanin.qingyu.core.icon

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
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
 * 先启用目标别名，避免出现「桌面一个图标都没有」的瞬间。
 * 当前状态已是目标图标时直接跳过，不做无意义的组件状态写入（避免每次启动都让桌面刷新图标）。
 *
 * APPEAR-146：部分机型在前台禁用「当前入口别名」时，即使带 DONT_KILL_APP 也会把正在运行的
 * Activity 退到桌面。因此旧别名的禁用延迟到 App 全部 Activity 停止（退到后台）后再执行；
 * 切换当下只启用新别名并保存选择，短暂双图标在离开 App 后自动收敛为一个。若进程在退后台前
 * 被强杀，下次启动 apply() 会再次登记待禁用别名，离开 App 后同样收敛。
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

    // 待禁用的旧别名 key（前台不禁用，避免把当前 Activity 退到桌面，见类注释）。
    private val pendingDisable = LinkedHashSet<String>()
    private var lifecycleRegistered = false
    // 已 started 未 stopped 的 Activity 集合。本应用是单 Activity：注册回调时它可能已在前台
    // （其 onStarted 不会补发），故 onStopped 时集合为空即视为退到后台；旋转时新实例先
    // started、旧实例后 stopped，集合非空，不会误触发。
    private val startedActivities = HashSet<Activity>()

    /** 应用图标别名（幂等）：已是目标状态则什么都不做；返回 true 表示发生了实际切换。 */
    fun apply(context: Context, iconKey: String): Boolean {
        val key = if (isValid(iconKey)) iconKey else DEFAULT_KEY
        val pm = context.packageManager
        val settings = HashMap<String, Int>()
        OPTIONS.forEach { opt -> settings[opt.key] = settingOf(pm, component(context, opt)) }
        val targetEnabled = isEffectivelyEnabled(key, settings[key] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val others = OPTIONS.filter { it.key != key && isEffectivelyEnabled(it.key, settings[it.key] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) }
        synchronized(this) {
            // 目标若曾被登记待禁用（用户切回），先撤销登记。
            pendingDisable.remove(key)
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
            if (others.isNotEmpty()) {
                val app = context.applicationContext as? Application
                if (app != null) {
                    // 前台只登记，退到后台再禁用旧别名，避免切换时退出到桌面。
                    others.forEach { pendingDisable.add(it.key) }
                    registerLifecycleLocked(app)
                } else {
                    // 无 Application 可挂生命周期（理论上不发生）：退回立即禁用，保证只有一个入口。
                    others.forEach { opt -> disableAlias(context, opt) }
                }
            }
            DiagLog.add("APP", "应用图标 → ${label(key)}（alias ${target.alias} · 旧入口离开 App 后移除）")
            return true
        }
    }

    private fun disableAlias(context: Context, opt: Option) {
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                component(context, opt),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    /** 须在 synchronized(this) 内调用；只注册一次。 */
    private fun registerLifecycleLocked(app: Application) {
        if (lifecycleRegistered) return
        lifecycleRegistered = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                synchronized(this@AppIconManager) { startedActivities.add(activity) }
            }

            override fun onActivityStopped(activity: Activity) {
                val toDisable: List<Option>
                synchronized(this@AppIconManager) {
                    startedActivities.remove(activity)
                    if (startedActivities.isNotEmpty() || pendingDisable.isEmpty()) return
                    toDisable = OPTIONS.filter { it.key in pendingDisable }
                    pendingDisable.clear()
                }
                // App 已退到后台，此时禁用旧别名不会打断前台使用。
                toDisable.forEach { opt -> disableAlias(app, opt) }
                if (toDisable.isNotEmpty()) {
                    DiagLog.add("APP", "旧桌面图标入口已移除：${toDisable.joinToString { it.alias }}")
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
