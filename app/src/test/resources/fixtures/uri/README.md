# 分享 URI / Base64 混合样本（FIX-79）

纯新增测试样本，专供后续 `UriImporter` 与 `LossReport` 回归使用。
本目录不含任何解析代码；样本的期望结果写在本文件，断言由后续工位补。

## 脱敏约定

- 所有主机均为 `*.example.com`（IPv6 样本用文档前缀 `2001:db8::1`）；
- 所有凭据均为假值：口令形如 `fake-*-password`，UUID 为
  `11111111-…` / `22222222-…` / `33333333-…` 占位；
- VLESS Reality 的 `pbk` 是 32 字节假公钥的 base64url（解码即
  `fake-reality-public-key-00000001`），`sid` 为 `0123abcd`；
- 严禁把真实订阅地址、真实节点或真实凭据加进本目录。

## 文件清单与期望

| 文件 | 内容 | 期望 |
| --- | --- | --- |
| `valid-main.txt` | 9 行：SS / SSR / VMess / VLESS+Reality / Trojan / Hy2 / TUIC / SOCKS5 / HTTP 各 1 | 9 个节点全部解析成功，无 blocking loss |
| `valid-variants.txt` | 16 行变体（见下） | 16 个节点全部解析成功；未知 query 参数一行允许产生 INFO/APPROXIMATED loss |
| `base64-list.txt` | 标准 Base64（带 `=` 填充、单行），解码为 SS / VMess / Trojan / Hy2 共 4 行 | 4 个节点 |
| `base64-list-urlsafe-nopadding.txt` | URL-safe Base64 且无 `=` 填充，解码为 SSR / VLESS+Reality / TUIC / SOCKS5 / HTTP 共 5 行 | 5 个节点 |
| `base64-list-wrapped.txt` | 标准 Base64 按 64 列折行，解码即 `valid-main.txt` 的 9 行 | 9 个节点（验证折行拼接） |
| `base64-with-invalid-lines.txt` | Base64 解码为 5 行：有效 SS、坏 UUID 的 VLESS、空行、有效 Trojan、未知 scheme | 2 个节点 + 2 条拒绝/loss 记录，空行静默跳过 |
| `mixed-plain.txt` | 明文混合 10 行（见下） | 见下 |
| `mixed-crlf.txt` | CRLF 换行：有效 SS、有效 Trojan、非 URI 文本、有效 Hy2 | 3 个节点 + 1 条拒绝/loss，`\r` 不得污染节点名 |
| `invalid.txt` | 31 行非法/缺字段样本（逐行见下） | 每行都必须被拒绝或产生 blocking loss，不得静默生成节点、不得抛异常中断整批 |

样本 `.txt` 内不写注释（`mixed-plain.txt` 的注释行本身是样本），
一行一个 URI，UTF-8，末尾带换行（`mixed-crlf.txt` 为 CRLF）。

## valid-variants.txt 逐行

1. SS 旧式整段 Base64（`method:password@host:port` 整体编码）
2. SS SIP002 + `plugin=obfs-local;…`（plugin 值百分号编码）
3. SS + `plugin=v2ray-plugin;…`（plugin 值含裸 `;`）
4. SS IPv6 字面量主机 `[2001:db8::1]:8388`
5. VMess TCP 无 TLS（`net=tcp`，无 host/path/sni）
6. VMess gRPC + TLS（`path` 为 serviceName）
7. VLESS WS + TLS（`host` / `path`）
8. VLESS gRPC + TLS（`serviceName`、`fp=firefox`、`allowInsecure=1`）
9. VLESS Reality + 百分号编码的中文节点名
10. VLESS 带未知 query 参数 `unknownParam`（节点有效，参数应进 LossReport 而非静默丢弃）
11. Trojan WS + TLS
12. `hy2://` 别名 scheme + `insecure=1`
13. TUIC 仅口令 userinfo（无 UUID）
14. `socks://` 别名 scheme、无认证
15. `https://` 代理带认证（scheme 暗示 TLS）
16. `http://` 无认证

## mixed-plain.txt 逐行期望

1. 有效 SS → 节点
2. 空行 → 静默跳过
3. 前后带空格的有效 Trojan → trim 后节点
4. 与第 1 行完全重复的 SS → 去重或保留均可，但行为必须有断言锁定
5. `#` 注释行 → 跳过（不算节点、不算错误）
6. 坏 UUID 的 VLESS → 拒绝/loss
7. 有效 Hy2 → 节点
8. 机场提示假节点（URI 形态合法、节点名为「剩余流量：100GB」）→ 应被假节点过滤并留 loss 记录
9. 未知 scheme → 拒绝/loss
10. 有效 SOCKS5 → 节点

## invalid.txt 逐行（全部应拒绝或 blocking loss）

| 行 | 情形 |
| --- | --- |
| 1 | `ss://` 空主体 |
| 2 | SS userinfo 不是 Base64 |
| 3 | SS 缺口令（`method:`） |
| 4 | SS 缺加密方式（`:password`） |
| 5 | SS 缺端口 |
| 6 | SSR 主体不是 Base64 |
| 7 | SSR 解码后缺字段（只有 host:port:protocol） |
| 8 | VMess 主体不是 Base64 |
| 9 | VMess Base64 解码后不是 JSON |
| 10 | VMess JSON 缺 `id` |
| 11 | VMess JSON 缺 `add` |
| 12 | VMess `port` 非数字 |
| 13 | VMess `port` 超范围（99999） |
| 14 | VLESS 缺 UUID |
| 15 | VLESS UUID 格式非法 |
| 16 | VLESS Reality 缺 `pbk` |
| 17 | VLESS Reality `pbk` 过短 |
| 18 | VLESS 端口为 0 |
| 19 | VLESS 端口超范围（99999） |
| 20 | VLESS 端口非数字 |
| 21 | Trojan 缺口令 |
| 22 | Trojan 缺主机 |
| 23 | Hy2 缺认证 |
| 24 | Hy2 `obfs=salamander` 但缺 `obfs-password` |
| 25 | TUIC UUID 格式非法（`uuid:password` 形态但 UUID 不合法） |
| 26 | SOCKS5 缺端口 |
| 27 | SOCKS5 端口非数字 |
| 28 | HTTP 缺主机 |
| 29 | 未知 scheme |
| 30 | 纯文本，非 URI |
| 31 | 缺 scheme（`://…`） |

注：第 24 行在部分实现里可能降级为「无 obfs 导入 + loss」，
后续工位二选一并用断言锁定，不得静默当作完整节点。

## 维护说明

- 改样本时同步改本文件的行数与逐行期望；Base64 样本由明文行
  以 UTF-8 编码后整体 Base64 生成，改明文必须重新生成对应
  `base64-*.txt`，并核对解码行数与上表一致。
- 新增协议样本优先加进 `valid-variants.txt` 末尾并在此登记，
  避免打乱既有行号引用。
