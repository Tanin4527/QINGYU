# 2026-12-28 v0.4.0 施工图纸：sing-tun detachFd() + Root 两段式 TPROXY + APEX CA 挂法实证

- 员工：muse-11（RES-18，座位 18）
- 范围：mihomo v1.19.36 `listener/sing_tun`、Box for Root（`taamarin/box_for_magisk`，Magisk / KernelSU / APatch 模块）`box/scripts/box.iptables`、Android 14/15/16 APEX Conscrypt CA 注入
- 约束：只新增本报告，不改任何 Kotlin。对应轻羽路径：`app/src/main/java/cc/tanin/qingyu/core/vpn/QingyuVpnService.kt`、`core/engine/MihomoEngine.kt`、`core/root/RootManager.kt`、`core/remote/RootDaemonInstaller.kt`
- 证据原则：mihomo 与 Box 两条线为 2026-12-28 当天经 GitHub 连接器拉取的原文并核行号（mihomo 固定 tag `v1.19.36`，Box 为 master 分支当日版，行号会随上游漂移）；APEX CA 线为公开实证文章与开源模块 README / 提交记录，已逐条标注。模板中标「轻羽适配」的部分是本报告的工程建议，不是上游原文。未做真机验证。

## 最关键 3 条

1. **【致命】fd 注入点在上游 mihomo 原版里真实存在，不需要 vendor patch**：`LC.Tun.FileDescriptor`（YAML 名 `file-descriptor`）一路透传到 sing-tun 的 `tun.Options.FileDescriptor`。轻羽 JNI 桥应走编程式入口 `sing_tun.New(LC.Tun{FileDescriptor: fd, ...}, tunnel)`，YAML 里保持 `tun.enable: false` 防双开；`auto-route` / `strict-route` 在免 Root 路线必须为 `false`（路由由 VpnService 的 `addRoute` 决定，见 §1.3 的 Android 14+ netlink 禁令注释）。
2. **【致命】Root TPROXY 防死循环靠四道闸，缺一不可**：①本机流量只打 MARK 不直接 TPROXY，靠策略路由送回 `lo` 再被 `BOX_EXTERNAL -i lo` 接住（两段式）；②`BOX_LOCAL` 第一条规则就是核心进程 uid/gid `RETURN` 豁免；③内网网段与本机 IP `RETURN`；④核心进程访问 `127.0.0.1:<tproxy_port>` 直接 `REJECT` 兜底。清理必须逆序且幂等（§2.3）。
3. **【严重】APEX CA 必须延迟到 service 阶段 + nsenter 逐 namespace bind**：`/apex/com.android.conscrypt/cacerts` 是 PRIVATE propagation，自己 namespace 挂 tmpfs 对 App 不可见；post-fs-data 阶段 bind 不可靠（APEX 已挂载但未定型）。正确顺序：tmpfs 备齐合并证书集 → 等 zygote 起来 → nsenter 进 init / zygote / 已运行 App 逐个 bind → 逐 namespace 验 mountinfo。回滚 = 逐 namespace umount + 卸 tmpfs，重启天然清除（§3）。

---

## 1. mihomo v1.19.36 sing_tun 如何接收 detachFd() 的 fd

### 1.1 源码链路（tag v1.19.36 原文）

| 环节 | 文件 / 行号 | 实证内容 |
|---|---|---|
| 配置结构 | `listener/config/tun.go:18,21,33,58` | `AutoRoute bool \`yaml:"auto-route"\``、`MTU uint32 \`yaml:"mtu"\``、`StrictRoute bool \`yaml:"strict-route"\``、`FileDescriptor int \`yaml:"file-descriptor"\`` |
| 入口 | `listener/sing_tun/server.go:136` | `func New(options LC.Tun, tunnel C.Tunnel, additions ...inbound.Addition) (l *Listener, err error)`，编程式构造，无需经 YAML |
| fd 识别 | `server.go:152-165` | `FileDescriptor == 0` 时才自生成 tun 名；`> 0` 时用 `getTunnelName(int32(fd))` 反查真实接口名（注释原文：sing-tun must have the truth tun interface name even it from a fd），失败回退配置名并打 Warn |
| MTU 默认 | `server.go:192-195` | `options.MTU == 0` 时默认 `9000` |
| 参数透传 | `server.go:394-431` | 组装 sing-tun `tun.Options{MTU, AutoRoute, IPRoute2TableIndex, StrictRoute, FileDescriptor: options.FileDescriptor, ...}`（`FileDescriptor` 在 :425，`AutoRoute` :401，`StrictRoute` :409） |
| Android 规则 | `server.go:482-491` | 先 `l.buildAndroidRules(&tunOptions)` 再 `tunNew(tunOptions)`；非 Windows 平台 `tunNew` 即 sing-tun `tun.New(options)` |
| Android 包名解析 | `listener/sing_tun/server_android.go:1,49-56` | build tag `android && !cmfa`，即上游原版自带 Android 路径（非 CMFA 专属）；`buildAndroidRules` 用 sing-tun `PackageManager` 建 include/exclude-package 规则 |
| 关闭 | `server.go:678` | `func (l *Listener) Close() error`，stopTun 调它释放 fd |
| 地址日志 | `server.go:551-555` | fd 模式下日志名形如 `tun0(fd=<fd>)`，可作联调时「fd 已被接管」的判据 |

证据：https://github.com/MetaCubeX/mihomo/blob/v1.19.36/listener/sing_tun/server.go ；https://github.com/MetaCubeX/mihomo/blob/v1.19.36/listener/config/tun.go ；https://github.com/MetaCubeX/mihomo/blob/v1.19.36/listener/sing_tun/server_android.go

### 1.2 两条注入路线，选编程式（轻羽适配建议）

- **路线 A（YAML）**：配置写 `tun: {enable: true, file-descriptor: <fd>}`。字段真实存在（`tun.go:58`），但 fd 是每次 `establish()` 的动态值，写进配置文件意味着每次启动重写配置、热重载时 `Equal` 比较包含 `FileDescriptor`（`tun.go:222`）会触发 TUN 重建，且 fd 数字落盘无意义。**不推荐。**
- **路线 B（编程式，推荐）**：JNI 桥 `startTun(fd, ...)` 内部直接构造（伪代码，字段名均为上文实证）：

```go
listener, err := sing_tun.New(LC.Tun{
    Enable:         true,
    Stack:          C.TUNStack(stack), // system / gvisor / mixed
    MTU:            9000,              // 与 Kotlin setMtu(9000) 同值；传 0 亦默认 9000
    AutoRoute:      false,             // 免 Root 必须 false，见 §1.3
    StrictRoute:    false,             // 同上
    FileDescriptor: fd,                // detachFd() 的裸 Int
    Inet4Address:   []netip.Prefix{netip.MustParsePrefix("172.19.0.1/30")},
    Inet6Address:   []netip.Prefix{netip.MustParsePrefix("fdfe:dcba:9876::1/126")},
    DNSHijack:      []string{"any:53"},
}, tunnel)
```

同时 YAML 保持 `tun.enable: false`，否则 executor 会再建一个自有 TUN 与 fd 模式双开（与 RES-12/RES-13 结论一致）。`stopTun` 调 `listener.Close()`（`server.go:678`）并置空，幂等。

### 1.3 auto-route / mtu / strict-route 在免 Root 路线的取值（致命）

- **`auto-route: false`**：`server.go:344` 注释原文——`if options.AutoRoute || options.AutoDetectInterface { // don't start NetworkUpdateMonitor because netlink banned by google on Android14+`，即 auto-route 会启动依赖 netlink 的 NetworkUpdateMonitor，Android 14+ 被 Google 禁用。免 Root 路线的路由本来就由 `VpnService.Builder.addRoute()` 决定，sing-tun 只需消费 fd。`auto-detect-interface` 同理置 `false`（出站接口选择靠 `protect()`，见 RES-13）。
- **`strict-route: false`**：strict-route 是 auto-route 的附属强制规则（官方文档：Enforces strict routing rules when `auto-route` is enabled，Linux 上使不支持的网络 unreachable、全部连接进 TUN）。无 auto-route 时开启无意义且可能与 VpnService 路由打架。证据：https://wiki.metacubex.one/en/config/inbound/tun/
- **`mtu: 9000` 两侧同值**：Kotlin `Builder.setMtu(9000)` 与 Go `LC.Tun.MTU`（或传 0 用默认 9000，`server.go:192-195`）必须一致；不一致表现为大包黑洞 / 分片异常。FlClash 与 CMFA 两家均为 9000（RES-12 §1.4 实证）。
- **fd 所有权**：`establish()?.detachFd()` 后所有权归 native/Go，Kotlin 侧不得再 close、不用 dup；`establish()` 返回 null 必须显式报错，绝不把 0 / -1 传给 Go（`FileDescriptor == 0` 会被 mihomo 当作「自建 TUN」走 `server.go:152` 分支，静默变成另一条路线）。`setBlocking(false)` 非阻塞 fd 交 Go netpoller（RES-12 §1.4）。

### 1.4 联调判据

启动日志出现 `tun0(fd=<fd>)` 形态（`server.go:551-555`）且无 `get tun name failed for fd` Warn（`server.go:163`），即 fd 被正确接管；出现后者说明 fd 无效或接口名反查失败，先查 detachFd 时机与 fd 是否已被 close。

---

## 2. Root 两段式 TPROXY：Box for Root 实证与最小模板

### 2.1 Box 原文关键行（`box/scripts/box.iptables`，master 当日版）

| 环节 | 行号 | 实证内容 |
|---|---|---|
| 常量 | :11-13 | `fwmark="16777216/16777216"`（即 0x1000000）、`table="2024"`、`pref="100"` |
| 策略路由 | :382-390 | `start_tproxy()`：`ip rule add fwmark $fwmark table $table pref $pref` + `ip route add local default dev lo table $table`（IPv6 用 `ip -6` 同构） |
| 外部链 | :391-444 | mangle 表 `BOX_EXTERNAL` 挂 `PREROUTING`（:444）；`-i lo` 的 TCP/UDP 直接 `TPROXY --on-port $tproxy_port --tproxy-mark $fwmark`（:432-433），热点 AP 接口同构（:438-439）；内网网段与本机 IP 先 `RETURN`（:418-429，`LOCAL_IP_V4/V6` 链） |
| 本机链 | :445-448 | mangle 表 `BOX_LOCAL`，**第一条规则**：`-m owner --uid-owner $box_user --gid-owner $box_group -j RETURN`（核心进程豁免） |
| 本机只打标 | :462-463（DNS）、:481-482 / :493-494（全量） | `BOX_LOCAL` 对本机 TCP/UDP 只做 `MARK --set-xmark $fwmark`，不直接 TPROXY——这是「两段式」的第一段 |
| 挂载点 | :536-542 | `BOX_LOCAL` 挂 mangle `OUTPUT`；`DIVERT` 链 + `PREROUTING -p tcp -m socket -j DIVERT` 处理已建立的透明 socket 回包 |
| 回环兜底 | :553-556 | filter 表 `OUTPUT -d 127.0.0.1 -p tcp -m owner --uid-owner $box_user --gid-owner $box_group --dport $tproxy_port -j REJECT`（注释：blocks local access to tproxy-port to prevent traffic loopback） |
| 核心 uid 探测 | :139-148 | `probe_user_group()`：`pidof` 找核心 PID，`stat -c %U/%G /proc/$PID` 取 uid/gid，探不到回退 settings 里的 `box_user_group` |
| 清理 | :585-650 | `stop_tproxy()`：删 ip rule / route 并 `ip route flush table 2024`、摘 PREROUTING/OUTPUT 跳转、flush + 删除 BOX_EXTERNAL / BOX_LOCAL / DIVERT / LOCAL_IP 链、删 REJECT 兜底规则 |

证据：https://github.com/taamarin/box_for_magisk/blob/master/box/scripts/box.iptables ；模式说明（tproxy = TCP+UDP、`tproxy_port` 默认 9898）见 https://deepwiki.com/taamarin/box_for_magisk/4.2-network-rules-management （二手索引，已与原文行号交叉核对）。

两段式原理一句话：本机 App 流量在 OUTPUT 只被打上 fwmark，策略路由（pref 100，table 2024，`local default dev lo`）把它送回 lo 接口，再在 PREROUTING 被 `BOX_EXTERNAL -i lo` 的 TPROXY 规则交给核心的透明监听端口；核心自身流量在 BOX_LOCAL 第一条就 RETURN，永不打标，天然无环。TPROXY 目标与 `IP_TRANSPARENT` socket 的内核要求见 https://docs.kernel.org/6.4/networking/tproxy.html （需 `NETFILTER_XT_MATCH_SOCKET` + `NETFILTER_XT_TARGET_TPROXY`）。

### 2.2 轻羽最小模板（适配建议，变量需按轻羽守护进程实际值填充）

前置探测（Box 没有、轻羽必须自加，RES-12 已指出 Box 吞规则错误）：先探 `iptables -t mangle -j TPROXY -h` / 试加一条临时规则确认内核支持 TPROXY 与 owner match，任一步失败整组回滚并报错，禁止半套规则上线。Android 上不要假设 `nft` 命令存在，iptables 后端（legacy / nft）以设备实测为准；`iptables -w 100` 等锁（Box :26-29，Android 11+）。

```sh
# 变量：CORE_UID/CORE_GID=核心守护进程 uid/gid（probe_user_group 同法探测）
#       TPROXY_PORT=核心透明端口（如 9898）；FWMARK=16777216/16777216；TABLE=2024；PREF=100
# 对 IPv4 与 IPv6 各跑一遍（iptables/ip6tables、ip/ip -6），下以 IPv4 为例

# 0) 策略路由（第二段的回送通道）
ip rule add fwmark "$FWMARK" table "$TABLE" pref "$PREF"
ip route add local default dev lo table "$TABLE"

# 1) BOX_EXTERNAL：PREROUTING，只接 lo（本机打标回送）与热点接口
iptables -w 100 -t mangle -N BOX_EXTERNAL
iptables -w 100 -t mangle -A BOX_EXTERNAL -d 127.0.0.0/8 -j RETURN
# 内网网段逐条 RETURN（Box intranet 列表同理，按需增删）：
for net in 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 169.254.0.0/16 224.0.0.0/4 240.0.0.0/4; do
  iptables -w 100 -t mangle -A BOX_EXTERNAL -d "$net" -j RETURN
done
iptables -w 100 -t mangle -A BOX_EXTERNAL -p tcp -i lo -j TPROXY --on-port "$TPROXY_PORT" --tproxy-mark "$FWMARK"
iptables -w 100 -t mangle -A BOX_EXTERNAL -p udp -i lo -j TPROXY --on-port "$TPROXY_PORT" --tproxy-mark "$FWMARK"
iptables -w 100 -t mangle -I PREROUTING -j BOX_EXTERNAL

# 2) BOX_LOCAL：OUTPUT，本机流量只打标；第一条必须是核心豁免
iptables -w 100 -t mangle -N BOX_LOCAL
iptables -w 100 -t mangle -A BOX_LOCAL -m owner --uid-owner "$CORE_UID" --gid-owner "$CORE_GID" -j RETURN
for net in 127.0.0.0/8 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 169.254.0.0/16 224.0.0.0/4 240.0.0.0/4; do
  iptables -w 100 -t mangle -A BOX_LOCAL -d "$net" -j RETURN
done
# 分应用黑/白名单的 uid RETURN/MARK 规则插在这里，且必须在下面全量打标之前；
# 注意 Box 的教训（:485-487 注释）：豁免 App 的 RETURN 必须排在 DNS 劫持规则之前，
# 否则其 DNS 仍被劫持而 TCP/UDP 直连，造成不完整豁免
iptables -w 100 -t mangle -A BOX_LOCAL -p tcp -j MARK --set-xmark "$FWMARK"
iptables -w 100 -t mangle -A BOX_LOCAL -p udp -j MARK --set-xmark "$FWMARK"
iptables -w 100 -t mangle -I OUTPUT -j BOX_LOCAL

# 3) DIVERT：已建立透明 socket 的回包打标送回（TCP）
iptables -w 100 -t mangle -N DIVERT
iptables -w 100 -t mangle -A DIVERT -j MARK --set-xmark "$FWMARK"
iptables -w 100 -t mangle -A DIVERT -j ACCEPT
iptables -w 100 -t mangle -I PREROUTING -p tcp -m socket -j DIVERT

# 4) 回环兜底：核心进程禁止直连自己的 tproxy 端口
iptables -w 100 -A OUTPUT -d 127.0.0.1 -p tcp -m owner --uid-owner "$CORE_UID" --gid-owner "$CORE_GID" --dport "$TPROXY_PORT" -j REJECT
```

本机进程 UID 豁免要点：核心以 root 守护运行时 uid=0，此时 `--uid-owner 0` 会把所有 root 进程流量一并豁免（系统服务直连泄漏）；Box 靠独立 `box_user_group` 区分。轻羽适配建议：守护进程降权到专用 uid/gid（如 app uid 或自建）再套模板；若必须 root 运行，至少叠加 `--gid-owner` 专用组并在验收中实测 root 进程流量走向。白名单模式下 Box 额外打标 uid 0 与 1052（dns，:543-546 附近）——轻羽是否需要按 DNS 方案决定，不要无脑照抄。

### 2.3 清理脚本要点（逆序、幂等）

```sh
# 每条删除都容忍「不存在」（2>/dev/null），可重复执行；顺序与建立相反
iptables -w 100 -D OUTPUT -d 127.0.0.1 -p tcp -m owner --uid-owner "$CORE_UID" --gid-owner "$CORE_GID" --dport "$TPROXY_PORT" -j REJECT 2>/dev/null
iptables -w 100 -t mangle -D PREROUTING -p tcp -m socket -j DIVERT 2>/dev/null
iptables -w 100 -t mangle -D OUTPUT -j BOX_LOCAL 2>/dev/null
iptables -w 100 -t mangle -D PREROUTING -j BOX_EXTERNAL 2>/dev/null
for chain in DIVERT BOX_LOCAL BOX_EXTERNAL; do
  iptables -w 100 -t mangle -F "$chain" 2>/dev/null
  iptables -w 100 -t mangle -X "$chain" 2>/dev/null
done
ip rule del fwmark "$FWMARK" table "$TABLE" pref "$PREF" 2>/dev/null
ip route del local default dev lo table "$TABLE" 2>/dev/null
ip route flush table "$TABLE" 2>/dev/null
# IPv6 同构再跑一遍（ip6tables / ip -6）
```

验收判据：清理后 `iptables -t mangle -S` 无 BOX_*/DIVERT 残留、`ip rule` 无 pref 100、`ip route show table 2024` 为空；启停各跑两遍结果一致（幂等）。

---

## 3. Android 14/15/16 APEX Conscrypt CA：tmpfs + nsenter 最小模板

### 3.1 实证事实

- Android 14 起系统信任 CA 位于 `/apex/com.android.conscrypt/cacerts`，整个 `/apex` 不可变、remount 可写会失败；在自己 namespace 里往该路径挂 tmpfs，App 仍看到原数据——因为 `/apex` 是 PRIVATE propagation，App 各有独立 mount namespace。证据：https://httptoolkit.com/blog/android-14-install-system-ca-certificate/
- 可行路径（HTTP Toolkit 与 nccgroup 模块一致）：把合并后的证书集放进 tmpfs（挂在旧路径 `/system/etc/security/cacerts` 上），再用 `nsenter --mount=/proc/<pid>/ns/mnt` 进入 zygote 的 mount namespace bind 覆盖 APEX 路径，新启动 App 继承；已运行 App 需逐个 nsenter 同样 bind。证据：同上；https://github.com/nccgroup/ConscryptTrustUserCerts/commit/faadc1ebe775f924c891bb187ebee5425eb835bb
- 时机：post-fs-data 阶段 bind 不可靠（APEX 已挂载但未定型），应延迟到 service 阶段等 zygote 就绪后执行，并覆盖 APEX 路径、版本化 APEX 路径与 `/system/etc/security/cacerts` 三处（同一 tmpfs，一次同步三处生效）；zygote 在部分 ROM 进程名为 `main`，需按 cmdline 找。Trust-User-Certs 模块自述支持 Android 7–16（SDK 24–36）、已在 SDK 36 验证，KernelSU/Magisk/APatch 通用且不依赖 Zygisk。证据：https://git.digtvbg.com/ivangotoy/Trust-User-Certs/raw/branch/main/README.md （第三方自述，15/16 结论以此为据、未经本报告真机复核）
- 权限与标签：证书文件 `root:root 644`，SELinux 上下文 `u:object_r:system_file:s0`（nccgroup 模块 `set_perm_recursive /system/etc/security/cacerts root root 644 644 u:object_r:system_file:s0`）。证据同 nccgroup 提交。
- tmpfs 不持久，重启即失效，模块需每次开机在 service 阶段重跑——这同时是天然回滚。

### 3.2 最小模板（适配建议，service 阶段以 root 执行）

```sh
#!/system/bin/sh
# 前置：$CA_FILE 为待注入 CA，文件名须为 <subject_hash_old>.0 形态（如 a1b2c3d4.0）
APEX_CA=/apex/com.android.conscrypt/cacerts
SYS_CA=/system/etc/security/cacerts
TMP=/data/local/tmp/qingyu-ca-copy

# 1) 备份现行系统证书集（合并而非替换，避免系统 TLS 全断）
mkdir -p -m 700 "$TMP"
cp "$APEX_CA"/* "$TMP"/

# 2) tmpfs 挂旧路径，填合并集 + 新 CA，修权限与标签
mount -t tmpfs tmpfs "$SYS_CA"
cp "$TMP"/* "$SYS_CA"/
cp "$CA_FILE" "$SYS_CA"/
chown root:root "$SYS_CA"/*
chmod 644 "$SYS_CA"/*
chcon u:object_r:system_file:s0 "$SYS_CA" "$SYS_CA"/* 2>/dev/null

# 3) nsenter 进 zygote（新 App 继承）+ 已运行 App（逐个补挂）
for pid in $(pidof zygote) $(pidof zygote64); do
  nsenter --mount=/proc/$pid/ns/mnt -- /bin/mount --bind "$SYS_CA" "$APEX_CA"
done
# 已运行 App：遍历 /proc 找 app_process 派生进程，逐个同法 bind（失败逐个记录不中断）
# 另对自身 namespace 也 bind 一份，便于脚本内验证：
mount --bind "$SYS_CA" "$APEX_CA"

# 4) 验证：每个目标 namespace 里证书数 = 原数 + 1，且新 CA 文件可见
ls "$APEX_CA" | wc -l
grep -c "$APEX_CA" /proc/$(pidof zygote64)/mountinfo
```

注意：版本化 APEX 路径（如 `/apex/com.android.conscrypt@<版本>/cacerts`）在部分 ROM 上是 App 实际读取路径，模板上线前须在目标机 `grep conscrypt /proc/<app_pid>/mountinfo` 实测确认后补挂，本报告未核实具体版本后缀形态。`nsenter` / `mount` 二进制路径以设备为准（`/system/bin/nsenter`、`/bin/mount` 两种写法均见于上游模块），脚本应运行时探测并带 busybox 回退。

### 3.3 回滚办法

1. 逐 namespace 卸载：对 zygote 与每个补挂过的 App 执行 `nsenter --mount=/proc/<pid>/ns/mnt -- umount $APEX_CA`，自身 namespace 同样 `umount $APEX_CA`；
2. 卸 tmpfs：`umount $SYS_CA`，旧路径恢复原内容；
3. 验证：`ls $APEX_CA | wc -l` 回到注入前数量，mountinfo 无残留 bind；
4. 兜底：重启设备，tmpfs 与所有 bind 挂载天然消失（模块若设开机自动注入，需先禁用模块再重启）。

已运行 App 在回滚后、重启前可能仍持有旧证书集的内存缓存，验收时以新启动 App 为准。

---

## 4. 未核实事项

1. sing-tun（`github.com/metacubex/sing-tun`）内部对 `FileDescriptor` 的 dup / close 语义未读源码：`Listener.Close()` 是否恰好 close 一次 fd、fd 被 sing-tun dup 后原 fd 谁关，需 JNI-14 联调时以 `/proc/self/fd` 计数实测。
2. Box master 分支行号为 2026-12-28 当日版，上游更新后漂移；`tproxy_port` 默认 9898 为二手索引结论，未读 settings.ini 原文复核。
3. Android 15/16 APEX CA 结论引 Trust-User-Certs 第三方自述（SDK 36 已验证），未真机复核；版本化 APEX 路径形态未核实。
4. nftables 原生规则（`nft` 命令）在目标设备上的可用性未核实，模板按 iptables 给出；若设备 iptables 为 nft 后端，规则语义等价但计数器 / 链命名需实测。
5. 核心以 root（uid 0）运行 TPROXY 时系统 root 进程流量的实际走向未实测，§2.2 的降权建议待 Root 联调验证。
