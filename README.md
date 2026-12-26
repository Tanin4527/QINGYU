# 轻羽 Android（cc.tanin.qingyu）

「轻羽」原生安卓工程：与 `projects/qingyu/LOON-SPEC.md` 和 v0.8.1 原型（`projects/qingyu/prototype/index.html`）一一对齐，
用 Kotlin + Jetpack Compose 实现 iOS 27 Liquid Glass 界面、5 个底部 Tab 与全屏子页，并通过 **GitHub Actions** 自动打出可安装的 `.apk`。

> **诚实边界（v0.1.2）**
> - 工程可以干净编译、安装、打开，界面上的节点 / 策略 / 规则 / 订阅 / DNS / Host Map / Root 双模式 / 深链均可交互并持久化到 DataStore。
> - **mihomo（Clash.Meta）Go 内核尚未接入**：`CoreEngine` 目前是 `MihomoEngineStub`，不会处理真实流量；`VpnService` 只建立无路由占位 TUN（不接管网络）。
> - 演示数据全部是 `example.com` 占位，不含任何真实节点凭据。
> - 界面里的「测速」是本地按地区估算，日志里如实标注「本地估算（内核未接入，非真实测速）」。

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

`applicationId = "cc.tanin.qingyu"`，`versionName = "0.1.2"`，`versionCode = 3`。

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
└── app/
    ├── build.gradle.kts                # 包名、SDK 版本、Compose、DataStore、Navigation、Serialization、OkHttp
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml         # 权限 / QingyuVpnService(BIND_VPN_SERVICE) / qingyu:// 深链
        ├── res/
        │   ├── values/{strings,colors,themes}.xml
        │   ├── mipmap-anydpi-v26/ic_launcher*.xml   # 自适应图标
        │   └── drawable/{ic_launcher_foreground,ic_stat_qingyu}.xml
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
            │   ├── engine/CoreEngine.kt       # CoreEngine 接口 + MihomoEngineStub + DiagLog 环形缓冲
            │   ├── vpn/QingyuVpnService.kt    # VpnService 生命周期脚手架（前台通知 / 无路由占位 TUN / 状态广播）
            │   ├── root/RootManager.kt        # su 只读检测、CA 挂载计划、TPROXY 计划、Pinning 默认绕过名单
            │   └── net/SubscriptionFetcher.kt # OkHttp 拉取订阅 + Subscription-Userinfo 解析
            └── ui/
                ├── QingyuViewModel.kt  # StateFlow<AppState> + 所有操作（持久化 / 规则 / 节点 / 订阅 / 设置 / 重置）
                ├── QingyuNavHost.kt    # Scaffold + 5 Tab NavigationBar + NavHost（含全屏子页路由）
                ├── theme/Theme.kt      # iOS 27 Liquid Glass 颜色令牌（light / dark / auto）
                ├── components/Glass.kt # GlassGroup / GlassRow / StatusPill / SectionHeader / SegmentedToggle 等
                └── screens/
                    ├── DashboardScreen.kt  # 仪表盘：连接大开关 + 免 Root/Root 胶囊 + 模式切换 + bento + 快捷策略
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
5. `python3 tools/sanity_check.py`（XML / YAML / Kotlin 括号 / import / 密钥扫描 / 版本号）
6. `gradle assembleRelease --no-daemon --stacktrace`（`isMinifyEnabled = true` + `isShrinkResources = true`，R8 代码 + 资源压缩）
7. `gradle assembleDebug --no-daemon --stacktrace`（不依赖提交 `gradle-wrapper.jar`）
8. `apksigner verify --print-certs` 校验 `app/build/outputs/apk/release/app-release.apk` 已正确签名
9. `actions/upload-artifact@v4` 上传 `qingyu-release-apk` 与 `qingyu-debug-apk`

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
