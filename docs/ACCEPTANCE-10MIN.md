# 轻羽真机 10 分钟验收清单

> 适用版本：0.3.7 起。本文由 ROUND3 §5 精编，给维护者和真机测试者照着跑；它不是功能已实现的证明。每一项都要记录机型、Android 版本、Root 管理器与版本、mihomo 内核版本、轻羽版本和结果；没跑的项目写「未验证」，不要用编译或单测通过代替真机结论。

## 怎么用这张清单

- **10 分钟主线**：第 1 节约 4 分钟、第 2 节约 3 分钟、第 3 节约 3 分钟。第 4 节是抽检，第 5 节只在 0.5.0 / QuickJS 开启时跑，第 6 节是发版门禁汇总。
- **合并前预期**：标有「05 / 06 / 07 / 08 / 09 合并前预期不通过」的项目，在对应工位合入 `main` 前失败属于预期；合入并重新打包后必须复测，不能直接勾选通过。
- **占位与脱敏**：示例节点、订阅和凭据一律使用 `example.com` 与占位值。控制器 secret、真实订阅、节点密码、中继地址和设备令牌不得写入截图、日志、Issue 或 PR。
- **失败记录**：记录失败步骤 ID、期望、实际、DiagLog / `/logs` 的脱敏关键字。不要贴完整配置或完整请求头。

## 0. 准备（不计入 10 分钟）

| ID | 步骤 | 命令 / 操作 | 通过标准 | 对应 ID / 备注 |
| --- | --- | --- | --- | --- |
| QA-00-01 | 记录环境 | 记录机型、Android、Root / 免 Root、Root 管理器、轻羽版本、mihomo 版本 | 六项齐全；后续每项能追溯到同一构建 | QA-10 |
| QA-00-02 | 准备 Termux | 安装 Termux；需要 `jq` 时先装好，或改看原始 JSON | 能在本机执行 `curl`；无外网依赖也能完成控制器自检 | ROUND3 §5 |
| QA-00-03 | 读取控制器 secret（Root） | `S=$(su -c cat /data/data/cc.tanin.qingyu/files/mihomo/controller.secret)` | 变量已设置但不回显、不截图；测完执行 `unset S` | 安全红线 |
| QA-00-04 | 读取控制器 secret（免 Root） | 用轻羽「导出诊断」仅显示一次，或 debug 包用 `run-as cc.tanin.qingyu` 读取 | 只在本机使用；不复制到聊天、日志或云端 | 安全红线 |
| QA-00-05 | 设置控制器命令前缀 | `C="curl -s -H \"Authorization: Bearer $S\" http://127.0.0.1:9090"` | 后续可用 `$C/version` 一类命令；shell 历史不含真实 secret 的展开值 | ROUND3 §5 |
| QA-00-06 | 准备占位节点 | 至少准备 VLESS / VMess、Trojan 或 Hysteria2、TUIC、AnyTLS、XHTTP、gRPC 中本次要验的节点 | 名称可识别；文档与截图中只出现 `example.com` 占位域名 | P-01 / P-02 / S-02 |

## 1. 协议连通性（约 4 分钟）

| ID | 步骤 | 命令 / 操作 | 通过标准 | 对应 ID / 备注 |
| --- | --- | --- | --- | --- |
| QA-P-01 | 内核存活 | `$C/version` | 返回 JSON，含 `meta: true` 与预期 mihomo 版本；无连接拒绝或超时 | ROUND3 §5.1-1 |
| QA-P-02 | 无认证被拒 | `curl -i http://127.0.0.1:9090/version` | HTTP 401；不返回版本或配置内容 | ROUND3 §5.1-2；安全门禁 |
| QA-P-03 | 节点类型 | `$C/proxies` 后查看目标节点 `type` | Reality 显示 `Vless`、Hysteria2 显示 `Hysteria2`、TUIC 显示 `Tuic`、AnyTLS 显示 `AnyTls`、XHTTP 显示 `Vless`；无「解析失败」日志 | P-01 / P-02；08 合并前 XHTTP、Hysteria v1 相关项预期不通过 |
| QA-P-04 | 单节点实测 | `$C/proxies/<URL 编码节点名>/delay?url=https://example.com/&timeout=5000` | 返回数值型 `delay`；失败时能在 `/logs` 或 DiagLog 找到可读原因 | ROUND3 §5.1-4 |
| QA-P-05 | 失败关键字对照 | 查看 `/logs` 或 DiagLog | `REALITY:` 指向 SNI / 公钥，`tls:` 指向 TLS 字段，`i/o timeout` 指向端口 / 防火墙，`invalid user` 指向 UUID / 密码；日志不含真实凭据 | S-02 / P-01 |
| QA-P-06 | 真实流量走对节点 | 浏览器打开 `https://example.com/` 后执行 `$C/connections` | 目标连接的 `chains` 含所选节点，`rule` 与预期规则一致 | ROUND3 §5.1-5 |
| QA-P-07 | Reality SNI 专项 | 同一组 `pbk/sid/sni/flow` 先原样连接，再把 SNI 改错一位连接 | 原样成功、改错失败，证明 SNI 真正在用；恢复后再次成功 | S-02；06 合并前预期不通过 |
| QA-P-08 | Hysteria2 端口跳跃 | `ports` 节点观察目标端口变化；`up/down` 留空与填写声明值各测一次 | 留空可正常连接；填写后速度与声明量级相符且不打爆本地 Wi-Fi | ROUND3 §5.1-7 |
| QA-P-09 | TUIC / XHTTP / gRPC 往返 | 分别导入 `tuic://`、`vless://…type=xhttp…`、`vless://…type=grpc&serviceName=…`，再导入同一节点的 Clash YAML | 两种入口都出现在 `/proxies` 且 delay 成功；YAML 往返后 `network` 不变回 `tcp` | P-01 / P-02；07 合并前 TUIC/gRPC 预期不通过，08 合并前 XHTTP 预期不通过 |
| QA-P-10 | 导出 YAML 肉眼检查 | 打开轻羽「YAML 预览」逐项看 | VMess / VLESS 是 `servername:` 不是 `sni:`；Trojan / Hysteria2 / AnyTLS 是 `sni:`；gRPC 有 `grpc-service-name:`；AnyTLS 无 `reality-opts:`；`ipv6` 与界面 IP 模式一致；有 `external-controller-cors` | S-02 / P-02；06 合并前 servername/CORS/ipv6 预期不通过，08 合并前 AnyTLS 预期不通过 |

## 2. DNS / Fake-IP / IPv6（约 3 分钟）

| ID | 步骤 | 命令 / 操作 | 通过标准 | 对应 ID / 备注 |
| --- | --- | --- | --- | --- |
| QA-D-01 | 私人 DNS 关闭 | 系统设置 → 网络 → 私人 DNS；或 `adb shell settings get global private_dns_mode` | 结果为关闭 / `off`；非 `off` 时轻羽诊断给出黄色提示 | R2 R-14 |
| QA-D-02 | DNS 泄露 | 浏览器走代理打开 `https://dnsleaktest.com` Extended test 与 `https://browserleaks.com/dns` | 解析器只出现节点侧 DNS 或已配置 DoH，不出现运营商 DNS | ROUND3 §5.2-2 |
| QA-D-03 | 内核侧 DNS 自检 | `$C/dns/query?name=example.com&type=A`，再看 `$C/configs` | 返回 `Answer`；`ipv6` 与 `dns` 生效值和界面设置一致 | S-02 |
| QA-D-04 | Fake-IP 过滤 | 连需要 captive portal 的 Wi-Fi，或经本机代理访问 `http://captive.apple.com`，再看 `$C/connections` | 门户页能弹出；该域名真实解析而非落入 Fake-IP 段；`fake-ip-filter` 生效 | S-02；06 合并前预期不通过 |
| QA-D-05 | 推送与局域网服务 | 微信发消息、系统推送、投屏、米家设备各试一次 | 均正常；异常时能从 sniffer `skip-domain` 命中情况定位，不靠关代理掩盖 | 待维护者；ROUND3 §5.2-5 |
| QA-D-06 | IPv6 泄露与 IP 模式 | 打开 `https://test-ipv6.com`、`https://ipv6-test.com`；查看 `$C/configs`，Root 时再看 `adb shell ip -6 addr show tun0` | 「仅 IPv4」时无 IPv6 泄露且 `ipv6: false`；「双栈」时 IPv6 正常且 `ipv6: true` | S-02；06 合并前预期不通过 |

## 3. 安全门禁（约 3 分钟，每次发版前必过）

| ID | 步骤 | 命令 / 操作 | 通过标准 | 对应 ID / 备注 |
| --- | --- | --- | --- | --- |
| QA-S-01 | 深链关闭确认 | `adb shell am start -a android.intent.action.VIEW -d "qingyu://off"` | 先弹确认框；未确认不断网，取消有 DiagLog 记录 | H-02 / H-03；02 合并前预期不通过 |
| QA-S-02 | 深链导入确认 | `adb shell am start -a android.intent.action.VIEW -d "qingyu://import?url=https://example.com/a.yaml"` | 先弹确认框并显示脱敏摘要；未确认不导入、不改状态 | H-02 / H-03；02 合并前预期不通过 |
| QA-S-03 | 控制器 CORS 预检 | `curl -i -X OPTIONS http://127.0.0.1:9090/proxies -H "Origin: https://evil.example" -H "Access-Control-Request-Method: PUT" -H "Access-Control-Request-Headers: authorization"` | 响应不含 `Access-Control-Allow-Origin: *`，不含 `Access-Control-Allow-Private-Network: true` | S-02；06 合并前预期不通过 |
| QA-S-04 | 7890 无认证 | `curl -i -x http://127.0.0.1:7890 http://example.com`；开启 LAN 时从另一台设备复测 | 无 `Proxy-Authorization` 时返回 407；LAN 侧同样 407 | H-14 / 维护者；未落地前标未验证 |
| QA-S-05 | 自定义 YAML 托管键剥离 | 导入含 `listeners` 与 `external-doh-server` 的占位 YAML 后启动，再访问对应端口 | DiagLog 提示已剥离；新增监听端口不通；控制器接口不能免密访问 | S-03；09 合并前预期不通过 |
| QA-S-06 | 组件导出清单 | `adb shell dumpsys package cc.tanin.qingyu` 后核对 exported 组件，或用 `apkanalyzer manifest print` | 只有预期入口组件 `exported=true`；VpnService、RemoteService、FileProvider 为 `exported=false`；存在 `dataExtractionRules` | ROUND3 §5.3-5 |
| QA-S-07 | 备份不带敏感数据 | 新机数据迁移或检查备份规则；必要时用 `adb shell bmgr backupnow cc.tanin.qingyu` | 备份不携带 DataStore 中的设备令牌、订阅与节点密码 | ROUND3 §5.3-6 |
| QA-S-08 | 更新与热更内核校验 | 把自定义镜像指向返回改过 APK / 改过 `.gz` 的本地测试服务器，走更新或热更流程 | 在校验步骤失败并拒绝安装 / 启动；原内核与原 App 保持可用 | S-01；05 合并前预期不通过 |
| QA-S-09 | 守护进程凭据不外露 | Root 下短时观察 `adb shell su -c "ps -A -o PID,ARGS"` 中轻羽相关进程 | 命令行不出现 Bearer 明文、设备令牌或真实中继地址 | 维护者 |
| QA-S-10 | MITM 未开启确认 | 未开启 MITM 时检查系统 CA 与监听端口；开启相关开关后重复检查 | 无自签 CA 被静默装入系统库，无未说明的 `0.0.0.0` 监听；未实现能力在 UI 中明确标注 | ROUND3 §5.3-9；0.5.0 单独验收 |

## 4. 电量 / 内存 / 流畅度抽检

> 本节的 30 分钟项目不计入 10 分钟主线。发版前至少做 QA-M-01 与 QA-M-02；完整续航结果单独记录。

| ID | 步骤 | 命令 / 操作 | 通过标准 | 对应 ID / 备注 |
| --- | --- | --- | --- | --- |
| QA-M-01 | 内存峰值 | 连接后刷 2 分钟视频并打开 10 个 App；重复执行 `$C/memory`，再看 `adb shell dumpsys meminfo cc.tanin.qingyu` | mihomo `inuse` 稳定在 `GOMEMLIMIT` 内且不持续爬升；App PSS 息屏后不持续增长 | ROUND3 §5.4-1 |
| QA-M-02 | 息屏轮询 | 息屏 5 分钟后看 `adb shell dumpsys cpuinfo` 中轻羽占比与日志间隔 | 息屏期间不再每 2 秒唤醒一次；CPU 占比小于 2% | H-10 / 维护者 |
| QA-M-03 | 30 分钟续航 | `adb shell dumpsys batterystats --reset` 后息屏挂 VPN 30 分钟，再查看轻羽 wakeups、CPU time 与 radio active | 30 分钟耗电不高于 1.5%；不在 top wakeups 中异常靠前 | H-10 / 维护者 |
| QA-M-04 | 远程心跳 | 在中继端观察心跳时间戳，并切换 Wi-Fi / 蜂窝 | 亮屏约 10 秒、息屏至少 30 秒；网络切换后 3 秒内恢复一次心跳；记录中不含令牌 | ROUND3 §5.4-4 |
| QA-M-05 | Compose 流畅度 | 切换 5 个 Tab、滚动 100 个节点与连接页；看 `adb shell dumpsys gfxinfo cc.tanin.qingyu` | 掉帧小于 5%；切 Tab 无明显重绘尖刺；测速时列表不乱跳 | R2 C-14 / C-15 |
| QA-M-06 | 规则集加载 | 打开含 10 万行规则的规则集，记录 `/version` 就绪耗时与 `/memory` 增量 | `.mrs` 加载小于 1 秒、内存增量小于 10 MiB；YAML classical 只作基线对照 | 0.5.0 / 维护者 |

## 5. QuickJS 沙箱（0.5.0 起，未开启时整节标未验证）

| ID | 用例 | 命令 / 操作 | 通过标准 | 对应 ID / 备注 |
| --- | --- | --- | --- | --- |
| QA-J-01 | 死循环终止 | 运行 `while(true){}` | 在配置的超时内终止，主线程不卡，runtime 可恢复 | ROUND3 §5.5 |
| QA-J-02 | 内存与栈上限 | 运行大数组分配与深递归用例 | 触发内存或栈错误；runtime 被销毁，下一次脚本正常 | ROUND3 §5.5 |
| QA-J-03 | 危险全局不可用 | 检查 `typeof fetch`、`require`、`setTimeout`、`eval` | 全部为 `undefined` 或被明确禁用 | ROUND3 §5.5 |
| QA-J-04 | 持久存储隔离 | 同一脚本写入后读回，再换脚本 hash 读取 | 同脚本返回原值；不同脚本读不到 | ROUND3 §5.5 |
| QA-J-05 | HTTP 客户端 | `$httpClient.get({url:"https://example.com"}, cb)` | 回调收到状态与正文；超时可配置且按时返回 | ROUND3 §5.5 |
| QA-J-06 | 无 MITM 时的请求脚本 | 在未开启 MITM 时运行 `http-request` 脚本 | UI 或日志明确提示需开启 MITM / 已跳过，不假装执行 | 0.5.0 |

## 6. 版本门禁

| 版本 | 必须通过 | 未通过时处理 |
| --- | --- | --- |
| 0.3.7 热修 | QA-S-01 至 QA-S-08、QA-P-01、QA-P-02、QA-P-04、QA-P-10、QA-D-02、QA-D-06 | 安全项任一失败不发版；先修复或回滚对应改动 |
| 0.4.0 主线 | 第 1 节全部、第 2 节全部、QA-M-01、QA-M-02、QA-M-03 | 协议、DNS 或续航任一主线失败不转正式版 |
| 0.5.0 MITM / 脚本 / `.mrs` | 0.4.0 全部、第 5 节全部、QA-M-06，并单独验收 CA 安装、关闭卸载与私钥存储 | MITM 或沙箱任一失败时关闭入口，不以文案掩盖未实现状态 |

### 合并顺序提醒

- 06（S-02）与 07（P-01）合入后，QA-P-07、QA-P-09 的 TUIC/gRPC 部分、QA-P-10、QA-D-04、QA-D-06、QA-S-03 才可按目标行为验收。
- 08（P-02）合入后，QA-P-03、QA-P-09 的 XHTTP 部分、QA-P-10 的 AnyTLS 部分才可按目标行为验收；`CrossProtocolRegressionTest` 也应在 rebase `origin/main` 后转绿。
- 05（S-01）合入后验收 QA-S-08；09（S-03）合入后验收 QA-S-05。对应工位未合入时，记录「预期不通过」而不是删除用例。

## 附录：一屏复制版 Termux 自检

> 先按 QA-00-03 或 QA-00-04 设置 `S`，再执行下面命令。输出只保留状态与脱敏关键字；不要把含 secret 的命令或完整配置贴到 Issue / PR。

```bash
C="curl -s -H \"Authorization: Bearer $S\" http://127.0.0.1:9090"
$C/version
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:9090/version
$C/proxies
$C/connections
$C/configs
$C/dns/query?name=example.com&type=A
$C/memory
curl -s -i -X OPTIONS http://127.0.0.1:9090/proxies -H "Origin: https://evil.example" -H "Access-Control-Request-Method: PUT" -H "Access-Control-Request-Headers: authorization"
curl -s -o /dev/null -w '%{http_code}\n' -x http://127.0.0.1:7890 http://example.com
unset S C
```
