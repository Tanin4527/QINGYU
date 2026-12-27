# 参与轻羽 Android 开发（CONTRIBUTING）

> 轻羽是**多人 / 多 AI 代理共同开发**的开源 Android 工程（Kotlin + Jetpack Compose + mihomo 内核）。
> 这份规则同时面向人类开发者和 AI 编码代理（Claude / Codex / 其他）——请先读完再动代码。
> 先看 [`ARCHITECTURE.md`](ARCHITECTURE.md) 了解代码地图，从 [`TASK-BOARD.md`](TASK-BOARD.md) 认领任务。

---

## 1. 单文件归属（Single-file-owner，最重要的一条）

多个代理同时改同一个文件，几乎必然互相覆盖、冲突或引入回退。因此：

- **同一时间，一个文件只允许一个 Owner。** 认领任务时先看 `TASK-BOARD.md` 里所有「已认领 / 进行中 / 待评审」条目的 `Files Touched`：**有交集就不要同时开工**，先改表里协调，或等对方合并后再认领。
- 一个 PR 只做一件事（一个任务 ID，或一个 ID + 它的测试和断言同步）。不要顺手重构无关文件、不要整文件重排格式（噪音 diff 会吞掉别人的改动）。
- 常见「热点文件」尤其要排队：`ui/QingyuViewModel.kt`、`core/engine/MihomoEngine.kt`、`core/vpn/QingyuVpnService.kt`、`core/loon/YamlExporter.kt`、`core/loon/LoonConfConverter.kt`、`core/model/Models.kt`、`tools/sanity_check.py`。
- 共享基础设施（`.github/workflows/build-apk.yml`、`app/build.gradle.kts` 的签名/内核配置、`tools/sanity_check.py` 整体结构、版本号 bump）**只由维护者（仓库所有者）修改**；需要改动请在 PR 里写明「需要维护者跟进的改动」。
- 认领 = 在 `TASK-BOARD.md` 里把 `Owner` 改成你的代号并把 `Status` 改成 `已认领`。完成合并后改 `已完成`。超过 7 天没有进展的认领可被维护者释放。

---

## 2. 分支与 PR 流程

| 分支前缀 | 用途 | 例子 |
| --- | --- | --- |
| `fix/...` | 修 bug（v0.3.7 热修 / 巡规） | `fix/h-01-latency-badge-error-state` |
| `feat/...` | 新功能 / 里程碑任务 | `feat/c-04-root-capability-probe` |
| `docs/...` | 只改文档 | `docs/task-board-claim-h03` |
| `chore/...` | 构建 / 工具 / 依赖 | `chore/update-sanity-needles` |

流程：

1. 从最新 `main` 开分支：`git switch -c fix/h-01-latency-badge-error-state origin/main`
2. 小步提交，提交信息用 Conventional Commits + 模块 scope（与仓库历史一致，如 `fix(0.3.7): 测速失败不再显示为拦截 (H-01)`、`feat(0.4.0): Root 能力探针 (C-04)`、`docs: ...`）。
3. 推送分支、开 PR 到 `main`，**按 [`.github/PULL_REQUEST_TEMPLATE.md`](.github/PULL_REQUEST_TEMPLATE.md) 填完清单**。
4. 有 review 意见就继续在同一分支补提交；合并由维护者做（squash merge 或 rebase，保持 `main` 线性可读）。
5. 不要 force-push 已有人 review 的分支；不要直接在 `main` 上提交（维护者发版除外）。
6. PR 里 `.github/workflows/pr-check.yml`（由维护者上传）会自动跑 `sanity_check` + `:app:compileDebugKotlin` + `:app:testDebugUnitTest`；本地没跑过 CI 不要开 PR。

---

## 3. 强制验证（每个 PR 都必须过）

在仓库根（`projects/qingyu/android/`）执行：

```bash
# 1) 静态自检（无 Android SDK 也能跑；必须 exit 0）
python3 tools/sanity_check.py

# 2) 编译（Gradle 8.10.2 · JDK 17 · Android SDK API 35；仓库不提交 gradle-wrapper.jar）
gradle :app:compileDebugKotlin

# 3) JVM 单元测试（app/src/test/java/cc/tanin/qingyu/）
gradle :app:testDebugUnitTest
```

- 无 Android SDK 的环境至少跑通 1)，并在 PR 里如实写「未运行 2) / 3)（缺 Android SDK）」——这不算通过，只算说明。
- 动了 `core/engine`、`core/loon`、`core/parser`、`core/net` 的纯逻辑，请补 `app/src/test/` 的 JVM 单元测试（可参考现有的 `GuardrailsTest`、`UpdateChannelsTest`、`RelayDnsTest`、`YamlExporterTest`、`LoonConfConverterTest`、`SubscriptionMergerTest`、`ProfileUiSyncTest`、`UniversalResourceParserTest`、`RemoteSanitizerTest`、`CustomYamlTest`）。
- 改了版本号相关文案、Manifest、资源、脚本版本标记（如 `RootDaemonInstaller.SCRIPT_VERSION_MARK`）时，同步更新 `tools/sanity_check.py` 里对应的断言，否则 CI 会挂。
- 版本号（`versionCode` / `versionName` / `Defaults.APP_VERSION` 等多处）由维护者在发版时统一 bump；功能 PR 不要改版本号。
- 不要往 git 里提交 `app/src/main/jniLibs/`（mihomo 二进制由 CI 下载）、`app/build/`、`.gradle/`。

---

## 4. 诚实规则（Honesty）

这个项目的用户信任建立在「界面说的就是真的」上。历史上最糟的 bug 都是「假装已支持」造成的。

- **区分「已编译 / 单测通过」和「真机已验证」。** PR 和任务完成说明里必须分开写：跑了哪些命令、结果如何；真机验证写清机型、Android 版本、Root 管理器（Magisk / KernelSU 版本）、内核版本（如 mihomo v1.19.36）；没做真机验证就写「未在真机验证」。
- **绝不宣称未验证的功能可用。** 例如 TPROXY、MITM、系统 CA、QuickJS 脚本、MCP 本机端口、免 Root 全机接管等，在真机证据缺失时不能写成「已支持」，也不能在 UI 文案 / 日志 / 版本说明里说已生效。
- **不伪造状态。** 连接状态只能以内核 `/version` 探测或进程存活为准；测速未连接时只能标注为本地估算；回退后的模式显示**实际**模式与原因，而不是用户选的模式。
- **不以测试 / 编译通过代替真机结论**；也不要用「大概 / 应该可以」代替结论，直接写未验证。
- 发现既有文档（含 `ARCHITECTURE.md`、审计报告）与代码不符，开 `docs/` PR 或在任务板新开一行，不要默默改掉别人的结论。
- 文档与注释统一用中文（与现有仓库一致）；代码标识符用英文。

---

## 5. 安全红线（Security redlines）

**永远不要提交到仓库 / PR / issue / 截图 / 日志里：**

- 任何令牌、密钥、口令：GitHub PAT（`ghp_…` / `github_pat_…`）、设备令牌（Device Token）、中继 Admin Token、Cloudflare API Token、API key、私钥（`-----BEGIN … PRIVATE KEY-----`）。
- **真实用户的订阅 URL、节点 URI / 凭据**（机场链接通常自带 token）。测试与示例一律用 `example.com` 占位（参考 `Defaults.kt` / `GuardrailsTest.kt`）；需要真实配置复现问题时，先把 URL / 凭据脱敏再贴。
- **私有中继地址**（如 `*.workers.dev` 的实际部署地址）、内网 / 私有 IP、个人手机号、住址、真实姓名等个人信息。
- 除仓库里那把**公开的 debug 签名**（`keystore/qingyu-debug.p12`，别名 / 口令 `android`，只为 CI 确定性签名，非机密）以外的任何 keystore / 签名材料。

另外：

- 中继地址与设备令牌只存在用户手机本地（`AppState.remoteRelayUrl` / `remoteDeviceToken` 与 root 的 `remote.env`）；代码里不得硬编码（`tools/sanity_check.py` 会扫描 `core/remote/*.kt` 与守护脚本里的硬编码 URL / 令牌）。
- 上传到远程中继的心跳与日志必须先经 `RemoteSanitizer` 脱敏（链接整段替换为 `[链接已脱敏]`）；新增日志写入口时确认不会把订阅 URL / 凭据带入 `DiagLog` 并在界面/复制按钮里原样输出。
- `network_security_config.xml` 只放行 `127.0.0.1` / `localhost` 的明文 HTTP（本机 mihomo 控制器），不要扩大明文范围。
- 新增外发请求要走 `RelayDns.SafeDns` / `SmartHttp` 并写清失败提示；下载 APK / 内核要做完整性校验（大小 / ELF / SHA-256 / 16 KB 对齐）。
- 不要为了实现功能去动系统设置 / 注入系统进程，除非任务明确要求且用户显式开启（例如 Root 模块、APEX CA 挂载）；`post-fs-data.sh` 不得做重活或阻塞开机（砖机风险）。

---

## 6. 可选：通过 `/mcp` 做只读手机诊断（给 AI 代理）

如果维护者为你配置了自建中继上的 MCP 入口（`POST <relayUrl>/mcp`，Streamable HTTP JSON-RPC 2.0），可以在**不改代码、不硬编码任何令牌**的前提下查看设备状态：

- 客户端（Claude / Codex 等）自己保存 `Authorization: Bearer <你的令牌>` 并调用：
  - `qingyu_status`（只读）— 在线状态、心跳时间、App 版本、运行模式、mihomo 是否在跑及版本、当前分流模式、Root 守护 PID / 存活、待执行指令数；
  - `qingyu_get_logs`（只读）— 最近若干条已脱敏诊断日志；
  - `qingyu_get_audit`（只读）— 指令 / 工具调用审计；
  - `qingyu_queue_command` / `qingyu_get_command` / `qingyu_reload_config` — 只接受固定白名单动作（`status / logs / set_mode / select_proxy / test_delay / close_connection / start_core / stop_core / restart_core / sync_config / check_update`），设备下次心跳取走并回执。
- **规则**：令牌只放在你本地环境变量或客户端配置里，**绝不写进仓库、PR 描述、issue、脚本或测试**；不要为了调试往代码里加「默认中继地址 / 默认令牌」；发到 PR 里的日志 / 截图先脱敏；只做只读查询时不要下发会改状态的指令（`set_mode` / `start_core` / `stop_core` / `restart_core` / `sync_config` 等属于写操作）。
- 中继本身不在本仓库；本仓库只包含 App 侧的心跳 / 指令执行代码（`core/remote/`）。

---

## 7. 文档与任务板维护

- 新功能 / 架构变更：同步更新 [`ARCHITECTURE.md`](ARCHITECTURE.md)（只写真实存在的东西；规划中的放在「规划 / 蓝图」小节）。
- 任务状态变化：更新 [`TASK-BOARD.md`](TASK-BOARD.md) 对应行的 `Status` / `Owner`；新发现的缺陷另开一行，不要复用旧 ID。
- 审计报告（`docs/OPEN-SOURCE-BENCHMARK.md`、`docs/OPEN-SOURCE-ISSUES-DEEPDIVE.md`）是**只读历史快照**，不要直接改内容；要修订请新增说明或新文档并在 PR 里引用。
- 建议的 PR 检查 workflow 模板在 [`docs/pr-check.yml.example`](docs/pr-check.yml.example)（由维护者上传为 `.github/workflows/pr-check.yml`）；贡献者不要新增或修改 `.github/workflows/` 下的文件。
