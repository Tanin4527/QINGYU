# 轻羽 · 第二轮地毯式深挖（真实 Issues / 用户痛点 / 源码显微镜 / 前辈避坑史）

> 审计对象：`projects/qingyu/android/`（HEAD `dc27a1a`，`versionName 0.3.6` / `versionCode 14`，`minSdk 26` / `targetSdk 35`，Kotlin + Compose，内核 `MetaCubeX/mihomo v1.19.36`）
> 审计日期：2026-12-27 · **只读审计，没有改动 `projects/qingyu/android/` 任何一行代码**
> 与第一轮的关系：第一轮（`OPEN-SOURCE-BENCHMARK.md`）讲的是「架构/能力差距」；这一轮只讲**真机翻车现场、真实 GitHub Issue、逐行代码里的微小 bug、以及前辈们踩过的坑**，不重复第一轮已经写过的结论（重复处会标「同 R1」）。
> 严重度口径：**致命**（安全 / 断网 / 数据丢失）· **严重**（用户能明显感觉坏掉或误解状态）· **体验**（能忍但烦）· **细节**（改起来几分钟的打磨项）。

---

## 0. 先看结论（最值得先修的 12 件事）

| # | 新发现 | 严重度 | 落点 |
| --- | --- | --- | --- |
| 1 | **测速失败 / 未测速的节点被画成「拦截」**：`ms == 0` 同时代表 REJECT 节点和「测速失败」，文案只有一个「拦截」 | 严重 | `ui/components/Glass.kt:382-402`、`ui/QingyuViewModel.kt:1118,1198` |
| 2 | **任何 App / 网页都能用 `qingyu://off` / `mode?v=direct` 静默断掉代理或切直连**（MainActivity `exported=true`，深链无确认） | 严重 | `AndroidManifest.xml:48-77`、`MainActivity.kt:111-155` |
| 3 | **冷启动深链有时序竞争**：`onCreate` 里立刻处理 `qingyu://…`，此时 DataStore 状态还没读完（`_state` 是默认示例配置），可能把「默认示例配置 + 深链改动」写回 DataStore，覆盖用户真实配置 | 严重 | `MainActivity.kt:70-75,111-155`、`ui/QingyuViewModel.kt:296-303,421-433` |
| 4 | **后台耗电三件套**：引擎每 2 秒轮询 `/connections` 不看息屏；Root 守护每 10 秒 `dumpsys activity services` 一到两次；远程页 `while(true) delay(2000)` 唯一定时轮询 | 严重 | `core/engine/MihomoEngine.kt:400-425`、`res/raw/qingyu_remote_daemon.sh`（`app_service_alive`）、`ui/screens/RemoteControlScreen.kt:88-93` |
| 5 | **内置配置的 DNS 块太薄**：没有 `default-nameserver` / `proxy-server-nameserver` / `fallback…` / `dns.listen`；`fake-ip-filter` 默认只有 `*.apple.com, *.icloud.com`（NTP / captive portal / STUN / `.lan` 全没有） | 严重 | `core/loon/YamlExporter.kt:208-251`、`core/model/Models.kt:365-376` |
| 6 | **Root 模式下点连接也要弹系统 VPN 授权框**（Root 模式根本不用 VpnService 的 `establish()`） | 体验 | `MainActivity.kt:92-99` |
| 7 | **`START_STICKY` 重启后运行模式丢失**：`onStartCommand(intent==null)` → `RunMode.fromKey(null)` 永远回到「免 Root VPN」，Root 用户的隧道重启后变成占位 TUN | 严重 | `core/vpn/QingyuVpnService.kt:131-143`、`core/model/Models.kt:27` |
| 8 | **启动失败后前台服务不退出**：失败只广播 + 改通知文案「未连接」，没 `stopSelf()`，通知常驻且系统会继续拉起 | 体验 | `core/vpn/QingyuVpnService.kt:236-247,161-175` |
| 9 | **`ConfigStore.normalize()` 会把「从配置档案同步来的策略组」的成员全部过滤掉**（成员是节点显示名，不是 `sub_xxx` 节点 id），现在只是靠「每次冷启动 ProfileUiSync 重新同步」把洞补上 | 体验（潜在） | `core/data/ConfigStore.kt:100-105` vs `core/engine/ProfileUiSync.kt:303-321` |
| 10 | **Root 守护不是看门狗**：mihomo 进程死了它只上报 `mihomoRunning=false`，不会自动重启隧道；只管复活 App 远程服务 | 严重 | `res/raw/qingyu_remote_daemon.sh`（`main_loop`） |
| 11 | **免 Root TUN 的「分应用绕过」存在可被绕过/泄露服务端 IP 的已知风险**（v2rayNG #6465：`addDisallowedApplication` 只改默认网络，App 仍能 `SO_BINDTODEVICE tun0`）；未来接真 TUN 时必须默认封掉 `__unknown_app__`（v2rayNG 必须的修补） | 严重（引入真 TUN 时） | 见 §2.3 R-11 |
| 12 | **批量测速 `chunked(4)` 按批串行等最慢的**：100 个死节点 × 5 s 超时 ≈ 2 分钟，且无取消；同时按延迟排序时列表随结果实时重排「乱跳」 | 体验 | `ui/QingyuViewModel.kt:1178-1192`、`ui/screens/NodesScreen.kt:113-121` |

> 老沫的终极目标「支持由历史最早的一批至最新系统、全协议适配、内核互通」：架构蓝图见 **§7**（全版本 Android 兼容矩阵 + `CoreAdapter` 多内核抽象 + 16 KB 页大小实测结论）。已停更/归档前辈项目的可继承遗产见 **§4.6**。

---

## 1. 方法与证据口径

- **真实 Issue**：用 GitHub Search API 在 6 个仓库（`concord-net/FlClash`（原 `chen08209/FlClash`，已改名）、`MetaCubeX/ClashMetaForAndroid`、`MetaCubeX/mihomo`、`SagerNet/sing-box`、`2dust/v2rayNG`、`taamarin/box_for_magisk`）按「电量/杀后台/OEM/真实 App 翻车/网络切换/DNS·Fake-IP/QUIC/IPv6/MTU/Root」等关键词检索，按评论数排序后逐条读正文（`gh api repos/<owner>/<repo>/issues/<n>`）。共读 40+ 个 Issue 原文。
 UP 注：`MetaCubeX/ClashMetaForAndroid` 与 `SagerNet/sing-box-for-android` **仓库已关闭 Issues**（`has_issues=false`），所以 CMFA/SFA 的用户现场只能从它们的上游内核仓库（mihomo / sing-box）与第三方仓库（FlClash、v2rayNG、box_for_magisk）的 Issue 里反推。
- **源码显微镜**：直接读 `projects/qingyu/android/app/src/main/` 下 30 多个文件（VpnService、远程服务、守护脚本、引擎、更新器、订阅、DNS、ViewModel、各页面与组件），引用格式 `相对 core/ 的路径:行号`。
- **外部事实**：Android 官方文档 / Google Issue Tracker / dontkillmyapp.com / mihomo、sing-box、Loon 官方文档与实际源码。

---

## 2. 真实 GitHub Issue 深挖

### 2.1 电量 / 发热 / 后台唤醒（和轻羽的对照）

| # | Issue / 来源 | 现象与根因 | 对轻羽的落点 | 严重度 | 具体修法 |
| --- | --- | --- | --- | --- | --- |
| R-1 | FlClash #3174（open，2026-12-06）<https://github.com/concord-net/FlClash/issues/3174> | 审计指出 3 处后台耗电根因：**只要有活跃连接就 1 s 一次轮询 `/connections` 的定时器在后台/息屏期间从不暂停**；事件流 + UI 仪表盘组件持续重绘；托盘网速 1 s 定时器。 | 轻羽的「同一类坑」：`MihomoEngine.startWatch()` 每 2 s `GET /connections`，没有息屏/后台感知（`core/engine/MihomoEngine.kt:400-425`）；`/traffic` 长连接也是常开（`:392-398`）。 | 严重 | 加 `PowerManager.isInteractive` / `ProcessLifecycleOwner` 可见性门控：息屏/后台把 `/connections` 降到 ≥ 15 s 或停掉（UI 重新可见时立刻补一帧），`/traffic` 在息屏时断开流（或保持流但不再写 `MutableStateFlow`）。 |
| R-2 | v2rayNG #4641（closed，2025-06-05）<https://github.com/2dust/v2rayNG/issues/4641> | 运行十几小时后 CPU 400%+、异常流量，疑似回环。 | 与 mihomo #2382（见 R-15）同类；轻羽 Root 模式 `tun.auto-route: true` 但**没有** `strict-route`、也没有把 `routing-mark` / 内核自身排除做好（同 R1 §6.2）。 | 严重 | 按 R1 §6.2 补防环：exclude 自身 + relay DIRECT 已有 ✓；建议加 `strict-route: true`（Android 上也是 DNS hijack 生效前提，见 §4 mihomo 文档引用）与 `disable-icmp-forwarding: true`（mihomo 专门为「ICMP 回环」加的开关，见 mihomo docs config.yaml）。 |
| R-3 | FlClash #3372（closed，2026-12-23）<https://github.com/concord-net/FlClash/issues/3372> | TUN 模式 CPU 异常高，日志只有 `ICMP IPV6 address did not answer: timed out`。 | 轻羽默认 `ipv6` 由 `general.ipMode` 控制，但 Root tun 没显式写 `disable-icmp-forwarding`；IPv6 半开时也可能出现 ICMP 探活风暴。 | 体验 | 注入 `disable-icmp-forwarding: true`；`ipMode=v4-only` 时确保 config 顶层 `ipv6: false` 且 tun 不分配 v6（同 R1 §8#18）。 |
| R-4 | FlClash #2815（open，20 评）<https://github.com/concord-net/FlClash/issues/2815>、#3271（v0.9.6 内存 400 MB+）<https://github.com/concord-net/FlClash/issues/3271> | 「轻量模式」：绝大多数时间 GUI 在后台挂着占 180–250 MB；升级后内存飙到 400 MB+。 | 轻羽 Compose 界面 + ViewModel 常驻进程（`_trafficHistory` 每秒追加、`collectAsState` 全程运行 `ui/QingyuViewModel.kt:394-397`）；mihomo 用独立进程，但**没设 `GOMEMLIMIT`/`GOGC`**（同 R1 §9）。 | 体验 | ① `ProcessBuilder.environment()` 里设 `GOMEMLIMIT=96MiB`（或设备内存 1/8）、`GOGC=50`；② YAML 注入 `geodata-loader: memconservative`；③ `traffic` 收集在 `ProcessLifecycleOwner` 不可见时暂停写 history。参考 FlClash `core/hub.go` 的 `initMemoryLimit()`（Go 堆软上限 = 设备内存 1/8）与 `onTrimMemory → forceGC`。 |
| R-5 | sing-box #3402（open）<https://github.com/SagerNet/sing-box/issues/3402> | **Go 运行时用 `CLOCK_MONOTONIC`，设备息屏休眠期间计时暂停**，WireGuard keepalive 在息屏后失效（官方 WireGuard App 打了 `CLOCK_BOOTTIME` 补丁才正常）。 | 轻羽内置 WireGuard/Tailscale（都是 Go/mihomo 实现）——息屏后长连（Tailscale、WG）掉线属**内核上游行为**，不是配置问题。 | 细节（认知） | 在界面上对 WireGuard/Tailscale 节点加一句提示「息屏后可能需重连」；不要为此承诺「息屏不断」。 |

### 2.2 国产 OEM 杀后台 + Android 12+ Phantom Process Killer

| # | 来源 | 事实 | 对轻羽的落点 | 严重度 | 修法 |
| --- | --- | --- | --- | --- | --- |
| R-6 | FlClash #3132（closed，2026-11-28，HyperOS OS4.0.8 / Android 17）<https://github.com/concord-net/FlClash/issues/3132> | 小米 PowerKeeper 检查 **Doze 白名单**：不在白名单时，用户选的「无限制」几分钟后被自动改回「智能限制后台运行」（日志 `not in doze whitelist, revert bgControl to miui_auto`）。**必须先申请 Doze 豁免，再引导「无限制」**。 | 轻羽有 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` + 远程页一键按钮，但**顺序与引导文案没按小米的坑来**；也没有「最近任务锁定/自启动」引导。 | 严重 | 电池优化引导改成两步：① 先 `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`（进 Doze 白名单）；② 再跳 `ACTION_APPLICATION_DETAILS_SETTINGS` 让用户选「无限制 / 自启动 / 锁定最近任务」；并按厂商（`Build.MANUFACTURER`）显示对应文案（MIUI/HyperOS、ColorOS（OplusAthena）、OriginOS、HarmonyOS、OneUI）。 |
| R-7 | AdGuard for Android #6020 / #6073（2026-03 / 04）<https://github.com/AdguardTeam/AdguardForAndroid/issues/6020> · <https://github.com/AdguardTeam/AdguardForAndroid/issues/6073> | HyperOS 上 **VPN 前台服务也会被系统在长闲置/夜间杀掉**；`No restrictions` 设置每 10–12 h 被清回 optimized；OnePlus 的 OplusAthena 按「最近任务锁定列表」杀（`o-kill(4010) subreason 6010`）。AdGuard 官方说：**同进程的 Watchdog 救不了被整进程杀死的情况**。 | 轻羽 Root 守护（`service.d`）是唯一在 App 进程被杀后还活着的组件——但见 R-10，它不会拉起隧道；免 Root 模式下 App 被杀 = 隧道没了。 | 严重 | ① Root：守护盯 `mihomo_running`，死了按退避自动拉起（并在日志里写「自动恢复」）；② 免 Root：接 `VpnService` 的 Always-on VPN +「永久 VPN 锁定」引导，并提示用户做上述 OEM 设置；③ 在 `QingyuVpnService` 里实现 `onTaskRemoved` 不自杀（同 R1 §8#12）。 |
| R-8 | FlClash #2076（HyperOS 3.0.303.0 锁屏易断）<https://github.com/concord-net/FlClash/issues/2076>、#2631（睡醒就断，Clash Meta 没事）<https://github.com/concord-net/FlClash/issues/2631>、#2245（魅族 Flyme service disconnect）<https://github.com/concord-net/FlClash/issues/2245>、sing-box #2384（小米 SFA 服务不能启动）<https://github.com/SagerNet/sing-box/issues/2384>、v2rayNG #2552（华为 HarmonyOS 4 后台一阵子后 App 全断网、提示找不到 DNS）<https://github.com/2dust/v2rayNG/issues/2552> | OEM 保活策略各家不同；华为案例的典型表现是「后台被限后系统 DNS 解析失效」而不是连接断开。 | 轻羽没有针对 OEM 的诊断输出（电池白名单状态有，但没有厂商/自启动/最近任务提示）；`RemoteCommandExecutor.buildStatus()` 只报 `batteryOptimizationIgnored`。 | 体验 | `status` 增加 `manufacturer/model/sdkInt`、`isIgnoringBatteryOptimizations`、`isPowerSaveMode`、`isBackgroundRestricted`（`ActivityManager.isBackgroundRestricted()` 需要 API 28+）、`isInteractive`；遇到断连时 DiagLog 写一条「排查指引：设置→电池→无限制」。 |
| R-9 | FlClash #3164（前台通知保活，提「挂起时无前台通知会被清理」）<https://github.com/concord-net/FlClash/issues/3164> | 即使开着自启动，无前台通知的挂起态也可能被清。 | 轻羽 VPN 服务与远程服务**都已经是 `specialUse` 前台服务 + 常驻通知** ✓（`AndroidManifest.xml:151-165`）。 | 保持 | 不要为了「省通知」去掉前台通知；若要做「按需运行」模式，必须像 NekoBox 那样把核心放独立进程（`:bg`）。 |
| R-10 | Android 12+ Phantom Process Killer（Google Issue Tracker 205156966；Termux #2366）<https://issuetracker.google.com/issues/205156966> · <https://github.com/termux/termux-app/issues/2366> | Android 12 起系统追踪 App fork 出的**子进程**（`Runtime.exec()` 起的都算），全机合计超过 **32 个**或后台「过度 CPU」就 SIGKILL；root 起的进程不受 App 限制，但 App 进程内的子进程会被算总数。开关：`settings put global settings_enable_monitor_phantom_procs false`（Android 12L+ 开发者选项 / root `setprop persist.sys.fflag.override.settings_enable_monitor_phantom_procs false`）。 | 轻羽是**把 mihomo 作为 App 的子进程 `ProcessBuilder` 启动**（`MihomoEngine.launchAsApp`），免 Root 时这正是 Phantom Process Killer 的管辖对象（App 退到后台 + mihomo 常驻 = 1 个 phantom；如果同时起了 `su`（Root 模式在 App 进程下的 shell）再 fork 一个 mihomo，是 2 个）。**真机 root 模式也应在诊断里说明这一点**。 | 体验（认知） | ① 免 Root 过渡方案里在设置/诊断页写明「免 Root 内核以子进程方式运行，部分 Android 12+ 国产 ROM 可能清理子进程，建议用 Root 模式或把轻羽设为无限制」；② 长期（R1 的 B 路线：把内核做成 `libmihomo.so` 进程内库）彻底摆脱子进程；③ 可选：Root 模式下 `setprop persist.sys.fflag.override.settings_enable_monitor_phantom_procs false`（会动系统设置，必须用户显式同意）。 |
| R-11 | box_for_magisk #55（MIUI 13 + KernelSU，分应用代理后耗电是客户端数倍）<https://github.com/taamarin/box_for_magisk/issues/55> | root 侧 tproxy/sing-box 模块耗电异常；用户已排除流量因素。 | 轻羽 Root TUN 由 mihomo 自己开（不是模块），但若 0.4.0 做 TPROXY，要吸取这个教训：规则里内网/自身 uid RETURN，避免 `lo` 回环导致 CPU 常亮。 | 体验 | 见 R1 §7.3 的探针 + 「后装先删」；监控 `top` CPU 阈值写入诊断日志。 |

### 2.3 真实 App 翻车（微信 / 银行 / 检测 / 推送 / 热点 / 投屏 / 游戏 / QUIC）

| # | 来源 | 现象与根因 | 对轻羽的落点 | 严重度 | 修法 |
| --- | --- | --- | --- | --- | --- |
| R-12 | FlClash #1269（51 评，0.8.86 DNS 泄露）<https://github.com/concord-net/FlClash/issues/1269> | 不管怎么改 DNS 覆写，日志里都出现「用 system DNS 解析」→ browserleaks 看到运营商 DNS。 | 轻羽更严重：**内置配置根本没有 `default-nameserver`、`proxy-server-nameserver`、`fallback` 与 `dns.listen`**（`YamlExporter.kt:208-251` 只写 `enable/enhanced-mode/ipv6/nameserver/nameserver-policy/fake-ip-filter`）；而 `dns.fallback=true` 这个开关**只写进了一行注释**（`YamlExporter.kt:250`），完全是死设置。 | **致命（隐私）** | 补齐标准 DNS 块（见 §5 的「DNS 参考配方」）；把 `fallback` 开关接上；非 Root 模式根本没有 DNS 劫持，界面必须写清（同 R1 §8#15）。 |
| R-13 | box_for_magisk #173（sing-box 核心 DNS 泄露，1.7.3 起）<https://github.com/taamarin/box_for_magisk/issues/173>、#142（tproxy+fake-ip 下 VoWiFi 不通）<https://github.com/taamarin/box_for_magisk/issues/142> | 透明代理+TUN 下 DNS 没有真正落到内核；VoWiFi（UDP 4500）、3GPP 域名需要 `fake-ip-filter` 放行 `+.pub.3gppnetwork.org`。 | 轻羽默认 `fake-ip-filter` 只有 `*.apple.com, *.icloud.com`（`Models.kt:373`）——**运营商 VoWiFi、NTP、captive portal、STUN、`.local`/`.lan` 全被 fake-ip 抓走**。 | 严重 | 默认 fake-ip-filter 至少加：`*.lan`、`+.local`、`+.msftconnecttest.com`、`+.msftncsi.com`、`connectivitycheck.gstatic.com`、`captive.apple.com`、`time.*.com`、`ntp.*.com`、`pool.ntp.org`、`+.stun.*.*`、`localhost.ptlogin2.qq.com`、`+.pub.3gppnetwork.org`、`+.qq.com`（微信登录跳转）。 |
| R-14 | mihomo #63（Android 12，tun dns-hijack 截不到系统 DNS，明文发给路由器）<https://github.com/MetaCubeX/mihomo/issues/63>、#1554（IPv6 DNS 劫持失效）<https://github.com/MetaCubeX/mihomo/issues/1554>；mihomo TUN 文档 | Android 上 **开启「私人 DNS」（DoT）后 `dns-hijack` 无法自动劫持**；`strict-route` 是「Android 上 DNS 劫持生效」的前提（官方原话）。Android 12+ 默认系统 DNS 可能走 DoT/DoH，从 53 端口绕过去。 | 轻羽 Root 配置（`MihomoEngine.kt:629-646`）没有 `strict-route`、没有 `tun.mtu`、没有 IPv6 规则。 | 严重 | 注入 `strict-route: true`（注意可能挡住 LAN 主动访问，做成高级开关默认开）；诊断里检测「私人 DNS」是否开启（`Settings.Global` 的 `private_dns_mode`，可读），开启时提示关闭或改用 TUN 的 `dns-mode`。 |
| R-15 | mihomo #2382（CPU 高，疑似 ICMP 回环）<https://github.com/MetaCubeX/mihomo/issues/2382>、#1698（TUN 会回应任何 ICMP 请求）<https://github.com/MetaCubeX/mihomo/issues/1698> | TUN 默认回 ICMP，回环时 CPU 飙升；mihomo 提供 `disable-icmp-forwarding: true` 关掉。 | 同 R-3。 | 体验 | 注入 `disable-icmp-forwarding: true`。 |
| R-16 | v2rayNG #5457（347 评，俄罗斯检测 VPN：扫开放 SOCKS5 端口、utun 接口）<https://github.com/2dust/v2rayNG/issues/5457>、#6465（open，分应用绕过泄露服务器 IP）<https://github.com/2dust/v2rayNG/issues/6465> | ① 本地 SOCKS/HTTP 端口**任何本机 App 都能连**（`mixed-port: 7890` 默认 127.0.0.1，本机 App 可通过它探测/借用）；② 被分应用排除的 App 仍能 `SO_BINDTODEVICE tun0`（kernel ≥ 5.7）走 TUN，从而知道你的出口 IP。 | 轻羽 `mixed-port: 7890` 常开并且绑定 127.0.0.1（`MihomoEngine.kt:610`）；`allowWifiAccess` 时还会 `bind-address: "*"` 暴露到 Wi-Fi（**无认证**，`MihomoEngine.kt:614-615`）。免 Root 的「分应用绕过」就是 `addDisallowedApplication`（`QingyuVpnService.kt:279-287`）。 | 严重（安全） | ① `allow-lan` 打开时在界面显式警告「同一 Wi-Fi 下任何人都能免费使用你的节点，公共 Wi-Fi 请勿开启」，并考虑随机端口/认证（或只绑定 WiFi 网卡 IP 而不是 `*`）；② 接真 TUN 后加 `__unknown_app__ → REJECT` 兜底规则（v2rayNG #6465 的修法）；③ 认真考虑在不需要「外部浏览器配代理」时关闭 `mixed-port`（或按需启动）。 |
| R-17 | FlClash #2657 / #2702 / #2715 / #2697（2026-10，小米/荣耀/鸿蒙 把 APK 标成「诈骗/恶意应用」禁装）<https://github.com/concord-net/FlClash/issues/2657> · <https://github.com/concord-net/FlClash/issues/2702> · <https://github.com/concord-net/FlClash/issues/2715> | 国产 ROM 的反诈/应用安全库把代理 APK 标诈骗，**没有「继续安装」选项**。 | 轻羽是自己签名 + GitHub Release 分发，同样会被盯上。 | 体验（分发） | 保留 GitHub Release 与 debug 签名说明；给用户写清「被系统拦时的安装办法」（关闭纯净模式/用 ADB `pm install`/Root 静默装——轻羽已有 `installViaRoot` ✓）；不要频繁改包名。 |
| R-18 | sing-box #3776（分应用代理与广告拦截冲突：被排除在国内 App 的流量不进内核，广告也拦不到）<https://github.com/SagerNet/sing-box/issues/3776> | 「分应用绕过」= 完全不管；用户以为「绕过国内 App」和「DNS 过滤」能同时要。 | 轻羽的设置页把 `appBypass` 写成「分应用代理」，文案容易让人误解为「只代理勾选的」。实际语义是「绕过（不走代理）」。 | 体验 | 文案改成「分应用绕过（勾选的应用不经过轻羽）」，并在说明里写「被绕过的应用不走规则/DNS 过滤」。 |
| R-19 | sing-box #4720（open，urltest 忽略 403 状态码把节点判为好）<https://github.com/SagerNet/sing-box/issues/4720>、#1902（连接不回收 `too many open files`）<https://github.com/SagerNet/sing-box/issues/1902> | 测速/健康检查只看连通不看状态码，会误判；长跑连接泄漏是「unified-delay / 长连接」通病。 | 轻羽的「真实测速」用的是 mihomo `/proxies/{node}/delay?url=http://cp.cloudflare.com/generate_204`（`MihomoApiClient.kt:296-320`）——**204 endpoint 本身能规避 403 误判** ✓；但默认 `internetTestUrl` 是 `http://wifi.vivo.com.cn/generate_204`（`Models.kt:383`），国内 204 端点对「国外节点是否真通」判断力弱。 | 细节 | 节点测速 URL 固定用 `cp.cloudflare.com/generate_204`（或用户可填），不要用国内 204 测「翻墙节点」。 |
| R-20 | mihomo #1571（Android HyperOS 下内核 TUN 与普通 VPN 共存）<https://github.com/MetaCubeX/mihomo/issues/1571> | Root 模式 TUN 不占系统 VPN 槽，但和「另一个 VPN App」同时跑时路由会打架（内核不感知系统 VPN 的 `tun0`）。 | 轻羽 Root 模式下如果用户同时开着别的 VPN（比如公司 VPN），`auto-route` 会抢默认路由。 | 体验 | 连接前检测 `ConnectivityManager.getNetworkCapabilities(activeNetwork)?.hasTransport(TRANSPORT_VPN)` 且不是自己 → 提示「检测到另一个 VPN 正在运行，Root TUN 可能与之冲突」。 |

### 2.4 网络边界：切换 / 热点 / IPv6 / MTU / QUIC

| # | 来源 | 现象与根因 | 对轻羽的落点 | 严重度 | 修法 |
| --- | --- | --- | --- | --- | --- |
| R-21 | FlClash #1975（Android 14 国内，**移动网络→Wi-Fi 切换后断网**；反过来 Wi-Fi→移动好一些；同条件 sing-box 官方版没问题）<https://github.com/concord-net/FlClash/issues/1975> | 切网后 `auto-detect-interface` 没及时换出口网卡 / DNS 缓存没刷。 | 轻羽 Root TUN 写死 `auto-detect-interface: true`（`MihomoEngine.kt:634`），但**App 侧没有任何网络变化监听**（同 R1 §8#9）；`QingyuVpnService` 也没 `setUnderlyingNetworks`。 | 严重 | `QingyuVpnService` 注册 `NetworkCallback`：默认网络变化时 ① 若 Root 模式，给控制器 `PATCH /configs` 不必要——mihomo 自己会检测（`auto-detect-interface`），但轻羽的**远程心跳 / 更新下载的 `LocalProxy` 探测**与 `setUnderlyingNetworks` 要更新；② 如果 3 s 内 `/connections` 不增长/心跳失败，主动触发「重连内核」并写日志「网络已切换，已重连」。 |
| R-22 | FlClash #2880（Android 开启 IPv6 后 IPv6 节点仍失败，配置里 `ipv6: false`）<https://github.com/concord-net/FlClash/issues/2880>、sing-box #3660（SFA ipv6 不工作）<https://github.com/SagerNet/sing-box/issues/3660> | 界面「开启 IPv6」和顶层 `ipv6: true` 是两回事，没写进内核配置就等于没开。 | 轻羽 `YamlExporter` 写 `ipv6: $ipv6`（`YamlExporter.kt:216`），但 `ipv6` 由 `state.general.ipMode` 推导，且 Root tun **没有 `inet6-address`**；`ipMode=dual` 时 tun 只有 IPv4 → IPv6 流量进不来（或被系统当 IPv4-only 处理）。 | 体验 | `ipMode != v4-only` 时 Root tun 注入 `inet6-address: [fdfe:dcba:9876::1/126]` 与 `route-address` 的 `::/1`+`8000::/1`（mihomo 默认已含，但要显式声明）；免 Root 的 TUN Builder 按 R1 加 IPv6 地址；界面把「IPv6 开关」与「顶层 ipv6」写清关系（学 FlClash #2880 的教训）。 |
| R-23 | mihomo #1903（Android 15 + 4.19 内核，`stack: system/mixed` 下 IPv6 不通，`gvisor` 正常）<https://github.com/MetaCubeX/mihomo/issues/1903>、#2069（Android 13，`system/mixed` 有「首次请求未被捕获」；评论区：安卓跑 mihomo 基本都配 gvisor；gvisor 内存比 system/mixed 高 50%+、热点转发在 gvisor 下跑不满）<https://github.com/MetaCubeX/mihomo/issues/2069> | **Android 上 `stack: mixed/system` 在多个机型上有 IPv6/首包丢失的实测问题；`gvisor` 更稳但更吃内存、热点转发差。** | 轻羽 Root tun 写死 `stack: mixed`（`MihomoEngine.kt:631`）。 | 严重 | 默认改 `stack: mips`（mihomo 1.19 官方默认与推荐）或 `gvisor`，并把 `stack` 做成「自动（默认 mips）/ gvisor / mixed / system + 检测到 IPv6 异常自动换栈」的可选项；在诊断日志里记当前 stack。 |
| R-24 | sing-box #1415（Android WireGuard 断网恢复后无法握手）<https://github.com/SagerNet/sing-box/issues/1415>、box_for_magisk #83（IPv6 公网前缀变化造成回环）<https://github.com/taamarin/box_for_magisk/issues/83> | 断网/前缀变化后旧连接不释放、策略路由仍指旧前缀。 | 轻羽 Root tun 不自写 ip rule（mihomo 自己管），但 `route-exclude-address` 不走前缀判断；问题较小。 | 细节 | 网络切换后（R-21 的回调）清一次 `/connections`（`DELETE /connections`）让长连接重建。 |
| R-25 | mihomo 文档（TUN）<https://wiki.metacubex.one/config/inbound/tun/>：`auto-redirect` 在 Android「仅转发本地 IPv4」；$# | 热点共享在 TUN/auto-redirect 下不可用。 | 轻羽 Root TUN 没开 `auto-redirect`（无影响）；热点共享目前完全没做。 | 细节 | 文档里标注「热点共享暂不支持（Android TUN 限制），可用 VPNHotspot」；R1 的 TPROXY 路线天然支持热点。 |
| R-26 | Loon 官方手册 `[General]`：`disable-udp-ports = 443,80`、`disable-stun = true`、`udp-fallback-mode = REJECT` <https://raw.githubusercontent.com/Loon0x00/LoonManual/master/docs/cn/general.md>；Loon 社区「拒绝 QUIC」插件（`PROTOCOL,QUIC,REJECT`）<https://github.com/am-tmac/loon-rules>；V2EX 帖（Loon v2 老断网 → QUIC Fallback Protection 背锅，403/卡 30 s）<https://www.v2ex.com/t/1124926> | 为什么 Loon/Surge 把「拒 QUIC」「UDP 兜底 REJECT」做成默认：① QUIC 绕过部分规则匹配；② UDP 443 被运营商 QoS 时卡顿/测速异常；③ 节点 UDP 不通时不能偷偷回落直连（IP 不一致 WebRTC 泄露）。 | 轻羽 `Defaults.general.disableUdpPorts` 默认 `"443,80"`，`udpFallbackMode` 存在，但**在 YamlExporter 里只变成注释**（`YamlExporter.kt:404-408`；只有 `disableStun` 真的写成了 `DST-PORT,3478,REJECT`，`YamlExporter.kt:363`）。 | 体验 | 把「禁止 UDP 端口」真正生成规则（`AND,((NETWORK,UDP),(DST-PORT,443)),REJECT` 或 Loon 的 `PROTOCOL,QUIC,REJECT` 近似）；`udp-fallback-mode=REJECT` 对应 mihomo 做不到全局，但可以给每个 UDP 节点标 `udp: false` 并在界面上提示「节点不支持 UDP，QUIC/语音会回落」；加一个默认开启的一键开关「拦截 QUIC（让浏览器回落 TCP）」。 |
| R-27 | sing-box #4526（open，订阅自动更新失败后无退避紧密重试）<https://github.com/SagerNet/sing-box/issues/4526>、FlClash #2314（批量测速并发把 IPC 队列打爆，误报大量 Timeout）<https://github.com/concord-net/FlClash/issues/2314> | 无退避重试会烧流量/电量；批量测速并发过高 + 异常吞掉 → 全屏「Timeout」误导。 | 轻羽的订阅更新是串行、无自动重试 ✓；但 `testAllLatency` **只并发 4、按批串行**（`QingyuViewModel.kt:1178-1192`），失败一律 `ms=0` → 界面显示「拦截」（见 §3 C-1）。 | 体验 | 批量测速改「固定并发 8 的工作池 + 全局限时 + 可取消」，失败写入独立错误码（见 C-1）；订阅自动更新（如果以后加）必须指数退避。 |
| R-28 | mihomo #1932（open，不可达 DNS 缩短超时）<https://github.com/MetaCubeX/mihomo/issues/1932>、v2rayNG #2044（远程 DNS 用 1.1.1.1，境内被墙 → 全部 `TLS handshake timeout`）<https://github.com/2dust/v2rayNG/issues/2044> | 境外 DoH 在境内不可达时，DNS 会等很久才失败，表现为「所有网站转圈」。 | 轻羽默认 `dohServer` 含 `https://cloudflare-dns.com/dns-query`、`doqServer` 是 `quic://dns.adguard-dns.com:853`、`doh3Server` 是 `h3://dns.google/dns-query`（`Models.kt:367-372`），全部加进 `nameserver` 且没有 `default-nameserver`/`fallback-filter`——**国内直连时这几个境外 DoH 会拖慢每一次解析**。 | 严重 | `nameserver` 默认只放国内可达（`https://doh.pub/dns-query`、`https://dns.alidns.com/dns-query`、`223.5.5.5`）；境外 DoH 放 `fallback` + `fallback-filter: {geoip: true, geoip-code: CN}`；`default-nameserver` 用纯 IP（`223.5.5.5`、`119.29.29.29`）。 |

### 2.5 DNS / Fake-IP 陷阱（汇总成一份「照抄即可」的配方）

**轻羽内置配置的当前 DNS 输出（`YamlExporter.kt:210-251`）：**

```yaml
dns:
  enable: true
  enhanced-mode: fake-ip
  ipv6: false
  nameserver:
    - 223.5.5.5
    - 119.29.29.29
    - https://dns.alidns.com/dns-query
    - https://cloudflare-dns.com/dns-query
    - quic://dns.adguard-dns.com:853
    - h3://dns.google/dns-query
  nameserver-policy:
    "openai.com": https://cloudflare-dns.com/dns-query
  fake-ip-filter:
    - "*.apple.com"
    - "*.icloud.com"
# 加密 DNS 失败回落普通 DNS：否   ← 只是注释
```

**缺的东西（每一条都对应一个真实 Issue）：**

| 缺什么 | 真实后果（Issue） | 修复后应长这样 |
| --- | --- | --- |
| `default-nameserver`（只能纯 IP） | DoH 服务器域名要递归解析 → 启动/解析慢、失败（mihomo #1932、#1572） | `default-nameserver: [223.5.5.5, 119.29.29.29]` |
| `proxy-server-nameserver` | 节点服务器域名走 `nameserver` → 与 2.1 R-12 的泄露同源；节点域名解析失败 = 全断（v2rayNG #4672） | `proxy-server-nameserver: [https://doh.pub/dns-query, 223.5.5.5]` |
| `fallback` + `fallback-filter` | 境外域名被污染成 Facebook IPv6（轻羽自己的 `RelayDns` 注释就写了电信这个坑）；`fallback` 开关是死的（`YamlExporter.kt:250`） | `fallback: [https://dns.google/dns-query, https://cloudflare-dns.com/dns-query]`；`fallback-filter: {geoip: true, geoip-code: CN, ipcidr: [240.0.0.0/4]}` |
| `fake-ip-filter` 基本为空 | captive portal 打不开、NTP 错时、STUN/WebRTC 泄露、`.local`/`.lan` 投屏/打印/路由器管理失效、VoWiFi 不通（box #142、#136；§2.7 的投屏） | 见 R-13 的默认清单（并且 `*.apple.com` 不匹配 apex `apple.com`，要写 `+.apple.com`） |
| `dns.listen` | TPROXY/REDIRECT 模式（0.4.0）需要把 53 端口转给 mihomo 的 DNS 监听（R1 §7.4 也提了） | `listen: 127.0.0.1:1053`（仅 0.4.0 的 TPROXY/REDIRECT 用） |
| `respect-rules` | 直接打开时**必须**有 `proxy-server-nameserver`，否则 DNS 走代理→代理要先解析节点域名→死循环（mihomo 文档原话「强烈不建议和 prefer-h3 一起使用」） | 保持 `false`；需要时再开 |
| `strict-route` | Android 上 `dns-hijack` 生效前提（mihomo TUN 文档） | Root tun 加 `strict-route: true`（可做成高级开关） |

**另外两条 Fake-IP 专项：**

- **「私人 DNS」(DoT) 会绕过 dns-hijack**（mihomo #63 / TUN 文档原文：「在 Android 如开启私人dns则无法自动劫持 dns 请求」）→ 诊断里读 `Settings.Global["private_dns_mode"]`，非 `off` 时给黄色提示。
- **Fake-IP 缓存跨 Wi-Fi 切换**：mihomo `profile.store-fake-ip: true` 会持久化 fake-ip 映射（mihomo 默认 config.yaml 里 `store-fake-ip: true`），轻羽没写 `profile:` 段；换网/重启后旧 fake-ip → 旧域名映射可能指向不再可用的解析。建议**不**写 `store-fake-ip`（或只在 `profile` 段明确关闭），并确认切网后 `DELETE /connections`（R-24）。

### 2.6 Root / Magisk / KernelSU / APatch 真实故障

| # | 来源 | 现象与根因 | 对轻羽的落点 | 严重度 | 修法 |
| --- | --- | --- | --- | --- | --- |
| R-29 | box_for_magisk #3（小米 10 MIUI 14 / Android 13 安装 v0.4 后无限进 Recovery；关模块才恢复）<https://github.com/taamarin/box_for_magisk/issues/3> | 开机脚本把系统搞砖。 | 轻羽不写 `post-fs-data.sh`（只有 `service.d` 一个脚本）✓，砖机风险低；但 0.4.0 若做 CA 挂载必须放 `post-fs-data.sh`（R1 §6.2.C.4），那里最危险。 | 严重（未来） | 遵守 KernelSU 模块规范：`post-fs-data.sh` 里绝不阻塞 >10 s、不 `setprop`（用 `resetprop -n`）、任何失败立即 `exit 0`；提供 `uninstall.sh`；`action.sh` 一键「停用隧道/清规则」。 |
| R-30 | box_for_magisk #206（ColorOS 16 非 TUN 模式 Google Play/Google 应用不走代理，只有 TUN 正常）<https://github.com/taamarin/box_for_magisk/issues/206>、#184（OneUI 7 谷歌账户无法联网，sing-box/mihomo 都复现）<https://github.com/taamarin/box_for_magisk/issues/184>、#121（双开应用不生效黑白名单）<https://github.com/taamarin/box_for_magisk/issues/121> | 新系统对非 TUN 的 iptables 透明代理有额外限制；**工作资料/双开（多用户 uid 10xxxx）**不在 `packages.xml` 主用户解析里。 | 轻羽 Root 模式走 TUN（绕开 #206 的坑）✓；但 TUN 的 `exclude-package` 在双开/工作资料里也可能漏（mihomo 支持 `include-android-user`）。 | 体验 | 分应用代理（R1 P1-2）解析 `packages.xml` 时要覆盖 `user*100000+appid`；TUN 模式下提供 `include-android-user: [0, 999]`（999 = 工作资料）。 |
| R-31 | box_for_magisk #63（魅族 20 Pro，mihomo TUN 启动报 `build android rules: read packages list: invalid interned reference`，且**整机断网**）<https://github.com/taamarin/box_for_magisk/issues/63> | 内核读 `packages.xml` 失败 → TUN 建不起来但规则已生效 → 黑洞。 | 轻羽 Root TUN 也开了 `exclude-package`（`MihomoEngine.kt:643-644`）→ mihomo 会去读 `packages.xml`；读失败时内核直接启动失败。轻羽的 `waitUntilReady` 会超时失败——**但那时 `auto-route` 和路由可能已写了一半**（mihomo 会回滚，但仍需实测）。 | 体验 | 在真机上做一次「故障注入」自测：临时改名 `packages.xml` 看轻羽是否能 100% 恢复直连（失败后 3 s 内无黑洞）；`collectFailureDetail` 已能把 mihomo 日志尾部回显 ✓。 |
| R-32 | mihomo #1572（首次下载 GeoIP/GeoSite 报错、内核无法启动）<https://github.com/MetaCubeX/mihomo/issues/1572>、#836（同 R1 已引） | jsDelivr 在国内不稳，首次启动要下 geo 文件 → 失败即启动失败。 | 轻羽没内置 geo 文件也没 `geo-auto-update`（同 R1 §8#14），**首次连接 + 规则里含 `GEOIP,CN` 就会在国内网络下卡在下载 geo**。 | 严重 | 把 `geoip.metadb` + `geosite.dat`（或只打包 `lite` 版）放进 assets，启动时复制到工作目录；`geox-url` 默认填国内可用镜像；`geo-auto-update: false` 先不自动更新（避免后台流量）。 |
| R-33 | KernelSU 官方模块指南 <https://kernelsu.org/guide/module.html>（同 R1 §6.2.B） | `service.d` 通用脚本不是正式模块；开机 `service.sh` 等 `sys.boot_completed`。 | 轻羽守护脚本已经等 `sys.boot_completed=1` ✓（`qingyu_remote_daemon.sh` main_loop 开头），日志自带 64 KB 轮转 ✓，`remote.env` 600 ✓。 | 保持 | 0.4.0 按 R1 P1-5 升级成标准模块（`module.prop` + `service.sh` + `action.sh` + `uninstall.sh`）。 |

### 2.7 UX & 微小细节（用户真的在喊的那些）

| # | 来源 | 用户要什么 | 轻羽现状 | 严重度 | 修法 |
| --- | --- | --- | --- | --- | --- |
| R-34 | FlClash #1269、#3180、#2812 等大量「一直连接中 / 全部超时」帖 | **区分「超时」和「真的错」**：DNS 失败 / TLS 握手失败 / 拒绝连接 / 被墙 | 轻羽 `testDelay` 只把 mihomo 返回的原始英文 `message` 透传（`MihomoApiClient.kt:318-322`、`QingyuViewModel.kt:1120`）；批量测速把所有失败压成 `ms = 0` → 界面显示「拦截」 | 严重 | 见 §3 C-1 的错误码表：`Timeout/context deadline exceeded` →「超时」；`no such host|lookup|NXDOMAIN` →「DNS 解析失败」；`tls:|certificate|x509` →「TLS 握手失败」；`reserved|refused` →「连接被拒绝」；`EOF|reset` →「连接被重置」；其它保留原文。 |
| R-35 | v2rayNG #1242（切换节点旧连接不断开）、Loon 的「策略切换时断开旧连接」选项 | 切成新节点后旧长连接还挂在老节点上 | 轻羽 `selectProxy` 只 `PUT /proxies/{group}`，没有可选的「切换后关闭旧连接」（`MihomoApiClient.kt:277-300`） | 体验 | 切换策略组后可选调用 `DELETE /connections`（mihomo 自带 `PUT /proxies/{name}` 不关旧连接），加一个「切换节点时断开旧连接」开关（R1 §0.2.3 的 Loon 漏项之一）。 |
| R-36 | FlClash #2160（附加规则只能设一条）、#2251（附加规则应优先于内置规则） | 规则顺序可见可控 | 轻羽规则页有排序（`moveRule` 等），但 `prependRules` 会把两条 relay DIRECT 规则**强制插到最顶上**，用户看不到也删不掉（`RuntimeGuardrails.kt:165-215`） | 细节 | 规则页顶部显示一个只读分组「轻羽防自断联（内置，不可删）」，让用户知道有这两条。 |
| R-37 | box_for_magisk #136（小米天气 FakeIP 导致不随定位更新）、#145（fake-ip 不生效） | 个别系统 App 需要真实 IP | 同 R-13 | 体验 | 加 `weatherapi.market.xiaomi.com` 等常见国产系统域名到默认 `fake-ip-filter`。 |
| R-38 | sing-box #475（FakeIP 启用后 dig 没结果）、mihomo #461（redir-host 下 YouTube 图裂） | 用户用 `dig` 自测会以为坏了 | 轻羽 DNS 页若提供「DNS 测试」要说明 fake-ip 下 `dig` 只返回 `198.18.x.x` 属正常 | 细节 | 文案提示。 |
| R-39 | FlClash #1407（**下载内容时设备重启**）<https://github.com/concord-net/FlClash/issues/1407> | 下载/大流量时整机重启（多数是 OEM 内存/热保护或内核 panic） | 轻羽下载只有 APK/内核（小），但有 `mihomo.log` **无限增长**（见 C-10） | 细节 | 日志轮转（C-10）；下载前检查剩余空间（C-11）。 |

---

## 3. 源码显微镜（`projects/qingyu/android/app/src/main/java/cc/tanin/qingyu/`）

### 3.1 致命 / 严重

#### C-1 测速失败的节点显示成「拦截」——`ms == 0` 三义
- 证据：`core/model/Models.kt:85` `NodeItem.ms: Int = 0`（新建节点默认 0）；`ui/components/Glass.kt:382-402` `LatencyBadge(ms)`：`ms == 0 -> 灰；text = if (ms == 0) "拦截" else "$ms ms"`；`ui/QingyuViewModel.kt:1118` 单节点测速失败 `it.copy(ms = 0)`；`:1198` 批量测速里「不在内核中」也 `ms = 0`；`UriParser` 未测速的本地添加节点默认 0。
- 后果：超时 / DNS 失败 / TLS 失败 / 新建未测 / 请求被 REJECT，**全显示成同一个「拦截」**。这是用户最容易误判的状态。
- 修法：`NodeItem` 加 `delayError: String = ""`（或 `ms = -1` 表示未测、`-2` 表示超时…）；`LatencyBadge(ms, error, policy)` 分 5 种文案：「未测 / 超时 / DNS 失败 / TLS 失败 / 拒绝连接 / 拦截（策略 REJECT）」；颜色区分（拦截 = 灰，失败 = 红）。

#### C-2 `qingyu://` 深链无确认、无来源校验，且 MainActivity `exported=true`
- 证据：`AndroidManifest.xml:48-77`（`exported="true"` + `qingyu://` scheme + `content://`/`file://` 的 `.yaml/.yml/.conf` 过滤器）；`MainActivity.kt:111-155`：`off` → `setConnected(false); QingyuVpnService.stop(this)`；`mode` → `setMode(v)`；`on` → `toggleConnect()`；`import` → 直接 `importConfigFromUrl(url,name)`；`node` → `selectNode(id)`。全部**无任何确认或 toast 以外提示**。
- 后果：任何 App 或网页链接（含二维码、聊天里点开）都能：静默断开代理（`qingyu://off`）、把模式切 `direct`、或用攻击者 URL 自动下载导入配置。
- 修法：① `on/off/mode/import/node` 一律弹确认对话框并显示目标（URL 用 `RemoteSanitizer.redactText`）；② 更严：只允许系统/SMS/浏览器来源或在设置里「允许深链控制」默认关；③ `content://` 导入同样要确认来源与应用名；④ 自动化场景（快捷指令）给「静默深链」一个显式设置开关。

#### C-3 冷启动深链与 DataStore 加载竞态
- 证据：`MainActivity.kt:70-75` `setContent {}` 后**同步**调 `handleDeepLink(intent)`；`ui/QingyuViewModel.kt:296-303` 在 `init { viewModelScope.launch(Dispatchers.IO) { store.state.first() } }` 里才加载；加载前 `_state.value` 是默认 `AppState()`（示例节点/示例策略组/默认 runMode=VPN）；`:421-433` `mutate` 立刻把新状态 `saveRequests.trySend(next)`，`:379-385` 落盘循环 `store.save(snapshot)`；`save` 会覆盖整个 `app_state_v1`。
- 后果：冷启动走深链时（如桌面快捷方式 `qingyu://on`）① `toggleConnect()` 读的是默认示例配置 → 预检、runMode 都可能错；② `setMode/setConnected` 的 `mutate` 基于默认状态 → 落盘可能**把整份用户配置覆盖成默认示例 + 一个改动**。
- 修法：ViewModel 提供 `val stateReady: StateFlow<Boolean>`（`first()` 成功后置 true）；MainActivity 把深链存成 `pendingDeepLink`，`LaunchedEffect(stateReady)` 为 true 时再执行；或 `handleDeepLink` 放到 `lifecycleScope.launch { viewModel.awaitReady() … }`。在 init 未完成前，`mutate` 拒绝写盘。

#### C-4 后台耗电：watch 线程 2 s 轮询不感知息屏；Root 守护每 10 s 跑 `dumpsys`
- 证据：`core/engine/MihomoEngine.kt:400-425` 线程循环 `Thread.sleep(2000)` → `api.fetchConnections()` + 必要时 `fetchTrafficOnce()`（阻塞最多 8 s）；`res/raw/qingyu_remote_daemon.sh` `main_loop`：每轮 `if app_service_alive; then _sa="true"`，且每 3 轮 `if ! app_service_alive` 再查一次；`app_service_alive()` 是 `run_with_timeout 8 dumpsys activity services "$PKG" | grep -q QingyuRemoteService`。`ui/screens/RemoteControlScreen.kt:88-93` `while (true) { batteryIgnored = isIgnoringBattery(context); delay(2000) }`。
- 后果：与 FlClash #3174 同类；息屏挂机一晚上 cpu 唤醒次数很高；Root 守护在 Android 上 `dumpsys` 每次几十到几百 ms，持续 CPU。
- 修法：见 §2.1 R-1；守护里 `app_service_alive` 改为读缓存/降频（每 60 s 查一次，其余用 `pidof`/`/proc` 或 `cmd activity` 轻量检查，或心跳里只报上一次结果）；远程页去掉 `while(true)`，改为 `DisposableEffect(ON_RESUME/ON_PAUSE)` 或在点击「忽略电池优化」返回时刷新一次。

#### C-5 `START_STICKY` 重启后运行模式丢失（Root → 误变免 Root）
- 证据：`core/vpn/QingyuVpnService.kt:131-143` `onStartCommand` 的 `else` 分支（含 `intent == null`）→ `RunMode.fromKey(intent?.getStringExtra(EXTRA_RUN_MODE))`；`core/model/Models.kt:27` `fromKey(key: String?) = if (key == "root") ROOT else VPN`。
- 后果：Root 模式连接中，进程被系统杀掉后 `START_STICKY` 用 null intent 重启服务 → 以 **VPN（占位 TUN）模式** 重启内核；隧道悄悄从「全机 Root TUN」降级成「只开 7890 端口」，用户以为还在用代理。
- 修法：`intent == null` 时从 `QingyuApp.latestState.runMode`（或 DataStore `first()`）恢复模式；拿不到就不自动连，直接 `stopSelf()` 写日志「服务被系统回收，未自动重连」。

#### C-6 Root 模式连接也弹系统 VPN 授权
- 证据：`MainActivity.kt:92-99` `proceedVpnConnect()` 无条件 `VpnService.prepare(this)` → 非空就 `vpnConsentLauncher.launch(prepare)`；而 Root 模式 `startInternal` 不调 `establishPlaceholderTun()`（`QingyuVpnService.kt:224` 只有 `RunMode.VPN` 才建）。
- 后果：Root 用户每次重装/清数据后首次连接都被要求「连接请求：轻羽想建立 VPN 连接」，明明不用它；也容易让用户误以为 Root 模式也走系统 VPN。
- 修法：`if (runMode == RunMode.VPN && VpnService.prepare(this) != null) launch else connectNow()`。

#### C-7 启动失败后前台服务不退出
- 证据：`core/vpn/QingyuVpnService.kt:236-247`（`!ok` 时 `broadcastStatus` + `updateNotification` 然后 `return`）；`:161-175`（异常路径同样只广播）；没有 `stopForeground/stopSelf`，`onStartCommand` 返回 `START_STICKY`。
- 后果：失败后通知栏常驻一条「免 Root 模式 · 未连接」的前台服务通知；系统会继续保活/重启该服务；用户点通知里的「断开」才能消掉；也浪费一份前台服务配额。
- 修法：失败分支在主线程 `stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()`（保留日志与 toast）；成功后 `onUnexpectedExit` 也考虑降级为普通通知或 `stopSelf`。

#### C-8 内置配置 DNS 块缺失 / `fallback` 是死开关
- 见 §2.5 表格。证据：`core/loon/YamlExporter.kt:210-251`；`core/model/Models.kt:365-376`。**致命（隐私：DNS 泄露）**。

#### C-9 Root TUN 注入缺关键项：`strict-route` / `disable-icmp-forwarding` / `stack` / `inet6-address` / `mtu`
- 证据：`core/engine/MihomoEngine.kt:629-646` 只写 `enable/stack: mixed/auto-route/auto-detect-interface/dns-hijack/route-exclude-address/exclude-package`。
- 后果：见 §2.4 R-23（`mixed` 栈在 Android 15 的 IPv6 问题、Android 13 首包丢失）、R-14（没有 `strict-route` → Android DNS 劫持不稳定）、R-3（ICMP 回环）、`mtu` 默认 9000 但显式写更稳。
- 修法：写全：`stack: mips`（默认，可切 gvisor/mixed/system）、`strict-route: true`（可关）、`disable-icmp-forwarding: true`、`mtu: 9000`（高级可改 1400–1500）、`inet6-address: [fdfe:dcba:9876::1/126]`（ipv6 开时）、`route-address` 四段（`0.0.0.0/1,128.0.0.0/1` + v6 两段）。

#### C-10 `mihomo.log` 无限增长，没有轮转
- 证据：`core/engine/MihomoEngine.kt:251`（每次启动 `writeText("")` 清空一次），`:295-297` `redirectOutput(ProcessBuilder.Redirect.appendTo(log))`；之后整个运行期只追加、无大小上限；守护脚本只 trim 自己的 `remote-daemon.log`（64 KB），**不 trim App 目录里的 `mihomo.log` / `su.log`**。
- 后果：mihomo `log-level` 默认 info，活跃连接多时一天几十 MB 写进 `filesDir`；长期挂机占存储、IO 发热。
- 修法：YAML 注入 `log-level: warning`（或 `silent`），并提供「详细日志」开关；启动时若 `mihomo.log > 2 MB` 轮转成 `.1`；守护心跳里顺带检查大小并截断。

#### C-11 `CoreUpdater` 下载内核不走 SafeDns / 本机代理
- 证据：`core/engine/CoreUpdater.kt:94-102` 的 `client` 是裸 OkHttp（无 `.proxy(NO_PROXY)`、无 `RelayDns.SafeDns`）、`noRedirectClient = client.newBuilder()`；而 0.3.5 起心跳和 APK 更新都专门治了「电信 IPv6 DNS 污染」。
- 后果：`github.com` / `objects.githubusercontent.com` 被污染时，**内核热更 100% 失败**（APK 更新有 5 大镜像，内核更新没有）。
- 修法：复用 `SmartHttp` + `RelayDns.SafeDns`（直连优先 → 本机代理 7890 兜底），并在下载前先 `mihomo -t` 校验新内核（R1 §10）；`installGzStream` 前检查 `dir.usableSpace > 128 MB`，不够给“存储空间不足（剩余 xx MB，需要约 96 MB）”这种能看懂的话。

#### C-12 订阅拉取不过 SafeDns / 本机代理；HTTP 403 不换 UA 重试
- 证据：`core/net/SubscriptionFetcher.kt:51-57` 的 `client` 同样裸 OkHttp；`:88-105` 的 UA 重试只在「第一份响应 2xx 但内容 UNKNOWN」时触发——`requestOnce` 遇 403/404/5xx 直接 `error("HTTP $code")` 抛出，`runCatching` 到外层就失败，**不会**用 `Loon/3.5.5` UA 再试。
- 后果：① 电信污染环境下订阅域名解析到黑洞 → 拉取失败；② 有的机场对 `clash-verge` UA 返回 403，对 `Loon` 才给内容 → 用户永远失败。
- 修法：`requestOnce` 返回 `(code, body)` 或抛带 code 的异常，`fetch` 里对 4xx/5xx 也走 UA 重试；客户端换 `SmartHttp`/`RelayDns.SafeDns`（直连优先，mihomo 在跑时失败切本机代理）。

### 3.2 体验

#### C-13 `ConfigStore.normalize()` 抹掉配置档案同步来的策略组成员
- 证据：`core/data/ConfigStore.kt:100-105`：`cleaned = g.items.filter { it in allIds || s.groups.any { other -> other.id == it } }`，`allIds` 是 `NodeItem.id`（订阅节点是 `uid("sub")` 生成的 `sub_xxxxxx`，`QingyuViewModel.kt:1419`）；而 `ProfileUiSync.buildGroup`（`core/engine/ProfileUiSync.kt:303-321`）的 `items = proxies + use` 是**节点显示名 / 代理源名**，`id = name`（策略组名）。保存时 `save()` 也先 `normalize(state)`（`ConfigStore.kt:44-48`），所以**每次落盘都被过滤**。
- 后果：DataStore 里的策略组成员变成只剩嵌套组名（若有）或 `["direct"]`；现在被 `init` 的「冷启动 ProfileUiSync 重新同步」掩盖（`QingyuViewModel.kt:325-340`），但以下场景会露馅：读不到 YAML、`useCustomYaml=true` 但 `customYamlProfileId` 空、远程指令/守护先起服务后 UI 未打开时读到的 `latestState` 里组是残的。
- 修法：`normalize` 允许 `it in allIds || it in nodeNames || it in groupIds || it in providerNames`；或者对 `useCustomYaml` 时的 groups 直接跳过成员清理。

#### C-14 批量测速 `chunked(4)` 串行等最慢 + 无取消
- 证据：`ui/QingyuViewModel.kt:1178-1192`：`for (chunk in matched.chunked(4)) { chunk.map { async { api.testDelay(...) } }.awaitAll() }`；`testTimeout` 默认 5 s（`Models.kt:386`，最大 15）；无 `Job` 可取消，`_testingAll` 只防重入。
- 后果：30 个死节点 = 8 批 × 5 s = 40 s；100 个 = 2 分 5 秒（超时设 15 s 则 6 分钟）；期间界面只有「正在测速」，没有进度、不能停。
- 修法：用 `Semaphore(8)` 的并发池（`coroutineScope { matched.map { async { sem.withPermit { … } } }.awaitAll() }`）+ 存 `testJob` 支持「取消测速」+ 进度 `(done/total)` + 单 node 完成即 `mutate`（配合 C-15 不重排）。

#### C-15 按延迟排序时，测速过程列表「乱跳」
- 证据：`ui/screens/NodesScreen.kt:113-121` `remember(localAll, q, sortByLatency) { … list.sortedBy { it.ms } }`，`sortedBy` 没有稳定次键；批量测速每次 `mutate` 都改 `state.nodes` → 整表按新 `ms` 重排；如果 `testAllLatency` 改成逐个更新（C-14）会更严重。
- 修法：① 测速期间冻结顺序（`remember(testingAll) { snapshotOrder }`），完成后统一重排；② 排序用 `compareBy({ it.ms }, { it.name })` 稳定；③ 加 `animateItem` 让换位平滑（Compose 1.7 的 `Modifier.animateItem()`）。

#### C-16 远程页 2 秒轮询电池优化状态（见 C-4 第三段）；零加载态
- 证据：全项目 screens 里 `CircularProgressIndicator` 出现 **0 次**（grep 结果）。订阅刷新（`_subsRefreshing`）、测速（`_testingAll`）、内核更新（`CoreUiState.Checking/Downloading`）、镜像测速（`MirrorProbeState`）、YAML 导入（`_yamlImporting`）都有状态位，但界面用的是文案/按钮禁用而不是进度。`RemoteControlScreen` 2 s 轮询如上。
- 修法：统一一个 `QyInlineProgress(label)`（小号 LinearProgress + 文案 + 可选「取消」）；订阅刷新显示「2/5：Kitty…」。

#### C-17 `testLatency` 在未连接时用「假估算」覆盖真实延迟并写回 `ms`
- 证据：`ui/QingyuViewModel.kt:1078-1089`：`api == null` → `ms = UriParser.estimateLatency(code, name + currentTimeMillis())` → `mutate { nodes.map { copy(ms = ms) } }` → toast「本地估算，连接后才是真实延迟」。
- 后果：估算值持久化进 DataStore，下次打开 App 看到的延迟数字是编的（无任何标记）；而 C-1 的 badge 又会把它当真实延迟染色（绿/黄/红）。这跟产品自己强调的「诚实测速」矛盾（0.3.2 起就在做诚实测速）。
- 修法：估算结果不要写进 `ms`（放 `estimatedMs` 或只在内存显示前缀「≈」并灰显）；或只在未连接时禁用真实测速按钮并提示「连接后才能测真实延迟」。

#### C-18 免 Root 模式 YAML 里凭空多出一个 `tun:` 段
- 证据：`MihomoEngine.buildRuntimeYaml` 免 Root 分支只写了注释（`:647-650`），随后 `applyRuntimeGuardrails → ensureTunExcludePackage` 找不到顶层 `tun:` 就**追加** `tun:\n  exclude-package:\n    - "cc.tanin.qingyu"`（`RuntimeGuardrails.kt:243-255`）。
- 后果：虽然 `tun.enable` 默认 false 无害，但导出的 YAML 里出现一个只有 `exclude-package` 的 `tun:` 段，排障时容易误以为开了 TUN（第一轮也说「免 Root 无 TUN」）；且如果用户后续把 `enable: true` 补上会直接报 `read packages list` 失败。
- 修法：只在 Root 模式或有 `tun.enable: true` 时才做 `ensureTunExcludePackage`。

#### C-19 `allowWifiAccess` 打开后 mixed-port 无认证暴露到局域网
- 证据：`MihomoEngine.kt:614-615`（`allow-lan: true` + `bind-address: "*"`），`:610` `mixed-port: 7890`；`YamlExporter.kt:170` 界面里填的 `wifiHttpPort`（7222）被 `stripManagedTopLevel` 剥掉后**根本没生效**（引擎硬写 7890），`wifiSocks5Port`（7221）也没生成 `socks-port`。
- 后果：① 界面显示「HTTP 7222 / SOCKS5 7221」（`YamlExporter.kt:179`），实际监听的是 7890；② 公共 Wi-Fi 上任何人都能用这个开放代理（R-16）。
- 修法：文案改成「混合端口 7890（HTTP + SOCKS5）」，删掉/隐藏两个无效端口字段；`allow-lan` 打开时加红色提示；可考虑给 mixed-port 设 `authentication`（mihomo `authentication: ["user:pass"]`，支持 mixed-port）。

#### C-20 启动/停止路径的小毛病
- `onDestroy` 在主线程直接 `runCatching { engine.stop() }`（`QingyuVpnService.kt:147`）：Root 模式下 `stopInternal` 里有 `su -c kill`（`runSuQuiet` 最多等 2 s）+ `root.waitFor(1200ms)` + 可能 `waitFor(1000ms)` → 最坏 4+ s 主线程阻塞 → **ANR 风险**。修法：`onDestroy` 只发停止信号，`serviceScope.launch { engine.stop() }`（`serviceScope.cancel()` 之前）。
- `startInternal` 里 `pfd` 是局部变量，`engine.start()` 抛异常时 `startVpn` 的 `onFailure` 不关闭 `pfd`（`QingyuVpnService.kt:232-246, 165-174`）→ fd 泄漏（直到进程退出）。修法：`try/finally` 或用成员 `tunInterface`。
- `stopping` 标志位在 `stopVpnAsync` 的 `finally` 里通过 `mainHandler.post` 复位；若 `ACTION_START` 在 stop 完成前到达，`startVpn` 先 `stopping.set(false)`，stop 的 finally 之后才复位——顺序上不致命但语义混乱；建议 `ACTION_START` 时 `stopping.set(false)` 前先 `lifecycleMutex.withLock` 检查。

### 3.3 细节

| # | 位置 | 问题 | 修法 |
| --- | --- | --- | --- |
| C-21 | `core/engine/MihomoEngine.kt:186` + `core/engine/MihomoApiClient.kt:66-92` | 每次 `start()` 都 `new MihomoApiClient`，一次性建 **4 个 OkHttpClient**（各有自己的 Dispatcher 线程池 + ConnectionPool）；旧的只被 GC，不显式 `connectionPool.evictAll()/dispatcher.executorService.shutdown()` | 把 4 个 client 改成 `companion object` 单例（超时不同但 base 可 `newBuilder()` 共享池），或 `stopInternal` 时关闭 |
| C-22 | `core/remote/QingyuRemoteService.kt:321-330` | `onCapabilitiesChanged` 在 Wi-Fi 信号/速率变化时可能一秒几次触发 → 每次 `wake.trySend` 立刻多发一次心跳 | `onCapabilitiesChanged` 里只在 `NET_CAPABILITY_INTERNET` / 默认网络变化时唤醒（比较 network handle）；加 3 s 最小间隔节流 |
| C-23 | `core/remote/QingyuRemoteService.kt:228-238` | `processedIds` 只存内存，进程重启后中继重投同 id 指令会**重复执行**（如 `restart_core`） | 把最近 50 个已处理 id 落到 DataStore/文件；或按 `cmd.at` 时间戳拒旧 |
| C-24 | `ui/QingyuViewModel.kt:1512`、`ui/QingyuViewModel.kt:1091,1176,2284` | DiagLog 里明文记录订阅 URL（含 token）；DiagLogScreen 有「复制」按钮，一键复制就把 token 发出去；`2268/2284` 记了内核下载 URL（不敏感但冗长） | 日志写入口做 `RemoteSanitizer.redactText`（仅本地展示层脱敏，保留原值用于排错可加「显示原文」开关）；复制按钮默认复制脱敏版 |
| C-25 | `core/loon/RouteTester.kt:34-46,101` | ① IPv6 URL `http://[2408::1]/` 的 host 解析成 `[2408`；② `IP-CIDR6` 用字符串前缀比较（`2408:824::/60` 永远不等）；③ `IP-CIDR` 对纯域名（无 hosts 映射）不匹配，而 mihomo 无 `no-resolve` 时会先解析 | host 用 `java.net.URI` 解析；IPv6 用 `expandIpv6`+位比较；文案注明「本地求值不查公网 DNS，IP 规则对纯域名需先有 Host Map」 |
| C-26 | `core/engine/MihomoEngine.kt:268-273` | 启动前 `File(dir, LOG_NAME).writeText("")` 会**无条件清空**上次日志——`onUnexpectedExit` 后用户去看日志已没了；`collectFailureDetail` 用 `readLines()` 整文件读进内存 | 轮转保留 `.1`；`tailOf` 改成 `RandomAccessFile` 读末尾 4 KB |
| C-27 | `core/remote/RemoteCommandExecutor.kt:261-273` | `start_core` 远程触发 `QingyuVpnService.start` 走 `startForegroundService`：Android 12+ 后台若未获电池优化白名单会抛 `ForegroundServiceStartNotAllowedException`，被 `runCatching` 吞掉，用户只看到 15 s 后「启动失败或超时」 | catch 后给出专门文案「系统限制后台启动前台服务：请先点『忽略电池优化』或在通知栏点一下轻羽」 |
| C-28 | `core/remote/RootDaemonInstaller.kt:95-112` + `ui/QingyuViewModel.kt:350-355` | 每次冷启动（已装守护 + Root 模式）都在后台跑 `su -c`（8 s 超时）探测脚本版本；未授权时会**在启动时弹 Root 授权框**，被拒就每次启动都弹 | 只在 `MainActivity` 前台可见后、或用户进远程页/点按钮时才探测；或把脚本版本写在 `remote.env` 由 App 自己读（`ENV_FILE` 权限 600 但 App 是属主? 实际属主 root；可写到 app filesDir 一份版本号） |
| C-29 | `res/raw/qingyu_remote_daemon.sh`（`start_core` 分支） | `am start-foreground-service …; sleep 4; if mihomo_running`——4 s 不够时（su 授权、冷启动加载 geo）会误报「启动请求已发出，但 4 秒内未见 mihomo 进程」 | 轮询最多 15 s（每 1 s 查 `mihomo_running`） |
| C-30 | `core/loon/YamlExporter.kt:404-408` | `interface-mode`、`domain-reject-mode`、`dns-reject-mode`、`udp-fallback-mode`、`wifiSocks5Port` 等设置**只出现在注释里**；UI 里能改但不影响任何输出 | 要么接上（`udp-fallback-mode` → 对 UDP 节点提示、`disable-udp-ports` → 规则），要么 UI 标灰「仅 Loon 导出备忘」 |
| C-31 | `ui/components/Glass.kt:399` 等 `maxLines = 1` 无 `TextOverflow` 的地方（44 处有 Ellipsis，其余多处 `maxLines=1` 未设） | 字体放大（系统字号 1.3~2.0）时自定义字体 `sp` 固定 + 单行会截断/裁切；无 `imePadding()`（全 ui 目录 grep `imePadding/WindowInsets` 为 0），`ImportYamlScreen`（4 个输入框）、`YamlPreviewScreen` 编辑器在 edge-to-edge（targetSdk 35 强制）下可能被键盘盖住 | 给文本输入页加 `Modifier.imePadding()`；`textField` 加 `KeyboardOptions(imeAction=Done)`；主要 `Text` 加 `overflow = TextOverflow.Ellipsis`；真机 `fontScale=1.5/2.0` 走一遍 |
| C-32 | 全 `ui/`：`collectAsState` 51 处、`collectAsStateWithLifecycle` 0 处；`contentDescription` 仅 9 处 | 后台时 UI 仍收集 StateFlow 重组（`/traffic` 每秒 → 仪表盘重组）；TalkBack 读不出图标按钮 | 引入 `lifecycle-runtime-compose` 改 `collectAsStateWithLifecycle`；图标按钮补 `contentDescription` |
| C-33 | `core/net/RelayDns.kt:54` | `DOH_JSON_ENDPOINTS` 第一个 `https://dns.alidns.com/resolve` 是域名（不是 IP 字面量），而 `dohClient` 用的是系统 DNS → 污染环境下这个兜底本身也可能解不出来（不过 wire 端点都是 IP，先试） | 改成 `https://223.5.5.5/resolve` 或删掉 JSON 兜底只留 wire |
| C-34 | `core/net/SubscriptionFetcher.kt:24` | `UA_QINGYU = "QingYu/0.3.6 (Android)"` 硬编码版本号；`UpdateManager`/`MihomoEngine` 都是 `Defaults.APP_VERSION` | 统一 `Defaults.APP_VERSION` |
| C-35 | `core/net/UpdateManager.kt`（`downloadApk`） | 下载走镜像（gh-proxy 等第三方）后**只有 ELF/大小校验，没有签名/SHA-256 校验**；系统安装器的签名校验能挡住「覆盖安装被篡改的包」，但首次安装（或未来换签名）拦不住恶意镜像 | 用 GitHub Release 的 `assets[].digest`（`sha256:`）或页内链接在安装前 `MessageDigest` 对比；不一致拒绝并提示换通道 |
| C-36 | `core/net/SubscriptionFetcher.kt:142-166` `parseUserinfo` | `total=0`（不限流量）会显示 `0 GB`；`used > total` 时进度条 >100%（看 UI 是否 `coerceIn`）；`expire` 只支持秒级 epoch | 加 `unlimited` 文案；进度 `coerceIn(0f,1f)`；`expire > 1e12` 时按毫秒处理 |
| C-37 | `core/model/Defaults.kt:141` / `ui/screens/RootModeScreen.kt:99-141` | Root 选项 `mitm / sysCa / pinBypass` 都是「能打开保存但不执行」的假开关（TPROXY 已经被诚实护栏拦住了，这三个没有） | 仿照 TPROXY 的做法：打开时 toast「MITM/系统 CA 尚未实现，仅保存偏好」 |
| C-38 | `core/engine/MihomoEngine.kt:690-760` `stripManagedTopLevel` | 顶层键正则 `^([A-Za-z0-9_-]+):` 不匹配带引号的键（`"tun":`）或键名后有空格（`tun :`）；这两种写法会让托管段没被剥掉，与注入的同名键冲突（YAML 后者覆盖前者 or duplicate key 报错） | 正则放宽 `^\s*["']?([A-Za-z0-9_-]+)["']?\s*:`（仅顶格） |
| C-39 | `core/loon/YamlExporter.kt` 内置模板 rules | 导出前 `RuntimeGuardrails.prependRules` 插的 2 条 `DOMAIN,...` 在中继 URL 为空时也会插默认 `qingyu-relay.tanin4527.workers.dev`——这是你的中继域名，**硬编码进了所有用户的规则**（`RuntimeGuardrails.kt:106-108`） | 只在 `remoteEnabled && relayUrl 非空` 时注入；默认域名不该出现在未启用远程的用户配置里（第一轮没点出的隐私小项） |

---

## 4. 前辈避坑史：网络/代理开发者走过的路与跨过的坎

> 这一章不是版本流水账，而是「他们当初为什么那么选、放弃了什么、为什么」——每一条都落到「轻羽该学 / 该避」。

### 4.1 nekohasekai（SagerNet / NekoBox / sing-box）：为什么推倒重来

**走过什么路**
1. **SagerNet 时代** = `v2ray-core`（Android 上跑成独立进程/gomobile 库）+ **tun2socks** 把 TUN 流量转成 SOCKS。问题是：v2ray-core 是 protobuf-first 的配置、全局注册表、历史包袱重，且 **「核心只管命令行、UI 交给第三方」** 导致 Android 上 TUN/VPN、分应用、DNS 全得客户端自己再接一遍（来源：<https://sekai.icu/posts/a-year-of-sing-box/>，作者本人回顾）。
2. **2022 年 sing-box 从零写起**，配套自研 `sagernet/sing` 基础库、`sing-tun` 透明代理库、`sing-box-for-android` 官方客户端。作者 1 周年回顾里列的三个关键词：① **DNS 全 transport + fake-ip（含 IPv6、`store_fakeip` 0 延迟）+ reverse_mapping**；② **`sing-tun` 是当时唯一开源的「带自动路由 + system stack」的 L3 透明代理库**；③ 官方客户端「**在 Apple 与 Android 提供休眠支持：设备闲置时暂停 URLTest 与 WireGuard 定时器**」+ Android「首创分应用代理与中国应用检测」。
3. **`sing-tun` 的 stack 设计**（<https://myleshorton.github.io/sing-tun-docs/>、<https://github.com/SagerNet/sing-tun>）：`system` = 把包 NAT 回 TUN 让**内核**终结 TCP（BBR/CUBIC、零用户态缓冲，但每连接多一个 socket，且 iOS `includeAllNetworks` 下不可用）；`gvisor` = 用户态完整栈（最可移植、可控，但缓冲在进程内、内存高）；`mixed` = TCP 走 gVisor / UDP 走 system；**`stack` 选项在 1.15 已弃用**——sing-tun 换成自研 TCP/IP 栈，「峰值性能、能效、内存占用都显著改进」（<https://sing-box.sagernet.org/en/docs/migration/>）。
4. **Android 上 `libbox` 用 gomobile 编成 `.aar`**，TUN fd 由 `VpnService.Builder.establish()` 拿 `detachFd()` 经 JNI 交给内核，内核通过 `autoDetectInterfaceControl(fd)` 回调 `protect(fd)`（R1 已写）。

**轻羽该学**
- **「内核 + 透明代理层 + 平台客户端」三层同源**：Android 侧最终要走到「进程内库 + fd 传入」（R1 的 B 路线），现在「exec 官方二进制」只是权宜。
- **休眠感知**：sing-box 官方客户端明确做了「设备闲置暂停 URLTest/WireGuard 定时器」——轻羽的 `/connections` 2 s 轮询正是该暂停的对象（C-4）。
- **栈不是信仰，是可换的**：sing-tun 都从 system/gvisor/mixed 走到自研栈；轻羽别在配置里写死 `stack: mixed`（C-9）。

**轻羽该避**
- 不要自己重写「第二个 tun2socks」（v2rayNG 的 hev 是 C + lwIP，维护成本高；sing-box 的答案是内核自带 TUN）。

### 4.2 MetaCubeX（mihomo / CMFA）：Android TUN 的四个栈与 DNS 演进

**走过什么路**
1. **CMFA 走 `android-real` 分支把 mihomo 编译成 `libclash.so`（c-shared）+ JNI**，`TunService` 把 `establish().detachFd()` 交给内核，栈可选 `system/gvisor/mixed/mips`（R1 §2）。**CMFA 仓库关闭了 Issues**（本次实测 `has_issues=false`，只能看 commit/release）。
2. **TUN 协议栈的官方口径**（<https://wiki.metacubex.one/config/inbound/tun/>）：2026 年文档默认推荐 **`mips`（mihomo 自研 IP 栈）**；`system`「更稳定/全面且占用低」；`gvisor`「用户态、隔离好」；`mixed`「TCP system + UDP gvisor」。但 **Android 真机反馈很分裂**：mihomo #1903（Android 15 + 4.19 内核，`system/mixed` IPv6 不通、`gvisor` 正常）、#2069（Android 13，`system/mixed` 首次请求丢包；评论「安卓跑 mihomo 的基本都配 gvisor；gvisor 内存比 system/mixed 高 50%+；gvisor 热点转发单线程跑不满 5 MB/s」）。**结论：没有「最好」的栈，只有可切换 + 自动回退。**
3. **fake-ip 取代 redir-host 成为 TUN 首选**：mihomo 文档 `enhanced-mode` 默认值仍是 `redir-host`，但 Clash 官方文档与 mihomo 实践都转为「**TUN 优先 fake-ip**」（<https://wiki.metacubex.one/config/dns/>、<https://clashofficial.org/zh-CN/clash-blog/clash-tun-vs-system-proxy-dns-fake-ip.html>）：fake-ip 把「域名→虚拟 IP」映射握在手里，**TUN/透明代理里即使 App 只连 IP 也知道域名**，防污染；redir-host 返回真实 IP，域名信息丢失只能靠 `sniffer`（HTTP Host / TLS SNI / QUIC）补，ECH/无 SNI/非标协议就补不回来。代价是「个别 App 不认 fake-ip」（游戏、投屏、IoT、NTP、局域网发现、银行）→ 用 `fake-ip-filter` 逐个放行，而不是整份配置退回 redir-host。新玩法是 `fake-ip-filter-mode: rule`，像规则一样逐行决定 `fake-ip` / `real-ip`（还能直接引用 `GEOSITE`/`RULE-SET`）。
4. **规则数据的三代演化**：`geoip.dat`/`geosite.dat`（v2fly/Loyalsoldier 的 dat，按需加载 geosite 分类）→ `country.mmdb`/`geoip.metadb`（MaxMind 风格，IP 查询快；`geodata-mode: false` 用 mmdb）→ **`.mrs`**（mihomo 自研的 Zstd 压缩二进制规则集，`format: mrs` 只支持 `behavior: domain/ipcidr`，体积小、加载毫秒级）。配套 `geodata-loader: memconservative`（低内存）、`geo-auto-update`、`geox-url`（默认 jsDelivr，国内常被墙 → mihomo #836/#1572 首次下载失败）。`meta-rules-dat`（<https://github.com/MetaCubeX/meta-rules-dat>）现在同时发 `dat / db / mmdb / metadb / mrs / srs`，每日 06:30 构建，**每个文件带 `.sha256sum`**。
5. **`iptables:` 顶层块只在 `GOOS==linux` 生效**（mihomo `hub/executor/executor.go`），Android 是 `GOOS==android` → Root 的 TPROXY/REDIRECT 规则必须客户端自己写（R1 §6.1 已核实）。

**轻羽该学**
- fake-ip + 大而全的 `fake-ip-filter`（官方 TUN 配置示例也把 `com.android.captiveportallogin` 放 `exclude-package`，mihomo 文档）。
- `geodata-loader: memconservative` + 内置/离线 geo 文件 + 带 `.sha256sum` 的镜像下载校验（R-32）。
- 规则集导出要支持 `behavior: domain/ipcidr` + `format: mrs`，别再只会 `classical/yaml`（R1 §5.3 已列 P1）。
- TUN 的 `dns-hijack` 默认要写 `any:53` + `tcp://any:53`，并知道 **Android 私人 DNS 会绕过它**、**`strict-route` 是 Android DNS 劫持生效前提**（mihomo TUN 文档原文）。

**轻羽该避**
- 别把 `stack: mixed` 写死（C-9）；别在没 `default-nameserver` 的情况下列一堆 DoH 域名当 `nameserver`（C-8/§2.5）。

### 4.3 chen08209（FlClash）：Flutter + Go 的甜与苦

**走过什么路**
1. **Android：Go 内核编成 `libclash.so`（`-buildmode=c-shared`）跑在 App 进程里，Flutter 经 MethodChannel → `service` 模块 → JNI**；桌面：Go 内核跑成**独立进程**，Dart 与内核走 Unix Socket / Named Pipe（4 字节小端长度前缀 + JSON 帧，最大帧 64 MiB），并且**大 payload 走「spill file」落盘，只传路径**，避免 IPC 限额与内存压力（<https://deepwiki.com/chen08209/FlClash/3.4-flutter-go-communication>）。**这就是「单进程内嵌 vs 跨进程 IPC」两条路都走过的证据。**
2. **内存**：`core/hub.go` 的 `initMemoryLimit()` 给 Go 堆设软上限 = **设备内存的 1/8**，并注明「必须早于任何真实负载，越早设越能压住首次峰值」；`handleForceGc()`（两次 STW GC + `madvise`/`FreeOSMemory`）只在「切换配置后 / `onLowMemory`/`onTrimMemory`」这类低频场景调；`handleLightGc()` 只 `runtime.GC()` 给前台空闲用（<https://github.com/filterrr/flclash/blob/main/core/hub.go>）。
3. **新主线 v0.9.x 把内核换成 Rust `Concord`（`libconcord.so`）**，JNI 只保留 5 个入口：`openSession / sendFrame / closeSession / setPlatformHost / adoptFd`——**把「fd 交内核」「protect/resolveUid/resolvePackage 回调平台」做成了最小的稳定 ABI**；Flutter UI isolate 在 Android 主线程，`Core.forceGC` 由 `onLowMemory/onTrimMemory` 触发，`NetworkObserver` 自己一个 looper 刷 DNS（<https://github.com/concord-net/FlClash/blob/main/.agents/architecture.md>）。
4. **代价**：FlClash 的「网络变化/后台」问题反而最多（#1975 切网断、#2076 HyperOS 锁屏断、#3174 后台耗电、#2314 批量测速 IPC 队满误报 Timeout、#3372 TUN CPU 高、#3271 内存 400 MB）；**App 进程 = UI 进程时，UI 被杀/ANR 直接带死隧道**（NekoBox 之所以把 tunnel 放 `:bg` 进程就是为此）。

**轻羽该学**
- 「**内核通信 = 少量稳定入口 + JSON 帧 + 事件队列分优先级**」：FlClash 的事件队列把「状态变化（永不丢）」「延迟结果（优先）」「日志/连接（可丢最旧）」分开——比轻羽在 `MihomoEngine` 里一个 `watch` 线程同时干 `/connections` 和流量轮询要干净（C-4）。
- 内存：**启动第一件事设 `GOMEMLIMIT` = 设备内存 1/8**；`onTrimMemory` 才做 `FreeOSMemory`（R-4）。
- 大配置用「文件 + 路径」而不是塞进字符串（轻羽的 YAML 是写盘再传路径 ✓ 已经是对的）。

**轻羽该避**
- 不要为了省内存让 UI 和隧道同生共死：现在还是同一进程（R1 §8#11），至少 `QingyuVpnService` 该考虑独立进程，或用 Root 模块托管内核（R1 P1-5）。
- 别在测速路径上开无上限并发（FlClash #2314 的教训）——轻羽的 `chunked(4)` 是另一个极端（C-14）。

### 4.4 2dust（v2rayNG）：Android VPN 生命周期的血泪

**走过什么路**
1. **tun2socks 时代 → hev-socks5-tunnel → Xray 原生 TUN**：v2rayNG 让用户在「hev（C 写的轻量 tun2socks，lwIP + JNI `TProxyStartService(configPath, fd)`）」与「xray-core 自带 TUN」之间切（<https://github.com/2dust/v2rayNG/blob/3d42ac9d/V2rayNG/app/src/main/java/com/v2ray/ang/service/TProxyService.kt>）。配置每次启动重写 `hev-socks5-tunnel.yaml`；文档特别注明「`vpnInterface.fd` 必须在 TUN 建立后、`protect()` 前有效」。
2. **`CoreVpnService` 的两条铁律**（<https://github.com/2dust/v2rayNG/blob/3d42ac9d/V2rayNG/app/src/main/java/com/v2ray/ang/service/V2RayVpnService.kt>）：
 - 回调里 `vpnProtect(socket) = protect(socket)`、`setUnderlyingNetworks(networks)`；
 - **`stopAllService()` 里必须「先 `stopSelf()`、再 `mInterface.close()`」**，源码注释原话：「否则 v2ray core 停不掉，连续起停几次后报 port in use」——一个反直觉但被反复验证的顺序。
3. **实测坑**：#5457（347 评）讲「不暴露 SOCKS5 端口、保护 TUN」——本机任何 App 都能扫/用本地端口，甚至被用来探测 VPN；#6465 讲分应用绕过可以用 `SO_BINDTODEVICE tun0` 漏出真实出口 IP（`process: __unknown_app__ → block` 兜底）；#2552 华为 HarmonyOS 后台断网（表现是「找不到 DNS」）；#4438 ColorOS 15 更新后「测速正常但代理不了」；#2044 远程 DNS 用 1.1.1.1 导致全站 `TLS handshake timeout`。
4. **`onRevoke` 必须 `stopAllService()`**（用户撤销 VPN 权限立即全停），`onDestroy` 有 `isRunning` 守卫防重复 `close()`。

**轻羽该学**
- **停止顺序与幂等**：轻羽的 `stopInternal` 是 `kill pid → wait → destroy`，`onRevoke` 也清 `connected` ✓；但 `onDestroy` 在主线程 `engine.stop()`（C-20）——抄 v2rayNG 的「stopSelf 与 close 的顺序」与「异步清理」。
- `setUnderlyingNetworks` / 网络回调（R-21）。
- **`__unknown_app__` 兜底**（R-16）：免 Root TUN 将来接 fd 时，被 `addDisallowedApplication` 排除的 App 仍可能绑 `tun0`。
- 本地端口最小暴露（R-16）。

**轻羽该避**
- 不要把「进度/超时」错误直接糊到 UI：v2rayNG 的 #2044 日志里 `TLS handshake timeout` 被用户当成「节点坏了」，实际上是 DNS 选的 1.1.1.1 被墙。

### 4.5 Surge / Loon / Clash Verge / Box for Root：那些「看起来奇怪」的默认值

1. **MTU 9000 不是「巨型帧上公网」**：TUN 只是「本机内存里从系统到用户态内核的通道」，mihomo/sing-box 默认 `mtu: 9000`（mihomo `docs/config.yaml` 注释 `# mtu: 9000`；sing-box 默认 9000）；出公网仍由内核按物理接口 1500/1492 分包。只有在**弱网/PPPoE 嵌套/出现「大文件上传卡死、网页加载一半」** 时才降到 1400–1500/1280（<https://linux.do/t/topic/439764>、<https://2027tiku.blog/...>）。**轻羽**：Root tun 显式写 `mtu: 9000`，给高级用户留 1500/1400 档；非 Root VpnService 的 `Builder.setMtu` 用 9000（R1 §3.4 已写 9000，但当前 `QingyuVpnService.establishPlaceholderTun` 还写死 `setMtu(1500)`，`QingyuVpnService.kt:256`，且占位 TUN 无路由——顺手统一）。
2. **`bypass-tun` 默认那一长串私有网段**（Loon 官方简单配置）：`10/8, 100.64/10, 127/8, 169.254/16, 172.16/12, 192.0.0/24, 192.0.2/24, 192.88.99/24, 192.168/16, 198.51.100/24, 203.0.113/24, 224/4, 255.255.255.255/32`（<https://deepwiki.com/sooyaaabo/Loon/3.2-general-settings-and-dns>）。**为什么**：这是给「局域网打印/投屏/路由器后台」留活路；**为什么还留 `198.18.0.0/15` 不能放进去**：那是 fake-ip 池（社区配置经验，见 4.5 末的 loon-config 仓库）。**轻羽**：`general.bypassTun` 默认值要照抄这一串（先检查 `Models.kt` 的 `DEFAULT_BYPASS_TUN` 是否包含 `100.64/10`、`169.254/16`——本轮没展开，建议核对）。
3. **`disable-udp-ports = 443,80` / `disable-stun` / `udp-fallback-mode = REJECT`**（Loon 官方手册 `general.md`）：
 - 禁 443/80 的 UDP = **让 QUIC 回落 TCP**，避开「规则匹配不完整」「运营商 UDP QoS 导致卡 30 s」（V2EX 帖：Loon 加 `AND,((NOT,((GEOIP,cn))),(PROTOCOL,QUIC)),REJECT` 后 v2 断流消失；后来 Loon 3.x 直接内置「拦截 QUIC」开关）；
 - `udp-fallback-mode = REJECT` = 节点不通 UDP 时**宁可丢弃也不偷偷直连**（避免 WebRTC 暴露真实 IP）；
 - `disable-stun = true` 能防 WebRTC 泄露，但社区经验：**关掉之后微信视频/FaceTime 被迫走中继**（`loon-config` 仓库注释）。
 **轻羽**：这三项在 `YamlExporter` 里要么是注释要么缺失（C-30、R-26）——「禁 QUIC」应该做成默认给出、可一键开关的规则，并说明代价。
4. **`hijack-dns` + Fake-IP 的配套铁律**（社区 `loon-config` 仓库 <https://github.com/abobb414/loon-config>）：节点/订阅域名必须进 `real-ip` 名单，否则会拿到 Fake-IP 形成**拨号回环**；`198.18.0.0/15` 不能放进 `bypass-tun`；`192.168.0.0/16` 也不要一律绕过（远程经 WireGuard 访问 LAN 要进隧道，靠规则顶部 `DIRECT` 兜底）。
5. **Box for Root 的默认**（R1 §6.2.A 已详列）：`network_mode = tproxy/redirect/mixed/tun`、`proxy_mode = blacklist/whitelist`、专用 uid/gid + 内网 RETURN + `fwmark` 防环、**「启用了包/GID 过滤时 fake-IP 模式会切回 redir-host」**（BFR 文档提醒，因为 fake-IP 需按 UID 反查进程）。**轻羽 0.4.0 做 Root 分应用时牢记这一条**，否则会出现「开了分应用，域名规则全失效」。
6. **「死路」清单（为什么没人走）**：
 - `mihomo tun.file-descriptor` + 独立可执行文件 = **走不通**（fd 是进程私有的，Android `ProcessBuilder` 默认 close-on-exec；R1 §3.3 已论证）；
 - 非 Root 下让 mihomo 自开 `/dev/tun` 并读 `packages.xml` = **走不通**（`permission denied`，R1 §3.1）；
 - 给官方二进制打补丁绕过 `packages.xml` = **走不通**（非 Root 打不开 `/dev/tun`，且 `packages.xml` 的 UID 过滤只是它的一半问题）；
 - `redir-host` 作为 TUN 默认 = **被淘汰**（域名信息丢失、强依赖 sniffer）；
 - `system`/`mixed` 栈作为 Android 默认 = **争议大**（#1903/#2069；mihomo 文档已把默认改 `mips`）；
 - tun2socks（hev）作为唯一方案 = **能跑但多一跳**（v2rayNG 自己都给了「Xray 原生 TUN」选项）。

**汇总：轻羽该学 / 该避 一张表**

| 来源 | 该学 | 该避 |
| --- | --- | --- |
| sing-box / sing-tun | 官方客户端做「闲置休眠」；栈可换 + 按平台自动选；内核自带 TUN 不叠 tun2socks | 不要把 `stack` 写死成争议栈 |
| mihomo / CMFA | fake-ip + 大 `fake-ip-filter`；`mrs` 规则集；`geodata-loader: memconservative`；`strict-route` 是 Android DNS 劫持前提；私人 DNS 会绕过 hijack | 不要在没有 `default-nameserver`/`proxy-server-nameserver` 时直接列境外 DoH；不要依赖 `iptables:` 顶层块（Android 无效） |
| FlClash | `GOMEMLIMIT` = 内存 1/8 且越早设越好；`onTrimMemory → FreeOSMemory`；事件队列分级；大 payload 走文件路径 | 不要让 UI 进程和隧道同生共死；不要测速无上限并发 |
| v2rayNG | `protect(fd)` + `setUnderlyingNetworks`；先 `stopSelf` 后 `close`；`__unknown_app__` 兜底；本地端口最小暴露 | 不要把 `TLS handshake timeout` 这类底层错误原样甩给用户当结论 |
| Loon / Surge / Clash Verge | `bypass-tun` 默认私有网段；一键拒 QUIC 让浏览器回落 TCP；`udp-fallback-mode=REJECT`；`fake-ip-filter` 放行投屏/NTP/STUN/运营商域名 | 不要「disabling STUN」默认开（会把微信视频逼到中继）；不要动 `198.18/15` |
| Box for Root | 多链 iptables、专用 uid、`fwmark`、开机等 `boot_completed`、日志轮转、`uninstall.sh` | 不要 `post-fs-data.sh` 里做重活/阻塞（box #3 的砖机教训）；开包过滤时别用 fake-ip（BFR 文档） |

### 4.6 已归档 / 停更的里程碑项目：它们留下了什么，为什么没了

> 这一节全是「已经不在了」的项目——但它们的设计成了今天所有客户端的默认答案；它们的死因是轻羽要提前避开的坑。

#### (1) 2023-11-02～03「Clash 生态一夜消失」：`Dreamacro/clash` · `Fndroid/clash_for_windows_pkg`(CFW) · `Kr328/ClashForAndroid`(CFA)

**发生了什么**（事实，非推测）：
- 2023-11-02，CFW 作者 `@Fndroid` 删除 `Fndroid/clash_for_windows_pkg`，在 X 上写「Stopped updating, see you soon」「技术没有好坏，但人有的呀」；11-03，`Dreamacro/clash`（Clash 内核本体）、`Dreamacro/clash-dashboard`、`GUI.for.Clash`、`tpclash`、`CatBoxForAndroid`、`Fclash` 等被删；**`Kr328/ClashForAndroid` 仓库被删且从 Google Play 下架**；`ClashX`、`Clash Verge`、`Clash.Meta` 等被归档（GFW Report 逐仓库表格 <https://gfw.report/blog/developers_deleted_repos/zh/>；TechCrunch 2023-11-21 <https://techcrunch.com/2023/11/21/china-censorship-circumvention-tools-clash-disappear/>，文中注明 GitHub 的政府 takedown 日志里**没有**这些仓库，社区推测是开发者被约谈后自保）。
- 结果：原 Clash 内核停更；**`Clash.Meta`（后来的 mihomo）从归档里接棒**成为整个生态的内核；Clash Verge 改名 Clash Verge Rev 复活；CMFA 接棒 CFA。

**对轻羽的教训（现实层面）**
1. **单作者 = 单点故障**。mihomo 能活下来是因为它不是一个人；轻羽的仓库目前挂在作者个人 GitHub 账户下（`Tanin4527/QINGYU`），**发布资产与证书要能一键迁移**：已做到「云端 CI 出包 + 签名 keystore 在仓库」；还差「README 写明镜像/迁移方式、不要写个人可定位信息」。
2. **被删库时用户手里只剩已下载的 APK**。轻羽的「5 大镜像 + 自定义镜像」下载通道在这层意义上是抗封的资产（C-11/C-12 要把它也接到内核更新与订阅上）。
3. **不要往代码/签名里塞个人信息**（老沫的 GitHub 是公开的 `@Tanin4527`；这不是我们能改的，但文档里不要扩散手机号/真名）。

**CFW 留下的黄金设计**
- **「订阅 Profile + 规则覆写 + 外部控制器（external-controller REST API + dashboard）」** 三位一体：CFW 把 Clash 内核的 `external-controller` 变成一个可视化操作面板（Yacd / Razord 等 dashboard 生态由此而来）；mihomo 至今保留 `external-controller`、`external-ui`、`profile.store-selected / store-fake-ip`。轻羽已经有 `external-controller: 127.0.0.1:9090` + 48 hex 随机 secret ✓（`MihomoEngine.kt:608-609`），但**没有 dashboard / 没有 `/connections` 的导出**（R1 说 MCP 2729 只保存不监听）。
- **「覆写（Override）与原文分离」**：CFW 里的 Override/Merge 是「不碰 profile 原文、只叠加一层」——CMFA 把它做成了双槽（见下）。轻羽现在是「把界面状态拼成 YAML，再 `stripManagedTopLevel` 剥掉原文的托管段」（`MihomoEngine.kt:690-760`）——对用户自定义 YAML 是**破坏性改写**（C-38 的正则边界就是这一做法的风险面）。

**CFA（`Kr328/ClashForAndroid`）留下的架构金标准**（CMFA 直接继承，证据见 DeepWiki <https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/3.2-configuration-system>、<https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/4.2-profile-management>、<https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/4.4-ui-components>）：

| CFA/CMFA 设计 | 具体做法 | 轻羽现状 | 该抄哪一半 |
| --- | --- | --- | --- |
| **Profile 双态 `Pending / Imported`** | 新建/修改 profile 都在 `Pending`，`commit()` 时跑 `ProfileProcessor` 校验（`Clash.fetchAndValid`）通过才转正为 `Imported`、原子替换；**编辑中的配置绝不污染正在用的配置** | 轻羽导入即写盘、启用即生效；改完 YAML 点「保存」也只提示「重连内核后生效」，**重连时 `MihomoEngine.start()` 第一行就 `stopInternal()`**（R1 §10 的 P0-4 还在） | 学「先校验（`mihomo -t` 或 `fetchAndValid`）、后激活、再切换」；把「编辑草稿 / 生效配置」分开 |
| **双槽 Override：`OverrideSlotPersist`（落盘 `override.json`）+ `OverrideSlotSession`（内存）** | 用户在 UI 改的 DNS/TUN/端口/allow-lan 只写进 override 层，**不改原始 profile 文件**；`queryOverride / patchOverride / clearOverride` 三个接口 | 轻羽的界面设置直接参与生成整份 YAML（`YamlExporter`），并 `stripManagedTopLevel` 改写用户原文 | 学「覆写层」：原文只读，运行时 YAML = 原文 + 覆写层（轻羽已有雏形：`buildRuntimeYaml` 在末尾追加运行时注入块——把它做成显式的 `override.yaml` 更干净、可审计） |
| **Go 内核侧 9 步处理器链**（`native/config/process.go`） | ①`patchExternalController`（清掉 profile 自带的 controller，防冲突）②`patchOverride` ③`patchGeneral`（interface/mark）④`patchProfile`（`StoreSelected=false`、`StoreFakeIP=true`）⑤**`patchDns`（把系统 DNS 注入 `default-nameserver`）**⑥**`patchTun`（关掉内核 TUN 的 auto-route——路由归 Android `VpnService`）**⑦`patchListeners`（移除 Android 不支持的 `tproxy/redir` listener）⑧`patchProviders`（`profileDir/providers/<hash>` 统一路径）⑨`validConfig` | 轻羽的 `stripManagedTopLevel` 只做了「剥端口/控制器/tun/sniffer」+ 注入；**没有**第④⑤⑥⑦步 | **这就是 C-8/C-9 缺失项的权威出处**：第⑤步 = 我们的 `default-nameserver` 缺失；第⑥步 = 我们非 Root 模式凭空多出 `tun:` 段（C-18）；第⑦步 = `LoonConfConverter` 里 `tproxy-port/redir-port` 应被剥掉（现在 `stripManagedTopLevel` 已包含 ✓） |
| **`FetchAndValid` 管线** | 下载 profile 时**顺带抓** `subscription-userinfo`、`profile-update-interval` 响应头；把 `proxy-providers` / `rule-providers` 缺的文件一起下完；最后 `Parse()` 验证通过才落盘 | 轻羽的 `ContentFetcher.fetch` 只抓主文件；provider 文件交给 mihomo 首次启动时自己拉（国内网络下 = 首次连接慢/失败，R-32） | 学「拉订阅时顺手把 provider 文件预取 + 校验」；后台更新用**独立前台服务**（CMFA `ProfileWorker` 带通知与进度）而不是挂在 ViewModel 上 |
| **`ExternalControlActivity`** | Intent `ACTION_START_CLASH / ACTION_STOP_CLASH / ACTION_TOGGLE_CLASH` + `clash://install-config?url=` 深链，显式 Activity 入口 | 轻羽的 `qingyu://on|off|mode|import|node` 同样走显式 Activity，但**无确认、无来源校验**，且 `off` 是静默断代理（C-2） | 学「有外部控制口」，**别学「无确认」**：`off/mode/import` 必须弹确认（或设置里默认关） |
| **`age` 密钥加密 profile** | 可选：导入时用 `age` 私钥解密 profile | 无 | 长尾，不做 |
| **`TunService` 只做「Builder → fd → JNI」** | 服务本身无业务逻辑：`addAddress/addRoute/addDnsServer/setMtu(9000)/allowBypass/分应用三档 → establish().detachFd()` 交给 `libclash.so` | 轻羽的 `QingyuVpnService` 混了「生命周期 + 引擎启动 + 通知 + 状态机」（R1 §3.4 已给清单） | 服务瘦身：`Builder` 配置独立成一个 `TunBuilder`（纯函数，可单测） |

#### (2) SagerNet → Matsuri → NekoBox → sing-box 的谱系

- `SagerNet/SagerNet`（nekohasekai，Kotlin「universal proxy toolchain for Android」）：README 写「因身体原因可能在更新上不及时，**正在寻找新维护者**」，**仓库 2024-01-04 归档**（<https://github.com/SagerNet/SagerNet>），作者重心转向 sing-box。
- `MatsuriDayo/Matsuri` = SagerNet 的 fork；作者随后全面转向 sing-box → **`MatsuriDayo/NekoBoxForAndroid`**（2023-03 建库，**2026-11 归档**）。作者的《项目归档说明》<https://matsuridayo.github.io/project-archive/> 值得逐句读：
  - 「Nekobox 一年多前就已经基本进入停滞状态」；
  - 「**没找到合适且有意愿接手的维护者，很大程度上受限于项目代码架构的陈旧**」；
  - 「很多实现为了快速落地功能，采用了不少权宜之计……客观上导致了项目后期维护成本高」；
  - 「**用户越多，麻烦通常呈指数级增加**……务必提前想清楚目标受众定位，尽早设立明确的沟通边界与反馈过滤机制」；
  - 「2023 年我决定把 Android 端也全面转向 sing-box（底层从 shadowsocks-android 演进到 sing-box，遗留历史确实不少）」。
- **NekoBox 的插件体系**（SIP003 风格，插件是独立 APK，包名/authority 从 `io.nekohasekai.sagernet.plugin.*` 改为 `moe.matsuri.exe.*`；插件经 `protect_path` Unix socket 把 socket fd 交回 App 去 `protect()`，Hysteria/TUIC 插件还靠它「绕过端口转发提升性能」，见 #124 讨论 <https://github.com/MatsuriDayo/NekoBoxForAndroid/issues/124>）：
  - **利**：APK 小、协议单独更新、GPL 兼容（F-Droid 从源码构建插件）；
  - **弊**：「插件签名/authority 冲突」「用户要装一堆 APK」「每个插件都要自己接 protect」。
  - **轻羽**：一个内置 mihomo 二进制覆盖所有协议，是避开插件泥潭的正确选择；代价是内核体积（R1 §9 已算）。
- **对轻羽最刺的一句**：「代码架构陈旧 → 找不到接手的维护者 → 归档」。轻羽的 `QingyuViewModel.kt` 已经 **2,589 行**（本轮统计），`LoonConfConverter.kt` 2,178 行——**趁早拆**（ViewModel → `ConnectionController / SubscriptionController / UpdateController / ProfileController / RulesController`；`LoonConfConverter` 按段拆文件），并在 `README` 写清架构图（FlClash 的 `.agents/architecture.md` 是正面样板）。

#### (3) `eycorsican/kitsunebi-android` + `eycorsican/go-tun2socks`（2018–，已归档）：tun2socks 的「第一代」

- `go-tun2socks`（2018-06 建，**已归档**）自述被 mellow、kitsunebi 使用；README 里作者自己说：「找 iOS 的 tun2socks 可以看 Rust 写的 `leaf`，**比 Go 版内存显著更少、性能显著更好**」。`kitsunebi-android`（MIT，1.8k star，已归档）是「`VpnService` fd → Go tun2socks → V2Ray」最早跑通的 Android 客户端之一。
- **它的 `SimpleVpnService.kt` 里全是今天依然有效的硬经验**（<https://github.com/eycorsican/kitsunebi-android/blob/master/app/src/main/java/fun/kitsunebi/kitsunebi4android/service/SimpleVpnService.kt>）：
  1. **必须把 tunFd 设为阻塞模式**：源码注释原话「Put the tunFd in blocking mode. Since we are reading packets from this fd in the main loop, failing to do this will cause **very high CPU utilization**」——自己 `FileInputStream(pfd.fileDescriptor).read()` 循环时忘了这一步就是 CPU 100%。轻羽用 mihomo 内核（sing-tun 内部处理）不直接踩，但 0.4.0 若在 App 层碰 fd，第一件事就是 `fcntl(F_SETFL, 去 O_NONBLOCK)`。
  2. **DNS 绝不能填 `localhost`**：源码里专门校验「`dnsServer == «localhost»` → 直接报 `vpn_start_err_dns` 拒绝启动」，注释原话「using local dns resolver is not allowed since it will cause **infinite loop**」。轻羽的 RuleTester/DNS 校验里也应同样拒绝把 `127.0.0.1`/`localhost` 当上游 nameserver。
  3. **2018 年的最小 TUN 配方今天仍原封不动**：`Builder().setSession(...).setMtu(1500).addAddress("10.233.233.233", 30).addDnsServer(localDns).addRoute("0.0.0.0", 0)` + 分应用 `addAllowedApplication/addDisallowedApplication` + `requestNetwork(defaultNetworkCallback)`（API 28+）。
  4. **`protect(fd)` 是通过接口回调交给内核的**：`Service(service).protect(fd) = vpnService.protect(fd.toInt())` ——「JNI 库实现 `Tun2socksVpnService` 接口、Java 侧提供 protect」这个模式，和 2026 年 FlClash Concord 的 `PlatformHost(protect/resolveUid...)` 是同一个思想，一点没过时。
- **维护教训**：`kitsunebi-android` 2021 后停更、`go-tun2socks` 已归档并亲口推荐 Rust `leaf`——「**用户态 TCP/IP 栈 + 再跳一层 SOCKS 的 tun2socks 架构复杂度是长期负担**」。sing-box 自研栈、mihomo 用 sing-tun、FlClash 换 Rust Concord，都是在摆脱它；轻羽继续「mihomo 内核自带 TUN」是对的，别自造 tun2socks。

#### (4) `shadowsocks/shadowsocks-android`：Android `VpnService` + `protect()` 的祖师爷

**它定下了今天所有 Android 代理 App 的「底噪」**（`core/src/main/java/com/github/shadowsocks/bg/VpnService.kt` <https://github.com/shadowsocks/shadowsocks-android/blob/master/core/src/main/java/com/github/shadowsocks/bg/VpnService.kt>）：
- 地址/MTU 固定为 `VPN_MTU = 1500`、`PRIVATE_VLAN4_CLIENT = 172.19.0.1/30`、`PRIVATE_VLAN6_CLIENT = fdfe:dcba:9876::1/126`、DNS 走 `172.19.0.2`（虚拟路由器地址）——**今天 CMFA/FlClash/NekoBox 的 `172.19.0.1/30` + `fdfe:dcba:9876::1/126` 就是从这里传下来的**（R1 §3.4 的清单同源）。
- `addRoute("0.0.0.0", 0)`；绕过私网时逐条 `addRoute(bypass_private_route)` + `addRoute(PRIVATE_VLAN4_ROUTER, 32)` + **`addRoute("2000::", 3)`** 并引用 **issuetracker.google.com/issues/149636790**（Android `Builder.addRoute("::",0)` 在某些版本上挂 IPv6 路由的 bug）——轻羽 0.4.0 写 `Builder` 加 v6 路由时，照抄 `2000::/3` 而不是 `::/0`，并且 `addRoute("fdfe:dcba:9876::2", 128)` 给 DNSv6。
- `builder.setUnderlyingNetworks(underlyingNetworks)`、API 29+ `setMetered(metered)`、**永远 `addDisallowedApplication(packageName)` 排除自己**（轻羽已有 ✓ `QingyuVpnService.kt:279`）。
- **`ProtectWorker`：本地 Unix socket + `SCM_RIGHTS` 传 fd**——后台进程（ss-local / tun2socks / 插件）每开一个出站 socket，就把 fd 通过 `protect_path` 发回 App：先 `network.bindSocket(fd)`（绑到 `DefaultNetworkListener` 跟踪的当前默认网络），失败才回落 `vpnService.protect(fd)`。
- **围绕它的那场 2021 年论战（#2761 <https://github.com/shadowsocks/shadowsocks-android/issues/2761>）是轻羽最重要的一课**：
  - zonyitoo 提议「别用 UDS 传 fd，直接把 `sslocal` 编成 `.so`（JNI），在 `JNI_OnLoad` 里调 `NetworkUtils.protectFromVpn`」；
  - Mygod 反对：非公开 API，Android 12 已 block `protectFromVpn(FileDescriptor)`；用 `Network.bindSocket` + `ConnectivityManager`，`VpnService.protect` 只做兜底；
  - madeye：「**shadowsocks-android 的设计就是每个后台服务放独立进程，为了省资源与隔离**」；
  - nekohasekai：「纯 JNI 调用的内存开销没有想象中那么大（那可能是 gomobile/内存泄漏的问题）」——**他后来用 sing-box for Android（libbox gomobile `.aar` + `autoDetectInterfaceControl(fd)` 回调 `protect`）验证了这条路**。
  - **轻羽的结论**：R1 的「B 路线：进程内 `libmihomo.so`（c-shared）+ JNI + `protect(fd)` 回调」= 站 nekohasekai 这边，**且必须实现 `Network.bindSocket` 优先 + `protect(fd)` 兜底**，否则在双卡/多网/VPN 上会选错物理网卡。
- **SIP003 插件机制**（`-V` 参数 = VPN 模式；插件必须把需要保护的 fd 通过 ancillary message 发到 `./protect_path`）：`go-shadowsocks2` 与 `v2ray-plugin` 的 `utils_android.go` 里 `ControlOnConnSetup` 就十几行（`socket(AF_UNIX) → connect("protect_path") → ancil_send_fd(fd)`，<https://github.com/shadowsocks/v2ray-plugin/blob/master/utils_android.go>）。**教训**：插件体系繁荣了协议生态（Naive/Hysteria/Mieru 都靠它进 Android），但「每个协议、每个插件都得自己接一遍 protect」= 复杂度爆炸 → 轻羽「一个内核内置全部协议」是正确取舍。
- **madeye 对 tun2socks UDP 会话的态度**（#2474 <https://github.com/shadowsocks/shadowsocks-android/issues/2474>，wontfix）：「256 个 UDP 会话 ~5 MB 是 LRU 封顶，5 MB 对十年前的手机都不算什么；epoll 几百个 fd 也不存在性能问题」——反过来说明轻羽不必对 C-21 的 4 个 OkHttpClient 过度紧张（但该复用就复用）。

#### (5) `CHIZI-0618/box4magisk` → `taamarin/box_for_magisk`（Root 模块的两代）

- **第一代 `CHIZI-0618/box4magisk`**（<https://github.com/CHIZI-0618/box4magisk>）：README 自述「Proxy core launcher + AndroidTProxyShell」；警告原文：「**Please ensure your configuration file does not cause traffic looping, otherwise it may lead to infinite device reboots!**」（`taamarin` 的 #3 砖机 issue 就是这类）。配置在 `/data/adb/box/scripts/tproxy.conf`：`PROXY_MODE`（0=auto 优先 TPROXY / 1=TPROXY / 2=REDIRECT / 其它 = 只启动核心走原生 TUN）、`APP_PROXY_MODE`（blacklist/whitelist，`"userID:packageName"` 多用户/双开）、`MAC_FILTER_ENABLE`（热点按 MAC）、`DNS_HIJACK_ENABLE`（1=TPROXY、2=REDIRECT）、`BYPASS_CN_IP`（需 ipset，自动探测器内核是否支持）。changelog 里被反复改的三块：**防回环规则**（v5.0「动态防回环规则插入支持」、v5.1「改进本机 IP 防回环规则插入方式」）、**tproxy 逻辑**（v5.2 重构、v3.0 TPROXY 兼容性检查）、**mihomo 示例配置**（v5.0「改用 `.mrs` 以降启动内存」）。
- **第二代 `taamarin/box_for_magisk`（BFR）**（<https://github.com/taamarin/box_for_magisk>）：README Credits 写明「CHIZI-0618/box4magisk for the original Box for Magisk module」——是继承+重写：模块目录 `/data/adb/modules/box_for_root`、数据 `/data/adb/box`（升级时**备份并恢复 `settings.ini`**）、`network_mode` 五种（redirect / tproxy / mixed / enhance / tun）、`package.list.cfg` / `gid.list.cfg` / `ap.list.cfg`（接口 `allow`/`ignore` 前缀：`ap+`、`wlan+`、`rndis+`、`swlan+`、`ncm+`、`eth+`）、crontab、cgroup 资源限制、`action` 与 `uninstall.sh`；docs 里明确写：**「If package or GID filters, or an `ignore` interface rule, are configured while Clash uses fake-IP mode, BFM switches to redir-host at startup」**（BFR `docs/index_en.md`）。
- **对轻羽（0.4.0 的 Root 模式）**：直接借它的两代经验——①**五种网络模式**的命名与「按核心支持度挑模式」；②**`userID:packageName`** 的 dual-space 键（双开/工作资料，对应 BFR #121）；③**热点由接口过滤 + MAC 过滤**；④**每次网络变化重新插「本机 IP 防回环规则」**（而不是开机插一次）；⑤**升级模块保留用户配置**（R1 P1-5）；⑥**开了包/GID/接口过滤时别用 fake-ip，或自动降级 redir-host 并告知用户**——这一条比 R1 写得更硬。

#### (6) 已停更项目一览（死因 → 留下的金标准 → 轻羽继承/规避）

| 项目 | 结局 | 为什么 | 留下的金标准 | 轻羽继承 / 规避 |
| --- | --- | --- | --- | --- |
| `Dreamacro/clash` | 2023-11-03 删库 | 作者停更（2023-11 Clash 生态连坐删除/归档） | YAML `proxies/proxy-groups/rules/dns/tun` 配置模型；`external-controller` REST API | 继承：YAML 生态与 external-controller ✓；规避：单点依赖 → 已有 mihomo 真内核（不是 Dreamacro 版）与镜像通道 |
| `Fndroid/clash_for_windows_pkg` | 2023-11-02 删库 | 作者停更 | **Profile + Override/Merge + 外部面板** | 继承：override 层（建议做成独立 `override.yaml`，别改写用户原文）；规避：无 UI 的 bare REST |
| `Kr328/ClashForAndroid` | 2023-11-03 删库 + Play 下架 | 同上 | **Profile `Pending/Imported` 双态**、**双槽 Override（Persist/Session）**、**`process.go` 9 步处理器链**、**`FetchAndValid`**、**`ExternalControlActivity`**、**`TunService` 只做 Builder→fd**、age 加密 | 继承：上述 5 条（§4.6(1) 表）；规避：外部控制无确认（C-2） |
| `SagerNet/SagerNet` | 2024-01 归档 | 作者健康原因找下家、重心转 sing-box | 插件 APK 体系（SIP003）、`libbox` gomobile 路线的前身 | 规避：插件泥潭（已用一个内核搞定）；继承：进程内库方向（R1 B 路线） |
| `Matsuri` / `NekoBoxForAndroid` | 2026-11 归档 | 架构陈旧、无人接手、作者倦怠、用户越多越累 | sing-box Android 完整适配、分应用+中国应用自动检测、URLTest/Selector 面板 | 规避：`QingyuViewModel` 2589 行的架构债（尽早拆）；继承：分应用「中国应用」自动识别 |
| `eycorsican/kitsunebi-android` + `go-tun2socks` | 归档 | tun2socks 复杂度 + 作者停更（转推荐 Rust `leaf`） | **fd 必须阻塞模式**、DNS 禁 localhost、`10.233.233.233/30` 最小 TUN、JNI 接口回调 protect | 继承：不自造 tun2socks；规避：自读 fd 的阻塞/CPU 坑 |
| `shadowsocks/shadowsocks-android` | 仍在维护（但作者明说设计是独立进程） | —（不是停更，是「始祖」） | `172.19.0.1/30`+`fdfe:dcba:9876::1/126`、`2000::/3`（issue 149636790）、`ProtectWorker`（Unix socket 传 fd + `Network.bindSocket` 优先 `protect` 兜底）、SIP003 插件 | 继承：地址/路由惯例、`bindSocket` 优先的 protect 回调；规避：UDS 传 fd 的复杂度（走 JNI） |
| `CHIZI-0618/box4magisk` | 被 taamarin 继承 | — | 五种 `PROXY_MODE`、`userID:packageName`、MAC 过滤、防回环动态插规则、`BYPASS_CN_IP` | 0.4.0 Root TPROXY 直接借 |
| `taamarin/box_for_magisk` | 活跃 | — | `settings.ini` 升级保留、接口 allow/ignore、包/GID 过滤时 fake-ip→redir-host、cgroup、uninstall、`action` | 0.4.0 Root 模块化直接抄（R1 P1-5） |

---

## 5. 修复优先级（建议直接接进 0.3.7 / 0.4.0）

### 0.3.7 热修（半天内能做完，全部是"改一行/加一行"级别）
1. **C-1** 「拦截」误显示 → 给 `LatencyBadge` 加失败态（以及 `testLatency`/`testAllLatency` 写 `ms=0` 改为写错误码）。
2. **C-2** 深链加确认框（`off` / `mode` / `import` / `node` / `on`），未确认不执行。
3. **C-3** 深链等 `stateReady` 再执行（`pendingDeepLink`）。
4. **C-5** `intent == null` 时恢复上次 `runMode`（从 `latestState` / DataStore），拿不到就 `stopSelf()`。
5. **C-6** Root 模式跳过 `VpnService.prepare`。
6. **C-7** 启动失败 `stopForeground(STOP_FOREGROUND_REMOVE) + stopSelf()`。
7. **C-8** DNS 块补齐（`default-nameserver` / `proxy-server-nameserver` / `fallback` + `fallback-filter` / 大 `fake-ip-filter`；`nameserver` 默认去掉境外 DoH 放到 fallback；把 `fallback` 开关接上）。
8. **C-9** Root TUN 补 `strict-route` / `disable-icmp-forwarding` / `mtu` / `stack: mips`（可切）。
9. **C-13** `ConfigStore.normalize` 允许节点名/代理源名。
10. **C-19** 文案：mixed-port 实际 7890，隐藏无效的 7222/7221。
11. **C-39** 中继默认域名不硬编码进未启用远程的配置。

### 0.4.0 主线（接 R1 的 P0：真 VPN + TPROXY + 探针 + 预检）
- R1 的 P0-1～P0-5 照旧。
- 加 **C-4 息屏/后台停轮询**、**C-10 日志轮转 + `log-level: warning`**、**C-11/C-12 热更与订阅走 SafeDns/SmartHttp**、**C-14 并发池测速 + 取消**、**C-15 测速时冻结排序**、**C-16 统一加载态**、**C-17 估算值不写真实 ms**、**C-20 onDestroy 异步停引擎 + pfd 不泄漏**。
- **R-7/ R-10 守护看门狗**：mihomo 死了自动起（退避 2/5/10/30 s，最多 5 次，仍失败就清规则退直连）。
- **R-6 OEM 引导**：先 Doze 豁免再「无限制」，按厂商给文案。
- **R-23 栈自选 + 探针**：`stack` 自动（mips → gvisor → mixed/system）。
- **R-32 geo 内置**。
- **R-16 TUN 兜底规则 `__unknown_app__ → REJECT`**、LAN 警告/认证。
- **C-35 APK 下载 SHA-256 校验**。

### 0.5.x 长尾
- C-21～C-38 全表；无障碍/字体缩放/keyboard（C-31/C-32）；RouteTester IPv6（C-25）；日志脱敏（C-24）；`fake-ip-filter-mode: rule` 高级模式；QUIC 一键拦截（R-26）；Wi-Fi/蜂窝切换自动重连（R-21）；私人 DNS 检测（R-14）。

---

## 6. 来源清单

### 6.1 GitHub Issues（本轮读过的原文）
- **FlClash**（`concord-net/FlClash`）：#1269 DNS 泄露 <https://github.com/concord-net/FlClash/issues/1269> · #3174 后台高频唤醒耗电 <https://github.com/concord-net/FlClash/issues/3174> · #3132 小米 Doze 白名单被撤回 <https://github.com/concord-net/FlClash/issues/3132> · #3164 前台通知保活 <https://github.com/concord-net/FlClash/issues/3164> · #2245 魅族断连 <https://github.com/concord-net/FlClash/issues/2245> · #2631 睡醒断开 <https://github.com/concord-net/FlClash/issues/2631> · #2076 HyperOS 锁屏断连 <https://github.com/concord-net/FlClash/issues/2076> · #3180 TUN 不可用 <https://github.com/concord-net/FlClash/issues/3180> · #2880 Android IPv6 <https://github.com/concord-net/FlClash/issues/2880> · #2815 轻量模式 <https://github.com/concord-net/FlClash/issues/2815> · #3271 内存 400MB+ <https://github.com/concord-net/FlClash/issues/3271> · #3372 TUN CPU 高 <https://github.com/concord-net/FlClash/issues/3372> · #1975 切网断网 <https://github.com/concord-net/FlClash/issues/1975> · #2314 批量测速 IPC 溢出 <https://github.com/concord-net/FlClash/issues/2314> · #2657 / #2702 / #2715 / #2697 小米/鸿蒙/荣耀禁装 <https://github.com/concord-net/FlClash/issues/2657> · #2160 / #2251 附加规则 <https://github.com/concord-net/FlClash/issues/2251> · #1407 下载时重启 <https://github.com/concord-net/FlClash/issues/1407>
- **v2rayNG**（`2dust/v2rayNG`）：#4641 CPU 400% <https://github.com/2dust/v2rayNG/issues/4641> · #2552 HarmonyOS 后台断网 <https://github.com/2dust/v2rayNG/issues/2552> · #5457 不暴露 SOCKS5/保护 TUN <https://github.com/2dust/v2rayNG/issues/5457> · #6465 分应用绕过泄露出口 IP <https://github.com/2dust/v2rayNG/issues/6465> · #4438 ColorOS 15 <https://github.com/2dust/v2rayNG/issues/4438> · #2044 1.1.1.1 被墙 <https://github.com/2dust/v2rayNG/issues/2044> · #4672 hosts 不作用于节点 <https://github.com/2dust/v2rayNG/issues/4672> · #1242 切节点旧连接不断 <https://github.com/2dust/v2rayNG/issues/1242>
- **mihomo**（`MetaCubeX/mihomo`）：#2382 ICMP 回环 CPU <https://github.com/MetaCubeX/mihomo/issues/2382> · #1946 内存溢出 <https://github.com/MetaCubeX/mihomo/issues/1946> · #1493 TUN DNAT 回包 <https://github.com/MetaCubeX/mihomo/issues/1493> · #1571 Android TUN 与普通 VPN 共存 <https://github.com/MetaCubeX/mihomo/issues/1571> · #63 Android dns-hijack 截不到系统 DNS <https://github.com/MetaCubeX/mihomo/issues/63> · #1554 IPv6 DNS 劫持 <https://github.com/MetaCubeX/mihomo/issues/1554> · #1698 ICMP 回应 <https://github.com/MetaCubeX/mihomo/issues/1698> · #1932 不可达 DNS 超时 <https://github.com/MetaCubeX/mihomo/issues/1932> · #1903 Android 15 system 栈 IPv6 <https://github.com/MetaCubeX/mihomo/issues/1903> · #2069 Android system/mixed 首包丢 <https://github.com/MetaCubeX/mihomo/issues/2069> · #1572 geo 首次下载失败 <https://github.com/MetaCubeX/mihomo/issues/1572>
- **sing-box**（`SagerNet/sing-box`）：#1902 `too many open files` <https://github.com/SagerNet/sing-box/issues/1902> · #3402 WireGuard 息屏 keepalive（CLOCK_MONOTONIC）<https://github.com/SagerNet/sing-box/issues/3402> · #1415 WireGuard 断网恢复 <https://github.com/SagerNet/sing-box/issues/1415> · #3776 分应用与广告拦截冲突 <https://github.com/SagerNet/sing-box/issues/3776> · #2384 小米 SFA 服务不能启动 <https://github.com/SagerNet/sing-box/issues/2384> · #1738 运行数小时 panic <https://github.com/SagerNet/sing-box/issues/1738> · #3304 SFA ≥1.12 无数据 <https://github.com/SagerNet/sing-box/issues/3304> · #4526 订阅更新无退避重试 <https://github.com/SagerNet/sing-box/issues/4526> · #4720 urltest 忽略 403 <https://github.com/SagerNet/sing-box/issues/4720> · #475 FakeIP dig <https://github.com/SagerNet/sing-box/issues/475> · #3660 SFA IPv6 <https://github.com/SagerNet/sing-box/issues/3660>
- **box_for_magisk**（`taamarin/box_for_magisk`）：#3 砖机 <https://github.com/taamarin/box_for_magisk/issues/3> · #55 耗电 <https://github.com/taamarin/box_for_magisk/issues/55> · #63 TUN `read packages list` + 断网 <https://github.com/taamarin/box_for_magisk/issues/63> · #206 ColorOS 16 非 TUN 不代理 Google <https://github.com/taamarin/box_for_magisk/issues/206> · #142 VoWiFi <https://github.com/taamarin/box_for_magisk/issues/142> · #83 IPv6 前缀回环 <https://github.com/taamarin/box_for_magisk/issues/83> · #121 双开应用黑白名单 <https://github.com/taamarin/box_for_magisk/issues/121> · #184 OneUI 7 <https://github.com/taamarin/box_for_magisk/issues/184> · #173 sing-box DNS 泄露 <https://github.com/taamarin/box_for_magisk/issues/173> · #136 小米天气 FakeIP <https://github.com/taamarin/box_for_magisk/issues/136> · #183 hosts 内存翻倍 <https://github.com/taamarin/box_for_magisk/issues/183> · #145 fake-ip 不生效 <https://github.com/taamarin/box_for_magisk/issues/145>
- **其它**：AdGuard #6020 <https://github.com/AdguardTeam/AdguardForAndroid/issues/6020> · #6073 <https://github.com/AdguardTeam/AdguardForAndroid/issues/6073> · Termux #2366 <https://github.com/termux/termux-app/issues/2366> · Google Issue Tracker 205156966 <https://issuetracker.google.com/issues/205156966>

### 6.2 官方文档 / 源码 / 社区
- Android：Phantom Process Killer（`PhantomProcessList.java`）<https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/am/PhantomProcessList.java> · Don't kill my app! Xiaomi <https://dontkillmyapp.com/xiaomi> · HyperOS GMS Greezer 调查 <https://github.com/dingwen07/hyperos-fcm-fix/blob/main/docs/xiaomi-hyperos-gms-fcm-greezer-investigation.md> · 前台服务超时（Android 15，仅 dataSync/mediaProcessing 6h，specialUse 不受限）<https://developer.android.google.cn/develop/background-work/services/fgs/timeout> · 前台服务类型 `specialUse` <https://developer.android.google.cn/develop/background-work/services/fgs/service-types> · KernelSU 模块指南 <https://kernelsu.org/guide/module.html>
- mihomo：TUN <https://wiki.metacubex.one/config/inbound/tun/> · DNS <https://github.com/MetaCubeX/Meta-Docs/blob/main/docs/config/dns/index.md> · config.yaml <https://github.com/MetaCubeX/mihomo/blob/Meta/docs/config.yaml> · Meta-Docs tun.md <https://github.com/MetaCubeX/Meta-Docs/blob/main/docs/config/inbound/tun.md> · sing-tun `stack.go` <https://github.com/metacubex/sing-tun/blob/v0.4.25/stack.go> · meta-rules-dat <https://github.com/MetaCubeX/meta-rules-dat> · 规则集 docs <https://wiki.metacubex.one/config/rule-providers/>
- sing-box / sing-tun：一年后的 sing-box <https://sekai.icu/posts/a-year-of-sing-box/> · Migration（1.15 栈弃用）<https://sing-box.sagernet.org/en/docs/migration/> · sing-tun 文档 <https://myleshorton.github.io/sing-tun-docs/> · sing-tun 仓库 <https://github.com/SagerNet/sing-tun>
- FlClash：`.agents/architecture.md` <https://github.com/concord-net/FlClash/blob/main/.agents/architecture.md> · Flutter-Go Communication（DeepWiki）<https://deepwiki.com/chen08209/FlClash/3.4-flutter-go-communication> · `core/hub.go`（内存限制/GC）<https://github.com/filterrr/flclash/blob/main/core/hub.go> · Core 控制与生命周期 <https://opendeep.wiki/chen08209/FlClash/core-engine/core-controller>
- v2rayNG：`TProxyService.kt` <https://github.com/2dust/v2rayNG/blob/3d42ac9d/V2rayNG/app/src/main/java/com/v2ray/ang/service/TProxyService.kt> · `V2RayVpnService.kt` <https://github.com/2dust/v2rayNG/blob/3d42ac9d/V2rayNG/app/src/main/java/com/v2ray/ang/service/V2RayVpnService.kt> · VPN 模式（CoreVpnService）<https://opendeep.wiki/2dust/v2rayNG/4.1-vpn-mode> · hev-socks5-tunnel <https://opendeep.wiki/2dust/v2rayNG/11.2-hev-socks5-tunnel>
- Loon / 社区：Loon 官方 `general.md` <https://raw.githubusercontent.com/Loon0x00/LoonManual/master/docs/cn/general.md> · Loon 简单配置解析 <https://deepwiki.com/sooyaaabo/Loon/3.2-general-settings-and-dns> · 拒绝 QUIC 插件 <https://github.com/am-tmac/loon-rules> · `loon-config` 经验 <https://github.com/abobb414/loon-config> · V2EX Loon v2 断网讨论 <https://www.v2ex.com/t/1124926> · Clash TUN vs 系统代理（fake-ip/redir-host）<https://clashofficial.org/zh-CN/clash-blog/clash-tun-vs-system-proxy-dns-fake-ip.html> · MTU 讨论 <https://linux.do/t/topic/439764>

### 6.3 已归档 / 停更项目与前辈（§4.6）
- 2023-11 Clash 生态一夜删除/归档：GFW Report（逐仓库表格）<https://gfw.report/blog/developers_deleted_repos/zh/> · TechCrunch 2023-11-21 <https://techcrunch.com/2023/11/21/china-censorship-circumvention-tools-clash-disappear/> · 中国数字时代 <https://chinadigitaltimes.net/chinese/701784.html>
- ClashForAndroid → CMFA 的架构金标准：CMFA DeepWiki 架构 <https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/1.1-architecture> · 配置系统（`process.go` 9 步链、双槽 override）<https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/3.2-configuration-system> · Profile 管理（Pending/Imported、ProfileWorker）<https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/4.2-profile-management> · ExternalControlActivity <https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/4.4-ui-components>
- SagerNet / NekoBox：`SagerNet/SagerNet`（已归档）<https://github.com/SagerNet/SagerNet> · `MatsuriDayo/NekoBoxForAndroid`（已归档）<https://github.com/MatsuriDayo/NekoBoxForAndroid> · 作者《项目归档说明》2026-11-21 <https://matsuridayo.github.io/project-archive/> · 插件/authority 讨论 #124 <https://github.com/MatsuriDayo/NekoBoxForAndroid/issues/124>
- kitsunebi / go-tun2socks：`eycorsican/kitsunebi-android`（已归档）<https://github.com/eycorsican/kitsunebi-android> · `SimpleVpnService.kt` <https://github.com/eycorsican/kitsunebi-android/blob/master/app/src/main/java/fun/kitsunebi/kitsunebi4android/service/SimpleVpnService.kt> · `eycorsican/go-tun2socks`（已归档）<https://github.com/eycorsican/go-tun2socks>
- shadowsocks-android：`VpnService.kt` <https://github.com/shadowsocks/shadowsocks-android/blob/master/core/src/main/java/com/github/shadowsocks/bg/VpnService.kt> · #2761「JNI 直接调 protect」论战 <https://github.com/shadowsocks/shadowsocks-android/issues/2761> · #2474 tun2socks UDP 内存 <https://github.com/shadowsocks/shadowsocks-android/issues/2474> · v2ray-plugin `utils_android.go`（SCM_RIGHTS）<https://github.com/shadowsocks/v2ray-plugin/blob/master/utils_android.go> · `go-shadowsocks2` <https://github.com/shadowsocks/go-shadowsocks2>
- box4magisk → box_for_magisk：`CHIZI-0618/box4magisk` <https://github.com/CHIZI-0618/box4magisk> · changelog <https://github.com/CHIZI-0618/box4magisk/blob/main/changelog.md> · `taamarin/box_for_magisk` <https://github.com/taamarin/box_for_magisk> · docs（`network_mode`、`package.list.cfg`、fake-IP→redir-host 提醒）<https://github.com/taamarin/box_for_magisk/blob/master/docs/index_en.md>

### 6.4 轻羽源码（本轮读过的文件，均在 `projects/qingyu/android/app/src/main/` 下）
`AndroidManifest.xml` · `java/.../MainActivity.kt` · `QingyuApp.kt` · `core/data/ConfigStore.kt` · `core/engine/MihomoEngine.kt` · `core/engine/MihomoApiClient.kt` · `core/engine/CoreUpdater.kt` · `core/engine/ProfileManager.kt` · `core/engine/ProfileUiSync.kt` · `core/engine/RuntimeGuardrails.kt` · `core/engine/CoreEngine.kt`（DiagLog） · `core/vpn/QingyuVpnService.kt` · `core/remote/QingyuRemoteService.kt` · `core/remote/RemoteCommandExecutor.kt` · `core/remote/RootDaemonInstaller.kt` · `core/remote/BootReceiver.kt` · `core/remote/RemoteSanitizer.kt` · `core/root/RootManager.kt` · `core/net/UpdateManager.kt` · `core/net/UpdateNotifier.kt` · `core/net/UpdateChannels.kt` · `core/net/SubscriptionFetcher.kt` · `core/net/RelayDns.kt` · `core/net/SmartHttp.kt` · `core/loon/YamlExporter.kt` · `core/loon/DefaultTemplate.kt` · `core/loon/RouteTester.kt` · `core/icon/AppIconManager.kt` · `core/model/Models.kt` · `core/model/Defaults.kt` · `res/raw/qingyu_remote_daemon.sh` · `ui/QingyuNavHost.kt` · `ui/QingyuViewModel.kt`（相关片段） · `ui/components/Glass.kt`（LatencyBadge） · `ui/screens/NodesScreen.kt`（排序/列表） · `ui/screens/RemoteControlScreen.kt`（轮询） · 其余 screens 的 grep 统计（loading/文本输入/collectAsState/contentDescription）

---

## 7. 终极蓝图：全版本安卓兼容 + 全协议适配 + 多内核互通

> 对应老沫的目标：「打造支持由历史最早的一批至最新系统的完美代理软件，各种协议适配、内核互通」。这一章只给**可执行的架构结论**：① 系统兼容的地板到底在哪（实测）；② 怎么把 UI/配置和内核解耦，让 mihomo / sing-box / xray 互换；③ Android 15/16 的 16 KB 页大小对 `.so` 的硬要求。

### 7.1 全版本 Android 兼容矩阵（`minSdk` 现实核查）

**当前工程事实**（`app/build.gradle.kts:19-24`、`gradle/libs.versions.toml`）：`minSdk = 26`（Android 8.0）、`targetSdk = 35`、`compileSdk = 35`、`abiFilters = ["arm64-v8a"]`；AGP 8.7.3、Kotlin 2.0.21、Compose BOM 2024.11.00（Compose 1.7 / Material3 1.3）、core-ktx 1.15.0、activity-compose 1.9.3、lifecycle 2.8.7、navigation-compose 2.8.4、datastore 1.1.1、okhttp 4.12.0、Java 17。

**依赖的「理论地板」= API 21（Android 5.0）**：Compose 1.7、Material3 1.3、activity 1.9、lifecycle 2.8、navigation 2.8、datastore 1.1、okhttp 4.12 这些库的 `minSdk` 都在 21。
**但真正的 `minSdk` 是代码自己钉死的**——本轮 grep 出来的「API 26+ 独占」调用：

| 用了什么 | 最低 API | 位置 | 降到 <26 时要换成 |
| --- | --- | --- | --- |
| `java.util.Base64`（`getDecoder/getMimeDecoder/getUrlEncoder`） | 26 | `core/parser/UniversalResourceParser.kt:269`、`core/loon/UriParser.kt:290-291`（`:285` 注释自写「minSdk 26 起可用」）、`core/net/RelayDns.kt:296` | `android.util.Base64`（`NO_WRAP\|URL_SAFE\|NO_PADDING`）或 okio `ByteString.encodeUtf8().base64()`（OkHttp 已带 okio） |
| `Process.isAlive()` / `destroyForcibly()` / `waitFor(long, TimeUnit)` | 26 | `core/engine/MihomoEngine.kt:448,490,500-501,518`、`core/root/RootManager.kt:130`、`core/net/UpdateManager.kt:987`、`core/remote/RootDaemonInstaller.kt:57` | 自写 `waitForCompat(ms)`：循环 `exitValue()` + `Thread.sleep(50)`（`exitValue()` 在进程未退出时抛 `IllegalThreadStateException`，正好当「还活着」）；强杀用 `su -c kill -9` 或 `Runtime.exec("kill", "-9", pid)` |
| `NotificationChannel(...)` / `createNotificationChannel()` **无版本判断直接调用** | 26 | `core/vpn/QingyuVpnService.kt:111,313-320`、`core/remote/QingyuRemoteService.kt:160,430-440`（`UpdateNotifier.kt:117` 有 `SDK_INT >= O` 守卫 ✓） | `if (SDK_INT >= 26) createChannel()`；`NotificationCompat.Builder(context, CHANNEL_ID)` 在 <26 上会忽略 channel 参数，但要保证 `createNotificationChannel` 不被调用 |

**内核二进制的底座（本轮实测，不是文档抄的）**：下载 `mihomo-android-arm64-v8-v1.19.36.gz`（24,044,862 B）解压得 70,420,856 B：
- `file`：`ELF 64-bit LSB pie executable, ARM aarch64, dynamically linked, interpreter /system/bin/linker64, for Android 34, built by NDK r29-beta1, stripped`；
- 4 段 `PT_LOAD` 的 `p_align` **全部 = `0x4000`（16 KB）**（见 §7.3）；
- ⚠ ELF note 写着 **`for Android 34`**（NDK 平台标记）。它是否能在 API 26–33 真机上 `execve` 成功，**必须真机/模拟器实测**（Go 程序一般直接 syscall，但链接器与 note 仍是风险）；如果 API 26–33 跑不起来，说明「**官方最新 mihomo 二进制本身把地板抬到了 Android 14**」——要么锁一个更旧的 mihomo 版本，要么自己用 NDK r27 `-Wl,-z,max-page-size=16384` 重编（R1 已说明我们最终要走 c-shared + JNI 的 B 路线，自编是迟早的）。

**逐版本矩阵（对轻羽意味着什么）**

| API / Android | 平台关键变化 | 轻羽现状 | 若支持这一档要做什么 |
| --- | --- | --- | --- |
| **21 / 5.0** | Compose 地板；`VpnService.Builder.addDisallowedApplication`（21）；原生 multidex；无 `NotificationChannel`、无 `setMetered`(29)、无 `setHttpProxy`(29)；`Process` 无 26 的 API；`java.util.Base64` 无 | 当前不支持（minSdk 26） | 上面 3 类 API 全部替换；通知走无 channel 分支；`ServiceCompat.startForeground` 传 type=0；`setHttpProxy`/`setMetered` 用 `SDK_INT` 守卫；mihomo 需 armv7 产物（上游有 `mihomo-android-armv7-*`）或旧版内核；5.x 设备 2026 年已极少（<0.5%） |
| **23 / 6.0** | 运行时权限；**Doze 打瞌睡**（`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 从这开始）；`VpnService` 无变化 | 不支持 | 同 21；加 Doze 白名单引导（R-6 已列） |
| **24 / 7.0** | **用户 CA 不再被 target≥24 的 App 信任**（MITM 的硬底线，除非 `networkSecurityConfig` 自选 trust anchor 或 Root 系统 CA）；`FileProvider`；`registerDefaultNetworkCallback` | 不支持 | 上面 3 类 API 替换后即可到 24；**24 是「最老仍值得做」的档**（7.0 以下设备不到 1%）；MITM 必须走 Root 系统 CA（R1 §6.2.C.4） |
| **26 / 8.0（现状）** | **NotificationChannel 强制**；后台服务限制；`startForegroundService` 须 5 s 内 `startForeground`；**W^X 前夜**（私有目录 exec 从 29 才禁，所以 26 能用 `nativeLibraryDir`）；`java.util.Base64`、`Process` API 可用 | ✅ minSdk=26 | 保持；把「`mihomo` 在 API 26 真机能否跑」列入真机回归 |
| **28 / 9.0** | `FOREGROUND_SERVICE` 权限；明文 HTTP 默认禁止（我们 `network_security_config.xml` 只放行 127.0.0.1/localhost ✓） | ✅ | — |
| **29 / 10** | **禁止从应用可写目录 `execve`（W^X）** → 我们已把内核放 `jniLibs` + `extractNativeLibs=true` + `useLegacyPackaging=true`（`build.gradle.kts:78-86`），安装时解压到 `nativeLibraryDir/libmihomo.so` 再 exec ✓（R1 §2）；`setMetered`、`setHttpProxy(ProxyInfo)` 可用；分区存储；后台启动 Activity 限制 | ✅（免 Root 占位 TUN + exec） | 0.4.0 的 `Builder` 用 `setMetered(false)`/`setHttpProxy`；热更内核在**免 Root 仍然只能回落内置**（`filesDir` 不能 exec，见 `CoreUpdater` 注释） |
| **30 / 11** | 包可见性：查已安装应用需 `QUERY_ALL_PACKAGES` 或 `<queries>`（我们已声明 `QUERY_ALL_PACKAGES` + VpnService queries ✓ `AndroidManifest.xml:14-25`） | ✅ | 分应用列表（R1 P1-2）直接可用 |
| **31 / 12** | **Phantom Process Killer**（子进程 >32/高 CPU 被杀 → 我们 exec 的 mihomo 子进程是管辖对象，R-10）；**后台不能起前台服务**（`ForegroundServiceStartNotAllowedException`，C-27）；`PendingIntent` 必须 `FLAG_IMMUTABLE`（我们 ✓）；`android:exported` 必须显式（我们 ✓）；通知 trampoline 禁止 | 部分（`PendingIntent`/`exported` 已合规；FGS 后台启动被 `runCatching` 吞，C-27） | 远程 `start_core` 在 12+ 后台需先「忽略电池优化」或有前台 Activity；在诊断里写明 Phantom Process 限制（R-10） |
| **33 / 13** | `POST_NOTIFICATIONS` 运行时权限 | ✅ 已处理（`NotificationPermissionBanner` + `UpdateNotifier.notificationBlockedReason`） | 首次连接前/后引导授权；`UpdateNotifier` 的 `reason=notification_permission_denied` 已做 ✓ |
| **34 / 14** | **前台服务类型强制** + `FOREGROUND_SERVICE_SPECIAL_USE` 权限 + `<property PROPERTY_SPECIAL_USE_FGS_SUBTYPE>`（我们 ✓ `AndroidManifest.xml:151-165`）；**`registerReceiver` 须显式导出标志**（我们 `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` ✓ `MainActivity.kt:213-218`）；**系统 CA 搬到只读 APEX `/apex/com.android.conscrypt/cacerts`**（R1 §6.2.C.4） | ✅ 主路径；CA 挂载未做（R1 P1-5） | Root 模块 `post-fs-data.sh` 做 APEX tmpfs bind-mount |
| **35 / 15** | **强制 edge-to-edge**（我们 0 处 `WindowInsets/imePadding` → C-31）；`dataSync`/`mediaProcessing` 前台服务 6h 超时（**`specialUse` 不受限**，官方 timeout 文档）；**16 KB 页设备**上线（§7.3） | 部分（edge-to-edge 内容有 Scaffold insets，但**无 IME 处理**；16 KB 对齐 ✓） | 文本输入页 `imePadding()`；16 KB 模拟器回归 |
| **36 / 16** | 16 KB 设备成为主流旗舰交付形态；edge-to-edge 继续强制、不能 opt-out；后台/大屏自适应等持续收紧（以官方 behavior-changes 页为准，需在 API 36 模拟器过一遍） | 未验证 | 在 API 36 模拟器跑「连接→切网→息屏→断连→远程心跳」 |

**结论（给老沫的一句话）**：
- **不建议为了「最早一批」把 minSdk 直接拉到 21/23**——收益（2026 年 5.x/6.x 存量 <1%）远小于代价（3 类 API 重写 + armv7 内核 + 老内核实测 + 通知分支）。
- **务实目标：0.x 保持 `minSdk 26`**（Android 8.0+，覆盖 2017 年后所有还能打的机器，也匹配当前 `NotificationChannel`/`Base64`/`Process` 写法）；**「通吃老机」用一个单独的 `legacy` flavor 去做到 API 24 + `armeabi-v7a`**，共享同一份业务代码，只换上面 3 类兼容层 + armv7 内核（mihomo 有 armv7 资产）。
- 后续切 c-shared/JNI 时，用 NDK r28+ 自编并同时产出 `arm64-v8a` + `armeabi-v7a`。

### 7.2 全协议适配 + 多内核互通：`CoreAdapter` 抽象

**原则**：UI 与持久化只认一份**规范模型 `QingyuConfig`**；mihomo / sing-box / xray 都是可插拔的 `CoreAdapter`；**能力（`CoreCapabilities`）驱动 UI**，而不是 UI 写死假设当前是 mihomo。

**① 规范模型（从现有 `AppState`/`NodeItem` 提纯，不推倒重来）**

```kotlin
@Serializable data class QingyuConfig(
  val proxies: List<ProxyNode>,        // sealed：Ss / Ssr / Vmess / Vless / Trojan / Hysteria / Hysteria2 / Tuic / WireGuard / AnyTls / Snell / Mieru / Naive / Ssh / Tailscale / Http / Socks5 / Direct / Dns
  val groups: List<PolicyGroup>,       // select / url-test / fallback / load-balance / relay / ssid
  val rules: List<CanonicalRule>,      // DOMAIN / DOMAIN-SUFFIX / DOMAIN-KEYWORD / DOMAIN-REGEX / IP-CIDR(6) / GEOIP / GEOSITE / IP-ASN / DST-PORT / SRC-PORT / PROCESS-NAME / NETWORK / AND·OR·NOT / RULE-SET / MATCH
  val ruleSets: List<RuleSetRef>,      // url|file, behavior(domain/ipcidr/classical), format(yaml/text/mrs/srs), interval
  val dns: DnsConfig,                  // mode(fake-ip/redir-host), nameservers, fallback, policy, fakeIpFilter, respectRules
  val tun: TunConfig,                  // stack, mtu, autoRoute, strictRoute, dnsHijack, include/exclude, ipv6
  val extras: Extras                   // sniffer / dialer 链 / SCRIPTS(仅 loon) / 元数据
)
```

关键：**`ProxySpec` 用 per-protocol 字段**（R1 §4.2 字段丢失的根源就是 `NodeItem` 把所有协议压成 `host/sni/wsPath/pinSHA256…` 扁平字段，`grpc serviceName`、`ss plugin`、`xhttp-opts`、`reality fp` 无处安放）。

**② `CoreAdapter` 接口（只依赖 `CoreEngine` 已有能力 + 一个 `CoreControl`）**

```kotlin
interface CoreAdapter {
  val id: CoreId                       // MIHOMO / SING_BOX / XRAY
  val engine: CoreEngine               // start(state,tunFd) / stop() / isRunning() / queryTraffic()（已有）
  fun capabilities(): CoreCapabilities
  fun render(cfg: QingyuConfig, ctx: RenderContext): RenderResult        // 文本 + 资源文件 + LossReport（逐条丢了什么、为什么）
  suspend fun validate(res: RenderResult, ctx: RenderContext): ValidationReport  // mihomo -t / sing-box check / xray run -test
  fun control(): CoreControl?          // 控制器：ClashApi（mihomo / sing-box 兼容）或 xray gRPC
  fun patchLive(p: RuntimePatch): ControlOp?
  fun translate(rule: CanonicalRule): Translation<CoreRule>              // 支持/近似/不支持 + 原因
}

data class CoreCapabilities(
  val protocols: Set<ProtoKind>, val transports: Set<TransportKind>,
  val tls: TlsCaps, val ruleTypes: Set<String>, val ruleSetFormats: Set<String>,
  val fakeIp: Boolean, val sniffer: Boolean, val tun: Set<TunMode>,
  val clashApi: Boolean, val validateCmd: Boolean, val minAndroidApi: Int,
)
```

**③ 三内核语义映射表**（实现 `render` 时照此写；标「需核对」的以所锁内核版本文档为准）

| 概念 | mihomo（现主内核） | sing-box | xray-core |
| --- | --- | --- | --- |
| 配置格式 | YAML | JSON | JSON |
| 校验命令 | `mihomo -t -d <dir> -f config.yaml` | `sing-box check -c config.json -D <dir>` | `xray run -test -c config.json` |
| 规则集 | `rule-providers`：`yaml/text/mrs`，behavior `domain/ipcidr/classical` | `route.rule_set`：`source/local/remote`，格式 `srs`（二进制）/ JSON / 源文本 | 无 rule-set；靠 `geoip.dat`/`geosite.dat` + 规则列表（需核对） |
| 兜底规则 | `rules: - MATCH,<组>` | `route.final: <tag>` | `routing.rules` 最后一条无 matcher → `outboundTag` |
| Fake-IP | `dns.enhanced-mode: fake-ip` + `fake-ip-range` + `fake-ip-filter(-mode)` | `dns.servers[].type: fakeip`（旧）/ `dns.fakeip`（1.12+ 写法，需核对） | 原生无 fake-ip；靠 `sniffing` + 域名解析策略（需核对） |
| DNS 选路 | `nameserver` / `fallback` + `fallback-filter` / `nameserver-policy` / `respect-rules` | `dns.servers`（带 `detour`）+ `dns.rules`（`domain/geoip/rule_set` 匹配）+ `route.default_domain_resolver` | `dns.servers` + `hosts`（无等价 policy，语义有损） |
| 嗅探 | `sniffer`（TLS/HTTP/QUIC/`force-dns-mapping`/`parse-pure-ip`/`override-destination`） | `route.rules[].action: sniff`（`sniff_override_destination`） | 入站 `sniffing`（enabled/destOverride/domainsExcluded） |
| 代理链 | 出站 `dialer-proxy: <name>` | 出站 `detour: <tag>` | 出站 `proxySettings.tag` |
| 透明代理入站 | `tun:`（sing-tun/mips/gvisor）、`tproxy-port`、`redir-port`、`mixed-port` | `inbounds[].type: tun / tproxy / redirect / mixed / socks / http` | `dokodemo-door` + iptables（无内置 TUN 时；新版有 tun 入站，需核对） |
| 控制器 | `external-controller`（Clash REST：`/proxies`、`/connections`、`/traffic`、`/configs`、`/proxies/{n}/delay`） | `experimental.clash_api.external_controller`（**Clash API 兼容子集**，需逐端点核对） | 内置 gRPC `api`（HandlerService / StatsService）；**无 Clash REST** |
| 分应用 | `tun.include-package/exclude-package`、`include-android-user` | `inbounds[].include_package/exclude_package` | 无（靠 iptables owner/sock mark） |

**协议覆盖（全协议适配的分工）**：mihomo 本轮的出站清单已覆盖 19 种（R1 §4.1：`ss/ssr/vmess/vless/trojan/hysteria/hysteria2/tuic/wireguard/anytls/snell/mieru/naive/ssh/tailscale/http/socks5/direct/dns`）+ 传输 `ws/grpc/h2/http/xhttp` + TLS `reality/ech/shadow-tls/restls/jls`——**「全协议」这一项目前靠 mihomo 一个内核就能做到解析层全覆盖**；瓶颈不在内核，而在我们自己的 `UriParser`/`YamlExporter` 只做了 5 种（R1 §4.2-4.5）。所以顺序应是：**先把 `QingyuConfig` 的 `ProxySpec` 和 mihomo 渲染器补全到 mihomo 的全部能力（0.4/0.5）→ 再把同一份 `QingyuConfig` 渲染成 sing-box JSON（覆盖度 ~85%）→ xray 最后（覆盖度 ~50%，仅作「互通」出口）**。

**④ 落地顺序（不推倒重来）**
1. **模型提纯**：`NodeItem` 拆 `ProxySpec`（sealed）+ 迁就字段标 `ext`；`YamlExporter` 变 `MihomoAdapter.render`（行为不变，先跑通全部现有测试）。
2. **渲染器接口化**：`CoreAdapter` + `CoreCapabilities` + `LossReport`；`MihomoApiClient` 抽成 `ClashApi`（mihomo/sing-box 共用）。
3. **第二个内核**：`SingBoxAdapter`（JSON 输出 + `sing-box check` 校验 + `clash_api` 控制）；先只做「导出为 sing-box 订阅/配置」与「sing-box 内核可选」，UI 用 `CoreCapabilities` 灰掉不支持项。
4. **分发方式**：
   - **首选（0.x 就能做）**：单一 APK 只带 mihomo；「内核互通」先做到**配置双向无损**——`QingyuConfig` 可导出 mihomo YAML / sing-box JSON / Xray JSON，用户能在别的客户端导入；这已满足「内核互通」的大半价值且零体积代价。
   - **多内核进 APK**：`productFlavor`（`mihomo` / `singbox` / `xray` / `all`）各带各的二进制，共享 `:core-api` + `:app`；或 Root 模式下运行时下载内核（Root 不受 W^X 限制，`CoreUpdater` 已经这么做）。
   - **免 Root 运行时热更别的内核**：❌ 不要做——`filesDir` 不能 exec（Android 10+），下载的 `.so` 用 `System.load()` 也受 linker 命名空间/可写目录限制（必须先真机验证，别拍脑袋）。
5. **能力驱动 UI**：`CoreCapabilities` 决定协议菜单/规则类型/开关显隐；不支持的项**灰显 + 写明原因**（如「sing-box 不支持 `redir-port`」），不静默丢（R1 §5.2 的「给清晰不支持清单」）。

**⑤ 跨内核「混合」的边界**：mihomo `dialer-proxy` ↔ sing-box `detour` ↔ xray `proxySettings.tag` 只能在一个内核内部串；**没有**「mihomo 前置 + sing-box 出口」这种跨进程链的标准做法，不要承诺；`tailscale` 出站目前只有 mihomo 有。

### 7.3 Android 15/16 的 16 KB 页大小（`.so` / 可执行文件）— 实测结论与必做项

**官方事实**：
- Android 15 起 AOSP 支持 **16 KB 内存页**设备；含 NDK 原生库的 App 必须重编才能在这些设备上运行（<https://developer.android.google.cn/guide/practices/page-sizes>）。
- AGP **8.5.1+** 自动做 zip 的 16 KB 对齐（我们 AGP **8.7.3** ✓）；**NDK r28+** 默认 16 KB 对齐，NDK r27 及以下要加 `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`；**gomobile** 还要加 `CGO_LDFLAGS="-Wl,-z,max-page-size=16384"`（golang/go#68754、<https://danballard.com/2025/09/28/generating-android-16kb-page-size-libraries-from-go/>）。
- Google Play：**2025-11-01** 起面向 Android 15+ 的新应用/更新必须支持 16 KB；官方文档页（2026-12 抓取）写「**2027-02-01 起，不支持 16 KB 页大小的更新将无法发布**」（<https://developer.android.google.cn/guide/practices/page-sizes>、<https://android-developers.googleblog.com/2025/05/prepare-play-apps-for-devices-with-16kb-page-size.html>）。轻羽走 GitHub 直发不受 Play 卡，但**用户手里的 16 KB 新机（Pixel 8/9/10、部分 2025+ 旗舰）装不上/起不来**才是真问题。

**轻羽本轮实测结果（好消息）**：`mihomo-android-arm64-v8-v1.19.36.gz` 解压后 70,420,856 B ELF 的 4 段 `PT_LOAD` 的 `p_align` 全部是 **`0x4000`（16384 = 16 KB）**，`file` 显示 `for Android 34, built by NDK r29-beta1`。**当前内置内核在 16 KB 设备上 ELF 对齐是合规的。**

**仍需补的 4 件事**：
1. **CI 自检防回退**：`Fetch mihomo core` 步骤后加一段 Python/`readelf -lW` 断言 `PT_LOAD p_align >= 0x4000`（并打印），换内核版本时若退回 4 KB 直接 fail；再对 release APK 跑 `zipalign -c -P 16 -v 4 app-release.apk` 兜底（AGP 8.7 默认已对齐，加断言防配置被改）。
2. **`CoreUpdater` 下载的热更内核也要 16 KB 校验**：`installGzStream` 现在只校验 ELF 魔数 + 体积（`CoreUpdater.kt:325-334`），应加「解析 ELF program headers，所有 `PT_LOAD` 的 `p_align ∈ {0x4000, 0x10000}`（≥16 KB）」；不通过就拒绝安装并提示——否则在 16 KB 新机上热更完内核直接起不来（且现在**没有**这层校验）。
3. **16 KB 模拟器回归**：Android Studio SDK Manager 有 arm64「16 KB Page Size」系统镜像；跑「冷启动→连接（Root TUN + 免 Root）→热更内核→切网→息屏→远程心跳」。
4. **未来切 c-shared/JNI（R1 B 路线）时**：`libclash.so`/`libmihomo.so`（c-shared）同样必须 16 KB 对齐（`readelf -lW | grep LOAD` 看到 `2**14`），自编用 NDK r28+；若 gomobile，别忘 `CGO_LDFLAGS="-Wl,-z,max-page-size=16384"`。另外 `libmihomo.so` 是**动态链接的 PIE 可执行文件**（interpreter `/system/bin/linker64`），不是可 `dlopen` 的 `.so`——这是它现在只能 `execve` 而不能走 JNI 的原因，别被文件名骗了。

---

> 本文档只做体检与研究，**没有改动 `projects/qingyu/android/` 任何文件**。修复建议按 §5 的 0.3.7 / 0.4.0 / 0.5.x 顺序排即可。
