#!/usr/bin/env python3
"""轻羽 Android 工程静态自检（无 Android SDK 环境下的 sanity check）。

检查项：
1. 所有 .xml 能被 xml.etree.ElementTree 解析；
2. 所有 .yml / .yaml 能被 PyYAML 解析；
3. 所有 .kt / .kts 的括号 () [] {} 配平（正确处理注释、字符串、字符、三引号与 ${} 模板）；
4. 工程内 `import cc.tanin.qingyu...` 指向的文件/包真实存在；
5. 无硬编码密钥模式（ghp_/AKIA/私钥头/sk- 长串等）；
6. 清单必备项（applicationId、VpnService、qingyu:// 深链、权限）存在。
"""

from __future__ import annotations

import pathlib
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
errors: list[str] = []
warnings: list[str] = []


def rel(p: pathlib.Path) -> str:
    return str(p.relative_to(ROOT))


# ---------------------------------------------------------------- 1. XML
for p in sorted(ROOT.rglob("*.xml")):
    if "/build/" in str(p) or "/.gradle/" in str(p):
        continue
    try:
        ET.parse(p)
    except Exception as e:  # noqa: BLE001
        errors.append(f"XML 解析失败 {rel(p)}: {e}")

# ---------------------------------------------------------------- 2. YAML
try:
    import yaml  # type: ignore
except ImportError:
    yaml = None
    warnings.append("PyYAML 未安装，跳过 YAML 校验")

if yaml is not None:
    for p in sorted(list(ROOT.rglob("*.yml")) + list(ROOT.rglob("*.yaml"))):
        if "/build/" in str(p):
            continue
        try:
            yaml.safe_load(p.read_text(encoding="utf-8"))
        except Exception as e:  # noqa: BLE001
            errors.append(f"YAML 解析失败 {rel(p)}: {e}")


# ---------------------------------------------------------------- 3. Kotlin 括号配平
NORMAL, LINE_COMMENT, BLOCK_COMMENT, STRING, TRIPLE, CHAR = range(6)
PAIRS = {")": "(", "]": "[", "}": "{"}


def check_kotlin(text: str) -> list[str]:
    """返回括号错误列表；支持 Kotlin 字符串模板 ${...} 嵌套。"""
    errs: list[str] = []
    # ctx 栈元素：(mode, brace_depth_for_template or 0)
    stack: list[list] = [[NORMAL, 0]]
    brackets: list[tuple[str, int]] = []  # (char, offset)
    i = 0
    n = len(text)
    line = 1

    def cur() -> list:
        return stack[-1]

    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        mode = cur()[0]

        if ch == "\n":
            line += 1
            if mode == LINE_COMMENT:
                cur()[0] = NORMAL
            i += 1
            continue

        if mode == LINE_COMMENT:
            i += 1
            continue

        if mode == BLOCK_COMMENT:
            if ch == "/" and nxt == "*":
                cur()[1] += 1
                i += 2
                continue
            if ch == "*" and nxt == "/":
                cur()[1] -= 1
                i += 2
                if cur()[1] == 0:
                    stack.pop()
                continue
            i += 1
            continue

        if mode == STRING:
            if ch == "\\":
                i += 2
                continue
            if ch == '"':
                stack.pop()
                i += 1
                continue
            if ch == "$" and nxt == "{":
                stack.append([NORMAL, 1])
                # 模板表达式里的 '{' 由模板深度管理，不进入 brackets 栈
                i += 2
                continue
            i += 1
            continue

        if mode == TRIPLE:
            if text.startswith('"""', i):
                stack.pop()
                i += 3
                continue
            if ch == "$" and nxt == "{":
                stack.append([NORMAL, 1])
                i += 2
                continue
            i += 1
            continue

        if mode == CHAR:
            if ch == "\\":
                i += 2
                continue
            if ch == "'":
                stack.pop()
            i += 1
            continue

        # NORMAL
        if ch == "/" and nxt == "/":
            stack.append([LINE_COMMENT, 0])
            i += 2
            continue
        if ch == "/" and nxt == "*":
            stack.append([BLOCK_COMMENT, 1])
            i += 2
            continue
        if text.startswith('"""', i):
            stack.append([TRIPLE, 0])
            i += 3
            continue
        if ch == '"':
            stack.append([STRING, 0])
            i += 1
            continue
        if ch == "'":
            stack.append([CHAR, 0])
            i += 1
            continue
        if ch in "([{":
            # 如果当前是在模板表达式里，'{' 增加模板深度
            if len(stack) > 1 and stack[-1][0] == NORMAL and stack[-1][1] > 0 and ch == "{":
                stack[-1][1] += 1
            else:
                brackets.append((ch, line))
            i += 1
            continue
        if ch in ")]}":
            if len(stack) > 1 and stack[-1][0] == NORMAL and stack[-1][1] > 0 and ch == "}":
                stack[-1][1] -= 1
                if stack[-1][1] == 0:
                    stack.pop()  # 退出模板，回到字符串
                i += 1
                continue
            if not brackets:
                errs.append(f"第 {line} 行多余的 '{ch}'")
            else:
                top_ch, top_line = brackets.pop()
                if PAIRS[ch] != top_ch:
                    errs.append(f"第 {line} 行 '{ch}' 与第 {top_line} 行 '{top_ch}' 不匹配")
            i += 1
            continue
        i += 1

    for ch, ln in brackets:
        errs.append(f"第 {ln} 行 '{ch}' 未闭合")
    for ctx in stack:
        if ctx[0] in (STRING, TRIPLE, CHAR, BLOCK_COMMENT):
            errs.append(f"未闭合的字符串/注释（mode={ctx[0]}）")
    return errs


for p in sorted(list(ROOT.rglob("*.kt")) + list(ROOT.rglob("*.kts"))):
    if "/build/" in str(p):
        continue
    errs = check_kotlin(p.read_text(encoding="utf-8"))
    for e in errs:
        errors.append(f"Kotlin 括号问题 {rel(p)}: {e}")

# ---------------------------------------------------------------- 4. 工程内 import 存在性
# 通过扫描每个 .kt 的 package + 顶层声明建索引（一个文件里可以有多个顶层类/函数）。
src_root = ROOT / "app/src/main/java"
main_src = ROOT / "app/src/main"

pkg_re = re.compile(r"^package\s+([A-Za-z0-9_.]+)", re.M)
decl_patterns = [
    re.compile(
        r"^(?:(?:public|private|internal|protected|abstract|open|data|sealed|enum|value|annotation|inline|expect|actual|companion|const|lateinit|override|suspend|operator|infix|tailrec|external)\s+)*"
        r"(?:class|object|interface|typealias)\s+([A-Za-z_][A-Za-z0-9_]*)",
        re.M,
    ),
    re.compile(
        r"^(?:(?:public|private|internal|inline|suspend|operator|infix|tailrec|expect|actual|external)\s+)*"
        r"fun\s+(?:<[^>\n]+>\s+)?(?:[A-Za-z_][A-Za-z0-9_.<>?, ]*\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(",
        re.M,
    ),
    re.compile(
        r"^(?:(?:public|private|internal|const|lateinit)\s+)*(?:val|var)\s+(?:<[^>\n]+>\s+)?(?:[A-Za-z_][A-Za-z0-9_.<>?, ]*\.)?([A-Za-z_][A-Za-z0-9_]*)",
        re.M,
    ),
]

symbols: set[tuple[str, str]] = set()  # (package, top-level symbol name)
packages: set[str] = set()

for p in list(main_src.rglob("*.kt")):
    text = p.read_text(encoding="utf-8")
    pm = pkg_re.search(text)
    if not pm:
        continue
    pkg = pm.group(1)
    packages.add(pkg)
    for pat in decl_patterns:
        for m in pat.finditer(text):
            symbols.add((pkg, m.group(1)))


def fqn_exists(parts: list[str]) -> bool:
    # 生成类（AGP）
    if parts in (["R"], ["BuildConfig"]):
        return True
    # 从长到短尝试 package 前缀 + 顶层符号
    for k in range(len(parts), 0, -1):
        pkg = ".".join(["cc", "tanin", "qingyu"] + parts[: k - 1])
        name = parts[k - 1]
        if (pkg, name) in symbols:
            return True
    # 包引用
    pkg = ".".join(["cc", "tanin", "qingyu"] + parts)
    return pkg in packages


for p in sorted(list((ROOT / "app").rglob("*.kt"))):
    if "/build/" in str(p):
        continue
    text = p.read_text(encoding="utf-8")
    # 防止两行 import 被误合并到同一行
    for idx, line in enumerate(text.splitlines(), 1):
        if line.startswith("import ") and (" import " in line or line.count("import ") > 1):
            errors.append(f"疑似合并的 import 行 {rel(p)}:{idx}: {line[:80]}")
        if line.startswith("import ") and not re.fullmatch(r"import\s+(?:\w+\.)*\w+(?:\s+as\s+\w+)?", line.strip()):
            errors.append(f"非法 import 行 {rel(p)}:{idx}: {line[:80]}")
    for m in re.finditer(r"^import\s+(cc\.tanin\.qingyu(?:\.[A-Za-z_][A-Za-z0-9_]*)+)", text, re.M):
        fqn = m.group(1)
        parts = fqn.split(".")[3:]
        if not fqn_exists(parts):
            errors.append(f"无法解析的工程内 import {fqn}（{rel(p)}）")

# ---------------------------------------------------------------- 5. 硬编码密钥扫描
secret_patterns = [
    r"ghp_[A-Za-z0-9]{20,}",
    r"github_pat_[A-Za-z0-9_]{20,}",
    r"AKIA[0-9A-Z]{16}",
    r"-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----",
    r"sk-[A-Za-z0-9]{20,}",
    r"(?i)(password|passwd|secret|token|api[_-]?key)\s*[:=]\s*\"[A-Za-z0-9/+=_-]{16,}\"",
]
skip_dirs = {"/build/", "/.gradle/", "/.git/"}
for p in sorted(ROOT.rglob("*")):
    if not p.is_file() or p.suffix.lower() in {".png", ".jpg", ".jar", ".apk", ".pyc"}:
        continue
    if any(sd in str(p) for sd in skip_dirs) or p.name == "sanity_check.py":
        continue
    try:
        text = p.read_text(encoding="utf-8")
    except UnicodeDecodeError:
        continue
    for pat in secret_patterns:
        for m in re.finditer(pat, text):
            # 占位文本（example / demo / qingyu-demo）不算密钥
            snippet = m.group(0)
            if "example" in snippet.lower() or "demo" in snippet.lower() or "qingyu" in snippet.lower():
                continue
            errors.append(f"疑似硬编码密钥 {rel(p)}: {snippet[:40]}…")

# ---------------------------------------------------------------- 6. 清单必备项
manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
for needle in [
    "cc.tanin.qingyu".split(".")[-1],  # 占位，避免误判
    "QingyuVpnService",
    'android:permission="android.permission.BIND_VPN_SERVICE"',
    'android:scheme="qingyu"',
    "android.permission.INTERNET",
    "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.ACCESS_WIFI_STATE",
    # v0.1.2 应用内更新：安装 APK 权限 + FileProvider（cacheDir/updates）
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "androidx.core.content.FileProvider",
    'android:authorities="${applicationId}.fileprovider"',
    '@xml/file_paths',
    # v0.2.0 mihomo 真内核：libmihomo.so 解压到 nativeLibraryDir 可执行 + 本机回环明文控制器
    'android:extractNativeLibs="true"',
    'android:networkSecurityConfig="@xml/network_security_config"',
    # v0.2.1 远程诊断/控制（Layer 1 + BootReceiver）
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
    ".core.remote.QingyuRemoteService",
    ".core.remote.BootReceiver",
    "android.intent.action.BOOT_COMPLETED",
    'android:foregroundServiceType="specialUse"',
    # v0.2.1 4 套可切换桌面图标（activity-alias）
    '.MainActivityDark',
    '.MainActivityLight',
    '.MainActivityGlass',
    '.MainActivityGold',
    'android:targetActivity=".MainActivity"',
    '@mipmap/ic_launcher_dark',
    '@mipmap/ic_launcher_light',
    '@mipmap/ic_launcher_glass',
    '@mipmap/ic_launcher_gold',
]:
    if needle not in manifest:
        errors.append(f"AndroidManifest 缺少：{needle}")

# v0.1.2 应用内更新：FileProvider 路径与 UpdateManager 关键入口
file_paths = ROOT / "app/src/main/res/xml/file_paths.xml"
if not file_paths.exists():
    errors.append("缺少 app/src/main/res/xml/file_paths.xml（FileProvider 路径配置）")
else:
    fp_text = file_paths.read_text(encoding="utf-8")
    for needle in ['<cache-path name="updates" path="updates/" />']:
        if needle not in fp_text:
            errors.append(f"file_paths.xml 缺少：{needle}")
update_mgr = ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/UpdateManager.kt"
if not update_mgr.exists():
    errors.append("缺少 core/net/UpdateManager.kt（应用内更新）")
else:
    um_text = update_mgr.read_text(encoding="utf-8")
    for needle in [
        "releases/latest",
        "QingYu/$currentVersion (Android)",
        "fun isNewerVersion",
        "fun fetchLatestRelease",
        "fun downloadApk",
        "fun installViaSystem",
        "fun installViaRoot",
        "canRequestPackageInstalls",
        "ACTION_MANAGE_UNKNOWN_APP_SOURCES",
        "pm install -r",
        "FileProvider.getUriForFile",
        # 更新器修复：releases/latest 302 取 tag（避开 API 403）+ 待安装元数据跨重启恢复
        "followRedirects(false)",
        "findPendingDownloadedUpdate",
        "savePendingUpdate",
        "clearPendingUpdate",
        "pending.json",
    ]:
        if needle not in um_text:
            errors.append(f"UpdateManager.kt 缺少：{needle}")

app_gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
for needle in [
    'applicationId = "cc.tanin.qingyu"',
    'versionName = "0.4.0-beta4"',
    "versionCode = 50",
    "compileSdk = 35",
    "minSdk = 26",
    "targetSdk = 35",
    "isMinifyEnabled = true",
    "isShrinkResources = true",
    "signingConfig = if (hasReleaseKeystore)",
    # SIGN-47：外部 keystore 必须校验文件真实存在，且保留变量名与 rootProject.file() 用法
    "externalKeystoreFile?.isFile == true",
    "val hasReleaseKeystore =",
    "rootProject.file(path)",
    # v0.2.0：legacy packaging + arm64-v8a-only + mihomo 内核解压可执行
    "useLegacyPackaging = true",
    "abiFilters += listOf(\"arm64-v8a\")",
    "jniLibs {",
]:
    if needle not in app_gradle:
        errors.append(f"app/build.gradle.kts 缺少：{needle}")
# SIGN-47：Gradle Kotlin DSL 中直接写 java.io.File 会被解析为 java 扩展，禁止使用
if "java.io.File" in app_gradle:
    errors.append("app/build.gradle.kts 禁止直接写 java.io.File，应使用 rootProject.file()")

# 确定性签名 keystore 与 R8 规则
if not (ROOT / "keystore/qingyu-debug.p12").exists():
    errors.append("缺少确定性签名 keystore/qingyu-debug.p12")
proguard = (ROOT / "app/proguard-rules.pro").read_text(encoding="utf-8")
for needle in ["cc.tanin.qingyu.core.model.**", "cc.tanin.qingyu.core.net.**", "cc.tanin.qingyu.core.engine.**", "cc.tanin.qingyu.core.remote.**", "cc.tanin.qingyu.MainActivity", "QingyuVpnService", "kotlinx.serialization"]:
    if needle not in proguard:
        errors.append(f"proguard-rules.pro 缺少保留规则：{needle}")

# 版本号一致性（gradle / Defaults.APP_VERSION / YamlExporter / SubscriptionFetcher UA）
ver_files = {
    "app/src/main/java/cc/tanin/qingyu/core/model/Defaults.kt": 'APP_VERSION = "0.4.0-beta4"',
    "app/src/main/java/cc/tanin/qingyu/core/loon/YamlExporter.kt": 'VERSION_LABEL = "v0.4.0-beta3"',
    "app/src/main/java/cc/tanin/qingyu/core/net/SubscriptionFetcher.kt": "QingYu/0.4.0-beta3 (Android)",
}
for rel_path, needle in ver_files.items():
    p = ROOT / rel_path
    if not p.exists() or needle not in p.read_text(encoding="utf-8"):
        errors.append(f"版本号未同步（期望 {needle}）：{rel_path}")

# ---------------------------------------------------------------- v0.2.0 mihomo 真内核
engine_dir = ROOT / "app/src/main/java/cc/tanin/qingyu/core/engine"
for name, needles in {
    "MihomoEngine.kt": [
        "external-controller",
        "controller.secret",
        "dns-hijack",
        "tproxy-port",
        "auto-route: ${state.general.tunAutoRoute}",
        "auto-detect-interface: true",
        "stack: mixed",
        "libmihomo.so",
        "su",
        "mihomo.pid",
        "fetchVersion",
        "onUnexpectedExit",
    ],
    "MihomoApiClient.kt": [
        "fetchVersion",
        "fetchTrafficOnce",
        "openTrafficStream",
        "fetchConnections",
        "selectProxy",
        "testDelay",
        "Authorization",
        "Bearer ",
        "/proxies/",
        "/version",
        "/traffic",
        "/connections",
    ],
    "CoreEngine.kt": [
        "interface CoreEngine",
        "fun start(state: AppState, tunFd: Int?): Boolean",
    ],
}.items():
    p = engine_dir / name
    if not p.exists():
        errors.append(f"缺少 core/engine/{name}")
        continue
    text = p.read_text(encoding="utf-8")
    for needle in needles:
        if needle not in text:
            errors.append(f"{name} 缺少：{needle}")

core_engine_text = (engine_dir / "CoreEngine.kt").read_text(encoding="utf-8") if (engine_dir / "CoreEngine.kt").exists() else ""
if "class MihomoEngineStub" in core_engine_text:
    errors.append("CoreEngine.kt 仍存在占位类 MihomoEngineStub（0.2.0 应已替换为 MihomoEngine）")

vpn_file = ROOT / "app/src/main/java/cc/tanin/qingyu/core/vpn/QingyuVpnService.kt"
vpn_text = vpn_file.read_text(encoding="utf-8") if vpn_file.exists() else ""
for needle in ["MihomoEngine", "MihomoRuntime", "requestRoot", "EXTRA_MESSAGE", "EXTRA_VERSION"]:
    if needle not in vpn_text:
        errors.append(f"QingyuVpnService.kt 缺少：{needle}")
if "MihomoEngineStub" in vpn_text:
    errors.append("QingyuVpnService.kt 仍引用 MihomoEngineStub")

root_mgr = ROOT / "app/src/main/java/cc/tanin/qingyu/core/root/RootManager.kt"
root_text = root_mgr.read_text(encoding="utf-8") if root_mgr.exists() else ""
for needle in ["fun requestRoot", "su -c id", "fun checkRoot"]:
    if needle not in root_text:
        errors.append(f"RootManager.kt 缺少：{needle}")

# 内核二进制只由 CI 下载，不进 git
gitignore = (ROOT / ".gitignore").read_text(encoding="utf-8") if (ROOT / ".gitignore").exists() else ""
if "/app/src/main/jniLibs/" not in gitignore:
    errors.append(".gitignore 缺少 /app/src/main/jniLibs/（mihomo 二进制不得进 git）")

workflow = (ROOT / ".github/workflows/build-apk.yml").read_text(encoding="utf-8") if (ROOT / ".github/workflows/build-apk.yml").exists() else ""
for needle in [
    "MIHOMO_VERSION: v1.19.36",
    "mihomo-android-arm64-v8",
    "libmihomo.so",
    "jniLibs/arm64-v8a",
    "sha256sum",
    "chmod +x",
    "gzip -dc",
]:
    if needle not in workflow:
        errors.append(f"build-apk.yml 缺少 mihomo 下载/解压步骤内容：{needle}")

nsc = ROOT / "app/src/main/res/xml/network_security_config.xml"
if not nsc.exists():
    errors.append("缺少 app/src/main/res/xml/network_security_config.xml（本机 127.0.0.1 控制器明文 HTTP）")
else:
    nsc_text = nsc.read_text(encoding="utf-8")
    for needle in ["127.0.0.1", "cleartextTrafficPermitted=\"true\""]:
        if needle not in nsc_text:
            errors.append(f"network_security_config.xml 缺少：{needle}")

if not (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens/ConnectionsScreen.kt").exists():
    errors.append("缺少 ui/screens/ConnectionsScreen.kt（实时连接页）")

# 切 Tab 叠影修复：NavHost 无过渡动画；页面根须有背景（不透明 c.bg，或 Color.Transparent 透出全局玻璃底）。
nav_host = ROOT / "app/src/main/java/cc/tanin/qingyu/ui/QingyuNavHost.kt"
if nav_host.exists():
    nh_text = nav_host.read_text(encoding="utf-8")
    for needle in ["EnterTransition.None", "ExitTransition.None"]:
        if needle not in nh_text:
            errors.append(f"QingyuNavHost.kt 未使用 {needle}（切 Tab 叠影修复）")
    if "QyGlassBackdrop" not in nh_text:
        errors.append("QingyuNavHost.kt 缺少 QyGlassBackdrop（全局液态玻璃底）")
screens_dir = ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens"
bg_missing = []
bg_targets = sorted(screens_dir.glob("*Screen.kt")) + [screens_dir / "SettingsSubpages.kt"]
for sp in bg_targets:
    if not sp.exists():
        continue
    text = sp.read_text(encoding="utf-8")
    has_opaque = ".background(c.bg)" in text
    has_glass = "Color.Transparent" in text and ".background(" in text
    if not (has_opaque or has_glass):
        bg_missing.append(sp.name)
if bg_missing:
    errors.append(
        "以下页面根容器缺少背景（.background(c.bg) 或不透明→透明透出玻璃的 Color.Transparent）："
        + "、".join(bg_missing)
    )

# 启动图标（v0.2.1）：4 套可切换羽毛图标（dark / light / glass / gold）+ activity-alias + 通知小图标
ICON_KEYS = ["dark", "light", "glass", "gold"]
ALIAS_NAMES = {"dark": "MainActivityDark", "light": "MainActivityLight", "glass": "MainActivityGlass", "gold": "MainActivityGold"}
BG_HEX = {"dark": "#10141C", "light": "#F5F7FB", "glass": "#0B101A", "gold": "#0A0C10"}
colors_xml = (ROOT / "app/src/main/res/values/colors.xml").read_text(encoding="utf-8")
for k in ICON_KEYS:
    bg_name = f"ic_launcher_bg_{k}"
    if bg_name not in colors_xml or BG_HEX[k].lower() not in colors_xml.lower():
        errors.append(f"colors.xml 缺少图标底色 {bg_name} = {BG_HEX[k]}")
    ad = ROOT / f"app/src/main/res/mipmap-anydpi-v26/ic_launcher_{k}.xml"
    if not ad.exists():
        errors.append(f"缺少自适应图标 mipmap-anydpi-v26/ic_launcher_{k}.xml")
    else:
        t = ad.read_text(encoding="utf-8")
        for needle in [f"@color/ic_launcher_bg_{k}", f"@mipmap/ic_launcher_{k}_fg", "<monochrome"]:
            if needle not in t:
                errors.append(f"ic_launcher_{k}.xml 缺少：{needle}")
    for d in ["mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"]:
        for fname in [f"ic_launcher_{k}.webp", f"ic_launcher_{k}_round.webp", f"ic_launcher_{k}_fg.webp"]:
            p = ROOT / f"app/src/main/res/mipmap-{d}/{fname}"
            if not p.exists() or p.stat().st_size < 200:
                errors.append(f"缺少图标资源 mipmap-{d}/{fname}")
    prev = ROOT / f"app/src/main/res/drawable-nodpi/ic_preview_{k}.webp"
    if not prev.exists() or prev.stat().st_size < 200:
        errors.append(f"缺少设置页图标预览 drawable-nodpi/ic_preview_{k}.webp")
    if f'.{ALIAS_NAMES[k]}' not in manifest:
        errors.append(f"AndroidManifest 缺少图标别名 .{ALIAS_NAMES[k]}")

# 只允许 4 个 LAUNCHER 入口（全部是 activity-alias），MainActivity 本身不得带 MAIN/LAUNCHER
launcher_count = manifest.count('android.intent.category.LAUNCHER')
if launcher_count != 4:
    errors.append(f"AndroidManifest 中 LAUNCHER 入口数量应为 4（4 个 activity-alias），实际 {launcher_count}")
main_act = re.search(r'<activity\s+android:name="\.MainActivity"[^>]*>(.*?)</activity>', manifest, re.S)
if main_act is None:
    errors.append("AndroidManifest 中找不到 .MainActivity 定义")
else:
    if "LAUNCHER" in main_act.group(1):
        errors.append(".MainActivity 不能自带 LAUNCHER intent-filter（应由 4 个 activity-alias 提供，避免重复图标）")
if manifest.count("<activity-alias") != 4:
    errors.append(f"AndroidManifest 中 activity-alias 数量应为 4，实际 {manifest.count('<activity-alias')}")
if 'android:name=".MainActivityDark"' not in manifest or 'android:enabled="true"' not in manifest:
    errors.append("MainActivityDark 别名应以 android:enabled=\"true\" 默认启用")
for k in ["light", "glass", "gold"]:
    m = re.search(r'<activity-alias\s+android:name="\.' + ALIAS_NAMES[k] + r'"[^>]*>', manifest, re.S)
    if m is None or 'android:enabled="false"' not in m.group(0):
        errors.append(f"{ALIAS_NAMES[k]} 别名应默认 android:enabled=\"false\"")

stat_icon = (ROOT / "app/src/main/res/drawable/ic_stat_qingyu.xml").read_text(encoding="utf-8")
if "android:pathData" not in stat_icon:
    errors.append("ic_stat_qingyu.xml 缺少路径（通知栏单色羽毛小图标）")
for old in ["app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml", "app/src/main/res/drawable/ic_launcher_foreground.xml", "app/src/main/res/drawable/ic_launcher_background.xml"]:
    if (ROOT / old).exists():
        errors.append(f"旧版单图标资源未清理：{old}")


# ---------------------------------------------------------------- v0.2.1 远程诊断控制 + Root 常驻守护
models_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/model/Models.kt").read_text(encoding="utf-8")
for needle in [
    'remoteEnabled: Boolean = false',
    'remoteRelayUrl: String = ""',
    'remoteDeviceToken: String = ""',
    'remoteDaemonInstalled: Boolean = false',
    'appIcon: String = "dark"',
]:
    if needle not in models_text:
        errors.append(f"Models.kt AppState 缺少字段：{needle}")

remote_dir = ROOT / "app/src/main/java/cc/tanin/qingyu/core/remote"
for name, needles in {
    "QingyuRemoteService.kt": [
        "START_STICKY",
        "Proxy.NO_PROXY",
        "ConnectivityManager.NetworkCallback",
        "registerNetworkCallback",
        "/v1/device/heartbeat",
        "/v1/device/ack",
        "Bearer ",
        "Authorization",
        "RemoteSnapshot.build",
        "FOREGROUND_SERVICE_TYPE_SPECIAL_USE",
        "HEARTBEAT_ONLINE_MS",
        "BACKOFF_MS",
        "3_000L",
        "5_000L",
        "15_000L",
        "30_000L",
    ],
    "RootDaemonInstaller.kt": [
        "/data/adb/service.d/99-qingyu-remote.sh",
        "/data/adb/qingyu/remote.env",
        "RELAY_URL",
        "DEVICE_TOKEN",
        "chmod 755",
        "chmod 600",
        "qingyu_remote_daemon",
        "fun install",
        "fun uninstall",
        "fun status",
    ],
    "RemoteSnapshot.kt": ["diagLogs", "appVersion", "runMode", "mihomoRunning", "mihomoVersion", "mode", "traffic", "activeConnectionsCount", "connections", "groups", "daemonInstalled"],
    "BootReceiver.kt": ["BOOT_COMPLETED", "QingyuRemoteService.start", "remoteEnabled"],
    "RemoteSanitizer.kt": ["redactText", "sanitizeLogs", "已脱敏"],
    "RemoteCommandExecutor.kt": [
        '"status"', '"logs"', '"set_mode"', '"select_proxy"', '"test_delay"',
        '"close_connection"', '"start_core"', '"stop_core"', '"restart_core"',
    ],
    "RemoteRuntime.kt": ["未配置", "已断开", "在线 · 刚刚心跳", "重连中", "isConfigured"],
    "RemoteController.kt": ["QingyuRemoteService.start", "QingyuRemoteService.stop"],
}.items():
    p = remote_dir / name
    if not p.exists():
        errors.append(f"缺少 core/remote/{name}")
        continue
    text = p.read_text(encoding="utf-8")
    for needle in needles:
        if needle not in text:
            errors.append(f"{name} 缺少：{needle}")

# 仓库内不得硬编码中继地址 / 令牌（用户只能在设置页自行填写）
daemon_sh = ROOT / "app/src/main/res/raw/qingyu_remote_daemon.sh"
if not daemon_sh.exists():
    errors.append("缺少 app/src/main/res/raw/qingyu_remote_daemon.sh（Root 常驻守护脚本）")
else:
    sh_text = daemon_sh.read_text(encoding="utf-8")
    for needle in [
        "/v1/device/heartbeat", "/v1/device/ack", "daemonAlive", "lastLogTail", "appServiceAlive",
        "restart_core", "start_core", "stop_core", "logs", "am start-foreground-service",
        "remote.env", "RELAY_URL", "DEVICE_TOKEN", "mihomoRunning",
    ]:
        if needle not in sh_text:
            errors.append(f"qingyu_remote_daemon.sh 缺少：{needle}")
    if "curl" not in sh_text or "wget" not in sh_text:
        errors.append("qingyu_remote_daemon.sh 缺少 curl / wget 回退（直连心跳）")

hardcode_targets = list(remote_dir.glob("*.kt")) + [daemon_sh]
for p in hardcode_targets:
    if not p.exists():
        continue
    txt = p.read_text(encoding="utf-8")
    for m in re.finditer(r"https?://[A-Za-z0-9]", txt):
        errors.append(f"疑似硬编码中继地址 {rel(p)}：…{txt[max(0, m.start()-12):m.start()+32]}…")
    for m in re.finditer(r"(?i)(device_token|relay_url)\s*=\s*['\"][A-Za-z0-9_\-]{8,}['\"]", txt):
        errors.append(f"疑似硬编码令牌 {rel(p)}：{m.group(0)[:40]}")

raw_keep = ROOT / "app/src/main/res/raw/keep.xml"
if not raw_keep.exists() or "@raw/qingyu_remote_daemon" not in raw_keep.read_text(encoding="utf-8"):
    errors.append("缺少 res/raw/keep.xml 或未保留 @raw/qingyu_remote_daemon（资源压缩会被裁掉）")

rc_screen = ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens/RemoteControlScreen.kt"
if not rc_screen.exists():
    errors.append("缺少 ui/screens/RemoteControlScreen.kt（AI / MCP 远程连接页）")
else:
    rc_text = rc_screen.read_text(encoding="utf-8")
    for needle in [
        "ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
        "安装开机常驻守护",
        "卸载守护",
        "默认只上传脱敏诊断日志",
        "Device Token",
        "Relay URL",
        "StatusPill",
    ]:
        if needle not in rc_text:
            errors.append(f"RemoteControlScreen.kt 缺少：{needle}")

settings_src = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens/SettingsScreen.kt").read_text(encoding="utf-8")
for needle in [
    "AI / MCP 远程连接", "remote_control", "AppIconPicker",
    # v0.2.2 Loon / iOS 27 分级设置：身份卡片 + 彩色图标徽章 + 分组 + 子页路由（UI-21 起为 7 分组）
    "SettingsHeroCard", "SettingsGroupRow", "activity-alias",
    "常用连接", "网络与 DNS", "内核与 Root", "外观与体验", "扩展与自动化", "远程与诊断", "关于与更新",
    "root_mode", "general", "dns", "per_app", "wifi_auto", "network_switches",
    "app_icon", "appearance_theme", "extensions", "diag_log", "software_update", "data_reset",
]:
    if needle not in settings_src:
        errors.append(f"SettingsScreen.kt 缺少：{needle}")
nh_text2 = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/QingyuNavHost.kt").read_text(encoding="utf-8")
for needle in [
    'composable("remote_control")', "RemoteControlScreen", "onSetAppIcon",
    # v0.2.2 设置子页 + 导入 Clash YAML
    'composable("per_app")', 'composable("wifi_auto")', 'composable("network_switches")',
    'composable("app_icon")', 'composable("appearance_theme")', 'composable("software_update")',
    'composable("data_reset")', 'composable("import_yaml")', "ImportYamlScreen",
    "PerAppScreen", "WifiAutoScreen", "NetworkSwitchesScreen", "AppIconScreen",
    "AppearanceScreen", "QyGlassBackdrop", "SoftwareUpdateScreen", "DataResetScreen",
]:
    if needle not in nh_text2:
        errors.append(f"QingyuNavHost.kt 缺少：{needle}")
icon_mgr = ROOT / "app/src/main/java/cc/tanin/qingyu/core/icon/AppIconManager.kt"
if not icon_mgr.exists():
    errors.append("缺少 core/icon/AppIconManager.kt（4 套图标切换）")
else:
    im_text = icon_mgr.read_text(encoding="utf-8")
    for needle in ["setComponentEnabledSetting", "COMPONENT_ENABLED_STATE_ENABLED", "COMPONENT_ENABLED_STATE_DISABLED", "DONT_KILL_APP", "MainActivityDark", "MainActivityLight", "MainActivityGlass", "MainActivityGold"]:
        if needle not in im_text:
            errors.append(f"AppIconManager.kt 缺少：{needle}")

# ---------------------------------------------------------------- v0.2.2 Loon / iOS 27 分级设置 + 自定义 Clash YAML + 图标安全区
subpages = screens_dir / "SettingsSubpages.kt"
if not subpages.exists():
    errors.append("缺少 ui/screens/SettingsSubpages.kt（v0.2.2 设置子页）")
else:
    sp_text = subpages.read_text(encoding="utf-8")
    for needle in [
        "fun AppIconScreen", "fun AppearanceThemeScreen", "fun NetworkSwitchesScreen",
        "fun PerAppScreen", "fun WifiAutoScreen", "fun SoftwareUpdateScreen", "fun DataResetScreen",
        "确认重置全部数据与配置", "UpdateDialog", "AppIconPicker", "SoftwareUpdateScreen",
    ]:
        if needle not in sp_text:
            errors.append(f"SettingsSubpages.kt 缺少：{needle}")

glass_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/components/Glass.kt").read_text(encoding="utf-8")
for needle in ["fun SettingIconBadge", "fun SettingsGroupRow", "RoundedCornerShape(8.5.dp)"]:
    if needle not in glass_text:
        errors.append(f"Glass.kt 缺少（v0.2.2 彩色图标徽章）：{needle}")

dns_src = (screens_dir / "DnsScreen.kt").read_text(encoding="utf-8")
for needle in ["DNS 服务器", "Host Map 映射", "SegmentedToggle"]:
    if needle not in dns_src:
        errors.append(f"DnsScreen.kt 缺少（DNS / Host Map 双标签）：{needle}")

general_src = (screens_dir / "GeneralScreen.kt").read_text(encoding="utf-8")
if "AddSsidDialog" in general_src or "onAddSsid" in general_src or "SsidRule" in general_src:
    errors.append("GeneralScreen.kt 仍内联 Wi-Fi SSID 自动化（v0.2.2 应已移至 WifiAutoScreen）")

import_ui = screens_dir / "ImportYamlScreen.kt"
if not import_ui.exists():
    errors.append("缺少 ui/screens/ImportYamlScreen.kt（导入 Clash YAML）")
else:
    iy_text = import_ui.read_text(encoding="utf-8")
    for needle in [
        "fun ImportYamlScreen", "配置管理与导入", "从 URL 导入", "粘贴 Clash YAML", "从剪贴板粘贴",
        "启用自定义配置作为基础配置", "结构检测", "CustomYaml", "ActivityResultContracts.OpenDocument",
        "ProfileManager", "加载默认模板", "切回内置示例配置", "重命名", "删除", "转换 / 解析提醒",
    ]:
        if needle not in iy_text:
            errors.append(f"ImportYamlScreen.kt 缺少：{needle}")

custom_yaml = ROOT / "app/src/main/java/cc/tanin/qingyu/core/engine/CustomYaml.kt"
if not custom_yaml.exists():
    errors.append("缺少 core/engine/CustomYaml.kt（自定义 Clash YAML 存储）")
else:
    cy_text = custom_yaml.read_text(encoding="utf-8")
    for needle in ["custom_config.yaml", "MAX_BYTES", "fun read", "fun write", "fun delete", "fun analyze", "proxies", "proxy-groups", "rules", "dns"]:
        if needle not in cy_text:
            errors.append(f"CustomYaml.kt 缺少：{needle}")

for needle in ['useCustomYaml: Boolean = false', 'customYamlName: String = ""']:
    if needle not in models_text:
        errors.append(f"Models.kt AppState 缺少（v0.2.2 自定义 YAML）：{needle}")

engine_text = (engine_dir / "MihomoEngine.kt").read_text(encoding="utf-8") if (engine_dir / "MihomoEngine.kt").exists() else ""
for needle in ["useCustomYaml", "CustomYaml.read", "stripManagedTopLevel(base,", "使用自定义 Clash YAML 作为基础配置"]:
    if needle not in engine_text:
        errors.append(f"MihomoEngine.kt 缺少（自定义 YAML 基底）：{needle}")

sub_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/SubscriptionFetcher.kt").read_text(encoding="utf-8")
for needle in ["fetchClashYaml", "clash-verge/v1.7.7"]:
    if needle not in sub_text:
        errors.append(f"SubscriptionFetcher.kt 缺少（Clash YAML 下载）：{needle}")

vm_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/QingyuViewModel.kt").read_text(encoding="utf-8")
for needle in [
    "yamlImporting", "profileRevision", "importCustomYamlFromUrl", "importCustomYamlText",
    "importConfigFromUri", "importConfigFromUrl", "activateProfile", "renameProfile", "deleteProfile",
    "loadDefaultTemplate", "setUseCustomYaml", "deleteCustomYaml", "CustomYaml.delete",
    "ProfileManager.importText", "ProfileManager.migrateLegacy", "点仪表盘开启即可运行", "closeAllConnections",
]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（配置管理 / v0.2.3）：{needle}")

# ---------------------------------------------------------------- v0.2.3 Loon .conf 转换 + 多配置档案 + 默认模板 + 高级路由与嗅探
loon_dir = ROOT / "app/src/main/java/cc/tanin/qingyu/core/loon"
loon_conv = loon_dir / "LoonConfConverter.kt"
if not loon_conv.exists():
    errors.append("缺少 core/loon/LoonConfConverter.kt（Loon .conf → mihomo 转换器）")
else:
    lc_text = loon_conv.read_text(encoding="utf-8")
    for needle in [
        "fun isLoonConf", "fun convert", "fun sanityCheck", "ConversionReport", "convertedProxies",
        "convertedProviders", "convertedFilters", "convertedGroups", "convertedRules", "convertedRuleProviders",
        "convertedHosts", "warnings: List<String>", "proxy-providers", "proxy-groups", "rule-providers",
        "obfs-name", "over-tls", "wifi-access-socket5-port", "FilterKey", "NameKeyword", "NameRegex",
        "nodeselect", "ws-opts", "grpc-opts", "reality-opts", "skip-cert-verify", "no-resolve",
        "MATCH,DIRECT", "sanityCheck(yaml)", "\\uFEFF", "filter: ${ysq(regex)}", 'proxies: [\\"DIRECT\\"]',
    ]:
        if needle not in lc_text:
            errors.append(f"LoonConfConverter.kt 缺少：{needle}")

loon_tpl = loon_dir / "DefaultTemplate.kt"
if not loon_tpl.exists():
    errors.append("缺少 core/loon/DefaultTemplate.kt（轻羽默认模板）")
else:
    dt_text = loon_tpl.read_text(encoding="utf-8")
    for needle in [
        "object DefaultTemplate", "PROFILE_NAME", "轻羽默认模板", "全球代理", "自动选择", "故障转移",
        "流媒体", "AI 服务", "苹果服务", "广告拦截", "漏网之鱼", "GEOIP,CN,DIRECT", "MATCH,漏网之鱼",
        "119.29.29.29", "223.5.5.5", "enhanced-mode: fake-ip", "fallback-filter:", "proxies: []",
    ]:
        if needle not in dt_text:
            errors.append(f"DefaultTemplate.kt 缺少：{needle}")

profile_mgr = engine_dir / "ProfileManager.kt"
if not profile_mgr.exists():
    errors.append("缺少 core/engine/ProfileManager.kt（v0.2.3 多配置档案）")
else:
    pm_text = profile_mgr.read_text(encoding="utf-8")
    for needle in [
        "data class ProfileMeta", "profiles.json", "DIR_NAME = \"profiles\"", "fun importText", "fun activate",
        "fun rename", "fun delete", "fun migrateLegacy", "SOURCE_LOON", "SOURCE_CLASH", "looksLikeClashYaml",
        "LoonConfConverter.isLoonConf", "LoonConfConverter.convert", "CustomYaml.write", "CustomYaml.read",
        "warningCount",
    ]:
        if needle not in pm_text:
            errors.append(f"ProfileManager.kt 缺少：{needle}")

for needle in [
    "closeConnOnSwitch: Boolean = true", "sniSniffing: Boolean = true", 'geoIpUrl: String = ""',
    'asnUrl: String = ""', 'resourceParserUrl: String = ""', 'customYamlProfileId: String = ""',
]:
    if needle not in models_text:
        errors.append(f"Models.kt 缺少（v0.2.3 通用参数 / 多配置）：{needle}")

for needle in [
    "sniffer:", "parse-pure-ip: true", "TLS:", "HTTP:", "state.general.sniSniffing", "geox-url:",
    "state.general.geoIpUrl", "state.general.asnUrl", "mmdb:", "asn:", '"sniffer",',
]:
    if needle not in engine_text:
        errors.append(f"MihomoEngine.kt 缺少（v0.2.3 sniffer / geox-url 注入）：{needle}")

for needle in [
    "高级路由与嗅探", "策略切换时关闭连接", "SNI 辅助规则匹配（sniffer）", "GeoIP 数据库 URL",
    "ASN 数据库 URL", "资源解析器 URL", "closeConnOnSwitch", "sniSniffing", "geoIpUrl", "asnUrl",
    "resourceParserUrl",
]:
    if needle not in general_src:
        errors.append(f"GeneralScreen.kt 缺少（v0.2.3 高级路由与嗅探）：{needle}")

for needle in ["closeConnOnSwitch", "api.closeAllConnections()", "策略切换时关闭连接"]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（策略切换时关闭连接）：{needle}")

main_activity_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/MainActivity.kt").read_text(encoding="utf-8")
for needle in ["ACTION_VIEW", "handleViewFile", "importConfigFromUrl", "importConfigFromUri", 'viewModel.navigateTo("import_yaml")']:
    if needle not in main_activity_text:
        errors.append(f"MainActivity.kt 缺少（v0.2.3 深链 / 文件打开）：{needle}")

for needle in ['android:pathPattern=".*\\\\.yaml"', 'android:pathPattern=".*\\\\.yml"', 'android:pathPattern=".*\\\\.conf"', 'android:mimeType="application/x-yaml"']:
    if needle not in manifest:
        errors.append(f"AndroidManifest 缺少（v0.2.3 .yaml/.yml/.conf 文件关联）：{needle}")

nh_text3 = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/QingyuNavHost.kt").read_text(encoding="utf-8")
for needle in ["profileRevision", "onImportUri", "onActivateProfile", "onRenameProfile", "onDeleteProfile", "onLoadDefaultTemplate"]:
    if needle not in nh_text3:
        errors.append(f"QingyuNavHost.kt 缺少（v0.2.3 配置管理）：{needle}")

loon_test = ROOT / "app/src/test/java/cc/tanin/qingyu/LoonConfConverterTest.kt"
if not loon_test.exists():
    errors.append("缺少 LoonConfConverterTest.kt（v0.2.3 单元测试）")
else:
    lt_text = loon_test.read_text(encoding="utf-8")
    for needle in ["realisticLoonConfConvertsEndToEnd", "missingFinalFallsBackToMatchDirectWithWarning", "emptyGroupNeverEmitsEmptyProxiesList", "defaultTemplateIsValidAndReadyToRun", "sanityCheck"]:
        if needle not in lt_text:
            errors.append(f"LoonConfConverterTest.kt 缺少：{needle}")

nodes_src = (screens_dir / "NodesScreen.kt").read_text(encoding="utf-8")
# UI-175：导入 Clash YAML 卡片已移出节点页（统一在设置/配置管理入口），节点页不得再混塞。
for needle in ["导入 Clash YAML", "配置导出", "OkHttp"]:
    if needle in nodes_src:
        errors.append(f"NodesScreen.kt 仍混塞（UI-175 应移出节点页）：{needle}")
yaml_prev_src = (screens_dir / "YamlPreviewScreen.kt").read_text(encoding="utf-8")
for needle in ["导入 Clash YAML", "onGoImportYaml"]:
    if needle not in yaml_prev_src:
        errors.append(f"YamlPreviewScreen.kt 缺少（导入 Clash YAML 入口）：{needle}")

# ---------------------------------------------------------------- v0.3.0 大更新（Loon 3.5.5 UI + 热更内核 + 万能解析器 + Tailscale + AI/MCP）
parser_dir = ROOT / "app/src/main/java/cc/tanin/qingyu/core/parser"
parser_file = parser_dir / "UniversalResourceParser.kt"
if not parser_file.exists():
    errors.append("缺少 core/parser/UniversalResourceParser.kt（v0.3.0 万能资源解析器）")
else:
    up_text = parser_file.read_text(encoding="utf-8")
    for needle in [
        "enum class ResourceKind", "CLASH_YAML", "LOON_CONF", "LOON_PLUGIN", "SURGE_MODULE", "RULE_LIST",
        "V2RAY_BASE64", "URI_LIST", "SIP008", "LOON_SURGE_PROXY", "QUANTUMULT_X",
        "enum class CompatStatus", "已生效", "需 Root MitM", "已跳过", "fun compatLines", "fun toMihomoYaml",
        "fun tryDecodeBase64", "fun parseClashProxies", "fun parseRuleLine", "fun toNodeItems", "fun recognizes",
        "parseSip008", "parseQuantumultX", "parseLoonProxyLines", "parsePluginOrModule", "parseRuleList",
        "Base64.getDecoder", "LoonConfConverter.convert", "YamlExporter.proxyEntryLines",
    ]:
        if needle not in up_text:
            errors.append(f"UniversalResourceParser.kt 缺少：{needle}")

core_upd = engine_dir / "CoreUpdater.kt"
if not core_upd.exists():
    errors.append("缺少 core/engine/CoreUpdater.kt（v0.3.0 独立内核热更新）")
else:
    cu_text = core_upd.read_text(encoding="utf-8")
    for needle in [
        "RELEASES_LATEST_URL", "releases/latest", "followRedirects(false)", "extractTag", "ALPHA_TAG",
        "Prerelease-Alpha", "EXPANDED_ASSETS_PREFIX", "expanded_assets", "ASSET_PREFIX", "mihomo-android-arm64-v8-",
        "GZIPInputStream", "isElfHeader", "0x7F", "restrictToOwner", "coreBinaryFile", "CORE_FILE",
        "meta.json", "sha256", "downloadAndInstall", "fetchLatest", "restoreBundled", "MAX_CORE_BYTES",
        "hasValidHotCore", "MihomoEngine.WORK_DIR",
    ]:
        if needle not in cu_text:
            errors.append(f"CoreUpdater.kt 缺少：{needle}")

for needle in [
    "auto-route: ${state.general.tunAutoRoute}", "global-client-fingerprint", "injectTailscaleProxy",
    "TailscaleConfig.PROXY_NAME", "type: tailscale", "candidateBinaries", "CoreUpdater.hasValidHotCore",
    "hotCoreBin", "bundledBin", "activeBinaryLabel", "自动回落到下一个内核", "state.tailscale.injectable",
    "ts://",
]:
    if needle not in engine_text:
        errors.append(f"MihomoEngine.kt 缺少（v0.3.0 热更内核 / Tailscale / 指纹 / auto-route）：{needle}")

for needle in [
    "globalFingerprintValue", "nodeFingerprintValue", "proxyEntryLines", "global-client-fingerprint",
    "client-fingerprint: $fp",
]:
    if needle not in (loon_dir / "YamlExporter.kt").read_text(encoding="utf-8"):
        errors.append(f"YamlExporter.kt 缺少（v0.3.0 指纹 / 节点导出复用）：{needle}")

sub_src = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/SubscriptionFetcher.kt").read_text(encoding="utf-8")
for needle in [
    "UA_CLASH", "clash-verge/v1.7.7", "UA_LOON", "Loon/3.5.5", "UniversalResourceParser.detect",
    "formatKind", "parsed", "retried", "User-Agent",
]:
    if needle not in sub_src:
        errors.append(f"SubscriptionFetcher.kt 缺少（v0.3.0 订阅格式识别 / 重试）：{needle}")

for needle in [
    "updateAllSubscriptions", "updateSubscription", "fetchAndApplySubscription", "buildSubNodes",
    "applySubResult", "解析出 ${newNodes.size} 个节点", "saveClashSubscriptionProfile",
    "UniversalResourceParser.detect", "UniversalResourceParser.toMihomoYaml", "万能资源解析器",
    "checkCoreUpdate", "downloadCoreUpdate", "restoreBundledCore", "CoreUpdater.fetchLatest",
    "CoreUpdater.downloadAndInstall", "setTailscale", "rotateMcpKey", "saveProfileYaml",
    "fun updateGroup", "fun updateRule", "fun moveTab", "normalizeTabOrder", "TailscaleConfig",
]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.0）：{needle}")

for needle in [
    "data class TailscaleConfig", "validationError", "injectable", 'PROXY_NAME = "qingyu-tailscale"',
    'globalFingerprint: String = "default"', "tunAutoRoute: Boolean = true",
    "val tailscale: TailscaleConfig = TailscaleConfig()", "val tabOrder: List<String> = Defaults.TAB_ROUTES",
    'authKey: String = ""', "keyExpiry", "lanAccess", "port: Int = 2729",
    "featureReadConfig", "featureNetworkDiag", "featureConfigManage",
    "sensitiveCapture", "sensitiveScript", "sensitiveMitm",
]:
    if needle not in models_text:
        errors.append(f"Models.kt 缺少（v0.3.0）：{needle}")

for needle in ["builtinPolicies", "tlsFingerprints", "TAB_ROUTES", "TAB_LABELS", "REJECT-NO-DROP"]:
    if needle not in (ROOT / "app/src/main/java/cc/tanin/qingyu/core/model/Defaults.kt").read_text(encoding="utf-8"):
        errors.append(f"Defaults.kt 缺少（v0.3.0）：{needle}")

policies_src = (screens_dir / "PoliciesScreen.kt").read_text(encoding="utf-8")
for needle in [
    "KeyboardArrowDown", "animateFloatAsState", "expandedId by rememberSaveable { mutableStateOf<String?>(null) }",
    "GroupEditScreen", "PolicyMemberPicker", "收起全部", "排序", "编辑策略组", "buildGroupConfigText",
]:
    if needle not in policies_src:
        errors.append(f"PoliciesScreen.kt 缺少（v0.3.0 Loon 策略页）：{needle}")
if "expandedId by remember { mutableStateOf<String?>(state.groups.firstOrNull()?.id) }" in policies_src:
    errors.append("PoliciesScreen.kt 仍默认展开第一个策略组（应用 mutableStateOf<String?>(null)）")

rules_src = (screens_dir / "RulesScreen.kt").read_text(encoding="utf-8")
for needle in [
    "combinedClickable", "PolicyCapsule", "已停用", "兜底后备策略", "排序模式", "RuleEditorDialog",
    "AvailablePoliciesSheet", "上移", "下移", "编辑", "QySwitch(checked = draft.on",
]:
    if needle not in rules_src:
        errors.append(f"RulesScreen.kt 缺少（v0.3.0 极简规则行）：{needle}")
if "QySwitch(checked = rule.on" in rules_src:
    errors.append("RulesScreen.kt 仍保留内联开关（v0.3.0 应改为短按编辑 / 长按菜单）")
if "SmallArrow(\"↑\", onMoveUp)" in rules_src:
    errors.append("RulesScreen.kt 仍始终显示 ↑↓ 控件（应只在排序模式显示）")

dash_src = (screens_dir / "DashboardScreen.kt").read_text(encoding="utf-8")
for needle in ["快捷方式", "ShortcutCard", "局域网共享", "onGoAi", "onGoConfig", "localLanIp"]:
    if needle not in dash_src:
        errors.append(f"DashboardScreen.kt 缺少（v0.3.0 快捷方式宫格）：{needle}")

for needle in ["TLS Fingerprint", "globalFingerprint", "不作为默认路由", "tunAutoRoute", "global-client-fingerprint"]:
    if needle not in general_src:
        errors.append(f"GeneralScreen.kt 缺少（v0.3.0）：{needle}")

imp_src = (screens_dir / "ImportYamlScreen.kt").read_text(encoding="utf-8")
for needle in ["全文编辑", "ProfileFullEditor", "ResourcePreviewCard", "UniversalResourceParser", "onSaveProfileYaml", "下载并解析预览"]:
    if needle not in imp_src:
        errors.append(f"ImportYamlScreen.kt 缺少（v0.3.0）：{needle}")

for needle in ["AI / MCP", "ai_mcp", "tailscale", "core_manage", "内核管理（热更新）", "Tailscale 组网", "CoreUpdater.readMeta"]:
    if needle not in settings_src:
        errors.append(f"SettingsScreen.kt 缺少（v0.3.0）：{needle}")

for name, needles in {
    "McpScreen.kt": [
        "fun McpScreen", "AI / MCP", "MCP 接入", "功能权限", "敏感权限", "读取配置文件", "网络诊断", "配置管理",
        "抓包管理", "脚本管理", "MITM 管理", "Phase 2", "授权 Key", "2 分钟后自动清空剪贴板", "有效期",
        "重置", "云端中继地址", "[secret]", "客户端接入示例", "Claude Code", "Codex", "Antigravity", "Muse Code",
        "clearPrimaryClip", "Bearer",
    ],
    "TailscaleScreen.kt": [
        "fun TailscaleScreen", "Tailscale 组网", "hostname", "auth-key", "control-url", "accept-routes",
        "exit-node", "exit-node-allow-lan-access", "dialer-proxy", "懒启动", "validationError",
    ],
    "CoreManageScreen.kt": [
        "fun CoreManageScreen", "内核管理", "检查并更新内核", "恢复内置内核", "SHA-256", "Stable", "Alpha",
        "热更内核", "BUNDLED_CORE_VERSION", "assetName",
    ],
}.items():
    fp = screens_dir / name
    if not fp.exists():
        errors.append(f"缺少 ui/screens/{name}（v0.3.0）")
    else:
        txt = fp.read_text(encoding="utf-8")
        for needle in needles:
            if needle not in txt:
                errors.append(f"{name} 缺少：{needle}")

picker_fp = ROOT / "app/src/main/java/cc/tanin/qingyu/ui/components/PolicyPicker.kt"
if not picker_fp.exists():
    errors.append("缺少 ui/components/PolicyPicker.kt（v0.3.0 策略胶囊 / 可用策略选择器）")
else:
    pk_text = picker_fp.read_text(encoding="utf-8")
    for needle in ["fun PolicyCapsule", "fun AvailablePoliciesSheet", "fun PolicyMemberPicker", "内置策略 (", "REJECT 类型的策略只有在 HTTP", "策略组 (", "更多兼容策略（", "搜索可用策略", "PolicyDisplay.COMPAT_BUILTIN_NOTE"]:
        if needle not in pk_text:
            errors.append(f"PolicyPicker.kt 缺少：{needle}")

for needle in ['composable("ai_mcp")', 'composable("tailscale")', 'composable("core_manage")', "McpScreen", "TailscaleScreen", "CoreManageScreen", "onUpdateGroup", "onUpdateRule", "onSaveProfileYaml", "tabOrder"]:
    if needle not in (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/QingyuNavHost.kt").read_text(encoding="utf-8"):
        errors.append(f"QingyuNavHost.kt 缺少（v0.3.0 新页面 / 回调）：{needle}")

pm_now = profile_mgr.read_text(encoding="utf-8")
for needle in ["fun updateYaml", "fun validateYaml", "fun sanityNotes"]:
    if needle not in pm_now:
        errors.append(f"ProfileManager.kt 缺少（v0.3.0 全文编辑）：{needle}")

rce_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/remote/RemoteCommandExecutor.kt").read_text(encoding="utf-8")
for needle in ['"check_update"', "cmdCheckUpdate", "UpdateNotifier.checkAndNotify"]:
    if needle not in rce_text:
        errors.append(f"RemoteCommandExecutor.kt 缺少（v0.3.0 check_update）：{needle}")
notifier = ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/UpdateNotifier.kt"
if not notifier.exists():
    errors.append("缺少 core/net/UpdateNotifier.kt（check_update 系统通知）")
else:
    nt = notifier.read_text(encoding="utf-8")
    for needle in ["qingyu_updates", "postNewVersionNotification", "checkAndNotify", "POST_NOTIFICATIONS", "UpdateManager.fetchLatestRelease"]:
        if needle not in nt:
            errors.append(f"UpdateNotifier.kt 缺少：{needle}")

uri_src = (loon_dir / "UriParser.kt").read_text(encoding="utf-8")
if "import android.util.Base64" in uri_src or "import org.json" in uri_src:
    errors.append("UriParser.kt 仍依赖 android.util.Base64 / org.json（v0.3.0 应改为 JVM 可测的 java.util.Base64 + kotlinx.serialization）")

ur_test = ROOT / "app/src/test/java/cc/tanin/qingyu/UniversalResourceParserTest.kt"
if not ur_test.exists():
    errors.append("缺少 UniversalResourceParserTest.kt（v0.3.0 单元测试）")
else:
    ut_text = ur_test.read_text(encoding="utf-8")
    for needle in [
        "singleLineBase64SubscriptionParsesIntoRealNodes", "urlSafeBase64WithoutPaddingAndWithLineWrapsStillDecodes",
        "plainTextUriListParsesAllSupportedSchemes", "clashYamlBlockAndFlowProxiesParseIntoNodes",
        "sip008JsonParsesServers", "loonProxyLinesParseThroughConverter", "quantumultXServerLinesParse",
        "plainRuleListParsesAndMapsMissingPolicy",
        "loonPluginRulesHostsEffectiveAndRewriteScriptMitmNeedRootMitm", "surgeModuleMapLocalNeedsRootMitm",
        "fullLoonConfIsRecognizedAsFullConfig", "tailscaleConfigValidation",
    ]:
        if needle not in ut_text:
            errors.append(f"UniversalResourceParserTest.kt 缺少：{needle}")

# 主题图标安全区：自适应前景（108dp 画布）羽毛宽度 ≈ 50%，且不超出 36dp 圆形可见区（144px@432）
try:
    from PIL import Image  # type: ignore
    import numpy as np  # type: ignore

    for k in ICON_KEYS:
        fg_p = ROOT / f"app/src/main/res/mipmap-xxxhdpi/ic_launcher_{k}_fg.webp"
        fg_im = Image.open(fg_p).convert("RGB")
        if fg_im.size != (432, 432):
            errors.append(f"ic_launcher_{k}_fg.webp 尺寸应为 432x432（108dp@xxxhdpi），实际 {fg_im.size}")
            continue
        fg_arr = np.asarray(fg_im).astype(int)
        fg_bg = fg_arr[0, 0]
        fg_mask = np.abs(fg_arr - fg_bg).sum(axis=2) > 80
        fy, fx = np.where(fg_mask)
        fw = (fx.max() - fx.min() + 1) / 432.0
        fh = (fy.max() - fy.min() + 1) / 432.0
        max_r = float(np.sqrt(((fx - 215.5) ** 2 + (fy - 215.5) ** 2)).max())
        if not (0.44 <= fw <= 0.56):
            errors.append(f"ic_launcher_{k}_fg.webp 羽毛宽度占比 {fw:.1%} 不在 44%~56%（期望 ~50%，自适应安全区）")
        if fh > 0.56:
            errors.append(f"ic_launcher_{k}_fg.webp 羽毛高度占比 {fh:.1%} 过大")
        if max_r > 144.0:
            errors.append(f"ic_launcher_{k}_fg.webp 羽毛最大半径 {max_r:.1f}px 超出 36dp 圆形可见区 144px（会被裁切）")

        leg_p = ROOT / f"app/src/main/res/mipmap-xxxhdpi/ic_launcher_{k}.webp"
        leg_im = Image.open(leg_p).convert("RGBA")
        leg_arr = np.asarray(leg_im).astype(int)
        opaque = leg_arr[:, :, 3] > 250
        leg_bg = np.median(leg_arr[:, 96][opaque[:, 96]][:, :3], axis=0)
        leg_mask = (leg_arr[:, :, 3] > 200) & (np.abs(leg_arr[:, :, :3] - leg_bg).sum(axis=2) > 80)
        ly, lx = np.where(leg_mask)
        lw = (lx.max() - lx.min() + 1) / 192.0
        if not (0.64 <= lw <= 0.80):
            errors.append(f"ic_launcher_{k}.webp 传统图标羽毛宽度占比 {lw:.1%} 不在 64%~80%（期望 ~72%）")

        prev_im = Image.open(ROOT / f"app/src/main/res/drawable-nodpi/ic_preview_{k}.webp")
        if prev_im.size[0] < 320:
            errors.append(f"ic_preview_{k}.webp 分辨率过低 {prev_im.size}（期望 ≥320px 保持高清）")
except ImportError:
    warnings.append("Pillow / numpy 未安装，跳过图标安全区像素检查")

# ---------------------------------------------------------------- v0.3.1 激活配置自动同步真实策略组 / 规则到界面
ui_sync = engine_dir / "ProfileUiSync.kt"
if not ui_sync.exists():
    errors.append("缺少 core/engine/ProfileUiSync.kt（v0.3.1 配置 → 界面同步）")
else:
    ps_text = ui_sync.read_text(encoding="utf-8")
    for needle in [
        "data class SyncedProfileUi", "object ProfileUiSync", "fun parse(yaml: String)",
        "groupCount", "ruleCount", '"proxy-groups"', '"rules"', '"url-test"', "fallback",
        "load-balance", "relay", "ssid", "proxies", "use", "filter", "strategy", "algorithm",
        "tolerance", "interval", "no-resolve", "noResolve", "FINAL", "MATCH", "unquoteScalar",
    ]:
        if needle not in ps_text:
            errors.append(f"ProfileUiSync.kt 缺少：{needle}")

for needle in [
    "ProfileUiSync.parse", "已同步策略组 ${synced.groupCount} 个 · 规则 ${synced.ruleCount} 条到界面",
    "applySyncedProfileUi", "resetToBuiltInConfig", "syncLiveProxySelections", "fetchProxiesNow",
    "customYamlEnabled", "已从 mihomo 实时同步", "启动同步", "Defaults.groups", "Defaults.rules",
    "selectProxy(group.name, memberName)",
]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.1 配置同步）：{needle}")

for needle in ["customYamlEnabled", "useCustomYaml"]:
    if needle not in models_text:
        errors.append(f"Models.kt 缺少（v0.3.1）：{needle}")

ui_test = ROOT / "app/src/test/java/cc/tanin/qingyu/ProfileUiSyncTest.kt"
if not ui_test.exists():
    errors.append("缺少 ProfileUiSyncTest.kt（v0.3.1 单元测试）")
else:
    ut2 = ui_test.read_text(encoding="utf-8")
    for needle in [
        "clashKittyYamlBlockAndFlowGroupsAndRulesSync", "loonConvertedIkeLeeYamlWithUseAndFilterGroupsSync",
        "flowTopLevelListsQuotesEscapesAndCommentsAreHandled", "emptyOrUnrelatedYamlReturnsEmptySync",
        "defaultTemplateSyncsAllGroupsAndRules", "convertedRealisticLoonConfSyncsGroupsAndRules",
    ]:
        if needle not in ut2:
            errors.append(f"ProfileUiSyncTest.kt 缺少：{needle}")

if "relay · 链式代理" not in (ROOT / "app/src/main/java/cc/tanin/qingyu/core/model/Defaults.kt").read_text(encoding="utf-8"):
    errors.append("Defaults.kt 缺少（v0.3.1 策略组类型）：relay · 链式代理")

if '请确认安装的是含 arm64-v8a 内核的 0.4.0-beta3 安装包' not in engine_text:
    errors.append("MihomoEngine.kt 缺少（v0.3.1 版本文案）：0.4.0-beta3 安装包")

# ---------------------------------------------------------------- v0.3.2 五大防呆功能
rg_file = engine_dir / "RuntimeGuardrails.kt"
if not rg_file.exists():
    errors.append("缺少 core/engine/RuntimeGuardrails.kt（v0.3.2 防呆护栏纯逻辑）")
else:
    rg_text = rg_file.read_text(encoding="utf-8")
    for needle in [
        "object RuntimeGuardrails", "SELF_PACKAGE", "cc.tanin.qingyu",
        "qingyu-relay.tanin4527.workers.dev", "fun ensureTunExcludePackage", "fun prependRules",
        "fun applyRuntimeGuardrails", "exclude-package", "DIRECT", "fun auditConfig",
        "fun preflightDecision", "placeholderOnly", "proxy-providers", "fun versionDisplay",
        "data class ConfigAudit", "data class PreflightDecision", "data class CoreProfileInfo",
    ]:
        if needle not in rg_text:
            errors.append(f"RuntimeGuardrails.kt 缺少：{needle}")

for needle in [
    "RuntimeGuardrails.applyRuntimeGuardrails", "RuntimeGuardrails.SELF_PACKAGE",
    "exclude-package", "RuntimeGuardrails.versionDisplay", "FEAT-193 Root TPROXY：配置写入 tproxy-port", "防呆护栏已注入",
    "mihomo 实际将加载",
]:
    if needle not in engine_text:
        errors.append(f"MihomoEngine.kt 缺少（v0.3.2 防呆）：{needle}")
if 'if (state.rootOpts.tproxy) sb.append("tproxy-port' in engine_text:
    errors.append("MihomoEngine.kt 仍在写入 tproxy-port（v0.3.2 TPROXY 诚实护栏：iptables 未实现，不应伪装 TPROXY 生效）")

api_text = (engine_dir / "MihomoApiClient.kt").read_text(encoding="utf-8")
if "fun fetchProxyNames" not in api_text:
    errors.append("MihomoApiClient.kt 缺少：fun fetchProxyNames（v0.3.2 诚实测速先查 /proxies）")

for needle in [
    "requestConnectPreflight", "preflightSwitchAndConnect", "preflightProceedAnyway",
    "computePreflightDecision", "connectApproved", "coreProfileInfo",
    "fetchProxyNames", "诚实测速拦截", "testNotice",
]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.2 防呆）：{needle}")

upd_notifier = ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/UpdateNotifier.kt"
un_text = upd_notifier.read_text(encoding="utf-8") if upd_notifier.exists() else ""
for needle in ["notification_permission_denied", "notificationBlockedReason", "val reason: String", "notify_disabled_by_command"]:
    if needle not in un_text:
        errors.append(f"UpdateNotifier.kt 缺少（v0.3.2 通知权限透明）：{needle}")

rce_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/remote/RemoteCommandExecutor.kt").read_text(encoding="utf-8")
for needle in ['put("reason", res.reason)', "bundledAssetTag", "mihomoVersionDisplay"]:
    if needle not in rce_text:
        errors.append(f"RemoteCommandExecutor.kt 缺少（v0.3.2）：{needle}")

main_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/MainActivity.kt").read_text(encoding="utf-8")
for needle in ["requestConnectPreflight", "connectApproved", "ConnectPreflightDialog", "proceedVpnConnect"]:
    if needle not in main_text:
        errors.append(f"MainActivity.kt 缺少（v0.3.2 启动前预检）：{needle}")

nodes_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens/NodesScreen.kt").read_text(encoding="utf-8")
for needle in ["CoreProfileBanner", "core_profile_banner", "TestNoticeCard", "test_notice_card", "coreProfileInfo"]:
    if needle not in nodes_text:
        errors.append(f"NodesScreen.kt 缺少（v0.3.2 内核档案横幅 / 测速提示）：{needle}")

subpages_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens/SettingsSubpages.kt").read_text(encoding="utf-8")
if "NotificationPermissionBanner" not in subpages_text:
    errors.append("SettingsSubpages.kt（软件更新页）缺少 NotificationPermissionBanner（v0.3.2 通知权限横幅）")
settings_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens/SettingsScreen.kt").read_text(encoding="utf-8")
for needle in ["NotificationPermissionBanner", "RuntimeGuardrails.versionDisplay", "内置构建资产"]:
    if needle not in settings_text:
        errors.append(f"SettingsScreen.kt 缺少（v0.3.2）：{needle}")
root_screen_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens/RootModeScreen.kt").read_text(encoding="utf-8")
for needle in ["未实现", "尚未实现", "TPROXY 已真接通"]:
    if needle not in root_screen_text:
        errors.append(f"RootModeScreen.kt 缺少（FEAT-193 TPROXY 真接通 / 其余规划中诚实提示）：{needle}")

banner_file = ROOT / "app/src/main/java/cc/tanin/qingyu/ui/components/NotificationPermissionBanner.kt"
if not banner_file.exists():
    errors.append("缺少 ui/components/NotificationPermissionBanner.kt（v0.3.2 通知权限引导）")
else:
    nb_text = banner_file.read_text(encoding="utf-8")
    for needle in ["RequestPermission", "POST_NOTIFICATIONS", "ACTION_APP_NOTIFICATION_SETTINGS", "开启通知权限以接收更新推送"]:
        if needle not in nb_text:
            errors.append(f"NotificationPermissionBanner.kt 缺少：{needle}")

if not (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/components/ConnectPreflightDialog.kt").exists():
    errors.append("缺少 ui/components/ConnectPreflightDialog.kt（v0.3.2 启动前防呆弹窗）")

if "TPROXY 透明代理" not in (ROOT / "app/src/main/java/cc/tanin/qingyu/core/model/Defaults.kt").read_text(encoding="utf-8") or "下发失败自动回滚开关" not in (ROOT / "app/src/main/java/cc/tanin/qingyu/core/model/Defaults.kt").read_text(encoding="utf-8"):
    errors.append("Defaults.kt 缺少（FEAT-193 TPROXY 说明）：下发失败自动回滚开关")

guardrails_test = ROOT / "app/src/test/java/cc/tanin/qingyu/GuardrailsTest.kt"
if not guardrails_test.exists():
    errors.append("缺少 GuardrailsTest.kt（v0.3.2 防呆护栏单元测试）")
else:
    gt = guardrails_test.read_text(encoding="utf-8")
    for needle in [
        "injectsSelfIntoMissingTunExcludePackage", "preservesOtherPackagesAndDedupesSelfInTunExcludePackage",
        "handlesFlowStyleTunExcludePackage", "prependsRelayDirectRuleToBlockRulesKeepingOrder",
        "prependsRelayDirectRuleToFlowRulesAndDedupes", "addsCustomRelayHostAndIpRelayRule",
        "createsRulesSectionWhenAbsent", "auditsEmptyPlaceholderAndRealProxies",
        "countsProxyProvidersAndProvidersOnly", "preflightBlocksEmptyAndPlaceholderWithKittyAlternative",
        "preflightPassesHealthyConfigAndFewNodeOnlyWithAlternative", "versionDisplayLabelsBundledAssetWhenDifferent",
        "applyRuntimeGuardrailsKeepsBuiltInYamlUsable",
    ]:
        if needle not in gt:
            errors.append(f"GuardrailsTest.kt 缺少：{needle}")

# ---------------------------------------------------------------- v0.3.3 手感专版（全局触感 / 下拉刷新 / 搜索 / 日志筛选复制 / VPN 协程化）
haptics_file = ROOT / "app/src/main/java/cc/tanin/qingyu/ui/components/Haptics.kt"
if not haptics_file.exists():
    errors.append("缺少 ui/components/Haptics.kt（v0.3.3 全局触感反馈）")
else:
    hp_text = haptics_file.read_text(encoding="utf-8")
    for needle in ["class QyHaptics", "fun rememberQyHaptics(", "LocalHapticFeedback", "HapticFeedbackType", "fun tick()", "fun confirm()", "fun warn()"]:
        if needle not in hp_text:
            errors.append(f"Haptics.kt 缺少：{needle}")

pr_file = ROOT / "app/src/main/java/cc/tanin/qingyu/ui/components/QyPullRefresh.kt"
if not pr_file.exists():
    errors.append("缺少 ui/components/QyPullRefresh.kt（v0.3.3 下拉刷新容器）")
else:
    pr_text = pr_file.read_text(encoding="utf-8")
    for needle in ["@file:OptIn(ExperimentalMaterial3Api::class)", "fun QyPullRefreshBox", "PullToRefreshBox", "rememberPullToRefreshState", "PullToRefreshDefaults.Indicator", "state.distanceFraction", "snapshotFlow", "rememberQyHaptics"]:
        if needle not in pr_text:
            errors.append(f"QyPullRefresh.kt 缺少：{needle}")

dash_now = (screens_dir / "DashboardScreen.kt").read_text(encoding="utf-8")
for needle in ["rememberQyHaptics", "haptics.confirm()"]:
    if needle not in dash_now:
        errors.append(f"DashboardScreen.kt 缺少（v0.3.3 电源键触感）：{needle}")

policies_now = (screens_dir / "PoliciesScreen.kt").read_text(encoding="utf-8")
for needle in [
    "rememberQyHaptics", "haptics.confirm()", "QyPullRefreshBox", "isRefreshing: Boolean = false",
    "搜索策略组 / 成员节点", "filteredGroups", "没有匹配", "onRefresh = onTestAll",
]:
    if needle not in policies_now:
        errors.append(f"PoliciesScreen.kt 缺少（v0.3.3 搜索 / 下拉测速 / 触感）：{needle}")

nodes_now = (screens_dir / "NodesScreen.kt").read_text(encoding="utf-8")
for needle in ["QyPullRefreshBox", "onRefresh = onRefreshSubs", "isRefreshing: Boolean = false", "rememberQyHaptics", "haptics.confirm()"]:
    if needle not in nodes_now:
        errors.append(f"NodesScreen.kt 缺少（v0.3.3 下拉更新订阅 / 测速触感）：{needle}")

conn_now = (screens_dir / "ConnectionsScreen.kt").read_text(encoding="utf-8")
for needle in [
    "QyPullRefreshBox", "isRefreshing: Boolean = false", "onRefresh: () -> Unit = {}", "QyField",
    "搜索主机 / 域名 / 规则 / 策略链", "matchesConnection", "rememberQyHaptics",
]:
    if needle not in conn_now:
        errors.append(f"ConnectionsScreen.kt 缺少（v0.3.3 搜索 / 下拉刷新）：{needle}")

log_now = (screens_dir / "DiagLogScreen.kt").read_text(encoding="utf-8")
for needle in [
    '"全部"', '"错误"', '"REMOTE"', '"ENGINE"', '"VPN"', '"CONFIG"', "matchesLogFilter",
    "复制全部日志", "LocalClipboardManager", "AnnotatedString", "QyPullRefreshBox", "↑ 最新",
    "rememberLazyListState", "rememberQyHaptics", "Toast.makeText",
]:
    if needle not in log_now:
        errors.append(f"DiagLogScreen.kt 缺少（v0.3.3 日志筛选 / 复制 / 跳转）：{needle}")

rules_now = (screens_dir / "RulesScreen.kt").read_text(encoding="utf-8")
for needle in ["rememberQyHaptics", "haptics.warn()", "haptics.confirm()", "haptics.tick()"]:
    if needle not in rules_now:
        errors.append(f"RulesScreen.kt 缺少（v0.3.3 规则长按 / 切换 / 删除触感）：{needle}")

nh_now = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/QingyuNavHost.kt").read_text(encoding="utf-8")
for needle in [
    "rememberQyHaptics", "haptics.tick()", "isRefreshing = testingAll", "isRefreshing = subsRefreshing",
    "isRefreshing = connectionsRefreshing", "viewModel.refreshConnectionsNow()",
]:
    if needle not in nh_now:
        errors.append(f"QingyuNavHost.kt 缺少（v0.3.3 底部 Tab 触感 / 下拉刷新接线）：{needle}")

for needle in ["val subsRefreshing: StateFlow<Boolean>", "val testingAll: StateFlow<Boolean>", "val connectionsRefreshing: StateFlow<Boolean>", "fun refreshConnectionsNow()"]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.3 下拉刷新状态）：{needle}")

vpn_now = vpn_file.read_text(encoding="utf-8") if vpn_file.exists() else ""
if "runBlocking(" in vpn_now or "runBlocking {" in vpn_now:
    errors.append("QingyuVpnService.kt 仍使用 runBlocking（v0.3.3 应改为非阻塞协程作用域）")
for needle in ["supervisorJob", "CoroutineScope", "lifecycleMutex", "suspend fun startInternal", "serviceScope.cancel()"]:
    if needle not in vpn_now.replace("SupervisorJob", "supervisorJob"):
        errors.append(f"QingyuVpnService.kt 缺少（v0.3.3 协程化）：{needle}")

# v0.3.3：全局持久化触感震动开关（用户追问「震动带开关了吗？」）
for needle in ["hapticsEnabled: Boolean = true"]:
    if needle not in models_text:
        errors.append(f"Models.kt AppState 缺少（v0.3.3 触感开关）：{needle}")
for needle in ["LocalQyHapticsEnabled", "enabled: Boolean = LocalQyHapticsEnabled.current", "if (currentEnabled)"]:
    if needle not in (haptics_file.read_text(encoding="utf-8") if haptics_file.exists() else ""):
        errors.append(f"Haptics.kt 缺少（v0.3.3 全局触感开关）：{needle}")
main_now = (ROOT / "app/src/main/java/cc/tanin/qingyu/MainActivity.kt").read_text(encoding="utf-8")
for needle in ["LocalQyHapticsEnabled provides hapticsEnabled", "it.hapticsEnabled"]:
    if needle not in main_now:
        errors.append(f"MainActivity.kt 缺少（v0.3.3 注入触感开关）：{needle}")
subpages_now = (screens_dir / "SettingsSubpages.kt").read_text(encoding="utf-8")
for needle in ["触感震动反馈", "hapticsEnabled: Boolean = true", "onSetHapticsEnabled", "触感反馈", "performHapticFeedback"]:
    if needle not in subpages_now:
        errors.append(f"SettingsSubpages.kt 缺少（v0.3.3 外观与主题 → 触感震动反馈开关）：{needle}")
for needle in ["fun setHapticsEnabled", "fun refreshConnectionsNow"]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.3）：{needle}")
if "onSetHapticsEnabled = { viewModel.setHapticsEnabled(it) }" not in nh_now:
    errors.append("QingyuNavHost.kt 缺少（v0.3.3 触感开关接线）：onSetHapticsEnabled")

# ---------------------------------------------------------------- v0.3.4 配置壳+订阅池合体 / 过滤假节点 / 双黄框合一 / 守护加固
merger_file = engine_dir / "SubscriptionMerger.kt"
if not merger_file.exists():
    errors.append("缺少 core/engine/SubscriptionMerger.kt（v0.3.4 配置壳 + 订阅池自动合体）")
else:
    mg_text = merger_file.read_text(encoding="utf-8")
    for needle in [
        "object SubscriptionMerger", "fun isShellConfig", "fun poolOf", "fun mergeForState", "fun merge(",
        "attachProviderToUseGroups", "PROVIDER_PREFIX", "已将订阅「", "并入配置档案", "proxy-providers", "use:",
    ]:
        if needle not in mg_text:
            errors.append(f"SubscriptionMerger.kt 缺少：{needle}")

for needle in [
    "SubscriptionMerger.mergeForState", "merged.logLine", "merged.yaml",
]:
    if needle not in engine_text:
        errors.append(f"MihomoEngine.kt 缺少（v0.3.4 合体）：{needle}")
if "SubscriptionMerger.mergeForState" not in vm_text:
    errors.append("QingyuViewModel.kt 缺少（v0.3.4 合体后的内核档案横幅）：SubscriptionMerger.mergeForState")
for needle in [
    "pruneFakeSubNodes", "SubscriptionMerger.poolOf", "isShellConfig",
    "RuntimeGuardrails.testBlockedNotice", "RuntimeGuardrails.testBlockedNodeNotice", "RuntimeGuardrails.testPartialNotice",
    "hasSubscriptionPool = hasPool", "配置模板「$activeName」+ 订阅池",
]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.4）：{needle}")
if "showToast(decision.title)" in vm_text:
    errors.append("QingyuViewModel.kt 仍在预检弹窗时重复 showToast(decision.title)（v0.3.4 应移除）")

if "isFakeInfoNodeName" not in (ROOT / "app/src/main/java/cc/tanin/qingyu/core/parser/UniversalResourceParser.kt").read_text(encoding="utf-8"):
    errors.append("UniversalResourceParser.kt 缺少 isFakeInfoNodeName（v0.3.4 过滤机场提示假节点）")
ur_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/loon/UriParser.kt").read_text(encoding="utf-8")
for needle in ["numericUnitRegex", "durationUnitRegex", "latinCodeRegex", "regionWordPatterns"]:
    if needle not in ur_text:
        errors.append(f"UriParser.kt 缺少（v0.3.4 地区代码修正）：{needle}")
for needle in ["hasSubscriptionPool", "testBlockedNotice", "testBlockedNodeNotice", "testPartialNotice", "mergedSubName", "mergedNodeCount", "已自动并入订阅"]:
    if needle not in rg_text:
        errors.append(f"RuntimeGuardrails.kt 缺少（v0.3.4）：{needle}")
if "providers_not_loaded" in rg_text:
    errors.append("RuntimeGuardrails.kt 仍在拦截 providers_not_loaded（v0.3.4 不应误拦带 proxy-providers 的模板）")

for needle in ["onDismissNotice", "notice = testNotice.orEmpty()", "CoreProfileBanner("]:
    if needle not in nodes_text:
        errors.append(f"NodesScreen.kt 缺少（v0.3.4 双黄框合一）：{needle}")

daemon_text = daemon_sh.read_text(encoding="utf-8") if daemon_sh.exists() else ""
for needle in [
    "QINGYU_DAEMON_VER=0.3.12-port-dyn", "--connect-timeout 6 --max-time 12", "-T 15", "RESP_TMP",
    "run_with_timeout", "心跳恢复", "心跳失败 rc=$_rc", "_nap=3",
]:
    if needle not in daemon_text:
        errors.append(f"qingyu_remote_daemon.sh 缺少（v0.3.4 守护加固）：{needle}")
if "curl -sS -m 8" in daemon_text:
    errors.append("qingyu_remote_daemon.sh 仍使用旧版 curl -m 8（v0.3.4 应带 --connect-timeout 8 --max-time 15）")
rda_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/remote/RootDaemonInstaller.kt").read_text(encoding="utf-8")
for needle in ["SCRIPT_VERSION_MARK", "upgradeIfOutdated", "QY_UP_TO_DATE", "QY_OUTDATED"]:
    if needle not in rda_text:
        errors.append(f"RootDaemonInstaller.kt 缺少（v0.3.4 守护自动升级）：{needle}")

merger_test = ROOT / "app/src/test/java/cc/tanin/qingyu/SubscriptionMergerTest.kt"
if not merger_test.exists():
    errors.append("缺少 SubscriptionMergerTest.kt（v0.3.4 单元测试）")
else:
    mt = merger_test.read_text(encoding="utf-8")
    for needle in [
        "fakeInfoNodeNamesAreDetected", "guessCodeDoesNotTreatTrafficUnitsOrEnglishWordsAsCountries",
        "parserFiltersFakeNodesFromBase64Subscription", "preflightDoesNotBlockProviderShellProfile",
        "mergeInjectsSubscriptionNodesAndProviderIntoShellKeepingGroupsAndRules",
        "mergeSkipsNonShellProfilesSuchAsKittyItself", "testNoticeAlwaysNamesActualLoadedProfile",
    ]:
        if needle not in mt:
            errors.append(f"SubscriptionMergerTest.kt 缺少：{needle}")

# ---------------------------------------------------------------- v0.3.5 根治电信 IPv6 DNS 污染 + 心跳 / 更新自动走本机代理
relay_dns = ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/RelayDns.kt"
if not relay_dns.exists():
    errors.append("缺少 core/net/RelayDns.kt（v0.3.5 安全 DNS / 污染过滤 / DoH 回退）")
else:
    rd_text = relay_dns.read_text(encoding="utf-8")
    for needle in [
        "object RelayDns", "fun isPoisonedIp", "2a03:2880", "face", "b00c",
        "fun filterAndOrderHosts", "fun filterAndOrderAddresses", "class SafeDns", ": Dns",
        "https://223.5.5.5/dns-query", "https://1.1.1.1/dns-query", "https://dns.alidns.com/resolve",
        "buildDnsWireQuery", "parseDnsWireResponse", "parseDohJsonResponse", "POISONED_IPV4", "DOH_JSON_ENDPOINTS",
    ]:
        if needle not in rd_text:
            errors.append(f"RelayDns.kt 缺少：{needle}")

smart_http = ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/SmartHttp.kt"
if not smart_http.exists():
    errors.append("缺少 core/net/SmartHttp.kt（v0.3.5 双通道智能 HTTP：直连安全 DNS ↔ 本机代理 127.0.0.1:7890）")
else:
    sh_text = smart_http.read_text(encoding="utf-8")
    for needle in [
        "enum class RouteChannel", "object LocalProxy", "object RoutePlanner", "fun plan(",
        "class SmartHttp", "Proxy.Type.HTTP", "LOCAL_PROXY", "DIRECT", "fun isListening",
        "onFallbackLog", "onAttempt", "IOException",
    ]:
        if needle not in sh_text:
            errors.append(f"SmartHttp.kt 缺少：{needle}")

svc_text = (remote_dir / "QingyuRemoteService.kt").read_text(encoding="utf-8")
for needle in [
    "RelayDns.SafeDns.INSTANCE", "SmartHttp(", "MihomoRuntime.MIXED_PORT", "RouteChannel.LOCAL_PROXY",
    "直连异常（疑似 DNS 污染/IPv6 超时），已自动切换本机代理通道恢复心跳", "直连通道已恢复", "executeRelay",
]:
    if needle not in svc_text:
        errors.append(f"QingyuRemoteService.kt 缺少（v0.3.5 双通道心跳）：{needle}")
if "绝不经过 `127.0.0.1:7890`" in svc_text:
    errors.append("QingyuRemoteService.kt 仍声明「绝不经过 127.0.0.1:7890」（v0.3.5 应直连异常自动切本机代理）")

for needle in [
    "RelayDns.SafeDns.INSTANCE", "MihomoRuntime.MIXED_PORT",
    "readTimeout(60, TimeUnit.SECONDS)", "connectTimeout(15, TimeUnit.SECONDS)", "callTimeout(0, TimeUnit.MILLISECONDS)",
    "正在通过本机代理下载", "正在直连下载", "fun versionFromAssetName", "Range", "val maxAttempts = MAX_ATTEMPTS",
    "downloadAttempt", "onStatus", "DownloadHttpError", "正在通过本机代理下载 $label…", "正在直连下载 $label…",
]:
    if needle not in um_text:
        errors.append(f"UpdateManager.kt 缺少（v0.3.5 代理优先 + 断点续传）：{needle}")

for needle in ["curl -4", "-x \"http://${PROXY_HOST}:${PROXY_PORT}\"", "local_proxy_listening", "0100007F:${_pl_hex} 00000000:0000 0A", "curl_post ipv4", "curl_post proxy", "wait_http_proc", "--connect-timeout 6 --max-time 12"]:
    if needle not in daemon_text:
        errors.append(f"qingyu_remote_daemon.sh 缺少（v0.3.5 IPv4 优先 + 本机代理兜底）：{needle}")
if "curl -sS --connect-timeout 8 --max-time 15" in daemon_text:
    errors.append("qingyu_remote_daemon.sh 仍使用 0.3.4 的 curl（无 -4 / 无代理兜底）")

if "# QINGYU_DAEMON_VER=0.3.12-port-dyn" not in rda_text:
    errors.append("RootDaemonInstaller.kt 缺少 v0.3.12 守护版本标记 0.3.12-port-dyn")

for needle in ["statusText", "正在下载"]:
    if needle not in subpages_now:
        errors.append(f"SettingsSubpages.kt 缺少（v0.3.5 下载通道文案）：{needle}")
for needle in ["statusText", "onStatus = { statusText ->"]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.5 下载通道状态）：{needle}")
if "自动切本机代理 127.0.0.1:${MihomoRuntime.MIXED_PORT}" not in rc_text:
    errors.append("RemoteControlScreen.kt 缺少（v0.3.5 心跳双通道说明，端口应动态读取 MihomoRuntime.MIXED_PORT）")

relay_dns_test = ROOT / "app/src/test/java/cc/tanin/qingyu/RelayDnsTest.kt"
if not relay_dns_test.exists():
    errors.append("缺少 RelayDnsTest.kt（v0.3.5 单元测试）")
else:
    rt = relay_dns_test.read_text(encoding="utf-8")
    for needle in [
        "isPoisonedIpFlagsFacebookIpv6AndCleanCloudflareIp",
        "2a03:2880:f131:83:face:b00c:0:25de",
        "104.21.10.20",
        "ipv4EntriesAreOrderedAheadOfIpv6AndPoisonedStripped",
        "safeDnsFallsBackToDohWhenSystemDnsReturnsPoisonedIpv6",
        "routePlannerOrdersChannelsByPreferenceAndReachability",
        "smartHttpDirectFailureFallsBackToLocalProxyChannel",
        "localProxyProbeDetectsListeningLoopbackSocket",
    ]:
        if needle not in rt:
            errors.append(f"RelayDnsTest.kt 缺少：{needle}")

# ---------------------------------------------------------------- v0.3.6 更新下载通道（自动 / 本机代理 / 5 大镜像 + 自定义 + 测速 / 直连 + 实时速度）
update_channels = ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/UpdateChannels.kt"
if not update_channels.exists():
    errors.append("缺少 core/net/UpdateChannels.kt（v0.3.6 更新下载通道 / 镜像 / 测速 / 速度格式化）")
else:
    uc_text = update_channels.read_text(encoding="utf-8")
    for needle in [
        "data class MirrorNode", "object UpdateMirrors", "AUTO_ID", "CUSTOM_ID", "fun builtinById",
        "fun normalizePrefix", "fun mirrorUrl", "fun customMirror", "fun enabledMirrors", "fun orderMirrors",
        "https://gh-proxy.org/", "https://gh-proxy.com/", "https://hk.gh-proxy.com/", "https://cdn.gh-proxy.com/", "https://ghproxy.net/",
        "enum class UpdateRouteKind", "data class UpdateRoute", "object UpdateRoutePlanner",
        "fun mirrorRoutes", "fun plan(", "fun emptyPlanMessage", "object SpeedFormat", "fun format(",
        "class SpeedMeter", "fun onProgress(", "data class MirrorProbeResult", "302 → 正常", "不可用",
        "fun orderProbeResults", "fun mirrorOrderFromProbe",
    ]:
        if needle not in uc_text:
            errors.append(f"UpdateChannels.kt 缺少（v0.3.6）：{needle}")

models_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/model/Models.kt").read_text(encoding="utf-8")
for needle in [
    "enum class UpdateChannel", "AUTO(", "PROXY(", "MIRROR(", "DIRECT(",
    "val updateChannel: UpdateChannel = UpdateChannel.AUTO", 'val selectedMirrorId: String = "auto"',
    'val customMirrorUrl: String = ""',
]:
    if needle not in models_text:
        errors.append(f"Models.kt 缺少（v0.3.6 更新下载偏好）：{needle}")

store_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/data/ConfigStore.kt").read_text(encoding="utf-8")
for needle in ["coerceInputValues = true", "UpdateChannel", "selectedMirrorId", "customMirrorUrl", "UpdateMirrors"]:
    if needle not in store_text:
        errors.append(f"ConfigStore.kt 缺少（v0.3.6 下载偏好持久化兜底）：{needle}")

for needle in [
    "data class UpdateDownloadConfig", "fun fromState(", "UpdateRoutePlanner.plan(", "fun probeMirrors",
    "fun probeMirror", "PROBE_TARGET_URL", "PROBE_RANGE", "bytes=0-65535", "MAX_ATTEMPTS = 3",
    "callTimeout(0, TimeUnit.MILLISECONDS)", "正在通过镜像", "保留 .part", "跨通道",
    "config: UpdateDownloadConfig = UpdateDownloadConfig()", "onSpeed: (bytesPerSecond: Long) -> Unit",
    "SpeedMeter", "UpdateRoutePlanner.plan(", "正在通过镜像 ${route.mirror?.name.orEmpty()", "followRedirects(true)",
    "extractTagFromHtml", "UpdateMirrors.mirrorUrl(", "proxyDownloadClients", "GET / Range 0-0".split(" / ")[0],
]:
    if needle not in um_text:
        errors.append(f"UpdateManager.kt 缺少（v0.3.6 通道 / 测速 / 速度）：{needle}")

notifier_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/UpdateNotifier.kt").read_text(encoding="utf-8")
for needle in ["QingyuApp", "UpdateDownloadConfig.fromState", "fetchLatestRelease(current, config)"]:
    if needle not in notifier_text:
        errors.append(f"UpdateNotifier.kt 缺少（v0.3.6 check_update 遵守下载通道）：{needle}")

for needle in [
    "下载通道", "镜像节点", "测速", "SegmentedToggle", "自定义镜像", "onProbeMirrors", "onSetUpdateChannel",
    "onSelectMirror", "onSetCustomMirrorUrl", "镜自动择优选".replace("镜", "") if False else "自动择优",
    "本机代理 127.0.0.1:", "SpeedFormat.format(state.speedBps)", "baseStatus.trimEnd", "· $speedLabel",
    "channelHintText", "MirrorProbeState",
]:
    if needle not in subpages_now:
        errors.append(f"SettingsSubpages.kt 缺少（v0.3.6 下载通道 UI）：{needle}")

for needle in [
    "MirrorProbeState", "setUpdateChannel", "setSelectedMirror", "setCustomMirrorUrl", "probeUpdateMirrors",
    "updateDownloadConfig", "onSpeed = { bytesPerSecond ->", "speedBps", "mirrorOrderFromProbe",
    "UpdateManager.probeMirrors(", "UpdateManager.fetchLatestRelease(current, config)",
]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.6 下载通道 / 测速）：{needle}")

nav_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/QingyuNavHost.kt").read_text(encoding="utf-8")
for needle in ["mirrorProbe = mirrorProbe", "onSetUpdateChannel", "onSelectMirror", "onSetCustomMirrorUrl", "onProbeMirrors"]:
    if needle not in nav_text:
        errors.append(f"QingyuNavHost.kt 缺少（v0.3.6 软件更新页回调）：{needle}")

update_test = ROOT / "app/src/test/java/cc/tanin/qingyu/UpdateChannelsTest.kt"
if not update_test.exists():
    errors.append("缺少 UpdateChannelsTest.kt（v0.3.6 单元测试）")
else:
    ut = update_test.read_text(encoding="utf-8")
    for needle in [
        "mirrorUrlBuilderNormalizesTrailingSlashWithoutDoubleSlashAndPreservesGithubUrl",
        "invalidCustomMirrorUrlIsRejected", "builtinMirrorsAreTheFiveVerifiedNodes",
        "routePlanHonorsAllFourChannelsWithProxyReachableTrueAndFalse",
        "mirrorSelectionSpecificAutoAndCustomAreRespected",
        "speedFormatterOutputsKbpsAndMbps",
        "speedMeterComputesWindowedBytesPerSecondAndHandlesRewrite",
        "probeResultLabelsCoverLatencyUnavailableAndRedirect",
    ]:
        if needle not in ut:
            errors.append(f"UpdateChannelsTest.kt 缺少：{needle}")

# ---------------------------------------------------------------- v0.3.8 修复节点筛选展开 / 订阅合体幂等 / Android DNS
for needle in ["fun expandGroupsWithNodes", "useProviders", "fun compileNodeFilter", "isFakeInfoNodeName"]:
    if needle not in ps_text:
        errors.append(f"ProfileUiSync.kt 缺少（v0.3.8 节点筛选展开）：{needle}")
for needle in ["val useProviders: List<String> = emptyList()"]:
    if needle not in models_text:
        errors.append(f"Models.kt ProxyGroup 缺少（v0.3.8）：{needle}")
for needle in ["parseProfileUi", "ProfileUiSync.expandGroupsWithNodes", "resyncActiveProfileGroups"]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.8 筛选组真实节点展开接线）：{needle}")
android_dns = engine_dir / "AndroidDns.kt"
if not android_dns.exists():
    errors.append("缺少 core/engine/AndroidDns.kt（v0.3.8 Android DNS 兜底）")
else:
    ad_text = android_dns.read_text(encoding="utf-8")
    for needle in [
        "object AndroidDns", "fun ensureAndroidSafe", "sanitizeServers", "223.5.5.5", "119.29.29.29",
        "https://dns.alidns.com/dns-query", "https://doh.pub/dns-query", "https://1.1.1.1/dns-query",
        "https://dns.google/dns-query", "default-nameserver", "proxy-server-nameserver", "system",
        "/etc/resolv.conf",
    ]:
        if needle not in ad_text:
            errors.append(f"AndroidDns.kt 缺少：{needle}")
if "AndroidDns.ensureAndroidSafe" not in engine_text:
    errors.append("MihomoEngine.kt 缺少（v0.3.8 Android DNS 兜底接线）：AndroidDns.ensureAndroidSafe")
for needle in ["fun isSystemDnsServer", "fun sanitizeDnsServer", "DEFAULT_BOOTSTRAP_NAMESERVERS", "DEFAULT_FALLBACK_NAMESERVERS"]:
    if needle not in (loon_dir / "YamlExporter.kt").read_text(encoding="utf-8"):
        errors.append(f"YamlExporter.kt 缺少（v0.3.8 Android DNS）：{needle}")
for needle in ["reattached", "attachProviderToUseGroups(lines, providerKey)"]:
    if needle not in mg_text:
        errors.append(f"SubscriptionMerger.kt 缺少（v0.3.8 幂等补挂）：{needle}")
ut3 = ui_test.read_text(encoding="utf-8") if ui_test.exists() else ""
for needle in [
    "expandGroupsWithNodesMatchesFilterRegexAndSkipsFakeBuiltinNodes",
    "expandGroupsWithNodesKeepsExplicitProxiesAtTopAndPreservesGroupRefs",
    "expandGroupsWithNodesInvalidRegexFallsBackGracefully",
    "expandGroupsWithNodesUseProviderWithoutFilterShowsAllRealNodes",
    "expandGroupsWithNodesNoMatchKeepsProviderPlaceholder",
]:
    if needle not in ut3:
        errors.append(f"ProfileUiSyncTest.kt 缺少（v0.3.8）：{needle}")
if "mergeReattachesExistingProviderToUseGroupsMissingIt" not in (merger_test.read_text(encoding="utf-8") if merger_test.exists() else ""):
    errors.append("SubscriptionMergerTest.kt 缺少（v0.3.8）：mergeReattachesExistingProviderToUseGroupsMissingIt")
yaml_test_text = (ROOT / "app/src/test/java/cc/tanin/qingyu/YamlExporterTest.kt").read_text(encoding="utf-8")
for needle in [
    "yamlExporterNeverEmitsSystemResolver", "androidDnsFixesSystemResolversAndMissingDefaultsInCustomYaml",
    "androidDnsInjectsBlockWhenCustomYamlHasNoDnsSection", "androidDnsLeavesHealthyExplicitDnsUnchanged",
]:
    if needle not in yaml_test_text:
        errors.append(f"YamlExporterTest.kt 缺少（v0.3.8 DNS）：{needle}")

# ---------------------------------------------------------------- v0.3.9 热修 AndroidDns 漏顶层 dns: 行
android_dns_path = engine_dir / "AndroidDns.kt"
if not android_dns_path.exists():
    errors.append("缺少 core/engine/AndroidDns.kt（v0.3.9 热修）")
else:
    ad_hotfix_text = android_dns_path.read_text(encoding="utf-8")
    for needle in ["out.add(lines[dnsIdx])", "detectInnerIndent", "v0.3.9 热修", "out.addAll(lines.subList(0, dnsIdx))"]:
        if needle not in ad_hotfix_text:
            errors.append(f"AndroidDns.kt 缺少（v0.3.9 热修）：{needle}")
    # 重建输出必须是 subList(0, dnsIdx) 之后紧跟 out.add(lines[dnsIdx])，再拼 inner（允许中间有注释行）
    if not re.search(
        r"out\.addAll\(lines\.subList\(0, dnsIdx\)\)\s*\n(?:\s*//[^\n]*\n)*\s*out\.add\(lines\[dnsIdx\]\)\s*\n(?:\s*//[^\n]*\n)*\s*out\.addAll\(inner\)",
        ad_hotfix_text,
    ):
        errors.append("AndroidDns.kt 重建分支顺序不对：subList(0, dnsIdx) 之后必须紧跟 out.add(lines[dnsIdx]) 再 out.addAll(inner)")
dns_test = ROOT / "app/src/test/java/cc/tanin/qingyu/AndroidDnsTest.kt"
if not dns_test.exists():
    errors.append("缺少 AndroidDnsTest.kt（v0.3.9 回归单测）")
else:
    dt_text = dns_test.read_text(encoding="utf-8")
    for needle in [
        "androidDnsChangedOutputKeepsTopLevelDnsHeaderAndValidIndentation",
        "androidDnsRealisticProfileKeepsDnsHeaderLineByLine",
        "androidDnsReplacementOfEnableFalseKeepsHeaderAndIndent",
        "androidDnsKeepsFourSpaceIndentOfCustomDnsSection",
        "androidDnsRewritesFlowStyleDnsWithoutDuplicatingHeader",
        "androidDnsEmptyDnsSectionStillKeepsHeaderWithDefaultIndent",
        "androidDnsHealthyProfileIsReturnedUntouched",
    ]:
        if needle not in dt_text:
            errors.append(f"AndroidDnsTest.kt 缺少（v0.3.9）：{needle}")

# ---------------------------------------------------------------- v0.3.10 双层 DoH 锁死 IP（假 IPv4 DNS 污染根治）
rd_v310 = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/net/RelayDns.kt").read_text(encoding="utf-8") if relay_dns.exists() else ""
for needle in [
    "isDohFirstHost", "DOH_FIRST_SUFFIX", 'DOH_FIRST_SUFFIX = ".workers.dev"',
    "POISONED_IPV4_PREFIXES", "199.59.148.", "199.59.149.", "199.59.150.",
    "104.244.42.", "104.244.43.", "31.13.", "157.240.", "69.63.", "173.252.",
    "DoH 优先",
]:
    if needle not in rd_v310:
        errors.append(f"RelayDns.kt 缺少（v0.3.10 DoH 优先 / 假 IPv4 过滤）：{needle}")

rt_v310 = relay_dns_test.read_text(encoding="utf-8") if relay_dns_test.exists() else ""
for needle in [
    "isPoisonedIpFlagsFakeIpv4PrefixesFromCarrierDns",
    "isDohFirstHostMatchesWorkersDevOnly",
    "safeDnsUsesDohFirstForWorkersDevEvenWhenSystemReturnsUnlistedFakeIpv4",
    "safeDnsWorkersDevFallsBackToFilteredSystemDnsWhenDohFailsOrReturnsPoison",
    "199.59.148.247",
    "203.0.113.9",
]:
    if needle not in rt_v310:
        errors.append(f"RelayDnsTest.kt 缺少（v0.3.10）：{needle}")

for needle in [
    "QINGYU_DAEMON_VER=0.3.12-port-dyn", "ver=0.3.12-port-dyn",
    "extract_relay_host", "is_poisoned_ipv4", "doh_resolve_ip", "doh_json_ipv4_candidates",
    "is_ipv4_literal", "IP_CACHE_TTL=600", "relay.ip",
    "223.5.5.5/resolve", "1.1.1.1/dns-query", "Accept: application/dns-json",
    '--resolve "${RELAY_HOST}:${RELAY_PORT}:${_curl_pin}"',
    "199.59.148.*", "104.244.42.*", "31.13.*", "157.240.*", "69.63.*", "173.252.*",
    "DOH_FROM_CACHE", "curl_post pin", "curl_post proxy", "curl_post ipv4",
]:
    if needle not in daemon_text:
        errors.append(f"qingyu_remote_daemon.sh 缺少（v0.3.10 DoH 锁 IP）：{needle}")
if "cur --resolve" in daemon_text:
    errors.append("qingyu_remote_daemon.sh 注释拼写错误：cur --resolve")
if "https://" in "".join(line for line in daemon_text.splitlines() if "223.5.5.5" in line or "1.1.1.1" in line):
    errors.append("qingyu_remote_daemon.sh 的 DoH 端点不要写死 https:// 字面量（应走 $DOH_SCHEME）")

daemon_test = ROOT / "tools/test_daemon_doh.sh"
if not daemon_test.exists():
    errors.append("缺少 tools/test_daemon_doh.sh（v0.3.10 守护脚本本地单测）")
else:
    try:
        proc = subprocess.run(["sh", str(daemon_test)], capture_output=True, text=True, timeout=120)
        if proc.returncode != 0:
            tail_out = ((proc.stdout or "") + (proc.stderr or "")).strip().splitlines()[-8:]
            errors.append("tools/test_daemon_doh.sh 未通过：" + " | ".join(tail_out))
    except Exception as e:  # noqa: BLE001
        errors.append(f"tools/test_daemon_doh.sh 运行异常：{e}")

# ---------------------------------------------------------------- v0.3.12 Root 守护动态端口（不再写死 7890）
for needle in [
    "resolve_proxy_port", "read_proxy_port_file", "port_is_listening", "proc_port_hex",
    'PROXY_FALLBACK_PORT="7222"', 'PROXY_DEFAULT_PORT="7890"', "proxy.port",
    '0100007F:${_pl_hex} 00000000:0000 0A', "tr 'a-f' 'A-F'",
]:
    if needle not in daemon_text:
        errors.append(f"qingyu_remote_daemon.sh 缺少（v0.3.12 守护动态端口）：{needle}")
if 'PROXY_PORT="7890"' in daemon_text:
    errors.append("qingyu_remote_daemon.sh 仍写死 PROXY_PORT=\"7890\"（v0.3.12 应动态解析）")
if 'PROXY_PORT_NAME = "proxy.port"' not in engine_text or 'PROXY_PORT_NAME).writeText(ports.httpPort.toString())' not in engine_text:
    errors.append("MihomoEngine.kt 缺少（v0.3.12 写守护 proxy.port）")
if 'fun runtimePorts(' not in engine_text:
    errors.append("MihomoEngine.kt 缺少 runtimePorts（v0.3.12 端口对齐）")

# ---------------------------------------------------------------- v0.3.13 悬空刷新 / 隐藏内部 provider 占位 / 嵌套穿透 / 可用策略收敛
for needle in ["refreshPulse", "mutableIntStateOf", "animateToHidden", "delay(160)", "runCatching"]:
    if needle not in pr_text:
        errors.append(f"QyPullRefresh.kt 缺少（v0.3.13 修复悬空刷新圆圈）：{needle}")

pd_file = ROOT / "app/src/main/java/cc/tanin/qingyu/core/policy/PolicyDisplay.kt"
if not pd_file.exists():
    errors.append("缺少 core/policy/PolicyDisplay.kt（v0.3.13 策略展示层纯逻辑）")
else:
    pd_text = pd_file.read_text(encoding="utf-8")
    for needle in [
        "data class EffectiveTarget", "object PolicyDisplay", "fun resolveEffectiveTarget(",
        "fun isInternalProviderPlaceholder(", "fun memberLabel(", "fun allMembersPlaceholder(",
        "fun groupHint(", "fun isCoreBuiltinPolicy(", "MAX_DEPTH = 6", "qingyu-sub-",
        "无匹配节点（未命中筛选条件）", "订阅筛选无命中", "自动测速优选最低延迟节点（以下为组内候选）",
        "按顺序自动故障切换（前者不可用时切换）", "按策略自动负载均衡分发", "选择成员（点一下切换）",
    ]:
        if needle not in pd_text:
            errors.append(f"PolicyDisplay.kt 缺少（v0.3.13）：{needle}")

for needle in ["PolicyDisplay", "resolveEffectiveTarget", "allMembersPlaceholder", "isInternalProviderPlaceholder", "groupHint", "onOpenGroup"]:
    if needle not in policies_now:
        errors.append(f"PoliciesScreen.kt 缺少（v0.3.13 占位隐藏/嵌套穿透）：{needle}")

pd_test = ROOT / "app/src/test/java/cc/tanin/qingyu/PolicyDisplayTest.kt"
if not pd_test.exists():
    errors.append("缺少 PolicyDisplayTest.kt（v0.3.13 单元测试）")
else:
    pdt_text = pd_test.read_text(encoding="utf-8")
    for needle in [
        "resolveEffectiveTarget", "cycleIsDetectedAndStops", "deepNestingIsCappedAtSixLayers",
        "internalPlaceholderIsNeverShownRaw", "groupHintMatchesEachType", "coreBuiltinPoliciesAreDistinguishedFromCompatVariants",
    ]:
        if needle not in pdt_text:
            errors.append(f"PolicyDisplayTest.kt 缺少（v0.3.13）：{needle}")

# ---------------------------------------------------------------- v0.3.14 SEC-42 局域网代理鉴权持久化接线
for needle in ["onSetWifiAuth = {", "viewModel.setWifiAuth("]:
    if needle not in nh_text2:
        errors.append(f"QingyuNavHost.kt 缺少（v0.3.14 局域网鉴权接线）：{needle}")
vm_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/QingyuViewModel.kt").read_text(encoding="utf-8")
for needle in ["fun setWifiAuth(", "wifiAuthEnabled = enabled", "wifiAuthUser = user", "wifiAuthPass = pass"]:
    if needle not in vm_text:
        errors.append(f"QingyuViewModel.kt 缺少（v0.3.14 局域网鉴权持久化）：{needle}")

# ---------------------------------------------------------------- v0.3.15 四道护栏（SEC-44 / SIGN-47 / JNI-46 / DAEMON-45）
for needle in ["skip-auth-prefixes: [", "::1/128", "账号含冒号"]:
    if needle not in engine_text:
        errors.append(f"MihomoEngine.kt 缺少（v0.3.15 SEC-44 回环放行 / 冒号账号拦截）：{needle}")
jni_text = (ROOT / "core-native/jni_bridge.c").read_text(encoding="utf-8")
for needle in ["(*env)->ExceptionClear(env);", "updateConfig: out of memory"]:
    if needle not in jni_text:
        errors.append(f"jni_bridge.c 缺少（v0.3.15 JNI-46 失败路径加固）：{needle}")
rda_text2 = (ROOT / "app/src/main/res/raw/qingyu_remote_daemon.sh").read_text(encoding="utf-8")
for needle in ['AUTH_HDR="$BASE/auth.hdr"', "detect_physical_iface", "--interface"]:
    if needle not in rda_text2:
        errors.append(f"qingyu_remote_daemon.sh 缺少（v0.3.15 DAEMON-45）：{needle}")
pr_ai_review = ROOT / ".github/workflows/pr-ai-review.yml"
if not pr_ai_review.exists():
    errors.append("缺少 .github/workflows/pr-ai-review.yml（v0.3.15 PR 只读 AI 初审）")
else:
    par_text = pr_ai_review.read_text(encoding="utf-8")
    for needle in ["PR AI Review (Read-only)", "pull_request:", "contents: read"]:
        if needle not in par_text:
            errors.append(f"pr-ai-review.yml 缺少（v0.3.15）：{needle}")

# ---------------------------------------------------------------- v0.3.16 DEV-49 多机隔离自动 deviceId
dev_id_file = ROOT / "app/src/main/java/cc/tanin/qingyu/core/remote/DeviceId.kt"
if not dev_id_file.exists():
    errors.append("缺少 core/remote/DeviceId.kt（v0.3.16 DEV-49 稳定 deviceId）")
else:
    did_text = dev_id_file.read_text(encoding="utf-8")
    for needle in ["object DeviceId", "fun normalizeModel(", "fun shortHash(", "fun format(", "UNKNOWN_HASH", "MAX_SLUG = 24"]:
        if needle not in did_text:
            errors.append(f"DeviceId.kt 缺少（v0.3.16）：{needle}")
rc_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/remote/RemoteController.kt").read_text(encoding="utf-8")
for needle in ["fun deviceId(context: Context): String", "Settings.Secure.ANDROID_ID", "DeviceId.format(", "Build.MODEL"]:
    if needle not in rc_text:
        errors.append(f"RemoteController.kt 缺少（v0.3.16 DEV-49）：{needle}")
rs_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/remote/RemoteSnapshot.kt").read_text(encoding="utf-8")
for needle in ["deviceId: String? = null", 'put("deviceId", deviceId)']:
    if needle not in rs_text:
        errors.append(f"RemoteSnapshot.kt 缺少（v0.3.16 DEV-49）：{needle}")
qrs_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/core/remote/QingyuRemoteService.kt").read_text(encoding="utf-8")
for needle in ["RemoteController.deviceId(", "RemoteSnapshot.build(state, nowMap, deviceId)"]:
    if needle not in qrs_text:
        errors.append(f"QingyuRemoteService.kt 缺少（v0.3.16 DEV-49）：{needle}")
rcs_text = (ROOT / "app/src/main/java/cc/tanin/qingyu/ui/screens/RemoteControlScreen.kt").read_text(encoding="utf-8")
for needle in ["本机设备标识（deviceId）", "自定义域名替代 *.workers.dev"]:
    if needle not in rcs_text:
        errors.append(f"RemoteControlScreen.kt 缺少（v0.3.16 DEV-49）：{needle}")
did_test = ROOT / "app/src/test/java/cc/tanin/qingyu/DeviceIdTest.kt"
if not did_test.exists():
    errors.append("缺少 DeviceIdTest.kt（v0.3.16 单元测试）")
else:
    didt_text = did_test.read_text(encoding="utf-8")
    for needle in ["normalizeModelFoldsSeparatorsAndCapsLength", "shortHashIsSixLowercaseHexAndStable", "formatIsDeterministicAndDegradesSafely"]:
        if needle not in didt_text:
            errors.append(f"DeviceIdTest.kt 缺少（v0.3.16）：{needle}")

# ---------------------------------------------------------------- 汇总
if warnings:
    print("警告：")
    for w in warnings:
        print("  -", w)

if errors:
    print(f"失败：发现 {len(errors)} 个问题")
    for e in errors:
        print("  ✗", e)
    sys.exit(1)

print(f"OK：XML / YAML / Kotlin 括号 / 工程内 import / 密钥扫描 / Manifest 全部通过（扫描 {sum(1 for _ in ROOT.rglob('*.kt'))} 个 .kt/.kts 文件）")
