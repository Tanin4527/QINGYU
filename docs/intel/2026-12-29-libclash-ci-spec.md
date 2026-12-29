# 2026-12-29 build-libclash.yml 产物校验清单规范（RES-85）

- 员工：muse-02（座位 85）
- 范围：只给 `build-libclash.yml` 的产物校验规范，不碰 `.github/workflows/`，
  不改任何代码。workflow 本体由维护者按本文落地（见 §9 跟进项）。
- 现状基线（2026-12-29 的 `main`）：`.github/workflows/` 下只有
  `build-apk.yml`、`pr-check.yml`、`pr-ai-review.yml`，
  `core-native/README.md` 引用的 `build-libclash.yml` 尚不存在；
  `core-native/` 已有 `bridge.go`（Go c-shared 产 `libclash.so`）、
  `jni_bridge.c` + `CMakeLists.txt`（产 `libbridge.so`，硬链接
  `prebuilt/<abi>/libclash.so`，缺失即 `FATAL_ERROR`，已带 16 KB 对齐链接参数）。
  `app/build.gradle.kts` 的 `minSdk = 26`、`targetSdk = 35`；
  `core-native/go.mod` 固定 `github.com/metacubex/mihomo v1.19.36`、Go 1.23。
- 参考模式：boxproxy 的「产物 + `SHA256SUMS` + `BUILD_INFO`」三件套——
  二进制本身、逐文件 SHA-256 清单、可机读的构建溯源信息，校验方拿到三者
  即可离线复核「这是什么、谁编的、字节有没有被换过」。本文把该模式
  落到轻羽的双 `.so` 产物上；上游字段细节未逐项核实，本文字段为轻羽自定，
  不声称与 boxproxy 逐字一致。
- 真机验证：未验证（本文是规范，未实际编译任何 `.so`）。

## 0. 总原则（fail-closed）

1. **任一校验不过，整步失败、产物不上传。** 所有校验 step 不得写
   `continue-on-error: true`，校验命令后不得跟 `|| true`；
   shell 统一 `set -euo pipefail`。
2. **先校验、后生成清单、最后上传。** 顺序固定：构建 → 结构校验
   （ELF/对齐/符号，§4）→ 生成 `BUILD_INFO` 与 `SHA256SUMS`（§5、§6）
   → 自校验清单（§6.3）→ `upload-artifact`。上传 step 依赖前面全部成功，
   不用 `if: always()` 上传半成品（调试需要时另开独立的失败产物 step，
   名称必须带 `-failed` 后缀，且永不被下游消费）。
3. **哈希对象是最终字节。** strip、改名、拷贝等一切会改字节的动作必须在
   生成 `SHA256SUMS` 之前完成；清单生成后再动任何产物文件即视为违规，
   必须重跑 §5–§6。
4. **工具链钉死版本，不用浮动标签。** NDK、Go、CMake 都写确切版本号；
   实际版本与钉死版本不一致直接失败（§2），不「能编就行」。
5. **清单不含秘密。** `BUILD_INFO` 只写 §5 白名单字段；不 dump 环境变量、
   不写 runner 主机名/用户名/绝对路径、不写任何令牌或订阅信息。

## 1. 产物布局

CI 产物目录固定为（ABI 目录名与 Android `jniLibs` 约定一致）：

```text
dist/
└── arm64-v8a/
    ├── libclash.so      # Go c-shared（mihomo 内核 + bridge.go 导出）
    ├── libbridge.so     # C JNI 桥，DT_NEEDED 依赖 libclash.so
    ├── BUILD_INFO       # 构建溯源（§5）
    └── SHA256SUMS       # 逐文件 SHA-256（§6）
```

- 当前只编 `arm64-v8a`（与 `core-native/README.md` 口径一致）。将来加 ABI 时，
  每个 ABI 一个子目录、各自一份 `BUILD_INFO` + `SHA256SUMS`，
  不共用清单，避免跨 ABI 串文件。
- `libclash.h`（c-shared 生成头文件）是构建中间物，不进产物目录；
  若将来要分发，必须同时进 `SHA256SUMS`。
- 产物目录里出现上表之外的任何文件（尤其额外的 `.so`）即失败（§7），
  防止旧缓存或误拷贝的二进制混入。

## 2. 工具链钉版

| 组件 | 规范 | 说明 |
| --- | --- | --- |
| NDK | 二选一钉死：r28c（`28.2.13676358`）或 r29（`29.0.14206865`） | 两者均 ≥ r28、默认 16 KB 对齐（见 `2026-12-28-jni-build-recipe.md` §2.3）；首版建议 r28c。**两个 `.so` 必须由同一 NDK 编译**，禁止 libclash 用 r28c、libbridge 用 r29 混编。升级 NDK 走独立 PR 并重跑全部校验 |
| clang target | `aarch64-linux-android26-clang` | 后缀 `26` = `minSdk`，与 `app/build.gradle.kts` 对齐；minSdk 变化时此值与本文一起改 |
| Go | 与 `core-native/go.mod` 的 `go` 指令一致（当前 1.23） | CI 用 `setup-go` 的 `go-version-file: core-native/go.mod`，避免两处版本号漂移 |
| CMake | 钉死确切版本并记入 `BUILD_INFO` | `core-native/CMakeLists.txt` 要求 ≥ 3.22 |

构建前先断言工具链（任一不符即失败）：

```bash
set -euo pipefail
NDK_BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
test -x "$NDK_BIN/aarch64-linux-android26-clang"
test -x "$NDK_BIN/llvm-readelf"
"$NDK_BIN/aarch64-linux-android26-clang" --version   # 输出记入日志，并与 BUILD_INFO 对照
grep -E '^Pkg.Revision' "$ANDROID_NDK_HOME/source.properties"  # 须等于钉死的 NDK 版本
go version                                            # 须与 go.mod 一致
```

## 3. 构建步骤（规范口径，命令细节以维护者落地为准）

1. checkout 到确切 commit（记录完整 SHA 进 `BUILD_INFO`，不用分支名代替）。
2. 按 §2 装钉版 NDK / Go / CMake，并跑工具链断言。
3. 编 `libclash.so`：`GOOS=android GOARCH=arm64 CGO_ENABLED=1`，
   `CC` 指向 `aarch64-linux-android26-clang`，`go build -trimpath
   -buildmode=c-shared`。16 KB 对齐参数经外部链接器显式传入
   （`-ldflags` 的 `-extldflags` 带
   `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`），
   不只依赖 NDK r28+ 的默认值——显式参数 + §4 实测双保险。
4. 把 `libclash.so` 暂存到 `core-native/prebuilt/arm64-v8a/`，
   CMake 编 `libbridge.so`（`CMakeLists.txt` 已硬链接、缺失即报错，
   且已带同样的对齐参数；保持「缺失即失败」，不写「存在才链接」）。
5. 两个 `.so` 拷入 `dist/arm64-v8a/`；如需 strip，在此之前完成，
   且两个 `.so` 用同一 strip 策略（记入 `BUILD_INFO`）。

## 4. 结构校验（双 `.so` 都要过，缺一不可）

对 `libclash.so` 与 `libbridge.so` **逐个**执行以下全部检查。
任何一项解析失败、输出为空、找不到预期项，都按失败处理，
不允许「读不到就跳过」。

### 4.1 基本形态

- 文件存在且非空（`test -s`）。
- ELF64、AArch64、动态库（`ET_DYN`）：

```bash
"$NDK_BIN/llvm-readelf" -h dist/arm64-v8a/libclash.so
# 断言：Class=ELF64，Machine=AArch64，Type=DYN
```

### 4.2 16 KB PT_LOAD 对齐（核心项）

每个 `PT_LOAD` 段的 `Align` 必须 ≥ `0x4000`（16384，即 `2**14`），
且至少存在一个 `PT_LOAD`。校验命令：

```bash
"$NDK_BIN/llvm-readelf" -Wl dist/arm64-v8a/libclash.so
"$NDK_BIN/llvm-readelf" -Wl dist/arm64-v8a/libbridge.so
```

人工看输出不算校验，CI 必须机检。参考实现（维护者可等价改写，
但语义不得放宽）：

```bash
check_16kb() {
  local so="$1"
  "$NDK_BIN/llvm-readelf" -Wl "$so" | awk '
    $1 == "LOAD" {
      found = 1
      align = strtonum($NF)          # 最后一列为 Align，如 0x4000
      if (align < 16384) { printf "PT_LOAD align too small: %s\n", $0 > "/dev/stderr"; bad = 1 }
    }
    END {
      if (!found) { print "no PT_LOAD segment" > "/dev/stderr"; exit 1 }
      exit bad
    }'
}
check_16kb dist/arm64-v8a/libclash.so
check_16kb dist/arm64-v8a/libbridge.so
```

注意：

- `awk` 的 `strtonum` 是 gawk 扩展；runner 上若非 gawk，
  维护者须换等价解析（如 python3），但「每个 LOAD 都查、无 LOAD 即失败、
  解析不出 align 即失败」的语义不变。解析失败时 `align` 为 0，
  上面的 `< 16384` 判定天然 fail-closed，不要给它加默认值兜底。
- 同时留意 `GNU_RELRO` 段：其 `Align` 同样应 ≥ `0x4000`；
  若出现 RELRO 对齐小于 16 KB，按失败处理并在日志中单独标出，
  不要只查 LOAD 就放行。
- 两个 `.so` 分开查、分开报：日志里写清是哪个文件、哪个段不合格，
  禁止只报一个笼统的「对齐失败」。

### 4.3 依赖与导出符号

- `libbridge.so` 的 `DT_NEEDED` 必须包含 `libclash.so`
  （证明桥确实链接了内核，而不是编出一个空桥）：

```bash
"$NDK_BIN/llvm-readelf" -d dist/arm64-v8a/libbridge.so | grep -F 'libclash.so'
```

- `libclash.so` 必须导出 `core-native/README.md` 约定的符号
  `qingyu_core_init`、`qingyu_update_config`、`qingyu_start`、
  `qingyu_stop`、`qingyu_free_string`，逐个断言、缺一即失败：

```bash
for sym in qingyu_core_init qingyu_update_config qingyu_start \
           qingyu_stop qingyu_free_string; do
  "$NDK_BIN/llvm-nm" -D --defined-only dist/arm64-v8a/libclash.so \
    | grep -qw "$sym" || { echo "missing export: $sym" >&2; exit 1; }
done
```

- `DT_NEEDED` 里出现意料之外的私有库路径（绝对路径、runner 本地路径）
  即失败；只允许系统库（`liblog.so`、`libdl.so`、`libc.so` 等）
  与 `libclash.so` 本身。

## 5. BUILD_INFO 格式

纯文本 `key=value`，一行一键，UTF-8、LF 换行、无 BOM。
**只写不读执行**：消费方必须按白名单逐行解析，永不 `source` 它
（与 RES-83 对 boxproxy `settings.ini` 的结论同一原则：配置即数据，
不是代码）。未知键忽略、缺必填键整组拒绝。

必填字段：

| 键 | 值口径 | 示例（占位） |
| --- | --- | --- |
| `schema_version` | 本文格式版本，首版 `1` | `1` |
| `git_commit` | checkout 的完整 40 位 SHA | `<40 位十六进制>` |
| `git_ref` | 触发 ref（分支/标签名） | `main` |
| `workflow_run_id` | GitHub Actions run id | `<数字>` |
| `built_at_utc` | 构建完成时间，ISO 8601 UTC | `2026-12-29T00:00:00Z` |
| `abi` | 固定 `arm64-v8a` | `arm64-v8a` |
| `android_api` | clang target 后缀，须等于 minSdk | `26` |
| `ndk_version` | §2 钉死的确切版本 | `28.2.13676358` |
| `clang_target` | 固定字符串 | `aarch64-linux-android26-clang` |
| `go_version` | `go version` 实测值 | `go1.23.x` |
| `mihomo_version` | `go.mod` 中 mihomo 版本 | `v1.19.36` |
| `build_tags` | 实际 build tags，无则写空 | `` |
| `strip` | `yes` / `no` | `yes` |
| `libclash_sha256` / `libbridge_sha256` | 对应 `.so` 的 SHA-256（小写十六进制） | `<64 位十六进制>` |
| `libclash_size` / `libbridge_size` | 字节数 | `<数字>` |
| `libclash_pt_load_align_min` / `libbridge_pt_load_align_min` | §4.2 实测的最小 PT_LOAD align（十进制） | `16384` |

规则：

- `BUILD_INFO` **不包含自身与 `SHA256SUMS` 的哈希**（避免循环定义）；
  它自身的完整性由 `SHA256SUMS` 覆盖（§6）。
- 字段值不得含空格与换行（`build_tags` 用逗号分隔），保证逐行解析无歧义。
- `built_at_utc` 与 `workflow_run_id` 使每次构建的 `BUILD_INFO` 不同，
  这是溯源需要；不要为了「可复现」删掉它们，也不要反过来声称
  产物可逐字节复现——当前规范不承诺 reproducible build。

## 6. SHA256SUMS 格式与自校验

### 6.1 格式

GNU coreutils 标准格式，一行一个文件：
`<64 位小写十六进制 SHA-256><两个空格><相对路径>`，LF 换行，
按路径字典序排序。覆盖范围固定三项：

```text
<sha256>  BUILD_INFO
<sha256>  libbridge.so
<sha256>  libclash.so
```

（示例为占位，真实值由 CI 计算；路径相对 `dist/arm64-v8a/`，
不带 `./` 前缀、不带绝对路径。）

### 6.2 生成

```bash
cd dist/arm64-v8a
sha256sum BUILD_INFO libbridge.so libclash.so > SHA256SUMS
```

生成前先写好 `BUILD_INFO`（其中两个 `.so` 的哈希与此处同源计算，
§6.3 交叉核对）。`SHA256SUMS` 不包含自身。

### 6.3 自校验（上传前必跑）

```bash
cd dist/arm64-v8a
sha256sum -c --strict SHA256SUMS
```

并交叉核对三处一致，任一不一致即失败：

1. `BUILD_INFO` 的 `libclash_sha256` / `libbridge_sha256`
   与 `SHA256SUMS` 对应行相同；
2. `BUILD_INFO` 的 `ndk_version` / `android_api` / `mihomo_version`
   与 §2 钉版、`minSdk`、`go.mod` 相同；
3. `dist/arm64-v8a/` 实际文件集合与 §1 表格完全一致（不多不少）。

## 7. fail-closed 条件汇总

出现以下任一情况，workflow 必须红灯且不上传产物：

| 类别 | 条件 |
| --- | --- |
| 工具链 | NDK 版本 ≠ 钉死值；`aarch64-linux-android26-clang` 或 `llvm-readelf` 不存在；Go 版本与 `go.mod` 不一致 |
| 产物缺失 | 任一 `.so` 不存在、为空，或 `dist/arm64-v8a/` 出现表外文件 |
| ELF 形态 | 非 ELF64 / 非 AArch64 / 非 `ET_DYN`；`llvm-readelf` 解析报错或输出为空 |
| 16 KB 对齐 | 任一 `.so` 无 `PT_LOAD`，或任一 `PT_LOAD` / `GNU_RELRO` 的 align < `0x4000`，或 align 解析不出 |
| 链接关系 | `libbridge.so` 的 `DT_NEEDED` 不含 `libclash.so`，或含绝对路径/私有库 |
| 导出符号 | `libclash.so` 缺 §4.3 任一 `qingyu_*` 导出 |
| 清单 | `BUILD_INFO` 缺必填字段；`sha256sum -c --strict` 失败；§6.3 三处交叉核对任一不一致 |
| 流程 | 任一校验 step 被 `continue-on-error` / `|| true` 吞掉（code review 项，CI 本身查不出，靠 PR 审核盯） |

## 8. 消费方校验（下载/集成时）

谁把产物带进 APK 或分发，谁先复核，不信任传输过程：

1. 在产物目录跑 `sha256sum -c --strict SHA256SUMS`，失败即拒绝使用，
   不回退到本地缓存的旧 `.so` 冒充。
2. 解析 `BUILD_INFO`（白名单 `key=value`，不 source）：核对
   `git_commit` 是预期提交、`abi`/`android_api` 与目标一致、
   `mihomo_version` 是预期内核版本。
3. 解压/拷贝后对两个 `.so` 重跑 §4.2 的 `llvm-readelf -Wl` 机检
   （或等价 ELF 解析），确认对齐在搬运后未被破坏。
4. 说明边界：`SHA256SUMS` 与产物同渠道分发时只能防传输损坏与误替换，
   不能单独证明来源真实。若要防供应链投毒，维护者后续可加
   GitHub artifact attestation（`actions/attest-build-provenance`）
   或签名，消费方再验 attestation；在此之前不要在文案里声称
   「已签名/已公证」。

## 9. 需要维护者跟进（本单不碰 workflow）

1. 新建 `.github/workflows/build-libclash.yml` 并按本文落地：
   触发条件建议手动 + `core-native/**` 路径（与 `core-native/README.md`
   口径一致），产物名建议 `libclash-arm64-v8a-<短 commit>`。
2. 落地时确认 §4.2 的 awk 解析在 runner 上可用（gawk `strtonum`），
   不可用则换 python3 等价实现并保持 fail-closed 语义。
3. 决定是否加 artifact attestation（§8.4）；加之前对外文案只写
   「附 SHA-256 清单」，不写签名类表述。
4. `build-apk.yml` 将来消费本产物时，按 §8 在集成 step 内复核，
   不要只在构建侧验一次就全程信任。

## 10. 验收对照

- [x] 仅新增 `docs/intel/2026-12-29-libclash-ci-spec.md` 一个文件
- [x] 含 16 KB `PT_LOAD` 对齐校验命令（`llvm-readelf -Wl` 双检
      `libclash.so` 与 `libbridge.so`，§4.2 含机检脚本）
- [x] 含 `SHA256SUMS` / `BUILD_INFO` 格式（§5、§6）与 fail-closed 条件（§7）
- [x] 覆盖 NDK r28c/r29 钉版与 `aarch64-linux-android26-clang`（§2）
- [x] 不碰 `.github/workflows/`；CI 结果见 PR
- 真机验证：未验证（规范文档，未编译、未上机）
