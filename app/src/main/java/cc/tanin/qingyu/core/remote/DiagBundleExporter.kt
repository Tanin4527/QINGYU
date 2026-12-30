package cc.tanin.qingyu.core.remote

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Debug
import androidx.core.content.FileProvider
import cc.tanin.qingyu.BuildConfig
import cc.tanin.qingyu.QingyuApp
import cc.tanin.qingyu.core.engine.MihomoRuntime
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 一键导出脱敏诊断包（DIAG-129）。
 *
 * zip 内含三份文件：
 * - `mihomo.log`：内核日志尾部 + 应用内诊断日志，逐行脱敏；
 * - `config.yaml`：当前生效配置全文脱敏（订阅 URL / secret / 节点 server 主机与 IP 不出包）；
 * - `env.json`：App 版本 / 内核版本 / 运行模式 / `/proc/self/fd` 数 / PSS 内存快照。
 *
 * 脱敏与打包是纯 Kotlin 函数（[redactDiagText] / [buildEnvJson] / [writeZip]），便于单测；
 * Android 侧只负责读文件、取环境快照与拉起系统分享。
 *
 * zip 写入 `cacheDir/updates/diag/`：现有 FileProvider 仅暴露 `cacheDir/updates/`
 * （见 res/xml/file_paths.xml），子目录在其覆盖范围内，无需改动清单即可分享。
 */
object DiagBundleExporter {

    const val LOG_ENTRY = "mihomo.log"
    const val CONFIG_ENTRY = "config.yaml"
    const val ENV_ENTRY = "env.json"

    /** 内核日志只取尾部，避免长跑日志把诊断包撑爆。 */
    private const val LOG_TAIL_BYTES = 512 * 1024

    /** 配置全文脱敏上限（超限截断并标注）。 */
    private const val CONFIG_MAX_BYTES = 1024 * 1024

    /** 缓存目录只保留最近几份诊断包，旧包自动清理。 */
    private const val KEEP_BUNDLES = 3

    // ---- 脱敏规则（比 RemoteSanitizer 更严：额外隐藏域名 / IPv4 / IPv6 / MAC / server 主机） ----

    private val urlRegex = Regex("""(?i)\b[a-z][a-z0-9+.-]{1,12}://[^\s"'<>]+""")
    private val bearerRegex = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")
    private val emailRegex = Regex("""(?i)\b[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}\b""")

    /**
     * 敏感键值对：YAML（`server: x`）、JSON（`"secret": "x"`）、kv（`token=x`）三种形态。
     * `server` / `servername` / `sni` / `host` 覆盖节点主机（单标签主机名也靠这条拦住）。
     */
    private val sensitiveKvRegex = Regex(
        """(?i)("(?:server|servername|hostname|host|sni|secret|token|password|passwd|pwd|uuid|""" +
            """authorization|api[_-]?key|private[_-]?key|public[_-]?key|short[_-]?id|psk|""" +
            """pre[_-]?shared[_-]?key|username|auth|credentials?|url)"|""" +
            """\b(?:server|servername|hostname|host|sni|secret|token|password|passwd|pwd|uuid|""" +
            """authorization|api[_-]?key|private[_-]?key|public[_-]?key|short[_-]?id|psk|""" +
            """pre[_-]?shared[_-]?key|username|auth|credentials?|url)\b)""" +
            """(\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s,;}\]]+)"""
    )
    private val uuidRegex = Regex("""(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b""")
    private val bracketedIpv6Regex = Regex("""\[[0-9a-fA-F:]*:[0-9a-fA-F:.]*\]""")
    private val compressedIpv6Regex = Regex("""(?i)(?<![0-9a-f:])(?:[0-9a-f]{0,4}:){1,7}:[0-9a-f:]*[0-9a-f](?![0-9a-f:])|(?<![0-9a-f:])::[0-9a-f]{1,4}(?![0-9a-f:])""")
    private val fullIpv6Regex = Regex("""(?i)\b(?=[0-9a-f:]*[a-f])(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}\b""")
    private val macRegex = Regex("""(?i)\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\b""")
    private val ipv4Regex = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    private val domainRegex = Regex("""(?i)\b(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+([a-z]{2,})\b""")
    private val hexRegex = Regex("""(?i)\b[0-9a-f]{24,}\b""")
    private val base64Regex = Regex("""\b[A-Za-z0-9+/]{40,}={0,2}\b""")

    /** 文件名后缀不是域名（mihomo.log / config.yaml 等保留可读性）。 */
    private val fileSuffixes = setOf(
        "log", "yaml", "yml", "json", "txt", "so", "kt", "kts", "xml", "zip", "apk",
        "png", "jpg", "md", "properties", "conf", "sh", "pid", "secret", "port",
        "candidate", "bak",
    )

    /**
     * 严格脱敏任意诊断文本（日志 / 配置）：
     * 订阅与节点 URL、Bearer、敏感键值（含 server 主机）、UUID、IPv6、MAC、
     * IPv4（回环 127.0.0.1 / 0.0.0.0 保留）、域名、邮箱、长十六进制与长 Base64 全部替换。
     * 时间戳（HH:mm:ss）与版本号（v1.19.36）不受影响。
     */
    fun redactDiagText(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
        s = urlRegex.replace(s, "[链接已脱敏]")
        s = bearerRegex.replace(s, "Bearer [已脱敏]")
        s = sensitiveKvRegex.replace(s) { m ->
            val value = m.groupValues[3]
            val redacted = when {
                value.startsWith("\"") -> "\"[已脱敏]\""
                value.startsWith("'") -> "'[已脱敏]'"
                else -> "[已脱敏]"
            }
            "${m.groupValues[1]}${m.groupValues[2]}$redacted"
        }
        s = uuidRegex.replace(s, "[ID已脱敏]")
        s = bracketedIpv6Regex.replace(s, "[IPv6已脱敏]")
        s = compressedIpv6Regex.replace(s, "[IPv6已脱敏]")
        s = fullIpv6Regex.replace(s, "[IPv6已脱敏]")
        s = macRegex.replace(s, "[MAC已脱敏]")
        s = ipv4Regex.replace(s) { m ->
            val ip = m.value
            val valid = ip.split('.').all { (it.toIntOrNull() ?: 256) in 0..255 }
            if (!valid || ip == "127.0.0.1" || ip == "0.0.0.0") ip else "[IP已脱敏]"
        }
        s = emailRegex.replace(s, "[邮箱已脱敏]")
        s = domainRegex.replace(s) { m ->
            if (m.groupValues[1].lowercase() in fileSuffixes) m.value else "[域名已脱敏]"
        }
        s = hexRegex.replace(s, "[密钥已脱敏]")
        s = base64Regex.replace(s, "[载荷已脱敏]")
        return s
    }

    // ---- 环境摘要 ----

    data class DiagEnv(
        val exportedAt: String,
        val appVersion: String,
        val appVersionCode: Int,
        val coreVersion: String,
        val bundledCoreVersion: String,
        val coreRunning: Boolean,
        val runMode: String,
        val fdCount: Int,
        val pssKb: Int,
        val androidSdk: Int,
    )

    /** 手工拼 JSON（纯函数、字段固定），字符串值做最小转义。 */
    fun buildEnvJson(env: DiagEnv): String {
        fun esc(v: String): String = buildString {
            for (ch in v) when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        return buildString {
            append("{\n")
            append("  \"exportedAt\": \"${esc(env.exportedAt)}\",\n")
            append("  \"appVersion\": \"${esc(env.appVersion)}\",\n")
            append("  \"appVersionCode\": ${env.appVersionCode},\n")
            append("  \"coreVersion\": \"${esc(env.coreVersion)}\",\n")
            append("  \"bundledCoreVersion\": \"${esc(env.bundledCoreVersion)}\",\n")
            append("  \"coreRunning\": ${env.coreRunning},\n")
            append("  \"runMode\": \"${esc(env.runMode)}\",\n")
            append("  \"fdCount\": ${env.fdCount},\n")
            append("  \"pssKb\": ${env.pssKb},\n")
            append("  \"androidSdk\": ${env.androidSdk}\n")
            append("}\n")
        }
    }

    // ---- zip 打包 ----

    fun bundleFileName(now: Date): String =
        "qingyu-diag-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now) + ".zip"

    /** 按固定顺序把三份文本写入 zip（UTF-8）。 */
    fun writeZip(logText: String, configText: String, envJson: String, out: OutputStream, entryTimeMs: Long = 0L) {
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, text: String) {
                val e = ZipEntry(name)
                if (entryTimeMs > 0) e.time = entryTimeMs
                zip.putNextEntry(e)
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry(LOG_ENTRY, logText)
            entry(CONFIG_ENTRY, configText)
            entry(ENV_ENTRY, envJson)
        }
    }

    // ---- Android 侧导出 ----

    /**
     * 生成诊断包 zip 并返回文件。阻塞 IO，调用方切到 IO 线程。
     * 内核日志 / 配置缺失时写入说明占位，zip 结构保持完整。
     */
    fun export(context: Context, diagLines: List<String>): File {
        val appContext = context.applicationContext
        val now = Date()
        val mihomoDir = File(appContext.filesDir, "mihomo")

        val kernelLog = readTail(File(mihomoDir, LOG_ENTRY), LOG_TAIL_BYTES)
        val logText = buildString {
            if (kernelLog.isNullOrBlank()) {
                append("（无内核日志 mihomo.log：内核可能尚未运行）\n")
            } else {
                append(redactDiagText(kernelLog))
                if (!kernelLog.endsWith("\n")) append("\n")
            }
            append("\n--- 应用内诊断日志（脱敏）---\n")
            if (diagLines.isEmpty()) append("（暂无）\n")
            else diagLines.forEach { append(redactDiagText(it)).append("\n") }
        }

        val configRaw = readHead(File(mihomoDir, CONFIG_ENTRY), CONFIG_MAX_BYTES)
        val configText = if (configRaw.isNullOrBlank()) {
            "（无生效配置 config.yaml：内核可能尚未启动过）\n"
        } else {
            redactDiagText(configRaw)
        }

        val app = appContext as? QingyuApp
        val env = DiagEnv(
            exportedAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(now),
            appVersion = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            coreVersion = MihomoRuntime.version.value,
            bundledCoreVersion = MihomoRuntime.BUNDLED_CORE_VERSION,
            coreRunning = MihomoRuntime.running.value,
            runMode = if (app?.stateLoaded == true) app.latestState.runMode.storageKey else "unknown",
            fdCount = runCatching { File("/proc/self/fd").list()?.size ?: -1 }.getOrDefault(-1),
            pssKb = runCatching {
                val info = Debug.MemoryInfo()
                Debug.getMemoryInfo(info)
                info.totalPss
            }.getOrDefault(-1),
            androidSdk = Build.VERSION.SDK_INT,
        )

        val dir = File(appContext.cacheDir, "updates/diag").apply { mkdirs() }
        val outFile = File(dir, bundleFileName(now))
        outFile.outputStream().use { out ->
            writeZip(logText, configText, buildEnvJson(env), out, now.time)
        }
        pruneOldBundles(dir, keep = outFile)
        return outFile
    }

    /** 系统分享 Intent（FileProvider + ACTION_SEND），调用方 startActivity 即可。 */
    fun buildShareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "轻羽脱敏诊断包 ${file.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "分享诊断包").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun pruneOldBundles(dir: File, keep: File) {
        runCatching {
            dir.listFiles { f -> f.isFile && f.name.startsWith("qingyu-diag-") && f.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(KEEP_BUNDLES)
                ?.forEach { if (it.absolutePath != keep.absolutePath) it.delete() }
        }
    }

    /** 读文件尾部 [maxBytes]（定位读取，不整文件载入；首行残缺可接受）。 */
    private fun readTail(file: File, maxBytes: Int): String? = runCatching {
        if (!file.isFile || file.length() == 0L) return null
        java.io.RandomAccessFile(file, "r").use { raf ->
            val start = maxOf(0L, raf.length() - maxBytes)
            val buf = ByteArray((raf.length() - start).toInt())
            raf.seek(start)
            raf.readFully(buf)
            String(buf, Charsets.UTF_8)
        }
    }.getOrNull()

    private fun readHead(file: File, maxBytes: Int): String? = runCatching {
        if (!file.isFile || file.length() == 0L) return null
        file.inputStream().use { input ->
            val buf = ByteArray(maxBytes)
            var read = 0
            while (read < maxBytes) {
                val n = input.read(buf, read, maxBytes - read)
                if (n < 0) break
                read += n
            }
            val text = String(buf, 0, read, Charsets.UTF_8)
            if (file.length() > maxBytes) text + "\n# （配置过大，已截断）\n" else text
        }
    }.getOrNull()
}
