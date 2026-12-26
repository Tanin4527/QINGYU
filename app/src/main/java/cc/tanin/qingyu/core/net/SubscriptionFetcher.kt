package cc.tanin.qingyu.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 订阅拉取（OkHttp）。界面上的「全部更新」/ 深链 `qingyu://update` 会调用这里。
 *
 * - 读取 `Subscription-Userinfo` 响应头（upload / download / total / expire）更新订阅卡片的流量与到期；
 * - 解析节点的完整工作（Loon [Proxy] 行 / URI 列表 → [cc.tanin.qingyu.core.model.NodeItem]）在
 *   v0.1.0 先只统计条目并写入诊断日志；内核接入后与 mihomo `proxy-providers` 对齐。
 */
object SubscriptionFetcher {

    data class FetchedSub(
        val body: String,
        val lineCount: Int,
        val usedGb: Double? = null,
        val totalGb: Double? = null,
        val expire: String? = null,
    )

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetch(url: String): Result<FetchedSub> = withContext(Dispatchers.IO) {
        runCatching {
            require(url.startsWith("http://") || url.startsWith("https://")) { "订阅链接需以 http(s):// 开头" }
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "QingYu/0.2.3 (Android)")
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                val userinfo = resp.header("Subscription-Userinfo").orEmpty()
                val parsed = parseUserinfo(userinfo)
                FetchedSub(
                    body = body,
                    lineCount = body.split(Regex("\\r?\\n")).count { it.isNotBlank() && !it.trimStart().startsWith("#") },
                    usedGb = parsed.usedGb,
                    totalGb = parsed.totalGb,
                    expire = parsed.expire,
                )
            }
        }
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
                .header("User-Agent", "clash-verge/v1.7.7")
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
