# 2026-12-31 HTTPS 解密（MITM）+ 重写（Rewrite）方案调研（Surge / Loon 兼容）

- 员工：muse-02（RES-152，座位 152）
- 基线：`beta/v0.4.0-preview`；本文只新增本文件，不改任何代码。
- 现状锚点（beta 分支实测）：`RootOptions.mitm / sysCa / pinBypass` 只保存偏好不执行；
  `RewriteRule(id/name/action/pattern/value/on)`、`ScriptItem` 只保存配置；
  mihomo 本机混合端口默认 `7890`（`MihomoEngine.DEFAULT_MIXED_PORT`），控制器 `127.0.0.1:9090`；
  `USER-AGENT` / `URL-REGEX` 规则目前在生成侧被过滤/跳过（mihomo 不支持，见 LOG-148、LoonConfConverter）。
- 证据原则：Surge 语法以 Surge 官方手册为准（文末链接）；候选库许可证标注「已核实 / 引入前复核」；
  Android 系统 CA 的 APEX 挂载细节沿用 RES-18 报告（`2026-12-28-v040-wiring-blueprint.md` §3）结论，本文不重复实证。
- 真机验证：未验证。本文是方案调研，不宣称任何 MITM / 重写能力已实现或可用。

## 结论先行（推荐路线）

1. **Go 侧嵌入、与 mihomo 同进程（core-native）**，不做 Kotlin 侧 MITM 代理：
   在 `core-native` 里新增一个**显式 HTTP 代理监听**（建议 `127.0.0.1:18080`，仅回环），
   上游一律经 mihomo 混合端口 `127.0.0.1:7890` 出网（CONNECT/SOCKS5），分流规则仍由 mihomo 决定。
   理由：TLS 终止、证书签发、HTTP/1.1 解析在 Go 标准库里齐全；与未来 JNI 内核同进程可共享连接池与日志；
   Kotlin 侧（Netty/LittleProxy）会再引入一套事件循环与证书库，包体积与维护面都更大（见 §2 对比表）。
2. **只对白名单主机名解密，其余一律透传隧道**。默认关闭；白名单为空 = 不解密任何主机（见 §6 安全要求）。
3. **P1 只做显式代理入口**（Wi-Fi 手动代理 / `VpnService.Builder.setHttpProxy`（API 29+）/ 局域网设备指向本机），
   透明接管（TUN 内按 SNI 分流到 MITM）放 P3——它需要 mihomo 侧能把已嗅探的 TCP 连接
   「原样转交」本机 MITM 监听并保留原始目的地址，当前 mihomo 无此现成通道，硬做等于改内核。
4. **重写引擎与 MITM 解耦**：重写规则先编译成内部 IR（§5.4），MITM 层只负责把
   请求/响应交给引擎；明文 HTTP（80 端口、显式代理的绝对 URI 形式）不解密也可重写。
5. 脚本引擎只做附录可行性（§8），不进 P1/P2。

## 1. 推荐架构

### 1.1 数据面（P1：显式代理 + 端口链路）

```text
┌─────────────┐   HTTP 绝对URI / CONNECT host:443   ┌──────────────────────────────┐
│ 客户端 App   │ ─────────────────────────────────▶ │ 轻羽 MITM 层 (Go, core-native) │
│ (或局域网设备)│                                     │ 127.0.0.1:18080 仅回环监听     │
└─────────────┘                                     │  1. 解析 CONNECT / 绝对URI     │
                                                    │  2. 主机名 ∈ 白名单?           │
                                                    │     ├─ 否 → 透传隧道(不解密)   │
                                                    │     └─ 是 → TLS 终止(叶子证书) │
                                                    │  3. HTTP/1.1 解析 → 重写引擎   │
                                                    │  4. reject 家族本地应答        │
                                                    └──────────────┬───────────────┘
                                                                   │ 上游: CONNECT/SOCKS5
                                                                   ▼
                                                    ┌──────────────────────────────┐
                                                    │ mihomo 混合端口 127.0.0.1:7890 │
                                                    │ 规则分流 → 节点 / DIRECT / REJECT│
                                                    └──────────────┬───────────────┘
                                                                   ▼
                                                                目标服务器
```

要点：

- **MITM 层不做分流决策**。它把（可能被重写的）请求交给 mihomo，策略组、规则、DNS 仍是 mihomo 的事；
  这样 `USER-AGENT` / `URL-REGEX` 这类「需要先看到 HTTP 内容」的规则未来也能在 MITM 层预判后
  以某种标记（如上游 CONNECT 的目标改写或本地策略表）回注，P1 不做（见 §5.3）。
- **透传路径零解密、零重写**：非白名单 CONNECT 直接双向拷贝字节，上游同样经 7890。
  这保证开启 MITM 功能本身不改变绝大多数流量的行为与性能。
- **明文 HTTP**：显式代理收到绝对 URI 形式请求时无需证书即可重写；白名单只约束 HTTPS 解密，
  明文重写按规则 pattern 本身匹配（与 Surge 一致：URL Rewrite 对 HTTP 引擎处理的请求生效，
  HTTPS 需先 MITM 该主机名）。
- **监听面**：默认只绑 `127.0.0.1`。局域网共享（绑 `0.0.0.0`）必须单独开关 + 随机口令（Proxy-Authorization），
  否则等于在局域网开一个可被滥用的开放代理；P1 建议干脆不提供局域网监听。

### 1.2 与 TUN / Root 透明模式的关系（P3 才考虑）

| 入口 | 机制 | 能否拿到主机名 | 问题 |
| --- | --- | --- | --- |
| 显式代理（P1） | CONNECT / 绝对 URI | 能（CONNECT 目标、Host 头） | 需客户端配合设代理；不设代理的 App 不经过 |
| VpnService `setHttpProxy`（P1） | 系统把代理信息下发给 App | 能（同上） | 只有遵循系统代理的 App/库生效（多数浏览器与 OkHttp 默认遵循，自研网络栈未必） |
| TUN 透明（P3） | mihomo sing-tun 接管 IP 包 | 只能靠 SNI 嗅探 | mihomo 嗅探后无「转交本机 MITM 并保留原始五元组」的通道；需内核配合或双 TUN |
| Root TPROXY/REDIRECT（P3） | iptables 把 80/443 重定向到 MITM 端口 | 靠 SNI/Host；重定向时还不知道主机名 | 只能按 IP/端口粗筛，白名单判定要等 ClientHello 后再决定解密还是透传；且与 Box/TPROXY 规划叠加，规则冲突面大 |

透明模式下「先重定向、后判定」的代价：所有 443 连接都要先进 MITM 进程读 ClientHello，
非白名单再透传——多一跳拷贝与一次 SNI 解析，且原始目的 IP 需 `SO_ORIGINAL_DST` 取回。
这正是 P1 先做显式代理的原因：判定点前移、失败面最小。

### 1.3 协议边界（必须在 UI 与文档里如实标注）

- **HTTP/2**：解密后 ALPN 只宣告 `http/1.1`，迫使客户端降级；个别只支持 h2 的服务会失败。
  上游侧可用 h2 也不必，P1 上游统一 HTTP/1.1。h2 帧级重写放 P3 以后。
- **HTTP/3 / QUIC（UDP 443）**：MITM 层看不到。白名单主机的 QUIC 要么在 mihomo 规则层拒绝 UDP 443
  迫使回退 TCP（Surge 类工具的常见做法），要么接受绕过。P1 建议：提供「白名单主机拒绝 QUIC」开关，默认关，
  文案写明不开则部分 App 可能绕过解密。
- **证书固定（pinning）**：App 内置 pin 时叶子证书必然校验失败。处理：握手失败后把该主机记入
  「解密失败缓存」（TTL 建议 1 小时），后续连接直接透传，避免每次重试都让 App 报错；
  不做任何 pin 绕过（`pinBypass` 偏好项应改名或标注未实现，避免误导）。
- **ECH / 加密 SNI**：ClientHello 不再暴露主机名时，显式代理仍有 CONNECT 目标可用，透明模式则失效——
  又一支持显式代理优先的理由。
- **WebSocket（ws/wss）**：解密后是 HTTP Upgrade，P1 只透传升级后的帧，不做帧级重写；
  URL Rewrite 的 `header` 模式目标允许 `ws/wss`（Surge 语义），可支持。

## 2. 模块选型对比（Go 侧 vs Kotlin 侧）

| 候选 | 形态 | 许可证 | 优点 | 缺点 / 风险 | 结论 |
| --- | --- | --- | --- | --- | --- |
| Go 标准库自研（`crypto/tls` + `net/http`） | Go 嵌入 core-native | BSD-3-Clause（Go 本身） | 无新依赖；证书签发、ALPN、连接复用全在标准库；与 mihomo 同为 Go，构建链一致 | CONNECT 处理、叶子证书缓存、HTTP 解析边界都要自己写并测 | **推荐**：核心自研，约一个包的量 |
| elazarl/goproxy | Go 库 | BSD-3-Clause（已核实） | 现成 MITM 钩子、证书缓存、透明代理示例 | 维护节奏慢；其 handler 模型与「上游必经 mihomo + 白名单透传」需绕改；引入即多一份审计面 | 可作参考实现读，不直接引入 |
| google/martian | Go 库 | Apache-2.0（引入前复核） | 修饰器链设计成熟 | 面向测试代理，体积与概念都偏重；活跃度需复核 | 不推荐 |
| mitmproxy | Python 独立进程 | MIT（引入前复核） | 功能最全 | Python 运行时无法合理嵌入 Android 包 | 仅作行为参照 |
| LittleProxy + LittleProxy-mitm | Java/Kotlin，Netty 之上 | Apache-2.0（已核实） | JVM 侧现成 MITM；mitm 扩展声称支持 Android | 再引入 Netty 事件循环与 BouncyCastle 证书链；与 Go 内核双运行时，内存/电量双份；Android 上长期维护风险 | 不推荐 |
| Netty 自研 | Kotlin | Apache-2.0（引入前复核） | 灵活 | 等于在 Kotlin 重写一遍 Go 标准库已有的东西 | 不推荐 |
| OkHttp | Kotlin 客户端 | Apache-2.0（引入前复核） | 仓库已用，适合做上游客户端 | 它是客户端不是代理服务器，帮不上 TLS 终止侧 | 仅上游可选，Go 侧不需要 |

选型原则：许可证只选宽松型（BSD/Apache/MIT），与仓库现有 GPL-3.0 内核分发并存无冲突；
任何新依赖引入前按 `2026-12-28-store-compliance-and-licenses.md` 的要求进 SBOM / THIRD_PARTY_NOTICES，
并在引入的那个 PR 里复核许可证原文（上表「引入前复核」项即为此）。

## 3. CA 生成与安全存储

### 3.1 生成

- 首次启用 MITM 时**在本机生成**唯一 CA：ECDSA P-256（签发快、证书小；个别老客户端对 ECDSA 根支持差，
  可提供 RSA-2048 备选，默认 ECDSA 并在 UI 说明）。
- CA 证书：`basicConstraints CA:TRUE, pathlen:0`，`keyUsage: certSign`，有效期建议 3 年；
  主题名带设备可辨识后缀（如 `Qingyu MITM CA (xxxx)`，xxxx 为随机短码），方便用户在系统证书列表里认领与删除。
- 叶子证书：按主机名即时签发，SAN = 主机名（IP 则 iPAddress SAN），`extKeyUsage: serverAuth`，
  有效期 ≤ 397 天（建议 90 天），LRU 缓存（建议 256 条）避免重复签发耗电；缓存只存证书与叶子私钥的内存副本，
  进程重启重签即可，不落盘。

### 3.2 存储（关键约束）

- AndroidKeyStore 里的私钥**不可导出**，而 Go 进程需要用 CA 私钥签叶子证书——两者直接冲突。
  可行方案：CA 私钥以 PKCS#8 形式用一把 **Keystore 内 AES-GCM 密钥包裹加密**后存 app 私有目录，
  启动 MITM 时在 Kotlin 侧解包、经 JNI 交给 Go 内存，**明文私钥不落盘、不进日志、不进备份**
  （`allowBackup` 排除该文件；DataStore 的 `AppState` JSON 里绝不放私钥）。
- 导出功能只导出 **CA 证书**（.crt/.pem）供安装；**永不提供私钥导出**。换机 = 重新生成 CA 并重装证书。
- 提供「重置 CA」：生成新 CA、旧叶子缓存清空，并提示用户删除系统里旧证书；重置后旧证书签发的流量立即不可解密。
- 生物识别/锁屏绑定：包裹密钥可设 `setUserAuthenticationRequired`，但会让每次冷启动都要解锁——
  P1 不做，P2 作为可选「高安全模式」评估。

## 4. 证书安装：Root 与非 Root

| 场景 | 装法 | 覆盖面 | 限制 / 说明 |
| --- | --- | --- | --- |
| 非 Root（用户证书） | 导出 .crt → 系统设置手动安装为用户 CA | 仅信任用户 CA 的应用 | Android 7.0 起，应用默认**不**信任用户 CA，除非其 `networkSecurityConfig` 显式 opt-in；浏览器类应用通常信任用户 CA。结果：非 Root 下多数 App 解密会证书报错，须配合 §1.3 的失败透传缓存，且 UI 必须明说「非 Root 仅对部分应用生效」 |
| Root（系统证书） | 把 CA 放入系统信任库：Android ≤13 为 `/system/etc/security/cacerts/`（Magisk 模块 overlay 或 bind mount）；Android 14+ 系统 CA 迁入 Conscrypt APEX（`/apex/com.android.conscrypt/cacerts`），须按 RES-18 结论：service 阶段备 tmpfs 合并集 → nsenter 进 init/zygote/已运行 App 逐 namespace bind → 逐个验 mountinfo | 信任系统 CA 的全部应用（仍受 pinning 限制） | 需重启或重启 zygote 生效的机型差异要实测；回滚 = 卸模块/重启（tmpfs 挂载重启天然清除）；证书文件命名为 `<subject_hash_old>.0` 且权限/SELinux 上下文须与系统证书一致 |
| Root（Magisk 模块形态） | 打包成模块：`system/etc/security/cacerts/<hash>.0` + 针对 APEX 的 `post-fs-data.sh`/`service.sh` | 同上 | 模块要跟随 CA 重置而更新；与其它 CA 模块（如已装的抓包工具）共存时注意同名 hash 冲突——文件名由主题哈希决定，不同 CA 一般不冲突 |

共同要求：

- 安装/卸载都给出**可验证的状态**：装完后用一次自检连接（连本机 MITM 的测试主机名并校验叶子链）
  显示「已生效 / 未生效」，不靠猜。
- 卸载路径与安装同等醒目：删除用户证书 / 停用模块 + 重置 CA，两步都在同一设置页。
- Play 商店合规：MITM 功能与「拦截流量」相关描述须过 `2026-12-28-store-compliance-and-licenses.md` 的清单；
  默认关闭、用户主动开启并安装证书，是合规叙事的前提。

## 5. 重写语法支持范围（Surge / Loon / QX）

### 5.1 三家语法速览

**Surge**（官方手册为准）：

```ini
[MITM]
hostname = *.example.com, api.example.org   ; 白名单，支持通配与 -排除
[URL Rewrite]
^https://ad\.example\.com/ _ reject        ; reject 家族占位符 _
^http://www\.google\.cn http://www.google.com header
^http://yachen\.com https://yach.me 302
[Header Rewrite]                             ; 请求/响应头增删改
[Body Rewrite]                               ; 请求/响应体正则替换（新版 Surge）
[Map Local]                                  ; 本地文件/固定响应映射
```

- URL Rewrite 三段式：`正则 替换 类型`，类型缺省 `header`（透明改写，客户端无感，Host 头同步改）；
  `302/307` 返回重定向（`$1` 捕获组引用，307 保留方法与请求体）；
  reject 家族：`reject`（404 空体）、`reject-200`（200 空体）、`reject-tinygif`/`reject-img`
  （200 + 1×1 透明 GIF）、`reject-dict`（200 + `{}`）、`reject-array`（200 + `[]`）。
  后四者 Surge 手册未在同一页列全，语义以 Loon/社区模块实际用法为准，导入时按此表实现并单测锁定。
- 匹配对象：完整 URL；且 Surge 还会用 Host 头重建的 URL、连接主机名重建的 URL 各试一次——
  导入兼容时建议照此三路匹配，否则部分模块规则会「看起来没生效」。

**Loon**：

```ini
[Rewrite]
^https://ad\.example\.com/ reject-200
^https://api\.example\.com/ request-header User-Agent Mozilla/5.0
^https://api\.example\.com/ response-body regex replace
^https://example\.com/ mock-response-body data-type=json data="{}" status-code=200
[Mitm]
hostname = *.example.com
```

- `[Rewrite]` 一段混排：URL reject 家族、`request-header`/`response-header`（增删改）、
  `request-body`/`response-body`（正则或 jq 式 JSON 路径，视版本）、`mock-response-body`（本地伪造响应）。
- 具体子语法随 Loon 版本演进，导入器必须**逐行容错**：认不出的行跳过并计数告警，不整表失败
  （与仓库现有转换器「不支持就 warn 跳过」的风格一致）。

**Quantumult X**：

```ini
[rewrite_local]
^https://ad\.example\.com/ url reject-200
^https://api\.example\.com/ url request-header (\r\n)User-Agent:.+(\r\n) request-header $1User-Agent: X$2
^https://api\.example\.com/ url response-body old response-body new
[mitm]
hostname = *.example.com
```

- 形式：`正则 url <动作> ...`，动作含 reject 家族、`request-header`、`response-header`、
  `request-body`、`response-body`、`echo-response`（本地应答）等；header/body 改写用
  「匹配正则 + 替换模板」成对出现，与 Surge 的键值式不同，IR 需能表达两种形态（§5.4）。

**规则层（非重写段）**：`USER-AGENT,<通配>,<策略>`、`URL-REGEX,<正则>,<策略>` 是 Surge/Loon 的
**分流规则**，不是重写；它们要求引擎先看到 HTTP 请求头/URL。轻羽现状是生成侧过滤掉
（mihomo 不支持）。MITM 层落地后，这两类规则可在 MITM 层预判，但「预判结果如何影响 mihomo 的策略选择」
需要回注通道（如按预判结果改写上游目标或维护本地直连/代理表），复杂度高于重写本身，放 P2 评估、P3 实现。

### 5.2 支持范围清单与分期

| 能力 | 来源语法 | 分期 | 备注 |
| --- | --- | --- | --- |
| MITM 白名单（通配、排除项） | 三家 `[MITM] hostname` | P1 | 默认空；不支持裸 `*`（见 §6） |
| URL Rewrite `header`（透明改写） | Surge | P1 | 只允许 http/https/ws/wss 目标 |
| URL Rewrite `302/307` | Surge | P1 | 捕获组 `$1..$9` |
| reject / reject-200 / reject-tinygif / reject-dict / reject-array | 三家 | P1 | 本地应答，不出网；响应头补 `Content-Type`/`Content-Length` |
| Header Rewrite（请求/响应头增删改） | Surge `[Header Rewrite]`、Loon `request-header` 等 | P1 | 键值式；QX 正则式 P2 |
| Body Rewrite（响应体正则替换） | Surge `[Body Rewrite]`、Loon/QX `response-body` | P2 | 需解压 gzip/br、改 `Content-Length`、去掉 ETag；体积上限见 §7 |
| 请求体改写 | Loon/QX `request-body` | P2 | 同上；注意分块传输与 100-continue |
| Map Local / mock-response-body / echo-response | Surge / Loon / QX | P2 | 本地固定响应；文件型映射只允许 app 私有目录内路径，防路径穿越 |
| QX 正则式 header/body 改写 | QX | P2 | IR 表达见 §5.4 |
| `USER-AGENT` / `URL-REGEX` 分流预判 | Surge/Loon 规则层 | P2 评估 / P3 实现 | 需策略回注通道 |
| 透明模式解密（TUN/TPROXY 入口） | — | P3 | 见 §1.2 |
| HTTP/2 帧级重写、gRPC | — | P3 以后 | P1 靠 ALPN 降级 |
| 脚本（http-request/response） | 三家 `[Script]` | 附录评估 | 见 §8，不承诺 |

### 5.3 导入兼容原则

- 导入 Surge/Loon/QX 配置时，`[MITM] hostname` 汇入白名单但**默认不启用解密**，
  需用户在轻羽内二次确认开启（导入的模块可能带大范围通配，见 §6）。
- 重写规则导入后落到现有 `RewriteRule` 的扩展模型：现有字段 `action/pattern/value` 不够表达
  header 键值、body 正则对、mock 响应等，需要扩字段或加 `kind + payload`——这是后续实现单的
  filesTouched 范围，本文只指出缺口（维护者跟进，见 §9）。
- 每条导入规则保留来源标注（Surge/Loon/QX + 原文行），UI 可逐条开关；正则编译失败的行导入时即标红，
  不等运行时。

### 5.4 内部 IR（建议）

```text
RewriteRuleIR {
  id, enabled, source (surge|loon|qx|manual), rawLine
  match: { urlRegex, methods? , hostGlob? }
  action:
    | Reject(kind: 404|200|tinygif|dict|array)
    | Redirect(status: 302|307, template)
    | TransparentRewrite(template)
    | HeaderOp(scope: request|response, op: set|add|delete, name, valueTemplate)
    | HeaderRegex(scope, pattern, template)        // QX 式
    | BodyRegex(scope: request|response, pattern, template, contentTypeGate?)
    | MockResponse(status, headers, bodyBytes|fileRef)
}
```

执行顺序：同一请求按规则列表顺序，`Reject/Redirect/MockResponse` 命中即短路返回；
`TransparentRewrite` 只取第一条命中（Surge 语义）；Header/Body 类可叠加。
响应侧规则在拿到上游响应后按序执行。所有正则预编译并设超时/回溯保护（RE2 语义优先，
Go `regexp` 本就是 RE2，天然免疫灾难性回溯；但社区规则常用环视等 PCRE 特性，
导入时编译失败要明确告警——这是 Go 侧方案的已知兼容代价，须在导入 UI 写明）。

## 6. 安全要求（硬性）

1. **默认关闭**：MITM 总开关默认关；开启需走一次说明页（解密范围、证书安装、风险）并显式确认。
2. **仅白名单主机解密**：白名单为空不解密；**拒绝裸 `*` / `*.*`**；通配只允许 `*.example.com` 形态；
   导入的大范围通配要二次确认并在列表里高亮。
3. **敏感主机默认排除建议**：内置建议排除清单（如银行、支付、密码管理器类域名后缀）在 UI 提示，
   用户可改；排除项优先级高于白名单（`-host` 语义）。
4. **私钥不出设备**：见 §3.2；日志、诊断包、远程快照一律不得包含私钥、解密后的请求/响应体、
   Authorization/Cookie 头值——诊断导出沿用现有脱敏层并新增 MITM 字段的脱敏断言。
5. **监听面最小化**：只绑回环；局域网监听若做，必须口令 + 单独开关 + 通知栏常驻提示。
6. **失败即透传、不降级安全**：上游证书校验失败时断开并记录，绝不「忽略校验继续」；
   叶子签发失败、重写引擎异常时透传原始流量或断开，不返回伪造的成功响应（reject 家族除外，那是用户规则）。
7. **可审计**：设置页常驻显示「解密已开启 · 白名单 N 个主机 · CA 指纹」，通知栏在解密开启时有标识；
   提供一键关闭并清空叶子缓存。
8. **不做 pin 绕过、不做流量外发**：解密内容只在本机内存处理；任何「云端规则/云端脚本」执行都不在范围内。

## 7. 性能与电量

- **只为白名单付费**：非白名单透传是字节拷贝，增量成本约等于多一次本机回环转发；
  白名单连接多一次 TLS 终止 + 一次上游 TLS，握手成本靠叶子证书缓存与上游连接复用摊薄。
- **Body 改写才缓冲**：无 body 规则命中的响应流式转发；命中 body 规则时才全量缓冲，
  并设上限（建议 2 MiB，超限放弃改写、原样转发并计数告警），避免大文件/视频流被拖进内存。
- **解压按需**：仅当 body 规则可能命中且 `Content-Encoding` 为 gzip/br 时解压；
  改写后可不重新压缩（去掉 `Content-Encoding`、改 `Content-Length`），以 CPU 换带宽，局域网/本机场景可接受。
- **正则成本**：规则预编译；每请求先用主机名/URL 前缀做粗筛再跑正则；
  规则数上千的模块要做索引（如按 host 分桶），否则每请求全表扫描会明显耗电。
- **电量**：MITM 监听随 VPN/内核生命周期启停，不单独保活；无连接时零唤醒。
  真机功耗与发热须在 P1 实现单里实测后写回本文档的后续版本，本文不给估算数字冒充实测。

## 8. 附录：脚本引擎可行性（只评估，不承诺）

| 候选 | 形态 | 许可证 | 评估 |
| --- | --- | --- | --- |
| QuickJS | C 库，JNI 嵌入 | MIT（引入前复核） | 体积小、启动快；Surge/Loon 脚本 API（`$request/$response/$done/$httpClient` 等）需自研兼容层；沙箱要靠宿主约束（无文件/网络直通，`$httpClient` 走受控通道） |
| goja | 纯 Go JS 引擎 | MIT（引入前复核） | 与 Go 侧同进程最顺；ES 兼容与性能弱于 QuickJS；社区脚本常用语法需逐项验 |
| Rhino / GraalJS | JVM | MPL-2.0 / UPL（引入前复核） | 体积与启动成本不适合移动端常驻 |

共同前置条件（缺一不可）：脚本默认关、逐脚本授权、执行超时（如 5 秒）与内存上限、
无文件系统与任意网络访问、脚本来源标注与更新走现有订阅式校验。
结论：P1/P2 不做；待重写 IR 与 MITM 数据面稳定后，优先评估 goja（同进程）与 QuickJS（兼容性）二选一，
单独立项调研脚本 API 兼容矩阵。

## 9. 需要维护者跟进（本文范围外）

- `RewriteRule` 模型扩展（§5.3）与导入器汇入白名单的落点文件，需在实现单里划 filesTouched。
- `RootOptions.pinBypass` 的文案/去留（§1.3）：建议改名为「证书固定失败时透传」或标注未实现。
- 系统 CA 安装的 Root 执行通道（Magisk 模块打包 vs 运行时 bind）与 RES-18 的 APEX 方案合并排期。
- 商店合规文案与隐私政策中 MITM 相关段落（§4、§6）。
- 本文档结论若被采纳，建议在 `docs/ARCHITECTURE.md` §9 的「只保存配置」清单旁加一行指向本文（该文件不在本单白名单内）。

## 参考

- Surge 官方手册 URL Rewrite：https://manual.nssurge.com/http/url-rewrite.html
- Surge 官方指引《理解 Surge 原理》（MITM 流程、REJECT-TINYGIF 语义）：https://manual.nssurge.com/book/understanding-surge/en/
- elazarl/goproxy（BSD-3-Clause）：https://github.com/elazarl/goproxy
- adamfisk/LittleProxy（Apache-2.0）：https://github.com/adamfisk/LittleProxy
- 仓库内：`docs/intel/2026-12-28-v040-wiring-blueprint.md`（RES-18，APEX CA）、
  `docs/intel/2026-12-28-store-compliance-and-licenses.md`（许可证与商店合规）、`docs/ARCHITECTURE.md`（现状锚点）
