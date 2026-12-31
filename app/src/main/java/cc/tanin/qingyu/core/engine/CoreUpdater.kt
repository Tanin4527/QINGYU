package cc.tanin.qingyu.core.engine

import android.content.Context
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.net.RelayDns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.URLEncoder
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
 * - **下载与校验**：[downloadAndInstall] 先取得官方 SHA-256（[CoreRelease.sha256]，为空时查 GitHub
 *   Release `assets[].digest`；拿不到摘要 fail-closed 拒绝安装）→ 流式下载 `.gz` 并校验其 SHA-256 →
 *   `GZIPInputStream` 解压到临时文件 → 校验 ELF 魔数 `\x7FELF` + 体积下限 + PT_LOAD `p_align >= 16 KB` →
 *   全部通过后才 `chmod 755` 并原子重命名为 `filesDir/mihomo/core/mihomo` → 写入 [CoreMeta]
 *   （tag / 版本 / 通道 / 已安装二进制 SHA-256 / 体积 / 安装时间）。任何一步失败都删临时文件且不破坏旧内核。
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

/**
 * 可下载的内核发布信息。
 *
 * [sha256] 是官方发布的 `.gz` 资产摘要（可带 `sha256:` 前缀）；为空时安装前会查 GitHub Release
 * `assets[].digest`，仍拿不到则 fail-closed 拒绝安装，绝不无校验替换内核。
 */
data class CoreRelease(
    val channel: String = CoreMeta.CHANNEL_STABLE,
    val tag: String = "",
    val versionLabel: String = "",
    val assetName: String = "",
    val downloadUrl: String = "",
    val note: String = "",
    val sha256: String = "",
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
    const val RELEASE_API_PREFIX = "https://api.github.com/repos/$REPO/releases/tags/"
    const val ALPHA_TAG = "Prerelease-Alpha"
    /** Android 16 KB 页大小要求：PT_LOAD 段 p_align 至少 0x4000。 */
    const val MIN_ELF_LOAD_ALIGN = 0x4000L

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

    internal val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(RelayDns.SafeDns.INSTANCE)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    internal val noRedirectClient: OkHttpClient by lazy {
        client.newBuilder()
            .dns(RelayDns.SafeDns.INSTANCE)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun workDir(context: Context): File = File(context.filesDir, MihomoEngine.WORK_DIR)

    fun coreDir(context: Context): File = File(workDir(context), CORE_DIR)

    /**
     * 把文件权限收紧为 700：先清掉所有人的读 / 写 / 执行位，再只给属主加上。
     * （setXxx(flag, false) 作用于所有用户，setXxx(flag, true) 只作用于属主。）
     */
    internal fun restrictToOwner(file: File) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
        file.setExecutable(true, true)
    }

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

    /**
     * 热更内核是否可用于启动：存在 + 体积达标 + ELF 魔数正确 + PT_LOAD p_align >= 16 KB，
     * 且复算出的 SHA-256 与 meta.json 记录一致。无 meta / meta 无有效摘要 / 文件被篡改一律无效。
     */
    fun hasValidHotCore(context: Context): Boolean = runCatching {
        isValidHotCore(coreBinaryFile(context), readMeta(context))
    }.getOrDefault(false)

    /** [hasValidHotCore] 的文件级判定（便于单测）：meta 缺失或摘要不符都返回 false。 */
    fun isValidHotCore(file: File, meta: CoreMeta?): Boolean = runCatching {
        val expected = normalizeSha256(meta?.sha256.orEmpty()) ?: return@runCatching false
        file.exists() &&
            file.length() >= MIN_CORE_BYTES &&
            isElfHeader(readHeader(file)) &&
            elfLoadMaxAlign(file) >= MIN_ELF_LOAD_ALIGN &&
            sha256(file) == expected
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

    /** 规范化 SHA-256：去空白、去 `sha256:` 前缀、转小写；不是 64 位十六进制时返回 null。 */
    fun normalizeSha256(raw: String): String? {
        val value = raw.trim().lowercase().removePrefix("sha256:").trim()
        return value.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    /**
     * 决定安装必须使用的官方摘要：优先 [CoreRelease.sha256]，其次查到的 Release 资产 digest。
     * 两者都拿不到有效摘要时 fail-closed 抛错，调用方不得继续下载 / 替换内核。
     */
    fun requireOfficialSha256(release: CoreRelease, fetchedDigest: String = ""): String =
        normalizeSha256(release.sha256)
            ?: normalizeSha256(fetchedDigest)
            ?: error("拿不到官方 SHA-256 摘要（release.sha256 与 GitHub Release assets[].digest 均为空或无效），已拒绝安装并保留原内核")

    /** 从 GitHub Release API JSON 里取指定资产的 `assets[].digest`；找不到返回空串。 */
    fun parseReleaseAssetDigest(jsonText: String, assetName: String): String = runCatching {
        val assets = json.parseToJsonElement(jsonText).jsonObject["assets"]?.jsonArray
            ?: return@runCatching ""
        for (asset in assets) {
            val obj = runCatching { asset.jsonObject }.getOrNull() ?: continue
            if (obj["name"]?.jsonPrimitive?.contentOrNull == assetName) {
                return@runCatching obj["digest"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }
        }
        ""
    }.getOrDefault("")

    /** 校验文件 SHA-256 与官方摘要一致；不一致抛可读错误（调用方负责删临时文件、保留原内核）。 */
    fun verifySha256(file: File, expectedSha256: String, label: String = "内核包") {
        val expected = normalizeSha256(expectedSha256)
            ?: error("官方 SHA-256 摘要无效，已拒绝安装并保留原内核")
        val actual = sha256(file)
        if (actual != expected) {
            error("$label SHA-256 校验失败（期望 $expected，实际 $actual），已放弃安装并保留原内核")
        }
    }

    /**
     * 解析 ELF 程序头，返回所有 PT_LOAD 段 p_align 的最大值；不是 ELF / 截断 / 无 PT_LOAD 时返回 0。
     * 支持 ELF32 / ELF64 与小端 / 大端，arm64 内核为 ELF64 小端。
     */
    fun elfLoadMaxAlign(bytes: ByteArray): Long {
        if (!isElfHeader(bytes) || bytes.size < 16) return 0L
        val is64 = when (bytes[4].toInt()) {
            2 -> true
            1 -> false
            else -> return 0L
        }
        val littleEndian = when (bytes[5].toInt()) {
            1 -> true
            2 -> false
            else -> return 0L
        }
        fun readUnsigned(offset: Int, size: Int): Long? {
            if (offset < 0 || size <= 0 || offset + size > bytes.size) return null
            var value = 0L
            if (littleEndian) {
                for (i in size - 1 downTo 0) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
            } else {
                for (i in 0 until size) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
            }
            return value
        }
        val phOff = readUnsigned(if (is64) 32 else 28, if (is64) 8 else 4) ?: return 0L
        val phEntSize = readUnsigned(if (is64) 54 else 42, 2) ?: return 0L
        val phNum = readUnsigned(if (is64) 56 else 44, 2) ?: return 0L
        val minEntSize = if (is64) 56L else 32L
        if (phOff <= 0 || phEntSize < minEntSize || phNum <= 0 || phNum > 4096) return 0L
        var maxAlign = 0L
        for (index in 0 until phNum) {
            val entry = phOff + index * phEntSize
            if (entry > Int.MAX_VALUE) return 0L
            val base = entry.toInt()
            val type = readUnsigned(base, 4) ?: return 0L
            if (type != 1L) continue // PT_LOAD
            val align = readUnsigned(base + if (is64) 48 else 28, if (is64) 8 else 4) ?: return 0L
            if (align > maxAlign) maxAlign = align
        }
        return maxAlign
    }

    /** 文件版 [elfLoadMaxAlign]：只读 ELF 头与程序头表，不把整个内核读进内存。 */
    fun elfLoadMaxAlign(file: File): Long = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val headerSize = minOf(raf.length(), 64L).toInt()
            if (headerSize < 16) return@use 0L
            val header = ByteArray(headerSize)
            raf.readFully(header)
            if (!isElfHeader(header)) return@use 0L
            val is64 = header[4].toInt() == 2
            val littleEndian = header[5].toInt() == 1
            fun headerUnsigned(offset: Int, size: Int): Long? {
                if (offset + size > header.size) return null
                var value = 0L
                if (littleEndian) {
                    for (i in size - 1 downTo 0) value = (value shl 8) or (header[offset + i].toLong() and 0xFF)
                } else {
                    for (i in 0 until size) value = (value shl 8) or (header[offset + i].toLong() and 0xFF)
                }
                return value
            }
            val phOff = headerUnsigned(if (is64) 32 else 28, if (is64) 8 else 4) ?: return@use 0L
            val phEntSize = headerUnsigned(if (is64) 54 else 42, 2) ?: return@use 0L
            val phNum = headerUnsigned(if (is64) 56 else 44, 2) ?: return@use 0L
            if (phOff <= 0 || phEntSize <= 0 || phNum <= 0 || phNum > 4096) return@use 0L
            val tableBytes = phEntSize * phNum
            if (tableBytes <= 0 || tableBytes > 1024L * 1024L || phOff + tableBytes > raf.length()) return@use 0L
            val combined = ByteArray((phOff + tableBytes).toInt())
            raf.seek(0)
            raf.readFully(combined)
            elfLoadMaxAlign(combined)
        }
    }.getOrDefault(0L)

    /** 强制 16 KB 页对齐：PT_LOAD p_align 小于 0x4000 时抛可读错误，绝不进入 chmod / 替换。 */
    fun verifyElf16kAlign(file: File) {
        val align = elfLoadMaxAlign(file)
        if (align < MIN_ELF_LOAD_ALIGN) {
            error(
                "内核 ELF PT_LOAD p_align 为 $align，未达到 16 KB（$MIN_ELF_LOAD_ALIGN）对齐要求，" +
                    "已放弃安装并保留原内核",
            )
        }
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
                    // 尽力而为填充官方摘要；查不到时留空，安装前会再查并 fail-closed。
                    sha256 = normalizeSha256(
                        runCatching { resolveAssetDigest(tag, asset) }.getOrDefault(""),
                    ).orEmpty(),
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

    /**
     * 查 GitHub Release API 的 `assets[].digest`（官方 `.gz` 资产摘要）。
     * 这是唯一需要 api.github.com 的一步；失败返回空串，由安装流程 fail-closed 决定是否拒绝。
     */
    private fun resolveAssetDigest(tag: String, assetName: String): String {
        if (tag.isBlank() || assetName.isBlank()) return ""
        val encodedTag = URLEncoder.encode(tag, Charsets.UTF_8.name()).replace("+", "%20")
        val request = Request.Builder()
            .url("$RELEASE_API_PREFIX$encodedTag")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "QingYu/${Defaults.APP_VERSION} (Android)")
            .build()
        return client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) "" else parseReleaseAssetDigest(resp.body?.string().orEmpty(), assetName)
        }
    }

    // ------------------------------------------------------------ 下载 / 校验 / 安装

    /**
     * 下载并安装热更内核：官方 SHA-256（无摘要 fail-closed）→ 下载 `.gz` 并校验摘要 → gzip 解压 →
     * ELF / 体积 / 16 KB p_align 校验 → 全部通过后才 chmod 755 → 原子替换 → 写 meta。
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
            // 0) 先拿到官方摘要再下载：release.sha256 为空时查 assets[].digest，仍无摘要 fail-closed。
            val expectedSha256 = requireOfficialSha256(
                release,
                fetchedDigest = if (normalizeSha256(release.sha256) == null) {
                    runCatching { resolveAssetDigest(release.tag, release.assetName) }.getOrDefault("")
                } else {
                    ""
                },
            )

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

            // 1.5) 官方摘要校验的是 .gz 资产本身：解压前先验，摘要不符绝不解压 / 替换。
            verifySha256(gzFile, expectedSha256, label = "下载的内核包")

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
            // 16 KB 页对齐强制校验：必须在 chmod / 替换之前完成，失败由 finally 删临时文件。
            verifyElf16kAlign(tmpFile)
            // meta 记录已安装二进制的摘要，替换前先算好，hasValidHotCore 会用它复算防篡改。
            val binarySha256 = sha256(tmpFile)

            // 4) chmod 700（仅属主可读写执行）+ 原子替换。
            //    文件位于应用私有目录 filesDir/mihomo/core，属主就是本应用 uid：
            //    应用自身读取 / 校验摘要、免 Root 回落启动都以属主身份访问；
            //    Root 模式经 su 以 root 身份执行，root 只要文件带任意执行位即可执行，700 满足。
            //    不再给其它用户读 / 执行权限，避免其它应用读取或替换热更内核。
            restrictToOwner(tmpFile)
            val target = coreBinaryFile(context)
            if (target.exists() && !target.delete()) error("无法替换旧的热更内核：${target.absolutePath}")
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
            restrictToOwner(target)

            // 5) 元数据（sha256 为已安装二进制摘要，供 hasValidHotCore 复算）
            val meta = CoreMeta(
                tag = release.tag,
                versionLabel = release.versionLabel.ifBlank { release.tag },
                channel = release.channel,
                assetName = release.assetName,
                sha256 = binarySha256,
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
