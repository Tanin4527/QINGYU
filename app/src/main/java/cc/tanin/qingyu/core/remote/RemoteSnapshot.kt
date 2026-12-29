package cc.tanin.qingyu.core.remote

import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoConnection
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.RuntimeGuardrails
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.ProxyGroup
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 组装 [POST <relayUrl>/v1/device/heartbeat] 的脱敏快照。
 *
 * 字段：appVersion / runMode / mihomoRunning / mihomoVersion / mode / traffic / activeConnectionsCount /
 * connections（仅 host·network·rule·rulePayload·chains·速率，不含 id / 进程 / 凭据）/ groups（name·type·now）/
 * daemonInstalled / diagLogs（最新 100 条脱敏日志）/ deviceId（v0.3.16 可选，多机隔离）。
 */
object RemoteSnapshot {

    fun sanitizedLogs(limit: Int = 100): List<String> = RemoteSanitizer.sanitizeLogs(DiagLog.lines.value, limit)

    fun build(state: AppState, nowMap: Map<String, String>? = null, deviceId: String? = null): JsonObject {
        val traffic = MihomoRuntime.traffic.value
        val conns = MihomoRuntime.connections.value
        val logs = sanitizedLogs(100)
        return buildJsonObject {
            put("source", "app")
            put("appVersion", Defaults.APP_VERSION)
            // v0.3.16 · DEV-49：多机隔离用的稳定 deviceId；旧版中继忽略未知字段，旧调用方不传则不写入
            if (!deviceId.isNullOrBlank()) put("deviceId", deviceId)
            put("runMode", state.runMode.storageKey)
            put("connected", state.connected && MihomoRuntime.running.value)
            put("mihomoRunning", MihomoRuntime.running.value)
            // v0.3.2 诚实版本：mihomoVersion = 二进制 /version 自报（未运行为空）；内置资产标签单独给出
            put("mihomoVersion", MihomoRuntime.version.value)
            put("mihomoVersionDisplay", RuntimeGuardrails.versionDisplay(MihomoRuntime.version.value, MihomoRuntime.BUNDLED_CORE_VERSION))
            put("bundledAssetTag", MihomoRuntime.BUNDLED_CORE_VERSION)
            put("mode", state.mode)
            put("traffic", buildJsonObject {
                put("up", traffic.upBytesPerSec)
                put("down", traffic.downBytesPerSec)
                put("memory", traffic.memoryBytes)
            })
            put("activeConnectionsCount", conns.connections.size)
            put("connections", buildJsonArray {
                conns.connections.take(100).forEach { c -> add(connectionJson(c)) }
            })
            put("groups", buildJsonArray {
                state.groups.forEach { g -> add(groupJson(state, g, nowMap)) }
            })
            put("remoteEnabled", state.remoteEnabled)
            put("daemonInstalled", state.remoteDaemonInstalled)
            put("diagLogs", buildJsonArray { logs.forEach { add(it) } })
        }
    }

    private fun connectionJson(c: MihomoConnection): JsonObject = buildJsonObject {
        put("host", c.host)
        put("network", c.network)
        put("type", c.type)
        put("rule", c.rule)
        put("rulePayload", RemoteSanitizer.redactText(c.rulePayload))
        put("chains", buildJsonArray { c.chains.forEach { add(it) } })
        put("upload", c.upload)
        put("download", c.download)
    }

    private fun groupJson(state: AppState, g: ProxyGroup, nowMap: Map<String, String>?): JsonObject = buildJsonObject {
        put("name", g.name)
        put("type", g.type)
        put("now", nowMap?.get(g.name)?.takeIf { it.isNotBlank() } ?: currentMemberLabel(state, g))
    }

    /** 策略组当前选中成员的显示名（与 ViewModel.selectedItemId 相同的回落规则）。 */
    fun currentMemberLabel(state: AppState, group: ProxyGroup): String {
        val sel = selectedItemId(state, group)
        return YamlExporter.groupItemLabel(state, sel)
    }

    fun selectedItemId(state: AppState, group: ProxyGroup): String {
        val sel = state.groupSelections[group.id]
        if (sel != null && (group.items.contains(sel) || state.groups.any { it.id == sel } || state.nodes.any { it.id == sel })) {
            return sel
        }
        return group.items.firstOrNull() ?: "direct"
    }
}
