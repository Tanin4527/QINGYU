package cc.tanin.qingyu.ui

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.Stable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cc.tanin.qingyu.QingyuApp
import cc.tanin.qingyu.core.engine.CoreMeta
import cc.tanin.qingyu.core.engine.CoreRelease
import cc.tanin.qingyu.core.engine.CoreUpdater
import cc.tanin.qingyu.core.engine.CustomYaml
import cc.tanin.qingyu.core.engine.DiagLog
import cc.tanin.qingyu.core.engine.MihomoConnections
import cc.tanin.qingyu.core.engine.MihomoRuntime
import cc.tanin.qingyu.core.engine.ProfileManager
import cc.tanin.qingyu.core.engine.ProfileMeta
import cc.tanin.qingyu.core.engine.ProfileUiSync
import cc.tanin.qingyu.core.engine.CoreProfileInfo
import cc.tanin.qingyu.core.engine.ConfigAudit
import cc.tanin.qingyu.core.engine.PreflightDecision
import cc.tanin.qingyu.core.engine.ProfileCandidate
import cc.tanin.qingyu.core.engine.RuntimeGuardrails
import cc.tanin.qingyu.core.engine.SubscriptionMerger
import cc.tanin.qingyu.core.engine.SyncedProfileUi
import cc.tanin.qingyu.core.engine.TrafficSnapshot
import cc.tanin.qingyu.core.icon.AppIconManager
import cc.tanin.qingyu.core.loon.DefaultTemplate
import cc.tanin.qingyu.core.loon.UriParser
import cc.tanin.qingyu.core.loon.YamlExporter
import cc.tanin.qingyu.core.model.AppState
import cc.tanin.qingyu.core.model.ChainItem
import cc.tanin.qingyu.core.model.Defaults
import cc.tanin.qingyu.core.model.FilterItem
import cc.tanin.qingyu.core.model.DnsConfig
import cc.tanin.qingyu.core.model.GeneralConfig
import cc.tanin.qingyu.core.model.HostMapEntry
import cc.tanin.qingyu.core.model.McpConfig
import cc.tanin.qingyu.core.model.NodeItem
import cc.tanin.qingyu.core.model.ProxyGroup
import cc.tanin.qingyu.core.model.RootOptions
import cc.tanin.qingyu.core.model.RuleItem
import cc.tanin.qingyu.core.model.RuleSetItem
import cc.tanin.qingyu.core.model.RunMode
import cc.tanin.qingyu.core.model.SsidRule
import cc.tanin.qingyu.core.model.SsidTrigger
import cc.tanin.qingyu.core.model.SubItem
import cc.tanin.qingyu.core.model.TailscaleConfig
import cc.tanin.qingyu.core.model.UpdateChannel
import cc.tanin.qingyu.core.parser.ParsedResource
import cc.tanin.qingyu.core.parser.ResourceKind
import cc.tanin.qingyu.core.parser.UniversalResourceParser
import cc.tanin.qingyu.core.adapter.LossReport
import cc.tanin.qingyu.core.adapter.LossItem
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.net.GithubRelease
import cc.tanin.qingyu.core.net.MirrorProbeResult
import cc.tanin.qingyu.core.net.SubscriptionFetcher
import cc.tanin.qingyu.core.net.UpdateDownloadConfig
import cc.tanin.qingyu.core.net.UpdateManager
import cc.tanin.qingyu.core.net.UpdateMirrors
import cc.tanin.qingyu.core.net.mirrorOrderFromProbe
import cc.tanin.qingyu.core.net.orderProbeResults
import cc.tanin.qingyu.core.remote.QingyuRemoteService
import cc.tanin.qingyu.core.remote.RemoteController
import cc.tanin.qingyu.core.remote.RemoteRuntime
import cc.tanin.qingyu.core.remote.RootDaemonInstaller
import cc.tanin.qingyu.core.root.RootManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/**
 * 应用内更新的轻量 UI 状态。
 *
 * 与 [AppState] 分开存放：下载进度每秒要变多次，放进持久化 AppState 会触发整页重组与写盘。
 */
sealed interface UpdateUiState {
    /** 空闲 / 对话框已关闭 */
    data object Idle : UpdateUiState

    /** 正在请求 GitHub Releases */
    data object Checking : UpdateUiState

    /** 当前已是最新版本 */
    data object UpToDate : UpdateUiState

    /** 发现可比当前更新的版本 */
    data class Available(val release: GithubRelease) : UpdateUiState

    /** 正在下载 APK */
    data class Downloading(
        val release: GithubRelease,
        val downloaded: Long = 0L,
        val total: Long = 0L,
        /** v0.3.6：当前来源文案，如「正在通过镜像 gh-proxy.org 下载 v0.3.6…」/「正在通过本机代理下载…」/「正在直连下载…」 */
        val statusText: String = "",
        /** v0.3.6：实时下载速度（字节/秒，0 表示还在起量） */
        val speedBps: Long = 0L,
    ) : UpdateUiState {
        val progress: Float
            get() = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    }

    /** 下载完成，等待安装 */
    data class ReadyToInstall(val file: File, val release: GithubRelease) : UpdateUiState

    /** 正在通过 Root 静默安装（pm install -r） */
    data class InstallingRoot(val release: GithubRelease) : UpdateUiState

    /** 检查 / 下载 / 安装失败 */
    data class Error(val message: String) : UpdateUiState
}

/** v0.3.6：镜像测速 UI 状态（软件更新页「镜像节点 → 测速」）。 */
data class MirrorProbeState(
    val probing: Boolean = false,
    val results: List<MirrorProbeResult> = emptyList(),
) {
    fun resultFor(mirrorId: String): MirrorProbeResult? = results.firstOrNull { it.mirror.id == mirrorId }
}

/** id → 显示名映射（节点与策略组）。列表逐项查表用，避免每次重组都线性扫描 nodes/groups。 */
fun buildItemLabels(state: AppState): Map<String, String> {
    val map = HashMap<String, String>(state.nodes.size + state.groups.size)
    state.nodes.forEach { map[it.id] = it.name }
    state.groups.forEach { map[it.id] = it.name }
    return map
}

/** v0.3.0 内核热更新 UI 状态。 */
sealed interface CoreUiState {
    data object Idle : CoreUiState
    data object Checking : CoreUiState
    data class UpToDate(val release: CoreRelease) : CoreUiState
    data class Available(val release: CoreRelease) : CoreUiState
    data class Downloading(
        val release: CoreRelease,
        val downloaded: Long = 0L,
        val total: Long = 0L,
    ) : CoreUiState {
        val progress: Float
            get() = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    }
    data class Installed(val meta: CoreMeta) : CoreUiState
    data class Error(val message: String) : CoreUiState
}

/** 当前策略组选中的成员 id（失效时回落到第一个成员）。 */
fun selectedItemId(state: AppState, group: ProxyGroup): String {
    val sel = state.groupSelections[group.id]
    if (sel != null && (group.items.contains(sel) || state.groups.any { it.id == sel } || state.nodes.any { it.id == sel })) {
        return sel
    }
    return group.items.firstOrNull() ?: "direct"
}

/**
 * HOTFIX-103：首页出口优先读主入口组（与 PoliciesScreen.preferredMainGroupId 同口径：
 * 名称含「主策略 / 节点选择 / Proxy / 兜底」），否则第一个多成员 select 组；
 * 都没有时才回落到第一个有成员的组，避免死锁在第一个地区组（如香港）。
 */
fun preferredMainExitGroup(groups: List<ProxyGroup>): ProxyGroup? {
    val keywords = listOf("主策略", "节点选择", "proxy", "兜底")
    return groups.firstOrNull { g -> keywords.any { k -> g.name.lowercase().contains(k) } }
        ?: groups.firstOrNull { it.type == "select" && it.items.size > 1 }
        ?: groups.firstOrNull { it.items.isNotEmpty() }
}

/** UI-105：核心组无可用成员时 mihomo 在 /proxies 里回的占位名，以及界面统一的无出口文案。 */
const val COMPATIBLE_EXIT = "COMPATIBLE"
const val NO_AVAILABLE_EXIT_LABEL = "无可用节点 / 代理拉取失败"

/**
 * UI-105：沿主入口组逐层解析真实出口成员键；任一层出现 COMPATIBLE、空选择、
 * 或已失效的旧选择（不在成员里且查无节点 / 组，如订阅拉取失败后残留的旧节点名）
 * 都返回 null，绝不回落到第一个成员伪造健康出口。无显式选择时才用组内首成员
 * （与内核默认选择一致）。
 */
private fun resolveExitMemberKey(state: AppState): String? {
    var group = preferredMainExitGroup(state.groups) ?: return null
    var guard = 0
    while (guard < 8) {
        guard++
        val explicit = state.groupSelections[group.id]?.trim()
        val sel = explicit ?: group.items.firstOrNull()?.trim().orEmpty()
        if (sel.isBlank() || sel.equals(COMPATIBLE_EXIT, ignoreCase = true)) return null
        val asGroup = state.groups.firstOrNull { it.id == sel || it.name == sel }
        if (asGroup != null) {
            group = asGroup
            continue
        }
        val known = sel in group.items ||
            // provider 组在界面侧可能没有成员列表，内核 now 同步回来的真实节点名仍是出口真相。
            group.items.isEmpty() ||
            state.nodes.any { it.id == sel || it.name == sel } ||
            sel.uppercase() in setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")
        return if (known) sel else null
    }
    return null
}

/** 主入口组的当前出口名称（仪表盘「当前节点」）；无可用出口时如实显示无可用节点。 */
fun currentExitLabel(state: AppState): String {
    val sel = resolveExitMemberKey(state) ?: return NO_AVAILABLE_EXIT_LABEL
    return YamlExporter.itemLabel(state, sel)
}

/** 当前出口所属节点（用于延迟 bento 卡片）；无可用出口 / 出口为内置策略时为 null。 */
fun currentExitNode(state: AppState): NodeItem? {
    val sel = resolveExitMemberKey(state) ?: return null
    return state.nodes.firstOrNull { it.id == sel || it.name == sel }
}

/** 真实节点（剔除内置策略占位），与首页节点计数口径一致。 */
private fun realNodes(state: AppState): List<NodeItem> =
    state.nodes.filter { !it.builtin && it.source != "builtin" }

/**
 * ALIVE-112：首页连接态是否必须降级为「连接异常」。
 *
 * ALIVE-109 只在出口标签等于无可用文案时降级；但内核 `now` 仍指向真实节点名
 * （如 Hong Kong 03）时，即使该节点与全部叶子节点都已 `alive=false`、测速全失败，
 * 出口链仍能解析出节点名，首页便继续报「已连接」。因此降级判定不能只看标签：
 * 连接态下出口链解析不出可用成员（COMPATIBLE / 空选择 / 失效旧选择）即为异常；
 * 全局直连模式不依赖代理出口，不因代理节点全死误报。
 * 真实 `alive` 证据由周期同步写入 COMPATIBLE 选择（见 syncLiveProxySelections），
 * 本函数是 Dashboard 顶部标签与主标题共用的唯一判定口径。
 */
fun dashboardExitUnavailable(state: AppState): Boolean {
    if (!state.connected || state.mode == "direct") return false
    return resolveExitMemberKey(state) == null
}

/**
 * ALIVE-112：解析 GET /proxies 中叶子节点的真实 `alive`（名称 → 是否存活）。
 *
 * 只收带显式布尔 `alive` 字段的叶子条目：策略组（select / url-test 等）的 alive
 * 是成员聚合值，不能当叶子计数；DIRECT / REJECT / COMPATIBLE / GLOBAL 等内置占位
 * 永远「存活」，混进来会让「全部叶子 alive=false」永远不成立，必须剔除。
 * 字段缺失 / 类型不对 / 响应不是 JSON 时返回空表，表示「未知」，调用方不得据此降级。
 */
fun parseLeafAlive(body: String): Map<String, Boolean> {
    val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        ?: return emptyMap()
    val proxies = runCatching { root["proxies"]?.jsonObject }.getOrNull() ?: return emptyMap()
    val groupTypes = setOf("select", "selector", "url-test", "urltest", "fallback", "load-balance", "loadbalance", "relay")
    val placeholders = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL")
    val out = HashMap<String, Boolean>()
    for ((key, el) in proxies) {
        val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
        val name = key.trim().ifBlank {
            runCatching { obj["name"]?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim().orEmpty()
        }
        if (name.isBlank() || name.uppercase() in placeholders) continue
        val type = runCatching { obj["type"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            ?.trim()?.lowercase().orEmpty()
        if (type in groupTypes) continue
        val alive = runCatching { obj["alive"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
            ?: continue
        out[name] = alive
    }
    return out
}

/**
 * ALIVE-112：真实 alive 证据是否要求首页强降级。
 *
 * [leafAlive] 为空（未读到 / 字段未知）时返回 false，绝不凭未知误报；
 * 全部叶子 `alive=false` 时为 true；当前出口叶子明确 `alive=false` 时也为 true
 * （select 组不会自动切到备选，出口流量实际已断，不能因别处有活节点报已连接）。
 * [exitLeafName] 为当前出口叶子名（解析不出时传内核 now / 降级前原选择），
 * 出口为 DIRECT 等内置策略或全局直连模式时不降级。
 */
fun liveExitDegraded(state: AppState, leafAlive: Map<String, Boolean>, exitLeafName: String): Boolean {
    if (!state.connected || state.mode == "direct" || leafAlive.isEmpty()) return false
    val exit = exitLeafName.trim()
    if (exit.uppercase() in setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS")) return false
    if (leafAlive.values.none { it }) return true
    return exit.isNotEmpty() && leafAlive[exit] == false
}

/**
 * ALIVE-109：当前真实选中节点所在的地区 / 策略组名（首页「当前节点」卡片点击时传出，
 * 避免为空或固定落到某个地区）。沿主入口组逐层跟随选择，返回直接选中出口节点的那一层组名；
 * 出口无可用（COMPATIBLE 等）时返回出问题那一层组名；链路走不通时回落到包含已选节点的组，
 * 再回落主入口组名，都没有才为空串。
 */
fun currentExitGroupName(state: AppState): String {
    var group = preferredMainExitGroup(state.groups)
    var guard = 0
    while (group != null && guard < 8) {
        guard++
        val explicit = state.groupSelections[group.id]?.trim()
        val sel = explicit ?: group.items.firstOrNull()?.trim().orEmpty()
        if (sel.isBlank() || sel.equals(COMPATIBLE_EXIT, ignoreCase = true)) return group.name
        val asGroup = state.groups.firstOrNull { it.id == sel || it.name == sel }
        if (asGroup != null) {
            group = asGroup
            continue
        }
        // sel 是出口节点（或内置策略）：当前这一层就是它所在的地区 / 策略组。
        return group.name
    }
    val selected = realNodes(state).firstOrNull { node ->
        state.groupSelections.values.any { it == node.id || it == node.name }
    }
    if (selected != null) {
        state.groups.firstOrNull { g -> g.items.any { it == selected.id || it == selected.name } }
            ?.let { return it.name }
    }
    return preferredMainExitGroup(state.groups)?.name.orEmpty()
}

/**
 * ALIVE-109：未连接时「已选节点」的显示名。连接期间内核回 COMPATIBLE 会把选择写成占位名，
 * 断开后绝不能把「无可用节点 / 代理拉取失败」粘连在已选节点上：优先用仍有效的出口链，
 * 其次用任一策略组里仍保存的真实节点选择（用户原本选中的节点），再回落到主入口组链路上的
 * 第一个真实成员 / 第一个真实节点；确实一个真实节点都没有时才显示无可用文案。
 * 仅供未连接展示，连接态的出口真相仍以 [currentExitLabel] 为准，不用本函数伪造健康出口。
 */
fun selectedExitLabel(state: AppState): String {
    resolveExitMemberKey(state)?.let { return YamlExporter.itemLabel(state, it) }
    val reals = realNodes(state)
    if (reals.isEmpty()) return NO_AVAILABLE_EXIT_LABEL
    // 用户原本选中的节点：任一组的保存选择仍指向真实节点时用它（主入口组优先）。
    val mainGroup = preferredMainExitGroup(state.groups)
    val orderedSelections = buildList {
        mainGroup?.let { state.groupSelections[it.id]?.let(::add) }
        addAll(state.groupSelections.values)
    }
    for (sel in orderedSelections) {
        val node = reals.firstOrNull { it.id == sel.trim() || it.name == sel.trim() }
        if (node != null) return node.name
    }
    // 选择已被 COMPATIBLE 覆盖（如连接异常时进程被杀、重启后未连接）：回落主入口组
    // 链路上的第一个真实成员，至少显示用户所在地区的真实节点名而非粘连文案。
    var group = mainGroup
    var guard = 0
    while (group != null && guard < 8) {
        guard++
        val firstReal = group.items.firstNotNullOfOrNull { item ->
            reals.firstOrNull { it.id == item || it.name == item }
        }
        if (firstReal != null) return firstReal.name
        val nextSel = state.groupSelections[group.id]?.trim().orEmpty()
        group = state.groups.firstOrNull { it.id == nextSel || it.name == nextSel }
            ?: group.items.firstNotNullOfOrNull { item ->
                state.groups.firstOrNull { it.id == item || it.name == item }
            }
    }
    return reals.first().name
}

/**
 * 轻羽 ViewModel。
 *
 * 标 @Stable：对外只暴露 StateFlow / SharedFlow 的只读引用（不会原地变更），
 * 让 Compose 能跳过（skip）以 viewModel 为参数的 NavHost / 屏幕 lambda 的无效重组。
 */
@Stable
class QingyuViewModel(application: Application) : AndroidViewModel(application) {

    private val qingyuApp = application as QingyuApp
    private val store = qingyuApp.configStore

    // RULES-142：远程规则集绝不以 Defaults 的 example.com 演示数据起步；
    // 真实列表只来自当前配置档案的 rule-providers / 内核 /providers/rules，
    // 拿不到时诚实为空（仪表盘计数与规则集列表同源于 state.ruleSets）。
    private val _state = MutableStateFlow(AppState(ruleSets = emptyList()))
    val state: StateFlow<AppState> = _state.asStateFlow()

    /** 正在启动内核（等待 su 授权 / /version 校验）的过渡状态；不等于已连接。 */
    private val _connecting = MutableStateFlow(false)
    val connecting: StateFlow<Boolean> = _connecting.asStateFlow()

    /** mihomo 真实流量（/traffic 流式推送）。 */
    val traffic: StateFlow<TrafficSnapshot> = MihomoRuntime.traffic

    /** 最近 24 个流量采样（仪表盘速率图）；未连接时为空。 */
    private val _trafficHistory = MutableStateFlow<List<TrafficSnapshot>>(emptyList())
    val trafficHistory: StateFlow<List<TrafficSnapshot>> = _trafficHistory.asStateFlow()

    /** mihomo 内核真实版本（GET /version）。 */
    val engineVersion: StateFlow<String> = MihomoRuntime.version

    /** mihomo 实时连接（/connections 每 2 秒刷新）。 */
    val connections: StateFlow<MihomoConnections> = MihomoRuntime.connections

    /**
     * TOAST-66：保留给现有 UI 收集的兼容流。实际 Toast 由 [showToast] 统一入口直接弹出
     * （持有引用、cancel 上一条、重复文案节流），不再经此流转发，避免 NavHost 逐条排队
     * 触发系统 Toast 限流（queued 5 toasts）后反馈全部丢失。
     */
    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    /** TOAST-66：最新一条 Toast 引用（仅主线程访问），弹出下一条前先 cancel，避免系统队列堆积。 */
    private var latestToast: Toast? = null
    private var lastToastMessage: String? = null
    private var lastToastAtMs: Long = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    private companion object {
        /** TOAST-66：相同 Toast 文案去重节流窗口。 */
        const val TOAST_DEDUP_WINDOW_MS = 1_200L

        /** RULES-142：来自配置档案 rule-providers 的规则集 id 前缀（区别于用户手动添加）。 */
        const val PROFILE_RULE_SET_ID_PREFIX = "profile-rs:"

        /** RULES-142：解析 rule-providers 时关心的直接子字段。 */
        val RULE_PROVIDER_FIELDS = setOf("type", "behavior", "format", "url", "path", "interval")
    }

    private val _rootStatus = MutableStateFlow<RootManager.RootStatus?>(null)
    val rootStatus: StateFlow<RootManager.RootStatus?> = _rootStatus.asStateFlow()

    /** v0.2.1 远程诊断 / 白名单控制前台服务运行时状态（心跳 / 在线 / 最近错误）。 */
    val remoteState: StateFlow<RemoteRuntime.State> = RemoteRuntime.state

    /** Root 开机常驻守护的实时探测结果（su 探测，不缓存）。 */
    private val _rootDaemonStatus = MutableStateFlow<RootDaemonInstaller.DaemonStatus?>(null)
    val rootDaemonStatus: StateFlow<RootDaemonInstaller.DaemonStatus?> = _rootDaemonStatus.asStateFlow()

    /** v0.2.2：是否正在从链接下载 / 读取配置（导入页按钮状态）。 */
    private val _yamlImporting = MutableStateFlow(false)
    /** 最近一次导入的损失报告，供报告页展示 */
    private val _lastImportReport = MutableStateFlow(LossReport.EMPTY)
    val lastImportReport = _lastImportReport.asStateFlow()

    /** 最近一次导入的概览文字（档案名 / 来源 / 大小 / 行数 / 摘要），供转换报告页「概览」展示。 */
    private val _lastImportSummary = MutableStateFlow("")
    val lastImportSummary = _lastImportSummary.asStateFlow()
    val yamlImporting: StateFlow<Boolean> = _yamlImporting.asStateFlow()

    /** v0.2.3：配置档案列表版本号（增 / 删 / 改 / 激活后自增，供「配置管理与导入」页刷新）。 */
    private val _profileRevision = MutableStateFlow(0)
    val profileRevision: StateFlow<Int> = _profileRevision.asStateFlow()

    /** v0.3.2：「节点」页顶部「当前内核档案」横幅数据（加载 / 将加载的档案与真实节点数、是否与节点列表一致）。 */
    private val _coreProfileInfo = MutableStateFlow<CoreProfileInfo?>(null)
    val coreProfileInfo: StateFlow<CoreProfileInfo?> = _coreProfileInfo.asStateFlow()

    /** v0.3.2：启动前防呆拦截弹窗（null = 无拦截）。 */
    private val _preflight = MutableStateFlow<PreflightDecision?>(null)
    val preflight: StateFlow<PreflightDecision?> = _preflight.asStateFlow()

    /** v0.3.2：预检通过 / 用户选择「仍然启动」/ 一键切换后，通知 Activity 发起 VPN 授权与启动。 */
    private val _connectApproved = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val connectApproved: SharedFlow<Unit> = _connectApproved.asSharedFlow()

    /** v0.3.2：诚实测速拦截提示（当前内核不包含这些节点等），显示在「节点」页顶部。 */
    private val _testNotice = MutableStateFlow<String?>(null)
    val testNotice: StateFlow<String?> = _testNotice.asStateFlow()

    /** v0.3.3：下拉刷新进行中状态（节点页更新订阅 / 策略页全部测速 / 连接页刷新实时连接）。 */
    private val _subsRefreshing = MutableStateFlow(false)
    val subsRefreshing: StateFlow<Boolean> = _subsRefreshing.asStateFlow()

    private val _testingAll = MutableStateFlow(false)
    val testingAll: StateFlow<Boolean> = _testingAll.asStateFlow()

    private val _connectionsRefreshing = MutableStateFlow(false)
    val connectionsRefreshing: StateFlow<Boolean> = _connectionsRefreshing.asStateFlow()

    private val _routeRequests = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 4)
    val routeRequests: SharedFlow<String> = _routeRequests.asSharedFlow()

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    /** v0.3.6：镜像测速状态（5 大内置镜像 + 自定义镜像的延迟 / 可用性）。 */
    private val _mirrorProbe = MutableStateFlow(MirrorProbeState())
    val mirrorProbe: StateFlow<MirrorProbeState> = _mirrorProbe.asStateFlow()

    /** v0.3.0：独立内核热更新状态与已安装热更内核元数据。 */
    private val _coreState = MutableStateFlow<CoreUiState>(CoreUiState.Idle)
    val coreState: StateFlow<CoreUiState> = _coreState.asStateFlow()

    private val _coreMeta = MutableStateFlow<CoreMeta?>(null)
    val coreMeta: StateFlow<CoreMeta?> = _coreMeta.asStateFlow()

    /**
     * ALIVE-109：连接异常（内核 now=COMPATIBLE 或实测全超时）覆盖选择前，用户原本选中的
     * 成员（groupId → 原选择）。断开连接时据此恢复「已选节点」，不让无可用文案粘连；
     * 内核恢复真实 now 时清除对应记录。仅内存保存，不进持久化状态。
     */
    private val preUnavailableSelections = mutableMapOf<String, String>()

    /** ALIVE-109：/proxies 周期同步防重入（上一轮未回来时不叠加请求）。 */
    private val modeSwitchSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val groupSelectSeq = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var liveSyncInFlight = false

    /** 启动自动检查在每个进程里只跑一次（手动检查不受限制）。 */
    private var autoCheckDone = false
    private var updateJob: Job? = null

    /**
     * 持久化写入通道（CONFLATED）：连续快速操作只保留最新快照，且在 IO 线程写入 DataStore，
     * 不再每次 mutate 都在主线程发起一次 JSON 序列化 + 磁盘写。
     */
    private val saveRequests = Channel<AppState>(Channel.CONFLATED)

    init {
        // 仅取首次落盘快照作为初始状态；之后的本地修改以 _state 为准，避免 DataStore 回显覆盖新状态。
        // 在 IO 线程收集，JSON 解码不占用主线程。
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = runCatching { store.state.first() }.getOrNull()
            // v0.2.3：把旧版 filesDir/mihomo/custom_config.yaml 自动迁移为第一个配置档案（幂等）
            val legacy = runCatching {
                ProfileManager.migrateLegacy(qingyuApp, loaded?.customYamlName?.ifBlank { null } ?: "旧版自定义 YAML")
            }.getOrNull()
            if (legacy != null) {
                DiagLog.add("CONFIG", "已将旧版 custom_config.yaml 迁移为配置档案「${legacy.name}」（${legacy.sourceLabel} · ${legacy.sizeLabel}）")
                _profileRevision.value = _profileRevision.value + 1
            }
            if (loaded != null && loaded != _state.value) {
                val running = MihomoRuntime.running.value
                // 连接状态以真实内核为准：上次退出时残留的 connected=true 不保留
                val activeId = loaded.customYamlProfileId.ifBlank {
                    if (loaded.useCustomYaml) legacy?.id ?: "" else ""
                }
                var next = loaded.copy(
                    connected = running,
                    engineReady = running,
                    customYamlProfileId = activeId,
                    // RULES-142：清掉历史版本持久化的 example.com 演示规则集，绝不回落演示数据
                    ruleSets = withoutDemoRuleSets(loaded.ruleSets),
                )
                // v0.3.4：清掉历史版本写进节点列表的机场提示假节点（剩余流量 / 重置时间 / 官网 等）
                val pruned = runCatching { pruneFakeSubNodes(next) }.getOrDefault(next)
                if (pruned !== next) {
                    val removed = next.nodes.size - pruned.nodes.size
                    next = pruned
                    DiagLog.add("SUB", "已清理订阅里的机场提示假节点 $removed 个（剩余流量 / 距离下次重置 等，非真实节点）")
                    saveRequests.trySend(next)
                }
                // v0.3.1：冷启动自动同步当前生效配置档案的真实策略组 / 规则到界面（重启后界面仍显示档案里的真实内容）
                if (next.customYamlEnabled) {
                    val yaml = runCatching {
                        if (activeId.isNotBlank()) ProfileManager.readYaml(qingyuApp, activeId) else CustomYaml.read(qingyuApp)
                    }.getOrDefault("")
                    if (yaml.isNotBlank()) {
                        val synced = runCatching { parseProfileUi(yaml, next) }.getOrNull()
                        if (synced != null) {
                            // RULES-142：即使档案没有 rule-providers 也要同步（ruleSets 诚实为空），
                            // 不能因策略组/规则为空就保留旧列表或演示数据。
                            next = applySyncedProfileUi(next, synced)
                            DiagLog.add("CONFIG", "启动同步：已从当前配置档案读取策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条 · 远程规则集 ${synced.ruleSets.size} 个到界面（筛选策略组已按节点列表 ${next.nodes.size} 个展开）")
                            saveRequests.trySend(next)
                        }
                    }
                }
                _state.value = next
                qingyuApp.updateState(next)
            } else {
                // H-03：全新安装 / 默认配置时 loaded 为 null 或与默认状态相同，也必须把 stateLoaded 置为 true，
                // 否则冷启动深链会永远等不到状态就绪。
                qingyuApp.updateState(_state.value)
            }
            // v0.3.2：计算「当前内核档案」横幅（档案名 / 真实节点数 / 与节点列表是否一致）
            refreshCoreProfileInfo()
            // v0.2.1：已开启远程连接且配置完整时，进入 App 自动拉起远程前台服务（幂等）
            if (loaded != null && loaded.remoteEnabled && RemoteRuntime.isConfigured(loaded)) {
                RemoteController.apply(qingyuApp, loaded)
                // v0.3.4：已安装过 Root 守护但脚本还是旧版（心跳无硬超时）→ 自动静默升级并重启守护
                // v0.3.5：旧版脚本（0.3.4 及以前）自动升级到 0.3.5-ipv4-fallback（curl -4 优先 + 本机代理 7890 兜底）
                // v0.3.10：只要 # QINGYU_DAEMON_VER= 变了（0.3.10-doh-pin：DoH 直连解析 + --resolve 锁死干净 IP）就自动替换并重启
                // v0.3.12：升到 0.3.12-port-dyn（守护动态读取 proxy.port / 探测 7222，不再写死 7890）同样自动无损替换
                // v0.3.13：本版无守护脚本改动，沿用 0.3.12-port-dyn 升级日志不变
                if (loaded.remoteDaemonInstalled && loaded.runMode == RunMode.ROOT) {
                    viewModelScope.launch(Dispatchers.IO) {
                        val upgraded = runCatching {
                            RootDaemonInstaller.upgradeIfOutdated(qingyuApp, loaded.remoteRelayUrl, loaded.remoteDeviceToken)
                        }.getOrDefault(false)
                        if (upgraded) {
                            DiagLog.add("REMOTE", "已自动升级 Root 守护脚本到 v0.3.12（动态代理端口 proxy.port / 7222 探测）")
                        }
                    }
                }
            }
            // v0.2.1：自愈桌面图标别名（已一致则不做任何写入）
            if (loaded != null) runCatching { AppIconManager.apply(qingyuApp, loaded.appIcon) }
            // 先恢复「已下载待安装」的更新包：授权「安装未知应用」时系统会杀进程重启，
            // 回来后无需联网重查 GitHub，直接回到 ReadyToInstall 继续安装。
            val pending = runCatching {
                UpdateManager.findPendingDownloadedUpdate(getApplication<Application>(), Defaults.APP_VERSION)
            }.getOrNull()
            if (pending != null) {
                autoCheckDone = true
                _updateState.value = UpdateUiState.ReadyToInstall(pending.file, pending.release)
                DiagLog.add("UPDATE", "恢复已下载的更新包：${pending.release.tag_name}（${pending.file.name}，${pending.file.length()} 字节），可直接安装")
            } else if (_state.value.autoCheckUpdate && !autoCheckDone) {
                // 启动静默检查更新（只跑一次；离线或失败只记日志，不弹窗不打扰）
                checkForUpdates(manual = false)
            }
            // 以 Root 模式启动时主动请求 Root 授权（Magisk / KernelSU 弹窗）
            if (_state.value.runMode == RunMode.ROOT) requestRootInternal()
        }
        viewModelScope.launch(Dispatchers.IO) {
            _coreMeta.value = runCatching { CoreUpdater.readMeta(qingyuApp) }.getOrNull()
        }
        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                val snapshot = saveRequests.receive()
                runCatching { store.save(snapshot) }
            }
        }
        // 内核真实状态是唯一真相：/version 验证成功 → connected=true；进程退出 / 停止 → connected=false
        viewModelScope.launch {
            MihomoRuntime.running.collect { running ->
                _connecting.value = false
                if (!running) _trafficHistory.value = emptyList()
                if (_state.value.connected != running || _state.value.engineReady != running) {
                    mutate { s ->
                        var next = s.copy(connected = running, engineReady = running)
                        if (!running && preUnavailableSelections.isNotEmpty()) {
                            // ALIVE-109：断开后恢复用户原本选中的节点，「已选节点」不粘连
                            // 连接期间写入的 COMPATIBLE 占位（无可用节点文案）。
                            var selections = next.groupSelections
                            preUnavailableSelections.forEach { (groupId, original) ->
                                val current = selections[groupId]?.trim().orEmpty()
                                if (current.isBlank() || current.equals(COMPATIBLE_EXIT, ignoreCase = true)) {
                                    selections = selections + (groupId to original)
                                }
                            }
                            next = next.copy(groupSelections = selections)
                        }
                        next
                    }
                    if (!running) preUnavailableSelections.clear()
                }
                // v0.3.1：内核运行起来后，从 mihomo /proxies 读取各策略组的实时选择项（now）同步到界面
                // UI-105：内置 / 自定义配置都以内核 /proxies 的 now 为出口真相，不再只同步自定义 YAML。
                if (running) {
                    scrubEstimatedLatency()
                    syncLiveProxySelections()
                }
                // v0.3.2：运行状态变化后刷新「当前内核档案」横幅（运行中 → 以 /proxies 实际加载为准）
                refreshCoreProfileInfo()
            }
        }
        // FEAT-193：TPROXY 下发失败时引擎已停内核并写入失败原因，这里回滚
        // rootOpts.tproxy 开关并明示原因，绝不留假开启态；用户可改走 /dev/tun 重连。
        viewModelScope.launch {
            MihomoRuntime.tproxyFailure.collect { failure ->
                if (failure.isNotBlank() && _state.value.rootOpts.tproxy) {
                    mutate { it.copy(rootOpts = it.rootOpts.copy(tproxy = false)) }
                    addLog("ROOT", "TPROXY 下发失败，开关已回滚为关：$failure")
                    showToast("TPROXY 开启失败，开关已回滚：$failure")
                }
            }
        }
        // ALIVE-109：运行中周期重读 /proxies 的 now。provider 拉取失败 / 节点全死往往发生在
        // 启动同步之后，只在启动时读一次会让首页一直报旧出口「已连接 + 历史延迟」；
        // 周期同步后 now 变 COMPATIBLE 即可降级为连接异常，恢复真实节点也能自动回正。
        viewModelScope.launch {
            while (true) {
                delay(20_000)
                if (MihomoRuntime.running.value) syncLiveProxySelections()
            }
        }
        viewModelScope.launch {
            MihomoRuntime.traffic.collect { sample ->
                if (!MihomoRuntime.running.value) return@collect
                _trafficHistory.value = (_trafficHistory.value + sample).takeLast(24)
            }
        }
        // 远程指令（set_mode / select_proxy）已写入持久化状态：同步到内存 _state，界面立即生效
        viewModelScope.launch {
            RemoteRuntime.stateUpdates.collect { remote ->
                val running = MihomoRuntime.running.value
                _state.value = remote.copy(connected = running, engineReady = running)
                qingyuApp.updateState(_state.value)
            }
        }
    }

    // ------------------------------------------------------------ 基础工具

    private fun uid(prefix: String): String = prefix + "_" + (100000 + Random.nextInt(900000))

    /**
     * TOAST-66：统一 Toast 输出入口（防系统限流）。
     * - 保留最新 Toast 引用，弹出新一条前先 cancel() 上一条，队列里永远至多一条；
     * - 相同文案在 [TOAST_DEDUP_WINDOW_MS]（约 1.2s）内重复触发直接丢弃，不重复排队；
     * - 不同文案立即顶替上一条（最新反馈优先），错误 / 预检 / 切换提示不再被旧 Toast 挤掉；
     * - 可从任意线程调用，实际弹出切回主线程。
     */
    fun showToast(message: String) {
        val text = message.trim()
        if (text.isEmpty()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showToastOnMain(text)
        } else {
            mainHandler.post { showToastOnMain(text) }
        }
    }

    private fun showToastOnMain(text: String) {
        val now = SystemClock.elapsedRealtime()
        if (text == lastToastMessage && now - lastToastAtMs < TOAST_DEDUP_WINDOW_MS) return
        lastToastMessage = text
        lastToastAtMs = now
        latestToast?.cancel()
        latestToast = Toast.makeText(qingyuApp, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    fun clearToast() {
        _toast.value = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            latestToast?.cancel()
            latestToast = null
            lastToastMessage = null
        } else {
            mainHandler.post {
                latestToast?.cancel()
                latestToast = null
                lastToastMessage = null
            }
        }
    }

    override fun onCleared() {
        latestToast?.cancel()
        latestToast = null
        super.onCleared()
    }

    fun addLog(tag: String, message: String) = DiagLog.add(tag, message)
    fun navigateTo(route: String) { _routeRequests.tryEmit(route) }

    /**
     * VM-55：内核未运行时 estimateLatency 只是本地估算（假延迟），只允许进内存状态供界面展示，
     * 绝不能持久化进 DataStore。这里记录 nodeId → (估算前的真实/原有 ms, 估算 ms)，
     * 落盘快照统一把估算值还原为原有 ms；后续任何无关 mutate 也不会把假延迟顺带写盘。
     */
    private val transientEstimatedMs = mutableMapOf<String, Pair<Int, Int>>()

    /** 把估算延迟写进内存状态（不发 saveRequests、不更新可持久化的 latestState）。 */
    private fun applyEstimatedLatency(estimates: Map<String, Int>) {
        if (estimates.isEmpty()) return
        val current = _state.value
        estimates.forEach { (id, ms) ->
            val node = current.nodes.firstOrNull { it.id == id } ?: return@forEach
            val baseline = transientEstimatedMs[id]?.first ?: node.ms
            transientEstimatedMs[id] = baseline to ms
        }
        val next = current.copy(
            nodes = current.nodes.map { n -> estimates[n.id]?.let { n.copy(ms = it) } ?: n },
        )
        if (next == current) return
        _state.value = next
    }

    /**
     * ALIVE-109：连接后清掉与本地估算公式完全一致的 ms（如香港估算基数 29ms）。
     * 这类值是导入 / 订阅刷新时写入的历史估算，不是本次实测，连接态绝不能拿它冒充
     * 实测延迟显示「已连接 + 29ms」；清零后显示「— / 点击全部测速」，实测成功再回写真实值。
     * 真实测速恰好与估算值相同也会被清零，重新测速即可恢复，不会误报健康。
     */
    private fun scrubEstimatedLatency() {
        val current = _state.value
        val scrubbedIds = current.nodes
            .filter { !it.builtin && it.source != "builtin" && it.ms > 0 }
            .filter { it.ms == UriParser.estimateLatency(it.code, it.name) }
            .map { it.id }
            .toSet()
        if (scrubbedIds.isEmpty()) return
        scrubbedIds.forEach { transientEstimatedMs.remove(it) }
        mutate { s ->
            s.copy(nodes = s.nodes.map { if (it.id in scrubbedIds) it.copy(ms = 0) else it })
        }
        addLog("TEST", "连接后清除 ${scrubbedIds.size} 个节点的历史估算延迟，等待实测回写")
    }

    /** 生成可落盘快照：仍显示估算值的节点还原为估算前 ms；ms 已被真实测速等改掉的节点清除估算记录。 */
    private fun snapshotForPersist(state: AppState): AppState {
        if (transientEstimatedMs.isEmpty()) return state
        transientEstimatedMs.keys.retainAll(state.nodes.mapTo(HashSet()) { it.id })
        if (transientEstimatedMs.isEmpty()) return state
        var changed = false
        val nodes = state.nodes.map { n ->
            val entry = transientEstimatedMs[n.id] ?: return@map n
            if (n.ms != entry.second) {
                transientEstimatedMs.remove(n.id)
                n
            } else {
                changed = true
                n.copy(ms = entry.first)
            }
        }
        return if (changed) state.copy(nodes = nodes) else state
    }

    /** FIX-190：节点身份（id + name + builtin）是否变化；ms 等展示字段变化返回 false。 */
    private fun nodeIdentityChanged(before: List<NodeItem>, after: List<NodeItem>): Boolean {
        if (before === after) return false
        if (before.size != after.size) return true
        return before.indices.any { i ->
            val a = before[i]
            val b = after[i]
            a !== b && (a.id != b.id || a.name != b.name || a.builtin != b.builtin)
        }
    }

    private fun mutate(transform: (AppState) -> AppState) {
        // 原子读改写：updateAndGet 内部用 CAS 循环，并发调用不会互相覆盖丢失更新。
        // transform 必须无副作用（CAS 冲突时可能被重复执行）。
        var current: AppState = _state.value
        val next = _state.updateAndGet { cur ->
            current = cur
            transform(cur)
        }
        // 避免「点了没变化」也生成新状态对象、触发整屏重组与写盘。
        if (next == current) return
        // VM-55：latestState 与 DataStore 只接收剥离了估算假延迟的快照。
        val persistable = snapshotForPersist(next)
        qingyuApp.updateState(persistable)
        saveRequests.trySend(persistable)
        // v0.3.4：切换配置档案时清掉旧的诚实测速提示（避免下文提示还在说上一个档案，和上方横幅打架）
        if (next.useCustomYaml != current.useCustomYaml ||
            next.customYamlProfileId != current.customYamlProfileId ||
            next.customYamlName != current.customYamlName
        ) {
            _testNotice.value = null
        }
        // v0.3.2：档案 / 节点 / 策略组 / 订阅变化时刷新「当前内核档案」横幅
        // FIX-190：节点只比身份（id + name + builtin），不比整表。此前测速逐个回写
        // ms 也算「节点变化」，每个节点都触发一次 refreshCoreProfileInfo（IO 线程
        // YAML 合并 + 审计 + 两次内核 HTTP 请求），回写后又以新横幅对象触发节点页
        // 整屏重组；全部测速时形成重组 / 请求风暴。ms 等展示字段变化不影响横幅
        // 口径（档案名 / 节点数 / 是否一致），无需刷新。
        if (next.useCustomYaml != current.useCustomYaml ||
            next.customYamlProfileId != current.customYamlProfileId ||
            next.customYamlName != current.customYamlName ||
            nodeIdentityChanged(current.nodes, next.nodes) ||
            next.groups != current.groups ||
            next.subs != current.subs
        ) {
            refreshCoreProfileInfo()
        }
    }

    // ------------------------------------------------------------ 连接 / 模式

    fun setConnected(connected: Boolean) = mutate { it.copy(connected = connected) }

    fun setConnecting(connecting: Boolean) {
        _connecting.value = connecting
    }

    fun onVpnStatus(connected: Boolean, engine: Boolean, message: String = "") {
        _connecting.value = false
        val prev = _state.value
        if (prev.connected != connected || prev.engineReady != engine) {
            mutate { it.copy(connected = connected, engineReady = engine) }
        }
        if (message.isNotBlank()) {
            addLog("VPN", message)
            showToast(message)
        }
    }

    /** v0.3.3：全局触感震动反馈开关（设置 → 外观与主题）；持久化在 AppState.hapticsEnabled。 */
    fun setHapticsEnabled(enabled: Boolean) {
        mutate { it.copy(hapticsEnabled = enabled) }
        addLog("APP", if (enabled) "已开启触感震动反馈" else "已关闭触感震动反馈")
    }

    // ------------------------------------------------------------ v0.3.2 启动前防呆（Pre-flight Guardrail）

    /**
     * 点击连接（仪表盘电源键 / `qingyu://on`）先跑预检：
     * - 当前配置 0 节点且 0 proxy-providers，或全部是示例占位节点，或节点极少（<=2）而另有更多真实节点的档案
     *   → 不直接启动，弹出防呆弹窗（一键切换到有节点的档案 / 仍然启动）；
     * - 预检通过 → 通过 [connectApproved] 通知 Activity 发起 VPN 授权并启动内核。
     */
    fun requestConnectPreflight() {
        viewModelScope.launch {
            val preflight = withContext(Dispatchers.IO) {
                runCatching { computePreflightDecision(_state.value) }.getOrNull()
            }
            val decision = preflight?.first
            if (decision == null) {
                _preflight.value = null
                // TOAST-66：零规则 / 规则集空加载为非阻塞提示——先 Toast 提醒（已节流去重），再照常启动
                preflight?.second?.let { showToast(it) }
                _connectApproved.tryEmit(Unit)
            } else {
                addLog("PREFLIGHT", "启动前防呆拦截（${decision.reason}）：${decision.title} · ${decision.message.replace('\n', ' ')}")
                addLog("PREFLIGHT", "mihomo 实际将加载：${decision.activeName}（${decision.activeAudit.summary}，proxy-providers ${decision.activeAudit.providerCount} 个）")
                // v0.3.4：弹窗已经显示标题，不再重复弹一遍底部 Toast
                _preflight.value = decision
            }
        }
    }

    /** 关闭防呆弹窗（不启动）。 */
    fun dismissPreflight() {
        _preflight.value = null
    }

    /** 防呆弹窗里「仍然启动」：用户明确知道无节点 / 示例节点仍要启动。 */
    fun preflightProceedAnyway() {
        _preflight.value = null
        addLog("PREFLIGHT", "用户选择「仍然启动」（忽略防呆提醒）")
        _connectApproved.tryEmit(Unit)
    }

    /** 防呆弹窗里一键「切换到有节点的档案并启动」：先激活档案并同步界面，再发起启动。 */
    fun preflightSwitchAndConnect(profileId: String) {
        _preflight.value = null
        if (profileId.isBlank()) {
            _connectApproved.tryEmit(Unit)
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val meta = ProfileManager.get(qingyuApp, profileId) ?: error("配置档案不存在（id=$profileId）")
                    val yaml = ProfileManager.activate(qingyuApp, profileId).getOrThrow()
                    Triple(meta, yaml, parseProfileUi(yaml, _state.value, meta.name))
                }
            }
            res.onSuccess { (meta, yaml, synced) ->
                mutate { s ->
                    applySyncedProfileUi(
                        s.copy(useCustomYaml = true, customYamlName = meta.name, customYamlProfileId = meta.id),
                        synced,
                    )
                }
                _profileRevision.value = _profileRevision.value + 1
                addLog("CONFIG", "预检一键切换：已激活有节点的档案「${meta.name}」（${meta.sourceLabel} · ${meta.sizeLabel}）")
                if (synced.groupCount > 0 || synced.ruleCount > 0) {
                    addLog("CONFIG", "已同步策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条到界面")
                }
                syncLiveProxySelections()
                val audit = RuntimeGuardrails.auditConfig(yaml)
                if (audit.isEmpty) {
                    addLog("PREFLIGHT", "预检切换后「${meta.name}」仍没有可用节点（0 个节点、0 个订阅），已取消启动")
                    showToast("「${meta.name}」没有可用节点，未启动")
                    refreshCoreProfileInfo()
                } else {
                    addLog("PREFLIGHT", "预检一键切换完成：即将用「${meta.name}」启动（${audit.summary}）")
                    showToast("已切换到「${meta.name}」，正在启动…")
                    refreshCoreProfileInfo()
                    _connectApproved.tryEmit(Unit)
                }
            }.onFailure { e ->
                val msg = e.message ?: "未知错误"
                addLog("PREFLIGHT", "预检一键切换失败：$msg")
                showToast("切换失败：$msg")
            }
        }
    }

    fun dismissTestNotice() {
        _testNotice.value = null
    }

    /** 当前激活配置快照：名称 / YAML 文本 / 是否内置配置。 */
    private fun activeConfigSnapshot(state: AppState): Triple<String, String, Boolean> {
        return if (state.useCustomYaml) {
            val id = state.customYamlProfileId
            val meta = if (id.isNotBlank()) ProfileManager.get(qingyuApp, id) else null
            val name = state.customYamlName.ifBlank { meta?.name ?: "自定义配置" }
            val yaml = if (id.isNotBlank()) ProfileManager.readYaml(qingyuApp, id) else CustomYaml.read(qingyuApp)
            Triple(name, yaml, false)
        } else {
            Triple("内置示例配置", YamlExporter.buildYaml(state), true)
        }
    }

    private fun activeProfileDisplayName(): String {
        val s = _state.value
        return if (s.useCustomYaml) s.customYamlName.ifBlank { "自定义配置" } else "内置示例配置"
    }

    /** 返回（拦截决策，零规则 / 规则集空加载的非阻塞告警）；决策为 null 时告警以 Toast 提示后照常启动。 */
    private fun computePreflightDecision(state: AppState): Pair<PreflightDecision?, String?> {
        val (activeName, activeYaml, builtIn) = activeConfigSnapshot(state)
        val audit = RuntimeGuardrails.auditConfig(activeYaml)
        val pool = SubscriptionMerger.poolOf(state)
        val hasPool = pool.nodes.isNotEmpty()
        val mergeable = !builtIn && SubscriptionMerger.isShellConfig(audit) && hasPool
        val subName = state.subs.firstOrNull { it.active }?.name.orEmpty()
        val uiNodeCount = state.nodes.count { !it.builtin }
        val listSource = when {
            subName.isNotBlank() && uiNodeCount > 0 -> "活跃订阅「$subName」"
            builtIn -> "内置示例节点"
            else -> "界面节点列表"
        }
        if (mergeable) {
            // v0.3.4：Loon 式「配置壳 + 订阅池」——不再把它们当成「不一致」去拦，启动时会自动合体
            DiagLog.add(
                "PREFLIGHT",
                "配置模板「$activeName」+ 订阅池「${pool.subName}」真实节点（${pool.nodes.size} 个）：启动时将自动合体运行（保留模板策略组与规则）"
            )
        } else if (!builtIn && state.customYamlName.isNotBlank() && subName.isNotBlank() && subName != state.customYamlName) {
            // 节点一致性提醒：明确日志写出 mihomo 实际加载的是哪个配置（与「节点」页列表来源可能不一致）
            DiagLog.add(
                "PREFLIGHT",
                "节点一致性提醒：mihomo 将加载档案「$activeName」（${audit.summary}），而「节点」页节点来自$listSource（$uiNodeCount 个）" +
                    "——两者不一致，测速只会对当前内核里真实存在的节点生效"
            )
        }
        DiagLog.add("PREFLIGHT", "启动前预检：mihomo 将加载「$activeName」（${audit.summary}，proxy-providers ${audit.providerCount} 个，rules ${audit.ruleCount} 条，rule-providers ${audit.ruleProviderCount} 个）")
        val emptyRulesWarning = RuntimeGuardrails.emptyRulesWarning(activeName, audit)
        if (emptyRulesWarning != null) {
            DiagLog.add("PREFLIGHT", "规则集空加载风险：$emptyRulesWarning")
        }
        val alternatives = ProfileManager.list(qingyuApp)
            .filter { !(state.useCustomYaml && it.id == state.customYamlProfileId) }
            .mapNotNull { meta ->
                val y = ProfileManager.readYaml(qingyuApp, meta.id)
                if (y.isBlank()) null else ProfileCandidate(meta.id, meta.name, RuntimeGuardrails.auditConfig(y))
            }
        return RuntimeGuardrails.preflightDecision(activeName, audit, alternatives, hasSubscriptionPool = hasPool) to emptyRulesWarning
    }

    /** 重新计算「当前内核档案」横幅（在 IO 线程读档案 / 请求 `/proxies`）。 */
    private fun refreshCoreProfileInfo() {
        val snapshot = _state.value
        viewModelScope.launch {
            val info = runCatching {
                withContext(Dispatchers.IO) { computeCoreProfileInfo(snapshot) }
            }.getOrNull()
            if (info != null) _coreProfileInfo.value = info
        }
    }

    private fun computeCoreProfileInfo(state: AppState): CoreProfileInfo {
        val running = MihomoRuntime.running.value
        val (name, yaml, builtIn) = activeConfigSnapshot(state)
        // v0.3.4：按「真正会写进 mihomo 的配置」统计——配置壳会自动并入订阅池真实节点，避免误报「与节点列表不一致」
        val merged = if (!builtIn && yaml.isNotBlank()) {
            runCatching { SubscriptionMerger.mergeForState(yaml, state, name) }.getOrNull()
        } else null
        val effectiveYaml = if (merged != null && merged.merged) merged.yaml else yaml
        val audit = if (effectiveYaml.isBlank()) {
            ConfigAudit()
        } else {
            RuntimeGuardrails.auditConfig(effectiveYaml)
        }
        val uiNodes = state.nodes.filter { !it.builtin }
        // UI-105：运行中以 /proxies 实际加载为准实时计数——proxy-providers 拉回的节点
        // 不在静态 YAML 的 proxies: 里，静态审计会把摘要报成「0 个节点」。
        // /proxies 的 key 含策略组与内置出站，剔除组名（fetchProxiesNow 的 key）与
        // DIRECT / REJECT / COMPATIBLE 等内置名后，余下即内核真实节点。
        var liveAudit = audit
        val loaded: Set<String> = if (running) {
            val api = MihomoRuntime.activeApi()
            val live = api?.let { it.fetchProxyNames().getOrNull() }
            if (!live.isNullOrEmpty()) {
                val groupNames = api?.fetchProxiesNow()?.getOrNull()?.keys.orEmpty()
                val builtinNames = setOf(
                    "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
                )
                val liveNodeNames = live.filterNot {
                    it in groupNames || it.uppercase() in builtinNames
                }
                if (liveNodeNames.isNotEmpty()) {
                    liveAudit = audit.copy(
                        proxyCount = maxOf(audit.proxyCount, liveNodeNames.size),
                        proxyNames = (audit.proxyNames + liveNodeNames).distinct(),
                    )
                }
                live
            } else {
                audit.proxyNames.toSet()
            }
        } else {
            audit.proxyNames.toSet()
        }
        val matched = uiNodes.count { it.name in loaded }
        val listProfile = state.subs.firstOrNull { it.active }?.name.orEmpty()
        return CoreProfileInfo(
            name = name,
            isBuiltIn = builtIn,
            running = running,
            audit = liveAudit,
            uiNodeCount = uiNodes.size,
            matchedUiNodeCount = matched,
            listProfileName = listProfile,
            mergedSubName = if (merged != null && merged.merged) merged.subName else "",
            mergedNodeCount = if (merged != null && merged.merged) merged.mergedNodeNames.size else 0,
        )
    }

    fun setMode(mode: String) {
        if (mode !in setOf("rule", "global", "direct")) return
        val prevMode = _state.value.mode
        val seq = modeSwitchSeq.incrementAndGet()
        mutate { it.copy(mode = mode) }
        addLog("MODE", "分流模式 → ${Defaults.modeLabels[mode] ?: mode}")
        val api = MihomoRuntime.activeApi()
        if (api == null) {
            showToast("已切换：${Defaults.modeLabels[mode] ?: mode}" + if (!_state.value.connected) "（连接后生效）" else "")
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { api.updateMode(mode) }
            if (modeSwitchSeq.get() != seq) return@launch
            res.onSuccess {
                addLog("MODE", "mihomo 控制器已切换 mode → $mode")
                showToast("已切换：${Defaults.modeLabels[mode] ?: mode}")
                if (mode == "global") {
                    val mainExit = preferredMainExitGroup(_state.value.groups)
                    val target = mainExit?.name?.takeIf { it.isNotBlank() }
                        ?: currentExitNode(_state.value)?.name
                    if (!target.isNullOrBlank()) {
                        withContext(Dispatchers.IO) { api.selectProxy("GLOBAL", target) }
                            .onSuccess { addLog("MODE", "全局模式已同步 GLOBAL → $target") }
                            .onFailure { e -> addLog("MODE", "同步 GLOBAL 失败：${e.message ?: "无响应"}") }
                    }
                }
            }.onFailure { e ->
                if (modeSwitchSeq.get() == seq && _state.value.mode == mode) {
                    mutate { it.copy(mode = prevMode) }
                }
                addLog("MODE", "mihomo 控制器切换模式失败：${e.message ?: "控制器无响应"}，已回滚")
                showToast("切换模式失败，已回滚：${e.message ?: "控制器无响应"}")
            }
        }
    }

    fun setTheme(theme: String) {
        if (theme !in setOf("auto", "light", "dark")) return
        mutate { it.copy(theme = theme) }
    }

    /** v0.3.0：底部导航 Tab 排序（settings 固定最后，始终可见；上移 / 下移一位）。 */
    fun moveTab(route: String, delta: Int) {
        if (route == "settings") { showToast("「设置」固定显示，不能移动"); return }
        mutate { s ->
            val current = normalizeTabOrder(s.tabOrder)
            val reorderable = current.filter { it != "settings" }
            val idx = reorderable.indexOf(route)
            if (idx < 0) return@mutate s
            val to = (idx + delta).coerceIn(0, reorderable.lastIndex)
            if (to == idx) return@mutate s
            val list = reorderable.toMutableList()
            val item = list.removeAt(idx)
            list.add(to, item)
            s.copy(tabOrder = list + "settings")
        }
        addLog("APP", "底部导航顺序已调整：${normalizeTabOrder(_state.value.tabOrder).joinToString(" → ") { Defaults.TAB_LABELS[it] ?: it }}")
    }

    /** 规范 Tab 顺序：只保留已知路由、去重、补齐缺失项，settings 固定放最后。 */
    fun normalizeTabOrder(raw: List<String>): List<String> {
        val known = Defaults.TAB_ROUTES.filter { it != "settings" }
        val seen = raw.filter { it in known }.distinct()
        val ordered = seen + known.filter { it !in seen }
        return ordered + "settings"
    }

    fun setChartType(type: String) {
        if (type !in setOf("line", "bar")) return
        mutate { it.copy(chartType = type) }
    }

    /** 折线 / 柱状切换（由 ViewModel 自己读当前值，UI 回调不再捕获 state）。 */
    fun toggleChartType() {
        mutate { it.copy(chartType = if (it.chartType == "bar") "line" else "bar") }
    }

    fun setRunMode(runMode: RunMode) {
        mutate { it.copy(runMode = runMode) }
        addLog("MODE", "运行模式 → ${if (runMode == RunMode.ROOT) "Root" else "免 Root"}")
        showToast("运行模式：${if (runMode == RunMode.ROOT) "Root" else "免 Root"}")
        // 切到 Root 模式时主动请求授权（Magisk / KernelSU 弹窗）
        if (runMode == RunMode.ROOT) requestRoot()
    }

    fun setRootOpt(key: String, value: Boolean) {
        if (_state.value.runMode != RunMode.ROOT) {
            showToast("当前为免 Root 模式，切换到 Root 后可配置")
            return
        }
        if (key == "tproxy") {
            // FEAT-193：TPROXY 真接通。开启须已有 Root 授权，否则不落开关、
            // 明示降级路径（/dev/tun 或免 Root 端口模式），不静默失败；
            // 规则在连接时由引擎下发（内核就绪后），下发失败自动回滚本开关。
            if (value && _rootStatus.value?.available != true) {
                showToast("未获得 Root 授权，TPROXY 未开启：请先点「授权」，或走 /dev/tun / 免 Root 端口模式")
                addLog("ROOT", "TPROXY 开启被拒：Root 未授权（rootStatus=${_rootStatus.value?.detail ?: "未检测"}），开关保持关闭，降级走 /dev/tun 或免 Root 端口模式")
                return
            }
            mutate { it.copy(rootOpts = it.rootOpts.copy(tproxy = value)) }
            if (value) {
                addLog("ROOT", "TPROXY → 开：连接时写入 tproxy-port 并下发 iptables QINGYU_TPROXY 链，与 /dev/tun 互斥${if (_state.value.connected) "；当前连接仍走原路径，断开重连后生效" else ""}")
                showToast(if (_state.value.connected) "TPROXY 已开启，断开重连后生效（与 TUN 互斥）" else "TPROXY 已开启，连接时下发规则")
            } else {
                // 关闭即清理已下发规则（幂等）；当前连接的内核仍监听 tproxy-port
                // 但不再接管流量，须断开重连切回 /dev/tun。
                val wasApplied = MihomoRuntime.tproxyApplied.value
                if (wasApplied) {
                    viewModelScope.launch {
                        val removed = withContext(Dispatchers.IO) { RootManager.removeTproxy() }
                        if (removed.success) {
                            MihomoRuntime.setTproxyApplied(false)
                        } else {
                            addLog("ROOT", "TPROXY 关闭时清理规则未确认：${removed.detail}")
                            showToast("TPROXY 已关闭，但规则清理未确认：${removed.detail}")
                        }
                    }
                }
                addLog("ROOT", "TPROXY → 关：${if (wasApplied) "已清理 iptables QINGYU_TPROXY 链，" else ""}断开重连后切回 /dev/tun 直开 TUN")
                showToast("TPROXY 已关闭，断开重连后切回 TUN")
            }
            return
        }
        mutate { s ->
            val o: RootOptions = s.rootOpts
            val next = when (key) {
                "mitm" -> o.copy(mitm = value)
                "sysCa" -> o.copy(sysCa = value)
                "tproxy" -> o.copy(tproxy = value)
                "pinBypass" -> o.copy(pinBypass = value)
                else -> o
            }
            s.copy(rootOpts = next)
        }
        addLog("ROOT", "Root 选项 $key → ${if (value) "开" else "关"}")
    }

    fun checkRoot() {
        showToast("正在检测 su…")
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) { RootManager.checkRoot() }
            _rootStatus.value = status
            showToast(status.detail)
        }
    }

    /** 主动请求 Root 授权：执行 su -c id，Magisk / KernelSU 会弹出授权提示（最长等 30 秒）。 */
    fun requestRoot() {
        showToast("正在请求 Root 授权（请留意 Magisk / KernelSU 弹窗）…")
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) { RootManager.requestRoot() }
            _rootStatus.value = status
            showToast(status.detail)
        }
    }

    private fun requestRootInternal() {
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) { RootManager.requestRoot() }
            _rootStatus.value = status
        }
    }

    // ------------------------------------------------------------ 策略组

    fun selectGroupItem(groupId: String, itemId: String) {
        // v0.3.1：同步出来的策略组 id 就是真实组名（与 mihomo 控制器 /proxies/{name} 一致）；这里也兼容按组名查找
        val group = _state.value.groups.firstOrNull { it.id == groupId }
            ?: _state.value.groups.firstOrNull { it.name == groupId }
        if (group == null) {
            // UI-105：切换失败必须明确提示，不再静默吞掉。
            showToast("切换失败：未找到策略组「$groupId」")
            addLog("POLICY", "切换失败：未找到策略组「$groupId」")
            return
        }
        if (cc.tanin.qingyu.core.policy.PolicyDisplay.isAutoGroupType(group.type)) {
            val shortType = cc.tanin.qingyu.core.policy.PolicyDisplay.shortTypeLabel(group.type)
            showToast("「${group.name}」为${shortType}组，由内核自动决定，不可手动切换")
            addLog("POLICY", "忽略手动切换：${group.name} 为自动策略组（${group.type}）")
            return
        }
        if (itemId.isBlank() || itemId.equals(COMPATIBLE_EXIT, ignoreCase = true)) {
            showToast("切换失败：该组当前无可用节点，请先更新订阅或切换配置档案")
            addLog("POLICY", "切换失败：${group.name} 无可用节点（目标=$itemId）")
            return
        }
        // VM-55：先记录切换前的选择，内核 selectProxy 失败时回滚，避免界面与内核实际选择不一致。
        val prevSelection = _state.value.groupSelections[group.id]
        // ALIVE-112：用户手动切换即放弃此前的连接异常降级锁存，新选择由下一次
        // alive 同步重新判定，避免周期同步把手动选择又压回 COMPATIBLE。
        preUnavailableSelections.remove(group.id)
        mutate { it.copy(groupSelections = it.groupSelections + (group.id to itemId)) }
        val label = YamlExporter.itemLabel(_state.value, itemId)
        addLog("POLICY", "${group.name} → $label")
        // 内核运行中：通过 REST 控制器 PUT /proxies/{group.name} 实时切换（路径段用真实组名）
        val api = MihomoRuntime.activeApi()
        if (api == null) {
            if (_state.value.connected) {
                // 已连接但控制器不可用：回滚并明确报错，不假报已切换。
                mutate { s ->
                    s.copy(
                        groupSelections = if (prevSelection == null) {
                            s.groupSelections - group.id
                        } else {
                            s.groupSelections + (group.id to prevSelection)
                        },
                    )
                }
                addLog("POLICY", "切换失败：控制器未连接，已回滚 ${group.name} 的选择")
                showToast("切换失败：控制器未连接，已回滚选择")
            } else {
                showToast("${group.name} 已选 $label（连接后生效）")
            }
            return
        }
        val memberName = YamlExporter.groupItemLabel(_state.value, itemId)
        val seq = (groupSelectSeq[group.id] ?: 0L) + 1L
        groupSelectSeq[group.id] = seq
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { api.selectProxy(group.name, memberName) }
            if (groupSelectSeq[group.id] != seq) return@launch
            res.onSuccess {
                // UI-105：成功提示等内核确认后再弹，失败时用户只看到失败原因。
                showToast("${group.name} 已切至 $label")
                addLog("POLICY", "mihomo 控制器已切换 ${group.name} → $memberName")
                if (_state.value.mode == "global") {
                    val mainExit = preferredMainExitGroup(_state.value.groups)
                    if (mainExit != null && mainExit.id == group.id && !group.name.equals("GLOBAL", ignoreCase = true)) {
                        withContext(Dispatchers.IO) { api.selectProxy("GLOBAL", group.name) }
                    }
                }
                // v0.2.3：策略切换时关闭连接（Loon 高级配置 disconnect-on-policy-change）
                if (_state.value.general.closeConnOnSwitch) {
                    api.closeAllConnections().onSuccess {
                        addLog("POLICY", "策略切换时关闭连接：已断开全部活跃连接，新策略立即生效")
                    }.onFailure { e ->
                        addLog("POLICY", "策略切换时关闭连接失败：${e.message ?: "控制器无响应"}")
                    }
                }
            }.onFailure { e ->
                // VM-55：回滚到 prevSelection（无旧选择则移除该组选择键）；
                // 若等待期间用户已改选其他成员，不覆盖更新的选择。
                if (groupSelectSeq[group.id] == seq && _state.value.groupSelections[group.id] == itemId) {
                    mutate { s ->
                        s.copy(
                            groupSelections = if (prevSelection == null) {
                                s.groupSelections - group.id
                            } else {
                                s.groupSelections + (group.id to prevSelection)
                            },
                        )
                    }
                }
                addLog("POLICY", "mihomo 控制器切换失败：${e.message ?: "控制器无响应"}，已回滚 ${group.name} 的选择")
                showToast("内核切换失败，已回滚选择：${e.message ?: "控制器无响应"}")
            }
        }
    }

    fun selectNode(id: String) {
        val state = _state.value
        val targetName = state.nodes.firstOrNull { it.id == id }?.name
            ?: state.groups.firstOrNull { it.id == id }?.name
        if (targetName == null) {
            showToast("未找到节点或策略组：$id")
            return
        }
        // NODE-63：优先选「包含目标节点」的 select 组，避免盲落第一个 select 组——
        // 目标不在该组成员里时切换对内核无意义（成员键可能是内部 id、真实节点名或
        // DIRECT / REJECT 等 mihomo 名称，三种口径都算包含）。
        val itemKeys = listOf(id, targetName, YamlExporter.groupItemLabel(state, id)).distinct()
        val keywords = listOf("主策略", "节点选择", "手动选择", "proxy", "select")
        fun ProxyGroup.hasKeyword(): Boolean =
            keywords.any { k -> name.lowercase().contains(k) || this.id.lowercase().contains(k) }
        val containingSelect = state.groups.filter { g ->
            g.type.equals("select", ignoreCase = true) && g.items.any { it in itemKeys }
        }
        // 含目标的 select 组里关键词命中的优先，其次任一含目标的 select 组；
        // 没有含目标的 select 组时回落 VM-55 口径：关键词组 → 第一个 select 组 → 第一个组。
        val mainGroup = containingSelect.firstOrNull { it.hasKeyword() }
            ?: containingSelect.firstOrNull()
            ?: state.groups.firstOrNull { it.hasKeyword() }
            ?: state.groups.firstOrNull { it.type.equals("select", ignoreCase = true) }
            ?: state.groups.firstOrNull()
        if (mainGroup == null) {
            // UI-105：无可用策略组时明确提示，不再静默无反应。
            showToast("切换失败：当前没有可用的策略组，请先导入配置或更新订阅")
            addLog("POLICY", "切换失败：无可用策略组（目标=$targetName）")
            return
        }
        // 优先写入与 group.items 匹配的键；都不匹配时才回落内部 id。
        val itemKey = itemKeys.firstOrNull { it in mainGroup.items } ?: id
        selectGroupItem(mainGroup.id, itemKey)
    }

    fun addGroup(name: String, type: String) {
        if (name.isBlank()) { showToast("请输入策略组名称"); return }
        val firstMember = _state.value.groups.firstOrNull()?.items?.firstOrNull()
            ?: _state.value.nodes.firstOrNull { !it.builtin }?.id
            ?: "direct"
        val g = ProxyGroup(id = uid("g"), name = name.trim(), type = type, items = listOf(firstMember))
        mutate { it.copy(groups = it.groups + g, groupSelections = it.groupSelections + (g.id to firstMember)) }
        addLog("POLICY", "新建策略组：${g.name} · $type")
        showToast("已新建策略组")
    }

    fun deleteGroup(groupId: String) {
        val state = _state.value
        if (state.groups.size <= 1) { showToast("至少保留一个策略组"); return }
        val target = state.groups.firstOrNull { it.id == groupId } ?: return
        val remaining = state.groups.filter { it.id != groupId }
        val fallback = remaining.first().id
        mutate { s ->
            s.copy(
                groups = remaining,
                groupSelections = s.groupSelections - groupId,
                rules = s.rules.map { if (it.action == "proxy" && it.target == groupId) it.copy(target = fallback) else it },
                ruleSets = s.ruleSets.map { if (it.action == "proxy" && it.target == groupId) it.copy(target = fallback) else it },
            )
        }
        addLog("POLICY", "删除策略组：${target.name}")
        showToast("已删除策略组")
    }

    /** v0.3.0：完整编辑策略组（名称 / 类型 / url / interval / tolerance / maxTimeout / algorithm / 成员）。 */
    fun updateGroup(updated: ProxyGroup) {
        val name = updated.name.trim()
        if (name.isBlank()) { showToast("请输入策略组名称"); return }
        mutate { s ->
            // v0.3.1：自定义配置同步来的策略组成员是 YAML 里的真实节点名（不在 state.nodes 里），编辑时原样保留
            val validItems = updated.items.filter { id ->
                id.isNotBlank() && id != updated.id &&
                    (s.useCustomYaml || id == "direct" || s.nodes.any { it.id == id } || s.groups.any { it.id == id })
            }.distinct().ifEmpty { listOf("direct") }
            val next = updated.copy(
                name = name,
                items = validItems,
                url = updated.url.trim().ifBlank { "http://cp.cloudflare.com/generate_204" },
                interval = updated.interval.coerceIn(10, 86400),
                tolerance = updated.tolerance.coerceIn(0, 10000),
                maxTimeout = updated.maxTimeout.coerceIn(100, 60000),
            )
            val sel = s.groupSelections[next.id]
            val selections = if (sel != null && sel !in validItems) s.groupSelections - next.id else s.groupSelections
            s.copy(groups = s.groups.map { if (it.id == next.id) next else it }, groupSelections = selections)
        }
        addLog("POLICY", "编辑策略组：$name · ${updated.type} · ${updated.items.size} 个成员")
        showToast("已保存策略组「$name」")
    }

    /** v0.3.0：策略页「排序模式」上移 / 下移。 */
    fun moveGroup(id: String, delta: Int) {
        mutate { s ->
            val idx = s.groups.indexOfFirst { it.id == id }
            if (idx < 0) return@mutate s
            val to = (idx + delta).coerceIn(0, s.groups.lastIndex)
            if (to == idx) return@mutate s
            val list = s.groups.toMutableList()
            val item = list.removeAt(idx)
            list.add(to, item)
            s.copy(groups = list)
        }
    }

    // ------------------------------------------------------------ 规则

    /** v0.3.0：规则编辑（短按规则行打开编辑页后保存）。 */
    fun updateRule(updated: RuleItem) {
        val resolved = when {
            updated.matchType == "FINAL" -> updated.copy(pattern = "", name = updated.name.ifBlank { "Final 兜底" })
            updated.matchType in Defaults.logicTypes -> updated.copy(pattern = "")
            updated.pattern.isBlank() -> { showToast("请输入匹配内容"); return }
            else -> updated
        }.let { r ->
            when (r.action) {
                "direct" -> r.copy(target = "direct")
                "reject" -> r.copy(target = if (r.target in Defaults.rejectPolicies) r.target else "REJECT")
                else -> r
            }
        }
        mutate { s -> s.copy(rules = s.rules.map { if (it.id == resolved.id) resolved else it }) }
        addLog("RULE", "编辑规则：${resolved.name} · ${resolved.matchType} ${resolved.pattern} → ${resolved.target}")
        showToast("已保存规则")
    }

    fun addRule(name: String, matchType: String, pattern: String, action: String, target: String) {
        if (matchType !in Defaults.logicTypes && pattern.isBlank() && matchType != "FINAL") {
            showToast("请输入匹配内容")
            return
        }
        val state = _state.value
        val resolvedTarget = when (action) {
            "direct" -> "direct"
            "reject" -> if (target in Defaults.rejectPolicies) target else "REJECT"
            else -> target.ifBlank { state.groups.firstOrNull()?.id ?: "direct" }
        }
        val rule = RuleItem(
            id = uid("r"),
            matchType = matchType,
            pattern = pattern.trim(),
            name = name.ifBlank { "$matchType ${pattern.take(24)}" },
            action = action,
            target = resolvedTarget,
            on = true,
        )
        mutate { it.copy(rules = it.rules + rule) }
        addLog("RULE", "新增规则：${rule.name} · $matchType → ${rule.target}")
        showToast("已添加规则")
    }

    fun toggleRule(id: String) = mutate { s ->
        s.copy(rules = s.rules.map { if (it.id == id) it.copy(on = !it.on) else it })
    }

    fun deleteRule(id: String) {
        val rule = _state.value.rules.firstOrNull { it.id == id } ?: return
        mutate { s -> s.copy(rules = s.rules.filter { it.id != id }) }
        addLog("RULE", "删除规则：${rule.name}")
        showToast("已删除规则")
    }

    fun moveRule(id: String, delta: Int) {
        mutate { s ->
            val idx = s.rules.indexOfFirst { it.id == id }
            if (idx < 0) return@mutate s
            val to = (idx + delta).coerceIn(0, s.rules.lastIndex)
            if (to == idx) return@mutate s
            val list = s.rules.toMutableList()
            val item = list.removeAt(idx)
            list.add(to, item)
            s.copy(rules = list)
        }
    }

    fun toggleFilter(id: String) = mutate { s ->
        s.copy(filters = s.filters.map { if (it.id == id) it.copy(on = !it.on) else it })
    }

    fun toggleChain(id: String) = mutate { s ->
        s.copy(chains = s.chains.map { if (it.id == id) it.copy(on = !it.on) else it })
    }

    // UI-175：节点筛选 / 链式代理真实增删改（表单保存走这里，id 为空表示新增）。
    fun saveFilter(item: FilterItem) {
        val name = item.name.trim()
        if (name.isBlank()) { showToast("请填写筛选名称"); return }
        if (item.type !in listOf("NodeSelect", "NameKeyword", "NameRegex")) { showToast("筛选类型无效"); return }
        if (item.type != "NodeSelect" && item.key.isBlank()) { showToast("请填写筛选关键词 / 正则"); return }
        if (item.type == "NameRegex" && runCatching { Regex(item.key) }.isFailure) { showToast("正则表达式无效"); return }
        val nodeIds = _state.value.nodes.map { it.id }.toSet()
        val cleaned = item.copy(
            name = name,
            key = if (item.type == "NodeSelect") "" else item.key.trim(),
            items = if (item.type == "NodeSelect") item.items.filter { it in nodeIds }.distinct() else emptyList(),
        )
        if (cleaned.type == "NodeSelect" && cleaned.items.isEmpty()) { showToast("请至少选择一个节点"); return }
        if (cleaned.id.isBlank()) {
            val created = cleaned.copy(id = uid("flt"))
            mutate { s -> s.copy(filters = s.filters + created) }
            addLog("FILTER", "新增节点筛选：${created.name} · ${created.type}")
            showToast("已添加节点筛选")
        } else {
            if (_state.value.filters.none { it.id == cleaned.id }) { showToast("未找到该筛选"); return }
            mutate { s -> s.copy(filters = s.filters.map { if (it.id == cleaned.id) cleaned else it }) }
            addLog("FILTER", "编辑节点筛选：${cleaned.name} · ${cleaned.type}")
            showToast("已保存节点筛选")
        }
    }

    fun deleteFilter(id: String) {
        val item = _state.value.filters.firstOrNull { it.id == id } ?: return
        mutate { s -> s.copy(filters = s.filters.filter { it.id != id }) }
        addLog("FILTER", "删除节点筛选：${item.name}")
        showToast("已删除节点筛选")
    }

    fun saveChain(item: ChainItem) {
        val name = item.name.trim()
        if (name.isBlank()) { showToast("请填写链式代理名称"); return }
        val nodeIds = _state.value.nodes.filter { !it.builtin }.map { it.id }.toSet()
        if (item.relay !in nodeIds || item.exit !in nodeIds) { showToast("请选择中转与落地节点"); return }
        if (item.relay == item.exit) { showToast("中转与落地不能是同一节点"); return }
        val cleaned = item.copy(name = name)
        if (cleaned.id.isBlank()) {
            val created = cleaned.copy(id = uid("ch"))
            mutate { s -> s.copy(chains = s.chains + created) }
            addLog("CHAIN", "新增链式代理：${created.name}")
            showToast("已添加链式代理")
        } else {
            if (_state.value.chains.none { it.id == cleaned.id }) { showToast("未找到该链路"); return }
            mutate { s -> s.copy(chains = s.chains.map { if (it.id == cleaned.id) cleaned else it }) }
            addLog("CHAIN", "编辑链式代理：${cleaned.name}")
            showToast("已保存链式代理")
        }
    }

    fun deleteChain(id: String) {
        val item = _state.value.chains.firstOrNull { it.id == id } ?: return
        mutate { s -> s.copy(chains = s.chains.filter { it.id != id }) }
        addLog("CHAIN", "删除链式代理：${item.name}")
        showToast("已删除链式代理")
    }

    /** UI-175：订阅编辑（名称 / URL / 自定义 UA）；URL 变更后由用户点「更新」重新拉取，不自动清节点。 */
    fun updateSubMeta(subId: String, name: String, url: String, userAgent: String) {
        val sub = _state.value.subs.firstOrNull { it.id == subId } ?: run { showToast("未找到订阅"); return }
        if (name.isBlank() || url.isBlank()) { showToast("请填写订阅名称和链接"); return }
        if (!url.startsWith("http://") && !url.startsWith("https://")) { showToast("订阅链接需以 http(s):// 开头"); return }
        mutate { s ->
            s.copy(subs = s.subs.map {
                if (it.id == subId) it.copy(name = name.trim(), url = url.trim(), userAgent = userAgent.trim()) else it
            })
        }
        addLog("SUB", "编辑订阅：${name.trim()}（UA ${if (userAgent.isBlank()) "默认" else "自定义"}）")
        showToast("已保存订阅，点「更新」重新拉取")
    }

    fun addRuleSet(name: String, url: String, action: String, target: String) {
        if (name.isBlank() || url.isBlank()) { showToast("请填写规则集名称和链接"); return }
        if (!url.startsWith("http://") && !url.startsWith("https://")) { showToast("规则集链接需以 http(s):// 开头"); return }
        val resolvedTarget = when (action) {
            "direct" -> "direct"
            "reject" -> if (target in Defaults.rejectPolicies) target else "REJECT"
            else -> target.ifBlank { _state.value.groups.firstOrNull()?.id ?: "direct" }
        }
        val set = RuleSetItem(id = uid("rs"), name = name.trim(), url = url.trim(), action = action, target = resolvedTarget, count = 0, updated = "未更新")
        mutate { it.copy(ruleSets = it.ruleSets + set) }
        addLog("RULESET", "新增规则集：${set.name}")
        showToast("已添加规则集")
    }

    fun toggleRuleSet(id: String) = mutate { s ->
        s.copy(ruleSets = s.ruleSets.map { if (it.id == id) it.copy(on = !it.on) else it })
    }

    fun deleteRuleSet(id: String) {
        val set = _state.value.ruleSets.firstOrNull { it.id == id } ?: return
        mutate { s -> s.copy(ruleSets = s.ruleSets.filter { it.id != id }) }
        addLog("RULESET", "删除规则集：${set.name}")
        showToast("已删除规则集")
    }

    // ------------------------------------------------------------ 节点 / 订阅

    fun importParsedUris(parsed: List<UriParser.ParsedUriNode>) {
        if (parsed.isEmpty()) return
        val usedNames = _state.value.nodes.map { it.name }.toMutableSet()
        val newNodes = ArrayList<NodeItem>()
        parsed.forEach { p ->
            var name = p.name
            var suffix = 1
            while (!usedNames.add(name)) { suffix++; name = "${p.name} ($suffix)" }
            val id = uid("nd")
            // ALIVE-109：新导入节点未实测，ms=0 表示未测，不再写入本地估算延迟冒充实测。
            newNodes.add(UriParser.toNodeItem(p, id, 0).copy(name = name))
        }
        mutate { s ->
            val firstGroup = s.groups.firstOrNull()
            val newItems = newNodes.map { it.id }
            val groups = if (firstGroup != null) {
                s.groups.map { g -> if (g.id == firstGroup.id) g.copy(items = (g.items + newItems).distinct()) else g }
            } else s.groups
            s.copy(nodes = s.nodes + newNodes, groups = groups)
        }
        addLog("NODE", "URI 导入 ${newNodes.size} 个节点：${newNodes.joinToString("、") { it.name }}")
        showToast("已导入 ${newNodes.size} 个节点到本地")
    }

    fun addNode(template: NodeItem) {
        if (template.name.isBlank() || template.host.isBlank()) { showToast("请填写节点名称和服务器"); return }
        val code = UriParser.guessCode(template.name)
        val node = template.copy(
            id = uid("nd"),
            code = code,
            name = template.name.trim(),
            host = template.host.trim(),
            // ALIVE-109：手动新增节点未实测，ms=0，不写估算延迟。
            ms = 0,
            source = "local",
            subId = "",
            builtin = false,
            policy = "",
        )
        mutate { s ->
            val firstGroup = s.groups.firstOrNull()
            val groups = if (firstGroup != null) {
                s.groups.map { g -> if (g.id == firstGroup.id) g.copy(items = (g.items + node.id).distinct()) else g }
            } else s.groups
            s.copy(nodes = s.nodes + node, groups = groups)
        }
        addLog("NODE", "新增节点：${node.name} · ${node.proto} · ${node.host}")
        showToast("已添加节点")
    }

    fun updateNode(updated: NodeItem) {
        mutate { s -> s.copy(nodes = s.nodes.map { if (it.id == updated.id) updated else it }) }
        addLog("NODE", "编辑节点：${updated.name}")
        showToast("已保存节点")
    }

    fun deleteNode(id: String) {
        val state = _state.value
        val node = state.nodes.firstOrNull { it.id == id } ?: return
        if (node.builtin) { showToast("内置策略节点不可删除"); return }
        val fallback = state.groups.firstOrNull()?.id ?: "direct"
        mutate { s ->
            s.copy(
                nodes = s.nodes.filter { it.id != id },
                groups = s.groups.map { g ->
                    val items = g.items.filter { it != id }
                    if (items.isEmpty()) g.copy(items = listOf("direct")) else g.copy(items = items)
                },
                chains = s.chains.filter { it.relay != id && it.exit != id },
                filters = s.filters.map { f -> f.copy(items = f.items.filter { it != id }) },
                rules = s.rules.map { r -> if (r.action == "proxy" && r.target == id) r.copy(target = fallback) else r },
                ruleSets = s.ruleSets.map { rs -> if (rs.action == "proxy" && rs.target == id) rs.copy(target = fallback) else rs },
                groupSelections = s.groupSelections.filterValues { it != id },
            )
        }
        addLog("NODE", "删除节点：${node.name}")
        showToast("已删除节点")
    }

    fun testLatency(nodeId: String) {
        val node = _state.value.nodes.firstOrNull { it.id == nodeId } ?: return
        if (node.builtin) { showToast("${node.name} 为内置策略，无需测速"); return }
        val api = MihomoRuntime.activeApi()
        if (api == null) {
            // HOTFIX-103：未连接不跑本地估算假测速，明确提示先连接。
            val msg = "请先点击右上角连接后，再测真实延迟"
            addLog("TEST", "未连接测速拦截：$msg")
            _testNotice.value = msg
            showToast(msg)
            return
        }
        val url = _state.value.general.proxyTestUrl
        val timeoutMs = (_state.value.general.testTimeout.coerceIn(1, 15)) * 1000
        addLog("TEST", "真实延迟测试：${node.name} → $url（超时 ${timeoutMs / 1000}s）")
        viewModelScope.launch {
            // v0.3.2 诚实测速护栏：先查 GET /proxies，确认该节点真的加载在当前内核里才发 /delay
            val liveNames = withContext(Dispatchers.IO) { api.fetchProxyNames().getOrNull() }
            if (liveNames == null) {
                val msg = "读取内核节点列表失败（控制器无响应），未能测速"
                // UI-105：测速失败回写清零，旧估算/旧实测不再冒充本次结果。
                transientEstimatedMs.remove(nodeId)
                mutate { st -> st.copy(nodes = st.nodes.map { if (it.id == nodeId) it.copy(ms = 0) else it }) }
                addLog("TEST", "诚实测速：$msg")
                showToast(msg)
                _testNotice.value = msg
                return@launch
            }
            if (node.name !in liveNames) {
                transientEstimatedMs.remove(nodeId)
                mutate { st -> st.copy(nodes = st.nodes.map { if (it.id == nodeId) it.copy(ms = 0) else it }) }
                val activeName = activeProfileDisplayName()
                val suggestion = withContext(Dispatchers.IO) { findProfileContainingNodes(listOf(node.name)) }
                val msg = RuntimeGuardrails.testBlockedNodeNotice(activeName, node.name, suggestion?.name.orEmpty())
                addLog("TEST", "诚实测速拦截：$msg")
                showToast(msg)
                _testNotice.value = msg
                return@launch
            }
            val result = withContext(Dispatchers.IO) { api.testDelay(node.name, url, timeoutMs) }
            result.onSuccess { ms ->
                // VM-55：真实测速结果取代此前估算，清除估算记录后正常持久化。
                transientEstimatedMs.remove(nodeId)
                mutate { s -> s.copy(nodes = s.nodes.map { if (it.id == nodeId) it.copy(ms = ms) else it }) }
                // ALIVE-112：单节点实测成功说明至少有可用叶子，解除连接异常锁存并
                // 立即重同步 alive / now，首页不必等下一个周期才从「连接异常」回正。
                if (preUnavailableSelections.isNotEmpty()) {
                    preUnavailableSelections.clear()
                    syncLiveProxySelections()
                }
                addLog("TEST", "${node.name} → ${ms}ms（mihomo 实测）")
                showToast("${node.name} ${ms} ms")
            }.onFailure { e ->
                val msg = e.message ?: "超时"
                transientEstimatedMs.remove(nodeId)
                mutate { s -> s.copy(nodes = s.nodes.map { if (it.id == nodeId) it.copy(ms = 0) else it }) }
                addLog("TEST", "${node.name} 实测失败：$msg")
                showToast("${node.name} 测速失败：$msg")
            }
        }
    }

    fun testAllLatency() {
        val api = MihomoRuntime.activeApi()
        if (api == null) {
            // HOTFIX-103：未连接不跑本地估算假测速，明确提示先连接。
            val msg = "请先点击右上角连接后，再测真实延迟"
            addLog("TEST", "未连接测速拦截：$msg")
            _testNotice.value = msg
            showToast(msg)
            return
        }
        val nodes = _state.value.nodes.filter { !it.builtin }
        if (nodes.isEmpty()) { showToast("没有可测速的节点"); return }
        val url = _state.value.general.proxyTestUrl
        val timeoutMs = (_state.value.general.testTimeout.coerceIn(1, 15)) * 1000
        if (_testingAll.value) return
        showToast("正在核对内核节点并实测延迟…")
        _testingAll.value = true
        viewModelScope.launch {
            try {
                // v0.3.2 诚实测速护栏：先查 GET /proxies，只对真实加载在 mihomo 里的节点发 /delay
                val liveNames = withContext(Dispatchers.IO) { api.fetchProxyNames().getOrNull() }
                if (liveNames == null) {
                    val msg = "读取内核节点列表失败（控制器无响应），未能测速"
                    addLog("TEST", "诚实测速：$msg")
                    showToast(msg)
                    _testNotice.value = msg
                    return@launch
                }
                val activeName = activeProfileDisplayName()
                val matched = nodes.filter { it.name in liveNames }
                val missing = nodes.filterNot { it.name in liveNames }
                if (matched.isEmpty()) {
                    val suggestion = withContext(Dispatchers.IO) { findProfileContainingNodes(missing.map { it.name }) }
                    val msg = RuntimeGuardrails.testBlockedNotice(activeName, nodes.size, suggestion?.name.orEmpty())
                    addLog("TEST", "诚实测速拦截：$msg")
                    showToast(msg)
                    _testNotice.value = msg
                    return@launch
                }
                if (missing.isNotEmpty()) {
                    val sample = missing.take(3).joinToString("、") { "「${it.name}」" }
                    val more = if (missing.size > 3) " 等" else ""
                    val msg = RuntimeGuardrails.testPartialNotice(activeName, missing.size, sample, more)
                    addLog("TEST", "诚实测速：$msg")
                    _testNotice.value = msg
                } else {
                    _testNotice.value = null
                }
                addLog("TEST", "开始真实延迟测试：${matched.size} 个已加载节点 · $url（超时 ${timeoutMs / 1000}s，并发 4）")
                val results: List<Pair<String, Int?>> = withContext(Dispatchers.IO) {
                    coroutineScope {
                        val out = ArrayList<Pair<String, Int?>>(matched.size)
                        for (chunk in matched.chunked(4)) {
                            val deferred = chunk.map { node ->
                                async {
                                    node.id to api.testDelay(node.name, url, timeoutMs).getOrNull()
                                }
                            }
                            out.addAll(deferred.awaitAll())
                        }
                        out
                    }
                }
                val msById = results.toMap()
                val missingIds = missing.map { it.id }.toSet()
                val okCount = msById.values.count { it != null }
                // UI-105：失败/超时与不在当前内核的节点一律清零——旧估算值不得再被
                // 汇总成「已测 N · 最快 X ms」，与策略页「未测」口径统一。
                (msById.keys + missingIds).forEach { transientEstimatedMs.remove(it) }
                // ALIVE-109：已加载节点实测全部超时（0 成功）时，即使有缓存节点与旧选择，
                // 首页也必须降级为「连接异常」，不能继续报「已连接 + 旧节点」。把主入口组
                // 选择写成 COMPATIBLE 占位（与内核无可用出口同一口径），覆盖前保存用户
                // 原本选中的成员，断开或内核恢复真实 now 时恢复 / 清除记录。
                val allDead = matched.isNotEmpty() && okCount == 0
                mutate { s ->
                    var next = s.copy(nodes = s.nodes.map { n ->
                        when {
                            n.builtin -> n
                            n.id in missingIds -> n.copy(ms = 0)
                            msById.containsKey(n.id) -> n.copy(ms = msById[n.id] ?: 0)
                            else -> n
                        }
                    })
                    if (allDead) {
                        preferredMainExitGroup(next.groups)?.let { mainGroup ->
                            val original = next.groupSelections[mainGroup.id]?.trim().orEmpty()
                            if (original.isNotBlank() &&
                                !original.equals(COMPATIBLE_EXIT, ignoreCase = true)
                            ) {
                                preUnavailableSelections.putIfAbsent(mainGroup.id, original)
                            }
                            next = next.copy(
                                groupSelections = next.groupSelections +
                                    (mainGroup.id to COMPATIBLE_EXIT),
                            )
                        }
                    }
                    next
                }
                if (allDead) {
                    addLog("TEST", "实测全部超时，首页连接状态降级为连接异常（无可用节点）")
                } else if (okCount > 0 && preUnavailableSelections.isNotEmpty()) {
                    // ALIVE-112：已有节点实测成功，解除全死降级锁存并立即重同步，
                    // 让周期同步把内核真实 now 写回，首页恢复「已连接」。
                    preUnavailableSelections.clear()
                    syncLiveProxySelections()
                }
                val doneMsg = if (missing.isEmpty()) {
                    "实测完成：$okCount/${matched.size} 成功"
                } else {
                    "已测 ${matched.size} 个：$okCount 成功；${missing.size} 个不在当前内核「$activeName」中（未测速）"
                }
                addLog("TEST", "真实延迟测试完成：$okCount/${matched.size} 成功" + if (missing.isNotEmpty()) "；${missing.size} 个不在内核中已跳过" else "")
                showToast(doneMsg)
            } finally {
                _testingAll.value = false
            }
        }
    }

    /** v0.3.3：立即拉取一次实时连接（连接页下拉刷新用）；内核未运行如实提示。 */
    fun refreshConnectionsNow() {
        if (_connectionsRefreshing.value) return
        val api = MihomoRuntime.activeApi()
        if (api == null) {
            showToast("内核未连接，暂无实时连接可刷新")
            return
        }
        _connectionsRefreshing.value = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { api.fetchConnections() }
                result.onSuccess { MihomoRuntime.setConnections(it) }
                    .onFailure { showToast("刷新实时连接失败：${it.message ?: "控制器无响应"}") }
            } finally {
                _connectionsRefreshing.value = false
            }
        }
    }

    /** 找出哪份已保存档案包含指定节点名（诚实测速拦截时给出「请切换到「Kitty」」建议）。 */
    private fun findProfileContainingNodes(names: List<String>): ProfileMeta? {
        if (names.isEmpty()) return null
        return ProfileManager.list(qingyuApp).mapNotNull { meta ->
            val yaml = ProfileManager.readYaml(qingyuApp, meta.id)
            if (yaml.isBlank()) return@mapNotNull null
            val hit = names.count { name -> name.isNotBlank() && yaml.contains(name) }
            if (hit > 0) meta to hit else null
        }.maxByOrNull { it.second }?.first
    }

    fun addSub(name: String, url: String, interval: String, usedGb: Double, totalGb: Double, expire: String) {
        if (name.isBlank() || url.isBlank()) { showToast("请填写订阅名称和链接"); return }
        if (!url.startsWith("http://") && !url.startsWith("https://")) { showToast("订阅链接需以 http(s):// 开头"); return }
        val sub = SubItem(
            id = uid("sub"), name = name.trim(), url = url.trim(), interval = interval,
            usedGb = usedGb.coerceAtLeast(0.0), totalGb = totalGb.coerceAtLeast(1.0), expire = expire, active = true,
        )
        mutate { s -> s.copy(subs = listOf(sub) + s.subs.map { it.copy(active = false) }) }
        addLog("SUB", "保存订阅：${sub.name}")
        showToast("已保存订阅")
    }

    fun deleteSub(subId: String) {
        val state = _state.value
        val sub = state.subs.firstOrNull { it.id == subId } ?: return
        val orphans = state.nodes.filter { it.source == "sub" && it.subId == subId }.map { it.id }.toSet()
        val remainingSubs = state.subs.filter { it.id != subId }.let { list ->
            if (list.isNotEmpty() && list.none { it.active }) listOf(list[0].copy(active = true)) + list.drop(1) else list
        }
        val fallback = state.groups.firstOrNull()?.id ?: "direct"
        mutate { s ->
            s.copy(
                subs = remainingSubs,
                nodes = s.nodes.filter { it.id !in orphans },
                groups = s.groups.map { g ->
                    val items = g.items.filter { it !in orphans }
                    if (items.isEmpty()) g.copy(items = listOf("direct")) else g.copy(items = items)
                },
                chains = s.chains.filter { it.relay !in orphans && it.exit !in orphans },
                filters = s.filters.map { f ->
                    f.copy(
                        source = if (f.source == subId) remainingSubs.firstOrNull()?.id ?: "" else f.source,
                        items = f.items.filter { it !in orphans },
                    )
                },
                rules = s.rules.map { r -> if (r.action == "proxy" && r.target in orphans) r.copy(target = fallback) else r },
                ruleSets = s.ruleSets.map { rs -> if (rs.action == "proxy" && rs.target in orphans) rs.copy(target = fallback) else rs },
                groupSelections = s.groupSelections.filterValues { it !in orphans },
            )
        }
        addLog("SUB", "删除订阅及其节点：${sub.name}")
        showToast("已删除订阅")
    }

    /**
     * 更新全部订阅（v0.3.0：真实解析并写入节点列表；别名 [updateAllSubscriptions]）。
     * 每个订阅依次拉取 → UniversalResourceParser 识别格式（Clash YAML / Base64 / URI / SIP008 / Loon·Surge / QuantumultX）→
     * 解析出真实 NodeItem（subId = sub.id）替换该订阅旧节点 → 诊断日志记录格式与真实节点数。
     */
    fun refreshSubscriptions() = updateAllSubscriptions()

    fun updateAllSubscriptions() {
        val subs = _state.value.subs
        if (subs.isEmpty()) { showToast("还没有订阅"); return }
        if (_subsRefreshing.value) return
        _subsRefreshing.value = true
        viewModelScope.launch {
            try {
                var okCount = 0
                var lastDetail = ""
                subs.forEach { sub ->
                    val (passed, detail) = fetchAndApplySubscription(sub)
                    if (passed) okCount++
                    lastDetail = detail
                }
                // v0.3.8：订阅刷新后按最新真实节点重新展开当前生效配置档案的 filter: 策略组
                resyncActiveProfileGroups()
                _profileRevision.value = _profileRevision.value + 1
                showToast(
                    when {
                        okCount > 0 && subs.size == 1 -> lastDetail
                        okCount > 0 -> "已更新 $okCount/${subs.size} 个订阅：$lastDetail"
                        lastDetail.isNotBlank() -> lastDetail
                        else -> "订阅更新失败"
                    }
                )
            } finally {
                _subsRefreshing.value = false
            }
        }
    }

    /** 更新单个订阅（也用于新增订阅后立即拉取）。 */
    fun updateSubscription(subId: String) {
        val sub = _state.value.subs.firstOrNull { it.id == subId } ?: run { showToast("未找到订阅"); return }
        viewModelScope.launch {
            val (passed, detail) = fetchAndApplySubscription(sub)
            resyncActiveProfileGroups()
            _profileRevision.value = _profileRevision.value + 1
            showToast(if (passed) detail else "订阅更新失败：$detail")
        }
    }

    /**
     * 拉取一个订阅并解析写入：成功时日志记录真实解析出的节点数（格式 + UA + 字节数）。
     * 返回（是否成功更新, 日志/提示文案）。
     */
    private suspend fun fetchAndApplySubscription(sub: SubItem): Pair<Boolean, String> {
        val res = SubscriptionFetcher.fetch(sub.url, sub.userAgent)
        return res.fold(
            onSuccess = { f ->
                val parsed = f.parsed
                val bytes = f.body.toByteArray(Charsets.UTF_8).size
                val uaNote = "${f.userAgent}${if (f.retried) " · 已换 Loon UA 重试" else ""}"
                if (parsed == null) {
                    val msg = "订阅「${sub.name}」更新失败：返回内容无法识别为受支持的订阅格式（${bytes} 字节 · UA $uaNote）"
                    addLog("SUB", msg)
                    return@fold false to "未识别格式（$bytes 字节）"
                }
                // 1) 解析出真实 NodeItem（Base64 / 纯文本 URI / Clash proxies / SIP008 / Loon·Surge / QuantumultX）
                val newNodes = buildSubNodes(sub, parsed)
                // 2) Clash YAML 订阅：另存为配置档案（不自动激活，可在配置管理一键启用）
                val clashProfile = if (f.formatKind == ResourceKind.CLASH_YAML) {
                    withContext(Dispatchers.IO) { saveClashSubscriptionProfile(sub, f.body) }
                } else null
                // 3) 写入状态（替换该 subId 旧节点，保持策略组 / 筛选 / 链 / 规则的引用）
                mutate { s -> applySubResult(s, sub, f, newNodes) }
                val detail = buildString {
                    append("订阅「${sub.name}」更新成功：解析出 ${newNodes.size} 个节点")
                    append("（${f.format} · $uaNote · ${bytes} 字节）")
                    if (parsed.skippedProxies.isNotEmpty()) append(" · 跳过 ${parsed.skippedProxies.size} 个不支持的节点")
                    if (parsed.fakeInfoNodes.isNotEmpty()) append(" · 已过滤 ${parsed.fakeInfoNodes.size} 个机场提示假节点（非真实节点）")
                    if (clashProfile != null) append(" · Clash YAML 已保存为配置档案「${sub.name}」（可在配置管理一键启用）")
                }
                addLog("SUB", detail)
                true to detail
            },
            onFailure = { e ->
                val msg = e.message ?: "网络错误"
                addLog("SUB", "订阅「${sub.name}」更新失败：$msg")
                false to msg
            },
        )
    }

    /**
     * v0.3.4：清理历史版本写入 `state.nodes` 的机场提示假节点（剩余流量 / 重置时间 / 到期 / 官网 等），
     * 并同步策略组 / 筛选 / 链 / 规则 / 选中项引用（空策略组回落 DIRECT）。无假节点时原样返回（同一实例）。
     */
    private fun pruneFakeSubNodes(state: AppState): AppState {
        val fakeIds = state.nodes
            .filter { it.source == "sub" && !it.builtin && UniversalResourceParser.isFakeInfoNodeName(it.name) }
            .map { it.id }
            .toSet()
        if (fakeIds.isEmpty()) return state
        val fallback = state.groups.firstOrNull()?.id ?: "direct"
        return state.copy(
            nodes = state.nodes.filter { it.id !in fakeIds },
            groups = state.groups.map { g ->
                if (g.items.none { it in fakeIds }) g else {
                    val items = g.items.filter { it !in fakeIds }
                    g.copy(items = items.ifEmpty { listOf("direct") })
                }
            },
            chains = state.chains.filter { it.relay !in fakeIds && it.exit !in fakeIds },
            filters = state.filters.map { f ->
                if (f.items.any { it in fakeIds }) f.copy(items = f.items.filter { it !in fakeIds }) else f
            },
            rules = state.rules.map { r -> if (r.action == "proxy" && r.target in fakeIds) r.copy(target = fallback) else r },
            ruleSets = state.ruleSets.map { rs -> if (rs.action == "proxy" && rs.target in fakeIds) rs.copy(target = fallback) else rs },
            groupSelections = state.groupSelections.filterValues { it !in fakeIds },
        )
    }

    private fun buildSubNodes(sub: SubItem, parsed: ParsedResource): List<NodeItem> {
        val used = HashSet<String>()
        val out = ArrayList<NodeItem>()
        // UI-105：同名节点刷新后保留既有延迟，不把已实测节点打回未测；
        // ALIVE-109：新节点 ms=0（未测），不再写入本地估算延迟冒充实测。
        val previousMsByName = _state.value.nodes
            .filter { it.source == "sub" && it.subId == sub.id }
            .associate { it.name to it.ms }
        parsed.proxies.forEach { p ->
            // v0.3.4：机场提示信息假节点（剩余流量 / 距离下次重置 / 到期时间 / 官网 等）不作为真实节点写入
            if (UniversalResourceParser.isFakeInfoNodeName(p.name)) return@forEach
            var name = p.name.ifBlank { p.proto }
            var suffix = 1
            while (!used.add(name)) { suffix++; name = "${p.name} ($suffix)" }
            val code = p.code.ifBlank { UriParser.guessCode(name) }
            val id = uid("sub")
            out.add(
                UriParser.toNodeItem(
                    p, id,
                    previousMsByName[name] ?: 0,
                ).copy(
                    code = code,
                    name = name,
                    source = "sub",
                    subId = sub.id,
                    builtin = false,
                    policy = "",
                )
            )
        }
        return out
    }

    private fun saveClashSubscriptionProfile(sub: SubItem, body: String): String? {
        return runCatching {
            val existing = ProfileManager.list(qingyuApp).firstOrNull { it.sourceUrl == sub.url }
            if (existing != null) {
                ProfileManager.updateYaml(qingyuApp, existing.id, body, sourceUrl = sub.url).getOrThrow().id
            } else {
                ProfileManager.importText(qingyuApp, sub.name, body, sub.url).getOrThrow().meta.id
            }
        }.onFailure { e ->
            addLog("SUB", "订阅「${sub.name}」另存 Clash 配置档案失败：${e.message ?: "未知错误"}")
        }.getOrNull()
    }

    /**
     * 把一次订阅的解析结果合入 [AppState]：
     * - 新节点替换 `source == "sub" && subId == sub.id` 的旧节点（解析出 0 个节点时保留旧节点，只更新用量/到期）；
     * - 策略组中旧节点 id 按位置替换为新节点 id，首个策略组追加新节点；筛选 / 链 / 规则 / 已选成员同步维护。
     */
    private fun applySubResult(
        s: AppState,
        sub: SubItem,
        f: SubscriptionFetcher.FetchedSub,
        newNodes: List<NodeItem>,
    ): AppState {
        val oldIds = s.nodes.filter { it.source == "sub" && it.subId == sub.id }.map { it.id }
        val replaceOn = newNodes.isNotEmpty() && oldIds.isNotEmpty()
        val newIds = newNodes.map { it.id }
        fun mapOld(id: String): String? {
            if (!replaceOn) return id
            val idx = oldIds.indexOf(id)
            if (idx < 0) return id
            return newIds.getOrNull(idx) ?: newIds.firstOrNull()
        }
        val firstGroupId = s.groups.firstOrNull()?.id
        val groups = s.groups.map { g ->
            var items = g.items.mapNotNull { mapOld(it) }.distinct()
            if (g.id == firstGroupId && newIds.isNotEmpty()) items = (items + newIds).distinct()
            if (items.isEmpty()) items = listOf("direct")
            g.copy(items = items)
        }
        val nodes = if (newNodes.isNotEmpty()) s.nodes.filter { !(it.source == "sub" && it.subId == sub.id) } + newNodes else s.nodes
        val fallbackGroup = groups.firstOrNull()?.id ?: "direct"
        val chains = s.chains.map { c -> c.copy(relay = mapOld(c.relay) ?: c.relay, exit = mapOld(c.exit) ?: c.exit) }
        val filters = s.filters.map { flt -> flt.copy(items = flt.items.mapNotNull { mapOld(it) }.distinct()) }
        val rules = s.rules.map { r ->
            if (r.action == "proxy" && replaceOn && r.target in oldIds) r.copy(target = fallbackGroup) else r
        }
        val ruleSets = s.ruleSets.map { rs ->
            if (rs.action == "proxy" && replaceOn && rs.target in oldIds) rs.copy(target = fallbackGroup) else rs
        }
        val selections = s.groupSelections.mapValues { (_, v) -> mapOld(v) ?: v }.filterValues { replaceOn.not() || it !in oldIds }
        return s.copy(
            nodes = nodes,
            groups = groups,
            chains = chains,
            filters = filters,
            rules = rules,
            ruleSets = ruleSets.map { if (newNodes.isNotEmpty()) it.copy(updated = it.updated) else it },
            groupSelections = selections,
            subs = s.subs.map { item ->
                if (item.id == sub.id) item.copy(
                    usedGb = f.usedGb ?: item.usedGb,
                    totalGb = f.totalGb ?: item.totalGb,
                    expire = f.expire ?: item.expire,
                    active = true,
                ) else item
            },
        )
    }

    fun importSubscription(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            showToast("订阅链接需以 http(s):// 开头")
            return
        }
        val host = runCatching { java.net.URI(url).host }.getOrNull()?.ifBlank { "订阅" } ?: "订阅"
        val sub = SubItem(id = uid("sub"), name = host, url = url, active = true)
        mutate { s -> s.copy(subs = listOf(sub) + s.subs.map { it.copy(active = false) }) }
        addLog("SUB", "深链导入订阅：$url")
        showToast("已添加订阅，正在更新…")
        viewModelScope.launch {
            val (_, detail) = fetchAndApplySubscription(sub)
            _profileRevision.value = _profileRevision.value + 1
            showToast(detail)
        }
    }

    // ------------------------------------------------------------ 设置 / 网络

    /** v0.2.1 切换桌面图标（activity-alias）：先启用目标再禁用其他，同一时刻只保留一个入口。 */
    fun setAppIcon(key: String) {
        if (!AppIconManager.isValid(key)) return
        if (_state.value.appIcon == key) return
        mutate { it.copy(appIcon = key) }
        viewModelScope.launch {
            val res = runCatching {
                withContext(Dispatchers.IO) { AppIconManager.apply(qingyuApp, key) }
            }
            res.onSuccess {
                addLog("APP", "应用图标已切换：${AppIconManager.label(key)}（$key）")
                showToast("应用图标：${AppIconManager.label(key)}（桌面图标稍后刷新）")
            }.onFailure { e ->
                addLog("APP", "应用图标切换失败：${e.message ?: "未知错误"}")
                showToast("图标切换失败：${e.message ?: "未知错误"}")
            }
        }
    }

    fun toggleOption(key: String) {
        mutate { s ->
            val next = !(s.options[key] ?: false)
            val newOptions = s.options + (key to next)
            when (key) {
                "lan" -> s.copy(options = newOptions, general = s.general.copy(allowWifiAccess = next))
                "bypass_lan" -> s.copy(
                    options = newOptions,
                    general = s.general.copy(bypassTun = if (next) GeneralConfig.DEFAULT_BYPASS_TUN else ""),
                )
                else -> s.copy(options = newOptions)
            }
        }
        addLog("OPT", "网络开关 $key 已切换")
    }

    fun toggleAppBypass(appId: String) {
        mutate { s ->
            val cur = s.appBypass[appId] ?: false
            s.copy(appBypass = s.appBypass + (appId to !cur))
        }
    }

    fun setDns(cfg: DnsConfig) {
        mutate { it.copy(dns = cfg) }
        addLog("DNS", "已保存 DNS 设置")
        showToast("已保存 DNS 设置")
    }

    fun setGeneral(cfg: GeneralConfig) {
        mutate { it.copy(general = cfg) }
        addLog("GENERAL", "已保存通用参数")
        showToast("已保存通用参数")
    }

    /**
     * SEC-42：局域网代理鉴权（开关 / 账号 / 密码）回写 [GeneralConfig]。
     * 账号密码输入框逐字触发，这里只持久化不弹 toast、不写日志（密码绝不落日志）。
     */
    fun setWifiAuth(enabled: Boolean, user: String, pass: String) {
        mutate { s ->
            s.copy(
                general = s.general.copy(
                    wifiAuthEnabled = enabled,
                    wifiAuthUser = user,
                    wifiAuthPass = pass,
                ),
            )
        }
    }

    fun setSsidTrigger(trigger: SsidTrigger) {
        mutate { it.copy(ssidTrigger = trigger) }
    }

    fun addSsidRule(ssid: String, mode: String) {
        if (ssid.isBlank()) { showToast("请输入 Wi-Fi 名称"); return }
        val rule = SsidRule(id = uid("ss"), ssid = ssid.trim(), mode = mode, on = true)
        mutate { it.copy(ssids = it.ssids + rule) }
        addLog("SSID", "新增 Wi-Fi 规则：${rule.ssid} → ${rule.mode}")
        showToast("已添加 Wi-Fi 规则")
    }

    fun toggleSsidRule(id: String) = mutate { s ->
        s.copy(ssids = s.ssids.map { if (it.id == id) it.copy(on = !it.on) else it })
    }

    fun deleteSsidRule(id: String) {
        mutate { s -> s.copy(ssids = s.ssids.filter { it.id != id }) }
        showToast("已删除 Wi-Fi 规则")
    }

    fun addHostmap(type: String, key: String, value: String, useInProxy: Boolean) {
        if (key.isBlank() || value.isBlank()) { showToast("请填写映射的键和值"); return }
        val entry = HostMapEntry(id = uid("hm"), type = type, key = key.trim(), value = value.trim(), useInProxy = useInProxy)
        mutate { it.copy(hostmap = it.hostmap + entry) }
        addLog("HOSTMAP", "新增映射：${entry.key} → ${entry.value}")
        showToast("已添加映射")
    }

    fun deleteHostmap(id: String) {
        mutate { s -> s.copy(hostmap = s.hostmap.filter { it.id != id }) }
        showToast("已删除映射")
    }

    fun setMcp(cfg: McpConfig) {
        var next = cfg
        if (next.enabled && next.authKey.isBlank()) {
            next = next.copy(authKey = newMcpKey(), keyRotatedAt = System.currentTimeMillis())
        }
        mutate { it.copy(mcp = next) }
        addLog("MCP", "MCP 配置已保存：${if (next.enabled) "启用" else "关闭"} · 功能权限 [读取配置=${onOffLabel(next.featureReadConfig)} 网络诊断=${onOffLabel(next.featureNetworkDiag)} 配置管理=${onOffLabel(next.featureConfigManage)}]")
        showToast("已保存 MCP 配置")
    }

    /** v0.3.0：一键重置 MCP 授权 Key。 */
    fun rotateMcpKey() {
        val key = newMcpKey()
        mutate { it.copy(mcp = it.mcp.copy(authKey = key, keyRotatedAt = System.currentTimeMillis())) }
        addLog("MCP", "已重置 MCP 授权 Key（${key.take(10)}…，${key.length} 位）")
        showToast("已生成新的授权 Key，旧 Key 立即失效")
    }

    private fun newMcpKey(): String {
        val hex = "0123456789abcdef"
        return "qy_mcp_" + (1..32).joinToString("") { hex[Random.nextInt(16)].toString() }
    }

    private fun onOffLabel(v: Boolean): String = if (v) "开" else "关"

    fun toggleRewrite(id: String) = mutate { s ->
        s.copy(rewrites = s.rewrites.map { if (it.id == id) it.copy(on = !it.on) else it })
    }

    fun deleteRewrite(id: String) {
        mutate { s -> s.copy(rewrites = s.rewrites.filter { it.id != id }) }
        showToast("已删除 Rewrite")
    }

    fun toggleScript(id: String) = mutate { s ->
        s.copy(scripts = s.scripts.map { if (it.id == id) it.copy(on = !it.on) else it })
    }

    fun deleteScript(id: String) {
        mutate { s -> s.copy(scripts = s.scripts.filter { it.id != id }) }
        showToast("已删除脚本")
    }

    fun togglePlugin(id: String) = mutate { s ->
        s.copy(plugins = s.plugins.map { if (it.id == id) it.copy(on = !it.on) else it })
    }

    fun deletePlugin(id: String) {
        mutate { s -> s.copy(plugins = s.plugins.filter { it.id != id }) }
        showToast("已删除插件")
    }

    // ------------------------------------------------------------ 远程诊断 / 控制（v0.2.1）

    /** 保存 Relay URL / Device Token 与总开关，并按开关启停远程前台服务（含同步 Root 守护配置）。 */
    fun setRemoteConfig(enabled: Boolean, relayUrl: String, deviceToken: String) {
        val url = relayUrl.trim().trimEnd('/')
        val token = deviceToken.trim()
        if (url.isNotBlank() && !url.startsWith("http://") && !url.startsWith("https://")) {
            showToast("Relay URL 需以 http(s):// 开头")
            return
        }
        if (enabled && (url.isBlank() || token.isBlank())) {
            showToast("开启前请先填写 Relay URL 与 Device Token")
            return
        }
        val prev = _state.value
        mutate { it.copy(remoteEnabled = enabled, remoteRelayUrl = url, remoteDeviceToken = token) }
        val next = _state.value
        addLog(
            "REMOTE",
            "远程连接配置已保存：${if (enabled) "开启" else "关闭"} · ${if (url.isNotBlank()) "中继已配置" else "未配置中继"} · Token ${if (token.isNotBlank()) "已填写（${token.length} 位）" else "为空"}"
        )
        RemoteController.apply(qingyuApp, next)
        showToast(
            when {
                enabled && RemoteRuntime.isConfigured(next) -> "远程连接已开启，正在心跳…"
                !enabled -> "远程连接已关闭"
                else -> "远程配置已保存"
            }
        )
        // 已安装 Root 守护：同步更新 /data/adb/qingyu/remote.env 并重启守护（失败仅记日志，不影响保存）
        if (next.remoteDaemonInstalled && RemoteRuntime.isConfigured(next) &&
            (prev.remoteRelayUrl != url || prev.remoteDeviceToken != token)
        ) {
            viewModelScope.launch {
                val res = withContext(Dispatchers.IO) { RootDaemonInstaller.install(qingyuApp, url, token) }
                res.onSuccess { addLog("REMOTE", "已同步 Root 守护配置并重启守护") }
                    .onFailure { addLog("REMOTE", "同步 Root 守护配置失败：${it.message ?: "未知错误"}") }
                refreshRemoteDaemonStatus()
            }
        }
    }

    /** 只切换远程连接开关（保留已保存的 URL / Token）。 */
    fun setRemoteEnabled(enabled: Boolean) {
        val cur = _state.value
        if (enabled && !RemoteRuntime.isConfigured(cur)) {
            showToast("请先填写并保存 Relay URL 与 Device Token")
            return
        }
        mutate { it.copy(remoteEnabled = enabled) }
        addLog("REMOTE", "远程连接 → ${if (enabled) "开启" else "关闭"}")
        RemoteController.apply(qingyuApp, _state.value)
        showToast(if (enabled) "远程连接已开启，正在心跳…" else "远程连接已关闭")
    }

    /** 立即唤醒远程服务做一次心跳（不等退避计时）。 */
    fun pingRemote() {
        val s = _state.value
        if (!s.remoteEnabled || !RemoteRuntime.isConfigured(s)) {
            showToast("远程连接未开启或未配置")
            return
        }
        QingyuRemoteService.ping(qingyuApp)
        showToast("已触发立即心跳")
    }

    /** 实时探测 Root 常驻守护状态（每次真正执行 su 检查）。 */
    fun refreshRemoteDaemonStatus() {
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) { RootDaemonInstaller.status() }
            _rootDaemonStatus.value = status
        }
    }

    /** 安装（或更新并重启）Root 开机常驻守护：需要 Root 模式、Root 授权以及已保存的中继配置。 */
    fun installRemoteDaemon() {
        val s = _state.value
        if (!RemoteRuntime.isConfigured(s)) {
            showToast("请先填写并保存 Relay URL 与 Device Token")
            return
        }
        if (s.runMode != RunMode.ROOT) {
            showToast("请先切换到 Root 模式并授予 Root 授权")
            return
        }
        showToast("正在安装开机常驻守护（请留意 Root 授权弹窗）…")
        viewModelScope.launch {
            val granted = withContext(Dispatchers.IO) { RootManager.requestRoot() }
            _rootStatus.value = granted
            if (!granted.available) {
                showToast(granted.detail)
                return@launch
            }
            val res = withContext(Dispatchers.IO) {
                RootDaemonInstaller.install(qingyuApp, s.remoteRelayUrl, s.remoteDeviceToken)
            }
            res.onSuccess { out ->
                mutate { it.copy(remoteDaemonInstalled = true) }
                addLog("REMOTE", "Root 开机常驻守护安装成功：$out")
                showToast("开机常驻守护已安装并启动")
            }.onFailure { e ->
                val msg = e.message ?: "未知错误"
                addLog("REMOTE", "Root 开机常驻守护安装失败：$msg")
                showToast("安装失败：$msg")
            }
            refreshRemoteDaemonStatus()
        }
    }

    /** 卸载 Root 开机常驻守护（停进程 + 删除脚本 / remote.env / PID）。 */
    fun uninstallRemoteDaemon() {
        showToast("正在卸载开机常驻守护…")
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { RootDaemonInstaller.uninstall() }
            res.onSuccess {
                mutate { it.copy(remoteDaemonInstalled = false) }
                addLog("REMOTE", "Root 开机常驻守护已卸载（脚本、remote.env、PID 已移除）")
                showToast("开机常驻守护已卸载")
            }.onFailure { e ->
                val msg = e.message ?: "未知错误"
                addLog("REMOTE", "卸载守护失败：$msg")
                showToast("卸载失败：$msg")
            }
            refreshRemoteDaemonStatus()
        }
    }

    // ------------------------------------------------------------ 配置管理与多配置档案（v0.2.3）

    /** 从链接下载配置（UA: clash-verge/v1.7.7；自动识别 Clash YAML / Loon .conf）并保存启用。 */
    fun importCustomYamlFromUrl(url: String, name: String = "", autoActivate: Boolean = true) {
        val u = url.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            showToast("链接需以 http(s):// 开头")
            return
        }
        if (_yamlImporting.value) return
        _yamlImporting.value = true
        addLog("CONFIG", "开始下载配置：$u")
        viewModelScope.launch {
            val res = SubscriptionFetcher.fetchClashYaml(u)
            _yamlImporting.value = false
            res.onSuccess { body ->
                val autoName = name.trim().ifBlank {
                    runCatching { java.net.URI(u).host }.getOrNull()?.ifBlank { null } ?: "订阅配置"
                }
                saveCustomYaml(autoName, body, u, autoActivate)
            }.onFailure { e ->
                val msg = e.message ?: "网络错误"
                addLog("CONFIG", "下载配置失败：$msg")
                showToast("下载失败：$msg")
            }
        }
    }

    /** 深链 `qingyu://import?url=...&name=...` 与界面「从 URL 导入」共用入口；深链传入 autoActivate = false。 */
    fun importConfigFromUrl(url: String, name: String = "", autoActivate: Boolean = true) =
        importCustomYamlFromUrl(url, name, autoActivate)

    /** 粘贴文本导入并启用（自动识别 Clash YAML / Loon .conf）。 */
    fun importCustomYamlText(name: String, text: String) {
        saveCustomYaml(name.ifBlank { "本地粘贴的配置" }, text, "")
    }

    /** 本地文件导入（系统文件选择器返回的 content:// Uri）：在 IO 线程读取后导入；外部深链传入 autoActivate = false。 */
    fun importConfigFromUri(uri: Uri, displayName: String? = null, autoActivate: Boolean = true) {
        if (_yamlImporting.value) return
        _yamlImporting.value = true
        viewModelScope.launch {
            val read = withContext(Dispatchers.IO) { runCatching { readUriConfig(uri) } }
            _yamlImporting.value = false
            read.onSuccess { (fileName, content) ->
                val useName = displayName?.trim()?.takeIf { it.isNotBlank() } ?: fileName
                addLog("CONFIG", "本地文件导入：$useName（${content.toByteArray(Charsets.UTF_8).size} 字节）")
                saveCustomYaml(useName, content, uri.toString(), autoActivate)
            }.onFailure { e ->
                val msg = e.message ?: "读取文件失败"
                addLog("CONFIG", "读取本地文件失败：$msg")
                showToast("读取失败：$msg")
            }
        }
    }

    /** 加载内置「轻羽默认模板」并保存为可编辑配置档案 + 立即启用。 */
    fun loadDefaultTemplate() {
        saveCustomYaml(DefaultTemplate.PROFILE_NAME, DefaultTemplate.YAML, "builtin://qingyu-default-template")
    }

    private fun saveCustomYaml(name: String, raw: String, sourceUrl: String, autoActivate: Boolean = true) {
        if (raw.isBlank()) {
            showToast("配置内容为空")
            return
        }
        // v0.3.0：万能资源解析器 —— 粘贴 / 文件 / URL 下载得到的任意受支持资源（Loon 插件 .lpx / Surge .sgmodule /
        // 规则集 .list / Base64 或纯文本节点 URI / SIP008 / Loon·Surge [Proxy] 行 / Quantumult X 行）自动转换为 mihomo YAML。
        val detected = UniversalResourceParser.detect(raw, name)
        var saveName = name
        var saveRaw = raw
        if (detected.kind != ResourceKind.UNKNOWN && !detected.isFullConfig) {
            val converted = UniversalResourceParser.toMihomoYaml(detected)
            addLog("CONFIG", "万能资源解析器：识别为 ${detected.kind.label}（${UniversalResourceParser.summaryLine(detected)}）→ 已转换为 mihomo YAML")
            saveRaw = converted
            if (saveName.isBlank() || saveName == "本地粘贴的配置") saveName = detected.kind.label
            showToast("已识别 ${detected.kind.label}：${UniversalResourceParser.summaryLine(detected)}")
        }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val res = ProfileManager.importText(qingyuApp, saveName, saveRaw, sourceUrl).getOrThrow()
                    // H-02：外部深链 / 文件导入（autoActivate = false）只保存为未启用档案，不激活、不改当前生效配置
                    if (autoActivate) ProfileManager.activate(qingyuApp, res.meta.id).getOrThrow()
                    // v0.3.1：导入并激活后立即把 YAML 里真实的 proxy-groups / rules 同步到界面
                    res to if (autoActivate) parseProfileUi(res.yaml, _state.value, res.meta.name) else null
                }
            }
            outcome.onSuccess { (res, synced) ->
                val meta = res.meta
                if (synced == null) {
                    _profileRevision.value = _profileRevision.value + 1
                    addLog(
                        "CONFIG",
                        "已保存为未启用配置档案「${meta.name}」：${meta.sourceLabel} · ${meta.sizeLabel} · ${meta.lineCount} 行 · ${meta.summary}（等待手动启用）"
                    )
                    showToast("已保存为未启用档案「${meta.name}」，请在「配置管理与导入」中手动启用")
                    return@onSuccess
                }
                mutate { s ->
                    applySyncedProfileUi(
                        s.copy(useCustomYaml = true, customYamlName = meta.name, customYamlProfileId = meta.id),
                        synced,
                    )
                }
                _profileRevision.value = _profileRevision.value + 1
                addLog(
                    "CONFIG",
                    "已保存并启用配置档案「${meta.name}」：${meta.sourceLabel} · ${meta.sizeLabel} · ${meta.lineCount} 行 · ${meta.summary} · 转换/解析提醒 ${meta.warningCount} 条"
                )
                // 构建统一损失报告并跳转到报告页
                val items = meta.warnings.map { w ->
                    LossItem(
                        severity = when {
                            w.contains("不支持") || w.contains("Script") || w.contains("Rewrite") || w.contains("MITM") -> LossSeverity.UNSUPPORTED
                            w.contains("忽略") || w.contains("丢弃") || w.contains("已跳过") -> LossSeverity.DROPPED
                            w.contains("近似") || w.contains("映射") -> LossSeverity.APPROXIMATED
                            else -> LossSeverity.INFO
                        },
                        code = "import.warning",
                        sourceItem = w.take(100),
                        reason = w,
                    )
                }
                _lastImportSummary.value = listOf(
                    "档案「${meta.name}」",
                    meta.sourceLabel,
                    meta.sizeLabel,
                    "${meta.lineCount} 行",
                    meta.summary,
                ).filter { it.isNotBlank() }.joinToString(" · ") +
                    " · 转换/解析提醒 ${meta.warningCount} 条" +
                    if (synced.groupCount > 0 || synced.ruleCount > 0) {
                        " · 已同步策略组 ${synced.groupCount} 个、规则 ${synced.ruleCount} 条"
                    } else {
                        ""
                    }
                _lastImportReport.value = LossReport(items)
                navigateTo("import_report")
                // end of report block
                if (synced.groupCount > 0 || synced.ruleCount > 0) {
                    addLog("CONFIG", "已同步策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条到界面")
                }
                if (res.converted) {
                    addLog("CONFIG", "Loon .conf 已转换为 mihomo YAML：${meta.summary}（提醒 ${meta.warningCount} 条，详见配置管理与导入）")
                    showToast("Loon 转换完成并启用：${meta.summary}（${meta.warningCount} 条提醒）")
                } else {
                    showToast("已导入并启用「${meta.name}」：策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条，点仪表盘开启即可运行！")
                }
                syncLiveProxySelections()
            }.onFailure { e ->
                val msg = e.message ?: "未知错误"
                addLog("CONFIG", "保存配置档案失败：$msg")
                showToast("导入失败：$msg")
            }
        }
    }

    /** 激活指定配置档案（复制为 custom_config.yaml，重连内核后生效）；v0.3.1：同步档案真实策略组 / 规则到界面。 */
    fun activateProfile(id: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val meta = ProfileManager.get(qingyuApp, id) ?: error("配置档案不存在")
                    val yaml = ProfileManager.activate(qingyuApp, id).getOrThrow()
                    Triple(meta, yaml, parseProfileUi(yaml, _state.value, meta.name))
                }
            }
            res.onSuccess { (meta, _, synced) ->
                mutate { s ->
                    applySyncedProfileUi(
                        s.copy(useCustomYaml = true, customYamlName = meta.name, customYamlProfileId = meta.id),
                        synced,
                    )
                }
                _profileRevision.value = _profileRevision.value + 1
                addLog("CONFIG", "已激活配置档案「${meta.name}」（${meta.sourceLabel} · ${meta.sizeLabel}）")
                if (synced.groupCount > 0 || synced.ruleCount > 0) {
                    addLog("CONFIG", "已同步策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条到界面")
                }
                showToast("已启用「${meta.name}」：策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条，重连内核后生效")
                syncLiveProxySelections()
            }.onFailure { e ->
                showToast("启用失败：${e.message ?: "未知错误"}")
            }
        }
    }

    fun renameProfile(id: String, newName: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { ProfileManager.rename(qingyuApp, id, newName) }
            res.onSuccess { meta ->
                if (_state.value.customYamlProfileId == meta.id) mutate { it.copy(customYamlName = meta.name) }
                _profileRevision.value = _profileRevision.value + 1
                addLog("CONFIG", "重命名配置档案：${meta.name}")
                showToast("已重命名为「${meta.name}」")
            }.onFailure { e ->
                showToast("重命名失败：${e.message ?: "未知错误"}")
            }
        }
    }

    fun deleteProfile(id: String) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val wasActive = _state.value.customYamlProfileId == id
                    val res = ProfileManager.delete(qingyuApp, id).getOrThrow()
                    var next: ProfileMeta? = null
                    var nextSynced: ProfileUiResult? = null
                    if (wasActive) {
                        next = res.remaining.firstOrNull()
                        if (next != null) {
                            val yaml = ProfileManager.activate(qingyuApp, next.id).getOrThrow()
                            nextSynced = parseProfileUi(yaml, _state.value, next.name)
                        } else {
                            CustomYaml.delete(qingyuApp)
                        }
                    }
                    DeleteProfileOutcome(res, next, nextSynced, wasActive)
                }
            }
            outcome.onSuccess { out ->
                val res = out.result
                val next = out.next
                val nextSynced = out.synced
                val deletedName = res.deleted?.name ?: "配置"
                if (out.wasActive) {
                    if (next != null) {
                        mutate { s ->
                            var base = s.copy(useCustomYaml = true, customYamlName = next.name, customYamlProfileId = next.id)
                            if (nextSynced != null) base = applySyncedProfileUi(base, nextSynced)
                            base
                        }
                        addLog("CONFIG", "已删除配置档案「$deletedName」，自动切换到「${next.name}」")
                        if (nextSynced != null && (nextSynced.groupCount > 0 || nextSynced.ruleCount > 0)) {
                            addLog("CONFIG", "已同步策略组 ${nextSynced.groupCount} 个 · 规则 ${nextSynced.ruleCount} 条到界面")
                        }
                        showToast("已删除「$deletedName」，已切换到「${next.name}」")
                        syncLiveProxySelections()
                    } else {
                        mutate {
                            it.copy(
                                useCustomYaml = false,
                                customYamlName = "",
                                customYamlProfileId = "",
                                groups = Defaults.groups,
                                rules = Defaults.rules,
                                groupSelections = Defaults.selections,
                                // RULES-142：切回内置不回落 example.com 演示规则集，诚实为空
                                ruleSets = emptyList(),
                            )
                        }
                        addLog("CONFIG", "已删除配置档案「$deletedName」，已切回内置配置")
                        showToast("已删除「$deletedName」，已切回内置配置")
                    }
                } else {
                    addLog("CONFIG", "已删除配置档案「$deletedName」")
                    showToast("已删除「$deletedName」")
                }
                _profileRevision.value = _profileRevision.value + 1
            }.onFailure { e ->
                showToast("删除失败：${e.message ?: "未知错误"}")
            }
        }
    }

    /**
     * v0.3.1：切回内置示例配置 —— 界面策略组 / 规则恢复为内置默认（[Defaults.groups] / [Defaults.rules]），
     * **不删除**已保存的配置档案（可随时再启用）。
     */
    fun resetToBuiltInConfig() {
        mutate {
            it.copy(
                useCustomYaml = false,
                customYamlProfileId = "",
                groups = Defaults.groups,
                rules = Defaults.rules,
                groupSelections = Defaults.selections,
                // RULES-142：切回内置不回落 example.com 演示规则集，诚实为空
                ruleSets = emptyList(),
            )
        }
        addLog("CONFIG", "已切回内置示例配置：界面恢复内置策略组 ${Defaults.groups.size} 个 · 规则 ${Defaults.rules.size} 条（已保存的配置档案保留，可随时再启用）")
        showToast("已切回内置示例配置")
    }

    /** 启用 / 切回内置示例配置（重连内核后生效）。关闭时保留已保存的档案，可随时再启用。 */
    fun setUseCustomYaml(enabled: Boolean) {
        if (!enabled) {
            if (!_state.value.useCustomYaml && _state.value.customYamlProfileId.isBlank() &&
                _state.value.groups == Defaults.groups && _state.value.rules == Defaults.rules
            ) return
            resetToBuiltInConfig()
            return
        }
        if (_state.value.useCustomYaml) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val target = ProfileManager.get(qingyuApp, _state.value.customYamlProfileId)
                        ?: ProfileManager.list(qingyuApp).firstOrNull()
                    if (target != null) {
                        val yaml = ProfileManager.activate(qingyuApp, target.id).getOrThrow()
                        target to parseProfileUi(yaml, _state.value, target.name)
                    } else {
                        val legacy = ProfileManager.migrateLegacy(
                            qingyuApp,
                            _state.value.customYamlName.ifBlank { "旧版自定义 YAML" },
                        )
                        if (legacy != null) {
                            val yaml = ProfileManager.activate(qingyuApp, legacy.id).getOrThrow()
                            legacy to parseProfileUi(yaml, _state.value, legacy.name)
                        } else null
                    }
                }
            }
            res.onSuccess { m ->
                if (m == null) {
                    showToast("还没有保存的配置，请先导入或加载默认模板")
                } else {
                    val (target, synced) = m
                    mutate { s ->
                        applySyncedProfileUi(
                            s.copy(useCustomYaml = true, customYamlName = target.name, customYamlProfileId = target.id),
                            synced,
                        )
                    }
                    _profileRevision.value = _profileRevision.value + 1
                    addLog("CONFIG", "已启用自定义配置：${target.name}（重连内核后生效）")
                    if (synced.groupCount > 0 || synced.ruleCount > 0) {
                        addLog("CONFIG", "已同步策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条到界面")
                    }
                    showToast("已启用「${target.name}」：策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条，重连内核后生效")
                    syncLiveProxySelections()
                }
            }.onFailure { e ->
                showToast("启用失败：${e.message ?: "未知错误"}")
            }
        }
    }

    /** 删除 custom_config.yaml 并切回内置配置（保留配置档案列表）。 */
    fun deleteCustomYaml() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { CustomYaml.delete(qingyuApp) }
            mutate {
                it.copy(
                    useCustomYaml = false,
                    customYamlName = "",
                    customYamlProfileId = "",
                    groups = Defaults.groups,
                    rules = Defaults.rules,
                    groupSelections = Defaults.selections,
                    // RULES-142：切回内置不回落 example.com 演示规则集，诚实为空
                    ruleSets = emptyList(),
                )
            }
            _profileRevision.value = _profileRevision.value + 1
            addLog("CONFIG", "已删除 custom_config.yaml（切回内置配置）")
            showToast("已切回内置示例配置")
        }
    }

    // ------------------------------------------------------------ 配置 → 界面同步（v0.3.1）

    /**
     * RULES-142：档案 → 界面同步结果。[synced] 为 [ProfileUiSync] 的策略组 / 规则；
     * [ruleSets] 为同一份档案 YAML 顶层 `rule-providers:` 解析出的真实远程规则集
     * （档案没有该段时为空列表，诚实空状态，绝不回落演示数据）。
     * 仪表盘计数与远程规则集列表同源于写入后的 `state.ruleSets`。
     */
    private data class ProfileUiResult(
        val synced: SyncedProfileUi,
        val ruleSets: List<RuleSetItem>,
    ) {
        val groups: List<ProxyGroup> get() = synced.groups
        val rules: List<RuleItem> get() = synced.rules
        val groupCount: Int get() = synced.groupCount
        val ruleCount: Int get() = synced.ruleCount
    }

    /** RULES-142：历史演示规则集（Defaults 种子）的固定 id；与 example.com URL 同时命中才算演示数据。 */
    private fun withoutDemoRuleSets(sets: List<RuleSetItem>): List<RuleSetItem> =
        sets.filterNot {
            it.id in setOf("rs_ai", "rs_cn", "rs_ad") && it.url.contains("example.com", ignoreCase = true)
        }

    /**
     * 把 [ProfileUiSync] 解析出的真实策略组 / 规则写入界面状态：
     * - 策略组 / 规则非空才替换（配置里确实没有对应段时保留界面现有内容，避免界面被清空）；
     * - RULES-142：远程规则集以当前档案的 rule-providers 为准整体替换（含空列表），
     *   计数与列表同源，不保留上一份档案 / 演示数据；
     * - 每个策略组默认选中第一个成员（已有且仍有效的选中项保留）。
     */
    private fun applySyncedProfileUi(state: AppState, result: ProfileUiResult): AppState {
        val synced = result.synced
        val groups = if (synced.groups.isNotEmpty()) synced.groups else state.groups
        val rules = if (synced.rules.isNotEmpty()) synced.rules else state.rules
        // CFG-26：保留不在当前档案里的组选中项，档案切回时恢复默认节点；当前组以有效选中优先。
        val selections = LinkedHashMap<String, String>()
        state.groupSelections.forEach { (groupId, pick) ->
            if (groupId.isNotBlank() && pick.isNotBlank()) selections[groupId] = pick
        }
        groups.forEach { g ->
            val prev = state.groupSelections[g.id]
            val pick = if (prev != null && g.items.contains(prev)) prev else g.items.firstOrNull().orEmpty()
            if (pick.isNotBlank()) selections[g.id] = pick
        }
        return state.copy(
            groups = groups,
            rules = rules,
            groupSelections = selections,
            ruleSets = result.ruleSets,
        )
    }

    /**
     * v0.3.8：解析配置 YAML 并按当前真实节点（订阅 / 手动添加，自动剔除内置策略与机场提示假节点）
     * 展开带 `filter:` / `use:` 的策略组，让策略页在启动 mihomo 之前就能看到实际命中的 HK/TW/JP/SG/US 节点。
     *
     * CFG-26：界面同步必须与 MihomoEngine 用同一份「合体 / 救回后」YAML。退化 9 组
     * （只有 `proxies: ["DIRECT"]`、无 use/filter）只在 [SubscriptionMerger.mergeForState]
     * 运行期补挂 use+filter；若直接解析原始档案，策略页仍显示 DIRECT-only。
     * 这里把救回后的 YAML 传入 [ProfileUiSync]（不回写档案文件，避免把合成
     * proxy-providers 里的真实订阅地址持久化进档案），再按真实节点展开，
     * 冷启动、档案切换、导入激活与订阅刷新（resync）无需重启即可看到展开节点。
     * 合体失败 / 非配置壳时回落原始 YAML，不影响既有档案切换。
     */
    private fun parseProfileUi(
        yaml: String,
        state: AppState,
        profileName: String = state.customYamlName,
    ): ProfileUiResult {
        val effectiveYaml = runCatching {
            SubscriptionMerger.mergeForState(yaml, state, profileName).yaml
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: yaml
        val synced = ProfileUiSync.parse(effectiveYaml)
        // RULES-142：远程规则集与策略组 / 规则取自同一份生效 YAML 的 rule-providers
        val ruleSets = parseProfileRuleSets(effectiveYaml, synced.rules, state.ruleSets)
        if (synced.groups.isEmpty()) return ProfileUiResult(synced, ruleSets)
        val expanded = runCatching {
            ProfileUiSync.expandGroupsWithNodes(synced.groups, state.nodes)
        }.getOrDefault(synced.groups)
        val result = if (expanded === synced.groups) synced else synced.copy(groups = expanded)
        return ProfileUiResult(result, ruleSets)
    }

    /**
     * RULES-142：解析顶层 `rule-providers:`（块式与流式）为真实远程规则集列表。
     * 名称 / 类型（type）/ behavior / format / url / path 以档案为准；策略目标取
     * `RULE-SET,<name>,<target>` 规则的引用（无引用时 target 为空，界面如实显示「未引用」）。
     * 条目数与更新时间不在档案里：同名档案规则集保留上次内核 /providers/rules 同步的
     * 真实值，其余 count=0 +「未同步更新时间」，界面显示「条目数未知」，绝不编造。
     * [RuleSetItem.updated] 承载「type · behavior/format · 更新状态」复合文案
     * （模型无 type 字段，Models.kt 不在本单白名单内）。
     */
    private fun parseProfileRuleSets(
        yaml: String,
        rules: List<RuleItem>,
        previous: List<RuleSetItem>,
    ): List<RuleSetItem> {
        val providers = extractRuleProviders(yaml)
        if (providers.isEmpty()) return emptyList()
        val targetByName = rules
            .filter { it.matchType.equals("RULE-SET", ignoreCase = true) }
            .associate { it.pattern.trim() to (it.action to it.target) }
        val previousByName = previous
            .filter { it.id.startsWith(PROFILE_RULE_SET_ID_PREFIX) }
            .associateBy { it.name }
        return providers.map { (name, fields) ->
            val type = fields["type"]?.trim().orEmpty().ifBlank { "http" }
            val behavior = fields["behavior"]?.trim().orEmpty()
            val format = fields["format"]?.trim().orEmpty()
            val kind = listOf(type, behavior.ifBlank { format })
                .filter { it.isNotBlank() }.joinToString(" · ")
            val prev = previousByName[name]
            val (action, target) = targetByName[name] ?: ("proxy" to "")
            RuleSetItem(
                id = PROFILE_RULE_SET_ID_PREFIX + name,
                name = name,
                url = fields["url"]?.trim().orEmpty()
                    .ifBlank { fields["path"]?.trim().orEmpty() },
                action = action,
                target = target,
                count = prev?.count ?: 0,
                updated = prev?.updated?.takeIf { it.isNotBlank() }
                    ?: "$kind · 未同步更新时间",
                on = true,
            )
        }
    }

    /**
     * 抽取顶层 `rule-providers:` 的条目（name → 直接子字段）。支持：
     * 块式（`name:` + 缩进子键）、条目流式（`name: {type: http, url: ...}`）、
     * 顶层流式（`rule-providers: {name: {...}, ...}`，可跨行）。
     * 解析失败 / 无该段返回空表（调用方诚实空状态）。
     */
    private fun extractRuleProviders(yaml: String): List<Pair<String, Map<String, String>>> {
        val lines = yaml.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val indent = raw.length - raw.trimStart().length
            val text = raw.trim()
            if (indent != 0 || text.isBlank() || text.startsWith("#")) {
                i++
                continue
            }
            val kv = splitYamlKeyValue(text)
            if (kv == null || unquoteYaml(kv.first) != "rule-providers") {
                i++
                continue
            }
            val rest = kv.second.trim()
            if (rest.startsWith("{")) {
                val buf = StringBuilder(rest)
                var j = i + 1
                while (yamlBracketBalance(buf.toString()) > 0 && j < lines.size) {
                    val t = lines[j].trim()
                    if (t.isNotEmpty()) buf.append(' ').append(t)
                    j++
                }
                return parseFlowRuleProviders(buf.toString())
            }
            if (rest.isNotEmpty()) return emptyList()
            // 块式：收集到下一个顶层键为止
            val block = ArrayList<Pair<Int, String>>()
            var j = i + 1
            while (j < lines.size) {
                val line = lines[j]
                val ind = line.length - line.trimStart().length
                val t = line.trim()
                if (t.isBlank() || t.startsWith("#")) {
                    j++
                    continue
                }
                if (ind == 0) break
                block.add(ind to t)
                j++
            }
            return parseBlockRuleProviders(block)
        }
        return emptyList()
    }

    private fun parseBlockRuleProviders(
        block: List<Pair<Int, String>>,
    ): List<Pair<String, Map<String, String>>> {
        if (block.isEmpty()) return emptyList()
        val entryIndent = block.minOf { it.first }
        val out = ArrayList<Pair<String, Map<String, String>>>()
        var name: String? = null
        var fields = LinkedHashMap<String, String>()
        fun flush() {
            val n = name?.trim().orEmpty()
            if (n.isNotEmpty() && out.none { it.first == n }) out.add(n to fields.toMap())
        }
        for ((ind, text) in block) {
            if (ind == entryIndent) {
                val kv = splitYamlKeyValue(text) ?: continue
                flush()
                name = unquoteYaml(kv.first)
                fields = LinkedHashMap()
                val rest = kv.second.trim()
                if (rest.startsWith("{")) {
                    fields.putAll(parseFlowScalarMap(rest))
                } else if (rest.isNotEmpty()) {
                    // 条目是标量而非映射：不是合法 rule-provider，跳过该条目
                    name = null
                }
            } else if (name != null) {
                val kv = splitYamlKeyValue(text) ?: continue
                val key = unquoteYaml(kv.first).lowercase()
                val value = kv.second.trim()
                if (key in RULE_PROVIDER_FIELDS && value.isNotEmpty() && !value.startsWith("{") && !value.startsWith("[")) {
                    fields[key] = unquoteYaml(stripYamlComment(value))
                }
            }
        }
        flush()
        return out
    }

    private fun parseFlowRuleProviders(
        raw: String,
    ): List<Pair<String, Map<String, String>>> {
        val body = raw.trim().removePrefix("{").removeSuffix("}").trim()
        if (body.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, Map<String, String>>>()
        for (part in splitYamlTopLevel(body)) {
            val kv = splitYamlKeyValue(part.trim()) ?: continue
            val name = unquoteYaml(kv.first).trim()
            val value = kv.second.trim()
            if (name.isEmpty() || !value.startsWith("{")) continue
            if (out.none { it.first == name }) out.add(name to parseFlowScalarMap(value))
        }
        return out
    }

    /** 流式映射 `{type: http, url: "..."}` → 直接标量字段（只取规则集关心的键）。 */
    private fun parseFlowScalarMap(raw: String): Map<String, String> {
        val body = raw.trim().removePrefix("{").removeSuffix("}").trim()
        if (body.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in splitYamlTopLevel(body)) {
            val kv = splitYamlKeyValue(part.trim()) ?: continue
            val key = unquoteYaml(kv.first).lowercase()
            val value = kv.second.trim()
            if (key in RULE_PROVIDER_FIELDS && value.isNotEmpty() && !value.startsWith("{") && !value.startsWith("[")) {
                out[key] = unquoteYaml(value)
            }
        }
        return out
    }

    /** 找第一个不在引号 / 括号内的 `:` 拆 key/value（URL 里的 `://` 在 value 侧，不受影响）。 */
    private fun splitYamlKeyValue(text: String): Pair<String, String>? {
        var quote: Char? = null
        var depth = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') {
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                '[', '{', '(' -> depth++
                ']', '}', ')' -> depth = (depth - 1).coerceAtLeast(0)
                ':' -> if (depth == 0) {
                    val k = text.substring(0, i).trim()
                    if (k.isEmpty()) return null
                    return k to text.substring(i + 1).trim()
                }
            }
            i++
        }
        return null
    }

    /** 按顶层逗号切分（尊重引号与 `[] {}` 嵌套）。 */
    private fun splitYamlTopLevel(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                sb.append(ch)
                if (quote == '"' && ch == '\\' && i + 1 < text.length) {
                    sb.append(text[i + 1])
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    quote = ch
                    sb.append(ch)
                }
                '[', '{', '(' -> {
                    depth++
                    sb.append(ch)
                }
                ']', '}', ')' -> {
                    depth = (depth - 1).coerceAtLeast(0)
                    sb.append(ch)
                }
                ',' -> if (depth == 0) {
                    out.add(sb.toString())
                    sb.setLength(0)
                } else {
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
            i++
        }
        if (sb.isNotBlank()) out.add(sb.toString())
        return out
    }

    private fun yamlBracketBalance(text: String): Int {
        var depth = 0
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') {
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                '[', '{' -> depth++
                ']', '}' -> depth--
            }
            i++
        }
        return depth
    }

    /** 去掉行内注释（`#` 前有空白且不在引号内）。 */
    private fun stripYamlComment(text: String): String {
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\') i++
                else if (ch == quote) quote = null
            } else if (ch == '"' || ch == '\'') {
                quote = ch
            } else if (ch == '#' && i > 0 && text[i - 1].isWhitespace()) {
                return text.substring(0, i).trim()
            }
            i++
        }
        return text.trim()
    }

    private fun unquoteYaml(raw: String): String {
        val s = raw.trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length - 1)
                .replace("\\\"", "\"").replace("\\\\", "\\")
        }
        if (s.length >= 2 && s.startsWith("'") && s.endsWith("'")) {
            return s.substring(1, s.length - 1).replace("''", "'")
        }
        return s
    }

    /**
     * v0.3.8：订阅 / 节点刷新后，重新解析当前生效的配置档案并用最新节点展开 `filter:` 策略组。
     * 这样策略页无需重启 mihomo 就能看到新订阅命中的真实节点名。
     */
    private suspend fun resyncActiveProfileGroups() {
        val cur = _state.value
        if (!cur.customYamlEnabled) return
        val profileId = cur.customYamlProfileId
        val yaml = withContext(Dispatchers.IO) {
            runCatching {
                if (profileId.isNotBlank()) ProfileManager.readYaml(qingyuApp, profileId) else CustomYaml.read(qingyuApp)
            }.getOrNull()
        }.orEmpty()
        if (yaml.isBlank()) return
        val synced = runCatching { parseProfileUi(yaml, _state.value) }.getOrNull() ?: return
        val filteredGroups = synced.groups.count { it.filter.isNotBlank() }
        mutate { s -> applySyncedProfileUi(s, synced) }
        if (filteredGroups > 0) {
            addLog("CONFIG", "订阅 / 节点更新：已按最新节点重新展开 $filteredGroups 个带过滤条件的策略组")
        }
    }

    /**
     * ALIVE-112：读取 GET /proxies 的叶子节点真实 `alive`。
     *
     * FD-123：统一走 MihomoRuntime.activeApi() 的 MihomoApiClient（共享连接池、
     * 停止/切换时显式 close/cancel），不再另开 HttpURLConnection 直读控制器
     * 留一条无人关闭的连接路径；secret 仍只进 Authorization 头、绝不写日志。
     * 任何失败（内核未运行 / 控制器无响应 / 非 200）都返回空表表示未知，不误报降级。
     */
    private fun fetchLeafAlive(): Map<String, Boolean> {
        val api = MihomoRuntime.activeApi() ?: return emptyMap()
        return api.fetchProxiesBody()
            .mapCatching { body -> parseLeafAlive(body) }
            .getOrDefault(emptyMap())
    }

    /** mihomo 运行中：读取控制器 `/proxies` 的实时 `now` 选择项，同步到界面策略组的当前选中项。 */
    private fun syncLiveProxySelections() {
        val api = MihomoRuntime.activeApi() ?: return
        // ALIVE-109：周期同步防重入，上一轮 /proxies 未回来时不叠加。
        if (liveSyncInFlight) return
        liveSyncInFlight = true
        viewModelScope.launch {
            try {
                val (res, leafAlive, kernelRuleProviders) = withContext(Dispatchers.IO) {
                    // RULES-142：顺带读内核真实 rule-providers（条目数 / 更新时间），失败为 null 不动现有列表
                    Triple(
                        api.fetchProxiesNow(),
                        fetchLeafAlive(),
                        api.fetchRuleProviders().getOrNull()?.providers.orEmpty(),
                    )
                }
                res.onSuccess { nowMap ->
                    if (nowMap.isEmpty() && leafAlive.isEmpty() && kernelRuleProviders.isEmpty()) return@onSuccess
                    var changed = 0
                    var unavailableGroups = 0
                    var degradedNow = false
                    var degradedTransition = false
                    mutate { s ->
                        var selections = s.groupSelections
                        val mainGroup = preferredMainExitGroup(s.groups)
                        // ALIVE-112：沿内核 now 链跟到叶子名（主入口 → 地区组 → 节点），
                        // 供 alive 判定当前出口；链走不通时回落界面解析的出口节点名。
                        var exitLeafName = currentExitNode(s)?.name.orEmpty()
                        var cursor = mainGroup?.name.orEmpty()
                        var guard = 0
                        while (cursor.isNotBlank() && guard < 8) {
                            guard++
                            val now = nowMap[cursor]?.trim().orEmpty()
                            if (now.isBlank()) break
                            if (s.groups.any { it.name == now }) {
                                cursor = now
                            } else {
                                exitLeafName = now
                                break
                            }
                        }
                        degradedNow = liveExitDegraded(s, leafAlive, exitLeafName)
                        // ALIVE-112：测速全失败 / alive 全死写入的 COMPATIBLE 是降级锁存，
                        // 内核 now 仍是旧节点名（如 Hong Kong 03）绝不能把它覆盖回
                        // 「已连接」——这正是 ALIVE-109 在真机上约 20 秒后被周期同步
                        // 冲掉、首页恢复假已连接的原因。锁存只在 alive 证明当前出口
                        // 存活、实测成功、手动切换或断开时解除。
                        val exitProvenAlive = leafAlive[exitLeafName] == true
                        val latched = mainGroup != null &&
                            selections[mainGroup.id]?.trim()
                                .equals(COMPATIBLE_EXIT, ignoreCase = true) &&
                            preUnavailableSelections.containsKey(mainGroup.id) &&
                            !exitProvenAlive
                        s.groups.forEach { g ->
                            // 主入口组在降级 / 锁存期间不接受内核 now 覆盖（见上）。
                            if (mainGroup != null && g.id == mainGroup.id && (degradedNow || latched)) {
                                return@forEach
                            }
                            val now = nowMap[g.name]?.trim().orEmpty()
                            // UI-105：now=COMPATIBLE 表示该组无可用节点（provider 拉取失败等），
                            // 必须把占位写回选择，覆盖残留的旧节点名；provider 真实节点名即使
                            // 不在界面成员列表里也照实同步，出口显示以 now 为准。
                            val isUnavailable = now.equals(COMPATIBLE_EXIT, ignoreCase = true)
                            if (isUnavailable) unavailableGroups++
                            // 界面成员用内部 id 时把 now 名称映射回 id，策略页选中态与出口一致。
                            val resolved = s.nodes.firstOrNull { it.name == now }?.id
                                ?: s.groups.firstOrNull { it.name == now }?.id
                                ?: now
                            if (now.isNotBlank() && selections[g.id] != resolved) {
                                if (isUnavailable) {
                                    // ALIVE-109：覆盖前保存用户原本选中的成员，断开时恢复，
                                    // 避免「无可用节点」文案粘连到断开态的「已选节点」。
                                    val original = selections[g.id]?.trim().orEmpty()
                                    if (original.isNotBlank() &&
                                        !original.equals(COMPATIBLE_EXIT, ignoreCase = true)
                                    ) {
                                        preUnavailableSelections.putIfAbsent(g.id, original)
                                    }
                                } else {
                                    // 内核已恢复真实出口，原选择记录作废。
                                    preUnavailableSelections.remove(g.id)
                                }
                                selections = selections + (g.id to resolved)
                                changed++
                            }
                        }
                        if (degradedNow && mainGroup != null) {
                            val original = selections[mainGroup.id]?.trim().orEmpty()
                            if (original.isNotBlank() &&
                                !original.equals(COMPATIBLE_EXIT, ignoreCase = true)
                            ) {
                                preUnavailableSelections.putIfAbsent(mainGroup.id, original)
                            }
                            if (!original.equals(COMPATIBLE_EXIT, ignoreCase = true)) {
                                selections = selections + (mainGroup.id to COMPATIBLE_EXIT)
                                changed++
                                degradedTransition = true
                            }
                        }
                        // RULES-142：把内核真实 ruleCount / updatedAt 合并进规则集列表（按名称），
                        // 内核有而界面没有的 provider 也补进来；抓取失败 / 为空时保持档案列表不动。
                        val mergedRuleSets = if (kernelRuleProviders.isEmpty()) {
                            withoutDemoRuleSets(s.ruleSets)
                        } else {
                            val byName = kernelRuleProviders.associateBy { it.name }
                            val existing = withoutDemoRuleSets(s.ruleSets).map { set ->
                                val kp = byName[set.name] ?: return@map set
                                val stamp = kp.updatedAt.trim().replace('T', ' ').take(16)
                                val kind = listOf(kp.vehicleType.trim(), kp.behavior.trim())
                                    .filter { it.isNotBlank() }.joinToString(" · ")
                                set.copy(
                                    count = kp.ruleCount.coerceAtLeast(0),
                                    updated = listOf(kind, stamp.ifBlank { "已加载" })
                                        .filter { it.isNotBlank() }.joinToString(" · "),
                                )
                            }
                            val known = existing.mapTo(HashSet()) { it.name }
                            existing + kernelRuleProviders
                                .filter { it.name.isNotBlank() && it.name !in known }
                                .map { kp ->
                                    val stamp = kp.updatedAt.trim().replace('T', ' ').take(16)
                                    val kind = listOf(kp.vehicleType.trim(), kp.behavior.trim())
                                        .filter { it.isNotBlank() }.joinToString(" · ")
                                    RuleSetItem(
                                        id = PROFILE_RULE_SET_ID_PREFIX + kp.name,
                                        name = kp.name,
                                        url = "",
                                        action = "proxy",
                                        target = "",
                                        count = kp.ruleCount.coerceAtLeast(0),
                                        updated = listOf(kind, stamp.ifBlank { "已加载" })
                                            .filter { it.isNotBlank() }.joinToString(" · "),
                                        on = true,
                                    )
                                }
                        }
                        if (changed == 0 && mergedRuleSets == s.ruleSets) {
                            s
                        } else {
                            s.copy(groupSelections = selections, ruleSets = mergedRuleSets)
                        }
                    }
                    if (degradedTransition) {
                        val aliveCount = leafAlive.values.count { it }
                        addLog(
                            "POLICY",
                            "叶子节点 alive $aliveCount/${leafAlive.size}，当前出口不可用，" +
                                "首页连接状态强降级为连接异常",
                        )
                    }
                    if (changed > 0) addLog("POLICY", "已从 mihomo 实时同步 ${changed} 个策略组的当前选择")
                    // ALIVE-109：周期同步无变化时不重复刷无可用日志，只在状态变化时记。
                    if (unavailableGroups > 0 && changed > 0) {
                        addLog("POLICY", "$unavailableGroups 个策略组当前无可用节点（COMPATIBLE），出口按无可用节点显示")
                    }
                }
            } finally {
                liveSyncInFlight = false
            }
        }
    }

    private data class DeleteProfileOutcome(
        val result: ProfileManager.DeleteOutcome,
        val next: ProfileMeta?,
        val synced: ProfileUiResult?,
        val wasActive: Boolean,
    )

    private fun readUriConfig(uri: Uri): Pair<String, String> {
        val resolver = qingyuApp.contentResolver
        var name = ""
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) name = c.getString(idx).orEmpty()
                }
            }
        }
        if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "本地配置文件"
        val input = resolver.openInputStream(uri) ?: error("无法打开所选文件")
        val bytes = input.use { stream ->
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(chunk)
                if (n < 0) break
                total += n
                if (total > ProfileManager.MAX_BYTES) error("文件超过 ${ProfileManager.MAX_BYTES / 1024 / 1024} MB 上限")
                buf.write(chunk, 0, n)
            }
            buf.toByteArray()
        }
        return name to String(bytes, Charsets.UTF_8)
    }

    // ------------------------------------------------------------ Tailscale 组网（v0.3.0）

    /** 保存 Tailscale 组网配置；启用时先校验（hostname / controlUrl / authKey），校验失败不保存并提示。 */
    fun setTailscale(cfg: TailscaleConfig) {
        if (cfg.enabled) {
            val err = cfg.validationError()
            if (err != null) {
                showToast("Tailscale 配置无效：$err")
                return
            }
        }
        val clean = cfg.copy(
            hostname = cfg.hostname.trim(),
            authKey = cfg.authKey.trim(),
            controlUrl = cfg.controlUrl.trim(),
            exitNode = cfg.exitNode.trim(),
            dialerProxy = cfg.dialerProxy.trim(),
        )
        mutate { it.copy(tailscale = clean) }
        addLog(
            "TAILSCALE",
            if (clean.enabled) "Tailscale 组网已启用：hostname=${clean.hostname.ifBlank { "tsnet 默认" }} · control=${clean.controlUrl.ifBlank { "默认" }} · 重连内核后注入出站 ${TailscaleConfig.PROXY_NAME}"
            else "Tailscale 组网已关闭（重连内核后移除出站 ${TailscaleConfig.PROXY_NAME}）"
        )
        showToast(if (clean.enabled) "Tailscale 已启用，重连内核后生效" else "Tailscale 已关闭，重连内核后生效")
    }

    // ------------------------------------------------------------ 配置全文编辑器（v0.3.0）

    /** 全文编辑保存：覆盖指定配置档案（若正在生效同步 custom_config.yaml），重算统计并刷新列表；v0.3.1：生效档案保存后同步界面。 */
    fun saveProfileYaml(profileId: String, raw: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val meta = ProfileManager.updateYaml(qingyuApp, profileId, raw).getOrThrow()
                    val active = _state.value.useCustomYaml && _state.value.customYamlProfileId == meta.id
                    meta to if (active) ProfileManager.readYaml(qingyuApp, meta.id) else ""
                }
            }
            res.onSuccess { (meta, yaml) ->
                if (_state.value.useCustomYaml && _state.value.customYamlProfileId == meta.id) {
                    val synced = parseProfileUi(yaml, _state.value, meta.name)
                    mutate { s ->
                        applySyncedProfileUi(
                            s.copy(useCustomYaml = true, customYamlName = meta.name, customYamlProfileId = meta.id),
                            synced,
                        )
                    }
                    if (synced.groupCount > 0 || synced.ruleCount > 0) {
                        addLog("CONFIG", "已同步策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条到界面")
                    }
                    syncLiveProxySelections()
                }
                _profileRevision.value = _profileRevision.value + 1
                addLog("CONFIG", "全文编辑已保存：${meta.name}（${meta.sizeLabel} · ${meta.lineCount} 行 · ${meta.summary}）")
                showToast("已保存「${meta.name}」，重连内核后生效")
            }.onFailure { e ->
                val msg = e.message ?: "未知错误"
                addLog("CONFIG", "全文编辑保存失败：$msg")
                showToast("保存失败：$msg")
            }
        }
    }

    // ------------------------------------------------------------ 独立内核管理 / 热更新（v0.3.0）

    /** 检查 MetaCubeX/mihomo 最新内核（Stable 走 releases/latest 302；Alpha = Prerelease-Alpha）。 */
    fun checkCoreUpdate(channel: String = CoreUpdater.CHANNEL_STABLE) {
        val cur = _coreState.value
        if (cur is CoreUiState.Checking || cur is CoreUiState.Downloading) return
        _coreState.value = CoreUiState.Checking
        val chLabel = if (channel == CoreUpdater.CHANNEL_ALPHA) "Alpha" else "Stable"
        addLog("CORE", "检查内核更新（通道 $chLabel · MetaCubeX/mihomo releases/latest 302 跳转，不调用 api.github.com）")
        viewModelScope.launch {
            CoreUpdater.fetchLatest(channel).onSuccess { release ->
                val installed = _coreMeta.value
                if (installed != null && installed.tag == release.tag && CoreUpdater.hasValidHotCore(qingyuApp)) {
                    _coreState.value = CoreUiState.UpToDate(release)
                    addLog("CORE", "内核已是最新：${release.versionLabel}（${release.assetName}）")
                    showToast("内核已是最新：${release.versionLabel}")
                } else {
                    _coreState.value = CoreUiState.Available(release)
                    addLog("CORE", "发现内核 ${release.versionLabel}：${release.assetName} · ${release.downloadUrl}")
                    showToast("发现内核更新：${release.versionLabel}")
                }
            }.onFailure { e ->
                val msg = e.message ?: "检查内核更新失败"
                _coreState.value = CoreUiState.Error(msg)
                addLog("CORE", "检查内核更新失败：$msg")
                showToast(msg)
            }
        }
    }

    /** 下载并安装热更内核（gzip 解压 → ELF 校验 → chmod 755 → 原子替换 → 写 meta）。 */
    fun downloadCoreUpdate(release: CoreRelease) {
        if (_coreState.value is CoreUiState.Downloading) return
        _coreState.value = CoreUiState.Downloading(release)
        addLog("CORE", "开始下载内核：${release.assetName}（${release.downloadUrl}）")
        viewModelScope.launch {
            CoreUpdater.downloadAndInstall(qingyuApp, release) { done, total ->
                val cur = _coreState.value
                if (cur is CoreUiState.Downloading) _coreState.value = cur.copy(downloaded = done, total = total)
            }.onSuccess { outcome ->
                _coreMeta.value = outcome.meta
                _coreState.value = CoreUiState.Installed(outcome.meta)
                addLog(
                    "CORE",
                    "热更内核已安装：${outcome.meta.versionLabel} · 通道 ${outcome.meta.channel} · SHA-256 ${outcome.meta.sha256.take(16)}… · " +
                        "${CoreUpdater.sizeLabel(outcome.meta.sizeBytes)} · 重连内核后生效（失败会自动回落内置内核）"
                )
                showToast("热更内核已安装：${outcome.meta.versionLabel}，重连内核后生效")
            }.onFailure { e ->
                val msg = e.message ?: "下载内核失败"
                _coreState.value = CoreUiState.Error(msg)
                addLog("CORE", "下载内核失败：$msg")
                showToast(msg)
            }
        }
    }

    /** 恢复内置内核：删除热更内核与元数据，重连后使用 APK 内置 libmihomo.so。 */
    fun restoreBundledCore() {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { CoreUpdater.restoreBundled(qingyuApp) }
            _coreMeta.value = null
            _coreState.value = CoreUiState.Idle
            addLog("CORE", if (ok) "已恢复内置内核（删除热更内核与元数据），重连后生效" else "恢复内置内核：部分文件删除失败")
            showToast(if (ok) "已恢复内置内核，重连后生效" else "恢复内置内核：部分文件未能删除")
        }
    }

    // ------------------------------------------------------------ 软件更新

    fun setAutoCheckUpdate(enabled: Boolean) {
        mutate { it.copy(autoCheckUpdate = enabled) }
        addLog("UPDATE", "启动时自动检查更新 → ${if (enabled) "开" else "关"}")
    }

    // ------------------------------------------------------------ 更新下载通道（v0.3.6）

    /** 当前下载通道配置（含最近一次镜像测速得到的自动择优顺序）。 */
    private fun updateDownloadConfig(): UpdateDownloadConfig {
        val mirrorOrder = mirrorOrderFromProbe(_mirrorProbe.value.results)
        return UpdateDownloadConfig.fromState(_state.value, mirrorOrder)
    }

    /** 切换下载通道：自动 / 本机代理 / 镜像加速 / 直连。 */
    fun setUpdateChannel(channel: UpdateChannel) {
        if (_state.value.updateChannel == channel) return
        mutate { it.copy(updateChannel = channel) }
        addLog("UPDATE", "更新下载通道 → ${channel.label}（${defaultChannelHint(channel)}）")
    }

    /** 选择镜像节点：auto（自动择优）/ 5 大内置镜像 id / custom（自定义镜像）。 */
    fun setSelectedMirror(mirrorId: String) {
        val id = mirrorId.trim().ifBlank { UpdateMirrors.AUTO_ID }
        if (_state.value.selectedMirrorId == id) return
        mutate { it.copy(selectedMirrorId = id) }
        val label = when (id) {
            UpdateMirrors.AUTO_ID -> "自动择优"
            UpdateMirrors.CUSTOM_ID -> "自定义镜像（${_state.value.customMirrorUrl.ifBlank { "未填地址" }}）"
            else -> UpdateMirrors.builtinById(id)?.name ?: id
        }
        addLog("UPDATE", "镜像节点 → $label")
    }

    /** 自定义镜像前缀 URL（如 https://my-mirror.example.com/）；输入原样保存，使用时统一规范化。 */
    fun setCustomMirrorUrl(url: String) {
        if (_state.value.customMirrorUrl == url) return
        mutate { it.copy(customMirrorUrl = url) }
    }

    /** 并发测速 5 大内置镜像 + 自定义镜像（Range 0-65535、6 秒超时、跟随重定向）。 */
    fun probeUpdateMirrors() {
        if (_mirrorProbe.value.probing) return
        _mirrorProbe.value = MirrorProbeState(probing = true, results = _mirrorProbe.value.results)
        addLog("UPDATE", "开始镜像测速：5 大内置镜像" + if (UpdateMirrors.customMirror(_state.value.customMirrorUrl) != null) " + 自定义镜像" else "")
        viewModelScope.launch {
            val customUrl = _state.value.customMirrorUrl
            val results = runCatching { UpdateManager.probeMirrors(customUrl) }
                .map { orderProbeResults(it) }
                .getOrElse { e ->
                    addLog("UPDATE", "镜像测速失败：${e.message ?: "未知错误"}")
                    _mirrorProbe.value = MirrorProbeState(probing = false, results = _mirrorProbe.value.results)
                    showToast("镜像测速失败：${e.message ?: "未知错误"}")
                    return@launch
                }
            _mirrorProbe.value = MirrorProbeState(probing = false, results = results)
            addLog("UPDATE", "镜像测速完成：" + results.joinToString(" · ") { "${it.mirror.name} ${it.label}" })
            val fastest = results.firstOrNull { it.reachable }
            if (fastest != null) {
                showToast("测速完成 · 最快 ${fastest.mirror.name}（${fastest.label}）")
            } else {
                showToast("测速完成 · 全部镜像不可用")
            }
        }
    }

    private fun defaultChannelHint(channel: UpdateChannel): String = when (channel) {
        UpdateChannel.AUTO -> "本机代理 → 镜像加速 → 直连"
        UpdateChannel.PROXY -> "仅 127.0.0.1:${MihomoRuntime.MIXED_PORT}"
        UpdateChannel.MIRROR -> "仅 GitHub 镜像"
        UpdateChannel.DIRECT -> "仅直连 GitHub（安全 DNS）"
    }

    /** 检查 GitHub Releases 最新版本。manual=false 为启动静默检查（失败只写日志，不弹错误）。 */
    fun checkForUpdates(manual: Boolean) {
        val cur = _updateState.value
        if (cur is UpdateUiState.Checking || cur is UpdateUiState.Downloading || cur is UpdateUiState.InstallingRoot) return
        if (!manual) {
            if (autoCheckDone) return
            autoCheckDone = true
        }
        // 本地已有校验通过的待安装包：手动检查也直接恢复 ReadyToInstall，不再联网重下
        if (manual) {
            val pending = runCatching {
                UpdateManager.findPendingDownloadedUpdate(getApplication<Application>(), Defaults.APP_VERSION)
            }.getOrNull()
            if (pending != null) {
                _updateState.value = UpdateUiState.ReadyToInstall(pending.file, pending.release)
                addLog("UPDATE", "使用已下载的更新包 ${pending.release.tag_name}（${pending.file.name}）")
                showToast("更新包已就绪，可直接安装")
                return
            }
        }
        val current = Defaults.APP_VERSION
        val betaChannel = UpdateManager.isBetaChannel()
        val betaTag = UpdateManager.currentBetaPreviewTag()
        val config = updateDownloadConfig()
        _updateState.value = UpdateUiState.Checking
        if (manual) {
            addLog(
                "UPDATE",
                if (betaChannel) "手动检查预览版更新（当前 $betaTag · 预览版通道 · 下载 ${config.channel.label}）"
                else "手动检查更新（当前 v$current · 通道 ${config.channel.label}）",
            )
        }
        viewModelScope.launch {
            UpdateManager.fetchLatestRelease(current, config).onSuccess { release ->
                val newer = if (betaChannel) {
                    UpdateManager.isNewerBetaPreview(release.tag_name, betaTag)
                } else {
                    UpdateManager.isNewerVersion(release.tag_name, current)
                }
                if (newer) {
                    _updateState.value = UpdateUiState.Available(release)
                    addLog(
                        "UPDATE",
                        if (betaChannel) "发现新预览版 ${release.tag_name}（当前 $betaTag）"
                        else "发现新版本 ${release.tag_name}（当前 v$current）",
                    )
                    if (manual) {
                        showToast(
                            if (betaChannel) "发现新预览版 ${UpdateManager.versionLabel(release.tag_name)}"
                            else "发现新版本 ${UpdateManager.versionLabel(release.tag_name)}",
                        )
                    }
                } else {
                    _updateState.value = UpdateUiState.UpToDate
                    addLog(
                        "UPDATE",
                        if (betaChannel) "已是最新预览版 $betaTag（远端 ${release.tag_name}）"
                        else "已是最新版本 v$current（远端 ${release.tag_name}）",
                    )
                    if (manual) showToast(if (betaChannel) "已是最新预览版" else "已是最新版本 v$current")
                }
            }.onFailure { e ->
                val msg = e.message ?: "检查更新失败"
                addLog("UPDATE", "检查更新失败：$msg")
                if (manual) {
                    _updateState.value = UpdateUiState.Error(msg)
                    showToast(msg)
                } else {
                    // 启动静默检查失败：回到空闲，不弹错误对话框
                    _updateState.value = UpdateUiState.Idle
                }
            }
        }
    }

    /** 下载新版本 APK 到 cacheDir/updates。 */
    fun downloadUpdate(release: GithubRelease) {
        if (_updateState.value is UpdateUiState.Downloading) return
        val asset = UpdateManager.pickApkAsset(release.assets)
        if (asset == null) {
            val msg = "${UpdateManager.versionLabel(release.tag_name)} 没有可下载的 APK 安装包"
            _updateState.value = UpdateUiState.Error(msg)
            addLog("UPDATE", "下载失败：$msg")
            showToast(msg)
            return
        }
        _updateState.value = UpdateUiState.Downloading(release, 0L, asset.size)
        val config = updateDownloadConfig()
        addLog("UPDATE", "开始下载 ${release.tag_name}：${asset.name}（${asset.size} 字节）· 通道 ${config.channel.label}")
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val result = UpdateManager.downloadApk(
                context = app,
                asset = asset,
                versionLabel = UpdateManager.versionLabel(release.tag_name),
                config = config,
                onStatus = { statusText ->
                    val state = _updateState.value
                    if (state is UpdateUiState.Downloading) {
                        _updateState.value = state.copy(statusText = statusText, speedBps = 0L)
                        if (state.statusText != statusText) addLog("UPDATE", statusText)
                    }
                },
                onProgress = { downloaded, total ->
                    val state = _updateState.value
                    if (state is UpdateUiState.Downloading) {
                        _updateState.value = state.copy(downloaded = downloaded, total = if (total > 0L) total else asset.size)
                    }
                },
                onSpeed = { bytesPerSecond ->
                    val state = _updateState.value
                    if (state is UpdateUiState.Downloading) {
                        _updateState.value = state.copy(speedBps = bytesPerSecond)
                    }
                },
            )
            result.onSuccess { file ->
                // 先落盘待安装元数据，再进入 ReadyToInstall：即使随后跳系统授权页被系统杀进程，重启也能继续安装
                UpdateManager.savePendingUpdate(app, release, asset, file)
                _updateState.value = UpdateUiState.ReadyToInstall(file, release)
                addLog("UPDATE", "下载完成：${file.name}（${file.length()} 字节），可安装")
                showToast("更新包已下载完成")
            }.onFailure { e ->
                val msg = e.message ?: "下载失败"
                _updateState.value = UpdateUiState.Error(msg)
                addLog("UPDATE", "下载失败：$msg")
                showToast(msg)
            }
        }
    }

    /** 安装已下载的更新包：viaRoot=true 走 `su -c pm install -r`，否则调起系统安装器。 */
    fun installUpdate(viaRoot: Boolean) {
        val ready = _updateState.value as? UpdateUiState.ReadyToInstall ?: return
        val app = getApplication<Application>()
        if (viaRoot) {
            _updateState.value = UpdateUiState.InstallingRoot(ready.release)
            addLog("UPDATE", "准备 Root 静默安装 ${ready.release.tag_name}：${ready.file.name}")
            viewModelScope.launch {
                val outcome = UpdateManager.installViaRoot(ready.file)
                if (outcome.started) {
                    // pm install 已成功：新版本装上后旧包与元数据无需保留
                    UpdateManager.clearPendingUpdate(app)
                    addLog("UPDATE", "Root 静默安装已提交：${outcome.message}")
                    showToast(outcome.message)
                    _updateState.value = UpdateUiState.Idle
                } else {
                    addLog("UPDATE", "Root 静默安装失败：${outcome.message}")
                    showToast(outcome.message)
                    _updateState.value = UpdateUiState.Error(outcome.message)
                }
            }
        } else {
            // 免 Root：调起系统安装器（或跳「安装未知应用」设置页）。
            // 此时不清待安装元数据：若用户取消安装器或授权后进程被重启，仍可从本地恢复继续安装；
            // 真装上后下一次启动会因 currentVersion >= tag 自动清理旧包与元数据。
            val outcome = UpdateManager.installViaSystem(app, ready.file)
            addLog("UPDATE", "系统安装器：${outcome.message}")
            showToast(outcome.message)
            _updateState.value = if (outcome.started) UpdateUiState.Idle else UpdateUiState.Error(outcome.message)
        }
    }

    /** 删除已下载的更新包与待安装元数据（对话框里的「删除安装包」）。 */
    fun discardUpdate() {
        when (_updateState.value) {
            is UpdateUiState.Downloading, is UpdateUiState.InstallingRoot -> return
            else -> Unit
        }
        val app = getApplication<Application>()
        updateJob?.cancel()
        _updateState.value = UpdateUiState.Idle
        viewModelScope.launch(Dispatchers.IO) { UpdateManager.clearPendingUpdate(app) }
        addLog("UPDATE", "已删除已下载的更新包")
        showToast("已删除更新包")
    }

    /** 关闭更新对话框（下载中则取消下载；安装中不允许关闭）。 */
    fun dismissUpdate() {
        when (_updateState.value) {
            is UpdateUiState.Downloading -> {
                updateJob?.cancel()
                addLog("UPDATE", "已取消下载更新")
                _updateState.value = UpdateUiState.Idle
            }
            is UpdateUiState.InstallingRoot, is UpdateUiState.Checking -> Unit
            else -> _updateState.value = UpdateUiState.Idle
        }
    }

    fun resetAll() {
        viewModelScope.launch {
            val cur = _state.value
            val fresh = AppState(theme = cur.theme, chartType = cur.chartType, autoCheckUpdate = cur.autoCheckUpdate)
            // 桌面图标回到默认 dark 别名
            if (cur.appIcon != AppIconManager.DEFAULT_KEY) {
                withContext(Dispatchers.IO) { runCatching { AppIconManager.apply(qingyuApp, AppIconManager.DEFAULT_KEY) } }
            }
            // 先落新状态并排队写盘（CONFLATED 通道会冲掉尚未写入的旧快照），再清日志。
            _state.value = fresh
            qingyuApp.updateState(fresh)
            saveRequests.trySend(fresh)
            // v0.2.1：远程连接随重置一并关闭；若装过 Root 守护则一并卸载（避免残留心跳与 token）
            RemoteController.apply(qingyuApp, fresh)
            if (cur.remoteDaemonInstalled) {
                withContext(Dispatchers.IO) { RootDaemonInstaller.uninstall() }
            }
            // v0.2.3：已保存的配置档案与 custom_config.yaml 一并清除（AppState 默认 useCustomYaml=false）
            val hadCustomYaml = cur.useCustomYaml || CustomYaml.exists(qingyuApp) || ProfileManager.list(qingyuApp).isNotEmpty()
            withContext(Dispatchers.IO) {
                CustomYaml.delete(qingyuApp)
                ProfileManager.clearAll(qingyuApp)
            }
            _profileRevision.value = _profileRevision.value + 1
            _rootDaemonStatus.value = null
            DiagLog.clear()
            DiagLog.add("APP", "已重置示例配置（保留主题与图表偏好）")
            if (cur.remoteDaemonInstalled) DiagLog.add("REMOTE", "重置：已卸载 Root 开机常驻守护")
            if (hadCustomYaml) DiagLog.add("CONFIG", "重置：已删除全部配置档案与自定义 YAML")
            showToast("已重置示例配置")
        }
    }
}
