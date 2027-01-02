# RES 单截图回传通道（INFRA-192）

给 RES 真机单补的截图回传约定：S20 原图一条命令打包（可选自动回传），
办公室/审图处解压后打开 `index.html` 即可看原图。仓库内零密钥，
通道只传截图文件。

## 一条命令

先把 S20 原图拉到电脑（路径按机型实际截图目录调整），再打包：

```bash
adb pull /sdcard/Pictures/Screenshots/ ./s20-shots/
python3 tools/screenshot_return.py --seat RES-184 --note "ui6 首页/策略页" s20-shots/*.png
```

产物在 `./tools/screenshot-outbox/`：

- `RES-184-<UTC时间>/`：原图（原样复制，不重编码、不裁剪）+
  `manifest.json`（工单号、尺寸、字节数、sha256）+ `index.html`（审图页，
  点击图片看原图）。
- `RES-184-<UTC时间>.zip`：同一包的压缩件，发到办公室/审图处即可。

审图人：解压 zip，浏览器打开 `index.html`；核对原图可用
`manifest.json` 里的 sha256。

## 自动回传（可选，地址在仓库外配置）

维护者在仓库外配置回传地址后，同一条命令会把 zip 以 multipart POST
（字段名 `file`）回传，并打印服务端响应：

```bash
export QINGYU_SCREENSHOT_UPLOAD_URL="https://example.com/upload"
# 如服务端需要鉴权，运行时注入，绝不写进仓库/脚本/工单：
export QINGYU_SCREENSHOT_UPLOAD_AUTH="<运行时注入>"
python3 tools/screenshot_return.py --seat RES-184 s20-shots/*.png
```

- 只接受 `https` 地址（`localhost` 调试除外）；`--pack-only` 可只打包。
- 地址与鉴权只从环境变量读取，仓库、脚本、manifest 里都不落任何密钥。

## 安全约定

- 只传截图：脚本按文件头校验 PNG/JPEG/WebP，拒绝其它文件、符号链接与
  单张超过 25 MiB 的文件。
- 发送前人工确认截图里没有真实订阅地址、节点凭据等敏感信息；
  有则先在真机上换页重拍，不要靠裁剪原图遮盖（原图须原样回传审图）。
- `tools/screenshot-outbox/` 与回传 zip 不要提交进仓库（`tools/.gitignore`
  已忽略默认输出名）；审图完成后删除本地包。
- 自检：`python3 tools/screenshot_return.py --self-test`
  （占位 PNG 走完整打包流程，不联网）。
