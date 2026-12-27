# 2026-12-28 v0.4.0 开工前实证：mihomo DefaultSocketHook / libclash.so JNI 构建配方

- 员工：muse-11（RES-13，座位 13）
- 范围：MetaCubeX/mihomo v1.19.36、MetaCubeX/ClashMetaForAndroid（CMFA）v2.11.39、FlClash v0.9.5（换 Concord 核前最后一个 Go 核稳定版）、Android 16 KB 页
- 约束：只产出本报告，不改任何 Kotlin 业务代码与 workflow。未做真机验证，未实际编译 libclash.so。
- 严重度：致命 / 严重 / 体验 / 细节

## 结论先行

1. **【致命】上游 mihomo v1.19.36 原样导出 `dialer.DefaultSocketHook`，不需要 CMFA 的 android-real patch。** 该变量就在上游 `component/dialer/socket_hook.go`，注释明写「never change type traits because it's used in CMFA」。CMFA 当前子模块钉的提交与 v1.19.36 标签提交完全相同，CMFA 只是给这个变量赋值。轻羽 v0.4.0 可以直接依赖上游标签，不必维护 mihomo fork。
2. **【严重】「FlClash / CMFA 都是 c-shared」这个前提只对了一半。** CMFA 是 c-shared（`libclash.so` + 小 C JNI 桥 `libbridge.so`）；FlClash v0.9.5 已改用 gomobile bind 产 AAR，再把 `libgojni.so` 改名为 `libclash.so`。轻羽要手写 JNI 桥就照 CMFA，要省桥接代码就照 FlClash 的 gomobile，两条路的构建配方不能混抄。
3. **【严重】16 KB 对齐靠 NDK 版本，不靠手写参数兜底。** NDK r28 及以上默认 16 KB 对齐；CMFA 用 NDK 29、FlClash 用 NDK r28c，都在安全线内。轻羽若用 r27 或更低，必须给 Go 外部链接器和 CMake 桥同时加 `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`，且最终以 `llvm-readelf` 查每个 64 位 `.so` 的 PT_LOAD 对齐为准。

---

## 1. DefaultSocketHook：上游原样导出，实证

### 1.1 上游定义

mihomo v1.19.36 标签提交 `d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`（2026-12-24），`component/dialer/socket_hook.go` 全文核心只有三行定义：

```go
// SocketControl
// never change type traits because it's used in CMFA
type SocketControl func(network, address string, conn syscall.RawConn) error

// DefaultSocketHook
// never change type traits because it's used in CMFA
var DefaultSocketHook SocketControl
```

证据：https://github.com/MetaCubeX/mihomo/blob/d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0/component/dialer/socket_hook.go

同目录 `dialer.go` 在拨号与监听路径上消费它：hook 非空时忽略 `interfaceName`、`routingMark`（及 TFO），并把 `net.Dialer` / `net.ListenConfig` 的 Control 回调转给 hook。证据：https://github.com/MetaCubeX/mihomo/blob/d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0/component/dialer/dialer.go

### 1.2 CMFA 没有打 patch，只是赋值

- CMFA v2.11.39（提交 `1ab81ff2d57b75358ce18c8eaa179afbbf6428fc`，2026-12-24）的 `.gitmodules` 把 `core/src/foss/golang/clash` 指向 `https://github.com/MetaCubeX/mihomo`，子模块钉的提交正是 `d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0`，与上游 v1.19.36 标签提交逐字相同。`core/src/main/golang/go.mod` 用 `replace github.com/metacubex/mihomo => ../../foss/golang/clash` 把依赖换到该子模块。
- CMFA 侧唯一的接线在 `core/src/main/golang/native/delegate/init.go` 的 `Init()` 里：

```go
dialer.DefaultSocketHook = func(network, address string, conn syscall.RawConn) error {
    if platform.ShouldBlockConnection() {
        return errBlocked
    }
    return conn.Control(func(fd uintptr) {
        app.MarkSocket(int(fd))
    })
}
```

证据：https://github.com/MetaCubeX/ClashMetaForAndroid/blob/1ab81ff2d57b75358ce18c8eaa179afbbf6428fc/core/src/main/golang/native/delegate/init.go ；https://github.com/MetaCubeX/ClashMetaForAndroid/blob/1ab81ff2d57b75358ce18c8eaa179afbbf6428fc/.gitmodules

- 注意 CMFA workflow 里确实有打 patch 的步骤，但打的是 **Go 工具链本身**（`cd $(go env GOROOT)` 后应用 `.github/patch/*.patch`，内容是禁用 Android pidfd、移除 32 位 Linux 的 64 位 syscall），不是 mihomo 源码。轻羽若用官方 Go 工具链，这两个 GOROOT patch 是否必需**未核实**，开工时要单独验证，不能默认照抄。证据：https://github.com/MetaCubeX/ClashMetaForAndroid/blob/1ab81ff2d57b75358ce18c8eaa179afbbf6428fc/.github/workflows/build-release.yaml

### 1.3 对轻羽的含义

- 轻羽 Go 桥模块直接 `require github.com/metacubex/mihomo v1.19.36` 即可，在 init 阶段给 `dialer.DefaultSocketHook` 赋值，回调里同步调用 Kotlin 的 `VpnService.protect(fd)`。protect 失败必须让 hook 返回 error 断连，绝不能静默放行，否则出站流量会回环进 TUN。
- hook 是进程级全局变量：同一进程只能有一套 protect 语义。轻羽若保留 Root 直开 `/dev/tun` 与免 Root JNI 两条路线，免 Root 路线启动时才装 hook，停止时要恢复为 nil 并关掉全部连接，避免旧回调指向已销毁的 VpnService。
- 对应轻羽路径：`app/src/main/java/cc/tanin/qingyu/core/vpn/QingyuVpnService.kt`（当前免 Root 只是占位 TUN + 7890 混合端口）、`app/src/main/java/cc/tanin/qingyu/core/engine/MihomoEngine.kt`（当前跑外部 `libmihomo.so` 可执行文件）。

---

## 2. libclash.so 构建配方：CMFA（c-shared）与 FlClash（gomobile）对照

### 2.1 CMFA v2.11.39：c-shared + C JNI 桥

| 项 | 实测值 | 证据文件 |
|---|---|---|
| CI | GitHub Actions `ubuntu-latest`，`actions/checkout@v6` + `git submodule update --init --recursive --force` | `.github/workflows/build-release.yaml` |
| Java | Temurin 21（`actions/setup-java@v5`） | 同上 |
| Go | 1.26，下载源是 MetaCubeX 自建 `https://github.com/MetaCubeX/go/releases/download/build`，不是官方发行 | 同上 |
| GOROOT patch | 应用 `.github/patch/disable_pidfd_on_android.patch` 与 `remove_64bits_syscall_on_32bit_linux.patch` | 同上 |
| AGP / Kotlin | AGP 8.8.0 / Kotlin 2.1.0 | `gradle/libs.versions.toml` |
| Go 插件 | `golang-android`（`com.github.kr328.golang:gradle-plugin` 1.0.4） | `core/build.gradle.kts`、`gradle/libs.versions.toml` |
| Go 构建配置 | tags `foss,with_gvisor,cmfa`，产物名 `libclash.so`，包名 `cfa/native`，alpha/meta 两 flavor 相同 | `core/build.gradle.kts` |
| ABI | `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64` 四个 | `build.gradle.kts`、`core/build.gradle.kts` |
| NDK | `29.0.14206865`（r29，默认 16 KB 对齐） | `build.gradle.kts` |
| minSdk / targetSdk | 21 / 35 | `build.gradle.kts` |
| CMake 桥 | `cmake_minimum_required(VERSION 3.0)`，`add_library(bridge SHARED main.c jni_helper.c bridge_helper.c)`，`target_link_libraries(bridge log clash)`，PIC 开，Release `-O3` | `core/src/main/cpp/CMakeLists.txt` |
| 构建命令 | `./gradlew --no-daemon app:assembleMetaRelease` | `.github/workflows/build-release.yaml` |

证据根：https://github.com/MetaCubeX/ClashMetaForAndroid/tree/1ab81ff2d57b75358ce18c8eaa179afbbf6428fc

等价的裸 Go 命令形态（插件内部确切参数**未核实**，下行是按 c-shared 语义还原的等价式，不是插件日志原文）：

```bash
GOOS=android GOARCH=arm64 CGO_ENABLED=1 \
CC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android21-clang \
go build -trimpath -buildmode=c-shared -tags=foss,with_gvisor,cmfa \
  -o libclash.so ./native
```

其余 ABI 对应关系：`armeabi-v7a` → `GOARCH=arm GOARM=7` + `armv7a-linux-androideabi21-clang`；`x86` → `GOARCH=386` + `i686-linux-android21-clang`；`x86_64` → `GOARCH=amd64` + `x86_64-linux-android21-clang`。clang 后缀的数字是 minSdk。

关键时序坑：CMake 桥无条件链接 `clash`，且 Gradle 里显式让每个 ABI 的 `buildCMake...` 任务依赖对应的 `externalGolangBuild...` 任务。轻羽照抄时必须保留这种「缺失即报错」的硬依赖，不能写成「libclash.so 存在才链接」，否则 AGP configure 缓存会静默丢核。

### 2.2 FlClash v0.9.5：gomobile bind，不是 c-shared

FlClash v0.9.5（提交 `deba70d80d2af509171f9c6465de9d14719f0399`，2026-11-26）是换 Concord 核前最后一个 Go 核稳定版。它的 Android 核构建在 `android/core/build.gradle.kts` 的 `GomobileBind` 任务里：

| 项 | 实测值 | 证据文件 |
|---|---|---|
| Go | CI `GO_VERSION: '1.27.1'`，`core/go.mod` 写 `go 1.27.0` | `.github/workflows/build.yaml`、`core/go.mod` |
| NDK | CI `NDK_VERSION: r28c`，Gradle `ndkVersion = "28.2.13676358"` | `.github/workflows/build.yaml`、`android/gradle/libs.versions.toml` |
| Java | Temurin 17 | `.github/workflows/build.yaml` |
| minSdk / compileSdk | 24 / 37 | `android/gradle/libs.versions.toml` |
| tags / ldflags | `tags: with_gvisor`，`go_ldflags: "-w -s"`，另注入 `-X=github.com/metacubex/mihomo/constant.Version=v1.19.34` 与 `runtime.godebugDefault` | `build_config.yaml`、`android/core/build.gradle.kts` |
| 目标 | `android/arm`、`android/arm64`、`android/amd64`（无 x86） | `android/core/build.gradle.kts` |
| 命令 | `gomobile bind -trimpath -target=<targets> -androidapi=24 -javapkg=com.follow.clash.core -tags=with_gvisor -ldflags="-w -s ..." -o core.aar ./mobile` | `android/core/build.gradle.kts` |
| 产物改名 | gomobile 固定产 `libgojni.so`，FlClash 解 AAR 后改名为 `libclash.so`，并改写 `go/Seq.class` 里的库名常量 | `android/core/build.gradle.kts` |
| mihomo 来源 | `core/go.mod` 里 `replace github.com/metacubex/mihomo => ./Clash.Meta`，是仓内子目录而非标签依赖 | `core/go.mod` |

证据根：https://github.com/chen08209/FlClash/tree/deba70d80d2af509171f9c6465de9d14719f0399

### 2.3 16 KB PT_LOAD 对齐

- Android 官方口径：NDK r28 及以上默认按 16 KB 对齐编译；r27 及以下要加 `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`。targetSdk 35 及以上的应用在 Google Play 上必须支持 16 KB 页，2027-02-01 起不支持的更新无法发布。证据：https://developer.android.com/guide/practices/page-sizes
- CMFA（NDK r29）与 FlClash（NDK r28c）都没有在仓库里手写 max-page-size 参数，靠的都是 NDK 默认值。本报告在两仓全文检索 `max-page-size` / `16384` 均无命中，与官方口径一致。
- 轻羽若走裸 `go build -buildmode=c-shared` 且 NDK 低于 r28，参数要经 Go 的外部链接器传入：`-ldflags="-w -s -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384"`；CMake 桥则用 `target_link_options(... PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")`。两个 `.so` 都要加，漏一个就整包不合格。
- 验收不能只看参数：对每个 64 位 `.so` 跑 NDK 的 `llvm-readelf -Wl`，每个 PT_LOAD 的 align 必须是 `2**14`（16384）或更高，且 GNU_RELRO 段满足官方 RELRO 合规条件。轻羽现有热更内核的 ELF 校验应把这条加进去，对应 `app/src/main/java/cc/tanin/qingyu/core/engine/CoreUpdater.kt`。

### 2.4 给轻羽的选型建议

- 轻羽是纯 Kotlin 应用、没有 Flutter 层，CMFA 的 c-shared + C 桥与现有工程形态最接近，且 protect 回调的时序完全自己掌控。建议 v0.4.0 按 CMFA 路线走，Go 版本先用官方工具链验证，MetaCubeX 自建 Go 与 GOROOT patch 作为「编不过再引入」的后备，不要一开始就背上。
- ABI 先只做 `arm64-v8a`（与现有内置内核一致），`armeabi-v7a` / `x86_64` 等真机需求出现再加；但构建脚本的 ABI 映射表要一次写全，避免以后改结构。

---

## 3. 最小 JNI bridge 接口签名清单

下表是按 CMFA 现有签名裁剪出的最小集。CMFA 原签名证据：`core/src/main/java/com/github/kr328/clash/core/bridge/Bridge.kt`、`TunInterface.kt`、`core/src/main/golang/native/main.go`、`tun.go`。轻羽包名不同，JNI 函数名要按自己的包名生成，这里只定形态。

### 3.1 Kotlin 侧（`object CoreBridge`，`@Keep`）

```kotlin
external fun nativeInit(home: String, versionName: String, sdkVersion: Int)
external fun nativeLoadConfig(path: String): String?   // null=成功，非空=可读错误
external fun nativeStartTun(fd: Int, stack: String, gateway: String, portal: String, dns: String, cb: TunInterface): Int
external fun nativeStopTun()
external fun nativeReset()
external fun nativeCoreVersion(): String

interface TunInterface {
    fun markSocket(fd: Int): Boolean                  // 内部调 VpnService.protect(fd)，返回是否成功
    fun querySocketUid(protocol: Int, source: String, target: String): Int
}
```

与 CMFA 的差异只有一处且是故意的：CMFA 的 `markSocket(fd)` 无返回值，protect 失败在 Kotlin 侧被吞掉；轻羽应返回 Boolean，Go 侧据此让 `DefaultSocketHook` 返回 error 断连。`nativeLoadConfig` 对应 CMFA 的 `nativeLoad(completable, path)`，最小集里先用同步返回错误字符串，异步化等 UI 需要再加。

### 3.2 C 桥侧（`libbridge.so`，链接 `libclash.so`）

- 每个 Kotlin `external fun` 对应一个 `Java_<包名>_CoreBridge_nativeXxx` JNI 函数，只做参数转换（jstring ↔ C 字符串、jint ↔ int）后调用 Go 导出符号。
- 回调对象必须用 `NewGlobalRef` 持有，`nativeStopTun` 时 `DeleteGlobalRef`；Go 线程回调 Java 前必须 `AttachCurrentThread`，且回调方法 ID 在 init 时缓存，不要每次反射查找。
- 字符串所有权写死一条规则：传给 Go 的 C 字符串由 C 桥分配、调用返回后释放；Go 返回的字符串由 Go 分配、C 桥拷贝成 jstring 后调用 Go 的释放函数。混用必崩。

### 3.3 Go 侧（`libclash.so`，`//export`）

```go
//export coreInit
func coreInit(home, versionName, gitVersion C.c_string, sdkVersion C.int)
//export loadConfig
func loadConfig(path C.c_string) C.c_string          // 空串=成功
//export startTun
func startTun(fd C.int, stack, gateway, portal, dns C.c_string, callback unsafe.Pointer) C.int
//export stopTun
func stopTun()
//export reset
func reset()
//export coreVersion
func coreVersion() C.c_string
```

`coreInit` 内部做三件事：设 mihomo home 目录、给 `dialer.DefaultSocketHook` 赋值（回调经 C 桥调 Kotlin `markSocket`）、加载默认配置。`startTun` 把 fd 交给 sing-tun 并关掉 mihomo 自带 TUN（`tun.enable=false`），避免双开；fd 所有权归 Go，Kotlin 侧 `detachFd()` 后不得再 close。`stopTun` 必须幂等：重复调用、未启动时调用都不崩，且先摘回调再关 TUN，防止回调打到已销毁的 VpnService。

### 3.4 线程与生命周期红线

- protect 回调发生在 Go 拨号线程上，必须同步完成且不能阻塞等待 UI 线程；Kotlin 实现里只调 `VpnService.protect(fd)` 并返回结果，不做 IO、不弹 Toast。
- `nativeStartTun` 返回非 0 时，Kotlin 侧要关掉 VpnService 的 TUN 接口并给出可读错误，不能留下一个占位 TUN 假装已连接（这是当前免 Root 模式的诚实边界，v0.4.0 不能把假象带进真接管）。
- 进程被杀后 Go 全局状态全部丢失，重启走完整的 `nativeInit → nativeLoadConfig → nativeStartTun`，不要假设 hook 还在。

---

## 未核实事项

- CMFA 的 `golang-android` 插件 1.0.4 内部确切的 `go build` 参数（ldflags、CGO_CFLAGS 原文）未拿到插件源码核对，§2.1 的裸命令是等价还原，轻羽开工时应以自己脚本的实际命令为准并记录。
- MetaCubeX 自建 Go 1.26 与两个 GOROOT patch 对官方 Go 是否必需，未验证；FlClash 用官方 Go 1.27.1 能编 gomobile 产物，但那是不同构建形态，不能直接推论 c-shared 也行。
- 本报告没有实际编译任何 `.so`，16 KB 对齐结论来自 NDK 版本与官方文档，未对产物做 `llvm-readelf` 实测。
- FlClash v0.9.5 的 `core/Clash.Meta` 子目录与上游哪个 mihomo 提交对应，未核对；只确认其 `build_config.yaml` 注入的版本字符串是 v1.19.34。
- sing-tun 的 fd 入口在上游 mihomo v1.19.36 里是否原样可用（还是需要 CMFA 的 tun 封装层），本卡未展开，属下一张卡范围。
