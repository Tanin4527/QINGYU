# 轻羽 Android（cc.tanin.qingyu）

「轻羽」原生安卓工程：与 `projects/qingyu/LOON-SPEC.md` 和 v0.8.1 原型（`projects/qingyu/prototype/index.html`）一一对齐，
用 Kotlin + Jetpack Compose 实现 iOS 27 Liquid Glass 界面、5 个底部 Tab 与全屏子页，并通过 **GitHub Actions** 自动打出可安装的 `.apk`。

> **诚实边界（v0.3.17+，版本号以 `app/build.gradle.kts` 为准）**
> - 工程可以干净编译、安装、打开，界面上的节点 / 策略 / 规则 / 订阅 / DNS / Host Map / Root 双模式 / 深链均可交互并持久化到 DataStore。
> - **已接入 MetaCubeX/mihomo（Clash.Meta）真内核**：CI 构建时下载官方 `v1.19.36` 的 android-arm64-v8 可执行文件，解压为 `jniLibs/arm64-v8a/libmihomo.so` 打进 APK；启动后以 `GET http://127.0.0.1:<控制器端口>/version`（Bearer 随机 secret）验证内核真实在跑才显示「已连接」；控制器端口默认 `9090`，冲突时自动切换空闲端口并落盘 `api.port`，实际端口以落盘值为准，不再写死 9090。
> - **端口说明（当前基线）**：本机代理端口来自通用设置 `wifiHttpPort` / `wifiSocks5Port`（见下方免 Root 模式说明）；控制器端口默认 `9090`、冲突时自动切空闲端口并落盘 `api.port`。文档与脚本不要再写死 9090 或 7890。
> - **Root 模式**：`su -c` 以 root 运行 mihomo，`tun.enable: true`（`stack: mixed` · `auto-route` · `auto-detect-interface` · `dns-hijack any:53`）直开 `/dev/tun`，不占用系统 VPN 槽位；**TPROXY 透明代理（iptables）尚未实现**——不再写入 `tproxy-port`、不执行任何 iptables 规则，Root 模式流量一律由 `/dev/tun` 接管（界面开关已禁用并标注「未实现」）。
> - **免 Root 模式**：mihomo 以应用进程运行，提供本机代理端口（来自通用设置 `wifiHttpPort` / `wifiSocks5Port`：两者有效且不同时分别注入 `port:` / `socks-port:`，相同或仅一个有效时注入单个 `mixed-port:`，都无效时回落默认 `mixed-port: 7890`）+ 本地控制器；`VpnService` 只建立无路由占位 TUN（`172.19.0.1/30`），**不接管系统流量**——官方 Android 二进制在非 Root 下无法读取 `/data/system/packages.xml` 构建 TUN 规则，全系统自动接管需要 Root 模式。
> - MITM / 系统级 CA 挂载 / QuickJS 改包脚本 / Rewrite 仍**只保存配置不执行**；MCP 不启动监听端口。
> - 演示数据全部是 `example.com` 占位，不含任何真实节点凭据；默认示例节点没有真实凭据，用示例配置点连接时 mihomo 会如实报错（诊断日志 / 弹窗展示真实错误），导入真实节点或订阅后才会真正转发。
> - 连接后测速（`GET /proxies/{node}/delay`）、切换节点（`PUT /proxies/{group}`）、实时流量（`/traffic`）、连接列表（`/connections`）均为 mihomo 控制器真实数据；未连接时测速仍为本地估算，日志里如实标注。
> - **节点 / 规则 / DNS 的修改在下次连接时生效**（运行时只有策略组成员与分流模式可即时通过控制器切换）。
> - **v0.2.2 自定义 Clash YAML**：可把机场 Clash / Mihomo YAML（下载或粘贴）存到 `filesDir/mihomo/custom_config.yaml` 并作为内核基础配置；运行时仍会注入 `external-controller` / `secret` / `mixed-port` / `allow-lan` / Root `tun`，保证仪表盘、实时连接、策略切换与远程中继照常工作。
> - **v0.2.3 Loon .conf → mihomo 转换 + 多配置档案 + 本地文件导入 + 默认模板**：自动识别 Loon `.conf` 并转换为 mihomo YAML（节点 / `[Remote Proxy]` → `proxy-providers` / `[Remote Filter]` → `use` + `filter` / 策略组 / 规则 / `[Remote Rule]` → `rule-providers` / `[Host]` → `hosts` + `dns.nameserver-policy`），零静默丢弃：每条不支持的 Rewrite / Script / Plugin / MITM / Proxy Chain / 协议 / 参数都会列在导入页的转换提醒里。转换仅静态解析配置文本，**不验证远程订阅内容格式与真实节点连通性**（Loon 私有的 `.lsr` 规则集 / Loon 节点列表订阅可能不被 mihomo 直接读取，导入页会给出提醒）。
> - **v0.2.3 通用参数 → 高级路由与嗅探**：`策略切换时关闭连接`（切换后 `DELETE /connections`）、`SNI 辅助规则匹配 sniffer`（运行时注入 `sniffer:`）、`GeoIP / ASN 数据库 URL`（非空时注入 `geox-url:`）、`资源解析器 URL`（仅保存，不执行外部脚本）。自定义 YAML 运行期间，界面里的节点 / 规则页仍显示内置示例数据，实际转发完全按自定义 YAML。
> - **v0.3.0 订阅真实解析（修复真实事故）**：`SubscriptionFetcher` 主请求改带 `clash-verge/v1.7.7` UA，无法识别时自动换 `Loon/3.5.5` 重试一次；`UniversalResourceParser` 统一识别 Clash YAML / Base64（URL-safe、缺 `=`、换行折叠）/ 纯文本 URI / SIP008 JSON / Loon·Surge `[Proxy]` 行 / Quantumult X 行，解析为真实 `NodeItem`（`subId = sub.id`）替换旧节点，并在诊断日志记录格式与真实节点数（例：`订阅「Kitty」更新成功：解析出 32 个节点（Base64 订阅 · clash-verge/v1.7.7 · 13740 字节）`）。Clash YAML 订阅会顺带另存为配置档案（不自动激活）。
> - **v0.3.0 独立内核热更新**：Stable 走 `releases/latest` 302 取 tag、Alpha 走 `Prerelease-Alpha`，从 `expanded_assets` 解析 `mihomo-android-arm64-v8-*.gz`（不调用 api.github.com）；解压后校验 ELF 魔数 `\x7FELF` + 体积 → `chmod 755` → 原子替换为 `filesDir/mihomo/core/mihomo`。**生效边界**：Android 10+ 禁止从应用私有可写目录 execve —— Root 模式经 su 启动可用热更内核；免 Root 模式若启动失败会自动回落 APK 内置 `libmihomo.so`（诊断日志记录回落原因）。任何下载 / 校验失败都保留旧内核。
> - **v0.3.0 Tailscale 组网 / TLS 指纹 / auto-route**：Tailscale 仅在启用且校验通过时向运行时 YAML 注入 `type: tailscale` 出站（`qingyu-tailscale`，字段与官方文档一致；首次访问懒启动超时属正常）；`TLS Fingerprint` 写入 `global-client-fingerprint`（节点 `tls-profile` 优先）；`不作为默认路由` 写入 `tun.auto-route: false`。
> - **v0.3.0 AI / MCP**：Loon 3.5.5 风格设置页（启用 / 接入 / 功能权限 / 敏感权限）；授权 Key 复制后 2 分钟自动清空剪贴板、有效期选择为占位、一键重置；云端中继地址 `[secret]/mcp`（复用自建中继，无需 Tailscale）；客户端示例自动填入真实 URL + Key。**本机 MCP 端口 2729 的监听服务仍为 Phase 2**（当前只保存授权与权限开关），敏感权限（抓包 / 脚本 / MITM 管理）同样仅记录授权。
> - **v0.3.0 远程 `check_update`**：远程指令白名单新增 `check_update`（检查最新 Release，有新版发系统通知）。**中继侧还需在 `relay/index.js` 的 `COMMAND_TYPES` 加入 `check_update`**，否则中继会以 `invalid_command_type` 拒绝。
> - **v0.3.1 激活配置自动同步真实策略组 / 规则到界面**：`ProfileUiSync`（纯 Kotlin）从当前生效配置档案的 mihomo / Clash YAML 原文解析真实 `proxy-groups:`（含 `use:` 订阅名补进成员、`filter`、`url/interval/tolerance/strategy`，支持块风格与流风格）与 `rules:`（类型 / 匹配内容 / 策略目标 / `no-resolve`，`MATCH` 归一化为 `FINAL`），在激活档案、导入并启用、全文编辑生效档案、删除后自动切换、冷启动时自动写入 `AppState.groups / AppState.rules / groupSelections`，日志记录 `已同步策略组 N 个 · 规则 M 条到界面`；mihomo 运行中还会读取 `/proxies` 的实时 `now` 选择项；切回内置配置时恢复内置默认策略组 / 规则且保留已保存档案。**边界**：同步只从 YAML → 界面（单向），在策略 / 规则页对策略组或规则的编辑不会回写进 `custom_config.yaml`（以档案原文为准；需要持久修改请用「全文编辑」）；策略组成员里的真实节点名直接显示（不额外同步 `proxies:` 到节点页）。
> - **v0.3.2 五大防呆护栏**：运行时 YAML（内置与自定义档案统一）强制注入 `tun.exclude-package: cc.tanin.qingyu` 并把 `DOMAIN,qingyu-relay.tanin4527.workers.dev,DIRECT`（含用户自定义 relayUrl 主机）置顶到 `rules:`，杜绝「一开 TUN 就自断联」；启动前预检拦截 0 节点 / 0 providers、全示例占位节点（example.com / your-server / 空密码）与「只有 2 个节点而另有 32 节点的 Kitty」的档案，弹窗可一键切换到有节点的档案或仍然启动；诚实测速先查 `GET /proxies` 只对内核真实加载的节点发 `/delay`，0 命中时明确提示「当前内核加载的是「XXX」，不包含这 N 个节点」；Android 13+ 未授通知权限时软件更新页 / 设置页顶部一键引导，`check_update` 回执带 `notified:false` + `reason: notification_permission_denied`；TPROXY 诚实标注未实现。**边界**：预检只读配置文本（不验证节点连通性）；`tun.exclude-package` 与中继 DIRECT 规则只在重新启动内核后生效；节点列表来自订阅，不随配置档案自动切换。

---

## 多 AI / 开发者协作入口

> 当前代码基线：**v0.3.17+**（`versionName` / `versionCode` 以 `app/build.gradle.kts` 为准，当前 `0.3.17` / `25`）。以下文档面向人类开发者与多个 AI 编码代理，一起把轻羽推进到 v0.4 / v0.5。

| 文档 | 用途 |
| --- | --- |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | 代码地图（版本以 `app/build.gradle.kts` 为准）：包职责、启动 / 连接时序、运行时 YAML 管线、当前运行模式、`QingyuConfig` + `CoreAdapter` 多内核蓝图 |
| [`docs/TASK-BOARD.md`](docs/TASK-BOARD.md) | 可认领任务板：`v0.3.7` 热修 11 项 + 第三轮安全 / 协议关键项 `S-01`～`S-03`（`ROUND3`）/ `v0.4.0` 内核大改 / `v0.5.x` 终极互通（`ID / Status / Owner / Files Touched / Acceptance Criteria`） |
| [`docs/LANES-10.md`](docs/LANES-10.md) | **10 工位零冲突并行流水线**（Muse #01–#10）：10 个文件领地两两不相交的分支（`01`～`10`）、每工位 Goal / Exact Files Touched / 分支名 / PR 标题 / 验证命令 / 一键派工提示词 |
| [`CONTRIBUTING.md`](CONTRIBUTING.md) | 协作规则：单文件归属、分支与 PR、强制验证（`sanity_check` + `compileDebugKotlin` + `testDebugUnitTest`）、诚实规则、安全红线、只读 `/mcp` 诊断说明 |
| [`.github/PULL_REQUEST_TEMPLATE.md`](.github/PULL_REQUEST_TEMPLATE.md) | PR 检查清单 |
| [`docs/OPEN-SOURCE-BENCHMARK.md`](docs/OPEN-SOURCE-BENCHMARK.md) | 第一轮深度体检报告（对标 FlClash / CMFA / SFA / NekoBox / v2rayNG / Box for Root） |
| [`docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md`](docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md) | 第二轮深挖报告（真实 Issues / 源码显微镜 / 前辈避坑史 / 终极蓝图） |
| [`docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md`](docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md) | **第三轮硬核深挖报告**（安全攻击面 / 传输层字段级语义 / `.mrs` 与 QuickJS / 性能续航调优 / 真机 10 分钟验收清单） |
| [`docs/pr-check.yml.example`](docs/pr-check.yml.example) | 建议的 PR 检查 workflow（由维护者上传为 `.github/workflows/pr-check.yml`） |

开始干活前：先读 `CONTRIBUTING.md`，再从 `docs/TASK-BOARD.md` 认领一个「待认领」条目、把 Owner 写上再开分支；想并行开工就直接按 [`docs/LANES-10.md`](docs/LANES-10.md) 选一个工位（文件领地已切好，10 个工位互不碰同一个 Kotlin 文件）。

---

## 1. 环境与版本

| 项 | 版本 |
| --- | --- |
| Gradle | 8.10.2（CI 由 `gradle/actions/setup-gradle@v4` 提供，**无需提交 `gradle-wrapper.jar`**） |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.0.21（Compose Compiler 插件同版本、kotlinx.serialization 插件） |
| JDK | 17 (temurin) |
| compileSdk / targetSdk / minSdk | 35 / 35 / 26 |
| Compose BOM | 2024.11.00（Material 3 + material-icons-extended） |
| 仓库 | `projects/qingyu/android/` 整个目录作为 GitHub 仓库根目录 |

`applicationId = "cc.tanin.qingyu"`，`versionName = "0.3.17"`，`versionCode = 25`（以 `app/build.gradle.kts` 为准）（`minSdk 26 · targetSdk 35 · 仅 arm64-v8a`）。

---

## 2. 目录结构

```text
projects/qingyu/android/
├── .github/workflows/build-apk.yml     # GitHub Actions：push main / 手动触发 → sanity_check + assembleRelease(R8) + assembleDebug → 上传 app-release.apk / app-debug.apk
├── keystore/qingyu-debug.p12           # 确定性签名 key（与 0.1.0 debug 包同签名，release 可直接覆盖安装）
├── settings.gradle.kts                 # rootProject "qingyu-android" + include(":app")
├── build.gradle.kts                    # 顶层插件声明（AGP / Kotlin / Compose / Serialization）
├── gradle.properties
├── gradle/libs.versions.toml           # 版本目录（version catalog）
├── docs/                               # 项目文档目录
│   ├── ARCHITECTURE.md                # 代码地图与 0.4/0.5 蓝图
│   ├── LANES-10.md                    # 10 工位零冲突并行流水线（Muse #01–#10：分支 / 独占文件 / PR 标题 / 派工提示词）
│   ├── TASK-BOARD.md                  # 可认领任务板（ID / Status / Owner / Files Touched / Acceptance Criteria）
│   └── OPEN-SOURCE-ROUND3-DEEPDIVE.md # 第三轮硬核深挖报告（安全攻击面 / 传输层 / QuickJS / 性能调优 / 验收清单）
└── app/
    ├── build.gradle.kts                # 包名、SDK 版本、Compose、DataStore、Navigation、Serialization、OkHttp
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml         # 权限 / QingyuVpnService(BIND_VPN_SERVICE) / qingyu:// 深链
        ├── res/
        │   ├── values/{strings,colors,themes}.xml
        │   ├── mipmap-anydpi-v26/ic_launcher_{dark,light,glass,gold}.xml   # 4 套可切换自适应图标（activity-alias）
        │   ├── mipmap-{mdpi..xxxhdpi}/ic_launcher_*_{,round,fg}.webp    # 4 套图标位图（WebP，共 ~220 KB）
        │   ├── drawable-nodpi/ic_preview_*.webp    # 设置页图标选择器缩略图
        │   ├── raw/qingyu_remote_daemon.sh         # Layer 2 Root 常驻守护脚本（service.d）
        │   └── drawable/ic_stat_qingyu.xml         # 通知栏单色羽毛小图标
        └── java/cc/tanin/qingyu/
            ├── QingyuApp.kt            # Application：全局 ConfigStore + 启动日志
            ├── MainActivity.kt         # edge-to-edge、深链、VPN 授权、状态广播接收
            ├── core/
            │   ├── model/
            │   │   ├── Models.kt       # NodeItem / ProxyGroup / RuleItem / RuleSetItem / SubItem / HostMapEntry /
            │   │   │                   # RewriteRule / ScriptItem / PluginItem / GeneralConfig / DnsConfig /
            │   │   │                   # RootOptions / RunMode / AppState
            │   │   └── Defaults.kt     # 与 v0.8.1 原型一致的默认示例配置
            │   ├── data/ConfigStore.kt # Jetpack DataStore Preferences（整份 AppState JSON + 归一化兜底 + reset）
            │   ├── loon/
            │   │   ├── YamlExporter.kt # 原型 buildYaml() 的 Kotlin 移植（proxies/groups/rule-providers/rules/hosts/dns/tun…）
            │   │   ├── UriParser.kt    # ss:// vmess:// vless:// trojan:// hysteria2://(hy2://) 解析
            │   │   └── RouteTester.kt  # 路由命中测试（域名/通配符/CIDR/端口/逻辑规则/Host Map）
            │   ├── engine/CoreEngine.kt        # CoreEngine 接口 + TrafficSnapshot + DiagLog 环形缓冲（MihomoEngineStub 已移除）
            │   ├── engine/MihomoEngine.kt      # 真内核：写 config.yaml + 注入控制器/secret/tun，Root su / 免 Root 进程启动，/version 轮询验证；MihomoRuntime 进程级状态
            │   ├── engine/MihomoApiClient.kt   # 本地 REST 控制器：/version /traffic /connections /proxies/{group} /proxies/{node}/delay /configs
            │   ├── vpn/QingyuVpnService.kt    # 连接服务：单线程 worker 启停内核，免 Root 占位 TUN，状态广播（connected/engine/version/message）
            │   ├── root/RootManager.kt        # requestRoot()（su -c id 主动弹窗）/ checkRoot() / CA 挂载与 TPROXY 计划文本 / Pinning 绕过名单
            │   └── net/SubscriptionFetcher.kt # OkHttp 拉取订阅 + Subscription-Userinfo 解析
            └── ui/
                ├── QingyuViewModel.kt  # StateFlow<AppState> + 所有操作（持久化 / 规则 / 节点 / 订阅 / 设置 / 重置）
                ├── QingyuNavHost.kt    # Scaffold + 5 Tab NavigationBar + NavHost（含全屏子页路由）
                ├── theme/Theme.kt      # iOS 27 Liquid Glass 颜色令牌（light / dark / auto）
                ├── components/Glass.kt # GlassGroup / GlassRow / StatusPill / SectionHeader / SegmentedToggle 等
                └── screens/
                    ├── DashboardScreen.kt  # 仪表盘：连接大开关（连接中… / 已连接 / 未连接）+ 实时上下行速率（/traffic）+ 真实采样速率图 + bento + 快捷策略
                    ├── ConnectionsScreen.kt# 子页 connections：mihomo 内核状态 + 活跃连接列表（/connections 每 2 秒）
                    ├── PoliciesScreen.kt   # 策略：策略组列表（类型徽标 / 成员选择 / 配置文本 / 删除）
                    ├── RulesScreen.kt      # 规则：分流规则 / 远程规则集、路由命中测试、搜索、筛选、增删改、优先级
                    ├── NodesScreen.kt      # 节点：订阅节点 + 本地节点、搜索、延迟排序、测速、URI 导入入口、YAML 入口
                    ├── SettingsScreen.kt   # 设置：主题 / 运行模式 / 网络与自动化 / 网络开关 / 扩展能力 / AI 与诊断 / 重置
                    ├── RootModeScreen.kt   # 子页 root_mode：模式能力、4 个 Root 开关、su 检测
                    ├── UriImportScreen.kt  # 子页 uri_import：粘贴 URI → 解析预览 → 导入
                    ├── YamlPreviewScreen.kt# 子页 yaml_preview：YAML 预览 / 复制 / 导出 .yaml
                    ├── DiagLogScreen.kt    # 子页 diag_log：诊断日志
                    ├── DnsScreen.kt        # 子页 dns：DNS 设置 + Host Map
                    ├── GeneralScreen.kt    # 子页 general：[General] 通用参数 + Wi-Fi SSID 自动化
                    └── ExtensionsScreen.kt # 子页 extensions：Rewrite / 脚本 / 插件 / 深链
```

### 路由一览

- 底部 5 Tab：`home`（仪表盘）、`policy`（策略）、`rules`（规则）、`nodes`（节点）、`settings`（设置）
- 全屏子页：`root_mode`、`uri_import`、`yaml_preview`、`diag_log`、`dns`、`general`、`extensions`
- 深链（Manifest 已注册 `qingyu://`）：`on` / `off` / `mode?v=rule|global|direct` / `import?url=…` / `node?id=…` / `update`

---

## 3. 用 GitHub Actions 自动打 APK

1. 在 GitHub 新建一个仓库（例如 `qingyu-android`）。
2. 把本目录（`projects/qingyu/android/`）里的所有内容作为仓库根目录推送：

```bash
cd projects/qingyu/android
git init
git add .
git commit -m "chore: scaffold 轻羽 Android 0.1.0"
git branch -M main
git remote add origin https://github.com/<你的账号>/qingyu-android.git
git push -u origin main
```

3. 推送到 `main` 会自动触发 `.github/workflows/build-apk.yml`；也可以在仓库的 **Actions → Build APK (Release R8 + Debug) → Run workflow** 手动触发（`workflow_dispatch`）。
4. 构建完成后：
   - 进入该次运行的页面，在 **Artifacts** 下载 `qingyu-release-apk.zip`（R8 压缩 + 资源压缩的正式包 `app-release.apk`，**推荐安装**）；
   - 或 `gh run download -R <owner>/<repo> -n qingyu-release-apk`；
   - 需要调试包时下载 `qingyu-debug-apk`（`app-debug.apk`）。
5. 手机上允许「安装未知来源应用」后直接覆盖安装 `app-release.apk` 即可（release 用 `keystore/qingyu-debug.p12` 签名，和 0.1.0 debug 包同一把 debug key，签名无冲突、数据保留）。

Workflow 做了什么：

1. `actions/checkout@v4`
2. `actions/setup-java@v4`（temurin 17）
3. `android-actions/setup-android@v3` + `sdkmanager` 安装 `platforms;android-35`、`build-tools;35.0.0`、`platform-tools`
4. `gradle/actions/setup-gradle@v4`（`gradle-version: 8.10.2`，带 Gradle 缓存）
5. `python3 tools/sanity_check.py`（XML / YAML / Kotlin 括号 / import / 密钥扫描 / 版本号 / 内核与 CI 断言）
6. **Fetch mihomo core**：下载 `MetaCubeX/mihomo` `v1.19.36` 的 `mihomo-android-arm64-v8-v1.19.36.gz`，`gzip -dc` 解压为 `app/src/main/jniLibs/arm64-v8a/libmihomo.so`，`chmod +x`，打印 `sha256sum` / `file`（该目录在 `.gitignore`，不进 git）
7. `gradle assembleRelease --no-daemon --stacktrace`（`isMinifyEnabled = true` + `isShrinkResources = true`，R8 代码 + 资源压缩；`useLegacyPackaging = true` 把 libmihomo.so 解压为可执行文件）
8. `gradle assembleDebug --no-daemon --stacktrace`（不依赖提交 `gradle-wrapper.jar`）
9. `apksigner verify --print-certs` 校验 `app/build/outputs/apk/release/app-release.apk` 已正确签名，并 `unzip -l` 确认包含 `lib/arm64-v8a/libmihomo.so`
10. `actions/upload-artifact@v4` 上传 `qingyu-release-apk` 与 `qingyu-debug-apk`

> 若要在本地构建：安装 JDK 17 与 Android SDK（API 35，build-tools 35.0.0），配好 `ANDROID_HOME`，然后运行 `gradle assembleDebug`（或先生成 wrapper：`gradle wrapper --gradle-version 8.10.2` 后用 `./gradlew assembleDebug`）。
>
> 本地验证记录（2026-12-26，v0.1.0）：Temurin JDK 17 + Gradle 8.10.2 + Android SDK Platform 35 / Build-Tools 35.0.0 下 `gradle assembleDebug` → **BUILD SUCCESSFUL**，产出 `app/build/outputs/apk/debug/app-debug.apk`（18 MB，`cc.tanin.qingyu` v0.1.0，minSdk 26 / targetSdk 35）；`gradle testDebugUnitTest` → 4/4 通过。
>
> v0.1.1 的 Release R8 构建由上述 GitHub Actions 产出（本工作区无 JDK，未在本地重跑 gradle）；`python3 tools/sanity_check.py` 已在本地通过。

---

## 4. 下一步该把什么接进来

### 4.1 mihomo（Clash.Meta）Go 内核 → `libclash.aar`

- 把 `libclash.aar` 放到 `app/libs/libclash.aar`，在 `app/build.gradle.kts` 加 `implementation(files("libs/libclash.aar"))`；
- Workflow 里的 `Fetch mihomo libclash.aar` 步骤已写好注释模板，填上 release 地址并取消注释即可；
- 新建 `MihomoEngine : CoreEngine`（替换 `QingyuVpnService` 里的 `MihomoEngineStub`）：
  - `start(configYaml, tunFd)`：写 YAML 到 `filesDir/mihomo/config.yaml` → 调 Go 侧 `startCore(homeDir, configPath, fd)`；
  - `QingyuVpnService.Builder` 接管流量：`addAddress("172.19.0.1", 30)`、`addRoute("0.0.0.0", 0)`（IPv6 按设置再加）并把 `detachFd()` 交给内核；
  - `stop()`、`queryTraffic()` 对接内核的流量回调；`available = true` 后界面会自动从「内核待接入」变成真实速率与连接。
- 订阅里的 `proxy-providers` / `rule-providers` 可复用 `YamlExporter` 已经生成的结构。

### 4.2 QuickJS 改包脚本 / MITM（仅 Root 模式）

- `RootManager` 已给出系统 CA 挂载（`/system/etc/security/cacerts` 与 APEX Conscrypt）和 TPROXY 的**命令计划文本**，但 v0.1.0 不执行；
- 真机阶段：仅在 `runMode == ROOT` 且 `RootManager.checkRoot().available` 为真时执行 CA 挂载 + 本地 MITM 代理层，再用 QuickJS（如 quickjs-android）跑 `http-request` / `http-response` 脚本与 Rewrite；
- 银行 / 支付 App 的默认 MITM 绕过名单在 `RootManager.defaultPinBypassPackages`。

### 4.3 分应用代理 / SSID 自动化

- 分应用：`VpnService.Builder.addDisallowedApplication(pkg)`，与 `state.appBypass` 对齐；
- Wi-Fi SSID：`WifiManager` / `ConnectivityManager` 监听网络变化后按 `state.ssids` 与 `state.ssidTrigger` 切换 `state.mode`。

---

## 5. 与原型 / LOON-SPEC 的对应关系

| 原型（v0.8.1 index.html） | Android 工程 |
| --- | --- |
| localStorage `qy_*` 分键 | DataStore `qingyu_store` → `app_state_v1`（整份 `AppState` JSON，字段一一对应） |
| `buildYaml()` | `core/loon/YamlExporter.kt`（同名逻辑移植，另补协议凭据与 transport 的 mihomo 字段） |
| `parseShareUri()` | `core/loon/UriParser.kt`（ss / vmess / vless / trojan / hysteria2，含 Base64 安全解码） |
| 路由命中测试 | `core/loon/RouteTester.kt` |
| `qy_run_mode` / `qy_root_opts` | `AppState.runMode` / `AppState.rootOpts`（`RunMode.VPN|ROOT`） |
| `addLog` 诊断日志 | `core/engine/DiagLog.kt`（StateFlow + 300 条环形缓冲） |
| 5 个底部 Tab | `QingyuNavHost` + `ui/screens/*` |
| 深链页 | `AndroidManifest` 的 `qingyu://` intent-filter + `MainActivity.handleDeepLink()` |

---

## 6. 静态自检（无 Android SDK 时）

仓库自带一次静态检查脚本（可选放进 CI 或本地执行）：

```bash
python3 tools/sanity_check.py   # 校验 XML / YAML / 括号配平 / 无硬编码密钥
```

（`tools/sanity_check.py` 是开发期辅助脚本，不参与 APK 构建。）


---

## 7. v0.1.1 更新（流畅度深度优化 + R8 Release + 羽毛图标）

- **Launcher 图标**：换成与小程序一致的 `🪶` 羽毛（`drawable/ic_launcher_foreground.xml`，两条羽片 + 羽轴，全部落在 66dp/108dp 自适应安全区内），背景为蓝→靛蓝 Liquid Glass 渐变（`drawable/ic_launcher_background.xml`），并带 `monochrome` 主题图标；通知栏小图标 `ic_stat_qingyu.xml` 同步为羽毛。
- **Compose 流畅度**：
  - `GlassGroup` / `HeroCard` 去掉每张卡片的 `shadow()` 图层与额外 `drawBehind` 高光，改为「单次 clip + background + 0.5dp border」；胶囊 / 标签改用无图层的 `background(color, shape)` + `border(color, shape)`；
  - 规则、节点（订阅 + 本地）、策略组、Host Map、SSID、扩展、深链、诊断日志、URI 解析预览全部改为 `LazyColumn` + 稳定 `key` + `contentType`，长列表逐行回收；分组卡片视觉由 `Modifier.glassGroupItem(index, count, colors)` 逐行绘制（首末行圆角、外沿细边、行间发丝线，零阴影）；
  - 搜索 / 筛选 / 延迟排序 / 计数 / 配置文本 / YAML 预览全部用 `remember(...)` 以最小依赖键缓存，切换一个开关不再重算整页；
  - 仪表盘速率图 `drawWithCache` 缓存折线 `Path` 与柱高数组，绘制阶段零分配；
  - `QingyuNavHost` 不再在顶层收集 `state` / `DiagLog` / `rootStatus`，改由各目的地页面在自身作用域收集，状态或日志变化只重组当前一屏；NavHost 过渡由默认 700ms 慢淡入改为 150ms / 90ms 纯淡入淡出（无 alpha+scale 叠层），Tab 切换 `saveState + restoreState + launchSingleTop` 不重建页面；
  - `QingyuViewModel` 标 `@Stable`，`mutate` 遇到相同状态直接跳过；DataStore 写入改为 `Channel(CONFLATED)` + IO 线程合并写盘；初始状态只读取首次落盘快照，避免回显覆盖；`YamlExporter.buildYaml()`、YAML 导出写文件、URI 解析全部移出主线程。
- **构建**：`release` 开启 `isMinifyEnabled = true` + `isShrinkResources = true`（R8），`proguard-rules.pro` 保留 kotlinx.serialization 模型 / MainActivity / QingyuApp / QingyuVpnService / QingyuViewModel；`release` 使用仓库内 `keystore/qingyu-debug.p12` 确定性签名（缺失时回落 AGP debug 签名），CI 上传 `app-release.apk` 与 `app-debug.apk`。


---

## 8. v0.1.2 更新（应用内自动检查更新 · Root 静默安装 · 真机视觉修复）

- **应用内更新 `core/net/UpdateManager.kt`**：
  - 检查 `https://api.github.com/repos/Tanin4527/QINGYU/releases/latest`（OkHttp，`Accept: application/vnd.github+json` + `User-Agent: QingYu/0.1.2 (Android)`，10s 连接 / 20s 读取超时，断网/超时/限流都有中文错误提示）；
  - 解析 `tag_name` / `name` / `body` / `html_url` / `assets`，`pickApkAsset()` 只认 `.apk` 且优先文件名不带 `debug`（release 包）、其次含 `release` 的；
  - `isNewerVersion(remoteTag, currentVersion)` 纯整数段语义比较（`v0.1.2 > 0.1.1`、`v0.2.0 > 0.1.9`，缺位按 0）；
  - `downloadApk()` 流式写入 `cacheDir/updates/<assetName>.part`，带 `onProgress(downloaded, total)`，下载完校验字节数后原子重命名为正式文件；
  - **免 Root** `installViaSystem()`：检查 `canRequestPackageInstalls()`，未授权时跳 `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES`（`package:cc.tanin.qingyu`）并返回「请先允许『安装未知应用』」；已授权时走 `FileProvider`（`cc.tanin.qingyu.fileprovider`）+ `ACTION_VIEW`（`application/vnd.android.package-archive`、`FLAG_GRANT_READ_URI_PERMISSION | FLAG_ACTIVITY_NEW_TASK`）调起系统安装器；
  - **Root** `installViaRoot()`：`su -c pm install -r "<apkPath>"`，60 秒超时，独立线程排空输出、返回真实退出码与输出摘要；执行前先写诊断日志（覆盖安装会结束并重启本应用进程）。
  - Manifest 新增 `REQUEST_INSTALL_PACKAGES` 权限与 `androidx.core.content.FileProvider`（`res/xml/file_paths.xml` 只暴露 `cacheDir/updates/`）；`proguard-rules.pro` 保留 `cc.tanin.qingyu.core.net.**`。
- **状态与设置页**：`AppState.autoCheckUpdate: Boolean = true`（旧 DataStore JSON 缺字段自动回落 true，**不污染持久化状态**）；`QingyuViewModel` 暴露独立的 `updateState: StateFlow<UpdateUiState>`（`Idle / Checking / UpToDate / Available / Downloading / ReadyToInstall / InstallingRoot / Error`）与 `checkForUpdates(manual)`、`downloadUpdate(release)`、`installUpdate(viaRoot)`、`dismissUpdate()`；启动时若 `autoCheckUpdate` 则静默检查一次（每进程仅一次，失败只写日志不弹窗）。
  - 设置页新增「软件更新」分组：`检查更新`（右侧显示当前 `v0.1.2`，副标题实时显示 `检查中… / 已是最新版本 / 发现新版 vX.Y.Z / 下载中 N%` 等）+ `启动时自动检查更新` 开关；
  - 更新对话框用 Liquid Glass `AlertDialog`：展示 Release 说明与安装包大小、下载进度条、`下载更新` / `安装`（系统安装器）/ Root 模式下的 `Root 静默安装`、失败可 `重试`。
- **真机视觉修复（来自 0.1.1 录屏）**：
  - **切 Tab 叠影**：`QingyuNavHost` 的 `enterTransition / exitTransition / popEnterTransition / popExitTransition` 全部改为 `EnterTransition.None` / `ExitTransition.None`（瞬时切换），并给 **全部 12 个页面**（5 个 Tab + 7 个全屏子页）的根容器加上不透明 `.background(c.bg)`，旧页与新页不再同时绘制叠在一起；
  - **策略页副标题截断**：`PoliciesScreen` 折叠卡片改为「第一行：策略组名 + 类型徽章 + 展开箭头；第二行：`当前：<选中节点/子策略组>`」，去掉 `fallback · 故障转移（第一个可用） · ` 这类冗长说明，当前节点名不再被截断。
- **构建**：`versionCode = 3` / `versionName = "0.1.2"`，`Defaults.APP_VERSION = "0.1.2"`、`YamlExporter.VERSION_LABEL = "v0.1.2"`、`SubscriptionFetcher` UA 同步；`tools/sanity_check.py` 增加版本一致性、Manifest/FileProvider、`UpdateManager` 关键入口、无过渡动画与全页面不透明背景检查，本地 `python3 tools/sanity_check.py` 通过（本工作区无 JDK，gradle 编译由 GitHub Actions 完成）。

---

## 9. v0.2.0 更新（接入 MetaCubeX/mihomo 真内核 · Root 直开 TUN）

- **真内核接入（`core/engine/MihomoEngine.kt` + `MihomoApiClient.kt`）**：
  - 已核实 `MetaCubeX/mihomo` 最新 Release：`v1.19.36`（2026-12-24），android arm64 资产名为 **`mihomo-android-arm64-v8-v1.19.36.gz`**（24,044,862 字节；注意官方命名是 `arm64-v8` 而不是 `arm64-v8a`）。CI 下载后 `gzip -dc` 解压为 `libmihomo.so`（68 MB，ELF 64-bit ARM aarch64 PIE 可执行文件，interpreter `/system/bin/linker64`）。
    - `mihomo-android-arm64-v8-v1.19.36.gz` sha256：`940699606b2e00110db6190615cac44201b7bc58ad3dac9bf5e0466a112782e2`
    - 解压后 `libmihomo.so` sha256：`c6ed981640f62fe43befc6c455558c1b594869ee152199764465ef9b660f0f40`
  - `.github/workflows/build-apk.yml` 新增 `env.MIHOMO_VERSION: v1.19.36` 与 `Fetch mihomo core` 步骤（下载 → 解压到 `app/src/main/jniLibs/arm64-v8a/libmihomo.so` → `chmod +x` → 打印 `sha256sum` / `file`）；`app/src/main/jniLibs/` 已加入 `.gitignore`，二进制不进 git。
  - `app/build.gradle.kts`：`versionCode = 4` / `versionName = "0.2.0"`；`ndk { abiFilters += listOf("arm64-v8a") }`；`packaging { jniLibs { useLegacyPackaging = true } }`；`AndroidManifest.xml` 加 `android:extractNativeLibs="true"` 与 `android:networkSecurityConfig="@xml/network_security_config"`（只对 `127.0.0.1` / `localhost` 放行明文 HTTP，供本地控制器使用）。
  - 安装后内核位于 `applicationInfo.nativeLibraryDir/libmihomo.so`（Android 10+ 只有 APK 解压出的 nativeLibraryDir 允许 `execve`，应用私有目录不允许）。
- **运行时配置注入（`filesDir/mihomo/config.yaml`）**：
  - 先由 `YamlExporter.buildYaml(state)` 导出，再剥掉我们自己管理的顶层段（`tun` / `mixed-port` / `allow-lan` / `external-controller` / `secret` 等）并追加真实生效值：
    - `external-controller: 127.0.0.1:9090`；`secret` 为首次运行用 `SecureRandom` 生成的 48 位 hex（保存于 `filesDir/mihomo/controller.secret`，绝不硬编码）；
    - `mixed-port: 7890`、`allow-lan` = 设置里的「局域网共享」（开时再加 `bind-address: "*"`）；
    - **Root 模式**：`tun: { enable: true, stack: mixed, auto-route: true, auto-detect-interface: true, dns-hijack: [...any:53] }`（保留用户 `bypass-tun` 为 `route-exclude-address`、`hijackDns` 配置）；`rootOpts.tproxy` 开启时写入顶层 `tproxy-port: 7893` 并在日志里明确说明不执行 iptables TPROXY 规则（回落直开 TUN）；
    - **免 Root 模式**：不写 `tun`（mihomo 只能以本机混合端口运行，见下方诚实边界）。
  - `YamlExporter` 顺带修正：策略组里的内置策略节点映射为 mihomo 真实内置出站名（`DIRECT` / `REJECT` / `REJECT-DROP`）并去重，`yamlReject` 把 Loon 的 `REJECT-IMG/VIDEO/DICT/ARRAY` 折叠为 `REJECT`（mihomo 只认 `REJECT` / `REJECT-DROP`），避免真内核加载时报 `proxy not found`；`YamlExporter.groupItemLabel()` 同时供 `PUT /proxies/{group}` 使用。
- **真内核启动 / 停止 / 校验**：
  - Root 模式：`ProcessBuilder("su", "-c", "sh run.sh")`，`run.sh` 内 `libmihomo.so -d <workdir> -f config.yaml &` 并把 `$!` 写入 `filesDir/mihomo/mihomo.pid`，`wait $!` 让 su 进程保持存活；停止时按 PID `su -c kill <pid>`（1.2 秒未退出再 `kill -9`）。
  - 免 Root 模式：`ProcessBuilder(libmihomo.so, "-d", <workdir>, "-f", config.yaml)` 以应用进程运行，输出追加到 `filesDir/mihomo/mihomo.log`；停止用 `Process.destroy()` / `destroyForcibly()`。
  - 启动后轮询 `GET /version`（带 `Authorization: Bearer <secret>`，免 Root 最多 5 秒、Root 最多 8 秒含授权弹窗时间）；只有拿到真实版本号才把 `MihomoRuntime.running` 置 true 并广播 `connected=true`。失败（二进制缺失 / 不可执行 / su 被拒 / 配置错误 / 超时）会把 `su.log` 与 `mihomo.log` 末尾真实错误写进诊断日志并弹 Toast，绝不伪造「已连接」。
  - `MainActivity.connectNow()` 不再提前 `setConnected(true)`，改为「连接中…」过渡态；`QingyuViewModel` 订阅 `MihomoRuntime.running` 作为连接状态的唯一真相（进程意外退出由 watch 线程发现并自动断开）。
- **Root 授权（`RootManager.requestRoot()`）**：主动执行 `su -c id`（最长等 30 秒，独立线程排空输出）让 Magisk / KernelSU 真正弹授权框；切换到 Root 模式、以 Root 模式启动应用、Root 模式连接前都会调用。`checkRoot()` 保留为只读兜底。
- **真实控制器功能（`MihomoApiClient`）**：
  - `fetchVersion()` → 仪表盘 / 设置 / 通知栏显示真实 mihomo 版本；
  - `openTrafficStream()` / `fetchTrafficOnce()` → 仪表盘实时上下行速率（`/traffic` 每秒推送）+ 最近 24 个真实采样的折线/柱状速率图（不再是假波形）；
  - `fetchConnections()` → 新子页 `connections`（仪表盘「实时连接」bento 点击进入）：活跃连接列表、累计上下行、内存，每 2 秒刷新；
  - `selectProxy(group, node)` → 连接状态下切换策略组成员（`PUT /proxies/{group}`，成员名用 `YamlExporter.groupItemLabel`）；
  - `testDelay(node, url, timeoutMs)` → 连接状态下节点 / 全部测速为真实延迟（`GET /proxies/{node}/delay`，并发 4，失败显示 0 并写日志）；未连接仍为本地估算并如实标注；
  - `updateMode(mode)` → 连接状态下切换分流模式（`PATCH /configs`）。
- **构建 / 自检**：`proguard-rules.pro` 新增 `-keep class cc.tanin.qingyu.core.engine.** { *; }`；`tools/sanity_check.py` 新增版本 0.2.0 / versionCode 4、`useLegacyPackaging` / `abiFilters`、`extractNativeLibs` / `networkSecurityConfig`、`MihomoEngine.kt` / `MihomoApiClient.kt` 关键内容、`requestRoot`、`.gitignore` 与 CI 下载步骤断言；版本号同步到 `Defaults.APP_VERSION` / `YamlExporter.VERSION_LABEL` / `SubscriptionFetcher` UA（`UpdateManager` UA 动态读取 `Defaults.APP_VERSION`）；文档 / UI 中残留的 `v0.1.2` 字样已更新。
- **诚实边界 / 真机待验证项**：
  - 免 Root 模式**不能**把 VpnService 的 TUN fd 交给 mihomo：官方 Android 二进制在非 Root 下读取 `/data/system/packages.xml` 失败（`build android rules: read packages list: permission denied`），这是上游已知限制；因此免 Root 仅提供 `127.0.0.1:7890` 本机混合代理 + 控制器，VpnService 只建立无路由占位 TUN。全系统自动接管流量请用 Root 模式。
  - Root 模式直开 `/dev/tun`、`su.c` 授权、`libmihomo.so` 在 nativeLibraryDir 的 `execve`、R8 Release 包运行、以及 mihomo 对真实订阅 YAML 的兼容性（例如 mihomo 规则集首拉失败只记日志不阻止启动）需要真机 / CI 实测确认；本工作区无 JDK 与 Android 设备，未在本地跑 gradle。
  - 默认示例数据（example.com 节点、无凭据）用真内核加载会如实失败并显示错误；导入真实分享 URI / 订阅节点后才可实际转发。

---

## 10. 更新器修复（0.2.0 内）

针对真机截图 3015 暴露的两个更新器问题：

- **`api.github.com` 匿名 HTTP 403 限流不再导致检查更新失败**（`UpdateManager.fetchLatestRelease`）：
  - 主路径改为 `GET https://github.com/Tanin4527/QINGYU/releases/latest` 并关闭自动跟随重定向，从 `302 Location: .../releases/tag/<tag>` 取最新 tag，拼出直链 `https://github.com/Tanin4527/QINGYU/releases/download/<tag>/qingyu-release-<ver>.apk`，再用短超时（10s）`HEAD` 跟随 302 探测真实 `Content-Length`（失败非致命，size 记 0，下载时以实际响应为准）；
  - 再尽力请求 `api.github.com/.../releases/latest` 增强更新说明与精确资产信息：只有 200 且 tag 与跳转结果一致、带 APK 资产时才采用；403/429/超时/失败一律静默忽略，改用跳转结果 + 简洁说明「发现新版本 vX.Y.Z，点击下载覆盖安装（不丢配置）。」；
  - 两条路都失败才报错，且给出可读中文提示，不再把裸 `HTTP 403` 甩给用户。
- **授权「安装未知应用」后进程被系统重启，不再丢掉已下载的更新包**：
  - `UpdateManager.savePendingUpdate()` 在下载校验干净后把 `PendingUpdateMeta`（tag / assetName / expectedSize / 下载直链 / 更新说明）写入 `cacheDir/updates/pending.json`；
  - `findPendingDownloadedUpdate(context, currentVersion)`：启动时（以及手动检查更新前）校验元数据、APK 存在且大小 == expectedSize、且 `isNewerVersion(tag, currentVersion)` 仍为真 → 直接恢复；若当前版本已 >= tag（说明已安装完成）或文件失效 → `clearPendingUpdate()` 清掉旧包与元数据；
  - `QingyuViewModel.init` 在启动静默检查**之前**先尝试恢复，命中则直接 `updateState = ReadyToInstall(file, release)` 且跳过联网检查，回到设置页即显示「更新包已就绪」可继续安装；
  - Root 静默安装成功（`pm install` 返回成功）后立即清理；免 Root 调起系统安装器 / 跳授权页时保留，等真正装上后下次启动自动清理；更新对话框对 ReadyToInstall 新增「删除安装包」→ `discardUpdate()` 清文件与元数据。
- **验证**：`python3 tools/sanity_check.py` 通过（新增 `followRedirects(false)`、`findPendingDownloadedUpdate`、`savePendingUpdate`、`clearPendingUpdate` 断言）；`versionName` 仍为 `"0.2.0"`、`versionCode` 仍为 `4`。

---

## 11. v0.2.1 更新（远程诊断 / 白名单控制 + 双层保活 + 4 套可切换图标）

> 全部 0.2.0 能力保持不变（mihomo v1.19.36、Root 直开 `/dev/tun`、应用内自动更新 403 绕过 + 重启恢复、零叠影切 Tab、同签名 `keystore/qingyu-debug.p12`）。

- **设置页「AI / MCP 远程连接」（`ui/screens/RemoteControlScreen.kt`，路由 `remote_control`）**：
  - 总开关、Relay URL、Device Token（密码框，支持显示 / 隐藏与一键粘贴）、连接状态胶囊（已关闭 / 未配置 / 已断开 / 重连中 / 在线 · 刚刚心跳）、最近错误与最近指令、一键「忽略电池优化」（`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` → 回落电池优化列表 / 应用详情）、Root 专属「安装开机常驻守护 / 卸载守护 / 刷新实时状态」。
  - 明确隐私声明：*默认只上传脱敏诊断日志、状态、连接域名与速率；绝不上传订阅 URL、节点密码、私钥或 controller.secret。*
  - `AppState` 新增 `remoteEnabled=false`、`remoteRelayUrl=""`、`remoteDeviceToken=""`、`remoteDaemonInstalled=false`（旧 DataStore JSON 自动回落默认）；**仓库内零硬编码中继地址 / 令牌**（sanity_check 额外扫描）。
- **Layer 1 · `core/remote/QingyuRemoteService.kt`**：`START_STICKY` 前台服务（低优先级渠道 `qingyu_remote` · 通知 1002，独立于 VPN 1001）；`ConnectivityManager.NetworkCallback` 在网络切换时立即唤醒心跳；在线 ~10s/次，失败退避 3s → 5s → 15s → 30s（封顶 30s）；**直连 OkHttp `Proxy.NO_PROXY`（绝不经过 `127.0.0.1:7890`）**；`POST <relayUrl>/v1/device/heartbeat`（Bearer Token）上传脱敏快照（`appVersion / runMode / mihomoRunning / mihomoVersion / mode / traffic / activeConnectionsCount / connections（仅 host·network·rule·rulePayload·chains·速率）/ groups（name·type·now）/ daemonInstalled / diagLogs（最新 100 条脱敏）`）；执行返回的白名单指令并 `POST <relayUrl>/v1/device/ack` 回执。
- **白名单指令（`RemoteCommandExecutor.kt`）**：`status` / `logs` / `set_mode` / `select_proxy` / `test_delay` / `close_connection` / `start_core` / `stop_core` / `restart_core`（参数兼容 `args` / `params` / `payload` 或顶层字段；其余类型一律回执 error）。`MihomoApiClient` 新增 `fetchProxiesNow()`（GET /proxies 读真实 now）、`closeConnection(id)`、`closeAllConnections()`；`QingyuVpnService` 在 App 进程刚拉起时先从 DataStore 同步加载真实配置再生成运行时 YAML。
- **脱敏（`RemoteSanitizer.kt`）**：链接整段替换、Bearer 令牌 / UUID / ≥24 位十六进制（含 controller.secret）/ `password=` `token=` `secret=` `uuid=` / 长 Base64 全部脱敏。
- **开机自启（`BootReceiver.kt`）**：`RECEIVE_BOOT_COMPLETED` → `BOOT_COMPLETED` 后若 `remoteEnabled` 且已配置则拉起 `QingyuRemoteService`。
- **Layer 2 · Root 独立常驻守护（`RootDaemonInstaller.kt` + `res/raw/qingyu_remote_daemon.sh`）**：
  - 写入 `/data/adb/service.d/99-qingyu-remote.sh`（`chmod 755`）与 `/data/adb/qingyu/remote.env`（`chmod 600`，`RELAY_URL` / `DEVICE_TOKEN` / `PKG`）；
  - 开机即起，每 ~10s 直连心跳（`curl` → Magisk busybox `wget` → `wget` → `toybox wget`，9s 看门狗超时），上报 `daemonAlive / daemonPid / mihomoRunning / appServiceAlive / lastLogTail（脱敏 mihomo 日志尾部）`；
  - App 远程前台服务不在时用 `am start-foreground-service -n cc.tanin.qingyu/.core.remote.QingyuRemoteService` 尝试复活；
  - App 进程不在时由守护直接以 root 处理 `restart_core / start_core / stop_core / logs` 并回执（App 存活时交给 App，避免重复执行）；
  - 卸载：停守护进程（PID 文件）并删除脚本 / `remote.env` / PID 文件；设置页状态为每次实时 `su` 探测。
- **4 套可切换桌面图标（Loon 风格 `activity-alias`）**：`dark` 冰蓝暗夜（默认，`#10141C`）/ `light` 纯白浅昼（`#F5F7FB`）/ `glass` 液态玻璃（`#0B101A`）/ `gold` 曜石香槟金（`#0A0C10`）；`MainActivity` 不再自带 `LAUNCHER`，由 4 个 `activity-alias`（`MainActivityDark/Light/Glass/Gold`）提供入口，默认只启用 `dark`；设置页「应用图标」4 个圆角缩略图 + 勾选；`core/icon/AppIconManager.kt` 通过 `PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)` 先启用目标别名再禁用其他；`AppState.appIcon="dark"` 持久化，启动时自愈别名。图标位图全部 WebP（5 档密度 × 4 套 × 3 种）共 ~220 KB。
- **构建 / 自检**：`versionCode = 5` / `versionName = "0.2.1"`，`Defaults.APP_VERSION` / `YamlExporter.VERSION_LABEL` / `SubscriptionFetcher` UA 同步；Manifest 新增 `RECEIVE_BOOT_COMPLETED`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`QingyuRemoteService`（specialUse）、`BootReceiver`、4 个 `activity-alias`；`proguard-rules.pro` 保留 `cc.tanin.qingyu.core.remote.**`；`sanity_check.py` 新增远程 / 守护 / 图标 / 别名 / 零硬编码断言。
- **本地验证**：Gradle 8.10.2 + JDK 17 + Android SDK 35 实跑 `:app:compileDebugKotlin`、`:app:testDebugUnitTest`（`YamlExporterTest` 4/4 + `RemoteSanitizerTest` 3/3 通过）、`:app:assembleRelease`（R8 + 资源压缩，`app-release.apk` 1.9 MB，`raw/qingyu_remote_daemon`、4 套图标与别名均保留）；`python3 tools/sanity_check.py` exit 0；守护脚本经 mock 中继仿真验证（心跳 / 脱敏 / logs / stop_core / ack / --stop）。
- **真机待验证项**：`am start-foreground-service` 在 Android 14/15 上由 root 守护复活 App 与拉起 `QingyuVpnService` 的厂商放行差异；部分 ROM 需同时允许「自启动」；activity-alias 切换后桌面图标刷新时间；升级安装后旧桌面快捷方式（指向 `MainActivity`）需重新添加。

---

## 12. v0.2.2 更新（Loon / iOS 27 分级设置重设 + 自适应图标安全区修复 + 导入并运行 Clash YAML）

> 全部 0.2.1 能力保持不变（mihomo v1.19.36、Root 直开 `/dev/tun`、远程诊断 + Root `service.d` 守护、4 套可切换图标、403 绕过更新器 + 重启恢复、零叠影切 Tab、同一把 `keystore/qingyu-debug.p12`）。

- **设置页重构（`ui/screens/SettingsScreen.kt` + 新增 `ui/screens/SettingsSubpages.kt`）**：
  - 顶部身份卡片 `SettingsHeroCard`：当前 8K 羽毛缩略图（`ic_preview_*`，圆角 14dp + 细边/轻阴影）+「轻羽」+ `0.2.2` 胶囊 + `mihomo v1.19.36 · 对齐 Loon 3.5.5`（连接后显示真实 `/version`）+ 运行模式胶囊（`Root · 直开 /dev/tun` / `免 Root · VpnService`）+ 实时远程胶囊（在线绿色圆点 / 未开启灰色）；点一下进入「桌面图标」子页。
  - 彩色图标徽章 `SettingIconBadge`（`ui/components/Glass.kt`，30dp · `RoundedCornerShape(8.5.dp)` · 竖向渐变 + 白色 `Icons.Rounded.*`）与 `SettingsGroupRow`（发丝分隔线从图标后 58dp 对齐）。
  - 5 个分组（主界面不再内联开关）：**核心与网络**（运行模式 / 通用参数 / DNS 与 Host Map / 分应用代理 / Wi-Fi 自动化 / 常用网络开关）、**外观与体验**（桌面图标 / 外观主题）、**扩展与自动化**（Rewrite / 脚本 / 插件 / 快捷指令与深链）、**远程与诊断**（AI / MCP 远程连接 + Root 守护徽标 / MCP 控制口 / 诊断日志）、**关于与更新**（软件更新 + 新版红点 / 数据与重置）。
  - 新增路由与页面：`per_app`（分应用代理）、`wifi_auto`（Wi-Fi 自动化，从 `GeneralScreen` 拆出独立成页）、`network_switches`（常用网络开关）、`app_icon`（桌面图标 2×2 大网格 + 勾选 + activity-alias 备注）、`appearance_theme`（3 行勾选）、`software_update`（版本卡 + 状态胶囊 + 检查更新 + 自动检查开关 + 原 `UpdateDialog`）、`data_reset`（数据摘要 + 两步确认的危险重置按钮）。所有页面根容器 `.background(c.bg)`，NavHost 无过渡动画保持不变。
  - `DnsScreen` 新增两段标签 **`DNS 服务器` / `Host Map 映射`**；`RootModeScreen` 顶部改为清晰的「免 Root · VpnService / Root · KernelSU / 直开 TUN」分段切换。
- **自适应图标安全区修复（4 套图标全部重新生成）**：原自适应前景羽毛宽约 64%（超出 66dp 安全圆，桌面被裁掉左下 / 右上羽尖）。现前景按 108dp 画布把羽毛收到 **≈50%（最大半径 ≈33.4dp ≤ 36dp 圆形可见区）**，其余用源图边缘像素延展填充保留原有光晕；传统方形 / 圆形图标羽毛 ≈72%；`ic_preview_*.webp` 重新生成为 384px 高清（羽毛 65%，圆角 19%）。`sanity_check.py` 新增像素级安全区断言（Pillow 可用时）。
- **导入并运行 Clash / Mihomo YAML（`core/engine/CustomYaml.kt` + `ui/screens/ImportYamlScreen.kt`，路由 `import_yaml`）**：
  - `AppState` 新增 `useCustomYaml = false`、`customYamlName = ""`；YAML 原文保存在 `filesDir/mihomo/custom_config.yaml`（不进 DataStore JSON，大文件也快）。
  - 入口：节点 Tab 快速入口下方「导入 Clash YAML」卡片（启用时显示 `已启用` 徽标与当前名称）、`YamlPreviewScreen` 顶部「导入 Clash YAML」与底部按钮。
  - 导入页：**从 URL 下载**（OkHttp，`User-Agent: clash-verge/v1.7.7`，机场才会返回 Clash YAML）、**粘贴 Clash YAML 文本**（多行输入 + 从剪贴板粘贴）、**当前状态**（是否正在使用自定义 YAML、名称 / 大小 / 行数、`proxies` / `proxy-groups` / `rules` / `dns` 结构检测）、**启用开关**（关闭即切回内置配置）、**删除已保存的自定义 YAML**（ConfirmDialog）。
  - `MihomoEngine.buildRuntimeYaml()`：`useCustomYaml == true` 且文件非空时以该 YAML 为基础（否则回落 `YamlExporter.buildYaml`），仍剥离并注入轻羽管理的顶层键（`external-controller: 127.0.0.1:9090`、随机 `secret`、`mixed-port: 7890`、`allow-lan`、Root `tun: {enable: true, stack: mixed, auto-route: true, auto-detect-interface: true, dns-hijack: [...]}`），仪表盘 / 实时连接 / 策略切换 / 远程中继在任意 Clash YAML 上照常工作；保存后 toast「已导入并启用自定义 YAML，点仪表盘开启即可运行！」并写 DiagLog。
  - `resetAll()` 会同时删除 `custom_config.yaml` 并把 `useCustomYaml` 复位。
- **版本与校验**：`versionCode = 6` / `versionName = "0.2.2"`，`Defaults.APP_VERSION` / `YamlExporter.VERSION_LABEL` / `SubscriptionFetcher` UA / `MihomoEngine` 文案同步；`sanity_check.py` 新增设置重构 / 自定义 YAML / 图标安全区断言。
- **本地验证（沙箱临时 JDK 17 + Gradle 8.10.2 + Android SDK 35，验证后已清理工具链）**：
  - `python3 tools/sanity_check.py` → exit 0（47 个 .kt/.kts）。
  - `:app:compileDebugKotlin` 一次通过；`:app:testDebugUnitTest` 9/9 通过（新增 `CustomYamlTest` 2/2）。
  - `:app:assembleDebug` 与 `:app:assembleRelease`（R8 + 资源压缩，lintVital 因沙箱内存限制跳过）成功：`app-release.apk` 约 2.0 MB，`aapt2 dump badging` 确认 `versionCode=6 / versionName=0.2.2`，`ic_preview_*`、4 套 `ic_launcher_*_fg` 与 `raw/qingyu_remote_daemon` 均保留（本地无 `libmihomo.so`，由 CI 下载）。
- **真机待验证项**：4 套图标在桌面（圆角方形 / 圆形 / 水滴形）的最终观感；自定义 Clash YAML 连接后节点 / 流量 / 连接列表是否按导入配置工作；Root 模式下自定义 YAML 的 `tun` 注入与实际 `/dev/tun` 转发。

---

## 13. v0.2.3 更新（Loon `.conf` → mihomo 转换 + 多配置档案 / 文件导入 / 默认模板 + 高级路由与嗅探）

> 全部 0.2.2 能力保持不变（mihomo v1.19.36、Root 直开 `/dev/tun`、远程诊断 + Root `service.d` 守护、4 套可切换图标、403 绕过更新器、零叠影切 Tab、Loon / iOS 27 分级设置、同一把 `keystore/qingyu-debug.p12`）。

- **Loon `.conf` → mihomo YAML 转换器（`core/loon/LoonConfConverter.kt`）**：
  - `isLoonConf(text)` 自动识别 `[General]` / `[Proxy]` / `[Proxy Group]` / `[Rule]` / `[Remote Proxy]` / `[Remote Filter]` / `[Remote Rule]` / `[Host]` 等段头；输入自动去 BOM、统一 CRLF → LF。
  - `[General]`：`dns-server` / `doh-server` / `doq-server` / `doh3-server` → `dns.nameserver`；`real-ip` → `fake-ip-filter`；`bypass-tun` → `tun.route-exclude-address`；`hijack-dns` → `tun.dns-hijack`；`allow-wifi-access` → `allow-lan`；`ipv6-vif` / `ip-mode` → `ipv6`；`disable-stun` / `disable-udp-ports` → 规则；同时识别 `wifi-access-socks5-port` 与 Loon 旧拼写 **`wifi-access-socket5-port`**；其余 Loon 行为参数（`skip-proxy` / `test-timeout` / `resource-parser` / `disconnect-on-policy-change` / `sni-sniffing` / `ssid-trigger` 等）逐条说明去向。
  - `[Proxy]`：Shadowsocks（含 `obfs-name=http|tls` → `plugin: obfs` + `plugin-opts`、ShadowTLS v3、`udp-over-tcp`）、ShadowsocksR、HTTP / HTTPS、SOCKS5、VMess（`over-tls` / `tls-name` / `transport=ws|grpc|h2` / `alterId`）、VLESS（兼容旧式空 cipher 占位、`flow`、Reality `public-key` / `short-id`）、Trojan、Hysteria2（`salamander-password` / `server-ports` / `hop-interval` / `alpn` / `download-bandwidth`）、AnyTLS、OpenSnell / Snell（v1–v4）、WireGuard（尽力而为）。`block-quic` / `ip-mode` / `server-dns` 等无对应参数聚合提醒；不支持的协议（Tailscale / Mieru / Custom / 未知）明确警告并跳过，不让转换失败。
  - `[Remote Proxy]` → `proxy-providers`（`type: http` / `url` / `interval` / `path: ./providers/*.yaml` / `health-check`）；名称记录为 provider 集合，`[Proxy Group]` 引用时写入 `use: [...]` 而不是 `proxies:`；`enabled=false` 跳过并提醒。
  - `[Remote Filter]`：`NodeSelect` → 仅 `use: [...]` 的 select 组；`NameKeyword` → `filter: '(?i)关键词'`；`NameRegex` 保留 `(?i)` / `|` / 负向先行，glob 风格（如 `*HK`）安全转为 `(?i)^.*HK$`。无可用订阅时回落 `proxies: ["DIRECT"]` 并提醒。
  - `[Proxy Group]`：`select` / `url-test` / `fallback` / `load-balance`（`url` / `interval` / `tolerance` / `algorithm` → `strategy`）；`ssid` 近似为 `select`（警告 + 指向轻羽 Wi-Fi 自动化）；剥离 `img-url` / `img-bg-color` / `hidden` / `tag`；`policy-regex-filter` → `filter:`（仅对引用订阅生效）；成员去重、悬空引用警告并忽略、循环引用自动打断；**空组永远回落 `proxies: ["DIRECT"]`**，绝不输出空 `proxies:` 列表。
  - `[Rule]`：`DOMAIN*` / `IP-CIDR*` / `GEOIP` / `IP-ASN` / `SRC-PORT` / `DEST-PORT` → `DST-PORT` / `AND` / `OR` / `NOT`（递归转换子规则）/ `PROCESS-NAME` / `URL-REGEX` / `no-resolve`；`REJECT-IMG/VIDEO/DICT/ARRAY` → `REJECT`，`REJECT-DROP` 保留；`PROTOCOL,TCP|UDP` → `NETWORK,TCP|UDP`，`PROTOCOL,QUIC|STUN` 近似为 `AND,((NETWORK,UDP),(DST-PORT,443|3478))`；`FINAL` → `MATCH`（缺失时自动追加 `MATCH,DIRECT` 并警告）；`USER-AGENT` / `PROTOCOL,HTTP` / 比较端口等无对应规则警告并跳过。
  - `[Remote Rule]` → `rule-providers`（`type: http` / `behavior: classical` / `interval: 86400` / `path: ./ruleset/*.yaml`）+ `RULE-SET,<tag>,<policy>`；`enabled=false` 跳过。
  - `[Host]`：`ip` / 多 IP → `hosts:`；`server:...` → `dns.nameserver-policy`；`ssid:...` 明确警告无对应；域名别名（CNAME）写入 `hosts` 并提醒 mihomo 不做跳转；`use-in-proxy` 聚合提醒。
  - 其它区块（`[MITM]` / `[Rewrite]` / `[Remote Rewrite]` / `[Script]` / `[Remote Script]` / `[Plugin]` / `[Proxy Chain]` 等）逐条写入 `ConversionReport.warnings`（`ca-p12` / `ca-passphrase` 仅提示已忽略、绝不回显内容）。
  - **内部 YAML 校验 `sanityCheck(yaml)`**：每次转换后自动检查空策略组 / 空 `proxies` 列表 / 缺少 `MATCH` 兜底 / BOM / CRLF；所有节点、策略组、订阅、规则集名称一律双引号包裹（`yq()`），正则以单引号保留反斜杠（`ysq()`）。
- **多配置档案（`core/engine/ProfileManager.kt`）**：`filesDir/mihomo/profiles/<id>.yaml` + `profiles.json`（`ProfileMeta`：`id` / `name` / `sourceType` / `sourceUrl` / `updatedAt` / `sizeBytes` / `lineCount` / `summary` / `warningCount` / `warnings`）。激活时复制到 `filesDir/mihomo/custom_config.yaml`，100% 兼容旧内核读取路径；首次启动自动把旧版 `custom_config.yaml` 迁移为第一个档案（若旧文件其实是 Loon `.conf` 会顺手转换修复）。
- **「配置管理与导入」页（`ui/screens/ImportYamlScreen.kt` 重写）**：配置档案列表（点击启用 / 重命名 / 删除二次确认 / `Clash YAML` 或 `Loon 转换` 徽标 / 大小 / 行数 / 提醒条数 / 当前档案完整提醒列表与统计）；**本地文件导入**（`ActivityResultContracts.OpenDocument` 任意 MIME，兼容微信 / QQ / 浏览器下载）；**从 URL 导入**与**粘贴文本导入**自动识别 Clash YAML 或 Loon `.conf`；**「加载默认模板」**；**「切回内置示例配置」**（保留档案）。
- **轻羽默认模板（`core/loon/DefaultTemplate.kt`）**：对齐 Loon 官方 `example.conf` 思路，可直接被 mihomo 加载运行——DNS（119.29.29.29 / 223.5.5.5 + 国内 DoH + `fake-ip` + 国外 DoH `fallback` + `GEOIP,CN` 回落）、策略组 `全球代理` / `自动选择` / `故障转移` / `流媒体` / `AI 服务` / `苹果服务` / `广告拦截` / `漏网之鱼`（全部带 `DIRECT` 兜底成员）、完整局域网 / 广告 / 苹果 / AI / 流媒体 / 国内直连 / `GEOIP,CN,DIRECT` / `MATCH,漏网之鱼` 规则与中文注释。点「加载默认模板」后保存为真实可编辑的配置档案并启用。
- **深链与文件关联（`MainActivity.kt` + `AndroidManifest.xml`）**：`qingyu://import?url=...&name=...` 改为自动识别并导入配置档案后跳转 `import_yaml`；新增 `ACTION_VIEW` 文件关联（`content://` / `file://` 的 `.yaml` / `.yml` / `.conf` 以及 `application/x-yaml` 等 MIME），从文件管理器 / 微信 / QQ / 浏览器「用轻羽打开」直接导入。
- **Loon「高级配置」真机新增项（`GeneralConfig` + `GeneralScreen.kt` → `高级路由与嗅探`）**：`closeConnOnSwitch`（默认开，切换策略组/节点后立即 `DELETE /connections`）、`sniSniffing`（默认开，运行时注入 `sniffer:` 的 TLS 443/8443 + HTTP 80/8080-8880）、`geoIpUrl` / `asnUrl`（非空时注入 `geox-url: mmdb/asn`，留空用 mihomo 内置 MetaCubeX）、`resourceParserUrl`（仅保存 URL）。全部带默认值，旧 DataStore JSON 平滑加载。
- **版本与校验**：`versionCode = 7` / `versionName = "0.2.3"`，`Defaults.APP_VERSION` / `YamlExporter.VERSION_LABEL` / `SubscriptionFetcher` UA / `MihomoEngine` 文案同步；`sanity_check.py` 新增 Loon 转换器 / 默认模板 / ProfileManager / 高级路由与嗅探 / 深链与文件关联 / LoonConfConverterTest 断言。
- **本地验证（沙箱临时 JDK 17 + Gradle 8.10.2 + Android SDK 35，验证后已清理工具链）**：
  - `python3 tools/sanity_check.py` → exit 0（52 个 .kt/.kts）。
  - `:app:compileDebugKotlin`、`:app:compileReleaseKotlin` 通过；`:app:testDebugUnitTest` **17/17** 通过（新增 `LoonConfConverterTest` 8/8：真实复杂 Loon 配置端到端、官方旧版 `example.conf` 语法、缺 FINAL 兜底、空组兜底、悬空策略回落、未知协议、默认模板校验等）。
  - `:app:assembleDebug` 成功（`aapt2 dump badging`：`versionCode='7' versionName='0.2.3'`）；`assembleRelease` 的 R8 步骤因沙箱内存限制（4GB）未能完成，由 CI 完成 R8 + 资源压缩。
  - 另用 PyYAML 对转换输出与默认模板做了独立解析验证（顶层键、策略组 `use`/`filter`、规则、hosts、providers 均为合法 YAML 结构）。
- **真机待验证项**：真实机场 Loon `.conf`（含 `[Remote Proxy]` 订阅返回格式、`.lsr` 远程规则集内容是否为 Clash 规则格式）经转换后 mihomo 内核实际加载与分流；`proxy-providers` 路径 `./providers/*.yaml` 在 Root / 免 Root 工作目录下的读写权限；`ACTION_VIEW` 在各家文件管理器 / 微信「用其他应用打开」的跳转差异；`sniffer` / `geox-url` 注入后对真实流量的影响；`策略切换时关闭连接` 后活跃连接是否立即重建。

---

## 14. v0.3.0 更新（Loon 3.5.5 UI + 热更内核 + 万能解析器 + Tailscale + AI/MCP + 订阅真实解析）

> 100% 保留 0.2.3 全部能力（mihomo v1.19.36、Root 直开 `/dev/tun`、中继 + Root `service.d` 守护、Loon `.conf` 转换、多配置档案、4 套图标、403-proof 更新器、零叠影切 Tab、同一把 `keystore/qingyu-debug.p12`）。

- **A. 真机截图 UI 精修**
  - **策略页**：默认全部折叠（`expandedId = null`）；`Icons.Rounded.KeyboardArrowDown` + `animateFloatAsState` 180° 旋转箭头；展开卡片只保留成员切换 + 编辑 / 删除（配置文本预览移入编辑页）；顶栏 `⋯` 菜单：排序 / 添加 / 收起全部；排序模式显示 ↑↓；「编辑策略组」全屏编辑页（名称、类型、URL、interval、maxTimeout、tolerance、负载均衡算法、SSID、成员多选）。
  - **规则页**：极简 Loon 行（标题 + 类型/域名摘要 + 彩色策略胶囊 DIRECT 绿 / REJECT* 红 / 代理蓝；停用行淡化 + 「已停用」）；短按 → 规则编辑页（类型 / 内容 / 可用策略 / 启用 / 删除）；长按 → 玻璃菜单（启用/禁用 · 上移 · 下移 · 编辑 · 删除）；顶栏 `⋯`：排序模式 / 添加规则 / 添加规则集；顶部固定 `Final` 兜底策略卡（点开「可用策略」选择器）；路由命中测试折叠到底部。
  - **仪表盘**：新增 Loon 风格 2 列「快捷方式」宫格（AI / 节点 / 规则 / 连接 / 配置 / DNS / 插件 / 局域网共享），实时计数 / 状态圆点 / 局域网 IP，点按直达对应页面。
  - **外观主题**：新增「底部导航顺序」↑↓ 排序（`AppState.tabOrder` 持久化；`settings` 固定最后，不会把自己锁在外面）。
- **B. 内核与配置能力**
  - **TLS Fingerprint**（`global-client-fingerprint`，7 档：默认 / Chrome / Firefox / Safari / iOS Safari / Edge / Random）+ 节点级 `client-fingerprint`（`tls-profile` 映射，全局 `global` 跟随全局设置）；**不作为默认路由**（`tun.auto-route: false`）。
  - **统一「可用策略」选择器**（`ui/components/PolicyPicker.kt`）：内置 (12) 带说明 / 节点 / 策略组；同时用于规则目标、Final 兜底与策略组编辑；`PolicyCapsule` 策略胶囊。
  - **配置全文编辑器**：配置档案「全文编辑」→ 等宽编辑器 + 校验（非空 / ≤8 MB / Clash YAML 或 Loon .conf）+ 保存覆盖（生效档案同步 `custom_config.yaml`）；`ProfileManager.updateYaml / validateYaml / sanityNotes`。
  - **独立「内核管理」**（`core/engine/CoreUpdater.kt` + `CoreManageScreen`）：Stable（302）/ Alpha（Prerelease-Alpha）通道、当前内核、SHA-256 前缀、检查并更新内核、恢复内置内核；`MihomoEngine` 优先热更内核并自动回落内置 `libmihomo.so`。
  - **万能资源解析器**（`core/parser/UniversalResourceParser.kt`）：Clash YAML、Loon `.conf`、Loon 插件 `.lpx/.plugin`、Surge `.sgmodule`、规则集 `.list`、Base64 / 纯文本节点 URI、SIP008 JSON、Loon/Surge `[Proxy]` 节点行、Quantumult X 节点行；结构化预览 + 兼容性摘要（已生效 / 需 Root MitM / 已跳过）+ mihomo YAML 转换（节点列表自动生成 `PROXY` select 组）。「配置管理与导入」页接入：URL「下载并解析预览」、粘贴实时预览、文件导入由 `saveCustomYaml` 自动识别转换。
  - **Tailscale 组网**（`TailscaleConfig` + `TailscaleScreen`）：启用且校验通过时注入 `type: tailscale` 出站（name / hostname / auth-key / control-url / state-dir / udp / accept-routes / exit-node / exit-node-allow-lan-access / dialer-proxy）+ `ts://qingyu-tailscale` DNS 注释；首次访问懒启动说明。
- **C. AI / MCP（Loon 3.5.5 风格）**
  - `McpScreen`：AI/MCP 主页（MCP 启用、MCP 接入、功能权限 读取配置文件 / 网络诊断 / 配置管理、敏感权限 抓包 / 脚本 / MITM 管理并标 Phase 2）+「MCP 接入」子页（允许局域网访问、授权 Key 复制 + 2 分钟自动清空剪贴板 + 有效期占位 + 一键重置确认、端口 2729、局域网 IP、云端中继地址 `[secret]/mcp`、Claude Code / Codex / Antigravity / Muse Code 接入示例自动填入真实 URL + Key）。
- **D. 订阅真实解析（真机事故修复）**
  - `SubscriptionFetcher.fetch`：UA `clash-verge/v1.7.7` 优先，返回无法识别时换 `Loon/3.5.5` 重试一次；返回 `format / formatKind / parsed / userAgent / retried`。
  - `QingyuViewModel`：`updateAllSubscriptions()` / `updateSubscription(subId)` / `fetchAndApplySubscription()` / `applySubResult()`；真实 `NodeItem`（`subId = sub.id`）替换旧节点并维护策略组 / 筛选 / 链 / 规则引用；节点页每个订阅新增「更新」按钮；Clash YAML 订阅另存为配置档案。
  - `UriParser` 去 Android 依赖：`java.util.Base64` + kotlinx.serialization（vmess JSON），JVM 单元测试可直接验证 Base64 订阅解析。
- **E. 远程推送 `check_update`**
  - `RemoteCommandExecutor` 白名单新增 `check_update` → `UpdateNotifier.checkAndNotify`（`UpdateManager.fetchLatestRelease` + Android 通知渠道 `qingyu_updates`，Android 13+ 校验 POST_NOTIFICATIONS）。**中继 `relay/index.js` 的 `COMMAND_TYPES` 需由 main 追加 `check_update`**。
- **版本与校验**：`versionCode = 8` / `versionName = "0.3.0"`；`sanity_check.py` 新增 v0.3.0 全套断言并通过；`UniversalResourceParserTest`（18 例，含单行 Base64 订阅回归）+ `YamlExporterTest` 指纹 / 节点导出复用用例全部通过。
- **本地验证**：`:app:compileDebugKotlin`、`:app:compileReleaseKotlin` 通过；`:app:testDebugUnitTest` **34/34** 通过；沙箱 4 GB 内存下 D8/R8 打包仍 OOM（与 0.2.3 一致，由 CI 完成 APK 打包）。
- **真机待验证**：真实机场各种订阅返回（Kitty Base64 → 节点数是否与面板一致、Clash YAML 另存档案加载）；热更内核在 Root 模式下 `su` 启动；免 Root 热更内核自动回落内置的日志；Tailscale 出站懒启动与登录 URL；Loon 插件 `.lpx` 中所需 MITM 的复写 / 脚本仍仅记录；MCP 本机 2729 服务与 `check_update` 中继放行待 Phase 2 / main 侧更新。

---

## 15. v0.3.1 更新（激活配置自动同步真实策略组 / 规则到界面）

> 100% 保留 0.3.0 全部能力（mihomo v1.19.36、Root 直开 `/dev/tun`、中继 + Root `service.d` 守护、Loon `.conf` 转换、多配置档案、热更内核、万能资源解析器、Tailscale、AI/MCP、`check_update`、同一把 `keystore/qingyu-debug.p12`）。

- **新增 `core/engine/ProfileUiSync.kt`（纯 Kotlin，JVM 单测可测）**：
  - 解析 `proxy-groups:` → `List<ProxyGroup>`：保留 `name`、`type`（select / url-test / fallback / load-balance / relay / ssid）、`proxies` 成员列表，并把 `use:` 里的 `proxy-providers` 名称补进成员列表（只靠订阅选节点的策略组在界面里不再空组）；保留 `filter`、`url`、`interval`、`tolerance`、`strategy / algorithm`。
  - 解析 `rules:` → `List<RuleItem>`：保留类型 `matchType`、匹配内容 `pattern`、策略目标 `target` / `action`（DIRECT → direct、REJECT* → reject、其余 → proxy）、`no-resolve` → `noResolve`、`on = true` 与友好自动名称；mihomo 的 `MATCH` 兜底规则归一化为应用内规范类型 `FINAL`（规则页顶部 Final 卡直接显示真实兜底策略）。
  - 支持块风格（`- name: …` + 缩进子键 / 块级 `proxies:` 列表）与流风格（`- { name: …, type: …, proxies: […] }`、顶层 `proxy-groups: [ … ]` / `rules: [ … ]`），正确处理 YAML 单引号（`''`）、双引号（`\"` 等转义）与行内注释；返回 `SyncedProfileUi(groups, rules, groupCount, ruleCount)`。
  - 同步出的 `ProxyGroup.id` 就是真实策略组名（与 mihomo 控制器 `PUT /proxies/{name}` 路径段一致），规则策略目标、嵌套策略组成员名可直接对应。
- **接入 `QingyuViewModel`**：
  - `activateProfile(id)`、`saveCustomYaml(...)`（URL / 粘贴 / 文件 / 默认模板 / 万能解析器转换导入并启用）、`setUseCustomYaml(true)`、`deleteProfile(id)` 自动切换到下一个档案、`saveProfileYaml(...)` 全文编辑生效档案保存后：立即 `ProfileUiSync.parse(yaml)` → 更新 `state.groups / state.rules`，为每个策略组补默认选中第一个成员（已有且仍有效的选中项保留），并记录日志 `已同步策略组 N 个 · 规则 M 条到界面`。
  - **冷启动**：`init` 中若 `state.customYamlEnabled && state.customYamlProfileId.isNotBlank()`，自动读取生效档案 YAML 同步一次到界面并落盘（重启后仍显示档案真实策略组 / 规则），日志 `启动同步：…`。
  - **内核运行中**：同步后 / 内核刚启动时调用 `MihomoApiClient.fetchProxiesNow()` 读取 `/proxies` 的实时 `now` 选择项，回填 `groupSelections`（日志 `已从 mihomo 实时同步 N 个策略组的当前选择`）。
  - **切回内置**：新增 `resetToBuiltInConfig()`（`setUseCustomYaml(false)`、`deleteCustomYaml()`、删除最后一个生效档案时调用）把界面策略组 / 规则 / 选中项恢复为 `Defaults`，**不删除**已保存的配置档案。
  - **策略页切换**：`selectGroupItem` 按 `group.id` / `group.name` 查找策略组，内核运行中 `PUT /proxies/{group.name}` 使用真实组名与成员真实名称；`updateGroup` 在自定义配置模式下保留 YAML 里的真实节点名成员（不会被编辑过滤掉）。
- **版本与校验**：`versionCode = 9` / `versionName = "0.3.1"`（`app/build.gradle.kts`、`Defaults.APP_VERSION`、`YamlExporter.VERSION_LABEL`、`SubscriptionFetcher` UA、`MihomoEngine` 文案、Loon 转换 / 默认模板 / 资源解析器输出头、`sanity_check.py` 同步）。
- **单元测试 `ProfileUiSyncTest.kt`（6 例）**：真实 Clash YAML（Kitty 风格：块 + 流式 `proxy-groups` + 各类 `rules` 含 `no-resolve` / `REJECT` / `MATCH`）、Loon 转换 YAML（iKeLee.lcf 风格：20 个策略组含 `use:` / `filter:` / `strategy:` + 22 条规则 + `MATCH`）、顶层流式列表与引号 / 转义 / 行内注释、空配置与无关文本、内置默认模板（8 组 / 36 条规则）、真实 Loon `.conf` → `LoonConfConverter` 转换输出 → `ProfileUiSync` 端到端（6 组 / 4 条规则，与转换报告一致）。
- **本地验证（沙箱临时 JDK 17 + Gradle 8.10.2 + Android SDK 35，验证后已清理 `/workspace/.toolchain`）**：`python3 tools/sanity_check.py` → exit 0（62 个 .kt/.kts）；`:app:compileDebugKotlin`、`:app:compileReleaseKotlin` 通过；`:app:testDebugUnitTest` **40/40** 通过；4 GB 沙箱内存下 D8/R8 打包由 CI 完成。
- **如实说明 / 真机待验证**：同步为 YAML → 界面单向（在策略 / 规则页对策略组或规则的编辑不会回写 `custom_config.yaml`，以档案原文为准，持久修改请用「全文编辑」）；`proxies:` 不额外同步到节点页，策略组成员直接显示 YAML 里的真实节点名；`MATCH` 在界面统一显示为 `FINAL`；`use:` 订阅策略组的成员显示 provider 名称（仍需 mihomo 加载 provider 后才有真实节点可选）。真机待验证：升级 `0.3.1` 后激活 `iKeLee.lcf` 转换档案 / Kitty Clash 档案 → 策略页 20 组等真实数量、规则页 22 条 + Final 真实兜底、重启后仍保持、内核运行中切换成员 `PUT /proxies/{组名}` 生效并关闭旧连接、`/proxies` 实时选择回填。

---

## 16. v0.3.2 更新（五大防呆功能：防自断联 / 节点一致性 / 诚实测速 / 通知权限 / TPROXY 诚实提示）

> 100% 保留 0.3.1 全部能力（同一把 `keystore/qingyu-debug.p12`，可直接覆盖升级）。起因：真机 `0.3.1` 开 Root `/dev/tun` 后，激活的是只有 2 个节点的 `iKeLee.lcf`，而界面节点列表是 `Kitty` 的 32 个节点 → 测速 `0/32` 秒败、TUN 把轻羽自身与 `qingyu-relay` 心跳一起黑洞（`08:45:14 timeout`）；`check_update` 已送达但 Android 13+ 未授通知权限导致 `notified:false`。

- **新增 `core/engine/RuntimeGuardrails.kt`（纯 Kotlin，JVM 单测可测）**：
  - `ensureTunExcludePackage`：向 `tun.exclude-package` 强制注入 `cc.tanin.qingyu`（没有 `tun:` 段 → 创建；没有 `exclude-package` → 段末追加；已有块级 / 流式 / 单值 → 保留其它包并去重）；`extractTunExcludePackages` 保留自定义 YAML 原有排除包。
  - `prependRules` + `relayDirectRules`：把 `DOMAIN,qingyu-relay.tanin4527.workers.dev,DIRECT` 与用户自定义 `remoteRelayUrl` 主机（纯 IP 用 `IP-CIDR … no-resolve`）置顶到顶层 `rules:`（块 / 流 / 缺失都支持，已存在则去重）；`applyRuntimeGuardrails` 把两者串起来，**内置配置与自定义 YAML 档案统一经过**。
  - `auditConfig`：统计真实 `proxies:` 条目（块 / 流 / 混合）、`proxy-providers:` 条目数，识别示例占位节点（`example.com` / `example.org` / `your-server` / 空密码 / 空 uuid / 端口 0 等）。
  - `preflightDecision`：0 节点 + 0 providers → `empty` 必拦；全部为示例占位 → `placeholder`；节点极少（<=2）且另有真实节点更多的存档 → `few`；只有 providers 还没拿到节点且另有真实节点存档 → `providers_not_loaded`；其余放行。自动挑选真实节点最多的备选档案（如 Kitty 32 节点）用于一键切换。
  - `versionDisplay`：以二进制 `/version` 自报为准，与内置构建资产标签不同时显示为 `v1.19.35（构建资产 v1.19.36）`。
- **`MihomoEngine.kt`**：生成运行时 `config.yaml` 后无条件走 `applyRuntimeGuardrails`（Root `tun` 块直接带 `exclude-package`，并保留自定义 YAML 原有的 exclude 包）；**移除 `tproxy-port` 写入**，`rootOpts.tproxy` 只记录一条「TPROXY 尚未实现」日志；启动日志新增「mihomo 实际将加载：配置名 · N 个节点 + M 个订阅」；`/version` 与构建资产标签不一致时日志明确「以 /version 为准」；状态栏文案用 `versionDisplay`。
- **启动前防呆预检（`QingyuViewModel.requestConnectPreflight` + `MainActivity` + `ConnectPreflightDialog`）**：点仪表盘电源键 / `qingyu://on` 不再直接拉起内核，先在 IO 线程审计当前配置并扫描所有已保存档案；命中拦截时弹窗显示「当前配置没有可用节点 / 只有示例节点 / 节点极少（2 个）」+ 一键「切换到「Kitty」并启动」（激活档案 + 同步策略组/规则 + 立即启动）或「仍然启动」；通过后经 `connectApproved` 回执由 Activity 发起 VPN 授权与启动。预检日志同时写出「mihomo 将加载「X」而节点页来自「Kitty」，两者不一致」的提醒。
- **诚实测速护栏（`MihomoApiClient.fetchProxyNames` + `testAllLatency` / `testLatency`）**：内核运行中先 `GET /proxies` 拿真实加载的节点名，只对命中的节点并发请求 `/proxies/{name}/delay`；0 命中时不再静默 `0/32`，而是 toast + 「节点」页提示条 `当前内核加载的是「iKeLee.lcf」，不包含这 32 个节点；请先切换到「Kitty」档案或重新开启`（自动扫描哪个档案包含这些节点名）；部分命中时只测命中的并注明未测速数量；单节点测速不在内核中同样拦截。
- **「节点」页顶部当前内核档案横幅**：`coreProfileInfo`（`CoreProfileInfo`）实时显示 `当前内核档案：Kitty（32 个节点）` 或 `下次启动加载：…`，示例占位 / 档案与节点列表不一致时变警告色并说明原因（运行中以内核 `/proxies` 实际加载为准）。
- **通知权限引导 + `check_update` 透明**：`NotificationPermissionBanner`（Android 13+ 未授 `POST_NOTIFICATIONS` 或总开关关闭时显示「开启通知权限以接收推更新」，点按走 `ActivityResultContracts.RequestPermission`，被拒回落应用通知设置页）出现在「设置 → 软件更新」与设置主页顶部；`UpdateNotifier` 返回 `reason`（`notification_permission_denied` / `notifications_disabled` / `notify_disabled_by_command` / `notify_failed`），`/mcp` 的 `check_update` 回执带 `notified:false` + `reason`，`status` 回执里 `mihomoVersion` 只报 `/version` 实时值并另给 `mihomoVersionDisplay` / `bundledAssetTag`。
- **TPROXY 诚实护栏**：`Defaults.rootOptMeta`、`RootModeScreen`、`MihomoEngine`、`QingyuViewModel.setRootOpt` 一致标注「iptables TPROXY 尚未实现，Root 模式当前走 /dev/tun」；Root 选项里的 TPROXY 开关禁用 + 「未实现」标签，点击直接 toast 说明，不会再伪装 TPROXY 生效。
- **版本与校验**：`versionCode = 10` / `versionName = "0.3.2"` 同步到 `app/build.gradle.kts`、`Defaults.APP_VERSION`、`YamlExporter.VERSION_LABEL`、`SubscriptionFetcher.UA_QINGYU`、`MihomoEngine` 文案、Loon 转换 / 默认模板 / 资源解析器输出头、`tools/sanity_check.py`。
- **单元测试 `GuardrailsTest.kt`（13 例）**：tun.exclude-package 缺失 / 已有去重 / 流式 / 段缺失；块级与流式 rules 置顶、去重、自定义 relay 主机与 IP 规则、缺失 rules 创建；空 / 占位 / 混合 / Kitty 32 节点审计、proxy-providers 与 providersOnly；预检 empty / placeholder / few / providers_not_loaded / 健康配置放行；版本显示；内置 YAML 与自定义 Kitty YAML 走完整护栏后仍可用且幂等。
- **如实说明 / 真机待验证**：预检只做配置文本静态审计，不验证节点真实连通性；`tun.exclude-package` 与中继 DIRECT 规则需要重新启动内核才生效；节点列表来自订阅更新，不会随配置档案自动切换（横幅会如实标出不一致）；免 Root 模式不启用 mihomo TUN，`exclude-package` 仅写入配置备用。真机待验证：升级 `0.3.2` 后激活 iKeLee.lcf 点开启是否弹出预检弹窗、一键切 Kitty 启动后 `/mcp` 心跳不断、测速数量与当前内核一致、通知权限横幅一键授权后 `check_update` 弹出通知且 `notified:true`。

---

## 17. v0.3.3 更新（手感专版：全局触感震动 + 触感开关 / 下拉刷新 / 策略与连接搜索 / 日志筛选复制）

> 100% 保留 0.3.2 全部能力（同一把 `keystore/qingyu-debug.p12`，可直接覆盖升级）。目标：按 iOS / Loon 的「手感」打磨日常操作，并把 29 组 Loon 配置、长日志、实时连接真正变成手机上顺手可用的界面。

- **新增 `ui/components/Haptics.kt` · 全局触感反馈**：`rememberQyHaptics()` 基于 Compose `LocalHapticFeedback` 封装 `tick()`（清脆轻触，`TextHandleMove`）/ `confirm()`（确认，`LongPress`）/ `warn()`（警示，`LongPress`），全部调用包 `runCatching`，系统关闭震动时安全忽略。已接入：仪表盘电源键连接 / 断开；策略页成员选择与「全部测速」；节点页延迟徽章与「测速」；规则页长按菜单、启用 / 禁用、删除确认、规则集删除；底部 Tab 切换；下拉刷新越过阈值吸附与松手刷新；诊断日志筛选、复制、清空、回到最新。
- **全局持久化触感开关（设置 → 外观与主题 →「触感震动反馈」）**：`AppState.hapticsEnabled: Boolean = true`（DataStore 持久化，重置配置恢复默认开）；`MainActivity` 用 `CompositionLocalProvider(LocalQyHapticsEnabled provides hapticsEnabled)` 注入根组合，`rememberQyHaptics(enabled = LocalQyHapticsEnabled.current)` 实时读取 —— 关闭后全 App 所有触感立即静默，重新打开时在设置页立刻给一次确认触感；`QingyuViewModel.setHapticsEnabled` 写日志「已开启 / 已关闭触感震动反馈」。
- **下拉刷新（Material 3 `PullToRefreshBox`，Compose BOM 2024.11.00 / Material 3 1.3.1）**：新增统一容器 `ui/components/QyPullRefresh.kt`（`@file:OptIn(ExperimentalMaterial3Api::class)`，用主题色 `surface` + `accent` 的 `PullToRefreshDefaults.Indicator`；监听 `state.distanceFraction >= 1f` 越过阈值时 `tick()` 吸附触感，松手 `confirm()`）。接入 4 个核心列表：**节点页** → `refreshSubscriptions()` 更新全部订阅；**策略页** → `testAllLatency()` 诚实测速；**连接页** → `refreshConnectionsNow()` 立即 `GET /connections` 一次（内核未连接如实提示「内核未连接，暂无实时连接可刷新」）；**诊断日志页** → 回到最新日志并短暂显示刷新指示。刷新状态来自 ViewModel 的 `subsRefreshing / testingAll / connectionsRefreshing`，不再用假延时。
- **搜索栏（Liquid Glass 风格 `QyField`，带一键 ✕ 清空）**：
  - **策略页**：按策略组名、类型、成员节点名、当前选中项过滤，标题行显示「匹配 X/Y 个策略组」，空结果给出「没有匹配「…」的策略组或成员节点」——29 组 Loon 配置（如 `iKeLee.lcf`）也能秒找；
  - **连接页**：按主机 / 域名 / 规则 / 规则内容 / 进程 / 类型 / 协议 / 策略链过滤，累计条数变为「活跃连接 · 匹配 X/Y」，空结果给出「没有匹配「…」的活跃连接（共 N 条）」。
- **诊断日志页升级（`DiagLogScreen.kt`）**：筛选胶囊 **全部 / 错误 / REMOTE / ENGINE / VPN / CONFIG**（错误按「失败 / 错误 / 异常 / 超时 / 无法 / error / fail / exception / timeout」关键词，其余按真实 `[TAG]` 前缀）；顶部与筛选栏一键 **「复制全部日志」/「复制筛选 N 条」**（`LocalClipboardManager` + `AnnotatedString`，Toast 确认「已复制全部 N 条日志」+ 触感）；长日志时右下角出现「↑ 最新」悬浮按钮回顶；空日志 / 空筛选结果 / 刷新中均有中文提示；错误筛选行用 `warn` 色突出。
- **`QingyuVpnService.kt` 协程化**：移除 `runBlocking` 与单线程 `Executor`，改为服务级 `CoroutineScope(SupervisorJob() + Dispatchers.IO)` + `lifecycleMutex` 串行化启动 / 停止，`startInternal` 改为 `suspend fun` 直接 `app.configStore.state.first()`；`onDestroy` 调用 `serviceScope.cancel()`，VpnService 生命周期与广播时序不变。
- **版本与校验**：`versionCode = 11` / `versionName = "0.3.3"` 同步到 `app/build.gradle.kts`、`Defaults.APP_VERSION`、`YamlExporter.VERSION_LABEL`、`SubscriptionFetcher.UA_QINGYU`、`MihomoEngine` 文案、Loon 转换 / 默认模板 / 资源解析器输出头、`tools/sanity_check.py`（新增 v0.3.3 全套断言：Haptics / QyPullRefresh / 搜索 / 日志筛选复制 / 触感开关 / VPN 无 runBlocking）。
- **如实说明 / 真机待验证**：下拉刷新与触感在模拟器 / 编译环境无法感知，需真机体验；连接页下拉仅额外拉一次 `/connections`（平时仍每 2 秒自动轮询）；策略页搜索只过滤界面上的策略组，不改变实际分流；诊断日志「错误」筛选基于关键词，可能包含提示性文案；触感强度由系统 HapticFeedback 常量决定（未使用 Vibrator 自定义波形），系统关闭震动或省电模式下不会震动。

---

## 18. v0.3.4 更新（修自相矛盾双黄框 / 配置壳 + 订阅池自动合体 / 过滤机场提示假节点 / Root 守护心跳加固）

> 100% 保留 0.3.3 全部能力（同一把 `keystore/qingyu-debug.p12`，可直接覆盖升级）。目标：把 Loon 的「配置模板（`iKeLee.lcf`）+ 订阅节点（`Kitty`）」真正合成一套跑，并修掉截图里互相打架的双黄框。

- **Loon 式「配置壳 + 订阅池」自动合体（新增 `core/engine/SubscriptionMerger.kt`，纯 Kotlin 可单测）**：激活带 `proxy-providers:` 或本地节点 1–2 个的自定义模板时，`MihomoEngine.buildRuntimeYaml()` 会自动把当前活跃订阅的真实节点合并进 `proxies:`、把订阅链接作为真实 `proxy-providers` 条目挂进模板、并把 provider 追加到模板所有带 `use:` 的筛选策略组（如 `iKeLee.lcf` 的 9 个过滤组）；**模板原有 20 个策略组与 22 条规则原样保留**。启动日志写明：`已将订阅「Kitty」真实节点（30 个）并入配置档案「…iKeLee.lcf」运行`。
- **启动前防呆不再误拦带 `proxy-providers` 的模板**：`preflightDecision()` 对 provider 配置壳一律放行；只有 0 节点 0 provider / 纯示例占位 / 纯 1–2 节点且无订阅池可合体才拦截，且拦截弹窗不再重复弹一遍底部 Toast。
- **过滤机场提示信息假节点 + 修复地区代码误判**：`UniversalResourceParser.isFakeInfoNodeName()` 识别并过滤「剩余流量 / 距离下次重置 / 套餐到期 / 到期时间 / 官网 / 群组 / 更新订阅 / Traffic / Expire / Reset / Website」等假节点（进入 `skippedProxies` 与 `fakeInfoNodes`，不再显示成 VLESS 节点）；历史版本已入库的假节点在启动时自动清理。`UriParser.guessCode()` 先剥离「114.53 GB / 24 天」这类流量、时长单位，两字母代码要求词边界且全大写或紧邻数字——`GB` 不再被当成英国、`URL/update/Russia` 不再误配。
- **「节点」页只剩至多 1 条横幅**：内核档案横幅与诚实测速提示合并到同一张卡（有提示时变警示色并给「知道了」），文案主语永远是**实际加载的档案**（`RuntimeGuardrails.testBlockedNotice / testBlockedNodeNotice / testPartialNotice`），不再出现「当前内核加载的是 Kitty，请先切换到 Kitty」；切换档案时自动清掉旧测速提示。横幅会显示「已自动并入订阅「Kitty」30 个真实节点」，且节点匹配数按合体后的真实运行配置统计，不再误报「与节点列表不一致」。
- **Root 远程守护心跳加固（`res/raw/qingyu_remote_daemon.sh`）**：`curl --connect-timeout 8 --max-time 15` / busybox·toybox `wget -T 15 -t 1`；响应写临时文件 + 硬超时 20 秒直接 kill 客户端本体（不再用命令替换管道，避免被杀掉的子进程占着管道把守护挂死）；`dumpsys` 用 `timeout 8` 包住；`remote.env` 临时读不到不再退出；心跳失败 3 秒快速重试、恢复后日志记录中断时长。App 启动检测到手机上的旧版守护会自动静默升级并重启（`RootDaemonInstaller.upgradeIfOutdated`，脚本带 `# QINGYU_DAEMON_VER=0.3.4-hardened` 标记）。
- **版本与校验**：`versionCode = 12` / `versionName = "0.3.4"` 同步到 `app/build.gradle.kts`、`Defaults.APP_VERSION`、`YamlExporter.VERSION_LABEL`、`SubscriptionFetcher.UA_QINGYU`、`MihomoEngine` 文案、Loon 转换 / 默认模板 / 资源解析器输出头、`tools/sanity_check.py`（新增 v0.3.4 全套断言）；新增 `SubscriptionMergerTest.kt`（假节点识别、GB 不当英国、Base64 订阅过滤假节点、provider 模板放行、配置壳 + 订阅池合体与幂等、诚实测速提示不自相矛盾）。
- **如实说明 / 真机待验证**：合体只在**配置壳**上触发（含 `proxy-providers` 或本地 1–2 个节点）；若 `iKeLee.lcf` 的筛选策略组本身没有 `use:` 列表，Kitty 节点仍会作为真实 `proxies` 存在于内核中，但未必被某个分流策略组引用；订阅节点来自上一次「更新订阅」的解析结果（`state.nodes`），合体不额外联网，订阅源则由 mihomo 启动后自行拉取；Root 守护 0.3.4 需 App 升级后首次打开（Root 模式下）自动升级生效，未授予 Root 授权时不会弹窗打扰。

---

## 19. v0.3.5 更新（根治电信 IPv6 DNS 污染 + 心跳 / 更新自动走本机代理）

> 100% 保留 0.3.4 全部能力（同一把 `keystore/qingyu-debug.p12`，可直接覆盖升级）。现象（真机拍照证据）：Root `/dev/tun` 模式下 `tun.exclude-package` 豁免了 `cc.tanin.qingyu` 自身，App 的 OkHttp 直连因此走系统 DNS；中国电信把 `qingyu-relay.tanin4527.workers.dev` 污染成 Facebook 黑洞 IPv6 `2a03:2880:f131:83:face:b00c:0:25de`，`RemoteRelayClient`（`Proxy.NO_PROXY`）心跳 100% 超时，`UpdateManager` 下载 GitHub APK 也在 10–20 秒内断掉。

- **新增 `core/net/RelayDns.kt`（纯 JVM 可单测）**：`isPoisonedIp()` 识别 `2a03:2880:*`、`face:b00c` hextet、回环 / 链路本地 / 已知欺骗 IPv4（`104.21.10.20` 这类 Cloudflare IPv4 不误判）；`filterAndOrderHosts / filterAndOrderAddresses` 过滤污染地址并把 **IPv4 排在 IPv6 前面**；`SafeDns : okhttp3.Dns` 在系统 DNS 没有干净 IPv4（被污染 / 超时 / 只有 IPv6）时自动回退 **DoH**（`https://223.5.5.5/dns-query`、`https://1.1.1.1/dns-query` 标准 wire-format，以及 `https://dns.alidns.com/resolve` / `https://1.1.1.1/dns-query` JSON API）。
- **新增 `core/net/SmartHttp.kt` + `LocalProxy` + `RoutePlanner`（纯 JVM 可单测）**：探测本机 mihomo 混合端口 `127.0.0.1:7890` 是否在监听；`SmartHttp.execute()` 按 `RoutePlanner.plan()` 依次尝试通道——直连抛 `IOException`（DNS 污染 / IPv6 超时 / 连接失败）时自动切换备用通道（HTTP 非 2xx 不切换），每次尝试前回调 `onAttempt(通道)` 供日志 / UI 显示。
- **远程心跳双通道（`QingyuRemoteService.kt`）**：直连客户端改为 `Proxy.NO_PROXY` + `RelayDns.SafeDns.INSTANCE`（过滤污染 · IPv4 优先 · DoH 回退）；直连异常且 `127.0.0.1:7890` 可达时自动改用本机 HTTP 代理完成心跳 / 指令回执（域名交给 mihomo 用干净 DNS 解析，且中继域名本来就有置顶 `DIRECT` 规则，不会绕圈），日志记 `直连异常（疑似 DNS 污染/IPv6 超时），已自动切换本机代理通道恢复心跳`，直连恢复后记 `直连通道已恢复（安全 DNS · IPv4 优先 · DoH 回退）`（只在通道切换时记一次，不刷屏）。
- **应用内更新双通道 + 断源续传（`UpdateManager.kt`）**：检查更新（`releases/latest` 302 / HEAD / api.github.com 增强）与 APK 下载统一走 `SmartHttp`——本机 mihomo 7890 可达时**优先走本机代理**（失败回落直连），否则直连优先（安全 DNS），直连失败且代理可达时自动切代理。下载 `connectTimeout = 15s` / `readTimeout = 60s` / `callTimeout = 5 分钟`，超时 / EOF / 不完整自动重试最多 3 次并支持 `.part` 断点续传（`Range: bytes=N-`，服务器忽略 Range 就截断重写）；`UpdateUiState.Downloading.statusText` 与日志 / 弹窗明确显示 **`正在通过本机代理下载 v0.3.5…`** 或 **`正在直连下载 v0.3.5…`**。
- **Root 守护脚本（`res/raw/qingyu_remote_daemon.sh`）**：版本标记 `# QINGYU_DAEMON_VER=0.3.5-ipv4-fallback`；`http_post` 的 `curl` 优先 `-4 --connect-timeout 6 --max-time 12`（仅 IPv4）；失败且本机 `127.0.0.1:7890` 在监听（`local_proxy_listening` 读 `/proc/net/tcp` 的 `0100007F:1ED2 ... 0A` 或 `ss -ltn`）时，改走本机代理 `-x` 重试一次并记日志；`RootDaemonInstaller.SCRIPT_VERSION_MARK` 同步为 `0.3.5-ipv4-fallback`，App 启动自动静默升级旧守护。
- **版本与校验**：`versionCode = 13` / `versionName = "0.3.5"` 同步到 `app/build.gradle.kts`、`Defaults.APP_VERSION`、`YamlExporter.VERSION_LABEL`、`SubscriptionFetcher.UA_QINGYU`、`MihomoEngine` 文案、Loon 转换 / 默认模板 / 资源解析器输出头、`tools/sanity_check.py`（新增 v0.3.5 全套断言）；新增 `RelayDnsTest.kt`（11 例：污染 IP 识别、IPv4 优先排序、SafeDns DoH 回退、DoH wire/JSON 解析、路由顺序、LocalProxy 探测、SmartHttp 直连失败自动切本机代理实测、下载版本号文案）。
- **如实说明 / 真机待验证**：DoH 回退与代理切换在本地 JVM 单测 + 本地 HTTP 服务实测通过（`SmartHttp` 直连失败→本机代理 200；守护 `http_post` 直连成功 / 直连失败→7890 代理成功 / 无代理失败三路）；真机需升级 0.3.5 后观察：① 电信 Wi-Fi 下远程心跳日志不再长时间超时，出现在线或「已自动切换本机代理通道恢复心跳」；② 软件更新页下载显示「正在通过本机代理下载 v0.3.5…」并完成；③ `/data/adb/qingyu/remote-daemon.log` 出现 `ver=0.3.5-ipv4-fallback`。

## 20. v0.3.6 更新（更新下载通道：自动 / 本机代理 / 5 大镜像 + 自定义 + 测速 / 直连 + 实时速度）

> 100% 保留 0.3.5 全部能力（同一把 `keystore/qingyu-debug.p12`，可直接覆盖升级）。

- **用户可选下载通道（`Models.kt` · `AppState` 持久化）**：新增 `updateChannel: UpdateChannel`（`AUTO` 自动（推荐）/ `PROXY` 本机代理 / `MIRROR` 镜像加速 / `DIRECT` 直连，默认 `AUTO`）、`selectedMirrorId`（默认 `"auto"`，或 5 个内置镜像 id，或 `"custom"`）、`customMirrorUrl`（默认空）；`ConfigStore` 加载时做枚举 / 未知镜像兜底（`coerceInputValues`）。
- **新增 `core/net/UpdateChannels.kt`（纯 JVM 可单测）**：
  - `UpdateMirrors`：5 个实测可用的 GitHub 镜像 `https://gh-proxy.org/`、`https://gh-proxy.com/`、`https://hk.gh-proxy.com/`、`https://cdn.gh-proxy.com/`、`https://ghproxy.net/` + 1 个可选自定义镜像前缀；`normalizePrefix` 规范化尾斜杠 / 多余斜杠 / 补 `https://`，拒绝非 http(s)、空格、查询串、锚点、用户信息；`mirrorUrl` = `前缀 + 原 GitHub URL`（原 URL 的 `https://` 原样保留、不出现双斜杠）；
  - `UpdateRoutePlanner`：按通道规划尝试顺序——`AUTO` 本机代理可达 → 本机代理 → 镜像（测速顺序 / 默认顺序）→ 直连，代理未监听 → 镜像 → 直连；`PROXY` 只走 `127.0.0.1:7890`（未监听返回空 + 明确提示）；`MIRROR` 只走镜像（选中具体镜像只用它 / `auto` 尝试全部 / `custom` 只用自定义）；`DIRECT` 只直连；
  - `SpeedFormat`（`KB/s` / `MB/s`）、`SpeedMeter`（500ms 滑动窗口估算实时速度，服务端重写时自动重置）、`MirrorProbeResult`（`120 ms` / `不可用` / `40 ms · 302 → 正常`）与测速排序 / 自动择优顺序。
- **`UpdateManager.kt` 执行**：
  - `UpdateDownloadConfig`（通道 + 镜像选择 + 自定义地址 + 测速顺序）传入 `downloadApk` / `fetchLatestRelease`；下载按规划路线逐条尝试，状态文案实时显示来源（`正在通过镜像 gh-proxy.org 下载 v0.3.6…` / `正在通过本机代理下载…` / `正在直连下载…`），`onSpeed` 回传实时速度，弹窗显示如 `正在通过镜像 gh-proxy.org 下载 v0.3.6 · 4.2 MB/s`；
  - **无总时长上限**：下载客户端 `callTimeout = 0`，`connectTimeout = 15s` / `readTimeout = 60s` 只用于发现完全卡死的连接；单条通道最多重试 3 次；
  - **跨通道 / 跨镜像 `.part` 断点续传**：一条镜像 / 通道中途失败后**保留 `.part`**，下一条通道用 `Range: bytes=N-` 续传；服务器返回 `200`（忽略 Range）才从 0 重写；完成后按 `asset.size` 精确校验才原子重命名，大小不符删除 `.part` 并切换下一条通道；
  - `probeMirrors()`：并发探测 5 大镜像 + 自定义镜像（`镜像前缀 + 仓库 README 原始文件`、`Range: bytes=0-65535`、6 秒超时、跟随重定向），返回真实延迟 / 状态码；
  - `check_update`（`UpdateNotifier`）与 `fetchLatestRelease()` 同样遵守 `updateChannel`。
- **设置 → 软件更新 页「下载通道」分组（`SettingsSubpages.kt`）**：`SegmentedToggle` 选择 `自动 / 本机代理 / 镜像加速 / 直连`，下方提示当前通道策略与本机代理 `127.0.0.1:7890` 在线 / 未运行状态；选中 `自动` 或 `镜像加速` 时显示「镜像节点」列表（`自动择优` + 5 大内置镜像 + 自定义镜像输入框与有效性校验），右上角 `测速` 按钮并发探测并显示真实延迟；`QingyuNavHost` / `QingyuViewModel` 接入 `setUpdateChannel / setSelectedMirror / setCustomMirrorUrl / probeUpdateMirrors`。
- **版本与校验**：`versionCode = 14` / `versionName = "0.3.6"` 同步到 `app/build.gradle.kts`、`Defaults.APP_VERSION`、`YamlExporter.VERSION_LABEL`、`SubscriptionFetcher.UA_QINGYU`、`MihomoEngine` 文案、Loon 转换 / 默认模板 / 资源解析器输出头、`tools/sanity_check.py`（新增 v0.3.6 全套断言）；新增 `UpdateChannelsTest.kt`（9 例：镜像 URL 构造 / 非法自定义地址拒绝 / 5 大镜像清单 / 四通道 × 代理可达不可达路由 / 镜像选择与自定义 / 速度格式化 / 窗口测速与重写 / 测速文案与排序）。
- **如实说明 / 真机待验证**：本地 JVM 单测覆盖镜像 URL 构造与四通道路由规划；沙箱内 curl 实测 5 大镜像对 `镜像前缀 + https://github.com/Tanin4527/QINGYU/raw/main/README.md`（Range 0-65535）均返回 200/206（hk / cdn 经 302 重定向正常）。真机需升级 0.3.6 后观察：① 软件更新页切到「镜像加速」点「测速」能显示 5 个镜像延迟；② 选「镜像加速 / gh-proxy.org」下载时显示 `正在通过镜像 gh-proxy.org 下载 v0.3.6… · x MB/s` 并跑完；③ 中途断网 / 超时后重试能凭 `.part` 续传；④「本机代理」通道在 mihomo 未运行时给出明确提示。

---

## 开源许可与第三方声明

轻羽（QINGYU）以 GNU General Public License v3.0（GPL-3.0）发布，完整许可文本见仓库根目录的 [`LICENSE`](LICENSE) 文件。使用、复制、修改与再分发本项目时，应遵守 GPL-3.0 的条款，包括保留版权与许可声明，并在分发修改版本或二进制文件时按该许可提供相应的完整源代码。

### 第三方开源组件：MetaCubeX/mihomo

轻羽依赖 [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) 作为代理内核：`core-native/go.mod` 直接依赖 `github.com/metacubex/mihomo v1.19.36`，且 APK 内置由该上游组件构建/获取的 `libmihomo.so`。MetaCubeX/mihomo 以 GPL-3.0 许可发布，其版权归上游作者与贡献者所有；本声明不改变上游组件自身的许可与版权归属。项目中其他第三方依赖分别适用其各自的开源许可，依赖清单以仓库内的构建文件（如 `core-native/go.mod`）为准，本节不替代各依赖自身的许可文本与声明。

### 源码获取方式

- **轻羽源码**：https://github.com/Tanin4527/QINGYU 。分发 APK 或其他二进制文件时，应同时提供与该版本对应的完整源代码，或按 GPL-3.0 的要求提供获取相应源代码的方式；接收者可从上述仓库取得与所分发版本对应的源码（以对应版本标签或提交为准）。
- **mihomo 上游源码**：https://github.com/MetaCubeX/mihomo ；本项目当前使用的 `v1.19.36` 对应源码见 https://github.com/MetaCubeX/mihomo/tree/v1.19.36 ，上游发布与许可说明见其仓库根目录。

### 外部协议与格式兼容说明

轻羽为互操作目的兼容或提及 Clash / Mihomo YAML、Loon `.conf`、Surge、Quantumult X 等外部配置格式、协议名称与字段语义；相关名称与商标归其各自权利人所有，提及仅用于说明兼容性，不表示与相关项目或权利人存在隶属、授权或背书关系。用户自行导入的订阅、节点与配置文件的权利与合规责任由用户自行承担；仓库内示例仅使用 `example.com` 等占位内容，不包含真实订阅地址或凭据。
