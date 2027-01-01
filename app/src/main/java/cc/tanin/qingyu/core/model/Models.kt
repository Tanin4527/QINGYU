package cc.tanin.qingyu.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 轻羽 · 核心数据模型
 *
 * 与 projects/qingyu/LOON-SPEC.md 和 v0.8.1 原型（projects/qingyu/prototype/index.html）
 * 一一对应的 Kotlin 数据类。所有字段都有默认值，DataStore 里的旧 JSON 缺少新字段时
 * 会回落到默认值（kotlinx.serialization 的默认值语义）。
 *
 * 所有数据类标注 @Immutable：它们是只读快照（修改一律 copy 生成新对象、从不原地改集合），
 * 让 Compose 能对列表行 / 卡片做跳过重组（skippable）。
 */

@Serializable
enum class RunMode(val storageKey: String) {
    @SerialName("vpn")
    VPN("vpn"),

    @SerialName("root")
    ROOT("root");

    companion object {
        fun fromKey(key: String?): RunMode = if (key == "root") ROOT else VPN
    }
}

/**
 * v0.3.6：更新下载通道（持久化到 AppState.updateChannel）。
 * - [AUTO] 自动（推荐）：本机代理 → 镜像加速 → 直连；
 * - [PROXY] 本机代理：只走 127.0.0.1:7890；
 * - [MIRROR] 镜像加速：只走 GitHub 镜像节点（5 大内置镜像 + 可选自定义镜像）；
 * - [DIRECT] 直连：只直连 GitHub（安全 DNS）。
 */
@Serializable
enum class UpdateChannel(val storageKey: String, val label: String) {
    @SerialName("auto")
    AUTO("auto", "自动"),

    @SerialName("proxy")
    PROXY("proxy", "本机代理"),

    @SerialName("mirror")
    MIRROR("mirror", "镜像加速"),

    @SerialName("direct")
    DIRECT("direct", "直连");

    companion object {
        val OPTIONS: List<UpdateChannel> = listOf(AUTO, PROXY, MIRROR, DIRECT)

        fun fromKey(key: String?): UpdateChannel =
            OPTIONS.firstOrNull { it.storageKey == key?.trim()?.lowercase() } ?: AUTO
    }
}

@Immutable
@Serializable
data class RootOptions(
    val mitm: Boolean = false,
    val sysCa: Boolean = false,
    val tproxy: Boolean = false,
    val pinBypass: Boolean = true,
)

@Immutable
@Serializable
data class GroupSsidConfig(
    val default: String = "",
    val cellular: String = "",
    val wifi: String = "",
)

@Immutable
@Serializable
data class NodeItem(
    val id: String,
    val code: String = "UR",
    val name: String = "",
    val proto: String = "VLESS",
    val host: String = "node.example.com:443",
    val ms: Int = 0,
    /** local | sub | builtin */
    val source: String = "local",
    val subId: String = "",
    val builtin: Boolean = false,
    /** 内置策略节点的策略名：DIRECT / REJECT / REJECT-IMG ... */
    val policy: String = "",
    // ---- Loon 通用参数 ----
    val sni: String = "",
    val alpn: String = "",
    /** Hysteria2 端口跳跃（mport） */
    val mport: String = "",
    val hopInterval: String = "",
    val pinSHA256: String = "",
    val tlsProfile: String = "default",
    val serverDns: String = "",
    val udp: Boolean = true,
    val skipCert: Boolean = false,
    val fastOpen: Boolean = false,
    // ---- 协议凭据（URI 导入 / 节点编辑填写后写入 mihomo YAML） ----
    val uuid: String = "",
    val password: String = "",
    val cipher: String = "",
    val transport: String = "tcp",
    val wsPath: String = "",
    val wsHost: String = "",
    val flow: String = "",
    val realityPublicKey: String = "",
    val realityShortId: String = "",
    val obfsPassword: String = "",
    val bandwidthUp: String = "",
    val bandwidthDown: String = "",
    /** VMess / VLESS / Trojan 等是否启用 TLS（mihomo `tls: true`） */
    val tls: Boolean = false,
    // ---- PROTO-17：协议尾巴字段（全部带默认值，旧 JSON / 旧构造调用不受影响） ----
    /** Shadowsocks SIP002 plugin 名称（obfs-local / v2ray-plugin / shadow-tls 等）。 */
    val plugin: String = "",
    /** Shadowsocks plugin 的分号参数串（不含 plugin 名称本身）。 */
    val pluginOpts: String = "",
    /** SOCKS5 / HTTP(S) 代理用户名。 */
    val username: String = "",
    /** TUIC 拥塞控制（cubic / new_reno / bbr）。 */
    val tuicCongestion: String = "",
    /** TUIC UDP 中继模式（native / quic）。 */
    val tuicUdpRelayMode: String = "",
    val tuicReduceRtt: Boolean = false,
    val tuicDisableSni: Boolean = false,
    /** XHTTP 传输模式（auto / stream-one / stream-up / packet-up）；path/host 复用 wsPath/wsHost。 */
    val xhttpMode: String = "",
    // ---- SSR / WireGuard URI 导出补全字段 ----
    val ssrProtocol: String = "",
    val ssrProtocolParam: String = "",
    val ssrObfs: String = "",
    val ssrObfsParam: String = "",
    val wgPrivateKey: String = "",
    val wgPublicKey: String = "",
    val wgPreSharedKey: String = "",
    val wgIp: String = "",
    val wgIpv6: String = "",
    val wgMtu: Int = 0,
    val wgReserved: String = "",
)

@Immutable
@Serializable
data class ProxyGroup(
    val id: String,
    val name: String = "",
    /** select | url-test | fallback | load-balance | ssid */
    val type: String = "select",
    val filter: String = "",
    val items: List<String> = emptyList(),
    /** v0.3.8：YAML 里该组声明的 `use:` 订阅源名（界面按真实节点展开筛选策略组时用来识别 provider 占位名）。 */
    val useProviders: List<String> = emptyList(),
    val url: String = "http://cp.cloudflare.com/generate_204",
    val interval: Int = 600,
    val tolerance: Int = 50,
    val maxTimeout: Int = 3000,
    val algorithm: String = "PCC",
    val ssid: GroupSsidConfig = GroupSsidConfig(),
)

@Immutable
@Serializable
data class SubRule(
    val type: String = "DOMAIN-SUFFIX",
    val pattern: String = "",
)

@Immutable
@Serializable
data class RuleItem(
    val id: String,
    val matchType: String = "DOMAIN-SUFFIX",
    val pattern: String = "",
    val name: String = "",
    /** proxy | direct | reject */
    val action: String = "proxy",
    val target: String = "",
    val on: Boolean = true,
    val noResolve: Boolean = false,
    val subRules: List<SubRule> = emptyList(),
)

@Immutable
@Serializable
data class RuleSetItem(
    val id: String,
    val name: String = "",
    val url: String = "",
    val action: String = "proxy",
    val target: String = "",
    val count: Int = 0,
    val updated: String = "",
    val on: Boolean = true,
)

@Immutable
@Serializable
data class SubItem(
    val id: String,
    val name: String = "",
    val url: String = "",
    val interval: String = "24h",
    val usedGb: Double = 0.0,
    val totalGb: Double = 100.0,
    val expire: String = "",
    val active: Boolean = true,
    /** UI-175：订阅编辑自定义 User-Agent；留空走默认 UA 链（clash-verge → Loon）。 */
    val userAgent: String = "",
)

@Immutable
@Serializable
data class HostMapEntry(
    val id: String,
    /** ip | alias | dns | ipmode | ip2ip */
    val type: String = "ip",
    val key: String = "",
    val value: String = "",
    val useInProxy: Boolean = false,
)

@Immutable
@Serializable
data class RewriteRule(
    val id: String,
    val name: String = "",
    val action: String = "redirect",
    val pattern: String = "",
    val value: String = "",
    val on: Boolean = true,
)

@Immutable
@Serializable
data class ScriptItem(
    val id: String,
    val name: String = "",
    val type: String = "http-request",
    val pattern: String = "",
    val script: String = "",
    val on: Boolean = true,
)

@Immutable
@Serializable
data class PluginItem(
    val id: String,
    val name: String = "",
    val url: String = "",
    val args: String = "",
    val on: Boolean = true,
) {
    val argCount: Int
        get() = args.split('\n').count { it.isNotBlank() && it.contains('=') }
}

@Immutable
@Serializable
data class ChainItem(
    val id: String,
    val name: String = "",
    val relay: String = "",
    val exit: String = "",
    val on: Boolean = true,
)

@Immutable
@Serializable
data class FilterItem(
    val id: String,
    val name: String = "",
    /** NodeSelect | NameKeyword | NameRegex */
    val type: String = "NameRegex",
    val source: String = "",
    val key: String = "",
    val items: List<String> = emptyList(),
    val on: Boolean = true,
)

@Immutable
@Serializable
data class SsidRule(
    val id: String,
    val ssid: String = "",
    val mode: String = "direct",
    val on: Boolean = true,
)

@Immutable
@Serializable
data class SsidTrigger(
    val default: String = "rule",
    val cellular: String = "rule",
)

@Immutable
@Serializable
data class McpConfig(
    val enabled: Boolean = false,
    val readonly: Boolean = true,
    val listen: String = "127.0.0.1:9090",
    val note: String = "留空待接入",
    // ---- v0.3.0 Loon 3.5.5 风格「AI / MCP」----
    /** 授权 Key（Bearer Token）；为空时启用 MCP 会自动生成 */
    val authKey: String = "",
    /** 授权 Key 有效期（1h | 24h | 7d | forever）；本版本仅保存选择，待本地 MCP 服务接入后生效 */
    val keyExpiry: String = "forever",
    /** 允许局域网访问本机 MCP 端口 */
    val lanAccess: Boolean = false,
    /** 本机 MCP 监听端口（固定 2729，与 Loon 一致） */
    val port: Int = 2729,
    /** 功能权限：读取配置文件 */
    val featureReadConfig: Boolean = true,
    /** 功能权限：网络诊断 */
    val featureNetworkDiag: Boolean = true,
    /** 功能权限：配置管理 */
    val featureConfigManage: Boolean = true,
    /** 敏感权限：抓包管理（Phase 2） */
    val sensitiveCapture: Boolean = false,
    /** 敏感权限：脚本管理（Phase 2） */
    val sensitiveScript: Boolean = false,
    /** 敏感权限：MITM 管理（Phase 2） */
    val sensitiveMitm: Boolean = false,
    /** 最近一次生成 / 重置授权 Key 的时间戳（毫秒） */
    val keyRotatedAt: Long = 0L,
)

/**
 * Tailscale 组网（v0.3.0）：开启且校验通过时，[cc.tanin.qingyu.core.engine.MihomoEngine] 会向运行时 YAML
 * 注入一个 `type: tailscale` 出站（名称固定 [PROXY_NAME]）。字段与 mihomo tailscale 出站一一对应：
 * <https://wiki.metacubex.one/config/proxies/tailscale/>
 */
@Immutable
@Serializable
data class TailscaleConfig(
    val enabled: Boolean = false,
    /** Tailscale 设备名（mihomo `hostname`，留空由 tsnet 处理） */
    val hostname: String = "qingyu",
    /** 登录密钥 tskey-auth-… / tskey-client-…（留空则首次启动由内核日志输出交互式登录 URL） */
    val authKey: String = "",
    /** 自定义 control server / Headscale 地址（mihomo `control-url`） */
    val controlUrl: String = "https://controlplane.tailscale.com",
    /** 接受 Tailnet 中发布的 subnet routes（mihomo `accept-routes`） */
    val acceptRoutes: Boolean = false,
    /** 出口节点（mihomo `exit-node`：节点 IP 或 auto:any） */
    val exitNode: String = "",
    /** 使用 exit node 时允许访问本地 LAN（mihomo `exit-node-allow-lan-access`） */
    val exitNodeAllowLanAccess: Boolean = true,
    /** 用指定出站（节点 / 策略组名称）发出 Tailscale 控制面与 DERP/STUN 连接（mihomo `dialer-proxy`） */
    val dialerProxy: String = "",
    /** 是否启用 UDP（mihomo `udp`） */
    val udp: Boolean = true,
) {
    /**
     * 校验配置是否可以注入运行时 YAML：返回 null 表示通过，否则返回中文错误说明。
     * 规则：hostname 仅允许字母 / 数字 / 连字符 / 下划线；controlUrl 必须 http(s)；authKey 不能含空白。
     */
    fun validationError(): String? {
        if (!enabled) return null
        val h = hostname.trim()
        if (h.isNotEmpty() && !Regex("[A-Za-z0-9_-]{1,63}").matches(h)) {
            return "设备名（hostname）只能包含字母、数字、连字符（1–63 位）"
        }
        val c = controlUrl.trim()
        if (c.isNotEmpty() && !c.startsWith("http://") && !c.startsWith("https://")) {
            return "control-url 需以 http(s):// 开头"
        }
        if (authKey.isNotBlank() && Regex("\\s").containsMatchIn(authKey.trim())) {
            return "登录密钥（auth-key）不能包含空格或换行"
        }
        if (dialerProxy.trim() == PROXY_NAME) {
            return "dialer-proxy 不能指向 Tailscale 出站自身"
        }
        return null
    }

    /** 启用且通过校验 → 注入 `type: tailscale` 出站。 */
    val injectable: Boolean get() = enabled && validationError() == null

    companion object {
        /** 注入到 mihomo `proxies:` 的 Tailscale 出站名称（规则 / 策略组 / DNS ts:// 均引用此名） */
        const val PROXY_NAME = "qingyu-tailscale"
    }
}

@Immutable
@Serializable
data class DnsConfig(
    /** fake-ip | redir-host */
    val mode: String = "fake-ip",
    val dnsServer: List<String> = listOf("223.5.5.5", "119.29.29.29"),
    val dohServer: List<String> = listOf(
        "https://dns.alidns.com/dns-query",
        "https://cloudflare-dns.com/dns-query",
    ),
    val doqServer: List<String> = listOf("quic://dns.adguard-dns.com:853"),
    val doh3Server: List<String> = listOf("h3://dns.google/dns-query"),
    val realIp: String = "*.apple.com, *.icloud.com",
    val fallback: Boolean = true,
    val policy: String = "openai.com → https://cloudflare-dns.com/dns-query",
)

@Immutable
@Serializable
data class GeneralConfig(
    val bypassTun: String = DEFAULT_BYPASS_TUN,
    val skipProxy: String = "192.168.0.0/16,10.0.0.0/8,172.16.0.0/12,localhost,*.local",
    val includeTun: String = "",
    val proxyTestUrl: String = "http://cp.cloudflare.com/generate_204",
    val internetTestUrl: String = "http://wifi.vivo.com.cn/generate_204",
    val testTimeout: Int = 5,
    val switchNodeAfterFailure: Int = 3,
    val allowWifiAccess: Boolean = false,
    /** SEC-42：局域网共享鉴权开关；开启且账号密码齐备时运行时注入 mihomo `authentication:`。带默认值保旧存档兼容。 */
    val wifiAuthEnabled: Boolean = false,
    /** SEC-42：局域网共享鉴权账号（默认 qingyu；不得含冒号，冒号是 user:pass 分隔符）。 */
    val wifiAuthUser: String = "qingyu",
    /** SEC-42：局域网共享鉴权密码；默认空 = 未设置，此时不注入 authentication。仅存本机配置，绝不写日志。 */
    val wifiAuthPass: String = "",
    val wifiHttpPort: Int = 7222,
    val wifiSocks5Port: Int = 7221,
    val disableUdpPorts: String = "443,80",
    val disableStun: Boolean = false,
    /** auto | cellular | performance | balance */
    val interfaceMode: String = "auto",
    /** v4-only | dual | prefer-v4 | prefer-v6 | v6-only */
    val ipMode: String = "dual",
    /** off | auto | always */
    val ipv6Vif: String = "auto",
    /** DIRECT | REJECT */
    val udpFallbackMode: String = "DIRECT",
    val hijackDns: String = "*:53",
    /** DNS | Request */
    val domainRejectMode: String = "DNS",
    /** LOOPBACKIP | NOANSWER | NXDOMAIN */
    val dnsRejectMode: String = "NOANSWER",
    // ---- v0.2.3 Loon「高级配置」真机新增项（全部带安全默认值，旧 DataStore JSON 缺失时回落默认） ----
    /** 策略切换时关闭连接（Loon: disconnect-on-policy-change）：切换节点/策略组后立即 DELETE /connections 让新节点立刻生效 */
    val closeConnOnSwitch: Boolean = true,
    /** SNI 辅助规则匹配（Loon: sni-sniffing）：运行时向 YAML 注入 sniffer: { enable: true, parse-pure-ip: true, ... } */
    val sniSniffing: Boolean = true,
    /** GeoIP 数据库 URL（Loon: geoip-url，MMDB）；留空使用 mihomo 内置 MetaCubeX geox-url */
    val geoIpUrl: String = "",
    /** ASN 数据库 URL（Loon: ipasn-url）；留空使用 mihomo 内置 MetaCubeX geox-url */
    val asnUrl: String = "",
    /** 资源解析器 URL（Loon: resource-parser，Sub-Store 兼容脚本）；仅保存配置 */
    val resourceParserUrl: String = "",
    // ---- v0.3.0 Loon 3.5.5 新增项 ----
    /** 全局 TLS 指纹（Loon: TLS Fingerprint → mihomo `global-client-fingerprint`）：default | chrome | firefox | safari | ios | edge | random */
    val globalFingerprint: String = "default",
    /** 不作为默认路由（Loon: 不将 Loon Tunnel 设为系统默认路由，常用于 HomeKit 实时视频流）→ mihomo `tun.auto-route` */
    val tunAutoRoute: Boolean = true,
    /**
     * TAKEOVER-61/70：独占接管开关（默认关，旧 JSON 缺字段回落 false；已显式保存的
     * true/false 按原值保留）。避免启动时无提示强杀 Box for Root 等其它内核；用户显式
     * 开启时启动前才自动结束其它代理内核（严格排除本应用 cc.tanin.qingyu）并等待
     * 端口/TUN 释放；关闭时仅记录日志，控制器端口走 CTRL-56 动态空闲端口避让。
     */
    val exclusiveTakeover: Boolean = false,
    /**
     * FIX-180：统一延迟（mihomo `unified-delay`，默认开，旧 JSON 缺字段回落 true；
     * 已显式保存的 true/false 按原值保留）。开启后延迟测试扣除握手等固定开销，
     * 各节点延迟更可比；由 YamlExporter 输出顶级 `unified-delay: true/false` 真实生效。
     */
    val unifiedDelay: Boolean = true,
) {
    companion object {
        const val DEFAULT_BYPASS_TUN =
            "10.0.0.0/8,100.64.0.0/10,127.0.0.0/8,169.254.0.0/16,172.16.0.0/12," +
                "192.0.0.0/24,192.0.2.0/24,192.168.0.0/16,198.51.100.0/24," +
                "203.0.113.0/24,224.0.0.0/4,255.255.255.255/32"
    }
}

/** 全局应用状态：DataStore 中整体以 JSON 持久化。 */
@Immutable
@Serializable
data class AppState(
    val nodes: List<NodeItem> = Defaults.nodes,
    val groups: List<ProxyGroup> = Defaults.groups,
    val chains: List<ChainItem> = Defaults.chains,
    val filters: List<FilterItem> = Defaults.filters,
    val rules: List<RuleItem> = Defaults.rules,
    val ruleSets: List<RuleSetItem> = Defaults.ruleSets,
    val subs: List<SubItem> = Defaults.subs,
    val dns: DnsConfig = DnsConfig(),
    val hostmap: List<HostMapEntry> = Defaults.hostmap,
    val general: GeneralConfig = GeneralConfig(),
    val ssidTrigger: SsidTrigger = SsidTrigger(),
    val ssids: List<SsidRule> = Defaults.ssids,
    val mcp: McpConfig = McpConfig(),
    val rewrites: List<RewriteRule> = Defaults.rewrites,
    val scripts: List<ScriptItem> = Defaults.scripts,
    val plugins: List<PluginItem> = Defaults.plugins,
    val connected: Boolean = false,
    /** rule | global | direct */
    val mode: String = "rule",
    /** auto | light | dark */
    val theme: String = "auto",
    /** 启动时静默检查 GitHub Releases 更新（默认开，旧 JSON 缺失时回落为 true） */
    val autoCheckUpdate: Boolean = true,
    // ---- v0.3.6 更新下载通道（软件更新页「下载通道」）----
    /** 下载通道：自动（推荐）/ 本机代理 / 镜像加速 / 直连，默认 AUTO */
    val updateChannel: UpdateChannel = UpdateChannel.AUTO,
    /** 镜像节点："auto"（自动择优）| 5 个内置镜像 id | "custom"（自定义） */
    val selectedMirrorId: String = "auto",
    /** 可选的自定义镜像前缀 URL（如 https://my-mirror.example.com/），默认空 */
    val customMirrorUrl: String = "",
    /** line | bar */
    val chartType: String = "line",
    /** v0.3.3：全局触感震动反馈开关（默认开；关闭后电源键 / 策略切换 / 规则长按 / Tab 切换 / 下拉刷新 / 日志复制全部静默） */
    val hapticsEnabled: Boolean = true,
    val runMode: RunMode = RunMode.VPN,
    val rootOpts: RootOptions = RootOptions(),
    /** 每个策略组当前选中的成员 id（对应原型 qy_sel_<gid>） */
    val groupSelections: Map<String, String> = Defaults.selections,
    /** Tailscale 组网（v0.3.0，默认关闭；启用且校验通过后向运行时 YAML 注入 type: tailscale 出站） */
    val tailscale: TailscaleConfig = TailscaleConfig(),
    /** v0.3.0 底部导航 Tab 顺序（路由名：home / policy / rules / nodes / settings；settings 始终保留在最后，防止把自己锁在外面） */
    val tabOrder: List<String> = Defaults.TAB_ROUTES,
    /** 网络开关：bypass_lan / ipv6 */
    val options: Map<String, Boolean> = Defaults.options,
    /** 分应用代理：appId -> 是否绕过（直连） */
    val appBypass: Map<String, Boolean> = Defaults.appBypass,
    /** 内核是否已接入并在运行（0.2.0：以 mihomo GET /version 校验通过为准，不再恒为 false） */
    val engineReady: Boolean = false,
    // ---- v0.2.1 远程诊断与控制（全部由用户在「AI / MCP 远程连接」页自行填写，绝不硬编码） ----
    /** 是否开启远程诊断 / 白名单控制（默认关） */
    val remoteEnabled: Boolean = false,
    /** 自建中继地址，如 https://relay.example.com（用户自行填写，默认空） */
    val remoteRelayUrl: String = "",
    /** 设备令牌（Bearer，用户自行填写，默认空） */
    val remoteDeviceToken: String = "",
    /** 是否已安装 Root 开机常驻守护（/data/adb/service.d/99-qingyu-remote.sh） */
    val remoteDaemonInstalled: Boolean = false,
    // ---- v0.2.1 可切换桌面图标（activity-alias）：dark / light / glass / gold，默认 dark ----
    /** 当前桌面图标：dark（冰蓝暗夜）| light（纯白浅昼）| glass（液态玻璃）| gold（曜石香槟金） */
    val appIcon: String = "dark",
    // ---- v0.2.2 自定义 Clash / Mihomo YAML（原文存 filesDir/mihomo/custom_config.yaml，不进 DataStore JSON） ----
    /** 是否用导入的 Clash / Mihomo YAML 作为内核基础配置（默认 false：按界面状态实时生成） */
    val useCustomYaml: Boolean = false,
    /** 自定义 YAML 的显示名（如订阅域名 / 本地粘贴） */
    val customYamlName: String = "",
    // ---- v0.2.3 多配置档案（ProfileManager）：当前激活的配置档案 id（空 = 旧版单文件 / 内置） ----
    val customYamlProfileId: String = "",
) {
    /** v0.3.1：语义同 [useCustomYaml]（历史命名别名，便于配置同步逻辑里直观表达「是否启用自定义配置」）。 */
    val customYamlEnabled: Boolean get() = useCustomYaml
}
