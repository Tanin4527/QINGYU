package cc.tanin.qingyu.core.net

import cc.tanin.qingyu.core.parser.ParsedResource
import cc.tanin.qingyu.core.parser.ResourceKind
import cc.tanin.qingyu.core.parser.UniversalResourceParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 订阅拉取（OkHttp）+ 万能格式识别（v0.3.0）。
 *
 * - **主请求 UA**：`clash-verge/v1.7.7`（绝大多数机场 / 订阅面板据此返回完整 Clash YAML；也有机场直接返回
 *   Base64 URI 列表，由 [UniversalResourceParser] 统一识别：Clash YAML / Base64 URI / 纯文本 URI /
 *   SIP008 JSON / Loon·Surge `[Proxy]` 节点行 / Quantumult X 节点行）；
 * - **自动重试一次**：主请求返回的内容无法被识别时，换 `Loon/3.5.5` UA 再请求一次（部分面板按 UA 返回不同格式）；
 *   仍无法识别时保留最后一次响应体，由调用方在诊断日志中如实报告「未识别格式」；
 * - 读取 `Subscription-Userinfo` 响应头（upload / download / total / expire）更新订阅卡片的流量与到期；
 * - 真实节点解析与写入 `state.nodes` 在 `QingyuViewModel` 完成（`parsed.proxies` → NodeItem，`subId = sub.id`）。
 */
object SubscriptionFetcher {

    /** 订阅拉取 UA 链：Clash 兼容 UA 优先，失败回落 Loon UA。 */
    const val UA_CLASH = "clash-verge/v1.7.7"
    const val UA_LOON = "Loon/3.5.5"
    /** 轻羽自身 UA（同步 Defaults.APP_VERSION = 0.3.38）。 */
    const val UA_QINGYU = "QingYu/0.4.0-beta3 (Android)"

    data class FetchedSub(
        val body: String,
        val lineCount: Int,
        val usedGb: Double? = null,
        val totalGb: Double? = null,
        val expire: String? = null,
        /** 识别出的格式（[ResourceKind.label]）；UNKNOWN 表示两次 UA 都没识别出来 */
        val format: String = ResourceKind.UNKNOWN.label,
        val formatKind: ResourceKind = ResourceKind.UNKNOWN,
        /** 结构化解析结果（节点 / 规则等）；UNKNOWN 时为 null */
        val parsed: ParsedResource? = null,
        /** 最终成功的 UA */
        val userAgent: String = UA_CLASH,
        /** 是否发生过 UA 重试 */
        val retried: Boolean = false,
    )

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private data class RawResponse(
        val body: String,
        val usedGb: Double? = null,
        val totalGb: Double? = null,
        val expire: String? = null,
    )

    /**
     * 拉取订阅并自动识别格式（Clash YAML / Base64 URI 列表 / 纯文本 URI / SIP008 / Loon·Surge 节点行 / Quantumult X）。
     * 主 UA 为 clash-verge/v1.7.7；内容无法识别时自动换 Loon/3.5.5 重试一次。
     */
    suspend fun fetch(url: String, userAgent: String = ""): Result<FetchedSub> = withContext(Dispatchers.IO) {
        runCatching {
            require(url.startsWith("http://") || url.startsWith("https://")) { "订阅链接需以 http(s):// 开头" }
            val nameHint = fileNameHint(url)
            // UI-175：订阅编辑里填了自定义 UA 时优先用它；内容无法识别再依次回落默认 UA 链。
            val candidates = listOf(userAgent.trim(), UA_CLASH, UA_LOON).filter { it.isNotEmpty() }.distinct()
            var raw: RawResponse? = null
            var parsed: ParsedResource? = null
            var uaUsed = candidates.first()
            var retried = false
            for ((index, ua) in candidates.withIndex()) {
                val resp = if (index == 0) requestOnce(url, ua) else runCatching { requestOnce(url, ua) }.getOrNull() ?: continue
                val p = UniversalResourceParser.detect(resp.body, nameHint)
                if (raw == null || p.kind != ResourceKind.UNKNOWN) {
                    raw = resp; parsed = p; uaUsed = ua; retried = index > 0
                }
                if (p.kind != ResourceKind.UNKNOWN) break
            }
            val rawFinal = requireNotNull(raw)
            val parsedFinal = requireNotNull(parsed)
            FetchedSub(
                body = rawFinal.body,
                lineCount = rawFinal.body.split(Regex("\\r?\\n")).count { it.isNotBlank() && !it.trimStart().startsWith("#") },
                usedGb = rawFinal.usedGb,
                totalGb = rawFinal.totalGb,
                expire = rawFinal.expire,
                format = parsedFinal.kind.label,
                formatKind = parsedFinal.kind,
                parsed = if (parsedFinal.kind == ResourceKind.UNKNOWN) null else parsedFinal,
                userAgent = uaUsed,
                retried = retried,
            )
        }
    }

    private fun requestOnce(url: String, userAgent: String): RawResponse {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            val userinfo = resp.header("Subscription-Userinfo").orEmpty()
            val parsed = parseUserinfo(userinfo)
            return RawResponse(
                body = body,
                usedGb = parsed.usedGb,
                totalGb = parsed.totalGb,
                expire = parsed.expire,
            )
        }
    }

    private fun fileNameHint(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val last = noQuery.substringAfterLast('/')
        return if (last.contains('.')) last else ""
    }

    /**
     * v0.2.3 下载配置（Clash / Mihomo YAML 或 Loon .conf，导入时自动识别）。
     * 带 `User-Agent: clash-verge/v1.7.7`：机场 / 订阅面板据此返回完整 Clash YAML，而不是 Base64 节点列表。
     */
    suspend fun fetchClashYaml(url: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(url.startsWith("http://") || url.startsWith("https://")) { "链接需以 http(s):// 开头" }
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", UA_CLASH)
                .header("Accept", "*/*")
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) error("返回内容为空")
                body
            }
        }
    }

    data class Userinfo(val usedGb: Double? = null, val totalGb: Double? = null, val expire: String? = null)

    fun parseUserinfo(header: String): Userinfo {
        if (header.isBlank()) return Userinfo()
        val map = HashMap<String, Long>()
        header.split(';').forEach { part ->
            val kv = part.trim().split('=', limit = 2)
            if (kv.size == 2) kv[1].trim().toLongOrNull()?.let { map[kv[0].trim().lowercase()] = it }
        }
        val gb = 1024.0 * 1024.0 * 1024.0
        val upload = map["upload"]
        val download = map["download"]
        val used = if (upload != null || download != null) ((upload ?: 0L) + (download ?: 0L)) / gb else null
        val total = map["total"]?.let { it / gb }
        val expire = map["expire"]?.let { epoch ->
            if (epoch <= 0) null else SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(epoch * 1000))
        }
        return Userinfo(used, total, expire)
    }
}
