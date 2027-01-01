# 轻羽 QA 自动化与真机防断联规范（QA-179）

> 目标分支：`beta/v0.4.0-preview`。本文是零电脑（没有本机电脑 + 安卓真机）条件下的 QA 底座说明：
> 云端模拟器先跑冒烟与截图，Roborazzi 负责界面回归「改前 / 改后 / 差异」三联图，
> S20 Root 真机通过 Tailscale + Termux SSH / 无线 ADB 接管时保证代理不会把控制通道自己掐断。
> 文中所有地址、密钥一律是占位符，**严禁写入真实密钥或真实 IP**。

## 1. 云端模拟器冒烟：`.github/workflows/ui-smoke.yml`

- **触发方式**：仅 `workflow_dispatch`（手动触发），只读权限 `contents: read`，不签名、不发布、不动 `main`。
  在 GitHub Actions 页面点 *Run workflow*，或：
  `gh workflow run ui-smoke.yml --ref beta/v0.4.0-preview`
- **运行环境**：`ubuntu-latest` + KVM（`/dev/kvm` 权限）→ JDK 17 → Android SDK（`platforms;android-35`、`build-tools;35.0.0`）
  → Gradle 8.10.2 → `gradle :app:assembleDebug` → `reactivecircus/android-emulator-runner@v2`
  （`api-level: 35`、`target: google_apis`、`arch: x86_64`、`profile: pixel_6`，关闭动画与快照）。
- **冒烟步骤**：
  1. `adb install -r app/build/outputs/apk/debug/app-debug.apk`，确认包名 `cc.tanin.qingyu` 已安装；
  2. `adb shell am start -W -n cc.tanin.qingyu/.MainActivity` 启动应用，等首帧稳定后 `dumpsys gfxinfo cc.tanin.qingyu reset`；
  3. 用 `uiautomator dump` 按文本定位点按，`adb shell screencap -p` 逐屏抓图：
     `01-dashboard`（首页/仪表盘）、`02-policy`（策略）、`03-settings`（设置）、
     `04-nodes`（节点，从仪表盘统计卡子页进入）、`05-rules`（规则，从仪表盘统计卡子页进入）；
     某个入口找不到时只打 `::warning::` 跳过，不让冒烟假失败；
  4. 采集 `adb shell dumpsys gfxinfo cc.tanin.qingyu framestats`（原始帧耗时分桶）与汇总
     `dumpsys gfxinfo cc.tanin.qingyu`，外加末尾 300 行 `logcat`；
  5. `actions/upload-artifact@v4` 上传 `artifacts/`（`if: always()`，保留 14 天）：`screens/*.png`、
     `gfxinfo-framestats.txt`、`gfxinfo-summary.txt`、`logcat-tail.txt`。
- **边界（必须如实标注）**：`x86_64` 模拟器里应用壳与 Compose 界面可跑，但内置 mihomo 内核只有 `arm64-v8a`，
  模拟器不验证真内核隧道与真实流量；掉帧数据也只是软件渲染（`swiftshader_indirect`）下的参考值。
  真机结论仍以 S20 真机验收 / 压测报告为准（`device: not_verified` → 真机报告补齐）。

## 2. Roborazzi 截图三联图（改前 / 改后 / 差异）接入路线

目标：不靠人截图对照，每次 UI PR 自动给出「改前（基准）/ 改后（本次）/ 差异（高亮）」三联图并作为 PR artifact 留档。
**本单只落路线文档，不提前引入依赖**（避免单 PR 膨胀）；接入由后续 `ROBO-*` 工单执行。

1. **依赖（仅测试配置）**：在 `gradle/libs.versions.toml` 增加 Robolectric 与 Roborazzi 版本/库，
   在 `app/build.gradle.kts` 加 `testImplementation`（Robolectric + `androidx.compose.ui:ui-test-junit4` 已有 + Roborazzi）
   和 Gradle 插件 `io.github.takahirom.roborazzi`；版本以接入时官方最新稳定版为准并写死，不追 SNAPSHOT。
2. **固定渲染条件**：JVM 单测内用 `@RunWith(RobolectricTestRunner::class)` + `@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")`，
   用 Compose `createComposeRule()` 渲染首页 / 策略 / 节点 / 规则 / 设置 5 个关键界面（与模拟器冒烟同样 5 屏，便于交叉核对）。
3. **截图三联图**：
   - 改前基准：`gradle :app:recordRoborazziDebug` 生成并提交基准图（`*_expected.png` 或仓库约定的基线目录）；
   - 改后：PR 内 `gradle :app:verifyRoborazziDebug` 渲染本次界面（`*_actual.png`）；
   - 差异：同一任务自动输出对比图（`*_compare.png`，差异像素高亮），校验失败即 PR Check 红灯；
   - 把三张图按「改前 / 改后 / 差异」顺序放进 PR artifact（`actions/upload-artifact@v4`），最优再贴到 PR 评论。
4. **增量落地顺序**：先接 1 屏（仪表盘）跑通 record → verify → compare，再扩到 5 屏；
   基线图只在**有意的界面改动** PR 中一起提交，禁止在修 bug 的 PR 里偷偷刷新基线。
5. **成本控制**：只截关键屏、不跑全量像素遍历；截图基线图片压缩后入库，单 PR 体量仍受第 3 节约束。

## 3. 单 PR 体量规范

- **上限：单 PR 改动 ≤ 300 行、diff ≤ 20KB**（含增删行与正文；`git diff --shortstat origin/beta/v0.4.0-preview...HEAD`
  与 `git diff origin/beta/v0.4.0-preview...HEAD | wc -c` 自查）。
- 超过就拆单：按 `filesTouched` 严格互斥拆分，一个 PR 只做一件事；截图基线等二进制不塞进功能 PR。
- 大改动用多张小 PR 接力（每张都保持 PR Check 全绿、可单独回滚），不做「一锅炖」。
- 严禁把真实密钥、真实 IP、`s20-lab/` 私有脚本写进 PR、文档、测试或截图。

## 4. S20 Root 真机防断联规范（Tailscale + Termux SSH / 无线 ADB）

拓扑：S20 常驻 Tailscale（地址属于 `100.64.0.0/10` 网段），控制端经 Tailscale 访问：

- 无线 ADB：`adb connect <S20_TAILSCALE_IP>:5555`
- Termux SSH：`ssh -p 8022 <S20_USER>@<S20_TAILSCALE_IP>`

代理（轻羽 / mihomo / Loon）一旦把 TUN 默认路由盖住 `100.64.0.0/10` 或局域网，控制通道立刻断开、且无人值守现场无法自愈。
因此以下硬约束**必须同时满足**：

1. **`route-exclude-address`（mihomo TUN）**：`tun.route-exclude-address` 排除 `100.64.0.0/10`（Tailscale）
   以及局域网 `192.168.0.0/16`、`10.0.0.0/8`、`172.16.0.0/12`、`127.0.0.1`（回环）。
   Loon / 轻羽导出配置对应使用 `bypass-tun`（同一组网段），确保 Tailscale 与 LAN 流量直连。
2. **`exclude-package`**：`tun.exclude-package` 至少包含 `cc.tanin.qingyu`（自身防环回）与 `com.termux`
   （Termux 的 sshd / 看门狗脚本流量直连，不被 VPN 抓走）；需要时把 ADB 守护相关包一并排除。
   轻羽内置 `RuntimeGuardrails` 的 `exclude-package` 注入与中继域名 `DIRECT` 规则保持不变。
3. **60 秒看门狗**：Termux 侧脚本每 60 秒检查 `tailscaled` 存活、`sshd`（8022）端口、`adb tcpip 5555` 状态，
   异常即自动重启并写本地日志；控制端也以 60 秒节奏探测 `<S20_TAILSCALE_IP>`，失败重连而不是人工等现场。
4. **接管顺序与回滚**：先确认 Tailscale 在线并排除网段（`route-exclude-address` / `bypass-tun` + `exclude-package`），
   再开启代理 TUN；改配置前保留上一份可用配置，断联时 60 秒看门狗与本地回滚脚本先兜底。
5. **零真实密钥 / 零真实 IP**：公开仓库、文档、PR、截图里只允许出现占位符
   `<S20_TAILSCALE_IP>`、`<TS_AUTHKEY>`、`<S20_USER>`；真实 IP、Tailscale auth key、SSH 登录信息只存在私有
   `projects/qingyu/s20-lab/`（严禁进公开仓库 / APK / 文档 / Actions 日志）。

## 5. 验收与遗留

- 本单交付：`.github/workflows/ui-smoke.yml`、本文档、`app/src/test/java/cc/tanin/qingyu/ui/UiSmokeChecklistTest.kt`
  三文件；单测校验工作流关键项、文档关键段落与「无硬编码密钥/真实 IP」。
- 真机验证：未验证（本单只改 workflow / 文档 / JVM 单测）；云端模拟器首跑需维护者手动 `workflow_dispatch` 触发一次，
  用 `GITHUB_PAT` 推送（GitHub App 缺 `workflows` 权限）。
- 遗留：Roborazzi 依赖与 5 屏基线尚未接入（按第 2 节顺序另开单）；S20 脚本实际部署仍以私有 `s20-lab/` 为准。
