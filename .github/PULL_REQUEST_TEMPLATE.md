## 做了什么

- 关联任务：`H-xx` / `C-xx` / `U-xx`（见 [`TASK-BOARD.md`](../docs/TASK-BOARD.md)）
- 变更摘要（至少说清「改了什么、为什么、影响了谁」）：
- 涉及文件（与 `docs/TASK-BOARD.md` 的 `Files Touched` 是否一致；不一致请说明）：

## 验证

- [ ] `python3 tools/sanity_check.py` 通过（贴最后一行输出）
- [ ] `gradle :app:compileDebugKotlin` 通过
- [ ] `gradle :app:testDebugUnitTest` 通过（新增 / 更新的单测：）
- [ ] 未运行的验证项与原因（例如缺 Android SDK）：

## 真机 / 验证边界（诚实规则）

- [ ] 仅「已编译 / 单测通过」，**未**在真机验证
- [ ] 已在真机验证：
  - 机型 / Android 版本 / Root 管理器与版本 / mihomo 内核版本：
  - 验证步骤与结果：
- UI 文案 / 日志 / 版本说明是否如实反映「未实现 / 未验证」的部分：是 / 否（说明）

## 风险与回滚

- 已知风险 / 副作用：
- 回滚方式：
- 需要维护者跟进的改动（workflow、版本号 bump、sanity 断言、签名 / 构建配置等）：

## 安全红线自查

- [ ] 没有提交任何令牌 / 密钥、真实订阅 URL 或节点凭据、私有中继地址、私钥，以及除公开 debug 证书（`keystore/qingyu-debug.p12`）外的 keystore
- [ ] 新增日志 / 远程快照不含敏感信息；需要处已通过 `RemoteSanitizer` 脱敏
- [ ] 没有修改 `.github/workflows/` 下的文件（如有需要，已在上方写明由维护者处理）
- [ ] 已在 `docs/TASK-BOARD.md` 更新对应条目的 `Status` / `Owner`
