package cc.tanin.qingyu.core.root

import cc.tanin.qingyu.core.engine.DiagLog
import java.util.concurrent.TimeUnit

/**
 * Root 模式能力（Magisk / KernelSU）的检测、授权请求与「计划文本」生成。
 *
 * - [requestRoot]：主动执行 `su -c id`（最长 30 秒），让 Magisk / KernelSU 真正弹出授权提示；
 * - [checkRoot]：只读检测 su 是否可用（状态展示 / 兜底）；
 * - [installSystemCa] / [uninstallSystemCa]（MITM-155）：用户显式开启 HTTPS 解密并确认后，
 *   经 su 把本机 CA 以临时 bind mount 挂入系统证书目录（不改系统分区，卸载 / 重启即恢复）；
 * - [applyTproxy] / [removeTproxy]（FEAT-193）：用户在 Root 模式显式开启 TPROXY 后，
 *   内核就绪时经 su 下发 mangle 规则（本机 OUTPUT 打标 → 策略路由回 lo →
 *   PREROUTING TPROXY 交 mihomo tproxy-port），关闭 / 断开时完整清理自建链；
 *   与 Root 直开 /dev/tun 互斥（二选一，见 MihomoEngine 运行时配置生成）。
 *   除系统 CA 与 TPROXY 外，以下「计划文本」只生成命令、不自动执行：
 *
 * 1. 系统级 CA 自动挂载（Magisk / KernelSU 模块）：
 *    - 证书需要同时覆盖 `/system/etc/security/cacerts/<hash>.0` 与
 *      APEX Conscrypt `/apex/com.android.conscrypt/cacerts/<hash>.0`（Android 14+ 实际信任的是 APEX 目录）；
 *    - 常见做法是先把原目录复制到 tmpfs，再把自己签发的 CA 加进去，用 `mount --bind` 叠加回原位，
 *      退出时卸载并恢复，不修改系统分区。
 * 2. TPROXY 透明代理（不占用 VPN 图标）：
 *    - 本机流量走 `iptables -t mangle -A OUTPUT ... -j TPROXY`；
 *    - 来自其他设备的流量用 PREROUTING；mihomo 侧监听 `tproxy-port`；
 *    - 结束时要完整清理对应链（只清理自己创建的链，避免误伤系统或其他模块规则）。
 * 3. 银行 / 支付 App SSL Pinning 默认绕过：
 *    - 默认把常见银行与支付包名排除在 MITM 之外（见 [defaultPinBypassPackages]）；
 *    - Pinning 严格的 App 仍需另行处理（frida / 定制模块），轻羽不承诺绕过一切 Pinning。
 */
object RootManager {

    /** FIX-197：Root 授权失败分类，界面据此给人话引导（如未弹窗时手动开启）。 */
    enum class RootFailure { NONE, DENIED, TIMEOUT, SU_MISSING, UNKNOWN }

    data class RootStatus(
        val available: Boolean,
        val manager: String,
        val suPath: String,
        val detail: String,
        val failure: RootFailure = RootFailure.NONE,
    )

    /** UI-110：Magisk 安装目录；su 不在 PATH / 版本输出为空时靠它识别 Magisk。 */
    const val MAGISK_DIR = "/data/adb/magisk"

    /**
     * ROOT-136：已知 Root 管理器包名 -> 显示名，顺序即多包共存时的细化优先级。
     * SukiSU Nova / KernelSU Next 等变体的 `su -v` 往往只报通用名（如 `3.0.0:KernelSU`），
     * 须靠管理器包名区分；Kitsune Mask 隐藏后包名随机，此时回落版本关键词。
     */
    val knownManagerPackages: Map<String, String> = linkedMapOf(
        "com.sukisu.nova" to "SukiSU Nova",
        "com.sukisu.ultra" to "SukiSU Ultra",
        "com.rifsxd.ksunext" to "KernelSU Next",
        "io.github.huskydg.magisk" to "Kitsune Mask",
        "me.weishu.kernelsu" to "KernelSU",
        "me.bmax.apatch" to "APatch",
        "com.topjohnwu.magisk" to "Magisk",
        "com.topjohnwu.magisk.debug" to "Magisk",
    )

    private val suPaths = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/data/adb/magisk/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
    )

    /** 系统 CA 需要写入的两个目录（Android 14+ 以 APEX Conscrypt 为准）。 */
    val systemCaDirs = listOf(
        "/system/etc/security/cacerts",
        "/apex/com.android.conscrypt/cacerts",
    )

    /** 银行 / 支付类 App 的默认 MITM 绕过名单（仅包名，本机比对）。 */
    val defaultPinBypassPackages = listOf(
        "com.eg.android.AlipayGphone",   // 支付宝
        "com.tencent.mm",                // 微信
        "com.unionpay",                  // 云闪付
        "com.icbc",                      // 工商银行
        "com.chinamworld.main",          // 建设银行
        "com.android.bankabc",           // 农业银行
        "com.bankcomm.Bankcomm",         // 交通银行
        "com.cmbchina.ccd.pluto.cmbActivity", // 招商银行
        "com.cgbchina.xpt",              // 广发银行
        "com.spdb.mobilebank.per",       // 浦发银行
    )

    /**
     * 只读检测 Magisk / KernelSU 的 `su` 是否可用（用于状态展示 / 兜底）。
     * 会尝试 `su -v` 与 `su -c id`（各 2 秒超时），不会修改任何系统文件。
     */
    fun checkRoot(): RootStatus {
        val found = suPaths.firstOrNull { path -> runCatching { java.io.File(path).exists() }.getOrDefault(false) }
        val versionOut = runSu(listOf("su", "-v"), timeoutSeconds = 2)
        val versionCodeOut = runSu(listOf("su", "-V"), timeoutSeconds = 2)
        val idResult = runSuDetailed(listOf("su", "-c", "id"), timeoutSeconds = 2)
        val idOut = idResult.output
        val hasId = idOut.contains("uid=0")
        val available = hasId || versionOut.isNotBlank()

        // MAGISK-113：/data/adb 普通 App 权限不可见，File.exists() 会静默误判为 false；
        // 已确认 uid=0 时改走 su 特权检测 /data/adb 目录特征与管理器包名（ROOT-136）。
        val (managerDirs, installedPackages) =
            if (hasId) detectManagerSignalsPrivileged() else emptySet<String>() to emptySet<String>()
        val manager = managerName(
            versionOut, idOut, found, available,
            magiskDirDetected = hasMagiskDir() || "magisk" in managerDirs,
            ksuDirDetected = "ksu" in managerDirs,
            apDirDetected = "ap" in managerDirs,
            versionCodeOut = versionCodeOut,
            managerDirs = managerDirs,
            installedPackages = installedPackages,
        )
        val detail = when {
            available && manager == "Root" -> "已获得 Root 权限${if (versionOut.isNotBlank()) "（${versionOut.lineSequence().first()}）" else ""}"
            available -> "已获得 root（$manager${if (versionOut.isNotBlank()) " · ${versionOut.lineSequence().first()}" else ""}）"
            else -> "未检测到可用的 su（Magisk / KernelSU / APatch 均未响应）"
        }
        DiagLog.add("ROOT", "su 检测：$detail")
        val failure = if (hasId) RootFailure.NONE
            else classifyRootFailure(idResult.exit, idOut, idResult.timedOut, idResult.launchFailed)
        return RootStatus(available, manager, found ?: "su", detail, failure)
    }

    /**
     * 主动请求 Root 授权：执行 `su -c id`（最长等 30 秒），让 Magisk / KernelSU 真正弹出授权提示。
     *
     * 只有输出里出现 `uid=0` 才算授权成功；被拒绝 / 超时 / 无 su 都会如实返回 available=false 与原因。
     * 切换到 Root 模式、以 Root 模式启动应用、以及 Root 模式连接前都会调用它。
     */
    // FIX-197：并发多次请求 su（切模式 / 启动 / 连接前）会让 Magisk 把后到请求
    // 静默拒绝甚至记为拒绝；串行化后后到者等首个完成，已授权时立即 uid=0 返回。
    private val requestLock = Any()

    fun requestRoot(): RootStatus = synchronized(requestLock) { requestRootLocked() }

    private fun requestRootLocked(): RootStatus {
        DiagLog.add("ROOT", "正在请求 Root 授权（su -c id，请留意 Magisk / KernelSU 弹窗）…")
        val found = suPaths.firstOrNull { path -> runCatching { java.io.File(path).exists() }.getOrDefault(false) }
        val idResult = runSuDetailed(listOf("su", "-c", "id"), timeoutSeconds = 30)
        val idOut = idResult.output
        val granted = idOut.contains("uid=0")
        val versionOut = if (granted) runSu(listOf("su", "-v"), timeoutSeconds = 5) else ""
        val versionCodeOut = if (granted) runSu(listOf("su", "-V"), timeoutSeconds = 5) else ""
        // MAGISK-113：同 checkRoot，已授权后经 su 特权检测管理器目录与包名（ROOT-136）。
        val (managerDirs, installedPackages) =
            if (granted) detectManagerSignalsPrivileged() else emptySet<String>() to emptySet<String>()
        val manager = managerName(
            versionOut, idOut, found, granted,
            magiskDirDetected = hasMagiskDir() || "magisk" in managerDirs,
            ksuDirDetected = "ksu" in managerDirs,
            apDirDetected = "ap" in managerDirs,
            versionCodeOut = versionCodeOut,
            managerDirs = managerDirs,
            installedPackages = installedPackages,
        )
        val detail = if (granted && manager == "Root") {
            "已获得 Root 权限${if (versionOut.isNotBlank()) "（${versionOut.lineSequence().first()}）" else ""}"
        } else if (granted) {
            "已获得 Root 权限（$manager${if (versionOut.isNotBlank()) " · ${versionOut.lineSequence().first()}" else ""}）"
        } else {
            rootFailureDetail(
                classifyRootFailure(idResult.exit, idOut, idResult.timedOut, idResult.launchFailed),
                idOut,
            )
        }
        DiagLog.add("ROOT", "Root 授权结果：$detail")
        val failure = if (granted) RootFailure.NONE
            else classifyRootFailure(idResult.exit, idOut, idResult.timedOut, idResult.launchFailed)
        return RootStatus(granted, manager, found ?: "su", detail, failure)
    }

    /**
     * FIX-197：把 su 失败归类（纯函数，可 JVM 单测）。卸载重装后 UID 变化、
     * 旧授权记录失效时 Magisk 常直接回 Permission denied 而不弹窗，须与
     * 超时（弹窗未及时确认）、无 su 区分开，界面才能给对引导。
     */
    internal fun classifyRootFailure(
        exit: Int,
        output: String,
        timedOut: Boolean = false,
        launchFailed: Boolean = false,
    ): RootFailure {
        if (output.contains("uid=0")) return RootFailure.NONE
        if (timedOut) return RootFailure.TIMEOUT
        val text = output.lowercase()
        return when {
            launchFailed || "no such file" in text || "not found" in text ||
                "cannot execute" in text -> RootFailure.SU_MISSING
            "permission denied" in text || "not allowed" in text ||
                "access denied" in text || "permission not granted" in text -> RootFailure.DENIED
            else -> RootFailure.UNKNOWN
        }
    }

    /** FIX-197：失败分类对应的人话说明（纯函数）；保留 su 原始尾行便于排查。 */
    internal fun rootFailureDetail(failure: RootFailure, rawOutput: String): String {
        val raw = rawOutput.lineSequence().lastOrNull { it.isNotBlank() }?.trim()
        val base = when (failure) {
            RootFailure.DENIED ->
                "Root 授权被拒绝：若未弹出授权窗口，可能是卸载重装后 UID 变化、旧授权记录已失效。" +
                    "请打开 Magisk → 超级用户，手动为轻羽开启授权（KernelSU / APatch 在其超级用户 / 授权管理中开启），再点「授权」"
            RootFailure.TIMEOUT ->
                "Root 授权超时：授权窗口可能未及时确认，或未弹窗。" +
                    "请打开 Magisk → 超级用户，手动为轻羽开启授权（KernelSU / APatch 在其超级用户 / 授权管理中开启），再点「授权」"
            RootFailure.SU_MISSING -> "未找到可用的 su：请确认已安装 Magisk / KernelSU / APatch 且 su 未被隐藏"
            RootFailure.UNKNOWN -> "Root 授权未通过"
            RootFailure.NONE -> "已获得 Root 权限"
        }
        return if (raw.isNullOrBlank() || raw in base) base else "$base（su 输出：$raw）"
    }

    /**
     * UI-110：检测 Magisk 目录 [MAGISK_DIR]（含其 su 入口）是否存在。
     * 只做只读存在性探测，不执行 su、不弹授权；[pathExists] 可注入便于单测。
     * SELinux 限制下普通应用可能看不到 /data/adb，此时返回 false 并回落其它信号。
     */
    fun hasMagiskDir(
        pathExists: (String) -> Boolean = { path -> runCatching { java.io.File(path).exists() }.getOrDefault(false) },
    ): Boolean = pathExists(MAGISK_DIR) || pathExists("$MAGISK_DIR/su")

    /**
     * MAGISK-113 / ROOT-136：经 su 特权检测 /data/adb 下的管理器目录特征
     * （magisk / ksu / ksud / ap / apd）与已知管理器包名（/data/user/0/<包名>），
     * 返回「目录名集合 to 包名集合」。普通 App 权限下 /data/adb 不可见，[hasMagiskDir] 的
     * File.exists() 会静默误判为 false，故已确认 uid=0 后必须走这条特权路径。
     * 调用方须已确认 uid=0，避免为检测额外触发授权弹窗；只读，不修改任何文件。
     */
    private fun detectManagerSignalsPrivileged(): Pair<Set<String>, Set<String>> {
        val packages = knownManagerPackages.keys.joinToString(" ")
        val script = "for d in magisk ksu ksud ap apd; do [ -e /data/adb/\$d ] && echo dir:\$d; done; " +
            "for p in $packages; do [ -e /data/user/0/\$p ] && echo pkg:\$p; done"
        val out = runSu(listOf("su", "-c", script), timeoutSeconds = 3)
        val dirs = out.lineSequence().map { it.trim() }
            .filter { it.startsWith("dir:") }.map { it.removePrefix("dir:") }
            .filter { it in setOf("magisk", "ksu", "ksud", "ap", "apd") }.toSet()
        val installed = out.lineSequence().map { it.trim() }
            .filter { it.startsWith("pkg:") }.map { it.removePrefix("pkg:") }
            .filter { it in knownManagerPackages }.toSet()
        return dirs to installed
    }

    /**
     * UI-110 / ROOT-136：Root 方案精准识别（纯函数，可 JVM 单测）。
     *
     * 优先级：① `su -v` / `su -V` / id / su 路径里的具体变体关键词
     * （SukiSU Nova、SukiSU Ultra、KernelSU Next、Kitsune Mask）；
     * ② 通用名（KernelSU / Magisk / APatch）再用同族管理器包名细化——
     * Nova / Next 的 su -v 只报通用 KernelSU，靠包名区分，残留的异族包名不参与；
     * ③ 无版本信号时依次看已知包名、/data/adb 目录特征；
     * ④ su 可用回落通用「Root」，不可用为 "none"。
     * 显式信号优先于目录残留，避免旧方案目录盖掉当前方案。
     */
    internal fun managerName(
        versionOut: String,
        idOut: String,
        found: String?,
        available: Boolean,
        magiskDirDetected: Boolean = false,
        ksuDirDetected: Boolean = false,
        apDirDetected: Boolean = false,
        versionCodeOut: String = "",
        managerDirs: Set<String> = emptySet(),
        installedPackages: Set<String> = emptySet(),
    ): String {
        val text = (versionOut + "\n" + versionCodeOut).lowercase()
        val id = idOut.lowercase()
        val path = found?.lowercase().orEmpty()
        val dirs = managerDirs + buildSet {
            if (magiskDirDetected) add("magisk")
            if (ksuDirDetected) add("ksu")
            if (apDirDetected) add("ap")
        }
        fun has(vararg needles: String): Boolean =
            needles.any { it in text || it in id || it in path }
        fun pkgName(vararg packages: String): String? =
            packages.firstOrNull { it in installedPackages }?.let { knownManagerPackages[it] }

        val ksuVersion = "kernelsu" in text || "sukisu" in text
        val magiskVersion = "magisk" in text
        val apatchVersion = "apatch" in text
        return when {
            // ① 具体变体关键词（先于通用名，如 "Magisk Kitsune"、"KernelSU Next"）
            has("sukisu nova", "sukisu-nova", "sukisu_nova", "com.sukisu.nova") -> "SukiSU Nova"
            has("sukisu ultra", "sukisu-ultra", "sukisu_ultra", "com.sukisu.ultra") -> "SukiSU Ultra"
            has("kernelsu next", "kernelsu-next", "kernelsu_next", "ksunext", "ksu-next", "com.rifsxd.ksunext") ||
                Regex("""\bksun\b""").containsMatchIn(text) -> "KernelSU Next"
            has("kitsune", "magisk delta", "io.github.huskydg.magisk") -> "Kitsune Mask"
            // ② 通用版本名 + 同族包名细化；裸 "sukisu" 为 Ultra 时代信号
            //    （Nova 的 su -v 只报通用 KernelSU，已由包名在上一行细化）
            ksuVersion -> pkgName("com.sukisu.nova", "com.sukisu.ultra", "com.rifsxd.ksunext", "me.weishu.kernelsu")
                ?: if ("sukisu" in text) "SukiSU Ultra" else "KernelSU"
            magiskVersion -> pkgName("io.github.huskydg.magisk", "com.topjohnwu.magisk", "com.topjohnwu.magisk.debug")
                ?: "Magisk"
            apatchVersion -> "APatch"
            // id 的 SELinux context / su 路径等次级显式信号
            "u:r:ksu:" in id || "/ksu" in path || "ksud" in path ->
                pkgName("com.sukisu.nova", "com.sukisu.ultra", "com.rifsxd.ksunext", "me.weishu.kernelsu") ?: "KernelSU"
            "u:r:magisk:" in id || "magisk" in path ->
                pkgName("io.github.huskydg.magisk", "com.topjohnwu.magisk", "com.topjohnwu.magisk.debug") ?: "Magisk"
            "u:r:apatch" in id || "/ap/" in path -> "APatch"
            // ③ 无显式信号：已知包名（按 knownManagerPackages 优先级），再看 /data/adb 目录特征
            else -> knownManagerPackages.entries.firstOrNull { it.key in installedPackages }?.value
                ?: when {
                    "ksu" in dirs || "ksud" in dirs -> "KernelSU"
                    "ap" in dirs || "apd" in dirs -> "APatch"
                    "magisk" in dirs -> "Magisk"
                    available -> "Root"
                    else -> "none"
                }
        }
    }

    private fun runSu(cmd: List<String>, timeoutSeconds: Long = 2): String =
        runSuResult(cmd, timeoutSeconds).second

    /** su 执行明细：退出码、合并后的 stdout+stderr、是否超时、是否根本没启动起来。 */
    private data class SuResult(
        val exit: Int,
        val output: String,
        val timedOut: Boolean = false,
        val launchFailed: Boolean = false,
    )

    /**
     * FIX-197：清理传给 su 的环境（纯函数，可单测）。应用进程继承的
     * LD_LIBRARY_PATH / LD_PRELOAD / CLASSPATH 等变量带进 su 子进程可能让
     * Magisk 静默拒绝或加载异常；只保留系统 PATH，其余敏感变量一律剔除。
     */
    internal fun cleanSuEnvironment(env: MutableMap<String, String>) {
        listOf("LD_LIBRARY_PATH", "LD_PRELOAD", "CLASSPATH")
            .forEach { env.remove(it) }
        env["PATH"] = "/system/bin:/system/xbin:/sbin:/su/bin:/data/adb/magisk:/data/adb/ksu/bin:/data/adb/ap/bin"
    }

    /** 同 [runSu]，但同时返回退出码（超时 / 启动失败为 -1）。 */
    private fun runSuResult(cmd: List<String>, timeoutSeconds: Long = 2): Pair<Int, String> {
        val result = runSuDetailed(cmd, timeoutSeconds)
        return result.exit to result.output
    }

    private fun runSuDetailed(cmd: List<String>, timeoutSeconds: Long = 2): SuResult {
        val process = try {
            val builder = ProcessBuilder(cmd).redirectErrorStream(true)
            cleanSuEnvironment(builder.environment())
            builder.start()
        } catch (e: Exception) {
            // su 不存在 / 不可执行：与「被拒绝」分开标记，界面引导才准确
            return SuResult(-1, e.message.orEmpty(), launchFailed = true)
        }
        // su -c 不读 stdin；立即关闭，避免 Magisk 端等输入而迟迟不弹窗/不返回
        runCatching { process.outputStream.close() }
        val output = StringBuilder()
        val drain = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { reader ->
                    reader.forEachLine { line -> synchronized(output) { output.appendLine(line) } }
                }
            }
        }
        drain.isDaemon = true
        drain.start()
        val finished = runCatching { process.waitFor(timeoutSeconds, TimeUnit.SECONDS) }
            .getOrDefault(false)
        if (!finished) {
            process.destroy()
            runCatching { process.waitFor(1, TimeUnit.SECONDS) }
            if (process.isAlive) process.destroyForcibly()
            drain.join(800)
            // 超时也保留已捕捉的 stderr（如 Permission denied），供失败分类
            return SuResult(-1, synchronized(output) { output.toString().trim() }, timedOut = true)
        }
        drain.join(800)
        return SuResult(process.exitValue(), synchronized(output) { output.toString().trim() })
    }

    // ---------------------------------------------------------------- 计划文本
    // 以下函数只生成「如果真机阶段要执行，将会执行什么」的文本，供日志/界面展示，绝不自动执行。

    /** 生成系统 CA 挂载计划（需要 Root 模式 + MITM 开启）。 */
    fun buildCaMountPlan(certHash: String): List<String> {
        val out = ArrayList<String>()
        out.add("mkdir -p /data/adb/qingyu/cacerts-tmp")
        listOf(systemCaDirs.first(), systemCaDirs.last()).forEach { dir ->
            out.add("cp -f $dir/* /data/adb/qingyu/cacerts-tmp/ 2>/dev/null || true")
            out.add("cp -f /data/adb/qingyu/ca/$certHash.0 /data/adb/qingyu/cacerts-tmp/$certHash.0")
            out.add("mount --bind /data/adb/qingyu/cacerts-tmp $dir")
        }
        out.add("# 退出时：umount " + systemCaDirs.last() + " && umount " + systemCaDirs.first())
        return out
    }

    // ---------------------------------------------------------------- TPROXY（FEAT-193）
    // 本机流量路径：mangle OUTPUT 自建链给非 root、非私网目的的 TCP/UDP 打 fwmark，
    // ip rule 把带标流量送进本地路由表（local default dev lo），回环进入
    // mangle PREROUTING 后由 QINGYU_TPROXY 链的 TPROXY 目标交给 mihomo
    // tproxy-port（IP_TRANSPARENT 监听）。TPROXY 目标只在 PREROUTING 有效，
    // 不能直接挂 OUTPUT，故本机流量必须走「OUTPUT 打标 + PREROUTING 接管」。
    // 内核以 root 运行，uid-owner 0 直接 RETURN 防出站回环；私网 / 回环目的不接管。
    // 只处理 IPv4（iptables）；IPv6 流量不经此链接管，界面文案须如实说明。

    /** TPROXY 接管链（挂 mangle PREROUTING）。 */
    const val TPROXY_CHAIN = "QINGYU_TPROXY"

    /** TPROXY 本机打标链（挂 mangle OUTPUT）。 */
    const val TPROXY_OUTPUT_CHAIN = "QINGYU_TPROXY_OUT"

    /** TPROXY fwmark（与策略路由表号同值，便于真机排查）。 */
    const val TPROXY_MARK = 0x2024

    /** TPROXY 策略路由表号。 */
    const val TPROXY_TABLE = 2024

    /** 私网 / 回环 / 保留目的网段：不接管，直接 RETURN。 */
    private val tproxyBypassCidrs = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16",
        "100.64.0.0/10", "172.16.0.0/12", "192.168.0.0/16", "224.0.0.0/4", "240.0.0.0/4",
    )

    /** TPROXY 下发 / 清理结果；[success] 只认退出码 0 且输出含成功标记。 */
    data class TproxyResult(
        val success: Boolean,
        val detail: String,
    )

    /**
     * 生成 TPROXY 规则计划（实际下发命令清单，供日志 / 单测核对；
     * [applyTproxy] 执行的是 [buildTproxyApplyScript]，内容与此一致并带清理前置）。
     */
    fun buildTproxyPlan(tproxyPort: Int = 7893, mark: Int = TPROXY_MARK): List<String> {
        require(tproxyPort in 1..65535) { "invalid tproxy port: $tproxyPort" }
        val out = ArrayList<String>()
        out.add("ip rule add fwmark $mark/0xffffffff lookup $TPROXY_TABLE")
        out.add("ip route add local default dev lo table $TPROXY_TABLE")
        out.add("iptables -t mangle -N $TPROXY_CHAIN")
        out.add("iptables -t mangle -A $TPROXY_CHAIN -p tcp -m mark --mark $mark/0xffffffff -j TPROXY --on-port $tproxyPort --tproxy-mark $mark/0xffffffff")
        out.add("iptables -t mangle -A $TPROXY_CHAIN -p udp -m mark --mark $mark/0xffffffff -j TPROXY --on-port $tproxyPort --tproxy-mark $mark/0xffffffff")
        out.add("iptables -t mangle -A PREROUTING -p tcp -j $TPROXY_CHAIN")
        out.add("iptables -t mangle -A PREROUTING -p udp -j $TPROXY_CHAIN")
        out.add("iptables -t mangle -N $TPROXY_OUTPUT_CHAIN")
        // 内核以 root 运行：其出站绝不能被再次接管（防回环）；已带标流量同样放行。
        out.add("iptables -t mangle -A $TPROXY_OUTPUT_CHAIN -m owner --uid-owner 0 -j RETURN")
        out.add("iptables -t mangle -A $TPROXY_OUTPUT_CHAIN -m mark --mark $mark/0xffffffff -j RETURN")
        tproxyBypassCidrs.forEach { cidr ->
            out.add("iptables -t mangle -A $TPROXY_OUTPUT_CHAIN -d $cidr -j RETURN")
        }
        out.add("iptables -t mangle -A $TPROXY_OUTPUT_CHAIN -p tcp -j MARK --set-mark $mark/0xffffffff")
        out.add("iptables -t mangle -A $TPROXY_OUTPUT_CHAIN -p udp -j MARK --set-mark $mark/0xffffffff")
        out.add("iptables -t mangle -A OUTPUT -p tcp -j $TPROXY_OUTPUT_CHAIN")
        out.add("iptables -t mangle -A OUTPUT -p udp -j $TPROXY_OUTPUT_CHAIN")
        return out
    }

    /**
     * 生成 TPROXY 清理脚本（纯文本，可单测）：只删自建链与自加的策略路由，
     * 每步容错（链不存在也成功），可重复执行；成功输出 QINGYU_TPROXY_REMOVED。
     */
    fun buildTproxyCleanupScript(mark: Int = TPROXY_MARK): String = buildString {
        appendLine("iptables -t mangle -D OUTPUT -p tcp -j $TPROXY_OUTPUT_CHAIN 2>/dev/null || true")
        appendLine("iptables -t mangle -D OUTPUT -p udp -j $TPROXY_OUTPUT_CHAIN 2>/dev/null || true")
        appendLine("iptables -t mangle -D PREROUTING -p tcp -j $TPROXY_CHAIN 2>/dev/null || true")
        appendLine("iptables -t mangle -D PREROUTING -p udp -j $TPROXY_CHAIN 2>/dev/null || true")
        appendLine("iptables -t mangle -F $TPROXY_OUTPUT_CHAIN 2>/dev/null || true")
        appendLine("iptables -t mangle -X $TPROXY_OUTPUT_CHAIN 2>/dev/null || true")
        appendLine("iptables -t mangle -F $TPROXY_CHAIN 2>/dev/null || true")
        appendLine("iptables -t mangle -X $TPROXY_CHAIN 2>/dev/null || true")
        appendLine("while ip rule del fwmark $mark/0xffffffff lookup $TPROXY_TABLE 2>/dev/null; do :; done")
        appendLine("ip route del local default dev lo table $TPROXY_TABLE 2>/dev/null || true")
        // 复查：OUTPUT/PREROUTING 无 QINGYU 跳转且自建链已不存在，全过才报成功，
        // 链删失败（如仍被引用）非零退出，不假报已清理。
        appendLine("iptables -t mangle -S OUTPUT 2>/dev/null | grep -q QINGYU_TPROXY && { echo QINGYU_TPROXY_REMOVE_FAILED; exit 1; } || true")
        appendLine("iptables -t mangle -S PREROUTING 2>/dev/null | grep -q QINGYU_TPROXY && { echo QINGYU_TPROXY_REMOVE_FAILED; exit 1; } || true")
        appendLine("iptables -t mangle -S $TPROXY_CHAIN >/dev/null 2>&1 && { echo QINGYU_TPROXY_REMOVE_FAILED; exit 1; } || true")
        appendLine("iptables -t mangle -S $TPROXY_OUTPUT_CHAIN >/dev/null 2>&1 && { echo QINGYU_TPROXY_REMOVE_FAILED; exit 1; } || true")
        appendLine("echo QINGYU_TPROXY_REMOVED")
    }.trimEnd()

    /**
     * 生成 TPROXY 下发脚本（纯文本，可单测）：先幂等清理旧链（防残留叠加），
     * 再 set -e 逐条下发 [buildTproxyPlan]，任一步失败整脚本非零退出，
     * 调用方据此回滚开关并清理部分规则；成功输出 QINGYU_TPROXY_APPLIED。
     */
    fun buildTproxyApplyScript(tproxyPort: Int = 7893, mark: Int = TPROXY_MARK): String = buildString {
        appendLine(buildTproxyCleanupScript(mark).removeSuffix("echo QINGYU_TPROXY_REMOVED").trimEnd())
        appendLine("set -e")
        buildTproxyPlan(tproxyPort, mark).forEach { appendLine(it) }
        appendLine("echo QINGYU_TPROXY_APPLIED")
    }.trimEnd()

    /** 判定 su 脚本结果（纯函数，可单测）：退出码 0 且含成功标记才算成功。 */
    internal fun tproxyResult(exit: Int, output: String, marker: String, action: String): TproxyResult {
        val success = exit == 0 && marker in output
        val detail = if (success) {
            "TPROXY $action 成功"
        } else {
            val tail = output.lineSequence().lastOrNull { it.isNotBlank() } ?: "su 无响应或已超时"
            "TPROXY $action 失败（exit=$exit）：$tail"
        }
        return TproxyResult(success, detail)
    }

    /**
     * 经 su 下发 TPROXY 规则。调用前须内核已就绪且 tproxy-port 在监听，
     * 否则被接管流量会打到无监听端口；失败时自动清理部分规则再返回，
     * 调用方必须回滚开关状态，不得展示假开启。
     */
    fun applyTproxy(tproxyPort: Int = 7893): TproxyResult {
        val script = runCatching { buildTproxyApplyScript(tproxyPort) }
            .getOrElse { return TproxyResult(false, "TPROXY 参数不合法：${it.message}") }
        DiagLog.add("ROOT", "正在下发 TPROXY 规则（$TPROXY_CHAIN → 127.0.0.1:$tproxyPort，IPv4）…")
        val (exit, output) = runSuResult(listOf("su", "-c", script), timeoutSeconds = 15)
        val result = tproxyResult(exit, output, "QINGYU_TPROXY_APPLIED", "规则下发")
        if (result.success) {
            DiagLog.add("ROOT", "TPROXY 规则已下发：OUTPUT 打标 → PREROUTING $TPROXY_CHAIN → tproxy-port $tproxyPort（与 /dev/tun 互斥）")
            return result
        }
        val cleanup = removeTproxy()
        val detail = result.detail + if (cleanup.success) "；部分规则已清理" else "；部分规则清理未确认：${cleanup.detail}"
        DiagLog.add("ROOT", detail)
        return TproxyResult(false, detail)
    }

    /** 经 su 清理 TPROXY 自建链与策略路由（幂等，链不存在也算成功）。 */
    fun removeTproxy(): TproxyResult {
        val (exit, output) = runSuResult(listOf("su", "-c", buildTproxyCleanupScript()), timeoutSeconds = 15)
        val result = tproxyResult(exit, output, "QINGYU_TPROXY_REMOVED", "规则清理")
        DiagLog.add("ROOT", if (result.success) "TPROXY 规则已清理（$TPROXY_CHAIN / $TPROXY_OUTPUT_CHAIN / 策略路由表 $TPROXY_TABLE）" else result.detail)
        return result
    }

    // ---------------------------------------------------------------- 系统 CA（MITM-155）
    // 以下安装 / 卸载只在用户显式开启 HTTPS 解密并确认后调用，绝不自动执行。
    // 做法：把 CA 证书拷到 /data/adb/qingyu/ca/<hash>.0，再为每个系统证书目录
    // 准备「原目录内容 + 本机 CA」的合并目录并 bind mount 叠加回原位；
    // 不修改系统分区，卸载 umount 即恢复，重启后挂载天然清除。
    // Android 14+ 实际信任 APEX Conscrypt 目录，两个目录都覆盖（存在的才挂）。
    // 已运行应用的 mount namespace 可能看不到新挂载，安装后应重启目标应用验证。

    /** 系统 CA 安装 / 卸载结果。 */
    data class SystemCaResult(
        val success: Boolean,
        val detail: String,
    )

    private val certHashPattern = Regex("""[0-9a-f]{8}""")

    /** 路径中不允许出现的 shell 元字符（防注入）。 */
    private val shellMetaChars = setOf('\'', '"', '\\', '$', '`', ';', '&', '|', '<', '>', '(', ')')

    /** 校验 subject_hash_old 格式（8 位小写十六进制），防脚本注入。 */
    fun isValidCertHash(certHash: String): Boolean = certHashPattern.matches(certHash)

    /**
     * 生成系统 CA 安装脚本（纯文本，可单测；[installSystemCa] 经 su 执行）。
     * [certSourcePath] 必须是应用私有目录里导出的 CA 证书文件路径，
     * 含 shell 元字符的路径直接拒绝。
     */
    fun buildSystemCaInstallScript(certSourcePath: String, certHash: String): String {
        require(isValidCertHash(certHash)) { "invalid cert hash: $certHash" }
        require(
            certSourcePath.startsWith("/") &&
                certSourcePath.none { it in shellMetaChars || it.isWhitespace() },
        ) { "invalid cert source path" }
        val fileName = "$certHash.0"
        return buildString {
            appendLine("set -e")
            appendLine("mkdir -p /data/adb/qingyu/ca")
            appendLine("cp -f '$certSourcePath' /data/adb/qingyu/ca/$fileName")
            appendLine("chmod 644 /data/adb/qingyu/ca/$fileName")
            systemCaDirs.forEachIndexed { index, dir ->
                val merged = "/data/adb/qingyu/cacerts-merged-$index"
                appendLine("if [ -d $dir ]; then")
                appendLine("  rm -rf $merged")
                appendLine("  mkdir -p $merged")
                appendLine("  cp -a $dir/. $merged/ 2>/dev/null || true")
                appendLine("  cp -f /data/adb/qingyu/ca/$fileName $merged/$fileName")
                appendLine("  chmod 644 $merged/$fileName")
                appendLine("  chcon u:object_r:system_file:s0 $merged/$fileName 2>/dev/null || true")
                appendLine("  mount --bind $merged $dir")
                appendLine("  [ -f $dir/$fileName ]")
                appendLine("fi")
            }
            appendLine("echo QINGYU_CA_INSTALLED")
        }.trimEnd()
    }

    /** 生成系统 CA 卸载脚本：umount 两个目录并删除本机 CA 文件。 */
    fun buildSystemCaUninstallScript(certHash: String): String {
        require(isValidCertHash(certHash)) { "invalid cert hash: $certHash" }
        val fileName = "$certHash.0"
        return buildString {
            // 逆序卸载；某目录未挂载时 umount 失败不阻断其余清理。
            systemCaDirs.reversed().forEach { dir ->
                appendLine("umount $dir 2>/dev/null || true")
            }
            appendLine("rm -f /data/adb/qingyu/ca/$fileName")
            systemCaDirs.indices.forEach { index ->
                appendLine("rm -f /data/adb/qingyu/cacerts-merged-$index/$fileName")
            }
            systemCaDirs.forEach { dir ->
                appendLine("if [ -d $dir ] && [ -f $dir/$fileName ]; then echo QINGYU_CA_STILL_PRESENT; exit 1; fi")
            }
            appendLine("echo QINGYU_CA_REMOVED")
        }.trimEnd()
    }

    /**
     * 一键安装系统证书（Root 机）。调用前须已确认 Root 授权与用户意愿；
     * 成功以脚本输出标记 + 退出码为准，失败如实返回原因尾行。
     */
    fun installSystemCa(certSourcePath: String, certHash: String): SystemCaResult {
        val script = runCatching { buildSystemCaInstallScript(certSourcePath, certHash) }
            .getOrElse { return SystemCaResult(false, "参数不合法：${it.message}") }
        if (!java.io.File(certSourcePath).isFile) {
            return SystemCaResult(false, "CA 证书文件不存在：$certSourcePath")
        }
        DiagLog.add("ROOT", "正在安装 MITM 系统证书（$certHash.0，临时挂载，不改系统分区）…")
        val (exit, output) = runSuResult(listOf("su", "-c", script), timeoutSeconds = 30)
        val success = exit == 0 && "QINGYU_CA_INSTALLED" in output
        val detail = if (success) {
            "系统证书已安装（$certHash.0）；请重启目标应用后验证，卸载或重启即可恢复"
        } else {
            val tail = output.lineSequence().lastOrNull { it.isNotBlank() } ?: "su 无响应或已超时"
            "系统证书安装失败（exit=$exit）：$tail"
        }
        DiagLog.add("ROOT", detail)
        return SystemCaResult(success, detail)
    }

    /** 一键卸载系统证书（Root 机）：umount 并删除本机 CA 文件。 */
    fun uninstallSystemCa(certHash: String): SystemCaResult {
        val script = runCatching { buildSystemCaUninstallScript(certHash) }
            .getOrElse { return SystemCaResult(false, "参数不合法：${it.message}") }
        DiagLog.add("ROOT", "正在卸载 MITM 系统证书（$certHash.0）…")
        val (exit, output) = runSuResult(listOf("su", "-c", script), timeoutSeconds = 30)
        val success = exit == 0 && "QINGYU_CA_REMOVED" in output
        val detail = if (success) {
            "系统证书已卸载（$certHash.0）"
        } else {
            val tail = output.lineSequence().lastOrNull { it.isNotBlank() } ?: "su 无响应或已超时"
            "系统证书卸载未确认（exit=$exit）：$tail；重启设备后临时挂载会自动清除"
        }
        DiagLog.add("ROOT", detail)
        return SystemCaResult(success, detail)
    }

    /** 系统证书目录里是否已有该 CA（只读文件探测，不执行 su）。 */
    fun isSystemCaInstalled(certHash: String): Boolean {
        if (!isValidCertHash(certHash)) return false
        return systemCaDirs.any { dir ->
            runCatching { java.io.File(dir, "$certHash.0").isFile }.getOrDefault(false)
        }
    }
}
