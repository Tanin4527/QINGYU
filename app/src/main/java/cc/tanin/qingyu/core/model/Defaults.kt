package cc.tanin.qingyu.core.model

/**
 * 与 v0.8.1 原型完全一致的默认示例配置（首次启动 / 重置示例配置时使用）。
 * 这些是示例占位数据（example.com），不包含任何真实节点凭据。
 */
object Defaults {

    const val APP_VERSION = "0.4.0-beta4"

    /** Loon 内置策略（12 项，含 NO-DROP 变体）；mihomo 只认 DIRECT / REJECT / REJECT-DROP，导出时折叠。 */
    val rejectPolicies = listOf(
        "REJECT", "REJECT-NO-DROP", "REJECT-IMG", "REJECT-IMG-NO-DROP", "REJECT-VIDEO", "REJECT-VIDEO-NO-DROP",
        "REJECT-DICT", "REJECT-DICT-NO-DROP", "REJECT-ARRAY", "REJECT-ARRAY-NO-DROP", "REJECT-DROP",
    )

    val rejectDesc = mapOf(
        "REJECT" to "HTTP 404，响应体为空",
        "REJECT-NO-DROP" to "HTTP 404，响应体为空，不会升级到 REJECT-DROP",
        "REJECT-IMG" to "HTTP 200，响应体为 1 像素 GIF",
        "REJECT-IMG-NO-DROP" to "HTTP 200，1 像素 GIF，不会升级到 REJECT-DROP",
        "REJECT-VIDEO" to "HTTP 200，响应体为空白视频",
        "REJECT-VIDEO-NO-DROP" to "HTTP 200，空白视频，不会升级到 REJECT-DROP",
        "REJECT-DICT" to "HTTP 200，响应体为空 JSON 字符串",
        "REJECT-DICT-NO-DROP" to "HTTP 200，空 JSON，不会升级到 REJECT-DROP",
        "REJECT-ARRAY" to "HTTP 200，响应体为空数组字符串",
        "REJECT-ARRAY-NO-DROP" to "HTTP 200，空数组，不会升级到 REJECT-DROP",
        "REJECT-DROP" to "丢弃请求，不做处理",
    )

    /** 「可用策略」选择器 → 内置 (12) 分组：策略名 + 说明（顺序与 Loon 3.5.5 真机一致）。 */
    val builtinPolicies: List<Pair<String, String>> = listOf(
        "DIRECT" to "直接连接",
        "REJECT" to "HTTP 404，响应体为空",
        "REJECT-DROP" to "丢弃请求，不做处理",
        "REJECT-NO-DROP" to "HTTP 404，响应体为空，不会升级到 REJECT-DROP",
        "REJECT-IMG" to "HTTP 200，响应体为 1 像素 GIF",
        "REJECT-IMG-NO-DROP" to "HTTP 200，1 像素 GIF，不会升级到 REJECT-DROP",
        "REJECT-VIDEO" to "HTTP 200，响应体为空白视频",
        "REJECT-VIDEO-NO-DROP" to "HTTP 200，空白视频，不会升级到 REJECT-DROP",
        "REJECT-DICT" to "HTTP 200，响应体为空 JSON 字符串",
        "REJECT-DICT-NO-DROP" to "HTTP 200，空 JSON，不会升级到 REJECT-DROP",
        "REJECT-ARRAY" to "HTTP 200，响应体为空数组字符串",
        "REJECT-ARRAY-NO-DROP" to "HTTP 200，空数组，不会升级到 REJECT-DROP",
    )

    /** 全局 TLS 指纹（Loon TLS Fingerprint）选项：值 → 显示名。`default` 不写 global-client-fingerprint（mihomo 默认 chrome）。 */
    val tlsFingerprints: List<Pair<String, String>> = listOf(
        "default" to "默认",
        "chrome" to "Chrome",
        "firefox" to "Firefox",
        "safari" to "Safari",
        "ios" to "iOS Safari",
        "edge" to "Edge",
        "random" to "Random",
    )

    val protocols = listOf(
        "Shadowsocks", "ShadowsocksR", "HTTP", "HTTPS", "SOCKS5", "VMess", "VLESS",
        "Trojan", "Hysteria2", "AnyTLS", "Snell", "Mieru", "WireGuard", "Tailscale", "Custom",
    )

    val tlsProfiles = listOf("default", "global", "safari-ios18", "safari-ios-26", "chrome", "chrome147")

    val ruleTypes = listOf(
        "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD", "IP-CIDR", "IP-CIDR6",
        "GEOIP", "IP-ASN", "SRC-PORT", "DEST-PORT", "PROTOCOL", "AND", "OR", "NOT",
        "PROCESS-NAME", "USER-AGENT", "URL-REGEX", "FINAL",
    )

    val logicTypes = listOf("AND", "OR", "NOT")

    val modeLabels = mapOf("rule" to "自动分流", "global" to "全局代理", "direct" to "全局直连")

    /** 底部导航 5 个 Tab 的路由与显示名（v0.3.0 可自定义顺序；settings 固定最后）。 */
    val TAB_ROUTES = listOf("home", "policy", "rules", "nodes", "settings")
    val TAB_LABELS = mapOf("home" to "仪表盘", "policy" to "策略", "rules" to "规则", "nodes" to "节点", "settings" to "设置")

    val groupTypeLabels = mapOf(
        "select" to "select · 手动选择",
        "url-test" to "url-test · 自动测速最低延迟",
        "fallback" to "fallback · 故障转移（第一个可用）",
        "load-balance" to "load-balance · 负载均衡",
        "relay" to "relay · 链式代理",
        "ssid" to "ssid · 按 Wi-Fi / 蜂窝切换",
    )

    val hostmapTypes = mapOf(
        "ip" to "域名 → IP",
        "alias" to "域名 → 域名",
        "dns" to "域名 / SSID → 指定 DNS",
        "ipmode" to "域名 → IP 模式",
        "ip2ip" to "IP → IP 映射",
    )

    val interfaceModes = listOf(
        "auto" to "auto · 系统自动选择",
        "cellular" to "cellular · 优先蜂窝",
        "performance" to "performance · 最佳接口",
        "balance" to "balance · 均衡使用",
    )

    val ipModes = listOf("v4-only", "dual", "prefer-v4", "prefer-v6", "v6-only")
    val ipv6Vifs = listOf("off", "auto", "always")

    val ipModeLabels = mapOf(
        "v4-only" to "仅 IPv4",
        "dual" to "双栈",
        "prefer-v4" to "优先 IPv4",
        "prefer-v6" to "优先 IPv6",
        "v6-only" to "仅 IPv6",
    )

    val ifaceLabels = mapOf(
        "auto" to "自动选择",
        "cellular" to "优先蜂窝",
        "performance" to "最佳接口",
        "balance" to "均衡使用",
    )

    val rewriteActions = mapOf(
        "redirect" to "redirect · 重定向 URL",
        "header" to "header · 增删改请求 / 响应头",
        "reject" to "reject · 拒绝（404 空响应）",
        "reject-dict" to "reject-dict · 返回空 JSON {}",
        "reject-array" to "reject-array · 返回空 JSON []",
        "mock-json" to "mock-json · 返回自定义 JSON",
    )

    val scriptTypes = mapOf(
        "http-request" to "http-request · 请求脚本",
        "http-response" to "http-response · 响应脚本",
        "cron" to "cron · 定时脚本",
        "network-changed" to "network-changed · 网络变化",
        "generic" to "generic · 通用脚本",
    )

    val rootOptMeta = listOf(
        Triple("mitm", "MITM HTTPS 解密", "本地 MITM 代理层，解密 HTTPS 供 Rewrite 与改包脚本使用"),
        Triple("sysCa", "系统级 CA 自动挂载", "挂载到 /system/etc/security/cacerts 或 APEX Conscrypt"),
        Triple("tproxy", "TPROXY 透明代理", "连接时下发 iptables QINGYU_TPROXY 链接管 IPv4 流量（tproxy-port 7893），与 /dev/tun 互斥；下发失败自动回滚开关"),
        Triple("pinBypass", "银行 / 支付 App 默认绕过（SSL Pinning）", "对银行与支付类 App 默认直接绕过 MITM"),
    )

    val sampleApps = listOf(
        Triple("wechat", "微信 (com.tencent.mm)", true),
        Triple("amap", "高德地图 (com.autonavi.minimap)", true),
        Triple("chrome", "Chrome 浏览器 (com.android.chrome)", false),
        Triple("telegram", "Telegram (org.telegram.messenger)", false),
        Triple("youtube", "YouTube (com.google.android.youtube)", false),
    )

    val sampleUris = listOf(
        "SS" to "ss://YWVzLTI1Ni1nY206cWluZ3l1LWRlbW8=@tw.example.com:8388#台湾-SS-示例",
        "VMess" to "vmess://eyJ2IjoiMiIsInBzIjoi6aaZ5rivLVZNZXNzLeekuuS+iyIsImFkZCI6ImhrLmV4YW1wbGUuY29tIiwicG9ydCI6IjQ0MyIsImlkIjoiMTExMTExMTEtMjIyMi0zMzMzLTQ0NDQtNTU1NTU1NTU1NTU1IiwiYWlkIjoiMCIsInNjeSI6ImF1dG8iLCJuZXQiOiJ3cyIsInR5cGUiOiJub25lIiwiaG9zdCI6ImhrLmV4YW1wbGUuY29tIiwicGF0aCI6Ii93cyIsInRscyI6InRscyIsInNuaSI6ImhrLmV4YW1wbGUuY29tIn0=",
        "VLESS" to "vless://11111111-2222-3333-4444-555555555555@sg.example.com:443?encryption=none&security=tls&sni=sg.example.com&alpn=h2&type=ws&path=%2Fws#新加坡-VLESS-示例",
        "Trojan" to "trojan://qingyu-demo@jp.example.com:443?sni=jp.example.com&alpn=h2#日本-Trojan-示例",
        "Hy2" to "hy2://qingyu-demo-pass@hk.example.com:443?sni=hk.example.com&alpn=h3&mport=20000-20050&hopInterval=30&pinSHA256=3a7bd3e2360a3d29eea436fcfb7e44c735d117c42d1c1835420b6b9942dd4f1b#香港-Hy2-示例",
    )

    val deepLinks = listOf(
        Triple("开启代理", "启动 VPN 连接（等同于点一下仪表盘连接按钮）", "qingyu://on"),
        Triple("关闭代理", "断开 VPN 连接", "qingyu://off"),
        Triple("切换分流模式", "v = rule（自动分流）/ global（全局代理）/ direct（全局直连）", "qingyu://mode?v=rule"),
        Triple("导入订阅 / 配置", "从链接导入订阅或 mihomo / Loon 配置", "qingyu://import?url=https://example.com/sub.yaml"),
        Triple("切换节点", "id = 节点或策略组 id，如 hk1", "qingyu://node?id=hk1"),
        Triple("更新全部订阅", "立即刷新订阅与远程规则集", "qingyu://update"),
    )

    val nodes: List<NodeItem> = listOf(
        NodeItem(id = "sg1", code = "SG", name = "新加坡-IEPL-01", proto = "Hysteria2", host = "sg1.example.com:443", ms = 42, source = "local"),
        NodeItem(id = "sg2", code = "SG", name = "新加坡-BGP-02", proto = "VLESS", host = "sg2.example.com:443", ms = 68, source = "local"),
        NodeItem(id = "jp1", code = "JP", name = "日本-东京-01", proto = "AnyTLS", host = "jp1.example.com:443", ms = 58, source = "local"),
        NodeItem(id = "jp2", code = "JP", name = "日本-大阪-02", proto = "Trojan", host = "jp2.example.com:443", ms = 84, source = "local"),
        NodeItem(id = "us1", code = "US", name = "美国-洛杉矶-01", proto = "VLESS", host = "us1.example.com:443", ms = 162, source = "local"),
        NodeItem(id = "us2", code = "US", name = "美国-硅谷-02", proto = "Hysteria2", host = "us2.example.com:443", ms = 148, source = "local"),
        NodeItem(id = "tw1", code = "TW", name = "台湾-家宽-01", proto = "Trojan", host = "tw1.example.com:443", ms = 74, source = "local"),
        NodeItem(id = "hk1", code = "HK", name = "香港-IEPL-01", proto = "AnyTLS", host = "hk1.example.com:443", ms = 29, source = "local"),
        NodeItem(id = "sub_hk", code = "HK", name = "香港-HKT-03", proto = "VLESS", host = "hk3.sub.example.com:443", ms = 36, source = "sub", subId = "sub_main"),
        NodeItem(id = "sub_jp", code = "JP", name = "日本-东京-03", proto = "Trojan", host = "jp3.sub.example.com:443", ms = 61, source = "sub", subId = "sub_main"),
        NodeItem(id = "sub_sg", code = "SG", name = "新加坡-03", proto = "Hysteria2", host = "sg3.sub.example.com:443", ms = 49, source = "sub", subId = "sub_main"),
        NodeItem(id = "sub_us", code = "US", name = "美国-西雅图-01", proto = "VMess", host = "us3.sub.example.com:443", ms = 171, source = "sub", subId = "sub_main"),
        NodeItem(id = "direct", code = "DIR", name = "DIRECT 直连", proto = "内置", host = "direct", ms = 8, source = "builtin", builtin = true, policy = "DIRECT"),
        NodeItem(id = "reject", code = "404", name = "REJECT 拦截", proto = "内置", host = "reject", ms = 0, source = "builtin", builtin = true, policy = "REJECT"),
        NodeItem(id = "reject_img", code = "GIF", name = "REJECT-IMG", proto = "内置", host = "reject", ms = 0, source = "builtin", builtin = true, policy = "REJECT-IMG"),
        NodeItem(id = "reject_dict", code = "DICT", name = "REJECT-DICT", proto = "内置", host = "reject", ms = 0, source = "builtin", builtin = true, policy = "REJECT-DICT"),
        NodeItem(id = "reject_array", code = "ARR", name = "REJECT-ARRAY", proto = "内置", host = "reject", ms = 0, source = "builtin", builtin = true, policy = "REJECT-ARRAY"),
        NodeItem(id = "reject_drop", code = "DROP", name = "REJECT-DROP", proto = "内置", host = "reject", ms = 0, source = "builtin", builtin = true, policy = "REJECT-DROP"),
    )

    private fun group(
        id: String,
        name: String,
        type: String,
        items: List<String>,
        filter: String = "",
    ) = ProxyGroup(id = id, name = name, type = type, filter = filter, items = items)

    val groups: List<ProxyGroup> = listOf(
        group("proxy", "节点选择", "select", listOf("auto", "sg1", "jp1", "hk1", "tw1", "us1", "us2")),
        group("auto", "自动优选", "url-test", listOf("hk1", "sg1", "jp1", "sg2", "jp2"), filter = "HK|SG|JP"),
        group("fb", "故障转移", "fallback", listOf("hk1", "sg1", "jp1", "us2")),
        group("lb", "负载均衡", "load-balance", listOf("hk1", "sg1", "jp1")),
        group("media", "流媒体", "select", listOf("sg1", "tw1", "jp1", "us1", "hk1", "direct")),
        group("ai", "AI 服务", "select", listOf("us2", "us1", "jp1", "sg1"), filter = "US|JP|SG"),
        group("ad", "广告拦截", "select", listOf("reject", "reject_img", "reject_dict", "direct")),
    )

    val chains: List<ChainItem> = listOf(
        ChainItem(id = "ch_1", name = "香港中转 → 美国硅谷", relay = "hk1", exit = "us2", on = true),
    )

    val filters: List<FilterItem> = listOf(
        FilterItem(id = "flt_hk", name = "香港节点", type = "NameRegex", source = "sub_main", key = "(?i)(HK|Hong Kong|香港)", on = true),
        FilterItem(id = "flt_jp", name = "日本节点", type = "NameKeyword", source = "sub_main", key = "日本", on = true),
        FilterItem(id = "flt_pick", name = "手动精选", type = "NodeSelect", source = "sub_main", key = "", items = listOf("sub_hk", "sub_sg"), on = true),
    )

    val rules: List<RuleItem> = listOf(
        RuleItem(id = "ai_set", matchType = "DOMAIN-SUFFIX", pattern = "openai.com, claude.ai, gemini.google.com", name = "AI 服务域名", action = "proxy", target = "ai"),
        RuleItem(id = "media_set", matchType = "DOMAIN-SUFFIX", pattern = "youtube.com, netflix.com, spotify.com", name = "海外流媒体", action = "proxy", target = "media"),
        RuleItem(id = "apple_set", matchType = "DOMAIN-SUFFIX", pattern = "apple.com, icloud.com, mzstatic.com", name = "Apple 服务", action = "direct", target = "direct"),
        RuleItem(id = "cn_set", matchType = "DOMAIN-SUFFIX", pattern = "qq.com, taobao.com, bilibili.com, aliyun.com", name = "国内常见域名", action = "direct", target = "direct"),
        RuleItem(id = "ad_set", matchType = "DOMAIN-KEYWORD", pattern = "doubleclick, tracking, adservice", name = "广告与追踪", action = "reject", target = "REJECT"),
        RuleItem(id = "quic_set", matchType = "PROTOCOL", pattern = "QUIC", name = "QUIC 静默丢弃", action = "reject", target = "REJECT-DROP"),
        RuleItem(id = "wild_set", matchType = "DOMAIN-WILDCARD", pattern = "*.google.com, *.googleapis.com", name = "Google 通配域名", action = "proxy", target = "proxy"),
        RuleItem(
            id = "and_set", matchType = "AND", pattern = "", name = "国内 HTTPS 直连（AND 逻辑）",
            action = "direct", target = "direct",
            subRules = listOf(SubRule("DOMAIN-SUFFIX", "cn"), SubRule("DST-PORT", "443")),
        ),
        RuleItem(id = "wx_set", matchType = "PROCESS-NAME", pattern = "com.tencent.mm", name = "微信（按应用包名直连）", action = "direct", target = "direct"),
    )

    val ruleSets: List<RuleSetItem> = listOf(
        RuleSetItem(id = "rs_ai", name = "AI_Services.mrs", url = "https://example.com/rules/ai.list", action = "proxy", target = "ai", count = 148, updated = "10 分钟前", on = true),
        RuleSetItem(id = "rs_cn", name = "CN_Direct.list", url = "https://example.com/rules/cn.list", action = "direct", target = "direct", count = 9840, updated = "2 小时前", on = true),
        RuleSetItem(id = "rs_ad", name = "Ad_Reject.list", url = "https://example.com/rules/ads.list", action = "reject", target = "REJECT-DICT", count = 4116, updated = "昨天", on = true),
    )

    val subs: List<SubItem> = listOf(
        SubItem(
            id = "sub_main", name = "主力机场 · 示例订阅", url = "https://example.com/sub/clash.yaml",
            interval = "24h", usedGb = 68.4, totalGb = 200.0, expire = "2027-03-15", active = true,
        ),
    )

    val hostmap: List<HostMapEntry> = listOf(
        HostMapEntry(id = "hm_1", type = "ip", key = "hk-node.example.com", value = "192.0.2.10"),
        HostMapEntry(id = "hm_2", type = "alias", key = "sg-node.example.com", value = "edge-node.example.com"),
        HostMapEntry(id = "hm_3", type = "dns", key = "*.jp-node.example.com", value = "https://dns.alidns.com/dns-query"),
        HostMapEntry(id = "hm_4", type = "dns", key = "ssid:Office WiFi", value = "system"),
        HostMapEntry(id = "hm_5", type = "ipmode", key = "dual-node.example.com", value = "prefer-v4"),
    )

    val ssids: List<SsidRule> = listOf(
        SsidRule(id = "ss_home", ssid = "Home_5G", mode = "direct", on = true),
        SsidRule(id = "ss_office", ssid = "Office_WiFi", mode = "rule", on = true),
    )

    val rewrites: List<RewriteRule> = listOf(
        RewriteRule(id = "rw_1", name = "Google 搜索重定向（示例）", action = "redirect", pattern = "^https?://(www\\.)?google\\.com/search", value = "https://www.bing.com/search", on = true),
        RewriteRule(id = "rw_2", name = "去除广告请求头（示例）", action = "header", pattern = "^https?://api\\.example\\.com/ads/", value = "delete:X-Ad-Token", on = true),
    )

    val scripts: List<ScriptItem> = listOf(
        ScriptItem(id = "sc_1", name = "示例：接口请求加标识头", type = "http-request", pattern = "^https?://api\\.example\\.com/", script = "add-tag.js", on = true),
        ScriptItem(id = "sc_2", name = "示例：每天 7:30 更新规则集", type = "cron", pattern = "30 7 * * *", script = "update-rules.js", on = false),
    )

    val plugins: List<PluginItem> = listOf(
        PluginItem(id = "pl_1", name = "去广告基础插件", url = "https://plugins.example.com/adblock-basic.lpx", args = "adblock=true\nallowlist=example.com", on = true),
        PluginItem(id = "pl_2", name = "流量查询面板", url = "https://plugins.example.com/traffic-panel.lpx", args = "refresh=30", on = false),
    )

    val selections: Map<String, String> = mapOf(
        "proxy" to "auto", "auto" to "hk1", "fb" to "hk1", "lb" to "hk1",
        "media" to "tw1", "ai" to "us2", "ad" to "reject",
    )

    val options: Map<String, Boolean> = mapOf("bypass_lan" to true, "ipv6" to false, "lan" to false)

    val appBypass: Map<String, Boolean> = mapOf(
        "wechat" to true, "amap" to true, "chrome" to false, "telegram" to false, "youtube" to false,
    )
}
