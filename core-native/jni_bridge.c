/*
 * libbridge.so: thin C JNI bridge between Kotlin and libclash.so.
 *
 * Kotlin side (planned, NOT added by JNI-14; app/ is untouched):
 *
 *   package cc.tanin.qingyu.core.bridge
 *
 *   object CoreBridge {
 *       init { System.loadLibrary("bridge") }
 *       external fun nativeInit(home: String, cb: TunInterface): Int
 *       external fun nativeUpdateConfig(path: String): String // "" = ok
 *       external fun nativeStart(): Int
 *       external fun nativeStop()
 *   }
 *
 *   interface TunInterface {
 *       fun markSocket(fd: Int): Boolean // VpnService.protect(fd)
 *   }
 *
 * String ownership: strings passed to Go are allocated here and freed after
 * the call returns; strings returned by Go are copied into a jstring and
 * then released with qingyu_free_string(). Never mix the two.
 */
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#define LOG_TAG "qingyu-bridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/* Go exports from libclash.so (see bridge.go). */
typedef int (*qingyu_protect_fn)(int fd);
extern int qingyu_core_init(const char *home, qingyu_protect_fn protect);
extern char *qingyu_update_config(const char *path);
extern int qingyu_start(void);
extern void qingyu_stop(void);
extern void qingyu_free_string(char *s);

static JavaVM *g_vm = NULL;
static jobject g_callback = NULL;       /* global ref to TunInterface */
static jmethodID g_mark_socket = NULL;  /* cached at init, never re-looked-up */

/*
 * Guards g_callback/g_mark_socket. protect_socket runs on Go dial
 * goroutines while nativeInit/nativeStop run on Kotlin threads, so every
 * read, swap and clear of the global ref goes through this mutex.
 * protect_socket snapshots a local ref under the lock and calls through
 * that, so a concurrent nativeStop deleting the global ref can neither
 * double-free it nor leave an in-flight call using a dangling ref.
 * nativeInit/nativeStop detach the old global ref under the lock (leaving
 * NULL behind) and DeleteGlobalRef it after unlocking: exactly one caller
 * ever owns the detached ref, so it is deleted exactly once.
 */
static pthread_mutex_t g_callback_mutex = PTHREAD_MUTEX_INITIALIZER;

/*
 * Called from Go dial goroutines via dialer.DefaultSocketHook. Must be
 * synchronous and must not block on the UI thread: it only forwards to
 * Kotlin markSocket(fd), which calls VpnService.protect(fd).
 * Returns non-zero on success; zero makes the Go hook abort the dial.
 */
static int protect_socket(int fd) {
    if (g_vm == NULL) {
        return 0;
    }
    JNIEnv *env = NULL;
    int attached = 0;
    jint rc = (*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6);
    if (rc == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) {
            return 0;
        }
        attached = 1;
    } else if (rc != JNI_OK) {
        return 0;
    }

    /* Snapshot under the lock: a local ref keeps the callback alive for
     * this call even if nativeStop concurrently deletes the global ref. */
    pthread_mutex_lock(&g_callback_mutex);
    jobject callback = g_callback != NULL ? (*env)->NewLocalRef(env, g_callback) : NULL;
    jmethodID mark_socket = g_mark_socket;
    pthread_mutex_unlock(&g_callback_mutex);
    if (callback == NULL || mark_socket == NULL) {
        if ((*env)->ExceptionCheck(env)) { /* NewLocalRef OOM */
            (*env)->ExceptionClear(env);
        }
        if (callback != NULL) {
            (*env)->DeleteLocalRef(env, callback);
        }
        if (attached) {
            (*g_vm)->DetachCurrentThread(g_vm);
        }
        return 0;
    }

    jboolean ok = (*env)->CallBooleanMethod(env, callback, mark_socket, (jint)fd);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        ok = JNI_FALSE;
    }
    (*env)->DeleteLocalRef(env, callback);
    if (attached) {
        (*g_vm)->DetachCurrentThread(g_vm);
    }
    return ok == JNI_TRUE ? 1 : 0;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_vm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_cc_tanin_qingyu_core_bridge_CoreBridge_nativeInit(JNIEnv *env, jobject thiz,
                                                       jstring home, jobject callback) {
    (void)thiz;
    if (home == NULL || callback == NULL) {
        return -1;
    }
    jclass cb_class = (*env)->GetObjectClass(env, callback);
    if (cb_class == NULL) {
        /* 清掉 pending 异常，避免带回 Kotlin 后在后续 JNI 调用处爆出。 */
        (*env)->ExceptionClear(env);
        LOGE("GetObjectClass(TunInterface) failed");
        return -1;
    }
    jmethodID mark_socket = (*env)->GetMethodID(env, cb_class, "markSocket", "(I)Z");
    (*env)->DeleteLocalRef(env, cb_class);
    if (mark_socket == NULL) {
        /* GetMethodID 失败会留下 NoSuchMethodError 的 pending 异常，
         * 必须清掉再以 -1 返回，否则异常会被带回 Kotlin。 */
        (*env)->ExceptionClear(env);
        LOGE("TunInterface.markSocket(I)Z not found");
        return -1;
    }
    /* 先取 home 字符串再替换回调：取串失败（OOM 返回 NULL 并留 pending
     * 异常）时旧回调保持不变，也不会把 NULL 传给 qingyu_core_init 或
     * ReleaseStringUTFChars（后者传 NULL 属未定义行为）。 */
    const char *home_c = (*env)->GetStringUTFChars(env, home, NULL);
    if (home_c == NULL) {
        (*env)->ExceptionClear(env);
        LOGE("GetStringUTFChars(home) failed");
        return -1;
    }
    jobject new_callback = (*env)->NewGlobalRef(env, callback);
    if (new_callback == NULL) {
        (*env)->ExceptionClear(env);
        (*env)->ReleaseStringUTFChars(env, home, home_c);
        LOGE("NewGlobalRef(TunInterface) failed");
        return -1;
    }
    /* Swap under the lock, then delete the detached old ref exactly once.
     * In-flight protect_socket calls hold local refs, so deleting the old
     * global ref here cannot dangle them. */
    pthread_mutex_lock(&g_callback_mutex);
    jobject old_callback = g_callback;
    g_callback = new_callback;
    g_mark_socket = mark_socket;
    pthread_mutex_unlock(&g_callback_mutex);
    if (old_callback != NULL) {
        (*env)->DeleteGlobalRef(env, old_callback);
    }

    jint rc = qingyu_core_init(home_c, protect_socket);
    (*env)->ReleaseStringUTFChars(env, home, home_c);
    return rc;
}

JNIEXPORT jstring JNICALL
Java_cc_tanin_qingyu_core_bridge_CoreBridge_nativeUpdateConfig(JNIEnv *env, jobject thiz,
                                                               jstring path) {
    (void)thiz;
    if (path == NULL) {
        return (*env)->NewStringUTF(env, "updateConfig: null path");
    }
    const char *path_c = (*env)->GetStringUTFChars(env, path, NULL);
    if (path_c == NULL) {
        /* OOM 时返回 NULL 并留 pending 异常：清掉异常后以错误串返回，
         * 不把 NULL 传给 qingyu_update_config / ReleaseStringUTFChars。 */
        (*env)->ExceptionClear(env);
        LOGE("GetStringUTFChars(path) failed");
        return (*env)->NewStringUTF(env, "updateConfig: out of memory");
    }
    char *err = qingyu_update_config(path_c);
    (*env)->ReleaseStringUTFChars(env, path, path_c);

    jstring result = (*env)->NewStringUTF(env, err != NULL ? err : "updateConfig: unknown error");
    qingyu_free_string(err);
    return result;
}

JNIEXPORT jint JNICALL
Java_cc_tanin_qingyu_core_bridge_CoreBridge_nativeStart(JNIEnv *env, jobject thiz) {
    (void)env;
    (void)thiz;
    return qingyu_start();
}

JNIEXPORT void JNICALL
Java_cc_tanin_qingyu_core_bridge_CoreBridge_nativeStop(JNIEnv *env, jobject thiz) {
    (void)thiz;
    /* Stop the Go core first so its hook fails closed and no new dial can
     * reach a destroyed VpnService, then drop the callback global ref.
     * Detach-and-null under the lock: concurrent or repeated nativeStop
     * calls see NULL and never double-delete; a dial already in flight
     * holds a local ref and finishes safely. */
    qingyu_stop();
    pthread_mutex_lock(&g_callback_mutex);
    jobject old_callback = g_callback;
    g_callback = NULL;
    g_mark_socket = NULL;
    pthread_mutex_unlock(&g_callback_mutex);
    if (old_callback != NULL) {
        (*env)->DeleteGlobalRef(env, old_callback);
    }
}
