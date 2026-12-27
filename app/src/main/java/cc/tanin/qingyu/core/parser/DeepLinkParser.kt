package cc.tanin.qingyu.core.parser

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * 外部深链 / 文件导入请求的纯 Kotlin 解析结果。
 *
 * 解析器只负责把不可信的外部输入变成明确的请求类型，不执行任何动作：
 * - 所有会改变连接、模式、节点、订阅或配置的请求都必须先经用户确认；
 * - [summary] 只保留弹窗所需的脱敏信息，绝不包含导入 URL 的路径、查询串或凭据；
 * - 未知或参数非法的请求统一落到 [Unknown]，调用方只提示、不执行。
 */
sealed class DeepLinkRequest(
    open val requiresConfirm: Boolean,
    open val summary: String,
) {
    /** `qingyu://on`：开启代理。执行时必须幂等，已连接时不得反向断开。 */
    data object Connect : DeepLinkRequest(
        requiresConfirm = true,
        summary = "开启代理连接",
    )

    /** `qingyu://off`：关闭代理。 */
    data object Disconnect : DeepLinkRequest(
        requiresConfirm = true,
        summary = "关闭代理连接",
    )

    /** `qingyu://mode?v=rule|global|direct`：切换分流模式。 */
    data class SetMode(val mode: String) : DeepLinkRequest(
        requiresConfirm = true,
        summary = "切换分流模式为 ${modeLabel(mode)}",
    )

    /** `qingyu://import?url=...&name=...`：从 http/https 链接导入配置。 */
    data class ImportUrl(
        val url: String,
        val name: String = "",
        val host: String,
        val redactedUrl: String,
    ) : DeepLinkRequest(
        requiresConfirm = true,
        summary = buildString {
            append("从 ")
            append(redactedUrl)
            append(" 导入配置")
            if (name.isNotBlank()) append("（名称：${name.take(40)}）")
        },
    )

    /** `qingyu://node?id=...`：切换节点或策略组。 */
    data class SelectNode(val id: String) : DeepLinkRequest(
        requiresConfirm = true,
        summary = "切换到节点或策略组「${id.take(64)}」",
    )

    /** `qingyu://update`：刷新全部订阅。 */
    data object RefreshSubscriptions : DeepLinkRequest(
        requiresConfirm = true,
        summary = "更新全部订阅",
    )

    /** ACTION_VIEW 打开的本地配置文件。 */
    data class ImportFile(
        val uri: String,
        val fileName: String,
        val source: String = "",
    ) : DeepLinkRequest(
        requiresConfirm = true,
        summary = buildString {
            append("导入配置文件「")
            append(fileName.take(80))
            append("」")
            if (source.isNotBlank()) append("（来源：${source.take(80)}）")
        },
    )

    /** 未知深链或参数非法：只提示，不执行，也不弹执行确认框。 */
    data class Unknown(val reason: String) : DeepLinkRequest(
        requiresConfirm = false,
        summary = reason,
    )

    private companion object {
        fun modeLabel(mode: String): String = when (mode) {
            "rule" -> "规则分流（rule）"
            "global" -> "全局代理（global）"
            "direct" -> "全局直连（direct）"
            else -> mode
        }
    }
}

/**
 * `qingyu://` 深链与 ACTION_VIEW 文件导入的纯 Kotlin 解析器。
 *
 * 不依赖 Android `Uri`，因此可在 JVM 单元测试中直接覆盖全部协议分支。
 */
object DeepLinkParser {

    private val validModes = setOf("rule", "global", "direct")
    private val configExtensions = listOf(".yaml", ".yml", ".conf")
    private val configMimeTypes = setOf(
        "application/x-yaml",
        "application/yaml",
        "text/yaml",
        "text/x-yaml",
        "application/x-conf",
        "text/x-conf",
    )

    /**
     * 解析 `qingyu://on|off|mode|import|node|update`。
     *
     * 返回 `null` 表示输入根本不是 `qingyu://` 深链，调用方应忽略；
     * 是深链但 host 未知或参数非法时返回 [DeepLinkRequest.Unknown]。
     */
    fun parse(raw: String?): DeepLinkRequest? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null

        val uri = runCatching { URI(text) }.getOrNull() ?: return DeepLinkRequest.Unknown("深链格式无效，已忽略")
        if (!uri.scheme.equals("qingyu", ignoreCase = true)) return null

        val action = (uri.host ?: uri.path.orEmpty().trim('/').substringBefore('/'))
            .lowercase()
        val query = parseQuery(uri.rawQuery)

        return when (action) {
            "on" -> DeepLinkRequest.Connect
            "off" -> DeepLinkRequest.Disconnect
            "mode" -> {
                val mode = query["v"]?.trim()?.lowercase().orEmpty().ifBlank { "rule" }
                if (mode in validModes) {
                    DeepLinkRequest.SetMode(mode)
                } else {
                    DeepLinkRequest.Unknown("深链分流模式无效：${mode.take(32)}，已忽略")
                }
            }
            "import" -> parseImportUrl(query)
            "node" -> {
                val id = query["id"]?.trim().orEmpty()
                if (id.isBlank()) {
                    DeepLinkRequest.Unknown("深链缺少 id 参数，已忽略")
                } else {
                    DeepLinkRequest.SelectNode(id)
                }
            }
            "update" -> DeepLinkRequest.RefreshSubscriptions
            else -> DeepLinkRequest.Unknown("未识别的深链，已忽略")
        }
    }

    /**
     * 解析 ACTION_VIEW 的文件 URI。
     *
     * 只接受 `content://` / `file://`，且文件名是 `.yaml` / `.yml` / `.conf`，
     * 或 MIME 是明确的 YAML / conf 类型。泛化的纯文本 MIME
     * 不再作为配置文件兜底，避免任意文本文件被直接导入。
     *
     * 返回 `null` 表示不是可导入的配置文件，调用方应静默忽略；
     * [source] 可传来源包名等展示信息，只进入脱敏摘要，不参与判定。
     */
    fun parseActionView(
        rawUri: String?,
        mimeType: String? = null,
        source: String = "",
    ): DeepLinkRequest? {
        val text = rawUri?.trim().orEmpty()
        if (text.isEmpty()) return null

        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme == "qingyu") return parse(text)
        if (scheme != "content" && scheme != "file") return null

        val fileName = displayFileName(uri)
        val lowerName = fileName.lowercase()
        val mime = mimeType.orEmpty().substringBefore(';').trim().lowercase()
        val looksConfig = configExtensions.any { lowerName.endsWith(it) } || mime in configMimeTypes
        if (!looksConfig) return null

        return DeepLinkRequest.ImportFile(
            uri = text,
            fileName = fileName.ifBlank { "配置文件" },
            source = sanitizeDisplayText(source),
        )
    }

    /** 只保留 `scheme://host[:port]/…`，去掉 userInfo、路径、查询串与 fragment。 */
    fun redactUrl(raw: String): String {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return "链接已脱敏"
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host.orEmpty()
        if (scheme.isBlank() || host.isBlank()) return "链接已脱敏"
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        return "$scheme://$host$port/…"
    }

    private fun parseImportUrl(query: Map<String, String>): DeepLinkRequest {
        val url = query["url"]?.trim().orEmpty()
        if (url.isBlank()) return DeepLinkRequest.Unknown("深链缺少 url 参数，已忽略")

        val uri = runCatching { URI(url) }.getOrNull()
            ?: return DeepLinkRequest.Unknown("导入链接格式无效，已忽略")
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return DeepLinkRequest.Unknown("导入链接只允许 http/https，已拒绝")
        }
        val host = uri.host.orEmpty()
        if (host.isBlank()) return DeepLinkRequest.Unknown("导入链接缺少主机名，已忽略")

        return DeepLinkRequest.ImportUrl(
            url = url,
            name = sanitizeDisplayText(query["name"].orEmpty()),
            host = host,
            redactedUrl = redactUrl(url),
        )
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&')
            .filter { it.isNotBlank() }
            .associate { part ->
                val key = part.substringBefore('=')
                val value = part.substringAfter('=', "")
                decode(key) to decode(value)
            }
    }

    private fun decode(value: String): String =
        runCatching {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        }.getOrDefault(value)

    private fun displayFileName(uri: URI): String {
        val path = uri.path.orEmpty()
        val last = path.substringAfterLast('/').ifBlank {
            // content:// 的 path 有时只有文档 id；只展示最后一段，不展示完整 URI。
            uri.rawPath.orEmpty().substringAfterLast('/')
        }
        return sanitizeDisplayText(decode(last))
    }

    private fun sanitizeDisplayText(value: String): String =
        value.filterNot { it.isISOControl() }.trim().take(120)
}
