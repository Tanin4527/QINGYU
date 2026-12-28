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
 * Called from Go dial goroutines via dialer.DefaultSocketHook. Must be
 * synchronous and must not block on the UI thread: it only forwards to
 * Kotlin markSocket(fd), which calls VpnService.protect(fd).
 * Returns non-zero on success; zero makes the Go hook abort the dial.
 */
static int protect_socket(int fd) {
    if (g_vm == NULL || g_callback == NULL || g_mark_socket == NULL) {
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

    jboolean ok = (*env)->CallBooleanMethod(env, g_callback, g_mark_socket, (jint)fd);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        ok = JNI_FALSE;
    }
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
    g_mark_socket = (*env)->GetMethodID(env, cb_class, "markSocket", "(I)Z");
    (*env)->DeleteLocalRef(env, cb_class);
    if (g_mark_socket == NULL) {
        LOGE("TunInterface.markSocket(I)Z not found");
        return -1;
    }
    if (g_callback != NULL) {
        (*env)->DeleteGlobalRef(env, g_callback);
    }
    g_callback = (*env)->NewGlobalRef(env, callback);

    const char *home_c = (*env)->GetStringUTFChars(env, home, NULL);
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
    /* Detach the Go hook first so no dial can reach a destroyed
     * VpnService, then drop the callback global ref. */
    qingyu_stop();
    if (g_callback != NULL) {
        (*env)->DeleteGlobalRef(env, g_callback);
        g_callback = NULL;
    }
    g_mark_socket = NULL;
}
