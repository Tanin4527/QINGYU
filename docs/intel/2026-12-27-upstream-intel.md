# 2026-12-27 上游情报：mihomo v1.19.36 / FlClash 换核 / sing-box 1.15 beta / Android 16 KB

- 员工：muse-11（RES-11，座位 11）
- 范围：mihomo、sing-box、FlClash、ClashMetaForAndroid（CMFA）、v2rayNG、Box for Root、Android 15/16
- 约束：只产出本报告，不改任何 Kotlin 业务代码。轻羽源码路径取自办公室看板各座位 `filesTouched`，未在本机检出轻羽仓库核对行号，故只标文件、不标行号。
- 严重度：致命 / 严重 / 体验 / 细节

## 最急 3 条

1. **【严重】FlClash 已换核且 REALITY+vision 仍有可复现握手失败**——轻羽若把 FlClash 的配置/行为当兼容基准，会继承错误预期；同一份配置在 mihomo 下正常、在 Concord 下 TLS 握手失败，说明这是内核差异而非配置问题。证据见下文第 2 条。
2. **【严重】mihomo v1.19.36 新增 Naive 入/出站与 sudoku v2，且修了 trojan ws 分享链接丢 host、ss 旧分享链接 padded base64**——轻羽的 URI 解析/导出若不跟进，用户导入新节点会静默丢字段。证据见下文第 1 条。
3. **【严重】Android 16 KB 页大小：2027-02-01 起不支持的更新无法在 Google Play 发布**——轻羽随包/热更的 mihomo 原生二进制必须持续校验 ELF 对齐，不能只验一次。证据见下文第 6 条。

## 逐条情报

### 1. mihomo v1.19.36：Naive、sudoku v2、分享链接修复

- 严重度：**严重**（新协议字段 + 分享链接静默丢字段）
- 证据：https://github.com/MetaCubeX/mihomo/releases
  - `feat: add sudoku v2 (tsudoku) support (#3643)`
  - `feat: support advertise-tags for Tailscale outbound (#3632)`
  - `feat: add Naive inbound/outbound support`、`feat: add Naive UoT support`，及 `fix: data losing in Naive outbound`
  - `fix: keep the host parameter of trojan ws share links in converter (#3674)`
  - `fix: decode padded base64 in legacy ss share links (#3649)`
  - `fix: UID/PROCESS-NAME rules miss IPv4 traffic from dual-stack sockets on Linux (#3497)`
  - Full Changelog：`v1.19.35...v1.19.36`
- 对轻羽的影响：
  - UriParser 若未识别 `naive://` / sudoku v2 相关参数，应至少给出可读的「不支持」原因，而不是静默降级或丢字段；trojan ws 的 `host` 与 ss padded base64 两种旧链接要加回归样本。
  - 热更内核升到 v1.19.36 前，先用 `mihomo -t` 预检现有自定义 YAML，避免新内核对旧字段更严格时把可用隧道打掉。
- 对应轻羽源码路径：
  - `app/src/main/java/cc/tanin/qingyu/core/loon/UriParser.kt`
  - `app/src/main/java/cc/tanin/qingyu/core/loon/YamlExporter.kt`
  - `app/src/main/java/cc/tanin/qingyu/core/engine/CoreUpdater.kt`
  - `app/src/main/java/cc/tanin/qingyu/core/engine/MihomoEngine.kt`
- 建议动作：07 号 UriParser 回归集补 trojan-ws-host、ss-padded-base64 两类样本；05 号热更默认版本评估 v1.19.36 并保留 SHA-256 + 16 KB 校验。

### 2. FlClash 0.9.6 起换 Concord 核，0.9.7 仍有 REALITY+vision 握手失败

- 严重度：**严重**（兼容基准漂移；用户会拿 FlClash 行为来对轻羽报 bug）
- 证据：
  - https://concord-net.github.io/FlClash/ （2026-12-15 条目：Go core 已移除，改 Concord 核；relay 组、部分 Shadowsocks cipher、smart 组 LightGBM 选项会被跳过并警告；外部面板 `/restart`、`/upgrade` 不再提供）
  - https://github.com/concord-net/FlClash/issues/3333 （2026-12-20，0.9.7-pre.2 仍复现：同一份 FlClash 生成的 config.yaml，mihomo v1.19.35 下 HTTPS 200，Concord 下 CONNECT 建立后 TLS 握手失败；报告者已排除配置/DNS/节点/TUN 因素）
- 对轻羽的影响：
  - 不要把 FlClash 新版的字段取舍当成 mihomo 语义；轻羽导出 YAML 的基准应是 mihomo 本身。
  - 用户反馈「FlClash 能连、轻羽不能」或反之时，先问清 FlClash 版本与内核，避免误判为轻羽解析 bug。
  - relay 组在 FlClash 新核被跳过，提示轻羽在导入含 relay 的配置时也应明确警告，而不是静默改写。
- 对应轻羽源码路径：
  - `app/src/main/java/cc/tanin/qingyu/core/loon/YamlExporter.kt`
  - `app/src/main/java/cc/tanin/qingyu/core/loon/LoonConfConverter.kt`
  - `app/src/main/java/cc/tanin/qingyu/core/engine/MihomoEngine.kt`
- 建议动作：验收清单里加一条「与 FlClash 对照时记录其版本/内核」；导入 relay 组时给可读警告。

### 3. sing-box 1.14.10 稳定线与 1.15.0 beta 线并行，1.15 有字段弃用

- 严重度：**体验**（轻羽主核是 mihomo；影响在配置互转与用户预期）
- 证据：
  - https://github.com/SagerNet/sing-box/tags （v1.14.10、v1.15.0-beta.3 等标签与日期）
  - https://github.com/SagerNet/sing-box/releases/tag/v1.14.10 （移除已弃用的 CCM/OCM 服务）
  - https://github.com/SagerNet/sing-box/releases/tag/v1.15.0-beta.3 （beta 线修复 TUN 相关问题）
- 对轻羽的影响：
  - 若轻羽有 sing-box 配置导入/导出或字段映射，1.15 beta 的弃用字段不要提前写死；以 1.14 稳定线为准，beta 只做观察。
  - TUN 的 UDP 空数据报、TCP dispatch 等修复提示：轻羽 VPN 模式遇到「连上但某些 UDP 应用异常」时，优先怀疑 TUN 栈与 DNS，而不是节点。
- 对应轻羽源码路径：
  - `app/src/main/java/cc/tanin/qingyu/core/vpn/QingyuVpnService.kt`
  - `app/src/main/java/cc/tanin/qingyu/core/loon/YamlExporter.kt`
- 建议动作：本轮不跟进 1.15 beta 字段；下轮情报复查 1.15 正式版迁移说明。

### 4. CMFA v2.11.39：定时更新订阅失败后重试

- 严重度：**体验**（真实用户踩坑：订阅定时更新失败一次就再也不更新）
- 证据：https://github.com/MetaCubeX/ClashMetaForAndroid/releases
  - `fix: retry scheduled profile update after a failure (#894)`，Full Changelog：`v2.11.38...v2.11.39`
- 对轻羽的影响：
  - 轻羽若有订阅/配置档案定时更新，失败路径必须安排重试（退避），且不能把「上次成功时间」误更新为失败时间，否则用户会以为已是最新。
  - 这与 04 号 ConfigStore.normalize 保留档案同步成员是同一条链路：同步失败重试 + 同步成功后不丢成员，缺一都会表现为「节点莫名消失/过期」。
- 对应轻羽源码路径：
  - `app/src/main/java/cc/tanin/qingyu/core/data/ConfigStore.kt`
- 建议动作：核对轻羽订阅更新的失败重试与时间戳语义，补一条失败后重试的验收项。

### 5. v2rayNG 2.4.x 预览线快速迭代 Xray-core，稳定线仍是 2.3.15

- 严重度：**细节**（协议字段风向标，不直接影响 mihomo 主线）
- 证据：https://github.com/2dust/v2rayNG/releases?page=26
- 说明：检索到的二手汇总称 2.4.9 预览版（2026-12-25）把 Xray-core 更新到 v26.12.22，且有 `blackhole` 出站迁移到 `freedom` + 阻断 firewall 规则的提交；本条未逐项打开该 Release 原文核对，故只作风向记录，不据此改轻羽任何字段。
- 对轻羽的影响：Xray 系字段（如 VLESS 新参数）变化快，UriParser 遇到未知参数时保留原始查询串（rawQuery）比丢弃更安全，便于后续补映射。
- 对应轻羽源码路径：
  - `app/src/main/java/cc/tanin/qingyu/core/loon/UriParser.kt`
- 建议动作：无立即动作；下轮打开 v2rayNG Release 原文再评估。

### 6. Android 15/16：16 KB 页大小与 Play 发布门槛（2027-02-01）

- 严重度：**严重**（发布门槛 + 16 KB 设备上原生库加载失败）
- 证据：https://developer.android.com/guide/practices/page-sizes
  - Android 15 起 AOSP 支持 16 KB 页设备；使用 NDK 库的应用需为 16 KB 设备重建。
  - 目标 Android 15（API 35）及以上的应用必须在 64 位设备上支持 16 KB 页；2027-02-01 起不支持的更新无法在 Google Play 发布。
  - 纯 Kotlin/Java 应用天然支持；风险在随包与热更的原生二进制。
- 对轻羽的影响：
  - 05 号 CoreUpdater 的「16 KB ELF p_align >= 0x4000」校验方向正确，且必须对热更与随包两条路径都生效；只验热更、不验随包仍会在 16 KB 设备上翻车。
  - RELRO 段对齐问题会在运行时以 SIGSEGV 表现，验收时除 p_align 外建议同时查 GNU_RELRO 对齐。
- 对应轻羽源码路径：
  - `app/src/main/java/cc/tanin/qingyu/core/engine/CoreUpdater.kt`
  - `app/src/main/java/cc/tanin/qingyu/core/vpn/QingyuVpnService.kt`
- 建议动作：把 16 KB 检查做成发布前固定门禁（随包 + 热更各一份样本），并在 16 KB 模拟器/设备上跑一次连接验收。

### 7. Box for Root：本轮未确认到 12 月新版

- 严重度：**细节**
- 证据：https://github.com/taamarin/box_for_magisk/releases/tag/v1.10.2
- 说明：检索只确认到该 Release 与项目形态（Magisk/KernelSU/APatch 模块，可选 mihomo/sing-box/xray 等内核，`bin_name` 在 settings.ini 中选择）；未确认 2026 年 12 月是否有新版，故不声称「最新版」。
- 对轻羽的影响：Root 模式用户可能与 Box for Root 共存，轻羽 Root 模式启动前若检测到同类模块占用 TUN/iptables，应给可读提示而非静默失败。此为推断，未经真机验证，标为待验证。
- 对应轻羽源码路径：
  - `app/src/main/java/cc/tanin/qingyu/core/vpn/QingyuVpnService.kt`
  - `app/src/main/java/cc/tanin/qingyu/MainActivity.kt`
- 建议动作：下轮情报直查该仓库 Releases 原文；真机验收加一条与 Box for Root 共存的观察项。

## 本轮未核实事项

- 轻羽仓库未在本机检出：源码路径来自办公室看板，未核对行号与当前实现状态；涉及「若未识别/若有」的表述均为条件式建议，不是已确认缺陷。
- v2rayNG 2.4.9 与 Box for Root 最新版未打开 Release 原文逐项核对，已在条目内标注。
- 本报告未做真机验证。
