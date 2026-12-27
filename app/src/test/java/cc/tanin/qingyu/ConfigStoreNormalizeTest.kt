package cc.tanin.qingyu

import cc.tanin.qingyu.core.data.normalizeAppState
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.RuleItem
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * H-06：ConfigStore.normalize() 不能清空配置档案同步来的策略组成员。
 *
 * 同步来的成员 / 规则目标是真实节点显示名、provider 名、嵌套组名，
 * 不是内置配置的 id；自定义配置下只去重，内置配置下才清理失效引用。
 */
class ConfigStoreNormalizeTest {

    @Test
    fun customConfigKeepsSyncedMembersAndRuleTargets() {
        val state = AppState(
            nodes = listOf(
                NodeItem(id = "hk1", name = "🇭🇰 香港 01 | IEPL"),
                NodeItem(id = "direct", name = "DIRECT 直连", builtin = true, policy = "DIRECT"),
            ),
            groups = listOf(
                ProxyGroup(
                    id = "🚀 节点选择",
                    name = "🚀 节点选择",
                    items = listOf(
                        "♻️ 自动选择",
                        "🇭🇰 香港 01 | IEPL",
                        "iKeLee",
                        "DIRECT",
                        "🇭🇰 香港 01 | IEPL",
                    ),
                ),
                ProxyGroup(
                    id = "🇭🇰 香港节点",
                    name = "🇭🇰 香港节点",
                    items = listOf("iKeLee"),
                    filter = "(?i)(HK|香港)",
                ),
            ),
            rules = listOf(
                RuleItem(
                    id = "ai",
                    pattern = "openai.com",
                    action = "proxy",
                    target = "🤖 AI 服务",
                ),
                RuleItem(
                    id = "provider-rule",
                    pattern = "example.com",
                    action = "proxy",
                    target = "iKeLee",
                ),
            ),
            useCustomYaml = true,
        )

        val normalized = normalizeAppState(state)

        assertEquals(
            listOf("♻️ 自动选择", "🇭🇰 香港 01 | IEPL", "iKeLee", "DIRECT"),
            normalized.groups[0].items,
        )
        assertEquals(listOf("iKeLee"), normalized.groups[1].items)
        assertEquals("🤖 AI 服务", normalized.rules[0].target)
        assertEquals("iKeLee", normalized.rules[1].target)
    }

    @Test
    fun customConfigEmptyGroupFallsBackToDirect() {
        val state = AppState(
            nodes = emptyList(),
            groups = listOf(ProxyGroup(id = "empty", name = "空组", items = emptyList())),
            rules = emptyList(),
            useCustomYaml = true,
        )

        val normalized = normalizeAppState(state)

        assertEquals(listOf("direct"), normalized.groups.single().items)
    }

    @Test
    fun builtinConfigAcceptsNodeAndGroupIdsAndNames() {
        val state = AppState(
            nodes = listOf(
                NodeItem(id = "hk1", name = "香港-IEPL-01"),
                NodeItem(id = "direct", name = "DIRECT 直连", builtin = true, policy = "DIRECT"),
            ),
            groups = listOf(
                ProxyGroup(id = "proxy", name = "节点选择", items = listOf("auto", "自动优选")),
                ProxyGroup(
                    id = "auto",
                    name = "自动优选",
                    type = "url-test",
                    items = listOf("hk1", "香港-IEPL-01", "hk1", "已删除节点", "direct"),
                ),
            ),
            rules = listOf(
                RuleItem(id = "by-group-name", pattern = "a.com", action = "proxy", target = "节点选择"),
                RuleItem(id = "by-node-name", pattern = "b.com", action = "proxy", target = "香港-IEPL-01"),
                RuleItem(id = "by-group-id", pattern = "c.com", action = "proxy", target = "auto"),
            ),
            useCustomYaml = false,
        )

        val normalized = normalizeAppState(state)

        assertEquals(listOf("auto", "自动优选"), normalized.groups[0].items)
        assertEquals(listOf("hk1", "香港-IEPL-01", "direct"), normalized.groups[1].items)
        assertEquals(listOf("节点选择", "香港-IEPL-01", "auto"), normalized.rules.map { it.target })
    }

    @Test
    fun builtinConfigStillCleansStaleRefsAndFallsBack() {
        val state = AppState(
            nodes = listOf(
                NodeItem(id = "hk1", name = "香港-IEPL-01"),
            ),
            groups = listOf(
                ProxyGroup(id = "proxy", name = "节点选择", items = listOf("gone-1", "gone-2")),
                ProxyGroup(id = "auto", name = "自动优选", type = "url-test", items = emptyList()),
            ),
            rules = listOf(
                RuleItem(id = "stale", pattern = "a.com", action = "proxy", target = "已删除组"),
                RuleItem(id = "direct-rule", pattern = "b.com", action = "direct", target = "direct"),
                RuleItem(id = "reject-rule", pattern = "c.com", action = "reject", target = "REJECT"),
            ),
            useCustomYaml = false,
        )

        val normalized = normalizeAppState(state)

        assertEquals(listOf("direct"), normalized.groups[0].items)
        assertEquals(listOf("direct"), normalized.groups[1].items)
        // 失效的 proxy 目标回落到第一个策略组；direct / reject 目标不被改写
        assertEquals("proxy", normalized.rules[0].target)
        assertEquals("direct", normalized.rules[1].target)
        assertEquals("REJECT", normalized.rules[2].target)
    }

    @Test
    fun builtinDefaultStateGroupsAndRulesAreUnchanged() {
        val state = AppState()

        val normalized = normalizeAppState(state)

        assertEquals(state.groups, normalized.groups)
        assertEquals(state.rules, normalized.rules)
        assertEquals(state.nodes, normalized.nodes)
    }
}
