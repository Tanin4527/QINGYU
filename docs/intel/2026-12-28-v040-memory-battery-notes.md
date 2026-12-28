# 2026-12-28 v0.4.0 内核选型：mihomo c-shared vs 独立进程的内存 / GC / WakeLock / Doze 实证笔记

- 员工：muse-11（RES-34，座位 34）
- 范围：为 v0.4.0 内核选型收口两条路线——A) mihomo 以 Go `-buildmode=c-shared` 编成 `.so` 经 JNI 在 App 进程内运行；B) mihomo 以独立可执行进程运行（免 Root 时需伪装 `.so` 放 `nativeLibraryDir` 执行，或 Root 守护进程形态）。
- 证据原则：只引用公开官方文档与可核查的公开页面，链接均于 2026-12-28 实测 HTTP 200；**没有找到可比口径的安卓真机 PSS/RSS 对照基准**，因此本报告不编造「c-shared 省 X MB」之类数字，凡数字必标注来源与口径。未做真机验证。

## 结论先行

1. **内存大头不在进程形态，在配置**：规则 / GEO 数据 / 连接数决定 mihomo 常驻内存量级；c-shared 与独立进程的差额主要是「一份 Go runtime + 一份进程基线（ART、线程栈、fd 表）」的固定开销，与配置无关、相对小。选型应先砍配置内存（mrs 规则、memconservative GEO 加载），再谈进程形态。
2. **免 Root 路线选 c-shared**：Android 10+（targetSdk ≥ 29）禁止 `execve()` App 私有目录里的文件（W^X），独立进程只能把二进制伪装成 `.so` 塞 `jniLibs` 从 `nativeLibraryDir` 执行，属绕行且受打包/解压策略牵制；c-shared 走 `dlopen` 是官方允许路径，且与 `VpnService.detachFd()` 同进程传 fd 最顺。
3. **保活与进程形态基本无关，与前台服务 + Doze 豁免有关**：前台服务只保证不被内存回收杀、不保证 CPU 不睡；partial WakeLock 才保 CPU，且 Google 已把「息屏持锁 ≥2 小时、影响 >5% 会话」定为过度持锁门槛。正确姿势是前台服务常驻 + 不持常驻 WakeLock + 引导用户给电池优化豁免，靠入站流量/维护窗口自然唤醒。
4. **GC 必须显式封顶**：Go 默认 `GOGC=100`、`GOMEMLIMIT` 默认 effectively 无上限；安卓常驻场景应在 JNI 桥初始化时用 `debug.SetMemoryLimit` / `debug.SetGCPercent` 设软上限，避免堆只涨不缩被 LMKD 当大户杀。

## 1. 内存：实证数据与口径

### 1.1 公开数字（注意口径，勿直接当安卓数据）

- 第三方 mihomo 内存专题页汇总的桌面端（Clash Verge Rev）截图中，核心内存读数出现过 74.2 MB、106 MB、223 MB 三个值，并明确指出三者订阅、规则数、连接数都不同、不可用来比较内核版本优劣，只能说明「同一内核在桌面从几十 MB 到两百多 MB 都属常见区间」。该读数来自 mihomo external-controller 的 `/memory` 接口 `inuse` 字段（Go runtime 向系统申请且仍在用的内存），与任务管理器看到的进程 RSS 不是同一口径。证据：https://mihomo.my/en/library/memory-footprint/ （第三方整理，非官方、非安卓数据，仅作量级与口径参考）
- 该页归纳的内存构成（与官方配置项可交叉核对）：规则（尤其 GEOSITE 分类与大型 rule-provider）与 GEO 数据是启动期固定大头；连接数（每连接收发缓冲）、DNS 缓存、TUN 栈（gvisor/mixed 在用户态维护连接状态，内存紧张时可试 system 栈）随使用涨落。
- mihomo 官方示例配置中 rule-provider 已普遍采用 `format: mrs` 二进制规则集（domain / ipcidr 两种 behavior），这是官方推荐的省内存规则形态。证据：https://wiki.metacubex.one/en/example/conf/

### 1.2 c-shared vs 独立进程的内存差（结构分析，非实测）

| 维度 | A) c-shared 同进程 | B) 独立进程 |
|---|---|---|
| Go runtime / 堆 | 一份，与 ART 堆同进程共存，PSS 合并计入 App | 一份，在子进程；App 本体 PSS 小，但整机总 PSS 多一份进程基线 |
| 进程基线 | 无额外基线（复用 VpnService 进程） | 多一份：线程栈、fd 表、页表、libc/链接器映射；量级为固定小额，与配置无关 |
| UI 内存回收 | UI 与核心同进程时，UI 的图片/列表缓存与核心堆叠加，LMKD 视角是一个大进程；可用独立 `:core` 进程承载 c-shared 把 UI 剥离 | 天然隔离，UI 被杀不影响核心 |
| 崩溃半径 | Go panic / native 崩溃带走整个宿主进程（含 VpnService） | 核心崩溃不带走 UI，可由守护逻辑拉起 |
| 内存封顶手段 | `debug.SetMemoryLimit` 在桥初始化时调用，与宿主共生 | 环境变量 `GOMEMLIMIT` / `GOGC` 启动时注入，更直观 |
| 免 Root 可行性 | `dlopen` 加载 `.so`，官方允许 | 须伪装 `.so` 放 `nativeLibraryDir` 才能 exec（见 §3），打包与 `useLegacyPackaging` 牵制多 |

要点：两条路线的**核心堆本身相同**（同一份 mihomo 代码、同一配置），差额只有进程基线与隔离性。任何声称某形态「省一半内存」的说法，在没有同配置、同连接数、同口径（PSS vs `inuse` vs RSS）对照前都不可信——本报告未找到这样的公开对照。

### 1.3 轻羽落地建议（适配建议，非上游原文）

- 配置侧先行：rule-provider 全量 mrs 化；GEO 加载保持 memconservative 取向；TUN 栈在低内存设备提供 system 栈选项。
- 进程侧：c-shared 放在独立 `:core` 进程（VpnService 所在进程），UI 主进程可被系统回收而不影响隧道；这同时拿到 B 路线的主要隔离收益，又避开 exec 绕行。
- 观测侧：联调时同时采三口径——`/memory` 的 `inuse`、`dumpsys meminfo` 的 PSS、`/proc/<pid>/status` 的 VmRSS，并注明配置（规则条数、GEO 数据版本、连接数），否则数字不可比。

## 2. GC：Go runtime 官方口径

- `GOGC` 设定 GC 目标百分比，默认 `GOGC=100`（新分配 / 上次回收后存活量达到该百分比触发回收）；`GOGC=off` 完全关 GC，运行时可用 `runtime/debug.SetGCPercent` 调整。
- `GOMEMLIMIT` 设定 runtime 软内存上限，包含 Go 堆与 runtime 管理的其它内存，不含二进制映射、其它语言管理的内存与 OS 代持内存；默认 `math.MaxInt64` 即 effectively 无上限，运行时可用 `runtime/debug.SetMemoryLimit` 调整。证据：https://pkg.go.dev/runtime
- 安卓常驻避坑：默认无上限意味着堆峰值（大配置加载、规则编译、连接突发）后不主动缩，PSS 长期停在高位，LMKD 压力下更易被选为回收对象。建议桥初始化时设一个与设备内存档位挂钩的软上限，并保留配置热重载后主动 `debug.FreeOSMemory` 的开关位（是否常开需真机测 CPU 代价，本报告未验证）。
- 注意软上限只管 Go runtime 自身：同进程的 ART 堆、native 缓冲、sing-tun/gvisor 的用户态缓冲不在其内，封顶值要给宿主留余量，不能按整机预算填满。

## 3. 独立进程的免 Root 执行约束（W^X）

- Android 10 起，targetSdk ≥ 29 的非特权 App 不能 `execve()` 其私有目录（app home）内的文件，属 W^X 违规；官方要求只运行 APK 内嵌的二进制代码。`dlopen()` 加载共享库不受此限。证据：https://developer.android.com/about/versions/10/behavior-changes-all （「Removed execute permission for app home directory」一节）
- 因此 B 路线在免 Root 下的唯一常规落点是把可执行文件命名为 `lib*.so` 放进 `jniLibs/<abi>/`，由系统解压到 `nativeLibraryDir` 后执行；这带来额外牵制：ABI 目录规范、压缩/解压策略（`useLegacyPackaging` 等）、以及二进制解释器/链接方式必须与 bionic 兼容。Root 守护进程形态不受此限，但那是另一条产品路线（见蓝图 §2 的 TPROXY 方案）。
- c-shared 路线无此问题：`.so` 本就是 JNI 库的正常形态。

## 4. WakeLock 与前台服务：官方口径

- 前台服务是生命周期 API，表示 App 在做用户可感知的工作、不应为回收内存被杀；但它**不自动阻止息屏后 CPU 睡眠**。partial WakeLock 才是让 CPU 在息屏时继续运行的机制，且官方建议仅在前台服务期间、确有 CPU 活动时才配合持有，已有保活 API 在工作时不要再手动持锁。证据：https://developer.android.com/blog/posts/battery-technical-quality-enforcement-is-here-how-to-optimize-common-wake-lock-use-cases
- Google Play 自 2026-03-01 起对过度 partial WakeLock 做技术质量处置：非豁免持锁在息屏时平均 ≥2 小时、且影响过去 28 天 >5% 用户会话，即属过度（音频播放、定位、用户发起的数据传输等系统持锁有豁免）。证据同上。
- 对代理类 App 的推论：**常驻 partial WakeLock 是反模式**——既耗电又踩质量门槛。隧道转发本身是事件驱动（fd 可读/ socket 入站唤醒），不需要 CPU 空转保活；需要防的是进程被杀与网络被 Doze 延迟，分别靠前台服务与电池优化豁免解决。

## 5. Doze 与保活

- Doze：设备拔电、静止、息屏一段时间后进入 Doze，系统尽量保持睡眠，周期性短暂恢复（maintenance window）让 App 同步与系统处理待办；App Standby 则对久未使用的 App 在拔电时禁用网络、挂起同步与任务。证据：https://developer.android.com/about/versions/marshmallow/android-6.0-changes.html
- VpnService 官方口径：系统在后台启动 VPN 时（Android 8.0+）给 App 短暂临时白名单，App 必须随后提升为前台，否则系统会关停它；always-on VPN 可让系统在重启/升级后持久恢复 VPN。证据：https://developer.android.com/reference/android/net/VpnService
- 避坑清单（适配建议）：
  1. VpnService 必须 `startForeground` 并保持常驻通知，通知被用户关停会降低进程优先级；
  2. 引导用户把 App 设为电池优化「无限制」/ 加入 Doze 白名单（`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 需有明确用户可见理由），这是免 Root 保活的正道，不要用 WakeLock 硬扛 Doze；
  3. 支持 always-on VPN（不 opt-out），进程被杀后系统可拉起；
  4. 订阅更新、规则刷新等周期任务走 WorkManager 并接受维护窗口延迟，不要自建定时器轮询唤醒；
  5. 国产 OEM 的额外后台查杀不在 AOSP 契约内，需在设置引导页逐厂商给指引（自启动、无限制电池、最近任务锁定），本报告未逐厂商实测。

## 6. 未核实事项

1. 无安卓真机对照数据：c-shared 同进程 / `:core` 独立进程 / 独立可执行进程三形态在同配置下的 PSS 差额未实测，§1.2 为结构分析。
2. `SetMemoryLimit` 具体取值与 `FreeOSMemory` 频率对吞吐/延迟/耗电的影响未测，需 v0.4.0 联调时以连接数、规则量分档实测。
3. mihomo `/memory` 的 `inuse` 与 PSS 的换算关系随配置而变，本报告未建立换算系数，联调记录必须三口径同采。
4. OEM（HyperOS / ColorOS / OriginOS 等）后台查杀对前台服务 VPN 的实际影响未逐厂商验证，§5 清单为通用建议。
5. 本报告未做真机界面与功耗验证；耗电结论均引官方文档口径，非实测毫安时数据。
