package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.OtherProxyKernel
import cc.tanin.qingyu.core.engine.ProxyConflictGuard
import cc.tanin.qingyu.core.model.GeneralConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * TAKEOVER-61：ProxyConflictGuard 扫描注入的 procDir 识别其它代理内核
 * （Box for Root 的 mihomo、sing-box 等），严格排除本应用 cc.tanin.qingyu 自身内核；
 * TAKEOVER-70：exclusiveTakeover 默认 false 且兼容旧 JSON 缺字段回落 false
 * （已显式保存的值按原值保留）；关闭时仅记录不结束，开启时结束并轮询等待退出；
 * 发信号前（尤其 SIGKILL 前）复核 cmdline 身份，PID 复用/身份变化一律跳过防误杀。
 */
class ProxyConflictGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun clearDiagLog() {
        DiagLog.clear()
    }

    /** 在假 procDir 下建一个 pid 目录，cmdline 按 /proc 格式以 NUL 分隔。 */
    private fun fakeProc(procDir: File, pid: Int, vararg args: String) {
        val dir = File(procDir, pid.toString()).apply { mkdirs() }
        File(dir, "cmdline").writeBytes(
            (args.joinToString("\u0000") + "\u0000").toByteArray(Charsets.UTF_8),
        )
    }

    private fun seedProcDir(): File {
        val procDir = tmp.newFolder("proc")
        // Box for Root 的 mihomo（root 进程，工作目录在 /data/adb/box）
        fakeProc(procDir, 1001, "/data/adb/box/bin/mihomo", "-d", "/data/adb/box", "-f", "config.yaml")
        // 本应用自身内核：nativeLibraryDir 路径与 filesDir 都含包名，必须严格排除
        fakeProc(
            procDir, 1002,
            "/data/app/~~AbCd/cc.tanin.qingyu-XyZ/lib/arm64/libmihomo.so",
            "-d", "/data/data/cc.tanin.qingyu/files/mihomo", "-f", "config.yaml",
        )
        // 本应用主进程
        fakeProc(procDir, 1003, "cc.tanin.qingyu")
        // 其它内核：sing-box 与经 sh 包装启动的 clash-meta
        fakeProc(procDir, 1004, "/data/adb/sing-box/sing-box", "run", "-c", "config.json")
        fakeProc(procDir, 1005, "sh", "-c", "/data/adb/clash/bin/clash-meta -d /data/adb/clash")
        // 无关进程与仅在参数里提到 mihomo 的进程，不得误判
        fakeProc(procDir, 1006, "/system/bin/logcat", "-s", "mihomo")
        fakeProc(procDir, 1007, "grep", "mihomo", "/data/local/tmp/notes.txt")
        // 空 cmdline（内核线程式）与非数字目录直接跳过
        File(procDir, "1008").mkdirs()
        File(File(procDir, "1008"), "cmdline").writeBytes(ByteArray(0))
        File(procDir, "net").mkdirs()
        return procDir
    }

    @Test
    fun findOtherProxyKernels_identifiesBoxMihomoAndExcludesOwn() {
        val found = ProxyConflictGuard.findOtherProxyKernels(seedProcDir())
        assertEquals(
            listOf(
                OtherProxyKernel(pid = 1001, kernel = "mihomo"),
                OtherProxyKernel(pid = 1004, kernel = "sing-box"),
                OtherProxyKernel(pid = 1005, kernel = "clash-meta"),
            ),
            found,
        )
    }

    @Test
    fun exclusiveTakeover_defaultsFalseAndOldJsonMissingFieldFallsBackFalse() {
        // TAKEOVER-70：默认关，避免启动时无提示强杀其它内核
        assertFalse(GeneralConfig().exclusiveTakeover)
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(GeneralConfig.serializer(), """{"wifiHttpPort":7222}""")
        assertFalse(old.exclusiveTakeover)
        // 已显式保存的 true/false 按原值保留，不被新默认值覆盖
        val on = json.decodeFromString(
            GeneralConfig.serializer(),
            """{"exclusiveTakeover":true}""",
        )
        assertTrue(on.exclusiveTakeover)
        val off = json.decodeFromString(
            GeneralConfig.serializer(),
            """{"exclusiveTakeover":false}""",
        )
        assertEquals(false, off.exclusiveTakeover)
    }

    @Test
    fun takeover_disabledOnlyLogsAndKillsNothing() {
        val procDir = seedProcDir()
        var killCalls = 0
        val result = ProxyConflictGuard.takeoverOtherProxies(
            enabled = false,
            procDir = procDir,
            killPids = { _, _ -> killCalls++ },
        )
        assertEquals(0, killCalls)
        assertEquals(result.found, result.remaining)
        assertTrue(result.found.any { it.pid == 1001 && it.kernel == "mihomo" })
        assertTrue(DiagLog.lines.value.any { it.contains("exclusiveTakeover=false") })
        // 本应用 pid 1002/1003 从不出现在待结束列表里
        assertTrue(result.found.none { it.pid == 1002 || it.pid == 1003 })
    }

    @Test
    fun takeover_enabledKillsOthersAndPollsUntilGone() {
        val procDir = seedProcDir()
        val killed = ArrayList<Pair<List<Int>, Boolean>>()
        val result = ProxyConflictGuard.takeoverOtherProxies(
            enabled = true,
            procDir = procDir,
            killPids = { pids, force ->
                killed.add(pids to force)
                // 模拟进程退出：删掉假 proc 目录，轮询重扫应确认已释放
                pids.forEach { File(procDir, it.toString()).deleteRecursively() }
            },
            pollIntervalMs = 1L,
            termWaitMs = 100L,
            killWaitMs = 100L,
        )
        assertEquals(listOf(listOf(1001, 1004, 1005) to false), killed)
        assertTrue(result.remaining.isEmpty())
        assertTrue(DiagLog.lines.value.any { it.contains("独占接管完成") })
    }

    @Test
    fun takeover_enabledEscalatesToForceKillWhenTermIgnored() {
        val procDir = seedProcDir()
        val killed = ArrayList<Pair<List<Int>, Boolean>>()
        val result = ProxyConflictGuard.takeoverOtherProxies(
            enabled = true,
            procDir = procDir,
            killPids = { pids, force ->
                killed.add(pids to force)
                if (force) pids.forEach { File(procDir, it.toString()).deleteRecursively() }
            },
            pollIntervalMs = 1L,
            termWaitMs = 5L,
            killWaitMs = 100L,
        )
        assertEquals(
            listOf(listOf(1001, 1004, 1005) to false, listOf(1001, 1004, 1005) to true),
            killed,
        )
        assertTrue(result.remaining.isEmpty())
    }

    @Test
    fun takeover_noOtherKernelsIsQuietSuccess() {
        val procDir = tmp.newFolder("proc-empty")
        fakeProc(procDir, 2001, "cc.tanin.qingyu")
        val result = ProxyConflictGuard.takeoverOtherProxies(
            enabled = true,
            procDir = procDir,
            killPids = { _, _ -> error("不应结束任何进程") },
        )
        assertTrue(result.found.isEmpty())
        assertTrue(result.remaining.isEmpty())
    }

    @Test
    fun reverifiedTargets_onlyKeepsUnchangedKernelIdentity() {
        val procDir = tmp.newFolder("proc-reverify")
        // 身份未变：原目标仍是同一个内核
        fakeProc(procDir, 3001, "/data/adb/box/bin/mihomo", "-d", "/data/adb/box")
        // PID 已被无关进程复用
        fakeProc(procDir, 3002, "/system/bin/logcat", "-s", "mihomo")
        // PID 被另一个内核复用（内核名与原目标不一致）
        fakeProc(procDir, 3003, "/data/adb/box/bin/mihomo", "-d", "/data/adb/box")
        // 原进程已退出：pid 目录不存在，cmdline 读不到
        // cmdline 为空（身份不明）
        File(procDir, "3005").mkdirs()
        File(File(procDir, "3005"), "cmdline").writeBytes(ByteArray(0))
        // PID 被本应用自身进程复用
        fakeProc(procDir, 3006, "cc.tanin.qingyu")

        val targets = listOf(
            OtherProxyKernel(pid = 3001, kernel = "mihomo"),
            OtherProxyKernel(pid = 3002, kernel = "mihomo"),
            OtherProxyKernel(pid = 3003, kernel = "sing-box"),
            OtherProxyKernel(pid = 3004, kernel = "clash-meta"),
            OtherProxyKernel(pid = 3005, kernel = "xray"),
            OtherProxyKernel(pid = 3006, kernel = "v2ray"),
        )
        val verified = ProxyConflictGuard.reverifiedTargets(procDir, targets, "SIGKILL")

        // fail-closed：只有身份核对一致的 3001 可结束，其余一律跳过防误杀
        assertEquals(listOf(OtherProxyKernel(pid = 3001, kernel = "mihomo")), verified)
        val log = DiagLog.lines.value.joinToString("\n")
        assertTrue(log.contains("SIGKILL 前身份复核未通过"))
        assertTrue(log.contains("pid=3002"))
        assertTrue(log.contains("pid=3003"))
    }

    @Test
    fun takeover_forceKillSkipsPidReusedByAnotherKernel() {
        val procDir = seedProcDir()
        val killed = ArrayList<Pair<List<Int>, Boolean>>()
        val result = ProxyConflictGuard.takeoverOtherProxies(
            enabled = true,
            procDir = procDir,
            killPids = { pids, force ->
                killed.add(pids to force)
                if (!force) {
                    // 模拟 SIGTERM 后原 mihomo(1001) 已退出、pid 被 sing-box 复用；
                    // 其余目标忽略 SIGTERM 仍存活
                    fakeProc(procDir, 1001, "/data/adb/sing-box/sing-box", "run")
                } else {
                    pids.forEach { File(procDir, it.toString()).deleteRecursively() }
                }
            },
            pollIntervalMs = 1L,
            termWaitMs = 5L,
            killWaitMs = 100L,
        )
        // SIGKILL 前复核：1001 身份已从 mihomo 变为 sing-box（疑似 PID 复用），不得误杀；
        // 身份未变的 1004/1005 照常强杀
        assertEquals(
            listOf(listOf(1001, 1004, 1005) to false, listOf(1004, 1005) to true),
            killed,
        )
        assertEquals(listOf(OtherProxyKernel(pid = 1001, kernel = "sing-box")), result.remaining)
        assertTrue(
            DiagLog.lines.value.any {
                it.contains("SIGKILL 前身份复核未通过") && it.contains("pid=1001")
            },
        )
    }
}
