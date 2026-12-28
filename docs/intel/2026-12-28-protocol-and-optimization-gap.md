# 2026-12-28 协议全量缺口 + 剩余优化清单：对照 MetaCubeX/mihomo v1.19.36 逐项对账

- 员工：muse-11（RES-40，座位 40）
- 范围：本仓库 `origin/main`（`9882860`）的协议三层（UI 协议列表 / URI 与订阅解析 / mihomo YAML 导出）+ Loon 转换层，对照上游 MetaCubeX/mihomo 最新正式版 v1.19.36
- 约束：只产出本报告，不改任何 Kotlin 代码。未做真机验证，未跑 mihomo `-t` 实测半残 YAML 的报错形态；文中凡属推断均已标注。
- 严重度：致命 / 严重 / 体验 / 细节

## 结论先行

1. **【严重】外部审查说的三层断层属实，且实际是四层、五种入口各说各话。** UI 列 15 种协议（`app/src/main/java/cc/tanin/qingyu/core/model/Defaults.kt:58-61`），URI 解析只认其中一部分（`app/src/main/java/cc/tanin/qingyu/core/loon/UriParser.kt:86-95`），YAML 导出对 ssr/snell/mieru/wireguard/tailscale/custom 只写 `type/server/port` 三行半残节点（`app/src/main/java/cc/tanin/qingyu/core/loon/YamlExporter.kt:128-188`、`YamlExporter.kt:621-638`），而 Loon `.conf` 转换层反而是全仓最全的一层（`app/src/main/java/cc/tanin/qingyu/core/loon/LoonConfConverter.kt:1341-1698`）。同一个节点能不能用，取决于它从哪种订阅格式进来。
2. **【严重】SSR 被一句错误注释判了死刑。** `UriParser.kt:420-421` 写「mihomo 没有 SSR 出站」，但上游 v1.19.36 官方 `docs/config.yaml` 明列 `type: ssr` 及 `cipher/password/obfs/protocol/obfs-param/protocol-param` 字段（见 §2 证据）；本仓 Loon 层也早已能完整导出 SSR（`LoonConfConverter.kt:1389-1406`）。SSR 的 protocol/obfs 在 URI 解析时被直接丢弃（`UriParser.kt:394-422` 只取 host/port/method/password），属于「内核支持、模型没字段、解析丢字段、导出没分支」的全链路假不支持，修复性价比最高。
3. **【严重】订阅识别层有虚假宣传。** `UniversalResourceParser.URI_SCHEMES` 声称识别 `anytls/wireguard/wg/hysteria`（`app/src/main/java/cc/tanin/qingyu/core/parser/UniversalResourceParser.kt:97-99`），但 `UriParser.parseLine` 没有对应分支（`UriParser.kt:86-95`），这些链接会被识别为 URI 列表后逐条进 `skippedProxies`（`UniversalResourceParser.kt:285-301`）。AnyTLS 恰恰是当前机场订阅的高频协议，且导出层已有 password 分支（`YamlExporter.kt:181-183`），只差一个 URI 解析分支。
4. **【体验】TUIC 与 Hysteria(v1) 是反向断层：解析/导出有、UI 没有。** TUIC 有 URI 解析（`UriParser.kt:92`、`UriParser.kt:303-337`）和导出分支（`YamlExporter.kt:143-154`），却不在 UI 15 种里（`Defaults.kt:58-61`），且 Clash YAML 导入的 `EXPORTABLE_TYPES` 也不含 tuic（`UniversalResourceParser.kt:101-102`），YAML 订阅里的 tuic 节点会被跳过。Hysteria(v1) 有 Loon 转换（`LoonConfConverter.kt:1555-1589`）和 Clash 导入白名单（`UniversalResourceParser.kt:102`），但导出层没有 auth-str/up/down 分支，`NodeItem.bandwidthUp/bandwidthDown` 两个字段全仓无人读写（`app/src/main/java/cc/tanin/qingyu/core/model/Models.kt:115-116`）。
5. **【细节】上游 v1.19.36 已有 28 种 outbound type，轻羽 UI 的 15 种之外还有 naive、sudoku、shadowquic、masque、trusttunnel、ssh、openvpn、zerotier、easytier、gost-relay 等冷门新协议（见 §2）。** 按本单目标，这些一律排在 v0.4.0 免 Root JNI TUN 闭环之后；v0.4.0 之前只补「已承诺但断链」的协议（SSR/AnyTLS/TUIC/Hysteria/Snell/WireGuard/Mieru）和诚实标注。

---

## 1. 三层断层逐项核实（对照外部审查结论）

### 1.1 第一层：UI 协议列表（15 种）

`Defaults.protocols` 列 Shadowsocks、ShadowsocksR、HTTP、HTTPS、SOCKS5、VMess、VLESS、Trojan、Hysteria2、AnyTLS、Snell、Mieru、WireGuard、Tailscale、Custom 共 15 种（`Defaults.kt:58-61`），节点编辑页直接把这份列表渲染成可选协议（`app/src/main/java/cc/tanin/qingyu/ui/screens/NodesScreen.kt:1206`）。问题有三：

- **列了但全链路不通**：Snell、Mieru、WireGuard、Tailscale、Custom 在模型层没有任何专属字段（`Models.kt:79-134` 的 `NodeItem` 只有 uuid/password/cipher/transport/ws/flow/reality/plugin/username/tuic 四件套/xhttpMode），用户在 UI 里选了也填不了 psk、私钥、auth-key 等必填项，导出必然半残（见 §1.3）。
- **通了但没列**：TUIC、Hysteria(v1) 不在列表里（`Defaults.kt:58-61`），但解析与导出（TUIC）或 Loon 转换（Hysteria）已经存在，见结论 4。
- **HTTPS 是伪协议名**：导出时映射为 `type: http` + `tls: true`（`YamlExporter.kt:625`、`YamlExporter.kt:184-188`），上游也只有 `type: http` 一种（§2）；但 Clash YAML 导入侧 `clashProtoName` 没有 https 分支、`EXPORTABLE_TYPES` 不含 https（`UniversalResourceParser.kt:101-102`、`UniversalResourceParser.kt:592-608`），YAML 里写 `type: https` 的节点会被跳过。

### 1.2 第二层：URI 解析（缺 anytls/snell/mieru/wireguard）

`UriParser.parseLine` 的 scheme 分发只有 vmess、hysteria2/hy2、ss、ssr、vless/trojan、tuic、socks5/socks/http/https（`UriParser.kt:86-95`），文件头注释的自述与此一致（`UriParser.kt:17-18`）。缺口与上游/生态现状：

| scheme | 本仓现状 | 证据 |
|---|---|---|
| `anytls://` | 无分支，落 `else` 报「暂不支持」 | `UriParser.kt:94` |
| `snell://` | 无分支（生态里本就少见分享链接，主要是 Surge/Loon 节点行） | `UriParser.kt:86-95` |
| `mieru://` | 无分支 | `UriParser.kt:86-95` |
| `wireguard://` / `wg://` | 无分支；且 WG 分享链接格式各家不一，优先级应低于 YAML/Loon 入口 | `UriParser.kt:86-95` |
| `hysteria://`（v1） | 无分支，只有 hysteria2/hy2 | `UriParser.kt:88` |
| `ssr://` | 有分支但丢 protocol/obfs/obfsparam/protoparam 并标记不支持导出 | `UriParser.kt:394-422` |

放大效应在订阅层：`URI_SCHEMES` 把 anytls/wireguard/wg/hysteria 写进可识别列表（`UniversalResourceParser.kt:97-99`），`looksLikeUriList` 因此把含这些链接的订阅判为 URI 列表（`UniversalResourceParser.kt:277-283`），随后逐条解析失败进 `skippedProxies`（`UniversalResourceParser.kt:294-300`）。用户看到的是「订阅导入成功但少了几个节点」，而不是明确的「暂不支持 AnyTLS 链接」。

已支持 scheme 的字段级缺口（解析了但丢字段）：

- VMess：JSON 的 `aid`（alterId）未读，导出写死 `alterId: 0`（`UriParser.kt:124-136`、`YamlExporter.kt:157`）；`type` 伪装类型、`fp` 指纹未读（同上）。
- VLESS/Trojan：`encryption`、`packetEncoding/xudp`、`ech` 等 query 未读，只保留原始串 `rawQuery`（`UriParser.kt:274-297`）；transport 只在导出层处理 ws/grpc/xhttp（`YamlExporter.kt:209-232`），`httpupgrade`、`h2` 等会写出 `network:` 却无对应 opts（`YamlExporter.kt:209-210`）。
- Hysteria2：`obfs` 类型未读、默认 salamander（`UriParser.kt:164-178`、`YamlExporter.kt:176-179`），上游 v1.19.36 已支持 gecko 及 `obfs-min/max-packet-size`（§2）；`up/down` 带宽、`bbr-profile` 未读未导出。
- TUIC：token 形态（v4）未处理，`uuid:password` 与纯 password 两种写法都收（`UriParser.kt:311-315`），上游要求 v4 用 token、v5 用 uuid+password 且不可混填（§2）。

### 1.3 第三层：YAML 导出（缺 ssr/snell/mieru/wireguard 专属字段）

`YamlExporter.proxyEntryLines` 的凭据分支只有 ss、tuic、vmess、vless、trojan、hysteria2、anytls（仅 password）、socks5/http（`YamlExporter.kt:138-188`）。而 `yamlProto` 把 ShadowsocksR/Snell/Mieru/WireGuard/Tailscale/Custom 都映射成了合法 type 字符串（`YamlExporter.kt:623-636`）。两者叠加的结果是：UI 里建一个 Snell/Mieru/WireGuard/Tailscale/SSR 节点，导出的 YAML 只有 `name/type/server/port` 四行（`YamlExporter.kt:132-135`）加通用尾参，缺全部必填凭据。**推断（未实测）**：mihomo 加载此类配置大概率整份校验失败而非只跳过该节点——这比「跳过并提示」危险得多，修复时应先做导出前拦截（缺必填字段就不写出并给出可见提示），再补字段。

同层其他缺口：

- AnyTLS 只导出 password（`YamlExporter.kt:181-183`），上游的 `idle-session-check-interval/idle-session-timeout/min-idle-session/client-metadata` 未导出（§2）；Loon 层已支持 idle 三件套（`LoonConfConverter.kt:1645-1654`），模型层无对应字段（`Models.kt:79-134`）。
- SOCKS5 的 over-tls 不导出：socks5/http 分支只给 http 写 `tls: true`（`YamlExporter.kt:184-188`），Loon 层 socks5 over-tls 是支持的（`LoonConfConverter.kt:1431-1437`），上游 socks5 示例亦含 `tls` 字段（§2）。
- `client-fingerprint` 只给 vmess/vless/trojan/hysteria2/anytls/tuic 写（`YamlExporter.kt:236-242`）；上游 TLS 文档注明 uTLS 指纹适用于 VMess/VLESS/Trojan/AnyTLS（https://wiki.metacubex.one/en/config/proxies/tls/ ，2026-12-28 实测可达），本仓给 hysteria2/tuic 写指纹是否被内核接受**未核实**，建议实测后收敛。
- 全导出层无 `ech-opts`、`smux`、`udp-over-tcp`（ss）、`packet-encoding`：`grep` 本仓 `app/src/main/java` 仅 Loon 层有 `udp-over-tcp`（`LoonConfConverter.kt:1384`），其余为零命中。这些是上游 config.yaml 中 ss/vmess/vless/trojan/hysteria2/tuic 的常规可选字段（§2）。

### 1.4 第四层（审查未提）：Loon 转换层最全，但有版本天花板

`LoonConfConverter` 能完整转换 ss（含 shadow-tls/obfs 插件，`LoonConfConverter.kt:1342-1387`）、ssr（`LoonConfConverter.kt:1389-1406`）、http/https、socks5、vmess、vless、trojan、hysteria（`LoonConfConverter.kt:1555-1589`）、hysteria2、anytls（含 idle 三件套，`LoonConfConverter.kt:1626-1658`）、snell（`LoonConfConverter.kt:1660-1692`）、wireguard（`LoonConfConverter.kt:1715-1770`，含 ip/ipv6/private-key/public-key/pre-shared-key/mtu/dns）。明确跳过的是 mieru/tailscale/custom（`LoonConfConverter.kt:1300-1303`），且有 warning 留痕，态度诚实。

天花板在 Snell：version 只接受 1–4，>4 直接跳过（`LoonConfConverter.kt:1667-1671`）。上游 v1.19.34 已加入 Snell v6 出站+入站、v1.19.35 加入 v6 可选 userkey（https://github.com/MetaCubeX/mihomo/releases ，2026-12-28 实测可达，顶部 changelog 为 v1.19.35...v1.19.36），v6 需要 `mode`（default/unshaped/unsafe-raw）且不支持 http/tls obfs（§2）。Surge 新节点默认 v6 时，轻羽 Loon 入口会整节点丢失。

### 1.5 第五层（审查未提）：Clash YAML 节点同步是字段级漏斗

完整 Clash YAML 有两条命运：作为配置档案整体启用（`UniversalResourceParser.kt:198-210` 的 notes 明示「完整 Clash YAML 可直接作为配置档案启用」），这条路理论上能吃下上游全部 28 种 type（**未真机验证**，以 notes 为准）；同步到节点列表则走 `parseClashProxies` + `mapClashKvToNode`（`UniversalResourceParser.kt:383-590`），漏斗有三层：

1. `EXPORTABLE_TYPES` 只放行 ss/vmess/vless/trojan/hysteria2/hysteria/anytls/socks5/http（`UniversalResourceParser.kt:101-102`）——tuic、ssr、snell、mieru、wireguard、https 全部进 skipped。
2. 放行的也只保留通用字段：uuid/password/cipher/flow/reality/sni/alpn/ports/hop-interval/fingerprint/obfs-password/skip-cert/udp（`UniversalResourceParser.kt:565-589`）；ss 的 plugin/plugin-opts、tuic 的 congestion-controller 等、anytls 的 idle 三件套、hysteria 的 auth-str/up/down 全部丢弃。hysteria 节点同步后导出时又没有 auth-str 分支（§1.3），等于双重丢失。
3. transport 只认 ws/grpc/http/h2，其余（含 xhttp）降级 tcp（`UniversalResourceParser.kt:578`），xhttp 节点同步后静默变 tcp。

Quantumult X 入口只认 shadowsocks/vmess/trojan/vless/hysteria2/hy2/socks5/http（`UniversalResourceParser.kt:647`）；SIP008 的 plugin 只记 note 不导出（`UniversalResourceParser.kt:342-353`）。这两条是次要入口，排在后面即可。

---

## 2. 上游对照基准：mihomo v1.19.36

- 最新正式版为 v1.19.36：官方 releases 页顶部 changelog 为 `v1.19.35...v1.19.36`（https://github.com/MetaCubeX/mihomo/releases ，2026-12-28 实测可达）。本仓内置内核已锁定同一版本（`app/src/main/java/cc/tanin/qingyu/core/engine/MihomoEngine.kt:44` 的 `BUNDLED_CORE_VERSION = "v1.19.36"`），不存在「内核太旧不支持」的借口，缺口全在 App 侧模型/解析/导出。
- 字段级依据为上游该标签的官方 `docs/config.yaml`（经 GitHub API 按 `refs/tags/v1.19.36` 取回，文件 SHA `657335923e2256e8f3b2389955ad1cadca897a36`，共 2950 行）；其 `proxies:` 段列出的 outbound type 全集为：socks5、http、snell、ss、gost-relay、vmess、vless、trojan、hysteria、hysteria2、wireguard、tailscale、zerotier、easytier、openvpn、masque、tuic、shadowquic、ssr、ssh、mieru、sudoku、anytls、trusttunnel、naive，及内置 dns/rematch/direct。AnyTLS 官方文档页亦实测可达（https://wiki.metacubex.one/en/config/proxies/anytls/ ），其字段与 config.yaml 一致，且明示 mihomo 不支持 AnyTLS+Reality、隐藏 SNI 应改用 ECH/ShadowTLS/ResTLS/JLS——本仓 Loon 层对 AnyTLS reality 参数的 warning 与此一致（`LoonConfConverter.kt:1641-1643`），属正确行为，不要「修复」。
- 近期版本与协议相关的增量（均见 releases 页）：v1.19.36 新增 Naive 出站/入站/UoT、sudoku v2（tsudoku）、Tailscale `advertise-tags`；v1.19.35 新增 Snell v6 可选 userkey；v1.19.34 新增 Snell v6（version/mode，PSK 12–255 字节，v6 不支持 http/tls obfs）。
- 各缺口协议在上游 config.yaml 中的必填/关键字段（拆单时直接照此建模）：
  - ssr：`cipher/password/obfs/protocol` + 可选 `obfs-param/protocol-param/udp`。
  - snell：`psk` + 可选 `version(1-6)/userkey(v6)/mode(v6)/reuse/obfs-opts(mode: http/tls/shadow-tls/restls/jls, host, password, version)`。
  - mieru：`username/password/transport(TCP|UDP)` + `port` 与 `port-range` 二选一 + 可选 `multiplexing/handshake-mode/traffic-pattern`。
  - wireguard：`ip/ipv6/private-key/public-key` + 可选 `pre-shared-key/reserved/persistent-keepalive/mtu/remote-dns-resolve/dns/peers[]/amnezia-wg-option`。
  - tailscale：无 server/port，`auth-key/hostname/control-url/state-dir/ephemeral/accept-routes/exit-node/advertise-tags` 等；与现有 `NodeItem.host` 模型根本不兼容，应单独建模或明确标注不支持。
  - anytls：`password` + 可选 `idle-session-check-interval/idle-session-timeout/min-idle-session/client-metadata` 及 TLS 通用字段。
  - hysteria：`auth-str/protocol(udp/wechat-video/faketcp)/up/down` + 可选 `obfs/ports/hop-interval`。
  - tuic：v5 `uuid+password` 或 v4 `token`（不可混填）+ `congestion-controller/udp-relay-mode/reduce-rtt/disable-sni` 等。
  - hysteria2：`password` + 可选 `obfs(salamander|gecko)/obfs-password/up/down/bbr-profile/ports/hop-interval`（hop-interval 支持 `"15-30"` 随机范围）。

---

## 3. 完整协议支持矩阵

图例：● 完整可用 ◐ 部分（丢字段/半残）○ 不支持 — 不适用。判定均以 §1 引用的文件:行号为准。

| 协议（上游 type） | UI 可选 | URI 链接 | Clash YAML 同步 | Loon .conf | YAML 导出 | 结论 |
|---|---|---|---|---|---|---|
| Shadowsocks (ss) | ● | ● plugin 保留 | ◐ plugin 丢弃 | ● | ● plugin 导出 | 基本通，补 YAML 同步的 plugin 与 udp-over-tcp |
| ShadowsocksR (ssr) | ● | ◐ 丢 protocol/obfs 且标不支持 | ○ | ● | ○ 只写 type | **假不支持，P1 全链路补** |
| HTTP/HTTPS (http) | ● | ● | ◐ https 被跳过 | ● | ● | 补 https 入白名单 |
| SOCKS5 (socks5) | ● | ● | ● | ● over-tls | ◐ over-tls 不导出 | 补 socks5 tls 导出 |
| VMess (vmess) | ● | ◐ aid/fp/type 丢弃 | ◐ | ● alterId 可读 | ◐ alterId 写死 0 | 补 aid 建模 |
| VLESS (vless) | ● | ◐ encryption/xudp/ech 丢弃 | ◐ xhttp 降 tcp | ● | ◐ xhttp 有、httpupgrade 无 opts | 补 transport 对齐 |
| Trojan (trojan) | ● | ◐ 同 VLESS | ◐ | ● | ◐ 同 VLESS | 同上 |
| Hysteria2 (hysteria2) | ● | ◐ obfs 类型/up/down 丢弃 | ◐ | ● up/down 可读 | ◐ 无 up/down/gecko | 补带宽与 gecko |
| Hysteria (hysteria) | ○ | ○ | ◐ 白名单内但 auth-str 丢弃 | ● | ○ 无 auth-str 分支 | **反向断层，P1 补 UI+导出** |
| TUIC (tuic) | ○ | ● | ○ 不在白名单 | ○ 无分支 | ● | **反向断层，P1 补 UI+白名单** |
| AnyTLS (anytls) | ● | ○ 无分支 | ◐ idle 丢弃 | ● idle 可读 | ◐ 仅 password | **P1 补 URI 分支** |
| Snell (snell) | ● | ○ | ○ | ◐ version≤4 | ○ 只写 type | P2 建模+导出，Loon 放宽 v5/v6 |
| Mieru (mieru) | ● | ○ | ○ | ○ 明示跳过 | ○ 只写 type | P2 建模+导出 |
| WireGuard (wireguard) | ● | ○ | ○ | ● 完整 | ○ 只写 type | P2 建模+导出（复用 Loon 字段集） |
| Tailscale (tailscale) | ● | — | ○ | ○ 明示跳过 | ○ 只写 type | 模型不兼容，P3 单独设计或下架 UI |
| Custom | ● | — | ○ | ○ 明示跳过 | ○ 只写 type | 上游无 custom type，UI 应下架或改名「手动 YAML」 |
| naive/sudoku/shadowquic/masque/trusttunnel/ssh/openvpn/zerotier/easytier/gost-relay | ○ | ○ | ○（整档 YAML 除外） | ○ | ○ | 冷门新协议，v0.4.0 之后再议 |

注：整份 Clash YAML 作为配置档案启用时，理论上可绕过上表全部 ○（`UniversalResourceParser.kt:198-210`），但节点列表同步、单节点编辑、导出回写仍受上表约束；该绕行路径未真机验证。

---

## 4. 订阅兼容缺口小结

1. **Base64/纯文本 URI 订阅**：anytls/hysteria/wireguard 链接被识别后静默跳过（`UniversalResourceParser.kt:97-99`、`UniversalResourceParser.kt:285-301`）；ssr 链接进 skipped 且理由错误（`UriParser.kt:420-421`）。
2. **Clash YAML 订阅**：tuic/ssr/snell/mieru/wireguard/https 节点同步时整节点丢失（`UniversalResourceParser.kt:101-102`）；保留下来的节点丢 plugin/idle/auth-str/xhttp 等字段（`UniversalResourceParser.kt:565-589`）。
3. **Loon 订阅**：覆盖面最好，但 Snell v5/v6 整节点丢失（`LoonConfConverter.kt:1667-1671`），mieru/tailscale 明示跳过（`LoonConfConverter.kt:1300-1303`）。
4. **Quantumult X / SIP008**：QX 只认 8 种 key（`UniversalResourceParser.kt:647`）；SIP008 plugin 不导出（`UniversalResourceParser.kt:342-353`）。次要入口，低优先。
5. **共同问题**：跳过原因对用户不可见或误导（ssr 的「mihomo 没有 SSR 出站」）。所有 skipped 都应带准确理由并在导入结果里汇总展示——这是零协议风险的纯体验修复。

---

## 5. 剩余优化清单（性能/体验，非协议新增）

以下均为配置面缺口，未做吞吐/延迟实测，不宣称具体收益数值：

| # | 优化项 | 现状证据 | 说明 |
|---|---|---|---|
| O1 | Hysteria2 up/down + bbr-profile 导出 | `Models.kt:115-116` 带宽字段无人读写；`YamlExporter.kt:174-180` 无 up/down | 不写 up/down 时上游走 BBR；写了走 brutal。字段已存在，只差解析+导出接线 |
| O2 | Hysteria2 gecko obfs + 包长范围 | `YamlExporter.kt:176-179` 写死 salamander | 上游 v1.19.36 已支持 gecko（§2） |
| O3 | hop-interval 范围写法 `"15-30"` | `YamlExporter.kt:204-207` 只透传整数/原串 | 上游支持随机范围，透传原串其实已兼容，需补 UI 校验与文档 |
| O4 | ECH（ech-opts） | 全仓零命中（§1.3） | AnyTLS/VLESS 隐藏 SNI 的上游推荐路径（§2 AnyTLS 文档） |
| O5 | smux 多路复用 | 全仓零命中 | ss/vmess/vless/trojan 上游均有 smux 段（§2 config.yaml） |
| O6 | ss udp-over-tcp 导出 | 仅 Loon 层有（`LoonConfConverter.kt:1384`） | URI/YAML 入口的 ss 节点无法开启 UoT |
| O7 | url-test 组 lazy/expected-status | `YamlExporter.kt:485-489` 只写 url/interval/tolerance，interval 默认 600 | 大节点量时健康检查流量与耗电；上游组字段以 config.yaml 为准，拆单时核对 |
| O8 | client-fingerprint 适用范围收敛 | `YamlExporter.kt:236` 给 hysteria2/tuic 也写 | 上游文档只列 VMess/VLESS/Trojan/AnyTLS（§1.3），实测后收敛，避免无效字段 |
| O9 | VMess alterId / packet-encoding | `YamlExporter.kt:157` 写死 0 | 与 §1.2 的 aid 丢弃同源，一并修 |

---

## 6. 可直接拆单的优先级表

原则：先修「已承诺但断链」与「误导用户」，再补模型级协议；冷门新协议全部排在 v0.4.0 免 Root JNI TUN 闭环之后。每单建议 filesTouched 以实际拆单为准，下表给出主要落点。

| 优先 | 单名（建议） | 内容 | 主要落点 | 性价比理由 |
|---|---|---|---|---|
| P0 | 导出半残拦截 + UI 诚实标注 | 缺必填凭据的节点不写出 YAML 并可见提示；Snell/Mieru/WireGuard/Tailscale/Custom 在补齐前 UI 标注「暂不支持导出」或禁用 | `YamlExporter.kt:128-188`、`Defaults.kt:58-61`、`NodesScreen.kt:1206` | 防整份配置被半残节点拖垮（§1.3 推断风险），零协议工作量 |
| P0 | skipped 理由纠错与汇总展示 | 改掉 ssr 错误理由；URI_SCHEMES 与 parseLine 对齐（要么实现要么移出识别列表）；导入结果汇总 skipped 计数与理由 | `UriParser.kt:420-421`、`UniversalResourceParser.kt:97-99` | 纯文案/逻辑对齐，立刻止损误导 |
| P1 | AnyTLS URI 解析 | 新增 anytls:// 分支（password/sni/alpn/skip-cert/fp），复用现有导出 password 分支 | `UriParser.kt:86-95` | 高频机场协议，只差一个分支 |
| P1 | SSR 全链路 | NodeItem 加 protocol/obfs/obfsParam/protocolParam；URI 解析保留字段并去掉 unsupportedReason；导出加 ssr 分支；EXPORTABLE 加 ssr；Clash 同步保留四字段 | `Models.kt:79-134`、`UriParser.kt:379-425`、`YamlExporter.kt:138-188`、`UniversalResourceParser.kt:101-102` | 内核与 Loon 层都已支持，纯 App 侧补链 |
| P1 | TUIC 入 UI + 入白名单 | Defaults 加 TUIC；EXPORTABLE 加 tuic；Clash 同步保留 congestion/udp-relay-mode/reduce-rtt/disable-sni | `Defaults.kt:58-61`、`UniversalResourceParser.kt:101-102,565-589` | 解析导出已就绪，只差入口对齐 |
| P1 | Hysteria(v1) 补 UI + 导出 | Defaults 加 Hysteria；导出加 auth-str/protocol/up/down；接线 bandwidthUp/Down（与 O1 合并） | `Defaults.kt:58-61`、`YamlExporter.kt:138-188`、`Models.kt:115-116` | Loon 层字段集可直接参照 |
| P1 | Clash YAML 同步字段保留 | plugin/plugin-opts、anytls idle、xhttp transport、https 入白名单 | `UniversalResourceParser.kt:547-590` | YAML 是主力订阅格式，丢字段等于节点静默降级 |
| P2 | Snell 建模+导出+Loon 放宽 | NodeItem 加 psk/version/mode/userkey/obfsOpts；导出 snell 分支；Loon version 放宽到 6 并处理 v6 mode/无 obfs | `Models.kt:79-134`、`YamlExporter.kt:138-188`、`LoonConfConverter.kt:1660-1692` | Surge 生态存量节点；v6 是上游近两版重点 |
| P2 | WireGuard 建模+导出 | NodeItem 加 ip/ipv6/privateKey/publicKey/preSharedKey/mtu/reserved；导出 wireguard 分支（字段集照 Loon 层） | `Models.kt:79-134`、`YamlExporter.kt:138-188`、`LoonConfConverter.kt:1715-1770` | Loon 入口已通，补 UI/YAML 入口即可 |
| P2 | Mieru 建模+导出 | NodeItem 加 transport/portRange/multiplexing/handshakeMode；导出 mieru 分支；Loon 层去掉明示跳过 | `Models.kt:79-134`、`YamlExporter.kt:138-188`、`LoonConfConverter.kt:1300-1303` | 字段少、模型简单 |
| P2 | 优化包 O1–O3、O6、O8、O9 | 带宽/gecko/hop 范围/UoT/指纹收敛/alterId | 见 §5 | 都是已建模或半建模字段的接线活 |
| P3 | Tailscale 单独设计 | 无 server/port 的出站需独立模型与状态目录管理；在此之前 UI 下架或标注 | `Defaults.kt:58-61`、`Models.kt:79-134` | 与现有 NodeItem 根本不兼容，不宜硬塞 |
| P3 | Custom 去留 | 上游无 custom type；或下架，或改造成「粘贴单节点 YAML」入口 | `Defaults.kt:58-61`、`YamlExporter.kt:636` | 消灭一个必然半残的 UI 选项 |
| P3 | ECH / smux（O4/O5） | ech-opts、smux 建模与导出 | `Models.kt:79-134`、`YamlExporter.kt:128-244` | 锦上添花，排在断链修复后 |
| v0.4.0 后 | 冷门新协议 | naive、sudoku、shadowquic、masque、trusttunnel、ssh、openvpn、zerotier、easytier、gost-relay 逐个评估 | — | 内核已支持但生态存量低；先完成免 Root JNI TUN 闭环 |

---

## 7. 证据与方法

- 本仓证据：`origin/main` 提交 `9882860` 上逐文件核读 `Defaults.kt`、`Models.kt`、`UriParser.kt`、`YamlExporter.kt`、`UniversalResourceParser.kt`、`LoonConfConverter.kt`、`NodesScreen.kt`、`MihomoEngine.kt`，行号以该提交为准。
- 上游证据：https://github.com/MetaCubeX/mihomo/releases （最新版 v1.19.36 及 Snell v6/userkey、Naive、sudoku v2、Tailscale advertise-tags 的版本归属）；https://wiki.metacubex.one/en/config/proxies/anytls/ 与 https://wiki.metacubex.one/en/config/proxies/tls/ （AnyTLS 字段、AnyTLS+Reality 不支持、uTLS 指纹适用范围）；上游 v1.19.36 标签 `docs/config.yaml`（GitHub API 取回，SHA `657335923e2256e8f3b2389955ad1cadca897a36`）作为 28 种 outbound type 与各协议字段全集的依据。以上链接 2026-12-28 实测可达。
- 未验证项：半残 YAML 被 mihomo 加载时的实际报错形态、整份 Clash YAML 档案启用对冷门协议的真实可用性、hysteria2/tuic 写 client-fingerprint 是否被内核接受、全部性能优化项的实际收益。拆单实施时应以 mihomo `-t` 与真机结果为准。
- 真机界面验证：未验证（本单为纯文档对账）。
