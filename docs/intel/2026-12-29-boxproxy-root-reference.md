# 2026-12-29 boxproxy/box Root 方案复用对账（RES-83）

- 员工：muse-11（RES-83，座位 83）
- 范围：`boxproxy/box` 上游 `box/scripts/box.iptables`、`box/settings.ini`、`customize.sh`、`uninstall.sh`、`LICENSE`，只提炼四件事——`iptables -w 100`、pref 98/99/100 分层路由、`iptables.cap.env` 能力缓存、双路径 `uninstall.sh`——并明确禁止照抄 `source settings.ini`。
- 约束：仅新增本报告，不改任何 Kotlin / 脚本。轻羽对应现状：`app/src/main/java/cc/tanin/qingyu/core/root/RootManager.kt`（TPROXY 仍是计划文本）、`core/remote/RootDaemonInstaller.kt`（只写 `/data/adb/service.d/99-qingyu-remote.sh`）、`core/engine/MihomoEngine.kt`（Root 走直开 `/dev/tun`，TPROXY 未实现）。
- 证据原则：上游原文经 GitHub 连接器于本轮拉取，固定在提交 `ab94b4255f41ad5a66c2f67d61d76f97e19da244`（`box.iptables` 共 2736 行，下文行号均指该版）；标「轻羽最小复用」的部分是工程建议，不是上游原文。未做真机验证。
- 与旧报告的关系：RES-18（`2026-12-28-v040-wiring-blueprint.md` §2）对账的是 `taamarin/box_for_magisk` 旧版（只有 pref 100 一层）；本报告的 `boxproxy/box` 是其后续演进版，多了 TUN 旁路/导流两层与能力缓存，不能把两版的行号与常量混用。

## 结论速览

| # | 上游做法 | 轻羽裁决 | 一句话理由 |
|---|---|---|---|
| 1 | Android ≥11 时 `iptables -w 100` / `ip6tables -w 100`（`box.iptables:30-40`） | **复用机制、改参数** | 等 xtables 锁是对的，但 100 秒 × 逐条规则串行 = 可挂死数分钟；轻羽应中央封装 + 更短等待 + 总截止时间 |
| 2 | pref 98 旁路→`main`、99 TUN 导流→表 2025、100 TPROXY→表 2024（`:11-18,1123-1147,1223-1245`） | **复用分层思想、不照抄数值** | 「先旁路、再导流、后透明」三层优先级值得学；但 mark/table/pref 必须先与设备现有 `ip rule` 查重，且轻羽当前只有 TUN 一条腿 |
| 3 | `iptables.cap.env` 按 boot_id 缓存能力探测（`:8,340-504`） | **复用、且要加强** | 避免每次启停重复试错是对的；但上游缓存文件靠 `.` 直接 source、且只验非空，轻羽应改结构化解析 + 严格布尔校验 |
| 4 | `uninstall.sh` 双删 `/data/adb/ksu/service.d/` 与 `/data/adb/service.d/`（`uninstall.sh` 全文） | **复用清单、补齐清理** | 双路径覆盖旧 KernelSU 的真实差异；但上游卸载不删 iptables/ip rule 残留、不停核心，轻羽卸载必须先清规则再删文件 |
| 5 | `source /data/adb/box/settings.ini`（`box.iptables:4`，且该文件本身是可执行 shell） | **禁止照抄** | 配置即代码 = 任何能写该文件的人拿到 root 执行；轻羽配置必须走数据解析，永不 source 用户可写文件（见 §5） |

---

## 1. `iptables -w 100`：等锁机制可复用，100 秒不可照抄

### 1.1 上游原文

`box.iptables:30-40`：读 `getprop ro.build.version.release` 取主版本号，≥11 时把命令串设为 `IPV="iptables -w 100"`、`IP6V="ip6tables -w 100"`，之后全脚本以未加引号的 `${IPV}` / `${iptables}` 展开执行。`-w [seconds]` 的语义是等待 xtables 排他锁、最多等指定秒数，不加则拿不到锁直接退出（iptables(8)：https://manpages.debian.org/trixie/iptables/iptables.8.en.html ）。

它解决的真实问题：Android 上 netd 与其他 Root 模块会并发改 iptables，无 `-w` 时规则批量下发会随机撞上「Another app is currently holding the xtables lock」而整组失败、留半套规则。

### 1.2 风险

- **等待时长放大**：100 秒是「每条命令」的上限。上游逐条下发几十上百条规则，若锁被长期占用，每条都等满，启停可挂死数十分钟且无总超时；守护进程/开机脚本场景下表现为「开机后网络长时间半通」。
- **版本判断脆弱**：主版本号字符串直接 `-ge` 比较，遇到非数字或空值（如 `getprop` 失败）会报错走默认分支，静默退回无 `-w`，故障不可见。
- **命令串展开**：`IPV="iptables -w 100"` 靠 shell 分词，未加引号展开在路径含空格、或将来想加参数时极易踩坑；这也是 §5「配置即代码」风格的一部分。

### 1.3 轻羽最小复用

- 中央封装一个 iptables 执行器（Kotlin 侧 `ProcessBuilder` 参数列表，或守护脚本里一个函数），所有规则下发/删除/查询统一走它，禁止各处拼命令串。
- 等待取短值并设**总截止时间**：例如单条 `-w 5`、整组下发总预算 30 秒，超时整组回滚并报错，区分「锁超时」与「规则被拒」两种日志。数值需真机标定，本报告不给死数。
- 是否支持 `-w` 用**能力探测**（§3）实测一次并缓存，不用 Android 版本号推断；探测失败降级为无 `-w` + 有限次重试，并显式打日志。
- IPv4/IPv6 对称处理；只读查询（`-C`/`-S`）同样带 `-w`，避免与写操作并发时误判「规则不存在」而重复添加。

---

## 2. pref 98/99/100 分层路由：学分层，不抄数值

### 2.1 上游原文

常量在 `box.iptables:11-18`，三层各有独立 mark：

| pref | mark | 目标表 | 用途 | 证据 |
|---|---|---|---|---|
| 98 | `tun_bypass_mark=33554432/33554432`（0x2000000） | `main` | TUN 模式下「旁路」流量（大陆 IP ipset 命中等）直走主表，不进 TUN | `:14-15`；打标 `:1074,1077`；规则 `:1125,1129` |
| 99 | `tun_route_mark=50331648/50331648`（0x3000000） | `2025`，`default dev <tun>` | TUN 模式导流：DNS、fake-ip 段、分应用白名单与默认流量打此标进 TUN | `:16-18`；打标 `:1033-1036,1052,1078,1100-1105`；规则 `:1126-1127,1130-1131` |
| 100 | `fwmark=16777216/16777216`（0x1000000） | `2024`，`local default dev lo` | TPROXY 两段式回送（RES-18 §2 已对账） | `:11-13`；规则 `:1223-1231` |

三点设计值得注意：

1. **优先级即语义**：pref 数值越小越先匹配，所以「旁路（98）> TUN 导流（99）> TPROXY（100）」——先决定谁不进代理，再决定进哪条代理路径，冲突时旁路永远赢，不会把本该直连的流量误送进 TUN。
2. **mark 分段互不重叠**：三个 mark 各占一位（0x1000000 / 0x2000000 / 0x3000000）且掩码只含自身位，`--set-xmark` 只改自己那一位，不会互相清掉；ip rule 按 mark 精确分流。
3. **幂等与对称清理**：`ensure_ip_rule` 先查后加（`:215-223`，含 mark 正则与表号双重核对 `:175-185`）；清理 `cleanup_tun_route_rules` / `cleanup_tproxy_policy_routing` 逐条删 rule + flush 对应表（`:1137-1147,1233-1245`），IPv6 同构。启动失败时 `start_tun_bypass` 回滚已建链（`:2325-2336`）。

### 2.2 风险

- **数值冲突是静默的**：pref 98/99/100、表 2024/2025、mark 高位都可能与 netd、VPN、其他 Root 模块（如其他代理模块）撞车；撞 pref 时后加规则排在同 pref 之后，表现为「规则都在但流量不走」，极难排查。RES-18 已警告照抄前须查 `ip rule` 现状，本报告重申。
- **清理过宽**：`cleanup_tproxy_policy_routing` 在精确删除后又无条件 `ip rule del pref 100`（`:1238,1243`），若 pref 100 上有别人的规则会被误删——这是明确的反面教材，轻羽禁止无条件按 pref 删除。
- **flush 整表**：`ip route flush table 2024/2025`（`:1141,1237`）假设整表独占；若表号与他人共用会清掉对方路由。
- **TUN 导流层的前提**：pref 98/99 服务于「iptables 打标 + 策略路由进 TUN」模式，与轻羽当前「mihomo 直开 `/dev/tun` + auto-route」不是同一条腿；照抄会与 mihomo 自己写的路由打架。

### 2.3 轻羽最小复用

- 只在轻羽真正落地 TPROXY / iptables 导流时引入分层；当前直开 TUN 阶段**不预埋** 98/99/100 规则，避免空转冲突面。
- 引入时保留三层语义与「一位一 mark」分段，但数值先做**占用探测**：下发前 dump `ip rule show` / `ip -6 rule show` 与目标表，pref/mark/table 任一被占用则整体换一组空闲值并记录，探测结果进 §3 的能力缓存。
- 删除只按「mark + table + pref」三元组精确匹配（学 `:225-233`），禁止 `ip rule del pref <n>` 无条件删；flush 表前确认该表只有轻羽的路由。
- 每层独立开关、独立清理、失败整组回滚；IPv6 层与 IPv4 同生共死，禁止只清一族留残留。

---

## 3. `iptables.cap.env` 能力缓存：可复用，但解析方式要换

### 3.1 上游原文

- 缓存路径 `${box_run_state}/iptables.cap.env`（`:8`），与运行状态同目录。
- 失效键是 **boot_id**：`current_boot_id()` 读 `/proc/sys/kernel/random/boot_id`，回退 `/proc/1` 的 mtime（`:340-347`）；缓存里存 `cap_cache_boot_id`，不一致即重探（`:352-358`）——重启后内核/模块环境可能变，缓存自动失效，这个失效键选得对。
- 缓存内容 9 个布尔：`cap_tproxy4/6`、`cap_socket_match`、`cap_socket_transparent`、`cap_conntrack_match`、`cap_connmark_match/target`、`cap_ipset`、`cap_ip6_nat`（`:381-390`）。
- 探测手段分两档：先读 `/proc/net/ip{,6}_tables_{targets,matches}` 做零副作用初筛（`:394-418,435-452`），`socket --transparent` 再真建一条临时链试加规则验证（`:440-448`，试完即删链）；`ipset` 查命令存在（`:454`）。
- 探测结果直接驱动**自动降级**：无 TPROXY 时 `tproxy/enhance -> redirect`、DNS 劫持 `tproxy -> redirect`、无 ipset 关大陆 IP 分流，且每步打 Warning 日志（`:476-504`）。「探不到就降级并明说」与轻羽的诚实护栏一致，值得学。

### 3.2 风险

- **缓存靠 source 加载**：`load_capability_cache` 用 `. "${cap_cache_file}"` 直接执行缓存文件（`:356`），与 §5 同类问题——缓存文件可写即 root 代码执行；且校验只查字段非空（`:359-367`），值写成任意字符串都会被当真值路径使用，`true/false` 之外的值行为未定义。
- **写入非原子**：直接 `> file` 截断重写（`:380-391`），进程中途被杀会留半截文件；下次 source 半截文件可能报错或加载到残缺变量（靠非空校验兜底，但不干净）。
- **初筛不等于可用**：`/proc/net/*_tables_targets` 有 TPROXY 只证明内核注册了 target，用户态 iptables 缺扩展库、或 SELinux 拦截时真下发仍会失败；上游只对 socket 做了真试加，TPROXY 本身没试。
- **缓存键不含环境指纹**：同一 boot 内换 Root 管理器、热更新模块、改 SELinux 状态，缓存不会失效；boot_id 只覆盖重启这一种变化。

### 3.3 轻羽最小复用

- 保留「boot_id 为失效键 + 探测一次、启停复用」的骨架；缓存放轻羽自己的状态目录，权限 600、属主 root。
- 解析改**数据解析**：逐行 `key=value` 白名单键 + 值只接受 `true/false`，其余整文件作废重探；禁止 `.` / `source` 缓存文件（与 §5 同一条红线）。
- 写入原子化：写临时文件 + `rename` 覆盖，避免半截缓存。
- 关键能力（TPROXY、owner match、socket transparent）用临时链真试加验证（学 `:440-448` 的试加-删链），`/proc` 初筛只作快速否定；试加链名带轻羽前缀且保证清理。
- 降级策略照学 `:476-504` 的形态：每项降级写明「什么不可用 → 退到什么 → 用户可见提示」，禁止静默降级；缓存键除 boot_id 外再加内核版本与 iptables 版本指纹，任一变化重探。

---

## 4. 双路径 `uninstall.sh`：清单可复用，清理不完整不可学

### 4.1 上游原文

`uninstall.sh` 全文很短，`rm_data()` 做三件事：删数据目录 `/data/adb/box`；删旧 KernelSU 路径 `/data/adb/ksu/service.d/box_service.sh`；删通用路径 `/data/adb/service.d/box_service.sh`。双路径的来历在 `customize.sh`：默认 `service_dir=/data/adb/service.d`，仅当 KernelSU 版本码 <10683 时用旧路径 `/data/adb/ksu/service.d`——即同一模块在不同 Root 管理器/版本下开机脚本落点不同，卸载必须两处都清，否则残留脚本开机继续拉起已删的服务。

### 4.2 风险

- **只删文件、不停服务不清规则**：卸载时若代理正在运行，iptables 链、ip rule 98/99/100、表 2024/2025 路由、核心进程都不会被清——文件删了、规则还在，流量被导向不存在的端口 = 断网，且无脚本可自救（只能重启）。这是上游最危险的缺口。
- **无条件 `rm -rf` 数据目录**：用户配置、订阅、日志一并删除且无备份/确认；模块升级与真卸载共用同一脚本时尤其伤。
- **删法粗糙**：对单文件也用 `rm -rf`；数据目录不存在时 `exit 1` 直接中断，后面的 service.d 清理根本不执行——「目录已手动删过」时开机脚本残留反而清不掉。
- **不覆盖 APatch 等其他落点**：`customize.sh` 识别了 APatch，但卸载清单只有两条 service.d 路径；落点清单与安装逻辑是两处手写、容易漂移。

### 4.3 轻羽最小复用

- 卸载/停用清单与安装落点**同源生成**：安装时把实际写入的每个路径（service.d 脚本、状态目录、env 文件）登记进清单文件，卸载按清单逐项清，再叠加双路径兜底（`/data/adb/service.d/` + `/data/adb/ksu/service.d/` 都查），防旧版本残留。轻羽现状只写 `/data/adb/service.d/99-qingyu-remote.sh` 一处（`RootDaemonInstaller.kt:25`），将来若适配旧 KernelSU 必须同步扩卸载清单。
- 顺序固定：**先停核心 → 清 iptables 链/ip rule/路由表 → 再删文件**；任一步失败继续其余步骤并汇总报告，不因单项缺失中断全程（学上游的反面）。
- 用户数据（配置/订阅）与程序文件分开：卸载默认只删程序与开机脚本，删数据需用户显式确认；禁止无条件 `rm -rf` 数据目录。
- 卸载后自检：`ip rule` 无轻羽 mark、iptables 无轻羽链、双路径无残留脚本，三项全过才报「卸载完成」。

---

## 5. 禁止照抄：`source settings.ini`（配置即代码）

### 5.1 上游原文

`box.iptables:4` 第一行有效代码就是 `source /data/adb/box/settings.ini`；而 `settings.ini` 不是数据文件——它以 `#!/system/bin/sh` 开头，内含 `if ! command -v busybox` 的 PATH 修改、`mkdir -p` 建目录、数组变量 `bin_list=(...)` 等可执行语句，全部以 root 身份在每次启停时执行。同类模式还出现在缓存加载 `. "${cap_cache_file}"`（`:356`）与运行时快照 `. "${runtime_iptables_env}"`（`:289`）。

### 5.2 为什么禁止

- **权限放大**：任何能写 `settings.ini` 的主体（文件管理器误改、其他 Root 模块、备份恢复工具、WebUI 漏洞）都等于拿到 root 任意代码执行，且执行点在开机/启停等高频路径，难以审计。
- **配置错误即执行错误**：少一个引号、多一个空格不是「配置无效」而是 shell 语法/语义错误，可能执行到一半留下半套规则；错误定位也远难于数据解析的「第 N 行键 X 非法」。
- **与轻羽架构冲突**：轻羽配置由 App 以结构化数据生成（YAML/JSON/DataStore），守护脚本只应消费**已校验的数据**；引入 source 等于在 App 之外再开一个不可见的配置入口，绕过 UI 校验与诚实护栏。
- **许可注意**：上游仓库为 GPL-3.0（`LICENSE` 原文）；本报告只提炼机制与数值事实、不复制上游代码段落。将来若真要复用上游脚本代码而非思想，必须先过许可评估，不得直接拷入。

### 5.3 轻羽替代做法

- 配置一律数据化：App 侧校验后写出 `key=value` 白名单文件或 JSON，脚本侧逐行解析、未知键忽略、非法值整组拒绝并报错；**永不 source / `.` 任何用户或外部可写文件**，包括能力缓存与运行时快照（§3.3）。
- 脚本自身只接受枚举化参数（如 `start|stop|status` + 模式名），参数在脚本内二次校验，不把外部字符串拼进命令执行。
- 若将来提供「高级自定义规则」，也只能是受限 DSL（目标网段/端口/动作枚举），经 App 校验后生成规则，禁止任意 shell 片段入口。

---

## 6. 落地顺序建议（给后续施工卡）

1. **先做执行器 + 能力缓存**（§1.3 + §3.3）：这是 TPROXY 落地的前置，且不改变现有 TUN 行为，可独立验收。
2. **再做分层路由**（§2.3）：与 TPROXY 施工同卡，数值探测与精确清理必须同批交付，禁止先上规则后补清理。
3. **卸载清单同源化**（§4.3）：在适配旧 KernelSU 路径或新增落点之前完成，避免残留面扩大。
4. 每步真机验收至少覆盖：锁竞争下启停、pref/mark 被占用的降级、缓存损坏自愈、运行中卸载不断网。以上均未在本报告验证，属施工卡验收项。

## 证据索引

- 上游原文（提交 `ab94b4255f41ad5a66c2f67d61d76f97e19da244`）：https://github.com/boxproxy/box/blob/ab94b4255f41ad5a66c2f67d61d76f97e19da244/box/scripts/box.iptables ；同提交下 `box/settings.ini`、`customize.sh`、`uninstall.sh`、`LICENSE`（GPL-3.0）。
- `-w` 语义：https://manpages.debian.org/trixie/iptables/iptables.8.en.html
- 轻羽现状对照：`docs/intel/2026-12-28-v040-wiring-blueprint.md` §2（旧版 Box 对账）、`app/src/main/java/cc/tanin/qingyu/core/root/RootManager.kt`、`core/remote/RootDaemonInstaller.kt`、`core/engine/MihomoEngine.kt`。
- 真机界面验证：未验证（本报告为源码对账，无设备执行）。
