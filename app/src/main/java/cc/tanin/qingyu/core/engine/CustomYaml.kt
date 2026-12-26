package cc.tanin.qingyu.core.engine

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * v0.2.2 自定义 Clash / Mihomo YAML 存储。
 *
 * 原始 YAML 文本保存在 `filesDir/mihomo/custom_config.yaml`（**不放进 DataStore JSON**），
 * 即使机场 YAML 很大（数百 KB / 上万行）也不会拖慢状态读写与界面重组。
 *
 * 内核启动时（[MihomoEngine]）若 `AppState.useCustomYaml == true` 且该文件存在且非空，
 * 就用这份 YAML 作为基础配置，再注入轻羽管理的顶层键（`external-controller` / `secret` /
 * `mixed-port` / `allow-lan` / Root 模式 `tun`），保证仪表盘、实时连接、策略切换与远程中继照常工作。
 */
object CustomYaml {

    const val DIR_NAME = "mihomo"
    const val FILE_NAME = "custom_config.yaml"
    /** 上限 8 MB：防止误粘贴超大内容撑爆应用私有目录。 */
    const val MAX_BYTES = 8 * 1024 * 1024

    data class Stats(
        val exists: Boolean = false,
        val bytes: Int = 0,
        val lines: Int = 0,
        val proxies: Int = 0,
        val groups: Int = 0,
        val rules: Int = 0,
        val hasDns: Boolean = false,
    ) {
        val sizeLabel: String
            get() = when {
                bytes >= 1024 * 1024 -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
                bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
                else -> "$bytes B"
            }
    }

    fun file(context: Context): File = File(File(context.filesDir, DIR_NAME), FILE_NAME)

    fun exists(context: Context): Boolean = runCatching {
        val f = file(context)
        f.exists() && f.length() > 0L
    }.getOrDefault(false)

    fun read(context: Context): String = runCatching {
        val f = file(context)
        if (f.exists()) f.readText(Charsets.UTF_8) else ""
    }.getOrDefault("")

    /** 写入自定义 YAML（规范化换行 + 原子替换 tmp → target）；失败抛异常由调用方处理。 */
    fun write(context: Context, raw: String): File {
        val text = raw.trim().replace("\r\n", "\n").replace('\r', '\n')
        if (text.isBlank()) error("YAML 内容为空")
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) error("YAML 过大（${bytes.size / 1024} KB），上限 ${MAX_BYTES / 1024 / 1024} MB")
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) error("无法创建目录：${dir.absolutePath}")
        val target = File(dir, FILE_NAME)
        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeBytes(bytes)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        return target
    }

    fun delete(context: Context): Boolean = runCatching {
        val f = file(context)
        if (f.exists()) f.delete() else true
    }.getOrDefault(false)

    fun stats(context: Context): Stats = analyze(read(context))

    /** 粗略检测 Clash / Mihomo YAML 结构（proxies / proxy-groups / rules / dns）——仅用于界面提示，不做完整 YAML 解析。 */
    fun analyze(text: String): Stats {
        if (text.isBlank()) return Stats()
        val lines = text.split('\n')
        var proxies = 0
        var groups = 0
        var rules = 0
        var hasDns = false
        var section = ""
        val topKey = Regex("^([A-Za-z0-9_-]+):")
        val listItem = Regex("^ {1,2}- ")
        for (line in lines) {
            val m = topKey.find(line)
            if (m != null) {
                section = m.groupValues[1]
                if (section == "dns") hasDns = true
                continue
            }
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (line.startsWith(" ") || line.startsWith("\t")) {
                if (listItem.containsMatchIn(line)) {
                    when (section) {
                        "proxies" -> proxies++
                        "proxy-groups" -> groups++
                        "rules" -> rules++
                    }
                }
            } else {
                section = ""
            }
        }
        return Stats(
            exists = true,
            bytes = text.toByteArray(Charsets.UTF_8).size,
            lines = lines.count { it.isNotBlank() },
            proxies = proxies,
            groups = groups,
            rules = rules,
            hasDns = hasDns,
        )
    }
}
