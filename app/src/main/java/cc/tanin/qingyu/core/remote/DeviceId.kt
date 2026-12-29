package cc.tanin.qingyu.core.remote

import java.security.MessageDigest
import java.util.Locale

/**
 * v0.3.16 · DEV-49：多机隔离用稳定 deviceId（零手工填写、纯确定性）。
 *
 * 格式 `<机型 slug>-<ANDROID_ID 的 SHA-256 前 6 位十六进制>`，例如 `sm-s908n-3fa9c1`：
 * - 机型 slug：小写字母 / 数字，其余字符折叠为单个 `-`，上限 24 字符，空则回落 `device`；
 * - 摘要种子：优先 `Settings.Secure.ANDROID_ID`；异常为空时改用调用方给的 [format] fallback（如 Build 指纹），
 *   仍为空则返回 [UNKNOWN_HASH] 安全降级；
 * - 不含账号、位置或可逆标识，仅用于中继端区分同一令牌下的多台设备。
 */
object DeviceId {

    const val UNKNOWN_HASH = "000000"
    private const val MAX_SLUG = 24
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun normalizeModel(model: String): String {
        val slug = model.lowercase(Locale.ROOT)
            .replace(NON_ALNUM, "-")
            .trim('-')
            .take(MAX_SLUG)
            .trim('-')
        return slug.ifEmpty { "device" }
    }

    fun shortHash(seed: String): String {
        val clean = seed.trim()
        if (clean.isEmpty()) return UNKNOWN_HASH
        val digest = MessageDigest.getInstance("SHA-256").digest(clean.toByteArray(Charsets.UTF_8))
        return digest.take(3).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    fun format(model: String, androidId: String, fallbackSeed: String = ""): String {
        val seed = androidId.trim().ifEmpty { fallbackSeed.trim() }
        return "${normalizeModel(model)}-${shortHash(seed)}"
    }
}
