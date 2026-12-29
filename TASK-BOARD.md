# 轻羽 Android · 可认领任务板（TASK-BOARD）

> **实时工单状态以 qingyu-office（https://office.tanin.cc/）为准。** 本表保留任务来源、文件领地与验收记录；表内状态可能滞后，领单、进度与完成状态请以 qingyu-office 看板为准，不要仅凭本表认领。

> 基线：`cc.tanin.qingyu` **0.3.21**（`versionCode 29`）。任务来源见各条「来源」：`BENCHMARK` = [`docs/OPEN-SOURCE-BENCHMARK.md`](docs/OPEN-SOURCE-BENCHMARK.md)（第一轮），`DEEPDIVE` = [`docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md`](docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md)（第二轮），`ROUND3` = [`docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md`](docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md)（第三轮：安全攻击面 / 传输层细节 / 规则与 QuickJS / 性能调优）。
> 架构背景见 [`ARCHITECTURE.md`](ARCHITECTURE.md)；协作规则见 [`CONTRIBUTING.md`](CONTRIBUTING.md)；**10 工位并行流水线见 [`LANES-10.md`](LANES-10.md)**（分支、独占文件、验收标准、一键派工提示词）。

## 怎么认领

1. 选一个 `状态 = 待认领` 的条目，把 `Owner` 改成你的代号（`@handle（代理名，如 Codex / Claude）`），`状态` 改成 `已认领`，在 PR 里一并提交这处改动。
2. 一个 PR 只做一件事（一个 ID，或一个 ID + 它的测试）；**同一个文件同一时间只允许一个 Owner**（见 `CONTRIBUTING.md` §1）。认领前先搜一遍本表里其他「进行中」条目是否动了同一文件。
3. 状态：`待认领` → `已认领` → `进行中` → `待评审` → `已完成`；卡住改 `阻塞` 并在 PR 里写原因。
4. 表里的 `ID` 不要复用/重排；新发现的缺陷另开一行（`H-xx` / `C-xx` / `U-xx` 顺延）。

> 文件路径约定：除特别注明外，均相对 `app/src/main/java/cc/tanin/qingyu/`；单测在 `app/src/test/java/cc/tanin/qingyu/`；仓库根 = `projects/qingyu/android/`。
> 所有条目完成后都必须满足 `CONTRIBUTING.md` §3 的验证要求（`python3 tools/sanity_check.py` exit 0、`:app:compileDebugKotlin`、`:app:testDebugUnitTest`），并守住 §4 诚实规则与 §5 安全红线。

### 10 工位并行流水线（[`LANES-10.md`](LANES-10.md)）

> 第三轮之后，仓库切成 **10 个文件领地两两不相交的工位**（Muse #01–#10），可以 10 个分支同时开工、互不碰同一个 Kotlin 文件、合并零冲突。**并行开工时以 `LANES-10.md` 的工位卡为准**（每张卡有：Goal、Exact Files Touched、分支名、PR 标题、验证命令、可直接粘贴的派工提示词）；本表负责记录任务状态。

| 工位 | 分支 | 任务 ID | 主文件（独占） |
| --- | --- | --- | --- |
| 01 | `fix/muse01-H01-latency-badge` | H-01 | `ui/components/Glass.kt`、`ui/screens/NodesScreen.kt` |
| 02 | `fix/muse02-H02-H03-deeplink-safety` | H-02、H-03、H-05（MainActivity 那半） | `MainActivity.kt`、`core/parser/DeepLinkParser.kt`（新） |
| 03 | `fix/muse03-H04-H05-vpn-service` | H-04、H-12 | `core/vpn/QingyuVpnService.kt` |
| 04 | `fix/muse04-H06-configstore-normalize` | H-06 | `core/data/ConfigStore.kt` |
| 05 | `fix/muse05-S01-core-updater-sha256` | S-01 | `core/engine/CoreUpdater.kt` |
| 06 | `fix/muse06-S02-yaml-exporter-sni-dns-ipv6` | S-02 | `core/loon/YamlExporter.kt` |
| 07 | `fix/muse07-P01-uriparser-protocols` | P-01 | `core/loon/UriParser.kt` |
| 08 | `fix/muse08-P02-loon-converter-hy1-anytls` | P-02 | `core/loon/LoonConfConverter.kt` |
| 09 | `fix/muse09-S03-engine-strip-keys` | S-03 | `core/engine/MihomoEngine.kt` |
| 10 | `feat/muse10-qa-docs-tests` | QA（真机验收清单 + 跨协议回归单测，最后合并） | `docs/ACCEPTANCE-10MIN.md`（新）、`CrossProtocolRegressionTest.kt`（新） |

> 共享文件（`core/model/Models.kt`、`ui/QingyuViewModel.kt`、`core/parser/UniversalResourceParser.kt`、`core/net/*`、`core/remote/*`、`tools/sanity_check.py`、`.github/**`、`app/build.gradle.kts`、本表、`README.md`）**不归任何工位**，工位不许碰；需要它们接线的点见 `LANES-10.md` §1.4 / §3，由维护者合并后统一处理。

---

## 里程碑 1 · `v0.3.7` Hotfix（11 个第二轮已确认的真实 bug）

> 目标：半天内能做完的「改一行/加一行」级别修复；每条都尽量带 JVM 单测；不引入新功能。完成后由维护者统一发 `0.3.7`。

| ID | Status | Owner | Files Touched | Acceptance Criteria |
| --- | --- | --- | --- | --- |
| **H-01** 测速失败不再显示「拦截」（`ms == 0` 三义） | 待认领 | — | `core/model/Models.kt`（`NodeItem` 加 `delayError: String = ""` 或 `ms = -1 未测 / -2 超时 / …`）<br>`ui/components/Glass.kt`（`LatencyBadge(ms, error, policy)`）<br>`ui/QingyuViewModel.kt`（`testLatency` / `testAllLatency` 写错误码）<br>`ui/screens/NodesScreen.kt`<br>新增/更新单测 | 来源 DEEPDIVE C-1。`ms == 0` 只代表「策略 REJECT → 拦截（灰）」；超时 / DNS 失败 / TLS 失败 / 未测各有独立文案且不再持久化成 `ms = 0`；新建未测节点显示「未测」；失败态用警示色；旧 DataStore 数据兼容（缺字段回落默认值）；单测覆盖 5 种状态映射。 |
| **H-02** `qingyu://` 深链加确认与来源校验 | 待认领 | — | `MainActivity.kt`（`handleDeepLink`）<br>`AndroidManifest.xml`（如需调整 intent-filter）<br>`ui/QingyuNavHost.kt` 或 `ui/components/`（确认对话框）<br>`core/model/Models.kt`（可选「允许静默深链」开关，默认关）<br>`ui/screens/SettingsSubpages.kt`（对应开关） | 来源 DEEPDIVE C-2。`on / off / mode / import / node` 一律先弹确认对话框并显示目标（URL 经 `RemoteSanitizer.redactText` 脱敏）；未确认不执行任何动作；`content:// / file://` 导入同样确认并显示来源应用；提供显式「允许深链静默执行（快捷指令）」设置，**默认关闭**；拒绝时写 DiagLog。 |
| **H-03** 冷启动深链与 DataStore 加载竞态 | 待认领 | — | `ui/QingyuViewModel.kt`（`stateReady: StateFlow<Boolean>` / `awaitReady()`；未就绪时 `mutate` 不落盘）<br>`MainActivity.kt`（`pendingDeepLink` + `LaunchedEffect(stateReady)`） | 来源 DEEPDIVE C-3。冷启动带 `qingyu://on`（或任意深链）时，动作在 `store.state.first()` 成功后才执行；在此之前任何 `mutate` 不会把默认示例状态写回 DataStore；单测或 Robolectric/纯逻辑测试验证「未就绪不落盘、就绪后执行一次」。 |
| **H-04** `START_STICKY` 重启后不丢运行模式 | 待认领 | — | `core/vpn/QingyuVpnService.kt`（`onStartCommand` 的 `intent == null` 分支）<br>`core/model/Models.kt`（`RunMode.fromKey` 如需） | 来源 DEEPDIVE C-5。`intent == null`（系统回收后重建）时从 `QingyuApp.latestState.runMode`（或 DataStore `first()`）恢复上次模式；拿不到真实配置（`stateLoaded == false` 且读盘失败）就不自动连接并 `stopSelf()`，DiagLog 记「服务被系统回收，未自动重连」；不再出现 Root 隧道重启后静默降级为占位 TUN。 |
| **H-05** Root 模式跳过 `VpnService.prepare` | 待认领 | — | `MainActivity.kt`（`proceedVpnConnect` / `connectApproved`） | 来源 DEEPDIVE C-6。仅 `runMode == RunMode.VPN` 且 `VpnService.prepare(this) != null` 时才弹系统 VPN 授权框；Root 模式直接走 `QingyuVpnService.start(..., ROOT)`；已授权状态下免 Root 行为不变。 |
| **H-06** `ConfigStore.normalize()` 保留配置档案同步来的策略组成员 | 待认领 | — | `core/data/ConfigStore.kt`（`normalize`）<br>新增/更新单测（如 `ConfigStoreNormalizeTest` 或并入现有 JVM 可测工具函数） | 来源 DEEPDIVE C-13。`normalize` 不再把「节点显示名 / 代理源名 / 嵌套组 id」从 `groups[].items` 过滤掉（允许 `NodeItem.id`、`NodeItem.name`、`group.id`、provider 名；或对 `useCustomYaml` 时的 groups 跳过成员清理）；冷启动 `ProfileUiSync` 不再是唯一兜底；单测覆盖「Kitty 真实节点名成员不被清空」。 |
| **H-07** `UpdateManager` / 订阅信息打磨 | 待认领 | — | `core/net/UpdateManager.kt`（下载完成安装前校验 SHA-256 / 大小；`asset.digest` 可达时对比）<br>`core/net/SubscriptionFetcher.kt`（`parseUserinfo`：`total=0` → 不限流量、`used>total` 进度 `coerceIn(0f,1f)`、`expire > 1e12` 按毫秒）<br>`core/net/SubscriptionFetcher.kt` / `MihomoEngine.kt`（UA / 版本文案统一用 `Defaults.APP_VERSION`，不再硬编码 `0.3.6`）<br>`ui/screens/SettingsSubpages.kt`（节点页流量展示如需）<br>单测 | 来源 DEEPDIVE C-35 / C-36 / C-34。镜像下载完成后若 Release 提供 `sha256:` digest 或可取得大小，则安装前校验，不一致拒绝并提示换通道；`total=0` 显示「不限流量」而不是 `0 GB`；进度条不超 100%；毫秒级 `expire` 正确解析；单测覆盖三种 userinfo 边界与版本号来源。 |
| **H-08** `CoreUpdater` / `SubscriptionFetcher` 走安全 DNS 与本机代理 | 待认领 | — | `core/engine/CoreUpdater.kt`（换用 `SmartHttp` + `RelayDns.SafeDns`；`installGzStream` 前检查剩余空间 ≥ 128 MB 并给可读提示）<br>`core/net/SubscriptionFetcher.kt`（换用 `SmartHttp` + `SafeDns`；4xx/5xx 也走 UA 重试：`clash-verge/v1.7.7` → `Loon/3.5.5`）<br>单测 | 来源 DEEPDIVE C-11 / C-12。电信污染环境下内核热更与订阅拉取不再 100% 失败：直连异常自动切本机 `7890` 代理；订阅第一份响应为 403/404/5xx 时也会换 `Loon/3.5.5` UA 重试一次；HTTP 非 2xx 语义保留并可读；空间不足提示「剩余 xx MB，需要约 96 MB」；单测模拟 403→200 与连接失败→代理成功。 |
| **H-09** DNS `fallback` 死开关接上 + `fake-ip-filter` 默认清单补齐 | 待认领 | — | `core/loon/YamlExporter.kt`（DNS 块：`default-nameserver` / `nameserver` / `proxy-server-nameserver` / `fallback` + `fallback-filter` / `respect-rules` 等按开关输出）<br>`core/model/Models.kt`（`DnsConfig` 默认 `fake-ip-filter`）<br>`core/model/Defaults.kt`（`DEFAULT_BYPASS_TUN` 如需同步核对）<br>`core/loon/DefaultTemplate.kt`<br>单测 `YamlExporterTest` | 来源 DEEPDIVE C-8 / R-13。`dns.fallback` 开关不再只写注释，打开即输出 `fallback` + `fallback-filter: { geoip: true, geoip-code: CN }`；`default-nameserver` 为纯 IP、`proxy-server-nameserver` 解析节点域名；默认 `fake-ip-filter` 至少含 `+.apple.com`（覆盖 apex）、`*.lan`、`+.local`、`connectivitycheck.gstatic.com`、`captive.apple.com`、`+.msftconnecttest.com`、`+.msftncsi.com`、`time.*.com`、`ntp.*.com`、`pool.ntp.org`、`+.stun.*.*`、`localhost.ptlogin2.qq.com`、`+.pub.3gppnetwork.org`；单测断言导出 YAML 含上述字段且 `198.18.0.0/15` 不进 `bypass-tun`。 |
| **H-10** 息屏 / 后台轮询降频（耗电） | 待认领 | — | `core/engine/MihomoEngine.kt`（`startWatch` / `startStreaming`：`PowerManager.isInteractive` 门控，息屏把 `/connections` 降到 ≥ 15 秒或暂停，亮屏立刻补一帧）<br>`ui/screens/RemoteControlScreen.kt`（去掉 `while(true) delay(2000)`，改生命周期感知刷新）<br>`app/src/main/res/raw/qingyu_remote_daemon.sh`（`app_service_alive` 降频到 ≤ 每 60 秒一次或缓存）<br>`core/remote/RootDaemonInstaller.kt`（脚本版本标记同步） | 来源 DEEPDIVE C-4 / R-1。息屏后 `/connections` 轮询间隔 ≥ 15 秒（或停止），亮屏立即恢复并补一次；远程页不再有 2 秒死循环；Root 守护 `dumpsys` 频率降到每 60 秒一次以内；`tools/sanity_check.py` 若断言了守护脚本版本标记需同步更新。 |
| **H-11** 统一加载态 + 输入页 IME insets | 待认领 | — | `ui/components/Glass.kt`（新增 `QyInlineProgress`：小号进度 + 文案 + 可选取消）<br>`ui/screens/ImportYamlScreen.kt`、`YamlPreviewScreen.kt`、`GeneralScreen.kt` 等含输入框页面（`Modifier.imePadding()`）<br>`ui/screens/NodesScreen.kt`、`SettingsSubpages.kt`（订阅刷新 / 测速 / 镜像测速状态改用进度指示）<br>`ui/QingyuNavHost.kt`（如需统一 insets） | 来源 DEEPDIVE C-16 / C-31。订阅刷新、批量测速、内核更新、镜像测速、YAML 导入至少有统一的可见进度（不再只有文案）；所有文本输入页 / YAML 编辑器在 edge-to-edge 下键盘不遮挡输入框；不引入新依赖；真机以 `fontScale 1.5 / 2.0` 走一遍主要页面（PR 如实写「真机已验证 / 未验证」）。 |

### 第三轮新增 · 安全 / 协议关键项（来源 ROUND3，对应 [`LANES-10.md`](LANES-10.md) 05 / 06 / 09 号工位）

> 这 3 条是第三轮（`docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md`）发现的「致命 / 严重」项，**安全不过不发 0.3.7**；文件领地在 `LANES-10.md` 已切好，可并行开工。

| ID | Status | Owner | Files Touched | Acceptance Criteria |
| --- | --- | --- | --- | --- |
| **S-01** 热更内核强制 SHA-256 校验 + 16 KB `p_align` + SafeDns | 待认领 | — | `core/engine/CoreUpdater.kt`（`CoreRelease.sha256`、`installGzStream` 在 `chmod 755` / 替换前校验、`hasValidHotCore` 复算、OkHttpClient 走 `RelayDns.SafeDns.INSTANCE`）<br>新增单测 `CoreUpdaterVerifyTest.kt` | 来源 ROUND3 §0#1 / §1.1 修法 A·D / §4.3 C-10。解压后、`chmod` 之前强制完成：① ELF64 的 `PT_LOAD` `p_align` 最大值 ≥ `0x4000`（16 KB 页）；② SHA-256 与可信来源（`release.sha256` 或 `assets[].digest`）一致——拿不到摘要 / 不一致 / 对齐不足一律 **fail-closed** 拒绝安装并保留原内核；`hasValidHotCore()` 还要复算 `meta.sha256`（伪 ELF / 被替换的热更内核不再被当成有效内核）；OkHttpClient 走 `SafeDns`；单测覆盖 `p_align` 0x1000/0x4000/多段/非 ELF、摘要归一化、`sha256("abc")` 向量。**本工位不做** APK 验签 / 换签名密钥（维护者跟进）。 |
| **S-02** `YamlExporter` 协议字段纠错 + IPv6/`ipMode` 一致 + DNS `fallback` / `fake-ip-filter` + 控制器 CORS | 待认领 | — | `core/loon/YamlExporter.kt`<br>`app/src/test/java/cc/tanin/qingyu/YamlExporterTest.kt` | 来源 ROUND3 §0#6 / §0#8 / §1.2 / §3.1。`proxyEntryLines`：VLESS / VMess 写 **`servername:`**（不再是 `sni:`），Trojan / Hysteria2 / AnyTLS 仍 `sni:`；顶层 `ipv6` 与 `dns.ipv6` 由 `general.ipMode` 派生（`v4-only` 关，其余开）；`dns.fallback = true` 真输出 `default-nameserver`（纯 IP）/ `proxy-server-nameserver` / `fallback` / `fallback-filter: { geoip: true, geoip-code: CN }`；`fake-ip-filter` 恒含默认清单（`+.apple.com`、`*.lan`、`+.local`、`captive.apple.com`、`+.stun.*.*`、`+.pub.3gppnetwork.org` 等）；导出含 `external-controller-cors: { allow-origins: [], allow-private-network: false }`；AnyTLS 进 `client-fingerprint` 协议白名单；单测逐项断言。**本工位不做** `sniffer` 补全 / 自定义 YAML 的 CORS 注入（`MihomoEngine.kt` 维护者跟进）。 |
| **S-03** `stripManagedTopLevel()` 托管剥离扩容 + `mihomo -t` 预检（停旧隧道之前） | 待认领 | — | `core/engine/MihomoEngine.kt`（托管键扩容 + 纯函数 `stripManagedTopLevelKeys`、`start()` 先 `-t` 再停旧隧道）<br>新增单测 `MihomoEngineStripTest.kt` | 来源 ROUND3 §0#5 / §1.2#3 / BENCHMARK P0-4（C-02）。`stripManagedTopLevel()` 追加剥离 `listeners`、`external-doh-server`、`external-ui` / `external-ui-url` / `external-ui-name`、`tunnels`、`authentication`、`skip-auth-prefixes`、`lan-allowed-ips`、`lan-disallowed-ips`、`interface-name`、`routing-mark`、`experimental`、`profile`（`external-controller-cors` 要透传、不剥），被剥键写 DiagLog；`start()` 把候选配置写 `config.yaml.candidate` 并对每个候选内核跑 `<bin> -t -d <dir> -f <candidate>`（免 Root `ProcessBuilder` / Root `su -c`，10 秒超时），**全部失败 → `fail("配置预检未通过（mihomo -t）：…")` 且不调用 `stopInternal()`（在线隧道继续跑）**，通过后才停旧隧道、替换 `config.yaml`、启动；单测覆盖剥离 / 保留 / `extraManaged`。**本工位不做** `QingyuVpnService` 里提前 `engine.stop()` 的移除（维护者跟进）。 |

### 同批候补（Round 2 的 0.3.7 清单里、不属于上面 11 项的小修；可与相关 PR 顺手带上）

| ID | Status | Owner | Files Touched | Acceptance Criteria |
| --- | --- | --- | --- | --- |
| H-12 启动失败后前台服务退出 | 待认领 | — | `core/vpn/QingyuVpnService.kt` | DEEPDIVE C-7。`startInternal` 失败 / 异常分支在主线程 `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()`，保留错误广播与日志；成功后行为不变。 |
| H-13 Root TUN 注入补关键项 | 待认领 | — | `core/engine/MihomoEngine.kt`（`tun:` 注入）、`core/model/Models.kt` / `Defaults.kt`（可选项） | DEEPDIVE C-9。Root TUN 写出 `strict-route`（可关）、`disable-icmp-forwarding: true`、显式 `mtu`、`stack` 输入不写死（默认仍 `mixed`，可切 `mips`/`gvisor`/`system`）；单测断言。 |
| H-14 端口文案与局域网暴露诚实化 | 待认领 | — | `core/loon/YamlExporter.kt`、`ui/screens/GeneralScreen.kt`（或设置页文案） | DEEPDIVE C-19。文案改为「混合端口 7890（HTTP + SOCKS5）」，隐藏/标注无效的 `wifiHttpPort 7222` / `wifiSocks5Port 7221`；`allow-lan` 打开时显示红色风险提示。 |
| H-15 中继默认域名不再硬编码进未启用远程的配置 | 待认领 | — | `core/engine/RuntimeGuardrails.kt` | DEEPDIVE C-39。仅当 `remoteEnabled && remoteRelayUrl` 非空时注入对应 DIRECT 规则；未启用远程的用户配置里不出现默认中继域名；更新 `GuardrailsTest`。 |

---

## 里程碑 2 · `v0.4.0` Core Overhaul（把「真 VPN」和「不砖机」两条底线立住）

> 目标：免 Root 真正接管全机流量；Root 从「只有 TUN」升级到「探针 + TPROXY/REDIRECT/auto-redirect + 自动回退」；配置先校验再切换；协议解析补全；Geo 离线可用；分应用、磁贴、Root 标准模块化。来源以 BENCHMARK §11 P0/P1 与 DEEPDIVE §5 为主。

| ID | Status | Owner | Files Touched | Acceptance Criteria |
| --- | --- | --- | --- | --- |
| **C-01** 免 Root `VpnService fd` → mihomo JNI | 待认领 | — | `core/vpn/QingyuVpnService.kt`（完整 `Builder`：`172.19.0.1/30`、IPv6 `fdfe:dcba:9876::1/126`、路由 / 私网绕过、`addDnsServer("172.19.0.2")`、`setMtu(9000)`、`setMetered(false)`、`setConfigureIntent`、分应用、`allowBypass`、`detachFd()`）<br>新 `core/engine/MihomoJni.kt`（`System.loadLibrary("mihomo")` + `startTUN(fd, …)`）<br>`core/engine/MihomoEngine.kt`（`tunFd != null` 走 JNI 路径）<br>`.github/workflows/build-apk.yml`（**由维护者改**：改为拉 / 自编 c-shared `libmihomo.so`，校验 16 KB `p_align`）<br>`app/build.gradle.kts` | 来源 BENCHMARK P0-1 / §3.4。真机免 Root 连接后，浏览器**不设代理**能上网且 `/connections` 有流量；`protect(fd)` 回调生效（`Network.bindSocket` 优先、`VpnService.protect` 兜底）无回环；`establish().detachFd()` 后 fd 所有权交内核、失败才 `adoptFd().close()`；JNI 不可用 / 启动失败自动回退 Mixed 模式并在界面明确写「仅端口代理，未接管全机流量」；Wi-Fi↔5G 切换后重验可用。 |
| **C-02** `mihomo -t` 配置预检 + 热切换不打断在线隧道 | 待认领 | — | `core/engine/MihomoEngine.kt`（候选目录 / 候选 YAML → `mihomo -t -d <dir> -f <candidate.yaml>` → 通过后才切换）<br>`core/engine/RuntimeGuardrails.kt`（如需暴露校验错误）<br>单测 + 真机 | 来源 BENCHMARK P0-4 / §10。重连或切换配置时，坏配置不会先停掉旧隧道：先校验，失败则保留旧连接并把 mihomo 原文错误显示到界面 / 日志；好配置切换 ≤ 2 秒；`-t` 在 Root 与免 Root 均可用（免 Root 用内置 `libmihomo.so` 的 `-t`）。 |
| **C-03** 真实协议 bug 修复与缺口补全 | 待认领 | — | `core/loon/UriParser.kt`、`core/loon/YamlExporter.kt`、`core/loon/LoonConfConverter.kt`、`core/parser/UniversalResourceParser.kt`、`core/model/Models.kt`<br>单测 `LoonConfConverterTest` / `YamlExporterTest` / `UniversalResourceParserTest` | 来源 BENCHMARK P1-1 / §4。修复 3 个实打实 bug：Loon `Hysteria` v1 被错写成 `hysteria2`、gRPC `serviceName` 丢失、`ss://` 的 `plugin` 参数丢失；`UriParser` 补 `ssr / tuic / anytls / hysteria(v1) / socks5 / http` URI 及 `vless/trojan` 的 `fp / allowInsecure / xhttp / h2 / httpupgrade`；`YamlExporter.proxyEntryLines` 补全对应凭据 / transport 字段（`xhttp-opts`、`h2-opts`、`encryption`、`ss plugin` 等）；`LoonConfConverter` 支持 `tuic`、放开 `xhttp`；每条修复有单测。 |
| **C-04** Root 能力探针 + TPROXY / REDIRECT / `auto-redirect` + 自动回退 | 待认领 | — | 新 `core/root/CapabilityProbe.kt`（探针清单与 `CapabilityReport` 缓存）<br>新 `core/root/RootNetRules.kt`（`QY_PROXY` iptables 链、`fwmark` + `ip rule`/`ip route local`、幂等清理）<br>`core/engine/MihomoEngine.kt`（`tproxy-port: 7893` / `redir-port: 7892` / `tun.auto-redirect`）<br>`core/vpn/QingyuVpnService.kt`（回退阶梯）<br>`ui/screens/RootModeScreen.kt`（探针报告 + 「重新检测」）<br>`app/src/main/res/raw/`（开机清残留） | 来源 BENCHMARK P0-2 / P0-3 / §7。探针只增删自己的 `QY_PROBE` 链，不碰系统链；报告含 `tproxyTarget` / `redirectTarget` / `ownerMatch` / `policyRouting` / `ipv6Firewall` 等并落盘；TPROXY 不支持 → 自动回退 TUN，状态文本与日志写明回退原因（显示**实际**模式而非用户选的）；Root 真机 TPROXY 下 TCP+UDP 全走代理且热点设备可用；停内核 3 秒内规则清空恢复直连；「后装先删」+ 崩溃 / 重启不黑洞；Root 守护（R-10）升级为看门狗：mihomo 死掉按退避 2/5/10/30 秒重启，最多 5 次仍失败则清规则退直连并上报。 |
| **C-05** GeoIP / GeoSite 离线兜底 + `memconservative` | 待认领 | — | `.github/workflows/build-apk.yml`（**由维护者改**：把 `geoip.metadb` + `geosite.dat` / `.mrs` 打进 assets，带 `.sha256sum` 校验）<br>新 `core/engine/GeoAssets.kt`（首启解压到 `filesDir/mihomo/`）<br>`core/loon/YamlExporter.kt`、`core/loon/DefaultTemplate.kt`、`core/engine/MihomoEngine.kt`（`geodata-loader: memconservative`、`geo-auto-update`、`geox-url` 镜像序列） | 来源 BENCHMARK P0-5 / DEEPDIVE R-32。全新安装、国内网络、无代理状态首次连接不因 geo 下载失败；内置 geo 文件版本可查并带 SHA-256 校验；`geodata-loader: memconservative` 生效；`geox-url` 可按序回退到可用镜像；用户仍可在「通用参数」覆盖 URL。 |
| **C-06** 真实已安装应用分应用代理 | 待认领 | — | `ui/screens/SettingsSubpages.kt`（`per_app` 页替换 5 个写死包名为真实应用列表）<br>新 `core/vpn/PerAppPolicy.kt`（三档：全部 / 仅选中 / 排除选中；`PackageManager` 读取 + 多用户 `user:package` 键）<br>`core/vpn/QingyuVpnService.kt`（`addAllowedApplication` / `addDisallowedApplication`，永远排除轻羽自身）<br>`core/engine/MihomoEngine.kt`（Root TUN：`include-package` / `exclude-package`；TPROXY：`-m owner --uid-owner`）<br>`core/model/Models.kt`（持久化结构，兼容旧 `appBypass`） | 来源 BENCHMARK P1-2 / DEEPDIVE R-16。界面显示真实已安装应用（带图标 / 名称 / 包名搜索），支持白名单 / 黑名单 / 全部三档；免 Root 走 `Builder` 允许/排除；Root TUN 走 `include-package/exclude-package`；Root TPROXY 走 `owner` 匹配（支持双开 `user:package`）；C-01 的真 TUN 默认封掉 `__unknown_app__`（防 `SO_BINDTODEVICE tun0` 泄漏出口 IP）；旧配置迁移不丢设置。 |
| **C-07** 快捷磁贴 `TileService` + 通知实时速率 | 待认领 | — | 新 `core/vpn/QingyuTileService.kt`、`AndroidManifest.xml`（`BIND_QUICK_SETTINGS_TILE` + `QS_TILE`）<br>`core/vpn/QingyuVpnService.kt`（通知栏每秒刷新 ↑↓ / 当前模式与节点，带断开按钮）<br>`tools/sanity_check.py`（如加入 Manifest 断言需同步） | 来源 BENCHMARK P1-3。下拉快捷面板一键连接 / 断开并显示当前状态（锁屏可用 `unlockAndRun`）；通知栏显示实时上下行速率、当前模式、当前节点与「断开」动作；未连接时磁贴显示未连接；Android 13+ 通知权限未授时不崩溃。 |
| **C-08** KernelSU / Magisk 标准模块 + Android 14+ APEX 系统 CA | 待认领 | — | 新模块模板（`module.prop`、`service.sh`、`post-fs-data.sh`、`boot-completed.sh`、`action.sh`、`uninstall.sh`）打进 `res/raw` 或 assets<br>`core/remote/RootDaemonInstaller.kt`（安装 / 升级 / 迁移自 `service.d`；升级保留用户配置）<br>`core/root/RootManager.kt`（CA 挂载计划 → 真实执行：`/apex/com.android.conscrypt/cacerts` tmpfs + `mount --bind`，`service.sh` 校验并补挂已运行进程）<br>`ui/screens/RootModeScreen.kt` | 来源 BENCHMARK P1-5 / DEEPDIVE §4.6。标准模块目录 `/data/adb/modules/qingyu/`（不再只依赖 `service.d`），含看门狗 / 规则 / 日志轮转 / `action.sh`（重启内核、重载规则）/ `uninstall.sh`；旧 `/data/adb/service.d/99-qingyu-remote.sh` 自动迁移并保留兼容；模块升级备份并恢复用户配置；`post-fs-data.sh` 不做重活、不阻塞开机；Android 14+ `cacerts` 以只读 APEX 方式挂载成功且开机后新启动的 App 信任系统 CA（仅用户显式开启 MITM 时）。 |

### 同批配套（0.4.0 建议一起做，来自第一/二轮的 P0/P1 与运行时项）

| ID | Status | Owner | Files Touched | Acceptance Criteria |
| --- | --- | --- | --- | --- |
| C-09 DNS 防泄漏完整块 + TUN 注入补全 + 栈自选 | 待认领 | — | `core/loon/YamlExporter.kt`、`core/engine/MihomoEngine.kt`、`core/model/Models.kt`、`ui/screens/DnsScreen.kt` | 在 H-09 基础上补 `dns.listen`、`respect-rules`、自定义 DNS 的 localhost 拒绝；`tun.stack` 可切（`mips` / `gvisor` / `mixed` / `system`，默认 `mips` 或按设备探针）；私人 DNS 检测提示；`strict-route`、`disable-icmp-forwarding`、`mtu`、`inet6-address` 写入；`tun.exclude-package` 不误进 `com.android.captiveportallogin`。 |
| C-10 日志轮转 + 内存上限 | 待认领 | — | `core/engine/MihomoEngine.kt`（`mihomo.log` > 2 MB 轮转 `.1`，`tailOf` 改 `RandomAccessFile`；`GOMEMLIMIT` / `GOGC` 注入子进程环境）、`core/engine/CoreUpdater.kt`（16 KB `p_align` 校验）、`res/raw/qingyu_remote_daemon.sh` | C-10 / C-26 / C-11 / R-4 / §7.3。`log-level: warning` 写入 YAML 并可开「详细日志」；启动不清空上次日志而是轮转；热更内核拒绝非 16 KB 对齐的 ELF；子进程设 `GOMEMLIMIT=96MiB` / `GOGC=50`。 |
| C-11 批量测速并发池 + 取消 + 稳定排序 + 诚实估算 | 待认领 | — | `ui/QingyuViewModel.kt`、`ui/screens/NodesScreen.kt`、`ui/components/Glass.kt` | DEEPDIVE C-14 / C-15 / C-17。固定并发 8 的工作池 + 全局限时 + 可「取消测速」+ 进度 `(done/total)`；测速期间冻结排序、完成后统一重排（`compareBy({ ms }, { name })`）；未连接时的估算值不写入真实 `ms`（只内存显示「≈」并灰显）。 |
| C-12 生命周期 / 网络跟随 / 停止路径安全 + 版本与配置健壮性 | 待认领 | — | `core/vpn/QingyuVpnService.kt`（`onDestroy` 异步停引擎、`pfd` `try/finally` 不泄漏、`onTaskRemoved` 不自杀、`NetworkCallback` → `setUnderlyingNetworks`、网络切换自动重连）、`core/engine/MihomoEngine.kt`（`stripManagedTopLevel` 正则放宽、免 Root 不追加裸 `tun:`）、`core/net/SubscriptionFetcher.kt`（`parseUserinfo`）、`ui/QingyuViewModel.kt`（DiagLog 写入口脱敏）、`QingyuViewModel` 拆分 | DEEPDIVE C-20 / C-18 / C-38 / C-24 / R-21 / R-6。停止 / 销毁不阻塞主线程（无 ANR）；fd 不泄漏；网络切换后自动重连并把结果写日志；`stripManagedTopLevel` 支持带引号 / 带空格的顶层键；DiagLog 默认脱敏（可开「显示原文」）；OEM 电池引导按厂商两步走（先 Doze 豁免再「无限制」）；`QingyuViewModel`（≈2,589 行）按 `ConnectionController / SubscriptionController / UpdateController / ProfileController / RulesController` 拆出。 |

---

## 里程碑 3 · `v0.5.x` Ultimate Interop（全协议、多内核互通、脚本与 MITM）

> 目标：`QingyuConfig` + `CoreAdapter` 落地，第二个内核 sing-box 可切换，生态转换（Sub-Store / resource-parser）真正可用，Root 下 QuickJS 脚本与 MITM，`legacy` flavor 覆盖 API 24 + `armeabi-v7a`。

| ID | Status | Owner | Files Touched | Acceptance Criteria |
| --- | --- | --- | --- | --- |
| **U-01** `QingyuConfig` 规范模型 + `CoreAdapter` 抽象 + `MihomoAdapter` | 待认领 | — | `core/model/QingyuConfig.kt`（新）、`core/engine/CoreAdapter.kt` + `CoreCapabilities.kt` + `LossReport.kt`（新）、`core/loon/YamlExporter.kt` → `MihomoAdapter`、`core/engine/MihomoApiClient.kt` → `ClashApi`、`core/engine/ProfileUiSync.kt`、`ui/QingyuViewModel.kt` | 来源 DEEPDIVE §7.2。`ProxySpec` 按协议分字段；`MihomoAdapter.render(cfg, ctx)` 行为与现 `YamlExporter` 一致（全部现有单测通过）；`CoreCapabilities` 驱动 UI 显隐；`LossReport` 列出逐条丢失 / 近似项；`CoreAdapter.validate` 接入 `mihomo -t`。 |
| **U-02** `SingBoxAdapter`（第二内核）+ 多内核分发 | 待认领 | — | 新 `core/engine/SingBoxAdapter.kt`（`QingyuConfig` → sing-box JSON、`sing-box check -c config.json -D <dir>`、`experimental.clash_api` 控制）<br>`app/build.gradle.kts`（`productFlavor`：`mihomo` / `singbox` / `xray` / `all`）<br>`core/engine/CoreEngine.kt` / `MihomoEngine.kt`（按 flavor / 选择加载内核）<br>`ui/` 内核选择与能力灰显 | 来源 DEEPDIVE §7.2。`QingyuConfig` 可无损 / 最小损失渲染成 sing-box JSON，并经 `sing-box check` 通过；`/proxies` 等 Clash API 兼容端点可用（逐端点核对）；`productFlavor` 各自只带各内核二进制；不支持的项灰显 + 写入 `LossReport` 原因；同一份配置可在 mihomo / sing-box 间切换。 |
| **U-03** `Sub-Store` / `resource-parser` 真正可用 | 待认领 | — | `core/loon/LoonConfConverter.kt` / `core/parser/UniversalResourceParser.kt`（sing-box JSON 子集、QX `.conf` 段识别、`.sgmodule/.lpx` 的 `[Rule]` 转 mihomo 规则、`rule-providers` 的 `domain/ipcidr` + `format: mrs`、`sub-rules`）<br>`core/net/SmartHttp.kt`（资源解析器前置转换：走安全 DNS / 本机代理 / 失败回落原 URL）<br>`ui/screens/GeneralScreen.kt`（URL 输入、转换结果预览与 Loss 提示） | 来源 BENCHMARK §5 / P1-6 / P2。设置里的「资源解析器 URL」不再是只保存：订阅拉取 / 导入时经解析器转换并可预览，失败时给出原因并回落原始内容；导出支持 `format: mrs` 与 `sub-rules`；跨生态导入不静默丢字段（写入 LossReport）。 |
| **U-04** QuickJS 脚本引擎（Root） | 待认领 | — | 新 `core/script/QuickJsEngine.kt`（嵌入 QuickJS、沙箱与超时）、`core/loon/`（Rewrite / `http-request` / `http-response` 脚本接入）、`core/model/Models.kt`（脚本启用 / 权限）、`ui/screens/ExtensionsScreen.kt`（脚本编辑器 + 运行日志）、MITM 代理入站配合 | 来源 BENCHMARK §4.2 / P2。仅 Root 模式且用户显式开启时生效；脚本有超时与内存上限、异常不拖垮内核；Rewrite / 脚本开关从「只保存」变为真实生效；界面写清「需要 MITM 才能解密 HTTPS」。 |
| **U-05** MITM 证书与本地代理（Root + APEX CA） | 待认领 | — | 新 `core/mitm/`（CA 证书生成 / 安装、本地 MITM 代理、`RootManager.defaultPinBypassPackages` 绕过名单）、`res/raw` / 模块脚本（APEX CA 挂载，见 C-08）、`ui/screens/ExtensionsScreen.kt` / `RootModeScreen.kt` | 来源 BENCHMARK P1-5 / P2。Root 且显式开启时生成独立 CA 并挂载到系统信任库（Android 14+ APEX）；MITM 仅对未在绕过名单的 App 生效（银行 / 支付默认绕过）；关闭后卸载证书、清理挂载；未 Root 时开关禁用并写明原因。 |
| **U-06** `legacy` flavor（API 24 + `armeabi-v7a`） | 待认领 | — | `app/build.gradle.kts`（`flavorDimensions` + `legacy` minSdk 24、`abiFilters` 加 `armeabi-v7a`）<br>兼容层：`java.util.Base64` → `android.util.Base64`、`Process.isAlive/destroyForcibly/waitFor(timeout)` → 兼容封装、`NotificationChannel` 加 `SDK_INT >= 26` 守卫<br>`core/net/UpdateManager.kt` / `CoreUpdater.kt`（armv7 内核资产）<br>`.github/workflows/build-apk.yml`（**由维护者改**：armv7 内核 + legacy 包） | 来源 DEEPDIVE §7.1。`legacy` flavor 可在 API 24 模拟器 / 真机（或至少 armv7 模拟器）安装启动；`minSdk 26` 主 flavor 行为不变；`tools/sanity_check.py` 相应断言同步；CI 产出 `legacy` APK 并如实标注测试范围。 |

### 同批候补（0.5.x 长尾）

| ID | Status | Owner | Files Touched | Acceptance Criteria |
| --- | --- | --- | --- | --- |
| U-07 跨生态无损导出 | 待认领 | — | `core/engine/CoreAdapter.kt`（`render` 输出多目标）、`ui/screens/YamlPreviewScreen.kt` | `QingyuConfig` 可导出 mihomo YAML / sing-box JSON / xray JSON（导入到别的客户端可用）；每份导出附 `LossReport`。 |
| U-08 协议长尾 | 待认领 | — | `core/loon/UriParser.kt`、`core/loon/YamlExporter.kt`、`core/loon/LoonConfConverter.kt` | `wireguard / snell / mieru / naive / ssh` URI 与导出；`[Proxy Chain]` → `dialer-proxy`；`clash://install-config` 深链；`sniffer` 加 `override-destination` / QUIC；一键禁 QUIC 规则；`fake-ip-filter-mode: rule` 高级模式。 |
| U-09 MCP 本机端口 2729 + WebUI | 待认领 | — | 新 `core/remote/LocalMcpServer.kt`、`ui/screens/McpScreen.kt` | 本机 `127.0.0.1:2729` 真正监听（仅本机 / 用户显式开放局域网），鉴权 key 来自 `AppState.mcp`，敏感权限默认关；远程 `/mcp` 行为不变。 |
| U-10 Cleanup / 无障碍 / 性能收尾 | 待认领 | — | `ui/` 全局（`collectAsStateWithLifecycle`、`contentDescription`、`TextOverflow.Ellipsis`、`imePadding`）、`core/loon/RouteTester.kt`（IPv6 host / `IP-CIDR6` 位比较）、`ui/QingyuViewModel.kt`（OkHttpClient 复用） | DEEPDIVE C-21～C-38 余项：`collectAsStateWithLifecycle` 替换后台仍收集的 `StateFlow`；图标按钮补 `contentDescription`；`RouteTester` 支持 IPv6；4 个 OkHttpClient 复用 / 停止时关闭；字体放大 2.0 不截断。 |

---

## 定义完成（DoD）

- [ ] `python3 tools/sanity_check.py` 退出码 0（若涉及版本号 / 文案 / Manifest 断言，已同步更新脚本）。
- [ ] `gradle :app:compileDebugKotlin` 与 `gradle :app:testDebugUnitTest` 通过；新增逻辑有对应 JVM 单测。
- [ ] `TASK-BOARD.md` 的 `Status` / `Owner` 已更新；如发现新缺陷已另开 `H-xx / C-xx / U-xx` 行。
- [ ] PR 描述里如实写明「已编译 / 单测通过」与「真机验证（机型、Android 版本、Root 管理器 / 内核版本）」——未验证就写未验证。
- [ ] 没有提交任何令牌、真实订阅 URL / 节点凭据、私钥、除公开 debug 证书外的 keystore（见 `CONTRIBUTING.md` §5）。
