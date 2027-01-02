# 轻羽合规与上架专项调研：开源许可、隐私/软件说明与去品牌核查

> 工位：RES-35（seat 35）· 日期：2026-12-28 · 基线：`main`（应用版本 0.3.13 / versionCode 21）
> 范围：只读核查真实仓库文件与官方政策页，产出可直接落地的清单与「设置 → 关于轻羽」四件套定稿。
> 本文是工程合规调研，不是法律意见；正式上架前涉及 GPL 边界、商标与各地区网络服务监管的问题，应由执业律师复核。

## 0. 结论先行（P0 阻塞项）

轻羽当前形态更接近「可独立分发的开源本地网络工具」，**还不能原样上 Google Play / F-Droid**。阻塞点不在界面，而在许可文件、预置示例数据、敏感权限与可执行文件下载四件事：

| # | 阻塞项 | 证据（仓库内） | 上架前必须做到 |
|---|---|---|---|
| P0-1 | 仓库根目录**没有 `LICENSE`、`NOTICE`、`THIRD_PARTY_NOTICES`** | 根目录仅有 README/ARCHITECTURE 等，无许可文件 | 给轻羽自身选定许可证（建议 GPL-3.0，见 §2.1）；新增 `LICENSE` + `NOTICE`/`THIRD_PARTY_NOTICES.md`；应用内「开源许可」页同步 |
| P0-2 | 内置 GPL-3.0 内核二进制，但应用内无许可证全文与对应源码入口 | CI 下载 MetaCubeX/mihomo v1.19.36 打入 `libmihomo.so`（`.github/workflows/build-apk.yml`）；关于页仅一行版本说明（`SettingsSubpages.kt:763`） | 应用内附 GPL-3.0 全文、版权声明、内核版本与对应源码链接（精确到 tag）；发布页同步提供 |
| P0-3 | 首启预置「看起来像真的」示例节点/用量/到期 | `Defaults.kt`：12 个示例节点带延迟 ms、示例订阅 `usedGb=68.4/totalGb=200.0/expire=2027-03-15`、规则集条数 148/9840/4116 | 商店版默认空状态；或所有示例显著标注「示例」且延迟/用量显示为「—」，不得冒充真实测速与真实用量 |
| P0-4 | Play 高风险权限与自更新 | `AndroidManifest.xml`：`QUERY_ALL_PACKAGES`、`REQUEST_INSTALL_PACKAGES`、前台服务 `specialUse`、开机自启、忽略电池优化 | Play 版做 flavor 裁剪：移除自更新安装权限；分应用代理走声明或改有限查询；逐项提交声明与演示视频 |
| P0-5 | 应用内下载并执行新内核/新 APK | `CoreUpdater.kt` 下载 mihomo 并替换执行；`UpdateManager.kt` 下载 APK 安装 | Play/F-Droid 版禁用「下载可执行文件」通道，更新只走商店；独立分发版保留但必须验签+校验哈希并明示 |
| P0-6 | 发布签名是仓库内公开的 debug key | `app/build.gradle.kts` 注释与 `keystore/qingyu-debug.p12`（口令写在构建脚本中） | 正式分发换私有 release key（Play 用 Play App Signing）；旧 key 视为已公开，任何人都能签出同签名包 |
| P0-7 | 订阅拉取冒用第三方客户端 UA | `SubscriptionFetcher.kt`：主 UA `clash-verge/v1.7.7`，回退 `Loon/3.5.5`；轻羽自身 UA 已定义但未作主请求 | 改为轻羽自身 UA 为主；兼容 UA 仅在用户显式开启「兼容模式」时使用并在隐私说明中披露 |

做完 P0 后，推荐路线：**先独立分发（GitHub Releases，GPL-3.0 全开源）→ 再 F-Droid（需源码构建内核）→ 最后评估 Google Play（组织账号 + VpnService 声明 + flavor 裁剪）**。理由见 §3。

---

## 1. 真实依赖与内置二进制清单

核查方法：逐文件读 `app/build.gradle.kts`、`gradle/libs.versions.toml`、`.github/workflows/build-apk.yml`、`core-native/go.mod`、`AndroidManifest.xml`。下表只列**仓库里真实声明**的依赖；传递依赖（如 Okio、kotlinx-coroutines、protobuf-lite 等）未在本地跑 Gradle 解析，须在 CI 用依赖报告/SBOM 补全（见 §2.4），本文不编造传递依赖版本。

### 1.1 当前 APK 真正带的东西（v0.3.13）

| 组件 | 版本/来源 | 许可证 | 备注 |
|---|---|---|---|
| MetaCubeX/mihomo 内核二进制 `libmihomo.so`（arm64-v8a，PIE 可执行） | v1.19.36，CI 从官方 GitHub Release 下载 `mihomo-android-arm64-v8-v1.19.36.gz` 解压打入，不进 git | **GPL-3.0**，且上游附加要求：非 MetaCubeX 关联的下游项目名称不得含 `mihomo` | 这是全包许可义务最重的一件，见 §2.1。轻羽名称本身合规；界面里把内核称作 mihomo 属来源说明，应保留在许可页、弱化在营销文案 |
| 轻羽自身 Kotlin 代码 | 0.3.13，`cc.tanin.qingyu`，minSdk 26 / targetSdk 35，仅 arm64-v8a | **未声明**（无 LICENSE） | 未声明 = 默认保留全部权利，第三方无权再分发；与「开源」定位矛盾，P0-1 |
| 发布签名 | 仓库内 `keystore/qingyu-debug.p12` | — | P0-6 |

### 1.2 Gradle 直接依赖（`gradle/libs.versions.toml` + `app/build.gradle.kts`）

运行时依赖（进 APK）：

| 依赖 | 版本 | 许可证 |
|---|---|---|
| AndroidX Core KTX (`androidx.core:core-ktx`) | 1.15.0 | Apache-2.0 |
| AndroidX Lifecycle runtime-ktx / viewmodel-compose | 2.8.7 | Apache-2.0 |
| AndroidX Activity Compose | 1.9.3 | Apache-2.0 |
| Jetpack Compose BOM（ui / ui-graphics / ui-tooling-preview / material3 / material-icons-extended） | BOM 2024.11.00 | Apache-2.0（Material Icons 同为 Apache-2.0） |
| AndroidX Navigation Compose | 2.8.4 | Apache-2.0 |
| AndroidX DataStore Preferences | 1.1.1 | Apache-2.0 |
| kotlinx-serialization-json | 1.7.3 | Apache-2.0 |
| OkHttp (`com.squareup.okhttp3:okhttp`) | 4.12.0 | Apache-2.0；其内置 Public Suffix List 数据为 MPL-2.0，NOTICE 中应单列 |
| Kotlin 标准库与 Compose/Serialization 编译器插件（随 Kotlin 2.0.21 引入运行时部分） | 2.0.21 | Apache-2.0 |

仅测试/调试（**不进正式 APK**，许可页可不列，但仓库 NOTICE 建议注明）：

| 依赖 | 版本 | 许可证 |
|---|---|---|
| JUnit 4 (`junit:junit`) | 4.13.2 | Eclipse Public License 1.0 |
| AndroidX Test JUnit / Espresso Core / Compose UI Test | 1.2.1 / 3.6.1 / BOM | Apache-2.0 |
| Compose ui-tooling / ui-test-manifest（debugImplementation） | BOM | Apache-2.0 |

构建期工具（不随 APK 分发，无需应用内署名，但 F-Droid 要求工具链自由）：Android Gradle Plugin 8.7.3、Kotlin Gradle 插件 2.0.21、Gradle 8.10.2（CI 提供）、JDK 17（Temurin）、Android SDK 35。

未发现的项（全仓文本扫描）：Firebase / Crashlytics / Sentry / 友盟 / Bugly / 广告 SDK / 统计 SDK 均无命中；无 `AD_ID` 权限。这对 Play Data safety 与 F-Droid 是利好，隐私定稿可如实写「无广告、无第三方统计」。

### 1.3 `core-native/`（v0.4.0 规划，尚未进当前 APK）

- `core-native/go.mod`：模块 `cc.tanin.qingyu/core-native`，Go 1.23，直接依赖仅 `github.com/metacubex/mihomo v1.19.36`；其余约 130 个 `// indirect` 模块（sing 系、tailscale 系、quic-go、gvisor 等）随 mihomo 引入。
- 形态变化：从「独立进程执行 GPL 二进制」变成「`libclash.so` 静态链接进应用进程 + `libbridge.so` JNI 桥」。这会显著改变 GPL 分析（见 §2.1），且每个 indirect 模块的许可证都要进 SBOM——其中包含 GPL-3.0（sing-box 系）、BSD-3-Clause（Tailscale 系）、MIT/Apache-2.0 等多种，**不能只写一行 mihomo**。
- `core-native/README.md` 提到的 `build-libclash.yml` 在当前 `main` 的 `.github/workflows/` 里尚不存在（只有 `build-apk.yml`、`pr-check.yml`），文档与仓库现状不一致，上架材料引用前先对齐。

### 1.4 权限清单（`AndroidManifest.xml`）

`INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE`（VPN 服务与远程诊断服务各一）、`POST_NOTIFICATIONS`、`REQUEST_INSTALL_PACKAGES`、`QUERY_ALL_PACKAGES`、`RECEIVE_BOOT_COMPLETED`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`；`allowBackup=false`（利好）。无定位、通讯录、短信、存储等敏感权限。

---

## 2. 开源许可义务（必须署名与源码链接）

### 2.1 GPL-3.0 内核：当前形态与未来形态要分开谈

- **当前形态（独立进程）**：轻羽把未修改的 mihomo 官方二进制作为独立可执行文件随包分发、运行时以子进程启动并通过本地控制器 API 通信。按 GPL-3.0 的「聚合（mere aggregation）」与 FSF 对独立程序的解释，这通常不必然要求轻羽自身代码改用 GPL；但分发二进制本身仍触发 GPL-3.0 第 4/6 条义务：**附许可证全文、保留版权与无担保声明、提供对应源码（Corresponding Source）的获取方式**。只给上游仓库首页不够，应精确到所分发版本：`https://github.com/MetaCubeX/mihomo/releases/tag/v1.19.36` 及该 tag 的源码归档，并保证链接长期可达（或在自己的 Release 页镜像源码包）。
- **未来形态（JNI 静态链接）**：`libclash.so` 把 mihomo 代码链接进同一进程并经 JNI 深度互调，被认定为「基于 GPL 程序的作品（work based on the Program）」的风险显著升高；届时整个组合大概率须按 GPL-3.0 分发。**建议直接把轻羽自身定为 GPL-3.0**，一劳永逸消除边界争议，也与 F-Droid 路线一致；若坚持宽松许可，须在 JNI 落地前拿书面法律意见。
- **名称限制**：上游 README 明示非关联下游项目名称不得含 `mihomo`。应用名「轻羽 / Qingyu」合规；但包名、商店标题、图标、宣传语不得做成 `mihomo` 官方或衍生品牌（如「mihomo 轻羽版」）。界面内「内置 mihomo 内核」是事实性来源说明，保留在关于/许可页即可，首页与商店文案改称「内置开源网络内核」。
- **不得附加限制**：使用声明里不能写「禁止逆向/禁止再分发内核」之类与 GPL 冲突的条款；可以写使用风险与合规责任，但不能剥夺 GPL 已授予的权利。
- **热更新内核**：`CoreUpdater` 允许用户把内核换成更新版官方二进制；每换一个版本，对应源码义务随之更新，许可页应动态显示当前内核版本与对应 tag 链接，而不是写死。

### 2.2 Apache-2.0 组件（AndroidX/Compose/Kotlin/OkHttp 等）

Apache-2.0 第 4 条要求再分发时：附许可证副本、保留版权/专利/商标/署名声明、若上游带 `NOTICE` 文件则在分发物中包含其署名内容（可放在应用内许可页）。Apache-2.0 不授予商标权（第 6 条）：可以在许可页写「Jetpack Compose — Apache-2.0」，不能把 Google/Android/Compose 品牌用在应用名、图标或暗示背书的宣传里。

### 2.3 其他

- JUnit 4（EPL-1.0）只在测试中，不进 APK，无需应用内署名；若将来分发测试包再补。
- OkHttp 内置 Public Suffix List（MPL-2.0）：在 NOTICE 中单列一行数据来源与许可链接。
- 字体/图标：当前未见第三方字体文件；Material Icons Extended 为 Apache-2.0，随 Compose 一并署名。应用图标若含第三方素材，须单独核查（仓库内未见素材许可说明，建议补 `docs/ASSETS.md` 或在 NOTICE 注明自创）。
- 规则集/Geo 数据：当前默认规则集是 `example.com` 占位；将来若内置 GeoIP/GeoSite 等数据文件，必须逐项核查其许可（如 CC BY 需署名）后再打包。

### 2.4 落地动作（许可）

1. 仓库根新增 `LICENSE`（建议 GPL-3.0 全文）、`NOTICE` 或 `THIRD_PARTY_NOTICES.md`（逐项：组件、版本、许可证、版权方、上游链接）。
2. 应用内「设置 → 关于轻羽 → 开源许可」内置同一份清单 + GPL-3.0/Apache-2.0 全文（离线可读，不能只给外链）。
3. CI 增加 SBOM/依赖许可报告（如 Gradle `dependencies` 解析 + license 插件），发版时把报告附在 Release；`core-native` 落地时对 Go 模块跑 `go-licenses` 同等处理。
4. 每个 Release 页固定三件：APK SHA-256、对应源码链接（轻羽 tag + 内核 tag）、第三方许可清单链接。

---

## 3. 平台合规要点

### 3.1 Google Play（最难，建议最后）

- **VpnService 政策**：只有以 VPN 为核心功能的应用才能建设备级隧道；必须在商店 listing 中说明 VpnService 用途、设备到隧道端点加密、提交 Play Console 声明表（含 ≤90 秒演示视频）。轻羽的隧道端点是**用户自备节点**，加密与否取决于节点协议——listing 与声明里必须如实写「连接用户自行配置的服务器，轻羽不提供节点服务」，不能宣称「全程加密」。
- **突出披露与同意（prominent disclosure）**：若经 VpnService 访问/收集个人或敏感数据，须在应用内正常使用路径中单独弹窗披露并取得主动同意，不能只写在隐私政策里。轻羽本地处理流量、默认不上传，仍建议首次开启连接前做一页独立披露（文案可复用 §4.3 隐私说明要点），既满足审核也建立信任。
- **隐私政策与 Data safety**：必须有公开 URL 的隐私政策（非 PDF），应用内与 Console 双入口；Data safety 表即使「不收集」也要填，且与实际行为一致。注意三处容易漏报：① 自动检查更新默认开启（`autoCheckUpdate=true`）会向 GitHub/镜像发请求；② 默认 DNS 指向第三方（223.5.5.5、119.29.29.29、AliDNS/腾讯 DoH、Cloudflare/Google DoH 回退）；③ 远程诊断/中继（默认关闭、地址用户自填）开启后会上传设备状态心跳。Play 版应默认关自动更新检查或改走 Play 更新，并把远程功能做成显式 opt-in + 单独披露。
- **高风险权限**：`QUERY_ALL_PACKAGES`（已安装应用清单属个人敏感信息）仅限核心功能确需广域可见且要交声明表；分应用代理是合理用途，但要准备演示与说明，能改有限 `<queries>` 就改。`REQUEST_INSTALL_PACKAGES` 仅限「分发应用包为核心功能」的应用，轻羽自更新**不符合**，Play 版必须移除该权限与自更新安装通道。`FOREGROUND_SERVICE_SPECIAL_USE` 需在 Console 声明用途子类型（Manifest 已写 subtype，文案需与实际一致）。忽略电池优化、开机自启也要能解释核心必要性。
- **下载可执行文件**：Play 政策禁止应用从商店外下载可执行代码绕过审核。内核热更新（下载并执行新 `libmihomo.so`）与 APK 自更新在 Play 版都必须禁用，内核随包固定、更新走 Play 版本更新。
- **不得预置假节点/假用量**：商店截图与首启体验不得展示不存在的节点、延迟与流量（见 P0-3）；功能宣称须与实装一致，未实装能力（如 MITM/TPROXY）不得在 listing 中当作已提供功能宣传。
- **账号与签名**：VPN 类应用在 Play 往往需要组织开发者账号并完成身份验证（以提交时 Console 要求为准）；使用 Play App Signing，放弃仓库内公开 debug key。
- **目标 API 与 64 位**：当前 targetSdk 35、仅 arm64-v8a；提交时按 Play 当期 target API 要求复核，arm64-only 可接受但要在 listing 注明设备要求。

### 3.2 F-Droid（与开源定位最契合，但构建要求硬）

- **全自由软件**：应用及全部依赖须为 FLOSS 许可、可用自由工具链从源码构建；禁止专有统计/广告 SDK——轻羽现状无此类 SDK，利好。前提是先给轻羽自身定自由许可证（P0-1）。
- **必须源码构建内核**：F-Droid 不接受「CI 下载预编译 mihomo 二进制打入」的配方；二进制依赖须来自源码构建或可信仓库。需要把 mihomo（及未来 `core-native`）做成可在 F-Droid 构建环境复现的源码构建步骤，这是 F-Droid 路线的主要工程量。
- **不得自下载可执行文件**：内核热更新/APK 自更新在 F-Droid 版须移除或改为仅提示、由 F-Droid 客户端更新；未经明确同意下载可执行文件会被拒。
- **Anti-Features 标注**：依赖用户自备节点/订阅服务、默认第三方 DNS、远程中继等可能被标 `NonFreeNet`/`TetheredNet`/`Tracking`（若心跳上报）等；如实申报、提供可替换端点与关闭开关，比被动发现好。
- **商标**：F-Droid 同样要求不侵犯第三方商标；应用名与图标不得借用 Loon/Clash/mihomo 品牌（见 §5）。
- **元数据**：需 Fastlane 结构描述、截图、更新日志；应用 ID 用自有域名反写（`cc.tanin.qingyu` 需确认域名控制权，否则提前改名成本更低）。

### 3.3 独立分发（GitHub Releases 等，当前最适合）

- 许可义务与商店无关、照样适用：GPL-3.0 全文、对应源码、NOTICE、SHA-256 校验值随每个 Release 发布；下载页写清「不提供节点/订阅服务」。
- 签名：换私有 release key 并公布证书指纹；旧 debug key 已公开，继续用它等于放弃防伪造——独立分发用户靠签名连续性升级，换 key 要做一次性迁移说明。
- 自更新通道保留时：只从官方 Release 拉取、校验 SHA-256 与签名、失败不安装；镜像通道（gh-proxy 等第三方镜像）要在隐私说明中披露请求会经过第三方，并给「仅直连」选项（现有设置已具备，文案对齐即可）。
- 国内分发注意：若面向中国大陆用户公开提供下载与更新服务，涉及网络服务与应用分发的合规要求与境外商店不同，须单独评估，本文不展开。

### 3.4 第三方商标引用边界（Loon / Clash / Surge 等）

- **允许的（指示性合理使用）**：在兼容性说明中如实写「可导入 Clash YAML / Loon.conf 格式的配置文件」，前提是真支持、不暗示官方关联、不使用对方 Logo、不把对方品牌放进应用名/副标题/图标。
- **不允许的**：应用名或商店标题含 Loon/Clash；宣传语「Loon 安卓版」「Clash 官方客户端」；图标仿冒对方视觉识别；冒用对方客户端 UA 向订阅服务器取数（P0-7——这同时是商标与诚实信用问题，面板按 UA 返回内容时，冒用等于伪装成另一产品）。
- **内部代码命名**（`core/loon/`、`LoonConfConverter` 等）不直接面对用户，商标风险低，但开源后会被视为品牌依附信号，建议逐步改中性命名（见 §5）。
- Tailscale / WireGuard / Magisk / KernelSU / APatch / GitHub 等名称出现在功能说明中属事实性引用，保留时加一句「各商标归其权利人所有，轻羽与其无关联」即可（已写入 §4.4）。

---

## 4. 「设置 → 关于轻羽」四件套定稿（可直接复制）

使用说明：以下四段为可直接贴进应用页面的中文定稿。方括号 `` 为上架前必须替换/确认的占位（联系方式、生效日期、源码地址）。版本号与内核版本应由程序动态注入，不要写死。隐私说明按当前代码事实撰写（无广告/统计、远程默认关、自动检查更新默认开、默认第三方 DNS）；若 Play/F-Droid 版改了默认行为，须同步改文案。

### 4.1 软件说明

> **关于轻羽**
>
> 轻羽是一款本地网络配置与连接管理工具，帮助你导入、整理和启用自己已有的网络配置，在本机完成分流规则、策略组与连接状态的管理。
>
> 轻羽本身不提供任何代理节点、订阅或网络加速服务，也不销售流量套餐。你需要自行准备合法可用的服务器或订阅，并对其来源与使用负责。应用内出现的示例节点与示例订阅仅用于演示界面，不可用于实际连接。
>
> 轻羽的连接功能基于设备本地运行的开源网络内核实现。免 Root 模式通过 Android 系统的 VPN 接口（VpnService）转发本机流量；Root 模式需要你主动授予 Root 权限。两种模式都只处理你这台设备上的流量。
>
> 版本：【应用版本】（内核版本：【内核版本】）
> 源码与更新：https://github.com/Tanin4527/QINGYU
> 反馈渠道：【邮箱或 Issue 地址】

### 4.2 开源许可

> **开源许可**
>
> 轻羽使用以下开源软件，感谢其作者与社区。完整许可证文本可在本页下方离线查看，也可通过链接获取对应源码。
>
> - 网络内核：MetaCubeX/mihomo【内核版本】，GNU 通用公共许可证第 3 版（GPL-3.0）。源码：https://github.com/MetaCubeX/mihomo/releases/tag/【内核版本】
> - AndroidX 与 Jetpack Compose（含 Material 3 与 Material Icons）：Apache License 2.0，版权归 The Android Open Source Project。
> - Kotlin 标准库与 kotlinx.serialization：Apache License 2.0，版权归 JetBrains s.r.o. 及 Kotlin 贡献者。
> - OkHttp：Apache License 2.0，版权归 Square, Inc.；其内置的 Public Suffix List 数据采用 Mozilla Public License 2.0。
>
> 轻羽自身源代码按【GPL-3.0】发布：https://github.com/Tanin4527/QINGYU
>
> 上述软件均按其许可证「按原样」提供，不附带任何明示或默示担保。你依据 GPL-3.0 对网络内核享有的复制、修改与再分发权利，不受本应用使用声明的限制。

### 4.3 隐私说明

> **隐私说明**（生效日期：【YYYY-MM-DD】）
>
> 轻羽的设计原则是：配置和流量默认只留在你的设备上。
>
> **我们不收集什么**
> 轻羽没有广告，不接入第三方统计或崩溃上报 SDK，不收集你的通讯录、定位、短信、通话记录或广告标识。我们不运营节点服务，也看不到你通过自备服务器传输的内容。
>
> **只保存在本机的数据**
> 你导入的订阅链接、节点、规则与全部设置保存在应用私有存储中，不会上传到我们的服务器。卸载应用将删除这些数据；应用已关闭系统自动备份。订阅链接通常含有访问凭据，请勿把含真实订阅的截图或日志分享给他人。
>
> **会发出网络请求的情况**
> - 连接功能：开启后，本机流量将按你的规则发送到你自行配置的服务器；该服务器能看到什么，取决于其运营方与你使用的协议，请选择你信任的服务。
> - 订阅与规则集更新：仅向你填写的订阅/规则集地址请求，并读取其返回的流量与到期信息用于本机显示。
> - 域名解析：默认使用第三方 DNS 服务（如 223.5.5.5、119.29.29.29 及公共 DoH 服务）解析域名，你可以在设置中更换为自选 DNS。
> - 版本检查：默认在启动时向 GitHub 查询新版本（可在设置中关闭）；若你选择镜像通道，请求会经过相应的第三方镜像服务。
> - 远程诊断（默认关闭）：仅当你主动开启并填写自己的中继地址后，应用才会向该地址发送设备状态心跳（如内核是否运行、版本号）；不开启则不发送。
> - 分应用代理：为列出可选择的应用，应用会读取本机已安装应用列表，该清单只在本机使用，不上传。
>
> **权限说明**
> VPN 权限用于转发本机流量；通知权限用于显示连接状态；开机自启与忽略电池优化仅在你开启相应功能后用于保持连接/远程服务；安装应用权限仅用于你主动确认的应用内更新（商店版本不包含此功能）。
>
> **你的选择**
> 你可以随时关闭连接、关闭版本检查与远程诊断、删除订阅与配置，或卸载应用以删除全部本地数据。
>
> 联系我们：【邮箱】

### 4.4 使用声明

> **使用声明**
>
> 1. 轻羽是本地工具软件，不提供节点、订阅、加速或任何网络接入服务。应用内示例数据不可用于实际连接，示例延迟与用量不代表真实服务质量。
> 2. 你应确保自己配置的服务器、订阅与使用方式符合所在国家/地区的法律法规及相关服务条款；因使用第三方服务产生的后果由你与该服务提供方承担。
> 3. 连接功能会改变本机流量的路由路径，可能影响部分应用的可用性、计费与安全策略；Root 模式会修改系统网络配置，操作前请自行备份重要数据。
> 4. 本软件按「原样」提供，不保证无中断、无错误或适用于特定目的；在法律允许范围内，开发者不对使用本软件造成的间接损失承担责任。本条不限制开源许可证赋予你的权利，也不排除法律规定不可排除的责任。
> 5. 文中提及的 Loon、Clash、Surge、Quantumult X、Tailscale、WireGuard、Magisk、KernelSU、GitHub 等名称与商标归其各自权利人所有；轻羽与上述产品及公司无隶属、授权或背书关系，提及仅用于说明配置格式兼容性与功能来源。

---

## 5. 去品牌核查：品牌词清单与替换建议

### 5.1 扫描口径与结果（与任务单「39 个文件」的出入说明）

2026-12-28 对 `main` 全仓 136 个文本文件（排除 `.git`、keystore 与二进制）做只读子串扫描，结果如下。任务单所说「全站 39 个文件」未能按任何单一口径复现：仅 `Loon` 一词即命中 38 个文件，品牌词并集达 97 个文件。以下以本次实测为准，后续清理单应引用本节口径。

| 品牌词 | 命中文件数 | 命中次数 | 定性 |
|---|---:|---:|---|
| Loon | 38 | 496 | 第三方闭源产品品牌，清理重点 |
| Clash / clash | 43 | 577 | 第三方品牌/格式名，格式语境可保留指示性使用 |
| mihomo / Mihomo | 83 | 1578 | 内核上游名，许可页保留、营销面弱化 |
| MetaCubeX | 19 | 122 | 上游组织名，许可/来源说明保留 |
| Surge / Quantumult / Shadowrocket | 11 | 84 | 兼容格式说明，指示性使用 |
| sing-box | 7 | 173 | 仅文档调研，未进应用 |
| Tailscale | 20 | 142 | 功能所指服务本身，事实性保留+无关联声明 |
| Magisk / KernelSU / APatch | 16 | 117 | Root 方案事实性引用，保留 |
| WireGuard | 10 | 37 | 协议名，保留 |
| **并集（上列主要品牌词）** | **97** | **3289** | 含内部标识、注释、测试与历史文档 |

关键区分：97 个文件里绝大多数是**内部标识符、注释、测试与历史调研文档**，不直接构成商标使用。真正需要优先清理的是**用户可见文案、商店素材与对外请求标识**。按优先级分三档：

### 5.2 P0：用户可见 / 对外标识（上架前清完）

| 位置 | 现状 | 替换建议 |
|---|---|---|
| `core/net/SubscriptionFetcher.kt` | 请求 UA 为 `clash-verge/v1.7.7`，回退 `Loon/3.5.5` | 主 UA 改 `QingYu/<版本> (Android)`（常量已存在）；兼容 UA 做成用户显式开关并披露 |
| `ui/screens/NodesScreen.kt` | 「导入 Clash YAML」「mihomo YAML 配置」「订阅链接（mihomo YAML / Loon 订阅）」等 | 改「导入 YAML 配置」「YAML 配置」「订阅链接（YAML / .conf 订阅）」；格式兼容细节收进帮助页一处指示性说明 |
| `ui/screens/PoliciesScreen.kt`、`RulesScreen.kt` | 「配置文本（Loon 草案）」「Loon 内置 REJECT」等 | 改「配置文本（草案）」「内置 REJECT」 |
| `core/model/Defaults.kt` | 示例订阅名「主力机场 · 示例订阅」、深链说明「mihomo / Loon 配置」、示例节点延迟/用量 | 商店版空状态；保留示例则全标注「示例」且数值显示「—」 |
| `MainActivity.kt`、`QingyuApp.kt`、`core/vpn/QingyuVpnService.kt` | 通知/日志文案「启动 mihomo 内核」「轻羽 · mihomo」 | 用户面改「启动网络内核」「轻羽」；日志可保留内核名便于排障 |
| `AndroidManifest.xml` 注释、`core/icon/AppIconManager.kt` | 「可切换桌面图标（Loon 风格）」 | 删除品牌类比，改中性描述；图标视觉不得仿冒对方 |
| `SettingsSubpages.kt:763` | 关于行「内置 MetaCubeX/mihomo 构建资产…」 | 保留在开源许可页（来源说明）；关于首页改「内置开源网络内核，许可见『开源许可』」 |
| 商店 listing / 截图 / README 首屏 | 尚未上架；README 大量品牌词 | 标题与首屏只用轻羽自有品牌；兼容格式用一句话指示性说明，不堆品牌词做关键词 |

### 5.3 P1：内部命名（开源前逐步改，不阻塞功能）

- 包名与类名：`core/loon/` 包、`LoonConfConverter`、`LoonConfConverterTest`、日志标签与转换警告文案中大量「Loon/mihomo」对照说明。建议改中性名：`core/conf/`、`ConfConverter`；警告文案改「.conf 格式 / 内核」表述，保留必要的格式字段名（如 `[Proxy]` 段名属格式本身，不必改）。
- 内核相关标识：`MihomoEngine`、`MihomoApiClient`、`libmihomo.so`、`mihomo.pid` 等是实现事实，改名成本高且无商标收益，**保留**；只需确保对外文案分层（见 P0）。
- `tools/sanity_check.py` 中品牌词断言随 P0/P1 同步更新，避免门禁与文案互相打架。

### 5.4 P2：历史文档（保留，加注即可）

`docs/OPEN-SOURCE-*.md`、`docs/intel/*`、`docs/ARCHITECTURE.md`、`docs/LANES-10.md`、`docs/TASK-BOARD.md` 中的品牌词属调研与工程记录，指示性使用成立，**不必删除**；建议在 README 与 docs 首页各加一句无关联声明（文案见 §4.4 第 5 条）。`sing-box`、`Shadowrocket`、`box_for_magisk` 等仅出现在文档中，未进应用，无需处理。

### 5.5 替换词表（统一口径）

| 原词（用户面） | 替换 |
|---|---|
| mihomo 内核 | 网络内核（许可页写全名与版本） |
| Clash YAML | YAML 配置（帮助页注：兼容 Clash 格式） |
| Loon .conf / Loon 配置 | .conf 配置（帮助页注：兼容 Loon 格式） |
| Loon 风格/草案/内置 | 删除品牌词，只留功能描述 |
| 机场 | 订阅服务（示例数据中删除） |
| 真内核 | 内核（去掉营销化修饰，避免暗示官方） |

---

## 6. 上架路线与检查表

### 6.1 推荐顺序

1. **独立分发正规化**（1 个版本内可完成）：定 GPL-3.0、补 LICENSE/NOTICE、应用内四件套、换私有签名、Release 附源码链接与 SHA-256、UA 改自有、示例数据标注。
2. **F-Droid**：内核源码构建配方、移除自下载可执行文件、Fastlane 元数据、Anti-Features 申报。
3. **Google Play**：组织账号、VpnService 声明与视频、prominent disclosure、Data safety、权限裁剪 flavor（去自更新/内核热更新）、商店素材去品牌与去假数据。

### 6.2 发版前检查表（每版过一遍）

- [ ] 内核版本与许可页、Release 源码链接三处一致（精确到 tag）
- [ ] `THIRD_PARTY_NOTICES` 与本版依赖报告（SBOM）一致，无新增未署名组件
- [ ] 首启与截图无假节点/假延迟/假用量；未实装功能无「已启用」误导文案
- [ ] 隐私说明与本版实际网络请求一致（更新通道、DNS 默认值、远程开关默认值）
- [ ] 签名证书指纹与公布值一致；APK SHA-256 已随 Release 发布
- [ ] 商店文案无第三方品牌作标题/关键词；兼容性表述为指示性使用
- [ ] 权限清单无新增高风险权限；有则先补声明材料再发版

---

## 附：来源

仓库内证据：`app/build.gradle.kts`、`gradle/libs.versions.toml`、`settings.gradle.kts`、`.github/workflows/build-apk.yml`、`.github/workflows/pr-check.yml`、`core-native/go.mod`、`core-native/README.md`、`app/src/main/AndroidManifest.xml`、`app/src/main/java/cc/tanin/qingyu/core/model/Defaults.kt`、`app/src/main/java/cc/tanin/qingyu/core/net/SubscriptionFetcher.kt`、`app/src/main/java/cc/tanin/qingyu/ui/screens/SettingsSubpages.kt`。品牌词计数为 2026-12-28 对 `main` 的只读文本扫描（口径见 §5.1）。

官方/上游来源（2026-12-28 查阅）：

- MetaCubeX/mihomo 上游 README（GPL-3.0 与下游命名限制）：https://raw.githubusercontent.com/MetaCubeX/mihomo/Alpha/README.md
- GNU GPL-3.0 全文：https://www.gnu.org/licenses/gpl-3.0.dbk
- Apache License 2.0 全文（第 4/6 条）：https://flex.apache.org/about-licensing.html
- Google Play VpnService 政策说明：https://support.google.com/googleplay/android-developer/answer/12564964
- Google Play `QUERY_ALL_PACKAGES` 政策：https://support.google.com/googleplay/android-developer/answer/10158779?hl=en
- Google Play `REQUEST_INSTALL_PACKAGES` 政策：https://support.google.com/googleplay/android-developer/answer/12085295?hl=en-GB
- F-Droid Inclusion Policy：https://f-droid.org/docs/Inclusion_Policy/
- F-Droid Anti-Features：https://f-droid.org/docs/Anti-Features/
