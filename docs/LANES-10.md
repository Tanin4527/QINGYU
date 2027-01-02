# 轻羽 Android · LANES-10：10 工位零冲突并行流水线（Muse #01–#10）

> 基线：`main` @ **v0.3.6**（`versionCode 14`，`HEAD 898cd1a`）· 2026-12-27
> 任务来源：第三轮报告 [`docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md`](OPEN-SOURCE-ROUND3-DEEPDIVE.md)（下称 **ROUND3**）+ [`TASK-BOARD.md`](TASK-BOARD.md) 的 `H-01`～`H-06`、`H-12`、新增 `S-01`～`S-03`。
> 协作前提：[`CONTRIBUTING.md`](../CONTRIBUTING.md) §1「单文件归属」——同一时间一个文件只允许一个 Owner。本文提前把 10 个工位的文件领地切好：**10 个分支可以同时开工，互不碰同一个 Kotlin 文件，合并零冲突**。

---

## 0. 一屏总览

| 工位 | 分支（从 `origin/main` 开） | PR 标题格式 | 任务 ID | 唯一主文件（Kotlin） | 独占测试文件（`app/src/test/java/cc/tanin/qingyu/`） | 依赖 |
| --- | --- | --- | --- | --- | --- | --- |
| **01** | `fix/muse01-H01-latency-badge` | `[01号 · H-01] …` | H-01 | `ui/components/Glass.kt`、`ui/screens/NodesScreen.kt` | `LatencyBadgeModelTest.kt`（新） | 无 |
| **02** | `fix/muse02-H02-H03-deeplink-safety` | `[02号 · H-02/H-03] …` | H-02、H-03、H-05（MainActivity 那半） | `MainActivity.kt`、`core/parser/DeepLinkParser.kt`（新） | `DeepLinkParserTest.kt`（新） | 无 |
| **03** | `fix/muse03-H04-H05-vpn-service` | `[03号 · H-04/H-05] …` | H-04、H-12 | `core/vpn/QingyuVpnService.kt` | —（无纯 JVM 逻辑，以编译 + 真机为准） | 无 |
| **04** | `fix/muse04-H06-configstore-normalize` | `[04号 · H-06] …` | H-06 | `core/data/ConfigStore.kt` | `ConfigStoreNormalizeTest.kt`（新） | 无 |
| **05** | `fix/muse05-S01-core-updater-sha256` | `[05号 · S-01] …` | S-01 | `core/engine/CoreUpdater.kt` | `CoreUpdaterVerifyTest.kt`（新） | 无 |
| **06** | `fix/muse06-S02-yaml-exporter-sni-dns-ipv6` | `[06号 · S-02] …` | S-02 | `core/loon/YamlExporter.kt` | `YamlExporterTest.kt`（既有，06 独占） | 无 |
| **07** | `fix/muse07-P01-uriparser-protocols` | `[07号 · P-01] …` | P-01（ROUND3 §2.2/§2.4） | `core/loon/UriParser.kt` | `UriParserTest.kt`（新） | 无 |
| **08** | `fix/muse08-P02-loon-converter-hy1-anytls` | `[08号 · P-02] …` | P-02（ROUND3 §0#10/#15/§2.2） | `core/loon/LoonConfConverter.kt` | `LoonConfConverterTest.kt`（既有，08 独占） | 无 |
| **09** | `fix/muse09-S03-engine-strip-keys` | `[09号 · S-03] …` | S-03 | `core/engine/MihomoEngine.kt` | `MihomoEngineStripTest.kt`（新） | 无 |
| **10** | `feat/muse10-qa-docs-tests` | `[10号 · QA] …` | QA（ROUND3 §5） | —（不碰 `app/src/main/` 源码） | `CrossProtocolRegressionTest.kt`（新） | 06 / 07 / 08 先合（最后合并） |

**零冲突保证（文件级）**：上表「唯一主文件」「独占测试文件」「其它文件」三列合起来，10 个工位两两之间 **没有任何一个文件相同**；Kotlin 文件尤其如此。`docs/` 只归 10 号（且只新增文件，不改既有 `OPEN-SOURCE-*.md` 只读快照）。

---

## 1. 零冲突契约（每个工位开工前必读）

### 1.1 只准改本工位清单里的文件

- 只改你工位卡片「Exact Files Touched」列出的文件。**其余任何文件一律不动**——包括但不限于：`TASK-BOARD.md`、`README.md`、`LANES-10.md`、`ARCHITECTURE.md`、`CONTRIBUTING.md`、`tools/sanity_check.py`、`app/build.gradle.kts`、`.github/**`、`keystore/**`、`docs/OPEN-SOURCE-*.md`。
- 也**不要**顺手去改下面这些「本轮共享文件」——它们不属于任何工位，只有维护者在合并后统一处理（见 §1.4）。
- 不在 `app/src/main/jniLibs/` 放任何二进制；不在测试里写真实订阅 / 节点凭据（一律 `example.com` / 占位值）。
- 不改版本号（`versionCode` / `versionName` / `Defaults.APP_VERSION` / `YamlExporter.VERSION_LABEL` / `SubscriptionFetcher.UA_QINGYU` 等统一由维护者发版时 bump）。
- 不开新依赖、不新增 `androidTest/`、不重排格式（diff 只包含本任务的实质改动）。
- 发现别人文件里也有 bug：不要改，写进 PR 描述「发现 / 建议」即可。

### 1.2 通用流程

```bash
cd projects/qingyu/android
git fetch origin
git switch -c <本工位分支> origin/main
# ... 只改本工位文件 ...
python3 tools/sanity_check.py          # 必须 exit 0
gradle :app:compileDebugKotlin         # 有 Android SDK 时必跑
gradle :app:testDebugUnitTest          # 有 Android SDK 时必跑
git add <只 add 本工位文件>
git commit -m "<type>(<scope>): <中文摘要> (<ID>)"
git push -u origin <本工位分支>
```

- 提交信息风格与仓库历史一致：`fix(0.3.7): 测速徽标 ms==0 不再一律显示拦截 (H-01)`。
- 推送后再开 PR 到 `main`，标题用本工位卡里的 `[0X号 · ID] …`，正文按 [`.github/PULL_REQUEST_TEMPLATE.md`](../.github/PULL_REQUEST_TEMPLATE.md)，**如实写**：跑了哪些命令、结果如何、真机是否验证（未验证就写「未在真机验证」）。
- `.github/workflows/pr-check.yml` 会在 PR 上自动跑 `sanity_check + :app:compileDebugKotlin + :app:testDebugUnitTest`。
- **不要 push `main`、不要 force-push、不要合并 PR**（合并由维护者做）。
- 沙箱里没有 Android SDK 时：至少跑通 `python3 tools/sanity_check.py`，并在 PR 里逐条写「未运行 `:app:compileDebugKotlin` / `:app:testDebugUnitTest`（缺 Android SDK）」——这不算通过，只算说明；能装 SDK 就装（API 35 · JDK 17 · Gradle 8.10.2）。
- 单测一律 JVM 单测（JUnit4，参考现有 `YamlExporterTest.kt` / `LoonConfConverterTest.kt` / `GuardrailsTest.kt` 的写法）；要测的逻辑请抽成**不依赖 Android `Context` 的纯函数 / internal 函数**（放在你自己的文件里，不要搬到别的文件）。

### 1.3 测试文件也分领地

| 测试文件 | 归谁 | 说明 |
| --- | --- | --- |
| `LatencyBadgeModelTest.kt`（新） | 01 | 只测 `Glass.kt` 里新增的纯函数 |
| `DeepLinkParserTest.kt`（新） | 02 | 只测 `core/parser/DeepLinkParser.kt` |
| `ConfigStoreNormalizeTest.kt`（新） | 04 | 只测 `ConfigStore.kt` 里抽出的纯函数 |
| `CoreUpdaterVerifyTest.kt`（新） | 05 | 只测 `CoreUpdater.kt` 里的校验纯函数（ELF / p_align / sha256 / 摘要解析） |
| `YamlExporterTest.kt`（既有） | 06 | 只由 06 修改 |
| `UriParserTest.kt`（新） | 07 | 只测 `UriParser.kt` |
| `LoonConfConverterTest.kt`（既有） | 08 | 只由 08 修改 |
| `MihomoEngineStripTest.kt`（新） | 09 | 只测 `MihomoEngine.kt` 里抽出的纯剥离函数 |
| `CrossProtocolRegressionTest.kt`（新） | 10 | 只由 10 新增（跨协议回归矩阵，合并顺序见 10 号卡） |

> 其它既有测试（`SubscriptionMergerTest` / `GuardrailsTest` / `UniversalResourceParserTest` / `RemoteSanitizerTest` / `ProfileUiSyncTest` / `UpdateChannelsTest` / `RelayDnsTest` / `CustomYamlTest`）默认**谁都不改**；如果你的改动让它们挂了，先检查是不是自己的实现破坏了原有行为（不要改它们的断言来迁就）。

### 1.4 本轮共享文件（不归任何工位，只有维护者能改）

这些文件被多个工位「想改」但没有切给任何人，**工位不许碰**；需要它们配合的验收点，写进 PR 的「需要维护者跟进」一节（维护者在 10 个分支合并后统一接线）：

| 共享文件 | 为什么共享 | ROUND3 / TASK-BOARD 里等它接线的点 |
| --- | --- | --- |
| `core/model/Models.kt` / `core/model/Defaults.kt` | `NodeItem` / `AppState` 是全工程共用模型 | H-01 的 `delayError` 复盘；07 号的 `plugin` / `tuic*` 等新字段落地；`dns.realIp` 默认清单 |
| `ui/QingyuViewModel.kt` | ≈2,600 行热点文件 | H-01 `testLatency` 写错误码；H-02 `saveCustomYaml(autoActivate = false)`；H-03 `stateReady`；日志脱敏 |
| `ui/QingyuNavHost.kt` | 全局导航宿主 | 02 号的确认弹窗保持写在 `MainActivity.kt` 内，不占用它 |
| `core/parser/UniversalResourceParser.kt` | Clash YAML 万能解析 | `alpn` 列表子项丢失、`xhttp` 被降级成 `tcp`（ROUND3 §2.3） |
| `core/net/*`（`SmartHttp` / `RelayDns` / `UpdateManager` / `UpdateChannels`） | 网络基础设施 | 7890 无认证 + 自动切本机代理；APK 验签；镜像只许 https |
| `core/remote/*` + `res/raw/qingyu_remote_daemon.sh` | 远程守护 | token 放到 curl 命令行（ROUND3 §0#14）；`dumpsys` 耗电 |
| `tools/sanity_check.py`、`app/build.gradle.kts`、`.github/**` | 维护者专属（`CONTRIBUTING.md` §1） | 签名密钥更换、`dataExtractionRules`、`-t` 相关断言 |
| `TASK-BOARD.md` / `README.md` / `LANES-10.md` | 任务状态与入口 | 合并后由维护者统一改 `Status / Owner` |

### 1.5 建议合并顺序（维护者用）

1. **02 / 03 / 04 / 05 / 06 / 07 / 08 / 09 / 01** 任意顺序（互不相交，可并行评审、逐个 squash merge）。
2. **10 号最后**：等 06 / 07 / 08 合入 `main` 后，让 10 号 rebase `origin/main` 再转 Ready（它的 `CrossProtocolRegressionTest` 断言的是 06/07/08 合并后的目标行为；在那之前 10 号开 Draft PR，红灯属预期）。
3. 全部合并后，维护者统一做：`Models.kt` 新字段 + `QingyuViewModel` 接线 → 版本号 bump → `tools/sanity_check.py` 断言 → 发 `0.3.7`。
4. 有冲突时：谁的文件谁解决（`git rebase origin/main` 后只允许改自己工位的文件）。

---

## 2. 工位卡片（01 – 10）

> 行号锚点以 ROUND3 审计快照（`HEAD dc27a1a`）为参考，**落地时以函数名 / 代码现状为准**（当前 `main` 已多了 2 个 docs/ci 提交，行号略有漂移）。

---

### 01 号 · H-01 测速徽标：`ms == 0` 不再一律显示「拦截」

- **分支**：`fix/muse01-H01-latency-badge`
- **PR 标题**：`[01号 · H-01] 测速徽标 ms==0 不再一律显示「拦截」`
- **任务 ID**：H-01（ROUND3 §0 / TASK-BOARD 里程碑 1；DEEPDIVE C-1）

**Goal**

`LatencyBadge(ms)` 把 `ms == 0` 硬编码成「拦截」且灰色（`ui/components/Glass.kt:382-404`）；但 `ms = 0` 同时被用来表示「未测 / 超时 / 失败」，而真正被 `REJECT` 规则拦下的内置节点（`Defaults.kt:184-188`，`policy = "REJECT*"`）也是 `ms = 0`。把「5 种徽标状态」的映射做成可单测的纯函数，并让 `LatencyBadge` 用新签名渲染，节点列表调用处把「是否拦截」按 `node.policy` 传进来。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/ui/components/Glass.kt`（仅 `LatencyBadge` 及其新增的纯函数 / 枚举 / 数据类）
- `app/src/main/java/cc/tanin/qingyu/ui/screens/NodesScreen.kt`（仅 `LatencyBadge(...)` 调用一处，约 `:690`；不重构该页其它代码）
- `app/src/test/java/cc/tanin/qingyu/LatencyBadgeModelTest.kt`（**新增**）

**必做要点**

1. 在 `Glass.kt` 里新增纯 Kotlin（非 `@Composable`、不引用 `LocalQyColors`）：
   ```kotlin
   internal enum class LatencyBadgeKind { REJECT, UNTESTED, TIMEOUT, FAILED, OK }

   internal data class LatencyBadgeSpec(val text: String, val kind: LatencyBadgeKind)

   /** ms <= 0 且没有 error 时是「未测」；只有 rejected 才是「拦截」。 */
   internal fun latencyBadgeSpec(ms: Int, error: String = "", rejected: Boolean = false): LatencyBadgeSpec
   ```
   映射规则（单测逐条断言）：
   - `rejected == true` → `text = "拦截"`，`REJECT`（保持原灰色：`text2` on `surface3`）
   - `error` 归一化（小写、去空白）：含 `timeout` / `超时` → `"超时"`，`TIMEOUT`；含 `tls` / `dns` / `fail` / `refused` / `失败` / `error` 或任意其它非空 → `"失败"`，`FAILED`
   - `error` 为空且 `ms <= 0` → `"未测"`，`UNTESTED`（灰：`text2` on `surface3`；不要再用「拦截」）
   - `ms > 0` → `"$ms ms"`，`OK`（沿用原阈值配色：`< 120` → `ok/okSoft`；`< 260` → `warn/warnSoft`；否则 `bad/badSoft`）
   - `TIMEOUT` / `FAILED` 用警示色（如 `bad/badSoft` 或 `warn/warnSoft`，两种都行，单测只断言 `kind` 与 `text`）
2. `LatencyBadge` 新签名（**保持既有调用兼容**）：
   ```kotlin
   @Composable
   fun LatencyBadge(ms: Int, error: String = "", rejected: Boolean = false, onClick: (() -> Unit)? = null)
   ```
   （现有调用 `LatencyBadge(ms = node.ms, onClick = { ... })` 用的是命名参数，新增默认参数不破坏编译；也可注意把 `onClick` 仍放最后。）
3. `NodesScreen.kt` 调用处改为 `LatencyBadge(ms = node.ms, rejected = node.policy.startsWith("REJECT"), onClick = { ... })`（`NodeItem.policy` 字段已存在，`Defaults.kt:184-188` 的 5 个内置拦截节点都会命中）。**不要**改 `NodesScreen` 其它行、不要改 `DashboardScreen.kt`（`ms == 0 -> "—"` 已是正确行为）。
4. 测试（`LatencyBadgeModelTest.kt`）：至少覆盖 `REJECT` / `UNTESTED`（`ms=0,error=""`）/ `TIMEOUT`（`error="timeout"`、`"请求超时"`）/ `FAILED`（`error="tls handshake failed"`）/ `OK` 三档阈值（`50`、`180`、`400`）；断言 `ms == 0 && !rejected && error.isEmpty()` 时 `text != "拦截"`。
5. **不在本工位范围（写进 PR「需要维护者跟进」）**：`NodeItem` 新增 `delayError` 字段、`QingyuViewModel.testLatency / testAllLatency` 在超时 / 失败时写错误码而不是 `ms = 0`、旧 DataStore 数据兼容——都涉及共享文件 `Models.kt` / `QingyuViewModel.kt`，合并后由维护者接。

**完成判定**

- [ ] `latencyBadgeSpec` 5 种状态映射正确；`LatencyBadge` 向后兼容既有调用；
- [ ] `NodesScreen` 传入 `rejected`；新建未测节点（`ms=0`）显示「未测」而不是「拦截」；内置 REJECT 节点仍显示「拦截」；
- [ ] `LatencyBadgeModelTest` 全绿；`sanity_check.py` exit 0；
- [ ] PR 如实标注「真机界面验证：已验证 / 未验证」。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.LatencyBadgeModelTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #01）**

```text
你是轻羽 Android 的「01 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「01 号」卡片与 §1 契约，再开工：
1) git fetch origin && git switch -c fix/muse01-H01-latency-badge origin/main
2) 只准改这 3 个文件（其它文件一律不动，尤其 Models.kt / QingyuViewModel.kt / DashboardScreen.kt / TASK-BOARD.md / README.md / tools/sanity_check.py）：
   - app/src/main/java/cc/tanin/qingyu/ui/components/Glass.kt
   - app/src/main/java/cc/tanin/qingyu/ui/screens/NodesScreen.kt（只改 LatencyBadge(...) 调用一处，约 :690）
   - app/src/test/java/cc/tanin/qingyu/LatencyBadgeModelTest.kt（新增）
3) 任务（H-01）：Glass.kt 的 LatencyBadge(ms) 现在把 ms==0 硬编码成「拦截」(约 :382-404)。新增纯函数 internal fun latencyBadgeSpec(ms: Int, error: String = "", rejected: Boolean = false): LatencyBadgeSpec + enum LatencyBadgeKind { REJECT, UNTESTED, TIMEOUT, FAILED, OK }：rejected→「拦截」；error 含 timeout/超时→「超时」；其它非空 error→「失败」；error 空且 ms<=0→「未测」；ms>0→「$ms ms」（沿用 <120 / <260 / 其余 三档色）。LatencyBadge 改为 fun LatencyBadge(ms: Int, error: String = "", rejected: Boolean = false, onClick: (() -> Unit)? = null)，保持现有命名调用兼容。NodesScreen 那处调用传 rejected = node.policy.startsWith("REJECT")。
4) 写 LatencyBadgeModelTest.kt（JUnit4）覆盖 5 状态 + 三档阈值，断言 ms==0 且未拦截时不会出现「拦截」。
5) 验证并如实汇报：python3 tools/sanity_check.py（必须 exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 Android SDK 就写「未运行」）。
6) 只 add 你的 3 个文件并提交到本分支、push、开 PR，标题：`[01号 · H-01] 测速徽标 ms==0 不再一律显示「拦截」`。不要改版本号，不要 push main。PR 正文按 .github/PULL_REQUEST_TEMPLATE.md，并在「需要维护者跟进」写：NodeItem.delayError 字段 + QingyuViewModel 写错误码不在本工位。
```

---

### 02 号 · H-02 / H-03 深链安全：确认框 + 导入不静默 + 冷启动竞态（含 H-05 的 `VpnService.prepare`）

- **分支**：`fix/muse02-H02-H03-deeplink-safety`
- **PR 标题**：`[02号 · H-02/H-03] qingyu:// 深链加确认框 + 冷启动竞态 + Root 模式跳过 VPN 授权框`
- **任务 ID**：H-02、H-03（ROUND3 §0#3 / §1.3、DEEPDIVE C-2/C-3）；顺带 H-05 的 MainActivity 一半（见 §2 开头说明）

**Goal**

现状（`MainActivity.kt:111-170`）：任何 App / 网页都能用 `qingyu://off` 直接断网、`qingyu://on` 走 `toggleConnect()`（已连接时反而断开）、`qingyu://mode?v=direct` 直接切直连、`qingyu://import?url=…` 静默导入并立即启用攻击者配置；`ACTION_VIEW` 收到任意 `content://` + `text/*` 也直接导入；冷启动时 `handleDeepLink(intent)` 在 DataStore 读完前就执行（把默认示例状态写回）。要做：**纯 Kotlin 解析器 + 确认框 + 等待状态就绪后才执行**，并且 **Root 模式不再弹系统 VPN 授权框**。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/MainActivity.kt`（深链处理、确认弹窗、待执行队列、`proceedVpnConnect`）
- `app/src/main/java/cc/tanin/qingyu/core/parser/DeepLinkParser.kt`（**新增**；纯 Kotlin，不 import Android，可 JVM 单测）
- `app/src/test/java/cc/tanin/qingyu/DeepLinkParserTest.kt`（**新增**）
- `app/src/main/AndroidManifest.xml`（**可选、非 Kotlin**：仅把 `ACTION_VIEW` 里 `text/*` 兜底 MIME 去掉 / 收紧到 yaml·yml·conf；不新增/删除组件，不改 `qingyu://` intent-filter 的 scheme/host）

**必做要点**

1. **新 `DeepLinkParser`（纯 Kotlin）**：把「一个深链字符串 / ACTION_VIEW 的 uri 字符串 + mime」解析成密封类结果，包含 `requiresConfirm`、`summary`（给弹窗看的人话摘要 + 脱敏后的 URL / host）与原始参数：
   - `qingyu://on` → `Connect`（**幂等**：已连接时什么都不做、不 toggle 断开）
   - `qingyu://off` → `Disconnect`（需确认）
   - `qingyu://mode?v=rule|global|direct` → `SetMode`（值白名单校验，未知值 → `Unknown` + 提示；需确认）
   - `qingyu://import?url=…&name=…` → `ImportUrl`（**校验 scheme 必须是 http/https**，否则拒绝；需确认，弹窗显示 `host` + 脱敏 URL）
   - `qingyu://node?id=…` → `SelectNode`（需确认）；`qingyu://update` → `RefreshSubscriptions`（需确认）
   - 非 `qingyu://` 的 `ACTION_VIEW`（`content://` / `file://`，`.yaml/.yml/.conf` 或 yaml/conf MIME）→ `ImportFile`（需确认，弹窗显示来源包名 / 文件名）
   - 未知 host → `Unknown`
   - URL 脱敏：只显示 `scheme://host/…`（去掉 query 里的 token / 长串）；可自己写小函数，不依赖 `core/remote/RemoteSanitizer`（避免把 Android 依赖带进纯解析器）。
2. **确认框**：在 `MainActivity.kt` 的 `QingyuRoot` 里用 Compose 弹一个玻璃风格确认框（或 `AlertDialog`，用 `ui/theme` 已有颜色即可），显示「来自外部的请求 · 来源：<包名/文件名> · <摘要>」，按钮「取消 / 确定」；确认后才执行，取消写 `DiagLog.add("DEEPLINK", "用户拒绝外部请求：…")` + toast。**未确认不执行任何动作**。加一个「待执行请求」状态 `pendingRequest: DeepLinkRequest?`（`remember { mutableStateOf(...) }` 或 Activity 字段 + Compose 状态）。
3. **`qingyu://on` 幂等**：`if (!viewModel.state.value.connected) viewModel.requestConnectPreflight()`，已连接时 toast「已连接」不 toggle。
4. **冷启动竞态（H-03）**：`const val`/Activity 字段 `pendingRawLink`，`onCreate` / `onNewIntent` 里只解析并排队；等 `(application as QingyuApp).stateLoaded == true` 之后才执行 / 弹框。实现建议：在 `QingyuRoot` 里 `LaunchedEffect(viewModel) { viewModel.state.collect { if ((context.applicationContext as QingyuApp).stateLoaded && pending != null) flushPending() } }`（ViewModel 首次读盘完成后会 `qingyuApp.updateState(next)` 并让 `state` 发出新值，见 `ui/QingyuViewModel.kt:339-340`）。`stateLoaded == false` 期间**绝不**调用 `viewModel.setMode/setConnected/importConfigFromUrl/...`（避免把默认示例状态写回 DataStore）。若 3 秒内仍未就绪：保持排队，不执行。
5. **H-05 的 MainActivity 一半**（`VpnService.prepare` 只有这一处：`MainActivity.kt:92-99`）：`proceedVpnConnect()` 里 `val runMode = viewModel.state.value.runMode`；仅当 `runMode == RunMode.VPN` 才 `VpnService.prepare(this)` 并按需 `vpnConsentLauncher.launch(prepare)`；`runMode == RunMode.ROOT` 直接 `connectNow()`（不弹系统 VPN 授权框）。已授权状态下免 Root 行为不变。
6. 测试（`DeepLinkParserTest.kt`）：`on/off/mode(合法+非法)/import(http/https/缺 url/file scheme 拒绝)/node/update/ACTION_VIEW yaml/非配置文件/未知 host` 全覆盖；断言 `requiresConfirm`、摘要脱敏（不含 query 里的 `token=xxx`）、`qingyu://on` 类型为 `Connect`。
7. **不在本工位范围（写进 PR「需要维护者跟进」）**：`saveCustomYaml(..., autoActivate = false)`（导入后停在「未启用档案」而不是自动 activate）要改 `ui/QingyuViewModel.kt`（共享文件，H-02 验收的另一半）；`README`/`ARCHITECTURE` 深链说明更新不在本工位。

**完成判定**

- [ ] 任何 `qingyu://` 状态变更 / 导入 / `ACTION_VIEW` 文件导入都先弹确认框；未确认不执行、取消写 DiagLog；
- [ ] `qingyu://on` 在已连接时不会再断开；
- [ ] 冷启动带深链：`stateLoaded == false` 时只排队、不 mutate；就绪后只执行一次；
- [ ] Root 模式 `proceedVpnConnect()` 不调用 `VpnService.prepare`；免 Root 行为不变；
- [ ] `DeepLinkParserTest` 全绿；`sanity_check.py` exit 0。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.DeepLinkParserTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #02）**

```text
你是轻羽 Android 的「02 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「02 号」卡片与 §1 契约，再开工：
1) git fetch origin && git switch -c fix/muse02-H02-H03-deeplink-safety origin/main
2) 只准改这 4 个文件（其它一律不动，尤其 core/model/Models.kt、ui/QingyuViewModel.kt、ui/QingyuNavHost.kt、TASK-BOARD.md、README.md、tools/sanity_check.py）：
   - app/src/main/java/cc/tanin/qingyu/MainActivity.kt
   - app/src/main/java/cc/tanin/qingyu/core/parser/DeepLinkParser.kt（新增，纯 Kotlin，不 import Android）
   - app/src/test/java/cc/tanin/qingyu/DeepLinkParserTest.kt（新增，JUnit4）
   - app/src/main/AndroidManifest.xml（可选：只收掉 ACTION_VIEW 的 text/* 兜底 MIME，不动组件）
3) 任务（H-02 / H-03 / H-05 的 MainActivity 那半）：见 LANES-10.md「02 号 · 必做要点」1-6 条，核心是：
   - 新增纯 Kotlin DeepLinkParser：把 qingyu://on|off|mode|import|node|update 与 ACTION_VIEW 文件解析成密封类请求（带 requiresConfirm 与脱敏摘要；import 只允许 http/https 且显示 host；未知值拒绝）；
   - MainActivity 的 handleDeepLink 不再直接执行：排队 → Compose 确认框（显示来源与脱敏摘要）→ 确认才执行，取消写 DiagLog；qingyu://on 改为幂等（已连接不 toggle）；
   - 冷启动竞态：先排队，等 (application as QingyuApp).stateLoaded == true（QingyuViewModel.kt:339-340 读盘后 updateState）再执行/弹框，未就绪绝不 mutate；
   - H-05：proceedVpnConnect()（MainActivity.kt:92-99）只在 runMode == RunMode.VPN 时调用 VpnService.prepare(this)，RunMode.ROOT 直接 connectNow()。
4) 写 DeepLinkParserTest.kt 覆盖全部分支 + 脱敏断言。
5) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）。
6) 只 add 你的文件、提交、push、开 PR，标题：`[02号 · H-02/H-03] qingyu:// 深链加确认框 + 冷启动竞态 + Root 模式跳过 VPN 授权框`。PR 正文按模板；「需要维护者跟进」写：ViewModel.saveCustomYaml 导入后不 autoActivate、以及 03 号负责的 QingyuVpnService。
```

---

### 03 号 · H-04 / H-12 VPN 服务：`START_STICKY` 重启不丢 Root 模式 + 启动失败自退出

- **分支**：`fix/muse03-H04-H05-vpn-service`
- **PR 标题**：`[03号 · H-04/H-05] VPN 服务被系统回收后恢复运行模式 + 启动失败自退出`
- **任务 ID**：H-04、H-12（ROUND3 §0 / TASK-BOARD；DEEPDIVE C-5 / C-7）

> 文件领地说明：H-05「Root 模式跳过 `VpnService.prepare`」那一行代码在 `MainActivity.kt:92-99`（02 号文件领地），为不与 02 号撞文件，**随 02 号一起改**；03 号只改 `QingyuVpnService.kt`（服务侧）。

**Goal**

`onStartCommand`（`core/vpn/QingyuVpnService.kt:126-138`）在 `intent == null`（系统回收后 `START_STICKY` 重建）时：`intent?.getStringExtra(EXTRA_RUN_MODE)` 为 null → `RunMode.fromKey(null)` 回落成 `RunMode.VPN`，于是 **Root 模式重启后被静默降级成占位 TUN**；并且启动失败 / 异常分支只广播了错误，前台服务没有 `stopSelf()`，通知栏残留。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/core/vpn/QingyuVpnService.kt`（仅此一个文件）

**必做要点**

1. **H-04 模式恢复**：
   - `onStartCommand(intent == null)` 分支（系统重建）：不要直接用 `RunMode.fromKey(null)` 当 VPN。先取 `(application as? QingyuApp)?.takeIf { it.stateLoaded }?.latestState?.runMode`；拿不到再在协程里 `runCatching { (application as QingyuApp).configStore.state.first() }` 读 DataStore（加 3 秒超时，`withTimeoutOrNull`），成功后 `app.updateState(loaded)` 再取 `loaded.runMode`。
   - 拿到真实状态 → 用该 `runMode` 走 `startVpn(runMode)`，并 `DiagLog.add("VPN", "服务被系统回收，按上次运行模式恢复：…")`。
   - 读盘也失败 / 拿不到真实状态 → **不自动连接**：`DiagLog.add("VPN", "服务被系统回收，未自动重连（读不到真实配置）")`、`broadcastStatus(...)`、主线程 `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()`，返回 `START_NOT_STICKY`。
   - 正常带 `ACTION_START` intent 的路径行为不变。
   - 注意：不要在 `onStartCommand` 主线程里阻塞读 DataStore（用现有的 `serviceScope.launch` + `lifecycleMutex`，与 `startVpn` 一致）。
2. **H-12 启动失败自退出**：
   - `startVpn` 的 `runCatching { startInternal(runMode) }.onFailure { … }` 分支：保留 `DiagLog`、`broadcastStatus`、`updateNotification`，在主线程补 `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()`；
   - `startInternal` 里明确失败并 `return` 的分支（`!root.available`；`engine.start` 返回 `!ok`）同样收尾：`connected = false`、`runCatching { pfd?.close() }`、`broadcastStatus`、`updateNotification`、`stopSelf()`（主线程）；
   - 成功路径（`connected = true` 之后）行为完全不变；
   - 确保 `stopVpnAsync(stopSelfAfter = true)` 的既有路径不被重复 `stopSelf` 干扰（幂等即可）。
3. 不要改 `onDestroy` / 通知 / `onRevoke` 的其它逻辑；不要改 `RootManager`、`MihomoEngine`（09 号领地）。
4. 没有纯 JVM 可测逻辑 → 不新增单测；PR 里如实写「以 `:app:compileDebugKotlin` + 真机验证为准」，并给出真机步骤（`adb shell am force-stop`/`kill` 后观察服务重建日志；Root 模式点连接 → 断开 → 看通知栏是否残留）。
5. 想抽纯函数（例如 `restoreRunModeOrNull(stateLoaded, latestRunMode)`）也只能放在 `QingyuVpnService.kt` 文件内（不新建 Kotlin 文件也可以；如果确实要加，只能新建 `app/src/test/java/cc/tanin/qingyu/VpnServiceModeRestoreTest.kt`，并在 PR 里说明——但**不要**改其它既有测试）。

**完成判定**

- [ ] `intent == null` 时按上次 `runMode` 恢复（Root 不会降级成 VPN 占位 TUN）；读不到真实配置就 `stopSelf()` + 记日志「未自动重连」；
- [ ] 启动失败 / 异常 / Root 不可用 / 内核启动失败四条路径都会 `stopForeground` + `stopSelf()`，不再残留前台通知；
- [ ] 正常启动 / 停止 / `onRevoke` 行为不变；`sanity_check.py` exit 0；编译通过。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #03）**

```text
你是轻羽 Android 的「03 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「03 号」卡片与 §1 契约，再开工：
1) git fetch origin && git switch -c fix/muse03-H04-H05-vpn-service origin/main
2) 只准改 1 个文件：app/src/main/java/cc/tanin/qingyu/core/vpn/QingyuVpnService.kt（其它一律不动；H-05 的 VpnService.prepare 在 MainActivity.kt，归 02 号，别碰）。
3) 任务（H-04 + H-12）：
   - onStartCommand(intent == null)（系统 START_STICKY 重建，约 :126-138）：不能再回落 RunMode.VPN。先从 QingyuApp.latestState.runMode（stateLoaded==true 时）恢复；否则协程里读 configStore.state.first()（3 秒超时）并 app.updateState(loaded)；拿到 runMode 才 startVpn(runMode) 并记 DiagLog；读不到就「不自动重连」：DiagLog + broadcastStatus + 主线程 stopForeground(STOP_FOREGROUND_REMOVE) + stopSelf()，返回 START_NOT_STICKY。
   - 启动失败收尾（H-12）：startVpn 的 onFailure 分支、startInternal 的 !root.available 分支、engine.start 返回 false 分支，都要在主线程 stopForeground(STOP_FOREGROUND_REMOVE) + stopSelf()，保留 DiagLog + broadcastStatus + updateNotification；成功路径不变。
4) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）；真机验证步骤写进 PR（未做就写未验证）。
5) 只提交你自己的文件，push 分支、开 PR，标题：`[03号 · H-04/H-05] VPN 服务被系统回收后恢复运行模式 + 启动失败自退出`。PR 正文按模板，注明「H-05 的 prepare 跳过随 02 号」。
```

---

### 04 号 · H-06 `ConfigStore.normalize()` 保留配置档案同步来的策略组成员

- **分支**：`fix/muse04-H06-configstore-normalize`
- **PR 标题**：`[04号 · H-06] ConfigStore.normalize() 保留配置档案同步来的策略组成员`
- **任务 ID**：H-06（ROUND3 §0 / TASK-BOARD；DEEPDIVE C-13）

**Goal**

`ConfigStore.normalize()`（`core/data/ConfigStore.kt:72-108`）里：
```kotlin
val cleaned = g.items.filter { it in allIds || s.groups.any { other -> other.id == it } }.distinct()
if (cleaned != g.items) g.copy(items = cleaned.ifEmpty { listOf("direct") }) else g
```
`allIds` 只有节点 `id`。但激活自定义配置档案后，`ProfileUiSync` 同步进 `state.groups[].items` 的是**真实节点显示名 / provider 名 / 嵌套组名**（例如 Kitty 的「香港 01」），它们不在 `allIds` 里 → 每次落盘 / 冷启动读盘都会把成员清空，只剩 `["direct"]`。要在 `normalize()` 里保留这些档案同步成员（冷启动 `ProfileUiSync` 不再是唯一兜底）。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/core/data/ConfigStore.kt`
- `app/src/test/java/cc/tanin/qingyu/ConfigStoreNormalizeTest.kt`（**新增**）

**必做要点**

1. 把 normalize 的纯逻辑抽成**不依赖 `Context` 的顶层 internal 函数**（同文件内）：`internal fun normalizeAppState(state: AppState): AppState`，`ConfigStore.normalize(state)` 直接委托它（保持 `decode` / `mutate` 行为不变）。这样 JVM 单测可以 `normalizeAppState(AppState(...))` 直接调。
2. 成员保留规则（按优先级）：
   - 当 `state.customYamlEnabled || state.useCustomYaml`（配置档案生效 / 启用自定义 YAML 时）：对 `groups[].items` **不做成员清理**（只做 `distinct()`；空列表才回落 `listOf("direct")`）。因为这时 groups 是 `ProfileUiSync` 从档案 YAML 同步来的，成员可以是任意显示名 / provider 名 / 嵌套组名。
   - 否则（内置默认配置）：把可接受成员集合扩为 `节点 id ∪ 节点 name ∪ 组 id ∪ 组 name`（节点 name 来自 `s.nodes`；组 name 来自 `s.groups`），再过滤；空列表仍回落 `listOf("direct")`。
   - `rules[].target` 的兜底同理：`action == "proxy"` 且 target 不在 `allIds / groups.id / groups.name` 时回落首组（或保持现有逻辑对内置配置不变；自定义配置下不要误改真实规则目标）。
3. 其余 normalize 逻辑（枚举兜底、镜像选择、内置节点补齐等）**原样保留**，不要顺手重构。
4. 测试（`ConfigStoreNormalizeTest.kt`）：
   - 自定义配置档案下：`AppState(customYamlEnabled = true, groups = [group(items = ["香港 01", "Kitty", "日本 02"])])` → normalize 后 items 原样保留（不再变成 `["direct"]`）；`useCustomYaml = true` 同理；
   - 内置配置下：成员 `["hk1", "不存在的节点"]` → 只保留 `"hk1"`（或该组 name / 节点 name 可保留）；全失效 → `["direct"]`；
   - 内置配置下用 `node.name` 或 `group.id` 引用的成员不被误删；
   - 不传 / 空状态时与旧行为一致（默认组仍可导出）。
   - 提示：`AppState()` 默认构造函数可直接在 JVM 单测里用（`YamlExporterTest` 就是这么写的）。

**完成判定**

- [ ] 档案同步来的策略组成员（真实节点显示名 / provider 名 / 嵌套组）在 `normalize()` 后不再被清空；
- [ ] 内置默认配置的失效引用清理与 `["direct"]` 兜底不变；
- [ ] `ConfigStoreNormalizeTest` 全绿；`sanity_check.py` exit 0。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.ConfigStoreNormalizeTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #04）**

```text
你是轻羽 Android 的「04 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「04 号」卡片与 §1 契约，再开工：
1) git fetch origin && git switch -c fix/muse04-H06-configstore-normalize origin/main
2) 只准改 2 个文件：app/src/main/java/cc/tanin/qingyu/core/data/ConfigStore.kt；新增 app/src/test/java/cc/tanin/qingyu/ConfigStoreNormalizeTest.kt（其它一律不动，尤其 Models.kt / ProfileUiSync.kt / QingyuViewModel.kt）。
3) 任务（H-06）：ConfigStore.normalize()（约 :72-108）现在把 groups[].items 过滤成「只留 nodes.id / 已有 group.id」，导致 ProfileUiSync 同步来的真实节点显示名 / provider 名 / 嵌套组名在每次落盘和冷启动时被清空。把纯逻辑抽成同文件的 internal fun normalizeAppState(state: AppState): AppState（类里委托它，便于 JVM 单测）；当 state.customYamlEnabled || state.useCustomYaml 时对 items 只做 distinct()、空才回落 listOf("direct")；内置配置下接受集合扩为 节点 id ∪ 节点 name ∪ 组 id ∪ 组 name。rules[].target 兜底同理别误改自定义配置规则目标。其余 normalize 逻辑原样保留。
4) 写 ConfigStoreNormalizeTest.kt：自定义档案成员保留、useCustomYaml 成员保留、内置配置失效引用被清、全失效回落 direct、节点 name / 组 id 引用不被误删。
5) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）。
6) 只提交你的 2 个文件，push、开 PR，标题：`[04号 · H-06] ConfigStore.normalize() 保留配置档案同步来的策略组成员`，正文按模板。
```

---

### 05 号 · S-01 热更内核：强制 SHA-256 校验 + 16 KB `p_align` + SafeDns

- **分支**：`fix/muse05-S01-core-updater-sha256`
- **PR 标题**：`[05号 · S-01] 热更内核强制 SHA-256 校验 + 16 KB p_align + SafeDns`
- **任务 ID**：S-01（ROUND3 §0#1 / §1.1 修法 A·D / §4.3 C-10；TASK-BOARD 新增 S-01）

**Goal**

现状（`core/engine/CoreUpdater.kt`）：`hasValidHotCore()` 只验「存在 + ≥1 MiB + ELF 魔数」（`:144-148`）；`installGzStream()` 下载 `.gz` → 解压 → 只验 ELF + 体积 → `chmod 755` → 替换（`:332-354`），**没有任何与可信来源比对的 SHA-256**；`sha256()` 只在安装后写进 `meta.json` 当记录；`CoreUpdater` 的两个 OkHttpClient 也没有走 `RelayDns.SafeDns`（电信污染环境下 `github.com` 解析会失败）。热更内核在 Root 模式下会被 `su -c sh run.sh` 直接执行 → 必须 **fail-closed**：拿不到官方摘要 / 校验不符 / 不是 16 KB 对齐 ELF → 不装、不跑，保留旧内核。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/core/engine/CoreUpdater.kt`
- `app/src/test/java/cc/tanin/qingyu/CoreUpdaterVerifyTest.kt`（**新增**）

**必做要点**

1. `CoreRelease` 加字段 `val sha256: String = ""`（`CoreRelease` 就定义在 `CoreUpdater.kt:52-59`，不碰 `Models.kt`）。`fetchLatest()` 尽力填充：解析 Release 页面 / 资产旁边给出的 `sha256:` 摘要（GitHub 现在在 release 资产上有 `sha256:<64hex>` digest，或同 tag 的校验文件）；拿不到就留空（**不要猜、不要编**）。
2. `installGzStream()` 校验顺序（在 `chmod` / 原子替换**之前**）：
   - 解压 → ELF 魔数 + 体积（现有）→ **16 KB `p_align`** → **SHA-256** → 才 `chmod 755` / 重命名 / 写 meta。
   - **SHA-256 强制**：期望值来自 `release.sha256`（去空白、小写、剥 `sha256:` 前缀、只认 64 位 hex）；若为空，可在 `installGzStream` 里用安全客户端按 `release.tag` + `release.assetName` 再查一次（`https://api.github.com/repos/MetaCubeX/mihomo/releases/tags/<tag>` 的 `assets[].digest`，可加 `Accept: application/vnd.github+json`，超时 10 秒）；仍拿不到 → `error("无法取得官方 SHA-256 摘要，已拒绝安装（不会执行未校验的内核）")`。计算 `tmpFile` 的 SHA-256，与期望值**不区分大小写**比较，不一致 → `error("内核 SHA-256 校验失败（期望 …，实际 …），已放弃安装并保留原内核")`。
   - **16 KB `p_align`**：写纯函数 `internal fun elfLoadMaxAlign(bytes: ByteArray): Long?`：校验 ELF64 小端（`\x7FELF`、`e_ident[4]=2`、`e_ident[5]=1`）、读 `e_phoff`（偏移 `0x20`，8 字节 LE）、`e_phentsize`（`0x36`，2 字节）、`e_phnum`（`0x38`，2 字节）；遍历 program header，对 `p_type == 1`（PT_LOAD）读 `p_align`（每个表项偏移 `+0x30`，8 字节 LE），取最大值；非 ELF64 / 越界返回 `null`。`internal fun isElf16KbAligned(file: File): Boolean` 读文件头足够字节（最多 phoff + phnum*phentsize）后 `elfLoadMaxAlign(bytes) ?: 0L >= 16384L`（即 `>= 0x4000`）。不满足 → `error("内核 ELF 的 LOAD 段对齐不足 16 KB（p_align=…），在 Android 15 16 KB 页设备上无法运行，已放弃安装")`。
3. `hasValidHotCore()` 升级（`MihomoEngine` 只读调用它，签名不要变）：存在 + 体积 + ELF + 16 KB 对齐 + `readMeta(context)?.sha256` 非空且 `sha256(f) == meta.sha256`（重新计算与安装时记录一致）；任一不满足 → `false`（于是 `MihomoEngine.candidateBinaries()` 自动回落到内置 `libmihomo.so`）。
4. SafeDns：`client` 与 `noRedirectClient` 两个 `OkHttpClient.Builder` 都加 `.dns(RelayDns.SafeDns.INSTANCE)`（`import cc.tanin.qingyu.core.net.RelayDns`）。
5. 测试（`CoreUpdaterVerifyTest.kt`，纯 JVM，不碰 Android `Context`）：
   - 构造最小 ELF64 字节数组（可写小工具函数）：一个 PT_LOAD、`p_align = 0x1000` → `elfLoadMaxAlign == 4096L`（16K 判定 false）；`p_align = 0x4000` → `16384L`（true）；多个 PT_LOAD 取最大值；非 ELF / 截断 → `null`。
   - 摘要归一化纯函数（如 `internal fun normalizeSha256(raw: String): String?`）：`"sha256:ABC…"`、大小写、非法长度 → 预期值。
   - `sha256` 向量：临时文件写 `"abc"` → `ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad`（可放 `@Rule TemporaryFolder`）。
6. **如实说明（写进 PR 与代码注释）**：若官方当前资产的 `p_align` 仍是 4 KB，本校验会明确拒绝热更并保留旧内核——这正是「不装不合格内核」的预期，不要为了绿灯放宽成警告；是否放宽由维护者拍板（ROUND3 §4.3 已列）。
7. **不在本工位范围**：APK 更新验签 / 换签名密钥 / `dataExtractionRules`（ROUND3 §1.1 B·C，涉及 `UpdateManager.kt`、`app/build.gradle.kts`、keystore，维护者处理）。

**完成判定**

- [ ] 下载解压后，在 `chmod` / 替换之前强制完成 16 KB 对齐检查 + SHA-256 校验；任一项失败都删临时文件、保留原内核、报可读错误；
- [ ] 拿不到官方摘要时 fail-closed 拒绝安装；
- [ ] `hasValidHotCore()` 会复算 meta 里的 SHA-256（篡改 / 无 meta 不会被当成有效热更内核）；
- [ ] OkHttpClient 走 `RelayDns.SafeDns.INSTANCE`；
- [ ] `CoreUpdaterVerifyTest` 全绿；`sanity_check.py` exit 0。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.CoreUpdaterVerifyTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #05）**

```text
你是轻羽 Android 的「05 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「05 号」卡片、docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md §0#1 与 §1.1 修法 A·D，再开工：
1) git fetch origin && git switch -c fix/muse05-S01-core-updater-sha256 origin/main
2) 只准改 2 个文件：app/src/main/java/cc/tanin/qingyu/core/engine/CoreUpdater.kt；新增 app/src/test/java/cc/tanin/qingyu/CoreUpdaterVerifyTest.kt（其它一律不动，尤其 Models.kt / MihomoEngine.kt / UpdateManager.kt / build.gradle.kts / workflows）。
3) 任务（S-01）：
   - CoreRelease 加 sha256 字段；fetchLatest 尽力从 Release 资产 digest 填充，拿不到留空；
   - installGzStream 在 chmod/替换之前加：16 KB p_align 检查（ELF64 PT_LOAD 的 p_align 最大值 >= 0x4000，纯函数 elfLoadMaxAlign/isElf16KbAligned）+ 强制 SHA-256（release.sha256，或按 tag 查 api.github.com/repos/MetaCubeX/mihomo/releases/tags/<tag> 的 assets[].digest；仍拿不到 → fail-closed 报错；不一致 → 报错并删临时文件、保留原内核）；
   - hasValidHotCore：再加 16 KB 对齐 + 复算 sha256(file) == meta.sha256（meta 缺失/为空 → false）；
   - client 与 noRedirectClient 加 .dns(RelayDns.SafeDns.INSTANCE)。
4) 写 CoreUpdaterVerifyTest.kt（JUnit4 + TemporaryFolder）：ELF p_align 0x1000/0x4000/多段取最大/非 ELF/截断；normalizeSha256；sha256("abc") 向量。
5) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）。
6) 只提交你的 2 个文件，push、开 PR，标题：`[05号 · S-01] 热更内核强制 SHA-256 校验 + 16 KB p_align + SafeDns`；PR 正文按模板，并如实说明「官方资产若为 4 KB 对齐会被本校验拒绝（fail-closed）」。
```

---

### 06 号 · S-02 `YamlExporter`：`servername` 纠错 + IPv6/`ipMode` 一致 + DNS `fallback`/`fake-ip-filter` + 控制器 CORS

- **分支**：`fix/muse06-S02-yaml-exporter-sni-dns-ipv6`
- **PR 标题**：`[06号 · S-02] YamlExporter：VLESS/VMess servername 纠错 + IPv6/ipMode 一致 + DNS fallback/fake-ip-filter + CORS 限制`
- **任务 ID**：S-02（ROUND3 §0#6 / §0#8 / §1.2 / §3.1；TASK-BOARD 新增 S-02）

**Goal**

`core/loon/YamlExporter.kt` 五处协议级错误：
1. `proxyEntryLines()` 无条件写 `sni:`（`:107`）——mihomo 的 **VMess / VLESS 只认 `servername:`**（写 `sni:` 会被静默忽略，Reality / WS-TLS 节点 SNI 丢失 → 握手失败）；Trojan / Hysteria2 / AnyTLS 才用 `sni:`。
2. `buildYaml()` 的 `ipv6` 取 `state.options["ipv6"] ?: false`（`:157`），而界面「IP 模式」的真相是 `state.general.ipMode`（`Defaults.ipModes = ["v4-only", "dual", "prefer-v4", "prefer-v6", "v6-only"]`，默认 `dual`）→ 界面显示双栈，导出却是 `ipv6: false` + `dns.ipv6: false`（`:176`、`:218`）。
3. `dns.fallback` 是死开关（`:250` 只输出一行注释），打开也不写 `fallback:` / `fallback-filter:`。
4. `fake-ip-filter` 只取 `dns.realIp`（默认 `*.apple.com, *.icloud.com`，在 `Models.kt:373`），缺 `*.lan` / `+.local` / `captive.apple.com` / NTP / STUN 等默认项。
5. 没有控制器 CORS 限制（mihomo 默认 `allow-origins: ['*']` + `allow-private-network: true`，任意网页可打 `127.0.0.1:9090`）。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/core/loon/YamlExporter.kt`
- `app/src/test/java/cc/tanin/qingyu/YamlExporterTest.kt`（既有，**06 独占**；可追加断言/用例，不要删既有断言）

**必做要点**

1. **`servername` 分协议**（`proxyEntryLines()` 约 `:107`）：
   ```kotlin
   if (n.sni.isNotBlank()) {
       val sniKey = if (type == "vmess" || type == "vless") "servername" else "sni"
       out.add("    $sniKey: ${yamlStr(n.sni)}")
   }
   ```
   （`type` 是 `yamlProto(n.proto)` 的结果：`"vmess"` / `"vless"` / `"trojan"` / `"hysteria2"` / `"anytls"` …。`buildYaml` 的 `proxies:` 与万能解析器都走 `proxyEntryLines`，一处改全生效。）
2. **IPv6 由 `general.ipMode` 派生（唯一真相）**：
   ```kotlin
   // v4-only → 关；dual / prefer-v4 / prefer-v6 / v6-only → 开
   val ipv6 = state.general.ipMode != "v4-only"
   ```
   顶层 `ipv6:`（`:176`）与 `dns.ipv6:`（`:218`）都用它；删掉/停用 `state.options["ipv6"]` 的读取（不要再让旧开关反过来覆盖 `ipMode`）。可在注释行里标注「由 通用参数 → IP 模式（${state.general.ipMode}）派生」。
3. **`dns.fallback` 接上**（`:247-252` 一带）：
   - 当 `dns.fallback == true` 时输出：
     ```yaml
     default-nameserver:
       - 223.5.5.5
       - 119.29.29.29
     proxy-server-nameserver:
       - <沿用 nameserver 的 DNS 列表（dnsList/默认 223.5.5.5）>
     fallback:
       - https://1.1.1.1/dns-query
       - https://dns.google/dns-query
     fallback-filter:
       geoip: true
       geoip-code: CN
     ```
     （`default-nameserver` 必须是纯 IP；`fallback` 可用固定 DoH 列表常量。原有的 `# 加密 DNS 失败回落普通 DNS：是/否` 注释行可保留，但开关打开时必须真有上面字段。）
   - `dns.fallback == false` 时只输出原来的注释（不输出 `fallback:`）。
4. **`fake-ip-filter` 默认清单补齐**：在 `YamlExporter` 里加常量 `internal val DEFAULT_FAKE_IP_FILTER: List<String>`（不要动 `Models.kt` 的 `dns.realIp` 默认值），`buildYaml` 输出时取 `dns.realIp` 拆分项 **∪ 默认清单** 去重（顺序：用户项在前、默认项补后），且**即使 `dns.realIp` 为空也要输出默认清单**。默认清单至少含：
   `+.apple.com`、`+.icloud.com`、`*.lan`、`+.local`、`+.msftconnecttest.com`、`+.msftncsi.com`、`connectivitycheck.gstatic.com`、`captive.apple.com`、`time.*.com`、`ntp.*.com`、`pool.ntp.org`、`+.stun.*.*`、`localhost.ptlogin2.qq.com`、`+.pub.3gppnetwork.org`、`+.push.apple.com`、`Mijia Cloud`
5. **控制器 CORS 限制**：`buildYaml()` 顶层（`log-level: info` 附近）输出固定块：
   ```yaml
   external-controller-cors:
     allow-origins: []
     allow-private-network: false
   ```
   说明：`MihomoEngine.stripManagedTopLevel()` 的托管集合**不含** `external-controller-cors`，所以内置配置运行时该块会原样透传生效（自定义 YAML 场景另记跟进，见下）。
6. 测试（在既有 `YamlExporterTest.kt` 追加，不改旧断言）：
   - 给默认状态里一个 VLESS 节点（如 `state.nodes` 里存在的 VLESS 示例）填 `sni = "sni.example.com"` → 导出含 `servername: "sni.example.com"`，且该节点块内不含 `sni:`；Trojan / Hysteria2 节点仍含 `sni: "…"`；
   - `AppState()`（默认 `ipMode = "dual"`）→ 含 `ipv6: true`，`dns:` 下 `ipv6: true`；`general.copy(ipMode = "v4-only")` → 顶层 `ipv6: false` 且 `dns` 下 `ipv6: false`；
   - `dns.fallback = true` → 含 `fallback:`、`fallback-filter:`、`geoip-code: CN`、`default-nameserver:`；`fallback = false` → 不含 `fallback-filter:`；
   - `fake-ip-filter:` 恒含 `+.local`、`*.lan`、`captive.apple.com`、`+.push.apple.com`；用户 `dns.realIp` 项也在；
   - 导出含 `external-controller-cors:`、`allow-origins: []`、`allow-private-network: false`；
   - 若旧断言与第 2 条冲突（先跑一遍现有测试看有没有断言 `ipv6: false`），把理由写进 PR——但**只在确有冲突时**改那一条断言。
7. **不在本工位范围（写进 PR「需要维护者跟进」）**：`sniffer` 补 QUIC / `skip-domain` / `override-destination`（在 `MihomoEngine.kt`，09 号领地，本轮未切）；自定义 YAML 场景的 CORS 注入（`MihomoEngine` 运行时注入）；`rule-providers` 的 `format: mrs` / `size-limit`（ROUND3 §0#13）；AnyTLS 的 `client-fingerprint` 协议白名单（`YamlExporter.kt:139` 可顺带把 `type == "anytls"` 加进 `client-fingerprint` 条件里——这是同文件小改，建议一起做并在测试断言）。

**完成判定**

- [ ] VLESS / VMess 导出 `servername:`，Trojan / Hysteria2 / AnyTLS 仍 `sni:`；
- [ ] `ipv6` / `dns.ipv6` 与 `general.ipMode` 完全一致（`v4-only` 关，其余开）；
- [ ] `dns.fallback = true` 真输出 `fallback` + `fallback-filter`；`fallback-filter` 不出现于关闭时；
- [ ] `fake-ip-filter` 恒含默认清单且与用户项合并去重；
- [ ] 导出含 `external-controller-cors`（`allow-origins: []`、`allow-private-network: false`）；
- [ ] `YamlExporterTest` 全绿；`sanity_check.py` exit 0。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.YamlExporterTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #06）**

```text
你是轻羽 Android 的「06 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「06 号」卡片、docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md §0#6/#8 与 §1.2，再开工：
1) git fetch origin && git switch -c fix/muse06-S02-yaml-exporter-sni-dns-ipv6 origin/main
2) 只准改 2 个文件：app/src/main/java/cc/tanin/qingyu/core/loon/YamlExporter.kt；app/src/test/java/cc/tanin/qingyu/YamlExporterTest.kt（其它一律不动，尤其 Models.kt / MihomoEngine.kt / UriParser.kt / LoonConfConverter.kt / TASK-BOARD.md）。
3) 任务（S-02），按 LANES-10.md「06 号 · 必做要点」1-6 条：
   - proxyEntryLines 约 :107：vmess/vless 写 servername:，其余写 sni:；
   - ipv6 与 dns.ipv6 改由 state.general.ipMode 派生（"v4-only" 关，其余开），不再读 options["ipv6"]；
   - dns.fallback=true 时输出 default-nameserver（纯 IP）、proxy-server-nameserver、fallback（DoH）、fallback-filter（geoip: true / geoip-code: CN）；
   - fake-ip-filter 恒输出「dns.realIp ∪ DEFAULT_FAKE_IP_FILTER（+.apple.com、+.icloud.com、*.lan、+.local、+.msftconnecttest.com、+.msftncsi.com、connectivitycheck.gstatic.com、captive.apple.com、time.*.com、ntp.*.com、pool.ntp.org、+.stun.*.*、localhost.ptlogin2.qq.com、+.pub.3gppnetwork.org、+.push.apple.com、Mijia Cloud）」去重；
   - buildYaml 顶层输出 external-controller-cors: { allow-origins: [], allow-private-network: false }；
   - 顺带把 anytls 加进 client-fingerprint 协议条件（约 :139）。
4) 在 YamlExporterTest.kt 追加断言：servername/sni 分协议、ipMode 派生、fallback 开关、fake-ip-filter 默认项、CORS 键。
5) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）。
6) 只提交这 2 个文件，push、开 PR，标题：`[06号 · S-02] YamlExporter：VLESS/VMess servername 纠错 + IPv6/ipMode 一致 + DNS fallback/fake-ip-filter + CORS 限制`；PR 模板正文，「需要维护者跟进」写：sniffer 补全与自定义 YAML 的 CORS 注入（MihomoEngine.kt，09 号领地）。
```

---

### 07 号 · P-01 `UriParser`：保留 `ss://?plugin=…`、读 gRPC `serviceName` / `fp` / `allowInsecure`，新增 `socks5` / `http` / `tuic` / `ssr` 解析

- **分支**：`fix/muse07-P01-uriparser-protocols`
- **PR 标题**：`[07号 · P-01] UriParser：保留 ss plugin、gRPC serviceName / fp / allowInsecure，新增 socks5/http/tuic/ssr 解析`
- **任务 ID**：P-01（ROUND3 §2.2(1)(3)(7)(8)(12) / §2.3 / §2.4；TASK-BOARD C-03 拆出的 URI 解析切片）

**Goal**

`core/loon/UriParser.kt` 的缺口（对照 ROUND3 §2.2）：
- `parseShadowsocks()` 把 `?` 之后整段砍掉（`:170-171`）→ `ss://…?plugin=obfs-local;obfs=http;obfs-host=…`（或 `v2ray-plugin`）的 plugin 丢失；
- `parseStandard()` 的 gRPC 节点只读 `q["path"]`（`:244`），而 v2rayN 的 gRPC 链接常写 `serviceName=`；不读 `fp`（uTLS 指纹）、不读 `allowInsecure` / `insecure`（跳过证书校验）；
- 只认 `vmess / vless / trojan / hysteria2 / hy2 / ss`（`:68-74`），`socks5://`、`http://`、`tuic://`、`ssr://` 全部返回「暂不支持」。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/core/loon/UriParser.kt`
- `app/src/test/java/cc/tanin/qingyu/UriParserTest.kt`（**新增**）

**必做要点**

1. `ParsedUriNode`（嵌套在 `UriParser` 内，同文件）新增字段（全部带默认值，不破坏 `UniversalResourceParser` 现有构造调用）：
   - `val tlsProfile: String = "default"`（`fp` → 例如 `chrome` / `firefox` / `safari` / `ios` / `edge` / `random`；`nodeFingerprintValue` 能识别这些值）
   - `val plugin: String = ""`、`val pluginOpts: String = ""`
   - `val username: String = ""`（socks5 / http 的用户名）
   - TUIC：`val tuicCongestion: String = ""`、`val tuicUdpRelayMode: String = ""`、`val tuicReduceRtt: Boolean = false`、`val tuicDisableSni: Boolean = false`
   - `val rawQuery: String = ""`（可选；保留原始查询串便于调试）
2. `parseShadowsocks()`：解析 `?` 之后用现有 `parseQuery(qpart)`（或按 `;` 拆）拿到 `plugin`：`plugin=obfs-local;obfs=http;obfs-host=www.bing.com` → `plugin = "obfs-local"`、`pluginOpts = "obfs=http;obfs-host=www.bing.com"`（用第一个 `;` 分隔；没有 `;` 则 opts 为空）。Base64 主体 / 明文主体两种形式都要支持（注意 `?` 要在 base64 解码**之前**切掉，`#` 名称随时可被 URL 解码）。
3. `parseStandard()`（vless / trojan）：
   - `fp` → `tlsProfile`（空则 `"default"`）；
   - `allowInsecure` / `insecure` / `skip-cert-verify`（值 `1` / `true` / `yes`，不区分大小写）→ `skipCert = true`；
   - gRPC：`wsPath = q["path"]?.takeIf { it.isNotBlank() } ?: q["serviceName"].orEmpty()`（路径为空时用 `serviceName`）；
   - 其它保持原样（`security`、`pbk`、`sid`、`flow`、`type`、`host`、`alpn` 等）。
4. 新分支（`parseLine` 的 `when (scheme)`）：
   - `"tuic"`：`tuic://uuid:password@host:port?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=…&allow_insecure=1&disable_sni=0&reduce_rtt=1#name` → `proto = "TUIC"`，`uuid` = userInfo 冒号前，`password` = 冒号后，`sni` = `sni`/`peer`，`alpn`，`tls = true`，`skipCert`，以及 4 个 tuic 字段；没写 uuid/password 的（`tuic://password@host:port`）把整段当 `password`、`uuid` 留空。
   - `"socks5"` / `"socks"` / `"http"` / `"https"`：`scheme://user:pass@host:port#name` → `proto = "SOCKS5"`（socks5/socks）或 `"HTTP"`（http/https）；userInfo 有冒号则 `username` / `password` 分开，无冒号整段当 `username`；`tls = (scheme == "https")`；`#name` 为名称。**注意**：`http://` / `https://` 作为分享链接只在「用 URI 导入」入口被调用；不要在解析器里发请求。
   - `"ssr"`：base64 解码整段：`host:port:protocol:method:obfs:base64(password)/?obfsparam=…&protoparam=…&remarks=…&group=…`。`proto = "ShadowsocksR"`，`cipher = method`，`password` 解码，`name` 取 `remarks`（base64url 解码，失败回退 host），`host` 保留 `host:port`；**mihomo 没有 SSR 出站** → 设置 `unsupportedReason = "SSR 暂不支持导出为 mihomo 节点"`（让上层把它放进 `skippedProxies`，不写半残 YAML）。
5. `toNodeItem()` 映射新增可映射字段：`tlsProfile`（`p.tlsProfile`）、其余已有字段照旧（`skipCert`、`udp` 已经在）。**`NodeItem` 没有 `plugin` / `username` / `tuic*` 字段**——不要改 `Models.kt`，在 PR 里写「需要维护者跟进：Models.kt 新增字段后由 YamlExporter 输出」；解析层先保证 `ParsedUriNode` 完整保留（本工位单测断言在 `ParsedUriNode` 上）。
6. 测试（`UriParserTest.kt`，纯 JVM）：
   - `ss://` + `?plugin=obfs-local;obfs=http;obfs-host=www.bing.com#HK` → ok=true，`plugin == "obfs-local"`，`pluginOpts` 含 `obfs=http` 与 `obfs-host=www.bing.com`，`name == "HK"`；
   - `ss://` 不带 plugin → `plugin` 为空（回归）；
   - vless `type=grpc&serviceName=my-svc`（无 `path`）→ `wsPath == "my-svc"`；带 `path=/x` 时仍用 `/x`；
   - vless `security=reality&pbk=…&sid=…&fp=firefox&allowInsecure=1` → `tlsProfile == "firefox"`、`skipCert == true`；
   - `tuic://11111111-1111-1111-1111-111111111111:pw@example.com:443?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=tuic.example.com&reduce_rtt=1&disable_sni=0&allow_insecure=1#TUIC-HK` → 各字段断言；
   - `socks5://user:pass@example.com:1080#S5`、`http://user:pass@example.com:8080#H` → proto / username / password / host；
   - `ssr://`（自己造一段 base64）→ ok=true、proto=ShadowsocksR、cipher/password/name 正确、`unsupportedReason` 非空；
   - 不支持的 scheme 仍返回 ok=false（回归）。
7. **不在本工位范围**：`NodeItem` 新字段 + `YamlExporter` 输出 `plugin` / `tuic` 字段；`UniversalResourceParser` 的 `EXPORTABLE_TYPES` 加 `tuic`（ROUND3 §2.3）；WS early data (`ed`/`eh`)、XHTTP opts、ECH —— 这些涉及 `Models.kt` / `YamlExporter.kt` / `UniversalResourceParser.kt`，写进 PR「需要维护者跟进」。

**完成判定**

- [ ] `ss://?plugin=…` 的 plugin 与参数被保留在 `ParsedUriNode`；
- [ ] gRPC `serviceName` 在无 `path` 时兜底；`fp` → `tlsProfile`；`allowInsecure/insecure/skip-cert-verify` → `skipCert`；
- [ ] `socks5/socks/http/https/tuic/ssr` 可解析，非法输入返回可读错误不抛异常；
- [ ] `UriParserTest` 全绿；`sanity_check.py` exit 0；既有 `UniversalResourceParserTest` 不回归。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.UriParserTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #07）**

```text
你是轻羽 Android 的「07 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「07 号」卡片与 docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md §2.2/§2.3，再开工：
1) git fetch origin && git switch -c fix/muse07-P01-uriparser-protocols origin/main
2) 只准改 2 个文件：app/src/main/java/cc/tanin/qingyu/core/loon/UriParser.kt；新增 app/src/test/java/cc/tanin/qingyu/UriParserTest.kt（其它一律不动，尤其 Models.kt / YamlExporter.kt / LoonConfConverter.kt / UniversalResourceParser.kt / TASK-BOARD.md）。
3) 任务（P-01），按 LANES-10.md「07 号 · 必做要点」1-6 条：
   - ParsedUriNode 新增 tlsProfile / plugin / pluginOpts / username / tuicCongestion / tuicUdpRelayMode / tuicReduceRtt / tuicDisableSni / rawQuery（都带默认值）；
   - parseShadowsocks：保留 ?plugin=obfs-local;obfs=http;obfs-host=… 到 plugin/pluginOpts；
   - parseStandard：fp→tlsProfile、allowInsecure/insecure/skip-cert-verify→skipCert、grpc 时 wsPath 为空回退 serviceName；
   - parseLine 新增 tuic://、socks5://(socks)、http://(https)、ssr:// 解析（ssr 设 unsupportedReason；mihomo 无 SSR 出站）；
   - toNodeItem 映射 tlsProfile；不碰 Models.kt（新字段落地写进 PR「需要维护者跟进」）。
4) 写 UriParserTest.kt 覆盖：ss+plugin、ss 无 plugin 回归、vless grpc serviceName、vless fp+allowInsecure、tuic、socks5、http、ssr、未知 scheme 回归。
5) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）。
6) 只提交这 2 个文件，push、开 PR，标题：`[07号 · P-01] UriParser：保留 ss plugin、gRPC serviceName / fp / allowInsecure，新增 socks5/http/tuic/ssr 解析`；正文按模板。
```

---

### 08 号 · P-02 `LoonConfConverter`：Hysteria v1 不再错写 `hysteria2` + AnyTLS 去 `reality-opts` / 接上 idle 参数 + 放开 `xhttp`

- **分支**：`fix/muse08-P02-loon-converter-hy1-anytls`
- **PR 标题**：`[08号 · P-02] LoonConfConverter：Hysteria v1 拆出 + AnyTLS 去 reality/接 idle 参数 + xhttp 不再跳过`
- **任务 ID**：P-02（ROUND3 §0#10 / §0#15 / §0#7 / §2.2(2)(6)(8)）

**Goal**

`core/loon/LoonConfConverter.kt` 三个实打实的转换错误：
1. `"hysteria2", "hy2", "hysteria" -> { … type: hysteria2 … }`（`:1476-1509`）把 **Hysteria v1 当成 hysteria2 导出**——字段语义完全不同（mihomo 有独立 `type: hysteria`，用 `auth-str`、`up`/`down`、`protocol`、`obfs`）。
2. `"anytls"` 分支（`:1511-1538`）写了 `reality-opts:`——mihomo **官方明确不支持 AnyTLS+Reality**；同时把 `idle-session-timeout` 当作「mihomo 无对应，已忽略」——其实 mihomo 支持 `idle-session-check-interval` / `idle-session-timeout` / `min-idle-session`。
3. `appendTransport()` 的 `"xhttp" ->`（`:1691-1694`）直接 `return false` 跳过整条节点——mihomo v1.19.36 原生支持 `network: xhttp` + `xhttp-opts`。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/core/loon/LoonConfConverter.kt`
- `app/src/test/java/cc/tanin/qingyu/LoonConfConverterTest.kt`（既有，**08 独占**；只追加/最小更新，不删既有断言）

**必做要点**

1. **拆出 Hysteria v1**：把 `"hysteria"` 从 `"hysteria2", "hy2"` 的 case 拆出来独立分支：
   - `type: hysteria`；
   - `auth-str`：`g("auth-str", "auth")` 或位置参数 `pos.getOrNull(2)`（Loon `Hysteria = 服务器, 端口, 密码, …` 第 3 个通常是 auth）；
   - `up` / `down`：`upload-bandwidth` / `up`、`download-bandwidth` / `down` → 复用文件内 `formatBandwidth(...)` 并加引号（与 hy2 分支一致）；
   - `protocol`：`g("protocol")` 非空时输出；
   - `obfs`：`g("obfs")` 非空时输出（xplus 等）+ `obfs-password`（`g("obfs-password")`）；
   - `sni`（`sni`/`tls-name`/`servername`）、`skip-cert-verify`、`alpn`（`addAlpn()`）、`fingerprint`（`tls-cert-sha256`）、`udp: false`（`gb("udp") == false` 时）；
   - 缺 auth（`auth-str` 为空）→ `warn(...)` + 跳过（与其它协议一致）；
   - `hysteria2` / `hy2` 分支保持现状。
2. **AnyTLS**：
   - 删掉 `reality-opts:` 块；若 `public-key` / `reality-public-key` / `short-id` 任一非空 → 加一条 warning：`[Proxy] AnyTLS 节点「$name」的 reality 参数已忽略：mihomo 不支持 AnyTLS+Reality（请改用 VLESS/VMess/Trojan 或 ECH）`；指纹逻辑保留（`addFingerprint()`，不再 forceChrome）。
   - 映射三个 idle 参数（存在即输出，值原样/数值）：`idle-session-check-interval` → `idle-session-check-interval`、`idle-session-timeout` → `idle-session-timeout`、`min-idle-session` → `min-idle-session`（`p` 里 key 名大小写按 Loon 习惯；这三个 key 已在文件 `PROXY_PARAM_KEYS` 白名单里，`idle-session-timeout` 在 `:2157`；若缺另外两个 key，请把 `idle-session-check-interval`、`min-idle-session` 也补进 `PROXY_PARAM_KEYS`）。
   - `max-stream-count` 才继续走「已忽略」warning（如果它确实在 mihomo 无对应）。
3. **`appendTransport` 的 xhttp**：改为
   ```yaml
   network: xhttp
   xhttp-opts:
     path: <p["path"] 或 "/">
     host: <p["host"]（非空时）>
     mode: <p["xhttp-mode"]（auto/stream-one/stream-up/packet-up，非空时）>
   ```
   不再 `return false`、不再报「已跳过」。`xhttp-*` 其它参数（download-* 等）保持白名单不报「未知参数」即可（可加一条「xhttp 高级 opts 未全部映射」的提示，但不跳过节点）。
4. 测试（追加到 `LoonConfConverterTest.kt`）：
   - 一段 `Hysteria = hy1.example.com, 443, my-auth, up=30 Mbps, down=100 Mbps, protocol=udp, obfs=xplus, obfs-password=pw, sni=hy1.example.com` → 导出含 `type: hysteria`、`auth-str: "my-auth"`、`up:`、`down:`、`protocol: udp`、`obfs: xplus`、`obfs-password: "pw"`，**且该节点块里不含 `type: hysteria2`**；同时 `Hysteria2 = …` 仍导出 `type: hysteria2`（回归）。
   - AnyTLS 带 `public-key` / `short-id`：导出不含 `reality-opts:`（整段 proxies 里没有），warnings 里有「不支持 AnyTLS+Reality」；带 `idle-session-timeout=30` 时导出含 `idle-session-timeout: 30` 且 warnings 里不再说它「无对应」。
   - VLESS+Reality 节点的 `reality-opts:` 仍然存在（回归，现有 `realistic.conf` 断言不能挂）。
   - `transport=xhttp` 的 VLESS 节点：`report.convertedProxies` 计入、导出含 `network: xhttp`、`xhttp-opts:`、`path:`、`host:`、`mode:`，warnings 里没有「已跳过该节点」。
   - 先跑一遍既有测试确认没被破坏；若既有 xhttp 用例断言「被跳过」，只改那一处断言并在 PR 说明。
5. **不在本工位范围**：`UniversalResourceParser` 的 xhttp/httpupgrade 降级、WS early data、ECH、TUIC（其它文件）；`YamlExporter` 的 xhttp 输出（06 号文件）——写进 PR「需要维护者跟进」。

**完成判定**

- [ ] Loon `Hysteria`（v1）导出 `type: hysteria`（`auth-str`/`up`/`down`/`protocol`/`obfs`），`Hysteria2`/`hy2` 仍是 `type: hysteria2`；
- [ ] AnyTLS 不再输出 `reality-opts`，遇到 reality 参数给 warning；`idle-session-*` 正确映射；
- [ ] `transport=xhttp` 不再跳过，输出 `network: xhttp` + `xhttp-opts`；
- [ ] `LoonConfConverterTest` 全绿；`sanity_check.py` exit 0。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.LoonConfConverterTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #08）**

```text
你是轻羽 Android 的「08 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「08 号」卡片与 docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md §0#10/#15、§2.2(2)(6)(8)，再开工：
1) git fetch origin && git switch -c fix/muse08-P02-loon-converter-hy1-anytls origin/main
2) 只准改 2 个文件：app/src/main/java/cc/tanin/qingyu/core/loon/LoonConfConverter.kt；app/src/test/java/cc/tanin/qingyu/LoonConfConverterTest.kt（其它一律不动，尤其 YamlExporter.kt / UriParser.kt / Models.kt / UniversalResourceParser.kt）。
3) 任务（P-02），按 LANES-10.md「08 号 · 必做要点」1-4 条：
   - 把 "hysteria" 从 "hysteria2","hy2" case 拆出来：type: hysteria + auth-str + up/down（formatBandwidth）+ protocol + obfs/obfs-password + sni/skip-cert-verify/alpn/fingerprint；
   - AnyTLS：删 reality-opts 块（有 reality 参数就 warn「mihomo 不支持 AnyTLS+Reality」）；映射 idle-session-check-interval / idle-session-timeout / min-idle-session（缺的 key 补进 PROXY_PARAM_KEYS）；max-stream-count 仍走 ignored；
   - appendTransport 的 xhttp 分支：不再 return false，输出 network: xhttp + xhttp-opts: path/host/mode（mode 取 xhttp-mode）。
4) 在 LoonConfConverterTest.kt 追加用例：Hysteria v1、Hysteria2 回归、AnyTLS reality 去除 + idle 映射、VLESS reality 回归、xhttp 不跳过。
5) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）。
6) 只提交这 2 个文件，push、开 PR，标题：`[08号 · P-02] LoonConfConverter：Hysteria v1 拆出 + AnyTLS 去 reality/接 idle 参数 + xhttp 不再跳过`；正文按模板。
```

---

### 09 号 · S-03 `MihomoEngine`：`stripManagedTopLevel()` 托管剥离扩容 + `mihomo -t` 预检

- **分支**：`fix/muse09-S03-engine-strip-keys`
- **PR 标题**：`[09号 · S-03] MihomoEngine：自定义 YAML 托管剥离扩容（listeners / external-doh-server / external-ui-url / authentication …）+ mihomo -t 预检`
- **任务 ID**：S-03（ROUND3 §0#5 / §1.2#3 / §4.3 C-10；BENCHMARK P0-4 / TASK-BOARD C-02）

**Goal**

1. `stripManagedTopLevel()`（`core/engine/MihomoEngine.kt:726-731`）只剥 14 个顶层键 → 任意导入的自定义 YAML 可以注入 `listeners`（`0.0.0.0:1080` 无认证入站 / 自建服务端）、`external-doh-server`（官方「不验证 secret」）、`external-ui` / `external-ui-url` / `external-ui-name`、`tunnels`、`authentication` / `skip-auth-prefixes` / `lan-allowed-ips` / `lan-disallowed-ips`（改本机 7890 鉴权 / 开放局域网）、`interface-name` / `routing-mark` / `experimental` / `profile`。
2. `start()` 在写配置之前就把上一轮隧道停掉（`MihomoEngine.kt:192`: `if (active || …) stopInternal()`），坏配置（自定义 YAML 语法错 / 策略引用不存在）会先把在线隧道打断 → 要先 `mihomo -t -d <dir> -f <candidate>` 预检，通过才停旧隧道、才启动。

**Exact Files Touched**

- `app/src/main/java/cc/tanin/qingyu/core/engine/MihomoEngine.kt`
- `app/src/test/java/cc/tanin/qingyu/MihomoEngineStripTest.kt`（**新增**；只测从本文件抽出的纯函数）

**必做要点**

1. **托管剥离扩容**：把 `stripManagedTopLevel` 的剥离逻辑抽成同文件顶层 `internal fun stripManagedTopLevelKeys(yaml: String, extraManaged: Set<String> = emptySet()): String`（类里的私有方法委托它），托管集合 = 现有 14 个 + 新增：
   `listeners`、`external-doh-server`、`external-ui`、`external-ui-url`、`external-ui-name`、`tunnels`、`authentication`、`skip-auth-prefixes`、`lan-allowed-ips`、`lan-disallowed-ips`、`interface-name`、`routing-mark`、`experimental`、`profile`
   - **不要**把 `external-controller-cors` 加进剥离集合（06 号在 `YamlExporter` 写的 CORS 限制需要透传到运行时）；
   - **不要**剥 `hosts` / `rules` / `proxies` / `dns` / `geox-url`（`geox-url` 仍只在 `managedExtra` 里按 UI 是否填写决定，保持现有行为）；
   - 另加一个纯函数 `internal fun strippedManagedTopKeys(yaml: String, extraManaged: Set<String> = emptySet()): List<String>`（或让剥离函数返回被剥掉的键并在 `buildRuntimeYaml` 里 `DiagLog.add("ENGINE", "已剥离被托管顶层键：…")`），让用户能看到「自定义 YAML 里哪些键被忽略了」。两函数共用一个内部实现，避免重复解析。
   - 保留原有对注释行 / 缩进 / 空行的跳过逻辑（`^([A-Za-z0-9_-]+):` 顶格键）。
2. **`mihomo -t` 预检（在停旧隧道之前）**：
   - 把候选配置写到 `File(dir, "$CONFIG_NAME.candidate")`（同工作目录，geo 等相对路径一致）；预检命令：`<bin> -t -d <dir> -f <candidate>`：
     - 免 Root：`ProcessBuilder(bin.absolutePath, "-t", "-d", dir.absolutePath, "-f", candidate.absolutePath)`，`redirectErrorStream(true)`，读输出（限长，如取末尾 2 KB），`waitFor(10, TimeUnit.SECONDS)` 超时 → `destroyForcibly()` 视为失败；
     - Root：`ProcessBuilder("su", "-c", "<shQuote(bin)> -t -d <shQuote(dir)> -f <shQuote(candidate)>")`（复用现有 `shQuote`），同样 10 秒超时 + 读输出。
   - 流程重排（`start()`，`:192-271`）：
     1. 计算 `yaml` / 写 candidate / 审计日志（保持现有 `DiagLog` 文案）；
     2. `candidates = candidateBinaries()`；逐个候选：文件存在 + 可执行 → `runPreflight(bin, dir, candidate)`；
        - 预检失败 → 记 `DiagLog.add("ENGINE", "[$label] 配置预检失败：<mihomo 输出末尾>")`，换下一个候选（内置内核兜底）；全部失败 → `MihomoRuntime.setApi(null)` + `return fail("配置预检未通过（mihomo -t）：<末尾输出>")`，**全程不调用 `stopInternal()`**（在线隧道与 `MihomoRuntime.running` / `api` 保持原样，旧配置继续跑）；
     3. 预检通过 → 若 `active || appProcess != null || rootProcess != null` 才 `stopInternal()`；把 candidate 原子替换为 `config.yaml`；启动（`launchViaRoot` / `launchAsApp`）→ `waitUntilReady` 等原逻辑不变。
   - 把原来函数开头的 `if (active || …) stopInternal()` 从最前面移除（只在预检通过后停）；`stop()` / `stopInternal()` 本身不要改语义。
   - 预检输出里若含本机 secret？`-t` 只打印解析结果 / 错误，不打印配置内容；但把输出截断到末尾 ~2 KB 再写日志，避免刷屏。
   - `candidate` 文件在成功启动或失败退出时清理（`finally` 里 `runCatching { candidate.delete() }`，启动成功后 `config.yaml` 已就位）。
3. **诚实说明（写进 PR）**：`QingyuVpnService.startInternal()` 在调用 `engine.start()` 之前自己先 `engine.stop()`（`core/vpn/QingyuVpnService.kt:206` 附近，03 号领地）——因此「重连时不打断在线隧道」要完全生效，还需要维护者合并后在服务侧去掉那次提前 stop（写进 PR「需要维护者跟进」）。本工位保证 `MihomoEngine.start()` 自身不再先杀旧隧道。
4. 测试（`MihomoEngineStripTest.kt`，纯 JVM，直接调 `stripManagedTopLevelKeys`）：
   - 输入含 `listeners:`（多行块）、`external-doh-server: /dns-query`、`external-ui-url: http://evil.example/ui.zip`、`authentication: ["a:b"]`、`tunnels: [...]`、`skip-auth-prefixes:`、`lan-allowed-ips:`、`interface-name: wlan0`、`routing-mark: 666`、`profile:`、`experimental:` → 输出全部不含这些顶层键，也不含它们的缩进子行；
   - 保留键仍在：`proxies:`、`proxy-groups:`、`rules:`、`dns:`、`hosts:`、`external-controller-cors:`（含子行）、`mixed-port:`、`external-controller:`；
   - `extraManaged = setOf("geox-url")` 时连 `geox-url:` 块一起剥；
   - `strippedManagedTopKeys` 返回的键里包含 `listeners`、`authentication` 等；普通配置返回空列表。
5. **不在本工位范围**：`YamlExporter` 的字段修正（06 号）、`sniffer` 补 QUIC / `skip-domain`（同文件但属 ROUND3 §3.1 后续，可写进「需要维护者跟进」——若时间富余且不影响本卡验收，也可以在本工位顺手加 sniffer 的 `override-destination: false` 与 QUIC 项；但**不要**改 `stripManagedTopLevel` 已有键的对外行为以外的东西）。

**完成判定**

- [ ] `stripManagedTopLevel` 托管集合覆盖 `listeners` / `external-doh-server` / `external-ui*` / `tunnels` / `authentication` / `skip-auth-prefixes` / `lan-*` / `interface-name` / `routing-mark` / `experimental` / `profile`；`external-controller-cors` 不被剥；
- [ ] 被剥掉的键写进 DiagLog；
- [ ] `mihomo -t` 预检在 `stopInternal()` 之前跑；预检失败时旧隧道不动，返回带 mihomo 原文错误的失败信息；Root / 免 Root 都支持；
- [ ] `MihomoEngineStripTest` 全绿；`sanity_check.py` exit 0。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.MihomoEngineStripTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #09）**

```text
你是轻羽 Android 的「09 号工位」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「09 号」卡片与 docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md §0#5、§1.2#3，再开工：
1) git fetch origin && git switch -c fix/muse09-S03-engine-strip-keys origin/main
2) 只准改 2 个文件：app/src/main/java/cc/tanin/qingyu/core/engine/MihomoEngine.kt；新增 app/src/test/java/cc/tanin/qingyu/MihomoEngineStripTest.kt（其它一律不动，尤其 QingyuVpnService.kt / YamlExporter.kt / CoreUpdater.kt / Models.kt / TASK-BOARD.md）。
3) 任务（S-03），按 LANES-10.md「09 号 · 必做要点」1-4 条：
   - 把 stripManagedTopLevel 抽成同文件顶层 internal fun stripManagedTopLevelKeys(yaml, extraManaged) 并扩容托管键：listeners、external-doh-server、external-ui、external-ui-url、external-ui-name、tunnels、authentication、skip-auth-prefixes、lan-allowed-ips、lan-disallowed-ips、interface-name、routing-mark、experimental、profile（不要剥 external-controller-cors / hosts / proxies / dns / rules）；被剥键写 DiagLog；
   - start()：候选 YAML 先写 config.yaml.candidate → 对每个候选内核跑 `<bin> -t -d dir -f candidate`（免 Root 用 ProcessBuilder，Root 用 su -c，10 秒超时，取输出末尾 ~2KB）→ 全失败就 return fail("配置预检未通过（mihomo -t）：…") 且不 stopInternal()（旧隧道继续跑）→ 至少一个通过后才 stopInternal()、原子替换 config.yaml、按原逻辑启动。
4) 写 MihomoEngineStripTest.kt 覆盖剥离/保留/extraManaged/strippedManagedTopKeys。
5) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）。
6) 只提交这 2 个文件，push、开 PR，标题：`[09号 · S-03] MihomoEngine：自定义 YAML 托管剥离扩容 + mihomo -t 预检`；PR 模板正文，「需要维护者跟进」写：QingyuVpnService 在 engine.start 前先 engine.stop 需移除才能「重连不停旧隧道」。
```

---

### 10 号 · QA 文档与跨协议回归：真机 10 分钟验收清单 + 跨协议回归单测

- **分支**：`feat/muse10-qa-docs-tests`
- **PR 标题**：`[10号 · QA] 真机 10 分钟验收清单（docs/ACCEPTANCE-10MIN.md）+ 跨协议回归单测`
- **任务 ID**：QA（ROUND3 §5 验收清单 + §2.3 四链路对比表）
- **合并顺序**：**最后合**。06 / 07 / 08 没合入 `main` 之前，`CrossProtocolRegressionTest` 会红灯，属预期：先开 **Draft PR**，等 06/07/08 合并后 `git fetch origin && git rebase origin/main` 再转 Ready。

**Goal**

把 ROUND3 §5 的 10 分钟真机验收清单落成仓库内的 `docs/ACCEPTANCE-10MIN.md`（给维护者和真机测试者照着跑，每条带通过标准与对应任务 ID），并新增 `CrossProtocolRegressionTest.kt` 把 ROUND3 §2 的协议字段修复（06/07/08 号的成果）固化成 JVM 回归门禁。

**Exact Files Touched**

- `docs/ACCEPTANCE-10MIN.md`（**新增**）
- `app/src/test/java/cc/tanin/qingyu/CrossProtocolRegressionTest.kt`（**新增**）

> 只允许新增这两个文件；**不要**改任何既有 `docs/OPEN-SOURCE-*.md`（只读历史快照）、也不要改别人的测试文件（`YamlExporterTest` / `LoonConfConverterTest` / `UriParserTest` 等）。

**必做要点**

1. **`docs/ACCEPTANCE-10MIN.md`**（中文，控制在 10 分钟能跑完的量；从 ROUND3 §5 精编，不整篇复制）：
   - 头部：适用版本（0.3.7 起，注明各项对应的 ID 与「合并后才可勾选」的项）、手机准备（Termux；`S=$(su -c cat /data/data/cc.tanin.qingyu/files/mihomo/controller.secret)`；`C="curl -s -H \"Authorization: Bearer $S\" http://127.0.0.1:9090"`）。
   - 第 1 节「协议连通性（约 4 分钟）」：内核 `/version`、无认证 401、`/proxies` 类型、单节点 `/delay` + `/logs` 错误关键字对照表（`REALITY:`/`tls:`/`i/o timeout`/`invalid user`）、真实流量 `/connections` 的 `chains`、**导出 YAML 肉眼检查**（VLESS/VMess 必须是 `servername:` 不是 `sni:`；gRPC 有 `grpc-service-name:`；AnyTLS 没有 `reality-opts:`；`ipv6` 与界面 IP 模式一致；有 `external-controller-cors`）。
   - 第 2 节「DNS / Fake-IP / IPv6（约 3 分钟）」：私人 DNS 关闭、dnsleaktest/browserleaks、`/dns/query`、captive portal、微信/推送/米家（sniffer skip-domain，标「待维护者」）、`test-ipv6.com` + `/configs` 对比 IP 模式。
   - 第 3 节「安全门禁（约 3 分钟，每次发版前必过）」：深链确认（`adb shell am start -a android.intent.action.VIEW -d "qingyu://off"` 与 `qingyu://import?url=https://example.com/a.yaml` 必须弹确认框）、控制器 CORS 预检不含 `Access-Control-Allow-Origin: *`、7890 无 `Proxy-Authorization` 应 407（标「H-14/维护者」）、导入带 `listeners`/`external-doh-server` 的 YAML 后日志提示已剥离且端口不通、`dumpsys package` 组件 exported 清单、更新包校验（镜像换包被拒）、守护 `ps` 无 Bearer 明文（标「维护者」）。
   - 第 4 节「电量 / 内存抽检」：`/memory` `inuse` 在 `GOMEMLIMIT` 内、息屏 5 分钟 `dumpsys cpuinfo | grep qingyu` < 2%、30 分钟耗电 ≤ 1.5%（标「H-10/维护者」）。
   - 第 5 节「版本门禁」：0.3.7 必过清单（安全 1–8 + 协议 1/2/4/9 + DNS 2/6）；0.4.0 / 0.5.0 追加项（一行一条，不展开）。
   - 每条：`步骤 | 命令 / 操作 | 通过标准 | 对应 ID / 备注`；明确标出哪些项在 06/07/08/09/05 合并前「预期不通过」。
2. **`CrossProtocolRegressionTest.kt`**（JUnit4，纯 JVM；断言 06/07/08 合并后的**目标行为**）：
   - `YamlExporter`：VLESS 节点带 `sni = "x.example.com"` → `proxyEntryLines` 文本含 `servername: "x.example.com"` 且不含 `sni:`；Hysteria2 / Trojan 节点仍 `sni:`；`AnyTLS` 节点若 `client-fingerprint` 相关字段填了 `tlsProfile` 也能导出（`type == "anytls"` 出现在 client-fingerprint 协议条件里）。
   - `YamlExporter.buildYaml(AppState())`：含 `external-controller-cors:`、`allow-origins: []`、`allow-private-network: false`；`general.ipMode = "v4-only"` → 顶层 `ipv6: false`；默认 `dual` → `ipv6: true`；默认 `fake-ip-filter:` 含 `+.local` / `*.lan` / `captive.apple.com`。
   - `UriParser`：`ss://` + `?plugin=obfs-local;obfs=http;obfs-host=example.com#n` → `ok`、`node!!.plugin == "obfs-local"`；`vless://uuid@example.com:443?type=grpc&serviceName=svc&security=tls&fp=firefox&allowInsecure=1#n` → `wsPath == "svc"`、`tlsProfile == "firefox"`、`skipCert == true`；`tuic://uuid:pw@example.com:443?congestion_control=bbr&alpn=h3#t` → `ok`、`proto == "TUIC"`；`socks5://u:p@example.com:1080#s` → `ok`。
   - `LoonConfConverter.convert`：含 `Hysteria = hy1.example.com, 443, auth1, up=10 Mbps, down=50 Mbps` 的 `.conf` → 输出含 `type: hysteria`、不含该节点 `type: hysteria2`；含 `AnyTLS = …, public-key=xxx, idle-session-timeout=30` 的 `.conf` → 输出不含 `reality-opts:` 且含 `idle-session-timeout`；含 `transport=xhttp` 的 VLESS 行 → 输出含 `network: xhttp` 与 `xhttp-opts:`。
   - 跨协议冒烟：对 AppState 默认示例（`example.com` 占位）`YamlExporter.buildYaml` 输出不为空且能被 `UniversalResourceParser`（若可）或至少包含 `proxies:` / `rules:` / `MATCH,`。
   - 测试里的域名 / 凭据全部用 `example.com` 占位；不要引用真实节点、真实订阅。
3. **如实说明**：`CrossProtocolRegressionTest` 依赖 06（servername / CORS / ipv6 / fake-ip-filter）、07（plugin / grpc / fp / tuic / socks5）、08（hysteria v1 / anytls / xhttp）三个分支先合入；PR 描述里写清「06/07/08 合并前预期红灯，Draft 等 rebase」。
4. 可以顺手在 `docs/ACCEPTANCE-10MIN.md` 末尾给一段「一屏复制版」Termux 命令块（`curl` 自检 10 行），但不要写任何真实 secret / 真实中继地址。

**完成判定**

- [ ] `docs/ACCEPTANCE-10MIN.md` 新增、覆盖 ROUND3 §5 五节 + 版本门禁，每条有通过标准与 ID；标清合并前后预期；
- [ ] `CrossProtocolRegressionTest.kt` 新增、覆盖 06/07/08 的目标行为 + 占位凭据；
- [ ] 06/07/08 合并并 rebase 后：`sanity_check.py` exit 0、`:app:compileDebugKotlin`、`:app:testDebugUnitTest` 全绿；
- [ ] 没改任何既有文档 / 别人的测试。

**验证命令**

```bash
cd projects/qingyu/android
python3 tools/sanity_check.py
gradle :app:compileDebugKotlin
gradle :app:testDebugUnitTest --tests 'cc.tanin.qingyu.CrossProtocolRegressionTest'
gradle :app:testDebugUnitTest
```

**派工提示词（整段复制给 Muse #10）**

```text
你是轻羽 Android 的「10 号工位（QA / 文档）」。仓库根：projects/qingyu/android（基线 origin/main @ v0.3.6）。
先读 LANES-10.md 的「10 号」卡片、docs/OPEN-SOURCE-ROUND3-DEEPDIVE.md §5 与 §2.3，再开工：
1) git fetch origin && git switch -c feat/muse10-qa-docs-tests origin/main
2) 只准新增 2 个文件：docs/ACCEPTANCE-10MIN.md；app/src/test/java/cc/tanin/qingyu/CrossProtocolRegressionTest.kt。不改任何既有文件（尤其 docs/OPEN-SOURCE-*.md、YamlExporterTest.kt、LoonConfConverterTest.kt、UriParserTest.kt、TASK-BOARD.md、README.md）。
3) 任务：
   a) 写 docs/ACCEPTANCE-10MIN.md：把 ROUND3 §5 精编成 10 分钟真机验收清单（0 准备 / 1 协议连通性约 4 分钟 / 2 DNS·Fake-IP·IPv6 约 3 分钟 / 3 安全门禁约 3 分钟 / 4 电量内存抽检 / 5 版本门禁），每条「步骤 | 命令或操作 | 通过标准 | 对应 ID/备注」，标清哪些项在 05/06/07/08/09 合并前预期不通过。命令里的域名一律 example.com。
   b) 写 CrossProtocolRegressionTest.kt（JUnit4，纯 JVM）：断言 06/07/08 合并后的目标行为——VLESS/VMess 导出 servername: 而 Trojan/Hysteria2 仍 sni:；buildYaml 含 external-controller-cors(allow-origins: [] / allow-private-network: false)、ipv6 随 general.ipMode、fake-ip-filter 含 +.local/*.lan/captive.apple.com；UriParser ss+plugin、grpc serviceName、fp=firefox+allowInsecure=1、tuic://、socks5://；LoonConfConverter Hysteria v1 → type: hysteria（非 hysteria2）、AnyTLS 无 reality-opts 且有 idle-session-timeout、transport=xhttp → network: xhttp + xhttp-opts。
4) 注意：06/07/08 没合入前本测试会红灯，这是预期的——开 Draft PR，等 06/07/08 合并后 rebase origin/main 再转 Ready。
5) 验证并如实汇报：python3 tools/sanity_check.py（exit 0）；gradle :app:compileDebugKotlin；gradle :app:testDebugUnitTest（缺 SDK 写「未运行」）。
6) 只提交这 2 个新文件，push、开 Draft PR，标题：`[10号 · QA] 真机 10 分钟验收清单（docs/ACCEPTANCE-10MIN.md）+ 跨协议回归单测`；正文按模板并写明依赖 06/07/08。
```

---

## 3. 合并后维护者统一接线（不在任何工位内）

10 个分支全合入后，这些共享文件的事由维护者一次做完（都属于 ROUND3 里切不进工位的部分）：

- [ ] `core/model/Models.kt`：`NodeItem.delayError`（H-01 复盘）；`plugin` / `tuic*` / `xhttp*` / `wsMaxEarlyData` / `ech*` 等新字段（07 号解析层的落点）；`DnsConfig.realIp` 默认值可选同步。
- [ ] `ui/QingyuViewModel.kt`：`testLatency / testAllLatency` 写错误码而非 `ms = 0`；`saveCustomYaml(autoActivate = false)` 供深链 / 外部文件导入；`stateReady`；MCP Key 日志脱敏。
- [ ] `ui/screens/NodesScreen.kt`：把 `node.delayError` 传给 `LatencyBadge(error = …)`。
- [ ] `core/engine/MihomoEngine.kt`（后续）：`sniffer` 补 `override-destination` / QUIC / `skip-domain`；自定义 YAML 场景的 `external-controller-cors` 注入；`tun.stack` 默认值与 `GOMEMLIMIT` / `GOGC`。
- [ ] `core/parser/UniversalResourceParser.kt`：`alpn` 列表写法、`xhttp` 不再降级 `tcp`、`EXPORTABLE_TYPES` 加 `tuic`。
- [ ] `core/remote/*` + `res/raw/qingyu_remote_daemon.sh`：token 改 `curl -K`、`dumpsys` 改 `pidof`、Relay URL 强制 https。
- [ ] `UpdateManager.kt` + `app/build.gradle.kts` + keystore：APK 验签、换签名密钥、`dataExtractionRules`、自定义镜像只许 https。
- [ ] 版本号 bump（`0.3.7`）+ `tools/sanity_check.py` 断言 + `TASK-BOARD.md` 的 `Status/Owner` 更新。

---

## 4. 工位完成回报模板（每个 Muse 工位交付时贴到 PR / 回报里）

```text
工位：0X 号 · <分支名> · <PR 链接>
改了哪些文件（应完全等于 LANES-10 卡片）：
  - …
命令结果：sanity_check.py = exit 0 / compileDebugKotlin = 通过·未运行 / testDebugUnitTest = N 例全绿·未运行
真机验证：已做（机型 / Android 版本 / Root 管理器 / mihomo 版本 / 步骤）或「未在真机验证」
需要维护者跟进：…
```
