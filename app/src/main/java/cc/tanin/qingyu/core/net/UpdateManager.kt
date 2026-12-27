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
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.model.Defaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * 应用内更新：检查 GitHub Releases（Tanin4527/QINGYU）→ 下载 APK → 安装。
 *
 * - [fetchLatestRelease]：**先**请求网页 `https://github.com/<repo>/releases/latest` 并关闭自动跟随重定向，
 *   从 `302 Location: .../releases/tag/<tag>` 取出最新版本（不消耗 api.github.com 匿名配额，避免 HTTP 403）；
 *   再尽力用 `api.github.com/.../releases/latest` 增强更新说明与资产信息，API 被限流 / 失败时静默回落到跳转结果的精简 Release；
 * - [downloadApk]：流式下载到 `cacheDir/updates/<assetName>`，先写 `.part` 临时文件，完成后原子重命名；
 * - [savePendingUpdate] / [findPendingDownloadedUpdate] / [clearPendingUpdate]：把「已下载待安装」的元数据
 *   （`cacheDir/updates/pending.json`：tag / assetName / expectedSize 等）落盘，进程被系统回收（如授权「安装未知应用」）后重启仍可恢复安装；
 * - [installViaSystem]：免 Root，调起系统安装器（Android 8+ 需「安装未知应用」授权，未授权时跳到系统设置页）；
 * - [installViaRoot]：已获 Root 时执行 `su -c pm install -r "<apkPath>"`（60 秒超时，如实返回退出码与输出）；
 * - **v0.3.5 双通道智能传输**：检查更新 / APK 下载都经 [SmartHttp]——
 *   本机 mihomo 混合端口 `127.0.0.1:7890` 可达时优先走本机代理（`Proxy(Type.HTTP, …)`，由 mihomo 用干净 DNS 解析），
 *   失败自动回落直连；直连（`Proxy.NO_PROXY` + [RelayDns.SafeDns]：过滤污染地址 / IPv4 优先 / DoH 回退）失败且本机代理可达时自动改用代理；
 *   下载 `readTimeout = 60s`、`connectTimeout = 15s`、`callTimeout = 5 分钟`，中断后自动重试并支持 `.part` 断点续传（Range）；
 *   UI / 日志明确显示「正在通过本机代理下载 v0.3.5…」或「正在直连下载 v0.3.5…」。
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

/** 已下载待安装的更新包元数据（cacheDir/updates/pending.json），进程被重启后靠它恢复 ReadyToInstall。 */
@Serializable
data class PendingUpdateMeta(
    val tag: String = "",
    val assetName: String = "",
    val expectedSize: Long = 0L,
    val downloadUrl: String = "",
    val releaseName: String = "",
    val releaseBody: String = "",
    val htmlUrl: String = "",
    val publishedAt: String = "",
)

/** 启动时恢复出来的「已下载、待安装」更新：本地 APK 文件 + 还原出的 Release 信息。 */
data class PendingUpdate(
    val file: File,
    val release: GithubRelease,
)

object UpdateManager {

    const val REPO = "Tanin4527/QINGYU"
    const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO/releases/latest"

    /** 网页版 releases/latest：GitHub 返回 302 → /releases/tag/<tag>，不消耗 API 匿名配额。 */
    const val RELEASES_LATEST_PAGE_URL = "https://github.com/$REPO/releases/latest"
    const val RELEASES_TAG_PAGE_PREFIX = "https://github.com/$REPO/releases/tag/"
    const val RELEASES_DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"

    /** cacheDir/updates/ 下的待安装元数据文件名 / 更新包命名模板。 */
    const val PENDING_META_NAME = "pending.json"
    const val RELEASE_APK_NAME_TEMPLATE = "qingyu-release-%s.apk"

    /** 安装动作的结果：started=true 表示安装流程已启动（系统安装器已拉起 / pm install 返回成功）。 */
    data class InstallOutcome(
        val started: Boolean,
        val message: String,
    )

    /** 直连下载客户端（v0.3.5）：Proxy.NO_PROXY + 安全 DNS（IPv4 优先 / 过滤污染 / DoH 回退），readTimeout 60s、callTimeout 5 分钟。 */
    private val directDownloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(RelayDns.SafeDns.INSTANCE)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** 检查更新（releases/latest 302 / HEAD / api.github.com 增强）用的短超时直连客户端：卡住也不拖慢检查。 */
    private val directQuickClient: OkHttpClient by lazy {
        directDownloadClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /** v0.3.5：下载双通道——本机 mihomo 7890 可达时优先走本机代理（失败回落直连），否则直连优先。 */
    private val downloadHttp: SmartHttp by lazy {
        SmartHttp(
            directClient = directDownloadClient,
            proxyPortProvider = { MihomoRuntime.MIXED_PORT },
            onFallbackLog = { msg -> DiagLog.add("UPDATE", msg) },
        )
    }

    /** 检查更新双通道（短超时版本）。 */
    private val quickHttp: SmartHttp by lazy {
        SmartHttp(
            directClient = directQuickClient,
            proxyPortProvider = { MihomoRuntime.MIXED_PORT },
            onFallbackLog = { msg -> DiagLog.add("UPDATE", msg) },
        )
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

    /**
     * 查询最新正式版 Release。
     *
     * 1. **主路径（无限流）**：`GET https://github.com/Tanin4527/QINGYU/releases/latest` 关闭自动跟随重定向，
     *    从 `302 Location: .../releases/tag/<tag>` 取 tag，拼出直链 `releases/download/<tag>/qingyu-release-<ver>.apk`，
     *    并用非致命的 HEAD 探测真实 `Content-Length`；
     * 2. **可选增强**：再试一次 `api.github.com`；200 且 tag 一致、有 APK 资产时用其更完整的更新说明与精确资产元数据，
     *    403/429/超时/断网一律静默忽略；
     * 3. 只有两条路都失败才返回错误（且不把裸 HTTP 403 当作最终失败）。
     */
    suspend fun fetchLatestRelease(currentVersion: String = Defaults.APP_VERSION): Result<GithubRelease> =
        withContext(Dispatchers.IO) {
            runCatching {
                val primary = runCatching { fetchLatestByRedirect(currentVersion) }
                val fromRedirect = primary.getOrNull()
                if (fromRedirect != null) {
                    // API 增强（尽力而为）：失败不阻塞，直接返回跳转推导出的精简 Release
                    val enriched = runCatching { fetchLatestByApi(currentVersion) }.getOrNull()
                    val apiUsable = enriched != null &&
                        enriched.tag_name.isNotBlank() &&
                        pickApkAsset(enriched.assets) != null &&
                        enriched.tag_name.trim() == fromRedirect.tag_name.trim()
                    return@runCatching if (apiUsable) enriched!! else fromRedirect
                }
                // 跳转探测失败（代理拦截 302 / 仓库还没有 Release 等）：退回 API
                val fallback = runCatching { fetchLatestByApi(currentVersion) }
                fallback.getOrNull()?.let { return@runCatching it }
                val apiErr = fallback.exceptionOrNull()
                val redirectErr = primary.exceptionOrNull()
                if (isRateLimited(apiErr) || isRateLimited(redirectErr)) {
                    error("GitHub 访问受限（HTTP 403），请稍后再试")
                }
                val redirectMsg = redirectErr?.message.orEmpty()
                if (redirectMsg.contains("还没有已发布")) error(redirectMsg)
                throw (apiErr ?: IllegalStateException("检查更新失败：未知网络错误"))
            }.recoverCatching { e ->
                throw IllegalStateException(friendlyCheckError(e))
            }
        }

    private fun isRateLimited(e: Throwable?): Boolean {
        val msg = e?.message.orEmpty()
        return msg.contains("HTTP 403") || msg.contains("HTTP 429") || msg.contains("访问受限")
    }

    /** 主路径：不跟随重定向的 GET `releases/latest` → 从 Location 取最新 tag → 拼出 Release。 */
    private fun fetchLatestByRedirect(currentVersion: String): GithubRelease {
        val request = Request.Builder()
            .url(RELEASES_LATEST_PAGE_URL)
            .header("Accept", "text/html")
            .header("User-Agent", "QingYu/$currentVersion (Android)")
            .build()
        val tag = quickHttp.execute(preferProxy = true) { baseClient, _ ->
            val noRedirectClient = baseClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            noRedirectClient.newCall(request).execute().use { resp ->
                val location = resp.header("Location").orEmpty()
                val fromLocation = extractTagFromReleaseUrl(location)
                when {
                    fromLocation != null -> fromLocation
                    resp.code == 404 -> error("仓库里还没有已发布的 Release")
                    resp.isRedirect -> error("仓库里还没有已发布的 Release")
                    resp.code == 403 || resp.code == 429 ->
                        error("GitHub 访问受限（HTTP ${resp.code}），请稍后再试")
                    !resp.isSuccessful -> error("检查更新失败：HTTP ${resp.code}")
                    else -> error("检查更新失败：未找到最新版本号")
                }
            }
        }.value
        return buildReleaseFromRedirect(tag, currentVersion)
    }

    /** 从 `https://github.com/.../releases/tag/<tag>`（或相对/带查询串的 Location）里取出 tag。 */
    private fun extractTagFromReleaseUrl(url: String): String? {
        val marker = "/releases/tag/"
        val idx = url.indexOf(marker)
        if (idx < 0) return null
        val raw = url.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trim('/')
        if (raw.isBlank()) return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        return decoded.trim().takeIf { it.isNotBlank() }
    }

    /** 用 tag 拼出直链下载地址并 HEAD 探测大小；HEAD 失败非致命（size 记 0，下载时以实际 Content-Length 为准）。 */
    private fun buildReleaseFromRedirect(tag: String, currentVersion: String): GithubRelease {
        val ver = tag.trim().removePrefix("v").removePrefix("V")
        val assetName = String.format(RELEASE_APK_NAME_TEMPLATE, ver)
        val downloadUrl = "$RELEASES_DOWNLOAD_PREFIX$tag/$assetName"
        val size = probeAssetSize(downloadUrl, currentVersion)
        return GithubRelease(
            tag_name = tag,
            name = "轻羽 $ver",
            body = fallbackReleaseBody(tag),
            html_url = "$RELEASES_TAG_PAGE_PREFIX$tag",
            assets = listOf(GithubAsset(name = assetName, browser_download_url = downloadUrl, size = size)),
        )
    }

    /** API 被限流（403/429）时展示的简洁更新说明，避免弹出吓人的 HTTP 403 错误。 */
    fun fallbackReleaseBody(tag: String): String =
        "发现新版本 ${versionLabel(tag)}，点击下载覆盖安装（不丢配置）。"

    /** 尽力探测直链大小：HEAD 跟随 302 到 release-assets 后取 Content-Length，任何失败返回 0。 */
    private fun probeAssetSize(downloadUrl: String, currentVersion: String): Long = runCatching {
        val request = Request.Builder()
            .url(downloadUrl)
            .head()
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "QingYu/$currentVersion (Android)")
            .build()
        quickHttp.execute(preferProxy = true) { client, _ ->
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use 0L
                resp.header("Content-Length")?.toLongOrNull() ?: 0L
            }
        }.value
    }.getOrDefault(0L)

    /** 可选增强：api.github.com 的最新 Release（200 才用；403/429 会抛错，由调用方 runCatching 静默吞掉）。 */
    private fun fetchLatestByApi(currentVersion: String): GithubRelease {
        val request = Request.Builder()
            .url(LATEST_RELEASE_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "QingYu/$currentVersion (Android)")
            .build()
        return quickHttp.execute(preferProxy = true) { client, _ ->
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
        }.value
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

    // ------------------------------------------------------------ 待安装元数据（跨进程重启恢复）

    private fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    private fun pendingMetaFile(context: Context): File = File(updatesDir(context), PENDING_META_NAME)

    /**
     * 下载并校验干净后，把「已下载待安装」的元数据写入 `cacheDir/updates/pending.json`。
     * 记录 tag / assetName / expectedSize（实际文件长度）以及还原 Release 对话框所需的说明信息。
     */
    fun savePendingUpdate(context: Context, release: GithubRelease, asset: GithubAsset, file: File) {
        runCatching {
            val dir = updatesDir(context)
            dir.mkdirs()
            val meta = PendingUpdateMeta(
                tag = release.tag_name.trim(),
                assetName = file.name,
                expectedSize = if (file.length() > 0L) file.length() else asset.size,
                downloadUrl = asset.browser_download_url,
                releaseName = release.name,
                releaseBody = release.body,
                htmlUrl = release.html_url,
                publishedAt = release.published_at,
            )
            pendingMetaFile(context).writeText(json.encodeToString(PendingUpdateMeta.serializer(), meta))
        }
    }

    /** 删除待安装元数据与缓存目录内全部更新包（安装成功 / 用户删除 / 版本已装上）。 */
    fun clearPendingUpdate(context: Context) {
        runCatching {
            val dir = updatesDir(context)
            dir.listFiles()?.forEach { f -> runCatching { if (f.isFile) f.delete() } }
            pendingMetaFile(context).delete()
        }
    }

    /**
     * 启动时（以及手动检查更新前）恢复「已下载、待安装」的更新包。
     *
     * - 元数据缺失 / 损坏：清理残留文件并返回 null；
     * - 当前版本已经 >= 待安装 tag（用户已装完新版本）：清理旧包与元数据并返回 null；
     * - APK 不存在或大小与 expectedSize 对不上：清理残留并返回 null；
     * - 否则返回 (file, release)，调用方无需联网即可直接进入 ReadyToInstall。
     */
    fun findPendingDownloadedUpdate(context: Context, currentVersion: String = Defaults.APP_VERSION): PendingUpdate? {
        val dir = updatesDir(context)
        val metaFile = pendingMetaFile(context)
        if (!metaFile.exists()) {
            // 没有元数据就没有可信的待安装包：顺手清掉上次中断留下的 .part / .apk
            clearPendingUpdate(context)
            return null
        }
        val meta = runCatching {
            json.decodeFromString(PendingUpdateMeta.serializer(), metaFile.readText())
        }.getOrNull()
        if (meta == null || meta.tag.isBlank()) {
            clearPendingUpdate(context)
            return null
        }
        val tag = meta.tag.trim()
        // 版本已经装上（currentVersion >= tag）或元数据无效：旧包与元数据一并清掉
        if (!isNewerVersion(tag, currentVersion)) {
            clearPendingUpdate(context)
            return null
        }
        val safeName = sanitizeFileName(meta.assetName)
        val apk = File(dir, safeName)
        val expected = meta.expectedSize
        val sizeOk = apk.isFile && apk.length() > 0L && (expected <= 0L || apk.length() == expected)
        if (!sizeOk) {
            clearPendingUpdate(context)
            return null
        }
        val downloadUrl = meta.downloadUrl.ifBlank {
            val ver = tag.removePrefix("v").removePrefix("V")
            "$RELEASES_DOWNLOAD_PREFIX$tag/${String.format(RELEASE_APK_NAME_TEMPLATE, ver)}"
        }
        val release = GithubRelease(
            tag_name = tag,
            name = meta.releaseName.ifBlank { "轻羽 ${tag.removePrefix("v").removePrefix("V")}" },
            body = meta.releaseBody.ifBlank { fallbackReleaseBody(tag) },
            html_url = meta.htmlUrl.ifBlank { "$RELEASES_TAG_PAGE_PREFIX$tag" },
            published_at = meta.publishedAt,
            assets = listOf(
                GithubAsset(
                    name = safeName,
                    browser_download_url = downloadUrl,
                    size = if (expected > 0L) expected else apk.length(),
                )
            ),
        )
        return PendingUpdate(file = apk, release = release)
    }

    // ------------------------------------------------------------ 下载

    /** 下载返回非 2xx 时抛出（只有 408 / 429 / 5xx 才值得重试，4xx 直接失败）。 */
    private class DownloadHttpError(val code: Int, message: String) : Exception(message)

    /**
     * v0.3.5：流式下载 APK 到 `cacheDir/updates/<assetName>`。
     *
     * - 本机 mihomo 混合端口 `127.0.0.1:7890` 可达时**优先走本机代理**（`正在通过本机代理下载 v0.3.5…`），
     *   失败自动回落直连（`正在直连下载 v0.3.5…`）；本机代理不可达时直连优先（安全 DNS · IPv4 优先 · DoH 回退），
     *   直连失败且代理可达时自动切代理；
     * - `readTimeout = 60s` / `connectTimeout = 15s` / `callTimeout = 5 分钟`，单次超时 / EOF / 不完整不再直接失败：
     *   自动重试最多 3 次，并支持 `.part` 断点续传（已有字节用 `Range: bytes=N-`，服务器忽略 Range 就从 0 重写）；
     * - 先写入 `<assetName>.part`，全部写完且字节数对齐（asset.size / Content-Length）才原子重命名覆盖正式文件。
     */
    suspend fun downloadApk(
        context: Context,
        asset: GithubAsset,
        versionLabel: String = "",
        onStatus: (statusText: String) -> Unit = {},
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(asset.name)
        val dir = File(context.cacheDir, "updates")
        val target = File(dir, safeName)
        val tmp = File(dir, "$safeName.part")
        val label = versionLabel.trim().ifBlank { versionFromAssetName(asset.name) }
        fun statusFor(route: RouteChannel): String =
            if (route == RouteChannel.LOCAL_PROXY) "正在通过本机代理下载 $label…" else "正在直连下载 $label…"

        runCatching {
            dir.mkdirs()
            if (tmp.exists()) tmp.delete()
            var lastError: Exception? = null
            val maxAttempts = 3
            for (attempt in 1..maxAttempts) {
                if (attempt > 1) runCatching { Thread.sleep(700L * (attempt - 1)) }
                try {
                    val routed = downloadHttp.execute(
                        preferProxy = true,
                        onAttempt = { route -> onStatus(statusFor(route)) },
                    ) { client, _ ->
                        downloadAttempt(client, asset, tmp, onProgress)
                    }
                    val expected = if (asset.size > 0L) asset.size else routed.value
                    if (expected > 0L && tmp.length() != expected) {
                        error("下载不完整（${tmp.length()} / $expected 字节），请重试")
                    }
                    if (!tmp.isFile || tmp.length() <= 0L) error("下载失败：无法写入更新包")
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                    if (!target.exists() || target.length() <= 0L) error("下载失败：无法写入更新包")
                    DiagLog.add("UPDATE", "下载完成（通道=${routed.channel.label}）：${target.name}（${target.length()} 字节）")
                    return@runCatching target
                } catch (e: DownloadHttpError) {
                    if (e.code in intArrayOf(408, 429, 500, 502, 503, 504)) {
                        lastError = e
                        DiagLog.add("UPDATE", "下载暂时失败（HTTP ${e.code}），第 $attempt/$maxAttempts 次，稍后重试…")
                    } else {
                        throw e
                    }
                } catch (e: IOException) {
                    lastError = e
                    DiagLog.add("UPDATE", "下载中断（${e.message ?: e.javaClass.simpleName}），第 $attempt/$maxAttempts 次，重试并尝试续传…")
                } catch (e: IllegalStateException) {
                    lastError = e
                    DiagLog.add("UPDATE", "下载未完成（${e.message ?: "未知原因"}），第 $attempt/$maxAttempts 次，重试…")
                }
            }
            throw lastError ?: IllegalStateException("下载失败：未知网络错误")
        }.recoverCatching { e ->
            runCatching { if (tmp.exists()) tmp.delete() }
            throw IllegalStateException(friendlyDownloadError(e))
        }
    }

    /**
     * 单次下载尝试（支持 .part 断点续传）：已有字节用 `Range: bytes=N-`；
     * 服务器返回 206 就追加，返回 200（忽略 Range）就截断重写。返回 .part 最终字节数。
     */
    private fun downloadAttempt(
        client: OkHttpClient,
        asset: GithubAsset,
        tmp: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Long {
        val existing = if (tmp.isFile) tmp.length() else 0L
        val builder = Request.Builder()
            .url(asset.browser_download_url)
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "QingYu/${Defaults.APP_VERSION} (Android)")
        if (existing > 0L) builder.header("Range", "bytes=$existing-")
        client.newCall(builder.build()).execute().use { resp ->
            if (resp.code == 416 && existing > 0L) {
                val totalFromRange = resp.header("Content-Range").orEmpty().substringAfterLast('/', "").toLongOrNull() ?: 0L
                if ((asset.size > 0L && existing == asset.size) || (totalFromRange > 0L && existing == totalFromRange)) {
                    onProgress(existing, existing)
                    return existing
                }
                tmp.delete()
                error("下载失败：断点续传位置无效（HTTP 416）")
            }
            if (!resp.isSuccessful) throw DownloadHttpError(resp.code, "下载失败：HTTP ${resp.code}")
            val body = resp.body ?: error("下载失败：响应为空")
            val append = existing > 0L && resp.code == 206
            val contentLength = body.contentLength()
            val total = when {
                append && contentLength > 0L -> existing + contentLength
                contentLength > 0L -> contentLength
                else -> asset.size
            }
            var downloaded = if (append) existing else 0L
            var lastTick = 0L
            body.byteStream().use { input ->
                FileOutputStream(tmp, append).use { output ->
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
            return downloaded
        }
    }

    /** 从资产文件名推导版本标签：`qingyu-release-0.3.5.apk` → `v0.3.5`；推不出就用「新版本」。 */
    fun versionFromAssetName(name: String): String {
        val m = Regex("([0-9]+(?:\\.[0-9]+)+)").find(name) ?: return "新版本"
        return "v${m.groupValues[1]}"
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
