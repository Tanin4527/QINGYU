// Package main is the Go c-shared bridge (libclash.so) for Qingyu v0.4.0.
//
// It links upstream MetaCubeX/mihomo directly (no fork, no android-real
// patch): v1.19.36 already exports dialer.DefaultSocketHook, so this file
// only assigns it. The hook synchronously calls back into the C JNI bridge
// (libbridge.so), which forwards to Kotlin VpnService.protect(fd). A failed
// protect returns an error so the dial is aborted instead of looping back
// into the TUN interface.
//
// Exported C ABI (consumed by jni_bridge.c, keep in sync):
//
//	int  qingyu_core_init(const char *home, protect_fn protect)
//	char *qingyu_update_config(const char *path)   // "" on success
//	int  qingyu_start(void)
//	void qingyu_stop(void)
//	void qingyu_free_string(char *s)
package main

/*
#include <stdlib.h>

// protect_fn returns non-zero when the fd was protected successfully.
// Implemented in jni_bridge.c; it attaches the calling Go thread to the JVM
// and invokes the Kotlin markSocket(fd) callback.
typedef int (*qingyu_protect_fn)(int fd);

static int qingyu_call_protect(qingyu_protect_fn fn, int fd) {
	if (fn == NULL) {
		return 0;
	}
	return fn(fd);
}
*/
import "C"

import (
	"fmt"
	"sync"
	"syscall"
	"unsafe"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
)

var (
	mu        sync.Mutex
	protectFn C.qingyu_protect_fn
	running   bool
	lastCfg   *config.Config
)

// installHook assigns dialer.DefaultSocketHook. Caller holds mu.
func installHook() {
	dialer.DefaultSocketHook = func(network, address string, conn syscall.RawConn) error {
		var protectErr error
		ctrlErr := conn.Control(func(fd uintptr) {
			mu.Lock()
			fn := protectFn
			mu.Unlock()
			if C.qingyu_call_protect(fn, C.int(fd)) == 0 {
				protectErr = fmt.Errorf("protect(%d) failed for %s %s", fd, network, address)
			}
		})
		if ctrlErr != nil {
			return ctrlErr
		}
		return protectErr
	}
}

//export qingyu_core_init
func qingyu_core_init(home *C.char, protect C.qingyu_protect_fn) C.int {
	if home == nil || protect == nil {
		return -1
	}
	mu.Lock()
	defer mu.Unlock()
	constant.SetHomeDir(C.GoString(home))
	protectFn = protect
	installHook()
	return 0
}

// qingyu_update_config parses the YAML at path and, when the core is
// running, applies it immediately. Returns an empty string on success or a
// human-readable error; the caller must release it with qingyu_free_string.
//
//export qingyu_update_config
func qingyu_update_config(path *C.char) *C.char {
	if path == nil {
		return C.CString("updateConfig: nil path")
	}
	cfg, err := executor.ParseWithPath(C.GoString(path))
	if err != nil {
		return C.CString(err.Error())
	}
	// The TUN fd is owned by the Android VpnService side; never let mihomo
	// open a second TUN device of its own.
	cfg.General.Tun.Enable = false

	mu.Lock()
	lastCfg = cfg
	apply := running
	mu.Unlock()
	if apply {
		executor.ApplyConfig(cfg, true)
	}
	return C.CString("")
}

// qingyu_start applies the last parsed config. It is idempotent: starting
// an already running core is a no-op success. Returns 0 on success, -1 when
// no config has been loaded yet.
//
//export qingyu_start
func qingyu_start() C.int {
	mu.Lock()
	if running {
		mu.Unlock()
		return 0
	}
	cfg := lastCfg
	if cfg == nil {
		mu.Unlock()
		return -1
	}
	running = true
	installHook()
	mu.Unlock()

	executor.ApplyConfig(cfg, true)
	return 0
}

// qingyu_stop detaches the protect hook first (so no dial can call into a
// destroyed VpnService), then applies an empty config to close listeners.
// It is idempotent and safe to call when never started.
//
//export qingyu_stop
func qingyu_stop() {
	mu.Lock()
	wasRunning := running
	running = false
	dialer.DefaultSocketHook = nil
	mu.Unlock()

	if wasRunning {
		if empty, err := executor.ParseWithBytes([]byte("{}")); err == nil {
			empty.General.Tun.Enable = false
			executor.ApplyConfig(empty, true)
		}
	}
}

//export qingyu_free_string
func qingyu_free_string(s *C.char) {
	C.free(unsafe.Pointer(s))
}

func main() {}
