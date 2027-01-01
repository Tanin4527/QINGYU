package cc.tanin.qingyu.core.model

/**
 * 轻羽 · 跨端统一适配器 IR（M0 契约冻结，A-01）
 *
 * 纯 Kotlin 不可变中间表示：零 android.* / Compose 依赖，不引用任何现有
 * 业务模型（Models.kt 等）。导入器把各格式（YAML / Loon / URI 列表等）
 * 解析成 [QingyuConfig]，各核心适配器再从它渲染目标配置；转换中无法
 * 无损表达的内容通过 LossReport 报告，而不是静默丢弃。
 *
 * 约定：
 * - 所有类型都是只读 data class / enum / sealed interface，修改一律
 *   `copy(...)` 生成新对象；集合字段用 List / Map 暴露，调用方不得
 *   原地修改传入的集合。
 * - 字段尽量带默认值，空配置 `QingyuConfig()` 即可构造；后续里程碑
 *   新增字段时同样带默认值，不破坏已有构造调用。
 * - 凭据类字段（uuid / password 等）只承载数据，禁止写入日志；
 *   需要展示来源条目时先经 LossReport 的脱敏处理。
 * - [extensions] 保留当前 IR 尚未建模的原始键值，供适配器透传或
 *   在 LossReport 中说明，避免导入阶段就丢信息。
 */

/** 配置元信息：来源与展示名，不参与路由。 */
data class ConfigMetadata(
    val name: String = "",
    val description: String = "",
    /** 来源格式标识，如 "mihomo-yaml" / "loon" / "uri-list"，未知为空。 */
    val sourceFormat: String = "",
    val sourceVersion: String = "",
    /** 导入时间（epoch millis），0 表示未知。 */
    val importedAtEpochMillis: Long = 0L,
    val extensions: Map<String, String> = emptyMap(),
)

enum class RoutingMode { RULE, GLOBAL, DIRECT }

enum class LogLevel { SILENT, ERROR, WARNING, INFO, DEBUG }

/** 通用设置：监听端口与全局开关。端口为 0 表示未启用 / 由核心默认。 */
data class GeneralSettings(
    val mixedPort: Int = 0,
    val socksPort: Int = 0,
    val httpPort: Int = 0,
    val redirPort: Int = 0,
    val tproxyPort: Int = 0,
    val allowLan: Boolean = false,
    val bindAddress: String = "",
    val mode: RoutingMode = RoutingMode.RULE,
    val logLevel: LogLevel = LogLevel.INFO,
    val ipv6: Boolean = false,
    val tcpConcurrent: Boolean = false,
    val unifiedDelay: Boolean = false,
    val externalController: String = "",
    /**
     * RULE-127：固定控制器（external-controller）端口。0 = 自动（首选 9090，
     * 被占用时切随机空闲端口）；1024..65535 = 固定端口（如 9090），启动时
     * 若被占用 / 与代理端口冲突 / 取值非法则回退随机端口，不阻塞内核启动。
     * 带默认值，旧 JSON 反序列化缺失该字段时回落 0（自动）。
     */
    val fixedControllerPort: Int = 0,
    val extensions: Map<String, String> = emptyMap(),
)

enum class ListenerType { MIXED, SOCKS, HTTP, REDIR, TPROXY, TUN }

/** 单个入站监听；与 [GeneralSettings] 的快捷端口二选一或并存由适配器决定。 */
data class ListenerSpec(
    val name: String,
    val type: ListenerType,
    val port: Int = 0,
    val listen: String = "",
    /** 入站流量固定走的策略 / 策略组名，空表示按规则路由。 */
    val proxy: String = "",
    val extensions: Map<String, String> = emptyMap(),
)

data class TunSpec(
    val enabled: Boolean = false,
    val stack: String = "",
    val autoRoute: Boolean = false,
    val autoDetectInterface: Boolean = false,
    val strictRoute: Boolean = false,
    val mtu: Int = 0,
    val dnsHijack: List<String> = emptyList(),
    val excludePackages: List<String> = emptyList(),
    val extensions: Map<String, String> = emptyMap(),
)

enum class DnsEnhancedMode { NORMAL, FAKE_IP, REDIR_HOST }

data class DnsSpec(
    val enabled: Boolean = false,
    val ipv6: Boolean = false,
    val listen: String = "",
    val enhancedMode: DnsEnhancedMode = DnsEnhancedMode.NORMAL,
    val fakeIpRange: String = "",
    val fakeIpFilter: List<String> = emptyList(),
    val defaultNameserver: List<String> = emptyList(),
    val nameserver: List<String> = emptyList(),
    val fallback: List<String> = emptyList(),
    val proxyServerNameserver: List<String> = emptyList(),
    /** 域名模式 -> 解析器列表。 */
    val nameserverPolicy: Map<String, List<String>> = emptyMap(),
    val respectRules: Boolean = false,
    val useHosts: Boolean = false,
    val hosts: Map<String, String> = emptyMap(),
    val extensions: Map<String, String> = emptyMap(),
)

/** 传输层参数（ws / grpc / h2 / http 等），[network] 为空表示直连 TCP。 */
data class TransportSpec(
    val network: String = "",
    val path: String = "",
    val host: String = "",
    val serviceName: String = "",
    val headers: Map<String, String> = emptyMap(),
    val extensions: Map<String, String> = emptyMap(),
)

data class TlsSpec(
    val enabled: Boolean = false,
    val serverName: String = "",
    val alpn: List<String> = emptyList(),
    val skipCertVerify: Boolean = false,
    val fingerprint: String = "",
    val realityPublicKey: String = "",
    val realityShortId: String = "",
    val extensions: Map<String, String> = emptyMap(),
)

/**
 * 节点（出站代理）密封层级。[type] 为跨端统一的小写协议标识
 * （如 "vless" / "shadowsocks"），与 CoreCapabilities 的协议查询对齐。
 * 未建模的协议用 [Unknown] 承载原始选项，渲染时由适配器决定透传
 * 还是记入 LossReport。
 */
sealed interface ProxySpec {
    val name: String
    val type: String
    val extensions: Map<String, String>

    data class Shadowsocks(
        override val name: String,
        val server: String,
        val port: Int,
        val cipher: String = "",
        val password: String = "",
        val udp: Boolean = true,
        val plugin: String = "",
        val pluginOpts: String = "",
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "shadowsocks"
    }

    data class Vmess(
        override val name: String,
        val server: String,
        val port: Int,
        val uuid: String = "",
        val alterId: Int = 0,
        val cipher: String = "auto",
        val udp: Boolean = true,
        val tls: TlsSpec = TlsSpec(),
        val transport: TransportSpec = TransportSpec(),
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "vmess"
    }

    data class Vless(
        override val name: String,
        val server: String,
        val port: Int,
        val uuid: String = "",
        val flow: String = "",
        val udp: Boolean = true,
        val tls: TlsSpec = TlsSpec(),
        val transport: TransportSpec = TransportSpec(),
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "vless"
    }

    data class Trojan(
        override val name: String,
        val server: String,
        val port: Int,
        val password: String = "",
        val udp: Boolean = true,
        val tls: TlsSpec = TlsSpec(enabled = true),
        val transport: TransportSpec = TransportSpec(),
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "trojan"
    }

    data class Hysteria2(
        override val name: String,
        val server: String,
        val port: Int,
        val password: String = "",
        val ports: String = "",
        val hopIntervalSeconds: Int = 0,
        val obfs: String = "",
        val obfsPassword: String = "",
        val bandwidthUp: String = "",
        val bandwidthDown: String = "",
        val tls: TlsSpec = TlsSpec(enabled = true),
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "hysteria2"
    }

    data class Tuic(
        override val name: String,
        val server: String,
        val port: Int,
        val uuid: String = "",
        val password: String = "",
        val congestionControl: String = "",
        val udpRelayMode: String = "",
        val tls: TlsSpec = TlsSpec(enabled = true),
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "tuic"
    }

    data class Socks5(
        override val name: String,
        val server: String,
        val port: Int,
        val username: String = "",
        val password: String = "",
        val udp: Boolean = true,
        val tls: TlsSpec = TlsSpec(),
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "socks5"
    }

    data class Http(
        override val name: String,
        val server: String,
        val port: Int,
        val username: String = "",
        val password: String = "",
        val tls: TlsSpec = TlsSpec(),
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "http"
    }

    data class WireGuard(
        override val name: String,
        val server: String,
        val port: Int,
        val privateKey: String = "",
        val publicKey: String = "",
        val preSharedKey: String = "",
        val ip: String = "",
        val ipv6: String = "",
        val mtu: Int = 0,
        val udp: Boolean = true,
        val reserved: List<Int> = emptyList(),
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "wireguard"
    }

    data class AnyTls(
        override val name: String,
        val server: String,
        val port: Int,
        val password: String = "",
        val udp: Boolean = true,
        val tfo: Boolean = false,
        val tls: TlsSpec = TlsSpec(enabled = true),
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "anytls"
    }

    data class ShadowsocksR(
        override val name: String,
        val server: String,
        val port: Int,
        val cipher: String = "",
        val password: String = "",
        val protocol: String = "",
        val protocolParam: String = "",
        val obfs: String = "",
        val obfsParam: String = "",
        val udp: Boolean = true,
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "ssr"
    }

    data class Hysteria(
        override val name: String,
        val server: String,
        val port: Int,
        val authStr: String = "",
        val bandwidthUp: String = "",
        val bandwidthDown: String = "",
        val obfs: String = "",
        val protocol: String = "",
        val udp: Boolean = true,
        val tfo: Boolean = false,
        val tls: TlsSpec = TlsSpec(enabled = true),
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "hysteria"
    }

    data class Snell(
        override val name: String,
        val server: String,
        val port: Int,
        val psk: String = "",
        val version: Int = 4,
        val obfs: String = "",
        val obfsHost: String = "",
        val udp: Boolean = true,
        val tfo: Boolean = false,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "snell"
    }

    /** 内置策略节点，如 DIRECT / REJECT。 */
    data class BuiltIn(
        override val name: String,
        val policy: String,
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec {
        override val type: String get() = "builtin"
    }

    /** 尚未建模的协议：保留原始键值，避免导入即丢失。 */
    data class Unknown(
        override val name: String,
        override val type: String,
        val options: Map<String, String> = emptyMap(),
        override val extensions: Map<String, String> = emptyMap(),
    ) : ProxySpec
}

enum class ProxyGroupType { SELECT, URL_TEST, FALLBACK, LOAD_BALANCE, RELAY }

data class ProxyGroupSpec(
    val name: String,
    val type: ProxyGroupType = ProxyGroupType.SELECT,
    /** 成员节点 / 策略组名，顺序即展示与选择顺序。 */
    val proxies: List<String> = emptyList(),
    /** 引用的 proxy-provider 名。 */
    val use: List<String> = emptyList(),
    val url: String = "",
    val intervalSeconds: Int = 0,
    val tolerance: Int = 0,
    val lazy: Boolean = false,
    val filter: String = "",
    val excludeFilter: String = "",
    val hidden: Boolean = false,
    val icon: String = "",
    val includeAll: Boolean = false,
    val strategy: String = "",
    val extensions: Map<String, String> = emptyMap(),
)

/** proxy-provider（节点集来源）。[url] 可能含订阅令牌，禁止写入日志。 */
data class ProxyProviderSpec(
    val name: String,
    /** "http" / "file" / "inline" 等，未知值原样保留。 */
    val type: String = "http",
    val url: String = "",
    val path: String = "",
    val intervalSeconds: Int = 0,
    val healthCheckUrl: String = "",
    val healthCheckIntervalSeconds: Int = 0,
    val filter: String = "",
    val excludeFilter: String = "",
    val extensions: Map<String, String> = emptyMap(),
)

/**
 * 单条规则。[type] 用字符串而非 enum 承载（"DOMAIN-SUFFIX" /
 * "IP-CIDR" / "RULE-SET" / "MATCH" 等），新规则类型不必改契约；
 * 核心是否支持由 CoreCapabilities.supportsRuleType 查询。
 */
data class RuleSpec(
    val type: String,
    val payload: String = "",
    /** 命中的策略 / 策略组名。 */
    val policy: String = "",
    val options: List<String> = emptyList(),
    val extensions: Map<String, String> = emptyMap(),
)

enum class RuleSetType { HTTP, FILE, INLINE }

enum class RuleSetBehavior { DOMAIN, IP_CIDR, CLASSICAL }

data class RuleSetSpec(
    val name: String,
    val type: RuleSetType = RuleSetType.HTTP,
    val behavior: RuleSetBehavior = RuleSetBehavior.CLASSICAL,
    val url: String = "",
    val path: String = "",
    val intervalSeconds: Int = 0,
    /** "yaml" / "text" / "mrs" 等，未知值原样保留。 */
    val format: String = "",
    /** 拉取该规则集时走的策略，空表示直连 / 默认。 */
    val proxy: String = "",
    /** INLINE 类型的内联条目。 */
    val payload: List<String> = emptyList(),
    val extensions: Map<String, String> = emptyMap(),
)

/** 跨端统一配置 IR 根节点。 */
data class QingyuConfig(
    val metadata: ConfigMetadata = ConfigMetadata(),
    val general: GeneralSettings = GeneralSettings(),
    val listeners: List<ListenerSpec> = emptyList(),
    val tun: TunSpec = TunSpec(),
    val dns: DnsSpec = DnsSpec(),
    val proxies: List<ProxySpec> = emptyList(),
    val proxyGroups: List<ProxyGroupSpec> = emptyList(),
    val proxyProviders: List<ProxyProviderSpec> = emptyList(),
    val rules: List<RuleSpec> = emptyList(),
    val ruleSets: List<RuleSetSpec> = emptyList(),
    val extensions: Map<String, String> = emptyMap(),
)
