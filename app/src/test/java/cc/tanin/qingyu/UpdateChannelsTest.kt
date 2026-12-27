package cc.tanin.qingyu

import cc.tanin.qingyu.core.model.UpdateChannel
import cc.tanin.qingyu.core.net.MirrorNode
import cc.tanin.qingyu.core.net.MirrorProbeResult
import cc.tanin.qingyu.core.net.SpeedFormat
import cc.tanin.qingyu.core.net.SpeedMeter
import cc.tanin.qingyu.core.net.UpdateMirrors
import cc.tanin.qingyu.core.net.UpdateRoute
import cc.tanin.qingyu.core.net.UpdateRouteKind
import cc.tanin.qingyu.core.net.UpdateRoutePlanner
import cc.tanin.qingyu.core.net.mirrorOrderFromProbe
import cc.tanin.qingyu.core.net.orderProbeResults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.6 单元测试：更新下载通道（自动 / 本机代理 / 镜像加速 / 直连）+ 5 大镜像 + 自定义镜像 + 测速 + 实时速度。
 *
 * - 镜像 URL 构造：[UpdateMirrors.normalizePrefix] / [UpdateMirrors.mirrorUrl]（尾斜杠规范化、不出现双斜杠、
 *   原样保留 GitHub URL 里的 `https://`）；非法自定义镜像地址全部拒绝；
 * - 路由规划：四种通道在 `proxyReachable = true / false` 下的完整顺序，以及镜像选择（auto / 具体镜像 / custom）；
 * - 速度格式化（KB/s、MB/s）与窗口测速器（含服务端忽略 Range 从头重写的情况）；
 * - 测速结果文案（`120 ms` / `不可用` / `302 → 正常`）与排序 / 自动择优顺序。
 */
class UpdateChannelsTest {

    // ============================================================ 镜像 URL 构造

    @Test fun mirrorUrlBuilderNormalizesTrailingSlashWithoutDoubleSlashAndPreservesGithubUrl() {
        val gh = "https://github.com/Tanin4527/QINGYU/releases/download/v0.3.6/qingyu-release-0.3.6.apk"

        // 尾斜杠规范化：有 / 无 / 多个斜杠都得到同一个前缀
        assertEquals("https://gh-proxy.org/", UpdateMirrors.normalizePrefix("https://gh-proxy.org/"))
        assertEquals("https://gh-proxy.org/", UpdateMirrors.normalizePrefix("https://gh-proxy.org"))
        assertEquals("https://gh-proxy.org/", UpdateMirrors.normalizePrefix("  https://gh-proxy.org///  "))
        // 不写协议默认补 https://
        assertEquals("https://gh-proxy.org/", UpdateMirrors.normalizePrefix("gh-proxy.org"))
        // 带路径前缀 + 重复斜杠：合并成单斜杠，保留路径并以单个 / 结尾
        assertEquals("https://my-mirror.example.com/gh/", UpdateMirrors.normalizePrefix("https://my-mirror.example.com//gh//"))
        // 保留端口
        assertEquals("http://127.0.0.1:8080/", UpdateMirrors.normalizePrefix("http://127.0.0.1:8080"))

        // 镜像地址 = 前缀 + 原 GitHub URL（原 URL 的 https:// 原样保留，不出现双斜杠）
        assertEquals("https://gh-proxy.org/$gh", UpdateMirrors.mirrorUrl("https://gh-proxy.org/", gh))
        assertEquals("https://gh-proxy.org/$gh", UpdateMirrors.mirrorUrl("https://gh-proxy.org", gh))
        assertEquals("https://gh-proxy.org/$gh", UpdateMirrors.mirrorUrl("https://gh-proxy.org///", gh))
        // 不产生双斜杠（域名部分只有一个斜杠）
        assertFalse(UpdateMirrors.mirrorUrl("https://gh-proxy.org/", gh)!!.startsWith("https://gh-proxy.org//"))
        // 原 GitHub URL 完全保留
        assertTrue(UpdateMirrors.mirrorUrl("https://gh-proxy.org/", gh)!!.endsWith(gh))
        // 自定义路径前缀镜像
        assertEquals("https://my-mirror.example.com/gh/$gh", UpdateMirrors.mirrorUrl("my-mirror.example.com/gh", gh))

        // 目标 URL 非法 → null
        assertNull(UpdateMirrors.mirrorUrl("https://gh-proxy.org/", ""))
        assertNull(UpdateMirrors.mirrorUrl("https://gh-proxy.org/", "github.com/Tanin4527/QINGYU"))
        // 前缀非法 → null
        assertNull(UpdateMirrors.mirrorUrl("ftp://gh-proxy.org/", gh))
    }

    @Test fun invalidCustomMirrorUrlIsRejected() {
        // 非法：空串 / 空白 / 非 http(s) / 缺主机名 / 带空格 / 带查询串 / 带锚点 / 带用户信息
        assertNull(UpdateMirrors.normalizePrefix(""))
        assertNull(UpdateMirrors.normalizePrefix("   "))
        assertNull(UpdateMirrors.normalizePrefix("ftp://mirror.example.com/"))
        assertNull(UpdateMirrors.normalizePrefix("file:///etc/passwd"))
        assertNull(UpdateMirrors.normalizePrefix("https://"))
        assertNull(UpdateMirrors.normalizePrefix("https:///only-path"))
        assertNull(UpdateMirrors.normalizePrefix("not a url"))
        assertNull(UpdateMirrors.normalizePrefix("https://my mirror.example.com/"))
        assertNull(UpdateMirrors.normalizePrefix("https://mirror.example.com/?token=1"))
        assertNull(UpdateMirrors.normalizePrefix("https://mirror.example.com/#frag"))
        assertNull(UpdateMirrors.normalizePrefix("https://user:pass@mirror.example.com/"))
        assertNull(UpdateMirrors.customMirror("ftp://mirror.example.com/"))
        assertFalse(UpdateMirrors.isValidPrefix("javascript:alert(1)"))

        // 合法
        assertTrue(UpdateMirrors.isValidPrefix("https://my-mirror.example.com/"))
        assertTrue(UpdateMirrors.isValidPrefix("my-mirror.example.com"))
        assertTrue(UpdateMirrors.isValidPrefix("http://192.168.1.2:8080/gh"))
        val custom = UpdateMirrors.customMirror("https://My-Mirror.Example.com/gh/")
        assertEquals(UpdateMirrors.CUSTOM_ID, custom!!.id)
        assertEquals("my-mirror.example.com", custom.name)
        assertEquals("https://my-mirror.example.com/gh/", custom.prefix)
    }

    @Test fun builtinMirrorsAreTheFiveVerifiedNodes() {
        assertEquals(5, UpdateMirrors.BUILTIN.size)
        assertEquals(
            listOf("gh-proxy.org", "gh-proxy.com", "hk.gh-proxy.com", "cdn.gh-proxy.com", "ghproxy.net"),
            UpdateMirrors.BUILTIN.map { it.name },
        )
        assertEquals(
            listOf(
                "https://gh-proxy.org/",
                "https://gh-proxy.com/",
                "https://hk.gh-proxy.com/",
                "https://cdn.gh-proxy.com/",
                "https://ghproxy.net/",
            ),
            UpdateMirrors.BUILTIN.map { it.prefix },
        )
        // 5 个 id 各不相同
        assertEquals(5, UpdateMirrors.BUILTIN.map { it.id }.distinct().size)
        // 启用列表：5 个内置 + 合法自定义
        assertEquals(5, UpdateMirrors.enabledMirrors("").size)
        assertEquals(6, UpdateMirrors.enabledMirrors("https://my-mirror.example.com/").size)
        assertEquals(5, UpdateMirrors.enabledMirrors("not a url").size)
    }

    @Test fun orderMirrorsPutsProbeOrderedIdsFirstAndKeepsRemaining() {
        val mirrors = UpdateMirrors.BUILTIN
        val ordered = UpdateMirrors.orderMirrors(mirrors, listOf("ghproxy-net", "hk-gh-proxy-com", "unknown-id"))
        assertEquals(
            listOf("ghproxy-net", "hk-gh-proxy-com", "gh-proxy-org", "gh-proxy-com", "cdn-gh-proxy-com"),
            ordered.map { it.id },
        )
        // 空顺序 = 默认顺序
        assertEquals(mirrors.map { it.id }, UpdateMirrors.orderMirrors(mirrors, emptyList()).map { it.id })
    }

    // ============================================================ 路由规划（四种通道 × 代理可达/不可达）

    @Test fun routePlanHonorsAllFourChannelsWithProxyReachableTrueAndFalse() {
        val gh = "https://github.com/Tanin4527/QINGYU/releases/download/v0.3.6/qingyu-release-0.3.6.apk"
        val fiveMirrors = UpdateMirrors.BUILTIN.map { UpdateRoute.mirror(it) }

        // ---- AUTO：代理可达 → 本机代理 → 5 大镜像 → 直连
        val autoOnline = UpdateRoutePlanner.plan(UpdateChannel.AUTO, proxyReachable = true)
        assertEquals(UpdateRoute.PROXY, autoOnline.first())
        assertEquals(UpdateRouteKind.MIRROR, autoOnline[1].kind)
        assertEquals("gh-proxy.org", autoOnline[1].mirror!!.name)
        assertEquals(fiveMirrors, autoOnline.subList(1, 6))
        assertEquals(UpdateRoute.DIRECT, autoOnline.last())
        assertEquals(7, autoOnline.size)

        // ---- AUTO：代理未监听 → 镜像 → 直连（不出现 PROXY）
        val autoOffline = UpdateRoutePlanner.plan(UpdateChannel.AUTO, proxyReachable = false)
        assertEquals(fiveMirrors, autoOffline.dropLast(1))
        assertEquals(UpdateRoute.DIRECT, autoOffline.last())
        assertTrue(autoOffline.none { it.kind == UpdateRouteKind.PROXY })
        assertEquals(6, autoOffline.size)

        // ---- AUTO + 测速顺序：镜像按 mirrorOrder 排序（只列可达 id）
        val autoOrdered = UpdateRoutePlanner.plan(
            UpdateChannel.AUTO, proxyReachable = false,
            mirrorOrder = listOf("ghproxy-net", "cdn-gh-proxy-com"),
        )
        assertEquals("ghproxy.net", autoOrdered[0].mirror!!.name)
        assertEquals("cdn.gh-proxy.com", autoOrdered[1].mirror!!.name)
        assertEquals("gh-proxy.org", autoOrdered[2].mirror!!.name)
        assertEquals(UpdateRoute.DIRECT, autoOrdered.last())

        // ---- PROXY：可达只走本机代理；不可达为空 + 明确提示
        assertEquals(listOf(UpdateRoute.PROXY), UpdateRoutePlanner.plan(UpdateChannel.PROXY, proxyReachable = true))
        assertEquals(emptyList<UpdateRoute>(), UpdateRoutePlanner.plan(UpdateChannel.PROXY, proxyReachable = false))
        val proxyMsg = UpdateRoutePlanner.emptyPlanMessage(UpdateChannel.PROXY, proxyReachable = false)
        assertTrue(proxyMsg!!.contains("127.0.0.1:7890"))
        assertNull(UpdateRoutePlanner.emptyPlanMessage(UpdateChannel.PROXY, proxyReachable = true))

        // ---- DIRECT：无论代理是否可达都只直连
        assertEquals(listOf(UpdateRoute.DIRECT), UpdateRoutePlanner.plan(UpdateChannel.DIRECT, proxyReachable = true))
        assertEquals(listOf(UpdateRoute.DIRECT), UpdateRoutePlanner.plan(UpdateChannel.DIRECT, proxyReachable = false))

        // ---- MIRROR：只走镜像（不走代理 / 不直连）
        val mirrorOnline = UpdateRoutePlanner.plan(UpdateChannel.MIRROR, proxyReachable = true)
        val mirrorOffline = UpdateRoutePlanner.plan(UpdateChannel.MIRROR, proxyReachable = false)
        assertEquals(fiveMirrors, mirrorOnline)
        assertEquals(fiveMirrors, mirrorOffline)
        assertTrue(mirrorOnline.none { it.kind != UpdateRouteKind.MIRROR })

        // 路由标签（用于状态文案与日志）
        assertEquals("本机代理", UpdateRoute.PROXY.label)
        assertEquals("直连", UpdateRoute.DIRECT.label)
        assertEquals("镜像 gh-proxy.org", UpdateRoute.mirror(UpdateMirrors.BUILTIN[0]).label)
        assertTrue(gh.isNotBlank())
    }

    @Test fun mirrorSelectionSpecificAutoAndCustomAreRespected() {
        val custom = "https://my-mirror.example.com/"

        // 选中具体镜像（MIRROR）：只走那一个
        val specific = UpdateRoutePlanner.plan(
            UpdateChannel.MIRROR, proxyReachable = true,
            selectedMirrorId = "hk-gh-proxy-com",
        )
        assertEquals(1, specific.size)
        assertEquals("hk.gh-proxy.com", specific.single().mirror!!.name)
        assertEquals("https://hk.gh-proxy.com/", specific.single().mirror!!.prefix)

        // 自动择优 + 自定义地址：默认顺序 = 5 大内置 + 自定义（排最后）
        val auto = UpdateRoutePlanner.plan(
            UpdateChannel.MIRROR, proxyReachable = false,
            selectedMirrorId = UpdateMirrors.AUTO_ID,
            customMirrorUrl = custom,
        )
        assertEquals(6, auto.size)
        assertEquals(UpdateMirrors.CUSTOM_ID, auto.last().mirror!!.id)
        assertEquals("my-mirror.example.com", auto.last().mirror!!.name)

        // 自动择优 + 测速顺序：自定义镜像最快时排第一
        val autoOrdered = UpdateRoutePlanner.plan(
            UpdateChannel.MIRROR, proxyReachable = false,
            selectedMirrorId = UpdateMirrors.AUTO_ID,
            customMirrorUrl = custom,
            mirrorOrder = listOf(UpdateMirrors.CUSTOM_ID, "gh-proxy-com"),
        )
        assertEquals(UpdateMirrors.CUSTOM_ID, autoOrdered.first().mirror!!.id)
        assertEquals("gh-proxy.com", autoOrdered[1].mirror!!.name)

        // 选中自定义：只走自定义镜像
        val onlyCustom = UpdateRoutePlanner.plan(
            UpdateChannel.MIRROR, proxyReachable = true,
            selectedMirrorId = UpdateMirrors.CUSTOM_ID,
            customMirrorUrl = custom,
        )
        assertEquals(1, onlyCustom.size)
        assertEquals("https://my-mirror.example.com/", onlyCustom.single().mirror!!.prefix)

        // 选中自定义但没填 / 地址非法：空 + 明确提示
        val blankCustom = UpdateRoutePlanner.plan(
            UpdateChannel.MIRROR, proxyReachable = true,
            selectedMirrorId = UpdateMirrors.CUSTOM_ID,
            customMirrorUrl = "",
        )
        assertTrue(blankCustom.isEmpty())
        assertTrue(UpdateRoutePlanner.emptyPlanMessage(UpdateChannel.MIRROR, true, UpdateMirrors.CUSTOM_ID, "")!!.contains("自定义镜像"))

        val badCustom = UpdateRoutePlanner.plan(
            UpdateChannel.MIRROR, proxyReachable = true,
            selectedMirrorId = UpdateMirrors.CUSTOM_ID,
            customMirrorUrl = "ftp://bad-mirror.example.com/",
        )
        assertTrue(badCustom.isEmpty())
        assertTrue(UpdateRoutePlanner.emptyPlanMessage(UpdateChannel.MIRROR, true, UpdateMirrors.CUSTOM_ID, "ftp://bad-mirror.example.com/")!!.contains("无效"))

        // 未知镜像 id：空 + 明确提示
        val unknown = UpdateRoutePlanner.plan(
            UpdateChannel.MIRROR, proxyReachable = true,
            selectedMirrorId = "no-such-mirror",
        )
        assertTrue(unknown.isEmpty())
        assertTrue(UpdateRoutePlanner.emptyPlanMessage(UpdateChannel.MIRROR, true, "no-such-mirror", "")!!.contains("不存在"))

        // AUTO 选中具体镜像：代理可达 → 代理 → 仅该镜像 → 直连
        val autoSpecific = UpdateRoutePlanner.plan(
            UpdateChannel.AUTO, proxyReachable = true,
            selectedMirrorId = "ghproxy-net",
        )
        assertEquals(listOf(UpdateRouteKind.PROXY, UpdateRouteKind.MIRROR, UpdateRouteKind.DIRECT), autoSpecific.map { it.kind })
        assertEquals("ghproxy.net", autoSpecific[1].mirror!!.name)
    }

    // ============================================================ 速度格式化与实时测速

    @Test fun speedFormatterOutputsKbpsAndMbps() {
        assertEquals("", SpeedFormat.format(0))
        assertEquals("", SpeedFormat.format(-10))
        assertEquals("512 B/s", SpeedFormat.format(512))
        assertEquals("1 KB/s", SpeedFormat.format(1024))
        assertEquals("512 KB/s", SpeedFormat.format(512 * 1024))
        assertEquals("1.0 MB/s", SpeedFormat.format(1024L * 1024L))
        assertEquals("4.2 MB/s", SpeedFormat.format((4.2 * 1024 * 1024).toLong()))
        assertEquals("12.5 MB/s", SpeedFormat.format((12.5 * 1024 * 1024).toLong()))
        // 1024 KB 以上用 MB/s（不小写成 1024 KB/s）
        assertEquals("2.0 MB/s", SpeedFormat.format(2L * 1024L * 1024L))
    }

    @Test fun speedMeterComputesWindowedBytesPerSecondAndHandlesRewrite() {
        var now = 0L
        val meter = SpeedMeter(clockMs = { now }, windowMs = 500L)

        // 首次回调只建立窗口，不产生速度
        assertEquals(0L, meter.onProgress(0L))
        now = 250L
        assertEquals(0L, meter.onProgress(256 * 1024L)) // 窗口未满 500ms
        now = 500L
        // 500ms 内新增 512KB → 1024 KB/s ≈ 1048576 B/s
        val bps = meter.onProgress(512 * 1024L)
        assertEquals(1024L * 1024L, bps)
        assertEquals(1024L * 1024L, meter.bytesPerSecond)

        // 下一个窗口：500ms 内新增 4 MB → 8 MB/s
        now = 1000L
        assertEquals(8L * 1024L * 1024L, meter.onProgress(512 * 1024L + 4L * 1024L * 1024L))
        assertEquals("8.0 MB/s", SpeedFormat.format(meter.bytesPerSecond))

        // 服务端忽略 Range 从头重写（累计字节变小）：窗口重置，不出现负数 / 虚高
        now = 1500L
        assertEquals(0L, meter.onProgress(128L * 1024L))
        now = 2000L
        // 500ms 从 128KB 涨到 384KB → 512 KB/s
        assertEquals(512L * 1024L, meter.onProgress(384L * 1024L))

        // reset 后重新开始
        meter.reset()
        now = 3000L
        assertEquals(0L, meter.onProgress(0L))
        now = 3500L
        assertEquals(256L * 1024L, meter.onProgress(128L * 1024L))
    }

    // ============================================================ 测速结果文案 / 排序

    @Test fun probeResultLabelsCoverLatencyUnavailableAndRedirect() {
        val m = MirrorNode("m", "gh-proxy.org", "https://gh-proxy.org/")

        // 直接 206：显示延迟
        assertEquals("106 ms", MirrorProbeResult(m, reachable = true, latencyMs = 106, httpCode = 206, firstCode = 206).label)
        // 跟随 302 后 206：显示「302 → 正常」
        assertEquals(
            "40 ms · 302 → 正常",
            MirrorProbeResult(m, reachable = true, latencyMs = 40, httpCode = 206, firstCode = 302, redirected = true).label,
        )
        // 不可达
        assertEquals("不可用", MirrorProbeResult(m, reachable = false, latencyMs = 6000, error = "timeout").label)
        // 排序键：可达按延迟，不可达排最后
        val slow = MirrorProbeResult(m, reachable = true, latencyMs = 900)
        val fast = MirrorProbeResult(m, reachable = true, latencyMs = 40, firstCode = 302, redirected = true)
        val dead = MirrorProbeResult(m, reachable = false)
        assertTrue(fast.sortKey < slow.sortKey)
        assertTrue(slow.sortKey < dead.sortKey)

        // 排序 + 自动择优顺序（只含可达 id，按延迟升序；不可达保持原顺序排后）
        val a = MirrorProbeResult(MirrorNode("a", "a", "https://a/"), reachable = true, latencyMs = 210)
        val b = MirrorProbeResult(MirrorNode("b", "b", "https://b/"), reachable = true, latencyMs = 40)
        val c = MirrorProbeResult(MirrorNode("c", "c", "https://c/"), reachable = false)
        val d = MirrorProbeResult(MirrorNode("d", "d", "https://d/"), reachable = false)
        val ordered = orderProbeResults(listOf(a, b, c, d))
        assertEquals(listOf("b", "a", "c", "d"), ordered.map { it.mirror.id })
        assertEquals(listOf("b", "a"), mirrorOrderFromProbe(listOf(a, b, c, d)))
        assertEquals(emptyList<String>(), mirrorOrderFromProbe(listOf(c, d)))
    }
}
