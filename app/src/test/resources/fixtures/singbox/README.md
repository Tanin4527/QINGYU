# sing-box JSON Golden Fixtures（FIX-77）

本目录为后续 sing-box 配置适配（adapter / LossReport）准备 5 份脱敏
样本，均为独立 `.json` 文件，可直接作为 JVM 单测的 test resources 读取。

## 脱敏与使用约定

- 全部域名使用 `example.com` / `example.invalid`，IP 使用文档保留段
  （`192.0.2.0/24`、`198.51.100.0/24`、`203.0.113.0/24`）、回环或私网段。
- UUID、密码、公钥、short_id 等均为明显的 example 占位值，禁止替换为
  真实订阅、真实节点或任何真实凭证后提交。
- 5 份样本均为合法 JSON；第 5 份含适配层预计不支持的字段（语义层面
  不支持，JSON 本身合法），用于验证 LossReport 必须逐项上报、不得静默丢弃。
- 字段形态按 sing-box 较新版本（新式 DNS server `type` 写法、route
  `action` 写法）编写；旧式 `address` DNS、`block`/`dns` outbound 等
  已弃用形态不在样本内，如需覆盖应另加样本并标注版本。

## 覆盖矩阵

| 样本 | 覆盖点 |
| --- | --- |
| `01-minimal-direct.json` | 最小配置：log、DNS（udp/https）、mixed 入站、direct、route final。适配层应无损往返 |
| `02-mainstream-outbounds.json` | selector/urltest 组、Shadowsocks 2022、VMess+WS+TLS、VLESS+Reality+Vision、Trojan、Hysteria2、TUIC |
| `03-dns-and-route-rules.json` | DNS servers（udp/https/tls）、DNS rules（domain / domain_suffix / domain_keyword / rule_set / query_type）、route rules（sniff / hijack-dns / rule_set 远程与本地 / 进程 / 端口 / 私网 / reject） |
| `04-tun-inbound.json` | TUN 入站、auto_route、strict_route、default_domain_resolver、cache_file、clash_api |
| `05-unsupported-lossreport.json` | 不支持字段探针：endpoints、services、plugin、httpupgrade、brutal、fakeip、平台字段、未知顶层字段（见下表） |

## 05-unsupported-lossreport.json 预期 LossReport

适配层导入该样本时，下表每一行都应产生一条 LossReport 记录
（`core/adapter/LossReport.kt` 的 `LossItem`），不得静默丢弃；
severity 为预期分级（`UNSUPPORTED` / `DROPPED` / `APPROXIMATED`）。
若某项后续已支持，应同步更新本表并在测试中改为断言无损。

| 字段路径 | 预期 severity | 不支持原因 |
| --- | --- | --- |
| `endpoints[]`（wireguard / tailscale） | `UNSUPPORTED` | IR 无 endpoint 概念 |
| `services[]`（derp） | `UNSUPPORTED` | IR 无 service 概念 |
| `dns.servers[]` 中 `type: "fakeip"` | `DROPPED` | fakeip 地址池语义无法映射 |
| `dns.client_subnet` | `DROPPED` | ECS 子网提示无对应字段 |
| `inbounds[].platform.http_proxy` | `DROPPED` | 平台专属字段 |
| `outbounds[]` shadowsocks `plugin` / `plugin_opts` | `UNSUPPORTED` | plugin 形态未建模 |
| `outbounds[]` vmess `transport.type: "httpupgrade"` | `UNSUPPORTED` | transport 类型未建模 |
| `outbounds[]` hysteria2 `up_mbps` / `down_mbps`（brutal） | `APPROXIMATED` | 节点可用，brutal 拥塞参数无对应字段 |
| `outbounds[].multiplex`（含 brutal） | `APPROXIMATED` | 节点可用，multiplex 未建模 |
| `route.rules[].process_path_regex` | `DROPPED` | 进程路径正则无对应规则类型 |
| `route.rules[].wifi_ssid` | `DROPPED` | Wi-Fi 条件无对应规则类型 |
| `experimental.clash_api.external_ui` | `DROPPED` | 外部 UI 下载语义不迁移 |
| `x-qingyu-unknown-example-field` | `DROPPED` | 未知顶层字段，必须上报而非忽略 |
