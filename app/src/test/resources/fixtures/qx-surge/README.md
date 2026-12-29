# Surge / Quantumult X / .lpx / .sgmodule Golden Fixtures（FIX-78）

纯新增的脱敏样本，供后续导入器与 `LossReport` 回归使用：验证规则、节点子集
能被正确识别，且 `[Script]` / `[MITM]` 等私有段在无法无损转换时被记入
`LossReport`，而不是静默丢失。本目录不改动任何现有代码。

## 脱敏约定

- 所有主机名均为 `*.example.com` / `*.example.invalid`，IP 仅用文档保留段
  （`192.0.2.0/24`、`198.51.100.0/24`、`203.0.113.0/24`）。
- 密码均为 `fake-password` 等假值，UUID 为全零式假 UUID
  （`11111111-2222-3333-4444-555555555555`）。
- 脚本 / 规则集 / 订阅 URL 均为 `example.com` 占位地址，不指向真实服务。
- 不含真实订阅地址、密钥、令牌、私网敏感配置或个人数据。

## 样本清单

| 文件 | 格式 | 覆盖点 |
| --- | --- | --- |
| `surge-basic.conf` | Surge 完整配置 | `[General]`、`[Proxy]` 节点子集（SS / Trojan / VMess / Hysteria2）、`[Proxy Group]`、`[Rule]`（含 `FINAL`）、`[Host]`、`[URL Rewrite]`、`[Script]`、`[MITM]` |
| `quantumultx-basic.conf` | Quantumult X 完整配置 | `[general]`、`[dns]`、`[policy]`、`[server_local]` 节点子集（SS / VMess / Trojan / VLESS）、`[filter_local]`、`[rewrite_local]`、`[mitm]` |
| `loon-plugin.lpx` | Loon 插件 `.lpx` | `#!name` / `#!desc` / `#!arguments` 元信息、`[Rule]`、`[Host]`、`[Rewrite]`、`[Script]`、`[MITM]` |
| `surge-module.sgmodule` | Surge 模块 `.sgmodule` | `#!name` / `#!arguments` 元信息、`[Rule]`、`[Host]`、`[Map Local]`、`[URL Rewrite]`、`[Header Rewrite]`、`[Script]`、`[MITM]` |
| `private-sections-loss.conf` | Surge 私有段专项 | `[Panel]`、`[Script]`（cron / http-request / http-response）、`[Map Local]`、`[Header Rewrite]`、`[Body Rewrite]`、`[MITM]`、不支持的节点协议（Snell / WireGuard）与规则类型（`PROCESS-NAME` / `USER-AGENT` / `URL-REGEX` / `SCRIPT`），专供断言 `LossReport` 不静默丢失 |
| `qx-server-lines.txt` | QX 裸节点行 | 无段头的 `shadowsocks=` / `vmess=` / `trojan=` / `vless=` / `hysteria2=` 节点行子集，含一行不支持的 `http=` 边界行 |

## 使用说明（后续测试）

- 样本按文件名后缀区分格式（`.conf` / `.lpx` / `.sgmodule` / `.txt`），
  测试读取时应把文件名作为格式提示传入。
- `private-sections-loss.conf` 中的私有段与不支持条目是**故意**写入的：
  转换到 mihomo / sing-box 时应逐项出现在 `LossReport` 中，
  断言时不要期望它们被无损保留，也不要期望它们被静默吞掉。
- 新增样本时继续遵守上面的脱敏约定；不要把真实配置粘贴进来再脱敏，
  应直接用占位值手写。
