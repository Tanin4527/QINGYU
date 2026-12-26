package cc.tanin.qingyu.core.engine

import android.content.Context
import cc.tanin.qingyu.core.loon.LoonConfConverter
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import kotlin.random.Random

/**
 * 多配置档案（v0.2.3）。
 *
 * - 每个配置保存在 `filesDir/mihomo/profiles/<id>.yaml`，元数据集中在 `filesDir/mihomo/profiles.json`；
 * - 当前生效的配置仍会复制一份到 `filesDir/mihomo/custom_config.yaml`（[CustomYaml]），
 *   内核启动逻辑（[MihomoEngine]）保持 100% 兼容旧路径；
 * - 旧版 v0.2.2 的 `custom_config.yaml` 在首次启动时自动迁移为第一个配置档案（[migrateLegacy]）；
 * - 导入时自动识别 **Clash / Mihomo YAML** 与 **Loon `.conf`**：
 *   Loon `.conf` 走 [LoonConfConverter] 转换为 mihomo YAML，并把 [LoonConfConverter.ConversionReport] 完整保存
 *   （界面「配置管理与导入」展示转换统计与每一条提醒）。
 *
 * `sourceType`：`clash_yaml` | `loon_conf`。
 */
@Serializable
data class ProfileMeta(
    val id: String,
    val name: String,
    val sourceType: String = ProfileManager.SOURCE_CLASH,
    val sourceUrl: String = "",
    val updatedAt: Long = 0L,
    val sizeBytes: Int = 0,
    val lineCount: Int = 0,
    val summary: String = "",
    val warningCount: Int = 0,
    val warnings: List<String> = emptyList(),
) {
    val sourceLabel: String
        get() = if (sourceType == ProfileManager.SOURCE_LOON) "Loon 转换" else "Clash YAML"

    val sizeLabel: String
        get() = when {
            sizeBytes >= 1024 * 1024 -> String.format(Locale.US, "%.2f MB", sizeBytes / (1024.0 * 1024.0))
            sizeBytes >= 1024 -> String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0)
            else -> "$sizeBytes B"
        }
}

object ProfileManager {

    const val SOURCE_CLASH = "clash_yaml"
    const val SOURCE_LOON = "loon_conf"
    const val DIR_NAME = "profiles"
    const val META_NAME = "profiles.json"
    const val MAX_BYTES = CustomYaml.MAX_BYTES
    /** 元数据里最多保留的提醒条数（避免超长配置把 profiles.json 撑爆）。 */
    const val MAX_WARNINGS = 400

    data class ImportOutcome(
        val meta: ProfileMeta,
        val report: LoonConfConverter.ConversionReport? = null,
        val yaml: String = "",
        val sourceType: String = SOURCE_CLASH,
        val converted: Boolean = false,
    )

    data class DeleteOutcome(
        val remaining: List<ProfileMeta>,
        val deleted: ProfileMeta? = null,
    )

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    // ------------------------------------------------------------ 路径

    private fun mihomoDir(context: Context): File = File(context.filesDir, CustomYaml.DIR_NAME)

    fun profilesDir(context: Context): File = File(mihomoDir(context), DIR_NAME)

    fun metaFile(context: Context): File = File(mihomoDir(context), META_NAME)

    fun profileFile(context: Context, id: String): File = File(profilesDir(context), "$id.yaml")

    // ------------------------------------------------------------ 读取

    fun list(context: Context): List<ProfileMeta> = synchronized(lock) {
        readMetaLocked(context).sortedByDescending { it.updatedAt }
    }

    fun get(context: Context, id: String): ProfileMeta? = synchronized(lock) {
        readMetaLocked(context).firstOrNull { it.id == id }
    }

    fun readYaml(context: Context, id: String): String = runCatching {
        val f = profileFile(context, id)
        if (f.exists()) f.readText(Charsets.UTF_8) else ""
    }.getOrDefault("")

    fun exists(context: Context, id: String): Boolean = profileFile(context, id).let { it.exists() && it.length() > 0L }

    // ------------------------------------------------------------ 导入

    /** 判断文本是否为 Clash / Mihomo YAML（宽松检测顶层关键字段）。 */
    fun looksLikeClashYaml(text: String): Boolean =
        Regex("(?m)^\\s*(proxies|proxy-groups|proxy-providers|rules|rule-providers|mixed-port|port|socks-port|dns|hosts|tun)\\s*:")
            .containsMatchIn(text)

    /**
     * 导入配置文本（自动识别 Clash YAML / Loon `.conf`），保存为新的配置档案。
     * 不会自动激活；调用方随后可调用 [activate] 并更新 AppState。
     */
    fun importText(
        context: Context,
        rawName: String,
        raw: String,
        sourceUrl: String = "",
    ): Result<ImportOutcome> = runCatching {
        val text = LoonConfConverter.normalizeInput(raw).trim()
        if (text.isBlank()) error("配置内容为空")
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) error("配置过大（${bytes.size / 1024} KB），上限 ${MAX_BYTES / 1024 / 1024} MB")

        val sourceType: String
        val yaml: String
        var report: LoonConfConverter.ConversionReport? = null
        if (LoonConfConverter.isLoonConf(text)) {
            sourceType = SOURCE_LOON
            val result = LoonConfConverter.convert(text, rawName)
            yaml = result.yaml
            report = result.report
        } else if (looksLikeClashYaml(text)) {
            sourceType = SOURCE_CLASH
            yaml = text
        } else {
            error("无法识别为 Clash YAML 或 Loon .conf（缺少 proxies / proxy-groups / rules 等顶层字段，也没有 [General] / [Proxy] 等段头）")
        }

        val cleanName = rawName.trim().replace('\n', ' ').take(80).ifBlank {
            if (sourceType == SOURCE_LOON) "Loon 转换配置" else "Clash 配置"
        }
        val stats = CustomYaml.analyze(yaml)
        val id = newId()
        val outBytes = yaml.toByteArray(Charsets.UTF_8)
        val summary = if (report != null) {
            report.summaryLine()
        } else {
            "节点 ${stats.proxies} · 策略组 ${stats.groups} · 规则 ${stats.rules} · DNS ${if (stats.hasDns) "有" else "无"}"
        }
        val allWarnings = report?.warnings ?: emptyList()
        val meta = ProfileMeta(
            id = id,
            name = cleanName,
            sourceType = sourceType,
            sourceUrl = sourceUrl.trim(),
            updatedAt = System.currentTimeMillis(),
            sizeBytes = outBytes.size,
            lineCount = yaml.split('\n').count { it.isNotBlank() },
            summary = summary,
            warningCount = allWarnings.size,
            warnings = allWarnings.take(MAX_WARNINGS),
        )
        synchronized(lock) {
            val dir = profilesDir(context)
            if (!dir.exists() && !dir.mkdirs()) error("无法创建配置目录：${dir.absolutePath}")
            writeAtomic(profileFile(context, id), yaml)
            val current = readMetaLocked(context).toMutableList()
            current.add(0, meta)
            writeMetaLocked(context, current)
        }
        ImportOutcome(
            meta = meta,
            report = report,
            yaml = yaml,
            sourceType = sourceType,
            converted = report != null,
        )
    }

    // ------------------------------------------------------------ 激活 / 重命名 / 删除

    /** 把指定档案复制为 `custom_config.yaml`（内核实际读取的文件），返回其 YAML 文本。 */
    fun activate(context: Context, id: String): Result<String> = runCatching {
        val text = readYaml(context, id)
        if (text.isBlank()) error("配置档案不存在或内容为空（id=$id）")
        CustomYaml.write(context, text)
        text
    }

    fun rename(context: Context, id: String, newNameRaw: String): Result<ProfileMeta> = runCatching {
        val newName = newNameRaw.trim().replace('\n', ' ').take(80)
        if (newName.isBlank()) error("名称不能为空")
        synchronized(lock) {
            val list = readMetaLocked(context).toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) error("未找到配置档案（id=$id）")
            val updated = list[idx].copy(name = newName, updatedAt = System.currentTimeMillis())
            list[idx] = updated
            writeMetaLocked(context, list)
            updated
        }
    }

    fun delete(context: Context, id: String): Result<DeleteOutcome> = runCatching {
        synchronized(lock) {
            val list = readMetaLocked(context).toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            val deleted = if (idx >= 0) list.removeAt(idx) else null
            runCatching { profileFile(context, id).delete() }
            writeMetaLocked(context, list)
            DeleteOutcome(remaining = list.sortedByDescending { it.updatedAt }, deleted = deleted)
        }
    }

    // ------------------------------------------------------------ 全文编辑校验 / 保存（v0.3.0）

    /**
     * 全文编辑保存前校验：返回空列表表示可保存；否则返回阻塞性错误说明。
     * 规则：非空、体积不超限、能被识别为 Clash / Mihomo YAML（顶层 proxies / proxy-groups / rules 等）或 Loon .conf。
     */
    fun validateYaml(raw: String): List<String> {
        val text = LoonConfConverter.normalizeInput(raw).trim()
        if (text.isBlank()) return listOf("内容为空")
        val bytes = text.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_BYTES) return listOf("配置过大（${bytes / 1024} KB），上限 ${MAX_BYTES / 1024 / 1024} MB")
        if (LoonConfConverter.isLoonConf(text)) return emptyList()
        if (looksLikeClashYaml(text)) return emptyList()
        return listOf("未通过校验：缺少 proxies / proxy-groups / rules 等 mihomo 顶层字段，也不是 Loon [General]/[Proxy] 格式")
    }

    /** 非阻塞提醒（YAML 结构 sanity check，供全文编辑器展示）。 */
    fun sanityNotes(raw: String): List<String> {
        val text = LoonConfConverter.normalizeInput(raw).trim()
        if (text.isBlank() || LoonConfConverter.isLoonConf(text)) return emptyList()
        return runCatching { LoonConfConverter.sanityCheck(text) }.getOrDefault(emptyList()).take(30)
    }

    /**
     * v0.3.0 全文编辑保存：覆盖档案 YAML；若是 Loon .conf 会先自动转换；重算 meta 统计；
     * 若该档案正在生效（当前 custom_config.yaml 来源），同步重写 custom_config.yaml。
     */
    fun updateYaml(
        context: Context,
        id: String,
        raw: String,
        sourceUrl: String? = null,
    ): Result<ProfileMeta> = runCatching {
        val errs = validateYaml(raw)
        if (errs.isNotEmpty()) error(errs.first())
        val text = LoonConfConverter.normalizeInput(raw).trim()
        val isLoon = LoonConfConverter.isLoonConf(text)
        val yaml: String
        var report: LoonConfConverter.ConversionReport? = null
        if (isLoon) {
            val res = LoonConfConverter.convert(text, id)
            yaml = res.yaml
            report = res.report
        } else {
            yaml = text
        }
        val stats = CustomYaml.analyze(yaml)
        val summary = report?.summaryLine()
            ?: "节点 ${stats.proxies} · 策略组 ${stats.groups} · 规则 ${stats.rules} · DNS ${if (stats.hasDns) "有" else "无"}"
        val warnings = report?.warnings ?: emptyList()
        synchronized(lock) {
            val list = readMetaLocked(context).toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) error("未找到配置档案（id=$id）")
            val prev = list[idx]
            val oldYaml = readYaml(context, id).trim()
            writeAtomic(profileFile(context, id), yaml)
            val updated = prev.copy(
                sourceType = if (isLoon) SOURCE_LOON else SOURCE_CLASH,
                sourceUrl = sourceUrl?.trim() ?: prev.sourceUrl,
                updatedAt = System.currentTimeMillis(),
                sizeBytes = yaml.toByteArray(Charsets.UTF_8).size,
                lineCount = yaml.split('\n').count { it.isNotBlank() },
                summary = summary,
                warningCount = warnings.size,
                warnings = warnings.take(MAX_WARNINGS),
            )
            list[idx] = updated
            writeMetaLocked(context, list)
            // 若该档案正在生效（旧档案内容 == 当前 custom_config.yaml）：同步重写 custom_config.yaml，重连后生效
            val activeFile = CustomYaml.file(context)
            if (activeFile.exists() && activeFile.length() > 0L && oldYaml.isNotEmpty() && CustomYaml.read(context).trim() == oldYaml) {
                runCatching { CustomYaml.write(context, yaml) }
            }
            updated
        }
    }

    /** 清空所有配置档案（设置里的「重置示例配置」使用）。 */
    fun clearAll(context: Context) = synchronized(lock) {
        runCatching {
            val dir = profilesDir(context)
            if (dir.exists()) dir.listFiles()?.forEach { runCatching { it.delete() } }
            val meta = metaFile(context)
            if (meta.exists()) meta.delete()
        }
        Unit
    }

    // ------------------------------------------------------------ 旧版兼容迁移

    /**
     * 把 v0.2.2 的 `filesDir/mihomo/custom_config.yaml` 自动迁移成第一个配置档案（仅当还没有任何档案时）。
     * 若旧文件其实是误粘贴的 Loon `.conf`，则转换为 mihomo YAML 并顺手修复 `custom_config.yaml`。
     */
    fun migrateLegacy(context: Context, legacyName: String = "旧版自定义 YAML"): ProfileMeta? = synchronized(lock) {
        if (readMetaLocked(context).isNotEmpty()) return null
        if (!CustomYaml.exists(context)) return null
        val text = CustomYaml.read(context)
        if (text.isBlank()) return null
        val outcome = importText(context, legacyName, text).getOrNull() ?: return null
        if (outcome.sourceType == SOURCE_LOON) {
            // 旧版本把 Loon 文本直接写进了 custom_config.yaml —— 修复为转换后的 mihomo YAML
            runCatching { CustomYaml.write(context, outcome.yaml) }
        }
        outcome.meta
    }

    // ------------------------------------------------------------ 内部工具

    private fun newId(): String =
        "p" + System.currentTimeMillis().toString(36) + "_" + Random.nextInt(0x10000).toString(16).padStart(4, '0')

    private fun readMetaLocked(context: Context): MutableList<ProfileMeta> {
        val f = metaFile(context)
        if (!f.exists()) return ArrayList()
        val parsed = runCatching {
            json.decodeFromString<List<ProfileMeta>>(f.readText(Charsets.UTF_8))
        }.getOrNull() ?: return ArrayList()
        // 过滤掉文件已被删除的幽灵条目
        return parsed.filter { profileFile(context, it.id).exists() && profileFile(context, it.id).length() > 0L }
            .toMutableList()
    }

    private fun writeMetaLocked(context: Context, list: List<ProfileMeta>) {
        val dir = mihomoDir(context)
        if (!dir.exists() && !dir.mkdirs()) error("无法创建配置目录：${dir.absolutePath}")
        writeAtomic(metaFile(context), json.encodeToString(list))
    }

    private fun writeAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }
}
