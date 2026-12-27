# 轻羽 Android · 架构说明（v0.3.6）

> 适用代码：`cc.tanin.qingyu` **0.3.6**（`versionCode 14`，仓库 `Tanin4527/QINGYU`）。
> 本文档只写**当前代码里真实存在的东西**；尚未实现或仅规划的部分都会明确标注「未实现 / 规划中」。
> 想认领任务请看 [`TASK-BOARD.md`](TASK-BOARD.md)；想参与协作请看 [`CONTRIBUTING.md`](CONTRIBUTING.md)；两份只读审计报告见 [`docs/`](docs/)。

---

## 1. 一页概览

| 项 | 当前值 |
| --- | --- |
| 语言 / UI | Kotlin 2.0.21 + Jetpack Compose（Material 3，Compose BOM 2024.11.00，iOS 27 Liquid Glass 风格） |
| 包名 | `cc.tanin.qingyu` |
| SDK | `minSdk 26`（Android 8.0）/ `targetSdk 35` / `compileSdk 35`，AGP 8.7.3，JDK 17，Gradle 8.10.2 |
| ABI | 仅 `arm64-v8a` |
| 代理内核 | `MetaCubeX/mihomo` **v1.19.36** 官方 `mihomo-android-arm64-v8-*.gz`（CI 下载、解压为 `jniLibs/arm64-v8a/libmihomo.so`，**不是** git 里的文件） |
| 内核启动方式 | 以**独立可执行文件** `exec` 启动（Root 走 `su -c`；免 Root 以 App 私生子进程启动），**还没有** 进程内 JNI 库 |
| 持久化 | Jetpack DataStore Preferences（`qingyu_store` → `app_state_v1` 存整份 `AppState` JSON）+ `filesDir/mihomo/` 下的 YAML / 内核二进制 |
| 构建 | GitHub Actions `.github/workflows/build-apk.yml`：`sanity_check` → 拉 mihomo → `assembleRelease`（R8）+ `assembleDebug` → 上传 APK artifact |
| 远程诊断 | 自建 Cloudflare Worker 中继（`qingyu-relay`，不在本仓库）+ App 前台服务心跳 + Root `service.d` 守护（可选） |

### 1.1 分层关系

```text
┌──────────────────────────────────────────────────────────────────────┐
│ UI 层  ui/QingyuNavHost + ui/screens/* + ui/components/Glass.kt     │
│        （5 个底部 Tab + 20+ 个全屏子页，全部只读 ui/QingyuViewModel） │
└───────────────▲──────────────────────────────────────────────────────┘
                │ StateFlow<AppState> / 操作回调
┌───────────────┴──────────────────────────────────────────────────────┐
│ 状态层  ui/QingyuViewModel（StateFlow<AppState> + 全部用户操作）      │
│         读/写 core/data/ConfigStore（DataStore ≥ QingyuApp.latestState）│
└───────┬───────────────────────┬──────────────────────┬───────────────┘
        │                       │                      │
┌───────▼─────────────┐ ┌───────▼─────────────┐ ┌──────▼──────────────┐
│ 连接层               │ │ 配置 / 导入层        │ │ 网络 / 更新层        │
│ core/vpn/           │ │ core/loon/          │ │ core/net/           │
│  QingyuVpnService   │ │  YamlExporter       │ │  RelayDns (SafeDns) │
│ core/engine/        │ │  LoonConfConverter  │ │  SmartHttp          │
│  MihomoEngine       │ │  UriParser          │ │  SubscriptionFetcher│
│  MihomoApiClient    │ │  RouteTester        │ │  UpdateManager      │
│  RuntimeGuardrails  │ │  DefaultTemplate    │ │  UpdateChannels     │
│  SubscriptionMerger │ │ core/parser/        │ │  UpdateNotifier     │
│  ProfileManager /   │ │  UniversalResource- │ │ core/engine/        │
│  ProfileUiSync      │ │  Parser             │ │  CoreUpdater        │
│  CoreUpdater        │ │ core/model/         │ └─────────────────────┘
│ core/root/          │ │  Models / Defaults  │
│  RootManager        │ └─────────────────────┘
└─────────┬───────────┘
          │ exec + REST(127.0.0.1:9090, Bearer secret)
┌─────────▼───────────────────────────────────────────────────────────┐
│ mihomo 内核（libmihomo.so，v1.19.36）                                │
│  Root：tun.enable + /dev/tun 直开；免 Root：仅 mixed-port 7890        │
└─────────────────────────────────────────────────────────────────────┘

旁路：core/remote/*（QingyuRemoteService 心跳 → 中继 → 白名单指令 → 回执）
      core/icon/AppIconManager（4 套桌面图标 alias）
```

---

## 2. 目录与包职责

> 路径均相对 `app/src/main/java/cc/tanin/qingyu/`（另有说明除外）。main 源里共 65 个 `.kt`，`app/src/test/` 下 10 个单测文件。

| 包 | 关键文件 | 职责（v0.3.6 现状） |
| --- | --- | --- |
| 根 | `QingyuApp.kt` | `Application`：持有全局唯一 `ConfigStore`、内存里的 `latestState` / `stateLoaded`（VpnService 启动内核时不必等 DataStore 异步读盘）。 |
| 根 | `MainActivity.kt` | edge-to-edge 宿主；注册 `qingyu://` 深链（`on` / `off` / `mode` / `import` / `node` / `update`）；VPN 授权（`VpnService.prepare`）；接收 VPN 状态广播。 |
| `core/model` | `Models.kt` · `Defaults.kt` | 所有数据类：`AppState`、`NodeItem`、`ProxyGroup`、`RuleItem`、`RuleSetItem`、`SubItem`、`HostMapEntry`、`RewriteRule`、`ScriptItem`、`PluginItem`、`ChainItem`、`FilterItem`、`SsidRule`、`SsidTrigger`、`McpConfig`、`TailscaleConfig`、`DnsConfig`、`GeneralConfig`、`RootOptions`、`RunMode(VPN/ROOT)`、`UpdateChannel(AUTO/PROXY/MIRROR/DIRECT)`；`Defaults` 是与原型对齐的默认示例数据（`example.com` 占位，不含真实凭据）。 |
| `core/data`（存储层） | `ConfigStore.kt` | DataStore Preferences：整份 `AppState` JSON 存在 `qingyu_store` 的 `app_state_v1` 键；加载/保存都走 `normalize()` 兜底（非法枚举回落、补齐内置节点、非法引用清理）。`coerceInputValues = true`。 |
| `core/vpn` | `QingyuVpnService.kt` | `VpnService` 前台服务（通知渠道 `qingyu_vpn` / id 1001，`specialUse` 类型）：服务级协程 + `lifecycleMutex` 串行执行启动/停止；Root 模式向 `RootManager.requestRoot()` 要授权后启动内核；免 Root 模式建立**占位 TUN**（`172.19.0.1/30`，无路由、无 DNS，只排除自身和 5 个示例包），再启动内核；内核 `/version` 就绪才广播 `connected=true`。 |
| `core/engine` | `CoreEngine.kt` | `CoreEngine` 接口（`start(state, tunFd)` / `stop()` / `isRunning()` / `queryTraffic()` / `close()`）、`TrafficSnapshot`、`DiagLog`（诊断日志 300 条环形缓冲，`StateFlow`）。 |
| `core/engine` | `MihomoEngine.kt` | 真内核实现：写运行时 `config.yaml`（原子替换）→ 选候选二进制（热更内核优先、内置 `libmihomo.so` 兜底）→ Root `su -c` / 免 Root `ProcessBuilder` 启动 → 轮询 `GET /version` 就绪 → `/traffic` 长流 + `/connections` 每 2 秒轮询 → 异常退出回调。含 `MihomoRuntime`（进程级运行态：running / version / status / error / traffic / connections / api）。 |
| `core/engine` | `MihomoApiClient.kt` | 本机 mihomo REST 控制器客户端（`http://127.0.0.1:9090`，每次带 `Authorization: Bearer <secret>`）：`/version`、`/traffic`、`/connections`、`/proxies`、`PUT /proxies/{group}`、`GET /proxies/{node}/delay`、`/configs`。 |
| `core/engine` | `RuntimeGuardrails.kt` | 纯 Kotlin 防呆护栏：`tun.exclude-package` 强制含 `cc.tanin.qingyu`、`rules:` 顶部置顶中继域名 `DIRECT`、`auditConfig`（真实节点 / providers / 示例占位识别）、`preflightDecision`（启动前预检）、`versionDisplay`。 |
| `core/engine` | `SubscriptionMerger.kt` | Loon 式「配置壳（`proxy-providers` / ≤2 本地节点模板）+ 订阅池（订阅解析出的真实节点）」自动合体。 |
| `core/engine` | `ProfileManager.kt` · `CustomYaml.kt` | 多配置档案：`filesDir/mihomo/profiles/<id>.yaml` + `profiles.json`；当前生效档案复制为 `filesDir/mihomo/custom_config.yaml`。 |
| `core/engine` | `ProfileUiSync.kt` | 从生效档案的 YAML 原文解析真实 `proxy-groups:` / `rules:`，单向同步到界面 `AppState.groups / rules / groupSelections`（不回写档案原文）。 |
| `core/engine` | `CoreUpdater.kt` | 内核独立热更新（Stable `releases/latest` 302 / Alpha `Prerelease-Alpha`）：下载 `mihomo-android-arm64-v8-*.gz` → ELF 魔数 + 体积校验 → 原子替换 `filesDir/mihomo/core/mihomo`（Android 10+ 免 Root 不可 `execve`，启动失败自动回落内置内核）。 |
| `core/loon` | `YamlExporter.kt` | 原型 `buildYaml()` 的 Kotlin 移植：把 `AppState` 导出成 mihomo YAML（proxies / proxy-groups / rule-providers / rules / hosts / dns / tun / allow-lan / ipv6 / mode；Loon 专有项写注释）。 |
| `core/loon` | `LoonConfConverter.kt` | Loon `.conf` → mihomo YAML 转换器：零静默丢弃，不支持项写入 `ConversionReport.warnings` 在导入页展示。 |
| `core/loon` | `UriParser.kt` | 分享链接解析：`ss://` · `vmess://` · `vless://` · `trojan://` · `hysteria2://`（`hy2://`），纯本地。 |
| `core/loon` | `RouteTester.kt` | 路由命中测试（域名 / 通配符 / CIDR / 端口 / 逻辑规则 / Host Map 的本机求值）。 |
| `core/loon` | `DefaultTemplate.kt` | 内置默认可运行 mihomo 模板 YAML。 |
| `core/parser` | `UniversalResourceParser.kt` | 万能资源解析：Clash/Mihomo YAML、Base64（URL-safe / 缺 `=`）、纯文本 URI、SIP008 JSON、Loon/Surge `[Proxy]` 行、Quantumult X 行 → `NodeItem`；过滤机场提示类假节点。 |
| `core/net` | `RelayDns.kt` | 安全 DNS：`isPoisonedIp()` 识别污染地址、过滤污染并 IPv4 优先、`SafeDns : okhttp3.Dns`（系统 DNS 不干净时回退 DoH 223.5.5.5 / 1.1.1.1）。 |
| `core/net` | `SmartHttp.kt` | 本机 `127.0.0.1:7890` 探测（`LocalProxy`）+ 路由规划（`RoutePlanner` / `RouteChannel`）+ 直连失败自动切备用通道。 |
| `core/net` | `SubscriptionFetcher.kt` | OkHttp 拉订阅（主 UA `clash-verge/v1.7.7`，无法识别时换 `Loon/3.5.5` 重试）+ `Subscription-Userinfo` 解析。 |
| `core/net` | `UpdateManager.kt` · `UpdateChannels.kt` · `UpdateNotifier.kt` | 应用内更新：GitHub Releases 检查 → 按用户选择的 `UpdateChannel`（自动 / 本机代理 / 5 大镜像 + 自定义 / 直连）下载 APK → `.part` 断点续传 → 安装；镜像测速；远程 `check_update` 通知。 |
| `core/root` | `RootManager.kt` | Root 能力：`requestRoot()`（`su -c id`，最长 30 秒，主动弹 Magisk/KernelSU 授权）、`checkRoot()`、系统 CA / TPROXY 的**计划文本**（不执行）、Pinning 绕过名单。 |
| `core/remote` | `QingyuRemoteService.kt` · `RemoteSnapshot.kt` · `RemoteSanitizer.kt` · `RemoteCommandExecutor.kt` · `RemoteRuntime.kt` · `RemoteController.kt` | 远程诊断 / 白名单控制前台服务（通知渠道 `qingyu_remote` / id 1002）：~10 秒心跳（失败退避 3→5→15→30 秒）、`NetworkCallback` 网络切换即唤醒、直连 `Proxy.NO_PROXY` + `SafeDns`（失败切本机代理）；心跳只上传**脱敏**快照；执行中继下发的白名单指令并 `ack`。 |
| `core/remote` | `RootDaemonInstaller.kt` · `BootReceiver.kt` | Layer 2 Root 守护：`su -c` 把 `res/raw/qingyu_remote_daemon.sh` 写到 `/data/adb/service.d/99-qingyu-remote.sh`，中继地址/设备令牌写 `/data/adb/qingyu/remote.env`（`chmod 600`）；开机广播拉起远程服务（`remoteEnabled` 且已配置时）。 |
| `core/icon` | `AppIconManager.kt` | 4 套图标（dark / light / glass / gold）经 `activity-alias` 切换，任何时刻只启用 1 个。 |
| `ui` | `QingyuViewModel.kt` | 单一 ViewModel（约 2,589 行）：`StateFlow<AppState>` + 所有操作（持久化、节点/规则/订阅/档案/设置/导入/测速/更新/远程/重置）。**架构债：后续应拆分为多个 Controller**（见 TASK-BOARD `C-13`）。 |
| `ui` | `QingyuNavHost.kt` | Scaffold + 底部 5 Tab（`home` / `policy` / `rules` / `nodes` / `settings`）+ 子页路由；无过渡动画防切 Tab 叠影。 |
| `ui/components` · `ui/screens` · `ui/theme` | `Glass.kt`、`Haptics.kt`、`QyPullRefresh.kt`、`PolicyPicker.kt`、`ConnectPreflightDialog.kt`、`NotificationPermissionBanner.kt`；各 `*Screen.kt` | iOS 27 Liquid Glass 组件与各页面。 |
| 资源 | `app/src/main/res/raw/qingyu_remote_daemon.sh`、`res/xml/network_security_config.xml`、`mipmap-*` | Root 守护脚本；仅放行 `127.0.0.1` / `localhost` 明文（本机控制器）；4 套图标位图。 |

### 2.1 界面路由一览

- 底部 Tab（顺序可调）：`home`（仪表盘）、`policy`（策略）、`rules`（规则）、`nodes`（节点）、`settings`（设置）
- 子页：`connections`、`remote_control`、`root_mode`、`uri_import`、`yaml_preview`、`diag_log`、`dns`、`general`、`extensions`、`per_app`、`wifi_auto`、`network_switches`、`app_icon`、`appearance_theme`、`software_update`、`data_reset`、`import_yaml`、`ai_mcp`、`tailscale`、`core_manage`
- 深链（`AndroidManifest.xml` 注册 `qingyu://`，`MainActivity.handleDeepLink()`）：`on` / `off` / `mode?v=rule|global|direct` / `import?url=…` / `node?id=…` / `update`

---

## 3. 数据流

### 3.1 启动

```text
QingyuApp.onCreate → ConfigStore(this)；latestState = AppState()（示例占位）；DiagLog("APP", 启动)
MainActivity.onCreate → setContent { QingyuNavHost(viewModel) }
QingyuViewModel.init → viewModelScope(IO)：store.state.first() → _state = 真实状态；QingyuApp.updateState(...)
   └─ 冷启动若 state.useCustomYaml：ProfileUiSync 从生效档案 YAML 重新同步 groups / rules 进界面
```

> ⚠ 已知竞态（H-03）：`MainActivity` 在 `setContent {}` 之后**同步**调用 `handleDeepLink(intent)`，此时 ViewModel 可能还没读完 DataStore。

### 3.2 连接（点仪表盘电源键 / 深链 `on` / 远程 `start_core`）

```text
VM.requestConnectPreflight()
  └─ RuntimeGuardrails.auditConfig + preflightDecision 扫当前配置与所有档案
       empty / placeholder / few / providers_not_loaded → 弹 ConnectPreflightDialog（可一键切换档案或仍然启动）
通过后 → MainActivity.proceedVpnConnect()
  └─ VpnService.prepare(this) 非空 → 系统 VPN 授权弹窗 → 授权后再调 connect
       （⚠ H-05：Root 模式也会弹这个框，尽管 Root 模式不用 VpnService 建隧道）
QingyuVpnService.start(context, runMode) → ACTION_START
  └─ startVpn(runMode)：startForegroundCompat()（通知 1001）→ serviceScope.launch { lifecycleMutex.withLock { startInternal(runMode) } }
       startInternal：
         1. 取真实配置：QingyuApp.latestState（stateLoaded）否则 configStore.state.first()
         2. 停上一轮（engine.stop()），关闭旧 tunInterface
         3. ROOT：RootManager.requestRoot()（su -c id），失败中止
         4. VPN（免 Root）：establishPlaceholderTun(state) → Builder() 172.19.0.1/30、MTU 1500、排除自己 + 5 个示例包、无路由/无 DNS
         5. engine.start(state, pfd?.fd) → 见 §3.3
         6. 成功：connected=true；广播 BROADCAST_STATUS（connected / engine / version / message）；更新通知
         7. 失败：pfd.close()；广播真实错误文本；**不** stopSelf（⚠ H 候补：失败后前台服务仍在）
```

### 3.3 `MihomoEngine.start(state, tunFd)` 与运行时 YAML 管线

```text
1. ensureSecret()：读 filesDir/mihomo/controller.secret，没有就 SecureRandom 生成 24 字节 hex 并落盘
2. buildRuntimeYaml(state, secret)  —— 管线顺序（见 §4）
3. 原子写 filesDir/mihomo/config.yaml（先 .tmp 再 rename）
4. DiagLog：写出配置来源 + auditConfig 摘要（真实节点 / provider 数）
5. candidateBinaries()：① 热更内核 filesDir/mihomo/core/mihomo（须 ELF 魔数 + 体积校验通过）② 内置 nativeLibraryDir/libmihomo.so
6. 逐个候选尝试：
     - 清空 mihomo.log / su.log，删旧 pid
     - ROOT：launchViaRoot → su -c 写 run 脚本并启动（pid 写 filesDir/mihomo/mihomo.pid）
     - VPN ：launchAsApp → ProcessBuilder(bin, -d dir, -f config.yaml)，子进程
     - waitUntilReady()：轮询 GET /version 直到成功 / 超时；失败则 stopInternal 并试下一个候选
7. 成功：MihomoRuntime.setRunning(true) / setVersion()；
     startStreaming(api)：/traffic 长流 → MihomoRuntime.traffic
     startWatch(api)：线程循环每 2 秒 GET /connections → MihomoRuntime.connections（不感知息屏 ⚠ H-10）
     进程异常退出 → onUnexpectedExit → VpnService 置 connected=false 并广播
```

### 3.4 运行时控制

- 所有「连接中」状态（策略切换、单节点测速、连接列表、流量）都走 `MihomoApiClient`（`http://127.0.0.1:9090`，`Authorization: Bearer <secret>`）。
- 未连接时：测速使用本机估算（`UriParser.estimateLatency`，并在日志标注），**不**发网络请求。
- 策略页：`PUT /proxies/{group}` 切换当前选择；`/proxies` 的 `now` 回读实际选中项；`disconnectOnPolicyChange` 打开时切换后 `DELETE /connections`。

---

## 4. 运行时 YAML 生成管线（`MihomoEngine.buildRuntimeYaml`）

```text
基础配置 base：
  ├─ state.useCustomYaml == true 且 filesDir/mihomo/custom_config.yaml 非空
  │     └─ SubscriptionMerger.mergeForState(custom, state, profileName)  // 配置壳 + 订阅池合体（仅模板触发）
  └─ 否则 YamlExporter.buildYaml(state)                                   // 界面状态 → mihomo YAML
        │
        ▼
stripManagedTopLevel(base, managedExtra)   // 剥掉由运行时托管的顶层段：端口 / external-controller / secret / tun / sniffer / allow-lan / ipv6 / …（用户填了 geox-url / global-client-fingerprint 时一并剥掉）
        │
        ▼
injectTailscaleProxy(...)                  // state.tailscale 校验通过时向 proxies: 注入 type: tailscale 出站
        │
        ▼
追加「轻羽运行时注入」块：
  external-controller: 127.0.0.1:9090
  secret: "<随机 per-install>"
  mixed-port: 7890
  global-client-fingerprint: …（非空时）
  allow-lan: state.general.allowWifiAccess（开启时 bind-address: "*"）
  ROOT 模式 → tun: { enable: true, stack: mixed, auto-route, auto-detect-interface: true,
                      dns-hijack（默认 any:53）, route-exclude-address（state.general.bypassTun）,
                      exclude-package（原自定义 YAML 的 + cc.tanin.qingyu） }
  VPN（免 Root）→ 仅注释：不启用 tun
  sniSniffing → sniffer: { enable: true, parse-pure-ip: true, sniff: TLS/HTTP 端口 }
  geox-url（用户填了 GeoIP / ASN URL 时）
        │
        ▼
RuntimeGuardrails.applyRuntimeGuardrails(yaml, SELF_PACKAGE, state.remoteRelayUrl)
  ├─ ensureTunExcludePackage：tun.exclude-package 必含 cc.tanin.qingyu（防自断联）
  └─ prependRules：rules: 顶部置顶中继域名的 DIRECT 保底规则
        │
        ▼
写入 filesDir/mihomo/config.yaml
```

> 已知缺口：DNS 块只写 `enable / enhanced-mode / ipv6 / nameserver / nameserver-policy / fake-ip-filter`，`dns.fallback` 开关只写成注释；Root TUN 缺 `strict-route / disable-icmp-forwarding / mtu / inet6-address`，`stack` 写死 `mixed`。见 TASK-BOARD `H-09`、`C-09`。

---

## 5. 当前运行模式（0.3.6 真实行为）

| 模式 | 状态 | 流量路径 | 内核启动方式 | 系统 VPN 槽位 |
| --- | --- | --- | --- | --- |
| **Root**（`RunMode.ROOT`） | ✅ 真接管 | mihomo `tun.enable: true` 直开 `/dev/tun`（`auto-route`、`dns-hijack any:53`、`exclude-package` 含自身） | `su -c` 以 root 启动 `libmihomo.so`（或热更内核） | 不占用 |
| **免 Root**（`RunMode.VPN`） | ⚠ 半成品 | `QingyuVpnService` 只建**占位 TUN**（`172.19.0.1/30`，无路由 / 无 DNS）；mihomo 在 App 子进程运行，只提供本机 `127.0.0.1:7890` 混合端口（HTTP + SOCKS5） | `ProcessBuilder` 子进程 | 占用（模板 TUN 仍须用户授权） |
| TPROXY / REDIRECT / Hybrid / `auto-redirect` | ❌ 未实现 | — | — | — |
| 进程内 JNI（`fd` 交内核） | ❌ 未实现（0.4.0 主线） | — | — | — |

另外：`RootOptions` 里的 `mitm` / `sysCa` / `pinBypass` 只保存偏好不执行；Rewrite / 脚本 / 插件 / MCP 本地 2729 监听也只是保存配置（详见 §9）。

---

## 6. 订阅、导入与配置档案

| 入口 | 处理链 |
| --- | --- |
| 订阅 URL（节点页 / 设置） | `SubscriptionFetcher.fetch`（OkHttp）→ `UniversalResourceParser` 识别格式 → 写入 `AppState.nodes`（`subId = sub.id`）并记 `SubItem`；Clash YAML 订阅顺带另存为配置档案（不自动激活）。 |
| 分享链接 `ss:// vmess:// vless:// trojan:// hysteria2://` | `UriParser.parseLine` → 预览 → 写入 `AppState.nodes`。 |
| Clash / Mihomo YAML（粘贴 / URL / 文件） | `ImportYamlScreen` → `ProfileManager` 存档案（`profiles/<id>.yaml`）→ 可激活（复制到 `custom_config.yaml`，`useCustomYaml=true`）；激活后可 `ProfileUiSync` 同步策略组 / 规则到界面。 |
| Loon `.conf` / Surge `.conf` | `LoonConfConverter.convert` → mihomo YAML（带 `ConversionReport.warnings`）→ `ProfileManager` 档案。 |
| 内置默认模板 | `DefaultTemplate.DEFAULT_TEMPLATE`。 |

配置档案文件：`filesDir/mihomo/profiles/<id>.yaml`、元数据 `filesDir/mihomo/profiles.json`、当前生效副本 `filesDir/mihomo/custom_config.yaml`。

---

## 7. 网络层：安全 DNS 与更新通道

- **背景**（0.3.5 修复）：Root `/dev/tun` 模式下轻羽自身被 `tun.exclude-package` 豁免，App 进程直连走系统 DNS；电信网络会把 `*.workers.dev` 等污染成不可达地址。
- **`RelayDns`**：`SafeDns`（`okhttp3.Dns` 实现）= 系统 DNS 结果过滤污染地址 → IPv4 优先 → 系统 DNS 无干净结果时回退 DoH（`https://223.5.5.5/dns-query`、`https://1.1.1.1/dns-query` wire-format，及 JSON API）。
- **`SmartHttp`**：`LocalProxy.isListening("127.0.0.1", 7890)` 探测本机代理；`RoutePlanner` 给出尝试顺序；直连抛 `IOException` 才切备用通道（HTTP 非 2xx 不切换）。
- **远程心跳**（`QingyuRemoteService`）：直连 `Proxy.NO_PROXY` + `SafeDns`；直连异常且 7890 可达 → 改走本机 HTTP 代理；日志只记每次通道切换。
- **应用更新**（`UpdateManager` + `UpdateChannels`）：`UpdateChannel.AUTO / PROXY / MIRROR / DIRECT`；镜像 = 5 个 GitHub 代理前缀 + 可选自定义；`UpdateRoutePlanner` 按通道规划顺序；`.part` 跨通道续传；`probeMirrors()` 并发测速。
- **订阅与内核热更**：`SubscriptionFetcher` / `CoreUpdater` 目前仍是裸 OkHttp（不走 `SafeDns` / `SmartHttp`）——见 TASK-BOARD `H-08`。

---

## 8. 远程诊断 / 白名单控制

```text
App（Layer 1）：core/remote/QingyuRemoteService（START_STICKY，前台通知 1002）
  ├─ 每 ~10 秒 POST <relayUrl>/v1/device/heartbeat（Bearer Device Token）
  │     body = RemoteSnapshot.build(...)：appVersion / runMode / mihomoRunning / mihomoVersion / mode /
  │            traffic / activeConnectionsCount / connections（仅 host·network·rule·chains·速率）/
  │            groups（name·type·now）/ daemonInstalled / diagLogs（最新 100 条，RemoteSanitizer 脱敏）
  ├─ 响应里的 commands → RemoteCommandExecutor 白名单：
  │     status · logs · set_mode · select_proxy · test_delay · close_connection ·
  │     start_core · stop_core · restart_core · check_update
  └─ POST <relayUrl>/v1/device/ack 回执
Root 守护（Layer 2）：/data/adb/service.d/99-qingyu-remote.sh（由 RootDaemonInstaller 安装）
  └─ 读 /data/adb/qingyu/remote.env（RELAY_URL / DEVICE_TOKEN，chmod 600），
     独立心跳上报脱敏快照（App 进程被杀时仍在线）；curl 优先 -4，失败且本机 7890 在监听时走代理
中继（不在本仓库）：Cloudflare Worker + Durable Object，/mcp 提供 MCP 工具
  （qingyu_status / qingyu_get_logs / qingyu_get_audit / qingyu_queue_command / qingyu_get_command / qingyu_reload_config）
```

- 设备令牌 / 中继地址只保存在用户手机上的 `AppState.remoteRelayUrl / remoteDeviceToken`（及 root 的 `remote.env`）；**仓库内不硬编码任何中继地址或令牌**（`tools/sanity_check.py` 会扫描）。
- 上传心跳只包含脱敏日志（`RemoteSanitizer`：链接整段替换为 `[链接已脱敏]`）。

---

## 9. 诚实边界（0.3.6 里「界面有、实际没做」的部分）

| 项 | 现状 |
| --- | --- |
| 免 Root 全机接管 | ❌ 只有占位 TUN + 本机 `7890` 混合端口；需手动把 App 代理指到 `127.0.0.1:7890`。 |
| Root TPROXY / REDIRECT / `auto-redirect` | ❌ 未实现；界面开关禁用并标注「未实现」。 |
| MITM / 系统 CA 挂载 | ❌ 只保存偏好 / 计划文本。 |
| Rewrite / QuickJS 脚本 / 插件 | ❌ 只保存配置。 |
| MCP 本机端口 2729 | ❌ 只保存授权与权限；远程 MCP 走中继 `/mcp`。 |
| 资源解析器 URL（外部转换） | ❌ 只保存，不执行。 |
| 配置修改 即时生效 | 节点 / 规则 / DNS 改动要**重新连接**才生效；运行时仅策略组选择与分流模式可经控制器即时切换。 |
| 测速 | 连接后是 `GET /proxies/{node}/delay` 真实数据；未连接时为本地估算（日志如实标注）。 |

> 提交 PR 时请守住这套诚实口径——未在真机验证的功能不要写成「已支持」（见 `CONTRIBUTING.md`）。

---

## 10. 构建、测试与静态自检

| 命令 | 说明 |
| --- | --- |
| `python3 tools/sanity_check.py` | 只读静态自检（**必须 exit 0**）：XML 解析、YAML 解析、Kotlin 括号配平、工程内 import 可达、硬编码密钥扫描、Manifest 必备项（`VpnService`、`qingyu://`、4 个图标 alias 等）、版本号与各模块断言。 |
| `gradle :app:compileDebugKotlin` | 编译检查（仓库**不提交** `gradle-wrapper.jar`；用 Gradle 8.10.2 + JDK 17 + Android SDK API 35）。 |
| `gradle :app:testDebugUnitTest` | JVM 单元测试（`app/src/test/java/cc/tanin/qingyu/`）：`YamlExporterTest`、`LoonConfConverterTest`、`GuardrailsTest`、`SubscriptionMergerTest`、`ProfileUiSyncTest`、`UniversalResourceParserTest`、`UpdateChannelsTest`、`RelayDnsTest`、`RemoteSanitizerTest`、`CustomYamlTest`。 |
| CI | `.github/workflows/build-apk.yml`（push `main` / 手动）：sanity → 下载并解压 mihomo v1.19.36 → `assembleRelease`（R8 + shrinkResources，确定性命签 `keystore/qingyu-debug.p12`）→ `assembleDebug` → 校验产物/签名 → 上传 artifact。 |

---

## 11. 规划中的 0.4 / 0.5 蓝图：`QingyuConfig` + `CoreAdapter`

> 目标：UI 与持久化只认一份**规范模型 `QingyuConfig`**；mihomo / sing-box / xray 都是可插拔的 `CoreAdapter`；**能力（`CoreCapabilities`）驱动 UI**，不支持的项灰显并写明原因。完整论证见 [`docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md`](docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md) §7 与 [`docs/OPEN-SOURCE-BENCHMARK.md`](docs/OPEN-SOURCE-BENCHMARK.md) §7。

### 11.1 规范模型（草案，尚未实现）

```kotlin
@Serializable data class QingyuConfig(
    val proxies: List<ProxyNode>,       // sealed：Ss / Ssr / Vmess / Vless / Trojan / Hysteria / Hysteria2 / Tuic /
                                        //   WireGuard / AnyTls / Snell / Mieru / Naive / Ssh / Tailscale / Http / Socks5 / Direct / Dns
    val groups: List<PolicyGroup>,      // select / url-test / fallback / load-balance / relay / ssid
    val rules: List<CanonicalRule>,     // DOMAIN / DOMAIN-SUFFIX / DOMAIN-KEYWORD / DOMAIN-REGEX / IP-CIDR(6) / GEOIP /
                                        //   GEOSITE / IP-ASN / DST-PORT / SRC-PORT / PROCESS-NAME / NETWORK /
                                        //   AND·OR·NOT / RULE-SET / MATCH
    val ruleSets: List<RuleSetRef>,     // url|file, behavior(domain/ipcidr/classical), format(yaml/text/mrs/srs), interval
    val dns: DnsConfig,                 // mode(fake-ip/redir-host), nameservers, fallback, policy, fakeIpFilter, respectRules
    val tun: TunConfig,                 // stack, mtu, autoRoute, strictRoute, dnsHijack, include/exclude, ipv6
    val extras: Extras                  // sniffer / dialer 链 / 脚本 / 元数据
)
```

要点：`ProxySpec` 按协议分字段（现 `NodeItem` 把协议压成 `host/sni/wsPath/pinSHA256…` 扁平字段，`grpc serviceName`、`ss plugin`、`xhttp-opts`、`reality fp` 无处安放）。

### 11.2 `CoreAdapter` 接口（草案，尚未实现）

```kotlin
interface CoreAdapter {
    val id: CoreId                       // MIHOMO / SING_BOX / XRAY
    val engine: CoreEngine               // start(state, tunFd) / stop() / isRunning() / queryTraffic()（现有接口）
    fun capabilities(): CoreCapabilities
    fun render(cfg: QingyuConfig, ctx: RenderContext): RenderResult              // 文本 + 资源文件 + LossReport
    suspend fun validate(res: RenderResult, ctx: RenderContext): ValidationReport // mihomo -t / sing-box check / xray run -test
    fun control(): CoreControl?          // ClashApi（mihomo / sing-box 兼容）或 xray gRPC
    fun patchLive(p: RuntimePatch): ControlOp?
    fun translate(rule: CanonicalRule): Translation<CoreRule>                    // 支持 / 近似 / 不支持 + 原因
}

data class CoreCapabilities(
    val protocols: Set<ProtoKind>, val transports: Set<TransportKind>, val tls: TlsCaps,
    val ruleTypes: Set<String>, val ruleSetFormats: Set<String>, val fakeIp: Boolean, val sniffer: Boolean,
    val tun: Set<TunMode>, val clashApi: Boolean, val validateCmd: Boolean, val minAndroidApi: Int,
)
```

| 概念 | mihomo（现主内核） | sing-box | xray-core |
| --- | --- | --- | --- |
| 配置格式 | YAML | JSON | JSON |
| 校验命令 | `mihomo -t -d <dir> -f config.yaml` | `sing-box check -c config.json -D <dir>` | `xray run -test -c config.json` |
| 规则集 | `rule-providers`（`yaml/text/mrs`；`domain/ipcidr/classical`） | `route.rule_set`（`srs` / JSON / 源文本） | 无 rule-set（geo 文件 + 规则列表） |
| 兜底规则 | `rules: - MATCH,<组>` | `route.final` | 最后一条无 matcher → `outboundTag` |
| 控制器 | `external-controller`（Clash REST） | `experimental.clash_api`（兼容子集） | 内置 gRPC（无 Clash REST） |
| 代理链 | `dialer-proxy` | `detour` | `proxySettings.tag` |
| 透明代理入站 | `tun` / `tproxy-port` / `redir-port` / `mixed-port` | `inbounds[].type` | `dokodemo-door` + iptables |

### 11.3 落地顺序（不推倒重来）

1. **模型提纯**：`NodeItem` → `ProxySpec`（sealed）+ 迁就字段标 `ext`；`YamlExporter` 变 `MihomoAdapter.render`（先保持行为不变、跑通现有测试）。
2. **渲染器接口化**：`CoreAdapter` + `CoreCapabilities` + `LossReport`；`MihomoApiClient` 抽成 `ClashApi`。
3. **第二个内核**：`SingBoxAdapter`（JSON 输出 + `sing-box check` + `clash_api` 控制）；UI 按 `CoreCapabilities` 灰掉不支持项。
4. **分发**：单一 APK 先带 mihomo + 支持「配置无损导出 mihomo YAML / sing-box JSON / xray JSON」；多内核进 APK 用 `productFlavor`（`mihomo` / `singbox` / `xray` / `all`）；免 Root 运行时热更别的内核暂不做（Android 10+ 私有目录不可 `execve`）。
5. **能力驱动 UI**：不支持的项灰显 + 原因，不静默丢弃。

### 11.4 与 0.4.0 主线的衔接

- 免 Root 真 VPN：`VpnService.Builder.establish().detachFd()` → JNI（`libmihomo.so` 以 `-buildmode=c-shared` 自编）→ 内核 `startTUN(fd, …)`；出站 socket 回调 `Network.bindSocket` 优先、`VpnService.protect(fd)` 兜底。
- `mihomo -t` 预检 + 原子切换，坏配置不打断在线隧道。
- Root：能力探针 `CapabilityProbe` + `QY_PROXY` 链（TPROXY / REDIRECT / `auto-redirect`）+ 自动回退 TUN，规则「后装先删」。
- Android 版本地板：保持 `minSdk 26`；老机走单独 `legacy` flavor（API 24 + `armeabi-v7a`）；`libmihomo.so` 必须 16 KB 页对齐（当前官方 v1.19.36 二进制实测 `PT_LOAD p_align = 0x4000` 合规）。

具体可认领条目见 [`TASK-BOARD.md`](TASK-BOARD.md)。

---

## 12. 文档索引

| 文档 | 内容 |
| --- | --- |
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | 本文档：0.3.6 代码地图与 0.4/0.5 蓝图 |
| [`TASK-BOARD.md`](TASK-BOARD.md) | 可认领任务板（v0.3.7 热修 / v0.4.0 内核大改 / v0.5.x 终极互通） |
| [`CONTRIBUTING.md`](CONTRIBUTING.md) | 多 AI / 人类协作规则、验证要求、诚实规则、安全红线 |
| [`.github/PULL_REQUEST_TEMPLATE.md`](.github/PULL_REQUEST_TEMPLATE.md) | PR 检查清单 |
| [`docs/OPEN-SOURCE-BENCHMARK.md`](docs/OPEN-SOURCE-BENCHMARK.md) | 第一轮深度体检：对标 FlClash / CMFA / SFA / NekoBox / v2rayNG / Box for Root |
| [`docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md`](docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md) | 第二轮深挖：真实 Issues、源码显微镜（C-1～C-39 / R-1～R-39）、终极蓝图 |
| [`docs/pr-check.yml.example`](docs/pr-check.yml.example) | 建议的 PR 检查 workflow（由维护者上传为 `.github/workflows/pr-check.yml`） |
