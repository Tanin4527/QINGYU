package cc.tanin.qingyu.core.net

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import cc.tanin.qingyu.BuildConfig
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.UpdateChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 应用内更新：检查 GitHub Releases（Tanin4527/QINGYU）→ 下载 APK → 安装。
 *
 * v0.3.6 新增**用户可选更新下载通道**（[UpdateDownloadConfig]，持久化在 AppState）：
 * - `AUTO` 自动（推荐）：本机代理可达 → 本机代理 → 5 大镜像（+ 自定义镜像，按测速顺序 / 默认顺序）→ 直连；
 *   本机代理未监听 → 镜像 → 直连；
 * - `PROXY` 本机代理：只走 `127.0.0.1:7890`（mihomo 未运行直接报明确提示，不偷偷走别的通道）；
 * - `MIRROR` 镜像加速：只走所选镜像（或 `auto` 依次尝试全部镜像 / `custom` 自定义镜像前缀）；
 * - `DIRECT` 直连：只直连 GitHub（`Proxy.NO_PROXY` + [RelayDns.SafeDns]）。
 * 下载 / 检查更新失败会按规划顺序自动切换下一条通道并写日志。
 *
 * - [fetchLatestRelease]：**先**请求 `https://github.com/<repo>/releases/latest`（镜像通道则 `镜像前缀 + 原 URL`），
 *   直连 / 代理从 302 `Location` 取 tag（不消耗 api.github.com 匿名配额）；镜像跟随重定向后看最终 URL / 页面 / Location；
 *   再用 `api.github.com` 尽力增强更新说明（失败静默忽略）；
 * - [downloadApk]：流式下载到 `cacheDir/updates/<assetName>`，先写 `.part` 临时文件，**跨通道 / 跨镜像断点续传**
 *   （保留 `.part`，用 `Range: bytes=N-` 续传；服务器返回 200 忽略 Range 才从 0 重写），完成后按 `asset.size` 精确校验
 *   再原子重命名；**没有总时长上限**（`callTimeout = 0`），`connectTimeout = 15s` / `readTimeout = 60s` 只用来发现
 *   完全卡死的连接；单条通道失败最多重试 3 次；
 * - [probeMirrors]：并发探测 5 大镜像 + 自定义镜像（`Range: bytes=0-65535`、6 秒超时、跟随重定向），返回真实延迟；
 * - [savePendingUpdate] / [findPendingDownloadedUpdate] / [clearPendingUpdate]：已下载待安装元数据（`pending.json`）跨进程恢复；
 * - [installViaSystem] / [installViaRoot]：免 Root 系统安装器 / Root `su -c pm install -r` 静默安装；
 *   两条路径安装前都先经 [verifyApkBeforeInstall] 校验包名与签名证书 SHA-256 指纹与当前已安装版本一致，不匹配直接拒绝。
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

/**
 * v0.3.6：更新下载通道配置（来自 AppState：updateChannel / selectedMirrorId / customMirrorUrl）。
 * [mirrorOrder] 是最近一次镜像测速得到的可达镜像 id（越快越靠前），供「自动择优」排序使用。
 */
data class UpdateDownloadConfig(
    val channel: UpdateChannel = UpdateChannel.AUTO,
    val selectedMirrorId: String = UpdateMirrors.AUTO_ID,
    val customMirrorUrl: String = "",
    val mirrorOrder: List<String> = emptyList(),
) {
    companion object {
        fun fromState(state: AppState, mirrorOrder: List<String> = emptyList()): UpdateDownloadConfig =
            UpdateDownloadConfig(
                channel = state.updateChannel,
                selectedMirrorId = state.selectedMirrorId,
                customMirrorUrl = state.customMirrorUrl,
                mirrorOrder = mirrorOrder,
            )
    }
}

object UpdateManager {

    const val REPO = "Tanin4527/QINGYU"
    const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO/releases/latest"

    /** Beta 预览版通道（BuildConfig.UPDATE_CHANNEL == "beta"）：只列 Pre-release，绝不回落到正式版。 */
    const val UPDATE_CHANNEL_BETA = "beta"

    /** 预览版 tag 前缀与 GitHub Releases 列表接口（每页 15 条，覆盖全部 v0.4.0-preview.uiN）。 */
    const val BETA_PREVIEW_TAG_PREFIX = "v0.4.0-preview.ui"
    const val BETA_RELEASES_API_URL = "https://api.github.com/repos/$REPO/releases?per_page=15"

    /** 网页版 releases/latest：GitHub 返回 302 → /releases/tag/<tag>，不消耗 API 匿名配额。 */
    const val RELEASES_LATEST_PAGE_URL = "https://github.com/$REPO/releases/latest"
    const val RELEASES_TAG_PAGE_PREFIX = "https://github.com/$REPO/releases/tag/"
    const val RELEASES_DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"

    /** 镜像测速目标：仓库 README 原始文件（始终存在且很小，Range 只请求前 64 KB，测速快）。 */
    const val PROBE_TARGET_URL = "https://github.com/$REPO/raw/main/README.md"

    /** 测速 Range 头（只取前 64 KB）。 */
    const val PROBE_RANGE = "bytes=0-65535"

    /** 单条通道（同一镜像 / 代理 / 直连）最多重试次数。 */
    const val MAX_ATTEMPTS = 3

    /**
     * STORE-73：APK 流式下载的绝对大小上限（128 MB）。
     *
     * 无论远端声明大小、镜像返回的 Content-Length、断点续传已有 .part 还是未知长度的分块响应，
     * 只要目标 / 已下载字节超过该上限，立即取消连接、删除 .part 临时文件并报错（不重试、不切换其它通道）。
     */
    const val MAX_APK_BYTES = 128L * 1024L * 1024L

    /** cacheDir/updates/ 下的待安装元数据文件名 / 更新包命名模板。 */
    const val PENDING_META_NAME = "pending.json"
    const val RELEASE_APK_NAME_TEMPLATE = "qingyu-release-%s.apk"

    /** 安装动作的结果：started=true 表示安装流程已启动（系统安装器已拉起 / pm install 返回成功）。 */
    data class InstallOutcome(
        val started: Boolean,
        val message: String,
    )

    /** 安装前包名 / 签名证书校验结果：ok=false 时 message 为可直接展示的拒绝原因。 */
    data class ApkSignatureVerifyResult(
        val ok: Boolean,
        val message: String,
    )

    /**
     * 最近一次带 Context 入口（下载 / 待安装恢复 / 系统安装）缓存的 applicationContext。
     *
     * 旧的无 Context Root 入口 [installViaRoot]（File 版）靠它做安装前签名校验；只缓存
     * applicationContext，不持有 Activity，不会泄漏界面。缓存为空时 Root 安装直接拒绝（fail-closed），
     * 绝不跳过校验。新代码应优先调用带 Context 的 [installViaRoot] 重载。
     */
    @Volatile
    private var cachedAppContext: Context? = null

    private fun rememberContext(context: Context) {
        cachedAppContext = context.applicationContext ?: context
    }

    /**
     * 下载客户端（v0.3.6）：Proxy.NO_PROXY + 安全 DNS（IPv4 优先 / 过滤污染 / DoH 回退）。
     * **不设总时长上限**（callTimeout = 0）：只要数据还在持续到达，慢速下载也会一直跑完；
     * connectTimeout 15s / readTimeout 60s 只用来识别「完全卡死」的连接。
     */
    private val directDownloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(RelayDns.SafeDns.INSTANCE)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** 检查更新 / HEAD 探测用的短超时直连客户端：卡住也不拖慢检查。 */
    private val directQuickClient: OkHttpClient by lazy {
        directDownloadClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /** 镜像测速基础客户端（跟随重定向；每个镜像单独收紧到 6 秒超时）。 */
    private val probeBaseClient: OkHttpClient by lazy {
        directDownloadClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** 本机代理（127.0.0.1:7890）客户端缓存：下载 / 检查更新各一套（超时不同）。 */
    private val proxyDownloadClients = ConcurrentHashMap<Int, OkHttpClient>()
    private val proxyQuickClients = ConcurrentHashMap<Int, OkHttpClient>()

    private fun clientFor(route: UpdateRoute, quick: Boolean): OkHttpClient {
        val base = if (quick) directQuickClient else directDownloadClient
        if (route.kind != UpdateRouteKind.PROXY) return base
        val port = MihomoRuntime.MIXED_PORT
        val cache = if (quick) proxyQuickClients else proxyDownloadClients
        return cache.getOrPut(port) {
            base.newBuilder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(LocalProxy.HOST, port)))
                .build()
        }
    }

    /** 把原始 GitHub URL 按路线改写成实际请求地址（镜像路线加前缀；代理 / 直连保持原 URL）。 */
    private fun urlFor(route: UpdateRoute, originalUrl: String): String? = when (route.kind) {
        UpdateRouteKind.MIRROR -> route.mirror?.let { UpdateMirrors.mirrorUrl(it.prefix, originalUrl) }
        else -> originalUrl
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

    /** 远端 tag 是否比当前版本新：v0.1.2 > 0.1.1，v0.2.0 > 0.1.9，v0.4.0 > 0.4.0-beta1，位数不同时缺位按 0 处理。 */
    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remote = parseVersion(remoteTag)
        val current = parseVersion(currentVersion)
        val size = maxOf(remote.size, current.size)
        for (i in 0 until size) {
            val r = remote.getOrElse(i) { 0 }
            val c = current.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        // 数字版本相同：alpha < beta < rc < 正式版，忽略 + 后的构建信息。
        if (remoteTag.isBlank() || currentVersion.isBlank()) return false
        val remotePre = prereleaseTokens(remoteTag)
        val currentPre = prereleaseTokens(currentVersion)
        if (remotePre.isEmpty() || currentPre.isEmpty()) {
            return remotePre.isEmpty() && currentPre.isNotEmpty()
        }
        for (i in 0 until minOf(remotePre.size, currentPre.size)) {
            val r = remotePre[i]
            val c = currentPre[i]
            if (r == c) continue
            val rn = r.all { it in '0'..'9' }
            val cn = c.all { it in '0'..'9' }
            val cmp = when {
                rn && cn -> r.toBigInteger().compareTo(c.toBigInteger())
                rn -> -1
                cn -> 1
                else -> r.compareTo(c)
            }
            if (cmp != 0) return cmp > 0
        }
        return remotePre.size > currentPre.size
    }

    private fun prereleaseTokens(raw: String): List<String> {
        val version = raw.trim().substringBefore('+')
        val suffix = version.substringAfter('-', "").lowercase(java.util.Locale.ROOT)
        return Regex("[0-9]+|[^0-9.\\-]+").findAll(suffix).map { it.value }.toList()
    }

    /** 统一成带 `v` 的版本标签，用于界面显示（`0.1.2` → `v0.1.2`）。 */
    fun versionLabel(tag: String): String {
        val t = tag.trim()
        if (t.isEmpty()) return t
        return if (t.startsWith("v", ignoreCase = true)) "v${t.substring(1)}" else "v$t"
    }

    // ------------------------------------------------------------ 资产选择

    /** 从 Release 资源里挑安装包：只认 `.apk`，优先 Beta 预览包（含 coexist / beta），其次文件名不带 debug 的（release 包），再其次含 release 的。 */
    fun pickApkAsset(assets: List<GithubAsset>): GithubAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.browser_download_url.isNotBlank() }
        if (apks.isEmpty()) return null
        val betaPreview = apks.filter {
            it.name.contains("coexist", ignoreCase = true) || it.name.contains("beta", ignoreCase = true)
        }
        if (betaPreview.isNotEmpty()) {
            return betaPreview.firstOrNull { it.name.contains("coexist", ignoreCase = true) } ?: betaPreview.first()
        }
        val nonDebug = apks.filter { !it.name.contains("debug", ignoreCase = true) }
        val pool = nonDebug.ifEmpty { apks }
        return pool.firstOrNull { it.name.contains("release", ignoreCase = true) } ?: pool.first()
    }

    // ------------------------------------------------------------ Beta 预览版通道解析 / 选择（纯函数，可单测）

    /** 当前安装包是否走 Beta 预览版更新通道（由 BuildConfig.UPDATE_CHANNEL 写入）。 */
    fun isBetaChannel(): Boolean = BuildConfig.UPDATE_CHANNEL == UPDATE_CHANNEL_BETA

    /** 当前内置的预览版标签（BuildConfig.BETA_PREVIEW_TAG，如 v0.4.0-preview.ui3）。 */
    fun currentBetaPreviewTag(): String = BuildConfig.BETA_PREVIEW_TAG

    /** 解析预览版 tag 的 ui 序号：`v0.4.0-preview.ui3` → 3；不符合格式返回 null。 */
    fun parseBetaPreviewUi(tag: String): Int? {
        val m = Regex("^v0\\.4\\.0-preview\\.ui(\\d+)$").matchEntire(tag.trim()) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    /** 远端预览版是否严格新于当前内置预览版（按 ui 序号数值比较：ui10 > ui3）。 */
    fun isNewerBetaPreview(remoteTag: String, currentTag: String): Boolean {
        val remote = parseBetaPreviewUi(remoteTag) ?: return false
        val current = parseBetaPreviewUi(currentTag) ?: return false
        return remote > current
    }

    /** 是否为可用的预览版条目：非 draft、prerelease、tag 为 v0.4.0-preview.uiN 且带 .apk 资产。 */
    fun isBetaPreviewRelease(release: GithubRelease): Boolean =
        !release.draft &&
            release.prerelease &&
            release.tag_name.trim().startsWith(BETA_PREVIEW_TAG_PREFIX) &&
            parseBetaPreviewUi(release.tag_name) != null &&
            pickBetaApkAsset(release.assets) != null

    /** 从 /releases 列表里挑出 ui 序号最大的可用预览版；没有可用条目返回 null。 */
    fun pickLatestBetaPreview(releases: List<GithubRelease>): GithubRelease? =
        releases.filter { isBetaPreviewRelease(it) }
            .maxByOrNull { parseBetaPreviewUi(it.tag_name) ?: -1 }

    /** 从资产里挑 Beta 预览版安装包：只认 .apk，优先文件名含 coexist，其次含 beta。 */
    fun pickBetaApkAsset(assets: List<GithubAsset>): GithubAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.browser_download_url.isNotBlank() }
        if (apks.isEmpty()) return null
        val preferred = apks.filter {
            it.name.contains("coexist", ignoreCase = true) || it.name.contains("beta", ignoreCase = true)
        }
        val pool = preferred.ifEmpty {
            apks.filter { !it.name.contains("debug", ignoreCase = true) }.ifEmpty { apks }
        }
        return pool.firstOrNull { it.name.contains("coexist", ignoreCase = true) }
            ?: pool.firstOrNull { it.name.contains("beta", ignoreCase = true) }
            ?: pool.first()
    }

    // ------------------------------------------------------------ 检查更新

    /**
     * 查询最新正式版 Release（遵守 [config] 的下载通道）。
     *
     * 1. **主路径（无限流）**：按 [UpdateRoutePlanner] 规划的路线依次尝试 `releases/latest`
     *    （直连 / 代理：不跟随重定向，从 `302 Location: .../releases/tag/<tag>` 取 tag；
     *    镜像：请求 `镜像前缀 + 原 URL`，跟随重定向后从最终 URL / 页面 / Location 取 tag），
     *    再用该路线 HEAD（失败回落 `Range: bytes=0-0`）探测真实 `Content-Length`；
     * 2. **可选增强**：再尽力用 `api.github.com`（仅代理 / 直连路线）增强说明与资产信息，失败静默忽略；
     * 3. 所有规划路线都失败才返回错误（带每条通道的失败原因）。
     */
    suspend fun fetchLatestRelease(
        currentVersion: String = Defaults.APP_VERSION,
        config: UpdateDownloadConfig = UpdateDownloadConfig(),
    ): Result<GithubRelease> =
        withContext(Dispatchers.IO) {
            runCatching {
                // Beta 预览版通道：只查 Pre-release 的 v0.4.0-preview.uiN，绝不请求正式版 releases/latest
                if (isBetaChannel()) {
                    return@runCatching fetchLatestBetaPreview(currentVersion, config)
                }
                val proxyReachable = LocalProxy.isListening()
                val plan = UpdateRoutePlanner.plan(
                    channel = config.channel,
                    proxyReachable = proxyReachable,
                    selectedMirrorId = config.selectedMirrorId,
                    customMirrorUrl = config.customMirrorUrl,
                    mirrorOrder = config.mirrorOrder,
                )
                if (plan.isEmpty()) {
                    error(
                        UpdateRoutePlanner.emptyPlanMessage(
                            config.channel, proxyReachable, config.selectedMirrorId, config.customMirrorUrl,
                        ) ?: "没有可用的检查更新通道"
                    )
                }
                val errors = ArrayList<String>()
                var found: GithubRelease? = null
                // 检查更新别拖太久：最多 30 秒（所有通道都短超时；超时后直接给出已有错误）
                val deadlineNs = System.nanoTime() + 30_000_000_000L
                for ((idx, route) in plan.withIndex()) {
                    if (idx > 0 && System.nanoTime() > deadlineNs) break
                    val latestUrl = urlFor(route, RELEASES_LATEST_PAGE_URL)
                    if (latestUrl == null) {
                        errors += "${route.label}：镜像地址无效"
                        continue
                    }
                    val attempt = runCatching { fetchLatestByRedirect(currentVersion, route, latestUrl) }
                    val release = attempt.getOrNull()
                    if (release != null) {
                        found = release
                        if (idx > 0) DiagLog.add("UPDATE", "检查更新：通过${route.label}通道获取到最新版本 ${release.tag_name}")
                        break
                    }
                    val reason = attempt.exceptionOrNull()?.message ?: "未知错误"
                    errors += "${route.label}：$reason"
                    DiagLog.add("UPDATE", "检查更新（${config.channel.label}）：${route.label}通道失败（$reason），尝试下一条通道")
                }
                val fromRedirect = found
                if (fromRedirect != null) {
                    // API 增强（尽力而为）：失败不阻塞，直接返回跳转推导出的精简 Release
                    val enriched = runCatching { fetchLatestByApi(currentVersion, plan) }.getOrNull()
                    val apiUsable = enriched != null &&
                        enriched.tag_name.isNotBlank() &&
                        pickApkAsset(enriched.assets) != null &&
                        enriched.tag_name.trim() == fromRedirect.tag_name.trim()
                    return@runCatching if (apiUsable) enriched!! else fromRedirect
                }
                when {
                    errors.any { it.contains("还没有已发布") } -> error("仓库里还没有已发布的 Release")
                    errors.any { isRateLimited(it) } -> error("GitHub 访问受限（HTTP 403），请稍后再试")
                    errors.size == 1 -> error(errors[0])
                    errors.isNotEmpty() -> error("检查更新失败：${errors.joinToString("；")}")
                    else -> error("检查更新失败：未知网络错误")
                }
            }.recoverCatching { e ->
                throw IllegalStateException(friendlyCheckError(e))
            }
        }

    private fun isRateLimited(text: String?): Boolean {
        val msg = text.orEmpty()
        return msg.contains("HTTP 403") || msg.contains("HTTP 429") || msg.contains("访问受限")
    }

    /** 主路径：按指定路线请求 releases/latest → 取出最新 tag → 拼出 Release。 */
    private fun fetchLatestByRedirect(currentVersion: String, route: UpdateRoute, latestUrl: String): GithubRelease {
        val request = Request.Builder()
            .url(latestUrl)
            .header("Accept", "text/html")
            .header("User-Agent", "QingYu/$currentVersion (Android)")
            .build()
        val client = clientFor(route, quick = true)
        val tag: String = if (route.kind == UpdateRouteKind.MIRROR) {
            // 镜像节点：跟随重定向后再看最终 URL / 页面里的 /releases/tag/（有的镜像直接代理 302 目标，有的 302 回 github.com）
            val follow = client.newBuilder().followRedirects(true).followSslRedirects(true).build()
            val viaFollow = runCatching {
                follow.newCall(request).execute().use { resp ->
                    val fromFinal = extractTagFromReleaseUrl(resp.request.url.toString())
                    val fromLocation = extractTagFromReleaseUrl(resp.header("Location").orEmpty())
                    val fromBody = if (resp.isSuccessful) extractTagFromHtml(resp.body?.string().orEmpty()) else null
                    when {
                        fromFinal != null -> fromFinal
                        fromLocation != null -> fromLocation
                        fromBody != null -> fromBody
                        resp.code == 404 -> error("仓库里还没有已发布的 Release")
                        resp.code == 403 || resp.code == 429 ->
                            error("GitHub 访问受限（HTTP ${resp.code}），请稍后再试")
                        !resp.isSuccessful -> error("检查更新失败：HTTP ${resp.code}")
                        else -> error("检查更新失败：未找到最新版本号")
                    }
                }
            }
            viaFollow.getOrElse { followErr ->
                // 跟随重定向失败（例如镜像 302 回 github.com 但直连不通）：改看不重定向的 Location
                val noFollow = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
                val fromLocation = runCatching {
                    noFollow.newCall(request).execute().use { resp ->
                        extractTagFromReleaseUrl(resp.header("Location").orEmpty())
                    }
                }.getOrNull()
                fromLocation ?: throw (followErr as? Exception ?: IllegalStateException(followErr.message ?: "检查更新失败"))
            }
        } else {
            val noRedirectClient = client.newBuilder()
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
        }
        return buildReleaseFromRedirect(tag, currentVersion, route)
    }

    /** 从 `https://github.com/.../releases/tag/<tag>`（或镜像前缀后的 / 相对 / 带查询串的 Location）里取出 tag。 */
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

    /** 从不跟随重定向的 HTML 页面里找 `/releases/tag/<tag>` 链接（镜像直接代理 200 页面时用）。 */
    private fun extractTagFromHtml(html: String): String? {
        if (html.isBlank()) return null
        val m = Regex("/releases/tag/([^\"'\\s<>?#\\\\]+)").find(html) ?: return null
        val raw = m.groupValues[1].trim('/')
        if (raw.isBlank()) return null
        return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).trim().takeIf { it.isNotBlank() }
    }

    /** 用 tag 拼出直链下载地址并经同一路线 HEAD 探测大小；HEAD 失败非致命（size 记 0，下载时以实际 Content-Length 为准）。 */
    private fun buildReleaseFromRedirect(tag: String, currentVersion: String, route: UpdateRoute): GithubRelease {
        val ver = tag.trim().removePrefix("v").removePrefix("V")
        val assetName = String.format(RELEASE_APK_NAME_TEMPLATE, ver)
        val downloadUrl = "$RELEASES_DOWNLOAD_PREFIX$tag/$assetName"
        val size = probeAssetSize(downloadUrl, currentVersion, route)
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

    /** 尽力探测直链大小：经同一路线 HEAD 跟随 302 后取 Content-Length；HEAD 失败回落 `Range: bytes=0-0` 读 Content-Range，任何失败返回 0。 */
    private fun probeAssetSize(downloadUrl: String, currentVersion: String, route: UpdateRoute): Long = runCatching {
        val target = urlFor(route, downloadUrl) ?: return@runCatching 0L
        val client = clientFor(route, quick = true)
        val headReq = Request.Builder()
            .url(target)
            .head()
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "QingYu/$currentVersion (Android)")
            .build()
        val head = runCatching {
            client.newCall(headReq).execute().use { resp ->
                if (!resp.isSuccessful) 0L else resp.header("Content-Length")?.toLongOrNull() ?: 0L
            }
        }.getOrDefault(0L)
        if (head > 0L) return@runCatching head
        val rangeReq = Request.Builder()
            .url(target)
            .header("Range", "bytes=0-0")
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "QingYu/$currentVersion (Android)")
            .build()
        client.newCall(rangeReq).execute().use { resp ->
            val total = resp.header("Content-Range").orEmpty().substringAfterLast('/', "").toLongOrNull() ?: 0L
            if (total > 0L) total else resp.header("Content-Length")?.toLongOrNull() ?: 0L
        }
    }.getOrDefault(0L)

    /** 可选增强：api.github.com 的最新 Release（仅代理 / 直连路线；403/429 会抛错，由调用方 runCatching 静默吞掉）。 */
    private fun fetchLatestByApi(currentVersion: String, plan: List<UpdateRoute>): GithubRelease {
        val apiRoutes = plan.filter { it.kind != UpdateRouteKind.MIRROR }
        if (apiRoutes.isEmpty()) error("镜像通道不查询 api.github.com")
        var last: Exception? = null
        for (route in apiRoutes) {
            val request = Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "QingYu/$currentVersion (Android)")
                .build()
            try {
                return clientFor(route, quick = true).newCall(request).execute().use { resp ->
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
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("检查更新失败：未知网络错误")
    }

    /**
     * Beta 预览版通道（BuildConfig.UPDATE_CHANNEL == "beta"）：
     * 只请求 `api.github.com/repos/<repo>/releases?per_page=15`（遵守所选下载通道与 gh-proxy 镜像前缀），
     * 过滤 draft=false && prerelease=true && tag 为 v0.4.0-preview.ui<N> 且带 APK 的条目，
     * 按 ui<N> 数值取最新一条。绝不请求正式版 releases/latest。
     */
    private fun fetchLatestBetaPreview(currentVersion: String, config: UpdateDownloadConfig): GithubRelease {
        val proxyReachable = LocalProxy.isListening()
        val plan = UpdateRoutePlanner.plan(
            channel = config.channel,
            proxyReachable = proxyReachable,
            selectedMirrorId = config.selectedMirrorId,
            customMirrorUrl = config.customMirrorUrl,
            mirrorOrder = config.mirrorOrder,
        )
        if (plan.isEmpty()) {
            error(
                UpdateRoutePlanner.emptyPlanMessage(
                    config.channel, proxyReachable, config.selectedMirrorId, config.customMirrorUrl,
                ) ?: "没有可用的预览版检查通道"
            )
        }
        val errors = ArrayList<String>()
        val deadlineNs = System.nanoTime() + 30_000_000_000L
        for ((idx, route) in plan.withIndex()) {
            if (idx > 0 && System.nanoTime() > deadlineNs) break
            val apiUrl = urlFor(route, BETA_RELEASES_API_URL)
            if (apiUrl == null) {
                errors += "${route.label}：镜像地址无效"
                continue
            }
            val request = Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "QingYu/$currentVersion (Android)")
                .build()
            val attempt = runCatching {
                clientFor(route, quick = true).newCall(request).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    when {
                        resp.code == 404 -> error("仓库里还没有已发布的预览版")
                        resp.code == 403 || resp.code == 429 ->
                            error("GitHub 访问受限（HTTP ${resp.code}），请稍后再试")
                        !resp.isSuccessful -> error("检查预览版更新失败：HTTP ${resp.code}")
                    }
                    val releases = json.decodeFromString(ListSerializer(GithubRelease.serializer()), body)
                    pickLatestBetaPreview(releases) ?: error("预览版通道暂无可用的预览版安装包")
                }
            }
            val release = attempt.getOrNull()
            if (release != null) {
                if (idx > 0) DiagLog.add("UPDATE", "检查预览版更新：通过${route.label}通道获取到最新预览版 ${release.tag_name}")
                return release
            }
            val reason = attempt.exceptionOrNull()?.message ?: "未知错误"
            errors += "${route.label}：$reason"
            DiagLog.add("UPDATE", "检查预览版更新（${config.channel.label}）：${route.label}通道失败（$reason），尝试下一条通道")
        }
        when {
            errors.any { isRateLimited(it) } -> error("GitHub 访问受限（HTTP 403），请稍后再试")
            errors.size == 1 -> error(errors[0])
            errors.isNotEmpty() -> error("检查预览版更新失败：${errors.joinToString("；")}")
            else -> error("检查预览版更新失败：未知网络错误")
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

    // ------------------------------------------------------------ 镜像测速（v0.3.6）

    /**
     * 并发探测 5 大内置镜像 + 可选自定义镜像：每个镜像请求 `镜像前缀 + PROBE_TARGET_URL`，
     * 带 `Range: bytes=0-65535`、6 秒超时、跟随重定向；返回真实延迟 / 状态码（`302 → 正常`）。
     */
    suspend fun probeMirrors(
        customMirrorUrl: String = "",
        timeoutMs: Long = 6_000L,
    ): List<MirrorProbeResult> = withContext(Dispatchers.IO) {
        val mirrors = UpdateMirrors.enabledMirrors(customMirrorUrl)
        coroutineScope {
            mirrors.map { mirror ->
                async { probeMirror(mirror, PROBE_TARGET_URL, timeoutMs) }
            }.awaitAll()
        }
    }

    /** 单个镜像测速（同步，可单测）：可达返回真实耗时与状态码；失败 / 超时返回「不可用」。 */
    fun probeMirror(
        mirror: MirrorNode,
        targetUrl: String = PROBE_TARGET_URL,
        timeoutMs: Long = 6_000L,
    ): MirrorProbeResult {
        val url = UpdateMirrors.mirrorUrl(mirror.prefix, targetUrl)
            ?: return MirrorProbeResult(mirror = mirror, reachable = false, error = "镜像地址无效")
        val client = probeBaseClient.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 1_500L, TimeUnit.MILLISECONDS)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Range", PROBE_RANGE)
            .header("Accept", "*/*")
            .header("User-Agent", "QingYu/${Defaults.APP_VERSION} (Android)")
            .build()
        val started = System.nanoTime()
        fun elapsed(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        return try {
            client.newCall(request).execute().use { resp ->
                val ms = elapsed()
                val firstCode = generateSequence(resp.priorResponse) { it.priorResponse }.lastOrNull()?.code ?: resp.code
                val redirected = resp.priorResponse != null
                if (resp.isSuccessful) {
                    // 读一小段响应体，确认数据真的开始到达（Range 只请求了 64 KB）
                    runCatching { resp.peekBody(1024) }
                    MirrorProbeResult(
                        mirror = mirror,
                        reachable = true,
                        latencyMs = ms,
                        httpCode = resp.code,
                        firstCode = firstCode,
                        redirected = redirected,
                    )
                } else {
                    MirrorProbeResult(
                        mirror = mirror,
                        reachable = false,
                        latencyMs = ms,
                        httpCode = resp.code,
                        firstCode = firstCode,
                        redirected = redirected,
                        error = "HTTP ${resp.code}",
                    )
                }
            }
        } catch (e: Exception) {
            MirrorProbeResult(mirror = mirror, reachable = false, latencyMs = elapsed(), error = e.message ?: e.javaClass.simpleName)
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
        rememberContext(context)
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
        rememberContext(context)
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
        // 版本已经装上（Beta 预览通道按 ui 序号比较，正式版按语义版本比较）或元数据无效：旧包与元数据一并清掉
        val pendingNewer = if (isBetaChannel()) {
            isNewerBetaPreview(tag, currentBetaPreviewTag())
        } else {
            isNewerVersion(tag, currentVersion)
        }
        if (!pendingNewer) {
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

    /** 下载返回非 2xx 时抛出（只有 408 / 429 / 5xx 才值得重试，其余 4xx 直接失败并切换下一条通道）。 */
    private class DownloadHttpError(val code: Int, message: String) : Exception(message)

    /**
     * STORE-73：APK 超过 [MAX_APK_BYTES] 绝对上限时抛出。
     * 调用方必须删除 .part 并直接向上抛（不重试、不切换其它通道）。
     */
    private class ApkSizeCapExceededException(limit: Long) :
        Exception("安装包超过大小上限（${limit / (1024L * 1024L)} MB），已取消下载")

    /** 各通道对应的状态文案（同时写入界面状态行与诊断日志）。 */
    private fun statusFor(route: UpdateRoute, label: String): String = when (route.kind) {
        UpdateRouteKind.PROXY -> "正在通过本机代理下载 $label…"
        UpdateRouteKind.MIRROR -> "正在通过镜像 ${route.mirror?.name.orEmpty().ifBlank { "（自定义）" }} 下载 $label…"
        UpdateRouteKind.DIRECT -> "正在直连下载 $label…"
    }

    /**
     * v0.3.6：流式下载 APK 到 `cacheDir/updates/<assetName>`，严格按 [config] 的下载通道与镜像选择执行。
     *
     * - 先按 [UpdateRoutePlanner] 规划路线（自动 / 本机代理 / 镜像加速 / 直连），由 [onStatus] 告知当前来源，
     *   例：`正在通过镜像 gh-proxy.org 下载 v0.3.6…`；下载过程中由 [onSpeed] 回报实时速度（字节/秒）；
     * - **跨通道 / 跨镜像断点续传**：每条路线最多重试 [MAX_ATTEMPTS]（3）次；一条路线失败后**保留 `.part`**，
     *   下一条通道用 `Range: bytes=N-` 续传（服务器返回 206 追加；返回 200 忽略 Range 才从 0 重写）；
     * - **无总时长上限**：下载客户端 `callTimeout = 0`，`connectTimeout = 15s` / `readTimeout = 60s` 只用来发现死连接；
     * - 先写 `<assetName>.part`，全部写完且字节数与 `asset.size`（或 Content-Length）精确一致才原子重命名；
     *   字节数不符时删掉 `.part` 并切换下一条通道；
     * - **STORE-73 绝对大小上限**：声明大小 / 断点续传 `.part` / 流式累计字节任一超过 [MAX_APK_BYTES]（128 MB）
     *   立即取消连接、删除 `.part` 并报错，不再重试也不切换其它通道。
     */
    suspend fun downloadApk(
        context: Context,
        asset: GithubAsset,
        versionLabel: String = "",
        config: UpdateDownloadConfig = UpdateDownloadConfig(),
        onStatus: (statusText: String) -> Unit = {},
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        onSpeed: (bytesPerSecond: Long) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        rememberContext(context)
        val safeName = sanitizeFileName(asset.name)
        val dir = File(context.cacheDir, "updates")
        val target = File(dir, safeName)
        val tmp = File(dir, "$safeName.part")
        val label = versionLabel.trim().ifBlank { versionFromAssetName(asset.name) }
        val proxyReachable = LocalProxy.isListening()
        val plan = UpdateRoutePlanner.plan(
            channel = config.channel,
            proxyReachable = proxyReachable,
            selectedMirrorId = config.selectedMirrorId,
            customMirrorUrl = config.customMirrorUrl,
            mirrorOrder = config.mirrorOrder,
        )
        if (plan.isEmpty()) {
            val msg = UpdateRoutePlanner.emptyPlanMessage(
                config.channel, proxyReachable, config.selectedMirrorId, config.customMirrorUrl,
            ) ?: "没有可用的下载通道"
            DiagLog.add("UPDATE", "无法开始下载：$msg")
            return@withContext Result.failure(IllegalStateException(msg))
        }

        runCatching {
            dir.mkdirs()
            // STORE-73：绝对大小上限 fail-closed。远端声明大小或已有 .part 超限时，先删临时文件再报错，
            // 不进入任何通道（避免借镜像 / 断点续传把超大文件写满存储）。
            if (asset.size > MAX_APK_BYTES) {
                runCatching { tmp.delete() }
                throw ApkSizeCapExceededException(MAX_APK_BYTES)
            }
            if (tmp.exists() && tmp.length() > MAX_APK_BYTES) {
                runCatching { tmp.delete() }
                throw ApkSizeCapExceededException(MAX_APK_BYTES)
            }
            // 跨通道 / 跨镜像断点续传：已有 .part 且还没达到目标大小时保留，后续用 Range 续传；
            // 只有 .part 已经 >= asset.size（旧残留 / 上次完整但未重命名）才删掉重下。
            if (tmp.exists() && asset.size > 0L && tmp.length() >= asset.size) tmp.delete()
            if (tmp.exists() && tmp.length() > 0L) {
                DiagLog.add("UPDATE", "发现未完成的更新包 .part（${tmp.length()} 字节），将继续断点续传")
            }
            DiagLog.add("UPDATE", "下载通道（${config.channel.label}）：${plan.joinToString(" → ") { it.label }}")
            val errors = ArrayList<String>()
            val maxAttempts = MAX_ATTEMPTS
            for ((routeIdx, route) in plan.withIndex()) {
                val url = urlFor(route, asset.browser_download_url)
                if (url == null) {
                    errors += "${route.label}：镜像地址无效"
                    continue
                }
                val statusText = statusFor(route, label)
                onStatus(statusText)
                if (routeIdx > 0) {
                    DiagLog.add("UPDATE", "切换到${route.label}通道继续下载（保留 .part ${tmp.length()} 字节，断点续传）")
                }
                val client = clientFor(route, quick = false)
                var routeError: String? = null
                for (attempt in 1..maxAttempts) {
                    if (attempt > 1) runCatching { Thread.sleep(700L * (attempt - 1)) }
                    val meter = SpeedMeter()
                    try {
                        val downloaded = downloadAttempt(client, url, asset, tmp, onProgress, onSpeed, meter)
                        val expected = if (asset.size > 0L) asset.size else downloaded
                        if (expected > 0L && downloaded != expected) {
                            // 大小对不上（镜像返回错误页 / 被截断）：删掉 .part，切换下一条通道
                            runCatching { tmp.delete() }
                            routeError = "下载大小不符（$downloaded / $expected 字节）"
                            DiagLog.add("UPDATE", "下载大小不符（${route.label}：$downloaded / $expected 字节），已删除 .part 并切换通道")
                            break
                        }
                        if (!tmp.isFile || tmp.length() <= 0L) error("下载失败：无法写入更新包")
                        if (target.exists()) target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.copyTo(target, overwrite = true)
                            tmp.delete()
                        }
                        if (!target.exists() || target.length() <= 0L) error("下载失败：无法写入更新包")
                        DiagLog.add("UPDATE", "下载完成（通道=${route.label}）：${target.name}（${target.length()} 字节）")
                        return@runCatching target
                    } catch (e: ApkSizeCapExceededException) {
                        // STORE-73：超限立即取消，删掉临时文件并直接向上抛（不重试 / 不切换通道）
                        runCatching { tmp.delete() }
                        DiagLog.add("UPDATE", "下载已取消（${e.message}，${route.label}），已删除临时文件 .part")
                        throw e
                    } catch (e: DownloadHttpError) {
                        if (e.code in intArrayOf(408, 429, 500, 502, 503, 504)) {
                            routeError = "HTTP ${e.code}"
                            DiagLog.add("UPDATE", "下载暂时失败（HTTP ${e.code}，${route.label}），第 $attempt/$maxAttempts 次，稍后重试…")
                        } else {
                            routeError = e.message ?: "HTTP ${e.code}"
                            DiagLog.add("UPDATE", "下载失败（HTTP ${e.code}，${route.label}）：${e.message}；切换下一条通道")
                            break
                        }
                    } catch (e: IOException) {
                        routeError = e.message ?: e.javaClass.simpleName
                        DiagLog.add(
                            "UPDATE",
                            "下载中断（${e.message ?: e.javaClass.simpleName}，${route.label}），第 $attempt/$maxAttempts 次，" +
                                "保留 .part（${tmp.length()} 字节）重试并尝试续传…"
                        )
                    } catch (e: IllegalStateException) {
                        routeError = e.message ?: "未知原因"
                        DiagLog.add("UPDATE", "下载未完成（${e.message ?: "未知原因"}，${route.label}），第 $attempt/$maxAttempts 次，重试…")
                    }
                }
                val reason = routeError
                if (reason != null) {
                    errors += "${route.label}：$reason"
                    if (routeIdx < plan.lastIndex) {
                        DiagLog.add("UPDATE", "${route.label}通道失败（$reason），切换下一条通道（保留 .part ${tmp.length()} 字节）")
                    }
                }
            }
            throw IllegalStateException(errors.joinToString("；").ifBlank { "下载失败：未知网络错误" })
        }.recoverCatching { e ->
            // 注意：不删除 .part —— 保留已下载的字节，用户重试或下次下载可以继续断点续传
            throw IllegalStateException(friendlyDownloadError(e))
        }
    }

    /**
     * 单次下载尝试（支持 .part 断点续传）：已有字节用 `Range: bytes=N-`；
     * 服务器返回 206 就追加，返回 200（忽略 Range）就截断从 0 重写。返回 .part 最终字节数。
     * 读取中途抛 IOException 时 .part 里已写入的字节会保留，供下一次重试 / 下一条通道续传。
     */
    private fun downloadAttempt(
        client: OkHttpClient,
        url: String,
        asset: GithubAsset,
        tmp: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
        onSpeed: (bytesPerSecond: Long) -> Unit,
        meter: SpeedMeter,
    ): Long {
        val existing = if (tmp.isFile) tmp.length() else 0L
        // STORE-73：已有 .part 超限直接删掉并拒绝续传
        if (existing > MAX_APK_BYTES) {
            runCatching { tmp.delete() }
            throw ApkSizeCapExceededException(MAX_APK_BYTES)
        }
        val builder = Request.Builder()
            .url(url)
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
                throw DownloadHttpError(416, "下载失败：断点续传位置无效（HTTP 416）")
            }
            if (!resp.isSuccessful) throw DownloadHttpError(resp.code, "下载失败：HTTP ${resp.code}")
            val body = resp.body ?: error("下载失败：响应为空")
            val append = existing > 0L && resp.code == 206
            if (existing > 0L && !append) {
                DiagLog.add("UPDATE", "服务器返回 ${resp.code}（不支持 Range 续传），从 0 重写 .part")
            }
            val contentLength = body.contentLength()
            val total = when {
                append && contentLength > 0L -> existing + contentLength
                contentLength > 0L -> contentLength
                else -> asset.size
            }
            // STORE-73：响应声明 / 推算出的总大小超限 → 不读正文，直接关流取消连接并删除 .part
            if (total > MAX_APK_BYTES) {
                runCatching { tmp.delete() }
                throw ApkSizeCapExceededException(MAX_APK_BYTES)
            }
            var downloaded = if (append) existing else 0L
            var lastTick = 0L
            meter.reset()
            onSpeed(0L)
            try {
                body.byteStream().use { input ->
                    FileOutputStream(tmp, append).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            // STORE-73：累计字节超过绝对上限立即中止（抛异常 → use{} 关闭流并取消未读完的响应体）
                            if (downloaded > MAX_APK_BYTES) throw ApkSizeCapExceededException(MAX_APK_BYTES)
                            val now = SystemClock.uptimeMillis()
                            if (now - lastTick >= 120L) {
                                lastTick = now
                                onProgress(downloaded, total)
                                onSpeed(meter.onProgress(downloaded))
                            }
                        }
                        output.flush()
                    }
                }
            } catch (e: ApkSizeCapExceededException) {
                // 流已关闭后再删临时文件，避免继续占用存储
                runCatching { tmp.delete() }
                throw e
            }
            onProgress(downloaded, total)
            onSpeed(meter.onProgress(downloaded))
            if (downloaded <= 0L) {
                runCatching { tmp.delete() }
                error("下载失败：文件为空")
            }
            if (total > 0L && downloaded != total) {
                // 连接提前结束（不完整）：保留 .part，抛 IOException 交给重试 / 下一条通道续传
                throw IOException("下载不完整（$downloaded / $total 字节）")
            }
            return downloaded
        }
    }

    /** 从资产文件名推导版本标签：`qingyu-release-0.3.6.apk` → `v0.3.6`；推不出就用「新版本」。 */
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

    // ------------------------------------------------------------ 安装前校验（包名 + 签名证书 SHA-256）

    /**
     * 规范化签名证书 SHA-256 指纹：去掉冒号 / 连字符 / 空白并转大写。
     * 不是 64 位十六进制（SHA-256 的固定长度）一律返回空串，表示指纹无效 / 缺失，校验时按拒绝处理。
     */
    fun normalizeCertificateFingerprint(raw: String): String {
        val cleaned = raw.filterNot { it == ':' || it == '-' || it.isWhitespace() }.uppercase()
        if (cleaned.length != 64 || cleaned.any { it !in '0'..'9' && it !in 'A'..'F' }) return ""
        return cleaned
    }

    /** 证书原始字节的 SHA-256 指纹（64 位大写十六进制）；空字节返回空串。 */
    fun certificateSha256Hex(certificateBytes: ByteArray): String {
        if (certificateBytes.isEmpty()) return ""
        return MessageDigest.getInstance("SHA-256").digest(certificateBytes)
            .joinToString("") { byte -> "%02X".format(byte.toInt() and 0xFF) }
    }

    /**
     * 纯函数校验（可单测）：更新包的包名必须与当前应用一致，且签名证书 SHA-256 指纹集合
     * 必须与当前已安装版本完全一致（多签名者时集合须相等，多一个 / 少一个都拒绝）。
     * 任一侧指纹为空或无效直接拒绝，绝不因「读不到指纹」而放行。
     */
    fun verifyApkSignatureMatch(
        expectedPackageName: String,
        archivePackageName: String?,
        installedFingerprints: Collection<String>,
        archiveFingerprints: Collection<String>,
    ): ApkSignatureVerifyResult {
        val expected = expectedPackageName.trim()
        val archive = archivePackageName?.trim().orEmpty()
        if (expected.isEmpty() || archive.isEmpty() || archive != expected) {
            return ApkSignatureVerifyResult(
                ok = false,
                message = "更新包包名不匹配（期望 $expected，实际 ${archive.ifEmpty { "未知" }}），已拒绝安装",
            )
        }
        val installed = installedFingerprints.map { normalizeCertificateFingerprint(it) }.filter { it.isNotEmpty() }.toSet()
        val incoming = archiveFingerprints.map { normalizeCertificateFingerprint(it) }.filter { it.isNotEmpty() }.toSet()
        if (installed.isEmpty() || incoming.isEmpty()) {
            return ApkSignatureVerifyResult(
                ok = false,
                message = "无法读取${if (installed.isEmpty()) "当前版本" else "更新包"}的签名证书指纹，已拒绝安装",
            )
        }
        if (installed != incoming) {
            return ApkSignatureVerifyResult(
                ok = false,
                message = "更新包签名证书与当前版本不一致，已拒绝安装，请重新下载官方更新包",
            )
        }
        return ApkSignatureVerifyResult(ok = true, message = "包名与签名证书 SHA-256 校验通过")
    }

    /** 读取 PackageInfo 的签名证书 SHA-256 指纹集合：API 28+ 用 signingInfo，旧 API 回落 signatures。 */
    private fun signingCertificateFingerprints(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners?.toList().orEmpty()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.toList().orEmpty()
        }
        return signatures.map { certificateSha256Hex(it.toByteArray()) }.filter { it.isNotEmpty() }.toSet()
    }

    private fun signingInfoFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    /**
     * 安装前校验入口：解析更新包的包名与签名证书指纹，并与当前已安装版本比对。
     * 解析失败 / 包名不符 / 指纹为空或不一致都返回 ok=false，调用方必须拒绝安装。
     */
    fun verifyApkBeforeInstall(context: Context, apk: File): ApkSignatureVerifyResult {
        rememberContext(context)
        if (!apk.isFile || apk.length() <= 0L) {
            return ApkSignatureVerifyResult(ok = false, message = "安装包不存在，请重新下载")
        }
        val pm = context.packageManager
        val flags = signingInfoFlags()
        val archiveInfo = runCatching { pm.getPackageArchiveInfo(apk.absolutePath, flags) }.getOrNull()
            ?: return ApkSignatureVerifyResult(ok = false, message = "无法解析更新包，已拒绝安装，请重新下载")
        // 部分机型读归档签名需要 sourceDir 指向 APK 本身
        archiveInfo.applicationInfo?.apply {
            sourceDir = apk.absolutePath
            publicSourceDir = apk.absolutePath
        }
        val installedInfo = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
            ?: return ApkSignatureVerifyResult(ok = false, message = "无法读取当前版本的签名信息，已拒绝安装")
        val result = verifyApkSignatureMatch(
            expectedPackageName = context.packageName,
            archivePackageName = archiveInfo.packageName,
            installedFingerprints = signingCertificateFingerprints(installedInfo),
            archiveFingerprints = signingCertificateFingerprints(archiveInfo),
        )
        DiagLog.add("UPDATE", "安装前校验 ${apk.name}：${result.message}")
        return result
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
        val verify = verifyApkBeforeInstall(context, apk)
        if (!verify.ok) {
            return InstallOutcome(false, verify.message)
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
     * Root 静默安装（带 Context，推荐入口）：先校验包名与签名证书 SHA-256 指纹，
     * 不匹配直接拒绝，绝不执行 `pm install`；校验通过后走 [installViaRootVerified]。
     */
    suspend fun installViaRoot(context: Context, apk: File): InstallOutcome {
        if (!apk.exists() || apk.length() <= 0L) {
            return InstallOutcome(false, "安装包不存在，请重新下载")
        }
        val verify = verifyApkBeforeInstall(context, apk)
        if (!verify.ok) {
            return InstallOutcome(false, verify.message)
        }
        return installViaRootVerified(apk)
    }

    /**
     * Root 静默安装（旧入口，兼容现有调用方）：用此前下载 / 待安装恢复时缓存的
     * applicationContext 做同样的安装前校验；缓存为空（无法校验）时直接拒绝，不跳过校验。
     */
    suspend fun installViaRoot(apk: File): InstallOutcome {
        val context = cachedAppContext
            ?: return InstallOutcome(false, "无法校验更新包签名（缺少应用上下文），已拒绝 Root 安装，请重新下载后再试")
        return installViaRoot(context, apk)
    }

    /**
     * Root 静默安装本体：`su -c pm install -r "<apkPath>"`，60 秒超时，捕获退出码与输出。
     * 只允许在 [verifyApkBeforeInstall] 通过后调用。
     *
     * 注意：`pm install -r` 覆盖安装本应用时，系统通常会结束当前进程并用新版本重启，
     * 调用方应在执行前先写诊断日志（本函数入口也会记录一条）。
     */
    private suspend fun installViaRootVerified(apk: File): InstallOutcome = withContext(Dispatchers.IO) {
        if (!apk.exists() || apk.length() <= 0L) {
            return@withContext InstallOutcome(false, "安装包不存在，请重新下载")
        }
        val path = apk.absolutePath
        // 路径里不期望有换行；如果出现（极不可能），直接拒绝以免命令拼接出错。
        if (path.contains('\n') || path.contains('\r')) {
            return@withContext InstallOutcome(false, "安装包路径包含非法字符，无法静默安装")
        }
        // 单引号安全引用：路径中的 $、反引号、反斜杠、双引号等字符都不会被 su 启动的 shell 解释。
        val quotedPath = shQuote(path)
        DiagLog.add("UPDATE", "Root 静默安装：su -c pm install -r $quotedPath（覆盖安装后应用会重启）")
        runCatching {
            val process = ProcessBuilder("su", "-c", "pm install -r $quotedPath")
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

    /** POSIX shell 单引号引用：整体包单引号，内部单引号写成 '\'' 。与 MihomoEngine / RootDaemonInstaller 的同名函数一致。 */
    private fun shQuote(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"
}
