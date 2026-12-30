package cc.tanin.qingyu.core.engine

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * CONN-124：一条连接归因到的 App（名称 / 包名 / 图标）。
 * 查不到时 [isUnknown] 为 true，界面诚实显示「未知 / 系统」，绝不猜测。
 */
data class AppAttribution(
    val uid: Int = -1,
    val packageName: String? = null,
    val appName: String? = null,
    val icon: Drawable? = null,
) {
    /** 是否未能归因到具体 App。 */
    val isUnknown: Boolean get() = packageName.isNullOrBlank() && appName.isNullOrBlank()

    /** 界面展示名：App 名优先，其次包名，查不到为「未知 / 系统」。 */
    val displayName: String
        get() = appName?.takeIf { it.isNotBlank() }
            ?: packageName?.takeIf { it.isNotBlank() }
            ?: UNKNOWN_DISPLAY

    companion object {
        const val UNKNOWN_DISPLAY = "未知 / 系统"

        /** 未能归因的占位结果。 */
        val UNKNOWN = AppAttribution()
    }
}

/**
 * CONN-124：/proc/net/tcp 与 /proc/net/tcp6 的纯解析（无 Android 依赖，可单测）。
 *
 * 每行格式（内核 proc_net_tcp）：
 * `sl local_address rem_address st tx_queue:rx_queue tr:tm->when retrnsmt uid timeout inode ...`
 * 其中 local_address 为 `IP:PORT`（端口为十六进制），uid 为十进制列。
 */
object ProcNetParser {

    /**
     * 解析一份 /proc/net/tcp（或 tcp6）文本，返回 本地源端口 → uid。
     * 同一端口多行时优先 ESTABLISHED（st=01）的行；表头与畸形行跳过；
     * uid 为 0（root 内核连接等）也保留，由上层映射为「系统」。
     */
    fun parse(content: String): Map<Int, Int> {
        val established = HashMap<Int, Int>()
        val others = HashMap<Int, Int>()
        for (line in content.lineSequence()) {
            val cols = line.trim().split(Regex("\\s+"))
            if (cols.size < 8) continue
            val local = cols[1]
            val portHex = local.substringAfterLast(':', "")
            val port = portHex.toIntOrNull(16) ?: continue
            if (port !in 1..65535) continue
            val uid = cols[7].toIntOrNull() ?: continue
            if (uid < 0) continue
            if (cols[3].equals("01", ignoreCase = true)) {
                established.putIfAbsent(port, uid)
            } else {
                others.putIfAbsent(port, uid)
            }
        }
        // ESTABLISHED 优先覆盖同端口的其它状态行。
        return others + established
    }

    /** 合并 tcp 与 tcp6 两份文本（tcp6 同端口条目不覆盖 tcp 已有条目）。 */
    fun parseAll(tcp: String, tcp6: String): Map<Int, Int> = parse(tcp6) + parse(tcp)
}

/**
 * CONN-124：Root 模式下按本地源端口反查 App 归因。
 *
 * 路径：连接 metadata.uid 已上报时直接映射；否则用 sourcePort 查
 * /proc/net/tcp + /proc/net/tcp6 拿到 uid，再经 PackageManager 映射为
 * App 名称 / 包名 / 图标。/proc 读取在 Root 模式经 `su -c cat`（普通应用
 * 权限读不到其它 App 的条目），非 Root 只尝试直读、读不到就诚实显示未知，
 * 绝不为归因额外弹 Root 授权。端口表带短 TTL 缓存、uid→App 带内存缓存，
 * 避免每帧 WS 都 fork su 或查 PackageManager。
 *
 * 所有方法同步阻塞，调用方请放到 IO 线程。
 */
class ProcNetUidResolver(
    context: Context?,
    private val rootEnabled: Boolean,
    private val procReader: (() -> String)? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val appContext: Context? = context?.applicationContext ?: context

    /** uid → App 归因缓存（图标也在内，进程内复用）。 */
    private val uidCache = ConcurrentHashMap<Int, AppAttribution>()

    @Volatile
    private var portUidMap: Map<Int, Int> = emptyMap()

    @Volatile
    private var portMapFetchedAtMs: Long = 0L

    private val refreshLock = Any()

    /** 按 uid 映射 App；uid<=0 中的 0/1000 视为系统，其余查不到返回未知。 */
    fun resolveByUid(uid: Int): AppAttribution {
        if (uid == 0 || uid == 1000) {
            return AppAttribution(uid = uid, appName = "系统")
        }
        if (uid < 0) return AppAttribution.UNKNOWN
        uidCache[uid]?.let { return it }
        val resolved = lookupPackage(uid)
        // 只缓存成功归因：查不到可能是包刚安装 / PM 暂时不可用，下次再试。
        if (!resolved.isUnknown) uidCache[uid] = resolved
        return resolved
    }

    /** 按本地源端口反查：刷新（或复用 TTL 内）端口表后映射 uid。 */
    fun resolveBySourcePort(sourcePort: Int): AppAttribution {
        if (sourcePort !in 1..65535) return AppAttribution.UNKNOWN
        val uid = refreshedPortMap()[sourcePort] ?: return AppAttribution.UNKNOWN
        return resolveByUid(uid)
    }

    /** 单条连接归因：metadata.uid 优先，其次 sourcePort 反查，最后进程名兜底。 */
    fun resolveFor(conn: MihomoConnection): AppAttribution {
        if (conn.uid > 0) {
            val byUid = resolveByUid(conn.uid)
            if (!byUid.isUnknown) return byUid
        }
        val byPort = resolveBySourcePort(conn.sourcePort)
        if (!byPort.isUnknown) return byPort
        val process = conn.process.trim()
        if (process.isNotBlank()) {
            // 内核上报的进程名/包名本身就是归因证据，如实展示、不冒充 App 名解析成功。
            return AppAttribution(uid = conn.uid, packageName = process)
        }
        return AppAttribution.UNKNOWN
    }

    /**
     * 批量归因一帧快照：只刷新一次端口表，返回 stableKey → 归因。
     * 超过上限的连接不处理（与 UI 保留上限一致，防无谓 su/PM 开销）。
     */
    fun resolveAll(snapshot: MihomoConnections): Map<String, AppAttribution> {
        val conns = snapshot.connections.take(ConnectionsLogPolicy.MAX_RETAINED)
        if (conns.isEmpty()) return emptyMap()
        // 先触发一次端口表刷新，逐条 resolveFor 复用 TTL 缓存。
        if (conns.any { it.uid <= 0 && it.sourcePort in 1..65535 }) refreshedPortMap()
        return conns.associate { it.stableKey to resolveFor(it) }
    }

    /** 清空全部缓存（断开 / 切换模式时调用，避免旧归因串到下一轮连接）。 */
    fun clearCache() {
        uidCache.clear()
        synchronized(refreshLock) {
            portUidMap = emptyMap()
            portMapFetchedAtMs = 0L
        }
    }

    private fun refreshedPortMap(): Map<Int, Int> {
        val now = clockMs()
        if (portMapFetchedAtMs > 0L && now - portMapFetchedAtMs < PORT_MAP_TTL_MS) {
            return portUidMap
        }
        synchronized(refreshLock) {
            val recheck = clockMs()
            if (portMapFetchedAtMs > 0L && recheck - portMapFetchedAtMs < PORT_MAP_TTL_MS) {
                return portUidMap
            }
            val text = runCatching { (procReader ?: ::readProcNet)() }.getOrDefault("")
            // tcp 与 tcp6 已在读取时拼成一份文本，parse 按端口合并即可。
            portUidMap = ProcNetParser.parse(text)
            portMapFetchedAtMs = recheck
            return portUidMap
        }
    }

    private fun lookupPackage(uid: Int): AppAttribution {
        val pm: PackageManager = appContext?.packageManager ?: return AppAttribution(uid = uid)
        val packages = runCatching { pm.getPackagesForUid(uid) }.getOrNull()
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val pkg = packages.firstOrNull() ?: return AppAttribution(uid = uid)
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
        val label = info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        val icon = info?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
        return AppAttribution(uid = uid, packageName = pkg, appName = label, icon = icon)
    }

    /** 读取 /proc/net/tcp + tcp6 全文：Root 经 su，非 Root 直读（读不到返回空）。 */
    private fun readProcNet(): String {
        return if (rootEnabled) readProcNetViaSu() else readProcNetDirect()
    }

    private fun readProcNetDirect(): String {
        val tcp = runCatching { File("/proc/net/tcp").readText() }.getOrDefault("")
        val tcp6 = runCatching { File("/proc/net/tcp6").readText() }.getOrDefault("")
        return tcp + "\n" + tcp6
    }

    private fun readProcNetViaSu(): String {
        return runCatching {
            val process = ProcessBuilder("su", "-c", "cat /proc/net/tcp /proc/net/tcp6 2>/dev/null")
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            val drain = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { reader ->
                        reader.forEachLine { line -> output.appendLine(line) }
                    }
                }
            }
            drain.isDaemon = true
            drain.start()
            val finished = process.waitFor(SU_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                return@runCatching ""
            }
            drain.join(800)
            output.toString()
        }.getOrDefault("")
    }

    companion object {
        /** 端口表缓存 TTL：WS 每秒一帧时最多每 2 秒 fork 一次 su。 */
        const val PORT_MAP_TTL_MS = 2000L

        private const val SU_TIMEOUT_SECONDS = 3L
    }
}
