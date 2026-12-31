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

/**
 * PERAPP-145：单个应用的胶囊三态，点按按 代理 → 直连 → 绕过 循环。
 * - PROXY：进入 VPN，按规则走代理。
 * - DIRECT：不走代理、走系统网络直连，但仍保留在分应用名单内（切回代理即恢复）。
 * - BYPASS：完全绕过 VPN 隧道（应用看不到隧道）。
 * 现阶段 DIRECT 与 BYPASS 在 VpnService.Builder 层同为「不进隧道」；隧道内直连
 * （mihomo UID / PROCESS-NAME DIRECT 规则）需改 YamlExporter，超出本单 filesTouched，
 * 已在 PR 列为维护者跟进，界面文案如实说明这一边界，不冒充已区分。
 */
enum class PerAppRoute {
    PROXY, DIRECT, BYPASS;

    fun next(): PerAppRoute = when (this) {
        PROXY -> DIRECT
        DIRECT -> BYPASS
        BYPASS -> PROXY
    }
}

data class PerAppProxyConfig(
    val mode: PerAppProxyMode = PerAppProxyMode.OFF,
    val packages: Set<String> = emptySet(),
    /** PERAPP-145 胶囊三态的显式覆盖（包名 → 三态）；为空时完全沿用旧黑白名单派生，不丢已选。 */
    val routes: Map<String, PerAppRoute> = emptyMap(),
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
    private const val KEY_ROUTES = "routes"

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
        // PERAPP-145：显式三态覆盖优先于旧黑白名单派生。
        val explicitProxy = normalizePackages(
            config.routes.filterValues { it == PerAppRoute.PROXY }.keys,
        )
        val explicitNonProxy = normalizePackages(
            config.routes.filterValues { it != PerAppRoute.PROXY }.keys,
        )
        return when (config.mode) {
            // 默认进入 VPN：排除集 = 旧黑名单勾选（OFF 时为空）按覆盖增删。
            PerAppProxyMode.OFF, PerAppProxyMode.BYPASS -> {
                val legacyExcluded =
                    if (config.mode == PerAppProxyMode.BYPASS) selected else emptySet()
                PerAppProxyPlan(
                    disallowed = (legacyExcluded - explicitProxy + explicitNonProxy) + alwaysBypass,
                )
            }
            PerAppProxyMode.PROXY_ONLY -> {
                val allowed = (selected + explicitProxy - explicitNonProxy) - alwaysBypass
                if (allowed.isEmpty()) {
                    PerAppProxyPlan(disallowed = alwaysBypass, emptyProxyOnly = true)
                } else {
                    PerAppProxyPlan(allowed = allowed)
                }
            }
        }
    }

    /**
     * Root `/dev/tun` 模式写入 mihomo `tun` 段的分应用名单。
     * include 非空时写 `include-package`（白名单），否则写 `exclude-package`（黑名单）。
     */
    data class TunPackages(
        val include: List<String> = emptyList(),
        val exclude: List<String> = emptyList(),
    )

    /**
     * 把 [PerAppProxyPlan] 翻译成 Root TUN 的 include-package / exclude-package：
     * - 白名单（allowed 非空）：写 include-package = allowed − 自定义 YAML 原有 exclude − 自身；
     *   结果为空时（例如全部被自定义 exclude 排除）回退为 exclude-package = 自身 + 自定义 exclude。
     * - 其余：写 exclude-package = 自定义 YAML 原有 exclude + plan.disallowed + 自身。
     * 自身包名在任何情况下都不进 TUN。三态里的「直连」与「绕过」在 TUN 层同为不进隧道，
     * 与免 Root VpnService 的处理一致。
     */
    fun tunPackages(
        plan: PerAppProxyPlan,
        customExcludePackages: Collection<String>,
        selfPackage: String = "cc.tanin.qingyu",
    ): TunPackages {
        val self = selfPackage.trim()
        val custom = customExcludePackages.map { it.trim() }.filter { it.isNotEmpty() }
        if (plan.allowed.isNotEmpty()) {
            val include = (normalizePackages(plan.allowed) - custom.toSet() - self).toList()
            if (include.isNotEmpty()) return TunPackages(include = include)
            return TunPackages(exclude = (listOf(self) + custom).distinct())
        }
        val exclude = LinkedHashSet<String>()
        exclude.addAll(custom)
        exclude.addAll(plan.disallowed)
        exclude.add(self)
        return TunPackages(exclude = exclude.toList())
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

    /**
     * 某应用当前生效的三态：显式覆盖优先；否则由旧黑白名单派生
     * （OFF → 代理；黑名单勾选 → 绕过；白名单勾选 → 代理、未勾选 → 绕过），
     * 保证旧数据迁移后行为与已选名单不丢失。
     */
    fun routeFor(config: PerAppProxyConfig, pkg: String): PerAppRoute {
        val key = pkg.trim()
        config.routes[key]?.let { return it }
        val selected = key in normalizePackages(config.packages)
        return when (config.mode) {
            PerAppProxyMode.OFF -> PerAppRoute.PROXY
            PerAppProxyMode.BYPASS -> if (selected) PerAppRoute.BYPASS else PerAppRoute.PROXY
            PerAppProxyMode.PROXY_ONLY -> if (selected) PerAppRoute.PROXY else PerAppRoute.BYPASS
        }
    }

    /** 点按胶囊一次后的新配置：只写显式覆盖，旧 mode/packages 原样保留可回退。 */
    fun cycled(config: PerAppProxyConfig, pkg: String): PerAppProxyConfig {
        val key = pkg.trim()
        if (!isValidPackageName(key)) return config
        return config.copy(routes = config.routes + (key to routeFor(config, key).next()))
    }

    /** 批量把一批包名设为同一三态（当前列表批量操作用）。 */
    fun withRoute(
        config: PerAppProxyConfig,
        packages: Collection<String>,
        route: PerAppRoute,
    ): PerAppProxyConfig =
        config.copy(routes = config.routes + normalizePackages(packages).associateWith { route })

    /** 三态覆盖的持久化编码：「包名=ROUTE」字符串集；解码丢弃非法包名与未知三态。 */
    fun encodeRoutes(routes: Map<String, PerAppRoute>): Set<String> =
        routes.entries
            .filter { isValidPackageName(it.key) }
            .map { "${it.key.trim()}=${it.value.name}" }
            .toSortedSet()

    fun decodeRoutes(raw: Collection<String>): Map<String, PerAppRoute> =
        raw.mapNotNull { entry ->
            val pkg = entry.substringBefore('=', "").trim()
            val route = PerAppRoute.entries.firstOrNull {
                it.name == entry.substringAfter('=', "").trim().uppercase()
            }
            if (route != null && isValidPackageName(pkg)) pkg to route else null
        }.toMap()

    /** 是否已显式保存过（区分「默认 OFF」与「用户选了 OFF」）。 */
    fun isConfigured(context: Context): Boolean =
        prefs(context).contains(KEY_MODE)

    fun load(context: Context): PerAppProxyConfig {
        val p = prefs(context)
        return PerAppProxyConfig(
            mode = parseMode(p.getString(KEY_MODE, null)),
            packages = normalizePackages(p.getStringSet(KEY_PACKAGES, emptySet()) ?: emptySet()),
            routes = decodeRoutes(p.getStringSet(KEY_ROUTES, emptySet()) ?: emptySet()),
        )
    }

    fun save(context: Context, config: PerAppProxyConfig) {
        prefs(context).edit()
            .putString(KEY_MODE, config.mode.name)
            .putStringSet(KEY_PACKAGES, normalizePackages(config.packages))
            .putStringSet(KEY_ROUTES, encodeRoutes(config.routes))
            .apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
