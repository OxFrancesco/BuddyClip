// The bridge between Kotlin and the Blood library. No logic: it only moves bytes across.
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include <sys/eventfd.h>
#include <unistd.h>

extern int32_t bc_run(const uint8_t *start, size_t len, int32_t wake_fd);
extern uint64_t bc_ask(const uint8_t *q, size_t qlen, uint8_t *out, size_t cap);
extern void bc_scene_new(void *s, int32_t receiving, int32_t still);
extern void bc_scene_hover(void *s, uint64_t id, uint32_t edge, float along, float progress, double now);
extern void bc_scene_cancel(void *s, uint64_t id);
extern void bc_scene_release(void *s, uint64_t id, double now);
extern void bc_scene_land(void *s, uint64_t id, int32_t ok, double now);
extern uint64_t bc_beam_key(const uint8_t *id, size_t len);
extern int32_t bc_scene_frame(void *s, double now, float w, float h, float cell, float land_y, float *out, size_t len);

// Set only on the engine's own thread, for the length of one `run`.
static _Thread_local JNIEnv *t_env;
static _Thread_local jobject t_host;
static _Thread_local jmethodID t_next, t_emit;
static _Thread_local jbyteArray t_waiting;

static int failed(JNIEnv *env) {
    if (!(*env)->ExceptionCheck(env)) return 0;
    (*env)->ExceptionDescribe(env);
    (*env)->ExceptionClear(env);
    return 1;
}

uint64_t bc_host_next_size(void) {
    if (!t_waiting) {
        t_waiting = (jbyteArray)(*t_env)->CallObjectMethod(t_env, t_host, t_next);
        if (failed(t_env)) t_waiting = NULL;
    }
    return t_waiting ? (uint64_t)(*t_env)->GetArrayLength(t_env, t_waiting) : 0;
}

int32_t bc_host_take(uint8_t *into, size_t len) {
    if (!t_waiting) return 1;
    (*t_env)->GetByteArrayRegion(t_env, t_waiting, 0, (jsize)len, (jbyte *)into);
    (*t_env)->DeleteLocalRef(t_env, t_waiting);
    t_waiting = NULL;
    return failed(t_env);
}

void bc_host_emit(const uint8_t *packet, size_t len) {
    jbyteArray a = (*t_env)->NewByteArray(t_env, (jsize)len);
    if (!a) {
        failed(t_env);
        return;
    }
    (*t_env)->SetByteArrayRegion(t_env, a, 0, (jsize)len, (const jbyte *)packet);
    (*t_env)->CallVoidMethod(t_env, t_host, t_emit, a);
    failed(t_env);
    (*t_env)->DeleteLocalRef(t_env, a);
}

#define API(ret, name) static ret JNICALL name

API(jint, newWake)(JNIEnv *env, jobject self) { return eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC); }
API(void, wake)(JNIEnv *env, jobject self, jint fd) {
    uint64_t one = 1;
    (void)!write(fd, &one, sizeof one);
}
API(void, quiet)(JNIEnv *env, jobject self, jint fd) {
    uint64_t n;
    (void)!read(fd, &n, sizeof n);
}
API(void, closeWake)(JNIEnv *env, jobject self, jint fd) { close(fd); }

API(jint, runEngine)(JNIEnv *env, jobject self, jbyteArray start, jint wake, jobject host) {
    jclass c = (*env)->GetObjectClass(env, host);
    t_env = env;
    t_host = host;
    t_waiting = NULL;
    t_next = (*env)->GetMethodID(env, c, "next", "()[B");
    t_emit = (*env)->GetMethodID(env, c, "emit", "([B)V");
    if (!t_next || !t_emit) return 3;
    jsize n = (*env)->GetArrayLength(env, start);
    jbyte *b = (*env)->GetByteArrayElements(env, start, NULL);
    int32_t r = bc_run((const uint8_t *)b, (size_t)n, wake);
    (*env)->ReleaseByteArrayElements(env, start, b, JNI_ABORT);
    return r;
}

API(jbyteArray, ask)(JNIEnv *env, jobject self, jbyteArray q) {
    uint8_t out[4096];
    jsize n = (*env)->GetArrayLength(env, q);
    jbyte *b = (*env)->GetByteArrayElements(env, q, NULL);
    uint64_t len = bc_ask((const uint8_t *)b, (size_t)n, out, sizeof out);
    (*env)->ReleaseByteArrayElements(env, q, b, JNI_ABORT);
    jbyteArray a = (*env)->NewByteArray(env, (jsize)len);
    if (a) (*env)->SetByteArrayRegion(env, a, 0, (jsize)len, (const jbyte *)out);
    return a;
}

#define SCENE(o) ((*env)->GetDirectBufferAddress(env, o))
API(void, sceneNew)(JNIEnv *env, jobject self, jobject s, jboolean receiving, jboolean still) { bc_scene_new(SCENE(s), receiving, still); }
API(void, sceneHover)(JNIEnv *env, jobject self, jobject s, jlong id, jint edge, jfloat along, jfloat progress, jdouble now) {
    bc_scene_hover(SCENE(s), (uint64_t)id, (uint32_t)edge, along, progress, now);
}
API(void, sceneCancel)(JNIEnv *env, jobject self, jobject s, jlong id) { bc_scene_cancel(SCENE(s), (uint64_t)id); }
API(void, sceneRelease)(JNIEnv *env, jobject self, jobject s, jlong id, jdouble now) { bc_scene_release(SCENE(s), (uint64_t)id, now); }
API(void, sceneLand)(JNIEnv *env, jobject self, jobject s, jlong id, jboolean ok, jdouble now) { bc_scene_land(SCENE(s), (uint64_t)id, ok, now); }
API(jlong, beamKey)(JNIEnv *env, jobject self, jbyteArray id) {
    jsize n = (*env)->GetArrayLength(env, id);
    jbyte *b = (*env)->GetByteArrayElements(env, id, NULL);
    uint64_t k = bc_beam_key((const uint8_t *)b, (size_t)n);
    (*env)->ReleaseByteArrayElements(env, id, b, JNI_ABORT);
    return (jlong)k;
}
API(jboolean, sceneFrame)(JNIEnv *env, jobject self, jobject s, jdouble now, jfloat w, jfloat h, jfloat cell, jfloat land_y, jfloatArray out) {
    void *scene = SCENE(s); // before the lock below: no other JNI call is allowed while it is held
    jsize n = (*env)->GetArrayLength(env, out);
    float *p = (*env)->GetPrimitiveArrayCritical(env, out, NULL);
    if (!p) return JNI_FALSE;
    int32_t on = bc_scene_frame(scene, now, w, h, cell, land_y, p, (size_t)n);
    (*env)->ReleasePrimitiveArrayCritical(env, out, p, 0);
    return on != 0;
}

// Called by `JNI_OnLoad`, which has to be a Blood export: Blood 0.0.19 hides every other name.
int32_t bc_on_load(uint64_t raw) {
    JavaVM *vm = (JavaVM *)raw;
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass c = (*env)->FindClass(env, "dev/buddyclip/app/Blood");
    if (!c) return JNI_ERR;
#define BUF "Ljava/nio/ByteBuffer;"
    static const JNINativeMethod all[] = {
        {"newWake", "()I", newWake},
        {"wake", "(I)V", wake},
        {"quiet", "(I)V", quiet},
        {"closeWake", "(I)V", closeWake},
        {"run", "([BILjava/lang/Object;)I", runEngine},
        {"ask", "([B)[B", ask},
        {"sceneNew", "(" BUF "ZZ)V", sceneNew},
        {"sceneHover", "(" BUF "JIFFD)V", sceneHover},
        {"sceneCancel", "(" BUF "J)V", sceneCancel},
        {"sceneRelease", "(" BUF "JD)V", sceneRelease},
        {"sceneLand", "(" BUF "JZD)V", sceneLand},
        {"beamKey", "([B)J", beamKey},
        {"sceneFrame", "(" BUF "DFFFF[F)Z", sceneFrame},
    };
    if ((*env)->RegisterNatives(env, c, all, sizeof all / sizeof *all) != JNI_OK) return JNI_ERR;
    return JNI_VERSION_1_6;
}
