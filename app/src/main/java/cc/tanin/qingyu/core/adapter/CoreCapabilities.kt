package cc.tanin.qingyu.core.adapter

import cc.tanin.qingyu.core.model.DnsEnhancedMode
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.RuleSetBehavior

/**
 * 轻羽 · 核心能力声明（M0 契约冻结，A-01）
 *
 * 每个核心适配器用一份 [CoreCapabilities] 声明自己能表达什么；
 * 渲染前先查询，不支持的条目记入 LossReport，而不是渲染出
 * 核心会拒绝或静默忽略的配置。查询一律大小写不敏感并做常见
 * 别名归一（ss -> shadowsocks、hy2 -> hysteria2 等）。
 */

/** 与具体协议 / 规则类型无关的横切能力。 */
enum class CoreFeature {
    TUN,
    FAKE_IP,
    RULE_SET_HTTP,
    RULE_SET_INLINE,
    PROXY_PROVIDER_HTTP,
    URL_TEST,
    LOAD_BALANCE,
    REALITY,
    UDP,
    IPV6,
    EXTERNAL_CONTROLLER,
    SCRIPT,
    MITM,
}

data class CoreCapabilities(
    /** 稳定标识，如 "mihomo" / "sing-box" / "loon"。 */
    val coreId: String,
    val displayName: String = "",
    val version: String = "",
    /** 支持的协议标识，与 ProxySpec.type 对齐（小写）。 */
    val supportedProtocols: Set<String> = emptySet(),
    val supportedGroupTypes: Set<ProxyGroupType> = emptySet(),
    /** 支持的规则类型，如 "DOMAIN-SUFFIX" / "IP-CIDR" / "MATCH"。 */
    val supportedRuleTypes: Set<String> = emptySet(),
    val supportedRuleSetBehaviors: Set<RuleSetBehavior> = emptySet(),
    val supportedDnsModes: Set<DnsEnhancedMode> = emptySet(),
    /** 支持的传输层，如 "ws" / "grpc" / "h2"；空字符串表示直连 TCP。 */
    val supportedTransports: Set<String> = emptySet(),
    val features: Set<CoreFeature> = emptySet(),
) {
    fun supportsProtocol(protocol: String): Boolean {
        val wanted = normalizeProtocol(protocol)
        return supportedProtocols.any { normalizeProtocol(it) == wanted }
    }

    fun supportsGroupType(type: ProxyGroupType): Boolean = type in supportedGroupTypes

    fun supportsRuleType(ruleType: String): Boolean {
        val wanted = normalizeRuleType(ruleType)
        return supportedRuleTypes.any { normalizeRuleType(it) == wanted }
    }

    fun supportsRuleSetBehavior(behavior: RuleSetBehavior): Boolean =
        behavior in supportedRuleSetBehaviors

    fun supportsDnsMode(mode: DnsEnhancedMode): Boolean = mode in supportedDnsModes

    fun supportsTransport(transport: String): Boolean {
        val wanted = transport.trim().lowercase()
        return supportedTransports.any { it.trim().lowercase() == wanted }
    }

    fun supportsFeature(feature: CoreFeature): Boolean = feature in features

    companion object {
        /** 协议别名归一：查询与声明两侧都走这里，避免各写一份映射。 */
        fun normalizeProtocol(protocol: String): String =
            when (val p = protocol.trim().lowercase()) {
                "ss" -> "shadowsocks"
                "hy2" -> "hysteria2"
                "socks" -> "socks5"
                "wg" -> "wireguard"
                "shadowsocksr" -> "ssr"
                "tuic-v5" -> "tuic"
                "opensnell" -> "snell"
                else -> p
            }

        fun normalizeRuleType(ruleType: String): String =
            ruleType.trim().uppercase().replace('_', '-')
    }
}
