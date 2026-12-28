package cc.tanin.qingyu.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest

/**
 * HOT-29 · 配置预加载与无感热切核心模块（纯 Kotlin，JVM 可单测，不依赖 android.*）。
 *
 * 零侵入：本文件只提供纯函数与内存缓存，不修改 MihomoEngine / ViewModel，
 * 供下一步接入「预加载 candidate → mihomo -t 校验 → PUT /configs?force=true 热切」时调用。
 *
 * 三部分：
 * 1. **预加载缓存**：以配置指纹（SHA-256）为键，缓存已通过 `mihomo -t` 的 candidate YAML
 *    与校验时间戳；提供 hit（命中查询）/ invalidate（失效）/ status（状态快照），
 *    带 TTL 过期与 LRU 容量淘汰，线程安全。
 * 2. **无感热切判定** [canHotReload]：仅当新旧配置差异落在白名单热切键
 *    （proxies / proxy-groups / rules / dns / hosts / proxy-providers / rule-providers）内时返回 true；
 *    listener / tun / external-controller / mixed-port 等底座键、以及任何未知顶层键发生变化，
 *    一律返回 false（保守判定：宁可走重启路径，不冒底座未生效或半生效的风险）。
 * 3. **PUT /configs?force=true 封装**：[buildPutConfigsRequest] 构造请求体（纯函数），
 *    [parsePutConfigsResponse] 解析响应（204/200 成功，错误体提取 `message`）。
 */
class ConfigPreloader(
    /** 最多缓存几份 candidate（LRU 淘汰最久未命中者）；至少 1。 */
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    /** 缓存有效期（毫秒）；<= 0 表示不过期。 */
    val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxEntries >= 1) { "maxEntries 至少为 1" }
    }

    /** 一份已通过 `mihomo -t` 的 candidate 配置。 */
    data class Entry(
        /** 配置指纹（SHA-256 hex，见 [fingerprint]）。 */
        val fingerprint: String,
        val yaml: String,
        /** 通过 `mihomo -t` 的时间戳（毫秒）。 */
        val validatedAtMs: Long,
    ) {
        val byteSize: Int get() = yaml.toByteArray(Charsets.UTF_8).size
    }

    /** 缓存状态快照（不含 YAML 正文，避免日志泄漏配置内容）。 */
    data class Status(
        val size: Int,
        val maxEntries: Int,
        val ttlMs: Long,
        val totalBytes: Int,
        /** 现存指纹，按最近使用顺序（最久未用在前）。 */
        val fingerprints: List<String>,
        /** 最近一份 candidate 的校验时间戳；缓存为空时为 null。 */
        val latestValidatedAtMs: Long?,
    )

    // accessOrder = true：get/put 都会刷新顺序，迭代顺序即 LRU 顺序。
    private val cache = LinkedHashMap<String, Entry>(16, 0.75f, true)

    /**
     * 存入一份已通过 `mihomo -t` 的 candidate，返回其指纹。
     * 同指纹重复存入只刷新正文与校验时间戳；超容量时淘汰最久未命中者。
     */
    @Synchronized
    fun put(yaml: String, validatedAtMs: Long = clock()): String {
        require(yaml.isNotBlank()) { "candidate YAML 不能为空" }
        val fp = fingerprint(yaml)
        cache[fp] = Entry(fp, yaml, validatedAtMs)
        while (cache.size > maxEntries) {
            val eldest = cache.keys.firstOrNull() ?: break
            cache.remove(eldest)
        }
        return fp
    }

    /**
     * 按正文查询命中：指纹命中、存档正文与入参完全一致（防哈希碰撞误命中）
     * 且未过期时返回 [Entry]，否则返回 null（过期条目顺手淘汰）。
     */
    @Synchronized
    fun hit(yaml: String, nowMs: Long = clock()): Entry? {
        if (yaml.isBlank()) return null
        val entry = cache[fingerprint(yaml)] ?: return null
        if (entry.yaml != yaml) return null
        if (isExpired(entry, nowMs)) {
            cache.remove(entry.fingerprint)
            return null
        }
        return entry
    }

    /** 按指纹查询命中（语义同 [hit]，但不校验正文）。 */
    @Synchronized
    fun hitByFingerprint(fingerprint: String, nowMs: Long = clock()): Entry? {
        val entry = cache[fingerprint] ?: return null
        if (isExpired(entry, nowMs)) {
            cache.remove(entry.fingerprint)
            return null
        }
        return entry
    }

    /** 使某份 candidate 失效（按正文）；返回是否确实删掉了条目。 */
    @Synchronized
    fun invalidate(yaml: String): Boolean =
        yaml.isNotBlank() && cache.remove(fingerprint(yaml)) != null

    /** 使某份 candidate 失效（按指纹）；返回是否确实删掉了条目。 */
    @Synchronized
    fun invalidateByFingerprint(fingerprint: String): Boolean =
        cache.remove(fingerprint) != null

    /** 清空全部缓存（如内核重启 / 底座键变更后 candidate 不再可信时）。 */
    @Synchronized
    fun clear() = cache.clear()

    /** 状态快照；顺带淘汰已过期条目，保证 size 与实际可用一致。 */
    @Synchronized
    fun status(nowMs: Long = clock()): Status {
        val expired = cache.values.filter { isExpired(it, nowMs) }.map { it.fingerprint }
        expired.forEach { cache.remove(it) }
        return Status(
            size = cache.size,
            maxEntries = maxEntries,
            ttlMs = ttlMs,
            totalBytes = cache.values.sumOf { it.byteSize },
            fingerprints = cache.keys.toList(),
            latestValidatedAtMs = cache.values.maxOfOrNull { it.validatedAtMs },
        )
    }

    private fun isExpired(entry: Entry, nowMs: Long): Boolean =
        ttlMs > 0 && nowMs - entry.validatedAtMs > ttlMs

    companion object {
        const val DEFAULT_MAX_ENTRIES = 4
        const val DEFAULT_TTL_MS = 10 * 60 * 1000L

        /**
         * 可无感热切的顶层键白名单：节点 / 策略组 / 规则 / DNS（含 hosts）/ provider。
         * 白名单之外的顶层键（底座键与未知键）只要变化就判定不可热切。
         */
        val HOT_RELOAD_KEYS: Set<String> = setOf(
            "proxies",
            "proxy-groups",
            "rules",
            "dns",
            "hosts",
            "proxy-providers",
            "rule-providers",
        )

        /**
         * 已知底座键（仅用于 [hotReloadBlockers] 给出可读原因；判定本身走白名单，
         * 不在此表中的未知键变化同样不可热切）。
         */
        val BASE_KEYS: Set<String> = setOf(
            "mixed-port", "port", "socks-port", "redir-port", "tproxy-port",
            "allow-lan", "bind-address", "lan-allowed-ips", "lan-disallowed-ips",
            "listeners", "tun", "external-controller", "external-controller-tls",
            "external-ui", "external-ui-url", "secret", "mode", "log-level",
            "ipv6", "unified-delay", "tcp-concurrent", "find-process-mode",
            "global-client-fingerprint", "keep-alive-interval", "keep-alive-idle",
            "disable-keep-alive", "interface-name", "routing-mark", "geox-url",
            "geo-auto-update", "geo-update-interval", "geodata-mode", "geodata-loader",
            "geosite-matcher", "profile", "experimental", "sniffer", "ntp",
            "authentication", "skip-auth-prefixes", "inbound-tfo", "inbound-mptcp",
        )

        /** 配置指纹：正文 UTF-8 字节的 SHA-256 hex（小写）。 */
        fun fingerprint(yaml: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(yaml.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        /**
         * 无感热切判定（纯函数）。
         *
         * - 新配置为空白 → false（无可热切内容）；
         * - 新旧完全相同（含仅注释 / 空行 / 行尾空白差异）→ true（无操作热切）；
         * - 差异只落在 [HOT_RELOAD_KEYS] 内 → true；
         * - 任一底座键或未知顶层键增 / 删 / 改 → false，须走重启路径。
         */
        fun canHotReload(oldYaml: String, newYaml: String): Boolean =
            newYaml.isNotBlank() && hotReloadBlockers(oldYaml, newYaml).isEmpty()

        /**
         * 阻止热切的顶层键列表（排序后返回，便于日志与单测）；空列表表示可热切。
         * 新配置为空白时返回 `["<empty>"]`。
         */
        fun hotReloadBlockers(oldYaml: String, newYaml: String): List<String> {
            if (newYaml.isBlank()) return listOf("<empty>")
            val oldSections = topLevelSections(oldYaml)
            val newSections = topLevelSections(newYaml)
            return (oldSections.keys + newSections.keys)
                .filter { key -> oldSections[key] != newSections[key] }
                .filter { key -> key !in HOT_RELOAD_KEYS }
                .sorted()
        }

        /**
         * 把 YAML 切成顶层键 → 归一化正文的映射（纯函数，供判定与单测）。
         * 归一化：统一 CRLF、去掉行尾空白、丢弃空行与整行注释、丢弃文档标记 `---` / `...`；
         * 同名顶层键重复出现时按出现顺序合并（任一段变化都会反映到合并结果）。
         * 首个顶层键之前的游离内容归入键 `""`，其变化同样会阻止热切。
         */
        fun topLevelSections(yaml: String): Map<String, String> {
            val sections = LinkedHashMap<String, MutableList<String>>()
            var currentKey = ""
            for (rawLine in yaml.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
                val line = rawLine.trimEnd()
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                if (trimmed == "---" || trimmed == "...") continue
                val key = topLevelKeyOf(line)
                if (key != null) currentKey = key
                sections.getOrPut(currentKey) { mutableListOf() }.add(line)
            }
            return sections.mapValues { (_, lines) -> lines.joinToString("\n") }
        }

        private val topLevelKeyRegex = Regex("""^([A-Za-z0-9_-]+):($|\s.*$)""")

        private fun topLevelKeyOf(line: String): String? =
            topLevelKeyRegex.matchEntire(line)?.groupValues?.get(1)

        // ---------------------------------------------------- PUT /configs?force=true

        /** 一次热切请求（纯数据；真正的 HTTP 发送由接入方完成）。 */
        data class HotReloadRequest(
            val method: String = "PUT",
            /** 相对控制器基址的路径；force=true 强制按新配置重载。 */
            val path: String = "/configs?force=true",
            val bodyJson: String,
        )

        /** 热切响应解析结果。 */
        data class HotReloadResult(
            val success: Boolean,
            val statusCode: Int,
            /** 失败原因（mihomo 错误体的 message，或 HTTP 状态）；成功时为空。 */
            val message: String = "",
        )

        /** 以配置正文构造 PUT /configs?force=true 请求体：`{"payload": "<yaml>"}`。 */
        fun buildPutConfigsRequest(yaml: String): HotReloadRequest {
            require(yaml.isNotBlank()) { "热切配置正文不能为空" }
            return HotReloadRequest(
                bodyJson = buildJsonObject { put("payload", yaml) }.toString(),
            )
        }

        /** 以配置文件路径构造 PUT /configs?force=true 请求体：`{"path": "<path>"}`。 */
        fun buildPutConfigsRequestByPath(path: String): HotReloadRequest {
            require(path.isNotBlank()) { "热切配置路径不能为空" }
            return HotReloadRequest(
                bodyJson = buildJsonObject { put("path", path) }.toString(),
            )
        }

        /**
         * 解析 PUT /configs 响应（纯函数）：mihomo 成功返回 204（部分版本 200），
         * 失败返回 JSON 错误体 `{"message": "..."}`；非 JSON 错误体截断后作为原因。
         */
        fun parsePutConfigsResponse(statusCode: Int, body: String?): HotReloadResult {
            if (statusCode == 200 || statusCode == 204) {
                return HotReloadResult(success = true, statusCode = statusCode)
            }
            val text = body.orEmpty().trim()
            val message = runCatching {
                Json.parseToJsonElement(text).jsonObject["message"]
                    ?.jsonPrimitive?.contentOrNull
            }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: text.takeIf { it.isNotEmpty() }?.take(200)
                ?: "HTTP $statusCode"
            return HotReloadResult(success = false, statusCode = statusCode, message = message)
        }
    }
}
