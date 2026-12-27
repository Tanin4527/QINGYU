# 轻羽 · 第三轮硬核深挖（安全攻击面 / 传输层细节 / 规则与 QuickJS / 性能调优）

> 审计对象：`projects/qingyu/android/`（HEAD `dc27a1a`，`versionName 0.3.6` / `versionCode 14`，`minSdk 26` / `targetSdk 35`，Kotlin 2.0.21 + Compose，内核 `MetaCubeX/mihomo v1.19.36`）
> 审计日期：2026-12-27 · **只读审计，没有改动 `projects/qingyu/android/` 任何一行**
> 引用约定：代码行号一律相对 `projects/qingyu/android/app/src/main/`（如 `java/cc/tanin/qingyu/core/engine/MihomoEngine.kt:610` 简写为 `core/engine/MihomoEngine.kt:610`，路径前缀 `java/cc/tanin/qingyu/` 省略）；中继代码相对 `projects/qingyu/relay/`。
> 与 R1/R2 的关系：R1（`OPEN-SOURCE-BENCHMARK.md`）讲架构与能力差距，R2（`OPEN-SOURCE-ISSUES-DEEPDIVE.md`）讲真实 Issue 与逐行 bug；本轮只讲 **R1/R2 没讲透的四块前沿**：攻击面、协议字段级语义、`.mrs`/QuickJS、性能数字与验收清单。R2 已提过的问题用「同 R2」标注。
> 版本警惕：mihomo wiki 页面更新到 2026-08，个别新字段（`hysteria2.obfs: gecko`、`realm-opts`、`reality-opts.support-x25519mlkem768`、`xhttp-opts` 高级项）落地前请用 `grep` 对一遍 v1.19.36 源码；本轮已对 `v1.19.36` 的 `adapter/outbound/vless.go`、`config/config.go` 做了实证。

---

## 0. 最值得先修的 16 件事（一屏看完）

| # | 新发现 | 严重度 | 落点 | 一句话修法 |
| --- | --- | --- | --- | --- |
| 1 | **热更内核只验 ELF 魔数 + 体积，且可走第三方镜像/自定义 HTTP 镜像下载，下完直接 `su` 以 root 执行** → 镜像或中间人可换掉 `libmihomo.so` 拿下 root | **致命（提权 / 供应链）** | `core/engine/CoreUpdater.kt:128-148,332-351`、`core/net/UpdateChannels.kt:54-83`、`core/engine/MihomoEngine.kt:310-336` | 用 GitHub Release 的 `digest`（sha256）或硬编码的签名公钥验签，校验不过拒绝运行；镜像只能当传输层，不能当信任根 |
| 2 | **签名密钥 `keystore/qingyu-debug.p12` 提交在公开仓库里（密码 `android`）**，APK 更新又只校验体积、不校验签名 → 任何能换包的人都能签出「同签名」恶意更新，装上去直接继承已有 root 授权 | **致命（提权 / 供应链）** | `app/build.gradle.kts:11,36-45`、`core/net/UpdateManager.kt:757-763,816-885`、`android/keystore/qingyu-debug.p12`（`git ls-files` 已确认入库） | 立刻换签名密钥并移除仓库里的 p12；客户端安装前用 `PackageManager.getPackageArchiveInfo(...SIGNING_CERTIFICATES)` 比对内置证书 SHA-256；下载完校验 Release 声明的 sha256 |
| 3 | **任意 App / 网页可用 `qingyu://import?url=https://…` 或 `ACTION_VIEW content://… text/*` 让轻羽静默导入并「立即启用」攻击者配置（下次连接即生效）**；`qingyu://on` 其实是 toggle（已连接会被断开） | **严重（配置注入 / 断网）** | `AndroidManifest.xml:41-83`、`MainActivity.kt:81-89,111-170`、`ui/QingyuViewModel.kt:1819,1827-1843,1850-1905` | 所有改变状态 / 导入的深链弹确认框（显示 host + 差异摘要）；导入后进「待启用」不自动 activate；`on` 改成幂等；去掉 `text/*` 兜底 |
| 4 | **本地控制器 CORS 是 mihomo 默认的 `allow-origins: ['*']` + `allow-private-network: true`**；secret 虽为 48 位 hex，但 `allowBackup=false` 在 Android 12+ 仍可能被 D2D 复制（缺 `dataExtractionRules`） | **严重** | `core/engine/MihomoEngine.kt:610-611,532-544`、`AndroidManifest.xml:28-37`、mihomo 默认 `external-controller-cors` | 运行时注入 `external-controller-cors: {allow-origins: [], allow-private-network: false}`；manifest 加 `android:dataExtractionRules` 全排除；加「重置控制器 secret」 |
| 5 | **自定义 YAML 可注入 `listeners`（0.0.0.0 无认证代理 / 自建服务端）、`external-doh-server`（免 secret）、`external-ui-url`（远程拉 zip 落盘）、`authentication`、`proxies/rule-providers` 无 `size-limit` 的 SSRF/YAML 炸弹**——`stripManagedTopLevel` 只剥了 13 个键 | **严重（SSRF / 局域网暴露 / 内存炸弹）** | `core/engine/MihomoEngine.kt:726-731`、`core/loon/YamlExporter.kt:320-334` | 把 `listeners / external-doh-server / external-ui* / tunnels / authentication / skip-auth-prefixes / lan-allowed-ips / lan-disallowed-ips / interface-name / routing-mark / geox-url(未配置时) / sniffer 之外的 inbound` 一并纳入托管剥离；对导入 YAML 改「白名单键」并限制大小 / 锚点深度；provider 统一加 `size-limit` + 禁内网 URL |
| 6 | **VLESS / VMess 经 URI 导入后导出写的是 `sni:`，而 mihomo 的 VMess/VLESS 只认 `servername:`** → URI 导入的 VLESS+Reality / WS-TLS 节点 SNI 被静默忽略（回落到 server 地址），域名≠IP 时直接握手失败 | **严重（协议不可用）** | `core/loon/UriParser.kt:236`、`core/loon/YamlExporter.kt:107`；对照 `LoonConfConverter.kt:1430`（写对了）与 v1.19.36 `vless.go` 的 `ServerName string \`proxy:"servername,omitempty"\`` | `proxyEntryLines()` 按协议分写：vmess/vless → `servername:`；trojan/anytls → `sni:`；hysteria2 → `sni:` |
| 7 | **TUIC v5 / AnyTLS / Mieru / HTTPUpgrade / XHTTP 全线缺口**：URI 直接拒收，Loon 转换多数拒收，Clash YAML 经万能解析器再导出还会把 `xhttp/httpupgrade` 静默降成 `tcp` | **严重（全协议目标受阻）** | `core/loon/UriParser.kt:68-74`、`core/loon/LoonConfConverter.kt:1221-1223,1476,1511-1538,1691-1698`、`core/parser/UniversalResourceParser.kt:102,578`、`core/loon/YamlExporter.kt:121-135` | 见 §2.4 的字段表逐项补齐；至少先修 AnyTLS 写 `reality-opts`（mihomo 明确不支持）与 Clash 往返降级 |
| 8 | **IPv6 设置自相矛盾**：`general.ipMode` 默认 `dual`，但导出 `ipv6:` 取的是 `options["ipv6"]`（默认 `false`）→ 界面显示「双栈」，内核却是 `ipv6: false` + `dns.ipv6: false` | **严重（IPv6 不通 / 误判）** | `core/loon/YamlExporter.kt:157,176,218`、`core/model/Defaults.kt:281`、`core/model/Models.kt:396,478` | 以 `general.ipMode` 为唯一真相派生 `ipv6` 与 `dns.ipv6`；Root tun 同步补 `inet6-address` |
| 9 | **Root 守护每 10 秒跑一次 `dumpsys activity services`（主循环里 2 处）**，再叠加 App 侧 2 秒轮询 `/connections` 不看息屏 → 后台耗电大头 | **严重（续航）** | `res/raw/qingyu_remote_daemon.sh:237-240,432-440`、`core/engine/MihomoEngine.kt:400-425` | 守护改用 `pidof cc.tanin.qingyu`；App 侧息屏把 `/connections` 降到 15–30 s 并断 `/traffic` 流（同 R2 R-1） |
| 10 | **Loon 的 `Hysteria`（v1）被当成 `hysteria2` 导出**（R1 提过）；并且 hy2 的 `obfs: gecko`、`up/down`（URI 路径）、`realm-opts` 都不支持，`NodeItem.bandwidthUp/Down` 是死字段 | **严重（协议语义错）** | `core/loon/LoonConfConverter.kt:1476-1509`、`core/loon/UriParser.kt:143-156`、`core/loon/YamlExporter.kt:93-99,115-120`、`core/model/Models.kt:115-116` | 拆出 `hysteria`（mihomo `type: hysteria`，`auth-str`/`up`/`down`/`protocol`/`obfs`）；hy2 补 `up/down/gecko/bbr-profile` |
| 11 | **Clash YAML → 万能解析器 → YAML 往返是有损的**：只抽了 20 来个字段，`alpn` 列表写法直接丢（`continue`），`ws-opts.max-early-data` / `xhttp-opts` / `http-opts` / `h2-opts` / `ech-opts` / `packet-encoding` / `encryption` / `smux` / `tfo` / `up/down` 全丢；`network: http/h2` 导出时没有 `*-opts` | **严重（导入即坏）** | `core/parser/UniversalResourceParser.kt:480-483,547-590`、`core/loon/YamlExporter.kt:121-135` | 节点模型补齐字段；解析器对非 ws/grpc 传输别硬映射成 `tcp`；或导入 Clash YAML 时保留原始 proxy 块直通 |
| 12 | **sniffer 注入缺 QUIC、缺 `override-destination` 显式值、缺 `skip-domain` 默认表（Mijia Cloud / Apple 推送 / 局域网）**；`parse-pure-ip: true` 对纯 IP 流量全量嗅探 | **体验（微信推送 / IoT / 投屏偶发问题）** | `core/engine/MihomoEngine.kt:651-661` | 补齐 §3.1 的 sniffer 配方；按 `override-destination: false` 起步（只辅助匹配不改目标） |
| 13 | **`.mrs` 完全不支持**：规则集一律导出成 `type: http + behavior: classical + yaml`，无 `format: mrs`、无 `size-limit` → 大规则集占内存、首次解析慢 | **体验（内存）** | `core/loon/YamlExporter.kt:320-334` | 内置 `meta-rules-dat` 的 mrs 到家目录；规则集支持 `format: mrs`（domain/ipcidr）+ `size-limit` + `path-in-bundle` |
| 14 | **远程守护把 `DEVICE_TOKEN` 放在 curl/wget 命令行里**（`-H "Authorization: Bearer …"`），`ps`/`/proc/*/cmdline` 可见；中继 URL 允许 `http://`（守护 curl 不受 NSC 约束，明文发 token） | **中（凭据泄露面）** | `res/raw/qingyu_remote_daemon.sh:141-145,197-213`、`core/remote/RootDaemonInstaller.kt:74`、`ui/QingyuViewModel.kt:1669` | 用 `curl -K <600 的配置文件>`；Relay URL 强制 `https://`（或强警告） |
| 15 | **AnyTLS 转换写 `reality-opts`（mihomo 明确不支持 AnyTLS+Reality）、说 `idle-session-timeout` 无对应（其实支持）** | **细节（但会让节点报错/被忽略）** | `core/loon/LoonConfConverter.kt:1526-1537` | 删掉 anytls 的 reality 块并给警告；补 `idle-session-check-interval/idle-session-timeout/min-idle-session` |
| 16 | **mihomo 配置没设任何性能/省电项**：`GOMEMLIMIT`/`GOGC`（子进程环境）、`unified-delay`、`tcp-concurrent`、`geodata-loader`、`find-process-mode`、`stack: mixed`（官方默认/推荐 `mips`） | **体验（内存 / 速度 / 电量）** | `core/engine/MihomoEngine.kt:293-336,610-650` | 照 §4 的配方表注入；root 路径要在 `run.sh` 里 `export GOMEMLIMIT=… GOGC=…` |

> 额外提醒（不是新发现但常被忽略）：**这里没有做「MITM 运行时」**——`RootManager.kt` 里的 CA 挂载 / TPROXY 全部是「计划文本」（`:140-173`），`rootOpts.mitm` / `sysCa` 没有任何执行代码。所以目前不存在「轻羽正在解密 HTTPS」的真实风险；下面 §1.5 是给 0.4.0/0.5.0 真要做之前的**安全设计前置条件**。

---

## 1. 安全与隐私审计（客户端 + 控制器 + MITM + 中继）

### 1.1 更新通道 / 供应链（最高优先级）

**现状证据链：**

1. `MihomoEngine.start()` 先挑候选二进制：热更内核 `filesDir/mihomo/core/mihomo`（`CoreUpdater.hasValidHotCore`）优先于 APK 内置 `libmihomo.so`（`core/engine/MihomoEngine.kt:162-171`）。
2. `hasValidHotCore()` 的「有效」= 文件存在 + `length >= 1 MiB` + 前 4 字节是 `\x7FELF`（`core/engine/CoreUpdater.kt:128-148`）。
3. `downloadAndInstall()` 从 `release.downloadUrl` 流式下载 `.gz` → 解压 → 同样只校验 ELF 魔数 + 体积 → `chmod 755` → 原子替换（`CoreUpdater.kt:276-377`）。**没有签名、没有与任何可信来源比对的 SHA-256**（`sha256()` 只在安装后写进 `meta.json` 当记录，`:353-363`）。
4. 下载 URL 恒为 `https://github.com/MetaCubeX/mihomo/releases/download/<tag>/<asset>`（`CoreUpdater.kt:191`），但 `CoreUpdater` 的 OkHttpClient 没有走任何自定义路由，**它不经过 `UpdateChannels` 镜像**（`CoreUpdater.kt:94-102`）；镜像只在 APK 更新（`UpdateManager`）里用。不过：
   - `UpdateManager` 的镜像前缀来自 `UpdateMirrors.BUILTIN`（5 个第三方 GitHub 代理，`gh-proxy.org / gh-proxy.com / hk.gh-proxy.com / cdn.gh-proxy.com / ghproxy.net`，`core/net/UpdateChannels.kt:39-45`）+ 用户自定义镜像（`normalizePrefix` 允许 `http://`，`:54-68`）。
   - `fetchLatestRelease()` / `downloadApk()` 会按 `UpdateRoutePlanner` 依次尝试「本机代理 → 镜像 → 直连」（`UpdateChannels.kt:169-187`）。**镜像拿到的是被代理的 GitHub 响应体**——它有能力返回任意字节。
5. 热更内核的启动方式是 `su -c sh run.sh`，脚本里 `libmihomo.so -d … -f … &`（`MihomoEngine.kt:310-336`）——**root 权限执行任意 ELF**。
6. APK 更新：`downloadApk()` 只校验下载字节数 == `asset.size`（`UpdateManager.kt:757-763,876-885`），`installViaSystem` 把 `cacheDir/updates/<name>.apk` 通过 `FileProvider` 交给系统安装器（`:923-950`），`installViaRoot` 直接 `su -c pm install -r "<path>"`（`:963-990`）。系统安装器会校验「与已安装包签名一致」，**但签名的私钥就在公开仓库**：
   - `android/keystore/qingyu-debug.p12` 被 git 跟踪（`git ls-files` 实查）；`app/build.gradle.kts:11` 指向它，`:36-45` 写死 `storePassword = "android"`、`keyAlias = "androiddebugkey"`、`keyPassword = "android"`；仓库 `Tanin4527/QINGYU` 是 public。
   - 结论：**任何拿到仓库的人都能产出「与轻羽同签名」的 APK**；只要镜像/自定义 HTTP 镜像/中间人把更新包换掉，系统安装器会放行（同签名、版本号更大即可覆盖安装），覆盖后以原 UID 运行——**Android 上 KernelSU/Magisk 的 root 授权是按 UID/包名记住的，新包直接继承 root**。

**修法（0.3.7 必做，属于「安全就是功能」类）：**

| 步骤 | 做法 | 参考 |
| --- | --- | --- |
| A. 验签（内核） | ① 从 GitHub Releases API（`https://api.github.com/repos/MetaCubeX/mihomo/releases/tags/<tag>`，或 Release 页面内嵌的 `sha256:` 摘要）拿 `assets[].digest`（GitHub 自 2025 起提供的 `sha256:…` 字段）；直连/本机代理拿不到时，退而用 **内置公钥签名清单**（你自己发布一个 `sha256sums.ed25519` 到 QINGYU Release），`CoreUpdater` 只认签名清单里的哈希；② 校验不过直接 `error`，**不装、不跑**；③ `hasValidHotCore()` 从「ELF 魔数」升级为「ELF + sha256 在 meta 里 + meta 有签名」（至少记录期望哈希并在启动前复算） | `CoreUpdater.kt:332-351`、`MihomoEngine.kt:162-171` |
| B. 验签（APK） | 下载完成后 `PackageManager.getPackageArchiveInfo(file, GET_SIGNING_CERTIFICATES)` 取签名证书 DER 的 SHA-256，与 `BuildConfig.EXPECTED_SIGNER_SHA256` 比对，不一致删包并报警；只有验过的包才允许 `installViaSystem/Root` | `UpdateManager.kt:910-990` |
| C. 换签名密钥 | 在本地/CI secrets 生成新 keystore，**从仓库删除 `keystore/qingyu-debug.p12` 并把 `build.gradle.kts` 改成从环境变量/`local.properties`/CI secret 读取**；旧包用户需要「卸载重装」一次（写进 Release 说明 + 更新器检测到签名不一致时引导卸载）。在此之前至少把仓库私有化或把 p12 移走 | `app/build.gradle.kts:11,36-45`、`.github/workflows/build-apk.yml` |
| D. 传输层收紧 | 自定义镜像默认只允许 `https://`（`normalizePrefix` 的 `http` 分支给红色警告或不放行）；下载走镜像时**必须**用 A/B 的摘要验证兜底（镜像只加速，不建立信任） | `UpdateChannels.kt:54-68` |
| E. 更新通道文案 | 在「软件更新 → 下载通道」写明「镜像只负责加速，更新包仍会校验官方摘要/签名」 | — |

> 同类问题也适用于 `CoreUpdater` 的 **发行标签发现**：`releases/latest` 的 302 `Location` 若被中间人改写，指向旧版本 → 降级攻击（downgrade）。修法：`fetchLatest` 拿到的 tag 必须大于当前安装的版本号才允许提示更新（语义化版本比较），并显示现版本 vs 新版本。

### 1.2 本地控制器 / 端口 / CORS / CSRF

**事实（mihomo 侧，已核对官方文档与 v1.19.36 默认配置）：**
- `external-controller: 127.0.0.1:9090`、`secret: <48 hex>`、`mixed-port: 7890` 均写死在运行时注入段（`core/engine/MihomoEngine.kt:610-612`）；secret 首次用 `SecureRandom` 24 字节生成存 `filesDir/mihomo/controller.secret`（`:532-544`）。
- 轻羽没有写 `external-controller-cors`，因此用 mihomo 默认：`allow-origins: ['*']`、`allow-private-network: true`（`docs/config.yaml`、`wiki.metacubex.one/config/general/`）。这意味着任意网页的跨域 `fetch/OPTIONS` 都能打到 `127.0.0.1:9090`，且预检会被放行——**唯一门锁就是 secret**。
- 浏览器侧：Chrome 126–141 对「公网页面 → 127.0.0.1」不做拦截（PNA 预检从未真正强制）；Chrome 142 起改为 **Local Network Access 权限弹窗**（用户点允许后仍可访问）。手机上的国产浏览器 / WebView 未必有这层弹窗（`developer.chrome.com/blog/local-network-access`、`groups.google.com/a/chromium.org/g/blink-dev/c/cwu_RUmBpzY`）。
- 所以威胁模型是：**恶意网页 / 恶意 App 打 `127.0.0.1:9090`**。没有 secret 时拿不到 `/proxies`、`/configs`；但可以拿它做端口探测、触发 401 日志；若 secret 泄漏（截图 / 日志 / D2D 备份 / root App 读私有目录 / 用户把 secret 发群），则攻击者可切节点、改规则（`PUT /configs` 加载工作目录内任意 YAML）、关代理、读 `/connections` 里访问过的域名。
- 另一个更贴近现实的攻击面：**`mixed-port: 7890` 没有 `authentication`**。任何本机 App（不用 root）都可以把 `127.0.0.1:7890` 当免费代理用，绕过「分应用绕过」和规则的可见性；开 `allow-lan` 时更会 `bind-address: "*"`（`MihomoEngine.kt:614-615`），同一 Wi-Fi 下任何人可用（同 R2 C-19），并且能借它访问你手机能访问的内网。
- `stripManagedTopLevel()`（`MihomoEngine.kt:726-731`）剥掉的顶层键只有：`tun, external-controller, secret, mixed-port, allow-lan, bind-address, tproxy-port, port, socks-port, redir-port, external-controller-tls, external-controller-unix, external-controller-pipe, sniffer`。**没剥**的入站/控制类键（mihomo 官方配置都有）：
  - `listeners:` —— 可在 `0.0.0.0:1080` 起无认证 socks/http/mixed 入站（官方 docs 明确警告），甚至起 `shadowsocks/vmess/vless/trojan/hysteria2` 服务端入站；
  - `external-doh-server:` —— 官方原文「该URL不会验证secret」；
  - `external-ui:` / `external-ui-url:` / `external-ui-name:` —— `external-ui-url` 会让内核自己下载 zip 到工作目录；
  - `authentication:` / `skip-auth-prefixes:` / `lan-allowed-ips:` / `lan-disallowed-ips:` —— 可改本机代理鉴权或开放局域网；
  - `tunnels:`、`interface-name:`、`routing-mark:`、`hosts:`（已有 hosts 会与 UI hostmap 叠加）、`geox-url:`（仅当 UI 里没填 geo 覆写时不会被剥，`:559-561`）、`experimental:`；
  - `profile:`（`store-selected/store-fake-ip`）。
- `proxy-providers` / `rule-providers`（任意导入 YAML 可带）：
  - `url` 由内核（root 模式下是 **root 进程**）去拉，支持 `http://`（内核不受 Android NSC 限制）→ **SSRF 打路由器 `http://192.168.1.1/...`、打本机 `127.0.0.1:9090`（无 secret 只能拿到 401）**，也能从外网拉攻击者的大文件；
  - `path` 受 `HomeDir` 限制（官方：「由于安全问题，此路径将限制只允许在 HomeDir」），所以**不能**借 `path: ../../` 任意写文件 ✓（`wiki.metacubex.one/config/proxy-providers/`、`/config/rule-providers/`）；
  - `size-limit` 默认 0（不限）→ 大文件 / 解压炸弹类内存压力；`payload` 内联可带巨型 YAML 锚点（YAML bomb，`&a`/`<<` 合并可指数膨胀，官方语法页还特意演示了锚点合并 `<<: *p`，`:docs/handbook/syntax/`）→ 轻羽 `CustomYaml.MAX_BYTES = 8 MB` 挡不住 8 MB 文本解析后的膨胀；
  - `override.override-expr`（yq 表达式）也是较大的解析面，需在导入时直接拒绝或仅信任模式。
- 控制器敏感端点（有 secret 即可用，属于「secret 泄漏后的爆炸半径」）：`PUT /configs?force=true {"path":"…"}`（工作目录内任意配置重载）、`POST /restart`、`POST /upgrade`、`POST /upgrade/geo`、`PATCH /configs`、`DELETE /connections`、`GET /debug/pprof`（`log-level: debug` 时）（`wiki.metacubex.one/api/`）。轻羽 `log-level: info`（`YamlExporter.kt:173`）所以 pprof 不可用 ✓。
- `external-controller` 只绑 `127.0.0.1`，即使 `allow-lan: true` 也不对外 ✓（本身没设绑定，外部控制器始终用 127.0.0.1 字面量）。

**修法清单（按性价比）：**

1. 运行时注入控制器安全段（`buildRuntimeYaml` 的控制器块后）：
   ```yaml
   external-controller-cors:
     allow-origins: []
     allow-private-network: false
   ```
   （`allow-origins: []` 表示非浏览器工具照常，网页 fetch 拿不到 CORS 响应；mihomo 仍会处理无 origin 的请求。）
2. 开 `allow-lan` 时强制加鉴权并只放白名单网段：
   ```yaml
   authentication: ["qingyu:<随机 16 位>"]
   skip-auth-prefixes: ["127.0.0.1/8", "::1/128"]
   ```
   并在界面明示「已为局域网共享启用随机账号密码：qingyu / xxxx」（或至少随机密码），`lan-disallowed-ips: []` 保持默认。
3. `stripManagedTopLevel` 托管集合扩容（见 §0#5 列表），并且**对导入 YAML 做键白名单 + 禁止 `listeners/external-*/tunnels/authentication/geox-url`**；导入体积上限对 text 和「解析后」都限；加一项「自定义 YAML 预检」：出现 `listeners`、`external-doh-server`、`external-ui`、`proxy-providers` 指向私网地址时，在启动前防呆弹窗里标红提示。
4. secret 轮换：设置页「重置本地控制器密钥」（删 `controller.secret` 后重启内核即可，`:532-544` 会重新生成）。
5. `dataExtractionRules`：新建 `res/xml/data_extraction_rules.xml`，cloud-backup 与 device-transfer 都 exclude 全部 domain（对照 Android 官方 Android 12 行为变更 + `developer.android.com/guide/topics/manifest/application-element#allowbackup` 的说明：部分厂商上 `allowBackup=false` 无法禁止 D2D）。
6. 端口最小化选项：非「外部浏览器配代理」用途时允许关闭 `mixed-port`（或改随机端口 + 写进界面复制按钮），减少本机 App 滥用 7890 的价值。

### 1.3 深链 / 导出组件 / 文件 / 剪贴板 / 日志脱敏

| 项 | 现状 | 证据 | 评级 |
| --- | --- | --- | --- |
| `MainActivity` `exported=true` + `qingyu://` + `content:// *.yaml/.yml/.conf` + `file:// *.yaml/.yml/.conf` + `application/x-yaml`… + 无 App Links 校验 | 任何 App / 浏览器 / 二维码都能打 | `AndroidManifest.xml:41-83` | 高 |
| `qingyu://off` 直接断开 | 无确认（同 R2 C-2） | `MainActivity.kt:128-132` | 高 |
| `qingyu://on` 走 `toggleConnect()` → **已连接时会断开** | 网页里的「打开轻羽」反而可能断网 | `MainActivity.kt:124-127,81-89` | 高 |
| `qingyu://mode?v=direct/global` 直接改模式（无校验，未知值 `setMode` 里再兜底） | 网页可把代理切直连 | `MainActivity.kt:133`、`QingyuViewModel.kt:668` | 高 |
| `qingyu://import?url=…&name=…` → `importConfigFromUrl` → `saveCustomYaml` → `ProfileManager.importText` + `activate` + `useCustomYaml=true` | **静默导入并立即启用攻击者配置**（可内置 `proxy-providers`、规则、DNS、`listeners` 等）；不弹确认 | `MainActivity.kt:134-145`、`ViewModel.kt:1819,1850-1905` | **严重** |
| `ACTION_VIEW` 给任意 `content://` 且 MIME `text/*` 就当作配置导入并激活；`file://` 也收（`pathPattern` 只匹配 `.yaml/.yml/.conf`，但代码 `:158` 还额外接受 `.txt`） | 任意 App 送一个 `text/plain` 就触发 | `MainActivity.kt:113-119,156-170`、`ViewModel.kt:1827-1843` | 高 |
| `qingyu://node?id=…` 直接切节点；`qingyu://update` 触发全部订阅刷新 | 消耗流量、切换策略 | `MainActivity.kt:146-150` | 中 |
| 冷启动深链竞态（同 R2 C-3） | DataStore 未读完时处理深链 | `MainActivity.kt:72`、`ViewModel.kt:296-303` | 严重（已在 R2） |
| `FileProvider`：`exported=false`，只暴露 `cacheDir/updates/`，`grantUriPermissions=true` | 安全 ✓（配合 `sanitizeFileName` `UpdateManager.kt:906-910` 防路径穿越） | `AndroidManifest.xml:140-148`、`res/xml/file_paths.xml:3-5` | OK |
| `allowBackup=false` 但无 `dataExtractionRules` | Android 12+ 部分 OEM 仍会 D2D 迁移 DataStore（含 remoteDeviceToken、订阅 URL、节点密码、全部配置） | `AndroidManifest.xml:30` | 中（见 §1.2#5） |
| `BootReceiver` `exported=true`，但只处理系统保护的 `BOOT_COMPLETED/QUICKBOOT_POWERON` | 恶意 App 发不了受保护广播；显式 intent 即使到达也被 action 过滤 | `BootReceiver.kt:23-29`、`AndroidManifest.xml:174-182` | OK |
| `QingyuVpnService` / `QingyuRemoteService` `exported=false` | 外部 App 不能直接 start；Root 守护以 root 身份 `am start-foreground-service` 不受限 | `AndroidManifest.xml:150-171` | OK |
| 剪贴板 | 把 MCP Key / 配置粘贴、日志复制（`DiagLogScreen.kt:107-119` 未脱敏，可能把含订阅 URL 的日志复制出去）；Android 10+ 后台读剪贴板受限 ✓ | `McpScreen.kt:253-266`、`RemoteControlScreen.kt:206,307`、`ImportYamlScreen.kt:465,578` | 细节 |
| 诊断日志脱敏 | `RemoteSanitizer` 规则覆盖 URL / Bearer / UUID / `password=|secret=|token=` / 24+ hex / 40+ base64（`RemoteSanitizer.kt:11-35`）；但 `ViewModel.kt:1625` 把 MCP Key 前 10 位 hex（`qy_mcp_` + 10 位）写进本地日志，**不满足 24+ hex 规则**，会随心跳日志上传到中继（MCP 目前只是占位，未接服务，风险低）；`ViewModel.kt:1512` 把完整订阅 URL 写进本地日志（仅本地，But「复制日志」会带出去） | `ViewModel.kt:1512,1625`、`DiagLogScreen.kt:107-119` | 中/细节 |
| 网络明文 | `network_security_config` 只放行 `127.0.0.1/localhost` ✓（`res/xml/network_security_config.xml:4-7`）；但 `Relay URL` 允许 `http://`（`RootDaemonInstaller.kt:74`、`ViewModel.kt:1669`），Root 守护的 curl **不遵守 NSC** → token 明文外发 | 同 §0#14 | 中 |

**深链修法建议（最小改动版）：**
- `handleDeepLink()` 不再直接执行，而是把动作丢进 `viewModel.pendingDeepLink(action)`，由 `QingyuRoot` 的确认弹窗展示：「来自外部的请求：导入并启用配置 `https://…`（host）— 确定 / 取消」。`qingyu://on` 改为 `connectIfNotConnected()`（幂等），`qingyu://off` 必须确认。
- 导入流程 `saveCustomYaml(..., autoActivate=false)`：深链/外部文件导入一律进「未启用档案」，用户在应用内点「启用」才 `activate`。
- Manifest：去掉 `text/*` 兜底（只保留 yaml MIME + 扩展名 pathPattern），并考虑把 `qingyu://` 的 intent-filter 只保留给应用内快捷指令（Loon 风格的 `loon://switch` 也确有必要存在，但应带一次性 token 或至少确认）。
- 加 `android:autoVerify` 自有域名 App Links 不现实（无域名）→ 靠确认框 + 不自动启用就够。

### 1.4 远程中继 / 守护 / 白名单指令

- **中继（Cloudflare Worker + Durable Object）**：`constantTimeEqual` 恒时比较（`relay/worker/worker.js:766-793`）；device token 与 admin token 角色隔离（`authorize(headers, role, env)`）；`/mcp` 也是 `Authorization: Bearer <QINGYU_ADMIN_TOKEN>`（`:1300-1310`），CORS `*`（`:1194-1199`）但用 Bearer 不用 Cookie，跨站页面拿不到 token；`maskValue`/`redactText` 双层脱敏（`:190-245`）；命令白名单（`:60-73`）；请求体/快照/字符串长度都有限制（`:38-50`）。**总体评价：中继端写得比客户端还稳**。可改进：登录失败无速率限制（token 熵足够高，低优先级）；`/mcp` 返回 `WWW-Authenticate` 区分 401/403 的设计对暴力枚举略友好（低）。
- **指令白名单**（`core/remote/RemoteCommandExecutor.kt:50-76`）：10 类，全部结构化，无任意命令执行 ✓。注意 `test_delay` 的 `url` 来自中继（`:184`）——中继 admin 可让设备内核去请求任意 URL（SSRF 到内网/本机）；`select_proxy` 的 `group/node` 直接透传给控制器（`:158-177`）✓ 由内核校验。`close_connection` 的 `id` 经 `addPathSegment` 做了 URL 编码（`core/engine/MihomoApiClient.kt:271-278`）✓。
- **守护脚本**：
  - `remote.env` 600 ✓（`RootDaemonInstaller.kt:96-97`），脚本 755 ✓；脚本用 `. "$ENV_FILE"` source（`qingyu_remote_daemon.sh:83-91`）——文件只有 root 可写，可接受，但若将来放宽权限就是 root RCE，建议改成按行 `KEY=VALUE` 解析。
  - **token 在命令行**（`curl … -H "Authorization: Bearer $DEVICE_TOKEN" …`，`qingyu_remote_daemon.sh:141-145,197-213`）：`ps` 与 `/proc/<pid>/cmdline` 可见。Android 默认 `/proc` 对非 root 有限制，但任何 root 进程（以及其他 root 管理器）可见；修法是 `curl -K <600 的配置>`（config 文件里 `header = "Authorization: Bearer …"`）。
  - 日志脱敏 `log_tail()`（`:255-267`）只覆盖 5 行、规则比 `RemoteSanitizer` 少（无 `key=`、`Authorization:`、base64），且 `$_tail` 里含 `|` 时 JSON 转义没问题（sed 去掉了 `\` 与 `"`）✓。
  - `revive_app_service` 用 `am start-foreground-service`（`:247-251`）——由 root 直接拉起，绕过用户「关闭远程连接」开关的风险：`QingyuRemoteService` 自己会读 `remoteEnabled` 然后 `stopRemote()`（`QingyuRemoteService.kt:212-217`）✓ 兜住了。
  - 守护 `handle_root_commands` 的 `_body` 里 `$_msg`/`$_tail` 直接拼 JSON（`qingyu_remote_daemon.sh:384-391`），`log_tail` 已去引号反斜杠 ✓，但 `$_cid`（来自中继响应）未过滤引号 → 由中继 admin 控制，可接受。
- **App 远程服务的双通道智能心跳**（`SmartHttp.kt`、`QingyuRemoteService.kt:129-145,369-383`）：直连优先（`RelayDns.SafeDns` 过滤污染 IP + IPv4 优先 + DoH 回退 `https://223.5.5.5/dns-query`、`https://1.1.1.1/dns-query`），失败且 `127.0.0.1:7890` 可达时切本机代理 ✓。缺点：**走本机代理时把 `Authorization: Bearer <deviceToken>` 的头交给了 mihomo 的 `mixed-port`**（本机明文 HTTP），任何本机 App 若在同一时刻监听不到 7890 就无影响；mihomo 自己只把它转发到 HTTPS 中继 ✓。但注意本机代理是**无认证入口**（§1.2），若攻击者 App 抢占了 7890（内核没跑时 `LocalProxy.isListening` 会用 TCP 连接成功误判为「代理可用」，`SmartHttp.kt:29-37`）→ App 会把 device token 发给抢端口者。**这是「无认证 7890 + 自动切本机代理」叠加出的新风险**：`LocalProxy.isListening()` 只测端口通不通，不验证是不是自己的 mihomo。修法：先用 `GET http://127.0.0.1:9090/version`（带 secret）确认是自己的内核再走代理，或给 7890 设 `authentication` 后走 `Proxy-Authorization`。

### 1.5 Root MITM CA 安全设计（0.4.0/0.5.0 真要做的前置条件）

**现状**：全部是「计划文本」（`core/root/RootManager.kt:140-173`）；`RootOptions(mitm, sysCa, tproxy, pinBypass)` 只存布尔（`core/model/Models.kt:60-67`）；没有任何证书生成、CA 挂载、代理监听、CA 私钥存储代码。所以以下都是**给未来实现的红线**。

1. **Android 14 / 15 / 16 系统 CA 正确做法**（`RootManager.buildCaMountPlan()` 的现有文本**不够**）：
   - Android 14+ 系统根证书在只读 APEX：`/apex/com.android.conscrypt/cacerts`，`/apex` 以 **private propagation** 挂载，shell 命名空间里的 `mount --bind` 对 App **不可见**（HTTP Toolkit 实测：`httptoolkit.com/blog/android-14-install-system-ca-certificate/`；`httptoolkit.com/blog/android-14-breaks-system-certificate-installation/`）。
   - 可行方案只有两类：① **Magisk/KernelSU 模块在 `post-fs-data` 阶段**用 tmpfs 克隆 `/apex/com.android.conscrypt/cacerts` 再 bind 回（AdGuard `adguardcert` PR #45 的做法，且它特别说明必须放开机早期、且要 `chcon u:object_r:system_file:s0`、`chown root:root`、`chmod 644`）；② 运行时 `nsenter --mount=/proc/<zygote或app pid>/ns/mnt -- mount --bind …` 进每个进程命名空间（复杂、易崩、必须可一键回滚）。
   - `buildCaMountPlan` 目前把 `/system/etc/security/cacerts` 和 `/apex/...` 都直接 `mount --bind`，**在 Android 14+ 上对 App 无效**，且没有 `chcon` / SELinux 标签、没有 tmpfs、没有回滚脚本 → 将来照抄会「以为装上了其实没生效」。
2. **CA 私钥存储（ephemeral）**：
   - 每台设备首次生成独立 CA（RSA-2048/ECDSA P-256，有效期 7 天左右），私钥用 **Android Keystore 硬件支持的 AES-GCM 密钥加密后落盘**（或直接存 Keystore `KeyPair` 不可导出、用 JCA 签名需要 C 层…现实做法是「Keystore 包裹的加密文件」），**绝不写 `/data/adb/qingyu/ca/key.pem` 明文、绝不导出、绝不打进日志/远程快照**；
   - 断开连接 / 关闭 MITM / 卸载模块时删除私钥与 CA，关机前自动卸载 bind mount；「重置 CA」按钮一键轮换；
   - 只允许 `filesDir`（app 私有）存中间证书；`RootManager.defaultPinBypassPackages`（`:53-64`）只有 10 个国内银行/支付包名，**远远不够**。
3. **Pinning 绕过伦理 / 风险**：
   - 轻羽**不应该**承诺或实现「绕过 SSL Pinning」：Frida 式 hook / 改系统信任还不够，会触发 Play Integrity / 银行风控 / 金融 App 闪退，轻羽的用户是普通用户（老沫自己没有电脑）——一开就炸的问题别做。**做的应该是「默认不解密」+「按 App 白名单只解密你勾选的 App」**。
   - 默认排除表至少：支付宝/微信支付/云闪付/全部主流银行（现有 10 个以外加：中行 `com.chinamworld.bocmbci`、邮储 `com.yitong.mbank.psbc`、平安 `com.pingan.paces.ccms`、中信 `com.ecitic.bank.mobile`、民生 `cn.com.cmbc.newmbank`、兴业 `com.cib.cibmb`、光大 `com.cebbank.mobile.cemb`、华夏 `com.hxb.mobile.client`）、`com.google.android.gms`（Play 服务/Play Integrity）、`com.google.android.apps.nbu.files`? 、`com.android.vending`、政府/电子身份证 `cn.gov.tax`? （个税 `cn.gov.tax`）、`com.tencent.mm`（微信，现有 ✓）、`com.eg.android.AlipayGphone`（现有 ✓）、`com.unionpay`（现有 ✓）、`com.paypal.android.p2pmobile`、`com.coinbase.android` 等。
   - UI 上必须有**独立的高危确认页**：说明「开启后轻羽会看到你选中 App 的 HTTPS 明文（包括密码/聊天内容），仅在你明确知道自己在做什么时使用」，并显示当前生效的排除名单。
4. **防止 MITM 影响到局域网其他设备**：
   - MITM 只能在**本机回环入站**上工作：透明代理（TPROXY/REDIRECT）规则只挂在 `OUTPUT`（本机），**不要**在 `PREROUTING` 上把别的设备流量转给 MITM 端口；
   - 开 `allow-lan` 时强制要求 `authentication`（§1.2#2），且 MITM 的 HTTP 代理监听只能 `127.0.0.1`；
   - 系统 CA 挂载期间，若检测到另一个 VPN / 公司 MDM 证书存在，提示并禁止开启；
   - TPROXY 计划文本（`RootManager.kt:157-173`）也有现实问题：`iptables -t mangle -A OUTPUT -p tcp -j QINGYU_TPROXY` 缺「排除轻羽自身 UID / mihomo 自身 / 回环 `-o lo` / 保留地址」→ 会自环（同 R1 §6.2、R2 R-11 的教训）；且要配套 `ip rule`/`ip route` 清理（脚本里已有 `# 退出时` 注释但无实际清理函数）。

---

## 2. 协议传输层逐项审计（对照 mihomo v1.19.36 精确语义）

### 2.1 mihomo v1.19.36 精确字段速查（官方 wiki 实读，2026-12-27）

| 协议 / 传输 | mihomo 字段（v1.19.36） | 来源 |
| --- | --- | --- |
| TLS 通用 | `tls: true`、`sni`（trojan/anytls/hysteria2 等）/ **`servername`（VMess/VLESS 专属）**、`alpn: [...]`、`skip-cert-verify`、`name-cert-verify`、`fingerprint`（**完整证书** SHA-256 指纹，不是公钥）、`client-fingerprint`（uTLS，仅 VMess/VLESS/Trojan/AnyTLS）、`certificate`/`private-key`（mTLS）、`reality-opts.{public-key,short-id,support-x25519mlkem768}`、`ech-opts.{enable,config,query-server-name}`、`shadow-tls-opts.{version,password}`、`restls-opts`、`jls-opts`、`tlsmirror-opts`（仅 VMess） | `wiki.metacubex.one/config/proxies/tls/` |
| VLESS | `uuid`、`flow`（仅 `xtls-rprx-vision`）、`packet-encoding`（`packetaddr`/`xudp`）、`encryption`（VLESS Encryption，带 padding 参数）、`network: ws/http/h2/grpc/xhttp`、`servername`、`reality-opts`、`ech-opts`、`xhttp-opts`、`smux` | `wiki…/proxies/vless/`、`v1.19.36/adapter/outbound/vless.go` |
| VMess | `uuid`、`alterId`、`cipher`（`auto`/`none`/`zero`/`aes-128-gcm`/`chacha20-poly1305`）、`packet-encoding`、`global-padding`、`authenticated-length`、`servername`、`reality-opts`、`network: ws/http/h2/grpc/mkcp/mekya` | `wiki…/proxies/vmess/` |
| Trojan | `password`、`sni`、`alpn`、`client-fingerprint`、`reality-opts`、`ss-opts`、`network: ws/grpc`（**不支持 h2/http**） | `wiki…/proxies/trojan/` |
| 传输层 | `ws-opts.{path,headers,max-early-data,early-data-header-name,v2ray-http-upgrade,v2ray-http-upgrade-fast-open}`；`grpc-opts.{grpc-service-name,grpc-user-agent,ping-interval,max-connections,min-streams,max-streams}`；`h2-opts.{host[],path}`；`http-opts.{method,path[],headers}`；`xhttp-opts.{path,host,mode(auto/stream-one/stream-up/packet-up),headers,no-grpc-header,x-padding-*,uplink-http-method,session-*,seq-*,reuse-settings(XMUX),download-settings}`（**仅 VLESS**，默认仅 h2；h3 要 `alpn: [h3]`、http/1.1 要 `alpn: [http/1.1]`）；`mkcp-opts`（仅 VMess）；`mekya-opts`（仅 VMess） | `wiki…/proxies/transport/` |
| HTTPUpgrade | mihomo 没有独立 `network: httpupgrade`，等价写法是 `network: ws` + `ws-opts.v2ray-http-upgrade: true`（可选 `v2ray-http-upgrade-fast-open`） | 同上 |
| Hysteria2 | `password`、`ports`（端口跳跃，忽略 `port`）、`hop-interval`（int 或 `"15-30"` 范围）、`up`/`down`（Brutal 速率，无单位默认 Mbps）、`bbr-profile`、`obfs`（`salamander` 或 `gecko`）、`obfs-password`、`obfs-min-packet-size`/`obfs-max-packet-size`（gecko）、`sni`、`skip-cert-verify`、`fingerprint`、`alpn`、`realm-opts`（新版）、`handshake-timeout` | `wiki…/proxies/hysteria2/` |
| TUIC | `uuid`、`password`（v5；v4 用 `token`）、`congestion-controller`（`cubic`/`new_reno`/`bbr`）、`udp-relay-mode`（`native`/`quic`）、`reduce-rtt`、`request-timeout`、`heartbeat-interval`、`alpn`、`sni`、`disable-sni`、`skip-cert-verify`、`max-open-streams`、`max-udp-relay-packet-size`、`fast-open`、`ip` | `wiki…/proxies/tuic/` |
| AnyTLS | `password`、`sni`、`alpn`、`skip-cert-verify`、`fingerprint`、`client-fingerprint`、`idle-session-check-interval`、`idle-session-timeout`、`min-idle-session`、`client-metadata`；**官方 Tip：不支持 AnyTLS+Reality，未来也不会支持** | `wiki…/proxies/anytls/` |
| Mieru | `port-range`（不与 `port` 并存）、`transport: TCP/UDP`、`username`、`password`、`multiplexing`（`MULTIPLEXING_OFF/LOW/MIDDLE/HIGH`）、`handshake-mode`（`HANDSHAKE_STANDARD/NO_WAIT`）、`traffic-pattern` | `wiki…/proxies/mieru/` |
| 通用 | `udp` 默认 **false**（TUIC 等 UDP 协议与 direct/dns 默认 true）、`tfo`、`mptcp`、`ip-version`（dual/ipv4/ipv6/ipv4-prefer/ipv6-prefer）、`interface-name`、`routing-mark`、`dialer-proxy`、`smux.{enabled,protocol,max-connections,min-streams,max-streams,statistic,only-tcp,padding,brutal-opts}` | `wiki…/proxies/` |

> 注：`vless.go` 的 `VlessOption` 里确实**没有** `sni` 字段（只有 `servername`）；`Trojan` 用 `sni`、`Hysteria2` 用 `sni`、`AnyTLS` 用 `sni`。mihomo 的配置解码器对未知键是忽略（不报错），所以写错字段名不会让内核启动失败，而是**静默按默认值跑**——更隐蔽。

### 2.2 逐协议审计（现状 → 缺口 → 精确修法）

#### (1) VLESS + Reality（含 TLS / WS / gRPC / XHTTP）
- 现状：`UriParser.parseStandard()`（`core/loon/UriParser.kt:209-252`）能读 `uuid, flow, security, sni/peer, alpn, type, path, host, pbk, sid, fp`（**`fp` 没读**，`:243-249` 缺 `fp`、`packetEncoding`、`encryption`、`serviceName`、`mode`、`spx`、`ed`、`eh`、`headerType`）。
- 导出：`YamlExporter.proxyEntryLines()`（`core/loon/YamlExporter.kt:80-89,107,121-145`）：
  - **Bug 7（严重）**：`sni:` 写给了 VLESS/VMess（`:107`），mihomo 只认 `servername` → `security=reality` / WS+TLS 节点 SNI 丢失，回落到 server 地址。Reality 服务端 `serverNames` 与 `dest` 校验不过 → `REALITY: processed invalid connection` / TLS handshake failed。**改法**：`val sniKey = when (type) { "vmess","vless" -> "servername"; else -> "sni" }`。
  - Missing：`reality-opts.support-x25519mlkem768`（新）、VLESS `encryption`、`packet-encoding`、`xhttp-opts`、`smux`。
  - `client-fingerprint`：有 Reality 且无 tlsProfile 时强制 `chrome` ✓（`:139-144`）；但 URI 里的 `fp=firefox` 被丢（总是 chrome）→ 大多数 Reality 服务端不校验 fp，可接受；若遇到只认特定 fp 的节点，需把 `fp` 解析进 `NodeItem.tlsProfile`。
  - `spider-x`（`spx`）：**mihomo 没有该字段**（那是 Xray Reality 的「spiderX」抓取路径），不是 bug，但 Loon 转换遇到 `spider-x` 会落进「未知参数已忽略」（`LoonConfConverter.kt:1589-1591`）✓ 行为正确。
- **Reality 常见握手失败原因（验收表会用到）**：
  1. `sni` 不在服务端允许的 `serverNames` 里 / `serverName` 与 `dest` 站点不一致（必须完全匹配）；
  2. `public-key` 不是 43 位 base64url（`x25519` 公钥）或与服务端私钥不配对；`short-id` 不是 0–16 位偶数长度 hex（空串合法）；
  3. `client-fingerprint` 缺失或为 `random`（Reality 必须 uTLS 指纹，mihomo 要求显式或默认；轻羽导出已强制 chrome ✓）；
  4. 客户端时间偏差过大（服务端短 ID/时间窗口校验）；`flow=xtls-rprx-vision` 只在 VLESS+TCP 上用，配 WS/gRPC/XHTTP 会被拒绝；
  5. `xray-core v26.7.11+` 与 mihomo 的刻意不兼容（wiki TLS 页原文）→ 服务端换 mihomo/sing-box/旧 Xray。

#### (2) XHTTP (SplitHTTP)
- mihomo v1.19.36 **已原生支持**：`network: xhttp` + `xhttp-opts.{path,host,mode,…}`（仅 VLESS；`alpn` 默认 `[h2]`，要 http/1.1 或 h3 必须写对 `alpn`）。
- 轻羽现状：
  - `LoonConfConverter.appendTransport()`：`"xhttp" -> warn("兼容性不确定") return false`（`core/loon/LoonConfConverter.kt:1691-1694`）→ **整节点被丢弃**（但其实 `xhttp-*` 参数已在 `PROXY_PARAM_KEYS` 里列了，`:2154-2156`，只是没用）。
  - `UriParser.parseStandard` 把 `type=xhttp` 读成 `transport="xhttp"` → `YamlExporter.kt:121-135` 写 `network: xhttp`，**不写 `xhttp-opts`、不写 `alpn`**（除非 URI 本来带 alpn）→ 路径/host/mode 全丢 → 连不上（或走了默认 `/` h2，服务端校验失败）。
  - `UniversalResourceParser.mapClashKvToNode()`（`core/parser/UniversalResourceParser.kt:578`）只映射 `ws/grpc/http/h2`，其它一律 `"tcp"` → **Clash YAML 里的 xhttp 节点经「万能解析器」往返后变成 tcp 节点**。
- 修法：`NodeItem` 加 `xhttpPath/xhttpHost/xhttpMode/xhttpHeaders/xhttpExtra`（或存原始 `xhttp-opts` JSON 透传）；URI 解析 `type=xhttp` 的 `path/host/mode`（v2rayN 链接：`?type=xhttp&path=%2F&host=…&mode=auto`；`extra` JSON 是 Xray 的，可尽力解析 `xray-extra`）；Loon：`transport=xhttp` 映射到 `network: xhttp` + `xhttp-opts.{path,host,mode=xhttp-mode}`；`appendTransport` 支持 `httpupgrade`。

#### (3) gRPC
- mihomo：`network: grpc` + `grpc-opts.{grpc-service-name,grpc-user-agent,ping-interval,max-connections,max-streams}`。mihomo 的 gRPC 内含多路复用，**没有 Xray 的 `multiMode` 参数**（`multi-mode` 是 Xray 的 gun 多路复用开关，mihomo 不需要/不认）。
- 轻羽：
  - URI：`parseStandard` 只取 `q["path"]`（`UriParser.kt:244`），**不读 `serviceName`**（v2rayN 的 VLESS gRPC 链接标准参数是 `serviceName=xxx`，常不带 `path`）→ `serviceName` 丢；`mode=multi` 丢（无害）。修法：`wsPath = q["path"]?.ifBlank { q["serviceName"] } ?: q["serviceName"] ?: ""`。
  - Loon 转换：`"grpc"` 正确读 `grpc-service-name`，回退到 `path.trim('/')` ✓（`LoonConfConverter.kt:1674-1679`）；`grpc-mode` 在参数白名单里但未处理（无需处理，仅警告「已忽略」）。
  - 导出：`YamlExporter.kt:131-134` 写 `grpc-service-name: wsPath` ✓（路径打通后正确）。

#### (4) WebSocket
- mihomo：`ws-opts.{path,headers,max-early-data,early-data-header-name,v2ray-http-upgrade,v2ray-http-upgrade-fast-open}`。
- 轻羽：只有 `path` 与 `Host`（`YamlExporter.kt:123-130`、`LoonConfConverter.kt:1665-1673`）。
- 缺口：**Early Data**。URI（v2rayN/Xray 导出）里是 `?ed=2048`（有时带 `eh=Sec-WebSocket-Protocol`）；Loon 里可能是 `ws-early-data` 之类。`UriParser` 不读 `ed/eh` → 导出无 `max-early-data` / `early-data-header-name`（`mihomo` 默认 `early-data-header-name` 需配 `max-early-data` 才生效；不配也能连，只是多 1 RTT）。修法：`NodeItem` 加 `wsMaxEarlyData: Int`、`wsEarlyDataHeader: String`；`YamlExporter` 输出两项；`UniversalResourceParser` 读 `ws-opts.max-early-data` / `ws-opts.early-data-header-name`。
- 另：`UniversalResourceParser` 的 YAML 块解析对**列表子项**（`alpn:\n  - h2\n  - http/1.1`）直接 `continue`（`:480-483`）→ 列表写法的 `alpn` 被丢（`sni` 等单行不受影响）。修法：给 `stack` 加「当前键是列表」状态，把 `- xxx` 收集为逗号串。

#### (5) HTTPUpgrade
- mihomo 写法：`network: ws` + `ws-opts.v2ray-http-upgrade: true`（可选 `v2ray-http-upgrade-fast-open: true`）。
- 轻羽：URI `type=httpupgrade` → 导出 `network: httpupgrade`（mihomo 不认识 → 文档：「不配置或配置其他值则为 tcp」→ 静默 tcp → 连不上）；Loon `transport=httpupgrade` → `appendTransport` 的 `else` 分支直接跳过节点（`LoonConfConverter.kt:1695-1698`）。
- 修法：`YamlExporter` 把 `transport == "httpupgrade"` 写成 `network: ws` + `ws-opts.path/headers` + `v2ray-http-upgrade: true`；Loon `appendTransport` 新增 `"httpupgrade"` 分支同样处理；`UniversalResourceParser` 读 `ws-opts.v2ray-http-upgrade` 反向映射。

#### (6) Hysteria2
- 轻羽现状：
  - URI：`UriParser.kt:143-156` 读 `sni/peer, alpn, mport/ports, hopInterval/hop-interval, pinSHA256/pin/tls-cert-sha256, password, obfs-password`；**不读 `obfs`（salamander 类型）、`up`/`down`（hy2 URI 标准是 `upmbps`/`downmbps`？Xray/官方 hy2 URI 用 `obfs=salamander&obfs-password=…`，带宽不在标准 URI 里；Loon/Hysteria 官方 URI 用 `up=`/`down=` 有的客户端支持）**。
  - 导出：`YamlExporter.kt:93-99,115-120` 写 `password, obfs: salamander(仅当 obfsPassword 非空), obfs-password, ports, hop-interval, fingerprint`；**缺 `up/down`**（`NodeItem.bandwidthUp/Down` 从没被写入/读出，`Models.kt:115-116` 死字段）、`bbr-profile`、`obfs: gecko`。
  - Loon 转换：`LoonConfConverter.kt:1476-1509` 写 `sni, skip-cert-verify, obfs salamander, ports, hop-interval, alpn, fingerprint(tls-cert-sha256), down(download-bandwidth), up(upload-bandwidth|up)`；`obfs=gecko` 被当非 salamander 忽略（`:1495-1497`）；`hop-interval` 用引号写字符串（mihomo weakly typed 能转 int ✓）。
  - **Hysteria v1 误映射**：`:1476` 把 `"hysteria"` 和 `"hysteria2","hy2"` 混在同一 case，写 `type: hysteria2`（mihomo 有独立的 `type: hysteria`，字段是 `auth-str`/`auth`、`up`/`down`、`protocol`、`obfs`、`sni`、`skip-cert-verify`、`fingerprint`、`alpn`、`ports` → 见 wiki `config/proxies/hysteria/`）。**修法**：拆开 case，v1 写 `type: hysteria` + `auth-str`（Loon 的位置参数第 3 个通常是 auth）+ `up`/`down` + `protocol` + `obfs`（`obfs-password` → `obfs-password`? mihomo hysteria v1 字段 `obfs: xplus`/`obfs-password`）。
- **Brutal vs BBR**（用户问「选哪个」）：
  - 不写 `up/down` → hy2 用 BBR（默认，自动探测带宽，公平，不抢带宽）；
  - 写 `up/down` → 启用 Hysteria 的 **Brutal** 拥塞控制（按你声明的速率「暴力」发包，掉包也能打满；填大了会挤占同 Wi-Fi/同基站别人；填小了就白瞎）。**建议**：机场节点默认不填（用 BBR）；自建节点且确知带宽时再填；在节点编辑页给「带宽上/下行（留空=BBR，填写=Mbps，启用 Brutal）」提示。
  - mihomo 还有 `bbr-profile: standard/conservative/aggressive`（默认 standard）。

#### (7) TUIC v5
- 轻羽：**0 支持**。`UriParser.kt:68-74` 无 `tuic`；`UniversalResourceParser.EXPORTABLE_TYPES`（`:102`）不含 `tuic`；`LoonConfConverter` 无 `tuic` 分支（落 `else` 跳过节点，`:1574-1576`）；`Defaults.protocols`（`Defaults.kt:58-61`）里也没有 TUIC。
- mihomo 支持：`type: tuic`、`uuid`、`password`、`congestion-controller: cubic|new_reno|bbr`、`udp-relay-mode: native|quic`、`reduce-rtt: true`（0-RTT，注意 0-RTT 重放风险）、`request-timeout`、`heartbeat-interval`、`alpn`（通常 `[h3]`）、`sni`、`disable-sni`、`skip-cert-verify`、`max-open-streams`、`max-udp-relay-packet-size`、`fast-open`、`ip`。
- 修法：加 `tuic://uuid:password@host:port?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=…&allow_insecure=1&disable_sni=0&reduce_rtt=1#name` 解析（v2rayN 的 TUIC 链接参数名：`congestion_control`、`udp_relay_mode`、`alpn`、`sni`、`allow_insecure`、`disable_sni`、`reduce_rtt`）；导出对应字段；`NodeItem` 加 `tuicCongestion/tuicUdpRelayMode/tuicReduceRtt/tuicDisableSni` 等。
- 常见坑：`congestion-controller` 值必须是 `cubic`/`new_reno`/`bbr`（不是 `reno`）；`udp-relay-mode` 只能 `native`/`quic`；`reduce-rtt: true` 时服务端需支持 0-RTT。

#### (8) AnyTLS
- mihomo 支持字段见 §2.1；**官方明确不支持 Reality**。
- 轻羽：
  - URI 不支持 `anytls://`；Clash YAML 导入 `EXPORTABLE_TYPES` 含 `anytls` ✓ 但往返丢 `idle-session-*`、`client-fingerprint`（`YamlExporter.kt:139-145` 的协议白名单没有 anytls）。
  - `LoonConfConverter.kt:1511-1538`：**写了 `reality-opts`**（`:1526-1532`）→ 与 mihomo 冲突（官方 Tip：不支持、未来也不支持；可能被忽略或报错）；把 `idle-session-timeout` 当「无对应，已忽略」（`:1536-1537`）→ **错误**，mihomo 明确支持 `idle-session-check-interval/idle-session-timeout/min-idle-session`。
  - 修法：删 reality 块（遇到时 warning「mihomo 不支持 AnyTLS+Reality，请改用 VLESS/VMess/Trojan 或 ECH」）；映射三个 idle 参数；`YamlExporter` 把 anytls 加入 `client-fingerprint` 协议列表；`UriParser` 加 `anytls://password@host:port?sni=&alpn=&insecure=1#name`。

#### (9) Mieru
- mihomo 支持（§2.1）。轻羽：Loon 直接拒（`LoonConfConverter.kt:1221-1223`），URI 列在 `URI_SCHEMES`（`UniversalResourceParser.kt:98`）但不在 `EXPORTABLE_TYPES`（`:102`）→ 解析后被丢进 skippedProxies；`Defaults.protocols` 列了 `Mieru` 却没有导入路径。
- 修法：做 Clash 直通（`porthop`？mihomo 字段 `port-range/transport/username/password/multiplexing/handshake-mode/traffic-pattern`），Loon `Mieru` 行映射 `transport`、`username`、`password`、`multiplexing`；或至少在导入时明确提示「暂不支持 Mieru」。

#### (10) ECH（Encrypted Client Hello）
- mihomo：代理级 `ech-opts: {enable: true, config: <base64 ECHConfig>, query-server-name: <可选>}`（`wiki…/proxies/tls/#ech-opts`；任何用 TLS 的协议 VMess/VLESS/Trojan/AnyTLS/Hy2/…均可用；`config` 留空则通过 DNS 的 HTTPS/SVCB 记录解析）；服务端侧 `listeners[].ech-key` / 顶层 `tls.ech-key`（`wiki…/config/general/` 的 TLS 段）。
- 轻羽：完全没有（`NodeItem` 无字段、解析器不读、导出不写、Clash 往返丢）。
- 修法：`NodeItem` 加 `echEnable: Boolean`、`echConfig: String`、`echQueryServerName: String`；`YamlExporter` 在任意 TLS 协议上输出 `ech-opts`；`UniversalResourceParser` 读 `ech-opts.*`；URI 规范暂无统一 ECH 参数（Xray 的 `ech=` 可在 `vless://` 里出现，可作为 `echConfig` 读入）。

#### (11) Padding（填充）
- mihomo 的填充能力分散在：VLESS Encryption 的 padding 参数（`encryption: "...(padding len).(padding gap)..."`，默认 `"100-111-1111.75-0-111.50-0-3333"`）、`smux.padding: true`、XHTTP 的 `x-padding-bytes/x-padding-obfs-mode/x-padding-placement/...`、`hysteria2.obfs: gecko` 的 `obfs-min/max-packet-size`、`tlsmirror-opts.transport-layer-padding`。
- 轻羽：全部未支持（只有 `NodeItem.tls` 等基础字段）。优先级低（面向抗 DPI 进阶用户）；至少保证 Clash YAML 直通不丢。

#### (12) 其余协议
- `ssr://`：URI 不支持（`UriParser.kt:68-74` 无 `ssr`）→ 官方订阅里 SSR 节点会被跳过；`ss://` 的 `plugin=obfs-local;obfs=http;obfs-host=…` / `plugin=v2ray-plugin;…` / `plugin=shadow-tls` 参数被 URI 解析直接砍掉（`UriParser.kt:170-171` 取 `?` 前全部丢掉）→ **R1 提过的 `ss:// plugin 丢`** 仍存在。
- `wireguard://` / `snell://` / `hysteria://`（v1）/ `naive://`：URI 全部不支持；Loon 里有 WG/Snell 转换 ✓、Hysteria v1 错映射（见上）。
- `tailscale`：`MihomoEngine.injectTailscaleProxy()` 支持注入 ✓（`:685-724`），`TailscaleConfig.authKey` 会写进运行时 YAML（`filesDir/mihomo/config.yaml`，app 私有；但 `RemoteSanitizer` 不脱敏 `auth-key:` 字段名——它只匹配 `key=` 的 `kvRegex` 里没有 `auth-key`，而 `authKey` 是 tskey-… 非 24+ hex/base64 40+；**若 authKey 出现在 mihomo 日志或 DiagLog 里会原样上传**。查：`MihomoEngine` 没打 authKey 日志 ✓，`mihomo.log` 不打印配置 ✓；低风险但建议给 `RemoteSanitizer.kvRegex` 加 `auth[_-]?key`）。

### 2.3 四条解析链路对比总表（缺口一眼看清）

| 能力 / 入口 | `UriParser`（分享链接） | `LoonConfConverter`（.conf） | `UniversalResourceParser`（Clash YAML 往返 / 万能） | `YamlExporter.proxyEntryLines`（统一出口） |
| --- | --- | --- | --- | --- |
| VLESS Reality 基本字段 | ✓ pbk/sid/flow/sni（**导出写成 `sni` → BUG**） | ✓（写 `servername` 正确） | ✓ 读 `reality-opts.*` | 写 `reality-opts` ✓；`sni`→应为 `servername`（BUG）；无 `support-x25519mlkem768` |
| VLESS `encryption` / `packet-encoding` | ✗ | ✗（未知参数警告） | ✗ | ✗ |
| XHTTP | 读成 `transport=xhttp`，导出残废 | ✗ 跳过节点 | 降级成 `tcp`（BUG） | 不写 `xhttp-opts` |
| gRPC `serviceName` | ✗ 只读 `path` | ✓ | ✓ `grpc-opts.grpc-service-name` | ✓（依赖上游） |
| WS Early Data | ✗ | ✗ | ✗ | ✗ |
| HTTPUpgrade | ✗ 写错 network | ✗ 跳过 | ✗ | ✗ |
| Hysteria2 `up/down` | ✗（字段死） | ✓（download-bandwidth/upload-bandwidth/up） | ✗ | ✗ |
| Hysteria2 `obfs: gecko` | ✗（只认有 obfs-password 就写 salamander） | ✗（忽略并警告） | ✗ | 只写 salamander |
| Hysteria v1 | ✗ | ✗ 错写 hy2（BUG） | `type: hysteria` 不在 EXPORTABLE | `yamlProto("Hysteria")` = 小写 `hysteria` ✓（但 `proxyEntryLines` 的密码/up/down 分支没有 hysteria） |
| TUIC v5 | ✗ | ✗ | ✗ 不在 EXPORTABLE | 无 |
| AnyTLS | ✗ | 写 `reality-opts`（BUG）/ idle 参数误判无对应（BUG） | 导不出 idle 参数 / `client-fingerprint` | 有 password，无 `client-fingerprint` 白名单（`:139` 缺 anytls） |
| Mieru | ✗ | ✗ | ✗ | 无 |
| ECH | ✗ | ✗ | ✗ | ✗ |
| `ss://` plugin | ✗ 砍掉 `?plugin=` | ✓ ShadowTLS/obfs | 读 `plugin`?（`mapClashKvToNode` 未读 `plugin`） | 不写 plugin（`ss` 分支只有 cipher/password，`:70-73`） |
| `alpn` 列表写法（YAML） | ✓（query `alpn=h2,http/1.1`） | ✓ | **✗ 列表子项被 `continue` 丢弃** | ✓（逗号拆） |
| `tfo/fast-open` | ✗（`NodeItem.fastOpen` 有字段，URI 不读） | ✓ | ✗（`mapClashKvToNode` 不读 `tfo`） | ✓ 写 `tfo: true` |

### 2.4 协议层修复顺序（进 0.3.7 / 0.4.0）

**0.3.7（热修，每项都是几行）：**
1. `YamlExporter.kt:107` 按协议分写 `servername` / `sni`。
2. `UriParser.kt:244` gRPC：`path` 为空时回退 `serviceName`；`parseStandard` 读 `fp` → `tlsProfile`；读 `ed`/`eh` → 新字段。
3. `LoonConfConverter.kt:1526-1537` AnyTLS 删 reality 块、正确映射 idle 参数。
4. `LoonConfConverter.kt:1476` 拆出 `hysteria` v1。
5. `YamlExporter.kt:121-135` 支持 `httpupgrade`（→ `network: ws` + `v2ray-http-upgrade: true`）与 `xhttp`（至少 `xhttp-opts.path/host`）。
6. `UniversalResourceParser.kt:480-483` 修列表子项（`alpn` 等）丢弃；`:578` 未知传输不再降 `tcp`（保留原值或标 unsupported）。
7. `YamlExporter.kt` 接入 `bandwidthUp/Down` → hy2 `up/down`。

**0.4.0：**
8. TUIC v5 全链路（URI/Loon/YAML 导入+导出）。
9. XHTTP 完整 `xhttp-opts` + `alpn` 默认 `[h2]`。
10. WS Early Data + `http-opts/h2-opts` 导出（当前 `h2` 只写 `network: h2` 无 `h2-opts`，`YamlExporter.kt:121-135`）。
11. ECH 字段全链路。
12. `ss` plugin 保留（URI `?plugin=` 解析 → `plugin/plugin-opts`）。

---

## 3. 规则引擎、`.mrs` 二进制集合与内嵌 QuickJS

### 3.1 mihomo 规则引擎真实行为（给 0.4.0 的规则页/性能页用）

- **规则求值**：自上而下、首个命中生效；`MATCH` 兜底；逻辑规则语法 `AND,((DOMAIN,baidu.com),(NETWORK,UDP)),DIRECT` / `OR,((…),(…)),target` / `NOT,((DOMAIN,baidu.com)),PROXY`（`wiki.metacubex.one/config/rules/`）。轻羽 `YamlExporter.kt:340-343` 生成逻辑规则格式正确 ✓；`LoonConfConverter` 的 `PROTOCOL,QUIC` 近似为 `AND,((NETWORK,UDP),(DST-PORT,443))`（`:897-898`）——注意它会把 WireGuard/游戏等所有 UDP 443 一并拦掉，只是近似，必须保留警告。
- **规则类型**：mihomo 没有 `URL-REGEX` / `USER-AGENT` / `PROTOCOL`（轻羽 `YamlExporter.kt:346-349` 对前两者直接写出 → mihomo 会当未知规则忽略或报错；`:352-356` 只把 PROTOCOL 注释掉）。**修法**：导出时把 `URL-REGEX`/`USER-AGENT`/`PROTOCOL` 也走 `[Loon-only]` 注释并在规则页标灰「仅 Loon / 需 MITM」。
- **`.mrs` 是什么**：mihomo 自有规则集二进制格式（Magic `MRS1` + zstd 压缩 + behavior 字节 + count + extra + 结构体），`format: mrs` 目前只支持 `behavior: domain / ipcidr`，可用 `mihomo convert-ruleset domain/ipcidr yaml/text XXX.yaml XXX.mrs` 生成（`wiki…/config/rule-providers/`）。
  - 内存/速度原因：`domain` 行为在内存里已经是 **succinct trie**（`component/trie/domain_set.go`：`leaves, labelBitmap []uint64; labels []byte; ranks, selects []int32`，类似 succinct bitvector + rank/select，查询按反转域名逐字符走）；`FromMrs()` 直接从二进制 `trie.ReadDomainSetBin(r)` 填充，**跳过 YAML/text 解析与 trie 重建**（`rules/provider/domain_strategy.go`、`mrs_reader.go`）。`geosite-matcher` 默认也是 `succinct`（可选 `mph`）。
  - 轻羽现状：`YamlExporter.kt:320-334` 的 `rule-providers` 一律 `type: http` + `behavior: classical` + `path: ./ruleset/<name>.yaml` + `interval: 86400`；**没有 `format: mrs`、没有 `size-limit`、没有 `proxy: DIRECT`、没有 `path-in-bundle`**。规则集的 `name` 被 `replace(Regex("[^A-Za-z0-9_.-]"), "_")` 清洗 ✓（防路径穿越）。
  - **建议配方**：
    1. APK `assets/geo/` 内置 MetaCubeX `meta-rules-dat` 的 `geoip.metadb`、`geosite.dat` 或 `.mrs`（`geosite-cn.mrs`、`geoip-cn.mrs`、`geosite-geolocation-!cn.mrs`），首启解压到 `filesDir/mihomo/`（`path-in-bundle` 也能用，前提是把 `BundleMRS.7z` 放家目录——不推荐，解压慢）；
    2. 自定义规则集默认 `behavior: domain`（纯域名，如去广告 list）+ `format: mrs` + `size-limit: 5242880`（5 MB）+ `proxy: DIRECT`（走直连下载）；
    3. 只在确实需要「混合规则（DOMAIN/IP-CIDR 混排，跨目标规则）」时用 `classical`；
    4. `geodata-loader` 显式写 `memconservative`（虽然它是 mihomo 默认值，写明防未来默认变更；`wiki…/config/general/`「专为内存受限（小内存）设备优化的加载器（默认值）」）。
- **`GEOSITE` / `GEOIP` 内存账本（估算 + 实测方法）**：
  - `geoip.metadb`（Country/ASN mmdb）文件 ~ 5–8 MB；`geosite.dat` ~ 6–12 MB（`geoip.dat` 更大，不建议 `geodata-mode: true`）。加载后：succinct geosite 约 = 文件大小 ~1–2 倍；`GEOIP,CN` 的 mmdb 按需读、内存常驻 ~10 MB 级；**真正的大头是规则集（yaml/text 的几百 KB~几 MB 文本 + Go 字符串堆）与 100+ 节点/连接**。
  - 实测方法：控制器 `GET /memory` 返回 `inuse`（字节/秒级推送 `WS /memory`），配合 `GET /configs`、`GET /rules` 逐条 `size` 字段（GEOIP/GEOSITE 条目数）对比开启前后。
  - **不要在规则顶部放 `GEOIP,CN,DIRECT` 之前没有任何域名规则**：域名规则先判，`GEOIP` 触发 DNS 解析；给 `GEOIP/IP-CIDR` 加 `no-resolve`（轻羽已有 `noResolve` 字段，`YamlExporter.kt:354` ✓）。
- **`sniffer` 详细配方**（`wiki.metacubex.one/config/sniff/`）：
  - 轻羽现状（`MihomoEngine.kt:651-661`）：`enable: true`、`parse-pure-ip: true`、`sniff: {TLS: [443,8443], HTTP: [80,8080-8880]}`；**缺 QUIC**（UDP 443 的 QUIC/HTTP3 不嗅探）、**缺 `skip-domain`**、**没有显式 `override-destination`**。
  - `override-destination` 官方文档说默认 `true`（示例 config 注释是 false，不同版本有出入）→ **必须显式写**。建议默认 `false`（嗅探结果只用于规则匹配，不改写实际连接目标，避免 CDN/IP 重解析与 Split-DNS 异常）；只有用户需要「纯 IP 流量按域名分流」时才开 `true`。
  - 推荐注入：
    ```yaml
    sniffer:
      enable: true
      parse-pure-ip: true
      override-destination: false
      sniff:
        TLS:   { ports: [443, 8443] }
        HTTP:  { ports: [80, 8080-8880], override-destination: true }
        QUIC:  { ports: [443, 8443] }
      skip-domain:
        - "Mijia Cloud"
        - "+.push.apple.com"
        - "+.apple.com"
        - "+.local"
        - "*.lan"
        - "+.msftconnecttest.com"
        - "+.msftncsi.com"
        - "connectivitycheck.gstatic.com"
        - "captive.apple.com"
        - "+.stun.*.*"
        - "+.qq.com"
    ```
    （`Mijia Cloud`、`+.push.apple.com` 来自 mihomo 官方示例与社区实践；其余与 R2 R-13 的 fake-ip-filter 对齐——**注意 `skip-domain` 只跳过嗅探，不等于直连规则**，两者要各自维护。）
  - `parse-pure-ip: true` 开销：只对拿不到域名的纯 IP 连接做一次握手嗅探；TUN+fake-ip 下绝大多数连接已有映射，不会触发（但 fake-ip 映射默认不嗅探，需要 `force-domain` 才强制）。可保留 `true`。
  - 关联：`sniffer` 只对进内核的 TLS(ClientHello SNI)/HTTP(Host)/QUIC(Initial SNI) 明文可见字段生效；**不解密 HTTPS**，也没有 URL 级信息。

### 3.2 在 Android 上安全跑 Loon/Surge/QX 的 JS 脚本（QuickJS 落地方案）

**先说结论：** 用 QuickJS（不是 V8/Rhino），每个脚本一次执行一个独立 `JSRuntime`，主机侧 Kotlin 实现 Loon 的 6 个全局对象；**`http-request` / `http-response` 脚本只有接入 MITM 才能工作**（要改 HTTPS 请求/响应必须解密），其余 `cron`、`network-changed`、`generic` 和只调用 `$httpClient`/`$persistentStore`/`$notification` 的脚本**无 Root、无 MITM 就能跑**——这部分先做，正好对上 Loon 的「定时脚本 / 网络变化 / 通用」。

**引擎选型（2026-12 实测对比）：**

| 库 | 特点 | 关键 API | 结论 |
| --- | --- | --- | --- |
| `io.github.dokar3:quickjs-kt`（1.0.19+） | Kotlin 协程友好、KMP、持续跟进 QuickJS 上游；约 1 MB `.so`/ABI | `QuickJs(memoryLimit = …)`、`maxStackSize`（默认 256 KB）、`evaluationTimeoutMillis`、`withTimeout { evaluate() }` 触发中断、`interruptEvaluation()`、`memoryUsage`、模块加载与字节码缓存 | **推荐**：有「超时中断 + 内存上限」两个硬性沙箱能力 |
| `io.github.taoweiji.quickjs:quickjs-android` | 轻（armeabi-v7a 350 KB）、ES2020、事件队列 | 没有开箱即用的求值超时/内存上限 API（需改 C 层或自己调 `JS_SetMemoryLimit/JS_SetInterruptHandler`） | 备选；要用得自己补沙箱 |
| 自己 JNI 包 QuickJS 上游 | 可控 | `JS_SetMemoryLimit()`、`JS_SetMaxStackSize()`、`JS_SetInterruptHandler()`（官方文档明确用于实现执行超时） | 长期方案 |

**沙箱硬约束（每个脚本执行一份）：**
- 时间：默认 10 s（Loon 默认脚本超时也是 10 s，`cron`/`network-changed` 在 Loon 是 200 s，但轻羽先钳到 ≤30 s，后台线程执行）；到点 `interruptEvaluation()`。
- 内存：16–32 MB（`memoryLimit`），`maxStackSize` 256 KB–1 MB；OOM 直接销毁 runtime。
- 隔离：每次执行 `new QuickJs()`（不同 runtime 不能共享对象），执行完 `close()`；**不注入** `std`/`os` 模块、不提供 `fetch`/`require`/`setTimeout`/文件系统/`eval`（可关）；`console.log` 限速并写入脱敏 DiagLog。
- 不允许脚本嵌套调用（脚本里 `$httpClient` 回调回来只回到当前 JS 队列）；单条 `$httpClient` 响应体上限 2–4 MB。
- 权限：导入 Loon 插件/脚本时显示其 `tag`/类型/需要的 API 能力（网络/存储/通知）；只允许被用户手动「启用」的脚本运行。
- 网络白名单（可选）：`$httpClient` 可配置只允许 https，禁止访问 127.0.0.1/局域网（防止脚本借本机代理打本地服务）。

**Loon Script API 映射表（来源：`github.com/Loon0x00/LoonManual/blob/master/docs/cn/script.md`、`github.com/Loon0x00/LoonExampleConfig/blob/master/Script/script_API.md`）：**

| Loon 全局 | 行为 | Android/QuickJS 实现 | 无 MITM 可用？ |
| --- | --- | --- | --- |
| `$loon` | 设备名/系统版本/App 版本字符串 | 返回 `"Qingyu Android …"` | ✓ |
| `$script.name` / `$script.startTime` | 脚本名/开始时间 | 传入 | ✓ |
| `$argument` | 配置行 `argument = "k=v&k2=v2"` 解析出的对象 | 解析成 JS 对象注入 | ✓ |
| `$environment` | `environment.params.node/nodeInfo`（generic 类型） | 从节点对象注入（脱敏，不含凭据） | ✓ |
| `$config.getConfig()` / `$config.setRunningModel(int)` | 读配置 JSON / 切模式 0:直连 1:规则 2:全局 | 映射到 `AppState` 只读快照 / `setMode("direct"/"rule"/"global")` | ✓ |
| `$persistentStore.read([key])` / `.write(value,[key])` | 脚本级 KV（省略 key 用脚本名 hash） | 存 `filesDir/scripts/kv/<profileId>/<scriptHash>.json`，每 key 值上限 256 KB | ✓ |
| `$persistentStore.remove()` | 清空当前脚本 KV | 同上 | ✓ |
| `$notification.post(title, subtitle, content, [attach])` | 本地通知（可带 `attach` 对象 `openUrl/mediaUrl`） | Android 通知渠道 `qingyu_script`；`openUrl` 仅识别 `qingyu://` 白名单动作 | ✓ |
| `$httpClient.get/post/put/head/delete/options/patch(params, cb)` | `params`: `url`、`timeout`(默认 5000ms)、`headers`、`body`（字符串/对象/二进制）、`body-base64`、`node`、`binary-mode`、`auto-redirect`(默认 true)、`auto-cookie`(默认 true)；回调 `(errormsg|null, {status, headers}, data)` | OkHttp（走或不走 mihomo `127.0.0.1:7890` 可配）；`binary-mode` → JS `Uint8Array`；`auto-cookie` → 内存 CookieJar；**`node` 参数**：mihomo 控制器无「单请求指定出口」API → v1 忽略并给脚本日志 warning，v2 可临时 `PUT /proxies/<group>` 不安全不推荐，或用独立 `dialer-proxy` 配置生成 | ✓ |
| `$done()` / `$done({})` / `$done({response:{status,headers,body}})` / `$done({url,headers,node})` | 请求/响应脚本的终结语义：无参=断开；`{}`=放行；`{response}`=直接伪造响应；`{url,headers,node}`=改写请求 | 仅在 http-request/http-response 拦截管线里有意义 | **✗ 需要 MITM** |
| `$request` / `$response` | 请求/响应 url、method、headers、body（需 `requires-body`）、status | 同上 | **✗ 需要 MITM** |
| `$utils`（如 `$utils.geoip(ip)`、`$utils.ungzip()` 等 Loon 扩展） | 工具函数 | 可实现 `ungzip`（GZIPInputStream）、`geoip`（mihomo 没暴露 geo API → 用 `/dns/query`? 不；可查本地 mmdb 或用 `GET /rules`? 不可）；先实现对 `$utils` 的探测与友好报错 | 部分 |

**无法在没有 MITM 时实现的 Loon 能力（要诚实告诉用户）：**
1. `http-request` / `http-response` 脚本（`$request`/`$response`/`$done({response})`）；
2. Loon `[Rewrite]` 全部（`redirect/header/reject/mock-json`）——需要 HTTPS 解密或本地 HTTP 代理拦截；
3. Loon `[Plugin]`（`.lpx` 插件就是「规则+脚本+MITM 域名名单」的打包，多数功能依赖 MITM）；
4. `USER-AGENT` / `URL-REGEX` 规则（mihomo 无此两类匹配；只能嗅探到 TLS SNI / HTTP Host 做 `DOMAIN` 匹配）。

**落地的模块划分（建议放 `core/script/`）：**
- `ScriptEngine.kt`（QuickJS 封装：`run(source, context, timeoutMs, memoryLimit)`）
- `LoonGlobals.kt`（6 个全局对象 + `$done` 状态机）
- `ScriptStore.kt`（脚本源码、KV、定时表达式、启用状态；DataStore 只存元数据，源码落 `filesDir/scripts/`）
- `ScriptScheduler.kt`（`cron`：`WorkManager`/`AlarmManager` + Doze 友好；`network-changed`：`ConnectivityManager.NetworkCallback`（`QingyuRemoteService` 已有回调可复用，`QingyuRemoteService.kt:387-409`）；`generic`：节点页手动触发）
- 安全：导入 `.lpx`/脚本先静态扫描 `eval`/`Function`/`while`，运行时限配额；日志进 DiagLog 走 `RemoteSanitizer`。
- 与 MITM 的关系：`http-request`/`http-response` 管线等 MITM 落地后再接，脚本引擎本身先上（可先做 cron/network/generic 三类，就能覆盖「签到脚本」「自动切换」等最常见 Loon 脚本）。

---

## 4. 性能、内存与续航调优手册（直接照抄的数字与开关）

### 4.1 引擎进程环境变量（Go 运行时）

| 变量 | 语义（Go 官方文档 `pkg.go.dev/runtime` 环境变量节） | 数字建议 | 落点 |
| --- | --- | --- | --- |
| `GOMEMLIMIT` | Go 运行时**软内存上限**（含 Go heap + 运行时管理内存，不含二进制映射/外部内存），默认 `math.MaxInt64`（等于关闭） | 设备 RAM 6 GB → `128MiB`；8 GB → `192MiB`；12 GB+ → `256MiB`。别低于 ~96MiB（mihomo 基线 + 规则/连接会 GC 抖动） | 免 Root：`ProcessBuilder.environment()["GOMEMLIMIT"]="128MiB"`（`MihomoEngine.kt:293-308`）；Root：在 `run.sh` 里 `export GOMEMLIMIT=128MiB GOGC=60`（`:315-321`） |
| `GOGC` | GC 触发阈值百分比（新分配/上次存活），默认 100 | 与 `GOMEMLIMIT` 同用：`50–60`（更早回收、峰值更低、CPU 略高）；低端机 `40` | 同上 |
| `GOMEMLIMIT` 的代价 | 接近上限时 GC 会变积极（thrash），不会硬 OOM；所以设「够用且比系统杀进程阈值低」 | 用控制器 `GET /memory`（`inuse`）或 `WS /memory` 看实际峰值，再定值 | — |

> 说明：`memory-limit-mb` 不是 mihomo 官方配置项（那是 CMFA 的 `Clash.quickSetup` 参数），别写进 YAML；用 `GOMEMLIMIT` / `GOGC`。

### 4.2 mihomo YAML 调优项（默认值 → 推荐值 → 理由）

| 键 | mihomo 默认 | 轻羽现状 | 推荐（Android 手机） | 说明 |
| --- | --- | --- | --- | --- |
| `geodata-loader` | `memconservative` | 未写 | 显式 `memconservative` | 小内存优化加载器（官方默认值，写明更稳） |
| `geosite-matcher` | `succinct` | 未写 | 保持默认 | 可选 `mph`，一般不用 |
| `geodata-mode` | `false`（mmdb） | 未写 | 保持 `false` | `true` 用 `.dat`，内存更大 |
| `geo-auto-update` | `false` | 未写 | `false`（或由用户手动点更新） | 后台拉 geo 耗流量/电量 |
| `unified-delay` | `false` | 未写 | `true`（测速面板用） | 计算纯 RTT，拉平不同协议握手差异；官方文档「消除连接握手等带来的不同类型节点延迟差异」 |
| `tcp-concurrent` | `false` | 未写 | `true`（移动网络推荐） | 用 DNS 解析出的所有 IP 并发建 TCP，取第一个成功（多 IP 的 CDN 更快；代价是连接数略增） |
| `find-process-mode` | `strict` | 未写 | 无 `PROCESS-NAME`/`UID` 规则时写 `off` | `always` 强制匹配所有进程；`strict` 由内核自行判断；`off` 不匹配（省 CPU / 少 proc 查询） |
| `disable-keep-alive` | 官方：「目前在 android 端强制为 true」 | 未写 | 不调（`keep-alive-*` 在 Android 无效） | 避免被误导去调 `keep-alive-interval` |
| `profile.store-selected` | `false`（模板） | 未写 | `true` | 重启记住上次选的节点（轻羽自己也有 groupSelections；可避免不一致） |
| `profile.store-fake-ip` | `true`（模板） | 未写 | 建议 `false`（配 `fake-ip-filter`），或接受默认 | 持久化 fake-ip 映射：换网/重连后旧映射可能指向过期解析（R2 §2.5） |
| `ipv6`（顶层） | `true` | 取 `options["ipv6"]` 默认 false（**与 `ipMode` 矛盾**，§0#8） | 由 `general.ipMode` 派生 | `ipv6: false` 时连 AAAA 都屏蔽（`dns.ipv6: false`），省一次 AAAA 等待（`ipv6-timeout` 默认 300 ms） |
| `dns.cache-algorithm` | `lru` | 未写 | `arc` | 命中率更高（文档示例也推荐 arc） |
| `dns.prefer-h3` | `false` | 未写 | `false` | 与 `respect-rules` 不搭；H3 在 UDP 被 QoS 时更糟 |
| `dns.fallback-lazy-query` | `false` | 未写 | `true` | 先判 `fallback-filter` 再查 fallback，减少一次无谓境外查询 |
| `dns.ipv6-timeout` | `300` ms | 未写 | `100–300` | v4-only 时无所谓 |
| `dns.default-nameserver` | 必填纯 IP | **缺**（R2 C-8） | `223.5.5.5`、`119.29.29.29` | R2 已提 |
| `tun.stack` | **`mips`（官方推荐默认）** | `mixed`（`MihomoEngine.kt:631`） | `mips`（默认）；IPv6 异常再试 `gvisor` | 官方 TUN 文档：「如无使用问题，建议使用 `mips` 栈，默认 `mips`」；`mixed` = TCP system + UDP gvisor（R2 R-23 的 Android `mixed` IPv6 异常也支持换 mips） |
| `tun.congestion-controller` | `cubic` | 未写 | `bbr`（仅 `mips` 栈生效）测试对比 | 移动网络丢包高时 BBR 更稳；可做高级选项 |
| `tun.mtu` | 未写（内部默认 9000？） | 未写 | 显式 `9000` | 官方 config 示例 `mtu: 9000`；减少小包开销 |
| `tun.strict-route` | 未写 | 未写 | `true`（高级开关，默认开） | 「可以防止地址泄漏，并使 DNS 劫持在 Android 上工作」（官方原文） |
| `tun.disable-icmp-forwarding` | 未写 | 未写 | `true` | 防 ICMP 回环（R2 R-15） |
| `tun.gso` | `false` | 未写 | 先不写 | 仅 Linux 有效，设备内核差异大 |
| `tun.udp-timeout` | `300` s | 未写 | `120`（节电/省 NAT 表） | 太短会影响语音/游戏长 UDP |
| `sniffer` | 关闭 | 开（缺 QUIC/skip-domain） | 见 §3.1 | — |
| `log-level` | `info` | `info` | 保持 `info`（不要 `debug`，否则 `/debug/pprof` 开且日志暴涨） | `YamlExporter.kt:173` |
| `rule-providers.*.format` | `yaml` | 未写（全 classical yaml） | 大集用 `mrs`（domain/ipcidr） | §3.1 |

### 4.3 App 侧（Kotlin / Compose / 守护）

| 耗电/卡顿点 | 证据 | 改法 |
| --- | --- | --- |
| `watchThread` 每 2 s `GET /connections` + 4 s 没流量时补一次 `/traffic`，不看息屏 | `core/engine/MihomoEngine.kt:400-425` | 用 `PowerManager.isInteractive` + `ProcessLifecycleOwner.get().lifecycle.currentState` 门控：息屏/后台 15–30 s（或停止轮询），亮屏立即可见时补一帧；`/traffic` 的 WebSocket 在息屏时 `cancel()`（`startStreaming` `:392-398`） |
| Root 守护每 10 s 两次 `dumpsys activity services`（第 433-437 行每 3 轮一次 + 第 440 行每轮一次） | `res/raw/qingyu_remote_daemon.sh:237-240,432-440` | `app_service_alive()` 改成 `pidof cc.tanin.qingyu`（或读 `/proc`），只在连续 3 轮不在时才 `am start`；`dumpsys` 只在需要诊断时跑 |
| 远程心跳 10 s 恒定（息屏也 10 s） | `core/remote/QingyuRemoteService.kt:86,228-238` | 用 `PowerManager.isInteractive` 区分：亮屏 10 s / 息屏 30–60 s（仍保底退避 3→5→15→30 s）；网络切换仍由 `NetworkCallback` 唤醒（已有 `:387-409`） |
| 远程快照每 10 s 带最多 100 条连接 + 100 条日志 | `core/remote/RemoteSnapshot.kt:63-94` | 连接只发前 10 + 只在变化时发；日志只发最近 30；减上行与 4G 唤醒 |
| Compose 顶层收集整份 `AppState` | 各屏幕 `viewModel.state.collectAsState()`；`QingyuRoot` 已只收 theme/haptics（`MainActivity.kt:185-191` ✓） | 屏幕内用 `state.map { … }.distinctUntilChanged()` 或 `derivedStateOf`；在 `LazyColumn` 保留 `key`（已有）；`trafficHistory` 每秒追加导致仪表盘重组（`ViewModel.kt:394-397`）→ 历史曲线用 `graphicsLayer`/独立小 composable 收集 |
| Compose 编译器 | Kotlin 2.0.21 → **strong skipping 默认开启**（`developer.android.com/develop/ui/compose/performance/stability/strongskipping`）✓；模型全 `@Immutable` ✓ | 打开 `composeCompiler { reportsDestination / metricsDestination }` 查哪些 composable 被标记 unstable/skippable；读 `derivedStateOf`/`remember` 规则；加 Baseline Profiles（`androidx.baselineprofile`）覆盖启动 + 5 个 Tab 切换 |
| 测量工具 | — | Android Studio Layout Inspector（recomposition count）；`adb shell dumpsys gfxinfo cc.tanin.qingyu framestats`；Perfetto system trace（Compose trace markers 在 Kotlin 2.0.20+ 默认开）；`adb shell dumpsys meminfo cc.tanin.qingyu`、`adb shell dumpsys cpuinfo` |
| APK/安装包 | 内置 68 MB `libmihomo.so` 压缩后 APK ~26 MB（`app/build.gradle.kts:83-93`） | 已经 R8 + resource shrink + 仅 arm64 ✓；`extractNativeLibs=true` 是 exec 所必需；不必再折腾 |

---

## 5. 验收清单（真机 10 分钟可跑完，给 0.3.7 / 0.4.0 / 0.5.0 当门禁）

> 手机端准备：装 Termux（或轻羽自带「诊断」里增加一个「一键自检」按钮把下面 curl 包成按钮）。控制器 secret 在 `filesDir/mihomo/controller.secret`（Root 模式 `su -c cat /data/data/cc.tanin.qingyu/files/mihomo/controller.secret`；免 Root 用「导出诊断」显示一次）。
> 先在 Termux 设置：`S=$(cat /data/data/cc.tanin.qingyu/files/mihomo/controller.secret); C="curl -s -H Authorization:Bearer\ $S http://127.0.0.1:9090"`（免 Root 需 debug 包 `run-as cc.tanin.qingyu`）。

### 5.1 协议连通性（每个协议 1 分钟）

| 步骤 | 命令 / 操作 | 通过标准 |
| --- | --- | --- |
| 1. 内核活着 | `curl -s http://127.0.0.1:9090/version -H "Authorization: Bearer $S"` | 返回 `{"meta":true,"version":"v1.19.36"}` |
| 2. 无认证被拒 | `curl -i http://127.0.0.1:9090/version` | 401 |
| 3. 节点列表类型 | `curl -s .../proxies | jq '.proxies[] | select(.type!="Selector") | .type'` | Reality 节点显示 `Vless`、hy2 显示 `Hysteria2`、TUIC 显示 `Tuic`、AnyTLS 显示 `AnyTls`、XHTTP 显示 `Vless` 且无「解析失败」日志 |
| 4. 单节点实测 | `curl -s ".../proxies/<URL编码节点名>/delay?url=https://cp.cloudflare.com/generate_204&timeout=5000"` | 返回 `{"delay": 50}` 之类；**重点看 `/logs`（或 DiagLog）里失败原因**：`REALITY: …` → SNI/公钥错；`tls: …` → sni 字段写错（VLESS 写在 `sni:` 的 Bug）；`i/o timeout` → 端口/防火墙；`invalid user` → uuid/password 错 |
| 5. 真实流量走对节点 | 浏览器开 `https://www.cloudflare.com/cdn-cgi/trace`（或 `https://myip.ipip.net`），然后 `curl -s .../connections | jq '.connections[].chains'` | `chains` 含目标节点名；`/connections` 里该连接的 `rule` 是预期的规则（如 `Match`/`DomainSuffix`） |
| 6. Reality 专项 | 用同一组 `pbk/sid/sni/flow` 在电脑/前一个可用客户端对照；把 `sni` 改错一位应失败 | 改对成功、改错失败，证明 SNI 真的在用（验证 §0#6 修复） |
| 7. hy2 端口跳跃 | `ports` 节点用 `ufw`/路由器抓包看目标端口在 `20000-20050` 间变化；`up/down` 留空 vs 填 `30 Mbps/200 Mbps` 各测一次延迟与速度 | 留空走 BBR 正常；填了走 Brutal 速度达到声明值（且不把家里 Wi-Fi 打爆） |
| 8. TUIC / XHTTP / gRPC 往返 | 导入 `tuic://` / `vless://…type=xhttp…` / `vless://…type=grpc&serviceName=…` 三种 URI，再导入同一节点的 Clash YAML，各连一次 | 两种入口都出现在 `/proxies`，实测 delay 都成功；Clash YAML 往返后 `network` 没变 `tcp` |
| 9. 导出 YAML 字段检查 | 轻羽「YAML 预览」：VMess/VLESS 节点必须出现 `servername:`（**不是 `sni:`**）；gRPC 有 `grpc-service-name:`；hy2 有 `ports/hop-interval/sni/up/down`；AnyTLS 无 `reality-opts`；`ipv6` 与界面「IP 模式」一致 | 逐项肉眼对 |

### 5.2 DNS 泄露 / Fake-IP / IPv6 泄露（3 分钟）

| 步骤 | 操作 | 通过标准 |
| --- | --- | --- |
| 1. 私人 DNS 关闭 | 系统设置 → 网络 → 私人 DNS = 关闭（或 `adb shell settings get global private_dns_mode`） | `off`；非 `off` 时轻羽诊断应黄色提示（R2 R-14） |
| 2. DNS 泄露 | 浏览器（走代理）开 `https://dnsleaktest.com`（Extended test）+ `https://browserleaks.com/dns` | 解析器全部是节点的境外 DNS / 你配置的 DoH；**不出现**运营商 DNS |
| 3. 内核侧 DNS 自检 | `curl -s ".../dns/query?name=www.google.com&type=A"`（`wiki…/api/`） | 返回 `Answer` 里的 IP 不是污染 IP；`GET /configs` 看 `ipv6`/`dns` 生效值 |
| 4. Fake-IP 过滤 | 手机连一个需要 captive portal 的 Wi-Fi，或 `curl -s -x http://127.0.0.1:7890 http://captive.apple.com`；看 `/connections` 里 `captive.apple.com` 是否真实解析（非 198.18.x.x） | 门户页能弹出；`fake-ip-filter` 生效 |
| 5. 微信/推送/投屏 | 微信发消息、iPhone 推送、AirPlay/投屏、米家设备 | 正常；异常时看 sniffer `skip-domain` 是否命中 `Mijia Cloud`/`+.push.apple.com`（§3.1） |
| 6. IPv6 泄露 | 浏览器开 `https://test-ipv6.com`、`https://ipv6-test.com`；`adb shell ip -6 addr show tun0`（Root）或看 `/configs` | 界面选「仅 IPv4」时网站显示无 IPv6、`ipv6: false`、`tun0` 无 v6；选「双栈」时 IPv6 站点正常、`ipv6: true` 且有 `inet6-address`（验证 §0#8 修复） |

### 5.3 安全门禁（每次发版前 3 分钟）

| 步骤 | 命令 / 操作 | 通过标准 |
| --- | --- | --- |
| 1. 深链确认 | `adb shell am start -a android.intent.action.VIEW -d "qingyu://off"`；`... -d "qingyu://import?url=https://example.com/a.yaml"` | 必须弹确认框 / 拒绝；不弹框直接断网或导入 = 不通过 |
| 2. 控制器 CORS | Termux：`curl -i -X OPTIONS http://127.0.0.1:9090/proxies -H "Origin: https://evil.example" -H "Access-Control-Request-Method: PUT" -H "Access-Control-Request-Headers: authorization"` | 响应**不包含** `Access-Control-Allow-Origin: *` / `Access-Control-Allow-Private-Network: true` |
| 3. 7890 无认证 | `curl -i -x http://127.0.0.1:7890 http://example.com` | 无 `Proxy-Authorization` 时应 407（开启 authentication 后）；`allow-lan` 时从另一台设备 `curl -x http://手机IP:7890` 也必须 407 |
| 4. 导入 YAML 注入 | 粘贴一份带 `listeners: [{name: x, type: http, port: 18080, listen: 0.0.0.0}]` 与 `external-doh-server: /dns-query` 的 YAML，启动 | 日志提示已剥离；`curl http://手机IP:18080` 不通；`http://127.0.0.1:9090/dns-query?name=a.com` 不可免密 |
| 5. 清单/组件 | `adb shell dumpsys package cc.tanin.qingyu | grep -E "exported|dataExtractionRules"` 或 `apkanalyzer manifest print` | 只有 `MainActivity` + 4 个 alias + `BootReceiver` 是 `exported=true`；VpnService/RemoteService/FileProvider `exported=false`；有 `dataExtractionRules` |
| 6. 备份 | 新机「数据迁移」/`adb shell bmgr backupnow cc.tanin.qingyu`（或看 manifest） | 不携带 DataStore（remoteDeviceToken、订阅、节点密码） |
| 7. 更新校验 | 把自定义镜像指向一个返回「改过的 APK / 改过的 .gz」的本地服务器，走镜像下载 | 必须在校验步骤失败并拒绝安装/启动（验证 §1.1） |
| 8. 守护凭据 | `adb shell su -c "ps -A -o PID,ARGS | grep curl"` 抓 10 秒 | 看不到 `Bearer …` 明文（改 `-K` 后） |
| 9. MITM 未开启确认 | 设置里 `rootOpts.mitm/sysCa` 打开后检查：无自签 CA 进系统库（`ls /apex/com.android.conscrypt/cacerts | grep -v 系统`）、无 0.0.0.0 监听 | 不满足说明真有 MITM 代码且无防护 = 不通过 |

### 5.4 电量 / 内存 / 流畅度（30 分钟实测）

| 步骤 | 操作 | 通过标准 |
| --- | --- | --- |
| 1. 内存峰值 | 连接 + 刷 2 分钟视频 + 开 10 个 App，`watch 'curl -s -H "Authorization: Bearer $S" http://127.0.0.1:9090/memory'` 与 `adb shell dumpsys meminfo cc.tanin.qingyu | grep TOTAL` | mihomo `inuse` 稳定在 `GOMEMLIMIT` 内（如 ≤128 MiB）且不持续爬升；App 进程 PSS 不因息屏增长 |
| 2. 息屏轮询 | 亮屏看 `/logs` 有无连接查询间隔；息屏 5 分钟后开 Perfetto（或 `adb shell dumpsys cpuinfo | grep qingyu`） | 息屏期间 `qingyu-mihomo-watch` 不再每 2 s 唤一次；CPU 占比 < 2% |
| 3. 30 分钟续航 | `adb shell dumpsys batterystats --reset` → 息屏挂 VPN 30 分钟 → `adb shell dumpsys batterystats | grep -A25 "cc.tanin.qingyu"`；看 `wakeups`、`cpu time`、`mobile radio active` | 目标：30 分钟耗电 ≤ 1.5%（= 3%/h）；`dumpsys activity services`/`dumpsys` 不应在 top wakeups（改 pidof 后） |
| 4. 远程心跳 | 中继端看心跳时间戳 | 亮屏 10 s、息屏 ≥ 30 s；切 Wi-Fi/蜂窝后 < 3 s 恢复一次心跳 |
| 5. Compose 流畅度 | 5 个 Tab 来回切 + 滚动 100 节点 + 连接页滚动：`adb shell dumpsys gfxinfo cc.tanin.qingyu`（看第 95/99 百分位 + jank）或 Perfetto | 掉帧 < 5%；切 Tab 无回收站重绘尖刺；节点测速时列表不乱跳（R2 C-14/C-15） |
| 6. 规则集加载 | 打开含 1 个 10 万行 `.list` 的规则集：看启动耗时（`GET /version` 就绪）与 `/memory` | 用 `.mrs` 后加载 < 1 s、内存增量 < 10 MiB；用 yaml classical 对照记录基线 |

### 5.5 QuickJS 沙箱（0.5.0 起）

| 用例 | 预期 |
| --- | --- |
| `while(true){}` | 在 `evaluationTimeoutMillis`（如 10 000 ms）内被 `QuickJsInterruptedException` 终止，主线程不卡 |
| `new Array(1e9).fill(1)` / 递归爆栈 | 触发 `memoryLimit` / stack 错误；runtime 被销毁，下次脚本正常 |
| `typeof fetch / require / setTimeout / eval` | 全部 `undefined`（或被禁） |
| `$persistentStore.write("v","k")` → `read("k")` | 返回 `"v"`；换脚本 hash 读不到 |
| `$httpClient.get({url:"https://example.com"}, cb)` | cb 收到 `(null, {status:200,...}, "<html>")`；超时 5 s 可配 |
| `$done()` 在 cron 脚本 | 结束执行、runtime 释放 |
| 无 MITM 时 `http-request` 脚本 | 明确显示「需开启 MITM（未实现）/ 已在日志提示跳过」，不假装执行 |

### 5.6 版本门禁（用清单管住三版）

- **0.3.7（热修）**：必须过 §5.3 的 1–8、§5.1 的 1/2/4/9、§5.2 的 2/6。安全项（深链确认、控制器 CORS、strip 托管扩容、更新验签/换密钥方案落地）不过不发。
- **0.4.0（真 VPN / 全协议主线）**：加过 §5.1 全部、§5.2 全部、§5.4 的 1/2/3。
- **0.5.0（MITM / 脚本 / .mrs）**：加过 §5.5 全部；MITM 开启必须单独走 §1.5（CA 安装验证：`ls /apex/com.android.conscrypt/cacerts | grep <hash>.0` 在 App 进程命名空间可见 + 断开关闭即卸载 + 私钥未落明文）。

---

## 6. 来源清单（本轮实读）

**轻羽代码（均 `projects/qingyu/android/app/src/main/` 下，或 `projects/qingyu/relay/`）：**
`AndroidManifest.xml`、`res/xml/network_security_config.xml`、`res/xml/file_paths.xml`、`res/raw/qingyu_remote_daemon.sh`、`../build.gradle.kts`、`java/cc/tanin/qingyu/MainActivity.kt`、`core/engine/MihomoEngine.kt`、`core/engine/CoreUpdater.kt`、`core/engine/CustomYaml.kt`、`core/engine/RuntimeGuardrails.kt`、`core/remote/QingyuRemoteService.kt`、`core/remote/RemoteCommandExecutor.kt`、`core/remote/RemoteSanitizer.kt`、`core/remote/RemoteSnapshot.kt`、`core/remote/RemoteRuntime.kt`、`core/remote/RemoteController.kt`、`core/remote/RootDaemonInstaller.kt`、`core/remote/BootReceiver.kt`、`core/root/RootManager.kt`、`core/vpn/QingyuVpnService.kt`、`core/net/UpdateChannels.kt`、`core/net/UpdateManager.kt`、`core/net/SubscriptionFetcher.kt`、`core/net/RelayDns.kt`、`core/net/SmartHttp.kt`、`core/loon/UriParser.kt`、`core/loon/YamlExporter.kt`、`core/loon/LoonConfConverter.kt`、`core/parser/UniversalResourceParser.kt`、`core/model/Models.kt`、`core/model/Defaults.kt`、`ui/QingyuViewModel.kt`（导入/远程/日志段）、`ui/screens/DiagLogScreen.kt`、`ui/screens/McpScreen.kt`、`relay/worker/worker.js`。

**mihomo v1.19.36 与官方 wiki（2026-12-27 抓取）：**
- 全局配置 / CORS / GOMEMLIMIT 无关项：<https://wiki.metacubex.one/config/general/>、<https://raw.githubusercontent.com/MetaCubeX/mihomo/Meta/docs/config.yaml>
- 默认配置注释原文（`external-controller-cors`、`stack: mips`、`sniffer` 等）：同上 `docs/config.yaml`
- VLESS：<https://wiki.metacubex.one/config/proxies/vless/>；源码 struct：<https://raw.githubusercontent.com/MetaCubeX/mihomo/v1.19.36/adapter/outbound/vless.go>
- VMess：<https://wiki.metacubex.one/config/proxies/vmess/>；Trojan：<https://wiki.metacubex.one/config/proxies/trojan/>
- TLS（`sni/servername`、`fingerprint`、`client-fingerprint`、`reality-opts`、`ech-opts`）：<https://wiki.metacubex.one/config/proxies/tls/>
- 传输层（ws/grpc/h2/http/xhttp 全字段）：<https://wiki.metacubex.one/config/proxies/transport/>
- Hysteria2：<https://wiki.metacubex.one/config/proxies/hysteria2/>；TUIC：<https://wiki.metacubex.one/config/proxies/tuic/>；AnyTLS：<https://wiki.metacubex.one/config/proxies/anytls/>；Mieru：<https://wiki.metacubex.one/config/proxies/mieru/>
- 通用字段（udp 默认值、smux 等）：<https://wiki.metacubex.one/config/proxies/>
- TUN（stack=mips、strict-route、inet6-address、congestion-controller）：<https://wiki.metacubex.one/config/inbound/tun/>
- 入站 / listeners（SSRF 与局域网暴露面）：<https://wiki.metacubex.one/config/inbound/>、<https://wiki.metacubex.one/config/inbound/listeners/>
- 规则与逻辑规则：<https://wiki.metacubex.one/config/rules/>；语法（通配符/锚点/端口范围）：<https://wiki.metacubex.one/handbook/syntax/>
- `.mrs` / rule-providers（format、path 限制 HomeDir、size-limit、convert-ruleset）：<https://wiki.metacubex.one/config/rule-providers/>
- proxy-providers（url/path/health-check/override/override-expr）：<https://wiki.metacubex.one/config/proxy-providers/>
- sniffer（`override-destination` 默认值、`skip-domain` 示例）：<https://wiki.metacubex.one/config/sniff/>
- DNS（default-nameserver、fallback-filter、respect-rules、fake-ip 等）：<https://wiki.metacubex.one/config/dns/>
- API（`/memory`、`/dns/query`、`/configs`、`/proxies/{name}/delay`、`/restart`、`/upgrade`、`/debug/pprof`）：<https://wiki.metacubex.one/api/>
- mrs 实现：<https://github.com/metacubex/mihomo/blob/v1.19.35/rules/provider/domain_strategy.go>、<https://github.com/metacubex/mihomo/blob/v1.19.30/component/trie/domain_set.go>、<https://github.com/metacubex/mihomo/blob/v1.18.8/rules/provider/mrs_reader.go>、<https://deepwiki.com/nekrozis/mihomo/7.2-rule-providers-and-strategies>
- 配置结构（Go struct 字段名）：<https://raw.githubusercontent.com/MetaCubeX/mihomo/v1.19.36/config/config.go>

**Android / 安全 / 性能 / 脚本：**
- Android 12 备份/设备迁移行为变更（`allowBackup=false` 不保证禁用 D2D、`dataExtractionRules`）：<https://developer.android.google.cn/about/versions/12/behavior-changes-12>、<https://developer.android.google.cn/guide/topics/manifest/application-element>、<https://stackoverflow.com/questions/70365809/>
- Android 14 系统 CA（APEX conscrypt、nsenter、post-fs-data）：<https://httptoolkit.com/blog/android-14-install-system-ca-certificate/>、<https://httptoolkit.com/blog/android-14-breaks-system-certificate-installation/>、<https://github.com/AdguardTeam/adguardcert/pull/45>
- Chrome Local Network Access（142 起权限弹窗；PNA 已弃）：<https://developer.chrome.com/blog/local-network-access>、<https://developer.chrome.com/docs/modern-web-guidance/guides/security/local-network-access>、<https://groups.google.com/a/chromium.org/g/blink-dev/c/cwu_RUmBpzY>
- Go 运行时环境变量（`GOGC`、`GOMEMLIMIT`）：<https://pkg.go.dev/runtime#hdr-Environment_Variables>
- Compose 性能（Baseline Profiles、稳定度、strong skipping 默认开启于 Kotlin 2.0.20）：<https://developer.android.com/develop/ui/compose/performance>、<https://developer.android.google.cn/develop/ui/compose/performance/stability/strongskipping>、<https://kotlinlang.org/docs/whatsnew2020.html>
- Loon 脚本类型（http-request/http-response/cron/network-changed/generic、默认超时 10 s / 200 s）：<https://github.com/Loon0x00/LoonManual/blob/master/docs/cn/script.md>
- Loon Script API（`$loon/$script/$config/$persistentStore/$notification/$httpClient/$done/$environment`）：<https://github.com/Loon0x00/LoonExampleConfig/blob/master/Script/script_API.md>、<https://nsloon.com.cn/script-api>、<https://nsloon.com.cn/script>
- QuickJS 官方文档（`JS_SetMemoryLimit` / `JS_SetMaxStackSize` / `JS_SetInterruptHandler`）：<https://github.com/bellard/quickjs/blob/master/doc/quickjs.texi>
- QuickJS Android 绑定：<https://github.com/dokar3/quickjs-kt>（`evaluationTimeoutMillis`、`interruptEvaluation`、`memoryLimit`、`maxStackSize`、`memoryUsage`；DeepWiki <https://deepwiki.com/dokar3/quickjs-kt/4.1-quickjs-class>）、<https://github.com/taoweiji/quickjs-android>

---

## 7. 一句话给下一步

**0.3.7 先把「不被人冒充、不被人静默改配置」立住**（§0 #1–#5：验签/换密钥、深链确认、CORS 与托管剥离、dataExtractionRules）；**0.4.0 再修协议字段级 Bug 与全协议补齐**（§0 #6–#8、#10、#11、#15 → §2.4 清单）；**性能/续航/QuickJS/.mrs 按 §4、§3 的配方进 0.4.x–0.5.0**，每一版发版前把 §5 对应清单跑一遍，用数字说话。
