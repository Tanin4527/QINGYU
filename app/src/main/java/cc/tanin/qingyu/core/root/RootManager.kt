package cc.tanin.qingyu.core.root

import cc.tanin.qingyu.core.engine.DiagLog
import java.util.concurrent.TimeUnit

/**
 * Root 模式能力（Magisk / KernelSU）的检测、授权请求与「计划文本」生成。
 *
 * - [requestRoot]：主动执行 `su -c id`（最长 30 秒），让 Magisk / KernelSU 真正弹出授权提示；
 * - [checkRoot]：只读检测 su 是否可用（状态展示 / 兜底）；
 * - 以下「计划文本」只生成将要执行的命令，**不执行**任何 CA 挂载、iptables / TPROXY 规则或 MITM 解密
 *   （0.2.0 的 mihomo 真内核只在 Root 模式下直开 /dev/tun；TPROXY 仅写入 tproxy-port，规则未执行）：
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

    data class RootStatus(
        val available: Boolean,
        val manager: String,
        val suPath: String,
        val detail: String,
    )

    /** UI-110：Magisk 安装目录；su 不在 PATH / 版本输出为空时靠它识别 Magisk。 */
    const val MAGISK_DIR = "/data/adb/magisk"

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
        val idOut = runSu(listOf("su", "-c", "id"), timeoutSeconds = 2)
        val hasId = idOut.contains("uid=0")
        val available = hasId || versionOut.isNotBlank()

        // MAGISK-113：/data/adb 普通 App 权限不可见，File.exists() 会静默误判为 false；
        // 已确认 uid=0 时改走 su 特权检测 /data/adb/{magisk,ksu,ap}。
        val managerDirs = if (hasId) detectManagerDirsPrivileged() else emptySet()
        val manager = managerName(
            versionOut, idOut, found, available,
            magiskDirDetected = hasMagiskDir() || "magisk" in managerDirs,
            ksuDirDetected = "ksu" in managerDirs,
            apDirDetected = "ap" in managerDirs,
        )
        val detail = when {
            available && manager == "Root" -> "已获得 Root 权限${if (versionOut.isNotBlank()) "（${versionOut.lineSequence().first()}）" else ""}"
            available -> "已获得 root（$manager${if (versionOut.isNotBlank()) " · ${versionOut.lineSequence().first()}" else ""}）"
            else -> "未检测到可用的 su（Magisk / KernelSU / APatch 均未响应）"
        }
        DiagLog.add("ROOT", "su 检测：$detail")
        return RootStatus(available, manager, found ?: "su", detail)
    }

    /**
     * 主动请求 Root 授权：执行 `su -c id`（最长等 30 秒），让 Magisk / KernelSU 真正弹出授权提示。
     *
     * 只有输出里出现 `uid=0` 才算授权成功；被拒绝 / 超时 / 无 su 都会如实返回 available=false 与原因。
     * 切换到 Root 模式、以 Root 模式启动应用、以及 Root 模式连接前都会调用它。
     */
    fun requestRoot(): RootStatus {
        DiagLog.add("ROOT", "正在请求 Root 授权（su -c id，请留意 Magisk / KernelSU 弹窗）…")
        val found = suPaths.firstOrNull { path -> runCatching { java.io.File(path).exists() }.getOrDefault(false) }
        val idOut = runSu(listOf("su", "-c", "id"), timeoutSeconds = 30)
        val granted = idOut.contains("uid=0")
        val versionOut = if (granted) runSu(listOf("su", "-v"), timeoutSeconds = 5) else ""
        // MAGISK-113：同 checkRoot，已授权后经 su 特权检测管理器目录。
        val managerDirs = if (granted) detectManagerDirsPrivileged() else emptySet()
        val manager = managerName(
            versionOut, idOut, found, granted,
            magiskDirDetected = hasMagiskDir() || "magisk" in managerDirs,
            ksuDirDetected = "ksu" in managerDirs,
            apDirDetected = "ap" in managerDirs,
        )
        val detail = if (granted && manager == "Root") {
            "已获得 Root 权限${if (versionOut.isNotBlank()) "（${versionOut.lineSequence().first()}）" else ""}"
        } else if (granted) {
            "已获得 Root 权限（$manager${if (versionOut.isNotBlank()) " · ${versionOut.lineSequence().first()}" else ""}）"
        } else {
            val reason = idOut.lineSequence().firstOrNull { it.isNotBlank() } ?: "su 无响应或已超时"
            "Root 授权未通过：$reason"
        }
        DiagLog.add("ROOT", "Root 授权结果：$detail")
        return RootStatus(granted, manager, found ?: "su", detail)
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
     * MAGISK-113：经 su 特权检测 /data/adb 下的管理器目录（magisk / ksu / ap），
     * 返回存在的目录名集合。普通 App 权限下 /data/adb 不可见，[hasMagiskDir] 的
     * File.exists() 会静默误判为 false，故已确认 uid=0 后必须走这条特权路径。
     * 调用方须已确认 uid=0，避免为检测额外触发授权弹窗；只读，不修改任何文件。
     */
    private fun detectManagerDirsPrivileged(): Set<String> {
        val out = runSu(
            listOf("su", "-c", "for d in magisk ksu ap; do [ -e /data/adb/\$d ] && echo \$d; done"),
            timeoutSeconds = 2,
        )
        return out.lineSequence().map { it.trim() }.filter { it in setOf("magisk", "ksu", "ap") }.toSet()
    }

    /**
     * UI-110：Root 方案识别。KernelSU / APatch 的显式信号（版本输出、su 路径）优先，
     * 避免残留的 Magisk 目录盖掉当前方案；其次 Magisk 版本 / su 路径 / [MAGISK_DIR] 目录；
     * 都检测不到但 su 可用时回落为通用「Root」，不可用为 "none"。
     */
    internal fun managerName(
        versionOut: String,
        idOut: String,
        found: String?,
        available: Boolean,
        magiskDirDetected: Boolean = false,
        ksuDirDetected: Boolean = false,
        apDirDetected: Boolean = false,
    ): String = when {
        // 显式信号（su -v / id / su 路径）优先于目录残留，避免旧方案目录盖掉当前方案
        versionOut.contains("KernelSU", ignoreCase = true) || idOut.contains("KSU") ||
            found?.contains("/ksu") == true -> "KernelSU"
        versionOut.contains("APatch", ignoreCase = true) || found?.contains("/ap") == true -> "APatch"
        versionOut.contains("Magisk", ignoreCase = true) || idOut.contains("magisk", ignoreCase = true) ||
            found?.contains("magisk") == true -> "Magisk"
        ksuDirDetected -> "KernelSU"
        apDirDetected -> "APatch"
        magiskDirDetected -> "Magisk"
        available -> "Root"
        else -> "none"
    }

    private fun runSu(cmd: List<String>, timeoutSeconds: Long = 2): String {
        return runCatching {
            val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val output = StringBuilder()
            val drain = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { reader ->
                        reader.forEachLine { line -> output.appendLine(line) }
                    }
                }
            }
            drain.isDaemon = true
            drain.start()
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroy()
                return@runCatching ""
            }
            drain.join(800)
            output.toString().trim()
        }.getOrDefault("")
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

    /** 生成 TPROXY 透明代理计划（需要 Root 模式 + TPROXY 开启，mihomo 监听 tproxy-port）。 */
    fun buildTproxyPlan(tproxyPort: Int = 7893, mark: Int = 0x2024): List<String> {
        return listOf(
            "ip rule add fwmark $mark/0xffffffff lookup 2024",
            "ip route add local default dev lo table 2024",
            "iptables -t mangle -N QINGYU_TPROXY",
            "iptables -t mangle -A QINGYU_TPROXY -d 0.0.0.0/8 -j RETURN",
            "iptables -t mangle -A QINGYU_TPROXY -d 10.0.0.0/8 -j RETURN",
            "iptables -t mangle -A QINGYU_TPROXY -d 127.0.0.0/8 -j RETURN",
            "iptables -t mangle -A QINGYU_TPROXY -d 172.16.0.0/12 -j RETURN",
            "iptables -t mangle -A QINGYU_TPROXY -d 192.168.0.0/16 -j RETURN",
            "iptables -t mangle -A QINGYU_TPROXY -p tcp -j TPROXY --on-port $tproxyPort --tproxy-mark $mark/0xffffffff",
            "iptables -t mangle -A QINGYU_TPROXY -p udp -j TPROXY --on-port $tproxyPort --tproxy-mark $mark/0xffffffff",
            "iptables -t mangle -A OUTPUT -p tcp -j QINGYU_TPROXY",
            "iptables -t mangle -A OUTPUT -p udp -j QINGYU_TPROXY",
            "# 退出时：iptables -t mangle -D OUTPUT -j QINGYU_TPROXY; iptables -t mangle -F QINGYU_TPROXY; iptables -t mangle -X QINGYU_TPROXY",
        )
    }
}
