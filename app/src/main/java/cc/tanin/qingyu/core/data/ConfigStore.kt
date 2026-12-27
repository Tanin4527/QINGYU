package cc.tanin.qingyu.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.model.UpdateChannel
import cc.tanin.qingyu.core.net.UpdateMirrors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.qingyuDataStore: DataStore<Preferences> by preferencesDataStore(name = "qingyu_store")

/**
 * Jetpack DataStore Preferences 持久化。
 *
 * 整个 [AppState] 以一份 JSON 存在 `qingyu_store` 的 `app_state_v1` 键里：
 * - 与原型 localStorage 的分键结构不同，但字段一一对应；
 * - 解析失败 / 首次启动时回落到 [AppState] 的默认示例配置；
 * - [reset] 直接移除该键，回到默认示例配置（对应原型「重置示例配置」）。
 */
class ConfigStore(context: Context) {

    private val appContext = context.applicationContext
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
        // v0.3.6：旧数据里若出现未知枚举值（如更新通道），按默认值回落而不是整份配置解码失败
        coerceInputValues = true
    }
    private val stateKey = stringPreferencesKey("app_state_v1")

    val state: Flow<AppState> = appContext.qingyuDataStore.data.map { prefs ->
        decode(prefs[stateKey])
    }

    suspend fun save(state: AppState) {
        appContext.qingyuDataStore.edit { prefs ->
            prefs[stateKey] = json.encodeToString(normalize(state))
        }
    }

    suspend fun update(transform: (AppState) -> AppState) {
        appContext.qingyuDataStore.edit { prefs ->
            val current = decode(prefs[stateKey])
            prefs[stateKey] = json.encodeToString(normalize(transform(current)))
        }
    }

    suspend fun reset() {
        appContext.qingyuDataStore.edit { prefs ->
            prefs.remove(stateKey)
        }
    }

    private fun decode(raw: String?): AppState {
        if (raw.isNullOrBlank()) return AppState()
        val loaded = runCatching { json.decodeFromString<AppState>(raw) }.getOrNull() ?: return AppState()
        return normalize(loaded)
    }

    /** 与原型 normalizeState() 对齐的安全兜底：非法枚举回落默认值、内置节点缺失补齐。 */
    private fun normalize(state: AppState): AppState {
        var s = state
        if (s.mode !in setOf("rule", "global", "direct")) s = s.copy(mode = "rule")
        if (s.theme !in setOf("auto", "light", "dark")) s = s.copy(theme = "auto")
        if (s.chartType !in setOf("line", "bar")) s = s.copy(chartType = "line")
        if (s.appIcon !in setOf("dark", "light", "glass", "gold")) s = s.copy(appIcon = "dark")
        if (s.runMode != RunMode.VPN && s.runMode != RunMode.ROOT) s = s.copy(runMode = RunMode.VPN)
        if (s.dns.mode !in setOf("fake-ip", "redir-host")) s = s.copy(dns = s.dns.copy(mode = "fake-ip"))
        if (s.general.ipMode !in Defaults.ipModes) s = s.copy(general = s.general.copy(ipMode = "dual"))
        if (s.general.ipv6Vif !in Defaults.ipv6Vifs) s = s.copy(general = s.general.copy(ipv6Vif = "auto"))
        // v0.3.6：更新下载通道 / 镜像选择兜底（未知镜像 id 回落自动择优；自定义地址去首尾空白）
        if (s.updateChannel !in UpdateChannel.OPTIONS) s = s.copy(updateChannel = UpdateChannel.AUTO)
        val mirrorId = s.selectedMirrorId.trim().ifBlank { UpdateMirrors.AUTO_ID }
        val mirrorKnown = mirrorId == UpdateMirrors.AUTO_ID ||
            mirrorId == UpdateMirrors.CUSTOM_ID ||
            UpdateMirrors.builtinById(mirrorId) != null
        val normalizedMirrorId = if (mirrorKnown) mirrorId else UpdateMirrors.AUTO_ID
        val normalizedCustomUrl = s.customMirrorUrl.trim()
        if (normalizedMirrorId != s.selectedMirrorId || normalizedCustomUrl != s.customMirrorUrl) {
            s = s.copy(selectedMirrorId = normalizedMirrorId, customMirrorUrl = normalizedCustomUrl)
        }

        val nodeIds = s.nodes.map { it.id }.toSet()
        // 内置策略节点必须存在（DIRECT / REJECT*）
        val missingBuiltin = Defaults.nodes.filter { it.builtin && it.id !in nodeIds }
        if (missingBuiltin.isNotEmpty()) s = s.copy(nodes = s.nodes + missingBuiltin)
        val allIds = s.nodes.map { it.id }.toSet()

        // 策略组成员去重、清理失效引用（至少保留 direct）
        val cleanedGroups = s.groups.map { g ->
            val cleaned = g.items.filter { it in allIds || s.groups.any { other -> other.id == it } }.distinct()
            if (cleaned != g.items) g.copy(items = cleaned.ifEmpty { listOf("direct") }) else g
        }
        if (cleanedGroups != s.groups) s = s.copy(groups = cleanedGroups)

        val fallbackGroupId = s.groups.firstOrNull()?.id ?: "direct"
        val cleanedRules = s.rules.map { r ->
            if (r.action == "proxy" && r.target !in allIds && s.groups.none { it.id == r.target }) {
                r.copy(target = fallbackGroupId)
            } else r
        }
        if (cleanedRules != s.rules) s = s.copy(rules = cleanedRules)
        return s
    }
}
