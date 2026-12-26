package cc.tanin.qingyu.core.remote

/**
 * 远程诊断脱敏器。
 *
 * 上传到自建中继的心跳只包含脱敏后的诊断日志与最小状态：
 * - 所有链接（订阅 URL / 节点 URI / 测试 URL 等）整段替换为 [链接已脱敏]；
 * - Bearer 令牌、UUID、长十六进制串（含 controller.secret）、key=value 形式的密码 / token、长 Base64 载荷全部脱敏；
 * - 绝不上传订阅 URL、节点密码、私钥或 controller.secret。
 */
object RemoteSanitizer {

    private val urlRegex = Regex("(?i)\\b[a-z][a-z0-9+.-]{1,12}://[^\\s\"'<>]+")
    private val bearerRegex = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+")
    private val uuidRegex = Regex("(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b")
    private val kvRegex = Regex("(?i)\\b(password|passwd|pwd|secret|token|uuid|api[_-]?key|authorization|private[_-]?key)\\b\\s*[:=]\\s*[^\\s,;，；]+")
    private val hexRegex = Regex("(?i)\\b[0-9a-f]{24,}\\b")
    private val base64Regex = Regex("\\b[A-Za-z0-9+/]{40,}={0,2}\\b")

    fun redactText(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
        s = urlRegex.replace(s, "[链接已脱敏]")
        s = bearerRegex.replace(s, "Bearer [已脱敏]")
        s = uuidRegex.replace(s, "[ID已脱敏]")
        s = kvRegex.replace(s) { m -> "${m.groupValues[1]}=[已脱敏]" }
        s = hexRegex.replace(s, "[密钥已脱敏]")
        s = base64Regex.replace(s, "[载荷已脱敏]")
        return s
    }

    /** 取最近 [limit] 条日志并逐行脱敏（默认最新 100 条，上限 200）。 */
    fun sanitizeLogs(lines: List<String>, limit: Int = 100): List<String> =
        lines.takeLast(limit.coerceIn(1, 200)).map { redactText(it).take(300) }
}
