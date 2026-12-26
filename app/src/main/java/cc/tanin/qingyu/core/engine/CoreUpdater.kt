package cc.tanin.qingyu.core.engine

import android.content.Context
import cc.tanin.qingyu.core.model.Defaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * 独立「内核管理」热更新（v0.3.0）。
 *
 * - **版本发现**：不调用 `api.github.com`（匿名配额容易 403），而是 GET
 *   `https://github.com/MetaCubeX/mihomo/releases/latest` 并关闭自动跳转，从 `302 Location` 取出 Stable tag；
 *   Alpha 通道固定为 `Prerelease-Alpha`。资产名从 `releases/expanded_assets/<tag>` 页面解析
 *   `mihomo-android-arm64-v8-*.gz`（Stable 回落为 `mihomo-android-arm64-v8-<tag>.gz`）。
 * - **下载与校验**：[downloadAndInstall] 流式下载 `.gz` → `GZIPInputStream` 解压到临时文件 →
 *   校验 ELF 魔数 `\x7FELF` + 体积下限 → `chmod 755` → 原子重命名为 `filesDir/mihomo/core/mihomo` →
 *   写入 [CoreMeta]（tag / 版本 / 通道 / SHA-256 / 体积 / 安装时间）。任何一步失败都不会破坏旧内核。
 * - **热更内核的生效边界（如实说明）**：`filesDir` 属于应用私有可写目录，Android 10+ 对面向 API 29+
 *   的应用禁止从这里 `execve`；**Root 模式下经 su 启动不受此限制**（MihomoEngine 通过 `su -c sh run.sh`
 *   执行）。免 Root 模式下若进程无法启动，[MihomoEngine] 会自动回落到 APK 内置 `libmihomo.so`。
 * - [restoreBundled] 删除热更内核与元数据，恢复使用 APK 内置内核。
 */
@Serializable
data class CoreMeta(
    val tag: String = "",
    val versionLabel: String = "",
    val channel: String = CHANNEL_STABLE,
    val assetName: String = "",
    val sha256: String = "",
    val sizeBytes: Long = 0L,
    val installedAt: Long = 0L,
) {
    companion object {
        const val CHANNEL_STABLE = "stable"
        const val CHANNEL_ALPHA = "alpha"
    }
}

/** 可下载的内核发布信息。 */
data class CoreRelease(
    val channel: String = CoreMeta.CHANNEL_STABLE,
    val tag: String = "",
    val versionLabel: String = "",
    val assetName: String = "",
    val downloadUrl: String = "",
    val note: String = "",
)

/** 安装结果（SHA-256 / 体积 / 安装时间）。 */
data class CoreInstallOutcome(
    val meta: CoreMeta,
)

object CoreUpdater {

    const val CHANNEL_STABLE = CoreMeta.CHANNEL_STABLE
    const val CHANNEL_ALPHA = CoreMeta.CHANNEL_ALPHA

    const val REPO = "MetaCubeX/mihomo"
    const val RELEASES_LATEST_URL = "https://github.com/$REPO/releases/latest"
    const val RELEASES_TAG_PREFIX = "https://github.com/$REPO/releases/tag/"
    const val RELEASES_DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"
    const val EXPANDED_ASSETS_PREFIX = "https://github.com/$REPO/releases/expanded_assets/"
    const val ALPHA_TAG = "Prerelease-Alpha"

    const val CORE_DIR = "core"
    const val CORE_FILE = "mihomo"
    const val META_FILE = "meta.json"
    const val ASSET_PREFIX = "mihomo-android-arm64-v8-"
    const val ASSET_SUFFIX = ".gz"
    /** 合法内核体积下限（真实二进制约 15–30 MB，1 MB 以下基本可判定为错误页 / 截断）。 */
    const val MIN_CORE_BYTES = 1024L * 1024L
    /** 下载上限（防止异常响应写满应用目录）。 */
    const val MAX_CORE_BYTES = 128L * 1024L * 1024L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val noRedirectClient: OkHttpClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun workDir(context: Context): File = File(context.filesDir, MihomoEngine.WORK_DIR)

    fun coreDir(context: Context): File = File(workDir(context), CORE_DIR)

    /** 热更内核二进制路径：`filesDir/mihomo/core/mihomo`。 */
    fun coreBinaryFile(context: Context): File = File(coreDir(context), CORE_FILE)

    fun metaFile(context: Context): File = File(coreDir(context), META_FILE)

    fun readMeta(context: Context): CoreMeta? = runCatching {
        val f = metaFile(context)
        if (!f.exists()) null else json.decodeFromString<CoreMeta>(f.readText(Charsets.UTF_8))
    }.getOrNull()

    /** ELF 魔数校验（`0x7F 'E' 'L' 'F'`）。 */
    fun isElfHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x7F.toByte() &&
            bytes[1] == 'E'.code.toByte() &&
            bytes[2] == 'L'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()

    fun readHeader(file: File): ByteArray = runCatching {
        FileInputStream(file).use { ins ->
            val buf = ByteArray(4)
            val n = ins.read(buf)
            if (n <= 0) ByteArray(0) else buf.copyOf(n)
        }
    }.getOrDefault(ByteArray(0))

    /** 热更内核是否可用于启动（存在 + ELF 魔数正确 + 体积达标）。 */
    fun hasValidHotCore(context: Context): Boolean = runCatching {
        val f = coreBinaryFile(context)
        f.exists() && f.length() >= MIN_CORE_BYTES && isElfHeader(readHeader(f))
    }.getOrDefault(false)

    /** 计算文件 SHA-256（十六进制小写）。 */
    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------------------ 版本发现

    /**
     * 查询指定通道的最新内核。channel = [CHANNEL_STABLE]（默认）或 [CHANNEL_ALPHA]。
     * 全程走 github.com 网页（302 / expanded_assets），不调用 api.github.com。
     */
    suspend fun fetchLatest(channel: String = CHANNEL_STABLE): Result<CoreRelease> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ch = if (channel == CHANNEL_ALPHA) CHANNEL_ALPHA else CHANNEL_STABLE
                val tag = if (ch == CHANNEL_ALPHA) ALPHA_TAG else resolveLatestStableTag()
                val asset = resolveAssetName(tag, ch)
                val label = if (ch == CHANNEL_ALPHA) {
                    asset.removePrefix(ASSET_PREFIX).removeSuffix(ASSET_SUFFIX)
                } else {
                    tag
                }
                val note = if (ch == CHANNEL_ALPHA) {
                    "Alpha 通道（Prerelease-Alpha）包含最新提交，可能不稳定"
                } else {
                    "Stable 正式版"
                }
                CoreRelease(
                    channel = ch,
                    tag = tag,
                    versionLabel = label,
                    assetName = asset,
                    downloadUrl = "$RELEASES_DOWNLOAD_PREFIX$tag/$asset",
                    note = note,
                )
            }.recoverCatching { e ->
                throw IllegalStateException(friendlyError(e))
            }
        }

    private fun friendlyError(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("HTTP 403") || msg.contains("HTTP 429") -> "GitHub 访问受限（${msg.substringAfter("HTTP ").take(3)}），请稍后再试"
            msg.isNotBlank() -> msg
            else -> "检查内核更新失败：${e.javaClass.simpleName}"
        }
    }

    /** GET releases/latest（不跟随跳转）→ 从 Location 取 Stable tag（如 v1.19.36）。 */
    private fun resolveLatestStableTag(): String {
        val request = Request.Builder()
            .url(RELEASES_LATEST_URL)
            .header("Accept", "text/html")
            .header("User-Agent", "QingYu/${Defaults.APP_VERSION} (Android)")
            .build()
        return noRedirectClient.newCall(request).execute().use { resp ->
            val location = resp.header("Location").orEmpty()
            val fromLocation = extractTag(location)
            when {
                fromLocation != null -> fromLocation
                resp.code == 404 -> error("MetaCubeX/mihomo 还没有已发布的 Release")
                resp.code == 403 || resp.code == 429 -> error("GitHub 访问受限（HTTP ${resp.code}），请稍后再试")
                !resp.isSuccessful -> error("检查内核更新失败：HTTP ${resp.code}")
                else -> error("检查内核更新失败：未从 releases/latest 取到版本号")
            }
        }
    }

    fun extractTag(url: String): String? {
        val marker = "/releases/tag/"
        val idx = url.indexOf(marker)
        if (idx < 0) return null
        val raw = url.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trim('/')
        return raw.ifBlank { null }
    }

    /** 从 expanded_assets 页面解析 android-arm64-v8 资产名；Stable 回落 `mihomo-android-arm64-v8-<tag>.gz`。 */
    private fun resolveAssetName(tag: String, channel: String): String {
        val fallback = "$ASSET_PREFIX$tag$ASSET_SUFFIX"
        val html = runCatching {
            val request = Request.Builder()
                .url("$EXPANDED_ASSETS_PREFIX$tag")
                .header("Accept", "text/html")
                .header("User-Agent", "QingYu/${Defaults.APP_VERSION} (Android)")
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string().orEmpty()
            }
        }.getOrDefault("")
        val found = Regex("${Regex.escape(ASSET_PREFIX)}[A-Za-z0-9._-]+?${Regex.escape(ASSET_SUFFIX)}")
            .find(html)
            ?.value
        if (found != null) return found
        if (channel == CHANNEL_STABLE) return fallback
        error("未在 $tag 的资产列表中找到 android-arm64-v8 内核包（expanded_assets 无匹配）")
    }

    // ------------------------------------------------------------ 下载 / 校验 / 安装

    /**
     * 下载并安装热更内核：gzip 解压 → ELF 校验 → chmod 755 → 原子替换 → 写 meta。
     * [onProgress] 回调（已下载字节, 总字节；总字节为 0 表示服务端未给 Content-Length）。
     */
    suspend fun downloadAndInstall(
        context: Context,
        release: CoreRelease,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Result<CoreInstallOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            installGzStream(context, release, onProgress)
        }
    }

    private fun installGzStream(
        context: Context,
        release: CoreRelease,
        onProgress: (Long, Long) -> Unit,
    ): CoreInstallOutcome {
        if (release.downloadUrl.isBlank() || release.tag.isBlank()) error("内核发布信息不完整")
        val dir = coreDir(context)
        if (!dir.exists() && !dir.mkdirs()) error("无法创建内核目录：${dir.absolutePath}")
        val gzFile = File(dir, "core.gz.part")
        val tmpFile = File(dir, "$CORE_FILE.tmp")

        try {
            // 1) 下载 .gz 到临时文件（流式，带进度）
            val request = Request.Builder()
                .url(release.downloadUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "QingYu/${Defaults.APP_VERSION} (Android)")
                .build()
            var downloaded = 0L
            var total = 0L
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) error("下载内核失败：HTTP ${resp.code}")
                val body = resp.body ?: error("下载内核失败：响应为空")
                total = body.contentLength()
                if (total > MAX_CORE_BYTES) error("内核包过大（${total / 1024 / 1024} MB），已拒绝下载")
                body.byteStream().use { ins ->
                    FileOutputStream(gzFile).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            downloaded += n
                            if (downloaded > MAX_CORE_BYTES) error("内核包超过 ${MAX_CORE_BYTES / 1024 / 1024} MB 上限")
                            out.write(buf, 0, n)
                            runCatching { onProgress(downloaded, total) }
                        }
                    }
                }
            }
            if (downloaded < 1024L) error("下载的内核包过小（$downloaded 字节），可能不是有效资产")

            // 2) gzip 解压到临时文件（限制解压后体积）
            var outBytes = 0L
            GZIPInputStream(FileInputStream(gzFile), 64 * 1024).use { gz ->
                FileOutputStream(tmpFile).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = gz.read(buf)
                        if (n < 0) break
                        outBytes += n
                        if (outBytes > MAX_CORE_BYTES) error("解压后的内核超过 ${MAX_CORE_BYTES / 1024 / 1024} MB 上限")
                        out.write(buf, 0, n)
                    }
                }
            }

            // 3) 校验 ELF 魔数与体积（不通过绝不替换现有内核）
            val header = readHeader(tmpFile)
            if (!isElfHeader(header)) {
                val hex = header.joinToString(" ") { "%02X".format(it) }
                error("解压后的文件不是 ELF 可执行文件（魔数：$hex），已放弃安装并保留原内核")
            }
            if (outBytes < MIN_CORE_BYTES) {
                error("解压后的内核过小（$outBytes 字节），已放弃安装并保留原内核")
            }

            // 4) chmod 755 + 原子替换
            tmpFile.setReadable(true, false)
            tmpFile.setExecutable(true, false)
            val target = coreBinaryFile(context)
            if (target.exists() && !target.delete()) error("无法替换旧的热更内核：${target.absolutePath}")
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
            target.setExecutable(true, false)

            // 5) SHA-256 + 元数据
            val sha = sha256(target)
            val meta = CoreMeta(
                tag = release.tag,
                versionLabel = release.versionLabel.ifBlank { release.tag },
                channel = release.channel,
                assetName = release.assetName,
                sha256 = sha,
                sizeBytes = target.length(),
                installedAt = System.currentTimeMillis(),
            )
            val metaTmp = File(dir, "$META_FILE.tmp")
            metaTmp.writeText(json.encodeToString(meta), Charsets.UTF_8)
            val metaTarget = metaFile(context)
            if (metaTarget.exists()) metaTarget.delete()
            if (!metaTmp.renameTo(metaTarget)) {
                metaTmp.copyTo(metaTarget, overwrite = true)
                metaTmp.delete()
            }
            return CoreInstallOutcome(meta)
        } finally {
            runCatching { if (gzFile.exists()) gzFile.delete() }
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
        }
    }

    /** 恢复内置内核：删除热更二进制 / 元数据 / 残余临时文件。 */
    fun restoreBundled(context: Context): Boolean {
        val dir = coreDir(context)
        val targets = listOf(
            coreBinaryFile(context), metaFile(context),
            File(dir, "core.gz.part"), File(dir, "$CORE_FILE.tmp"), File(dir, "$META_FILE.tmp"),
        )
        var ok = true
        targets.forEach { f ->
            runCatching { if (f.exists() && !f.delete()) ok = false }
        }
        return ok
    }

    /** 体积格式化（UI 用）。 */
    fun sizeLabel(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
