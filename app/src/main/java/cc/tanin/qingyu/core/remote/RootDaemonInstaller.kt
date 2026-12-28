package cc.tanin.qingyu.core.remote

import android.content.Context
import cc.tanin.qingyu.R
import cc.tanin.qingyu.core.engine.DiagLog
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Layer 2 · Root 独立常驻守护（Magisk / KernelSU `service.d`）。
 *
 * - 安装：把 `res/raw/qingyu_remote_daemon.sh` 通过 `su -c` 写入 `/data/adb/service.d/99-qingyu-remote.sh`
 *   （`chmod 755`），并把中继地址 / 设备令牌写入 `/data/adb/qingyu/remote.env`（`chmod 600`，`RELAY_URL` /
 *   `DEVICE_TOKEN` / `PKG=cc.tanin.qingyu`），随后重启守护进程；
 * - 守护：开机即起（不依赖解锁与 App 存活），定期直连中继心跳（`daemonAlive` / `mihomoRunning` /
 *   `lastLogTail`）；发现 App 的 [QingyuRemoteService] 不在时用 `am start-foreground-service` 尝试复活；
 *   App 进程不在时由守护直接以 root 处理 `restart_core` / `start_core` / `stop_core` / `logs` 并回执；
 * - 卸载：停止守护进程（PID 文件）并删除脚本、配置与 PID 文件；
 * - [status]：实时 `su` 探测（脚本是否存在 / 配置是否存在 / PID 是否存活），如实返回，不伪造。
 *
 * 注意：Relay URL 与 Device Token 只写在本机 `/data/adb/qingyu/remote.env`，不写入代码或仓库。
 */
object RootDaemonInstaller {

    const val SERVICE_D_SCRIPT = "/data/adb/service.d/99-qingyu-remote.sh"
    const val ENV_DIR = "/data/adb/qingyu"
    const val ENV_FILE = "/data/adb/qingyu/remote.env"
    const val PID_FILE = "/data/adb/qingyu/remote-daemon.pid"
    const val LOG_FILE = "/data/adb/qingyu/remote-daemon.log"
    const val PKG = "cc.tanin.qingyu"

    /** v0.3.12：内嵌守护脚本版本标记（与 res/raw/qingyu_remote_daemon.sh 第二行一致）；旧版脚本自动静默升级。 */
    const val SCRIPT_VERSION_MARK = "# QINGYU_DAEMON_VER=0.3.12-port-dyn"

    data class DaemonStatus(
        val rootOk: Boolean = false,
        val scriptInstalled: Boolean = false,
        val envPresent: Boolean = false,
        val daemonRunning: Boolean = false,
        val pid: Int = 0,
        val detail: String = "",
    )

    private fun shQuote(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"

    private fun runSu(command: String, timeoutSeconds: Long = 25): Pair<Int, String> {
        return runCatching {
            val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val out = StringBuilder()
            val drain = Thread {
                runCatching {
                    p.inputStream.bufferedReader().use { r -> r.forEachLine { line -> out.appendLine(line) } }
                }
            }
            drain.isDaemon = true
            drain.start()
            val finished = p.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                p.destroy()
                return@runCatching -1 to "su 命令超时（${timeoutSeconds}s）"
            }
            drain.join(800)
            p.exitValue() to out.toString().trim()
        }.getOrDefault(-1 to "su 不可用或未授权 Root")
    }

    /**
     * 安装或更新守护：写入脚本 + `remote.env`，设好权限并重启守护进程。
     * 需要已授予 Root 授权（调用方先执行 [cc.tanin.qingyu.core.root.RootManager.requestRoot]）。
     */
    fun install(context: Context, relayUrl: String, deviceToken: String): Result<String> {
        val url = relayUrl.trim().trimEnd('/')
        val token = deviceToken.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("Relay URL 需以 http(s):// 开头"))
        }
        if (token.isBlank()) {
            return Result.failure(IllegalArgumentException("Device Token 不能为空"))
        }
        return runCatching {
            val script = context.resources.openRawResource(R.raw.qingyu_remote_daemon).bufferedReader().use { it.readText() }
            val dir = File(context.cacheDir, "qingyu-remote")
            if (!dir.exists()) dir.mkdirs()
            val scriptTmp = File(dir, "99-qingyu-remote.sh")
            val envTmp = File(dir, "remote.env")
            scriptTmp.writeText(script)
            envTmp.writeText(
                "# 轻羽 远程诊断常驻守护配置（由 App 生成 · chmod 600，勿外传）\n" +
                    "RELAY_URL=${shQuote(url)}\n" +
                    "DEVICE_TOKEN=${shQuote(token)}\n" +
                    "PKG=$PKG\n"
            )
            val cmd = buildString {
                append("mkdir -p ${shQuote(ENV_DIR)} /data/adb/service.d && ")
                append("cp ${shQuote(scriptTmp.absolutePath)} ${shQuote(SERVICE_D_SCRIPT)} && ")
                append("cp ${shQuote(envTmp.absolutePath)} ${shQuote(ENV_FILE)} && ")
                append("chmod 755 ${shQuote(SERVICE_D_SCRIPT)} && chmod 600 ${shQuote(ENV_FILE)} && ")
                append("sh ${shQuote(SERVICE_D_SCRIPT)} --restart")
            }
            val (code, out) = runSu(cmd, timeoutSeconds = 30)
            runCatching {
                scriptTmp.delete()
                envTmp.delete()
            }
            if (code != 0) error("安装失败（su exit=$code）：${out.ifBlank { "无输出" }}")
            DiagLog.add("REMOTE", "已安装 Root 开机常驻守护：$SERVICE_D_SCRIPT（chmod 755）· 配置 $ENV_FILE（chmod 600）")
            out.ifBlank { "已安装并启动守护" }
        }
    }

    /**
     * v0.3.5：已装守护但脚本不是新版（旧版没有 IPv4 优先 + 本机代理兜底，电信 IPv6 DNS 污染下心跳超时）时，
     * 静默重装并重启守护。返回 true = 确实升级了。su 不可用时静默返回 false（不打扰用户，也不弹授权框死等）。
     * v0.3.12：脚本标记升为 0.3.12-port-dyn（动态读取 proxy.port / 探测 7222，不再写死 7890），旧脚本同样自动替换。
     */
    fun upgradeIfOutdated(context: Context, relayUrl: String, deviceToken: String): Boolean {
        val probe = buildString {
            append("F=${shQuote(SERVICE_D_SCRIPT)}; ")
            append("if [ ! -f \"\$F\" ]; then echo QY_MISSING; ")
            append("elif grep -q ${shQuote(SCRIPT_VERSION_MARK)} \"\$F\" 2>/dev/null; then echo QY_UP_TO_DATE; ")
            append("else echo QY_OUTDATED; fi")
        }
        val (code, out) = runSu(probe, timeoutSeconds = 8)
        if (code != 0 || out.isBlank()) return false
        if (out.contains("QY_UP_TO_DATE")) return false
        if (out.contains("QY_MISSING")) return false
        if (!out.contains("QY_OUTDATED")) return false
        return install(context, relayUrl, deviceToken).isSuccess
    }

    /** 卸载守护：停止进程并删除脚本、remote.env 与 PID 文件（保留日志便于排查）。 */
    fun uninstall(): Result<String> {
        return runCatching {
            val cmd = buildString {
                append("if [ -f ${shQuote(SERVICE_D_SCRIPT)} ]; then sh ${shQuote(SERVICE_D_SCRIPT)} --stop >/dev/null 2>&1 || true; fi; ")
                append("if [ -f ${shQuote(PID_FILE)} ]; then _p=\$(cat ${shQuote(PID_FILE)} 2>/dev/null); ")
                append("[ -n \"\$_p\" ] && kill \"\$_p\" >/dev/null 2>&1 || true; sleep 1; [ -n \"\$_p\" ] && kill -9 \"\$_p\" >/dev/null 2>&1 || true; fi; ")
                append("rm -f ${shQuote(SERVICE_D_SCRIPT)} ${shQuote(PID_FILE)} ${shQuote(ENV_FILE)}; echo QINGYU_UNINSTALLED")
            }
            val (code, out) = runSu(cmd, timeoutSeconds = 15)
            if (code != 0) error("卸载失败（su exit=$code）：${out.ifBlank { "无输出" }}")
            DiagLog.add("REMOTE", "已卸载 Root 开机常驻守护（脚本、remote.env、PID 已移除）")
            out.ifBlank { "已卸载" }
        }
    }

    /** 实时探测（每次真正执行 `su` 检查文件与 PID，不缓存旧结果）。 */
    fun status(): DaemonStatus {
        val probe = buildString {
            append("S=0; E=0; R=0; P=0; ")
            append("if [ -f ${shQuote(SERVICE_D_SCRIPT)} ]; then S=1; fi; ")
            append("if [ -f ${shQuote(ENV_FILE)} ]; then E=1; fi; ")
            append("if [ -f ${shQuote(PID_FILE)} ]; then P=\$(cat ${shQuote(PID_FILE)} 2>/dev/null | tr -d ' \\r\\n'); ")
            append("if [ -n \"\$P\" ] && kill -0 \"\$P\" 2>/dev/null; then R=1; fi; fi; ")
            append("echo \"QY:S=\$S;E=\$E;R=\$R;P=\$P\"")
        }
        val (code, out) = runSu(probe, timeoutSeconds = 8)
        val line = out.lineSequence().firstOrNull { it.startsWith("QY:") } ?: ""
        if (code != 0 || line.isBlank()) {
            val detail = when {
                code == -1 -> out.ifBlank { "su 不可用或未授权 Root" }
                code != 0 -> "su 探测失败（exit=$code）：${out.ifBlank { "无输出" }}"
                else -> "su 探测无输出（可能未授权 Root）"
            }
            return DaemonStatus(rootOk = false, detail = detail)
        }
        val installed = line.contains("S=1")
        val envPresent = line.contains("E=1")
        val running = line.contains("R=1")
        val pid = Regex("P=([0-9]+)").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val detail = when {
            installed && running && envPresent -> "守护运行中（PID $pid）· 脚本已安装 · remote.env 已写入"
            installed && running -> "守护运行中（PID $pid），但缺少 remote.env"
            installed && !running -> "脚本已安装，但守护进程未在运行"
            else -> "未安装开机常驻守护"
        }
        return DaemonStatus(
            rootOk = true,
            scriptInstalled = installed,
            envPresent = envPresent,
            daemonRunning = running,
            pid = pid,
            detail = detail,
        )
    }
}
