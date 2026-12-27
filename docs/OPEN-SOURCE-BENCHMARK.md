# 轻羽 · 对标开源安卓代理客户端深度体检（协议 / 内核 / 系统能力 / Root 模式）

> 审计对象：`projects/qingyu/android/`（HEAD `dc27a1a`，`versionName 0.3.6` / `versionCode 14`，`minSdk 26` / `targetSdk 35`，仅 `arm64-v8a`，Kotlin + Compose，内核 `MetaCubeX/mihomo v1.19.36`）
> 审计日期：2026-12-27 · **只读审计，没有改 `projects/qingyu/android/` 里任何一行代码**
> 对标对象：FlClash、ClashMetaForAndroid（CMFA）、sing-box for Android（SFA）、NekoBoxForAndroid、v2rayNG、Box for Root（taamarin/CHIZI-0618 `box_for_magisk`），以及 Sub-Store / subconverter 跨生态转换。

---

## 0. 一句话结论（给老沫看的白话版）

轻羽现在 **能连、能跑真 mihomo、Root 模式能真的接管全机流量（直开 `/dev/tun`）**，但在「像成熟 App 那样」还差三块硬骨头：

1. **免 Root 现在其实是「半成品」**：它只建了一个**没有路由的空 TUN**（`QingyuVpnService.establishPlaceholderTun()`），系统流量根本没进 mihomo；只有手工把 App 的代理设成 `127.0.0.1:7890` 才能走。成熟 App（FlClash / CMFA / SFA / NekoBox / v2rayNG）的做法都是：**系统给 `VpnService.Builder.establish()` 一个 `tun` 文件描述符（fd），再通过 JNI（cgo / gomobile）把这个 fd 交给内核里的 `sing_tun`**，内核不再自己去开 `/dev/tun`，也就不需要读 `/data/system/packages.xml`，所以**免 Root 也能全机 VPN**。
2. **协议解析器只做了「热门 5 种」，比 mihomo 内核自己的本事少了十几类**：`UriParser.parseLine()` 实际只认 `vmess / vless / trojan / ss / hysteria2(hy2)`；`ssr / tuic / anytls / hysteria v1 / wireguard / snell / mieru / naive / ssh / socks5 / http` 等在「URI 导入 / 节点列表」里会被跳过或导出成缺胳膊少腿的 YAML；另外发现 3 个实打实的转换 bug（Loon 的 `Hysteria` v1 被错写成 `hysteria2`、gRPC 的 `serviceName` 丢、`ss://` 的 `plugin` 参数丢）。
3. **Root 模式只有「直开 TUN」一条腿**：TPROXY / REDIRECT / Hybrid / 分应用 uid / 防环 mark / Android 14+ 系统 CA 自动挂载 / 标准 Magisk·KernelSU 模块，都还没有（`RootManager.kt` 里的 TPROXY / CA 只是「计划文本」，不执行）。另外 5 种运行模式（TUN-VpnService、TUN-Root、Mixed、REDIRECT、TPROXY、Hybrid `TUN+auto-redirect`）还没有**运行时能力探针**和**失败自动回退 TUN**。

一句话给 0.4.0 定方向：**先补「免 Root fd 真 VPN」+「能力探针/配置预检/自动回退」+「Root 模式真正落地 + 标准模块」三件大事，再补协议和系统小件。**

---

## 1. 先看懂几个词（大白话，后面表格都在用）

| 词 | 白话解释 |
| --- | --- |
| **mihomo** | 轻羽用的代理内核（原 Clash.Meta）。它是一个独立的 Go 程序，读 `config.yaml`，按规则把流量分给不同节点。 |
| **TUN** | 系统里多出来的一张「虚拟网卡」。App 把流量送进这张网卡，内核从网卡里读出来，再去转发。 |
| **VpnService** | 安卓给「免 Root 建 TUN」的唯一合法入口。系统弹窗用户同意后，App 才能调 `Builder.establish()` 拿到 `tun` 的文件描述符（一个整数 **fd**）。 |
| **fd（文件描述符）** | 可以理解成「这张网卡的取号单」。谁拿着这个号码，谁就能读写这张网卡。**fd 只在同一个进程里有意义**，要把号码交给别的进程/别的语言（Go）必须走 JNI 或继承 fd。 |
| **`/dev/tun`** | 安卓内核的 TUN 设备节点。**只有 root（或系统权限）** 才能自己打开它建网卡。这就是「Root 模式直开 `/dev/tun`」的原理。 |
| **`/data/system/packages.xml`** | 系统记录「哪个 App 是哪个 UID」的文件，只有 root 能读。mihomo 在安卓上想做「按 App 分流（include-package / exclude-package）」时要读它；**免 Root 读不到就会报 `permission denied` 直接启动失败**。 |
| **Mixed 端口** | mihomo 的 `mixed-port: 7890`，同时是 HTTP 代理和 SOCKS5 代理。**只有主动把 App 代理设成 `127.0.0.1:7890` 的软件**才会走它；不接管系统流量。 |
| **REDIRECT** | iptables 的「改收件地址」：把 TCP 连接改写目的地到本机端口。**只能 TCP，不能 UDP**；不需要策略路由。 |
| **TPROXY** | iptables 的「原样转交」：不改目的地，靠 `fwmark` + `ip rule` + `ip route ... local` 把包交给本机监听 `tproxy-port` 的套接字。**TCP + UDP 都行**，但要内核有 `xt_TPROXY`、要有策略路由、规则更复杂。 |
| **Hybrid（`TUN + auto-redirect`）** | mihomo 自己的 `tun.auto-redirect: true`：TUN 照建，同时自动装 iptables/nftables 规则让 TCP 走重定向（更快），UDP 走 TUN。安卓上 mihomo 的实现只支持本地 IPv4（官网页）。 |
| **geoip / geosite / `.mrs`** | 规则里写 `GEOIP,CN`、`GEOSITE,cn` 需要的数据库；`.mrs` 是 mihomo 的二进制规则集格式（只支持 domain / ipcidr 两类）。 |
| **MITM / 系统 CA** | 解密 HTTPS 需要把轻羽自己的证书装进系统信任库。Android 14+ 系统证书搬进了只读的 `/apex/com.android.conscrypt/cacerts`，必须 root + 开机早期 `bind-mount` 覆盖才对所有 App 生效。 |

---

## 2. 成熟 App 的真实架构对照（带实测数据和来源）

| 项目 | UI / 语言 | 内核怎么装进来 | 免 Root TUN 怎么做 | 主要系统能力 | 平台包大小（实测，2026-12-27） |
| --- | --- | --- | --- | --- | --- |
| **FlClash**（`concord-net/FlClash`，原 `chen08209/FlClash`） | Flutter | 历史版本：mihomo 用 Go `cgo`/JNI 编成 `libcore.so`/`libclash.so`；**现主线 v0.9.x**：Rust 内核 `Concord`（`libconcord.so`），JNI 只有 5 个入口 `openSession / sendFrame / closeSession / setPlatformHost / adoptFd` | `VpnService.Builder.establish()?.detachFd()` → `Core.startTun(fd=…)`（JNI），内核里 `sing_tun.New(Tun{ FileDescriptor: fd, AutoRoute:false, AutoDetectInterface:false })`，本地 socket 用 `VpnService.protect(fd)` 回调防环 | 按 ABI 分包（arm64 / armv7 / x86_64）、`setHttpProxy`（Android 10+）、`allowBypass`、`setMetered(false)`、`setUnderlyingNetworks`、分应用 `configureAccessControl`、Always-on VPN 回调、独立网络观察模块 | `FlClash-0.9.7-android-arm64.apk` **49.9 MB**（另 armv7 47.5 MB、x86_64 51.9 MB） |
| **ClashMetaForAndroid（CMFA）**（`MetaCubeX/ClashMetaForAndroid`） | Kotlin，经典 View | `core/` 是 CMFA 自带的 Go `android-real` 分支（`Clash.Meta` 的 Android 合并分支），`core/src/main/cpp/main.c` 做 JNI → `libclash.h` 的 `startTun(fd, stack, gateway, portal, dns, cb)` | `TunService.kt`：`addAddress(172.19.0.1/30)`、`addRoute("0.0.0.0",0)`（或绕过局域网段）、`addDnsServer`、`setMtu(9000)`、`setBlocking(false)`、`setMetered(false)`、`allowBypass()`、Android 10+ 可选 `setHttpProxy(127.0.0.1:mixed)`，最后 `establish()?.detachFd()` 交 JNI | 三档分应用（全部 / 仅允许选中 `addAllowedApplication` / 排除选中 `addDisallowedApplication`）、TUN 栈可选 `system/gvisor/mixed/mips`、`dnsHijacking` 开关、`bypassPrivateNetwork`、`allowIpv6`、`systemProxy`、外部 Intent 控开关 + 磁贴、内置 geo 文件启动时释放到工作目录、可导入 `.metadb/.dat/.mmdb` | `cmfa-2.11.39-meta-arm64-v8a-release.apk` **50.1 MB**（universal 131.6 MB） |
| **sing-box for Android（SFA）**（`SagerNet/sing-box-for-android`） | Kotlin | `libbox` 用 **gomobile** 编成 `.aar`（多 ABI `.so`） | `VPNService.kt` 实现 `openTun(TunOptions)`：按内核给的地址/路由/DNS 配 `Builder`，分应用 `addAllowedApplication/addDisallowedApplication`，`autoDetectInterfaceControl(fd)` 回调 `protect(fd)` | **`bg/TileService.kt` 快捷磁贴**（锁屏用 `unlockAndRun`）、`ProxyService`（纯代理模式）、`DefaultNetworkMonitor` 监听网卡变化、`findConnectionOwner`（API 29+ `ConnectivityManager.getConnectionOwnerUid`）、`ServiceNotification` 通知、`CommandServer/Client` IPC、root helper `IRootService` | 以 F-Droid 分发，仓库没有 GitHub Release 资产（`releases/latest` 404） |
| **NekoBoxForAndroid**（`MatsuriDayo/NekoBoxForAndroid`） | Kotlin | `libcore` = gomobile `.aar`（内置 sing-box，单 `:bg` 进程） | `VpnService.startVpn()`：`172.19.0.1/30` + 可选 IPv6 `fdfe:dcba:9876::1/126`、`addRoute`、`setDnsServer`、`setMetered`、`setHttpProxy(127.0.0.1:mixed)`、**`setUnderlyingNetworks`**、`addAllowedApplication/addDisallowedApplication` | 服务拆分到 `:bg` 独立进程（UI 死了隧道不死）、`TileService`、`BootReceiver`、前台服务类型 `systemExempted`、`DefaultNetworkListener` 跟随底层网络 | 不提供 GitHub Release 资产 |
| **v2rayNG**（`2dust/v2rayNG`） | Kotlin | `libv2ray` gomobile；TUN 流量靠 **tun2socks**（hev `TProxyService` 或 `Tun2SocksService`）转成 SOCKS 再给 Xray | `CoreVpnService`/`V2RayVpnService`：`Builder` 地址/路由/DNS/MTU → `establish()` → 启动 tun2socks；Core 进程回调 `vpnProtect(fd)`、`setUnderlyingNetworks()` | **`QSTileService` 快捷磁贴**（下拉面板开关，显示当前节点名）、分应用白名单/黑名单、`ConnectivityManager.requestNetwork` 跟随默认网络、`setHttpProxy`、`setMetered(false)` | `v2rayNG_2.3.15-fdroid_arm64-v8a.apk` **32.5 MB** |
| **Box for Root**（`taamarin/box_for_magisk`，早期也见 `CHIZI-0618/box_for_magisk`） | Shell 模块（无 UI） | 模块里自带 mihomo / sing-box / xray / v2fly / hysteria 可执行文件（`/data/adb/box/bin`） | 不走 VpnService（**VPN 槽位留空**）；靠 iptables `REDIRECT` / `TPROXY` / `mixed`（TCP REDIRECT + UDP TUN）/ `tun` 四种 `network_mode` | 标准 Magisk/KernelSU/APatch 模块；`package.list.cfg`/`gid.list.cfg`/`ap.list.cfg` 黑白名单；`box.iptables` 多链（`BOX_EXTERNAL`/`BOX_LOCAL`）；专用 box 用户/组防环；`fwmark` + `ip rule` + `ip route local`；`crontab` 定时更 geo/订阅；`/data/adb/box/run` 日志；`box.service start/stop/restart/status`；`manual` 手动模式；`uninstall.sh` | 模块 ZIP，无 APK |
| **轻羽（现在，0.3.6）** | Kotlin + Compose | CI 下载官方 `mihomo-android-arm64-v8-*.gz`（24.0 MB）解压成 68 MB `libmihomo.so` 放进 APK `jniLibs/arm64-v8a`（`useLegacyPackaging=true` + `extractNativeLibs=true`），**以独立可执行文件方式 exec**（不经 JNI） | **占位 TUN**：`establishPlaceholderTun()` 只 `addAddress("172.19.0.1", 30)` + `addDisallowedApplication`（5 个写死包名），**无路由、无 DNS、不接管流量** | Root 模式：`su -c sh run.sh` 直开 `/dev/tun`（`tun.enable/stack: mixed/auto-route/dns-hijack/exclude-package 含自身`）；远程诊断前台服务 + Root `service.d` 守护；4 套图标 alias；深链 `qingyu://` | 0.2.1 发布包 25.98 MB（约 26 MB，含 68 MB 内核压缩后）；仅 arm64 |

**证据链接（本节）**

- FlClash 架构说明：<https://github.com/chen08209/FlClash/blob/main/.agents/architecture.md>（JNI 五入口、`concord_adopt_fd`）；FlClash `VpnService.kt` 镜像：<https://files.bujidao.org/d/FlClash/FlClash/android/service/src/main/java/com/follow/clash/service/VpnService.kt>（`establish()?.detachFd()` → `Core.startTun(fd=…)`）；旧版 Go 内核 `Tun{FileDescriptor: fd, AutoRoute:false, AutoDetectInterface:false}`：<https://opendeep.wiki/chen08209/FlClash/core-engine/tun-and-system-proxy>
- FlClash 发布资产：`gh api repos/concord-net/FlClash/releases/latest`（v0.9.7）
- CMFA `Bridge.kt`：<https://files.bujidao.org/d/ClashMetaForAndroid/ClashMetaForAndroid/core/src/main/java/com/github/kr328/clash/core/bridge/Bridge.kt>；`TunService.kt`：<https://raw.githubusercontent.com/MetaCubeX/ClashMetaForAndroid/main/service/src/main/java/com/github/kr328/clash/service/TunService.kt>；`main.c`：<https://files.bujidao.org/d/ClashMetaForAndroid/ClashMetaForAndroid/core/src/main/cpp/main.c>；DeepWiki 隧道实现：<https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/3.4-tunnel-implementation>；README（`android-real` 分支）：<https://github.com/metacubex/clashmetaforandroid>；设置/分应用：<https://deepwiki.com/MetaCubeX/ClashMetaForAndroid/5.2-settings>；发布资产：`gh api repos/MetaCubeX/ClashMetaForAndroid/releases/latest`（v2.11.39）
- SFA 服务与 TUN：<https://deepwiki.com/SagerNet/sing-box-for-android/2.2-vpn-and-proxy-services>；磁贴：<https://deepwiki.com/SagerNet/sing-box-for-android/1.1-navigation-and-app-shell>；官方功能表：<https://sing-box.sagernet.org/en/docs/clients/android/features/>
- NekoBox `VpnService.kt`：<https://github.com/matsuridayo/nekoboxforandroid/blob/main/app/src/main/java/io/nekohasekai/sagernet/bg/VpnService.kt>；服务架构：<https://deepwiki.com/MatsuriDayo/NekoBoxForAndroid/5-service-architecture>
- v2rayNG `V2RayVpnService.kt`：<https://github.com/2dust/v2rayNG/blob/e42cc3a6/V2rayNG/app/src/main/java/com/v2ray/ang/service/V2RayVpnService.kt>；`QSTileService`：<https://deepwiki.com/2dust/v2rayNG/8.5-system-integrations:-tiles-widgets-shortcuts-and-tasker>；发布资产：`gh api repos/2dust/v2rayNG/releases/latest`（2.3.15）
- Box for Root README：<https://github.com/taamarin/box_for_magisk>；`box.iptables`：<https://github.com/taamarin/box_for_magisk/blob/b514bbb5b016534f7b0f53bece913d9e9f1c030c/box/scripts/box.iptables>；`customize.sh`：<https://github.com/taamarin/box_for_magisk/blob/master/customize.sh>；`box_service.sh`：<https://github.com/taamarin/box_for_magisk/blob/master/box_service.sh>；DeepWiki：<https://deepwiki.com/taamarin/box_for_magisk>
- mihomo 资产大小：`gh api repos/MetaCubeX/mihomo/releases/tags/v1.19.36`（`mihomo-android-arm64-v8-v1.19.36.gz` 24,044,862 字节；另有 armv7 / amd64 / 386）

---

## 3. 最关键的差距：免 Root 真 VPN 的正确做法（把 `tun fd` 交给内核）

### 3.1 为什么轻羽免 Root 现在接管不了流量（真实代码证据）

- `core/vpn/QingyuVpnService.kt` 第 252–268 行 `establishPlaceholderTun()`：
  - 只 `setSession` / `setMtu(1500)` / `addAddress("172.19.0.1", 30)` / `addDisallowedApplication(packageName)` / 按 5 个写死包名 `addDisallowedApplication`；
  - **没有 `addRoute("0.0.0.0", 0)`、没有 `addDnsServer(...)`、没有 IPv6 地址、没有 `setHttpProxy`、没有 `setMetered`、没有 `setUnderlyingNetworks`**；
  - `builder.establish()` 拿到的 `pfd` 虽然传给了 `MihomoEngine.start(state, pfd?.fd)`，但 `MihomoEngine` 根本没使用 `tunFd` 参数（只在接口签名里）。
- `core/engine/MihomoEngine.kt` 第 648 行注释直接写明：「免 Root：不启用 tun……本机 HTTP/SOCKS5 混合代理监听 127.0.0.1:7890」。
- 所以：**免 Root 模式下，系统里的 App 流量不会进 mihomo**。只有手动在自己的软件里填 HTTP/SOCKS5 代理 `127.0.0.1:7890` 才有效。
- 为什么当初不让 mihomo 自己开 TUN：官方 `mihomo-android-arm64-v8` 二进制在非 Root 下启动 TUN 会去读 `/data/system/packages.xml`，报 `build android rules: read packages list: ... permission denied`（社区 fork `mihomet/core` README 原文；sing-box 同类报错见 <https://github.com/SagerNet/sing-box/issues/1848>、<https://github.com/SagerNet/sing-box/issues/4771>）。**这个判断是对的，但解决办法不是「不接管」，而是「把 fd 交给内核」。**

### 3.2 成熟项目的共同套路（三句话）

1. **App 层用 `VpnService.Builder` 配好地址/路由/DNS/分应用**（路由、分应用由 Android 自己实现，不需要读 `packages.xml`）。
2. **`establish()?.detachFd()` 拿到裸 fd**，通过 **JNI** 交给**跑在同一进程里的内核库**（mihomo 的 `libclash.so`（c-shared）或 sing-box 的 `libbox`（gomobile））。
3. **内核侧用 `sing_tun` 的 `FileDescriptor` 模式**：`tun.enable` + `file-descriptor: <fd>`，并且 **`auto-route: false`、`auto-detect-interface: false`**（路由已经由 App 的 `Builder` 做了）；内核要出网时通过回调 `VpnService.protect(fd)` 保护自己的 socket，防止自己绕回 TUN 形成死循环。

### 3.3 五条技术路线对比（给 0.4.0 选型用）

| 路线 | 做法 | 免 Root 可用？ | 工作量 | 优点 | 风险 / 缺点 | 结论 |
| --- | --- | --- | --- | --- | --- | --- |
| **A. 现状：官方二进制 + 占位 TUN + 7890** | 现在这样 | 只算「本机端口代理」 | 0 | 简单、Root 模式已能用 | **不接管系统流量**；用户以为是 VPN 其实不是 | 保留作为「纯代理模式」，不能再叫 VPN |
| **B. mihomo 作为 c-shared 库走 JNI（CMFA 同款）** | 用 CMFA `android-real` 分支或 `oviron/libmihomo-android` AAR（`libclash.so` + `libmihomo-jni.so` + Kotlin `Clash`），`Clash.quickSetup()` → `Clash.startTUN(fd, cb, device, stack, address, dns, mtu)` | ✅ **可以** | 中（CI 要编 c-shared，或直接用现成 AAR；`Clash` 不自动 load，可运行时切换内核目录） | **继续用 mihomo，YAML/Loon 转换/规则/控制器/远程中控全都保留**；`Clash.setEventListener` 有推送；`memory-limit-mb` 可设 Go 软内存上限 | AAR 体积大（libclash.so 约 40 MB/ABI，16 KB page 对齐）；需要 `TunInterface.protect` 回调；热更「换内核」要换 .so（不再是从 `filesDir` exec 可执行文件） | **推荐，0.4.0 主线** |
| **C. 换 sing-box 内核（SFA/NekoBox 同款 libbox）** | gomobile `libbox.aar` | ✅ 可以 | 大（规则/配置/控制器/转换全部重写） | 原生 fd 支持、`auto_redirect` 安卓支持好 | 丢掉 mihomo YAML 与规则生态、等于重做内核层 | 不做 |
| **D. 给官方 mihomo 打补丁（`mihomet/core` 的 non-root patch）** | fork mihomo，`include-package/exclude-package` 为空时跳过读 `packages.xml`，仍然自己开 `/dev/tun` + 自己写路由 | ⚠️ 理论可行但 **不建议**：非 Root 进程打不开 `/dev/tun`，且 Android 路由表只有 VpnService 给的 fd 才能写 | 中 | 改一行判断 | 绕过不了内核权限；Android 10+ 私有目录不能 exec；升级内核要维护 fork | 不采用 |
| **E. 官方 mihomo 可执行文件 + `tun.file-descriptor: <fd>`** | v1.19.35+ 的 `tun.file-descriptor` 字段（`listener/config/tun.go` 有 `FileDescriptor int \`yaml:"file-descriptor"\``） | ❌ 不可靠 | 低 | 看似不用 JNI | **fd 是进程私有资源**：`ProcessBuilder` 启动子进程时不保证继承这个 fd（Android 默认 close-on-exec），子进程里的「同一个数字」指向的是别的东西 | 不采用 |

> 补充：FlClash 新主线已把内核换成 Rust `Concord`，但套路完全一样（`adoptFd` + `PlatformHost(protect/resolveUid/resolvePackage)`）；CMFA 用 `android-real` 分支对 mihomo 做 JNI；`oviron/libmihomo-android` 则是把 CMFA 那套抽成可直接 `implementation` 的 AAR，并提供 `Clash.quickSetup(initParams = {"home-dir": …, "memory-limit-mb": …})`、`Clash.startTUN(fd, cb, device, stack, address, dns, mtu)`、`Clash.setEventListener`。详见 <https://github.com/oviron/libmihomo-android>。
>
> 走 B 路线后，**「内核热更」要改设计**：不再下载可执行文件到 `filesDir/mihomo/core/mihomo` 去 exec，而是下载 AAR/`.so` 到版本目录、`System.load` 新目录并 `quickSetup`；同时保留「内置 .so 兜底」。内核校验从「ELF 魔数 + 体积」升级为「ELF + ABI（`bridgeABI()`）+ SHA-256 + 可选签名」。

### 3.4 免 Root 真 VPN 落地清单（B 路线，给 0.4.0 照做）

- `QingyuVpnService`：
  - `Builder`：`addAddress("172.19.0.1", 30)`；`allowIpv6` 时 `addAddress("fdfe:dcba:9876::1", 126)`；
  - 路由：`bypassPrivateNetwork` 时逐条 `addRoute(私有网段)`（参考 CMFA `bypass_private_route`），否则 `addRoute("0.0.0.0", 0)`（+ `addRoute("::", 0)`）；
  - DNS：`addDnsServer("172.19.0.2")`（TUN 内虚拟 DNS，mihomo 里 `dns.enable: true` + 可选 `dns-hijack: any:53`）并在路由里 `addRoute("172.19.0.2", 32)`；
  - 分应用：`AccessControlMode` 三档（全部 / 仅选中 `addAllowedApplication` / 排除选中 `addDisallowedApplication`），**永远排除轻羽自己**；
  - `setMtu(9000)`（mihomo 默认推荐，避免小包开销）、`setBlocking(false)`、`setMetered(false)`（API 29+）、`setConfigureIntent(PendingIntent 打开主界面)`、`allowBypass()`（可选）、Android 10+ 可选 `setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", 7890, bypassDomains))`（让不支持 TUN 的 App 也走代理）；
  - `setUnderlyingNetworks(...)`：默认 `null` 让系统自动跟随，网络切换时更新；
  - `establish()?.detachFd()` 后**不要再自己关这个 fd**（所有权交给内核），失败时才 `ParcelFileDescriptor.adoptFd(fd).close()`。
- 内核（mihomo 库）：`tun` 配置由库内 `startTUN` 参数给（`address / dns / stack / mtu`），配置 YAML 里 `tun.enable` 交给库；`dns.enable: true` + `enhanced-mode: fake-ip`；`auto-route`/`auto-detect-interface` 由库关闭（flclash 的 `Tun{ AutoRoute:false, AutoDetectInterface:false }`）。
- 回调 `protect(fd)`：必须实现（`VpnService.protect(fd)`），否则内核出网 socket 会被自己 TUN 再抓回来 → 死循环断网。
- 状态机：`VpnService.prepare()` → 用户授权 → `startForeground` → 起内核 → `GET /version` 通过才显示「已连接」；`onRevoke` / 用户点断开 / 内核异常退出都要清理并回写状态。
- 模式命名：免 Root 的「TUN」和「Mixed」要分成两个明确模式（见第 6 节）。

---

## 4. 协议差距：mihomo v1.19.36 的本事 vs 轻羽解析/导出

### 4.1 mihomo v1.19.36 支持的出站与传输层（官方文档/配置核对）

- **出站类型（`type:`）**：`ss`、`ssr`、`vmess`、`vless`、`trojan`、`hysteria`、`hysteria2`、`tuic`、`wireguard`、`anytls`、`snell`、`mieru`、`naive`、`ssh`、`tailscale`、`http`、`socks5`、`direct`、`dns`。
  - 来源：<https://github.com/MetaCubeX/mihomo/blob/Meta/docs/config.yaml>、<https://wiki.metacubex.one/config/proxies/>、官方 wiki 目录核对表 <https://clashpark.com/config/protocols/>（该表核读 2026-11-22，另注明 `naive` 为 2026-12-26 新增页）。
  - 注意点（官方明写）：`anytls` **不支持** 与 `reality-opts` 组合；`reality-opts` 请配 `vmess / vless / trojan`；`tailscale` 首次访问懒启动会超时，多试几次；`hysteria2` 的 `obfs` 只支持 `salamander`。
- **传输层**：`ws`（`ws-opts`，含 `v2ray-http-upgrade`）、`grpc`（`grpc-opts.grpc-service-name`）、`h2`（`h2-opts`）、`http`（`http-opts`）、`xhttp`（仅 VLESS，`xhttp-opts`：`path / host / mode / headers / alpn [h2] 默认，[h3] 开 h3，[http/1.1] 开 1.1`），另有 `mkcp-opts`。来源：<https://wiki.metacubex.one/en/config/proxies/transport/>。
- **TLS 相关**：`reality-opts`、`ech-opts`、`shadow-tls-opts`、`restls-opts`、`jls-opts`、`client-fingerprint / fingerprint / skip-cert-verify / alpn`。
- **ss 插件**：`plugin: obfs`（`mode: http/tls` + `host`）、`plugin: v2ray-plugin`、`plugin: shadow-tls`；`hysteria2` 的 `ports`（端口跳跃）/`hop-interval`/`up`/`down`/`obfs`；`tuic` v5 的 `uuid + password`、`congestion-controller`、`udp-relay-mode`；`wireguard` 的 `ip / ipv6 / private-key / public-key / pre-shared-key / reserved / mtu / peers`。

### 4.2 分享链接（URI）解析缺口 — `core/loon/UriParser.kt`

`UriParser.parseLine()` 第 66–75 行：只派发 `vmess`、`hysteria2/hy2`、`ss`、`vless`、`trojan`，**其余一律返回「暂不支持 X:// 格式」**。而 `UniversalResourceParser.URI_SCHEMES` 第 97 行却列了 12 个 scheme（`ss ssr vmess vless trojan hysteria2 hy2 hysteria tuic anytls wireguard wg`）→ 这些行会被识别成「URI 列表」，然后全部进 `skippedProxies`。

| 协议 scheme | mihomo 支持 | 轻羽现状（UriParser） | 还丢什么字段 | 优先级 |
| --- | --- | --- | --- | --- |
| `ss://` | ✅ | ✅ 解析 SIP002 / 旧式 Base64 | **`?plugin=…` 整个 query 被扔掉**（第 147–148 行 `if (qi>=0) body=body.substring(0,qi)`）→ simple-obfs / v2ray-plugin / shadow-tls 全丢 | P1（高） |
| `vmess://` | ✅ | ✅ 解析 JSON | 忽略 `aid`（导出写死 `alterId: 0`，问题不大）；忽略 `type`（tcp http 伪装）；`net: h2 / httpupgrade` 不认；不读 `allowInsecure`；`sni` 缺省用 `host` 尚可 | P1 |
| `vless://` | ✅ | ⚠️ 半成品 | **gRPC 的 `serviceName` 不读**（只把 `path` 写进 `wsPath`，导出成 `grpc-service-name`）；**`fp`（client-fingerprint）不读**；`encryption` 忽略；`type=xhttp` 不支持；`allowInsecure` 不读；`security=none` 时 `tls=false` 正确 | P1（xhttp 中） |
| `trojan://` | ✅ | ⚠️ 半成品 | 同 `serviceName`、`allowInsecure`、`type=xhttp/httpupgrade` | P1 |
| `hysteria2://` / `hy2://` | ✅ | ⚠️ 半成品 | 不读 `obfs`（只看 `obfs-password` 有没有）、不读 `insecure=1`、不读 `up/down`；`mport/hopInterval/pinSHA256` 有 | P1 |
| `hysteria://`（v1） | ✅ | ❌ 不支持 | — | P2 |
| `ssr://` | ✅ | ❌ 不支持 | — | P1（老机场常见） |
| `tuic://` | ✅ | ❌ 不支持 | — | P1 |
| `anytls://` | ✅ | ❌ 不支持 | — | P1 |
| `wireguard://` / `wg://` | ✅ | ❌ 不支持 | — | P2 |
| `socks5://` / `socks:` / `http(s)://` | ✅ | ❌ 不支持（也不在 `URI_SCHEMES`，整行进 unknown） | — | P2 |
| `snell://` / `mieru://` / `naive+https://` / `naive+quic://` / `ssh://` | ✅ | ❌ 不支持 | — | P2 |
| `SOCKS`（userinfo Base64） / `socks5+tls://` | ✅ | ❌ 不支持 | — | P2 |

### 4.3 Clash/Mihomo YAML → 节点列表缺口 — `core/parser/UniversalResourceParser.kt`

- 完整 Clash YAML 当「配置档案」用时是**原文直通**（`CustomYaml` / `ImportYamlScreen` / `ProfileManager`），**不会丢协议**——这点做得对。
- 但「解析 `proxies:` 到节点列表」这条路径被 `EXPORTABLE_TYPES` 第 102 行限制为 `ss / vmess / vless / trojan / hysteria2 / hysteria / anytls / socks5 / http`。**`ssr / tuic / wireguard / snell / mieru / naive / ssh / tailscale` 一律标成「类型 X 暂不支持导出为 mihomo 节点」**（第 564 行）。
- `parseClashItem` / `mapClashKvToNode` 只读一层嵌套（`ws-opts.path`、`ws-opts.headers.host`、`grpc-opts.grpc-service-name`、`reality-opts.*`），**丢**：`xhttp-opts.*`、`plugin` / `plugin-opts.*`、`smux`、`ech-opts`、`http-opts` / `h2-opts`、`packet-encoding`、`client-fingerprint`、`ip-version`、`udp-over-tcp`、`tfo/mptcp`、`reserved`、`peers`、`pre-shared-key`、`up/down`、`obfs`（hy2）。

### 4.4 Loon `.conf` → mihomo YAML 缺口 — `core/loon/LoonConfConverter.kt`

| 项 | 现状 | 证据 | 影响 |
| --- | --- | --- | --- |
| **`Hysteria`（v1）被写成 `hysteria2`** | `when (proto)` 把 `"hysteria2","hy2","hysteria"` 全走进 `type: hysteria2` | 第 1476 行 | **真 bug**：v1 节点转成 v2 必连不上 |
| `Tuic` 节点 | `convertProxy` 的 `when (proto)` 没有 `"tuic"` 分支 → 落到 `else`「协议无法识别，已跳过」 | `convertProxy`（`when (proto)` 分支列表） | 丢节点 |
| `xhttp` 传输 | 直接跳过，理由「mihomo 1.19.36 兼容性不确定」 | 第 1691 行 | **理由过时**：1.19.36 官方支持 `network: xhttp` + `xhttp-opts`（仅 VLESS，默认 h2，`alpn: [h3]` 开 h3）→ 应放开 |
| `gRPC` 传输 | `path.trim('/')` 当服务名兜底，OK | `appendTransport` | 可 |
| `Mieru` / `Tailscale` / `Custom` | 跳过并提醒 | `convertProxy` | Tailscale 另有专门注入 |
| `WireGuard` | 转成 `type: wireguard`（`interface-ip / private-key / peers`），但丢 `keepalive`、且 `peers` 多 peer 只取第一组 | `convertWireGuard` | 部分可用 |
| `Snell` | 支持 version 1–4、`obfs-opts` | `opensnell/snell` 分支 | 可 |
| `[Rewrite]` / `[Script]` / `[MITM]` / `[Plugin]` / `[URL Rewrite]` / `[Map Local]` | 全部只写 warnings，不转换 | 第 10 节 | 需要 MITM / QuickJS（见第 5 节） |
| `[Proxy Chain]` | 不转（提示可用 `dialer-proxy`） | 同上 | 可转 `dialer-proxy`（P2） |
| Surge `.conf` | `isLoonConf` 只看段头，Surge 完整配置会被当成 Loon 转（`[Proxy]` 的 Surge 写法如 `ws=true, ws-path=…`、`[MITM]`、`[URL Rewrite]` 等大量参数进 warnings） | `isLoonConf`、`PROXY_PARAM_KEYS` | 应新增 Surge 检测与参数映射 |
| `.lpx` / `.sgmodule` | `UniversalResourceParser.parsePluginOrModule` 只做「统计 + 兼容摘要」（已生效 / 需 Root MITM / 已跳过），不产出 mihomo 规则 | 第 5–6 节 | 规则可转（`[Rule]`→ mihomo 规则），脚本/复写需 MITM |
| 规则类型 | `USER-AGENT`、`SUB-RULE`、`DOMAIN-SET`、`PCRE`、`SRC-IP` 跳过/提醒 | 第 9 节 | `URL-REGEX` 保留；`PROTOCOL,QUIC` 近似转 `AND,((NETWORK,UDP),(DST-PORT,443))` 正确 |
| `[General]` | 仅部分映射；`skip-proxy`、`test-timeout`、`internet-test-url`、`resource-parser`、`geoip-url`、`ipasn-url`、`disconnect-on-policy-change`、`sni-sniffing`、`ssid-trigger` 只存提示或到「通用参数」手填 | 第 2 节 | 需把 `geoip-url/ipasn-url` 自动写进 `general.geoIpUrl/asnUrl`（现在要求用户另填） |

### 4.5 `YamlExporter.proxyEntryLines()` 字段缺口（第 60–170 行）

- 只给 `ss / vmess / vless / trojan / hysteria2 / anytls / socks5 / http` 写凭据：
  - `ss`：只写 `cipher/password`（+`udp-over-tcp`），**不写任何插件**（即使 `NodeItem.obfsPassword` 有值）；
  - `socks5 / http`：**只写 password，不写 username**（`NodeItem` 也没有 username 字段）；
  - `hysteria` v1：`yamlProto("Hysteria") -> "hysteria"`，但**没有 v1 的任何字段**（`auth-str / up / down / protocol / obfs`）→ 导出必然坏的节点；
  - `ssr / wireguard / snell / tuic / mieru / naive / ssh`：`yamlProto` 认识名字，但 `proxyEntryLines` 没有对应分支 → 导出只剩 `name/type/server/port`，内核加载即错（当前靠 `EXPORTABLE_TYPES` 拦住了大部分，但 `Tailscale/WireGuard/Snell/Mieru/SSR` 走 Loon 转换或手动编辑模型时仍可能被导出）。
  - `vless`：不写 `encryption: ""`、不写 `xhttp-opts`、不写 `packet-encoding`；
  - `vmess`：`network: h2/http` 只写 `network` 不写 `h2-opts/http-opts`；`grpc` 用 `wsPath` 当服务名（URI 解析漏 `serviceName` 时会空）；
  - `pinSHA256` 写进 `fingerprint`（证书固定）✅；`tlsProfile` → `client-fingerprint` ✅；`reality` 自动补 `chrome` ✅。
  - 另外 `nodeAddr()` 只按「最后一个 `:` 后全是数字」拆 host:port，IPv6 裸地址会拆错（`[v6]:443` 能拆对，裸 `v6:443` 不行）。

### 4.6 协议方面建议（按优先级）

- **P1**：`UriParser` 补 `ssr / tuic / anytls / hysteria(v1) / socks5 / http`；补 `ss://?plugin=`、`vless/trojan` 的 `serviceName`、`fp`、`allowInsecure`、`xhttp`；`YamlExporter` 补全所有类型的凭据字段；`LoonConfConverter` 修 `hysteria` v1 bug、加 `tuic`、放开 `xhttp`；`EXPORTABLE_TYPES` 放开到 mihomo 全部类型。
- **P2**：`wireguard / snell / mieru / naive / ssh` 的 URI 与导出；Surge `.conf` 专门检测；`[Proxy Chain]` → `dialer-proxy`；`[General]` 的 `geoip-url/ipasn-url` 自动写入 `general.geoIpUrl/asnUrl`。
- **不变**：Loon 的 `Rewrite / Script / MITM / Map Local` 在非 Root 做不到（Android 7+ 不信任用户 CA，且 mihomo 本身没有 MITM/脚本引擎）；Root 模式做 MITM 也需要额外 MITM 代理进程 + 系统 CA 挂载（见第 6 节）。

---

## 5. 跨生态配置与插件兼容（Sub-Store / subconverter / 各客户端）

### 5.1 主流生态与格式能力矩阵

| 生态 / 格式 | 典型文件 / 段 | 节点 | 策略组 / 规则 | 复写 / 脚本 / MITM | Sub-Store / subconverter 能转成 mihomo 吗 | 轻羽现在能做到哪一步 |
| --- | --- | --- | --- | --- | --- | --- |
| **Clash / Mihomo YAML** | `proxies`, `proxy-providers`, `proxy-groups`, `rules`, `rule-providers`（`behavior: domain/ipcidr/classical` + `format: yaml/text/mrs`）、`sub-rules` | ✅ | ✅ | 无（mihomo 有 `sniffer`、`listeners` 等） | 原生 | 完整 YAML 档案**原文直通**（`CustomYaml` / `ImportYamlScreen`）；节点解析受 `EXPORTABLE_TYPES` 限制；UI 只能建 `classical + yaml` 规则集，**不能建 `domain/ipcidr + mrs`、不能建 `sub-rules`** |
| **Loon** | `.conf` / `.lcf`：`[General] [Proxy] [Proxy Group] [Rule] [Remote Proxy] [Remote Filter] [Remote Rule] [Host]`；`.lpx/.plugin`：`[General] [rule] [rewrite] [host] [script] [mitm]` + `#!name/#!desc/#!input/#!select` | ✅ | ✅ | 需要 MITM + JS 引擎 | Sub-Store 可转（Loon 源/目标）；subconverter 支持 `loon` | `.conf` 转换覆盖较全（第 4.4 表）；`.lpx` 只做统计和兼容摘要，不产出规则/复写 |
| **Surge** | `.conf`：`[Proxy] [Proxy Group] [Rule] [URL Rewrite] [MITM] [Header Rewrite] [Body Rewrite] [Map Local] [Script] [Host]`；`.sgmodule` | ✅ | ✅ | 需要 MITM + JS | Sub-Store 可转（Surge 源/目标）；Sub-Store 的 `SurgeMac` 目标会用 mihomo 补 Surge 不支持的协议（VLESS/SSR） | `.sgmodule` 只统计；完整 Surge `.conf` 会被误当 Loon 转（大量参数进警告） |
| **Quantumult X** | `.conf`：`[server_local] [server_remote] [filter_local] [filter_remote] [rewrite_local] [rewrite_remote] [policy] [task_local] [mitm]`；节点行 `shadowsocks=…` | ✅ | ✅ | 需要 MITM + JS | Sub-Store 可转（QX 源/目标）；subconverter 支持 `quanx` | 只认 `shadowsocks= / vmess= / trojan= / vless= / hysteria2= / socks5= / http=` **裸节点行**（且 `SOCKS5` 等非分支跳过）；`.conf` 段、`filter_remote`、`rewrite_remote` **不认** |
| **Shadowrocket** | `.conf`（Surge 风格）+ URI schemes（`ss:// vmess:// vless:// trojan:// hysteria2:// tuic:// …`）+ `.module` | ✅ | ✅ | 需要 MITM + JS | Sub-Store 可转（Shadowrocket 目标）；注意 Sub-Store 提示「不要拿 Shadowrocket/NekoBox 导出的 URI 当输入，可能不是标准 URI」 | 无 `.conf`/`.module` 检测；URI 只认 5 种 |
| **sing-box JSON** | `outbounds`（tag/type/server…）、`inbounds`、`route.rules`、`dns.servers`、`rule_set` | ✅ | ✅ | 无（sing-box 没有 MITM；有 `route` 规则） | Sub-Store 可转（sing-box 源/目标，另有模板生成完整配置）；subconverter-ng 支持 sing-box JSON 输入 | **完全不认**（`UniversalResourceParser` 只认 SIP008 的 `{"servers":[…]}`）→ 导入 sing-box 订阅直接 UNKNOWN |
| **v2rayN / SIP008 / Base64 分享链接** | Base64 编码 URI 列表、SIP008 JSON（`servers[]`：`server/server_port/method/password/remarks/plugin/plugin_opts`）、v2rayN 导出的 URI | 部分 | 无 | 无 | Sub-Store 可转（V2Ray / V2Ray URI 目标）；subconverter 支持 `v2ray`、`ss`、`ssr`、`ssd`、`sssub` | Base64 解码（标准/URL-safe/缺 `=`/换行）+ SIP008 都支持；SIP008 的 `plugin/plugin_opts` 只记提醒不导出；URI 只认 5 种 |

来源：Sub-Store 转换文档 <https://sub-store-org.github.io/doc/subscription/conversion>、格式清单 <https://sub-store-org.github.io/doc/reference/formats>、README <https://github.com/sub-store-org/Sub-Store/>；subconverter <https://github.com/tindy2013/subconverter>；subconverter-ng <https://github.com/Jungley8/subconverter-ng>（明确支持 Clash YAML / sing-box JSON / Surge conf / Base64 输入，输出 Clash.Meta / sing-box / Surge / Shadowrocket / QuanX / Loon / V2Ray，协议含 XHTTP / HTTPUpgrade / Reality / TUIC v4/v5 / AnyTLS / Snell / ShadowTLS / WireGuard）；mihomo rule-providers / mrs：<https://wiki.metacubex.one/en/config/rule-providers/>、<https://github.com/MetaCubeX/Meta-Docs/blob/main/docs/config/rule-providers/content.md>；Loon 插件格式：<https://nsloon.bid/en/document/plugin>；Surge 模块段参考：<https://app.meowx.net/mitm/modules/>。

### 5.2 轻羽「转换能力」四档分类（什么能无损、什么只能部分、什么必须 Root）

| 档位 | 内容 | 说明 |
| --- | --- | --- |
| **A. 可无损（或接近无损）** | Clash/Mihomo YAML 全文直通；Loon `.conf` 的 `[Proxy]`（除 Tuic/Hysteria v1 bug）、`[Proxy Group]`、`[Rule]`、`[Remote Proxy]`→`proxy-providers`、`[Remote Rule]`→`rule-providers`、`[Remote Filter]`→`use+filter`、`[Host]`→`hosts/nameserver-policy`；Base64/纯文本 URI（只限支持的 5 种）；SIP008 节点；Loon/Surge `[Proxy]` 裸节点行；QX 裸节点行；`[Rule]`/`.list` 规则（`DOMAIN/IP-CIDR/GEOIP/IP-ASN/DST-PORT/逻辑规则/URL-REGEX/PROCESS-NAME`） | 已有，继续补字段与 bug |
| **B. 可部分转换（有损，需写清损失）** | 全部 URI scheme 的插件/传输细节（ss plugin、xhttp、grpc serviceName、reality fp）；`[Host]` 的 `server:`（转 `dns.nameserver-policy`）与域名别名（mihomo hosts 不做 CNAME）；`[Remote Rule]` 若远端是 Loon `.lsr/.list`（每行带策略列）→ 需下载后改写成 classical 规则集；Surge `.conf`；`[General]` 里无对应的行为开关（`skip-proxy` 等）；`[Proxy Chain]`→`dialer-proxy`；`[Proxy Group]` `ssid`→`select` + App 侧 SSID 自动化；`USER-AGENT` 规则（mihomo 需 sniffer + 规则组合，实际有损） | 现在多数只给 warning；建议给「逐条转换报告」+ 可一键修复 |
| **C. 需要 Root MITM + 脚本引擎** | Loon `[Rewrite]` / `[Map Local]` / `[Script]`（http-request/http-response）/ `[MITM]`；Surge `[URL Rewrite]` / `[Header Rewrite]` / `[Body Rewrite]` / `[Map Local]` / `[Script]`；QX `[rewrite_local]` / `[rewrite_remote]` / `[task_local]`；Shadowrocket `.module` 的 rewrite/script；SSL Pinning 绕过（仅能排除，不能保证） | 非 Root 做不到（Android 7+ App 不信任用户 CA，且 mihomo 无 MITM）。Root 需要：独立 MITM 代理层（解密 HTTPS）+ 系统 CA 挂载（Android 14+ APEX，见 6.2）+ QuickJS 脚本执行；`http-request/http-response` 必须 MITM；`cron/generic` 脚本可走 QuickJS 无 MITM |
| **D. 明确不支持 / 有边界** | sing-box JSON（现在 UNKNOWN，可做「outbounds→mihomo proxies + route.rules→rules」子集解析）；`SUB-RULE`、Loon `DOMAIN-SET`、`PCRE`、`SRC-IP`、`PROTOCOL`（仅 TCP/UDP/QUIC/STUN 近似）；`USER-AGENT` 逻辑子规则；QX `rewrite_remote/filter_remote` 远端拉取（现在完全忽略）；Loon `resource-parser`（仅保存不执行） | 给清晰「不支持清单」就好，别静默丢 |

### 5.3 跨生态建议

- **P1**：新增 `SingBoxJsonSubsetParser`：识别 `{"outbounds":[…], "route":{…}, "dns":{…}}`，把 outbounds 转成 mihomo `proxies:`（至少 `shadowsocks/vmess/vless/trojan/hysteria2/tuic/wireguard/anytls`），`route.rules` 映射能映射的规则并在报告里列出丢掉的。来源：sing-box 订阅在 Hiddify 等社区很常见（subconverter-ng 已把它列为输入格式）。
- **P1**：`UniversalResourceParser` 增加 QX `.conf` 段识别（`[server_local]`→节点、`[filter_local]`→规则、`[rewrite_local]/[task_local]/[mitm]`→NEED_ROOT_MITM；`filter_remote/rewrite_remote`→列出远端 URL 并列进「需要下载」），别把整份 QX 配置变成 UNKNOWN。
- **P1**：导出侧支持 `rule-providers` 的 `behavior: domain/ipcidr` + `format: mrs` 与 `sub-rules`；至少解析已有 YAML 时别把它们弄丢（现在 `YamlExporter` 只生成 `classical/yaml`）。
- **P2**：「订阅转换前置」：把 Loon 的 `resource-parser` 字段真正用起来——填了转换服务 URL（Sub-Store 的 `/download/<name>/ClashMeta` 或 subconverter `/sub?target=clash`）就把拉回来的内容当 Clash YAML 用；或内置一个「只做 ClashMeta 目标」的轻量转换（Sub-Store 的 `target=ClashMeta` 输出可以直接喂给轻羽的「导入 Clash YAML」）。
- **P2**：把 `[Rule]` 以外的 Loon 插件能力分类显示（已生效 / 需 Root MITM / 已跳过），并允许「只导入可转换的规则部分」+「MITM 部分存为待办清单」，这样老沫拿 Loon 的 `.lpx` 也能用上一半。

---

## 6. 全部 5 种运行模式 + Root 模式深度对标

### 6.1 六种「把流量送进内核」的方式总表

| 模式 | 流量怎么进内核 | TCP | UDP | 要 Root？ | 内核/系统依赖 | 分应用 | DNS 劫持 | 占用 VPN 槽位？ | 热点共享 | 安卓现状 | 适合场景 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **① TUN · 免 Root（VpnService fd）** | `VpnService.Builder.establish().detachFd()` → JNI → 内核 `sing_tun(FileDescriptor)` | ✅ | ✅ | ❌ | 只要系统 VpnService（Android 4+）；内核库要 JNI | `Builder.addAllowed/DisallowedApplication`（系统做，**不读 packages.xml**） | `Builder.addDnsServer` + 内核 `dns-hijack`（或 TUN 内 DNS） | 占用 | ❌（Android 限制） | **轻羽没有**（只有占位 TUN）；成熟 App 标配 | 没 Root 的所有人 |
| **② TUN · Root 直开 `/dev/tun`** | 内核自己 `open("/dev/tun")` + `auto-route: true` 写路由 | ✅ | ✅ | ✅ | root + `/dev/tun` | 内核读 `packages.xml` → `include-package/exclude-package`（root 能读） | `dns-hijack: any:53` | 不占用（但会挡住其他 VPN 的接管？不占槽位，可与其他 VPN 并存） | 部分（auto-redirect 才转发热点本地 IPv4） | **轻羽已有**（`MihomoEngine` 第 629–646 行） | 已 Root 且不想折腾 iptables |
| **③ Mixed HTTP/SOCKS5（`127.0.0.1:7890` + 局域网共享）** | 只给主动填代理的 App / 电脑用 | ✅ | ✅（SOCKS5 UDP ASSOCIATE） | ❌ | 无 | ❌（除非 App 自己设代理） | ❌ | 不占用 | 局域网可共享（`allow-lan` + `bind-address: "*"`） | 轻羽已有（但被误当成「免 Root VPN」） | 给浏览器/Telegram 等手动配代理；电脑共享 |
| **④ REDIRECT（iptables nat）** | `nat OUTPUT/PREROUTING -p tcp -j REDIRECT --to-ports <redir-port>`；内核 `redir-port`（TCP only，`SO_ORIGINAL_DST`） | ✅ | ❌ | ✅ | 内核 `CONFIG_IP_NF_NAT` + `NETFILTER_XT_TARGET_REDIRECT`；`redir-port` 仅 Linux/Android | `-m owner --uid-owner <uid>` 黑白名单（仅本机 OUTPUT 有效） | 另用 `nat OUTPUT -p udp --dport 53 -j REDIRECT` 到 mihomo DNS 或 clash dns 端口 1053 | 不占用 | 只能 TCP（热点 UDP 漏） | 轻羽没有（只计划过） | 老内核/缺 xt_TPROXY 时的降级方案；只关心 TCP |
| **⑤ TPROXY（iptables mangle + 策略路由）** | `mangle PREROUTING/OUTPUT -j TPROXY --on-port <tproxy-port> --tproxy-mark <mark>` + `ip rule add fwmark <mark> table <t>` + `ip route add local default dev lo table <t>`；内核 `tproxy-port` 同时收 TCP+UDP（`IP_TRANSPARENT`） | ✅ | ✅ | ✅ | 内核 `CONFIG_NETFILTER_XT_TARGET_TPROXY`（+ `xt_socket`）+ `CONFIG_IP_MULTIPLE_TABLES`；`iptables` 用户态要带 `libxt_TPROXY` | `mangle OUTPUT -m owner --uid-owner` 白/黑名单（仅本机；热点靠 MAC/cgroup） | `nat OUTPUT -p udp --dport 53 -j REDIRECT --to-ports <dns>` 或 `mangle` 里放行 DNS 给 mihomo | 不占用 | ✅（PREROUTING 处理转发流量，参考 BFR `BOX_EXTERNAL`） | 轻羽没有（`RootManager.buildTproxyPlan` 只是文本） | **Root 首选**（TCP+UDP 都接管、不占 VPN 槽、性能好） |
| **⑥ Hybrid `TUN + auto-redirect`** | `tun.enable: true` + `auto-route: true` + `auto-redirect: true`；mihomo 用 `/system/bin/iptables`（root 时 `su`）装 TCP 重定向规则，UDP 走 TUN | ✅（本地 IPv4） | ✅（走 TUN） | ✅ | root + `auto-route`；安卓上 mihomo 只支持本地 IPv4，热点不转发 | TUN 侧 `include-package/exclude-package` | TUN `dns-hijack` | 不占用 | ❌（官网页：安卓只转发本地 IPv4，热点用 VPNHotspot） | 轻羽没有（`MihomoEngine` 只写 `auto-route`，没写 `auto-redirect`） | 想要 TUN 的简单 + 更快的 TCP 路径；不想手写 iptables |
| **⑦ Hybrid `Mixed · TCP REDIRECT + UDP TUN`**（BFR 的 `network_mode: mixed`） | 两套并行：TCP 走 REDIRECT，UDP 走 TUN | ✅ | ✅ | ✅ | TUN + iptables nat | 系统级 TUN 分应用 + iptables uid | DNS 走 REDIRECT 1053 | 不占用（但 TUN 这半边是问题——TUN 必须由 root 进程自己开，不占 VpnService 槽） | 部分 | 轻羽没有 | 兼容老内核（没有 TPROXY）又想要 UDP |

**关键事实（核实过）**：

- mihomo 的 `redir-port` 和 `tproxy-port`「仅限 Linux(Android)」；`redir` 只能代理 TCP，`tproxy` 可代理 TCP 与 UDP（<https://wiki.metacubex.one/config/inbound/port/>）。`listeners:` 里也能写 `type: redir` / `type: tproxy`（`udp: true` 才收 UDP）（<https://wiki.metacubex.one/en/config/inbound/>）。
- **mihomo 的顶层 `iptables:` 自动装规则只对 `GOOS == "linux"` 生效**（`hub/executor/executor.go`：`if runtime.GOOS != "linux" || !iptables.Enable { return }`），**Android 的 GOOS 是 `android`，所以这个开关在安卓上无效** —— 这就是为什么 Root TPROXY 必须由我们自己写 iptables 规则（或直接用 ⑥ 的 `tun.auto-redirect`）。来源：<https://raw.githubusercontent.com/MetaCubeX/mihomo/Meta/hub/executor/executor.go>、<https://core-tutorial.everywhere-proxy.com/mihomo/iptables>（注明 "On Linux… Outside Linux the block is ignored"）。
- mihomo 的 `tun.auto-redirect` 在安卓有专门分支：`metacubex/sing-tun` `redirect_linux.go` 里 `runtime.GOOS == "android"` 时 `iptablesPath = "/system/bin/iptables"`，非 root 则找 `su`；监听 `127.0.0.1` 随机端口；文档写明安卓「Only forwards local IPv4 connections」。来源：<https://github.com/metacubex/sing-tun/blob/v0.4.12/redirect_linux.go>、<https://wiki.metacubex.one/en/config/inbound/tun/>。
- sing-box 的 `auto_redirect` 文档写明在 Android「通过图形客户端的 root 服务或 root shell 可以完整支持，包括转发的热点和中继流量」；入口标记在安卓上换成 `0x400000 / 0x200000 / 0x600000`（避开 Android 保留的 fwmark 位）。来源：<https://sing-box.sagernet.org/configuration/inbound/tun/>（经第三方摘要 <https://www.clashpilot.net/blog/singbox-tun-auto-redirect-nftables/> 与 <https://github.com/SagerNet/sing-tun/blob/dev/redirect_linux.go> 核对）。
- **mihomo `tun.file-descriptor` 字段确实存在**（v1.19.35 `listener/config/tun.go` 有 `FileDescriptor int \`yaml:"file-descriptor"\``），但它是给**进程内嵌内核**用的；单独 exec 的官方二进制用不了（见 3.3 路线 E）。

### 6.2 Root-mode Android 代理最佳实践（对标 Box for Root / mihomo / sing-box / KernelSU）

#### A. Box for Root（`taamarin/box_for_magisk`）的成熟范式（值得整套照抄思路）

1. **标准模块 + 数据分离**：模块在 `/data/adb/modules/box_for_root`，持久数据/脚本/内核/配置在 `/data/adb/box`（升级模块不丢配置：`customize.sh` 安装时备份 `/data/adb/box/*` 再恢复）。轻羽现在是往 `/data/adb/service.d/99-qingyu-remote.sh` 丢一个通用脚本（`RootDaemonInstaller.kt`）——KernelSU 官方文档明确说「模块不应在安装时往 `service.d` 加通用脚本」，应该做成真正的模块目录。
2. **模式清楚**：`settings.ini` 里 `bin_name`（clash / sing-box / xray / v2fly / hysteria）、`network_mode`（`tproxy` / `redirect` / `mixed` / `tun`）、`proxy_mode`（`blacklist` / `whitelist`）；`iptables` 的 chain 命名固定（`BOX_EXTERNAL` / `BOX_LOCAL` / `BOX_TPROXY`），先 `-N`/`-F` 清空再建，保证重复启动不出错。
3. **防环三件套**：
   - 专用运行用户/组：`-m owner --uid-owner ${box_user} --gid-owner ${box_group} -j RETURN`（`box.iptables` 里 `BOX_LOCAL` 第一行）；
   - 内网/保留网段 `-d 0.0.0.0/8、10/8、127/8、172.16/12、192.168/16 -j RETURN`（`intranet` 数组）；
   - 忽略出口网卡/接口黑名单（`ignore_out_list`），以及本机 `lo` 的回环放行。
4. **TPROXY 的正确姿势**：
   - `ip rule add fwmark ${fwmark} table ${table} pref ${pref}` + `ip route add local default dev lo table ${table}`（IPv6 用 `ip -6 rule/route`）；
   - `mangle PREROUTING -j BOX_EXTERNAL`（热点/转发：`-i ap+`、`-i wlan+`… `-p tcp/udp -j TPROXY --on-port ${tproxy_port} --tproxy-mark ${fwmark}`）；
   - `mangle OUTPUT -j BOX_LOCAL`（本机：白/黑名单用 `-m owner --uid-owner`，命中的 `-j MARK --set-mark ${fwmark}`）；
   - DNS：clash 模式 `nat BOX_EXTERNAL/BOX_LOCAL -p udp --dport 53 -j REDIRECT --to-ports ${clash_dns_port}`（默认 1053）。
5. **分应用**：`package.list.cfg`（每行一个包名，可写 `user:package`，如 `0:com.example.app` → UID = user×100000 + appid；BFR 的 `find_packages_uid()` 去 `packages.xml` 查 UID）；`gid.list.cfg`（Android 的 iptables 不按 PID 匹配，只能按 GID/UID）；`mode:blacklist`（默认，代理全部除了名单）或 `whitelist`（只代理名单）。注意 BFR 文档提醒：**启用了包/GID 过滤或 ignore 接口时，Clash 的 fake-IP 模式会切回 redir-host**（因为 fake-IP 需要按 UID 反查进程）。
6. **启动与生命周期**：`box_service.sh` 放到 `service.d`（KSU < 10683 是 `/data/adb/ksu/service.d`），**等开机动画结束**（`until [ "$(getprop init.svc.bootanim)" = "stopped" ]`）再 `start.sh`，避免开机早期网络没就绪；`box.service start/stop/restart/status`；`manual` 标记文件禁止自动启动；Magisk/KernelSU 管理器开关模块即可实时启停。
7. **运维**：`box.tool`（`check / geosub / geox / subs / upkernel / reload …`）；`run_crontab` 定时更 geo 与订阅（默认 `0 0,6,12,18 * * *`）；日志统一放 `/data/adb/box/run`；可选 cgroup 资源限制（`memcg/cpuset/blkio`）；`uninstall.sh` 清干净 `/data/adb/box`、`service.d` 脚本、模块目录。
8. **网络状态控制**：可选「Wi-Fi 断开时停用 / 仅在 Wi-Fi 启用 / 按 SSID 匹配」（`enable_network_service_control`、`use_module_on_wifi_disconnect`、`use_module_on_wifi`）。

#### B. KernelSU / APatch / Magisk 模块规范（必须遵守）

- **目录结构与文件**（KernelSU 官方模块指南 <https://kernelsu.org/guide/module.html>）：`/data/adb/modules/<id>/module.prop`（必须：`id` 匹配 `^[a-zA-Z][a-zA-Z0-9._-]+$`；`name`、`version`、`versionCode`（整数）、`author`、`description`；可选 `updateJson`、`actionIcon`、`webuiIcon`；**必须 LF 换行**）；可选 `system/`（无 `skip_mount` 才挂载）、`post-fs-data.sh`、`post-mount.sh`、`service.sh`、`boot-completed.sh`、`uninstall.sh`、`action.sh`、`system.prop`、`sepolicy.rule`、`webroot/`（WebUI）。
- **阶段语义**：`post-fs-data.sh` **阻塞开机**（≤10 秒，在 zygote 之前，**CA 挂载必须在这**；警告：不能用 `setprop`，要用 `resetprop -n`）；`service.sh` 是 `late_start` 非阻塞（**大多数服务脚本应放这**）；`boot-completed.sh` 开机完成；脚本里用 `MODDIR=${0%/*}`，别写死路径；`KSU=true` 可判断是否 KernelSU；APatch 兼容 Magisk 模块。
- **防变砖/防循环**：KernelSU 有启动计数，连续 3 次未完成启动就跳过 `preinit`（`ksud module preinit reset` 可重置）；安全模式会禁用全部模块；**我们的脚本绝不能做阻塞性 `sleep`/死循环、不能改 `/system` 分区、不能锁死 `iptables` 把自己网络搞没**。
- **action.sh / WebUI**：KernelSU 管理器里点「执行」即可跑 `action.sh`（适合「重启内核 / 重载规则 / 查看日志」）；WebUI 可以给老沫一个模块内管理页（P2）。

#### C. Root 模式各能力的具体最佳实践

1. **选模式**：
   - 默认推荐 **TPROXY**（TCP+UDP，不占 VPN 槽；`tproxy-port: 7893`；`mihomo` 用 `ip rule` + `ip route local`）。热点共享也走 PREROUTING，天然支持。
   - 没有 `xt_TPROXY` 时降级 **REDIRECT**（`redir-port: 7892`，只能 TCP；UDP 要么放弃、要么再叠 TUN）。
   - 不想手写 iptables 就用 **Hybrid `TUN + auto-redirect`**（`tun.enable: true` + `auto-route: true` + `auto-redirect: true`；mihomo 自己在安卓用 `/system/bin/iptables` 装 TCP 重定向；注意官方说安卓只转发本地 IPv4）。
   - **TUN 直开 `/dev/tun`** 保留为兜底（最简单、已经能用）。
2. **防环（比只靠 `exclude-package` 更稳）**：
   - 给内核出站 socket 设 `routing-mark: 2158`（或与 TPROXY 的 fwmark 共用同一个 mark 然后在 mangle 里 `-m mark --mark <mark> -j RETURN`），这样内核自己的流量不会被 TPROXY 再抓回来（BFR 用「专用 uid/gid + `-m owner` RETURN」，mihomo `iptables:` 内部用 mark，两者结合最稳）；
   - 轻羽自身包名（`cc.tanin.qingyu`）的 UID 在 `mangle OUTPUT` 里直接 `RETURN`（保证中继心跳、更新下载不被代理黑洞；与现在 `tun.exclude-package` + 置顶 DIRECT 规则的目的相同）；
   - 内网/保留网段 RETURN；`lo` 放行；DNS 只劫持需要的端口（`udp/tcp dport 53`）。
3. **Root 分应用（白/黑名单）**：
   - 从 `/data/system/packages.xml`（root 可读）解析包名 → UID（多用户 `user*100000 + appid`）；
   - 本机流量在 `mangle OUTPUT` 用 `-m owner --uid-owner <uid> -j RETURN`（黑名单）或只给名单内 `-j MARK --set-mark`（白名单）；
   - 转发流量（热点给其他设备）看不到本机 UID，只能按源接口/MAC（`include-mac-address` / `exclude-mac-address` 在 mihomo TUN 里支持，TPROXY 得自己写 `-m mac` 或按接口）；
   - 与 TUN 模式统一：界面上的「分应用代理」一份配置，TUN 模式翻译成 `include-package/exclude-package`/`Builder` 调用，TPROXY/REDIRECT 模式翻译成 uid 规则。
4. **Android 14+ 系统 CA 自动挂载（让 Root MITM 真的能用）**：
   - 事实：Android 14 起系统证书从 `/system/etc/security/cacerts` 搬进了只读 APEX `/apex/com.android.conscrypt/cacerts`；Magisk 的文件注入不覆盖 `/apex`，所以「往 `/system/etc/security/cacerts` 放文件」的方法在 14+ 失效。
   - 正确做法（AdGuard `adguardcert`、NCC `ConscryptTrustUserCerts`、`android-system-ca-overlay`、`Trust-User-Certs`、`TrustAnyCert` 等都这么干）：
     1. 在 **`post-fs-data.sh`**（zygote 启动前、`/data` 已解密）把 APEX 原始证书目录复制到 tmpfs（如 `/data/adb/qingyu/cacerts-tmp`），把我们的 CA（文件名用 `openssl x509 -subject_hash_old` 得到的 `<hash>.0`）放进去，再 **`mount --bind` 覆盖 `/apex/com.android.conscrypt/cacerts`**（有些方案还覆盖版本化路径 `/apex/com.android.conscrypt@<ver>/cacerts`、以及 `/system/etc/security/cacerts`）；
     2. Android 10+ 有 mount namespace，**新起的 App 会继承 zygote 的挂载**，所以 post-fs-data 做最稳；如果晚了（service.sh 阶段），要 `nsenter` 进 `init`/`zygote`/已运行 App 的 namespace 补挂（`Trust-User-Certs` 的做法）；`service.sh` 可以再做一次校验 + 对已运行进程补挂；
     3. 退出/卸载要 `umount` 还原（或者重启自动消失，因为是 bind-mount 不改分区）。
   - **轻羽现在的问题**：`RootManager.buildCaMountPlan()`（第 144 行）只是「计划文本」，而且按它的方案在 App 运行时用 `su` 去 `mount --bind` **只影响轻羽自己的 mount namespace（甚至只是 su 子进程的）**，Chrome / 微信 / 银行 App 根本看不到你的 CA，重启就没了。**必须改成模块 `post-fs-data.sh`**（这就是 6.2.B 的模块化意义）。
   - 证书固定（SSL Pinning）：即使 CA 装好了，银行/支付 App 仍可能拒连——轻羽已有 `defaultPinBypassPackages` 名单（`RootManager.kt`），继续用「默认绕过 MITM」策略，别承诺绕过一切 Pinning。
5. **开机生命周期 / 看门狗 / 日志轮转 / 安全回滚（「不砖机、不重启循环、不断网黑洞」）**：
   - **规则后装、先删**：只有内核 **已启动且 `/version` 成功、`tproxy-port`/`redir-port` 正在监听** 之后才装 iptables/ip rule 规则；停内核或内核异常退出时，**第一件事是删规则**（不留「规则还在、内核没了」的黑洞）。启动脚本用 `trap cleanup EXIT INT TERM`；每次开机先做「清残留」（`iptables -t mangle -D ...`、`-F`、`-X` 自己的链，`ip rule del fwmark …`）。
   - **原子与超时**：`iptables -w`（等锁）避免和系统 netd 抢锁；每条规则失败就整段回滚并退出 1（用 `set -e` 或逐条检查），装完自检（`ip rule` 存在、内核端口在听、发一条测试请求通过代理成功）才标记「就绪」；失败 → 清理 → **自动回退 TUN**。
   - **开机时机**：等 `init.svc.bootanim = stopped`（BFR 的 `box_service.sh` 做法）或 `sys.boot_completed=1` 再装规则，避免启动早期网络未就绪导致误判失败；网络切换时（`ConnectivityManager` / `net.dns` 变化）重新验证规则仍在（Android 有时会清表）。
   - **看门狗**：现有 `qingyu_remote_daemon.sh` 已经有「心跳 + 复活 App + root 处理 restart_core」；升级方向：守护同时负责「内核死了就清规则（防黑洞）→ 按策略重启（退避 2/5/10/30s，最多 N 次）→ 仍失败就停止代理并让流量直通（或保持 TUN 兜底）→ 写明确日志」。**永远不要把设备留在「规则在、出口没」的状态。**
   - **日志轮转**：`/data/adb/qingyu/logs/` 或 `run/`，单个文件超过 ~1MB 就滚动保留最近 2–3 份（`mv x.log x.log.1`），避免 mihomo 长时间运行把 `/data` 写满。
   - **数据/配置安全**：`remote.env` 保持 `chmod 600`（已有）；升级模块不覆盖用户配置（学 BFR 的备份恢复）；`uninstall.sh` 清干净。
   - **别在 `post-fs-data.sh` 里做重活**（阻塞且 10 秒上限），只放 CA 挂载这种必须早的事；其余全部 `service.sh` / `boot-completed.sh`。

### 6.3 轻羽 Root 模式现状逐项对照

| 能力 | 轻羽现状 | 证据 | 差距 |
| --- | --- | --- | --- |
| TUN 直开 `/dev/tun` | ✅ 有，`tun.enable/stack: mixed/auto-route/dns-hijack/exclude-package`；`su -c sh run.sh` 起内核 | `MihomoEngine.kt` 第 629–646 行；`launchViaRoot()` | 可保留；建议补 `strict-route`（可选）、`mtu: 9000`、`route-exclude-address` 默认含内网 |
| TPROXY | ❌ 只有 `RootOptions.tproxy` 开关（界面标「未实现」）和 `RootManager.buildTproxyPlan()` 文本 | `RootManager.kt` 第 157–172 行 | **计划文本本身也有问题**：只写 `OUTPUT`（漏 `PREROUTING` 热点）、没有 `-m owner` 防环（内核自己 uid 0 的流量会被抓回去 → 死循环）、没有内网 RETURN、没有 DNS 劫持、没有 IPv6、没有 `-w`、没有清理（注释里才有清理命令）、`mark 0x2024` 恰好是 sing-tun 在 Linux 上的 auto-redirect 默认输出 mark（安卓默认改成 0x200000/0x400000/0x600000，但 BFR 用 223 = 0xDF），建议换成不冲突的值如 `0x51`/`223`、没等内核端口就绪就装规则 |
| REDIRECT | ❌ 无 | — | 需要 `redir-port` 注入 + nat 规则 + 仅 TCP 的诚实提示 |
| Hybrid `TUN + auto-redirect` | ❌ 无（`auto-route` 写了，没写 `auto-redirect`） | `MihomoEngine.kt` 第 632 行 | 加一个开关即可（内核自带）；要处理 `auto-redirect` 失败（缺 iptables）回退 |
| Root 分应用（uid） | ⚠️ 只有 `tun.exclude-package`（含自身 + 自定义 YAML 里的），没有 include/白名单，没有 uid 规则 | `MihomoEngine.kt` 第 618–645 行 | 需要从 `packages.xml` 解析 uid + 各模式翻译 |
| 防环 | ✅ TUN 模式有「exclude 自身 + 置顶中继 DIRECT」；❌ TPROXY 无 | `RuntimeGuardrails.kt` | 见 6.2.C.2 |
| 系统 CA 挂载（Android 14+） | ⚠️ 只有计划文本（运行时 su mount 无效） | `RootManager.kt` 第 144–154 行 | **改成模块 `post-fs-data.sh` APEX tmpfs bind-mount** |
| 标准模块（module.prop 等） | ❌ 只是 `service.d/99-qingyu-remote.sh` | `RootDaemonInstaller.kt` 第 30–37 行 | 改成真模块（Magisk/KernelSU/APatch 通用），保留 `service.d` 兼容旧版 |
| 看门狗/日志轮转/回滚 | ⚠️ 只有远程守护心跳 + 复活；没有规则清理、日志轮转 | `res/raw/qingyu_remote_daemon.sh` | 见 6.2.C.5 |
| 内核服务托管 | ⚠️ App 用 `su -c sh run.sh` 启动，App 进程死了内核和 `su` 子进程关系？ | `launchViaRoot()` | 建议改由模块 `service.sh` 托管内核（开机即起、不依赖 App 存活），App 只发命令/读 `GET /version` |

---

## 7. 运行时能力探针（Capability Probe）+ 安全自动回退

> 目标：**先探明白这台手机/这个内核到底支不支持**，支持才用；**任何一步失败都自动回退到 TUN**，绝不让用户卡在「连上了但上不了网」。

### 7.1 探针清单（全部用 `su -c` 执行，只在选 Root 模式或探测 Hybrid 时跑）

| 探针 | 命令（root） | 通过标准 | 说明 |
| --- | --- | --- | --- |
| Root 是否可用 | `su -c id` | 输出含 `uid=0` | 已有 `RootManager.requestRoot()` |
| TUN 设备 | `test -e /dev/tun && echo ok \|\| (test -e /dev/net/tun && echo ok)` | 输出 `ok` | mihomo 安卓走 `/dev/tun`；`/dev/net/tun` 是标准 Linux 路径，两个都试 |
| iptables 路径与版本 | `command -v iptables; /system/bin/iptables --version` | 可执行 | BFR/默认 `/system/bin/iptables`；部分 ROM 要 `-w` |
| nat / mangle 表 | `iptables -w -t nat -L >/dev/null 2>&1; echo $?`；`iptables -w -t mangle -L >/dev/null 2>&1; echo $?` | `0` | 缺 `CONFIG_IP_NF_NAT` / `CONFIG_IP_NF_MANGLE` 直接 0/1 失败 |
| **TPROXY 目标**（核心） | `iptables -w -t mangle -N QY_PROBE && iptables -w -t mangle -A QY_PROBE -p tcp -j TPROXY --on-port 65533 --tproxy-mark 0x1/0x1 && echo OK; iptables -w -t mangle -F QY_PROBE; iptables -w -t mangle -X QY_PROBE` | 输出 `OK` | **这是唯一可靠的测试**：真的往内核写一条 TPROXY 规则（用户态 `libxt_TPROXY` + 内核 `xt_TPROXY` / `nf_tproxy` 都会在这一步暴露）。失败时看 stderr：`No chain/target/match by that name` = 缺内核模块；`Couldn't load match/target` = iptables 用户态没带扩展 |
| **REDIRECT 目标** | `iptables -w -t nat -N QY_PROBE && iptables -w -t nat -A QY_PROBE -p tcp -j REDIRECT --to-ports 65533 && echo OK; …cleanup` | 输出 `OK` | 降级方案要用 |
| **owner 匹配**（分应用） | `iptables -w -t mangle -A QY_PROBE -m owner --uid-owner 0 -j RETURN && echo OK` | 输出 `OK` | 缺 `xt_owner` 时 Root 分应用这一套不可用（TUN 模式的 `include-package/exclude-package` 不受影响） |
| socket 匹配（可选） | `iptables -w -t mangle -A QY_PROBE -m socket --transparent -j RETURN` | 输出 `OK` | 内核文档要求 TPROXY 配合 `NETFILTER_XT_MATCH_SOCKET`（不是所有方案都用，属于加分项） |
| **策略路由** | `ip rule add fwmark 0x51 table 2024 && ip route add local default dev lo table 2024 && echo OK; ip route del local default dev lo table 2024; ip rule del fwmark 0x51 table 2024` | 输出 `OK` | 测 `CONFIG_IP_MULTIPLE_TABLES`；TPROXY 必需 |
| IPv6 规则 | `ip6tables -w -t mangle -L >/dev/null 2>&1; echo $?`；`ip -6 rule show >/dev/null 2>&1` | `0` / 有输出 | 决定 IPv6 走 TPROXY 还是让 IPv6 直通（防泄漏要关） |
| nftables（了解） | `command -v nft; nft --version; nft list ruleset >/dev/null 2>&1` | 通常不存在 | 安卓基本没有 `nft` 命令；有也只有在 `nft list ruleset` 成功时才算可用 |
| 内核编译项（参考） | `zcat /proc/config.gz 2>/dev/null \| grep -E 'CONFIG_(NETFILTER_XT_TARGET_TPROXY\|NETFILTER_XT_MATCH_OWNER\|NETFILTER_XT_TARGET_REDIRECT\|NETFILTER_XT_MATCH_SOCKET\|IP_NF_MANGLE\|IP_NF_NAT\|NF_TABLES\|TUN\|IP_MULTIPLE_TABLES)='`；没有 `/proc/config.gz` 就 `ls /sys/module/xt_TPROXY 2>/dev/null` | 仅供参考 | 很多安卓内核没开 `CONFIG_IKCONFIG_PROC`，**没有 `/proc/config.gz` 不代表不支持**——以上面的实测插入为准 |
| VpnService 权限（免 Root 路径） | Kotlin `VpnService.prepare(context) == null` | null = 已授权 | 免 Root TUN 前置 |
| 内核实测 | `GET /version` + 配置里 `tproxy-port` 后 `ss -lnt`/`/configs` 看端口监听 | 端口在听 | 「内核就绪」才装规则 |
| 系统信息（缓存键） | `getprop ro.build.version.release`、`uname -r`、`getprop ro.build.fingerprint`、root 管理器版本 | — | 变了就重新探测 |

### 7.2 探测结果模型（建议放 `core/root/CapabilityProbe.kt`）

```
data class CapabilityReport(
  val probedAt: Long, val fingerprint: String,       // uname -r + build fingerprint + root manager
  val root: Boolean,
  val tunDevice: Boolean,                             // /dev/tun 或 /dev/net/tun
  val iptables: Boolean, val iptablesNat: Boolean, val iptablesMangle: Boolean,
  val tproxyTarget: Boolean,                          // 关键
  val redirectTarget: Boolean,
  val ownerMatch: Boolean,
  val socketMatch: Boolean,
  val policyRouting: Boolean,                         // ip rule + ip route local
  val ipv6Firewall: Boolean,
  val nftables: Boolean,
  val vpnServicePrepared: Boolean,
  val details: Map<String, String>,                   // 每条原始错误，给诊断日志
) {
  // 推荐模式（按用户偏好 + 能力取交集）
  val supportedRootModes: List<RootNetMode>  // TPROXY / REDIRECT / HYBRID_TUN_AUTO_REDIRECT / TUN_DIRECT
}
```

- 探测只在「首次 Root 连接 / 系统升级后 / 手动点『重新检测』」时跑，结果缓存到 DataStore；每次连接前只做轻量复核（`iptables -w -t mangle -L` 能跑通 + 内核端口在听）。
- 探针全程只增删自己的 `QY_PROBE` 链，**不碰任何系统链**。

### 7.3 安全自动回退阶梯（「选了 TPROXY 但手机不支持 → 自动换 TUN，并说清楚」）

```
用户选择：TPROXY（Root）
  │
  ├─ 0. 配置预检：mihomo -t -d <candidateDir> -f <candidate.yaml>（见第 10 节）
  │       失败 → 不重启当前连接，直接告诉用户哪一行错了
  │
  ├─ 1. 能力探针（缓存/复核）
  │       tproxyTarget=false 或 policyRouting=false → 记录原因，跳到 4（TUN 直开）
  │
  ├─ 2. 启动内核（tproxy-port: 7893），等 GET /version 成功 + 端口在听（最多 8s）
  │       失败 → 清理 → 跳到 4
  │
  ├─ 3. 装规则（后装）：
  │       a) 清残留 QY_PROXY 链 / 旧 ip rule（幂等）
  │       b) ip rule add fwmark <mark> table 2024; ip route add local default dev lo table 2024
  │       c) mangle QY_PROXY：内网 RETURN → 自身包名 uid RETURN → mark RETURN → DNS(53) 处理 → tcp/udp TPROXY
  │       d) 挂到 OUTPUT 和 PREROUTING
  │       e) 自检：ip rule 存在、iptables -S 有链、内核 /connections 能增（或 curl 经代理 204）
  │       任一步失败 → 回滚（删链/删 rule）→ 跳到 4
  │
  └─ 成功：statusText = "Root · TPROXY（TCP+UDP）· 热点可用 · mihomo vX"
           看门狗：内核每 2s 检查；内核异常退出/停止 → 先删规则再报错

 4. 回退 TUN 直开（auto-route: true）：先删 TPROXY 规则 → 写 tun 配置 → 重启内核 → /version
       失败 → 5
 5. 回退 免 Root VpnService TUN（有 JNI 内核后）或 Mixed 7890（最后兜底，界面明确写「仅端口代理，未接管全机流量」）
       每次回退都写 DiagLog + 状态文本显示「已自动回退到 XXX（原因：TPROXY 不支持 / 缺 xt_TPROXY）」
```

- **「后装先删」原则**：规则是最后装的、最先删的；停内核 / 内核崩 / App 崩溃 / 关机（模块 `service.sh` 开机先清残留）都不会留下黑洞规则。
- **失败也算诚实**：界面和远程 `status` 都要能看到「当前模式 = 回退后的真实模式 + 回退原因」，不要显示用户选的模式。

### 7.4 各模式注入的 mihomo 配置片段（对照 `MihomoEngine.buildRuntimeYaml()`）

| 模式 | 需要注入的字段 | 现在有没有 |
| --- | --- | --- |
| 免 Root TUN（失败时） | 用的是库内 `startTUN` 参数；YAML 里 `tun.enable: false`（或由库接管） | ❌ 没有（现在只给 7890） |
| 免 Root Mixed | `mixed-port: 7890`、`allow-lan`/`bind-address` | ✅ 有（第 617–627 行） |
| Root TUN 直开 | `tun.enable/stack/auto-route/auto-detect-interface/dns-hijack/route-exclude-address/exclude-package` | ✅ 有（第 629–646 行） |
| Root TPROXY | `tproxy-port: 7893`（+ `routing-mark` 可选，给内核出站打标）；**不能**同时 `tun.enable: true` | ❌ 没有 |
| Root REDIRECT | `redir-port: 7892`（仅 TCP） | ❌ 没有 |
| Root Hybrid TUN+auto-redirect | `tun.enable: true` + `auto-route: true` + `auto-redirect: true`（+ `route-exclude-address`） | ❌ 只差 `auto-redirect` 一行 + 开关 |
| 所有 Root 模式 | `dns.enable` + `dns-hijack`（TPROXY/REDIRECT 时不靠 `tun.dns-hijack`，要靠 iptables 把 53 端口转给 mihomo 的 DNS 监听 `dns.listen: 1053`） | ⚠️ 现在 `YamlExporter` 不写 `dns.listen` |

---

## 8. Android 系统层差距清单（逐项：现在 vs 成熟做法）

| # | 项目 | 轻羽现状（证据） | 成熟做法（来源） | 优先级 |
| --- | --- | --- | --- | --- |
| 1 | **免 Root 真 VPN** | 占位 TUN 无路由无 DNS（`QingyuVpnService.kt:252-268`） | `establish().detachFd()` → JNI → 内核 `sing_tun(FileDescriptor)` + `protect(fd)`（CMFA/FlClash/SFA/NekoBox） | **P0** |
| 2 | **Root TPROXY/REDIRECT/Hybrid** | 无（`RootManager.kt:157-172` 只是文本） | BFR `box.iptables` 多链 + `fwmark` + `ip rule/route`；或 mihomo `auto-redirect` | **P0** |
| 3 | **能力探针 + 自动回退** | 无 | 见第 7 节 | **P0** |
| 4 | **配置预检（`-t`）** | 无：`start()` 先 `stopInternal()` 再写新配置启动，坏配置会把在用隧道打断（`MihomoEngine.kt:165-235`） | `mihomo -t -d dir -f config.yaml`（退出码 0/1；`main.go` 的 `testConfig`）；通过才切换 | **P0** |
| 5 | **分应用代理** | 只有 5 个写死示例 App（`Defaults.kt:145-151`）+ `appBypass` map；只在占位 TUN 里 `addDisallowedApplication`（`QingyuVpnService.kt:260-265`）；UI 是固定列表（`SettingsSubpages.kt:319-351`），没有"读取已安装应用" | CMFA 三档 `AcceptAll/AcceptSelected/DenySelected` + `AccessControlActivity`（按 INTERNET 权限过滤）；SFA/NekoBox/v2rayNG 白/黑名单；BFR `package.list.cfg` + uid | **P1** |
| 6 | **快捷磁贴** | 无 `TileService`（Manifest 只有 MainActivity + 4 个 alias + 2 个 service + BootReceiver） | SFA `bg/TileService.kt`（锁屏 `unlockAndRun`）；v2rayNG `QSTileService`（显示当前节点名）；CMFA 外部 Intent（`ACTION_TOGGLE_CLASH`） | **P1** |
| 7 | **通知栏实时速度 + 断开** | 有通知（`vpn_channel_name`/`vpn_action_stop` 断开按钮），但文本只有「模式 · mihomo 版本 运行中」，**没有实时上下行速率/流量**（`QingyuVpnService.buildNotification()`） | 成熟客户端通知栏显示实时 ↑↓ 速度、流量、当前节点 | **P1** |
| 8 | **前台服务 / Doze / 电池** | `specialUse` + `FOREGROUND_SERVICE_SPECIAL_USE` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` ✅（Manifest 151–162）；`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 已声明；无 `onTimeout` 处理（specialUse 无 6h 限制） | `startForeground` 包 try/catch（Android 14+ 可能抛 `ForegroundServiceStartNotAllowedException` 等）；specialUse subtype 写清用途（我们已写）；Android 15/16 继续保留 | P1（加固） |
| 9 | **网络变化处理** | 只有 `QingyuRemoteService` 注册了 `ConnectivityManager.NetworkCallback` 用来唤醒心跳；**`QingyuVpnService` 没有任何网络监听**，Wi-Fi↔5G 切换后 TUN 不重配、DNS 不刷新 | v2rayNG `connectivity.requestNetwork` + `setUnderlyingNetworks`；NekoBox `DefaultNetworkListener` + `updateUnderlyingNetwork`；SFA `DefaultNetworkMonitor` | **P1** |
| 10 | **VpnService Builder 细节** | 只有 `setSession/setMtu(1500)/addAddress`（`QingyuVpnService.kt:253-257`）；缺 `addRoute`、`addDnsServer`、`setHttpProxy`、`setMetered(false)`、`setConfigureIntent`、`allowBypass()`、`setUnderlyingNetworks`、IPv6 | 见第 3.4 节 | **P0/P1** |
| 11 | **进程隔离（`:bg`）** | VpnService / RemoteService 都没写 `android:process`，和 UI 同一个进程；UI 进程被杀/崩，隧道一起没 | NekoBox `:bg` 独立进程；CMFA 服务独立进程；SFA `BoxService` + IPC | P1 |
| 12 | **开机自启 VPN** | `BootReceiver` 只按 `remoteEnabled` 拉起远程诊断服务（`BootReceiver.kt`），不自动连 VPN | 可做「上次连接则开机自动连」开关（Root 模式可直接 `service.sh` 起内核；免 Root 需系统 Always-on VPN 或用户解锁后启动） | P1 |
| 13 | **Always-on VPN 兼容** | `QingyuVpnService` 没处理 `SERVICE_INTERFACE` 的 `onStartCommand(null)` 分支（`intent?.action` 为 null 会走 else → `startVpn(RunMode.fromKey(null))` → VPN 模式，基本可用）；`onBind` 未覆写（基类会处理 `SERVICE_INTERFACE`） | FlClash 在 `onStartCommand` 里检测 `SERVICE_INTERFACE` 的 Always-on 启动并恢复 Core；v2rayNG/v2rayNG 处理 `onRevoke`/Always-on 重启 | P2 |
| 14 | **GeoIP/GeoSite/ASN 离线兜底 + 自动更新** | 无 assets；`geox-url` 只有在用户填了 `general.geoIpUrl/asnUrl` 才写（`MihomoEngine.kt:557-560,663-667`）；没写 `geo-auto-update` / `geo-update-interval` / `geodata-loader` | CMFA 启动时把内置 geo 文件解压到 `clashDir`，并允许导入 `.metadb/.dat/.mmdb`；mihomo 缺文件会自动从 `geox-url` 下（默认 jsDelivr，国内常被墙）→ 首次启动可能失败（mihomo issue #836、#1572） | **P1** |
| 15 | **DNS 防泄漏 / fake-ip-filter / NTP / 连通性检测** | `YamlExporter` 只写 `enable/enhanced-mode/ipv6/nameserver/nameserver-policy/fake-ip-filter`（第 215–251 行）：**没有 `default-nameserver`、`fallback`、`fallback-filter`、`proxy-server-nameserver`、`respect-rules`、`dns.listen`**；`fake-ip-filter` 只有用户 `dns.realIp`（默认模板里只有 msftconnecttest/msftncsi/stun）；**非 Root 模式完全没有 DNS 劫持**（占位 TUN 没 `addDnsServer`） | DNS 防泄漏标准配方：`default-nameserver`（纯 IP）、`nameserver`、`proxy-server-nameserver`（解析节点域名）、`fallback` + `fallback-filter: {geoip: true, geoip-code: CN}`、`respect-rules`、`fake-ip-filter` 加 `connectivitycheck.gstatic.com`、`captive.apple.com`、`+.msftconnecttest.com`、`+.msftncsi.com`、`time.*.com`/`ntp.*.com`/`pool.ntp.org`、`+.stun.*.*`、`*.lan`、`localhost.ptlogin2.qq.com`（模板里已有一部分） | **P0/P1** |
| 16 | **`sniffer`** | ✅ 已有注入（`MihomoEngine.kt:652-662`：TLS 443/8443、HTTP 80/8080-8880） | 可加 `override-destination: true`、QUIC sniff、`force-dns-mapping` | P2 |
| 17 | **订阅/节点域名防环** | 没有 `proxy-server-nameserver`；`dns-hijack` 下节点域名解析可能走 nameserver（DoH）→ 若 DoH 走代理会环 | mihomo 文档建议 `proxy-server-nameserver` 用国内直连 DNS | **P1** |
| 18 | **QUIC / UDP 443 处理** | 规则页可手动加 `AND,((NETWORK,UDP),(DST-PORT,443)),REJECT`；`YamlExporter` 支持 `disableUdps` | 可做一键「禁 QUIC」开关 | P2 |
| 19 | **Deep link / 文件打开** | ✅ `qingyu://on|off|mode|import|node|update` + `.yaml/.yml/.conf` 文件打开（Manifest 已注册） | 可加 `clash://install-config?url=` 兼容（CMFA/FlClash 生态常见） | P2 |
| 20 | **`external-controller` 安全** | ✅ 只绑 `127.0.0.1:9090` + 随机 48 hex secret + `network_security_config` 只放行 `127.0.0.1/localhost` 明文 | 保持；注意 `allow-lan: true` 时 `mixed-port` 暴露到局域网（没有认证）——提示用户 | 保持 |
| 21 | **MCP 本机端口 2729** | 只保存配置，不监听（README 已写明） | Phase 2 | P2 |
| 22 | **MITM / 脚本** | 只保存配置不执行 | Root 模块 + MITM 进程 + QuickJS（见第 5、6 节） | P2 |

---

## 9. 内存 / APK 体积 / 性能

| 项 | 轻羽现状 | 成熟做法 | 建议 |
| --- | --- | --- | --- |
| 内核形态 | 官方 68 MB 可执行文件（`libmihomo.so`，gz 24.0 MB）压缩进 APK，安装时 `extractNativeLibs` 解压到 `nativeLibraryDir`（占内部存储 ~68 MB） | CMFA：`libclash.so`（c-shared，约 40 MB/ABI）；FlClash：Rust `libconcord.so`；SFA/NekoBox：`libbox` gomobile | 走 B 路线后改成 c-shared `.so`（体积会下降一些，且可在进程内用）；**如果继续用可执行文件**，至少保持只有 arm64、R8 已开（✅） |
| APK 大小 | 0.2.1 发布包 25.98 MB（因为我们只有 arm64 + R8 + 内核 gz 压缩） | FlClash arm64 49.9 MB、CMFA arm64 50.1 MB、v2rayNG arm64 32.5 MB（都**按 ABI 分包**，universal 包 131.6 MB / 71.9 MB） | **我们的下载体积已经比同行小**；`android:extractNativeLibs="true"` 是 exec 内核必须的，不要改 |
| 内存 | 没有任何 Go 内存限制；`geodata-loader` 没设；`geodata-mode` 没设（默认 mmdb）；Android 13 上 mihomo 空载 60 MB+、浏览可到 125 MB（mihomo issue #1438） | `GOGC=50` + `GOMEMLIMIT=64~96MiB`（mihomo lowmem 实践、FlClash/libmihomo 的 `memory-limit-mb`）；`geodata-loader: memconservative`（新版本默认）；`geodata-mode: false` 用 mmdb | 进程启动时设置 `GOMEMLIMIT`/`GOGC` 环境变量（exec 方式可在 `ProcessBuilder.environment()` 里设；库方式用库参数）；YAML 注入 `geodata-loader: memconservative` |
| 配置/规则规模 | `RuntimeGuardrails` 等大量字符串扫描（O(n) 多次 split），规则多时启动慢 | — | 问题不大；`-t` 预检本身也是一次解析 |
| 16 KB page | 可执行文件不受影响；但 in-process `.so`（B 路线）需要 **16 KB page 对齐**（`libmihomo-android` README 标注已 16 KB page-aligned；Android 15 新机已有 16 KB 页） | CMFA/libmihomo-android 已 16 KB 对齐 | B 路线选型时确认对齐 |
| 后台保活 | 远程服务（`START_STICKY`）+ Root 守护 + 通知；VPN 服务 `START_STICKY` | 同 | 补「`onTaskRemoved` 不杀服务」「网络变化重连」「电池优化引导」 |

---

## 10. 配置校验与防呆（坏配置绝不能打断在线隧道）

- **现状问题**：`MihomoEngine.start()` 第一行就是 `if (active || …) stopInternal()`（第 165 行）——用户改了一份坏配置点「重连」，**先把你正在用的隧道停了**，再起新的；新配置失败 → 断网。虽然有 `RuntimeGuardrails.preflightDecision` 拦「0 节点 / 全示例节点」，但**它不解析 YAML 语法/引用错误**（比如策略组引用了不存在的节点名、`type` 拼错、空 `proxy-groups` 循环，这些 mihomo 加载才报）。
- **正确做法**：
  1. 生成运行时 YAML 后写到**候选目录**（`filesDir/mihomo/check/config.yaml`，带同样的 `-d` 相对路径资源或复制一份 ruleset/providers）；
  2. 执行 `mihomo -t -d <checkDir> -f <checkYaml>`（官方 `-t`：成功打印 `configuration file … test is successful` 退出 0；失败打印错误退出 1；注意**可能联网**下载 geo，建议 `-t` 时配国内可用的 `geox-url` 或已内置 geo，避免校验卡 90 秒超时）；
  3. 退出码 0 → 才做「停止旧内核 → 启动新内核」；退出码非 0 → **不动旧内核**，把最后几行错误原文显示给用户 + 写 DiagLog；
  4. B 路线（进程内库）后，保留一个 `mihomo` 可执行文件只用于 `-t` 校验，或者用库导出的 `executor.Parse`（CMFA 的 Go 侧有 `test` 能力）；最差也要「新配置先起在**另一个端口/临时工作目录**的独立进程上跑 `/version` 验证」，通过再切换。
  5. **热更内核同理**：下载新内核后先用新内核 `-t` 校验现有配置，通过再换。
- `-t` 的边界（官方/社区说明）：只证明「内核读得懂配置」，不证明节点能连、DNS 能解、端口不冲突（端口冲突是启动时才报）。所以 `-t` 通过后仍保留现有「`/version` 轮询 + 失败返回真实错误」的做法。

---

## 11. P0 / P1 / P2 路线图（给 0.4.0 直接照排）

### P0（0.4.0 必须做完：把「真 VPN」和「不砖机」两条底线立住）

| # | 任务 | 涉及文件 | 验收标准 |
| --- | --- | --- | --- |
| P0-1 | **免 Root 真 VPN（mihomo c-shared/JNI）**：接入 `libclash.so`（CMFA `android-real` 分支自编 或 `oviron/libmihomo-android` AAR），`VpnService` 完整 `Builder`（路由/私网绕过/DNS/MTU 9000/分应用/`setMetered`/`setConfigureIntent`/IPv6 开关），`establish().detachFd()` → `startTUN(fd, protect, …)`；失败回退 Mixed 模式并明确提示 | `core/vpn/QingyuVpnService.kt`、新 `core/engine/MihomoJni.kt`、`core/engine/MihomoEngine.kt`、`app/build.gradle.kts`、`.github/workflows/build-apk.yml` | 真机免 Root 连接后，浏览器不设代理能开网页（`/connections` 有流量），Wi-Fi↔5G 切换不断，`protect(fd)` 生效无回环 |
| P0-2 | **运行时能力探针 + 自动回退阶梯**（第 7 节） | 新 `core/root/CapabilityProbe.kt`、`core/vpn/QingyuVpnService.kt`、`ui/screens/RootModeScreen.kt` | 探针报告落盘+界面可见；TPROXY 不支持时自动回退 TUN 且状态文本/日志写明原因 |
| P0-3 | **Root 模式真正落地 TPROXY（+ 降级 REDIRECT、可选 Hybrid `auto-redirect`）**：`tproxy-port: 7893` / `redir-port: 7892` / `tun.auto-redirect`；自写 `QY_PROXY` iptables 链（内网 RETURN、自身 uid RETURN、mark RETURN、DNS、TCP+UDP TPROXY、OUTPUT+PREROUTING）；「后装先删」+ 开机清残留 + 退出/崩溃清规则 | `core/engine/MihomoEngine.kt`、新 `core/root/RootNetRules.kt`、`core/root/RootManager.kt`、`res/raw/` 模块脚本 | Root 真机 TPROXY 下 TCP+UDP 全走代理、热点设备也能用；停内核 3 秒内规则清空、整机恢复直连；崩溃后重启不黑洞 |
| P0-4 | **配置预检 `-t` + 不打断在线隧道**（第 10 节） | `core/engine/MihomoEngine.kt`、`core/engine/RuntimeGuardrails.kt` | 坏配置重连时旧隧道不断，界面显示 mihomo 原文错误；好配置切换 < 2 秒 |
| P0-5 | **DNS 防泄漏 + Geo 兜底**：`default-nameserver`（IP）、`proxy-server-nameserver`、`fallback`+`fallback-filter`、`fake-ip-filter` 补系统连通性/NTP/STUN 域名、`dns.listen`；`geodata-loader: memconservative`；首次启动从内置打包的 `geoip.metadb`+`geosite.dat`（或 CI 打包进 assets 并在首启解压，学 CMFA `MainApplication` 释放 geo 文件）；`geo-auto-update: true` + 国内可用 `geox-url` 镜像序列 | `core/loon/YamlExporter.kt`、`core/engine/MihomoEngine.kt`、`core/loon/DefaultTemplate.kt`、`app/src/main/assets/`、CI workflow | 全新安装、国内网络、无代理状态首次连接不因 geo 下载失败；`dnsleaktest` 无泄漏 |

### P1（0.4.x：像成熟 App 一样好用）

| # | 任务 | 要点 |
| --- | --- | --- |
| P1-1 | **协议补全** | `UriParser`：`ssr / tuic / anytls / hysteria(v1) / socks5 / http` URI；`ss` 的 `plugin`；`vless/trojan` 的 `serviceName / fp / allowInsecure / xhttp`。`YamlExporter`：所有类型的完整凭据字段、`xhttp-opts`、`h2-opts/http-opts`、`encryption`、username、ss 插件。`LoonConfConverter`：**修 `hysteria` v1 被写成 `hysteria2` 的 bug**、加 `tuic`、放开 `xhttp`、Surge `.conf` 专门检测。`EXPORTABLE_TYPES` 对齐 mihomo。 |
| P1-2 | **分应用代理真做** | 读 `PackageManager` 已安装应用（有 `QUERY_ALL_PACKAGES` 权限）；白名单/黑名单/全部三档；免 Root → `Builder.addAllowedApplication/addDisallowedApplication`；Root TUN → `include-package/exclude-package`；Root TPROXY → `-m owner --uid-owner`（解析 `packages.xml`，支持多用户 `user:package`）；界面替换成真实列表（`SettingsSubpages.kt:319`）。 |
| P1-3 | **快捷磁贴 + 通知增强** | 新 `core/vpn/QingyuTileService.kt`（Manifest `<service android:permission="android.permission.BIND_QUICK_SETTINGS_TILE">` + `android.service.quicksettings.action.QS_TILE`）；通知栏每秒刷新 ↑↓ 速度 + 当前模式/节点 + 断开按钮。 |
| P1-4 | **生命周期与网络跟随** | `VpnService` 注册 `ConnectivityManager.NetworkCallback` 更新 `setUnderlyingNetworks`、网络切换后重验 DNS/规则；`onTaskRemoved` 保持服务；`startForeground` try/catch；可选「开机自动连接」；`allowBypass`/`setHttpProxy` 开关；`VpnService` 独立 `:bg` 进程（或至少把内核运行放独立进程）。 |
| P1-5 | **Root 标准模块化** | 把 `/data/adb/service.d/99-qingyu-remote.sh` 升级为标准模块 `/data/adb/modules/qingyu/`（`module.prop` + `service.sh` 托管内核/看门狗/规则/日志轮转 + `boot-completed.sh` + `action.sh`（重启内核/重载规则）+ `uninstall.sh` + `webroot/` 可选 WebUI）；`post-fs-data.sh` 做 **Android 14+ APEX 系统 CA 挂载**（tmpfs + `mount --bind /apex/com.android.conscrypt/cacerts`，`service.sh` 校验 + 补挂已运行进程）；旧 `service.d` 保留兼容并迁移。 |
| P1-6 | **跨生态解析补强** | sing-box JSON 子集解析；QX `.conf` 段识别；`.sgmodule/.lpx` 的 `[Rule]` 可转 mihomo 规则；导出支持 `rule-providers` 的 `domain/ipcidr` + `format: mrs` 与 `sub-rules`；导入 Loon `[General]` 的 `geoip-url/ipasn-url` 自动写入 `general`。 |
| P1-7 | **内存与日志** | `GOMEMLIMIT`/`GOGC`；`geodata-loader: memconservative`；Root 日志轮转；`/connections` 轮询降频（现在 2s 一次）省电。 |

### P2（0.5.x：生态和长尾）

- `wireguard / snell / mieru / naive / ssh` URI 与导出；`[Proxy Chain]`→`dialer-proxy`；`clash://install-config` 深链；`resource-parser`（Sub-Store/subconverter 前置转换）真正可用；`sniffer` 加 `override-destination`/QUIC；一键禁 QUIC；MCP 本机端口 2729 + WebUI；MITM 进程 + QuickJS 脚本（Root）；Always-on VPN 细节；`onRevoke` 提示；模组 WebUI 管理页；桌面端（不在范围）。

---

## 12. 证据与来源汇总

### 12.1 轻羽代码（本次逐行读过的文件，均在 `projects/qingyu/android/app/src/main/` 下）

| 文件 | 关键发现 |
| --- | --- |
| `AndroidManifest.xml` | 权限齐（INTERNET/ACCESS_NETWORK_STATE/FOREGROUND_SERVICE/FOREGROUND_SERVICE_SPECIAL_USE/POST_NOTIFICATIONS/REQUEST_INSTALL_PACKAGES/QUERY_ALL_PACKAGES/RECEIVE_BOOT_COMPLETED/REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）；`QingyuVpnService`、`QingyuRemoteService` 都是 `specialUse`，**没有 `android:process`**；**没有 `TileService`**；`BootReceiver` 只收 `BOOT_COMPLETED/QQUICKBOOT_POWERON` |
| `java/.../core/vpn/QingyuVpnService.kt` | `establishPlaceholderTun()`（252–268）无路由/无 DNS；通知无速率（`buildNotification()`）；全流程协程 + `lifecycleMutex`（v0.3.3 已改好） |
| `java/.../core/engine/MihomoEngine.kt` | Root tun 注入（629–646）；免 Root 只 mixed-port（648）；sniffer（652–662）；geox-url（663–667）；`start()` 先停旧进程；无 `-t`；无 auto-redirect/tproxy-port/redir-port |
| `java/.../core/engine/CoreUpdater.kt` | 热更内核 = 下载可执行文件到 `filesDir/mihomo/core/mihomo`；非 Root 不能 exec（靠回落内置）——B 路线后需改造 |
| `java/.../core/engine/RuntimeGuardrails.kt` | 防自断联（tun.exclude-package 含 `cc.tanin.qingyu` + 置顶中继 DIRECT 规则）；预检只数节点；无 YAML 语法/引用校验 |
| `java/.../core/root/RootManager.kt` | `buildTproxyPlan()`（157–172）与 `buildCaMountPlan()`（144–154）只是文本；计划本身缺防环/热点/DNS/IPv6/清理；CA 运行时挂载无效 |
| `java/.../core/remote/RootDaemonInstaller.kt` | 往 `/data/adb/service.d/99-qingyu-remote.sh` 写通用脚本（不是标准模块） |
| `java/.../core/parser/UniversalResourceParser.kt` | `URI_SCHEMES`（97）、`EXPORTABLE_TYPES`（102）、`mapClashKvToNode`（约 530–580）、`parseQuantumultX`、`parsePluginOrModule`（只统计） |
| `java/.../core/loon/UriParser.kt` | `parseLine`（66–75）只支持 5 种；`ss` 丢 plugin（147–148）；vless/trojan 缺 `serviceName/fp/allowInsecure`；`NodeItem` 无 username / transport 细节字段 |
| `java/.../core/loon/YamlExporter.kt` | `proxyEntryLines`（60–170）字段缺口；DNS（215–251）缺 default-nameserver/fallback/proxy-server-nameserver/listen；tun（256–270）；`rule-providers` 只 classical/yaml |
| `java/.../core/loon/LoonConfConverter.kt` | `hysteria`→`hysteria2`（1476）；无 `tuic` 分支；xhttp 跳过（1691）；`[Rewrite]/[Script]/[MITM]/[Plugin]/[Map Local]` 只警告 |
| `java/.../core/loon/DefaultTemplate.kt` | 默认模板已有 fake-ip-filter 少量域名、default-nameserver、fallback（但 `YamlExporter` 生成时不会带上这些字段） |
| `java/.../core/model/Defaults.kt` | `sampleApps` 5 个写死示例；`rootOptMeta` 诚实标注 TPROXY 未实现 |
| `java/.../ui/screens/SettingsSubpages.kt` | `PerAppScreen` 固定 5 行（319–351） |
| `app/build.gradle.kts`、`.github/workflows/build-apk.yml` | `versionName 0.3.6/14`、`useLegacyPackaging=true`、`extractNativeLibs=true`、`abiFilters arm64-v8a`、CI 拉 `mihomo-android-arm64-v8-${MIHOMO_VERSION}.gz` 解压为 `jniLibs/arm64-v8a/libmihomo.so` |

### 12.2 外部来源（按主题）

- **mihomo TUN / 传输 / 出站 / 规则集**：
  - TUN 文档：<https://wiki.metacubex.one/en/config/inbound/tun/>、<https://github.com/MetaCubeX/Meta-Docs/blob/main/docs/config/inbound/tun.md>
  - `tun.go`（v1.19.35，含 `file-descriptor`）：<https://github.com/MetaCubeX/mihomo/blob/v1.19.35/listener/config/tun.go>
  - 端口（`redir-port`/`tproxy-port` 仅 Linux/Android）：<https://wiki.metacubex.one/config/inbound/port/>
  - 传输层（`xhttp-opts` 等）：<https://wiki.metacubex.one/en/config/proxies/transport/>
  - 出站配置样例/类型：<https://github.com/MetaCubeX/mihomo/blob/Meta/docs/config.yaml>、<https://clashpark.com/config/protocols/>
  - rule-providers / mrs / behavior：<https://wiki.metacubex.one/en/config/rule-providers/>、<https://github.com/MetaCubeX/Meta-Docs/blob/main/docs/config/rule-providers/content.md>
  - `iptables:` 块只在 `GOOS == linux` 生效：<https://raw.githubusercontent.com/MetaCubeX/mihomo/Meta/hub/executor/executor.go>、<https://core-tutorial.everywhere-proxy.com/mihomo/iptables>
  - `-t` 配置校验：<https://github.com/MetaCubeX/mihomo/blob/Meta/main.go>、<https://mihomo.is/blog/config-test-cli/>
  - geo 自动下载/默认 jsDelivr/首次失败案例：<https://github.com/metacubex/mihomo/blob/v1.19.35/component/geodata/init.go>、<https://github.com/MetaCubeX/mihomo/issues/836>、<https://github.com/MetaCubeX/mihomo/issues/1572>、<https://github.com/MetaCubeX/meta-rules-dat>
  - 内存：<https://github.com/MetaCubeX/mihomo/issues/1438>、<https://github.com/F5GO/F5GO-Mihomo-stuff>、<https://githubhelp.com/Inceptzws/mihomo-lowmem>
- **非 Root TUN / JNI / fd**：
  - `mihomet/core`（官方安卓二进制非 Root TUN 失败原因 + 补丁）：<https://github.com/mihomet/core>
  - `oviron/libmihomo-android`（c-shared mihomo AAR，`Clash.startTUN(fd, …)`、`memory-limit-mb`、16 KB page）：<https://github.com/oviron/libmihomo-android>
  - CMFA `android-real`：<https://github.com/metacubex/clashmetaforandroid>
  - sing-tun 安卓 `packages.xml`：<https://github.com/SagerNet/sing-tun/blob/dev/packages_android.go>、<https://deepwiki.com/MetaCubeX/sing-tun/6-android-specific-features>
  - sing-box issue（file_descriptor + packages.xml 报错）：<https://github.com/SagerNet/sing-box/issues/4771>、<https://github.com/SagerNet/sing-box/issues/1848>
- **Root 模式**：
  - Box for Root：<https://github.com/taamarin/box_for_magisk>、<https://github.com/taamarin/box_for_magisk/blob/b514bbb5b016534f7b0f53bece913d9e9f1c030c/box/scripts/box.iptables>、<https://github.com/taamarin/box_for_magisk/blob/master/customize.sh>、<https://github.com/taamarin/box_for_magisk/blob/master/box_service.sh>、<https://deepwiki.com/taamarin/box_for_magisk>
  - mihomo auto-redirect 安卓分支：<https://github.com/metacubex/sing-tun/blob/v0.4.12/redirect_linux.go>、<https://github.com/MetaCubeX/mihomo/blob/v1.19.35/listener/sing_tun/server.go>
  - sing-box auto_redirect（安卓 root 完整支持、保留 mark 位）：<https://github.com/SagerNet/sing-tun/blob/dev/redirect_linux.go>、<https://www.clashpilot.net/blog/singbox-tun-auto-redirect-nftables/>
  - Linux TPROXY 内核文档（`NETFILTER_XT_MATCH_SOCKET` + `NETFILTER_XT_TARGET_TPROXY`、策略路由）：<https://docs.kernel.org/networking/tproxy.html>、<https://www.kernelconfig.io/CONFIG_NETFILTER_XT_TARGET_TPROXY>
  - KernelSU 模块指南（module.prop / 生命周期 / bootloop protection）：<https://kernelsu.org/guide/module.html>、<https://github.com/tiann/KernelSU/blob/main/website/docs/guide/module.md>、<https://kernelsu.org/guide/difference-with-magisk>
  - Android 14+ APEX 系统 CA：<https://github.com/AdguardTeam/adguardcert/pull/45>、<https://www.nccgroup.com/research/tool-release-magisk-module-conscrypt-trust-user-certs/>、<https://github.com/binbard/android-system-ca-overlay>、<https://github.com/nikakvo/Trust-User-Certs>、<https://github.com/pwnlogs/cert-fixer>、<https://github.com/gorkemgun/TrustAnyCert>
- **Android 14/15 前台服务**：<https://developer.android.google.cn/develop/background-work/services/fgs/service-types>、<https://dev.to/cjdarklord/android-14-foreground-services-the-specialuse-migration-that-saved-our-vpn-2df7>
- **跨生态转换**：Sub-Store <https://sub-store-org.github.io/doc/subscription/conversion> / <https://sub-store-org.github.io/doc/reference/formats> / <https://github.com/sub-store-org/Sub-Store/>；subconverter <https://github.com/tindy2013/subconverter>；subconverter-ng <https://github.com/Jungley8/subconverter-ng>；Loon 插件格式 <https://nsloon.bid/en/document/plugin>；Surge 模块段参考 <https://app.meowx.net/mitm/modules/>
- **对照客户端**：见第 2 节链接；FlClash `.agents/architecture.md`、CMFA `TunService.kt/Bridge.kt/main.c`、SFA/DeepWiki、NekoBox `VpnService.kt`、v2rayNG `V2RayVpnService.kt/QSTileService`。

---

> 本文档只做体检和路线图，**没有改动 `projects/qingyu/android/` 任何文件**（0.3.6 的 CI 照常跑）。0.4.0 开工时按第 11 节 P0 顺序照做即可。
