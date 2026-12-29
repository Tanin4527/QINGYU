# Clash / mihomo Golden Fixtures

脱敏的 Clash/mihomo 配置黄金样本，供解析、订阅合并、策略组处理等
单测作为固定输入（golden fixtures）。由 76 号单 FIX-76 新增，
纯测试资源，不改动任何现有代码。

## 脱敏规则（硬性）

- 所有服务器域名均为 `*.example.com`，订阅 URL 均为
  `https://example.com/subscription/...` 占位地址。
- UUID 为 `00000000-0000-4000-8000-00000000000X` 假 UUID，
  密码统一为 `fake-pass`，用户名为 `fake-user`。
- 严禁把真实订阅地址、节点凭据、密钥、令牌、私有地址
  写进本目录任何文件；新增样本必须遵守同一规则。

## 样本清单

| 文件 | 覆盖点 |
| --- | --- |
| `01-proxy-providers.yaml` | `proxy-providers` 的 http / file 两种来源、health-check、override，组内 `use` 引用 |
| `02-filter-exclude-filter.yaml` | provider 与组上的 `filter` / `exclude-filter` / `exclude-type`、`include-all` / `include-all-providers`，信息类节点（剩余流量）应被排除 |
| `03-chinese-multi-subscription.yaml` | 纯中文节点名/策略组名/注释、三个订阅（多 proxy-providers）合并、中文未知顶层键应被忽略 |
| `04-nested-proxy-groups.yaml` | 嵌套策略组三层：总选择 → 地区组 → url-test/fallback/load-balance 子组 → 具体节点 |
| `05-special-char-node-names.yaml` | 特殊字符节点名：emoji、括号、双/单引号、竖线、井号、冒号+空格、逗号、花括号、前后空格、百分号；组内引用须按原文精确匹配 |
| `06-syntax-error.yaml.broken` | 故意写坏的语法错误样本，**预期解析失败**（见下） |

## 关于 06 号坏样本的后缀

`06-syntax-error.yaml.broken` 是故意写坏的 YAML（未闭合引号、
tab/空格混排缩进、未闭合 flow 集合、非法行），用于验证解析器
的报错路径：应明确报错/拒绝导入，绝不静默吞掉或半解析。

它故意不以 `.yaml` 结尾：`tools/sanity_check.py` 会解析仓库内
全部 `*.yaml`/`*.yml`，坏样本若用 `.yaml` 后缀会让 sanity 与
CI 必然变红。测试代码请按文本资源路径
`/fixtures/clash/06-syntax-error.yaml.broken` 读取，并断言解析抛错。
请勿"修复"该文件里的错误。

## 使用方式

单测中通过 classpath 资源读取，例如：

```kotlin
val text = checkNotNull(
    javaClass.getResourceAsStream("/fixtures/clash/01-proxy-providers.yaml")
).bufferedReader().readText()
```

样本只保证结构与字段覆盖真实订阅的常见形态，不保证可直接
拿去连接（服务器与凭据均为假数据）。
