#!/usr/bin/env python3
"""轻羽 RES 单截图回传通道（INFRA-192）。

把 S20 等真机原图打包成「原图 + manifest.json + index.html 审图页 + zip」，
可选经运行时环境变量指定的地址回传。仓库内零密钥：回传地址与鉴权只从
环境变量读取，绝不写进仓库；通道只接受截图文件（按文件头校验）。

一条命令（打包，审图处解压后打开 index.html 即可看原图）：
    python3 tools/screenshot_return.py --seat RES-184 shot1.png shot2.jpg

回传（地址由维护者在仓库外配置，见 tools/SCREENSHOT_RETURN.md）：
    QINGYU_SCREENSHOT_UPLOAD_URL=https://example.com/upload \\
        python3 tools/screenshot_return.py --seat RES-184 shot1.png

自检（生成一张占位 PNG 走完整打包流程，不联网）：
    python3 tools/screenshot_return.py --self-test
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import html
import json
import os
import struct
import sys
import tempfile
import urllib.request
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlparse

MAX_FILE_BYTES = 25 * 1024 * 1024  # 单张原图上限 25 MiB，防误传大文件
UPLOAD_URL_ENV = "QINGYU_SCREENSHOT_UPLOAD_URL"
UPLOAD_AUTH_ENV = "QINGYU_SCREENSHOT_UPLOAD_AUTH"  # 可选，运行时注入，不落仓库


def detect_image(data: bytes) -> tuple[str, int, int] | None:
    """按文件头识别 PNG/JPEG/WebP 并读出宽高；不是截图返回 None。"""
    if data[:8] == b"\x89PNG\r\n\x1a\n" and len(data) >= 24:
        width, height = struct.unpack(">II", data[16:24])
        return "png", width, height
    if data[:3] == b"\xff\xd8\xff":
        i = 2
        while i + 9 < len(data):
            if data[i] != 0xFF:
                return None
            marker = data[i + 1]
            if marker in (0xC0, 0xC1, 0xC2):  # SOF0/1/2
                height, width = struct.unpack(">HH", data[i + 5 : i + 9])
                return "jpg", width, height
            i += 2 + struct.unpack(">H", data[i + 2 : i + 4])[0]
        return None
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP" and len(data) >= 30:
        chunk = data[12:16]
        if chunk == b"VP8X":
            width = 1 + int.from_bytes(data[24:27], "little")
            height = 1 + int.from_bytes(data[27:30], "little")
            return "webp", width, height
        if chunk == b"VP8L":
            bits = int.from_bytes(data[21:25], "little")
            return "webp", (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1
        if chunk == b"VP8 ":
            width = struct.unpack("<H", data[26:28])[0] & 0x3FFF
            height = struct.unpack("<H", data[28:30])[0] & 0x3FFF
            return "webp", width, height
    return None


def pack(seat: str, sources: list[Path], out_root: Path, note: str) -> Path:
    """校验并原样复制原图，生成 manifest.json / index.html / zip，返回包目录。"""
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    bundle = out_root / f"{seat}-{stamp}"
    bundle.mkdir(parents=True, exist_ok=False)
    entries = []
    for index, src in enumerate(sources, start=1):
        if src.is_symlink() or not src.is_file():
            raise SystemExit(f"拒绝：{src} 不是普通文件（符号链接不传，防误传仓库外文件）")
        data = src.read_bytes()
        if len(data) > MAX_FILE_BYTES:
            raise SystemExit(f"拒绝：{src} 超过单张上限 {MAX_FILE_BYTES // 1024 // 1024} MiB")
        detected = detect_image(data)
        if detected is None:
            raise SystemExit(f"拒绝：{src} 不是 PNG/JPEG/WebP 截图（通道只传截图文件）")
        fmt, width, height = detected
        name = f"{index:02d}-{src.stem}.{fmt}"
        (bundle / name).write_bytes(data)  # 原图原样复制，不重编码、不裁剪
        entries.append({
            "file": name, "source_name": src.name, "format": fmt,
            "width": width, "height": height, "bytes": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
        })
    manifest = {
        "seat": seat, "note": note, "created_at_utc": stamp,
        "device": "S20", "originals_unchanged": True, "images": entries,
    }
    (bundle / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    cards = "\n".join(
        f'<figure><a href="{html.escape(e["file"])}">'
        f'<img src="{html.escape(e["file"])}" alt="{html.escape(e["file"])}"></a>'
        f'<figcaption>{html.escape(e["file"])} · {e["width"]}×{e["height"]} · '
        f'sha256 {e["sha256"][:12]}…</figcaption></figure>'
        for e in entries)
    (bundle / "index.html").write_text(
        "<!doctype html><meta charset=\"utf-8\">"
        f"<title>{html.escape(seat)} 截图审图</title>"
        "<style>body{font-family:sans-serif;background:#111;color:#eee}"
        "img{max-width:100%;height:auto}figure{margin:24px auto;max-width:900px}"
        "</style>"
        f"<h1>{html.escape(seat)} 真机截图（原图，点击看大图）</h1>"
        f"<p>{html.escape(note)}</p>{cards}\n", encoding="utf-8")
    zip_path = bundle.with_suffix(".zip")
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_STORED) as zf:
        for path in sorted(bundle.iterdir()):
            zf.write(path, arcname=f"{bundle.name}/{path.name}")
    return bundle


def upload(zip_path: Path, url: str) -> str:
    """把 zip 以 multipart POST 回传；仅 https（localhost 调试除外）。"""
    parsed = urlparse(url)
    if parsed.scheme != "https" and parsed.hostname not in ("localhost", "127.0.0.1"):
        raise SystemExit("拒绝：回传地址必须是 https（localhost 调试除外）")
    boundary = uuid.uuid4().hex
    body = (
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; "
        f"filename=\"{zip_path.name}\"\r\nContent-Type: application/zip\r\n\r\n"
    ).encode() + zip_path.read_bytes() + f"\r\n--{boundary}--\r\n".encode()
    request = urllib.request.Request(url, data=body, method="POST")
    request.add_header("Content-Type", f"multipart/form-data; boundary={boundary}")
    auth = os.environ.get(UPLOAD_AUTH_ENV, "")
    if auth:
        request.add_header("Authorization", auth)
    with urllib.request.urlopen(request, timeout=120) as response:
        return f"HTTP {response.status}: {response.read(500).decode('utf-8', 'replace')}"


def self_test() -> int:
    """占位 PNG 走完整打包并校验 manifest/审图页/zip，不联网。"""
    png_1x1 = base64.b64decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8Xw8AAwMCAO+ip1sAAAAASUVORK5CYII=")
    with tempfile.TemporaryDirectory() as tmp:
        src = Path(tmp) / "example-shot.png"
        src.write_bytes(png_1x1)
        bundle = pack("RES-EXAMPLE", [src], Path(tmp) / "outbox", "自检占位图")
        manifest = json.loads((bundle / "manifest.json").read_text(encoding="utf-8"))
        entry = manifest["images"][0]
        assert (entry["width"], entry["height"]) == (1, 1), entry
        assert entry["sha256"] == hashlib.sha256(png_1x1).hexdigest()
        assert (bundle / entry["file"]).read_bytes() == png_1x1
        assert entry["file"] in (bundle / "index.html").read_text(encoding="utf-8")
        with zipfile.ZipFile(bundle.with_suffix(".zip")) as zf:
            assert any(n.endswith("index.html") for n in zf.namelist())
        try:
            pack("RES-EXAMPLE", [bundle / "manifest.json"], Path(tmp) / "out2", "")
        except SystemExit:
            pass
        else:
            raise AssertionError("非截图文件应被拒绝")
    print("OK：截图回传自检通过（打包/manifest/审图页/zip/非截图拒绝）")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="轻羽 RES 单截图回传：打包原图并可选回传")
    parser.add_argument("--seat", help="工单号，如 RES-184")
    parser.add_argument("--note", default="", help="审图说明，如页面名/版本")
    parser.add_argument("--out", default="tools/screenshot-outbox",
                        help="打包输出目录（默认 ./tools/screenshot-outbox，勿提交进仓库）")
    parser.add_argument("--pack-only", action="store_true",
                        help="只打包不回传（即使已配置回传地址）")
    parser.add_argument("--self-test", action="store_true", help="运行自检后退出")
    parser.add_argument("images", nargs="*", help="截图文件（PNG/JPEG/WebP 原图）")
    args = parser.parse_args(argv)
    if args.self_test:
        return self_test()
    if not args.seat or not args.images:
        parser.error("需要 --seat 与至少一张截图，或用 --self-test")
    bundle = pack(args.seat, [Path(p) for p in args.images], Path(args.out), args.note)
    zip_path = bundle.with_suffix(".zip")
    print(f"已打包原图：{bundle}/（审图打开 index.html）")
    print(f"回传包：{zip_path}")
    url = os.environ.get(UPLOAD_URL_ENV, "")
    if url and not args.pack_only:
        print("回传结果：" + upload(zip_path, url))
    else:
        print(f"未回传：把 {zip_path.name} 发到办公室/审图处即可；"
              f"配置 {UPLOAD_URL_ENV} 后同一条命令自动回传。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
