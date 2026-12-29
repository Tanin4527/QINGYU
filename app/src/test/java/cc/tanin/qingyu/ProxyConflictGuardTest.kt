package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.OtherProxyKernel
import cc.tanin.qingyu.core.engine.ProxyConflictGuard
import cc.tanin.qingyu.core.model.GeneralConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * TAKEOVER-61：ProxyConflictGuard 扫描注入的 procDir 识别其它代理内核
 * （Box for Root 的 mihomo、sing-box 等），严格排除本应用 cc.tanin.qingyu 自身内核；
 * exclusiveTakeover 默认 true 且兼容旧 JSON 缺字段；关闭时仅记录不结束，
 * 开启时结束并轮询等待退出。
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
    fun exclusiveTakeover_defaultsTrueAndOldJsonMissingFieldFallsBackTrue() {
        assertTrue(GeneralConfig().exclusiveTakeover)
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(GeneralConfig.serializer(), """{"wifiHttpPort":7222}""")
        assertTrue(old.exclusiveTakeover)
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
}
