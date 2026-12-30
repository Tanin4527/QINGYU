package cc.tanin.qingyu.core.vpn

import android.content.Context

/**
 * APP-128：分应用代理（黑白名单）独立存储。
 *
 * 独立于 QingyuConfig / AppState（避免与配置模型碰撞）：SharedPreferences 持久化
 * mode（OFF / BYPASS / PROXY_ONLY）与 packages（包名集合）。
 * 校验、过滤与「应用规划」均为纯 Kotlin 函数，便于 JVM 单测（见 PerAppProxyTest）。
 */
enum class PerAppProxyMode { OFF, BYPASS, PROXY_ONLY }

data class PerAppProxyConfig(
    val mode: PerAppProxyMode = PerAppProxyMode.OFF,
    val packages: Set<String> = emptySet(),
)

/** 把配置翻译成 VpnService.Builder 的调用计划；allowed 与 disallowed 永不同时非空（Android 禁止混用）。 */
data class PerAppProxyPlan(
    val allowed: Set<String> = emptySet(),
    val disallowed: Set<String> = emptySet(),
    /** PROXY_ONLY 但勾选为空（或只勾了自身/保护包）：Builder 无法表达「谁都不许」，调用方须告警并回退。 */
    val emptyProxyOnly: Boolean = false,
)

object PerAppProxyStore {
    private const val PREFS = "per_app_proxy"
    private const val KEY_MODE = "mode"
    private const val KEY_PACKAGES = "packages"

    // 包名：至少两段、每段字母/下划线开头、其后字母数字下划线（与 Android 包名规则一致的保守子集）。
    private val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun isValidPackageName(pkg: String): Boolean = PACKAGE_REGEX.matches(pkg.trim())

    /** 去空白、丢非法、去重；保持稳定排序便于展示与比对。 */
    fun normalizePackages(packages: Collection<String>): Set<String> =
        packages.map { it.trim() }.filter { isValidPackageName(it) }.toSortedSet()

    fun parseMode(raw: String?): PerAppProxyMode =
        PerAppProxyMode.entries.firstOrNull { it.name == raw?.trim()?.uppercase() } ?: PerAppProxyMode.OFF

    /**
     * 纯规划函数：
     * - OFF：仅排除自身与保护包（远控链路在本应用进程内，排除自身即防死锁/回环）。
     * - BYPASS（黑名单）：勾选包 + 自身 + 保护包走直连（addDisallowedApplication）。
     * - PROXY_ONLY（白名单）：仅勾选包进入 VPN（addAllowedApplication）；自身/保护包永不进白名单，
     *   未勾选应用天然不进 VPN，远控链路不受阻断。勾选为空时置 emptyProxyOnly。
     */
    fun plan(
        config: PerAppProxyConfig,
        selfPackage: String,
        protectedPackages: Set<String> = emptySet(),
    ): PerAppProxyPlan {
        val selected = normalizePackages(config.packages)
        val alwaysBypass = normalizePackages(protectedPackages + selfPackage)
        return when (config.mode) {
            PerAppProxyMode.OFF -> PerAppProxyPlan(disallowed = alwaysBypass)
            PerAppProxyMode.BYPASS -> PerAppProxyPlan(disallowed = selected + alwaysBypass)
            PerAppProxyMode.PROXY_ONLY -> {
                val allowed = selected - alwaysBypass
                if (allowed.isEmpty()) {
                    PerAppProxyPlan(disallowed = alwaysBypass, emptyProxyOnly = true)
                } else {
                    PerAppProxyPlan(allowed = allowed)
                }
            }
        }
    }

    /**
     * 与旧版示例开关（AppState.appBypass）的衔接：用户从未在本页保存过（未 configured）时
     * 沿用旧绕过名单，避免升级后行为突变；一旦显式保存（含选 OFF），以本存储为准。
     */
    fun resolvePlan(
        config: PerAppProxyConfig,
        configured: Boolean,
        legacyBypassPackages: Collection<String>,
        selfPackage: String,
        protectedPackages: Set<String> = emptySet(),
    ): PerAppProxyPlan = if (configured) {
        plan(config, selfPackage, protectedPackages)
    } else {
        plan(
            PerAppProxyConfig(PerAppProxyMode.BYPASS, normalizePackages(legacyBypassPackages)),
            selfPackage,
            protectedPackages,
        )
    }

    /** 是否已显式保存过（区分「默认 OFF」与「用户选了 OFF」）。 */
    fun isConfigured(context: Context): Boolean =
        prefs(context).contains(KEY_MODE)

    fun load(context: Context): PerAppProxyConfig {
        val p = prefs(context)
        return PerAppProxyConfig(
            mode = parseMode(p.getString(KEY_MODE, null)),
            packages = normalizePackages(p.getStringSet(KEY_PACKAGES, emptySet()) ?: emptySet()),
        )
    }

    fun save(context: Context, config: PerAppProxyConfig) {
        prefs(context).edit()
            .putString(KEY_MODE, config.mode.name)
            .putStringSet(KEY_PACKAGES, normalizePackages(config.packages))
            .apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
