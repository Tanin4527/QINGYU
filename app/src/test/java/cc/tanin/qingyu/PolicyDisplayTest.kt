package cc.tanin.qingyu

import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.policy.PolicyDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.13 策略展示层纯逻辑单测：resolveEffectiveTarget（嵌套穿透 / 防环 / 最大 6 层 /
 * 内部 provider 占位过滤）、成员友好文案、groupHint 引导文案、内置核心策略判定。
 */
class PolicyDisplayTest {

    private fun grp(
        id: String,
        name: String = id,
        type: String = "select",
        items: List<String> = emptyList(),
        useProviders: List<String> = emptyList(),
        filter: String = "",
    ) = ProxyGroup(id = id, name = name, type = type, items = items, useProviders = useProviders, filter = filter)

    private fun index(groups: List<ProxyGroup>): Map<String, ProxyGroup> {
        val m = HashMap<String, ProxyGroup>()
        groups.forEach { g ->
            m[g.id] = g
            if (g.name.isNotBlank()) m.putIfAbsent(g.name, g)
        }
        return m
    }

    // ============================================================ 直接选中 / 单层嵌套

    @Test
    fun directNodeSelectionShowsNodeLabel() {
        val g = grp("hk", items = listOf("hk03", "hk01"))
        val labels = mapOf("hk" to "香港节点", "hk03" to "🇭🇰 Hong Kong 03", "hk01" to "🇭🇰 Hong Kong 01")
        val r = PolicyDisplay.resolveEffectiveTarget(g, index(listOf(g)), mapOf("hk" to "hk03"), labels)
        assertEquals("🇭🇰 Hong Kong 03", r.display)
        assertEquals("hk03", r.leafId)
        assertEquals(listOf("hk03"), r.chain)
        assertFalse(r.unresolved)
        assertFalse(r.cycle)
        assertFalse(r.truncated)
    }

    @Test
    fun selectionStoredAsNodeIdMatchesItemsStoredAsNodeName() {
        // POL-52：groupSelections 存 node.id，ProfileUiSync 展开的 group.items 存 node.name。
        // 折叠摘要必须显示真正选中的节点，而不是回落到第一个成员。
        val g = grp("hk", name = "香港节点", items = listOf("🇭🇰 Hong Kong 01", "🇭🇰 Hong Kong 03"))
        val labels = mapOf(
            "hk" to "香港节点",
            "sub_100001" to "🇭🇰 Hong Kong 01",
            "sub_100003" to "🇭🇰 Hong Kong 03",
        )
        val r = PolicyDisplay.resolveEffectiveTarget(g, index(listOf(g)), mapOf("hk" to "sub_100003"), labels)
        assertEquals("🇭🇰 Hong Kong 03", r.display)
        // leafId 保持 node.id，调用方才能按 id 查延迟
        assertEquals("sub_100003", r.leafId)
        assertEquals(listOf("sub_100003"), r.chain)
        assertFalse(r.unresolved)
    }

    @Test
    fun nestedSelectionStoredAsNodeIdMatchesItemsStoredAsNodeName() {
        val main = grp("main", name = "节点选择", items = listOf("hk", "DIRECT"))
        val hk = grp("hk", name = "香港节点", type = "url-test", items = listOf("🇭🇰 Hong Kong 01", "🇭🇰 Hong Kong 03"))
        val groups = listOf(main, hk)
        val labels = mapOf(
            "main" to "节点选择", "hk" to "香港节点",
            "sub_100001" to "🇭🇰 Hong Kong 01",
            "sub_100003" to "🇭🇰 Hong Kong 03",
        )
        val sel = mapOf("main" to "hk", "hk" to "sub_100003")
        val r = PolicyDisplay.resolveEffectiveTarget(main, index(groups), sel, labels)
        assertEquals("香港节点 → 🇭🇰 Hong Kong 03", r.display)
        assertEquals("sub_100003", r.leafId)
        assertEquals(listOf("hk", "sub_100003"), r.chain)
        assertFalse(r.unresolved)
    }

    @Test
    fun nodeIdSelectionOutsideGroupStillFallsBackToFirstMember() {
        // id 能映射出名字、但该节点已不在组内（或根本没有 label）时仍视为失效选择
        val g = grp("hk", name = "香港节点", items = listOf("🇭🇰 Hong Kong 01", "🇭🇰 Hong Kong 03"))
        val labels = mapOf(
            "hk" to "香港节点",
            "sub_100001" to "🇭🇰 Hong Kong 01",
            "sub_100003" to "🇭🇰 Hong Kong 03",
            "sub_200001" to "🇯🇵 Tokyo 01",
        )
        val outside = PolicyDisplay.resolveEffectiveTarget(g, index(listOf(g)), mapOf("hk" to "sub_200001"), labels)
        assertEquals("🇭🇰 Hong Kong 01", outside.display)
        val unknown = PolicyDisplay.resolveEffectiveTarget(g, index(listOf(g)), mapOf("hk" to "sub_999999"), labels)
        assertEquals("🇭🇰 Hong Kong 01", unknown.display)
    }

    @Test
    fun singleLevelNestedGroupPenetratesToRealNode() {
        val main = grp("main", name = "节点选择", items = listOf("hk", "direct"))
        val hk = grp("hk", name = "香港节点", type = "url-test", items = listOf("hk03", "hk01"))
        val groups = listOf(main, hk)
        val labels = mapOf(
            "main" to "节点选择", "hk" to "香港节点",
            "hk03" to "🇭🇰 Hong Kong 03", "hk01" to "🇭🇰 Hong Kong 01",
            "direct" to "DIRECT 直连",
        )
        val sel = mapOf("main" to "hk", "hk" to "hk03")
        val r = PolicyDisplay.resolveEffectiveTarget(main, index(groups), sel, labels)
        assertEquals("香港节点 → 🇭🇰 Hong Kong 03", r.display)
        assertEquals("hk03", r.leafId)
        assertEquals(listOf("hk", "hk03"), r.chain)
        assertFalse(r.unresolved)
        assertFalse(r.cycle)

        // 摘要行示例：当前：香港节点 → 🇭🇰 Hong Kong 03
        assertEquals("当前：香港节点 → 🇭🇰 Hong Kong 03", "当前：${r.display}")
    }

    @Test
    fun multiLevelNestedGroupPenetratesAllTheWay() {
        val a = grp("a", name = "A组", items = listOf("b"))
        val b = grp("b", name = "B组", items = listOf("c"))
        val c = grp("c", name = "C组", items = listOf("leaf", "other"))
        val groups = listOf(a, b, c)
        val labels = mapOf("a" to "A组", "b" to "B组", "c" to "C组", "leaf" to "末端节点", "other" to "其他")
        val sel = mapOf("a" to "b", "b" to "c", "c" to "leaf")
        val r = PolicyDisplay.resolveEffectiveTarget(a, index(groups), sel, labels)
        assertEquals("B组 → C组 → 末端节点", r.display)
        assertEquals("leaf", r.leafId)
        assertEquals(listOf("b", "c", "leaf"), r.chain)
        assertFalse(r.unresolved)
    }

    @Test
    fun nestedGroupByIdAndByNameKeysBothResolve() {
        // 组 id 与 name 不同的内置形态（main.id = "proxy"，items 用 id "auto"）
        val main = grp("proxy", name = "节点选择", items = listOf("auto"))
        val auto = grp("auto", name = "自动优选", type = "url-test", items = listOf("hk1"))
        val groups = listOf(main, auto)
        val labels = mapOf("proxy" to "节点选择", "auto" to "自动优选", "hk1" to "香港-IEPL-01")
        val r = PolicyDisplay.resolveEffectiveTarget(main, index(groups), mapOf("proxy" to "auto", "auto" to "hk1"), labels)
        assertEquals("自动优选 → 香港-IEPL-01", r.display)
        assertEquals("hk1", r.leafId)
    }

    // ============================================================ 防环 / 最大层数

    @Test
    fun cycleIsDetectedAndStops() {
        val a = grp("a", name = "A组", items = listOf("b"))
        val b = grp("b", name = "B组", items = listOf("a"))
        val groups = listOf(a, b)
        val labels = mapOf("a" to "A组", "b" to "B组")
        val sel = mapOf("a" to "b", "b" to "a")
        val r = PolicyDisplay.resolveEffectiveTarget(a, index(groups), sel, labels)
        assertTrue(r.cycle)
        assertTrue(r.display.contains(PolicyDisplay.CYCLE_LABEL))
        assertEquals("B组 → 循环引用", r.display)
        assertNull(r.leafId)
        assertTrue(r.chain.size <= PolicyDisplay.MAX_DEPTH)
    }

    @Test
    fun selfCycleIsDetected() {
        val a = grp("a", name = "A组", items = listOf("a"))
        val r = PolicyDisplay.resolveEffectiveTarget(a, index(listOf(a)), mapOf("a" to "a"), mapOf("a" to "A组"))
        assertTrue(r.cycle)
        assertEquals(PolicyDisplay.CYCLE_LABEL, r.display)
    }

    @Test
    fun deepNestingIsCappedAtSixLayers() {
        // 8 层嵌套：A → B → C → D → E → F → G → H → leaf（应被 maxDepth = 6 截断）
        val names = listOf("A", "B", "C", "D", "E", "F", "G", "H")
        val groups = names.mapIndexed { i, n ->
            val next = if (i < names.lastIndex) names[i + 1] else "leaf"
            grp(n, name = "${n}组", items = listOf(next))
        }
        val labels = HashMap<String, String>()
        groups.forEach { labels[it.id] = it.name }
        labels["leaf"] = "末端节点"
        val sel = HashMap<String, String>()
        names.forEachIndexed { i, n -> sel[n] = if (i < names.lastIndex) names[i + 1] else "leaf" }
        val r = PolicyDisplay.resolveEffectiveTarget(groups.first(), index(groups), sel, labels)
        assertTrue(r.truncated)
        assertTrue(r.display.endsWith(PolicyDisplay.TRUNCATED_LABEL))
        assertEquals(PolicyDisplay.MAX_DEPTH, r.chain.size)
        assertNull(r.leafId)
    }

    // ============================================================ 内部 provider 占位过滤

    @Test
    fun internalPlaceholderIsNeverShownRaw() {
        val g = grp(
            "hk", name = "香港节点", type = "url-test",
            items = listOf("qingyu-sub-kitty"),
            useProviders = listOf("qingyu-sub-kitty"),
            filter = "(?i)香港",
        )
        val labels = mapOf("hk" to "香港节点", "qingyu-sub-kitty" to "qingyu-sub-kitty")
        val r = PolicyDisplay.resolveEffectiveTarget(g, index(listOf(g)), mapOf("hk" to "qingyu-sub-kitty"), labels)
        assertTrue(r.unresolved)
        assertEquals("无匹配节点", r.display)
        assertFalse(r.display.contains("qingyu-sub"))
        assertNull(r.leafId)
    }

    @Test
    fun nestedGroupWithUnmatchedPlaceholderShowsUnmatched() {
        val main = grp("main", name = "节点选择", items = listOf("hk"))
        val hk = grp(
            "hk", name = "香港节点", type = "url-test",
            items = listOf("qingyu-sub-kitty"), useProviders = listOf("qingyu-sub-kitty"),
        )
        val groups = listOf(main, hk)
        val labels = mapOf("main" to "节点选择", "hk" to "香港节点", "qingyu-sub-kitty" to "qingyu-sub-kitty")
        val sel = mapOf("main" to "hk", "hk" to "qingyu-sub-kitty")
        val r = PolicyDisplay.resolveEffectiveTarget(main, index(groups), sel, labels)
        assertTrue(r.unresolved)
        assertEquals("香港节点 → 无匹配节点", r.display)
        assertFalse(r.display.contains("qingyu-sub"))
    }

    @Test
    fun useProvidersNameIsAlsoTreatedAsPlaceholder() {
        // 非 qingyu-sub-* 前缀、但命中组 useProviders 的 provider 名（如 ikelee_1）同样是内部占位名
        val g = grp(
            "hk", name = "香港节点", type = "url-test",
            items = listOf("ikelee_1"), useProviders = listOf("ikelee_1", PolicyDisplay.PROVIDER_PREFIX + "kitty"),
        )
        assertTrue(PolicyDisplay.isInternalProviderPlaceholder("ikelee_1", g))
        assertTrue(PolicyDisplay.isInternalProviderPlaceholder("qingyu-sub-kitty", g))
        assertFalse(PolicyDisplay.isInternalProviderPlaceholder("DIRECT", g))
        // 内部标记（__qingyu_*）不是 provider 名
        val marked = grp("m", items = listOf("foo"), useProviders = listOf("__qingyu_include_all__"))
        assertFalse(PolicyDisplay.isInternalProviderPlaceholder("foo", marked))
        // 成员友好文案
        assertEquals(PolicyDisplay.SUB_FILTER_EMPTY, PolicyDisplay.memberLabel("ikelee_1", g, mapOf("ikelee_1" to "ikelee_1")))
        assertEquals("真实节点", PolicyDisplay.memberLabel("n1", g, mapOf("n1" to "真实节点")))
    }

    @Test
    fun allMembersPlaceholderDetectsWholeGroup() {
        val only = grp("hk", items = listOf("qingyu-sub-kitty"), useProviders = listOf("qingyu-sub-kitty"))
        val mixed = grp("m", items = listOf("qingyu-sub-kitty", "DIRECT"), useProviders = listOf("qingyu-sub-kitty"))
        val empty = grp("e", items = emptyList())
        assertTrue(PolicyDisplay.allMembersPlaceholder(only))
        assertFalse(PolicyDisplay.allMembersPlaceholder(mixed))
        assertFalse(PolicyDisplay.allMembersPlaceholder(empty))
        assertEquals(PolicyDisplay.UNMATCHED_DETAIL, "无匹配节点（未命中筛选条件）")
    }

    @Test
    fun emptyGroupSelectionResolvesUnmatched() {
        val g = grp("empty", name = "空组", items = emptyList())
        val r = PolicyDisplay.resolveEffectiveTarget(g, index(listOf(g)), emptyMap(), mapOf("empty" to "空组"))
        assertTrue(r.unresolved)
        assertEquals("无匹配节点", r.display)
    }

    // ============================================================ 策略组引导文案

    @Test
    fun groupHintMatchesEachType() {
        assertEquals("自动测速优选最低延迟节点（以下为组内候选）", PolicyDisplay.groupHint("url-test"))
        assertEquals("按顺序自动故障切换（前者不可用时切换）", PolicyDisplay.groupHint("fallback"))
        assertEquals("按策略自动负载均衡分发", PolicyDisplay.groupHint("load-balance"))
        assertEquals("选择成员（点一下切换）", PolicyDisplay.groupHint("select"))
        assertEquals("成员列表", PolicyDisplay.groupHint("relay"))
        assertEquals("成员列表", PolicyDisplay.groupHint(""))
        // 大小写 / 空白容错
        assertEquals("自动测速优选最低延迟节点（以下为组内候选）", PolicyDisplay.groupHint(" URL-TEST "))
    }

    // ============================================================ 可用策略内置项收敛

    @Test
    fun coreBuiltinPoliciesAreDistinguishedFromCompatVariants() {
        for (n in listOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")) {
            assertTrue(n, PolicyDisplay.isCoreBuiltinPolicy(n))
        }
        for (n in listOf(
            "REJECT-NO-DROP", "REJECT-IMG", "REJECT-IMG-NO-DROP", "REJECT-VIDEO", "REJECT-VIDEO-NO-DROP",
            "REJECT-DICT", "REJECT-DICT-NO-DROP", "REJECT-ARRAY", "REJECT-ARRAY-NO-DROP",
        )) {
            assertFalse(n, PolicyDisplay.isCoreBuiltinPolicy(n))
        }
        assertEquals("mihomo 兼容映射，实际按 REJECT 处理", PolicyDisplay.COMPAT_BUILTIN_NOTE)
    }
}
