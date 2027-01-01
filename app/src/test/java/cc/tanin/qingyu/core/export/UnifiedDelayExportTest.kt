package cc.tanin.qingyu.core.export

import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.GeneralConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FIX-180：统一延迟（unified-delay）四件套——Model 默认值 / 旧存档兼容 / YAML 导出。
 * UI 开关绑定 draft.unifiedDelay 并经 onSave 持久化（GeneralScreen），此处锁数据面。
 */
class UnifiedDelayExportTest {

    @Test
    fun unifiedDelay_defaultsTrueAndOldJsonMissingFieldFallsBackTrue() {
        assertTrue(GeneralConfig().unifiedDelay)
        val json = Json { ignoreUnknownKeys = true }
        // 旧存档 JSON 没有 unifiedDelay 字段：回落默认 true，不崩、不被关掉
        val old = json.decodeFromString(GeneralConfig.serializer(), """{"wifiHttpPort":7222}""")
        assertTrue(old.unifiedDelay)
        // 已显式保存的 true/false 按原值保留，不被新默认值覆盖
        val on = json.decodeFromString(GeneralConfig.serializer(), """{"unifiedDelay":true}""")
        assertTrue(on.unifiedDelay)
        val off = json.decodeFromString(GeneralConfig.serializer(), """{"unifiedDelay":false}""")
        assertFalse(off.unifiedDelay)
    }

    @Test
    fun export_emitsTopLevelUnifiedDelayMatchingSwitch() {
        val state = AppState()
        val onYaml = YamlExporter.buildYaml(
            state.copy(general = state.general.copy(unifiedDelay = true))
        )
        assertEquals(
            1,
            onYaml.lines().count { it == "unified-delay: true" },
        )
        assertFalse(onYaml.lines().any { it == "unified-delay: false" })

        val offYaml = YamlExporter.buildYaml(
            state.copy(general = state.general.copy(unifiedDelay = false))
        )
        assertEquals(
            1,
            offYaml.lines().count { it == "unified-delay: false" },
        )
        assertFalse(offYaml.lines().any { it == "unified-delay: true" })
    }

    @Test
    fun export_defaultStateEmitsUnifiedDelayTrue() {
        val yaml = YamlExporter.buildYaml(AppState())
        assertTrue(yaml.lines().any { it == "unified-delay: true" })
    }
}
