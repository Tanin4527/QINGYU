# core-native：v0.4.0 免 Root 真内核（JNI-14）

按 `docs/intel/2026-12-28-jni-build-recipe.md`（PR #15）实证的 CMFA 配方落地：
Go c-shared 产 `libclash.so`，C JNI 桥产 `libbridge.so`。本目录独立于
`app/`，JNI-14 零改动 `app/` 下任何 Kotlin/Gradle 文件。

## 文件

- `go.mod` / `go.sum`：固定上游 `github.com/metacubex/mihomo v1.19.36`。
  上游原样导出 `dialer.DefaultSocketHook`，不需要 fork、不需要
  android-real patch。
- `bridge.go`：`package main` c-shared 入口。给
  `dialer.DefaultSocketHook` 赋值，回调经 C 桥同步调 Kotlin
  `markSocket(fd)`（即 `VpnService.protect(fd)`）；protect 失败返回
  error 断连，绝不静默放行回环进 TUN。导出
  `qingyu_core_init / qingyu_update_config / qingyu_start /
  qingyu_stop / qingyu_free_string`；`updateConfig` 解析 YAML 并在运行
  中热应用，强制 `tun.enable=false` 避免与 VpnService 双开 TUN；
  `stop` 幂等，先摘 hook 再关监听。
- `jni_bridge.c`：`libbridge.so`。持有回调的 global ref、缓存
  `markSocket` 方法 ID，Go 线程回调前 `AttachCurrentThread`；字符串
  所有权规则见文件头注释。
- `CMakeLists.txt`：硬链接 `prebuilt/<abi>/libclash.so`，缺失即报错，
  不写「存在才链接」；显式带 16 KB 页对齐链接参数。
- 并发安全（JNI-31）：hook 只安装一次且 stop 不写 nil（mihomo 无锁读该变量），停止后 hook 按 `running`/回调空检查 fail-closed 断连；C 侧 global ref 的读/换/删全走互斥锁，回调持 local ref 快照，`DeleteGlobalRef` 置空后单次释放，无重复释放与悬空 ref。

## Kotlin 占位说明（后续单接入，本单不改 app/）

```kotlin
package cc.tanin.qingyu.core.bridge

object CoreBridge {
    init { System.loadLibrary("bridge") } // bridge 依赖 clash，自动连带加载
    external fun nativeInit(home: String, cb: TunInterface): Int
    external fun nativeUpdateConfig(path: String): String // "" = 成功
    external fun nativeStart(): Int
    external fun nativeStop()
}

interface TunInterface {
    fun markSocket(fd: Int): Boolean // 内部调 VpnService.protect(fd)
}
```

接入时序：`nativeInit(homeDir, callback)` → `nativeUpdateConfig(path)`
→ `nativeStart()`；停止时 `nativeStop()` 后再关 VpnService。
`nativeStart` 返回非 0 时必须关掉 TUN 接口并报可读错误，不能留占位
TUN 假装已连接。

## 构建

由 `.github/workflows/build-libclash.yml` 构建：手动触发或
`core-native/**` 路径触发，只编 `arm64-v8a`，NDK r28+，产出
`libclash.so` 与 `libbridge.so`，并用 `llvm-readelf -Wl` 双查两个
`.so` 的 PT_LOAD 对齐为 `0x4000`（16 KB）。
