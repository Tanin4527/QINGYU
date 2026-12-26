package cc.tanin.qingyu.core.net

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.model.Defaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * 应用内更新：检查 GitHub Releases（Tanin4527/QINGYU）→ 下载 APK → 安装。
 *
 * - [fetchLatestRelease]：读取 `releases/latest`，返回最新正式版（GitHub 的 latest 接口不会返回 pre-release / draft）；
 * - [downloadApk]：流式下载到 `cacheDir/updates/<assetName>`，先写 `.part` 临时文件，完成后原子重命名；
 * - [installViaSystem]：免 Root，调起系统安装器（Android 8+ 需「安装未知应用」授权，未授权时跳到系统设置页）；
 * - [installViaRoot]：已获 Root 时执行 `su -c pm install -r "<apkPath>"`（60 秒超时，如实返回退出码与输出）。
 */

@Serializable
data class GithubAsset(
    val name: String = "",
    val browser_download_url: String = "",
    val size: Long = 0L,
)

@Serializable
data class GithubRelease(
    val tag_name: String = "",
    val name: String = "",
    val body: String = "",
    val html_url: String = "",
    val published_at: String = "",
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val assets: List<GithubAsset> = emptyList(),
)

object UpdateManager {

    const val REPO = "Tanin4527/QINGYU"
    const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO/releases/latest"

    /** 安装动作的结果：started=true 表示安装流程已启动（系统安装器已拉起 / pm install 返回成功）。 */
    data class InstallOutcome(
        val started: Boolean,
        val message: String,
    )

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    // ------------------------------------------------------------ 版本比较

    /** 把 `v0.1.2` / `0.1.2-beta.1` 解析成整数段列表（去掉前缀 v 与 - / + 后缀）。 */
    fun parseVersion(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val main = cleaned.substringBefore('-').substringBefore('+')
        if (main.isBlank()) return listOf(0)
        return main.split('.').map { part -> part.trim().toIntOrNull() ?: 0 }
    }

    /** 远端 tag 是否比当前版本新：v0.1.2 > 0.1.1，v0.2.0 > 0.1.9，位数不同时缺位按 0 处理。 */
    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remote = parseVersion(remoteTag)
        val current = parseVersion(currentVersion)
        val size = maxOf(remote.size, current.size)
        for (i in 0 until size) {
            val r = remote.getOrElse(i) { 0 }
            val c = current.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    /** 统一成带 `v` 的版本标签，用于界面显示（`0.1.2` → `v0.1.2`）。 */
    fun versionLabel(tag: String): String {
        val t = tag.trim()
        if (t.isEmpty()) return t
        return if (t.startsWith("v", ignoreCase = true)) "v${t.substring(1)}" else "v$t"
    }

    // ------------------------------------------------------------ 资产选择

    /** 从 Release 资源里挑安装包：只认 `.apk`，优先文件名不带 debug 的（release 包），其次含 release 的。 */
    fun pickApkAsset(assets: List<GithubAsset>): GithubAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.browser_download_url.isNotBlank() }
        if (apks.isEmpty()) return null
        val nonDebug = apks.filter { !it.name.contains("debug", ignoreCase = true) }
        val pool = nonDebug.ifEmpty { apks }
        return pool.firstOrNull { it.name.contains("release", ignoreCase = true) } ?: pool.first()
    }

    // ------------------------------------------------------------ 检查更新

    suspend fun fetchLatestRelease(currentVersion: String = Defaults.APP_VERSION): Result<GithubRelease> =
        withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(LATEST_RELEASE_URL)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "QingYu/$currentVersion (Android)")
                    .build()
                client.newCall(request).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    when {
                        resp.code == 404 -> error("仓库里还没有已发布的 Release")
                        resp.code == 403 || resp.code == 429 ->
                            error("GitHub API 访问受限（HTTP ${resp.code}），请稍后再试")
                        !resp.isSuccessful -> error("检查更新失败：HTTP ${resp.code}")
                    }
                    val release = json.decodeFromString(GithubRelease.serializer(), body)
                    if (release.tag_name.isBlank()) error("Release 数据缺少版本号")
                    if (pickApkAsset(release.assets) == null) error("${versionLabel(release.tag_name)} 没有提供可下载的 APK")
                    release
                }
            }.recoverCatching { e ->
                throw IllegalStateException(friendlyCheckError(e))
            }
        }

    private fun friendlyCheckError(e: Throwable): String {
        val raw = e.message?.trim().orEmpty()
        return when {
            e is UnknownHostException -> "无法连接 GitHub，请检查网络后重试"
            e is SocketTimeoutException -> "连接 GitHub 超时，请稍后重试"
            e is InterruptedIOException -> "连接 GitHub 超时，请稍后重试"
            raw.isNotBlank() -> raw
            else -> "检查更新失败：未知网络错误"
        }
    }

    // ------------------------------------------------------------ 下载

    /**
     * 流式下载 APK 到 `cacheDir/updates/<assetName>`。
     * 先写入 `<assetName>.part`，全部写完再重命名覆盖正式文件，避免半截包被拿去安装。
     */
    suspend fun downloadApk(
        context: Context,
        asset: GithubAsset,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(asset.name)
        val dir = File(context.cacheDir, "updates")
        val target = File(dir, safeName)
        val tmp = File(dir, "$safeName.part")
        runCatching {
            dir.mkdirs()
            if (tmp.exists()) tmp.delete()
            val request = Request.Builder()
                .url(asset.browser_download_url)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "QingYu/${Defaults.APP_VERSION} (Android)")
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) error("下载失败：HTTP ${resp.code}")
                val body = resp.body ?: error("下载失败：响应为空")
                val contentLength = body.contentLength()
                val total = if (contentLength > 0L) contentLength else asset.size
                var downloaded = 0L
                var lastTick = 0L
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = SystemClock.uptimeMillis()
                            if (now - lastTick >= 120L) {
                                lastTick = now
                                onProgress(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, total)
                if (downloaded <= 0L) error("下载失败：文件为空")
                if (total > 0L && downloaded != total) {
                    error("下载不完整（$downloaded / $total 字节），请重试")
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            if (!target.exists() || target.length() <= 0L) error("下载失败：无法写入更新包")
            target
        }.recoverCatching { e ->
            runCatching { if (tmp.exists()) tmp.delete() }
            throw IllegalStateException(friendlyDownloadError(e))
        }
    }

    private fun friendlyDownloadError(e: Throwable): String {
        val raw = e.message?.trim().orEmpty()
        return when {
            e is UnknownHostException -> "下载失败：无法连接 GitHub，请检查网络"
            e is SocketTimeoutException -> "下载超时，请稍后重试"
            e is InterruptedIOException -> "下载超时，请稍后重试"
            raw.isNotBlank() -> raw
            else -> "下载失败：未知网络错误"
        }
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        return cleaned.ifBlank { "qingyu-update.apk" }
    }

    // ------------------------------------------------------------ 安装（免 Root）

    /** Android 8.0+ 是否已允许本应用安装未知来源应用。 */
    fun canInstallPackages(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return context.packageManager.canRequestPackageInstalls()
    }

    /**
     * 免 Root 安装：已授权则通过 FileProvider + ACTION_VIEW 调起系统安装器；
     * 未授权则跳到「安装未知应用」设置页并返回明确的提示。
     */
    fun installViaSystem(context: Context, apk: File): InstallOutcome {
        if (!apk.exists() || apk.length() <= 0L) {
            return InstallOutcome(false, "安装包不存在，请重新下载")
        }
        if (!canInstallPackages(context)) {
            val opened = runCatching {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            return InstallOutcome(
                started = false,
                message = if (opened) "请先允许「安装未知应用」，返回后再次点击安装" else "无法打开「安装未知应用」设置页，请手动授权后重试",
            )
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                clipData = ClipData.newRawUri(apk.name, uri)
            }
            context.startActivity(intent)
            InstallOutcome(true, "已调起系统安装器，请按提示确认安装")
        }.getOrElse { e ->
            InstallOutcome(false, "调起安装器失败：${e.message ?: "未知错误"}")
        }
    }

    // ------------------------------------------------------------ 安装（Root 静默）

    /**
     * Root 静默安装：`su -c pm install -r "<apkPath>"`，60 秒超时，捕获退出码与输出。
     *
     * 注意：`pm install -r` 覆盖安装本应用时，系统通常会结束当前进程并用新版本重启，
     * 调用方应在执行前先写诊断日志（本函数入口也会记录一条）。
     */
    suspend fun installViaRoot(apk: File): InstallOutcome = withContext(Dispatchers.IO) {
        if (!apk.exists() || apk.length() <= 0L) {
            return@withContext InstallOutcome(false, "安装包不存在，请重新下载")
        }
        val path = apk.absolutePath
        // 路径里不期望有引号/换行；如果出现（极不可能），直接拒绝以免命令拼接出错。
        if (path.contains('"') || path.contains('\n')) {
            return@withContext InstallOutcome(false, "安装包路径包含非法字符，无法静默安装")
        }
        DiagLog.add("UPDATE", "Root 静默安装：su -c pm install -r \"$path\"（覆盖安装后应用会重启）")
        runCatching {
            val process = ProcessBuilder("su", "-c", "pm install -r \"$path\"")
                .redirectErrorStream(true)
                .start()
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
            val finished = process.waitFor(60, TimeUnit.SECONDS)
            if (!finished) {
                runCatching { process.destroy() }
                drain.join(1000)
                return@runCatching InstallOutcome(false, "Root 静默安装超时（60 秒），请检查 Root 授权或手动安装")
            }
            val exitCode = process.exitValue()
            drain.join(2000)
            val text = output.toString().trim()
            val succeeded = exitCode == 0 && (text.isEmpty() || text.contains("Success", ignoreCase = true))
            if (succeeded) {
                InstallOutcome(true, "Root 静默安装成功")
            } else {
                val detail = text.lineSequence().lastOrNull { it.isNotBlank() } ?: "无输出"
                InstallOutcome(false, "Root 静默安装失败（exit=$exitCode）：$detail")
            }
        }.getOrElse { e ->
            InstallOutcome(false, "Root 静默安装失败：${e.message ?: "su 不可用或未授权 Root"}")
        }
    }
}
