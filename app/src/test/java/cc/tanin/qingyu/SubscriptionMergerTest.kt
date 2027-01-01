package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.ConfigAudit
import cc.tanin.qingyu.core.engine.ProfileCandidate
import cc.tanin.qingyu.core.engine.RuntimeGuardrails
import cc.tanin.qingyu.core.engine.SubscriptionMerger
import cc.tanin.qingyu.core.loon.LoonConfConverter
import cc.tanin.qingyu.core.loon.UriParser
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.SubItem
import cc.tanin.qingyu.core.parser.ResourceKind
import cc.tanin.qingyu.core.parser.UniversalResourceParser
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.4 单元测试：
 * - 机场提示信息假节点识别与过滤（剩余流量：114.53 GB / 距离下次重置剩余：24 天 / 到期 / 官网 / Traffic / Expire ...）；
 * - 地区代码猜测不再把流量单位 GB 当英国、不把 URL/update/Russia 误判为国家；
 * - preflightDecision 不再误拦带 proxy-providers 的正经配置壳；
 * - Loon 式「配置壳 iKeLee.lcf + 订阅池 Kitty」自动合体：并入真实节点、挂载订阅源、保留策略组与规则；
 * - 诚实测速提示永远命名「实际加载的档案」，不会出现「当前内核加载的是 Kitty，请切换到 Kitty」这种自相矛盾。
 */
class SubscriptionMergerTest {

    // ============================================================ 假节点 / 地区代码

    @Test fun fakeInfoNodeNamesAreDetected() {
        val fakes = listOf(
            "剩余流量：114.53 GB",
            "距离下次重置剩余：24 天",
            "套餐到期：2028-05-24",
            "到期时间：2028-05-24",
            "官网：kitty-air.example.com",
            "官方群组：t.me/example",
            "更新订阅：https://example.com",
            "Traffic: 114.53 GB",
            "Expire: 2028-05-24",
            "Reset: 24 days",
            "Website: example.com",
            "剩余：53.2 GB",
        )
        for (name in fakes) {
            assertTrue("应识别为假节点：$name", UniversalResourceParser.isFakeInfoNodeName(name))
        }
        val reals = listOf(
            "🇭🇰 香港 01",
            "🇯🇵 日本东京 IEPL-02",
            "US-LA-03",
            "新加坡-BGP-01",
            "VIP 优化线路 04",
            "Hysteria2 专线 05",
        )
        for (name in reals) {
            assertFalse("不应误判真实节点：$name", UniversalResourceParser.isFakeInfoNodeName(name))
        }
    }

    @Test fun guessCodeDoesNotTreatTrafficUnitsOrEnglishWordsAsCountries() {
        // 「114.53 GB」的 GB 是流量单位，不是英国
        assertEquals("UR", UriParser.guessCode("剩余流量：114.53 GB"))
        assertEquals("UR", UriParser.guessCode("距离下次重置剩余：24 天"))
        assertEquals("UR", UriParser.guessCode("URL 更新"))
        assertEquals("UR", UriParser.guessCode("update node 01"))
        assertEquals("UR", UriParser.guessCode("in it no at"))
        // 真实地区仍能正确识别
        assertEquals("GB", UriParser.guessCode("英国 伦敦 01"))
        assertEquals("GB", UriParser.guessCode("GB-London-01"))
        assertEquals("HK", UriParser.guessCode("🇭🇰 香港 01"))
        assertEquals("US", UriParser.guessCode("US 01"))
        assertEquals("US", UriParser.guessCode("us01"))
        assertEquals("RU", UriParser.guessCode("Russia 01"))
        assertEquals("JP", UriParser.guessCode("日本 东京 02"))
    }

    @Test fun parserFiltersFakeNodesFromBase64Subscription() {
        fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))
        val uuid = "11111111-2222-3333-4444-555555555555"
        val lines = listOf(
            "vless://$uuid@us1.oh-node.com:443?encryption=none&security=tls&sni=us1.oh-node.com#%F0%9F%87%AD%F0%9F%87%B0%20%E9%A6%99%E6%B8%AF%2001", // 🇭🇰 香港 01
            "vless://$uuid@us1.oh-node.com:443?encryption=none&security=tls&sni=us1.oh-node.com#%E5%89%A9%E4%BD%99%E6%B5%81%E9%87%8F%EF%BC%9A114.53%20GB",
            "vless://$uuid@us1.oh-node.com:443?encryption=none&security=tls&sni=us1.oh-node.com#%E8%B7%9D%E7%A6%BB%E4%B8%8B%E6%AC%A1%E9%87%8D%E7%BD%AE%E5%89%A9%E4%BD%99%EF%BC%9A24%20%E5%A4%A9",
            "vless://$uuid@us1.oh-node.com:443?encryption=none&security=tls&sni=us1.oh-node.com#%E6%97%A5%E6%9C%AC%20%E4%B8%9C%E4%BA%AC%2002",
        ).joinToString("\n")
        val parsed = UniversalResourceParser.detect(b64(lines), "kitty")
        assertEquals(ResourceKind.V2RAY_BASE64, parsed.kind)
        assertEquals(2, parsed.proxies.size)
        assertEquals(2, parsed.fakeInfoNodes.size)
        assertTrue(parsed.fakeInfoNodes.any { it.contains("剩余流量") })
        assertTrue(parsed.fakeInfoNodes.any { it.contains("距离下次重置") })
        assertTrue(parsed.proxies.none { it.name.contains("剩余流量") || it.name.contains("重置") })
        val nodes = UniversalResourceParser.toNodeItems(parsed)
        assertEquals(2, nodes.size)
        assertEquals("HK", nodes[0].code)
        assertEquals("JP", nodes[1].code)
        // 被过滤的假节点记入 skippedProxies 并注明原因
        assertTrue(parsed.skippedProxies.any { it.contains("机场提示信息") })
    }

    // ============================================================ 预检：带 proxy-providers 的配置壳放行

    @Test fun preflightDoesNotBlockProviderShellProfile() {
        val shell = RuntimeGuardrails.auditConfig(shellYaml(3))
        assertEquals(2, shell.proxyCount)
        assertEquals(3, shell.providerCount)
        val kitty = ProfileCandidate("p_kitty", "Kitty", RuntimeGuardrails.auditConfig(kittyPoolYaml()))
        // 旧版会误拦为 few（2 个节点）；v0.3.4 必须放行
        assertNull(RuntimeGuardrails.preflightDecision("Loon_Auto_Select_Config_By_iKeLee.lcf", shell, listOf(kitty)))
        assertNull(RuntimeGuardrails.preflightDecision("Loon_Auto_Select_Config_By_iKeLee.lcf", shell, listOf(kitty), hasSubscriptionPool = true))
        // 0 本地节点只有 provider 也放行
        val providerOnly = ConfigAudit(proxyCount = 0, providerCount = 2)
        assertNull(RuntimeGuardrails.preflightDecision("纯订阅壳", providerOnly, listOf(kitty)))
        // 真正空的配置仍然拦截
        assertNotNull(RuntimeGuardrails.preflightDecision("空配置", ConfigAudit(), listOf(kitty)))
    }

    // ============================================================ 配置壳 + 订阅池自动合体

    @Test fun mergeInjectsSubscriptionNodesAndProviderIntoShellKeepingGroupsAndRules() {
        val shell = shellYaml(3)
        val subNodes = kittyNodes(32) // 含 2 个假节点 → 真实 30 个
        assertEquals(32, subNodes.size)
        val res = SubscriptionMerger.merge(
            shellYaml = shell,
            profileName = "Loon_Auto_Select_Config_By_iKeLee.lcf",
            subName = "Kitty",
            subUrl = "https://m1.tohno-0.top/oosaka/d79313e64caa",
            subNodes = subNodes,
        )
        assertTrue(res.merged)
        assertEquals("Kitty", res.subName)
        assertEquals(30, res.mergedNodeNames.size)
        assertEquals(2, res.skippedFakeCount)
        assertTrue(res.providerAttached)
        assertEquals("qingyu-sub-kitty", res.providerKey)
        // 9 个 use:+filter: 过滤组都挂上了合成订阅源
        assertEquals(9, res.groupsUpdated)
        assertTrue(res.logLine.contains("已将订阅「Kitty」真实节点（30 个）并入配置档案「Loon_Auto_Select_Config_By_iKeLee.lcf」运行"))

        val merged = res.yaml
        // 原模板 2 个本地节点 + 30 个真实节点 = 32；3 个原 provider + 1 个合成 provider = 4
        val audit = RuntimeGuardrails.auditConfig(merged)
        assertEquals(32, audit.proxyCount)
        assertEquals(4, audit.providerCount)
        assertEquals(0, audit.placeholderCount)
        assertTrue(audit.proxyNames.contains("HK#1"))
        assertTrue(audit.proxyNames.contains("🇭🇰 香港 01"))
        assertTrue(audit.proxyNames.contains("🇺🇸 美国 28"))
        assertFalse(audit.proxyNames.any { it.contains("剩余流量") || it.contains("距离下次重置") })

        // 订阅源写进 proxy-providers，URL 与 UA 头都在
        assertTrue(merged.contains("  qingyu-sub-kitty:\n"))
        assertTrue(merged.contains("url: \"https://m1.tohno-0.top/oosaka/d79313e64caa\""))
        assertTrue(merged.contains("path: ./providers/qingyu-sub-kitty.yaml"))

        // 9 个带 use: 的过滤组都追加了 qingyu-sub-kitty（5 个流式 + 4 个块级写法都要追加）
        val useLines = merged.split('\n').filter { Regex("^\\s+use\\s*:").containsMatchIn(it) }
        val inlineUse = useLines.filter { it.substringAfter("use:").trim().isNotEmpty() }
        assertEquals(5, inlineUse.size)
        assertTrue(inlineUse.all { it.contains("qingyu-sub-kitty") })
        assertEquals(4, merged.split('\n').count { it.trim() == "- qingyu-sub-kitty" })

        // 模板的 20 个策略组与 22 条规则保持原样
        val groupLines = merged.split('\n').count { l -> l.trim().startsWith("- name: \"") && (l.contains("节点") || l.contains("策略 ")) }
        assertEquals(20, groupLines)
        assertEquals(22, merged.split('\n').count { Regex("^\\s+-\\s+(DOMAIN|IP-CIDR|GEOIP|MATCH|GEOSITE|PROCESS|DST-PORT)").containsMatchIn(it) })

        // 幂等：对合体结果再合体一次，不再重复追加节点 / provider
        val again = SubscriptionMerger.merge(merged, "Loon_Auto_Select_Config_By_iKeLee.lcf", "Kitty", "https://m1.tohno-0.top/oosaka/d79313e64caa", subNodes)
        assertEquals(32, RuntimeGuardrails.auditConfig(again.yaml).proxyCount)
        assertEquals(4, RuntimeGuardrails.auditConfig(again.yaml).providerCount)
        assertEquals(0, again.mergedNodeNames.size)
        assertEquals(1, again.yaml.split('\n').count { it.trim() == "qingyu-sub-kitty:" })
        assertEquals(4, again.yaml.split('\n').count { it.trim() == "- qingyu-sub-kitty" })
        assertEquals(4, RuntimeGuardrails.auditConfig(again.yaml).providerCount)
    }

    @Test fun mergeSkipsNonShellProfilesSuchAsKittyItself() {
        val kitty = kittyPoolYaml()
        val res = SubscriptionMerger.merge(kitty, "Kitty", "Kitty", "https://example.invalid/sub", kittyNodes(4))
        assertFalse(res.merged)
        assertEquals(kitty, res.yaml)
        // 健康的多节点订阅档案不满足「配置壳」条件
        assertFalse(SubscriptionMerger.isShellConfig(RuntimeGuardrails.auditConfig(kitty)))
        assertTrue(SubscriptionMerger.isShellConfig(RuntimeGuardrails.auditConfig(shellYaml(1))))
        assertFalse(SubscriptionMerger.isShellConfig(ConfigAudit(proxyCount = 0, providerCount = 0)))
    }

    @Test fun mergeForStateUsesActiveSubscriptionPoolAndLogsFakeSkippedCount() {
        val state = AppState(
            nodes = kittyNodes(32),
            subs = listOf(SubItem(id = "sub_kitty", name = "Kitty", url = "https://sub.example/kitty", active = true)),
        )
        val res = SubscriptionMerger.mergeForState(shellYaml(3), state, "Loon_Auto_Select_Config_By_iKeLee.lcf")
        assertTrue(res.merged)
        assertEquals(30, res.mergedNodeNames.size)
        assertEquals(2, res.skippedFakeCount)
        assertTrue(res.logLine.contains("已将订阅「Kitty」真实节点（30 个）并入配置档案「Loon_Auto_Select_Config_By_iKeLee.lcf」运行"))
    }

    // ============================================================ 诚实测速提示文案（绝不出现 Kitty 不含 Kitty 节点）

    @Test fun testNoticeAlwaysNamesActualLoadedProfile() {
        val loaded = "Loon_Auto_Select_Config_By_iKeLee.lcf"
        val notice = RuntimeGuardrails.testBlockedNotice(loaded, 30, "Kitty")
        assertTrue(notice.contains("当前内核加载的是「$loaded」"))
        assertTrue(notice.contains("不包含这 30 个节点"))
        assertTrue(notice.contains("请先切换到「Kitty」档案"))
        assertFalse(notice.contains("加载的是「Kitty」"))

        // 建议档案与实际加载档案同名时，绝不自相矛盾（不再说「加载的是 Kitty，请切换到 Kitty」）
        val self = RuntimeGuardrails.testBlockedNotice("Kitty", 30, "Kitty")
        assertTrue(self.contains("当前内核加载的是「Kitty」"))
        assertFalse(self.contains("请先切换到「Kitty」"))
        assertTrue(self.contains("重新开启"))

        val single = RuntimeGuardrails.testBlockedNodeNotice(loaded, "🇭🇰 香港 01", "Kitty")
        assertTrue(single.contains("当前内核加载的是「$loaded」"))
        assertTrue(single.contains("「🇭🇰 香港 01」"))
        val partial = RuntimeGuardrails.testPartialNotice(loaded, 2, "「A」", " 等")
        assertTrue(partial.contains("已按当前内核「$loaded」核对"))
        assertTrue(partial.contains("2 个节点不在内核中"))
    }

    // ============================================================ v0.3.8 幂等修复：已存在的 provider 也要补挂缺失的 use: 筛选组

    @Test fun mergeReattachesExistingProviderToUseGroupsMissingIt() {
        val shell = shellYaml(3)
        val subNodes = kittyNodes(32)
        val subUrl = "https://m1.tohno-0.top/oosaka/d79313e64caa"
        val first = SubscriptionMerger.merge(shell, "Loon_Auto_Select_Config_By_iKeLee.lcf", "Kitty", subUrl, subNodes)
        assertTrue(first.providerAttached)
        assertEquals(9, first.groupsUpdated)

        // 模拟旧版 bug 留下的状态：provider 条目已在 proxy-providers 里，但所有 use: 组都漏了 qingyu-sub-kitty
        val broken = first.yaml.split('\n').mapNotNull { line ->
            when {
                line.trim() == "- qingyu-sub-kitty" -> null
                line.contains("use:") && line.contains("qingyu-sub-kitty") -> {
                    line.replace(", qingyu-sub-kitty", "").replace("qingyu-sub-kitty", "ikelee_1")
                }
                else -> line
            }
        }.joinToString("\n")
        assertEquals(1, broken.split('\n').count { it.trim() == "qingyu-sub-kitty:" })
        assertEquals(0, broken.split('\n').count { it.contains("use:") && it.contains("qingyu-sub-kitty") })
        assertEquals(0, broken.split('\n').count { it.trim() == "- qingyu-sub-kitty" })

        // 再次合体：不重复添加 provider 条目，但要把缺失的 use: 筛选组全部重新挂上
        val again = SubscriptionMerger.merge(broken, "Loon_Auto_Select_Config_By_iKeLee.lcf", "Kitty", subUrl, subNodes)
        assertTrue(again.merged)
        assertTrue(again.providerAttached)
        assertEquals(9, again.groupsUpdated)
        assertEquals("qingyu-sub-kitty", again.providerKey)
        assertTrue(again.logLine.contains("补挂"))
        assertTrue(again.logLine.contains("9 个筛选策略组"))
        assertEquals(1, again.yaml.split('\n').count { it.trim() == "qingyu-sub-kitty:" })
        assertEquals(4, RuntimeGuardrails.auditConfig(again.yaml).providerCount)
        assertEquals(5, again.yaml.split('\n').count { it.contains("use:") && it.contains("qingyu-sub-kitty") })
        assertEquals(4, again.yaml.split('\n').count { it.trim() == "- qingyu-sub-kitty" })

        // 完全健康的合体结果再合体：没有缺失组 → providerAttached / merged 均为 false，不重复挂
        val healthy = SubscriptionMerger.merge(again.yaml, "Loon_Auto_Select_Config_By_iKeLee.lcf", "Kitty", subUrl, subNodes)
        assertFalse(healthy.merged)
        assertFalse(healthy.providerAttached)
        assertEquals(0, healthy.groupsUpdated)
        assertEquals(1, healthy.yaml.split('\n').count { it.trim() == "qingyu-sub-kitty:" })
    }

    // ============================================================ MERGE-16：9 组混合写法全部挂载（真机只挂 2 组的回归）

    @Test fun mergeAttachesProviderToAllNineGroupsAcrossYamlForms() {
        // 9 个地区/全球筛选组，覆盖真机模板的混合写法：
        // 行内 use / 块级 use / 只有 filter 没有 use / 组首键不是 name / 流式组 /
        // `-` 独占一行 / 引号键 / 跨行行内数组 / use 列表项与 use 键同缩进，
        // 且 proxy-groups: 行尾带注释。旧版只认 `- name:` 打头 + 带 use 的组，只会挂上其中 2 个。
        val shell = """
            mixed-port: 7890
            mode: rule
            proxies:
              - name: "HK#1"
                type: trojan
                server: hk1.example.net
                port: 443
                password: "pw1"
              - {name: "JP#1", type: ss, server: jp1.example.net, port: 8388, cipher: aes-128-gcm, password: "pw2"}
            proxy-providers:
              ikelee_1:
                type: http
                url: "https://sub.example.invalid/1"
                path: ./providers/ikelee_1.yaml
            proxy-groups: # 筛选策略组
              - name: "香港节点"
                type: url-test
                use: ["ikelee_1"]
                filter: "(?i)香港"
              - name: "日本节点"
                type: url-test
                use:
                  - ikelee_1
                filter: "(?i)日本"
              - name: "新加坡节点"
                type: url-test
                filter: "(?i)新加坡"
                url: http://www.gstatic.com/generate_204
                interval: 300
              - type: url-test
                name: "美国节点"
                use: [ikelee_1]
                filter: "(?i)美国"
              - {name: "台湾节点", type: url-test, filter: "(?i)台湾"}
              -
                name: "韩国节点"
                type: url-test
                "use": [ikelee_1]
                filter: "(?i)韩国"
              - name: "英国节点"
                type: url-test
                use: [
                  ikelee_1,
                ]
                filter: "(?i)英国"
              - name: "德国节点"
                type: url-test
                use:
                - ikelee_1
                filter: "(?i)德国"
              - name: "全球节点"
                type: select
                proxies:
                  - "香港节点"
                  - DIRECT
                filter: ".*"
              - name: "策略"
                type: select
                proxies:
                  - "香港节点"
                  - DIRECT
            rules:
              - MATCH,策略
        """.trimIndent() + "\n"
        val res = SubscriptionMerger.merge(
            shellYaml = shell,
            profileName = "iKeLee.lcf",
            subName = "Kitty",
            subUrl = "https://sub.example.invalid/kitty",
            subNodes = kittyNodes(6),
        )
        assertTrue(res.merged)
        assertTrue(res.providerAttached)
        // 9 个筛选组全部新挂上；普通 select 组「策略」不挂
        assertEquals(9, res.groupsUpdated)
        val expectedGroups = listOf(
            "香港节点", "日本节点", "新加坡节点", "美国节点", "台湾节点",
            "韩国节点", "英国节点", "德国节点", "全球节点",
        )
        assertEquals(expectedGroups, res.attachedGroupNames)
        assertTrue(res.unattachedGroupNames.isEmpty())
        // 日志带挂载组名明细，且没有未挂载告警
        assertTrue(res.logLine.contains("9 个筛选策略组"))
        for (name in expectedGroups) {
            assertTrue("日志应包含组名：$name", res.logLine.contains(name))
        }
        assertFalse(res.logLine.contains("未挂载"))
        // 每组都真正写入了 provider：行内/补行 use 含 qingyu-sub-kitty，块级 use 有列表项
        val mergedLines = res.yaml.split('\n')
        assertEquals(
            7,
            mergedLines.count { it.contains("use") && it.contains("qingyu-sub-kitty") },
        )
        assertEquals(2, mergedLines.count { it.trim() == "- qingyu-sub-kitty" })
        // 只有 filter 的组补上了 use 行（新加坡 / 台湾流式 / 全球）
        assertTrue(res.yaml.contains("use: [qingyu-sub-kitty]"))
        assertTrue(res.yaml.contains("{use: [qingyu-sub-kitty], name: \"台湾节点\""))
        // 跨行行内数组被收拢成一行，没有残留的孤儿行
        assertTrue(res.yaml.contains("use: [ikelee_1, qingyu-sub-kitty]"))
        assertFalse(mergedLines.any { it.trim() == "ikelee_1," })

        // 幂等：再合体一次不重复挂，组数不再增加
        val again = SubscriptionMerger.merge(
            res.yaml, "iKeLee.lcf", "Kitty", "https://sub.example.invalid/kitty", kittyNodes(6),
        )
        assertEquals(0, again.groupsUpdated)
        assertTrue(again.attachedGroupNames.isEmpty())
        assertTrue(again.unattachedGroupNames.isEmpty())
    }

    @Test fun mergeRescuesNineDegradedDirectOnlyGroups() {
        // MERGE-16 rework：真机已存配置的退化形态——9 个地区/全球筛选组只有
        // name/type/proxies: ["DIRECT"]，既无 use: 也无 filter:（无订阅导入时被写死）。
        // 合入订阅时必须补挂 use: [provider] + 对应 filter: 并清掉 DIRECT；
        // 普通 select 组「策略」「全局」即使只有 DIRECT 也不得误挂。
        val shell = """
            mixed-port: 7890
            mode: rule
            proxies:
              - name: "HK#1"
                type: trojan
                server: hk1.example.net
                port: 443
                password: "pw1"
              - {name: "JP#1", type: ss, server: jp1.example.net, port: 8388, cipher: aes-128-gcm, password: "pw2"}
            proxy-providers:
              ikelee_1:
                type: http
                url: "https://sub.example.invalid/1"
                path: ./providers/ikelee_1.yaml
            proxy-groups:
              - name: "香港节点"
                type: select
                proxies: ["DIRECT"]
              - name: "台湾节点"
                type: select
                proxies:
                  - "DIRECT"
              - {name: "日本节点", type: select, proxies: ["DIRECT"]}
              - name: "韩国节点"
                type: select
                proxies: [DIRECT]
              - name: "新国节点"
                type: select
                proxies: ["DIRECT"]
              - name: "美国节点"
                type: select
                proxies: ["DIRECT"]
              - name: "德国节点"
                type: select
                proxies: ["DIRECT"]
              - name: "游戏节点"
                type: select
                proxies: ["DIRECT"]
              - name: "全球节点"
                type: select
                proxies: ["DIRECT"]
              - name: "策略"
                type: select
                proxies: ["DIRECT"]
              - name: "全局"
                type: select
                proxies: ["DIRECT"]
              - name: "PROXY"
                type: select
                proxies: ["香港节点", "DIRECT"]
            rules:
              - MATCH,策略
        """.trimIndent() + "\n"
        val res = SubscriptionMerger.merge(
            shellYaml = shell,
            profileName = "iKeLee.lcf",
            subName = "Kitty",
            subUrl = "https://sub.example.invalid/kitty",
            subNodes = kittyNodes(6),
        )
        assertTrue(res.merged)
        assertTrue(res.providerAttached)
        val expectedGroups = listOf(
            "香港节点", "台湾节点", "日本节点", "韩国节点", "新国节点",
            "美国节点", "德国节点", "游戏节点", "全球节点",
        )
        assertEquals(9, res.groupsUpdated)
        assertEquals(expectedGroups, res.attachedGroupNames)
        assertTrue(res.unattachedGroupNames.isEmpty())
        assertTrue(res.logLine.contains("9 个筛选策略组"))
        for (name in expectedGroups) {
            assertTrue("日志应包含组名：$name", res.logLine.contains(name))
        }
        // 9 组全部补上 use + 对应 filter
        val mergedLines = res.yaml.split('\n')
        assertEquals(9, mergedLines.count { it.contains("use: [qingyu-sub-kitty]") })
        assertTrue(res.yaml.contains("filter: \"(?i)(香港|HK|Hong ?Kong)\""))
        assertTrue(res.yaml.contains("filter: \"(?i)(台湾|台灣|TW|Taiwan)\""))
        assertTrue(res.yaml.contains("filter: \"(?i)(日本|JP|Japan|东京|大阪)\""))
        assertTrue(res.yaml.contains("filter: \"(?i)(韩国|韓國|KR|Korea|首尔)\""))
        assertTrue(res.yaml.contains("filter: \"(?i)(新加坡|新国|SG|Singapore)\""))
        assertTrue(res.yaml.contains("filter: \"(?i)(美国|美國|US|USA|United States|洛杉矶|纽约|硅谷)\""))
        assertTrue(res.yaml.contains("filter: \"(?i)(德国|德國|DE|Germany|法兰克福)\""))
        assertTrue(res.yaml.contains("filter: \"(?i)(游戏|Game|Gaming)\""))
        assertTrue(res.yaml.contains("filter: \".*\""))
        // 写死的 DIRECT 已清掉：只剩普通组 策略/全局/PROXY 的 3 处
        assertEquals(3, mergedLines.count { it.contains("DIRECT") })
        // 普通 select 组不误挂
        val strategyBlock = res.yaml.substringAfter("- name: \"策略\"").substringBefore("- name:")
        assertFalse(strategyBlock.contains("qingyu-sub-kitty"))
        assertTrue(strategyBlock.contains("DIRECT"))
        val globalBlock = res.yaml.substringAfter("- name: \"全局\"").substringBefore("- name:")
        assertFalse(globalBlock.contains("qingyu-sub-kitty"))
        assertTrue(globalBlock.contains("DIRECT"))

        // 幂等：再合体一次不重复挂，退化组不再被重复处理
        val again = SubscriptionMerger.merge(
            res.yaml, "iKeLee.lcf", "Kitty", "https://sub.example.invalid/kitty", kittyNodes(6),
        )
        assertEquals(0, again.groupsUpdated)
        assertTrue(again.attachedGroupNames.isEmpty())
        assertTrue(again.unattachedGroupNames.isEmpty())
        assertEquals(9, again.yaml.split('\n').count { it.contains("use: [qingyu-sub-kitty]") })
    }


    // ============================================================ v0.3.12：只有 filter 没有 use 的组清掉占位 DIRECT

    @Test fun mergeReplacesSingleDirectPlaceholderInFilterOnlyGroups() {
        // v0.3.12：只有 filter 没有 use 的组若 proxies 仅含占位单个 "DIRECT"（块级行内数组 /
        // 块级列表 / 流式首字段或末字段），补挂 use 时把占位 DIRECT 换成 use，不再残留 DIRECT；
        // 多成员 proxies（如全球组）原样保留。
        val shell = """
            mixed-port: 7890
            mode: rule
            proxies:
              - name: "HK#1"
                type: trojan
                server: hk1.example.net
                port: 443
                password: "pw1"
            proxy-providers:
              ikelee_1:
                type: http
                url: "https://sub.example.invalid/1"
                path: ./providers/ikelee_1.yaml
            proxy-groups:
              - name: "香港节点"
                type: url-test
                proxies: ["DIRECT"]
                filter: "(?i)香港"
              - name: "日本节点"
                type: url-test
                proxies:
                  - "DIRECT"
                filter: "(?i)日本"
              - {name: "台湾节点", type: url-test, proxies: ["DIRECT"], filter: "(?i)台湾"}
              - {name: "英国节点", type: url-test, filter: "(?i)英国", proxies: ["DIRECT"]}
              - {name: "美国节点", type: url-test, filter: "(?i)美国"}
              - name: "全球节点"
                type: select
                proxies:
                  - "香港节点"
                  - DIRECT
                filter: ".*"
            rules:
              - MATCH,香港节点
        """.trimIndent() + "\n"
        val res = SubscriptionMerger.merge(
            shellYaml = shell,
            profileName = "iKeLee.lcf",
            subName = "Kitty",
            subUrl = "https://sub.example.invalid/kitty",
            subNodes = kittyNodes(2),
        )
        assertTrue(res.merged)
        assertTrue(res.providerAttached)
        assertEquals(6, res.groupsUpdated)
        val lines = res.yaml.split('\n')
        // 6 组全部挂上 qingyu-sub-kitty（香港 / 日本 / 台湾流式 / 英国流式末字段 / 美国流式 / 全球多成员）
        assertEquals(6, lines.count { it.contains("use: [qingyu-sub-kitty]") })
        // 占位 DIRECT 已全部清掉：只剩全球组的 1 处
        assertEquals(1, lines.count { it.contains("DIRECT") })
        assertFalse(res.yaml.contains("proxies: [\"DIRECT\"]"))
        assertFalse(lines.any { it.trim() == "- \"DIRECT\"" })
        // 流式组：先移除 proxies 占位再补 use，仍是合法流式映射
        assertTrue(res.yaml.contains("{use: [qingyu-sub-kitty], name: \"台湾节点\", type: url-test, filter: \"(?i)台湾\"}"))
        assertTrue(res.yaml.contains("{use: [qingyu-sub-kitty], name: \"英国节点\", type: url-test, filter: \"(?i)英国\"}"))
        assertTrue(res.yaml.contains("{use: [qingyu-sub-kitty], name: \"美国节点\", type: url-test, filter: \"(?i)美国\"}"))
        // 全球组多成员 proxies 不被误改
        val globalBlock = res.yaml.substringAfter("- name: \"全球节点\"")
        assertTrue(globalBlock.contains("use: [qingyu-sub-kitty]"))
        assertTrue(globalBlock.contains("- DIRECT"))

        // 幂等：再合体一次不重复挂
        val again = SubscriptionMerger.merge(
            res.yaml, "iKeLee.lcf", "Kitty", "https://sub.example.invalid/kitty", kittyNodes(2),
        )
        assertEquals(0, again.groupsUpdated)
        assertTrue(again.unattachedGroupNames.isEmpty())
    }

    // ============================================================ CFG-24：引号 provider 键 + 手工节点 attach

    @Test fun mergeRecognizesQuotedExistingProviderKeyAndDoesNotAttachNonexistentProvider() {
        // Loon 转换器输出的引号键 "Subs": ——旧版 existingProviderKey 只认 2 空格未引号键，
        // 识别不了就回落到不存在的 qingyu-sub-* 挂到筛选组，mihomo 报 provider not found。
        val shell = """
            mixed-port: 7890
            mode: rule
            proxies:
              - name: "HK#1"
                type: trojan
                server: hk1.example.net
                port: 443
                password: "pw1"
              - {name: "JP#1", type: ss, server: jp1.example.net, port: 8388, cipher: aes-128-gcm, password: "pw2"}
            proxy-providers:
              "Subs":
                type: http
                url: "https://sub.example.invalid/subs"
                path: ./providers/subs_1.yaml
                interval: 86400
            proxy-groups:
              - name: "香港节点"
                type: url-test
                use: ["Other"]
                filter: "(?i)香港"
              - name: "日本节点"
                type: url-test
                use:
                  - Other
                filter: "(?i)日本"
              - name: "新加坡节点"
                type: url-test
                filter: "(?i)新加坡"
              - name: "策略"
                type: select
                proxies: ["香港节点", "DIRECT"]
            rules:
              - MATCH,策略
        """.trimIndent() + "\n"
        val res = SubscriptionMerger.merge(
            shellYaml = shell,
            profileName = "Loon转换配置",
            subName = "Subs",
            subUrl = "https://sub.example.invalid/subs",
            subNodes = kittyNodes(6),
        )
        assertTrue(res.merged)
        assertEquals("Subs", res.providerKey)
        assertTrue(res.providerAttached)
        assertEquals(3, res.groupsUpdated)
        assertEquals(listOf("香港节点", "日本节点", "新加坡节点"), res.attachedGroupNames)
        // 挂的是配置里真实存在的 Subs，绝不出现不存在的 qingyu-sub-*
        assertFalse(res.yaml.contains("qingyu-sub-"))
        assertTrue(res.yaml.contains("use: [Other, Subs]"))
        assertTrue(res.yaml.split('\n').any { it.trim() == "- Subs" })
        assertTrue(res.yaml.contains("use: [Subs]"))
        // 不重复新建 provider 条目
        assertEquals(1, res.yaml.split('\n').count { it.trim() == "\"Subs\":" })

        // 幂等：再合体一次不重复挂
        val again = SubscriptionMerger.merge(
            res.yaml, "Loon转换配置", "Subs", "https://sub.example.invalid/subs", kittyNodes(6),
        )
        assertEquals("Subs", again.providerKey)
        assertEquals(0, again.groupsUpdated)
        assertFalse(again.yaml.contains("qingyu-sub-"))
    }

    @Test fun mergeRecognizesSingleQuotedProviderKeyWithDifferentIndent() {
        // 单引号键 + 含空格的名字 + 4 空格条目缩进 / 6 空格字段缩进
        val shell = """
            mixed-port: 7890
            proxies:
              - name: "HK#1"
                type: trojan
                server: hk1.example.net
                port: 443
                password: "pw1"
            proxy-providers:
                'My Subs':
                  type: http
                  url: "https://sub.example.invalid/my"
                  path: ./providers/my_1.yaml
            proxy-groups:
              - name: "香港节点"
                type: url-test
                use: [Other]
                filter: "(?i)香港"
              - {name: "日本节点", type: url-test, filter: "(?i)日本"}
            rules:
              - MATCH,香港节点
        """.trimIndent() + "\n"
        val res = SubscriptionMerger.merge(
            shellYaml = shell,
            profileName = "Loon转换配置",
            subName = "My Subs",
            subUrl = "https://sub.example.invalid/my",
            subNodes = kittyNodes(4),
        )
        assertEquals("My Subs", res.providerKey)
        assertEquals(2, res.groupsUpdated)
        assertFalse(res.yaml.contains("qingyu-sub-"))
        // 含空格的 provider 名写入 use: 时加引号
        assertTrue(res.yaml.contains("use: [Other, \"My Subs\"]"))
        assertTrue(res.yaml.contains("{use: [\"My Subs\"], name: \"日本节点\""))
    }

    @Test fun mergeDoesNotAttachNonexistentProviderWhenExistingKeyUnidentifiable() {
        // proxy-providers 内联流式且 URL 已在里面、键名解析不出时：
        // 绝不臆造 qingyu-sub-*，降级把已并入的本地节点挂到筛选组。
        val shell = """
            mixed-port: 7890
            proxies:
              - name: "HK#1"
                type: trojan
                server: hk1.example.net
                port: 443
                password: "pw1"
            proxy-providers: {Subs: {type: http, url: "https://sub.example.invalid/flow", path: ./providers/flow.yaml}}
            proxy-groups:
              - name: "香港节点"
                type: url-test
                filter: "(?i)香港"
            rules:
              - MATCH,香港节点
        """.trimIndent() + "\n"
        val res = SubscriptionMerger.merge(
            shellYaml = shell,
            profileName = "流式配置",
            subName = "Subs",
            subUrl = "https://sub.example.invalid/flow",
            subNodes = kittyNodes(4),
        )
        assertTrue(res.merged)
        // 能识别流式键名就挂真实的 Subs；无论哪种都不许出现不存在的 qingyu-sub-*
        assertFalse(res.yaml.contains("qingyu-sub-"))
        assertEquals(1, res.groupsUpdated)
        assertTrue(
            res.yaml.contains("use: [Subs]") || res.yaml.contains("include-all-proxies: true")
        )
    }

    @Test fun mergeAttachesManualNodesToFilterGroupsWithoutSubscriptionUrl() {
        // CFG-24：无订阅 URL、纯手工节点——旧版 attach 整段被 url.isNotEmpty() 跳过，
        // 节点并入 proxies: 后筛选组仍是空的。现在补 include-all-proxies: true 参与 filter，
        // 退化 DIRECT 组补 include-all-proxies + filter 并清掉 DIRECT，普通组不误伤。
        val shell = """
            mixed-port: 7890
            proxies:
              - name: "HK#1"
                type: trojan
                server: hk1.example.net
                port: 443
                password: "pw1"
              - {name: "JP#1", type: ss, server: jp1.example.net, port: 8388, cipher: aes-128-gcm, password: "pw2"}
            proxy-providers:
              ikelee_1:
                type: http
                url: "https://sub.example.invalid/1"
                path: ./providers/ikelee_1.yaml
            proxy-groups:
              - name: "香港节点"
                type: url-test
                use: [ikelee_1]
                filter: "(?i)香港"
              - name: "日本节点"
                type: url-test
                filter: "(?i)日本"
              - {name: "台湾节点", type: url-test, filter: "(?i)台湾"}
              - name: "韩国节点"
                type: select
                proxies: ["DIRECT"]
              - name: "策略"
                type: select
                proxies: ["香港节点", "DIRECT"]
            rules:
              - MATCH,策略
        """.trimIndent() + "\n"
        val manualNodes = listOf(
            NodeItem(id = "m1", code = "HK", name = "手工香港 01", proto = "VLESS", host = "hk.example.com:443", source = "local", uuid = "11111111-2222-3333-4444-555555555555", tls = true, sni = "hk.example.com"),
            NodeItem(id = "m2", code = "JP", name = "手工日本 01", proto = "VLESS", host = "jp.example.com:443", source = "local", uuid = "11111111-2222-3333-4444-555555555555", tls = true, sni = "jp.example.com"),
        )
        val res = SubscriptionMerger.merge(
            shellYaml = shell,
            profileName = "iKeLee.lcf",
            subName = "手工节点",
            subUrl = "",
            subNodes = manualNodes,
        )
        assertTrue(res.merged)
        assertEquals(2, res.mergedNodeNames.size)
        assertEquals("", res.providerKey)
        assertFalse(res.providerAttached)
        assertEquals(4, res.groupsUpdated)
        assertEquals(
            listOf("香港节点", "日本节点", "台湾节点", "韩国节点"),
            res.attachedGroupNames,
        )
        assertTrue(res.unattachedGroupNames.isEmpty())
        assertTrue(res.logLine.contains("手工节点"))
        assertTrue(res.logLine.contains("include-all-proxies"))
        // 4 个筛选组都补了 include-all-proxies（含流式组与退化组），没有臆造 provider
        assertEquals(4, res.yaml.split('\n').count { it.contains("include-all-proxies: true") })
        assertFalse(res.yaml.contains("qingyu-sub-"))
        // 退化组清掉 DIRECT 并补上对应 filter；普通组保留 DIRECT 且不挂
        assertTrue(res.yaml.contains("filter: \"(?i)(韩国|韓國|KR|Korea|首尔)\""))
        assertEquals(1, res.yaml.split('\n').count { it.contains("DIRECT") })
        val strategyBlock = res.yaml.substringAfter("- name: \"策略\"")
        assertFalse(strategyBlock.contains("include-all-proxies"))
        // 手工节点本身已并入 proxies:
        assertTrue(res.yaml.contains("手工香港 01"))
        assertTrue(res.yaml.contains("手工日本 01"))

        // 幂等：再合体一次不重复补 include-all-proxies
        val again = SubscriptionMerger.merge(res.yaml, "iKeLee.lcf", "手工节点", "", manualNodes)
        assertEquals(0, again.groupsUpdated)
        assertEquals(4, again.yaml.split('\n').count { it.contains("include-all-proxies: true") })
    }

    @Test fun mergeAttachesAlreadyPresentManualNodesWithoutUrl() {
        // 手工节点已在配置壳 proxies: 里、筛选组还没挂：无 URL 也要补挂，而不是直接返回未合体。
        val shell = """
            mixed-port: 7890
            proxies:
              - name: "手工香港 01"
                type: vless
                server: hk.example.com
                port: 443
                uuid: 11111111-2222-3333-4444-555555555555
              - name: "HK#1"
                type: trojan
                server: hk1.example.net
                port: 443
                password: "pw1"
            proxy-groups:
              - name: "香港节点"
                type: url-test
                filter: "(?i)香港"
            rules:
              - MATCH,香港节点
        """.trimIndent() + "\n"
        val manualNodes = listOf(
            NodeItem(id = "m1", code = "HK", name = "手工香港 01", proto = "VLESS", host = "hk.example.com:443", source = "local", uuid = "11111111-2222-3333-4444-555555555555", tls = true, sni = "hk.example.com"),
        )
        val res = SubscriptionMerger.merge(shell, "手工配置", "手工节点", "", manualNodes)
        assertTrue(res.merged)
        assertEquals(0, res.mergedNodeNames.size)
        assertEquals(1, res.groupsUpdated)
        assertTrue(res.yaml.contains("include-all-proxies: true"))
        assertFalse(res.yaml.contains("qingyu-sub-"))
    }

    @Test fun poolOfFallsBackToManualNodesWhenNoSubscriptionNodes() {
        // 纯手工场景端到端：没有订阅、只有 local 节点时 poolOf 必须给出手工节点池，
        // mergeForState 才能把它们并入配置壳并挂到筛选组。
        val manualNodes = listOf(
            NodeItem(id = "m1", code = "HK", name = "手工香港 01", proto = "VLESS", host = "hk.example.com:443", source = "local", uuid = "11111111-2222-3333-4444-555555555555", tls = true, sni = "hk.example.com"),
            NodeItem(id = "m2", code = "JP", name = "手工日本 01", proto = "VLESS", host = "jp.example.com:443", source = "local", uuid = "11111111-2222-3333-4444-555555555555", tls = true, sni = "jp.example.com"),
            NodeItem(id = "b1", code = "DIR", name = "DIRECT 直连", proto = "内置", host = "direct", source = "builtin", builtin = true),
        )
        val state = AppState(nodes = manualNodes, subs = emptyList())
        val pool = SubscriptionMerger.poolOf(state)
        assertEquals("手工节点", pool.subName)
        assertEquals("", pool.subUrl)
        assertEquals(listOf("手工香港 01", "手工日本 01"), pool.nodes.map { it.name })

        val res = SubscriptionMerger.mergeForState(shellYaml(1), state, "iKeLee.lcf")
        assertTrue(res.merged)
        assertEquals(2, res.mergedNodeNames.size)
        assertTrue(res.groupsUpdated > 0)
        assertTrue(res.yaml.contains("include-all-proxies: true"))
        assertFalse(res.yaml.contains("qingyu-sub-"))

        // 有订阅节点时不混入本地节点
        val withSub = AppState(
            nodes = manualNodes + kittyNodes(4),
            subs = listOf(SubItem(id = "sub_kitty", name = "Kitty", url = "https://sub.example.invalid/kitty", active = true)),
        )
        val subPool = SubscriptionMerger.poolOf(withSub)
        assertEquals("Kitty", subPool.subName)
        assertTrue(subPool.nodes.none { it.source == "local" })
    }

    // ============================================================ iKeLee 2025-11-08 系列模板（8 份夹具）

    private fun lcfFixture(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/$name")) { "缺少测试夹具 /fixtures/$name" }
            .use { it.readBytes().toString(Charsets.UTF_8) }

    private fun ikeleePoolNodes(): List<NodeItem> {
        val names = listOf(
            "🇭🇰 香港 01", "🇭🇰 香港 IEPL 02", "🇭🇰 香港 游戏专线",
            "🇹🇼 台湾 01", "🇯🇵 日本 东京 01", "🇯🇵 日本 大阪 02",
            "🇰🇷 韩国 首尔 01", "🇸🇬 新加坡 01", "🇺🇸 美国 洛杉矶 01",
            "🇺🇸 美国 圣何塞 02", "🇬🇧 英国 伦敦 01", "🇩🇪 德国 法兰克福 01",
            "🎮 游戏 专用 01", "剩余流量：114.53 GB", "官网：example.com",
        )
        return names.mapIndexed { i, n ->
            NodeItem(
                id = "n$i", name = n, proto = "Shadowsocks", host = "s$i.realnode.net:443",
                source = "sub", subId = "sub1", password = "pw", cipher = "aes-128-gcm",
            )
        }
    }

    @Test
    fun ikelee20251108FilterOnlyTemplatesAreRecognizedAsShellAndMergeAllFilterGroups() {
        // 核心回归：2025-11-08 新模板 [Proxy] / [Remote Proxy] 为空（0 节点 0 provider），
        // 以前 isShellConfig=false → 不合并 + preflight 误判「当前配置没有可用节点」直接拦截。
        // CONV-167：筛选内联进引用它的真实策略组，filterGroupCount = 带 use/filter 的真实组数
        // （不再是 [Remote Filter] 的筛选条数）；合体时这些组逐个补挂订阅源。
        val cases = listOf(
            Triple("ikelee-advanced.lcf", 14, 1),   // 8 手动 + 6 自动
            Triple("ikelee-auto.lcf", 14, 1),       // 8 手动 + 6 时延优选
            Triple("ikelee-beginner.lcf", 1, 1),
            Triple("ikelee-manual-select.lcf", 8, 1),
            Triple("ikelee-return-to-china.lcf", 2, 1),
            Triple("ikelee-tvos.lcf", 17, 1),       // 11 手动（含 AI/流媒体等引用全球筛选）+ 6 时延优选
            Triple("ikelee-default-minimal.lcf", 26, 2),   // 8 手动 + 6 时延优选 + 6 故障转移 + 6 负载均衡；模板自带 1 个 Remote Proxy + 合体新增 1 个
        )
        val nodes = ikeleePoolNodes()
        for ((file, expectedGroups, expectedProviders) in cases) {
            val conv = LoonConfConverter.convert(lcfFixture(file), file)
            val audit = RuntimeGuardrails.auditConfig(conv.yaml)
            assertEquals("$file filterGroupCount", expectedGroups, audit.filterGroupCount)
            assertTrue("$file 应识别为配置壳", SubscriptionMerger.isShellConfig(audit))
            assertNull(
                "$file 有订阅池时不应被预检拦截",
                RuntimeGuardrails.preflightDecision(file, audit, emptyList(), hasSubscriptionPool = true),
            )
            val merged = SubscriptionMerger.merge(conv.yaml, file, "Kitty", "https://sub.example.com/clash.yaml", nodes)
            assertTrue("$file merged", merged.merged)
            assertEquals("$file groupsUpdated", expectedGroups, merged.groupsUpdated)
            assertEquals("$file attachedGroupNames", expectedGroups, merged.attachedGroupNames.size)
            assertTrue("$file unattached=${merged.unattachedGroupNames}", merged.unattachedGroupNames.isEmpty())
            assertEquals("$file mergedNodes", 13, merged.mergedNodeNames.size)
            assertEquals("$file providerKey", "qingyu-sub-kitty", merged.providerKey)
            assertTrue("$file providerAttached", merged.providerAttached)
            assertTrue("$file sanity", LoonConfConverter.sanityCheck(merged.yaml).isEmpty())
            assertEquals("$file providerCount", expectedProviders, RuntimeGuardrails.auditConfig(merged.yaml).providerCount)
            // 合体后每个筛选组都挂上 qingyu-sub-kitty（无订阅占位组替换 DIRECT、自带订阅组追加），不再残留死组
            assertEquals("$file use 挂载数", expectedGroups, Regex("use: \\[.*qingyu-sub-kitty.*\\]").findAll(merged.yaml).count())
        }
    }

    @Test
    fun ikeleeDebugTemplateHasNoFilterGroupsSoPreflightStaysHonest() {
        val conv = LoonConfConverter.convert(lcfFixture("ikelee-debug.lcf"), "ikelee-debug.lcf")
        val audit = RuntimeGuardrails.auditConfig(conv.yaml)
        assertEquals(0, audit.filterGroupCount)
        assertFalse(SubscriptionMerger.isShellConfig(audit))
        val decision = RuntimeGuardrails.preflightDecision("ikelee-debug.lcf", audit, emptyList(), hasSubscriptionPool = true)
        assertNotNull(decision)
        assertEquals("empty", decision!!.reason)
        val merged = SubscriptionMerger.merge(conv.yaml, "ikelee-debug.lcf", "Kitty", "https://sub.example.com/clash.yaml", ikeleePoolNodes())
        assertFalse(merged.merged)
    }

    // ============================================================ fixtures

    /** 类似 iKeLee.lcf 转换后的配置壳：2 个本地节点 + N 个 proxy-providers + 9 个 use:+filter: 过滤组 + 11 个普通策略组 + 22 条规则。 */
    private fun shellYaml(providerCount: Int): String {
        val sb = StringBuilder()
        sb.appendLine("mixed-port: 7890")
        sb.appendLine("mode: rule")
        sb.appendLine("proxies:")
        sb.appendLine("  - name: \"HK#1\"")
        sb.appendLine("    type: trojan")
        sb.appendLine("    server: hk1.ikelee.net")
        sb.appendLine("    port: 443")
        sb.appendLine("    password: \"pw1\"")
        sb.appendLine("  - {name: \"JP#1\", type: ss, server: jp1.ikelee.net, port: 8388, cipher: aes-128-gcm, password: \"pw2\"}")
        sb.appendLine("proxy-providers:")
        for (i in 1..providerCount) {
            sb.appendLine("  ikelee_$i:")
            sb.appendLine("    type: http")
            sb.appendLine("    url: \"https://sub.ikelee.example/$i\"")
            sb.appendLine("    path: ./providers/ikelee_$i.yaml")
        }
        sb.appendLine("proxy-groups:")
        val regions = listOf("香港", "日本", "新加坡", "美国", "台湾", "韩国", "英国", "德国", "法国")
        regions.forEachIndexed { i, r ->
            if (i % 2 == 0) {
                sb.appendLine("  - name: \"$r 节点\"")
                sb.appendLine("    type: url-test")
                sb.appendLine("    use: [\"ikelee_1\"]")
                sb.appendLine("    filter: \"(?i)$r\"")
                sb.appendLine("    url: http://www.gstatic.com/generate_204")
                sb.appendLine("    interval: 300")
            } else {
                sb.appendLine("  - name: \"$r 节点\"")
                sb.appendLine("    type: url-test")
                sb.appendLine("    use:")
                sb.appendLine("      - ikelee_1")
                sb.appendLine("    filter: \"(?i)$r\"")
            }
        }
        for (i in 1..11) {
            sb.appendLine("  - name: \"策略 $i\"")
            sb.appendLine("    type: select")
            sb.appendLine("    proxies:")
            sb.appendLine("      - \"香港 节点\"")
            sb.appendLine("      - DIRECT")
        }
        sb.appendLine("rules:")
        for (i in 1..21) {
            sb.appendLine("  - DOMAIN-SUFFIX,site$i.example,DIRECT")
        }
        sb.appendLine("  - MATCH,策略 1")
        return sb.toString()
    }

    /** Kitty 风格的订阅池节点：28 个真实 + 2 个机场提示假节点（共 30 个），与 [kittyNodes] 数量对齐由调用方控制。 */
    private fun kittyNodes(total: Int): List<NodeItem> {
        val out = ArrayList<NodeItem>()
        val regions = listOf("🇭🇰 香港", "🇯🇵 日本", "🇸🇬 新加坡", "🇺🇸 美国")
        val realCount = (total - 2).coerceAtLeast(0)
        for (i in 1..realCount) {
            val region = regions[(i - 1) % regions.size]
            out.add(
                NodeItem(
                    id = "sub_$i",
                    code = UriParser.guessCode(region),
                    name = String.format("%s %02d", region, i),
                    proto = "VLESS",
                    host = "us1.oh-node.com:443",
                    source = "sub",
                    subId = "sub_kitty",
                    uuid = "11111111-2222-3333-4444-555555555555",
                    tls = true,
                    sni = "us1.oh-node.com",
                )
            )
        }
        if (total >= 2) {
            out.add(NodeItem(id = "sub_fake1", code = "UR", name = "剩余流量：114.53 GB", proto = "VLESS", host = "us1.oh-node.com:443", source = "sub", subId = "sub_kitty"))
            out.add(NodeItem(id = "sub_fake2", code = "UR", name = "距离下次重置剩余：24 天", proto = "VLESS", host = "us1.oh-node.com:443", source = "sub", subId = "sub_kitty"))
        }
        return out
    }

    /** Kitty 自己的健康 Clash YAML（4 个真实节点，无 proxy-providers → 不是配置壳）。 */
    private fun kittyPoolYaml(): String {
        val sb = StringBuilder()
        sb.appendLine("mixed-port: 7890")
        sb.appendLine("proxies:")
        for (i in 1..4) {
            sb.appendLine("  - {name: \"🇭🇰 香港 0$i\", type: vless, server: hk$i.kitty-air.net, port: 443, uuid: 11111111-2222-3333-4444-555555555555, tls: true}")
        }
        sb.appendLine("proxy-groups:")
        sb.appendLine("  - name: PROXY")
        sb.appendLine("    type: select")
        sb.appendLine("    proxies: [\"🇭🇰 香港 01\", \"DIRECT\"]")
        sb.appendLine("rules:")
        sb.appendLine("  - MATCH,PROXY")
        return sb.toString()
    }
}
