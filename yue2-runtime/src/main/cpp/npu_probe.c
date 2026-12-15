// npu_probe.c - asks the phone's FastRPC driver what its Hexagon cDSP (the NPU) supports.
//
// libcdsprpc.so is loaded at run time with dlopen, so nothing from a Qualcomm SDK is needed to
// build this file and the app still runs on phones that do not have it. The request id, domain
// id, capability struct and attribute numbers are those of the public FastRPC interface
// (inc/remote.h in https://github.com/quic/fastrpc, BSD-3-Clause), written out here.

#include <jni.h>
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <android/log.h>

#define TAG "YuE2NpuProbe"
#define DSPRPC_GET_DSP_INFO 2  // enum handle_control_req_id

typedef struct {
    uint32_t domain;        // in: ADSP 0, MDSP 1, SDSP 2, CDSP 3
    uint32_t attribute_ID;  // in: enum remote_dsp_attributes
    uint32_t capability;    // out
} dsp_capability;

typedef int (*remote_handle_control_fn)(uint32_t req, void *data, uint32_t datalen);

static char g_error[512];

// Returns [status, rc0, value0, rc1, value1, ...]. status: 0 ok, -1 dlopen failed, -2 symbol
// missing. rc is the FastRPC return code of each query (0 = success).
JNIEXPORT jintArray JNICALL
Java_io_github_lodlock_yue2_runtime_NpuProbe_nativeQuery(JNIEnv *env, jclass clazz, jint domain, jintArray attrs) {
    (void) clazz;
    g_error[0] = 0;
    jsize n = (*env)->GetArrayLength(env, attrs);
    jint *in = (*env)->GetIntArrayElements(env, attrs, NULL);
    jint out[1 + 2 * 32];
    if (n > 32) n = 32;
    memset(out, 0, sizeof(out));

    void *lib = dlopen("libcdsprpc.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        const char *e = dlerror();
        snprintf(g_error, sizeof(g_error), "dlopen(libcdsprpc.so): %s", e ? e : "unknown error");
        out[0] = -1;
    } else {
        remote_handle_control_fn ctl = (remote_handle_control_fn) dlsym(lib, "remote_handle_control");
        if (!ctl) {
            const char *e = dlerror();
            snprintf(g_error, sizeof(g_error), "dlsym(remote_handle_control): %s", e ? e : "unknown error");
            out[0] = -2;
        } else {
            for (jsize i = 0; i < n; i++) {
                dsp_capability cap = {(uint32_t) domain, (uint32_t) in[i], 0};
                int rc = ctl(DSPRPC_GET_DSP_INFO, &cap, sizeof(cap));
                out[1 + 2 * i] = rc;
                out[2 + 2 * i] = (jint) cap.capability;
                __android_log_print(ANDROID_LOG_INFO, TAG, "domain %d attr %d rc 0x%x value 0x%x",
                                    (int) domain, (int) in[i], (unsigned) rc, (unsigned) cap.capability);
            }
        }
        // Left loaded on purpose: the FastRPC client keeps process-wide state.
    }
    (*env)->ReleaseIntArrayElements(env, attrs, in, JNI_ABORT);
    jintArray result = (*env)->NewIntArray(env, 1 + 2 * n);
    (*env)->SetIntArrayRegion(env, result, 0, 1 + 2 * n, out);
    return result;
}

JNIEXPORT jstring JNICALL
Java_io_github_lodlock_yue2_runtime_NpuProbe_nativeLastError(JNIEnv *env, jclass clazz) {
    (void) clazz;
    return (*env)->NewStringUTF(env, g_error);
}
