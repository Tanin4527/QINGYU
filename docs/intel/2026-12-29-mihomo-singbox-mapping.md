# 2026-12-29 情报：mihomo ↔ sing-box 双向映射字典

- 员工：muse-05（RES-84，座位 84）
- 用途：给 M3 `SingBoxAdapter` 与 `LossReport` 当字典。逐项对照节点协议、传输层、TLS/Reality/ECH、DNS、规则类型、链式代理（`dialer-proxy` / `detour`），标注无损 / 近似映射 / 必丢项及 fallback 建议。
- 范围：只新增本文件，不改任何代码。文中所有示例均为 `example.com` / `example.invalid` 占位，不含真实订阅与密钥。
- 证据原则：字段名以两家官方文档与本仓 `docs/ARCHITECTURE.md` / `docs/TASK-BOARD.md`（U-01/U-02/U-07）为准；版本敏感项标「需实测」，落地时以目标内核版本跑 `mihomo -t` / `sing-box check` 为准。未做真机验证。

## 0. 判定口径与 LossReport 建议

| 判定 | 含义 | LossReport 建议级别 | fallback 原则 |
|---|---|---|---|
| 无损 | 两边都有等价字段，语义一致 | 不记录（或 debug 级） | 直接映射 |
| 近似 | 有对应物但语义/粒度不同，行为可能微变 | `warn`，写明原值与映射值 | 映射 + 提示用户复核 |
| 必丢 | 对方无此概念 | `error`（节点级）/ `warn`（字段级） | 见 §8 决策表：跳过节点、降级字段或整单拒绝，禁止静默丢弃 |

三条硬规则（给适配器实现者）：

1. **节点级必丢 ≠ 字段级必丢**：协议本身不存在（如 mieru → sing-box）只能跳过整个节点并在 LossReport 逐条列名；字段不存在（如 `client-fingerprint` 的某个取值）只丢字段、保留节点。
2. **引用完整性优先**：跳过节点后，必须同步清理策略组、规则、`dialer-proxy`/`detour` 中对它的引用；组被清空时回退到 `DIRECT`/`direct` 并记 `error`，绝不生成悬空引用让内核启动失败。
3. **双向不对称**：mihomo→sing-box 与 sing-box→mihomo 的必丢集合不同（见 §1、§7），LossReport 必须带方向字段，不能共用一张表反着读。

## 1. 节点协议（出站）

| mihomo `type` | sing-box `type` | 判定 | 关键字段对照 / 注意事项 | fallback |
|---|---|---|---|---|
| `ss` | `shadowsocks` | 无损 | `cipher`→`method`、`password` 同名；`udp`→`network: tcp_and_udp/udp`（sing-box 用 `network` 限定）；2022 系列 cipher 两边都支持，密钥长度校验一致 | — |
| `ss` + `plugin: obfs` | `shadowsocks` + `plugin: obfs-local` | 近似 | mihomo `plugin-opts: {mode, host}` → sing-box `plugin_opts: "obfs=http;obfs-host=..."` 字符串拼接；`v2ray-plugin` 同理（`mode/tls/host/path/mux`） | 拼接失败时丢插件、保留裸 ss 并记 warn（可能连不上，须提示） |
| `ss` + `plugin: shadow-tls` | `shadowtls` 出站 + 内层协议 `detour` 指向它 | 近似（结构变换） | mihomo 是 ss 的插件形态（`plugin-opts: {host, password, version}`）；sing-box 是独立出站，内层 ss 出站以 `detour` 挂到 shadowtls 上，内层 `server/server_port` 可省略。反向同理合并 | 转换时生成两个 tag（`<name>` 与 `<name>-shadowtls`），LossReport 记结构变换 |
| `ssr` | 无 | **必丢** | sing-box 无 ShadowsocksR（protocol/obfs 体系无对应物） | 跳过节点，记 error |
| `vmess` | `vmess` | 近似 | `uuid` 同名；`alterId`→`alter_id`（sing-box 仅 AEAD，`alterId > 0` 的旧式 VMess 无对应，**该取值必丢**）；`cipher`→`security`（auto/aes-128-gcm/chacha20-poly1305/none/zero）；`packet-encoding: xudp`→`packet_encoding: xudp` 无损，`packetaddr` 亦有 | alterId>0 时尝试按 AEAD（alter_id=0）映射并记 warn，服务端不支持则节点实际不可用 |
| `vless` | `vless` | 无损 | `uuid`、`flow: xtls-rprx-vision` 同名同义；`packet-encoding` 同 vmess | — |
| `trojan` | `trojan` | 无损 | `password` 同名；mihomo 用 `sni`，sing-box 用 `tls.server_name`（见 §3） | — |
| `hysteria`（v1） | `hysteria` | 近似 | `auth-str`→`auth_str`、`up/down`→`up_mbps/down_mbps`、`obfs`→`obfs`；mihomo `protocol: udp/wechat-video/faketcp` 在 sing-box 无对应（**必丢字段**） | 丢 protocol 字段记 warn |
| `hysteria2` | `hysteria2` | 无损（主体） | `password`、`obfs: salamander` + `obfs-password`→`obfs: {type: salamander, password}`；`up/down`→`up_mbps/down_mbps`；`ports`（端口跳跃）→`server_ports`、`hop-interval`→`hop_interval`；`recv-window` 等 QUIC 窗口字段 sing-box 无对应（必丢字段） | 丢窗口调优字段记 warn，不影响连通 |
| `tuic` | `tuic` | 近似 | `uuid`+`password` 同名；`congestion-controller`→`congestion_control`；`udp-relay-mode`→`udp_relay_mode`（native/quic）；`reduce-rtt`→`zero_rtt_handshake` 近似（语义相近非等同）；`heartbeat-interval`、`request-timeout`、`max-udp-relay-packet-size` sing-box 无对应 | 丢调优字段记 warn |
| `wireguard` | `wireguard` **endpoint**（非 outbound） | 近似（结构变换） | sing-box 1.11+ WireGuard 是 `endpoints[]` 条目，靠 `detour`/路由引用其 tag；`private-key`→`private_key`、`public-key`→`peers[].public_key`、`pre-shared-key`→`peers[].pre_shared_key`、`ip/ipv6`→`address[]`、`allowed-ips`→`peers[].allowed_ips`、`reserved`→`peers[].reserved`、`mtu` 同名；mihomo `dialer-proxy` 挂在 wg 上 sing-box 靠 endpoint 的 `detour`（需实测版本支持） | 生成 endpoint + 同名 tag；旧版 sing-box（<1.11）是 outbound 形态，适配器须按目标版本分支 |
| `anytls` | `anytls` | 无损（主体） | `password` 同名，TLS 见 §3；mihomo `idle-session-check-interval` 等会话池调优 sing-box 对应字段名/粒度不同（需实测） | 调优字段对不上时丢弃记 warn |
| `snell` | `snell` | 近似 | `psk` 同名、`version` 同名；mihomo `obfs-opts: {mode: http/tls, host}` → sing-box `obfs_mode/obfs_host`；**版本覆盖面需实测**（mihomo 已支持 v6，sing-box 支持的最高版本以目标版本为准，超出即节点必丢） | 版本超出时跳过节点记 error |
| `mieru` | 无 | **必丢** | sing-box 无 mieru；mihomo `transport: TCP/UDP`、`port-range` 均无对应物 | 跳过节点，记 error |
| `socks5` | `socks` | 无损 | `username/password` 同名；mihomo `tls: true`（socks over TLS）sing-box socks 出站无 TLS 层（**必丢字段**，且可能实际不可用） | 带 tls 的 socks5 跳过或降级并记 error/warn |
| `http` | `http` | 无损 | `username/password`、`headers` 同名；`tls: true`→`tls: {enabled: true}` | — |
| `ssh` | `ssh` | 近似 | `username/password/private-key`→`user/password/private_key`；mihomo `host-key`/`host-key-algorithms` 与 sing-box `host_key/host_key_algorithms` 对应（需实测字段名） | 对不上丢主机密钥校验字段记 warn（安全语义变化，须提示） |
| `tailscale` | `tailscale` **endpoint** | 近似（结构变换） | 两边概念同源但字段集差异大（auth key、hostname、exit node、accept routes 等命名与默认值不同） | 逐字段核对目标版本文档；对不上记 warn，禁止整段透传 |
| `direct` | `direct` | 无损 | 内置出站；mihomo 大写 `DIRECT` 是引用名，sing-box tag 自定（建议固定 `direct`） | — |
| `reject` / `reject-drop` | `block`（旧）/ 路由 `action: reject`（新） | 近似 | sing-box 1.11+ 推荐路由规则 `action: reject`，`method: drop` 对应 `reject-drop`；作为策略组成员被引用时仍需一个 `block` 出站占位 | 组内引用生成 `block` 出站；规则直达时用 action 形态 |
| `dns`（出站） | 路由 `action: hijack-dns` | 近似（结构变换） | mihomo `dns` 出站劫持 DNS 查询；sing-box 无 dns 出站（已废弃），靠规则 action | 规则 `...,dns` 转 `action: hijack-dns`，不生成出站 |
| `pass` / `rematch` | 无直接对应 | **必丢**（语义） | mihomo 规则级特殊策略；sing-box 规则匹配后无「跳过本条继续」的等价动作 | 展开为等价规则或丢弃该规则记 warn，禁止映射成 direct（语义相反） |
| `compatible` | 无 | **必丢** | mihomo 兼容占位出站 | 跳过并清理引用 |

sing-box 独有、反向（sing-box→mihomo）必丢的出站：`naive`、`tor`、`cloudflared`（若目标版本含）。`selector`/`urltest` 见 §4。

## 2. 传输层（vmess / vless / trojan 的 network）

| mihomo | sing-box `transport.type` | 判定 | 字段对照 |
|---|---|---|---|
| `network: tcp`（无 opts） | 无 transport | 无损 | 裸 TCP |
| `network: ws` + `ws-opts: {path, headers, max-early-data, early-data-header-name}` | `ws` | 无损 | `path/headers` 同名；`max_early_data`、`early_data_header_name` 对应 |
| `network: grpc` + `grpc-opts: {grpc-service-name}` | `grpc` | 无损 | `service_name` |
| `network: h2` + `h2-opts: {host[], path}` | `http` | 近似 | sing-box `http` transport 是 HTTP/2 形态：`host[]/path` 对应；mihomo `h2` 与 sing-box `http` 语义基本一致但实现细节（多 host 轮换等）需实测 |
| `network: http`（HTTP 伪装，`http-opts: {method, path[], headers}`） | 无 | **必丢**（传输层） | sing-box 无 HTTP 伪装传输；节点若只支持此传输则整节点不可用 |
| `network: httpupgrade` + `httpupgrade-opts` | `httpupgrade` | 无损 | `host/path/headers` 对应（两边均支持，需实测目标版本） |
| `network: xhttp` + `xhttp-opts`（mode/path/host/headers/extra…） | 无 | **必丢**（传输层） | sing-box 无 XHTTP；这是当前 mihomo 订阅里增长最快的必丢项，LossReport 须单独计数提示 |
| `network: quic`（vmess/vless over QUIC） | `quic` | 近似 | 两边都有但普及度低、字段少，转换后须实测连通 |
| `network: kcp` / `mkcp` | 无 | **必丢**（传输层） | sing-box 无 mKCP |

fallback：传输层必丢时**不要**擅自降级为裸 TCP（服务端大概率不接受，只会生成一个永远连不上的节点）；跳过节点记 error。若同一订阅有同名节点的其它传输版本，提示用户改选。

## 3. TLS / Reality / ECH

| 概念 | mihomo | sing-box | 判定 |
|---|---|---|---|
| 开关 | `tls: true` | `tls: {enabled: true}` | 无损 |
| SNI | `servername`（vmess/vless）/ `sni`（trojan/hysteria2/tuic/anytls） | `tls.server_name` | 无损（注意 mihomo 内部两种写法都要认） |
| 跳过校验 | `skip-cert-verify` | `tls.insecure` | 无损 |
| ALPN | `alpn: [...]` | `tls.alpn: [...]` | 无损 |
| 证书指纹钉扎 | `fingerprint`（证书 SHA256） | `tls.certificate_public_key_sha256`（**公钥** SHA256） | **近似且危险**：两者钉扎对象不同（整证书 vs 公钥），值不可直接搬运；搬错会导致校验永远失败。fallback：丢弃钉扎 + `insecure` 不自动开启，记 error 级 warn 提示用户重新获取 |
| uTLS 指纹 | `client-fingerprint: chrome/firefox/safari/ios/android/edge/360/qq/random` | `tls.utls: {enabled: true, fingerprint: chrome/firefox/edge/safari/360/qq/ios/android/random}` | 近似：取值集合大体重叠，个别取值（如 `randomized`）单边独有，对不上时回退 `chrome` 记 warn |
| Reality | `reality-opts: {public-key, short-id}` + `client-fingerprint` 必填 | `tls.reality: {enabled: true, public_key, short_id}` + `tls.utls` | 无损（主体）；mihomo `support-x25519mlkem768` 等后量子开关 sing-box 无对应（必丢字段，需实测） |
| ECH | `ech-opts: {enable, config, query-server-name}` | `tls.ech: {enabled, config, config_path, query_server_name}` | 近似：`config`（base64 ECHConfigList）可搬；sing-box 多 `config_path` 文件形态，反向时读文件内容转 base64 或丢弃记 warn。QUIC 类协议（hy2/tuic）两边 ECH 支持面需实测 |
| 客户端证书（mTLS） | `certificate` / `private-key`（路径或内容，视协议） | `tls.certificate` / `tls.key`（PEM 内容或 `_path`） | 近似：路径形态需读文件转内容；读不到记 error，禁止生成无证书的半成品 |
| TLS 版本上下限 | 无通用字段（个别协议有） | `tls.min_version/max_version` | 反向必丢字段 |
| 密码套件 | 无 | `tls.cipher_suites` | 反向必丢字段 |
| `disable-sni` | `disable-sni: true` | 无（`server_name` 置空不等价） | **必丢字段**；依赖无 SNI 的节点转换后可能被中间设备拦截，记 warn |

## 4. 策略组

| mihomo `proxy-groups.type` | sing-box | 判定 | 注意事项 |
|---|---|---|---|
| `select` | `selector` | 无损 | `proxies[]`→`outbounds[]`；`default`→`default` |
| `url-test` | `urltest` | 近似 | `url/interval/tolerance`→`url/interval/tolerance`；mihomo `lazy`（惰性测速）sing-box 无对应（必丢字段）；`expected-status` sing-box 无对应 |
| `fallback` | 无 | **近似降级** | sing-box 无 fallback 组；降级为 `urltest`（tolerance 拉大）或 `selector`，语义从「按序首个可用」变成「最快/手动」，记 warn 并提示 |
| `load-balance`（consistent-hashing / round-robin / sticky-sessions） | 无 | **必丢**（组语义） | 降级为 `selector` 记 error 级 warn；流量分摊预期完全落空，须明示用户 |
| `relay`（链式组） | 无组形态，靠 `detour` 链 | 近似（结构变换） | 见 §6：relay 组 `[A, B, C]` 展开为 C.detour=B、B.detour=A 的克隆出站链，不能直接改原出站（原出站可能被别处引用） |
| 组内 `use: [provider]` | 无 provider 概念 | 近似（展开） | sing-box 无 proxy-provider；适配器须先把 provider 展开成具体出站再建组，订阅更新后重新渲染 |
| `filter` / `exclude-filter` / `exclude-type` | 无 | 近似（展开时求值） | 渲染时按正则/类型过滤展开，结果静态化；记 warn 说明「过滤已静态化，订阅变化需重新渲染」 |
| `icon` / `hidden` | 无 | 必丢字段 | 纯 UI 元数据，记 debug 即可 |

## 5. DNS

| 概念 | mihomo `dns:` | sing-box `dns:` | 判定 |
|---|---|---|---|
| 上游服务器 | `nameserver: [https://…, tls://…, quic://…, udp 地址]`（URL 形态） | `servers[]: {type: udp/tcp/tls/https/quic/h3/dhcp/local/hosts, server, server_port, path, detour}`（结构化） | 近似：URL 拆解为结构字段；`https://host/dns-query`→`type: https, path: /dns-query`；`tls://`→`type: tls`；`quic://`→`type: quic`；`h3://`→`type: h3`；裸 IP→`type: udp` |
| 经代理查 DNS | `respect-rules: true` + 规则决定出口；`proxy-server-nameserver` 专查节点域名 | 每台 server 的 `detour: <tag>` | 近似且语义不同：mihomo 是「按规则选出口」，sing-box 是「固定 detour」。fallback：`respect-rules` 映射为 detour 到主策略组 tag 记 warn；`proxy-server-nameserver` 无直接对应，用一台 detour=direct 的 server + DNS 规则近似（见下） |
| 分流策略 | `nameserver-policy: {域名/规则集: 服务器}`、`fallback` + `fallback-filter`（geoip/ipcidr/domain） | `dns.rules[]`（domain/domain_suffix/geosite/rule_set… → `server`）+ `final` | 近似：policy 逐条转 rules；`fallback-filter` 的「污染检测后切 fallback」是**事后**逻辑，sing-box 只有事前规则分流，**无法等价**，fallback 只能转成静态规则并记 warn |
| Fake-IP | `enhanced-mode: fake-ip`、`fake-ip-range`、`fake-ip-filter` | `servers[]: {type: fakeip, inet4_range, inet6_range}` + `dns.rules: [{query_type: [A,AAAA], server: fakeip}]` + `independent_cache` 等 | 近似（结构变换）：range 对应；`fake-ip-filter`（不走 fake 的域名）转成排在 fakeip 规则之前的 rules 指向真实 server；`fake-ip-filter-mode`（blacklist/whitelist）语义需逐条展开 |
| Redir-Host | `enhanced-mode: redir-host` | 无 fakeip server 即真实解析 | 无损（不生成 fakeip） |
| 域名策略 | `ipv6: true/false`、（规则侧） | `dns.strategy: prefer_ipv4/prefer_ipv6/ipv4_only/ipv6_only` | 近似 |
| Hosts | `hosts: {域名: IP}`（顶层） | `servers[]: {type: hosts, predefined: {...}}` 或 `dns.hosts` 旧形态 | 近似（需实测目标版本形态） |
| 缓存 | `cache-algorithm` 等 | `dns.cache_capacity`、`independent_cache`、`disable_cache` | 近似/必丢字段，记 warn |
| `default-nameserver`（引导解析） | IP 列表专供解析 nameserver 域名 | 无对应概念（server 写域名时靠 `domain_resolver` / direct 解析） | 近似：sing-box 侧给 server 配 `domain_resolver` 指向一台 udp server；对不上记 warn |
| DNS 劫持 | `dns-hijack: [any:53]`（tun 段） | 路由规则 `protocol: dns` + `action: hijack-dns` | 近似（结构变换，见 §1 dns 出站行） |

## 6. 规则类型

| mihomo 规则 | sing-box 路由规则 | 判定 |
|---|---|---|
| `DOMAIN,x,P` | `domain: [x]` → outbound P | 无损 |
| `DOMAIN-SUFFIX,x,P` | `domain_suffix: [x]` | 无损 |
| `DOMAIN-KEYWORD,x,P` | `domain_keyword: [x]` | 无损 |
| `DOMAIN-REGEX,x,P` | `domain_regex: [x]` | 近似：正则引擎方言差异（Go RE2 两边同源，风险低，但仍建议转换后抽查） |
| `GEOSITE,cn,P` | `geosite`（已废弃）→ 应转 `rule_set: geosite-cn` | 近似：须预置/引用对应 rule-set 资源（本地 `.srs` 或远程），资源缺失时规则必丢记 error |
| `GEOIP,CN,P` / `GEOIP,LAN,P` | `geoip`（已废弃）→ `rule_set: geoip-cn`；LAN 用 `ip_is_private: true` | 近似：同上资源问题；`no-resolve` 选项 sing-box 靠规则顺序与 `action: resolve` 表达，逐条核对 |
| `IP-CIDR,x/24,P` / `IP-CIDR6` | `ip_cidr: [x/24]` | 无损 |
| `SRC-IP-CIDR` / `SRC-IP-SUFFIX` | `source_ip_cidr` / 无 suffix 形态 | 前者无损；`SRC-IP-SUFFIX` 近似展开为 CIDR 列表或必丢 |
| `DST-PORT,443,P` / `SRC-PORT` | `port` / `source_port`（支持 `port_range`） | 无损；mihomo 端口段写法 `8000-9000`→`port_range: ["8000:9000"]` |
| `PROCESS-NAME,x,P` | `process_name: [x]` | 无损（Android 上两边可用性都受平台限制） |
| `PROCESS-PATH` / `PROCESS-PATH-REGEX` | `process_path` / `process_path_regex` | 无损/近似（正则同上） |
| `NETWORK,udp,P` | `network: udp` | 无损 |
| `IN-TYPE,tun,P` / `IN-PORT` / `IN-USER` / `IN-NAME` | `inbound: [tag]` / `inbound` 相关字段 | 近似：mihomo 按入站类型/端口/用户匹配，sing-box 按 inbound tag；适配器须先给每个入站定 tag 再逐条翻译，对不上的（如 IN-USER 无对应用户体系）必丢 |
| `RULE-SET,name,P`（rule-providers） | `rule_set: [tag]`（route.rule_set 定义） | 近似：provider 的 `behavior: domain/ipcidr/classical` + `format: yaml/text/mrs` 须转成 sing-box rule-set（`.srs` 二进制或 JSON source）；**mrs 格式 sing-box 不认**，须在适配器侧解码/转译或改拉源格式，拉不到源时整条规则必丢记 error |
| `AND,((...),(...)),P` / `OR` / `NOT` | `type: logical, mode: and/or, rules: [...], invert: true`（NOT） | 近似：嵌套逻辑可递归翻译；mihomo 逻辑规则内嵌子规则的写法解析须单独测 |
| `SUB-RULE,(...),name` | 无 | **必丢**：展开子规则集内联到主规则表近似，或丢弃记 warn；展开时注意顺序语义 |
| `MATCH,P` | `route.final: P` | 无损 |
| `...,P,no-resolve` | 规则顺序 + `action: resolve` 控制 | 近似，逐条核对（见 GEOIP 行） |
| sing-box 独有：`action: sniff/resolve/reject/hijack-dns`、`clash_mode`、`package_name`、`user_id`、`wifi_ssid` 等 | mihomo 无对应或部分对应（`package_name` ≈ Android 包名规则需实测 mihomo 支持面） | 反向近似/必丢，逐条记 warn |

规则顺序语义两边一致（自上而下首个命中），转换时**保持原序**，不要按类型重排——重排会改变命中结果，属于静默行为变更。

## 7. 链式代理：`dialer-proxy` ↔ `detour`

| 场景 | mihomo | sing-box | 判定 |
|---|---|---|---|
| 单跳链（落地节点经前置） | 落地节点上 `dialer-proxy: <前置名>` | 落地出站上 `detour: <前置 tag>` | 无损（主体）：方向一致，都是「我连服务器的路经由它」 |
| 前置是策略组 | `dialer-proxy` 可填组名 | `detour` 可填 selector/urltest 的 tag（需实测目标版本） | 近似：组内切换时已建立连接的迁移行为两边不同，记 warn |
| 多跳链 | `relay` 组 `[A,B,C]` 或逐节点 `dialer-proxy` 串联 | `detour` 逐级串联（C→B→A） | 近似（结构变换）：relay 组展开时克隆出站（见 §4），避免污染原出站的其它引用；逐节点串联可直接映射 |
| UDP 类落地节点（hysteria2/tuic/wireguard/mieru-UDP）经 TCP 前置 | 不支持（节点会被跳过/报错） | QUIC 出站的 `detour` 行为需实测（底层拨号是否走 detour 的 UDP 通道） | **双向都不可靠**：转换时若检出此组合，保留配置但记 error 级 warn 提示实测，不要假装无损 |
| ss 落地经链的 UDP | ss 的 UDP 是独立 UDP 包，不经 TCP 链（链上 UDP 失效） | ss 出站 `detour` 后 UDP 行为需实测 | 近似：记 warn 说明链上 UDP 可能直连或失效 |
| shadowtls 内层挂载 | ss 插件形态（见 §1） | 内层出站 `detour` 指向 shadowtls 出站 | 近似（结构变换，见 §1） |
| DNS 经链 | `respect-rules` 间接实现 | dns server `detour` 直接指定 | 近似（见 §5） |
| 循环引用 | 两边都会启动失败 | 同左 | 适配器须在渲染前做环检测（dialer-proxy/detour 图），检出环时记 error 并断开环上最后一跳回退 direct，禁止生成必死配置 |

## 8. fallback 决策表（给 LossReport 实现）

| 情形 | 动作 | 级别 |
|---|---|---|
| 协议/传输层必丢（ssr、mieru、xhttp、kcp、http 伪装、naive、tor） | 跳过节点 + 清理全部引用 + 逐条列名 | error |
| 组语义必丢（load-balance）/ 近似（fallback） | 降级 selector/urltest + 明示语义变化 | error / warn |
| 字段必丢（调优项、lazy、disable-sni、窗口参数） | 丢字段保节点 | warn |
| 危险近似（证书指纹钉扎、alterId>0、ssh 主机密钥校验丢失） | 丢弃该安全字段、**不**自动开启 insecure/跳过校验 | error 级 warn，须用户确认才继续 |
| 资源缺失（geosite/geoip rule-set、mrs 无法转译、mTLS 证书读不到） | 对应规则/节点跳过并列名；禁止用空规则集占位（会静默改变分流） | error |
| 引用悬空（组被清空、detour 指向已跳过节点） | 回退 `direct` 并列名 | error |
| 纯 UI 元数据（icon、hidden） | 丢弃 | debug |

## 9. 最小示例（占位）

mihomo：

```yaml
proxies:
  - name: entry
    type: ss
    server: entry.example.com
    port: 8388
    cipher: aes-256-gcm
    password: "example-password"
    udp: true
  - name: landing
    type: vless
    server: landing.example.com
    port: 443
    uuid: 00000000-0000-4000-8000-000000000000
    network: ws
    tls: true
    servername: landing.example.com
    ws-opts:
      path: /ws
      headers: { Host: landing.example.com }
    dialer-proxy: entry
```

sing-box 等价物（`dialer-proxy` → `detour`，`servername` → `tls.server_name`）：

```json
{
  "outbounds": [
    { "type": "shadowsocks", "tag": "entry", "server": "entry.example.com",
      "server_port": 8388, "method": "aes-256-gcm", "password": "example-password" },
    { "type": "vless", "tag": "landing", "server": "landing.example.com",
      "server_port": 443, "uuid": "00000000-0000-4000-8000-000000000000",
      "tls": { "enabled": true, "server_name": "landing.example.com" },
      "transport": { "type": "ws", "path": "/ws",
                     "headers": { "Host": "landing.example.com" } },
      "detour": "entry" }
  ]
}
```

## 10. 来源与待实测清单

来源（2026-12-29 核对）：mihomo 官方 wiki（wiki.metacubex.one，proxies / proxy-groups / dns / rules 各页）；sing-box 官方文档（sing-box.sagernet.org，configuration/outbound、dns、route/rule、shared/tls、shared/v2ray-transport）；本仓 `docs/ARCHITECTURE.md` §CoreAdapter/LossReport 与 `docs/TASK-BOARD.md` U-01/U-02/U-07。

落地 SingBoxAdapter 前须实测（本文标「需实测」处汇总）：

1. 目标 sing-box 版本的 WireGuard/Tailscale endpoint 形态与 `detour` 支持；
2. snell 最高支持版本、anytls 会话池字段、ssh 主机密钥字段名；
3. `detour` 指向 selector/urltest、QUIC 出站 `detour` 的实际拨号路径；
4. ECH 在 QUIC 类协议与 `query_server_name` 的两边行为；
5. `httpupgrade` 两边互通性、h2↔http transport 的多 host 行为。
