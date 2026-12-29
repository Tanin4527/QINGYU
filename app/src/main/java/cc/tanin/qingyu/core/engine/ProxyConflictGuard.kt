package cc.tanin.qingyu.core.engine

import java.io.File
import java.util.concurrent.TimeUnit

/** TAKEOVER-61：扫描到的一个其它代理内核进程（只保留 pid 与内核名，不保留完整 cmdline，避免日志泄漏路径参数）。 */
data class OtherProxyKernel(
    val pid: Int,
    /** mihomo / clash / clash-meta / sing-box / xray / v2ray 之一。 */
    val kernel: String,
)

/** TAKEOVER-61：一次独占接管的结果，供诊断日志与单测核对。 */
data class ProxyTakeoverResult(
    val enabled: Boolean,
    val found: List<OtherProxyKernel>,
    /** 接管后仍存活的其它内核（enabled=false 时等于 [found]）。 */
    val remaining: List<OtherProxyKernel>,
)

/**
 * TAKEOVER-61/70：Root 独占接管——启动前扫描 `/proc/[pid]/cmdline` 识别其它代理内核
 * （如 Box for Root 的 mihomo）；仅当用户显式开启 exclusiveTakeover（默认关）时才自动
 * 结束它们并短暂轮询等待其退出（端口/TUN 随之释放），避免与本应用内核抢控制器
 * 端口（9090）/ TUN 而串台。
 *
 * 安全边界：
 * - 严格排除本应用：cmdline 含 `cc.tanin.qingyu`（应用进程、自身 libmihomo.so 路径、
 *   filesDir/mihomo 工作目录）的进程一律不识别、不结束；自身 pid（/proc/self）同样排除。
 * - 发信号前（尤其 SIGKILL 前）再次读取 `/proc/<pid>/cmdline` 与扫描时的原目标核对：
 *   内核名一致才结束；读不到、已退出或身份已变化（疑似 PID 复用）一律跳过，防误杀。
 * - 只按可执行文件名精确匹配已知内核名，不做子串匹配，避免误杀编辑器/grep 等
 *   仅在参数里提到 mihomo 的进程。
 * - 日志只写 pid 与内核名，不写完整 cmdline（参数可能含配置路径等敏感信息）。
 * - 结束失败（无 Root 权限等）不阻塞启动：记录剩余进程后继续走 CTRL-56 动态空闲端口。
 */
object ProxyConflictGuard {

    private const val OWN_PACKAGE = "cc.tanin.qingyu"

    private val KERNEL_NAMES = setOf("mihomo", "clash", "clash-meta", "sing-box", "xray", "v2ray")

    /** 常见启动包装器：argv0 是这些时，再看后续参数里的可执行路径。 */
    private val WRAPPER_NAMES = setOf("sh", "bash", "su", "env", "busybox", "nohup")

    /**
     * 扫描 [procDir]（默认 /proc，单测可注入临时目录）下的数字 pid 目录，
     * 读取各自 cmdline 识别其它代理内核。读不到的进程（已退出/无权限）直接跳过。
     */
    fun findOtherProxyKernels(procDir: File = File("/proc")): List<OtherProxyKernel> {
        val ownPid = runCatching { File(procDir, "self").canonicalFile.name.toIntOrNull() }.getOrNull() ?: -1
        val entries = runCatching { procDir.listFiles() }.getOrNull() ?: return emptyList()
        val found = ArrayList<OtherProxyKernel>()
        for (entry in entries) {
            val pid = entry.name.toIntOrNull() ?: continue
            if (pid <= 1 || pid == ownPid) continue
            val cmdline = runCatching { File(entry, "cmdline").readBytes() }.getOrNull() ?: continue
            if (cmdline.isEmpty()) continue
            val kernel = identifyKernel(cmdline) ?: continue
            found.add(OtherProxyKernel(pid = pid, kernel = kernel))
        }
        return found.sortedBy { it.pid }
    }

    /**
     * 纯函数：从一段 /proc cmdline 原始字节（NUL 分隔）识别内核名；非其它代理内核返回 null。
     * cmdline 含本应用包名时严格排除（自身内核 libmihomo.so 的路径必然含包名）。
     */
    internal fun identifyKernel(cmdline: ByteArray): String? {
        val text = String(cmdline, Charsets.UTF_8)
        if (text.contains(OWN_PACKAGE)) return null
        val args = text.split('\u0000').map { it.trim() }.filter { it.isNotEmpty() }
        if (args.isEmpty()) return null
        // 免 Root 场景 cmdline 也可能被空格拼成一整段（个别 ROM），首段再按空格拆一次兜底。
        val tokens = if (args.size == 1 && args[0].contains(' ')) {
            args[0].split(Regex("\\s+")).filter { it.isNotEmpty() }
        } else {
            args
        }
        kernelNameOf(tokens[0])?.let { return it }
        // argv0 是包装器（sh/su/env…）或带路径的可执行文件时，看后续参数中的可执行路径；
        // 只认带 '/' 的路径参数，避免把 `grep mihomo` 这类纯文本参数误判为内核。
        if (baseName(tokens[0]) in WRAPPER_NAMES) {
            for (token in tokens.drop(1)) {
                // `sh -c "/path/clash-meta -d …"` 的整段命令先按空格拆，再逐个看可执行路径。
                for (part in token.split(Regex("\\s+"))) {
                    if (!part.contains('/')) continue
                    kernelNameOf(part)?.let { return it }
                }
            }
        }
        return null
    }

    /** 可执行路径 → 内核名：取 basename、去 lib 前缀与 .so 后缀后与已知内核名精确匹配。 */
    private fun kernelNameOf(path: String): String? {
        var name = baseName(path).lowercase()
        if (name.endsWith(".so")) name = name.dropLast(3)
        if (name.startsWith("lib")) name = name.drop(3)
        return name.takeIf { it in KERNEL_NAMES }
    }

    private fun baseName(path: String): String =
        path.trim().trim('"', '\'').substringAfterLast('/').lowercase()

    /**
     * 独占接管入口（MihomoEngine 在选控制器端口前调用）：
     * - [enabled]=true：对其它内核先 SIGTERM，短暂轮询等待退出，仍存活再 SIGKILL 并再等一轮；
     * - [enabled]=false：仅记录日志，不结束任何进程，后续由 CTRL-56 动态空闲端口避让。
     *
     * [useRoot]=true 时经 `su -c kill …` 结束（Root 模式下其它内核多为 root 进程，应用 uid 无权结束）；
     * 免 Root 时用普通 `kill` 命令尽力而为。任何失败都不抛异常、不阻塞启动。
     */
    fun takeoverOtherProxies(
        enabled: Boolean,
        procDir: File = File("/proc"),
        useRoot: Boolean = false,
        killPids: (pids: List<Int>, force: Boolean) -> Unit = { pids, force ->
            defaultKill(pids, force, useRoot)
        },
        pollIntervalMs: Long = 100L,
        termWaitMs: Long = 1_500L,
        killWaitMs: Long = 1_000L,
    ): ProxyTakeoverResult {
        val found = findOtherProxyKernels(procDir)
        if (found.isEmpty()) {
            DiagLog.add("ENGINE", "独占接管（TAKEOVER-61）：未发现其它代理内核")
            return ProxyTakeoverResult(enabled = enabled, found = found, remaining = emptyList())
        }
        val summary = found.joinToString("、") { "${it.kernel}(pid=${it.pid})" }
        if (!enabled) {
            DiagLog.add(
                "ENGINE",
                "独占接管已关闭（exclusiveTakeover=false）：发现其它代理内核 $summary，仅记录不结束，" +
                    "控制器端口走 CTRL-56 动态空闲端口避让",
            )
            return ProxyTakeoverResult(enabled = false, found = found, remaining = found)
        }
        DiagLog.add("ENGINE", "独占接管（TAKEOVER-61）：发现其它代理内核 $summary，自动结束并等待端口/TUN 释放")
        val originalByPid = found.associateBy { it.pid }
        val termTargets = reverifiedTargets(procDir, found, "SIGTERM")
        if (termTargets.isNotEmpty()) {
            runCatching { killPids(termTargets.map { it.pid }, false) }
        }
        var remaining = waitUntilGone(procDir, found.map { it.pid }.toSet(), pollIntervalMs, termWaitMs)
        if (remaining.isNotEmpty()) {
            // TAKEOVER-70：SIGKILL 前按扫描时的原目标（pid + 内核名）再次复核 cmdline，
            // 防止等待期间原进程已退出、pid 被无关进程复用时误杀；核对不一致/不可读不杀。
            val killCandidates = remaining.map { originalByPid[it.pid] ?: it }
            val killTargets = reverifiedTargets(procDir, killCandidates, "SIGKILL")
            if (killTargets.isNotEmpty()) {
                runCatching { killPids(killTargets.map { it.pid }, true) }
            }
            remaining = waitUntilGone(procDir, remaining.map { it.pid }.toSet(), pollIntervalMs, killWaitMs)
        }
        if (remaining.isEmpty()) {
            DiagLog.add("ENGINE", "独占接管完成：其它代理内核已退出，端口/TUN 已释放")
        } else {
            val left = remaining.joinToString("、") { "${it.kernel}(pid=${it.pid})" }
            DiagLog.add(
                "ENGINE",
                "独占接管未完全成功：$left 仍在运行（可能无权结束），继续启动并走 CTRL-56 动态空闲端口避让",
            )
        }
        return ProxyTakeoverResult(enabled = true, found = found, remaining = remaining)
    }

    /**
     * TAKEOVER-70：发信号前身份复核——逐个重读 `/proc/<pid>/cmdline` 重新识别内核，
     * 只有与扫描时原目标 [OtherProxyKernel.kernel] 一致的才返回（可结束）；读不到、
     * cmdline 为空或识别结果不一致（已退出 / PID 被复用 / 变成其它进程）一律跳过并
     * 写诊断日志（只写 pid 与原内核名，不写 cmdline）。fail-closed：宁可不杀，不误杀。
     */
    internal fun reverifiedTargets(
        procDir: File,
        targets: List<OtherProxyKernel>,
        signalLabel: String,
    ): List<OtherProxyKernel> {
        val verified = ArrayList<OtherProxyKernel>()
        for (target in targets) {
            val cmdline = runCatching { File(File(procDir, target.pid.toString()), "cmdline").readBytes() }
                .getOrNull()
            val currentKernel = cmdline?.takeIf { it.isNotEmpty() }?.let { identifyKernel(it) }
            if (currentKernel == target.kernel) {
                verified.add(target)
            } else {
                DiagLog.add(
                    "ENGINE",
                    "独占接管 $signalLabel 前身份复核未通过：跳过 ${target.kernel}(pid=${target.pid})" +
                        "（cmdline 不可读或身份已变化，疑似已退出/PID 复用，防误杀）",
                )
            }
        }
        return verified
    }

    /** 轮询重扫直到目标 pid 全部消失或超时；返回仍存活的目标进程。 */
    private fun waitUntilGone(
        procDir: File,
        targetPids: Set<Int>,
        pollIntervalMs: Long,
        waitMs: Long,
    ): List<OtherProxyKernel> {
        var remaining = findOtherProxyKernels(procDir).filter { it.pid in targetPids }
        var waited = 0L
        while (remaining.isNotEmpty() && waited < waitMs) {
            runCatching { Thread.sleep(pollIntervalMs) }
            waited += pollIntervalMs
            remaining = findOtherProxyKernels(procDir).filter { it.pid in targetPids }
        }
        return remaining
    }

    /** 默认结束实现：Root 模式批量 `su -c`（一次授权），免 Root 用普通 kill；全部尽力而为。 */
    private fun defaultKill(pids: List<Int>, force: Boolean, useRoot: Boolean) {
        if (pids.isEmpty()) return
        val signal = if (force) "-9" else "-TERM"
        val command = if (useRoot) {
            listOf("su", "-c", "kill $signal ${pids.joinToString(" ")}")
        } else {
            listOf("kill", signal) + pids.map { it.toString() }
        }
        runCatching {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroy()
        }
    }
}
