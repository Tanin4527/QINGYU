package cc.tanin.qingyu.core.rewrite

import java.net.URI
import java.util.Base64
import java.util.Locale

/**
 * 轻羽 · 明文 HTTP 重写引擎（RW-154）
 *
 * 位于 mihomo 之前的本地 HTTP 处理层（RES-152 推荐架构的请求侧）：
 * 明文 HTTP 请求头（绝对 URI 形式）直接处理；`https://` 只处理
 * 白名单解密主机（[MitmDecryptedHosts]）——即 MITM 层已解密并把
 * 请求交给本引擎的那些主机，非白名单 HTTPS 一律原样透传。
 * MITM-156 起另支持 USER-AGENT / URL-REGEX 分流规则
 * （[HttpLayerRule]）与 reject 家族策略的本地伪造应答。
 *
 * 支持的动作（规则来源见 [RewriteRuleParser]，Surge / Loon / QX 三家）：
 * - URL 302 / 307 重定向（模板支持 `$1`..`$9` / `${1}` 捕获组引用）；
 * - reject 家族本地应答：404 空体、200 空页、200 + 1×1 透明 GIF、
 *   200 + `{}`、200 + `[]`，不出网；
 * - 透明改写（Surge `header` 类型）：改请求 URL 并同步 Host 头，
 *   客户端无感，只取第一条命中（Surge 语义）；
 * - 请求头增 / 删 / 改（键值式），以及 QX 的正则式请求头改写。
 *
 * 执行顺序按规则列表：reject / 重定向命中即短路返回本地应答；
 * 透明改写只生效一次；请求头类可叠加，后续规则匹配改写后的 URL。
 *
 * **默认关闭**：[RewriteEngine.enabled] 缺省为 `false`，关闭时
 * [RewriteEngine.process] 直接返回入参本身（同一实例），流量路径与
 * 现状完全一致——不跑任何正则、不拷贝请求。设置页开关与数据面接线
 * 不在本单 filesTouched 内，由后续接线单把开关状态注入 [enabled]。
 *
 * 纯 Kotlin、零 android.* 依赖；所有正则在解析期预编译，运行期
 * 不抛异常：模板里的非法捕获组引用按空串处理，请求头名 / 值在
 * 写入前做 CRLF 注入防护。样例一律使用 example.com 占位。
 */

/** 单个 HTTP 头（保留顺序与重复项，如多个 Cookie）。 */
data class HttpHeader(val name: String, val value: String)

/**
 * 明文 HTTP 请求头（请求行 + 头部，不含请求体）。
 * [url] 为绝对 URI 形式（如 `http://example.com/path`）。
 */
data class HttpRequestHead(
    val method: String = "GET",
    val url: String,
    val headers: List<HttpHeader> = emptyList(),
) {
    /** 大小写不敏感地取第一个同名头的值，无则 null。 */
    fun header(name: String): String? =
        headers.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value
}

/** 规则来源格式。 */
enum class RewriteSource(val id: String) {
    SURGE("surge"),
    LOON("loon"),
    QUANTUMULT_X("quantumult-x"),
    MANUAL("manual"),
}

/** reject 家族的本地应答形态。 */
enum class RejectKind(val status: Int, val contentType: String) {
    /** `reject`：404 空体。 */
    NOT_FOUND(404, "text/plain; charset=utf-8"),

    /** `reject-200`：200 空页。 */
    OK_EMPTY(200, "text/html; charset=utf-8"),

    /** `reject-tinygif` / `reject-img`：200 + 1×1 透明 GIF。 */
    TINY_GIF(200, "image/gif"),

    /** `reject-dict`：200 + `{}`。 */
    DICT(200, "application/json"),

    /** `reject-array`：200 + `[]`。 */
    ARRAY(200, "application/json"),

    /** `reject-video` / REJECT-VIDEO：200 + 空视频体。 */
    VIDEO(200, "video/mp4"),
    ;

    companion object {
        /**
         * 策略名 / 动作名 -> 本地伪造应答形态（MITM-156）：
         * `REJECT`、`REJECT-200` / `reject-200`、`REJECT-TINYGIF` /
         * `reject-tinygif`、`REJECT-IMG` / `reject-img`、
         * `REJECT-DICT`、`REJECT-ARRAY`、`REJECT-VIDEO`，及各自的
         * `-NO-DROP` 变体（本地应答无 drop 升级，语义相同）。
         * `REJECT-DROP` 是丢弃而非应答、未知策略一律返回 null，
         * 调用方按普通策略决策 / 边界提示处理，不伪造应答。
         */
        fun fromPolicy(policy: String): RejectKind? =
            when (policy.trim().uppercase().removeSuffix("-NO-DROP")) {
                "REJECT" -> NOT_FOUND
                "REJECT-200" -> OK_EMPTY
                "REJECT-TINYGIF", "REJECT-IMG" -> TINY_GIF
                "REJECT-DICT" -> DICT
                "REJECT-ARRAY" -> ARRAY
                "REJECT-VIDEO" -> VIDEO
                else -> null
            }
    }
}

/** 请求头键值式操作。 */
enum class HeaderOp {
    /** 替换全部同名头为一个（不存在则追加）。 */
    SET,

    /** 追加一个同名头（保留既有）。 */
    ADD,

    /** 删除全部同名头。 */
    DELETE,
}

/** 一条重写规则的动作。 */
sealed interface RewriteAction {

    /** 302 / 307 重定向，[template] 支持捕获组引用。 */
    data class Redirect(val status: Int, val template: String) : RewriteAction

    /** reject 家族本地应答。 */
    data class Reject(val kind: RejectKind) : RewriteAction

    /** 透明改写请求 URL（Surge `header` 类型），[template] 支持捕获组引用。 */
    data class TransparentRewrite(val template: String) : RewriteAction

    /** 请求头增删改；[valueTemplate] 支持捕获组引用，DELETE 时忽略。 */
    data class RequestHeader(
        val op: HeaderOp,
        val name: String,
        val valueTemplate: String = "",
    ) : RewriteAction

    /**
     * QX 正则式请求头改写：[pattern] 匹配序列化后的头部块
     * （`\r\nName: value\r\n...`），[template] 为替换模板，
     * 支持捕获组引用。只替换第一处命中。
     */
    data class RequestHeaderRegex(
        val pattern: Regex,
        val template: String,
    ) : RewriteAction
}

/** 一条已编译的重写规则（正则预编译，[rawLine] 保留来源原文便于 UI 展示）。 */
data class CompiledRewriteRule(
    val source: RewriteSource,
    val rawLine: String,
    val urlPattern: Regex,
    val action: RewriteAction,
    val enabled: Boolean = true,
)

/** HTTP 处理层分流规则类型（mihomo 内核不支持，MITM-156）。 */
enum class HttpLayerRuleType(val id: String) {
    /** 按请求头 User-Agent 通配符匹配（`*` / `?`，大小写不敏感、全串匹配）。 */
    USER_AGENT("USER-AGENT"),

    /** 按完整 URL 正则匹配（contains，大小写不敏感，与 RouteTester 一致）。 */
    URL_REGEX("URL-REGEX"),
    ;

    companion object {
        fun fromId(id: String): HttpLayerRuleType? =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
    }
}

/**
 * 一条 USER-AGENT / URL-REGEX 分流规则。[policy] 为命中策略：
 * reject 家族（见 [RejectKind.fromPolicy]）直接本地伪造应答，
 * 其余（DIRECT / 策略组名 / REJECT-DROP 等）以
 * [RewriteOutcome.PolicyDecision] 交回调用方选路。
 * 正则在构造时预编译；URL-REGEX 正则非法时 [isValid] 为 false、
 * 永不命中（不抛异常），转换侧据此仍提示边界。
 */
data class HttpLayerRule(
    val type: HttpLayerRuleType,
    val pattern: String,
    val policy: String,
    val enabled: Boolean = true,
) {
    private val compiled: Regex? = when (type) {
        HttpLayerRuleType.USER_AGENT -> wildcardToRegex(pattern)
        HttpLayerRuleType.URL_REGEX ->
            runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
    }

    val isValid: Boolean get() = pattern.isNotBlank() && compiled != null

    fun matches(request: HttpRequestHead): Boolean {
        if (!enabled || !isValid) return false
        val regex = compiled ?: return false
        return when (type) {
            HttpLayerRuleType.USER_AGENT -> {
                val ua = request.header("User-Agent")?.takeIf { it.isNotEmpty() }
                    ?: return false
                regex.matches(ua)
            }
            HttpLayerRuleType.URL_REGEX -> regex.containsMatchIn(request.url)
        }
    }

    companion object {
        /**
         * 从 `USER-AGENT,*Twitter*,Proxy` / `URL-REGEX,^https://ads\.example\.com,REJECT`
         * 形态解析：首段为类型、末段为策略、中间段拼回 payload
         * （URL-REGEX 正则本身可含逗号）。类型未知 / 缺段返回 null。
         */
        fun fromRuleLine(line: String): HttpLayerRule? {
            val parts = line.split(',')
            if (parts.size < 3) return null
            val type = HttpLayerRuleType.fromId(parts.first()) ?: return null
            val policy = parts.last().trim()
            val pattern = parts.subList(1, parts.size - 1).joinToString(",").trim()
            if (pattern.isEmpty() || policy.isEmpty()) return null
            return HttpLayerRule(type, pattern, policy)
        }

        private fun wildcardToRegex(pattern: String): Regex {
            val sb = StringBuilder()
            for (ch in pattern) {
                when (ch) {
                    '*' -> sb.append(".*")
                    '?' -> sb.append('.')
                    else -> sb.append(Regex.escape(ch.toString()))
                }
            }
            return Regex("^$sb$", RegexOption.IGNORE_CASE)
        }
    }
}

/**
 * HTTPS 白名单解密主机（MITM hostname 形态，MITM-156）：
 * 精确主机 `api.example.com`、子域通配 `*.example.com`
 * （只匹配子域，不含裸域本身）、`*` 全部；`-` 前缀为排除项，
 * 排除优先于包含。大小写不敏感，忽略端口与尾随点。
 * 只有命中白名单的 HTTPS 请求才进 HTTP 处理层——前提是 MITM
 * 层已完成解密；非白名单 HTTPS 看不到 UA / 完整 URL，不处理。
 */
data class MitmDecryptedHosts(val patterns: List<String> = emptyList()) {

    fun matches(host: String?): Boolean {
        val normalized = normalize(host) ?: return false
        var included = false
        for (raw in patterns) {
            val pattern = raw.trim().lowercase()
            if (pattern.isEmpty()) continue
            if (pattern.startsWith("-")) {
                if (matchesPattern(pattern.drop(1), normalized)) return false
            } else if (matchesPattern(pattern, normalized)) {
                included = true
            }
        }
        return included
    }

    private fun matchesPattern(pattern: String, host: String): Boolean = when {
        pattern == "*" -> true
        pattern.startsWith("*.") -> {
            val suffix = pattern.drop(1) // ".example.com"
            host.length > suffix.length && host.endsWith(suffix)
        }
        else -> host == pattern.removeSuffix(".")
    }

    private fun normalize(host: String?): String? {
        val value = host?.trim()?.lowercase()?.removeSuffix(".") ?: return null
        if (value.isEmpty()) return null
        // 去掉端口（IPv6 字面量不做白名单匹配对象，原样保留）。
        val colon = value.lastIndexOf(':')
        return if (colon > 0 && value.substring(colon + 1).all { it.isDigit() }) {
            value.substring(0, colon)
        } else {
            value
        }
    }

    companion object {
        val NONE: MitmDecryptedHosts = MitmDecryptedHosts()
    }
}

/** 引擎处理结果。 */
sealed interface RewriteOutcome {

    /**
     * 原样透传：[request] 与入参为同一实例（关闭开关、非明文 HTTP、
     * 或无规则命中时），调用方按现状路径转发即可，零拷贝。
     */
    data class PassThrough(val request: HttpRequestHead) : RewriteOutcome

    /**
     * 请求已被改写（URL 和 / 或请求头），按 [request] 转发上游；
     * [policy] 为同时命中的 USER-AGENT / URL-REGEX 非 reject 策略
     * （无命中为 null），调用方据此选路。
     */
    data class Forward(
        val request: HttpRequestHead,
        val policy: String? = null,
    ) : RewriteOutcome

    /**
     * USER-AGENT / URL-REGEX 命中非 reject 策略（DIRECT / 策略组 /
     * REJECT-DROP 等）：请求未改写，调用方按 [policy] 选路；
     * [rule] 为命中的那条规则（首条命中即定）。
     */
    data class PolicyDecision(
        val policy: String,
        val request: HttpRequestHead,
        val rule: HttpLayerRule,
    ) : RewriteOutcome

    /** 本地应答（重定向 / reject），不出网，直接回给客户端。 */
    class LocalResponse(
        val status: Int,
        val headers: List<HttpHeader>,
        val body: ByteArray,
    ) : RewriteOutcome {
        fun header(name: String): String? =
            headers.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value

        override fun toString(): String =
            "LocalResponse(status=$status, headers=$headers, bodyBytes=${body.size})"
    }
}

/**
 * 明文 HTTP 重写引擎。线程安全：规则表不可变，[process] 无共享状态。
 *
 * @param rules 已编译重写规则（顺序即执行顺序）
 * @param httpLayerRules USER-AGENT / URL-REGEX 分流规则（首条命中即定）
 * @param decryptedHosts HTTPS 白名单解密主机；非白名单 HTTPS 透传
 * @param enabled 总开关，**默认关闭**；关闭时流量路径与现状完全一致
 */
class RewriteEngine(
    val rules: List<CompiledRewriteRule> = emptyList(),
    val enabled: Boolean = false,
    val httpLayerRules: List<HttpLayerRule> = emptyList(),
    val decryptedHosts: MitmDecryptedHosts = MitmDecryptedHosts.NONE,
) {

    fun process(request: HttpRequestHead): RewriteOutcome {
        if (!enabled || (rules.isEmpty() && httpLayerRules.isEmpty())) {
            return RewriteOutcome.PassThrough(request)
        }
        // 明文 HTTP 直接生效；HTTPS 仅限白名单解密主机（MITM-156），
        // 其余 scheme / 非白名单 HTTPS 原样透传。
        val isHttp = request.url.startsWith("http://", ignoreCase = true)
        val isHttps = request.url.startsWith("https://", ignoreCase = true)
        if (!isHttp && !(isHttps && decryptedHosts.matches(hostOf(request)))) {
            return RewriteOutcome.PassThrough(request)
        }

        // 分流规则先行：reject 家族本地伪造应答短路；非 reject 策略
        // 记为决策后继续跑重写规则（重写 reject 仍可短路）。
        var decision: HttpLayerRule? = null
        for (rule in httpLayerRules) {
            if (!rule.matches(request)) continue
            val kind = RejectKind.fromPolicy(rule.policy)
            if (kind != null) return rejectResponse(kind)
            decision = rule
            break
        }

        var current = request
        var modified = false
        var transparentApplied = false

        for (rule in rules) {
            if (!rule.enabled) continue
            val match = rule.urlPattern.find(current.url) ?: continue
            when (val action = rule.action) {
                is RewriteAction.Reject -> return rejectResponse(action.kind)
                is RewriteAction.Redirect -> {
                    val location = applyTemplate(current.url, match, action.template)
                    return redirectResponse(action.status, location)
                }
                is RewriteAction.TransparentRewrite -> {
                    if (transparentApplied) continue
                    val newUrl = applyTemplate(current.url, match, action.template)
                    if (newUrl != current.url) {
                        current = current.copy(
                            url = newUrl,
                            headers = syncHostHeader(current.headers, newUrl),
                        )
                        modified = true
                    }
                    transparentApplied = true
                }
                is RewriteAction.RequestHeader -> {
                    val value = expandTemplate(action.valueTemplate, match)
                    val newHeaders = applyHeaderOp(current.headers, action.op, action.name, value)
                    if (newHeaders != current.headers) {
                        current = current.copy(headers = newHeaders)
                        modified = true
                    }
                }
                is RewriteAction.RequestHeaderRegex -> {
                    val newHeaders = applyHeaderRegex(current.headers, action)
                    if (newHeaders != current.headers) {
                        current = current.copy(headers = newHeaders)
                        modified = true
                    }
                }
            }
        }
        return when {
            modified -> RewriteOutcome.Forward(current, decision?.policy)
            decision != null ->
                RewriteOutcome.PolicyDecision(decision.policy, request, decision)
            else -> RewriteOutcome.PassThrough(request)
        }
    }

    private fun rejectResponse(kind: RejectKind): RewriteOutcome.LocalResponse {
        val body = when (kind) {
            RejectKind.NOT_FOUND, RejectKind.OK_EMPTY, RejectKind.VIDEO -> ByteArray(0)
            RejectKind.TINY_GIF -> TINY_GIF_BYTES.copyOf()
            RejectKind.DICT -> "{}".toByteArray(Charsets.UTF_8)
            RejectKind.ARRAY -> "[]".toByteArray(Charsets.UTF_8)
        }
        return RewriteOutcome.LocalResponse(
            status = kind.status,
            headers = listOf(
                HttpHeader("Content-Type", kind.contentType),
                HttpHeader("Content-Length", body.size.toString()),
                HttpHeader("Connection", "close"),
            ),
            body = body,
        )
    }

    /** 请求主机：优先 URL 解析，回退 Host 头（白名单判定用）。 */
    private fun hostOf(request: HttpRequestHead): String? =
        runCatching { URI(request.url).host }.getOrNull()
            ?: request.header("Host")

    private fun redirectResponse(status: Int, location: String): RewriteOutcome.LocalResponse {
        // Location 里不允许 CRLF（防响应头注入）；模板已由解析器校验 scheme。
        val safeLocation = location.replace("\r", "").replace("\n", "")
        return RewriteOutcome.LocalResponse(
            status = if (status == 307) 307 else 302,
            headers = listOf(
                HttpHeader("Location", safeLocation),
                HttpHeader("Content-Length", "0"),
                HttpHeader("Connection", "close"),
            ),
            body = ByteArray(0),
        )
    }

    private fun applyHeaderOp(
        headers: List<HttpHeader>,
        op: HeaderOp,
        name: String,
        value: String,
    ): List<HttpHeader> {
        val safeName = name.trim()
        if (!HEADER_NAME.matches(safeName)) return headers
        val safeValue = value.replace("\r", "").replace("\n", "").trim()
        return when (op) {
            HeaderOp.DELETE ->
                headers.filterNot { it.name.equals(safeName, ignoreCase = true) }
            HeaderOp.ADD -> headers + HttpHeader(safeName, safeValue)
            HeaderOp.SET -> {
                val firstIndex = headers.indexOfFirst {
                    it.name.equals(safeName, ignoreCase = true)
                }
                if (firstIndex < 0) {
                    headers + HttpHeader(safeName, safeValue)
                } else {
                    val out = ArrayList<HttpHeader>(headers.size)
                    headers.forEachIndexed { index, header ->
                        when {
                            index == firstIndex -> out += HttpHeader(safeName, safeValue)
                            header.name.equals(safeName, ignoreCase = true) -> Unit
                            else -> out += header
                        }
                    }
                    out
                }
            }
        }
    }

    private fun applyHeaderRegex(
        headers: List<HttpHeader>,
        action: RewriteAction.RequestHeaderRegex,
    ): List<HttpHeader> {
        // QX 语义：正则作用于 "\r\nName: value\r\n..." 形式的头部块，
        // 规则里常见的 (\r\n) 捕获组即为此而设。
        val block = buildString {
            append("\r\n")
            for (header in headers) {
                append(header.name).append(": ").append(header.value).append("\r\n")
            }
        }
        val match = action.pattern.find(block) ?: return headers
        val replaced = applyTemplate(block, match, action.template)
        val out = ArrayList<HttpHeader>(headers.size)
        for (line in replaced.split("\r\n")) {
            if (line.isBlank()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim()
            if (!HEADER_NAME.matches(name)) continue
            out += HttpHeader(name, line.substring(colon + 1).trim())
        }
        return out
    }

    /** 透明改写后若主机名变化，同步既有 Host 头（无 Host 头则不新增）。 */
    private fun syncHostHeader(headers: List<HttpHeader>, newUrl: String): List<HttpHeader> {
        if (headers.none { it.name.equals("Host", ignoreCase = true) }) return headers
        val host = runCatching { URI(newUrl) }.getOrNull()?.let { uri ->
            val h = uri.host ?: return headers
            if (uri.port > 0) "$h:${uri.port}" else h
        } ?: return headers
        return headers.map { header ->
            if (header.name.equals("Host", ignoreCase = true)) {
                header.copy(value = host)
            } else {
                header
            }
        }
    }

    companion object {
        /** HTTP 头名合法字符（RFC 7230 token）。 */
        val HEADER_NAME: Regex = Regex("""[!#$%&'*+\-.^_`|~0-9A-Za-z]+""")

        /** 1×1 透明 GIF（43 字节）。 */
        private val TINY_GIF_BYTES: ByteArray = Base64.getDecoder()
            .decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAICRAEAOw==")

        /**
         * 把 [template] 展开后拼回 [input] 的匹配区间之外部分：
         * 匹配前缀之前的与匹配结束之后的内容原样保留
         * （如 `^http://old.example.com` -> `http://new.example.com`
         * 保留路径与查询串）。
         */
        internal fun applyTemplate(input: String, match: MatchResult, template: String): String {
            val expanded = expandTemplate(template, match)
            return input.substring(0, match.range.first) + expanded +
                input.substring(match.range.last + 1)
        }

        /**
         * 展开模板中的捕获组引用：`$1`..`$9`、`${1}`、`$&`（整段匹配）、
         * `$$`（字面 `$`）。越界 / 未参与匹配的组按空串处理，不抛异常。
         */
        internal fun expandTemplate(template: String, match: MatchResult): String {
            if ('$' !in template) return template
            val out = StringBuilder(template.length)
            var i = 0
            while (i < template.length) {
                val ch = template[i]
                if (ch != '$' || i + 1 >= template.length) {
                    out.append(ch)
                    i++
                    continue
                }
                val next = template[i + 1]
                when {
                    next == '$' -> {
                        out.append('$')
                        i += 2
                    }
                    next == '&' -> {
                        out.append(match.value)
                        i += 2
                    }
                    next in '1'..'9' -> {
                        out.append(groupValue(match, next - '0'))
                        i += 2
                    }
                    next == '{' -> {
                        val close = template.indexOf('}', i + 2)
                        val index = if (close > i + 2) {
                            template.substring(i + 2, close).toIntOrNull()
                        } else {
                            null
                        }
                        if (index != null && close > 0) {
                            out.append(groupValue(match, index))
                            i = close + 1
                        } else {
                            out.append(ch)
                            i++
                        }
                    }
                    else -> {
                        out.append(ch)
                        i++
                    }
                }
            }
            return out.toString()
        }

        private fun groupValue(match: MatchResult, index: Int): String =
            if (index in 0 until match.groupValues.size) match.groupValues[index] else ""
    }
}

/** [RewriteBenchmark] 的结果：三种路径的单请求开销。 */
data class RewriteBenchmarkResult(
    val iterations: Int,
    /** 关闭开关（现状路径）每请求纳秒。 */
    val disabledNsPerOp: Double,
    /** 开启但无规则命中（全表扫描）每请求纳秒。 */
    val enabledNoMatchNsPerOp: Double,
    /** 开启且命中改头规则每请求纳秒。 */
    val enabledMatchNsPerOp: Double,
    /** 三轮结果的校验和（防 JIT 把循环优化掉，也可校验结果形态一致）。 */
    val checksum: Long,
) {
    val disabledOpsPerSec: Double get() = opsPerSec(disabledNsPerOp)
    val enabledNoMatchOpsPerSec: Double get() = opsPerSec(enabledNoMatchNsPerOp)
    val enabledMatchOpsPerSec: Double get() = opsPerSec(enabledMatchNsPerOp)

    /** 一行可读汇总，供 PR / 日志引用基准数据。 */
    fun summary(): String = String.format(
        Locale.US,
        "rewrite benchmark x%d: disabled=%.1f ns/op (%.0f ops/s), " +
            "enabled-no-match=%.1f ns/op (%.0f ops/s), " +
            "enabled-match=%.1f ns/op (%.0f ops/s)",
        iterations,
        disabledNsPerOp, disabledOpsPerSec,
        enabledNoMatchNsPerOp, enabledNoMatchOpsPerSec,
        enabledMatchNsPerOp, enabledMatchOpsPerSec,
    )

    private fun opsPerSec(nsPerOp: Double): Double =
        if (nsPerOp > 0) 1_000_000_000.0 / nsPerOp else Double.POSITIVE_INFINITY
}

/**
 * 引擎吞吐基准（验收「对代理吞吐的影响有基准数据」）：
 * 用合成明文 HTTP 请求分别测关闭 / 开启未命中 / 开启命中三条路径。
 * 引擎只处理请求头、不碰请求体，单请求开销即对代理吞吐的增量成本；
 * 关闭时为一次布尔判断，与现状路径一致。
 */
object RewriteBenchmark {

    fun run(iterations: Int = 20_000, warmup: Int = 2_000): RewriteBenchmarkResult {
        require(iterations > 0) { "iterations must be positive" }
        val request = HttpRequestHead(
            method = "GET",
            url = "http://api.example.com/v1/items?page=1",
            headers = listOf(
                HttpHeader("Host", "api.example.com"),
                HttpHeader("User-Agent", "Example/1.0"),
                HttpHeader("Accept", "application/json"),
            ),
        )
        val matchRule = CompiledRewriteRule(
            source = RewriteSource.MANUAL,
            rawLine = "^http://api\\.example\\.com/ request-header X-Rewrite on",
            urlPattern = Regex("""^http://api\.example\.com/"""),
            action = RewriteAction.RequestHeader(HeaderOp.SET, "X-Rewrite", "on"),
        )
        val noMatchRule = matchRule.copy(
            rawLine = "^http://other\\.example\\.com/ request-header X-Rewrite on",
            urlPattern = Regex("""^http://other\.example\.com/"""),
        )
        val disabled = RewriteEngine(rules = listOf(matchRule), enabled = false)
        val enabledNoMatch = RewriteEngine(rules = listOf(noMatchRule), enabled = true)
        val enabledMatch = RewriteEngine(rules = listOf(matchRule), enabled = true)

        var checksum = 0L
        fun measure(engine: RewriteEngine): Double {
            repeat(warmup) { checksum += outcomeCode(engine.process(request)) }
            val start = System.nanoTime()
            repeat(iterations) { checksum += outcomeCode(engine.process(request)) }
            val elapsed = System.nanoTime() - start
            return elapsed.toDouble() / iterations
        }

        return RewriteBenchmarkResult(
            iterations = iterations,
            disabledNsPerOp = measure(disabled),
            enabledNoMatchNsPerOp = measure(enabledNoMatch),
            enabledMatchNsPerOp = measure(enabledMatch),
            checksum = checksum,
        )
    }

    private fun outcomeCode(outcome: RewriteOutcome): Long = when (outcome) {
        is RewriteOutcome.PassThrough -> 1L
        is RewriteOutcome.Forward -> 2L + outcome.request.headers.size
        is RewriteOutcome.LocalResponse -> 3L + outcome.status
        is RewriteOutcome.PolicyDecision -> 4L + outcome.policy.length
    }
}
