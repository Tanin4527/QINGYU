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
)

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
    /** line | bar */
    val chartType: String = "line",
    val runMode: RunMode = RunMode.VPN,
    val rootOpts: RootOptions = RootOptions(),
    /** 每个策略组当前选中的成员 id（对应原型 qy_sel_<gid>） */
    val groupSelections: Map<String, String> = Defaults.selections,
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
)
