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
    private fun normalize(state: AppState): AppState = normalizeAppState(state)
}

/**
 * [ConfigStore.normalize] 的纯逻辑实现，抽到顶层便于单元测试直接覆盖。
 *
 * 自定义配置（配置档案同步）下，策略组成员与规则目标保留真实显示名 / provider 名 /
 * 嵌套组名，只做去重与空组兜底；内置配置下按节点 / 组的 id 与 name 清理失效引用。
 */
internal fun normalizeAppState(state: AppState): AppState {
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

    // 配置档案同步来的成员 / 目标用的是真实显示名（节点 name、嵌套组 name、provider 名等），
    // 不是内置配置的 id。自定义配置下不能按 id 清理，否则同步来的策略组会被清空；
    // 内置配置下则把节点 / 组的 id 与 name 都视为有效引用，再清理真正失效的引用。
    val customConfig = s.customYamlEnabled || s.useCustomYaml
    val acceptedRefs = buildSet {
        s.nodes.forEach { node ->
            add(node.id)
            if (node.name.isNotBlank()) add(node.name)
        }
        s.groups.forEach { group ->
            add(group.id)
            if (group.name.isNotBlank()) add(group.name)
        }
    }

    // 策略组成员去重；自定义配置只去重不清理，内置配置清理失效引用（至少保留 direct）
    val cleanedGroups = s.groups.map { g ->
        val cleaned = if (customConfig) {
            g.items.distinct()
        } else {
            g.items.filter { it in acceptedRefs }.distinct()
        }.ifEmpty { listOf("direct") }
        if (cleaned != g.items) g.copy(items = cleaned) else g
    }
    if (cleanedGroups != s.groups) s = s.copy(groups = cleanedGroups)

    // CFG-26：选中项不得被 normalize 误清。救回同步前，退化组在持久化状态里可能仍是
    // DIRECT-only，而 groupSelections 里已是用户 / 内核选中的真实节点名；若按当前
    // group.items 清理，真实选中会被清掉、界面回落 DIRECT。自定义配置下只丢空白
    // 键值（档案切换时不在当前组的选中也保留，切回恢复）；内置配置下保留组内成员、
    // 节点 / 组 id 与 name 及内置策略名，只清理真正失效的引用。
    val builtinPolicies = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL", "direct", "reject")
    val itemsByGroupId = s.groups.associate { it.id to it.items.toSet() }
    val cleanedSelections = s.groupSelections.filter { (groupId, pick) ->
        groupId.isNotBlank() && pick.isNotBlank() && (
            customConfig ||
                pick in acceptedRefs ||
                pick in builtinPolicies ||
                itemsByGroupId[groupId]?.contains(pick) == true
            )
    }
    if (cleanedSelections != s.groupSelections) s = s.copy(groupSelections = cleanedSelections)

    val fallbackGroupId = s.groups.firstOrNull()?.id ?: "direct"
    val cleanedRules = s.rules.map { r ->
        if (!customConfig && r.action == "proxy" && r.target !in acceptedRefs) {
            r.copy(target = fallbackGroupId)
        } else r
    }
    if (cleanedRules != s.rules) s = s.copy(rules = cleanedRules)
    return s
}
